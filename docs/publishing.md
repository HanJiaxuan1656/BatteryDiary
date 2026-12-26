# 发布电池日记 Android 更新

推送 `main` 只运行构建、单元测试和 Lint。只有推送 `vX.Y.Z` 标签时，[正式发布工作流](../.github/workflows/release.yml)才会签名并创建公开的 GitHub Release。不要对未审查的提交打发布标签。

## 首次发布前

1. 用 Android Studio 的 **Build → Generate Signed Bundle / APK → APK** 创建专用的发布密钥库，放在项目目录外。如果已有正式版本，务必沿用其证书。离线备份密钥库、别名和密码，丢失密钥将无法给已有用户覆盖升级。不要使用 `debug.keystore`。
2. 在仓库的 **Settings → Secrets and variables → Actions** 配置下表。不要把密钥、Base64 内容或密码粘到代码、聊天或日志中。只向可信维护者授予写入和发布权限，建议限制 `v*` 标签创建权限。

| 类型 | 名称 | 内容 |
| --- | --- | --- |
| Secret | `ANDROID_KEYSTORE_BASE64` | 发布密钥库文件的完整 Base64 编码（不是路径） |
| Secret | `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| Secret | `ANDROID_KEY_ALIAS` | 发布密钥别名 |
| Secret | `ANDROID_KEY_PASSWORD` | 密钥密码；若与库密码相同，两项都需要填写 |
| Variable | `ANDROID_CERT_SHA256` | 发布证书 SHA-256 指纹，允许冒号分隔，不是 APK 的哈希 |

用 JDK 的 `keytool -list -v -keystore <密钥库路径> -alias <别名>` 查看证书指纹。若已安装 GitHub CLI 并登录，也可以在本仓库根目录执行以下 PowerShell 命令，直接写入第一个 Secret，不在终端输出密钥内容。其余三项 Secret 可用 `gh secret set 名称` 按提示交互输入。

```powershell
$store = Read-Host '输入发布密钥库绝对路径'
[Convert]::ToBase64String([IO.File]::ReadAllBytes($store)) | gh secret set ANDROID_KEYSTORE_BASE64
```

## 每次发布

1. 确认 [app/build.gradle](../app/build.gradle) 的 `versionCode` 比已发布版本大，`versionName` 与标签对应。新建 `docs/releases/vX.Y.Z.md`，用简短的纯文本说明变化，最多 4000 个 UTF-16 单元。
2. 提交到 `main`，等 [Android checks](https://github.com/HanJiaxuan1656/BatteryDiary/actions/workflows/checks.yml) 通过。在测试机验证更新后，再给同一提交打标签。例如，以下命令**会触发公开发布**：

```powershell
git tag -a v0.3.0 -m "BatteryDiary v0.3.0"
git push origin v0.3.0
```

3. 在 [Actions](https://github.com/HanJiaxuan1656/BatteryDiary/actions) 查看发布结果。工作流会测试、构建、签名，核对证书指纹、包名、标签和版本号，然后把 `BatteryDiary.apk`、`update.json` 和 `SHA256SUMS.txt` 作为附件一同发布。若密钥缺失或校验失败，工作流停止，不使用调试签名兜底。
4. 查看 [最新版本](https://github.com/HanJiaxuan1656/BatteryDiary/releases/latest) 是否有三个附件。首次安装从该页面下载正式版，后续正式版可在设置中检查更新。不要改写已发布标签或替换同一版本的 APK。

客户端从 `/releases/latest/download/update.json` 获取元数据，只选择 `versionCode` 更大且与当前 Android 版本兼容的包，下载地址固定为 `/releases/download/vX.Y.Z/BatteryDiary.apk`。若仓库迁移或维护自己的分支，需同步修改 `Release.PAGE`。访问 GitHub 失败时不影响电池记录。
