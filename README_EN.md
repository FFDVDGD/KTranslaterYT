# KTranslaterYT

[简体中文](README.md) | English

**KTranslaterYT** is an LSPosed (libxposed API 101 / 102) module for the Android YouTube app. It embeds [KISS Translator](https://github.com/fishjar/kiss-translator)'s full subtitle translation engine, AI context enhancement, video summarization, and settings UI inside YouTube while rendering translated captions natively through YouTube's own subtitle renderer with zero English flicker.

---

## Features

- **Native YouTube Caption Rendering (Zero-Flash)**: Preserves native YouTube caption typography, shadows, fullscreen, and Picture-in-Picture behavior. Pre-translated cues from KISS Translator are synced ahead of time into an in-memory Kotlin cue cache and substituted on the very first `SubtitleWindowView.onMeasure` pass, including support for rolling 2-line captions and segmentation boundary tolerances.
- **Full KISS Translator Ecosystem**: Fetches and adapts upstream KISS Translator at build time via verified Babel AST transforms—bringing its translation services (MT, LLMs, streaming, glossaries, rules, caches, and local WASM AI) and Material 3 settings UI directly to Android YouTube.
- **In-Player Menu & Interactive Transcript**: Injects a native trigger button beside YouTube's CC button (plus Shorts support) to toggle quick translation settings, browse a clickable bilingual subtitle list, and run on-demand **AI Context Enhancement** and **Video Summary**.
- **Version-Resilient Dynamic Hooks**: `CaptionHook`, `PlaybackHook`, and `SettingsHook` resolve host targets dynamically via DexKit bytecode graphs and Android's `MediaSession` framework APIs rather than hardcoding a single YouTube version or obfuscated class names.
- **Event-Driven Sync & Hot Options Apply**: Uses `MediaSession`, `LocalDirector`, layout/pre-draw observers, and an interpolated cue-boundary JS clock—zero polling when paused or hidden. Closing Settings hot-applies changes inside the live WebView without reloading the page or losing current translations.
- **libxposed API 102 Auto Hot Reload**: Declares `autoHotReload=true` and implements `onHotReloading` / `onHotReloaded` with atomic `HookHandle.replaceHook()` migration and classloader-neutral state handoff—updating the module APK applies live inside a running YouTube process without restarting YouTube.
- **Security & Privacy Isolation**: Serves bundled assets from a reserved local origin (`kiss-translator.android.invalid`) with strict CSP, proxies external HTTPS traffic through OkHttp while stripping `Cookie` and `Set-Cookie` headers, never forwards YouTube user cookies when fetching public watch-page metadata, and never captures audio or performs speech recognition on captionless videos.

---

## Requirements

- **Android**: Android 9.0 (API 28) or higher
- **Xposed Framework**: LSPosed / Vector or any framework supporting **libxposed API 101+**
  - **libxposed API 102+** enables automatic hot reload on module APK updates
- **WebView**: Up-to-date Android System WebView supporting `WEB_MESSAGE_LISTENER`
- **Host App**: Official YouTube for Android (`com.google.android.youtube`)

---

## Installation & Usage

1. Install the `KTranslaterYT` APK.
2. Enable **KTranslaterYT** in your LSPosed / Vector manager and scope it to **YouTube** (`com.google.android.youtube`).
   - If you previously used `PolyglotYT`, disable its YouTube scope to prevent hook conflicts.
3. Restart YouTube once. (On API 102+ frameworks, subsequent module APK upgrades hot-reload automatically without restarting YouTube.)
4. Open YouTube **Settings** and tap **KISS Translator** at the top to configure your translation service, target language, and subtitle options.
5. Play any captioned video and tap the translate icon next to the CC button in the player controls to open the KT quick menu and bilingual subtitle list.
6. **Video Summary & AI Context Enhancement** *(optional)*:
   - Configure a summary service and prompt under **Subtitle → Video Summary** in KISS settings, then open the **Summary** tab in the subtitle list.
   - **AI Enhanced Context** can be configured independently in settings or the in-player menu.
   - Both features fetch the public YouTube watch page on demand (without cookies) to read video title and description, falling back to raw caption text if unavailable.

---

## Building from Source

### Prerequisites

- **JDK**: 17+ (JDK 21 recommended, matching CI)
- **Node.js**: 22 / 24+ (with `npx` / `pnpm`)
- **Android SDK**: `platforms;android-37.0` and matching Build Tools, configured via `ANDROID_HOME` or `local.properties` (`sdk.dir=...`)

### Commands

```bash
# Build Debug APK (fetches pinned upstream KISS Translator baseline v2.2.7)
./gradlew :app:assembleDebug

# Build against the latest upstream KISS Translator release
./gradlew :app:assembleDebug -PkissLatest=true

# Build using a local kiss-translator checkout (offline / fast iteration)
KISS_SOURCE=/path/to/kiss-translator ./gradlew :app:assembleDebug

# Build unsigned Release APK (R8 minification & resource shrinking)
./gradlew :app:assembleRelease

# Run KISS AST patch and runtime shim tests
node --test kiss/patches.test.mjs

# Run LSPosed module repository sync tests
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py'
```

### Release Signing

Official releases must be signed with a persistent release keystore kept **outside the repository** (never publish debug-signed APKs, as signature changes break in-place upgrades and API 102 hot reload). Two workflows are supported:

1. **Recommended**: Build an unsigned Release APK with `./gradlew :app:assembleRelease` (or download the CI `KTranslaterYT-release-unsigned-*` artifact) and sign/verify/hash it with [scripts/sign-release.ps1](scripts/sign-release.ps1).
2. **Gradle signing**: Configure `local.properties` (gitignored) or environment variables (`ANDROID_STORE_FILE`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) and run `./gradlew :app:assembleRelease`:

```properties
androidStoreFile=/path/to/ktranslateryt-release.p12
androidStorePassword=your_store_password
androidKeyAlias=ktranslateryt
androidKeyPassword=your_key_password
```

See [docs/LSPOSED.md](docs/LSPOSED.md) for the full signing, release checklist, and `Xposed-Modules-Repo` mirroring workflow.

---

## Architecture

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for a detailed breakdown of the build-time Babel AST patching pipeline, WebView extension sandbox, DexKit + `MediaSession` dynamic hooks, pre-translated zero-flash cue cache, and libxposed API 102 hot-reload lifecycle.

---

## Contributing & Changelog

- Developer guide & PR guidelines: [CONTRIBUTING.md](CONTRIBUTING.md)
- Release signing & LSPosed repo sync: [docs/LSPOSED.md](docs/LSPOSED.md)
- Release history: [CHANGELOG.md](CHANGELOG.md)

---

## Credits & License

Built on top of:

- [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT)
- [KISS Translator](https://github.com/fishjar/kiss-translator)

Licensed under the [GNU General Public License v3.0](LICENSE).
