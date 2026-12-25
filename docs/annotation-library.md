# 标注库：标签、搜索、筛选、颜色命名

笔记页从「按书列出全部标注」升级为可检索的标注库。本文记录设计决定，合并时整合进 ARCHITECTURE.md（建议作为新的一节，并在 §5 的数据库版本列表里补上 v8）。

## 1. 数据库 v8（标签）

手写 `MIGRATION_7_8`，由 `MigrationTest.migrate7To8_addsTagTablesThatCascadeWithAnnotations` 和 `tagDao_replacesCanonicalizesAndPrunes` 覆盖。

| 表 | 变更 | 用途 |
|---|---|---|
| `annotations` | 新增 `tags_updated_at`（默认 0 = 从没改过标签） | 标签集合自己的时钟，与 `updated_at` 分开 |
| `tags(name 主键 COLLATE NOCASE, created_at)` | 新表 | 标签本身；**标签名就是全局 id** |
| `annotation_tags(annotation_id, tag COLLATE NOCASE)` | 新表，主键 `(annotation_id, tag)`，`tag` 有索引 | 标注与标签的多对多关联 |

- 外键：`annotation_tags.annotation_id → annotations.id` 级联删除（删书 → 删标注 → 删关联）；`annotation_tags.tag → tags.name` 级联删除、级联更新（以后做「重命名标签」只改 `tags` 一行）。
- 为什么用名字当 id：同步只需要「这条标注带哪些名字」，两台设备独立建的同名标签天然是同一个，不用为标签再设计一套 uuid、墓碑和合并规则。代价是重命名要改关联，外键的 `ON UPDATE CASCADE` 已为此留好。
- 大小写：`NOCASE` 让 SQLite 把 `Quotes` 和 `quotes` 视为同一标签（只折叠 ASCII）。Kotlin 侧 `AnnotationTags.normalizeAll` 再按 `lowercase()` 去重（覆盖非 ASCII），并优先沿用已有标签的写法。显示时一律通过 `JOIN tags` 取规范写法；`annotation_tags.tag` 保留写入时的原样，同步记录用它，避免两台设备因写法不同反复改写。
- 规范化（`AnnotationTags.normalize`）：去掉首尾空白和开头的 `#`，内部连续空白压成一个空格，最长 40 字符，空串丢弃。输入框里的 `,` `，` `、` 和换行都会切分出多个标签。
- 不用的标签自动清除：`TagDao.replaceTags`、`AnnotationDao.delete` 和同步应用记录后都会删掉没有任何关联的 `tags` 行。删书时（`BookDao`）不清，残留的行不影响任何查询（「所有标签」只统计有关联的），下次改标签时清掉。
- `annotation_tags` 已加入 `SYNCED_TABLES`，改标签会触发同步调度。

## 2. 同步：新记录种类 `annotationtags`

```json
{"kind":"annotationtags","id":"<标注 uuid>","updatedAt":…,"device":"…","data":{"tags":["人物","金句"]}}
```

- 一条记录 = 一个标注的**整个标签集合**，按 `annotations.tags_updated_at` 最后写入者胜。`tags` 按自然顺序排序，规范化（`normalized()`）时也会排序，所以集合相同就视为内容一致。
- 从不写墓碑。标注被删后，云端这条记录留着但不会应用（找不到标注就跳过），和「本机没有这本书的标注」一样处理。
- 应用顺序：标注之后（phase 4），所以同一次同步里新到的标注能马上带上标签；删书改到 phase 5。
- 同步选项「标注」关闭时，标签记录也不发布、不应用。
- 远端应用标注记录时保留本地的 `tags_updated_at`（标注行被整行 `@Update`）。

**为什么不把 `tags` 放进 annotation 记录的 `data`**：旧版本会丢字段。`SyncRecord.normalized()` 和 `RoomSyncLocalStore.upsertAnnotation` 都按 `AnnotationData` 解码再编码，未知字段被丢掉（`SyncMergeTest.annotationData_dropsUnknownFieldsWhenReencoded_soTagsHaveTheirOwnKind`）。旧设备应用后，本地快照发出的版本 `updatedAt` 相同但没有 `tags`，内容不同时按 `device` 比较，旧设备可能胜出并把无标签的版本发布出去；旧设备只要改一下笔记或颜色，更新的时钟也会让标签丢失。这和 §16 `bookgroup`、`bookhidden` 不并进 `book` 记录是同一个理由。新种类对旧版本是未知种类：照常合并和压缩，不应用，所以不会被破坏。

**已知限制**：两台设备离线时各自给同一条标注改了标签，后改的整组覆盖先改的，不做并集（做并集需要逐个标签的墓碑）。标注被「同一范围」去重（§5.3）时，落败那条的标签随之丢弃。

测试：`SyncEngineTest` 的 `annotationTags_reachTheOtherDeviceAndConverge`（传到另一台、并发修改收敛、清空也能同步）、`annotationEdits_keepTagsAndTagEdits_keepTheAnnotation`（笔记与标签分别修改互不覆盖）、`tagsOfADeletedAnnotation_areIgnored`。

## 3. 查询接口（给其他功能用）

`data:library` 的 `AnnotationRepository`：

