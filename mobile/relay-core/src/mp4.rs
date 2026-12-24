//! The MP4 file of a recording (see `recording`). The media goes to the file as it comes; what
//! an MP4 needs to be playable (the `moov` box) is written at the end from a small index file
//! kept beside it. If the app is killed in between, [`finish`] does the same later from what the
//! index file holds, so the recording up to that moment is not lost.

use std::fs::File;
use std::io::{self, BufWriter, Read, Seek, SeekFrom, Write};
use std::time::{SystemTime, UNIX_EPOCH};

const INDEX_MAGIC: &[u8; 6] = b"SMDR1\n";
/// From 1904, where MP4 counts time from, to 1970.
const EPOCH_1904: u64 = 2_082_844_800;
/// `ftyp` plus the header of a 64-bit `mdat`.
const MEDIA_START: u64 = 32 + 16;
const MOVIE_TIMESCALE: u32 = 1000;
const VIDEO_TIMESCALE: u32 = 1000;
/// Samples in one AAC-LC frame.
const AAC_FRAME: u32 = 1024;
/// How far, in ms, the sound may be from its place before it is moved back to it.
const AUDIO_TOLERANCE_MS: i64 = 100;
const DEFAULT_FRAME_MS: u32 = 33;
/// Longer codec headers than this are not ones.
const MAX_CONFIG_BYTES: usize = 64 * 1024;

const VIDEO_CONFIG: u8 = b'V';
const AUDIO_CONFIG: u8 = b'A';
const VIDEO_SAMPLE: u8 = b'v';
const AUDIO_SAMPLE: u8 = b'a';

/// A recording being written.
pub struct Writer {
    media: BufWriter<File>,
    index: BufWriter<File>,
}

impl Writer {
    pub fn new(mut media: File, mut index: File, avc_config: &[u8]) -> io::Result<Self> {
        media.set_len(0)?;
        media.seek(SeekFrom::Start(0))?;
        index.set_len(0)?;
        index.seek(SeekFrom::Start(0))?;
        let mut writer = Self {
            media: BufWriter::with_capacity(256 * 1024, media),
            index: BufWriter::new(index),
        };
        writer.media.write_all(&file_header(0))?;
        writer.index.write_all(INDEX_MAGIC)?;
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |time| time.as_secs());
        writer
            .index
            .write_all(&((now + EPOCH_1904) as u32).to_be_bytes())?;
        writer.config(VIDEO_CONFIG, avc_config)?;
        writer.flush()?;
        Ok(writer)
    }

    pub fn audio_config(&mut self, config: &[u8]) -> io::Result<()> {
        self.config(AUDIO_CONFIG, config)
    }

    fn config(&mut self, kind: u8, config: &[u8]) -> io::Result<()> {
        self.index.write_all(&[kind])?;
        self.index.write_all(&(config.len() as u32).to_be_bytes())?;
        self.index.write_all(config)
    }

    /// One access unit, `timestamp` ms after the start of the file.
    pub fn video(
        &mut self,
        timestamp: u32,
        composition: i32,
        keyframe: bool,
        data: &[u8],
    ) -> io::Result<()> {
        self.sample(VIDEO_SAMPLE, timestamp, composition, keyframe, data)
    }

    pub fn audio(&mut self, timestamp: u32, data: &[u8]) -> io::Result<()> {
        self.sample(AUDIO_SAMPLE, timestamp, 0, true, data)
    }

    fn sample(
        &mut self,
        kind: u8,
        timestamp: u32,
        composition: i32,
        keyframe: bool,
        data: &[u8],
    ) -> io::Result<()> {
        self.media.write_all(data)?;
        let mut record = [0u8; 14];
        record[0] = kind;
        record[1] = u8::from(keyframe);
        record[2..6].copy_from_slice(&(data.len() as u32).to_be_bytes());
        record[6..10].copy_from_slice(&timestamp.to_be_bytes());
        record[10..].copy_from_slice(&composition.to_be_bytes());
        self.index.write_all(&record)
    }

    /// Hands everything to the system. The media first, so the index never names more than the
    /// file holds.
    pub fn flush(&mut self) -> io::Result<()> {
        self.media.flush()?;
        self.index.flush()
    }

    pub fn media_file(&self) -> &File {
        self.media.get_ref()
    }

    /// Makes the file playable; returns its length in ms, 0 when it holds no video.
    pub fn finish(mut self) -> io::Result<u64> {
        // A full disk may have refused the last bytes; what is there is still finished.
        let _ = self.flush();
        let (media, _) = self.media.into_parts();
        let (mut index, _) = self.index.into_parts();
        index.seek(SeekFrom::Start(0))?;
        finish(media, index)
    }
}

