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
 * Primarily supports zh, en, ja, ko -> vi without requiring network access once models are downloaded.
 */
class MlKitTranslationEngine : OfflineTranslator {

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
        if (text.isBlank()) return UNDETERMINED

        val identified = languageIdentifier.identifyLanguage(text).awaitResult()
        val normalized = normalizeLanguageTag(identified)
        return if (normalized == UNDETERMINED) {
            inferCjkScriptFallback(text)
        } else {
            normalized
        }
    }

    override suspend fun translate(text: String, sourceLang: String, targetLang: String): String {
        val sourceTag = resolveTranslateLanguage(sourceLang)
            ?: throw IllegalArgumentException("Unsupported source language: $sourceLang")
        val targetTag = resolveTranslateLanguage(targetLang)
            ?: throw IllegalArgumentException("Unsupported target language: $targetLang")

        if (sourceTag == targetTag || text.isBlank()) {
            return text
        }

        val translator = getOrCreateTranslator(sourceTag, targetTag)
        translator.downloadModelIfNeeded(downloadConditions).awaitCompletion()
        return translator.translate(text).awaitResult()
    }

    override suspend fun isModelDownloaded(langCode: String): Boolean {
        val translateLang = resolveTranslateLanguage(langCode) ?: return false
        val model = TranslateRemoteModel.Builder(translateLang).build()
        return modelManager.isModelDownloaded(model).awaitResult()
    }

    override suspend fun downloadModel(langCode: String) {
        val translateLang = resolveTranslateLanguage(langCode)
            ?: throw IllegalArgumentException("Unsupported language model: $langCode")

        downloadSingleModel(translateLang)
        if (translateLang != TranslateLanguage.VIETNAMESE) {
            downloadSingleModel(TranslateLanguage.VIETNAMESE)
        }
    }

    override suspend fun deleteModel(langCode: String) {
        val translateLang = resolveTranslateLanguage(langCode)
            ?: throw IllegalArgumentException("Unsupported language model: $langCode")

        val iterator = translators.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.first == translateLang || entry.key.second == translateLang) {
                entry.value.close()
                iterator.remove()
            }
        }

        val model = TranslateRemoteModel.Builder(translateLang).build()
        modelManager.deleteDownloadedModel(model).awaitCompletion()
    }

    fun close() {
        translators.values.forEach { it.close() }
        translators.clear()
        languageIdentifier.close()
    }

    private suspend fun downloadSingleModel(translateLang: String) {
        val model = TranslateRemoteModel.Builder(translateLang).build()
        modelManager.download(model, downloadConditions).awaitCompletion()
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

    private fun resolveTranslateLanguage(langCode: String): String? {
        val normalized = normalizeLanguageTag(langCode)
        if (normalized == UNDETERMINED) return null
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

    companion object {
        private const val UNDETERMINED = LanguageIdentifier.UNDETERMINED_LANGUAGE_TAG
        val SUPPORTED_SOURCE_LANGUAGES: List<String> = listOf("zh", "en", "ja", "ko")
        const val DEFAULT_TARGET_LANGUAGE: String = "vi"
    }
}
