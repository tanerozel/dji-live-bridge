import AuthenticationServices
import CryptoKit
import Foundation
import UIKit

/**
 * "Connect Kick": Kick's OAuth login (authorization code with PKCE) fetches the channel's stream
 * key once. Kick's token endpoint always asks for the client secret, and the app has no server,
 * so the secret ships inside the app (agreed 2026-12-22): someone who digs it out can only show
 * Kick's own consent page under this app's name. Once the key is read the token is revoked: no
 * Kick login is kept, only the key, in the Keychain like any other.
 *
 * The client ID and secret come from KickSecrets.xcconfig (see Kick.xcconfig), never from the repo.
 */
/// Kick only accepts https redirects, so it sends the login back to a page on the app's website
/// (site/kick-callback.html), which hands the code and state on to `kickAppCallback`.
let kickRedirectURI = "https://streammydrone.com/kick-callback.html"
let kickAppCallback = "streammydrone://kick"
private let kickScopes = "user:read channel:read streamkey:read"

private func infoString(_ key: String) -> String {
    (Bundle.main.object(forInfoDictionaryKey: key) as? String)?.trimmingCharacters(in: .whitespaces) ?? ""
}

let kickClientId = infoString("KickClientID")
let kickClientSecret = infoString("KickClientSecret")
var kickConfigured: Bool { !kickClientId.isEmpty && !kickClientSecret.isEmpty && !kickClientId.hasPrefix("$(") }

struct KickError: Error, Equatable {
    let key: String
    var text: UiText { .tr(key) }
    init(_ key: String = "kick_error_api") { self.key = key }

    static let denied = KickError("kick_error_denied")
    static let setup = KickError("kick_error_setup")
    static let network = KickError("kick_error_network")
}

/**
 * Public facts about the connected channel, kept with the profile to show the account, link to
 * the stream and read its chat. The key itself is in the Keychain like any other.
 */
struct KickConnection: Codable, Equatable {
    let slug: String
    let username: String

    /// Where viewers watch; Kick channels live at their slug.
    var channelURL: URL { URL(string: "https://kick.com/\(slug)")! }

    func validate() throws {
        guard isKickSlug(slug), !username.isEmpty, username.count <= 64 else { throw KickError() }
    }
}

func isKickSlug(_ value: String) -> Bool {
    (1...64).contains(value.count) &&
        value.unicodeScalars.allSatisfy { ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "_" || $0 == "-" }
}

/// Its description hides the key, so it stays out of logs.
struct KickStreamKey: CustomStringConvertible, CustomDebugStringConvertible {
    let connection: KickConnection
    let serverUrl: String
    let key: String
    var description: String { "KickStreamKey(\(connection.slug))" }
    var debugDescription: String { description }
}

private func base64URL(_ data: Data) -> String {
    data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "=", with: "")
}

/// Form and query encoding: only unreserved characters stay as they are, so spaces go as %20.
func kickFormEncode(_ values: [(String, String)]) -> String {
    var allowed = CharacterSet.alphanumerics
    allowed.insert(charactersIn: "-._~")
    return values.map { key, value in
        "\(key.addingPercentEncoding(withAllowedCharacters: allowed)!)=\(value.addingPercentEncoding(withAllowedCharacters: allowed)!)"
    }.joined(separator: "&")
}

/// One login attempt: the state that must come back and the PKCE verifier that proves it is ours.
struct KickLogin {
    let state: String
    let verifier: String

    static func create() -> KickLogin {
        func token(_ count: Int) -> String {
            var bytes = [UInt8](repeating: 0, count: count)
            _ = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
            return base64URL(Data(bytes))
        }
        return KickLogin(state: token(24), verifier: token(48))
    }

    func authorizeURL(clientId: String) -> URL {
        let challenge = base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
        let query = kickFormEncode([
            ("response_type", "code"),
            ("client_id", clientId),
            ("redirect_uri", kickRedirectURI),
            ("scope", kickScopes),
            ("code_challenge", challenge),
            ("code_challenge_method", "S256"),
            ("state", state),
        ])
        return URL(string: "https://id.kick.com/oauth/authorize?\(query)")!
    }

    /// The code from Kick's redirect, after checking it answers this login.
    func code(_ callback: URL) throws -> String {
        guard let components = URLComponents(url: callback, resolvingAgainstBaseURL: false),
              "\(components.scheme ?? "")://\(components.host ?? "")" == kickAppCallback else { throw KickError() }
        let items = components.queryItems ?? []
        func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
        guard value("state") == state else { throw KickError() }
        if value("error") != nil { throw KickError.denied }
        guard let code = value("code"), !code.isEmpty else { throw KickError() }
        return code
    }
}

protocol KickTransport {
    func request(_ method: String, _ url: URL, body: String?, contentType: String?, headers: [String: String]) async throws -> (status: Int, data: Data)
}

