# Web 客户端实施计划（M3 已上线试用，待真实 WebDAV 验收）

> **当前状态（2026-12-24）：** 以 §15（M2）和 §14（M1）为准。T06–T12 已在受控环境通过，M2 已上线试用（§15.6）；T05 的三例 Android 真机测试已通过（§15.7），D02 的合并门禁解除，已应用户要求合入 `native`（§15.9）。下文其他“M1 未解锁”的说法是当时的记录。

> **给 OMP 编码子 Agent：** 用户批准本地开发，所有编码使用OMP并遵循直接依赖/设计审阅/实现验证。T01–T04已实现，正式项目Chrome157与Firefox162完整116项通过；T05只剩Android指定设备动态，三例已编译/审阅但未安装执行。不得提前T06–T12，无模拟器/个人设备操作或提交/推送/部署授权；最新以§13.2最后记录为准，前文失败/复验均为保留历史。

**Goal:** 在现有 Android 同步协议与单份阅读引擎上，分阶段提供桌面 EPUB 阅读和笔记整理 Web 客户端。

**Architecture:** A 应用壳持有内存凭据和分区 IDB，R 异源可信画布仅收 File/当前标注/受限配置。同步纯逻辑提取为 runtime-neutral 内核；浏览器 IO 独立实现，CLI 保留兼容薄入口。双源离线、锁、并发版本及 Android 旧入口先过 M0，再交付 M1/M2。

**Tech Stack:** Vite + React + TypeScript、Dexie/IndexedDB、双 Service Worker、Web Locks、现有 foliate-js；T01 精确依赖和独立 lockfile 已落地，版本与来源见 §7。业务入口及 SW 尚未实现。

---

## 1. 基线与执行合同

- 需求及设计基线：[Web 详细设计](../web-client.md)，W01–W10；仓库 `a22e7dfbb00accc0946f9499820f3508ef2da7f0` / Android `0.19.0`。
- 用户已批准启动实施；T01–T04实现已交付，最新类型/294单元/真实Chrome58项及分发核验均通过。T05整体仍blocked，详细证据与外部条件见§13；这些不等于完整M1/M2产品可用。
- 固定建议：M1 内部 Alpha 只发布进度、标注只读；M2 公开 v1 增标注/笔记/书签写入及 Markdown 导出，标签只读。本地上传、标签写入、云书架整理不属于 v1。
- 唯一实施工作区为 `/tmp/zen-read-web-engineering-20261220`，detached 基线为上述提交；已增加 T01 `web/` 工程，设计与执行状态回写本文及 `docs/web-client.md`。主仓库 `/home/waverly/workspace/zen-read` 不编辑，任何 `tools/`、签名及用户配置不得触碰。
- 用户授权本地开发、必要项目依赖准备与受控测试；T01 独立实现工单已授权项目级忽略 lifecycle 的依赖安装，集成者已统一执行类型/单元及预期阻断构建。无 commit/push/生产部署授权；真实 DAV 账号、用户书籍、外部写探针另请求授权。正式域名由用户决定，不在 Agent 内重启承载 RPC 的服务。
- 集成者为主 Agent，只核对基线、分派、审阅、集成与统一验证，不在主目录直接实现。所有编码（含配置与集成修复）交给明确 owner 的 OMP 编码子 Agent，在批准的隔离工作区完成；主 Agent 是共享配置的单一集成负责人，不意味着可绕过角色限制自行实现。
- 每项编码任务都先提交设计/接口/文件边界及验收样例，规格/安全审阅通过才发放实现授权；实现后做质量审阅，再由集成者统一验证。T01 也分“合同设计→审阅门禁→隔离工程实现”，不能同一工单未经审阅直接写完全部配置。
- 每任务先编写验收样例/测试，再实现最小变更，交集成者统一执行；**子 Agent 中途不得运行 build/test/lint/formatter**。任一级审阅失败返回原 owner，不把看板状态、HTTP 200、文件存在当业务验收。

## 2. 任务表与直接依赖

任务表定义后续 owner 职责，不代表实现已经派发；测试路径也是计划路径，不声明当前存在。T00 批准及 T01 当前设计状态见 §7。

|ID / owner|direct deps|唯一文件边界|非目标|可观测验收与审阅门禁|
|---|---|---|---|---|
|T00 用户 + 集成者|无|本计划、`docs/web-client.md` 的决策基线|不写代码/不访问账号|范围、两源、支持矩阵/授权边界有明确决策；不同意则回设计|
|T01 工程合同子 Agent（隔离实现；主 Agent 集成配置）|T00|`web/package.json`/独立锁、`web/vite*.ts`、`web/scripts/*`、`web/src/reader/protocol.ts`、`web/src/security/*`、`web/test/unit/contracts.test.ts`|不建根 Node workspace、不搬 KMP、不实现 UI 业务|先审合同设计/许可/双产物与打包方案，再授权配置实现；脚本确实存在才可调用|
|T02 引擎适配 owner|T01|`reader/engine/src/main/assets/reader/src/book.js`、该目录所需入口及 `UPSTREAM.md`；`web/reader-host/index.html`、`adapter.ts`、`web/src/reader/controller.ts`、`mapping.ts`；`web/test/unit/reader-protocol.test.ts`|不改 Android 业务、不动旧 URL 语义、不拷长期引擎|File 保留名称/MIME；有限桥接；UUID 映射；Android URL/standby 与 Web 入口分别可验证|
|T03 同步内核 owner|T01|`packages/sync-core/{package.json,src/*,LICENSE}`；`cli/src/sync/{record,merge,layout,errors}.js` 薄入口；`cli/scripts/vendor-sync-core.mjs`、`cli/package.json` 的 prepare/prepack 链、对应 `cli/test/*`|不改 CLI IO/权限，不发布独立 registry 包，不写 Web transport|固定复制内核到 cli/vendor/sync-core 并纳入 npm pack；纯逻辑/错误类型身份/协议向量不变；脱离仓库可运行|
|T04 架构试验 owner|T02,T03|`web/app/index.html` 最小试验壳、`web/app/sw.ts`、`web/reader-host/sw.ts`；`web/test/browser/m0.spec.ts`、`web/test/fixtures/{epub,dav}/*`|不做正式 UI、不触真实 DAV、不改 T02 桥接|双 SW/版本握手、合法合成书、受控 DAV、sandbox/锁/恶意书场景齐全；证据待统一执行|
|T05 集成者 + 安全审阅者|T04|M0 审阅记录回写本文；必要修复退回所属 owner|不静默同源降级、不用 Node fixture 代渲染|统一执行 A01–A04、锁/竞态试验；实际 DAV 另授权；M0 门禁明确通过/阻断|
|T06 存储/用例合同 owner|T05|`web/src/storage/*`、`web/src/domain/{workspace,contracts}.ts`、`web/test/unit/storage.test.ts`|不发网络、不做 UI、不迁移其他平台数据库|先冻结 Storage API 与 SyncFacade 合同，再实现存储；分区/不可变 pending/迁移/配额/备份契约可验证|
|T07 浏览器同步 owner|T06,T03|`web/src/sync/*`、`web/src/domain/sync.ts`、`web/test/unit/sync.test.ts`、`web/test/browser/sync.spec.ts`|不发布标注、不压缩/删除远端、不写探针默认开启|M1 只发自身进度；完整列表/坏 hash/较新版本拒写；S/S' 精确 prune；下载按 ws 校验|
|T08 界面 owner|T06,T02|`web/app/src/*`、`web/src/domain/reader.ts`、`web/test/browser/ui.spec.ts`|不改底层协议/存储、不写标注、不将 mock 验收当产品|只依 T06 冻结 SyncFacade 并行开发；T09 必须接通 T07 真实实现后验证书架/进度/状态，不以假数据交付|
|T09 集成子 Agent + 主 Agent/审阅者|T07,T08|T08 交接后的 `web/app/src/routes.tsx`/注入入口；本计划、设计实测状态、批准后的 `web/README.md`|不把 Alpha 写成公开 v1、不部署、不用 mock 过门|真实 SyncFacade 接通后统一 A05–A10 + A13 子集，CLI/Android 回归；M1 有证据才通过|
|T10 标注 owner|T09|`web/src/domain/annotations.ts`、`web/src/storage/annotations.ts`、`web/src/sync/writable-kinds.ts`、`web/app/src/features/notes/*`、`web/test/{unit,browser}/annotations.*`|不加标签写入/本地上传/云端删书|UUID 双向映射调用合同；同范围去重墓碑；笔记/书签双向；只增加审阅过的出站 kind|
|T11 导出/恢复 owner|T09|`web/src/domain/export.ts`、`backup.ts`、`web/app/src/features/storage/*`、`web/test/{unit,browser}/export.*`|不把 Markdown 当数据库备份、不自动恢复 pending 上云|Markdown 安全可读；版本化备份无秘密；新工作区恢复预览、quota/未保存导出可用|
|T12 集成者 + 审阅者 + 用户|T10,T11|全量统一检查；`web/README.md`、`docs/releasing.md` 的 Web 独立交付节及本计划（届时另获编辑授权）|不自动发布、不越权扩 v1|A01–A14、Android/CLI 兼容、双产物/回退清单与许可证；用户决定是否公开上线|

共享文件规则：不创建根 Node workspace；`web/` 配置/锁和 `web/scripts/*` 由 T01 编码子 Agent 提交、主 Agent 单点集成。T03 仅修改 CLI 必需脚本链并送集成审阅。T10/T11 各守 feature 子目录，顶级路由/导航整合交集成子 Agent，不让多个任务同时改入口；任何边界变化先回写表。

## 3. DAG 与安全并行前沿

```text
T00 → T01 ─┬→ T02 ─┐
           └→ T03 ─┴→ T04 → T05 [M0 gate] → T06 ─┬→ T07 ─┐
                                                └→ T08 ─┴→ T09 [M1 gate]
                                                                ├→ T10 ─┐
                                                                └→ T11 ─┴→ T12 [M2/v1 gate]
补充直接边：T03→T07；T02→T08（表中 direct deps 是权威清单）
```

- **2026-12-23 起：** 用户要求继续开发 M1，T05 → T06 不再是启动门禁，改为合并门禁（D02，见 §14）。以下为当时记录。
- 当前唯一前沿T05：T01–T04代码门禁与Chrome/Firefox116项证据完成；整体M0尚缺Android旧URL/standby指定设备动态，T06/M1未解锁。其余P1–P5为依赖定义，不是当前执行授权。
- P1：T01 合同冻结、对应工程实现及质量门禁通过后 T02/T03 可并行，分别为引擎/纯协议文件，无共享源码；仅写完合同不足以启动。
- P2：T04 汇总两切片；T05 统一验证并审阅，失败不得越门启动业务切片。
- P3：T06 合同稳定且 M0 通过后，T07/T08 可并行；T08 仅消费冻结 SyncFacade，mock 限局部 UI 开发/测试，T09 接通真实 T07 才可验收，不把 UI 假数据当同步已实现。
- P4：T09 统一集成验证通过后，T10/T11 可并行；顶级路由整合由集成者单独完成。
- P5：T12 统一回归、证据审查、用户上线决策；任何生产执行另请求授权。

## 4. 各任务小步骤与预期行为

以下每步是一项可交接动作；复杂实现拆为若干 2–5 分钟编辑步骤，子 Agent 只编写测试和代码、静态读回，不中途运行工程检查。每个任务交付最小 diff、未决问题、待执行用例，不能伪报测试通过。

### T00：用户实施批准（已记录，非架构验收）
1. 用户明确“写完就开始开发吧”，同意沿详细设计先 M0，再按 DAG 推进 M1/M2；范围仍为 M1 内部 Alpha、M2 v1，无上传、标签只读。
2. 本地目标默认 Chrome/Edge + Firefox；Safari 单列未验收。接受开发双 origin `http://localhost:4173`（A）/`http://localhost:4174`（R），仅 loopback；正式域名及真实 DAV 服务未决定。
3. 批准涵盖隔离工作区本地开发、必要依赖准备、受控测试；不等于技术方案已实测、逐任务实现质量审阅通过或生产授权。当前停止点是 T01 冻结合同交接。

### T01：建立合同与工程边界
1. 先提出工程合同：web 独立 npm，不建根 workspace；依赖/许可/双 origin/协议与文件边界按设计 §3/§4，提交规格及安全审阅，不先写配置代码。
2. 审阅冻结 runtime schema、allowlist/回执/异步事件、session/generation/requestId、URL identity 和不含密码配置；任何协议增删先回审。
3. 门禁通过后另发隔离实现工单，编码子 Agent锁定依赖，写双静态产物/单源引擎复制清单、未来检查脚本及契约测试；主 Agent 只集成。
4. 预期合同与工程实现分别有审阅记录，CLI 不被根 workspace 耦合；T02/T03 在 T01 对应实现与质量门禁通过后才启动。

### T02：受限 File 入口与宿主适配
1. 写合法 File/丢扩展名回归、旧 URL/standby 一次性行为和所有允许事件契约样例。
2. 最小抽出 File 开书路径，Web 入口不 fetch 任意 URL；保留 Android 现有参数、样式及旧桥接，登记 UPSTREAM。
3. 实现 A/R 对称 origin/source 校验、精确 targetOrigin/MessageChannel、超时取消、关闭 generation；不接收任意 eval/方法名。
4. 实现 A 侧 UUID↔安全整数会话映射，未知/旧 ID 拒绝；进度收拢点 CFI，标注范围 CFI 保持不变。
5. 对照读回 CSP/内外层 sandbox、作者脚本禁用、搜索/排版/桌面输入；预期引擎保持一份源码且无凭据/用户库进入 R。

