# App Store listing - English (U.S.)

Last updated: 2026-12-29. Character counts are checked against App Store Connect's limits.

**Status:** entered in the App Store Connect **1.6 draft** on 2026-12-28 with the new pictures and preview video;
**submitted for review on 2026-12-29** (build 7, manual release). The live page (1.5) still shows the October text until 1.6 is released. The live
English subtitle is Turkish by mistake; the draft fixes it. All entered texts: `app-store-texts-1.6.json`.

## Name (30)

Name, subtitle and keywords were changed on 2026-12-29 after the search analysis in `../ASO_1.6.md` (Claude + Codex)
and read back from the draft. English (U.K.) was added with the same texts;
it reuses the U.S. pictures and video.

```text
Stream My Drone: Live for DJI
```

## Subtitle (30)

```text
Easy live streaming, no PC
```

## Promotional text (170)

Can be changed at any time without a new version.

```text
Stream live from your DJI drone to YouTube, Instagram, Facebook and more at once. No computer needed. With an RC-N controller, you'll need a second phone.
```

## Description (4000)

```text
Stream live from your DJI drone to several platforms at once, without a computer. No capture card, no cloud service in between.

DJI Fly sends the drone's picture to Stream My Drone over Wi-Fi or your iPhone's hotspot. The app shows it to you first, then sends it to YouTube, Instagram, Facebook, TikTok, Twitch, Kick or any RTMP server, several at once.

HOW IT WORKS
1. Connect the DJI controller to your iPhone's Personal Hotspot, or put both on the same Wi-Fi.
2. Type the address the app shows into DJI Fly: Live Streaming Platforms → RTMP.
3. Connect your YouTube, Instagram, Facebook, Twitch or Kick account, or add a stream key for any other platform.
4. Check the picture and tap Go live.

NO STREAM KEY TO COPY
Sign in to YouTube, Instagram and Facebook once. The app creates each broadcast with your title and audience, starts it and ends it. Connect Twitch or Kick and the app fills in the stream key. For TikTok and custom servers, paste the server address and stream key.

MADE FOR THE FIELD
• Stream to several platforms at the same time
• Talk over the picture with your iPhone's microphone
• Read Instagram, Twitch and Kick comments over the picture while you are live
• Save the video of your broadcast to your iPhone
• Preview before anything goes public
• Automatic reconnection after short network drops
• A warning when your upload or Wi-Fi can't keep up
• Picture in Picture keeps the broadcast running while you use another app
• Test-video mode to try the whole path without a drone
• The picture is forwarded as DJI Fly sends it, without re-encoding
• Secure RTMPS with certificate checks
• 15 languages and five themes

ONE PHONE OR TWO?
With a DJI RC 2 or another controller with a screen, one iPhone is enough. If DJI Fly runs on your phone (RC-N1, RC-N2, RC-N3), use a second phone for Stream My Drone.

PRIVATE BY DESIGN
Stream My Drone has no account and no server of its own, and collects no data. Video goes from your iPhone directly to the platforms you choose. Keys and sign-ins stay in the iOS Keychain on this device.

BEFORE YOU BUY
• You need a DJI drone and controller whose DJI Fly app offers RTMP under Live Streaming Platforms
• Each platform decides who may go live; TikTok gives stream keys only to some accounts
• Plan for about 6 Mbps of upload for each platform
• RTMP is not encrypted, so use only a Wi-Fi network you trust between the controller and the iPhone
• This is a streaming app, not a flight-control app

One-time purchase. No subscription.

Stream My Drone is an independent product and is not affiliated with, endorsed by or sponsored by DJI or any streaming platform. DJI and the platform names are trademarks of their respective owners.
```

## Keywords (100)

Comma-separated, no spaces. App Review rejects other companies' or apps' names here
(Guideline 2.3.7), so no DJI or platform names.

```text
rtmp,multistream,broadcast,server,camera,platforms,multi,simulcast,relay,aerial,quadcopter,fpv,uav
```

## URLs and other fields

| Field | Value |
| --- | --- |
| Support URL | `https://streammydrone.com/` |
| Marketing URL | `https://streammydrone.com/` |
| Privacy Policy URL (App Information) | `https://streammydrone.com/privacy-policy.html` |
| Copyright | `2026 Taner Özel` |
| Primary category | Photo & Video |
| Secondary category | (optional) Utilities |
| Age rating | Every questionnaire answer "None" / "No" → 4+ |
| App Privacy | Data Not Collected |
| Price | Paid, one-time: USD 9.99, seen on the US store 2026-12-23 (base country United States, other countries equalized by Apple) |

