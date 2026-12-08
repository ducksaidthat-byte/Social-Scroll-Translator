package com.livetrans.social.ocr

import com.livetrans.social.accessibility.ScreenInsets
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import org.junit.Assert.assertEquals
import org.junit.Test

class OcrRegionDeduplicatorTest {

    @Test
    fun `drops OCR blocks overlapping existing Accessibility post blocks and keeps meme text`() {
        val postBlock = ScreenTextBlock("p1", "帖子正文", RectBounds(50, 200, 950, 400), TextSource.ACCESSIBILITY_POST, "com.twitter.android")
        val dupOcr = ScreenTextBlock("o1", "帖子正文", RectBounds(55, 205, 940, 395), TextSource.IMAGE_OCR, "com.twitter.android")
        val memeOcr = ScreenTextBlock("o2", "搞笑配文", RectBounds(100, 500, 800, 620), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator().filterNonOverlapping(listOf(dupOcr, memeOcr), listOf(postBlock))
        assertEquals(listOf(memeOcr), kept)
    }

    @Test
    fun `respects overlapThreshold boundary`() {
        // Post is [0, 0, 100, 100] (area = 10_000)
        val postBlock = ScreenTextBlock("p1", "Post", RectBounds(0, 0, 100, 100), TextSource.ACCESSIBILITY_POST, "com.twitter.android")
        // Exact 50% overlap against smaller rect [50, 0, 150, 100] -> intersection [50, 0, 100, 100] = 5_000 / 10_000 = 0.5f
        val halfOverlap = ScreenTextBlock("o1", "Half", RectBounds(50, 0, 150, 100), TextSource.IMAGE_OCR, "com.twitter.android")
        // 40% overlap against [60, 0, 160, 100] -> intersection [60, 0, 100, 100] = 4_000 / 10_000 = 0.4f
        val lowOverlap = ScreenTextBlock("o2", "Low", RectBounds(60, 0, 160, 100), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator(overlapThreshold = 0.5f)
            .filterNonOverlapping(listOf(halfOverlap, lowOverlap), listOf(postBlock))

        assertEquals(listOf(lowOverlap), kept)
    }

    @Test
    fun `keeps valid OCR blocks when accessibility list is empty and drops invalid or blank OCR blocks`() {
        val validOcr = ScreenTextBlock("o1", "Meme", RectBounds(10, 10, 200, 80), TextSource.IMAGE_OCR, "com.twitter.android")
        val blankOcr = ScreenTextBlock("o2", "   ", RectBounds(10, 100, 200, 160), TextSource.IMAGE_OCR, "com.twitter.android")
        val invalidBoundsOcr = ScreenTextBlock("o3", "Invalid", RectBounds(100, 100, 100, 150), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator().filterNonOverlapping(
            listOf(validOcr, blankOcr, invalidBoundsOcr),
            emptyList()
        )
        assertEquals(listOf(validOcr), kept)
    }

    @Test
    fun `drops OCR blocks outside statusBarHeight and navBarHeight insets`() {
        val insets = ScreenInsets(
            screenWidth = 1080,
            screenHeight = 2400,
            statusBarHeight = 90,
            navBarHeight = 140
        )
        val statusBarOcr = ScreenTextBlock("o-top", "StatusText", RectBounds(20, 10, 220, 70), TextSource.IMAGE_OCR, "com.twitter.android")
        val navBarOcr = ScreenTextBlock("o-bot", "NavText", RectBounds(200, 2270, 500, 2360), TextSource.IMAGE_OCR, "com.twitter.android")
        val offscreenOcr = ScreenTextBlock("o-off", "OffScreen", RectBounds(1100, 400, 1400, 500), TextSource.IMAGE_OCR, "com.twitter.android")
        val validMeme = ScreenTextBlock("o-ok", "图片里的文字", RectBounds(80, 500, 900, 750), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator().filterNonOverlapping(
            ocrBlocks = listOf(statusBarOcr, navBarOcr, offscreenOcr, validMeme),
            accessibilityBlocks = emptyList(),
            insets = insets
        )
        assertEquals(listOf(validMeme), kept)
    }

    @Test
    fun `drops OCR status bar clocks, tiny 1-char icons, and own floating bubble labels`() {
        val insets = ScreenInsets(1080, 2400, statusBarHeight = 90, navBarHeight = 140)
        val noiseBlocks = listOf(
            ScreenTextBlock("clk1", "16:45", RectBounds(30, 120, 150, 170), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("clk2", "9:41 AM", RectBounds(30, 180, 180, 230), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("icon1", "A", RectBounds(50, 300, 90, 340), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("icon2", "赞", RectBounds(50, 350, 95, 395), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("icon3", "★", RectBounds(50, 400, 95, 445), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("bub1", "Dịch", RectBounds(920, 800, 1060, 850), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("bub2", "LIVE", RectBounds(920, 850, 1060, 890), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("bub3", "LIVE+OCR", RectBounds(920, 850, 1060, 890), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("bub4", "•••", RectBounds(920, 890, 1060, 930), TextSource.IMAGE_OCR, "com.twitter.android"),
            ScreenTextBlock("bub5", "Dịch\nLIVE+OCR\n•••", RectBounds(920, 800, 1060, 940), TextSource.IMAGE_OCR, "com.twitter.android")
        )
        val realMeme = ScreenTextBlock("meme", "搞笑配文", RectBounds(100, 500, 800, 620), TextSource.IMAGE_OCR, "com.twitter.android")
        val englishMeme = ScreenTextBlock("meme2", "Watch live stream", RectBounds(100, 660, 800, 740), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator().filterNonOverlapping(
            ocrBlocks = noiseBlocks + listOf(realMeme, englishMeme),
            accessibilityBlocks = emptyList(),
            insets = insets
        )
        assertEquals(listOf(realMeme, englishMeme), kept)
    }
}
