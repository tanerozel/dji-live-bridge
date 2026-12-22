//! The relay's black box: one row per second and the events between them, for the last hours,
//! so a broadcast that stuttered can be traced afterwards to the drone's link, the relay, the
//! phone's upload or the platform.
//!
//! - Input gaps and keyframe intervals tell whether DJI Fly's stream itself paused.
//! - The drone timestamp of the last video frame against its arrival time gives the drift
//!   between the drone's clock and the phone's.
//! - Per platform: what was written, what is still unsent, how late frames left and why frames
//!   were skipped (congestion, waiting for a keyframe, lost, no connection).
//!
//! A second with nothing from the drone, no freeze going on and no platform attached is left
//! out, so waiting for DJI Fly costs nothing; the times of the rows show the gaps.
//!
//! It lives in memory, bounded, from the receiver's start until the next start; stopping keeps
//! it so the app can still save and share it. Nothing here holds a stream key or a platform
//! address: outputs are known by the app's id for them.

use serde::Serialize;
use std::collections::VecDeque;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// How often a row is written.
pub(crate) const ROW_INTERVAL: Duration = Duration::from_secs(1);
/// Four hours of rows; the oldest go first.
const MAX_ROWS: usize = 4 * 60 * 60;
const MAX_EVENTS: usize = 5_000;
/// Bumped when the meaning of a field changes. 2: `t` counts the time the phone slept.
const FORMAT_VERSION: u32 = 2;
const FORMAT: &str = "stream-my-drone-black-box";

/// One second of the relay.
#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Row {
    /// Milliseconds since the receiver started, the time the phone slept included, so
    /// `startedUnixMs + t` is the wall-clock time of the row.
    pub t: u64,
    /// What DJI Fly sent in this second (parsed media), in kbit/s.
    pub input_kbps: u32,
    pub video_frames: u32,
    pub audio_frames: u32,
    /// The longest time without a video frame that ended in this second or is still going on.
    pub longest_video_gap_ms: u32,
    /// Drone-timeline distance between consecutive keyframes completed in this second.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub keyframe_intervals_ms: Vec<u32>,
    /// The drone timestamp of the last video frame of this second and when it arrived (ms since
    /// the receiver started). Over a minute, timestamp and arrival should advance alike.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_video_ts: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub last_video_at: Option<u64>,
    /// The phone's microphone replaces DJI Fly's audio.
    pub mic: bool,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub outputs: Vec<OutputRow>,
}

impl Row {
    /// Nothing came from the drone, no freeze is going on and no platform is attached.
    fn is_idle(&self) -> bool {
        self.input_kbps == 0
            && self.video_frames == 0
            && self.audio_frames == 0
            && self.longest_video_gap_ms == 0
            && self.outputs.is_empty()
    }
}

/// One platform in one second.
#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OutputRow {
    pub id: String,
    pub status: String,
    /// Payload handed to the connection in this second, in kbit/s.
    pub sent_kbps: u32,
    /// Written but not yet delivered (ours plus the kernel's queue), in kB.
    pub unsent_kb: u32,
    /// From the latest sent frame reaching the relay until it was written; ~3000 when healthy.
    pub send_delay_ms: u64,
    /// Frames skipped in this second, by why.
    #[serde(skip_serializing_if = "Drops::is_empty")]
    pub drops: Drops,
    pub reconnects: u64,
    /// Times the output went from forwarding to congested in this second. These are counted
    /// here rather than logged as events: on a slow uplink they come several times a second
    /// and would push the broadcast's other events out of the log.
    #[serde(skip_serializing_if = "is_zero_u32")]
    pub congested_times: u32,
    /// The app tells the user the upload cannot keep up (see `UplinkWatch` in lib.rs).
    #[serde(skip_serializing_if = "is_false")]
    pub uplink_short: bool,
}

fn is_zero_u32(value: &u32) -> bool {
    *value == 0
}

