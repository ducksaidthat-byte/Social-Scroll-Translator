package com.livetrans.social.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.livetrans.social.data.SettingsRepository
import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.TranslationStyle
import com.livetrans.social.translation.AiTranslationOutcome
import com.livetrans.social.translation.AiTranslator
import com.livetrans.social.translation.MlKitTranslationEngine
import com.livetrans.social.translation.OfflineTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PermissionStatus(
    val accessibilityEnabled: Boolean = false,
    val overlayEnabled: Boolean = false
) {
    val readyForTextMode: Boolean
        get() = accessibilityEnabled && overlayEnabled
}

data class ModelDownloadState(
    val langCode: String,
    val downloaded: Boolean,
    val isDownloading: Boolean = false
)

data class SocialAppPreset(
    val packageName: String,
    val displayName: String
)

data class SettingsUiState(
    val config: AppConfig = AppConfig(),
    val permissions: PermissionStatus = PermissionStatus(),
    val modelStates: List<ModelDownloadState> = defaultModelStates(),
    val apiKeyInput: String = "",
    val hasSavedApiKey: Boolean = false,
    val aiTestInProgress: Boolean = false,
    val aiTestStatus: String? = null,
    val aiTestSucceeded: Boolean? = null,
    val aiConfigSavedMessage: String? = null,
    val modelStatusMessage: String? = null,
    val hasLoadedInitialConfig: Boolean = false
) {
    companion object {
        fun defaultModelStates(): List<ModelDownloadState> {
            return MlKitTranslationEngine.SUPPORTED_SOURCE_LANGUAGES.map { lang ->
                ModelDownloadState(langCode = lang, downloaded = false, isDownloading = false)
            }
        }
    }
}

