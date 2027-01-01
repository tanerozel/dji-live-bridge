import Foundation
import SwiftUI
import UIKit

/**
 * The relay's black box on disk, so a broadcast that stuttered can be sent to support
 * afterwards. It says, second by second, whether DJI Fly's stream paused, whether the phone's
 * upload kept up with each platform and why frames were skipped (see relay-core's
 * diagnostics.rs). No stream key or address is in it.
 *
 * The last `keep` receiver runs are kept: the newest is written every minute while the receiver
 * runs and once more when it stops; starting the receiver again moves the older ones down.
 * Called on the relay's command queue only (RelayController), so saving, rotating and the
 * receiver starting or stopping never interleave; never on the main thread.
 */
enum BlackBox {
    private static let keep = 3
    /// Written every this often while the receiver runs, so an app iOS ended still leaves one.
    static let saveInterval: Duration = .seconds(60)
    private static let lock = NSLock()

    private static var directory: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("black-box", isDirectory: true)
    }

    private static func file(_ index: Int) -> URL {
        directory.appendingPathComponent("stream-my-drone-black-box-\(index).json")
    }

    /// Call before the receiver starts: the run that ended becomes the second newest.
    static func rotate() {
        lock.withLock {
            let manager = FileManager.default
            guard manager.fileExists(atPath: file(1).path) else { return }
            for index in stride(from: keep - 1, through: 1, by: -1) where manager.fileExists(atPath: file(index).path) {
                try? manager.removeItem(at: file(index + 1))
                try? manager.moveItem(at: file(index), to: file(index + 1))
            }
        }
    }

    /// Writes the current run; a run without a single row yet leaves the files as they are.
    static func save() {
        let relay = NativeRelay.diagnosticsJson()
        guard relay.contains("\"rows\":[{") else { return }
        let document = "{\"app\":\(appInfo()),\"relay\":\(relay)}"
        lock.withLock {
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try Data(document.utf8).write(to: file(1), options: .atomic)
            } catch {
                print("black box not saved: \(error)")
            }
        }
    }

    /// Saves the current run; a copy of every kept one, newest first. Copies, because a
    /// receiver starting while the share sheet is open rotates the kept files under it.
    static func filesToShare() -> [URL] {
        save()
        let manager = FileManager.default
        let shared = manager.temporaryDirectory.appendingPathComponent("black-box-share", isDirectory: true)
        // Copies of earlier shares go once their share sheet is surely closed.
        let old = (try? manager.contentsOfDirectory(at: shared, includingPropertiesForKeys: [.creationDateKey])) ?? []
        for folder in old {
            let created = (try? folder.resourceValues(forKeys: [.creationDateKey]))?.creationDate ?? .distantPast
            if created < Date().addingTimeInterval(-3600) { try? manager.removeItem(at: folder) }
        }
        let folder = shared.appendingPathComponent(UUID().uuidString, isDirectory: true)
        guard (try? manager.createDirectory(at: folder, withIntermediateDirectories: true)) != nil else { return [] }
        OsmoLog.flush()
        var originals = (1...keep).map(file) + [OsmoLog.file]
        #if DEBUG
        originals.append(EncodeProbe.file)
        #endif
        return originals.compactMap { original in
            let copy = folder.appendingPathComponent(original.lastPathComponent)
            return (try? manager.copyItem(at: original, to: copy)) != nil ? copy : nil
        }
    }

    /// What the relay cannot know: the app, the phone, and which platform each output id is.
    private static func appInfo() -> String {
        let bundle = Bundle.main.infoDictionary ?? [:]
        let version = "\(bundle["CFBundleShortVersionString"] as? String ?? "") (\(bundle["CFBundleVersion"] as? String ?? ""))"
        var platforms: [String: String] = [:]
        for profile in (try? DestinationProfileStore().load().profiles) ?? [] {
            platforms[profile.id] = profile.kind.rawValue
        }
        let info: [String: Any] = [
            "platform": "ios",
            "appVersion": version,
            "device": deviceModel(),
            "osVersion": ProcessInfo.processInfo.operatingSystemVersionString,
            "savedUnixMs": Int64(Date().timeIntervalSince1970 * 1000),
            "outputs": platforms,
        ]
        let data = (try? JSONSerialization.data(withJSONObject: info, options: [.sortedKeys])) ?? Data("{}".utf8)
        return String(decoding: data, as: UTF8.self)
    }

    /// The hardware model, such as "iPhone16,1".
    private static func deviceModel() -> String {
        var system = utsname()
        uname(&system)
        return withUnsafeBytes(of: &system.machine) { bytes in
            String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
        }
    }
}

/// The files of a broadcast report, ready for the share sheet.
struct ReportShare: Identifiable {
    let id = UUID()
    let files: [URL]
}

/// The system share sheet for `items`.
struct ActivityView: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
