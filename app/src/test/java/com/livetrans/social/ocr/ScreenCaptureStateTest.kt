package com.livetrans.social.ocr

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `SerializedImageReaderGate serializes concurrent captureFrame calls and never races acquire with close`() = runBlocking {
        class FakeReader {
            @Volatile var closed = false
            @Volatile var listener: ((FakeReader) -> Unit)? = null
            @Volatile var availableFrame: String? = null
            val activeAcquireCalls = AtomicInteger(0)
            val raceViolations = AtomicInteger(0)
        }

        val gate = SerializedImageReaderGate<FakeReader, String>()
        val reader = FakeReader()
        gate.attach(reader)

        val listenerSetCount = AtomicInteger(0)
        val firstCaptureWaiting = CompletableDeferred<Unit>()
        val secondCaptureWaiting = CompletableDeferred<Unit>()
        val secondCaptureQueued = AtomicBoolean(false)

        val firstJob = async(Dispatchers.Default) {
            gate.captureFrame(
                timeoutMs = 1_000L,
                acquireBitmap = { r ->
                    if (r.closed) {
                        r.raceViolations.incrementAndGet()
                        null
                    } else {
                        val frame = r.availableFrame
                        r.availableFrame = null
                        frame
                    }
                },
                setListener = { r, cb ->
                    if (cb != null) {
                        listenerSetCount.incrementAndGet()
                        firstCaptureWaiting.complete(Unit)
                    }
                    r.listener = cb
                },
                recycleBitmap = {}
            )
        }

        withTimeout(1_000L) { firstCaptureWaiting.await() }

        // Second concurrent capture must wait behind Mutex without overwriting the first listener
        val secondJob = async(Dispatchers.Default) {
            secondCaptureQueued.set(true)
            gate.captureFrame(
                timeoutMs = 1_000L,
                acquireBitmap = { r ->
                    if (r.closed) {
                        r.raceViolations.incrementAndGet()
                        null
                    } else {
                        val frame = r.availableFrame
                        r.availableFrame = null
                        frame
                    }
                },
                setListener = { r, cb ->
                    if (cb != null) {
                        listenerSetCount.incrementAndGet()
                        secondCaptureWaiting.complete(Unit)
                    }
                    r.listener = cb
                },
                recycleBitmap = {}
            )
        }

        delay(40)
        assertTrue(secondCaptureQueued.get())
        assertEquals(1, listenerSetCount.get())

        // Deliver frame 1 -> firstJob gets "frame-1", then secondJob enters Mutex and waits for frame 2
        reader.availableFrame = "frame-1"
        reader.listener?.invoke(reader)
        assertEquals("frame-1", firstJob.await())

        withTimeout(1_000L) { secondCaptureWaiting.await() }
        reader.availableFrame = "frame-2"
        reader.listener?.invoke(reader)
        assertEquals("frame-2", secondJob.await())

        // Start a 3rd waiting capture, then closeActive -> wakes up immediately with null without touching closed reader
        val thirdWaiting = CompletableDeferred<Unit>()
        val thirdJob = async(Dispatchers.Default) {
            gate.captureFrame(
                timeoutMs = 5_000L,
                acquireBitmap = { r ->
                    if (r.closed) r.raceViolations.incrementAndGet()
                    null
                },
                setListener = { r, cb ->
                    if (cb != null) thirdWaiting.complete(Unit)
                    r.listener = cb
                },
                recycleBitmap = {}
            )
        }
        withTimeout(1_000L) { thirdWaiting.await() }
        gate.closeActive { r ->
            r.closed = true
            r.listener = null
        }
        assertNull(thirdJob.await())
        assertEquals(0, reader.raceViolations.get())

        // Concurrent stress check: rapid acquire + closeActive across threads must never overlap
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(50) {
                val stressReader = FakeReader()
                gate.attach(stressReader)
                val acquireFuture = executor.submit {
                    runBlocking {
                        gate.captureFrame(
                            timeoutMs = 30L,
                            acquireBitmap = { r ->
                                val concurrent = r.activeAcquireCalls.incrementAndGet()
                                if (r.closed || concurrent != 1) {
                                    r.raceViolations.incrementAndGet()
                                }
                                try {
                                    null
                                } finally {
                                    r.activeAcquireCalls.decrementAndGet()
                                }
                            },
                            setListener = { r, cb -> r.listener = cb },
                            recycleBitmap = {}
                        )
                    }
                }
                val closeFuture = executor.submit {
                    gate.closeActive { r ->
                        if (r.activeAcquireCalls.get() > 0) {
                            r.raceViolations.incrementAndGet()
                        }
                        r.closed = true
                        r.listener = null
                    }
                }
                acquireFuture.get(1, TimeUnit.SECONDS)
                closeFuture.get(1, TimeUnit.SECONDS)
                assertEquals(0, stressReader.raceViolations.get())
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
