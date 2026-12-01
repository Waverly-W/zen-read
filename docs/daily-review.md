# 每日回顾

借鉴 Readwise Daily Review：每天挑几条旧划线回到读者眼前，读者用「多出现 / 少出现 / 不再出现」调整它们以后出现的频率。写于 2026-12-01，基于 `native` 分支 0.8.1。

## 1. 模块

| 模块 | 内容 |
|---|---|
| `data:review` | 选取算法 `ReviewScheduler`（纯 Kotlin）、队列与连续天数规则 `ReviewQueues` / `ReviewStreak` / `ReminderTime`（纯 Kotlin）、独立数据库 `review.db`、`ReviewSource`（从主库读划线）、`ReviewRepository`、偏好 `review_settings`、提醒的 Worker 与通知 |
| `feature:review` | 回顾页 `DailyReviewScreen`（导航键 `DailyReviewKey`）、笔记页顶部的入口卡片 `DailyReviewEntryCard`、设置页 `ReviewSettingsScreen`、主题选择面板、朗读 `ReviewSpeaker` |

依赖方向照旧：`feature:review → data:review / data:tts → core`。`feature:review` 还依赖 `feature:quotecard`，这是 §18 说过的组件库例外。

改到的共享文件（都只追加）：

- `settings.gradle.kts`：两行 include。
- `app`：`build.gradle.kts` 加两个依赖；`ZenReadApp` 加 `DailyReviewKey` 的 `entry`、设置分类 `REVIEW` 的 `when` 分支、参数 `reviewLinks`（通知点按）；`HomeScreen` 加参数 `onOpenDailyReview`，把入口卡片传给笔记页；`MainActivity` 处理通知的 intent。
- `feature:notes` 的 `NotesScreen`：加一个参数 `header: @Composable () -> Unit = {}`，在列表最上面放一项 `header()`。笔记页不依赖 `feature:review`（feature 之间互不依赖），卡片由 `app` 传进来。
- `feature:settings` 的 `SettingsScreen`：枚举 `SettingsCategory` 末尾加 `REVIEW`，列表在「关于」前加一行；字符串在新文件 `strings_review.xml`。设置页本身写在 `feature:review`，因为它要请求通知权限、调度提醒，和回顾的其他部分放在一起更好维护。

没有改主数据库 `ZenReadDatabase`，没有新增第三方依赖（Room、DataStore、WorkManager、androidx.startup 都已在用），「开源许可」不用登记。

## 2. 选什么：回顾对象

- 划线和下划线，有文字或笔记的才算；**书签不算**。
- **私密书（§21）的标注不参与**：`ReviewSource` 的 SQL 里有 `b.hidden = 0`，和小组件的「随机书摘」一样。书设为私密后，它的划线从当天的队列里消失（队列显示时按当前候选过滤）；取消私密后回来，之前的回顾状态还在。
- 读取方式：`ReviewSource` 直接对主库执行一条只读 SQL（`openHelper.readableDatabase.query`），因为 `AnnotationDao` 和 `Annotation` 模型都不带同步用的 `uuid`，而主库正由别的工作修改。这条 SQL 只用到 v6 起就有的列，主库加列、加表都不影响。变化监听用主库的 `invalidationTracker.createFlow("annotations", "books")`。

## 3. 选取算法

`ReviewScheduler.pick(candidates, states, today, count, filter)`，纯函数，有单元测试（`ReviewSchedulerTest`）。每条划线的状态 `ReviewItemState`：等级 `level`（-2..2，默认 0）、`never`、上次回顾的日期 `lastShownDay`、回顾次数。

1. **排除**：标为「不再出现」的；不符合过滤条件的。
2. **等级**决定两件事：
   - 倍率 `2^level`：¼、½、1、2、4；
   - 休息期：回顾后多少天内不算到期：30、14、7、4、2 天。
3. **陈旧度**：距上次回顾的天数，最多算 365 天；从没回顾过的按 30 天算（相当于一个月没见）。
4. **权重** = 倍率 × 陈旧度（至少按 1 天算，所以权重总是正数）。越久没见、越被标为「多出现」，权重越大。
5. **排序**：过了休息期的排在前面，还在休息期的排在后面；每组内部按权重做「不放回加权抽样」（Efraimidis–Spirakis：键 = ln(u) / 权重，从大到小）。u 不来自随机数生成器，而是由（日期, uuid）算出的哈希（64 位 FNV-1a 加 SplitMix64，和小组件 `DailyQuotePicker` 同一个混合函数），映射到 (0, 1]。
6. 取前 `count` 条（默认 5，可设 3–15）。划线不够时，休息期里的也会补上，所以划线很少的人每天仍有完整的回顾。

这样做的性质：

