import XCTest
@testable import StreamMyDrone

/// Answers each URL (without its query) from a queue; the last answer repeats. Status -1 is a dropped connection.
private final class FakeTwitch: TwitchTransport {
    struct Call { let method: String; let url: URL; let form: [String: String]; let headers: [String: String] }
    var calls: [Call] = []
    private var queues: [String: [(Int, String)]]

    init(_ responses: [String: [(Int, String)]]) { queues = responses }

    func request(_ method: String, _ url: URL, form: [String: String], headers: [String: String]) async throws -> (status: Int, json: [String: Any]) {
        calls.append(Call(method: method, url: url, form: form, headers: headers))
        var base = URLComponents(url: url, resolvingAgainstBaseURL: false)!
        base.query = nil
        let key = base.string!
        guard var queue = queues[key], !queue.isEmpty else { XCTFail("unexpected \(url)"); throw TwitchError() }
        let (status, body) = queue.count > 1 ? queue.removeFirst() : queue[0]
        queues[key] = queue
        if status == -1 { throw TwitchError.network }
        return (status, try JSONSerialization.jsonObject(with: Data(body.utf8)) as! [String: Any])
    }
}

private let device = "https://id.twitch.tv/oauth2/device"
private let token = "https://id.twitch.tv/oauth2/token"
private let validate = "https://id.twitch.tv/oauth2/validate"
private let key = "https://api.twitch.tv/helix/streams/key"
private let revoke = "https://id.twitch.tv/oauth2/revoke"
private let users = "https://api.twitch.tv/helix/users"
private let usersOk = (200, #"{"data":[{"id":"141981764","login":"dronepilot","display_name":"DronePilot"}]}"#)

private let deviceOk = (200, #"{"device_code":"dev123","expires_in":1800,"interval":5,"user_code":"ABCDEFGH","verification_uri":"https://www.twitch.tv/activate?public=true&device-code=ABCDEFGH"}"#)
private let pending = (400, #"{"status":400,"message":"authorization_pending"}"#)
private let granted = (200, #"{"access_token":"tok","refresh_token":"r","expires_in":14000,"scope":["channel:read:stream_key"],"token_type":"bearer"}"#)
private let validOk = (200, #"{"client_id":"cid","login":"dronepilot","scopes":["channel:read:stream_key"],"user_id":"141981764","expires_in":14000}"#)
private let keyOk = (200, #"{"data":[{"stream_key":"live_141981764_abc"}]}"#)
private let revoked = (200, "{}")

@MainActor
final class TwitchTests: XCTestCase {
    private func run(_ fake: FakeTwitch, opened: ((TwitchDeviceCode) -> Void)? = nil,
                     sleeps: ((UInt64) -> Void)? = nil) async throws -> TwitchStreamKey {
        try await connectTwitch(api: TwitchAPI(transport: fake, clientId: "cid"), open: { opened?($0) },
                                now: { Date(timeIntervalSince1970: 0) }, sleep: { sleeps?($0) })
    }

    private func assertFails(_ expected: TwitchError, _ block: () async throws -> Void) async {
        do {
            try await block()
            XCTFail("expected \(expected.key)")
        } catch let error as TwitchError {
            XCTAssertEqual(error, expected)
        } catch {
            XCTFail("unexpected \(error)")
        }
    }

    func testReadsTheKeyAfterApprovalAndRevokesTheToken() async throws {
        let fake = FakeTwitch([device: [deviceOk], token: [pending, pending, granted], validate: [validOk], users: [usersOk],
                               key: [keyOk], revoke: [revoked]])
        var opened: [TwitchDeviceCode] = []
        let result = try await run(fake, opened: { opened.append($0) })
        XCTAssertEqual(result.key, "live_141981764_abc")
        XCTAssertEqual(result.connection, TwitchConnection(login: "dronepilot", displayName: "DronePilot"))
        XCTAssertEqual(result.connection.channelURL.absoluteString, "https://www.twitch.tv/dronepilot")
        XCTAssertEqual(fake.calls.first { $0.url.absoluteString.hasPrefix(users) }?.url.absoluteString, "\(users)?id=141981764")
        XCTAssertFalse(String(describing: result).contains("live_"))
        XCTAssertEqual(opened.map(\.verificationUri), [URL(string: "https://www.twitch.tv/activate?public=true&device-code=ABCDEFGH")!])
        XCTAssertEqual(opened.map(\.userCode), ["ABCDEFGH"])
        XCTAssertEqual(fake.calls.first?.form, ["client_id": "cid", "scopes": "channel:read:stream_key"])
        let polls = fake.calls.filter { $0.url.absoluteString == token }
        XCTAssertEqual(polls.count, 3)
        XCTAssertEqual(polls[0].form["grant_type"], "urn:ietf:params:oauth:grant-type:device_code")
        XCTAssertEqual(polls[0].form["device_code"], "dev123")
        let keyCall = try XCTUnwrap(fake.calls.first { $0.url.absoluteString.hasPrefix(key) })
        XCTAssertEqual(keyCall.url.absoluteString, "\(key)?broadcaster_id=141981764")
        XCTAssertEqual(keyCall.headers, ["Authorization": "Bearer tok", "Client-Id": "cid"])
        // The revoke runs in its own task.
        for _ in 0..<50 where !fake.calls.contains(where: { $0.url.absoluteString == revoke }) { await Task.yield() }
        XCTAssertEqual(fake.calls.last?.form, ["client_id": "cid", "token": "tok"])
    }

    func testDeclinedStopsPolling() async {
        let fake = FakeTwitch([device: [deviceOk], token: [pending, (400, #"{"status":400,"message":"authorization_declined"}"#)]])
        await assertFails(.denied) { _ = try await self.run(fake) }
        XCTAssertEqual(fake.calls.filter { $0.url.absoluteString == token }.count, 2)
    }

    func testAccountThatMayNotStreamIsReported() async {
        let fake = FakeTwitch([device: [deviceOk], token: [granted], validate: [validOk], users: [usersOk],
                               key: [(403, #"{"status":403,"message":"The user must complete additional steps in order to stream."}"#)],
                               revoke: [revoked]])
        await assertFails(.streamingBlocked) { _ = try await self.run(fake) }
    }

    func testTokenForAnotherAppOrWithoutTheScopeIsRefused() async {
        for validation in [#"{"client_id":"other","login":"x","scopes":["channel:read:stream_key"],"user_id":"1"}"#,
                           #"{"client_id":"cid","login":"x","scopes":[],"user_id":"1"}"#] {
            let fake = FakeTwitch([device: [deviceOk], token: [granted], validate: [(200, validation)], revoke: [revoked]])
            await assertFails(.denied) { _ = try await self.run(fake) }
            XCTAssertFalse(fake.calls.contains { $0.url.absoluteString.hasPrefix(key) })
        }
    }

    func testNetworkDropsAreRetriedAndSlowDownIsHonoured() async throws {
        let fake = FakeTwitch([device: [deviceOk], token: [(-1, ""), (400, #"{"status":400,"message":"slow_down"}"#), granted],
                               validate: [validOk], users: [(500, "{}")], key: [keyOk], revoke: [revoked]])
        var sleeps: [UInt64] = []
        let result = try await run(fake, sleeps: { sleeps.append($0) })
        XCTAssertEqual(result.key, "live_141981764_abc")
        XCTAssertEqual(sleeps, [5_000_000_000, 5_000_000_000, 10_000_000_000])
        // Without Twitch's display name the login stands in.
        XCTAssertEqual(result.connection.displayName, "dronepilot")
    }

    func testConnectionRefusesOddChannelNames() throws {
        XCTAssertNoThrow(try TwitchConnection(login: "drone_pilot_7", displayName: "Drone_Pilot_7").validate())
        for login in ["", "Drone", "a/b", "../x", String(repeating: "a", count: 26), "ş"] {
            XCTAssertThrowsError(try TwitchConnection(login: login, displayName: "x").validate(), login)
        }
        let decoded = try JSONDecoder().decode(TwitchConnection.self, from: Data(#"{"login":"dronepilot","displayName":"DronePilot"}"#.utf8))
        XCTAssertEqual(decoded.login, "dronepilot")
    }

    func testExpiredCodeStops() async {
        var now = Date(timeIntervalSince1970: 0)
        let fake = FakeTwitch([device: [(200, #"{"device_code":"d","expires_in":60,"interval":5,"verification_uri":"https://www.twitch.tv/activate?device-code=X"}"#)],
                               token: [pending]])
        await assertFails(.expired) {
            _ = try await connectTwitch(api: TwitchAPI(transport: fake, clientId: "cid"), open: { _ in },
                                        now: { now }, sleep: { now.addTimeInterval(TimeInterval($0) / 1_000_000_000) })
        }
    }

    func testOnlyTwitchPagesAreOpened() async {
        XCTAssertTrue(isTwitchPage(URL(string: "https://www.twitch.tv/activate?public=true&device-code=AB")!))
        XCTAssertTrue(isTwitchPage(URL(string: "https://twitch.tv/activate")!))
        XCTAssertFalse(isTwitchPage(URL(string: "http://www.twitch.tv/activate")!))
        XCTAssertFalse(isTwitchPage(URL(string: "https://twitch.tv.example.com/activate")!))
        XCTAssertFalse(isTwitchPage(URL(string: "https://eviltwitch.tv/activate")!))
        let fake = FakeTwitch([device: [(200, #"{"device_code":"d","verification_uri":"https://example.com/"}"#)]])
        await assertFails(TwitchError()) { _ = try await self.run(fake) }
    }
}
