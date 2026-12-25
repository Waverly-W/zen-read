# 订阅（RSS）与网页文章

借鉴 Readwise Reader 的 Feed / Library 两区模型：订阅的文章先在「订阅」里过一遍，想留下的「收进书架」，变成一本普通的书。写于 2026-12-07，基于 `native` 分支 0.14.0。

**状态：** 2026-12-07 起在 `feeds` 分支实现。正文是设计；实现时与设计不同、或设计没写到的地方记在 §16。§13 是仍待验证的点。

## 1. 结论

- **文章就是书。** 网页正文转换成单章 EPUB，交给 foliate-js 打开。划线、笔记、书摘卡片、听书、翻译、AI 对话与 RAG、每日回顾、阅读统计、同步、命令行阅读全部现成可用，不另写阅读层。和 TXT 导入（ARCHITECTURE §20）同一个思路。
- **抓取在本机。** 应用没有服务端；订阅的刷新、解析、正文提取都在手机上用 WorkManager 做。
- **订阅列表走现有同步。** 作为 `SyncExtension`（ARCHITECTURE §5.6）的新记录种类进同一个日志，不改 `data:sync`。
- **先做「分享网址存进书架」，再做订阅。** 前者把「提取正文 → 生成 EPUB → 入库」这条链路跑通，订阅只是在它前面加了「发现新文章」。

## 2. 借鉴什么、不借鉴什么

调研对象：Readwise Reader（官方文档与 changelog，截至 2026-11），以及 Read You、Feeder、Capy Reader、Twine、Flym、NetNewsWire 等开源阅读器。

**借鉴 Readwise：**

| 做法 | 本项目怎么落 |
|---|---|
| Feed 与 Library 分开：Feed 噪音大，只有「已看 / 未看」；想留下的由读者主动移进 Library | 「订阅」页只有未读 / 已读；「收进书架」后才是书（§6） |
| 保存文章时检测网站有没有 RSS，旁边给一个订阅按钮 | 分享网址入库后，若页面有 `<link rel="alternate">`，在文章信息里给「订阅此网站」（§4） |
| 每个订阅源可以单独要求抓全文（Reader 叫 "Report partial feed content"） | 订阅源设置里的「抓取全文」开关，并在检测到摘要过短时提示打开（§5.3） |
| 批量清理：标记全部已看、标记以上已看、滑动分拣 | 列表的「标记以上已读」、左右滑动、顶栏「全部已读」（§9） |
| OPML 导入导出，RSS / Atom / JSON Feed 三种格式 | 同（§5.2、§9） |

**不照搬，或要避开：**

- **Feed 不能全文搜索。** Readwise 的 Feed 文档不进索引，只能搜标题。这里订阅文章的正文进 FTS（§7）。
- **未读无限堆积。** Readwise 只有「每个源超过 1000 条未读时删最旧的」，没有按时间清理，用户普遍抱怨。这里默认清理已读和过期的未读（§5.4）。
- **按 URL 去重但不规范化。** Readwise 把带 `utm_source=rss` 的地址当成新文章。这里去重前先规范化 URL（§6.3）。
- **保存后不能重新解析。** Readwise 想重新解析只能删掉重存，划线随之丢失。这里同样不自动重新解析（书的内容一变，CFI 就对不上），但这是 EPUB 的固有约束，在 §13 记为已知限制。
- **Ghostreader 默认不处理 Feed。** 这里的 AI 摘要也默认关闭，按源开启，因为用的是读者自己的 API key（§10）。

## 3. 模块

| 模块 | 内容 |
|---|---|
| `data:feeds` | 订阅源和文章的数据库 `feeds.db`、feed 解析与自动发现（纯 Kotlin，基于 jsoup）、刷新 Worker、正文提取 `ArticleExtractor`（离屏 WebView + Readability.js）、文章转 EPUB `ArticleEpub`（纯 Kotlin）、保存到书架 `ArticleSaver`、同步扩展 `FeedsSync` |
| `feature:feeds` | 「订阅」标签页、订阅源管理、添加订阅、OPML 导入导出、文章预览阅读的入口、分享网址的接收页 |

依赖方向照旧：`feature:feeds → data:feeds → core`。`data:feeds` 还依赖：

- `data:library`：保存文章走 `BookImporter`（查重、foliate-js 读元数据、封面、写库），以及 TXT 导入已有的 `EpubZipWriter`。
- `reader:engine`：离屏 WebView 跑 Readability.js，与 `data:ai` 的 `BookTextExtractor` 用同一个 `ReaderWebViewFactory`。
- `data:sync`：只用 `SyncExtension` 接口，和 `data:ai` 的书友圈一样。

改到的共享文件（预计都只追加）：

- `settings.gradle.kts`：两行 include。
- `app`：`HomeTab` 加 `FEEDS`（第五个标签，Material 导航栏上限正好是 5）；导航入口加订阅相关的 key；`AndroidManifest.xml` 加接收 `ACTION_SEND`（`text/plain`）的 intent-filter。
- `core:database`：主库 v10 → v11，新增 `articles` 表（§6.2）；`BookDao` 加按「是不是文章」筛选的查询。
- `feature:library`：书架顶部加「全部 / 书 / 文章」筛选。
- `feature:reader`：预览模式（§8）。
- `gradle/libs.versions.toml`：新增 jsoup（MIT）。Readability.js（Apache-2.0）放进 assets，在 `LICENSES/` 和「开源许可」里登记。

