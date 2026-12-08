# Social Scroll Translator

Real-time Android translation overlay for scrolling foreign social media feeds (such as Chinese posts on X / Twitter) without copy-pasting or switching apps.

## Highlights

- **Live Text-Post Translation (Default):** Uses Android `AccessibilityService` to read post text and bounding boxes directly while scrolling—fast, accurate on small Chinese characters, battery-friendly, and requires **no `MediaProjection` prompt** in default mode.
- **Hybrid Translation Engine:**
  - **On-device Offline (Default):** Google ML Kit Language ID + ML Kit Translate (`zh`, `en`, `ja`, `ko` → `vi`), free and instant (< 300ms settle), automatically skipping Vietnamese posts.
  - **Manual AI Re-translation (Opt-in):** Bring your own encrypted API key (Gemini Flash or OpenAI-compatible) to translate internet slang/idioms on demand via per-post `AI` chips or a one-shot screen button—never auto-called while scrolling.
- **Non-Blocking Two-Layer Overlay:**
  - Non-touchable translation cards bounded strictly inside each post's original area (`FLAG_NOT_TOUCHABLE`) so native scrolling and tapping links remain smooth.
  - Pooled corner chips (`AI` / `Gốc` / expand) and a dismissible floating detail sheet with full text, slang notes, and one-tap Copy.
- **Optional Image/Meme OCR:** Disabled by default. Turning on **"Dịch chữ trong ảnh (OCR)"** starts an Android 14+ compliant `MediaProjection` foreground service with ML Kit Chinese+Latin OCR, deduplicated against text posts and cleanly reset on revocation.

## Tech Stack

- **Android:** Kotlin 2.0, Jetpack Compose (Material 3), `minSdk = 29` (Android 10), `targetSdk = 35` (Android 15)
- **ML & AI:** Google ML Kit (`translate`, `language-id`, `text-recognition-chinese`), OkHttp 4, Kotlinx Serialization
- **Storage & Security:** Jetpack DataStore Preferences, Android Keystore (`AES-256-GCM`) for API keys

## Build & Test

Requires **JDK 17** and **Android SDK Platform 35**:

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Documentation

- [Architecture & Design Spec](docs/specs/2026-12-08-android-live-social-translator-design.md)
- [Implementation Plan](docs/plans/2026-12-08-android-live-social-translator.md)
- [On-Device Testing Checklist (Vietnamese)](docs/TESTING_ON_DEVICE.md)
