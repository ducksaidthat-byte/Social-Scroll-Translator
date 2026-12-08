package com.livetrans.social

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import com.livetrans.social.accessibility.AccessibilityEventBus
import com.livetrans.social.accessibility.PostTextFilter
import com.livetrans.social.accessibility.ScrollDebounceController
import com.livetrans.social.accessibility.SocialAccessibilityService
import com.livetrans.social.data.AndroidKeystoreSecretStore
import com.livetrans.social.data.SettingsRepository
import com.livetrans.social.data.settingsDataStore
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.ocr.MlKitChineseOcrEngine
import com.livetrans.social.ocr.OcrRegionDeduplicator
import com.livetrans.social.ocr.ScreenCaptureBridge
import com.livetrans.social.overlay.FloatingBubbleController
import com.livetrans.social.overlay.OverlayWindowManager
import com.livetrans.social.session.LiveTranslationSession
import com.livetrans.social.translation.AiTranslationClient
import com.livetrans.social.translation.MlKitTranslationEngine
import com.livetrans.social.translation.TranslationCache
import com.livetrans.social.translation.TranslationCoordinator
import com.livetrans.social.ui.settings.PermissionStatus
import com.livetrans.social.ui.tile.LiveTransTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LiveTransApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var offlineTranslator: MlKitTranslationEngine
        private set
    lateinit var aiTranslator: AiTranslationClient
        private set
    lateinit var translationCache: TranslationCache
        private set
    lateinit var translationCoordinator: TranslationCoordinator
        private set
    lateinit var ocrEngine: MlKitChineseOcrEngine
        private set
    lateinit var overlayWindowManager: OverlayWindowManager
        private set
    lateinit var floatingBubbleController: FloatingBubbleController
        private set
    lateinit var liveSession: LiveTranslationSession
        private set

    @Volatile
    private var latestConfig: AppConfig = AppConfig()

    private val _isBubbleShowing = MutableStateFlow(false)
    val isBubbleShowing: StateFlow<Boolean> = _isBubbleShowing.asStateFlow()

    private val accessibilityListener = AccessibilityEventBus.EventListener { isScroll, packageName, nodesProvider, insets ->
        liveSession.onAccessibilityScrollOrChange(isScroll, packageName, nodesProvider, insets)
    }

    override fun onCreate() {
        super.onCreate()

        settingsRepository = SettingsRepository(
            dataStore = settingsDataStore,
            secretKeyStore = AndroidKeystoreSecretStore(this)
        )

        // Task 5 deferred wiring: ensure MediaProjection denial or runtime revocation always resets OCR toggle.
        ScreenCaptureBridge.setOnDisableOcrToggle {
            settingsRepository.setImageOcrEnabled(false)
        }
        // MediaProjection never survives OS process restart; synchronize persisted toggle with runtime reality.
        appScope.launch {
            if (!ScreenCaptureBridge.isCapturing.value) {
                settingsRepository.setImageOcrEnabled(false)
            }
        }

        offlineTranslator = MlKitTranslationEngine()
        aiTranslator = AiTranslationClient()
        translationCache = TranslationCache(maxEntries = DEFAULT_CACHE_CAPACITY)
        translationCoordinator = TranslationCoordinator(
            offline = offlineTranslator,
            ai = aiTranslator,
            cache = translationCache
        )
        ocrEngine = MlKitChineseOcrEngine()

        overlayWindowManager = OverlayWindowManager(
            context = this,
            onChipAiClick = { block -> liveSession.onRequestAiRetranslate(block) },
            onChipToggleOriginal = { blockId -> liveSession.onToggleOriginal(blockId) },
            onChipExpandClick = { block ->
                overlayWindowManager.showDetailPopup(block, isLoadingAi = false, errorMessage = null)
            },
            onPopupDismissed = { liveSession.onDetailPopupDismissed() }
        )

        liveSession = LiveTranslationSession(
            scope = appScope,
            configFlow = settingsRepository.configFlow,
            getApiKey = { settingsRepository.getApiKey() },
            postTextFilter = PostTextFilter(),
            scrollDebouncer = ScrollDebounceController(appScope) { latestConfig.scrollDebounceMs },
            ocrDeduplicator = OcrRegionDeduplicator(),
            coordinator = translationCoordinator,
            overlaySink = overlayWindowManager,
            captureOcrBlocks = { packageName -> captureOcrBlocks(packageName) }
        )

        floatingBubbleController = FloatingBubbleController(
            context = this,
            onToggleLive = { toggleLiveTranslation() },
            onToggleOcr = { toggleOcrFromBubble() },
            onOneShotAiScreen = { liveSession.onRequestOneShotScreenAi() },
            onOpenSettings = { openSettingsActivity() }
        )

        AccessibilityEventBus.addListener(accessibilityListener)

        appScope.launch {
            combine(
                liveSession.isLiveActive,
                settingsRepository.configFlow,
                ScreenCaptureBridge.isCapturing
            ) { isLive, config, isCapturing ->
                Triple(isLive, config, config.imageOcrEnabled && isCapturing)
            }.collect { (isLive, config, isOcrActive) ->
                latestConfig = config
                withContext(Dispatchers.Main.immediate) {
                    floatingBubbleController.updateState(isLive, isOcrActive)
                }
                LiveTransTileService.requestTileRefresh(this@LiveTransApp)
            }
        }
    }

    fun checkPermissionStatus(): PermissionStatus {
        val accessibilityEnabled = AccessibilityEventBus.isServiceConnected.value ||
            isAccessibilityServiceEnabledInSystem()
        val overlayEnabled = runCatching { Settings.canDrawOverlays(this) }.getOrDefault(false)
        return PermissionStatus(
            accessibilityEnabled = accessibilityEnabled,
            overlayEnabled = overlayEnabled
        )
    }

    fun showFloatingBubble(): Boolean {
        val status = checkPermissionStatus()
        if (!status.overlayEnabled) {
            _isBubbleShowing.value = false
            return false
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            floatingBubbleController.show()
            val attached = floatingBubbleController.isShowing
            _isBubbleShowing.value = attached
            attached
        } else {
            runOnMain {
                floatingBubbleController.show()
                _isBubbleShowing.value = floatingBubbleController.isShowing
            }
            floatingBubbleController.isShowing
        }
    }

    fun hideFloatingBubble() {
        liveSession.setLiveActive(false)
        runOnMain {
            floatingBubbleController.hide()
            _isBubbleShowing.value = false
        }
        LiveTransTileService.requestTileRefresh(this)
    }

    fun onSettingsActivityForegrounded() {
        liveSession.onSettingsActivityForegrounded()
    }

    fun syncWithPermissions(overlayEnabled: Boolean, accessibilityEnabled: Boolean) {
        if (!overlayEnabled) {
            hideFloatingBubble()
            return
        }
        _isBubbleShowing.value = floatingBubbleController.isShowing
        if (!accessibilityEnabled && liveSession.isLiveActive.value) {
            liveSession.setLiveActive(false)
            LiveTransTileService.requestTileRefresh(this)
        }
    }

    fun toggleLiveTranslation() {
        if (liveSession.isLiveActive.value) {
            liveSession.setLiveActive(false)
            LiveTransTileService.requestTileRefresh(this)
            return
        }

        val status = checkPermissionStatus()
        if (!status.readyForTextMode) {
            showToast("Vui lòng bật Accessibility Service và quyền Vẽ đè ứng dụng khác.")
            openSettingsActivity()
            return
        }

        if (!showFloatingBubble()) {
            showToast("Không thể hiển thị bong bóng nổi. Vui lòng kiểm tra quyền Vẽ đè ứng dụng khác.")
            return
        }
        liveSession.setLiveActive(true)
        LiveTransTileService.requestTileRefresh(this)

        appScope.launch {
            val capture = AccessibilityEventBus.captureActiveWindow() ?: return@launch
            liveSession.onAccessibilityScrollOrChange(
                isScroll = false,
                packageName = capture.packageName,
                nodesProvider = { capture.nodes },
                insets = capture.insets
            )
        }
    }

    fun toggleOcrFromBubble() {
        val currentlyEnabled = latestConfig.imageOcrEnabled || ScreenCaptureBridge.isCapturing.value
        if (currentlyEnabled) {
            ScreenCaptureBridge.stopCapture(this)
            appScope.launch {
                settingsRepository.setImageOcrEnabled(false)
            }
            showToast("Đã tắt dịch chữ trong ảnh (OCR).")
        } else {
            val intent = MainActivity.createOcrConsentIntent(
                context = this,
                returnAfterConsent = true
            )
            startActivity(intent)
        }
    }

    fun openSettingsActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private suspend fun captureOcrBlocks(packageName: String): List<ScreenTextBlock> {
        if (!ScreenCaptureBridge.isCapturing.value) {
            return emptyList()
        }
        val bitmap = ScreenCaptureBridge.captureCurrentFrame() ?: return emptyList()
        return try {
            withContext(Dispatchers.Default) {
                ocrEngine.recognizeBitmap(bitmap, packageName)
            }
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun isAccessibilityServiceEnabledInSystem(): Boolean {
        val expectedComponent = ComponentName(this, SocialAccessibilityService::class.java)
        val manager = getSystemService(AccessibilityManager::class.java)
        val enabledList = runCatching {
            manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        }.getOrNull().orEmpty()

        val matchedInManager = enabledList.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == packageName &&
                serviceInfo.name == SocialAccessibilityService::class.java.name
        }
        if (matchedInManager) return true

        val enabledSetting = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        if (enabledSetting.isBlank()) return false

        val fullName = expectedComponent.flattenToString()
        val shortName = expectedComponent.flattenToShortString()
        return enabledSetting.split(':').any { entry ->
            entry.equals(fullName, ignoreCase = true) || entry.equals(shortName, ignoreCase = true)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun showToast(message: String) {
        runOnMain {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        const val DEFAULT_CACHE_CAPACITY = 300
    }
}
