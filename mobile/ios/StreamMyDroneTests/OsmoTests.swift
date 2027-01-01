import XCTest
@testable import StreamMyDrone

private final class MemoryPasswords: StreamKeyStore {
    var saved: [String: String] = [:]
    func save(_ key: String, for profileId: String) throws { saved[profileId] = key }
    func load(for profileId: String) throws -> String {
        guard let value = saved[profileId] else { throw KeychainError(status: errSecItemNotFound) }
        return value
    }
    func delete(for profileId: String) { saved[profileId] = nil }
}

private func hex(_ data: Data) -> String { data.map { String(format: "%02x", $0) }.joined() }

private func request(_ model: OsmoModel, url: String = "rtmp://192.168.1.59/live/1", quality: OsmoQuality = .fullHD) -> OsmoRequest {
    OsmoRequest(model: model, ssid: "Home", password: "secret123", url: url, quality: quality)
}

/// The expected bytes of the start and the advertisements come from Moblin's own tests, which hold
/// what real cameras took and sent.
final class OsmoProtocolTests: XCTestCase {
    func testTheHeaderChecksumIsDjis() {
        // The start of DJI's well-known 13-byte messages.
        XCTAssertEqual(osmoCrc8([0x55, 0x0D, 0x04]), 0x33)
    }

    func testMessagesSurviveSplittingJoiningAndNoise() {
        let first = OsmoMessage(target: 0x0702, id: 0x8092, type: 0x450740, payload: Data([0, 1]))
        let second = OsmoMessage(target: 0x0802, id: 0xEAC8, type: 0x8E0240, payload: Data(repeating: 0x55, count: 40))
        var broken = first.encoded()
        broken[11] ^= 0xFF
        let bytes = Data([0x01, 0x55, 0x00]) + first.encoded() + broken + second.encoded()
        var whole = OsmoFrameReader()
        XCTAssertEqual(whole.read(bytes), [first, second])
        var split = OsmoFrameReader()
        XCTAssertEqual(bytes.flatMap { split.read(Data([$0])) }, [first, second])
    }

    func testAnActionFourStartsWithTheKnownBytes() {
        let payload = osmoStartPayload(request(.action4, url: "rtmp://110.144.9.240:1935/publish/live"))
        XCTAssertEqual(hex(payload), "0031000a7017020003000000260072746d703a2f2f3131302e3134342e392e3234303a313933352f7075626c6973682f6c697665")
    }

    func testAPocketFourGetsH264AsJson() throws {
        let payload = osmoStartPayload(request(.pocket4Pro))
        XCTAssertEqual(hex(payload.prefix(1)), "01")
        XCTAssertEqual(Int(payload[1]) | Int(payload[2]) << 8, payload.count - 3)
        XCTAssertEqual(hex(payload[3..<12]), "0a7017020103000000")
        XCTAssertEqual(Int(payload[12]) | Int(payload[13]) << 8, payload.count - 14)
        // Moblin's start with "HEVC" and true is 161 bytes: "AVC" is one shorter, false one longer.
        XCTAssertEqual(payload.count, 161)
        let json = try JSONSerialization.jsonObject(with: payload[14...]) as? NSDictionary
        XCTAssertEqual(json, ["EnhancedRTMP": false, "codec": "AVC", "orientation": "landscape",
                              "rtmpAddress": "rtmp://192.168.1.59/live/1", "supportStopLive": false, "watermark": 0])
    }

    func testModelsAreKnownByTheirAdvertisement() {
        XCTAssertEqual(OsmoModel.fromAdvertisement(Data([0xAA, 0x08, 0x18, 0x00, 0xFA, 0x0C, 0x9A, 0xE6, 0xA0, 0x97, 0x56, 0x00])), .action6)
        XCTAssertEqual(OsmoModel.fromAdvertisement(Data([0xAA, 0x08, 0x00, 0x00, 0x00, 0xCF, 0x00, 0x04, 0x76, 0xEA, 0x8B, 0x20, 0xDA, 0x00, 0x00, 0x10])), .pocket4Pro)
        XCTAssertEqual(OsmoModel.fromAdvertisement(Data([0xAA, 0x08, 0x00, 0x00])), .unknown)
        XCTAssertNil(OsmoModel.fromAdvertisement(Data([0x4C, 0x00, 0x10, 0x05])))
    }