## 4. 订阅

### 4.1 添加订阅

用户可以输入网址、feed 地址，或者 RSSHub 路由。自动发现按顺序尝试，任一步找到就停（参考 Capy Reader 的 `feedfinder`）：

1. 地址本身就是 feed：响应是 XML，根元素为 `rss` / `feed` / `rdf:RDF`；或者是 JSON，带 `"version": "https://jsonfeed.org/…"`。
2. HTML 的 `<head>` 里有 `<link rel="alternate">`，`type` 为 `application/rss+xml`、`application/atom+xml` 或 `application/feed+json`。
3. 已知站点规则：例如 YouTube 频道页转成 `feeds/videos.xml?channel_id=…`。规则表放在代码里，只收少量常见站点。
4. 猜常见路径：`/feed`、`/rss`、`/rss.xml`、`/atom.xml`、`/index.xml`、`/feed.xml`。

找到多个候选时列出来让读者选，显示标题和最近一篇文章的标题。

### 4.2 RSSHub

国内很多站点没有 RSS，只能靠 RSSHub 生成。设置里加一项「RSSHub 实例地址」（默认空）：

- 填了之后，添加订阅时可以直接输入路由，如 `/bilibili/user/video/2267573`，自动拼成完整地址。
- 订阅源存的是完整地址，换实例时批量替换前缀。
- 不内置公共实例 rsshub.app：它有限流，而且全体用户的请求会集中打到一个实例上。
- **不拷 RSSHub 的代码。** RSSHub 是 AGPL-3.0，只当外部服务调用。

公众号目前没有稳定方案：wewe-rss 已于 2026-05 归档，RSSHub 的公众号路由标了反爬。这里不承诺，只保证「从微信分享单篇文章进来」能用（§6.1）。

### 4.3 文件夹

一个订阅源可以属于多个文件夹，参考 Twine 和 Capy。Read You 的「一个源只属于一个分组」不够用：同一个博客常常既是「技术」也是「每日必读」。

## 5. 刷新

### 5.1 调度

- WorkManager 周期任务 `FeedRefreshWorker`，要求联网。间隔可选 1、3、6、12 小时，默认 3 小时；另有「仅 Wi-Fi」开关。
- 下拉时立即刷新全部订阅源。
- 打开订阅页时只刷新「过期」的源：距上次拉取超过后台刷新间隔（默认 3 小时）的，以及正在出错的（出错满 7 天的仍按一天一次）。后台任务刚刷过，或刚才打开过，再进来就不联网。离线时打开会把各源记成出错，所以联网后再进来照样会重试。（2026-12-10 起；之前每次打开都全部拉一遍。）
- 同时刷新的源最多 4 个；同一主机串行，以免被限流。
- 和 `SyncScheduler` 一样通过 Hilt EntryPoint 取依赖，不改应用的 WorkerFactory。

### 5.2 解析

- **基础代码：** 改写 Capy Reader 的 `:rssparser`（GPL-3.0，纯 Kotlin，基于 jsoup 的 XML 解析器）。支持 RSS 2.0 / 0.9x、Atom、RDF、JSON Feed，以及 Media RSS 的缩略图和 enclosure。
- **为什么不用 Android 的 DOM 解析器：** RSS 0.91 带 `<!DOCTYPE`，而 Android 的 DOM 解析器对 DTD 的处理有坑（见 ARCHITECTURE §4 关于 `SafeXml` 的记录）。jsoup 的 XML 模式不解析 DTD，也不加载外部实体。另外，纯 JVM 代码可以直接写单元测试。
- **编码：** 依次看 HTTP 头的 charset、XML 声明里的 `encoding`，都没有就按 UTF-8。GBK 源大多会在 XML 声明里写明。仍然乱码的，以后再加编码探测。
- **条目 id：** 优先用 `guid` / Atom 的 `id`，没有就用规范化后的链接，再没有就用「标题 + 发布时间」的哈希。
- **日期：** 解析失败的用抓取时间。比当前时间晚超过 1 天的，按抓取时间处理。Readwise 2026-09 修过一个 bug：feed 里出现未来日期的条目后，整个 feed 卡住不再更新。

### 5.3 增量与容错

- **条件请求：** `feeds` 表存 `etag` 和 `last_modified`，请求时带上 `If-None-Match` / `If-Modified-Since`。304 直接跳过。
- **缓存头：** 不信任服务器给的长缓存头。Readwise 2026-10 发现有源给一个月甚至一年的缓存期，照单全收导致几周不更新。这里只用条件请求，不用 OkHttp 的 HTTP 缓存。
- **限流：** 429 / 503 按 `Retry-After` 暂停该主机，没有就指数退避；沿用 `data:sync` 的做法。
- **出错：** 连续失败的源记下最后一次错误和次数，在订阅源列表上标出来；连续失败 7 天后降为每天只试一次。
- **只有摘要的源：** 判据为最近 10 篇的正文中位数不到 500 字。满足时，在订阅源设置里提示「这个源只有摘要，要抓取全文吗」。打开「抓取全文」后，新文章在刷新时排队提取正文（§7），只在 Wi-Fi 下进行。

### 5.4 清理

`FeedCleanupWorker` 每天一次：

