# StreamMyDrone for Android

Native Android application for receiving an RTMP publish from DJI Fly on a DJI RC 2 and
forwarding the stream to one or more external RTMP destinations at the same time.

The **More → Virtual Bluetooth Microphone** screen can hold a selected paired controller's HFP
control connection open, to test whether DJI Fly recognizes the phone as a microphone without
transmitting audio. It uses public RFCOMM and a separate connected-device foreground service,
with explicit connect/disconnect controls; the notification can disconnect it too. Developer
diagnostics show cached UUIDs, SDP queries and actual HFP stages. Phone microphone/SCO audio is
not started. See the [recognition-only implementation and verification](../../research/virtual-microphone/RC2_RECOGNITION_ONLY.md).

The **microphone button** beside "Go live" sends the phone's own microphone in place of DJI Fly's
audio (silence on an RC 2), so the pilot can talk over the broadcast. `PhoneMicrophone.kt` records
48 kHz mono and encodes AAC-LC with MediaCodec, the format DJI Fly sends; relay-core
(`phone_audio.rs`) puts the frames on the drone's timeline and drops DJI Fly's audio until the
button is off again. Frames go out only while the drone's picture comes in. While it is on, the
foreground service adds the `microphone` type, so the voice keeps going with the screen off.

The Android app does not use DJI SDK, Tauri, or a WebView. Phase 8 contains a secure,
reconnecting single-target stream-copy relay hosted by an Android foreground service:

```text
DJI RC 2 -> rtmp://<android-ip>:1935/drone -> Android -> one or more RTMP targets
```

The screen shows independent ingest/output state, source address, received and forwarded bytes,
bitrate, codecs and packet counts. Video/audio packets are forwarded without decoding or
re-encoding. Both `rtmp://` and `rtmps://` destinations are supported. RTMPS uses the current
Android platform trust roots, validates the full certificate chain and hostname, and provides no
insecure bypass. The temporary public-CA bundle is stored only in the app's non-backed-up private
directory while the service is active and is deleted on stop.

Instagram, TikTok, YouTube, Facebook, Twitch, Kick and custom RTMP destinations can be saved as
profiles. Profile metadata plus the encrypted credential blob are written atomically to the app's
non-backed-up private directory. Each stream key is encrypted with AES-256-GCM using a
non-exportable Android Keystore key and a fresh, random IV; the profile ID is authenticated as
additional data. Plaintext keys are never written to storage, logs, notifications or intent extras.
The activity passes only the selected profile IDs to the service, which decrypts each key
immediately before it attaches that platform to the native relay. Editing a profile without entering a new key preserves the
existing encrypted credential.

The receiver opens whenever the app is on screen, so DJI Fly can connect and its picture shows on
the phone before anything goes anywhere; the stream reaches a platform only between the user's
"Go live" and "End broadcast". Both run in a foreground service with a status
notification whose action ends the broadcast while live and closes the receiver otherwise. Swiping
the app away closes the receiver unless a broadcast is on, and `START_NOT_STICKY` keeps Android
from restarting a stopped receiver on its own. The storage file is excluded from cloud backup and
device transfer; if the Keystore key is unavailable or invalidated, the app reports the condition
instead of replacing or exposing the saved ciphertext.

The DJI Fly ingress URL deliberately matches the desktop product's fixed `/drone` path. It has no
separate inbound password, so the listener should only be used on a trusted local Wi-Fi network; it
is open only while the receiver's foreground service runs. The vendored `librtmp2` patch allows an
explicitly authorized application-only RTMP route (`app=drone`, empty publish name), which is how
clients such as FFmpeg and DJI Fly encode the single-segment `/drone` URL.

### DJI Fly compatibility

DJI Fly's RTMP client behaves like librtmp, and two of its habits broke the vendored `librtmp2`
server until they were fixed there (sessions captured from an RC 2 showed both):

- It answers the server's ping on chunk stream 2 with a type 1 header, although nothing was sent on
  that stream before. The reader now opens an unknown chunk stream from a type 1 header (message
  stream 0), as nginx-rtmp and SRS do; type 2 and 3 headers there are still protocol errors.
