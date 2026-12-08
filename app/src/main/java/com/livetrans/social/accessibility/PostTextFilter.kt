package com.livetrans.social.accessibility

import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource

class PostTextFilter {

    fun extractPostBlocks(
        packageName: String,
        allowedPackages: Set<String>,
        nodes: List<NodeSnapshot>,
        insets: ScreenInsets
    ): List<ScreenTextBlock> {
        if (packageName !in allowedPackages) return emptyList()

        val seen = HashSet<Pair<String, RectBounds>>()
        val result = ArrayList<ScreenTextBlock>(nodes.size)

        for (node in nodes) {
            if (!node.isVisibleToUser || node.isClickableButton || !node.bounds.isValid()) {
                continue
            }
            if (!isWithinViewport(node.bounds, insets)) {
                continue
            }

            val normalized = node.text.trim()
            if (isNoiseText(normalized)) {
                continue
            }

            if (!seen.add(normalized to node.bounds)) {
                continue
            }

            val id = "$packageName:${normalized.hashCode()}:${node.bounds.top}:${node.bounds.left}"
            result.add(
                ScreenTextBlock(
                    id = id,
                    text = normalized,
                    bounds = node.bounds,
                    source = TextSource.ACCESSIBILITY_POST,
                    packageName = packageName
                )
            )
        }

        return result
    }

    private fun isWithinViewport(bounds: RectBounds, insets: ScreenInsets): Boolean {
        if (insets.screenWidth > 0 && (bounds.right <= 0 || bounds.left >= insets.screenWidth)) {
            return false
        }
        val midY = (bounds.top.toLong() + bounds.bottom.toLong()) / 2.0
        val maxY = insets.screenHeight - insets.navBarHeight
        return midY > insets.statusBarHeight && midY < maxY
    }

    private fun isNoiseText(text: String): Boolean {
        if (text.isEmpty()) return true
        if (HANDLE_REGEX.matches(text)) return true
        if (RELATIVE_TIME_REGEX.matches(text)) return true
        if (DATE_REGEX.matches(text)) return true
        if (CLOCK_TIME_REGEX.matches(text)) return true
        if (COUNTER_REGEX.matches(text)) return true
        if (URL_REGEX.matches(text)) return true

        val nonWhitespace = text.filter { !it.isWhitespace() }
        if (nonWhitespace.isEmpty()) return true

        val lettersOrDigits = nonWhitespace.filter { it.isLetterOrDigit() }
        if (lettersOrDigits.isEmpty()) return true

        val isCjkOnly = lettersOrDigits.all { isCjkChar(it) }
        return if (isCjkOnly) {
            lettersOrDigits.length < 2
        } else {
            nonWhitespace.length < 4
        }
    }

    private fun isCjkChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0xF900..0xFAFF ||
            code in 0x3040..0x30FF ||
            code in 0xAC00..0xD7AF
    }

    private companion object {
        val HANDLE_REGEX = Regex("^@\\S+$")
        val RELATIVE_TIME_REGEX = Regex("^\\d+[smhdw]$", RegexOption.IGNORE_CASE)
        val DATE_REGEX = Regex("^\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}$")
        val CLOCK_TIME_REGEX = Regex("^\\d{1,2}:\\d{2}(\\s?[AP]M)?$", RegexOption.IGNORE_CASE)
        val COUNTER_REGEX = Regex("^\\d+([.,]\\d+)?[KMBkmb万亿]?$")
        val URL_REGEX = Regex("^(https?://|www\\.)\\S+$", RegexOption.IGNORE_CASE)
    }
}
