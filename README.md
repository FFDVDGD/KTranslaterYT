# KTranslaterYT

**在 Android 版 YouTube 中使用 KISS Translator 翻译字幕，保留原生字幕体验。**

[![Build](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml/badge.svg)](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/FFDVDGD/KTranslaterYT)](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

简体中文 | [English](README_EN.md)

KTranslaterYT 是适用于官方 Android 版 YouTube 的 LSPosed 模块，将 [KISS Translator](https://github.com/fishjar/kiss-translator) 的字幕翻译、字幕列表、视频总结和设置界面集成到 YouTube 中，并通过 YouTube 原生字幕直接显示译文。

## 功能

- **原生字幕显示双语译文**：保留 YouTube 原生字幕的字体、阴影、缩放、全屏和画中画体验，切换字幕时不闪现未翻译的原文。
- **完整 KISS Translator 功能**：支持 KISS Translator 的全部翻译服务、术语表、自定义规则和翻译缓存；设置页自动跟随 YouTube 深浅主题，修改后立即生效，不丢失当前视频的译文。
- **播放器快捷菜单与字幕列表**：在播放器右上角 CC 按钮旁增加翻译图标（同时支持 Shorts），可快速开关翻译、查看并点击跳转双语字幕列表，按需使用 AI 上下文增强和视频总结。
- **升级热重载**：在支持 Xposed API 102 的框架中，后续覆盖安装新版本可自动生效并保留当前播放与字幕状态，无需重启 YouTube。

## 使用要求

- Android 9.0 及以上，已 Root。
- 安装支持 **Xposed API 101 及以上**的 LSPosed 等框架（**API 102 及以上**自动启用更新热重载）。
- 官方 Android 版 YouTube（`com.google.android.youtube`），不锁定具体版本，但新版本仍可能需要适配。
- 较新版本的 Android System WebView。

## 下载与安装

1. 从[官方分发仓库](https://github.com/Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt/releases/latest)或[源码仓库](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)下载并安装 APK。
2. 在 LSPosed 中启用 **KTranslaterYT**，确认作用域中的 **YouTube** 已启用。
3. 重启 YouTube。首次加载后，支持 API 102 的框架在后续覆盖安装更新时会自动热重载。
4. 打开 YouTube **设置**，点击顶部的 **KISS Translator** 配置翻译服务、目标语言和字幕偏好。
5. 播放带字幕的视频，点击播放器右上角 CC 旁的翻译图标即可开关翻译、查看双语字幕列表或生成视频总结。

模块没有桌面图标，不需要额外授予悬浮窗、通知或录音权限。

**从 PolyglotYT 切换：** 请先在 LSPosed 中取消 `PolyglotYT` 的 YouTube 作用域，避免字幕功能冲突。

## 注意事项

- **隐私说明**：模块仅在翻译时向你配置的翻译服务发送字幕文本，不会携带你的 YouTube 登录凭据。仅在主动启用“AI 上下文增强”或“视频总结”时，按需读取当前视频公开页面的标题和简介；不录音，也不对无字幕视频做语音识别。
- **常见问题**：若提示需要更新 WebView，请先升级系统中的 Android System WebView；若 YouTube 更新后提示 Hook 安装失败，请附版本号和日志反馈。
- **签名说明**：官方发布包均使用同一维护者密钥签名；自行从源码编译的 APK 或调试包签名不同，不能直接覆盖安装官方包。

## 反馈与文档

通过 [Issues](https://github.com/FFDVDGD/KTranslaterYT/issues) 反馈问题，请附设备型号、Android 版本、Xposed 框架及 API 版本、YouTube 版本号、WebView 版本号和脱敏后的 LSPosed 日志。

- [更新记录](CHANGELOG.md)
- [开发与构建指南](CONTRIBUTING.md)
- [架构说明](docs/ARCHITECTURE.md)
- [签名与发布维护](docs/LSPOSED.md)

## 致谢与许可

基于 [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT) 与 [KISS Translator](https://github.com/fishjar/kiss-translator) 构建，采用 [GNU General Public License v3.0](LICENSE)。
