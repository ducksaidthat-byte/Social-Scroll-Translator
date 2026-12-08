package com.livetrans.social.overlay

import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLayoutCalculatorTest {

    @Test
    fun `keeps card strictly inside originalRect and flags truncation on 3x Vietnamese expansion`() {
        val longVi = "Đây là một bản dịch tiếng Việt rất dài gấp ba lần câu tiếng Trung gốc để kiểm tra việc thu nhỏ chữ và cắt gọn dấu ba chấm trong khung cố định."
        val block = TranslatedBlock(
            ScreenTextBlock("1", "短中文句子", RectBounds(40, 300, 540, 390), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", longVi, null, TranslationEngine.ML_KIT_OFFLINE
        )
        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(block), 1080, 2400, 1.0f, 3.0f)

        assertEquals(1, layouts.size)
        assertEquals(block.block.bounds, layouts[0].cardRect)
        assertEquals(10f, layouts[0].fontSizeSp, 0.01f)
        assertTrue(layouts[0].isTruncated)
        assertTrue(layouts[0].displayText.endsWith("..."))
    }

    @Test
    fun `clamps corner chips within screen bounds and avoids chip overlap on tightly stacked posts`() {
        val topPost = TranslatedBlock(
            ScreenTextBlock("1", "第一条", RectBounds(40, 300, 1060, 360), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Bài một", null, TranslationEngine.ML_KIT_OFFLINE
        )
        val bottomPost = TranslatedBlock(
            ScreenTextBlock("2", "第二条", RectBounds(40, 365, 1060, 425), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Bài hai", null, TranslationEngine.ML_KIT_OFFLINE
        )

        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(topPost, bottomPost), 1080, 2400, 1.0f, 3.0f)
        val chip1 = layouts[0].chipRect
        val chip2 = layouts[1].chipRect

        assertTrue(chip1.right <= 1080 && chip2.right <= 1080)
        assertEquals(0f, chip1.intersectionRatio(chip2), 0.001f)
    }

    @Test
    fun `nudges colliding chips horizontally left when short stacked cards overlap chip height`() {
        val first = TranslatedBlock(
            ScreenTextBlock("1", "第一条", RectBounds(40, 300, 1060, 340), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Tin đầu", null, TranslationEngine.ML_KIT_OFFLINE
        )
        val second = TranslatedBlock(
            ScreenTextBlock("2", "第二条", RectBounds(40, 342, 1060, 382), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Tin hai", null, TranslationEngine.ML_KIT_OFFLINE
        )
        val third = TranslatedBlock(
            ScreenTextBlock("3", "第三条", RectBounds(40, 348, 1060, 388), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Tin ba", null, TranslationEngine.ML_KIT_OFFLINE
        )

        val layouts = OverlayLayoutCalculator().computeLayouts(
            listOf(first, second, third),
            screenWidth = 1080,
            screenHeight = 2400,
            fontScale = 1.0f,
            density = 3.0f
        )

        assertEquals(3, layouts.size)
        val chips = layouts.map { it.chipRect }
        chips.forEach { chip ->
            assertTrue(chip.isValid())
            assertTrue(chip.left >= 0 && chip.top >= 0 && chip.right <= 1080 && chip.bottom <= 2400)
        }
        assertEquals(0f, chips[0].intersectionRatio(chips[1]), 0.001f)
        assertEquals(0f, chips[0].intersectionRatio(chips[2]), 0.001f)
        assertEquals(0f, chips[1].intersectionRatio(chips[2]), 0.001f)
        assertTrue(chips[1].right <= chips[0].left)
        assertTrue(chips[2].right <= chips[1].left)
    }

    @Test
    fun `steps font down to fit medium Vietnamese text without truncation when possible`() {
        val mediumVi = "Hôm nay trời Bắc Kinh mưa khá to, mọi người ra ngoài nhớ mang theo ô nhé!"
        val block = TranslatedBlock(
            ScreenTextBlock("m1", "今天北京下大雨了，大家出门记得带伞！", RectBounds(40, 300, 740, 430), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", mediumVi, null, TranslationEngine.ML_KIT_OFFLINE
        )

        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(block), 1080, 2400, 1.0f, 3.0f)
        assertEquals(1, layouts.size)
        assertFalse(layouts[0].isTruncated)
        assertTrue(layouts[0].fontSizeSp in 10f..14f)
        assertEquals(mediumVi, layouts[0].displayText)
    }

    @Test
    fun `clamps off-screen card chip coordinates safely into screen viewport`() {
        val block = TranslatedBlock(
            ScreenTextBlock("edge", "测试", RectBounds(-30, -25, 1180, 110), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Thử nghiệm", null, TranslationEngine.ML_KIT_OFFLINE
        )

        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(block), 1080, 2400, 1.0f, 3.0f)
        val chip = layouts[0].chipRect

        assertEquals(block.block.bounds, layouts[0].cardRect)
        assertTrue(chip.left >= 0 && chip.top >= 0 && chip.right <= 1080 && chip.bottom <= 2400)
    }

    @Test
    fun `truncates long spaceless CJK and emoji text cleanly without splitting UTF-16 surrogates`() {
        val originalCjkWithEmoji = "今天天气太好了😀😀😀大家一起去公园散步吧顺便买杯奶茶喝真的很开心呀不要忘记带伞"
        val block = TranslatedBlock(
            ScreenTextBlock("cjk", originalCjkWithEmoji, RectBounds(40, 300, 420, 385), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh",
            "Bản dịch ngắn",
            null,
            TranslationEngine.ML_KIT_OFFLINE,
            showingOriginal = true
        )

        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(block), 1080, 2400, 1.0f, 3.0f)
        assertEquals(1, layouts.size)
        val display = layouts[0].displayText
        assertTrue(layouts[0].isTruncated)
        assertTrue(display.endsWith("..."))
        val beforeEllipsis = display.removeSuffix("...")
        for (i in beforeEllipsis.indices) {
            val ch = beforeEllipsis[i]
            if (ch.isHighSurrogate()) {
                assertTrue("Unpaired high surrogate at $i", i + 1 < beforeEllipsis.length && beforeEllipsis[i + 1].isLowSurrogate())
            }
            if (ch.isLowSurrogate()) {
                assertTrue("Unpaired low surrogate at $i", i > 0 && beforeEllipsis[i - 1].isHighSurrogate())
            }
        }
    }

    @Test
    fun `skips invalid block bounds and returns empty list on zero viewport`() {
        val invalid = TranslatedBlock(
            ScreenTextBlock("bad", "你好", RectBounds(100, 100, 50, 50), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Xin chào", null, TranslationEngine.ML_KIT_OFFLINE
        )
        val valid = TranslatedBlock(
            ScreenTextBlock("ok", "你好", RectBounds(40, 300, 600, 380), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", "Xin chào", null, TranslationEngine.ML_KIT_OFFLINE
        )

        val calc = OverlayLayoutCalculator()
        assertEquals(1, calc.computeLayouts(listOf(invalid, valid), 1080, 2400, 1.0f, 3.0f).size)
        assertTrue(calc.computeLayouts(listOf(valid), 0, 2400, 1.0f, 3.0f).isEmpty())
        assertTrue(calc.computeLayouts(listOf(valid), 1080, 0, 1.0f, 3.0f).isEmpty())
    }
}
