import Foundation
import UIKit

/// The Instagram account the app's web page is signed in to, as the platform editor shows it.
struct InstagramAccount: Equatable {
    let username: String
    var fullName = ""
    var picture: UIImage?
}

/// What instagram-api.js reported about the signed-in account, with its picture's address.
struct ReportedInstagramAccount {
    let account: InstagramAccount
    let pictureUrl: URL?
}

private func validInstagramUsername(_ value: String) -> Bool {
    value.range(of: "^[A-Za-z0-9._]{1,30}$", options: .regularExpression) != nil
}

func parseInstagramAccount(_ json: Any?) -> ReportedInstagramAccount? {
    guard let json = json as? [String: Any], let username = json["username"] as? String, validInstagramUsername(username) else { return nil }
    let fullName = String(((json["fullName"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
    let picture = (json["picture"] as? String).flatMap { instagramPictureAllowed($0) ? URL(string: $0) : nil }
    return ReportedInstagramAccount(account: InstagramAccount(username: username, fullName: fullName), pictureUrl: picture)
}

/// Only a profile picture on Instagram's own image hosts is downloaded.
func instagramPictureAllowed(_ value: String?) -> Bool {
    guard let value, let components = URLComponents(string: value), let host = components.host?.lowercased() else { return false }
    return components.scheme == "https" && components.user == nil && components.password == nil &&
        (components.port == nil || components.port == 443) &&
        (host.hasSuffix(".fbcdn.net") || host.hasSuffix(".cdninstagram.com"))
}

/**
 * Keeps the signed-in account's name and a copy of its picture on this phone, in the app's own
 * storage and out of backups, so the editor can show who goes live. Signing out deletes both.
 */
@MainActor
final class InstagramAccountStore {
    nonisolated private static let maxPictureBytes = 1_048_576
    private let folder: URL
    private let nameFile: URL
    private let pictureFile: URL
    private var generation = 0

    init(directory: URL? = nil) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        folder = base.appendingPathComponent("instagram", isDirectory: true)
        nameFile = folder.appendingPathComponent("account.json")
        pictureFile = folder.appendingPathComponent("account-picture")
    }

    func load() -> InstagramAccount? {
        guard let data = try? Data(contentsOf: nameFile), data.count <= 4_096,
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: String],
              let username = json["username"], validInstagramUsername(username) else { return nil }
        return InstagramAccount(username: username, fullName: String((json["fullName"] ?? "").prefix(64)), picture: readPicture())
    }

    /// Saves `reported` now; its picture follows in the background through `onPicture`.
    func save(_ reported: ReportedInstagramAccount, onPicture: @escaping @MainActor (InstagramAccount) -> Void) -> InstagramAccount {
        generation += 1
        let ticket = generation
        let previous = load()?.username
        if let data = try? JSONSerialization.data(withJSONObject: ["username": reported.account.username, "fullName": reported.account.fullName]) {
            _ = write(data, to: nameFile)
        }
        // Another account's picture must never sit next to this name.
        var account = reported.account
        if previous == reported.account.username { account.picture = readPicture() } else { try? FileManager.default.removeItem(at: pictureFile) }
        guard let url = reported.pictureUrl else { return account }
        let saved = account
        Task { [weak self] in
            guard let data = await Self.download(url) else { return }
            guard let self, ticket == self.generation, self.write(data, to: self.pictureFile), let picture = self.readPicture() else { return }
            var updated = saved
            updated.picture = picture
            onPicture(updated)
        }
        return account
    }

    func clear() {
        generation += 1
        try? FileManager.default.removeItem(at: folder)
    }

    private func readPicture() -> UIImage? {
        guard let data = try? Data(contentsOf: pictureFile), data.count <= Self.maxPictureBytes else { return nil }
        return UIImage(data: data)
    }

    private func write(_ data: Data, to file: URL) -> Bool {
        var directory = folder
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            // Like the Android app's backup rules: the account never leaves this phone.
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? directory.setResourceValues(values)
            try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            return true
        } catch {
            return false
        }
    }

    /// The picture's bytes when they are a decodable image of a sensible size, else nil.
    nonisolated private static func download(_ url: URL) async -> Data? {
        guard instagramPictureAllowed(url.absoluteString) else { return nil }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        request.httpShouldHandleCookies = false
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        guard let (data, response) = try? await session.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200, data.count <= maxPictureBytes,
              let image = UIImage(data: data), image.size.width >= 1, image.size.height >= 1,
              image.size.width * image.scale <= 2_048, image.size.height * image.scale <= 2_048 else { return nil }
        return data
    }

    private final class NoRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? { nil }
    }
}
