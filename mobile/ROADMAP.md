# Mobil yol haritası

Android ve iOS uygulaması için fikirler. Son güncelleme: 2026-12-24.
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
