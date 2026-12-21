# YouTube API kota artışı başvurusu

Hazırlandı: 2026-12-22. Form: <https://support.google.com/youtube/contact/yt_api_form>
(YouTube API Services – Audit and Quota Extension). Formu hesap sahibi doldurup gönderir.

## Neden gerekli

Kota Cloud projesine aittir: **bütün kullanıcılar günde 10.000 birimi paylaşır** ve kullanıcı sayısı
sürekli artacak. Kota bittiğinde yalnızca yorumlar durmaz; o gün (Pasifik saatiyle gece yarısına
kadar) kimse bağlı YouTube hesabıyla yayın başlatamaz.

| İstek | Birim | Sıklık | Saatte |
| --- | --- | --- | --- |
| `liveChatMessages.list` | 5 | 20 sn'de bir | 900 |
| `liveBroadcasts.list` (canlıyken) | 1 | 60 sn'de bir | 60 |
| **Bir saatlik yayın** | | | **960** |

Yayını hazırlayıp bitirmek yaklaşık 10 birim tutar. Yaklaşık beş dakika mesaj gelmeyen sohbet
40 saniyede bir okunur; tablolar en yüksek değeri gösterir.

| Günde yayın yapan (30 dk) | Yayın saati | Günlük birim |
| --- | --- | --- |
| 20 | 10 | ~9.800 (bugünkü sınır) |
| 50 | 25 | ~24.500 |
| 100 | 50 | ~49.000 |
| 200 | 100 | ~98.000 |

Yorumlardan önceki gerçek kullanım (Cloud Console, 2026-11-23 – 2026-12-22): çoğu gün 500 birimin
altında, en yoğun gün yaklaşık 1.950.

## Yorumları mağaza sürümünde açma

Kota artana kadar yorumlar yalnızca Debug derlemede açık. Artış onaylanınca:

1. Yeni limiti Cloud Console'da gör (**Queries per day**).
2. Android: `mobile/android/app/build.gradle.kts` → release `YOUTUBE_COMMENTS` = `true`.
3. iOS: `YouTubeProfileEditor.swift` → `AccountConnection.youtubeComments` = `true`.
4. Okuma sıklığını (`YOUTUBE_COMMENT_POLL_MS`, `youTubeCommentPoll`) ancak yeni limite göre kısalt.
   Eski sürümler telefonlarda kalır: yayımlanan sıklık sonradan geri alınamaz.
5. Güncel gizlilik politikası sürümden önce yayında olmalı (`#youtube-live-chat`).
6. Kullanım %50'yi geçince haber verecek bir Cloud Console kota uyarısı kur; yeni artışı o zaman iste.

## Forma yapıştırılacak metin (İngilizce)

Köşeli parantezleri sen doldur; tahmin yazma.

**Project:** `streammydrone`, project number 976687442774

**API client:** Stream My Drone — Android (`com.streammydrone.app`), iOS (App Store ID 6818233095).
Website: https://streammydrone.com — Privacy policy: https://streammydrone.com/privacy-policy.html

**What the app does**

> Stream My Drone lets drone pilots broadcast live from their drone to their own YouTube channel using
> only a phone. The user signs in with Google and picks their channel. The app then creates a live
> broadcast, binds it to a reusable stream, checks its status and completes it when the pilot stops.
> While the broadcast is live, the app shows its live chat to the pilot over the camera picture, so the
> pilot can follow the audience without a second device. The chat is read-only and only for the
> broadcast the user started in the app. Messages are kept in memory (the latest 100), are never stored
> and are never sent to our servers. The app has no backend: every request goes directly from the
> user's device to YouTube.

**API methods used**

> channels.list, liveStreams.insert, liveStreams.delete, liveBroadcasts.insert, liveBroadcasts.bind,
> liveBroadcasts.list, liveBroadcasts.transition, liveBroadcasts.delete, liveChatMessages.list.

**Why the default quota is not enough**

> We request 100,000 units per day. Reading a live chat costs 5 units per call. We read it every
> 20 seconds, which is 900 units per hour, and check the broadcast status once a minute, which is
> 60 units per hour. One hour of live broadcast therefore uses about 960 units, and the default
> 10,000 units cover only about 10 broadcast hours per day for all of our users together.
>
> The app is available worldwide and our user base keeps growing. Current installs: [Android: …, iOS: …].
> 100,000 units cover about 200 thirty-minute flights per day. When the shared quota runs out, no user
> can start a YouTube broadcast from the app until the next day, so we need headroom ahead of growth.

**How we keep usage low**

> - Chat is read only while the broadcast is live, the app is on screen and the user has comments
>   turned on. Hiding and showing them again never adds a request.
> - After about five minutes without messages, the interval doubles to 40 seconds.
> - We always honour pollingIntervalMillis and continue with nextPageToken.
> - After a quota error the app stops reading chat for the rest of that broadcast.
> - The live chat ID comes from the status request we already make, so it costs nothing extra.
> - We do not use search.list.

**Before chat was added:** daily usage was mostly below 500 units, with a peak of about 1,950
(23 November – 22 December 2026).

## Göndermeden önce

- Güncel gizlilik politikası yayında olmalı; incelemeci metni oradan kontrol eder.
- Kurulum sayılarını Play Console ve App Store Connect'ten al.
- İncelemeci yorumları görmek isterse Debug derlemeyle kısa bir ekran kaydı çek: yayını başlat,
  sohbete yaz, mesajın uygulamada göründüğünü göster.
- Google Auth Platform'daki kapsam açıklamasına da sohbet okumayı ekle. Kapsam değişmiyor
  (`youtube.force-ssl`), ama kullanım amacı genişliyor.
