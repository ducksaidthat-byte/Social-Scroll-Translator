package com.livetrans.social.translation

import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.ScreenTextBlock
import com.livetrans.social.model.TranslatedBlock
import com.livetrans.social.model.TranslationEngine
import kotlinx.coroutines.CancellationException

/**
 * Coordinates live offline translation (with LRU caching and stale-generation dropping)
 * and explicit user-triggered AI re-translation.
 */
class TranslationCoordinator(
    private val offline: OfflineTranslator,
    private val ai: AiTranslator,
    private val cache: TranslationCache
) {

    /**
     * Translates a screen batch during live scrolling using LRU cache + offline ML Kit only.
     * Never invokes [ai]. Drops stale batches by returning `null` if `generationId != currentGeneration()`
     * before, during, or after async translation work.
     */
    suspend fun translateLiveBatch(
        blocks: List<ScreenTextBlock>,
        config: AppConfig,
        generationId: Long,
        currentGeneration: () -> Long
    ): List<TranslatedBlock>? {
        if (generationId != currentGeneration()) return null
        if (blocks.isEmpty()) return emptyList()

        val translatedBlocks = ArrayList<TranslatedBlock>(blocks.size)
        for (block in blocks) {
            if (generationId != currentGeneration()) return null
            if (block.text.isBlank()) continue

            val textHash = block.text.hashCode()
            val aiCacheKey = CacheKey(textHash, config.targetLang, TranslationEngine.AI_CLOUD)
            val cachedAi = cache.get(aiCacheKey)
            if (cachedAi != null && !cachedAi.sourceLang.equals(config.targetLang, ignoreCase = true)) {
                translatedBlocks.add(
                    TranslatedBlock(
                        block = block,
                        sourceLang = cachedAi.sourceLang,
                        translatedText = cachedAi.translatedText,
                        slangNote = cachedAi.slangNote,
                        engine = TranslationEngine.AI_CLOUD
                    )
                )
                continue
            }

            val offlineCacheKey = CacheKey(textHash, config.targetLang, TranslationEngine.ML_KIT_OFFLINE)
            val cachedOffline = cache.get(offlineCacheKey)
            if (cachedOffline != null && !cachedOffline.sourceLang.equals(config.targetLang, ignoreCase = true)) {
                translatedBlocks.add(
                    TranslatedBlock(
                        block = block,
                        sourceLang = cachedOffline.sourceLang,
                        translatedText = cachedOffline.translatedText,
                        slangNote = cachedOffline.slangNote,
                        engine = TranslationEngine.ML_KIT_OFFLINE
                    )
                )
                continue
            }

            val sourceLang = try {
                offline.identifyLanguage(block.text)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                continue
            }

            if (generationId != currentGeneration()) return null
            if (sourceLang.equals(config.targetLang, ignoreCase = true) || sourceLang == UNDETERMINED_LANG) {
                continue
            }

            val translatedText = try {
                offline.translate(block.text, sourceLang, config.targetLang)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                continue
            }

            if (generationId != currentGeneration()) return null
            if (translatedText.isBlank()) continue

            cache.put(
                offlineCacheKey,
                CachedTranslation(
                    sourceLang = sourceLang,
                    translatedText = translatedText,
                    slangNote = null
                )
            )
            translatedBlocks.add(
                TranslatedBlock(
                    block = block,
                    sourceLang = sourceLang,
                    translatedText = translatedText,
                    slangNote = null,
                    engine = TranslationEngine.ML_KIT_OFFLINE
                )
            )
        }

        if (generationId != currentGeneration()) return null
        return translatedBlocks
    }

    /**
     * Explicitly re-translates a single [TranslatedBlock] with the configured AI API.
     * On success, updates the LRU cache and returns the `AI_CLOUD` block with `null` error.
     * On failure, preserves [existing] untouched and returns the Vietnamese error message.
     */
    suspend fun retranslateSingleWithAi(
        existing: TranslatedBlock,
        config: AppConfig,
        apiKey: String?
    ): Pair<TranslatedBlock, String?> {
        return when (val outcome = ai.translateSingle(existing.block.text, config, apiKey)) {
            is AiTranslationOutcome.Success -> {
                val aiCacheKey = CacheKey(
                    textHash = existing.block.text.hashCode(),
                    targetLang = config.targetLang,
                    engine = TranslationEngine.AI_CLOUD
                )
                cache.put(
                    aiCacheKey,
                    CachedTranslation(
                        sourceLang = existing.sourceLang,
                        translatedText = outcome.translatedText,
                        slangNote = outcome.slangNote
                    )
                )
                val updated = existing.copy(
                    translatedText = outcome.translatedText,
                    slangNote = outcome.slangNote,
                    engine = TranslationEngine.AI_CLOUD,
                    showingOriginal = false
                )
                updated to null
            }

            is AiTranslationOutcome.Error -> existing to outcome.userMessageVi
        }
    }

    /**
     * Manual one-shot AI translation across all currently visible blocks.
     * Stops further API calls on error and preserves any untranslated blocks untouched.
     */
    suspend fun translateScreenBatchWithAi(
        existing: List<TranslatedBlock>,
        config: AppConfig,
        apiKey: String?
    ): Pair<List<TranslatedBlock>, String?> {
        if (existing.isEmpty()) return emptyList<TranslatedBlock>() to null

        val result = ArrayList<TranslatedBlock>(existing.size)
        for (index in existing.indices) {
            val item = existing[index]
            val (updated, errorMsg) = retranslateSingleWithAi(item, config, apiKey)
            if (errorMsg != null) {
                result.add(item)
                for (restIndex in (index + 1) until existing.size) {
                    result.add(existing[restIndex])
                }
                return result to errorMsg
            }
            result.add(updated)
        }
        return result to null
    }

    private companion object {
        const val UNDETERMINED_LANG = "und"
    }
}
