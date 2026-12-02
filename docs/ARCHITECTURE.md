# KTranslaterYT Architecture

本文档介绍 KTranslaterYT 将 [KISS Translator](https://github.com/fishjar/kiss-translator) 集成到 Android 原生 YouTube 的整体架构与关键实现机制。

---

## 1. 总体分层

KTranslaterYT 不在 Kotlin 侧重写各家翻译服务与设置界面，而是采用「**构建期 AST 微创适配 + 宿主内嵌 WebView 沙箱 + 原生字幕渲染回注**」的五层架构：

```mermaid
flowchart TB
    subgraph Build["1. 构建期 (kiss/build.mjs + kiss/patches.mjs)"]
        UP["上游 KISS Translator 源码"] --> AST["Babel AST 定点补丁 (9 个模块 + 严格断言)"]
        AST --> ESB["esbuild ESM 分包 + Local AI 资产"]
        ESB --> ASSETS["APK assets/kiss/*"]
    end

    subgraph Runtime["2. WebView 沙箱运行时 (KissWebView + browser.js + shell.js)"]
        ASSETS --> WV["KissWebView (https://kiss-translator.android.invalid)"]
        WV --> SHIM["browser.js (懒加载 background / 同源 localStorage / Port)"]
        WV --> SHELL["shell.js (虚拟 <video> / 插值时钟 / kiss-youtube-captions-v1)"]
        SHELL -->|"fetch 代理 (流式分片 + AbortSignal)"| OK["OkHttpClient (剥离 Cookie)"]
    end

    subgraph Native["3. 原生 Hook 与渲染层 (Kotlin / libxposed API 102)"]
        CH["CaptionHook (DexKit)"] -->|"JSON3 时间轴 + 轨道"| KP["KissPlayer"]
        PH["PlaybackHook (MediaSession + DexKit LocalDirector)"] -->|"实时状态 / 时钟 / Seek"| KP
        PC["PlayerControlsHook (原生按钮 + 透明叠层)"] <--> KP
        SH["SettingsHook + KissOptions (全屏设置 Dialog)"] -->|"optionsDirty 热同步"| KP
        KP <-->|"WebMessage (KissAndroid)"| SHELL
        KP -->|"预翻译 cue 缓存 + onMeasure 首帧替换"| YTCC["YouTube 原生 SubtitleWindowView"]
    end
```

---

## 2. 构建期 AST 补丁管线

- **入口**：Gradle 任务 `buildKissAssets`（[app/build.gradle.kts](../app/build.gradle.kts)）在 `preBuild` 阶段调用 [kiss/build.mjs](../kiss/build.mjs)。
- **源码获取**：默认拉取基线版本 `v2.2.7`；支持 `-PkissLatest=true` 跟踪最新 Release，或通过环境变量 `KISS_SOURCE` 复用本地源码。
- **Babel AST 转换（[kiss/patches.mjs](../kiss/patches.mjs)）**：
  - 直接复用上游已安装的 `@babel/core`，零新增依赖；
  - 对 9 个上游文件做语义级 AST 修改，不依赖注释文本、缩进格式或 JSX 属性顺序，并对每个补丁点执行命中次数断言（以及构建结束后的全量补丁覆盖校验）：
    1. `config/client.js`：将 `"android"` 加入 `CLIENT_EXTS`；
    2. `libs/storageCoordination.js`：Android 单文档托管模式下跳过跨进程扩展锁；
    3. `views/Options/OptionsTheme.js`：注入 `AndroidSystemBars` 同步原生状态栏/导航栏主题色；
    4. `views/Options/Subtitle.js`：按 `i18n(...)` key 移除安卓不适用项（ASR、跳广告、网页样式、位置记忆等），保留视频总结配置；
    5. `subtitle/BilingualSubtitleManager.js`：移除网页字幕 DOM 渲染，将 `#updateCaptionDisplay` 重定向至 `kissPlayer.showCaption(..., nextBoundaryMs)`，并在 `start`/`appendSubtitles`/`updateSetting`/`translateAndStore`/`destroy` 接入预翻译队列同步与清理；
    6. `subtitle/Menus.js`：按 `name` 属性移除 `blurTranslation`、`skipAd` 开关；
    7. `subtitle/YouTubeSubtitleList.js`：隐藏生词本 Tab，为视频总结注入按需元数据获取；
    8. `subtitle/YouTubeCaptionProvider.js`：支持未翻译列表占位、按需上下文元数据、禁用 hover 查词、注入 `applyOptions()` 热更新入口及可重建的 `YouTubeInitializer`；
    9. `subtitle/subtitle.js`：移除网页 XHR 注入脚本调用。

---

## 3. WebView 虚拟扩展运行时与流式代理

- **虚拟本地域名与安全边界（[KissWebView.kt](../app/src/main/kotlin/icu/nullptr/polyglot/kiss/KissWebView.kt)）**：
  - 拦截 `https://kiss-translator.android.invalid/*`，由模块 `AssetManager` 直接提供 `kiss/` 资产并附带 `COOP`/`COEP` 与严格 CSP；
  - 禁用文件与 Content 访问，检查 `..` 路径穿越，仅允许 `mainFrame` 通过 `WebViewCompat.addWebMessageListener("KissAndroid")` 通信。
- **懒加载 Background 与同源存储（[kiss/browser.js](../kiss/browser.js)）**：
  - `background.js` 通过 `setBackgroundLoader` 拆分为独立动态 chunk，仅在首次 `runtime.sendMessage` 或 `runtime.connect` 时按需加载（Port 消息自动缓冲，加载后恢复 `globalThis.__KISS_CONTEXT__`）；
  - `storage.local` 映射到同源 `localStorage`，使 `options.html` 与 `watch.html` 天然共享配置，并仅在值实际变更时向原生上报 `optionsDirty`。
- **OkHttp 特权网络代理（[kiss/shell.js](../kiss/shell.js) + [KissWebView.kt](../app/src/main/kotlin/icu/nullptr/polyglot/kiss/KissWebView.kt)）**：
  - 劫持外部 `https:` `window.fetch`，经由 OkHttp 发起请求（绕过 WebView CORS），16KB 分片 Base64 流式回传并重组为 `ReadableStream`，支持 `AbortSignal` 取消，并剥离请求 `Cookie` 与响应 `Set-Cookie`。

---

## 4. 动态 Hook、事件驱动同步与零闪现字幕回注

### 4.1 跨版本动态解析
- **[CaptionHook.kt](../app/src/main/kotlin/icu/nullptr/polyglot/youtube/CaptionHook.kt)**：
  - 通过 `"subtitles are not given in non-decreasing start time order"` 定位时间轴构建器，沿字段读取与调用图（`readers`/`callers`）定位窗口类与字幕文档构造器（缺失时自动降级到构建方法）；
  - 通过含 `android.text.Editable` 的字幕渲染类调用者与 `SubtitleWindowView` 自动定位原生字幕窗口的 `onMeasure(int, int)` 并动态提取 `MutableList<CharSequence>` 字段；
  - 通过 `AUTO_TRANSLATE_CAPTIONS_OPTION` / `DISABLE_CAPTIONS_OPTION`、`a.`、`tlang` 与 `menu_item_captions` 定位字幕轨类、字段及轨道切换方法。
- **[PlaybackHook.kt](../app/src/main/kotlin/icu/nullptr/polyglot/youtube/PlaybackHook.kt)**：
  - Hook Android 框架 `MediaSession.setPlaybackState` / `setMetadata`（零混淆），实时获取播放/暂停/缓冲态、倍速、总时长与标题；
  - 用 DexKit 通过 `"Attempting to seek during an ad or non-seekable video"` 定位 `LocalDirector`，按 `VideoStage` 枚举常量与字段写访问定位状态切换方法，并在运行时交叉校准 `videoId`、`positionMs`、`durationMs`、`rate` getter 与原生 `seek`。
- **[SettingsHook.kt](../app/src/main/kotlin/icu/nullptr/polyglot/youtube/SettingsHook.kt)**：沿用 DexKit 特征解析 `androidx.preference.Preference` 相关方法，在 YouTube 设置顶栏注入 `KISS Translator` 入口。

### 4.2 事件驱动同步与零闪现字幕缓存
- **播放与几何同步（[KissPlayer.kt](../app/src/main/kotlin/icu/nullptr/polyglot/kiss/KissPlayer.kt) + [kiss/shell.js](../kiss/shell.js)）**：
  - 布局/可见性/CC 按钮状态通过 `OnLayoutChangeListener` + `OnPreDrawListener` 差量同步，播放/暂停/缓冲/拖动/倍速由 `MediaSession` 与 `LocalDirector` 事件实时驱动；
  - JS 侧基于 `performance.now()` 和倍速维护插值时钟，按 `BilingualSubtitleManager` 上报的 `nextBoundaryMs` 精准唤醒下一次 `timeupdate`；暂停或播放器隐藏时 0 定时器、0 IPC，仅播放时保留 1s 低频漂移校验。
- **预翻译队列缓存与零闪现替换**：
  - KT 提前预翻译好的字幕条目通过 `cues` 消息批量写入 Kotlin 侧的 `translatedCues` 缓存；
  - 当 YouTube 调用 `SubtitleWindowView.onMeasure` 显示任意新字幕时，`measureCaption` 直接在 Kotlin 内存缓存中按时间窗口、精确/子串匹配、双行分组与分句边界词元重叠匹配译文，在首帧即完成 `measured`/`drawn` 临时替换（`try/finally` 还原原列表）；
  - 字幕结束间隙不主动清空缓存或强刷布局，彻底消除尾帧与首帧的英文闪现。
- **触摸区域穿透**：JS 侧用 `MutationObserver` + `getBoundingClientRect()` 上报可见 KT 控件区域，[KissWebView.dispatchTouchEvent](../app/src/main/kotlin/icu/nullptr/polyglot/kiss/KissWebView.kt#L114-L118) 仅拦截命中区域内的手势，其余直接穿透至底层 YouTube 播放器。

---

## 5. libxposed API 102 模块安装热重载

- [module.prop](../app/src/main/resources/META-INF/xposed/module.prop) 声明 `targetApiVersion=102` 与 `autoHotReload=true`。
- **退出旧世代（`ModuleEntry.onHotReloading`）**：
  - 在主线程关闭已打开的设置弹窗（[KissOptions.dismissForHotReload](../app/src/main/kotlin/icu/nullptr/polyglot/kiss/KissOptions.kt#L24-L45)）、卸载旧 `KissWebView` 与视图监听器（保留原生按钮）、清理 [PlayerControlsHook](../app/src/main/kotlin/icu/nullptr/polyglot/youtube/PlayerControlsHook.kt) 追踪监听；
  - 仅使用 Boot ClassLoader / Android / 宿主类（`HashMap`、`WeakReference`、原始类型、`PlaybackState`、`MediaMetadata`、`String`）保存运行现场，杜绝跨 ClassLoader 类型转换异常，返回 `true` 批准热重载。
- **接管新世代（`ModuleEntry.onHotReloaded`）**：
  - 从新 APK 加载最新 `AssetManager` / `Resources`（即时生效新版 `kiss/` JS 资产与资源）；
  - 通过 [HookHelpers.kt](../app/src/main/kotlin/icu/nullptr/polyglot/util/HookHelpers.kt) 的 `beginHotReloadHooks` / `finishHotReloadHooks`，在重新安装各模块 Hook 时自动调用 API 102 `HookHandle.replaceHook()` 原子替换旧世代 Hook，并自动 `unhook()` 废弃 Hook（如 `Application.attach`）；
  - 按 FIFO 顺序在主线程恢复设置入口、当前视频/轨道/字幕事件、`LocalDirector` 控制器与直播/点播播放器锚点，无缝重新挂载新世代 `KissWebView`。
