package com.mechi.tiktokdownload

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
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

data class MediaPreview(
    val title: String,
    val durationSeconds: Long?,
    val thumbnailUrl: String?
)

data class DownloadResult(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String
)

class DownloadCancelledException : RuntimeException("İndirme iptal edildi.")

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

    @Volatile
    private var activeFfmpegProcess: Process? = null

    @Volatile
    private var cancelRequested = false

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

    fun cancelDownload(processId: String) {
        cancelRequested = true
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        runCatching { activeFfmpegProcess?.destroyForcibly() }
    }

    fun fetchPreview(context: Context, url: String): MediaPreview? {
        return runCatching {
            ensureInitialized(context)
            val request = YoutubeDLRequest(url).apply {
                addOption("--no-update")
                addOption("--no-playlist")
                addOption("--skip-download")
                addOption("--dump-single-json")
            }
            val resp = synchronized(engineLock) {
                YoutubeDL.getInstance().execute(request, null, null)
            }
            val json = JSONObject(resp.out.trim())
            val title = json.optString("title").ifBlank { json.optString("fulltitle") }.ifBlank { "Video" }
            val duration = json.optDouble("duration", -1.0).takeIf { it > 0 }?.toLong()
            val thumb = json.optString("thumbnail").takeIf { it.startsWith("http") }
            MediaPreview(title = title, durationSeconds = duration, thumbnailUrl = thumb)
        }.getOrNull()
    }

    private fun checkCancelled() {
        if (cancelRequested) throw DownloadCancelledException()
    }

    fun download(
        context: Context,
        url: String,
        format: DownloadFormat,
        videoQuality: VideoQuality = VideoQuality.BEST_4K,
        audioQuality: AudioQuality = AudioQuality.HIGH_320,
        processId: String = "mechi_dl",
        allowPlaylist: Boolean = false,
        onProgress: (progressPercent: Int, statusText: String) -> Unit
    ): List<DownloadResult> {
        ensureInitialized(context)
        cancelRequested = false
        val appContext = context.applicationContext
        val tmpDir = File(appContext.cacheDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }

        try {
            onProgress(5, "Bağlantı çözümleniyor...")
            checkCancelled()

            return when (format) {
                DownloadFormat.MPEG4 -> {
                    var fallbackImages: List<Pair<File, String>>? = null
                    val mp4Files = try {
                        downloadStandardVideo(url, tmpDir, videoQuality, processId, allowPlaylist, onProgress)
                    } catch (ex: Exception) {
                        checkCancelled()
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg)
                            ?: url.takeIf { it.contains("/photo/") }
                            ?: resolveRedirectIfShortTikTok(url)?.takeIf { it.contains("/photo/") }
                        if (photoUrl != null && (msg.contains("Unsupported URL", ignoreCase = true) || photoUrl.contains("/photo/"))) {
                            onProgress(15, "Photo Mode algılandı, görseller ve ses indiriliyor...")
                            listOf(downloadPhotoModeAsMp4(appContext, photoUrl, tmpDir, processId, onProgress))
                        } else if (isXTwitterUrl(url)) {
                            onProgress(20, "X alternatif yoldan indiriliyor...")
                            val xResults = downloadXViaSyndication(appContext, url, tmpDir, wantMp3 = false, audioBitrate = audioQuality.ffmpegBitrate, onProgress = onProgress)
                            if (xResults.first().second.startsWith("image/")) {
                                fallbackImages = xResults
                                emptyList()
                            } else {
                                xResults.map { it.first }
                            }
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            checkCancelled()
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            try {
                                downloadStandardVideo(url, tmpDir, videoQuality, processId, allowPlaylist, onProgress)
                            } catch (retryEx: Exception) {
                                checkCancelled()
                                val rMsg = retryEx.message.orEmpty()
                                if (isNoVideoError(rMsg) && isInstagramUrl(url)) {
                                    onProgress(20, "Instagram görseli alınıyor...")
                                    val igRes = downloadInstagramPhotoPost(appContext, url, tmpDir, processId, onProgress)
                                    if (igRes.first().second.startsWith("video/")) {
                                        listOf(igRes.first().first)
                                    } else {
                                        fallbackImages = igRes
                                        emptyList()
                                    }
                                } else if (isNoVideoError(rMsg)) {
                                    onProgress(20, "Video bulunamadı, görsel indiriliyor...")
                                    fallbackImages = listOf(downloadFreeImage(url, tmpDir, onProgress))
                                    emptyList()
                                } else {
                                    throw retryEx
                                }
                            }
                        } else if (isNoVideoError(msg) && isInstagramUrl(url)) {
                            onProgress(20, "Instagram görseli alınıyor...")
                            val igRes = downloadInstagramPhotoPost(appContext, url, tmpDir, processId, onProgress)
                            if (igRes.first().second.startsWith("video/")) {
                                listOf(igRes.first().first)
                            } else {
                                fallbackImages = igRes
                                emptyList()
                            }
                        } else if (isNoVideoError(msg)) {
                            onProgress(20, "Video bulunamadı, görsel indiriliyor...")
                            fallbackImages = listOf(downloadFreeImage(url, tmpDir, onProgress))
                            emptyList()
                        } else {
                            throw ex
                        }
                    }

                    checkCancelled()
                    val imgs = fallbackImages
                    if (imgs != null) {
                        onProgress(95, "Resimlere kaydediliyor...")
                        val saved = imgs.map { saveToPictures(appContext, it.first, it.second) }
                        onProgress(100, "İndirme tamamlandı")
                        saved
                    } else {
                        onProgress(95, "Galeriye kaydediliyor...")
                        val saved = mp4Files.map { saveToMovies(appContext, it) }
                        onProgress(100, "İndirme tamamlandı")
                        saved
                    }
                }

                DownloadFormat.MP3 -> {
                    val mp3Files = try {
                        val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                        downloadAudioMp3(normalizedUrl, tmpDir, audioQuality, processId, allowPlaylist, onProgress)
                    } catch (ex: Exception) {
                        checkCancelled()
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg)
                            ?: resolveRedirectIfShortTikTok(url)?.takeIf { it.contains("/photo/") }
                        if (photoUrl != null && msg.contains("Unsupported URL", ignoreCase = true)) {
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            downloadAudioMp3(photoUrl.replace("/photo/", "/video/"), tmpDir, audioQuality, processId, allowPlaylist, onProgress)
                        } else if (isXTwitterUrl(url)) {
                            onProgress(20, "X sesi alternatif yoldan alınıyor...")
                            val xResults = downloadXViaSyndication(appContext, url, tmpDir, wantMp3 = true, audioBitrate = audioQuality.ffmpegBitrate, onProgress = onProgress)
                            if (xResults.first().second.startsWith("image/")) {
                                error("Bu X gönderisinde ses/video yok, yalnızca görsel var (MPEG4 seçip görselleri indirebilirsiniz).")
                            }
                            xResults.map { it.first }
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            checkCancelled()
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                            downloadAudioMp3(normalizedUrl, tmpDir, audioQuality, processId, allowPlaylist, onProgress)
                        } else {
                            throw ex
                        }
                    }

                    checkCancelled()
                    onProgress(95, "Müzik klasörüne kaydediliyor...")
                    val saved = mp3Files.map { saveToMusic(appContext, it) }
                    onProgress(100, "İndirme tamamlandı")
                    saved
                }

                DownloadFormat.IMAGE -> {
                    val (imgFile, mimeType) = downloadFreeImage(url, tmpDir, onProgress)
                    checkCancelled()
                    onProgress(95, "Resimlere kaydediliyor...")
                    val saved = listOf(saveToPictures(appContext, imgFile, mimeType))
                    onProgress(100, "İndirme tamamlandı")
                    saved
                }
            }
        } finally {
            activeFfmpegProcess = null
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

    private fun buildFfmpegLdLibraryPath(context: Context): String {
        val paths = listOf(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").absolutePath,
            File(context.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib").absolutePath,
            context.applicationInfo.nativeLibraryDir
        )
        return paths.joinToString(File.pathSeparator)
    }

    private fun resolveRedirectIfShortTikTok(url: String): String? {
        val lower = url.lowercase()
        if (!lower.contains("vt.tiktok.com") && !lower.contains("vm.tiktok.com")) return null
        return runCatching {
            var current = url
            repeat(5) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return@runCatching current
                current = URL(URL(current), loc).toString()
                if (current.contains("/photo/") || current.contains("/video/")) return@runCatching current
            }
            current
        }.getOrNull()
    }

    private fun saveNormalizedSlidePng(rawFile: File, targetPng: File, uniformCanvas: Boolean): Boolean {
        val src = BitmapFactory.decodeFile(rawFile.absolutePath) ?: return false
        try {
            if (uniformCanvas) {
                val outW = 1080
                val outH = 1920
                val canvasBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(canvasBmp)
                canvas.drawColor(Color.BLACK)
                val scale = minOf(outW.toFloat() / src.width, outH.toFloat() / src.height)
                val drawW = (src.width * scale).toInt().coerceAtLeast(2)
                val drawH = (src.height * scale).toInt().coerceAtLeast(2)
                val left = (outW - drawW) / 2
                val top = (outH - drawH) / 2
                canvas.drawBitmap(src, null, Rect(left, top, left + drawW, top + drawH), null)
                FileOutputStream(targetPng).use { out ->
                    canvasBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                canvasBmp.recycle()
            } else {
                var w = src.width
                var h = src.height
                if (w > 1080) {
                    h = (h * (1080f / w)).toInt()
                    w = 1080
                }
                w = (w - (w % 2)).coerceAtLeast(2)
                h = (h - (h % 2)).coerceAtLeast(2)
                val scaled = if (w != src.width || h != src.height) {
                    Bitmap.createScaledBitmap(src, w, h, true)
                } else {
                    src
                }
                FileOutputStream(targetPng).use { out ->
                    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (scaled !== src) scaled.recycle()
            }
            return targetPng.exists() && targetPng.length() > 0L
        } finally {
            src.recycle()
        }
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

    private fun isInstagramUrl(url: String): Boolean {
        return url.lowercase().contains("instagram.com")
    }

    private fun unescapeJsonUrl(raw: String): String? {
        return runCatching {
            JSONObject("""{"u":"$raw"}""").getString("u")
        }.getOrNull()?.takeIf { it.startsWith("http") }
    }

    private fun downloadInstagramPhotoPost(
        context: Context,
        url: String,
        tmpDir: File,
        processId: String,
        onProgress: (Int, String) -> Unit
    ): List<Pair<File, String>> {
        val dumpRequest = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("--simulate")
            addOption("--dump-pages")
        }
        val dumpResponse = synchronized(engineLock) {
            YoutubeDL.getInstance().execute(dumpRequest, processId, null)
        }
        checkCancelled()

        val dumpOutput = dumpResponse.out + "\n" + dumpResponse.err
        val lines = dumpOutput.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val imgRegex = Regex(""""image_versions2"\s*:\s*\{\s*"candidates"\s*:\s*\[\s*\{\s*"url"\s*:\s*"([^"]+)"""")
        val audioRegex = Regex(""""(?:progressive_download_url|fast_start_progressive_download_url)"\s*:\s*"([^"]+)"""")

        val imageUrls = LinkedHashSet<String>()
        var audioUrl: String? = null

        for (i in lines.indices) {
            if (lines[i].contains("Dumping request") && i + 1 < lines.size) {
                val decoded = try {
                    String(Base64.decode(lines[i + 1], Base64.DEFAULT), Charsets.UTF_8)
                } catch (_: Exception) {
                    continue
                }
                for (m in imgRegex.findAll(decoded)) {
                    unescapeJsonUrl(m.groupValues[1])?.let { imageUrls.add(it) }
                }
                if (audioUrl == null) {
                    val am = audioRegex.find(decoded)
                    if (am != null) {
                        audioUrl = unescapeJsonUrl(am.groupValues[1])
                    }
                }
            }
        }

        if (imageUrls.isEmpty()) {
            error("Instagram gönderisinden yüksek çözünürlüklü görsel alınamadı.")
        }

        val postId = Regex("""/(?:p|reel|tv)/([A-Za-z0-9_-]+)""").find(url)?.groupValues?.get(1)
            ?: System.currentTimeMillis().toString()

        val downloadedImages = mutableListOf<Pair<File, String>>()
        imageUrls.forEachIndexed { idx, imgUrl ->
            checkCancelled()
            val pct = 35 + ((idx + 1) * 35 / imageUrls.size)
            onProgress(pct, "Instagram görseli indiriliyor (${idx + 1}/${imageUrls.size})...")
            val rawImg = File(tmpDir, "ig_${postId}_${idx + 1}.img")
            val ctype = downloadUrlToFile(imgUrl, rawImg, referer = "https://www.instagram.com/")
            val (ext, mime) = detectImageType(imgUrl, ctype)
            val finalImg = File(tmpDir, "ig_${postId}_${idx + 1}.$ext")
            rawImg.renameTo(finalImg)
            downloadedImages.add(finalImg to mime)
        }

        val foundAudioUrl = audioUrl
        if (foundAudioUrl != null) {
            checkCancelled()
            onProgress(72, "Müzik indiriliyor ve video oluşturuluyor...")
            val audioFile = File(tmpDir, "ig_audio_$postId.m4a")
            val audioOk = runCatching {
                downloadUrlToFile(foundAudioUrl, audioFile, referer = "https://www.instagram.com/")
            }.isSuccess

            if (audioOk && audioFile.exists() && audioFile.length() > 0L) {
                val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
                if (ffmpegBin.exists()) {
                    val pngSlides = downloadedImages.mapIndexed { idx, (f, _) ->
                        val png = File(tmpDir, "ig_slide_${String.format("%03d", idx)}.png")
                        val bmp = BitmapFactory.decodeFile(f.absolutePath)
                        if (bmp != null) {
                            FileOutputStream(png).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                            bmp.recycle()
                        }
                        png
                    }.filter { it.exists() && it.length() > 0L }

                    if (pngSlides.isNotEmpty()) {
                        val outputMp4 = File(tmpDir, "ig_${postId}.mp4")
                        val args = if (pngSlides.size == 1) {
                            listOf(
                                ffmpegBin.absolutePath, "-y",
                                "-loop", "1", "-framerate", "1", "-i", pngSlides.first().absolutePath,
                                "-i", audioFile.absolutePath,
                                "-c:v", "libx264", "-tune", "stillimage", "-pix_fmt", "yuv420p",
                                "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
                                "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart",
                                outputMp4.absolutePath
                            )
                        } else {
                            val concatFile = File(tmpDir, "ig_slides.txt")
                            val sb = StringBuilder()
                            repeat(6) {
                                pngSlides.forEach { slide ->
                                    sb.append("file '${slide.absolutePath}'\n")
                                    sb.append("duration 3\n")
                                }
                            }
                            sb.append("file '${pngSlides.last().absolutePath}'\n")
                            concatFile.writeText(sb.toString())
                            listOf(
                                ffmpegBin.absolutePath, "-y",
                                "-f", "concat", "-safe", "0", "-i", concatFile.absolutePath,
                                "-i", audioFile.absolutePath,
                                "-c:v", "libx264", "-pix_fmt", "yuv420p",
                                "-vf", "scale=1080:-2:force_original_aspect_ratio=decrease,pad=1080:ceil(ih/2)*2:(ow-iw)/2:0:black",
                                "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart",
                                outputMp4.absolutePath
                            )
                        }
                        val pb = ProcessBuilder(args).apply {
                            environment()["LD_LIBRARY_PATH"] = buildFfmpegLdLibraryPath(context)
                            redirectErrorStream(true)
                        }
                        val proc = pb.start()
                        activeFfmpegProcess = proc
                        proc.inputStream.bufferedReader().readText()
                        val exitCode = proc.waitFor()
                        activeFfmpegProcess = null
                        checkCancelled()
                        if (exitCode == 0 && outputMp4.exists() && outputMp4.length() > 0L) {
                            return listOf(outputMp4 to "video/mp4")
                        }
                    }
                }
            }
        }

        return downloadedImages
    }

    private fun downloadXViaSyndication(
        context: Context,
        url: String,
        tmpDir: File,
        wantMp3: Boolean,
        audioBitrate: String,
        onProgress: (Int, String) -> Unit
    ): List<Pair<File, String>> {
        val tweetId = Regex("""/status/(\d+)""").find(url)?.groupValues?.get(1)
            ?: error("X bağlantısında gönderi kimliği (/status/...) bulunamadı.")

        onProgress(30, "X medyası alınıyor...")
        val syndicationUrl = "https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&token=1"
        val jsonText = fetchText(syndicationUrl)
        val root = JSONObject(jsonText)

        var bestUrl: String? = null
        var bestBitrate = -1
        val photoUrls = LinkedHashSet<String>()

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
                } else if (item.optString("type") == "photo") {
                    val pUrl = item.optString("media_url_https")
                    if (pUrl.startsWith("http")) photoUrls.add("$pUrl?name=orig")
                }
            }
        }

        if (photoUrls.isEmpty()) {
            val photos = root.optJSONArray("photos")
            if (photos != null) {
                for (i in 0 until photos.length()) {
                    val pUrl = photos.optJSONObject(i)?.optString("url").orEmpty()
                    if (pUrl.startsWith("http")) photoUrls.add(pUrl)
                }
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

        if (bestUrl == null && photoUrls.isNotEmpty()) {
            val results = mutableListOf<Pair<File, String>>()
            photoUrls.forEachIndexed { idx, pUrl ->
                checkCancelled()
                val pct = 45 + ((idx + 1) * 40 / photoUrls.size)
                onProgress(pct, "X görseli indiriliyor (${idx + 1}/${photoUrls.size})...")
                val imgFile = File(tmpDir, "x_${tweetId}_${idx + 1}.jpg")
                val ctype = downloadUrlToFile(pUrl, imgFile, referer = "https://x.com/")
                val (_, mime) = detectImageType(pUrl, ctype)
                results.add(imgFile to mime)
            }
            return results
        }

        val mp4Url = bestUrl
            ?: error("Bu X gönderisinden medya alınamadı (giriş gerektiren veya hassas içerik olabilir).")

        onProgress(55, "X videosu indiriliyor...")
        val mp4File = File(tmpDir, "x_$tweetId.mp4")
        downloadUrlToFile(mp4Url, mp4File, referer = "https://x.com/")

        if (!wantMp3) return listOf(mp4File to "video/mp4")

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
            environment()["LD_LIBRARY_PATH"] = buildFfmpegLdLibraryPath(context)
            redirectErrorStream(true)
        }
        val proc = pb.start()
        activeFfmpegProcess = proc
        val ffOutput = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        activeFfmpegProcess = null
        checkCancelled()
        if (exitCode != 0 || !mp3File.exists() || mp3File.length() == 0L) {
            error("MP3 dönüştürme hatası (kod $exitCode): ${ffOutput.takeLast(300)}")
        }
        return listOf(mp3File to "audio/mpeg")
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
        processId: String,
        allowPlaylist: Boolean,
        onProgress: (Int, String) -> Unit
    ): List<File> {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption(if (allowPlaylist) "--yes-playlist" else "--no-playlist")
            addOption("--restrict-filenames")
            addOption("-f", videoQuality.formatSelector)
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(tmpDir, "%(autonumber)s_%(title).45s_%(id)s.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, _ ->
                val pct = progress.toInt().coerceIn(0, 92)
                val label = if (pct > 0) "Video indiriliyor... %$pct" else "Video hazırlanıyor..."
                onProgress(pct, label)
            }
        }

        val files = findAllMediaFiles(tmpDir)
        if (files.isEmpty()) error("İndirilen video dosyası bulunamadı.")
        return files
    }

    private fun downloadAudioMp3(
        url: String,
        tmpDir: File,
        audioQuality: AudioQuality,
        processId: String,
        allowPlaylist: Boolean,
        onProgress: (Int, String) -> Unit
    ): List<File> {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption(if (allowPlaylist) "--yes-playlist" else "--no-playlist")
            addOption("--restrict-filenames")
            addOption("-x")
            addOption("--audio-format", "mp3")
            addOption("--audio-quality", audioQuality.ytDlpQuality)
            addOption("-o", File(tmpDir, "%(autonumber)s_%(title).45s_%(id)s.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, _ ->
                val pct = progress.toInt().coerceIn(0, 92)
                val label = if (pct > 0) "Ses (MP3) indiriliyor... %$pct" else "Ses hazırlanıyor..."
                onProgress(pct, label)
            }
        }

        val mp3Files = tmpDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && it.extension.equals("mp3", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()

        val result = mp3Files.ifEmpty { findAllMediaFiles(tmpDir) }
        if (result.isEmpty()) error("İndirilen MP3 dosyası bulunamadı.")
        return result
    }

    private fun downloadPhotoModeAsMp4(
        context: Context,
        photoUrl: String,
        tmpDir: File,
        processId: String,
        onProgress: (Int, String) -> Unit
    ): File {
        val videoFallbackUrl = photoUrl.replace("/photo/", "/video/")
        val audioRequest = YoutubeDLRequest(videoFallbackUrl).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("-o", File(tmpDir, "audio.%(ext)s").absolutePath)
        }

        synchronized(engineLock) {
            YoutubeDL.getInstance().execute(audioRequest, processId) { progress, _, _ ->
                val pct = (15 + (progress * 0.30f)).toInt().coerceIn(15, 45)
                onProgress(pct, "Ses indiriliyor... %$pct")
            }
        }
        checkCancelled()

        val audioFile = tmpDir.listFiles()?.firstOrNull { it.name.startsWith("audio.") && it.length() > 0 }
            ?: error("Photo Mode ses dosyası indirilemedi.")

        onProgress(50, "Görseller alınıyor...")
        val dumpRequest = YoutubeDLRequest(videoFallbackUrl).apply {
            addOption("--no-update")
            addOption("--simulate")
            addOption("--dump-pages")
        }
        val dumpResponse = synchronized(engineLock) {
            YoutubeDL.getInstance().execute(dumpRequest, processId, null)
        }
        val slidesUrlLists = extractImageUrlsFromDump(dumpResponse.out + "\n" + dumpResponse.err)
        if (slidesUrlLists.isEmpty()) {
            error("Photo Mode görsel bağlantısı bulunamadı.")
        }

        val pngSlides = mutableListOf<File>()
        val isMultiSlide = slidesUrlLists.size > 1
        slidesUrlLists.forEachIndexed { idx, urls ->
            checkCancelled()
            onProgress(50 + ((idx + 1) * 20 / slidesUrlLists.size), "Görsel indiriliyor (${idx + 1}/${slidesUrlLists.size})...")
            val rawImage = File(tmpDir, "slide_$idx.img")
            downloadFirstWorkingUrl(urls, rawImage)
            val pngImage = File(tmpDir, "slide_${String.format("%03d", idx)}.png")
            if (!saveNormalizedSlidePng(rawImage, pngImage, uniformCanvas = isMultiSlide)) {
                error("Görsel dosyası çözümlenemedi.")
            }
            pngSlides.add(pngImage)
        }

        onProgress(75, "Video oluşturuluyor...")
        val postId = Regex("""/(?:photo|video)/(\d+)""").find(photoUrl)?.groupValues?.get(1)
            ?: System.currentTimeMillis().toString()
        val outputMp4 = File(tmpDir, "tiktok_photo_$postId.mp4")

        val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            error("FFmpeg motoru cihazda bulunamadı.")
        }

        val args = if (pngSlides.size == 1) {
            listOf(
                ffmpegBin.absolutePath,
                "-y",
                "-loop", "1",
                "-framerate", "1",
                "-i", pngSlides.first().absolutePath,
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
            )
        } else {
            val concatFile = File(tmpDir, "slides.txt")
            val sb = StringBuilder()
            repeat(6) {
                pngSlides.forEach { slide ->
                    sb.append("file '${slide.absolutePath}'\n")
                    sb.append("duration 3\n")
                }
            }
            sb.append("file '${pngSlides.last().absolutePath}'\n")
            concatFile.writeText(sb.toString())

            listOf(
                ffmpegBin.absolutePath,
                "-y",
                "-f", "concat",
                "-safe", "0",
                "-i", concatFile.absolutePath,
                "-i", audioFile.absolutePath,
                "-c:v", "libx264",
                "-pix_fmt", "yuv420p",
                "-vf", "scale=1080:-2:force_original_aspect_ratio=decrease,pad=1080:ceil(ih/2)*2:(ow-iw)/2:0:black",
                "-c:a", "aac",
                "-b:a", "192k",
                "-shortest",
                "-movflags", "+faststart",
                outputMp4.absolutePath
            )
        }

        val pb = ProcessBuilder(args).apply {
            environment()["LD_LIBRARY_PATH"] = buildFfmpegLdLibraryPath(context)
            redirectErrorStream(true)
        }

        val proc = pb.start()
        activeFfmpegProcess = proc
        val ffOutput = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        activeFfmpegProcess = null
        checkCancelled()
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

    private fun extractImageUrlsFromDump(dumpOutput: String): List<List<String>> {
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
                    val slides = mutableListOf<List<String>>()
                    for (sIdx in 0 until images.length()) {
                        val urlList = images.getJSONObject(sIdx)
                            .optJSONObject("imageURL")
                            ?.optJSONArray("urlList")
                            ?: continue
                        val urls = mutableListOf<String>()
                        for (idx in 0 until urlList.length()) {
                            val u = urlList.optString(idx)
                            if (u.startsWith("http")) urls.add(u)
                        }
                        if (urls.isNotEmpty()) slides.add(urls)
                    }
                    if (slides.isNotEmpty()) return slides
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

    private fun findAllMediaFiles(dir: File): List<File> {
        return dir.listFiles()
            ?.filter { it.isFile && it.length() > 0 && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.sortedBy { it.name }
            .orEmpty()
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
