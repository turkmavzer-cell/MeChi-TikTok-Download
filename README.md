# MeChi TikTok Download

Hiçbir ara sunucuya bağlanmadan, doğrudan cihaz içinde çalışan sade Android TikTok video indirici.

## Özellikler
- **Sunucusuz / Cihaz İçi:** İçinde gömülü `yt-dlp` ve `ffmpeg` (`youtubedl-android`) taşır; yalnızca videoyu çekmek için TikTok'a bağlanır.
- **Yapıştır & Anında İndir:** Geçerli bir TikTok bağlantısı yapıştırıldığında veya panodan **Yapıştır & İndir** butonuna basıldığında indirme otomatik başlar.
- **Paylaşım Desteği:** TikTok uygulamasından **Paylaş → MeChi TikTok** seçilerek doğrudan indirilebilir.
- **Photo Mode Desteği:** Tek görsel + ses içeren `/photo/` paylaşımlarını da cihaz içinde MP4 videoya çevirir.
- **Galeriye Kayıt:** İndirilen videolar doğrudan `Movies/MeChiTikTok` klasörüne (Galeri'ye) kaydedilir.
- **Motor Güncelleme:** Sağ üstteki yenileme simgesi ile `yt-dlp` motoru uygulama içinden güncellenebilir.

## APK Derleme

```bash
./gradlew assembleDebug
```

Çıktı APK: `app/build/outputs/apk/debug/app-debug.apk`
