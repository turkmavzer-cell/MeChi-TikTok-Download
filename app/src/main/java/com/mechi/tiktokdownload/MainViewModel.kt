package com.mechi.tiktokdownload

import android.app.Application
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

data class DownloadedItem(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String
)

data class MainUiState(
    val inputText: String = "",
    val detectedUrl: ParsedMediaUrl? = null,
    val showFormatDialog: Boolean = false,
    val isEngineReady: Boolean = false,
    val isDownloading: Boolean = false,
    val isUpdatingEngine: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "Motor hazırlanıyor...",
    val errorMessage: String? = null,
    val recentDownloads: List<DownloadedItem> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var lastPromptedUrl: String? = null

    private val initJob: Job = viewModelScope.launch(Dispatchers.IO) {
        try {
            val app = getApplication<Application>()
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
        val detected = TikTokUrlParser.extractMediaUrl(newText)
        if (detected == null) {
            lastPromptedUrl = null
            _uiState.update {
                it.copy(
                    inputText = newText,
                    detectedUrl = null,
                    showFormatDialog = false,
                    errorMessage = null
                )
            }
            return
        }

        val shouldPrompt = !_uiState.value.isDownloading && detected.url != lastPromptedUrl
        if (shouldPrompt) {
            lastPromptedUrl = detected.url
        }
        _uiState.update {
            it.copy(
                inputText = newText,
                detectedUrl = detected,
                showFormatDialog = if (shouldPrompt) true else it.showFormatDialog,
                statusText = if (shouldPrompt) "${detected.platformName} bağlantısı algılandı." else it.statusText,
                errorMessage = null
            )
        }
    }

    fun onPasteText(clipText: String) {
        val detected = TikTokUrlParser.extractMediaUrl(clipText)
        if (detected == null) {
            lastPromptedUrl = null
            _uiState.update {
                it.copy(
                    inputText = clipText,
                    detectedUrl = null,
                    showFormatDialog = false,
                    errorMessage = "Panoda geçerli bir bağlantı bulunamadı."
                )
            }
            return
        }
        lastPromptedUrl = detected.url
        _uiState.update {
            it.copy(
                inputText = detected.url,
                detectedUrl = detected,
                showFormatDialog = !_uiState.value.isDownloading,
                statusText = "${detected.platformName} bağlantısı algılandı.",
                errorMessage = null
            )
        }
    }

    fun onSharedText(sharedText: String) {
        val detected = TikTokUrlParser.extractMediaUrl(sharedText)
        if (detected != null) {
            lastPromptedUrl = detected.url
            _uiState.update {
                it.copy(
                    inputText = detected.url,
                    detectedUrl = detected,
                    showFormatDialog = !_uiState.value.isDownloading,
                    statusText = "${detected.platformName} bağlantısı algılandı.",
                    errorMessage = null
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    inputText = sharedText,
                    detectedUrl = null,
                    showFormatDialog = false,
                    errorMessage = "Paylaşılan metinde geçerli bir bağlantı bulunamadı."
                )
            }
        }
    }

    fun dismissFormatDialog() {
        _uiState.update { it.copy(showFormatDialog = false) }
    }

    fun downloadSelectedFormat(format: DownloadFormat) {
        val url = _uiState.value.detectedUrl?.url
            ?: TikTokUrlParser.extractMediaUrl(_uiState.value.inputText)?.url
        if (url == null) {
            _uiState.update {
                it.copy(
                    showFormatDialog = false,
                    errorMessage = "Lütfen geçerli bir video veya görsel bağlantısı yapıştırın."
                )
            }
            return
        }
        _uiState.update { it.copy(showFormatDialog = false) }
        if (!_uiState.value.isDownloading) {
            startDownload(url, format)
        }
    }

    private fun startDownload(url: String, format: DownloadFormat) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    progress = 0.05f,
                    statusText = if (initJob.isActive) "Motor hazırlanıyor..." else "Başlatılıyor...",
                    errorMessage = null
                )
            }
            if (initJob.isActive) {
                initJob.join()
            }
            try {
                val result = TikTokDownloader.download(getApplication(), url, format) { pct, msg ->
                    _uiState.update {
                        it.copy(
                            progress = (pct / 100f).coerceIn(0f, 1f),
                            statusText = msg
                        )
                    }
                }
                val item = DownloadedItem(
                    uri = result.uri,
                    fileName = result.fileName,
                    sizeBytes = result.sizeBytes,
                    mimeType = result.mimeType
                )
                val folder = when {
                    result.mimeType.startsWith("image/") -> "Pictures/MeChiSave"
                    result.mimeType.startsWith("audio/") -> "Music/MeChiSave"
                    else -> "Movies/MeChiSave"
                }
                lastPromptedUrl = null
                _uiState.update {
                    it.copy(
                        inputText = "",
                        detectedUrl = null,
                        isEngineReady = true,
                        isDownloading = false,
                        progress = 1f,
                        statusText = "Kaydedildi: $folder/${result.fileName}",
                        recentDownloads = listOf(item) + it.recentDownloads
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        progress = 0f,
                        statusText = "İndirme başarısız",
                        errorMessage = e.localizedMessage ?: e.message ?: "Bilinmeyen indirme hatası"
                    )
                }
            }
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
