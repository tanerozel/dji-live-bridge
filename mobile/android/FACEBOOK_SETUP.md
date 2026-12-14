# Android Facebook bağlantısını kurma

Bu kurulum geliştirici tarafından bir kez yapılır. Son kullanıcı Facebook'un kendi giriş ekranında
izin verir, profilini veya yönettiği bir Sayfayı, başlığı ve (profil için) kimlerin izleyeceğini seçer.
Yayın anahtarı kopyalamak gerekmez: uygulama her **Yayına geç**'te Facebook'ta yeni bir canlı video
oluşturur ve Facebook'un o videoya verdiği RTMPS adresini doğrudan relay'e verir. Adres hiçbir
yere kaydedilmez.

## Meta uygulaması

1. [developers.facebook.com/apps](https://developers.facebook.com/apps) → **Create app**. Kullanım
   durumu olarak **Access the Live Video API** ve **Manage everything on your Page**'i seç. Meta
   bunları Facebook Login ile aynı anda seçtirmiyor; bu seçim **işletme tipi** bir uygulama
   oluşturur ve giriş **Facebook Login for Business** ile yapılır.

   Mevcut uygulama: **Stream My Drone**, App ID `1140011221710660`, giriş yapılandırması
   `1133738702566263` (20 Ekim 2026).
2. **App settings → Basic**: App ID'yi not et. Gizlilik politikası:
   `https://tanerozel.github.io/dji-live-bridge/privacy-policy.html`, veri silme talimatları:
   `https://tanerozel.github.io/dji-live-bridge/privacy-policy.html#deleting-data`, kategori, ikon ve iletişim e-postası.
3. **App settings → Advanced → Security**: **Require App Secret** kapalı kalmalı (mobil uygulama
   app secret taşıyamaz).
4. **Facebook Login for Business → Settings**: *Client OAuth login* açık, *Embedded browser OAuth
   login* kapalı.
5. **Facebook Login for Business → Configurations → Create configuration**: *User access token*,
   izinler `publish_video`, `pages_show_list`, `pages_read_engagement`, `pages_manage_posts`,
   `business_management`. Sonuncusu Meta işletme hesabına bağlı Sayfaların `/me/accounts`
   listesinde dönmesi için gerekir; kullanıcının bağlı işletmede de rolü olmalıdır.
   İşletme girişi `scope` listesini kabul etmez (iOS'ta `dialog/oauth/business/cancel` sayfasına
   düşüp token vermedi); uygulama bu yapılandırmanın kimliğini `config_id` olarak gönderir.
6. **Add platform → Android**:
   - Package name: **`com.streammydrone.app`**
   - Class name: **`com.streammydrone.app.MainActivity`**
   - Key hash: yüklediğin APK'yı imzalayan sertifikanın hash'i.

20 Ekim 2026'da bu makinenin debug keystore'undan hesaplanan key hash (YOUTUBE_SETUP.md'deki debug
SHA-1 ile aynı sertifika):

```text
S3Lz9h+zeIQ/qB/FO3BUeBOJaW0=
```

Başka bir imza için:

```sh
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
"$JAVA_HOME/bin/keytool" -exportcert -alias androiddebugkey -keystore ~/.android/debug.keystore \
  -storepass android | openssl sha1 -binary | openssl base64
```

Play dağıtımında **Play Console → App integrity → App signing key certificate → SHA-1** değerini
key hash'e çevirip ayrıca ekle:
`echo <SHA-1 iki noktalı> | tr -d : | xxd -r -p | openssl base64`.

## Uygulamaya App ID ve yapılandırma kimliğini vermek

İkisi de uygulamanın içine gömülen, gizli olmayan değerlerdir; Android'de repoya yazılmaz.
`~/.gradle/gradle.properties` dosyasına ekle:

```properties
facebookAppId=1140011221710660
facebookLoginConfigId=1133738702566263
```

veya ortam değişkeni olarak `FACEBOOK_APP_ID` / `FACEBOOK_LOGIN_CONFIG_ID`. Değerler yoksa uygulama
yine derlenir; Facebook profil ekranı "yapılandırılmamış" hatası gösterir.

Debug derlemeler isteğe bağlı olarak ayrı bir yapılandırma kullanır (`facebookDebugLoginConfigId`,
ortam değişkeni `FACEBOOK_DEBUG_LOGIN_CONFIG_ID`; yoksa yukarıdakine düşer). "Stream My Drone debug"
(1681642350414296), canlı yorumlar için `pages_read_user_content` ekler. Meta, henüz onaylanmamış
izinleri yalnızca uygulamada rolü olan kişilerden ister, bu yüzden onay gelmeden önce test edilebilir.

## Facebook SDK yok

Android Facebook SDK'sı (18.3.0) `config_id` gönderemiyor, bu yüzden kullanılmıyor. Giriş iOS ile
aynı: Facebook'un OAuth sayfası Chrome Custom Tab'de açılır (`response_type=token`, `config_id`,
rastgele `state`), dönüş `fb<App ID>://authorize/` adresine gelir ve `FacebookRedirectActivity`
yakalar. Verilen izinler `GET /me/permissions` ile okunur. Token, kendi Android Keystore anahtarıyla
AES-GCM şifrelenip `noBackupFilesDir/facebook-login-v1.json` içinde tutulur; loglara yazılmaz.
Sayfa token'ı ve yayın adresi yalnızca bellekte tutulur. Kurtarma için yalnızca
kullanıcı/hedef/canlı video kimlikleri `noBackupFilesDir` içinde saklanır.

Custom Tab, Chrome'un Facebook oturumunu kullanır: başka bir hesapla bağlanmak için Chrome'da
Facebook'tan çıkış yap. Durum panelindeki "Facebook'ta aç" da Custom Tab'de açılır.

## Geliştirme modunda test

Uygulama **Development** modundayken, uygulamada rolü olan hesaplar (admin, developer, tester) tüm
izinleri App Review olmadan kullanabilir. Kendi Facebook hesabın uygulamanın sahibi olduğu için
hemen test edebilirsin. Geliştirme modunda oluşturulan içerik başkalarına görünmeyebilir; ilk
denemede **Sadece ben**'i seç.

Facebook'un canlı yayın şartları API ile aşılamaz: hesap en az 60 günlük olmalı, profil
(profesyonel mod) veya Sayfa en az 100 takipçiye sahip olmalı. Karşılanmazsa uygulama bunu
söyleyen bir hata gösterir (Graph API alt kodu 1363120 / 1363144).

1. Uygulamada Facebook platformunu aç → **Facebook hesabını bağla**.
2. Facebook uygulamasında veya açılan Facebook sayfasında giriş yap, tüm izinleri ver.
3. Profilini veya bir Sayfayı seç; başlık ve **Sadece ben** → Kaydet.
4. DJI görüntüsünü veya test videosunu aç → **Yayına geç**.
5. Servis Facebook'ta yeni bir canlı video oluşturur ve görüntüyü onun adresine gönderir. Durum
   panelinde "Facebook onayladı: canlı" görülmeli; satıra dokunup videoyu Facebook'ta aç.
6. **Yayını bitir** → hem aktarımın durduğunu hem Facebook'taki canlı videonun bittiğini doğrula.
7. Bildirimdeki bitirme düğmesini, uygulama arka plandayken de dene.
8. Facebook'ta Ayarlar → Uygulamalar ve web siteleri'nden uygulamayı kaldır → sonraki denemede
   yeniden bağlanma mesajı görülmeli. **Facebook bağlantısını kaldır** izinleri Facebook tarafında
   da siler ve yerel profili kaldırır.
9. Yayın hazırlanırken bitirme, internet kesilmesi ve uygulamanın zorla kapatılması durumlarını
   dene. Yarım kalan canlı video kimlikleri sonraki servis açılışında temizlenir.

## Herkese açık dağıtım

Uygulamada rolü olmayan kullanıcılar için şunlar gerekir:

- `publish_video`, `pages_show_list`, `pages_read_engagement`, `pages_manage_posts`,
  `business_management` (ve listede
  varsa Live Video API) için **App Review**: her izin için ne yaptığını gösteren ekran kaydı ve
  açıklama. Ekran kaydında giriş → hedef seçimi → Yayına geç → Facebook'ta canlı video → bitirme
  akışı görünmeli.
- **Business Verification** (Meta çoğu gelişmiş izin için istiyor).
- Uygulamayı **Live** moda almak.

## Facebook izin ekranında görünen Sayfa uygulamada görünmüyorsa

İzin ekranında Sayfanın seçilebilmesi, `/me/accounts` yanıtında da döneceğini garanti etmez.
Önce **Facebook Login for Business → Configurations** altında uygulamanın kullandığı
`config_id` için `business_management` dahil yukarıdaki izinlerin seçili olduğunu, ardından
**App Review → Permissions and Features** altında dış kullanıcılar için gereken Advanced Access
onaylarını kontrol et. Kaynak kodda bir izin adı eklemek `config_id` yapılandırmasını değiştirmez.
Meta'nın [2023 değişiklik notu](https://developers.facebook.com/docs/graph-api/changelog/non-versioned-changes/nvc-2023/),
işletmeye bağlı Sayfalar için `business_management` ve kullanıcının işletmedeki rolünü şart koşar.

Eksik izin yapılandırması/onayı düzeltildikten sonra kullanıcı uygulamada Facebook bağlantısını
yeniden kurup hedef Sayfayı yetkilendirmelidir; mevcut token kendiliğinden yeni izin kazanmaz.
Uygulama artık listeleme için `pages_show_list` iznini kullanır; yayın izinlerinden biri eksikse
bunu bildirir, yalnızca kişisel profil varmış gibi sessizce davranmaz. Sayfalar listelenirken klasik
`CREATE_CONTENT` yanında `PROFILE_PLUS_CREATE_CONTENT` ve `PROFILE_PLUS_FULL_CONTROL` da tanınır.
Yayın için gerekli izinler Kaydet ve Yayına geç aşamalarında ayrıca kontrol edilir.

Sorun devam ederse token veya API yanıt gövdelerini paylaşmadan şu ayrımı yap:
Sayfa `/me/accounts` yanıtında hiç yok mu, yoksa `tasks` filtresinde mi eleniyor? Facebook mobil
uygulamasından yayın açabilmek, üçüncü taraf uygulamanın bütün API izinlerine sahip olduğunu
göstermez. Takipçi sayısı bu uygulamanın Sayfa listeleme filtresinde kullanılmaz.

### `business_management` için App Review açıklama taslağı

2026-12-01'de canlı Meta panelinde `Stream My Drone mobile` yapılandırmasına
(`1133738702566263`) `business_management` eklendi ve kaydedildi. Aynı kontrolde mevcut
`pages_*` ve `publish_video` onayları görüldü; `business_management` ise **Ready for testing**
durumundaydı. Yapılandırmaya eklemek, dış kullanıcılar için Advanced Access onayı vermez.
Meta bu izin için **Manage Pages** ve **Access the Live Video API** kullanım alanlarını birlikte
incelemeye ekliyor. 2026-12-01'de kullanıcı onayıyla talep oluşturuldu; başvuru taslağı
`1182589070786208`. İzin kullanım açıklaması ve Android/iOS inceleyici talimatları Meta formunda
kaydedildi. Önceki başvurunun uygulama ekleri korundu, yeni derlemeler yüklenmedi.

Bu kontrolde başvuru **henüz gönderilmemişti**: yeni iznin kendi alanında ekran kaydı yoktu,
`business_management` API testi **0/1** görünüyordu; yeni izin ve mevcut izinlerin yenilenmesi
için kullanım beyanları işaretlenmemişti. Meta, başarılı test çağrılarının sayaca yansımasının
24 saate kadar sürebileceğini belirtiyor. Önceki başvurunun destekleyici videosu, yeni izin
alanına otomatik olarak aktarılmamıştı. Başvurunun son durumunu panelden ayrıca doğrula.

İzin kullanım açıklaması için İngilizce taslak:

> Stream My Drone receives a DJI camera feed on the user's phone and, only when the user
> chooses to go live, forwards it to their selected Facebook Page. We request
> business_management so that Pages linked to a Meta business account can be returned by
> GET /me/accounts during the Facebook destination setup. Without this permission, a user
> can select a business-owned Page in Facebook's authorization dialog but the Page may be
> missing from the list returned to our app. This prevents them from choosing their intended
> broadcast destination.
>
> After Facebook Login for Business, the app reads the granted permissions and requests the
> Page IDs, names and assigned tasks from GET /me/accounts. The user explicitly chooses a
> Page and saves it. The existing pages_manage_posts, pages_read_engagement and publish_video
> permissions support the separate, user-initiated live-video workflow. business_management
> is not used to create, edit or delete businesses, ad accounts or other business assets.
> Connecting an account or selecting a Page does not start a broadcast. Access tokens are
> kept in Android Keystore-backed encrypted storage or the iOS Keychain and are not logged.

İnceleyiciye gösterilecek akış (gerçek test hesabı ve işletmeye bağlı test Sayfasıyla doğrula):

1. Facebook → **Connect Facebook account**. Uygulamada rolü olan test kullanıcısıyla giriş yap,
   işletmeye bağlı test Sayfasına erişimi onayla.
2. Uygulamaya dönüşte test Sayfasının profilin yanında listelendiğini göster; Sayfayı seç ve
   **Save** düğmesine bas. Bu adım tek başına yayın başlatmaz.
3. Test videosunu seç. Test Sayfasında yayın yapma yetkisi ve canlı yayın koşulları sağlanıyorsa,
   yalnızca izin verilen test yayını için **Go live** akışını kaydet; hedef Sayfayı ve başlığı göster.
4. Facebook'ta doğru Sayfada görüntü geldiğini, uygulamada Facebook onay durumunu ve
   **End live** ile yayının sona erdiğini göster.

Bu metin ve adımlar taslaktır; gerçek hesapla doğrulama veya ekran kaydı yapılmış sayılmaz.
İnceleme formunun istediği kayıt ve test erişimi hazır olmadan tamamlandı diye işaretleme.

| Hata | Kontrol |
| --- | --- |
| Bağlantı yapılandırılmamış | `facebookAppId` / `facebookClientToken`, Android platformu, key hash |
| Facebook izni gerekli | Reddedilen izin, kaldırılan uygulama erişimi, süresi dolan token |
| Hesabı yeniden bağla | Facebook'ta başka bir kullanıcıyla giriş yapılmış |
| Sayfa kullanılamıyor | Sayfadaki rol veya `pages_*` izinleri |
| Canlı yayına izin yok | 60 gün / 100 takipçi şartı |
| İstek sınırı | Graph API hız sınırları; durum sorgusu 30 sn'de bir yapılır |
| Bitirme doğrulanamıyor | Facebook'ta canlı videoyu elle bitir; kayıt sonraki açılışta yeniden denenir |

Token, yayın adresi ve API yanıt gövdelerini hata raporuna veya logcat'e ekleme.

Resmî kaynaklar: [Live Video API](https://developers.facebook.com/docs/live-video-api/),
[başlangıç](https://developers.facebook.com/documentation/live-video-api/getting-started),
[Android için Facebook Login](https://developers.facebook.com/docs/facebook-login/android),
[Graph API hata kodları](https://developers.facebook.com/docs/graph-api/guides/error-handling).
