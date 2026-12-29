import Foundation
import Network
import Observation
import os
import UIKit
import UserNotifications

/**
 * Keeps the receiver open so DJI Fly can connect and its picture shows on the phone, and sends
 * the stream to a platform only between "go live" and "end live". The iOS counterpart of the
 * Android app's foreground service: the native calls run on one serial queue, in order, and the
 * state the screen shows is published on the main actor.
 */
@MainActor
@Observable
final class RelayController {
    private(set) var state = RelayUiState()

    /// Native start, go-live, end-live and stop calls run here, one at a time and in order.
    @ObservationIgnored private let commands = DispatchQueue(label: "dji-relay-commands", qos: .userInitiated)
    @ObservationIgnored private var receiverStarted = false
    /// Counts receiver starts and stops, so the result of a start that a stop overtook is ignored.
    @ObservationIgnored private var receiverRun = 0
    @ObservationIgnored private var receiverListening = false
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    @ObservationIgnored private var testVideoTask: Task<Void, Never>?
    @ObservationIgnored private var converter: TestVideoConverter?
    /// Records while the pilot talks over the broadcast.
    @ObservationIgnored private var microphone: PhoneMicrophone?
    /// Saves the broadcast on the phone. Started and finished on the command queue.
    @ObservationIgnored private let recorder = BroadcastRecorder()
    @ObservationIgnored let youtube = YouTubeBroadcastManager.shared
    @ObservationIgnored let facebook = FacebookBroadcastManager.shared
    @ObservationIgnored private var liveAttempts: [String: UUID] = [:]
    @ObservationIgnored private var liveFailures: [String: UiText] = [:]
    /// The delay chosen when the broadcast's first platform went live; the others it adds use it
    /// too, so every platform of one broadcast is as far behind the drone (the setting applies
    /// from the next broadcast).
    @ObservationIgnored private var broadcastDelay = StreamDelay.default
    /// When a broadcast that went well has earned the question for a store rating.
    @ObservationIgnored private(set) var review = ReviewMoment()
    @ObservationIgnored private let profileStore: DestinationProfileStore
    @ObservationIgnored private let networkWatch = NetworkWatch()

    init(profileStore: DestinationProfileStore = DestinationProfileStore()) {
        self.profileStore = profileStore
        Task { [weak self] in
            guard let self else { return }
            do { try await youtube.recoverOnce() }
            catch { state.notice = RelayNotice(title: .tr("youtube_error_end"), message: .tr("youtube_error_end")) }
        }
        Task { [weak self] in
            guard let self else { return }
            do { try await facebook.recoverOnce() }
            catch { state.notice = RelayNotice(title: .tr("facebook_error_end"), message: .tr("facebook_error_end")) }
        }
    }

    var phase: BridgePhase { bridgePhase(state) }

    // MARK: Receiver

    /**
     * Opens the receiver; with `testVideo` the picked file plays in place of DJI Fly, and with
     * `restart` a receiver that stopped on an error opens again (never while a broadcast is on).
     */
    func startReceiver(testVideo: TestVideoSelection? = nil, restart: Bool = false) {
        if restart && receiverStarted {
            if state.isLive { return }
            stopTestVideoWork()
            state.snapshot = RelaySnapshot(status: "starting")
            commands.async {
                // A new run of the relay's black box: keep the one that ended.
                BlackBox.save()
                BlackBox.rotate()
                _ = NativeRelay.startReceiver()
            }
        } else if !receiverStarted {
            receiverStarted = true
            receiverRun += 1
            let run = receiverRun
            // A note from before, such as a broadcast iOS ended in the background, stays up.
            state = RelayUiState(isActive: true, snapshot: RelaySnapshot(status: "starting"), notice: state.notice)
            commands.async { [weak self, recorder] in
                // Recordings an app iOS closed left behind, before a new broadcast adds its own.
                let leftovers = recorder.leftovers()
                if !leftovers.isEmpty {
                    Task { @MainActor in self?.showRecordingEnd(await recorder.save(leftovers)) }
                }
                BlackBox.rotate()
                let error = NativeRelay.startReceiver()
                Task { @MainActor in
                    // Stopped (or stopped and started again) meanwhile: this start is history.
                    guard let self, self.receiverRun == run else { return }
                    if let error {
                        self.receiverStarted = false
                        self.state = RelayUiState(isActive: false, snapshot: RelaySnapshot(status: "error", error: nativeError(error)))
                    } else {
                        self.startPolling()
                    }
                }
            }
        }
        if let testVideo { startTestVideo(testVideo) }
    }

