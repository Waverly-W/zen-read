# 原生漫画阅读器设计

状态：MVP 实现中（分支 `feature/comic`），进度见 §12。写于 2026-11-30，基于 `native` 分支 0.6.0 之后的代码，已合入 0.6.1。
架构要点已并入 `ARCHITECTURE.md` §27，§1 范围表和 §24「固定版式」一段已相应修改。

## 1. 目标与非目标

| 目标 | 非目标 |
|---|---|
| CBZ 用原生 Compose 阅读器打开，不再经过 WebView | 在线漫画源、插件、下载器（Mihon / Kotatsu 那一套） |
| 阅读方式：左到右、右到左、上下翻页、条漫（连续滚动） | 章节 / 系列管理；一个文件就是一本书 |
| 双指缩放、双击放大，超大图分块解码不爆内存 | 编辑漫画、改写压缩包 |
| 阅读方式按书记住，有全局默认值，打开时自动识别条漫 | PDF 默认仍由 foliate-js + pdf.js 负责；用户可按书切到「按漫画阅读」，由 `PdfComicSource` 用系统 PdfRenderer 逐页渲染成图片 |
| 进度、书签、同步、统计沿用现有数据，旧进度不丢 | 分格阅读（§1 已删除，见 §13 后期） |
| 导入 CBR / CB7 / CBT 时转成 CBZ（§4.5），以后能接图片文件夹 | 漫画的 AI、搜索、翻译、听书 |

## 2. 为什么不用 WebView 读漫画

现在的路径：`ReaderScreen` → WebView → foliate-js `comic-book.js`，每张图包成一个 `<img>` 页面，按固定版式（`fixed-layout.js`）显示，一张图是一个 section。

| | WebView（现在） | 原生 |
|---|---|---|
| 缩放 | 没有。`fixed-layout.js` 的缩放只对 PDF 生效 | 双指、双击、平移，大图分块 |
| 阅读方向 | 只有左到右；并行修复加了 ComicInfo 的 `rtl`，但不能手动切换 | 四种方式，按书记住 |
| 条漫 | 没有 | `LazyColumn` 连续滚动 |
| 内存 | 每页整张解码进渲染进程，大图无法控制 | 按屏幕尺寸降采样，超大图分块，缓存有上限 |
| 打开速度 | 先起 WebView、加载 JS，再解析 zip | 只读 zip 中央目录 |
| 双页 | 横屏自动两页并排，规则固定 | 可开关，封面单独、宽页单独、可错位 |

**丢掉的**：一份代码同时服务所有格式；CBZ 用到的 foliate-js 能力本来就少（没有文字、没有标注、没有朗读），所以损失不大。
**保留的**：进度格式（伪 CFI，见 §9）、书签表、同步记录、统计口径、`ReaderKey` 导航键，全都不变。

决定：CBZ 默认走原生阅读器。第一个版本在「设置 → 阅读 → 漫画」里留一个「漫画使用旧版阅读器」开关（`ComicSettings.useLegacyReader`），出问题时可以退回；下一个版本删除开关和 WebView 的 CBZ 入口（`comic-book.js` 仍留着，导入时读元数据还要用，直到 §4.5 换成原生）。

## 3. 模块划分

```
reader/
├─ engine          foliate-js + WebView（不变）
└─ comic           新：压缩包页源、页序、图片解码、Compose 页面组件（翻页器、条漫列表、缩放）
data/
└─ library         导入时读漫画元数据（P2 起用 reader:comic）；CBR / CB7 / CBT 转 CBZ（已做），文件夹（未做）
core/
├─ model           ComicReadingMode、ComicScaleType、ComicTapZones 等枚举；BookFormat 不变
├─ database        新表 comic_book_settings（v7）
└─ datastore       ComicSettingsRepository（DataStore 文件 comic_settings）
feature/
└─ reader          新包 comic/：ComicReaderScreen、ComicReaderViewModel、菜单与设置面板；ReaderRoute
```

- `reader:comic` 是和 `reader:engine` 平级的引擎模块：只依赖 `core:model`、`core:common`、Compose、Coil、telephoto、commons-compress。不依赖 Room、Hilt ViewModel 或任何 `data:*`。可以单独写 JVM / Robolectric 测试。
- `data:library` 已经依赖 `reader:engine`（导入时读元数据），再依赖 `reader:comic` 符合同样的方向。
- 阅读页放在 `feature:reader` 的 `comic/` 包里，不另开 `feature:comic`。原因：要复用 `ReadingTimeTracker`、`ReturnPointTracker`、`KeepScreenOn`、`VolumeKeyPaging`、沉浸式系统栏，也要和 `ReaderScreen` 共用 `ReaderKey`。另开模块就得把这些挪到 `data` 或 `core`，还要在 `app` 里按格式分发，改动更大。
- 现在 `ImmersiveSystemBars` 是 `ReaderScreen.kt` 里的 `private` 函数，挪到同包的单独文件、改为 `internal`，两个阅读页共用。

