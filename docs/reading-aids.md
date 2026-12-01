# 阅读辅助：剩余时间、时钟、专注模式

借鉴 Readwise Reader 的三个阅读页小功能。设置都在阅读页排版面板（`TypographySheet`）的末尾，界面在 `feature/reader/.../aids/ReadingAidOptions.kt`。偏好存在 `reader_settings` DataStore（`core:datastore` 的 `ReaderAidPreferences`，键 `progress_info`、`reader_clock`、`focus_mode`，存枚举名，未知值回落默认值，有单元测试）。**默认全部关闭**，老用户升级后阅读页没有任何变化。

| 设置 | 字段 | 取值 | 默认 |
|---|---|---|---|
| 进度信息 | `ReaderSettings.progressInfo` | `OFF` / `TIME_LEFT` / `PAGES_LEFT` / `PERCENT` | `OFF` |
| 时钟 | `ReaderSettings.clock` | `OFF` / `TIME` / `TIME_AND_BATTERY` | `OFF` |
| 专注模式 | `ReaderSettings.focusMode` | 开 / 关 | 关 |

## 1. 剩余阅读时间 / 页数

### 1.1 能拿到什么

foliate-js 的 `relocate` 事件里有：

- `section {current, total}`：第几节；`chapterLocation {current, total}`：本节第几屏 / 共几屏（滚动模式按视口高度折算）。这两项 `book.js` 已经通过 `onRelocated` 发给宿主（`ReaderEvent.Relocated.section`、`chapterPage` / `chapterPages`）。
- `location {current, total}`：全书按 1500 字节一格的「位置」；`time {section, total}`：本节、全书剩余的「分钟」，是 foliate-js 按**每分钟 1600 字节**固定换算的（`view.js` 的 `new SectionProgress(sections, 1500, 1600)`），字节是章节文件大小，含标签。这两项 `book.js` 没有发给宿主。

foliate 自带的 `time` 不能直接当剩余时间：1600 字节 / 分钟对中文（UTF-8 每字 3 字节）和英文差别很大，也不随读者变化。但它乘回 1600 就是**剩余字节数**，与排版无关，正好用来做本书的「长度单位」。

不改 foliate-js：项目自己的 `reader/src/zen-reading-aids.js` 提供 `position()`，读 `reader.view.lastLocation.time` 和各节大小，返回 `{index, sectionBytes, sectionLeft, totalLeft, totalBytes}`。宿主在每次 relocate 后（延迟 120 ms，新的移动会取消旧的查询）用 `ReaderController.evaluateAsync` 调一次（`ReadingAidsScript.position`，解析在 `BookPosition.parse`，有单元测试）。不新增 `ReaderEvent`，也不改 `ReaderController`。只在进度信息选了「剩余时间」或「剩余页数」时才查询。

### 1.2 阅读速度

两级，都在 `data:stats`（`ReadingPace.kt`，纯 Kotlin，有单元测试）：

1. **字节速度（首选）**。`PaceMeter` 在阅读页打开时测量：相邻两次「用户翻页」（`Relocated.userAction`，且不在听书）之间算读了一页——间隔在 1 秒到 5 分钟之间、向前移动且不超过 3 屏（至少 6000 字节）才计入；跳转、往回翻、长时间停留、重新排版、听书都不计，下一段从新位置重新开始。离开前台时断开。累计满 1 分钟起，每分钟和退出时把这一段（会话 id、书 id、字节数、时长）写入独立 DataStore 文件 `reading_pace`（只保留最近 200 段，不同步）。字节速度与字号、页边距、单双栏、滚动还是分页都无关。
2. **统计页数速度（回退）**。§14 的 `reading_sessions` 记录了每段阅读的时长和翻页数。取最近 90 天的阅读（不含听书）段，单位是「页 / 分钟」。只在**分页模式**用：滚动模式下每次滚动停下都会被记成一次翻页，页数没有意义。

