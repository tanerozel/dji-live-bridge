import Foundation
import Observation

/*
 * A Twitch channel's chat, read-only, for the pilot's screen. Twitch's chat server lets anyone read
 * a channel under a "justinfan" name without logging in, so no Twitch login or token is kept for
 * it. Twitch does not document that way in; if it ever stops working the comments only go quiet:
 * nothing here can touch the broadcast.
 */
private let twitchChatURL = URL(string: "wss://irc-ws.chat.twitch.tv:443")!
/// Twitch pings about every five minutes; silence well beyond that means the connection is gone.
private let twitchSilence: Duration = .seconds(7 * 60)

/// Waits between reconnects: short at first, longer while Twitch keeps refusing.
func twitchReconnectDelay(_ failures: Int) -> Duration {
    guard failures > 0 else { return .seconds(2) }
    return .seconds(min(2 << min(failures - 1, 5), 60))
}

enum ChatEvent: Equatable {
    /// `userId` is Twitch's id of the writer, for removing their messages when a moderator does.
    case message(LiveComment, userId: String?)
    /// A moderator deleted one message.
    case deleted(String)
    /// A moderator removed one viewer's messages, or the whole chat when `userId` is nil.
    case cleared(userId: String?)
    case ping(String)
    /// Twitch is about to restart this server; connect again.
    case reconnect
}

/// One line from Twitch's chat server, or nil for the lines the app has no use for.
func parseTwitchChatLine(_ line: String) -> ChatEvent? {
    var rest = Substring(line.trimmingCharacters(in: CharacterSet(charactersIn: "\r\n")))
    var tags: [String: String] = [:]
    if rest.hasPrefix("@") {
        guard let space = rest.firstIndex(of: " ") else { return nil }
        for tag in rest[rest.index(after: rest.startIndex)..<space].split(separator: ";") {
            if let equals = tag.firstIndex(of: "=") {
                tags[String(tag[..<equals])] = unescapeTwitchTag(tag[tag.index(after: equals)...])
            } else {
                tags[String(tag)] = ""
            }
        }
        rest = rest[rest.index(after: space)...]
    }
    var prefix = Substring("")
    if rest.hasPrefix(":") {
        guard let space = rest.firstIndex(of: " ") else { return nil }
        prefix = rest[rest.index(after: rest.startIndex)..<space]
        rest = rest[rest.index(after: space)...]
    }
    let command = rest.firstIndex(of: " ").map { rest[..<$0] } ?? rest
    let params = rest.firstIndex(of: " ").map { rest[rest.index(after: $0)...] } ?? ""
    let trailing: String? = if let range = params.range(of: " :") {
        String(params[range.upperBound...])
    } else if params.hasPrefix(":") {
        String(params.dropFirst())
    } else {
        nil
    }
    switch command {
    case "PING":
        return .ping(trailing ?? String(params))
    case "RECONNECT":
        return .reconnect
    case "PRIVMSG":
        guard let id = tags["id"], !id.isEmpty, id.count <= 120, var message = trailing else { return nil }
        // "/me waves" arrives wrapped as a CTCP ACTION.
        if message.hasPrefix("\u{1}ACTION "), message.hasSuffix("\u{1}") {
            message = String(message.dropFirst(8).dropLast())
        }
        message = String(message.trimmingCharacters(in: .whitespacesAndNewlines).prefix(facebookCommentMaxChars))
        guard !message.isEmpty else { return nil }
        let login = prefix.firstIndex(of: "!").map { String(prefix[..<$0]) } ?? (prefix.isEmpty ? nil : String(prefix))
        let displayName = tags["display-name"]?.trimmingCharacters(in: .whitespaces)
        let name = displayName?.isEmpty == false ? displayName : login
        let at = tags["tmi-sent-ts"].flatMap { Int64($0) }.map { max(0, $0 / 1000) } ?? Int64(Date().timeIntervalSince1970)
        let userId = tags["user-id"].flatMap { $0.isEmpty ? nil : $0 }
        return .message(LiveComment(id: "twitch:\(id)", name: name, message: message, at: at), userId: userId)
    case "CLEARMSG":
        guard let id = tags["target-msg-id"], !id.isEmpty else { return nil }
        return .deleted("twitch:\(id)")
    case "CLEARCHAT":
        return .cleared(userId: tags["target-user-id"].flatMap { $0.isEmpty ? nil : $0 })
    default:
        return nil
    }
}

