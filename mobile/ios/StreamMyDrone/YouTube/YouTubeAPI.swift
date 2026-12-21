import Foundation

/// Public account/broadcast settings only; credentials never belong in this record.
struct YouTubeConnection: Codable, Equatable {
    let accountEmail: String
    let channelId: String
    let channelTitle: String
    let streamId: String
    var title: String
    var privacy: String
    var madeForKids: Bool
    /// YouTube's latencyPreference; nil in a connection saved before this setting existed.
    var latency: String?

    /// What createBroadcast asks for: YouTube's own default when nothing was chosen.
    var latencyPreference: String { latency ?? "normal" }

    static let latencies = ["normal", "low", "ultraLow"]

    func validate() throws {
        guard !accountEmail.isEmpty, !channelId.isEmpty, !streamId.isEmpty,
              ["private", "unlisted", "public"].contains(privacy),
              Self.latencies.contains(latencyPreference) else { throw YouTubeError("youtube_error_api") }
        _ = try validateYouTubeTitle(title)
    }
}

struct YouTubeChannel: Equatable, Identifiable {
    let id: String
    let title: String
}

struct YouTubeBroadcastStatus: Equatable {
    let id: String
    let lifecycle: String
    let privacy: String
    /// The broadcast's chat; nil when YouTube gives it none, such as a broadcast made for kids.
    var liveChatId: String?
}

/// What one read of a live chat returned, and where the next read continues.
struct YouTubeChatPage {
    let comments: [LiveComment]
    let nextPageToken: String?
    let poll: Duration
}

/// YouTube's publishedAt, e.g. 2026-12-22T10:15:30.123456+00:00, in seconds since 1970; 0 if unreadable.
func youTubeCommentTime(_ value: String?) -> Int64 {
    // The formatter reads at most milliseconds, so the fraction goes: seconds are enough here.
    let seconds = (value ?? "").replacingOccurrences(of: "\\.[0-9]+", with: "", options: .regularExpression)
    return ISO8601DateFormatter().date(from: seconds).map { Int64($0.timeIntervalSince1970) } ?? 0
}

struct YouTubeStream {
    let id: String
    let serverUrl: String
    let key: String
}

/// Never exposes a response body, token, key, URL or underlying network error in diagnostics.
struct YouTubeError: Error {
    let key: String
    var text: UiText { .tr(key) }
    init(_ key: String = "youtube_error_api") { self.key = key }
}

func youTubeErrorText(_ error: Error) -> UiText {
    (error as? YouTubeError)?.text ?? (error as? DestinationProfileError)?.text ?? .tr("youtube_error_api")
}

func validateYouTubeTitle(_ value: String) throws -> String {
    let title = value.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !title.isEmpty, title.unicodeScalars.count <= 100,
          !title.contains("<"), !title.contains(">"),
          !title.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else {
        throw YouTubeError("youtube_error_title")
    }
    return title
}

protocol YouTubeTransport {
    func request(_ method: String, _ path: String, query: [String: String], body: [String: Any]?) async throws -> [String: Any]
}

/// Ephemeral HTTPS session; never forwards the bearer token through redirects or disk caches.
final class GoogleYouTubeTransport: NSObject, YouTubeTransport, URLSessionTaskDelegate {
    private let token: String
    private func makeSession() -> URLSession {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        return URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }

