import Foundation

/*
 * The Instagram rules shared with the Android app (InstagramSetup.kt, InstagramProducerSession.kt,
 * InstagramPublishRequest.kt, InstagramEndRequest.kt): which pages the retained Instagram page may
 * show, which answers of Instagram's web Live API are accepted, and the requests that start and
 * end one created broadcast.
 */

/// The stream address and key of a broadcast Instagram created; never logged.
struct InstagramCredentials {
    let serverUrl: String
    let streamKey: String
}

/// The audience the app chooses in Instagram's Producer. First use defaults to Practice.
enum InstagramAudience: String, CaseIterable, Identifiable {
    case practice = "PRACTICE"
    case `public` = "PUBLIC"

    var id: String { rawValue }
    var labelKey: String { self == .practice ? "instagram_audience_practice" : "instagram_audience_public" }
    var hintKey: String { self == .practice ? "instagram_audience_practice_hint" : "instagram_audience_public_hint" }

    static func fromStorage(_ value: String?) -> InstagramAudience { value.flatMap(InstagramAudience.init(rawValue:)) ?? .practice }
}

/// One confirmed title, retained through setup and reused when a platform is added while live.
struct BroadcastStartRequest: Equatable {
    let profileIds: [String]
    let title: String
    var instagramAudience: InstagramAudience = .practice

    init(profileIds: [String], title: String, instagramAudience: InstagramAudience = .practice) throws {
        var seen = Set<String>()
        self.profileIds = profileIds.filter { seen.insert($0).inserted }
        self.title = try validateBroadcastTitle(title)
        self.instagramAudience = instagramAudience
    }
}

func validateBroadcastTitle(_ value: String) throws -> String { try validateYouTubeTitle(value) }

/// The last title, a connected YouTube's title, or the app's name: the first one that is valid.
func initialBroadcastTitle(saved: String?, profiles: [DestinationProfile]) -> String {
    let candidates = [saved].compactMap { $0 } + profiles.compactMap { $0.youtube?.title ?? $0.facebook?.title } + ["Stream My Drone"]
    return candidates.lazy.compactMap { try? validateBroadcastTitle($0) }.first ?? "Stream My Drone"
}

/// Instagram's own pages, never its sign-in, checkpoint or 2FA pages.
func instagramCaptureOrigin(_ url: URL?) -> Bool {
    guard let url, let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
    guard components.scheme == "https", components.host == "www.instagram.com", components.user == nil,
          components.password == nil, components.port == nil || components.port == 443 else { return false }
    return components.path.range(of: "^/(accounts|auth_platform|challenge|checkpoint)(/|$)", options: .regularExpression) == nil
}

/// The retained page may only go to Instagram and the Facebook sign-in it offers.
func instagramNavigationAllowed(_ url: URL?) -> Bool {
    guard let url, let components = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
    return components.scheme == "https" && components.user == nil && components.password == nil &&
        (components.port == nil || components.port == 443) &&
        ["www.instagram.com", "instagram.com", "www.facebook.com", "m.facebook.com"].contains(components.host ?? "")
}

/// Instagram's RTMPS ingest, without the stream key, user info, query or fragment.
func validateInstagramServer(_ value: String) throws -> String {
    var server = value.trimmingCharacters(in: .whitespacesAndNewlines)
    while server.hasSuffix("/") { server.removeLast() }
    guard let components = URLComponents(string: server), let host = components.host?.lowercased(),
          components.scheme == "rtmps",
          host == "instagram.com" || host.hasSuffix(".instagram.com") || host.hasSuffix(".fbcdn.net"),
          components.user == nil, components.password == nil, components.query == nil, components.fragment == nil,
          components.path == "/rtmp", components.port.map({ (1...65_535).contains($0) }) ?? true else {
        throw DestinationProfileError("instagram_error_server")
    }
    return server
}

