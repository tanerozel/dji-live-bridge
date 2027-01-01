import Foundation
import Observation

/// The steps to the camera's picture, in the order the screen lists them.
enum OsmoStep: Int, CaseIterable {
    case camera, wifi, start, picture

    var labelKey: String {
        switch self {
        case .camera: "osmo_step_camera"
        case .wifi: "osmo_step_wifi"
        case .start: "osmo_step_start"
        case .picture: "osmo_step_picture"
        }
    }
}

enum OsmoFailure: String {
    case bluetoothOff = "bluetooth_off"
    case bluetoothDenied = "bluetooth_denied"
    case bluetoothUnsupported = "bluetooth_unsupported"
    case notFound = "not_found"
    case notApproved = "not_approved"
    case wifi
    case phoneNetwork = "phone_network"
    case password
    case noAnswer = "no_answer"
    case noPicture = "no_picture"
    case disconnected

    var textKey: String { "osmo_error_\(rawValue)" }
    /// The network's name or password may be the reason, so offer to change them.
    var concernsNetwork: Bool { [.wifi, .phoneNetwork, .password, .noPicture].contains(self) }
}

enum OsmoState: Equatable {
    case off
    case starting(OsmoStep)
    case streaming
    case stopping
    case failed(OsmoFailure)
}

/// How long each part may take before the app says what went wrong.
struct OsmoTimes {
    /// Long enough to wake the camera and accept the app on its screen.
    var connect = Duration.seconds(60)
    var answer = Duration.seconds(30)
    var picture = Duration.seconds(45)
    /// A shorter gap in the picture is the relay's to bridge.
    var restartAfter = Duration.seconds(5)
    var stop = Duration.seconds(5)
    var longPause = Duration.seconds(10)
}

/**
 * A DJI Osmo camera this app starts itself: it finds the camera over Bluetooth, gives it the
 * network and this phone's address, and starts it again when its picture stops coming. The
 * picture itself arrives at the relay like DJI Fly's.
 */
@MainActor
@Observable
final class OsmoCamera {
    private(set) var state = OsmoState.off
    private(set) var settings: OsmoSettings?
    /// The main screen offers this camera rather than a drone.
    private(set) var selected: Bool
    /// The camera waits for its user to accept the app on its screen.
    private(set) var needsApproval = false
    private(set) var found: [OsmoFound] = []
    /// Why nothing can be found, while looking for cameras.
    private(set) var scanFailure: OsmoFailure?

    @ObservationIgnored private let bluetooth: OsmoBluetooth
    @ObservationIgnored private let store: OsmoStore
    @ObservationIgnored private let times: OsmoTimes
    @ObservationIgnored private let findLan: () -> LanAddress?
    @ObservationIgnored private let log: (String) -> Void
    @ObservationIgnored private var session: OsmoSession?
    @ObservationIgnored private var request: OsmoRequest?
    @ObservationIgnored private var timer: Task<Void, Never>?
    @ObservationIgnored private var hasPicture = false
    @ObservationIgnored private var active = true
    @ObservationIgnored private var pausedAt: ContinuousClock.Instant?
    /// The user wants the camera's picture: a lost one is asked for again.
    @ObservationIgnored private var wanted = false
    /// Starts made without a tap since the last picture.
    @ObservationIgnored private var restarts = 0
    @ObservationIgnored private var ready = false
    private static let maxRestarts = 5

    init(bluetooth: OsmoBluetooth? = nil, store: OsmoStore = OsmoStore(), times: OsmoTimes = OsmoTimes(),
         findLan: @escaping () -> LanAddress? = findLocalLanAddress, log: @escaping (String) -> Void = OsmoLog.add) {
        self.bluetooth = bluetooth ?? OsmoCoreBluetooth()
        self.store = store
        self.times = times
        self.findLan = findLan
        self.log = log
        let saved = store.settings
        settings = saved
        selected = store.selected && saved != nil
        self.bluetooth.onEvent = { [weak self] in self?.handle($0) }
    }

    /// The camera is on its way or its picture is here, so it can be stopped.
    var isRunning: Bool {
        switch state {
        case .starting, .streaming: true
        default: false
        }
    }

    /// The step the screen shows as under way; a picture that stopped is waited for again.
    var step: OsmoStep? {
        switch state {
        case let .starting(step): step
        case .streaming: .picture
        default: nil
        }
    }

    // MARK: Setting up

    func startScan() {
        found = []
        scanFailure = nil
        bluetooth.scan()
    }

    func stopScan() { bluetooth.stopScan() }

    func select(_ on: Bool) {
        if !on { stop() }
        selected = on && settings != nil
        store.selected = selected
    }

    func savedPassword(_ network: OsmoNetwork) -> String { store.password(network) ?? "" }

    func save(_ new: OsmoSettings, password: String) throws {
        try store.save(new, password: password)
        settings = new
        select(true)
    }

    func forget() {
        stop()
        store.forget()
        settings = nil
        selected = false
    }

    // MARK: Starting and stopping

    func start() {
        restarts = 0
        wanted = true
        log("start tapped")
        connect()
    }

    func stop() {
        guard wanted || isRunning else {
            if case .failed = state { state = .off }
            return
        }
        wanted = false
        needsApproval = false
        log("stop tapped")
        guard ready, var ending = session else { return finishStop() }
        state = .stopping
        ending.stop().forEach(bluetooth.send)
        session = ending
        after(times.stop) { $0.finishStop() }
    }

    private func finishStop() {
        disconnect()
        state = .off
    }

    private func disconnect() {
        timer?.cancel()
        session = nil
        ready = false
        needsApproval = false
        bluetooth.disconnect()
    }