- **确定**：同样的输入在同一天、任何设备上得到同样的队列。
- **概率可解释**：权重是两倍的划线，被抽到的概率大约也是两倍。测试里验证了：+2 对 -2（权重比 16:1）时前者排第一的比例约 16/17；陈旧 90 天对 10 天时约 9/10。
- **稳定**：新增或删除一条划线，只会影响它自己的位置，不会把整个队列打乱（不是 `hash % n`）。

答题（`applyFeedback`）：「多出现」等级 +1，「少出现」-1（都有上下限），「不再出现」设 `never`，「下一条」不改等级。四种都会把 `lastShownDay` 设为今天、次数加一。只有答过的卡片才算「出现过」；只是生成了队列、没有看，不影响下次的选取。

为什么不用 SM-2 这类记忆曲线：回顾的目的是「让旧划线定期回来」，不是背诵，没有「答对 / 答错」。用户能理解的只有「多一点 / 少一点 / 别再来」，所以用倍率 + 休息期，规则可以一句话说清（设置页上就是这么写的）。

## 4. 同一天内的队列不变

队列存在 `review.db` 的 `review_queue`（日期、队列键、位置、uuid、是否答过）。规则在 `ReviewQueues.reconcile`（纯函数，有测试）：

- 当天还没答过任何一张时，队列跟随最新的抽取结果。抽取是确定的，所以没有变化时结果和存着的一样，不会写库；改了每日数量、加了第一条划线，会马上反映出来。
- 答过至少一张之后，当天的队列固定不变，重进页面也一样。
- 显示时去掉已删除或已设为私密的划线；完成判断也只看还存在的卡片。
- 抽新队列时顺手删掉前天及以前的队列。

队列键：每日回顾是 `daily`；主题回顾是过滤条件，如 `book:12`、`color:F6C945`、`tags:a,b`，各自有自己的当天队列。

## 5. 完成与连续天数

- 每日回顾的最后一张答完时，在 `review_days` 记下这一天。主题回顾不计入连续天数。
- 连续天数 `ReviewStreak.current`：和阅读统计 `ReadingStats.streak` 同一规则，从今天往前数连续完成的天数，今天还没做时从昨天往前数。
- 撤销（答题后的 Snackbar）会恢复这条划线原来的状态、把卡片标回未答；如果这一下刚好完成了当天的回顾，也撤回完成记录。

## 6. 界面

- **入口**：笔记页顶部一张卡片「今日回顾 · 今天有 N 条划线等你重温」，完成后显示「今天已完成 · 连续 N 天」。没有可回顾的划线时不显示（笔记页本身已有空状态）。另有通知入口。
- **回顾页**：顶部波浪进度条和「3 / 5」；一屏一张卡片：左侧标注颜色条、划线（衬线字体）、笔记（主题色）、书名、作者 · 章节；卡片底部有朗读、分享卡片（`feature:quotecard` 的 `QuoteCardSheet`）和「跳到原文」（推入 `ReaderKey(bookId, cfi)`，和笔记页的 `onOpen` 一样）。下方四个按钮：少出现 / 多出现 / 不再出现 / 下一条。卡片切换用 `ZenMotion.fadeThrough`。答「多 / 少 / 不再出现」后有可撤销的 Snackbar。
- **完成页**：图标、「今日回顾完成」、连续天数徽章、「主题回顾」和「完成」按钮。
- **空状态**：「还没有可回顾的划线」，说明划线和笔记会每天回到这里。
- **主题回顾**：顶栏按钮打开底部面板，按颜色（带数量的 chip）或按书（带数量的列表）选择，推入新的 `DailyReviewKey(bookId | color)`，返回即回到每日回顾。
- **设置**：「设置 → 每日回顾」，也可从回顾页顶栏进入。每天数量（滑块 3–15）、规则说明、每日提醒开关和时间、「不再出现」的数量和「全部恢复」。

## 7. 朗读

`ReviewSpeaker` 用 `data:tts` 的 `TtsEngineFactory` 直接创建用户在「设置 → 听书」里选的引擎（系统、离线、Edge、OpenAI 兼容），用同样的音色、语速和音调，把划线按句切成不超过 300 字的段依次读出。所选引擎失败（离线语音包没下载、没网、没密钥）时退回系统引擎。正在听书时先暂停听书，避免两个声音重叠。

没有走 `TtsPlaybackController`：它的文本来源是 foliate-js 页面上的朗读游标，不适合读一段独立的文字。代价是：没有通知栏控制、不申请音频焦点、离开回顾页就停止。对一条几秒到几十秒的划线来说够用。

## 8. 提醒

