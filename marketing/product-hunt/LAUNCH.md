# Stream My Drone: Product Hunt lansmanı

Hedef gün: **24 Aralık 2026 Perşembe**. Yayın 00:01 PT = **11:01 TSİ**, sıralama 25 Aralık 11:00 TSİ'de kapanır.
Durum: 23 Aralık akşamı **planlandı**. Tarih, taslak sayfasındaki Reschedule ile değiştirilebilir.

## 1. Araştırma özeti

- **Bu bir yeniden lansman.** Ürün 22 Eylül 2026'da "DJI Live Bridge" adıyla yayınlandı (2 puan). İki aydan fazla
  geçtiği için ayrı izin gerekmiyor; yeni lansman mevcut ürün sayfasına eklenir. İkinci bir sayfa açma: tekrar
  kontrolünü aşmaya çalışan lansmanlar kaldırılıyor. Büyük güncelleme: Android + iPhone uygulamaları, yeni ad.
- **Bu haktan sonra** aynı ürün için en az iki ay beklemek (ya da istek göndermek) gerekir.
- Öne çıkarma (Featured) editör kararıdır: özgünlük, net fark, sade dil, denenebilir ürün.
- Oy istemek yasak ("please upvote" yok, oya ödül yok, toplu DM yok). "Dene, yorum yaz, geri bildirim ver" serbest.
- Gün seçimi: Product Hunt "ilk sırayı garanti eden gün yok" diyor. Eski veriye göre (Databar, 2019-2022) 24 Aralık'ta
  oylar düşüyor: 23 Aralık 2022'nin ilk üçü 474/408/333 oy aldı, bir hafta önce 2126/1371/968.
  Yani rekabet az, trafik de az.
- Rakip durumu: Dronestream App for DJI 2019'da 7 puan aldı. Telefonda çoklu yayın yapan bir drone uygulaması bulunamadı.

## 2. Product Hunt alanları (kopyala-yapıştır)

**Name** (en çok 40): Stream My Drone

**Tagline** (en çok 60):
Live stream your DJI drone from your phone, no computer

**Description** (en çok 500):
Stream My Drone turns your phone into a live-streaming bridge for DJI drones. DJI Fly sends the picture to your phone over Wi-Fi or hotspot, and the app sends it to YouTube, Instagram, Facebook, TikTok, Twitch, Kick or any RTMP server, several at once. Preview before you go live, talk over the stream with your phone's mic, and reconnect after short drops. No cloud server, no watermark, no subscription. Android and iPhone, plus a free open-source app for Mac and Windows.

**Links:** https://streammydrone.com/
- Google Play: https://play.google.com/store/apps/details?id=com.streammydrone.app
- App Store: https://apps.apple.com/app/stream-my-drone/id6818233095
- GitHub: https://github.com/tanerozel/dji-live-bridge

**Launch tags** (en çok 3): Drones, Streaming Services, Android
**Pricing:** Free Options (telefon uygulamaları tek seferlik ücretli, masaüstü sürümü ücretsiz)
**Logo:** `gallery/logo-480.png`
**Gallery:** `gallery/01-hero.jpg` → `06-desktop.jpg`, bu sırayla
**Video:** 39 sn, `marketing/promo-video/out/yatay/stream-my-drone-yatay-en-ph.mp4`, YouTube'da liste dışı: https://youtu.be/xEdk1fXljtc

Galeri ve videodaki telefonlar `live-phone.js` ile çizilir: gerçek drone görüntüsü üzerinde akan yorumlar ve yazılan yorum. İsimler, yorumlar ve izleyici sayıları temsilidir; görsellerin altında ve YouTube açıklamasında bu yazıyor. Pilot telefonu uygulamanın gerçek ekranıdır. Görseller: `./render.sh`, video: `node marketing/promo-video/yatay/build.mjs en ph`.
**Taslak:** https://www.producthunt.com/posts/stream-my-drone/edit (ID 1379382, mevcut DJI Live Bridge ürün sayfasına bağlı)

**Maker comment:**

Hi Product Hunt, I'm Taner, the maker of Stream My Drone.

DJI Fly can send live video to an RTMP address, but getting from there to an actual broadcast usually means a laptop, OBS, or a paid cloud relay. That is a lot to carry when you are standing in a field with a controller in your hands.

Stream My Drone does that job on your phone:

1. Turn on your phone's hotspot and connect the DJI controller to it.
2. Type the address the app shows into DJI Fly (Live Streaming Platforms → RTMP).
3. Pick YouTube, Instagram, Facebook, TikTok, Twitch, Kick or your own RTMP server, and go live. You can use several at once.

The video goes from your phone straight to the platforms. There is no server of ours in between, no account with us, no watermark and no subscription.

You may have seen this here in September as DJI Live Bridge, a desktop app. Since then it has a new name and, more importantly, Android and iPhone apps, so you no longer need a computer. The Mac and Windows app is still there, open source and free to download.

Good to know before you try it:
- It works with DJI setups that offer RTMP in DJI Fly.
- If your controller has no screen, a second phone gives the best result.
- Plan for about 6 Mbps of mobile upload for each platform.
- No drone nearby? The app has a test video, so you can check the whole path first.

I would love to hear which drone and controller you fly, and what you would stream. What is missing for you?

## 3. Lansmandan önce kalanlar

Video, planlama ve ürün sayfası (ad, logo, açıklama, site) 23 Aralık'ta yapıldı. Açık kalanlar:

1. Site metinleri 23 Aralık'ta "Mac ve Windows ücretsiz" olarak düzeltildi; aynı gün yayına alındı (c8770b28).
2. App Store fiyatı 9,99 $, Google Play 4,99 $ (23 Aralık'ta mağazadan doğrulandı). Soran olacaktır; bilinçli değilse eşitle.
3. 23 Aralık 23.50 kontrolü: lansman "December 24th, 2026 12:01 AM PST" için planlı; ad, slogan, açıklama, video, görseller, 4 bağlantı ve ilk yorum yerinde.

## 4. Lansman günü (TSİ)

| Saat | İş |
|---|---|
| 10:45 | Sayfayı son kez kontrol et: ad, görseller, video, linkler |
| 11:01 | Yayında. Maker yorumunu kontrol et |
| 11:15 | LinkedIn ve X paylaşımı |
| 12:00 | Instagram hikâyesi (@streammydrone, @mardin.dron), YouTube topluluk gönderisi |
| 11:00-01:00 | Her yoruma en geç 30 dakikada cevap |
| 17:00-20:00 | ABD sabahı, en yoğun saatler: ekran başında ol |
| Ertesi gün 11:00 | Kapanış. Sonuçları yaz: puan, yorum, site ziyareti, Play/App Store indirmesi |

## 5. Paylaşım metinleri

**LinkedIn (EN)**
Stream My Drone is on Product Hunt today.

It takes the live picture from a DJI drone and sends it to YouTube, Instagram, Facebook, TikTok or any RTMP server, from your phone. No laptop, no OBS, no cloud relay in between.

It started in September as a desktop app. Pilots kept needing it where there is no desk, so now it runs on Android and iPhone.

If you fly, I would like to hear what works and what is missing: [PH LINK]

**X (EN)**
Stream My Drone is on Product Hunt today.

DJI drone → your phone → YouTube, Instagram, Facebook, TikTok, Twitch, Kick. Several at once, no computer.

Take a look and tell me what is missing: [PH LINK]

**Instagram / WhatsApp (TR)**
Stream My Drone bugün Product Hunt'ta! DJI drone görüntüsünü bilgisayarsız, sadece telefonla canlı yayınlıyor. Bir göz atıp fikrini yorum olarak yazarsan çok sevinirim: [PH LINK]

## 6. Hazır cevaplar

- **Which drones work?** Any DJI setup that shows RTMP under Live Streaming Platforms in DJI Fly. List: https://streammydrone.com/blog/which-dji-drones-can-live-stream/
- **Why not Restream or OBS?** They are good tools. With this one you don't carry a laptop, there is no monthly fee, and the video doesn't pass through another company's server. The trade-off: your phone uploads once per platform, so each one needs its own bandwidth.
- **Is it free?** The phone apps are a one-time purchase, no subscription. The Mac and Windows app is open source and free to download.
- **TikTok?** TikTok only gives stream keys to some accounts. If yours has one, use it on the phone. If not, the desktop app works as a virtual camera in TikTok LIVE Studio.
- **Do you collect my video or keys?** No. Keys stay in the phone's secure storage and the video goes straight to the platforms you choose.
- **Are you affiliated with DJI?** No, it is an independent app.
- **Which OS versions?** Android 9+ and iOS 17+; macOS 13+ and Windows 10/11.
- **Why do the two stores have different prices?** Today it is $4.99 on Google Play and $9.99 on the App Store, one time in both. No subscription, no in-app purchases.
- **How big is the delay?** Expect several seconds. The app holds the video for up to three seconds so short Wi-Fi drops don't reach viewers, and each platform adds its own delay. It is made for an audience, not for flying by.
- **Do I need two phones?** With a screen controller such as the DJI RC 2, one phone is enough. With an RC-N1, RC-N2 or RC-N3, DJI Fly already runs on your phone, so a second phone (an old one is fine) does the streaming.
- **DJI Mini 4K / older models / first DJI RC?** It depends on whether DJI Fly shows RTMP on your controller. Tell me your drone and controller and I'll check. The first DJI RC has no RTMP option.
- **Which platforms need a stream key?** YouTube, Instagram and Facebook: sign in once, no key. TikTok, Twitch, Kick and custom servers: server address and key.
- **Does it work with DJI Goggles 3?** Yes, tested with two phones: DJI Fly on one, Stream My Drone on the other.
- **How much mobile data?** Roughly 1-2.5 GB per hour for each platform, depending on the quality DJI Fly sends.
- **Does the Windows virtual camera work?** The Windows app is newer than the Mac one and less tested. If something fails, tell me your Windows version and I'll look into it.
- **Is the phone app open source too?** The code is in the same public GitHub repository: https://github.com/tanerozel/dji-live-bridge
- **Can I get a free code to try it?** (Kod verme kararı senin; verirsen listeden sıradaki kod.) Thanks for asking. Which phone do you use, and which drone do you fly?
- **It doesn't work for me.** Sorry about that. Which drone, controller and phone do you have, and what does the app show? Settings → Share broadcast report gives me the details I need.

## 7. Gün içi kısa paylaşımlar

Oy isteme; soru sor, fikir iste.

**17:00, X (EN):** Drone pilots: what stops you from going live today, the laptop, the stream keys or the signal? I'm answering questions on Product Hunt all day: [PH LINK]

**17:00, LinkedIn yorumu (EN):** The question I get most today is whether you need two phones. With a DJI RC 2, one is enough.

**20:00, Instagram hikâyesi (EN):** Launch day. Ask me anything about streaming your drone. [link çıkartması: PH LINK]

**20:00, Instagram hikâyesi (TR):** Bugün lansman günü. Drone ile canlı yayın hakkında ne merak ediyorsan sor. [link çıkartması: PH LINK]

**Ertesi gün (EN):** Thank you for the questions yesterday. The most useful one was: [en iyi soru]. Here is what I'm changing because of it: [cevap]
