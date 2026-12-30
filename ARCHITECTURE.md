# Zen Read 架构

用 Kotlin + Jetpack Compose（Material 3 Expressive）重写，只做 Android。
上游 Flutter 代码已从本仓库删除。下文提到的 `lib/…`、`assets/…` 等路径都指上游仓库 [sobranie2406/modureader](https://github.com/sobranie2406/modureader) 的 `83e39a79` 提交，移植就是以它为行为规格进行的。

网页版在 `web/`，和 Android 共用 `reader/engine` 里的阅读引擎，设计见 [docs/web-client.md](docs/web-client.md)，进度见[实施计划](docs/plans/2026-12-20-web-client.md)。下文只描述 Android 架构。

## 1. 范围

| 保留 | 删除 |
|---|---|
| 多格式书库（EPUB / MOBI / AZW3 / FB2 / TXT / PDF / CBZ） | iOS、macOS、Windows、Linux、鸿蒙 |
| 标注、笔记、书签 | OCR、插件系统、微信读书、词典 |
| 翻译（AI / DeepL / Google） | 自动更新、问题反馈 |
| 听书 TTS（系统 / 离线模型 / Edge / OpenAI 兼容，见 §10.1） | 扫描书重排、分格阅读 |
| AI 阅读（对话、技能、RAG 检索） | |
| WebDAV、S3 同步 | |
| 阅读统计（时长、热力图，见 §14） | |
| 漫画（CBZ）原生阅读器：四种阅读方式、缩放、条漫（见 §27） | 在线漫画源、插件、下载器 |

## 2. 技术栈

| 领域 | 选型 | 说明 |
|---|---|---|
| 语言 / 构建 | Kotlin 2.4、AGP 9.5（内置 Kotlin）、Gradle 9.8、版本目录 `libs.versions.toml`、`build-logic` 约定插件 | |
| UI | Compose BOM 2026.11（material3 1.5）+ Expressive API、`material3-adaptive-navigation-suite` | 动态取色、预测性返回、edge-to-edge |
| 导航 | Navigation 3 | 返回栈由应用自己持有，天然支持预测性返回 |
| 依赖注入 | Hilt | |
| 异步 | Coroutines + Flow | |
| 数据库 | Room（KSP） | 表结构参考上游 `tb_books / tb_notes / tb_groups / tb_reading_time …` |
| 偏好 | DataStore | 密钥类数据用 Android Keystore 加密后再存 |
| 网络 | OkHttp 5 + kotlinx.serialization | WebDAV、S3、LLM、翻译、Edge TTS（WebSocket）共用一个客户端 |
| 后台任务 | WorkManager | 同步、RAG 索引、整书翻译 |
| 听书 | Media3 `MediaSessionService` | 通知栏 / 锁屏 / 蓝牙耳机控制 |
| 本地向量 | onnxruntime-android | 直接移植上游 `LocalEmbeddingPlugin.kt` |
| 图片 | Coil 3 | 封面；漫画页用 `reader:comic` 自己的 `ImageLoader`（§27） |
| 漫画 | commons-compress、telephoto | 读 CBZ 中央目录；缩放与超大图分块解码 |

## 3. 模块划分

```
zen-read/
├─ app                     Activity、导航宿主、Hilt 入口
├─ build-logic             约定插件（android-library / compose / feature / hilt / room）
├─ core/
│  ├─ model                纯 Kotlin 数据类（Book、Annotation、Progress…）
│  ├─ designsystem         主题（动态取色 + 自定义种子色 + 深色样式：标准 / 纯黑 / AMOLED）、Expressive 组件封装
│  ├─ database             Room：DAO、迁移
│  ├─ datastore            用户偏好、加密凭据
│  ├─ network              OkHttp 实例、代理、日志
│  └─ common               Result、调度器、日志工具
├─ reader/
│  ├─ engine               foliate-js 资源 + WebView 宿主 + JS 桥
│  └─ comic                原生漫画引擎：CBZ 页源、页序、位置、解码与 Compose 页面组件（§27）
├─ data/
│  ├─ library              导入、元数据解析、封面、分组
│  ├─ sync                 同步引擎 + WebDAV / S3 传输
│  ├─ ai                   LLM 客户端、技能、RAG（分块、向量、检索）
│  ├─ tts                  TTS 后端 + Media3 服务
│  └─ translate            翻译后端
└─ feature/
   ├─ library              书架、分组、搜索、导入
   ├─ reader               阅读页、目录、排版面板、选区菜单；comic/ 包是原生漫画阅读页
   ├─ pdftext              PDF 和文字版互相打开的按钮、转换进度，阅读页和详情页共用（§42）
   ├─ notes                标注与笔记列表、导出
   ├─ ai                   AI 对话面板
   └─ settings             设置（同步、AI 服务商、TTS、翻译、外观）
```

依赖方向：`feature → data → core`，`reader:*` 视同 core 层，`feature` 之间互不依赖，跳转通过 `app` 中的导航键完成。

## 4. 阅读引擎：复用 foliate-js

上游的阅读能力几乎都在 `assets/foliate-js`（约 9.7 万行 JS，含 pdf.js）中，与平台无关，**原样复用**。

| 上游（Flutter） | 原生实现 |
|---|---|
| `shelf` 在 127.0.0.1 起 HTTP 服务提供页面和书籍文件 | `androidx.webkit.WebViewAssetLoader` 拦截 `https://appassets.androidplatform.net/…`：`/reader/` 指向 assets，`/book/` 指向书籍文件（`ContentResolver` 流式读取），不开端口 |
| `flutter_inappwebview` 的 `callHandler(name, …args)` | 页面加载前注入兼容层 `window.flutter_inappwebview.callHandler`，底层用 `WebViewCompat.addWebMessageListener`（限定同源），返回 Promise；并派发 `flutterInAppWebViewPlatformReady` 事件 |
| Dart 侧 `evaluateJavascript('nextPage()')` 等 | Kotlin `ReaderController` 封装为挂起函数，内部用 `evaluateJavascript` |

**JS → 宿主的 32 个事件**按职责分组，映射为 `ReaderEvent` 密封类，由 `ReaderViewModel` 消费：

- 位置：`onRelocated` `onSetToc` `onSetProgressChapters` `onReaderChapterState` `onPushState` `onLoadEnd` `onReaderLoadError`
- 交互：`onClick` `onReaderTap` `onPullUp` `onImageClick` `onExternalLink` `onReaderShortcut` `onReaderWheelZoom` `onFootnoteClose`
- 选区与标注：`onSelectionEnd` `onSelectionCleared` `onAnnotationClick` `renderAnnotations` `onCustomHighlightStatus` `onQuickMark` `onQuickMarkError` `handleBookmark` `onReaderTextInteraction` `onReaderWordBounds` `onReaderParagraphWords`
- 功能：`onSearch` `translateText` `onTtsChapter` `onTtsProgress` `onAutoScrollStopped` `onPdfReadingSettings`

foliate-js 后续若需修改，只改 `reader/engine/src/main/assets/reader/` 下的副本，在改动处注明，并登记到该目录的 `UPSTREAM.md`。

**宿主实现中踩过的坑**（阶段 1 在模拟器上验证）：

- **WebView 必须是 `MATCH_PARENT`**。Compose `AndroidView` 默认给 `WRAP_CONTENT`，这时 WebView 的 `100vh` 为 0，整页排版塌成 0 高度。
- **导航拦截只拦主框架**。章节在 `blob:` iframe 中渲染，其 `Uri.host` 为 null，若一并拦截，章节永远加载不出来。
- **只保存真实的翻页**。`onRelocated.readingAction` 为 true 时（翻页、跳转、手动滚动）才写库。窗口尺寸变化（如退出时底栏出现）引起的重新分页不保存，否则位置会漂移。
- **保存点 CFI，不存区间 CFI**。foliate-js 用区间 CFI 表示一页，区间恰好从分页处开始时，恢复时会落到上一页。保存前用 `Cfi.collapseToStart` 收拢成起点；`paginator.js` 的 `uncollapse` 也做了相应修补。
- PDF 和 CBZ 的“章节”就是单页，所以页脚显示整本书的页码。（CBZ 默认已改由原生阅读器打开，见 §27；这里说的是旧版 WebView 路径。）
- **屏蔽系统选区工具栏**：`ReaderWebView` 让 ActionMode 的菜单保持为空，系统的「复制 / 全选」浮条就不会盖住应用自己的选区菜单，选区手柄照常可用。
- **重开时补报书签状态**：foliate-js 只在翻页时上报当前页有没有书签，而第一次翻页事件比标注加载得早。所以 `replaceAnnotations` 绘制完后会自行判断一次，并通过宿主专用的 `zenBookmarkState` 回调上报。在 `evaluateJavascript` 里 `import()` 必须用绝对 URL，因为脚本的基准地址是 `about:blank`。
- **预热阅读页**：`ReaderWebViewPool` 提前备好一个阅读页（`index.html?standby=true`）。它加载完所有脚本后停下，通过 `onReaderStandby` 告诉宿主已就绪。打开书时 `ReaderScreen` 取走这个页面，用 `zenOpenBook(href)` 交给它真实的地址：页面先 `history.replaceState` 换成这个地址，再按原流程开书，所以读取 `location.search` 的代码不用改。这样省掉了新建 WebView、加载编译约 1 MB 脚本的时间。用 `MutableContextWrapper` 建 WebView，取走时再换成 Activity。每个页面只开一本书。阅读页关闭后、App 回到前台时，都在主线程空闲时（至少 1.5 秒后）再备一个；App 进入后台（`TRIM_MEMORY_BACKGROUND`）就释放。WebView < 100 用的旧 bundle 没有 standby 模式，所以不预热。渲染进程崩溃后的重建也不用预热页。
- **同步的 XML 解析**：Android 的 DOM 解析器一设置 `isXIncludeAware` 就抛 `UnsupportedOperationException`，也忽略禁用 DTD 的特性开关，而 JVM 单元测试测不出这一点。所以 `SafeXml` 在解析前直接拒绝带 `<!DOCTYPE` 的响应。
- **沉浸模式下的返回手势**：系统栏行为用 `BEHAVIOR_DEFAULT`，手势导航下隐藏系统栏时仍能一次滑动返回。`SHOW_TRANSIENT_BARS_BY_SWIPE` 会让第一次边缘滑动只用来唤出系统栏，退出阅读页要滑两次。`BEHAVIOR_DEFAULT` 下从顶部或底部唤出的系统栏不会自动收起，所以 `ImmersiveSystemBars` 每 0.5 秒查一次，显示超过 2.5 秒就重新隐藏。这里不用 Compose 的 `areSystemBarsVisible`，因为它察觉不到这种唤出。
- 标注表由 Room 从 v1 自动迁移到 v2，外键随书籍级联删除；绘制格式沿用上游的 `{id, value, type, color, note, hasReaderNote}`。

## 5. 数据与同步

- 数据库沿用上游的表语义，但重新命名并使用 Room 迁移管理。书籍文件放在应用私有目录，导入时复制或通过 SAF 持久授权引用。
- 同步引擎（`data:sync`）借鉴上游 `row_sync_engine / sync_merge / immutable_sync_log`：按行带时间戳和墓碑记录合并，传输层抽象为 `SyncTransport`，WebDAV 与 S3（自实现 SigV4，用 AWS 文档示例和上游 `@smithy/signature-v4` 向量做回归测试）各一个实现。
- **决定：不兼容 Modu 的远端格式**，用自己的、有文档的格式（下文）。Modu 的格式是整库 SQLite 归档 + 大量兼容分支，接管它的代价大于收益；版本号写在目录名和 `manifest.json` 里，以后不兼容的改动换 `v2` 目录。

### 5.1 数据库 v3（同步标识）

| 表 | 变更 | 用途 |
|---|---|---|
| `books` | 新增 `updated_at`（迁移时 = `created_at`） | 书籍元数据的时钟；阅读进度用已有的 `last_read_at` 作时钟 |
| `annotations` | 新增 `uuid`（迁移时为每行生成随机 UUID v4，唯一索引） | 标注的全局 id |
| `sync_tombstones(kind, sync_id, deleted_at)` | 新表 | 本机删除记录，供同步传播 |

书籍的全局 id 就是文件的 SHA-256（`file_hash`）。`BookDao.delete` / `AnnotationDao.delete` 在同一事务中写墓碑；删书时其标注随外键级联删除但不写墓碑，云端仍保留，同一文件再次导入时标注会回来。手写迁移 `MIGRATION_2_3`（唯一索引必须在回填之后创建，自动迁移做不到），由 Robolectric + `MigrationTestHelper` 测试覆盖。

### 5.2 远端布局

根目录是 WebDAV 地址加可选的文件夹（`webdav_folder`，第一次写入时逐级 MKCOL 建好；换文件夹等于换一个同步位置），或 S3 的 bucket + 可选前缀：

```
ZenRead/v1/
├─ manifest.json          {"format":"zenread-sync","version":1,"createdAt":…}，首次同步时写入
├─ log/<sha256>.json      不可变的记录分段，文件名 = 内容的 SHA-256
├─ books/<sha256>.<ext>   书籍文件，文件名 = 文件内容的 SHA-256 + 主扩展名（epub/mobi/fb2/pdf/cbz）
├─ covers/<sha256>        封面图片，文件名 = 书的 SHA-256
└─ comments/<sha256>/     书友圈（`data:ai` 的同步扩展，见 §5.6）：p<n>.json 每 16 章一个生成结果包，memory.json 故事记忆
```

分段格式（JSON，UTF-8）：

```json
{"format":"zenread-sync-segment","version":1,"device":"<uuid>","createdAt":1764200000000,
 "records":[
  {"kind":"book","id":"<sha256>","updatedAt":…,"device":"…","data":{"title":"…","author":"…","format":"EPUB","createdAt":…}},
  {"kind":"progress","id":"<sha256>","updatedAt":…,"device":"…","data":{"location":"epubcfi(…)","progress":0.42}},
  {"kind":"annotation","id":"<uuid>","updatedAt":…,"device":"…","data":{"book":"<sha256>","type":"HIGHLIGHT","cfi":"…","text":"…","chapter":"…","color":"F6C945","note":"…","position":0.3,"createdAt":…}},
  {"kind":"annotation","id":"<uuid>","updatedAt":…,"device":"…","deleted":true}
 ]}
```

### 5.3 合并规则

- 每行（`kind/id`）最后写入者胜：比较 `updatedAt`；相同时墓碑优先；内容相同视为一致；否则依次比较 `device`、规范化 JSON，保证每台设备选出同一个赢家。
- 标注的墓碑永远胜出（离线编辑不会复活已删除的标注；重新标注会生成新 uuid）。书籍是普通 LWW，所以删除后重新导入同一文件会恢复。
- 两台设备独立标注了同一范围（同书、同类型、同 CFI，uuid 不同）时，保留较新的（再比 uuid），另一条在所有设备上写墓碑。
- 未知 `kind` 的记录（来自更新的版本）照常参与合并和压缩，但不应用到本地。
- 应用远端记录时在一个事务里与当前本地行再比较一次，同步期间的本地修改不会被旧数据覆盖。

### 5.4 写入安全

- 分段内容寻址、只增不改，多台设备并发发布无需锁或 CAS；读取时校验 SHA-256，校验过的分段缓存在本机 `noBackupFilesDir/sync/<账号哈希>/segments/`，不再重复下载。
- WebDAV 写入先 PUT 到同目录的 `.zenread-<uuid>.part`，再 MOVE 到目标名（服务器不支持 MOVE 时退回直接 PUT）；S3 的 PUT 本身是原子的，并带签名的 `x-amz-content-sha256`，服务器会拒收损坏的上传。
- 分段超过 32 个时压缩：先发布包含全部记录（含墓碑）的新分段，再只删除本次读到的旧分段；并发发布的分段不会被删。读者遇到被删除的分段（404）会重新列目录。
- 书籍文件按需下载，下载到临时文件并校验 SHA-256 后再改名。任何一步中断，下次同步都会根据当前状态重新计算缺什么。

### 5.5 调度

`SyncScheduler` 也监听各同步扩展的 `changes`，与主库变化同样去抖。

注：阅读统计（v4 的 `reading_sessions`、`book_finishes`，见 §14）暂不参与同步，也不在 `SYNCED_TABLES` 中，写入不会触发同步；两张表都留了 `uuid` 列，以后可作为同步 id。

`SyncManager` 用进程内互斥锁保证同一时间只有一次同步。WorkManager（均要求联网）：每小时一次、本地修改后 90 秒去抖（`ChangeDebounce`：修改时重置计时，但最多每 15 秒重置一次，且最晚在第一次修改后 5 分钟同步——听书每隔几秒就保存一次进度，每次都重置会让 WorkManager 不停重排，持续听书时也永远等不到同步）、应用启动后 5 秒、同步进行中数据库有变化时之后再补一次；除了每小时那次，其余都是 `SyncTrigger.PENDING`：如果本进程里已经有一次同步（多半是回到书架时那次）在最后一次本地修改之后开始并且成功，就直接跳过（`SyncedChanges`），不再重复列一遍远端；设置页的「立即同步」直接在应用作用域运行。坚果云的自动同步间隔至少 10 分钟，并在本机限制每 30 分钟 480 次请求；任何服务器返回 429/503 后按 Retry-After 或指数退避暂停。`SyncInitializer`（androidx.startup）在第一个 Activity 创建时启动调度，不改 `Application`。

### 5.6 同步扩展

其他模块通过 `SyncExtension`（`data:sync`，用 `@Binds @IntoSet` 加入集合）把自己的数据挂到同一次同步里，`data:sync` 不依赖这些模块：

- **记录**：扩展声明自己的记录种类（不能与内置种类重名），与书库记录一起进同一个日志、按 §5.3 合并；赢家由扩展自己应用。旧版本保留这些记录但不应用。
- **文件**：日志步骤之后，引擎给每个扩展一个限定在 `ZenRead/v1/<name>/` 的 `SyncFolder`，扩展自己决定上传、下载什么。文件列表里的版本（ETag，没有时用大小 + 修改时间）由扩展记在本地，没变的文件不再读取。

目前只有书友圈（`CommentsSync`，docs/ai-comments.md §16）：每本书的开关 `aicommentbook`、每条评论的赞和隐藏 `aicommentmark`、读者的马甲改动 `aicommentpersona` 走日志；生成好的章节和故事记忆走文件。

### 5.7 扫码连接网页版

`data/sync` 的 `pairing` 包把已保存的 WebDAV 账号交给网页版（`web/README.md`「扫码连接」），界面是 `feature:settings` 的 `WebPairingScreen`：

- `WebPairing.check()` 先问服务器浏览器会问的问题：对 GET、PROPFIND、PUT、MOVE 各发一次不带密码的预检，再带密码读一次 `manifest.json`。S3、`http://`、没有放行跨域、只支持 Digest 等情况到此为止，不打开相机。请求同样受 `WebDavRequestPolicy` 限制。
- `PairingMessage.kt` 按二维码里的公钥加密（ECDH P-256、HKDF-SHA256、AES-256-GCM），格式和 `web/src/pairing/message.ts` 相同，共用样本 `web/test/fixtures/pairing/v1.json`。只接受 `https://zenread.magcraft.cn` 的二维码；调试版在 WebDAV 地址是 localhost 时改为接受本机网页版。
- 发送前验证锁屏（`core:designsystem` 的 `rememberScreenLockCheck`，和私密书架共用）。相机用 CameraX，识别用 ZXing，不依赖 Google 服务；画面不保存。

## 6. AI 与 RAG

- LLM：统一的 `ChatProvider` 接口，覆盖 OpenAI 兼容（含 DeepSeek 等）、Anthropic、Gemini，使用 OkHttp + SSE 流式输出。不引入 langchain。
- RAG：章节文本由 foliate-js 抽取 → 分块 → 向量化（本地 ONNX 或在线 embedding API）→ 存入 SQLite（向量以 BLOB 保存，小规模直接暴力余弦检索；混合检索加 FTS5）。索引任务放在 WorkManager 中执行。
- 技能（总结、解释、角色分析…）的提示词从上游 `readany_skills.dart` 迁移成资源文件。

**阶段 5 实现说明**（`data:ai`）：

- 对外 API 是 `ChatClient`（`stream` / `complete` / `embed` / `isConfigured`），翻译等功能直接复用；设置页另用 `ProviderAdmin`（拉取模型列表、测试对话模型 `test`、测试向量模型 `testEmbedding`）。
- 默认对话模型和向量模型各是一个独立的 `ModelRef`（服务商 id + 模型名），向量模型可以来自另一家服务商（如对话用 DeepSeek、向量用 SiliconFlow）。设置页对两者分别「先选服务商、再选模型」，服务商列表里没有的模型名可以当场输入，由 `AiSettings.withModel` 写回该服务商的模型列表。不支持向量的协议（Anthropic，`ProviderKind.supportsEmbeddings = false`）不出现在向量服务商里。换了向量模型后，旧索引的向量不再参与检索（`BookRetriever` 只用产生这些向量的模型查询），设置页会提示重建。
- 对话记录存 `ai.db`；索引存 `ai_index.db`，用 `BundledSQLiteDriver`，因为平台 SQLite 不保证带 FTS5（bundled 版已确认启用 FTS5）。分块 id = `bookId * 1_000_000 + ordinal`，同时作为 FTS5 的 rowid。中文按单字 + 二元组写入 FTS5，不需要分词器。
- 全书文本由 `BookTextExtractor` 在离屏 WebView 中以普通阅读模式打开书，轮询到 `reader.view.book` 就绪后，逐个 section 调用 `createDocument()`，并用 `view.getCFI(index, range)` 为每个段落生成 CFI（与 foliate-js 搜索结果的做法一致），所以引用能直接跳转。不依赖页面渲染完成。
- 索引任务放在 WorkManager 中执行，通过 Hilt EntryPoint 获取依赖，不改应用的 WorkerFactory；任务被系统中断后会从已保存的分块和向量处续跑。

## 7. 路线图

| 阶段 | 内容 | 完成标志 |
|---|---|---|
| 0 骨架 | 多模块工程、约定插件、M3 Expressive 主题、导航框架 | 能编译运行，可在三个主标签页间切换 |
| 1 能读 ✅ | 书籍导入、书架、foliate-js 宿主与 JS 桥、翻页、目录、排版设置、阅读进度 | 能打开 EPUB 和 PDF 并记住阅读位置（已在 API 36 模拟器上验证）。TXT 在导入时转换为 EPUB，见 §20 |
| 2 标注 ✅ | 选区菜单、高亮、笔记、书签、笔记页、导出 | 标注重启后仍在，能导出 Markdown（已在模拟器上验证） |
| 3 听书 | 系统 TTS、Edge TTS、在线 TTS，Media3 通知 | 锁屏后能继续朗读，并能在通知栏控制 |
| 4 翻译 | 选区翻译、段落对照翻译 | 可配置多个服务商 |
| 5 AI | 对话、技能、RAG 索引与检索 | 能针对整本书提问并给出引用位置 |
| 6 同步 | 同步引擎、WebDAV、S3、冲突处理 | 两台设备之间能同步进度、标注和书籍（单元测试覆盖两台设备经 WebDAV / S3 模拟服务器收敛；真机待验证） |
| 7 收尾 | 性能、无障碍、平板适配；~~删除 Flutter 代码~~ ✅ | 发布 release（v0.1.0 已发布） |

## 7.1 并行开发约定（阶段 3–6）

阶段 3–6 由多个子代理在各自的 git worktree 中并行开发，最后统一合并。为减少冲突：

- **各管各的模块**：TTS → `data:tts`，翻译 → `data:translate`，AI → `data:ai`，同步 → `data:sync`。各阶段的设置页放在 `feature:settings` 中，按领域分子包，例如 `com.zenread.feature.settings.tts`。
- **公共部件已经备好，不要另起炉灶**：HTTP 用 `core:network` 注入的 `OkHttpClient` / `Json`（需要不同超时就用 `newBuilder()`）；API Key 和密码一律存入 `core:datastore` 的 `SecretStore`；普通偏好用各自模块的 DataStore 文件。
- **主数据库**（`ZenReadDatabase`）只允许同步阶段修改（升到 v3）。其他阶段需要持久化时，在自己的模块里建独立的 Room 数据库，例如 AI 索引放在 `ai_index.db`。
- **共享文件只做追加**：`settings.gradle.kts`、`libs.versions.toml`、`ZenReadApp.kt` 里设置分类的 `when` 分支、阅读页的 `SelectionMenu` 按钮、`ReaderController` / `ReaderEvent` 的新方法和新事件，都只追加，不重排、不改动别人的代码。阅读页的新界面写在新文件里。
- **不连设备**：不使用 adb、模拟器或真机，设备验证由合并方统一做。纯逻辑要写单元测试，最后必须让 `./gradlew :app:assembleDebug test lintDebug` 全部通过。
- 多个构建会同时运行，请加参数控制资源：`./gradlew --max-workers=2 -Dorg.gradle.jvmargs=-Xmx2g -Pkotlin.compiler.execution.strategy=in-process …`

## 8. 构建

需要 JDK 17 以上，以及 Android SDK Platform **37.2**（Compose BOM 2026.11 要求 compileSdk ≥ 37.1）和 Build-Tools 37。`targetSdk` 仍为 36，`minSdk` 为 26。

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```

正式版签名读取仓库根目录的 `key.properties`（不进 git，字段为 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`）。没有这个文件时，`assembleRelease` 产出未签名的 APK。

## 9. 许可证

本项目复用了 foliate-js（MIT），并参照 ReadAny（GPL-3.0-or-later）的代码移植逻辑，因此整体仍以 **GPL-3.0-or-later** 发布。保留根目录下的 `LICENSE`、`LICENSES/`、`NOTICE` 和 `UPSTREAM.md`。移植过来的文件在文件头注明来源路径。

## 10. 听书（阶段 3）

- **模块**：`data:tts`。引擎接口 `TtsEngine`（`speak` 挂起到读完，取消即静音）有三个实现：系统 `TextToSpeech`（`SystemTtsEngine`）；Edge 与 OpenAI 兼容服务都实现 `SpeechSynthesizer`，由 `OnlineTtsEngine` 统一做预取（当前句起最多 3 句）和播放（内部 ExoPlayer 播 MP3）。Edge 的 `Sec-MS-GEC` 令牌移植自上游 `edge_tts_token.dart`（edge-tts 7.3.0，LGPL-3.0-only），用上游的测试向量校验。
- **自动选择引擎**（默认）：`TtsSettings.autoEngine` 为真时不用手选的 `engine`，而由 `TtsEngineFactory.candidates` 按 `AutoEngineOrder` 排出候选：有网（`NetworkStatus`：有 `VALIDATED` 的网络）时 Edge → 已下载的离线语音 → 系统；没网时离线 → 系统 → Edge（以防网络判断有误）。OpenAI 要密钥、可能收费，不参与。会话用第一个候选开始；朗读出错时 `handOver` 换下一个候选，用当前句的 CFI 重新放置游标（在线引擎按段、其他按句，单位会变），接着读，播放条显示几秒「已改用离线语音」之类的提示（`TtsNotice`）；候选用完才像以前一样暂停并显示错误。网络错误只算暂时失败，其他原因（HTTP 拒绝、引擎不可用、语音包缺失）本次会话不再尝试该引擎。每到新的一章重新计算候选，若排在前面的引擎又可用（如网络恢复）就换回去。设置页的试听和划线回顾按同样的顺序尝试。迁移：DataStore 里从没存过 `engine` 的安装（从未改过听书设置）默认开启自动，改过的保持原来的引擎。
- **选声音**：设置页和阅读页播放条都用 `feature:ttsvoices` 的 `VoiceChoices`（与 `feature:fonts` 一样，是两个界面共用的组件库，是「feature 之间互不依赖」的例外）。目录是 `TtsVoicePresets`：6 个 Edge 普通话音色，以及小雅、Kokoro 女声 / 男声和系统语音。选在线声音会打开自动模式并设 `edgeVoice`；选本机声音关闭自动、固定为离线或系统引擎（选它意味着不要联网）。未下载的离线声音点按即下载，下载完自动选上。`TtsVoicePresets.selected` 从设置反推当前声音，在高级设置里选的其他音色显示为「高级设置里选的声音」。选择后调用 `TtsPlaybackController.reconfigure`：重新读设置、必要时换引擎，并从当前句重新开始，所以朗读中换声音立刻生效。设置页把引擎、全部音色、离线语音包和 OpenAI 收进默认折叠的「高级设置」。
- **按书籍语言选声音**：书没有可靠的语言标记（TXT、网页文章），所以会话开始放好游标后取前 12 段（或句）文字，由 `BookScript.detect` 数字符判断：有不少假名为日文，谚文为主为韩文，汉字数不少于拉丁字母的三分之一为中文（中文书里夹英文单词仍算中文），否则英文常见虚词（the、and、of…）占拉丁单词 12% 以上为英文（重音字母分不清法文和带外来词的英文），其他（法文、德文、西里尔等）为 OTHER；字母少于 20 个不判断。`TtsSettings.speechParams` 按 `LanguageVoices` 换声音：Edge 换成该语言、与所选声音同性别的音色（英文和 OTHER 用 Emma / Andrew Multilingual，日文 Nanami / Keita，韩文 SunHi / InJoon），已是该语言或 Multilingual 的音色保留；Kokoro 读英文换成它的英文音色，小雅不变；系统引擎丢掉所选音色、按语言 `setLanguage`；OpenAI 音色本就多语言，不变。性别取自声音目录或离线音色表，未知按女声。开关 `matchBookLanguage` 默认开。划线回顾按划线文字本身判断。
- **离线语音包导入**：应用内从 GitHub 下载慢或失败时，设置页（高级设置 › 离线语音包）每个未装的包有「浏览器下载」（打开 `pack.url`）和「导入文件」（系统文件选择器）。`OfflineModelStore.import` 与下载走同一条安装路径：流式解包到 `.partial/`、校验整个归档的 SHA-256、改名就位，所以导入的文件同样可信；不用解压。导入时校验不符、不是 bzip2 归档，或第一个文件不在该包的根目录下（`PackArchive.ForeignArchive`，读到第一个条目就报错，不用读完整个文件）都报 `WRONG_FILE`（选错了文件）；导入中的进度显示「正在导入」。选声音列表和播放条在下载失败时指向这里。
- **离线语音提议**：自动模式没网时退到系统语音，很多手机效果差甚至没有中文。`OfflineVoiceOffer` 在自动会话用上系统引擎时把 `offline_offer` 记为 DUE（已装任一离线包则不记），之后某次自动会话用上 Edge（有网，适合下载）时，播放条提议下载 14 MB 的小雅，只问一次：下载或「不用了」都记为 DONE；下载失败记回 DUE，下次再问。下载中卡片显示进度，可隐藏（下载继续，设置页可见）。装好后控制器把 OFFLINE 插到正在进行会话的候选里系统引擎之前（`AutoEngineOrder.withOfflineVoice`），离线引擎按已装包解析音色，不用改设置。不随 APK 内置：一直在线的读者用不上，且小雅训练数据仅限非商业使用。
- **Edge 重试**：Edge 偶尔断开连接或一轮没有返回音频（多语言音色较常见），`EdgeTtsClient` 对这类 IO 错误先原地重试一次，仍失败才报 NETWORK，避免自动模式为一次偶发失败把整章换成别的引擎。超时不重试。
- **系统引擎**：`TtsSettings.systemEngine` 存引擎包名，`SystemTtsEngine` 用 `TextToSpeech(context, listener, 包名)` 绑定它，所以装了 MultiTTS、TTS Server 这类第三方引擎后，可以在设置页直接选用，不必改系统设置；为空时跟随系统设置，选中的引擎被卸载时 `TextToSpeech` 自己回退到系统默认。已安装引擎用 `PackageManager.queryIntentServices(TTS_SERVICE)` 列出（不绑定服务，依赖清单里的 `<queries>`），系统默认引擎读 `Settings.Secure.TTS_DEFAULT_SYNTH`。音色名属于某个引擎，所以换引擎时清空 `systemVoice`；设置页的音色缓存、划线回顾 `ReviewSpeaker` 的引擎缓存都按「类型 + 包名」区分。
- **替换规则**：`TtsReplaceRule`（查找、替换为、是否正则、是否启用）以 JSON 存在 `tts_settings` 的 `replace_rules`，按列表顺序应用，每条作用于上一条的结果。`TtsPlaybackController` 在交给引擎前用 `TtsTextRewriter` 改写当前句和预取的句子，页面始终拿原文（高亮、CFI 不变）；改写时记录每个字符对应的原文位置，系统引擎回报的字符偏移经 `RewrittenText.sourceOffset` 换算回原文再跟读，插入的字符对应被替换文字的开头。改写后无可读内容的句子直接跳过。字面规则用 `Pattern.quote` / `Matcher.quoteReplacement`，正则规则沿用 Java 的 `$1` / `${name}` 语法；编辑时校验，运行中仍出错的规则跳过。规则只在一个句子（段落模式下是一段）内匹配。划线回顾的 `ReviewSpeaker` 也应用同一套规则。
- **内置规则**：`BuiltInTtsRules` 是随应用提供的正则规则（跳过注释编号、网址、表情、连续符号，不读波浪号和星号，合并重复标点；默认关闭的有数字范围读作「到」、括号注释、作者的话），在自定义规则之前按目录顺序应用。只能开关不能编辑：用户的选择以 id → 是否启用的 JSON 存在 `builtin_rules`，没选过的用默认值，所以以后新增的内置规则会按默认值生效。所有内置规则都保留数字之间的符号（`2*3`、`3~5`），用例见 `BuiltInTtsRulesTest`。
- **文本来源**：沿用上游做法，句子由 foliate-js 的朗读游标提供（`ttsHere` / `ttsFromCfi` / `ttsNext` / `ttsPrev` / `ttsCollectDetails`），游标只由播放循环推进，预取只“看”不动。`evaluateJavascript` 不能等待 Promise，所以 `ReaderController.evaluateAsync` 让脚本把结果通过宿主专用的 `zenAsyncResult` 回调送回，由 `ReaderBridge` 在监听器里直接完成对应的 Deferred。在线引擎开启段落模式（`ttsSetParagraphMode(true, 240)`），系统引擎按句。
- **会话**：`TtsPlaybackController`（单例，全部在主线程）负责播放循环、音频焦点（暂时失去焦点后自动恢复，被其他应用接管时不恢复）、拔耳机暂停、唤醒锁和定时关闭；`TtsPlaybackService`（Media3 `MediaSessionService`）把它包装成 `SimpleBasePlayer`，通知栏、锁屏和耳机的上一首/下一首映射为上一句/下一句。偏好存在独立的 DataStore 文件 `tts_settings`，OpenAI 密钥存在 `SecretStore` 的 `tts.openai.apiKey`。
- **息屏后继续朗读**：WebView 是唯一的文本来源，所以靠前台媒体服务保住进程；应用从不调用 WebView 的 `onPause` / `pauseTimers`，JS 照常执行。进入后台时调用 `ttsSetBackground(true)`，页面不再绘制高亮和翻页，只推进游标；foliate-js 跨章时用 `createDocument` 离屏解析下一章（EPUB、MOBI、FB2、PDF 都支持），不依赖布局和 `requestAnimationFrame`。朗读期间把渲染进程优先级设为 `IMPORTANT`，不可见时也不降低。进度由 `onTtsProgress` 保存，因为后台页面不会触发 `onRelocated`。
- **已知限制**：~~退出阅读页会停止朗读~~ 退出阅读页后由后台页面接着读，见 §17；旋转屏幕、切换深色模式等配置变更时会话先暂停，新页面就绪后从当前句继续（10 秒内没有重新接上就停止）；从最近任务中划掉应用会停止朗读。系统引擎不会按书籍语言自动选音色，未选音色时使用系统默认音色。

### 10.1 离线神经网络语音

- **引擎**：`TtsEngineType.OFFLINE`，由 `offline/OfflineTtsEngine` 实现，不走在线引擎的 `OnlineTtsEngine` 和 ExoPlayer。按句朗读（`online = false`），不开段落模式。只有一个工作协程，按阅读顺序合成当前句和后面 2 句；跳到前一句时，新的当前句排到最前。`OfflineSynthesizer.stream` 用 `generateWithConfigAndCallback` 一块一块地交出音频（Kokoro 是一个分句，VITS 是整句）。`PcmPlayer` 把每块直接写进一个一直存在的 `AudioTrack`（float PCM，缓冲 250 ms），所以第一块合成好就开始出声，句子之间也不用重新准备播放器（实测句间开销约 50 ms，基本就是 JS 取下一句的时间）。整句播完才返回，所以高亮位置准确。暂停调 `AudioTrack.pause()`。跳句或停止时把这一句的合成任务取消，在下一块的回调里返回 0 让模型停下，并丢弃 `AudioTrack` 里已经缓冲的音频。Android 12 以下的流式 `AudioTrack` 要等缓冲写满才开始播放，`PcmPlayer` 发现播放卡住时会补一段静音。
- **断句**：sherpa-onnx 的 Kokoro 在每个标点处把文本切开，默认每 20 个字（一个汉字算一个词）再切一刀，每段单独推理，所以没有逗号的长分句会从词中间断开。`max_words_in_sentence` 改为 40。VITS 的 `maxNumSentences` 设为 8，让一句话里的各分句一起推理，避免每个分句都读成句末语调。Kokoro 忽略这个参数，保持 1。
- **sherpa-onnx**：没有发布到 Maven Central。`settings.gradle.kts` 用一个只放行该模块的 Ivy 仓库，直接从 GitHub Release 取 `sherpa-onnx-static-link-onnxruntime-<版本>.aar`（静态链接 onnxruntime，每个 ABI 一个 `.so`），版本固定在 `libs.versions.toml`。sherpa-onnx 通过 JNI 按字段读取配置对象，`data:tts/consumer-rules.pro` 保留整个包。合成回调由 JNI 按 `invoke([F)Ljava/lang/Integer;` 这个签名查找，D8 脱糖后的 lambda 没有这个签名，进程会直接 abort。所以回调写成具名类 `ChunkCallback`，用 keep 规则保留，并由 `ChunkCallbackTest` 检查签名。
- **APK 体积**：应用只打包 `arm64-v8a`（不支持 32 位手机，它们装不上 APK），debug 额外打包 `x86_64` 供模拟器使用；`-Pzenread.extraAbis=x86_64` 可以让 release 版也跑在模拟器上做冒烟测试。`jniLibs.useLegacyPackaging = true` 让 `.so` 在 APK 里压缩存放。
- **语音包**：`OfflineVoicePacks` 是唯一的目录，每项固定 URL、大小和 SHA-256。Kokoro-82M v1.1-zh int8（103 个音色，下载 147 MB）和 Piper 小雅 int8（1 个音色，下载 14 MB）。`OfflineModelStore` 边下载边解压（commons-compress 的 bzip2 + tar，`PackArchive`），同时计算整个压缩包的 SHA-256；解到 `files/tts-models/<id>.partial/`，校验通过后改名为 `<id>/`，所以存在的包目录总是完整的。只解出 `archiveRoot` 下的文件，跳过链接、越界路径和 `skippedPaths`（Kokoro 的 espeak-ng 数据、jieba 词典和英式英语词典在 sherpa-onnx 2 中用不到，约省 40 MB）。下载在单例的作用域里进行，离开设置页也会继续；进程退出后留下的 `.partial` 在下次启动时清理。
- **加载与释放**：同一时间只加载一个模型（Kokoro 约占 200 MB 内存，加载约 1 秒）。所有 native 调用由一把 `Mutex` 串行。播放会话结束 2 分钟后释放模型；删除语音包前先释放。音色 id 为 `<包 id>/<speaker id>`；未设置或所在的包已删除时，用第一个已下载包的默认音色，设置页显示同样的回退结果。Kokoro 不支持音调。
- **实测速度**：在桌面 CPU（i5-14600KF）上用 sherpa-onnx 的 Python 包测试，Kokoro 4 线程 RTF 约 0.5，1 线程约 0.8，线程数增加几乎不提速；小雅约 0.12。模拟器上 Kokoro 为 0.7–0.9，小雅约 0.15。手机 CPU 比桌面慢，Kokoro 在多数手机上可能接近或超过实时，这时按块播放能让第一句更早出声，但跟不上的部分仍然会在句中或句间停顿；小雅在手机上应该足够快。真机还没测。

## 11. 阅读字体

- 模块：`data:fonts`（字体目录、导入校验、按需下载、删除、写入阅读设置）；`feature:fonts`（字体选择器界面，嵌入阅读页排版面板的「字体」行和「设置 → 阅读」页，没有自己的导航入口）。`feature:fonts` 是供这两个界面复用的组件库，是「feature 之间互不依赖」的例外（另一个例外是 `feature:quotecard`，见 §18）。
- 选择以 `ReaderFont` 的 id 存进 `ReaderSettings`：`book`（跟随书籍，默认）、`system:serif|sans-serif|monospace`、`bundled:<文件名>`、`file:<文件名>`。`ReaderFontStyle` 把它换算成 foliate-js 的 `fontName` / `fontPath`；西文字体对应 `englishFontName` / `englishFontPath`，借助 `unicode-range` 只覆盖拉丁字符。
- 导入和下载的文件放在 `filesDir/fonts/`，文件名是内容 SHA-256 的前 16 位加扩展名，用户的原文件名不会进入文件系统；显示名称记在 `filesDir/fonts-index.json`。页面通过 `/fonts/<文件名>` 读取已安装字体，通过 `/fonts/bundled/<文件名>` 读取 APK `assets/fonts/` 中的内置字体；只接受单段、合法的字体文件名。
- 只内置 65 KB 的 Atkinson Hyperlegible Next。中文字体体积大（11–14 MB），改为按需下载，链接固定到具体提交并校验 SHA-256。上游 Flutter 自带的思源宋体是裁剪过的子集，却仍沿用保留字体名，不符合 OFL，因此不带。
- `reader-fonts.js` 有一处本地修改，见 `reader/engine/src/main/assets/reader/UPSTREAM.md`。

## 12. 动效

所有转场和弹出动画都来自 `core:designsystem` 的 `ZenMotion`，不要在各功能里另写。

- **页面转场**：根导航栈是「主页 → 阅读页 / 设置详情」。推入和返回用 Material 共享 X 轴（滑动 30dp）；手势返回用同一套动作，再加上离开页面缩小到 90%；主页内切换标签用淡入穿越。底部导航栏属于主页，会随主页整体滑走，因此阅读页在打开过程中不会因导航栏消失而改变尺寸、触发重新分页。
- **曲线**：位移用主题 `MotionScheme` 的 Expressive 弹簧。淡入淡出用 Material 的短时长：旧内容 90 ms 内淡出，新内容随后用 210 ms 淡入，避免默认 700 ms 交叉淡化那种两层半透明叠在一起的生硬感。
- **弹出元素**：阅读页顶栏和底栏、听书条用 `enterFromTop` / `enterFromBottom`；选区菜单和标注菜单用 `popIn` / `popOut`，状态清空后由 `rememberLastNonNull` 保留内容，直到退场动画结束；可折叠区块用 `expand` / `collapse`；阅读页正文在 foliate-js 排版完成后淡入。
- **返回时让点击穿到下层页面**：返回时，`NavDisplay` 把离开的页面放在上层，要等整个转场停稳才移除。用 Expressive 弹簧大约要 0.6 秒，而离开的页面 90 毫秒就已经淡出看不见了。这段时间里它的 Scaffold 和 Surface 会拦下所有点击：下面的页面看起来已经可以点，却要点第二下才有反应，第一下还可能按到离开页面上看不见的按钮（实测曾误切成浅色主题）。Compose 的命中测试停在最上层、手指下有触摸处理的那一层，所以离开的页面不能留下任何触摸处理。为此，`app` 的 `releasePoppedEntries` 包装了 `entryProvider`：页面不在返回栈里（返回已生效）之后，等 `ZenMotion.EXIT_FADE_MS` 加一帧余量，就不再组合它的内容。被弹出页面的状态本来也会丢弃。预测性返回手势进行中，页面仍在返回栈里，所以手势取消后页面原样保留。实测（模拟器）：返回后点击无效的时间从约 0.6 秒缩短到约 0.1 秒，此时下层页面还没开始淡入。
- **原位替换**：顶栏标题和搜索栏互换用 `SearchableTopBar`（`switchBars`：淡入穿越，占用的高度同时平滑变化，下面的列表跟着滑动而不是跳动）；播放 / 暂停、书签开关这类图标用 `SwapContent`（`swapIcon`）。
- **侧滑面板和遮罩**：阅读页目录用 `enterFromSide` / `exitToSide`，不回弹（回弹会在面板和屏幕边缘之间露出缝）；没有形状的遮罩用 `appear` / `disappear`。
- **列表增删和重排**：书架、笔记、目录的行都有稳定的 `key` 并加 `animateItem`。会被别的行穿过的行要有不透明背景，否则移动途中两行文字会叠在一起（目录展开一卷时就是这样）。
- **书架的每个文件夹是一页**：进入和返回文件夹用页面转场的 `forward` / `back`，每页各自保存滚动位置；从书架打开文件夹总是从顶部开始，返回时停在原来的位置。
- **搜索和筛选后回到顶部**：懒加载列表会跟住第一个可见的条目，清空搜索时，重新出现在它上面的内容会落在屏幕外。会过滤或排序的列表用 `StayAtTop`：条件变了回到顶部，原本就在顶部的留在顶部。
- **再次点当前标签**：`HomeScreen` 通过 `LocalTabReselected` 通知当前页，页面用 `OnTabReselected { returnToTop(…) }` 滚回顶部并展开大标题；书架在文件夹顶部时再点一次回到最外层。新的标签页也要接上。
- **触感**：只在越过阈值时给一下（订阅卡片滑到松手就生效的位置、拖动进度跨章、快速滚动换章）。`combinedClickable` 长按自带震动，不要再手动触发一次。
- **小浮层的退出**：选区菜单、「返回 N%」、前情提要提示用 `popIn` / `popOut`。`popOut` 的缩放动画和淡出用同一个不回弹的快速规格，所以浮层看不见时退出动画也已结束，不会在原位置继续挡住下层的点击。原来用带回弹的弹簧，淡出后还会挡约 0.2 秒。

## 13. 外观与关于

- **偏好**：`core:model` 的 `AppearanceSettings`（`ThemeMode` 跟随系统 / 浅色 / 深色、`dynamicColor`、`ThemeAccent` 预设色、`DarkStyle` 深色样式），存在独立的 DataStore 文件 `appearance_settings`，由 `core:datastore` 的 `AppearanceSettingsRepository` 读写。键值映射在 `AppearancePreferences`，未知值回落到默认值，有单元测试。旧版的布尔键 `pure_black` 在读取时映射为 `PURE_BLACK`，下次写入时删除。
- **主题**：`ZenReadTheme(darkTheme, dynamicColor, darkStyle, accent)`。动态取色只在 Android 12+ 生效；关闭或不支持时用 `accentColorScheme(accent, dark)`。六套预设配色（青绿、蓝、紫、玫红、琥珀、绿）用 `@material/material-color-utilities` 0.3.0 的 `SchemeTonalSpot`（对比度 0）从种子色生成，生成结果作为常量写进 `Color.kt`，运行时不依赖取色库。`AccentColorSchemeTest` 检查每组文字与底色的对比度不低于 4.5。青绿就是原来的默认配色。`core:designsystem` 因此依赖 `core:model`。
- **深色样式**：`DarkStyle` 只在应用处于深色时生效。`STANDARD` 是 Material 的色调深色；`PURE_BLACK` 把背景换成黑色、保留主题色；`AMOLED` 改用 `AmoledColor.kt` 里固定的灰阶配色，不受主题色和动态取色影响：背景和低层容器为 #000000，卡片等高层容器只比黑色略亮以保留轮廓，强调色全部为灰色，正文调暗为 #CCCCCC，`surfaceTint` 为黑色以关闭色调高程叠加。`AmoledColorSchemeTest` 检查背景纯黑、没有色相、文字对比度达到 AA。`isAppAmoled()` 告诉阅读页当前是否为 AMOLED：此时 `ReadingTheme.AUTO` 解析为新增的 `BLACK` 页面（#000000 底、#A0A0A0 字），双语对照的强调色也换成更暗的蓝。两种黑色样式下，3 键导航栏的遮罩和窗口背景同样改为黑色。
- **深浅色以应用设置为准**：`ZenReadTheme` 通过 CompositionLocal 提供 `isAppInDarkTheme()`，应用内用它代替 `isSystemInDarkTheme()`。阅读页的「自动」主题，以及退出阅读页时恢复的系统栏图标颜色，都改用它。
- **启动不闪**：`ZenReadActivity` 在 `setContent` 之前用 `runBlocking` 读一次外观偏好（文件很小，之后 DataStore 从内存返回），首帧就是用户的主题。系统栏图标颜色跟随应用的深浅色：深浅色改变时重新调用 `enableEdgeToEdge(SystemBarStyle.auto(...) { dark })`。系统启动窗口（Android 12+ 的启动画面）仍按系统深浅色绘制，应用进程无法控制。
- **应用语言**：跟随系统 / 简体中文 / English，通过 `AppCompatDelegate.setApplicationLocales` 设置。语言由平台保存，不在 DataStore 里另存一份：Android 13+ 存在系统的按应用语言设置里（用户也可以在系统设置中更改，页面上有入口）；更早的版本由 AppCompat 的 `AppLocalesMetadataHolderService`（`autoStoreLocales`）保存。为此 `ZenReadActivity` 改为继承 `AppCompatActivity`，窗口主题改为 `Theme.AppCompat.DayNight.NoActionBar`。`res/xml/locales_config.xml` 声明 `en`、`zh-CN`，新增语言时与 `AppLanguage` 一起改。`AppLanguage.fromTags` 只看第一个标签：任何中文标签都对应简体中文，应用没有的语言视为跟随系统。
- **关于页**：图标、名称、版本号通过 `PackageManager` 读取；许可证为 GPL-3.0-or-later；上游项目链接用系统浏览器打开。「开源许可」是新的导航键 `AboutLicensesKey(componentId)`：`componentId` 为空时显示组件列表，否则显示该组件的许可全文。二级页面因此也由 `NavDisplay` 管理，与预测性返回一致。组件清单在 `OpenSourceComponents`。许可全文放在 `feature:settings` 的 `assets/licenses/`（GPL-3.0、edge-tts 的 LGPL-3.0、Apache-2.0、foliate-js、Anx Reader 和 ONNX Runtime 的 MIT）；Atkinson Hyperlegible Next 的 OFL 直接引用 `data:fonts` 的 `assets/fonts/` 中已有的文件。没有附带全文的组件（如 SQLite）只显示链接。全文按空行分段，段内重新折行后显示（`reflowLicenseText`）。**新增依赖或移植代码时，在 `OpenSourceComponents` 中登记。**

## 14. 阅读统计

- **模块**：`data:stats`（计时器、聚合、`ReadingStatsRepository`）；`feature:stats`（主页「统计」标签）。表和 DAO（`ReadingStatsDao`）在 `core:database`。阅读页只在新文件 `feature/reader/.../stats/ReadingTimeTracker.kt` 里接入，`ReaderViewModel` / `ReaderScreen` 各加了几行调用。
- **计时规则**（`ReadingTimer`，纯 Kotlin，注入 `java.time.Clock`，单元测试覆盖）：
  - 阅读：阅读页处于 RESUMED，且距上次交互不到 3 分钟时计时。交互包括用户翻页（`onRelocated.readingAction`）、选区、点标注、书签和点击呼出菜单；回到前台、停止听书也算一次交互。超过 3 分钟没有交互，这段在「最后交互 + 3 分钟」处结束（这 3 分钟算在内），下一次交互开始新的一段。
  - 听书：朗读状态为 PLAYING 且是这本书时计时，不论前台、后台还是息屏。状态直接取自 `TtsPlaybackController`，不依赖界面生命周期。听书优先于阅读，记为 `LISTEN`。
  - 翻页数：用户翻页且 CFI 变化时加一（滚动模式下同一页内的多次 relocate 不重复计）。
  - 跨午夜：一段在本地午夜处切成两段，各属一天。
- **写入**：`ReadingSession` 每 30 秒把进行中的一段按 `uuid` upsert 一次（进程被杀最多丢 30 秒），一段结束（暂停、空闲、切换模式、退出）时立即写。写入经 `ReadingStatsRepository` 的单一队列在应用作用域中顺序执行，退出阅读页后仍会写完。
- **读完**：阅读页上报进度，仓库判断：进度 ≥ 99%，或到达最后一节的最后一页（要求节数 ≥ 2，否则单节的书一打开就算读完；PDF / CBZ 每页一节，即最后一页）。只记第一次。听书进度（`onTtsProgress`）也参与判断。
- **表结构**（v4，手写 `MIGRATION_3_4`，由 `MigrationTest` 覆盖；外键 `ON DELETE CASCADE`，删书时统计一起删除）：

| 表 | 列 |
|---|---|
| `reading_sessions` | `uuid` 主键、`book_id`、`mode`（`READ` / `LISTEN`）、`started_at` / `ended_at`（UTC 毫秒）、`local_day`（开始时本地日期的 epochDay）、`utc_offset_minutes`、`pages`；索引 `book_id`、`local_day` |
| `book_finishes` | `book_id` 主键、`uuid`（唯一）、`finished_at`、`local_day` |

- **按天统计**：按写入时的 `local_day` 汇总，换时区后历史数据不会挪到别的日子；「今天」按设备当前时区计算（`CurrentZoneClock` 每次读取系统时区）。连续天数：截至今天连续有记录的天数，今天还没读时从昨天往前数。本周从当前语言区域的每周第一天算起。
- **统计页**：概览（今天、连续天数、本周、总时长、读完的书、听书时长）、最近 7 / 30 天堆叠柱状图（阅读用 primary，听书用 tertiary，点按查看某天）、过去 53 周热力图（按 15 / 30 / 60 分钟分 4 档，primary 深浅，可横向滚动，默认停在本周）、按书排行（点击打开该书）。图表都用 `Canvas` 自绘，颜色取自 `MaterialTheme.colorScheme`；切换 7 / 30 天用 `ZenMotion.fadeThrough`。
- **已知限制**：
  - 不同步；换机或重装后统计从零开始。
  - 只能看到 WebView 上报的交互：长时间停在一页、只做系统手势时，3 分钟后会停表；反过来，3 分钟内的发呆会被算进去。
  - 时长按墙上时钟计算，系统时间被手动大幅调整时会多算或少算（时钟回拨不会让已记录的时长变短）。
  - 阅读页之外的听书（§17）由后台页面自己的 `ReadingTimeTracker` 计时；交还给阅读页的一两秒内，两边可能重复计入。
  - 读完只看本机进度；在别的设备上读完后同步过来的进度不会记为读完。
  - 阅读页内暂不显示本书累计时长（可选项，为不打扰阅读没有做；数据已有 `ReadingStatsRepository.observeBookTotal`）。

## 15. 阅读页工具与书架整理

- **书内搜索**：foliate-js 的 `window.search` 已经会逐章返回命中（`onSearch`），原生层以前没接。`ReaderController.search` 通过 `evaluateAsync` 调用它并等到搜索结束（超时 10 分钟）。之所以不用 `onSearch` 判断是否结束，是因为它在最后一章的命中到达之前就会先报一次 `process: 1.0`，结束时还会再报一次。事件带 `requestId`，过时的结果直接丢弃。命中由 foliate-js 画在页面上；`ReaderSearchViewModel` 负责保存结果，结果按章节分组，跨章连续编号。打开一处命中后，页面上会浮出结果条（上一处、下一处、回到列表、结束搜索），结束搜索时调用 `clearSearch()` 清掉高亮。CBZ 没有文字，所以不显示搜索按钮。
- **跳转后返回**：从进度条、目录、搜索结果、笔记或 AI 引用跳转之前，先记下当前位置。规则在 `ReturnPointTracker`（纯 Kotlin，有单元测试）：连续多次跳转只保留第一次跳转前的位置；跳转本身引起的 relocate（跳转后的第一次，以及 1.5 秒内的所有）不算翻页；落地之后用户再翻页，就视为接着读了，返回入口随之消失。菜单打开时，返回按钮在进度卡片上；菜单关闭时，返回入口是一个浮动小条，也可以手动关掉。
- **看图**：接上了 foliate-js 的 `onImageClick`（返回 `data:` 图片和一个画廊令牌）。`ImageViewer` 是全屏 Dialog，先只显示点中的那张图；`bookImageGalleryIndex` 列出全书的图片后，换成可以左右滑动的 `HorizontalPager`，其他图片翻到时再取。支持双指缩放、双击放大（放大到点按的位置）；只有放大后才能拖动，否则滑动交给翻页器。保存用 SAF 的 `CreateDocument`，直接写入原始字节，不需要存储权限。解码时把边长限制在 4096 像素以内。SVG 解码不了，会显示加载失败。
- **屏幕常亮**：`ReaderSettings.screenOnMinutes`，可选跟随系统 / 5 / 10 / 30 分钟 / 一直，默认 10 分钟。`ReaderUiState.interactions` 在每次真实翻页、选区、点标注、加书签、点图和开关菜单时加一，每加一次都重新计时；时间到了就清掉 `keepScreenOn`，之后交给系统自己的息屏时间。
- **音量键翻页**：`ReaderSettings.volumeKeyPaging`，默认关闭。实现方式是包装 Activity 的 `Window.Callback`，在任何 View 之前拿到按键事件，不管焦点在 WebView 还是 Compose 上都有效。按下和抬起都消费掉，所以音量不会变；长按只翻一页。听书时不拦截，音量键照常调音量。弹窗和底部面板有自己的窗口，打开时也不会翻页。
- **书架搜索与排序**：在内存里按书名或作者过滤（忽略大小写），排序方式有最近阅读（默认，与原来的 SQL 排序一致）、书名、作者（没有作者的排在最后）、最近导入、阅读进度。书名和作者用当前语言区域的 `Collator` 比较，中文环境下按拼音排序。排序方式存在单独的 DataStore 文件 `library_settings`（`LibrarySettingsRepository`）里，搜索词不保存。

## 16. 书籍详情页与分组

- **数据库 v5**（`AutoMigration(4, 5)`，由 `MigrationTest` 覆盖）：新表 `book_groups(uuid 主键, name, created_at, updated_at)`；`books` 新增 `group_uuid`（可空）和 `group_updated_at`（默认 0）。一本书只属于一个分组。没有外键，因为同步时书的分组归属可能比分组本身先到；指向不存在的分组的书按「未分组」显示。
- **同步**：新增两种记录。`group`（id = 分组 uuid，data = `{name, createdAt}`，可以是墓碑）。`bookgroup`（id = 书的 SHA-256，data = `{group}`，时钟是 `group_updated_at`，从不写墓碑）。书的分组没有并进 `book` 记录：旧版本会把 `book` 的 data 按自己的 `BookData` 重新编码，未知字段会被丢掉，旧设备的版本又可能在比较中胜出，分组就丢了。旧版本对未知种类的记录只合并、不应用，所以单独一种记录不会被破坏。删除分组时，在同一个事务里写墓碑、清空其中书的 `group_uuid`（时钟取删除时刻），再删除这一行；收到删除的设备只删分组本身，书的新归属由删除方发布的 `bookgroup` 记录带过去。`book_groups` 已加入 `SYNCED_TABLES`。
- **书架**：有分组时，顶栏下方显示一排分组：全部、各个分组、未分组。选中某个分组时，右侧菜单可以重命名或删除它。当前选中的分组存在 `SavedStateHandle` 里，分组被删除后回到「全部」。长按书籍的菜单是：详情、移到分组、删除；「移到分组」对话框里也可以新建分组。过滤和排序都在 `LibraryOrder.arrange` 里（纯函数，有单元测试）。
- **详情页**（`feature:library` 的 `detail/`，导航键 `BookDetailKey`）：封面、书名、作者、所属分组、进度、开始阅读 / 继续阅读按钮；阅读时长和听书时长、开始阅读日期、读完日期、笔记和书签数量、导入时间、格式和文件大小（同步过来但还没下载的书显示「未下载」）。统计用 `BookDao.observeReadingSummary` 直接查 `reading_sessions` 和 `book_finishes`。可以改书名和作者：写入时更新 `updated_at`，通过 `book` 记录按最后写入者胜的规则同步。封面不能改：封面文件只在云端没有时才上传，改了也同步不出去。书被删除（在本机或经同步）后，详情页自动返回。

## 17. 退出阅读页后继续听书

- **做法**：朗读游标在 foliate-js 页面里。所以阅读页关闭时，如果这本书正在朗读（播放中或已暂停），`BackgroundListening`（`feature:reader`，单例）会另开一个不显示的 WebView，按 `BookTextExtractor` 的办法固定为 1080×1920 并完成布局，打开同一本书。朗读会话先从阅读页的页面 `detach(resumable)`，再 `attach` 到这个后台页面，从正在读的那一句接着读。这和旋转屏幕时的交接是同一套机制，只是超时从 10 秒放宽到 30 秒（`detach` 新增了 `timeoutMs` 参数）。再次打开这本书时，`rememberReaderTts` 先调用 `release`：会话从后台页面 detach，后台页面随即关闭；等阅读页就绪后再 attach，同样从当前句继续。
- **后台页面替阅读页做的事**：`onTtsProgress` 时保存进度（收拢成起点 CFI；朗读每秒上报两三次，`BookRepository.saveListeningProgress` 收拢成最多 5 秒写一次库，翻页仍然立即写，读取书籍前先写完积压的位置）；把 `onTtsChapter` 转给通知栏；用自己的 `ReadingTimeTracker` 统计听书时长和是否读完。页面载入后立刻进入 `ttsSetBackground(true)`，渲染进程优先级设为 `IMPORTANT`。会话结束、换成别的书，或渲染进程崩溃时，页面自动关闭并销毁 WebView。
- **迷你播放条**：`ListeningBar` 显示在主页底部，内容有封面、书名、当前章节、播放/暂停和停止。点它会打开这本书，并把会话交还给阅读页。通知栏的入口仍然只是打开应用，回到主页后就能看到播放条。
- **不挡列表**：迷你播放条浮在主页各标签页上面。书架页把它放在新建按钮上方（距底部 96dp），其他页贴近导航栏（16dp），切换标签时位置会动画过渡。`HomeScreen` 用 `onSizeChanged` 量出播放条的高度（播放条收起后高度为 0），把「距底部的位置 + 高度 + 8dp」通过 `core:designsystem` 的 `LocalFloatingBottomInset` 提供给各标签页。书架、笔记、统计和设置的列表用 `floatingBottomPadding(own)` 计算底部留白，取自身原有留白和这个值中较大的一个。这样最后几项都能滚到播放条上方。以前这些项会被盖住，点下去打开的是正在朗读的书：设置页的「关于」那一行不能滚动，一直被挡着一半。
- **已知限制**：后台页面按用户当前的阅读设置打开（包括繁简转换，§24），主题固定为白纸，因为不显示。从最近任务里划掉应用仍会停止朗读。交接要重新打开一次书，大书在低端机上可能会停顿一两秒。这些都还没在真机上验证。

## 18. 书摘卡片

- **模块**：`feature:quotecard`。卡片界面、预览面板、渲染成图片、分享和保存都在这里。笔记页（长按一条笔记 →「分享卡片」）和阅读页（选区菜单、点已有标注弹出的菜单，按钮都追加在最后）都要用，而 feature 之间不能互相依赖，所以和 `feature:fonts`（§11）一样做成供多个界面复用的组件库，没有自己的导航入口，是「feature 之间互不依赖」的第二个例外。没有放进 `core:designsystem`，因为它还带 FileProvider、MediaStore 写入和自己的字符串，不是纯界面组件。对外只有 `QuoteCardContent`（摘文、笔记、章节、书名、作者）和 `QuoteCardSheet`。
- **卡片**：固定按 360 dp 宽、3 倍密度排版（`QuoteCardSize.density`，字体缩放固定为 1），导出图宽 1080 px，与屏幕尺寸和系统字号无关。摘文用系统衬线字体，笔记、作者、章节用系统无衬线字体，不下载字体。四种样式：白纸、深色、主题色（取当前主题的 `primaryContainer`）、暖黄。中文书名自动加《》。
- **长文**（`QuoteCardText`，纯 Kotlin，有单元测试）：按「宽度权重」计长度，汉字等全角字符算 2，其余算 1，同一套阈值对中英文都适用。先去掉空行和多余空格；摘文超过 700（约 350 个汉字）、笔记超过 300 时截断并加「…」，英文尽量在词边界截断。摘文字号按长度分四档（24 / 20 / 18 / 16 sp），越长越小。
- **渲染**：预览面板在固定密度下排版卡片，用 `rememberGraphicsLayer` + `drawWithContent { layer.record { … } }` 录制，再缩小画到面板里，所以预览就是导出的那张图。分享或保存时调用 `layer.toImageBitmap()`，编码成 PNG（硬件位图先复制成软件位图）。
- **分享**：PNG 写到 `cacheDir/quotes/quote-<毫秒>.png`，通过 `QuoteCardFileProvider`（authority 为 `${applicationId}.quotecard`，只开放这个缓存子目录）交给系统分享面板。每次分享前清理旧文件，只留最近 5 张，因为接收方可能稍后才读取上一张。文件名不含书名和摘文。
- **保存到相册**：Android 10+ 用 MediaStore 写到 `Pictures/ZenRead`，不需要权限；Android 8–9 改用 SAF 的 `CreateDocument` 让用户选位置，同样不需要权限。完成后用 Toast 提示。
- **选区菜单**：加上卡片按钮后最多有 8 个按钮，窄屏放不下，按钮行改为 `FlowRow`，放不下时折到第二行，顺序不变。
- **未验证**：没有在设备上看过实际效果（各厂商的中文衬线字体、深色模式下「主题色」样式的观感），由合并方统一检查。

## 19. 阅读目标与年度报告

- **模块**：都在 `data:stats` 和 `feature:stats` 里，没有改表结构。`ReadingStatsDao` 只追加了两个查询：`observeSessionsBetween`（按 `local_day` 取一段日期内的记录）和 `observeFinishedBooks`（读完记录连同书名、封面，按读完时间排序）。
- **目标偏好**：`ReadingGoals`（每日阅读分钟数、每年读完本数，`null` 表示不设，默认都不设），存在独立的 DataStore 文件 `stats_goals`，由 `ReadingGoalsRepository` 读写。键值映射在 `GoalPreferences`：键为 `daily_minutes`、`yearly_books`（整数）；缺失、超出范围（每日 1–1440 分钟、每年 1–999 本）或类型不对都按不设处理；清除目标就删除对应的键。有单元测试。
- **目标进度**（`ReadingGoalStats.progress`，纯 Kotlin）：每日目标按当天阅读加听书的总时长算；本周从当前语言区域的每周第一天算起，未来的日子不计；「今年读完」按读完记录的 `local_day` 所在年份数。
- **统计页**：今天卡片下面是目标卡片：每日目标是一个圆环（今天时长 / 目标）、本周 7 个圆点（实心为达标）和「本周 N 天达标」；年度目标是「今年读完 N / M 本」和进度条。点卡片打开目标对话框：每日可选不设 / 15 / 30 / 60 / 90 分钟 / 自定义，每年可选不设 / 6 / 12 / 24 / 52 本 / 自定义，自定义输入框用 `ZenMotion.expand` / `collapse` 展开收起。没有设目标时只显示一行浅色的「设定阅读目标」。统计页完全没有数据时仍显示原来的空状态，不显示目标入口。目标卡片下面是「年度报告」入口。
- **年度报告**：新导航键 `YearReportKey`（`feature:stats`，`ZenReadApp` 里追加一个 `entry`，`HomeScreen` 多一个 `onOpenYearReport` 参数）。默认显示今年；有数据的年份（阅读记录或读完记录所在的年份，加上今年）多于一个时，顶部用 FilterChip 切换，切换年份用 `ZenMotion.fadeThrough`。所选年份存在 `SavedStateHandle` 里。内容：总时长（阅读 / 听书）、阅读天数、年内最长连续天数、读完几本、最长的一天、每月柱状图（阅读 / 听书堆叠）、24 小时分布（下面汇总早晨 5–12 点、下午 12–18 点、晚上 18–23 点、深夜 23–5 点）、按星期分布、读完的书（按读完顺序）、读得最多的 5 本。点书打开阅读页，和统计页的按书排行一样。图表都用 `Canvas` 自绘（`ReportBarChart`），颜色取自 `MaterialTheme.colorScheme`，点按柱子查看具体数值，再点一次取消。
- **聚合规则**（`YearReports.build`，纯 Kotlin，单元测试覆盖）：
  - 一条记录属于哪一年、哪个月、星期几，都看写入时的 `local_day`，和 §14 的按天统计一致。
  - 时段分布：记录的本地时间 = `started_at` / `ended_at` 加上该记录的 `utc_offset_minutes`，在每个整点处切开，分别计入各个小时（跨午夜的也一样）。
  - 最长连续只在当年之内数，跨年的连续天数在年界处断开。
  - 喜欢的星期、喜欢的时段取总时长最多的一项；最长的一天时长相同时取较早的一天。
  - 读得最多按当年的时长排序，标题、封面取自按书统计的查询。
- **已知限制**：一段记录中途遇到夏令时切换时，切换后的部分在时段分布里会偏一小时。星期分布按总时长比较，一年里出现 53 次的星期几会稍占便宜。报告不能分享或导出图片。

## 20. TXT 导入

foliate-js 打不开 TXT，所以和上游一样，导入时先转换成 EPUB，之后按普通 EPUB 书籍存储（`format` 为 `EPUB`，文件为 `books/<sha256>.epub`）。阅读、同步、AI、统计都不用另做处理。`BookFormat` 里没有 TXT。

- **位置**：`data:library` 的 `com.zenread.data.library.txt`，纯 Kotlin，不依赖 Android，JVM 单元测试覆盖。`BookImporter` 按文件名识别 `.txt`，先把文件复制到本地（转换要读三遍），转换的同时计算 EPUB 的 SHA-256，然后走原来的流程：查重、foliate-js 读元数据、封面、写库。
- **输出必须可重现**：书的全局 id 是存储文件的 SHA-256，所以同一个 TXT 每次转换出的 EPUB 必须逐字节相同，重新导入时才会被认作重复。做法：zip 条目顺序固定；所有条目的时间都是固定的 2000-01-01 12:00（`ZipEntry` 按默认时区换算 DOS 时间，所以这个时刻也按默认时区计算，写出的字段在任何时区都一样）；不写扩展字段；压缩级别固定为 6；`dc:identifier` 是由 TXT 内容的 SHA-256 生成的 UUID；`dcterms:modified` 固定为 2000-01-01。`mimetype` 是第一个条目，不压缩。
- **编码**（`TxtEncodingDetector`，第一遍，同时计算 TXT 的哈希）：有 BOM 就按 BOM（UTF-8、UTF-16LE/BE）；没有 BOM 时，若前 4 KB 隔一个字节就是 0，按无 BOM 的 UTF-16；否则把整个文件按严格 UTF-8（`CodingErrorAction.REPORT`）解码一遍，只校验、不保留文本，出错就用 GB18030（GBK、GB2312 的超集）。不识别 Big5。
- **分行与清理**（`TxtLineReader`、`TxtText`）：`\r\n`、`\r`、`\n` 都算换行。超过 4096 字的行（有的 TXT 一章甚至整本书只有一行）在后半段最后一个句末标点或空格处切开，找不到就硬切（不拆代理对），切出的后续片段不参与标题识别。每行去掉 XML 不允许的字符（制表符以外的 C0 控制符、落单的代理项、U+FFFE/FFFF）以及 C1 控制符和夹在文中的 BOM，再去掉首尾的半角、全角和不换行空格。首行缩进由阅读器自己加。空行丢弃，每个非空行是一个 `<p>`。
- **标题识别**（`HeadingMatcher`，第二遍）：整行不超过 40 字，从行首开始匹配。中文：`第X章 / 回 / 节 / 话`（X 为阿拉伯数字、全角数字或中文数字，可带「正文」前缀）、`第X卷 / 部 / 集 / 篇`、`卷X`、`序章`、`序`、`楔子`、`引子`、`前言`、`后记`、`尾声`、`终章`、`番外…`、`外传…` 等。英文（不分大小写）：`Chapter N`（N 为数字、罗马数字或英文数词）、`Volume / Book / Part N`、`Prologue`、`Epilogue`、`Preface` 等。排除误判：含「。」或以逗号、分号、顿号结尾的行不算；`第一章标题` 这种标记后没有分隔符的，后文不能有句读（排除「第一节课结束后，……」）；`序`、`前言`、`卷一` 这类后面必须是分隔符或行尾（排除「序列号」「前言不搭后语」）；英文行若以句末标点结尾且有四个以上单词，视为句子。
- **取舍**（`ChapterPlanner`）：连续三个以上、之间没有正文的章标题，是文件开头抄录的目录，这些行当作正文；遇到重复的标题就说明正文开始了，到此为止。剩下的标题若平均每章不到 100 字，认为是误判，全部不用。卷是第一级，第一个卷之后的章是第二级，所以目录最多两级。第一个标题之前若有文字，单独成一节，没有标题，也不进目录。超过 5 万个候选直接放弃识别。
- **没有标题时**：全文不超过 15000 字就是一节，以书名为标题；否则约每 10000 字一节（在段落处切），标题为 1、2、3……
- **单个文件的大小**：一章超过 20000 字时，在段落处接着写入下一个 XHTML，后续文件没有标题，也不进目录（foliate-js 会把它们算作前一个目录项）。
- **EPUB 结构**：`mimetype`、`META-INF/container.xml`、`OEBPS/text/00001.xhtml …`（卷用 `<h1>`，章用 `<h2>`）、`style.css`（只让标题居中）、`nav.xhtml`、`toc.ncx`、`content.opf`。章节在第三遍边读边写，目录和 OPF 最后写，所以整个过程不在内存里保留全文。书名取文件名去掉扩展名；文件名形如 `《书名》作者：某某.txt` 时取书名号里的部分，并把作者写入 `dc:creator`（沿用上游）。语言：中日韩字符多于其他字母时为 `zh`，否则为 `en`。
- **实测**：桌面 JVM 上 18 MB 的 GBK 文件（4000 章）转换约 0.4 秒，堆的峰值增量约 30 MB。真机未测。
- **已知限制**：可重现只保证在同一台设备上。zlib 的压缩输出、GB18030 的映射表随系统版本可能不同，在两台设备上分别导入同一个 TXT，可能得到不同的哈希，同步后书架上会有两本。不识别 Big5。识别错的章节可以重新分，见 §41。

## 21. 私密阅读

- **数据库 v6**（`AutoMigration(5, 6)`，由 `MigrationTest` 覆盖）：`books` 新增 `hidden`（默认 0）和 `hidden_updated_at`（默认 0）。
- **同步**：新增 `bookhidden` 记录（id = 书的 SHA-256，data = `{hidden}`，时钟是 `hidden_updated_at`，从不写墓碑）。理由和 `bookgroup` 一样（§16）：不并进 `book` 记录，免得旧版本把未知字段丢掉。
- **哪里看不到私密的书**：
  - 书架上「全部」、各个分组和「未分组」都不显示，书架搜索也搜不到（`LibraryOrder.arrange`）；
  - 笔记页不显示它们的笔记（阅读页里照常可见）；
  - 统计页的按书排行、年度报告的书单和「读完几本」都不算它们：`observeBookTotals`、`observeFinishedBooks`、`observeFinishedCount` 在 SQL 里加了 `b.hidden = 0`。
  - 每天的阅读时长、热力图和连续天数照常计入，因为这些数字不会透露书名。
- **私密书架**：书架右上角菜单 →「私密书架」。默认要先通过系统的锁屏验证（`androidx.biometric` 的 `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`，指纹、面容、PIN、图案、密码都可以）；设备没设锁屏时直接打开。可以在私密书架的菜单里关掉验证，这个设置存在 `library_settings` 的 `private_shelf_locked`。私密书架是否打开只记在 ViewModel 的内存里，不存进 `SavedStateHandle`，进程被回收后恢复时会回到「全部」，不会绕过验证。
- **设为私密 / 取消私密**：长按书籍的菜单，或者详情页里的「私密」开关。
- **已知限制**：
  - 通知栏、迷你播放条和最近任务的截图里仍可能出现书名；
  - 桌面小组件的「继续阅读」和「随机书摘」也不显示私密的书（`WidgetDataSource`）；「今日阅读」只显示时长，照常计入；
  - 防的是别人顺手翻看手机，数据本身没有加密。

## 22. AI 前情提要

- **技能**：`ReadingSkills.all` 新增 `recap`（「前情提要」），排在第一个。它的上下文是新的 `SkillContext.READ_SO_FAR`：只用读者在当前页之前读过的文字，不会剧透。
- **取哪些文字**：`ReaderController.textReadSoFar()` 在页面里取当前章从开头到当前页顶部的文字；如果这部分不到 6000 字，再用 `createDocument` 取上一章全文。`recapText` 把两段拼起来，中间用「…」隔开，只保留最后 `PromptAssembler.CHAPTER_BUDGET` 个字符，也就是离当前位置最近的部分。
- **主动提示**（`RecapOffer`，有单元测试）：打开书时（不是从笔记或引用跳进来的），满足以下条件就在页面底部浮出「隔了 N 天，看看前情提要」：
  - 上次阅读至少是 3 个整天以前；
  - 进度在 2%～98% 之间；
  - 不是 CBZ；
  - 已经配置了 AI 服务。
- **提示怎么消失**：点它会打开 AI 面板并自动运行这个技能。每个请求带一个 `token`，转屏后不会重复运行。点 × 或者往后翻 3 页，提示就消失。这个技能在 AI 面板的技能列表里也一直能点。

## 23. Wi-Fi 传书

打开书架右上角菜单里的「Wi-Fi 传书」后，手机在局域网里开一个小网页。同一网络的电脑用浏览器打开屏幕上的地址（如 `http://192.168.1.23:8123/k7m2x9qh`），把书拖进去，就会导入书架。数据只在局域网里传，不经过互联网。

- **模块**：服务器和规则在 `data:library` 的 `com.zenread.data.library.transfer`。`TransferHttp`（解析请求头、写响应）、`TransferRules`（令牌、文件名清理、支持的扩展名）、`TransferPage`（填充网页模板）、`TransferServer` 都是纯 Kotlin，有 JVM 单元测试；`TransferServerTest` 在 127.0.0.1 上用真实的 socket 测完整流程。`LanAddressMonitor`（网络状态）和 `WifiTransferServers`（接上 `BookImporter`）依赖 Android。界面在 `feature:library` 的 `transfer/`，导航键 `WifiTransferKey`；书架顶栏只加了一个按钮，`HomeScreen` 和 `ZenReadApp` 各追加了一个参数 / `entry`。
- **服务器**：没有引入依赖，就是一个 `ServerSocket`。每个请求处理完就关闭连接（`Connection: close`），不做 keep-alive。路由只有三个：`GET /<令牌>/` 返回网页，`GET /<令牌>` 重定向到带斜杠的地址，`PUT /<令牌>/upload` 上传。上传的请求体就是文件本身，文件名经 `encodeURIComponent` 放在 `X-File-Name` 头里，不用解析 multipart。必须有 `Content-Length`（浏览器上传文件时总会带），不支持 chunked。请求体边收边写到 `cacheDir/wifi-transfer/u-<uuid>/<文件名>`，不在内存里缓存整个文件。返回 JSON：`{"name","status","message"}`，`status` 为 `imported` / `duplicate` / `unsupported` / `too_large` / `no_space` / `failed`。
- **限制**：单个文件不超过 500 MB；可用空间（`StorageManager.getAllocatableBytes`，系统能清掉的缓存也算）不到文件大小的两倍加 50 MB 时拒收，因为导入时还要复制一份。请求头最多 16 KB、64 行，要在 20 秒内收完，否则断开（防止慢速连接一直占着名额）；之后每次读取 60 秒没有数据就断开。最多同时 8 个连接，多出的直接返回 503。被拒的上传如果不超过 4 MB，先把请求体读完再回复，否则浏览器可能只看到连接被重置。任何异常都只结束这一个连接。
- **导入**：收完的文件以 `file://` Uri 交给 `BookImporter.import`，`BookImporter` 没有改：它查不到 `file://` 的显示名时用路径最后一段，也就是清理后的原文件名，所以 TXT 转换、查重、不支持的格式和失败的处理都和从文件选择器导入一样。导入放在应用作用域里执行，关掉传书页不会打断正在导入的书；导入结束后删除临时目录。上一次进程中途被杀留下的、超过 1 小时的临时目录，下次开启时清理。导入本身由 `BookImporter` 的锁串行，网页也是一个接一个地上传。
- **网页**：`data:library` 的 `assets/transfer/index.html`，CSS 和 JS 都内联，不引用任何外部资源。按浏览器语言显示中文或英文，跟随系统深浅色。可以拖放或选择多个文件，用 XHR 上传，每个文件有进度条和结果。上传前先在网页里检查扩展名和大小；还有文件没传完时离开页面会提示。文件名只用 `textContent` 显示。
- **手机界面**：显示网络状态、大字地址（`http://` 颜色较浅，可以长按选择）、安全提示和收到的文件列表（接收进度、正在导入、已加入书架 / 已在书架中 / 格式不支持 / 超过 500 MB / 空间不足 / 传输中断 / 导入失败）。打开期间屏幕常亮（`View.keepScreenOn`）。没有 Wi-Fi 时只显示说明和「Wi-Fi 设置」按钮，不开服务。没有做二维码，以免为它引入依赖。

### 23.1 安全模型

- **只在需要时监听**：服务器的生命周期跟着 `WifiTransferViewModel`：进入传书页开启，离开（ViewModel 清除）就关闭监听并断开所有连接。应用切到后台（Activity 进入 STOP，比如锁屏或切到别的应用）1 分钟后也会关闭；正在上传或导入时等它结束再关。回到前台自动重新开启，地址不变。选 1 分钟是因为屏幕常亮，用户切走多半是去看别的东西，很快会回来；更久不回来就没有理由继续开着。
- **只听局域网**：`LanAddressMonitor` 用 `ConnectivityManager.registerNetworkCallback` 跟踪 Wi-Fi 和以太网（不要求能上网，不包括 VPN 和移动数据），从 `LinkProperties` 中取 IPv4 地址（排除回环和 169.254，优先私有地址），服务器只绑定在这个地址上，不绑定 `0.0.0.0`，所以移动数据网络上收不到连接。网络变化时在新地址上重新开启；Wi-Fi 断开时关闭服务并显示说明。
- **令牌**：每次打开传书页用 `SecureRandom` 生成 8 位令牌（31 个字符，去掉了 0/o、1/l/i 这些容易看错的字符，约 40 位），作为地址路径的第一段。没有令牌或令牌不对的请求一律 404，并先等 200 ms 再回复；加上最多 8 个连接，每秒最多猜约 40 次，猜中平均要几百年，而服务只在页面打开时运行。令牌用常量时间比较。令牌要手动输入，所以没有用更长的。
- **其他检查**：`Host` 头必须是 `<地址>:<端口>`（防 DNS 重绑定），带 `Origin` 时必须是本服务器（防其他网站跨站提交）；上传用 `PUT` 加自定义头，其他网站的页面发不出这样的请求而不先经过 CORS 预检，而服务器不响应预检。文件名只取最后一段路径，去掉控制字符、双向文本控制符、`<>:"|?*`、开头的点，最长 120 个字符并保留扩展名；每个文件放在自己的随机目录里。只接受 `BookImporter` 支持的扩展名（含 `.txt`）。响应都带 `Cache-Control: no-store`、`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer` 和只允许内联脚本、只能连回本服务器的 CSP。
- **限制**：用的是明文 HTTP，同一网络中能抓包的人可以看到令牌和传输的书。屏幕上明确提示：页面打开期间，同一网络中知道地址的人都可以上传书籍。日志里不记录文件内容。
- **已知限制**：手机自己开热点、电脑连手机热点时检测不到网络（热点接口不在 `ConnectivityManager` 的网络里）。只支持 IPv4。没有在真机和真实浏览器上验证过，由合并方统一检查。

## 24. 繁简转换与双栏

- **设置**：`ReaderSettings.chineseConversion`（`OFF` 原文 / `SIMPLIFIED_TO_TRADITIONAL` / `TRADITIONAL_TO_SIMPLIFIED`）和 `columnLayout`（`AUTO` / `SINGLE`），键为 `chinese_conversion`、`column_layout`，存枚举名，未知值回落到默认值（`ReaderDisplayPreferences`，有单元测试）。阅读页排版面板和「设置 → 阅读」都能改，改了立即作用于打开的书，不用重开。两者都经 `ReaderStyle` 传给页面（`chineseConversion`、`maxColumnCount`）。
- **翻页速度**：`ReaderSettings.pageTurnSpeed`（`SLOW` / `STANDARD` / `FAST` / `FASTEST`），键为 `page_turn_speed`，对所有书生效。每档是一个时长倍数（`durationScale`：1.8 / 1 / 0.6 / 0.3），滑动、仿真翻页和原生漫画阅读器都按它缩放各自的标准时长；「无动画」时不显示这一项。阅读页排版面板、漫画的设置面板和「设置 → 阅读」都能改，立即生效，不重新排版。
- **繁简转换**在页面里做（`reader/assets/reader/src/chinese-convert.js`），改写文本节点的内容，**绝不改变任何文本节点的长度**（按 UTF-16 计）。CFI、保存的位置、标注、搜索结果、朗读偏移都按字符偏移定位，长度一变就全错了。做法：
  - 字表来自 OpenCC 1.4.2（Apache-2.0）的 `STCharacters` / `STPhrases`、`TSCharacters` / `TSPhrases`，由 `reader/engine/tools/build_opencc_tables.py` 生成 `opencc/s2t.txt`（约 210 KB）、`t2s.txt`（约 30 KB）。一对多的字取第一个候选；只保留原文和译文 UTF-16 长度相同的条目（BMP 字不会变成代理对，反之亦然）；词组只保留和逐字转换结果不同的（如 头发→頭髮、干净→乾淨、皇后→皇后）。`ChineseConversionTablesTest` 检查长度规则和已知字对。页面写入前还会再比一次长度，不等就不写。
  - 只在开启时按需加载字表。打开书时先加载，再开始排第一章。
  - 章节文档在 `paginator.js` 的 `View.load` 里、排版之前转换（分页、连续滚动、脚注都经过这里）；`section.createDocument()` 被包了一层，搜索、朗读预读、翻译用的离屏文档也会转换。搜索词按当前方向转换，所以输入简体也能搜到转成繁体的正文。PDF 不转换（文字层盖在图片上，转换只会让选区和画面不一致）。
  - 词组按段落（块元素）匹配，原文也按块元素记录。分页时 `text-page-layout.js` 会把每个汉字拆成单独的文本节点（`modu-page-run`），按节点记录会丢。
  - 切换方向时，屏幕上的文档用「先 `insertData` 新字、再 `deleteData` 旧字」逐个替换。按 DOM 的 replace data 规则，节点里所有 Range 的边界都不动，所以已画的高亮、选区、朗读游标都还在原来的字上；之后让标注层重画一次。在 Chrome 中用真实的 foliate-js 验证过：切换前做的标注、切换后的搜索命中、朗读文本都对得上。
- **双栏**：foliate-js 原本就会在页面宽度超过 `column-threshold`（720 CSS px）时排两栏（`max-column-count` 为 0）。「自动」就是这个行为，横屏手机和平板显示两栏；「单栏」传 1。滚动翻页始终单栏。页脚的「当前页 / 总页数」按屏计（两栏算一页），点按区域不变（左 30% 上一页、右 30% 下一页）。旋转时 foliate-js 按锚点重新分页，这次 relocate 不是用户翻页，不会保存（§4）。
- **固定版式**（PDF、固定版式 EPUB，以及用旧版阅读器打开的 CBZ）不受这个设置影响。foliate-js 的 `fixed-layout.js` 在横屏时本来就会两页并排；PDF 的「双页」模式要用上游的 PDF 阅读布局，没有接。原生漫画阅读器不读 `ReaderSettings` 的排版项，双页由漫画自己的设置决定（§27）。
- **已知限制**：转换是逐字为主、词组为辅，一对多的字仍会转错（如「里」一律转「裏」）；用的是 OpenCC 标准繁体，不是台湾或香港用字。用旧版 WebView（< 100）时加载的 `dist/bundle.js` 没有重新打包，不支持繁简转换。切换时已经在后台预读的朗读文本和打开着的脚注保持旧的写法，下次加载时更新。标注保存的摘录文字是标注当时显示的写法。真机未验证。

## 25. 桌面小组件

- **模块**：`feature:widget`，用 Jetpack Glance 1.2（`glance-appwidget` + `glance-material3`）。三个小组件：继续阅读（封面、书名、进度，点按打开这本书）、今日阅读（今天阅读加听书的分钟数、连续天数、每日目标进度，点按打开「统计」标签）、随机书摘（一条划线或笔记和书名，点按跳到这条标注；右上角按钮换一条）。书架为空、还没读过、没有划线时显示空状态，点按打开书架。没有改表结构。放在独立模块而不是 `app`：它要读 `data:library` 和 `data:stats`，按「feature → data → core」的方向依赖；它不依赖任何别的 feature，`app` 只多依赖它一个模块。
- **读数据只在一处**：`WidgetDataSource` 是小组件全部的数据库读取（都在 IO 线程），只用已有的 `BookRepository`、`AnnotationRepository`、`ReadingStatsRepository`、`ReadingGoalsRepository`。以后要排除隐藏的书，只改这个类。书签不算书摘；连续天数用 `ReadingStats.streak`，和统计页一致。
- **跳转**：小组件发出显式 intent，目标是 `ZenReadActivity`（`AppLaunch`，§43），动作是 `com.zenread.action.OPEN_FROM_WIDGET`，附加数据是目标（`book` / `stats` / `library`）、书 id 和 CFI，常量和解析在 `WidgetLinks`。用自己的动作加 `SINGLE_TOP | CLEAR_TOP`，因为如果用 MAIN 动作，应用已在运行时系统只把任务切到前台，附加数据会被丢掉；现在应用在运行时会走 `onNewIntent`。`ZenReadActivity` 在冷启动（`savedInstanceState == null`）和 `onNewIntent` 时处理，从最近任务重新打开时不处理；`WidgetLaunches.resolve` 校验参数，书不存在就打开书架，CFI 超过 4096 字就忽略。`ZenReadApp` 多了一个参数 `widgetLinks`，收到后先退回主页，再推入 `ReaderKey(bookId, cfi)` 或切换标签；如果正在读这本书，就不再重开。`HomeScreen.kt` 没有改。
- **每日书摘**（`DailyQuotePicker`，纯 Kotlin，有单元测试）：每条候选按（本地日期，标注 id）算一个 SplitMix64 分数并排序，排第一的是今天的书摘。换一条就是在排序里往下走一位，所以每次都不同，全部轮完才会重复。偏移按小组件分别存在 Glance 的状态里，第二天归零。不用「哈希 % 条数」，是因为那样新增或删除任何一条标注，当天的书摘就会变；按分数排序时，只有新标注排到第一，或者删掉的正好是当天这条，书摘才会变。
- **今日文字**（`TodaySummary`，纯 Kotlin，有单元测试）：分钟数向下取整（和统计页一样）；没有目标时显示「今天还没读」或不显示；有目标时显示「还差 N 分钟」（不足一分钟按一分钟算）或「今天已达标」。
- **更新**：
  - 进程在运行、桌面上至少有一个小组件时，`WidgetUpdater` 用 Room 的 `invalidationTracker.createFlow` 监听 `books`、`annotations`、`reading_sessions`（只收到表名，不查询），另外监听每日目标。变化先合并（`coalesce`）：安静 5 秒后处理，持续变化时最多每 60 秒处理一次。然后只重新读受影响的小组件，内容没变就不更新。翻页、每 30 秒写一次统计这类连续的写入，不会让小组件跟着频繁刷新。
  - WorkManager：每天本地午夜后 30 秒刷新一次（日期变了，今日分钟数、连续天数和书摘都会变；任务里用 `APPEND_OR_REPLACE` 接上下一次，不会取消正在运行的自己），另外每 3 小时兜底刷新一次。`updatePeriodMillis` 为 0。最后一个小组件被移除时停止监听，并取消这两个任务。
  - 启动：`WidgetInitializer`（androidx.startup）在每次进程启动时向主线程 post 一个任务，在 `Application.onCreate`（Hilt 组件此时已创建）之后检查有没有小组件，有就开始监听。打开应用、点小组件、后台同步、后台听书这几种情况都包括在内。接收器的 `onEnabled` / `onDisabled` 也会启动或停止监听。
  - 坑：Glance 会话还开着时（最后一次事件后约 45 秒），`update()` 只触发重组，不会重新执行 `provideGlance`。所以每个小组件在组合里观察 `WidgetUpdater.generation(kind)`，序号变了就用 `produceState` 重新加载。
- **外观**：Android 12+ 用 `GlanceTheme` 的动态取色，更早的版本用应用的青绿配色（`accentColorScheme(TEAL)` 经 `ColorProviders` 转换），深浅色都跟随系统，不跟应用内的外观设置。圆角：12+ 用系统的 `system_app_widget_background_radius`，更早的版本用着色的圆角矩形 drawable。封面从本地文件解码，按 2 的幂降采样后再缩放到 240×360 以内（ARGB_8888 约 350 KB），并缓存最近一张。
- **小组件信息**：`res/xml/` 放基础属性（最小尺寸、可调整大小、`initialLayout`）；`res/xml-v31/` 另加 `targetCellWidth/Height`（继续阅读和书摘默认 4×2，今日阅读默认 2×2）、`previewLayout`（静态布局，配色同青绿方案）和 `description`。新属性单独放在 v31 目录，避免 lint 的 UnusedAttribute 警告。布局按尺寸响应（`SizeMode.Responsive`）：窄的继续阅读不显示封面，宽的今日阅读改为左右排列，书摘按高度显示 2、5 或 9 行。
- **许可**：Glance 属于 AndroidX，追加到「开源许可」里 AndroidX 一项的说明中。图标是 Material 图标的矢量路径（Apache-2.0）。
- **未验证**：没有在设备上看过。各家桌面的实际效果、Android 12 以下的圆角、选择器预览、午夜任务的准时程度（WorkManager 在低电耗模式下会推迟）、点按跳转（冷启动和应用已在运行两种情况），都要合并方在真机上检查。

## 26. 检查更新

- **来源**：`feature:settings` 的 `update/UpdateChecker` 先读下载 CDN 上的 `https://dl.magcraft.cn/latest/latest.json`（发布流程上传，见 [`docs/releasing.md`](docs/releasing.md)），国内网络访问 GitHub 慢或不通时也能查到。CDN 请求失败、返回非 2xx 或内容读不懂（解析失败、下载链接不是 https）时，改为请求 GitHub API `repos/Waverly-W/zen-read/releases/latest`。两边都只有正式版本：CDN 只在发布之后才更新，GitHub 的 latest 不包括草稿和预发布版本。比较的对象是版本号（去掉开头的 `v`）和已安装的 `versionName`（通过 `PackageManager` 读取），逐段按数字比较，忽略 `-` 和 `+` 之后的后缀（`Releases.isNewer`，有单元测试）。连接超时 10 秒，读取超时 15 秒。
- **下载**：来自 CDN 时是 `latest.json` 的 `url`，即 CDN 上带版本号的 APK（`releases/<tag>/zen-read-<版本>.apk`）。来自 GitHub 时取发布中第一个 `.apk` 附件的 `browser_download_url`，没有 APK 附件时退回到发布页。「下载」按钮用系统浏览器打开这个链接，由浏览器下载，安装时由系统确认。应用自己不下载，也不安装，所以不需要 `REQUEST_INSTALL_PACKAGES` 权限。每个版本都用同一把密钥签名，覆盖安装后数据保留。
- **自动检查**：应用根部的 `AutoUpdateCheck()` 在每次启动时调用 `UpdateViewModel.autoCheckIfDue()`。它把检查成功的日期（本地日期）存进 DataStore 文件 `update_check`（`core:datastore` 的 `UpdateCheckRepository`），当天已经查过就跳过。检查失败（比如离线）时不记录日期，当天下次启动会再试。自动检查只在发现新版本时弹窗，其他结果都不提示。
- **手动检查**：在「设置 → 关于 → 检查更新」里手动检查。这一行会显示「正在检查」「已是最新版本」或「检查失败」。
- **弹窗**：标题是新版本号；正文写明当前版本和安装包大小，并显示更新说明。更新说明来自 `latest.json` 的 `notes` 或 GitHub 发布正文，两者相同（0.15.5 及以前的 `latest.json` 没有 `notes`，弹窗就不显示说明）。更新说明是 Markdown，`Releases.plainNotes` 会把它转成纯文本：去掉标题符号和强调符号，列表项改成圆点，并且在「安装」小节之前截断，因为那一节写的是 SHA-256 等手动下载才需要的信息。按钮为「下载」和「以后再说」。

## 27. 原生漫画阅读器

设计与取舍见 [`docs/comic-reader.md`](docs/comic-reader.md)，这里只记架构。

- **模块**：`reader:comic` 与 `reader:engine` 平级，只依赖 `core:model`、`core:common`、Compose、Coil 3、telephoto、commons-compress，不依赖 Room、Hilt ViewModel 或 `data:*`；导入 CBR / CB7 / CBT 另用 libarchive（`me.zhanghai.android.libarchive`，原生库）。内容：页源（`ComicSource`、`ZipComicSource`，测试用 `MemoryComicSource`）、页序（`ComicPageOrder`）、位置（`ComicLocations`）、`ComicInfoParser`、页面尺寸缓存（`ComicPageSizes`）、阅读方式识别（`ComicModeDetector`）、点按区域（`comicTapAction`）、双页配对（`ComicSpreads`），以及 `render` 包里的 `ComicImageLoader` 和翻页 / 条漫两种页面组件。阅读页放在 `feature:reader` 的 `comic/` 包，和 `ReaderScreen` 共用 `ReaderKey`、`ReadingTimeTracker`、`ReturnPointTracker`、`KeepScreenOn`、音量键翻页和沉浸式系统栏（`ImmersiveSystemBars` 已挪到单独文件，改为 `internal`）。
- **路由**：所有入口仍然推入 `ReaderKey`。`ZenReadApp` 的 `entry<ReaderKey>` 交给 `feature:reader` 的 `ReaderRoute`，它查这本书的 `format`：CBZ 且「设置 → 阅读 → 漫画使用旧版阅读器」（`ComicSettings.useLegacyReader`）没开 → 原生漫画阅读页；其他格式和开了开关的 CBZ → `ReaderScreen`（WebView）。这个开关是第一个版本的退路，计划下一个版本删除。导入时读 CBZ 元数据仍用 foliate-js 的 `comic-book.js`。
- **ZIP 文件名**：有 UTF-8 标志或匹配的 Info-ZIP Unicode 路径字段 → UTF-8；否则合法的 UTF-8 就按 UTF-8，不合法按 GB18030（Windows 中文压缩工具打的包）。原生侧在 `ZipComicSource.decodeName`；WebView 侧在 `zip-names.js`，`book.js` 的 `makeZipLoader` 只对 CBZ 用它替代 zip.js 默认的 CP437（EPUB、FBZ 不变）。两边必须一致，因为页序和位置都按文件名。
- **页序**：新页序（去掉 `__MACOSX/` 和点开头的路径段，扩展名不分大小写，按路径逐段自然排序）两边各实现一份：JS 用 `Intl.Collator('en', {numeric: true})`，Kotlin 用 ICU `RuleBasedCollator`（en、数字排序）。0.6.x 的旧页序（扩展名区分大小写 + `.sort()`）也移植了一份，只用来换算旧位置。共用测试向量 `comic-page-order.json`、`comic-locations.json` 在 `reader/comic` 和 `reader/engine` 的测试资源里各放一份，`ComicVectorFilesTest` 保证两份相同；Kotlin 用 Robolectric 跑，JS 用 `node reader/engine/src/test/js/comic-vectors.mjs`（也检查文件名解码）。
- **位置格式**：第 `i` 页（从 0 起）是 `epubcfi(/6/{2(i+1)}[文件名])`，条漫加页内偏移 `@0:37.5`。文件名中的 `^ [ ] ( ) , ; =` 用 `^` 转义。解析时先按文件名在当前页序里找，找不到才用页号；不带文件名的是旧位置（0.6.x 及以前、旧 WebView 的 `dist/bundle.js`），先按旧页序换成文件名再找（旧页序按 0.6.x 看到的文件名过滤和排序：没有 UTF-8 标志的条目是 zip.js 的 CP437 名，JS 存在 `entry.legacyFilename`，Kotlin 用同一张表 `ZipJsCp437` 重建），已不是页的取旧页序里后面最近的一页，都没有取最后一页。不需要迁移任务，旧设备同步来的位置也能换算。进度、书签、同步记录格式不变，书签按解析后的页号判断是否在当前页。进度 `fraction` = 页号 / (页数 − 1)；统计经 `ReadingTimeTracker.onPageMove` 上报，每页一节，最后一页判定读完（§14）。
- **设置**：全局默认存在 DataStore 文件 `comic_settings`（`core:datastore` 的 `ComicSettingsRepository`，键值映射在 `ComicPreferences`，存枚举名，未知值回落默认值）。按书覆盖存在主库 v7 的新表 `comic_book_settings`（`AutoMigration(6, 7)`，`MigrationTest` 覆盖）：`book_id` 主键、外键到 `books` 并级联删除，`reading_mode`、`scale_type`、`double_page`、`crop_borders`、`split_wide` 可空（空 = 跟随全局），`spread_offset` 默认 0，`updated_at` 留给以后同步。读写经 `data:library` 的 `ComicBookSettingsRepository`。实际生效的值由 `core:model` 的 `effective(global, book, detected)` 合成：本书设置 > 自动识别（只管阅读方式，且要开着识别）> 全局；识别结果不保存。都不同步。音量键翻页和屏幕常亮沿用 `ReaderSettings`。
- **「设置 → 阅读 → 漫画」**：旧版阅读器开关、默认阅读方式（左到右 / 右到左 / 上下翻页 / 条漫）、自动识别开关、点按区域方案（三分 / L 形 / Kindle 式 / 边缘 / 关闭）。
- **渲染与内存**：`reader:comic` 自己建 Coil `ImageLoader`，不开磁盘缓存，内存缓存为 `memoryClass` 的 1/4、上限 128 MB，`onTrimMemory(RUNNING_LOW)` 时清空。大页先解压到 `cacheDir/comic/<key>/`，交给 telephoto 分块解码；条漫里超高的页按条用 `BitmapRegionDecoder` 解码。页面尺寸缓存在同一目录的 `pages.json`。「按漫画阅读」的 PDF 由 `PdfComicSource` 渲染成同一目录的 `pdf-<index>.jpg`，关书后保留，下次打开直接用；`PdfPageCache` 按最近使用淘汰（每本 200 MB、所有书合计 300 MB），目录里的 `pdf.stamp` 记下 PDF 文件长度、修改时间和渲染参数，对不上就先删掉这本书的旧页。
- **混淆**：commons-compress 引用了没打包的可选解压库（zstd、XZ、Brotli），`reader/comic/consumer-rules.pro` 对它们 `-dontwarn`，否则 release 包的 R8 直接失败（debug 包不跑 R8，看不出来）。ZIP 方法 93（zstd）和 95（XZ）的条目由 `ZipComicSource` 先报 `IOException`（ComicInfo 当作没有），不走到缺类的 `NoClassDefFoundError`。
- **快速连点**：`ComicPagedState.goTo` 带动画翻页时把 pager 的 `userScrollEnabled` 关掉。否则正在动画的 pager 会把新的按下当成「停住」并吃掉，动画约 0.6 秒内的第二下点按就丢了；关掉后点按落到页面上，`step` 从动画的目标页接着算。条漫的翻屏没有这个问题。
- **CBR / CB7 / CBT**：导入时转成 CBZ（`ComicArchiveRepacker` 解出页和 ComicInfo.xml，`LibarchiveArchive` 读 RAR4 / RAR5 / 7z / tar / ZIP），之后就是普通 CBZ，`BookFormat` 没有新值，Wi-Fi 传书也接受这三个扩展名（`TransferRules`）。写出的 CBZ 全部 STORE、固定条目时间，同样内容每次字节相同，重复导入能查出来。加密的压缩包导入失败。细节见 docs/comic-reader.md §4.5。
- **书名**：`comic-book.js` 只用 ComicInfo 的标题，没有就不给，导入时退回用户选的文件名（之前是私有副本的路径 `/book/<id>.cbz`）。0.6.x 已导入的书名不会自动改。
- **模拟器已验证**（release 包覆盖 0.6.1，真实漫画：Pepper&Carrot 中文 / 日文、1941 年公版扫描本）：0.6.1 WebView 保存的进度（含旧字典序和 CP437 乱码文件名两种情况）打开到同一页；GBK 文件名、`__MACOSX` 等垃圾条目、自然排序；ComicInfo 右到左识别、条漫识别、WebP / PNG 长图；2481×3503 大页双击放大；横竖屏切换页码不变；统计记时长和读完；旧版阅读器开关。
- **未验证**：真机的首屏时间、内存和条漫快速甩动。

## 28. 标注库：搜索、标签、筛选

设计与取舍见 [`docs/annotation-library.md`](docs/annotation-library.md)，这里只记架构。

- **数据库 v8**（手写 `MIGRATION_7_8`）：`annotations` 加 `tags_updated_at`，是标签集合自己的时钟；新表 `tags(name NOCASE 主键)`，标签名就是全局 id；新表 `annotation_tags(annotation_id, tag)`，随标注级联删除。没人用的标签自动清掉。
- **同步**：新记录种类 `annotationtags`，一条记录是一个标注的整组标签，最后写入者胜。没有把标签塞进 annotation 记录：旧版本解码再编码时会丢掉未知字段。
- **接口**：`AnnotationRepository` 的 `observeTags`、`observeMatching(AnnotationFilter)`、`find`、`setTags`；`AnnotationFilter` 在 `core:model`，不同维度之间是「且」，同一维度内是「或」。
- **颜色名**：DataStore 文件 `highlight_color_names`（`HighlightColorNamesRepository`），只存本机，不同步。笔记页、阅读页的色块、每日回顾都用它。

## 29. 每日回顾

设计与取舍见 [`docs/daily-review.md`](docs/daily-review.md)。

- **模块**：`data:review`（`ReviewScheduler` 选卡算法、`review.db`）和 `feature:review`（回顾页、主题面板、设置页）。入口卡片由 `app` 传给笔记页的 `header` 参数，所以 `feature:notes` 不依赖 `feature:review`。
- **数据**：回顾状态存在独立的 `review.db`，以标注 uuid 为键，暂不同步。候选划线由 `ReviewSource` 对主库只读查询得到，排除书签和私密书，标签另查 `annotation_tags`。
- **主题回顾**：按标签、颜色或书。

## 30. AI 查词与人物表

设计与取舍见 [`docs/ai-lookup.md`](docs/ai-lookup.md)。

- **入口**：选区菜单的「查一查」、AI 面板顶栏的人物表。CBZ 不显示这两个入口。
- **防剧透**：边界是选区起点（人物表用当前页起点）。页内扫描在边界停下；Kotlin 侧 `CfiOrder` / `SpoilerGuard` 再过滤一次；RAG 只用已完整读过的分块。
- **缓存**：人物表存在 `data:ai` 的 `ai_lookup.db`，不和 `ai.db` 的版本相互牵制。

## 31. 和我的划线对话

设计与取舍见 [`docs/highlight-chat.md`](docs/highlight-chat.md)。

- **模块**：`feature:highlightchat`。检索在 `data:ai` 的 `highlights/` 包里，索引存在独立的 `highlight_index.db`（FTS5，配了 embedding 时再加向量），按签名增量同步。
- **对话记录**：复用 `ai.db`，固定用 `bookId = -1`。
- **隐私**：私密书的标注不参与。

## 32. 阅读辅助：剩余时间、时钟、专注模式

设计与取舍见 [`docs/reading-aids.md`](docs/reading-aids.md)。

- **剩余时间**：项目自己的 `zen-reading-aids.js` 返回本节和全书剩余的字节数。阅读速度由 `data:stats` 的 `ReadingPace` 估算，样本存在 DataStore 文件 `reading_pace`。
- **专注模式**：给每个章节文档挂一张构造出来的样式表，只给当前段加属性，不改 DOM 结构，所以 CFI 和标注不受影响。分页模式下只在听书时生效。
- **时钟**：显示在页脚，漫画阅读器没有。

## 33. 命令行版（`cli/`，npm 包 `zenread`）

用户文档见 [`cli/README.md`](cli/README.md)。

- **范围**：通过 WebDAV 同步书架和阅读进度，下载 EPUB / MOBI / FB2 书籍（TXT 在 App 导入时已转成 EPUB），在终端里分页阅读并回写进度。PDF 和漫画不列出、不下载、不打开。不支持 S3。
- **技术**：纯 JavaScript（ES 模块，Node 22.22+ / 24.15+，跟随 jsdom 的要求），不经过构建步骤，也不含原生模块，`npm i -g` 即可安装。依赖：`fast-xml-parser`（PROPFIND）、`string-width` 和 `get-east-asian-width`（字符宽度）、`fflate`（解压 EPUB、MOBI 的 zlib）、`jsdom`（给 foliate-js 提供 DOM）。不放进 Gradle 工程。
- **与 `data:sync` 的对应**：`src/sync/record.js`、`merge.js`、`segment-log.js` 和 `src/transport/` 下的文件逐个移植自 `SyncRecord.kt`、`SyncMerge.kt`、`SegmentLog.kt`、`WebDavTransport.kt`、`DigestAuth.kt`、`WebDavRequestPolicy.kt`，文件头注明来源。修改其中任一侧的合并规则或远端格式时，两边一起改。
- **只写自己的记录**：本地有两份数据。`state.json` 是上次同步时云端全部记录的合并结果，只作镜像；`pending.json` 是命令行版自己产生、云端还没有的记录。同步时只发布 `pending.json` 里胜出的记录，云端出现相同或更新的版本后就从中删除。命令行版不压缩日志、不上传书籍和封面、不删除云端文件，所以不会改坏它不理解的记录（标注、分组，以及更新版本 App 的新类型）。
- **进度**：`progress` 记录的 `location` 必须是 foliate-js 能解析的点 CFI。调研时已用 Node + jsdom 加载 `reader/engine` 里的 `epub.js`、`epubcfi.js` 验证可以生成和解析，并且与 App 分页后的 DOM 一致（`epubcfi.js` 跳过 `modu-page-run` 节点，繁简转换不改变文本长度）。`progress` 存 4 位小数，经 App 的 Float 往返后不变，App 不会再发布一次。命令行版写进度时，时钟不会早于已知版本，避免电脑时钟稍慢导致新进度落败。
- **限流**：沿用 `WebDavRequestPolicy`。命令行进程很短，所以 429/503 后的冷却时间存在 `policy.json`，下次运行仍然有效。
- **书籍解析复用 foliate-js**：`npm prepare` / `prepack` 运行 `scripts/vendor-foliate.mjs`，把 `reader/engine/src/main/assets/reader/src` 里的 `epub.js`、`epubcfi.js`、`mobi.js`、`fb2.js` 及其相对导入复制到 `cli/vendor/foliate/`（不进 git，随 npm 包发布）。解析和 CFI 与 App 同一份代码，所以 CFI 两边通用。`src/book/dom.js` 把 jsdom 的 `window`、`DOMParser`、`Range` 等挂到全局。FB2 和 MOBI 的章节没有 `cfi`，用 `CFI.fake.fromIndex(i)`，与 App 相同。
- **排版**（`src/book/layout.js`）：把章节 DOM 拆成段落（正文、标题、`pre`、图片、分隔线），按东亚宽度折行，标点避头（行尾最多悬挂 2 列），中文段首缩进 4 列、其他 2 列。源码换行落在两个中日韩字符之间时去掉，真正的空格保留。每个字符记下它在 DOM 中的点（文本节点 + 偏移；图片和 `<br>` 记元素边界），这是 CFI 和行之间互相换算的依据。
- **阅读位置**（`src/book/session.js`）：一页是 `pageLines` 行，不跨章，和 App 的分页模式一样。保存的 CFI 是屏幕第一行的点。CFI → 行：文本内的点取「起点不晚于它的最后一行」，元素边界（目录目标、图片）取「起点不早于它的第一行」，空白行按对应方向跳过。`progress` 按 foliate-js `SectionProgress` 计算（只计 `linear != no` 且大小大于 0 的章节，取当前页末尾），与 App 报告的值一致；CFI 解析失败时按 `progress` 定位。改宽度或行数时保持第一行不变。
- **终端界面**（`src/reader/tui.js`）：备用屏幕 + 原始模式，标题一行、正文、进度一行。每页行数 = 设置值（`config.reader.lines`，`null` 为占满）与终端高度减 2 的较小者；行宽 = 设置值（默认 80）与终端宽度减 4 的较小者。`+` / `-` 修改的行数退出时写回配置，`--lines` 只对本次有效。
- **伪装模式**（`src/reader/disguise.js`，`--disguise` 或 `config.reader.disguise`）：整屏画成一段 shell 会话，页面作为 `sed -n 'a,bp' <假文件名>` 的输出放在最后一个提示符上方，再往上是假命令的输出（只取末尾若干行，像滚动出屏幕）。`q` / Esc 把页面换成行数相同的假输出（`tail`、`git log`、`kubectl`、`ls`），其余各行不变；隐藏时除 Ctrl-C / Ctrl-D 外的按键都被忽略。假内容由种子伪随机生成：上方的输出只取决于章节和页高，同一页每次重画都相同，只有右侧提示的时钟会走。进度只按整数百分比显示在右侧提示里，退出时不打印任何关于书的内容。自动行数为终端高度减 2 再减 min(10, 高度/3)。
- **何时写进度**：翻页停止 3 秒后、退出时、收到 SIGHUP / SIGTERM 时写入 `pending.json`，只在 CFI 与打开时不同才写。打开前和退出后各同步一次（`downloadBooks: false`），同步失败时进度留在本机。
- **互通测试**：`cli/test/fixtures/interop/` 是 App 的 `SyncEngine` 实际写出的云端文件（一本书、进度、一条划线），加上命令行版在其上发布的进度分段。`cli/test/interop.test.js` 检查命令行版能读取 App 的数据，并且发布的分段与固定文件逐字节相同；`data:sync` 的 `CliInteropTest` 用同一组文件同步一台新设备，检查进度被采用且 App 不再回传。`cli/test/reader.test.js` 还检查 App 格式的 CFI（`epubcfi(/6/4!/4/10/1:21)`）打开在正确的行上，以及 CFI 往返不偏移。

## 34. AI 书友圈

设计与取舍见 [`docs/ai-comments.md`](docs/ai-comments.md)。

- **生成**：每章两次调用（热点与摘要、按评论槽写评论），共享带缓存断点的前缀；名额、马甲、口吻由本地算法决定。WorkManager 按书串行（`CommentWorker`），只为全局和本书都开启的书生成当前章往后 N 章。
- **存储**：`data:ai` 的 `ai_comments.db`。里面有读者自己的数据（开关、点赞、马甲改动），所以不用破坏性迁移。
- **马甲**：内置池子在 `assets/personas`，读者的改动和自己的马甲在 `persona` 表，`PersonaRepository` 合并后供生成和设置页（设置 › AI › 书友圈 › 马甲）使用。
- **显示**：项目自己的 `zen-comments.js` 用段落属性加 `::after` 画气泡，不改文本节点；点气泡经 `onZenComments` 回到宿主（`ReaderEvent.CommentsTap`）。


## 35. 订阅与网页文章

设计与取舍见 [`docs/feeds.md`](docs/feeds.md)，实现记录在其 §16。

- **思路**：借鉴 Readwise Reader 的 Feed / Library 两区。网页正文转成单章 EPUB 后入库，和 TXT 导入（§20）一样复用阅读、标注、AI、同步，不另写阅读层。
- **模块**：`data:feeds`（`feeds.db`、解析与自动发现、刷新 Worker、离屏 WebView 跑 Readability.js、文章转 EPUB）和 `feature:feeds`（「订阅」标签页、分享网址入口）。主库 v11 加 `articles` 表。
- **同步**：订阅源、文件夹、文章元数据作为 `SyncExtension`（§5.6）的记录；订阅文章缓存和已读状态不同步。

## 36. 导出书籍

设计与验证见 [`docs/book-export.md`](docs/book-export.md)。

- **入口**：书籍详情页右上角「导出」，可选原文件、EPUB（MOBI / AZW3 / FB2 转换）、TXT（除 CBZ 外都可以），再用系统的「另存为」选位置。
- **转换不引入新依赖**：`reader:engine` 的 `HeadlessBook` 在离屏 WebView 里用 foliate-js 打开书（AI 索引的 `BookTextExtractor` 也改用它），`data:library` 的 `assets/export/book-export.js` 把每一节连同图片、样式、字体导出来，`EpubAssembler` 用 TXT 导入的 `EpubZipWriter` 打包。

## 37. 自动翻页

设计与取舍见 [`docs/auto-read.md`](docs/auto-read.md)。

- **滚动模式**用引擎自带的 `reader-auto-scroll.js`，经 `ReaderController.setAutoScroll` 启动，停止时发 `ReaderEvent.AutoScrollStopped`。**分页模式**由宿主按本页字数计时翻页。
- 状态机和停留时间是纯 Kotlin（`feature/reader/.../autoread/`），偏好存在 DataStore 文件 `auto_read`。与听书互斥。

## 38. 文字高亮规则

设计与取舍见 [`docs/highlight-rules.md`](docs/highlight-rules.md)。

- 宿主把规则编译成样式里的 `customHighlightRules`，引擎的 `custom-highlight.js` 在 Worker 里匹配，用 CSS Custom Highlight 上色，不改 DOM，也不重新分页。
- 人物名只取 `GlossaryCache.choose` 为当前位置选出的人物表，规则再带上该表的边界 CFI，页面丢弃边界之前的匹配。

## 39. 正文替换规则

设计与取舍见 [`docs/text-rules.md`](docs/text-rules.md)。

- 引擎的 `text-filter.js` 隐藏原文、用 `::before` 显示新字，原文的字不删，`epubcfi.js` 看穿这些标签，所以 CFI 不变。
- 页面、朗读和整页翻译用替换后的文字；选中、标注、搜索和 AI 用原文。
- 和高亮规则同时使用时，先套替换规则，再匹配高亮；高亮匹配的是原文里没被隐藏的字，替换出来的新字不参与匹配。

## 40. 多角色听书

设计与取舍见 [`docs/multi-voice.md`](docs/multi-voice.md)。

- `data:tts` 的 `roles` 包把一段拆成旁白和对话，分别合成；游标、上一句 / 下一句和高亮仍以原来的段或句为单位。
- 按人物分配声音是可选的：接口 `DialogueAttributor` 在 `data:tts`，由 `data:ai` 实现，结果存在 `tts_cast.db`。播放从不等待识别结果。

## 41. TXT 重新分章

设计与取舍见 [`docs/txt-chapters.md`](docs/txt-chapters.md)。

- 从自己转出的 EPUB 里逐行读回原文，按另一条规则重写，所以以前导入的书也能用，不需要原来的 TXT。
- 文件变了，SHA-256 和所有 CFI 也跟着变；书在库里的 id 不变。主库在一个事务里搬完，主库以外按文件哈希或 CFI 存东西的模块实现 `BookMoveListener`（`core:common`）。以后新增这样的存储，也要实现它。
- 数据库 v13 加表 `book_replacements`，同步多一种记录 `bookreplaced`。

## 42. PDF：裁白边与文字版

设计与取舍见 [`docs/pdf-reflow.md`](docs/pdf-reflow.md)。

- 裁白边用引擎自带的 `autoCrop`，按书记在 DataStore 文件 `pdf_books`，不同步。
- 文字版是另一本 EPUB：`HeadlessBook` 里的 pdf.js 只读出每段文字的位置，分行、分栏、分段、分章都是 `data:library` 的 `pdftext` 包里的纯函数。EPUB 里带着页码对应表，两本书靠它跳到同一页。
- 两本书内容相同，所以把一本设为私密时，`BookRepository.setHidden` 会把另一本也设上。

## 43. 书架多选与应用图标

- **书架多选**见 [`docs/shelf-selection.md`](docs/shelf-selection.md)：批量操作各在一个事务里完成，选择只在内存里。
- **应用图标跟随主题色**：每种颜色是一个 `activity-alias`，同一时间只启用一个（`LauncherIcons`）。`.MainActivity` 现在是原图标的别名，这个名字不能改，否则升级后桌面上的图标会消失。
  - 停用一个别名时，系统会移除从它启动的任务。所以别名都指向 `LauncherEntryActivity`，它在自己的任务里打开真正的 `ZenReadActivity` 后就结束，换图标不会关掉正在看的页面，也不打断听书。
  - 离开应用时（`onStop`）才切换，因为有的桌面会重新排列图标。开着动态取色时用原图标；升级后要选过颜色才会变。
  - 应用内部的跳转（小组件、通知、分享入口）一律用 `core:common` 的 `AppLaunch` 指向 `ZenReadActivity`，不要用 `getLaunchIntentForPackage`。