private func kickJSON(_ data: Data) -> [String: Any] {
    (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
}

private let kickForm = "application/x-www-form-urlencoded; charset=UTF-8"

struct KickAPI {
    let transport: KickTransport
    var clientId = kickClientId
    var clientSecret = kickClientSecret

    func token(code: String, verifier: String) async throws -> String {
        let (status, data) = try await transport.request(
            "POST", URL(string: "https://id.kick.com/oauth/token")!,
            body: kickFormEncode([
                ("grant_type", "authorization_code"),
                ("client_id", clientId),
                ("client_secret", clientSecret),
                ("redirect_uri", kickRedirectURI),
                ("code_verifier", verifier),
                ("code", code),
            ]),
            contentType: kickForm, headers: [:])
        if status == 400 || status == 401 { throw KickError.denied }
        guard status == 200, let token = kickJSON(data)["access_token"] as? String, !token.isEmpty else { throw KickError() }
        return token
    }

    /// The signed-in user's channel, with its stream URL and key.
    func streamKey(token: String) async throws -> KickStreamKey {
        let auth = ["Authorization": "Bearer \(token)"]
        let (status, data) = try await transport.request("GET", URL(string: "https://api.kick.com/public/v1/channels")!,
                                                         body: nil, contentType: nil, headers: auth)
        if status == 401 || status == 403 { throw KickError.denied }
        guard status == 200,
              let channel = (kickJSON(data)["data"] as? [[String: Any]])?.first,
              let slug = (channel["slug"] as? String)?.lowercased(), isKickSlug(slug),
              let stream = channel["stream"] as? [String: Any],
              let key = stream["key"] as? String, !key.isEmpty else { throw KickError() }
        let serverUrl = kickServerUrl(stream["url"] as? String ?? "")
        // The name as the user wrote it; the slug is only the lowercase address.
        var name = slug
        if let (userStatus, users) = try? await transport.request("GET", URL(string: "https://api.kick.com/public/v1/users")!,
                                                                  body: nil, contentType: nil, headers: auth),
           userStatus == 200,
           let written = ((kickJSON(users)["data"] as? [[String: Any]])?.first?["name"] as? String)?.trimmingCharacters(in: .whitespaces),
           !written.isEmpty, written.count <= 64 {
            name = written
        }
        let connection = KickConnection(slug: slug, username: name)
        try connection.validate()
        return KickStreamKey(connection: connection, serverUrl: serverUrl, key: key)
    }

    func revoke(token: String) async throws {
        let basic = Data("\(clientId):\(clientSecret)".utf8).base64EncodedString()
        _ = try await transport.request("POST", URL(string: "https://id.kick.com/oauth/revoke")!,
                                        body: kickFormEncode([("token", token), ("token_type_hint", "access_token")]),
                                        contentType: kickForm, headers: ["Authorization": "Basic \(basic)"])
    }
}

/**
 * Kick hands out its ingest as "rtmps://<host>" or with the "/app" application; the relay puts the
 * key after the application, so a bare host gets Kick's usual one. Anything else falls back to the
 * address the app already knows.
 */
func kickServerUrl(_ value: String) -> String {
    let fallback = DestinationKind.kick.defaultServerUrl!
    guard let components = URLComponents(string: value.trimmingCharacters(in: .whitespaces)),
          components.scheme == "rtmps", let host = components.host, !host.isEmpty else { return fallback }
    var path = components.path
    while path.hasSuffix("/") { path.removeLast() }
    if path.isEmpty { path = "/app" }
    return "rtmps://\(host):\(components.port ?? 443)\(path)"
}

/// Reads the key with a code from Kick's redirect, then revokes the token.
func connectKick(api: KickAPI, login: KickLogin, callback: URL) async throws -> KickStreamKey {
    let token = try await api.token(code: login.code(callback), verifier: login.verifier)
    do {
        let key = try await api.streamKey(token: token)
        // The key is all the app keeps; the token is useless afterwards.
        try? await api.revoke(token: token)
        return key
    } catch {
        try? await api.revoke(token: token)
        throw error
    }
}

/**
 * Shows Kick's login in the system's secure web window, which shares Safari's Kick login, and
 * takes the redirect back to streammydrone://kick (forwarded by the website's callback page).
 */
@MainActor
final class KickAuthorization: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var session: ASWebAuthenticationSession?

    func run() async throws -> KickStreamKey {
        guard kickConfigured else { throw KickError.setup }
        let login = KickLogin.create()
        let callback = try await show(login.authorizeURL(clientId: kickClientId))
        return try await connectKick(api: KickAPI(transport: HTTPSKickTransport()), login: login, callback: callback)
    }

    private func show(_ url: URL) async throws -> URL {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<URL, Error>) in
                let completion: (URL?, Error?) -> Void = { [weak self] url, error in
                    Task { @MainActor in self?.session = nil }
                    if let url {
                        continuation.resume(returning: url)
                    } else if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
                        continuation.resume(throwing: CancellationError())
                    } else {
                        continuation.resume(throwing: KickError())
                    }
                }
                let session: ASWebAuthenticationSession
                if #available(iOS 17.4, *) {
                    session = ASWebAuthenticationSession(url: url, callback: .customScheme("streammydrone"), completionHandler: completion)
                } else {
                    session = ASWebAuthenticationSession(url: url, callbackURLScheme: "streammydrone", completionHandler: completion)
                }
                session.presentationContextProvider = self
                session.prefersEphemeralWebBrowserSession = false
                self.session = session
                if !session.start() {
                    self.session = nil
                    continuation.resume(throwing: KickError.setup)
                }
            }
        } onCancel: {
            Task { @MainActor in self.close() }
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

private let kickHosts: Set<String> = ["id.kick.com", "api.kick.com", "kick.com", "web.kick.com"]

/// Ephemeral HTTPS session; never forwards the token or the secret through redirects or disk caches.
final class HTTPSKickTransport: NSObject, KickTransport, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func request(_ method: String, _ url: URL, body: String?, contentType: String?, headers: [String: String]) async throws -> (status: Int, data: Data) {
        guard url.scheme == "https", let host = url.host, kickHosts.contains(host) else { throw KickError() }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        if let body {
            request.httpBody = Data(body.utf8)
            if let contentType { request.setValue(contentType, forHTTPHeaderField: "Content-Type") }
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
            guard let http = response as? HTTPURLResponse, data.count < 1_048_576 else { throw KickError() }
            return (http.statusCode, data)
        } catch let error as KickError { throw error }
        catch is CancellationError { throw CancellationError() }
        catch let error as URLError where error.code == .cancelled { throw CancellationError() }
        catch { throw KickError.network }
    }
}
