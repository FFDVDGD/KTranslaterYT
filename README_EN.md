# KTranslaterYT

Translate captions inside the official Android YouTube app with [KISS Translator](https://github.com/fishjar/kiss-translator), rendered natively through YouTube's own subtitle view.

[![Build](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml/badge.svg)](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/FFDVDGD/KTranslaterYT)](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

[简体中文](README.md) | English

## Features

- **Native subtitle rendering**: Translated captions appear directly in YouTube's native caption view, keeping your font, size, color, shadow, fullscreen, and Picture-in-Picture experience without flashing untranslated text first.
- **Full KISS Translator integration**: Works out of the box with built-in free translators, or switch to LLM/third-party APIs, glossaries, custom rules, translated-only mode, and caching. Settings match YouTube's light/dark theme and take effect immediately.
- **Player menu & interactive transcript**: Adds a translate icon next to CC in the player (including Shorts) to toggle translation and open a tap-to-seek bilingual transcript.
- **AI context & video summary**: Optionally enable AI context enhancement for better translations, or generate a one-tap video summary from the transcript sheet.
- **Seamless updates**: On frameworks supporting module hot reload (Xposed API 102+), installing updates applies in place without restarting YouTube or losing the current video's captions.

## Requirements

- **OS**: Android 9.0+ with root access
- **Framework**: LSPosed / Vector or another framework supporting Xposed API 101+
- **Apps**: Official Android YouTube (`com.google.android.youtube`) and an up-to-date Android System WebView

## Installation & Usage

1. Download and install the APK from [Releases](https://github.com/FFDVDGD/KTranslaterYT/releases/latest).
2. Enable **KTranslaterYT** in LSPosed Manager and make sure **YouTube** is checked in its scope.
   - If you previously used `PolyglotYT`, uncheck YouTube in `PolyglotYT`'s scope first to avoid conflicts.
3. Restart YouTube once after initial activation.
4. **Configure translation**: Open YouTube **Settings** and tap **KISS Translator** at the top to pick your target language, translation service, and bilingual layout (caption font, size, and colors follow YouTube's native caption settings).
5. **Watch**: Play any video with CC captions and tap the translate icon next to CC to toggle translation or browse the tap-to-seek bilingual transcript.
6. **AI context & summary (optional)**: Configure video summary or enable AI context enhancement under **KISS Translator Settings → Subtitle**, then access them from the player menu or the **Summary** tab.

> No launcher icon is added, and no overlay, notification, or microphone permissions are required.

## Privacy

- Only subtitle text is sent to the translation service you configure in KISS Translator; YouTube login cookies are never attached.
- Only when you opt into AI context enhancement or video summary are the public video title and description fetched on demand without cookies (falling back to captions only if unavailable).
- The module translates existing YouTube CC captions (including auto-generated captions). It never records audio or transcribes uncaptioned videos.

## Troubleshooting

- **No translation or empty transcript**: Confirm the video has CC captions available and translation is toggled on in the player menu.
- **Prompted to update Android System WebView**: Update Android System WebView via your app store or system updates.
- **Broken after a YouTube update or hook failure toast**: Open an issue on [GitHub Issues](https://github.com/FFDVDGD/KTranslaterYT/issues) with your Android version, Xposed framework & API version, YouTube version, WebView version, and sanitized LSPosed logs.

## Documentation & Development

- [Changelog](CHANGELOG.md)
- [Building & Contributing](CONTRIBUTING.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Signing & Release Process](docs/LSPOSED.md)

## Credits & License

Built on [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT) and [KISS Translator](https://github.com/fishjar/kiss-translator), licensed under [GNU General Public License v3.0](LICENSE).