    /**
     * The broadcast reports for the share sheet. Saved on the command queue like every other
     * save and rotation, so a receiver starting or stopping meanwhile cannot slip in between
     * reading the relay's black box and writing it.
     */
    func reportFiles() async -> [URL] {
        await withCheckedContinuation { continuation in
            commands.async { continuation.resume(returning: BlackBox.filesToShare()) }
        }
    }

    /**
     * Closes the receiver and ends any broadcast; `notice` says why, when it was not asked for.
     * The returned task ends once the relay has stopped and YouTube and Facebook were told.
     */
    @discardableResult
    func stop(notice: RelayNotice? = nil) -> Task<Void, Never> {
        if state.isLive {
            broadcastEnded(notice)
            UiPreferences().openBroadcast = nil
        }
        let attempts = liveAttempts
        liveAttempts.removeAll()
        liveFailures.removeAll()
        stopTestVideoWork()
        stopMicrophone()
        pollTask?.cancel()
        pollTask = nil
        let wasStarted = receiverStarted
        receiverStarted = false
        receiverRun += 1
        receiverListening = false
        state = RelayUiState(
            isActive: false,
            snapshot: RelaySnapshot(status: "stopped", receivedBytes: state.snapshot.receivedBytes),
            notice: notice
        )
        let stopped = wasStarted ? queued {
            NativeRelay.stop()
            BlackBox.save()
        } : nil
        // Told after the relay sent the seconds it still held, or those would be cut off.
        let ended = finishRemote(attempts, after: stopped)
        let recorded = finishRecording()
        return Task {
            await ended.value
            await recorded.value
        }
    }

    /// Completes the recording, if there is one, and moves it to Photos. Queued after the calls
    /// that end the platforms: completing a long one may take a moment.
    @discardableResult
    private func finishRecording(minimumMs: UInt64 = 0) -> Task<Void, Never> {
        let (results, report) = AsyncStream<(end: RecordingEnd, files: [String])>.makeStream()
        commands.async { [recorder] in
            report.yield(recorder.finish(minimumMs: minimumMs))
            report.finish()
        }
        return Task { [weak self, recorder] in
            for await result in results {
                let saved = await recorder.save(result.files)
                // What cut it short matters more than that the rest was saved.
                self?.showRecordingEnd([.nothing, .saved].contains(result.end) ? saved : result.end)
            }
        }
    }

    private func showRecordingEnd(_ end: RecordingEnd) {
        let notice: RelayNotice
        switch end {
        case .nothing: return
        case .saved: notice = RelayNotice(title: .tr("record_saved_title"), message: .tr("record_saved_message"), good: true)
        case .notAllowed: notice = RelayNotice(title: .tr("record_broadcast"), message: .tr("ios_record_permission"))
        case .storageFull: notice = RelayNotice(title: .tr("record_stopped_title"), message: .tr("record_storage_message"))
        case .failed: notice = RelayNotice(title: .tr("record_stopped_title"), message: .tr("record_failed_message"))
        }
        // A problem already on screen matters more than good news.
        if state.notice == nil || !notice.good { state.notice = notice }
    }

    /// Queues `work` on the command queue now, in order with every other native call; the task
    /// ends once it has run.
    private func queued(_ work: @escaping @Sendable () -> Void) -> Task<Void, Never> {
        let (done, finish) = AsyncStream<Void>.makeStream()
        commands.async {
            work()
            finish.finish()
        }
        return Task { for await _ in done {} }
    }

