// The Rust relay (mobile/relay-core/src/ffi.rs) as the iOS app sees it.
//
// Strings are NUL-terminated UTF-8, borrowed for the call. A returned string belongs to the
// caller and is freed with djr_string_free; preview frame data with djr_bytes_free. Errors are
// codes such as "receiver_not_running", never user-facing text.

#ifndef DJI_RELAY_CORE_H
#define DJI_RELAY_CORE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/// Starts receiving DJI Fly on port 1935 with no platform attached; an error code or NULL.
char *_Nullable djr_start_receiver(void);

/// Sends the received stream to one more platform, known by output_id, with its frames held
/// output_delay_ms (1000-3000; 0 for the default 3000); an error code or NULL.
/// RTMPS certificates are checked against the system's trust store.
char *_Nullable djr_go_live(const char *_Nonnull output_id,
                            const char *_Nonnull server_url,
                            const char *_Nonnull stream_key,
                            uint32_t output_delay_ms);

/// Stops sending to the platform output_id, or to all of them when it is NULL or "".
void djr_end_live(const char *_Nullable output_id);

/// The relay's state as JSON; never NULL.
char *_Nonnull djr_snapshot_json(void);

/// The black box of the receiver's current or last run as JSON; never NULL. Free it with
/// djr_string_free.
char *_Nonnull djr_diagnostics_json(void);

/// Stops every platform output and the receiver.
void djr_stop(void);

/// Sends the phone's microphone in place of DJI Fly's audio; config is the AAC encoder's
/// AudioSpecificConfig. An error code or NULL.
char *_Nullable djr_phone_audio_start(const uint8_t *_Nullable config, size_t length);

/// One raw AAC frame (no ADTS header) of the microphone, captured at pts_us on the app's clock.
void djr_phone_audio_frame(int64_t pts_us, const uint8_t *_Nullable data, size_t length);

/// Gives the broadcast DJI Fly's audio back.
void djr_phone_audio_stop(void);

/// Starts recording the broadcast on the phone. Returns an error code or null.
char *_Nullable djr_record_start(void);

/// Gives the recording the new file path, with its index file; false when none is needed.
bool djr_record_add_file(const char *_Nonnull name, const char *_Nonnull path, const char *_Nonnull index_path);

/// Ends the recording and completes its file, before it returns.
void djr_record_stop(void);

/// The recording's state as JSON (relay-core's recording.rs). Free it with djr_string_free.
char *_Nonnull djr_record_status_json(void);

/// Completes a recording that was cut short. Its length in ms, 0 when it holds no video, or -1
/// when it cannot be completed.
int64_t djr_record_recover(const char *_Nonnull path, const char *_Nonnull index_path);

/// The phone's network changed: platforms that could not be reached are tried at once.
void djr_network_changed(void);

void djr_string_free(char *_Nullable value);

/// One video tag of the preview: its RTMP timestamp and the FLV video tag body.
typedef struct {
    uint32_t timestamp;
    uint8_t *_Nullable data;
    size_t length;
} DjrPreviewFrame;

/// Starts a preview session on the relay's video and returns its number.
uint64_t djr_preview_start(void);

/// Waits up to timeout_ms for the session's next video tag; false when none arrived.
bool djr_preview_next(uint64_t session, uint32_t timeout_ms, DjrPreviewFrame *_Nonnull frame);

void djr_bytes_free(uint8_t *_Nullable data, size_t length);

/// Ends the preview session; a newer one is left alone.
void djr_preview_stop(uint64_t session);

#endif
