//! Records what DJI Fly sends, with the sound the platforms get, as MP4 files on the phone. The
//! media is copied as it is, never encoded again, and does not depend on the upload.
//!
//! The app starts and stops a recording and provides the files, as only it can put them in the
//! phone's gallery: whenever `needsFile` in [`status_json`] is true it hands over another one with
//! [`add_file`]. One is kept in reserve, because a new file begins when the picture's or the
//! sound's format changes (DJI Fly switches quality, the phone's microphone goes on or off):
//! common players only follow one format per file.

use crate::{
    is_audio_sequence_header, is_video_keyframe, is_video_sequence_header, mp4, source_bootstrap,
    MediaBootstrap, OutboundFrame, SOURCE_GENERATION,
};
use librtmp2::types::FrameType;
use serde::Serialize;
use std::fs::File;
use std::io;
use std::os::fd::AsRawFd;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, RwLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

/// Several seconds of stream, for storage that pauses now and then.
const QUEUE_CAPACITY: usize = 1024;
/// A recording ends when the phone has less free space than this.
const MIN_FREE_BYTES: u64 = 500 * 1024 * 1024;
/// How often written media is handed to the system and the free space is checked: at most this
/// much is lost when the app is killed.
const FLUSH_INTERVAL: Duration = Duration::from_secs(1);
/// While the drone is away the recording stands still for at most this long.
const MAX_SOURCE_GAP_MS: i64 = 1_000;
/// A step in the drone's timestamps larger than this is not a pause but a new timeline.
const TIMELINE_JUMP_MS: i64 = 5_000;
/// One frame.
const FRAME_MS: i64 = 33;

struct Recorder {
    sender: SyncSender<OutboundFrame>,
    stop: Arc<AtomicBool>,
    thread: JoinHandle<()>,
}

/// The recording that is running.
static RECORDER: RwLock<Option<Recorder>> = RwLock::new(None);
static STATUS: Mutex<Status> = Mutex::new(Status::new());
/// A file the app provided and the recording has not begun to use.
static SPARE: Mutex<Option<Target>> = Mutex::new(None);
/// Sequence of the newest frame the full queue had no room for.
static LOST_THROUGH: AtomicU64 = AtomicU64::new(0);

