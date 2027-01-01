use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;
use librtmp2::client::Client;
use librtmp2::server::Server;
use librtmp2::types::{Frame, FrameType, ServerConfig};
use serde::Serialize;
use std::collections::{HashMap, VecDeque};
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender, TrySendError};
use std::sync::{Arc, Mutex, OnceLock, RwLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

#[cfg(target_vendor = "apple")]
mod apple_trust;
mod diagnostics;
pub mod ffi;
mod mp4;
pub mod phone_audio;
mod preview;
pub mod recording;

const DEFAULT_BIND_ADDRESS: &str = "0.0.0.0:1935";
const EXPECTED_APP: &str = "drone";
/// The stream name the app gives a DJI Osmo camera it starts itself (`/drone/1`). Those cameras
/// are only known to work with an address of two parts, unlike DJI Fly's `/drone`.
const CAMERA_STREAM: &str = "1";
const OUTBOUND_QUEUE_CAPACITY: usize = 256;
/// The output id of the single-destination `start_bridge*` entry points.
const BRIDGE_OUTPUT_ID: &str = "bridge";
const MAX_QUEUED_FRAME_BYTES: usize = 16 * 1024 * 1024;
const OUTPUT_CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
const OUTPUT_PUBLISH_TIMEOUT: Duration = Duration::from_secs(10);
const OUTPUT_RETRY_MAX_DELAY: Duration = Duration::from_secs(15);
/// Chunk size announced to every platform, as OBS does: a video frame then goes out in a few
/// large chunks instead of one every 128 bytes, each with its own header.
const OUTPUT_CHUNK_SIZE: u32 = 4096;
/// How long the platform connection stays open while the drone reconnects. DJI Fly usually
/// returns within a few seconds after a Wi-Fi drop; closing at once can end the broadcast.
const SOURCE_HOLD: Duration = Duration::from_secs(20);
/// Unsent output (ours plus the kernel's) beyond this much stream time means the uplink cannot
/// keep up: video is skipped to the next keyframe so the delay cannot grow without bound.
const CONGESTION_SECONDS: f64 = 1.5;
/// Never below this, so one large keyframe on a slow stream does not count as congestion.
const MIN_CONGESTION_BYTES: usize = 512 * 1024;
/// A platform connection whose unsent output has not shrunk for this long is treated as dead.
const OUTPUT_STALL_TIMEOUT: Duration = Duration::from_secs(10);
/// The same, for a connection made before the phone's network changed: it is probably bound to
/// a link that is gone, and the pacer still holds about this much video to go on with.
const NETWORK_CHANGE_STALL_TIMEOUT: Duration = Duration::from_secs(3);
/// How long after a network change NETWORK_CHANGE_STALL_TIMEOUT applies.
const NETWORK_CHANGE_WINDOW: Duration = Duration::from_secs(20);
/// A connection that lasted this long is replaced at once when it breaks. One that broke sooner
/// waits out the retry delay, so a platform that keeps hanging up is not called in a loop.
const QUICK_RETRY_AFTER: Duration = Duration::from_secs(10);
/// The most stream a new platform connection repeats to start at a keyframe (see [Replay]).
/// DJI Fly sends a keyframe every second or two; a longer stretch waits for the next one.
const REPLAY_MAX: Duration = Duration::from_secs(3);
/// The output's connection is serviced (queued bytes written, the platform read, a dead link
/// noticed) at least this often, also while every frame that comes due is being skipped.
const OUTPUT_SERVICE_INTERVAL: Duration = Duration::from_millis(50);
/// Every platform gets the drone's frames this long after their place on the drone's timeline,
/// at the pace they were filmed. A pause in what DJI Fly sends (Wi-Fi roaming, a weak link) up
/// to this long is then absorbed here and never reaches the platform as a gap. The app may ask
/// for less (see [output_delay]) to cut the viewers' delay at the cost of that protection.
const OUTPUT_DELAY: Duration = Duration::from_secs(3);
/// The shortest delay the app may ask for.
const MIN_OUTPUT_DELAY: Duration = Duration::from_secs(1);
/// Arrival jitter the pacer tolerates before it moves its reference point.
const PACER_TOLERANCE: Duration = Duration::from_millis(500);
/// How soon the first frame of a source that replaces another may leave (see Pacer::follow_on).
/// What is left of the delay beyond this covers the time between the two.
const PACER_RESUME_DELAY: Duration = Duration::from_millis(500);
/// The step from the last held frame of one source to the first of the next: about one frame.
const PACER_SOURCE_STEP: Duration = Duration::from_millis(33);
/// When every frame in this window came late, the reference moves so the full delay is back.
const PACER_WINDOW: Duration = Duration::from_secs(10);
/// A frame this far from the reference belongs to a timeline that jumped: start over at it.
const PACER_JUMP: Duration = Duration::from_secs(20);
/// Beyond this much held payload frames leave at once, whatever their time.
const PACER_MAX_BYTES: usize = 32 * 1024 * 1024;
/// On "End broadcast" the held frames are still sent for at most this long.
const PACER_DRAIN_LIMIT: Duration = Duration::from_secs(4);
/// How often the ingest rebuilds the status snapshot the app polls.
const SNAPSHOT_INTERVAL: Duration = Duration::from_millis(250);
/// The input frame rate is measured over this long.
/// How long audio counts as still flowing after its last frame (see InputRate).
const AUDIO_HOLD: Duration = Duration::from_secs(1);
const FPS_INTERVAL: Duration = Duration::from_secs(2);
/// Nice values for the media threads (Android's THREAD_PRIORITY_URGENT_DISPLAY is -8).
const INGEST_THREAD_NICE: i32 = -8;
const OUTPUT_THREAD_NICE: i32 = -8;

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RelaySnapshot {
    pub status: String,
    /// Why the receiver stopped, as a code the app turns into its own language.
    pub error_code: Option<String>,
    /// The technical cause behind [error_code], in English (e.g. the operating system's error).
    pub error_detail: Option<String>,
    pub remote_address: Option<String>,
    pub received_bytes: u64,
    pub bitrate_kbps: f64,
    pub video_codec: Option<String>,
    pub audio_codec: Option<String>,
    pub video_frames: u64,
    pub audio_frames: u64,
    pub rejected_publish_attempts: u64,
    /// Gaps of at least [STALL_THRESHOLD] in the drone's video: the picture froze that long.
    pub stalls: u64,
    pub longest_stall_ms: u64,
    /// Times DJI Fly reconnected since the receiver opened.
    pub source_reconnects: u64,
    /// Times another device replaced the one that was sending, since the receiver opened.
    pub source_takeovers: u64,
    /// Stalls and reconnects in the last minute, for the app's weak-link tip.
    pub recent_interruptions: u64,
    /// The phone's microphone replaces DJI Fly's audio.
    pub phone_audio: bool,
    /// Microphone frames sent on the drone's timeline since the app started.
    pub phone_audio_frames: u64,
    /// Video frames per second DJI Fly sends, over the last couple of seconds; 0 without video.
    pub input_fps: f64,
    /// While DJI Fly's audio keeps coming: how long its video has been missing, in ms; 0 when
    /// the video flows or nothing comes at all. DJI Fly pauses video this way when it changes
    /// its stream settings.
    pub video_paused_ms: u64,
    /// One entry per platform the stream is going to.
    pub outputs: Vec<OutputSnapshot>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OutputSnapshot {
    pub id: String,
    pub status: String,
    /// While reconnecting: why, as a code, with the technical cause and the wait before retrying.
    pub reason: Option<String>,
    pub reason_detail: Option<String>,
    pub retry_in_seconds: Option<u64>,
    pub outbound_bytes: u64,
    pub dropped_frames: u64,
    pub reconnect_attempts: u64,
    pub secure: bool,
    /// From the moment the latest sent frame reached the relay until it was written to this
    /// platform's connection. About the output's delay (OUTPUT_DELAY unless the app chose
    /// less) when all is well; more means the output fell
    /// behind (a slow connect, a burst after a long input pause).
    pub send_delay_ms: u64,
    /// The largest such delay since the output started.
    pub max_send_delay_ms: u64,
    /// The upload has not kept up with what DJI Fly sends for a while (see UplinkWatch): the
    /// app suggests a lower quality in DJI Fly, a better connection or fewer platforms.
    pub uplink_short: bool,
}

impl RelaySnapshot {
    fn stopped() -> Self {
        Self {
            status: "stopped".to_owned(),
            error_code: None,
            error_detail: None,
            remote_address: None,
            received_bytes: 0,
            bitrate_kbps: 0.0,
            video_codec: None,
            audio_codec: None,
            video_frames: 0,
            audio_frames: 0,
            rejected_publish_attempts: 0,
            stalls: 0,
            longest_stall_ms: 0,
            source_reconnects: 0,
            source_takeovers: 0,
            recent_interruptions: 0,
            phone_audio: false,
            phone_audio_frames: 0,
            input_fps: 0.0,
            video_paused_ms: 0,
            outputs: Vec::new(),
        }
    }
}

/// A gap this long between two video frames of one source is a freeze the viewer notices.
const STALL_THRESHOLD: Duration = Duration::from_millis(700);
/// A new device is a takeover only when the one before it was sending this recently.
const TAKEOVER_WINDOW: Duration = Duration::from_secs(2);
/// Stalls and reconnects this recent count toward the app's weak-link tip.
const RECENT_INTERRUPTION_WINDOW: Duration = Duration::from_secs(60);

/// How smoothly the drone's stream arrives: gaps in its video, and DJI Fly reconnecting. Both
/// come from the Wi-Fi between the remote controller and the phone (or the drone's own link),
/// so they tell a weak link apart from a problem on the phone.
#[derive(Default)]
struct IngestHealth {
    last_video_at: Option<Instant>,
    stalls: u64,
    longest_stall: Duration,
    sources: u64,
    recent: VecDeque<Instant>,
    /// What the black box's next row says about the input (see `diagnostics::Row`).
    window: IngestWindow,
    /// Drone timestamp of the last keyframe of the current source.
    last_keyframe_ts: Option<u32>,
}

/// The input since the black box's last row.
#[derive(Default)]
struct IngestWindow {
    video_frames: u32,
    longest_gap: Duration,
    keyframe_intervals_ms: Vec<u32>,
    last_video: Option<(u32, Instant)>,
}

impl IngestHealth {
    fn video_arrived(&mut self, now: Instant) {
        if let Some(last) = self.last_video_at {
            let gap = now.saturating_duration_since(last);
            self.window.longest_gap = self.window.longest_gap.max(gap);
            if gap >= STALL_THRESHOLD {
                self.stalls += 1;
                self.longest_stall = self.longest_stall.max(gap);
                self.recent.push_back(now);
                diagnostics::event("input_stall", format!("{} ms", gap.as_millis()));
            }
        }
        self.last_video_at = Some(now);
    }

    /// A video frame with drone timestamp `timestamp` arrived at `now`.
    fn video_frame(&mut self, now: Instant, timestamp: u32, keyframe: bool) {
        self.video_arrived(now);
        self.window.video_frames = self.window.video_frames.saturating_add(1);
        self.window.last_video = Some((timestamp, now));
        if keyframe {
            if let Some(previous) = self.last_keyframe_ts {
                // A timeline that went back says nothing about the interval.
                let interval = timestamp.wrapping_sub(previous);
                if (interval as i32) > 0 {
                    self.window.keyframe_intervals_ms.push(interval);
                }
            }
            self.last_keyframe_ts = Some(timestamp);
        }
    }

    /// The input part of the black box's next row; starts a new window.
    fn take_window(&mut self, now: Instant) -> IngestWindow {
        let mut window = std::mem::take(&mut self.window);
        // A freeze still going on shows in the row it happens in, not only once it ends.
        if let Some(last) = self.last_video_at {
            window.longest_gap = window.longest_gap.max(now.saturating_duration_since(last));
        }
        window
    }

    /// A publisher started sending: the receiver's first, or DJI Fly reconnecting.
    fn source_started(&mut self, now: Instant) {
        self.sources += 1;
        if self.sources > 1 {
            self.recent.push_back(now);
        }
        diagnostics::event("source_started", format!("#{}", self.sources));
        // The gap across a reconnect is the reconnect, not a stall.
        self.last_video_at = None;
        self.last_keyframe_ts = None;
    }

    fn source_ended(&mut self) {
        self.last_video_at = None;
        self.last_keyframe_ts = None;
        diagnostics::event("source_ended", String::new());
    }

    fn source_reconnects(&self) -> u64 {
        self.sources.saturating_sub(1)
    }

    fn recent_interruptions(&mut self, now: Instant) -> u64 {
        while self
            .recent
            .front()
            .is_some_and(|at| now.saturating_duration_since(*at) > RECENT_INTERRUPTION_WINDOW)
        {
            self.recent.pop_front();
        }
        self.recent.len() as u64
    }
}

#[derive(Clone)]
struct Destination {
    url: String,
    secure: bool,
    tls_ca_file: Option<String>,
    /// How long the pacer holds this platform's frames.
    delay: Duration,
}

/// The pacer delay for `delay_ms` from the app: between MIN_OUTPUT_DELAY and OUTPUT_DELAY, and
/// OUTPUT_DELAY for 0 (no choice made).
fn output_delay(delay_ms: u64) -> Duration {
    if delay_ms == 0 {
        return OUTPUT_DELAY;
    }
    Duration::from_millis(delay_ms).clamp(MIN_OUTPUT_DELAY, OUTPUT_DELAY)
}

/// Why something failed: a code the app puts into words, and the technical cause in English.
#[derive(Clone, Debug)]
struct Failure {
    reason: &'static str,
    detail: String,
}

impl Failure {
    fn new(reason: &'static str, detail: impl ToString) -> Self {
        Self {
            reason,
            detail: detail.to_string(),
        }
    }
}

#[derive(Clone, Default)]
struct OutputState {
    status: String,
    failure: Option<Failure>,
    retry_in_seconds: Option<u64>,
}

/// A codec header that never reached an output: (source, sequence, header).
type LostHeader = (u64, u64, Arc<[u8]>);

/// The newest codec header of one kind that the output's queue had no room for. The output
/// adopts it when it reaches the frames after it, so what follows is still decoded right.
#[derive(Default)]
struct LostHeaderSlot {
    header: Mutex<Option<LostHeader>>,
    /// Set while `header` holds one: the frame path checks this without the lock.
    pending: AtomicBool,
}

impl LostHeaderSlot {
    fn lose(&self, source: u64, sequence: u64, header: Arc<[u8]>) {
        if let Ok(mut lost) = self.header.lock() {
            *lost = Some((source, sequence, header));
            self.pending.store(true, Ordering::Release);
        }
    }

    /// The lost header that applies to frame `sequence` of `source`, if there is one.
    fn take(&self, source: u64, sequence: u64) -> Option<Arc<[u8]>> {
        if !self.pending.load(Ordering::Acquire) {
            return None;
        }
        let mut lost = self.header.lock().ok()?;
        let (lost_source, lost_sequence, _) = lost.as_ref()?;
        // Lost after this frame, or in a newer source than this (old, still paced) frame's:
        // it applies to later frames.
        if *lost_source > source || (*lost_source == source && *lost_sequence > sequence) {
            return None;
        }
        let taken = lost.take();
        self.pending.store(false, Ordering::Release);
        // A header of an older source no longer applies.
        taken.and_then(|(lost_source, _, header)| (lost_source == source).then_some(header))
    }
}

/// The codec headers the platform has on one connection, so a frame that needs one it missed
/// (skipped while waiting for a keyframe, queued before a loss, lost to a full queue, or
/// changed by DJI Fly mid-stream) gets it first.
#[derive(Default)]
struct SentHeaders {
    audio: Option<Vec<u8>>,
    video: Option<Vec<u8>>,
}

impl SentHeaders {
    /// The header `payload` needs and the platform lacks: the current AAC header before audio,
    /// the current AVC header before a keyframe (frames after a header change start with one).
    fn missing(
        &self,
        bootstrap: &MediaBootstrap,
        frame_type: FrameType,
        payload: &[u8],
    ) -> Option<Vec<u8>> {
        let (current, sent) = match frame_type {
            FrameType::Audio if !is_audio_sequence_header(payload) => {
                (&bootstrap.audio_sequence, &self.audio)
            }
            FrameType::Video if is_video_keyframe(payload) => {
                (&bootstrap.video_sequence, &self.video)
            }
            _ => return None,
        };
        current
            .as_ref()
            .filter(|header| sent.as_ref() != Some(*header))
            .cloned()
    }

    /// `payload` of `frame_type` reached the platform.
    fn sent(&mut self, frame_type: FrameType, payload: &[u8]) {
        match frame_type {
            FrameType::Audio if is_audio_sequence_header(payload) => {
                self.audio = Some(payload.to_vec());
            }
            FrameType::Video if is_video_sequence_header(payload) => {
                self.video = Some(payload.to_vec());
            }
            _ => {}
        }
    }

    /// The bootstrap's headers reached the platform (a new connection, or a source resumed).
    fn sent_bootstrap(&mut self, bootstrap: &MediaBootstrap) {
        self.audio.clone_from(&bootstrap.audio_sequence);
        self.video.clone_from(&bootstrap.video_sequence);
    }
}

/// Why an output skipped a frame; counted apart for the black box (see `diagnostics::Drops`).
#[derive(Clone, Copy)]
enum DropReason {
    Congestion,
    KeyframeWait,
    Lost,
    Offline,
    Other,
}

/// One platform output: its own connection, retries, congestion state and counters.
struct Output {
    id: String,
    /// Unique per Output, so one added again under an old id is not mistaken for it.
    serial: u64,
    secure: bool,
    state: RwLock<OutputState>,
    outbound_bytes: AtomicU64,
    dropped_frames: AtomicU64,
    reconnect_attempts: AtomicU64,
    /// Sequence of the newest frame lost before this output could read it; 0 for none.
    lost_through: AtomicU64,
    send_delay_ms: AtomicU64,
    max_send_delay_ms: AtomicU64,
    /// Codec headers the queue had no room for.
    lost_audio_header: LostHeaderSlot,
    lost_video_header: LostHeaderSlot,
    /// Skipped frames by DropReason, in its order.
    drops: [AtomicU64; 5],
    /// Bytes written but not yet delivered, as last measured.
    unsent_bytes: AtomicU64,
    /// Times the status went from forwarding to congested.
    congested_times: AtomicU64,
    uplink_short: AtomicBool,
    /// Payload bytes the full queue had no room for, not yet seen by the outbound thread.
    lost_bytes: AtomicU64,
    /// Frames the full queue had no room for, ever (for the black box).
    queue_full: AtomicU64,
}

impl Output {
    fn new(id: &str, secure: bool) -> Self {
        Self {
            id: id.to_owned(),
            serial: OUTPUT_SERIAL.fetch_add(1, Ordering::Relaxed),
            secure,
            state: RwLock::new(OutputState {
                status: "armed".to_owned(),
                ..OutputState::default()
            }),
            outbound_bytes: AtomicU64::new(0),
            dropped_frames: AtomicU64::new(0),
            reconnect_attempts: AtomicU64::new(0),
            lost_through: AtomicU64::new(0),
            send_delay_ms: AtomicU64::new(0),
            max_send_delay_ms: AtomicU64::new(0),
            lost_audio_header: LostHeaderSlot::default(),
            lost_video_header: LostHeaderSlot::default(),
            drops: Default::default(),
            unsent_bytes: AtomicU64::new(0),
            congested_times: AtomicU64::new(0),
            uplink_short: AtomicBool::new(false),
            lost_bytes: AtomicU64::new(0),
            queue_full: AtomicU64::new(0),
        }
    }

    /// The output skipped a frame for `reason`.
    fn skip(&self, reason: DropReason) {
        self.dropped_frames.fetch_add(1, Ordering::Relaxed);
        self.drops[reason as usize].fetch_add(1, Ordering::Relaxed);
    }

    fn drop_counts(&self) -> diagnostics::Drops {
        let count = |reason: DropReason| self.drops[reason as usize].load(Ordering::Relaxed);
        diagnostics::Drops {
            congestion: count(DropReason::Congestion),
            keyframe_wait: count(DropReason::KeyframeWait),
            lost: count(DropReason::Lost),
            offline: count(DropReason::Offline),
            other: count(DropReason::Other),
        }
    }

    /// The codec header `header`, frame `sequence` of `source`, never reached this output.
    fn lose_header(&self, frame_type: FrameType, source: u64, sequence: u64, header: Arc<[u8]>) {
        match frame_type {
            FrameType::Audio => self.lost_audio_header.lose(source, sequence, header),
            FrameType::Video => self.lost_video_header.lose(source, sequence, header),
            _ => {}
        }
    }

    /// A frame that reached the relay at `arrived` was just written to the connection.
    fn sent(&self, arrived: Instant) {
        let delay = u64::try_from(arrived.elapsed().as_millis()).unwrap_or(u64::MAX);
        self.send_delay_ms.store(delay, Ordering::Relaxed);
        self.max_send_delay_ms.fetch_max(delay, Ordering::Relaxed);
    }

    /// Frame `sequence` never reached this output. Whatever was queued before it is an old
    /// backlog, and its video cannot go on past the hole: it resumes at a later keyframe.
    fn lose(&self, sequence: u64) {
        self.skip(DropReason::Lost);
        self.lost_through.fetch_max(sequence, Ordering::Release);
    }

    fn set_status(&self, status: &str) {
        let mut changed_from = None;
        if let Ok(mut current) = self.state.write() {
            if current.status != status {
                changed_from = Some(std::mem::take(&mut current.status));
            }
            // A retry in progress still shows why the previous attempt failed.
            let failure = if status == "reconnecting" {
                current.failure.take()
            } else {
                None
            };
            *current = OutputState {
                status: status.to_owned(),
                failure,
                retry_in_seconds: None,
            };
        }
        if let Some(previous) = changed_from {
            match (previous.as_str(), status) {
                // Counted for the black box's rows instead (see OutputRow::congested_times).
                ("forwarding", "congested") => {
                    self.congested_times.fetch_add(1, Ordering::Relaxed);
                }
                ("congested", "forwarding") => {}
                _ => diagnostics::event(
                    "output_status",
                    format!("{}: {previous} -> {status}", self.id),
                ),
            }
        }
    }

    fn set_uplink_short(&self, short: bool) {
        if self.uplink_short.swap(short, Ordering::Relaxed) != short {
            let kind = if short { "uplink_short" } else { "uplink_ok" };
            diagnostics::event(kind, self.id.clone());
        }
    }

    /// Without a connection there is no upload to judge: the warning goes, but the upload was
    /// never seen to recover, so no uplink_ok (the rows show the flag ending).
    fn clear_uplink_short(&self) {
        self.uplink_short.store(false, Ordering::Relaxed);
    }

    fn set_reconnecting(&self, failure: Failure, delay: Duration) {
        // The reason codes and details are fixed names (librtmp2's ErrorCode), never a URL or key.
        diagnostics::event(
            "output_failed",
            format!(
                "{}: {} {} (retry in {} s)",
                self.id,
                failure.reason,
                failure.detail,
                delay.as_secs()
            ),
        );
        if let Ok(mut current) = self.state.write() {
            *current = OutputState {
                status: "reconnecting".to_owned(),
                failure: Some(failure),
                retry_in_seconds: (!delay.is_zero()).then_some(delay.as_secs()),
            };
        }
    }

    fn snapshot(&self) -> OutputSnapshot {
        let state = self
            .state
            .read()
            .map(|value| value.clone())
            .unwrap_or_default();
        OutputSnapshot {
            id: self.id.clone(),
            status: state.status,
            reason: state
                .failure
                .as_ref()
                .map(|failure| failure.reason.to_owned()),
            reason_detail: state
                .failure
                .map(|failure| failure.detail)
                .filter(|detail| !detail.is_empty()),
            retry_in_seconds: state.retry_in_seconds,
            outbound_bytes: self.outbound_bytes.load(Ordering::Relaxed),
            dropped_frames: self.dropped_frames.load(Ordering::Relaxed),
            reconnect_attempts: self.reconnect_attempts.load(Ordering::Relaxed),
            secure: self.secure,
            send_delay_ms: self.send_delay_ms.load(Ordering::Relaxed),
            max_send_delay_ms: self.max_send_delay_ms.load(Ordering::Relaxed),
            uplink_short: self.uplink_short.load(Ordering::Relaxed),
        }
    }
}

/// A frame for a platform output, tagged with the source it belongs to, so a source change is
/// noticed in order even when the queue overflowed. Every output shares the same payload.
#[derive(Clone)]
struct OutboundFrame {
    source: u64,
    /// Where the frame stands among everything offered to the outputs (see [Output::lose]).
    sequence: u64,
    frame_type: FrameType,
    timestamp: u32,
    payload: Arc<[u8]>,
    /// When the frame reached the relay: from DJI Fly (before any lock in the callback) or from
    /// the phone's microphone. Not when the output thread dequeued it.
    arrived: Instant,
}

struct RuntimeControl {
    stop: Arc<AtomicBool>,
    server_thread: JoinHandle<()>,
}

/// A running platform output. Outputs come and go while the ingest keeps the drone connected.
struct OutputHandle {
    output: Arc<Output>,
    sender: SyncSender<OutboundFrame>,
    stop: Arc<AtomicBool>,
    thread: JoinHandle<()>,
}

static CONTROL: OnceLock<Mutex<Option<RuntimeControl>>> = OnceLock::new();
static OUTPUTS: OnceLock<RwLock<Vec<OutputHandle>>> = OnceLock::new();
/// Codec headers and metadata of the current source, so an output attached mid-stream can
/// start with them instead of waiting for a source restart.
static SOURCE_BOOTSTRAP: OnceLock<Mutex<MediaBootstrap>> = OnceLock::new();
static SNAPSHOT: OnceLock<RwLock<RelaySnapshot>> = OnceLock::new();
static INGEST_HEALTH: OnceLock<Mutex<IngestHealth>> = OnceLock::new();
static VIDEO_FRAMES: AtomicU64 = AtomicU64::new(0);
static AUDIO_FRAMES: AtomicU64 = AtomicU64::new(0);
static REJECTED_PUBLISH_ATTEMPTS: AtomicU64 = AtomicU64::new(0);
/// Grows whenever the source ends or another publisher takes over.
static SOURCE_GENERATION: AtomicU64 = AtomicU64::new(0);
/// Numbers the frames offered to the outputs, from 1, so that an output that lost one can
/// tell which of its queued frames came before the loss.
static OUTBOUND_SEQUENCE: AtomicU64 = AtomicU64::new(0);
static OUTPUT_SERIAL: AtomicU64 = AtomicU64::new(0);
/// Counts the phone's network changes (see `network_changed`).
static NETWORK_EPOCH: AtomicU64 = AtomicU64::new(0);
/// A publisher is sending right now.
static SOURCE_ACTIVE: AtomicBool = AtomicBool::new(false);
/// The connection whose frames are relayed; frames of a connection it replaced are dropped.
static CURRENT_PUBLISHER: AtomicU64 = AtomicU64::new(0);

fn control() -> &'static Mutex<Option<RuntimeControl>> {
    CONTROL.get_or_init(|| Mutex::new(None))
}

fn ingest_health() -> &'static Mutex<IngestHealth> {
    INGEST_HEALTH.get_or_init(|| Mutex::new(IngestHealth::default()))
}

