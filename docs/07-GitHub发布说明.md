# GitHub 发布说明

## 1. 发布前检查

- 源码包中不要包含：
  - `android/local.properties`
  - `android/.gradle/`、`android/app/build/`
  - `dist/` 里的历史 APK
  - `tmp/`、`.checkin-device.json`
  - 任何学号、密码、cookie、keystore
- 本仓库根目录的 `.gitignore` 已排除上述内容。
- 当前 Release APK 使用 debug 签名；如果要公开分发，建议改用独立 release keystore（不要提交 keystore 和密码）。

## 2. 创建 GitHub 仓库

在 GitHub 新建一个空仓库，例如 `csu-checkin-mfa`（Public）。不要勾选 “Add a README”。

## 3. 推送源码

在项目根目录执行（把 `<你的 GitHub 用户名>` 换成实际用户名）：

```bash
cd E:/HarnessWorkspace/projects/csu-checkin-mfa
git init -b main
git add .
git commit -m "Release v1.15.6"
git remote add origin https://github.com/<你的 GitHub 用户名>/csu-checkin-mfa.git
git push -u origin main
```

如果本目录已经有 `.git`，跳过 `git init` 和 `git remote add`，直接提交并 push。

## 4. 创建 Release

1. 打开仓库的 **Releases → New release**。
2. Tag 选择或新建 `v1.15.6`，Target 选 `main`。
3. 标题填：`CSU 打卡 v1.15.6`。
4. 描述复制 `GITHUB_RELEASE_v1.15.6.md` 的内容。
5. 上传附件：`dist/csu-checkin-v1.15.6-release.apk`。
6. 勾选 **Set as latest release**，点击 **Publish release**。

也可以使用 GitHub CLI：

```bash
gh release create v1.15.6 dist/csu-checkin-v1.15.6-release.apk \
  --title "CSU 打卡 v1.15.6" \
  --notes-file GITHUB_RELEASE_v1.15.6.md
```

## 5. 发布后检查

- 打开 Release 页面，确认 APK 可下载，SHA-256 为：
  `1b189226f9f6d58d79fd4b9da6bd43b0c641170ce545203f3239268dd49f3130`
- 打开仓库的 **Actions**，确认 `Build Android APK` 工作流通过（推送源码后自动触发）。
- 在手机上下载 APK 覆盖安装，确认设置、登录和桌面卡片入口正常。

## 6. 后续发版

1. 修改 `android/app/build.gradle.kts` 的 `versionCode` 和 `versionName`。
2. 更新 `README.md` 与 `GITHUB_RELEASE_vX.Y.Z.md`。
3. 构建并验证 APK。
4. 提交源码、创建同名 tag 和 GitHub Release，上传 APK。
