package com.livetrans.social.translation

import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCoordinatorTest {

    @Test
    fun `skips already-Vietnamese text and caches ML Kit results without calling AI`() = runTest {
        val ai = FakeAiTranslator()
        val offline = FakeOfflineTranslator(langMap = mapOf("你好世界" to "zh", "Xin chào" to "vi"))
        val coordinator = TranslationCoordinator(offline, ai, TranslationCache(10))
        val blocks = listOf(block("1", "你好世界"), block("2", "Xin chào"))

        val first = coordinator.translateLiveBatch(blocks, AppConfig(), 1L) { 1L }!!
        val second = coordinator.translateLiveBatch(blocks, AppConfig(), 2L) { 2L }!!

        assertEquals(1, first.size)
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, first[0].engine)
        assertEquals("vi:你好世界", first[0].translatedText)
        assertEquals(first, second)
        assertEquals(1, offline.translateCallCount) // second call served from LRU cache
        assertEquals(0, ai.callCount)
    }

    @Test
    fun `drops stale live batch when generationId changes mid-flight`() = runTest {
        var activeGen = 1L
        val offline = FakeOfflineTranslator(onBeforeTranslate = { activeGen = 2L })
        val coordinator = TranslationCoordinator(offline, FakeAiTranslator(), TranslationCache(10))

        val result = coordinator.translateLiveBatch(listOf(block("1", "你好")), AppConfig(), 1L) { activeGen }
        assertNull(result)
    }

    @Test
    fun `AI failure preserves existing ML Kit block and returns Vietnamese error message`() = runTest {
        val ai = FakeAiTranslator(outcome = AiTranslationOutcome.Error("API key không hợp lệ (401)."))
        val coordinator = TranslationCoordinator(FakeOfflineTranslator(), ai, TranslationCache(10))
        val existing = TranslatedBlock(block("1", "绝绝子"), "zh", "Tuyệt vời", null, TranslationEngine.ML_KIT_OFFLINE)

        val (updated, errorMsg) = coordinator.retranslateSingleWithAi(existing, AppConfig(), "bad-key")
        assertEquals(existing, updated)
        assertTrue(errorMsg!!.contains("401"))
    }

    @Test
    fun `AiTranslationClient returns Vietnamese error on missing key without network call`() = runTest {
        val client = AiTranslationClient(OkHttpClient())
        val outcome = client.translateSingle("绝绝子", AppConfig(), apiKey = null)
        assertTrue(outcome is AiTranslationOutcome.Error)
        assertTrue((outcome as AiTranslationOutcome.Error).userMessageVi.contains("API key"))
    }

    @Test
    fun `drops stale live batch immediately when generationId is already outdated`() = runTest {
        val offline = FakeOfflineTranslator()
        val coordinator = TranslationCoordinator(offline, FakeAiTranslator(), TranslationCache(10))

        val result = coordinator.translateLiveBatch(listOf(block("1", "你好")), AppConfig(), 1L) { 2L }
        assertNull(result)
        assertEquals(0, offline.identifyCallCount)
        assertEquals(0, offline.translateCallCount)
    }

    @Test
    fun `retranslateSingleWithAi updates cache and subsequent live batch reuses AI result without calling AI`() = runTest {
        val ai = FakeAiTranslator(
            outcome = AiTranslationOutcome.Success(
                translatedText = "Đỉnh nóc kịch trần",
                slangNote = "绝绝子: tiếng lóng khen xuất sắc"
            )
        )
        val offline = FakeOfflineTranslator(langMap = mapOf("绝绝子" to "zh"))
        val cache = TranslationCache(10)
        val coordinator = TranslationCoordinator(offline, ai, cache)
        val existing = TranslatedBlock(block("1", "绝绝子"), "zh", "Tuyệt vời", null, TranslationEngine.ML_KIT_OFFLINE)

        val (updated, errorMsg) = coordinator.retranslateSingleWithAi(existing, AppConfig(), "valid-key")
        assertNull(errorMsg)
        assertEquals(TranslationEngine.AI_CLOUD, updated.engine)
        assertEquals("Đỉnh nóc kịch trần", updated.translatedText)
        assertEquals("绝绝子: tiếng lóng khen xuất sắc", updated.slangNote)
        assertEquals(1, ai.callCount)

        val liveAfter = coordinator.translateLiveBatch(listOf(block("1", "绝绝子")), AppConfig(), 3L) { 3L }!!
        assertEquals(1, liveAfter.size)
        assertEquals(TranslationEngine.AI_CLOUD, liveAfter[0].engine)
        assertEquals("Đỉnh nóc kịch trần", liveAfter[0].translatedText)
        assertEquals(1, ai.callCount)
        assertEquals(0, offline.translateCallCount)
    }

    @Test
    fun `translateScreenBatchWithAi translates all blocks on success and preserves remaining blocks on failure`() = runTest {
        val b1 = TranslatedBlock(block("1", "第一条"), "zh", "Bài một", null, TranslationEngine.ML_KIT_OFFLINE)
        val b2 = TranslatedBlock(block("2", "第二条"), "zh", "Bài hai", null, TranslationEngine.ML_KIT_OFFLINE)
        var invocation = 0
        val ai = object : AiTranslator {
            override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
                invocation++
                return if (invocation == 1) {
                    AiTranslationOutcome.Success("Bài thứ nhất (AI)", null)
                } else {
                    AiTranslationOutcome.Error("Đã vượt giới hạn gọi AI (429).")
                }
            }

            override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
                return AiTranslationOutcome.Success("OK", null)
            }
        }
        val coordinator = TranslationCoordinator(FakeOfflineTranslator(), ai, TranslationCache(10))

        val (result, errorMsg) = coordinator.translateScreenBatchWithAi(listOf(b1, b2), AppConfig(), "key")
        assertEquals(2, result.size)
        assertEquals("Bài thứ nhất (AI)", result[0].translatedText)
        assertEquals(TranslationEngine.AI_CLOUD, result[0].engine)
        assertEquals(b2, result[1])
        assertTrue(errorMsg!!.contains("429"))
    }

    @Test
    fun `skips single failing offline block while preserving other translated blocks`() = runTest {
        val offline = object : OfflineTranslator {
            override suspend fun identifyLanguage(text: String): String = "zh"
            override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
                if (text == "broken") error("Model missing")
                return "$targetLang:$text"
            }
            override suspend fun isModelDownloaded(langCode: String): Boolean = true
            override suspend fun downloadModel(langCode: String) = Unit
            override suspend fun deleteModel(langCode: String) = Unit
        }
        val coordinator = TranslationCoordinator(offline, FakeAiTranslator(), TranslationCache(10))

        val result = coordinator.translateLiveBatch(
            listOf(block("1", "broken"), block("2", "你好")),
            AppConfig(),
            1L
        ) { 1L }!!

        assertEquals(1, result.size)
        assertEquals("2", result[0].block.id)
        assertEquals("vi:你好", result[0].translatedText)
    }

    @Test
    fun `live batch with MlKitTranslationEngine skips misclassified languages and undownloaded models without downloading`() = runTest {
        val backend = object : MlKitTranslationEngine.Backend {
            var downloads = 0
            override suspend fun identifyLanguage(text: String): String = when (text) {
                "noisy-id" -> "id"
                "undownloaded-zh" -> "zh"
                else -> "en"
            }

            override suspend fun translate(text: String, sourceLang: String, targetLang: String): String = "$targetLang:$text"
            override suspend fun isModelDownloaded(langCode: String): Boolean = langCode in setOf("en", "vi")
            override suspend fun downloadModel(langCode: String) {
                downloads++
            }
            override suspend fun deleteModel(langCode: String) = Unit
            override fun close() = Unit
        }
        val coordinator = TranslationCoordinator(
            MlKitTranslationEngine(backend),
            FakeAiTranslator(),
            TranslationCache(10)
        )

        val result = coordinator.translateLiveBatch(
            listOf(block("1", "noisy-id"), block("2", "undownloaded-zh"), block("3", "hello")),
            AppConfig(),
            1L
        ) { 1L }!!

        assertEquals(1, result.size)
        assertEquals("3", result[0].block.id)
        assertEquals("vi:hello", result[0].translatedText)
        assertEquals(0, backend.downloads)
    }

    private fun block(id: String, text: String): ScreenTextBlock {
        return ScreenTextBlock(
            id = id,
            text = text,
            bounds = RectBounds(0, 100, 900, 300),
            source = TextSource.ACCESSIBILITY_POST,
            packageName = "com.twitter.android"
        )
    }

    private class FakeOfflineTranslator(
        private val langMap: Map<String, String> = emptyMap(),
        private val onBeforeTranslate: () -> Unit = {}
    ) : OfflineTranslator {
        var identifyCallCount = 0
        var translateCallCount = 0

        override suspend fun identifyLanguage(text: String): String {
            identifyCallCount++
            return langMap[text] ?: "zh"
        }

        override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
            onBeforeTranslate()
            translateCallCount++
            return "$targetLang:$text"
        }

        override suspend fun isModelDownloaded(langCode: String): Boolean = true
        override suspend fun downloadModel(langCode: String) = Unit
        override suspend fun deleteModel(langCode: String) = Unit
    }

    private class FakeAiTranslator(
        private val outcome: AiTranslationOutcome = AiTranslationOutcome.Success("AI translated", null)
    ) : AiTranslator {
        var callCount = 0

        override suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome {
            callCount++
            return outcome
        }

        override suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome {
            return outcome
        }
    }
}
