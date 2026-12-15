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
    MP3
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

    @Volatile
    private var initialized = false
    private val initLock = Any()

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
        val status = YoutubeDL.getInstance().updateYoutubeDL(
            context.applicationContext,
            YoutubeDL.UpdateChannel.STABLE
        ) ?: YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE
        markUpdated(context)
        return status
    }

    fun download(
        context: Context,
        url: String,
        format: DownloadFormat,
        onProgress: (progressPercent: Int, statusText: String) -> Unit
    ): DownloadResult {
        ensureInitialized(context)
        val appContext = context.applicationContext
        val tmpDir = File(appContext.cacheDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }

        try {
            onProgress(5, "Bağlantı çözümleniyor...")

            return when (format) {
                DownloadFormat.MPEG4 -> {
                    val mp4File = try {
                        downloadStandardVideo(url, tmpDir, onProgress)
                    } catch (ex: Exception) {
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg) ?: url.takeIf { it.contains("/photo/") }
                        if (photoUrl != null && (msg.contains("Unsupported URL", ignoreCase = true) || photoUrl.contains("/photo/"))) {
                            onProgress(15, "Photo Mode algılandı, görsel ve ses indiriliyor...")
                            downloadPhotoModeAsMp4(appContext, photoUrl, tmpDir, onProgress)
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            downloadStandardVideo(url, tmpDir, onProgress)
                        } else {
                            throw ex
                        }
                    }

                    onProgress(95, "Galeriye kaydediliyor...")
                    val saved = saveToMovies(appContext, mp4File)
                    onProgress(100, "İndirme tamamlandı")
                    saved
                }

                DownloadFormat.MP3 -> {
                    val mp3File = try {
                        val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                        downloadAudioMp3(normalizedUrl, tmpDir, onProgress)
                    } catch (ex: Exception) {
                        val msg = ex.message.orEmpty()
                        val photoUrl = extractPhotoUrlFromError(msg)
                        if (photoUrl != null && msg.contains("Unsupported URL", ignoreCase = true)) {
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            downloadAudioMp3(photoUrl.replace("/photo/", "/video/"), tmpDir, onProgress)
                        } else if (shouldRetryAfterUpdate(msg)) {
                            onProgress(10, "Motor güncelleniyor ve tekrar deneniyor...")
                            updateEngine(appContext)
                            tmpDir.listFiles()?.forEach { it.deleteRecursively() }
                            val normalizedUrl = if (url.contains("/photo/")) url.replace("/photo/", "/video/") else url
                            downloadAudioMp3(normalizedUrl, tmpDir, onProgress)
                        } else {
                            throw ex
                        }
                    }

                    onProgress(95, "Müzik klasörüne kaydediliyor...")
                    val saved = saveToMusic(appContext, mp3File)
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

    private fun downloadStandardVideo(
        url: String,
        tmpDir: File,
        onProgress: (Int, String) -> Unit
    ): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("--restrict-filenames")
            addOption("-f", "bv*+ba/b[ext=mp4]/b")
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(tmpDir, "%(title).50s_%(id)s.%(ext)s").absolutePath)
        }

        YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
            val pct = progress.toInt().coerceIn(0, 92)
            val label = if (pct > 0) "Video indiriliyor... %$pct" else "Video hazırlanıyor..."
            onProgress(pct, label)
        }

        return findLargestMediaFile(tmpDir)
            ?: error("İndirilen video dosyası bulunamadı.")
    }

    private fun downloadAudioMp3(
        url: String,
        tmpDir: File,
        onProgress: (Int, String) -> Unit
    ): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-update")
            addOption("--no-playlist")
            addOption("--restrict-filenames")
            addOption("-x")
            addOption("--audio-format", "mp3")
            addOption("--audio-quality", "0")
            addOption("-o", File(tmpDir, "%(title).50s_%(id)s.%(ext)s").absolutePath)
        }

        YoutubeDL.getInstance().execute(request, null) { progress, _, _ ->
            val pct = progress.toInt().coerceIn(0, 92)
            val label = if (pct > 0) "Ses (MP3) indiriliyor... %$pct" else "Ses hazırlanıyor..."
            onProgress(pct, label)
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

        YoutubeDL.getInstance().execute(audioRequest, null) { progress, _, _ ->
            val pct = (15 + (progress * 0.35f)).toInt().coerceIn(15, 50)
            onProgress(pct, "Ses indiriliyor... %$pct")
        }

        val audioFile = tmpDir.listFiles()?.firstOrNull { it.name.startsWith("audio.") && it.length() > 0 }
            ?: error("Photo Mode ses dosyası indirilemedi.")

        onProgress(55, "Görsel alınıyor...")
        val dumpRequest = YoutubeDLRequest(videoFallbackUrl).apply {
            addOption("--no-update")
            addOption("--simulate")
            addOption("--dump-pages")
        }
        val dumpResponse = YoutubeDL.getInstance().execute(dumpRequest, null, null)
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
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                    )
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
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MeChiTikTok")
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
            val targetDir = File(moviesDir, "MeChiTikTok").apply { mkdirs() }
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
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/MeChiTikTok")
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
            val targetDir = File(musicDir, "MeChiTikTok").apply { mkdirs() }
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
}
