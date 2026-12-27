# Mobil yol haritası

Android ve iOS uygulaması için fikirler. Son güncelleme: 2026-12-25.
Sıra ve sürümler öneridir; 1.6'dan sonrası henüz kararlaştırılmadı.

## 1.6: kodu yazıldı, yayına hazırlanacak

- [ ] Gerçek telefonda deneme (liste: [PLAY_RELEASE_CHECKLIST.md](android/PLAY_RELEASE_CHECKLIST.md))
- [ ] Yayını telefona kaydetme: 2026-12-24'te yazıldı, gerçek telefonda denenecek. Kararlar: "Go live"
      penceresinden açılır, başta kapalı, son seçimi hatırlar; yayınla başlar ve biter; yayındaki sesi (mikrofon açıksa mikrofonu)
      kaydeder; 500 MB'tan az yer kalınca durur ve uyarır; Android 10 ve üstü.
- [ ] Sürüm numarası, sürüm notları ve mağaza metinleri
- [ ] Play ve App Store'a gönderme

## 1.7: öneri

### "Yayını paylaş" düğmesi
Canlıyken izleme bağlantısını telefonun paylaşım menüsüyle gönderir. YouTube, Facebook, Twitch ve
Kick'te hesap bağlıyken.
- Konuşulacak: birden fazla platform açıkken hangi bağlantı? Anahtarla açılan yayınlarda düğme
  gizlensin mi?

## Pazarlama ve satış: öneri

Aynı anda tek değişiklik yapılır, yoksa hangisinin işe yaradığı anlaşılmaz.

- [ ] **6 Ocak 2027:** Play'deki ad değişikliğinin (23 Aralık) etkisine bak. App Store'da ad değişmedi; iki
      mağazanın aynı günlerdeki değişimini karşılaştır.
- [ ] **Ad testinden sonra:** App Store'da ilk ekran görüntüsü ve açıklamanın ilk satırı "hesap yok, kurulumu
      basit, bir kez öde" desin. Rakip adı yazılmaz.
- [ ] **Puan:** uygulama içi puan isteme 2026-12-24'te iki uygulamaya da eklendi, 1.6 ile yayınlanacak. Sonra puan
      sayısını izle (25 Aralık'ta ABD App Store'da 1).
- [ ] **7 Ocak'tan sonra, istenirse reklam denemesi:** 3.000 TL, Apple arama reklamları, 2 hafta. Satış başı
      maliyet 150 TL'nin altındaysa artır, 200 TL'nin üstündeyse durdur. Önce güncel satış başı neti kontrol et.
- [ ] **İstenirse fiyat denemesi:** tek mağazada küçük artış, 3-4 hafta.
- [ ] **Nisan-Mayıs 2027:** tek seferlik ödeme mi abonelik mi, yeniden bak. Şimdilik tek seferlik.

## Araştırılacak

### DJI Osmo (Action, Pocket 3)
DJI Mimo'nun RTMP yayını telefon uygulamasıyla çalışıyor mu? Önce gerçek kamerayla denenmeli.
Çalışırsa uygulamadaki anlatım ve sitedeki Osmo yazıları güncellenir.

## Daha sonra

### İnternet zayıflayınca kaliteyi otomatik düşürme
Takılmaya karşı en etkili çözüm, en zor iş. Görüntü telefonda yeniden kodlanır; 50-60 fps'te işlemci
yükü ve ısınma ölçülmeli. İsteğe bağlı bir ayar olmalı.

### Yayına logo, isim veya skor ekleme
Emlak, düğün ve spor çekimleri için. Yukarıdaki yeniden kodlama altyapısını kullanır, ondan sonra gelir.
- Konuşulacak: ücretli ek özellik mi?

## Küçük fikirler

- iPhone kilit ekranında ve Dynamic Island'da yayın süresi ile durumu
- Yayından önce yükleme testi: bağlantı kaç platforma yeter
- Yayın sonunda özet: süre, kesinti sayısı, ortalama kalite

## Şimdilik yapılmayacak

- **Yükseklik ve hız gösterme:** DJI Fly'ın yayınında bu bilgiler yok.
- **Yeni platform ekleme:** Özel RTMP adresi çoğu ihtiyacı karşılıyor.
