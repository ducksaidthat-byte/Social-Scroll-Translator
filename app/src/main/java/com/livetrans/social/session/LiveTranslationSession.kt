package com.livetrans.social.session

import com.livetrans.social.accessibility.NodeSnapshot
import com.livetrans.social.accessibility.PostTextFilter
import com.livetrans.social.accessibility.ScreenInsets
import com.livetrans.social.accessibility.ScrollDebounceController
import com.livetrans.social.accessibility.ScrollSignal
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.ocr.OcrRegionDeduplicator
import com.livetrans.social.overlay.OverlaySink
import com.livetrans.social.translation.TranslationCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates live Accessibility events, scroll debouncing, optional image OCR capture,
 * hybrid offline/AI translation, and overlay card/popup rendering.
 */
class LiveTranslationSession(
    private val scope: CoroutineScope,
    configFlow: Flow<AppConfig>,
    private val getApiKey: () -> String?,
    private val postTextFilter: PostTextFilter,
    private val scrollDebouncer: ScrollDebounceController,
    private val ocrDeduplicator: OcrRegionDeduplicator,
    private val coordinator: TranslationCoordinator,
    private val overlaySink: OverlaySink,
    private val captureOcrBlocks: suspend (String) -> List<ScreenTextBlock> = { emptyList() }
) {
    private data class PendingCapture(
        val packageName: String,
        val nodesProvider: () -> List<NodeSnapshot>,
        val insets: ScreenInsets
    )

    private val stateLock = Any()

    private var latestConfig: AppConfig = (configFlow as? StateFlow<AppConfig>)?.value ?: AppConfig()

    private val _isLiveActive = MutableStateFlow(false)
    val isLiveActive: StateFlow<Boolean> = _isLiveActive.asStateFlow()

    private var pendingCapture: PendingCapture? = null
    private var currentBlocks: List<TranslatedBlock> = emptyList()
    private var currentAppPackage: String? = null
    private var hintShownInCurrentAppSession: Boolean = false

    private var sessionEpoch: Long = 0L
    private var aiRetranslateEpoch: Long = 0L
    private var oneShotEpoch: Long = 0L

    private var activeCaptureJob: Job? = null
    private var aiRetranslateJob: Job? = null
    private var oneShotAiJob: Job? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            configFlow.collect { config ->
                onConfigUpdated(config)
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            scrollDebouncer.signals.collect { signal ->
                when (signal) {
                    is ScrollSignal.HideOverlays -> handleHideOverlays()
                    is ScrollSignal.CaptureReady -> handleCaptureReady(signal.generationId)
                }
            }
        }
    }

    fun setLiveActive(active: Boolean) {
        if (!active) {
            val jobsToCancel: List<Job?>
            synchronized(stateLock) {
                _isLiveActive.value = false
                sessionEpoch++
                aiRetranslateEpoch++
                oneShotEpoch++
                pendingCapture = null
                currentBlocks = emptyList()
                currentAppPackage = null
                hintShownInCurrentAppSession = false
                jobsToCancel = listOf(activeCaptureJob, aiRetranslateJob, oneShotAiJob)
                activeCaptureJob = null
                aiRetranslateJob = null
                oneShotAiJob = null
                scrollDebouncer.cancelPending()
                overlaySink.hideCards()
                overlaySink.dismissDetailPopup()
            }
            jobsToCancel.forEach { it?.cancel() }
        } else {
            synchronized(stateLock) {
                if (!_isLiveActive.value) {
                    _isLiveActive.value = true
                    currentAppPackage = null
                    hintShownInCurrentAppSession = false
                }
            }
        }
    }

    fun onAccessibilityScrollOrChange(
        isScroll: Boolean,
        packageName: String,
        nodesProvider: () -> List<NodeSnapshot>,
        insets: ScreenInsets
    ) {
        val jobsToCancel: List<Job?>
        synchronized(stateLock) {
            if (!_isLiveActive.value) return

            if (packageName !in latestConfig.allowedPackages) {
                sessionEpoch++
                aiRetranslateEpoch++
                oneShotEpoch++
                pendingCapture = null
                currentBlocks = emptyList()
                currentAppPackage = null
                hintShownInCurrentAppSession = false
                jobsToCancel = listOf(activeCaptureJob, aiRetranslateJob, oneShotAiJob)
                activeCaptureJob = null
                aiRetranslateJob = null
                oneShotAiJob = null
                scrollDebouncer.cancelPending()
                overlaySink.hideCards()
                overlaySink.dismissDetailPopup()
            } else {
                val switchedApp = currentAppPackage != null && currentAppPackage != packageName
                if (currentAppPackage != packageName) {
                    currentAppPackage = packageName
                    hintShownInCurrentAppSession = false
                }
                sessionEpoch++
                pendingCapture = PendingCapture(
                    packageName = packageName,
                    nodesProvider = nodesProvider,
                    insets = insets
                )
                if (isScroll || switchedApp) {
                    aiRetranslateEpoch++
                    oneShotEpoch++
                    currentBlocks = emptyList()
                    jobsToCancel = listOf(activeCaptureJob, aiRetranslateJob, oneShotAiJob)
                    aiRetranslateJob = null
                    oneShotAiJob = null
                    overlaySink.hideCards()
                    overlaySink.dismissDetailPopup()
                } else {
                    jobsToCancel = listOf(activeCaptureJob)
                }
                activeCaptureJob = null
                scrollDebouncer.onScrollOrContentChange(isScrollEvent = isScroll)
            }
        }
        jobsToCancel.forEach { it?.cancel() }
    }

    fun onDetailPopupDismissed() {
        val jobToCancel: Job?
        synchronized(stateLock) {
            aiRetranslateEpoch++
            jobToCancel = aiRetranslateJob
            aiRetranslateJob = null
        }
        jobToCancel?.cancel()
    }

    fun onSettingsActivityForegrounded() {
        val jobsToCancel: List<Job?>
        synchronized(stateLock) {
            sessionEpoch++
            aiRetranslateEpoch++
            oneShotEpoch++
            pendingCapture = null
            currentBlocks = emptyList()
            currentAppPackage = null
            hintShownInCurrentAppSession = false
            jobsToCancel = listOf(activeCaptureJob, aiRetranslateJob, oneShotAiJob)
            activeCaptureJob = null
            aiRetranslateJob = null
            oneShotAiJob = null
            scrollDebouncer.cancelPending()
            overlaySink.hideCards()
            overlaySink.dismissDetailPopup()
        }
        jobsToCancel.forEach { it?.cancel() }
    }

    fun onToggleOriginal(blockId: String) {
        synchronized(stateLock) {
            val index = currentBlocks.indexOfFirst { it.block.id == blockId }
            if (index < 0) return
            val mutable = currentBlocks.toMutableList()
            val existing = mutable[index]
            mutable[index] = existing.copy(showingOriginal = !existing.showingOriginal)
            currentBlocks = mutable.toList()
            overlaySink.renderCards(currentBlocks, latestConfig.overlayAppearance)
        }
    }

    fun onRequestAiRetranslate(block: TranslatedBlock) {
        val prevJob: Job?
        val requestEpoch: Long
        synchronized(stateLock) {
            prevJob = aiRetranslateJob
            requestEpoch = ++aiRetranslateEpoch
            overlaySink.showDetailPopup(block, isLoadingAi = true, errorMessage = null)
        }
        prevJob?.cancel()

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val config = synchronized(stateLock) { latestConfig }
            val (updated, errorMsg) = try {
                coordinator.retranslateSingleWithAi(
                    existing = block,
                    config = config,
                    apiKey = getApiKey()
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                block to AI_UNEXPECTED_ERROR_VI
            }
            ensureActive()

            synchronized(stateLock) {
                if (aiRetranslateEpoch != requestEpoch) return@synchronized
                if (errorMsg == null) {
                    val index = currentBlocks.indexOfFirst { it.block.id == block.block.id }
                    if (index >= 0) {
                        val mutable = currentBlocks.toMutableList()
                        mutable[index] = updated
                        currentBlocks = mutable.toList()
                        overlaySink.renderCards(currentBlocks, latestConfig.overlayAppearance)
                    }
                }
                overlaySink.showDetailPopup(updated, isLoadingAi = false, errorMessage = errorMsg)
            }
        }

        synchronized(stateLock) {
            if (aiRetranslateEpoch == requestEpoch) {
                aiRetranslateJob = job
            } else {
                job.cancel()
                return
            }
        }
        job.start()
    }

    fun onRequestOneShotScreenAi() {
        val snapshotBlocks: List<TranslatedBlock>
        val prevJob: Job?
        val requestEpoch: Long
        synchronized(stateLock) {
            snapshotBlocks = currentBlocks.toList()
            if (snapshotBlocks.isEmpty()) {
                overlaySink.showHintToast(NO_BLOCKS_FOR_AI_HINT_VI)
                return
            }
            prevJob = oneShotAiJob
            requestEpoch = ++oneShotEpoch
        }
        prevJob?.cancel()

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val config = synchronized(stateLock) { latestConfig }
            val (updatedBlocks, errorMsg) = try {
                coordinator.translateScreenBatchWithAi(
                    existing = snapshotBlocks,
                    config = config,
                    apiKey = getApiKey()
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList<TranslatedBlock>() to AI_UNEXPECTED_ERROR_VI
            }
            ensureActive()

            synchronized(stateLock) {
                if (oneShotEpoch != requestEpoch) return@synchronized
                if (updatedBlocks.isNotEmpty()) {
                    currentBlocks = updatedBlocks
                    overlaySink.renderCards(updatedBlocks, latestConfig.overlayAppearance)
                }
                if (!errorMsg.isNullOrBlank()) {
                    overlaySink.showHintToast(errorMsg)
                }
            }
        }

        synchronized(stateLock) {
            if (oneShotEpoch == requestEpoch) {
                oneShotAiJob = job
            } else {
                job.cancel()
                return
            }
        }
        job.start()
    }

    private fun onConfigUpdated(config: AppConfig) {
        synchronized(stateLock) {
            val previous = latestConfig
            latestConfig = config
            if (!_isLiveActive.value) return
            if (currentBlocks.isNotEmpty() && previous.overlayAppearance != config.overlayAppearance) {
                overlaySink.renderCards(currentBlocks, config.overlayAppearance)
            }
        }
    }

    private fun handleHideOverlays() {
        val jobsToCancel: List<Job?>
        synchronized(stateLock) {
            if (!_isLiveActive.value) return
            sessionEpoch++
            aiRetranslateEpoch++
            oneShotEpoch++
            currentBlocks = emptyList()
            jobsToCancel = listOf(activeCaptureJob, aiRetranslateJob, oneShotAiJob)
            activeCaptureJob = null
            aiRetranslateJob = null
            oneShotAiJob = null
            overlaySink.hideCards()
            overlaySink.dismissDetailPopup()
        }
        jobsToCancel.forEach { it?.cancel() }
    }

    private fun handleCaptureReady(generationId: Long) {
        val snapshot: PendingCapture
        val expectedEpoch: Long
        val previousJob: Job?
        synchronized(stateLock) {
            if (!_isLiveActive.value) return
            if (generationId != scrollDebouncer.currentGeneration) return
            snapshot = pendingCapture ?: return
            if (snapshot.packageName !in latestConfig.allowedPackages) return
            expectedEpoch = sessionEpoch
            previousJob = activeCaptureJob
            activeCaptureJob = null
        }
        previousJob?.cancel()

        val job = scope.launch(start = CoroutineStart.LAZY) {
            runCaptureAndTranslate(generationId, expectedEpoch, snapshot)
        }
        synchronized(stateLock) {
            if (!_isLiveActive.value ||
                generationId != scrollDebouncer.currentGeneration ||
                sessionEpoch != expectedEpoch
            ) {
                job.cancel()
                return
            }
            activeCaptureJob = job
        }
        job.start()
    }

    private suspend fun runCaptureAndTranslate(
        generationId: Long,
        expectedEpoch: Long,
        snapshot: PendingCapture
    ) {
        val config = synchronized(stateLock) { latestConfig }
        currentCoroutineContext().ensureActive()
        if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return

        val nodes = try {
            snapshot.nodesProvider()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return

        val postBlocks = postTextFilter.extractPostBlocks(
            packageName = snapshot.packageName,
            allowedPackages = config.allowedPackages,
            nodes = nodes,
            insets = snapshot.insets
        )

        if (snapshot.packageName in config.allowedPackages &&
            !config.imageOcrEnabled &&
            postBlocks.isEmpty()
        ) {
            synchronized(stateLock) {
                if (isCaptureStillValidLocked(generationId, expectedEpoch, snapshot.packageName) &&
                    currentAppPackage == snapshot.packageName &&
                    !hintShownInCurrentAppSession
                ) {
                    hintShownInCurrentAppSession = true
                    overlaySink.showHintToast(ZERO_NODE_OCR_HINT_VI)
                }
            }
        }

        val ocrBlocks = if (config.imageOcrEnabled) {
            val shouldCapture = synchronized(stateLock) {
                if (isCaptureStillValidLocked(generationId, expectedEpoch, snapshot.packageName)) {
                    overlaySink.hideCards()
                    true
                } else {
                    false
                }
            }
            if (!shouldCapture) return
            delay(OCR_HIDE_SETTLE_DELAY_MS)
            currentCoroutineContext().ensureActive()
            if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return

            val captured = try {
                captureOcrBlocks(snapshot.packageName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return
            ocrDeduplicator.filterNonOverlapping(captured, postBlocks, snapshot.insets)
        } else {
            emptyList()
        }

        val allBlocks = postBlocks + ocrBlocks
        if (allBlocks.isEmpty()) {
            hideCardsIfCaptureValid(generationId, expectedEpoch, snapshot.packageName)
            return
        }

        val translated = coordinator.translateLiveBatch(
            blocks = allBlocks,
            config = config,
            generationId = generationId,
            currentGeneration = {
                synchronized(stateLock) {
                    if (sessionEpoch == expectedEpoch &&
                        _isLiveActive.value &&
                        snapshot.packageName in latestConfig.allowedPackages
                    ) {
                        scrollDebouncer.currentGeneration
                    } else {
                        -1L
                    }
                }
            }
        ) ?: return

        currentCoroutineContext().ensureActive()
        if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return

        if (translated.isEmpty()) {
            hideCardsIfCaptureValid(generationId, expectedEpoch, snapshot.packageName)
        } else {
            var staleOneShotJob: Job? = null
            synchronized(stateLock) {
                if (isCaptureStillValidLocked(generationId, expectedEpoch, snapshot.packageName)) {
                    oneShotEpoch++
                    staleOneShotJob = oneShotAiJob
                    oneShotAiJob = null
                    currentBlocks = translated
                    overlaySink.renderCards(translated, latestConfig.overlayAppearance)
                }
            }
            staleOneShotJob?.cancel()
        }
    }

    private fun hideCardsIfCaptureValid(
        generationId: Long,
        expectedEpoch: Long,
        packageName: String
    ) {
        var staleOneShotJob: Job? = null
        synchronized(stateLock) {
            if (isCaptureStillValidLocked(generationId, expectedEpoch, packageName)) {
                oneShotEpoch++
                staleOneShotJob = oneShotAiJob
                oneShotAiJob = null
                currentBlocks = emptyList()
                overlaySink.hideCards()
            }
        }
        staleOneShotJob?.cancel()
    }

    private fun isCaptureStillValid(
        generationId: Long,
        expectedEpoch: Long,
        packageName: String
    ): Boolean {
        return synchronized(stateLock) {
            isCaptureStillValidLocked(generationId, expectedEpoch, packageName)
        }
    }

    private fun isCaptureStillValidLocked(
        generationId: Long,
        expectedEpoch: Long,
        packageName: String
    ): Boolean {
        return _isLiveActive.value &&
            sessionEpoch == expectedEpoch &&
            scrollDebouncer.currentGeneration == generationId &&
            packageName in latestConfig.allowedPackages
    }

    private companion object {
        const val OCR_HIDE_SETTLE_DELAY_MS = 32L
        const val ZERO_NODE_OCR_HINT_VI =
            "Không đọc được chữ bài đăng. Hãy bật OCR ảnh trong Bong bóng để dịch chữ trong ảnh."
        const val NO_BLOCKS_FOR_AI_HINT_VI =
            "Không có đoạn chữ nào trên màn hình để dịch AI."
        const val AI_UNEXPECTED_ERROR_VI =
            "Không thể dịch bằng AI lúc này. Vui lòng kiểm tra API key và thử lại."
    }
}
