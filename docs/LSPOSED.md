# 签名与发布维护

面向维护者。日常构建与测试步骤见 [CONTRIBUTING.md](../CONTRIBUTING.md)，架构说明见 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 版本与仓库

应用 ID 为 `io.github.ffdvdgd.ktranslateryt`。发布新 APK 时，在 [app/build.gradle.kts](../app/build.gradle.kts) 修改 `versionName` 并严格递增 `versionCode`；仅修改文档无需重新打包或升版。

| 仓库 | 内容 | Release 标签 | 标题 |
| --- | --- | --- | --- |
| [FFDVDGD/KTranslaterYT](https://github.com/FFDVDGD/KTranslaterYT) | 源码、文档、正式包 | `v<versionName>` | `KTranslaterYT v<versionName>` |
| [官方分发仓库](https://github.com/Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt) | 模块介绍、正式包 | `<versionCode>-<versionName>` | `<versionName>` |

例如，`0.1.0` 的 `versionCode` 为 `1`，两处标签分别为 `v0.1.0` 和 `1-0.1.0`。两个仓库分发**同一个正式签名的 APK 和 `SHA256SUMS`**，不分别构建。

## 正式签名

所有正式 Release **必须使用同一维护者正式密钥签名**，严禁发布 CI 临时调试密钥签名的 `app-debug.apk`，否则后续版本无法覆盖安装，也会破坏 libxposed API 102 覆盖安装热重载。

> 首次使用正式密钥签名发布后，请将 `apksigner verify --print-certs` 输出的证书 SHA-256 指纹回填到下方并长期核对。

```text
（待首次正式签名发布后回填正式证书 SHA-256 指纹）
```

密钥和密码文件必须保存在**仓库目录之外**，不写入 Git、GitHub Actions Secrets 或 Release，并单独离线备份。

### 方式一：本地签名无签名正式包（推荐，与 OneShade 一致）

CI（`.github/workflows/build.yml`）每次推送均会构建并上传无签名正式包产物 `KTranslaterYT-release-unsigned-kiss-<ver>`（`app-release-unsigned.apk`）；也可以在本地执行 `./gradlew :app:assembleRelease` 生成 `app/build/outputs/apk/release/app-release-unsigned.apk`。

在 Windows PowerShell 中使用 [scripts/sign-release.ps1](../scripts/sign-release.ps1) 完成 16 KB 页对齐、v2+v3 正式签名（禁止 debuggable APK）、证书校验与 `SHA256SUMS` 生成：

```powershell
# 仅首次需要：在仓库外创建新的 PKCS#12 正式密钥库（交互输入强密码或配合 -PasswordFile）
.\scripts\sign-release.ps1 -Keystore 'D:\PrivateKeys\ktranslateryt-release.p12' -Alias 'ktranslateryt' -InitKeystore

# 对本地构建或从 CI 下载的 app-release-unsigned.apk 执行正式签名与校验
.\scripts\sign-release.ps1 `
    -Keystore 'D:\PrivateKeys\ktranslateryt-release.p12' `
    -Alias 'ktranslateryt' `
    -PasswordFile 'D:\PrivateKeys\ktranslateryt-pass.txt' `
    -InputApk 'app\build\outputs\apk\release\app-release-unsigned.apk'
```

在 Linux / macOS Bash 中亦可直接调用 Android build-tools：

```sh
VERSION='0.1.0'
APK="dist/KTranslaterYT-v$VERSION.apk"
KEYSTORE='/私有目录/ktranslateryt-release.p12'
PASSWORD_FILE='/私有目录/ktranslateryt-pass.txt'

mkdir -p dist
zipalign -f -P 16 4 app/build/outputs/apk/release/app-release-unsigned.apk dist/.aligned.apk
apksigner sign --ks "$KEYSTORE" --ks-key-alias ktranslateryt \
  --ks-pass "file:$PASSWORD_FILE" \
  --v1-signing-enabled false --v2-signing-enabled true \
  --v3-signing-enabled true --v4-signing-enabled false \
  --debuggable-apk-permitted false --out "$APK" \
  dist/.aligned.apk
rm -f dist/.aligned.apk
apksigner verify --verbose --print-certs "$APK"
zipalign -c -P 16 -v 4 "$APK"
(cd dist && sha256sum "KTranslaterYT-v$VERSION.apk" > SHA256SUMS)
```

### 方式二：通过 `local.properties` 或环境变量由 Gradle 直接签名

也可以在项目根目录的 `local.properties`（已被 `.gitignore` 忽略）或环境变量中配置正式密钥，运行 `./gradlew :app:assembleRelease` 直接输出已签名的 `app/build/outputs/apk/release/app-release.apk`：

```properties
androidStoreFile=/私有目录/ktranslateryt-release.p12
androidStorePassword=你的密钥库密码
androidKeyAlias=ktranslateryt
androidKeyPassword=你的密钥密码
```

对应环境变量名：`ANDROID_STORE_FILE`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。`debug` 变体始终保留标准调试签名，不会误用正式密钥签出 `debuggable=true` 的调试包。发布前仍需重命名为 `KTranslaterYT-v<versionName>.apk` 并生成 `SHA256SUMS`。

## 发布检查

1. CI 构建、KISS AST 单元测试（`node --test kiss/patches.test.mjs`）和同步脚本单元测试（`python3 -B -m unittest discover -s .github/scripts -p 'test_*.py'`）全部通过；完成实机验证（含 API 102 热重载）。
2. 核对 `app/build.gradle.kts` 与最终 APK 中的 `applicationId`、`versionCode`、`versionName`；确认包含 `META-INF/xposed/module.prop`、`java_init.list`、`scope.list`，且不含 `libxposed:api` 运行时实现类。
3. 确认正式包不含 `android:debuggable="true"`，且文件名不以 `-debug.apk` 或 `-unsigned.apk` 结尾。
4. 验证正式签名证书指纹、`zipalign -c -P 16` 与 `SHA256SUMS` 一致；发布包须与实机验证包完全一致。
5. 更新 [CHANGELOG.md](../CHANGELOG.md) 和必要文档。
6. 检查仓库与附件不含密钥、密码文件、设备日志或私有配置。

在源码仓库创建含 `KTranslaterYT-v<versionName>.apk` 与 `SHA256SUMS` 的草稿，核对无误后公开；公开后同步工作流自动镜像到官方分发仓库：

```powershell
$version = '0.1.0'
gh release create "v$version" "dist\KTranslaterYT-v$version.apk" "dist\SHA256SUMS" `
    --repo FFDVDGD/KTranslaterYT --target main --title "KTranslaterYT v$version" `
    --notes-file release-notes.md --draft

# 核对草稿版本、说明和附件无误后公开：
gh release edit "v$version" --repo FFDVDGD/KTranslaterYT --draft=false --latest
```

> 不要覆盖同一已发布标签下内容不同的 APK；如有修正请递增 `versionCode` 与 `versionName` 后发布新版本。

## 官方分发仓库同步

[同步工作流](../.github/workflows/sync-module-repo.yml)在以下事件自动运行：

- `main` 的 `docs/lsposed/README.md`、`SUMMARY`、`LICENSE` 或同步脚本更新：同步说明文件。
- 源码 Release 发布或编辑（非草稿）：校验版本、签名产物命名与 `SHA256SUMS` 后，同步原始 APK、`SHA256SUMS` 和版本说明。

分发标签从**对应源码标签**的 `app/build.gradle.kts` 读取版本生成，不使用当前 `main` 分支的版本。脚本会拒绝同步 `-debug.apk` / `-unsigned.apk`，拒绝覆盖同标签下已发布但哈希不同的附件，且重复运行不产生多余提交或改动。

首次启用需完成以下步骤：

1. 在 [Xposed-Modules-Repo/submission](https://github.com/Xposed-Modules-Repo/submission/issues/new) 提交标题为 `[submission] io.github.ffdvdgd.ktranslateryt` 的申请，等待官方机器人创建 `Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt` 并授予写权限。
2. 在 [FFDVDGD/KTranslaterYT Actions Secrets](https://github.com/FFDVDGD/KTranslaterYT/settings/secrets/actions) 添加 `MODULE_REPO_TOKEN`：使用对官方分发仓库具备写权限的专用 **classic PAT**，仅勾选 `public_repo`，设置有效期并在到期前轮换（GitHub 内置 `GITHUB_TOKEN` 无法跨仓库写入）。
3. 在 `Xposed-Modules-Repo/io.github.ffdvdgd.ktranslateryt` 网页端设置仓库 About：
   - **Description**：`KTranslaterYT`
   - **Website**：`https://github.com/FFDVDGD/KTranslaterYT`
4. 在源码仓库 Actions 中手动触发一次「同步 LSPosed 官方目录」（`release_tag=latest`）验证首次同步。

只同步以下文件，不镜像源码：

| 分发仓库文件 | 来源 |
| --- | --- |
| `README.md` | [docs/lsposed/README.md](lsposed/README.md)（所有外链均为绝对 URL） |
| `SUMMARY` | 源码仓库根目录 [SUMMARY](../SUMMARY) |
| `LICENSE` | 源码仓库根目录 [LICENSE](../LICENSE) |
