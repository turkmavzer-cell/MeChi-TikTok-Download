package com.mechi.tiktokdownload

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class DownloadFormat {
    MPEG4,
    MP3,
    IMAGE
}

enum class VideoQuality(val label: String, val formatSelector: String) {
    BEST_4K("En Yüksek (4K'ya kadar)", "bv*+ba/b"),
    FHD_1080("1080p (Full HD)", "bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b"),
    HD_720("720p (HD)", "bv*[height<=720]+ba/b[height<=720]/bv*+ba/b"),
    SD_480("480p (Hafif)", "bv*[height<=480]+ba/b[height<=480]/bv*+ba/b")
}

enum class AudioQuality(val label: String, val ytDlpQuality: String, val ffmpegBitrate: String) {
    HIGH_320("320 kbps (En Yüksek)", "320K", "320k"),
    MEDIUM_192("192 kbps (Yüksek)", "192K", "192k"),
    STANDARD_128("128 kbps (Standart)", "128K", "128k")
}

data class DownloadResult(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String
)

object TikTokDownloader {

    private const val PREFS_NAME = "mechi_prefs"
    private const val KEY_LAST_UPDATE_MS = "last_ytdlp_update_ms"
    private const val UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var initialized = false
    private val initLock = Any()
    private val engineLock = Any()

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            val appContext = context.applicationContext
            YoutubeDL.getInstance().init(appContext)
            FFmpeg.getInstance().init(appContext)
            initialized = true
        }
    }

    fun shouldAutoUpdate(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastMs = prefs.getLong(KEY_LAST_UPDATE_MS, 0L)
        return System.currentTimeMillis() - lastMs > UPDATE_INTERVAL_MS
    }

    fun markUpdated(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis())
            .apply()
    }

    fun updateEngine(context: Context): YoutubeDL.UpdateStatus {
        ensureInitialized(context)
        return synchronized(engineLock) {
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context.applicationContext,
                YoutubeDL.UpdateChannel.STABLE
            ) ?: YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
            markUpdated(context)
            status
        }
    }

    fun download(
        context: Context,
        url: String,
        format: DownloadFormat,
        videoQuality: VideoQuality = VideoQuality.BEST_4K,
        audioQuality: AudioQuality = AudioQuality.HIGH_320,
        onProgress: (progressPercent: Int, statusText: String) -> Unit
    ): DownloadResult {
        ensureInitialized(context)
        val appContext = context.applicationContext
        val tmpDir = File(appContext.cacheDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }

        try {
            onProgress(5, "Bağlantı çözümleniyor...")

            return when (format) {
                DownloadFormat.MPEG4 -> {
                    var fallbackImage: Pair<File, String>? = null
                    val mp4File = try {
                        downloadStandardVideo(url, tmpDir, videoQuality, onProgress)
                    } catch (ex: Exception) {
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg) ?: url.takeIf { it.contains("/photo/") }
                        if (photoUrl != null && (msg.contains("Unsupported URL", ignoreCase = true) || photoUrl.contains("/photo/"))) {
                            onProgress(15, "Photo Mode algılandı, görsel ve ses indiriliyor...")
                            downloadPhotoModeAsMp4(appContext, photoUrl, tmpDir, onProgress)
                        } else if (isXTwitterUrl(url)) {
                            onProgress(20, "X alternatif yoldan indiriliyor...")
                            val (xFile, xMime) = downloadXViaSyndication(appContext, url, tmpDir, wantMp3 = false, audioBitrate = audioQuality.ffmpegBitrate, onProgress = onProgress)
                            if (xMime.startsWith("image/")) {
                                fallbackImage = xFile to xMime
                                xFile
                            } else {
                                xFile
                            }
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            try {
                                downloadStandardVideo(url, tmpDir, videoQuality, onProgress)
                            } catch (retryEx: Exception) {
                                if (isNoVideoError(retryEx.message.orEmpty())) {
                                    onProgress(20, "Video bulunamadı, görsel indiriliyor...")
                                    val imgPair = downloadFreeImage(url, tmpDir, onProgress)
                                    fallbackImage = imgPair
                                    imgPair.first
                                } else {
                                    throw retryEx
                                }
                            }
                        } else if (isNoVideoError(msg)) {
                            onProgress(20, "Video bulunamadı, görsel indiriliyor...")
                            val imgPair = downloadFreeImage(url, tmpDir, onProgress)
                            fallbackImage = imgPair
                            imgPair.first
                        } else {
                            throw ex
                        }
                    }

                    val img = fallbackImage
                    if (img != null) {
                        onProgress(95, "Resimlere kaydediliyor...")
                        val saved = saveToPictures(appContext, img.first, img.second)
                        onProgress(100, "İndirme tamamlandı")
                        saved
                    } else {
                        onProgress(95, "Galeriye kaydediliyor...")
                        val saved = saveToMovies(appContext, mp4File)
                        onProgress(100, "İndirme tamamlandı")
                        saved
                    }
                }

                DownloadFormat.MP3 -> {
                    val mp3File = try {
                        val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                        downloadAudioMp3(normalizedUrl, tmpDir, audioQuality, onProgress)
                    } catch (ex: Exception) {
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg)
                        if (photoUrl != null && msg.contains("Unsupported URL", ignoreCase = true)) {
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            downloadAudioMp3(photoUrl.replace("/photo/", "/video/"), tmpDir, audioQuality, onProgress)
                        } else if (isXTwitterUrl(url)) {
                            onProgress(20, "X sesi alternatif yoldan alınıyor...")
                            val (xFile, xMime) = downloadXViaSyndication(appContext, url, tmpDir, wantMp3 = true, audioBitrate = audioQuality.ffmpegBitrate, onProgress = onProgress)
                            if (xMime.startsWith("image/")) {
                                error("Bu X gönderisinde ses/video yok, yalnızca görsel var (MPEG4 seçip görseli indirebilirsiniz).")
                            }
                            xFile
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                            downloadAudioMp3(normalizedUrl, tmpDir, audioQuality, onProgress)
                        } else {
                            throw ex
                        }
                    }

                    onProgress(95, "Müzik klasörüne kaydediliyor...")
                    val saved = saveToMusic(appContext, mp3File)
                    onProgress(100, "İndirme tamamlandı")
                    saved
                }

                DownloadFormat.IMAGE -> {
                    val (imgFile, mimeType) = downloadFreeImage(url, tmpDir, onProgress)
                    onProgress(95, "Resimlere kaydediliyor...")
                    val saved = saveToPictures(appContext, imgFile, mimeType)
                    onProgress(100, "İndirme tamamlandı")
                    saved
                }
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun shouldRetryAfterUpdate(msg: String): Boolean {
        return msg.contains("Unable to extract webpage video data", ignoreCase = true) ||
            msg.contains("older than 90 days", ignoreCase = true)
    }

    private fun isNoVideoError(msg: String): Boolean {
        return msg.contains("no video", ignoreCase = true) ||
            msg.contains("there is no video", ignoreCase = true) ||
            msg.contains("unsupported url", ignoreCase = true) ||
            msg.contains("no media", ignoreCase = true)
    }

    private fun isXTwitterUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("://x.com/") ||
            lower.contains("://www.x.com/") ||
            lower.contains("://mobile.x.com/") ||
            lower.contains("://twitter.com/") ||
            lower.contains("://www.twitter.com/") ||
            lower.contains("://mobile.twitter.com/")
    }

    private fun downloadXViaSyndication(
        context: Context,
        url: String,
        tmpDir: File,
        wantMp3: Boolean,
        audioBitrate: String,
        onProgress: (Int, String) -> Unit
    ): Pair<File, String> {
        val tweetId = Regex("""/status/(\d+)""").find(url)?.groupValues?.get(1)
            ?: error("X bağlantısında gönderi kimliği (/status/...) bulunamadı.")

        onProgress(30, "X medyası alınıyor...")
        val syndicationUrl = "https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&token=1"
        val jsonText = fetchText(syndicationUrl)
        val root = JSONObject(jsonText)

        var bestUrl: String? = null
        var bestBitrate = -1
        var photoUrl: String? = null

        val mediaDetails = root.optJSONArray("mediaDetails")
        if (mediaDetails != null) {
            for (i in 0 until mediaDetails.length()) {
                val item = mediaDetails.optJSONObject(i) ?: continue
                val variants = item.optJSONObject("video_info")?.optJSONArray("variants")
                if (variants != null) {
                    for (j in 0 until variants.length()) {
                        val v = variants.optJSONObject(j) ?: continue
                        if (v.optString("content_type") == "video/mp4") {
                            val br = v.optInt("bitrate", 0)
                            val vUrl = v.optString("url")
                            if (vUrl.startsWith("http") && br >= bestBitrate) {
                                bestBitrate = br
                                bestUrl = vUrl
                            }
                        }
                    }
                } else if (photoUrl == null && item.optString("type") == "photo") {
                    val pUrl = item.optString("media_url_https")
                    if (pUrl.startsWith("http")) photoUrl = "$pUrl?name=orig"
                }
            }
        }

        if (photoUrl == null) {
            val photos = root.optJSONArray("photos")
            if (photos != null && photos.length() > 0) {
                val pUrl = photos.optJSONObject(0)?.optString("url").orEmpty()
                if (pUrl.startsWith("http")) photoUrl = pUrl
            }
        }

        if (bestUrl == null) {
            val videoVariants = root.optJSONObject("video")?.optJSONArray("variants")
            if (videoVariants != null) {
                for (j in 0 until videoVariants.length()) {
                    val v = videoVariants.optJSONObject(j) ?: continue
                    if (v.optString("type") == "video/mp4" || v.optString("src").contains(".mp4")) {
                        val src = v.optString("src")
                        if (src.startsWith("http")) {
                            bestUrl = src
                            break
                        }
                    }
                }
            }
        }

        if (bestUrl == null && photoUrl != null) {
            onProgress(55, "X görseli indiriliyor...")
            val imgFile = File(tmpDir, "x_$tweetId.jpg")
            val ctype = downloadUrlToFile(photoUrl, imgFile, referer = "https://x.com/")
            val (_, mime) = detectImageType(photoUrl, ctype)
            return imgFile to mime
        }

        val mp4Url = bestUrl
            ?: error("Bu X gönderisinden medya alınamadı (giriş gerektiren veya hassas içerik olabilir).")

        onProgress(55, "X videosu indiriliyor...")
        val mp4File = File(tmpDir, "x_$tweetId.mp4")
        downloadUrlToFile(mp4Url, mp4File, referer = "https://x.com/")

        if (!wantMp3) return mp4File to "video/mp4"

        onProgress(78, "MP3 ses çıkarılıyor...")
        val mp3File = File(tmpDir, "x_$tweetId.mp3")
        val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            error("FFmpeg motoru cihazda bulunamadı.")
        }
        val pb = ProcessBuilder(
            ffmpegBin.absolutePath,
            "-y",
            "-i", mp4File.absolutePath,
            "-vn",
            "-c:a", "libmp3lame",
            "-b:a", audioBitrate,
            mp3File.absolutePath
        ).apply {
            environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
            redirectErrorStream(true)
        }
        val proc = pb.start()
        val ffOutput = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        if (exitCode != 0 || !mp3File.exists() || mp3File.length() == 0L) {
            error("MP3 dönüştürme hatası (kod $exitCode): ${ffOutput.takeLast(300)}")
        }
        return mp3File to "audio/mpeg"
    }

    private fun downloadFreeImage(
        pageOrImageUrl: String,
        tmpDir: File,
        onProgress: (Int, String) -> Unit
    ): Pair<File, String> {
        val directExtRegex = Regex("""\.(jpe?g|png|webp)(\?.*)?$""", RegexOption.IGNORE_CASE)
        val imageUrl = if (directExtRegex.containsMatchIn(pageOrImageUrl)) {
            pageOrImageUrl
        } else {
            onProgress(20, "Yüksek çözünürlüklü görsel aranıyor...")
            val html = fetchText(pageOrImageUrl)
            resolveHighResImageUrl(pageOrImageUrl, html)
                ?: error("Bu sayfadan yüksek çözünürlüklü görsel adresi alınamadı.")
        }

        onProgress(55, "Görsel indiriliyor...")
        val rawFile = File(tmpDir, "image_dl")
        val contentType = downloadUrlToFile(imageUrl, rawFile, referer = pageOrImageUrl)
        val (ext, mime) = detectImageType(imageUrl, contentType)
        val finalFile = File(tmpDir, "mechi_${System.currentTimeMillis()}.$ext")
        rawFile.renameTo(finalFile)
        return finalFile to mime
    }

    private fun resolveHighResImageUrl(pageUrl: String, html: String): String? {
        val lower = pageUrl.lowercase()

        if (lower.contains("pexels.com")) {
            val pexelsMatch = Regex("""https://images\.pexels\.com/photos/\d+/pexels-photo-\d+\.(?:jpeg|jpg|png)""").find(html)
            if (pexelsMatch != null) return pexelsMatch.value
        }

        if (lower.contains("unsplash.com")) {
            val unsplashMatch = Regex("""https://images\.unsplash\.com/photo-[^"'\s?]+""").find(html)
            if (unsplashMatch != null) return "${unsplashMatch.value}?q=100"
        }

        if (lower.contains("pixabay.com")) {
            val ldMatch = Regex(""""contentUrl"\s*:\s*"(https://cdn\.pixabay\.com/photo/[^"]+)"""").find(html)
            if (ldMatch != null) return ldMatch.groupValues[1].replace("\\/", "/")

            val hdMatch = Regex("""https://cdn\.pixabay\.com/photo/[^"'\s]+(?:_1920|_1280)\.(?:jpg|jpeg|png|webp)""").find(html)
            if (hdMatch != null) return hdMatch.value
        }

        val ogMatch = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).find(html) ?: Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image)["']""",
            RegexOption.IGNORE_CASE
        ).find(html)

        val ogUrl = ogMatch?.groupValues?.get(1)?.replace("&amp;", "&")
        if (!ogUrl.isNullOrBlank() && lower.contains("pixabay.com")) {
            return ogUrl.replace("_640.", "_1280.")
        }
        return ogUrl
    }

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept-Language", "en-US,en;q=0.9,tr;q=0.8")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            error("Sayfa açılamadı (HTTP $code).")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun downloadUrlToFile(url: String, target: File, referer: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Referer", referer)
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            error("Görsel indirilemedi (HTTP $code).")
        }
        conn.inputStream.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output)
            }
        }
        if (!target.exists() || target.length() == 0L) {
            error("İndirilen görsel boş.")
        }
        return conn.contentType
    }

    private fun detectImageType(url: String, contentType: String?): Pair<String, String> {
        val ct = contentType?.lowercase().orEmpty()
        val u = url.lowercase()
        return when {
            ct.contains("png") || u.contains(".png") -> "png" to "image/png"
            ct.contains("webp") || u.contains(".webp") -> "webp" to "image/webp"
            else -> "jpg" to "image/jpeg"
        }
    }

    private fun downloadStandardVideo(
        url: String,
        tmpDir: File,
        videoQuality: VideoQuality,
        onProgress: (Int, String) -> Unit
    ): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("--restrict-filenames")
            addOption("-f", videoQuality.formatSelector)
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(tmpDir, "%(title).50s_%(id)s.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
                val pct = progress.toInt().coerceIn(0, 92)
                val label = if (pct > 0) "Video indiriliyor... %$pct" else "Video hazırlanıyor..."
                onProgress(pct, label)
            }
        }

        return findLargestMediaFile(tmpDir)
            ?: error("İndirilen video dosyası bulunamadı.")
    }

    private fun downloadAudioMp3(
        url: String,
        tmpDir: File,
        audioQuality: AudioQuality,
        onProgress: (Int, String) -> Unit
    ): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("--restrict-filenames")
            addOption("-x")
            addOption("--audio-format", "mp3")
            addOption("--audio-quality", audioQuality.ytDlpQuality)
            addOption("-o", File(tmpDir, "%(title).50s_%(id)s.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
                val pct = progress.toInt().coerceIn(0, 92)
                val label = if (pct > 0) "Ses (MP3) indiriliyor... %$pct" else "Ses hazırlanıyor..."
                onProgress(pct, label)
            }
        }

        val mp3File = tmpDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && it.extension.equals("mp3", ignoreCase = true) }
            ?.maxByOrNull { it.length() }

        return mp3File ?: findLargestMediaFile(tmpDir)
            ?: error("İndirilen MP3 dosyası bulunamadı.")
    }

    private fun downloadPhotoModeAsMp4(
        context: Context,
        photoUrl: String,
        tmpDir: File,
        onProgress: (Int, String) -> Unit
    ): File {
        val videoFallbackUrl = photoUrl.replace("/photo/", "/video/")
        val audioRequest = YoutubeDLRequest(videoFallbackUrl).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("-o", File(tmpDir, "audio.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(audioRequest, null) { progress, _, _ ->
                val pct = (15 + (progress * 0.35f)).toInt().coerceIn(15, 50)
                onProgress(pct, "Ses indiriliyor... %$pct")
            }
        }

        val audioFile = tmpDir.listFiles()?.firstOrNull { it.name.startsWith("audio.") && it.length() > 0 }
            ?: error("Photo Mode ses dosyası indirilemedi.")

        onProgress(55, "Görsel alınıyor...")
        val dumpRequest = YoutubeDLRequest(videoFallbackUrl).apply {
            addOption("--no-update")
            addOption("--simulate")
            addOption("--dump-pages")
        }
        val dumpResponse = synchronized(engineLock) {
            YoutubeDL.getInstance().execute(dumpRequest, null, null)
        }
        val imageUrls = extractImageUrlsFromDump(dumpResponse.out + "\n" + dumpResponse.err)
        if (imageUrls.isEmpty()) {
            error("Photo Mode görsel bağlantısı bulunamadı.")
        }

        val rawImage = File(tmpDir, "slide.img")
        downloadFirstWorkingUrl(imageUrls, rawImage)

        val pngImage = File(tmpDir, "slide.png")
        val bitmap = BitmapFactory.decodeFile(rawImage.absolutePath)
            ?: error("Görsel dosyası çözümlenemedi.")
        FileOutputStream(pngImage).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()

        onProgress(70, "Video oluşturuluyor...")
        val postId = Regex("""/(?:photo|video)/(\d+)""").find(photoUrl)?.groupValues?.get(1)
            ?: System.currentTimeMillis().toString()
        val outputMp4 = File(tmpDir, "tiktok_photo_$postId.mp4")

        val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            error("FFmpeg motoru cihazda bulunamadı.")
        }

        val pb = ProcessBuilder(
            ffmpegBin.absolutePath,
            "-y",
            "-loop", "1",
            "-framerate", "1",
            "-i", pngImage.absolutePath,
            "-i", audioFile.absolutePath,
            "-c:v", "libx264",
            "-tune", "stillimage",
            "-pix_fmt", "yuv420p",
            "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
            "-c:a", "aac",
            "-b:a", "192k",
            "-shortest",
            "-movflags", "+faststart",
            outputMp4.absolutePath
        ).apply {
            environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
            redirectErrorStream(true)
        }

        val proc = pb.start()
        val ffOutput = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        if (exitCode != 0 || !outputMp4.exists() || outputMp4.length() == 0L) {
            error("Video birleştirme hatası (kod $exitCode): ${ffOutput.takeLast(300)}")
        }

        return outputMp4
    }

    private fun extractPhotoUrlFromError(message: String): String? {
        val match = Regex("""https?://(?:www\.|m\.)?tiktok\.com/[^\s]+/photo/\d+[^\s]*""")
            .find(message)
        return match?.value
    }

    private fun extractImageUrlsFromDump(dumpOutput: String): List<String> {
        val lines = dumpOutput.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val scriptRegex = Regex("""<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>""")

        for (i in lines.indices) {
            if (lines[i].contains("Dumping request") && i + 1 < lines.size) {
                val decoded = try {
                    String(Base64.decode(lines[i + 1], Base64.DEFAULT), Charsets.UTF_8)
                } catch (_: Exception) {
                    continue
                }
                val match = scriptRegex.find(decoded) ?: continue
                try {
                    val root = JSONObject(match.groupValues[1])
                    val images = root
                        .optJSONObject("__DEFAULT_SCOPE__")
                        ?.optJSONObject("webapp.video-detail")
                        ?.optJSONObject("itemInfo")
                        ?.optJSONObject("itemStruct")
                        ?.optJSONObject("imagePost")
                        ?.optJSONArray("images")
                        ?: continue
                    if (images.length() > 0) {
                        val urlList = images.getJSONObject(0)
                            .optJSONObject("imageURL")
                            ?.optJSONArray("urlList")
                            ?: continue
                        val urls = mutableListOf<String>()
                        for (idx in 0 until urlList.length()) {
                            val u = urlList.optString(idx)
                            if (u.startsWith("http")) urls.add(u)
                        }
                        if (urls.isNotEmpty()) return urls
                    }
                } catch (_: Exception) {
                    continue
                }
            }
        }
        return emptyList()
    }

    private fun downloadFirstWorkingUrl(urls: List<String>, target: File) {
        var lastError: Exception? = null
        for (u in urls) {
            try {
                val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Referer", "https://www.tiktok.com/")
                }
                conn.inputStream.use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output)
                    }
                }
                if (target.exists() && target.length() > 0L) return
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Görsel indirilemedi.")
    }

    private fun findLargestMediaFile(dir: File): File? {
        return dir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() }
    }

    private fun saveToMovies(context: Context, sourceFile: File): DownloadResult {
        val cleanName = sourceFile.name.ifBlank { "media_${System.currentTimeMillis()}.mp4" }
        val finalName = if (cleanName.endsWith(".mp4", ignoreCase = true)) cleanName else "$cleanName.mp4"
        val sizeBytes = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, finalName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MeChiSave")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Medya kaydı oluşturulamadı.")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out)
                }
            } ?: error("Video dosyası yazılamadı.")

            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            return DownloadResult(uri = uri, fileName = finalName, sizeBytes = sizeBytes, mimeType = "video/mp4")
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val targetDir = File(moviesDir, "MeChiSave").apply { mkdirs() }
            val destFile = File(targetDir, finalName)
            sourceFile.copyTo(destFile, overwrite = true)

            MediaScannerConnection.scanFile(
                context,
                arrayOf(destFile.absolutePath),
                arrayOf("video/mp4"),
                null
            )
            return DownloadResult(
                uri = Uri.fromFile(destFile),
                fileName = finalName,
                sizeBytes = sizeBytes,
                mimeType = "video/mp4"
            )
        }
    }

    private fun saveToMusic(context: Context, sourceFile: File): DownloadResult {
        val cleanName = sourceFile.name.ifBlank { "audio_${System.currentTimeMillis()}.mp3" }
        val finalName = if (cleanName.endsWith(".mp3", ignoreCase = true)) cleanName else "$cleanName.mp3"
        val sizeBytes = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, finalName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/MeChiSave")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Ses kaydı oluşturulamadı.")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out)
                }
            } ?: error("Ses dosyası yazılamadı.")

            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            return DownloadResult(uri = uri, fileName = finalName, sizeBytes = sizeBytes, mimeType = "audio/mpeg")
        } else {
            @Suppress("DEPRECATION")
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val targetDir = File(musicDir, "MeChiSave").apply { mkdirs() }
            val destFile = File(targetDir, finalName)
            sourceFile.copyTo(destFile, overwrite = true)

            MediaScannerConnection.scanFile(
                context,
                arrayOf(destFile.absolutePath),
                arrayOf("audio/mpeg"),
                null
            )
            return DownloadResult(
                uri = Uri.fromFile(destFile),
                fileName = finalName,
                sizeBytes = sizeBytes,
                mimeType = "audio/mpeg"
            )
        }
    }

    private fun saveToPictures(context: Context, sourceFile: File, mimeType: String): DownloadResult {
        val finalName = sourceFile.name.ifBlank { "image_${System.currentTimeMillis()}.jpg" }
        val sizeBytes = sourceFile.length()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, finalName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MeChiSave")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Görsel kaydı oluşturulamadı.")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out)
                }
            } ?: error("Görsel dosyası yazılamadı.")

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            return DownloadResult(uri = uri, fileName = finalName, sizeBytes = sizeBytes, mimeType = mimeType)
        } else {
            @Suppress("DEPRECATION")
            val picsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            val targetDir = File(picsDir, "MeChiSave").apply { mkdirs() }
            val destFile = File(targetDir, finalName)
            sourceFile.copyTo(destFile, overwrite = true)

            MediaScannerConnection.scanFile(
                context,
                arrayOf(destFile.absolutePath),
                arrayOf(mimeType),
                null
            )
            return DownloadResult(
                uri = Uri.fromFile(destFile),
                fileName = finalName,
                sizeBytes = sizeBytes,
                mimeType = mimeType
            )
        }
    }
}
