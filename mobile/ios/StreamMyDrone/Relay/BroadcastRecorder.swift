import Foundation
import os
import Photos

/// What became of a recording.
enum RecordingEnd: Equatable, Sendable {
    case nothing, saved, notAllowed, storageFull, failed
}

/// The relay's report on a recording (see relay-core's recording.rs).
struct RecordingStatus: Decodable, Sendable {
    struct RecordedFile: Decodable, Sendable {
        let name: String
        let durationMs: UInt64
        let failed: Bool
    }

    let state: String
    let needsFile: Bool
    let recordedMs: UInt64
    let files: [RecordedFile]

    /// It ended by itself, not because the broadcast did.
    var cutShort: Bool { ["storage_full", "failed"].contains(state) }
}

/**
 * Saves the broadcast in Photos. The relay writes the files in the app's own folder, each with an
 * index file until it is complete; a complete one moves to Photos. What is still in the folder
 * at the next start (iOS closed the app, or adding to Photos was not allowed) is completed and
 * moved then.
 */
final class BroadcastRecorder: Sendable {
    private let folder: URL
    private let running = OSAllocatedUnfairLock(initialState: false)
    /// Files being moved to Photos, so a start of the receiver meanwhile leaves them alone.
    private let moving = OSAllocatedUnfairLock(initialState: Set<String>())

    init(folder: URL = URL.applicationSupportDirectory.appending(path: "Recordings")) {
        self.folder = folder
    }

    func start() {
        guard NativeRelay.recordStart() == nil else { return }
        running.withLock { $0 = true }
        _ = poll()
    }

    /// Provides the next file when one is needed; the state, or nil when nothing is recorded.
    func poll() -> RecordingStatus? {
        guard running.withLock({ $0 }), let status = Self.status() else { return nil }
        if status.needsFile { addFile() }
        return status
    }

    /// Ends the recording: how it ended, and the names of the complete files, for `save`. One
    /// shorter than `minimumMs` is deleted.
    func finish(minimumMs: UInt64 = 0) -> (end: RecordingEnd, files: [String]) {
        guard running.withLock({ on in defer { on = false }; return on }) else { return (.nothing, []) }
        NativeRelay.recordStop()
        guard let status = Self.status() else { return (.failed, []) }
        var files: [String] = []
        for file in status.files where !file.failed {
            if file.durationMs == 0 || status.recordedMs < minimumMs {
                delete(file.name)
            } else {
                try? FileManager.default.removeItem(at: index(file.name))
                files.append(file.name)
            }
        }
        let end: RecordingEnd = switch status.state {
        case "storage_full": .storageFull
        case "failed": .failed
        default: status.files.contains(where: \.failed) ? .failed : files.isEmpty ? .nothing : .saved
        }
        return (end, files)
    }

    /// Completes what a start of the app left behind and returns it, for `save`. Runs before a
    /// new recording starts.
    func leftovers() -> [String] {
        guard !running.withLock({ $0 }),
              let found = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) else { return [] }
        let busy = moving.withLock { $0 }
        return found.filter { $0.pathExtension == "mp4" }.map { $0.deletingPathExtension().lastPathComponent }.filter { name in
            if busy.contains(name) { return false }
            guard FileManager.default.fileExists(atPath: index(name).path) else { return true }
            let length = NativeRelay.recordRecover(path: media(name).path, indexPath: index(name).path)
            if length == 0 { delete(name) }
            if length > 0 { try? FileManager.default.removeItem(at: index(name)) }
            return length > 0
        }
    }

    /// Moves complete files to Photos.
    func save(_ names: [String]) async -> RecordingEnd {
        guard !names.isEmpty else { return .nothing }
        moving.withLock { $0.formUnion(names) }
        defer { moving.withLock { $0.subtract(names) } }
        guard await Self.askPermission() else { return .notAllowed }
        var end = RecordingEnd.saved
        for name in names {
            let file = media(name)
            do {
                try await PHPhotoLibrary.shared().performChanges {
                    let options = PHAssetResourceCreationOptions()
                    options.shouldMoveFile = true
                    let request = PHAssetCreationRequest.forAsset()
                    request.addResource(with: .video, fileURL: file, options: options)
                }
                try? FileManager.default.removeItem(at: file)
            } catch {
                Logger.bridge.error("A recording did not reach Photos: \((error as NSError).code)")
                end = .failed
            }
        }
        return end
    }

    /// Whether the app may add videos to Photos; iOS asks the first time.
    static func askPermission() async -> Bool {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        return status == .authorized || status == .limited
    }

    /// Under 2 GB the recording may end early (the relay ends it at 500 MB).
    static var lowSpace: Bool {
        let free = try? FileManager.default.attributesOfFileSystem(forPath: NSHomeDirectory())[.systemFreeSize] as? Int64
        return (free ?? .max) < 2_000_000_000
    }

    private static func status() -> RecordingStatus? {
        try? JSONDecoder().decode(RecordingStatus.self, from: NativeRelay.recordStatusJson())
    }

    private func addFile() {
        var folder = folder
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        // Gigabytes on their way to Photos do not belong in the phone's backup.
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        let name = UUID().uuidString
        if !NativeRelay.recordAddFile(name: name, path: media(name).path, indexPath: index(name).path) { delete(name) }
    }

    private func delete(_ name: String) {
        try? FileManager.default.removeItem(at: media(name))
        try? FileManager.default.removeItem(at: index(name))
    }

    private func media(_ name: String) -> URL { folder.appending(path: name + ".mp4") }
    private func index(_ name: String) -> URL { folder.appending(path: name + ".idx") }
}