- It never sends Set Chunk Size, so every message it sends stays in 128-byte chunks. The server
  used to apply its own announced size (4096) to what it read as well, which cut the first
  keyframe apart and closed the connection a second after publishing. Only our own chunks change
  size now; the peer's change only when it announces one.

`librtmp2`'s tests replay those captured bytes, and CI runs them.

## YouTube account connection

YouTube can be connected through Google's native AuthorizationClient instead of pasting a stream
key. The editor asks for a channel, broadcast title, visibility (unlisted by default), and an
explicit made-for-kids choice. The service prepares a fresh broadcast on each Go live, binds it
to the saved reusable input, and enables automatic start/stop. Ending a broadcast also completes
it through the API, or deletes an unstarted event. HTTP work uses a separate serialized executor;
ending a pending preparation prevents it from attaching to the relay later. Other destinations
keep working independently.

The Android status badge and foreground notification describe **forwarding**, not viewer-visible
publication. Connected YouTube profiles show a read-only API status and visibility card while
the screen is active (15-second checks), with a link to the exact broadcast when found. A missing
session, failed request or non-live lifecycle never confirms that the broadcast is live. The card
does not change visibility or transition the broadcast.

Google access tokens stay in memory/Google Play services. Stream keys use the existing Keystore
encryption. Recoverable session metadata contains remote IDs and account identity only, in
no-backup private storage. Failed cleanup remains recorded for retry on the next service start.
Disconnect revokes Google access and deletes the local profile. Existing manually configured
YouTube profiles continue to work, and the manual editor remains available.

Cloud registration and an account-enabled physical-device test are required before claiming live
YouTube validation. See [the Turkish setup guide](YOUTUBE_SETUP.md). The native iOS account
connection is described in [the iOS setup guide](../ios/YOUTUBE_SETUP.md).

## Facebook account connection

Facebook can be connected without the Facebook SDK: the Meta app is a business app, whose
Facebook Login for Business needs a `config_id` the Android SDK cannot send. Facebook's OAuth page
opens in a Custom Tab, `FacebookRedirectActivity` receives `fb<App ID>://authorize/`, and the token
is kept AES-GCM encrypted with its own Keystore key (`FacebookLoginStore`). The editor lists the user's profile and the
Pages they may publish to, a title, and for the profile an explicit audience (Only me, Friends,
Public). Facebook gives every live video its own stream URL, so the profile stores no key: on each
Go live `FacebookBroadcastManager` creates a `LIVE_NOW` live video, records its ID, and passes the
URL to the relay in memory only. Ending ends the live video (or deletes one that never started);
recovery, ownership and cancellation follow the YouTube manager. A Page broadcast uses the Page's
access token, fetched when needed and never stored.

The status card polls the live video every 30 seconds (Graph API limits calls per user and hour)
and only says live when Facebook reports `LIVE`. App ID and login configuration come from
the `facebookAppId` / `facebookLoginConfigId` Gradle properties; without them the editor reports that
Facebook is not configured. See [the Turkish setup guide](FACEBOOK_SETUP.md).

## One title before starting

Go live first opens a title dialog with the last confirmed title, falling back to an existing
YouTube profile title and then Stream My Drone. Clear edits only the draft; Cancel neither saves
nor starts. Confirm snapshots selected destinations and the validated title (1–100 code points,
no angle brackets/control characters). The title survives notification permission and Instagram
setup in the ViewModel. Adding a destination to an ongoing broadcast reuses its current title.

The service independently validates the intent title before preparing any destination. Connected
YouTube receives a per-broadcast title override with account, visibility and made-for-kids settings
preserved. Instagram creates its draft with the chosen title and audience; a draft with another title or
audience is ended and prepared again before forwarding. Authentication remains on Instagram.
Manual stream-key destinations still receive the video, but their titles must be set on-platform;
the title dialog explains this when one is selected. No generic RTMP title-update API is implied.

## Instagram setup on the phone

Since 2026-12-05 the app prepares Instagram through Instagram's own web Live API, called from
inside the signed-in `www.instagram.com` page in a hidden WebView, instead of clicking through
Live Producer. This is Instagram's internal, unofficial API: it can change without notice, needs
an account with Live Producer access, and carries account-review/terms risk (accepted by the
owner). The iOS app runs the same script (`instagram-api.js`) the same way.

