<h1 align="center">Zen Read</h1>

<p align="center">
  一款 Android 原生电子书阅读器，用 Kotlin、Jetpack Compose 和 Material 3 Expressive 构建。<br>
  An Android-native e-book reader built with Kotlin, Jetpack Compose and Material 3 Expressive.
</p>

<p align="center">
  <a href="https://github.com/Waverly-W/zen-read/releases/latest">下载 APK</a> ·
  <a href="ARCHITECTURE.md">架构说明</a> ·
  <a href="LICENSE">GPL-3.0-or-later</a>
</p>

<p align="center"><img src="docs/screenshots.png" alt="书架、阅读页、阅读统计和外观设置的截图"></p>

## 功能

- **书库**：支持 EPUB、MOBI、AZW3、FB2、PDF、CBZ 和 TXT（导入时自动识别编码、按章节拆分），阅读引擎为 [foliate-js](https://github.com/johnfactotum/foliate-js)；书架可按书名或作者搜索、排序，可以建分组，也可以把书设为私密，私密书架需要验证锁屏才能打开；可以在同一 Wi-Fi 下用电脑浏览器给手机传书；每本书有详情页，显示阅读时长、读完日期等，并可修改书名和作者。
- **排版**：可调字体、字号、行距、段间距、首行缩进、页边距和翻页方式；有多种页面主题，可下载中文字体或导入自己的字体。
- **阅读工具**：繁简转换、横屏或平板上自动双栏、书内全文搜索、跳转后一键返回原位置、点图查看大图（缩放、滑动浏览全书图片、保存）、音量键翻页、屏幕常亮时长可调。
- **标注**：划线、笔记、书签；笔记按书导出为 Markdown，也可以把划线做成书摘卡片分享或保存。
- **翻译**：选区翻译和段落双语对照，可用 Google、DeepL、Microsoft 或 AI 翻译。
- **听书**：支持系统 TTS、离线神经网络语音（Kokoro、Piper，下载语音包后不联网）、Edge 和 OpenAI 兼容服务；可在通知栏和锁屏控制，息屏或退出阅读页后继续朗读（主页有迷你播放条），有定时关闭。
- **AI 阅读**：针对当前书对话、使用预设技能（包括不剧透的「前情提要」，隔几天再打开书时会主动提示），用 RAG 检索整本书并给出引用位置。支持 OpenAI 兼容服务、Anthropic 和 Gemini，需要自备 API Key。
- **同步**：通过 WebDAV 或 S3 兼容存储在多台设备间同步书籍、进度和标注。
- **阅读统计**：统计阅读和听书时长、连续阅读天数，有每日柱状图、年度热力图和按书排行；可以设每日阅读时长和每年读完本数的目标，并查看年度报告。
- **桌面小组件**：继续阅读、今日阅读（含每日目标进度）、每日书摘。
- **外观**：深浅色模式、动态取色、6 种主题色、纯黑背景；界面支持简体中文和英文。

## 安装

在 [Releases](https://github.com/Waverly-W/zen-read/releases/latest) 下载 APK 安装，需要 Android 8.0 及以上的 64 位（arm64）手机。

## 隐私

书籍、标注和统计数据都只存在本机。只有在你配置并使用相关功能时，应用才会联网：

- 翻译、AI、在线听书：把对应文本发给你选择的服务商。
- 同步：只连接你自己填写的 WebDAV 或 S3 地址。
- 下载字体、离线语音包：从官方来源下载（语音包来自 sherpa-onnx 的 GitHub 发布页）。
- Wi-Fi 传书：只在传书页面打开时，在本机所在的局域网（Wi-Fi 或以太网）上开一个网页供同网络的电脑上传书籍，地址里带随机口令，不经过外网。
- 检查更新：每天首次打开时，以及你在「设置 → 关于」里手动检查时，向 GitHub 查询本项目的最新版本，不发送任何个人数据。

API Key 和密码用 Android Keystore 加密保存。应用不含统计或广告 SDK。

## 从源码构建

需要 JDK 17 及以上、Android SDK Platform 37.2 和 Build-Tools 37。

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug        # 调试版
./gradlew test lintDebug            # 单元测试和 lint
```

模块划分、阅读引擎的注意事项和各功能的设计记录在 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 来源与许可

Zen Read 是 [Modu Reader](https://github.com/sobranie2406/modureader) 的 Android 原生重写版。Modu Reader 源自 [Anx Reader](https://github.com/anxcye/anx-reader) 和 [ReadAny](https://github.com/codedogQBY/ReadAny)。感谢这些项目的作者和贡献者。本项目与上游项目没有隶属关系。

本项目以 [GPL-3.0-or-later](LICENSE) 发布。第三方组件的版权和许可见 [NOTICE](NOTICE)、[UPSTREAM.md](UPSTREAM.md) 和 [LICENSES/](LICENSES)，应用内也可以在「设置 → 关于 → 开源许可」查看。
