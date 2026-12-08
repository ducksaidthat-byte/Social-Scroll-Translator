package com.livetrans.social.ocr

import com.livetrans.social.accessibility.ScreenInsets
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import java.util.Locale

/**
 * Filters out OCR text blocks that fall outside the viewport insets, match UI noise
 * (status bar clocks, tiny 1-char icons, our own floating bubble labels), or spatially
 * overlap with text blocks already extracted via the Accessibility tree.
 */
class OcrRegionDeduplicator(
    private val overlapThreshold: Float = 0.5f
) {
    init {
        require(overlapThreshold in 0f..1f) {
            "overlapThreshold must be between 0f and 1f, got $overlapThreshold"
        }
    }

    fun filterNonOverlapping(
        ocrBlocks: List<ScreenTextBlock>,
        accessibilityBlocks: List<ScreenTextBlock>,
        insets: ScreenInsets? = null
    ): List<ScreenTextBlock> {
        if (ocrBlocks.isEmpty()) return emptyList()

        return ocrBlocks.filter { ocr ->
            if (!ocr.bounds.isValid() || ocr.text.isBlank()) {
                return@filter false
            }
            if (insets != null && !isWithinViewport(ocr.bounds, insets)) {
                return@filter false
            }
            if (isNoiseText(ocr.text)) {
                return@filter false
            }
            accessibilityBlocks.none { existing ->
                ocr.bounds.intersectionRatio(existing.bounds) >= overlapThreshold
            }
        }
    }

    private fun isWithinViewport(bounds: RectBounds, insets: ScreenInsets): Boolean {
        if (insets.screenWidth > 0 && (bounds.right <= 0 || bounds.left >= insets.screenWidth)) {
            return false
        }
        if (insets.screenHeight <= 0) {
            return true
        }
        val midY = (bounds.top.toLong() + bounds.bottom.toLong()) / 2.0
        val maxY = insets.screenHeight - insets.navBarHeight
        return midY > insets.statusBarHeight && midY < maxY
    }

    private fun isNoiseText(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return true
        if (CLOCK_TIME_REGEX.matches(text)) return true
        if (isBubbleOverlayLabel(text)) return true

        val nonWhitespace = text.filter { !it.isWhitespace() }
        if (nonWhitespace.length <= 1) return true

        val lettersOrDigits = nonWhitespace.filter { it.isLetterOrDigit() }
        return lettersOrDigits.isEmpty()
    }

    private fun isBubbleOverlayLabel(text: String): Boolean {
        val lines = text.lines()
            .map { it.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, "") }
            .filter { it.isNotEmpty() }
        if (lines.isNotEmpty() && lines.all { it in BUBBLE_LABELS }) {
            return true
        }
        val joined = text.lowercase(Locale.ROOT)
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        return joined in BUBBLE_COMBINED_LABELS
    }

    private companion object {
        val CLOCK_TIME_REGEX = Regex("^\\d{1,2}:\\d{2}(\\s?[AP]M)?$", RegexOption.IGNORE_CASE)
        val WHITESPACE_REGEX = Regex("\\s+")
        val BUBBLE_LABELS = setOf(
            "dịch",
            "live",
            "live+ocr",
            "tắt",
            "•••",
            "...",
            "⋯"
        )
        val BUBBLE_COMBINED_LABELS = setOf(
            "dịch live",
            "dịch live+ocr",
            "dịch tắt",
            "dịch live •••",
            "dịch live+ocr •••",
            "dịch tắt •••",
            "live •••",
            "live+ocr •••",
            "tắt •••"
        )
    }
}