- 已读超过 30 天的文章删除；
- 未读超过 90 天的文章删除；
- 每个源最多保留 500 篇，超出的删最旧的。

天数在设置里可改。已收进书架的文章不受影响：书在主库，`feeds.db` 里那一条只是记一下 `saved_book_id`。

## 6. 收进书架

### 6.1 入口

- **订阅文章：** 列表上的「收进书架」按钮，或者在预览阅读里点同名按钮、划线、写笔记（§8）。
- **分享网址：** 从浏览器、微信等应用分享网址到 Zen Read。处理方式：
  1. 取出分享文本里的第一个 http(s) 地址；
  2. 抓取网页，提取正文，生成 EPUB；
  3. 入库，用 Snackbar 提示「已收进书架」，并给出「打开」按钮。

  分享入口不打开应用主界面，用一个半透明的 Activity 显示进度。

### 6.2 数据

主库 v11 新增一张表：

| 表 | 列 |
|---|---|
| `articles` | `book_id` 主键（外键到 `books`，级联删除）、`url`（规范化后的地址，唯一索引）、`site_name`、`feed_url`（来自订阅时才有）、`published_at`、`saved_at`、`updated_at` |

`books` 表不改。文章对 `Book` 模型来说就是 `format = EPUB` 的普通书。书架通过 `LEFT JOIN articles` 区分书和文章。

放在主库而不是 `feeds.db`，有两个原因：

1. 它要和 `books` 做外键和联表查询；
2. 分享网址存下的文章与订阅无关。

### 6.3 URL 规范化与去重

规范化规则：

- scheme 和 host 转成小写，去掉默认端口和 fragment；
- 去掉 `utm_*`、`spm`、`from`、`isappinstalled`、`scene`、`share_token` 这类跟踪参数；
- 剩下的参数按键名排序；
- 微信文章（`mp.weixin.qq.com/s`）只保留 `__biz`、`mid`、`idx`、`sn` 四个参数，或者 `/s/<id>` 形式的路径。

保存前先按规范化 URL 查 `articles`，已存在就直接打开那本书，不重复入库。

书的全局 id 仍是 EPUB 文件的 SHA-256。同一篇文章在两台设备上分别保存，网页内容或图片可能变了，会得到两本不同的书。同步后 `articles.url` 的唯一索引会冲突，应用时保留先保存的那本，另一本写墓碑（与 ARCHITECTURE §5.3 标注去重同一思路）。

### 6.4 生成 EPUB

`ArticleEpub`，纯 Kotlin，有 JVM 单元测试。输入是正文提取的结果（§7）：标题、作者、站点、发布时间、原文 URL、清洗后的 HTML。

- **结构：** 与 TXT 导入相同（`EpubZipWriter`），只有一个 XHTML 章节。章节开头是标题、作者 · 站点 · 日期，以及「原文链接」。`dc:source` 写原文 URL，`dc:publisher` 写站点名。
- **清洗：** 用 jsoup 的 `Safelist` 只保留正文标签（段落、标题、列表、引用、`pre` / `code`、表格、图片、`figure` / `figcaption`、链接），去掉所有 `style`、`class`、事件属性和 `<script>`。相对链接转成绝对链接。
- **图片：** 下载后打包进 EPUB，这样能离线阅读，书在同步后也完整。
  - 单张超过 1600 px 的缩小，重新编码为 JPEG（质量 85）；GIF 和 SVG 原样保留。
  - 单张超过 5 MB 或下载失败的，换成一个指向原图的链接。
  - 整篇最多 60 张，超出的同样处理。
- **可重现：** zip 条目和时间固定（沿用 §20 的规则），`dc:identifier` 由规范化 URL 生成。所以同一份正文和图片两次生成的文件逐字节相同。
- **封面：** 取文章的 `og:image`，或者正文第一张图；都没有就不生成，书架会显示文字封面。

### 6.5 书架

- 顶部加「全部 / 书 / 文章」筛选，默认「全部」。筛选状态记在偏好里。
- 文章卡片显示站点名，而不是作者（作者常常为空）。
- 「最近在读」、桌面小组件、阅读统计都把文章当书处理，不另做区分。以后觉得吵，再加「统计不计文章」的开关。

## 7. 正文提取

`ArticleExtractor`：在离屏 WebView 里加载网页 HTML，注入 Mozilla Readability.js，取 `Readability.parse()` 的结果（`title`、`byline`、`content`、`excerpt`、`siteName`、`publishedTime`）。

**为什么不用 Readability4J：** Feeder 和 Read You 都在用 Readability4J，但它 2021 年后就没更新了。Readability.js 一直由 Mozilla 维护，就是 Firefox 阅读模式用的那份代码。这条路还有两个好处：

- 本项目已经有离屏 WebView 的做法（`BookTextExtractor`）；
- 命令行版已经有 jsdom，以后 CLI 要做「存网页」时可以用同一份 JS，和 foliate-js 的复用方式一样（ARCHITECTURE §33）。

**实现：**