#[derive(Clone, Copy)]
struct Sample {
    offset: u64,
    size: u32,
    timestamp: u32,
    composition: i32,
    keyframe: bool,
}

#[derive(Default)]
struct Index {
    /// When it was recorded, in seconds since 1904.
    created: u32,
    avc_config: Vec<u8>,
    audio_config: Option<Vec<u8>>,
    video: Vec<Sample>,
    audio: Vec<Sample>,
    /// Where the media ends.
    end: u64,
}

fn read_index(index: File, media_length: u64) -> io::Result<Index> {
    let mut bytes = Vec::new();
    io::BufReader::new(index).read_to_end(&mut bytes)?;
    if bytes.len() < INDEX_MAGIC.len() + 4 {
        // Kept in reserve and never used.
        return Ok(Index::default());
    }
    let invalid = || io::Error::new(io::ErrorKind::InvalidData, "not a recording index");
    let mut rest = bytes.strip_prefix(INDEX_MAGIC).ok_or_else(invalid)?;
    let created = be32(rest.get(..4).ok_or_else(invalid)?);
    rest = &rest[4..];
    let mut parsed = Index {
        created,
        end: MEDIA_START,
        ..Index::default()
    };
    // Whatever was cut off at the end (the app was killed) is left out.
    while let Some(&kind) = rest.first() {
        match kind {
            VIDEO_CONFIG | AUDIO_CONFIG => {
                let Some(length) = rest.get(1..5) else { break };
                let length = be32(length) as usize;
                if length > MAX_CONFIG_BYTES {
                    return Err(invalid());
                }
                let Some(config) = rest.get(5..5 + length) else {
                    break;
                };
                if kind == VIDEO_CONFIG {
                    parsed.avc_config = config.to_vec();
                } else {
                    parsed.audio_config = Some(config.to_vec());
                }
                rest = &rest[5 + length..];
            }
            VIDEO_SAMPLE | AUDIO_SAMPLE => {
                let Some(record) = rest.get(..14) else { break };
                let sample = Sample {
                    offset: parsed.end,
                    keyframe: record[1] != 0,
                    size: be32(&record[2..6]),
                    timestamp: be32(&record[6..10]),
                    composition: be32(&record[10..14]) as i32,
                };
                let end = parsed.end + u64::from(sample.size);
                if end > media_length {
                    break;
                }
                parsed.end = end;
                if kind == VIDEO_SAMPLE {
                    parsed.video.push(sample);
                } else {
                    parsed.audio.push(sample);
                }
                rest = &rest[14..];
            }
            _ => return Err(invalid()),
        }
    }
    Ok(parsed)
}

/// Completes a recording from its index file; returns its length in ms, 0 when it holds no video.
pub fn finish(mut media: File, index: File) -> io::Result<u64> {
    let index = read_index(index, media.metadata()?.len())?;
    if index.video.is_empty() {
        return Ok(0);
    }
    let (moov, duration) = movie(&index)?;
    // First the movie box: until the header is right, the file is only as broken as before.
    media.seek(SeekFrom::Start(index.end))?;
    media.write_all(&moov)?;
    media.set_len(index.end + moov.len() as u64)?;
    media.seek(SeekFrom::Start(0))?;
    media.write_all(&file_header(index.end - MEDIA_START))?;
    media.sync_all()?;
    Ok(duration)
}

fn file_header(media_bytes: u64) -> Vec<u8> {
    let mut header = boxed(b"ftyp", |body| {
        body.extend(b"isom");
        put32(body, 0x200);
        body.extend(b"isomiso2avc1mp41");
    });
    put32(&mut header, 1);
    header.extend(b"mdat");
    header.extend((media_bytes + 16).to_be_bytes());
    header
}

