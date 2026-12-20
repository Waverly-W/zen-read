# 书籍详情：导出书籍

> 状态：**已实现**（2026-12-20）。

## 0. 需求

把书架上的书导出成文件，首批支持常见格式，需要时做格式转换。

## 1. 格式

| 书的格式 | 可以导出成 |
|---|---|
| EPUB（含 TXT 导入、网页文章转成的 EPUB） | 原文件、TXT |
| MOBI / AZW3 | 原文件、EPUB、TXT |
| FB2 / FBZ | 原文件、EPUB、TXT |
| PDF | 原文件、TXT |
| CBZ | 原文件 |

- **原文件**：书在应用里按格式的第一个扩展名存（`files/books/<sha256>.mobi`），所以导出时从文件头读回真实扩展名：MOBI 头的文件版本是 8（只有 KF8）时是 `.azw3`，否则 `.mobi`；以 `PK` 开头的 FB2 是 `.fbz`（`BookExports.originalExtension`）。TXT 导入的书原文件就是转好的 EPUB，没有保留 TXT。
- **不做 MOBI / AZW3 / PDF 输出**。开源方案里能写 MOBI / AZW3 的只有 Calibre（Python + C，GPL-3.0）；在 Android 上要像 [EbookConverter](https://f-droid.org/packages/com.econverter.app/) 那样用 Chaquopy 嵌一个 Python 运行时，APK 大几十 MB。Kindle 现在直接收 EPUB（Send to Kindle），所以不值得。PDF 输出要用 WebView 的打印接口逐页排版，长书慢、分页效果一般，以后有需要再做。
- 文件名：`书名 - 作者.扩展名`，去掉文件系统不允许的字符，最长 120 字。

## 2. 交互

1. 书籍详情页右上角「导出」（分享样式的图标）。
2. 弹窗单选格式，每项下面一行说明（「导入时的文件，不做改动」「转换格式，大多数阅读软件和 Kindle 都能打开」「只有文字，不含图片和排版」）。
3. 系统「另存为」（`ACTION_CREATE_DOCUMENT`，按格式给 MIME 类型；系统不认识的类型用 `application/octet-stream`，免得有的文件管理器再补一个 `.bin`）。
4. 转换时弹出进度框「正在转换… 26 / 103 部分」，可以取消；结束后 Snackbar「已导出」或失败原因。
5. 书是从其他设备同步来、文件还没下载的：先下载（`BookRepository.ensureFile`），下载不了提示「这本书的文件不在本机，也没能从同步服务器下载」。
6. 失败或取消时删掉已经建好的目标文档，不在用户选的位置留下空文件或半个文件。

## 3. 转换怎么做

foliate-js 本来就能读 MOBI / KF8 / FB2 / PDF，阅读页就是靠它渲染的，所以转换也用它，不另引入解析库：

- `reader:engine` 的 `HeadlessBook`：在不显示的 WebView 里打开阅读页，等 `reader.view.book` 解析好，注入宿主脚本，用桥接（`callHandler`）拿回结果。AI 索引的 `BookTextExtractor` 原来自己做这一套，现在也改用它。
- `data:library/src/main/assets/export/book-export.js`：
  - `zenExportMeta`：目录（每一项解析成 `NNNNN.xhtml#id`）、每节是否可读 / 是否 `linear`、语言。
  - `zenExportSection`：用 `section.load()` 取阅读页用的那份 XHTML（资源都已经是 `blob:` 地址），把图片、样式表、`<style>` 和 `style` 属性里的 `url()`、字体都取出来存成 `res/N.ext`；CSS 里引用的资源一并处理。MOBI 的资源没有类型，按文件头判断。同一份内容（不同 `blob:` 地址）按 SHA-256 只存一份。
  - 书内链接：用 `book.resolveHref` 找到目标节；目标元素有 id 就用，KF8 的 `aid` 改成 `id="aid-…"`，都没有就给目标元素补一个 `zen-ref-N`（目标节还没导出时记下来，导出它时补上）。指向不存在的东西（书里本来就坏的相对路径、`XXXXXXXXXXXXXXXX` 这种占位）直接去掉。
  - `zenExportText`：每节的叶子块元素各一段，和 AI 索引同样的取法。
- `EpubAssembler`：EPUB 3 + EPUB 2 的 NCX（老阅读器用），`OEBPS/text/NNNNN.xhtml` 按原书 spine 编号，`OEBPS/res/`，封面用书架上的封面图（`cover-image`）。目录层级任意深，跳级的按上一级 + 1 处理；书里没有目录时每节一项。和 TXT 导入一样用 `EpubZipWriter`，固定时间戳。标识符是由文件哈希算出的 UUID，同一本书每次导出相同。
- TXT：书名、作者，然后每节一个空行，每段一行，UTF-8 无 BOM、`\n` 换行。

## 4. 涉及的文件

| 位置 | 内容 |
|---|---|
| `reader/engine/.../HeadlessBook.kt`（新） | 离屏打开书 |
| `data/ai/.../rag/BookTextExtractor.kt` | 改用 `HeadlessBook`，行为不变 |
| `data/library/.../export/ExportFormat.kt`（新） | 可选格式、文件名、扩展名判断 |
| `data/library/.../export/EpubAssembler.kt`（新） | 打包 EPUB |
| `data/library/.../export/BookExporter.kt`（新） | 导出流程、TXT 输出 |
| `data/library/src/main/assets/export/book-export.js`（新） | 页面里的导出脚本 |
| `feature/library/.../detail/BookExportDialogs.kt`（新） | 选择格式、进度弹窗、另存为 |
| `feature/library/.../detail/BookDetailScreen.kt`、`BookDetailViewModel.kt` | 入口、状态 |

## 5. 验证

- 单元测试 `BookExportTest`：可选格式、文件名、MOBI / FBZ 判断、EPUB 条目顺序和 `mimetype` 不压缩、OPF / nav / NCX 的嵌套、TXT 格式。
- 设备测试 `BookExporterTest`（`./gradlew :data:library:connectedDebugAndroidTest`）：生成的 FB2（图片、书内链接、注释）转 EPUB 和 TXT。另外 `localSamples` 会转换放在测试应用外部目录 `samples/` 下的真书，没有就跳过：

  ```
  adb shell mkdir -p /sdcard/Android/data/com.zenread.data.library.test/files/samples
  adb push 某本书.azw3 /sdcard/Android/data/com.zenread.data.library.test/files/samples/
  ```

  每个结果都检查 XHTML 是否合法、没有残留 `blob:`，再把转出的 EPUB 交给阅读引擎重新打开转成 TXT。
- 模拟器 `zenread_api36`（2026-12-20）：三体纪念版（AZW3，13 MB）转 EPUB 约 3 秒、4.4 MB；两本 MOBI 各约 0.5 秒。脚本检查了所有链接、锚点、图片和样式引用都能对上；转出的 EPUB 再转 TXT 和直接转 TXT 结果一样大。界面上走过一遍：详情页 → 导出 → EPUB → 另存为 → 进度框 → 文件出现在所选文件夹。
- **没有做**：用 epubcheck 校验；在 Kindle、Apple Books 等其他阅读器里打开。
