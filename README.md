<h1 align="center">Zen Read</h1>

<p align="center">
  安静、好用的 Android 原生电子书、漫画与 RSS 阅读器。<br>
  A calm, Android-native reader for e-books, comics and RSS feeds.
</p>

<p align="center">
  <a href="https://github.com/Waverly-W/zen-read/releases/latest">下载 APK</a> ·
  <a href="ARCHITECTURE.md">架构说明</a> ·
  <a href="LICENSE">GPL-3.0-or-later</a>
</p>

<p align="center"><img src="docs/screenshots.png" alt="书架、阅读页、阅读统计和外观设置的截图"></p>

Zen Read 用 Kotlin、Jetpack Compose 和 Material 3 Expressive 编写，只做 Android。书籍、标注和统计都保存在本机。同步、翻译、AI 等联网功能需要你自己配置服务才会启用，应用里没有账号、广告或统计 SDK。

## 功能

### 阅读

- **格式**：EPUB、MOBI、AZW3、FB2、PDF、TXT、CBZ，以及 CBR、CB7、CBT。
  - TXT 导入时自动识别编码并按章节拆分。
  - CBR、CB7、CBT 在导入时转成 CBZ。
  - 电子书用 [foliate-js](https://github.com/johnfactotum/foliate-js) 渲染。
- **排版**：
  - 可以调字体、字号、行距、段间距、首行缩进、页边距、翻页方式和翻页速度。
  - 有多种页面主题。
  - 可以下载中文字体，也可以导入自己的字体。
- **阅读工具**：
  - 繁简转换。
  - 横屏或平板上自动分两栏显示。
  - 书内全文搜索，跳转后可以一键回到原来的位置。
  - 点图片可以看大图：缩放、滑动浏览全书图片，也可以保存。
  - 音量键翻页，屏幕常亮时长可调。
  - 可以显示本章、全书的剩余阅读时间或页数（按你自己的阅读速度估算），也可以在页脚显示时钟和电量。
  - 专注模式：滚动阅读或听书时，当前段落以外的文字变淡。
- **标注**：
  - 划线、笔记、书签。
  - 划线和笔记可以加标签，高亮颜色可以起名字（比如黄色是“金句”）。
  - 笔记页可以跨书搜索，按书、颜色、标签、有无笔记筛选。
  - 笔记可以按书导出为 Markdown，导出时带上标签。
  - 划线可以做成书摘卡片分享或保存。
- **每日回顾**：
  - 每天挑几条旧划线回顾，可以标记多出现、少出现或不再出现，也可以朗读出来。
  - 可以按标签、颜色或书做主题回顾。

### 漫画

- CBZ 用原生阅读器打开，有四种阅读方式：左到右、右到左、上下翻页、条漫。
- 根据 ComicInfo.xml 和页面尺寸自动选择阅读方式，也可以为每本书单独设置。
- 双击放大，超大页面分块解码。
- 横屏时自动双页并排：封面和跨页大图单独显示；配对对不上时，可以整体错开一页。
- 点按区域有多种方案可选。条漫的阅读位置精确到页内。
- 能正确识别 GBK 编码的文件名，按“第 2 话在第 10 话之前”的自然顺序排页。
- PDF 漫画也可以用漫画阅读器打开，每本书记住自己的选择，两种阅读器的进度和书签通用。

### 订阅

- **订阅源**：
  - 支持 RSS、Atom、JSON Feed。粘贴网站地址会自动找到订阅源。
  - 支持 OPML 导入和导出。填好自己的 RSSHub 实例后，也可以输入 RSSHub 路由。
  - 订阅源可以放进文件夹。出错的源集中显示，可以重试或退订。
- **读文章**：
  - 文章上下滚动阅读，用报纸式版面：站点名、标题、作者分层显示。字号、行距、字体和书分开设置。
  - 只给摘要的订阅源，点开文章时会先抓取全文。
  - 阅读页可以切换上一篇、下一篇。
- **收进书架**：
  - 点开文章只是预览。收进书架以后，就可以像书一样划线、写笔记、听书、问 AI，也会出现在每日回顾里。
  - 在浏览器、微信等应用里把网址分享给 Zen Read，会提取正文存进书架。
- **刷新与清理**：后台定时刷新，可以只在 Wi-Fi 下刷新。已读和未读的旧文章按设定的天数自动清理，收进书架的文章不受影响。

### 听书

- **语音来源**：
  - 系统 TTS。
  - 离线神经网络语音：Kokoro、Piper，下载语音包后不需要联网。
  - Edge。
  - OpenAI 兼容的语音服务。
- **播放**：
  - 可以在通知栏和锁屏上控制播放。
  - 息屏或离开阅读页后继续朗读，主页上有迷你播放条。
  - 支持定时关闭。

### 翻译与 AI

- **翻译**：选中文字翻译，或者整页显示双语对照。可以用 Google、DeepL、Microsoft 或 AI 翻译。
- **AI 阅读**：
  - 围绕当前这本书提问。
  - 预设技能，比如不剧透的“前情提要”：隔几天再打开这本书时会主动提示。
  - 在整本书里检索相关内容（RAG），回答里附带原文出处。
  - 查一查：选中词语后，给出它在这里的意思、到目前为止的人物或术语说明，以及之前出现过的位置。另有人物与术语表。只用读到的位置之前的内容，不剧透。
  - 和我的划线对话：就所有书里的划线和笔记提问，回答附带出处，点一下跳到原文。
  - 支持 OpenAI 兼容服务、Anthropic 和 Gemini，需要自备 API Key。对话模型和向量模型可以选不同的服务商。
- **书友圈**：
  - 像网文的段评：剧情关键处和金句处，段落末尾会冒出评论气泡，点开是一群虚拟书友的评论。
  - 评论只依据读到的位置之前的内容，不剧透。
  - 内置 200 个马甲，昵称、性格、口头禅都可以改，也可以停用或添加自己的。
  - 按书开启，每天的条数可以调，某一章不满意可以重新生成。评论由你配置的 AI 服务生成，界面上标有「AI」。

### 书库与数据

- **书架**：
  - 可以按书名或作者搜索和排序，可以用文件夹一层层整理，封面网格和列表视图可以切换。
  - 最近在读的书显示在书架最上方。书架可以按「全部 / 书 / 文章」筛选。
  - 书可以设为私密，私密书架要先通过锁屏验证才能打开。
  - 每本书有详情页，显示阅读时长、读完日期等，可以修改书名和作者。
- **Wi-Fi 传书**：在同一局域网里，用电脑浏览器把书传到手机。
- **同步**：通过你自己的 WebDAV 或 S3 兼容存储，在多台设备之间同步书籍、阅读进度、标注、书架文件夹、订阅列表和书友圈评论。
- **阅读统计**：
  - 阅读和听书时长、连续阅读天数。
  - 每日柱状图、年度热力图和按书排行。
  - 可以设定阅读目标，查看年度报告。
- **桌面小组件**：继续阅读、今日阅读（含当日目标进度）、每日书摘。
- **外观**：
  - 深色和浅色模式、动态取色、6 种主题色、纯黑与 AMOLED 深色样式。
  - 界面语言有简体中文和英文。

## 安装

[下载最新版 APK](https://dl.magcraft.cn/latest/zen-read.apk)（国内 CDN），也可以在 [Releases](https://github.com/Waverly-W/zen-read/releases/latest) 下载。手机需要 Android 8.0 及以上的 64 位（arm64）系统。已安装的应用会自动提示更新。

电脑上可以用命令行版 [`zenread`](cli/README.md) 通过 WebDAV 同步书架和阅读进度，并在终端里看书（`npm install -g zenread`，需要 Node.js 22+）。

## 隐私

数据只保存在本机。只有当你配置并使用下面这些功能时，应用才会联网：

| 功能 | 连接谁、发送什么 |
|---|---|
| 翻译、AI、在线听书 | 把相关文本发给你选择的服务商 |
| 订阅、分享网址存文章 | 直接连接订阅源和文章所在的网站，下载订阅内容、网页正文和图片；填了 RSSHub 实例时也会连接它 |
| 同步 | 只连接你填写的 WebDAV 或 S3 地址 |
| 下载字体、离线语音包 | 从官方来源下载，语音包来自 sherpa-onnx 的 GitHub 发布页 |
| Wi-Fi 传书 | 只在传书页面打开时，在局域网内开一个带随机口令的网页，不经过外网 |
| 检查更新 | 每天第一次打开应用时，或者你手动检查时，向下载服务器 dl.magcraft.cn 查询最新版本，查不到时改问 GitHub，不发送个人数据 |

API Key 和密码用 Android Keystore 加密后保存。

## 从源码构建

需要 JDK 17 及以上、Android SDK Platform 37.2 和 Build-Tools 37。

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
```

```bash
./gradlew :app:assembleDebug
```

```bash
./gradlew test lintDebug
```

第一条命令指定 SDK 位置。第二条构建调试版，调试版额外包含 x86_64，可以直接在模拟器上运行。第三条运行单元测试和 lint。

构建 release 包：

1. 在仓库根目录新建 `key.properties`，填入 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`。这个文件不进 git；没有它，构建出的包不签名。
2. 运行 `./gradlew :app:assembleRelease`。

release 包默认只包含 arm64。要在模拟器上测试 release 包，加上 `-Pzenread.extraAbis=x86_64`。

### 发布

在 GitHub 发布 release 并附上签名好的 APK 后，[`publish-oss.yml`](.github/workflows/publish-oss.yml) 会自动把它上传到阿里云 OSS，并刷新 `dl.magcraft.cn` 的 CDN 缓存。落地页和 README 里的下载链接 `latest/zen-read.apk` 始终指向最新版本，旧版本保留在 `releases/<tag>/` 下。鉴权使用 GitHub OIDC，仓库里不存放任何密钥。`dl.magcraft.cn` 的证书由 [`renew-download-cert.yml`](.github/workflows/renew-download-cert.yml) 每周检查一次，到期前 30 天自动续期。

落地页 `website/` 有改动推送到 main 时，[`deploy-site.yml`](.github/workflows/deploy-site.yml) 会自动部署到 zenread.magcraft.cn。CI 只能调用服务器上一条预先登记、不带参数的固定部署命令（[`deploy-site.sh`](.github/scripts/deploy-site.sh)），不能在服务器上执行其他命令。

### 项目结构

```
app            Activity、导航、Hilt 入口
core/          数据模型、Room 数据库、DataStore、网络、设计系统
reader/engine  foliate-js 资源、WebView 宿主和 JS 桥
reader/comic   原生漫画引擎：页源、页序、位置、解码和页面组件
data/          书库导入、同步、AI 与 RAG、听书、翻译、字体、统计
feature/       书架、阅读页、笔记、统计、设置、小组件等界面
```

各模块的职责、阅读引擎的注意事项和各功能的设计决策写在 [ARCHITECTURE.md](ARCHITECTURE.md)，漫画阅读器的设计见 [docs/comic-reader.md](docs/comic-reader.md)。

## 产品落地页

`website/` 是一个独立的静态落地页，配色沿用应用的 Material 3 色系，不需要安装前端依赖。页面里的截图来自 `docs/screenshots.png`，下载按钮指向 GitHub Releases。本地预览：

```bash
python3 -m http.server 4173 --directory website
```

然后打开 `http://localhost:4173`。发布时把 `website/` 目录作为静态站点的根目录即可，不影响 Android 构建。

## 来源与许可

Zen Read 是 [Modu Reader](https://github.com/sobranie2406/modureader) 的 Android 原生重写版。Modu Reader 源自 [Anx Reader](https://github.com/anxcye/anx-reader) 和 [ReadAny](https://github.com/codedogQBY/ReadAny)。感谢这些项目的作者和贡献者。本项目与上游项目没有隶属关系。

本项目以 [GPL-3.0-or-later](LICENSE) 发布。第三方组件的版权和许可见 [NOTICE](NOTICE)、[UPSTREAM.md](UPSTREAM.md) 和 [LICENSES/](LICENSES)，应用内也可以在“设置 → 关于 → 开源许可”中查看。