fn outputs() -> &'static RwLock<Vec<OutputHandle>> {
    OUTPUTS.get_or_init(|| RwLock::new(Vec::new()))
}

fn source_bootstrap() -> &'static Mutex<MediaBootstrap> {
    SOURCE_BOOTSTRAP.get_or_init(|| Mutex::new(MediaBootstrap::default()))
}

fn reset_source_bootstrap() {
    if let Ok(mut bootstrap) = source_bootstrap().lock() {
        *bootstrap = MediaBootstrap::default();
    }
}

fn snapshot() -> &'static RwLock<RelaySnapshot> {
    SNAPSHOT.get_or_init(|| RwLock::new(RelaySnapshot::stopped()))
}

fn set_snapshot(value: RelaySnapshot) {
    if let Ok(mut current) = snapshot().write() {
        *current = value;
    }
}

fn apply_output_state(value: &mut RelaySnapshot) {
    value.outputs = outputs()
        .read()
        .map(|handles| {
            handles
                .iter()
                .map(|handle| handle.output.snapshot())
                .collect()
        })
        .unwrap_or_default();
}

fn allow_publish(_conn_id: u64, app: &str, stream_name: &str) -> bool {
    let allowed = app == EXPECTED_APP && (stream_name.is_empty() || stream_name == CAMERA_STREAM);

    if !allowed {
        REJECTED_PUBLISH_ATTEMPTS.fetch_add(1, Ordering::Relaxed);
    }
    allowed
}

fn handle_frame(frame: &Frame) {
    // Before any lock below, so waiting for one does not count as the frame's travel to us.
    let arrived = Instant::now();
    // A connection that was taken over (see run_server) may still deliver a late frame; the
    // first frame of a new publisher starts a new source for the preview and the output.
    let publisher = frame.publisher_conn_id;
    let current = CURRENT_PUBLISHER.load(Ordering::Relaxed);
    if publisher < current {
        return;
    }
    if publisher != current {
        if current != 0 {
            reset_source();
        }
        CURRENT_PUBLISHER.store(publisher, Ordering::Relaxed);
        if let Ok(mut health) = ingest_health().lock() {
            health.source_started(Instant::now());
        }
    }

    // None for a frame the outputs cannot take (too large, or no data).
    let payload: Option<&[u8]> = if frame.size as usize > MAX_QUEUED_FRAME_BYTES
        || (frame.size > 0 && frame.data.is_null())
    {
        None
    } else if frame.size == 0 {
        Some(&[])
    } else {
        // librtmp2 guarantees Frame.data remains valid for the duration of this callback.
        Some(unsafe { std::slice::from_raw_parts(frame.data, frame.size as usize) })
    };

    match frame.frame_type {
        FrameType::Video => {
            VIDEO_FRAMES.fetch_add(1, Ordering::Relaxed);
            if let Ok(mut health) = ingest_health().lock() {
                let keyframe = payload.is_some_and(is_video_keyframe);
                health.video_frame(Instant::now(), frame.timestamp, keyframe);
            }
        }
        FrameType::Audio => {
            AUDIO_FRAMES.fetch_add(1, Ordering::Relaxed);
        }
        _ => {}
    }

    let Some(payload) = payload else {
        if let Ok(handles) = outputs().read() {
            let sequence = next_outbound_sequence();
            for handle in handles.iter() {
                handle.output.lose(sequence);
            }
        }
        return;
    };
    let source = SOURCE_GENERATION.load(Ordering::Relaxed);
    match frame.frame_type {
        FrameType::Video => {
            preview::offer(frame.timestamp, payload);
            phone_audio::video_arrived(source, frame.timestamp);
        }
        // The phone's microphone may stand in for DJI Fly's audio.
        FrameType::Audio if !phone_audio::pass_drone_audio(source, frame.timestamp, payload) => {
            return;
        }
        _ => {}
    }
    // Observed before the outputs are read: see attach_destination.
    if let Ok(mut bootstrap) = source_bootstrap().lock() {
        bootstrap.observe(frame.frame_type, payload);
    }

    let Ok(handles) = outputs().read() else {
        return;
    };
    send_to_outputs(
        &handles,
        source,
        frame.frame_type,
        frame.timestamp,
        payload,
        arrived,
    );
}

/// Relays frames the app made itself (the phone's microphone) as part of source `generation`;
/// false when that source has ended meanwhile and the frames were dropped.
pub(crate) fn inject_frames(generation: u64, frames: &[(FrameType, u32, &[u8])]) -> bool {
    // Under the bootstrap lock, as reset_source changes the generation under it: no output can
    // see these frames after the first frame of a newer source.
    let Ok(mut bootstrap) = source_bootstrap().lock() else {
        return false;
    };
    if SOURCE_GENERATION.load(Ordering::Relaxed) != generation {
        return false;
    }
    for &(frame_type, _, payload) in frames {
        bootstrap.observe(frame_type, payload);
    }
    if let Ok(handles) = outputs().read() {
        let arrived = Instant::now();
        for &(frame_type, timestamp, payload) in frames {
            send_to_outputs(
                &handles, generation, frame_type, timestamp, payload, arrived,
            );
        }
    }
    true
}

fn send_to_outputs(
    handles: &[OutputHandle],
    source: u64,
    frame_type: FrameType,
    timestamp: u32,
    payload: &[u8],
    arrived: Instant,
) {
    let recording = recording::is_on();
    if handles.is_empty() && !recording {
        return;
    }
    let shared: Arc<[u8]> = Arc::from(payload);
    let sequence = next_outbound_sequence();
    for handle in handles {
        let message = OutboundFrame {
            source,
            sequence,
            frame_type,
            timestamp,
            payload: Arc::clone(&shared),
            arrived,
        };
        match handle.sender.try_send(message) {
            Ok(()) => {}
            // A slow platform only loses its own frames; the others are unaffected.
            Err(TrySendError::Full(_)) => {
                handle.output.queue_full.fetch_add(1, Ordering::Relaxed);
                handle.output.lose(sequence);
                handle
                    .output
                    .lost_bytes
                    .fetch_add(payload.len() as u64, Ordering::Relaxed);
                let header = match frame_type {
                    FrameType::Audio => is_audio_sequence_header(payload),
                    FrameType::Video => is_video_sequence_header(payload),
                    _ => false,
                };
                if header {
                    handle
                        .output
                        .lose_header(frame_type, source, sequence, Arc::clone(&shared));
                }
            }
            Err(TrySendError::Disconnected(_)) => {}
        }
    }
    if recording {
        recording::offer(OutboundFrame {
            source,
            sequence,
            frame_type,
            timestamp,
            payload: shared,
            arrived,
        });
    }
}

fn next_outbound_sequence() -> u64 {
    OUTBOUND_SEQUENCE.fetch_add(1, Ordering::Relaxed) + 1
}

fn notify_source_ended() {
    CURRENT_PUBLISHER.store(0, Ordering::Relaxed);
    reset_source();
    if let Ok(mut health) = ingest_health().lock() {
        health.source_ended();
    }
}

/// Forgets everything learned from the previous source before a new one can start.
fn reset_source() {
    // Under the bootstrap lock, so attach_destination sees headers and generation together.
    if let Ok(mut bootstrap) = source_bootstrap().lock() {
        SOURCE_GENERATION.fetch_add(1, Ordering::Relaxed);
        *bootstrap = MediaBootstrap::default();
    }
    preview::source_ended();
}

/// Raises the calling thread's scheduling priority; best effort, the default works too.
fn raise_thread_priority(nice: i32) {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    // SAFETY: setpriority only reads its arguments; on Linux, PRIO_PROCESS with 0 means the
    // calling thread.
    unsafe {
        libc::setpriority(libc::PRIO_PROCESS, 0, nice);
    }
    // Apple systems schedule by quality of service; user-interactive is what the display uses.
    #[cfg(target_vendor = "apple")]
    // SAFETY: only changes the calling thread's own QoS class.
    unsafe {
        libc::pthread_set_qos_class_self_np(libc::qos_class_t::QOS_CLASS_USER_INTERACTIVE, 0);
    }
    let _ = nice;
}

/// Whether RTMPS can be verified without a CA file: Apple systems check the chain themselves
/// (see `apple_trust`); elsewhere the app passes its system CAs as a file.
fn platform_trust() -> bool {
    cfg!(target_vendor = "apple")
}

fn build_destination(
    server_url: &str,
    stream_key: &str,
    tls_ca_file: &str,
) -> Result<Destination, String> {
    let server_url = server_url.trim().trim_end_matches('/');
    let (authority_and_app, secure) = if let Some(value) = server_url.strip_prefix("rtmps://") {
        (value, true)
    } else if let Some(value) = server_url.strip_prefix("rtmp://") {
        (value, false)
    } else {
        return Err("invalid_destination_scheme".to_owned());
    };
    let Some((authority, app)) = authority_and_app.split_once('/') else {
        return Err("invalid_destination_path".to_owned());
    };
    if authority.is_empty()
        || app.is_empty()
        || authority.contains('@')
        || server_url.contains(['?', '#'])
        || server_url.chars().any(char::is_whitespace)
    {
        return Err("invalid_destination_server".to_owned());
    }
    if !(4..=512).contains(&stream_key.len())
        || !stream_key.is_ascii()
        || stream_key.bytes().any(|value| {
            value.is_ascii_whitespace() || value.is_ascii_control() || matches!(value, b'/' | b'#')
        })
    {
        return Err("invalid_stream_key".to_owned());
    }
    let tls_ca_file = tls_ca_file.trim();
    if secure && tls_ca_file.is_empty() && !platform_trust() {
        return Err("missing_ca_bundle".to_owned());
    }

    Ok(Destination {
        url: format!("{server_url}/{stream_key}"),
        secure,
        tls_ca_file: (secure && !tls_ca_file.is_empty()).then(|| tls_ca_file.to_owned()),
        delay: OUTPUT_DELAY,
    })
}

pub fn start_server() -> Result<(), String> {
    start_server_on(DEFAULT_BIND_ADDRESS)
}

pub fn start_server_on(bind_address: &str) -> Result<(), String> {
    start_runtime(bind_address, None)
}

pub fn start_bridge(target_server_url: &str, target_stream_key: &str) -> Result<(), String> {
    start_bridge_on_with_tls_ca(
        DEFAULT_BIND_ADDRESS,
        target_server_url,
        target_stream_key,
        "",
    )
}

pub fn start_bridge_with_tls_ca(
    target_server_url: &str,
    target_stream_key: &str,
    tls_ca_file: &str,
) -> Result<(), String> {
    start_bridge_on_with_tls_ca(
        DEFAULT_BIND_ADDRESS,
        target_server_url,
        target_stream_key,
        tls_ca_file,
    )
}

pub fn start_bridge_on(
    bind_address: &str,
    target_server_url: &str,
    target_stream_key: &str,
) -> Result<(), String> {
    start_bridge_on_with_tls_ca(bind_address, target_server_url, target_stream_key, "")
}

pub fn start_bridge_on_with_tls_ca(
    bind_address: &str,
    target_server_url: &str,
    target_stream_key: &str,
    tls_ca_file: &str,
) -> Result<(), String> {
    let destination = build_destination(target_server_url, target_stream_key, tls_ca_file)?;
    start_runtime(bind_address, Some(destination))
}

/// Starts sending the running ingest's stream to one more platform, known by `output_id` (an
/// output with the same id is replaced). The drone stays connected, other platforms are left
/// alone, and a stream that is already arriving goes out from its next keyframe.
pub fn set_destination_with_tls_ca(
    output_id: &str,
    target_server_url: &str,
    target_stream_key: &str,
    tls_ca_file: &str,
) -> Result<(), String> {
    set_destination_with_delay(
        output_id,
        target_server_url,
        target_stream_key,
        tls_ca_file,
        0,
    )
}

/// As [set_destination_with_tls_ca], with the platform's frames held `delay_ms` instead of
/// OUTPUT_DELAY (0 keeps OUTPUT_DELAY; see [output_delay]). Applies to this output only, for
/// as long as it runs.
pub fn set_destination_with_delay(
    output_id: &str,
    target_server_url: &str,
    target_stream_key: &str,
    tls_ca_file: &str,
    delay_ms: u64,
) -> Result<(), String> {
    let mut destination = build_destination(target_server_url, target_stream_key, tls_ca_file)?;
    destination.delay = output_delay(delay_ms);
    attach_destination(output_id, destination)
}

/// Stops sending to one platform; the drone and the other platforms carry on.
pub fn clear_destination(output_id: &str) {
    detach_destination(output_id);
}

/// Stops sending to every platform; the ingest keeps receiving the drone.
pub fn clear_destinations() {
    detach_all_destinations();
}

fn start_runtime(bind_address: &str, destination: Option<Destination>) -> Result<(), String> {
    stop_server();
    diagnostics::start();
    #[cfg(target_vendor = "apple")]
    apple_trust::install();
    {
        let mut control_slot = control()
            .lock()
            .map_err(|_| "state_lock_failed".to_owned())?;
        VIDEO_FRAMES.store(0, Ordering::Relaxed);
        AUDIO_FRAMES.store(0, Ordering::Relaxed);
        REJECTED_PUBLISH_ATTEMPTS.store(0, Ordering::Relaxed);
        if let Ok(mut health) = ingest_health().lock() {
            *health = IngestHealth::default();
        }
        reset_source_bootstrap();

        let stop = Arc::new(AtomicBool::new(false));
        let server_stop = Arc::clone(&stop);
        let bind_address = bind_address.to_owned();
        let server_thread = thread::Builder::new()
            .name("dji-rtmp-ingest".to_owned())
            .spawn(move || run_server(&bind_address, server_stop))
            .map_err(|error| format!("thread_failed: {error}"))?;
        *control_slot = Some(RuntimeControl {
            stop,
            server_thread,
        });
    }
    if let Some(destination) = destination {
        if let Err(error) = attach_destination(BRIDGE_OUTPUT_ID, destination) {
            stop_server();
            return Err(error);
        }
    }
    Ok(())
}

fn attach_destination(output_id: &str, destination: Destination) -> Result<(), String> {
    let receiving = control().lock().is_ok_and(|slot| slot.is_some());
    if !receiving {
        return Err("receiver_not_running".to_owned());
    }
    detach_destination(output_id);

    let secure = destination.secure;
    let delay_ms = destination.delay.as_millis();
    let output = Arc::new(Output::new(output_id, secure));
    let (sender, receiver) = mpsc::sync_channel(OUTBOUND_QUEUE_CAPACITY);
    let stop = Arc::new(AtomicBool::new(false));
    // handle_frame records a frame in the bootstrap before it reads the outputs, so taking the
    // snapshot and adding the output under the bootstrap lock puts every frame in the
    // snapshot, in the channel, or in both.
    let bootstrap = source_bootstrap()
        .lock()
        .map_err(|_| "state_lock_failed".to_owned())?;
    let snapshot = bootstrap.clone();
    let source = SOURCE_GENERATION.load(Ordering::Relaxed);
    let thread = {
        let output = Arc::clone(&output);
        let stop = Arc::clone(&stop);
        thread::Builder::new()
            .name("dji-rtmp-output".to_owned())
            .spawn(move || run_outbound(output, destination, receiver, stop, snapshot, source))
            .map_err(|error| format!("thread_failed: {error}"))?
    };
    outputs()
        .write()
        .map_err(|_| "state_lock_failed".to_owned())?
        .push(OutputHandle {
            output,
            sender,
            stop,
            thread,
        });
    drop(bootstrap);
    let transport = if secure { "rtmps" } else { "rtmp" };
    diagnostics::event(
        "output_added",
        format!("{output_id} ({transport}, delay {delay_ms} ms)"),
    );
    Ok(())
}

fn detach_destination(output_id: &str) {
    let removed = outputs().write().ok().and_then(|mut handles| {
        let index = handles
            .iter()
            .position(|handle| handle.output.id == output_id)?;
        Some(handles.remove(index))
    });
    if let Some(handle) = removed {
        stop_output(handle);
        diagnostics::event("output_removed", output_id.to_owned());
    }
}

fn detach_all_destinations() {
    let removed = outputs()
        .write()
        .map(|mut handles| std::mem::take(&mut *handles))
        .unwrap_or_default();
    // Stopped together, so ending several platforms takes one flush, not one each.
    for handle in &removed {
        handle.stop.store(true, Ordering::Release);
    }
    for handle in removed {
        let output_id = handle.output.id.clone();
        stop_output(handle);
        diagnostics::event("output_removed", output_id);
    }
}

/// Dropping the sender and raising the stop flag ends the thread, which flushes and closes.
fn stop_output(handle: OutputHandle) {
    let OutputHandle {
        sender,
        stop,
        thread,
        ..
    } = handle;
    drop(sender);
    stop.store(true, Ordering::Release);
    let _ = thread.join();
}

/// Turns the relay's running counters into the black box's rows, one per ROW_INTERVAL.
struct BlackBoxSampler {
    next_row_at: Instant,
    last_row_at: Instant,
    received_bytes: u64,
    audio_frames: u64,
    microphone: bool,
    /// Per output (by serial): its sent payload bytes, skipped frames and congested times at
    /// the last row.
    outputs: HashMap<u64, (u64, diagnostics::Drops, u64)>,
}

impl BlackBoxSampler {
    fn new(now: Instant) -> Self {
        Self {
            next_row_at: now + diagnostics::ROW_INTERVAL,
            last_row_at: now,
            received_bytes: 0,
            audio_frames: AUDIO_FRAMES.load(Ordering::Relaxed),
            microphone: false,
            outputs: HashMap::new(),
        }
    }

