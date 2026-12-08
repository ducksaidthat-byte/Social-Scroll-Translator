package com.livetrans.social.accessibility

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrollDebounceControllerTest {

    @Test
    fun `rapid scrolls emit HideOverlays immediately and fire CaptureReady once after settle`() = runTest {
        val controller = ScrollDebounceController(this) { 300L }
        val emitted = mutableListOf<ScrollSignal>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { controller.signals.toList(emitted) }

        controller.onScrollOrContentChange(isScrollEvent = true)
        advanceTimeBy(150)
        controller.onScrollOrContentChange(isScrollEvent = true)
        advanceTimeBy(299)
        assertTrue(emitted.none { it is ScrollSignal.CaptureReady })

        advanceTimeBy(2)
        assertTrue(emitted.first() is ScrollSignal.HideOverlays)
        assertEquals(1, emitted.count { it is ScrollSignal.CaptureReady })
        val capture = emitted.last() as ScrollSignal.CaptureReady
        assertEquals(controller.currentGeneration, capture.generationId)
        assertEquals(2L, controller.currentGeneration)
        job.cancel()
    }

    @Test
    fun `content change without scroll does not emit HideOverlays and emits CaptureReady`() = runTest {
        val controller = ScrollDebounceController(this) { 200L }
        val emitted = mutableListOf<ScrollSignal>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { controller.signals.toList(emitted) }

        controller.onScrollOrContentChange(isScrollEvent = false)
        advanceTimeBy(199)
        assertTrue(emitted.isEmpty())

        advanceTimeBy(2)
        assertEquals(listOf(ScrollSignal.CaptureReady(1L)), emitted)
        job.cancel()
    }

    @Test
    fun `cancelPending prevents CaptureReady from firing`() = runTest {
        val controller = ScrollDebounceController(this) { 300L }
        val emitted = mutableListOf<ScrollSignal>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { controller.signals.toList(emitted) }

        controller.onScrollOrContentChange(isScrollEvent = true)
        advanceTimeBy(100)
        controller.cancelPending()
        advanceTimeBy(500)

        assertEquals(listOf(ScrollSignal.HideOverlays), emitted)
        job.cancel()
    }
}
