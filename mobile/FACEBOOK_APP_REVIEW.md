# Meta App Review — Stream My Drone (App ID 1140011221710660)

Answers used in the App Review submission (2026-11-12). Business: InnSol Bilgi Teknolojileri A.Ş.,
Business Verification approved 2026-11-11; the app was marked as a Tech Provider the same day.
Requested: `publish_video`, `pages_show_list`, `pages_read_engagement`, `pages_manage_posts`,
`public_profile`, Live Video API. `business_management` was removed from the submission (never called).

## Screencast (one recording, reused for every permission)

Record on a phone with English UI, 1–3 minutes, no cuts:

1. Open Stream My Drone → enable **Facebook** → **Connect Facebook account**.
2. Facebook Login for Business opens: log in, the permission screen shows all four permissions → continue.
3. Back in the app: the destination list shows **your profile** and your **Pages** (pages_show_list).
4. Pick the profile, audience **Only me**, enter a title → Save.
5. Tap **No drone? Try a test video** (or connect DJI Fly) → **Go live**.
6. The status panel shows "Facebook confirmed: live"; tap it → the live video opens on Facebook.
7. **End broadcast** → the live video on Facebook shows as ended.
8. Repeat 4–7 with a **Page** as the destination (pages_read_engagement + pages_manage_posts).
9. Optional: **Disconnect Facebook** to show the permissions being removed.

## publish_video

```text
Stream My Drone forwards the live video of a DJI drone (received from the DJI Fly app over the local network) to streaming platforms. When the user chooses Facebook and taps "Go live", the app uses publish_video to create a live video on the user's own timeline (POST /{user-id}/live_videos with status=LIVE_NOW, the title the user typed and the audience the user picked) and streams the drone video to the secure_stream_url that Facebook returns. While live, the app reads the live video's status (GET /{live-video-id}?fields=status,permalink_url) to show "Facebook confirmed: live" and a link to the video. When the user taps "End broadcast" the app ends the live video (POST /{live-video-id} end_live_video=true). The app never posts anything else and never publishes without the user tapping "Go live". The stream URL is kept in memory only and never stored or sent to our servers; we have no servers.
```

## Live Video API

```text
The Live Video API is the core of the Facebook destination in Stream My Drone. For every broadcast the user starts, the app creates one live video on the destination the user chose (their profile, or a Page they manage) with POST /{target-id}/live_videos (status=LIVE_NOW), sends the drone's H.264/AAC stream to the returned secure_stream_url over RTMPS, polls GET /{live-video-id}?fields=status,permalink_url every 30 seconds to show the broadcast state in the app, and ends the live video when the user taps "End broadcast". Nothing is created without an explicit "Go live" tap, and only one live video exists per broadcast.
```

## pages_show_list

```text
After a user connects Facebook, Stream My Drone lists the Pages the user manages (GET /me/accounts?fields=id,name,tasks) so the user can choose whether the drone broadcast goes to their own profile or to one of their Pages. Only the Page name and id are shown in the destination picker; the list is not stored or sent anywhere other than Facebook.
```

## pages_read_engagement

```text
When the user picks one of their Pages as the destination, Stream My Drone needs the Page access token to create the live video on that Page (GET /{page-id}?fields=access_token). The same token is used to read the status and permalink of the live video the app just created (GET /{live-video-id}?fields=status,permalink_url) so the app can show "Facebook confirmed: live" and open the broadcast on Facebook. The app does not read the Page's posts, comments, followers or insights.
```

## pages_manage_posts

```text
When the user chooses one of their Pages as the destination and taps "Go live", Stream My Drone creates a live video post on that Page (POST /{page-id}/live_videos with status=LIVE_NOW and the title the user typed) using the Page access token, streams the drone video to it, and ends that live video when the user taps "End broadcast". The app only creates and ends the live video for the broadcast the user started; it never edits or deletes other Page posts.
```

## public_profile

```text
Used to show which Facebook account is connected (name) and to make sure the same account is still signed in before each broadcast (GET /me?fields=id,name), so a live video is never created on someone else's account.
```

## Reviewer instructions