    /// Writes a row when one is due; `received_bytes` is the current publisher's total.
    fn sample(&mut self, now: Instant, received_bytes: u64) {
        if now < self.next_row_at {
            return;
        }
        let seconds = now
            .saturating_duration_since(self.last_row_at)
            .as_secs_f64()
            .max(0.001);
        self.next_row_at = now + diagnostics::ROW_INTERVAL;
        self.last_row_at = now;
        let kbps = |bytes: u64| (bytes as f64 * 8.0 / seconds / 1000.0).round() as u32;

        // A new publisher (DJI Fly reconnecting) counts from zero again.
        let input_bytes = received_bytes
            .checked_sub(self.received_bytes)
            .unwrap_or(received_bytes);
        self.received_bytes = received_bytes;
        let audio_frames = AUDIO_FRAMES.load(Ordering::Relaxed);
        let audio_delta = audio_frames.saturating_sub(self.audio_frames);
        self.audio_frames = audio_frames;
        let input = ingest_health()
            .lock()
            .map(|mut health| health.take_window(now))
            .unwrap_or_default();
        let microphone = phone_audio::is_on();
        if microphone != self.microphone {
            let kind = if microphone { "mic_on" } else { "mic_off" };
            diagnostics::event(kind, String::new());
            self.microphone = microphone;
        }

        let mut rows = Vec::new();
        let mut seen = HashMap::new();
        if let Ok(handles) = outputs().read() {
            for handle in handles.iter() {
                let output = &handle.output;
                let snapshot = output.snapshot();
                let drops = output.drop_counts();
                let congested_times = output.congested_times.load(Ordering::Relaxed);
                let (previous_bytes, previous_drops, previous_congested) = self
                    .outputs
                    .get(&output.serial)
                    .copied()
                    .unwrap_or_default();
                rows.push(diagnostics::OutputRow {
                    id: output.id.clone(),
                    status: snapshot.status,
                    sent_kbps: kbps(snapshot.outbound_bytes.saturating_sub(previous_bytes)),
                    unsent_kb: u32::try_from(output.unsent_bytes.load(Ordering::Relaxed) / 1024)
                        .unwrap_or(u32::MAX),
                    send_delay_ms: snapshot.send_delay_ms,
                    drops: drops.since(&previous_drops),
                    reconnects: snapshot.reconnect_attempts,
                    congested_times: u32::try_from(
                        congested_times.saturating_sub(previous_congested),
                    )
                    .unwrap_or(u32::MAX),
                    uplink_short: snapshot.uplink_short,
                });
                seen.insert(
                    output.serial,
                    (snapshot.outbound_bytes, drops, congested_times),
                );
            }
        }
        // Outputs that ended are forgotten; one added again, even under the same id, starts over.
        self.outputs = seen;

        diagnostics::row(diagnostics::Row {
            t: 0,
            input_kbps: kbps(input_bytes),
            video_frames: input.video_frames,
            audio_frames: u32::try_from(audio_delta).unwrap_or(u32::MAX),
            longest_video_gap_ms: u32::try_from(input.longest_gap.as_millis()).unwrap_or(u32::MAX),
            keyframe_intervals_ms: input.keyframe_intervals_ms,
            last_video_ts: input.last_video.map(|(timestamp, _)| timestamp),
            last_video_at: input
                .last_video
                .map(|(_, arrived)| diagnostics::elapsed_ms(arrived)),
            mic: microphone,
            outputs: rows,
        });
    }
}

fn run_server(bind_address: &str, stop: Arc<AtomicBool>) {
    raise_thread_priority(INGEST_THREAD_NICE);
    let config = ServerConfig {
        max_connections: 4,
        chunk_size: 4096,
        tls_enabled: 0,
        tls_cert_file: ptr::null(),
        tls_key_file: ptr::null(),
        tls_ca_file: ptr::null(),
        tls_insecure: 0,
        max_pending_tls_per_addr: 0,
        max_connections_per_addr: 2,
    };

    let mut server = match Server::new(config) {
        Ok(server) => server,
        Err(error) => {
            set_ingest_error("server_create_failed", error.to_string());
            return;
        }
    };
    server.on_publish_cb = Some(allow_publish);
    // DJI Fly sends releaseStream before publish; allowing it on the drone route lets a
    // reconnect take over from its own stale connection instead of waiting for it to time out.
    server.on_release_stream_cb = Some(allow_publish);
    server.on_frame_cb = Some(handle_frame);

    if let Err(error) = server.listen(bind_address) {
        set_ingest_error("listen_failed", format!("{bind_address}: {error}"));
        return;
    }

    let mut initial = RelaySnapshot {
        status: "listening".to_owned(),
        ..RelaySnapshot::stopped()
    };
    apply_output_state(&mut initial);
    set_snapshot(initial);

    let mut previous_bytes = 0u64;
    let mut previous_sample = Instant::now();
    let mut bitrate_kbps = 0.0;
    let mut source_was_publishing = false;
    let mut next_snapshot_at = Instant::now();
    let mut black_box = BlackBoxSampler::new(Instant::now());
    let mut fps = InputRate::new(Instant::now());
    let mut takeovers = TakeoverWatch::default();

    while !stop.load(Ordering::Acquire) {
        if let Err(error) = server.poll(25) {
            set_ingest_error("receiver_failed", error.to_string());
            server.stop();
            return;
        }

        // The newest publisher wins; one it replaced is closed so two never interleave.
        let newest = server
            .connections
            .iter()
            .filter(|connection| is_publishing(connection))
            .map(|connection| connection.conn_id)
            .max();
        if let Some(newest) = newest {
            for connection in server.connections.iter_mut() {
                if connection.conn_id != newest && is_publishing(connection) {
                    connection.disconnect_transport();
                }
            }
        }
        let publisher = newest.and_then(|id| {
            server
                .connections
                .iter()
                .find(|connection| connection.conn_id == id)
        });
        let source_is_publishing = publisher.is_some();
        if source_was_publishing && !source_is_publishing {
            notify_source_ended();
        }
        source_was_publishing = source_is_publishing;
        SOURCE_ACTIVE.store(source_is_publishing, Ordering::Relaxed);

        let now = Instant::now();
        if let Some(connection) = publisher {
            if takeovers.watch(
                now,
                connection.conn_id,
                &connection.remote_addr,
                connection.media_bytes_received,
            ) {
                // Never the addresses: the report is meant to be shared.
                diagnostics::event("source_takeover", format!("#{}", takeovers.count));
            }
        }
        if now < next_snapshot_at {
            continue;
        }
        next_snapshot_at = now + SNAPSHOT_INTERVAL;

        let received_bytes = publisher
            .map(|connection| connection.media_bytes_received)
            .unwrap_or(0);
        black_box.sample(now, received_bytes);
        let elapsed = now.duration_since(previous_sample).as_secs_f64();
        if elapsed >= 0.5 {
            bitrate_kbps = if received_bytes >= previous_bytes {
                (received_bytes - previous_bytes) as f64 * 8.0 / elapsed / 1000.0
            } else {
                0.0
            };
            previous_bytes = received_bytes;
            previous_sample = now;
        }

        let (status, remote_address, video_codec, audio_codec) = if let Some(connection) = publisher
        {
            (
                "publishing",
                Some(connection.remote_addr.clone()),
                connection.detected_video_codec.clone(),
                connection.detected_audio_codec.clone(),
            )
        } else if let Some(connection) = server.connections.first() {
            (
                "connected",
                Some(connection.remote_addr.clone()),
                None,
                None,
            )
        } else {
            bitrate_kbps = 0.0;
            previous_bytes = 0;
            ("listening", None, None, None)
        };

        let (input_fps, audio_flowing) = fps.sample(now, source_is_publishing);
        let mut next = RelaySnapshot {
            status: status.to_owned(),
            remote_address,
            received_bytes,
            bitrate_kbps,
            video_codec,
            audio_codec,
            video_frames: VIDEO_FRAMES.load(Ordering::Relaxed),
            audio_frames: AUDIO_FRAMES.load(Ordering::Relaxed),
            rejected_publish_attempts: REJECTED_PUBLISH_ATTEMPTS.load(Ordering::Relaxed),
            phone_audio: phone_audio::is_on(),
            phone_audio_frames: phone_audio::frames_sent(),
            input_fps,
            source_takeovers: takeovers.count,
            ..RelaySnapshot::stopped()
        };
        if let Ok(mut health) = ingest_health().lock() {
            if audio_flowing {
                next.video_paused_ms = health.last_video_at.map_or(0, |last| {
                    u64::try_from(now.saturating_duration_since(last).as_millis())
                        .unwrap_or(u64::MAX)
                });
            }
            next.stalls = health.stalls;
            next.longest_stall_ms =
                u64::try_from(health.longest_stall.as_millis()).unwrap_or(u64::MAX);
            next.source_reconnects = health.source_reconnects();
            next.recent_interruptions = health.recent_interruptions(now);
        }
        apply_output_state(&mut next);
        set_snapshot(next);
    }

    if source_was_publishing {
        notify_source_ended();
    }
    SOURCE_ACTIVE.store(false, Ordering::Relaxed);
    server.stop();
    let mut final_snapshot = current_snapshot();
    final_snapshot.status = "stopped".to_owned();
    final_snapshot.bitrate_kbps = 0.0;
    final_snapshot.remote_address = None;
    apply_output_state(&mut final_snapshot);
    set_snapshot(final_snapshot);
}

/// Notices another device replacing the one that sends the picture. DJI Fly reconnecting from the
/// same device is no takeover, nor is the app's own test video, nor a device that comes after the
/// first one stopped sending (it may be the same one with a new address).
#[derive(Default)]
struct TakeoverWatch {
    count: u64,
    last: Option<LastPublisher>,
}

struct LastPublisher {
    conn_id: u64,
    ip: String,
    media_bytes: u64,
    /// When its media last grew; until then the connection's start.
    sent_at: Instant,
}

impl TakeoverWatch {
    /// Called with the current publisher; true when it just took over from another device.
    fn watch(&mut self, now: Instant, conn_id: u64, remote_addr: &str, media_bytes: u64) -> bool {
        if let Some(last) = self.last.as_mut().filter(|last| last.conn_id == conn_id) {
            if media_bytes != last.media_bytes {
                last.media_bytes = media_bytes;
                last.sent_at = now;
            }
            return false;
        }
        let address = remote_addr.parse::<std::net::SocketAddr>().ok();
        let ip = address.map_or_else(|| remote_addr.to_owned(), |value| value.ip().to_string());
        let local = |ip: &str| {
            ip.parse::<std::net::IpAddr>()
                .is_ok_and(|value| value.is_loopback())
        };
        let taken = self.last.as_ref().is_some_and(|last| {
            last.media_bytes > 0
                && last.ip != ip
                && !local(&last.ip)
                && !local(&ip)
                && now.saturating_duration_since(last.sent_at) < TAKEOVER_WINDOW
        });
        self.last = Some(LastPublisher {
            conn_id,
            ip,
            media_bytes,
            sent_at: now,
        });
        self.count += u64::from(taken);
        taken
    }
}

/// The input's video frame rate, and whether its audio is still coming, from the frame counters.
struct InputRate {
    since: Instant,
    video_frames: u64,
    fps: f64,
    audio_frames: u64,
    last_audio_at: Option<Instant>,
}

impl InputRate {
    fn new(now: Instant) -> Self {
        Self {
            since: now,
            video_frames: VIDEO_FRAMES.load(Ordering::Relaxed),
            fps: 0.0,
            audio_frames: AUDIO_FRAMES.load(Ordering::Relaxed),
            last_audio_at: None,
        }
    }

    /// (video frames per second, audio arrived within AUDIO_HOLD) at `now`. The hold keeps
    /// one quiet sample of bursty audio from ending a video pause.
    fn sample(&mut self, now: Instant, publishing: bool) -> (f64, bool) {
        let audio_frames = AUDIO_FRAMES.load(Ordering::Relaxed);
        if audio_frames > self.audio_frames {
            self.last_audio_at = Some(now);
        }
        self.audio_frames = audio_frames;
        let audio_flowing = publishing
            && self
                .last_audio_at
                .is_some_and(|at| now.saturating_duration_since(at) <= AUDIO_HOLD);
        let elapsed = now.saturating_duration_since(self.since);
        if !publishing {
            *self = Self::new(now);
        } else if elapsed >= FPS_INTERVAL {
            let video_frames = VIDEO_FRAMES.load(Ordering::Relaxed);
            self.fps =
                video_frames.saturating_sub(self.video_frames) as f64 / elapsed.as_secs_f64();
            self.video_frames = video_frames;
            self.since = now;
        }
        (self.fps, audio_flowing)
    }
}

#[derive(Clone, Default)]
struct MediaBootstrap {
    script: Option<Vec<u8>>,
    metadata: Option<Vec<u8>>,
    video_sequence: Option<Vec<u8>>,
    audio_sequence: Option<Vec<u8>>,
    video_seen: bool,
}

impl MediaBootstrap {
    fn observe(&mut self, frame_type: FrameType, payload: &[u8]) {
        match frame_type {
            FrameType::Script => self.script = Some(payload.to_vec()),
            FrameType::Metadata => self.metadata = Some(payload.to_vec()),
            FrameType::Video => {
                self.video_seen = true;
                if is_video_sequence_header(payload) {
                    self.video_sequence = Some(payload.to_vec());
                }
            }
            FrameType::Audio if is_audio_sequence_header(payload) => {
                self.audio_sequence = Some(payload.to_vec());
            }
            FrameType::Audio => {}
        }
    }

    fn send_to(&self, client: &mut Client) -> Result<u64, Failure> {
        let frames = [
            (FrameType::Script, self.script.as_deref()),
            (FrameType::Metadata, self.metadata.as_deref()),
            (FrameType::Video, self.video_sequence.as_deref()),
            (FrameType::Audio, self.audio_sequence.as_deref()),
        ];
        Self::send_frames(client, &frames, 0)
    }

    /// A new source on a running connection: its metadata and codec headers at `timestamp`.
    fn send_codec_headers(&self, client: &mut Client, timestamp: u32) -> Result<u64, Failure> {
        let frames = [
            (FrameType::Metadata, self.metadata.as_deref()),
            (FrameType::Video, self.video_sequence.as_deref()),
            (FrameType::Audio, self.audio_sequence.as_deref()),
        ];
        Self::send_frames(client, &frames, timestamp)
    }

    fn send_frames(
        client: &mut Client,
        frames: &[(FrameType, Option<&[u8]>)],
        timestamp: u32,
    ) -> Result<u64, Failure> {
        let mut sent_bytes = 0u64;
        for &(frame_type, payload) in frames {
            if let Some(payload) = payload {
                send_output_frame(client, frame_type, timestamp, payload)?;
                sent_bytes = sent_bytes.saturating_add(payload.len() as u64);
            }
        }
        Ok(sent_bytes)
    }
}

fn is_publishing(connection: &librtmp2::session::conn::Conn) -> bool {
    connection
        .current_stream
        .as_ref()
        .is_some_and(|stream| stream.is_publishing)
}

fn is_video_sequence_header(payload: &[u8]) -> bool {
    payload.len() >= 2 && payload[1] == 0
}

fn is_video_keyframe(payload: &[u8]) -> bool {
    payload.first().is_some_and(|value| value >> 4 == 1) && !is_video_sequence_header(payload)
}

fn is_audio_sequence_header(payload: &[u8]) -> bool {
    payload.len() >= 2 && payload[0] >> 4 == 10 && payload[1] == 0
}

fn output_retry_delay(consecutive_failures: u32) -> Duration {
    let exponent = consecutive_failures.saturating_sub(1).min(4);
    Duration::from_secs(1u64 << exponent).min(OUTPUT_RETRY_MAX_DELAY)
}

/// How long one connection attempt's steps took, for the black box.
#[derive(Default)]
struct ConnectTimes {
    connect: Duration,
    /// None when the attempt did not get as far as publishing.
    publish: Option<Duration>,
}

/// The black box's line for one connection attempt of output `id`: its number in a row of
/// attempts, whether it worked, how long it took, and how many frames the full queue lost
/// meanwhile (the output thread waits for the platform while connecting).
fn connect_event(id: &str, attempt: u32, ok: bool, times: &ConnectTimes, lost: u64) -> String {
    let publish = times
        .publish
        .map_or_else(|| "-".to_owned(), |publish| publish.as_millis().to_string());
    format!(
        "{id}: attempt {attempt} {}, connect {} ms, publish {publish} ms, queue lost {lost}",
        if ok { "ok" } else { "failed" },
        times.connect.as_millis(),
    )
}

fn connect_output(destination: &Destination, times: &mut ConnectTimes) -> Result<Client, Failure> {
    let mut client = Client::new();
    client
        .set_chunk_size(OUTPUT_CHUNK_SIZE)
        .map_err(|error| Failure::new("connect_failed", error))?;
    client.set_connect_timeout(OUTPUT_CONNECT_TIMEOUT);
    if destination.secure {
        client.set_tls_client_config(destination.tls_ca_file.clone(), false);
    }
    let started = Instant::now();
    let connected = client.connect(&destination.url);
    times.connect = started.elapsed();
    connected.map_err(|error| {
        let reason = if destination.secure {
            "tls_or_network"
        } else {
            "connect_failed"
        };
        Failure::new(reason, error)
    })?;
    // The platform checks the key before it answers publish, which can take longer than connecting.
    client.set_connect_timeout(OUTPUT_PUBLISH_TIMEOUT);
    let started = Instant::now();
    let published = client.publish();
    times.publish = Some(started.elapsed());
    published.map_err(|error| Failure::new("publish_rejected", error))?;
    Ok(client)
}

fn send_output_frame(
    client: &mut Client,
    frame_type: FrameType,
    timestamp: u32,
    payload: &[u8],
) -> Result<(), Failure> {
    client
        .send_frame_payload(frame_type, timestamp, payload)
        .and_then(|()| client.poll(0))
        .map_err(|error| Failure::new("send_failed", error))
}

/// Writes what is queued for the platform, reads what it sent, and notices a connection that
/// died or stopped taking data.
fn service_output(
    output: &Output,
    client: &mut Client,
    stall: &mut StallWatch,
) -> Result<(), Failure> {
    client
        .poll(0)
        .map_err(|error| Failure::new("network", error))?;
    let unsent = unsent_output_bytes(client);
    output.unsent_bytes.store(unsent as u64, Ordering::Relaxed);
    if stall.stalled(unsent, Instant::now()) {
        return Err(Failure::new("stalled", ""));
    }
    Ok(())
}

/// After the phone's network changed, an output that could not reach its platform tries again
/// at once with its backoff started over (it still shows as reconnecting); true if it does. A
/// connected output keeps its connection, as the change may not concern it, but is watched more
/// closely for a while (see [StallWatch::network_changed]).
fn retry_after_network_change(
    connected: bool,
    consecutive_failures: &mut u32,
    next_retry_at: &mut Instant,
    now: Instant,
) -> bool {
    if connected || *consecutive_failures == 0 {
        return false;
    }
    *consecutive_failures = 1;
    *next_retry_at = (*next_retry_at).min(now);
    true
}

/**
 * The phone joined another network or got its connection back (the app reports it): platforms
 * that could not be reached are tried at once instead of after up to OUTPUT_RETRY_MAX_DELAY,
 * and a connection the change broke is noticed sooner.
 */
pub fn network_changed() {
    NETWORK_EPOCH.fetch_add(1, Ordering::AcqRel);
    diagnostics::event("network_changed", String::new());
}

/// Counts a failed connection attempt, shows why, and returns when to try again.
fn schedule_retry(output: &Output, consecutive_failures: &mut u32, error: Failure) -> Instant {
    *consecutive_failures = consecutive_failures.saturating_add(1);
    output.reconnect_attempts.fetch_add(1, Ordering::Relaxed);
    let delay = output_retry_delay(*consecutive_failures);
    output.set_reconnecting(error, delay);
    Instant::now() + delay
}

/// When to replace a connection that was up at `since` and just broke. The frames after the
/// break are still held (see [Pacer]), so one that had been working is replaced at once: every
/// second of waiting would be a second without a picture for the viewers.
fn replace_connection(
    output: &Output,
    consecutive_failures: &mut u32,
    since: Instant,
    error: Failure,
) -> Instant {
    if since.elapsed() < QUICK_RETRY_AFTER {
        return schedule_retry(output, consecutive_failures, error);
    }
    *consecutive_failures = 1;
    output.reconnect_attempts.fetch_add(1, Ordering::Relaxed);
    output.set_reconnecting(error, Duration::ZERO);
    Instant::now()
}

/// Whether congestion keeps this frame from the platform, with `unsent` bytes not yet delivered
/// against `limit`. Video waits for a keyframe that finds the uplink caught up; audio goes on
/// unless the uplink is far behind. Codec headers always go: without one the platform cannot
/// decode what follows, and the phone's microphone sends its AAC header only once.
fn congestion_drop(
    frame_type: FrameType,
    payload: &[u8],
    skipping_video: &mut bool,
    unsent: usize,
    limit: usize,
) -> bool {
    match frame_type {
        FrameType::Video if is_video_sequence_header(payload) => false,
        FrameType::Video if *skipping_video => {
            if is_video_keyframe(payload) && unsent < limit {
                *skipping_video = false;
                false
            } else {
                true
            }
        }
        FrameType::Video if unsent > limit => {
            *skipping_video = true;
            true
        }
        FrameType::Audio if is_audio_sequence_header(payload) => false,
        FrameType::Audio => unsent > limit.saturating_mul(2),
        _ => false,
    }
}

/// Estimates the stream's byte rate from what the source sends, to size the congestion limit.
struct RateMeter {
    window_start: Instant,
    window_bytes: usize,
    bytes_per_second: f64,
}

impl RateMeter {
    fn new() -> Self {
        Self {
            window_start: Instant::now(),
            window_bytes: 0,
            bytes_per_second: 0.0,
        }
    }

    fn add(&mut self, bytes: usize) {
        self.window_bytes += bytes;
        let elapsed = self.window_start.elapsed().as_secs_f64();
        if elapsed >= 1.0 {
            let rate = self.window_bytes as f64 / elapsed;
            self.bytes_per_second = if self.bytes_per_second == 0.0 {
                rate
            } else {
                0.7 * self.bytes_per_second + 0.3 * rate
            };
            self.window_start = Instant::now();
            self.window_bytes = 0;
        }
    }

    fn congestion_limit(&self) -> usize {
        ((self.bytes_per_second * CONGESTION_SECONDS) as usize).max(MIN_CONGESTION_BYTES)
    }
}

