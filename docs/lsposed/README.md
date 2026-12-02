# KTranslaterYT

**将 [KISS Translator](https://github.com/fishjar/kiss-translator) 无缝集成到 Android 版 YouTube，原生字幕零闪现显示双语译文。**

KTranslaterYT 是一个面向官方 Android 版 YouTube 的现代 LSPosed（libxposed API 101 / 102）模块。它在保留 YouTube 原生字幕渲染样式与画中画体验的同时，引入 KISS Translator 的完整翻译服务生态、可点击跳转的双语字幕列表、AI 上下文增强、视频总结与可视化设置页面。

## 功能

- **原生字幕零闪现渲染**：预翻译队列实时同步到 Kotlin 内存缓存，在 YouTube `SubtitleWindowView` 首帧即替换译文，保留原生字体、阴影、缩放、全屏与画中画体验。
- **完整 KISS Translator 生态**：直接复用 KISS Translator 全部翻译引擎（机器翻译、LLM、流式输出、术语表、规则、缓存与本地 WASM AI）及跟随 YouTube 深浅主题的完整设置页面。
- **播放器快捷菜单与字幕列表**：在播放器右上角 CC 旁添加原生触发按钮（同时支持 Shorts），提供快捷开关、可点击跳转进度的双语字幕列表，以及按需触发的 **AI 上下文增强** 与 **视频总结**。
- **跨版本动态适配**：核心 Hook 基于 DexKit 语义特征与 Android `MediaSession` 动态定位，不写死单一 YouTube 版本或混淆类名。
- **事件驱动同步与设置原地热更新**：无后台盲轮询；调整 KISS 设置关闭弹窗后原地热同步，不重载页面、不丢失当前视频译文。
- **libxposed API 102 自动热重载**：在支持 API 102 的框架中，覆盖安装新版本模块后自动原子迁移 Hook 并恢复当前播放与字幕现场，无需强停重启 YouTube。

## 使用要求

- Android 9.0（API 28）及以上。
- 已 Root，并安装支持 **libxposed API 101+** 的 LSPosed / Vector 等框架（**API 102+** 自动启用覆盖安装热重载）。
- 较新版本的 Android System WebView（需支持 `WEB_MESSAGE_LISTENER`）。
- 官方 Android 版 YouTube（`com.google.android.youtube`）。

## 下载与安装

1. 从[官方分发仓库](https://github.com/Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt/releases/latest)或[源码仓库](https://github.com/FFDVDGD/KTranslaterYT/releases/latest)下载正式签名的 APK（可按同目录的 `SHA256SUMS` 校验完整性）并安装。
2. 在 LSPosed 管理器中启用 **KTranslaterYT**，确认静态作用域 **YouTube**（`com.google.android.youtube`）已勾选。
   - 若此前安装过 `PolyglotYT`，请先取消 `PolyglotYT` 的 YouTube 作用域，避免字幕 Hook 冲突。
3. 重启 YouTube。首次加载后，在支持 API 102 的框架中后续升级覆盖安装将自动热重载。
4. 打开 YouTube **设置**，点击顶部的 **KISS Translator** 配置翻译接口与字幕偏好。
5. 播放带字幕视频时，点击播放器右上角 CC 旁的翻译图标即可打开快捷菜单、双语字幕列表与视频总结。

模块没有桌面图标，也不需要额外授予悬浮窗、通知或录音权限。

## 注意事项

- **隐私与网络隔离**：内嵌 WebView 运行在本地保留虚拟域名与严格 CSP 下，外部 HTTPS 翻译请求经由 OkHttp 代理并剥离 `Cookie` / `Set-Cookie`。仅在启用“AI 上下文增强”或“视频总结”时，按需无 Cookie 请求当前视频公开播放页的标题与简介；不对无字幕视频录音或听写。
- **签名一致性**：官方 Release 均使用同一维护者正式密钥签名。自行从源码构建的 APK 或调试包签名不同，不能直接覆盖安装官方包，也不能跨签名触发 API 102 热重载。
- **兼容性**：若 YouTube 大版本更新后提示 `hook 安装失败`，请导出 LSPosed 日志并附带 YouTube 版本号反馈。

## 反馈与文档

通过 [Issues](https://github.com/FFDVDGD/KTranslaterYT/issues) 反馈问题，请附 Android 版本、Xposed 框架及 API 版本、YouTube 版本号、WebView 版本号和脱敏后的 LSPosed 日志。

- [源码仓库](https://github.com/FFDVDGD/KTranslaterYT)
- [架构说明](https://github.com/FFDVDGD/KTranslaterYT/blob/main/docs/ARCHITECTURE.md)
- [更新记录](https://github.com/FFDVDGD/KTranslaterYT/blob/main/CHANGELOG.md)
- [签名与发布维护](https://github.com/FFDVDGD/KTranslaterYT/blob/main/docs/LSPOSED.md)

## 致谢与许可

本项目基于 [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT) 与 [KISS Translator](https://github.com/fishjar/kiss-translator) 构建，采用 [GNU General Public License v3.0](https://github.com/FFDVDGD/KTranslaterYT/blob/main/LICENSE) 开源许可协议发布。
