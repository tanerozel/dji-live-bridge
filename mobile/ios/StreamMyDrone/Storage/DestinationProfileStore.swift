import Foundation
import Security

/**
 * Supported platforms in display order. `brandName` is nil for a custom server, which is named
 * in the app's language instead. `defaultServerUrl` is each platform's published ingest address;
 * TikTok and custom servers hand out their own address, so they have none.
 */
enum DestinationKind: String, CaseIterable, Identifiable {
    case youtube, instagram, facebook, tiktok, twitch, kick, custom

    var id: String { rawValue }

    var brandName: String? {
        switch self {
        case .instagram: "Instagram"
        case .tiktok: "TikTok"
        case .youtube: "YouTube"
        case .facebook: "Facebook"
        case .twitch: "Twitch"
        case .kick: "Kick"
        case .custom: nil
        }
    }

    var defaultServerUrl: String? {
        switch self {
        case .youtube: "rtmps://a.rtmps.youtube.com/live2"
        case .facebook: "rtmps://live-api-s.facebook.com:443/rtmp"
        case .twitch: "rtmps://live.twitch.tv/app"
        case .kick: "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app"
        case .instagram, .tiktok, .custom: nil
        }
    }

    static func fromStorage(_ value: String) -> DestinationKind {
        DestinationKind(rawValue: value) ?? .custom
    }
}

struct DestinationProfile: Identifiable, Equatable {
    let id: String
    let name: String
    let kind: DestinationKind
    let serverUrl: String
    var youtube: YouTubeConnection? = nil
    /// A connected Facebook account; its live videos get their stream URL when they start.
    var facebook: FacebookConnection? = nil
    /// The Twitch channel whose key the app fetched; nil for a key pasted by hand.
    var twitch: TwitchConnection? = nil
    /// The Kick channel whose key the app fetched; nil for a key pasted by hand.
    var kick: KickConnection? = nil
}

struct DestinationProfiles: Equatable {
    var profiles: [DestinationProfile] = []
    /// Where the next broadcast goes, in the order the user picked them.
    var selectedProfileIds: [String] = []

    var selectedProfiles: [DestinationProfile] {
        selectedProfileIds.compactMap { id in profiles.first { $0.id == id } }
    }

    func isSelected(_ profileId: String) -> Bool { selectedProfileIds.contains(profileId) }
}

struct DestinationCredentials {
    let serverUrl: String
    let streamKey: String
}

/// A problem with the saved platforms, in words for the screen.
struct DestinationProfileError: Error {
    let text: UiText

    init(_ key: String) { text = .tr(key) }
}

/// Where stream keys are kept: the Keychain in the app, memory in tests.
protocol StreamKeyStore {
    func save(_ key: String, for profileId: String) throws
    func load(for profileId: String) throws -> String
    func delete(for profileId: String)
}

/**
 * The saved platforms. Their names, kinds and server addresses are written atomically to a JSON
 * file in Application Support that is excluded from backups; each stream key is a Keychain item
 * that never leaves this device (no iCloud Keychain, no backup) and is readable only while the
 * phone is unlocked. Keys are never written to the file, logs or notifications. Every access
 * holds one lock, so the store can be used from any thread.
 */
final class DestinationProfileStore: @unchecked Sendable {
    private static let lock = NSLock()
    private static let storageVersion = 1

    private let file: URL
    private let keys: StreamKeyStore

    init(directory: URL? = nil, keys: StreamKeyStore = KeychainStreamKeyStore()) {
        let base = directory ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        file = base.appendingPathComponent("destination-profiles-v1.json")
        self.keys = keys
    }

    func load() throws -> DestinationProfiles {
        try Self.lock.withLock { try readRecords() }
    }