/// Seconds of one output that the upload warning looks at.
const UPLINK_WINDOW: usize = 10;
/// Of those, at least this many skipped frames for congestion...
const UPLINK_CONGESTED_SECONDS: usize = 6;
/// ...while less than this share of what came in went out: the upload is short.
const UPLINK_SENT_SHARE: f64 = 0.8;

/// One second of an output, for UplinkWatch.
#[derive(Clone, Copy, Default)]
struct UplinkSecond {
    congested: bool,
    offered: u64,
    sent: u64,
}

/// Whether a platform's upload keeps up with DJI Fly, judged over the last UPLINK_WINDOW
/// seconds instead of the moment, so the app's warning neither flickers on a link that
/// recovers now and then nor stays silent on one that keeps falling behind. Short once most
/// of the window was congested and much less went out than came in; fine again after a
/// window without congestion.
struct UplinkWatch {
    second_started: Instant,
    current: UplinkSecond,
    seconds: VecDeque<UplinkSecond>,
    short: bool,
}

impl UplinkWatch {
    fn new(now: Instant) -> Self {
        Self {
            second_started: now,
            current: UplinkSecond::default(),
            seconds: VecDeque::with_capacity(UPLINK_WINDOW + 1),
            short: false,
        }
    }

    /// A frame of `bytes` reached the output, sent or not.
    fn offered(&mut self, bytes: usize) {
        self.current.offered = self.current.offered.saturating_add(bytes as u64);
    }

    fn sent(&mut self, bytes: u64) {
        self.current.sent = self.current.sent.saturating_add(bytes);
    }

    fn congested(&mut self) {
        self.current.congested = true;
    }

    /// Closes the second when it is over; the new verdict when it changed.
    fn tick(&mut self, now: Instant) -> Option<bool> {
        if now.saturating_duration_since(self.second_started) < Duration::from_secs(1) {
            return None;
        }
        self.second_started = now;
        self.seconds.push_back(std::mem::take(&mut self.current));
        if self.seconds.len() > UPLINK_WINDOW {
            self.seconds.pop_front();
        }
        if self.seconds.len() < UPLINK_WINDOW {
            return None;
        }
        let congested = self
            .seconds
            .iter()
            .filter(|second| second.congested)
            .count();
        let short = if self.short {
            congested > 0
        } else {
            let offered: u64 = self.seconds.iter().map(|second| second.offered).sum();
            let sent: u64 = self.seconds.iter().map(|second| second.sent).sum();
            congested >= UPLINK_CONGESTED_SECONDS
                && (sent as f64) < offered as f64 * UPLINK_SENT_SHARE
        };
        (short != self.short).then(|| {
            self.short = short;
            short
        })
    }
}

/// Bytes the output has not delivered yet: its own buffer plus the TCP send queue.
fn unsent_output_bytes(client: &Client) -> usize {
    #[allow(unused_mut)]
    let mut unsent = client.send_buffer.available();
    #[cfg(any(target_os = "android", target_os = "linux"))]
    if client.client_fd >= 0 {
        let mut queued: libc::c_int = 0;
        // SAFETY: TIOCOUTQ (SIOCOUTQ) writes one int: the bytes of the socket's send queue
        // that the peer has not acknowledged yet.
        let result = unsafe { libc::ioctl(client.client_fd, libc::TIOCOUTQ, &mut queued) };
        if result == 0 && queued > 0 {
            unsent += queued as usize;
        }
    }
    #[cfg(target_vendor = "apple")]
    if client.client_fd >= 0 {
        let mut queued: libc::c_int = 0;
        let mut length = std::mem::size_of::<libc::c_int>() as libc::socklen_t;
        // SAFETY: SO_NWRITE writes one int: the bytes in the socket's send buffer, sent or not,
        // that the peer has not acknowledged yet.
        let result = unsafe {
            libc::getsockopt(
                client.client_fd,
                libc::SOL_SOCKET,
                libc::SO_NWRITE,
                (&mut queued as *mut libc::c_int).cast(),
                &mut length,
            )
        };
        if result == 0 && queued > 0 {
            unsent += queued as usize;
        }
    }
    unsent
}

/// Notices a platform that stopped taking data: a slow uplink still drains now and then, a
/// dead connection never does.
#[derive(Default)]
struct StallWatch {
    last_unsent: usize,
    since: Option<Instant>,
    /// When the phone's network last changed during this connection.
    network_changed: Option<Instant>,
}

impl StallWatch {
    /// The phone's network changed under this connection: for a while, less silence is enough.
    fn network_changed(&mut self, now: Instant) {
        self.network_changed = Some(now);
    }

    fn stalled(&mut self, unsent: usize, now: Instant) -> bool {
        if unsent == 0 || unsent < self.last_unsent {
            self.since = None;
        } else if self.since.is_none() {
            self.since = Some(now);
        }
        self.last_unsent = unsent;
        let Some(since) = self.since else {
            return false;
        };
        if now.duration_since(since) >= OUTPUT_STALL_TIMEOUT {
            return true;
        }
        // Counted from the change at the earliest: what came before says nothing about it.
        self.network_changed.is_some_and(|changed| {
            now.duration_since(changed) < NETWORK_CHANGE_WINDOW
                && now.duration_since(since.max(changed)) >= NETWORK_CHANGE_STALL_TIMEOUT
        })
    }
}

/// Output timestamps continue across source changes, so the platform sees one timeline.
struct OutputClock {
    /// Source timestamp that maps to `origin`.
    base: Option<u32>,
    origin: u32,
    last: u32,
}

impl OutputClock {
    fn new() -> Self {
        Self {
            base: None,
            origin: 0,
            last: 0,
        }
    }

    /// Starts a fresh platform session at zero.
    fn restart(&mut self) {
        *self = Self::new();
    }

    /// Continues after `gap` without a source, starting at a new source timestamp.
    fn resume(&mut self, source_timestamp: u32, gap: Duration) {
        let gap_ms = u32::try_from(gap.as_millis()).unwrap_or(u32::MAX).max(1);
        self.origin = self.last.wrapping_add(gap_ms);
        self.base = Some(source_timestamp);
    }

    /// The platform timestamp of a source timestamp, or None for a frame older than the start.
    fn map(&mut self, source_timestamp: u32) -> Option<u32> {
        let base = *self.base.get_or_insert(source_timestamp);
        let delta = source_timestamp.wrapping_sub(base) as i32;
        if delta < 0 {
            return None;
        }
        let output = self.origin.wrapping_add(delta as u32);
        if output.wrapping_sub(self.last) as i32 > 0 || self.last == 0 {
            self.last = output;
        }
        Some(output)
    }
}

/// Holds a platform's frames for [OUTPUT_DELAY] after the time the drone's timeline gives them,
/// and lets them go in the order they came (only audio and video media frames of one source may
/// pass each other, by when they are due; see [Pacer::push]). Frames that arrive late because the
/// Wi-Fi paused still leave on time, so the platform sees a steady stream instead of a gap and a
/// burst.
///
/// The reference point maps a source timestamp to the moment it was expected to arrive. It
/// follows the earliest arrivals: a frame that comes clearly early moves it back at once, and
/// a window in which every frame came late moves it forward, gradually (see [Ramp]), so the full
/// delay returns after the drone's clock and the phone's drift apart or the drone's stream fell
/// behind for good. A jump in the timeline starts it over; a new source goes on from the frames
/// still held (see [Pacer::follow_on]).
struct Pacer {
    delay: Duration,
    frames: VecDeque<(Instant, OutboundFrame)>,
    bytes: usize,
    /// (source, wall time, source timestamp) of the reference point.
    anchor: Option<(u64, Instant, u32)>,
    /// The latest forward move of the reference point, spread over the drone's timeline.
    ramp: Option<Ramp>,
    /// The ramp is still under way: the window does not measure meanwhile, as its reference moves.
    ramping: bool,
    window_start: Option<Instant>,
    /// The smallest lateness seen in the current window.
    window_lateness: Duration,
}

/// While the pacer moves its reference point forward, each frame is expected this many times
/// less later than the drone's timeline has advanced since the move began: frames leave about
/// 10% slower than they were filmed until the full delay is back (1.5 s in 15 s of stream),
/// instead of the platform getting nothing for the whole move at once.
const PACER_CATCH_UP_DIVISOR: u32 = 10;

/// A forward move of the pacer's reference point, spread over the drone's timeline. It depends
/// on a frame's timestamp alone, so audio and video filmed together move together however late
/// either arrives.
#[derive(Clone, Copy)]
struct Ramp {
    /// The source timestamp the move starts at.
    from: u32,
    shift: Duration,
}

impl Ramp {
    /// How far the reference has moved for a frame with `timestamp`.
    fn at(&self, timestamp: u32) -> Duration {
        let since = timestamp.wrapping_sub(self.from) as i32;
        if since <= 0 {
            return Duration::ZERO;
        }
        (Duration::from_millis(since.unsigned_abs().into()) / PACER_CATCH_UP_DIVISOR)
            .min(self.shift)
    }
}

impl Pacer {
    fn new(delay: Duration) -> Self {
        Self {
            delay,
            frames: VecDeque::new(),
            bytes: 0,
            anchor: None,
            ramp: None,
            ramping: false,
            window_start: None,
            window_lateness: Duration::MAX,
        }
    }

    fn is_empty(&self) -> bool {
        self.frames.is_empty()
    }

    /// When the first held frame is due.
    fn next_due(&self) -> Option<Instant> {
        self.frames.front().map(|(due, _)| *due)
    }

    /// The source of the first held frame.
    fn next_source(&self) -> Option<u64> {
        self.frames.front().map(|(_, frame)| frame.source)
    }

    fn push(&mut self, frame: OutboundFrame, now: Instant) {
        let due = self.expected(&frame, now) + self.delay;
        self.bytes += frame.payload.len();
        // A frame goes ahead of held frames of the other kind that are due after it: with the
        // phone's microphone on, its sound keeps coming during a Wi-Fi pause while the drone's
        // video arrives late, and that video must not wait behind sound filmed after it.
        let mut at = self.frames.len();
        if Self::mergeable(&frame) {
            while let Some((held_due, held)) = at.checked_sub(1).and_then(|i| self.frames.get(i)) {
                if *held_due <= due
                    || held.source != frame.source
                    || held.frame_type == frame.frame_type
                    || !Self::mergeable(held)
                {
                    break;
                }
                at -= 1;
            }
        }
        self.frames.insert(at, (due, frame));
    }

    /// Audio and video media frames may pass each other; codec headers and anything else keep
    /// their place, and so does everything around them.
    fn mergeable(frame: &OutboundFrame) -> bool {
        match frame.frame_type {
            FrameType::Audio => !is_audio_sequence_header(&frame.payload),
            FrameType::Video => !is_video_sequence_header(&frame.payload),
            _ => false,
        }
    }

    /// The first held frame if its time has come (or too much is held).
    fn pop_due(&mut self, now: Instant) -> Option<OutboundFrame> {
        let (due, _) = self.frames.front()?;
        if *due > now && self.bytes <= PACER_MAX_BYTES {
            return None;
        }
        let (_, frame) = self.frames.pop_front()?;
        self.bytes -= frame.payload.len();
        Some(frame)
    }

    /// Every held frame, oldest first, without waiting.
    fn take_all(&mut self) -> impl Iterator<Item = OutboundFrame> + '_ {
        self.bytes = 0;
        self.frames.drain(..).map(|(_, frame)| frame)
    }

    /// When `frame` should have arrived if nothing delayed it; moves the reference as needed.
    fn expected(&mut self, frame: &OutboundFrame, now: Instant) -> Instant {
        let Some((source, at, timestamp)) = self.anchor else {
            return self.restart(frame, now);
        };
        if source != frame.source {
            return self.follow_on(frame, now);
        }
        let offset_ms = i64::from(frame.timestamp.wrapping_sub(timestamp) as i32);
        let offset = Duration::from_millis(offset_ms.unsigned_abs());
        let expected = if offset_ms >= 0 {
            at.checked_add(offset)
        } else {
            at.checked_sub(offset)
        };
        let Some(expected) = expected else {
            return self.restart(frame, now);
        };
        let moved = self
            .ramp
            .map_or(Duration::ZERO, |ramp| ramp.at(frame.timestamp));
        let expected = expected + moved;
        if expected > now + PACER_TOLERANCE {
            // Earlier than the reference allows: the reference itself came late (or, beyond
            // PACER_JUMP, the timeline jumped). Either way this frame becomes the reference, and
            // a move under way is called off.
            return self.restart(frame, now);
        }
        let lateness = now.saturating_duration_since(expected);
        if lateness > PACER_JUMP {
            return self.restart(frame, now);
        }
        if self.ramping {
            if self.ramp.is_some_and(|ramp| moved < ramp.shift) {
                return expected;
            }
            // The full delay is back: measure afresh from here.
            self.ramping = false;
            self.window_start = Some(now);
            self.window_lateness = Duration::MAX;
        }
        self.window_lateness = self.window_lateness.min(lateness);
        let window_start = *self.window_start.get_or_insert(now);
        if now.duration_since(window_start) >= PACER_WINDOW {
            let shift = self.window_lateness;
            self.window_start = Some(now);
            self.window_lateness = Duration::MAX;
            if shift > PACER_TOLERANCE {
                // A finished move becomes part of the reference; the new one starts here.
                if let Some(ramp) = self.ramp.take() {
                    self.anchor = Some((source, at + ramp.shift, timestamp));
                }
                self.ramp = Some(Ramp {
                    from: frame.timestamp,
                    shift,
                });
                self.ramping = true;
                // For the black box: the drone's stream fell behind for good, and the platform
                // gets the next shift × PACER_CATCH_UP_DIVISOR of stream a little slower.
                diagnostics::event("pacer_catch_up", format!("{} ms", shift.as_millis()));
            }
        }
        expected
    }

    /// A new source took over (DJI Fly reconnected): its first frame leaves right after the last
    /// held one of the old source instead of a full delay from now, so the held frames cover the
    /// time without a drone. The full delay then comes back gradually (see [Ramp]).
    fn follow_on(&mut self, frame: &OutboundFrame, now: Instant) -> Instant {
        let latest = now + self.delay;
        let mut start = now + PACER_RESUME_DELAY;
        if let Some((due, _)) = self.frames.back() {
            start = start.max(*due + PACER_SOURCE_STEP);
        }
        let shift = latest.saturating_duration_since(start);
        self.restart(frame, now);
        let Some(at) = now.checked_sub(shift).filter(|_| !shift.is_zero()) else {
            return now;
        };
        self.anchor = Some((frame.source, at, frame.timestamp));
        self.ramp = Some(Ramp {
            from: frame.timestamp,
            shift,
        });
        self.ramping = true;
        diagnostics::event("pacer_follow_on", format!("{} ms", shift.as_millis()));
        at
    }

    /// Forgets the source before a pause the platform saw: the next one gets the full delay.
    fn forget_source(&mut self) {
        self.anchor = None;
    }

    fn restart(&mut self, frame: &OutboundFrame, now: Instant) -> Instant {
        self.anchor = Some((frame.source, now, frame.timestamp));
        self.ramp = None;
        self.ramping = false;
        self.window_start = Some(now);
        self.window_lateness = Duration::MAX;
        now
    }
}

/// The frames of one source since its last keyframe, whether sent or not. A new platform
/// connection starts with them: it then has a picture at once instead of at the next keyframe,
/// and nothing that came due while there was no connection is missing.
#[derive(Default)]
struct Replay {
    frames: Vec<OutboundFrame>,
    /// How many of `frames` came due without a connection and were not sent yet.
    unsent: usize,
}

impl Replay {
    /// Adds a frame that came due; `offline` if there is no connection to send it on. Returns how
    /// many held frames are given up without ever having been sent. The frame itself is not held
    /// when no keyframe came before it.
    fn push(&mut self, frame: &OutboundFrame, offline: bool) -> usize {
        let keyframe = frame.frame_type == FrameType::Video && is_video_keyframe(&frame.payload);
        // A new connection gets the newest codec headers first, which frames from before a new
        // header may not match: start over at the next keyframe.
        let header = match frame.frame_type {
            FrameType::Audio => is_audio_sequence_header(&frame.payload),
            FrameType::Video => is_video_sequence_header(&frame.payload),
            _ => false,
        };
        let too_long = self.frames.first().is_some_and(|first| {
            let span = frame.timestamp.wrapping_sub(first.timestamp) as i32;
            first.source != frame.source
                || Duration::from_millis(span.unsigned_abs().into()) > REPLAY_MAX
        });
        let given_up = if keyframe || header || too_long {
            self.clear()
        } else {
            0
        };
        if keyframe || !self.frames.is_empty() {
            self.frames.push(frame.clone());
            self.unsent += usize::from(offline);
        }
        given_up
    }

    /// Forgets every frame; returns how many of them were never sent.
    fn clear(&mut self) -> usize {
        self.frames.clear();
        std::mem::take(&mut self.unsent)
    }

    /// The frames to start a new connection with. They stay here in case it breaks too.
    fn start(&mut self) -> VecDeque<OutboundFrame> {
        self.unsent = 0;
        self.frames.iter().cloned().collect()
    }
}

/// Waits up to `wait` for frames from the ingest, holds them in `pacer`, and returns the next
/// one whose time has come. `Timeout` means none is due yet; `Disconnected` that nothing more
/// will come and nothing is held.
fn next_paced_frame(
    receiver: &Receiver<OutboundFrame>,
    pacer: &mut Pacer,
    wait: Duration,
) -> Result<OutboundFrame, mpsc::RecvTimeoutError> {
    if let Some(frame) = pacer.pop_due(Instant::now()) {
        return Ok(frame);
    }
    let now = Instant::now();
    let wait = pacer
        .next_due()
        .map_or(wait, |due| due.saturating_duration_since(now).min(wait));
    match receiver.recv_timeout(wait) {
        Ok(frame) => {
            pacer.push(frame, Instant::now());
            while let Ok(frame) = receiver.try_recv() {
                pacer.push(frame, Instant::now());
            }
        }
        Err(mpsc::RecvTimeoutError::Timeout) => {}
        Err(mpsc::RecvTimeoutError::Disconnected) if pacer.is_empty() => {
            return Err(mpsc::RecvTimeoutError::Disconnected);
        }
        Err(mpsc::RecvTimeoutError::Disconnected) => {
            // Nothing more will come: wait for the next held frame without spinning.
            if let Some(due) = pacer.next_due() {
                thread::sleep(due.saturating_duration_since(Instant::now()).min(wait));
            }
        }
    }
    pacer
        .pop_due(Instant::now())
        .ok_or(mpsc::RecvTimeoutError::Timeout)
}