决定：新建 `reader:comic` + `feature:reader/comic/`，依赖方向仍是 `feature → data → core`，`reader:*` 视同 core 层。

## 4. 页源

### 4.1 接口

```kotlin
interface ComicSource : Closeable {
    val pages: List<ComicPage>          // 已按页序排好
    val comicInfo: ComicInfo?           // ComicInfo.xml，可能为空
    suspend fun open(page: ComicPage): InputStream      // 每次调用一个新流
    suspend fun file(page: ComicPage): File             // 解压到缓存，供分块解码（§5.2）
}
data class ComicPage(val index: Int, val name: String, val size: Long)
```

- MVP 只有 `ZipComicSource`。测试用 `MemoryComicSource`。
- `pages` 在打开时一次算好，之后不变。页的身份是 `name`（压缩包内路径），`index` 只在当前页序下有效。

### 4.2 ZIP

- 用 commons-compress 的 `ZipFile`（版本目录已有 1.28.0，`data:tts` 在用），按中央目录随机访问。书在应用私有目录，直接按 `File` 打开，不走 `ContentResolver`。
- 文件名编码：有 UTF-8 标志（或 CRC 对得上的 Info-ZIP Unicode 路径字段）就按 UTF-8；没有时先按严格 UTF-8 试，失败用 GB18030。Windows 上打包的中文 CBZ 常见这种情况，`java.util.zip` 会直接报错。
- WebView 侧同一规则：zip.js 默认把没有 UTF-8 标志的文件名按 CP437 解码，中文名会变成乱码，页序和位置里的文件名就和原生对不上。`book.js` 的 `makeZipLoader` 对 CBZ 改为经 `zip-names.js` 重新解码（EPUB、FBZ 仍按 CP437，避免影响按 CP437 打包、靠它对上 OPF 路径的书）。WHATWG 的 `gb18030` 解码器和 Android 的 GB18030 只在 GBK 文件名里不会出现的字节上有差别（例如单独的 0x80）。`comic-vectors.mjs` 有对应的测试向量，并在无头 Chrome 里用无标志的 GBK 文件名 CBZ 核对过与 Kotlin 解码结果相同。
- 每本书一个 `ZipFile`，读取并发限制为 2（`Dispatchers.IO.limitedParallelism(2)`），同时也限制了解码的内存峰值。
- 大多数 CBZ 是 STORE（不压缩），读取几乎没有开销；DEFLATE 的页每次读都要解压整页，靠内存缓存避免重复。

### 4.3 页序和过滤

页序决定 CFI 里的页号（§9），**两个阅读器必须完全一致**。

- 并行修复（`comic-book.js` 的 `comicPageNames` / `compareComicPages`，正在改）定义了新页序：去掉 `__MACOSX/` 和以 `.` 开头的路径段；扩展名不分大小写（jpg jpeg png gif bmp webp svg jxl avif）；按路径逐段自然排序，最后一段先比去掉扩展名的部分；比较用 `Intl.Collator('en', { numeric: true })`。
- 0.6.x 及以前的旧页序：扩展名区分大小写（`.JPG` 的页被丢掉）、不过滤垃圾文件、按 UTF-16 码元 `.sort()`。

决定：原生页序 = 新页序。Kotlin 用 `android.icu.text.RuleBasedCollator`（locale `en`，`numericCollation = true`）移植；旧页序也移植一份（`LegacyComicOrder`），只用来换算旧位置。新位置带文件名（§9.1），所以两边页序有细微差别也不会错页，但仍应一致，否则页号、进度显示会不同。两边共用一份测试向量（JSON：文件名列表 → 期望顺序），JS 侧在 Chrome 里跑一遍，Kotlin 侧用 Robolectric 跑。

原生额外跳过 SVG（Android 解不了）。这会让页号和 JS 不一致，所以 SVG 页不删，显示「无法显示此页」占位。

### 4.4 ComicInfo.xml

- 规则与并行修复一致：取最浅的一份，超过 1 MB 不读，解析失败就忽略。
- 用 `SafeXml` 同样的办法：带 `<!DOCTYPE` 直接拒绝。
- 读：`Title` / `Series` / `Number`、`Writer`、`Manga`（`YesAndRightToLeft` → 右到左）、`<Pages><Page Image Type DoublePage>`（`FrontCover` 作封面，`DoublePage="True"` 视为宽页，P2）。

### 4.5 其他格式

| 来源 | 做法 | 状态 |
|---|---|---|
| CBR（RAR4 / RAR5，也有不少其实是 ZIP） | 导入时用 libarchive 解出，重新打包成 CBZ | 已实现 |
| CB7 | 同上（libarchive） | 已实现 |
| CBT（tar） | 同上，libarchive 本来就支持，顺手加上 | 已实现 |
| 图片文件夹 | 导入时打包成 CBZ | 未做 |