    func save(
        existingId: String?,
        name: String,
        kind: DestinationKind,
        serverUrl: String,
        streamKey: String,
        youtube: YouTubeConnection? = nil,
        facebook: FacebookConnection? = nil,
        twitch: TwitchConnection? = nil,
        kick: KickConnection? = nil
    ) throws -> DestinationProfiles {
        try Self.lock.withLock {
            let normalizedName = try validateName(name)
            let normalizedUrl = try validateServerUrl(serverUrl)
            if let youtube {
                guard kind == .youtube else { throw DestinationProfileError("profile_error_corrupt") }
                try youtube.validate()
            }
            if let facebook {
                guard kind == .facebook else { throw DestinationProfileError("profile_error_corrupt") }
                try facebook.validate()
            }
            if let twitch {
                guard kind == .twitch else { throw DestinationProfileError("profile_error_corrupt") }
                do { try twitch.validate() } catch { throw DestinationProfileError("profile_error_corrupt") }
            }
            if let kick {
                guard kind == .kick else { throw DestinationProfileError("profile_error_corrupt") }
                do { try kick.validate() } catch { throw DestinationProfileError("profile_error_corrupt") }
            }
            var current = try readRecords()
            let index = existingId.flatMap { id in current.profiles.firstIndex { $0.id == id } }
            if existingId != nil && index == nil {
                throw DestinationProfileError("profile_error_not_found")
            }
            let id = existingId ?? UUID().uuidString.lowercased()
            let previousKey = streamKey.isEmpty ? nil : try? keys.load(for: id)
            if facebook != nil {
                // Facebook hands out a new stream URL for every live video; nothing to keep.
                guard streamKey.isEmpty else { throw DestinationProfileError("profile_error_corrupt") }
            } else if !streamKey.isEmpty {
                try validateStreamKey(streamKey)
                do {
                    try keys.save(streamKey, for: id)
                } catch {
                    throw DestinationProfileError("profile_error_key_encrypt")
                }
            } else if index == nil || index.map({ current.profiles[$0].facebook != nil }) == true {
                // A connected Facebook profile has no key to keep for a manual one.
                throw DestinationProfileError("profile_error_key_required")
            }
            let profile = DestinationProfile(id: id, name: normalizedName, kind: kind, serverUrl: normalizedUrl, youtube: youtube, facebook: facebook,
                                             twitch: twitch, kick: kick)
            if let index {
                current.profiles[index] = profile
            } else {
                current.profiles.append(profile)
                // A platform the user just added is one they mean to stream to.
                current.selectedProfileIds.append(id)
            }
            do { try writeRecords(current) }
            catch {
                if !streamKey.isEmpty {
                    if let previousKey { try? keys.save(previousKey, for: id) }
                    else { keys.delete(for: id) }
                }
                throw error
            }
            // A manual key saved earlier on this profile is no longer used.
            if facebook != nil { keys.delete(for: id) }
            return current
        }
    }

    /// Adds `profileId` to the platforms the next broadcast goes to, or takes it out.
    func setSelected(_ profileId: String, selected: Bool) throws -> DestinationProfiles {
        try Self.lock.withLock {
            var current = try readRecords()
            guard current.profiles.contains(where: { $0.id == profileId }) else {
                throw DestinationProfileError("profile_error_not_found")
            }
            current.selectedProfileIds.removeAll { $0 == profileId }
            if selected { current.selectedProfileIds.append(profileId) }
            try writeRecords(current)
            return current
        }
    }

    func delete(_ profileId: String) throws -> DestinationProfiles {
        try Self.lock.withLock {
            var current = try readRecords()
            guard current.profiles.contains(where: { $0.id == profileId }) else {
                throw DestinationProfileError("profile_error_not_found")
            }
            current.profiles.removeAll { $0.id == profileId }
            current.selectedProfileIds.removeAll { $0 == profileId }
            try writeRecords(current)
            keys.delete(for: profileId)
            return current
        }
    }

    func credentials(_ profileId: String) throws -> DestinationCredentials {
        try Self.lock.withLock {
            guard let profile = try readRecords().profiles.first(where: { $0.id == profileId }) else {
                throw DestinationProfileError("profile_error_not_found")
            }
            let streamKey: String
            do {
                streamKey = try keys.load(for: profile.id)
            } catch {
                throw DestinationProfileError("profile_error_key_decrypt")
            }
            return DestinationCredentials(serverUrl: profile.serverUrl, streamKey: streamKey)
        }
    }

    private func readRecords() throws -> DestinationProfiles {
        guard FileManager.default.fileExists(atPath: file.path) else { return DestinationProfiles() }
        let data: Data
        do {
            data = try Data(contentsOf: file)
        } catch {
            throw DestinationProfileError("profile_error_read")
        }
        let stored: StoredProfiles
        do {
            stored = try JSONDecoder().decode(StoredProfiles.self, from: data)
        } catch {
            throw DestinationProfileError("profile_error_corrupt")
        }
        guard stored.version == Self.storageVersion else {
            throw DestinationProfileError("profile_error_version")
        }
        let profiles = try stored.profiles.map {
            try $0.youtube?.validate()
            if $0.youtube != nil && $0.kind != DestinationKind.youtube.rawValue {
                throw DestinationProfileError("profile_error_corrupt")
            }
            do { try $0.facebook?.validate() } catch { throw DestinationProfileError("profile_error_corrupt") }
            if $0.facebook != nil && $0.kind != DestinationKind.facebook.rawValue {
                throw DestinationProfileError("profile_error_corrupt")
            }
            // Only shown, never needed to stream: an unreadable one is dropped, not the file.
            let twitch = $0.twitch.flatMap { (try? $0.validate()) == nil ? nil : $0 }
            let kick = $0.kick.flatMap { (try? $0.validate()) == nil ? nil : $0 }
            let kind = DestinationKind.fromStorage($0.kind)
            return DestinationProfile(id: $0.id, name: $0.name, kind: kind, serverUrl: currentServerUrl(kind, $0.serverUrl),
                                      youtube: $0.youtube, facebook: $0.facebook,
                                      twitch: $0.kind == DestinationKind.twitch.rawValue ? twitch : nil,
                                      kick: $0.kind == DestinationKind.kick.rawValue ? kick : nil)
        }
        var seen = Set<String>()
        let selected = stored.selectedProfileIds.filter { id in
            profiles.contains { $0.id == id } && seen.insert(id).inserted
        }
        return DestinationProfiles(profiles: profiles, selectedProfileIds: selected)
    }

