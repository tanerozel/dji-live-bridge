#if DEBUG
import Foundation

/**
 * A camera made of code, because the simulator has no Bluetooth: started with `-osmo-demo` the app
 * finds it and it answers like a real one. `-osmo-demo wifi` refuses the network, `approve` waits
 * to be accepted. It sends no picture; publish one to the relay with FFmpeg.
 */
@MainActor
final class OsmoDemoBluetooth: OsmoBluetooth {
    var onEvent: ((OsmoBluetoothEvent) -> Void)?
    static let id = UUID(uuidString: "D0D0D0D0-0000-4000-8000-000000000001")!
    var maxMessage = 182
    var delay = Duration.milliseconds(700)
    var refusesWifi = false
    var asksForApproval = false
    private(set) var sent: [OsmoMessage] = []
    private var run = 0

    static func fromArguments() -> OsmoDemoBluetooth? {
        let arguments = ProcessInfo.processInfo.arguments
        guard let index = arguments.firstIndex(of: "-osmo-demo") else { return nil }
        let demo = OsmoDemoBluetooth()
        let mode = arguments.indices.contains(index + 1) ? arguments[index + 1] : ""
        demo.refusesWifi = mode == "wifi"
        demo.asksForApproval = mode == "approve"
        return demo
    }

    func scan() {
        emit(.found(OsmoFound(id: Self.id, name: "OsmoPocket4P-DEMO", model: .pocket4Pro)))
    }

    func stopScan() {}
    func connect(_: OsmoFound) { emit(.ready) }
    func disconnect() { run += 1 }

    func send(_ message: OsmoMessage) {
        sent.append(message)
        // A start is followed by its confirmation, which answers like a stop and means nothing.
        let payload: Data = switch message.type {
        case 0x450740: asksForApproval ? Data([0x00, 0x02]) : Data([0x00, 0x01])
        case 0x470740: refusesWifi ? Data([0x00, 0x01]) : Data([0x00, 0x00])
        default: Data([0x00])
        }
        emit(.received(OsmoMessage(target: message.target, id: message.id, type: message.type, payload: payload)))
        if message.type == 0x450740 && asksForApproval {
            emit(.received(OsmoMessage(target: message.target, id: 1, type: 0x460740, payload: Data([0x01]))), after: 4)
        }
    }

    private func emit(_ event: OsmoBluetoothEvent, after times: Int = 1) {
        let current = run
        Task {
            try? await Task.sleep(for: delay * times)
            if run == current { onEvent?(event) }
        }
    }
}
#endif