fn be32(bytes: &[u8]) -> u32 {
    u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
}

fn put16(out: &mut Vec<u8>, value: u16) {
    out.extend(value.to_be_bytes());
}

fn put32(out: &mut Vec<u8>, value: u32) {
    out.extend(value.to_be_bytes());
}

fn boxed(kind: &[u8; 4], fill: impl FnOnce(&mut Vec<u8>)) -> Vec<u8> {
    let mut out = vec![0, 0, 0, 0];
    out.extend(kind);
    fill(&mut out);
    let length = out.len() as u32;
    out[..4].copy_from_slice(&length.to_be_bytes());
    out
}

fn full_box(kind: &[u8; 4], version_flags: u32, fill: impl FnOnce(&mut Vec<u8>)) -> Vec<u8> {
    boxed(kind, |body| {
        put32(body, version_flags);
        fill(body);
    })
}

const MATRIX: [u32; 9] = [0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000];

struct Track {
    created: u32,
    id: u32,
    handler: &'static [u8; 4],
    timescale: u32,
    /// Length of the samples, in `timescale`.
    duration: u64,
    /// When the track starts, in ms.
    start_ms: u32,
    /// The first picture's composition offset, in `timescale`.
    media_time: u32,
    size: (u16, u16),
    entry: Vec<u8>,
    samples: Vec<Sample>,
    durations: Vec<u32>,
}

impl Track {
    fn length_ms(&self) -> u64 {
        self.duration * u64::from(MOVIE_TIMESCALE) / u64::from(self.timescale)
    }

    fn end_ms(&self) -> u64 {
        u64::from(self.start_ms) + self.length_ms()
    }

    fn write(&self) -> Vec<u8> {
        let video = self.handler == b"vide";
        boxed(b"trak", |trak| {
            trak.extend(full_box(b"tkhd", 3, |body| {
                put32(body, self.created);
                put32(body, self.created);
                put32(body, self.id);
                put32(body, 0);
                put32(body, self.end_ms() as u32);
                body.extend([0; 8]);
                put16(body, 0);
                put16(body, 0);
                put16(body, if video { 0 } else { 0x100 });
                put16(body, 0);
                MATRIX.iter().for_each(|&value| put32(body, value));
                put32(body, u32::from(self.size.0) << 16);
                put32(body, u32::from(self.size.1) << 16);
            }));
            if self.start_ms > 0 || self.media_time > 0 {
                trak.extend(boxed(b"edts", |edts| {
                    edts.extend(full_box(b"elst", 0, |body| {
                        put32(body, 1 + u32::from(self.start_ms > 0));
                        if self.start_ms > 0 {
                            put32(body, self.start_ms);
                            put32(body, u32::MAX);
                            put32(body, 0x10000);
                        }
                        put32(body, self.length_ms() as u32);
                        put32(body, self.media_time);
                        put32(body, 0x10000);
                    }));
                }));
            }
            trak.extend(boxed(b"mdia", |mdia| {
                mdia.extend(full_box(b"mdhd", 0x0100_0000, |body| {
                    for _ in 0..2 {
                        body.extend(u64::from(self.created).to_be_bytes());
                    }
                    put32(body, self.timescale);
                    body.extend(self.duration.to_be_bytes());
                    put16(body, 0x55C4);
                    put16(body, 0);
                }));
                mdia.extend(full_box(b"hdlr", 0, |body| {
                    put32(body, 0);
                    body.extend(self.handler);
                    body.extend([0; 12]);
                    body.extend(if video { b"Video\0" } else { b"Sound\0" });
                }));
                mdia.extend(boxed(b"minf", |minf| {
                    if video {
                        minf.extend(full_box(b"vmhd", 1, |body| body.extend([0; 8])));
                    } else {
                        minf.extend(full_box(b"smhd", 0, |body| body.extend([0; 4])));
                    }
                    minf.extend(boxed(b"dinf", |dinf| {
                        dinf.extend(full_box(b"dref", 0, |body| {
                            put32(body, 1);
                            body.extend(full_box(b"url ", 1, |_| {}));
                        }));
                    }));
                    minf.extend(self.sample_table(video));
                }));
            }));
        })
    }

