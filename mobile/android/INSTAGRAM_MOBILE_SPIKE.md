# Instagram: Android uygulama içi bağlantı

> **5 Aralık 2026'dan beri** Android, Instagram'ı sayfadaki düğmelere tıklayarak değil,
> Instagram'ın kendi web Live API'sini oturum açık `www.instagram.com` sayfasının içinden
> çağırarak hazırlar. Aşağıdaki iki bölüm bugünkü akışı anlatır. "Elle aktarım yedeği" dışındaki
> tarihli bölümler eski DOM otomasyonu dönemine aittir ve tarihçe olarak duruyor. iOS da aynı
> gün aynı betiğe (`instagram-api.js`) geçti; aşağıdaki akış iki platformda aynıdır.

## Uygulanan ana akış

1. Stream My Drone → Instagram → **Instagram'ı bağla**. Uygulama arkada gizli bir WebView'da
   `https://www.instagram.com/` sayfasını WebView'ın kendi telefon tarayıcı kimliğiyle açar
   (masaüstü kimliği ve 1100 px görünüm artık yok).
2. Oturum yoksa Instagram'ın giriş sayfası telefon görünümünde öne gelir; şifre ve 2FA
   Instagram'ın kendi sayfasında girilir. Giriş sayfalarından `www.instagram.com`'a dönülünce
   hazırlık kendiliğinden sürer.
3. Uygulama sayfanın içinde `instagram-api.js` ile `create` çağırır: başlık ve kitle
   (Alıştırma → `REHEARSAL` (3), Herkese açık → `DEFAULT` (0)) gönderilir; yanıttaki
   `broadcast_id` ve `upload_url` alınır. `upload_url` `/rtmp/` noktasından sunucu ve anahtar
   olarak bölünür, ikisi de yeniden doğrulanır ve profil Keystore şifrelemesiyle kaydedilir.
   Aynı yanıt, sayfanın elindeki oturum bilgisinden bağlı hesabı (kullanıcı adı, ad, profil
   fotoğrafı adresi) da döndürür.
4. Taslak hazırken uygulama her 3 saniyede Live Producer'ın kalp atışını gönderir
   (`heartbeat_and_get_viewer_count`); yanıttaki `broadcast_status` yayının durumunu verir.
5. **Yayına geç**: relay çıkışı bayt göndermeye başlayıp görüntü 3 saniye oturunca `start`
   çağrılır; olmazsa 3 saniyede bir, en fazla 90 saniye yeniden denenir. Yanıtta `media_id` ya da
   `product_type: live` varsa yayın başlamış sayılır. Üstteki "Yayında" göstergesi
   `broadcast_status: active` ve relay çıkışı birlikte varken yanar.
6. **Bitir**: `end_broadcast` en fazla 8 saniye beklenir, sonra Instagram girişi kesilir.
   Kullanılmayan taslak, yeni bir hazırlık başlarken ve çıkış yapılırken kapatılır.
7. Bağlıyken Instagram ekranı hesap kartını gösterir (fotoğraf, @kullanıcıadı, ad, "Bağlı").
   ⇄ düğmesi çıkış yapıp diğer hesabın girişini açar. **Instagram'dan çıkış yap** yalnız bu
   telefonda Instagram oturumu varken görünür.

