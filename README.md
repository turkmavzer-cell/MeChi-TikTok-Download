# MeChi TikTok Download

Hiçbir ara sunucuya bağlanmadan, doğrudan cihaz içinde çalışan sade Android **TikTok, YouTube ve Instagram** medya indirici.

## Özellikler
- **Sunucusuz / Cihaz İçi:** İçinde gömülü `yt-dlp` ve `ffmpeg` (`youtubedl-android`) taşır; yalnızca medyayı çekmek için ilgili platforma bağlanır.
- **Format Seçimi (MPEG4 / MP3):** TikTok, YouTube veya Instagram linki yapıştırıldığında ya da paylaşıldığında otomatik indirme yapmaz; **MPEG4** (video) veya **MP3** (sadece ses) seçeneğini sorar.
- **Paylaşım Desteği:** TikTok, YouTube veya Instagram'dan **Paylaş → MeChi TikTok** seçilerek doğrudan format seçilip indirilebilir.
- **Photo Mode Desteği:** Tek görsel + ses içeren TikTok `/photo/` paylaşımlarını da cihaz içinde MP4 videoya (veya MP3 sese) çevirir.
- **Doğru Klasöre Kayıt:** MPEG4 videolar `Movies/MeChiTikTok` (Galeri), MP3 sesler `Music/MeChiTikTok` (Müzik) klasörüne kaydedilir.
- **Otomatik Motor Güncelleme:** İlk açılışta (ve günde 1 kez) `yt-dlp` motorunu arka planda günceller; sağ üstteki yenileme simgesiyle de manuel güncellenebilir.

## APK Derleme

```bash
./gradlew assembleDebug
```

Çıktı APK: `app/build/outputs/apk/debug/app-debug.apk`
