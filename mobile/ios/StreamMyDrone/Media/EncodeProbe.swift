#if DEBUG
import CoreMedia
import Darwin
import Foundation
import UIKit
import VideoToolbox

/**
 * DEBUG builds only, for one question: can the iPhone re-encode the drone's video while
 * Stream My Drone is in the background and DJI Fly is in front, as lowering the quality to
 * 30 fps on the phone would need? It feeds a 1080p picture at 30 fps to the hardware H.264
 * encoder (3 Mbit/s, a keyframe every second) and decodes the result again, as a transcode
 * would, and every 10 s appends a line to `encode-probe.txt` beside the black box, which the
 * report shares. Nothing is sent anywhere.
 *
 * On with the launch argument `-encodeProbe YES` (Xcode scheme or `devicectl … launch`).
 */
final class EncodeProbe: @unchecked Sendable {
    static func startIfAsked() {
        guard UserDefaults.standard.bool(forKey: "encodeProbe") else { return }
        shared.start()
    }

    /// The probe's log, beside the black box's files.
    static var file: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("black-box/encode-probe.txt")
    }

    private static let shared = EncodeProbe()
    private static let width: Int32 = 1920
    private static let height: Int32 = 1080
    private static let fps = 30
    private static let bitrate = 3_000_000
    /// What the encoder's buffer pool makes: the camera's (and the drone decoder's) format.
    private static let pictureAttributes = [
        kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
        kCVPixelBufferWidthKey: width,
        kCVPixelBufferHeightKey: height,
        kCVPixelBufferIOSurfacePropertiesKey: [:] as [CFString: Any],
    ] as [CFString: Any] as CFDictionary

    private let lock = NSLock()
    private var started = false
    /// UIApplication's state, kept current from its notifications (read off the main thread).
    private var appState = "active"
    private var batteryPercent = -1
    // Counters since the last line.
    private var framesIn = 0
    private var framesEncoded = 0
    private var bytesEncoded = 0
    private var framesDecoded = 0
    private var sessionsMade = 0
    // The newest failures, as OSStatus codes; 0 for none.
    private var lastEncodeError: OSStatus = 0
    private var lastDecodeError: OSStatus = 0
    private var lastCreateError: OSStatus = 0
    /// Used on the probe's thread only.
    private var encoder: VTCompressionSession?
    /// Encoded frames can come back on several threads: one decode at a time, under this.
    private let decodeLock = NSLock()
    private var decoder: VTDecompressionSession?
    private var decoderFormat: CMFormatDescription?

    private func start() {
        let first = lock.withLock {
            defer { started = true }
            return !started
        }
        guard first else { return }
        Task { @MainActor in self.watchApp() }
        let thread = Thread { [self] in run() }
        thread.name = "encode-probe"
        thread.qualityOfService = .userInitiated
        thread.start()
    }

    @MainActor private func watchApp() {
        UIDevice.current.isBatteryMonitoringEnabled = true
        let update = { [self] in
            let state = switch UIApplication.shared.applicationState {
            case .active: "active"
            case .inactive: "inactive"
            case .background: "background"
            @unknown default: "unknown"
            }
            let battery = UIDevice.current.batteryLevel
            lock.withLock {
                appState = state
                batteryPercent = battery < 0 ? -1 : Int(battery * 100)
            }
        }
        update()
        let names: [Notification.Name] = [
            UIApplication.didBecomeActiveNotification, UIApplication.willResignActiveNotification,
            UIApplication.didEnterBackgroundNotification, UIApplication.willEnterForegroundNotification,
            UIDevice.batteryLevelDidChangeNotification,
        ]
        for name in names {
            NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { _ in
                MainActor.assumeIsolated { update() }
            }
        }
        // The background notifications come before the state changes; look again shortly after.
        Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { _ in
            MainActor.assumeIsolated { update() }
        }
    }

    private func run() {
        write("started: \(Self.width)x\(Self.height) \(Self.fps) fps, \(Self.bitrate / 1000) kbit/s, hardware encoder required")
        let interval = 1.0 / Double(Self.fps)
        var next = Date()
        var frame: Int64 = 0
        var lastLine = Date()
        var lastCpu = cpuSeconds()
        while true {
            encodeOne(frame)
            frame += 1
            next = next.addingTimeInterval(interval)
            let wait = next.timeIntervalSinceNow
            if wait > 0 {
                Thread.sleep(forTimeInterval: wait)
            } else if wait < -1 {
                // Suspended or far behind: start the timeline again.
                next = Date()
            }
            let now = Date()
            let elapsed = now.timeIntervalSince(lastLine)
            if elapsed >= 10 {
                let cpu = cpuSeconds()
                line(seconds: elapsed, cpuPercent: (cpu - lastCpu) / elapsed * 100)
                lastLine = now
                lastCpu = cpu
            }
        }
    }

    private func encodeOne(_ frame: Int64) {
        if encoder == nil { makeEncoder() }
        guard let encoder else { return }
        guard let pool = VTCompressionSessionGetPixelBufferPool(encoder) else {
            drop(encoder)
            return
        }
        var buffer: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer) == kCVReturnSuccess, let buffer else { return }
        paint(buffer, frame: frame)
        lock.withLock { framesIn += 1 }
        let time = CMTime(value: frame, timescale: CMTimeScale(Self.fps))
        let status = VTCompressionSessionEncodeFrame(
            encoder, imageBuffer: buffer, presentationTimeStamp: time,
            duration: CMTime(value: 1, timescale: CMTimeScale(Self.fps)),
            frameProperties: nil, infoFlagsOut: nil
        ) { [self] status, _, sample in
            encoded(status: status, sample: sample)
        }
        if status != noErr {
            lock.withLock { lastEncodeError = status }
            // A session the system invalidated (as for the preview after the background) is
            // made again; whether the new one works is the answer.
            drop(encoder)
        }
    }

    private func makeEncoder() {
        // Older systems cannot ask for it, but an iPhone's H.264 encoder is the hardware one anyway.
        let specification: CFDictionary? = if #available(iOS 17.4, *) {
            [kVTVideoEncoderSpecification_RequireHardwareAcceleratedVideoEncoder: true] as CFDictionary
        } else {
            nil
        }
        var session: VTCompressionSession?
        let status = VTCompressionSessionCreate(
            allocator: nil, width: Self.width, height: Self.height, codecType: kCMVideoCodecType_H264,
            encoderSpecification: specification, imageBufferAttributes: Self.pictureAttributes, compressedDataAllocator: nil,
            outputCallback: nil, refcon: nil, compressionSessionOut: &session
        )
        guard status == noErr, let session else {
            lock.withLock { lastCreateError = status }
            Thread.sleep(forTimeInterval: 1)
            return
        }
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate, value: Self.bitrate as CFNumber)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: Self.fps as CFNumber)
        VTSessionSetProperty(session, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 1 as CFNumber)
        VTCompressionSessionPrepareToEncodeFrames(session)
        encoder = session
        lock.withLock { sessionsMade += 1 }
    }

    private func drop(_ session: VTCompressionSession) {
        VTCompressionSessionInvalidate(session)
        encoder = nil
    }

    /// Called on VideoToolbox's thread.
    private func encoded(status: OSStatus, sample: CMSampleBuffer?) {
        guard status == noErr, let sample, CMSampleBufferDataIsReady(sample) else {
            if status != noErr { lock.withLock { lastEncodeError = status } }
            return
        }
        lock.withLock {
            framesEncoded += 1
            bytesEncoded += CMSampleBufferGetTotalSampleSize(sample)
        }
        decode(sample)
    }

    private func decode(_ sample: CMSampleBuffer) {
        guard let format = CMSampleBufferGetFormatDescription(sample) else { return }
        decodeLock.withLock {
            if let current = decoder, let decoderFormat, !CMFormatDescriptionEqual(decoderFormat, otherFormatDescription: format) {
                VTDecompressionSessionInvalidate(current)
                decoder = nil
            }
            if decoder == nil {
                var made: VTDecompressionSession?
                let status = VTDecompressionSessionCreate(
                    allocator: nil, formatDescription: format, decoderSpecification: nil,
                    imageBufferAttributes: nil, outputCallback: nil, decompressionSessionOut: &made
                )
                guard status == noErr, let made else {
                    lock.withLock { lastDecodeError = status }
                    return
                }
                decoder = made
                decoderFormat = format
            }
            guard let session = decoder else { return }
            let status = VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) {
                [self] status, _, image, _, _ in
                lock.withLock {
                    if status != noErr {
                        lastDecodeError = status
                    } else if image != nil {
                        framesDecoded += 1
                    }
                }
            }
            if status != noErr {
                lock.withLock { lastDecodeError = status }
                // Made again for the next frame, as for the encoder.
                VTDecompressionSessionInvalidate(session)
                decoder = nil
                decoderFormat = nil
            }
        }
    }

    /// A moving grey picture: enough change from frame to frame for the encoder to work at it.
    private func paint(_ buffer: CVPixelBuffer, frame: Int64) {
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        for plane in 0..<CVPixelBufferGetPlaneCount(buffer) {
            guard let base = CVPixelBufferGetBaseAddressOfPlane(buffer, plane) else { continue }
            let rowBytes = CVPixelBufferGetBytesPerRowOfPlane(buffer, plane)
            let rows = CVPixelBufferGetHeightOfPlane(buffer, plane)
            if plane == 0 {
                for row in 0..<rows {
                    memset(base + row * rowBytes, Int32((Int64(row) + frame * 4) & 0xFF), rowBytes)
                }
            } else {
                memset(base, 128, rowBytes * rows)
            }
        }
    }

    private func line(seconds: Double, cpuPercent: Double) {
        let (state, battery, inFrames, encoded, bytes, decoded, sessions, encodeError, decodeError, createError) = lock.withLock {
            defer {
                framesIn = 0
                framesEncoded = 0
                bytesEncoded = 0
                framesDecoded = 0
                sessionsMade = 0
                lastEncodeError = 0
                lastDecodeError = 0
                lastCreateError = 0
            }
            return (appState, batteryPercent, framesIn, framesEncoded, bytesEncoded, framesDecoded, sessionsMade,
                    lastEncodeError, lastDecodeError, lastCreateError)
        }
        let thermal = switch ProcessInfo.processInfo.thermalState {
        case .nominal: "nominal"
        case .fair: "fair"
        case .serious: "serious"
        case .critical: "critical"
        @unknown default: "unknown"
        }
        let rate = { (count: Int) in String(format: "%.1f", Double(count) / seconds) }
        write("app=\(state) in=\(rate(inFrames))fps enc=\(rate(encoded))fps \(Int(Double(bytes) * 8 / seconds / 1000))kbps "
            + "dec=\(rate(decoded))fps newSessions=\(sessions) encErr=\(encodeError) decErr=\(decodeError) "
            + "createErr=\(createError) cpu=\(Int(cpuPercent))% thermal=\(thermal) battery=\(battery)%")
    }

    private func write(_ text: String) {
        let stamp = ISO8601DateFormatter().string(from: Date())
        let data = Data("\(stamp) \(text)\n".utf8)
        let url = Self.file
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        if let handle = try? FileHandle(forWritingTo: url) {
            defer { try? handle.close() }
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: data)
        } else {
            try? data.write(to: url)
        }
        print("EncodeProbe \(text)")
    }

    /// The process's CPU time so far, user and system.
    private func cpuSeconds() -> Double {
        var usage = rusage()
        getrusage(RUSAGE_SELF, &usage)
        let seconds = { (time: timeval) in Double(time.tv_sec) + Double(time.tv_usec) / 1_000_000 }
        return seconds(usage.ru_utime) + seconds(usage.ru_stime)
    }
}
#endif