Kullanılan uç noktalar (2026-12-05, Galaxy S23, Live Producer'ın kendi istekleri):
`/api/v1/live/create/` (`broadcast_message`, `visibility`, `internal_only=false`,
`preview_width=337`, `preview_height=600`, `source_type=203`), `/api/v1/live/{id}/start/`,
`/api/v1/live/{id}/heartbeat_and_get_viewer_count/`, `/api/v1/live/{id}/end_broadcast/`.
İstekler sayfanın kendi `PolarisInstajax` yardımcısıyla gider; o yoksa aynı istek sayfanın CSRF
belirteci, `fb_dtsg` ve `jazoest` alanlarıyla `fetch` ile gönderilir.

Bu, Instagram'ın resmî olmayan, iç web API'sidir: önceden haber verilmeden değişebilir, hesapta
Live Producer erişimi gerektirir ve Instagram kullanım koşulları/hesap doğrulaması açısından
risklidir. Riskler 2026-12-05'te uygulama sahibine anlatıldı ve kabul edildi. Herkese açık yayın
yalnız kullanıcının uygulamadaki açık **Yayına geç** isteğiyle başlar.

## Güvenlik ve gizlilik

- Betik yalnız `https://www.instagram.com` üst çerçevesinde çalışır; giriş, `challenge`,
  `checkpoint` ve `auth_platform` adreslerinde hiçbir istek göndermez (`blocked`). Oturum yoksa
  (`getViewerId` boş) istek göndermeden `auth` döner.
- İstekler hep sayfanın içinden, sayfanın kendi oturumuyla gider; çerez, oturum ya da belirteç
  native tarafa ya da başka bir HTTP istemcisine taşınmaz. `addJavascriptInterface` yoktur.
- Android `evaluateJavascript` bir promise'i bekleyemez: her çağrı tek kullanımlık bir belirteçle
  başlar, sonucu sayfada `Symbol.for('streammydrone.instagram.api')` altında saklanır ve native
  taraf `poll` ile okur. Aynı belirteç ikinci kez istek göndermez; depo en fazla 64 sonuç tutar.
- Girdi doğrulanır (başlık 1–100, kitle, yalnız rakamlardan oluşan yayın kimliği). Yanıtta yalnız
  5–30 haneli yayın kimliği ve `rtmps://` ile başlayan yükleme adresi kabul edilir.
- Hatalar sabit kodlara çevrilir (`auth`, `network`, `blocked-by-instagram`, `rate-limited`,
  `server`, `http-N`); Instagram'ın mesaj metni sayfadan çıkmaz. Günlüğe yalnız eylem, durum ve
  kod yazılır (`Instagram API: create ok`); anahtar, adres, çerez ya da hesap bilgisi yazılmaz.
- Hesap kartı: kullanıcı adı (`^[A-Za-z0-9._]{1,30}$`), ad (en fazla 64 karakter) ve profil
  fotoğrafı adresi sayfanın zaten elindeki veriden okunur; Instagram'a ek istek gitmez. Fotoğraf
  yalnız `*.fbcdn.net` / `*.cdninstagram.com` HTTPS adresinden, yönlendirmesiz, en fazla 1 MB ve
  2048 px olarak native indirilir (sayfa dışındaki tek istek). Kullanıcı adı ve ad uygulamanın
  `instagram_account` tercih dosyasında, fotoğraf uygulamanın dosyalarında durur; yedekleme
  kuralları uygulama verisini dışarıda tutar. Çıkış yapınca ikisi de silinir.
- Oturum var mı sorusu `instagram.com` çerezlerinde `sessionid` adının olup olmadığına bakar;
  çerez değerleri okunmaz.
- **Instagram'dan çıkış yap**: kullanılmayan taslağı kapatır, WebView'ın çerezlerini, web
  depolamasını ve önbelleğini siler, saklanan hesabı siler. Instagram'a yayın yapılırken kapalıdır.
  Bu bir Instagram yetki iptali değildir; uygulama böyle bir yetki almaz.
- WebView: Javascript ve DOM depolaması açık; dosya/content erişimi, karma içerik, üçüncü taraf
  çerezleri, kamera/mikrofon izni ve web hata ayıklaması kapalı. TLS hatası atlanmaz.
- Uygulama arka plandayken Android WebView'ın Javascript'ini duraklatabilir: kalp atışı ve
  `start`/`end` çağrıları o sırada bekler. Ekran kilitliyken ya da uygulama arka plandayken uzun
  yayın henüz denenmedi.

## Elle aktarım yedeği

**Elle yapıştır** bölümü eski adres/anahtar alanlarını ve harici tarayıcı yardımını açar. Android'in
Instagram linkini uygulamaya yönlendirmesini önlemek için tarayıcı paketi açıkça hedeflenir.
Tarayıcı keşfi eksikse Chrome/Brave/Samsung Internet/Firefox/Edge/Opera paketleri denenir.
Tarayıcıda Masaüstü sitesi açılır; Live Producer sekmesi kapatılmadan Son uygulamalar üzerinden
uygulamaya dönülür. Adres ve anahtar için iki açık Yapıştır düğmesi vardır.

Pano yalnız bu düğmelere basılınca tek düz metin olarak okunur; URI/intent içerikleri açılmaz,
arka plan dinleme veya dönüşte otomatik pano okuma yoktur. Anahtar maskeli kalır; başarılı
anahtar aktarımında hâlâ aynı içeriği taşıyan pano temizlenir. Bu yedek yol ana akış değildir.

## Doğrulama kaydı — 17 Ekim 2026

- Parser/güvenlik testleri: bölgesel RTMPS adresleri, benzer alan adları, anahtar eklenmiş tam URL,
  maskeli anahtarlar, query içeren anahtar ve tarayıcı fallback sırası.
- Native yakalama testleri: Javascript sonucu, boyut sınırı, yanlış origin, login/checkpoint ve
  uygulama/dosya protokollerinin reddi.
- `node --test mobile/android/scripts/test-instagram-capture.mjs`: yerel DOM fixture testleri;
  Türkçe/İngilizce etiket, şifreli anahtar alanı, giriş alanlarının hiç okunmaması, alt çerçeve,
  gizli/yanlış sunucu, maske ve belirsizlik senaryoları. Bunlar gerçek Instagram DOM kanıtı değildir.
- Galaxy S23 / SM-S911B (`RFCX413L56N`) üzerinde debug yükleme, uygulama açılışı ve PID doğrulandı.
- İlk harici tarayıcı denemesinde keşif filtresi hata verdi. Android sorgusu varsayılan Brave ve
  Instagram link yönlendiricisini gösterdi; filtre/fallback düzeltildi. Kullanıcı tarayıcının
  açıldığını doğruladı, fakat uygulama içi otomatik pencere istedi. Ana akış bu talebe göre değişti.
- Modal sürümü Galaxy S23'e yüklendi. Kullanıcı gerçek hesap denemesinde “Pencere açıldı ve
  bağlantı otomatik kaydedildi” sonucunu bildirdi. Bu, pencerenin açılması ve otomatik profil
  kaydı için cihaz kanıtıdır.
- Devam denemesinde kullanıcı “Aynı oturum korundu; Practice seçili ve önizlemede görüntü var”
  sonucunu bildirdi. Pencerenin aynı Producer oturumuna dönmesi ve görüntünün Instagram Practice
  önizlemesine ulaşması cihazda doğrulandı. Kaynağın drone/test videosu ayrımı, ses ve Practice
  yayınını başlatıp bitirme henüz ayrıca doğrulanmadı.
- Sonraki kontrolde kullanıcı uygulamanın aktarım gösterdiğini, ancak Instagram/YouTube'da
  görünür yayın bulamadığını ve Instagram'ın Canlı yayına geç ekranına erişemediğini bildirdi.
  Önizleme kanıtı herkese açık yayın kanıtı değildir. Bu sorun için aktarım başlatılırken aynı
  Producer penceresi otomatik açılır; görünür yayın düğmesine kaydırma yardımcısı eklendi.
  Yardımcı düğmeye basmaz ve kitleyi değiştirmez. Bu düzeltmenin cihaz testi henüz yapılmadı.
- Düzeltme kontrolü: 100 Android JVM testi ve 10 yerel Javascript fixture testi geçti;
  debug/release APK derlemeleri ve Android lint tamamlandı (0 hata, mevcut 6 uyarı).
- Kullanıcı aktarımı durdurduktan sonra Galaxy S23 tekrar bağlandı. Düzeltme
  `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile derlenip yüklendi:
  Gradle başarılı, `adb install -r` sonucu `Success`, MainActivity açılışı `Status: ok`,
  çalışan uygulama PID'si `9219`. Bu, yükleme/açılış kanıtıdır; yeni yayın penceresi
  geçişi, düğmeye kaydırma ve gerçek yayın sonucu henüz cihazda doğrulanmadı.
- Bu yüklemenin ardından kullanıcı ayrıntıyı netleştirdi: Instagram masaüstü sayfası açılıyor,
  fakat Instagram'ın kendi Canlı video modalı açılmıyor. Önceki düzeltme yalnız dış pencereyi
  açıyordu. Bu nedenle görünen Oluştur/Canlı video kontrolleri için sınırlı menü geçişi ve
  kaybolmuş Producer oturumunu hazırlamadan aktarımı başlatmama akışı eklendi. Menü geçişi
  giriş/2FA alanlarına dokunmaz; başlık, kitle, İleri ve Canlı yayına geç düğmelerine basmaz.
- Menü geçişi sürümü: 101 Android JVM testi ve 14 yerel Javascript fixture testi geçti;
  debug/release derlemeleri, lint (0 hata, mevcut 6 uyarı), site, TypeScript/ESLint ve zorunlu
  Rust kontrolleri tamamlandı (79 geçti, 6 gerçek-model testi kapsam dışı). Galaxy S23'e
  `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile yükleme başarılı, MainActivity
  açılışı `Status: ok`, PID `19966`. Canlı video hazırlık modalının otomatik açılması için
  yeni cihaz denemesi bekleniyor; fixture sonucu gerçek Instagram arayüzü kanıtı değildir.
- Kullanıcı bu sürümde de ana sayfada kaldığını bildirdi. PID `19966` için tanılama yalnız
  `Instagram setup: waiting` durumunu gösterdi: genel görünür diyalog koruması menü geçişini
  engelliyordu. Bu genel koruma kaldırılıp hedef kontrolün üstünde başka bir pencere olup
  olmadığı `elementFromPoint` ile kontrol ediliyor; arka plandaki bir kontrole programatik
  tıklama yapılmıyor. Bu ek düzeltmenin gerçek hesap sonucu henüz doğrulanmadı.
- Ek düzeltme 101 Android JVM ve 15 yerel Javascript fixture testiyle doğrulandı; debug
  derleme/lint başarılı. Aynı yükleme komutuyla Galaxy S23'e kuruldu (`Success`), MainActivity
  açıldı (`Status: ok`), PID `22776`. Kullanıcıdan yeni hazırlık ekranı sonucu bekleniyor.
- PID `22776` denemesinde kullanıcı yine ana sayfa/boş içerik bildirdi. Yardımcı kaydı
  `menu → unavailable`: Oluştur kontrolüne tıklama girişimi kaydedildi, Canlı video kontrolü
  algılanmadı; bu kayıt menünün gerçekten açıldığını kanıtlamaz. Kullanıcı Canlı video'ya elle
  dokununca da modalda içerik olmadığını bildirdi. WebView sağlayıcısı
  `com.google.android.webview 155.0.8059.43`, etkin/geçerli; mevcut Chromium/AndroidRuntime
  hata düzeyi kayıtlarında satır yoktu. Sebep henüz doğrulanmadı. Aynı hesap için Chrome
  masaüstü görünümünde karşılaştırma testi istendi; gerçek yayın hâlâ doğrulanmış değildir.
- Chrome karşılaştırması: kullanıcı aynı telefonda Canlı video ekranının açıldığını doğruladı.
  Geçici yerel tanılama APK'sında form değerleri/çerez/anahtar okunmadan yerleşim incelendi:
  Canlı video alt menüsü düz iç içe `span` öğeleri kullanıyordu; etikete doğrudan tıklanınca
  diyalog oluşuyor, fakat yüksekliği `40px`, içerik üst sınırı `0px` kalıyordu. Java hata
  ayıklayıcıyla WebView parametreleri genişlik/yükseklik `-2/-2` (`WRAP_CONTENT`) olarak ölçüldü.
  Aynı açık WebView'a ana thread üzerinde `MATCH_PARENT` parametreleri uygulanınca, geçici CSS
  denemeleri kaldırılmışken `100vh ≈ 1454px`, diyalog `529px` oldu. Kullanıcı “Başlık/kitle ekranı
  artık görünüyor” sonucunu doğruladı. Kalıcı düzeltme WebView oluşturulurken MATCH_PARENT
  kullanıyor; menü yardımcısı en içteki tek, görünür Canlı video span etiketini de destekliyor.
  Normal kaynakta web hata ayıklaması kapalıdır.
- Kalıcı ölçü/menü düzeltmesi: 101 Android JVM ve 16 Javascript fixture testi geçti;
  debug/release derlemeleri, lint (0 hata, mevcut 6 uyarı), TypeScript/ESLint ve çeviri kontrolü
  başarılı. Normal APK `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile Galaxy S23'e
  yüklendi (`Success`), MainActivity açıldı (`Status: ok`), PID `12222`. Geçici DevTools
  bağlantısı, tanılama APK'sı ve yerel yardımcı dosyalar kaldırıldı. Normal APK'daki otomatik
  hazırlık geçişinin kullanıcı doğrulaması bekleniyor; görünür gerçek yayın henüz doğrulanmadı.
- Normal APK kontrolünde kullanıcı canlı video başlığı istendiğini bildirdi; boş pencere yerine
  hazırlık formuna erişilebildi. Kullanıcının isteğiyle boş başlığı otomatik doldurma eklendi:
  yalnız tek Live video diyaloğundaki başlık alanını doldurur, dolu başlığı/sonraki silmeyi
  değiştirmez; başlık değerini native tarafa/loga döndürmez. Giriş/2FA, farklı origin ve belirsiz
  alanlar kapsam dışıdır. Kitle, İleri ve yayın başlatma kullanıcıda kalır. Cihaz doğrulaması bekleniyor.
- Başlık sürümü: 101 Android JVM ve 20 Javascript fixture testi geçti; debug/release derlemeleri,
  lint (0 hata, mevcut 6 uyarı), çeviri, site, TypeScript/ESLint kontrolleri başarılı.
  `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile Galaxy S23'e yüklendi (`Success`),
  uygulama açıldı (`Status: ok`), PID `27110`. Otomatik başlığın dolduğu kullanıcı tarafından gerçek cihazda doğrulandı.

## Gerçek hesap testi

- [x] Uygulama içi Instagram penceresi açıldı (kullanıcı doğrulaması).
- [x] Boş Canlı video diyaloğu sorunu aynı açık cihaz oturumunda ölçü düzeltmesiyle giderildi;
  başlık/kitle içeriğinin görünmesi kullanıcı tarafından doğrulandı.
- [ ] Yeni giriş ve 2FA deneyimi ayrıca doğrulandı.
- [x] Practice seçeneği bulundu ve seçildi (kullanıcı doğrulaması).
- [x] Bağlantı profili kendiliğinden kaydedildi (kullanıcı doğrulaması).
- [x] Pencere yeniden açıldığında aynı Producer oturumu korundu (kullanıcı doğrulaması).
- [x] Aktarılan görüntü Instagram Practice önizlemesine ulaştı (kullanıcı doğrulaması).
- [ ] Ses ayrıca doğrulandı (ses içeren bir kaynakla).
- [ ] Practice Instagram'da başlatılıp bitirildi; uygulamada aktarım durduruldu.
- [ ] Uzun yayın, ekran kilidi, uygulama geçişi, ağ kesintisi ve yeni yayın oturumu test edildi.

Sonucu telefon/Android/WebView sürümü ile kaydet; şifre, cookie, token ve gerçek anahtar kaydetme.
Practice yoksa kendiliğinden herkese açık yayın açma.

Kaynaklar: [Instagram Live Producer](https://about.instagram.com/blog/tips-and-tricks/instagram-live-producer),
[Android WebView](https://developer.android.com/develop/ui/views/layout/webapps/webview).
Meta kaynakları bu araştırmada erişim sınırı verdi; yeni bir resmî yayın API'si olduğu ileri sürülmedi.

## Tek Başlat akışı (2026-10-19)

- Kullanıcı boş başlığın otomatik dolduğunu doğruladı.
- Bağlantı ekranındaki tekrarlı anahtar açıklamaları kaldırıldı. Instagram penceresinde kısa
  kitle/İleri yönlendirmesi var; tarayıcı ve oturum temizleme taşma menüsünde. Bağlantı kaydolunca
  pencere kapanır. Kayıtlı oturum ölçülü WebView olarak ana ekranın arkasında korunur.
- Yalnız uygulamadaki açık Başlat isteği, ilgili profilde gerçek veri aktarımı ve hazır Instagram
  Go live düğmesini bekleyen tek kullanımlık bir işlem oluşturur. Kitle değiştirilmez. Tıklama
  callback kaybında tekrarlanmaz; End live düğmesiyle başlama ayrıca doğrulanır. Durdurma, belge
  değişimi, renderer kaybı ve 90 saniyelik süre aşımı işlemi iptal eder; kalıcı kuyruk/replay yoktur.
- Ana ekranda görüntü bekleniyor / başlatılıyor / başlatıldı / doğrulanamadı durumları vardır.
  Manuel bağlantıda yayın başlatma manuel kalır. Yayını Instagram tarafında bitirme bu kapsamda
  otomatikleştirilmedi; aynı pencereye dönülür.
- Yeni Go live otomasyonunun gerçek hesap sonucu ve ekran kilidi/uygulama geçişi testi bekleniyor.
  Sonraki cihaz denemesi yalnız Alıştırma/Practice olmalı; herkese açık yayın doğrulanmış sayılmaz.

- Doğrulama: 104 Android JVM ve 25 JavaScript fixture testi geçti. Debug ve küçültülmüş release
  derlemeleri başarılı. TypeScript/ESLint, iOS çeviri kontrolü (45 dosya / 15 dil), site kontrolü
  (15 dil / 40 yazı) ve Rust fmt/clippy geçti. Rust testindeki sandbox soket kısıtı nedeniyle aynı
  komut yetkili ortamda tekrarlandı: 79 geçti, 6 gerçek-model testi kapsam dışı bırakıldı.
- Yükleme yolu: `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh`; yükleme `Success`,
  MainActivity `Status: ok`. Yayın başlangıcı gerçek hesapta henüz doğrulanmadı. Güvenli pencere
  ekran görüntüsünü siyah verdiği için görsel cihaz doğrulaması yapılmış sayılmadı.
- Son kaynakla tekrar derleme/yükleme tamamlandı: Android lint 0 hata / mevcut 6 uyarı;
  `Success`, MainActivity `Status: ok`, PID `22116`. WebView hata ayıklaması kapalı. Cihazın
  gerçek Practice başlangıç sonucu kullanıcıdan bekleniyor.
- Son sürümün cihazdaki sabit tanılama kayıtlarında `setup: menu`, `setup: opened` ve
  `title: default filled` görüldü; PID `22116` çalışmaya devam etti. Bu kayıtlar son Go live
  tıklamasını veya gerçek yayını kanıtlamaz; Practice sonucu henüz alınmadı.

## Bağlantı ekranında kalma düzeltmesi (2026-10-19)

- Kullanıcı İleri sonrası adres/anahtar ekranında kalındığını bildirdi. Açık gerçek WebView
  sayfası, değer/HTML/çerez dışarı çıkarılmadan yapısal boolean kayıtlarıyla incelendi. Anahtar
  inputu readonly text, etiket ise onu saran LABEL'ın bir üst DIV'indeydi. Eski okuyucu yalnız
  doğrudan etiket/tek üst elemanı taradığından anahtarı tanıyamıyordu.
- Okuyucu en fazla üç üst elemanda, yalnız tek aday alan içeren kapsayıcıların etiketini arar;
  ortak sunucu/anahtar kapsayıcısına çıkmaz. Gerçek açık sayfada yeni okuyucu yalnız
  `{ready: true}` sonucuyla doğrulandı; adres/anahtar native dışına aktarılmadı. Native profil
  kaydı ve pencere kapanması yeni APK'da ayrıca kullanıcı kontrolü bekler.
- Aynı sayfada eski diyalog katmanlarında iki devre dışı Go live düğmesi saptandı. Başlatıcı
  benzersizliği yalnız etkin ve hit-test ile erişilebilir düğmeler arasında kontrol eder;
  iki gerçekten erişilebilir aday varsa yine tıklamaz. Kitle ve Next otomatik değiştirilmez.
- Regresyon: üst kapsayıcıdaki etiket, ortak kapsayıcıdan yanlış alan seçmeme ve eski düğme
  katmanları testleri eklendi. 104 Android JVM / 28 JavaScript testi geçti. Debug/release,
  lint (0 hata / mevcut 6 uyarı), Rust fmt/clippy/test (79 geçti, 6 kapsam dışı), TypeScript,
  ESLint ve iOS çeviri kontrolü geçti. Geçici USB DevTools yönlendirmesi kaldırıldı.
- Yükleme denemesinde USB cihazı kayboldu: `adb devices -l` boş, `start.sh` cihaz bağlı ve
  yetkili değil hatasıyla durdu. Bu düzeltmenin APK'sı henüz telefona kurulmadı; kullanıcıdan
  yeniden bağlama istendi. `adb forward --list` boş; geçici tanılama yönlendirmesi kalmadı.
- Telefon yeniden bağlandıktan sonra `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh`
  başarıyla tamamlandı: güncel debug derlemesi, APK `Success`, MainActivity `Status: ok`,
  PID `15400`. Native otomatik kayıt/pencere kapanması kontrolü kullanıcıdan bekleniyor.

## Instagram oturumunu bitirme (2026-10-19)

- Kullanıcı önceki akışın çalıştığını, uygulamadaki Bitir sonrası Instagram yayınının açık
  kaldığını doğruladı. Eski Bitir yalnız RTMP aktarımını kesiyordu.
- Uygulama ve bildirim aynı servis yolundan korunan Producer oturumundaki End/onay adımlarını
  en fazla sekiz saniye dener. Instagram sonuçlanana veya süre dolana kadar yalnız ilgili ingest
  korunur; diğer platformlar bağımsız durur. Süre sonunda aktarım her durumda kesilir.
- Birbirinden bağımsız End/onay tek-sefer iddiaları, renderer son kullanma süresi ve belge/origin
  kontrolleri var. Go live, paylaşma, tekrar silme veya genel Kapat tıklanmaz. Başarı yalnız
  açık sonuç başlığı veya etkin olmayan yayın hazırlığının Go live kontrolüyle doğrulanır.
- Gerçek korunan sayfada salt okunur yeni okuyucu `end` durumunu döndürdü. Gerçek End tıklaması
  otomatik onay incelemesince reddedildi; mevcut yayını hemen bitirme testi için açık kullanıcı
  onayı gerektiği belirtildi. Tıklama yapılmadı; gerçek kapanış henüz doğrulanmadı.
- Son doğrulama: 108 Android JVM / 36 JavaScript fixture testi geçti; debug/release başarılı,
  Android lint 0 hata / mevcut 6 uyarı. Rust fmt/clippy ve 79 test (6 kapsam dışı), TypeScript,
  ESLint, 15 dil/40 yazı site kontrolü ve 45 dosya/15 dil iOS çeviri kontrolü geçti.
- Hazırlanan bitirme APK'sı henüz yüklenmedi; mevcut oturumun End/onay/sonuç ekranı testi için
  açık kullanıcı onayı soruldu. Onay gelene kadar gerçek End tıklaması yapılmayacak.
- Kullanıcı gerçek yayına dokunulmamasını, yalnız yeni sürümün yüklenmesini seçti. Bu sınıra
  uygun olarak Instagram'da End/onay testi yapılmadı. `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh`
  ile güncel debug derlendi, APK `Success`, MainActivity `Status: ok`, PID `25707` doğrulandı.
  Otomatik bitirmenin gerçek oturum sonucu henüz doğrulanmış değildir.

## Ortak yayın başlığı (2026-10-19)

- Başlat öncesinde ortak başlık diyaloğu açılır. Son onaylanan başlık yerel tercihlerden gelir;
  geçişte seçili YouTube profil başlığı, o da yoksa Stream My Drone kullanılır. Temizle yalnız
  taslağı temizler; İptal kayıt veya yayın başlatmaz. Geçerli onay başlığı hedeflerle birlikte
  immutable istek olarak izin/Instagram hazırlığı boyunca korunur; yeniden sorulmaz.
- Yeni yayında seçili bütün hedeflere video akışı gider. Başlık bağlı YouTube/Instagram için
  otomatik uygulanır; diğer manuel anahtarlı hedeflerin başlıkları platformda düzenlenir.
  Bu sınır ilgili hedef seçiliyken diyalogda belirtilir.
- YouTube servis isteği ortak başlığı yeniden doğrular ve yeni broadcast isteğine uygular;
  profilin kayıtlı varsayılanı, hesabı, görünürlüğü ve çocuk içeriği seçimi değiştirilmez.
- Instagram başlık seçimi revizyonla sınırlandırılır. Bağlantı yakalanırken yalnız eşleşme
  boolean bilgisi döner; başlık metni loglanmaz. Farklı/eski taslak yeni hazırlık gerektirir;
  alan sınırı aşılırsa sessiz kesme yapılmaz. Kitle/İleri kullanıcıda kalır.
- Kullanıcının önceki sınırı geçerlidir: mevcut gerçek Instagram yayınına test için dokunulmaz.
  Bu özellik için gerçek yayın başlatma/bitirme yapılmayacak; build/fixture kanıtı ayrı tutulur.
- Son doğrulama: 114 Android JVM / 41 JavaScript testi geçti; debug/release derlemeleri ve
  Android lint başarılı (0 hata / mevcut 6 uyarı). Rust fmt/clippy, 79 test (6 kapsam dışı),
  TypeScript/ESLint, 15 dil/40 yazı site ve 45 dosya/15 dil iOS çeviri kontrolleri geçti.
- `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile Galaxy S23'e güncel debug APK
  yüklendi: build başarılı, APK `Success`, MainActivity `Status: ok`, PID `30192`.
  Gerçek platformda yeni başlıkla yayın açma veya mevcut yayını bitirme testi yapılmadı.

## Instagram hazırlığını arka planda tamamlama (2026-10-19)

- Önceki sürümde başlık otomatik olsa da kitle/İleri Instagram penceresinde bırakılıyordu.
  Başlat artık tek native başlık/kitle onayı alır. Bağla son değerlerle yalnız taslak hazırlar,
  başlık/kitleyi yeniden sormaz ve yayın açmaz. İlk kullanım Alıştırma; son onaylanan seçim
  yerel tercihlerde hatırlanır ve Başlat onay ekranında görünür. Devam eden yayına
  Instagram eklenirken de kitle onayı gösterilir.
- Giriş açıksa ölçülmüş, dokunulamayan WebView Create → Live video, başlık, onaylanan kitle
  ve İleri adımlarını uygulamanın arkasında yürütür. Native ilerleme göstergesi iptal edilebilir.
  Login/2FA veya hazırlık hatası sayfayı öne getirir; giriş bitince otomatik devam eder.
  Hazırlık döngüsü görünür pencere kompozisyonundan bağımsızdır.
- Ayrı setup helper yalnız aynı revizyonun başlık kanıtıyla çalışır. Seçilen audience
  radio/option/combobox/native-select durumuyla doğrulanır; benzersiz ve örtülmeyen İleri
  bir defa tıklanır. Audience/revizyon kanıtı bağlantıyla yalnız boolean olarak döner.
  Yanlış/eski başlık veya kitle kanıtı otomatik Başlat isteğini sürdüremez. Login alanı,
  Go live veya End hazırlıkta tıklanmaz. Sınır 60 saniye; belirsiz hedefler tahmin edilmez.
- İptal bekleyen Başlat isteğini siler. Normal Bağla yalnız bağlantıyı kaydeder; yayın
  başlatmaz. Açık native Başlat onayı sonrasında mevcut video/Go live doğrulama akışı kullanılır.
  Retry yeni bir hazırlık revizyonu açar; önceki İleri/kitle işlemleri kendiliğinden tekrarlanmaz.
- Gerçek Instagram yayınına dokunmama sınırı korundu. Bu değişiklik için cihazda uçtan uca
  yeni başlık/kitle/Practice yayını henüz doğrulanmadı; aşağıdaki testler fixture/build kanıtıdır.

- Kontroller: 115 Android JVM / 51 JavaScript testi geçti. Android lint 0 hata / mevcut
  6 uyarı; debug/release derlemeleri başarılı. Rust fmt/clippy, 79 test (6 kapsam dışı),
  TypeScript/ESLint, 15 dil/40 yazı site ve 45 dosya/15 dil iOS çeviri kontrolü geçti.
  Rust overlay testi yerel TCP listener açamadığı kısıtlı ortamda başarısız oldu; yerel
  soket erişimiyle tam test çalıştırması 79/79 geçti. İlgisiz Vision kodu değiştirilmedi.

- Son sürüm `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile Galaxy S23'e
  yüklendi: debug build başarılı, install `Success`, MainActivity `Status: ok`, PID `18226`.
  APK içindeki setup/capture helper'ları son kaynakla birebir eşleşiyor. Gerçek Instagram
  yayınında başlatma veya bitirme testi yapılmadı; mevcut yayına dokunulmadı.

## Hazırlık uyarısını ayırma (2026-10-19)

- Kullanıcı otomatik Canlı video hazırlığı uyarısını bildirdi. PID 18226 sabit durum
  kayıtları Create/menu → Live video/opened → title/filled gösterdi; menü/başlık tamamlanmış,
  kitle/İleri aşamasının nedeni ilk sürümde loglanmıyordu. WebView sağlayıcısı geçerli
  `com.google.android.webview 155.0.8059.43`.
- Çalışan oturuma debugger ile DevTools açma denemesi otomatik onay incelemesince güvenlik
  nedeniyle reddedildi ve çalıştırılmadı. Bu yol veya bir eşdeğeri denenmedi. Bunun yerine
  normal WebView debugging kapalı bırakıldı; sadece sabit rol/tag/kontrol kodları döndüren,
  native beyaz listeyle ikinci kez süzülen, alan değeri/hesap/çerez okumayan dar probe eklendi.
- Probe sürümü: 115 Android JVM / 53 JavaScript testi ve lint geçti; Galaxy S23'e
  `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile yüklendi (`Success`, `Status: ok`,
  PID 23361). Canlı yayın açma/bitirme yapılmadı; yalnız Bağla hazırlık denemesi istendi.

- Gerçek probe sonucu: `public:span:none:div:none:enabled`; kitle metni SPAN, üst DIV'de
  semantik button/combobox rolü yok. Önceki selector bu gerçek kontrolü dışladığı için
  `preparation: unavailable` ve süre sonunda genel hata oluşuyordu. Create ve başlık sorunsuzdu.
- Düzeltme tam Live video diyaloğundaki en içteki tek kitle SPAN etiketini ve açılan menüdeki
  aynı tür seçenekleri destekler. Seçim sonrası menünün kapanması ve tek görünen etiketin
  istenen kitleyle eşleşmesi gerekir. Tıklama tek başına kanıt sayılmaz. Üst düğmenin disabled
  durumu ve örtülme kontrolü SPAN için de geçerlidir. Go live/End bu yardımcıda yoktur.
  Draft Next/Continue/İleri aynı dar scope içinde desteklenir. Uyarı 15 dilde hazırlığın
  tamamlanamadığını anlatır; açılmış ekranı açılmamış gibi adlandırmaz.

- İlk SPAN düzeltmesi cihazda kitle tetikleyicisini açtı (`audience-opened`) fakat seçim
  bekledi. USB yeniden bağlandıktan sonra aynı deneme `public:button:none:div:none:enabled`
  ve `practice:button:none:div:none:enabled` döndürdü: seçenekler ayrı portalda normal BUTTON,
  role=option değil. Helper artık yalnız kendi açtığı menüden sonra, küçük ortak kapsayıcıda
  tam Public/Practice düğme çiftini bulup istenen seçeneğe tek kez dokunur. Sonraki kapalı
  seçici doğrulaması yine zorunludur. Gerçek yapı regresyonu 59 JavaScript testinden geçti.

- Son düzeltme: 115 Android JVM / 59 JavaScript testi geçti. Debug/release ve Android lint
  başarılı (0 hata / mevcut 6 uyarı); Rust fmt/clippy ve 79 test (6 kapsam dışı), TypeScript,
  ESLint ve 45 dosya/15 dil iOS çeviri kontrolü geçti.
- `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile son kaynak S23'e yüklendi:
  install `Success`, MainActivity `Status: ok`, PID 29864. Paket içindeki setup/diagnose
  helper'ları kaynakla birebir aynı. WebView debugging kapalı; ADB DevTools forward yok.
- Gerçek Bağla denemesi (PID 29864): menu → opened → title/filled → preparation/next →
  title/verified. Otomatik capture guard, başlık VE audience aynı revizyonla eşleşmeden
  verified sonucuna izin vermediğinden bu kayıt yeni hazırlığın iki doğrulamasını da kanıtlar.
  capture sırasında pencere gizlendi ve profile-save callback'ine geçildi. Yeni gerçek yayın
  başlatma/bitirme yapılmadı; Go live veya mevcut yayının kapanışı bu testin kanıtı değildir.

## Otomatik başlangıç ve Yayında göstergesi (2026-10-19)

- Kullanıcı aktarımın iki dakika sürdüğünü, sonra Instagram Go Live'a kendisinin basarak
  yayını açtığını doğruladı. Bu, otomatik Go Live kanıtı değildir. Ana kart yalnız relay
  forwarding durumuna bağlı olduğundan gerçek yayın açılsa da Aktarılıyor yazıyordu.
- Kodda start/end auth guard her password-type alanı login sayıyordu. Producer'ın açıkça
  stream-key etiketli readonly password alanı artık yalnız label/readonly metadatasıyla
  ayrılır; değer okunmaz. Bilinmeyen/editable password, login ve 2FA guard'ları korunur.
- Süresi dolan native Start tekrar canlandırılmaz. Renderer commit URL/son-kullanma-süresi
  kontrolüyle tek seferliktir. Kullanıcı bir yayın başlattıktan sonra bağlı aktif sayfa,
  Start isteği bitse de üç saniyelik salt okunur döngüyle izlenir. Döngü Go Live tıklamaz;
  olumlu End-live kanıtı doğrular, belirsiz/hatalı sonuç önceki doğrulamayı temizler.
- Ana kart ve Android bildirimi yalnız tek aktif Instagram profilinin doğrulaması ve aynı nonempty forwarding
  output'u varsa Yayında gösterir; timer doğrulama anından başlar. Çoklu hedef ayrıntısında
  Instagram satırı ayrı doğrulanır; başka hedeflere Instagram onayı taşınmaz.
- Bu değişiklik hazırlanırken mevcut gerçek yayına dokunulmadı. Yükleme aktarımı keseceği
  için test/derleme tamamlandıktan sonra kullanıcının mevcut yayını/aktarımı durdurması
  beklenecek; gerçek Go Live/End testi kullanıcı onayı olmadan yapılmayacak.

- Hazır APK doğrulaması: 118 Android JVM / 64 JavaScript testi geçti. Debug/release başarılı;
  lint 0 hata / mevcut 6 uyarı. Rust fmt/clippy, 79 test (6 kapsam dışı), TypeScript/ESLint,
  15 dil/40 yazı site ve 45 dosya/15 dil iOS çeviri kontrolleri geçti. Paket içindeki
  publish/end helper'ları son kaynakla eşleşiyor. Yeni sürüm henüz telefona yüklenmedi;
  kullanıcının elle açtığı gerçek yayın korunuyor. Gerçek otomatik Go Live testi bekliyor.

- Kullanıcı yayını ve aktarımı durdurduğunu belirterek yüklemeyi onayladı. Son kaynak
  `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile Galaxy S23'e yüklendi:
  debug build başarılı (39 task up-to-date), install `Success`, MainActivity `Status: ok`,
  PID `25853`. Bu yüklemede gerçek Go Live veya End tıklaması yapılmadı; otomatik
  yayın başlangıcı ve yeni Yayında göstergesinin gerçek platform testi henüz yapılmadı.

## Gereksiz Anahtarı güncelle adımını kaldırma (2026-10-19)

- Instagram seçilince çıkan eski key-renewal snackbar ve kayıtlı platform satırındaki
  Anahtarı güncelle düğmesi, elle paste akışından kalmıştı. İki çağrı noktası ortak
  requiresManualKeyRenewal kararıyla artık yalnız mevcut manuel TikTok akışını kullanır.
- Yönetilen Instagram satırı 15 dilde Bağlantı otomatik hazırlanır özetini ve Düzenle/settings
  eylemini gösterir. Açıkça manuel fallback seçilen profilde otomatik hazırlık vaadi yerine
  kayıtlı anahtar özeti korunur. Instagram için manuel anahtar yenileme uyarısı çıkmaz.
- Başlat'ın title/audience oturumunu yeniden hazırlama ve bağlantıyı otomatik yakalama yolu
  değişmedi. Uygun oturum yoksa gerekli bağlantıyı o yol yeniler; sadece metin gizlenip eski
  key ile doğrudan yayına gönderme gibi bir kestirme eklenmedi.

- Son kontroller: 118 Android JVM testi geçti; debug/release başarılı, lint 0 hata / mevcut
  6 uyarı. Rust fmt/clippy, 79 test (6 kapsam dışı), TypeScript/ESLint ve 45 dosya/15 dil
  iOS çeviri kontrolü geçti. Bu küçük UI düzeltmesi için uygulamayı aynalayan yeni test eklenmedi.
- `env DJI_ANDROID_DEVICE_SERIAL=RFCX413L56N ./start.sh` ile S23'e yüklendi: debug build
  başarılı, install `Success`, MainActivity `Status: ok`, PID `30709`. Yayın başlatılmadı.

## Telefon görünümünde giriş, hata kartı (2026-12-05)

> Aynı gün API'ye geçilince masaüstü kimliğine dönüş ve 1100 px görünüm kaldırıldı; sayfa artık
> hep telefon görünümünde. Hata kartı ve telefon görünümünde giriş aynen duruyor.

- Sorun: giriş yapılmamış Instagram ana sayfası (`/`) Producer adresi sayıldığı için masaüstü
  tarayıcı kimliği ve 1100 px görünümle açılıyordu; telefonda küçültülmüş "tablet uygulamasını aç"
  sayfası çıkıyordu. Hazırlık takılınca da masaüstü Producer sayfası kendiliğinden öne geliyordu.
- Giriş artık telefon görünümünde: Instagram giriş isteyince (`auth` ya da giriş/doğrulama adresi)
  sayfa WebView'ın kendi telefon tarayıcı kimliğiyle (iOS'ta ayrıca `.mobile` içerik kipiyle)
  `/accounts/login/` adresine gider; doğrulama sayfası zaten açıksa aynı adres yeniden yüklenir.
  Bu sırada 1100 px görünüm uygulanmaz ve süre sınırı işlemez. Giriş sayfalarından çıkınca
  (Producer adresine gelince) masaüstü kimliğe dönülür, sayfa yeniden arkaya alınır ve hazırlık
  ana sayfadan sürer. Hep giriş isteyen bir sayfa (ör. oturum açıkken captcha) iki denemeden sonra
  olduğu gibi gösterilir.
- Hata durumunda (`instagram_setup_unavailable`, `instagram_error_page`, başlık çok uzun)
  Instagram sayfası kendiliğinden açılmaz; "Instagram hazırlanıyor" kartı hata mesajını,
  **Tekrar dene**, **Instagram penceresini aç** (son çare) ve **İptal** düğmelerini gösterir.
  Yeni metin yok; mevcut çeviriler kullanıldı.
- Doğrulama: iOS 96 test geçti, uyarısız derleme. Android 158 JVM testi geçti, lint yalnız önceki
  8 uyarı. `curl` ile `/accounts/login/` adresinin iPhone ve Android WebView kimlikleriyle
  yönlendirmeden 200 döndüğü görüldü. Salt okunur emülatörde (giriş yapılmamış): Bağlan →
  kayıt `preparation: auth`, `sign-in: phone layout`; telefon görünümünde giriş formu görüldü
  (eski sürümde aynı adım küçültülmüş masaüstü sayfası). İnternet kapalıyken Bağlan → hata kartı;
  internet açılıp Tekrar dene → telefon görünümünde giriş. Gerçek hesapla girişten sonra masaüstüne
  dönüş, 2FA ve anahtar yakalama henüz cihazda doğrulanmadı.

## Instagram web API'sine geçiş, hesap kartı ve çıkış (2026-12-05)

- Sebep: DOM otomasyonu Türkçe arayüzde takıldı ("İptal" düğmesindeki noktalı büyük İ, JS'nin
  büyük/küçük harf duyarsız eşleşmesinde "iptal" ile eşleşmiyor). Yalnız İngilizce ve Türkçe
  etiketler cihazda görülmüştü; diğer 13 dilde aynı tür hatanın çıkma riski vardı. API'nin dili yok.
- Uç noktalar, Live Producer'ın kendi istekleri cihazda (geçici, hata ayıklaması açık bir tanılama
  sürümüyle) izlenerek bulundu. Kayıtlarda yalnız alanların yapısı ve türleri tutuldu; çerez,
  belirteç, anahtar ya da şifre değeri kaydedilmedi. API'nin mobil web görünümünde de çalıştığı
  doğrulandı; masaüstü kimliği bu yüzden kaldırıldı.
- Kaldırılanlar: `instagram-producer-{capture,controls,diagnose,end,open,publish,setup,title}.js`
  ve bunların node testleri. Yerine `instagram-api.js` ve `scripts/test-instagram-api.mjs` geldi.
  `InstagramPublishRequest` ve `InstagramEndRequest` artık yayın kimliğini taşıyor.
- Yeni: hesap kartı (`InstagramAccount.kt`, YouTube'un `AccountCard`'ı fotoğraf gösterecek şekilde
  genişletildi), ⇄ ile hesap değiştirme, **Instagram'dan çıkış yap** (yalnız oturum varken).
  Yeni metinler 15 dilde: `instagram_sign_out`, `instagram_signed_out`,
  `instagram_account_ready`, `instagram_change_account`.
- Düzeltilen hatalar: çıkış mesajı ana ekrana gidip düzenleme ekranının arkasında kalıyordu (artık
  düğmede dönen gösterge ve yerinde "çıkış yapıldı" yazısı var). ⇄ çıkış yapıp aynı anda yeniden
  bağlanınca Compose yeni WebView kurmuyor, hazırlık kartı sonsuza kadar bekliyordu; artık
  `pageGeneration` her sayfa atıldığında artıyor ve sayfa barındırıcıları `key(...)` ile yeniden
  kuruluyor. Sayfa hiç oluşmazsa hazırlık 60 saniye sonra **Tekrar dene** gösteriyor.
- Cihazda doğrulama (Galaxy S23, gerçek hesap): `create ok` → `publication: video-waiting` →
  `start ok` → yayında; kullanıcı yayını başka bir profilden canlı olarak gördü. Kullanılmayan
  taslak `discard ok` ile kapandı. Çıkış sonrası Bağlan → `create auth` → giriş sayfası; ikinci
  hesapla giriş → `create ok`.
- Testler: Android birim testleri geçti, lint temiz; `node --test scripts/test-instagram-api.mjs`
  13 test geçti (kitle değerleri, tek kullanımlık belirteç, oturumsuz sayfada istek yok, engelli
  adresler, hata kodları, girdi reddi, yanlış yükleme adresi, start/status/end yolları, yardımcı
  yokken `fetch` başlıkları, hesap alanları ve CDN dışı fotoğraf reddi).
- Henüz cihazda doğrulanmadı: ⇄ ile hesap değiştirme (düzeltmeden sonra), hesap kartında
  fotoğrafın görünmesi, uygulama arka plandayken/ekran kilitliyken kalp atışı ve bitirme.
- Açık iş: önizleme (yanıttaki DASH `.mpd` adresi) şimdilik gösterilmiyor.

### iOS'a taşıma (2026-12-05)

- `Resources/Instagram/instagram-producer-*.js` (8 betik) silindi; Android'in `instagram-api.js`
  dosyası birebir kopyalandı. `testTheBundledScriptMatchesTheAndroidApp` ikisinin aynı olduğunu
  ve eski betiklerin pakette olmadığını denetler.
- `InstagramProducerSession.swift` Android sürümünün karşılığı olarak yeniden yazıldı: aynı
  `create`/`start`/`status`/`end` akışı, aynı süreler (hazırlık 60 sn, başlat 90 sn, kalp atışı
  3 sn, bitir 8 sn), aynı günlük satırları (`Instagram API: create ok`). WKWebView hep
  `.mobile` içerik kipinde ve kendi tarayıcı kimliğiyle; masaüstü kimliği ve 1100 px görünüm yok.
  Betik bir belirteçle başlatılıp `poll` ile okunuyor (Android'le aynı betik için).
- Hesap kartı ve çıkış `InstagramConnectView.swift`'te: bağlıyken kart ve ⇄, oturum varken
  **Instagram'dan çıkış yap**. Oturum kontrolü `httpCookieStore` çerezlerinde yalnız
  `sessionid` adına bakar. Hesap adı ve fotoğrafı Application Support/instagram altında,
  `isExcludedFromBackup` ile iCloud yedeğinin dışında; çıkışta klasör silinir.
- Instagram penceresindeki "canlı yayın düğmesini göster" menüsü kaldırıldı;
  `instagram_show_live_control` ve `instagram_control_missing` metinleri iki platformdan, 15
  dilden silindi.
- Doğrulama: iOS'ta 99 test geçti (yeni: yükleme adresinin bölünmesi, API yanıtı ve yayın
  kimliği, başlatma bekleme/yeniden deneme, çerez adı, hesap bilgisi, hesabın saklanıp
  silinmesi ve yedek dışı klasör, betiğin Android'le aynılığı); derleme uyarısız. iPhone 18 Pro
  simülatörüne yüklendi ve açıldı. Gerçek hesapla iOS'ta henüz denenmedi.