- **Connect Instagram** loads the home page in the WebView's own phone layout. A signed-out page
  answers `auth` without sending a request, and Instagram's login page opens in a secure
  full-screen dialog; returning to `www.instagram.com` resumes preparation.
- `assets/instagram-api.js` runs one action per evaluation (`create`, `start`, `end`, `status`)
  under a one-time token, and the app reads the outcome with `poll`, because `evaluateJavascript`
  cannot await a promise. A token never sends twice. Requests go through the page's
  `PolarisInstajax` helper, or `fetch` with the page's CSRF token and `fb_dtsg` if it is missing.
- `create` sends the title and audience (Practice → `REHEARSAL`, Public → `DEFAULT`) to
  `/api/v1/live/create/`. The returned `upload_url` is split at `/rtmp/` into server and key,
  validated again natively and saved encrypted. It also returns the signed-in account (username,
  name, picture URL) from the page's own viewer data; no extra request.
- While a draft exists the app sends Live Producer's heartbeat every 3 s
  (`/heartbeat_and_get_viewer_count/`); its `broadcast_status` drives the Live confirmation.
- Go live calls `/start/` once forwarding has output bytes and 3 s of video, retrying every 3 s
  within a 90 s deadline. End calls `/end_broadcast/` with an 8 s deadline, then cuts the ingest.
  An unused draft is ended when a new one is prepared and on sign-out.
- Failures become fixed codes (`auth`, `network`, `blocked-by-instagram`, `rate-limited`,
  `server`, `http-N`); Instagram's text never leaves the page. Logs hold only action, state and
  code. Login, challenge, checkpoint and other origins are never scripted.
- The editor shows the connected account (picture, @username, name) with a switch button, and a
  **Sign out of Instagram** action only while an Instagram `sessionid` cookie exists (cookie
  names only). Sign-out clears the WebView's cookies, web storage and cache and the stored
  account. The profile picture is the only request made outside the page: HTTPS, Instagram CDN
  hosts only, no redirects, at most 1 MB and 2048 px; it is stored in app files, which backups
  exclude.

Android may pause the WebView's JavaScript while the app is in the background; heartbeat and
start/end then wait. Long broadcasts in the background or with the screen locked are untested.
Manual Paste fields and the external desktop-browser guide remain a fallback.
See [the Turkish setup and test record](INSTAGRAM_MOBILE_SPIKE.md) for endpoints and test status.

## User interface

The app is one dark screen, laid out like a camera app, from the first launch to the end of a
broadcast. Until the drone's picture arrives, a small card sits where the picture will be: "Connect
the drone" with the RTMP address to type into DJI Fly, on the remote controller or the phone attached to it
(on one line, with a copy button), the DJI Fly menu path, the usual reasons it does not connect folded under "Not
connecting?", and "No drone? Try a test video". When the receiver is off, the phone is not on
Wi-Fi or the test video is starting, the card says so instead. Once the picture comes, it takes the
card's place; everything around it stays where it was. A three-page guide opens on first launch and
again from the settings button.

The platforms are Instagram, TikTok, YouTube, Facebook, Twitch, Kick and a custom RTMP server,
drawn as the desktop app's brand tiles. Switching on a platform without a stream key opens a
key-only screen whose server address is prefilled with the platform's published ingest; TikTok and
custom servers hand out their own address, so they ask for it. Instagram does too: Live Producer
shows a regional `rtmps://edgetee-upload-<region>.xx.fbcdn.net:443/rtmp/` host (for example `ist1-2`). The prefilled address can still be
changed:

| Platform | Default server address |
| --- | --- |
| YouTube | `rtmps://a.rtmps.youtube.com/live2` |
| Facebook | `rtmps://live-api-s.facebook.com:443/rtmp` |
| Twitch | `rtmp://live.twitch.tv/app` |
| Kick | `rtmps://fa723fc1b171.global-contribute.live-video.net:443/app` (the dashboard value wins if it differs) |

