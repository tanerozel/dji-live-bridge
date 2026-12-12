import AuthenticationServices
import Foundation
import UIKit

/**
 * "Connect Twitch": Twitch's Device Code flow fetches the channel's stream key once.
 *
 * Twitch accepts only HTTPS redirect URLs, so the app cannot receive a login redirect. Instead it
 * shows Twitch's activate page (with the code filled in) and asks Twitch every few seconds whether
 * the user approved. Once the key is read the token is revoked: no Twitch login is kept, only the
 * key, in the Keychain like any other. The app is registered as a Public client, so it has no secret.
 */
let twitchClientId = "os0aztvjxwsoczo8pg8siqzupjgbpr"
private let twitchScope = "channel:read:stream_key"
private let deviceGrant = "urn:ietf:params:oauth:grant-type:device_code"

var twitchConfigured: Bool { !twitchClientId.isEmpty }

struct TwitchError: Error, Equatable {
    let key: String
    var text: UiText { .tr(key) }
    init(_ key: String = "twitch_error_api") { self.key = key }

    static let denied = TwitchError("twitch_error_denied")
    static let expired = TwitchError("twitch_error_expired")
    static let streamingBlocked = TwitchError("twitch_error_streaming")
    static let network = TwitchError("twitch_error_network")
}

struct TwitchDeviceCode {
    let deviceCode: String
    /// What the user types on twitch.tv/activate, on this phone or any other device.
    let userCode: String
    let verificationUri: URL
    let interval: Int
    let expiresIn: Int
}

/// Its description hides the key, so it stays out of logs.
struct TwitchStreamKey: CustomStringConvertible, CustomDebugStringConvertible {
    let connection: TwitchConnection
    let key: String
    var description: String { "TwitchStreamKey(\(connection.login))" }
    var debugDescription: String { description }
}

/**
 * Public facts about the connected channel, kept with the profile to show the account and link to
 * the stream. The key itself is in the Keychain like any other; no Twitch login is kept.
 */
struct TwitchConnection: Codable, Equatable {
    let login: String
    let displayName: String

    /// Where viewers watch; Twitch channels live at their login name.
    var channelURL: URL { URL(string: "https://www.twitch.tv/\(login)")! }

    func validate() throws {
        guard (1...25).contains(login.count),
              login.unicodeScalars.allSatisfy({ ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "_" }),
              !displayName.isEmpty, displayName.count <= 50 else { throw TwitchError() }
    }
}

protocol TwitchTransport {
    func request(_ method: String, _ url: URL, form: [String: String], headers: [String: String]) async throws -> (status: Int, json: [String: Any])
}

struct TwitchAPI {
    let transport: TwitchTransport
    var clientId = twitchClientId

    func startDeviceFlow() async throws -> TwitchDeviceCode {
        let (status, json) = try await transport.request("POST", URL(string: "https://id.twitch.tv/oauth2/device")!,
                                                         form: ["client_id": clientId, "scopes": twitchScope], headers: [:])
        guard status == 200,
              let uri = (json["verification_uri"] as? String).flatMap(URL.init(string:)), isTwitchPage(uri),
              let deviceCode = json["device_code"] as? String, !deviceCode.isEmpty else { throw TwitchError() }
        let userCode = json["user_code"] as? String ?? ""
        return TwitchDeviceCode(deviceCode: deviceCode, userCode: userCode, verificationUri: uri,
                                interval: json["interval"] as? Int ?? 5, expiresIn: json["expires_in"] as? Int ?? 1800)
    }

    /// The access token, or nil while the user has not answered yet (`slowDown` runs when Twitch asks to poll less).
    func pollToken(_ deviceCode: String, slowDown: () -> Void = {}) async throws -> String? {
        let (status, json) = try await transport.request(
            "POST", URL(string: "https://id.twitch.tv/oauth2/token")!,
            form: ["client_id": clientId, "scopes": twitchScope, "device_code": deviceCode, "grant_type": deviceGrant], headers: [:])
        if status == 200 {
            guard let token = json["access_token"] as? String, !token.isEmpty else { throw TwitchError() }
            return token
        }
        switch json["message"] as? String {
        case "authorization_pending": return nil
        case "slow_down": slowDown(); return nil
        // Declined, expired or already used: this code will never be approved.
        default: throw (400...499).contains(status) ? TwitchError.denied : TwitchError()
        }
    }

    /// Checks whose token it is and that it may read the key, then reads the key.
    func streamKey(token: String) async throws -> TwitchStreamKey {
        let (status, user) = try await transport.request("GET", URL(string: "https://id.twitch.tv/oauth2/validate")!,
                                                         form: [:], headers: ["Authorization": "OAuth \(token)"])
        guard status == 200 else { throw TwitchError.denied }
        let userId = user["user_id"] as? String ?? ""
        let scopes = user["scopes"] as? [String] ?? []
        guard !userId.isEmpty, user["client_id"] as? String == clientId, scopes.contains(twitchScope) else { throw TwitchError.denied }

        var components = URLComponents(string: "https://api.twitch.tv/helix/streams/key")!
        components.queryItems = [URLQueryItem(name: "broadcaster_id", value: userId)]
        let (keyStatus, json) = try await transport.request("GET", components.url!, form: [:],
                                                            headers: ["Authorization": "Bearer \(token)", "Client-Id": clientId])
        switch keyStatus {
        case 200: break
        case 401: throw TwitchError.denied
        // The account must finish Twitch's own steps (e.g. verify a phone or e-mail) before it may stream.
        case 403: throw TwitchError.streamingBlocked
        default: throw TwitchError()
        }
        guard let key = ((json["data"] as? [[String: Any]])?.first?["stream_key"] as? String), !key.isEmpty else { throw TwitchError() }
        let login = (user["login"] as? String ?? "").lowercased()
        let connection = TwitchConnection(login: login, displayName: await displayName(token: token, userId: userId) ?? login)
        try connection.validate()
        return TwitchStreamKey(connection: connection, key: key)
    }

