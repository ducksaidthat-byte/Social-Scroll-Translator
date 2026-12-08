package com.livetrans.social.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayLineFittingTest {

    @Test
    fun `reduces maxLines when rendered StaticLayout height exceeds availHeight on borderline cards`() {
        // availHeight = 100f, lineSpacing = 33f -> initial maxLines = 3
        // Simulate real font height (with 5% extra leading/diacritics) = 35f per line:
        // 3 lines = 105f > 100f -> must step down to 2 lines (70f <= 100f) so TruncateAt.END ellipsizes instead of clipping.
        val fittedMaxLines = findFittingMaxLines(
            availHeight = 100f,
            lineSpacingPx = 33f,
            measureHeightAtMaxLines = { lines -> lines * 35 }
        )

        assertEquals(2, fittedMaxLines)
    }

    @Test
    fun `keeps initial maxLines when rendered layout height fits inside availHeight`() {
        val fittedMaxLines = findFittingMaxLines(
            availHeight = 100f,
            lineSpacingPx = 33f,
            measureHeightAtMaxLines = { lines -> lines * 33 }
        )

        assertEquals(3, fittedMaxLines)
    }

    @Test
    fun `clamps maxLines to at least 1 even when single line is taller than availHeight`() {
        val fittedMaxLines = findFittingMaxLines(
            availHeight = 25f,
            lineSpacingPx = 30f,
            measureHeightAtMaxLines = { lines -> lines * 34 }
        )

        assertEquals(1, fittedMaxLines)
    }

    @Test
    fun `reduces maxLines from 2 down to 1 when 2 lines exceed availHeight`() {
        val fittedMaxLines = findFittingMaxLines(
            availHeight = 62f,
            lineSpacingPx = 30f,
            measureHeightAtMaxLines = { lines -> lines * 33 }
        )

        assertEquals(1, fittedMaxLines)
    }
}