## App Review information

- Sign-in required: **off** (the app has no account).
- Contact: name, phone and e-mail of the person App Review can reach.

Notes:

```text
Stream My Drone receives the live RTMP feed that the DJI Fly app on a DJI remote controller (for example the DJI RC 2) sends over the local network, and forwards it to RTMP/RTMPS servers the user sets up. It needs no account of its own and collects no data.

TESTING WITHOUT A DRONE
1. Open the app and tap "Skip" on the short guide.
2. On the connect card, tap "No drone? Try a test video" and pick any video from the photo library. The app publishes it into its own receiver exactly as DJI Fly would, and the preview appears.
3. To try a live output, switch on a platform (or "Custom RTMP" for any RTMP/RTMPS server), enter its stream key, then tap "Go live".

BACKGROUND MODE
The "audio" background mode is declared because Picture in Picture requires it. While live, leaving the app moves the drone's picture into Picture in Picture so the broadcast keeps running; the app plays no sound. Without Picture in Picture, the broadcast is ended cleanly after the short time iOS allows.

LOCAL NETWORK
The local network permission is used only to accept the incoming RTMP connection from DJI Fly on the remote controller.

PLATFORM NAMES AND ICONS
Platform names and icons are shown only so users can recognise which destination a saved stream key belongs to. The app is not affiliated with DJI or any of these platforms, as stated in the description.

OPTIONAL PLATFORM SIGN-IN (since 1.2)
The app itself has no account. For convenience, accounts can be connected instead of pasting a stream key:
- YouTube: "Connect account" uses Google Sign-In (scope youtube.force-ssl, verified by Google) to create the live broadcast on the user's own channel. The token stays in the device Keychain and is sent only to Google.
- Instagram: the user signs in on Instagram's own web page inside the app. From that page the app creates, starts and ends the live broadcast the way Instagram's own web Live Producer does; its stream key is kept only in the device Keychain. "Sign out of Instagram" removes the account and the web session.
- Facebook (since 1.3): "Connect account" opens Facebook's own login (Facebook Login for Business, permissions approved in Meta App Review: publish_video, Live Video API, pages_show_list, pages_read_engagement, pages_manage_posts, public_profile) to create a live video on the user's profile or Page. The token stays in the device Keychain and is sent only to Facebook.
- Twitch and Kick (since 1.6): the user approves access on Twitch's or Kick's own page; the app reads the stream key once and keeps it in the device Keychain.
While live, the comments of the user's own Instagram, Twitch and Kick broadcast can be shown on screen. They are not stored.
All are optional; "Enter stream key manually" works for every platform. Nothing is sent to the developer.

MICROPHONE AND BLUETOOTH
The microphone is used only after the user turns on "Phone microphone"; the voice replaces the drone's sound in the broadcast. It is sent only to the platforms the user broadcasts to. Bluetooth is only checked for availability in the connection diagnostics.

SAVING THE BROADCAST (since 1.6)
Off by default. If the user turns on "Save video to phone" in the Go live dialog, the broadcast's picture and sound (including the microphone, if on) are saved to the user's own photo library when the broadcast ends. Add-only photo access is asked for this. Nothing is uploaded.
```

### What's New in 1.6

```text
- Save the video of your broadcast to your iPhone.
- Connect your Twitch or Kick account: the app fills in the stream key.
- Read Instagram, Twitch and Kick comments over the picture while you are live.
- Steadier recovery after short drops, and an interrupted broadcast can be continued.
- Fixes and improvements.
```

### What's New in 1.5

```text
- Fixed DJI Fly reconnecting every few seconds, which made the stream stutter.
- If your upload can't keep up, the app tells you and suggests a lower DJI Fly quality (30 fps).
- The app tells you when DJI Fly stops sending video.
- New "Share broadcast report" in Settings: send us the details when a stream stutters.
- Fixes and improvements.
```

Turkish (tr):

```text
- DJI Fly'ın birkaç saniyede bir yeniden bağlanıp yayını takılatması düzeltildi.
- Yükleme hızı yetmezse uygulama haber verir ve DJI Fly'da daha düşük kalite (30 fps) önerir.
- DJI Fly görüntü göndermeyi durdurduğunda uygulama haber verir.
- Ayarlar'da yeni "Yayın raporunu paylaş": yayın takıldığında ayrıntıları bize gönderin.
- Hata düzeltmeleri ve iyileştirmeler.
```

