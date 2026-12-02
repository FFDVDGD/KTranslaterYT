# Changelog

All notable changes to **KTranslaterYT** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.1.0] - 2026-12-02

### Added
- Replaced PolyglotYT's built-in translation providers and native settings tree with an embedded [KISS Translator](https://github.com/fishjar/kiss-translator) (`v2.2.7` baseline) runtime hosted in an isolated `KissWebView`.
- Build-time Babel AST patching pipeline (`kiss/patches.mjs` & `kiss/build.mjs`) with strict match-count assertions and standalone Node unit tests (`kiss/patches.test.mjs`).
- OkHttp streaming HTTPS fetch bridge with `ReadableStream` chunking, `AbortSignal` cancellation, and `Cookie`/`Set-Cookie` stripping.
- Dynamic DexKit resolution across YouTube versions for caption timeline/document, native `SubtitleWindowView.onMeasure`, caption track selection, `LocalDirector` playback/seek, and settings entry injection.
- Android `MediaSession` event-driven playback state & metadata hooks paired with an interpolated cue-boundary JS clock.
- Kotlin-side pre-translated cue cache with multi-line and boundary-straddle matching to eliminate English caption flicker at cue transitions.
- Lazy `background.js` loading and zero-reload hot settings synchronization between `KissOptions` and `KissPlayer`.
- Native libxposed API 102 module installation hot reload (`autoHotReload=true`, `onHotReloading`, `onHotReloaded`, and atomic `HookHandle.replaceHook()` migration).
- GitHub Actions CI workflows for regular builds (`build.yml`) and daily upstream KISS Translator compatibility checks (`kiss-upstream.yml`).