    private func startPolling() {
        pollTask?.cancel()
        pollTask = Task { [weak self] in
            var previous = RelaySnapshot()
            var lastSaved = ContinuousClock.now
            while !Task.isCancelled {
                let snapshot: RelaySnapshot
                do {
                    snapshot = try RelaySnapshot.fromJson(NativeRelay.snapshotJson())
                } catch {
                    snapshot = RelaySnapshot(status: "error", error: .withCause("error_internal", error))
                }
                guard let self, !Task.isCancelled else { return }
                logInterruptions(previous, snapshot)
                let takenOver = snapshot.sourceTakeovers > previous.sourceTakeovers
                previous = snapshot
                running(snapshot)
                let recording = recorder.poll()
                if recording?.cutShort == true { finishRecording() }
                let recordingNow = state.isLive && recording?.state == "recording"
                if state.recording != recordingNow { state.recording = recordingNow }
                if takenOver && state.notice == nil {
                    state.notice = RelayNotice(title: .tr("takeover_title"), message: .tr("takeover_message"))
                }
                // So a run iOS ended in the background still leaves its report.
                if ContinuousClock.now - lastSaved >= BlackBox.saveInterval {
                    lastSaved = ContinuousClock.now
                    if state.isLive { rememberBroadcast() }
                    commands.async { BlackBox.save() }
                }
                try? await Task.sleep(for: .milliseconds(500))
            }
        }
    }

    private func running(_ snapshot: RelaySnapshot) {
        receiverListening = ["listening", "connected", "publishing"].contains(snapshot.status)
        review.watched(
            delivering: state.isLive && state.testVideoName == nil && snapshot.status == "publishing"
                && liveOutputStatuses.contains(snapshot.outputStatus),
            troubled: state.isLive && snapshot.outputs.contains { $0.reconnectAttempts > 0 || $0.uplinkShort },
            now: ProcessInfo.processInfo.systemUptime
        )
        var next = state
        next.isActive = true
        next.snapshot = snapshot
        if !state.isLive || snapshot.status != "publishing" {
            next.liveSince = nil
        } else if state.liveSince == nil && liveOutputStatuses.contains(snapshot.outputStatus) {
            next.liveSince = ProcessInfo.processInfo.systemUptime
        }
        if next != state { state = next }
    }

    /**
     * Leaves a line in the log for each pause or reconnect of the drone's stream and each change
     * of a platform's state, so a capture shows which side a gap in the broadcast came from.
     * Only codes and counts: never an address or a key.
     */
    private func logInterruptions(_ previous: RelaySnapshot, _ snapshot: RelaySnapshot) {
        if snapshot.stalls > previous.stalls {
            Logger.bridge.info("Drone video paused (\(snapshot.stalls) so far, longest \(snapshot.longestStallMs) ms, \(snapshot.recentInterruptions) in the last minute)")
        }
        if snapshot.sourceReconnects > previous.sourceReconnects {
            Logger.bridge.info("DJI Fly reconnected (\(snapshot.sourceReconnects) so far)")
        }
        for output in snapshot.outputs {
            let before = previous.output(output.id)?.status
            if output.status != before {
                let reason = output.reason.map { " (\($0))" } ?? ""
                Logger.bridge.info("Platform \(String(output.id.prefix(8)), privacy: .public): \(before ?? "added", privacy: .public) -> \(output.status, privacy: .public)\(reason, privacy: .public), \(output.droppedFrames) frames skipped so far")
            }
        }
    }

    // MARK: Broadcast

    /// Adds `profileIds` to the broadcast. A platform that fails is reported; the others go on.
    /// `title` is the broadcast's, for the platforms the app sets up itself.
    func goLive(_ profileIds: [String], title: String? = nil) {
        guard !profileIds.isEmpty else {
            state.notice = RelayNotice(title: .tr("go_live_failed"), message: .tr("pick_platform_first"))
            return
        }
        if !receiverStarted { startReceiver() }
        let added = profileIds.filter { !state.liveProfileIds.contains($0) }
        guard !added.isEmpty else { return }
        if !state.isLive {
            broadcastDelay = UiPreferences().streamDelay
            if UiPreferences().recordBroadcasts { commands.async { [recorder] in recorder.start() } }
            review.started()
        }
        let delay = broadcastDelay
        state.liveProfileIds += added
        rememberBroadcast()
        state.notice = nil
        liveFailures.removeAll()
        for profileId in added {
            let owner = UUID()
            liveAttempts[profileId] = owner
            Task { [weak self] in
                guard let self else { return }
                do {
                    guard let profile = try profileStore.load().profiles.first(where: { $0.id == profileId }) else {
                        throw DestinationProfileError("profile_error_not_found")
                    }
                    let credentials: DestinationCredentials
                    if profile.facebook != nil {
                        // Facebook's stream URL belongs to this one live video; it is never stored.
                        let broadcastTitle = title ?? initialBroadcastTitle(saved: nil, profiles: [profile])
                        credentials = try await facebook.prepare(profile, title: broadcastTitle, owner: owner)
                    } else {
                        try await youtube.prepare(profile, title: title, owner: owner)
                        credentials = try profileStore.credentials(profileId)
                    }
                    guard liveAttempts[profileId] == owner else {
                        finishRemote([profileId: owner])
                        return
                    }
                    commands.async { [weak self] in
                        let problem = NativeRelay.goLive(
                            outputId: profileId,
                            serverUrl: credentials.serverUrl,
                            streamKey: credentials.streamKey,
                            delayMs: delay.millis
                        ).map(nativeError)
                        if let problem {
                            Task { @MainActor in self?.goLiveFailed(profileId, owner: owner, error: problem) }
                        }
                    }
                } catch {
                    goLiveFailed(profileId, owner: owner, error: error is FacebookError ? facebookErrorText(error) : youTubeErrorText(error))
                }
            }
        }
    }