    private func writeRecords(_ value: DestinationProfiles) throws {
        let stored = StoredProfiles(
            version: Self.storageVersion,
            selectedProfileIds: value.selectedProfileIds,
            profiles: value.profiles.map {
                StoredProfile(id: $0.id, name: $0.name, kind: $0.kind.rawValue, serverUrl: $0.serverUrl, youtube: $0.youtube, facebook: $0.facebook,
                              twitch: $0.twitch, kick: $0.kick)
            }
        )
        do {
            var directory = file.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            // Exclude the parent before the atomic write, so a crash or a failed file-flag
            // update cannot expose new account metadata to backup or undo a committed key.
            try directory.setResourceValues(values)
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            try encoder.encode(stored).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            var url = file
            try? url.setResourceValues(values)
        } catch {
            throw DestinationProfileError("profile_error_write")
        }
    }
}

private struct StoredProfiles: Codable {
    var version: Int
    var selectedProfileIds: [String]
    var profiles: [StoredProfile]
}

private struct StoredProfile: Codable {
    var id: String
    var name: String
    var kind: String
    var serverUrl: String
    var youtube: YouTubeConnection?
    var facebook: FacebookConnection?
    var twitch: TwitchConnection?
    var kick: KickConnection?
}

/// Stream keys as generic-password items of this app, one per profile.
struct KeychainStreamKeyStore: StreamKeyStore {
    private let service: String

    init(service: String = "com.streammydrone.app.stream-key") { self.service = service }

    private func query(_ profileId: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: profileId,
            kSecAttrSynchronizable as String: false,
        ]
    }

    func save(_ key: String, for profileId: String) throws {
        let data = Data(key.utf8)
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        var status = SecItemUpdate(query(profileId) as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query(profileId).merging(attributes) { $1 } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw KeychainError(status: status) }
    }

    func load(for profileId: String) throws -> String {
        var request = query(profileId)
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data, let key = String(data: data, encoding: .utf8) else {
            throw KeychainError(status: status)
        }
        return key
    }

    func delete(for profileId: String) {
        SecItemDelete(query(profileId) as CFDictionary)
    }
}

struct KeychainError: Error {
    let status: OSStatus
}

func validateName(_ value: String) throws -> String {
    let normalized = value.trimmingCharacters(in: .whitespacesAndNewlines)
    if normalized.isEmpty || normalized.count > 64 || normalized.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }) {
        throw DestinationProfileError("profile_error_name")
    }
    return normalized
}

func validateServerUrl(_ value: String) throws -> String {
    var normalized = value.trimmingCharacters(in: .whitespacesAndNewlines)
    while normalized.hasSuffix("/") { normalized.removeLast() }
    let authorityAndApp: Substring
    if normalized.hasPrefix("rtmps://") {
        authorityAndApp = normalized.dropFirst("rtmps://".count)
    } else if normalized.hasPrefix("rtmp://") {
        authorityAndApp = normalized.dropFirst("rtmp://".count)
    } else {
        throw DestinationProfileError("error_destination_scheme")
    }
    let separator = authorityAndApp.firstIndex(of: "/")
    let authority = separator.map { authorityAndApp[..<$0] } ?? ""
    let app = separator.map { authorityAndApp[authorityAndApp.index(after: $0)...] } ?? ""
    if authority.isEmpty || app.isEmpty || authority.contains("@") || normalized.contains("?") ||
        normalized.contains("#") || normalized.contains(where: \.isWhitespace) {
        throw DestinationProfileError("error_destination_server")
    }
    return normalized
}

func validateStreamKey(_ value: String) throws {
    let invalid = !(4...512).contains(value.count) || value.unicodeScalars.contains { scalar in
        scalar.value > 127 || CharacterSet.whitespacesAndNewlines.contains(scalar) ||
            CharacterSet.controlCharacters.contains(scalar) || scalar == "/" || scalar == "#"
    }
    if invalid { throw DestinationProfileError("error_stream_key") }
}

/// Twitch's address in the app until 1.5, before it sent to Twitch encrypted.
private let oldTwitchServerUrl = "rtmp://live.twitch.tv/app"

/// `stored`, or the encrypted address when it is the default an older version saved for Twitch.
func currentServerUrl(_ kind: DestinationKind, _ stored: String) -> String {
    kind == .twitch && sameServerUrl(stored, oldTwitchServerUrl) ? DestinationKind.twitch.defaultServerUrl ?? stored : stored
}

func sameServerUrl(_ first: String, _ second: String) -> Bool {
    func normalized(_ value: String) -> String {
        var trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        return trimmed
    }
    return normalized(first) == normalized(second)
}
