import XCTest
@testable import StreamMyDrone

/// The Instagram rules, kept the same as the Android app's InstagramCaptureTest and friends.
final class InstagramTests: XCTestCase {
    func testOnlyInstagramsOwnPagesAreCaptured() {
        XCTAssertTrue(instagramCaptureOrigin(URL(string: "https://www.instagram.com/")))
        XCTAssertTrue(instagramCaptureOrigin(URL(string: "https://www.instagram.com/live/producer/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://www.instagram.com/accounts/login/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://www.instagram.com/challenge/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://www.instagram.com/checkpoint")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "http://www.instagram.com/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://instagram.com/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://user@www.instagram.com/")))
        XCTAssertFalse(instagramCaptureOrigin(URL(string: "https://www.instagram.com:8443/")))
        XCTAssertFalse(instagramCaptureOrigin(nil))
    }

    func testThePageStaysOnInstagramAndItsFacebookSignIn() {
        XCTAssertTrue(instagramNavigationAllowed(URL(string: "https://www.instagram.com/accounts/login/")))
        XCTAssertTrue(instagramNavigationAllowed(URL(string: "https://www.facebook.com/login")))
        XCTAssertFalse(instagramNavigationAllowed(URL(string: "https://evil.example/")))
        XCTAssertFalse(instagramNavigationAllowed(URL(string: "instagram://user")))
        XCTAssertFalse(instagramNavigationAllowed(URL(string: "https://www.instagram.com.evil.example/")))
    }

    func testOnlyAnInstagramIngestAndARealKeyAreAccepted() throws {
        XCTAssertEqual(try validateInstagramServer(" rtmps://edgetee-upload-ist1-2.xx.fbcdn.net:443/rtmp/ "),
                       "rtmps://edgetee-upload-ist1-2.xx.fbcdn.net:443/rtmp")
        for bad in ["rtmp://edgetee-upload.xx.fbcdn.net:443/rtmp", "rtmps://example.com:443/rtmp",
                    "rtmps://edgetee-upload.xx.fbcdn.net:443/rtmp/KEY", "rtmps://edgetee-upload.xx.fbcdn.net/rtmp?x=1",
                    "rtmps://user@edgetee-upload.xx.fbcdn.net/rtmp", "https://www.instagram.com/accounts/login"] {
            XCTAssertThrowsError(try validateInstagramServer(bad), bad)
        }
        XCTAssertEqual(try validateInstagramKey(" FB-1234-abcd "), "FB-1234-abcd")
        XCTAssertThrowsError(try validateInstagramKey("********"))
        XCTAssertThrowsError(try validateInstagramKey("----"))
        XCTAssertThrowsError(try validateInstagramKey("a b c d"))
    }

    func testTheUploadUrlIsSplitIntoServerAndKey() {
        let credentials = instagramUploadCredentials("rtmps://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp/1234567890?s_bl=1&a=AbC")
        XCTAssertEqual(credentials?.serverUrl, "rtmps://edgetee-upload-ist2-1.xx.fbcdn.net:443/rtmp")
        XCTAssertEqual(credentials?.streamKey, "1234567890?s_bl=1&a=AbC")
        XCTAssertNil(instagramUploadCredentials("https://edgetee-upload.xx.fbcdn.net/rtmp/123"))
        XCTAssertNil(instagramUploadCredentials("rtmps://example.com:443/rtmp/123"))
        XCTAssertNil(instagramUploadCredentials("rtmps://edgetee-upload.xx.fbcdn.net:443/live/123"))
        XCTAssertNil(instagramUploadCredentials("rtmps://edgetee-upload.xx.fbcdn.net:443/rtmp/********"))
    }

    func testOnlyTheScriptsJsonAnswerAndNumericBroadcastIdsAreAccepted() {
        XCTAssertEqual(decodeInstagramApi(#"{"state":"ok","broadcastId":"1485217853002609"}"#)?["state"] as? String, "ok")
        XCTAssertNil(decodeInstagramApi(String(repeating: "x", count: 17_000)))
        XCTAssertNil(decodeInstagramApi("not json"))
        XCTAssertNil(decodeInstagramApi(42))
        XCTAssertEqual(instagramBroadcastId("1485217853002609"), "1485217853002609")
        for bad: Any? in ["1234", "12/../1", "abc12345", 1485217853002609, nil] { XCTAssertNil(instagramBroadcastId(bad)) }
    }

    func testStartWaitsForVideoAndRetriesOnlyAfterAPause() {
        let request = InstagramPublishRequest(profileId: "p", broadcastId: "12345", deadline: 100)
        XCTAssertTrue(request.valid(now: 10, active: true))
        XCTAssertFalse(request.valid(now: 10, active: false))
        XCTAssertFalse(request.valid(now: 100, active: true))
        XCTAssertFalse(request.videoArrived(now: 10))
        XCTAssertFalse(request.videoArrived(now: 12.9))
        XCTAssertTrue(request.videoArrived(now: 13))
        XCTAssertTrue(request.mayTry(now: 13))
        request.tried(now: 13)
        XCTAssertFalse(request.mayTry(now: 15))
        XCTAssertTrue(request.mayTry(now: 16))
    }

    func testSignInIsRecognisedByTheCookieNameOnly() {
        XCTAssertTrue(instagramSignedInCookies(["csrftoken", "sessionid", "ds_user_id"]))
        XCTAssertFalse(instagramSignedInCookies(["csrftoken", "mid", "oldsessionid"]))
        XCTAssertFalse(instagramSignedInCookies([]))
    }

    func testTheAccountIsReadFromThePageReport() throws {
        let reported = try XCTUnwrap(parseInstagramAccount(["username": "drone.pilot_1", "fullName": "  Drone Pilot ",
                                                             "picture": "https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1"]))
        XCTAssertEqual(reported.account.username, "drone.pilot_1")
        XCTAssertEqual(reported.account.fullName, "Drone Pilot")
        XCTAssertEqual(reported.pictureUrl?.absoluteString, "https://instagram.fist1-1.fna.fbcdn.net/v/p.jpg?oe=1")
        XCTAssertNil(parseInstagramAccount(["username": "bad name"]))
        XCTAssertNil(parseInstagramAccount(["username": String(repeating: "x", count: 31)]))
        XCTAssertNil(parseInstagramAccount(nil))
        XCTAssertNil(parseInstagramAccount(["username": "pilot", "picture": "https://evil.example/p.jpg"])?.pictureUrl)
        XCTAssertTrue(instagramPictureAllowed("https://scontent.cdninstagram.com/p.jpg"))
        for bad in ["http://x.fbcdn.net/p.jpg", "https://fbcdn.net.evil.example/p.jpg", "https://u@x.fbcdn.net/p.jpg",
                    "https://x.fbcdn.net:8443/p.jpg", "file:///x.fbcdn.net"] {
            XCTAssertFalse(instagramPictureAllowed(bad), bad)
        }
    }

    @MainActor
    func testTheStoredAccountSurvivesUntilSignOut() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = InstagramAccountStore(directory: directory)
        XCTAssertNil(store.load())
        let reported = try XCTUnwrap(parseInstagramAccount(["username": "pilot", "fullName": "Pilot"]))
        XCTAssertEqual(store.save(reported) { _ in }.username, "pilot")
        XCTAssertEqual(InstagramAccountStore(directory: directory).load(), InstagramAccount(username: "pilot", fullName: "Pilot"))
        let folder = directory.appendingPathComponent("instagram")
        XCTAssertEqual(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        store.clear()
        XCTAssertNil(InstagramAccountStore(directory: directory).load())
    }

    func testInstagramCountsAsLiveOnlyWithItsOwnConfirmationAndVideo() {
        let confirmation = InstagramPublicationConfirmation(profileId: "p", since: 1)
        let sending = OutputSnapshot(id: "p", status: "forwarding", outboundBytes: 10)
        XCTAssertTrue(instagramConfirmedOutput(profileId: "p", output: sending, confirmation: confirmation))
        XCTAssertFalse(instagramConfirmedOutput(profileId: "p", output: sending, confirmation: nil))
        XCTAssertFalse(instagramConfirmedOutput(profileId: "p", output: OutputSnapshot(id: "p", status: "reconnecting", outboundBytes: 10), confirmation: confirmation))
        XCTAssertFalse(instagramConfirmedOutput(profileId: "p", output: OutputSnapshot(id: "p", status: "forwarding"), confirmation: confirmation))
    }

    func testScriptPlaceholdersGetJavaScriptLiterals() {
        XCTAssertEqual(javaScriptLiteral("a\"b'c</script>"), #""a\"b'c<\/script>""#)
        XCTAssertEqual(javaScriptLiteral("Mardin Sürgücü yolu"), "\"Mardin Sürgücü yolu\"")
    }

    func testTheTitleFallsBackToAValidOne() throws {
        XCTAssertEqual(initialBroadcastTitle(saved: "Flight", profiles: []), "Flight")
        XCTAssertEqual(initialBroadcastTitle(saved: "<bad>", profiles: []), "Stream My Drone")
        XCTAssertEqual(try BroadcastStartRequest(profileIds: ["a", "b", "a"], title: " Trip ").profileIds, ["a", "b"])
        XCTAssertThrowsError(try BroadcastStartRequest(profileIds: ["a"], title: "  "))
        XCTAssertEqual(InstagramAudience.fromStorage(nil), .practice)
        XCTAssertEqual(InstagramAudience.fromStorage("PUBLIC"), .public)
    }

    func testAppStartedPlatformsGetNoGoLiveReminder() {
        let instagram = DestinationProfile(id: "i", name: "Instagram", kind: .instagram, serverUrl: "rtmps://x.fbcdn.net:443/rtmp")
        let tiktok = DestinationProfile(id: "t", name: "TikTok", kind: .tiktok, serverUrl: "rtmp://push.tiktokcdn.com/game")
        let snapshot = RelaySnapshot(status: "publishing", outputs: [OutputSnapshot(id: "i", status: "forwarding")])
        XCTAssertEqual(liveTips(phase: .live, snapshot: snapshot, destinations: [instagram, tiktok], skipReminders: ["i"]),
                       [tr("live_reminder_tiktok")])
        XCTAssertEqual(liveTips(phase: .live, snapshot: snapshot, destinations: [instagram]).count, 1)
    }

    /// The script is the Android app's; both apps must run the same one.
    func testTheBundledScriptMatchesTheAndroidApp() throws {
        let android = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("android/app/src/main/assets/instagram-api.js")
        let bundled = try XCTUnwrap(Bundle.main.url(forResource: "instagram-api", withExtension: "js")
            ?? Bundle(for: InstagramProducerSession.self).url(forResource: "instagram-api", withExtension: "js"))
        XCTAssertEqual(try String(contentsOf: bundled, encoding: .utf8), try String(contentsOf: android, encoding: .utf8))
        XCTAssertNil(Bundle.main.url(forResource: "instagram-producer-setup", withExtension: "js"))
    }
}