- 用 OkHttp 抓网页，User-Agent 用移动版 Chrome 的字符串，这样微信文章才能拿到正文。
- 交给 WebView 之前，先用 jsoup 删掉网页里的 `<script>`、`<iframe>` 和事件属性，再以 `loadDataWithBaseURL(url, html, …)` 加载，并打开 `blockNetworkLoads`。这样网页自己的代码不会运行，也不会再发任何请求；Readability 只需要 DOM。WebView 的 JS 仍然开着，因为要运行注入的 Readability.js。
- Readability.js 不改，它读错的页面在交给它之前用 jsoup 调整（`ReadabilityPrep`，2026-12-08 起）：
  - 压平单子元素的 `<div>` / `<section>` 包装链（里层自己还包含块级元素才压，类名和 id 合并保留）。BBC News 每几段正文外面套四层 div，段落分数传不到这些块的共同父元素，Readability 只留下其中一块，文章从中间开始、只剩三分之一。压平后这些块成了同级，能被一起选中。只包着行内内容的小块（广告位的 "Advertisement"）不压，免得被当成正文带进来。
  - 删掉只给读屏器看的文字（类名含 `visually-hidden`、`sr-only`、`screen-reader-text`）。它们靠外部 CSS 隐藏，离屏 WebView 不加载 CSS，就会出现在正文里，例如 BBC 的 "Image caption, "、"Image source, " 和连在作者名前的 "By"。
  - 用 BBC 10 篇和其它 17 个站点约 30 篇文章对比过：BBC 有 4 篇从缺一大半变成完整，其余站点基本不变（Verge 多出一段作者简介，少数派少了页眉的重复标题）。
- 每次提取用完就销毁 WebView，单次超时 20 秒。
- 刷新任务里需要提取时，在 Worker 里切到主线程创建 WebView，和 RAG 索引任务的做法一样。

**什么时候提取：**

| 场景 | 是否提取 |
|---|---|
| feed 自带完整正文 | 不提取，直接清洗 feed 里的 HTML |
| 订阅源开了「抓取全文」 | 刷新时排队提取，只在 Wi-Fi 下 |
| 读者打开一篇只有摘要的文章 | 当场提取，提取前先显示摘要 |
| 收进书架 / 分享网址 | 一定提取。feed 自带正文时，两者都试，用较长的那份 |

提取失败时：订阅文章退回 feed 自带的内容；分享网址则提示失败，并提供「用浏览器打开」。

**全文检索：** 订阅文章的正文去掉标签后写入 `feeds.db` 的 FTS5 表。中文写成「单字 + 二元组」，与 ARCHITECTURE §6 的 RAG 索引相同；同样需要 `BundledSQLiteDriver`。

## 8. 预览阅读

点开一篇订阅文章时，它还不是书。做法：

1. 用 §6.4 的规则生成 EPUB。预览时不下载图片，图片保持远程地址，所以几乎是即时的。生成结果放在 `cacheDir/feeds/<itemId>.epub`。
2. 阅读页增加一种来源：`ReaderKey` 加一个可选字段 `articleItemId`，此时 `bookId` 为 0。`ReaderViewModel` 按来源加载：
   - 书：照旧；
   - 预览：文件来自缓存，不读写进度，不计阅读时长，不加载标注。
3. 预览页顶栏有「收进书架」按钮。在预览里划线、写笔记或加书签时，先自动收进书架，再把这个操作应用到新书上。

收进书架的过程：

1. 重新生成 EPUB，这次下载图片；
2. 经 `BookImporter` 入库；
3. 用 `ReaderKey(newBookId, cfi = 当前位置)` 替换当前导航项。

两次生成的正文一样，所以 CFI 不变，读者感觉不到切换。只有图片从远程变成了本地。

打开预览即标为已读，与 Readwise 一致。

### 8.1 上一篇 / 下一篇

从「订阅」列表打开的文章（预览或已收进书架的书），阅读页底部工具栏两端有「上一篇」「下一篇」，按列表顺序切换，用法和翻章一样：

- 顺序取点开那一刻列表上显示的内容（当前筛选，或搜索结果），之后不随列表刷新变化。所以在「未读」里读完一篇，它虽然离开了未读列表，「上一篇」仍能回到它。
- 切换等同在列表里点那一篇：已收进书架就打开书，否则预览；只有摘要的先抓全文；打开后标为已读。抓取期间工具栏上方显示「正在打开…」，按钮暂时不可点。
- 新文章替换当前导航项，返回键直接回列表，不会一篇篇退回去。
- 没有网址、打不开的条目跳过，连续最多 5 篇；那个方向都打不开时提示「这篇文章打不开。」。
- 列表两端对应的按钮置灰。从书架、搜索或别处打开的书，以及进程被杀后恢复的阅读页，不显示这两个按钮。

## 9. 界面

- **「订阅」标签页**
  - 顶部：「未读 / 已读」分段按钮，加上文件夹和订阅源的筛选 chip。
  - 在「未读」里，「全部」、文件夹和选中的订阅源 chip 后面显示未读数（超过 999 显示 999+）；「已读」里不显示，免得和列表对不上。
  - 底部「订阅」标签：上次看过列表之后又来了未读文章时显示一个小圆点，打开「订阅」就消失。只用圆点、不显示数字：积压的未读不是欠账，常年挂着「99+」只会催人，总数在页内的 chip 上。
  - 列表项：订阅源图标、源名称 · 时间、标题、两行摘要、缩略图。左滑标为已读，右滑收进书架；滑到松手就会生效的位置时震动一下，图标放大。读完文章返回时停在原来的位置，只有切换筛选条件才回到顶部。
  - 菜单：长按「标记以上已读」「标为已读 / 未读」「收进书架」「退订“源名称”」（退订二次确认，结束后提示「已退订」）；顶栏「全部标为已读」。
  - 后台进度：刷新和「抓取全文」都不转圈。列表顶部浮出一个小胶囊，写「正在更新订阅 3/12」或「正在抓取全文 2/8」，带一条确定进度条，做完就收起；列表照常能滑、能点。下拉只是发起刷新，指示器松手即收回。进度来自 `FeedRefresher.refreshProgress` / `fullTextProgress`，「管理订阅」页同样显示。（2026-12-09 起。）
  - 空状态：「还没有订阅」，下面两个按钮：「添加订阅」「导入 OPML」。