    private func goLiveFailed(_ profileId: String, owner: UUID, error: UiText) {
        finishRemote([profileId: owner])
        guard liveAttempts[profileId] == owner else { return }
        liveAttempts[profileId] = nil
        state.liveProfileIds.removeAll { $0 == profileId }
        rememberBroadcast()
        if !state.isLive {
            state.liveSince = nil
            review.done()
            // A start that failed leaves no recording of a few seconds.
            finishRecording(minimumMs: 10_000)
        }
        let kind = (try? profileStore.load().profiles.first { $0.id == profileId })?.kind
        liveFailures[profileId] = kind.map { .tr("named_error", .text($0.nameText), .text(error)) } ?? error
        state.notice = RelayNotice(title: .tr("go_live_failed"),
            message: .joined(liveFailures.keys.sorted().compactMap { liveFailures[$0] }, separator: "\n"))
    }

    /// Ends the broadcast on `profileId`, or on every platform when nil; the drone stays connected.
    func endLive(_ profileId: String? = nil, notice: RelayNotice? = nil) {
        let ended = profileId.map { id in state.liveProfileIds.filter { $0 == id } } ?? state.liveProfileIds
        guard !ended.isEmpty else { return }
        var attempts: [String: UUID] = [:]
        for id in ended { attempts[id] = liveAttempts.removeValue(forKey: id) }
        state.liveProfileIds.removeAll(where: ended.contains)
        rememberBroadcast()
        if !state.isLive {
            broadcastEnded(notice)
            state.liveSince = nil
            // The broadcast is over: the phone stops listening too (the pilot turns it on again
            // for the next one), so it never records unseen between flights.
            stopMicrophone()
        }
        state.notice = notice
        let stillLive = state.isLive
        let sent = queued { NativeRelay.endLive(outputId: stillLive ? profileId : nil) }
        // Told after the relay sent the seconds it still held, or those would be cut off.
        finishRemote(attempts, after: sent)
        if !stillLive { finishRecording() }
    }

    /// Notes on disk which platforms the broadcast is on, or that it is over (see OpenBroadcast).
    private func rememberBroadcast() {
        UiPreferences().openBroadcast = state.isLive ? OpenBroadcast(profileIds: state.liveProfileIds, seenAt: .now) : nil
    }

    /// A broadcast that iOS or an error cut short is no moment to ask for a rating.
    private func broadcastEnded(_ notice: RelayNotice?) {
        let broken = state.snapshot.status == "error" || ["reconnecting", "error"].contains(state.snapshot.outputStatus)
        review.ended(well: notice == nil && !broken, now: ProcessInfo.processInfo.systemUptime)
    }

    /// Whether to ask for a store rating now; the answer is yes once per broadcast.
    func takeReviewMoment() -> Bool {
        defer { review.done() }
        return review.isDue(now: ProcessInfo.processInfo.systemUptime)
    }

