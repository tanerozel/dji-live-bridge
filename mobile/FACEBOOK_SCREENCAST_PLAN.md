# Facebook yorum izinleri: yeni ekran kaydı planı

Hazırlandı: 2027-01-01. İstenen izinler: `pages_read_user_content` ve `Business Asset User Profile Access`.
Başvuru metinleri: [FACEBOOK_APP_REVIEW.md](FACEBOOK_APP_REVIEW.md), "Resubmission (January 2027)" bölümü.

Meta kullanım amacını kabul etti, yalnızca videoyu yetersiz buldu. İnceleyicinin görmek istediği dört şey:

1. Facebook'a giriş ve izin verme adımlarının tamamı
2. Sayfanın adı görünür şekilde seçilmesi
3. Yorumun Facebook'ta yazılıp uygulamaya canlı gelmesi
4. Yorumun ve yazanın adının, Sayfa adıyla aynı ekranda görünmesi

**Çekim yapıldı (2027-01-01):** `~/Desktop/Stream My Drone App Review/facebook-comments-screencast-2027-01.mp4`, 2:52.
Plandan farkları: yorumları Taner Özel yazdı (ikinci hesap yok), facebook.com tarafı aynı yayından alınan ekran
görüntüleri olarak kondu, 14. adım (yorumları gizle/göster) çıkarıldı. Sebebi iPhone sürümündeki hata: yorum listesi
ilk açıldığında boş kalıyor, ancak bir sonraki yorum gelince görünüyor. (Hata 1 Ocak 2027'de, kayıttan sonra düzeltildi.)

Hedef süre: 2–3 dakika. Ses gerekmiyor, Meta sesi dinlemiyor.

## Ekran düzeni

Mac ekranını kaydet, iki pencere yan yana dursun:

- **Sol:** iPhone 18 Pro simülatörü. Sayfa adını gösteren sürüm (1.7, test derlemesi) orada kurulu.
- **Sağ:** Tarayıcıda Sipports Sayfası. Bu pencerede **ikinci hesap** açık olsun, yorumlar buradan yazılacak.

Böylece yorumun Facebook'ta yazıldığı an ile uygulamaya düştüğü an aynı karede görünür.

## Çekimden önce

### 1. Yorum yazacak hesap (en önemli adım)

Meta, onay verilene kadar bu özellikleri yalnızca uygulamada rolü olan kişiler için açıyor. Rolü olmayan
birinin yorumu uygulamaya **adsız** gelebilir. O zaman video yine reddedilir.

- Yorumu senin hesabın değil, başka bir kişi yazsın.
- Bu kişi uygulamada **Tester** olsun: Meta paneli → App roles → Add People → Tester. Kişi daveti kabul etmeli.
- Çekimden önce kısa bir deneme yayını yap ve yorumun yanında adının çıktığına bak. **Ad çıkmıyorsa çekime başlama.**

### 2. Dil

- Simülatör: Settings → General → Language & Region → English. iOS'un giriş penceresi de böylece İngilizce olur.
- Uygulama: ayarlar (dişli) → Language → English.
- Yayını açan Facebook hesabı ve yorum yazan hesap: Facebook ayarlarından dil → English (US).

### 3. Temiz başlangıç

- Uygulamada Facebook bağlantısını kes (Disconnect Facebook account). Bu, uygulamanın hesabındaki Facebook
  iznini kaldırır; telefonundaki uygulamada da Facebook'u sonra yeniden bağlaman gerekebilir.
- Simülatörde Safari → facebook.com → çıkış yap. Kayıt, giriş yapılmamış durumda başlamalı.
- Simülatörün fotoğraflarında kısa bir drone videosu hazır olsun.
- Diğer platformları (YouTube, Instagram, TikTok) kapat, yalnızca Facebook açık kalsın.
- Uygulamada yorumlar açık olsun (sağdaki konuşma balonu düğmesi).
- Mac'te bildirimleri kapat, gereksiz pencereleri gizle.

### 4. Bilmen gerekenler

- Sipports'taki yayın **herkese açık** olur. Başlığı "Drone test broadcast" gibi sade tut, çekimden sonra videoyu silebilirsin.
- Giriş sırasında e-posta adresin ekranda görünür. Montajda bulanıklaştırılmalı. Şifre noktalı görünür.
- Kayıt: Mac'te Cmd+Shift+5 → "Record Entire Screen". Tek seferde, kesmeden çek.

## Çekim sırası ve altyazılar

Altyazılar İngilizce kalmalı, inceleyici bunları okuyacak. Her birini en az 4 saniye ekranda tut.

| # | Ne yapacaksın | Ekranda görünmesi gereken | Altyazı (İngilizce) |
|---|---|---|---|
| 1 | Uygulama açık, Facebook bağlı değil. 3 saniye bekle. | Solda uygulama, sağda Sipports Sayfası | `Left: Stream My Drone on the pilot's phone. Right: a viewer's browser on facebook.com.` |
| 2 | Facebook kutusuna, sonra **Connect Facebook account**'a dokun. | Bağlanma düğmesi | `The user is logged out. They tap "Connect Facebook account" to start Facebook Login for Business.` |
| 3 | E-posta ve şifreyle giriş yap. | Facebook giriş sayfası | `Complete Meta login flow: the user logs in to Facebook.` |
| 4 | Sayfa seçme adımında yalnızca **Sipports**'u işaretle. | Sipports adı ve işareti | `The user chooses which Page the app can access: "Sipports".` |
| 5 | İzin listesinde dur, 5 saniye bekle, sonra onayla. | Sayfadaki kullanıcı içeriğini okuma satırı | `The user grants pages_read_user_content: read user content on the Page.` |
| 6 | Uygulamaya dön. **Broadcast to** altında Sipports'u seç, **Save**'e dokun. | "Sipports / Page" seçili | `Back in the app, the user selects the Page "Sipports" as the broadcast destination.` |
| 7 | **No drone? Try a test video**'ya dokun, videoyu seç. | Görüntü geldi, READY yazısı | `A test video replaces the live drone picture, so no drone is needed for testing.` |
| 8 | **Go live**'a dokun, başlığı onayla. | "Facebook · Sipports" ve "Facebook confirmed: live" | `The app is live on the Page. The card shows the Page name: "Facebook · Sipports".` |
| 9 | Sağda Sipports'un canlı videosunu aç, yorum alanını göster. | Sayfa adı ve canlı video | `The same live video on the Facebook Page "Sipports", opened by a viewer.` |
| 10 | İkinci hesap yazsın: `Amazing view!` Gönder ve bekle. | Yorum önce sağda, birkaç saniye sonra solda | `A viewer comments on the Page's live video.` |
| 11 | Yorum uygulamaya gelince 5 saniye dur. | Yorum ve yazanın adı, altında "Facebook · Sipports" | `pages_read_user_content: the app reads the comment and shows it to the pilot, with the Page name below.` |
| 12 | Hiçbir şeye dokunma. Montajda yorum satırına yakınlaş. | Yorum yazanın adı | `Business Asset User Profile Access: the commenter's name is retrieved and shown next to the comment.` |
| 13 | İkinci hesap yazsın: `Where is this village?` | İkinci yorum da gelir | `New comments appear within a few seconds. Only the pilot sees them; they are not added to the video.` |
| 14 | Konuşma balonu düğmesine dokun, yorumlar gizlensin. Tekrar dokun, gelsin. | Yorumların kaybolup geri gelmesi | `This button hides the comments and stops reading them. Tapping again shows them.` |
| 15 | **End broadcast** → onayla. 3 saniye bekle. | READY, yorum listesi boş | `The broadcast ends. Comments and names are cleared and never stored.` |

4. ve 5. adımda Facebook'un pencerelerindeki yazılar biraz farklı olabilir. Önemli olan Sayfa adının ve izin
satırının okunması. Facebook ayrıca işletme seçmeni isterse Sipports'un bağlı olduğu işletmeyi seç.

## Çekimden sonra

Montajda yapılacaklar:

- E-posta adresini bulanıklaştır.
- Tablodaki altyazıları ekle.
- 5, 11 ve 12. adımlarda görüntüye yakınlaş; eski videoda yorumlar küçük kalmıştı.
- En az 1080p olarak dışa aktar.

Göndermeden önce kontrol et:

- [ ] Video, giriş yapılmamış durumda başlıyor
- [ ] Uygulama ve Facebook pencereleri İngilizce
- [ ] Sipports seçilirken adı okunuyor
- [ ] `pages_read_user_content` izninin satırı en az 5 saniye görünüyor
- [ ] Yorum önce Facebook'ta, sonra uygulamada görünüyor
- [ ] Yorum yazanın adı uygulamada okunuyor ve yayını açan hesaptan farklı
- [ ] Yorum ile "Facebook · Sipports" aynı karede
- [ ] E-posta adresi görünmüyor

## Gönderme

1. Meta paneli → Review → App Review → "Go to submission feedback" → **Request again**.
2. Yeni videoyu **iki iznin ikisine de** yükle.
3. Metinleri [FACEBOOK_APP_REVIEW.md](FACEBOOK_APP_REVIEW.md) dosyasından al; süreler dolduruldu.
4. Android APK'sını aynı klasördeki `StreamMyDrone-review-2027-01.apk` ile değiştir, eskisinde Sayfa adı görünmüyor.
5. Onay kutularını işaretle ve gönder.
