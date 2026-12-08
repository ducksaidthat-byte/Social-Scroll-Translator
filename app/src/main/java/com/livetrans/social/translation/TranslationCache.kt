package com.livetrans.social.translation

import com.livetrans.social.model.TranslationEngine

data class CacheKey(
    val textHash: Int,
    val targetLang: String,
    val engine: TranslationEngine
)

data class CachedTranslation(
    val sourceLang: String,
    val translatedText: String,
    val slangNote: String? = null
)

/**
 * Thread-safe in-memory LRU cache keyed by source text hash, target language, and engine.
 */
class TranslationCache(private val maxEntries: Int = 300) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val map = object : LinkedHashMap<CacheKey, CachedTranslation>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CacheKey, CachedTranslation>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: CacheKey): CachedTranslation? = map[key]

    @Synchronized
    fun put(key: CacheKey, value: CachedTranslation) {
        map[key] = value
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}