One or several platforms can be switched on; the broadcast goes to all of them at once. Each
platform has its own connection with its own retries, congestion handling and 20-second hold, so a
slow or failing one never holds up the others. Each one uploads the whole stream, which is why the
platforms sheet shows the combined upload once two or more are on. Instagram and TikTok hand out a
new key for every broadcast, so switching one of them on offers "Update key" right away.

### The screen

Around the connect card or the picture, and while live:

- Top left, what sends the picture ("Drone" or "Test video", with a green "Connected" dot); tapping
  it opens the connection details. DJI Fly does not tell the drone's model, so the card cannot name
  it. Top right, the stream's state: "Ready · Not broadcasting" in green, "Live · 00:12 · 4.2 Mbps"
  in red, "Reconnecting" or "Waiting for the drone · broadcast on" in amber. Its word shrinks to fit
  in every language.
- Under them, the picture's size, the incoming bitrate and the network as chips, and on the right
  the full-screen and settings (language, theme, help) buttons.
- At the bottom, a card with a switch per platform: the saved ones first, then Instagram, TikTok,
  YouTube and Facebook, and "Other" for Twitch, Kick and custom servers. Before going live a
  switch chooses the platform; while live it adds the platform to the running broadcast or ends it
  there, after asking (the last one ends the broadcast). A platform without a stream key opens its
  key screen; a long press edits the key. "1/4 active" counts the switched-on ones.
- Under that, "Preview" hides everything but the picture until a tap, the orange "Go live" (red
  "End broadcast" while live; before the picture comes it says why it waits) and "More" (the
  platforms sheet, technical details, stopping a test video). The platforms sheet, dark like the
  screen, has every platform with its switch and the saved ones with their stream keys.
- One note at a time sits above the platforms: why going live failed, why the drone's picture is
  gone while the broadcast is kept open, or the platform's own tip, such as pressing "Go live" in
  Instagram too. Each can be closed.
- By default the picture fills the screen when that cuts off little (a vertical picture from DJI's
  vertical mode on an upright phone, a wide one on a phone turned sideways) and is shown whole
  otherwise, with the rest of the screen in its colors, blurred and dimmed (a 32×18 copy of the
  frame taken with `PixelCopy` every 0.7 s). A double tap or the full-screen button switches between
  the two, and that choice is remembered. The activity handles rotation itself, so the decoder keeps
  running when the phone is turned.
- A picture that stops coming is dimmed so it never looks live, and the screen waits 2.5 seconds
  before the connect card comes back, so a short drop does not flip the screen. The screen stays on
  while the picture shows.
- Everything is sized for a 360 dp wide phone, so four platform tiles fit in a row: 52 dp cards and
  buttons, 22 dp icons, 11-16 sp text. Names shrink rather than being cut off at large font sizes,
  and the DJI Fly address stays on one line.

"End broadcast" ends only the broadcast: the drone stays connected, ready to go live again.

