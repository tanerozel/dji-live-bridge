import Foundation
import Observation

/*
 * A Kick channel's chat, read-only, for the pilot's screen. Kick's official API delivers chat only
 * to a server (webhooks) and the app has none, so it reads chat the way kick.com's own page does:
 * anonymously, over Pusher. Kick does not document that way in; if it ever stops working the
 * comments only go quiet: nothing here can touch the broadcast.
 */

/// Kick's page asks for its Pusher key; these are what it answered on 2026-12-22, used if asking fails.
private let kickPusherKey = "34bf7a0ff419a2a775b9"
private let kickPusherCluster = "us2"

/// Where a channel's chat lives: Kick's channel id and the id of its chat room.
struct KickChatroom: Equatable {
    let channelId: Int64
    let chatroomId: Int64
}

struct KickPusher: Equatable {
    let key: String
    let cluster: String

    init?(key: String, cluster: String) {
        guard key.range(of: "^[A-Za-z0-9]{8,64}$", options: .regularExpression) != nil,
              cluster.range(of: "^[a-z0-9-]{1,32}$", options: .regularExpression) != nil else { return nil }
        self.key = key
        self.cluster = cluster
    }

    var url: URL { URL(string: "wss://ws-\(cluster).pusher.com/app/\(key)?protocol=7&client=js&version=8.4.0&flash=false")! }
}

enum KickPusherEvent: Equatable {
    /// Pusher's welcome; `activityTimeout` is how long it waits, in seconds, before asking for a ping.
    case connected(activityTimeout: Int)
    case ping
    /// Pusher refused or is going away.
    case failed(code: Int?)
    case chat(ChatEvent)
}

private let kickEmote = try! NSRegularExpression(pattern: #"\[emote:\d+:([^\]]{0,100})\]"#)

private func kickId(_ value: Any?) -> String? {
    switch value {
    case let value as String: value.isEmpty ? nil : value
    case let value as NSNumber: value.stringValue
    default: nil
    }
}

/// One Pusher message from Kick's chat, or nil for the ones the app has no use for.
func parseKickPusherMessage(_ text: String) -> KickPusherEvent? {
    guard let root = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any] else { return nil }
    // Pusher sends each event's data as a JSON string inside the JSON.
    var data: [String: Any]? {
        switch root["data"] {
        case let value as [String: Any]: value
        case let value as String: (try? JSONSerialization.jsonObject(with: Data(value.utf8))) as? [String: Any]
        default: nil
        }
    }
    switch root["event"] as? String {
    case "pusher:connection_established":
        return .connected(activityTimeout: min(max((data?["activity_timeout"] as? Int) ?? 120, 10), 600))
    case "pusher:ping":
        return .ping
    case "pusher:error":
        return .failed(code: data?["code"] as? Int)
    case "App\\Events\\ChatMessageEvent":
        guard let body = data, let id = kickId(body["id"]), id.count <= 120 else { return nil }
        let content = body["content"] as? String ?? ""
        let named = kickEmote.stringByReplacingMatches(in: content, range: NSRange(content.startIndex..., in: content), withTemplate: "$1")
        let message = String(named.trimmingCharacters(in: .whitespacesAndNewlines).prefix(facebookCommentMaxChars))
        guard !message.isEmpty else { return nil }
        let sender = body["sender"] as? [String: Any]
        let writer = (sender?["username"] as? String)?.trimmingCharacters(in: .whitespaces)
        let at = kickTime(body["created_at"] as? String)
        return .chat(.message(LiveComment(id: "kick:\(id)", name: writer?.isEmpty == false ? writer : nil, message: message, at: at),
                              userId: kickId(sender?["id"])))
    case "App\\Events\\MessageDeletedEvent":
        guard let id = kickId((data?["message"] as? [String: Any])?["id"]) else { return nil }
        return .chat(.deleted("kick:\(id)"))
    case "App\\Events\\UserBannedEvent":
        guard let userId = kickId((data?["user"] as? [String: Any])?["id"]) else { return nil }
        return .chat(.cleared(userId: userId))
    case "App\\Events\\ChatroomClearEvent":
        return .chat(.cleared(userId: nil))
    default:
        return nil
    }
}

/// Kick's created_at, e.g. 2026-12-22T10:15:30+00:00, in seconds since 1970; now if unreadable.
func kickTime(_ value: String?) -> Int64 {
    let formatter = ISO8601DateFormatter()
    if let value, let date = formatter.date(from: value) { return Int64(date.timeIntervalSince1970) }
    formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    if let value, let date = formatter.date(from: value) { return Int64(date.timeIntervalSince1970) }
    return Int64(Date().timeIntervalSince1970)
}

