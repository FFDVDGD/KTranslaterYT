# KTranslaterYT

**Use KISS Translator inside Android YouTube while keeping native subtitle rendering.**

[![Build](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml/badge.svg)](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/FFDVDGD/KTranslaterYT)](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

[简体中文](README.md) | English

KTranslaterYT is an LSPosed module for the official Android YouTube app. It integrates [KISS Translator](https://github.com/fishjar/kiss-translator)—including its translation engines, interactive bilingual transcript, AI video summary, and settings—directly into YouTube and renders translated captions through YouTube's native subtitle view.

## Features

- **Native bilingual subtitles**: Preserves YouTube's native caption styling, scaling, fullscreen, and Picture-in-Picture experience without flashing untranslated captions first.
- **Full KISS Translator experience**: Supports all KISS Translator services, glossaries, custom rules, and translation caches. Settings follow YouTube's light/dark theme and apply immediately without losing current video translations.
- **Player menu and transcript**: Adds a translate button next to CC in the player (including Shorts) to toggle translation, browse and tap to seek in the bilingual transcript, and optionally run AI context enhancement or video summary.
- **Seamless update hot reload**: On frameworks supporting Xposed API 102+, installing a module update automatically reloads hooks and preserves the current video and subtitles without restarting YouTube.

## Requirements

- Android 9.0+ with root access.
- An Xposed framework supporting **Xposed API 101+** (such as LSPosed; **API 102+** enables update hot reload).
- Official Android YouTube (`com.google.android.youtube`). Not locked to a single app version, though major YouTube updates may still require adaptation.
- Up-to-date Android System WebView.

## Download & Setup

1. Download and install the APK from the [official module repository](https://github.com/Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt/releases/latest) or [GitHub Releases](https://github.com/FFDVDGD/KTranslaterYT/releases/latest).
2. Enable **KTranslaterYT** in LSPosed and make sure **YouTube** is checked in its scope.
3. Restart YouTube. Once loaded, future updates hot-reload automatically on API 102+ frameworks.
4. Open YouTube **Settings** and tap **KISS Translator** at the top to configure your translation service, target language, and subtitle preferences.
5. While watching a captioned video, tap the translate icon next to CC to toggle translation, open the bilingual transcript, or summarize the video.

The module has no launcher icon and requires no overlay, notification, or microphone permissions.

**Migrating from PolyglotYT:** Disable YouTube in `PolyglotYT`'s LSPosed scope first to avoid subtitle conflicts.

## Notes

- **Privacy**: Subtitle text is sent only to the translation service you configure, without attaching your YouTube login cookies. When you opt into AI context enhancement or video summary, only the public video title and description are fetched on demand. No audio is recorded and videos without captions are not transcribed.
- **Troubleshooting**: If prompted to update WebView, update Android System WebView first. If you see a hook installation failure toast after a YouTube update, please report it with your YouTube version and sanitized logs.
- **Signing**: Official releases are signed with the same maintainer key. Self-built or debug APKs use a different signature and cannot be installed over official builds.

## Feedback & Documentation

Report issues on [GitHub Issues](https://github.com/FFDVDGD/KTranslaterYT/issues) with your device model, Android version, Xposed framework & API version, YouTube version, WebView version, and sanitized LSPosed logs.

- [Changelog](CHANGELOG.md)
- [Building & Contributing](CONTRIBUTING.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Signing & Release Maintenance](docs/LSPOSED.md)

## Credits & License

Built on [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT) and [KISS Translator](https://github.com/fishjar/kiss-translator), licensed under [GNU General Public License v3.0](LICENSE).