/// IRCv3 tag values escape ";", spaces and backslashes.
private func unescapeTwitchTag(_ value: Substring) -> String {
    guard value.contains("\\") else { return String(value) }
    var out = ""
    var escaped = false
    for char in value {
        if escaped {
            switch char {
            case ":": out.append(";")
            case "s": out.append(" ")
            case "r": out.append("\r")
            case "n": out.append("\n")
            default: out.append(char)
            }
            escaped = false
        } else if char == "\\" {
            escaped = true
        } else {
            out.append(char)
        }
    }
    return out
}

/// The comments the pilot sees from one channel, with moderators' removals applied.
struct ChatCommentsList {
    private(set) var comments: [LiveComment] = []
    /// Who wrote each shown message, for when a moderator removes a viewer's messages.
    private var writers: [String: String] = [:]

    mutating func apply(_ event: ChatEvent) {
        switch event {
        case let .message(comment, userId):
            comments = mergeLiveComments(comments, [comment])
            if let userId { writers[comment.id] = userId }
            if writers.count > comments.count * 2 {
                let shown = Set(comments.map(\.id))
                writers = writers.filter { shown.contains($0.key) }
            }
        case let .deleted(id):
            comments.removeAll { $0.id == id }
        case let .cleared(userId):
            if let userId { comments.removeAll { writers[$0.id] == userId } } else { comments = [] }
        case .ping, .reconnect:
            break
        }
    }
}

/// When the chat was last heard from; read and written on the main actor only.
@MainActor
private final class TwitchChatClock {
    var heard = ContinuousClock.now
}

/**
 * Reads `channel`'s chat until Twitch closes the connection or asks for a reconnect, handing each
 * event to `onEvent`. Throws on network failures; cancel the task to stop.
 */
@MainActor
func readTwitchChat(_ channel: String, onEvent: @escaping @MainActor (ChatEvent) -> Void) async throws {
    // The login is checked when it is saved; never send anything else into the IRC line.
    guard channel.range(of: "^[a-z0-9_]{1,25}$", options: .regularExpression) != nil else { throw TwitchError() }
    let session = URLSession(configuration: .ephemeral)
    let socket = session.webSocketTask(with: twitchChatURL)
    defer {
        socket.cancel(with: .goingAway, reason: nil)
        session.invalidateAndCancel()
    }
    socket.resume()
    for line in ["CAP REQ :twitch.tv/tags twitch.tv/commands", "NICK justinfan\(Int.random(in: 10_000...99_999))", "JOIN #\(channel)"] {
        try await socket.send(.string(line))
    }
    let clock = TwitchChatClock()
    let watchdog = Task { @MainActor in
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(30))
            if ContinuousClock.now - clock.heard > twitchSilence { socket.cancel(with: .abnormalClosure, reason: nil) }
        }
    }
    defer { watchdog.cancel() }
    while !Task.isCancelled {
        let received = try await withTaskCancellationHandler {
            try await socket.receive()
        } onCancel: {
            socket.cancel(with: .goingAway, reason: nil)
        }
        clock.heard = .now
        let text: String
        switch received {
        case let .string(value): text = value
        case let .data(value): text = String(decoding: value, as: UTF8.self)
        @unknown default: continue
        }
        for line in text.components(separatedBy: "\r\n") where !line.isEmpty {
            switch parseTwitchChatLine(line) {
            case nil: break
            case let .ping(payload): try await socket.send(.string("PONG :\(payload)"))
            case .reconnect: return
            case let event?: onEvent(event)
            }
        }
    }
}

/**
 * Viewers' messages in one connected Twitch channel's chat, for the pilot's screen only. The
 * broadcast itself is never touched, and nothing that fails here can stop it.
 */
@MainActor
@Observable
final class TwitchCommentsFeed {
    let connection: TwitchConnection
    private var list = ChatCommentsList()
    @ObservationIgnored private var task: Task<Void, Never>?

    init(connection: TwitchConnection) { self.connection = connection }

    var comments: [LiveComment] { list.comments }

    /// Reads the chat while the app is on screen and the comments are shown.
    func start() {
        guard task == nil else { return }
        let login = connection.login
        task = Task { [weak self] in
            var failures = 0
            while !Task.isCancelled {
                do {
                    try await readTwitchChat(login) { event in
                        failures = 0
                        self?.list.apply(event)
                    }
                } catch {
                    failures += 1
                }
                guard !Task.isCancelled else { return }
                try? await Task.sleep(for: twitchReconnectDelay(failures))
            }
        }
    }

    func stop() {
        task?.cancel()
        task = nil
    }
}