决定：**导入时转换成 CBZ**，和 TXT 转 EPUB（§20）一样，`BookFormat` 不加新值。理由：
- 阅读、同步（`books/<sha256>.cbz`）、统计、旧版本设备全都不用改；旧版本会丢弃不认识的格式（`RoomSyncLocalStore` 找不到 `BookFormat` 就跳过这条记录），加新格式等于这些书在旧设备上消失。
- 固实压缩的 RAR / 7z 随机读取极慢，转一次之后按页随机访问。
- 新 CBZ 用 STORE、固定条目时间、条目按页序排列，同一个源文件每次转出的字节相同，查重有效。

代价：保存的不是原文件；转换期间临时占用双倍空间。`ComicSource` 接口仍然保留，以后真要直接读也能接。

实现（`reader:comic` 的 `ComicArchiveRepacker` + `LibarchiveArchive`，`data:library` 的 `BookImporter.repackComic`）：
- 先把选中的文件复制到本地（libarchive 要能随机访问，7z 的索引在文件末尾），用 `ParcelFileDescriptor` 的 fd 打开。只开 RAR、RAR5、7z、tar、ZIP 五种格式。
- 顺序读一遍，只留页（和 `ComicPageOrder.pageNames` 同一规则：去掉垃圾条目，扩展名不分大小写）和最浅的一份 ComicInfo.xml，写到 `cacheDir/repack-<uuid>/` 下按序号命名的文件；其他文件不读数据。重名条目后者覆盖（和 `ZipComicSource` 一致）。名字里的 `\` 换成 `/`，去掉开头的 `/` 和 `.` 段，含 `..` 的条目丢弃。
- 文件名：libarchive 能转成 UTF-8 就用（RAR5、7z 和带 Unicode 名的 RAR4）；不能时拿原始字节，按 `ZipComicSource.decodeRawName` 的规则（合法 UTF-8 否则 GB18030）。
- 解完删掉本地副本，再把页写成 CBZ：ComicInfo.xml 在前，页按页序，全部 STORE，UTF-8 文件名标志，条目时间固定为本地时间 2000-01-01 00:00（ZIP 存本地 DOS 时间，所以任何时区写出的字节都一样，也不会生成扩展时间字段）。边写边算 SHA-256，之后和普通导入一样。内容相同的 CB7 和 CBT 会得到同一个 CBZ，第二次导入报重复。
- 失败：没有页、条目加密（`EncryptedArchiveException`；libarchive 有时到读数据时才发现，读失败且 `readHasEncryptedEntries` 为真也算）、解出超过 4 GB（压缩炸弹）或剩余空间不足 64 MB（每写 16 MB 查一次），都报导入失败并删掉临时文件。
- 原生库只打包 arm64-v8a（和其他原生库一样，靠 `abiFilters`），未压缩约 2.4 MB；里面静态链接了 zlib、bzip2、xz、LZ4、Zstandard 和 Mbed TLS（RAR5 / 7z 的 AES，我们不解密，只是库自带）。AAR 自带 `-keep class me.zhanghai.android.libarchive.**`，R8 不需要额外规则。
- 测试：`ComicArchiveRepackerTest`（Robolectric，用假的 `SequentialArchive`；libarchive 的 .so 在 JVM 上加载不了）。模拟器上用 release 包导入过真实文件：Internet Archive 上的公版漫画 RAR5（Babacan 1928）、RAR4（Jumbo Comics 82）、RAR 2.x 压缩的 RAR4（Terrors of the Jungle 两本）、其实是 ZIP 的 `.cbr`（Exciting Comics 10，64 页，`Thumbs.db` 被去掉），以及自己打包的中文文件名固实 7z 和 tar（ComicInfo 标题、作者读出，页序正确）、加密 7z（导入失败）。

许可：libarchive 是 BSD-2，Android 封装 `me.zhanghai.android.libarchive:library` 是 Apache-2.0（Maven Central 最新 1.1.7，Mihon 用它支持 7z 和 RAR5），都与 GPL-3.0 兼容。不用 junrar：它基于 UnRAR 源码，UnRAR 许可证与 GPL 不兼容。新增依赖时在 `OpenSourceComponents` 登记。

## 5. 渲染与内存

### 5.1 组件

- 图片加载：Coil 3（已有 3.6.3）。`reader:comic` 自己建一个 `ImageLoader`，注册 `ComicPageFetcher`（数据为 `ComicPageRef(bookHash, name)`），关闭磁盘缓存（数据本来就在本地），内存缓存按字节计。不和封面共用 `ImageLoader`，免得互相挤掉。
- 缩放：telephoto `me.saket.telephoto:zoomable-image-coil3`。已核实 Maven Central 上最新为 0.19.0（元数据更新于 2026-04-02），README 说明支持大图自动分块（sub-sampling）、`Modifier.zoomable()` 可用于任意组件。未核实：与 Coil 3.6.3 的版本兼容、在 `HorizontalPager` 中的手势协调（未放大时把横向滑动交给翻页器）。MVP 第一步先做技术验证（§12）。
- 备选：验证不通过时，自己用 `BitmapRegionDecoder` 写分块（参照 SubsamplingScaleImageView），手势用 `detectTransformGestures`。工作量多约 5 人日。

### 5.2 解码

- 先只读尺寸（`inJustDecodeBounds`，只需要文件头几 KB），结果写进 `cacheDir/comic/<sha256>/pages.json`（宽、高、裁边结果），下次打开直接用。双页配对、条漫识别、宽页判断都要用到尺寸。
- 普通页：按目标尺寸（适应屏幕后的像素，横竖各不超过屏幕的 1.5 倍）用 `inSampleSize` 降采样，再交给 Coil 缩放。Android 8 起用硬件位图，不占 Java 堆。
- 大页：原图像素超过屏幕像素的 4 倍，或任一边超过 4096 时，先把这一页解压到 `cacheDir/comic/<sha256>/<index>.<ext>`，再交给 telephoto 分块解码（`BitmapRegionDecoder` 需要可随机读的源）。缓存目录关书时清空，整体上限 300 MB。
- 格式：JPEG、PNG、WebP、BMP、GIF（只显示第一帧，动图放到后期）随系统；HEIF 需 Android 9，AVIF 需 Android 12；JXL 多数机器解不了。解不了的页显示占位（文件名 + 重试），不影响整本书。
- 绘制上限：`RecordingCanvas` 拒绝绘制超过 100 MB 的位图，GPU 纹理上限常见 4096–16384。所以任何一次绘制的位图都不超过 4096 × 4096。

### 5.3 条漫

- `LazyColumn`，每页按屏幕宽度解码。高度超过 2048 px（解码后）的页切成多条，每条是 `LazyColumn` 的一项，用 `BitmapRegionDecoder` 按条解码。这样一张 800×40000 的长图只有可见的几条在内存里。列表项到页的映射（`StripIndex`）在打开时由尺寸算出。
- 间距：无 / 小（8 dp），全局设置。平板上可加左右留白（页宽百分比）。
- 缩放：整个列表一起缩放（Mihon `WebtoonRecyclerView` 的做法），`graphicsLayer` 设比例和横向偏移，纵向拖动换算成 `listState.scrollBy(dy / scale)`，惯性滑动用 `listState.scroll` + 衰减动画。缩放范围 1–3 倍，双击在 1 倍和 2 倍间切换。telephoto 的 `Modifier.zoomable` 能否直接套在 `LazyColumn` 上没有确认，所以按自己实现估工作量。放大后位图按原分辨率拉伸，会略糊，可以接受。

### 5.4 缓存和预加载

- 内存缓存：`ActivityManager.memoryClass` 的 1/4，上限 128 MB。1080×2400 的一屏位图约 10 MB。
- 翻页模式预加载：向前 3 页、向后 1 页（双页时按跨页计）。条漫靠 `LazyColumn` 的预取，再额外预读下面 3 条。
- 进入后台不释放；`onTrimMemory(RUNNING_LOW)` 时清空内存缓存。

## 6. 阅读方式

| 方式 | 组件 | 说明 |
|---|---|---|
| 左到右 `PAGED_LTR` | `HorizontalPager` | 默认 |
| 右到左 `PAGED_RTL` | `HorizontalPager(reverseLayout = true)` | 日漫；进度条也反过来 |
| 上下翻页 `PAGED_VERTICAL` | `VerticalPager` | |
| 条漫 `WEBTOON` | `LazyColumn` | 连续滚动，可选页间距 |

- **自动识别**（书没有单独设置时，每次打开都算一遍，结果不存）：ComicInfo `Manga=YesAndRightToLeft` → 右到左。否则取第 30%、45%、60% 处三页的尺寸（Kotatsu 只取 30% 一页，容易被插页骗），两页以上高 > 1.8 × 宽 → 条漫。都不满足就用全局默认。设置里可以关掉识别。
- **缩放方式**（翻页模式）：MVP 做「适应屏幕」（默认）、「适应宽度」、「原始大小」；P2 补「适应高度」「智能适应」「拉伸」。适应宽度时的起始位置：自动（按阅读方向，右到左从右上角开始）/ 左 / 右 / 居中。
- **双页**：自动（横屏或宽度 ≥ 600 dp 时开，默认）/ 开 / 关，只用于左到右和右到左。配对规则照 Kavita：第一页（封面）单独；宽页（宽 > 高，或 ComicInfo 标了 `DoublePage`）单独；与宽页相邻的页不和它配对；最后剩一页单独。「错位」开关把配对整体后移一页，用于跨页画面对不上的书。右到左时页号大的在左边。配对表由尺寸列表算出（纯函数，单元测试）。实现：`ComicPagedState` 的翻页器按跨页翻，对外仍用页号（跨页记它的第一页），切换单双页或重新配对时停在原来那页；两页各自适应半屏、贴着中缝，一起缩放，按半屏尺寸解码（不分块）。全局设置换了存储键 `double_page_mode`：旧键 `double_page` 在没有界面时随其他设置写入了「关」，换键后旧装机也用上默认的自动。
- **宽页处理**（P2，竖屏单页时）：不处理 / 拆成两页（按阅读方向先显示先读的一半）/ 旋转 90°。条漫里拆开的两半上下叠放。拆分只影响显示，位置仍记原页号，回到拆开的页时显示先读的一半。
- **裁白边**（P2）：照 Kotatsu `EdgeDetector`，在 ≤ 400 px 的软件位图上从四边分块扫描，颜色与边缘一致就继续，每边最多裁 1/3，结果存进 `pages.json`。翻页和条漫都生效。
- **背景色**：跟随应用深浅色（浅色白、深色黑）/ 黑 / 白 / 灰。

## 7. 设置的存放

| | 存在哪里 | 内容 |
|---|---|---|
| 全局默认 | DataStore 文件 `comic_settings`（`core:datastore` 的 `ComicSettingsRepository`） | 默认阅读方式、自动识别开关、缩放方式、双页、裁白边、宽页处理、条漫间距、点按区域方案与反转、背景色、首次点按提示是否看过 |
| 按书覆盖 | Room 表 `comic_book_settings`（主库 v7） | 阅读方式、缩放方式、双页、错位、裁白边、宽页处理 |
| 沿用 `ReaderSettings` | 已有 | 音量键翻页、屏幕常亮、翻页速度 |

表结构（`AutoMigration(6, 7)`，`MigrationTest` 覆盖）：

| 列 | 说明 |
|---|---|
| `book_id` | 主键，外键 → `books.id`，`ON DELETE CASCADE` |
| `reading_mode`、`scale_type`、`double_page`、`crop_borders`、`split_wide` | 可空；空 = 跟随全局 |
| `spread_offset` | 默认 0 |
| `updated_at` | 以后同步用的时钟 |

决定：按书的设置放 Room，不放 DataStore。理由：
- 删书时随外键一起删；DataStore 里按书 id 拼键，只会越积越多，还得自己清理。
- 以后要同步时，像 `bookgroup` / `bookhidden`（§16、§21）一样加一种 `comicprefs` 记录（id = 书的 SHA-256），表里已有时钟。MVP 不同步。
- 不加在 `books` 表上：这些字段只对漫画有意义，`BookEntity` 到处在用，单独一张表影响最小。

只有用户在阅读页里明确改过，才写这一行；自动识别的结果不写。

## 8. 点按区域与手势

### 8.1 点按区域

坐标按屏幕归一化（0–1），动作是「上一页 / 下一页 / 菜单」。菜单打开时，点哪里都只是关菜单（与 `TapZones.kt` 一致）。

| 方案 | 布局 |
|---|---|
| 三分（默认） | 左 30% 上一页，右 30% 下一页，中间菜单，与文字书一致 |
| L 形 | 上排和左中上一页，下排和右中下一页，正中菜单（Mihon `LNavigation`） |
| Kindle 式 | 上 1/3 菜单，左下 1/3 上一页，其余下一页 |
| 边缘 | 左右两边下一页，下中上一页，其余菜单 |
| 关闭 | 点哪里都是菜单，只能滑动翻页 |

- 右到左时自动左右镜像，左边就是下一页。另有「反转」：左右 / 上下 / 都反转。
- 第一次打开漫画时，用半透明色块把当前方案画在页面上，点一下消失（Mihon 的做法），是否看过存在 `comic_settings`。
- 方案由纯函数 `comicTapAction(x, y, scheme, invert, rtl, chromeVisible)` 决定，单元测试覆盖。Kotatsu 那种 3×3 自定义网格放到后期。
- 条漫里「下一页」= 向下滚动 85% 屏高（带动画）。
- 翻页模式放大后（P2）：点下一页先在本页内平移到下一块，到边才翻页（Mihon `navigateToPan`）。

### 8.2 手势和按键

- 双指缩放、双击放大到点按位置（2.5 倍），再双击还原；放大后拖动平移，拖到边缘继续拖才翻页。
- 点按翻页的动画进行中，pager 不接触摸（`userScrollEnabled = false`），快速连点不会被「停住动画」吃掉。
- 长按页面（P2）：保存图片（SAF `CreateDocument`，同 §15 看图）、分享（新的 FileProvider，authority `${applicationId}.comic`，只开放 `cacheDir/comic-share/`）。「设为封面」不做：封面文件只在云端没有时才上传（§16），改了同步不出去。
- 音量键：复用 `VolumeKeyPaging` 和 `ReaderSettings.volumeKeyPaging`，按阅读方向映射。
- 键盘（平板、Chromebook）：左右方向键按屏幕方向翻页（右到左时右键是上一页），PageUp / PageDown / 空格按阅读顺序翻页。
- 进度条：右到左时反向；拖动时显示页号和该页缩略图（P2）。

## 9. 位置、进度与兼容

### 9.1 位置格式

第 `i` 页（从 0 起）的位置是带文件名的伪 CFI，页号仍按 `/6/{2(i+1)}` 写；条漫在后面加空间偏移表示页内位置：

```
epubcfi(/6/8[Vol 1/004.jpg])          第 4 页，文件名是 Vol 1/004.jpg
epubcfi(/6/8[Vol 1/004.jpg]@0:37.5)   条漫中滚到该页 37.5% 的位置
```

- 已在 WebView 路径实现（`comic-book.js` 的 `comicPageCFI` / `makeComicPageResolver`，`section.cfi` + `book.resolveCFI`）。文件名中的 `^ [ ] ( ) , ; =` 按 CFI 规则用 `^` 转义。
- **解析按文件名，不按页号**：带 `[文件名]` 的直接在本阅读器的页序里找这个文件；找不到（文件名已不是页）才用页号。所以两边页序哪怕有细微差别（Android ICU 与 WebView `Intl.Collator` 的差异，§14），位置仍落在同一页。
- **不带文件名的是旧位置**（0.6.x 及以前，或老 WebView 用的 `dist/bundle.js`）：先按旧页序（区分大小写的扩展名过滤 + `.sort()`，都作用在 0.6.x 看到的文件名上，即没有 UTF-8 标志的条目按 zip.js 的 CP437 表解出的名字，而不是现在的 UTF-8 / GB18030 名）换成文件名，再在新页序里找；这个文件已不是页（比如 `__MACOSX` 垃圾页）就取旧页序里它后面最近的一个仍是页的文件，都没有则取最后一页。不需要迁移任务，旧设备同步过来的位置也能换算对。
- 页号越界：夹到 [0, 页数 − 1]；无法解析：第一页。
- `@x:y` 是 CFI 规范里的空间偏移；`epubcfi.js` 的 `parse` 能解析，`fake.toIndex` 只看页号。旧版本拿到新位置会按页号打开，忽略文件名和偏移。
- 原生侧编解码是纯 Kotlin 的 `ComicLocation`（`page`、`name`、`offset`），放在 `reader:comic`，单元测试与 JS 共用测试向量。

### 9.2 进度

- 继续用 `BookRepository.saveProgress(bookId, location, fraction)`，同步记录格式不变：`{"location":"epubcfi(/6/8[004.jpg])","progress":0.035}`。
- `fraction` = 页号 / (页数 − 1)，最后一页为 1.0，只有一页时为 1.0。foliate-js 按文件字节数加权算进度（`progress.js` 的 `SectionProgress` 用 `section.size`），所以同一本书换阅读器后书架上的百分比会小幅跳动，可以接受。
- 只在用户翻页、跳转、滚动后保存，与 §4「只保存真实的翻页」一致；屏幕旋转、切换双页引起的重排不保存。条漫滚动时停下 500 ms 再保存，离开阅读页时补存一次。
- 双页时记较小的页号。

### 9.3 书签

- 仍是 `annotations` 表里 `type = BOOKMARK` 的行：`cfi` = 当前页的位置（带文件名，不带页内偏移）；`text` 为空；`chapter` = 「第 N 页」或 ComicInfo / 目录给的标题；`position` = fraction。
- 判断当前页有没有书签按解析后的页号比，不按字符串比：同一页的旧书签（不带文件名）也算。WebView 路径已这样做（`book.js` 的 `#spineIndexOf` / `#checkBookmark`）。这一点也避免了因格式不同而在同一页加出两个书签。
- 笔记页点书签仍然推入 `ReaderKey(bookId, cfi)`，由原生阅读器解析。
- 0.6.x 在 CBZ 上加的书签，`cfi` 应是 `epubcfi(/6/N)`（`fixed-layout.js` 上报位置时 `range` 为空，`getCFI` 只返回基础 CFI）。实现前用真机数据确认一次。
- 漫画没有划线和笔记，笔记页里只会有书签。

