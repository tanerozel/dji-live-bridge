import Foundation

/// The network the camera joins to reach this phone.
enum OsmoNetwork: String, Codable, CaseIterable, Identifiable {
    /// A Wi-Fi network both are on.
    case wifi
    /// This phone's own hotspot, for places without Wi-Fi.
    case hotspot

    var id: String { rawValue }
}

/// The saved camera and how it streams. Passwords are not here; they stay in the Keychain.
struct OsmoSettings: Codable, Equatable {
    var cameraId: UUID
    var name: String
    var model: OsmoModel
    var network: OsmoNetwork
    /// The name of each network, so switching between home and the field asks for nothing again.
    var networkNames: [String: String] = [:]
    var quality = OsmoQuality.fullHD
    var stabilization = OsmoStabilization.off

    var ssid: String {
        get { networkNames[network.rawValue] ?? "" }
        set { networkNames[network.rawValue] = newValue }
    }

    var camera: OsmoFound { OsmoFound(id: cameraId, name: name, model: model) }
    var displayName: String { osmoDisplayName(name: name, model: model) }
}

func osmoDisplayName(name: String, model: OsmoModel) -> String {
    model.displayName ?? (name.isEmpty ? "DJI" : name)
}

/// What Wi-Fi itself allows: a name of up to 32 bytes, and no password or one of 8 to 63 characters.
func osmoNetworkValid(ssid: String, password: String) -> Bool {
    (1...32).contains(ssid.utf8.count) && osmoPasswordValid(password)
}

func osmoPasswordValid(_ password: String) -> Bool { password.isEmpty || (8...63).contains(password.utf8.count) }

/// An iPhone's hotspot always has this address. It only shows among the phone's own addresses once
/// a device has joined, which the camera does after it was told where to stream.
let iPhoneHotspotAddress = "172.20.10.1"

/// Where the camera streams to, or nil when the phone is not on the Wi-Fi the camera would join.
/// Two parts after the port, `drone/1`: the relay takes both this and DJI Fly's `drone`.
func osmoPublishUrl(network: OsmoNetwork, lan: LanAddress?) -> String? {
    let host: String? = switch network {
    case .hotspot: lan?.kind == .hotspot ? lan?.address : iPhoneHotspotAddress
    case .wifi: lan?.kind == .wifi ? lan?.address : nil
    }
    return host.map { "rtmp://\($0):1935/drone/1" }
}

struct OsmoStore {
    private static let settingsKey = "osmo_camera"
    private static let selectedKey = "osmo_selected"

    var defaults = UserDefaults.standard
    var passwords: StreamKeyStore = KeychainStreamKeyStore(service: "com.streammydrone.app.osmo-wifi")

    var settings: OsmoSettings? {
        defaults.data(forKey: Self.settingsKey).flatMap { try? JSONDecoder().decode(OsmoSettings.self, from: $0) }
    }

    /// Whether the main screen offers the camera rather than a drone.
    var selected: Bool {
        get { defaults.bool(forKey: Self.selectedKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.selectedKey) }
    }

    func save(_ settings: OsmoSettings, password: String) throws {
        try passwords.save(password, for: settings.network.rawValue)
        defaults.set(try JSONEncoder().encode(settings), forKey: Self.settingsKey)
    }

    /// Nil when it cannot be read, which is not the same as a network without a password.
    func password(_ network: OsmoNetwork) -> String? { try? passwords.load(for: network.rawValue) }

    func forget() {
        OsmoNetwork.allCases.forEach { passwords.delete(for: $0.rawValue) }
        defaults.removeObject(forKey: Self.settingsKey)
        selected = false
    }
}
