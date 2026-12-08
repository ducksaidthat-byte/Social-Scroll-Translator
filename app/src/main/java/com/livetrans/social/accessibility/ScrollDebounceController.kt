package com.livetrans.social.accessibility

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

sealed interface ScrollSignal {
    data object HideOverlays : ScrollSignal
    data class CaptureReady(val generationId: Long) : ScrollSignal
}

class ScrollDebounceController(
    private val scope: CoroutineScope,
    private val debounceMs: () -> Long
) {
    private val _signals = MutableSharedFlow<ScrollSignal>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val signals: SharedFlow<ScrollSignal> = _signals.asSharedFlow()

    private val generation = AtomicLong(0L)
    val currentGeneration: Long
        get() = generation.get()

    private val lock = Any()
    private var pendingJob: Job? = null

    fun onScrollOrContentChange(isScrollEvent: Boolean) {
        val gen: Long
        val delayDuration = debounceMs().coerceAtLeast(0L)
        synchronized(lock) {
            pendingJob?.cancel()
            gen = generation.incrementAndGet()
            if (isScrollEvent) {
                _signals.tryEmit(ScrollSignal.HideOverlays)
            }
            pendingJob = scope.launch {
                delay(delayDuration)
                ensureActive()
                if (generation.get() == gen) {
                    _signals.emit(ScrollSignal.CaptureReady(gen))
                }
            }
        }
    }

    fun cancelPending() {
        synchronized(lock) {
            pendingJob?.cancel()
            pendingJob = null
        }
    }
}