fn is_false(value: &bool) -> bool {
    !*value
}

/// Skipped frames by reason. See `DropReason` in lib.rs.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Drops {
    /// The upload could not keep up: video waited for a keyframe, or audio was far behind.
    #[serde(skip_serializing_if = "is_zero")]
    pub congestion: u64,
    /// A new connection or a new drone source waited for its first keyframe.
    #[serde(skip_serializing_if = "is_zero")]
    pub keyframe_wait: u64,
    /// The output's queue overflowed, or the backlog before such a loss.
    #[serde(skip_serializing_if = "is_zero")]
    pub lost: u64,
    /// No platform connection: connecting, waiting to retry, or a send that failed.
    #[serde(skip_serializing_if = "is_zero")]
    pub offline: u64,
    /// A frame from before the platform's timeline started.
    #[serde(skip_serializing_if = "is_zero")]
    pub other: u64,
}

fn is_zero(value: &u64) -> bool {
    *value == 0
}

impl Drops {
    fn is_empty(&self) -> bool {
        *self == Self::default()
    }

    /// What was added since `earlier`.
    pub(crate) fn since(&self, earlier: &Self) -> Self {
        Self {
            congestion: self.congestion.saturating_sub(earlier.congestion),
            keyframe_wait: self.keyframe_wait.saturating_sub(earlier.keyframe_wait),
            lost: self.lost.saturating_sub(earlier.lost),
            offline: self.offline.saturating_sub(earlier.offline),
            other: self.other.saturating_sub(earlier.other),
        }
    }
}

/// Something that happened between rows.
#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct Event {
    t: u64,
    kind: &'static str,
    #[serde(skip_serializing_if = "String::is_empty")]
    detail: String,
}

/// Milliseconds on a clock that keeps running while the phone sleeps. `Instant` stops then
/// (CLOCK_MONOTONIC on Android, CLOCK_UPTIME_RAW on iOS), which put a flight made after the phone
/// had slept hours too early on the black box's timeline.
fn clock_ms() -> u64 {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    const CLOCK: libc::clockid_t = libc::CLOCK_BOOTTIME;
    // Darwin's CLOCK_MONOTONIC counts sleep, unlike its CLOCK_UPTIME_RAW.
    #[cfg(target_vendor = "apple")]
    const CLOCK: libc::clockid_t = libc::CLOCK_MONOTONIC;

    #[cfg(any(target_os = "android", target_os = "linux", target_vendor = "apple"))]
    {
        let mut now = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        // SAFETY: `now` is a valid timespec for the call to fill.
        if unsafe { libc::clock_gettime(CLOCK, &mut now) } == 0 {
            let seconds = u64::try_from(now.tv_sec).unwrap_or(0);
            let millis = u64::try_from(now.tv_nsec).unwrap_or(0) / 1_000_000;
            return seconds.saturating_mul(1000).saturating_add(millis);
        }
    }
    static BASE: OnceLock<Instant> = OnceLock::new();
    let base = *BASE.get_or_init(Instant::now);
    u64::try_from(base.elapsed().as_millis()).unwrap_or(u64::MAX)
}

struct Recorder {
    /// [`clock_ms`] when the receiver started.
    started_ms: u64,
    started_unix_ms: u64,
    rows: VecDeque<Row>,
    events: VecDeque<Event>,
    dropped_rows: u64,
    dropped_events: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Export<'a> {
    format: &'static str,
    version: u32,
    relay_version: &'static str,
    started_unix_ms: u64,
    row_interval_ms: u64,
    /// Rows and events that no longer fit and were dropped, oldest first.
    dropped_rows: u64,
    dropped_events: u64,
    rows: &'a VecDeque<Row>,
    events: &'a VecDeque<Event>,
}

static RECORDER: OnceLock<Mutex<Option<Recorder>>> = OnceLock::new();