    fn sample_table(&self, video: bool) -> Vec<u8> {
        boxed(b"stbl", |stbl| {
            stbl.extend(full_box(b"stsd", 0, |body| {
                put32(body, 1);
                body.extend(&self.entry);
            }));
            stbl.extend(full_box(b"stts", 0, |body| {
                put_runs(body, self.durations.iter().copied());
            }));
            if self.samples.iter().any(|sample| sample.composition != 0) {
                stbl.extend(full_box(b"ctts", 0, |body| {
                    put_runs(
                        body,
                        self.samples.iter().map(|sample| sample.composition as u32),
                    );
                }));
            }
            if video {
                stbl.extend(full_box(b"stss", 0, |body| {
                    let keyframes: Vec<u32> = (1..)
                        .zip(&self.samples)
                        .filter(|(_, sample)| sample.keyframe)
                        .map(|(number, _)| number)
                        .collect();
                    put32(body, keyframes.len() as u32);
                    keyframes.iter().for_each(|&number| put32(body, number));
                }));
            }
            // A chunk is a run of this track's samples that lie next to each other.
            let mut chunks: Vec<(u64, u32)> = Vec::new();
            let mut next = 0;
            for sample in &self.samples {
                match chunks.last_mut() {
                    Some((_, count)) if sample.offset == next => *count += 1,
                    _ => chunks.push((sample.offset, 1)),
                }
                next = sample.offset + u64::from(sample.size);
            }
            stbl.extend(full_box(b"stsc", 0, |body| {
                let mut entries: Vec<(u32, u32)> = Vec::new();
                for (number, &(_, count)) in (1..).zip(&chunks) {
                    if entries.last().is_none_or(|&(_, last)| last != count) {
                        entries.push((number, count));
                    }
                }
                put32(body, entries.len() as u32);
                for (first, count) in entries {
                    put32(body, first);
                    put32(body, count);
                    put32(body, 1);
                }
            }));
            stbl.extend(full_box(b"stsz", 0, |body| {
                put32(body, 0);
                put32(body, self.samples.len() as u32);
                self.samples
                    .iter()
                    .for_each(|sample| put32(body, sample.size));
            }));
            stbl.extend(full_box(b"co64", 0, |body| {
                put32(body, chunks.len() as u32);
                chunks
                    .iter()
                    .for_each(|(offset, _)| body.extend(offset.to_be_bytes()));
            }));
        })
    }
}

/// Values as (how many in a row, value) entries, after their number.
fn put_runs(out: &mut Vec<u8>, values: impl Iterator<Item = u32>) {
    let mut runs: Vec<(u32, u32)> = Vec::new();
    for value in values {
        match runs.last_mut() {
            Some((count, last)) if *last == value => *count += 1,
            _ => runs.push((1, value)),
        }
    }
    put32(out, runs.len() as u32);
    for (count, value) in runs {
        put32(out, count);
        put32(out, value);
    }
}

/// The `moov` box and the length of the movie in ms.
fn movie(index: &Index) -> io::Result<(Vec<u8>, u64)> {
    let mut tracks = vec![video_track(index)?];
    tracks.extend(audio_track(index));
    let duration = tracks.iter().map(Track::end_ms).max().unwrap_or(0);
    let moov = boxed(b"moov", |moov| {
        moov.extend(full_box(b"mvhd", 0, |body| {
            put32(body, index.created);
            put32(body, index.created);
            put32(body, MOVIE_TIMESCALE);
            put32(body, duration as u32);
            put32(body, 0x10000);
            put16(body, 0x100);
            body.extend([0; 10]);
            MATRIX.iter().for_each(|&value| put32(body, value));
            body.extend([0; 24]);
            put32(body, tracks.len() as u32 + 1);
        }));
        tracks.iter().for_each(|track| moov.extend(track.write()));
    });
    Ok((moov, duration))
}

