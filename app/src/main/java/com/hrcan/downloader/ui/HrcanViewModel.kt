package com.hrcan.downloader.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hrcan.downloader.auth.InstagramAuthManager
import com.hrcan.downloader.engine.DownloadCoordinator
import com.hrcan.downloader.engine.YtDlpEngine
import com.hrcan.downloader.model.ActiveDownload
import com.hrcan.downloader.model.DownloadItem
import com.hrcan.downloader.model.DownloadMode
import com.hrcan.downloader.model.DownloadState
import com.hrcan.downloader.model.Platform
import com.hrcan.downloader.storage.DownloadHistoryStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class HrcanUiState(
    val urlInput: String = "",
    val detectedPlatform: Platform? = null,
    val selectedMode: DownloadMode = DownloadMode.MAX_VIDEO,
    val activeDownload: ActiveDownload = ActiveDownload(),
    val history: List<DownloadItem> = emptyList(),
    val selectedHistoryPlatform: Platform? = null,
    val isInstagramLoggedIn: Boolean = false,
    val engineReady: Boolean = false,
    val engineVersion: String = "Hazırlanıyor...",
    val isUpdatingEngine: Boolean = false,
    val engineUpdateMessage: String? = null,
    val showInstagramLogin: Boolean = false
)

class HrcanViewModel(application: Application) : AndroidViewModel(application) {

    private val authManager = InstagramAuthManager(application)
    private val ytDlpEngine = YtDlpEngine(application)
    private val historyStore = DownloadHistoryStore(application)
    private val coordinator = DownloadCoordinator(application, authManager, ytDlpEngine, historyStore)

    private val _uiState = MutableStateFlow(
        HrcanUiState(
            history = historyStore.loadAll(),
            isInstagramLoggedIn = authManager.isLoggedIn()
        )
    )
    val uiState: StateFlow<HrcanUiState> = _uiState.asStateFlow()