struct Target {
    name: String,
    media: File,
    index: File,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct Status {
    /// "off", "waiting" (no picture or no file yet), "recording", "storage_full" or "failed".
    state: &'static str,
    needs_file: bool,
    /// Length of what was recorded since the start, over all files.
    recorded_ms: u64,
    /// The files that are done with, in order.
    files: Vec<FileReport>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct FileReport {
    /// The name the app gave with the file.
    name: String,
    /// Length of the video; 0 for a file that holds none and can be deleted.
    duration_ms: u64,
    /// The file could not be completed. Its index file is still there for [`recover`].
    failed: bool,
}

impl Status {
    const fn new() -> Self {
        Self {
            state: "off",
            needs_file: false,
            recorded_ms: 0,
            files: Vec::new(),
        }
    }
}

fn locked<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Starts recording; one that runs is ended first.
pub fn start() -> Result<(), String> {
    stop();
    *locked(&STATUS) = Status {
        state: "waiting",
        needs_file: true,
        ..Status::new()
    };
    LOST_THROUGH.store(0, Ordering::Relaxed);
    let (sender, receiver) = mpsc::sync_channel(QUEUE_CAPACITY);
    let stop = Arc::new(AtomicBool::new(false));
    // As attach_destination: every frame is in the headers, the queue, or both.
    let bootstrap = source_bootstrap()
        .lock()
        .map_err(|_| "state_lock_failed".to_owned())?;
    let headers = bootstrap.clone();
    let source = SOURCE_GENERATION.load(Ordering::Relaxed);
    let thread = {
        let stop = Arc::clone(&stop);
        thread::Builder::new()
            .name("dji-recording".to_owned())
            .spawn(move || run(&receiver, &stop, &headers, source))
            .map_err(|error| format!("thread_failed: {error}"))?
    };
    *RECORDER.write().unwrap_or_else(PoisonError::into_inner) = Some(Recorder {
        sender,
        stop,
        thread,
    });
    drop(bootstrap);
    crate::diagnostics::event("recording_started", String::new());
    Ok(())
}

/// Ends the recording and completes its file; [`status_json`] then lists every file.
pub fn stop() {
    let recorder = RECORDER
        .write()
        .unwrap_or_else(PoisonError::into_inner)
        .take();
    let Some(Recorder {
        sender,
        stop,
        thread,
    }) = recorder
    else {
        return;
    };
    drop(sender);
    stop.store(true, Ordering::Release);
    let _ = thread.join();
    crate::diagnostics::event("recording_ended", String::new());
}

/// Provides an empty file for the recording, with the index file that belongs to it. `name` is
/// what [`status_json`] calls it later. False when none is needed; the app deletes it then.
pub fn add_file(name: &str, media: File, index_path: &str) -> bool {
    let Ok(index) = File::options()
        .read(true)
        .write(true)
        .create(true)
        .truncate(true)
        .open(index_path)
    else {
        return false;
    };
    let mut spare = locked(&SPARE);
    let mut status = locked(&STATUS);
    if !status.needs_file {
        return false;
    }
    status.needs_file = false;
    *spare = Some(Target {
        name: name.to_owned(),
        media,
        index,
    });
    true
}

pub fn status_json() -> String {
    serde_json::to_string(&*locked(&STATUS)).unwrap_or_else(|_| "{}".to_owned())
}

/// Completes a recording that was cut short because the app was killed. Returns its length in
/// ms, 0 when it holds no video, or None when it cannot be completed.
pub fn recover(media: File, index_path: &str) -> Option<u64> {
    mp4::finish(media, File::open(index_path).ok()?).ok()
}

/// Whether a recording takes frames.
pub(crate) fn is_on() -> bool {
    RECORDER.read().is_ok_and(|recorder| recorder.is_some())
}

/// A frame as the platforms get it. Never waits.
pub(crate) fn offer(frame: OutboundFrame) {
    if let Ok(recorder) = RECORDER.read() {
        if let Some(recorder) = recorder.as_ref() {
            let sequence = frame.sequence;
            if let Err(mpsc::TrySendError::Full(_)) = recorder.sender.try_send(frame) {
                LOST_THROUGH.fetch_max(sequence, Ordering::Relaxed);
            }
        }
    }
}

fn free_bytes(file: &File) -> Option<u64> {
    // SAFETY: an all-zero statvfs is valid, and fstatvfs only fills it for an open descriptor.
    unsafe {
        let mut stats: libc::statvfs = std::mem::zeroed();
        (libc::fstatvfs(file.as_raw_fd(), &mut stats) == 0).then(|| {
            #[allow(clippy::unnecessary_cast)]
            let bytes = stats.f_bavail as u64 * stats.f_frsize as u64;
            bytes
        })
    }
}

fn run(
    receiver: &Receiver<OutboundFrame>,
    stop: &AtomicBool,
    headers: &MediaBootstrap,
    source: u64,
) {
    let mut session = Session::new(headers, source);
    let mut last_flush = Instant::now();
    let mut result = Ok(());
    // Until the sender is gone and the queue is empty, so the last frames are in the file.
    loop {
        match receiver.recv_timeout(Duration::from_millis(200)) {
            Ok(frame) => result = session.frame(&frame),
            Err(mpsc::RecvTimeoutError::Timeout) if !stop.load(Ordering::Acquire) => {}
            Err(_) => break,
        }
        if result.is_ok() && last_flush.elapsed() >= FLUSH_INTERVAL {
            last_flush = Instant::now();
            result = session.flush();
        }
        if result.is_err() {
            break;
        }
    }
    let state = match result {
        Ok(()) => "off",
        Err(End::StorageFull) => "storage_full",
        Err(End::Failed(error)) => {
            // The kind only: the message could name a path.
            crate::diagnostics::event("recording_failed", format!("{:?}", error.kind()));
            if error.kind() == io::ErrorKind::StorageFull {
                "storage_full"
            } else {
                "failed"
            }
        }
    };
    session.close_file();
    // Together, in add_file's order, so no file is handed over in between.
    let mut spare = locked(&SPARE);
    let mut status = locked(&STATUS);
    status.state = state;
    status.needs_file = false;
    if let Some(spare) = spare.take() {
        status.files.push(FileReport {
            name: spare.name,
            duration_ms: 0,
            failed: false,
        });
    }
}

enum End {
    StorageFull,
    Failed(io::Error),
}

impl From<io::Error> for End {
    fn from(error: io::Error) -> Self {
        Self::Failed(error)
    }
}

/// Where the source's timestamps are on the recording's timeline.
#[derive(Clone, Copy)]
struct Timeline {
    source_timestamp: u32,
    at_ms: i64,
}

struct OpenFile {
    name: String,
    writer: mp4::Writer,
    /// Where on the recording's timeline the file begins.
    start_ms: i64,
    avc_config: Vec<u8>,
    audio_config: Option<Vec<u8>>,
    last_video_ms: i64,
}

struct Session {
    source: u64,
    /// The newest codec headers, without their FLV tag headers.
    avc_config: Option<Vec<u8>>,
    audio_config: Option<Vec<u8>>,
    timeline: Option<Timeline>,
    /// Where the recording has got to, and when.
    last_ms: i64,
    last_at: Instant,
    waiting_for_keyframe: bool,
    lost_through: u64,
    file: Option<OpenFile>,
    finished_ms: u64,
}

impl Session {
    fn new(headers: &MediaBootstrap, source: u64) -> Self {
        let mut session = Self {
            source,
            avc_config: None,
            audio_config: None,
            timeline: None,
            last_ms: 0,
            last_at: Instant::now(),
            waiting_for_keyframe: true,
            lost_through: 0,
            file: None,
            finished_ms: 0,
        };
        for (frame_type, header) in [
            (FrameType::Video, &headers.video_sequence),
            (FrameType::Audio, &headers.audio_sequence),
        ] {
            if let Some(header) = header {
                session.header(frame_type, header);
            }
        }
        session
    }

    /// Takes a codec header.
    fn header(&mut self, frame_type: FrameType, payload: &[u8]) {
        match frame_type {
            // H.264 only: it is all DJI Fly sends over RTMP.
            FrameType::Video => {
                self.avc_config = (payload.first().is_some_and(|first| first & 15 == 7))
                    .then(|| payload.get(5..))
                    .flatten()
                    .filter(|config| mp4::picture_size(config).is_some())
                    .map(<[u8]>::to_vec);
                // What follows needs this header; the file that has another one ends.
                if self
                    .file
                    .as_ref()
                    .is_some_and(|file| Some(&file.avc_config) != self.avc_config.as_ref())
                {
                    self.waiting_for_keyframe = true;
                }
            }
            FrameType::Audio => {
                self.audio_config = payload
                    .get(2..)
                    .filter(|config| mp4::audio_format(config).is_some())
                    .map(<[u8]>::to_vec);
            }
            _ => {}
        }
    }

    fn frame(&mut self, frame: &OutboundFrame) -> Result<(), End> {
        if frame.source != self.source {
            self.source = frame.source;
            self.timeline = None;
            self.waiting_for_keyframe = true;
        }
        let lost = LOST_THROUGH.load(Ordering::Relaxed);
        if lost > self.lost_through {
            self.lost_through = lost;
            self.waiting_for_keyframe = true;
        }
        let payload = &frame.payload[..];
        match frame.frame_type {
            FrameType::Video if is_video_sequence_header(payload) => {
                self.header(FrameType::Video, payload);
            }
            FrameType::Audio if is_audio_sequence_header(payload) => {
                self.header(FrameType::Audio, payload);
            }
            FrameType::Video => {
                // After a loss only a keyframe from behind it will do.
                let keyframe = is_video_keyframe(payload);
                if self.waiting_for_keyframe && !(keyframe && frame.sequence > self.lost_through) {
                    return Ok(());
                }
                if payload.len() > 5 && payload[1] == 1 {
                    self.video(frame.timestamp, keyframe, payload)?;
                }
            }
            FrameType::Audio if payload.len() > 2 && payload[0] >> 4 == 10 => {
                self.audio(frame.timestamp, &payload[2..])?;
            }
            _ => {}
        }
        Ok(())
    }

    /// The place of a source timestamp on the recording's timeline.
    fn place(&self, timestamp: u32) -> Option<i64> {
        let timeline = self.timeline?;
        let since = timestamp.wrapping_sub(timeline.source_timestamp) as i32;
        let place = timeline.at_ms + i64::from(since);
        ((place - self.last_ms).abs() <= TIMELINE_JUMP_MS).then_some(place)
    }

    fn video(&mut self, timestamp: u32, keyframe: bool, payload: &[u8]) -> Result<(), End> {
        let place = self.place(timestamp).unwrap_or_else(|| {
            // A new source, or its clock jumped: go on where the recording is.
            let gap = i64::try_from(self.last_at.elapsed().as_millis()).unwrap_or(i64::MAX);
            let at_ms = self.last_ms + gap.clamp(FRAME_MS, MAX_SOURCE_GAP_MS);
            self.timeline = Some(Timeline {
                source_timestamp: timestamp,
                at_ms,
            });
            at_ms
        });
        if keyframe && !self.open_file(place)? {
            return Ok(());
        }
        let Some(file) = self.file.as_mut() else {
            return Ok(());
        };
        self.waiting_for_keyframe = false;
        let at = (place - file.start_ms).max(file.last_video_ms + 1);
        file.last_video_ms = at;
        let composition = i32::from_be_bytes([payload[2], payload[3], payload[4], 0]) >> 8;
        file.writer
            .video(clip(at), composition, keyframe, &payload[5..])?;
        self.advance(place);
        let recorded = self.finished_ms + u64::from(clip(at));
        locked(&STATUS).recorded_ms = recorded;
        Ok(())
    }

    fn audio(&mut self, timestamp: u32, data: &[u8]) -> Result<(), End> {
        let (Some(place), Some(config)) = (self.place(timestamp), &self.audio_config) else {
            return Ok(());
        };
        let Some(file) = self.file.as_mut() else {
            return Ok(());
        };
        if self.waiting_for_keyframe || place < file.start_ms {
            return Ok(());
        }
        if file.audio_config.is_none() {
            file.writer.audio_config(config)?;
            file.audio_config = Some(config.clone());
        }
        // Another format: it begins with the next file, at the next keyframe.
        if file.audio_config.as_ref() == Some(config) {
            file.writer.audio(clip(place - file.start_ms), data)?;
            self.advance(place);
        }
        Ok(())
    }

    fn advance(&mut self, place: i64) {
        self.last_ms = self.last_ms.max(place);
        self.last_at = Instant::now();
    }

    /// Before a keyframe at `place`: moves on to a new file if the formats ask for one. False
    /// when there is no file to write to.
    fn open_file(&mut self, place: i64) -> Result<bool, End> {
        let Some(avc_config) = self.avc_config.clone() else {
            return Ok(false);
        };
        if let Some(file) = &self.file {
            let same_video = file.avc_config == avc_config;
            let same_audio = file.audio_config.is_none()
                || self.audio_config.is_none()
                || file.audio_config == self.audio_config;
            if same_video && same_audio {
                return Ok(true);
            }
            // The picture can still go to the old file until the app provides another.
            if same_video && locked(&SPARE).is_none() {
                return Ok(true);
            }
        }
        self.close_file();
        let Some(target) = locked(&SPARE).take() else {
            locked(&STATUS).state = "waiting";
            return Ok(false);
        };
        if free_bytes(&target.media).is_some_and(|free| free < MIN_FREE_BYTES) {
            *locked(&SPARE) = Some(target);
            return Err(End::StorageFull);
        }
        let writer = match mp4::Writer::new(target.media, target.index, &avc_config) {
            Ok(writer) => writer,
            Err(error) => {
                locked(&STATUS).files.push(FileReport {
                    name: target.name,
                    duration_ms: 0,
                    failed: false,
                });
                return Err(error.into());
            }
        };
        self.file = Some(OpenFile {
            name: target.name,
            writer,
            start_ms: place,
            avc_config,
            audio_config: None,
            last_video_ms: -1,
        });
        let mut status = locked(&STATUS);
        status.state = "recording";
        status.needs_file = true;
        Ok(true)
    }

    fn flush(&mut self) -> Result<(), End> {
        let Some(file) = self.file.as_mut() else {
            return Ok(());
        };
        file.writer.flush()?;
        if free_bytes(file.writer.media_file()).is_some_and(|free| free < MIN_FREE_BYTES) {
            return Err(End::StorageFull);
        }
        Ok(())
    }

    fn close_file(&mut self) {
        let Some(file) = self.file.take() else {
            return;
        };
        let finished = file.writer.finish();
        let duration_ms = *finished.as_ref().unwrap_or(&0);
        self.finished_ms += duration_ms;
        crate::diagnostics::event("recording_file", format!("{duration_ms} ms"));
        locked(&STATUS).files.push(FileReport {
            name: file.name,
            duration_ms,
            failed: finished.is_err(),
        });
    }
}

fn clip(value: i64) -> u32 {
    u32::try_from(value.max(0)).unwrap_or(u32::MAX)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::{Path, PathBuf};

    /// x264's headers for 640x360 High and 1280x720 High.
    const SMALL: &[u8] = &[
        1, 0x64, 0, 0x1E, 0xFF, 0xE1, 0, 0x19, 0x67, 0x64, 0, 0x1E, 0xAC, 0xD9, 0x40, 0xA0, 0x2F,
        0xF9, 0x70, 0x11, 0, 0, 3, 0, 1, 0, 0, 3, 0, 0x3C, 0x0F, 0x16, 0x2D, 0x96, 1, 0, 6, 0x68,
        0xEB, 0xE3, 0xCB, 0x22, 0xC0,
    ];
    const LARGE: &[u8] = &[
        1, 0x64, 0, 0x1F, 0xFF, 0xE1, 0, 0x19, 0x67, 0x64, 0, 0x1F, 0xAC, 0xD9, 0x40, 0x50, 5,
        0xBB, 1, 0x10, 0, 0, 3, 0, 0x10, 0, 0, 3, 3, 0xC0, 0xF1, 0x83, 0x19, 0x60, 1, 0, 6, 0x68,
        0xEB, 0xE3, 0xCB, 0x22, 0xC0,
    ];
    /// 48 kHz stereo and 44.1 kHz mono.
    const DRONE_SOUND: &[u8] = &[0x11, 0x90];
    const MICROPHONE: &[u8] = &[0x12, 0x08];

    static ONE_RECORDING: Mutex<()> = Mutex::new(());

    struct Folder(PathBuf);

    impl Folder {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("smd-{name}-{}", std::process::id()));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn media(&self, name: &str) -> PathBuf {
            self.0.join(format!("{name}.mp4"))
        }

        fn index(&self, name: &str) -> PathBuf {
            self.0.join(format!("{name}.idx"))
        }

        fn add(&self, name: &str) -> bool {
            add_file(
                name,
                create(&self.media(name)),
                self.index(name).to_str().unwrap(),
            )
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn create(path: &Path) -> File {
        File::options()
            .read(true)
            .write(true)
            .create(true)
            .truncate(true)
            .open(path)
            .unwrap()
    }

    fn send(source: u64, sequence: u64, frame_type: FrameType, timestamp: u32, payload: &[u8]) {
        offer(OutboundFrame {
            source,
            sequence,
            frame_type,
            timestamp,
            payload: payload.into(),
            arrived: Instant::now(),
        });
    }

    fn video_header(config: &[u8]) -> Vec<u8> {
        [&[0x17, 0, 0, 0, 0], config].concat()
    }

    fn sound_header(config: &[u8]) -> Vec<u8> {
        [&[0xAF, 0], config].concat()
    }

    /// Video at 25 fps with a keyframe every second, and sound, from `from` ms to `to` ms.
    fn stream(source: u64, sequence: &mut u64, from: u32, to: u32) {
        for timestamp in (from..to).step_by(20) {
            *sequence += 1;
            if timestamp % 40 == 0 {
                let first = if timestamp % 1_000 == 0 { 0x17 } else { 0x27 };
                let picture = [first, 1, 0, 0, 0, 0, 0, 0, 2, 9, 9];
                send(source, *sequence, FrameType::Video, timestamp, &picture);
            } else {
                send(
                    source,
                    *sequence,
                    FrameType::Audio,
                    timestamp,
                    &[0xAF, 1, 7, 7],
                );
            }
        }
    }

    fn wait_for(what: &str, done: impl Fn(&Status) -> bool) {
        let deadline = Instant::now() + Duration::from_secs(5);
        while !done(&locked(&STATUS)) {
            assert!(Instant::now() < deadline, "{what}");
            thread::sleep(Duration::from_millis(5));
        }
    }

    fn contains(path: &Path, bytes: &[u8]) -> bool {
        std::fs::read(path)
            .unwrap()
            .windows(bytes.len())
            .any(|window| window == bytes)
    }

    #[test]
    fn the_picture_size_comes_from_the_header() {
        assert_eq!(mp4::picture_size(SMALL), Some((640, 360)));
        assert_eq!(mp4::picture_size(LARGE), Some((1280, 720)));
        assert_eq!(mp4::picture_size(&LARGE[..20]), None);
        assert_eq!(mp4::audio_format(DRONE_SOUND), Some((48_000, 2)));
        assert_eq!(mp4::audio_format(MICROPHONE), Some((44_100, 1)));
    }

    #[test]
    fn a_recording_goes_on_in_a_new_file_when_a_format_changes() {
        let _one = locked(&ONE_RECORDING);
        let folder = Folder::new("formats");
        assert!(!folder.add("early"), "nothing records yet");
        start().unwrap();
        assert!(folder.add("1"));
        assert!(!folder.add("extra"), "one in reserve is enough");
        let mut sequence = 0;
        send(1, 1, FrameType::Video, 0, &video_header(SMALL));
        send(1, 2, FrameType::Audio, 0, &sound_header(DRONE_SOUND));
        // From the middle of a second: the file begins at the keyframe.
        stream(1, &mut sequence, 520, 3_000);
        wait_for("the first file is used", |status| status.needs_file);
        assert!(folder.add("2"));
        // The microphone goes on: the picture stays in the first file until the next keyframe.
        send(1, 200, FrameType::Audio, 3_010, &sound_header(MICROPHONE));
        stream(1, &mut sequence, 3_020, 5_000);
        wait_for("the second file is used", |status| status.needs_file);
        assert!(folder.add("3"));
        // DJI Fly changes the picture's size.
        send(1, 400, FrameType::Video, 5_000, &video_header(LARGE));
        stream(1, &mut sequence, 5_000, 6_000);
        wait_for("the third file is used", |status| status.needs_file);
        assert!(folder.add("4"));
        stop();
        let status = locked(&STATUS).clone();
        assert_eq!(status.state, "off");
        assert!(!status.needs_file);
        // The last sound is 20 ms long in the stream and 23 ms as an AAC frame.
        let files: Vec<_> = status
            .files
            .iter()
            .map(|file| (file.name.as_str(), file.duration_ms, file.failed))
            .collect();
        assert_eq!(
            files,
            vec![
                ("1", 3_000, false),
                ("2", 1_003, false),
                ("3", 1_003, false),
                ("4", 0, false)
            ]
        );
        assert!(contains(&folder.media("1"), DRONE_SOUND));
        assert!(contains(&folder.media("2"), MICROPHONE));
        assert!(contains(&folder.media("3"), LARGE));
    }

    #[test]
    fn a_reconnect_of_the_drone_stays_in_the_same_file() {
        let _one = locked(&ONE_RECORDING);
        let folder = Folder::new("reconnect");
        start().unwrap();
        assert!(folder.add("1"));
        let mut sequence = 0;
        send(1, 1, FrameType::Video, 0, &video_header(SMALL));
        stream(1, &mut sequence, 0, 2_000);
        // Its clock starts somewhere else; the first pictures wait for a keyframe.
        send(2, 101, FrameType::Video, 70_000, &video_header(SMALL));
        stream(2, &mut sequence, 70_480, 73_000);
        stop();
        let status = locked(&STATUS).clone();
        assert_eq!(status.files.len(), 1);
        let duration = status.files[0].duration_ms;
        assert!((3_950..4_100).contains(&duration), "{duration}");
    }

    #[test]
    fn a_recording_that_was_cut_short_can_be_completed() {
        let folder = Folder::new("recover");
        let (media, index) = (folder.media("1"), folder.index("1"));
        let mut writer = mp4::Writer::new(create(&media), create(&index), SMALL).unwrap();
        writer.audio_config(DRONE_SOUND).unwrap();
        for number in 0..50u32 {
            writer
                .video(number * 40, 0, number % 25 == 0, &[0, 0, 0, 1, 9])
                .unwrap();
            writer.audio(number * 40, &[7; 6]).unwrap();
        }
        writer.flush().unwrap();
        drop(writer);
        // Killed in the middle of a write: half a record, and media the index does not name.
        let mut bytes = std::fs::read(&index).unwrap();
        bytes.truncate(bytes.len() - 5);
        std::fs::write(&index, bytes).unwrap();
        assert!(!contains(&media, b"moov"));
        let open = || File::options().read(true).write(true).open(&media).unwrap();
        assert_eq!(recover(open(), index.to_str().unwrap()), Some(2_000));
        assert!(contains(&media, b"moov"));
        let once = std::fs::read(&media).unwrap();
        // Killed again before the app noted it: doing it twice changes nothing.
        assert_eq!(recover(open(), index.to_str().unwrap()), Some(2_000));
        assert_eq!(std::fs::read(&media).unwrap(), once);
        // One in reserve that was never used.
        std::fs::write(&index, b"").unwrap();
        assert_eq!(recover(open(), index.to_str().unwrap()), Some(0));
        // Not an index file.
        std::fs::write(&index, b"something else").unwrap();
        assert_eq!(recover(open(), index.to_str().unwrap()), None);
    }
}
