package com.livetrans.social.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationModelsTest {

    @Test
    fun `default AppConfig enables X allowlist and disables image OCR`() {
        val config = AppConfig()
        assertEquals("vi", config.targetLang)
        assertTrue(config.allowedPackages.contains("com.twitter.android"))
        assertFalse(config.imageOcrEnabled)
        assertEquals(300L, config.scrollDebounceMs)
        assertEquals(AiProvider.GEMINI, config.aiProvider)
        assertEquals("https://generativelanguage.googleapis.com", config.aiBaseUrl)
        assertEquals("gemini-2.5-flash", config.aiModel)
        assertEquals(TranslationStyle.SOCIAL_NATURAL, config.translationStyle)
        assertEquals(0.88f, config.overlayAppearance.backgroundAlpha, 0.001f)
        assertEquals(1.0f, config.overlayAppearance.fontScale, 0.001f)
        assertTrue(config.overlayAppearance.adaptiveTheme)
    }

    @Test
    fun `RectBounds computes validity and intersectionRatio accurately`() {
        val a = RectBounds(0, 0, 100, 100)
        val b = RectBounds(50, 0, 150, 100)
        val invalid = RectBounds(100, 100, 50, 50)
        val zeroWidth = RectBounds(10, 10, 10, 50)
        val disjoint = RectBounds(200, 200, 300, 300)
        val touching = RectBounds(100, 0, 200, 100)
        val contained = RectBounds(25, 25, 75, 75)

        assertTrue(a.isValid())
        assertEquals(100, a.width)
        assertEquals(100, a.height)
        assertFalse(invalid.isValid())
        assertFalse(zeroWidth.isValid())

        assertEquals(0.5f, a.intersectionRatio(b), 0.001f)
        assertEquals(0f, a.intersectionRatio(invalid), 0.001f)
        assertEquals(0f, invalid.intersectionRatio(a), 0.001f)
        assertEquals(0f, a.intersectionRatio(disjoint), 0.001f)
        assertEquals(0f, a.intersectionRatio(touching), 0.001f)
        assertEquals(1.0f, a.intersectionRatio(contained), 0.001f)
    }

    @Test
    fun `TranslatedBlock defaults showingOriginal to false and slangNote to null`() {
        val block = ScreenTextBlock(
            id = "b1",
            text = "你好",
            bounds = RectBounds(0, 0, 200, 100),
            source = TextSource.ACCESSIBILITY_POST,
            packageName = "com.twitter.android"
        )
        val translated = TranslatedBlock(
            block = block,
            sourceLang = "zh",
            translatedText = "Xin chào",
            engine = TranslationEngine.ML_KIT_OFFLINE
        )

        assertNull(translated.slangNote)
        assertFalse(translated.showingOriginal)
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, translated.engine)
    }
}
