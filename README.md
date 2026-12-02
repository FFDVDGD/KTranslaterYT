# KTranslaterYT

在官方 Android 版 YouTube 中使用 [KISS Translator](https://github.com/fishjar/kiss-translator) 翻译字幕，并通过 YouTube 原生字幕直接显示双语译文。

[![Build](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml/badge.svg)](https://github.com/FFDVDGD/KTranslaterYT/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/FFDVDGD/KTranslaterYT)](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

简体中文 | [English](README_EN.md)

## 主要功能

- **原生字幕显示**：译文直接渲染在 YouTube 原生字幕上，保留原有字体、大小、颜色、阴影、全屏与画中画体验，切句时不闪现未翻译的原文。
- **完整 KISS Translator 体验**：支持免费翻译接口开箱即用，也支持在设置中切换大模型/第三方 API、配置术语表、自定义规则、仅显示译文与翻译缓存；设置页自动跟随 YouTube 深浅主题，修改后立即生效。
- **播放器快捷菜单与字幕列表**：在播放器右上角 CC 按钮旁增加翻译图标（同样支持 Shorts），可快速开关翻译，并展开可点击跳转进度的双语字幕列表。
- **AI 上下文增强与视频总结**：可选开启上下文增强提升译文准确度，或在字幕列表的「视频总结」标签页一键总结当前视频。
- **无缝覆盖升级**：在支持模块热重载的框架（Xposed API 102+）中，后续更新模块后无需重启 YouTube，自动保留当前播放与字幕状态。

## 使用要求

- **系统**：Android 9.0 及以上，已 Root
- **框架**：支持 Xposed API 101 及以上的 LSPosed / Vector 等框架
- **应用**：官方 Android 版 YouTube（`com.google.android.youtube`）及较新版本的 Android System WebView

## 安装与使用

1. 前往 [Releases](https://github.com/FFDVDGD/KTranslaterYT/releases/latest) 下载并安装 APK。
2. 在 LSPosed 管理器中启用 **KTranslaterYT**，确认作用域仅勾选 **YouTube**。
   - 若此前使用过 `PolyglotYT`，请先取消 `PolyglotYT` 的 YouTube 作用域，避免字幕冲突。
3. 首次启用后重启一次 YouTube。
4. **配置翻译**：打开 YouTube **设置**，点击最顶部的 **KISS Translator**，选择目标语言、翻译服务及双语显示方式（字幕字体、字号和配色直接沿用 YouTube 原生字幕设置）。
5. **观看视频**：播放带 CC 字幕的视频，点击播放器右上角 CC 旁的翻译图标，即可开关翻译、查看并点击跳转双语字幕列表。
6. **AI 增强与视频总结（可选）**：在 **KISS Translator 设置 → 字幕** 中配置「视频总结」服务或开启「AI 上下文增强」，随后在播放器翻译菜单或字幕列表的「视频总结」页签使用。

> 模块没有桌面图标，不需要授予悬浮窗、通知或麦克风权限。

## 隐私说明

- 仅将待翻译字幕发送到你在 KISS Translator 中配置的翻译服务，请求不携带你的 YouTube 登录 Cookie。
- 仅在你主动启用「AI 上下文增强」或「视频总结」时，按需无 Cookie 读取当前视频公开页面的标题和简介；读取失败会自动回退为仅使用字幕内容。
- 模块依赖视频本身提供的 CC 字幕（含自动生成字幕），不会录音，也不会对无字幕视频进行语音听写。

## 常见问题

- **没有出现翻译或字幕列表为空**：请确认当前视频本身包含 CC 字幕，且已在播放器翻译菜单中开启翻译。
- **提示需要更新 Android System WebView**：请先在应用商店或系统更新中升级 Android System WebView。
- **YouTube 更新后功能失效或弹出安装失败提示**：请前往 [Issues](https://github.com/FFDVDGD/KTranslaterYT/issues) 反馈，并附上 Android 版本、框架及 API 版本、YouTube 版本号、WebView 版本号和脱敏后的 LSPosed 日志。

## 文档与开发

- [更新日志](CHANGELOG.md)
- [开发与构建指南](CONTRIBUTING.md)
- [架构说明](docs/ARCHITECTURE.md)
- [签名与发布流程](docs/LSPOSED.md)

## 致谢与许可

基于 [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT) 与 [KISS Translator](https://github.com/fishjar/kiss-translator) 构建，采用 [GNU General Public License v3.0](LICENSE) 开源许可协议发布。