    /**
     * Ends what the app created on YouTube or Facebook for these attempts; each has at most one.
     * Each end takes its place in its platform's lane now, so a new start of the same platform
     * comes after it, and waits there for `drained`. The returned task ends when `drained` and
     * every end are done.
     */
    @discardableResult
    private func finishRemote(_ attempts: [String: UUID], after drained: Task<Void, Never>? = nil) -> Task<Void, Never> {
        var work: [Task<Void, Never>] = []
        for (id, owner) in attempts {
            let youtubeEnd = youtube.finishQueued(profileId: id, owner: owner, after: drained)
            let facebookEnd = facebook.finishQueued(profileId: id, owner: owner, after: drained)
            work.append(Task { [weak self] in
                if case .failure = await youtubeEnd.result {
                    self?.state.notice = RelayNotice(title: .tr("youtube_error_end"), message: .tr("youtube_error_end"))
                }
            })
            work.append(Task { [weak self] in
                if case .failure = await facebookEnd.result {
                    self?.state.notice = RelayNotice(title: .tr("facebook_error_end"), message: .tr("facebook_error_end"))
                }
            })
        }
        return Task {
            await drained?.value
            for task in work { await task.value }
        }
    }

    // MARK: Microphone

    /// The pilot's voice from the phone in place of DJI Fly's audio, or DJI Fly's audio again.
    /// The caller has the microphone permission.
    func setMicrophone(_ on: Bool) {
        guard on != (microphone != nil), receiverStarted || !on else { return }
        guard on else {
            stopMicrophone()
            return
        }
        // Weak: the microphone keeps this callback, which must not keep the microphone.
        weak var started: PhoneMicrophone?
        let phoneMicrophone = PhoneMicrophone { [weak self] message in
            guard let self, self.microphone === started else { return }
            self.microphone = nil
            self.state.microphoneOn = false
            self.state.notice = RelayNotice(title: .tr("phone_mic"), message: message)
        }
        started = phoneMicrophone
        do {
            try phoneMicrophone.start()
        } catch {
            Logger.bridge.error("The phone's microphone could not start: \(error.localizedDescription, privacy: .public)")
            phoneMicrophone.stop()
            state.notice = RelayNotice(title: .tr("phone_mic"), message: .tr("phone_mic_failed", .string(error.localizedDescription)))
            return
        }
        microphone = phoneMicrophone
        state.microphoneOn = true
    }

    private func stopMicrophone() {
        microphone?.stop()
        microphone = nil
        state.microphoneOn = false
    }

    func dismissNotice() {
        state.notice = nil
    }

    // MARK: Test video

    /// Plays the picked video in place of DJI Fly, converted first to what DJI Fly sends when needed.
    private func startTestVideo(_ video: TestVideoSelection) {
        stopTestVideoWork()
        state.testVideoName = testVideoLabel(displayName: video.displayName, durationMs: video.durationMs)
        state.testVideoConverting = video.convert ? 0 : nil
        state.notice = nil
        let converter = video.convert ? TestVideoConverter() : nil
        self.converter = converter
        testVideoTask = Task { [weak self] in
            do {
                var url = video.url
                if let converter {
                    do {
                        url = try await converter.convert(source: video.url) { percent in
                            // A late percent of a conversion that was replaced shows nothing.
                            guard let self, self.converter === converter else { return }
                            self.state.testVideoConverting = percent
                        }
                    } catch is CancellationError {
                        return
                    } catch {
                        Logger.bridge.warning("The test video could not be converted: \(error.localizedDescription, privacy: .public)")
                        throw TestVideoError("test_video_convert_failed")
                    }
                    self?.state.testVideoConverting = nil
                }
                try await self?.awaitReceiver()
                try await TestVideoStreamer(url: url).run()
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled, let self else { return }
                let detail = (error as? TestVideoError)?.text ?? .tr("test_video_failed", .string(error.localizedDescription))
                testVideoFailed(RelayNotice(title: .tr("test_video_stopped"), message: detail))
            }
        }
    }

    private func testVideoFailed(_ notice: RelayNotice) {
        testVideoTask = nil
        converter = nil
        state.testVideoName = nil
        state.testVideoConverting = nil
        state.notice = notice
    }

    private func awaitReceiver() async throws {
        let deadline = ContinuousClock.now + .seconds(5)
        while !receiverListening {
            if ContinuousClock.now > deadline { throw TestVideoError("test_video_receiver_not_ready") }
            try await Task.sleep(for: .milliseconds(50))
        }
    }

