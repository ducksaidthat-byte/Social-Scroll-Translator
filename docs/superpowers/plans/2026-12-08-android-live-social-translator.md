# Android Live Social Translator Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a lightweight Android app (Kotlin + Jetpack Compose) that live-translates foreign social media posts (e.g., Chinese on X/Twitter) as the user scrolls using `AccessibilityService` + offline Google ML Kit by default, with manual on-demand AI re-translation and an opt-in Image OCR toggle.

**Architecture:** Clean modular Android app (`com.livetrans.social`) separated into pure-Kotlin testable domain/logic units (`model`, `translation`, `accessibility`, `ocr`, `overlay`, `session`) and thin Android framework adapters (`AccessibilityService`, `MediaProjection` foreground service, 2-layer `WindowManager` overlay, Compose Settings UI). Patterns for scroll-stop monitoring and floating Compose overlays draw from `ervareza/screen-translator` and `Tensorlong/screen-trans` without inheriting unused game/manga bloat.

**Tech Stack:** Kotlin 2.0, Android Gradle Plugin 8.7+, Jetpack Compose (Material 3), Google ML Kit (`translate`, `language-id`, `text-recognition-chinese`), Jetpack DataStore, Android Keystore (AES-GCM), OkHttp 4, Kotlinx Serialization, Coroutines, JUnit 4 + Kotlinx Coroutines Test + Robolectric.