### T03：提取纯同步内核与打包兼容
1. 写 record normalization/canonical/unknown kind/progress 四位小数/墓碑排序的等价向量。
2. 提取无 runtime IO 的最小逻辑，注入字节/哈希能力的边界；Node 与浏览器 IO 不混入纯包。
3. 原 CLI 入口 re-export 到 `cli/vendor/sync-core/src/*`；新增 vendor-sync-core 脚本在 prepare/prepack 从唯一 packages/sync-core/src 复制代码/包说明/LICENSE，发布包缺上层目录时验证保留内置副本；Web alias 指向唯一源码。独立 npm pack 后无仓库外相对路径依赖。
4. 核对 CLI 只发布自身 pending 的权限不变；不在此次提取顺带改变老坏 hash 跳过策略，Web 严格策略写在浏览器层。

### T04/T05：M0 验证与停止门禁
1. 合成合法 EPUB：目录、中文/RTL、范围标注、图片、脚本/外部 CSS/字体/SVG 攻击样例；fixture 附来源/生成说明，不用 `moby` 假 EPUB 测渲染。
2. 写受控 DAV 场景：OPTIONS、Basic、302、401/403、分页/部分列表、MOVE 成败、429/503、坏分段与较新版本；默认只读连接测试。
3. 构造双源顶层/嵌入 SW 准备、关闭后断网冷启动、新旧构建错配、iframe sandbox/partition 拒绝路径；不能由 A SW 假缓存 R。
4. 构造 Web Locks 争用、无 API 只读、S/S' pending、旧账号结果晚到、标注 numericId 错代样例；验证设计合同能表达恢复。
5. T05 由集成者统一执行并记录浏览器/OS/响应头/版本/步骤/证据；Android 旧入口单独记录。目标 DAV/用户样本仅在临时授权后测试，无授权标“未测”。
6. 任一隔离/双源离线/协议兼容核心失败返回设计审阅；不改同源、不删需求冒充过门。预期产物是可审阅的通过/阻断清单，不是只报端口或 HTTP 200。

### T06：事务、迁移和存储生命周期
1. 按设计 §5 定义 workspace 表、索引、镜像/本地投影/不可变 pending、分段/Blob/封面/策略隔离；会话映射只在内存。
2. 写本地 edit 原子事务与时钟规则；sync apply 有界事务复比，镜像/投影/head 同时提交；网络 await 移出事务。快照预算 M0 冻结，超限阻断；不留未设计 staging 表。
3. 写按 versionId 精确 prune 契约，保留 S'；bookhidden 未完成不可见，缓存后来隐藏立即撤下/取消下载。
4. 写 migration/versionchange/高版本拒写、quota/persist/估算用量、按 ws 清理与备份数据契约；预期失败不清库、不显示保存成功。
5. 冻结 `web/src/domain/contracts.ts` 的 SyncFacade：`readSnapshot(ws)` 返回 revision/公开书架/只读标注/保存与同步状态，`sync(ws,signal)`、`download(ws,hash,signal)`、`submitProgress(ws,writerToken,location)`、`subscribe(ws,onRevision)`；storage API 与此合同分别审阅。T07 实现，T08 消费，T09 真接通后验收。

### T07：浏览器 DAV 与 M1 同步
1. 实现 Basic/credentials omit/redirect error 和显式目标根校验；连接只读，写探针是另授权操作，不记录秘密。
2. 实现完整目录/分页、分段 hash/独立版本验证、坏分段严格阻断；缓存仅按 ws；未知 kind 留镜像不重发。
3. 实现账号 sync 锁/冷却预算、事务复比、只发自身 progress、确认最终分段再 prune；writer 锁由读书 domain 统一协商。
4. 实现公开 EPUB/封面按需下载；书文件字节匹配 bookHash 才 ready；封面没有远端可信 digest，仅限额/MIME/安全图像解码并可自算本机 digest，不按 bookHash 验封面。缺文件不删书；取消/换账号拒旧结果。
5. 写故障注入覆盖 S/S'、PUT/MOVE 未知结果、apply 期间编辑、429/503、部分列表；预期网络失败不阻止合法缓存阅读，也不静默降级直 PUT。

### T08/T09：M1 内部 Alpha
1. 依 T06 SyncFacade 建 local/account 书架及本地 EPUB 导入；不隐式关联/上传。T07 未接通时 mock 仅用于隔离 UI 开发，不作为业务证据；已有标注/标签只读。
2. 接目录/搜索/排版、writer 锁、点 CFI 恢复和无效位置提示；重排/恢复/应用同步不写进度，关闭先刷盘后销毁。
   M1 自带 quota/事务失败时的未保存文本复制与简单文本下载、明确未保存提示；即使 M1 当前只有只读笔记，也不能把未来编辑态的逃生合同留空。不依赖 T11 的完整备份/恢复或 Markdown 导出，后两者仍为 M2。
3. 按设计 token/ASCII 布局实现中性阅读面、断点、抽屉/焦点、键盘/输入法边界；顶级路由由集成者整合。
   阅读区按扣除导航/留白后的可用宽度计算栏数；不足设计预算时左右栏互斥/覆盖，不以1200px断点强开全部。书架、notes、搜索与导出候选统一使用公开策略投影，不从原始 mirror 直接取可见内容。
4. T09 由集成子 Agent 将 T08 接到 T07 真实 SyncFacade，主 Agent 统一 A05–A10 与升级/迁移基础验收；须有真实受控 DAV/IDB 变化证据，核对本机/待同步/云确认状态，不接受假数据演示或旧 CLI 结果替代。
5. 记录 Alpha 已支持/阻断组合和剩余问题；没有浏览器离线冷启动证据则不宣称该组合离线可用。

### T10：M2 双向标注
1. 写新 UUID→本地事务→会话数值 ID 回绘、旧 ID 拒绝与出站禁止 numericId 用例。
2. 加标注/笔记/书签写入许可，标签保持独立只读；书写者锁覆盖这些编辑，不扩到其他 kind。
3. 实现同书/type/cfi 确定性去重、输家墓碑 pending、删除不复活；标注范围不按进度规则 collapse。
4. 写 Android↔Web 双向增改删、离线并发/墓碑/标签先到场景，预期协议语义一致而非仅 UI 出现。

### T11：Markdown、备份与恢复
1. Markdown 仅导出当前公开投影的书名/引文/笔记/章节/CFI/标签；正确转义 HTML，排除 private/策略未决内容、凭据与会话 ID。
2. 版本化工作区备份按设计 §5.3 只含公开子集及相关 pending，默认不含 private、未知扩展或原始整库 mirror，清单列出排除范围；v1 不做原始整库导出。校验 schema/hash/workspace，不将此功能变成 M1 简单复制/文本下载的依赖。
3. 恢复进新隔离工作区预览，不将旧 pending 自动上云；退出与删缓存分开确认并告知未同步条数。
4. 写导出读回/备份恢复/损坏或较新格式拒绝样例；预期 Markdown 可读但不冒充无损数据库备份。

### T12：公开 v1 与独立发布决策
1. 集成全部切片，统一运行 A01–A14、单元/浏览器/CLI/Android 回归；比较协议向量和单份引擎源产物。
2. 核查静态双产物、响应头、许可证/源码、升级前刷盘、schema 回退限制与账号残留清理；未测项逐项公开。
3. 回写范围/证据/限制，用户确认是否上线；本地上传若需要另开任务和文件/metadata 中断恢复设计，不重定义本 v1。
4. 预期交付可下载产物和外部部署清单；未经批准不发布、不重启服务、不自动提交。

## 5. 统一检查清单与命令（将来由集成者执行）

本节不是本轮执行记录。先核对环境/工单与脚本实际存在，依赖准备虽获本地范围授权，仍须在实现工单中执行；不在验证命令里隐藏安装、服务重启或部署。每波切片交齐后由集成者统一运行一次对应检查，失败只修相关问题，再做必要复验。

|范围|计划命令/方法|状态与预期|
|---|---|---|
|工作区/范围|`git status --short`、`git diff --stat`、逐文件 diff|已有 Git 命令；确认无用户变更被覆盖、无 tools/ 改动；不能代业务验收|
|CLI 协议/打包回归|`npm --prefix cli test`；授权后在临时输出目录 `npm pack ./cli --pack-destination <临时目录>` 并验证独立安装包|test/prepack 当前存在；提取纯包后须验证 publish 独立性，pack 会运行 prepack，不在本轮执行|
|引擎现有 JS 回归|`node reader/engine/src/test/js/page-run-segments.mjs`、`node reader/engine/src/test/js/comic-vectors.mjs`|当前有这些脚本；是否覆盖改动以内容核对，不替代 Web/Android 入口验收|
|Android 同步/引擎|`./gradlew :data:sync:testDebugUnitTest :reader:engine:testDebugUnitTest`，加模拟器/真机旧入口开书|模块存在；variant/task 与 SDK 可用性实施时先核对；单测不能证明 WebView/真机成功|
|Web 类型/单元|`npm --prefix web run typecheck`、`npm --prefix web run test:unit`|**尚不存在，T01 拟建约定**；必须无类型错，身份/消息/merge/IDB 竞态用例按实际报告|
|Web 浏览器|`npm --prefix web run test:browser`|**尚不存在，T01 拟建约定**；受控双 origin/DAV，目标浏览器矩阵；离线须关闭重开，外部账号不自动包含|
|Web 构建/单源/许可|`npm --prefix web run build`、`npm --prefix web run verify:engine`、`npm --prefix web run verify:licenses`|**尚不存在，T01 拟建约定**；两产物版本一致、引擎来自唯一原路径、许可清单完整|
|业务/上线门禁|设计 §9 A01–A14 的操作记录、网络/存储证据、桌面与窄屏视觉/焦点审阅|不预写成功输出；分清受控服务、真实 DAV 授权样本、Android 真机三类覆盖；生产部署另授权|

检查修复必须守原文件 owner 边界。任一引擎/CLI 修改集成后才由集成者统一回归，不让子 Agent 各自重复整套检查；不以 formatter 重写无关文件。

## 6. 里程碑、决策与交接回写模板

|里程碑|前置门禁|预计交付|本轮状态|
|---|---|---|---|
|设计审阅 / T00|用户批准记录|需求/范围/技术/权限决策|用户已批准本地实施；历史设计质量审阅通过；T01 合同按主 Agent 规格/安全意见修订冻结，架构未测|
|M0|T01–T05|引擎/隔离/双源离线/协议及 DAV 可行性证据|Chrome 与 Firefox 通过；Android 真机三例通过（§15.7）|
|M1 Alpha|T06–T09；合并前须过 M0 的 Android 项（D02）|本地/云 EPUB、进度可写、标注只读与准确离线/保存状态|已实现，受控环境通过；真实 WebDAV 未测；已上线试用（§14）|
|M2 公开 v1|M1 通过；T10–T12|标注/笔记/书签双向、标签只读、Markdown/备份，发布门禁清单|已实现，受控环境通过；真实 WebDAV 未测；Android 真机三例通过；已上线试用（§15）|
|M3 打磨|用户选定范围|大书架、双侧栏、放大显示、手机触屏、Edge|已实现，受控环境通过；已上线试用（§16）|

每任务交接使用以下字段（写到本计划相应记录，不自动新造文档）：
```text
任务ID / owner / 起止基线：
直接依赖及门禁证据：
变更文件、diff统计、接口影响：
满足的W编号 / A验收编号：
子Agent静态读回结果（不得写成运行结果）：
集成者实际命令、环境、输出/证据路径、失败与复验：
规格/安全审阅 → 质量审阅结论：
残余风险、未测项、回退限制：
下一可执行前沿 / 是否获用户授权：
```

决策回写：`D编号 / 日期 / 提出者 / 用户决定或技术审阅者 / 备选与代价 / 影响W与任务 / 实测依据或待测 / 撤回条件`。阻断回写：`失败证据 / 未满足门禁 / 原owner修复范围 / 是否需用户决策`。不存在证据的字段写“未测/待确认”，不填占位通过。

### 本轮设计审阅记录
- 基线 `a22e7dfb`；主 Agent 规格审阅已修复封面校验、协议回执、CLI 打包、并行接口、private 导出与响应布局。
- WebDesignReview 独立只读审阅：APPROVED，仅表示设计质量通过，不是用户批准或架构实测。
- M0/M1/M2 未执行；本轮无 build/test/lint/formatter、安装、提交或部署。T00 已获用户本地实施批准；§7 T01 合同按主 Agent 规格/安全意见修订冻结；下一前沿是另发独立 T01 工程实现工单。

## 7. T01 工程合同（2026-12-20 冻结；本节保留冻结时的阶段说明，当前进度以 §8 为准）

本节是唯一冻结工程方案，不是运行记录。T00 为用户实施批准；主 Agent 已审阅并要求修订 Node 范围、缺 alias 阶段语义及朴素许可清单边界，现已落实。下一步另发独立 T01 实现工单；本切片不自动开始实现。质量审阅与集成者统一验证通过才解锁 T02/T03。任何接口/目录/依赖版本调整回到本节审阅，不静默选择另一方案。

### 7.1 目录、owner 与直接依赖

|owner|本次合同选定的后续文件|交接责任|
|---|---|---|
|T01|`web/{package.json,package-lock.json,.gitignore,tsconfig.json,tsconfig.node.json,vite.shared.ts,vite.app.ts,vite.reader.ts,vitest.config.ts,playwright.config.ts}`；`web/scripts/{build,dev,serve,copy-engine,verify-engine,verify-licenses,test-browser}.mjs`；`web/src/reader/protocol.ts`；`web/src/security/{origins,url,limits}.ts`；`web/test/unit/contracts.test.ts`|独立 npm/ESM 工程，根目录不加 package/workspace；脚本、构建清单、校验函数与合同测试；不建业务入口、SW 或 mock 成功页面|
|T02（依赖 T01 实现门禁）|任务表既定引擎文件；`web/reader-host/{index.html,adapter.ts}`；`web/src/reader/{controller,mapping}.ts`|提供 R 的真实入口与 File/桥；消费 protocol/security，不反向修改 T01 共享配置|
|T03（依赖 T01 实现门禁）|`packages/sync-core/{package.json,LICENSE,src/{index,record,merge,layout,errors}.js}`；既定 CLI 薄入口/脚本及测试|纯 ESM，无 fs/Buffer/Node crypto/DOM；既有可复用内部辅助函数随依赖闭包归入 src，增文件先交审；Web 固定 alias，无 registry 发布|
|T04（依赖 T02,T03）|`web/app/index.html`、`web/app/sw.ts`、`web/reader-host/sw.ts`、既定浏览器测试/fixtures|真实最小试验壳、SW 生命周期/预缓存及受控 DAV；不实现完整 UI。T01 只预留构建接线，不实现 SW|
|主 Agent / 集成者|共享配置单点集成，本文状态与统一运行证据|各 owner 只交最小 diff；跨边界修改退回原 owner，不让 T02/T03 同时编辑锁或配置|

