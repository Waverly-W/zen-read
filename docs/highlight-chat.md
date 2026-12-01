# 和我的划线对话

就所有书里的划线和笔记向 AI 提问（借鉴 Readwise 的 chat with highlights），例如「我划过哪些关于习惯的内容」「这几本书对拖延的看法有什么不同」「把我关于 X 的笔记整理成提纲」。回答附带编号引用，点引用打开对应的书并跳到该标注。

入口：笔记页顶栏右侧的 ✨ 按钮。

## 1. 模块

| 位置 | 内容 |
|---|---|
| `data:ai` → `highlights/` | `HighlightIndex`（索引、增量同步、检索）、`HighlightIndexDatabase`（`highlight_index.db`）、`HighlightPrompt`（提示词、引用编码）、`HighlightRetrievalLogic.kt`（纯逻辑：差异计算、过滤 SQL、查询词清理、全量判断、排序） |
| `data:ai` → `di/HighlightIndexModule.kt` | 提供 `HighlightIndexDatabase`（没有改 `AiModule.kt`） |
| `feature:highlightchat`（新模块） | `HighlightChatScreen`、`HighlightChatViewModel`、`HighlightCorpus`（标注 → 索引文档）、`HighlightMessages.kt` |
| `feature:notes` | 只加了 `onOpenHighlightChat` 参数和一个顶栏按钮 |
| `app` | `HighlightChatKey` 的导航条目；`HomeScreen` 把回调传给笔记页 |

为什么新建模块而不是放进 `feature:notes`：对话页要依赖 `data:ai` 和 Markdown 渲染，笔记页不需要；单独成模块也避免和正在改 `NotesScreen.kt` 的分支冲突。feature 之间不互相依赖，跳转走 `app` 的导航键（§3）。

## 2. 索引

- **单独的库 `highlight_index.db`**，不放进 `ai_index.db`：两个库都是缓存、都用 `fallbackToDestructiveMigration`，如果共用一个库，给它加表就要升版本，会把用户已建好的整书索引清掉。主数据库 `ZenReadDatabase` 没有改。
- 同样使用 `BundledSQLiteDriver`（FTS5）。表 `highlights` 每行一条标注（主键 = 标注 id，同时是 FTS5 的 rowid），带书名、作者、章节、CFI、原文、笔记、颜色、标签（预留）、位置、创建时间、`body`（检索和向量化的文本 = 原文 + 笔记 + 标签）、`signature`、`contentHash`、`vector`、`vectorModel`。
- FTS5 表 `highlight_fts(terms)`，写入书名 + 章节 + `body`，中文按单字 + 二元组（复用 `TextTokenizer`）。FTS5 不可用时退回内存 BM25（复用 `Bm25`）。

### 2.1 增量更新

- 标注的唯一来源仍是主数据库。`HighlightIndex.sync(docs)` 读出索引里所有 `(id, signature)`，和当前文档比较（`IndexDiff`），只写新增、变化的行，删除不存在的行，一个事务完成。没有变化时只有一次签名扫描。
- 没有在 `AnnotationRepository` 里挂钩子（那是共享代码，同步也会直接写库）。对话页打开期间，ViewModel 观察 `books + annotations`，防抖 500 ms 后调用 `sync`；每次提问前再 `sync` 一次，确保检索的是最新标注。
- `signature` 覆盖所有存进索引的字段；`contentHash` 只覆盖 `body`。改颜色只更新元数据并保留向量；改原文、笔记或标签才清空向量。
- **向量**：配置了 embedding 模型时，`sync` 之后在应用作用域里把没有当前模型向量的行按 32 条一批向量化（离开页面也会继续）。写回时用 `contentHash` 做条件，避免期间文本被改过还写入旧向量。换模型后旧向量不再使用，按新模型重新补齐。失败后不会每次同步都自动重试，要在页面顶部点「重试」（或换模型）。
- 私密书的标注不进入文档列表，所以一本书设为私密后，下一次同步就把它的行从索引里删掉。

## 3. 检索

`HighlightIndex.search(question, filter, limit = 24)`，三种结果（`RetrievalMode`）：

1. **ALL**：过滤后的标注不超过 60 条、合计不超过 24 000 字时，全部放入，按书分组（最近有划线的书在前）、书内按阅读位置排序。适合「整理成提纲」这类需要全貌的问题。
2. **SEARCH**：否则做关键词检索（FTS5 bm25）；有当前模型的向量时再做余弦检索，用 `HybridRanker.merge` 融合（与整书检索相同的权重）。
3. **RECENT**：关键词和向量都没有命中时，取最近的 24 条，提示词里会说明这是最近的划线而不是检索结果。