fn recorder() -> &'static Mutex<Option<Recorder>> {
    RECORDER.get_or_init(|| Mutex::new(None))
}

impl Recorder {
    fn new() -> Self {
        let started_unix_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|value| u64::try_from(value.as_millis()).unwrap_or(u64::MAX))
            .unwrap_or(0);
        Self {
            started_ms: clock_ms(),
            started_unix_ms,
            rows: VecDeque::new(),
            events: VecDeque::new(),
            dropped_rows: 0,
            dropped_events: 0,
        }
    }

    /// Milliseconds from the start to now, the time asleep included.
    fn now_ms(&self) -> u64 {
        clock_ms().saturating_sub(self.started_ms)
    }

    /// Milliseconds from the start to `at`, a moment just past: how long ago it was on
    /// `Instant`'s clock is taken off [`Self::now_ms`], so `at` lines up with the rows.
    fn elapsed_ms(&self, at: Instant) -> u64 {
        let ago = u64::try_from(Instant::now().saturating_duration_since(at).as_millis())
            .unwrap_or(u64::MAX);
        self.now_ms().saturating_sub(ago)
    }

    fn push_event(&mut self, kind: &'static str, detail: String) {
        let t = self.now_ms();
        if self.events.len() >= MAX_EVENTS {
            self.events.pop_front();
            self.dropped_events += 1;
        }
        self.events.push_back(Event { t, kind, detail });
    }

    fn push_row(&mut self, mut row: Row) {
        if row.is_idle() {
            return;
        }
        row.t = self.now_ms();
        if self.rows.len() >= MAX_ROWS {
            self.rows.pop_front();
            self.dropped_rows += 1;
        }
        self.rows.push_back(row);
    }

    fn export(&self) -> String {
        let export = Export {
            format: FORMAT,
            version: FORMAT_VERSION,
            relay_version: env!("CARGO_PKG_VERSION"),
            started_unix_ms: self.started_unix_ms,
            row_interval_ms: u64::try_from(ROW_INTERVAL.as_millis()).unwrap_or(1000),
            dropped_rows: self.dropped_rows,
            dropped_events: self.dropped_events,
            rows: &self.rows,
            events: &self.events,
        };
        serde_json::to_string(&export)
            .unwrap_or_else(|_| format!("{{\"format\":\"{FORMAT}\",\"error\":\"export_failed\"}}"))
    }
}

/// Starts a new black box; the previous one is gone.
pub(crate) fn start() {
    let mut fresh = Recorder::new();
    fresh.push_event("receiver_started", String::new());
    if let Ok(mut slot) = recorder().lock() {
        *slot = Some(fresh);
    }
}

/// Milliseconds from the black box's start to `at`; 0 when none is running.
pub(crate) fn elapsed_ms(at: Instant) -> u64 {
    recorder()
        .lock()
        .ok()
        .and_then(|slot| slot.as_ref().map(|recorder| recorder.elapsed_ms(at)))
        .unwrap_or(0)
}

/// Records `kind` now, with an optional `detail` in English.
pub(crate) fn event(kind: &'static str, detail: String) {
    if let Ok(mut slot) = recorder().lock() {
        if let Some(recorder) = slot.as_mut() {
            recorder.push_event(kind, detail);
        }
    }
}

/// Adds one row; its `t` is set here.
pub(crate) fn row(row: Row) {
    if let Ok(mut slot) = recorder().lock() {
        if let Some(recorder) = slot.as_mut() {
            recorder.push_row(row);
        }
    }
}

