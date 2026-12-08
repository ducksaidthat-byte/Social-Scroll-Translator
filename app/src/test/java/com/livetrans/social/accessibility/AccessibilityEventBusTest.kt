package com.livetrans.social.accessibility

import com.livetrans.social.model.RectBounds
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityEventBusTest {

    private val addedListeners = mutableListOf<AccessibilityEventBus.EventListener>()

    @After
    fun tearDown() {
        addedListeners.forEach { AccessibilityEventBus.removeListener(it) }
        addedListeners.clear()
    }

    @Test
    fun `attachService and detachService update connection state safely`() {
        val serviceA = SocialAccessibilityService()
        val serviceB = SocialAccessibilityService()

        AccessibilityEventBus.attachService(serviceA)
        assertTrue(AccessibilityEventBus.isServiceConnected.value)

        // Detaching an older instance must not clear a newer attached instance
        AccessibilityEventBus.attachService(serviceB)
        AccessibilityEventBus.detachService(serviceA)
        assertTrue(AccessibilityEventBus.isServiceConnected.value)

        AccessibilityEventBus.detachService(serviceB)
        assertFalse(AccessibilityEventBus.isServiceConnected.value)
        assertNull(AccessibilityEventBus.captureActiveWindow())
    }

    @Test
    fun `dispatchEvent notifies registered listeners and skips removed ones`() {
        val received = mutableListOf<Triple<Boolean, String, Int>>()
        val listener = AccessibilityEventBus.EventListener { isScroll, pkg, nodesProvider, _ ->
            received.add(Triple(isScroll, pkg, nodesProvider().size))
        }
        addedListeners.add(listener)
        AccessibilityEventBus.addListener(listener)

        val nodes = listOf(
            NodeSnapshot("今天北京下雨了", RectBounds(0, 200, 800, 300), "TextView", null, true)
        )
        AccessibilityEventBus.dispatchEvent(
            isScroll = true,
            packageName = "com.twitter.android",
            nodesProvider = { nodes },
            insets = ScreenInsets(1080, 2400, 90, 140)
        )

        assertEquals(listOf(Triple(true, "com.twitter.android", 1)), received)

        AccessibilityEventBus.removeListener(listener)
        assertFalse(AccessibilityEventBus.hasListeners())
    }

    @Test
    fun `shouldIgnorePackage ignores self package events and accepts external packages`() {
        assertTrue(SocialAccessibilityService.shouldIgnorePackage("com.livetrans.social", "com.livetrans.social"))
        assertFalse(SocialAccessibilityService.shouldIgnorePackage("com.twitter.android", "com.livetrans.social"))
        assertFalse(SocialAccessibilityService.shouldIgnorePackage("", "com.livetrans.social"))
    }

    @Test
    fun `doesRootPackageMatch rejects null blank or switched packages during debounce`() {
        assertTrue(SocialAccessibilityService.doesRootPackageMatch("com.twitter.android", "com.twitter.android"))
        assertFalse(SocialAccessibilityService.doesRootPackageMatch("com.android.settings", "com.twitter.android"))
        assertFalse(SocialAccessibilityService.doesRootPackageMatch(null, "com.twitter.android"))
        assertFalse(SocialAccessibilityService.doesRootPackageMatch("   ", "com.twitter.android"))
    }
}