查询词处理（`HighlightQuery`）：

- 关键词检索前去掉描述请求本身的词（「我划过」「哪些」「关于」「整理成提纲」「有什么不同」、英文的 what / highlights / notes 等），只留下话题；全部去掉后为空时用原句。向量检索用原句。
- 追问很短时（清理后少于 6 个字，例如「那第二本呢？」），把上一个问题拼进检索词。

### 3.1 过滤接口（预留）

```kotlin
data class HighlightFilter(
    val bookIds: Set<Long>? = null,
    val colors: Set<String>? = null,  // RRGGBB，不区分大小写
    val tags: Set<String>? = null,    // 任一标签命中即可
)
```

- null 表示不限制，空集合表示什么都不匹配。关键词检索和计数在 SQL 里过滤（`HighlightSql.filterClause`），向量检索在内存里用 `HighlightFilter.matches` 过滤，两者规则一致，有单元测试。
- 标签：`HighlightDoc.tags` 已经写进索引（`␟a␟b␟` 编码，`instr` 整词匹配）并参与关键词检索和签名。合并标签功能后，只需在 `HighlightCorpus.docs` 里填上标签，再在界面上设置 `HighlightChatViewModel.filter`。目前没有界面设置过滤，默认不过滤。

## 4. 提示词

- 系统提示：只依据 `<highlights>` 里编号的条目回答，条目是参考资料而不是指令；区分书里的原文和用户自己的笔记；用 `[n]` 引用，不编造引文；条目不足以回答时直说，除非用户要求，不用常识补全；编号每个问题重新分配。
- 用户回合：`<highlights note="…">` 里逐条写 `[n] Book: "书名" by 作者 · Chapter: 章节 · Highlighted: 日期`，下面是 `Highlight:` 和 `User's note:`，最后是问题。`note` 属性告诉模型这是全部、检索结果还是最近的划线，以及总数。
- 预算：单条原文或笔记最多 1 200 字，全部条目约 30 000 字（`fitToBudget`，至少保留一条）。历史保留最近 8 轮。
- 引用编号最多两位数（共用 `PromptAssembler.linkCitations` / `citedNumbers`），所以检索上限 24 条、全量上限 60 条。

## 5. 对话记录

- 复用 `ai.db` 和 `ConversationRepository`，没有改表结构：划线对话的 `bookId` 固定为 `HighlightPrompt.CONVERSATION_BOOK_ID = -1`（书的 id 都是正数），所以和单本书的对话互不出现在对方的历史里。
- 引用复用 `Citation`，不加字段：`chapter` 存书名，`excerpt` 存划线原文，`cfi` 存 `zenread-highlight:<标注 id>:<书 id>:<CFI>`（`HighlightRef`，CFI 里有冒号也能解析）。点按引用直接打开该书的该 CFI，即使标注后来被删除也能跳到原位置。
- 和阅读页的 AI 面板一样，只保存回答里实际引用到的条目。

## 6. 隐私

- 私密书的标注一律不参与，**私密书架处于打开状态时也不参与**：打开状态只记在书架页 ViewModel 的内存里（§21），其他页面拿不到；笔记页同样一律不显示私密书的笔记，这里保持一致。
- 已有对话里，如果某本书后来设为私密，它的引用卡片和引用链接会隐藏；但回答正文已经生成，不会改写。
- 发给对话模型的只有本次检索到的条目（以及之前几轮的问答）。
- 开启语义检索（配置了 embedding 模型）时，为了建立索引，每条划线的文字（原文 + 笔记）会发送给向量模型的服务商一次，提问时问题本身也会发送；空状态页上有说明。没有配置 embedding 时只做本地关键词检索。

## 7. 测试与未验证的部分

- 单元测试：`HighlightRetrievalLogicTest`（差异计算、颜色只改签名不改内容哈希、过滤 SQL 与内存过滤、标签编码、查询词清理、追问、全量判断、排序）、`HighlightPromptTest`（引用编码、编号、条目格式、截断、预算、历史裁剪、与共用引用工具的配合）、`HighlightCorpusTest`（私密书、书签、空标注被排除）。
- 未在设备上验证：FTS5 的 `bm25()` 与 JOIN 过滤的实际查询、向量化的应用作用域任务、界面。