/// A real key, not Instagram's masked placeholder or an address.
func validateInstagramKey(_ value: String) throws -> String {
    let key = value.trimmingCharacters(in: .whitespacesAndNewlines)
    do { try validateStreamKey(key) } catch { throw DestinationProfileError("instagram_error_key") }
    guard !key.contains("*"), key.contains(where: { $0.isLetter || $0.isNumber }) else { throw DestinationProfileError("instagram_error_key") }
    return key
}

/// What one run of instagram-api.js answered, or nil for anything else.
func decodeInstagramApi(_ raw: Any?) -> [String: Any]? {
    guard let text = raw as? String, text.utf8.count <= 16_384, let data = text.data(using: .utf8) else { return nil }
    return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
}

/// Instagram's upload URL is the RTMPS server and the stream key in one: `…/rtmp/<key>`.
func instagramUploadCredentials(_ uploadUrl: String) -> InstagramCredentials? {
    guard uploadUrl.hasPrefix("rtmps://"), let split = uploadUrl.range(of: "/rtmp/"),
          let server = try? validateInstagramServer(String(uploadUrl[..<split.lowerBound]) + "/rtmp"),
          let key = try? validateInstagramKey(String(uploadUrl[split.upperBound...])) else { return nil }
    return InstagramCredentials(serverUrl: server, streamKey: key)
}

func instagramBroadcastId(_ value: Any?) -> String? {
    guard let text = value as? String, text.range(of: "^[0-9]{5,30}$", options: .regularExpression) != nil else { return nil }
    return text
}

/// True when the cookie names include Instagram's sign-in cookie; values are never read.
func instagramSignedInCookies(_ names: [String]) -> Bool { names.contains("sessionid") }

/// One explicit app Start: Instagram's start for one created broadcast, tried while video
/// reaches Instagram until the deadline. Never persisted.
final class InstagramPublishRequest {
    static let videoSettle: TimeInterval = 3
    static let retryAfter: TimeInterval = 3

    let profileId: String
    let broadcastId: String
    /// System uptime, in seconds.
    let deadline: TimeInterval
    private var videoSince: TimeInterval?
    private var nextTry: TimeInterval = 0

    init(profileId: String, broadcastId: String, deadline: TimeInterval) {
        self.profileId = profileId
        self.broadcastId = broadcastId
        self.deadline = deadline
    }

    func valid(now: TimeInterval, active: Bool) -> Bool { active && now < deadline }

    /// Video has reached Instagram for long enough that its ingest has a picture to show.
    func videoArrived(now: TimeInterval) -> Bool {
        let since = videoSince ?? now
        videoSince = since
        return now - since >= Self.videoSettle
    }

    func mayTry(now: TimeInterval) -> Bool { now >= nextTry }

    /// A start Instagram did not accept waits before the next one.
    func tried(now: TimeInterval) { nextTry = now + Self.retryAfter }
}

/// One End of a broadcast created through Instagram's API, within its deadline.
final class InstagramEndRequest {
    let profileId: String
    let broadcastId: String
    let deadline: TimeInterval

    init(profileId: String, broadcastId: String, deadline: TimeInterval) {
        self.profileId = profileId
        self.broadcastId = broadcastId
        self.deadline = deadline
    }
}

/// Positive evidence from the retained Producer, separate from RTMP delivery. Never persisted.
struct InstagramPublicationConfirmation: Equatable {
    let profileId: String
    /// System uptime, in seconds.
    let since: TimeInterval
}

func instagramConfirmedOutput(profileId: String, output: OutputSnapshot?, confirmation: InstagramPublicationConfirmation?) -> Bool {
    guard confirmation?.profileId == profileId, let output, output.id == profileId else { return false }
    return liveOutputStatuses.contains(output.status) && output.outboundBytes > 0
}

/// A Swift string as a JavaScript string literal, for the script's placeholders.
func javaScriptLiteral(_ value: String) -> String {
    let data = (try? JSONSerialization.data(withJSONObject: value, options: .fragmentsAllowed)) ?? Data("\"\"".utf8)
    return String(decoding: data, as: UTF8.self)
}