```text
Stream My Drone is a mobile app (iOS and Android) that receives the live RTMP video from the DJI Fly app on a DJI drone remote controller and forwards it to streaming platforms, including Facebook Live.

Important: until this review is approved, the Facebook connection is switched off in the public App Store / Google Play builds (they only accept a manually pasted stream key), because the permissions only work for app roles. The attached screencast was recorded with our test build, which is identical except for that switch. We can send an Android APK of the test build on request; it will become the store build once the permissions are approved.

You do not need a drone. To test:
1. Install the app, open it and tap "Skip" on the short guide.
2. Tap the Facebook tile, then "Connect Facebook account" and log in with your test Facebook user. Grant the requested permissions.
3. Choose your profile (audience "Only me") or a Page you manage, enter a title and save.
4. On the connect card, tap "No drone? Try a test video" and pick any video from the photo library; the app feeds it into its own receiver exactly as DJI Fly would.
5. Tap "Go live". The app creates a live video on Facebook and streams the test video to it; the status panel shows "Facebook confirmed: live". Tap it to open the video on Facebook.
6. Tap "End broadcast" to end the live video.

Facebook only allows going live from accounts older than 60 days, and from Pages/professional profiles that meet Facebook's follower requirement; otherwise Facebook returns an error that the app shows.
The app has no account and no server; tokens are stored only in the device's secure storage (iOS Keychain / Android Keystore).
```

## Live comments submission (2026-12-20)