    /// The channel's name as written on Twitch ("DronePilot"); only for showing, so a failure is not one.
    private func displayName(token: String, userId: String) async -> String? {
        var components = URLComponents(string: "https://api.twitch.tv/helix/users")!
        components.queryItems = [URLQueryItem(name: "id", value: userId)]
        guard let (status, json) = try? await transport.request("GET", components.url!, form: [:],
                                                                headers: ["Authorization": "Bearer \(token)", "Client-Id": clientId]),
              status == 200,
              let name = (json["data"] as? [[String: Any]])?.first?["display_name"] as? String,
              !name.isEmpty, name.count <= 50 else { return nil }
        return name
    }

    func revoke(token: String) async throws {
        _ = try await transport.request("POST", URL(string: "https://id.twitch.tv/oauth2/revoke")!,
                                        form: ["client_id": clientId, "token": token], headers: [:])
    }
}

/// Only Twitch's own HTTPS pages are opened.
func isTwitchPage(_ url: URL) -> Bool {
    guard url.scheme == "https", let host = url.host?.lowercased() else { return false }
    return host == "twitch.tv" || host.hasSuffix(".twitch.tv")
}

/**
 * The whole connection. `open` shows Twitch's activate page; then Twitch is asked every few
 * seconds until the user approves, declines or the code expires. Closing the page does not stop
 * it: the code may still be entered in a browser or on another device. Cancel the task to give up.
 */
@MainActor
func connectTwitch(
    api: TwitchAPI,
    open: (TwitchDeviceCode) async throws -> Void,
    now: () -> Date = Date.init,
    sleep: (UInt64) async throws -> Void = { try await Task.sleep(nanoseconds: $0) }
) async throws -> TwitchStreamKey {
    let code = try await api.startDeviceFlow()
    try await open(code)
    let deadline = now().addingTimeInterval(TimeInterval(min(max(code.expiresIn, 60), 1800)))
    var interval = min(max(code.interval, 1), 30)
    var token: String?
    while token == nil {
        try await sleep(UInt64(interval) * 1_000_000_000)
        try Task.checkCancellation()
        if now() > deadline { throw TwitchError.expired }
        do {
            token = try await api.pollToken(code.deviceCode) { interval = min(interval + 5, 30) }
        } catch let error as TwitchError where error == .network {
            // A dropped connection while the user is on Twitch's page is worth another try.
            token = nil
        }
    }
    defer {
        // The key is all the app keeps; the token is useless afterwards.
        let token = token!
        Task { try? await api.revoke(token: token) }
    }
    return try await api.streamKey(token: token!)
}

/**
 * Shows Twitch's activate page in the system's secure web window, which shares Safari's Twitch
 * login. Nothing ever redirects back, so the app closes the window itself once Twitch answers.
 */
@MainActor
final class TwitchActivation: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var session: ASWebAuthenticationSession?

    /// `onCode` gets the code as soon as Twitch hands it out, for entering it somewhere else.
    func run(onCode: @escaping (TwitchDeviceCode) -> Void) async throws -> TwitchStreamKey {
        defer { close() }
        return try await connectTwitch(
            api: TwitchAPI(transport: HTTPSTwitchTransport()),
            open: { code in
                onCode(code)
                try self.show(code.verificationUri)
            }
        )
    }

    private func show(_ url: URL) throws {
        // Called only when the user closes the window; the app keeps waiting for the code.
        let completion: (URL?, Error?) -> Void = { [weak self] _, _ in
            Task { @MainActor in self?.session = nil }
        }
        let session: ASWebAuthenticationSession
        if #available(iOS 17.4, *) {
            session = ASWebAuthenticationSession(url: url, callback: .customScheme("streammydrone-twitch"), completionHandler: completion)
        } else {
            session = ASWebAuthenticationSession(url: url, callbackURLScheme: "streammydrone-twitch", completionHandler: completion)
        }
        session.presentationContextProvider = self
        session.prefersEphemeralWebBrowserSession = false
        self.session = session
        guard session.start() else {
            self.session = nil
            throw TwitchError()
        }
    }

    func close() {
        guard let session else { return }
        self.session = nil
        session.cancel()
    }

    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
                .first { $0.activationState == .foregroundActive }?.windows.first(where: \.isKeyWindow) ?? ASPresentationAnchor()
        }
    }
}

/// Ephemeral HTTPS session; never forwards the token through redirects or disk caches.
final class HTTPSTwitchTransport: NSObject, TwitchTransport, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func request(_ method: String, _ url: URL, form: [String: String], headers: [String: String]) async throws -> (status: Int, json: [String: Any]) {
        guard url.scheme == "https", let host = url.host, host == "id.twitch.tv" || host == "api.twitch.tv" else { throw TwitchError() }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        if !form.isEmpty {
            var body = URLComponents()
            body.queryItems = form.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
            // URLComponents leaves "+" alone, which a form body would read as a space.
            request.httpBody = Data((body.percentEncodedQuery ?? "").replacingOccurrences(of: "+", with: "%2B").utf8)
            request.setValue("application/x-www-form-urlencoded; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, data.count < 262_144 else { throw TwitchError() }
            let json = data.isEmpty ? [:] : ((try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:])
            return (http.statusCode, json)
        } catch let error as TwitchError { throw error }
        catch is CancellationError { throw CancellationError() }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch { throw TwitchError.network }
    }
}
