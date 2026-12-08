package com.livetrans.social.translation

import com.livetrans.social.model.TranslationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationCacheTest {

    @Test
    fun `evicts least recently used entry when capacity is exceeded`() {
        val cache = TranslationCache(maxEntries = 2)
        val k1 = CacheKey("one".hashCode(), "vi", TranslationEngine.ML_KIT_OFFLINE)
        val k2 = CacheKey("two".hashCode(), "vi", TranslationEngine.ML_KIT_OFFLINE)
        val k3 = CacheKey("three".hashCode(), "vi", TranslationEngine.ML_KIT_OFFLINE)

        cache.put(k1, CachedTranslation("en", "một"))
        cache.put(k2, CachedTranslation("en", "hai"))
        // Touch k1 so k2 becomes least recently used
        assertEquals("một", cache.get(k1)?.translatedText)

        cache.put(k3, CachedTranslation("en", "ba"))
        assertEquals("một", cache.get(k1)?.translatedText)
        assertNull(cache.get(k2))
        assertEquals("ba", cache.get(k3)?.translatedText)
    }

    @Test
    fun `clear removes all cached entries`() {
        val cache = TranslationCache(maxEntries = 4)
        val key = CacheKey("hello".hashCode(), "vi", TranslationEngine.AI_CLOUD)
        cache.put(key, CachedTranslation("en", "xin chào"))
        cache.clear()
        assertNull(cache.get(key))
    }
}