/// The channel's chat room, from the same address kick.com's own page reads.
func kickChatroom(transport: KickTransport, slug: String) async throws -> KickChatroom {
    guard isKickSlug(slug) else { throw KickError() }
    let (status, data) = try await transport.request("GET", URL(string: "https://kick.com/api/v2/channels/\(slug)")!,
                                                     body: nil, contentType: nil, headers: [:])
    guard status == 200, let body = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
          let channelId = (body["id"] as? NSNumber)?.int64Value, channelId > 0,
          let chatroomId = ((body["chatroom"] as? [String: Any])?["id"] as? NSNumber)?.int64Value, chatroomId > 0 else { throw KickError() }
    return KickChatroom(channelId: channelId, chatroomId: chatroomId)
}

/// The Pusher app kick.com's page is told to use; the known one when Kick does not say.
func kickPusher(transport: KickTransport, channelId: Int64) async -> KickPusher {
    let fallback = KickPusher(key: kickPusherKey, cluster: kickPusherCluster)!
    let body = #"{"client":{"id":"\#(UUID().uuidString.lowercased())","type":"web"},"capabilities":{"accepted_providers":[{"provider":"pusher"}]}}"#
    guard let (status, data) = try? await transport.request(
        "POST", URL(string: "https://web.kick.com/api/v1/realtime/channels/\(channelId)/chat/connection")!,
        body: body, contentType: "application/json", headers: ["x-app-platform": "web"]),
        status == 200,
        let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
        let connections = (root["data"] as? [String: Any])?["connections"] as? [[String: Any]],
        let credentials = connections.first(where: { $0["provider"] as? String == "pusher" })?["credentials"] as? [String: Any],
        let pusher = KickPusher(key: credentials["app_key"] as? String ?? "", cluster: credentials["cluster"] as? String ?? "")
    else { return fallback }
    return pusher
}

/// When the chat was last heard from; read and written on the main actor only.
@MainActor
private final class KickChatClock {
    var heard = ContinuousClock.now
    var activityTimeout: Duration = .seconds(120)
    var pinged = false
}

/**
 * Reads `slug`'s chat until Kick closes the connection, handing each event to `onEvent`. Throws on
 * network failures; cancel the task to stop.
 */
@MainActor
func readKickChat(_ slug: String, transport: KickTransport = HTTPSKickTransport(),
                  onEvent: @escaping @MainActor (ChatEvent) -> Void) async throws {
    let room = try await kickChatroom(transport: transport, slug: slug)
    let pusher = await kickPusher(transport: transport, channelId: room.channelId)
    let session = URLSession(configuration: .ephemeral)
    var request = URLRequest(url: pusher.url)
    request.setValue("https://kick.com", forHTTPHeaderField: "Origin")
    let socket = session.webSocketTask(with: request)
    defer {
        socket.cancel(with: .goingAway, reason: nil)
        session.invalidateAndCancel()
    }
    socket.resume()
    let clock = KickChatClock()
    // Pusher wants a ping after its activity timeout and drops a client that does not answer.
    let watchdog = Task { @MainActor in
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(5))
            let quiet = ContinuousClock.now - clock.heard
            if !clock.pinged && quiet > clock.activityTimeout {
                clock.pinged = true
                try? await socket.send(.string(#"{"event":"pusher:ping","data":{}}"#))
            } else if clock.pinged && quiet > clock.activityTimeout + .seconds(30) {
                socket.cancel(with: .abnormalClosure, reason: nil)
            }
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
        clock.pinged = false
        let text: String
        switch received {
        case let .string(value): text = value
        case let .data(value): text = String(decoding: value, as: UTF8.self)
        @unknown default: continue
        }
        switch parseKickPusherMessage(text) {
        case nil: break
        case let .connected(timeout):
            clock.activityTimeout = .seconds(timeout)
            try await socket.send(.string(#"{"event":"pusher:subscribe","data":{"auth":"","channel":"chatrooms.\#(room.chatroomId).v2"}}"#))
        case .ping:
            try await socket.send(.string(#"{"event":"pusher:pong","data":{}}"#))
        case .failed:
            throw KickError.network
        case let .chat(event):
            onEvent(event)
        }
    }
}

/**
 * Viewers' messages in one connected Kick channel's chat, for the pilot's screen only. The
 * broadcast itself is never touched, and nothing that fails here can stop it.
 */
@MainActor
@Observable
final class KickCommentsFeed {
    let connection: KickConnection
    private var list = ChatCommentsList()
    @ObservationIgnored private var task: Task<Void, Never>?

    init(connection: KickConnection) { self.connection = connection }

    var comments: [LiveComment] { list.comments }

    /// Reads the chat while the app is on screen and the comments are shown.
    func start() {
        guard task == nil else { return }
        let slug = connection.slug
        task = Task { [weak self] in
            var failures = 0
            while !Task.isCancelled {
                do {
                    try await readKickChat(slug) { event in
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
