package com.livetrans.social.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.OverlayAppearance
import com.livetrans.social.model.TranslationStyle
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "livetrans_settings")

/**
 * Persists non-secret application settings in Preferences DataStore and delegates
 * the AI API key exclusively to [SecretKeyStore].
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val secretKeyStore: SecretKeyStore
) {

    private val defaults = AppConfig()

    val configFlow: Flow<AppConfig> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val defaultAppearance = defaults.overlayAppearance
            AppConfig(
                targetLang = prefs[Keys.TARGET_LANG] ?: defaults.targetLang,
                allowedPackages = prefs[Keys.ALLOWED_PACKAGES] ?: defaults.allowedPackages,
                imageOcrEnabled = prefs[Keys.IMAGE_OCR_ENABLED] ?: defaults.imageOcrEnabled,
                scrollDebounceMs = prefs[Keys.SCROLL_DEBOUNCE_MS] ?: defaults.scrollDebounceMs,
                aiProvider = prefs[Keys.AI_PROVIDER]?.toEnumOrDefault(defaults.aiProvider) ?: defaults.aiProvider,
                aiBaseUrl = prefs[Keys.AI_BASE_URL] ?: defaults.aiBaseUrl,
                aiModel = prefs[Keys.AI_MODEL] ?: defaults.aiModel,
                translationStyle = prefs[Keys.TRANSLATION_STYLE]?.toEnumOrDefault(defaults.translationStyle)
                    ?: defaults.translationStyle,
                overlayAppearance = OverlayAppearance(
                    backgroundAlpha = prefs[Keys.OVERLAY_BG_ALPHA] ?: defaultAppearance.backgroundAlpha,
                    fontScale = prefs[Keys.OVERLAY_FONT_SCALE] ?: defaultAppearance.fontScale,
                    adaptiveTheme = prefs[Keys.OVERLAY_ADAPTIVE_THEME] ?: defaultAppearance.adaptiveTheme
                )
            )
        }

    suspend fun setImageOcrEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[Keys.IMAGE_OCR_ENABLED] = enabled
        }
    }

    suspend fun setAllowedPackages(packages: Set<String>) {
        dataStore.edit { prefs ->
            prefs[Keys.ALLOWED_PACKAGES] = packages.toSet()
        }
    }

    suspend fun updateAiSettings(
        provider: AiProvider,
        baseUrl: String,
        model: String,
        style: TranslationStyle
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.AI_PROVIDER] = provider.name
            prefs[Keys.AI_BASE_URL] = baseUrl.trim()
            prefs[Keys.AI_MODEL] = model.trim()
            prefs[Keys.TRANSLATION_STYLE] = style.name
        }
    }

    suspend fun updateOverlayAppearance(appearance: OverlayAppearance) {
        dataStore.edit { prefs ->
            prefs[Keys.OVERLAY_BG_ALPHA] = appearance.backgroundAlpha
            prefs[Keys.OVERLAY_FONT_SCALE] = appearance.fontScale
            prefs[Keys.OVERLAY_ADAPTIVE_THEME] = appearance.adaptiveTheme
        }
    }

    suspend fun setScrollDebounceMs(ms: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.SCROLL_DEBOUNCE_MS] = ms.coerceAtLeast(0L)
        }
    }

    fun saveApiKey(key: String) {
        secretKeyStore.saveApiKey(key)
    }

    fun getApiKey(): String? = secretKeyStore.getApiKey()

    fun clearApiKey() {
        secretKeyStore.clearApiKey()
    }

    private inline fun <reified T : Enum<T>> String.toEnumOrDefault(default: T): T {
        return runCatching { enumValueOf<T>(this) }.getOrDefault(default)
    }

    private object Keys {
        val TARGET_LANG = stringPreferencesKey("target_lang")
        val ALLOWED_PACKAGES = stringSetPreferencesKey("allowed_packages")
        val IMAGE_OCR_ENABLED = booleanPreferencesKey("image_ocr_enabled")
        val SCROLL_DEBOUNCE_MS = longPreferencesKey("scroll_debounce_ms")
        val AI_PROVIDER = stringPreferencesKey("ai_provider")
        val AI_BASE_URL = stringPreferencesKey("ai_base_url")
        val AI_MODEL = stringPreferencesKey("ai_model")
        val TRANSLATION_STYLE = stringPreferencesKey("translation_style")
        val OVERLAY_BG_ALPHA = floatPreferencesKey("overlay_bg_alpha")
        val OVERLAY_FONT_SCALE = floatPreferencesKey("overlay_font_scale")
        val OVERLAY_ADAPTIVE_THEME = booleanPreferencesKey("overlay_adaptive_theme")
    }
}
