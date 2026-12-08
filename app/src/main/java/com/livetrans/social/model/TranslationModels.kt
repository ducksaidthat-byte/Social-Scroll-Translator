package com.livetrans.social.model

/**
 * Screen-space rectangle in pixels using Android's left/top inclusive, right/bottom exclusive convention.
 */
data class RectBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int
        get() = right - left

    val height: Int
        get() = bottom - top

    fun isValid(): Boolean = width > 0 && height > 0

    /**
     * Returns intersectionArea / min(this.area, other.area), or 0f if either rect is invalid or non-overlapping.
     */
    fun intersectionRatio(other: RectBounds): Float {
        if (!isValid() || !other.isValid()) return 0f

        val interLeft = maxOf(left, other.left)
        val interTop = maxOf(top, other.top)
        val interRight = minOf(right, other.right)
        val interBottom = minOf(bottom, other.bottom)
        if (interRight <= interLeft || interBottom <= interTop) return 0f

        val intersectionArea = (interRight - interLeft).toLong() * (interBottom - interTop).toLong()
        val thisArea = width.toLong() * height.toLong()
        val otherArea = other.width.toLong() * other.height.toLong()
        val minArea = minOf(thisArea, otherArea)
        if (minArea <= 0L) return 0f

        return intersectionArea.toFloat() / minArea.toFloat()
    }
}

enum class TextSource {
    ACCESSIBILITY_POST,
    IMAGE_OCR
}

enum class TranslationEngine {
    ML_KIT_OFFLINE,
    AI_CLOUD
}

enum class AiProvider {
    GEMINI,
    OPENAI_COMPATIBLE
}

enum class TranslationStyle {
    LITERAL,
    SOCIAL_NATURAL
}

data class ScreenTextBlock(
    val id: String,
    val text: String,
    val bounds: RectBounds,
    val source: TextSource,
    val packageName: String
)

data class TranslatedBlock(
    val block: ScreenTextBlock,
    val sourceLang: String,
    val translatedText: String,
    val slangNote: String? = null,
    val engine: TranslationEngine,
    val showingOriginal: Boolean = false
)

data class OverlayAppearance(
    val backgroundAlpha: Float = 0.88f,
    val fontScale: Float = 1.0f,
    val adaptiveTheme: Boolean = true
)

data class AppConfig(
    val targetLang: String = "vi",
    val allowedPackages: Set<String> = setOf("com.twitter.android"),
    val imageOcrEnabled: Boolean = false,
    val scrollDebounceMs: Long = 300L,
    val aiProvider: AiProvider = AiProvider.GEMINI,
    val aiBaseUrl: String = "https://generativelanguage.googleapis.com",
    val aiModel: String = "gemini-2.5-flash",
    val translationStyle: TranslationStyle = TranslationStyle.SOCIAL_NATURAL,
    val overlayAppearance: OverlayAppearance = OverlayAppearance()
)