估算规则（`ReadingPace.estimate`）：去掉不到 1 分钟的段和速度不合理的段（字节 100–40000 / 分钟，页 0.1–20 / 分钟）；只取最近 20 段（字节）/ 30 段（页）；求中位数，去掉偏离中位数 2.5 倍以上的段（发呆、跳读）；剩下的段**总量除以总时长**（长段权重大）。累计不足 5 分钟（字节）/ 10 分钟（页）视为数据不足。先用本书的数据，不足再用所有书的（`ReadingPace.forBook`）。

统计记时有「最后交互后 3 分钟才停表」的规则（§14），所以页数速度略偏慢；中位数筛选能去掉最极端的段，其余偏差接受。

### 1.3 剩余量（`RemainingReading`，纯函数，有单元测试）

- **本章剩余页** = `chapterPages − chapterPage`（不含当前页）；为 0 时显示「本章最后一页」。
- **全书剩余页** = 本章剩余页 + 本章之后的字节 × 页 / 字节。页 / 字节按本次打开后见过的各节算（该节的屏数 ÷ 该节字节数，忽略 3000 字节以下的封面、扉页，除非只有这些）。字号、行距、边距、翻页方式、单双栏或窗口大小一变就清空重算。
- **时间**：有字节速度时，本章 = `sectionLeft ÷ 速度`，全书 = `totalLeft ÷ 速度`；否则用页数速度，`(剩余页 + 0.5) ÷ 速度`（当前页平均还剩一半）。
- **显示取整**（`roundMinutes`）：不到 1 分钟显示「不到 1 分钟」；1 小时以内向上取整（不少报）；1 小时以上取到最近的 5 分钟，显示「X 小时 Y 分钟」。全书前面加「约」。

### 1.4 显示位置

- 菜单关闭：页脚右侧，页码前，例如「本章剩余 12 分钟 · 18 / 30」。
- 菜单打开：进度卡片百分比后面，例如「34% · 本章剩余 12 分钟 · 全书剩余约 3 小时 20 分钟」。拖动进度条时隐藏（说的是旧位置）。
- 「剩余时间」在速度未知时退回显示页数；「百分比」在页脚显示全书百分比，进度卡片本来就有百分比，不重复。
- **PDF 和旧版 WebView 打开的 CBZ**：每页一节，剩余页 = 总页数 − 当前页；时间只用**本书自己**的页数速度（PDF 的一页不是一屏文字，别的书的速度不适用）。
- **原生漫画阅读器**：「剩余时间」和「剩余页数」都只显示剩余页数（一页漫画读多久差别太大），「百分比」显示百分比，都在页码卡片上（`comicPagesLeft`）。漫画没有页脚，不显示时钟。

## 2. 时钟

菜单关闭时显示在页脚左侧（`aids/ReaderPageFooter.kt`，原来 `ReaderScreen` 里私有的 `PageFooter` 挪到这里并加了两个参数）：时间按系统 12 / 24 小时制（`DateFormat.getTimeFormat`），每到整分钟刷新；可选电量（粘性广播 `ACTION_BATTERY_CHANGED`，只在开着时注册）。菜单打开时系统状态栏会出现，自带时钟，所以不重复显示。

- **配色**：与章节名、页码一样用页面主题的文字色，透明度 0.6，11 sp，跟随阅读主题（包括自动深色、AMOLED）。
- **刘海 / 挖孔**：放在页脚而不是顶部。竖屏时挖孔在顶部，不会挡住页脚；横屏时挖孔在侧边，页脚额外加 `displayCutout` 的水平内边距。底部本来就预留了导航栏高度 + 20 dp 的页脚空间，WebView 排版不变，开关时钟不会重新分页。
- **双栏**：页脚横跨整个页面，时钟在左下角、页码在右下角，不跟随某一栏。
- 章节名改为占剩余宽度并省略号截断（原来固定占 70%，加了剩余时间后可能和右侧重叠）。

## 3. 专注模式

当前段落之外的文字降到 35% 不透明度。实现全在 `zen-reading-aids.js` 的 `setFocus()`，宿主通过 `ReadingAidsScript.setFocus` 在页面就绪、开关变化、听书开始 / 结束时调用；从没开过就不加载这个模块。