### 7.2 固定候选版本与来源

下列版本于本切片从 npm registry **版本端点读取确认存在**，不是 latest 声明或漏洞/运行兼容性背书；实施时 package.json 使用精确版本（无 `^`/`~`），生成独立 lockfile 锁住传递依赖与 integrity。当前未安装、未生成 lock、未核验完整传递依赖许可/安全公告；发现安全或 peer 冲突须阻断并回审升级，不自动绕过。无路由、schema、SW 框架依赖，M0 不引入 UI 套件。

|类别|依赖固定候选 / registry 来源|元数据许可|
|---|---|---|
|运行时|[react 19.2.0](https://registry.npmjs.org/react/19.2.0)、[react-dom 19.2.0](https://registry.npmjs.org/react-dom/19.2.0)|MIT；react-dom peer 为 react ^19.2.0|
|运行时|[dexie 4.2.1](https://registry.npmjs.org/dexie/4.2.1)|Apache-2.0|
|开发|[vite 7.2.2](https://registry.npmjs.org/vite/7.2.2)、[@vitejs/plugin-react 5.1.1](https://registry.npmjs.org/@vitejs/plugin-react/5.1.1)|MIT；plugin peer 包含 Vite ^7|
|开发|[typescript 5.9.3](https://registry.npmjs.org/typescript/5.9.3)、[@types/node 22.19.1](https://registry.npmjs.org/@types/node/22.19.1)|Apache-2.0 / MIT|
|开发|[@types/react 19.2.2](https://registry.npmjs.org/@types/react/19.2.2)、[@types/react-dom 19.2.2](https://registry.npmjs.org/@types/react-dom/19.2.2)|MIT；react-dom types peer 为 react types ^19.2.0|
|开发|[vitest 4.0.14](https://registry.npmjs.org/vitest/4.0.14)、[fake-indexeddb 6.2.4](https://registry.npmjs.org/fake-indexeddb/6.2.4)|MIT / Apache-2.0；后者只作单元测试，不能证明真实 IDB/SW|
|开发|[@playwright/test 1.56.1](https://registry.npmjs.org/@playwright/test/1.56.1)|Apache-2.0；浏览器二进制另行准备，不在 npm 脚本隐式下载|

工具链范围与 CLI 一致：Node **`^22.22.2 || ^24.15.0 || >=26.0.0`**。主 Agent 本轮实测并通报本机 **Node 26.8.1 / npm 11.19.0**；本子 Agent 未重复检测，采用现有本机工具链，不安装其他 Node/global 包。上述 Vite/plugin 元数据允许 >=22.12.0，Vitest 允许 >=24.0.0，均未排除 Node 26；如真实依赖准备发现 engine/peer 拒绝才回审，不用 `--force` 掩盖。实现时记录 lockfileVersion。应用继续 GPL-3.0-or-later，foliate 复用仓库固定副本；`verify:licenses` 只做朴素闭包清单：读取 lock 与已安装包元数据的 SPDX license、复制现有 LICENSE/NOTICE 文本并标来源，附引擎来源与许可，unknown/缺文本明确失败。不自造许可兼容性分析器，不宣称清单等于法律或安全审计。

### 7.3 双 origin、单份引擎及双产物

- 配置只读取白名单公开环境变量 `WEB_APP_ORIGIN`、`WEB_READER_ORIGIN`：默认 `http://localhost:4173` / `http://localhost:4174`。必须不同 origin、无 userinfo/path/query/hash；HTTP 仅允许这一本地开发组合。开发服务只绑定 loopback，端口占用直接失败，不自动换端口或开 LAN。生产 build 必须显式提供两个不同的 HTTPS origin；正式域名仍待用户决定。不得读取/展开整个 process.env 或把 DAV 配置编入前端。
- `vite.app.ts` root=`web/app`、产物=`web/dist/app`；`vite.reader.ts` root=`web/reader-host`、产物=`web/dist/reader`；应用 `base='/app/'`（2026-12-23 起与落地页同域名），阅读器 `base='/'` 且独占一个 origin，禁止应用与阅读器同源 path 部署。共享 `vite.shared.ts` 仅提供公开配置、alias、目标及输出策略；React 插件只挂 A。M0 首选生产静态产物验收，不把 HMR 模式当 CSP/SW 证据。
- `@zen-read/sync-core` 精确 alias 到 `packages/sync-core/src/index.js`，`@zen-read/sync-core/<module>` 受限到同一 src 内的 `record.js/merge.js/layout.js/errors.js`；Vite、Vitest、TS paths 使用同一清单。T01 可预置 paths/alias，但不得在 T01 协议/security/测试里导入尚不存在的 sync-core 模块，也不得将不存在的 src 入口列成 tsc 必需输入；只校验实际合同文件，使 T01 typecheck/unit 不依赖 T03。完整 build 仍检查依赖并明确阻断，不造替身文件。T03 接线后真实导入缺失必须失败。`allowJs` 只为消费既有纯 JS 内核，不引入 Node polyfill；Node 类型仅 scripts/config 测试配置可见，浏览器配置使用 DOM 类型。
- `copy-engine.mjs` 只从 `reader/engine/src/main/assets/reader/` 生成 `dist/reader/engine/`：清单为 `src/**`、`opencc/**`、`dist/pdf*.js*`、`UPSTREAM.md`，后者仅保留现有静态依赖并不开放 PDF 产品能力；不拷贝旧 `index.html`、`reader-bootstrap.js`、`dist/bundle.js` 作为 Web 入口。T02 从复制后的现代 `engine/src/book.js` 接线；若存在清单外必需资源，回审清单，不偷偷引用 Android 旧入口或构建第二份源码。所有路径须为普通文件且解析后仍在该唯一源目录内。
- `build.mjs` 在构建前检查 T02/T03/T04 的真实输入：A/R index、适配器、纯内核、双 SW 入口缺任何一个均以非零退出并列缺项；T01 阶段完整 build **预期阻断**，不是交付失败被占位消除。清单齐备后使用临时 staging，一次生成两源，全部校验成功才替换 dist；中途失败保留旧完整产物且报告未发布新构建，不把旧产物当本次成功。
- 两次 Vite build 共用一个构建 ID：对排序的输入相对路径/字节摘要、lockfile、公开双源配置生成 SHA-256，取前 16 位作 `buildId`；输入涵盖 Web 源/配置/脚本、sync-core 及被复制引擎，排除 dist/node_modules/测试输出/秘密。不依赖时间戳或“Git clean”推断，改未提交源码也要变 ID。公开编译常量只含 `{protocol:1,buildId,appOrigin,readerOrigin}`。两产物各含 `build-manifest.json`（对应 origin、协议、ID、各自产物路径与摘要、引擎源→产物摘要、许可清单）；自排除 manifest 的自身摘要避免循环。
- T01 build 按顺序生成 A/R 页面与引擎静态资源、生成各自预缓存清单、编译双 SW 为该 origin `/sw.js`、最后生成双 manifest；预缓存清单不含 sw.js/manifest，避免摘要自引用。SW 代码/注册/更新/离线恢复归 T04。SW 仅预缓存同源、当前 buildId 清单，不缓存用户书/凭据/DAV 响应；A 不代存 R。R 顶层准备页与嵌入路径都需 T04 验证。cache 名带 buildId，不能无条件 skipWaiting/删正在使用的旧版本，升级协调和旧缓存清理门禁由 T04 实现。A/R 握手 ID 不同即 VERSION_MISMATCH，阻止打开，不同源降级禁止。
- `serve.mjs` 是只读本地静态验收服务器，不是部署器：分别服务两个 dist 根、校验 Host/origin、拒路径穿越和无清单资源，无任意回显/代理/目录列表；HTML、manifest、sw.js `no-store`，文件名带内容摘要的静态文件可 immutable，其余（含 engine 源路径）必须 revalidate；HTTP 响应头落实设计 §4 CSP/frame-ancestors，并加 nosniff/no-referrer，不设认证或 Domain cookie。DEV 的 HMR CSP 例外只能在 dev 脚本内局部启用，不能写进 build/serve 产物。生产响应头由外部托管配置执行，未验收前不声称可上线。

### 7.4 消息校验与 T02 适配合同

- 明确选择**朴素手写 runtime validator**，不增加 schema 库。`protocol.ts` 导出设计 §4.2 的 union 类型、`PROTOCOL_VERSION=1`、`parseWindowHandshake(value)`、`parsePortMessage(value)`，均返回 `{ok:true,value}` 或 `{ok:false,code}`，错误不回显原始载荷。仅白名单键/判别值可通过，逐层检查 own 属性、有限数、类型和预算；类型断言、JSON.stringify 成功均不等于校验。`limits.ts` 是 A/R 共用常量，不各写一套。
- window 握手仅 `reader-ready:{protocol,buildId}` 与 `reader-init:{protocol,buildId,session,generation}` 两型（含固定 type 判别字段）；init 恰好转移一个 MessagePort，端口首包为绑定 Context/buildId 的 `bound`。接收方另用 `origins.ts` 同时验证 exact origin、expected Window source、精确 targetOrigin、协议/构建 ID。parser 不负责假装检查 MessageEvent.source。R 不接受 query 覆盖可信 A origin。
- session/requestId 为随机 UUID，generation 为正安全整数；eventId 正安全整数且端口内连续递增。命令、回执、事件逐项对应详细设计 §4.2，不新增任意 method/eval/fetch。关联请求事件必须引用当前在途 requestId；自发事件用 null。每请求至多一个 reply；accepted 后用 loadEnd/searchEnd/closed 或 error 事件表示完成，不能再发 completed。T02 维护在途表、取消/超时、重复/旧代隔离；10 秒普通/握手、30 秒开书为初始预算。
- 初始边界：File≤100 MiB、必须是 File 且 `.epub`（大小写不敏感），MIME 仅空或 `application/epub+zip`；CFI/href≤16 Ki 字符、搜索≤512 字符/批≤100 命中、TOC≤10,000节点/深≤16、marks≤10,000、单 note≤64 Ki 字符、普通文本≤16 Ki 字符、整包文本累计≤1 Mi 字符；File/cover Blob 字节独立计额，cover≤20 MiB 且只许 PNG/JPEG/WebP/GIF。Rect 有限且 width/height 非负，fraction∈[0,1]，ID 是安全整数；SafeStyle fontSize 12–48、lineHeight 1–3、theme 只许 paper/dark、desktopPageInput=true、allowScript=false。内部遍历每包最多 100,000 节点（含对象/数组成员），超额明确拒绝，M0 若需放宽必须回审，不截断冒充完整内容。
- T02 已知**内部宿主查询**：现有 `book.js:993` 在 EPUB 路径也 await `onPdfReadingSettings`。R 的固定无秘密引擎查询表须明确将此查询解析为 `null`（EPUB-only 无已存 PDF 配置），不得按未知异步事件 reject 导致开书中断，也不得用“所有未知 callFlutter 都成功返回 null”的通用 shim。该内部查询不增 A/R RPC，不代表支持 PDF；其余引擎必需查询逐项列出、测试后审阅，不吞错。
- T02 已知**坐标映射**：`getPosition:119–124` 给出 R viewport 内 0..1 的 left/top/right/bottom。adapter 以采样时 R 的 CSS viewport 宽高转换为 `{x:left*W,y:top*H,width:(right-left)*W,height:(bottom-top)*H}`，不乘 devicePixelRatio；A 弹层定位再叠加 iframe 的 CSS 边界/缩放，不能把归一化值当 px。测试覆盖 800×600、缩放/resize/滚动与非法倒置矩形，不能仅改字段名。

### 7.5 共用 URL/identity 安全接口与样例边界

- `origins.ts` 提供 `parsePublicOrigins(input)`、`isExpectedWindowEvent(event,expectedOrigin,expectedWindow)`；`url.ts` 提供 `normalizeAccountInput({baseURL,folder,username})`、`resolveDavPath(normalized,segments)`、`parseExternalLink(raw)`；均返回显式结果，不 fetch、不存密码、不输出包含原值的日志。T01 单元测试，T07 必须复用，不另写宽松 URL 解析器。
- account 输入采用 HTTPS；解析前拒 ASCII 控制符、前后空白、反斜杠、authority 中 `@`、任何 query/hash（含空 `?/#`）。路径先检验每段，拒 `.`/`..`、非法百分号编码、编码点/斜杠/反斜杠及 `%25` 二次编码入口；拒重复 `/`（scheme 的 `//` 除外）。再用 WHATWG URL 小写 scheme/host、去 443，保留路径大小写和编码语义，仅统一百分号十六进制大写、不 decode，不折叠大小写/路径；根补单个尾 `/`。folder 输入明确为未编码的相对段串或空串：无首尾 `/`，拒控制符、反斜杠、空段、`.`/`..`、任何 `%` 及 query/hash；逐段 encodeURIComponent 一次得到 canonicalFolder（中间用 `/` 拼接），不能接受预编码 folder 再双重编码，也不能作为绝对 URL 交给 new URL 越出根。用户名非空且无控制符，大小写/Unicode/空格均原样保留，不 trim/转小写。预算 baseURL≤4096、folder≤1024、username≤256 字符。
- identityVersion=1 的输入固定为 `JSON.stringify([canonicalBaseURL,canonicalFolder,username])`（元组无密码、无歧义），摘要由 A 后续 workspace 层生成；不用 hash 声称加密。`resolveDavPath` 只收协议生成的逐段相对名，编码后复验 origin/根路径，不提供任意 URL 参数。`parseExternalLink` 仅收绝对 http/https、无 userinfo/control，需 A 用户确认后 noopener/noreferrer；不将其用于 DAV 或书内 href。书内 href/CFI 由 T02 独立按当前 archive 条目校验，不套外链 parser。
- `contracts.test.ts` 至少表驱动验证：HTTPS host大小写/443/尾斜杠等价；path、username大小写或不同 folder 不等价；userinfo/query/hash/空 query、HTTP DAV、原始/编码/双编码 traversal、斜杠/反斜杠、无效百分号、越根均拒绝；来源与 Window source 只对一个时拒绝；所有协议分支正例及未知键/NaN/Infinity/负数/超限/旧代/重复 ID/构建错配/File 名称 MIME 样例。状态机拒旧代/重复回执与坐标/内部查询由 T02 追加真实合同测试，不宣称 parser 单测已覆盖桥接生命周期。

### 7.6 CLI vendor 合同（由 T03 实现，不提前改 CLI）

唯一源码为 `packages/sync-core/src/*.js`，内部包名 `@zen-read/sync-core`，private ESM；index 及模块 exports 固定，模块间用包内相对路径，errors 类只定义一次。`cli/src/sync/{record,merge,layout,errors}.js` 统一 re-export 对应 `../../vendor/sync-core/src/*.js`；所有 CLI 引用沿原入口，不能混用根 packages 路径产生第二套类身份。

`vendor-sync-core.mjs` 按允许清单复制 src、package.json、LICENSE（GPL-3.0-or-later）并生成摘要清单到 `cli/vendor/sync-core/`；清单不含 Node IO/凭据。源码存在时先完整校验、staging 后替换，仅清理自己目录。打包后无上层源码时只校验并保留内置副本，缺失/损坏明确非零，不回退 registry、不删除副本、不造空内核。CLI 当前 `files` 已含 vendor；prepare/prepack 保留原 `vendor-foliate.mjs`，串接新 vendor 脚本，保留原根 LICENSE 拷贝，原步骤失败不能被后一步覆盖。T03 必须另验现有 prepack 根 LICENSE 路径假设；独立包测试是解包到仓库外安装/运行与错误类型身份校验，不以 npm pack 生成 tgz 就算通过。

### 7.7 脚本、真实使用方式与阶段性验收

所有下列 npm scripts 都是 **T01 拟创建**，目前不可当已存在调用。脚本定位基于 import.meta.url，不依赖调用 cwd；用 Node 标准库调度，不加 concurrently/tsx 等依赖，不隐藏 npm install/浏览器下载/部署/服务重启。不存在用 `--passWithNoTests`、吞异常或占位 index 假成功的路径。

|npm script|选定实现与调用|阶段/成功边界|
|---|---|---|
|`typecheck`|`tsc -p tsconfig.json --noEmit && tsc -p tsconfig.node.json --noEmit`|T01 起，只检查已有真实文件及配置；后续缺导入必须失败，不能靠 any/dummy 模块过门|
|`test:unit`|`vitest run --config vitest.config.ts`，默认 Node 环境；IDB 测试显式加载 fake-indexeddb|T01 contracts 必须发现非零用例；T02/T03/T06 随切片增向量，不以 fake IDB 代浏览器|
|`build`|`node scripts/build.mjs`；完整双产物与 SW，调用 copy/verify 工具|T04 输入齐备后成功才可称 build 通过；T01 阶段报告缺模块、非零即预期阻断|
|`dev`|`node scripts/dev.mjs`；启动双 Vite dev server，统一公开配置/开发 ID，一边失败关闭自身另一子进程|T04 最小入口就绪后；仅 loopback，HMR 无离线验收资格|
|`serve`|`node scripts/serve.mjs`；无隐式 build，读取同 ID 的现有双 manifest，启动两本地静态服务|T04+；配置/ID 不符、输入/端口缺失非零；只清理由自己启动的进程|
|`verify:engine`|`node scripts/verify-engine.mjs`，比对唯一源与 R 产物路径/字节摘要及禁止旧 bundle 接线|完整 build 后；无 manifest/缺文件直接失败，不以源文件存在代产物正确|
|`verify:licenses`|`node scripts/verify-licenses.mjs`，核验 lock/已安装闭包及双产物 LICENSE/NOTICE 清单|完整 build 后；缺 node_modules/notice/许可未决明确失败；不在验证器隐式安装|
|`test:browser`|`node scripts/test-browser.mjs`：前置检查后调用 Playwright，配置 webServer 启动 serve 和 T04 受控 DAV fixture|T04+；不隐式 build，不复用未知占端口服务，缺 spec/fixture/dist/浏览器非零。默认 Chromium+Firefox；Chrome/Edge 真 channel 单独 `--project=chrome` / `--project=edge`，不可用记阻断而非跳过成功|

合同已冻结；由主 Agent 在下一独立实现工单授权项目内依赖准备：首次在 web 以 `npm --prefix web install --ignore-scripts` 生成 package-lock 并安装精确依赖，之后使用 `npm --prefix web ci --ignore-scripts`，不装 global、不隐式运行生命周期脚本；如果确需某一依赖的准备步骤，先报告再由集成者明确批准。Playwright 二进制需显式准备并记录来源/版本，不把下载藏进测试。当前不执行。命令列表（均从工作区根，只有集成者在对应阶段执行）：

```sh
# T01 实现质量审阅后：类型与合同向量；此时不要求缺 T02/T04 的完整 build 成功
npm --prefix web run typecheck
npm --prefix web run test:unit
# T04 集成交齐后；build 的 development mode 只选择本地双源，不改变静态/CSP/SW 验收要求
WEB_APP_ORIGIN=http://localhost:4173 WEB_READER_ORIGIN=http://localhost:4174 npm --prefix web run build -- --mode development
npm --prefix web run verify:engine
npm --prefix web run verify:licenses
npm --prefix web run test:browser
npm --prefix web run test:browser -- --project=chrome
npm --prefix web run test:browser -- --project=edge
# 手动真实浏览器验收入口；无构建/下载副作用，退出仅关自身服务
npm --prefix web run serve
```

默认项目为 Chromium/Firefox 不是 Chrome/Edge 已验收；T05 记录各实际 channel/OS/版本、响应头、攻击样本、双源断网关页重开、Web Locks 缺失只读/争用、版本错配及 Android 旧入口。Safari 独立“未验收”，不以 Playwright WebKit 替代。T03 集成后的 CLI/pack 与引擎/Android 回归沿 §5，只运行一次相应覆盖；完整 M0 必须满足 A01–A04 及锁/竞态门禁，不能只凭脚本零退出解锁 M1。

**冻结时交接（历史）：** 合同 ready，当时仅文档改动、未安装或实现；后续独立工单已授权并交付 T01。当前检查、风险与可执行前沿以 §8 为准，不将本节未来命令示例当作验收结果。

## 8. T01 实施与统一验证记录

- owner：`WebEngineeringImpl`；隔离工作区及起始提交同 §1。23 个 T01 文件已交付，包含 8 个脚本（增加单个 `common.mjs` helper）、协议/security、配置、独立 lock 和合同测试。未创建业务占位入口、SW 或 sync-core 替身。
- 依赖准备：实现者报告项目内 `npm install --ignore-scripts --no-audit` 成功，新增 101 包；主 Agent 已读回 lockfileVersion=3。无 global 安装、浏览器下载、提交或部署。
- 集成者环境实测：Node `26.8.1` / npm `11.19.0`。
- 集成者统一检查：`npm --prefix web run typecheck` 退出 0；`npm --prefix web run test:unit` 退出 0，Vitest `4.0.14`，1 文件 / 133 项通过。未宣称曾执行 RED。
- `npm --prefix web run build -- --mode development` 退出 1，明确列出 12 个缺失 T02/T03/T04 输入；这是阶段性依赖阻断，不是完整 build 通过，无新 dist。
- 日志：`/tmp/zen-read-web-engineering-20261220-evidence/t01-typecheck.log`、`t01-contracts.log`、`t01-build-blocked.log`。
- 规格审阅：主 Agent 已通过阶段性合同与文件边界核对；独立质量/安全首审 REQUEST_CHANGES 的 3 个 Important 问题已修复。`WebEngineeringQuality` 窄复审 **APPROVED**，可解锁 T02/T03；不代表 M0 或完整双产物通过。
- 修复分工：`WebLicenseCollectorFix` 修改 collector/common 与许可行为测试；`WebBuildEnvironmentFix` 修改 build、新增单职责 `build-environment.mjs` 与环境行为测试。共增加 24 项行为用例，不扩产品范围。
- 修复首轮复验：类型检查通过；157 项单测中 143 项通过、14 项许可测试失败。失败均发生在 fixture 误读尚不存在的真实 `packages/sync-core/LICENSE`，未到许可断言。已退回许可 owner，仅将临时 fixture 的该准备输入改为逐字根 GPL LICENSE，不在真实工程创建 T03 占位。日志 `t01-review-fix-typecheck.log` / `t01-review-fix-unit.log`；未将失败写成通过。
- fixture 局部修正后，集成者仅复跑许可测试，**14/14 通过**，日志 `t01-license-fixture-recheck.log`。此前类型通过、合同 133/133 与环境 10/10 保持有效；合计 157 项均有通过记录（不是一次全量成功运行）。原审阅者确认三项均关闭，无新增必须修复项。T01 完成，进入 T02/T03 设计合同与隔离实现。
- 引擎 fflate、zip、Prism 预期许可路径仍缺失，须固定上游来源与主题归属证据，保留构建阻断。不得以安装成功、任意 MIT 文本或复制源码替代许可验收。
- M0 双源渲染、断网重开、浏览器矩阵、受控 DAV、Android 旧入口、CLI 回归均未执行。本记录不扩大授权或产品范围。
- 当前前沿已派 `WebReaderContract` / `WebSyncCoreContract`，仅基于真实 T01 与引擎/CLI 提交简短实施合同，主审后另授权实现。两者不共享源码；配置仍由 T01 owner 单点维护。

## 9. T03 纯同步内核合同与交付（规格、统一验证及独立质量门禁通过）

- 直接依赖 T01 已通过。`WebSyncCoreContract` 只读设计已提交，主 Agent 规格/安全审阅通过；实现仍在唯一隔离区，不改 CLI IO、传输、权限、协议 fixture 或 Android。
- 现有 CLI 四模块原样迁到 `packages/sync-core/src/{record,merge,layout,errors}.js`；新 `index.js` 显式导出旧 public API，private ESM 包仅导出根及四子模块，无依赖/生命周期。包 LICENSE 逐字根 GPL；不发布独立 registry。
- CLI 旧四入口一行 re-export `../../vendor/sync-core/src/<module>.js`，所有 caller 保持原 import；单个 CLI/vendor/index 的 SyncError 身份必须相同，根源码与生成副本不要求同一对象。
- `vendor-sync-core.mjs` 固定五模块、package.json、LICENSE 七输入和排序摘要清单；普通文件/包含性验证、同级 staging/backup 后替换，仅清理自身目录。源码存在但部分缺失必须失败；仅确认源码目录不存在时校验并保留内置完整副本，缺损失败且不误删。
- 生命周期保持 `vendor-foliate.mjs && vendor-sync-core.mjs`；根 LICENSE 复制职责移入新脚本，离仓库要求现有 CLI LICENSE 与内置包一致，避免 `../LICENSE` 假设。发布 files 明确加入两 vendor 脚本，不改原 foliate 脚本。
- 先写行为测试：同组 normalization/canonical/unknown kind/四位进度/LWW/墓碑向量同时测试根源码与 CLI；导出引用及错误类型身份；临时仓库 vendor 确定性、源码/副本缺损不误删。caller 通过静态审阅追踪，不增加源码字符串断言伪装行为测试。
- 离仓库 pack harness 独立显式运行（不放普通 npm test），真实 tarball→仓库外解包→忽略 lifecycle 安装本地依赖后显式运行所审 prepare/prepack→CLI help/纯向量/错误身份→重复打包，损坏副本明确失败。依赖安装不得隐藏在普通检查脚本，不使用 global、不访问用户 HOME 配置。
- 允许必要新增 `cli/test/{sync-core-vectors.js,sync-core.test.js,vendor-sync-core.test.js,pack-sync-core.mjs}`，仅 T03 owner 编辑；配置/锁不跨界。实现子 Agent 禁止中途跑 build/test/lint/formatter；主 Agent 统一执行与独立质量审阅后才标 T03 完成。
- 实现已交付，主 Agent `cmp` 核实四纯模块与 HEAD 原 CLI 实现逐字相同，包 LICENSE 与根文本一致；8 个生产 caller 保持原导入。隔离 CLI 依赖通过 `npm ci --ignore-scripts --no-audit --no-fund` 准备，新增41包，未复用/修改主目录依赖。
- 统一 `prepare` 成功；CLI 71 项中 70 通过、1 失败：旧伪装集成测试假设60列能容纳当前shell提示，隔离路径长导致正确截断 `sed`。主 Agent 已读 `shellIdentity` / `fit` 定位，授权 owner 只调整该用例的真实提示宽度前提，保留原断言，不改生产功能、不chdir。日志 `t03-prepare.log` / `t03-cli-tests.log`。
- 离仓库 pack 门禁完整通过：真实 tarball 解包到 `/tmp/zenread-sync-pack-Zz8puh`，隔离安装后两轮 prepare/prepack、CLI help、共用纯向量和错误类身份、两轮再打包均成功；缺模块/改字节/坏manifest均非零拒绝且现场vendor字节保留。证据 `t03-standalone-pack.log`（415行最终 passed）。测试fixture修正后窄复验1/1通过（`t03-disguise-fixture-recheck.log`），合计71项有通过记录而非一次全量成功。
- 独立 `WebSyncCoreQuality` 已只读核对实际实现及打包/复验日志，结论 **APPROVED（仅T03）**，无必须修复项。T03 完成；T04 仍须等待 T02 真正交付并通过门禁，不因纯内核完成提前启动。

## 10. T02 引擎适配合同与交付（规格、统一窄验证及独立质量门禁通过）

- 依赖 T01 已完成。`WebReaderContract` 调查现有引擎后提交的主体及补充合同经主 Agent 规格/安全审阅通过，授权隔离实现。保持单份源码、旧 Android URL/standby 一次性行为，不改 Android 业务、不升级 vendor。
- 批准最小边界扩展：引擎 `book.js`、`epub.js`、`script_policy.js`、`frame-script-policy.js`、`UPSTREAM.md`；新增 `web-host.js`、`web-archive.js`、`web-archive-worker.js`、`web-book-policy.js`；Web R index/adapter、A controller/mapping、reader-protocol 行为测试。因真实模块导入时即访问脚注节点，R 需真实 dialog/main/backdrop，不造空宿主。
- `selectWebHost({bridge,cssAst})` 必须由可信 adapter 在动态导入 book 前一次性选择；`createWebReader()` 只接 File 开 EPUB，不接 URL/query/目录，不走多格式猜测。实例只开一本；默认未选 Web 时保留旧原生逻辑。
- 有限内部查询 `onPdfReadingSettings→null`；tap 返回 true 防双发，TOC/进度/位置/选区/点击/书签/搜索/快捷键逐项映射冻结协议。未知能力明确 unsupported；正常开书补发实际 metadata；Web 搜索直接消费迭代器，仅迭代终止才 searchEnd，不把 progress=1 当结束。M1 bookmarkHere 只读拒绝。
- 样式按真实引擎单位映射：px字号/16→em，lineHeight→spacing；补完整可信默认值，关闭作者脚本/custom CSS/Prism/快速标注/TTS/翻译。脚注与正文选区隔离；坐标归一化→R CSS px→A iframe 内容框缩放，不乘 DPR。
- A/R 对称核对 origin/source/protocol/build，精确 targetOrigin、恰一 port、一次绑定；session/generation/requestId/eventId 状态校验、重复命令不执行、不二次回复；10s握手/普通、30s开书、搜索无进展预算。关闭先调用 A beforeClose 保存门禁，失败不销毁 A；R 的超时销毁不等于数据已保存。
- A 映射代绑定 UUID↔正安全整数不复用；未知/旧ID拒绝，点CFI只用于进度、标注range保留。同CFI的原引擎value覆盖风险由确定性只读投影处理，不发布去重墓碑。
- Web-only archive worker以已有zip能力实施中央目录/流式输出预算：压缩100MiB、总解压500MiB、单项20MiB、10000项、100:1，拒异常名字/伪报并可取消/terminate。原生无policy保持原行为。Loader所有资源/文档/脚注/封面路径都经当前archive闭包，缺项不回退原href；章节CSP无self，script/connect/frame/object/form/base none，白名单blob绑定本代并释放。合法CJK/RTL/脚注必须保持，超限明确失败不截断。
- CSS不自研lexer。三候选为 [css-tree 3.2.1](https://registry.npmjs.org/css-tree/3.2.1)（纯JS细粒度AST，MIT）、[PostCSS 8.5.35](https://registry.npmjs.org/postcss/8.5.35)（值需额外parser）、[LightningCSS WASM 1.33.0](https://registry.npmjs.org/lightningcss-wasm/1.33.0)（WASM/MPL-2.0与额外资源/CSP）。选择css-tree精确3.2.1 + types3.2.0，由独立配置owner准备；传递mdn-data2.27.1为CC0-1.0，须真实文本分发，不能全称MIT。
- R adapter用Vite导入parse/walk/generate/官方解码工具后以固定可信对象注入；静态engine不出现npm bare import，不另vendoring parser，书/RPC不可更换parser。CSS context按stylesheet/declarationList，显式parseCustomProperty；错误/Raw/未知资源语法拒绝，解码URL和import/image-set等String后仅archive重写，再generate，不以解析器冒充sanitizer。
- 先写真实状态机/映射/坐标/搜索/资源策略与预算行为测试；子Agent不跑中间检查，统一由集成者执行。真实网络零泄漏、双源离线、浏览器与Android兼容留M0验收。vendor许可固定来源仍独立阻断，不借此扩大T02研究范围或补造通用MIT。
- CSS依赖准备已真实完成：精确css-tree3.2.1、types3.2.0、mdn-data2.27.1，source-map-js1.3.0复用原lock；原依赖版本未改。项目级忽略lifecycle安装新增3包，collector仅增加CC0-1.0白名单，已读取真实MDN CC0全文。T02 owner已进入隔离实现，单独拥有引擎/宿主文件，未运行中间检查。
- T02完整切片已交付，统一初检：Web236/236通过（reader66），现有page-run12样本相同、comic vectors通过；类型7错涉及浏览器clock受Node测试类型影响与JS optional signal推断。日志 `t02-typecheck.log` / `t02-web-unit.log` / `t02-page-runs.log` / `t02-comic-vectors.log`。
- owner窄修默认clock绑定hostWindow及signal缺省后，类型复验通过；reader复验55通过11失败，全部是A侧fakeWindow缺timer接口导致bind失败。已退回owner只修fixture浏览器timer/显式clock注入，不加生产fallback、不删时序断言。日志 `t02-type-recheck.log` / `t02-reader-recheck.log`。当前T02仍未放行。
- 独立 `WebReaderQuality` 只读审阅正在执行。HTML预净化改用惰性template并先清嵌套再组装clean document；SVG同文件fragment不等自身cache；真实无预取/首次frame握手/实际zip worker/字体脚注及Android旧入口仍必须M0验证，不以源码gate测试代替。
- A harness只修显式number-ID clock并委托Vitest假时钟后，集成者类型复验通过、reader66/66通过（`t02-final-typecheck.log` / `t02-clock-fixture-recheck.log`）。此前合同133/环境10/许可27均有通过记录，未因fixture失败删断言。独立质量审阅尚未返回。
- 额外真实Chrome `157.0.8103.38` 原生parser窄验证：实际policy/archive/css-tree加载，iframe/script净化后中文/Arabic/dir/lang保留，远图片/远CSS/嵌套template远资源明确拒绝，观察0次HTTP请求尝试。证据 `t02-native-template-probe.json`；仅惰性解析/净化前行为，不等于EPUB渲染、部署CSP、A/R或worker/离线通过。
- 独立 `WebReaderQuality` 首审 **REQUEST_CHANGES**：P1 关闭beforeClose待保存时先置closing会丢弃opening的loadEnd/restoring的位置回执，保存失败恢复旧字符串不能恢复会话；P2 A/R去重集合无会话总量限制。已交owner先测后修：关闭意图独立冻结新操作但继续接纳在途生命周期，保存成功才真正closing；会话唯一请求固定10000预算，超限明确SESSION_LIMIT并结束/重建、不淘汰旧ID允许重放。当前不解锁T04。
- Android模块离线统一检查 `:data:sync:testDebugUnitTest :reader:engine:testDebugUnitTest --offline --no-daemon` 为BUILD SUCCESSFUL；sync测试任务实际执行、engine测试FROM-CACHE（不称重跑），日志 `t02-android-unit.log`。不代替WebView旧URL/standby真机开书。
- 两项审阅修复已实现并统一复验：类型0，Web **240/240通过**（合同133、环境10、许可27、reader70），日志 `t02-review-fix-typecheck.log` / `t02-review-fix-unit.log`。新增回归包含真实10000请求预算、保存pending期间loadEnd/恢复推进、保存失败保留ready/failed。已发原审阅者仅两项窄复审，未提前标T02完成。
- 首次窄复审关闭P1，但指出P2固定预算的嵌套取消边界：9999请求+活跃搜索替换时，cancel占第10000后外层仍可add第10001。owner只在add前重查并加精确回归；集成者类型0、reader71/71通过（`t02-budget-final-typecheck.log` / `t02-budget-boundary-recheck.log`）。此前全Web240过，加新增1项后共241项有通过记录，未重写成一次全量241运行。
- `WebReaderQuality` 最后窄复审 **APPROVED**，确认两项发现及嵌套预算边界均关闭。T02代码门禁完成，T04可进入设计；A01–A04完整双源运行、离线、实际DAV、Android旧入口仍由T04/T05验证，不因240项单元或parser probe代过。

### 10.1 vendor 许可恢复的独立前置（仍阻断）

- 固定来源完整字节核实已完成：`WebVendorByteEvidence` 对78本地文件、156项有效映射逐字Buffer比较，全部相同（含Prism所有组件/插件/default及11主题、历史Foliate fflate/zip）。原solarized同名404保留，按来源调查的 `solarized-dark-atom` 固定映射补核通过。证据 `final-comparison.json` / `final-inconsistencies.txt`，不包含pdfjs。
- `WebVendorNoticeRestore` 已仅新增6份法律sidecar并加强themes与zip嵌套归属独立必需门禁，JS/CSS版本字节未改。保留inflate/JCRAFT/zlib/SJCL原法律文本、主题作者头/固定README；额外原主题法律快照明确不是其源码版本证明。来源/全文摘要在证据目录 `legal/`。独立 `WebVendorNoticeQuality` 审阅中，尚不作法律专业或完整构建通过结论。
- 集成者统一许可行为24/24通过；真实依赖收集首次阻断 `@esbuild/linux-x64` 缺自带LICENSE。已核实其配套esbuild同0.25.12/MIT提供全文且精确optionalDeps关联，批准只此family显式且严格核对版本/许可/仓库关系后分发父包文本并标明来源；不允许任意fallback或改node_modules补造。owner补行为回归，真实收集仍未通过。日志 `vendor-notice-unit.log` / `vendor-notice-collection.log`。
- 平台关联行为复验：新增fixture曾误漏TS notice准备、负例未同步lock造成4失败；仅修fixture后许可27/27通过（`vendor-platform-fixture-recheck.log`），未吞错/删原回归。真实collect已越过esbuild，仍明确阻断 `stackback@0.0.2` 缺许可全文（`vendor-platform-collection.log`）。
- stackback的npm固定元数据只有MIT声明；固定tag v0.0.2→`2963095372abf7b75ba55f01cef08ab1e62c2ff4` 的完整tree与README也没有许可全文。保持全闭包发布门禁阻断，不复制别包MIT冒充、不擅自换依赖或弱化合同。
- `WebVendorNoticeQuality` 已批准6份sidecar与原主题/zip独立门禁，并窄复审批准esbuild parent严格关联；仅文本/来源完整性，非法律意见。许可行为27项通过，真实collect仍在stackback缺许可全文处阻断，完整dist许可检查/双产物未执行。

## 11. 新决策 D01：分发产物与开发工具链分层许可门禁

- 用户通过明确表单选择 `artifact_and_toolchain`：实际分发的浏览器模块、单份引擎及法律文本仍须完整；本机开发工具链单列未决。只有构建模块图证明stackback未进入分发产物，才允许继续本地构建和浏览器验证，不代表开发工具链文本齐全或用户授权发布。
- 依据实测 `npm explain stackback`：Vitest4.0.14→why-is-node-running2.3.0→stackback0.0.2，dev-only。不得仅凭dev标记豁免真正被打进浏览器的依赖，不得补造MIT；未知模块/缺分发法律文本仍失败。
- T01配置owner实现可审计模块图清单及运行时导入闭包/静态引擎覆盖；图不含stackback且无工具链源码复制入dist后，未分发的工具链问题明确进入独立报告，不再阻断本地架构验证。输出法律文本不得把开发工具链全量源码复制进分发包。该条取代此前全开发闭包一律阻断的阶段合同，不更改历史失败事实。

## 12. T04 实施合同（主 Agent 审阅通过）

- 直接依赖T02/T03均已过门。`WebM0Contract`短合同已主审：最小真实实验壳、独立演示IDB、两个本源SW、受控DAV和合法EPUB/Playwright，非正式UI/最终transport，不访问真实账号与用户资产。
- T04新增：`web/app/{index.html,m0.ts,m0.css,m0-store.ts,m0-dav-probe.ts,sw.ts}`、`web/reader-host/{sw.ts,offline-register.ts}`、`web/src/offline/{lifecycle,register}.ts`、`web/test/fixtures/{epub/generate.mjs,dav/server.mjs}`、`web/test/browser/m0.spec.ts`；可为升级实验新增fixture服务，需明确路径。不改T02桥/引擎、T01配置；跨边界由对应owner改。
- SW只缓存本源当前build预缓存清单，逐字节摘要校验/无redirect/无opaque，`/`→index；保留真实CSP等响应头。不缓存DAV、书籍File/Blob或任意运行时响应，不跨源代缓存。禁止skipWaiting/claim/自动删旧cache；更新明确waiting，保存并关闭全部相关页后自然激活，版本不配对仍阻断。
- 首次离线准备必须覆盖A与R顶层/iframe对应分区和controller状态，不能只注册成功就称就绪。状态消息独立窄schema并校验origin/source/protocol/build。保存File只用户明确选择/合成书，未加密并明确非T06，beforeClose等待落盘；无Web Locks只读不写，锁不冒可靠租约。
- DAV实验仅固定localhost4175，开发静态CSP精确许可、生产不放HTTP例外；默认只读，虚构Basic内存凭据、omit/error，错误与分页/部分清单/坏摘要/新版本明确分类。写MOVE测试只显式fixture启用，不扩权限。
- 合成EPUB真实zip/OPF/nav/CJK/RTL/图片与字体（OFL随fixture）；正常和攻击样本分开。浏览器验证实际书内内容、目录/搜索/样式、网络/响应头/双层sandbox、worker预算取消、writer互斥、断网关全部页后新建冷开和升级错配，不靠源码字符串或假moby渲染。
- 所有编码子Agent只先写行为测试后实现，禁止中途build/test/lint/formatter；集成者收齐统一检查。完整构建/浏览器真实运行方可过T04/T05，D01仍须真实module图/法律证据，不造dist或假成功。
- T04实现已正式派发：`WebM0Contract`独占最小壳/双SW/fixture/browser测试，`WebArtifactLicenseConfig`独占D01模块图/法律收集与开发静态CSP，`WebReaderOfflineEntry`仅R index/adapter顶层准备接线及必要行为回归。主Agent为唯一集成者；无中途工程检查。
- R入口接线已交付：top-level只调用T04的 `bootReaderPreparation()`，不建reader通道；iframe保持原createReaderHost。三项注入式行为测试新增，未运行，等待T04文件收齐。
- 集成者显式执行固定Playwright1.56.1的 `install chromium firefox`，下载任务600秒超时，下载进度虽至100%但Chromium1194与Firefox1495预期可执行文件均不存在；不得把下载进度当安装成功。系统真实 `/usr/bin/google-chrome` 为157.0.8103.38，可先做chrome channel验收；Chromium/Firefox/Edge当前blocked，Safari未验收。不在测试脚本隐藏下载或回退替代矩阵。
- 配置实现已交付：双page和双SW的真实Rollup模块图、SW preview/final同模块对照、分发法律闭包与工具链未决报告、开发CSP精确DAV许可。`WebArtifactConfigQuality`独立只读审阅中；未以编写完成宣称实际图/构建成功，等待T04收齐后统一检查。
- 稳定基础统一检查通过：类型0，8文件280项单测全通过；完整双源build成功，buildId=`040bfd999990c34c`，`verify:engine`与`verify:licenses`独立执行均通过。日志 `t04-stable-typecheck.log` / `t04-stable-unit.log` / `t04-stable-build.log` / `t04-verify-{engine,licenses}.log`。
- D01真实图证据已取得：app/page、reader/page、app/sw、reader/sw四图覆盖；分发包为css-tree/source-map-js/vite，stackback未分发，仅toolchainUnresolved记缺全文。证据 `t04-distribution-summary.json` 及双侧dist/module-graph.json；不是开发工具链全文齐全或上线授权。
- T04基础切片已送 `WebM0FoundationQuality`只读审阅；Chrome真实开书/离线尚未执行，等待合法fixture生成器收齐。完整DAV probe接UI、攻击/ZIP预算取消、升级/并发验收仍有未完项，不能以280单元和build当T04完成。
- 合法fixture已生成，真实Chrome运行 `m0.spec.ts` 2项：普通File→嵌套章节文字/图片→目录/搜索跳转/样式→关闭重开通过；冷开用例失败在状态文案断言，现场显示两源ready、writer-held、dark、实际章节与图片已渲染，不等于用例通过。`t04-chrome-basic.log`和Playwright cold error-context/trace保留。
- 主Agent读源码又确认壳错误要求openFile回执completed，而协议正确为accepted后事件完成；owner修为等真实ready（含恢复确认）后才稳态冷恢复提示，不能靠metadata覆盖状态或弱化断言。DAV新slice合同已主审授权：仅固定fixture、真实OPTIONS/Basic/分页/XML/摘要/版本分类、显式lease+checkbox MOVE，接真实壳UI。未运行、不标完成。
- `WebM0FoundationQuality` **REQUEST_CHANGES**，4项真实壳问题：开B被已有A会话拒绝前污染selectedFile，导致存B+A位置；错误把accepted当失败；换新书沿用旧CFI；重复关闭各自重建可丢失仍持有writer lease。主审另补locks.request拒绝会悬挂acquired。已授权owner只修候选/当前快照隔离、真实ready完成、新书位置清零、关闭/ensure单飞及锁错误传播，并补行为回归；不改T02协议、不以文案修复掩错。
- Chrome受控SW生命周期2/2通过（`t04-chrome-sw-lifecycle.log`）：两源实际编译worker分别多页waiting、全关后自然升级、坏摘要保留旧缓存、删cache项complete=false。第二版本仅fixture identity改变，非完整双build部署升级背书。
- security+locking14项并行运行触发240秒工具超时、仅两个点无最终报告，未认通过；已清理本轮遗留fixture进程。按有界隔离诊断，真实字体1/1、SVG脚本图像1/1、跨tab/无Locks2/2分别通过（font-isolated/svg-isolated/locks-isolated日志）；其余安全用例改串行单worker执行中，不盲原样重复或改引擎猜故障。
- 壳/固定DAV修复统一types0、单元282/282、build成功`be949e8f0eb9afc3`；真实Chrome串行m0/session/dav **31/31通过**（14.5秒），覆盖冷全关断网新页及会话保存隔离、DAV真实响应分类。基础独立5点窄复审APPROVED，非T04整体过门。
- 安全5项窄复验4个危险chapter已按真实CHAPTER_LOAD_FAILED通过，1个加载中关闭仍CANCELLED失败。主Agent读A/R定位：A先独立cancel再close，R仍opening处理cancel致fatal释放port，后close无法完成。批准最小controller本地finish在途直接发close，由R先closing后abort；不全局吞取消错误、不壳假回退，待真实held-worker窄复验。
- 最后两项竞态修复统一types0、285/285单元通过，build=`5ee072f9705c827f`；真实Chrome held-worker关闭再重开与延迟OPTIONS关闭/lease转移后零MOVE **2/2通过**（`t04-chrome-races-recheck.log`）。DAV原P2独立窄复审APPROVED；controller关闭策略原owner只读复核中。
- 集成者运行 `adb devices -l`，列表为空，无专用测试设备；未安装APK或读取设备数据。静态调查确认需要新增真正WebView旧URL/standby仪器测试，已有JVM/cache或浏览器不能代替。Android动态兼容暂blocked，不宣称全M0过门。
- 集成者单独准备Firefox（固定Playwright版本）使用更长1800秒预算，区别于原双浏览器600秒超时命令；尚未返回，不推断安装成功。最终稳定产物完整Chrome串行套件运行中，未把历史碎片通过冒充本轮全量。
- 最终稳定`5ee072f9705c827f`真实Chrome完整串行套件 **48/48通过，29.3秒**（`t04-chrome-final-suite.log`），不是历史片段相加；controller held-open关闭和DAV租约修复原审阅者均APPROVED。T04代码/Chrome实施完成，T05正做A01–A04证据审查，其他平台阻断保留。
- 手工真实表面：通过文件控件开合成EPUB、实际阅读再关闭保存，桌面1440与窄屏390×844已截图读回；窄屏scrollWidth=390无水平溢出。首次未准备SW时页面诚实显示blocked/blocked。截图 `t04-desktop-reader.png` / `t04-mobile-reader.png`。只实验壳，不当正式UI/无障碍或全性能验收。

## 13. T05 证据审查与停止门禁

- `WebM0AcceptanceAudit`核对真实产物/日志后确认T04代码实现通过；T05仍blocked，不自动解锁T06/M1。A04仅受控fixture通过，A01 Android动态、A02真实消息/头、A03拒绝路径与跨浏览器等分别partial/blocked，不用48个Chrome绿勾替代。
- 已授权且交付窄补证：`m0-gates.spec.ts` 7项真实浏览器头/跨源访问/伪消息/错build/SW拒绝；cold用例增加真实规范pointCFI保存—恢复对比。纯合同fixture37行与6向量覆盖S/S′精确prune、unknown不清、旧ws/gen拒绝，明确不代表T06真实事务或T07同步实现。集成者统一检查进行中，尚未宣称补证通过。
- 用户明确选择 `provide_device`：稍后由用户连接并指定测试设备。本轮不启动模拟器、不安装APK、Android旧URL/standby门禁继续blocked；不为推进M1偷偷删除该依赖。
- 当前壳未调用 `navigator.storage.persist()`，不能制造持久化拒绝假绿用例。该能力状态须明确记录/另补最小探测后验证，不把SW成功当已获得驱逐保障。
- 补证初验：类型0、6组S/S′与ws/gen纯合同通过；Chrome门禁7项加增强cold两项共9项中7过2失败。失败仅popup fixture初始blank导航尚未完成即new URL抛错，owner增加精确waitForURL后正在仅两用例窄复验；不构造MessageEvent或弱化origin断言。
- 主Agent批准M0最小持久化实验：用户显式点击才调用persist，状态unknown/granted/denied/unsupported/error，拒绝不清数据、不冒永不驱逐；只加独立helper、实验壳按钮与行为测试，不提前T06。`WebM0PersistenceProbe`独占该窄改，其他m0 owner静止，交付后统一build/真实拒绝路径验收。
- popup fixture等待修正后2/2窄复验通过（`t05-chrome-popup-recheck.log`）；其余7项首验通过，真实origin/source/错版本/SW拒绝/头/跨域存储/pointCFI链路均有通过记录，不将初次9项说全过。
- 持久化最小probe已实现：启动只query、显式click才request，拒绝/异常/缺API不删IDB/cache且实际阅读仍可用。unit累计294/294通过，build=`934a163f69c9afd9`成功；测试两处误用ES2024 Promise.withResolvers已改ES2022标准Promise，type复验0。真实Chrome持久化3场景加cold/session共8/8通过（`t05-chrome-persistence.log`）。独立窄审阅待回，最新全Chrome套件和来源复核运行中。
- 最新稳定产物`934a163f69c9afd9`完整真实Chrome串行 **58/58通过，37.4秒**（`t05-chrome-final-suite.log`），包含全部T05真实消息/头/拒绝/CFI与持久化补证。`verify:engine`、`verify:licenses`再次独立通过（`t05-final-engine.log` / `t05-final-licenses.log`），全单元10文件294项通过（`t05-final-unit.log`）。持久化独立窄审APPROVED。
- `WebM0AcceptanceAudit`最终只读新增日志/用例后确认：**Chrome范围M0最小证据已闭环，T04 passed；T05整体blocked，仅Android与Firefox**。不再为本窄门禁追加泛化研究。Android按用户provide_device待指定设备；Firefox准备/实际启动失败见下，不标整体M0通过、不解锁T06/M1。
- 最终引擎变更后重新执行CLI prepare（parser闭包由7增至10份生成文件）、完整71/71单测一次全通过；再次真实离仓库安装/运行/重复打包与损坏拒绝均通过。日志 `t05-final-cli-{prepare,tests,pack}.log`，保留打包现场 `/tmp/zenread-sync-pack-hZzIq0`。不能只沿用T03变更前的CLI结果。
- Firefox单独准备达到1800秒deadline仍无成功安装回执；下载100%后可执行文件虽出现，实际headless启动立即SIGSEGV，Playwright报Target closed，临时profile已清。未重复不变命令、未改系统依赖、未执行Firefox业务套件。证据 `t05-firefox-blocked.json`；安装不完整或宿主兼容性根因未确定，不能凭文件/marker冒成功。
- 当前停止条件已满足：等待用户指定Android测试设备，以及可正常启动的Firefox测试环境；本轮没有可合法越过DAG的T06–T12执行项。所有自建预览/fixture服务已停止，无提交、推送或部署。

### 13.1 不越门禁的后续准备

- Firefox根因已补直接证据：已落盘目录仅有438755字节firefox执行文件，无完整运行库；`file`报告ELF尾部section headers缺失（需581280位置）。因此已证实准备文件截断，不能据SIGSEGV判Web应用或完整Firefox不兼容。保留共享cache失败现场，不再原样重跑installer。
- 集成者显式改用原生Python下载同一固定1495归档到 `/tmp/zen-read-browser-runtime-1495`，完整Content-Length/ZIP CRC/条目路径与权限检查后隔离解压，再实际launch；该准备进行中，未宣称成功，不改系统依赖。
- Android只设计专用旧URL/standby三用例的合成EPUB仪器回归，等设计审阅后可编写/只编译测试包，不安装设备。用户provide_device边界不变；不启动模拟器、不读个人资产，不能以测试源码存在当动态通过。
- Firefox原生准备定位到具体失败：`zipfile.extractall`报EDQUOT；当前用户tmpfs硬配额12766MiB已耗尽（`quota -s`），非归档传输损坏/非Web代码失败。仅本轮失败目录清理，完整101430194字节归档在专用home缓存重用，59条目路径/CRC验证后完整解压成功。
- 新独立缓存 `/home/waverly/.cache/zen-read-validation`，不改系统依赖/原共享cache；显式PLAYWRIGHT_BROWSERS_PATH与TMPDIR指向本轮缓存。实际Firefox **142.0.1已成功launch/close**，不是文件存在推断。当前运行同一完整M0 Firefox套件，尚未宣称业务验收通过；Android设备边界仍blocked。
- Firefox完整运行库首轮真实58项为 **54通过/4失败**（`t05-firefox-suite.log`），不是运行库继续崩溃。失败涉及DAV网络事件缺OPTIONS证据、cold测试Playwright childFrames异常、两源SW生命周期查询NO_CONTROLLER；已只读调查trace与消费路径，不原样重跑、不削减测试义务。
- Android测试合同已主Agent审阅通过：仅engine模块测试依赖和同包`ReaderLegacyEntryTest.kt`，三例真实ReaderPage冷URL/ready standby/pending standby，标准库生成测试cache EPUB、帧回调有界正文/CFI/Range排版断言，能力缺失明确未验收。已授权编写，不运行/安装到设备；后续集成者只编译APK，动态仍待用户指定设备。
- Firefox4项只读trace调查完成并主审授权最窄4文件测试/fixture修复，生产源暂不动：DAV增加真实服务去敏有界audit，区分显式OPTIONS与浏览器preflight；cold补实际关辅助页/当前R受控/reader ready后取章节的同步屏障，保留frame错误观测；两源lifecycle先证明worker activated后导航并明确controller再query。不用claim/skipWaiting/吞childFrames或无限重试。新观测若仍工具异常或真实不受控则如实blocked。
- Android专用三例测试与仅两项测试依赖已交付；集成者只执行`:reader:engine:assembleDebugAndroidTest --offline --no-daemon`，**BUILD SUCCESSFUL 14秒**（`t05-android-instrumentation-compile.log`）。未安装APK、未运行connected测试，动态仍待用户指定设备；独立测试质量审阅进行中，不能把可编译当入口兼容通过。
- Android测试独立`AndroidLegacyRegressionQuality`只读审阅APPROVED：确认真实bridge顺序屏障、pending路径、LoadEnd/CFI/Range排版与独立cache清理符合合同。编译产物为 `reader/engine/build/outputs/apk/androidTest/debug/engine-debug-androidTest.apk`，test applicationId=`com.zenread.reader.engine.test`、minSdk26。仅debug测试APK，不安装、不代真实设备验收。
- Firefox四路径修复后类型0，定向4例 **1通过/3失败**（`t05-firefox-four-recheck.log`）：去敏服务audit确认显式non-preflight OPTIONS成功先于GET，DAV观测缺口关闭；cold与两源lifecycle均报告`SW_CONTROL_BLOCKED`，已证scope正确、worker activated，但页面无controller，未执行后续离线步骤，不能称断网恢复产品失败或成功。
- 测试/fixture四文件独立`FirefoxM0HarnessQuality`只读审阅APPROVED，保留全部验收义务与失败观测，未改生产或加claim。限定停止条件已触发：不再扩大尝试、不吞childFrames、不用Chrome代Firefox。单次导航差异诊断normal goto/fresh页也未证明受控（`t05-firefox-navigation-diagnostic.log`），reload归因未成立。
- 当前Firefox运行库已修复并能正常启动，真正未解项是Firefox实际SW受控路径（不是继续等待下载），Android三例已可编译/静态审阅通过但仍待用户指定设备动态运行。T05保持blocked，T06–T12不越门启动。
- Firefox测试适配后Chrome定向4项为 **3通过/1失败**（`t05-chrome-harness-regression.log`）：DAV audit与两源lifecycle通过，新增cold受控屏障同样在R顶层activated但controller为空处失败。仅测试/fixture改动、无生产改动，原稳定58/58为历史有效结果，但**最新cold测试不能标通过或称当前证据全绿**。已要求只读新观测，若无可证根因不放松controller条件、不继续猜测。
- 新cold helper已找到可证测试缺陷：固定Playwright `frames.js:1248–1251` 对predicate结果直接判truthy；`waitForFunction(async...)`返回Promise使其不按false继续轮询。主Agent已读实现确认，新activation helper并未可靠等待激活（trace约11毫秒返回）。批准只改为evaluate内真实updatefound/statechange有界Promise屏障，保留严格controller/失败观测，不声称能解释Firefox两项lifecycle。修后才窄复验，不放宽条件。
- 已证activation helper错误最窄修正后，类型0、**Chrome严格cold 1/1通过（3.8秒）**（`t05-chrome-activation-recheck.log`）；结合本波其他3项Chrome通过，测试适配回归已恢复，但不冒称再次全58运行。
- Firefox同cold窄复验激活/controller屏障已过，首次open到ready阶段仍重现无栈`undefined.childFrames`，尚未进入保存/全关/断网（`t05-firefox-activation-recheck.log`）。依预定停止条件保持toolchain blocked，不吞异常重试、不改Playwright/生产策略；两项Firefox lifecycle真实受控门禁仍blocked。本轮唯一待外部条件/新诊断依据的T05未完成，T06–T12不启动。
- `FirefoxM0HarnessQuality`对最后activation helper只读窄复审APPROVED，确认真实Promise等待、scope/activated/无installwaiting、超时与监听清理均保留；明确上一轮漏识别async谓词，不把静态批准等于Firefox冷开运行通过。本轮后续仅待指定Android设备与Firefox新诊断条件，无持续后台任务、自建服务已停止，未提交/推送/部署。

### 13.2 协议取证、隔离对比及用户批准的正式测试工具升级

- 单次新增`DEBUG=pw:protocol`、非tmpfs结果目录诊断重现异常；原始协议1120 JSON中章节frame `subframe-10737418243`从未frameAttached，却在1054行收到blob导航提交，1132行describeNode证实浏览器DOM存在。主Agent及`FirefoxFrameErrorScout`独立核对固定PW调用链：unknown frame map→frameCommittedNewDocumentNavigation→removeChildFramesRecursively→undefined.childFrames，无Page.uncaughtError事件。
- 这是本次直接故障机制，不是Firefox底层漏attach原因已明或产品完全无触发因素。两源该次active/controller均activated，不能拿另lifecycle无controller解释。home trace仍BadZip，原因未明；协议日志可读有效，不把损坏trace冒完整证据。摘要 `t05-firefox-frame-mechanism.json`，原日志在home独立诊断目录。
- 主Agent读取相关上游[44668](https://github.com/microsoft/playwright/issues/44668)与维护者评论：同版本/错误线索，但无可靠复现被关闭，不代表修复或本地根因证明。
- 用户明确表单授权 `isolated_comparison`：独立安装精确Playwright1.66.1和对应Firefox，对相同产物/原断言作比较；不改项目package/lock、不关闭隔离、不保证新版本修复、不外发日志或提交issue、不自动正式升级。`FirefoxNewToolchainSetup`只准备新home隔离harness/spec产物字节清单，不运行用例。
- 独立对比harness已准备：`/home/waverly/.cache/zen-read-validation/pw166-comparison`，仅新目录安装精确1.66.1；主Agent逐字核对8个spec、15个fixture、408个dist文件与原项目一致，双侧build仍934a163f69c9afd9、原锁1.56.1未改。配置零重试、原受控静态/DAV服务，不混两runner实例。
- 新版对应Firefox162.0.1/revision1589；官方registry对本机映射ubuntu24.04-x64（非官方支持平台）。主Agent原生下载121325805字节、54条目CRC/路径/权限验证后独立解压；现只实际launch与三条原先阻断路径对比运行中，未宣称新版修复/放行或正式升级。
- 独立新版Firefox162.0.1实际启动成功；相同产物/原断言三条关键路径3/3通过20.5秒，随后**完整58/58通过50.6秒**。日志为独立目录 `firefox-critical.log` / `firefox-full.log`，spec与dist字节未改，不等于定位了哪个新版改动修复，也不自动认正式项目升级。
- 用户随后明确选择 `formal_playwright_upgrade=upgrade_verified`：批准原隔离项目仅精确测试依赖/锁升级1.66.1，后续必须项目原入口重新build/type/unit/分发与两浏览器回归，不提交发布、不放行Android门禁。`PlaywrightVerifiedUpgrade`仅package/lock和忽略lifecycle安装，其他direct版本保持，不跑中途checks。
- 正式项目依赖升级已交付：仅@playwright/test/playwright/playwright-core三包1.56.1→1.66.1及根声明，其他153锁条目与其他direct不变，三包Apache-2.0/Node>=20（本机26满足），真实ignore-scripts安装成功；独立窄质量审阅进行中。
- 原项目统一类型0、294/294单元通过、重建build=`a6ee57aaf90c2b78`成功，引擎与分发许可再核验通过（`t05-pw166-{typecheck,unit,build}.log`）。当前在原npm test:browser入口跑Chrome+Firefox完整116项，非隔离harness替代，尚未宣称运行通过。
- 正式项目原入口实测**Chrome157+Firefox162各58项，合计116/116通过，87.36秒**（`t05-pw166-two-browser-suite.log`），同builda6ee57aaf90c2b78；不是独立对比代签、不是碎片相加。原1.56.1失败/协议链证据保留，不改历史。Firefox运行阻断已通过正式组合验证解除，Android指定设备动态尚未执行，T05总门禁仍blocked、不解M1。
- `PlaywrightUpgradeQuality`对正式精确package/lock升级独立只读审阅APPROVED，无must-fix；三包Apache全文与Node范围已核。用户批准的测试工具变更已完成门禁，不涉及Android放行或发布。T05原证据审查者正核最后两浏览器日志，仅更新剩余设备阻断。
- `WebM0AcceptanceAudit`已只读原项目116项/294单元/构建日志及版本配置，最终确认：**Firefox阻断解除，Chrome/Firefox Web证据闭环；T05整体仅Android旧URL/standby动态未执行而blocked**。package/lock独立审阅APPROVED回执也已收到，非额外缺口。不要求再跑Web门禁，不扩大为生产DAV或完整部署升级承诺。
- 当前下一动作须用户连接并指定Android测试设备及明确允许安装测试包后，执行专用三例并记录真实结果；本轮不再次扫描用户设备、不启动模拟器。T05保持in-progress/blocked，T06–T12保持pending，未完成项不因提醒而标done。

### 13.3 试看版上线（2026-12-23，用户要求）

- 地址 https://zenread.magcraft.cn/app/ ，画布 `https://reader.zenread.magcraft.cn`；用户选择新增子域名以保留双源隔离。首发 build `1c7ad24c725fe193`。
- 应用改到 `/app/` 路径；部署版不显示受控 DAV 实验；离线缓存不再包含 PDF 引擎和许可证文本（首次访问的传输约从 3.4 MB 降到 0.7 MB）；握手超时由 10 秒放宽到 30 秒，起因是线上首次访问实测出现过 `HANDSHAKE_TIMEOUT`。
- 本地：单元 297 项、Chrome 与 Firefox 共 116 项通过。线上：Chrome（桌面与手机尺寸）、Firefox 走通打开、目录、搜索、关闭保存、重载恢复、断网冷启动；桌面用自制 120 章测试书，手机尺寸用小样书。没有用真实出版书、Safari 或真手机测过。
- 同日按用户试用反馈更新：目录改为正文旁的可收起侧栏（窄屏为覆盖式抽屉），按层级缩进并标出当前章；运行状态改为一行一项的中文说明，精确状态保留在 `data-value`。`relocated` 事件新增 `chapterHref`（来自引擎已有字段），因为书中各章常有同名小节，按标题无法判断当前章。目录里没有链接的分组标题不再使打开报错。首次离线缓存安装失败时改报 `error / PRECACHE_INSTALL_FAILED`，不再误报为已缓存。
- 升级修复：两源分别更新，画布文件多、较慢，老访客重开时会出现新外壳配旧画布并报 `VERSION_MISMATCH`（线上实测复现，再重开一次可恢复）。现在外壳显示「正在更新到新版本」，等新画布装好后自动换上，仍不使用 skipWaiting；其他标签页占用旧画布时提示关闭所有标签页。另修两处离线状态不准：安装途中打开页面收不到完成通知、`waiting` 被较早的查询结果覆盖。新增 `web/test/browser/upgrade.spec.ts` 覆盖旧版到新版（仅 Chrome）。
- 本次线上 build `fe429a002f369643`。本地单元 299 项、Chrome 与 Firefox 共 123 项通过，1 项跳过（升级测试在 Firefox 不可运行）；线上验证了从上一版升级、目录跳转、保存、断网重开。
- 不解除 T05 的 Android 真机项，T06 以后仍未开始。

## 14. M1 实施与验证记录（2026-12-23）

**D02 / 2026-12-23 / 用户决定：** 用户在 Android 真机项未做时要求「继续开发 M1」。代价：若真机发现共用引擎的问题，M1 可能要跟着改。约束：`web` 分支在三例真机测试通过前不合入 `native` 或 `main`。

### 14.1 交付

|任务|内容|
|---|---|
|T06|`web/src/storage/`：Dexie 库 `zen-read`（版本 1），按工作区隔离；待同步版本不可变、按版本删除；遇到更新版本的库拒绝打开。试看版 `zen-read-m0-demo` 里的书和位置搬进本机书库后才删旧库|
|T07|`web/src/sync/`：Basic 登录、分页列表、分段校验、429/503 冷却、只发布进度、读回核对后才算同步；书文件校验 SHA-256 后才保存|
|T08|`web/app/src/`：书架、连接、阅读、笔记（只读）、设置；目录、搜索、笔记、排版共用一个侧栏，窄屏覆盖在正文上|
|T09|接通真实同步实现；`web/README.md`；试验页移到 `/app/m0.html`，只在开发构建里|

### 14.2 与设计的差异

- 侧栏一次只开一个，没有做「目录与笔记同时展开」的双栏布局。
- 路由用 `#/library/<工作区>` 形式，静态托管不用改 nginx；设置与存储合为一页。
- 书架没有做分页或虚拟列表，千本书架的性能没有测过。
- 与 Android 一致，点目录、搜索结果、笔记跳转会保存进度；重排、恢复和同步不会。

### 14.3 验收

|ID|结果|证据|
|---|---|---|
|A05|通过|两个账号与本机互不串；切换后迟到的响应不写入；移除只删自己的（`sync.spec.ts`）|
|A06|通过|私密书和笔记不出现；坏分段、较新版本、列表中断时停止上传并保留旧书架|
|A07|通过|离线进度刷新、重输密码后上传；往回读能胜出；缩放和换排版不产生进度|
|A08|通过|发布期间的新编辑保留；改名成功但回应丢失时从云端认出，不重复发布|
|A09|通过|同书一写一读、关闭后可接手、另一本不受影响；没有 Web Locks 时只读|
|A10|通过|先有记录后有文件、内容不对、存储写满都不显示成功|
|A13 子集|通过|旧版到新版升级（仅 Chrome）、更高版本的库拒绝打开；完整 A13 属于 M2|

以上用的都是模拟 WebDAV 和测试书。另外核对过：

- 能读懂 Android 同步引擎写出的真实格式样本（`cli/test/fixtures/interop`）。
- 命令行版能读到网页发布的进度（一次性检查，没有留成自动测试）。
- 从线上试看版的代码（`9ef0fba1`）升级，书和位置都在（一次性检查，Chrome）。
- 最终开发构建 `c8c18731f36a6e6b`：类型检查通过；单元 344 项、CLI 71 项通过；Chrome 与 Firefox 共 170 项通过，2 项跳过（升级测试只在 Chrome 跑）。此前一轮在内存耗尽时 Firefox 有 7 项失败，降低并发后同样的用例全部通过。

### 14.4 没有验证

- 真实 WebDAV 服务器，以及 Android 真机与网页的实际往返。
- T05 的三例 Android 真机测试。
- Edge、Safari、真手机浏览器、屏幕阅读器、真实出版书、千本以上的书架。

### 14.5 上线试用（2026-12-23，用户要求）

- 地址 https://zenread.magcraft.cn/app/ ，线上 build `b643439e2c55f3d0`。先发布 `68767176326e121e`，核对时发现下面的问题，修好后再次发布。
- 修复：离线缓存跳过了带 `#` 的地址，而 M1 的页面地址都带 `#/…`，所以断网时在书里或设置页刷新会打不开。已修正，「断网重开」测试加了这两种刷新；修复前该测试以同样的错误失败。
- 修复后本地：单元 344 项通过，Chrome 与 Firefox 共 170 项通过、2 项跳过。
- 线上核对：Chrome、Firefox 新访客导入 120 章测试书、跳转、保存、断网重开、断网刷新；老访客从 `fe429a002f369643` 升到 `68767176326e121e`、再升到现在这一版，书和位置都在。手机尺寸和 WebDAV（模拟服务器）只在 `68767176326e121e` 上核对过，之后只改了离线缓存这一处。
- 从 `68767176326e121e` 升级后第一次开书用了约 7 秒，等新阅读器装好；其余开书在 2–5 秒内。

## 15. M2 实施与验证记录（2026-12-23）

用户要求「继续开发 M2」。D02 仍然有效：三例 Android 真机测试通过前，`web` 不合入 `native` 或 `main`。

### 15.1 交付

|任务|内容|
|---|---|
|T10|高亮、下划线、笔记、书签可以新建、修改、删除并双向同步，标签仍只读。规则在 `web/src/domain/annotations.ts`，写入在 `web/src/storage/storage.ts`。同一段重复标注时较晚的留下，另一条写成删除记录；删除总是胜出|
|T11|`web/src/domain/export.ts` 按书或整库导出 Markdown。`backup.ts` 和 `zip.ts` 制作、检查备份；打开的备份是单独的只读书库，确认后才合并|
|T12|下面的检查清单、`web/README.md`、`docs/releasing.md` 的网页版一节|

共用引擎 `book.js` 有两处改动，只在网页里生效：读取当前页信息供加书签用；有选区时按 Esc 取消选区。已登记在 `UPSTREAM.md`。

### 15.2 与设计的差异

- 没有新建 `features/` 目录和 `storage/annotations.ts`，代码沿用 M1 的平铺结构；标注和进度共用同一套事务。
- 点正文里的标注会弹出小菜单，不再直接打开笔记面板。
- 数据库版本没有变，待同步记录只多了一个可选字段，所以可以退回 M1。退回后，打开过的备份会显示成名为 `backup.invalid` 的书库，不影响其他书库。
- 备份合并回账号时，只补制作备份时还没同步的修改；合并回本机时取全部内容，同一处保留较新的。
- 备份文件没有加密，单个最多 4 GB。私密书、未知类型、连接用户名和密码不写进去；书库名称里有服务器域名。

### 15.3 验收

|ID|结果|证据|
|---|---|---|
|A01–A04|通过|沿用 M0 的浏览器测试；Android 旧入口真机三例通过（§15.7）|
|A05–A10|通过|M1 的用例全部重跑|
|A11|通过|去重、删除不复活、标签先到（`annotations.test.ts`、`annotations.spec.ts`）；会话 ID 不出站|
|A12|通过，未用真机|Android 同步引擎能读网页新建、修改和删除的标注，且不会重发（`WebInteropTest`，与 `interop.test.ts` 共用样本）；导出转义 HTML 并排除私密内容（`export.test.ts`、`export.spec.ts`）|
|A13|通过（升级只测了 Chrome）|旧版到新版升级；写满、写入中断时保留文字；另用 M1 真实构建做了 M1→M2→M1→M2，书、位置和书签都在（一次性检查）|
|A14|部分通过|窄屏、深色、焦点和 Esc 已测；axe 没有严重或关键问题，只有 4 类中等的地标提示（一次性检查）。屏幕阅读器和 200% 缩放未测|

最终开发构建 `972588fdce7294d8`：类型检查通过；单元 364 项、CLI 71 项、Android 数据同步模块 71 项通过；Chrome 与 Firefox 共 186 项通过，2 项跳过（升级测试只在 Chrome 跑）。引擎和许可证核对通过，没有新增依赖。

### 15.4 没有验证

- 真实 WebDAV 服务器，以及 Android 真机与网页的实际往返。
- Edge、Safari、真手机浏览器（触屏选字和下拉加书签）、屏幕阅读器、200% 缩放。
- 用鼠标拖选文字：自动测试用脚本建立选区，双击选词用的是真实鼠标事件。
- 真实出版书、千本以上的书架、接近 4 GB 的备份。

### 15.5 上线前清单

1. 用户同意上线，并知道上面这些还没有验证。
2. 在 `web` 分支、没有未提交改动时运行 `web/deploy/publish.sh`；它会重新构建并检查引擎和许可证。
3. 上线后用新访客和老访客各开一次书，检查断网重开。
4. 出问题时把服务器上的 `current` 指回 `releases/b643439e2c55f3d0`（M1）。数据库版本相同，已有数据仍能打开。

### 15.6 上线试用（2026-12-23，用户要求）

- 地址 https://zenread.magcraft.cn/app/ ，线上 build `fd6e5cb95b122f87`，代码是提交 `ca83df76`。上一版 `b643439e2c55f3d0` 留在服务器上，可以回退。
- Chrome 和 Firefox 新访客：导入、写笔记、加书签、导出、备份、打开备份、断网重开都正常。
- 老访客（Chrome）从 M1 升级：关掉网页再打开后换成新版，书和位置都在，能写笔记。
- WebDAV：在线上页面里接模拟服务器，能看到手机的笔记，网页写的笔记也已上传。没有连过真实服务器。

### 15.7 Android 真机三例（2026-12-24，用户手动执行）

- 设备：OnePlus PLZ110，Android 17（API 37），WebView `com.google.android.webview` 159.0.8154.107。结果由用户从测试包里复制回来。
- 直接打开书 94 毫秒、预热完成后打开书 615 毫秒、预热没完成就打开书 91 毫秒，三例全部通过。
- 用户当时不能用 adb，所以测试包加了桌面图标和结果页（`DeviceTestActivity`，只在测试包里）；跑的仍是 `ReaderLegacyEntryTest`，原来的 adb 方式照常可用。同一个包在 Android 16 模拟器上两种方式都是三例通过；故意改坏的包会显示「没有全部通过」。
- 只覆盖这一台手机，用的是合成的小书。没有测真实书籍、完整应用，以及手机与网页的实际同步往返。

### 15.8 真实 WebDAV 放行与连接页说明（2026-12-24，用户要求）

- 用户的 `dav.magcraft.cn` 原先对预检返回 401，也没有跨域响应头，所以手机能同步、网页连不上。已在 ECS 的 `/etc/nginx/conf.d/dav-magcraft-https.conf` 放行 `https://zenread.magcraft.cn`：只有这个来源的预检免登录，读写仍由 WebDAV 校验密码。
- 用假账号在线上网页试连：Chrome 和 Firefox 都收到服务器的 401，不再被浏览器拦截，Chrome 显示「用户名或密码不对」。真实账号的读取和上传由用户自己试，还没有结果。
- 连接页原来写着「书和标注只读取，不改动」，是 M1 的说法。M2 会写回划线、笔记和书签，已改正。

### 15.9 合入 native（2026-12-24，用户要求）

- `native` 自分出 `web` 后没有新提交，直接快进，没有冲突。
- 合入前在独立副本上对提交 `962d1718` 跑了 `:app:assembleDebug test lintDebug`，全部通过，共 1193 项测试（部分任务取自构建缓存）。
- 完整应用还没有用真实书籍在手机上试过，发下一个 Android 版本前要补。

## 16. M3 实施与验证记录（2026-12-24）

原计划只到 M2。用户在「更多格式、标签和分组可改、上传书、打磨现有功能」里选了打磨，所以 M3 不加新格式，也不增加写入云端的内容。

### 16.1 交付

- **大书架和笔记页：** 先画 120 项，快滚到底时再补；搜索仍查全部。从别的页回来时停在原来的位置（只在当前标签页里记住）。同步时连续的变动合并成一次读取。
- **双侧栏：** 笔记固定在右边，目录、搜索、排版在左边。窗口至少 1288px 宽时两边可以同时开，正文不少于 640px；不够宽时只留后开的那个。点正文里的标注，笔记列表会滚到那一条。
- **放大和矮窗口：** 高度不到 416px 时顶栏和底栏收窄，400% 缩放和横放的手机能看到正文。
- **手机：** 第一次保存时，状态文字不再把正文往下推。
- **更新提示：** 其他标签页还占着旧阅读器时，6 秒后提示关掉它们；以前只显示「请稍候」。

数据库版本和同步格式没有变，可以直接退回 M2。没有新增依赖，没有改共用引擎。

### 16.2 大书架实测

2000 本书、每本 3 条笔记和一张封面，本机 Chrome，各测一次：

|项目|改动前|改动后|改动后，CPU 降到四分之一|
|---|---|---|---|
|首批封面显示|741 毫秒|105 毫秒|397 毫秒|
|打开笔记页|1083 毫秒|234 毫秒|270 毫秒|
|清除搜索|343 毫秒|46 毫秒|82 毫秒|
|超过 50 毫秒的卡顿|有，最长 545 毫秒|没有|没有|

2001 本书时翻页（CPU 降到四分之一）也没有卡顿。

### 16.3 验收

- 类型检查、364 项单元测试、引擎和许可证核对通过。
- Chrome、Firefox、Edge 159 共 304 项浏览器测试通过，2 项跳过（升级测试不支持 Firefox）。新增 `layout.spec.ts`；Edge 改动前的 94 项也全部通过，不需要专门改动。Edge 是核对过签名的官方包，解压使用，没有安装。
- Android 16 模拟器的 Chrome 133，用真实触点：点左右翻页、滑动翻页、长按选字、划线、下拉加书签都正常，划线和书签已存进数据库。
- Firefox 里用鼠标拖选文字能弹出菜单并划线。

### 16.4 没有验证

- 真实 WebDAV 账号往返、真实出版书、真手机、iPhone 和 Safari、屏幕阅读器。
- Chrome 和 Edge 里用鼠标拖选文字：自动化工具做不了跨域画布里的拖动。双击选词用真实鼠标事件测过。
- 封面每次同步最多下载 60 张，千本书架第一次要同步多次才能补齐。这是为了不触发网盘限流，M3 没有改。

### 16.5 上线试用（2026-12-24，用户要求）

- 地址 https://zenread.magcraft.cn/app/ ，线上 build `efa330f65f31053b`，代码是提交 `38ac0f62`。上一版 `71d1dd0a6911ccfd` 留在服务器上，可以回退。
- Chrome、Firefox、Edge 新访客：导入、写笔记、加书签、导出、备份、打开备份、断网重开都正常。
- 老访客（Chrome）从 M2 升级：关掉网页再打开后换成新版，书和位置都在，能写笔记。
- 线上放入 1500 本测试书，书架 0.1 秒左右出现；双侧栏和 400% 缩放的版面正确。
- 没有连过真实 WebDAV 账号，只确认了跨域预检仍然放行。

## 17. 扫码连接（2026-12-25）

用户要求网页版能用手机扫码绑定 WebDAV，效果和手动填写一致，并在发送前检查服务器能不能用。

### 17.1 交付

- **网页：** 连接页显示二维码，收到账号后填进原来的表单并走同一个连接流程。二维码两分钟换一次，页面开着时最多自动换 5 次。书库页显示当前账号的用户名。
- **中转：** `web/deploy/pair/relay.py`，只用 Python 标准库（服务器上没有 Node）。
- **Android：** 「设置 → 同步 → 扫码连接网页版」。先按浏览器的方式问服务器（四种请求的预检，再带密码读一次 manifest），通过后才开相机；确认页之后验证锁屏再发送。新增相机权限，安装包大约 0.5 MB。
- 不能替别人的 WebDAV 放行：跨域许可只能由那台服务器给。不做流量转发，那样会经手用户的密码和书。

### 17.2 验收

- 网页 387 项单元测试通过；Chrome、Firefox 共 210 项浏览器测试通过，2 项跳过；Edge 只跑了新增的 4 项。中转 3 项通过。
- Android：`data:sync`、`feature:settings`、`feature:library` 共 132 项单元测试通过；两端对同一份样本加密结果逐字节一致。
- Android 16 模拟器，相机对着网页上真实的二维码：授权相机、扫码、确认、锁屏验证、发送、网页自动连接并同步，全程走通；正式构建（R8）用临时放开本机地址的包也走通。用过的二维码、服务器没有放行跨域，提示都正确。

### 17.3 真机

- 发布前用户在自己的手机上装测试包试过，之后要求发版；具体试了哪些情况没有记录。

### 17.4 上线（2026-12-25，用户要求）

- 中转和网页版已上线，代码是提交 `2a41ba86`，线上 build `5300fc6284b2e877`；上一版 `e05b0de807eadec7` 留在服务器上，可以回退。Android 端随 0.23.0 当天发布；0.22.0 和更早的版本没有扫码入口。
- 线上用 Chrome、Firefox 各走一遍：模拟的手机加密发送，经真实中转，网页约 2 秒内连接并同步（WebDAV 是浏览器里拦截的假服务器）；同一个二维码再发一次被拒绝；断网重开正常。
- 其他来源的网页请求中转返回 403；原有页面和 WebDAV 预检不受影响。
