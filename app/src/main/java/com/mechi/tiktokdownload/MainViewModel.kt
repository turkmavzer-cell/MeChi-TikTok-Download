package com.mechi.tiktokdownload

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DownloadedItem(
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long
)

data class MainUiState(
    val inputText: String = "",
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

    private var lastAutoTriggeredUrl: String? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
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
                        statusText = "Hazır. TikTok linki yapıştırın."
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
    }

    fun onTextChanged(newText: String) {
        _uiState.update { it.copy(inputText = newText, errorMessage = null) }
        val extracted = TikTokUrlParser.extractTikTokUrl(newText) ?: return
        if (!_uiState.value.isDownloading && extracted != lastAutoTriggeredUrl) {
            lastAutoTriggeredUrl = extracted
            startDownload(extracted)
        }
    }

    fun onSharedText(sharedText: String) {
        val extracted = TikTokUrlParser.extractTikTokUrl(sharedText)
        if (extracted != null) {
            _uiState.update { it.copy(inputText = extracted, errorMessage = null) }
            lastAutoTriggeredUrl = extracted
            if (!_uiState.value.isDownloading) {
                startDownload(extracted)
            }
        } else {
            _uiState.update {
                it.copy(
                    inputText = sharedText,
                    errorMessage = "Paylaşılan metinde geçerli bir TikTok linki bulunamadı."
                )
            }
        }
    }

    fun triggerManualDownload() {
        val current = _uiState.value.inputText
        val extracted = TikTokUrlParser.extractTikTokUrl(current)
        if (extracted == null) {
            _uiState.update { it.copy(errorMessage = "Lütfen geçerli bir TikTok bağlantısı yapıştırın.") }
            return
        }
        if (!_uiState.value.isDownloading) {
            lastAutoTriggeredUrl = extracted
            startDownload(extracted)
        }
    }

    private fun startDownload(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    progress = 0.05f,
                    statusText = "Başlatılıyor...",
                    errorMessage = null
                )
            }
            try {
                val result = TikTokDownloader.download(getApplication(), url) { pct, msg ->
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
                    sizeBytes = result.sizeBytes
                )
                _uiState.update {
                    it.copy(
                        isEngineReady = true,
                        isDownloading = false,
                        progress = 1f,
                        statusText = "Kaydedildi: Movies/MeChiTikTok/${result.fileName}",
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
