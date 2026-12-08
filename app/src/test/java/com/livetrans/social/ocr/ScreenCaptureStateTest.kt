package com.livetrans.social.ocr

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCaptureStateTest {

    @Test
    fun `revoking MediaProjection resets OCR toggle to OFF and releases hardware`() = runTest {
        var toggleDisabled = false
        var released = false
        val controller = ScreenCaptureStateController(
            onDisableOcrToggle = { toggleDisabled = true },
            onReleaseHardware = { released = true }
        )
        controller.onPermissionGranted()
        assertTrue(controller.isCapturing.value)

        controller.onProjectionRevoked()
        assertFalse(controller.isCapturing.value)
        assertTrue(toggleDisabled)
        assertTrue(released)
    }

    @Test
    fun `denying MediaProjection permission keeps capturing false and disables OCR toggle`() = runTest {
        var toggleDisableCount = 0
        var releaseCount = 0
        val controller = ScreenCaptureStateController(
            onDisableOcrToggle = { toggleDisableCount++ },
            onReleaseHardware = { releaseCount++ }
        )
        assertFalse(controller.isCapturing.value)

        controller.onPermissionDenied()

        assertFalse(controller.isCapturing.value)
        assertEquals(1, toggleDisableCount)
        assertEquals(1, releaseCount)
    }

    @Test
    fun `ScreenCaptureBridge resets state and invokes toggle handler on permission denial and revocation`() = runTest {
        var toggleDisabled = false
        ScreenCaptureBridge.setOnDisableOcrToggle { toggleDisabled = true }
        try {
            ScreenCaptureBridge.controller.onPermissionGranted()
            assertTrue(ScreenCaptureBridge.isCapturing.value)

            ScreenCaptureBridge.controller.onProjectionRevoked()
            assertFalse(ScreenCaptureBridge.isCapturing.value)
            assertTrue(toggleDisabled)

            toggleDisabled = false
            ScreenCaptureBridge.onPermissionDenied()
            assertFalse(ScreenCaptureBridge.isCapturing.value)
            assertTrue(toggleDisabled)
        } finally {
            ScreenCaptureBridge.setOnDisableOcrToggle(null)
        }
    }
}
