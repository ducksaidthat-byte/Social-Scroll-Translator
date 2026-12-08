package com.livetrans.social

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.livetrans.social.accessibility.AccessibilityEventBus
import com.livetrans.social.ocr.ScreenCaptureBridge
import com.livetrans.social.ui.settings.SettingsScreen
import com.livetrans.social.ui.settings.SettingsViewModel
import com.livetrans.social.ui.setup.SetupChecklistScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val app: LiveTransApp
        get() = application as LiveTransApp

    private val settingsViewModel: SettingsViewModel by viewModels {
        SettingsViewModel.Factory(
            settingsRepo = app.settingsRepository,
            offlineTranslator = app.offlineTranslator,
            aiTranslator = app.aiTranslator
        )
    }

    private var returnToCallerAfterConsent = false
    private val openSetupRequested = mutableStateOf(false)

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val shouldReturn = returnToCallerAfterConsent
        returnToCallerAfterConsent = false

        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenCaptureBridge.startCapture(this, result.resultCode, data)
            settingsViewModel.toggleOcr(true)
            Toast.makeText(this, "Đã bật dịch chữ trong ảnh (OCR).", Toast.LENGTH_SHORT).show()
        } else {
            lifecycleScope.launch {
                ScreenCaptureBridge.onPermissionDenied()
            }
            settingsViewModel.toggleOcr(false)
            Toast.makeText(
                this,
                "Chưa cấp quyền quay màn hình. Dịch chữ trong ảnh vẫn tắt.",
                Toast.LENGTH_SHORT
            ).show()
        }

        if (shouldReturn) {
            moveTaskToBack(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        returnToCallerAfterConsent = savedInstanceState?.getBoolean(KEY_RETURN_AFTER_CONSENT, false) ?: false

        settingsViewModel.refreshPermissions(app.checkPermissionStatus())
        if (shouldHandleInitialIntent(savedInstanceState != null, intent?.flags ?: 0)) {
            handleIncomingIntent(intent)
        }

        lifecycleScope.launch {
            AccessibilityEventBus.isServiceConnected.collect {
                settingsViewModel.refreshPermissions(app.checkPermissionStatus())
            }
        }

        setContent {
            LiveTransTheme {
                val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
                val isBubbleShowing by app.isBubbleShowing.collectAsStateWithLifecycle()
                val isLiveActive by app.liveSession.isLiveActive.collectAsStateWithLifecycle()
                val isOcrCapturing by ScreenCaptureBridge.isCapturing.collectAsStateWithLifecycle()

                var showSetupScreen by rememberSaveable {
                    mutableStateOf(!app.checkPermissionStatus().readyForTextMode)
                }

                LaunchedEffect(openSetupRequested.value) {
                    if (openSetupRequested.value) {
                        openSetupRequested.value = false
                        showSetupScreen = true
                    }
                }

                LaunchedEffect(uiState.permissions.readyForTextMode) {
                    settingsViewModel.refreshLanguageModels()
                }

                if (showSetupScreen) {
                    SetupChecklistScreen(
                        permissions = uiState.permissions,
                        onOpenAccessibilitySettings = { openAccessibilitySettings() },
                        onOpenOverlaySettings = { openOverlaySettings() },
                        onRefreshPermissions = {
                            settingsViewModel.refreshPermissions(app.checkPermissionStatus())
                        },
                        onContinueToSettings = { showSetupScreen = false }
                    )
                } else {
                    SettingsScreen(
                        uiState = uiState,
                        isBubbleShowing = isBubbleShowing,
                        isLiveActive = isLiveActive,
                        isOcrCapturing = isOcrCapturing,
                        onToggleBubble = {
                            if (isBubbleShowing) {
                                app.hideFloatingBubble()
                            } else {
                                val permissions = app.checkPermissionStatus()
                                settingsViewModel.refreshPermissions(permissions)
                                if (!permissions.readyForTextMode) {
                                    Toast.makeText(
                                        this,
                                        "Vui lòng cấp đủ Accessibility Service và quyền Vẽ đè ứng dụng khác.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    showSetupScreen = true
                                } else if (app.showFloatingBubble()) {
                                    Toast.makeText(
                                        this,
                                        "Đã bật bong bóng nổi. Chạm bong bóng để bật/tắt dịch live.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        onToggleLive = {
                            app.toggleLiveTranslation()
                            settingsViewModel.refreshPermissions(app.checkPermissionStatus())
                        },
                        onOpenSetupChecklist = {
                            settingsViewModel.refreshPermissions(app.checkPermissionStatus())
                            showSetupScreen = true
                        },
                        onOcrToggleRequested = { enabled ->
                            if (enabled) {
                                returnToCallerAfterConsent = false
                                launchMediaProjectionConsent()
                            } else {
                                ScreenCaptureBridge.stopCapture(this)
                                settingsViewModel.toggleOcr(false)
                            }
                        },
                        onDownloadLanguageModel = { langCode ->
                            settingsViewModel.downloadLanguageModel(langCode)
                        },
                        onDeleteLanguageModel = { langCode ->
                            settingsViewModel.deleteLanguageModel(langCode)
                        },
                        onToggleAllowedPackage = { pkg ->
                            settingsViewModel.toggleAllowedPackage(pkg)
                        },
                        onAddAllowedPackage = { pkg ->
                            settingsViewModel.addAllowedPackage(pkg)
                        },
                        onSaveAiConfig = { provider, baseUrl, model, style, apiKey ->
                            settingsViewModel.saveAiConfig(provider, baseUrl, model, style, apiKey)
                        },
                        onTestAiConnection = {
                            settingsViewModel.testAiConnection()
                        },
                        onUpdateOverlayAppearance = { appearance ->
                            settingsViewModel.updateOverlayAppearance(appearance)
                        },
                        onUpdateScrollDebounceMs = { ms ->
                            settingsViewModel.updateScrollDebounceMs(ms)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.onSettingsActivityForegrounded()
        val permissions = app.checkPermissionStatus()
        app.syncWithPermissions(
            overlayEnabled = permissions.overlayEnabled,
            accessibilityEnabled = permissions.accessibilityEnabled
        )
        settingsViewModel.refreshPermissions(permissions)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_RETURN_AFTER_CONSENT, returnToCallerAfterConsent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        var mutated = false
        if (intent.getBooleanExtra(EXTRA_REQUIRE_SETUP, false)) {
            intent.removeExtra(EXTRA_REQUIRE_SETUP)
            mutated = true
            openSetupRequested.value = true
        }
        val requestOcr = intent.getBooleanExtra(EXTRA_REQUEST_OCR_CONSENT, false)
        if (!requestOcr) {
            if (mutated) setIntent(intent)
            return
        }

        val returnAfter = intent.getBooleanExtra(EXTRA_RETURN_AFTER_CONSENT, false)
        intent.removeExtra(EXTRA_REQUEST_OCR_CONSENT)
        intent.removeExtra(EXTRA_RETURN_AFTER_CONSENT)
        setIntent(intent)

        returnToCallerAfterConsent = returnAfter
        launchMediaProjectionConsent()
    }

    private fun launchMediaProjectionConsent() {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        if (projectionManager == null) {
            lifecycleScope.launch {
                ScreenCaptureBridge.onPermissionDenied()
            }
            settingsViewModel.toggleOcr(false)
            Toast.makeText(
                this,
                "Thiết bị không hỗ trợ MediaProjection.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Không thể mở Cài đặt Accessibility.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlaySettings() {
        val packageSpecific = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        val launched = runCatching {
            startActivity(packageSpecific)
            true
        }.getOrDefault(false)

        if (!launched) {
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }.onFailure {
                Toast.makeText(this, "Không thể mở Cài đặt Vẽ đè ứng dụng.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        const val EXTRA_REQUEST_OCR_CONSENT = "com.livetrans.social.extra.REQUEST_OCR_CONSENT"
        const val EXTRA_RETURN_AFTER_CONSENT = "com.livetrans.social.extra.RETURN_AFTER_CONSENT"
        const val EXTRA_REQUIRE_SETUP = "com.livetrans.social.extra.REQUIRE_SETUP"
        private const val KEY_RETURN_AFTER_CONSENT = "key_return_after_consent"

        fun shouldHandleInitialIntent(
            savedInstanceStatePresent: Boolean,
            intentFlags: Int
        ): Boolean {
            return !savedInstanceStatePresent &&
                (intentFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        }

        fun createOcrConsentIntent(
            context: Context,
            returnAfterConsent: Boolean = false
        ): Intent {
            return Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_REQUEST_OCR_CONSENT, true)
                putExtra(EXTRA_RETURN_AFTER_CONSENT, returnAfterConsent)
            }
        }
    }
}

@Composable
private fun LiveTransTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
