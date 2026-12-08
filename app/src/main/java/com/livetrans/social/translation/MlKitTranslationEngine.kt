package com.livetrans.social.translation

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

interface OfflineTranslator {
    suspend fun identifyLanguage(text: String): String
    suspend fun translate(text: String, sourceLang: String, targetLang: String): String
    suspend fun isModelDownloaded(langCode: String): Boolean
    suspend fun downloadModel(langCode: String)
    suspend fun deleteModel(langCode: String)
}

/**
 * Offline language identification and translation powered by Google ML Kit.
 * Strictly gates translation to supported source languages (`zh`, `en`, `ja`, `ko` -> `vi`)
 * and never triggers implicit model downloads during live translation.
 */
class MlKitTranslationEngine internal constructor(
    private val backend: Backend
) : OfflineTranslator {

    constructor() : this(DefaultMlKitBackend())

    internal interface Backend {
        suspend fun identifyLanguage(text: String): String
        suspend fun translate(text: String, sourceLang: String, targetLang: String): String
        suspend fun isModelDownloaded(langCode: String): Boolean
        suspend fun downloadModel(langCode: String)
        suspend fun deleteModel(langCode: String)
        fun close()
    }

    override suspend fun identifyLanguage(text: String): String {
        if (text.isBlank()) return UNDETERMINED

        val identified = backend.identifyLanguage(text)
        val normalized = normalizeLanguageTag(identified)
        return if (normalized == UNDETERMINED) {
            inferCjkScriptFallback(text)
        } else {
            normalized
        }
    }

    override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
        val normalizedSource = normalizeLanguageTag(sourceLang)
        val normalizedTarget = normalizeLanguageTag(targetLang)
        if (normalizedSource == DEFAULT_TARGET_LANGUAGE && normalizedTarget == DEFAULT_TARGET_LANGUAGE) {
            return text
        }

        val sourceTag = resolveSupportedSourceLanguage(normalizedSource)
            ?: throw IllegalArgumentException("Unsupported source language: $sourceLang")
        val targetTag = resolveSupportedTargetLanguage(normalizedTarget)
            ?: throw IllegalArgumentException("Unsupported target language: $targetLang")

        if (text.isBlank()) {
            return text
        }

        if (!backend.isModelDownloaded(sourceTag) || !backend.isModelDownloaded(targetTag)) {
            throw IllegalStateException("Offline model not downloaded for $sourceTag -> $targetTag")
        }

        return backend.translate(text, sourceTag, targetTag)
    }

    override suspend fun isModelDownloaded(langCode: String): Boolean {
        val translateLang = resolveSupportedModelLanguage(langCode) ?: return false
        if (!backend.isModelDownloaded(translateLang)) return false
        val targetTag = resolveSupportedTargetLanguage(DEFAULT_TARGET_LANGUAGE) ?: return false
        if (translateLang == targetTag) return true
        return backend.isModelDownloaded(targetTag)
    }

    override suspend fun downloadModel(langCode: String) {
        val translateLang = resolveSupportedModelLanguage(langCode)
            ?: throw IllegalArgumentException("Unsupported language model: $langCode")

        backend.downloadModel(translateLang)
        val targetTag = resolveSupportedTargetLanguage(DEFAULT_TARGET_LANGUAGE)
            ?: throw IllegalStateException("Unsupported target language: $DEFAULT_TARGET_LANGUAGE")
        if (translateLang != targetTag) {
            backend.downloadModel(targetTag)
        }
    }

    override suspend fun deleteModel(langCode: String) {
        val translateLang = resolveSupportedModelLanguage(langCode)
            ?: throw IllegalArgumentException("Unsupported language model: $langCode")
        backend.deleteModel(translateLang)
    }

    fun close() {
        backend.close()
    }

    private fun resolveSupportedSourceLanguage(normalizedLang: String): String? {
        if (normalizedLang !in SUPPORTED_SOURCE_SET) return null
        return TranslateLanguage.fromLanguageTag(normalizedLang)
    }

    private fun resolveSupportedTargetLanguage(normalizedLang: String): String? {
        if (normalizedLang != DEFAULT_TARGET_LANGUAGE) return null
        return TranslateLanguage.fromLanguageTag(normalizedLang)
    }

    private fun resolveSupportedModelLanguage(langCode: String): String? {
        val normalized = normalizeLanguageTag(langCode)
        if (normalized !in SUPPORTED_MODEL_SET) return null
        return TranslateLanguage.fromLanguageTag(normalized)
    }

    private fun normalizeLanguageTag(rawTag: String): String {
        val trimmed = rawTag.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty() || trimmed == UNDETERMINED || trimmed == "zh-latn") {
            return UNDETERMINED
        }
        return trimmed.substringBefore('-')
    }

    private fun inferCjkScriptFallback(text: String): String {
        var hasHan = false
        for (ch in text) {
            when (Character.UnicodeScript.of(ch.code)) {
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA -> return "ja"
                Character.UnicodeScript.HANGUL -> return "ko"
                Character.UnicodeScript.HAN -> hasHan = true
                else -> Unit
            }
        }
        return if (hasHan) "zh" else UNDETERMINED
    }

    private class DefaultMlKitBackend : Backend {

        private val languageIdentifier: LanguageIdentifier by lazy {
            LanguageIdentification.getClient()
        }
        private val modelManager: RemoteModelManager by lazy {
            RemoteModelManager.getInstance()
        }
        private val downloadConditions: DownloadConditions by lazy {
            DownloadConditions.Builder().build()
        }
        private val translators = ConcurrentHashMap<Pair<String, String>, Translator>()

        override suspend fun identifyLanguage(text: String): String {
            return languageIdentifier.identifyLanguage(text).awaitResult()
        }

        override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
            val translator = getOrCreateTranslator(sourceLang, targetLang)
            return translator.translate(text).awaitResult()
        }

        override suspend fun isModelDownloaded(langCode: String): Boolean {
            val model = TranslateRemoteModel.Builder(langCode).build()
            return modelManager.isModelDownloaded(model).awaitResult()
        }

        override suspend fun downloadModel(langCode: String) {
            val model = TranslateRemoteModel.Builder(langCode).build()
            modelManager.download(model, downloadConditions).awaitCompletion()
        }

        override suspend fun deleteModel(langCode: String) {
            val iterator = translators.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.first == langCode || entry.key.second == langCode) {
                    entry.value.close()
                    iterator.remove()
                }
            }
            val model = TranslateRemoteModel.Builder(langCode).build()
            modelManager.deleteDownloadedModel(model).awaitCompletion()
        }

        override fun close() {
            translators.values.forEach { it.close() }
            translators.clear()
            languageIdentifier.close()
        }

        private fun getOrCreateTranslator(sourceTag: String, targetTag: String): Translator {
            return translators.computeIfAbsent(sourceTag to targetTag) { (src, dst) ->
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(src)
                    .setTargetLanguage(dst)
                    .build()
                Translation.getClient(options)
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

        private suspend fun Task<Void>.awaitCompletion(): Unit = suspendCancellableCoroutine { cont ->
            addOnSuccessListener {
                if (cont.isActive) cont.resume(Unit)
            }
            addOnFailureListener { exception ->
                if (cont.isActive) cont.resumeWithException(exception)
            }
            addOnCanceledListener {
                cont.cancel()
            }
        }
    }

    companion object {
        private const val UNDETERMINED = LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG
        val SUPPORTED_SOURCE_LANGUAGES: List<String> = listOf("zh", "en", "ja", "ko")
        const val DEFAULT_TARGET_LANGUAGE: String = "vi"
        private val SUPPORTED_SOURCE_SET: Set<String> = SUPPORTED_SOURCE_LANGUAGES.toSet()
        private val SUPPORTED_MODEL_SET: Set<String> = SUPPORTED_SOURCE_SET + DEFAULT_TARGET_LANGUAGE
    }
}