    private func connect() {
        disconnect()
        guard let settings else { return fail(.notFound) }
        guard let password = store.password(settings.network) else { return fail(.password) }
        guard let url = osmoPublishUrl(network: settings.network, lan: findLan()) else { return fail(.phoneNetwork) }
        log("connecting: model \(settings.model.rawValue), network \(settings.network.rawValue), \(settings.quality.rawValue)")
        request = OsmoRequest(model: settings.model, ssid: settings.ssid, password: password, url: url,
                              quality: settings.quality, stabilization: settings.stabilization)
        state = .starting(.camera)
        after(times.connect) { $0.fail($0.needsApproval ? .notApproved : .notFound) }
        bluetooth.connect(settings.camera)
    }

    // MARK: What the camera and the relay say

    /// Called whenever the relay's picture starts or stops; a test video is not a picture here.
    func pictureChanged(_ on: Bool) {
        guard on != hasPicture else { return }
        hasPicture = on
        guard wanted else { return }
        log(on ? "picture arrived" : "picture stopped")
        if on {
            // Also when the camera's last answer never came: the picture is what counts.
            if isRunning { showStreaming() }
        } else if state == .streaming {
            restartSoon()
        }
    }

    /// The app left the screen: the relay closes soon after, and nothing may start until it is back.
    func pause() {
        active = false
        if pausedAt == nil { pausedAt = .now }
        if state == .streaming { timer?.cancel() }
    }

    func resume() {
        active = true
        let away = pausedAt.map { ContinuousClock.now - $0 } ?? .zero
        pausedAt = nil
        guard wanted, !hasPicture else { return }
        if state == .streaming {
            restartSoon()
        } else if case .starting = state, away > times.longPause {
            // iOS paused the app in the middle of the start, such as while the hotspot was turned on.
            connect()
        }
    }

    /// The relay's own state, for the report: whether the camera reached the phone at all.
    func relayChanged(_ status: String) {
        if wanted { log("receiver: \(status)") }
    }

    private func showStreaming() {
        timer?.cancel()
        needsApproval = false
        restarts = 0
        state = .streaming
    }

    private func restartSoon() {
        guard active else { return }
        after(times.restartAfter) { camera in
            guard camera.wanted, camera.active, !camera.hasPicture else { return }
            camera.restarts += 1
            camera.log("restart \(camera.restarts)")
            camera.connect()
        }
    }

    private func handle(_ event: OsmoBluetoothEvent) {
        switch event {
        case .off: unavailable(.bluetoothOff)
        case .denied: unavailable(.bluetoothDenied)
        case .unsupported: unavailable(.bluetoothUnsupported)
        case let .found(camera):
            scanFailure = nil
            if let index = found.firstIndex(where: { $0.id == camera.id }) {
                if found[index] != camera { found[index] = camera }
            } else {
                found.append(camera)
                // Known models first: DJI's microphones and gimbals answer the search too.
                found.sort { ($0.model == .unknown ? 1 : 0) < ($1.model == .unknown ? 1 : 0) }
            }
        case .ready:
            guard wanted, var request else { return }
            request.maxMessage = bluetooth.maxMessage
            log("bluetooth ready, longest message \(request.maxMessage)")
            ready = true
            var session = OsmoSession(request)
            session.begin().forEach(bluetooth.send)
            self.session = session
        case let .received(message): received(message)
        case .disconnected:
            log("bluetooth disconnected")
            let step = state
            ready = false
            session = nil
            if step == .stopping { return finishStop() }
            // Once told to stream, the camera may go on without Bluetooth: wait for the picture.
            if case let .starting(step) = step, step != .picture { fail(.disconnected) }
        }
    }

    private func unavailable(_ failure: OsmoFailure) {
        scanFailure = failure
        guard wanted, state != .streaming else { return }
        fail(failure)
    }

    private func received(_ message: OsmoMessage) {
        guard var session else { return }
        let before = session.stage
        let next = session.received(message)
        self.session = session
        guard session.stage != before else { return }
        log("\(before.rawValue) -> \(session.stage.rawValue): \(OsmoLog.describe(message))")
        next.forEach(bluetooth.send)
        needsApproval = session.stage == .waitingForApproval
        switch session.stage {
        case .endingOldStream: show(.wifi, times.answer, .noAnswer)
        // A camera that cannot join says so late or not at all.
        case .joiningWifi: show(.wifi, times.answer, .wifi)
        case .wifiRejected: fail(.wifi)
        case .configuring, .starting: show(.start, times.answer, .noAnswer)
        case .started: show(.picture, times.picture, .noPicture)
        case .stopped: finishStop()
        default: break
        }
    }

    /// Moves the screen to `step`, which may take `limit` before it has failed.
    private func show(_ step: OsmoStep, _ limit: Duration, _ failure: OsmoFailure) {
        guard case .starting = state else { return }
        state = .starting(step)
        after(limit) { $0.fail(failure) }
    }

    private func fail(_ failure: OsmoFailure) {
        log("failed: \(failure.rawValue)\(session.map { " at \($0.stage.rawValue)" } ?? "")")
        disconnect()
        if restarts > 0, restarts < Self.maxRestarts, wanted, active {
            // The picture was here before, so the settings are right: keep trying for a while.
            state = .starting(.camera)
            restartSoon()
            return
        }
        wanted = false
        state = .failed(failure)
    }

    private func after(_ delay: Duration, _ action: @escaping (OsmoCamera) -> Void) {
        timer?.cancel()
        timer = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self else { return }
            action(self)
        }
    }
}