### 9.4 统计

- `ReadingTimeTracker` 现在只认 `ReaderEvent`。拆出与 WebView 无关的入口：`onPageMove(key: String, fraction, section, sections)` 和已有的 `onInteraction()`；`onEvent(ReaderEvent)` 改为调用它们。改动限于这个文件。
- 翻页数：页号变了加一（双页翻一次算一次，与 WebView 横屏两页并排时一致）。
- 读完：传 `section = 页号 + 1`、`sections = 页数`、`chapterPages = 0`，`FinishRule` 在最后一页判定读完（页数 ≥ 2）。
- 条漫：一张长图可能要看好几分钟，期间页号不变。滚动时每 30 秒最多调一次 `onInteraction()`，避免 3 分钟无交互后停表。

### 9.5 其他

- 跳转后返回：进度条、目录 / 缩略图跳转前调用 `ReturnPointTracker`，用法与文字书相同。
- 前情提要、AI、搜索、翻译、听书：漫画阅读页不显示这些入口；`RecapOffer` 已排除 CBZ。
- 小组件「继续阅读」、详情页、统计页、年度报告都推入 `ReaderKey`，经 §10 的分发自动走原生阅读器。

## 10. 路由

```kotlin
// feature:reader
@Composable fun ReaderRoute(bookId: Long, openAt: String?, onBack: () -> Unit)
```

