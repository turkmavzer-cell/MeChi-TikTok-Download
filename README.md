# MeChi Save

Hiçbir ara sunucuya bağlanmadan, doğrudan cihaz içinde çalışan sade Android **Video, Ses ve Telifsiz Görsel** indirici.

## Özellikler
- **Sunucusuz / Cihaz İçi:** İçinde gömülü `yt-dlp` ve `ffmpeg` (`youtubedl-android`) taşır; yalnızca medyayı çekmek için ilgili kaynağa bağlanır.
- **Tüm Video Platformları:** TikTok, YouTube, Instagram, X (Twitter), Facebook, Reddit, Pinterest, Vimeo, Twitch, SoundCloud ve `yt-dlp` tarafından desteklenen 1.000+ siteden indirme yapar.
- **Format Seçimi (MPEG4 / MP3):** Video bağlantısı yapıştırıldığında veya paylaşıldığında otomatik indirme yapmaz; **MPEG4** (Video) veya **MP3** (Sadece Ses) sorar.
- **Telifsiz Görsel Desteği (HD):** Pixabay, Unsplash, Pexels ve doğrudan görsel bağlantılarında en yüksek çözünürlüklü görseli `Pictures/MeChiSave` klasörüne indirir.
- **Açılış Animasyonu & Güvenli Motor Başlatma:** İki kedili açılış animasyonu sırasında arka plan motor hazırlığını tamamlar; ilk tıklamada çakışma/hata yaşanmaz.
- **Klasör Düzeni:** MPEG4 → `Movies/MeChiSave`, MP3 → `Music/MeChiSave`, Görseller → `Pictures/MeChiSave`.

## APK Derleme

```bash
./gradlew assembleDebug
```

Çıktı APK: `app/build/outputs/apk/debug/app-debug.apk`