- **订阅源管理**（顶栏进入）：按文件夹分组的列表，每个源显示未读数和出错状态。点进去可以改名、换文件夹、开关「抓取全文」，退订时二次确认。
  - 有出错的源时，列表顶部出现「全部 / 出错 n」筛选；点列表页的出错横幅进来直接停在「出错」。「出错」只列出错的源（按名称），上方两个按钮：「全部重试」立即刷新这些源；「全部退订」先确认（列出源名称）再一起退订。出错的源每行右侧有重试按钮，在「全部」里也有。重试结束提示「刷新成功，已恢复正常」或「n 个订阅源仍然出错」；因 `Retry-After` 暂停中的源不会被请求，算作仍然出错。（2026-12-09 起。）
- **添加订阅：** 一个输入框（网址 / feed 地址 / RSSHub 路由），以及发现结果的列表。
- **OPML：** 导入用 SAF 选择文件。保留文件里的 feed 名称；导入失败的地址跳过，并在结束时列出。导出包含文件夹，`&` 等字符要正确转义（Readwise 2026-11 修过这个 bug）。
- **设置 → 订阅：** 刷新间隔、仅 Wi-Fi、清理天数、RSSHub 实例地址、AI 摘要。

## 10. AI

- 收进书架的文章自动获得 RAG 索引、「和我的划线对话」、每日回顾。这些不需要额外的工作。
- **订阅文章的一句话摘要：** 按源开启，默认关闭。刷新后用 `ChatClient.complete` 生成，结果存在 `feed_items.ai_summary`。每天的调用次数设上限。
- **今日简报**（以后再做）：把当天未读的标题和摘要交给模型，归类成「值得读 / 可略过」。提示词框架参考「前情提要」（ARCHITECTURE §22）。

## 11. 同步

`FeedsSync` 实现 `SyncExtension`，`name = "feeds"`。

| 记录种类 | id | data | 说明 |
|---|---|---|---|
| `feed` | 规范化后 feed 地址的 SHA-256 | `{url, title, fullText, folders: [id…]}` | 订阅源；退订写墓碑 |
| `feedfolder` | uuid | `{name, order}` | 文件夹 |
| `article` | 书的 SHA-256 | `{url, siteName, feedUrl, publishedAt, savedAt}` | `articles` 表的元数据，书本身已经随书籍同步 |

合并规则按 ARCHITECTURE §5.3，最后写入者胜。`syncFiles` 不使用，因为订阅没有大文件。

**不同步的：** 订阅文章缓存、已读状态、AI 摘要。每台设备自己抓取，已读状态各自独立。Readwise 的已读是同步的，但本项目没有服务端，逐条同步已读会让日志迅速膨胀。以后如果需要，可以同步「每个源已读到的时间点」，每个源一条记录。

**命令行版：** 书架里的文章就是 EPUB，CLI 自然能列出和阅读，不用改。CLI 只写自己的记录（ARCHITECTURE §33），不会碰 `feed` 这些种类。

## 12. 分期

| 期 | 内容 | 完成标志 |
|---|---|---|
| 1 存网页 | 分享入口、`ArticleExtractor`、`ArticleEpub`、`articles` 表与主库迁移、书架筛选、`article` 记录同步 | 从微信和浏览器各分享一篇文章：能划线、听书、对整篇提问；换一台设备同步后还在 |
| 2 订阅 | `data:feeds` / `feature:feeds`、解析与自动发现、刷新与清理、OPML、预览阅读与收进书架 | 导入 200 个源的 OPML，一次刷新在真机上 1 分钟内完成；连续一周没有卡住的源 |
| 3 完善 | `feed` / `feedfolder` 同步、RSSHub 设置、订阅文章全文搜索、AI 摘要 | 两台设备的订阅列表一致；搜索能命中正文 |
| 4 可选 | Google Reader API 客户端（覆盖 FreshRSS、Miniflux、Inoreader、BazQux），可参考 Read You 的 `GoogleReaderAPI.kt` 或 Capy 的 `:readerclient` | — |

第 4 期会改变数据来源：接远程服务时，刷新和已读状态以服务端为准，本地只是缓存。到时 `feeds` 表要加 `account_id`。第 2 期建表时预留这一列，默认值是本地账号。

## 13. 待验证与已知限制

**动手前先验证：**