Second submission: `pages_read_user_content` + **Business Asset User Profile Access**. Screencast
`comments-screencast.mp4` (5 min, Android emulator, Page "Sipports"; Facebook's own dialogs are partly in
Turkish because the test account's language is Turkish). Facebook never returns comments of a live video on a
personal profile (checked 2026-12-20: total_count 2, data empty), so the feature is for Page broadcasts only.

### pages_read_user_content

```text
Stream My Drone lets a drone pilot read the audience's comments while live on a Facebook Page. During a flight the pilot holds the remote controller and cannot open Facebook, so the app shows the comments on the pilot's own screen, over the drone picture.

While a live video that the app created on the user's Page is running, the app calls GET /{live-video-id}/comments?order=reverse_chronological&filter=stream&live_filter=no_filter&fields=id,message,created_time,from{name} with that Page's access token every 4 seconds. It does this only while the app is open and the comments are switched on.

The newest four comments (name and text) are drawn on the pilot's phone only. They are never added to the broadcast video, never stored on the device, and never sent to any server (we have no servers). The list is dropped when the broadcast ends. One tap on the comments button hides them and stops the calls. The app reads no other Page content: no posts, no comments outside the current live video, no messages.
```

### Business Asset User Profile Access

```text
Most viewers who comment on a Page's live video have no role on the Page. Facebook gives an app the commenter's name only with Business Asset User Profile Access. Stream My Drone shows that name next to the comment on the pilot's screen, so the pilot can see who asked a question and answer them by name during the live broadcast.

Only the name (from{name}) of people who commented on the live video the user is broadcasting is read. The app does not read profile pictures, IDs of other people, or any other profile data. Names are kept in memory only for the duration of the broadcast, are shown only on the pilot's own phone, and are never stored or shared.
```

### Reviewer instructions (addition)

```text
New in this submission: live comments for Page broadcasts (pages_read_user_content, Business Asset User Profile Access).

To test:
1. Connect Facebook in the app and choose a Page you manage as the destination ("Broadcast to"). Facebook only shares live-video comments with apps for Page broadcasts, not for personal profiles, and only lets a Page go live if it meets Facebook's live requirements (in our screencast the Page "Sipports").
2. Tap "No drone? Try a test video", pick any video, then tap "Go live". Wait for "Facebook confirmed: live".
3. From another account (or the same one), write a comment on the Page's live video on facebook.com.
4. Within a few seconds the comment appears with the commenter's name over the picture on the phone. It is visible to the pilot only; the broadcast video is unchanged.
5. The speech-bubble button on the right hides the comments (and stops reading them); tap it again to show them.
6. Tap "End broadcast" and confirm.

The screencast was recorded with our test build on an Android emulator. Facebook's own login dialogs appear partly in Turkish because the test Facebook account's language is Turkish; the app itself is in English.
```

## Resubmission (January 2027)

**Submitted on 2027-01-01** (submission 1216125100765938, status "Review in progress", Meta says up to 20 days).
Attached: `facebook-comments-screencast-2027-01.mp4`, `StreamMyDrone-review-2027-01.apk` and
`StreamMyDrone-simulator-2027-01.zip` (all in `~/Desktop/Stream My Drone App Review/`). Until then the form still
held the builds and the video of 12 November 2026, which do not have the comments; check the files under
"Reviewer instructions" before every submission.

Result of the 2026-12-20 submission, received 2026-12-31: `business_management` approved and the six older
permissions renewed; `pages_read_user_content` and **Business Asset User Profile Access** rejected with
"Screencast Not Aligned with Use Case Details". Meta wrote that the use case itself is allowed. The new recording
follows [FACEBOOK_SCREENCAST_PLAN.md](FACEBOOK_SCREENCAST_PLAN.md): `facebook-comments-screencast-2027-01.mp4`, 2:52,
1920×1080, recorded 2027-01-01. The times below are the times in that video. These texts replace the ones of 2026-12-20 above.

### pages_read_user_content

```text
Stream My Drone lets a drone pilot read the audience's comments while live on a Facebook Page. During a flight the pilot holds the remote controller and cannot open Facebook, so the app shows the comments on the pilot's own screen, over the drone picture.

New screencast, as requested in your feedback:
[0:12] The user is logged out, then completes Facebook Login for Business.
[0:50] The user gives the app access to the Page "Sipports".
[1:09] The user grants pages_read_user_content ("Read user content on your Page").
[1:22] In the app, the user selects the Page "Sipports" as the broadcast destination.
[1:48] The app is live on the Page. The live card shows the Page name: "Facebook · Sipports".
[2:02] A person writes two comments on the Page's live video on facebook.com.
[2:16] The app retrieves the comments and shows them on the pilot's screen, above the card with the Page name.

How the permission is used: while a live video that the app created on the user's Page is running, the app calls GET /{live-video-id}/comments with that Page's access token every 4 seconds. It does this only while the app is on screen and comments are switched on. Up to 100 recent comments are kept in memory so the pilot can scroll back.

The comments are visible only to the pilot. They are not added to the broadcast video, not stored on the device and not sent to any server (we have no servers). The list is dropped when the broadcast ends. One button hides the comments and stops the calls. The app reads no other user content on the Page.
```

### Business Asset User Profile Access

```text
Most viewers who comment on a Page's live video have no role on the Page or in our app. Stream My Drone shows the commenter's name next to the comment, so the pilot knows who asked a question and can answer that person by name during the live broadcast.

New screencast, as requested in your feedback:
[1:48] The business asset is the Page "Sipports". Its name stays visible on the live card: "Facebook · Sipports".
[2:02] A person engages with the Page: they comment on its live video on facebook.com.
[2:26] The app retrieves that person's name and shows it in bold above the comment text. An annotation marks it.

Only one user field is used: name, requested as from{name} on the comments of the live video the user is broadcasting. The app does not request profile pictures; the colored circle next to a comment is drawn by the app from the first letter of the name. Names are kept in memory only during the broadcast, are shown only on the pilot's own phone, and are never stored or shared.
```

### Reviewer instructions

```text
This submission answers your feedback of December 31, 2026. The new screencast shows the complete login, the permission being granted, the Page being selected, a person commenting on facebook.com, and the comments with the person's name appearing in the app. English captions explain each step. The facebook.com part is shown as screenshots taken during the same live video; waiting time is cut, and the login details are blurred.

In the recording the comments are written by Taner Özel, an administrator of the app, because until approval the app receives this data only for people who have a role on it.

What changed in the app: the live card now shows the name of the Page that is live, for example "Facebook · Sipports".

To test:
1. Open the app and tap "Skip" on the short guide.
2. Tap the Facebook tile, then "Connect Facebook account". Log in, choose a Page you manage and grant all permissions.
3. Under "Broadcast to", select the Page and tap "Save". Live-video comments are available to apps only for Pages, not for personal profiles. Facebook only lets a Page go live if it meets its live requirements.
4. Tap "No drone? Try a test video" and pick any video. No drone is needed.
5. Tap "Go live" and confirm the title. Wait for "Facebook confirmed: live".
6. From another account, comment on the Page's live video on facebook.com.
7. Within a few seconds the comment and the commenter's name appear over the picture.
8. The speech-bubble button hides the comments and stops reading them. Tap it again to show them.
9. Tap "End broadcast" and confirm.

Please use the attached test build. The public App Store and Google Play versions do not request pages_read_user_content until it is approved. The app uses Facebook Login for Business with a user's own login; it does not use a system user token and it has no server.
```

## Data handling

- Data processors / third parties with access to Platform Data: **none** (no server, no analytics).
- Responsible entity: InnSol Bilgi Teknolojileri A.Ş.
- Requests from public authorities in the last 12 months: **no**.
- Policies for such requests: we hold no Platform Data off-device, so there is nothing to disclose.