    init(token: String) { self.token = token }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func request(_ method: String, _ path: String, query: [String: String], body: [String: Any]?) async throws -> [String: Any] {
        // Paths are fixed application constants. Reject malformed paths even in future callers.
        guard path.hasPrefix("youtube/v3/"), !path.contains(".."), !path.contains("?") else { throw YouTubeError() }
        var components = URLComponents(string: "https://www.googleapis.com/\(path)")!
        components.queryItems = query.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        var request = URLRequest(url: components.url!)
        request.httpMethod = method
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let body {
            request.setValue("application/json; charset=UTF-8", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let session = makeSession()
        defer { session.invalidateAndCancel() }
        do {
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse else { throw YouTubeError() }
            var data = Data()
            for try await byte in bytes {
                guard data.count < 1_048_576 else { throw YouTubeError() }
                data.append(byte)
            }
            let json = data.isEmpty ? [:] : (try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:])
            guard (200...299).contains(http.statusCode) else { throw Self.failure(status: http.statusCode, json: json) }
            return json
        } catch let error as YouTubeError { throw error }
        catch { throw YouTubeError("youtube_error_network") }
    }

    static func failure(status: Int, json: [String: Any]) -> YouTubeError {
        let errors = (json["error"] as? [String: Any])?["errors"] as? [[String: Any]] ?? []
        let reasons = Set(errors.compactMap { $0["reason"] as? String })
        let key: String
        if status == 401 { key = "youtube_error_auth" }
        else if !reasons.isDisjoint(with: ["accessNotConfigured", "serviceDisabled"]) { key = "youtube_error_setup" }
        else if !reasons.isDisjoint(with: ["liveStreamingNotEnabled", "livePermissionBlocked", "insufficientLivePermissions"]) { key = "youtube_error_live" }
        // Read only by the comments, which stop quietly: this key never reaches the screen.
        else if !reasons.isDisjoint(with: ["liveChatDisabled", "liveChatEnded", "liveChatNotFound"]) { key = "youtube_chat_closed" }
        else if status == 429 || !reasons.isDisjoint(with: ["quotaExceeded", "dailyLimitExceeded", "rateLimitExceeded", "userRequestsExceedRateLimit"]) { key = "youtube_error_quota" }
        else if !reasons.isDisjoint(with: ["insufficientPermissions", "forbidden"]) { key = "youtube_error_auth" }
        else { key = "youtube_error_api" }
        return YouTubeError(key)
    }
}

struct YouTubeAPI {
    let transport: YouTubeTransport

    func channels() async throws -> [YouTubeChannel] {
        let result = try await transport.request("GET", "youtube/v3/channels", query: ["part": "snippet", "mine": "true", "maxResults": "50"], body: nil)
        let channels = (result["items"] as? [[String: Any]] ?? []).compactMap { item -> YouTubeChannel? in
            guard let id = item["id"] as? String, let title = (item["snippet"] as? [String: Any])?["title"] as? String else { return nil }
            return YouTubeChannel(id: id, title: title)
        }
        guard !channels.isEmpty else { throw YouTubeError("youtube_error_channel") }
        return channels
    }

    func checkChannel(_ id: String) async throws {
        guard try await channels().contains(where: { $0.id == id }) else { throw YouTubeError("youtube_error_channel_changed") }
    }

    func createStream() async throws -> YouTubeStream {
        let result = try await transport.request("POST", "youtube/v3/liveStreams", query: ["part": "id,cdn,snippet,contentDetails"], body: [
            "snippet": ["title": "Stream My Drone"],
            "cdn": ["ingestionType": "rtmp", "frameRate": "variable", "resolution": "variable"],
            "contentDetails": ["isReusable": true],
        ])
        let id = try identifier(result)
        do {
            guard let ingest = (result["cdn"] as? [String: Any])?["ingestionInfo"] as? [String: Any],
                  let address = ingest["rtmpsIngestionAddress"] as? String, address.hasPrefix("rtmps://"),
                  let key = ingest["streamName"] as? String else { throw YouTubeError() }
            let server = try validateServerUrl(address)
            try validateStreamKey(key)
            return YouTubeStream(id: id, serverUrl: server, key: key)
        } catch {
            try? await deleteStream(id)
            throw YouTubeError()
        }
    }

    func deleteStream(_ id: String) async throws {
        _ = try await transport.request("DELETE", "youtube/v3/liveStreams", query: ["id": id], body: nil)
    }

    func createBroadcast(_ connection: YouTubeConnection) async throws -> String {
        try connection.validate()
        let result = try await transport.request("POST", "youtube/v3/liveBroadcasts", query: ["part": "id,snippet,status,contentDetails"], body: [
            "snippet": ["title": try validateYouTubeTitle(connection.title), "scheduledStartTime": ISO8601DateFormatter().string(from: Date().addingTimeInterval(10))],
            "status": ["privacyStatus": connection.privacy, "selfDeclaredMadeForKids": connection.madeForKids],
            "contentDetails": ["enableAutoStart": true, "enableAutoStop": true, "latencyPreference": connection.latencyPreference,
                               "monitorStream": ["enableMonitorStream": false]],
        ])
        return try identifier(result)
    }