    func testTheLongestAddressStillFitsOneBluetoothWrite() {
        var request = request(.pocket4Pro, url: "rtmp://192.168.100.100:1935/drone/1")
        request.maxMessage = 182
        var session = OsmoSession(request)
        _ = session.begin()
        var last: [OsmoMessage] = []
        for (id, payload) in [(0x8092, [0, 1]), (0xEAC8, [0]), (0x8C12, [0]), (0x8C19, [0, 0])] as [(UInt16, [UInt8])] {
            last = session.received(OsmoMessage(target: 0, id: id, type: 0, payload: Data(payload)))
        }
        XCTAssertEqual(session.stage, .starting)
        XCTAssertEqual(last.count, 2, "the start and its confirmation")
        XCTAssertLessThanOrEqual(last[0].encoded().count, 182)
    }

    func testARefusedNetworkEndsTheConversation() {
        var session = OsmoSession(request(.pocket3))
        _ = session.begin()
        for id in [0x8092, 0xEAC8, 0x8C12] as [UInt16] {
            _ = session.received(OsmoMessage(target: 0, id: id, type: 0, payload: Data([0, 1])))
        }
        XCTAssertEqual(session.stage, .joiningWifi)
        XCTAssertTrue(session.received(OsmoMessage(target: 0, id: 0x8C19, type: 0, payload: Data([0, 1]))).isEmpty)
        XCTAssertEqual(session.stage, .wifiRejected)
    }
}

final class OsmoSettingsTests: XCTestCase {
    func testTheAddressFollowsTheChosenNetwork() {
        let wifi = LanAddress(address: "192.168.1.20", kind: .wifi)
        XCTAssertEqual(osmoPublishUrl(network: .wifi, lan: wifi), "rtmp://192.168.1.20:1935/drone/1")
        // Nobody has joined the hotspot yet, so the phone has no address there, or only a Wi-Fi one.
        XCTAssertEqual(osmoPublishUrl(network: .hotspot, lan: nil), "rtmp://172.20.10.1:1935/drone/1")
        XCTAssertEqual(osmoPublishUrl(network: .hotspot, lan: wifi), "rtmp://172.20.10.1:1935/drone/1")
        XCTAssertNil(osmoPublishUrl(network: .wifi, lan: nil))
        XCTAssertNil(osmoPublishUrl(network: .wifi, lan: LanAddress(address: "172.20.10.1", kind: .hotspot)))
    }

    func testNetworksFollowWifisOwnLimits() {
        XCTAssertTrue(osmoNetworkValid(ssid: "Home", password: ""))
        XCTAssertTrue(osmoNetworkValid(ssid: "Ev", password: "12345678"))
        XCTAssertFalse(osmoNetworkValid(ssid: "Ev", password: "1234567"))
        XCTAssertFalse(osmoNetworkValid(ssid: "", password: "12345678"))
        XCTAssertFalse(osmoNetworkValid(ssid: String(repeating: "ş", count: 17), password: ""))
    }
}

@MainActor
final class OsmoCameraTests: XCTestCase {
    private var defaults: UserDefaults!
    private var passwords: MemoryPasswords!
    private var bluetooth: OsmoDemoBluetooth!
    private var log: [String] = []
    private let suite = "osmo-tests"

    override func setUp() async throws {
        defaults = UserDefaults(suiteName: suite)
        defaults.removePersistentDomain(forName: suite)
        passwords = MemoryPasswords()
        bluetooth = OsmoDemoBluetooth()
        bluetooth.delay = .milliseconds(1)
        log = []
    }

