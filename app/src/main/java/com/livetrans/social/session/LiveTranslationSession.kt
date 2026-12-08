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

    @Volatile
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
            }
            jobsToCancel.forEach { it?.cancel() }
            scrollDebouncer.cancelPending()
            overlaySink.hideCards()
            overlaySink.dismissDetailPopup()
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
        if (!_isLiveActive.value) return

        val config = latestConfig
        if (packageName !in config.allowedPackages) {
            val jobsToCancel: List<Job?>
            synchronized(stateLock) {
                if (!_isLiveActive.value) return
                sessionEpoch++
                oneShotEpoch++
                pendingCapture = null
                currentBlocks = emptyList()
                currentAppPackage = null
                hintShownInCurrentAppSession = false
                jobsToCancel = listOf(activeCaptureJob, oneShotAiJob)
                activeCaptureJob = null
                oneShotAiJob = null
            }
            jobsToCancel.forEach { it?.cancel() }
            scrollDebouncer.cancelPending()
            overlaySink.hideCards()
            return
        }

        val jobsToCancel: List<Job?>
        synchronized(stateLock) {
            if (!_isLiveActive.value) return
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
            if (isScroll) {
                oneShotEpoch++
                currentBlocks = emptyList()
                jobsToCancel = listOf(activeCaptureJob, oneShotAiJob)
                oneShotAiJob = null
            } else {
                jobsToCancel = listOf(activeCaptureJob)
            }
            activeCaptureJob = null
        }
        jobsToCancel.forEach { it?.cancel() }

        if (isScroll) {
            overlaySink.hideCards()
        }
        scrollDebouncer.onScrollOrContentChange(isScrollEvent = isScroll)
    }

    fun onToggleOriginal(blockId: String) {
        val updatedList: List<TranslatedBlock>?
        synchronized(stateLock) {
            val index = currentBlocks.indexOfFirst { it.block.id == blockId }
            if (index < 0) {
                updatedList = null
            } else {
                val mutable = currentBlocks.toMutableList()
                val existing = mutable[index]
                mutable[index] = existing.copy(showingOriginal = !existing.showingOriginal)
                currentBlocks = mutable.toList()
                updatedList = currentBlocks
            }
        }
        if (updatedList != null) {
            overlaySink.renderCards(updatedList, latestConfig.overlayAppearance)
        }
    }

    fun onRequestAiRetranslate(block: TranslatedBlock) {
        val prevJob: Job?
        val requestEpoch: Long
        synchronized(stateLock) {
            prevJob = aiRetranslateJob
            requestEpoch = ++aiRetranslateEpoch
        }
        prevJob?.cancel()

        overlaySink.showDetailPopup(block, isLoadingAi = true, errorMessage = null)

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val config = latestConfig
            val (updated, errorMsg) = coordinator.retranslateSingleWithAi(
                existing = block,
                config = config,
                apiKey = getApiKey()
            )
            ensureActive()

            var blocksToRender: List<TranslatedBlock>? = null
            val shouldPublishPopup = synchronized(stateLock) {
                if (aiRetranslateEpoch != requestEpoch) {
                    false
                } else {
                    if (errorMsg == null) {
                        val index = currentBlocks.indexOfFirst { it.block.id == block.block.id }
                        if (index >= 0) {
                            val mutable = currentBlocks.toMutableList()
                            mutable[index] = updated
                            currentBlocks = mutable.toList()
                            blocksToRender = currentBlocks
                        }
                    }
                    true
                }
            }

            if (shouldPublishPopup) {
                blocksToRender?.let { overlaySink.renderCards(it, latestConfig.overlayAppearance) }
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
                prevJob = null
                requestEpoch = -1L
            } else {
                prevJob = oneShotAiJob
                requestEpoch = ++oneShotEpoch
            }
        }

        if (snapshotBlocks.isEmpty()) {
            overlaySink.showHintToast(NO_BLOCKS_FOR_AI_HINT_VI)
            return
        }
        prevJob?.cancel()

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val config = latestConfig
            val (updatedBlocks, errorMsg) = coordinator.translateScreenBatchWithAi(
                existing = snapshotBlocks,
                config = config,
                apiKey = getApiKey()
            )
            ensureActive()

            val shouldApply = synchronized(stateLock) {
                if (oneShotEpoch == requestEpoch && updatedBlocks.isNotEmpty()) {
                    currentBlocks = updatedBlocks
                    true
                } else {
                    false
                }
            }

            if (shouldApply) {
                overlaySink.renderCards(updatedBlocks, latestConfig.overlayAppearance)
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
        val previous = latestConfig
        latestConfig = config
        if (!_isLiveActive.value) return

        val blocksToRefresh = synchronized(stateLock) {
            if (currentBlocks.isNotEmpty() && previous.overlayAppearance != config.overlayAppearance) {
                currentBlocks
            } else {
                null
            }
        }
        if (blocksToRefresh != null) {
            overlaySink.renderCards(blocksToRefresh, config.overlayAppearance)
        }
    }

    private fun handleHideOverlays() {
        val jobsToCancel: List<Job?>
        synchronized(stateLock) {
            if (!_isLiveActive.value) return
            sessionEpoch++
            oneShotEpoch++
            currentBlocks = emptyList()
            jobsToCancel = listOf(activeCaptureJob, oneShotAiJob)
            activeCaptureJob = null
            oneShotAiJob = null
        }
        jobsToCancel.forEach { it?.cancel() }
        overlaySink.hideCards()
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
        val config = latestConfig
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
            val shouldToast = synchronized(stateLock) {
                if (isCaptureStillValidLocked(generationId, expectedEpoch, snapshot.packageName) &&
                    currentAppPackage == snapshot.packageName &&
                    !hintShownInCurrentAppSession
                ) {
                    hintShownInCurrentAppSession = true
                    true
                } else {
                    false
                }
            }
            if (shouldToast) {
                overlaySink.showHintToast(ZERO_NODE_OCR_HINT_VI)
            }
        }

        val ocrBlocks = if (config.imageOcrEnabled) {
            val captured = try {
                captureOcrBlocks(snapshot.packageName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (!isCaptureStillValid(generationId, expectedEpoch, snapshot.packageName)) return
            ocrDeduplicator.filterNonOverlapping(captured, postBlocks)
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

        val appearance = latestConfig.overlayAppearance
        if (translated.isEmpty()) {
            hideCardsIfCaptureValid(generationId, expectedEpoch, snapshot.packageName)
        } else {
            var staleOneShotJob: Job? = null
            val shouldRender = synchronized(stateLock) {
                if (isCaptureStillValidLocked(generationId, expectedEpoch, snapshot.packageName)) {
                    oneShotEpoch++
                    staleOneShotJob = oneShotAiJob
                    oneShotAiJob = null
                    currentBlocks = translated
                    true
                } else {
                    false
                }
            }
            staleOneShotJob?.cancel()
            if (shouldRender) {
                overlaySink.renderCards(translated, appearance)
            }
        }
    }

    private fun hideCardsIfCaptureValid(
        generationId: Long,
        expectedEpoch: Long,
        packageName: String
    ) {
        val shouldHide = synchronized(stateLock) {
            if (isCaptureStillValidLocked(generationId, expectedEpoch, packageName)) {
                currentBlocks = emptyList()
                true
            } else {
                false
            }
        }
        if (shouldHide) {
            overlaySink.hideCards()
        }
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
        const val ZERO_NODE_OCR_HINT_VI =
            "Không đọc được chữ bài đăng. Hãy bật OCR ảnh trong Bong bóng để dịch chữ trong ảnh."
        const val NO_BLOCKS_FOR_AI_HINT_VI =
            "Không có đoạn chữ nào trên màn hình để dịch AI."
    }
}