- **样式注入**：每个章节文档（含连续滚动时同时存在的多个）用 `adoptedStyleSheets` 挂一张构造出来的样式表，不往 DOM 里插 `<style>`。规则只作用于「叶子块」（`p`、`li`、`h1`–`h6`、`blockquote`、`div` 等，且里面不再有块元素，用 `:has()` 判断），避免嵌套块的透明度相乘；当前块加属性 `data-zen-focus-current`，根元素加 `data-zen-focus`。只加属性，不增删节点，CFI、标注、搜索、朗读偏移都不受影响。高亮和划线画在 overlayer 上，不会被淡化。
- **当前段**：
  - 滚动模式：视图中心点所在的块（换算到该章 iframe 的坐标后 `elementFromPoint`，落在段间空白时取最近的块）。在 `relocate` 时更新，foliate-js 滚动停下后才发 relocate，所以滚动中不会闪烁。
  - 听书（滚动和分页都可以）：`view` 的 `tts-progress` 事件给出正在朗读的 CFI，解析到当前屏幕上的文档后取其所在块；朗读位置还没出现在屏幕上时保持上一段。
- **分页模式不听书时不生效**。考虑过「点按的段落」：分页时点按已被翻页区和呼出菜单占用（左 30% 上一页、右 30% 下一页、中间开关菜单），再加「点段落设为当前段」会和这些冲突；而且一页本身就是一屏能读完的量，读者是整页整页往后翻，每读一段都要点一下才能推进，反而打断阅读。所以分页模式下只在听书时跟随朗读段落，设置项的说明里写明了这一点。
- PDF、CBZ 不提供（固定版式，文字层盖在图片上或根本没有文字）；`isFixedLayout` 时脚本直接清除效果。
- WebView 低于 105 不支持 `:has()`，规则整体失效，效果是不淡化（不会出错）；低于 100 用的旧 `dist/bundle.js` 不加载这个模块的条件也一样成立，只是 `import()` 失败被忽略。

## 4. 改动的共享文件

都只追加或做最小改动：

- `core:model` `ReaderSettings`：末尾加三个字段（新枚举在新文件 `ReadingAids.kt`）。
- `core:datastore` `ReaderSettingsRepository`：读写各加一行，调用 `ReaderAidPreferences`。
- `feature:reader` `ReaderScreen.kt`：加 `rememberReadingAids(...)` 调用，页脚改用 `ReaderPageFooter`（删去原私有 `PageFooter`），`ReaderChrome` 多传一个 `progressNote`。
- `ReaderChrome.kt`：末尾加可选参数 `progressNote`，进度卡片的百分比后面显示它。
- `TypographySheet.kt`：末尾加一行 `ReadingAidOptions(...)`。
- `comic/ComicReaderChrome.kt`、`comic/ComicReaderScreen.kt`：加可选参数 `pagesLeft`。
- `reader/engine/src/main/assets/reader/UPSTREAM.md`：「Additions」登记 `zen-reading-aids.js`。

## 5. 已知限制与未验证

- 字节含标签，标签多的书（如每段带大量 class 的 EPUB）字节速度在书与书之间不完全可比；本书数据足够后只用本书的，偏差主要出现在刚开始读一本新书时。
- 全书剩余页用见过的章节估页密度，图多的章节和纯文字章节密度不同，所以全书页数只是「约」。
- 只有打开了「剩余时间 / 剩余页数」才测量字节速度；刚打开时若没有历史数据，滚动模式要读约 5 分钟才出现时间，此前显示页数。
- MOBI / FB2 的节大小由各自的解析器给出（MOBI 是文本长度），与 EPUB 的文件大小口径不同，但同一本书内一致。
- 没有在设备上验证：页脚在各种挖孔屏 / 横屏下的位置、专注模式在连续滚动和竖排（`vertical-rl`）书里的取段效果、长章节下 `:has()` 规则的性能、电量广播在各厂商系统上的表现。