fn video_track(index: &Index) -> io::Result<Track> {
    let (width, height) = picture_size(&index.avc_config)
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "unreadable video header"))?;
    let samples = index.video.clone();
    let mut durations: Vec<u32> = samples
        .windows(2)
        .map(|pair| pair[1].timestamp.saturating_sub(pair[0].timestamp))
        .collect();
    durations.push(durations.last().map_or(DEFAULT_FRAME_MS, |&last| {
        last.clamp(1, 2 * DEFAULT_FRAME_MS)
    }));
    let entry = boxed(b"avc1", |body| {
        body.extend([0, 0, 0, 0, 0, 0, 0, 1]);
        body.extend([0; 16]);
        put16(body, width);
        put16(body, height);
        put32(body, 0x0048_0000);
        put32(body, 0x0048_0000);
        put32(body, 0);
        put16(body, 1);
        body.extend([0; 32]);
        put16(body, 0x18);
        put16(body, 0xFFFF);
        body.extend(boxed(b"avcC", |config| config.extend(&index.avc_config)));
    });
    Ok(Track {
        created: index.created,
        id: 1,
        handler: b"vide",
        timescale: VIDEO_TIMESCALE,
        duration: durations.iter().map(|&value| u64::from(value)).sum(),
        start_ms: 0,
        media_time: samples
            .first()
            .map_or(0, |first| first.composition.max(0) as u32),
        size: (width, height),
        entry,
        samples,
        durations,
    })
}

fn audio_track(index: &Index) -> Option<Track> {
    let config = index.audio_config.as_deref()?;
    let (rate, channels) = audio_format(config)?;
    let start_ms = index.audio.first()?.timestamp;
    let mut samples: Vec<Sample> = Vec::with_capacity(index.audio.len());
    let mut durations: Vec<u32> = Vec::with_capacity(index.audio.len());
    // The sound plays by its own sample count; pauses in it and a clock that runs differently
    // are made up for where they show.
    let mut position = 0u64;
    for sample in &index.audio {
        let place = u64::from(sample.timestamp - start_ms.min(sample.timestamp)) * u64::from(rate)
            / u64::from(MOVIE_TIMESCALE);
        let late = place as i64 - position as i64;
        let tolerance = AUDIO_TOLERANCE_MS * i64::from(rate) / 1000;
        if late < -tolerance {
            continue;
        }
        if late > tolerance {
            if let Some(last) = durations.last_mut() {
                *last += late as u32;
                position += late as u64;
            }
        }
        samples.push(*sample);
        durations.push(AAC_FRAME);
        position += u64::from(AAC_FRAME);
    }
    let entry = boxed(b"mp4a", |body| {
        body.extend([0, 0, 0, 0, 0, 0, 0, 1]);
        body.extend([0; 8]);
        put16(body, channels);
        put16(body, 16);
        put32(body, 0);
        put32(body, rate << 16);
        body.extend(full_box(b"esds", 0, |esds| {
            let specific = config.len() as u8;
            esds.extend([0x03, 23 + specific, 0, 2, 0]);
            esds.extend([0x04, 15 + specific, 0x40, 0x15, 0, 0, 0]);
            esds.extend([0; 8]);
            esds.extend([0x05, specific]);
            esds.extend(config);
            esds.extend([0x06, 1, 2]);
        }));
    });
    Some(Track {
        created: index.created,
        id: 2,
        handler: b"soun",
        timescale: rate,
        duration: position,
        start_ms,
        media_time: 0,
        size: (0, 0),
        entry,
        samples,
        durations,
    })
}

/// Sample rate and channels of an AudioSpecificConfig; None for one an MP4 of ours cannot hold.
pub fn audio_format(config: &[u8]) -> Option<(u32, u16)> {
    const RATES: [u32; 13] = [
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025,
        8_000, 7_350,
    ];
    if config.len() < 2 || config.len() > 64 {
        return None;
    }
    let rate = *RATES.get(usize::from((config[0] & 7) << 1 | config[1] >> 7))?;
    // The rate field of `mp4a` has 16 bits.
    if rate > u32::from(u16::MAX) {
        return None;
    }
    let channels = u16::from(config[1] >> 3 & 15);
    (channels > 0).then_some((rate, channels))
}

/// Reads bits, most significant first; Exp-Golomb codes as in H.264 9.1.
struct Bits<'a> {
    data: &'a [u8],
    position: usize,
}

