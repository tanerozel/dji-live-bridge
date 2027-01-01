import Foundation

/*
 * What a DJI Osmo camera is told over Bluetooth to join a Wi-Fi network and send its picture to an
 * RTMP address, as DJI Mimo does. DJI does not publish this; the messages are based on Moblin
 * (https://github.com/eerimoq/moblin), Copyright (c) 2023 Erik Moqvist, MIT License (see
 * Resources/Licenses/Moblin-LICENSE.txt).
 */

enum OsmoModel: String, Codable, CaseIterable {
    case action2, action3, action4, action5Pro, action6, pocket3, pocket4, pocket4Pro, osmo360, unknown

    var displayName: String? {
        switch self {
        case .action2: "DJI Action 2"
        case .action3: "Osmo Action 3"
        case .action4: "Osmo Action 4"
        case .action5Pro: "Osmo Action 5 Pro"
        case .action6: "Osmo Action 6"
        case .pocket3: "Osmo Pocket 3"
        case .pocket4: "Osmo Pocket 4"
        case .pocket4Pro: "Osmo Pocket 4P"
        case .osmo360: "Osmo 360"
        case .unknown: nil
        }
    }

    /// These take the stabilization with the start; the others keep their own setting.
    var takesStabilization: Bool { [.action4, .action5Pro, .action6, .osmo360].contains(self) }

    /// These take the start as JSON, which also names the codec.
    var takesJsonStart: Bool { [.action6, .pocket4, .pocket4Pro].contains(self) }

    /// These start only after a second, confirming message.
    var needsStartConfirmation: Bool { [.action5Pro, .action6, .pocket4, .pocket4Pro, .osmo360].contains(self) }

    /// Reads the manufacturer data of a Bluetooth advertisement; nil when it is not DJI's.
    static func fromAdvertisement(_ data: Data) -> OsmoModel? {
        let bytes = [UInt8](data)
        // DJI, and Xtra, the name the same cameras are sold under in the US.
        guard bytes.count >= 4, bytes[0] == 0xAA, bytes[1] == 0x08 || bytes[1] == 0xF7 else { return nil }
        switch (bytes[2], bytes[3]) {
        case (0x10, 0x00): return .action2
        case (0x12, 0x00): return .action3
        case (0x14, 0x00): return .action4
        case (0x15, 0x00): return .action5Pro
        case (0x17, 0x00): return .osmo360
        case (0x18, 0x00), (0x18, 0x01): return .action6
        case (0x20, 0x00): return .pocket3
        case (0x21, 0x00): return .pocket4
        // Newer cameras leave the model empty and name the product further on.
        case (0x00, 0x00) where bytes.count >= 14 && bytes[12] == 0xDA && bytes[13] == 0x00: return .pocket4Pro
        default: return .unknown
        }
    }
}

enum OsmoQuality: String, Codable, CaseIterable, Identifiable {
    case fullHD, hd

    var id: String { rawValue }
    var label: String { self == .fullHD ? "1080p · 6 Mbps" : "720p · 4 Mbps" }
    var bitrateKbps: UInt16 { self == .fullHD ? 6_000 : 4_000 }
    fileprivate var code: UInt8 { self == .fullHD ? 0x0A : 0x04 }
}

enum OsmoStabilization: String, Codable, CaseIterable, Identifiable {
    case off, rockSteady, rockSteadyPlus, horizonBalancing, horizonSteady

    var id: String { rawValue }

    /// DJI's own names, the same in every language; nil for off.
    var displayName: String? {
        switch self {
        case .off: nil
        case .rockSteady: "RockSteady"
        case .rockSteadyPlus: "RockSteady+"
        case .horizonBalancing: "HorizonBalancing"
        case .horizonSteady: "HorizonSteady"
        }
    }

    fileprivate var code: UInt8 {
        switch self {
        case .off: 0
        case .rockSteady: 1
        case .horizonSteady: 2
        case .rockSteadyPlus: 3
        case .horizonBalancing: 4
        }
    }
}

// MARK: - Message

/// One message to or from the camera: a checked header, who it is for, its number and a body.
/// An answer carries the number of the message it answers.
struct OsmoMessage: Equatable {
    var target: UInt16
    var id: UInt16
    var type: UInt32
    var payload: Data

    private static let overhead = 13

