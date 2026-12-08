package com.livetrans.social

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import com.livetrans.social.accessibility.AccessibilityEventBus
import com.livetrans.social.accessibility.SocialAccessibilityService
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine
import com.livetrans.social.ocr.ScreenCaptureBridge
import com.livetrans.social.ocr.ScreenCaptureForegroundService
import com.livetrans.social.overlay.OverlayWindowManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LiveTransApp::class)
class AndroidComponentFixesTest {

    private val registeredListeners = mutableListOf<AccessibilityEventBus.EventListener>()

    @After
    fun tearDown() {
        registeredListeners.forEach { AccessibilityEventBus.removeListener(it) }
        registeredListeners.clear()
        ScreenCaptureBridge.setOnDisableOcrToggle(null)
    }

    @Test
    fun `OverlayWindowManager invokes onPopupDismissed only on user dismiss and copies translated text to ClipboardManager`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var dismissedCount = 0
        val manager = OverlayWindowManager(
            context = context,
            onChipAiClick = {},
            onChipToggleOriginal = {},
            onChipExpandClick = {},
            onPopupDismissed = { dismissedCount++ }
        )

        val block = TranslatedBlock(
            block = ScreenTextBlock(
                id = "b1",
                text = "今天天气真好",
                bounds = RectBounds(50, 200, 900, 350),
                source = TextSource.ACCESSIBILITY_POST,
                packageName = "com.twitter.android"
            ),
            sourceLang = "zh",
            translatedText = "Hôm nay thời tiết thật đẹp",
            slangNote = null,
            engine = TranslationEngine.ML_KIT_OFFLINE
        )

        // Programmatic dismiss must NOT trigger user dismissal callback
        manager.showDetailPopup(block, isLoadingAi = true, errorMessage = null)
        manager.dismissDetailPopup()
        assertEquals(0, dismissedCount)

        // User dismiss (Back key / Đóng / scrim) triggers onPopupDismissed
        manager.showDetailPopup(block, isLoadingAi = true, errorMessage = null)
        manager.triggerPopupBackDismissForTest()
        assertEquals(1, dismissedCount)

        // Copy button handler copies translatedText and shows confirmation toast
        manager.copyTranslatedText(block.translatedText)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val copiedText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals("Hôm nay thời tiết thật đẹp", copiedText)
        assertTrue(ShadowToast.getTextOfLatestToast()?.contains("Đã sao chép") == true)

        manager.destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `LiveTransApp syncs _isBubbleShowing on permission failure and resets bubble and live state on revocation`() {
        val app = ApplicationProvider.getApplicationContext<LiveTransApp>()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Without overlay permission, showFloatingBubble returns false and keeps _isBubbleShowing false
        assertFalse(app.showFloatingBubble())
        assertFalse(app.isBubbleShowing.value)

        // Set live active and verify syncWithPermissions resets live + bubble when permissions are revoked
        app.liveSession.setLiveActive(true)
        assertTrue(app.liveSession.isLiveActive.value)

        // Accessibility revoked while overlay still granted -> turns off liveSession
        app.syncWithPermissions(overlayEnabled = true, accessibilityEnabled = false)
        assertFalse(app.liveSession.isLiveActive.value)

        // Overlay revoked -> hides bubble and turns off liveSession
        app.liveSession.setLiveActive(true)
        app.syncWithPermissions(overlayEnabled = false, accessibilityEnabled = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(app.isBubbleShowing.value)
        assertFalse(app.liveSession.isLiveActive.value)
    }

    @Test
    fun `SocialAccessibilityService ignores self-package events and drops stale nodes on cross-app race`() {
        var fakeRootPackage = "com.twitter.android"
        val service = Robolectric.buildService(SocialAccessibilityService::class.java).create().get()
        service.rootNodeProviderForTest = {
            @Suppress("DEPRECATION")
            AccessibilityNodeInfo().apply {
                packageName = fakeRootPackage
                text = "今天天气真好"
                setBoundsInScreen(Rect(50, 200, 950, 400))
                isVisibleToUser = true
            }
        }

        val received = mutableListOf<Pair<String, () -> List<com.livetrans.social.accessibility.NodeSnapshot>>>()
        val listener = AccessibilityEventBus.EventListener { _, pkg, nodesProvider, _ ->
            received.add(pkg to nodesProvider)
        }
        registeredListeners.add(listener)
        AccessibilityEventBus.addListener(listener)

        // Self-package event from com.livetrans.social is ignored completely
        @Suppress("DEPRECATION")
        val selfEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
            packageName = "com.livetrans.social"
        }
        service.onAccessibilityEvent(selfEvent)
        assertTrue(received.isEmpty())

        // Event with null packageName falling back to self-package root is also ignored
        fakeRootPackage = "com.livetrans.social"
        @Suppress("DEPRECATION")
        val nullPkgSelfEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        service.onAccessibilityEvent(nullPkgSelfEvent)
        assertTrue(received.isEmpty())

        // External package event is dispatched and collects nodes while active window matches
        fakeRootPackage = "com.twitter.android"
        @Suppress("DEPRECATION")
        val xEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
            packageName = "com.twitter.android"
        }
        service.onAccessibilityEvent(xEvent)
        assertEquals(1, received.size)
        assertEquals("com.twitter.android", received[0].first)
        assertEquals(1, received[0].second().size)

        // Simulate cross-app switch during 300ms debounce before nodesProvider executes -> returns empty
        fakeRootPackage = "com.android.settings"
        assertTrue(received[0].second().isEmpty())
    }

    @Test
    fun `ScreenCaptureForegroundService catches SecurityException on MediaProjection start and revokes OCR cleanly`() = runBlocking {
        var ocrDisabled = false
        ScreenCaptureBridge.setOnDisableOcrToggle { ocrDisabled = true }
        ScreenCaptureBridge.controller.onPermissionGranted()
        assertTrue(ScreenCaptureBridge.isCapturing.value)

        val service = Robolectric.buildService(ScreenCaptureForegroundService::class.java).create().get()
        service.startCaptureFromConsent(
            resultCode = Activity.RESULT_OK,
            resultData = Intent(),
            projectionProvider = { _, _ -> throw SecurityException("MediaProjection token revoked") }
        )

        // Allow bridgeScope.launch { onProjectionRevoked() } to complete
        repeat(30) {
            if (!ScreenCaptureBridge.isCapturing.value && ocrDisabled) return@repeat
            delay(20)
        }

        assertFalse(ScreenCaptureBridge.isCapturing.value)
        assertTrue(ocrDisabled)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }
}