    private var downloadJob: Job? = null
    private var currentProcessId: String? = null

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        viewModelScope.launch {
            ytDlpEngine.ensureInitialized()
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            engineReady = true,
                            engineVersion = ytDlpEngine.getVersion()
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            engineReady = false,
                            engineVersion = "Hata: ${err.localizedMessage ?: "Başlatılamadı"}"
                        )
                    }
                }
        }
    }

    fun onUrlChange(newUrl: String) {
        val extracted = Platform.extractFirstUrl(newUrl)
        val platform = extracted?.let { Platform.detect(it) }
        _uiState.update {
            it.copy(
                urlInput = newUrl,
                detectedPlatform = platform
            )
        }
    }

    fun onModeChange(mode: DownloadMode) {
        _uiState.update { it.copy(selectedMode = mode) }
    }

    fun handleSharedText(sharedText: String) {
        val cleanUrl = Platform.extractFirstUrl(sharedText) ?: return
        onUrlChange(cleanUrl)
        startDownload(cleanUrl, DownloadMode.MAX_VIDEO)
    }

    fun startDownload(
        overrideUrl: String? = null,
        overrideMode: DownloadMode? = null
    ) {
        val targetRaw = (overrideUrl ?: _uiState.value.urlInput).trim()
        val cleanUrl = Platform.extractFirstUrl(targetRaw)
        if (cleanUrl == null) {
            _uiState.update {
                it.copy(
                    activeDownload = ActiveDownload(
                        state = DownloadState.ERROR,
                        errorMessage = "Lütfen geçerli bir Instagram, TikTok, YouTube veya X bağlantısı girin."
                    )
                )
            }
            return
        }

        val mode = overrideMode ?: _uiState.value.selectedMode
        val platform = Platform.detect(cleanUrl)
        val processId = "hrcan_${UUID.randomUUID().toString().take(8)}"

        downloadJob?.cancel()
        currentProcessId = processId

        _uiState.update {
            it.copy(
                urlInput = cleanUrl,
                detectedPlatform = platform,
                activeDownload = ActiveDownload(
                    url = cleanUrl,
                    platform = platform,
                    state = DownloadState.PREPARING,
                    progress = -1f,
                    statusMessage = "${platform.displayName} bağlantısı hazırlanıyor..."
                )
            )
        }

        downloadJob = viewModelScope.launch {
            try {
                val saved = coordinator.downloadUrl(
                    rawUrl = cleanUrl,
                    mode = mode,
                    processId = processId
                ) { progress, message ->
                    _uiState.update { state ->
                        state.copy(
                            activeDownload = state.activeDownload.copy(
                                state = if (progress >= 0.95f) DownloadState.SAVING else DownloadState.DOWNLOADING,
                                progress = progress,
                                statusMessage = message
                            )
                        )
                    }
                }

                _uiState.update { state ->
                    state.copy(
                        history = historyStore.loadAll(),
                        activeDownload = state.activeDownload.copy(
                            state = DownloadState.SUCCESS,
                            progress = 1f,
                            statusMessage = if (saved.size > 1) {
                                "${saved.size} dosya ${platform.displayName} klasörüne kaydedildi!"
                            } else {
                                "${platform.displayName} klasörüne kaydedildi!"
                            },
                            savedItems = saved,
                            errorMessage = null
                        )
                    )
                }
            } catch (e: Exception) {
                val msg = friendlyErrorMessage(e, platform)
                _uiState.update { state ->
                    state.copy(
                        activeDownload = state.activeDownload.copy(
                            state = DownloadState.ERROR,
                            progress = 0f,
                            statusMessage = "",
                            errorMessage = msg
                        )
                    )
                }
            } finally {
                currentProcessId = null
            }
        }
    }

    fun cancelDownload() {
        currentProcessId?.let { coordinator.cancel(it) }
        downloadJob?.cancel()
        currentProcessId = null
        _uiState.update {
            it.copy(activeDownload = ActiveDownload())
        }
    }

    fun clearActiveDownload() {
        _uiState.update { it.copy(activeDownload = ActiveDownload()) }
    }

    fun setHistoryFilter(platform: Platform?) {
        _uiState.update { it.copy(selectedHistoryPlatform = platform) }
    }

    fun deleteHistoryItem(id: String) {
        val updated = historyStore.removeItem(id)
        _uiState.update { it.copy(history = updated) }
    }

    fun clearHistory() {
        val updated = historyStore.clearAll()
        _uiState.update { it.copy(history = updated) }
    }

    fun openInstagramLogin() {
        _uiState.update { it.copy(showInstagramLogin = true) }
    }

    fun closeInstagramLogin() {
        authManager.exportNetscapeCookiesFile()
        _uiState.update {
            it.copy(
                showInstagramLogin = false,
                isInstagramLoggedIn = authManager.isLoggedIn()
            )
        }
    }

    fun logoutInstagram() {
        authManager.clearSession()
        _uiState.update { it.copy(isInstagramLoggedIn = false) }
    }

    fun updateYtDlpEngine() {
        if (_uiState.value.isUpdatingEngine) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdatingEngine = true, engineUpdateMessage = "Güncelleme kontrol ediliyor...") }
            ytDlpEngine.updateEngine()
                .onSuccess { msg ->
                    _uiState.update {
                        it.copy(
                            isUpdatingEngine = false,
                            engineReady = true,
                            engineVersion = ytDlpEngine.getVersion(),
                            engineUpdateMessage = msg
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isUpdatingEngine = false,
                            engineUpdateMessage = "Güncelleme hatası: ${err.localizedMessage ?: "Bilinmeyen hata"}"
                        )
                    }
                }
        }
    }

    private fun friendlyErrorMessage(e: Exception, platform: Platform): String {
        val raw = e.localizedMessage ?: e.message ?: "Bilinmeyen bir hata oluştu."
        return when {
            raw.contains("login required", ignoreCase = true) ||
                raw.contains("Requested content is not available", ignoreCase = true) ||
                raw.contains("rate-limit", ignoreCase = true) -> {
                if (platform == Platform.INSTAGRAM && !authManager.isLoggedIn()) {
                    "Instagram bu içerik için giriş istiyor. Üstteki Instagram butonundan veya Ayarlar'dan giriş yapıp tekrar deneyin."
                } else {
                    "İçerik alınamadı (hesap gizli veya erişim kısıtlı olabilir): ${raw.take(180)}"
                }
            }
            else -> raw.take(240)
        }
    }
}