- `ZenReadApp` 的 `entry<ReaderKey>` 从 `ReaderScreen(...)` 改为 `ReaderRoute(...)`，`ReaderKey` 本身不变，所有入口（书架、详情、笔记、统计、小组件）不用改。`ZenReadApp` 里「正在读这本书就不重开」的判断（`top is ReaderKey`）照常有效。
- `ReaderRoute` 用一个小 ViewModel 读这本书的 `format`（一次 Room 查询）：CBZ 且没开「旧版阅读器」开关 → `ComicReaderScreen`；其他 → `ReaderScreen`。查询期间只画阅读背景色，不显示加载圈。
- 书文件不存在、需要从云端下载时，沿用 `BookRepository.ensureFile` 和 `ReaderErrorState`。
- `ComicReaderViewModel` 用 `@AssistedInject`（`bookId`、`openAt`），与 `ReaderViewModel` 同样的写法。

## 11. 阅读页界面

- 与文字书一致的结构：点菜单区呼出顶栏和底栏，沉浸式系统栏，`ZenMotion` 的 `enterFromTop` / `enterFromBottom`。
- 顶栏：返回、书名、书签、「阅读方式」按钮。
- 底栏：页号「12 / 200」、进度条（右到左反向）、目录、阅读方式、设置。
- 「阅读方式」面板（底部面板）：四种方式、缩放方式、双页、裁白边、宽页处理。每项改了立即生效，写入本书设置；面板底部「设为默认」把当前组合写入全局。
- 目录：ComicInfo 的 `Bookmark` 页或压缩包里的子文件夹作为章节；都没有就只显示缩略图网格（P2）。MVP 先只有进度条。
- 屏幕常亮：复用 `KeepScreenOn`，每次翻页、滚动、开关菜单都算一次交互。

