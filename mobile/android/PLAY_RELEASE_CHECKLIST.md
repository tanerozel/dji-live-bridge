# Stream My Drone - Google Play release checklist

Last updated: 2026-10-30

This file records the Android release decisions and progress. Never add passwords,
private keys, recovery codes, or other credentials to this file.

## Application identity

- Play Store application name: `Stream My Drone`
- Package name: `com.streammydrone.app`
- Default store-listing language: English (United States), `en-US`
- Product type: Application
- Pricing: Paid application, one-time upfront Play Store purchase
- Subscription: None
- In-app one-time product: None; purchase is the app itself

## Android developer verification

- Friendly package name: `Stream My Drone`
- Package registration status: Verified
- Signing-key alias: `streammydrone-release`
- Keystore location (local only):
  `~/Library/Application Support/Stream My Drone/keys/streammydrone-release.jks`
- Certificate SHA-256 fingerprint:
  `85:19:CD:31:DB:05:B2:ED:97:52:89:A5:DD:25:B5:79:B4:C5:3E:EC:A3:C1:1C:C1:B8:CE:A7:72:6B:D0:96:6F`
- Certificate algorithm: 2048-bit RSA
- Certificate validity: 2026-09-25 through 2054-02-10
- Keystore backup: Pending confirmation

## Play Console application creation

- [x] Enter application name: `Stream My Drone`
- [x] Enter package name: `com.streammydrone.app`
- [x] Select default language: English (United States), `en-US`
- [x] Select product type: Application
- [x] Select pricing: Paid
- [x] Accept the Developer Program Policies declaration
- [x] Accept the US export laws declaration
- [x] Accept the Play App Signing terms
- [x] Create the Play Console application

## Initial Play Console setup

- Progress reported in Play Console: 12 of 13 tasks complete
- Remaining initial setup task: Default store listing (`en-US`)
- Store copy source: `mobile/android/PLAY_STORE_LISTING_EN_US.md`
- Translation import source: `mobile/android/PLAY_STORE_TRANSLATIONS.txt`

## Remaining release work

- [ ] Configure local release signing without committing credentials
- [x] Produce and verify a signed Android App Bundle (`.aab`): `0.1.0` / versionCode `1`, built
  2026-09-28 with `scripts/build-release.sh`; certificate SHA-256 matches the registered key;
  AAB SHA-256 `a03d5ee97a649f677ff8f3eceff34e5355b1ff8336f0eac2c6318320fcd6a0b2`
- [x] Create or verify the Google Play payments profile
- [ ] Verify payout bank account, public merchant details, and required tax information
- [ ] Set the paid app's base price and review country-specific prices
- [ ] Complete paid-app tax and compliance settings
- [x] Add a public privacy-policy URL
- [x] Complete the initial Data safety declaration
- [ ] Complete the release-specific foreground-service declaration
- [x] Complete content rating, target audience, ads, and app-access forms
- [x] Save the `en-US` app name, short description, and full description
- [x] Upload the `512 x 512 px` Play Store app icon
- [x] Prepare six Play-compatible phone screenshots at `1080 x 2160 px`
- [ ] Upload the six prepared phone screenshots in the documented order
- [x] Prepare the `1024 x 500 px` feature graphic at
  `mobile/android/store-assets/feature-graphic/stream-my-drone-feature-graphic-1024x500.png`
- [ ] Upload the prepared feature graphic
- [ ] Upload to an internal or closed testing track
- [ ] Keep Google Play automatic installer protection enabled
- [ ] Test the Play-protected build from a test track on a physical device
- [ ] Review the Play pre-launch report
- [ ] Complete a long RC 2 to phone to real RTMPS destination field test
- [ ] Promote to production only after the release checks pass

## Next update (after 1.5)

- [x] Google Play's rating card after a good broadcast (`ReviewMoment.kt`): at least 3 minutes of the
  drone's own video reached a platform, the pilot ended it, the picture is gone and no dialog is
  open; at most every 120 days. Play decides whether the card shows; it never does in a build that
  was not installed from Play. Store rules: no question before it and no button that opens it.
- [ ] Data safety: Google lists "user-entered data (rating and free-text review)" for the In-App
  Review library; check that the "other user-generated content" answer still covers it
- [ ] See the card once from the internal testing track (an account that has not rated the app)

- [x] An app closed in the middle of a broadcast offers to go live again (`OpenBroadcast.kt`)
- [x] A notice when another device replaces the one sending the picture
- [x] The receiver closes after 30 minutes with the app off screen, no drone and no broadcast
- [x] Twitch over RTMPS, for profiles saved with the old default address too
- [x] TalkBack says the state of every platform, and no longer the running time each second
- [x] Sideways, the platforms keep their size while a message shows, and the keyboard leaves the
  title and Go live in view