    func encoded() -> Data {
        let length = Self.overhead + payload.count
        var bytes: [UInt8] = [0x55, UInt8(length & 0xFF), UInt8(0x04 | (length >> 8 & 0x03))]
        bytes.append(osmoCrc8(bytes))
        bytes += target.littleEndianBytes + id.littleEndianBytes
        bytes += [UInt8(type & 0xFF), UInt8(type >> 8 & 0xFF), UInt8(type >> 16 & 0xFF)]
        bytes += payload
        bytes += osmoCrc16(bytes).littleEndianBytes
        return Data(bytes)
    }

    init(target: UInt16, id: UInt16, type: UInt32, payload: Data) {
        self.target = target
        self.id = id
        self.type = type
        self.payload = payload
    }

    fileprivate init?(frame bytes: [UInt8]) {
        guard bytes.count >= Self.overhead, osmoCrc8(Array(bytes[0..<3])) == bytes[3] else { return nil }
        let end = bytes.count - 2
        guard osmoCrc16(Array(bytes[0..<end])).littleEndianBytes == Array(bytes[end...]) else { return nil }
        target = UInt16(bytes[4]) | UInt16(bytes[5]) << 8
        id = UInt16(bytes[6]) | UInt16(bytes[7]) << 8
        type = UInt32(bytes[8]) | UInt32(bytes[9]) << 8 | UInt32(bytes[10]) << 16
        payload = Data(bytes[11..<end])
    }
}

/// Puts messages together from what Bluetooth delivers, which may hold a part of one or several.
struct OsmoFrameReader {
    private var buffer: [UInt8] = []

    mutating func read(_ data: Data) -> [OsmoMessage] {
        buffer += data
        var messages: [OsmoMessage] = []
        while true {
            guard let start = buffer.firstIndex(of: 0x55) else { buffer.removeAll(); break }
            buffer.removeFirst(start)
            guard buffer.count >= 4 else { break }
            // Not a header after all: look for the next one.
            guard osmoCrc8(Array(buffer[0..<3])) == buffer[3] else { buffer.removeFirst(); continue }
            let length = Int(buffer[1]) | Int(buffer[2] & 0x03) << 8
            guard length >= 13 else { buffer.removeFirst(); continue }
            guard buffer.count >= length else { break }
            if let message = OsmoMessage(frame: Array(buffer[0..<length])) { messages.append(message) }
            buffer.removeFirst(length)
        }
        return messages
    }
}

func osmoCrc8(_ bytes: [UInt8]) -> UInt8 {
    bytes.reduce(UInt8(0x77)) { crc, byte in
        (0..<8).reduce(crc ^ byte) { value, _ in value & 1 == 1 ? value >> 1 ^ 0x8C : value >> 1 }
    }
}

func osmoCrc16(_ bytes: [UInt8]) -> UInt16 {
    bytes.reduce(UInt16(0x3692)) { crc, byte in
        (0..<8).reduce(crc ^ UInt16(byte)) { value, _ in value & 1 == 1 ? value >> 1 ^ 0x8408 : value >> 1 }
    }
}

private extension UInt16 {
    var littleEndianBytes: [UInt8] { [UInt8(self & 0xFF), UInt8(self >> 8)] }
}

// MARK: - Session

/// What the camera is asked to do.
struct OsmoRequest: Equatable {
    var model: OsmoModel
    var ssid: String
    var password: String
    var url: String
    var quality: OsmoQuality
    var stabilization: OsmoStabilization = .off
    /// The longest message Bluetooth takes at once.
    var maxMessage = 512
}

/**
 * The conversation that starts the camera's stream, without Bluetooth itself: each answer leads to
 * the next message. Pair (the camera may ask its user), end a stream left over, prepare, Wi-Fi,
 * stabilization where the model takes it, start.
 */
struct OsmoSession {
    enum Stage: String {
        case new, checkingPairing, waitingForApproval, endingOldStream, preparing, joiningWifi, wifiRejected,
             configuring, starting, started, stopping, stopped
    }

    private enum Number {
        static let pair: UInt16 = 0x8092, stop: UInt16 = 0xEAC8, prepare: UInt16 = 0x8C12
        static let wifi: UInt16 = 0x8C19, start: UInt16 = 0x8C2C, configure: UInt16 = 0x8C2D
    }

    let request: OsmoRequest
    private(set) var stage = Stage.new

    init(_ request: OsmoRequest) { self.request = request }

    /// The first message, once Bluetooth is ready for it.
    mutating func begin() -> [OsmoMessage] {
        stage = .checkingPairing
        // The identity Moblin introduces itself with, then the name the camera remembers the app by.
        let identity = packed("284ae5b8d76b3375a04a6417ad71bea3")
        return [OsmoMessage(target: 0x0702, id: Number.pair, type: 0x450740, payload: identity + packed("smd1"))]
    }

