package com.livetrans.social.ocr

import com.livetrans.social.model.ScreenTextBlock

/**
 * Filters out OCR text blocks that spatially overlap with text blocks already extracted
 * via the Accessibility tree, preserving only distinct text regions (such as text inside images).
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
        accessibilityBlocks: List<ScreenTextBlock>
    ): List<ScreenTextBlock> {
        if (ocrBlocks.isEmpty()) return emptyList()

        return ocrBlocks.filter { ocr ->
            if (!ocr.bounds.isValid() || ocr.text.isBlank()) {
                return@filter false
            }
            accessibilityBlocks.none { existing ->
                ocr.bounds.intersectionRatio(existing.bounds) >= overlapThreshold
            }
        }
    }
}