After a broadcast that went well the app asks for a store rating with Google Play's own card
(`ReviewMoment.kt`, the same rules in iOS's `ReviewMoment.swift`): a platform received the drone's own
video for at least 3 minutes, no platform had to reconnect and the upload kept up, and the pilot ended
it. The card then comes about a second later, over the drone's picture if that still shows, as soon as
nothing else is open: at most 30 minutes later, and not again for 120 days. The store decides whether
its card shows and never tells the app what came of it. "Rate the app" in the settings menu opens the
store page at any time but during a broadcast.

While live, the app keeps the broadcast's profile ids on disk (`OpenBroadcast.kt`, the same on iOS).
If the system closes the app, the next start within 30 minutes offers to go live again once the
drone's picture is back. Off screen with no drone and no broadcast, the receiver closes after 30
minutes (`IdleReceiver`); opening the app opens it again.

The Rust core keeps a bounded tap of the ingest's video tags for it (about three
seconds); when the viewer falls behind, the tap drops its queue and restarts from the latest codec
header and the next keyframe, so the preview can never slow the relay. Each viewer has a session
number, so a closing view cannot stop its replacement. The phone's hardware decoder renders the
H.264 (legacy AVC, which DJI Fly sends) onto a SurfaceView, only while the app is visible (see
[Latency and continuity](#latency-and-continuity)).

"No drone? Try a test video" stands in for the drone, like the desktop app's test video:
its picture shows as the drone's would, and going live works the same way. The picked video is
published over loopback to the app's own `rtmp://127.0.0.1:1935/drone` ingest, exactly as DJI Fly
would: legacy handshake, `connect`/`createStream`/`publish`, answers to librtmp2's pings, samples
copied without re-encoding, paced in real time and looped. It therefore takes the same relay and
destination path as a real flight and needs no Wi-Fi. B-frames work (decode timestamps are rebuilt
from the sorted presentation times).

A video that DJI Fly could not have sent is converted first, with Media3 Transformer, into what
DJI Fly sends: H.264 High at level 4.0 with a 720-pixel short side, 30 fps, 4 Mbps and a keyframe
every second, with AAC sound, from its first 60 seconds. Left alone, Media3 asks for the
encoder's highest level (6.0 on a Galaxy S23). A progress bar shows meanwhile, and the result is cached, so the same video
starts at once the next time. Conversion covers:
- phone recordings, which are often 4K at 50–100 Mbps. One stalled a live test: more than the
  uplink or any platform takes, and the relay does not re-encode;
- videos without AAC sound, which get a silent track. Drone footage is usually silent, and
  Instagram showed nothing of such a stream while YouTube played it;
- H.265/HEVC and HDR videos (HDR is tone mapped);
- videos displayed rotated, which are encoded standing up because FLV carries no rotation.

A video already like DJI Fly's goes out as it is: H.264 with AAC sound, at most 720p, 31 fps and
5 Mbps, upright and SDR.

The themes match the desktop app: Light (the default), Dark, Midnight blue, Sand and System, picked
from the settings button and stored on the device. They color the guide, the key screen and the
dialogs; the main screen and its sheets stay dark, like a camera app. Every theme's
text/background pairs meet WCAG AA contrast.

The connect card prefers the Wi-Fi client address, then the phone's own hotspot, and never offers
mobile-data, VPN or 464XLAT addresses, which the RC 2 cannot reach. The address refreshes every few
seconds while the app is visible. The key screens do not set `FLAG_SECURE`, so they can be screen
recorded (store review videos need this); the stream key stays masked unless the user shows it. The launcher, themed and
notification icons are vector versions of the desktop icon (`src-tauri/icons/source.svg`).

## Languages

The app has the desktop app's 15 languages: English (the default), Español, 中文（简体）, 中文（繁體）,
العربية, हिन्दी, Português, Русский, Français, Deutsch, 日本語, 한국어, Bahasa Indonesia, Italiano and
Türkçe. It follows the phone's language. On Android 13 and later the globe button in the top bar
picks another one, stored by Android as the app's own language (the same choice as Settings → Apps
→ StreamMyDrone → Language, which `res/xml/locales_config.xml` feeds); it applies at once,
including to the notification. Arabic is laid out right to left, and arrows that show a direction
are mirrored.

- The strings are in `res/values*/strings.xml`: English in `values`, Indonesian in `values-in`,
  Chinese in `values-b+zh+Hans` and `values-b+zh+Hant`. The terms follow the desktop translations,
  including the DJI Fly menu path. `TranslationsTest` fails if a language misses a string, changes
  a placeholder or lacks one of its plural forms, or if the language button and
  `locales_config.xml` disagree.
- Platform names go into sentences through phrases (`on_instagram` is "on Instagram" and
  "Instagram'da", `to_instagram` is "to Instagram" and "Instagram'a"), so languages that inflect
  names read naturally. They are written for the middle of a sentence; a sentence that starts with
  one is capitalized.
- Messages from the service and the Rust core are put into words where they are shown (`UiText`),
  so switching the language also changes a message that is already on screen. The core sends codes
  (`receiver_not_running`, `listen_failed: <detail>`, output reasons such as `publish_rejected`);
  the app words them and adds the core's English technical detail in brackets.
- Numbers use the language's format ("4,2 Mbps" in Turkish, "4.2 Mbps" in English). Units stay
  as they are, as on the desktop.

## Latency and continuity

The preview aims for the lowest delay the phone allows:

- The decoder is a hardware one, preferring a component that advertises low latency (some
  Snapdragon phones list a separate `c2.qti.avc.decoder.low_latency`). It is tuned the way Moonlight's game-streaming
  client does it: `KEY_LOW_LATENCY`, the vendor switches for Qualcomm, Exynos, HiSilicon and
  Amlogic, and realtime priority. Qualcomm's decode-order output is only switched on when the SPS
  rules out reordering (`pic_order_cnt_type` 2, which DJI Fly sends). A decoder that rejects
  the tuning is started again without it.
- Input and output run on separate threads. A decoded frame is shown at once, and when several
  are ready only the newest is shown. Before this, a decoded frame waited for the next packet:
  on the emulator with a 720p30 stream, arrival-to-render fell from 36–45 ms to 11–17 ms on
  average (median 34 → 10 ms).
- The picture is a SurfaceView (`AndroidExternalSurface`), which the system composites directly:
  one frame less delay and no extra GPU copy compared with a TextureView. It stays in place while
  the app is in the background: Android takes its surface away and gives it back on return, and
  the decoder stops and starts with it.
- The Rust tap keeps the current GOP (up to 300 frames or 16 MB). A preview that opens mid-stream
  replays it at full decoder speed and skips frames more than 100 ms behind the newest input, so
  the live picture appears in about half a second instead of after the next keyframe. When every
  frame is still that late after 0.7 s, the decoder itself is slow and its frames are shown
  anyway (`LateFrames`).
- When the decoder has no free input buffer, which happens for a moment with the burst after a
  Wi-Fi hiccup, the feeder waits for one for up to a second. It used to skip the frame after
  100 ms, and a skipped frame freezes the picture until the next keyframe, a second or two with
  DJI Fly. The relay queues the frames meanwhile, and the renderer skips the late ones.
- While the receiver runs, a low-latency Wi-Fi lock keeps the radio out of power save; otherwise
  the access point would hold the remote's packets until the next beacon. Android honors it
  while the app is on screen.
- The ingest and output threads run at nice −8 and the decoder threads at `DISPLAY` and
  `URGENT_DISPLAY` priority. RTMP sockets use `TCP_NODELAY`.

The broadcast survives what a field session throws at it:

- The core fans every frame out to the platform outputs as one shared buffer. A platform that
  falls behind loses only its own frames, and ending one leaves the others running.
- Each platform gets the drone's frames 3 seconds after their place on the drone's timeline, at
  the pace they were filmed (`Pacer` in relay-core). A Wi-Fi pause of up to 3 seconds between
  DJI Fly and the phone then never reaches the platform: in a Mac test with a 2.5-second pause,
  the largest gap the platform saw fell from 2.53 s to 0.07 s. The phone's own picture is not
  delayed. The reference point follows the earliest arrivals, so a late first frame or a drifting
  drone clock cannot leave a smaller cushion for long. "End broadcast" still sends the held
  seconds (for up to 4 seconds), so the pilot's last words on the phone microphone are not cut.
  When the drone is already sending, the platform is connected during those 3 seconds, so
  connecting does not add to them.
- If the drone drops (DJI Fly usually reconnects within seconds after a Wi-Fi hiccup), each
  platform connection stays open for up to 20 seconds. The new source's codec headers go out at
  its first keyframe, and the platform's timeline continues across the gap. Those frames leave
  right after the old source's held ones, so up to about 2.5 seconds without the drone never
  reach the platform; the 3-second cushion then grows back over the next seconds of stream
  (`Pacer::follow_on`).
- DJI Fly sends `releaseStream` before `publish`. The receiver lets that take over the `/drone`
  route from a stale connection and closes the old one, instead of refusing the reconnect until
  the old one times out. Any device on the network can do the same, which is another reason to
  use a trusted network.
- A slow uplink no longer grows the delay or drops the connection. Unsent output is measured
  including the kernel's TCP queue (`TIOCOUTQ`). Beyond about 1.5 seconds of stream, video skips
  to the next keyframe while audio goes on, like OBS's frame dropping.
- `librtmp2`'s client waited on the socket for the rest of a command it had already
  buffered, when the command was split across chunks. YouTube's `_result` to `connect` is
  240 bytes at the default 128-byte chunk size, and YouTube then waits for the client. So
  going live on YouTube failed with `connect_failed` after exactly the 3-second connect timeout,
  and connects to other platforms were slow. A test now replays YouTube's captured reply.
- `librtmp2`'s client used to report a full socket during `poll(0)` as a timeout, which turned
  every burst on a slow uplink into a reconnect (15 in 40 seconds on a 1.5 Mbps test link). That
  is fixed. A platform that takes no data for 10 seconds is reconnected. A backlog in the
  internal queue skips to the next keyframe instead of reconnecting.
- A platform connection that breaks after working for 10 seconds or more is replaced at once, and
  the new one starts with the frames since the last keyframe (`Replay` in relay-core), so the
  held 3 seconds cover the change. In a Mac test the gap the platform saw fell from 1.75 s to
  none. Viewers may see up to one keyframe interval again.
- "Save video to phone" in the Go live dialog (off at first, keeps the last choice, Android 10+)
  saves the broadcast in the gallery
  (`recording.rs` and `mp4.rs` in relay-core, `BroadcastRecorder` in both apps). What DJI Fly sends
  is copied as it is, before the pacer and independent of the platforms, with the sound the
  platforms get. A new file begins at the next keyframe when the picture's or the sound's format
  changes (quality switched in DJI Fly, phone microphone on or off), so sound is missing for up
  to one keyframe interval there. The media goes to a hidden gallery entry and what an MP4 needs to be
  playable to an index file in the app's folder about once a second; the end of the broadcast,
  or the next start after the app was killed, makes the video of them. Under 500 MB of free space the
  recording ends and the broadcast goes on.
- After the phone's network changes, a platform connection that takes no data for 3 seconds
  (instead of 10) counts as dead, for the next 20 seconds.
- `librtmp2` tries a platform's addresses side by side, IPv6 and IPv4 in turn, 250 ms apart. An
  IPv6 route that swallows packets used to take the whole 3-second connect timeout.

Short drops can be traced:

- The relay counts each pause of 0.7 seconds or more in the drone's video and each time DJI Fly
  starts publishing again. The technical details show both counts, the longest pause, and the
  phone's Wi-Fi signal, band and link speed (or that the phone is the hotspot).
- After three pauses or reconnects within a minute, a note over the picture says what usually
  causes them. The advice differs for a shared Wi-Fi and for the phone's own hotspot. It is not
  shown for a test video.
- The phone's Wi-Fi is sampled every 2 seconds while the picture comes over a shared Wi-Fi
  (`WifiWatch`). Two band switches (2.4 ↔ 5 GHz) within 5 minutes show a note before the freezes
  start: use the phone's hotspot, or give the router's 5 GHz its own name. With freezes and a
  signal at or below −70 dBm for 30 seconds, the freeze note gives that signal instead.
- `adb logcat -s DJIBridge` prints a line for each pause, each reconnect, each time the
  preview had to wait for a keyframe, and each change of a platform's state (for example
  `forwarding -> congested`) with the frames skipped for it so far. A platform that warns about
  too little video while nothing was skipped for it only got less from the drone.
