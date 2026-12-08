package com.livetrans.social.ocr

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.livetrans.social.model.RectBounds
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TextSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

interface OcrEngine {
    suspend fun recognizeBitmap(bitmap: Bitmap, packageName: String): List<ScreenTextBlock>
    fun close()
}

/**
 * Offline OCR engine backed by ML Kit Chinese Text Recognition v2,
 * which handles Chinese and Latin scripts in a single pass.
 */
class MlKitChineseOcrEngine internal constructor(
    private val backend: Backend
) : OcrEngine {

    constructor() : this(DefaultMlKitOcrBackend())

    internal data class RawOcrBlock(
        val text: String,
        val bounds: RectBounds
    )

    internal interface Backend {
        suspend fun recognize(bitmap: Bitmap): List<RawOcrBlock>
        fun close()
    }

    override suspend fun recognizeBitmap(bitmap: Bitmap, packageName: String): List<ScreenTextBlock> {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return emptyList()
        }

        val rawBlocks = backend.recognize(bitmap)
        if (rawBlocks.isEmpty()) return emptyList()

        val result = ArrayList<ScreenTextBlock>(rawBlocks.size)
        for (raw in rawBlocks) {
            val normalizedText = raw.text.trim()
            if (normalizedText.isEmpty() || !raw.bounds.isValid()) {
                continue
            }
            val id = "$packageName:ocr:${normalizedText.hashCode()}:${raw.bounds.left}:${raw.bounds.top}"
            result.add(
                ScreenTextBlock(
                    id = id,
                    text = normalizedText,
                    bounds = raw.bounds,
                    source = TextSource.IMAGE_OCR,
                    packageName = packageName
                )
            )
        }
        return result
    }

    override fun close() {
        backend.close()
    }

    private class DefaultMlKitOcrBackend : Backend {
        private val recognizerLock = Any()
        private val closed = AtomicBoolean(false)

        @Volatile
        private var recognizer: TextRecognizer? = null

        override suspend fun recognize(bitmap: Bitmap): List<RawOcrBlock> {
            val client = getOrCreateRecognizer() ?: return emptyList()
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            val visionText = client.process(inputImage).awaitResult()
            return visionText.textBlocks.mapNotNull { block ->
                val box = block.boundingBox ?: return@mapNotNull null
                val bounds = RectBounds(box.left, box.top, box.right, box.bottom)
                val text = block.text
                if (text.isBlank() || !bounds.isValid()) {
                    null
                } else {
                    RawOcrBlock(text = text, bounds = bounds)
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(recognizerLock) {
                recognizer?.close()
                recognizer = null
            }
        }

        private fun getOrCreateRecognizer(): TextRecognizer? {
            if (closed.get()) return null
            recognizer?.let { return it }
            return synchronized(recognizerLock) {
                if (closed.get()) {
                    null
                } else {
                    recognizer ?: TextRecognition.getClient(
                        ChineseTextRecognizerOptions.Builder().build()
                    ).also { recognizer = it }
                }
            }
        }

        private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
            addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            addOnFailureListener { exception ->
                if (cont.isActive) cont.resumeWithException(exception)
            }
            addOnCanceledListener {
                cont.cancel()
            }
        }
    }
}