### What's New in 1.4

```text
- Instagram connects faster and more reliably, in every app language.
- The Instagram screen shows the connected account; switch to another account or sign out in one tap.
- Clearer DJI Fly instructions, whether it runs on the remote controller or on the phone attached to it.
- Steadier stream to the platforms.
- Fixes and improvements.
```

Turkish (tr):

```text
- Instagram, uygulamanın her dilinde daha hızlı ve daha güvenilir bağlanıyor.
- Instagram ekranı bağlı hesabı gösteriyor; tek dokunuşla başka hesaba geç ya da çıkış yap.
- Kumandada ya da kumandaya bağlı telefonda çalışan DJI Fly için daha anlaşılır talimatlar.
- Platformlara daha kararlı yayın.
- Hata düzeltmeleri ve iyileştirmeler.
```

### What's New in 1.3

```text
- Connect your Facebook account: sign in with Facebook and the app creates the live video on your profile or Page for you, no stream key needed.
- Clearer warning when the phone's Wi-Fi is weak or keeps switching networks.
- Steadier stream through short Wi-Fi pauses.
- Fixes and improvements.
```

Turkish (tr):

```text
- Facebook hesabını bağla: Facebook ile giriş yap, canlı yayını profilinde ya da sayfanda uygulama oluştursun, yayın anahtarı gerekmez.
- Telefonun Wi-Fi'ı zayıfken ya da sürekli ağ değiştirirken daha anlaşılır uyarı.
- Kısa Wi-Fi kesintilerinde daha kararlı yayın.
- Hata düzeltmeleri ve iyileştirmeler.
```

### What's New in 1.2

```text
- Connect your YouTube channel: sign in with Google and the app creates the live broadcast for you, no stream key needed.
- Instagram connects in a few taps and prepares the live for you.
- Phone microphone: talk over your drone's picture during a live stream.
- Clearer platform list and connection buttons.
- Fixes and improvements.
```

Turkish (tr):

```text
- YouTube kanalını bağla: Google ile giriş yap, canlı yayını uygulama oluştursun, yayın anahtarı gerekmez.
- Instagram birkaç dokunuşla bağlanır ve canlı yayını senin için hazırlar.
- Telefon mikrofonu: canlı yayında dronun görüntüsünün üzerine konuş.
- Daha anlaşılır platform listesi ve bağlantı düğmeleri.
- Düzeltmeler ve iyileştirmeler.
```

### Reply to Guideline 2.1 "Information Needed" (2026-10-02)

The first submission came back with the standard request for new accounts: a screen recording on
a physical device plus answers to five questions, sent as a reply **and** put into the Notes
field above (this block replaces the Notes; it already contains the testing steps). Attach the
screen recording to the reply.