## 12. 分期

估算按一个熟悉本仓库的开发者计，单位人日。

| 阶段 | 内容 | 估算 |
|---|---|---|
| 0 技术验证 | telephoto 0.19 + Coil 3.6.3 在 `HorizontalPager` 里的手势与分块；500 页、300 MB 的 CBZ 和 800×40000 长图的内存与帧率 | 2 |
| 1 MVP | `reader:comic`（ZIP 页源、新旧页序、ComicInfo、尺寸缓存、解码与缓存）；左到右 / 右到左 / 上下 / 条漫（不缩放）；自动识别；三种缩放方式；点按区域五种方案 + 镜像 + 首次提示；位置编解码与旧位置换算；进度、书签、统计接入；`ReaderRoute` 和旧版开关；`comic_book_settings` v7；单元测试 | 12–15 |
| 2 | 双页与错位；裁白边；宽页拆分 / 旋转；其余缩放方式和起始位置；条漫整列缩放；放大后点按先平移；长按保存 / 分享；键盘；缩略图网格与目录；导入改用 `reader:comic` 读封面和 ComicInfo；删除旧版开关 | 12–15 |
| 3 后期 | ~~CBR / CB7 导入转换（libarchive）~~（已做，§4.5）；文件夹导入；动图；亮度 / 灰度 / 反色滤镜（`ColorFilter`）；条漫自动滚动（Kotatsu `ScrollTimer`：每帧 1 dp，触摸后停 2 秒）；墨水屏翻页闪黑、无动画翻页；3×3 自定义点按区域；按书设置同步（`comicprefs` 记录） | 按项 2–5 |
| 以后再议 | Mihon 的实验性 WebGPU 渲染（着色器滤镜、放大算法、翻页动画）；Seeneva 式对话框检测（端上 YOLOv4-tiny）+ OCR，实现逐个气泡放大、翻译和朗读 | 需先重新讨论 §1 的「分格阅读：删除」 |