- 预览用的 `cacheDir` 里的 EPUB，能否经 `BookFileRegistry` 注册后被 foliate-js 打开。注册表本身只认 `File`，应当没问题，但要在真机上确认。
- `ReaderViewModel` 加入预览来源后，划线时「先入库、再替换导航项」的过渡：位置是否不跳，选区菜单的状态是否正确。
- `loadDataWithBaseURL` 加 `blockNetworkLoads` 之后，Readability.js 是否仍能正确处理懒加载图片（`data-src`）。Readability 本身会处理一部分，其余可能要在清洗时补上。
- 微信文章在移动 UA 下抓到的 HTML 能否被 Readability 正确提取。图片在 `data-src` 上，且有防盗链，下载时可能需要带 `Referer`。
- 在国产 ROM 上，WorkManager 周期任务被杀的情况。刷新长期失败时，需要在订阅页提示用户。

**已知限制：**

- 文章收进书架后不随网页更新。原文改了，书不会变。
- 同一篇文章在两台设备上分别保存，会得到两本书，同步后只保留一本（§6.3），另一本上的划线会丢失。
- 公众号订阅没有稳定方案（§4.2）。
- 付费墙、需要登录的网页拿不到全文。

## 14. 许可证

| 来源 | 许可 | 用法 |
|---|---|---|
| Capy Reader `:rssparser`、`:feedfinder` | GPL-3.0 | 拷贝后改写。文件头注明来源，`LICENSES/` 与 `NOTICE` 登记。上游写的是 GPLv3 原文，没有 "or later"，合并后整个项目实际只能按 GPLv3 分发 |
| Mozilla Readability.js | Apache-2.0 | 原样放进 assets，登记许可 |
| jsoup | MIT | Maven 依赖，登记许可 |
| RSSHub、FreshRSS | AGPL-3.0 | 只通过 HTTP 调用，不拷代码 |
| Read You、Feeder、Twine | GPL-3.0 | 只参考做法；需要拷贝时同 Capy |

## 15. 参考

- Readwise Reader 文档：https://docs.readwise.io/reader/llms.txt ，changelog：https://docs.readwise.io/changelog ，API：https://readwise.io/reader_api
- Capy Reader：https://github.com/jocmp/capyreader
- Read You：https://github.com/ReadYouApp/ReadYou
- Feeder：https://github.com/spacecowboy/Feeder
- Twine：https://github.com/msasikanth/twine
- NetNewsWire：https://github.com/Ranchero-Software/NetNewsWire
- Mozilla Readability：https://github.com/mozilla/readability
- RSSHub：https://github.com/DIYgod/RSSHub
- FreshRSS 移动端接入（Google Reader API 与 Fever API 的取舍）：https://freshrss.github.io/FreshRSS/en/users/06_Mobile_access.html

## 16. 实现记录

与上文设计不同、或设计没写到的地方。

### 16.1 模块与包

| 位置 | 内容 |
|---|---|
| `data:feeds` `parser/` `discovery/` `fetch/` `opml/` | 移植自 Capy Reader `:rssparser`、`:feedfinder`（提交 7639ad30），文件头注明原路径 |
| `data:feeds` `article/` | `UrlNormalizer`（全模块唯一的 §6.3 实现，订阅条目 id 也用它）、`ArticleHtml`、`ArticleEpub`、`OkHttpImageSource` |
| `data:feeds` `extract/` | `ArticleFetcher`、`HtmlSanitizer`、`ReadabilityPrep`、`ArticleExtractor`；Readability.js 0.6.0 原样放在 `assets/readability/` |
| `data:feeds` `save/` | `ArticleSaver`、`BackgroundArticleSaver`、`ResizingImageSource`、`ArticlePreviewPromoterImpl` |
| `data:feeds` `db/` `repo/` `work/` `settings/` `rsshub/` | `feeds.db`、`FeedRepository`、`FeedRefresher` 与两个 Worker、`FeedSettingsRepository`、RSSHub 路由 |
| `data:feeds` `sync/` | `ArticlesSync`（`article`）、`FeedsSync`（`feed`、`feedfolder`），两个独立的 `SyncExtension` |
| `feature:feeds` | `share/`（分享入口）及订阅页、管理、添加、设置 |
| `feature:reader` | `ReaderKey.preview`、`ArticlePreviewSupport.kt` |
| `core:model` | `ArticlePreview`、`ArticlePreviewPromoter`（阅读页只依赖接口，`@BindsOptionalOf`） |

### 16.2 解析与刷新

- `ParsedItem.publishedAt` 非空：缺失、解析失败或超前一天以上时已替换成抓取时间，另用 `publishedAtFromFeed` 标出。入库时若新值不是来自 feed，保留已有的 `published_at`。
- 编码判断顺序是 BOM → HTTP charset → XML 声明 → UTF-8；GB2312 / GBK 按 GB18030 解码。没有时区的日期按 UTC，国内源会偏 8 小时，仍在一天容差内。
- 自动发现只猜站点根目录下的路径，不试子路径。
- 限流：没有 `Retry-After` 时从 15 分钟开始翻倍，最长 1 天；同一主机后面的源本轮不再请求。
- 清理比 §5.4 多一条：最近一次解析里 feed 仍然列出的条目不删，否则下次刷新会当成未读加回来。
- 刷新不跟随 feed 的永久重定向。
- 「抓取全文」的正文提取不在刷新锁里，也不算进 `isRefreshing`：每篇要在离屏 WebView 里跑（最长 20 秒），一批 20 篇会让刷新一直显示进行中。刷新只负责下载和合并 feed；之后周期任务在同一个 Worker 里接着提取，下拉刷新、打开订阅页和 OPML 导入则在应用作用域里另起协程提取，批次之间串行。刷新进行中（包括后台周期任务）再下拉不会排队再刷一次。下拉刷新结束后提示新增篇数、失败的源数，或「没有新文章」。（2026-12-08 起。）
- `feeds.db` 用 `BundledSQLiteDriver`（FTS5）。Robolectric 自带的 SQLite 没有 FTS5，测试用 `sqlite-bundled-jvm`。

