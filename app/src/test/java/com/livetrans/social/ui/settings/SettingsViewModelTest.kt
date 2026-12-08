package com.livetrans.social.ui.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.livetrans.social.data.SecretKeyStore
import com.livetrans.social.data.SettingsRepository
import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.TranslationStyle
import com.livetrans.social.translation.AiTranslationOutcome
import com.livetrans.social.translation.AiTranslator
import com.livetrans.social.translation.OfflineTranslator
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `readyForTextMode is true once Accessibility and Overlay are granted without requiring MediaProjection`() = runTest {
        val vm = createViewModel()
        assertFalse(vm.uiState.value.permissions.readyForTextMode)

        vm.refreshPermissions(PermissionStatus(accessibilityEnabled = true, overlayEnabled = false))
        assertFalse(vm.uiState.value.permissions.readyForTextMode)

        vm.refreshPermissions(PermissionStatus(accessibilityEnabled = true, overlayEnabled = true))
        assertTrue(vm.uiState.value.permissions.readyForTextMode)
    }

    @Test
    fun `testAiConnection updates status message from AiTranslator outcome`() = runTest {
        val ai = FakeAiTranslator(outcome = AiTranslationOutcome.Success("OK", null))
        val vm = createViewModel(aiTranslator = ai)

        vm.saveAiConfig(
            AiProvider.GEMINI,
            "https://generativelanguage.googleapis.com",
            "gemini-2.5-flash",
            TranslationStyle.SOCIAL_NATURAL,
            "valid-key"
        )
        vm.testAiConnection()
        advanceUntilIdle()

        assertEquals("Kết nối AI thành công!", vm.uiState.value.aiTestStatus)
        assertEquals(true, vm.uiState.value.aiTestSucceeded)
        assertEquals("valid-key", ai.lastApiKey)
        assertEquals("gemini-2.5-flash", ai.lastConfig?.aiModel)
    }

    @Test
    fun `testAiConnection surfaces Vietnamese error when AiTranslator fails`() = runTest {
        val ai = FakeAiTranslator(
            outcome = AiTranslationOutcome.Error("API key không hợp lệ hoặc bị từ chối (401).")
        )
        val vm = createViewModel(aiTranslator = ai)

        vm.saveAiConfig(
            AiProvider.OPENAI_COMPATIBLE,
            "https://api.example.com",
            "gpt-4o-mini",
            TranslationStyle.LITERAL,
            "bad-key"
        )
        vm.testAiConnection()
        advanceUntilIdle()

        assertEquals("API key không hợp lệ hoặc bị từ chối (401).", vm.uiState.value.aiTestStatus)
        assertEquals(false, vm.uiState.value.aiTestSucceeded)
    }

    @Test
    fun `toggleOcr persists imageOcrEnabled in SettingsRepository`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepository(dataStore, InMemorySecretKeyStore())
        val vm = createViewModel(settingsRepo = repo)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.config.imageOcrEnabled)

        vm.toggleOcr(true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.config.imageOcrEnabled)
        assertTrue(repo.configFlow.first().imageOcrEnabled)

        vm.toggleOcr(false)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.config.imageOcrEnabled)
        assertFalse(repo.configFlow.first().imageOcrEnabled)
    }

    @Test
    fun `downloadLanguageModel and deleteLanguageModel update ModelDownloadState and handle errors`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val offline = FakeOfflineTranslator(
            initialDownloaded = mutableSetOf("zh", "vi"),
            downloadGate = gate
        )
        val vm = createViewModel(offlineTranslator = offline)
        advanceUntilIdle()

        val initialZh = vm.uiState.value.modelStates.first { it.langCode == "zh" }
        val initialJa = vm.uiState.value.modelStates.first { it.langCode == "ja" }
        assertTrue(initialZh.downloaded)
        assertFalse(initialJa.downloaded)

        vm.downloadLanguageModel("ja")
        // Trigger launch start without completing gate yet
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.modelStates.first { it.langCode == "ja" }.isDownloading)

        gate.complete(Unit)
        advanceUntilIdle()
        val downloadedJa = vm.uiState.value.modelStates.first { it.langCode == "ja" }
        assertTrue(downloadedJa.downloaded)
        assertFalse(downloadedJa.isDownloading)

        vm.deleteLanguageModel("ja")
        advanceUntilIdle()
        val deletedJa = vm.uiState.value.modelStates.first { it.langCode == "ja" }
        assertFalse(deletedJa.downloaded)

        offline.failNextOperation = true
        vm.downloadLanguageModel("ko")
        advanceUntilIdle()
        val failedKo = vm.uiState.value.modelStates.first { it.langCode == "ko" }
        assertFalse(failedKo.downloaded)
        assertFalse(failedKo.isDownloading)
        assertNotNull(vm.uiState.value.modelStatusMessage)
    }

    @Test
    fun `toggleAllowedPackage adds and removes packages and persists to repository`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepository(dataStore, InMemorySecretKeyStore())
        val vm = createViewModel(settingsRepo = repo)
        advanceUntilIdle()

        assertTrue("com.twitter.android" in vm.uiState.value.config.allowedPackages)

        vm.toggleAllowedPackage("com.xingin.xhs")
        advanceUntilIdle()
        assertEquals(
            setOf("com.twitter.android", "com.xingin.xhs"),
            vm.uiState.value.config.allowedPackages
        )
        assertEquals(
            setOf("com.twitter.android", "com.xingin.xhs"),
            repo.configFlow.first().allowedPackages
        )

        vm.toggleAllowedPackage("com.twitter.android")
        advanceUntilIdle()
        assertEquals(setOf("com.xingin.xhs"), vm.uiState.value.config.allowedPackages)
    }

    @Test
    fun `saveAiConfig stores API key in SecretKeyStore without exposing it in DataStore preferences`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val secretStore = InMemorySecretKeyStore()
        val repo = SettingsRepository(dataStore, secretStore)
        val vm = createViewModel(settingsRepo = repo)
        advanceUntilIdle()

        vm.saveAiConfig(
            provider = AiProvider.OPENAI_COMPATIBLE,
            baseUrl = " https://api.openai.com ",
            model = " gpt-4o-mini ",
            style = TranslationStyle.LITERAL,
            apiKey = " sk-secret-999 "
        )
        advanceUntilIdle()

        assertEquals("sk-secret-999", secretStore.storedKey)
        assertEquals("sk-secret-999", vm.uiState.value.apiKeyInput)
        assertTrue(vm.uiState.value.hasSavedApiKey)
        assertEquals("https://api.openai.com", vm.uiState.value.config.aiBaseUrl)
        assertEquals("gpt-4o-mini", vm.uiState.value.config.aiModel)
        assertEquals(TranslationStyle.LITERAL, vm.uiState.value.config.translationStyle)

        val storedPrefValues = dataStore.data.first().asMap().values.map { it.toString() }
        assertFalse(storedPrefValues.any { it.contains("sk-secret-999") })

        vm.saveAiConfig(
            provider = AiProvider.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            model = "gemini-2.5-flash",
            style = TranslationStyle.SOCIAL_NATURAL,
            apiKey = ""
        )
        advanceUntilIdle()
        assertNull(secretStore.storedKey)
        assertFalse(vm.uiState.value.hasSavedApiKey)
    }

    @Test
    fun `updateOverlayAppearance persists alpha, fontScale, and adaptiveTheme`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepository(dataStore, InMemorySecretKeyStore())
        val vm = createViewModel(settingsRepo = repo)
        advanceUntilIdle()

        val updated = OverlayAppearance(
            backgroundAlpha = 0.62f,
            fontScale = 1.25f,
            adaptiveTheme = false
        )
        vm.updateOverlayAppearance(updated)
        advanceUntilIdle()

        assertEquals(updated, vm.uiState.value.config.overlayAppearance)
        assertEquals(updated, repo.configFlow.first().overlayAppearance)
    }

    @Test
    fun `addAllowedPackage validates package names and updateScrollDebounceMs clamps bounds`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        val repo = SettingsRepository(dataStore, InMemorySecretKeyStore())
        val vm = createViewModel(settingsRepo = repo)
        advanceUntilIdle()

        assertFalse(vm.addAllowedPackage("invalid"))
        assertFalse(vm.addAllowedPackage("com.foo bar"))
        assertTrue(vm.addAllowedPackage(" com.zhiliaoapp.musically "))
        advanceUntilIdle()
        assertTrue("com.zhiliaoapp.musically" in vm.uiState.value.config.allowedPackages)

        vm.updateScrollDebounceMs(50L)
        advanceUntilIdle()
        assertEquals(100L, vm.uiState.value.config.scrollDebounceMs)

        vm.updateScrollDebounceMs(2500L)
        advanceUntilIdle()
        assertEquals(1000L, vm.uiState.value.config.scrollDebounceMs)
    }

    private fun createViewModel(
        settingsRepo: SettingsRepository = SettingsRepository(
            InMemoryPreferencesDataStore(),
            InMemorySecretKeyStore()
        ),
        offlineTranslator: OfflineTranslator = FakeOfflineTranslator(),
        aiOutcome: AiTranslationOutcome = AiTranslationOutcome.Success("OK", null),
        aiTranslator: AiTranslator = FakeAiTranslator(aiOutcome)
    ): SettingsViewModel {
        return SettingsViewModel(
            settingsRepo = settingsRepo,
            offlineTranslator = offlineTranslator,
            aiTranslator = aiTranslator
        )
    }

    class MainDispatcherRule(
        val dispatcher: TestDispatcher = StandardTestDispatcher()
    ) : TestWatcher() {
        override fun starting(description: Description) {
            Dispatchers.setMain(dispatcher)
        }

        override fun finished(description: Description) {
            Dispatchers.resetMain()
        }
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            var transformed: Preferences = state.value
            state.updateAndGet { current ->
                transformed = transform(current)
                transformed
            }
            return transformed
        }
    }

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

    private class FakeOfflineTranslator(
        initialDownloaded: MutableSet<String> = mutableSetOf("zh", "vi"),
        private val downloadGate: CompletableDeferred<Unit>? = null
    ) : OfflineTranslator {
        private val downloaded = initialDownloaded
        var failNextOperation: Boolean = false

        override suspend fun identifyLanguage(text: String): String = "zh"

        override suspend fun translate(text: String, sourceLang: String, targetLang: String): String =
            "$targetLang:$text"

        override suspend fun isModelDownloaded(langCode: String): Boolean = langCode in downloaded

        override suspend fun downloadModel(langCode: String) {
            downloadGate?.await()
            if (failNextOperation) {
                failNextOperation = false
                throw IOException("Network error")
            }
            downloaded.add(langCode)
            downloaded.add("vi")
        }

        override suspend fun deleteModel(langCode: String) {
            if (failNextOperation) {
                failNextOperation = false
                throw IOException("Delete error")
            }
            downloaded.remove(langCode)
        }
    }

    private class FakeAiTranslator(
        private val outcome: AiTranslationOutcome
    ) : AiTranslator {
        var lastConfig: AppConfig? = null
        var lastApiKey: String? = null

        override suspend fun translateSingle(
            text: String,
            config: AppConfig,
            apiKey: String?
        ): AiTranslationOutcome {
            lastConfig = config
            lastApiKey = apiKey
            return outcome
        }

        override suspend fun testConnection(
            config: AppConfig,
            apiKey: String?
        ): AiTranslationOutcome {
            lastConfig = config
            lastApiKey = apiKey
            return outcome
        }
    }
}
