package com.livetrans.social.session

import com.livetrans.social.accessibility.NodeSnapshot
import com.livetrans.social.accessibility.PostTextFilter
import com.livetrans.social.accessibility.ScreenInsets
import com.livetrans.social.accessibility.ScrollDebounceController
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine
import com.livetrans.social.ocr.OcrRegionDeduplicator
import com.livetrans.social.overlay.OverlaySink
import com.livetrans.social.translation.AiTranslationOutcome
import com.livetrans.social.translation.AiTranslator
import com.livetrans.social.translation.OfflineTranslator
import com.livetrans.social.translation.TranslationCache
import com.livetrans.social.translation.TranslationCoordinator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTranslationSessionTest {

    private val sessionScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        sessionScopes.forEach { it.cancel() }
        sessionScopes.clear()
    }

    @Test
    fun `scroll hides overlay immediately then settle renders offline translations without calling OCR when toggle is OFF`() = runTest {
        var ocrCalled = false
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = false),
            overlaySink = fakeSink,
            captureOcr = {
                ocrCalled = true
                emptyList()
            }
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(true, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
        assertTrue(fakeSink.hideCount >= 1)

        advanceTimeBy(350)
        assertEquals(1, fakeSink.lastRendered.size)
        assertFalse(ocrCalled)
    }

    @Test
    fun `tapping AI chip opens loading popup then updates card and popup with slang note`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            aiOutcome = AiTranslationOutcome.Success(
                "Đỉnh nóc kịch trần",
                "绝绝子 = tiếng lóng khen cực kỳ xuất sắc"
            ),
            overlaySink = fakeSink
        )
        val block = TranslatedBlock(
            ScreenTextBlock("1", "绝绝子", RectBounds(50, 300, 900, 450), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh",
            "Tuyệt vời",
            null,
            TranslationEngine.ML_KIT_OFFLINE
        )

        session.onRequestAiRetranslate(block)
        assertEquals(block, fakeSink.lastPopupBlock)
        assertEquals(true, fakeSink.lastPopupLoading)
        assertNull(fakeSink.lastPopupError)

        advanceUntilIdle()

        assertEquals("Đỉnh nóc kịch trần", fakeSink.lastPopupBlock?.translatedText)
        assertEquals(false, fakeSink.lastPopupLoading)
        assertNull(fakeSink.lastPopupError)
        assertTrue(fakeSink.lastPopupBlock?.slangNote?.contains("tiếng lóng") == true)
    }

    @Test
    fun `shows gentle OCR fallback hint when allowlisted app yields zero Accessibility text nodes`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = false),
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)

        assertTrue(fakeSink.lastHintToast?.contains("OCR") == true)
    }

    @Test
    fun `rapid scroll after CaptureReady cancels and drops stale in-flight translation so old cards never paint over new scroll state`() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        var translateCalls = 0
        val offline = object : OfflineTranslator {
            override suspend fun identifyLanguage(text: String): String = "zh"
            override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
                translateCalls++
                if (text == "第一条旧帖") {
                    firstGate.await()
                }
                return "$targetLang:$text"
            }

            override suspend fun isModelDownloaded(langCode: String): Boolean = true
            override suspend fun downloadModel(langCode: String) = Unit
            override suspend fun deleteModel(langCode: String) = Unit
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = false, scrollDebounceMs = 300L),
            offlineTranslator = offline,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        // First scroll settles and starts in-flight translation for gen=1
        session.onAccessibilityScrollOrChange(
            isScroll = true,
            packageName = "com.twitter.android",
            nodesProvider = { listOf(chineseNode("第一条旧帖", top = 200, bottom = 360)) },
            insets = defaultInsets()
        )
        advanceTimeBy(350)
        assertEquals(1, translateCalls)
        assertEquals(0, fakeSink.renderCount)

        // Rapid second scroll fires while gen=1 translation is still suspended in-flight
        val hidesBeforeSecondScroll = fakeSink.hideCount
        session.onAccessibilityScrollOrChange(
            isScroll = true,
            packageName = "com.twitter.android",
            nodesProvider = { listOf(chineseNode("第二条新帖", top = 400, bottom = 560)) },
            insets = defaultInsets()
        )
        assertTrue(fakeSink.hideCount > hidesBeforeSecondScroll)

        // Unblock stale gen=1 translation before gen=2 settles; old cards must NOT paint
        firstGate.complete(Unit)
        advanceTimeBy(150)
        assertEquals(0, fakeSink.renderCount)
        assertTrue(fakeSink.lastRendered.isEmpty())

        // Allow gen=2 debounce to settle; only the new card renders
        advanceTimeBy(200)
        assertEquals(1, fakeSink.renderCount)
        assertEquals(1, fakeSink.lastRendered.size)
        assertEquals("第二条新帖", fakeSink.lastRendered.single().block.text)
        assertEquals("vi:第二条新帖", fakeSink.lastRendered.single().translatedText)
    }

    @Test
    fun `toggling isLiveActive OFF cancels pending jobs, hides cards, dismisses popup, and ignores events`() = runTest {
        val fakeSink = FakeOverlaySink()
        val offline = FakeOfflineTranslator()
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = true),
            offlineTranslator = offline,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)
        assertTrue(session.isLiveActive.value)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(1, fakeSink.lastRendered.size)

        // Schedule another pending scroll debounce and open detail popup, then toggle OFF
        var nodesEvaluatedAfterOff = false
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", {
            nodesEvaluatedAfterOff = true
            listOf(chineseNode("新内容"))
        }, defaultInsets())
        session.onRequestAiRetranslate(fakeSink.lastRendered.single())
        advanceTimeBy(100)

        val hidesBeforeOff = fakeSink.hideCount
        val dismissBeforeOff = fakeSink.dismissPopupCount
        session.setLiveActive(false)

        assertFalse(session.isLiveActive.value)
        assertTrue(fakeSink.hideCount > hidesBeforeOff)
        assertTrue(fakeSink.dismissPopupCount > dismissBeforeOff)

        advanceTimeBy(500)
        assertFalse(nodesEvaluatedAfterOff)
        assertEquals(1, offline.translateCalls)

        // Incoming accessibility events while OFF are ignored completely
        var ignoredProviderCalled = false
        val hidesAfterOff = fakeSink.hideCount
        session.onAccessibilityScrollOrChange(true, "com.twitter.android", {
            ignoredProviderCalled = true
            listOf(chineseNode("忽略的内容"))
        }, defaultInsets())
        advanceTimeBy(500)

        assertFalse(ignoredProviderCalled)
        assertEquals(hidesAfterOff, fakeSink.hideCount)
        assertEquals(1, offline.translateCalls)
    }

    @Test
    fun `switching to non-allowlisted package hides cards cleanly without translating or calling OCR`() = runTest {
        var ocrCalls = 0
        val offline = FakeOfflineTranslator()
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(allowedPackages = setOf("com.twitter.android"), imageOcrEnabled = true),
            offlineTranslator = offline,
            overlaySink = fakeSink,
            captureOcr = {
                ocrCalls++
                emptyList()
            }
        )
        session.setLiveActive(true)

        // Render initial card in X
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(1, fakeSink.lastRendered.size)
        assertEquals(1, offline.translateCalls)
        assertEquals(1, ocrCalls)

        // Switch away to Settings app
        var settingsProviderCalled = false
        val hidesBeforeSwitch = fakeSink.hideCount
        session.onAccessibilityScrollOrChange(false, "com.android.settings", {
            settingsProviderCalled = true
            listOf(chineseNode("设置页面"))
        }, defaultInsets())
        advanceTimeBy(500)

        assertTrue(fakeSink.hideCount > hidesBeforeSwitch)
        assertFalse(settingsProviderCalled)
        assertEquals(1, offline.translateCalls)
        assertEquals(1, ocrCalls)
    }

    @Test
    fun `OCR enabled captures and deduplicates image text blocks against Accessibility post blocks`() = runTest {
        val fakeSink = FakeOverlaySink()
        var ocrCalls = 0
        val postBounds = RectBounds(40, 200, 960, 420)
        val duplicateOcrBlock = ScreenTextBlock(
            id = "ocr-dup",
            text = "今天天气真好",
            bounds = RectBounds(50, 210, 950, 410),
            source = TextSource.IMAGE_OCR,
            packageName = "com.twitter.android"
        )
        val distinctImageOcrBlock = ScreenTextBlock(
            id = "ocr-img",
            text = "图片里的文字",
            bounds = RectBounds(80, 600, 900, 900),
            source = TextSource.IMAGE_OCR,
            packageName = "com.twitter.android"
        )
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = true),
            overlaySink = fakeSink,
            captureOcr = {
                ocrCalls++
                listOf(duplicateOcrBlock, distinctImageOcrBlock)
            }
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(
            isScroll = false,
            packageName = "com.twitter.android",
            nodesProvider = { listOf(chineseNode("今天天气真好", top = postBounds.top, bottom = postBounds.bottom, left = postBounds.left, right = postBounds.right)) },
            insets = defaultInsets()
        )
        advanceTimeBy(350)

        assertEquals(1, ocrCalls)
        assertEquals(2, fakeSink.lastRendered.size)
        assertEquals(listOf("今天天气真好", "图片里的文字"), fakeSink.lastRendered.map { it.block.text })
    }

    @Test
    fun `throttles zero-node OCR fallback hint to once per app-switch session and resets on app switch`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = false),
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        // First empty settle in X -> shows hint
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(1, fakeSink.hintToastCount)
        assertTrue(fakeSink.lastHintToast?.contains("OCR") == true)

        // Second empty settle while staying in X -> throttled
        session.onAccessibilityScrollOrChange(true, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(1, fakeSink.hintToastCount)

        // Switch away to Settings and back to X -> new app-switch session shows hint once again
        session.onAccessibilityScrollOrChange(false, "com.android.settings", { emptyList() }, defaultInsets())
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(2, fakeSink.hintToastCount)
    }

    @Test
    fun `onToggleOriginal flips showingOriginal on matching rendered block and re-renders cards`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(scope = this, overlaySink = fakeSink)
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("第一条"), chineseNode("第二条", top = 600, bottom = 750)) }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(2, fakeSink.lastRendered.size)
        val firstId = fakeSink.lastRendered[0].block.id

        session.onToggleOriginal(firstId)
        assertTrue(fakeSink.lastRendered[0].showingOriginal)
        assertFalse(fakeSink.lastRendered[1].showingOriginal)

        session.onToggleOriginal(firstId)
        assertFalse(fakeSink.lastRendered[0].showingOriginal)
    }

    @Test
    fun `onRequestAiRetranslate updates matching rendered card on success and shows error on failure without losing card`() = runTest {
        val fakeSink = FakeOverlaySink()
        var shouldFail = false
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return if (shouldFail) {
                    AiTranslationOutcome.Error("API key không hợp lệ (401).")
                } else {
                    AiTranslationOutcome.Success("Bản dịch AI tự nhiên", "Ghi chú tiếng lóng")
                }
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val session = createSession(
            scope = this,
            aiTranslator = ai,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("绝绝子")) }, defaultInsets())
        advanceTimeBy(350)
        val initialBlock = fakeSink.lastRendered.single()
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, initialBlock.engine)

        // First: AI failure preserves offline card and displays Vietnamese error in popup
        shouldFail = true
        session.onRequestAiRetranslate(initialBlock)
        advanceUntilIdle()

        assertEquals(TranslationEngine.ML_KIT_OFFLINE, fakeSink.lastRendered.single().engine)
        assertEquals(false, fakeSink.lastPopupLoading)
        assertTrue(fakeSink.lastPopupError?.contains("401") == true)

        // Second: AI success updates both rendered card and popup
        shouldFail = false
        session.onRequestAiRetranslate(initialBlock)
        advanceUntilIdle()

        assertEquals(TranslationEngine.AI_CLOUD, fakeSink.lastRendered.single().engine)
        assertEquals("Bản dịch AI tự nhiên", fakeSink.lastRendered.single().translatedText)
        assertEquals("Bản dịch AI tự nhiên", fakeSink.lastPopupBlock?.translatedText)
        assertEquals("Ghi chú tiếng lóng", fakeSink.lastPopupBlock?.slangNote)
        assertNull(fakeSink.lastPopupError)
    }

    @Test
    fun `onRequestOneShotScreenAi translates all rendered blocks, handles empty screen, and surfaces Vietnamese error toast`() = runTest {
        val fakeSink = FakeOverlaySink()
        var callCount = 0
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                callCount++
                return if (callCount <= 2) {
                    AiTranslationOutcome.Success("AI:$text", null)
                } else {
                    AiTranslationOutcome.Error("Đã vượt giới hạn gọi AI (429).")
                }
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val session = createSession(scope = this, aiTranslator = ai, overlaySink = fakeSink)

        // Empty screen -> shows Vietnamese hint toast
        session.onRequestOneShotScreenAi()
        assertEquals(1, fakeSink.hintToastCount)
        assertFalse(fakeSink.lastHintToast.isNullOrBlank())

        // Render 2 blocks and run 1-shot AI -> both upgraded to AI_CLOUD
        session.setLiveActive(true)
        session.onAccessibilityScrollOrChange(
            false,
            "com.twitter.android",
            { listOf(chineseNode("第一条", top = 200, bottom = 350), chineseNode("第二条", top = 450, bottom = 600)) },
            defaultInsets()
        )
        advanceTimeBy(350)
        assertEquals(2, fakeSink.lastRendered.size)

        session.onRequestOneShotScreenAi()
        advanceUntilIdle()

        assertEquals(listOf("AI:第一条", "AI:第二条"), fakeSink.lastRendered.map { it.translatedText })
        assertTrue(fakeSink.lastRendered.all { it.engine == TranslationEngine.AI_CLOUD })

        // Subsequent 1-shot AI error -> preserves cards and shows Vietnamese error toast
        val toastsBeforeError = fakeSink.hintToastCount
        session.onRequestOneShotScreenAi()
        advanceUntilIdle()

        assertTrue(fakeSink.hintToastCount > toastsBeforeError)
        assertTrue(fakeSink.lastHintToast?.contains("429") == true)
    }

    @Test
    fun `late non-cancellable translation callback interrupted by rapid scroll mid-flight is dropped`() = runTest {
        lateinit var session: LiveTranslationSession
        var triggeredSecondScroll = false
        val offline = object : OfflineTranslator {
            override suspend fun identifyLanguage(text: String): String = "zh"
            override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
                if (!triggeredSecondScroll && text == "旧内容") {
                    triggeredSecondScroll = true
                    session.onAccessibilityScrollOrChange(
                        isScroll = true,
                        packageName = "com.twitter.android",
                        nodesProvider = { listOf(chineseNode("新内容", top = 500, bottom = 650)) },
                        insets = defaultInsets()
                    )
                }
                return "$targetLang:$text"
            }

            override suspend fun isModelDownloaded(langCode: String): Boolean = true
            override suspend fun downloadModel(langCode: String) = Unit
            override suspend fun deleteModel(langCode: String) = Unit
        }
        val fakeSink = FakeOverlaySink()
        session = createSession(
            scope = this,
            config = AppConfig(scrollDebounceMs = 300L),
            offlineTranslator = offline,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(
            isScroll = false,
            packageName = "com.twitter.android",
            nodesProvider = { listOf(chineseNode("旧内容")) },
            insets = defaultInsets()
        )
        advanceTimeBy(350)

        // Rapid scroll occurred inside translate(); stale "旧内容" must NEVER render
        assertEquals(0, fakeSink.renderCount)
        assertTrue(fakeSink.lastRendered.isEmpty())

        advanceTimeBy(350)
        assertEquals(1, fakeSink.renderCount)
        assertEquals("新内容", fakeSink.lastRendered.single().block.text)
    }

    @Test
    fun `updating overlayAppearance in configFlow refreshes currently rendered cards`() = runTest {
        val configState = MutableStateFlow(
            AppConfig(overlayAppearance = OverlayAppearance(backgroundAlpha = 0.88f, fontScale = 1.0f))
        )
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            configFlow = configState,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
        advanceTimeBy(350)
        assertEquals(0.88f, fakeSink.lastAppearance?.backgroundAlpha)

        val updatedAppearance = OverlayAppearance(backgroundAlpha = 0.65f, fontScale = 1.25f, adaptiveTheme = false)
        configState.value = configState.value.copy(overlayAppearance = updatedAppearance)
        advanceUntilIdle()

        assertEquals(updatedAppearance, fakeSink.lastAppearance)
        assertEquals(2, fakeSink.renderCount)
    }

    @Test
    fun `switching directly between two allowlisted apps with isScroll false hides cards immediately and cancels in-flight jobs before new app settles`() = runTest {
        val aiGate = CompletableDeferred<Unit>()
        var aiCalls = 0
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                aiCalls++
                aiGate.await()
                return AiTranslationOutcome.Success("AI:$text", null)
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            config = AppConfig(allowedPackages = setOf("com.twitter.android", "com.xingin.xhs")),
            aiTranslator = ai,
            overlaySink = fakeSink
        )
        session.setLiveActive(true)

        // Render initial card in X and start an in-flight one-shot AI batch
        session.onAccessibilityScrollOrChange(
            isScroll = false,
            packageName = "com.twitter.android",
            nodesProvider = { listOf(chineseNode("Twitter 帖子")) },
            insets = defaultInsets()
        )
        advanceTimeBy(350)
        assertEquals(1, fakeSink.renderCount)
        assertEquals("Twitter 帖子", fakeSink.lastRendered.single().block.text)

        session.onRequestOneShotScreenAi()
        advanceTimeBy(10)
        assertEquals(1, aiCalls)

        // Switch directly to Xiaohongshu with isScroll = false
        val hidesBeforeSwitch = fakeSink.hideCount
        val rendersBeforeSwitch = fakeSink.renderCount
        session.onAccessibilityScrollOrChange(
            isScroll = false,
            packageName = "com.xingin.xhs",
            nodesProvider = { listOf(chineseNode("小红书帖子", top = 350, bottom = 500)) },
            insets = defaultInsets()
        )

        // Cards hide immediately and currentBlocks are cleared before Xiaohongshu settles
        assertTrue(fakeSink.hideCount > hidesBeforeSwitch)
        assertFalse(fakeSink.cardsVisible)

        val toastsBeforeOneShot = fakeSink.hintToastCount
        session.onRequestOneShotScreenAi()
        assertTrue(fakeSink.hintToastCount > toastsBeforeOneShot)

        // Unblock stale X AI job before Xiaohongshu settles -> must NOT paint stale AI cards
        aiGate.complete(Unit)
        advanceTimeBy(150)
        assertEquals(rendersBeforeSwitch, fakeSink.renderCount)
        assertFalse(fakeSink.cardsVisible)

        // Allow Xiaohongshu debounce to settle -> only new app's card renders
        advanceTimeBy(200)
        assertEquals(rendersBeforeSwitch + 1, fakeSink.renderCount)
        assertTrue(fakeSink.cardsVisible)
        assertEquals("小红书帖子", fakeSink.lastRendered.single().block.text)
    }

    @Test
    fun `cross-thread setLiveActive false atomically hides cards and dismisses popup without stale render overtaking`() {
        val executor = Executors.newFixedThreadPool(3)
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            repeat(25) { iteration ->
                val fakeSink = FakeOverlaySink()
                val gate = CountDownLatch(1)
                val offline = object : OfflineTranslator {
                    override suspend fun identifyLanguage(text: String): String = "zh"
                    override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
                        gate.countDown()
                        return "$targetLang:$text"
                    }
                    override suspend fun isModelDownloaded(langCode: String): Boolean = true
                    override suspend fun downloadModel(langCode: String) = Unit
                    override suspend fun deleteModel(langCode: String) = Unit
                }
                val ai = object : AiTranslator {
                    override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                        return AiTranslationOutcome.Success("AI:$text", null)
                    }
                    override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                        return AiTranslationOutcome.Success("OK", null)
                    }
                }
                val debouncer = ScrollDebounceController(scope) { 0L }
                val coordinator = TranslationCoordinator(offline, ai, TranslationCache(16))
                val session = LiveTranslationSession(
                    scope = scope,
                    configFlow = MutableStateFlow(AppConfig(scrollDebounceMs = 0L)),
                    getApiKey = { "key" },
                    postTextFilter = PostTextFilter(),
                    scrollDebouncer = debouncer,
                    ocrDeduplicator = OcrRegionDeduplicator(),
                    coordinator = coordinator,
                    overlaySink = fakeSink
                )
                session.setLiveActive(true)

                val sampleBlock = TranslatedBlock(
                    ScreenTextBlock("blk-$iteration", "今天天气真好", RectBounds(50, 300, 900, 450), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
                    "zh",
                    "Hôm nay thời tiết đẹp",
                    null,
                    TranslationEngine.ML_KIT_OFFLINE
                )

                session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
                assertTrue(gate.await(2, TimeUnit.SECONDS))
                session.onRequestAiRetranslate(sampleBlock)

                val deactivateFuture = executor.submit {
                    session.setLiveActive(false)
                }
                val toggleFuture = executor.submit {
                    session.onToggleOriginal(sampleBlock.block.id)
                }
                deactivateFuture.get(2, TimeUnit.SECONDS)
                toggleFuture.get(2, TimeUnit.SECONDS)

                // Wait briefly for any active scope tasks to finish/cancel
                runBlocking {
                    kotlinx.coroutines.delay(25)
                }

                // If setLiveActive(false) ran after toggle/render/popup, sink must remain hidden & dismissed;
                // even if toggle ran while active=false, currentBlocks was cleared so toggle was a no-op!
                assertFalse("cardsVisible leaked true on iteration $iteration", fakeSink.cardsVisible)
                assertFalse("popupVisible leaked true on iteration $iteration", fakeSink.popupVisible)
            }
        } finally {
            scope.cancel()
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `onDetailPopupDismissed cancels in-flight aiRetranslateJob so late AI result never re-opens popup`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                gate.await()
                return AiTranslationOutcome.Success("Bản dịch AI muộn", "Slang note")
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(scope = this, aiTranslator = ai, overlaySink = fakeSink)
        session.setLiveActive(true)
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("绝绝子")) }, defaultInsets())
        advanceTimeBy(350)
        val initialBlock = fakeSink.lastRendered.single()

        session.onRequestAiRetranslate(initialBlock)
        advanceTimeBy(10)
        assertTrue(fakeSink.popupVisible)
        assertEquals(true, fakeSink.lastPopupLoading)

        // User dismisses popup while AI is still loading
        fakeSink.dismissDetailPopup()
        session.onDetailPopupDismissed()
        assertFalse(fakeSink.popupVisible)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(fakeSink.popupVisible)
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, fakeSink.lastRendered.single().engine)
    }

    @Test
    fun `switching to non-allowlisted app or scrolling dismisses detail popup and cancels in-flight aiRetranslateJob`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                gate.await()
                return AiTranslationOutcome.Success("Bản dịch AI", null)
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(scope = this, aiTranslator = ai, overlaySink = fakeSink)
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("帖子一")) }, defaultInsets())
        advanceTimeBy(350)
        session.onRequestAiRetranslate(fakeSink.lastRendered.single())
        advanceTimeBy(10)
        assertTrue(fakeSink.popupVisible)

        // Switch to non-allowlisted app -> popup dismissed & AI job cancelled
        session.onAccessibilityScrollOrChange(false, "com.android.settings", { emptyList() }, defaultInsets())
        assertFalse(fakeSink.popupVisible)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(fakeSink.popupVisible)

        // Now repeat with scroll in allowlisted app
        val scrollGate = CompletableDeferred<Unit>()
        val scrollAi = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                scrollGate.await()
                return AiTranslationOutcome.Success("AI sau cuộn", null)
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val sink2 = FakeOverlaySink()
        val session2 = createSession(scope = this, aiTranslator = scrollAi, overlaySink = sink2)
        session2.setLiveActive(true)
        session2.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("帖子二")) }, defaultInsets())
        advanceTimeBy(350)
        session2.onRequestAiRetranslate(sink2.lastRendered.single())
        advanceTimeBy(10)
        assertTrue(sink2.popupVisible)

        session2.onAccessibilityScrollOrChange(true, "com.twitter.android", { emptyList() }, defaultInsets())
        assertFalse(sink2.popupVisible)
        scrollGate.complete(Unit)
        advanceUntilIdle()
        assertFalse(sink2.popupVisible)
    }

    @Test
    fun `onSettingsActivityForegrounded hides cards, dismisses popup, and cancels in-flight jobs while preserving isLiveActive`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                gate.await()
                return AiTranslationOutcome.Success("AI muộn", null)
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(scope = this, aiTranslator = ai, overlaySink = fakeSink)
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("今天天气真好")) }, defaultInsets())
        advanceTimeBy(350)
        assertTrue(fakeSink.cardsVisible)

        session.onRequestAiRetranslate(fakeSink.lastRendered.single())
        advanceTimeBy(10)
        assertTrue(fakeSink.popupVisible)

        session.onSettingsActivityForegrounded()
        assertFalse(fakeSink.cardsVisible)
        assertFalse(fakeSink.popupVisible)
        assertTrue(session.isLiveActive.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(fakeSink.cardsVisible)
        assertFalse(fakeSink.popupVisible)
    }

    @Test
    fun `non-scroll settle with OCR enabled hides visible cards before calling captureOcrBlocks`() = runTest {
        val fakeSink = FakeOverlaySink()
        var cardsWereHiddenDuringOcrCapture: Boolean? = null
        val session = createSession(
            scope = this,
            config = AppConfig(imageOcrEnabled = true),
            overlaySink = fakeSink,
            captureOcr = {
                cardsWereHiddenDuringOcrCapture = !fakeSink.cardsVisible
                listOf(
                    ScreenTextBlock(
                        id = "ocr-1",
                        text = "图片里的文字",
                        bounds = RectBounds(100, 700, 850, 900),
                        source = TextSource.IMAGE_OCR,
                        packageName = "com.twitter.android"
                    )
                )
            }
        )
        session.setLiveActive(true)

        // First settle renders cards
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("第一帖")) }, defaultInsets())
        advanceTimeBy(350)
        assertTrue(fakeSink.cardsVisible)
        cardsWereHiddenDuringOcrCapture = null

        // Second non-scroll settle triggers OCR -> cards must be hidden right before captureOcrBlocks runs
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("第二帖")) }, defaultInsets())
        advanceTimeBy(350)

        assertEquals(true, cardsWereHiddenDuringOcrCapture)
        assertTrue(fakeSink.cardsVisible)
        assertEquals(listOf("第二帖", "图片里的文字"), fakeSink.lastRendered.map { it.block.text })
    }

    @Test
    fun `hideCardsIfCaptureValid cancels in-flight oneShotAiJob when new settle yields zero blocks`() = runTest {
        val aiGate = CompletableDeferred<Unit>()
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                aiGate.await()
                return AiTranslationOutcome.Success("AI:$text", null)
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val fakeSink = FakeOverlaySink()
        val session = createSession(scope = this, aiTranslator = ai, overlaySink = fakeSink)
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("旧帖子")) }, defaultInsets())
        advanceTimeBy(350)
        assertTrue(fakeSink.cardsVisible)

        // Start one-shot AI batch while on screen
        session.onRequestOneShotScreenAi()
        advanceTimeBy(10)

        // Non-scroll content update settles with empty nodes -> hideCardsIfCaptureValid runs
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)
        assertFalse(fakeSink.cardsVisible)

        // Late AI batch finishes -> must NOT render stale cards
        val rendersAfterHide = fakeSink.renderCount
        aiGate.complete(Unit)
        advanceUntilIdle()
        assertFalse(fakeSink.cardsVisible)
        assertEquals(rendersAfterHide, fakeSink.renderCount)
    }

    @Test
    fun `exception from getApiKey or coordinator during AI triggers shows Vietnamese error without sticking or crashing`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(
            scope = this,
            getApiKey = { throw RuntimeException("Keystore unavailable") },
            overlaySink = fakeSink
        )
        session.setLiveActive(true)
        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { listOf(chineseNode("绝绝子")) }, defaultInsets())
        advanceTimeBy(350)
        val renderedBlock = fakeSink.lastRendered.single()

        session.onRequestAiRetranslate(renderedBlock)
        advanceUntilIdle()

        assertTrue(fakeSink.popupVisible)
        assertEquals(false, fakeSink.lastPopupLoading)
        assertFalse(fakeSink.lastPopupError.isNullOrBlank())

        val toastsBeforeOneShot = fakeSink.hintToastCount
        session.onRequestOneShotScreenAi()
        advanceUntilIdle()

        assertTrue(fakeSink.hintToastCount > toastsBeforeOneShot)
        assertFalse(fakeSink.lastHintToast.isNullOrBlank())
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, fakeSink.lastRendered.single().engine)
    }

    private fun createSession(
        scope: TestScope,
        config: AppConfig = AppConfig(),
        configFlow: Flow<AppConfig> = MutableStateFlow(config),
        getApiKey: () -> String? = { "test-api-key" },
        offlineTranslator: OfflineTranslator = FakeOfflineTranslator(),
        aiOutcome: AiTranslationOutcome = AiTranslationOutcome.Success("Dịch AI", null),
        aiTranslator: AiTranslator = FakeAiTranslator(aiOutcome),
        overlaySink: FakeOverlaySink = FakeOverlaySink(),
        captureOcr: suspend (String) -> List<ScreenTextBlock> = { emptyList() }
    ): LiveTranslationSession {
        val sessionScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scope.testScheduler)).also {
            sessionScopes.add(it)
        }
        var latestConfig = if (configFlow is StateFlow<AppConfig>) configFlow.value else config
        sessionScope.launch(start = CoroutineStart.UNDISPATCHED) {
            configFlow.collect { latestConfig = it }
        }
        val debouncer = ScrollDebounceController(sessionScope) { latestConfig.scrollDebounceMs }
        val coordinator = TranslationCoordinator(
            offline = offlineTranslator,
            ai = aiTranslator,
            cache = TranslationCache(maxEntries = 100)
        )
        return LiveTranslationSession(
            scope = sessionScope,
            configFlow = configFlow,
            getApiKey = getApiKey,
            postTextFilter = PostTextFilter(),
            scrollDebouncer = debouncer,
            ocrDeduplicator = OcrRegionDeduplicator(),
            coordinator = coordinator,
            overlaySink = overlaySink,
            captureOcrBlocks = captureOcr
        )
    }

    private fun chineseNode(
        text: String = "今天天气真好",
        left: Int = 50,
        top: Int = 300,
        right: Int = 950,
        bottom: Int = 460
    ): NodeSnapshot {
        return NodeSnapshot(
            text = text,
            bounds = RectBounds(left, top, right, bottom),
            className = "android.widget.TextView",
            viewIdResourceName = "com.twitter.android:id/tweet_text",
            isVisibleToUser = true,
            isClickableButton = false
        )
    }

    private fun defaultInsets(): ScreenInsets {
        return ScreenInsets(
            screenWidth = 1080,
            screenHeight = 2400,
            statusBarHeight = 80,
            navBarHeight = 120
        )
    }

    private class FakeOfflineTranslator : OfflineTranslator {
        var translateCalls = 0

        override suspend fun identifyLanguage(text: String): String = "zh"

        override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
            translateCalls++
            return "$targetLang:$text"
        }

        override suspend fun isModelDownloaded(langCode: String): Boolean = true
        override suspend fun downloadModel(langCode: String) = Unit
        override suspend fun deleteModel(langCode: String) = Unit
    }

    private class FakeAiTranslator(
        private val outcome: AiTranslationOutcome
    ) : AiTranslator {
        override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
            return outcome
        }

        override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
            return outcome
        }
    }

    private class FakeOverlaySink : OverlaySink {
        @Volatile var hideCount = 0
        @Volatile var renderCount = 0
        @Volatile var cardsVisible = false
        @Volatile var popupVisible = false
        @Volatile var lastRendered: List<TranslatedBlock> = emptyList()
        @Volatile var lastAppearance: OverlayAppearance? = null
        @Volatile var lastPopupBlock: TranslatedBlock? = null
        @Volatile var lastPopupLoading: Boolean? = null
        @Volatile var lastPopupError: String? = null
        @Volatile var dismissPopupCount = 0
        @Volatile var lastHintToast: String? = null
        @Volatile var hintToastCount = 0

        @Synchronized
        override fun renderCards(blocks: List<TranslatedBlock>, appearance: OverlayAppearance) {
            renderCount++
            cardsVisible = blocks.isNotEmpty()
            lastRendered = blocks
            lastAppearance = appearance
        }

        @Synchronized
        override fun hideCards() {
            hideCount++
            cardsVisible = false
        }

        @Synchronized
        override fun showDetailPopup(block: TranslatedBlock, isLoadingAi: Boolean, errorMessage: String?) {
            popupVisible = true
            lastPopupBlock = block
            lastPopupLoading = isLoadingAi
            lastPopupError = errorMessage
        }

        @Synchronized
        override fun dismissDetailPopup() {
            dismissPopupCount++
            popupVisible = false
            lastPopupBlock = null
            lastPopupLoading = null
            lastPopupError = null
        }

        @Synchronized
        override fun showHintToast(messageVi: String) {
            hintToastCount++
            lastHintToast = messageVi
        }
    }
}
