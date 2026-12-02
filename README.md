# KTranslaterYT

简体中文 | [English](README_EN.md)

**KTranslaterYT** 是一个面向 Android 版 YouTube 的 LSPosed（libxposed API 101 / 102）模块。它将 [KISS Translator](https://github.com/fishjar/kiss-translator) 的完整字幕翻译引擎、AI 上下文增强、视频总结与可视化设置页面无缝桥接到原生 YouTube 中，并通过 YouTube 原生字幕渲染器零闪现显示译文。

---

## 核心特性

- **YouTube 原生字幕渲染（零英文字幕闪现）**：保留 YouTube 原生字幕的字体、阴影、缩放、全屏与画中画体验；KT 提前预翻译好的字幕队列实时同步至 Kotlin 内存缓存，在 `SubtitleWindowView.onMeasure` 首帧即完成替换，支持双行滚动字幕与分句边界容错。
- **完整 KISS Translator 生态**：构建期通过 Babel AST 补丁自动拉取并适配上游 KISS Translator，直接支持其全部翻译服务（机器翻译、LLM、流式输出、术语表、规则、缓存及本地 WASM AI）与原生主题同步的完整设置界面。
- **播放器快捷菜单与字幕列表**：在 YouTube 播放器控制栏 CC 按钮旁集成原生触发按钮（同时支持 Shorts），提供翻译快捷开关、可点击跳转进度的双语字幕列表，以及按需触发的 **AI 上下文增强** 与 **视频总结**。
- **跨版本动态适配**：`CaptionHook`、`PlaybackHook`、`SettingsHook` 全部基于 DexKit 语义特征与 Android 框架 `MediaSession` 动态解析，不再写死单一 YouTube 版本或混淆类名。
- **事件驱动同步与无感设置热更新**：基于 `MediaSession`、`LocalDirector`、布局/绘制监听与前端插值时钟驱动字幕边界唤醒，暂停/隐藏时 0 轮询；修改设置关闭弹窗后在原 WebView 内原地热同步，不重载页面、不丢失当前视频译文。
- **libxposed API 102 自动热重载**：声明 `autoHotReload=true` 并实现完整的 `onHotReloading` / `onHotReloaded` 生命周期，通过 `HookHandle.replaceHook()` 原子迁移全部 Hook 并无损恢复当前视频播放与字幕现场，覆盖安装新版本 APK 后无需重启 YouTube。
- **安全与隐私隔离**：WebView 运行在本地保留虚拟域名（`kiss-translator.android.invalid`）与严格 CSP 下，外部 HTTPS 请求经由 OkHttp 代理并剥离 `Cookie` / `Set-Cookie`，按需拉取公开播放页标题与简介时不携带用户登录凭据，不录音、不对无字幕视频做听写。

---

## 运行环境要求

- **Android**：Android 9.0（API 28）及以上
- **Xposed 框架**：支持 **libxposed API 101+** 的 LSPosed / Vector 等框架
  - 支持 **libxposed API 102+** 时自动启用模块覆盖安装热重载
- **WebView**：较新版本的 Android System WebView（需支持 `WEB_MESSAGE_LISTENER`）
- **目标应用**：官方 Android 版 YouTube（`com.google.android.youtube`）

---

## 安装与使用

1. 安装 `KTranslaterYT` APK。
2. 在 LSPosed / Vector 管理器中启用 **KTranslaterYT**，确认作用域仅勾选 **YouTube**（`com.google.android.youtube`）。
   - 若此前安装过 `PolyglotYT`，请先取消 `PolyglotYT` 的 YouTube 作用域，避免字幕 Hook 冲突。
3. 重启 YouTube（首次加载后，在支持 API 102 的框架中后续升级覆盖安装模块将自动触发热重载，无需再强停 YouTube）。
4. 打开 YouTube **设置**，点击顶部的 **KISS Translator** 进入配置页，配置翻译接口、目标语言及字幕选项。
5. 播放带字幕的视频，点击播放器右上角 CC 旁的翻译图标即可打开 KT 快捷菜单与可点击跳转的双语字幕列表。
6. **视频总结与 AI 上下文增强**（可选）：
   - 在 KISS 设置的「字幕」→「视频总结」中选择总结服务与提示词，即可在字幕列表的「视频总结」标签页一键生成总结；
   - 「AI 上下文增强」可在字幕设置或播放器菜单中单独启用；
   - 两项功能仅在启用时按需请求当前视频的公开播放页以读取标题与简介（不携带 Cookie）；若读取失败则自动回退为仅使用字幕原文。

---

## 从源码构建

### 环境准备

- **JDK**：17 及以上（推荐使用 JDK 21，与 CI 一致）
- **Node.js**：22 / 24 及以上（含 `npx` / `pnpm`）
- **Android SDK**：需安装 `platforms;android-37.0` 及对应 Build Tools，并配置 `ANDROID_HOME` 或在根目录创建 `local.properties`（`sdk.dir=...`）

### 常用构建命令

```bash
# 构建 Debug APK（默认自动拉取基线版本 KISS Translator v2.2.7）
./gradlew :app:assembleDebug

# 跟随上游最新版 KISS Translator Release 构建
./gradlew :app:assembleDebug -PkissLatest=true

# 使用本地已有的 kiss-translator 源码目录（离线 / 快速本地迭代）
KISS_SOURCE=/path/to/kiss-translator ./gradlew :app:assembleDebug

# 构建无签名 Release APK（含 R8 混淆与资源裁剪）
./gradlew :app:assembleRelease

# 运行 KISS AST 补丁与 WebView 运行时垫片单元测试
node --test kiss/patches.test.mjs

# 运行 LSPosed 官方目录同步规则单元测试
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py'
```

> Windows PowerShell 下请使用 `.\gradlew.bat`，并用 `$env:KISS_SOURCE="..."` 指定本地路径。

### Release 签名配置

正式发布必须使用保存于**仓库之外**的持久正式密钥签名（禁止发布 CI 调试包，以保证后续覆盖安装与 API 102 热重载兼容），支持两种方式：

1. **推荐**：先执行 `./gradlew :app:assembleRelease`（或下载 CI 构建的 `KTranslaterYT-release-unsigned-*` 产物），再用 [scripts/sign-release.ps1](scripts/sign-release.ps1) 完成 16 KB 页对齐、v2+v3 签名与 `SHA256SUMS` 生成；
2. **Gradle 直接签名**：在根目录 `local.properties`（已被 `.gitignore` 忽略）或环境变量（`ANDROID_STORE_FILE` 等）中配置以下属性后执行 `./gradlew :app:assembleRelease`：

```properties
androidStoreFile=/path/to/ktranslateryt-release.p12
androidStorePassword=your_store_password
androidKeyAlias=ktranslateryt
androidKeyPassword=your_key_password
```

完整签名、发布检查清单及 LSPosed 官方目录同步配置见 [docs/LSPOSED.md](docs/LSPOSED.md)。

---

## 架构概览

```mermaid
flowchart TD
    YT["YouTube Native (CaptionHook / PlaybackHook / PlayerControlsHook)"] -->|"JSON3 字幕 + MediaSession/LocalDirector 事件"| KP["KissPlayer (状态中枢 / 预翻译队列缓存 / 触摸穿透)"]
    KP <-->|"WebMessage (KissAndroid)"| WV["KissWebView + shell.js + browser.js"]
    WV -->|"HTTPS fetch 代理 (流式 / AbortSignal / 去 Cookie)"| OK["OkHttpClient"]
    WV -->|"Babel AST 适配"| KT["上游 KISS Translator (翻译 / LLM / 列表 / 设置页)"]
    KT -->|"syncCues / upsertCue / showCaption"| KP
    KP -->|"SubtitleWindowView.onMeasure 首帧替换"| NativeCC["YouTube 原生字幕渲染"]
```

更详细的五层架构、DexKit 特征解析、零闪现匹配算法与 libxposed API 102 热重载流程请参阅 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

---

## 常见问题

- **弹出 `KTranslaterYT: X 个 hook 安装失败` 提示**
  - 请在 LSPosed 日志中筛选 `ModuleEntry`、`CaptionHook`、`PlaybackHook`、`SettingsHook` 查看具体未命中的 Hook，并附带 YouTube 版本号提交 Issue。
- **提示需要更新 Android System WebView**
  - 模块依赖 `WebViewCompat.addWebMessageListener`，请前往 Play 商店或系统更新升级 Android System WebView。
- **覆盖安装新 APK 后没有触发热重载**
  - 请确认当前 Xposed 框架支持 **libxposed API 102**，且手机中已经运行的是支持 `autoHotReload=true` 的版本（从不支持热重载的旧版升级时需先重启一次 YouTube）。

---

## 贡献与更新日志

- 开发指南与提交流程：[CONTRIBUTING.md](CONTRIBUTING.md)
- 签名与 LSPosed 发布维护：[docs/LSPOSED.md](docs/LSPOSED.md)
- 版本更新记录：[CHANGELOG.md](CHANGELOG.md)

---

## 致谢与许可

本项目基于以下开源项目构建：

- [PolyglotYT](https://github.com/Dr-TSNG/PolyglotYT)（原始 Xposed 架构与 YouTube Hook 思路）
- [KISS Translator](https://github.com/fishjar/kiss-translator)（字幕翻译引擎、AI 能力与设置界面）

本项目采用 [GNU General Public License v3.0](LICENSE) 开源许可协议发布。