    private func camera(network: OsmoNetwork = .hotspot, times: OsmoTimes = OsmoTimes(), lan: LanAddress? = nil) throws -> OsmoCamera {
        let camera = OsmoCamera(bluetooth: bluetooth, store: OsmoStore(defaults: defaults, passwords: passwords), times: times,
                                findLan: { lan }, log: { [weak self] in self?.log.append($0) })
        var settings = OsmoSettings(cameraId: OsmoDemoBluetooth.id, name: "Pocket", model: .pocket4Pro, network: network)
        settings.ssid = "Taner's iPhone"
        try camera.save(settings, password: "secret123")
        return camera
    }

    private func wait(_ what: String, _ condition: () -> Bool) async {
        for _ in 0..<400 where !condition() { try? await Task.sleep(for: .milliseconds(5)) }
        XCTAssertTrue(condition(), what)
    }

    func testThePasswordStaysInTheKeychainAndOutOfTheReport() async throws {
        let camera = try camera()
        camera.start()
        await wait("started") { camera.state == .starting(.picture) }
        XCTAssertEqual(passwords.saved, ["hotspot": "secret123"])
        XCTAssertFalse("\(defaults.dictionaryRepresentation())".contains("secret123"))
        let stored = String(decoding: try XCTUnwrap(defaults.data(forKey: "osmo_camera")), as: UTF8.self)
        XCTAssertFalse(stored.contains("secret123"))
        XCTAssertFalse(log.isEmpty)
        for secret in ["secret123", "Taner", "172.20"] { XCTAssertFalse(log.joined().contains(secret), secret) }
    }

    func testItStartsStreamsAndStops() async throws {
        let camera = try camera()
        camera.start()
        await wait("waits for the picture") { camera.state == .starting(.picture) }
        XCTAssertTrue(bluetooth.sent.contains { String(decoding: $0.payload, as: UTF8.self).contains("172.20.10.1:1935") })
        camera.pictureChanged(true)
        XCTAssertEqual(camera.state, .streaming)
        camera.stop()
        XCTAssertEqual(camera.state, .stopping)
        await wait("stopped") { camera.state == .off }
        camera.pictureChanged(false)
        XCTAssertEqual(camera.state, .off, "a stopped camera is not started again")
    }

    func testARefusedNetworkSaysSo() async throws {
        bluetooth.refusesWifi = true
        let camera = try camera()
        camera.start()
        await wait("failed") { camera.state == .failed(.wifi) }
        XCTAssertFalse(camera.isRunning)
    }

    func testItAsksForTheApprovalOnTheCamera() async throws {
        bluetooth.asksForApproval = true
        bluetooth.delay = .milliseconds(20)
        let camera = try camera()
        camera.start()
        await wait("asks") { camera.needsApproval }
        await wait("goes on") { camera.state == .starting(.picture) }
        XCTAssertFalse(camera.needsApproval)
    }

    func testWifiNeedsThePhoneOnWifi() throws {
        let camera = try camera(network: .wifi)
        camera.start()
        XCTAssertEqual(camera.state, .failed(.phoneNetwork))
    }

    func testAPictureThatNeverComesFails() async throws {
        let camera = try camera(times: OsmoTimes(picture: .milliseconds(30)))
        camera.start()
        await wait("failed") { camera.state == .failed(.noPicture) }
    }

    func testALostPictureStartsTheCameraAgainButNotInTheBackground() async throws {
        let camera = try camera(times: OsmoTimes(restartAfter: .milliseconds(20)))
        camera.start()
        await wait("waits for the picture") { camera.state == .starting(.picture) }
        camera.pictureChanged(true)
        let before = bluetooth.sent.count
        camera.pause()
        camera.pictureChanged(false)
        try await Task.sleep(for: .milliseconds(80))
        XCTAssertEqual(bluetooth.sent.count, before)
        camera.resume()
        await wait("started again") { camera.state == .starting(.picture) && bluetooth.sent.count > before }
        camera.pictureChanged(true)
        XCTAssertEqual(camera.state, .streaming)
    }
}