### 12.1 MVP 进度

| 部分 | 状态 |
|---|---|
| `reader:comic`：ZIP 页源（含 GBK 文件名）、新旧页序、ComicInfo、位置编解码与旧位置换算、尺寸缓存、阅读方式识别、点按区域、双页配对 | 完成，单元测试 |
| `reader:comic` 渲染：自建 `ImageLoader`、翻页（含缩放、三种缩放方式）与条漫（不缩放）组件、大页分块、预加载 | 完成；阶段 0 只在模拟器上确认了 telephoto 0.19 能和 Coil 3.6.3 一起用，大书的内存与帧率未测 |
| 存储：`comic_settings`、`comic_book_settings`（v7）、`ComicBookSettingsRepository`、`effective()` | 完成，`MigrationTest` 覆盖 6→7 |
| 统计入口 `ReadingTimeTracker.onPageMove`、共用的 `ImmersiveSystemBars` | 完成 |
| 「设置 → 阅读 → 漫画」：旧版开关、默认阅读方式、自动识别、点按区域方案 | 完成 |
| WebView 侧文件名解码与原生一致（§4.2） | 完成 |
| 阅读页 `ComicReaderScreen` / `ReaderRoute`、首次点按提示、进度 / 书签 / 统计接入 | 进行中 |
| 设备验证（§13） | 未做 |

