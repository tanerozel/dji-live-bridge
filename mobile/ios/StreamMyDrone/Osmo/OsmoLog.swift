import Foundation

/**
 * What happened on the way to the camera's picture, for the broadcast report: a camera that never
 * connects leaves nothing in the relay's own report (BlackBox). Steps, times and the camera's
 * short answers only; never the network's name, its password, an address or what the app sent.
 */
enum OsmoLog {
    private static let keep = 400
    private static let queue = DispatchQueue(label: "com.streammydrone.app.osmo-log", qos: .utility)

    static var file: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("black-box", isDirectory: true)
            .appendingPathComponent("stream-my-drone-osmo.txt")
    }

    static func add(_ text: String) {
        let line = "\(Date().ISO8601Format(.iso8601(timeZone: .gmt, includingFractionalSeconds: true))) \(text)"
        queue.async {
            var lines = ((try? String(contentsOf: file, encoding: .utf8)) ?? "").split(separator: "\n").map(String.init)
            lines = lines.suffix(keep - 1) + [line]
            try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? Data((lines.joined(separator: "\n") + "\n").utf8).write(to: file, options: .atomic)
        }
    }

    /// Waits for the lines still being written.
    static func flush() { queue.sync {} }

    /// An answer for the log: short ones hold a result code; of a long one only the length is kept.
    static func describe(_ message: OsmoMessage) -> String {
        let body = message.payload.count <= 8
            ? message.payload.map { String(format: "%02x", $0) }.joined()
            : "\(message.payload.count) bytes"
        return String(format: "type %06x id %04x ", message.type, message.id) + "[\(body)]"
    }
}
