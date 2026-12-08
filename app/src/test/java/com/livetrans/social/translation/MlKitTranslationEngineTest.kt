package com.livetrans.social.translation

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MlKitTranslationEngineTest {

    @Test
    fun `translate rejects unsupported source and target languages without checking or downloading models`() = runTest {
        val backend = FakeMlKitBackend(downloaded = mutableSetOf("zh", "en", "ja", "ko", "vi", "fr", "id"))
        val engine = MlKitTranslationEngine(backend)

        for (unsupported in listOf("fr", "id", "ms", "tl", "und")) {
            val result = runCatching { engine.translate("bonjour", unsupported, "vi") }
            assertTrue("Expected failure for $unsupported", result.exceptionOrNull() is IllegalArgumentException)
        }

        val badTarget = runCatching { engine.translate("你好", "zh", "fr") }
        assertTrue(badTarget.exceptionOrNull() is IllegalArgumentException)

        assertEquals(0, backend.downloadCalls.size)
        assertEquals(0, backend.isDownloadedChecks.size)
        assertEquals(0, backend.translateCalls.size)
        assertFalse(engine.isModelDownloaded("fr"))
    }

    @Test
    fun `translate fails without downloading when source or target model is missing`() = runTest {
        val backend = FakeMlKitBackend(downloaded = mutableSetOf("zh", "vi"))
        val engine = MlKitTranslationEngine(backend)

        // Works when both zh and vi are downloaded
        assertEquals("vi:你好", engine.translate("你好", "zh", "vi"))
        assertEquals(0, backend.downloadCalls.size)

        // Deleting zh prevents live translate from auto-downloading
        engine.deleteModel("zh")
        assertFalse(engine.isModelDownloaded("zh"))
        val afterDelete = runCatching { engine.translate("你好", "zh", "vi") }
        assertTrue(afterDelete.exceptionOrNull() is IllegalStateException)
        assertEquals(0, backend.downloadCalls.size)
        assertEquals(1, backend.translateCalls.size)

        // Missing target model (vi) also prevents live translate from auto-downloading
        backend.downloaded.add("en")
        backend.downloaded.remove("vi")
        val missingTarget = runCatching { engine.translate("Hello", "en", "vi") }
        assertTrue(missingTarget.exceptionOrNull() is IllegalStateException)
        assertEquals(0, backend.downloadCalls.size)
    }

    @Test
    fun `downloadModel explicitly downloads supported source and vi target and rejects unsupported`() = runTest {
        val backend = FakeMlKitBackend()
        val engine = MlKitTranslationEngine(backend)

        engine.downloadModel("ja")
        assertTrue(engine.isModelDownloaded("ja"))
        assertTrue(engine.isModelDownloaded("vi"))
        assertEquals(listOf("ja", "vi"), backend.downloadCalls)

        val unsupportedDownload = runCatching { engine.downloadModel("id") }
        assertTrue(unsupportedDownload.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `identifyLanguage falls back to CJK script detection on undetermined short text`() = runTest {
        val backend = FakeMlKitBackend(identifiedLang = "und")
        val engine = MlKitTranslationEngine(backend)

        assertEquals("zh", engine.identifyLanguage("绝绝子"))
        assertEquals("ja", engine.identifyLanguage("すごいね"))
        assertEquals("ko", engine.identifyLanguage("대박"))
        assertEquals("und", engine.identifyLanguage("12345"))
    }

    @Test
    fun `isModelDownloaded requires both source and target vi model for non-vi languages`() = runTest {
        val backend = FakeMlKitBackend(downloaded = mutableSetOf("zh"))
        val engine = MlKitTranslationEngine(backend)

        // zh alone without vi cannot translate offline -> must report false
        assertFalse(engine.isModelDownloaded("zh"))
        assertFalse(engine.isModelDownloaded("vi"))

        // Once vi is also downloaded, zh reports true while missing ja remains false
        backend.downloaded.add("vi")
        assertTrue(engine.isModelDownloaded("zh"))
        assertTrue(engine.isModelDownloaded("vi"))
        assertFalse(engine.isModelDownloaded("ja"))
    }

    private class FakeMlKitBackend(
        val downloaded: MutableSet<String> = mutableSetOf(),
        private val identifiedLang: String = "zh"
    ) : MlKitTranslationEngine.Backend {
        val downloadCalls = mutableListOf<String>()
        val isDownloadedChecks = mutableListOf<String>()
        val translateCalls = mutableListOf<Triple<String, String, String>>()

        override suspend fun identifyLanguage(text: String): String = identifiedLang

        override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
            translateCalls.add(Triple(text, sourceLang, targetLang))
            return "$targetLang:$text"
        }

        override suspend fun isModelDownloaded(langCode: String): Boolean {
            isDownloadedChecks.add(langCode)
            return langCode in downloaded
        }

        override suspend fun downloadModel(langCode: String) {
            downloadCalls.add(langCode)
            downloaded.add(langCode)
        }

        override suspend fun deleteModel(langCode: String) {
            downloaded.remove(langCode)
        }

        override fun close() = Unit
    }
}
