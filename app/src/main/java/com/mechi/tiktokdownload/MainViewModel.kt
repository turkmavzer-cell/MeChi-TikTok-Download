package com.mechi.tiktokdownload

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class DownloadedItem(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String
)

data class QueuedDownload(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val platformName: String,
    val format: DownloadFormat,
    val videoQuality: VideoQuality,
    val audioQuality: AudioQuality,
    val allowPlaylist: Boolean
)

data class MainUiState(
    val inputText: String = "",
    val detectedUrl: ParsedMediaUrl? = null,
    val detectedUrls: List<ParsedMediaUrl> = emptyList(),
    val expandedFormat: DownloadFormat? = null,
    val preview: MediaPreview? = null,
    val previewBitmap: Bitmap? = null,
    val isLoadingPreview: Boolean = false,
    val allowPlaylist: Boolean = false,
    val isEngineReady: Boolean = false,
    val isDownloading: Boolean = false,
    val isUpdatingEngine: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "Motor hazırlanıyor...",
    val errorMessage: String? = null,
    val queue: List<QueuedDownload> = emptyList(),
    val recentDownloads: List<DownloadedItem> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var previewJob: Job? = null
    private var queueJob: Job? = null
    private var activeProcessId: String? = null

    private val initJob: Job = viewModelScope.launch(Dispatchers.IO) {
        val app = getApplication<Application>()
        val savedHistory = DownloadHistoryStore.load(app)
        _uiState.update { it.copy(recentDownloads = savedHistory) }

        try {
            TikTokDownloader.ensureInitialized(app)
            if (TikTokDownloader.shouldAutoUpdate(app)) {
                _uiState.update {
                    it.copy(
                        isUpdatingEngine = true,
                        statusText = "Motor güncelleniyor..."
                    )
                }
                runCatching { TikTokDownloader.updateEngine(app) }
            }
            _uiState.update {
                it.copy(
                    isEngineReady = true,
                    isUpdatingEngine = false,
                    statusText = "Hazır. Video veya ücretsiz görsel linki yapıştırın."
                )
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isEngineReady = false,
                    isUpdatingEngine = false,
                    statusText = "Motor başlatılamadı",
                    errorMessage = e.localizedMessage ?: "Bilinmeyen başlatma hatası"
                )
            }
        }
    }

    fun onTextChanged(newText: String) {
        applyDetectedInput(newText, isPasteOrShare = false)
    }

    fun onPasteText(clipText: String) {
        val all = TikTokUrlParser.extractAllMediaUrls(clipText)
        if (all.isEmpty()) {
            previewJob?.cancel()
            _uiState.update {
                it.copy(
                    inputText = clipText,
                    detectedUrl = null,
                    detectedUrls = emptyList(),
                    expandedFormat = null,
                    preview = null,
                    previewBitmap = null,
                    isLoadingPreview = false,
                    errorMessage = "Panoda geçerli bir bağlantı bulunamadı."
                )
            }
            return
        }
        val textToSet = if (all.size == 1) all.first().url else clipText
        applyDetectedInput(textToSet, isPasteOrShare = true)
    }

    fun onSharedText(sharedText: String) {
        val all = TikTokUrlParser.extractAllMediaUrls(sharedText)
        if (all.isNotEmpty()) {
            val textToSet = if (all.size == 1) all.first().url else sharedText
            applyDetectedInput(textToSet, isPasteOrShare = true)
        } else {
            previewJob?.cancel()
            _uiState.update {
                it.copy(
                    inputText = sharedText,
                    detectedUrl = null,
                    detectedUrls = emptyList(),
                    expandedFormat = null,
                    preview = null,
                    previewBitmap = null,
                    isLoadingPreview = false,
                    errorMessage = "Paylaşılan metinde geçerli bir bağlantı bulunamadı."
                )
            }
        }
    }

    private fun applyDetectedInput(rawText: String, isPasteOrShare: Boolean) {
        val all = TikTokUrlParser.extractAllMediaUrls(rawText)
        val primary = all.lastOrNull()
        if (primary == null) {
            previewJob?.cancel()
            _uiState.update {
                it.copy(
                    inputText = rawText,
                    detectedUrl = null,
                    detectedUrls = emptyList(),
                    expandedFormat = null,
                    preview = null,
                    previewBitmap = null,
                    isLoadingPreview = false,
                    allowPlaylist = false,
                    errorMessage = null
                )
            }
            return
        }

        val previousUrl = _uiState.value.detectedUrl?.url
        val urlChanged = previousUrl != primary.url || isPasteOrShare
        val statusMsg = if (all.size > 1) {
            "${all.size} bağlantı algılandı. Format seçin (sırayla indirilecek)."
        } else {
            "${primary.platformName} bağlantısı algılandı. Format seçin."
        }

        _uiState.update {
            it.copy(
                inputText = rawText,
                detectedUrl = primary,
                detectedUrls = all,
                expandedFormat = if (urlChanged) null else it.expandedFormat,
                allowPlaylist = if (urlChanged) false else it.allowPlaylist,
                preview = if (urlChanged) null else it.preview,
                previewBitmap = if (urlChanged) null else it.previewBitmap,
                statusText = if (_uiState.value.isDownloading) it.statusText else statusMsg,
                errorMessage = null
            )
        }

        if (urlChanged && all.size == 1 && primary.kind == MediaKind.VIDEO_OR_AUDIO && !_uiState.value.isDownloading) {
            loadPreview(primary.url)
        } else if (all.size != 1 || primary.kind != MediaKind.VIDEO_OR_AUDIO) {
            previewJob?.cancel()
            _uiState.update { it.copy(isLoadingPreview = false, preview = null, previewBitmap = null) }
        }
    }

    private fun loadPreview(url: String) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingPreview = true) }
            if (initJob.isActive) initJob.join()
            val preview = TikTokDownloader.fetchPreview(getApplication(), url)
            var bmp: Bitmap? = null
            val thumbUrl = preview?.thumbnailUrl
            if (thumbUrl != null) {
                bmp = runCatching {
                    val conn = (URL(thumbUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                    }
                    conn.inputStream.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
            }
            if (_uiState.value.detectedUrl?.url == url) {
                _uiState.update {
                    it.copy(
                        isLoadingPreview = false,
                        preview = preview,
                        previewBitmap = bmp
                    )
                }
            }
        }
    }

    fun setAllowPlaylist(allow: Boolean) {
        _uiState.update { it.copy(allowPlaylist = allow) }
    }

    fun toggleFormatMenu(format: DownloadFormat) {
        _uiState.update {
            it.copy(
                expandedFormat = if (it.expandedFormat == format) null else format,
                errorMessage = null
            )
        }
    }

    fun downloadVideo(quality: VideoQuality) {
        enqueueDetected(DownloadFormat.MPEG4, videoQuality = quality)
    }

    fun downloadAudio(quality: AudioQuality) {
        enqueueDetected(DownloadFormat.MP3, audioQuality = quality)
    }

    fun downloadImage() {
        enqueueDetected(DownloadFormat.IMAGE)
    }

    private fun enqueueDetected(
        format: DownloadFormat,
        videoQuality: VideoQuality = VideoQuality.BEST_4K,
        audioQuality: AudioQuality = AudioQuality.HIGH_320
    ) {
        val urls = _uiState.value.detectedUrls.ifEmpty {
            TikTokUrlParser.extractAllMediaUrls(_uiState.value.inputText)
        }
        if (urls.isEmpty()) {
            _uiState.update {
                it.copy(
                    expandedFormat = null,
                    errorMessage = "Lütfen geçerli bir video veya görsel bağlantısı yapıştırın."
                )
            }
            return
        }

        val allowPlaylist = _uiState.value.allowPlaylist
        val newItems = urls.map { parsed ->
            val effectiveFormat = if (parsed.kind == MediaKind.FREE_IMAGE) DownloadFormat.IMAGE else format
            QueuedDownload(
                url = parsed.url,
                platformName = parsed.platformName,
                format = effectiveFormat,
                videoQuality = videoQuality,
                audioQuality = audioQuality,
                allowPlaylist = allowPlaylist && urls.size == 1
            )
        }

        previewJob?.cancel()
        _uiState.update {
            it.copy(
                inputText = "",
                detectedUrl = null,
                detectedUrls = emptyList(),
                expandedFormat = null,
                preview = null,
                previewBitmap = null,
                isLoadingPreview = false,
                allowPlaylist = false,
                errorMessage = null,
                queue = it.queue + newItems
            )
        }

        if (queueJob?.isActive != true) {
            processQueue()
        }
    }

    private fun processQueue() {
        queueJob = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            DownloadForegroundService.start(app, "MeChi Save indiriyor")
            var lastSavedFolder = "Movies/MeChiSave"
            var lastSavedName = ""
            var lastError: String? = null

            try {
                while (true) {
                    val nextItem = _uiState.value.queue.firstOrNull() ?: break
                    _uiState.update {
                        it.copy(
                            queue = it.queue.drop(1),
                            isDownloading = true,
                            progress = 0.05f,
                            statusText = if (initJob.isActive) "Motor hazırlanıyor..." else "${nextItem.platformName} başlatılıyor...",
                            errorMessage = null
                        )
                    }
                    if (initJob.isActive) {
                        initJob.join()
                    }

                    val procId = "mechi_${nextItem.id}"
                    activeProcessId = procId
                    try {
                        val results = TikTokDownloader.download(
                            context = app,
                            url = nextItem.url,
                            format = nextItem.format,
                            videoQuality = nextItem.videoQuality,
                            audioQuality = nextItem.audioQuality,
                            processId = procId,
                            allowPlaylist = nextItem.allowPlaylist
                        ) { pct, msg ->
                            _uiState.update {
                                it.copy(
                                    progress = (pct / 100f).coerceIn(0f, 1f),
                                    statusText = msg
                                )
                            }
                            DownloadForegroundService.updateProgress(app, pct, msg)
                        }

                        val newItems = results.map { res ->
                            DownloadedItem(
                                uri = res.uri,
                                fileName = res.fileName,
                                sizeBytes = res.sizeBytes,
                                mimeType = res.mimeType
                            )
                        }
                        if (results.isNotEmpty()) {
                            val first = results.first()
                            lastSavedFolder = when {
                                first.mimeType.startsWith("image/") -> "Pictures/MeChiSave"
                                first.mimeType.startsWith("audio/") -> "Music/MeChiSave"
                                else -> "Movies/MeChiSave"
                            }
                            lastSavedName = if (results.size > 1) "${results.size} dosya" else first.fileName
                        }

                        val updatedHistory = newItems.reversed() + _uiState.value.recentDownloads
                        DownloadHistoryStore.save(app, updatedHistory)
                        _uiState.update {
                            it.copy(
                                isEngineReady = true,
                                recentDownloads = updatedHistory.take(50)
                            )
                        }
                    } catch (e: DownloadCancelledException) {
                        lastError = "İndirme iptal edildi."
                        _uiState.update {
                            it.copy(
                                queue = emptyList(),
                                statusText = "İndirme iptal edildi",
                                errorMessage = null
                            )
                        }
                        break
                    } catch (e: Exception) {
                        lastError = e.localizedMessage ?: e.message ?: "Bilinmeyen indirme hatası"
                        _uiState.update {
                            it.copy(
                                statusText = "İndirme başarısız",
                                errorMessage = lastError
                            )
                        }
                    } finally {
                        activeProcessId = null
                    }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        progress = if (lastError == null && lastSavedName.isNotBlank()) 1f else 0f,
                        statusText = when {
                            lastError == "İndirme iptal edildi." -> "İndirme iptal edildi."
                            lastSavedName.isNotBlank() && lastError == null -> "Kaydedildi: $lastSavedFolder/$lastSavedName"
                            else -> it.statusText
                        }
                    )
                }
                when {
                    lastError == "İndirme iptal edildi." -> DownloadForegroundService.stop(app)
                    lastError != null -> DownloadForegroundService.finish(app, lastError, isError = true)
                    lastSavedName.isNotBlank() -> DownloadForegroundService.finish(app, "Kaydedildi: $lastSavedName")
                    else -> DownloadForegroundService.stop(app)
                }
            }
        }
    }

    fun cancelActiveDownload() {
        val procId = activeProcessId ?: return
        _uiState.update { it.copy(queue = emptyList(), statusText = "İptal ediliyor...") }
        viewModelScope.launch(Dispatchers.IO) {
            TikTokDownloader.cancelDownload(procId)
        }
    }

    fun clearQueue() {
        _uiState.update { it.copy(queue = emptyList()) }
    }

    fun deleteDownloadedItem(item: DownloadedItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            runCatching { app.contentResolver.delete(item.uri, null, null) }
            val updated = _uiState.value.recentDownloads.filterNot { it.uri == item.uri && it.fileName == item.fileName }
            DownloadHistoryStore.save(app, updated)
            _uiState.update { it.copy(recentDownloads = updated) }
        }
    }

    fun updateEngine() {
        if (_uiState.value.isDownloading || _uiState.value.isUpdatingEngine) return
        viewModelScope.launch(Dispatchers.IO) {
            if (initJob.isActive) {
                initJob.join()
            }
            _uiState.update {
                it.copy(
                    isUpdatingEngine = true,
                    statusText = "Motor güncelleniyor...",
                    errorMessage = null
                )
            }
            try {
                val status = TikTokDownloader.updateEngine(getApplication())
                val msg = when (status) {
                    YoutubeDL.UpdateStatus.DONE -> "Motor güncellendi!"
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Motor zaten güncel."
                }
                _uiState.update {
                    it.copy(
                        isUpdatingEngine = false,
                        statusText = msg
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isUpdatingEngine = false,
                        statusText = "Güncelleme başarısız",
                        errorMessage = e.localizedMessage ?: "Güncelleme sırasında hata oluştu"
                    )
                }
            }
        }
    }
}