class SettingsViewModel(
    private val settingsRepo: SettingsRepository,
    private val offlineTranslator: OfflineTranslator,
    private val aiTranslator: AiTranslator
) : ViewModel() {

    private val initialKey = runCatching { settingsRepo.getApiKey() }.getOrNull().orEmpty()

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            apiKeyInput = initialKey,
            hasSavedApiKey = initialKey.isNotBlank()
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private var pendingWriteCount = 0
    private var latestRepoConfig: AppConfig? = null
    private var lastWriteJob: Job? = null
    private var testConnectionJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepo.configFlow.collect { repoConfig ->
                latestRepoConfig = repoConfig
                if (pendingWriteCount == 0) {
                    applyRepoConfig(repoConfig)
                }
            }
        }
        refreshLanguageModels()
    }

    fun refreshPermissions(status: PermissionStatus) {
        _uiState.update { it.copy(permissions = status) }
    }

    fun refreshLanguageModels() {
        viewModelScope.launch {
            val downloadedByLang = MlKitTranslationEngine.SUPPORTED_SOURCE_LANGUAGES.associateWith { lang ->
                try {
                    offlineTranslator.isModelDownloaded(lang)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    false
                }
            }
            _uiState.update { state ->
                val updatedStates = state.modelStates.map { existing ->
                    existing.copy(
                        downloaded = downloadedByLang[existing.langCode] ?: existing.downloaded
                    )
                }
                state.copy(modelStates = updatedStates)
            }
        }
    }

    fun toggleOcr(enabled: Boolean) {
        launchConfigWrite(
            optimisticTransform = { it.copy(imageOcrEnabled = enabled) },
            persist = { settingsRepo.setImageOcrEnabled(enabled) }
        )
    }

    fun downloadLanguageModel(langCode: String) {
        if (langCode !in MlKitTranslationEngine.SUPPORTED_SOURCE_LANGUAGES) return
        val currentlyBusy = _uiState.value.modelStates
            .firstOrNull { it.langCode == langCode }
            ?.isDownloading == true
        if (currentlyBusy) return

        updateModelItem(langCode) { it.copy(isDownloading = true) }
        _uiState.update { it.copy(modelStatusMessage = null) }

        viewModelScope.launch {
            try {
                offlineTranslator.downloadModel(langCode)
                val downloaded = offlineTranslator.isModelDownloaded(langCode)
                updateModelItem(langCode) {
                    it.copy(downloaded = downloaded, isDownloading = false)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                val downloaded = runCatching { offlineTranslator.isModelDownloaded(langCode) }
                    .getOrDefault(false)
                updateModelItem(langCode) {
                    it.copy(downloaded = downloaded, isDownloading = false)
                }
                _uiState.update {
                    it.copy(
                        modelStatusMessage = "Không thể tải gói ngôn ngữ ${languageLabelVi(langCode)}. Vui lòng kiểm tra kết nối mạng."
                    )
                }
            }
        }
    }

    fun deleteLanguageModel(langCode: String) {
        if (langCode !in MlKitTranslationEngine.SUPPORTED_SOURCE_LANGUAGES) return
        val currentlyBusy = _uiState.value.modelStates
            .firstOrNull { it.langCode == langCode }
            ?.isDownloading == true
        if (currentlyBusy) return

        updateModelItem(langCode) { it.copy(isDownloading = true) }
        _uiState.update { it.copy(modelStatusMessage = null) }

        viewModelScope.launch {
            try {
                offlineTranslator.deleteModel(langCode)
                val downloaded = offlineTranslator.isModelDownloaded(langCode)
                updateModelItem(langCode) {
                    it.copy(downloaded = downloaded, isDownloading = false)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                val downloaded = runCatching { offlineTranslator.isModelDownloaded(langCode) }
                    .getOrDefault(false)
                updateModelItem(langCode) {
                    it.copy(downloaded = downloaded, isDownloading = false)
                }
                _uiState.update {
                    it.copy(
                        modelStatusMessage = "Không thể xóa gói ngôn ngữ ${languageLabelVi(langCode)}."
                    )
                }
            }
        }
    }

    fun saveAiConfig(
        provider: AiProvider,
        baseUrl: String,
        model: String,
        style: TranslationStyle,
        apiKey: String
    ) {
        val trimmedUrl = baseUrl.trim()
        val trimmedModel = model.trim()
        val trimmedKey = apiKey.trim()

        if (trimmedKey.isNotEmpty()) {
            settingsRepo.saveApiKey(trimmedKey)
        } else {
            settingsRepo.clearApiKey()
        }

        _uiState.update {
            it.copy(
                apiKeyInput = trimmedKey,
                hasSavedApiKey = trimmedKey.isNotEmpty(),
                aiTestStatus = null,
                aiTestSucceeded = null,
                aiConfigSavedMessage = "Đã lưu cấu hình AI."
            )
        }

        launchConfigWrite(
            optimisticTransform = {
                it.copy(
                    aiProvider = provider,
                    aiBaseUrl = trimmedUrl,
                    aiModel = trimmedModel,
                    translationStyle = style
                )
            },
            persist = {
                settingsRepo.updateAiSettings(provider, trimmedUrl, trimmedModel, style)
            }
        )
    }

    fun testAiConnection() {
        testConnectionJob?.cancel()
        _uiState.update {
            it.copy(
                aiTestInProgress = true,
                aiTestStatus = null,
                aiTestSucceeded = null,
                aiConfigSavedMessage = null
            )
        }

        testConnectionJob = viewModelScope.launch {
            lastWriteJob?.join()
            val currentConfig = _uiState.value.config
            val apiKey = settingsRepo.getApiKey()
            val outcome = try {
                aiTranslator.testConnection(currentConfig, apiKey)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                AiTranslationOutcome.Error("Không thể kiểm tra kết nối AI. Vui lòng thử lại.")
            }

            when (outcome) {
                is AiTranslationOutcome.Success -> {
                    _uiState.update {
                        it.copy(
                            aiTestInProgress = false,
                            aiTestStatus = AI_TEST_SUCCESS_VI,
                            aiTestSucceeded = true
                        )
                    }
                }
                is AiTranslationOutcome.Error -> {
                    _uiState.update {
                        it.copy(
                            aiTestInProgress = false,
                            aiTestStatus = outcome.userMessageVi,
                            aiTestSucceeded = false
                        )
                    }
                }
            }
        }
    }

    fun toggleAllowedPackage(pkg: String) {
        val normalized = pkg.trim()
        if (normalized.isEmpty()) return

        val next = if (normalized in _uiState.value.config.allowedPackages) {
            _uiState.value.config.allowedPackages - normalized
        } else {
            _uiState.value.config.allowedPackages + normalized
        }
        launchConfigWrite(
            optimisticTransform = { it.copy(allowedPackages = next) },
            persist = { settingsRepo.setAllowedPackages(next) }
        )
    }

    fun addAllowedPackage(pkg: String): Boolean {
        val normalized = pkg.trim()
        if (!isValidPackageName(normalized)) return false
        if (normalized in _uiState.value.config.allowedPackages) return true

        val next = _uiState.value.config.allowedPackages + normalized
        launchConfigWrite(
            optimisticTransform = { it.copy(allowedPackages = next) },
            persist = { settingsRepo.setAllowedPackages(next) }
        )
        return true
    }

    fun updateOverlayAppearance(appearance: OverlayAppearance) {
        launchConfigWrite(
            optimisticTransform = { it.copy(overlayAppearance = appearance) },
            persist = { settingsRepo.updateOverlayAppearance(appearance) }
        )
    }

    fun updateScrollDebounceMs(ms: Long) {
        val clamped = ms.coerceIn(100L, 1000L)
        launchConfigWrite(
            optimisticTransform = { it.copy(scrollDebounceMs = clamped) },
            persist = { settingsRepo.setScrollDebounceMs(clamped) }
        )
    }

    fun clearSavedConfigFeedback() {
        _uiState.update { it.copy(aiConfigSavedMessage = null, modelStatusMessage = null) }
    }

    private fun applyRepoConfig(repoConfig: AppConfig) {
        val storedKey = runCatching { settingsRepo.getApiKey() }.getOrNull().orEmpty()
        _uiState.update {
            it.copy(
                config = repoConfig,
                apiKeyInput = storedKey,
                hasSavedApiKey = storedKey.isNotBlank(),
                hasLoadedInitialConfig = true
            )
        }
    }

    private fun launchConfigWrite(
        optimisticTransform: (AppConfig) -> AppConfig,
        persist: suspend () -> Unit
    ) {
        _uiState.update { it.copy(config = optimisticTransform(it.config)) }
        pendingWriteCount++
        val previousJob = lastWriteJob
        val job = viewModelScope.launch {
            previousJob?.join()
            try {
                persist()
            } finally {
                pendingWriteCount--
                if (pendingWriteCount == 0) {
                    latestRepoConfig?.let { applyRepoConfig(it) }
                }
            }
        }
        lastWriteJob = job
    }

    private fun updateModelItem(
        langCode: String,
        transform: (ModelDownloadState) -> ModelDownloadState
    ) {
        _uiState.update { state ->
            val nextList = state.modelStates.map { item ->
                if (item.langCode == langCode) transform(item) else item
            }
            state.copy(modelStates = nextList)
        }
    }

    private fun isValidPackageName(pkg: String): Boolean {
        return pkg.isNotEmpty() &&
            !pkg.any { it.isWhitespace() } &&
            PACKAGE_NAME_REGEX.matches(pkg)
    }

    class Factory(
        private val settingsRepo: SettingsRepository,
        private val offlineTranslator: OfflineTranslator,
        private val aiTranslator: AiTranslator
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(SettingsViewModel::class.java)) {
                "Unsupported ViewModel class: ${modelClass.name}"
            }
            return SettingsViewModel(settingsRepo, offlineTranslator, aiTranslator) as T
        }
    }

    companion object {
        const val AI_TEST_SUCCESS_VI = "Kết nối AI thành công!"

        val PRESET_SOCIAL_APPS: List<SocialAppPreset> = listOf(
            SocialAppPreset("com.twitter.android", "X (Twitter)"),
            SocialAppPreset("com.instagram.barcelona", "Threads"),
            SocialAppPreset("com.reddit.frontpage", "Reddit"),
            SocialAppPreset("com.sina.weibo", "Weibo"),
            SocialAppPreset("com.xingin.xhs", "Xiaohongshu (RED)"),
            SocialAppPreset("org.telegram.messenger", "Telegram")
        )

        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        fun languageLabelVi(langCode: String): String = when (langCode) {
            "zh" -> "Tiếng Trung (zh)"
            "en" -> "Tiếng Anh (en)"
            "ja" -> "Tiếng Nhật (ja)"
            "ko" -> "Tiếng Hàn (ko)"
            else -> langCode.uppercase()
        }
    }
}