    func stopTestVideo() {
        stopTestVideoWork()
        state.testVideoName = nil
        state.testVideoConverting = nil
    }

    /// Ends what the test video is doing, converting or playing.
    private func stopTestVideoWork() {
        converter?.cancel()
        converter = nil
        testVideoTask?.cancel()
        testVideoTask = nil
    }
}

// MARK: - Network

/**
 * A platform that could not be reached waits up to 15 s between tries; when the phone gets
 * another network (Wi-Fi to mobile data, or its connection back) the relay tries at once.
 * A platform that is connected is given up sooner if it stops taking data. Runs for the app's lifetime.
 */
final class NetworkWatch: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    /// The monitor's queue only.
    private var last: (satisfied: Bool, interfaces: [String])?

    init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let now = (satisfied: path.status == .satisfied, interfaces: path.availableInterfaces.map(\.name))
            // The first update is the network the phone already has.
            defer { self.last = now }
            guard let last = self.last, now.satisfied, !last.satisfied || last.interfaces != now.interfaces else { return }
            NativeRelay.networkChanged()
        }
        monitor.start(queue: DispatchQueue(label: "network-watch"))
    }

    deinit { monitor.cancel() }
}

// MARK: - Background

/**
 * iOS suspends an app shortly after it leaves the screen, which would freeze the receiver and
 * every platform connection. While the picture plays in Picture in Picture the app keeps
 * running; otherwise it gets the usual short grace period, warns with a notification before it
 * runs out, and then ends the broadcast cleanly rather than letting the platforms time out.
 * The shutdown starts `shutdownTime` before iOS's deadline, so the relay can send what it still
 * holds, save its report and tell YouTube and Facebook before the app is suspended.
 */
@MainActor
final class BackgroundGuard {
    private var task: UIBackgroundTaskIdentifier = .invalid
    private var deadline: Task<Void, Never>?
    private var onExpire: (@MainActor () -> Task<Void, Never>?)?

    /// The relay's drain (at most 4 s) and the platforms' end requests fit in this.
    private static let shutdownTime: Double = 10
    /// The warning comes this long before the shutdown, while there is time to come back.
    private static let warningLead: Double = 10

    /**
     * The app went to the background; `onExpire` runs before iOS suspends it and returns the
     * shutdown it started, if any: the app stays awake until that finishes or iOS's time is up.
     */
    func begin(warn: Bool, onExpire: @escaping @MainActor () -> Task<Void, Never>?) {
        end()
        self.onExpire = onExpire
        task = UIApplication.shared.beginBackgroundTask(withName: "relay") { [weak self] in
            MainActor.assumeIsolated {
                // Out of time: a shutdown not started yet starts now, whatever of it is left is too late.
                _ = self?.expire()
                self?.end()
            }
        }
        let remaining = min(UIApplication.shared.backgroundTimeRemaining, 30)
        let shutdownAt = max(1, remaining - Self.shutdownTime)
        let warnAt = warn ? max(0.5, shutdownAt - Self.warningLead) : nil
        deadline = Task { [weak self] in
            if let warnAt {
                try? await Task.sleep(for: .seconds(warnAt))
                guard !Task.isCancelled else { return }
                let content = UNMutableNotificationContent()
                content.title = tr("ios_background_warning_title")
                content.body = tr("ios_background_warning_body")
                content.interruptionLevel = .timeSensitive
                try? await UNUserNotificationCenter.current().add(
                    UNNotificationRequest(identifier: "background-warning", content: content, trigger: nil)
                )
            }
            try? await Task.sleep(for: .seconds(shutdownAt - (warnAt ?? 0)))
            guard !Task.isCancelled, let shutdown = self?.expire() else {
                if !Task.isCancelled { self?.end() }
                return
            }
            await shutdown.value
            guard !Task.isCancelled else { return }
            self?.end()
        }
    }

    /// Runs `onExpire` once.
    private func expire() -> Task<Void, Never>? {
        guard let onExpire else { return nil }
        self.onExpire = nil
        return onExpire()
    }

    func end() {
        onExpire = nil
        deadline?.cancel()
        deadline = nil
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ["background-warning"])
        if task != .invalid {
            UIApplication.shared.endBackgroundTask(task)
            task = .invalid
        }
    }
}
