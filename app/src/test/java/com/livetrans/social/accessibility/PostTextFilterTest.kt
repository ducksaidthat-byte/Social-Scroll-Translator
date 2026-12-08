package com.livetrans.social.accessibility

import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.TextSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostTextFilterTest {
    private val insets = ScreenInsets(1080, 2400, statusBarHeight = 90, navBarHeight = 140)
    private val filter = PostTextFilter()
    private val xPkg = setOf("com.twitter.android")

    @Test
    fun `filters out X metadata noise and keeps Chinese post body`() {
        val nodes = listOf(
            NodeSnapshot("16:45", RectBounds(10, 10, 120, 70), "TextView", null, true), // status bar
            NodeSnapshot("@elonmusk", RectBounds(100, 200, 400, 250), "TextView", null, true),
            NodeSnapshot("2h", RectBounds(420, 200, 480, 250), "TextView", null, true),
            NodeSnapshot("1.2K", RectBounds(100, 800, 200, 850), "TextView", null, true),
            NodeSnapshot("https://t.co/abc123", RectBounds(100, 600, 600, 650), "TextView", null, true),
            NodeSnapshot("今天北京下雨了，大家出门记得带伞！", RectBounds(100, 300, 980, 520), "TextView", null, true),
            NodeSnapshot("Home", RectBounds(100, 2300, 300, 2380), "TextView", null, true) // nav bar
        )
        val result = filter.extractPostBlocks("com.twitter.android", xPkg, nodes, insets)
        assertEquals(1, result.size)
        assertEquals("今天北京下雨了，大家出门记得带伞！", result[0].text)
        assertEquals(TextSource.ACCESSIBILITY_POST, result[0].source)
        assertEquals("com.twitter.android", result[0].packageName)
    }

    @Test
    fun `returns empty list for non-allowlisted package`() {
        val nodes = listOf(NodeSnapshot("你好世界今天天气真好", RectBounds(50, 300, 900, 500), "TextView", null, true))
        val result = filter.extractPostBlocks("com.android.settings", xPkg, nodes, insets)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `filters out timestamps counters handles urls short labels and clickable buttons`() {
        val nodes = listOf(
            NodeSnapshot("@user_name_99", RectBounds(50, 300, 400, 350), "TextView", null, true),
            NodeSnapshot("15m", RectBounds(50, 360, 120, 400), "TextView", null, true),
            NodeSnapshot("2026/12/08", RectBounds(50, 410, 250, 450), "TextView", null, true),
            NodeSnapshot("2026-12-08", RectBounds(50, 460, 250, 500), "TextView", null, true),
            NodeSnapshot("45", RectBounds(50, 510, 100, 550), "TextView", null, true),
            NodeSnapshot("1.5万", RectBounds(50, 560, 150, 600), "TextView", null, true),
            NodeSnapshot("3.4M", RectBounds(50, 610, 150, 650), "TextView", null, true),
            NodeSnapshot("http://example.com/path?q=1", RectBounds(50, 660, 700, 700), "TextView", null, true),
            NodeSnapshot("Ad", RectBounds(50, 710, 100, 750), "TextView", null, true),
            NodeSnapshot("Rep", RectBounds(50, 760, 140, 800), "TextView", null, true),
            NodeSnapshot("赞", RectBounds(50, 810, 100, 850), "TextView", null, true),
            NodeSnapshot("Follow", RectBounds(800, 300, 1000, 360), "Button", null, true, isClickableButton = true),
            NodeSnapshot("This is a real English post with @mention inside.", RectBounds(50, 900, 950, 1050), "TextView", null, true),
            NodeSnapshot("你好！", RectBounds(50, 1100, 300, 1160), "TextView", null, true)
        )

        val result = filter.extractPostBlocks("com.twitter.android", xPkg, nodes, insets)
        assertEquals(2, result.size)
        assertEquals("This is a real English post with @mention inside.", result[0].text)
        assertEquals("你好！", result[1].text)
    }

    @Test
    fun `enforces visibility valid bounds and inset boundaries`() {
        val nodes = listOf(
            NodeSnapshot("Hidden text that is long enough", RectBounds(50, 400, 900, 500), "TextView", null, false),
            NodeSnapshot("Invalid width bounds text", RectBounds(500, 400, 500, 500), "TextView", null, true),
            NodeSnapshot("Midpoint on status bar edge", RectBounds(50, 40, 900, 140), "TextView", null, true), // midY = 90
            NodeSnapshot("Midpoint on nav bar edge", RectBounds(50, 2210, 900, 2310), "TextView", null, true), // midY = 2260
            NodeSnapshot("Visible post strictly inside viewport", RectBounds(50, 500, 900, 650), "TextView", null, true)
        )

        val result = filter.extractPostBlocks("com.twitter.android", xPkg, nodes, insets)
        assertEquals(1, result.size)
        assertEquals("Visible post strictly inside viewport", result[0].text)
    }

    @Test
    fun `deduplicates identical text and bounds and generates stable IDs`() {
        val bounds1 = RectBounds(100, 400, 900, 520)
        val bounds2 = RectBounds(100, 800, 900, 920)
        val nodes = listOf(
            NodeSnapshot("今天天气真不错，适合出去散步", bounds1, "TextView", null, true),
            NodeSnapshot("今天天气真不错，适合出去散步", bounds1, "TextView", null, true),
            NodeSnapshot("今天天气真不错，适合出去散步", bounds2, "TextView", null, true)
        )

        val firstRun = filter.extractPostBlocks("com.twitter.android", xPkg, nodes, insets)
        val secondRun = filter.extractPostBlocks("com.twitter.android", xPkg, nodes, insets)

        assertEquals(2, firstRun.size)
        assertEquals(firstRun[0].id, secondRun[0].id)
        assertEquals(firstRun[1].id, secondRun[1].id)
        assertNotEquals(firstRun[0].id, firstRun[1].id)
    }

    @Test
    fun `same-row identical text nodes with equal top and different left produce distinct block IDs`() {
        val leftNode = NodeSnapshot(
            text = "今天天气真好",
            bounds = RectBounds(left = 40, top = 320, right = 480, bottom = 440),
            className = "TextView",
            viewIdResourceName = null,
            isVisibleToUser = true
        )
        val rightNode = NodeSnapshot(
            text = "今天天气真好",
            bounds = RectBounds(left = 540, top = 320, right = 980, bottom = 440),
            className = "TextView",
            viewIdResourceName = null,
            isVisibleToUser = true
        )

        val blocks = filter.extractPostBlocks("com.twitter.android", xPkg, listOf(leftNode, rightNode), insets)
        assertEquals(2, blocks.size)
        assertNotEquals(blocks[0].id, blocks[1].id)
        assertTrue(blocks[0].id.endsWith(":320:40"))
        assertTrue(blocks[1].id.endsWith(":320:540"))
    }
}
