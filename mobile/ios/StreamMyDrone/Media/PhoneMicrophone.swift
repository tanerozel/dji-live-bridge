import AVFoundation
import Observation
import os

/**
 * Records the phone's microphone and hands it to the relay as AAC, which sends it in place of
 * DJI Fly's audio (silence on an RC 2): the pilot talks over the broadcast. 48 kHz mono AAC-LC,
 * as DJI Fly sends, so a platform sees the same audio format whichever of the two plays.
 *
 * The relay puts the frames on the drone's timeline; frames only go out while the drone's
 * picture comes in. The Android app's `PhoneMicrophone` does the same with MediaCodec.
 */
@MainActor
final class PhoneMicrophone {
    /// Without a packet for this long while recording, the recording is set up again.
    private static let stallSeconds: TimeInterval = 3
    /// More set-ups than this within `restartWindow` and the microphone gives up.
    private static let maxRestarts = 3
    private static let restartWindow: TimeInterval = 10
    /// Set up again this often without a single packet coming out, the microphone gives up.
    private static let maxSilentRestarts = 2

    private let engine = AVAudioEngine()
    private let onFailed: (UiText) -> Void
    private var observers: [NSObjectProtocol] = []
    private var running = false
    private var encoder: AacEncoder?
    /// A call or Siri has the microphone: no packets are expected until it is over.
    private var interrupted = false
    private var restarts: [TimeInterval] = []
    /// Set-ups in a row after which no packet came out.
    private var silentRestarts = 0
    private var watchdog: Task<Void, Never>?

    init(onFailed: @escaping (UiText) -> Void) {
        self.onFailed = onFailed
    }

    func start() throws {
        PlaybackSession.recording = true
        try PlaybackSession.configure()
        if let error = NativeRelay.phoneAudioStart(config: AacEncoder.audioSpecificConfig) {
            throw PhoneMicrophoneError(error)
        }
        do {
            try record(packets: 0)
        } catch {
            NativeRelay.phoneAudioStop()
            throw error
        }
        running = true
        let center = NotificationCenter.default
        // A call or Siri stops the engine; it records again once the interruption is over.
        observers.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            MainActor.assumeIsolated {
                guard let self else { return }
                if type == .began {
                    self.interrupted = true
                } else if type == .ended {
                    self.interrupted = false
                    self.resume()
                }
            }
        })
        // Another input or output (a headset, a Bluetooth microphone) stops the engine and may
        // change the input's format: recording is set up again for it.
        observers.append(center.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { [weak self] _ in
            // After the notification returns: taking the engine down inside it can deadlock.
            Task { @MainActor [weak self] in self?.restart(because: "the audio route changed") }
        })
        observers.append(center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.fail(PhoneMicrophoneError("media services were reset")) }
        })
        // The relay sends the microphone in place of DJI Fly's audio, so a microphone that
        // stopped delivering would leave the broadcast silent while it still shows as on.
        watchdog = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                self?.checkFlowing()
            }
        }
    }

    /// Stops recording and gives the broadcast DJI Fly's audio back.
    func stop() {
        watchdog?.cancel()
        watchdog = nil
        observers.forEach(NotificationCenter.default.removeObserver)
        observers.removeAll()
        if running {
            engine.inputNode.removeTap(onBus: 0)
            engine.stop()
            running = false
        }
        encoder = nil
        NativeRelay.phoneAudioStop()
        PhoneMicrophoneLevel.shared.value = 0
        PlaybackSession.recording = false
        // Back to playback only, so the app no longer holds the microphone.
        try? PlaybackSession.configure()
    }

    /// Taps the current input with a new encoder whose timestamps carry on from `packets`.
    private func record(packets: Int64) throws {
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0 else { throw PhoneMicrophoneError("no input") }
        let encoder = try AacEncoder(input: format, packets: packets)
        input.installTap(onBus: 0, bufferSize: 2048, format: format) { buffer, _ in
            encoder.encode(buffer)
        }
        engine.prepare()
        do {
            try engine.start()
        } catch {
            input.removeTap(onBus: 0)
            throw error
        }
        self.encoder = encoder
    }

    private func resume() {
        guard running, !engine.isRunning else { return }
        encoder?.restartClock()
        do {
            try PlaybackSession.configure()
            try engine.start()
        } catch {
            fail(error)
        }
    }

    private func checkFlowing() {
        guard running, !interrupted, let encoder else { return }
        if encoder.hasOutput { silentRestarts = 0 }
        guard encoder.secondsSinceOutput > Self.stallSeconds else { return }
        // Each set-up waits for packets afresh, so the window alone would never be reached.
        guard silentRestarts < Self.maxSilentRestarts else {
            fail(PhoneMicrophoneError("no audio"))
            return
        }
        silentRestarts += 1
        restart(because: "no audio for \(Int(Self.stallSeconds)) s")
    }

    /// Sets recording up again on whatever input is current; gives up if it keeps happening.
    private func restart(because reason: String) {
        // During a call the engine cannot record; the end of the call starts it again, and a
        // silence after that comes back here.
        guard running, !interrupted else { return }
        let now = ProcessInfo.processInfo.systemUptime
        restarts = restarts.filter { now - $0 < Self.restartWindow } + [now]
        guard restarts.count <= Self.maxRestarts else {
            fail(PhoneMicrophoneError(reason))
            return
        }
        Logger.bridge.notice("The phone's microphone starts again: \(reason, privacy: .public)")
        let packets = encoder?.packetCount ?? 0
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        encoder = nil
        do {
            try PlaybackSession.configure()
            try record(packets: packets)
        } catch {
            fail(error)
        }
    }

    private func fail(_ error: Error) {
        guard running else { return }
        Logger.bridge.error("The phone's microphone stopped: \(error.localizedDescription, privacy: .public)")
        stop()
        onFailed(.tr("phone_mic_failed", .string(error.localizedDescription)))
    }
}

