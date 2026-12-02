# Contributing to KTranslaterYT

感谢你对 KTranslaterYT 的兴趣！以下是本地开发、测试与提交 PR 的说明。

## 本地开发环境

- **JDK**: 17+（推荐 JDK 21）
- **Node.js**: 22 / 24+
- **Android SDK**: `platforms;android-37.0`

### 加速本地迭代（复用 KISS Translator 源码）

默认构建会通过 `kiss/build.mjs` 从 GitHub 克隆 `fishjar/kiss-translator` 到 `app/build/kiss-source` 并执行 `pnpm install`。本地开发时，你可以先手动克隆一次，之后设置环境变量 `KISS_SOURCE` 跳过重复拉取：

```bash
export KISS_SOURCE=/path/to/kiss-translator
./gradlew :app:assembleDebug
```

## 运行测试与校验

在提交改动前，请确保以下校验全部通过：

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
3. 验证无误后，更新 `kiss/build.mjs` 中的 `baseline` 版本号并同步更新 `README.md` / `CHANGELOG.md`。

## 提交 Issue 建议附带信息

- Android 版本与设备型号
- Xposed 框架名称及 API 版本（如 LSPosed API 102）
- YouTube 客户端版本号（如 `21.46.527`）
- Android System WebView 版本号
- LSPosed 模块日志片段