fn run_outbound(
    output: Arc<Output>,
    destination: Destination,
    receiver: Receiver<OutboundFrame>,
    stop: Arc<AtomicBool>,
    mut bootstrap: MediaBootstrap,
    mut source: u64,
) {
    raise_thread_priority(OUTPUT_THREAD_NICE);
    let mut client: Option<Client> = None;
    let mut consecutive_failures = 0u32;
    let mut next_retry_at = Instant::now();
    let mut clock = OutputClock::new();
    let mut waiting_for_keyframe = false;
    // The source changed under a live platform connection: send the new source's codec
    // headers at its first keyframe and continue the timeline.
    let mut resume_pending = false;
    // Set while the platform connection is kept open without a source.
    let mut holding_since: Option<Instant> = None;
    // Congestion: video waits for a keyframe that finds the uplink caught up; audio goes on.
    let mut skipping_video = false;
    // The newest lost frame this thread knows of (see Output::lose); 0 for none.
    let mut loss_point = 0u64;
    let mut rate = RateMeter::new();
    let mut stall = StallWatch::default();
    let mut pacer = Pacer::new(destination.delay);
    // When the connection last wrote and read; see OUTPUT_SERVICE_INTERVAL.
    let mut last_serviced = Instant::now();
    // The codec headers the platform has on this connection.
    let mut sent_headers = SentHeaders::default();
    let mut uplink = UplinkWatch::new(Instant::now());
    // The newest frame queued before the current connection was up (see UplinkWatch).
    let mut uplink_from = 0u64;
    // When the current connection was up, until its first keyframe went out (black box).
    let mut ready_at: Option<Instant> = None;
    // Connection attempts since the last one that worked, counting this one (black box).
    let mut attempts_in_row = 0u32;
    let mut network_epoch = NETWORK_EPOCH.load(Ordering::Acquire);
    // When the current connection was up; see QUICK_RETRY_AFTER.
    let mut connected_at = Instant::now();
    // The next attempt replaces a connection that had been working, without waiting.
    let mut quick_retry = false;
    let mut replay = Replay::default();
    // What a new connection starts with, ahead of the frames held by the pacer.
    let mut replaying: VecDeque<OutboundFrame> = VecDeque::new();
    // A frame is due and there is no connection to send it on.
    let mut connect_now = false;

    while !stop.load(Ordering::Acquire) {
        // Only a live connection says anything about the upload (a new one starts a new watch).
        // Frames the full queue dropped came in and never went out: offered, not sent.
        let lost_bytes = output.lost_bytes.swap(0, Ordering::Relaxed);
        if client.is_none() {
            output.clear_uplink_short();
        } else {
            uplink.offered(lost_bytes as usize);
            if let Some(short) = uplink.tick(Instant::now()) {
                output.set_uplink_short(short);
            }
        }
        let epoch = NETWORK_EPOCH.load(Ordering::Acquire);
        if epoch != network_epoch {
            network_epoch = epoch;
            if client.is_some() {
                stall.network_changed(Instant::now());
            }
            if retry_after_network_change(
                client.is_some(),
                &mut consecutive_failures,
                &mut next_retry_at,
                Instant::now(),
            ) {
                diagnostics::event("output_network_retry", output.id.clone());
            }
        }
        // As soon as the drone's frames come in, not when the first is due: connecting then takes
        // place while the pacer holds them, and does not add to the viewers' wait. Without the
        // drone's codec header there is nothing to start a platform with yet.
        let frames_held = pacer.next_source() == Some(source) && bootstrap.video_sequence.is_some();
        if client.is_none() && (connect_now || frames_held) && Instant::now() >= next_retry_at {
            connect_now = false;
            let status = if consecutive_failures == 0 {
                "connecting"
            } else {
                "reconnecting"
            };
            output.set_status(status);
            // Frames the ingest could not queue while this thread waits for the platform.
            let lost = || output.queue_full.load(Ordering::Relaxed);
            let lost_before = lost();
            attempts_in_row = attempts_in_row.saturating_add(1);
            let mut times = ConnectTimes::default();
            let connected = connect_output(&destination, &mut times).and_then(|mut next_client| {
                bootstrap
                    .send_to(&mut next_client)
                    .map(|bytes| (next_client, bytes))
            });
            diagnostics::event(
                "output_connect",
                connect_event(
                    &output.id,
                    attempts_in_row,
                    connected.is_ok(),
                    &times,
                    lost().saturating_sub(lost_before),
                ),
            );
            match connected {
                Ok((next_client, bytes)) => {
                    output.outbound_bytes.fetch_add(bytes, Ordering::Relaxed);
                    sent_headers.sent_bootstrap(&bootstrap);
                    uplink = UplinkWatch::new(Instant::now());
                    output.lost_bytes.store(0, Ordering::Relaxed);
                    uplink_from = OUTBOUND_SEQUENCE.load(Ordering::Relaxed);
                    client = Some(next_client);
                    consecutive_failures = 0;
                    attempts_in_row = 0;
                    stall = StallWatch::default();
                    clock.restart();
                    waiting_for_keyframe = bootstrap.video_seen;
                    resume_pending = false;
                    holding_since = None;
                    skipping_video = false;
                    last_serviced = Instant::now();
                    ready_at = Some(last_serviced);
                    connected_at = last_serviced;
                    quick_retry = false;
                    output.set_status("ready");
                    let start = replay.start();
                    if !start.is_empty() {
                        // The frame that asked for the connection is the last of them.
                        replaying = start;
                    }
                }
                Err(error) => {
                    if std::mem::take(&mut quick_retry) {
                        // The extra attempt does not lengthen the wait for the next one.
                        consecutive_failures = 0;
                    }
                    next_retry_at = schedule_retry(&output, &mut consecutive_failures, error);
                    if !replaying.is_empty() && replay.frames.is_empty() {
                        output.skip(DropReason::Offline);
                    }
                    replaying.clear();
                    continue;
                }
            }
        }
        let replayed = replaying.pop_front();
        let is_replayed = replayed.is_some();
        let next = match replayed {
            Some(frame) => Ok(frame),
            None => next_paced_frame(&receiver, &mut pacer, Duration::from_millis(50)),
        };
        let frame = match next {
            Ok(frame) => frame,
            Err(mpsc::RecvTimeoutError::Timeout) => {
                if client.is_some() {
                    // Held frames still go out before the platform waits for the drone.
                    if holding_since.is_none()
                        && pacer.is_empty()
                        && !SOURCE_ACTIVE.load(Ordering::Relaxed)
                    {
                        holding_since = Some(Instant::now());
                        output.set_status("holding");
                    }
                    if holding_since.is_some_and(|since| since.elapsed() >= SOURCE_HOLD) {
                        if let Some(mut active_client) = client.take() {
                            flush_outbound_client(&mut active_client);
                        }
                        holding_since = None;
                        resume_pending = false;
                        clock.restart();
                        // The broadcast paused here: old frames are not for what comes next.
                        replay.clear();
                        pacer.forget_source();
                        output.set_status("armed");
                    }
                }
                if let Some(active_client) = client.as_mut() {
                    last_serviced = Instant::now();
                    if let Err(error) = service_output(&output, active_client, &mut stall) {
                        client = None;
                        holding_since = None;
                        resume_pending = false;
                        next_retry_at = replace_connection(
                            &output,
                            &mut consecutive_failures,
                            connected_at,
                            error,
                        );
                        quick_retry = next_retry_at <= Instant::now();
                    }
                }
                continue;
            }
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        };
        // A frame that is skipped below never touches the connection, and while held frames keep
        // coming due the timeout branch above does not run: service it here as well.
        if let Some(active_client) = client.as_mut() {
            if last_serviced.elapsed() >= OUTPUT_SERVICE_INTERVAL {
                last_serviced = Instant::now();
                if let Err(error) = service_output(&output, active_client, &mut stall) {
                    client = None;
                    holding_since = None;
                    resume_pending = false;
                    replaying.clear();
                    next_retry_at =
                        replace_connection(&output, &mut consecutive_failures, connected_at, error);
                    quick_retry = next_retry_at <= Instant::now();
                }
            }
        }
        if !is_replayed {
            for _ in 0..replay.push(&frame, client.is_none()) {
                output.skip(DropReason::Offline);
            }
        }
        let OutboundFrame {
            source: frame_source,
            sequence,
            frame_type,
            timestamp,
            payload,
            arrived,
        } = frame;

        if frame_source != source {
            source = frame_source;
            bootstrap = MediaBootstrap::default();
            skipping_video = false;
            if client.is_some() {
                holding_since.get_or_insert_with(Instant::now);
                resume_pending = true;
                waiting_for_keyframe = true;
            }
        }
        adopt_lost_header(&output, &mut bootstrap, source, frame_type, sequence);
        bootstrap.observe(frame_type, &payload);
        if !is_replayed {
            rate.add(payload.len());
        }
        // Only frames that came after the connection was up say anything about its upload.
        if sequence > uplink_from {
            uplink.offered(payload.len());
        }

        if client.is_none() {
            if Instant::now() < next_retry_at {
                if replay.frames.is_empty() {
                    output.skip(DropReason::Offline);
                }
                continue;
            }
            // Connect first, then come back to this frame (unless the replay has it).
            connect_now = true;
            replaying.push_back(OutboundFrame {
                source,
                sequence,
                frame_type,
                timestamp,
                payload,
                arrived,
            });
            continue;
        }
        // Checked after connecting: frames are lost mostly while a connection is being made.
        let lost = output.lost_through.load(Ordering::Acquire);
        if lost > loss_point {
            loss_point = lost;
            // On a live connection the queue filled because the upload fell behind. Losses from
            // before it existed say nothing about its upload.
            if lost > uplink_from {
                uplink.congested();
            }
            // Video goes on from a keyframe after the hole, as it does under congestion; a new
            // connection still starts audio and video together at that keyframe.
            skipping_video = true;
        }
        if sequence <= loss_point {
            // Queued before the loss: an old backlog. Sending it would put the platform
            // behind, and a keyframe from it would lead into the hole.
            output.skip(DropReason::Lost);
            continue;
        }
        let Some(active_client) = client.as_mut() else {
            continue;
        };

        let mut headers_sent = Ok(0u64);
        if waiting_for_keyframe {
            if !is_video_keyframe(&payload) {
                output.skip(DropReason::KeyframeWait);
                continue;
            }
            waiting_for_keyframe = false;
            if resume_pending {
                let gap = holding_since
                    .take()
                    .map(|since| since.elapsed())
                    .unwrap_or_default();
                clock.resume(timestamp, gap);
                resume_pending = false;
                headers_sent = bootstrap.send_codec_headers(active_client, clock.origin);
                if headers_sent.is_ok() {
                    sent_headers.sent_bootstrap(&bootstrap);
                }
            }
        }

        let unsent = unsent_output_bytes(active_client);
        output.unsent_bytes.store(unsent as u64, Ordering::Relaxed);
        let drop_frame = congestion_drop(
            frame_type,
            &payload,
            &mut skipping_video,
            unsent,
            rate.congestion_limit(),
        );
        if drop_frame {
            output.skip(DropReason::Congestion);
            output.set_status("congested");
            uplink.congested();
            continue;
        }
        let Some(output_timestamp) = clock.map(timestamp) else {
            output.skip(DropReason::Other);
            continue;
        };

        // The codec header this frame needs, when the platform did not get it (see SentHeaders).
        let missing_header = sent_headers.missing(&bootstrap, frame_type, &payload);
        let send_result = headers_sent
            .and_then(|header_bytes| match missing_header.as_deref() {
                Some(header) => {
                    send_output_frame(active_client, frame_type, output_timestamp, header)
                        .map(|()| header_bytes.saturating_add(header.len() as u64))
                }
                None => Ok(header_bytes),
            })
            .and_then(|header_bytes| {
                send_output_frame(active_client, frame_type, output_timestamp, &payload)
                    .map(|()| header_bytes)
            })
            .and_then(|header_bytes| {
                if stall.stalled(unsent_output_bytes(active_client), Instant::now()) {
                    Err(Failure::new("stalled", ""))
                } else {
                    Ok(header_bytes)
                }
            });
        match send_result {
            Ok(header_bytes) => {
                // Sending wrote and read the connection (send_output_frame polls it).
                last_serviced = Instant::now();
                output.sent(arrived);
                if let Some(header) = missing_header.as_deref() {
                    sent_headers.sent(frame_type, header);
                }
                sent_headers.sent(frame_type, &payload);
                let bytes = header_bytes.saturating_add(payload.len() as u64);
                output.outbound_bytes.fetch_add(bytes, Ordering::Relaxed);
                uplink.sent(bytes);
                if frame_type == FrameType::Video && is_video_keyframe(&payload) {
                    if let Some(ready) = ready_at.take() {
                        diagnostics::event(
                            "output_first_keyframe",
                            format!("{}: {} ms", output.id, ready.elapsed().as_millis()),
                        );
                    }
                }
                if skipping_video {
                    output.set_status("congested");
                } else {
                    output.set_status("forwarding");
                }
            }
            Err(error) => {
                client = None;
                holding_since = None;
                resume_pending = false;
                replaying.clear();
                next_retry_at =
                    replace_connection(&output, &mut consecutive_failures, connected_at, error);
                quick_retry = next_retry_at <= Instant::now();
            }
        }
    }
    if let Some(mut active_client) = client.take() {
        // The last seconds (the pilot's goodbye on the phone microphone) are still held here.
        if !waiting_for_keyframe && !resume_pending {
            while let Ok(frame) = receiver.try_recv() {
                pacer.push(frame, Instant::now());
            }
            // A loss the loop did not get to: past it the video has a hole, the audio has not.
            let lost = output.lost_through.load(Ordering::Acquire);
            let hole = (lost > loss_point).then_some(lost);
            let deadline = Instant::now() + PACER_DRAIN_LIMIT;
            for frame in replaying.drain(..).chain(pacer.take_all()) {
                if Instant::now() >= deadline || frame.source != source {
                    break;
                }
                // Headers lost or skipped on the way, as in the loop above: learnt before
                // any filter, so a header the platform cannot take still reaches the next
                // keyframe.
                adopt_lost_header(
                    &output,
                    &mut bootstrap,
                    source,
                    frame.frame_type,
                    frame.sequence,
                );
                bootstrap.observe(frame.frame_type, &frame.payload);
                if frame.sequence <= loss_point {
                    continue;
                }
                let past_hole = hole.is_some_and(|hole| frame.sequence > hole);
                if (skipping_video || past_hole) && frame.frame_type == FrameType::Video {
                    continue;
                }
                let Some(timestamp) = clock.map(frame.timestamp) else {
                    continue;
                };
                let mut bytes = frame.payload.len() as u64;
                if let Some(header) =
                    sent_headers.missing(&bootstrap, frame.frame_type, &frame.payload)
                {
                    if send_output_frame(&mut active_client, frame.frame_type, timestamp, &header)
                        .is_err()
                    {
                        break;
                    }
                    sent_headers.sent(frame.frame_type, &header);
                    bytes = bytes.saturating_add(header.len() as u64);
                }
                if send_output_frame(
                    &mut active_client,
                    frame.frame_type,
                    timestamp,
                    &frame.payload,
                )
                .is_err()
                {
                    break;
                }
                sent_headers.sent(frame.frame_type, &frame.payload);
                output.sent(frame.arrived);
                output.outbound_bytes.fetch_add(bytes, Ordering::Relaxed);
            }
        }
        flush_outbound_client(&mut active_client);
    }
    output.set_status("stopped");
}

/// Lets frame `sequence` adopt a codec header of its own kind that the queue lost before it.
/// Only its own kind: the pacer keeps each kind in order but lets audio and video pass each
/// other, so a later frame of the other kind may come before frames that still need the old
/// header (the final drain sends audio from before a loss).
fn adopt_lost_header(
    output: &Output,
    bootstrap: &mut MediaBootstrap,
    source: u64,
    frame_type: FrameType,
    sequence: u64,
) {
    let slot = match frame_type {
        FrameType::Audio => &output.lost_audio_header,
        FrameType::Video => &output.lost_video_header,
        _ => return,
    };
    if let Some(header) = slot.take(source, sequence) {
        bootstrap.observe(frame_type, &header);
    }
}

fn flush_outbound_client(client: &mut Client) {
    let deadline = Instant::now() + Duration::from_secs(2);
    while client.send_buffer.available() > 0 && Instant::now() < deadline {
        if client.poll(10).is_err() {
            break;
        }
    }
}

fn set_ingest_error(code: &str, detail: String) {
    let mut value = current_snapshot();
    value.status = "error".to_owned();
    value.error_code = Some(code.to_owned());
    value.error_detail = Some(detail);
    value.bitrate_kbps = 0.0;
    value.remote_address = None;
    apply_output_state(&mut value);
    set_snapshot(value);
}

pub fn stop_server() {
    detach_all_destinations();
    recording::stop();
    preview::source_ended();
    let current = control().lock().ok().and_then(|mut value| value.take());
    if let Some(runtime) = current {
        runtime.stop.store(true, Ordering::Release);
        let _ = runtime.server_thread.join();
        diagnostics::event("receiver_stopped", String::new());
    }
    reset_source_bootstrap();
}

/// The black box of the receiver's current or last run, as JSON (see diagnostics.rs).
pub fn diagnostics_json() -> String {
    diagnostics::json()
}

pub fn current_snapshot() -> RelaySnapshot {
    let mut value = snapshot()
        .read()
        .map(|value| value.clone())
        .unwrap_or_else(|_| RelaySnapshot::stopped());
    // Read live, so an output that was just added or ended shows at once.
    apply_output_state(&mut value);
    value
}

pub fn snapshot_json() -> String {
    serde_json::to_string(&current_snapshot())
        .unwrap_or_else(|_| "{\"status\":\"error\",\"errorCode\":\"snapshot_failed\"}".to_owned())
}

fn java_string(env: JNIEnv<'_>, value: &str) -> jstring {
    env.new_string(value)
        .map(|result| result.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// Starts receiving DJI Fly without a platform; returns an error message or an empty string.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeStartReceiver(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    let result = start_server().err().unwrap_or_default();
    java_string(env, &result)
}

/// Starts sending the received stream to one more platform, known by `output_id`, with its
/// frames held `output_delay_ms` (0 for the default); returns an error message or an empty string.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeGoLive(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    output_id: JString<'_>,
    target_server_url: JString<'_>,
    target_stream_key: JString<'_>,
    tls_ca_file: JString<'_>,
    output_delay_ms: jint,
) -> jstring {
    let output_id: String = match env.get_string(&output_id) {
        Ok(value) => value.into(),
        Err(_) => return java_string(env, "jni_argument"),
    };
    let target_server_url: String = match env.get_string(&target_server_url) {
        Ok(value) => value.into(),
        Err(error) => return java_string(env, &format!("jni_argument: {error}")),
    };
    let target_stream_key: String = match env.get_string(&target_stream_key) {
        Ok(value) => value.into(),
        Err(_) => return java_string(env, "jni_argument"),
    };
    let tls_ca_file: String = match env.get_string(&tls_ca_file) {
        Ok(value) => value.into(),
        Err(_) => return java_string(env, "jni_argument"),
    };
    let result = set_destination_with_delay(
        &output_id,
        &target_server_url,
        &target_stream_key,
        &tls_ca_file,
        u64::try_from(output_delay_ms).unwrap_or(0),
    )
    .err()
    .unwrap_or_default();
    java_string(env, &result)
}

/// Stops sending to the platform `output_id`, or to every platform when it is empty; the drone
/// stays connected either way.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeEndLive(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    output_id: JString<'_>,
) {
    let output_id: String = env
        .get_string(&output_id)
        .map(Into::into)
        .unwrap_or_default();
    if output_id.is_empty() {
        clear_destinations();
    } else {
        clear_destination(&output_id);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeSnapshot(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    java_string(env, &snapshot_json())
}

/// The black box of the receiver's current or last run, as JSON.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeDiagnostics(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    java_string(env, &diagnostics_json())
}

#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeStop(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) {
    stop_server();
}

/// Sends the phone's microphone in place of DJI Fly's audio; `config` is the AAC encoder's
/// AudioSpecificConfig. Returns an error message or an empty string.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePhoneAudioStart(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    config: JByteArray<'_>,
) -> jstring {
    let result = match env.convert_byte_array(&config) {
        Ok(config) => phone_audio::start(&config).err().unwrap_or_default(),
        Err(_) => "jni_argument".to_owned(),
    };
    java_string(env, &result)
}

/// One encoded AAC frame of the microphone: the first `length` bytes of `data`, captured at
/// `pts_us`.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePhoneAudioFrame(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    pts_us: jlong,
    data: JByteArray<'_>,
    length: jint,
) {
    let Ok(frame) = env.convert_byte_array(&data) else {
        return;
    };
    let length = usize::try_from(length).unwrap_or(0).min(frame.len());
    phone_audio::frame(pts_us, &frame[..length]);
}

/// Starts recording the broadcast on the phone (see `recording`). Returns an error message or an
/// empty string.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeRecordStart(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    java_string(env, &recording::start().err().unwrap_or_default())
}

/// Gives the recording the empty file `fd`, which it closes in any case; false when none is
/// needed.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeRecordAddFile(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    name: JString<'_>,
    fd: jint,
    index_path: JString<'_>,
) -> jboolean {
    use std::os::fd::FromRawFd;
    // SAFETY: the app detached this descriptor and hands it over.
    let media = unsafe { std::fs::File::from_raw_fd(fd) };
    let (Ok(name), Ok(index_path)) = (env.get_string(&name), env.get_string(&index_path)) else {
        return 0;
    };
    recording::add_file(&String::from(name), media, &String::from(index_path)).into()
}

/// Ends the recording and completes its file, before it returns.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeRecordStop(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) {
    recording::stop();
}

#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeRecordStatus(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jstring {
    java_string(env, &recording::status_json())
}

/// Completes the file `fd` of a recording that was cut short, and closes it. Its length in ms,
/// 0 when it holds no video, or -1 when it cannot be completed.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeRecordRecover(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    fd: jint,
    index_path: JString<'_>,
) -> jlong {
    use std::os::fd::FromRawFd;
    // SAFETY: the app detached this descriptor and hands it over.
    let media = unsafe { std::fs::File::from_raw_fd(fd) };
    let Ok(index_path) = env.get_string(&index_path) else {
        return -1;
    };
    recording::recover(media, &String::from(index_path))
        .and_then(|duration| jlong::try_from(duration).ok())
        .unwrap_or(-1)
}

/// The phone's network changed; see `network_changed`.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativeNetworkChanged(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) {
    network_changed();
}

/// Goes back to DJI Fly's audio.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePhoneAudioStop(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) {
    phone_audio::stop();
}

/// Starts an in-app preview session and returns its number for the calls below.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePreviewStart(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jlong {
    preview::start() as jlong
}