struct PhoneMicrophoneError: LocalizedError {
    let detail: String
    init(_ detail: String) { self.detail = detail }
    var errorDescription: String? { detail }
}

/// How loud the phone's microphone is, from 0 to 1, for the meter on screen.
@MainActor
@Observable
final class PhoneMicrophoneLevel {
    static let shared = PhoneMicrophoneLevel()
    var value: Float = 0
}

/**
 * Turns the microphone's PCM into AAC frames for the relay. Encodes on the audio tap's thread
 * only; the microphone reads how many packets went out, and when, under `lock`.
 * Timestamps count the encoded samples, so encoder bursts cannot move them; the relay realigns
 * them with the drone when the count and the clock drift apart.
 */
final class AacEncoder: @unchecked Sendable {
    static let sampleRate = 48_000.0
    /// AAC-LC (2), 48 kHz (sampling index 3), mono (1): the AudioSpecificConfig of `output`.
    static let audioSpecificConfig = Data([0x11, 0x88])
    private static let framesPerPacket: Int64 = 1024
    private static let levelInterval = 0.1

    private let converter: AVAudioConverter
    private let output: AVAudioFormat
    private let lock = NSLock()
    private let firstPacket: Int64
    private var packets: Int64
    private var outputAt = ProcessInfo.processInfo.systemUptime
    private var failing = false
    private var peak: Float = 0
    private var levelAt = ProcessInfo.processInfo.systemUptime

    /// `packets` carries the timestamps on from an encoder this one replaces.
    init(input: AVAudioFormat, packets: Int64 = 0) throws {
        self.packets = packets
        firstPacket = packets
        guard let output = AVAudioFormat(settings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC,
            AVSampleRateKey: Self.sampleRate,
            AVNumberOfChannelsKey: 1,
        ]), let converter = AVAudioConverter(from: input, to: output) else {
            throw PhoneMicrophoneError("no AAC encoder for \(input)")
        }
        converter.bitRate = 96_000
        self.output = output
        self.converter = converter
    }

    func encode(_ buffer: AVAudioPCMBuffer) {
        measure(buffer)
        var supplied = false
        while true {
            let packet = AVAudioCompressedBuffer(format: output, packetCapacity: 8, maximumPacketSize: max(converter.maximumOutputPacketSize, 1536))
            var error: NSError?
            let status = converter.convert(to: packet, error: &error) { _, inputStatus in
                if supplied {
                    inputStatus.pointee = .noDataNow
                    return nil
                }
                supplied = true
                inputStatus.pointee = .haveData
                return buffer
            }
            if status == .error {
                // Logged once per run of failures; the microphone notices that nothing goes out.
                if !failing {
                    failing = true
                    Logger.bridge.error("AAC encoding failed: \(error?.localizedDescription ?? "", privacy: .public)")
                }
                return
            }
            failing = false
            send(packet)
            if status != .haveData { return }
        }
    }

    private func send(_ buffer: AVAudioCompressedBuffer) {
        guard let descriptions = buffer.packetDescriptions else { return }
        for index in 0..<Int(buffer.packetCount) {
            let description = descriptions[index]
            let bytes = buffer.data.advanced(by: Int(description.mStartOffset)).assumingMemoryBound(to: UInt8.self)
            let ptsUs = packets * Self.framesPerPacket * 1_000_000 / Int64(Self.sampleRate)
            NativeRelay.phoneAudioFrame(ptsUs: ptsUs, bytes: bytes, length: Int(description.mDataByteSize))
            lock.withLock {
                packets += 1
                outputAt = ProcessInfo.processInfo.systemUptime
            }
        }
    }

    var packetCount: Int64 { lock.withLock { packets } }

    /// Whether this encoder has sent a packet.
    var hasOutput: Bool { packetCount > firstPacket }

    /// How long ago the last packet went out (or the encoder started, or `restartClock`).
    var secondsSinceOutput: TimeInterval { ProcessInfo.processInfo.systemUptime - lock.withLock { outputAt } }

    /// Recording starts again after a pause in which no packets were expected.
    func restartClock() { lock.withLock { outputAt = ProcessInfo.processInfo.systemUptime } }

    private func measure(_ buffer: AVAudioPCMBuffer) {
        if let samples = buffer.floatChannelData?[0] {
            for index in 0..<Int(buffer.frameLength) { peak = max(peak, abs(samples[index])) }
        }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - levelAt >= Self.levelInterval else { return }
        let level = min(peak, 1)
        peak = 0
        levelAt = now
        DispatchQueue.main.async { PhoneMicrophoneLevel.shared.value = level }
    }
}
