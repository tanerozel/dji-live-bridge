import AVFoundation
import XCTest
@testable import StreamMyDrone

/// The recorder with the real relay library, without a drone.
final class BroadcastRecorderTests: XCTestCase {
    private var folder = URL.temporaryDirectory

    override func setUp() {
        folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: folder)
    }

    private func names() -> [String] {
        ((try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []).sorted()
    }

    func testABroadcastWithoutAPictureLeavesNothing() {
        let recorder = BroadcastRecorder(folder: folder)
        recorder.start()
        XCTAssertEqual(names().count, 2)
        XCTAssertEqual(recorder.poll()?.state, "waiting")
        XCTAssertEqual(recorder.poll()?.needsFile, false)
        XCTAssertEqual(recorder.leftovers(), [], "a running recording is not a leftover")
        let result = recorder.finish()
        XCTAssertEqual(result.end, .nothing)
        XCTAssertEqual(names(), [])
        XCTAssertNil(recorder.poll())
    }

    func testWhatAClosedAppLeftIsCompleted() async throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        // Two seconds at 25 fps, as the relay leaves them when iOS closes the app.
        let config: [UInt8] = [
            1, 0x64, 0, 0x1F, 0xFF, 0xE1, 0, 0x19, 0x67, 0x64, 0, 0x1F, 0xAC, 0xD9, 0x40, 0x50, 5, 0xBB, 1, 0x10, 0, 0, 3, 0,
            0x10, 0, 0, 3, 3, 0xC0, 0xF1, 0x83, 0x19, 0x60, 1, 0, 6, 0x68, 0xEB, 0xE3, 0xCB, 0x22, 0xC0,
        ]
        func number(_ value: UInt32) -> [UInt8] { withUnsafeBytes(of: value.bigEndian, Array.init) }
        var index = Array("SMDR1\n".utf8) + number(3_900_000_000) + Array("V".utf8) + number(UInt32(config.count)) + config
        var media = [UInt8](repeating: 0, count: 48)
        for frame in 0..<50 {
            index += Array("v".utf8) + [frame % 25 == 0 ? 1 : 0] + number(6) + number(UInt32(frame * 40)) + number(0)
            media += [0, 0, 0, 2, 9, 9]
        }
        let video = folder.appending(path: "cut.mp4")
        try Data(media).write(to: video)
        try Data(index).write(to: folder.appending(path: "cut.idx"))
        // One in reserve that was never used, and one that only waits for Photos.
        try Data().write(to: folder.appending(path: "spare.mp4"))
        try Data().write(to: folder.appending(path: "spare.idx"))
        try Data([1]).write(to: folder.appending(path: "waiting.mp4"))

        XCTAssertEqual(BroadcastRecorder(folder: folder).leftovers().sorted(), ["cut", "waiting"])
        XCTAssertEqual(names(), ["cut.mp4", "waiting.mp4"])
        let asset = AVURLAsset(url: video)
        let duration = try await asset.load(.duration)
        XCTAssertEqual(duration.seconds, 2, accuracy: 0.01)
        let tracks = try await asset.loadTracks(withMediaType: .video)
        let size = try await XCTUnwrap(tracks.first).load(.naturalSize)
        XCTAssertEqual(size, CGSize(width: 1280, height: 720))
    }
}
