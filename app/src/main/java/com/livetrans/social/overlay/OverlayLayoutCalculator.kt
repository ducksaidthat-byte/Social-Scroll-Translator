package com.livetrans.social.overlay

import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.TranslatedBlock
import kotlin.math.floor

data class CardLayoutSpec(
    val blockId: String,
    val cardRect: RectBounds,
    val fontSizeSp: Float,
    val isTruncated: Boolean,
    val chipRect: RectBounds,
    val displayText: String
)

class OverlayLayoutCalculator(
    val minFontSp: Float = 10f,
    val baseFontSp: Float = 14f,
    val chipWidthPx: Int = 132,
    val chipHeightPx: Int = 56
) {

    fun computeLayouts(
        blocks: List<TranslatedBlock>,
        screenWidth: Int,
        screenHeight: Int,
        fontScale: Float,
        density: Float
    ): List<CardLayoutSpec> {
        if (blocks.isEmpty() || screenWidth <= 0 || screenHeight <= 0) {
            return emptyList()
        }

        val safeDensity = density.coerceAtLeast(MIN_DENSITY)
        val safeFontScale = fontScale.coerceAtLeast(MIN_FONT_SCALE)
        val actualChipWidth = chipWidthPx.coerceIn(1, screenWidth)
        val actualChipHeight = chipHeightPx.coerceIn(1, screenHeight)
        val chipGapPx = (CHIP_GAP_DP * safeDensity).toInt().coerceAtLeast(MIN_CHIP_GAP_PX)

        val placedChips = ArrayList<RectBounds>(blocks.size)
        val specs = ArrayList<CardLayoutSpec>(blocks.size)

        for (translatedBlock in blocks) {
            val cardRect = translatedBlock.block.bounds
            if (!cardRect.isValid()) continue

            val rawText = (
                if (translatedBlock.showingOriginal) translatedBlock.block.text
                else translatedBlock.translatedText
                ).trim()

            val textFit = fitTextInCard(
                text = rawText,
                cardRect = cardRect,
                density = safeDensity,
                fontScale = safeFontScale
            )

            val chipRect = placeChipRect(
                cardRect = cardRect,
                chipWidth = actualChipWidth,
                chipHeight = actualChipHeight,
                chipGapPx = chipGapPx,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                placedChips = placedChips
            )
            if (chipRect.isValid()) {
                placedChips.add(chipRect)
            }

            specs.add(
                CardLayoutSpec(
                    blockId = translatedBlock.block.id,
                    cardRect = cardRect,
                    fontSizeSp = textFit.fontSizeSp,
                    isTruncated = textFit.isTruncated,
                    chipRect = chipRect,
                    displayText = textFit.displayText
                )
            )
        }

        return specs
    }

    private data class TextFitResult(
        val fontSizeSp: Float,
        val isTruncated: Boolean,
        val displayText: String
    )

    private fun fitTextInCard(
        text: String,
        cardRect: RectBounds,
        density: Float,
        fontScale: Float
    ): TextFitResult {
        val startFontSp = maxOf(minFontSp, baseFontSp * fontScale)
        if (text.isEmpty()) {
            return TextFitResult(
                fontSizeSp = startFontSp,
                isTruncated = false,
                displayText = ""
            )
        }

        val padX = minOf(CARD_PAD_X_DP * density, cardRect.width * MAX_PAD_X_RATIO)
        val padY = minOf(CARD_PAD_Y_DP * density, cardRect.height * MAX_PAD_Y_RATIO)
        val usableWidthPx = (cardRect.width - 2f * padX).coerceAtLeast(cardRect.width * MIN_USABLE_RATIO)
        val usableHeightPx = (cardRect.height - 2f * padY).coerceAtLeast(cardRect.height * MIN_USABLE_RATIO)

        val candidateFontSizes = buildCandidateFontSizes(startFontSp)
        for (candidateSp in candidateFontSizes) {
            val fontPx = candidateSp * density
            val lineHeightPx = fontPx * LINE_HEIGHT_MULTIPLIER
            val maxLines = computeMaxLines(usableHeightPx, fontPx, lineHeightPx)
            if (maxLines <= 0) continue

            val wrapped = wrapLines(text, usableWidthPx, fontPx)
            if (wrapped.size <= maxLines) {
                return TextFitResult(
                    fontSizeSp = candidateSp,
                    isTruncated = false,
                    displayText = text
                )
            }
        }

        val minFontPx = minFontSp * density
        val minLineHeightPx = minFontPx * LINE_HEIGHT_MULTIPLIER
        val maxLinesAtMin = computeMaxLines(usableHeightPx, minFontPx, minLineHeightPx).coerceAtLeast(1)
        val wrappedAtMin = wrapLines(text, usableWidthPx, minFontPx)
        val truncatedText = truncateWithEllipsis(
            wrappedLines = wrappedAtMin,
            maxLines = maxLinesAtMin,
            usableWidthPx = usableWidthPx,
            fontPx = minFontPx
        )

        return TextFitResult(
            fontSizeSp = minFontSp,
            isTruncated = true,
            displayText = truncatedText
        )
    }

    private fun buildCandidateFontSizes(startFontSp: Float): List<Float> {
        val sizes = ArrayList<Float>()
        var current = startFontSp
        while (current > minFontSp + FONT_EPSILON) {
            sizes.add(current)
            current -= FONT_STEP_SP
        }
        sizes.add(minFontSp)
        return sizes
    }

    private fun computeMaxLines(
        usableHeightPx: Float,
        fontPx: Float,
        lineHeightPx: Float
    ): Int {
        if (usableHeightPx + HEIGHT_EPSILON < fontPx) return 0
        val extraLines = floor(((usableHeightPx - fontPx + HEIGHT_EPSILON) / lineHeightPx).toDouble()).toInt()
        return 1 + extraLines.coerceAtLeast(0)
    }

    private fun wrapLines(text: String, maxWidthPx: Float, fontPx: Float): List<String> {
        val paragraphs = text.split('\n')
        val lines = ArrayList<String>(paragraphs.size * 2)

        for (paragraph in paragraphs) {
            if (paragraph.isEmpty()) {
                lines.add("")
                continue
            }

            val words = paragraph.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                lines.add("")
                continue
            }

            val spaceWidth = measureCharWidth(' ', fontPx)
            var currentLine = StringBuilder()
            var currentWidth = 0f

            for (word in words) {
                val wordWidth = measureTextWidth(word, fontPx)
                if (currentLine.isEmpty()) {
                    if (wordWidth <= maxWidthPx) {
                        currentLine.append(word)
                        currentWidth = wordWidth
                    } else {
                        flushLongWord(word, maxWidthPx, fontPx, lines, currentLine).also {
                            currentWidth = measureTextWidth(currentLine.toString(), fontPx)
                        }
                    }
                } else if (currentWidth + spaceWidth + wordWidth <= maxWidthPx) {
                    currentLine.append(' ').append(word)
                    currentWidth += spaceWidth + wordWidth
                } else {
                    lines.add(currentLine.toString())
                    currentLine.clear()
                    currentWidth = 0f
                    if (wordWidth <= maxWidthPx) {
                        currentLine.append(word)
                        currentWidth = wordWidth
                    } else {
                        flushLongWord(word, maxWidthPx, fontPx, lines, currentLine)
                        currentWidth = measureTextWidth(currentLine.toString(), fontPx)
                    }
                }
            }

            if (currentLine.isNotEmpty()) {
                lines.add(currentLine.toString())
            }
        }

        return lines
    }

    private fun flushLongWord(
        word: String,
        maxWidthPx: Float,
        fontPx: Float,
        completedLines: MutableList<String>,
        remainderBuffer: StringBuilder
    ) {
        val temp = StringBuilder()
        var width = 0f
        for (ch in word) {
            val chWidth = measureCharWidth(ch, fontPx)
            if (temp.isNotEmpty() && !ch.isLowSurrogate() && width + chWidth > maxWidthPx) {
                completedLines.add(temp.toString())
                temp.clear()
                width = 0f
            }
            temp.append(ch)
            width += chWidth
        }
        remainderBuffer.append(temp)
    }

    private fun truncateWithEllipsis(
        wrappedLines: List<String>,
        maxLines: Int,
        usableWidthPx: Float,
        fontPx: Float
    ): String {
        if (wrappedLines.isEmpty()) return ELLIPSIS

        val kept = wrappedLines.take(maxLines).toMutableList()
        val lastIndex = kept.lastIndex
        val lastLine = kept[lastIndex].trimEnd()
        val ellipsisWidth = measureTextWidth(ELLIPSIS, fontPx)

        if (measureTextWidth(lastLine, fontPx) + ellipsisWidth <= usableWidthPx) {
            kept[lastIndex] = if (lastLine.isEmpty()) ELLIPSIS else "$lastLine$ELLIPSIS"
            return kept.joinToString("\n")
        }

        val targetWidth = (usableWidthPx - ellipsisWidth).coerceAtLeast(0f)
        var cutEnd = lastLine.length
        while (cutEnd > 0 && measureTextWidth(lastLine.substring(0, cutEnd), fontPx) > targetWidth) {
            cutEnd--
            if (cutEnd > 0 && lastLine[cutEnd - 1].isHighSurrogate()) {
                cutEnd--
            }
        }

        val prefix = lastLine.substring(0, cutEnd).trimEnd()
        val wordBoundary = prefix.lastIndexOf(' ')
        val cleanPrefix = if (wordBoundary > 0 && wordBoundary >= (prefix.length * 0.7f).toInt()) {
            prefix.substring(0, wordBoundary).trimEnd()
        } else {
            prefix
        }

        kept[lastIndex] = "$cleanPrefix$ELLIPSIS"
        return kept.joinToString("\n")
    }

    private fun measureTextWidth(text: String, fontPx: Float): Float {
        var total = 0f
        for (ch in text) {
            total += measureCharWidth(ch, fontPx)
        }
        return total
    }

    private fun measureCharWidth(ch: Char, fontPx: Float): Float {
        return when {
            ch.isLowSurrogate() -> 0f
            ch.isWhitespace() -> fontPx * 0.30f
            ch in NARROW_CHARS -> fontPx * 0.32f
            ch.code >= CJK_START_CODE -> fontPx * 1.00f
            ch.isUpperCase() -> fontPx * 0.64f
            else -> fontPx * 0.54f
        }
    }

    private fun placeChipRect(
        cardRect: RectBounds,
        chipWidth: Int,
        chipHeight: Int,
        chipGapPx: Int,
        screenWidth: Int,
        screenHeight: Int,
        placedChips: List<RectBounds>
    ): RectBounds {
        val maxLeft = (screenWidth - chipWidth).coerceAtLeast(0)
        val maxTop = (screenHeight - chipHeight).coerceAtLeast(0)
        val startLeft = (cardRect.right - chipWidth).coerceIn(0, maxLeft)
        val startTop = cardRect.top.coerceIn(0, maxTop)

        findNonCollidingLeft(
            startLeft = startLeft,
            top = startTop,
            chipWidth = chipWidth,
            chipHeight = chipHeight,
            chipGapPx = chipGapPx,
            placedChips = placedChips
        )?.let { return it }

        val fallbackTop = (cardRect.top + chipHeight + chipGapPx).coerceIn(0, maxTop)
        if (fallbackTop != startTop && fallbackTop + chipHeight <= cardRect.bottom) {
            findNonCollidingLeft(
                startLeft = startLeft,
                top = fallbackTop,
                chipWidth = chipWidth,
                chipHeight = chipHeight,
                chipGapPx = chipGapPx,
                placedChips = placedChips
            )?.let { return it }
        }

        return RectBounds(0, 0, 0, 0)
    }

    private fun findNonCollidingLeft(
        startLeft: Int,
        top: Int,
        chipWidth: Int,
        chipHeight: Int,
        chipGapPx: Int,
        placedChips: List<RectBounds>
    ): RectBounds? {
        var left = startLeft
        while (left >= 0) {
            val candidate = RectBounds(left, top, left + chipWidth, top + chipHeight)
            val colliding = placedChips.filter { candidate.intersectionRatio(it) > 0f }
            if (colliding.isEmpty()) {
                return candidate
            }
            val leftmost = colliding.minBy { it.left }
            left = leftmost.left - chipWidth - chipGapPx
        }
        return null
    }

    private companion object {
        const val MIN_DENSITY = 0.5f
        const val MIN_FONT_SCALE = 0.5f
        const val FONT_STEP_SP = 1.0f
        const val FONT_EPSILON = 0.05f
        const val HEIGHT_EPSILON = 0.5f
        const val LINE_HEIGHT_MULTIPLIER = 1.20f
        const val CARD_PAD_X_DP = 6f
        const val CARD_PAD_Y_DP = 4f
        const val MAX_PAD_X_RATIO = 0.05f
        const val MAX_PAD_Y_RATIO = 0.08f
        const val MIN_USABLE_RATIO = 0.6f
        const val CHIP_GAP_DP = 4f
        const val MIN_CHIP_GAP_PX = 2
        const val CJK_START_CODE = 0x2E80
        const val ELLIPSIS = "..."
        const val NARROW_CHARS = "ilI.,:;!'|\"`()[]{}"
        val WHITESPACE_REGEX = Regex("\\s+")
    }
}
