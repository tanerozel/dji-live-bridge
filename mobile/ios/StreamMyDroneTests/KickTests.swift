import CryptoKit
import XCTest
@testable import StreamMyDrone

private final class FakeKickTransport: KickTransport, @unchecked Sendable {
    var calls: [String] = []
    let answer: (String, URL, String?, [String: String]) -> (Int, String)

    init(_ answer: @escaping (String, URL, String?, [String: String]) -> (Int, String)) { self.answer = answer }

    func request(_ method: String, _ url: URL, body: String?, contentType: String?, headers: [String: String]) async throws -> (status: Int, data: Data) {
        calls.append("\(method) \(url.absoluteString)")
        let (status, text) = answer(method, url, body, headers)
        return (status, Data(text.utf8))
    }
}

final class KickTests: XCTestCase {
    private let login = KickLogin(state: "st", verifier: "verifier-verifier-verifier-verifier-verifier-123")

    func testReadsAChatMessageAndNamesItsEmotes() {
        let text = #"{"event":"App\\Events\\ChatMessageEvent","data":"{\"id\":\"m-1\",\"chatroom_id\":1,\"content\":\"selam [emote:5882722:BANG] dostlar\",\"type\":\"message\",\"created_at\":\"2026-12-22T10:15:30+00:00\",\"sender\":{\"id\":42,\"username\":\"DronFan\",\"slug\":\"dronfan\"}}","channel":"chatrooms.1.v2"}"#
        XCTAssertEqual(parseKickPusherMessage(text),
                       .chat(.message(LiveComment(id: "kick:m-1", name: "DronFan", message: "selam BANG dostlar", at: 1_797_934_530), userId: "42")))
    }