- A picture that stops is dimmed only after a second, so a reconnect that is over at once does
  not flash the screen.
- If the controller's own screen freezes too, the drone's radio link is the cause. Otherwise it
  is the Wi-Fi between the controller and the phone. A router adds a second Wi-Fi hop, and on
  2.4 GHz it shares the air with the drone's link. The phone's hotspot on 5 GHz avoids both.

## Phase 7 device validation

The debug build was exercised on a Samsung SM-S911B running Android 16 (API 36). The
single-segment `/drone` ingest accepted H.264/AAC over both an ADB USB tunnel and direct Wi-Fi,
reported live bitrate plus codec/packet counters, survived activity backgrounding, and retained
its foreground service, partial wake lock and listener while the device entered doze. The profile
was reloaded after a process stop; its metadata remained readable while the plaintext test key was
absent from the private profile file. Graceful stop released the service, wake lock and port 1935.

The physical-device pass also corrected Android 16 safe-area handling and made the profile editor
scrollable/compact while the keyboard is visible. A longer RC 2 stream against a real external
destination remains the final end-to-end field test.

Moving the app to the background, switching apps or locking the screen no longer ties relay
lifetime to `MainActivity`. While live, the service holds a six-hour partial wake lock so the CPU
can continue handling the stream after screen lock; ending the broadcast and every stop/error/timeout
path release it. The receiver alone holds none, only the Wi-Fi lock described above. On Android 15 and newer, the platform limits `dataSync` foreground services to a total of six
background hours per 24-hour period; the service handles that timeout by stopping the native relay
and releasing its sockets. Battery/vendor settings can still impose additional device-specific
restrictions.