| 方法 | 说明 |
|---|---|
| `observeAll()` / `observeForBook(id)` | `Annotation` 现在带 `tags`（规范写法，按 `AnnotationTags.ORDER` 排序） |
| `observeTags(): Flow<List<TagUsage>>` | 所有在用的标签及标注数，最常用在前 |
| `observeTagNames(): Flow<List<String>>` | 同上，只要名字（输入提示用） |
| `observeMatching(filter, includeHiddenBooks = false)` / `find(…)` | 按 `AnnotationFilter` 查询，默认排除私密书 |
| `observeByTag(tag)` / `observeByColor(hex)` / `observeByBook(id)` | 常用的单条件快捷方式（不含书签） |
| `restore(annotation): Annotation?` | 撤销删除：用**新的 uuid** 重新插入，保留颜色、笔记、标签和创建时间。原 uuid 已有删除墓碑，同步时墓碑永远胜出，沿用它会再次被删掉。同一范围已有标注时返回现有的那条；书已删除时返回 null。每日回顾的进度按 uuid 记录，所以恢复后的划线重新开始排期 |
| `setTags(id, tags)` / `setNoteAndTags(id, note, tags)` | 只写有变化的部分，没变就不会再触发同步 |

`core:model` 的 `AnnotationFilter`（纯 Kotlin，有单元测试）：`query`、`bookIds`、`colors`、`tags`、`notesOnly`、`includeBookmarks`。不同维度之间是「且」，同一维度内多选是「或」；空集合表示不限。文字搜索忽略大小写，匹配划线文字、笔记、书名、标签。每日回顾可以直接用 `find(AnnotationFilter(tags = setOf("金句")))` 做主题回顾。

## 4. 笔记页

- **顶栏**：搜索按钮（与书架相同的 `SearchTopBar` 样式，返回键关闭并清空搜索）和溢出菜单「颜色命名」。
- **筛选条**：一行横向滚动的 Chip：「清空筛选」（有筛选时才出现，保留搜索词）、「仅有笔记」、「书籍 ▾」「颜色 ▾」「标签 ▾」。下拉菜单可多选，选择时菜单不关闭；只有一本书 / 一种颜色时不显示对应下拉。Chip 文字显示所选项（选一个显示名字，多个显示数量）。
- 过滤逻辑在 `NotesLibrary.build`（纯函数，有单元测试）：私密书和书签照旧排除；已失效的选择（书、标签、颜色被删）自动忽略，不会因此显示空列表。
- **删除可以撤销**：删除后直接生效，不弹确认框；Snackbar「笔记已删除 · 撤销」。阅读页删除划线同样可以撤销（「标注已删除 · 撤销」）；书签是一键开关，再点一次即可，不提示。
- **空状态**：一条标注都没有时沿用原来的空状态；有标注但没有匹配时显示「没有符合条件的笔记」和「清空搜索和筛选」。
- **卡片**：笔记下方显示标签 Chip，点一下只看这个标签。长按菜单新增「编辑标签」。「编辑笔记」和「编辑标签」打开同一个 `AnnotationEditorSheet`，只是初始焦点不同。
- 按书分组、书摘卡片、导出不变。导出的是**当前列表里显示的**这本书的标注（没有筛选时就是全部）。Markdown 在笔记之后加一行 hashtag：`#金句 #open-question`（标签内的空格换成 `-`，Obsidian / Logseq / Bear 能识别）。

## 5. 编辑组件（`core:designsystem`）

- `TagEditor`：已选标签是可移除的 `InputChip`，输入框按回车或逗号添加，下面用 `SuggestionChip` 列出匹配的已有标签（`AnnotationTags.suggest`：前缀匹配在前，其次包含匹配，各自按使用次数；输入为空时给最常用的 8 个），输入的是新名字时第一个 Chip 是「新建“…”」。
- `AnnotationEditorSheet`：`NoteEditorSheet` 加上标签区。`NoteEditorSheet` 本身没改，仍可单独使用。
- `highlightColorName(hex, names)` / `defaultHighlightColorName(hex)`：颜色的显示名，用户没起名时用「黄色」「绿色」等；不在菜单里的颜色显示 `#RRGGBB`。

## 6. 颜色命名

- 存在独立的 DataStore 文件 `highlight_color_names`（`core:datastore` 的 `HighlightColorNamesRepository`），键为 `name_<RRGGBB>`，值最长 20 字符，空值即删除。映射在 `HighlightColorNamePreferences`，有单元测试。只存本机，**不同步**（以后要同步可以加一种只有一行的记录）。
- 笔记页「颜色命名」对话框给 5 种颜色各一个输入框，占位符是默认名。颜色筛选的 Chip 和菜单显示名字。
- 阅读页选色处：每个色块的无障碍描述是它的名字；用户给任何颜色起过名后，色块下方显示名字（未命名的留空，菜单宽约 300dp）。

## 7. 阅读页改动

- `ReaderScreen`：笔记编辑器换成 `AnnotationEditorSheet`；`SelectionMenu` 追加 `colorNames` 参数，`AnnotationMenu` 追加 `tags`、`onEditTags`、`colorNames` 参数；标签按钮追加在标注菜单按钮行的最后。
- 标签提示和颜色名由新的 `ReaderAnnotationLibraryViewModel` 提供，`ReaderViewModel` 只追加了一个 `saveNoteAndTags`（原 `saveNote` 保留未删）。
- 标注菜单在按钮行上方以 `#标签` 形式显示已有标签。

## 8. 未做 / 待验证

- 没有在设备上验证界面（下拉多选的手感、阅读页菜单在窄屏上的宽度、底部表单与键盘的配合）。
- 没有「标签管理」页（重命名、合并、删除某个标签）；数据结构已支持，界面以后再加。
- 筛选条件和搜索词只存在 ViewModel 里，进程被杀后不恢复。
