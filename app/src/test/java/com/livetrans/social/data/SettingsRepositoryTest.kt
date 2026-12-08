package com.livetrans.social.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.TranslationStyle
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySecretKeyStore : SecretKeyStore {
        var storedKey: String? = null

        override fun saveApiKey(key: String) {
            storedKey = key
        }

        override fun getApiKey(): String? = storedKey

        override fun clearApiKey() {
            storedKey = null
        }
    }

    private fun createDataStore(scope: CoroutineScope): DataStore<Preferences> {
        val dir = tempFolder.newFolder()
        return PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(dir, "settings.preferences_pb") }
        )
    }

    @Test
    fun `emits spec defaults when preferences are empty`() = runTest {
        val repo = SettingsRepository(createDataStore(backgroundScope), InMemorySecretKeyStore())
        val cfg = repo.configFlow.first()

        assertEquals("vi", cfg.targetLang)
        assertEquals(setOf("com.twitter.android"), cfg.allowedPackages)
        assertFalse(cfg.imageOcrEnabled)
        assertEquals(300L, cfg.scrollDebounceMs)
        assertEquals(AiProvider.GEMINI, cfg.aiProvider)
        assertEquals("https://generativelanguage.googleapis.com", cfg.aiBaseUrl)
        assertEquals("gemini-2.5-flash", cfg.aiModel)
        assertEquals(TranslationStyle.SOCIAL_NATURAL, cfg.translationStyle)
        assertEquals(OverlayAppearance(), cfg.overlayAppearance)
    }

    @Test
    fun `persists OCR toggle, allowlist, AI settings, and delegates API key to SecretKeyStore`() = runTest {
        val fakeSecrets = InMemorySecretKeyStore()
        val dataStore = createDataStore(backgroundScope)
        val repo = SettingsRepository(dataStore, fakeSecrets)

        repo.setImageOcrEnabled(true)
        repo.setAllowedPackages(setOf("com.twitter.android", "com.instagram.barcelona"))
        repo.updateAiSettings(
            AiProvider.OPENAI_COMPATIBLE,
            "https://api.example.com",
            "gpt-4o-mini",
            TranslationStyle.LITERAL
        )
        repo.saveApiKey("sk-test-123")

        val cfg = repo.configFlow.first()
        assertTrue(cfg.imageOcrEnabled)
        assertEquals(setOf("com.twitter.android", "com.instagram.barcelona"), cfg.allowedPackages)
        assertEquals(AiProvider.OPENAI_COMPATIBLE, cfg.aiProvider)
        assertEquals("https://api.example.com", cfg.aiBaseUrl)
        assertEquals("gpt-4o-mini", cfg.aiModel)
        assertEquals(TranslationStyle.LITERAL, cfg.translationStyle)
        assertEquals("sk-test-123", repo.getApiKey())
        assertEquals("sk-test-123", fakeSecrets.storedKey)

        val storedValues = dataStore.data.first().asMap().values.map { it.toString() }
        assertFalse(storedValues.any { it.contains("sk-test-123") })
    }

    @Test
    fun `persists overlay appearance, scroll debounce, and clears API key`() = runTest {
        val fakeSecrets = InMemorySecretKeyStore()
        val repo = SettingsRepository(createDataStore(backgroundScope), fakeSecrets)

        val customAppearance = OverlayAppearance(
            backgroundAlpha = 0.65f,
            fontScale = 1.25f,
            adaptiveTheme = false
        )
        repo.updateOverlayAppearance(customAppearance)
        repo.setScrollDebounceMs(450L)
        repo.saveApiKey("sk-secret-456")

        val cfg = repo.configFlow.first()
        assertEquals(customAppearance, cfg.overlayAppearance)
        assertEquals(450L, cfg.scrollDebounceMs)
        assertEquals("sk-secret-456", repo.getApiKey())

        repo.clearApiKey()
        assertNull(repo.getApiKey())
        assertNull(fakeSecrets.storedKey)
    }
}