When the destination connection drops, the relay retries with bounded exponential backoff
(1, 2, 4, 8, then 15 seconds). It caches only public codec/metadata headers, waits for the next
video keyframe after reconnect, rebases timestamps for the new RTMP session and exposes reconnect
and dropped-packet counters in the UI. A source restart is no longer required after a temporary
target or Wi-Fi interruption. The same cache lets a broadcast start while the drone is already
streaming: the platform gets the codec headers and metadata first, then the stream from the next
keyframe.

## Toolchain

- Android Studio Quail 4 Patch 1 (2026.1.4.8)
- Android Gradle Plugin 9.4.1
- Gradle 9.6.0 (through the checked-in wrapper)
- Android SDK 36.1, target SDK 36, minimum SDK 28
- Java 17 bytecode
- Rust `aarch64-linux-android` target and `cargo-ndk`

## Build

```sh
cd mobile/android
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleDebug lintDebug
```

The Gradle build compiles and packages the native `arm64-v8a` RTMP library automatically. The
debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Phase 8 release packaging

The Android SDK/NDK and Rust/cargo-ndk versions are pinned, and CI runs Rust formatting, linting and
tests together with Android lint plus debug APK, minified release APK and release AAB builds. CI
artifacts are deliberately unsigned.

Distribution builds are signed only from environment variables; passwords are never accepted as
Gradle command-line properties or stored in the repository. Keep the release/upload keystore and
its backup outside the checkout, then export these values locally:

