import XCTest
@testable import StreamMyDrone

final class TwitchChatTests: XCTestCase {
    // Lines as Twitch sent them on 2026-12-22, shortened.
    private let message = "@badge-info=subscriber/17;badges=subscriber/12;color=#AE8EE5;display-name=EnroyJ;emotes=;"
        + "first-msg=0;flags=;id=3b9fc1cf-77b0-4e05-a75f-8b4b81514ef6;mod=0;room-id=71092938;subscriber=1;"
        + "tmi-sent-ts=1797956140110;turbo=0;user-id=88707193;user-type= :enroyj!enroyj@enroyj.tmi.twitch.tv PRIVMSG #xqc :coolWhiteT catKISS"

    func testReadsAChatMessage() {
        XCTAssertEqual(parseTwitchChatLine(message + "\r"), .message(
            LiveComment(id: "twitch:3b9fc1cf-77b0-4e05-a75f-8b4b81514ef6", name: "EnroyJ", message: "coolWhiteT catKISS", at: 1_797_956_140),
            userId: "88707193"))
    }

    func testKeepsColonsInTheMessageAndUnescapesTags() {
        let line = "@display-name=;id=m1;reply-parent-msg-body=Chat\\sit's\\smine\\:\\sok;tmi-sent-ts=1000 "
            + ":pilot_fan!pilot_fan@pilot_fan.tmi.twitch.tv PRIVMSG #drone :@SeanxZona time: 12:30"
        // An empty display name falls back to the login.
        XCTAssertEqual(parseTwitchChatLine(line), .message(
            LiveComment(id: "twitch:m1", name: "pilot_fan", message: "@SeanxZona time: 12:30", at: 1), userId: nil))
    }

    func testUnwrapsSlashMe() {
        let line = "@display-name=Ali;id=m2;tmi-sent-ts=2000 :ali!ali@ali.tmi.twitch.tv PRIVMSG #drone :\u{1}ACTION waves\u{1}"
        guard case let .message(comment, _)? = parseTwitchChatLine(line) else { return XCTFail() }
        XCTAssertEqual(comment.message, "waves")
    }

    func testReadsServerCommands() {
        XCTAssertEqual(parseTwitchChatLine("PING :tmi.twitch.tv"), .ping("tmi.twitch.tv"))
        XCTAssertEqual(parseTwitchChatLine(":tmi.twitch.tv RECONNECT"), .reconnect)
        XCTAssertEqual(parseTwitchChatLine("@login=ali;room-id=;target-msg-id=m1;tmi-sent-ts=1 :tmi.twitch.tv CLEARMSG #drone :bad"),
                       .deleted("twitch:m1"))
        XCTAssertEqual(parseTwitchChatLine("@ban-duration=600;room-id=1;target-user-id=42;tmi-sent-ts=1 :tmi.twitch.tv CLEARCHAT #drone :ali"),
                       .cleared(userId: "42"))
        XCTAssertEqual(parseTwitchChatLine("@room-id=1;tmi-sent-ts=1 :tmi.twitch.tv CLEARCHAT #drone"), .cleared(userId: nil))
    }

    func testIgnoresWhatIsNotChat() {
        XCTAssertNil(parseTwitchChatLine(":tmi.twitch.tv 001 justinfan123 :Welcome, GLHF!"))
        XCTAssertNil(parseTwitchChatLine(":justinfan123!justinfan123@justinfan123.tmi.twitch.tv JOIN #drone"))
        XCTAssertNil(parseTwitchChatLine("@id=m3 :a!a@a.tmi.twitch.tv PRIVMSG #drone :   "))
        XCTAssertNil(parseTwitchChatLine(":a!a@a.tmi.twitch.tv PRIVMSG #drone :no id"))
    }

    func testModeratorsRemoveMessagesFromThePilotsList() {
        var list = ChatCommentsList()
        func line(_ id: String, _ user: String) -> ChatEvent {
            parseTwitchChatLine("@display-name=\(user);id=\(id);tmi-sent-ts=1000;user-id=\(user) :\(user)!\(user)@\(user).tmi.twitch.tv PRIVMSG #d :hi")!
        }
        list.apply(line("a", "1"))
        list.apply(line("b", "2"))
        list.apply(line("c", "1"))
        list.apply(line("b", "2"))
        XCTAssertEqual(list.comments.map(\.id), ["twitch:a", "twitch:b", "twitch:c"])
        list.apply(.deleted("twitch:b"))
        XCTAssertEqual(list.comments.map(\.id), ["twitch:a", "twitch:c"])
        list.apply(.cleared(userId: "1"))
        XCTAssertTrue(list.comments.isEmpty)
    }

    func testReconnectsSlowerWhileTwitchRefuses() {
        XCTAssertEqual(twitchReconnectDelay(0), .seconds(2))
        XCTAssertEqual(twitchReconnectDelay(2), .seconds(4))
        XCTAssertEqual(twitchReconnectDelay(10), .seconds(60))
    }
}