### 16.3 保存

- 选正文：feed 自带 HTML 的可见文字比 Readability 的结果长 10% 以上才用它。
- 标题后缀：只在后缀等于站点名时去掉。站点名依次取 Readability、`og:site_name`、feed 标题、域名主标签。
- 正文里重复的标题：章节开头已经有标题，正文在出现任何文字之前的第一个 h1–h3 若与标题相同（忽略大小写、空格和标点，’ 与 ' 视为相同）就删掉，不论嵌套多深。Readability 自己只在页面 `<title>` 和正文标题一致时才删，BBC Sport 这类两者不同的页面会留下一个重复标题；之前我们只看正文最外层的第一个元素，被 Readability 包的 `<div>` 挡住了。（2026-12-08 修正。）
- 文章 URL 取跳转后的最终地址；抓取前后各按 URL 查一次已存文章。
- 预览的 `ArticleContent` 存在 `cacheDir`，`promote` 时优先用它，保证保存的正文与预览一致、CFI 不变。缓存被系统清掉时会重新抓取，位置可能跳。
- 列表右滑、分享入口走 `save`，不复用预览缓存：预览可能只是 feed 的摘要，而这时还没有划线需要保住 CFI。只有抓取失败、又没有 feed 内容可退回时才用预览缓存。（2026-12-08 修正：之前点开过再右滑，书架里存的只有摘要。）
- 分享入口打开书沿用小组件的 intent 约定（`OPEN_FROM_WIDGET`、`TARGET=book`、`BOOK_ID`），常量是复制的。

### 16.4 预览阅读

预览里隐藏：朗读、AI 面板（含 RAG、前情提要）、AI 查词、书友圈、剩余时间估算——它们都按书 id 工作。保留：选区菜单、书签、复制、翻译、书内搜索、书摘卡片、目录、排版。划线、笔记、书签先转存；笔记触发的转存等编辑器关闭后才替换导航项。

「上一篇 / 下一篇」（§8.1，2026-12-08 起）：`core:model` 定义 `FeedArticleNavigator`，由 `feature:feeds` 的 `FeedReadingQueue`（单例）实现：`FeedsViewModel.open` 先 `remember` 当前列表的 id，`open` 复用 `ArticleOpener`。阅读器里 `FeedSequenceViewModel` 经 `Optional` 注入它，没有实现时不显示按钮。`ReaderKey.feedItemId` 记下条目 id，「收进书架」替换导航项时保留；切换时 `ZenReadApp` 把当前项替换成对应的书或预览。快照只在内存里，不持久化。

### 16.5 同步

- `article` 记录：本机还没有这本书时不应用，留在云端下次再试。同 URL 冲突保留 `savedAt` 较早的一本（相同比 hash），另一本删除并写书的墓碑。删书后它的 `article` 记录留在日志里，不写墓碑。
- `feed` 的同步 id 是地址的哈希，所以改 RSSHub 实例会让其他设备上的源先删后建。

### 16.6 书架

文章卡片只在作者为空时显示站点名（§6.5 原写「一律显示站点名」）。选了「书」或「文章」时，文件夹的数量和封面只算这一类，没有这一类的文件夹不显示。「添加到文件夹」对话框不区分书和文章。

### 16.7 界面

- 主页第五个标签「订阅」在书架和笔记之间。订阅源管理、源详情、添加订阅是三个导航键（`FeedManageKey`、`FeedDetailKey`、`AddFeedKey`），订阅设置挂在 `SettingsCategory.FEEDS`。
- 打开文章时，若条目内容不到 500 字且还没抽取过全文（`FeedStore.SUMMARY_ONLY_CHARS`，与「只有摘要」的判据相同），先抓网页提取正文，最多等 15 秒，列表项上显示进度；不看「抓取全文」开关，也不限 Wi-Fi，因为是读者主动打开的。提取结果写回 `feed_items`（`content_html`、FTS、`full_text_status = DONE`），所以预览、搜索和收进书架用的都是全文。抓取失败或超时就用 feed 自带的内容。网络错误不改状态，下次打开再试。（2026-12-08 起；之前打开时一律不联网，只有摘要的源点开只能看到摘要。）预览文件缺失或内容变了就重建。已收进书架的条目直接打开那本书，书被删了就清掉记录、退回预览。
- 列表滑动用 `SwipeToDismissBox`，状态按条目 id `remember`、不存档：可保存的状态会让 LazyColumn 把滑到一半离开屏幕的条目恢复成「已滑走」并再次触发。
- 在阅读页里收进书架后，`ArticlePreviewPromoterImpl` 回写 `feed_items.saved_book_id`。
- 未读数与圆点（2026-12-08 起）：chip 的数字由 `FeedsOverview` 从 `FeedSummary.unreadCount` 汇总，一个条目只属于一个源，所以文件夹按其中各源相加不会重复计数。圆点比较 `feed_items.fetched_at`（只在首次入库时写，之后刷新不改）和 DataStore 里的 `list_seen_at`（列表进入和离开屏幕时各写一次）：有 `fetched_at` 晚于它的未读条目，且当前不在「订阅」页，就显示。`list_seen_at` 不同步，每台设备各算各的。Material3 的导航项有标签时会清掉图标的无障碍语义，所以「有新文章」作为 `stateDescription` 挂在导航项上，而不是圆点上。