/// The black box as JSON; an empty one when the receiver never started.
pub fn json() -> String {
    let slot = recorder().lock();
    match slot.as_ref().ok().and_then(|slot| slot.as_ref()) {
        Some(recorder) => recorder.export(),
        None => format!(
            "{{\"format\":\"{FORMAT}\",\"version\":{FORMAT_VERSION},\"rows\":[],\"events\":[]}}"
        ),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rows_and_events_are_bounded_and_exported() {
        let mut recorder = Recorder::new();
        recorder.push_event("receiver_started", String::new());
        for _ in 0..MAX_ROWS + 3 {
            recorder.push_row(Row {
                video_frames: 30,
                ..Row::default()
            });
        }
        for _ in 0..MAX_EVENTS + 2 {
            recorder.push_event("input_stall", "900 ms".to_owned());
        }
        let parsed: serde_json::Value = serde_json::from_str(&recorder.export()).unwrap();
        assert_eq!(parsed["format"], FORMAT);
        assert_eq!(parsed["rows"].as_array().unwrap().len(), MAX_ROWS);
        assert_eq!(parsed["droppedRows"], 3);
        assert_eq!(parsed["events"].as_array().unwrap().len(), MAX_EVENTS);
        // receiver_started and the two extra stalls fell off the front.
        assert_eq!(parsed["droppedEvents"], 3);
        assert_eq!(parsed["events"][0]["kind"], "input_stall");
        assert_eq!(parsed["events"][0]["detail"], "900 ms");
        assert!(parsed["startedUnixMs"].as_u64().unwrap() > 0);
    }

    #[test]
    fn idle_seconds_are_left_out_but_a_silent_broadcast_is_not() {
        let mut recorder = Recorder::new();
        // Waiting for DJI Fly, nothing on the air.
        recorder.push_row(Row::default());
        recorder.push_row(Row {
            mic: true,
            ..Row::default()
        });
        assert!(recorder.rows.is_empty());
        // The drone froze: no input, but the freeze is still going on.
        recorder.push_row(Row {
            longest_video_gap_ms: 1_500,
            ..Row::default()
        });
        // The drone is gone while a platform is still attached.
        recorder.push_row(Row {
            outputs: vec![OutputRow {
                id: "a".to_owned(),
                status: "live".to_owned(),
                ..OutputRow::default()
            }],
            ..Row::default()
        });
        assert_eq!(recorder.rows.len(), 2);
    }

    #[test]
    fn times_line_up_on_one_clock() {
        let mut recorder = Recorder::new();
        // As if the receiver had started up to three hours ago and the phone slept in between. The
        // clock counts from boot, so a machine that booted minutes ago (a CI runner) gets less.
        let shift = recorder.started_ms.min(3 * 60 * 60 * 1000);
        recorder.started_ms -= shift;
        recorder.push_row(Row {
            video_frames: 30,
            ..Row::default()
        });
        let row_t = recorder.rows[0].t;
        assert!(row_t >= shift);
        // A frame that arrived 200 ms ago sits 200 ms before now on the same timeline.
        let at = Instant::now()
            .checked_sub(Duration::from_millis(200))
            .unwrap();
        let frame_t = recorder.elapsed_ms(at);
        let now_t = recorder.now_ms();
        assert!(
            now_t - frame_t >= 190 && now_t - frame_t <= 260,
            "{now_t} {frame_t}"
        );
        assert!(frame_t + 260 >= row_t);
    }

    #[test]
    fn the_export_is_always_json() {
        let parsed: serde_json::Value = serde_json::from_str(&json()).unwrap();
        assert_eq!(parsed["format"], FORMAT);
        assert!(parsed["rows"].is_array());
    }

    #[test]
    fn empty_parts_stay_out_of_a_row() {
        let value = serde_json::to_value(Row::default()).unwrap();
        assert!(value.get("keyframeIntervalsMs").is_none());
        assert!(value.get("outputs").is_none());
        assert!(value.get("lastVideoTs").is_none());
        let output = OutputRow {
            drops: Drops {
                congestion: 4,
                ..Drops::default()
            },
            ..OutputRow::default()
        };
        let value = serde_json::to_value(output).unwrap();
        assert_eq!(value["drops"], serde_json::json!({ "congestion": 4 }));
    }
}
