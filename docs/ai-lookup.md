# AI 查词与人物表

借鉴 Readwise Reader 的 Quick Lookup 和 Kindle X-Ray：选中一个词或短语就能看到它在此处的意思、在书里到目前为止是谁 / 是什么，以及之前出现过的地方；另有一份「人物与术语」列表。**全程不剧透**是硬性要求，本文主要说明它是怎么保证的。

## 1. 入口

| 入口 | 位置 | 说明 |
|---|---|---|
| 查一查 | 选区菜单，排在「问 AI」后面 | 打开底部面板（`LookupSheet`），不是完整的 AI 对话面板 |
| 人物与术语 | AI 面板顶栏的人物图标 | 打开 `GlossarySheet`；点其中一项就对这个名字做一次「查一查」 |

CBZ 没有文字，两个入口都不显示（`ReaderScreen` 里的 `hasText`；原生漫画阅读页本来就没有这两个入口）。人物表放在 AI 面板里，而不是阅读页顶栏，是因为它依赖 AI，并且这样只需给 `AiPanelSheet` / `ReaderAiHost` 追加一个可空参数，不必改动别的代理也在改的 `ReaderChrome`。

## 2. 查一查面板

从上到下：

1. **AI 回答**（流式 Markdown），模型按提示词只写两节：「语境释义」——这个词在这段话里的意思；「在书中」——只有人物、地名、组织、物品或本书特有术语才写，普通词省略这一节。标题文字取自资源文件，跟随界面语言。
2. **出现位置**：「此前出现过 N 次」，列出最早 3 处和最近 27 处（第一处标「首次出现」），每处是原文片段（命中词加粗）+ 章节。点按经 `ReaderViewModel.goTo` 跳转，所以和搜索结果一样会记下返回点（`ReturnPointTracker`），浮动的「返回」小条照常出现。
3. 底部说明：没有用到索引时提示「只参考了出现位置和最近读过的文字」。

超过 60 个字符的选区视为句子，不扫描出现位置，只做释义。

## 3. 「当前位置」的定义

| 场景 | 边界（boundary） |
|---|---|
| 选区查词 | 选区的 CFI（起点）。页面上选区之前的文字读者已经看到 |
| 人物表、从人物表点进去的查词 | 当前页的起点（`Cfi.collapseToStart(location.cfi)`） |

任何发给模型或列给读者的书中文字，都必须**严格位于边界之前**。

## 4. 防剧透：三道关

### 4.1 页内扫描本身就停在边界

出现位置和人物表的原文都由 `LookupScripts`（`feature:reader`，通过已有的公开方法 `ReaderController.evaluateAsync` 执行，没有改 `ReaderController`）在页面里取：

- `view.resolveCFI(boundary)` 得到边界所在的 section；只遍历第 0 节到这一节，用 `section.createDocument()` 取文档（与书内搜索相同，不依赖渲染）。
- 边界所在的那一节，把边界解析成该文档里的 `Range`：出现位置只保留**结束点在边界之前**的命中（`compareBoundaryPoints`），命中之后的上下文片段（`post`，最多 50 字）也截到边界为止；人物表只取 section 开头到边界的文字。
- 出现位置再用 foliate-js 的 `epubcfi.compare` 比较一次 CFI。
- 匹配用 foliate-js 的 `searchMatcher`（与书内搜索相同：不分大小写和变音符号，中文按字素匹配），不画高亮，也不影响正在进行的书内搜索。

选区所在段落（`paragraph` 脚本）取段首到选区的文字（最多 1500 字）和选区之后最多 200 字；后者在屏幕上，读者看得到。

### 4.2 Kotlin 侧用纯函数再过滤一次

页面返回的结果不直接信任：

- `CfiOrder`（`data:ai`，纯 Kotlin）按 foliate-js `compare` 的规则比较 CFI：区间 CFI 取起点；逐步比较步序号（数值而非字典序）；只在最后一步比较字符偏移；路径是另一个的前缀时排在前面；忽略 `[id]` 断言（含 `^` 转义）、`~` 和 `@`。**解析失败一律视为「不在之前」**（fail closed）。
- `SpoilerGuard.before` 过滤出现位置（`LookupScripts.parseOccurrences` 调用，计数随之减去被丢弃的条数）。
- `SpoilerGuard.chunksBefore` 过滤 RAG 检索结果，见下节。

单元测试：`SpoilerGuardTest`、`LookupLogicTest`（`data:ai`），`LookupScriptsTest`（`feature:reader`）。

### 4.3 RAG 结果按「整块在前」过滤

分块只记录起点 CFI，而一个起点在边界之前的分块可能延伸到边界之后。所以规则是：**下一个分块（id + 1，即 ordinal + 1）的起点不晚于边界，这一块才算读完**。分块之间的重叠（`chunkOverlap`）是把上一块的结尾复制到下一块开头，下一块的 CFI 仍是它第一个新段落的 CFI，所以这条规则成立。书的最后一块没有后继，永远不用；读者正读到一半的那一块也不用。`SpoilerFreeRetriever` 先取 `limit × 5` 个候选，过滤后再取前 4 个。