/// Waits up to `timeout_ms` for the next video tag of `session`: a 4-byte big-endian RTMP
/// timestamp followed by the FLV video tag body, or null when nothing arrived.
#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePreviewNext(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    session: jlong,
    timeout_ms: jint,
) -> jbyteArray {
    let timeout = Duration::from_millis(u64::try_from(timeout_ms).unwrap_or(0));
    let Some((timestamp, payload)) = preview::next(session as u64, timeout) else {
        return ptr::null_mut();
    };
    let mut packet = Vec::with_capacity(4 + payload.len());
    packet.extend_from_slice(&timestamp.to_be_bytes());
    packet.extend_from_slice(&payload);
    env.byte_array_from_slice(&packet)
        .map(|array| array.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_streammydrone_app_NativeRelay_nativePreviewStop(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    session: jlong,
) {
    preview::stop(session as u64);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn publish_route_requires_drone_app_and_a_known_stream_name() {
        assert!(allow_publish(1, "drone", ""));
        assert!(allow_publish(1, "drone", "1"));
        assert!(!allow_publish(1, "live", "1"));
        assert!(!allow_publish(1, "live", "drone"));
        assert!(!allow_publish(1, "drone", "extra"));
    }

    #[test]
    fn destination_requires_rtmp_server_app_and_safe_key() {
        assert!(build_destination("rtmp://example.com/live", "target-key-1234", "").is_ok());
        assert!(build_destination("rtmp://example.com", "target-key-1234", "").is_err());
        assert!(build_destination("rtmp://example.com/live", "bad/key", "").is_err());
        assert!(build_destination("https://example.com/live", "target-key-1234", "").is_err());
    }

    #[test]
    fn secure_destination_requires_android_ca_bundle() {
        assert!(build_destination(
            "rtmps://example.com/live",
            "target-key-1234",
            "/tmp/system-cas.pem"
        )
        .is_ok_and(|destination| destination.secure));
        // Apple systems verify with their own trust store instead of a file.
        let without_file = build_destination("rtmps://example.com/live", "target-key-1234", "");
        if platform_trust() {
            assert!(without_file.is_ok_and(|destination| destination.tls_ca_file.is_none()));
        } else {
            assert_eq!(without_file.err().as_deref(), Some("missing_ca_bundle"));
        }
    }

    #[test]
    fn destination_url_is_not_exposed_in_snapshot() {
        let destination =
            build_destination("rtmp://example.com/live", "secret-key-1234", "").unwrap();
        assert_eq!(destination.url, "rtmp://example.com/live/secret-key-1234");
        assert!(!snapshot_json().contains("secret-key-1234"));
    }

    #[test]
    fn the_black_box_line_of_a_connection_attempt() {
        let times = ConnectTimes {
            connect: ms(420),
            publish: Some(ms(1_310)),
        };
        assert_eq!(
            connect_event("youtube", 1, true, &times, 0),
            "youtube: attempt 1 ok, connect 420 ms, publish 1310 ms, queue lost 0"
        );
        let refused = ConnectTimes {
            connect: ms(3_000),
            publish: None,
        };
        assert_eq!(
            connect_event("facebook", 3, false, &refused, 41),
            "facebook: attempt 3 failed, connect 3000 ms, publish - ms, queue lost 41"
        );
    }

    #[test]
    fn retry_backoff_is_exponential_and_capped() {
        assert_eq!(output_retry_delay(1), Duration::from_secs(1));
        assert_eq!(output_retry_delay(2), Duration::from_secs(2));
        assert_eq!(output_retry_delay(3), Duration::from_secs(4));
        assert_eq!(output_retry_delay(4), Duration::from_secs(8));
        assert_eq!(output_retry_delay(5), Duration::from_secs(15));
        assert_eq!(output_retry_delay(50), Duration::from_secs(15));
    }

    #[test]
    fn a_network_change_retries_only_outputs_that_failed() {
        let now = Instant::now();
        let later = now + Duration::from_secs(15);

        // Failed five times, waiting 15 s: tries now, backoff from the start.
        let (mut failures, mut retry_at) = (5, later);
        assert!(retry_after_network_change(
            false,
            &mut failures,
            &mut retry_at,
            now
        ));
        assert_eq!((failures, retry_at), (1, now));
        // Its next failure waits 2 s, not 15 s.
        assert_eq!(output_retry_delay(failures + 1), Duration::from_secs(2));

        // Connected: its connection is left alone.
        let (mut failures, mut retry_at) = (0, now);
        assert!(!retry_after_network_change(
            true,
            &mut failures,
            &mut retry_at,
            later
        ));
        assert_eq!((failures, retry_at), (0, now));

        // Never failed (still connecting the first time): nothing to bring forward.
        let (mut failures, mut retry_at) = (0, later);
        assert!(!retry_after_network_change(
            false,
            &mut failures,
            &mut retry_at,
            now
        ));
        assert_eq!((failures, retry_at), (0, later));
    }

    #[test]
    fn media_bootstrap_recognizes_avc_aac_headers_and_keyframes() {
        assert!(is_video_sequence_header(&[0x17, 0x00, 0x00]));
        assert!(!is_video_keyframe(&[0x17, 0x00, 0x00]));
        assert!(is_video_keyframe(&[0x17, 0x01, 0x00]));
        assert!(!is_video_keyframe(&[0x27, 0x01, 0x00]));
        assert!(is_audio_sequence_header(&[0xAF, 0x00, 0x12]));
        assert!(!is_audio_sequence_header(&[0xAF, 0x01, 0x12]));
    }

    #[test]
    fn a_destination_needs_a_running_receiver() {
        assert_eq!(
            set_destination_with_tls_ca(
                "youtube",
                "rtmp://127.0.0.1:9/live",
                "target-key-1234",
                ""
            ),
            Err("receiver_not_running".to_owned())
        );
    }

    #[test]
    fn each_output_reports_its_own_state() {
        let youtube = Output::new("youtube", true);
        let twitch = Output::new("twitch", false);
        youtube.set_status("forwarding");
        youtube.outbound_bytes.fetch_add(1_000, Ordering::Relaxed);
        twitch.reconnect_attempts.fetch_add(2, Ordering::Relaxed);

        let youtube = youtube.snapshot();
        let twitch = twitch.snapshot();
        assert_eq!(
            (youtube.id.as_str(), youtube.status.as_str()),
            ("youtube", "forwarding")
        );
        assert_eq!((youtube.outbound_bytes, youtube.secure), (1_000, true));
        assert_eq!(
            (twitch.status.as_str(), twitch.reconnect_attempts),
            ("armed", 2)
        );
        assert_eq!(twitch.outbound_bytes, 0);
    }

    #[test]
    fn gaps_in_the_drone_video_count_as_stalls() {
        let start = Instant::now();
        let mut health = IngestHealth::default();
        health.source_started(start);
        health.video_arrived(start);
        health.video_arrived(start + Duration::from_millis(33));
        // Ordinary Wi-Fi jitter is not a stall.
        health.video_arrived(start + Duration::from_millis(400));
        assert_eq!(health.stalls, 0);
        health.video_arrived(start + Duration::from_millis(1_600));
        health.video_arrived(start + Duration::from_millis(1_633));
        health.video_arrived(start + Duration::from_millis(2_500));
        assert_eq!(health.stalls, 2);
        assert_eq!(health.longest_stall, Duration::from_millis(1_200));
        assert_eq!(
            health.recent_interruptions(start + Duration::from_secs(3)),
            2
        );
        // A minute later they no longer count as recent.
        assert_eq!(
            health.recent_interruptions(start + Duration::from_secs(70)),
            0
        );
        assert_eq!(health.stalls, 2);
    }

    #[test]
    fn only_another_device_that_replaces_a_sending_one_is_a_takeover() {
        let start = Instant::now();
        let at = |ms: u64| start + Duration::from_millis(ms);
        let mut watch = TakeoverWatch::default();
        assert!(!watch.watch(at(0), 1, "192.168.1.20:5000", 0));
        assert!(!watch.watch(at(100), 1, "192.168.1.20:5000", 900));
        // DJI Fly reconnecting from the same device, on another port.
        assert!(!watch.watch(at(200), 2, "192.168.1.20:5001", 0));
        assert!(!watch.watch(at(300), 2, "192.168.1.20:5001", 900));
        // A second device while the first still sends.
        assert!(watch.watch(at(400), 3, "192.168.1.30:6000", 0));
        assert!(!watch.watch(at(500), 3, "192.168.1.30:6000", 900));
        assert_eq!(watch.count, 1);
        // The first one went quiet: a new address may be the same device on another network.
        assert!(!watch.watch(at(5_000), 4, "10.0.0.5:7000", 0));
        assert!(!watch.watch(at(5_100), 4, "10.0.0.5:7000", 900));
        // The app's own test video, and the drone after it.
        assert!(!watch.watch(at(5_200), 5, "127.0.0.1:7001", 0));
        assert!(!watch.watch(at(5_300), 5, "127.0.0.1:7001", 900));
        assert!(!watch.watch(at(5_400), 6, "10.0.0.5:7002", 0));
        // A connection that never sent anything had nothing to take over.
        assert!(!watch.watch(at(5_500), 7, "10.0.0.6:7003", 900));
        assert_eq!(watch.count, 1);
    }

    #[test]
    fn a_reconnect_is_counted_once_and_not_as_a_stall() {
        let start = Instant::now();
        let mut health = IngestHealth::default();
        health.source_started(start);
        health.video_arrived(start);
        health.source_ended();
        let back = start + Duration::from_secs(3);
        health.source_started(back);
        health.video_arrived(back);
        assert_eq!((health.source_reconnects(), health.stalls), (1, 0));
        assert_eq!(health.recent_interruptions(back), 1);
    }

    #[test]
    fn a_retry_keeps_the_reason_until_the_output_recovers() {
        let output = Output::new("kick", false);
        output.set_reconnecting(
            Failure::new("connect_failed", "connection refused"),
            Duration::from_secs(4),
        );
        let waiting = output.snapshot();
        assert_eq!(waiting.reason.as_deref(), Some("connect_failed"));
        assert_eq!(waiting.reason_detail.as_deref(), Some("connection refused"));
        assert_eq!(waiting.retry_in_seconds, Some(4));

        output.set_status("reconnecting");
        let retrying = output.snapshot();
        assert_eq!(retrying.reason.as_deref(), Some("connect_failed"));
        assert_eq!(retrying.retry_in_seconds, None);

        output.set_status("forwarding");
        let recovered = output.snapshot();
        assert_eq!((recovered.reason, recovered.reason_detail), (None, None));
    }

    #[test]
    fn a_mid_stream_output_starts_from_the_cached_headers() {
        let mut bootstrap = MediaBootstrap::default();
        bootstrap.observe(FrameType::Video, &[0x17, 0x00, 0x00, 0x00, 0x00, 0x01]);
        bootstrap.observe(FrameType::Audio, &[0xAF, 0x00, 0x12, 0x10]);
        bootstrap.observe(FrameType::Video, &[0x27, 0x01, 0x00, 0x00, 0x00]);
        let snapshot = bootstrap.clone();
        assert!(snapshot.video_seen);
        assert_eq!(
            snapshot.video_sequence.as_deref(),
            Some(&[0x17, 0x00, 0x00, 0x00, 0x00, 0x01][..])
        );
        assert_eq!(
            snapshot.audio_sequence.as_deref(),
            Some(&[0xAF, 0x00, 0x12, 0x10][..])
        );
    }

    #[test]
    fn the_platform_timeline_continues_across_a_drone_reconnect() {
        let mut clock = OutputClock::new();
        assert_eq!(clock.map(5_000), Some(0));
        assert_eq!(clock.map(5_033), Some(33));
        // An audio frame from before the first keyframe cannot go out before the start.
        assert_eq!(clock.map(4_990), None);
        // The drone is back after three seconds and its clock started over.
        clock.resume(120, Duration::from_secs(3));
        assert_eq!(clock.map(120), Some(3_033));
        assert_eq!(clock.map(153), Some(3_066));
        clock.restart();
        assert_eq!(clock.map(40), Some(0));
    }

    #[test]
    fn a_slow_uplink_is_not_a_dead_one() {
        let start = Instant::now();
        let mut watch = StallWatch::default();
        // Unsent output grows, but drains now and then: never stalled.
        for (second, unsent) in [(0, 100), (4, 900), (8, 600), (12, 1_200), (16, 800)] {
            assert!(!watch.stalled(unsent, start + Duration::from_secs(second)));
        }
        // It stops draining.
        assert!(!watch.stalled(900, start + Duration::from_secs(17)));
        assert!(!watch.stalled(950, start + Duration::from_secs(26)));
        assert!(watch.stalled(950, start + Duration::from_secs(27)));
        // Everything delivered clears it.
        assert!(!watch.stalled(0, start + Duration::from_secs(28)));
    }

    #[test]
    fn after_a_network_change_a_dead_connection_is_noticed_sooner() {
        let start = Instant::now();
        let at = |second| start + Duration::from_secs(second);
        // Silent since before the change: three seconds from the change are enough.
        let mut watch = StallWatch::default();
        assert!(!watch.stalled(900, at(0)));
        watch.network_changed(at(4));
        assert!(!watch.stalled(900, at(6)));
        assert!(watch.stalled(900, at(7)));
        // A connection that still drains is left alone.
        let mut watch = StallWatch::default();
        watch.network_changed(at(0));
        for (second, unsent) in [(0, 100), (2, 900), (4, 600), (6, 1_200), (8, 800)] {
            assert!(!watch.stalled(unsent, at(second)));
        }
        // Long after the change the usual patience is back.
        let mut watch = StallWatch::default();
        watch.network_changed(at(0));
        assert!(!watch.stalled(900, at(30)));
        assert!(!watch.stalled(900, at(39)));
        assert!(watch.stalled(900, at(40)));
    }

    #[test]
    fn a_connection_that_had_been_working_is_replaced_at_once() {
        let output = Output::new("test", false);
        let failure = || Failure::new("network", "");
        let mut failures = 0;
        let long_ago = Instant::now() - QUICK_RETRY_AFTER;
        let at = replace_connection(&output, &mut failures, long_ago, failure());
        assert!(at <= Instant::now());
        assert_eq!(failures, 1);
        assert_eq!(output.snapshot().retry_in_seconds, None);
        // One the platform closed right away waits.
        let mut failures = 0;
        let at = replace_connection(&output, &mut failures, Instant::now(), failure());
        assert!(at > Instant::now() + ms(500));
        assert_eq!(output.snapshot().retry_in_seconds, Some(1));
    }

    #[test]
    fn a_plain_platform_connection_never_blocks_the_output() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let destination = build_destination(&platform.url, "test-key-1234", "").unwrap();
        let client = connect_output(&destination, &mut ConnectTimes::default())
            .unwrap_or_else(|failure| panic!("{} {}", failure.reason, failure.detail));
        // SAFETY: the client keeps its socket open.
        let flags = unsafe { libc::fcntl(client.client_fd, libc::F_GETFL) };
        assert!(flags >= 0 && flags & libc::O_NONBLOCK != 0);
    }

    #[test]
    fn a_new_connection_goes_on_from_the_last_keyframe_without_a_hole() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let port = platform.port;
        let output = TestOutput::start_with_delay(&platform.url, MIN_OUTPUT_DELAY);
        // One keyframe, then 2.4 s of video and sound; the platform hangs up in the middle and
        // is not back before half of the rest came due.
        let frames: Vec<(u64, char)> = (1..=120)
            .map(|sequence| match sequence {
                1 => (sequence, 'K'),
                _ if sequence % 2 == 0 => (sequence, 'A'),
                _ => (sequence, 'P'),
            })
            .collect();
        // In real time: the pacer lets a burst go at once.
        let feed = {
            let sender = output.sender.clone();
            thread::spawn(move || {
                for (sequence, kind) in frames {
                    sender.send(media(sequence, kind)).unwrap();
                    thread::sleep(ms(20));
                }
            })
        };
        assert!(platform.received_through(10).contains(&10));
        drop(platform);
        let platform = LocalPlatform::start_on(port);
        assert_eq!(
            platform.received_through(120),
            (1..=120).collect::<Vec<u64>>()
        );
        assert_eq!(output.output.dropped_frames.load(Ordering::Relaxed), 0);
        feed.join().unwrap();
        output.finish();
    }

    #[test]
    fn the_platform_is_connected_while_the_first_frames_are_held() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        let started = Instant::now();
        output.send(&[(1, 'K'), (2, 'A'), (3, 'P')]);
        while output.output.snapshot().status != "ready" {
            assert!(started.elapsed() < ms(1_500), "still not connected");
            thread::sleep(ms(5));
        }
        // Nothing leaves before its time, and nothing is missing.
        assert_eq!(platform.received_through(3), vec![1, 2, 3]);
        assert!(started.elapsed() >= OUTPUT_DELAY);
        assert_eq!(output.output.dropped_frames.load(Ordering::Relaxed), 0);
        output.finish();
    }

    #[test]
    fn the_replay_starts_over_where_a_new_connection_cannot_decode_it() {
        let mut replay = Replay::default();
        // Nothing to start with before the first keyframe.
        assert_eq!(replay.push(&media(1, 'P'), true), 0);
        assert!(replay.start().is_empty());
        assert_eq!(replay.push(&media(2, 'K'), true), 0);
        assert_eq!(replay.push(&media(3, 'P'), true), 0);
        // The next keyframe replaces them.
        assert_eq!(replay.push(&media(4, 'K'), true), 2);
        assert_eq!(replay.push(&media(5, 'P'), false), 0);
        let sequences = |frames: VecDeque<OutboundFrame>| -> Vec<u64> {
            frames.iter().map(|frame| frame.sequence).collect()
        };
        assert_eq!(sequences(replay.start()), vec![4, 5]);
        // Kept for the connection after that, but already sent.
        assert_eq!(replay.push(&media(6, 'V'), false), 0);
        assert!(replay.start().is_empty());
        // Too long a stretch without a keyframe is given up.
        replay.push(&media(10, 'K'), true);
        assert_eq!(replay.push(&media(161, 'P'), true), 1);
        assert!(replay.start().is_empty());
        // So is another source's.
        replay.push(&media(200, 'K'), false);
        let mut other = media(201, 'A');
        other.source = 2;
        replay.push(&other, false);
        assert!(replay.start().is_empty());
    }

    #[test]
    fn congestion_allows_about_a_second_and_a_half_of_stream() {
        let mut rate = RateMeter::new();
        assert_eq!(rate.congestion_limit(), MIN_CONGESTION_BYTES);
        rate.bytes_per_second = 1_000_000.0;
        assert_eq!(rate.congestion_limit(), 1_500_000);
    }

    impl Pacer {
        fn next_due_of_last(&self) -> Instant {
            self.frames.back().unwrap().0
        }
    }

    fn paced(source: u64, timestamp: u32) -> OutboundFrame {
        OutboundFrame {
            source,
            sequence: 0,
            frame_type: FrameType::Video,
            timestamp,
            payload: Arc::from(&[0x27, 0x01, 0x00][..]),
            arrived: Instant::now(),
        }
    }

    fn ms(value: u64) -> Duration {
        Duration::from_millis(value)
    }

    /// Feeds `arrivals` (arrival ms, source timestamp) and returns when each frame left, in ms.
    fn pace(arrivals: &[(u64, u32)]) -> Vec<(u32, u64)> {
        pace_with(OUTPUT_DELAY, arrivals)
    }

    fn pace_with(delay: Duration, arrivals: &[(u64, u32)]) -> Vec<(u32, u64)> {
        let start = Instant::now();
        let mut pacer = Pacer::new(delay);
        let mut left = Vec::new();
        let mut next = 0;
        let end = arrivals.last().map_or(0, |(at, _)| *at) + 10_000;
        for tick in 0..=end {
            let now = start + ms(tick);
            while next < arrivals.len() && arrivals[next].0 == tick {
                pacer.push(paced(1, arrivals[next].1), now);
                next += 1;
            }
            while let Some(frame) = pacer.pop_due(now) {
                left.push((frame.timestamp, tick));
            }
        }
        left
    }

    #[test]
    fn steady_frames_leave_after_the_delay_at_their_own_pace() {
        let arrivals: Vec<_> = (0..10).map(|i| (i * 33, 1_000 + i as u32 * 33)).collect();
        let left = pace(&arrivals);
        assert_eq!(left.len(), 10);
        for (i, (timestamp, at)) in left.iter().enumerate() {
            assert_eq!(*timestamp, 1_000 + i as u32 * 33);
            assert_eq!(*at, 3_000 + i as u64 * 33);
        }
    }

    #[test]
    fn a_wifi_pause_shorter_than_the_delay_never_reaches_the_platform() {
        // 30 fps; frames filmed during a 2.5 s pause arrive together when it ends.
        let mut arrivals = Vec::new();
        for i in 0..300u64 {
            let filmed = i * 33;
            let arrived = if (2_000..4_500).contains(&filmed) {
                4_500
            } else {
                filmed
            };
            arrivals.push((arrived, filmed as u32));
        }
        let left = pace(&arrivals);
        assert_eq!(left.len(), 300);
        // Every frame leaves exactly the delay after it was filmed: no gap, no burst.
        for (timestamp, at) in &left {
            assert_eq!(*at, u64::from(*timestamp) + 3_000);
        }
    }

    #[test]
    fn a_longer_pause_only_delays_what_it_held_back() {
        let mut arrivals = Vec::new();
        for i in 0..400u64 {
            let filmed = i * 33;
            // A 5 s pause, longer than the delay.
            let arrived = if (2_000..7_000).contains(&filmed) {
                7_000
            } else {
                filmed
            };
            arrivals.push((arrived, filmed as u32));
        }
        let left = pace(&arrivals);
        assert_eq!(left.len(), 400);
        // Held-back frames leave as soon as they arrive; afterwards the full delay is back.
        assert!(left
            .iter()
            .filter(|(timestamp, _)| (2_000..4_000).contains(timestamp))
            .all(|(_, at)| *at == 7_000));
        assert!(left
            .iter()
            .filter(|(timestamp, _)| *timestamp >= 7_000)
            .all(|(timestamp, at)| *at == u64::from(*timestamp) + 3_000));
    }

    #[test]
    fn frames_leave_in_the_order_they_came() {
        // Audio slightly behind video on the timeline: no reordering.
        let left = pace(&[(0, 1_000), (0, 990), (33, 1_033), (33, 1_023)]);
        let order: Vec<_> = left.iter().map(|(timestamp, _)| *timestamp).collect();
        assert_eq!(order, vec![1_000, 990, 1_033, 1_023]);
    }

    #[test]
    fn a_late_reference_frame_does_not_add_to_the_delay() {
        // The first frame (filmed at 0) came 1 s late; the ones after it were on time.
        let mut arrivals = vec![(1_000, 0)];
        arrivals.extend((31..90).map(|i| (i * 33, i as u32 * 33)));
        let left = pace(&arrivals);
        // Measured from the frames that came on time: 3 s, not 4 s.
        let (timestamp, at) = *left.last().unwrap();
        assert_eq!(at, u64::from(timestamp) + 3_000);
    }

    /// The longest time between two frames leaving, among those filmed from `from` on.
    fn longest_gap_from(left: &[(u32, u64)], from: u32) -> u64 {
        let after: Vec<_> = left.iter().filter(|(ts, _)| *ts >= from).collect();
        after.windows(2).map(|w| w[1].1 - w[0].1).max().unwrap()
    }

    #[test]
    fn a_clock_that_falls_behind_gets_its_full_delay_back() {
        // From 1 s on, every frame arrives 1.5 s later than its timestamp says: 50 s of stream.
        let mut arrivals: Vec<_> = (0..30).map(|i| (i * 33, i as u32 * 33)).collect();
        arrivals.extend((30..1_500).map(|i| (i * 33 + 1_500, i as u32 * 33)));
        for delay in [ms(1_000), ms(2_000), ms(3_000)] {
            let left = pace_with(delay, &arrivals);
            assert_eq!(left.len(), 1_500);
            // The full delay comes back by the end, and stays: no second move.
            let (timestamp, at) = *left.last().unwrap();
            assert_eq!(timestamp, 1_499 * 33);
            assert_eq!(ms(at - arrivals.last().unwrap().0), delay);
            // Gradually: frames leave at most ~10% further apart than filmed, never a gap of
            // the whole move (only a 1 s delay could not hide the 1.5 s step itself).
            assert!(longest_gap_from(&left, 2_000) <= 37, "{delay:?}");
        }
    }

    #[test]
    fn two_moves_in_a_row_across_a_timestamp_wrap() {
        // The drone's 32-bit timestamps wrap mid-stream; frames fall 1.5 s behind from 1 s on,
        // and 0.8 s more once the first move is done (from about 36 s).
        let base = u32::MAX - 30_000;
        let arrivals: Vec<_> = (0..2_000u64)
            .map(|i| {
                let late = match i {
                    0..30 => 0,
                    30..1_100 => 1_500,
                    _ => 2_300,
                };
                (i * 33 + late, base.wrapping_add(i as u32 * 33))
            })
            .collect();
        let left = pace(&arrivals);
        assert_eq!(left.len(), 2_000);
        let (_, at) = *left.last().unwrap();
        assert_eq!(at, arrivals.last().unwrap().0 + 3_000);
        let longest = left[60..]
            .windows(2)
            .map(|w| w[1].1 - w[0].1)
            .max()
            .unwrap();
        assert!(longest <= 37, "{longest} ms");
    }

    #[test]
    fn the_move_back_to_the_full_delay_keeps_audio_and_video_together() {
        // Audio and video arrive 0.8 s late for good from 1 s on, and a 2 s Wi-Fi pause hits
        // both while the pacer is moving its reference (from about 19 s of stream).
        let late = |filmed: u64| match filmed {
            0..1_000 => filmed,
            22_000..24_000 => 24_000 + 800,
            _ => filmed + 800,
        };
        let mut arrivals = Vec::new();
        for i in 0..1_200u64 {
            arrivals.push((late(i * 33), 1, 'P', (i * 33) as u32));
        }
        for i in 0..1_850u64 {
            let filmed = i * 1_024 / 48;
            arrivals.push((late(filmed), 1, 'A', filmed as u32));
        }
        arrivals.sort_by_key(|(arrived, ..)| *arrived);
        let left = pace_kinds(&arrivals);
        assert_eq!(left.len(), 1_200 + 1_850);
        // What leaves stays in the order it was filmed, sound and picture together...
        let after: Vec<_> = left.iter().filter(|(_, ts, _)| *ts >= 2_000).collect();
        assert!(after.windows(2).all(|w| w[1].1 >= w[0].1));
        // ...without a gap across the move and the pause, and the full delay comes back.
        let video: Vec<_> = after.iter().filter(|(kind, ..)| *kind == 'P').collect();
        let longest = video.windows(2).map(|w| w[1].2 - w[0].2).max().unwrap();
        assert!(longest <= 37, "{longest} ms");
        let (_, timestamp, at) = **after.last().unwrap();
        assert_eq!(at, late(u64::from(timestamp)) + 3_000);
    }

    #[test]
    fn with_the_microphone_on_late_video_alone_moves_nothing() {
        // The microphone's sound comes on time; only the video is 0.8 s late, then 2.8 s.
        let mut arrivals = Vec::new();
        for i in 0..900u64 {
            let filmed = i * 33;
            let arrived = match filmed {
                0..1_000 => filmed,
                20_000..22_000 => 22_000 + 800,
                _ => filmed + 800,
            };
            arrivals.push((arrived, 1, 'P', filmed as u32));
        }
        for i in 0..1_400u64 {
            let filmed = i * 1_024 / 48;
            arrivals.push((filmed, 1, 'A', filmed as u32));
        }
        arrivals.sort_by_key(|(arrived, ..)| *arrived);
        let left = pace_kinds(&arrivals);
        assert_eq!(left.len(), 900 + 1_400);
        for (kind, timestamp, at) in &left {
            assert_eq!(*at, u64::from(*timestamp) + 3_000, "{kind}");
        }
    }

    #[test]
    fn a_new_source_or_a_jump_during_the_move_starts_over() {
        // 1.5 s late for good from 1 s on, until the move is under way (about 19 s)...
        let mut arrivals: Vec<_> = (0..30).map(|i| (i * 33, i as u32 * 33)).collect();
        arrivals.extend((30..700).map(|i| (i * 33 + 1_500, i as u32 * 33)));
        // ...then the timeline jumps a minute ahead, on time.
        let jumped = 700 * 33 + 1_500;
        arrivals.extend((0..100).map(|i| (jumped + i * 33, 90_000 + i as u32 * 33)));
        let left = pace(&arrivals);
        assert_eq!(left.iter().filter(|(ts, _)| *ts >= 90_000).count(), 100);
        for (timestamp, at) in left.iter().filter(|(ts, _)| *ts >= 90_000) {
            assert_eq!(*at, jumped + u64::from(timestamp - 90_000) + 3_000);
        }
        // A new source calls the move off too, and starts one of its own (see follow_on).
        let start = Instant::now();
        let mut pacer = Pacer::new(OUTPUT_DELAY);
        for i in 0..30u64 {
            pacer.push(paced(1, i as u32 * 33), start + ms(i * 33));
        }
        for i in 30..700u64 {
            pacer.push(paced(1, i as u32 * 33), start + ms(i * 33 + 1_500));
        }
        assert!(pacer.ramping);
        let now = start + ms(700 * 33 + 1_500);
        let last_old = pacer.next_due_of_last();
        pacer.push(paced(2, 5), now);
        assert_eq!(pacer.next_due_of_last(), last_old + PACER_SOURCE_STEP);
        assert_eq!(pacer.ramp.unwrap().from, 5);
    }

    /// (source, timestamp, when it left in ms) for a drone that is away for `away` ms after ten
    /// seconds, comes back with its clock started over, and sends for another 40 seconds.
    fn pace_reconnect(away: u64) -> Vec<(u64, u32, u64)> {
        let mut arrivals: Vec<(u64, u64, u32)> = (0..300)
            .map(|i| (i * 33, 1, 50_000 + i as u32 * 33))
            .collect();
        let back = 299 * 33 + away;
        arrivals.extend((0..1_200).map(|i| (back + i * 33, 2, i as u32 * 33)));
        let start = Instant::now();
        let mut pacer = Pacer::new(OUTPUT_DELAY);
        let mut arrivals = arrivals.into_iter().peekable();
        let mut left = Vec::new();
        for tick in 0..=back + 1_200 * 33 + 4_000 {
            while let Some((_, source, timestamp)) = arrivals.next_if(|(at, ..)| *at == tick) {
                pacer.push(paced(source, timestamp), start + ms(tick));
            }
            while let Some(frame) = pacer.pop_due(start + ms(tick)) {
                left.push((frame.source, frame.timestamp, tick));
            }
        }
        left
    }

    #[test]
    fn a_short_drone_reconnect_is_covered_by_the_held_frames() {
        for away in [200, 1_500, 2_400] {
            let left = pace_reconnect(away);
            assert_eq!(left.len(), 1_500);
            let gap = left.windows(2).map(|pair| pair[1].2 - pair[0].2).max();
            assert!(gap <= Some(40), "{away} ms away left a gap of {gap:?} ms");
            // The full delay is back in the end.
            let (_, timestamp, at) = left[left.len() - 1];
            let arrived = 299 * 33 + away + u64::from(timestamp);
            assert!(
                (2_999..=3_001).contains(&(at - arrived)),
                "{}",
                at - arrived
            );
        }
    }

    #[test]
    fn a_longer_drone_reconnect_shows_only_what_the_held_frames_cannot_cover() {
        let left = pace_reconnect(5_000);
        let gap = left.windows(2).map(|pair| pair[1].2 - pair[0].2).max();
        // Five seconds away, 2.5 of them covered.
        assert_eq!(gap, Some(2_500));
    }

    #[test]
    fn a_new_source_or_a_jump_starts_over() {
        let start = Instant::now();
        let mut pacer = Pacer::new(OUTPUT_DELAY);
        pacer.push(paced(1, 50_000), start);
        // The drone reconnected and its clock started over.
        pacer.push(paced(2, 10), start + ms(100));
        // Within one source, a timestamp a minute ahead.
        pacer.push(paced(2, 60_010), start + ms(200));
        assert_eq!(
            pacer.pop_due(start + ms(3_000)).map(|f| f.timestamp),
            Some(50_000)
        );
        assert_eq!(
            pacer.pop_due(start + ms(3_100)).map(|f| f.timestamp),
            Some(10)
        );
        assert!(pacer.pop_due(start + ms(3_199)).is_none());
        assert_eq!(
            pacer.pop_due(start + ms(3_200)).map(|f| f.timestamp),
            Some(60_010)
        );
        assert!(pacer.is_empty());
    }

    #[test]
    fn too_much_held_payload_leaves_at_once() {
        let start = Instant::now();
        let mut pacer = Pacer::new(OUTPUT_DELAY);
        let big: Arc<[u8]> = vec![0u8; PACER_MAX_BYTES].into();
        let frame = |timestamp| OutboundFrame {
            source: 1,
            sequence: 0,
            frame_type: FrameType::Video,
            timestamp,
            payload: Arc::clone(&big),
            arrived: start,
        };
        pacer.push(frame(0), start);
        assert!(pacer.pop_due(start).is_none());
        pacer.push(frame(33), start);
        assert!(pacer.pop_due(start).is_some());
        assert!(pacer.pop_due(start).is_none());
    }

    #[test]
    fn the_receiver_hands_out_frames_only_when_due() {
        let (sender, receiver) = mpsc::sync_channel(8);
        let mut pacer = Pacer::new(ms(100));
        sender.send(paced(1, 0)).unwrap();
        assert_eq!(
            next_paced_frame(&receiver, &mut pacer, ms(10)).err(),
            Some(mpsc::RecvTimeoutError::Timeout)
        );
        let started = Instant::now();
        let frame = loop {
            match next_paced_frame(&receiver, &mut pacer, ms(50)) {
                Ok(frame) => break frame,
                Err(error) => assert_eq!(error, mpsc::RecvTimeoutError::Timeout),
            }
        };
        assert_eq!(frame.timestamp, 0);
        assert!(started.elapsed() >= ms(60));
        // Held frames still come out after the ingest has gone; then it says so.
        sender.send(paced(1, 10)).unwrap();
        drop(sender);
        let frame = loop {
            if let Ok(frame) = next_paced_frame(&receiver, &mut pacer, ms(50)) {
                break frame;
            }
        };
        assert_eq!(frame.timestamp, 10);
        assert_eq!(
            next_paced_frame(&receiver, &mut pacer, ms(50)).err(),
            Some(mpsc::RecvTimeoutError::Disconnected)
        );
    }

    /// A paced frame of `kind`: 'A' audio, 'H' an AAC header, 'P' video, 'V' an AVC header.
    fn paced_kind(source: u64, kind: char, timestamp: u32) -> OutboundFrame {
        let (frame_type, payload): (FrameType, &[u8]) = match kind {
            'A' => (FrameType::Audio, &[0xAF, 0x01, 0x00]),
            'H' => (FrameType::Audio, &MIC_HEADER),
            'V' => (FrameType::Video, &NEW_VIDEO_HEADER),
            _ => (FrameType::Video, &[0x27, 0x01, 0x00]),
        };
        OutboundFrame {
            frame_type,
            payload: Arc::from(payload),
            ..paced(source, timestamp)
        }
    }

    /// Feeds `arrivals` (arrival ms, source, kind, source timestamp) and returns what left, in
    /// order: (kind, timestamp, when in ms).
    fn pace_kinds(arrivals: &[(u64, u64, char, u32)]) -> Vec<(char, u32, u64)> {
        let start = Instant::now();
        let mut pacer = Pacer::new(OUTPUT_DELAY);
        let mut left = Vec::new();
        let mut next = 0;
        let end = arrivals.iter().map(|(at, ..)| *at).max().unwrap_or(0) + 10_000;
        for tick in 0..=end {
            let now = start + ms(tick);
            while next < arrivals.len() && arrivals[next].0 == tick {
                let (_, source, kind, timestamp) = arrivals[next];
                pacer.push(paced_kind(source, kind, timestamp), now);
                next += 1;
            }
            while let Some(frame) = pacer.pop_due(now) {
                let kind = match frame.frame_type {
                    FrameType::Audio if is_audio_sequence_header(&frame.payload) => 'H',
                    FrameType::Audio => 'A',
                    FrameType::Video if is_video_sequence_header(&frame.payload) => 'V',
                    _ => 'P',
                };
                left.push((kind, frame.timestamp, tick));
            }
        }
        left
    }

    /// 30 fps video whose frames filmed in `pause` arrive when it ends, and the phone's
    /// microphone (AAC at 48 kHz, ~21 ms a frame) arriving on time throughout.
    fn microphone_and_paused_video(pause: std::ops::Range<u64>) -> Vec<(u64, u64, char, u32)> {
        let mut arrivals = Vec::new();
        for i in 0..240u64 {
            let filmed = i * 33;
            let arrived = if pause.contains(&filmed) {
                pause.end
            } else {
                filmed
            };
            arrivals.push((arrived, 1, 'P', filmed as u32));
        }
        for i in 0..375u64 {
            let filmed = i * 1024 / 48;
            arrivals.push((filmed, 1, 'A', filmed as u32));
        }
        arrivals.sort_by_key(|(arrived, ..)| *arrived);
        arrivals
    }

    #[test]
    fn with_the_microphone_on_a_wifi_pause_still_never_reaches_the_platform() {
        for pause in [2_000..3_000, 2_000..4_500] {
            let left = pace_kinds(&microphone_and_paused_video(pause.clone()));
            assert_eq!(left.len(), 240 + 375, "{pause:?}");
            // Every frame, video and sound, leaves exactly the delay after it was filmed: the
            // late video does not wait behind sound filmed after it.
            for (kind, timestamp, at) in &left {
                assert_eq!(*at, u64::from(*timestamp) + 3_000, "{kind} {pause:?}");
            }
            let video: Vec<_> = left.iter().filter(|(kind, ..)| *kind == 'P').collect();
            let longest_gap = video.windows(2).map(|w| w[1].2 - w[0].2).max().unwrap();
            assert!(longest_gap <= 34, "{longest_gap} ms {pause:?}");
        }
    }

    #[test]
    fn audio_and_video_pass_each_other_but_never_their_own_kind() {
        let left = pace_kinds(&[
            (0, 1, 'P', 0),
            (100, 1, 'A', 100),
            (200, 1, 'P', 200),
            (300, 1, 'A', 300),
            // Late, and filmed before all of the above but the first.
            (310, 1, 'P', 50),
            (320, 1, 'A', 60),
        ]);
        let order: Vec<_> = left.iter().map(|(kind, ts, _)| (*kind, *ts)).collect();
        // Video 50 passes audio 300 but stops at video 200; audio 60 stops at audio 300.
        assert_eq!(
            order,
            vec![
                ('P', 0),
                ('A', 100),
                ('P', 200),
                ('P', 50),
                ('A', 300),
                ('A', 60)
            ]
        );
    }

    #[test]
    fn codec_headers_and_a_new_source_keep_their_place() {
        // A late frame cannot pass a codec header of either kind.
        let left = pace_kinds(&[
            (0, 1, 'P', 0),
            (100, 1, 'A', 1_000),
            (110, 1, 'V', 1_000),
            (120, 1, 'P', 100),
            (130, 1, 'H', 1_100),
            (140, 1, 'P', 140),
        ]);
        let order: Vec<_> = left.iter().map(|(kind, ts, _)| (*kind, *ts)).collect();
        assert_eq!(
            order,
            vec![
                ('P', 0),
                ('A', 1_000),
                ('V', 1_000),
                ('P', 100),
                ('H', 1_100),
                ('P', 140)
            ]
        );
        // Nor a frame of another source, even one due later (it came early on its timeline).
        let left = pace_kinds(&[(0, 1, 'A', 0), (0, 1, 'A', 400), (0, 2, 'P', 0)]);
        let order: Vec<_> = left.iter().map(|(kind, ts, _)| (*kind, *ts)).collect();
        assert_eq!(order, vec![('A', 0), ('A', 400), ('P', 0)]);
    }

    /// What the local platform received, in order.
    static PLATFORM_FRAMES: Mutex<Vec<Vec<u8>>> = Mutex::new(Vec::new());
    /// When each of PLATFORM_FRAMES arrived, and its RTMP timestamp.
    static PLATFORM_ARRIVALS: Mutex<Vec<(Instant, u32)>> = Mutex::new(Vec::new());
    /// One local platform at a time, as they share PLATFORM_FRAMES.
    static PLATFORM_LOCK: Mutex<()> = Mutex::new(());

    fn record_platform_frame(frame: &Frame) {
        let payload = if frame.size == 0 || frame.data.is_null() {
            Vec::new()
        } else {
            // SAFETY: librtmp2 keeps the frame data valid during this callback.
            unsafe { std::slice::from_raw_parts(frame.data, frame.size as usize) }.to_vec()
        };
        let mut frames = PLATFORM_FRAMES.lock().unwrap();
        frames.push(payload);
        PLATFORM_ARRIVALS
            .lock()
            .unwrap()
            .push((Instant::now(), frame.timestamp));
    }

    /// A local RTMP server in place of a platform; stops when dropped.
    struct LocalPlatform {
        port: u16,
        url: String,
        stop: Arc<AtomicBool>,
        thread: Option<JoinHandle<()>>,
    }

    impl LocalPlatform {
        fn start() -> Self {
            let port = std::net::TcpListener::bind("127.0.0.1:0")
                .and_then(|listener| listener.local_addr())
                .unwrap()
                .port();
            Self::start_on(port)
        }

        fn start_on(port: u16) -> Self {
            PLATFORM_FRAMES.lock().unwrap().clear();
            PLATFORM_ARRIVALS.lock().unwrap().clear();
            let stop = Arc::new(AtomicBool::new(false));
            let (ready, started) = mpsc::channel();
            let thread = {
                let stop = Arc::clone(&stop);
                thread::spawn(move || {
                    let mut server = Server::new(ServerConfig {
                        max_connections: 4,
                        chunk_size: 4096,
                        tls_enabled: 0,
                        tls_cert_file: ptr::null(),
                        tls_key_file: ptr::null(),
                        tls_ca_file: ptr::null(),
                        tls_insecure: 0,
                        max_pending_tls_per_addr: 0,
                        max_connections_per_addr: 2,
                    })
                    .unwrap();
                    server.on_publish_cb = Some(|_, _, _| true);
                    server.on_frame_cb = Some(record_platform_frame);
                    server.listen(&format!("127.0.0.1:{port}")).unwrap();
                    ready.send(()).unwrap();
                    while !stop.load(Ordering::Acquire) {
                        server.poll(1).unwrap();
                    }
                    server.stop();
                })
            };
            started.recv().unwrap();
            Self {
                port,
                url: format!("rtmp://127.0.0.1:{port}/live"),
                stop,
                thread: Some(thread),
            }
        }

        /// The sequences of the test media received (see `media`), once `last` is among them
        /// or after ten seconds.
        fn received_through(&self, last: u64) -> Vec<u64> {
            let deadline = Instant::now() + Duration::from_secs(10);
            loop {
                let received: Vec<u64> = PLATFORM_FRAMES
                    .lock()
                    .unwrap()
                    .iter()
                    .filter(|payload| payload.len() >= 10 && payload[1] == 1)
                    .map(|payload| {
                        u64::from_be_bytes(payload[payload.len() - 8..].try_into().unwrap())
                    })
                    .collect();
                if received.contains(&last) || Instant::now() >= deadline {
                    return received;
                }
                thread::sleep(ms(20));
            }
        }
    }

    impl Drop for LocalPlatform {
        fn drop(&mut self) {
            self.stop.store(true, Ordering::Release);
            if let Some(thread) = self.thread.take() {
                let _ = thread.join();
            }
        }
    }

    /// An output thread sending to `url`, fed by the test instead of the ingest.
    struct TestOutput {
        output: Arc<Output>,
        sender: SyncSender<OutboundFrame>,
        stop: Arc<AtomicBool>,
        thread: JoinHandle<()>,
    }

    impl TestOutput {
        fn start(url: &str) -> Self {
            Self::start_with_delay(url, OUTPUT_DELAY)
        }

        fn start_with_delay(url: &str, delay: Duration) -> Self {
            let output = Arc::new(Output::new("test", false));
            let mut destination = build_destination(url, "test-key-1234", "").unwrap();
            destination.delay = delay;
            let (sender, receiver) = mpsc::sync_channel(64);
            let stop = Arc::new(AtomicBool::new(false));
            let mut bootstrap = MediaBootstrap::default();
            bootstrap.observe(FrameType::Video, &[0x17, 0x00, 0x00, 0x00, 0x00]);
            bootstrap.observe(FrameType::Audio, &[0xAF, 0x00, 0x12, 0x10]);
            let thread = {
                let output = Arc::clone(&output);
                let stop = Arc::clone(&stop);
                thread::spawn(move || {
                    run_outbound(output, destination, receiver, stop, bootstrap, 1)
                })
            };
            Self {
                output,
                sender,
                stop,
                thread,
            }
        }

        fn send(&self, frames: &[(u64, char)]) {
            for &(sequence, kind) in frames {
                self.sender.send(media(sequence, kind)).unwrap();
            }
        }

        fn finish(self) {
            self.stop.store(true, Ordering::Release);
            drop(self.sender);
            self.thread.join().unwrap();
        }
    }

    /// Frame `sequence` of a test stream, 20 ms apart: 'K' keyframe, 'P' other video, 'A'
    /// audio, 'H' an AAC header other than the drone's (the phone microphone's), 'V' an AVC
    /// header other than the one the output started with (DJI Fly changed its encoder). The payload
    /// ends with the sequence, so the platform's copy can be told apart. Keyframes are 20 kB,
    /// several chunks of OUTPUT_CHUNK_SIZE.
    fn media(sequence: u64, kind: char) -> OutboundFrame {
        let (frame_type, mut payload) = match kind {
            'K' => (FrameType::Video, vec![0x17, 0x01, 0x00, 0x00, 0x00]),
            'P' => (FrameType::Video, vec![0x27, 0x01, 0x00, 0x00, 0x00]),
            'H' => (FrameType::Audio, MIC_HEADER.to_vec()),
            'V' => (FrameType::Video, NEW_VIDEO_HEADER.to_vec()),
            _ => (FrameType::Audio, vec![0xAF, 0x01]),
        };
        if kind == 'K' {
            payload.extend((0..20_000u32).map(|value| value as u8));
        }
        payload.extend(sequence.to_be_bytes());
        OutboundFrame {
            source: 1,
            sequence,
            frame_type,
            timestamp: sequence as u32 * 20,
            payload: payload.into(),
            arrived: Instant::now(),
        }
    }

    #[test]
    fn after_a_loss_a_new_connection_starts_at_a_keyframe_from_after_it() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        // Frame 6 was lost while the connection was being made. Keyframe 1 is older than the
        // hole: the P-frames after it would point at a frame the platform never got.
        output.output.lose(6);
        output.send(&[
            (1, 'K'),
            (2, 'A'),
            (3, 'P'),
            (4, 'A'),
            (5, 'P'),
            (7, 'A'),
            (8, 'P'),
            (9, 'A'),
            (10, 'K'),
            (11, 'A'),
            (12, 'P'),
        ]);
        assert_eq!(platform.received_through(12), vec![10, 11, 12]);
        // The black box tells the two kinds of skipped frames apart: the loss itself and the
        // backlog before it (1-5), then what came before keyframe 10 (7-9).
        let drops = output.output.drop_counts();
        assert_eq!(drops.lost, 6);
        assert_eq!(drops.keyframe_wait, 3);
        assert_eq!(drops.congestion + drops.offline + drops.other, 0);
        output.finish();
    }

    #[test]
    fn the_black_box_sees_keyframe_intervals_and_ongoing_gaps() {
        let start = Instant::now();
        let mut health = IngestHealth::default();
        health.source_started(start);
        health.video_frame(start, 1_000, true);
        health.video_frame(start + ms(33), 1_033, false);
        health.video_frame(start + ms(1_000), 3_000, true);
        let window = health.take_window(start + ms(1_000));
        assert_eq!(window.video_frames, 3);
        assert_eq!(window.keyframe_intervals_ms, vec![2_000]);
        assert_eq!(window.longest_gap, ms(967));
        assert_eq!(window.last_video, Some((3_000, start + ms(1_000))));
        // Nothing since: the freeze shows in the next row while it lasts.
        let window = health.take_window(start + ms(2_500));
        assert_eq!(window.video_frames, 0);
        assert_eq!(window.longest_gap, ms(1_500));
        // A new source has no interval to its first keyframe.
        health.source_started(start + ms(3_000));
        health.video_frame(start + ms(3_100), 50, true);
        assert!(health
            .take_window(start + ms(3_100))
            .keyframe_intervals_ms
            .is_empty());
    }

    #[test]
    fn a_loss_on_a_live_connection_drops_the_backlog_and_resumes_video_after_the_hole() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A'), (3, 'P')]);
        assert_eq!(platform.received_through(3), vec![1, 2, 3]);
        // The output fell behind: by the time it reads 4 to 8, frame 9 is already lost.
        output.output.lose(9);
        output.send(&[
            (4, 'A'),
            (5, 'K'),
            (6, 'A'),
            (7, 'P'),
            (8, 'A'),
            (10, 'A'),
            (11, 'P'),
            (12, 'A'),
            (13, 'K'),
            (14, 'A'),
            (15, 'P'),
        ]);
        // Audio goes on right after the hole; video waits for keyframe 13.
        assert_eq!(
            platform.received_through(15),
            vec![1, 2, 3, 10, 12, 13, 14, 15]
        );
        output.finish();
    }

    /// The start of the microphone's AAC header in the test stream (see `media`).
    const MIC_HEADER: [u8; 4] = [0xAF, 0x00, 0x11, 0x90];

    /// The AAC header in force when the platform got audio frame `sequence`: the last header
    /// before it, by its first bytes.
    fn audio_header_before(sequence: u64) -> Option<Vec<u8>> {
        let frames = PLATFORM_FRAMES.lock().unwrap();
        let at = frames.iter().position(|payload| {
            payload.len() == 10
                && payload[..2] == [0xAF, 0x01]
                && payload[2..] == sequence.to_be_bytes()
        })?;
        frames[..at]
            .iter()
            .rev()
            .find(|payload| is_audio_sequence_header(payload))
            .map(|payload| payload[..4].to_vec())
    }

    #[test]
    fn a_microphone_header_skipped_before_the_first_keyframe_is_sent_again() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        // A new connection waits for a keyframe; the microphone switched on meanwhile.
        output.send(&[(1, 'P'), (2, 'H'), (3, 'A'), (4, 'K'), (5, 'A'), (6, 'P')]);
        assert_eq!(platform.received_through(6), vec![4, 5, 6]);
        assert_eq!(audio_header_before(5), Some(MIC_HEADER.to_vec()));
        output.finish();
    }

    #[test]
    fn a_microphone_header_queued_before_a_loss_is_sent_again() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        // The header (3) is part of the backlog dropped after loss 4.
        output.output.lose(4);
        output.send(&[(3, 'H'), (5, 'A'), (6, 'K'), (7, 'A')]);
        assert_eq!(platform.received_through(7), vec![1, 2, 5, 6, 7]);
        assert_eq!(audio_header_before(5), Some(MIC_HEADER.to_vec()));
        output.finish();
    }

    #[test]
    fn a_microphone_header_lost_to_a_full_queue_is_still_applied() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        // What send_to_outputs does when the queue has no room for the header (frame 3).
        let header = media(3, 'H').payload;
        output.output.lose(3);
        output.output.lose_header(FrameType::Audio, 1, 3, header);
        output.send(&[(4, 'A'), (5, 'K'), (6, 'A')]);
        assert_eq!(platform.received_through(6), vec![1, 2, 4, 5, 6]);
        assert_eq!(audio_header_before(4), Some(MIC_HEADER.to_vec()));
        // The drone's own audio before the switch still had the drone's header.
        assert_eq!(audio_header_before(2), Some(vec![0xAF, 0x00, 0x12, 0x10]));
        output.finish();
    }

    #[test]
    fn a_lost_microphone_header_survives_late_video_passing_the_audio() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        let header = media(3, 'H').payload;
        output.output.lose(3);
        output.output.lose_header(FrameType::Audio, 1, 3, header);
        // Video 5, filmed before audio 4, goes ahead of it in the pacer.
        let mut frames = [media(4, 'A'), media(5, 'P'), media(6, 'K'), media(7, 'A')];
        for (frame, timestamp) in frames.iter_mut().zip([4_200, 4_100, 4_300, 4_320]) {
            frame.timestamp = timestamp;
        }
        for frame in frames {
            output.sender.send(frame).unwrap();
        }
        // Video waits for keyframe 6 after the loss; audio 4 already has the microphone's header.
        assert_eq!(platform.received_through(7), vec![1, 2, 4, 6, 7]);
        assert_eq!(audio_header_before(4), Some(MIC_HEADER.to_vec()));
        assert_eq!(audio_header_before(7), Some(MIC_HEADER.to_vec()));
        output.finish();
    }

    #[test]
    fn the_final_drain_keeps_a_lost_microphone_header_after_the_audio_before_it() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        // Audio 4 with the drone's header, the microphone's header (5) lost to a full queue,
        // then video 6, filmed before audio 4, which goes ahead of it in the pacer.
        let mut audio = media(4, 'A');
        audio.timestamp = 3_200;
        output.sender.send(audio).unwrap();
        output.output.lose(5);
        output
            .output
            .lose_header(FrameType::Audio, 1, 5, media(5, 'H').payload);
        let mut video = media(6, 'P');
        video.timestamp = 3_100;
        output.sender.send(video).unwrap();
        // "End broadcast" before either is due: the drain sends what it holds.
        output.finish();
        assert_eq!(platform.received_through(4), vec![1, 2, 4]);
        // Video 6 must not have adopted the microphone's header for audio 4.
        assert_eq!(audio_header_before(4), Some(vec![0xAF, 0x00, 0x12, 0x10]));
    }

    #[test]
    fn with_the_microphone_on_a_real_platform_gets_no_gap_from_a_wifi_pause() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        // 6 s of 30 fps video with a 2.5 s Wi-Fi pause, and the microphone throughout.
        const VIDEO: u64 = 180;
        const AUDIO: u64 = 282;
        let video_ts = |i: u64| i * 1_000 / 30;
        let audio_ts = |i: u64| i * 1_024 / 48;
        // Video filmed during the pause arrives when it ends.
        let video_arrives = |i: u64| match video_ts(i) {
            filmed @ 2_000..4_500 => filmed.max(4_500),
            filmed => filmed,
        };
        let mut sequence = 0;
        let (mut video, mut audio) = (0, 0);
        let start = Instant::now();
        while video < VIDEO || audio < AUDIO {
            let now = start.elapsed().as_millis() as u64;
            while video < VIDEO && now >= video_arrives(video) {
                sequence += 1;
                let mut frame = media(sequence, if video % 30 == 0 { 'K' } else { 'P' });
                frame.timestamp = video_ts(video) as u32;
                output.sender.send(frame).unwrap();
                video += 1;
            }
            while audio < AUDIO && now >= audio_ts(audio) {
                sequence += 1;
                let mut frame = media(sequence, 'A');
                frame.timestamp = audio_ts(audio) as u32;
                output.sender.send(frame).unwrap();
                audio += 1;
            }
            thread::sleep(ms(1));
        }
        let received = platform.received_through(sequence);
        assert_eq!(received.len() as u64, VIDEO + AUDIO);
        // (is video, sequence, arrival, RTMP timestamp) for every test frame the platform got.
        let arrivals: Vec<(bool, u64, Instant, u32)> = {
            let frames = PLATFORM_FRAMES.lock().unwrap();
            let at = PLATFORM_ARRIVALS.lock().unwrap();
            frames
                .iter()
                .zip(at.iter())
                .filter(|(payload, _)| payload.len() >= 10 && payload[1] == 1)
                .map(|(payload, (at, timestamp))| {
                    let sequence =
                        u64::from_be_bytes(payload[payload.len() - 8..].try_into().unwrap());
                    (payload[0] != 0xAF, sequence, *at, *timestamp)
                })
                .collect()
        };
        for is_video in [true, false] {
            let kind: Vec<_> = arrivals.iter().filter(|(v, ..)| *v == is_video).collect();
            assert_eq!(kind.len() as u64, if is_video { VIDEO } else { AUDIO });
            assert!(kind.windows(2).all(|w| w[1].1 > w[0].1), "out of order");
            assert!(
                kind.windows(2).all(|w| w[1].3 > w[0].3),
                "RTMP timestamps went back"
            );
        }
        let video: Vec<_> = arrivals.iter().filter(|(v, ..)| *v).collect();
        // Past the connection's start, consecutive video frames reach the platform at the pace
        // they were filmed, across the pause too.
        let longest_gap = video[10..]
            .windows(2)
            .map(|w| w[1].2.duration_since(w[0].2))
            .max()
            .unwrap();
        assert!(longest_gap < ms(200), "{longest_gap:?}");
        output.finish();
    }

    /// The start of the AVC header of DJI Fly's new encoder settings (see `media`).
    const NEW_VIDEO_HEADER: [u8; 6] = [0x17, 0x00, 0x00, 0x00, 0x00, 0x32];

    /// The first bytes of every AVC header the platform got before keyframe `sequence`.
    fn video_headers_before(sequence: u64) -> Vec<Vec<u8>> {
        let frames = PLATFORM_FRAMES.lock().unwrap();
        let at = frames
            .iter()
            .position(|payload| {
                payload.len() > 20_000
                    && payload[..2] == [0x17, 0x01]
                    && payload[payload.len() - 8..] == sequence.to_be_bytes()
            })
            .expect("the keyframe never arrived");
        frames[..at]
            .iter()
            // AVC (codec 7), not the AAC headers in between.
            .filter(|payload| payload[0] & 0x0F == 7 && is_video_sequence_header(payload))
            .map(|payload| payload[..payload.len().min(6)].to_vec())
            .collect()
    }

    #[test]
    fn a_video_header_lost_to_a_full_queue_comes_before_the_next_keyframe() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        // DJI Fly changed its encoder while the queue was full: its new header (3) was lost.
        let header = media(3, 'V').payload;
        output.output.lose(3);
        output.output.lose_header(FrameType::Video, 1, 3, header);
        output.send(&[(4, 'A'), (5, 'P'), (6, 'K'), (7, 'A')]);
        assert_eq!(platform.received_through(7), vec![1, 2, 4, 6, 7]);
        let headers = video_headers_before(6);
        assert_eq!(headers.last(), Some(&NEW_VIDEO_HEADER.to_vec()));
        output.finish();
    }

    #[test]
    fn a_video_header_skipped_while_waiting_for_a_keyframe_is_sent_with_it() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        // A new connection waits for a keyframe; DJI Fly changed its encoder meanwhile.
        output.send(&[(1, 'P'), (2, 'V'), (3, 'A'), (4, 'K'), (5, 'P')]);
        assert_eq!(platform.received_through(5), vec![4, 5]);
        let headers = video_headers_before(4);
        assert_eq!(headers.last(), Some(&NEW_VIDEO_HEADER.to_vec()));
        output.finish();
    }

    #[test]
    fn a_video_header_that_arrives_in_order_is_sent_once() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'V'), (3, 'K'), (4, 'P')]);
        assert_eq!(platform.received_through(4), vec![1, 3, 4]);
        // The output's own at connect, then DJI Fly's new one; no copy of it before 3.
        let headers = video_headers_before(3);
        assert_eq!(headers.len(), 2);
        assert_eq!(headers[1], NEW_VIDEO_HEADER.to_vec());
        output.finish();
    }

    #[test]
    fn a_video_header_with_an_old_timestamp_still_reaches_the_last_keyframe() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A')]);
        assert_eq!(platform.received_through(2), vec![1, 2]);
        // Audio due a while from now holds what follows in the pacer (it lets frames go in
        // order), so stopping leaves all of it to the final drain: DJI Fly's new header with
        // timestamp 0, before the output's start, which the platform cannot take as it is, then
        // keyframe 5.
        let mut held = media(3, 'A');
        held.timestamp = 4_000;
        let mut header = media(4, 'V');
        header.timestamp = 0;
        let mut keyframe = media(5, 'K');
        keyframe.timestamp = 4_020;
        for frame in [held, header, keyframe] {
            output.sender.send(frame).unwrap();
        }
        output.finish();
        assert_eq!(platform.received_through(5), vec![1, 2, 3, 5]);
        let headers = video_headers_before(5);
        assert_eq!(headers.last(), Some(&NEW_VIDEO_HEADER.to_vec()));
    }

    #[test]
    fn the_upload_warning_ends_quietly_without_a_connection() {
        let output = Output::new("gone", false);
        output.set_uplink_short(true);
        output.clear_uplink_short();
        assert!(!output.snapshot().uplink_short);
        // An output added again under the same id is another one for the black box.
        assert_ne!(output.serial, Output::new("gone", false).serial);
    }

    /// Runs `seconds` one-second steps of `watch`: `offered` kB in, `sent` kB out, congested
    /// or not; the verdict after each step that changed it.
    fn uplink_steps(
        watch: &mut UplinkWatch,
        start: &mut Instant,
        seconds: usize,
        offered: u64,
        sent: u64,
        congested: bool,
    ) -> Vec<bool> {
        let mut changes = Vec::new();
        for _ in 0..seconds {
            watch.offered(offered as usize * 1024);
            watch.sent(sent * 1024);
            if congested {
                watch.congested();
            }
            *start += Duration::from_secs(1);
            changes.extend(watch.tick(*start));
        }
        changes
    }

    #[test]
    fn the_upload_warning_needs_a_sustained_shortfall_and_a_quiet_window_to_clear() {
        let mut now = Instant::now();
        let mut watch = UplinkWatch::new(now);
        // A healthy link with the odd congested second: no warning.
        assert!(uplink_steps(&mut watch, &mut now, 5, 700, 700, false).is_empty());
        assert!(uplink_steps(&mut watch, &mut now, 2, 700, 650, true).is_empty());
        assert!(uplink_steps(&mut watch, &mut now, 10, 700, 690, false).is_empty());
        // Congested most of the time but still sending nearly all of it (a burst): no warning.
        assert!(uplink_steps(&mut watch, &mut now, 10, 700, 650, true).is_empty());
        assert!(uplink_steps(&mut watch, &mut now, 10, 700, 700, false).is_empty());
        // The retest of 2026-12-08: 6.3 Mbit/s in, 1.9 out, congested nearly every second.
        let changes = uplink_steps(&mut watch, &mut now, 10, 790, 240, true);
        assert_eq!(changes, vec![true]);
        // It stays on while any second of the window is still congested...
        assert!(uplink_steps(&mut watch, &mut now, 9, 300, 300, false).is_empty());
        // ...and clears after a whole window without congestion.
        assert_eq!(
            uplink_steps(&mut watch, &mut now, 1, 300, 300, false),
            vec![false]
        );
    }

    #[test]
    fn congestion_flapping_is_counted_not_logged() {
        let output = Output::new("flaps", false);
        output.set_status("forwarding");
        for _ in 0..3 {
            output.set_status("congested");
            output.set_status("forwarding");
        }
        assert_eq!(output.congested_times.load(Ordering::Relaxed), 3);
        output.set_uplink_short(true);
        output.set_uplink_short(true);
        assert!(output.snapshot().uplink_short);
    }

    #[test]
    fn the_input_rate_counts_video_frames_and_sees_audio_without_video() {
        let start = Instant::now();
        let mut rate = InputRate::new(start);
        VIDEO_FRAMES.fetch_add(100, Ordering::Relaxed);
        AUDIO_FRAMES.fetch_add(5, Ordering::Relaxed);
        let (fps, audio) = rate.sample(start + ms(2_000), true);
        // Other tests count frames too: at least the 100 of this one over two seconds.
        assert!(fps >= 50.0, "{fps}");
        assert!(audio);
        // The rate stands until the next interval, and a quiet moment of audio is not an end.
        assert_eq!(rate.sample(start + ms(2_250), true), (fps, true));
        // Other tests may add audio frames meanwhile; a long silence is only seen without them.
        if !rate.sample(start + ms(3_500), true).1 {
            assert!(!rate.sample(start + ms(3_750), true).1);
        }
        // Without a publisher, nothing.
        assert_eq!(rate.sample(start + ms(4_000), false), (0.0, false));
    }

    #[test]
    fn a_lost_header_of_a_newer_source_waits_for_that_source() {
        let slot = LostHeaderSlot::default();
        let header: Arc<[u8]> = Arc::from(&MIC_HEADER[..]);
        slot.lose(2, 10, Arc::clone(&header));
        // Frames of source 1 still paced: not theirs, and not to be thrown away.
        assert!(slot.take(1, 11).is_none());
        // Source 2's frames before the loss neither.
        assert!(slot.take(2, 9).is_none());
        assert_eq!(slot.take(2, 11).as_deref(), Some(&MIC_HEADER[..]));
        assert!(slot.take(2, 12).is_none());
        // One of an older source is dropped.
        slot.lose(1, 5, header);
        assert!(slot.take(2, 13).is_none());
        assert!(slot.take(1, 6).is_none());
    }

    #[test]
    fn a_dead_connection_is_noticed_while_every_due_frame_is_skipped() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        // Three seconds of video without a keyframe: after connecting, every frame that comes
        // due is skipped, back to back, and none arrives meanwhile to wake the output up.
        let frames: Vec<(u64, char)> = (1..=150).map(|sequence| (sequence, 'P')).collect();
        output.send(&frames);
        let deadline = Instant::now() + Duration::from_secs(10);
        while output.output.dropped_frames.load(Ordering::Relaxed) == 0 {
            assert!(Instant::now() < deadline, "no frame came due");
            thread::sleep(ms(5));
        }
        thread::sleep(ms(300));
        drop(platform);
        let lost_at = Instant::now();
        while output.output.reconnect_attempts.load(Ordering::Relaxed) == 0 {
            assert!(
                lost_at.elapsed() < Duration::from_secs(5),
                "the dead connection was never noticed"
            );
            thread::sleep(ms(5));
        }
        // Noticed long before the skipped frames ran out (about 2.7 s later).
        assert!(
            lost_at.elapsed() < ms(1_000),
            "noticed only after {:?}",
            lost_at.elapsed()
        );
        assert!(output.output.dropped_frames.load(Ordering::Relaxed) < 150);
        output.finish();
    }

    #[test]
    fn the_send_delay_counts_from_the_frame_reaching_the_relay() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start(&platform.url);
        output.send(&[(1, 'K'), (2, 'A'), (3, 'P')]);
        assert_eq!(platform.received_through(3), vec![1, 2, 3]);
        let snapshot = output.output.snapshot();
        let held = u64::try_from(OUTPUT_DELAY.as_millis()).unwrap();
        // Held by the pacer for OUTPUT_DELAY, then written at once to a local platform.
        assert!(
            (held..held + 2_000).contains(&snapshot.send_delay_ms),
            "{}",
            snapshot.send_delay_ms
        );
        assert!(snapshot.max_send_delay_ms >= snapshot.send_delay_ms);
        let json = serde_json::to_value(&snapshot).unwrap();
        assert!(json.get("sendDelayMs").is_some());
        assert!(json.get("maxSendDelayMs").is_some());
        output.finish();
    }

    #[test]
    fn the_app_may_shorten_the_output_delay_within_limits() {
        assert_eq!(output_delay(0), OUTPUT_DELAY);
        assert_eq!(output_delay(3_000), OUTPUT_DELAY);
        assert_eq!(output_delay(2_000), Duration::from_secs(2));
        assert_eq!(output_delay(1_000), MIN_OUTPUT_DELAY);
        assert_eq!(output_delay(1), MIN_OUTPUT_DELAY);
        assert_eq!(output_delay(60_000), OUTPUT_DELAY);
        let destination = build_destination("rtmp://example.com/live", "key-1234", "").unwrap();
        assert_eq!(destination.delay, OUTPUT_DELAY);
    }

    #[test]
    fn a_shorter_output_delay_sends_sooner() {
        let _one_platform = PLATFORM_LOCK
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let platform = LocalPlatform::start();
        let output = TestOutput::start_with_delay(&platform.url, MIN_OUTPUT_DELAY);
        output.send(&[(1, 'K'), (2, 'A'), (3, 'P')]);
        assert_eq!(platform.received_through(3), vec![1, 2, 3]);
        let sent_after = output.output.snapshot().send_delay_ms;
        let held = u64::try_from(MIN_OUTPUT_DELAY.as_millis()).unwrap();
        let default = u64::try_from(OUTPUT_DELAY.as_millis()).unwrap();
        assert!((held..default).contains(&sent_after), "{sent_after}");
        output.finish();
    }

    #[test]
    fn congestion_never_drops_codec_headers() {
        let video_header = [0x17, 0x00, 0x00, 0x00, 0x00];
        let audio_header = [0xAF, 0x00, 0x12, 0x10];
        let audio = [0xAF, 0x01, 0x21];
        let inter = [0x27, 0x01, 0x00, 0x00, 0x00];
        let limit = 1_000;
        let far_behind = limit * 3;
        let mut skipping = true;
        // The phone microphone's AAC header comes once; losing it would leave its sound
        // undecodable for the rest of the broadcast.
        assert!(!congestion_drop(
            FrameType::Audio,
            &audio_header,
            &mut skipping,
            far_behind,
            limit
        ));
        assert!(!congestion_drop(
            FrameType::Video,
            &video_header,
            &mut skipping,
            far_behind,
            limit
        ));
        // Ordinary audio and video still give way.
        assert!(congestion_drop(
            FrameType::Audio,
            &audio,
            &mut skipping,
            far_behind,
            limit
        ));
        assert!(congestion_drop(
            FrameType::Video,
            &inter,
            &mut skipping,
            far_behind,
            limit
        ));
        assert!(skipping);
        // Audio below twice the limit goes on while video waits.
        assert!(!congestion_drop(
            FrameType::Audio,
            &audio,
            &mut skipping,
            limit + 1,
            limit
        ));
    }

    #[test]
    fn snapshot_is_valid_json() {
        let parsed: serde_json::Value = serde_json::from_str(&snapshot_json()).unwrap();
        assert!(parsed.get("status").is_some());
        assert!(parsed.get("receivedBytes").is_some());
        assert!(parsed
            .get("outputs")
            .is_some_and(serde_json::Value::is_array));
    }
}