## 13. 测试

- 纯 Kotlin（JVM）：`ComicLocation` 编解码、旧位置换算、双页配对、宽页拆分顺序、点按区域、自动识别、条漫切条映射、裁边扫描（用合成位图）、fraction 计算。
- Robolectric：新页序（`android.icu` 在纯 JVM 上没有），与 JS 共用的测试向量；`ZipComicSource` 对 GBK 文件名、ZIP64、损坏条目的处理；`MIGRATION` 6→7。
- 设备（由合并方做）：低端机打开大 CBZ 的首屏时间和内存；条漫快速甩动不白屏；横竖屏切换后页码不变；从旧版 WebView 保存的进度和书签打开到同一页。

## 14. 风险与待定问题

- **页序换算**（§9.1）：已解决。新位置带文件名，旧位置按旧页序换算，WebView 路径已实现并测试；原生侧照同一规则移植。
- **ICU 差异**：JS 用 WebView 内置的 ICU，Kotlin 用系统 ICU，版本不同时对少见字符的排序可能不一致。共用测试向量能发现常见情况。更稳的办法是两边都换成手写的自然排序（数字串按数值、其余按码元、不分大小写），趁新页序还没发布时改代价最小。待定。
- **telephoto**：版本存在已核实；与 Coil 3.6.3 的兼容、和翻页器的手势协调、自定义 Fetcher 的流能否分块都没验证。不行就按 §5.1 的备选自己写分块。
- **条漫缩放**：整列缩放加惯性滑动在 Compose 里没有现成组件，可能比估算多花时间；缩放可以挪到 P2 末尾。
- **进度百分比跳动**：从字节加权换成按页，书架上显示的百分比会变。只影响显示。
- **大文件**：几 GB 的 CBZ 打开中央目录没问题；DEFLATE 压缩的超大单页每次都要整页解压，靠内存缓存和磁盘解压缓存缓解。
- **SVG 页**：原生不显示，只给占位。漫画里很少见。
- **双页尺寸**：第一次打开要读全部页的尺寸才能配对。在后台读，读完之前未知尺寸的页按普通页处理，读完后配对可能变一次；变的时候保持当前页不动。
- **待定**：漫画是否要单独的书架筛选或「漫画」分组？按书设置是否在 P2 就同步？「旧版阅读器」开关保留一个版本还是两个？

## 15. 参考

开源实现（本次调研的稀疏检出）：

| 项目 | 看什么 |
|---|---|
| Mihon | `ui/reader/viewer/`：`navigation/`（点按方案）、`PageImageProcessing.kt`（宽页拆分 / 旋转 / 条漫上下叠放）、`webtoon/WebtoonRecyclerView.kt`（整列缩放与惯性）、`webtoon/WebtoonStripImageView.kt`（长图分条）、`ReaderPageImageView.kt`（缩放类型、最大 5 倍）、`loader/ArchivePageLoader.kt`（libarchive、自然排序）、`webgpu/` |
| Kotatsu | `reader/domain/DetectReaderModeUseCase.kt`（条漫识别，1.8 倍）、`reader/domain/EdgeDetector.kt`（裁白边） |
| Kavita | `UI/Web/src/app/manga-reader/_components/double-renderer/`（双页配对规则） |
| Seeneva | 对话框检测 + OCR（后期参考） |
| Komga、YACReader | ComicInfo.xml 字段、页序处理 |