- 默认关闭。打开时，Android 13+ 先请求 `POST_NOTIFICATIONS`；拒绝则开关保持关闭。权限或通知被关掉时，设置页显示提示和「打开通知设置」按钮（回到页面时重新检查）。
- 调度（`ReviewReminder`）：一个唯一的一次性 WorkManager 任务，延迟到下一个提醒时刻（`ReminderTime.millisUntilNext`，按本地时区，处理夏令时，有测试）。任务运行时用 `APPEND_OR_REPLACE` 排下一次，不会取消正在运行的自己（和小组件的午夜任务一样）。改时间或关掉时用 `REPLACE` / 取消。
- 任务运行时：今天的每日回顾还没完成且还有卡片，才发通知「今天有 N 条划线等你重温」；`review_settings` 里记下发过通知的日期，同一天不会发两次。
- 进程启动时 `ReviewReminderInitializer`（androidx.startup，依赖 `WorkManagerInitializer`）直接读 DataStore，提醒开着就用 `KEEP` 排一次，修补万一断掉的链；不依赖 Hilt。
- 点通知：显式 intent 打开启动 Activity，动作 `com.zenread.action.OPEN_DAILY_REVIEW`，`SINGLE_TOP | CLEAR_TOP`（和小组件 `WidgetLinks` 同一做法）。`MainActivity` 在冷启动和 `onNewIntent` 时处理，从最近任务重新打开时不处理；`ZenReadApp` 退回主页后推入 `DailyReviewKey()`。
- 通知渠道 `daily_review`，默认重要性。

## 9. 持久化

`review.db`（Room，v1，导出 schema 到 `data/review/schemas/`），不是缓存，以后改表要写迁移，不能 destructive。

| 表 | 列 |
|---|---|
| `review_items` | `uuid` 主键（标注的同步 uuid）、`level`、`never`、`last_shown_day`、`times_shown`、`updated_at` |
| `review_queue` | 主键（`day`, `queue_key`, `position`）、`uuid`、`done` |
| `review_days` | `day` 主键、`completed_at`、`count` |

没有外键（标注在另一个库里）。标注被删除后，它的 `review_items` 行不再被读到，自然失效；不主动清理，因为私密书的划线也暂时不在候选里，清理会把它们的状态一起删掉。每行只有几十字节。

偏好在 DataStore 文件 `review_settings`：`daily_count`、`reminder_enabled`、`reminder_minute`、`reminded_day`；缺失或越界都回到默认值（`ReviewPreferences.read`，有测试）。

## 10. 以后接同步

本期不同步。用 uuid 做键就是为同步准备的。接入时：

- `review_items` 作为一种新记录（例如 `review`，id = 标注 uuid，data = `{level, never, lastShownDay, timesShown}`，时钟 = `updated_at`），按 §5.3 的「最后写入者胜」合并。和 `bookgroup` / `bookhidden` 一样单独成一种记录，不并进 `annotation`，免得旧版本丢字段。标注的墓碑到了，对应的回顾状态可以一并删除。
- `review_days` 是集合，按天取并集即可，不需要墓碑（撤销完成只在当天、本机发生，可以接受不同步撤销）。
- `review_queue` 不同步：它是本机当天的视图，两台设备的队列由同样的算法和同步后的状态各自算出，状态一致时队列也一致。
- `review_settings` 是本机偏好，不同步。
- 同步引擎在 `data:sync`，它需要读写 `review.db`，可以由 `data:review` 提供一个导出 / 应用变更的接口，同步模块依赖它。

## 11. 主题回顾与标签（留口子）

- `ReviewFilter(bookId, color, tags)` 已经有 `tags` 字段（命中任一标签即可），`ReviewCandidate.tags` 已存在，`ReviewScheduler.pick` 和 `ReviewFilter.key`（`tags:a,b`）都已处理，并有测试。
- 合并标签功能后要做的：
  1. `ReviewSource.candidates()` 填充 `tags`（对标签表再查一次，按标注分组），并把标签表加入 `ReviewSource.TABLES`；
  2. `ReviewRepository.themes()` 和 `ReviewThemes` 加标签维度；
  3. `DailyReviewKey` 加 `tags` 字段并传给 `filter`，`ReviewThemeSheet` 加「按标签」一节。

## 12. 已知限制与未验证

- 没有在设备上看过：回顾页在小屏和平板上的观感、深色模式、通知的准时程度（WorkManager 在低电耗模式下会推迟）、点通知的冷启动和热启动两种跳转、朗读的各引擎和回退。由合并方统一检查。
- 日期按设备当前时区；跨午夜时停在回顾页，答题会作用到新一天（那一天的队列里没有这张卡片，答题只更新状态）。
- 「下一条」也算回顾过，会进入休息期。
- 一天只发一次提醒；提醒时间之后才打开提醒，当天不会补发。