impl Bits<'_> {
    fn bit(&mut self) -> Option<u32> {
        let byte = *self.data.get(self.position / 8)?;
        let bit = byte >> (7 - self.position % 8) & 1;
        self.position += 1;
        Some(u32::from(bit))
    }

    fn take(&mut self, count: u32) -> Option<u32> {
        (0..count).try_fold(0, |value, _| Some(value << 1 | self.bit()?))
    }

    fn unsigned(&mut self) -> Option<u32> {
        let mut zeros = 0;
        while self.bit()? == 0 {
            zeros += 1;
            if zeros > 31 {
                return None;
            }
        }
        Some((1u32 << zeros) - 1 + self.take(zeros)?)
    }

    fn signed(&mut self) -> Option<i32> {
        let code = self.unsigned()? as i64;
        let value = if code % 2 == 1 {
            (code + 1) / 2
        } else {
            -code / 2
        };
        i32::try_from(value).ok()
    }
}

/// Width and height of the picture an AVCDecoderConfigurationRecord describes.
pub fn picture_size(avc_config: &[u8]) -> Option<(u16, u16)> {
    if *avc_config.get(5)? & 31 == 0 {
        return None;
    }
    let length = usize::from(u16::from_be_bytes([
        *avc_config.get(6)?,
        *avc_config.get(7)?,
    ]));
    let sps = avc_config.get(8..8 + length)?;
    // Without the NAL header and the emulation prevention bytes.
    let mut data = Vec::with_capacity(sps.len());
    for &byte in sps.get(1..)? {
        data.push(byte);
        if data.ends_with(&[0, 0, 3]) {
            data.pop();
        }
    }
    let mut bits = Bits {
        data: &data,
        position: 0,
    };
    let profile = bits.take(8)?;
    bits.take(16)?;
    bits.unsigned()?;
    let mut chroma = 1;
    if [100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135].contains(&profile) {
        chroma = bits.unsigned()?;
        if chroma == 3 {
            bits.bit()?;
        }
        bits.unsigned()?;
        bits.unsigned()?;
        bits.bit()?;
        if bits.bit()? == 1 {
            for list in 0..if chroma == 3 { 12 } else { 8 } {
                if bits.bit()? == 1 {
                    let (mut last, mut next) = (8i32, 8i32);
                    for _ in 0..if list < 6 { 16 } else { 64 } {
                        if next != 0 {
                            next = (last.checked_add(bits.signed()?)?).rem_euclid(256);
                        }
                        last = if next == 0 { last } else { next };
                    }
                }
            }
        }
    }
    bits.unsigned()?;
    match bits.unsigned()? {
        0 => {
            bits.unsigned()?;
        }
        1 => {
            bits.bit()?;
            bits.signed()?;
            bits.signed()?;
            for _ in 0..bits.unsigned()?.min(255) {
                bits.signed()?;
            }
        }
        _ => {}
    }
    bits.unsigned()?;
    bits.bit()?;
    let width = bits.unsigned()?.checked_add(1)?.checked_mul(16)?;
    let map_height = bits.unsigned()?.checked_add(1)?.checked_mul(16)?;
    let frames_only = bits.bit()?;
    if frames_only == 0 {
        bits.bit()?;
    }
    bits.bit()?;
    let height = map_height.checked_mul(2 - frames_only)?;
    let (mut crop_x, mut crop_y) = (0, 0);
    if bits.bit()? == 1 {
        let unit_x = if chroma == 1 || chroma == 2 { 2 } else { 1 };
        let unit_y = if chroma == 1 { 2 } else { 1 } * (2 - frames_only);
        let (left, right) = (bits.unsigned()?, bits.unsigned()?);
        let (top, bottom) = (bits.unsigned()?, bits.unsigned()?);
        crop_x = left.checked_add(right)?.checked_mul(unit_x)?;
        crop_y = top.checked_add(bottom)?.checked_mul(unit_y)?;
    }
    let side = |full: u32, crop: u32| {
        u16::try_from(full.checked_sub(crop)?)
            .ok()
            .filter(|&side| side > 0)
    };
    Some((side(width, crop_x)?, side(height, crop_y)?))
}