### 16.8 许可证

Capy Reader 和 Twine 是 GPL-3.0（没有 "or later"），移植后整个应用实际只能按 GPLv3 分发；`NOTICE` 已写明，「开源许可」页标为 GPL-3.0-only。README 和 ARCHITECTURE §9 的 GPL-3.0-or-later 表述待定。


## 17. 文章版式

文章不再沿用书的排版，而是用一套自己的版式：上下滚动，像报纸一样分出报头、标题、署名和正文。书的设置不受影响。

### 17.1 页面结构

`ArticleEpub` 生成的章节在正文前面写一个报头：

```html
<header class="article-header">
  <p class="kicker">站点名</p>
  <h1>标题</h1>
  <p class="byline"><span class="author">作者</span><span class="sep"> · </span><span class="date">日期</span></p>
  <p class="source"><a href="…">原文链接</a></p>
</header>
```

- 作者名先经过 `ArticleAuthors.clean` 去掉「作者：」「文 / 」「By 」一类前缀。`dc:creator` 也用清理后的名字。
- 旧版本保存的文章只有一行 `.byline`（作者 · 站点 · 日期），样式表对两种结构都适用。

### 17.2 样式

`reader/engine` 的 `ArticleStyle.CSS` 作为 foliate-js 的 customCSS 注入，`ReaderStyle.build(article = true)` 同时关闭两端对齐。引擎自己的规则大多带 `!important`，所以文章样式也带 `!important`，并且用更具体的选择器。

- 正文最宽 42em，居中；段落左对齐，不缩进。
- 站点名：无衬线小号字，大写，加字距，强调色。
- 标题：衬线粗体 1.9em。署名、原文链接和图注：无衬线小号字，降低不透明度，作者名加粗。
- 不论正文选什么字体，标题和小标题都是衬线，署名和图注都是无衬线。规则也覆盖到子元素，因为引擎的 `* { font-family }` 会直接命中 span。
- 引用块用强调色左边线。图片做成块级元素并加圆角。分隔线是居中的一小段短线。表格可以横向滚动。

### 17.3 设置

- `ArticleTypography`（core:model）定义文章自己的默认值：字号 110%、行距 1.8、段距 1.1、页边距 6、衬线字体。
- `apply` 把文章的字号、行距、段距、页边距、字体和字重叠加到书的设置上，并固定为滚动、单栏、无首行缩进。主题、屏幕常亮、音量键翻页、阅读辅助等仍然和书共用。
- `ReaderSettingsRepository.articleSettings` 和 `updateArticle` 读写 `article_*` 键。共用的选项写回书的设置。
- 阅读器在知道是不是文章之前不发出设置，避免先按分页排一次、再切换成滚动。订阅预览一律按文章处理。
- 「文字与排版」面板在文章里会显示一行说明，并隐藏首行缩进、翻页方式和分栏。字体选择器（feature:fonts `FontSettingRow(articles = true)`）这时读写文章的字体。删除字体时，书和文章两边的设置都会回退。
- 文章里的工具栏不显示目录和上/下一章按钮；从「订阅」列表打开时在同样的位置显示上一篇/下一篇（§8.1）。底栏显示站点名。
- 「设置 → 阅读」顶部有「书 / 文章」切换：排版和字体两部分按所选范围读写各自的设置，文章一侧隐藏首行缩进和翻页方式；简繁转换、分栏、翻页与屏幕、漫画这些共用或只对书有效的部分只在「书」一侧显示。

### 17.4 已知限制

- foliate 的滚动模式在内容上方另加一段等于上边距的留白。这是引擎的通用行为，书在滚动模式下也一样，所以没有为文章单独改。

## 18. 阅读统计

文章收进书架以后就是一本书，阅读时长本来就会计入统计。这一节补的是订阅里预览、还没收进书架的文章。

- **怎么记**：预览没有对应的书，`reading_sessions` 的 `book_id` 留空，改用 `article_url` 记规范化后的文章网址（§6.3）。数据库升到 v12，用 Room 自动迁移重建表，原来的行原样保留。
- **计入哪些统计**：
  - 计入：每日时长、本周和总时长、连续阅读、阅读目标、年度报告的总时长、月份和星期分布。这些都是按天汇总所有会话。
  - 不计入：书的排行和年度报告的书单，因为它们要连接 `books` 表。阅读速度也只取有书的会话。
- **收进书架以后**，预览时记下的时长转到这本书名下（`attachArticleSessions`）：
  - 在预览里收进书架（按「收进书架」，或者第一次划线、写笔记、加书签）：之后每次写入都先按网址查 `articles` 表，查到了就把这次和之前的会话都改记到书上，读到结尾也开始算读完。
  - 在列表里右滑收进书架：下次从书架打开这本书时（`openSession`）补上归属。
- **删除**：文章作为书删除时，它的阅读时长跟着删掉，和书一样。没收进书架的预览时长会一直保留，订阅文章被自动清理时也不删。
