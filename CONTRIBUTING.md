# 开发与构建指南

本文面向开发者与贡献者，说明本地构建、测试、真机热重载调试和上游 KISS Translator 适配流程。正式签名与 LSPosed 目录发布流程见 [docs/LSPOSED.md](docs/LSPOSED.md)，内部五层架构见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 环境准备

- **JDK**：17 及以上（推荐 JDK 21，与 CI 一致）
- **Node.js**：22 / 24 及以上（含 `npx` / `pnpm`）
- **Android SDK**：需安装 `platforms;android-37.0` 及对应 Build Tools，通过 `ANDROID_HOME` 环境变量或根目录 `local.properties`（`sdk.dir=...`）指定路径

## 常用构建命令

```bash
# 构建 Debug APK（默认拉取基线版本 KISS Translator v2.2.7）
./gradlew :app:assembleDebug

# 跟随上游最新版 KISS Translator Release 构建
./gradlew :app:assembleDebug -PkissLatest=true

# 构建无签名 Release APK（含 R8 混淆与资源裁剪）
./gradlew :app:assembleRelease
```

> Windows PowerShell 下请使用 `.\gradlew.bat`，并用 `$env:KISS_SOURCE="..."` 指定本地源码路径。

### 加速本地迭代（复用 KISS Translator 源码）

默认构建会通过 `kiss/build.mjs` 从 GitHub 克隆 `fishjar/kiss-translator` 到 `app/build/kiss-source` 并执行 `pnpm install`。本地开发时，可先手动克隆一次，之后设置环境变量 `KISS_SOURCE` 跳过重复拉取：

```bash
export KISS_SOURCE=/path/to/kiss-translator
./gradlew :app:assembleDebug
```

## 运行测试与校验

提交改动前，请确保以下校验全部通过：

```bash
# 1. 验证全部 9 个 KISS AST 补丁与 browser.js 运行时垫片
node --test kiss/patches.test.mjs

# 2. 验证 LSPosed 官方目录同步规则
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py'

# 3. 构建 Debug APK 与无签名 Release APK（含 R8 混淆与资源裁剪）
./gradlew :app:assembleDebug :app:assembleRelease
```

## 使用 API 102 热重载进行真机调试

在支持 **libxposed API 102** 的设备（如 LSPosed / Vector）上：

1. 首次安装并启用模块后重启一次 YouTube；
2. 修改 Kotlin 代码或 `kiss/` 脚本后，直接执行 `adb install -r app/build/outputs/apk/debug/app-debug.apk`；
3. 框架会自动调用 `onHotReloading` → `onHotReloaded` 原子替换 Hook 并重建 `KissWebView`，无需重启 YouTube；
4. 可在 LSPosed 日志中查看 `ModuleEntry`、`CaptionHook`、`PlaybackHook` 输出确认迁移结果。

## 跟进上游 KISS Translator 版本

1. 先用最新上游源码做一次验证构建与测试：
   ```bash
   ./gradlew :app:assembleDebug -PkissLatest=true
   node --test kiss/patches.test.mjs
   ```
2. 若上游调整了被补丁模块的 AST 结构，`kiss/patches.mjs` 会在构建期精确报错指出未命中的规则；请更新 `kiss/patches.mjs` 与 `kiss/patches.test.mjs` 中的对应 AST 选择器（避免退回脆弱的正则/注释匹配）。
3. 验证无误后，更新 `kiss/build.mjs` 中的 `baseline` 版本号并同步更新 [CHANGELOG.md](CHANGELOG.md)。

## Release 签名

正式发布签名及校验流程见 [docs/LSPOSED.md](docs/LSPOSED.md)（支持 `scripts/sign-release.ps1` 本地签名无签名正式包，或通过 `local.properties` / 环境变量 `ANDROID_STORE_FILE` 等由 Gradle 直接签名）。