**Spec:** [2026-12-08-android-live-social-translator-design.md](file:///d:/somthingfun/translate%20tool%20mobi/docs/superpowers/specs/2026-12-08-android-live-social-translator-design.md)

## Global Constraints

- **Platform & API level:** Android only; `minSdk = 29` (Android 10), `targetSdk = 35`, `compileSdk = 35`. (Local prerequisite: JDK 17 or 21 + Android SDK Platform 35; `git` is available at `C:\Program Files\Git\cmd\git.exe`.)
- **Default extraction mode:** `AccessibilityService` (`BIND_ACCESSIBILITY_SERVICE`) reads post text and bounding boxes; zero `MediaProjection` prompt in default text-post mode.
- **Opt-in Image OCR:** `MediaProjection` + `FOREGROUND_SERVICE_MEDIA_PROJECTION` starts strictly when the user enables the "Dịch chữ trong ảnh (OCR)" toggle (default OFF), using ML Kit Text Recognition v2 Chinese recognizer (Chinese + Latin single pass in Phase 1).
- **Hybrid translation:** Offline Google ML Kit Language ID + Translate (`zh`, `en`, `ja`, `ko` → `vi`) runs by default; AI API (Gemini Flash / OpenAI-compatible, user's own encrypted key) runs **strictly on manual trigger** (per-post `AI` chip or one-shot "Dịch toàn màn hình hiện tại bằng AI") — never auto-called on scroll.
- **Overlay interaction (1A & 2A):** Two-layer `WindowManager`: (1) full-screen non-touchable canvas (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`) drawing cards strictly bounded inside each post's `Rect` with auto-fit font down to readable minimum and `...` truncation; (2) pooled touchable corner chips (`AI` / `Gốc` / expand) plus a dismissible floating detail popup for full text + AI slang notes.
- **App scope & privacy:** Active only for apps in the allowlist (`com.twitter.android` enabled by default); 100% on-device processing in default mode.
- **Distribution:** Direct sideload debug/release APK first (no backend server or Play Store subscription flow).

## Review Focus

1. **Rapid scroll oscillation / stale async ML Kit callback:** When the user scrolls again before an in-flight translation completes, stale callbacks must be discarded via a monotonic `generationId` so old translations never paint over new posts *(pinned in Task 3 & Task 7)*.
2. **X/Twitter noisy `AccessibilityNodeInfo` trees:** Nodes containing only `@username`, relative timestamps (`2h`, `15m`), engagement counts (`1.2K`, `45`), pure URLs, or status/bottom-bar bounds must be filtered out while keeping Chinese/foreign post body text intact *(pinned in Task 4)*.
3. **`zh → vi` 2×–3× text expansion & stacked post chip collision:** Long Vietnamese translations must stay strictly inside `originalRect` (auto-shrinking to min `10sp` then flagging `isTruncated = true`) and corner chips for tightly stacked posts must clamp within screen bounds without overlapping each other *(pinned in Task 6)*.
4. **AI API failure modes (missing key, HTTP 401/429, timeout, malformed JSON):** Any AI failure must return a typed Vietnamese error message for the detail popup without crashing the overlay or overwriting the cached offline ML Kit translation *(pinned in Task 3)*.
5. **Android 14+ `MediaProjection` denial or runtime revocation:** If the user cancels consent or Android invokes `MediaProjection.Callback.onStop()`, the Image OCR toggle must cleanly reset to `false`, stop the foreground service, and leave Accessibility text-post translation running undisturbed *(pinned in Task 5)*.

---

## File Structure Map

```text
app/
├── build.gradle.kts
├── src/main/
│   ├── AndroidManifest.xml
│   ├── res/xml/accessibility_service_config.xml
│   └── java/com/livetrans/social/
│       ├── MainActivity.kt
│       ├── LiveTransApp.kt
│       ├── model/TranslationModels.kt
│       ├── data/
│       │   ├── SettingsRepository.kt
│       │   └── SecretKeyStore.kt
│       ├── translation/
│       │   ├── TranslationCache.kt
│       │   ├── MlKitTranslationEngine.kt
│       │   ├── AiTranslationClient.kt
│       │   └── TranslationCoordinator.kt
│       ├── accessibility/
│       │   ├── NodeSnapshot.kt
│       │   ├── PostTextFilter.kt
│       │   ├── ScrollDebounceController.kt
│       │   └── SocialAccessibilityService.kt
│       ├── ocr/
│       │   ├── OcrRegionDeduplicator.kt
│       │   ├── MlKitChineseOcrEngine.kt
│       │   └── ScreenCaptureForegroundService.kt
│       ├── overlay/
│       │   ├── OverlayLayoutCalculator.kt
│       │   ├── OverlayWindowManager.kt
│       │   └── FloatingBubbleController.kt
│       ├── session/LiveTranslationSession.kt
│       └── ui/
│           ├── setup/SetupChecklistScreen.kt
│           ├── settings/SettingsScreen.kt
│           └── settings/SettingsViewModel.kt
└── src/test/java/com/livetrans/social/
    ├── model/TranslationModelsTest.kt
    ├── data/SettingsRepositoryTest.kt
    ├── translation/TranslationCoordinatorTest.kt
    ├── accessibility/PostTextFilterTest.kt
    ├── accessibility/ScrollDebounceControllerTest.kt
    ├── ocr/OcrRegionDeduplicatorTest.kt
    ├── ocr/ScreenCaptureStateTest.kt
    ├── overlay/OverlayLayoutCalculatorTest.kt
    ├── session/LiveTranslationSessionTest.kt
    └── ui/settings/SettingsViewModelTest.kt
docs/
└── TESTING_ON_DEVICE.md
```

---

### Task 1: Project Scaffold, Gradle Configuration, Manifest & Domain Models

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`, `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.properties`
- Create: `app/build.gradle.kts`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/res/xml/accessibility_service_config.xml`
- Create: `app/src/main/res/values/strings.xml`
- Create: `app/src/main/java/com/livetrans/social/model/TranslationModels.kt`
- Test: `app/src/test/java/com/livetrans/social/model/TranslationModelsTest.kt`

**Interfaces:**
- Consumes: none (root module).
- Produces in `com.livetrans.social.model`:
  - `data class RectBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)` with `val width: Int`, `val height: Int`, `fun isValid(): Boolean`, `fun intersectionRatio(other: RectBounds): Float`
  - `enum class TextSource { ACCESSIBILITY_POST, IMAGE_OCR }`
  - `enum class TranslationEngine { ML_KIT_OFFLINE, AI_CLOUD }`
  - `enum class AiProvider { GEMINI, OPENAI_COMPATIBLE }`
  - `enum class TranslationStyle { LITERAL, SOCIAL_NATURAL }`
  - `data class ScreenTextBlock(val id: String, val text: String, val bounds: RectBounds, val source: TextSource, val packageName: String)`
  - `data class TranslatedBlock(val block: ScreenTextBlock, val sourceLang: String, val translatedText: String, val slangNote: String? = null, val engine: TranslationEngine, val showingOriginal: Boolean = false)`
  - `data class OverlayAppearance(val backgroundAlpha: Float = 0.88f, val fontScale: Float = 1.0f, val adaptiveTheme: Boolean = true)`
  - `data class AppConfig(val targetLang: String = "vi", val allowedPackages: Set<String> = setOf("com.twitter.android"), val imageOcrEnabled: Boolean = false, val scrollDebounceMs: Long = 300L, val aiProvider: AiProvider = AiProvider.GEMINI, val aiBaseUrl: String = "https://generativelanguage.googleapis.com", val aiModel: String = "gemini-2.5-flash", val translationStyle: TranslationStyle = TranslationStyle.SOCIAL_NATURAL, val overlayAppearance: OverlayAppearance = OverlayAppearance())`

- [ ] **Step 1: Initialize Git repository and Gradle Android scaffold**

Run `git init` in workspace root (add `.gitignore` excluding `.gradle/`, `build/`, `local.properties`, `*.keystore`). Create Gradle Kotlin DSL files and `gradle/libs.versions.toml` pinning `minSdk = 29`, `targetSdk = 35`, `compileSdk = 35`, Kotlin 2.0+, Compose BOM, ML Kit (`com.google.mlkit:translate`, `com.google.mlkit:language-id`, `com.google.mlkit:text-recognition-chinese`), DataStore Preferences, OkHttp 4, Kotlinx Serialization JSON, JUnit 4, Kotlinx Coroutines Test, and Robolectric.

Create `app/src/main/AndroidManifest.xml` declaring `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `INTERNET`, `SocialAccessibilityService` (`BIND_ACCESSIBILITY_SERVICE`), and `ScreenCaptureForegroundService` (`android:foregroundServiceType="mediaProjection"`). Create `accessibility_service_config.xml` subscribing to `typeViewScrolled|typeWindowContentChanged|typeWindowStateChanged` with `flagRetrieveInteractiveWindows` and `canRetrieveWindowContent="true"`.

- [ ] **Step 2: Write the failing unit test for domain models**

Create `app/src/test/java/com/livetrans/social/model/TranslationModelsTest.kt`:

```kotlin
class TranslationModelsTest {
    @Test
    fun `default AppConfig enables X allowlist and disables image OCR`() {
        val config = AppConfig()
        assertEquals("vi", config.targetLang)
        assertTrue(config.allowedPackages.contains("com.twitter.android"))
        assertFalse(config.imageOcrEnabled)
        assertEquals(300L, config.scrollDebounceMs)
    }

    @Test
    fun `RectBounds computes validity and intersectionRatio accurately`() {
        val a = RectBounds(0, 0, 100, 100)
        val b = RectBounds(50, 0, 150, 100)
        val invalid = RectBounds(100, 100, 50, 50)
        assertTrue(a.isValid())
        assertFalse(invalid.isValid())
        assertEquals(0.5f, a.intersectionRatio(b), 0.001f)
    }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.model.TranslationModelsTest"`
Expected: FAIL with unresolved reference `AppConfig` / `RectBounds`.

- [ ] **Step 4: Implement `TranslationModels.kt`**

Implement all types listed in **Interfaces** in `app/src/main/java/com/livetrans/social/model/TranslationModels.kt`. `intersectionRatio(other)` returns `intersectionArea / min(this.area, other.area)` (0f if either rect is invalid or non-overlapping).

- [ ] **Step 5: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.model.TranslationModelsTest"`
Expected: PASS (2 tests passed).

- [ ] **Step 6: Commit**

```bash
git add .gitignore settings.gradle.kts build.gradle.kts gradle.properties gradle/ app/
git commit -m "feat: scaffold Android project, manifest, and core translation domain models"
```

---

### Task 2: Settings Repository & Encrypted API Key Store

**Files:**
- Create: `app/src/main/java/com/livetrans/social/data/SecretKeyStore.kt`
- Create: `app/src/main/java/com/livetrans/social/data/SettingsRepository.kt`
- Test: `app/src/test/java/com/livetrans/social/data/SettingsRepositoryTest.kt`

**Interfaces:**
- Consumes: `AppConfig`, `AiProvider`, `TranslationStyle`, `OverlayAppearance` from Task 1.
- Produces in `com.livetrans.social.data`:
  - `interface SecretKeyStore { fun saveApiKey(key: String); fun getApiKey(): String?; fun clearApiKey() }`
  - `class AndroidKeystoreSecretStore(context: Context) : SecretKeyStore` (AES/GCM/NoPadding key stored in `AndroidKeyStore` alias `livetrans_ai_api_key`, ciphertext + IV stored in private SharedPreferences)
  - `class SettingsRepository(private val dataStore: DataStore<Preferences>, private val secretKeyStore: SecretKeyStore)` with:
    - `val configFlow: Flow<AppConfig>`
    - `suspend fun setImageOcrEnabled(enabled: Boolean)`
    - `suspend fun setAllowedPackages(packages: Set<String>)`
    - `suspend fun updateAiSettings(provider: AiProvider, baseUrl: String, model: String, style: TranslationStyle)`
    - `suspend fun updateOverlayAppearance(appearance: OverlayAppearance)`
    - `suspend fun setScrollDebounceMs(ms: Long)`
    - `fun saveApiKey(key: String)` / `fun getApiKey(): String?` / `fun clearApiKey()`

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/java/com/livetrans/social/data/SettingsRepositoryTest.kt` using a temp file `PreferenceDataStoreFactory` and an in-memory fake `SecretKeyStore`:

```kotlin
class SettingsRepositoryTest {
    @Test
    fun `emits spec defaults when preferences are empty`() = runTest {
        val repo = createRepo()
        val cfg = repo.configFlow.first()
        assertEquals(setOf("com.twitter.android"), cfg.allowedPackages)
        assertFalse(cfg.imageOcrEnabled)
        assertEquals(300L, cfg.scrollDebounceMs)
    }

    @Test
    fun `persists OCR toggle, allowlist, AI settings, and delegates API key to SecretKeyStore`() = runTest {
        val fakeSecrets = InMemorySecretKeyStore()
        val repo = createRepo(fakeSecrets)
        repo.setImageOcrEnabled(true)
        repo.setAllowedPackages(setOf("com.twitter.android", "com.instagram.barcelona"))
        repo.updateAiSettings(AiProvider.OPENAI_COMPATIBLE, "https://api.example.com", "gpt-4o-mini", TranslationStyle.LITERAL)
        repo.saveApiKey("sk-test-123")

        val cfg = repo.configFlow.first()
        assertTrue(cfg.imageOcrEnabled)
        assertEquals(setOf("com.twitter.android", "com.instagram.barcelona"), cfg.allowedPackages)
        assertEquals(AiProvider.OPENAI_COMPATIBLE, cfg.aiProvider)
        assertEquals("sk-test-123", repo.getApiKey())
        assertEquals("sk-test-123", fakeSecrets.storedKey)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.data.SettingsRepositoryTest"`
Expected: FAIL with unresolved reference `SettingsRepository`.

- [ ] **Step 3: Implement `SecretKeyStore.kt` and `SettingsRepository.kt`**

Implement `SecretKeyStore` + `AndroidKeystoreSecretStore` (AES-GCM 256-bit key in `AndroidKeyStore`, Base64 IV+ciphertext in `MODE_PRIVATE` prefs) and `SettingsRepository` mapping DataStore keys to `AppConfig`. Never write the raw API key to DataStore.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.data.SettingsRepositoryTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/data/ app/src/test/java/com/livetrans/social/data/
git commit -m "feat: add DataStore SettingsRepository and Android Keystore SecretKeyStore"
```

---

### Task 3: Hybrid Translation Pipeline (Cache, ML Kit Offline, Manual AI API & Coordinator)

**Files:**
- Create: `app/src/main/java/com/livetrans/social/translation/TranslationCache.kt`
- Create: `app/src/main/java/com/livetrans/social/translation/MlKitTranslationEngine.kt`
- Create: `app/src/main/java/com/livetrans/social/translation/AiTranslationClient.kt`
- Create: `app/src/main/java/com/livetrans/social/translation/TranslationCoordinator.kt`
- Test: `app/src/test/java/com/livetrans/social/translation/TranslationCoordinatorTest.kt`

**Interfaces:**
- Consumes: `ScreenTextBlock`, `TranslatedBlock`, `TranslationEngine`, `AiProvider`, `TranslationStyle`, `AppConfig` from Task 1; `SecretKeyStore` from Task 2.
- Produces in `com.livetrans.social.translation`:
  - `data class CacheKey(val textHash: Int, val targetLang: String, val engine: TranslationEngine)`
  - `data class CachedTranslation(val sourceLang: String, val translatedText: String, val slangNote: String? = null)`
  - `class TranslationCache(maxEntries: Int = 300)` with synchronized `get(key: CacheKey): CachedTranslation?`, `put(key: CacheKey, value: CachedTranslation)`, `clear()`
  - `interface OfflineTranslator { suspend fun identifyLanguage(text: String): String; suspend fun translate(text: String, sourceLang: String, targetLang: String): String; suspend fun isModelDownloaded(langCode: String): Boolean; suspend fun downloadModel(langCode: String); suspend fun deleteModel(langCode: String) }`
  - `class MlKitTranslationEngine : OfflineTranslator` (supports `zh`, `en`, `ja`, `ko` → `vi` via ML Kit `LanguageIdentification` + `Translation.getClient(...)`)
  - `sealed interface AiTranslationOutcome { data class Success(val translatedText: String, val slangNote: String?) : AiTranslationOutcome; data class Error(val userMessageVi: String) : AiTranslationOutcome }`
  - `interface AiTranslator { suspend fun translateSingle(text: String, config: AppConfig, apiKey: String?): AiTranslationOutcome; suspend fun testConnection(config: AppConfig, apiKey: String?): AiTranslationOutcome }`
  - `class AiTranslationClient(httpClient: OkHttpClient) : AiTranslator` (supports Gemini `generateContent` and OpenAI-compatible `/v1/chat/completions`, 15s timeout, strict JSON prompt returning `{"translation":"...","slang_note":"..."}`, maps missing key / 401 / 429 / timeout / malformed JSON to friendly Vietnamese messages)
  - `class TranslationCoordinator(offline: OfflineTranslator, ai: AiTranslator, cache: TranslationCache)` with:
    - `suspend fun translateLiveBatch(blocks: List<ScreenTextBlock>, config: AppConfig, generationId: Long, currentGeneration: () -> Long): List<TranslatedBlock>?` (returns `null` if `generationId != currentGeneration()` before or after translation — Review Focus #1; skips blocks whose identified language equals `config.targetLang`; never invokes `ai`)
    - `suspend fun retranslateSingleWithAi(existing: TranslatedBlock, config: AppConfig, apiKey: String?): Pair<TranslatedBlock, String?>` (updates cache + returns updated `TranslatedBlock` with `AI_CLOUD` on success, or returns original `existing` untouched + Vietnamese error string on failure — Review Focus #4)
    - `suspend fun translateScreenBatchWithAi(existing: List<TranslatedBlock>, config: AppConfig, apiKey: String?): Pair<List<TranslatedBlock>, String?>` (manual one-shot screen AI translate)

- [ ] **Step 1: Write the failing unit tests (including Review Focus #1 & #4)**

Create `app/src/test/java/com/livetrans/social/translation/TranslationCoordinatorTest.kt`:

```kotlin
class TranslationCoordinatorTest {
    @Test
    fun `skips already-Vietnamese text and caches ML Kit results without calling AI`() = runTest {
        val ai = FakeAiTranslator()
        val offline = FakeOfflineTranslator(langMap = mapOf("你好世界" to "zh", "Xin chào" to "vi"))
        val coordinator = TranslationCoordinator(offline, ai, TranslationCache(10))
        val blocks = listOf(block("1", "你好世界"), block("2", "Xin chào"))

        val first = coordinator.translateLiveBatch(blocks, AppConfig(), 1L) { 1L }!!
        val second = coordinator.translateLiveBatch(blocks, AppConfig(), 2L) { 2L }!!

        assertEquals(1, first.size)
        assertEquals(TranslationEngine.ML_KIT_OFFLINE, first[0].engine)
        assertEquals(1, offline.translateCallCount) // second call served from LRU cache
        assertEquals(0, ai.callCount)
    }

    @Test
    fun `drops stale live batch when generationId changes mid-flight`() = runTest {
        var activeGen = 1L
        val offline = FakeOfflineTranslator(onBeforeTranslate = { activeGen = 2L })
        val coordinator = TranslationCoordinator(offline, FakeAiTranslator(), TranslationCache(10))

        val result = coordinator.translateLiveBatch(listOf(block("1", "你好")), AppConfig(), 1L) { activeGen }
        assertNull(result)
    }

    @Test
    fun `AI failure preserves existing ML Kit block and returns Vietnamese error message`() = runTest {
        val ai = FakeAiTranslator(outcome = AiTranslationOutcome.Error("API key không hợp lệ (401)."))
        val coordinator = TranslationCoordinator(FakeOfflineTranslator(), ai, TranslationCache(10))
        val existing = TranslatedBlock(block("1", "绝绝子"), "zh", "Tuyệt vời", null, TranslationEngine.ML_KIT_OFFLINE)

        val (updated, errorMsg) = coordinator.retranslateSingleWithAi(existing, AppConfig(), "bad-key")
        assertEquals(existing, updated)
        assertTrue(errorMsg!!.contains("401"))
    }

    @Test
    fun `AiTranslationClient returns Vietnamese error on missing key without network call`() = runTest {
        val client = AiTranslationClient(OkHttpClient())
        val outcome = client.translateSingle("绝绝子", AppConfig(), apiKey = null)
        assertTrue(outcome is AiTranslationOutcome.Error)
        assertTrue((outcome as AiTranslationOutcome.Error).userMessageVi.contains("API key"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.translation.TranslationCoordinatorTest"`
Expected: FAIL with unresolved references.

- [ ] **Step 3: Implement `TranslationCache.kt`, `MlKitTranslationEngine.kt`, `AiTranslationClient.kt`, and `TranslationCoordinator.kt`**

Implement each file matching the exact signatures in **Interfaces**. `TranslationCache` uses `LinkedHashMap(capacity, 0.75f, true)` guarded by `@Synchronized` with `removeEldestEntry`. `AiTranslationClient` formats requests for both `GEMINI` (`/v1beta/models/{model}:generateContent`) and `OPENAI_COMPATIBLE` (`/v1/chat/completions`), extracts JSON defensively (stripping optional markdown fences), and maps HTTP 401/403, 429, `SocketTimeoutException`/`IOException`, and JSON parse failures to clear Vietnamese error strings.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.translation.TranslationCoordinatorTest"`
Expected: PASS (4 tests passed).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/translation/ app/src/test/java/com/livetrans/social/translation/
git commit -m "feat: add hybrid translation cache, ML Kit engine, manual AI client, and coordinator"
```

---

### Task 4: Accessibility Post Extraction, Noise Filter & Scroll-Stop Debouncer

**Files:**
- Create: `app/src/main/java/com/livetrans/social/accessibility/NodeSnapshot.kt`
- Create: `app/src/main/java/com/livetrans/social/accessibility/PostTextFilter.kt`
- Create: `app/src/main/java/com/livetrans/social/accessibility/ScrollDebounceController.kt`
- Create: `app/src/main/java/com/livetrans/social/accessibility/SocialAccessibilityService.kt`
- Test: `app/src/test/java/com/livetrans/social/accessibility/PostTextFilterTest.kt`
- Test: `app/src/test/java/com/livetrans/social/accessibility/ScrollDebounceControllerTest.kt`

**Interfaces:**
- Consumes: `RectBounds`, `ScreenTextBlock`, `TextSource` from Task 1.
- Produces in `com.livetrans.social.accessibility`:
  - `data class NodeSnapshot(val text: String, val bounds: RectBounds, val className: String?, val viewIdResourceName: String?, val isVisibleToUser: Boolean, val isClickableButton: Boolean = false)`
  - `data class ScreenInsets(val screenWidth: Int, val screenHeight: Int, val statusBarHeight: Int, val navBarHeight: Int)`
  - `class PostTextFilter` with `fun extractPostBlocks(packageName: String, allowedPackages: Set<String>, nodes: List<NodeSnapshot>, insets: ScreenInsets): List<ScreenTextBlock>`
  - `sealed interface ScrollSignal { data object HideOverlays : ScrollSignal; data class CaptureReady(val generationId: Long) : ScrollSignal }`
  - `class ScrollDebounceController(scope: CoroutineScope, debounceMs: () -> Long)` with:
    - `val signals: SharedFlow<ScrollSignal>`
    - `val currentGeneration: Long`
    - `fun onScrollOrContentChange(isScrollEvent: Boolean)`
    - `fun cancelPending()`
  - `class SocialAccessibilityService : AccessibilityService()` (adapts scroll-event monitoring pattern from `ervareza/screen-translator`, maps `rootInActiveWindow` to `List<NodeSnapshot>`, exposes static/singleton `AccessibilityEventBus` callbacks for `LiveTranslationSession`)

- [ ] **Step 1: Write the failing unit tests (including Review Focus #2)**

Create `app/src/test/java/com/livetrans/social/accessibility/PostTextFilterTest.kt` and `ScrollDebounceControllerTest.kt`:

```kotlin
class PostTextFilterTest {
    private val insets = ScreenInsets(1080, 2400, statusBarHeight = 90, navBarHeight = 140)

    @Test
    fun `filters out X metadata noise and keeps Chinese post body`() {
        val nodes = listOf(
            NodeSnapshot("16:45", RectBounds(10, 10, 120, 70), "TextView", null, true), // status bar
            NodeSnapshot("@elonmusk", RectBounds(100, 200, 400, 250), "TextView", null, true),
            NodeSnapshot("2h", RectBounds(420, 200, 480, 250), "TextView", null, true),
            NodeSnapshot("1.2K", RectBounds(100, 800, 200, 850), "TextView", null, true),
            NodeSnapshot("https://t.co/abc123", RectBounds(100, 600, 600, 650), "TextView", null, true),
            NodeSnapshot("今天北京下雨了，大家出门记得带伞！", RectBounds(100, 300, 980, 520), "TextView", null, true),
            NodeSnapshot("Home", RectBounds(100, 2300, 300, 2380), "TextView", null, true) // nav bar
        )
        val result = PostTextFilter().extractPostBlocks("com.twitter.android", setOf("com.twitter.android"), nodes, insets)
        assertEquals(1, result.size)
        assertEquals("今天北京下雨了，大家出门记得带伞！", result[0].text)
        assertEquals(TextSource.ACCESSIBILITY_POST, result[0].source)
    }

    @Test
    fun `returns empty list for non-allowlisted package`() {
        val nodes = listOf(NodeSnapshot("你好世界今天天气真好", RectBounds(50, 300, 900, 500), "TextView", null, true))
        val result = PostTextFilter().extractPostBlocks("com.android.settings", setOf("com.twitter.android"), nodes, insets)
        assertTrue(result.isEmpty())
    }
}

class ScrollDebounceControllerTest {
    @Test
    fun `rapid scrolls emit HideOverlays immediately and fire CaptureReady once after settle`() = runTest {
        val controller = ScrollDebounceController(this) { 300L }
        val emitted = mutableListOf<ScrollSignal>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { controller.signals.toList(emitted) }

        controller.onScrollOrContentChange(isScrollEvent = true)
        advanceTimeBy(150)
        controller.onScrollOrContentChange(isScrollEvent = true)
        advanceTimeBy(299)
        assertTrue(emitted.none { it is ScrollSignal.CaptureReady })

        advanceTimeBy(2)
        assertTrue(emitted.first() is ScrollSignal.HideOverlays)
        assertEquals(1, emitted.count { it is ScrollSignal.CaptureReady })
        job.cancel()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.accessibility.*"`
Expected: FAIL with unresolved references.

- [ ] **Step 3: Implement `NodeSnapshot.kt`, `PostTextFilter.kt`, `ScrollDebounceController.kt`, and `SocialAccessibilityService.kt`**

`PostTextFilter.extractPostBlocks` enforces:
- `packageName in allowedPackages`
- `isVisibleToUser && bounds.isValid()` and vertical midpoint strictly between `insets.statusBarHeight` and `insets.screenHeight - insets.navBarHeight`
- Excludes pure `@handle`, relative timestamps (`^\d+[smhdw]$`, `^\d{4}[/-]\d{1,2}[/-]\d{1,2}$`), numeric counters (`^\d+([.,]\d+)?[KMB万亿]?$`), pure URLs (`^https?://\S+$`), and ultra-short UI labels (< 2 CJK chars when CJK-only, or < 4 non-whitespace chars otherwise)
- Deduplicates identical `(text, bounds)` pairs and generates stable IDs from `packageName + text.hashCode() + bounds.top`.

`ScrollDebounceController` cancels any pending coroutine job on each event, increments `currentGeneration`, emits `HideOverlays` immediately when `isScrollEvent == true`, and after `debounceMs()` emits `CaptureReady(currentGeneration)`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.accessibility.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/accessibility/ app/src/test/java/com/livetrans/social/accessibility/
git commit -m "feat: add Accessibility post text filter, scroll debouncer, and service"
```

---

### Task 5: Optional Image OCR Module (`MediaProjection` + ML Kit Chinese/Latin)

**Files:**
- Create: `app/src/main/java/com/livetrans/social/ocr/OcrRegionDeduplicator.kt`
- Create: `app/src/main/java/com/livetrans/social/ocr/MlKitChineseOcrEngine.kt`
- Create: `app/src/main/java/com/livetrans/social/ocr/ScreenCaptureForegroundService.kt`
- Test: `app/src/test/java/com/livetrans/social/ocr/OcrRegionDeduplicatorTest.kt`
- Test: `app/src/test/java/com/livetrans/social/ocr/ScreenCaptureStateTest.kt`

**Interfaces:**
- Consumes: `RectBounds`, `ScreenTextBlock`, `TextSource` from Task 1; `SettingsRepository` from Task 2.
- Produces in `com.livetrans.social.ocr`:
  - `class OcrRegionDeduplicator(private val overlapThreshold: Float = 0.5f)` with `fun filterNonOverlapping(ocrBlocks: List<ScreenTextBlock>, accessibilityBlocks: List<ScreenTextBlock>): List<ScreenTextBlock>`
  - `interface OcrEngine { suspend fun recognizeBitmap(bitmap: Bitmap, packageName: String): List<ScreenTextBlock>; fun close() }`
  - `class MlKitChineseOcrEngine : OcrEngine` (uses `TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())` — handles Chinese + Latin in 1 pass)
  - `class ScreenCaptureStateController(private val onDisableOcrToggle: suspend () -> Unit, private val onReleaseHardware: () -> Unit)` with `val isCapturing: StateFlow<Boolean>`, `fun onPermissionGranted()`, `suspend fun onPermissionDenied()`, `suspend fun onProjectionRevoked()` (handles Review Focus #5 cleanly)
  - `class ScreenCaptureForegroundService : Service()` (starts foreground notification with `ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` strictly when OCR toggle is turned ON, registers `MediaProjection.Callback.onStop()` delegating to `ScreenCaptureStateController.onProjectionRevoked()`, captures single bitmap frames on demand via `ImageReader`)

- [ ] **Step 1: Write the failing unit tests (including Review Focus #5)**

Create `OcrRegionDeduplicatorTest.kt` and `ScreenCaptureStateTest.kt`:

```kotlin
class OcrRegionDeduplicatorTest {
    @Test
    fun `drops OCR blocks overlapping existing Accessibility post blocks and keeps meme text`() {
        val postBlock = ScreenTextBlock("p1", "帖子正文", RectBounds(50, 200, 950, 400), TextSource.ACCESSIBILITY_POST, "com.twitter.android")
        val dupOcr = ScreenTextBlock("o1", "帖子正文", RectBounds(55, 205, 940, 395), TextSource.IMAGE_OCR, "com.twitter.android")
        val memeOcr = ScreenTextBlock("o2", "搞笑配文", RectBounds(100, 500, 800, 620), TextSource.IMAGE_OCR, "com.twitter.android")

        val kept = OcrRegionDeduplicator().filterNonOverlapping(listOf(dupOcr, memeOcr), listOf(postBlock))
        assertEquals(listOf(memeOcr), kept)
    }
}

class ScreenCaptureStateTest {
    @Test
    fun `revoking MediaProjection resets OCR toggle to OFF and releases hardware`() = runTest {
        var toggleDisabled = false
        var released = false
        val controller = ScreenCaptureStateController(
            onDisableOcrToggle = { toggleDisabled = true },
            onReleaseHardware = { released = true }
        )
        controller.onPermissionGranted()
        assertTrue(controller.isCapturing.value)

        controller.onProjectionRevoked()
        assertFalse(controller.isCapturing.value)
        assertTrue(toggleDisabled)
        assertTrue(released)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.ocr.*"`
Expected: FAIL with unresolved references.

- [ ] **Step 3: Implement `OcrRegionDeduplicator.kt`, `MlKitChineseOcrEngine.kt`, and `ScreenCaptureForegroundService.kt`**

Implement the deduplicator (using `RectBounds.intersectionRatio`), `MlKitChineseOcrEngine` (Chinese v2 recognizer), `ScreenCaptureStateController`, and `ScreenCaptureForegroundService` (Android 14+ foreground type + `MediaProjection.Callback.onStop()` cleanup + single-frame `ImageReader` capture).

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.ocr.*"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/ocr/ app/src/test/java/com/livetrans/social/ocr/
git commit -m "feat: add opt-in MediaProjection OCR module with deduplication and revocation handling"
```

---

### Task 6: Two-Layer Overlay Renderer (1A Non-Touchable Cards + Corner Chips + 2A Bounded Auto-Fit & Detail Popup)

**Files:**
- Create: `app/src/main/java/com/livetrans/social/overlay/OverlayLayoutCalculator.kt`
- Create: `app/src/main/java/com/livetrans/social/overlay/OverlayWindowManager.kt`
- Create: `app/src/main/java/com/livetrans/social/overlay/FloatingBubbleController.kt`
- Test: `app/src/test/java/com/livetrans/social/overlay/OverlayLayoutCalculatorTest.kt`

**Interfaces:**
- Consumes: `RectBounds`, `TranslatedBlock`, `OverlayAppearance` from Task 1.
- Produces in `com.livetrans.social.overlay`:
  - `data class CardLayoutSpec(val blockId: String, val cardRect: RectBounds, val fontSizeSp: Float, val isTruncated: Boolean, val chipRect: RectBounds, val displayText: String)`
  - `class OverlayLayoutCalculator(val minFontSp: Float = 10f, val baseFontSp: Float = 14f, val chipWidthPx: Int = 132, val chipHeightPx: Int = 56)` with `fun computeLayouts(blocks: List<TranslatedBlock>, screenWidth: Int, screenHeight: Int, fontScale: Float, density: Float): List<CardLayoutSpec>`
  - `interface OverlaySink { fun renderCards(blocks: List<TranslatedBlock>, appearance: OverlayAppearance); fun hideCards(); fun showDetailPopup(block: TranslatedBlock, isLoadingAi: Boolean, errorMessage: String?); fun dismissDetailPopup(); fun showHintToast(messageVi: String) }`
  - `class OverlayWindowManager(context: Context, onChipAiClick: (TranslatedBlock) -> Unit, onChipToggleOriginal: (String) -> Unit, onChipExpandClick: (TranslatedBlock) -> Unit) : OverlaySink` (draws non-touchable full-screen canvas `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, pooled touchable corner chip mini-windows, and dismissible `FloatingDetailPopup` Compose view — referencing `Tensorlong/screen-trans` Compose `WindowManager` lifecycle pattern)
  - `class FloatingBubbleController(context: Context, onToggleLive: () -> Unit, onToggleOcr: () -> Unit, onOneShotAiScreen: () -> Unit, onOpenSettings: () -> Unit)` (edge-snapping draggable bubble + compact fan menu)

- [ ] **Step 1: Write the failing unit tests (including Review Focus #3)**

Create `app/src/test/java/com/livetrans/social/overlay/OverlayLayoutCalculatorTest.kt`:

```kotlin
class OverlayLayoutCalculatorTest {
    @Test
    fun `keeps card strictly inside originalRect and flags truncation on 3x Vietnamese expansion`() {
        val longVi = "Đây là một bản dịch tiếng Việt rất dài gấp ba lần câu tiếng Trung gốc để kiểm tra việc thu nhỏ chữ và cắt gọn dấu ba chấm trong khung cố định."
        val block = TranslatedBlock(
            ScreenTextBlock("1", "短中文句子", RectBounds(40, 300, 540, 390), TextSource.ACCESSIBILITY_POST, "com.twitter.android"),
            "zh", longVi, null, TranslationEngine.ML_KIT_OFFLINE
        )
        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(block), 1080, 2400, 1.0f, 3.0f)

        assertEquals(1, layouts.size)
        assertEquals(block.block.bounds, layouts[0].cardRect)
        assertEquals(10f, layouts[0].fontSizeSp, 0.01f)
        assertTrue(layouts[0].isTruncated)
    }

    @Test
    fun `clamps corner chips within screen bounds and avoids chip overlap on tightly stacked posts`() {
        val topPost = TranslatedBlock(ScreenTextBlock("1", "第一条", RectBounds(40, 300, 1060, 360), TextSource.ACCESSIBILITY_POST, "com.twitter.android"), "zh", "Bài một", null, TranslationEngine.ML_KIT_OFFLINE)
        val bottomPost = TranslatedBlock(ScreenTextBlock("2", "第二条", RectBounds(40, 365, 1060, 425), TextSource.ACCESSIBILITY_POST, "com.twitter.android"), "zh", "Bài hai", null, TranslationEngine.ML_KIT_OFFLINE)

        val layouts = OverlayLayoutCalculator().computeLayouts(listOf(topPost, bottomPost), 1080, 2400, 1.0f, 3.0f)
        val chip1 = layouts[0].chipRect
        val chip2 = layouts[1].chipRect

        assertTrue(chip1.right <= 1080 && chip2.right <= 1080)
        assertEquals(0f, chip1.intersectionRatio(chip2), 0.001f)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.overlay.OverlayLayoutCalculatorTest"`
Expected: FAIL with unresolved reference `OverlayLayoutCalculator`.

- [ ] **Step 3: Implement `OverlayLayoutCalculator.kt`, `OverlayWindowManager.kt`, and `FloatingBubbleController.kt`**

`OverlayLayoutCalculator` keeps `cardRect == block.bounds`, estimates character capacity at candidate font sizes stepping down from `baseFontSp * fontScale` to `minFontSp` (10f) to determine `fontSizeSp` and `isTruncated`, places `chipRect` at the top-right corner of `cardRect` clamped inside `[0, screenWidth]` × `[0, screenHeight]`, and nudges any colliding chip horizontally left (or skips rendering duplicate overlap) so stacked chips never cover each other or bottom Like/Retweet rows.

`OverlayWindowManager` sets `TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` on the full-screen card layer, manages a pool of small touchable chip windows (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`) updated in place without re-inflating views, and shows a dismissible Compose floating popup for full text + original toggle + AI slang explanation.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.overlay.OverlayLayoutCalculatorTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/overlay/ app/src/test/java/com/livetrans/social/overlay/
git commit -m "feat: add two-layer non-blocking overlay renderer, layout calculator, and floating bubble"
```

---

### Task 7: End-to-End Live Translation Session Controller

**Files:**
- Create: `app/src/main/java/com/livetrans/social/session/LiveTranslationSession.kt`
- Test: `app/src/test/java/com/livetrans/social/session/LiveTranslationSessionTest.kt`

**Interfaces:**
- Consumes: `AppConfig`, `ScreenTextBlock`, `TranslatedBlock` (Task 1); `SettingsRepository` (Task 2); `TranslationCoordinator` (Task 3); `PostTextFilter`, `ScrollDebounceController`, `ScrollSignal` (Task 4); `OcrRegionDeduplicator`, `OcrEngine` (Task 5); `OverlaySink` (Task 6).
- Produces in `com.livetrans.social.session`:
  - `class LiveTranslationSession(scope: CoroutineScope, configFlow: Flow<AppConfig>, getApiKey: () -> String?, postTextFilter: PostTextFilter, scrollDebouncer: ScrollDebounceController, ocrDeduplicator: OcrRegionDeduplicator, coordinator: TranslationCoordinator, overlaySink: OverlaySink, captureOcrBlocks: suspend (String) -> List<ScreenTextBlock>)` with:
    - `val isLiveActive: StateFlow<Boolean>`
    - `fun setLiveActive(active: Boolean)`
    - `fun onAccessibilityScrollOrChange(isScroll: Boolean, packageName: String, nodesProvider: () -> List<NodeSnapshot>, insets: ScreenInsets)`
    - `fun onToggleOriginal(blockId: String)`
    - `fun onRequestAiRetranslate(block: TranslatedBlock)`
    - `fun onRequestOneShotScreenAi()`

- [ ] **Step 1: Write the failing end-to-end session integration tests**

Create `app/src/test/java/com/livetrans/social/session/LiveTranslationSessionTest.kt`:

```kotlin
class LiveTranslationSessionTest {
    @Test
    fun `scroll hides overlay immediately then settle renders offline translations without calling OCR when toggle is OFF`() = runTest {
        var ocrCalled = false
        val fakeSink = FakeOverlaySink()
        val session = createSession(this, config = AppConfig(imageOcrEnabled = false), overlaySink = fakeSink, captureOcr = { ocrCalled = true; emptyList() })
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(true, "com.twitter.android", { listOf(chineseNode()) }, defaultInsets())
        assertTrue(fakeSink.hideCount >= 1)

        advanceTimeBy(350)
        assertEquals(1, fakeSink.lastRendered.size)
        assertFalse(ocrCalled)
    }

    @Test
    fun `tapping AI chip opens loading popup then updates card and popup with slang note`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(this, aiOutcome = AiTranslationOutcome.Success("Đỉnh nóc kịch trần", "绝绝子 = tiếng lóng khen cực kỳ xuất sắc"), overlaySink = fakeSink)
        val block = TranslatedBlock(ScreenTextBlock("1", "绝绝子", RectBounds(50, 300, 900, 450), TextSource.ACCESSIBILITY_POST, "com.twitter.android"), "zh", "Tuyệt vời", null, TranslationEngine.ML_KIT_OFFLINE)

        session.onRequestAiRetranslate(block)
        advanceUntilIdle()

        assertEquals("Đỉnh nóc kịch trần", fakeSink.lastPopupBlock?.translatedText)
        assertTrue(fakeSink.lastPopupBlock?.slangNote?.contains("tiếng lóng") == true)
    }

    @Test
    fun `shows gentle OCR fallback hint when allowlisted app yields zero Accessibility text nodes`() = runTest {
        val fakeSink = FakeOverlaySink()
        val session = createSession(this, config = AppConfig(imageOcrEnabled = false), overlaySink = fakeSink)
        session.setLiveActive(true)

        session.onAccessibilityScrollOrChange(false, "com.twitter.android", { emptyList() }, defaultInsets())
        advanceTimeBy(350)

        assertTrue(fakeSink.lastHintToast?.contains("OCR") == true)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.session.LiveTranslationSessionTest"`
Expected: FAIL with unresolved reference `LiveTranslationSession`.

- [ ] **Step 3: Implement `LiveTranslationSession.kt`**

Wire `ScrollDebounceController.signals` inside `scope`: `HideOverlays` calls `overlaySink.hideCards()`; `CaptureReady(gen)` extracts post blocks via `PostTextFilter`, optionally merges deduplicated OCR blocks ONLY when `config.imageOcrEnabled == true`, translates via `TranslationCoordinator.translateLiveBatch(..., gen, { scrollDebouncer.currentGeneration })`, and renders via `overlaySink.renderCards`. Emit a throttled Vietnamese hint toast (max once per app switch) if an allowlisted app returns zero text blocks while OCR is OFF. Handle `onToggleOriginal`, `onRequestAiRetranslate`, and `onRequestOneShotScreenAi`.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.session.LiveTranslationSessionTest"`
Expected: PASS (3 tests passed).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/session/ app/src/test/java/com/livetrans/social/session/
git commit -m "feat: wire LiveTranslationSession orchestrating Accessibility, optional OCR, hybrid translation, and overlay"
```

---

### Task 8: Setup Checklist, Settings UI & Application Wiring

**Files:**
- Create: `app/src/main/java/com/livetrans/social/ui/settings/SettingsViewModel.kt`
- Create: `app/src/main/java/com/livetrans/social/ui/setup/SetupChecklistScreen.kt`
- Create: `app/src/main/java/com/livetrans/social/ui/settings/SettingsScreen.kt`
- Create: `app/src/main/java/com/livetrans/social/LiveTransApp.kt`
- Create: `app/src/main/java/com/livetrans/social/MainActivity.kt`
- Create: `app/src/main/java/com/livetrans/social/ui/tile/LiveTransTileService.kt`
- Test: `app/src/test/java/com/livetrans/social/ui/settings/SettingsViewModelTest.kt`

**Interfaces:**
- Consumes: `SettingsRepository` (Task 2); `OfflineTranslator`, `AiTranslator`, `AiTranslationOutcome` (Task 3); `LiveTranslationSession` (Task 7); `FloatingBubbleController`, `OverlayWindowManager` (Task 6).
- Produces in `com.livetrans.social.ui.settings`:
  - `data class PermissionStatus(val accessibilityEnabled: Boolean, val overlayEnabled: Boolean)` with `val readyForTextMode: Boolean get() = accessibilityEnabled && overlayEnabled`
  - `data class ModelDownloadState(val langCode: String, val downloaded: Boolean, val isDownloading: Boolean = false)`
  - `class SettingsViewModel(settingsRepo: SettingsRepository, offlineTranslator: OfflineTranslator, aiTranslator: AiTranslator)` with `uiState: StateFlow<SettingsUiState>`, `refreshPermissions(status: PermissionStatus)`, `toggleOcr(enabled: Boolean)`, `downloadLanguageModel(langCode: String)`, `deleteLanguageModel(langCode: String)`, `saveAiConfig(...)`, `testAiConnection()`, `toggleAllowedPackage(pkg: String)`

- [ ] **Step 1: Write the failing ViewModel unit tests**

Create `app/src/test/java/com/livetrans/social/ui/settings/SettingsViewModelTest.kt`:

```kotlin
class SettingsViewModelTest {
    @Test
    fun `readyForTextMode is true once Accessibility and Overlay are granted without requiring MediaProjection`() = runTest {
        val vm = createViewModel()
        vm.refreshPermissions(PermissionStatus(accessibilityEnabled = true, overlayEnabled = true))
        assertTrue(vm.uiState.value.permissions.readyForTextMode)
    }

    @Test
    fun `testAiConnection updates status message from AiTranslator outcome`() = runTest {
        val vm = createViewModel(aiOutcome = AiTranslationOutcome.Success("OK", null))
        vm.saveAiConfig(AiProvider.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash", TranslationStyle.SOCIAL_NATURAL, "valid-key")
        vm.testAiConnection()
        advanceUntilIdle()
        assertEquals("Kết nối AI thành công!", vm.uiState.value.aiTestStatus)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.ui.settings.SettingsViewModelTest"`
Expected: FAIL with unresolved reference `SettingsViewModel`.

- [ ] **Step 3: Implement `SettingsViewModel.kt`, Compose screens, `LiveTransApp.kt`, and `MainActivity.kt`**

- `SetupChecklistScreen`: clear 2-step checklist (1. Bật Accessibility Service, 2. Cấp quyền Vẽ đè ứng dụng khác) with direct Android Settings intents; notes that screen capture permission is only requested when enabling Image OCR.
- `SettingsScreen`: offline ML Kit language manager (`zh`, `en`, `ja`, `ko` → `vi`), App Allowlist checklist (X pre-selected), AI API configuration (Gemini / OpenAI-compatible, masked key input, "Test kết nối", Literal vs Social Natural style), Overlay controls (opacity slider, font scale slider, adaptive Light/Dark toggle), and "Bật bong bóng nổi" primary action.
- `LiveTransApp`, `MainActivity`, & `LiveTransTileService`: dependency wiring connecting `SocialAccessibilityService`, `ScreenCaptureForegroundService` (with `ActivityResultContracts.StartActivityForResult` for MediaProjection consent when OCR toggle is turned ON), `FloatingBubbleController`, `LiveTranslationSession`, and an Android Quick Settings Tile to toggle live translation from the notification shade.

- [ ] **Step 4: Run test to verify it passes**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests "com.livetrans.social.ui.settings.SettingsViewModelTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/livetrans/social/ app/src/test/java/com/livetrans/social/ui/
git commit -m "feat: add Setup checklist, Settings Compose UI, and app service wiring"
```

---

### Task 9: Full Verification, Debug APK Build & On-Device Smoke Test Guide

**Files:**
- Create: `docs/TESTING_ON_DEVICE.md`

**Interfaces:**
- Consumes: complete app from Tasks 1–8.
- Produces: verified unit test suite, installable `app/build/outputs/apk/debug/app-debug.apk`, and step-by-step on-device verification guide for X/Twitter.

- [ ] **Step 1: Run the entire unit test suite**

Run: `.\gradlew.bat :app:testDebugUnitTest`
Expected: `BUILD SUCCESSFUL` with 0 failures across `model`, `data`, `translation`, `accessibility`, `ocr`, `overlay`, `session`, and `ui`.

- [ ] **Step 2: Build the sideloadable debug APK**

Run: `.\gradlew.bat :app:assembleDebug`
Expected: `BUILD SUCCESSFUL` and `app/build/outputs/apk/debug/app-debug.apk` exists.

- [ ] **Step 3: Write `docs/TESTING_ON_DEVICE.md`**

Document concise Vietnamese steps to sideload the APK on an Android 10–15 device and verify all 6 spec acceptance cases on X/Twitter:
1. Default text mode needs only Accessibility + Overlay (zero `MediaProjection` prompt).
2. Scrolling Chinese X feed hides cards immediately and translates on scroll-stop (<300ms offline).
3. Native scrolling and tapping tweets/links still work smoothly (`1A` non-touchable cards).
4. Long `zh → vi` posts stay inside post bounds with `...` and open full popup on corner chip tap (`2A`).
5. Tapping `AI` chip returns natural Vietnamese + slang note (and shows clear Vietnamese error if key missing/invalid).
6. Toggling "Dịch chữ trong ảnh (OCR)" prompts `MediaProjection`, translates meme text without duplicating post text, and reverting/revoking cleanly disables OCR without interrupting post translation.

- [ ] **Step 4: Commit**

```bash
git add docs/TESTING_ON_DEVICE.md
git commit -m "docs: add on-device verification checklist for X live translation"
```