- [x] "Other" (Twitch, Kick, custom RTMP) is in view beside the four big platforms
- [x] The title is asked only when a platform takes it from the app; a missing platform is said up front
- [ ] iPhone turned sideways: the same screens, with and without the keyboard
- [ ] A real Twitch broadcast over RTMPS from a phone
- [ ] Screen off for 10 minutes while live, with the controller on the same Wi-Fi: Android 14 and newer
  may ignore the Wi-Fi lock then, so look for stalls in the broadcast report
- [ ] Two devices sending to the phone: the takeover notice shows
- [ ] TalkBack and VoiceOver once through a broadcast

## 1.5 (versionCode 6) update - 2026-12-08

- [x] librtmp2 answers DJI Fly's missing ping replies without closing it (no more reconnect
  every ~15 s); codec headers kept under congestion; broadcast report (black box) shareable from
  Settings; "upload can't keep up / lower DJI Fly to 30 fps" and "DJI Fly stopped video" tips
- [x] Signed AAB with `scripts/build-release.sh` (2026-12-08, same upload certificate
  `8519cd31…bd0966f`); lint, unit tests, APK/AAB signature checks passed; debug-only
  TranscodeProbe receiver absent from the release manifest
- [x] Release notes in 15 languages (`RELEASE_NOTES_1.5.txt`)
- [x] Production release `6 (1.5)`, 100%, all countries, notes in 15 languages; sent for review
  2026-12-08 without an internal test (managed publishing off: live when approved). No
  device-support changes against 1.4. Approved and live (user confirmed).
- [ ] Test the Play build with DJI Fly on a phone once it is live

## 1.4 (versionCode 5) update - 2026-12-05

- [x] Instagram connect through Instagram's web Live API in the signed-in page (no DOM clicking),
  account card with switch and sign-out; DJI Fly texts name the remote controller or its phone
- [x] Signed AAB with `scripts/build-release.sh` (2026-12-05, same upload certificate as 1.3);
  lint, unit tests, APK/AAB signature checks passed
- [x] Production release `5 (1.4)`, 100%, release notes in 15 languages (`RELEASE_NOTES_1.4.txt`),
  sent for review 2026-12-05 without an internal test. Managed publishing is off, so it goes live
  when approved. No device-support changes against 1.3.
- [ ] Instagram connect, account switch (⇄) and profile picture in the signed release (R8) build on a phone
- [ ] Instagram heartbeat with the screen locked / app in the background

## 1.3 (versionCode 4) update - 2026-11-29

- [x] Facebook "connect account" enabled in release (Meta App Review approved 2026-11-29)
- [x] Signed AAB with `scripts/build-release.sh` (2026-11-30, same upload certificate as 1.2)
- [x] Production release `4 (1.3)`, 100%, release notes in 15 languages (`RELEASE_NOTES_1.3.txt`),
  sent for review 2026-11-30 without an internal test (owner's request). Managed publishing is off,
  so it goes live when approved.
- [ ] Facebook login end to end in the signed release (R8) build on a phone; ending a broadcast

## 1.2 (versionCode 3) update - 2026-10-30

Play has only `0.1.0` / versionCode `1`; `1.1` (2) was never uploaded.

- [x] YouTube "connect account" enabled in release (Google OAuth verification approved,
  Audience In production)
- [x] Android OAuth client for the Play App Signing SHA-1 (see `YOUTUBE_SETUP.md`)
- [x] Privacy policy describes the microphone and Bluetooth (Nearby devices) use
- [x] All 15 store listing languages: full description, 8 screenshots and a localized feature
  graphic. tr-TR screenshots show the Turkish UI; the other 13 show the English UI with
  localized captions. Queued for review 2026-11-02 (AI-generated assets: none).
- [x] Signed AAB with `scripts/build-release.sh` (keystore passwords entered locally);
  certificate SHA-256 matches the registered key
- [x] Internal testing release `3 (1.2)` with release notes in 15 languages (2026-10-30).
  Tester link: https://play.google.com/apps/internaltest/4701396283667690224
- [x] Foreground service declaration (2026-11-02), unlisted demo videos on YouTube:
  - `connectedDevice`: continuous data transfer to an external device,
    https://www.youtube.com/watch?v=N3gVTbMXLLg (virtual microphone with DJI RC 2)
  - `dataSync`: network and local processing "Other" (earlier declaration, kept)
  - `microphone`: background audio input, https://www.youtube.com/watch?v=WQU24_BRZYY
- [x] Data safety (2026-11-02): videos, voice recordings and other user-generated content
  (broadcast title) are collected, processed ephemerally, not shared (user-initiated),
  for app functionality; not all data is encrypted in transit (plain RTMP); no accounts.
  The store page still shows "No data collected".
- [x] Internal testing on the S23 from Play (owner confirmed 2026-11-02)
- [x] `3 (1.2)` promoted to production (full rollout) and sent for review on 2026-11-02 together
  with the listing, data safety and FGS changes. Managed publishing is off, so it goes live
  when approved. 6 devices without a microphone or Bluetooth (~0%) lose updates.
- [x] Meta's App Review approved 2026-11-29 (Business Verification 2026-11-11):
  `FACEBOOK_ACCOUNT_CONNECTION` is on in release from 1.3 (4)
