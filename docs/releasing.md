# 发版

发一个新版本 = 把提高了版本号的提交推到 GitHub 的 `main`。本地的 pre-push hook 负责打包和发布，GitHub Actions 负责上传 CDN 和部署落地页。

```
git push github native:main
  └─ .githooks/pre-push → scripts/release/pre_push.py
       ├─ 检查落地页「更新日志」和 release-notes/ 一致（不一致就停止推送）
       ├─ GitHub 已有 v<versionName> 的 Release → 只推送代码
       └─ 没有 → 本地打包签名 → 校验签名、版本号、ABI → 推送标签 → gh release create
                   └─ Actions「Publish release to OSS」：APK 和 latest.json（含更新说明）上传到 dl.magcraft.cn
  └─ main 推送完成，website/ 有变化
       └─ Actions「Deploy landing page」：再检查一次更新日志，部署 zenread.magcraft.cn
```

签名密钥只在本机（`key.properties`），所以 APK 一定在本地打包，Actions 只搬运已发布的 APK。

应用内检查更新先读 CDN 上的 `latest/latest.json`，读不到才问 GitHub（ARCHITECTURE.md §26）。所以 Actions 上传完成之前，用户在应用里看不到新版本；上传失败时要重跑（`gh run rerun <run-id>`，或在 Actions 页面对这个标签手动运行「Publish release to OSS」）。`latest.json` 的 `notes` 是 GitHub Release 正文，由上传脚本用 `gh release view` 取得；之后用 `gh release edit` 改了正文，也要重跑一次上传，应用里显示的说明才会跟着变。

## 第一次使用

每个克隆执行一次：

```bash
git config core.hooksPath .githooks
```

还需要：`gh` 已登录且有仓库写权限，`key.properties` 和 keystore，Android SDK（`local.properties` 的 `sdk.dir`，用其中的 `apksigner` 和 `aapt2`）。

## 发一个版本

1. 在 `app/build.gradle.kts` 里提高 `versionCode` 和 `versionName`。
2. 新建 `release-notes/<versionName>.md`。头部给落地页用，正文就是 GitHub Release 的说明（「安装」一节和 SHA-256 由 hook 自动加在末尾）：

   ```markdown
   ---
   date: 2026-12-07
   summary: 一句话摘要，显示在落地页时间线上。
   highlights:
     - 两三条要点，可以省略
   ---
   ## 变化
   一两句概述。

   - **要点**：说明……
   ```

   `date` 必须是发布当天（北京时间），否则 hook 会拒绝。
3. 运行 `scripts/release/changelog.py`，它会重写 `website/index.html` 里 `changelog:start` 和 `changelog:end` 之间的时间线（默认显示最近 5 个版本，其余折叠）。
4. 把三处改动一起提交，例如 `Release 0.15.0`。
5. 推送：`git push github native:main`。打包要几分钟，期间推送会停住；hook 要求当前检出的就是要推送的提交，并且没有未提交的改动。

推送前想先演练：

```bash
ZENREAD_RELEASE_DRY_RUN=1 git push github native:main
```

它会打包并做所有检查，把发布说明预览写到 `dist/release-notes-v<版本>.md`，然后取消推送，不打标签也不发布。

## 其他情况

- 只推代码、不发版：版本号没变时 hook 什么都不做（GitHub 上已经有这个版本的 Release）。临时跳过可以用 `ZENREAD_SKIP_RELEASE=1 git push …`（仍然检查更新日志），完全跳过 hook 用 `git push --no-verify`。
- 发布中途失败：再推送一次即可。已经推上去的标签会被沿用，只要它指向同一个提交。
- 只改落地页或发布说明的措辞：改 `release-notes/`，运行 `changelog.py`，提交并推送。已发布的 GitHub Release 正文不会自动跟着改，需要的话用 `gh release edit`。
- 任何一次发布都会覆盖 CDN 上的 `latest/zen-read.apk`，没有“只测试”的发布。上线前先在模拟器上测 R8 包：`./gradlew :app:assembleRelease -Pzenread.extraAbis=x86_64`。这样打出的包带 x86_64，hook 打包时不带这个参数，会重新打一个只含 arm64 的包。

## GitHub Actions 不能用时

推送、打包和创建 GitHub Release 都在本机完成，不受影响。Actions 负责的两步改在本机做，需要 `aliyun` CLI 已登录。推送完成后依次运行（以 0.20.0 为例）：

```bash
.github/scripts/publish-oss.sh v0.20.0 dist/zen-read-0.20.0.apk
```

```bash
scripts/release/deploy_site.sh
```

- 第一步把 APK 和 `latest.json` 传到 CDN；不做的话，应用里看不到新版本。
- 第二步部署落地页，和 Actions 用同一套打包方式和服务器命令。只部署已经推到 GitHub `main` 的内容；线上已经是这一版时什么都不做。先看不动：加 `--check`。
- `dl.magcraft.cn` 的证书也靠 Actions 续期（到期前 30 天内，每周尝试一次），目前没有本机脚本。Actions 长期不能用时要留意到期日。

## 网页版

网页版单独发布，不跟 Android 版本号，推送也不会触发它。

1. 确认没有未提交的改动，并按 [`web/README.md`](../web/README.md) 跑过类型检查、单元测试和浏览器测试。
2. 运行 `web/deploy/publish.sh`。它构建应用和阅读画布，检查引擎和许可证，然后两份一起切换上线。
3. 打开 https://zenread.magcraft.cn/app/ ，在「设置 → 关于」核对版本，再开一本书、断网重开一次。老访客要关掉所有网页版标签页再打开，才会换成新版本。

扫码连接的中转单独安装：`web/deploy/pair/install.sh`（先看内容：加 `--print`）。它更新 `/opt/zenread-pair/relay.py`、systemd 服务 `zenread-pair` 和两个 nginx 文件，nginx 配置检查不通过就换回旧文件。改了 `web/deploy/pair/` 或 `web/deploy/nginx/zenread-web-app.conf` 后要重跑。第一次上线的顺序是先中转，再网页版，最后 Android。

回退：在服务器上把 `/var/www/zenread-web/current` 指回 `releases` 里的上一个版本。如果新版本提高了浏览器数据库的版本（`web/src/storage/schema.ts` 的 `SCHEMA_VERSION`），旧版本会拒绝打开书库，不能这样回退。
