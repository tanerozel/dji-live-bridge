import Foundation
import RelayCore

/// The Rust relay (mobile/relay-core, `ffi.rs`). Every call returns quickly except `stop` and
/// `endLive`, which flush the platform connections for up to two seconds.
enum NativeRelay {
    /// Starts receiving DJI Fly with no platform attached; an error code or nil.
    static func startReceiver() -> String? {
        take(djr_start_receiver())
    }

    /// Sends the received stream to one more platform, known by `outputId` (the destination
    /// profile id), with its frames held `delayMs` (see StreamDelay); an error code or nil.
    static func goLive(outputId: String, serverUrl: String, streamKey: String, delayMs: UInt32) -> String? {
        take(djr_go_live(outputId, serverUrl, streamKey, delayMs))
    }

    /// Stops sending to the platform `outputId`, or to all of them when it is nil; the drone
    /// stays connected.
    static func endLive(outputId: String?) {
        djr_end_live(outputId ?? "")
    }

    /// Sends the phone's microphone in place of DJI Fly's audio; `config` is the AAC encoder's
    /// AudioSpecificConfig. An error code or nil.
    static func phoneAudioStart(config: Data) -> String? {
        config.withUnsafeBytes { bytes in
            take(djr_phone_audio_start(bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count))
        }
    }

    /// One raw AAC frame of the microphone, captured at `ptsUs` on the app's own clock.
    static func phoneAudioFrame(ptsUs: Int64, bytes: UnsafePointer<UInt8>, length: Int) {
        djr_phone_audio_frame(ptsUs, bytes, length)
    }

    /// Gives the broadcast DJI Fly's audio back.
    static func phoneAudioStop() {
        djr_phone_audio_stop()
    }

    /// The phone's network changed: platforms that could not be reached are tried at once.
    static func networkChanged() {
        djr_network_changed()
    }

    /// Starts recording the broadcast on the phone (see BroadcastRecorder); an error code or nil.
    static func recordStart() -> String? {
        take(djr_record_start())
    }

    /// Gives the recording the new file `path`; false when none is needed.
    static func recordAddFile(name: String, path: String, indexPath: String) -> Bool {
        djr_record_add_file(name, path, indexPath)
    }

    /// Ends the recording; its files are complete when this returns.
    static func recordStop() {
        djr_record_stop()
    }

    /// The recording's state (relay-core's recording.rs).
    static func recordStatusJson() -> Data {
        let json = djr_record_status_json()
        defer { djr_string_free(json) }
        return Data(bytes: json, count: strlen(json))
    }

    /// Completes a recording that was cut short: its length in ms, 0 without video, -1 on failure.
    static func recordRecover(path: String, indexPath: String) -> Int64 {
        djr_record_recover(path, indexPath)
    }

    static func snapshotJson() -> Data {
        let json = djr_snapshot_json()
        defer { djr_string_free(json) }
        return Data(bytes: json, count: strlen(json))
    }

    /// The relay's black box of the receiver's current or last run, as JSON (see BlackBox).
    static func diagnosticsJson() -> String {
        let json = djr_diagnostics_json()
        defer { djr_string_free(json) }
        return String(cString: json)
    }

    static func stop() {
        djr_stop()
    }

    /// Opens a preview session on the relay's video; returns its number.
    static func previewStart() -> UInt64 {
        djr_preview_start()
    }

    /// The next video tag of `session` within `timeoutMs`: its RTMP timestamp and the FLV video
    /// tag body, or nil when nothing arrived or the session ended.
    static func previewNext(session: UInt64, timeoutMs: UInt32) -> (timestamp: UInt32, body: Data)? {
        var frame = DjrPreviewFrame(timestamp: 0, data: nil, length: 0)
        guard djr_preview_next(session, timeoutMs, &frame), let data = frame.data else { return nil }
        let length = frame.length
        let body = Data(bytesNoCopy: data, count: length, deallocator: .custom { pointer, _ in
            djr_bytes_free(pointer.assumingMemoryBound(to: UInt8.self), length)
        })
        return (frame.timestamp, body)
    }

    static func previewStop(session: UInt64) {
        djr_preview_stop(session)
    }

    private static func take(_ value: UnsafeMutablePointer<CChar>?) -> String? {
        guard let value else { return nil }
        defer { djr_string_free(value) }
        return String(cString: value)
    }
}