```text
Thank you for the review. The requested information follows; the attached screen recording was made on an iPhone 14 Pro Max running the latest iOS and starts with launching the app.

1. SCREEN RECORDING
Attached. It shows the whole app: launching it, the short guide, the connect card with the RTMP address DJI Fly publishes to, the test video standing in for the drone (the same path App Review can use without a drone, see 3), switching on a platform and entering its stream key, going live (the platform's own "you are live" notification appears), Picture in Picture keeping the broadcast running after leaving the app, and ending the broadcast. With a drone, the picture comes from DJI Fly on the remote controller instead of the test video; everything else is identical. The app has no account, no login, no user-generated content and no in-app purchases; it is a paid app with all features included.

2. PURPOSE AND AUDIENCE
Stream My Drone is for drone pilots and content creators who fly DJI drones with the DJI Fly app. DJI Fly can publish its live picture to one custom RTMP address only. This app receives that RTMP feed on the iPhone over the local network, shows a live preview, and forwards the same stream, without re-encoding, to one or more live streaming platforms at the same time. It replaces a computer or a paid cloud restreaming service in the field.

3. SETUP AND MAIN FEATURES
No account or login is needed.
- With a drone: put the iPhone and the DJI remote controller on the same Wi-Fi network (or use the iPhone's Personal Hotspot). Copy the address shown on the app's connect card (rtmp://<iPhone IP>:1935/drone) into DJI Fly → GO FLY → ... → Transmission → Live Streaming Platforms → RTMP and start the stream. The picture appears in the app.
- Without a drone: tap "Skip" on the guide, then "No drone? Try a test video" on the connect card and pick any video from the photo library. The app publishes it into its own receiver exactly as DJI Fly would, and the preview appears.
- Going live: switch on a platform tile, paste the stream key from that platform's live dashboard (the server address is prefilled where the platform publishes one; "Custom RTMP" accepts any RTMP/RTMPS server), then tap "Go live". "End broadcast" stops it. A stream key from the reviewer's own YouTube or other account works; the preview and test video need no key.
- While live, leaving the app moves the picture into Picture in Picture so the broadcast keeps running. This is why the "audio" background mode is declared; the app plays no sound. The local network permission is used only to accept the incoming RTMP connection from DJI Fly.

4. EXTERNAL SERVICES
The app has no server, account system, analytics, advertising, payment processor or AI service of its own, and collects no data. It connects only to:
- DJI Fly on the user's DJI remote controller or the phone attached to it, which sends the picture over the local network;
- instagram.com, only after the user connects Instagram: Instagram's own web page runs inside the app, and the account's profile picture is loaded from Instagram's image servers;
- the RTMP/RTMPS ingest servers of the platforms the user switches on (for example YouTube, Facebook, Instagram, TikTok, Twitch, Kick, or a custom server), using the user's own stream keys.
Stream keys are stored in the iOS Keychain on the device only. Apple frameworks used: VideoToolbox, AVFoundation/AVKit (Picture in Picture), Security (Keychain and certificate checks for RTMPS). The RTMP protocol is implemented by a bundled open-source Rust library with OpenSSL for RTMPS.

5. REGIONS
The app works the same in all regions. Whether a user may go live is decided by each streaming platform for the user's account.

6. REGULATION AND THIRD-PARTY MATERIAL
The app is not in a regulated industry and contains no protected third-party content. Platform names and icons are shown only so users can recognise which destination a saved stream key belongs to. The app is not affiliated with DJI or any streaming platform, as stated in the description.
```

Screen recording checklist (iPhone on the latest iOS, Control Center → Screen Recording,
microphone off, start the recording before opening the app):

1. Open the app from the Home Screen; show the guide and tap through or "Skip".
2. Show the connect card and the RTMP address, then start the stream in DJI Fly on the RC 2 (the
   iPhone does not record the RC 2's screen) and wait until the drone's picture appears (READY).
3. Switch on a platform, open its key screen, paste a stream key, save.
4. Tap "Go live", let it run a few seconds (LIVE timer and bitrate moving).
5. Go to the Home Screen: Picture in Picture keeps playing; come back to the app.
6. Open the technical details, then tap "End broadcast".
7. Optional: "No drone? Try a test video" to show the path App Review will use.

Keep it short (1–3 minutes). Stream keys are masked in the app, but do not show a platform's
dashboard with the key visible.

## Screenshots

Required sizes (App Store Connect scales them to the smaller displays):

- iPhone 6.9": `1290 x 2796` (or 6.5": `1284 x 2778` / `1242 x 2688`)
- iPad 13": `2064 x 2752` (or `2048 x 2732`) — required because the app runs on iPad

Take them from the iOS app, not from Android: App Review rejects screenshots that do not show
the app as it runs on the device (Guideline 2.3.3).

iPhone (`1284 x 2778` JPEG, no alpha; this account's slot is the 6.5" display), 10 per language for 1.6, in upload order:
`store-assets/promo-screenshots/concept-v3/<store locale>/01-live-hero.jpg` … `10-test-video.jpg`. Since 2026-12-29 the first
picture says "No computer. No subscription." (it no longer promises that one iPhone is enough) and "Pay once" is third.
Re-render with `source/render-v2.sh [locale …]`. The preview video is `store-assets/app-preview/app-preview-<store locale>.mp4`
(`source/build.py <locale>`); its end card has the same wording. `concept-v2` is the older set.

iPad 13" (`2064 x 2752` JPEG, no alpha), 10 per language for 1.6, in upload order:
`store-assets/promo-screenshots/concept-v3-ipad/<store locale>/01-live-hero.jpg` … `10-test-video.jpg`
(16 store locales, app screens and captions in that language).

Sources in `promo-screenshots/source/`: `v2-ipad.html`, `store-texts-ipad.js`, `raw-1.6-ipad/`; re-render with
`./render-v2-ipad.sh [locale …]`. The app was filmed on an iPad Pro 13" simulator with the scripts in
`store-assets/app-preview/source/filming/ipad/`. The old three-picture set is still in `en-US/ipad` and `tr-TR/ipad`.