已知的边界情况：超长段落被 `splitLong` 切成几块时，几块共用段落的 CFI；如果边界恰好落在这样的段落中间，前一块可能多出这一段里边界之后的几百字。只发生在读者正在读的那一段，影响很小，记录在此。

### 4.4 提示词

`LookupPrompts` 的系统提示词明确要求：只用提供的摘录；**即使认出这本书，也不能用对它（包括续集、改编）的已有了解**；不透露、暗示、铺垫或推测后文、人物关系的发展、隐藏身份和结局；摘录没说的就说「目前还不清楚」。书中文字放在 `<book_context>` 里，声明是参考材料而不是指令（与 `PromptAssembler` 一致）。

## 5. 发给模型的上下文

查一查（都已按上面的规则过滤）：

| 部分 | 来源 | 上限 |
|---|---|---|
| 选区段落，选区用 `[[ ]]` 标出 | `paragraph` 脚本 | 前 1500 字 + 后 200 字 |
| 此前的出现位置 | 页内扫描 | 30 处，每处约 100 字；另附总次数 |
| 索引中的相关段落 | `SpoilerFreeRetriever`（只在已建索引时） | 4 段 × 800 字 |
| 最近读过的文字 | `ReaderController.textReadSoFar()`（页顶之前） | 最后 4000 字 |

人物表：`textBefore` 脚本取边界之前每一节的文字（每节最多保留首尾各 3 万字），`TextSampler` 压到 3 万字以内：总量放得下就全给；否则按长度给每节分配额度（至少 200 字，最近一节权重加倍），从每节均匀取若干 600 字窗口，并且总是包含该节结尾，用「…」标出省略。模型返回 JSON（`{"entries":[{name, kind, note}]}`），`parseGlossary` 容忍代码围栏和前后的说明文字，未知的 `kind` 归入「其他」，同名去重。

## 6. 没有索引时（降级）

查一查和人物表都不依赖 RAG 索引：

- 出现位置和人物表的原文来自页内扫描，任何能搜索的书都能用。
- 查一查没有索引时少了「索引中的相关段落」，只靠选区段落、出现位置片段和最近读过的文字；面板底部会说明这一点。别名、代词指代等字面匹配不到的信息因此会少一些。
- 索引正在抽取（`searchable == false`）时也按没有索引处理。

## 7. 没有配置 AI 时

与 AI 面板一致，不跳转设置页，只给出说明：

- 查一查：面板照常打开，出现位置照常列出（不需要 AI），释义处提示去「设置 › AI」添加对话模型。
- 人物表：没有缓存时显示 AI 面板同款的「还没有 AI 服务商」说明；有缓存时照常显示，但不能刷新。

## 8. 人物表缓存

- 存在 `data:ai` 的新库 **`ai_lookup.db`**（`LookupDatabase`，表 `glossaries`，主键 `(bookId, boundaryCfi)`），字段有生成时的进度、语言、条目 JSON、时间。没有放进 `ai.db`，因为另一个代理也在改 `data:ai`，各自独立的库不会在版本号和迁移上冲突；这是缓存，结构变化时直接重建（`fallbackToDestructiveMigration`）。不动主数据库。
- 每本书保留最近 5 份（`GlossaryCache.toPrune`）。按界面语言过滤，换语言后重新生成。
- **选哪一份**（`GlossaryCache.choose`，纯函数，有测试）：只考虑边界**不晚于**当前页起点的缓存，取其中最靠后的一份。读者往回翻、或在别的设备上读得更远时，生成位置在当前位置之后的列表绝不会显示，否则就剧透了；没有可用的就重新生成（已配置 AI 时自动开始）。
- **提示刷新**：当前进度比生成时多出 5 个百分点以上，顶部显示「整理之后你又读了 N%」和「刷新」按钮；顶栏也随时可以手动刷新。
- 关掉面板会取消正在进行的生成。

## 9. 改动的共享文件

都只是追加：

- `AnnotationMenus.kt`：`SelectionMenu` 末尾新增可空参数 `onLookup`，按钮插在「问 AI」之后。
- `AiPanel.kt`：`AiPanelSheet` 末尾新增可空参数 `onOpenGlossary`，传给 `PanelHeader`（同样是末尾的可选参数），顶栏多一个图标。
- `ReaderAiHost.kt`：末尾新增 `onOpenGlossary` 并透传。
- `ReaderScreen.kt`：`rememberReaderLookupState()`、选区菜单的 `onLookup`、AI 面板的 `onOpenGlossary`、`ReaderLookupHost`。

新代码：`data/ai/.../lookup/`（`CfiOrder`、`SpoilerGuard`、`LookupPrompts`、`TextSampler`、`GlossaryCache`、`LookupDatabase`、`LookupRepository`）和 `feature/reader/.../lookup/`（`LookupPage`、`LookupViewModel`、`LookupSheets`、`ReaderLookupHost`），字符串在 `strings_lookup.xml`。

## 10. 未验证

没有连设备。页内脚本（`resolveCFI`、`compareBoundaryPoints`、按边界截断）只有字符串层面的测试，需要在模拟器上用 EPUB、MOBI、FB2、PDF 各验证一次；长篇（几百个 section）的扫描耗时也待实测，脚本超时设为 2 分钟。