```sh
export ANDROID_SDK_ROOT="$HOME/Library/Android/sdk"
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export DJI_ANDROID_KEYSTORE_PATH="/absolute/path/to/private-release-key.jks"
export DJI_ANDROID_KEYSTORE_PASSWORD="..."
export DJI_ANDROID_KEY_ALIAS="..."
export DJI_ANDROID_KEY_PASSWORD="..."
```

Build and cryptographically verify both distributable formats with:

```sh
cd mobile/android
./scripts/build-release.sh
```

The script produces `app/build/outputs/apk/release/app-release.apk` and
`app/build/outputs/bundle/release/app-release.aab`, verifies both signatures and prints their
SHA-256 digests. Never commit a keystore or its credentials. Losing the signing key prevents future
updates outside Play App Signing, so creating and backing up the production key remains an explicit
release-owner step.

## Instagram publication versus forwarding

RTMP outbound bytes confirm delivery, not publication. Instagram counts as live only after its
`/start/` answer names a live media, and stays live while the heartbeat reports
`broadcast_status: active` with forwarding output; `stopped` or `hard_stop` clears it.

For a single Instagram destination, the top badge and Android notification switch from Forwarding to Live only when that
same profile has both current platform confirmation and a nonempty forwarding output. Its timer
starts at confirmation. In multiple-platform details, the Instagram row can show Live independently;
a confirmed Instagram does not label unconfirmed/manual destinations live. Transport statistics and
other unverified destinations keep Forwarding. Confirmation is held in memory and is not restored
following process death.

Instagram selection does not show a manual Update key snackbar or renewal button. The saved
managed connection says it is prepared automatically, with an Edit/settings action for account
or fallback settings. Explicit manual fallback profiles retain their stored-key summary instead
of promising automatic setup. Manual TikTok renewal prompts are unchanged. Start still prepares
a fresh Instagram connection automatically whenever the retained title/audience session is missing.