    func testReadsPusherControlAndModeration() {
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"pusher:connection_established","data":"{\"socket_id\":\"1.2\",\"activity_timeout\":120}"}"#),
                       .connected(activityTimeout: 120))
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"pusher:ping","data":{}}"#), .ping)
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"pusher:error","data":{"code":4201}}"#), .failed(code: 4201))
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"App\\Events\\MessageDeletedEvent","data":"{\"id\":\"e\",\"message\":{\"id\":\"m1\"}}"}"#),
                       .chat(.deleted("kick:m1")))
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"App\\Events\\UserBannedEvent","data":"{\"user\":{\"id\":42}}"}"#),
                       .chat(.cleared(userId: "42")))
        XCTAssertEqual(parseKickPusherMessage(#"{"event":"App\\Events\\ChatroomClearEvent","data":"{}"}"#), .chat(.cleared(userId: nil)))
        XCTAssertNil(parseKickPusherMessage(#"{"event":"pusher_internal:subscription_succeeded","data":"{}"}"#))
        XCTAssertNil(parseKickPusherMessage("not json"))
    }

    func testAuthorizeURLUsesPKCE() throws {
        let url = login.authorizeURL(clientId: "client1")
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)!.queryItems!
        func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
        XCTAssertEqual(url.host, "id.kick.com")
        XCTAssertEqual(value("redirect_uri"), "https://streammydrone.com/kick-callback.html")
        XCTAssertEqual(value("scope"), "user:read channel:read streamkey:read")
        XCTAssertEqual(value("code_challenge_method"), "S256")
        let challenge = Data(SHA256.hash(data: Data(login.verifier.utf8))).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        XCTAssertEqual(value("code_challenge"), challenge)
        XCTAssertTrue(url.absoluteString.contains("scope=user%3Aread%20channel%3Aread%20streamkey%3Aread"))
    }

    func testRedirectMustAnswerThisLogin() throws {
        XCTAssertEqual(try login.code(URL(string: "streammydrone://kick?code=abc&state=st")!), "abc")
        XCTAssertThrowsError(try login.code(URL(string: "streammydrone://kick?code=abc&state=other")!))
        XCTAssertThrowsError(try login.code(URL(string: "streammydrone://kick?error=access_denied&state=st")!)) {
            XCTAssertEqual($0 as? KickError, .denied)
        }
        XCTAssertThrowsError(try login.code(URL(string: "https://evil.example/kick?code=abc&state=st")!))
    }

    func testReadsTheKeyAndRevokesTheToken() async throws {
        let transport = FakeKickTransport { _, url, body, headers in
            switch url.absoluteString {
            case "https://id.kick.com/oauth/token":
                XCTAssertTrue(body!.contains("client_secret=secret1"))
                XCTAssertTrue(body!.contains("code=abc"))
                return (200, #"{"access_token":"tok"}"#)
            case "https://api.kick.com/public/v1/channels":
                XCTAssertEqual(headers["Authorization"], "Bearer tok")
                return (200, #"{"data":[{"slug":"dron_pilot","stream":{"key":"sk_live","url":"rtmps://fa723fc1b171.global-contribute.live-video.net"}}]}"#)
            case "https://api.kick.com/public/v1/users":
                return (200, #"{"data":[{"name":"Dron_Pilot"}]}"#)
            default:
                return (200, "")
            }
        }
        let result = try await connectKick(api: KickAPI(transport: transport, clientId: "client1", clientSecret: "secret1"),
                                           login: login, callback: URL(string: "streammydrone://kick?code=abc&state=st")!)
        XCTAssertEqual(result.connection, KickConnection(slug: "dron_pilot", username: "Dron_Pilot"))
        XCTAssertEqual(result.key, "sk_live")
        XCTAssertEqual(result.serverUrl, "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app")
        XCTAssertEqual(transport.calls.last, "POST https://id.kick.com/oauth/revoke")
    }

    func testRevokesEvenWhenTheKeyIsMissing() async {
        let transport = FakeKickTransport { _, url, _, _ in
            url.path.hasSuffix("/token") ? (200, #"{"access_token":"tok"}"#) : (200, #"{"data":[]}"#)
        }
        do {
            _ = try await connectKick(api: KickAPI(transport: transport, clientId: "c", clientSecret: "s"),
                                      login: login, callback: URL(string: "streammydrone://kick?code=abc&state=st")!)
            XCTFail("expected an error")
        } catch {}
        XCTAssertEqual(transport.calls.last, "POST https://id.kick.com/oauth/revoke")
    }

    func testNormalizesTheIngestAddress() {
        XCTAssertEqual(kickServerUrl("rtmps://h.example"), "rtmps://h.example:443/app")
        XCTAssertEqual(kickServerUrl("rtmps://h.example:443/app/"), "rtmps://h.example:443/app")
        XCTAssertEqual(kickServerUrl("rtmp://h.example/app"), DestinationKind.kick.defaultServerUrl)
    }

    func testFindsTheChatroomAndPusherApp() async throws {
        let transport = FakeKickTransport { _, url, _, headers in
            switch url.absoluteString {
            case "https://kick.com/api/v2/channels/maherco":
                return (200, #"{"id":11853347,"chatroom":{"id":11677377}}"#)
            case "https://web.kick.com/api/v1/realtime/channels/11853347/chat/connection":
                XCTAssertEqual(headers["x-app-platform"], "web")
                return (200, #"{"data":{"connections":[{"credentials":{"app_key":"abcdef0123456789","cluster":"eu"},"provider":"pusher"}]}}"#)
            default:
                return (500, "")
            }
        }
        let room = try await kickChatroom(transport: transport, slug: "maherco")
        XCTAssertEqual(room, KickChatroom(channelId: 11_853_347, chatroomId: 11_677_377))
        let pusher = await kickPusher(transport: transport, channelId: room.channelId)
        XCTAssertEqual(pusher.cluster, "eu")
        let fallback = await kickPusher(transport: transport, channelId: 1)
        XCTAssertEqual(fallback.cluster, "us2")
    }
}