    /// The messages that follow from what the camera said; none when it only told its status.
    mutating func received(_ message: OsmoMessage) -> [OsmoMessage] {
        switch stage {
        case .checkingPairing where message.id == Number.pair:
            // Anything but "already paired" means the camera now asks its user.
            guard message.payload == Data([0x00, 0x01]) else { stage = .waitingForApproval; return [] }
            return endOldStream()
        case .waitingForApproval:
            // Which message reports the approval is not known; going on with the first is what
            // is known to work.
            return endOldStream()
        case .endingOldStream where message.id == Number.stop:
            stage = .preparing
            return [OsmoMessage(target: 0x0802, id: Number.prepare, type: 0xE10240, payload: Data([0x1A]))]
        case .preparing where message.id == Number.prepare:
            stage = .joiningWifi
            return [OsmoMessage(target: 0x0702, id: Number.wifi, type: 0x470740,
                                payload: packed(request.ssid) + packed(request.password))]
        case .joiningWifi where message.id == Number.wifi:
            guard message.payload == Data([0x00, 0x00]) else { stage = .wifiRejected; return [] }
            guard request.model.takesStabilization else { return start() }
            stage = .configuring
            // The Action 4 and 6 share one code here, the Action 5 Pro and Osmo 360 another.
            let family: UInt8 = [.action4, .action6].contains(request.model) ? 0x08 : 0x1A
            return [OsmoMessage(target: 0x0102, id: Number.configure, type: 0x8E0240,
                                payload: Data([0x01, 0x01, family, 0x00, 0x01, request.stabilization.code]))]
        case .configuring where message.id == Number.configure:
            return start()
        case .starting where message.id == Number.start:
            stage = .started
            return []
        case .stopping where message.id == Number.stop:
            stage = .stopped
            return []
        default:
            return []
        }
    }

    mutating func stop() -> [OsmoMessage] {
        stage = .stopping
        return [streamSwitch(on: false)]
    }

    private mutating func endOldStream() -> [OsmoMessage] {
        stage = .endingOldStream
        return [streamSwitch(on: false)]
    }

    private mutating func start() -> [OsmoMessage] {
        stage = .starting
        var message = OsmoMessage(target: 0x0802, id: Number.start, type: 0x780840, payload: osmoStartPayload(request))
        if message.encoded().count > request.maxMessage {
            message.payload = osmoStartPayload(request, plainSlashes: true)
        }
        return request.model.needsStartConfirmation ? [message, streamSwitch(on: true)] : [message]
    }

    private func streamSwitch(on: Bool) -> OsmoMessage {
        OsmoMessage(target: 0x0802, id: Number.stop, type: 0x8E0240, payload: Data([0x01, 0x01, 0x1A, 0x00, 0x01, on ? 0x01 : 0x02]))
    }

    private func packed(_ text: String) -> Data {
        Data([UInt8(truncatingIfNeeded: text.utf8.count)]) + Data(text.utf8)
    }
}

/// The JSON some models take. H.264 always: the preview and Facebook take nothing else.
private struct OsmoJsonStart: Encodable {
    var codec = "AVC"
    var EnhancedRTMP = false
    var supportStopLive = false
    var watermark = 0
    let rtmpAddress: String
    var orientation = "landscape"
}

func osmoStartPayload(_ request: OsmoRequest, plainSlashes: Bool = false) -> Data {
    let json = request.model.takesJsonStart
    let address: Data
    if json {
        let encoder = JSONEncoder()
        // Moblin's cameras are known to take escaped slashes; plain ones only save room.
        encoder.outputFormatting = plainSlashes ? [.sortedKeys, .withoutEscapingSlashes] : .sortedKeys
        address = (try? encoder.encode(OsmoJsonStart(rtmpAddress: request.url))) ?? Data()
    } else {
        address = Data(request.url.utf8)
    }
    let thirtyFps: UInt8 = 3
    let middle: [UInt8] = switch request.model {
    case .action6: [0xFE, 0x00]
    case .pocket4, .pocket4Pro: [0x02, 0x01]
    default: [0x02, 0x00]
    }
    let body = Data([request.quality.code] + request.quality.bitrateKbps.littleEndianBytes + middle + [thirtyFps, 0, 0, 0]
        + UInt16(address.count).littleEndianBytes) + address
    return Data([json ? 0x01 : 0x00] + UInt16(body.count).littleEndianBytes) + body
}