    func bind(_ broadcastId: String, streamId: String) async throws {
        _ = try await transport.request("POST", "youtube/v3/liveBroadcasts/bind", query: ["part": "id", "id": broadcastId, "streamId": streamId], body: nil)
    }

    /// What YouTube says about the app's broadcast; nil once YouTube no longer has it.
    func broadcastStatus(_ id: String, channelId: String, streamId: String) async throws -> YouTubeBroadcastStatus? {
        let result = try await transport.request("GET", "youtube/v3/liveBroadcasts", query: ["part": "id,snippet,status,contentDetails", "id": id], body: nil)
        guard let items = result["items"] as? [[String: Any]] else { throw YouTubeError() }
        guard let item = items.first else { return nil }
        guard items.count == 1, item["id"] as? String == id,
              (item["snippet"] as? [String: Any])?["channelId"] as? String == channelId,
              (item["contentDetails"] as? [String: Any])?["boundStreamId"] as? String == streamId else {
            throw YouTubeError("youtube_error_channel_changed")
        }
        guard let status = item["status"] as? [String: Any], let lifecycle = status["lifeCycleStatus"] as? String,
              let privacy = status["privacyStatus"] as? String else { throw YouTubeError() }
        let chat = (item["snippet"] as? [String: Any])?["liveChatId"] as? String
        return YouTubeBroadcastStatus(id: id, lifecycle: lifecycle, privacy: privacy, liveChatId: chat?.isEmpty == false ? chat : nil)
    }

    /// New messages in a live chat, oldest first. Costs 5 units of the quota every user of the app shares.
    func chat(_ liveChatId: String, pageToken: String?) async throws -> YouTubeChatPage {
        var query = [
            "part": "id,snippet,authorDetails",
            "liveChatId": liveChatId,
            "maxResults": "200",
            "fields": "nextPageToken,pollingIntervalMillis,items(id,snippet(publishedAt,hasDisplayContent,displayMessage),authorDetails(displayName,profileImageUrl))",
        ]
        query["pageToken"] = pageToken
        let result = try await transport.request("GET", "youtube/v3/liveChat/messages", query: query, body: nil)
        let comments: [LiveComment] = (result["items"] as? [[String: Any]] ?? []).compactMap { item in
            guard let id = item["id"] as? String, !id.isEmpty, let snippet = item["snippet"] as? [String: Any],
                  snippet["hasDisplayContent"] as? Bool != false else { return nil }
            let message = (snippet["displayMessage"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !message.isEmpty else { return nil }
            let author = item["authorDetails"] as? [String: Any]
            let name = (author?["displayName"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            return LiveComment(id: "youtube:\(id)", name: name?.isEmpty == false ? name : nil,
                               message: String(message.prefix(facebookCommentMaxChars)), at: youTubeCommentTime(snippet["publishedAt"] as? String),
                               avatar: commentAvatarURL(author?["profileImageUrl"] as? String))
        }
        let sorted = comments.enumerated().sorted { ($0.element.at, $0.offset) < ($1.element.at, $1.offset) }.map(\.element)
        let next = result["nextPageToken"] as? String
        return YouTubeChatPage(comments: sorted, nextPageToken: next?.isEmpty == false ? next : nil,
                               poll: .milliseconds((result["pollingIntervalMillis"] as? NSNumber)?.int64Value ?? 0))
    }

    /// Deletes only an unstarted event; completed/live videos are never deleted.
    func finish(_ id: String) async throws {
        let result = try await transport.request("GET", "youtube/v3/liveBroadcasts", query: ["part": "status", "id": id], body: nil)
        guard let items = result["items"] as? [[String: Any]] else { throw YouTubeError() }
        guard let item = items.first else { return }
        guard let status = (item["status"] as? [String: Any])?["lifeCycleStatus"] as? String else { throw YouTubeError() }
        if ["complete", "revoked"].contains(status) { return }
        if ["created", "ready"].contains(status) {
            _ = try await transport.request("DELETE", "youtube/v3/liveBroadcasts", query: ["id": id], body: nil)
        } else {
            _ = try await transport.request("POST", "youtube/v3/liveBroadcasts/transition", query: ["part": "id,status", "id": id, "broadcastStatus": "complete"], body: nil)
        }
    }

    private func identifier(_ json: [String: Any]) throws -> String {
        guard let id = json["id"] as? String, !id.isEmpty else { throw YouTubeError() }
        return id
    }
}
