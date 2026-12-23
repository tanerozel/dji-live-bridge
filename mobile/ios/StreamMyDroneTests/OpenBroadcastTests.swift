import XCTest
@testable import StreamMyDrone

final class OpenBroadcastTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_000_000)
    private lazy var open = OpenBroadcast(profileIds: ["a", "b"], seenAt: start)

    func testOnlyARecentBroadcastOnPlatformsStillSavedCanGoOn() {
        XCTAssertEqual(open.resumable(now: start, saved: ["a", "b", "c"]), ["a", "b"])
        XCTAssertEqual(open.resumable(now: start + OpenBroadcast.validFor, saved: ["b"]), ["b"])
        XCTAssertEqual(open.resumable(now: start + OpenBroadcast.validFor + 1, saved: ["a", "b"]), [])
        // The phone's clock was set back.
        XCTAssertEqual(open.resumable(now: start - 1, saved: ["a", "b"]), [])
    }

    func testItSurvivesBeingStoredAndIsGoneAfterANormalEnd() throws {
        let suite = "open-broadcast-test"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let preferences = UiPreferences(defaults: defaults)
        XCTAssertNil(preferences.openBroadcast)
        preferences.openBroadcast = open
        XCTAssertEqual(preferences.openBroadcast, open)
        preferences.openBroadcast = nil
        XCTAssertNil(preferences.openBroadcast)
    }

    func testATwitchProfileSavedWithTheOldDefaultGoesOutEncrypted() {
        XCTAssertEqual(currentServerUrl(.twitch, "rtmp://live.twitch.tv/app/"), "rtmps://live.twitch.tv/app")
        XCTAssertEqual(currentServerUrl(.twitch, "rtmp://live-fra.twitch.tv/app"), "rtmp://live-fra.twitch.tv/app")
        XCTAssertEqual(currentServerUrl(.custom, "rtmp://live.twitch.tv/app"), "rtmp://live.twitch.tv/app")
    }
}
