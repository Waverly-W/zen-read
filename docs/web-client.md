# Web 客户端详细设计（M3 已上线试用，待真实 WebDAV 验收）

## 1. 文档状态与边界

- **M3（2026-12-24）：** 用户选定「打磨现有功能」：大书架、目录与笔记同时展开、放大显示、手机触屏和 Edge。已实现并上线试用，见[计划 §16](plans/2026-12-20-web-client.md)。其他格式、标签与分组写入、上传书仍待定。
- **当前状态（2026-12-24）：** M2（标注、导出、备份）已实现，在 Chrome 和 Firefox 的受控测试中通过，并已上线试用。Android 真机三例已在一台 Android 17 手机上通过，合并门禁解除，已应用户要求合入 `native`。没有连过真实 WebDAV。实测、与设计的差异和未验证项见[计划 §14–§15](plans/2026-12-20-web-client.md)。下面几条是 M0 阶段的记录。
- 状态：用户批准沿设计先M0再按DAG推进M1/M2。T01–T04已实现，正式项目Chrome157与Firefox162各58项完整通过（合计116）；T05仍待Android指定设备动态。Android三例可编译且审阅通过，未安装运行，不自动进入M1，不称完整Web客户端。
- 依据：仓库 `a22e7dfbb00accc0946f9499820f3508ef2da7f0`，Android `0.19.0`；以下源码锚点均以此版本为准。
- 目标：让桌面浏览器接续 Android 阅读并整理笔记，不迁移整个 Android 工程，不建立自有云服务。
- 本文给出一套固定的建议范围：M1 内部 Alpha；M2 公开 v1。M0 是必须先通过的架构验证，不是可跳过的准备工作。
- 公开 v1 包含 EPUB、本地独立书架、WebDAV 云书架只读、进度及标注/笔记/书签双向同步、标签只读、Markdown 导出、经验证的离线阅读。**不包含本地书上传、标签写入或云书架整理**。
- 本地默认 Chrome/Edge + Firefox，Safari 单列未验收；开发采用仅 loopback 的 `http://localhost:4173`（A）/`http://localhost:4174`（R）。用户批准本地开发、必要项目依赖准备和受控测试；正式域名、真实 DAV 目标未决定，不含 commit/push/生产部署、真实账号或用户书籍授权。实施批准不等于架构、浏览器兼容或全部工程细节已验证。
- 最新实测：类型通过、10文件294项单元通过；双源build `a6ee57aaf90c2b78`、引擎及分发法律核验通过；原项目入口Chrome157+Firefox162完整116项通过（87.36秒），最终CLI71/71及离仓库打包通过。Android旧URL/standby三例已编译/审阅但未装设备执行。旧Firefox运行库截断/旧PW1.56.1缺frame事件故障的日志保留；用户先批准隔离对比、再批准精确PW1.66.1正式升级，同断言验证成功，不宣称定位所有上游修复。细节见计划§13.1–§13.2。
- 用户已明确批准D01分层许可：真实分发模块/引擎法律全文保持严格，stackback仅未分发开发工具链缺文单列，不补造MIT或授权发布。最新模块图已证明其不进入产物。实施/证据/权限见 [DAG计划](plans/2026-12-20-web-client.md) §11–§13；唯一隔离目录 `/tmp/zen-read-web-engineering-20261220`，未合主目录、提交、推送或部署，未访问真实DAV/用户书籍。浏览器安装/其他支持状态按计划最新证据，不拿Chrome替代Firefox/Edge/Safari。

- 2026-12-23 用户要求先发一版试看：M0 试验页上线在 https://zenread.magcraft.cn/app/ （落地页同域名、按路径区分），阅读画布按 §4.1 单独放在 `reader.zenread.magcraft.cn`，只能被应用页内嵌。应用固定在 `/app/` 路径下，两源的 nginx 配置在 `web/deploy/nginx/`，发布用 `web/deploy/publish.sh`（两份产物一起切换，旧版保留在服务器上可回退）。这一版只读本地 EPUB，不含 WebDAV；不等于 M1，T05 的 Android 真机项仍未验收。

### 1.1 需求编号

|编号|需求与验收方向|建议阶段|
|---|---|---|
|W01|无需 Zen Read 账号；用户自配 HTTPS WebDAV；账号与本地工作区严格隔离|M1|
|W02|本地 EPUB 导入、目录、搜索、排版、键盘翻页；不自动上传|M1|
|W03|读取 Android 云书架及公开书籍，按需下载、校验、恢复点 CFI|M1|
|W04|仅真实阅读动作产生进度；离线落盘、重联收敛，不以最高百分比裁决|M1|
|W05|已有标注可读；高亮、下划线、笔记、书签双向同步及 Markdown 导出|只读 M1；写入/导出 M2|
|W06|无凭据仍可读已缓存书；双源离线、容量及保存状态如实显示|M1，受 M0 门禁约束|
|W07|不可信书籍不能取得 DAV 凭据、账号库或任意网络能力|M0 验证、全阶段约束|
|W08|多标签写者互斥、pending 不丢失、较新协议拒写、失败可恢复|M0 验证、全阶段约束|
|W09|桌面优先，窄屏可用，键盘与焦点可达；沿用低饱和品牌|M1|
|W10|保留 GPL-3.0-or-later，单份引擎及同步纯逻辑，交付可回退|全阶段|

非目标：自建账号/收费/社交/官方托管；阅读统计同步；AI、RSS、article、TTS、S3、connector；PDF/CBZ 原生漫画等价体验；Web 新 TXT 导入；移动端替代 Android；云书籍/分组/private 修改；远端压缩、清理或删除。

### 1.2 能力矩阵（全部为未来建议）

|能力|M0 架构验证|M1 内部 Alpha|M2 公开 v1|后续独立审阅|
|---|---|---|---|---|
|EPUB 引擎/桥接|合法合成样本；授权样本另行许可|本地导入、目录/搜索/排版|稳定化及无障碍验收|PDF/CBZ/其他格式|
|WebDAV|受控 CORS/DAV；真实服务须临时授权|只读书架与文件下载；只发布进度|增加标注/笔记/书签发布|书架整理、其他传输|
|本地书|只读 File 入口验证|只进 local workspace|维持本地，不隐式匹配云端|显式上传增强，不属于 v1|
|标注/标签|数值 ID 与 UUID 映射验证|已有标注、笔记、标签只读|标注可写；标签仍只读；Markdown 导出|标签写入另设门禁|
|离线/多标签|双 origin SW、锁、持久化实测|通过验证的组合开放|故障/升级/容量验收|更多浏览器适配|
|隐私|隐藏记录先读；内容攻击样本|不列出/下载私密内容|保持；不提供伪密码锁|任何私密访问需重新设计|

## 2. 当前事实与复用证据

|锚点|当前事实|对设计的约束|
|---|---|---|
|`README.md:16`、`settings.gradle.kts`、`core/model/build.gradle.kts`|产品 Android-only，多模块 Kotlin；model 是 JVM 模块|不称已有 Web 客户端；不直接 import Kotlin 到浏览器，不为此迁 KMP|
|`website/`、`website/styles.css:1-2`|现有静态落地页；VioletLight 品牌|新增应用与 website 分离，不把静态页充作可用客户端|
|`reader/engine/src/main/assets/reader/UPSTREAM.md`|已修改的 foliate-js 固定副本，来自 Modu `83e39a79`|保留唯一物理源码；改动登记，不另养长期分叉、不顺手升级上游|
|同目录 `src/book.js:1743-1746`|`callFlutter` 直接调用 `flutter_inappwebview.callHandler`|Web 必须新增受限宿主适配，不能声称桥接已经支持浏览器|
|同文件 `2791-2827`|JSON query 参数；fetch→blob→按 URL pathname 构造 File；standby 的 `zenOpenBook(href)` 一次性|不能把 blob URL 填入现有入口，扩展名会丢；新增受限 File 入口，保留 Android URL 行为|
|`ReaderController.kt:27-78`、`ReaderEvent.kt:24-83`（`reader/engine/src/main/kotlin/com/zenread/reader/engine/`）|已有翻页/CFI/样式/标注替换；选区和标注点击使用本机 Long ID|Web 命令逐项适配；云端 UUID 必须映射，不能直接传数值 ID 给同步层|
|`src/book.js:1898-1930`、`src/epubcfi.js`、架构 §4|位置带 `readingAction`，应用同步时抑制；持久位置收拢成点 CFI|布局变化不写；百分比只显示并按协议四位小数，不作为胜负依据|
|`src/book.js` 桌面输入、`reader-bootstrap.js`|桌面输入需 `style.desktopPageInput=true`；现代入口只选 Apple/Chrome≥100，Firefox 会走 legacy|M0 验证 Web 专用入口；不能把旧 bundle 宣称为新接口已兼容|
|`src/script_policy.js`、`src/frame-script-policy.js`|已有作者脚本清理与书内 iframe sandbox；部分兼容模式允许父拥有的事件脚本|复用并审查，不因现有清理就宣称外部 CSS/图片全被阻断|
|`cli/src/sync/record.js:24-137`、`merge.js`|typed 归一化、canonical、未知 kind 保留；确定性 LWW；标注墓碑永胜|提取纯内核；不从 UI 重新发明协议，不压缩或重发不理解的记录|
|`cli/src/library.js:49-87`|mirror+pending；进度时钟 `max(now,known+1)`；prune 重读 pending|浏览器必须做事务内版本比较，不能同步成功后清空队列|
|`cli/src/sync/segment-log.js:91-107`|旧坏 hash 分段存在按年龄跳过的宽容路径|Web 默认所有坏分段阻断发布并展示诊断；不是无说明照搬 CLI 策略|
|`data/sync/src/main/kotlin/com/zenread/data/sync/engine/RoomSyncLocalStore.kt:280-328`|同书/type/cfi 的不同 UUID 去重，较晚编辑再较大 UUID 胜；输家墓碑；tags 独立记录|M2 事务去重；M1 不因只读展示而偷偷发布墓碑|
|同目录 `SyncEngine.kt:74-135`|发布日志先于书文件；Android 支持独立 folder|有 metadata 无文件可能是中断，不判删；浏览器账号 identity 必须包括 folder|
|`cli/src/library.js:1-17`、`cli/src/sync/segment-log.js`|CLI 文件缓存跨账号共享、依赖 Node fs/Buffer/crypto；只发自身 pending|浏览器不照搬缓存隔离或 Node IO；新增浏览器适配，保持 CLI 功能边界|
|`cli/test/interop.test.js:60`、interop fixtures|测试 EPUB 字节为 `moby`，验证协议而非 EPUB 渲染|M0 另造合法合成 EPUB；用户样本必须当时授权，不能称 fixtures 全为真实书|

TXT 在 Kotlin 导入时转 EPUB，手机转换后的 EPUB 可进入 v1；CBR/CB7/CBT 等原生转换路径不属于浏览器能力。JS 中存在 PDF/CBZ 不等于原生漫画质量已经迁移。

## 3. 选型、许可和模块

|决策|建议与理由|代价/停止条件|
|---|---|---|
|应用壳|Vite + React + TypeScript；必要时选轻量成熟路由库|新版本在实施时锁定，当前不编造 lockfile；不引入 SSR/自建后端。唯一的例外是扫码连接的中转（2026-12-25）：它只转交一条自己解不开的密文，不存账号，也不经手 WebDAV 流量|
|本地库|Dexie 封装 IndexedDB；Blob 存 IDB，静态资源存各源 Cache Storage|事务、升级及配额要显式处理；不以 localStorage 存书/凭据|
|同步内核|`packages/sync-core/` 提取 record/merge/layout/errors 及协议验证；CLI 原路径薄 re-export|Node/browser 适配分开；错误类型身份、canonical、序列化与测试向量不得变；发布打包须同时纳入门禁|
|引擎|构建从 `reader/engine/src/main/assets/reader/` 复制只读产物到 R|产物可复制，源码不能长期复制；Android 旧入口回归是必需成本|
|双源宿主|A 应用壳持凭据/IDB；R 可信阅读画布无用户持久库；书内文档嵌套于 R|部署两 origin、双 SW、浏览器验证成本；失败不得静默退回同源|
|调度|每账号 sync 锁 + 每工作区/书 writer 锁，BroadcastChannel 仅通知|无 Web Locks 时只读，不能自造不可靠租约冒充安全写入|

工程布局选定建议：`web/` 独立 npm 工程，不建立根 Node workspace、不改 Android 根构建。`packages/sync-core/package.json` 定义内部 ESM 包，唯一源码在 `src/`；Web 的 Vite/测试配置以固定 alias `@zen-read/sync-core` 指向该目录入口，不依赖包注册表。CLI 新增 `scripts/vendor-sync-core.mjs`，在既有 prepare/prepack 链中按清单复制同一源码、包说明和 LICENSE 到忽略跟踪的 `cli/vendor/sync-core/`；原 record/merge/layout/errors 入口薄 re-export 到该产物，避免 layout 的 errors 依赖越出纯包或产生两套错误类。CLI 现有 npm files 已包括 vendor；已发布包无仓库上层目录时只验证并保留内置产物，不删除它。由 T03 验证 `npm pack` 后脱离仓库运行，不发布第二份长期源码、不要求 CLI 用户安装整个仓库；这是一种已选定的提案，不留多个打包路径给实施者猜测。

开源比较与边界：
- [foliate-js](https://github.com/johnfactotum/foliate-js)：MIT，无稳定 release 的依赖风险通过复用仓库现有固定副本控制，不在本项目顺手追新。
- [Readest](https://github.com/readest/readest)：AGPL-3.0、Next/Tauri；可借鉴布局与交互，本文不建议复制代码，避免混淆本项目 GPL 与上游义务。
- [ReadAny](https://github.com/codedogQBY/ReadAny)：GPL-3.0-or-later，可作源码参考，不推定其云格式兼容 Zen Read。
- 应用继续 GPL-3.0-or-later；新增依赖逐项核验许可证、notice、源码提供义务，构建附引擎及第三方许可清单。不从其他项目复制一整套同步客户端。

建议文件树（均未创建；具体命名由设计审阅冻结）：
```text
web/
  app/                         A：React 入口、路由、组件、主题
  reader-host/                 R：静态入口、受限 adapter、独立 SW
  src/domain/                  书架/笔记/进度用例，不依赖 React
  src/storage/                 Dexie schema、迁移、workspace、备份
  src/sync/                    browser transport、调度、pending、能力检查
  src/reader/                  A 侧 controller、消息校验、会话映射
  src/security/                URL/消息/内容限制与日志脱敏
  scripts/                     双产物构建与单源引擎复制检查
  test/{unit,browser,fixtures}/ 合成 EPUB、受控 DAV、端到端故障场景
packages/sync-core/             runtime-neutral 纯逻辑与协议向量
cli/src/sync/                   保留兼容入口及 Node IO；不长期两份 merge
reader/engine/src/main/assets/reader/  唯一引擎，最小 File/bridge 改动
```

T06 先冻结 `web/src/domain/contracts.ts` 的 Storage API 与 SyncFacade：`readSnapshot(ws)` 返回 revision、公开书架/只读标注、保存状态、同步状态和 cloudConfirmedAt；`sync(ws,signal)`、`download(ws,hash,signal)`、`submitProgress(ws,writerToken,location)`、`subscribe(ws,onRevision)` 负责用例边界，失败为明确类型结果而非空数据。T07 提供真实实现，T08 只消费合同而不直接写表；mock 仅用于局部 UI 开发/单元测试，T09 必须真实接通受控 DAV+IDB 后才能验收。M2 新增标注命令也先扩此合同、审阅后实现，不由组件越层发网络。

## 4. 安全边界与消息协议

### 4.1 origin 与数据流

```text
用户配置 DAV ──HTTPS/Authorization── A：应用壳（凭据仅内存、用户 IDB）
                                      │ File+当前标注+受限配置
                                      │ 精确 origin/source 的握手与端口
                                      ▼
                                  R：可信画布（另一 origin）
                                      │ 父拥有的引擎/DOM 能力
                                      ▼
                                  不可信 EPUB 章节 iframe
```

- 正式环境 A/R 使用不同 origin，可为同站不同子域；开发用 localhost 不同端口。不同 path 不是隔离。正式域名、TLS、部署由用户外部决定，本轮不配置。
- R 只拿当前 File、当前书标注和有限阅读配置；不接收 DAV URL、用户名、密码、完整书架、账号 IDB 或网络 fetch 代理。R 自己的 SW 只存引擎静态资源，不持久化用户数据。
- R 与书内文档仍共享部分 DOM 能力，故“双源”不替代内容清理。作者脚本始终关闭；拒绝由书籍启用 `allowScript`、改变 CSP、切换宿主能力或导航可信框架。
- 外层 A→R 的 iframe 建议 `sandbox="allow-scripts allow-same-origin"`，前提严格不同 origin；不授予 top-navigation/popups/forms。内层 R→书籍默认仅 `allow-same-origin`，不许作者脚本；WebKit 父拥有事件监听所需的 allow-scripts 例外须 M0 单独验证，且书内 CSP 仍为 `script-src 'none'`。两层 sandbox 不可混为一谈，R 的 SW 注册/partition 是否受外层 sandbox 限制也是离线阻断项。
- origin 隔离不是浏览器 CPU/内存或独立进程保证；巨型解压/DOM 仍可拖慢浏览器，输入预算、取消及必要 worker 隔离必须独立验证。
- A 文本/笔记默认 textContent/React 文本输出；错误不使用 innerHTML。封面按受限图像解码，拒绝 SVG 封面直接执行；不把不可信 Markdown 当可执行 HTML。

CSP 部署草案（M0 需核实 blob 章节的实际继承与字体/样式需求，失败回审）：
- A：`default-src 'none'`，`script-src 'self'`，`style-src 'self'`，`img-src 'self' blob: data:`，`font-src 'self'`，`frame-src <固定R>`，`connect-src 'self' https:`，`object-src 'none'`，`base-uri 'none'`，`form-action 'none'`。HTTPS 通配是静态壳接纳用户 DAV 的代价；传输层仍只能请求当前账号规范根下路径，不暴露任意 URL 代理。
- R：`default-src 'none'`，`script-src 'self'`，`connect-src 'self' blob:`，`img-src 'self' blob: data:`，`font-src 'self' blob: data:`，`style-src 'self' blob: 'unsafe-inline'`，`frame-src 'self' blob:`，`object-src 'none'`，`base-uri 'none'`，`form-action 'none'`，`frame-ancestors <固定A>`；worker 仅确有需要时开放 `'self' blob:`，不能照搬外网 worker 权限。
- 书内进一步 `script-src 'none'; connect-src 'none'; img-src blob: data:; font-src blob: data:; style-src blob: 'unsafe-inline'; frame-src 'none'; form-action 'none'`；资源预处理仅允许已解析 archive 条目转换出的、当前书白名单中的 blob，限额的安全栅格 data，以及固定内置资源转换出的 blob。移除任意外网或 `self` 路径/查询资源、CSS `url()`/`@import` 及 SVG 外部引用；书内即使能请求 R 也可经访问日志打点，故不能把 shell 的 `'self'` 许可继承为书内资源许可。固定引擎资源仅由 R 宿主按构建清单加载，书籍不能指定其 URL/查询参数。R 服务器不提供可被书利用的回显接口。
- `frame-ancestors` 用 HTTP 响应头，不依赖 meta。A/R 不挂认证 cookie、不共享 Domain cookie；M0 必须核查实际响应头而非只看配置文件。
- 建议输入预算：EPUB 压缩体 100 MiB、解压总量 500 MiB、单资源 20 MiB、最多 10,000 项、解压比 100:1，限制 DOM/SVG 复杂度并可取消。是待验证的产品限制，不是现有能力；超限明确失败，不截断后冒充完整书。
- 外链只允许用户主动点击的 http/https，A 显示目标后用新标签 `noopener,noreferrer` 打开；拒绝 javascript/data/file、自带凭据 URL、自动弹窗及嵌入导航。书内链接仅走验证后的书内 href/CFI，不变成外网请求。

### 4.2 握手、接口与生命周期

1. A 创建新 session、generation 和 iframe；只允许固定 R URL，不把用户数据写入 query。R 使用新的受限 Web 入口，不执行 Android URL 参数取书逻辑。
2. R ready 时，A 必须同时核对 `event.origin === R`、`event.source === iframe.contentWindow`、协议/构建版本；R 对 A 对称校验。
3. A 用精确 `targetOrigin` 转移 MessageChannel；双方绑定 session/generation。之后端口仍校验消息类型、session、generation、requestId 和载荷 schema，不把端口等于授权所有方法。
4. 命令 allowlist 固定映射，不接受任意函数名、eval、脚本或 URL fetch。原 `callFlutter` 由 R 适配器映射有限事件；未知事件明确 unsupported，不假成功。
5. File 用结构化克隆发送，保留 `name`/MIME/字节；R 检查 File 类型、尺寸和扩展名并在原生 File 入口打开。不发送跨源 blob URL，不以 URL pathname 重造丢扩展名的 File。
6. 握手 30 秒（首次访问要先下载阅读器，慢网会超过 10 秒）、普通命令 10 秒超时，开书 30 秒、搜索分批可取消；预算在 M0 测量后调整。乱序结果、重复回执、旧 generation 全丢弃；取消不是保存成功。

以下是拟定协议接口，不是业务实现；本期 allowlist 在此冻结，runtime schema 必须逐项对应，新增方法需重新审阅：
```ts
type Context = { protocol: 1; session: string; generation: number };
type Rect = { x: number; y: number; width: number; height: number };
type Location = { cfi: string; fraction: number; chapterTitle: string | null };
type TocItem = { title: string; href: string; children: TocItem[] };
type ReaderMark = {
  id: number; value: string; type: 'highlight' | 'underline' | 'bookmark';
  color?: string; note?: string; hasReaderNote?: boolean;
}; // id 仅当前会话有效，value 保留标注范围
type SafeStyle = {
  fontSize: number; lineHeight: number; theme: 'paper' | 'dark';
  desktopPageInput: true; allowScript: false;
};
type Command =
  | { kind: 'openFile'; file: File; initialCfi: string | null; style: SafeStyle }
  | { kind: 'turn'; direction: -1 | 1; unit: 'page' | 'section' }
  | { kind: 'gotoCfi'; cfi: string }
  | { kind: 'gotoHref'; href: string }
  | { kind: 'approximateGoto'; fraction: number } // 用户确认的恢复，不立刻回写
  | { kind: 'style'; value: SafeStyle }
  | { kind: 'marks'; value: ReaderMark[] }
  | { kind: 'search'; query: string }
  | { kind: 'cancel'; targetRequestId: string }
  | { kind: 'clearSelection' | 'bookmarkHere' | 'getLocation' | 'close' };
type Request = Context & { type: 'command'; requestId: string; payload: Command };
type Reply = Context & { type: 'reply'; requestId: string } & (
  | { status: 'accepted' }
  | { status: 'completed'; location?: Location }
  | { status: 'rejected'; code: string; message: string }
);
type ReaderEvent =
  | { kind: 'loadEnd'; direction: 'ltr' | 'rtl' }
  | { kind: 'metadata'; title: string; author: string; cover?: Blob }
  | { kind: 'toc'; items: TocItem[] }
  | { kind: 'progressChapters'; fractions: number[] }
  | { kind: 'chapterState'; section: number; sections: number; page: number; pages: number }
  | { kind: 'relocated'; location: Location; chapterHref: string | null; readingAction: boolean }
  | { kind: 'selection'; cfi: string; text: string; rect: Rect; annotationIds: number[] }
  | { kind: 'selectionCleared' | 'annotationsWanted' }
  | { kind: 'annotationClick'; id: number; cfi: string; rect: Rect }
  | { kind: 'bookmarkRequest'; remove: boolean; cfi: string; excerpt: string; fraction: number }
  | { kind: 'bookmarkState'; cfi: string | null }
  | { kind: 'searchBatch'; chapter: string; hits: { cfi: string; text: string }[] }
  | { kind: 'searchProgress'; fraction: number }
  | { kind: 'searchEnd'; cancelled: boolean }
  | { kind: 'tap'; x: number; y: number }
  | { kind: 'shortcut'; action: 'toc' | 'search' | 'style' | 'closePanel' }
  | { kind: 'externalLink'; href: string }
  | { kind: 'error'; code: string; message: string }
  | { kind: 'closed' };
type EventMessage = Context & {
  type: 'event'; eventId: number; requestId: string | null; payload: ReaderEvent;
};
interface ReaderBridge {
  request(command: Request, signal?: AbortSignal): Promise<Reply>;
  subscribe(listener: (event: EventMessage) => void): () => void;
  destroy(): void;
}
```

|一期允许的命令/事件组|请求回执与异步关系|宿主规则|
|---|---|---|
|openFile|一次 accepted；随后同 requestId 的 metadata/toc/progressChapters/loadEnd 或 error|loadEnd 才进入 restoring；一次会话只开一本；命令去重不重复开书|
|turn/gotoCfi/gotoHref/approximateGoto/style|completed 或 rejected；relocated/chapterState 异步跟随|恢复/样式变化不写进度；href 仅当前书；外网不 fetch|
|marks/clearSelection/getLocation|completed；getLocation 可带 location；重绘后 bookmarkState|位置查询不等于阅读动作；marks 仅数值会话 ID|
|search/cancel|search 先 accepted，分批 searchBatch/progress 后 searchEnd；这些事件必须带原搜索 requestId；cancel 自身 completed|searchProgress=1 不等于最后结果已到；取消后丢弃旧批次，不混入下一次搜索|
|bookmarkHere|accepted 后 bookmarkRequest；A 事务落盘后发 marks；无写权限 rejected|M1 只读；M2 仍由 A 校验 writer/UUID，不直接信任书签回调|
|close|R 释放资源后 completed，可发 closed|A 不以 close 回执代替自己的 IDB 保存；超时仍销毁旧代|
|selection/annotationClick/bookmarkRequest/annotationsWanted/bookmarkState|自发事件 requestId=null，eventId 单调；请求引起时可关联请求|rect 是 R viewport CSS px，A 按 iframe 位置换算；numericId 查当前映射；选区范围不可 collapse|
|tap/shortcut/externalLink|自发事件，不提供任意 handler 返回值|外链经用户操作另开；不允许 top-navigation；AI/TTS/翻译/PDF/图片预览等未列事件统一 unsupported，不能升级权限|

reply 只确认接受/执行/拒绝，不是持久化或云同步回执。每 requestId 至多一个 reply；后续成功/失败走事件。事件连续顺序按当前端口 eventId 校验，缺失关键结果可超时重试；协议不依赖全局 window 方法返回任意数据。消息矩形/数值须 finite，ID 须安全整数，CFI/href/文本/TOC 深度/批次数量均有预算；建议 CFI≤16KiB、搜索词≤512字符、每批≤100条，最终预算经 M0 校准。除书内 href 外不收任意 URL 资源，禁止把 TS 类型断言当校验。

### 4.3 UUID 映射与 reader 状态机

- A 为 `(workspace, bookHash, session, generation)` 建双向 Map：`numericId ↔ annotationUUID`，从正的安全整数单调分配，本代不复用。R 仅收到 numericId。
- `selection.annotationIds`、点击/删除回调必须在当前 Map 中查 UUID；不存在/旧代/跨书 ID 拒绝并重拉绘制，不能猜测或按 CFI 误删。CFI 只辅助校验，不能代替 UUID。
- 新增标注由 A 生成新 UUID，事务落盘后分配数值 ID 并回绘；R 不能创建可信云端 ID。笔记编辑定位 UUID；annotationtags 记录使用 UUID 独立时钟。任何出站记录禁止 numericId。
- 远端替换、去重或墓碑后更新映射与整批绘制；标注 UUID 墓碑不复活。重新标注同范围必须新 UUID。M1 可用确定性投影折叠重复显示，但不发布去重墓碑。
- 只有阅读进度把范围 CFI 收拢为起点；高亮/下划线等标注保留原范围 CFI（原生 `reader/engine/src/main/kotlin/com/zenread/reader/engine/Cfi.kt:13-18` 提供范围转点帮助函数）。不得为统一字段而破坏范围与去重键。

状态：`idle → frameLoading → handshaking → opening → restoring → ready → closing → closed`；任一步可到 `failed`。恢复 CFI/应用同步/重排期间不写进度；ready 且持有 writer 锁、`readingAction=true`、当前 generation、非 applyingSync 才可写。

CFI 恢复无效时显式提示，允许用户选择按 percentage 近似跳转；近似恢复不立即回写为新进度，不静默宣称精确恢复。之后仅新的真实阅读动作可产生位置写入。

关闭顺序：冻结新操作 → 将已接收的真实位置/笔记事务刷入 A 的 IDB（失败留在页面显示可重试/导出）→ 取消搜索/开书请求 → 通知 R close、限时等待 → generation 失效、关闭端口、释放 iframe 与 blob URL → 清映射 → 释放 writer 锁。切账号更早使旧网络 generation 失效，但不能丢掉旧工作区已接收的本地修改。

`pagehide` 不保证异步完成，不能靠 unload 才写；真实动作短去抖并以事务回执更新“已保存本机”，云端确认单列。“关闭强制完成”须用户明确接受未保存风险，不把 frame 已销毁当成保存成功。

## 5. 工作区与本地数据

### 5.1 identity、凭据与表设计

- `local:<随机UUID>` 独立于 `account:<identityDigest>`；即使文件 hash 相同，也不隐式把本地书合并到账号。切账号不是迁移书/标注/pending。
- identity 输入是无歧义序列化的 `(规范HTTPS baseURL, folder, username)`；host/scheme 小写、去默认端口、根尾斜杠统一；路径和用户名大小写保留，拒绝 userinfo/query/hash。folder 分段校验，拒绝 `..`、编码斜杠/反斜杠与越界路径，不随意解码后合并不同账号；冻结规范化测试向量，identity 版本变化须显式迁移。
- 密码、Authorization、Key 只在 A 内存闭包中；刷新后重输。不进 URL、IDB、localStorage、SW、备份、日志、遥测或广播。用户名/根地址只作为用户明确保存的连接配置，日志默认脱敏。账号摘要是分区标识，不是加密或权限保护。
- 扫码连接时，手机用页面的一次性公钥加密账号，经中转送到 A，之后与手动填写走同一流程，密码同样只在内存里。私钥不可导出，随页面消失。
- 修改 URL/folder/username 或退出：立即取消旧请求、使 generation 失效；每次异步结果写入前核对不可变 workspace/generation，不从“当前账号”全局变量取目标。旧 pending 留旧分区，禁止后台自动迁移/发布到新账号。

建议一个 A-origin 数据库，所有用户数据表强制带 workspace；下表是拟定 schema，不是已存在的 Dexie 定义：

|表 / 主键|索引与字段|事务/invariant|
|---|---|---|
|workspaces / `id`|type、identityVersion、identityTuple、deviceUUID、schemaVersion|local 与 account 类型不可原地转换；device UUID 非密钥|
|mirrorRecords / `[ws,kind,id]`|`[ws,kind]`，record、snapshotRevision|只存完整远端快照及已确认自身发布；未知 kind 原样保留，不作为出站来源|
|localRecords / `[ws,kind,id]`|`[ws,kind]`，record、localRevision|本地有效编辑；与 mirror 通过 compare 得到可见视图，不能用旧远端覆盖当前修改|
|pending / `[ws,kind,id,versionId]`|`[ws,kind,id]`、`[ws,state]`；不可变 record、versionId、来源、创建时间|每次修改追加版本；payload 不原地改；同 key 可有多个未确认版本|
|syncHeads / `ws`|completeListing、segmentSet、snapshotRevision、lastSuccess、protocolVersion|只在完整读取并事务应用成功后前移；失败不更新为成功|
|segments / `[ws,digest]`|bytes、verified、protocolVersion；`[ws,verified]`|校验字节/格式/版本后才可进入集合；不可跨账号共享缓存|
|books / `[ws,hash]`|title/author/format、availability、policyRevision；`[ws,availability]`|账号行由公开投影产生；local 行仅在本地；hidden 状态未决不展示|
|annotations / `[ws,uuid]`|`[ws,book,type,cfi]`、updatedAt、deleted；tags 投影|复合索引非唯一，事务执行确定性去重；标注数值 ID 不进入此表|
|blobs / `[ws,bookHash,variant]`|Blob、size、validation、localDigest、accessedAt；variant=book/cover|书文件字节须匹配 bookHash；封面路径用 bookHash 但不是封面 digest，只做限额/MIME/安全图像解码，可计算本机 digest；两者均按 ws 隔离，R 不持久化|
|downloads / `[ws,bookHash,variant]`|attemptId、状态、长度/书文件期望 hash、错误；variant=book/cover|书与封面任务分离；失败临时数据不变 ready；支持整文件重试，不承诺任意服务器 Range|
|policy / `ws`|请求预算、retryAfter、backoff、DAV 能力报告|冷却跨刷新保留；能力报告不包含凭据，不能替代每次权限错误处理|
|settings / `[ws,key]`|排版/排序/非秘密配置；少量全局 UI 设置独立 namespace|账号变更不能顺带改变 cloud private；无凭据字段|
|readerMappings / 内存 Map|`[ws,book,session,generation,numericId] ↔ UUID`|刻意不持久化；close 清空；备份不导出会话 ID|

### 5.2 写入与并发不变量

1. 本地编辑同一短 IDB 事务读取 mirror/local/pending 的最新版本，时钟 `max(now, knownUpdatedAt+1)`，写 localRecords+投影+不可变 pending；事务成功前不显示“已保存”。local workspace 无云 pending。
2. 同步先在事务外完成网络与解析，再在有界 IDB 事务内重读当前行、用同一 compare 复比；镜像/可见投影/head 一起提交，禁止网络 await。v1 不分批切换 live 镜像；每段沿用现有 64MiB 协议上限，总快照内存/事务预算由 M0 实测冻结，超限保留旧 head 并阻断本轮，不丢记录。若实测需要 staging，先新增表/原子可见性设计回审，不能留无 schema 的临时实现。
3. 同步捕获出站版本集 S；新编辑 S' 可同时产生。确认后只删 **同一个主键/versionId 且载荷未变**、且在已验证云记录中被相同或更高版本覆盖的条目；事务内重读，绝不按 kind/id 批删或清空 pending。
4. 若新版本被更高远端版本击败，事务按 compare 更新本地并解释冲突；不能凭“PUT 返回 2xx”直接清掉所有版本。pending 只来自本机允许的编辑/明确去重墓碑，不来自 mirror 重序列化。
5. sync 锁为 `zenread:sync:<ws>`；writer 锁为 `zenread:writer:<ws>:<bookHash>`，后者覆盖进度和该书标注写入。持锁期间多次短事务，不把整段阅读包在 IDB 事务里。下载按 `(ws,bookHash,variant)` 去重，不持 writer 等待网络。
6. 新标签页若无 writer 锁，以只读打开并显示写者占用，不因 focus/resize 抢占。用户请求接管先让旧页刷盘、释放；没有应答不强抢，关闭旧标签后依赖浏览器释放锁。无 Web Locks 则所有工作区写入只读，不用 BroadcastChannel/时间戳选 leader。
7. BroadcastChannel 仅发 workspace+revision 的失效通知，不带书正文、笔记、凭据；接收方重读 IDB。账号 sync 锁不替代 per-book writer，也不阻塞同步 apply 与本地编辑的事务复比。
8. 同书/type/cfi 去重依 Android：updatedAt 大者，再 UUID 字典序大者；M2 在事务里给输家写墓碑+pending，再移除投影。M1 只投影不产生副作用。tags 独立记录，即使标注还未出现也先保留，不附着错误 ID。
9. `bookhidden` 必须来自完整可用快照后再列书/封面/下载；冷缓存不先展示再隐藏。私密不是加密，v1 不显示/下载其内容，也不提供假密码锁。原缓存后来被标隐藏时立即撤下并取消下载、关闭画布，排队清理该书/封面；离线无法获知新隐藏标记须在 UI 说明。
   此限制覆盖 A 的书架、笔记列表、搜索索引/结果、Markdown 和备份投影，而不只是卡片。完整日志 mirror 为兼容合并可能含私密书元数据/标注记录，不能声称本地从未获取任何私密 metadata；这些原始记录不进入用户可见投影或 R。公开策略未决时默认不纳入投影；标隐藏后同步撤掉所有相关索引/结果/导出候选，旧 pending 留分区但暂停该书发布，不能绕过隐藏门禁。
10. 任何损坏/较新版本/部分列表都不推进完整 head，不据此删除本地书或发布。没有书文件的 metadata 显示“云文件尚未就绪”，不是删除。未知 RSS/AI/article kind 保留但不解释、不上传、不下载扩展文件。

### 5.3 迁移、备份与清理

- IDB schema 与协议版本分离。升级先检测版本/活动标签；versionchange 通知旧标签停写并关闭连接。旧应用遇到更高 schema 必须只读或拒绝打开，绝不删库“修复”。迁移事务失败保留旧库，提供诊断/重试。
- `navigator.storage.persist()` 与 `estimate()` 结果如实显示；持久化被拒提示可能回收。M1 自带 quota/事务失败时的未保存文本复制、简单文本下载和明确错误，不依赖 M2 的 Markdown 或版本化备份；request 成功不等于可靠落盘。
- M2 本机备份是用户显式下载的版本化工作区公开子集：local 导入数据、账号已确认公开书的记录/关联 pending、可选书文件和校验清单；默认排除 private/策略未决书、其标注/标签、未知扩展和原始完整 mirror，不包含凭据/密码/会话映射。清单显示排除范围及未同步条数，不宣称原始整库无损备份；保留源数据不因导出被删。文件仍含个人笔记、不是加密保险箱。v1 不提供原始整库导出；未来若增加，必须风险警告并由用户显式选择，不能藏在默认“备份”里。Markdown 也不是数据库恢复包。
- 恢复先检查 schema、大小/hash、kind、workspace 归属，在新隔离工作区预览；不把恢复的旧 pending 自动上云，用户确认原账号后再按冲突规则处理。浏览器清库/淘汰无法由 SW 神奇恢复，未同步内容需备份。
- “锁定连接/退出”只清内存凭据及任务；“移除账号缓存”另需确认，列出未同步条数并先导出/明确放弃。按 ws 删除记录、Blob、封面和下载，不影响其他账号/local；不删除远端，不默认清所有 origin 存储。

## 6. 同步与 DAV 失败恢复

### 6.1 浏览器传输契约

- 只支持 HTTPS Basic，显式 Authorization，`credentials:'omit'`，`redirect:'error'`；不自动降级 HTTP/Digest，不沿跨源重定向转发凭据。Digest-only 明确不支持，后续仅评估成熟实现，不自行发明密码学。
- 连接默认只读：GET manifest、PROPFIND 需要的目录；404 显示“尚无 Zen Read 数据，请先在 Android 同步”，不后台建库/探针。写能力测试必须 UI 单独授权并告知会写文件。
- 授权写探针仅在明确测试目录执行 create/MKCOL→PUT→GET 校验→可选 MOVE→DELETE 清理；显示每步结果与残留路径，清理失败不能假报成功。不碰正式日志/书籍；本轮不执行此探针。
- 部署说明必须列 OPTIONS 预检及实际所需方法：PROPFIND、GET、HEAD、MKCOL、PUT、MOVE；仅探针/后续授权场景 DELETE。headers：Authorization、Content-Type、Depth、Destination、Overwrite；需要读取时 expose ETag、Last-Modified、Link、Retry-After。`Allow`/服务说明不等于浏览器实测可用。
- Fetch 跨源 302 不能照搬 Node manual 读取 Location 的假设；redirect:error 报错时请用户提供最终 HTTPS 根并检查服务配置，不试 `no-cors`、禁安全或公共代理。HTTPS 页面到 HTTP 私网的 mixed-content 不承诺支持。
- 401/403 可诊断认证/权限；TypeError 也可能 DNS/TLS/网络/重定向，不能全称 CORS。提供脱敏端点、阶段、HTTP 状态（可见时）、建议用户检查项；不记录 Authorization/密码/书正文。
- 请求按账号限并发与预算，429/503 尊重可读 Retry-After，否则指数退避+jitter；刷新不绕过 policy。坚果云等服务约束沿现有策略核对，不以测试探针消耗无限预算。
- PUT 临时名→MOVE 保持现有写入安全语义；失败/未知结果不自动改成直接 PUT。仅明确确认服务不支持 MOVE 后，按已审阅兼容策略使用直接 PUT，告知非原子风险并验证最终字节；不能把网络异常视为“不支持”。

### 6.2 同步状态机与提交点

`noCredentials/offline → idle → lockWaiting → checkingManifest → listing → downloadingSegments → validating → merging → applying → publishing → confirming → pruning → idle`；可转 `backoff / authRequired / incompatible / failed / cancelled`。

1. 固定 `(ws,generation,credentials)` 快照，获取账号 sync 锁；无凭据仍能读缓存、合法本地写入入 pending，但不发请求。
2. 先检查 manifest 格式和版本；每个 segment 也独立校验版本。任一较新版本 fail closed，拒写并保留 pending，不能只查 manifest。
3. 读取完整目录，遵循受支持的分页/Link，识别部分列表/无法完成分页并阻断发布；分段 404 可能被 Android 压缩，有限次数重列，不把缺少的分段当空集成功。
4. 字节 hash、格式、大小、版本验证后缓存；默认坏 hash（无论多旧）、不可解析分段或无效核心记录均阻断本轮发布，保留旧快照并显示文件诊断。不修远端、不沿 CLI 年龄宽容路径继续写。
5. 下载/解析在事务外；合并遵守 normalized/canonical 与确定性 compare：标注墓碑优先，其余时钟→同钟墓碑→等内容→device→canonical。进度不是取最大 fraction。
6. 在事务中复比当前编辑、应用投影、记录完整 snapshot。M1 仅进度可写；M2 增标注/笔记/书签与确定性去重墓碑；mirror 中任何其他 kind 均不成为发布候选。
7. 捕获允许的 pending 版本，编码为内容寻址分段并发布；确认远端最终字节/hash与内容包含提交版本后，在事务中将其纳入 mirror 并按版本 prune。比 CLI 仅 stat 更严格的确认开销计入请求预算。
8. PUT/MOVE 成功但本机确认前断线：pending 保留，下次完整读取识别已存在版本，安全 prune 或重试相同内容。不依赖“上次按钮点过”判定成功。
9. 下载书/封面是独立可取消任务，只处理当前公开书；书文件验证字节 SHA-256=bookHash 后落盘 ready。远端 `covers/<bookHash>` 没有可信封面 digest，不能按 bookHash 校验封面；仅限额、MIME/安全图像解码并可算本机 digest 供缓存完整性检查，不宣称端到端封面 hash 验证。Android 日志领先文件时可重试，不写墓碑、不用占位书冒充成功。
10. 不压缩、不清理远端分段，不修改云端书/标签/private。公开 v1 不包含本地上传，故不存在隐式“先发布 metadata 再补文件”的新写路径。

|失败/中断|必须保留的状态|恢复及用户可见结果|
|---|---|---|
|401/403、凭据刷新|本地数据、pending、旧完整镜像|停止账号网络，重输/检查权限；不反复自动试密码|
|网络/预检/TLS/重定向不明|旧完整镜像、失败阶段|可读缓存；诊断不越权探测，不断言唯一原因|
|目录不完整、坏 hash、较新 segment|旧 head、全部 pending|阻断发布；展示分段/版本，不改远端；用户处理后重试|
|分段 404、远端并发压缩|已校验缓存与旧 head|有限重列；仍不稳定则失败，不以部分结果发布|
|发布未知结果/确认后崩溃|未确认不可变版本|重读云端后精确 prune，S' 不被删；最多幂等重复|
|apply 时本地又编辑|事务中最新 local/pending|重新 compare，保留赢家；不让旧请求覆盖新行|
|文件缺失/校验错/下载中断|metadata、非 ready 状态|“文件尚未就绪/校验失败”；重试，不当作删除|
|quota/IDB 事务失败|上次已提交版本、内存未保存文本|醒目标记未保存，提供复制/导出；不更新成功时间|
|账号切换/旧请求晚到|旧账号队列与新账号隔离|abort + generation 拒绝旧结果；不污染新账号|
|无 Web Locks/写者被占用|所有已存数据|只读提示；不自选 leader、不因 resize 写进度|

## 7. 双源离线、更新与部署

- A 的 SW 不能替 R 缓存导航/资源。A、R 各有静态资源 SW，构建 ID/协议版本配对；R 没有用户 IDB/文件缓存。A 保存书字节，再以 File 给 R。
- 首次在线准备时分别验证 A/R SW 激活、资源完整、版本握手，再显示“此书可离线”。iframe 内 SW/存储可能受浏览器策略限制，必要时用户显式顶层打开 R 完成一次初始化，再回 A 验证；不跳过安全边界。
- M0 必须在实际目标浏览器测试首次安装、关闭全部标签后断网重开 A、R 画布启动、File 渲染、恢复 CFI；只测试“已开着的页断网”不够。若失败，阻断离线承诺并回设计审阅，不能静默改同源。
- SW 只缓存版本化静态资源，明确排除 DAV、Authorization 请求及用户 Blob；不能用全站 cache-first 吞掉认证响应。静态资源完整性通过构建清单/一致版本检查，不缓存失败页冒充引擎。
- 不无条件 skipWaiting/clients.claim。升级提示先将所有活动写者刷盘、确认无未持久化输入，协调两源新版本 ready 后由用户重载；不一致时拒绝开书，旧版本可继续完成已打开会话，不能新旧协议混跑。
- 产物建议为 `web/dist/app/` 与 `web/dist/reader/`，部署配置显式固定双方 origin/CSP、HTTPS、SW scope 与版本；website 继续原静态落地页。无服务端账号或秘密注入前端包。
- 上线需用户授权并外部执行；本轮不改 DNS/生产、不启服务、不提交。静态回退须成对回退 A/R，保留兼容旧包；IDB 已升版时旧包不得写，回退只能兼容读取/从已验证备份恢复，绝不自动清库。
- 不对缓存寿命、持久化许可或隐私浏览承诺永久可靠；状态应显示是否离线就绪、持久存储是否获准、估算用量和最近真正云确认时间。

## 8. 界面、布局与交互

### 8.1 路由与布局

路由提案：`/library/local`、`/library/account/:workspaceId`、`/read/:workspaceId/:hash`、`/notes/:workspaceId`、`/settings/connection`、`/settings/storage`。URL 只含不透明 ID，不含凭据/笔记/远端路径。找不到工作区不自动切到别的账号。

书架 ≥1200px 可保留216px导航；阅读页默认收起书架导航，左右栏是否展开按实际可用宽度 W 决定（扣导航、外边距后）：仅当 W≥640+280+320+2×24=1288px 才允许双栏同时展开，否则目录/笔记互斥；单侧栏也会让正文不足640px时改为覆盖式抽屉，不挤出横向溢出。下图是足够宽时的示意，不表示1200px必须全展开；800–1199px 通常单侧/抽屉，<800px单列，浮层不盖选区菜单，窄屏正文允许小于桌面建议宽度：
```text
书架  ┌──────────────┬─────────────────────────────────────┐
      │ local / 账号 │ 搜索     导入EPUB      同步/保存状态 │
      │ 书架 / 笔记  ├─────────────────────────────────────┤
      │ 设置 / 存储  │ 继续阅读    书封网格或列表           │
      └──────────────┴─────────────────────────────────────┘
阅读  ┌────────────────────────────────────────────────────┐
      │ 返回书架  书名      目录  搜索  排版  本机/云状态 │
      ├─────────┬────────────────────────────┬─────────────┤
      │目录/搜索│   R：中性纸色/深色阅读画布 │笔记/标注    │
      │ 280px   │   内容宽约 640–840px        │ 320px       │
      ├─────────┴────────────────────────────┴─────────────┤
      │ 章节 / 进度（页码仅本机展示）                      │
      └────────────────────────────────────────────────────┘
窄屏  顶栏 → 单列 R → 小型进度；目录/笔记用互斥抽屉，关闭回到触发按钮
```

### 8.2 基本视觉 token 建议（不是已实现 UI）

|领域|建议|
|---|---|
|品牌|沿 `website/styles.css:1-2`：primary `#65558f`、surface `#fdf7ff`、ink `#1d1b20`、outline `#cac4cf`；低饱和 VioletLight，不用高饱和渐变|
|阅读面|纸色建议 `#faf8f2`、字色 `#292722`；深色 `#1c1b1f` / `#e6e1e5`；须实测对比度和选区可辨性，不让品牌紫铺满正文|
|间距/边框|4/8/12/16/24/32/48px，1px 细边框，卡片圆角 12px、控件 8px；留白优先，弱阴影只用于浮层|
|尺寸|顶栏 56px、左导航 216px、目录 280px、笔记 320px；按钮/点击目标至少 44×44px；窄屏边距16px、桌面24–32px|
|排版|壳系统无衬线：正文14–16px/1.5，次要12–13px，标题20/24/28px；读书默认20px/1.7，可调字号16–32px/行高1.3–2.1；内容宽与分栏交给引擎验证|
|动效/焦点|短过渡120–180ms；尊重 reduced-motion；focus-visible 清楚且不只靠颜色；200%缩放与高对比度单独验收|

### 8.3 用户状态与输入

- 空书架提供“导入本地 EPUB/配置 WebDAV”两条明确入口；连接存在但无数据时提示先用 Android 同步；无缓存且离线不显示可下载按钮成功态。
- 卡片区分“仅云端”“下载中”“已缓存”“文件尚未就绪”“格式暂不支持”；私密不展示；不支持格式不能点开后才假报损坏。已有缓存离线状态与最近完整云快照时间同时显示。
- 保存条分开显示“未保存/保存中/已保存本机/待同步 N 条/云端已确认/只读被占用/同步失败”，云确认时间只由确认事务更新；在线不等于已同步。
- 读书键盘：左右/上下或 PageUp/PageDown 按阅读模式翻页；Ctrl/Cmd+F 聚焦书内搜索；Esc 依次关闭菜单/抽屉并归还焦点。不在文本框、笔记编辑、输入法组合或选区操作时劫持按键；桥接拒绝重复翻页。
- 书内与壳焦点通过明确“返回工具栏/进入阅读区”控制；弹窗 trap focus，关闭回到触发点；iframe title、按钮名称、aria-live 的保存/错误信息可读，不每次翻页轰炸屏幕阅读器。
- 笔记编辑有未保存标记、离开阻止/确认；M1 禁用写入口并说明 Alpha 限制。Markdown 导出由用户点击下载，含书名、引文、笔记、CFI/章节和可读标签；转义不可信内容，不包含凭据或 reader numericId，不声称可无损恢复数据库。

## 9. 验收矩阵、性能目标与开放决策

### 9.1 业务可执行验收（结果见计划 §14.3 和 §15.3）

|ID / 阶段|操作/故障注入|可观测通过条件|
|---|---|---|
|A01 / M0|合法合成 EPUB 保留文件名，打开/目录/搜索/样式/关闭；Android 旧 URL/standby 回归|R 正确解析 EPUB，点 CFI 恢复；旧入口未破坏；interop `moby` 不当渲染样本|
|A02 / M0|书内脚本、SVG、外图/CSS/字体、恶意消息、伪 origin/source|凭据/IDB 不可达、外网请求被阻断；消息拒绝；可见错误为文本|
|A03 / M0|双源首次准备后关页断网重开；拒绝 iframe SW/持久化|支持组合 A/R 均离线启动；不支持组合准确阻断离线声明，无同源降级|
|A04 / M0|受控 DAV 预检、Basic、302、Digest-only、401/403/TypeError|按可见证据分类；不转发密钥、不自动写探针；真实目标另需用户授权|
|A05 / M1|同文件导入 local，再配置两个 URL/folder/username 不同账号；切换时延迟旧响应|书/封面/pending/映射不跨分区；无隐式上传；旧响应不能改新账号|
|A06 / M1|缺 bookhidden、部分列表、较新 manifest/segment、旧坏 hash；隐藏书有标注/缓存|书架/笔记/搜索均不泄露私密；不发布、不覆盖旧完整 head；显示诊断，原始 mirror 与投影区分|
|A07 / M1|翻页→离线→刷新重输凭据→重联；回退阅读、重排/resize|本机位置可恢复；回退可胜旧进度；重排不新增 pending；不取最大百分比|
|A08 / M1|捕获 S 后再编辑 S'，发布确认/崩溃/重试；apply 期间编辑|只删被覆盖的确切版本；S' 保留；最新修改不丢，未知 kind 不重发|
|A09 / M1|两标签开同书、另一书、无 Locks、写者关闭、BroadcastChannel 丢消息|同书一写者另一只读；另书可独立写；无 Locks 全只读；不因 focus/resize 抢锁|
|A10 / M1|Android 先发 metadata 后文件；中断/坏 hash/配额满|不判删除、不显示占位成功；ready 仅在校验且落盘后；配额失败显示未保存|
|A11 / M2|双端同范围不同 UUID、删除后离线编辑、标签先到、旧 numericId 回调|按 Android 去重并发墓碑；删除不复活；UUID 出站；旧 ID 拒绝；标签不串行|
|A12 / M2|建/改笔记/书签→Android→Web，HTML笔记及私密记录，Markdown/备份导出|内容/墓碑互通；导出不执行HTML且排除private/未决记录；清单说明非整库，标签只读，无额外云写|
|A13 / M2|SW 新旧不配对、IDB 高版本、迁移失败、写入中升级/退出清缓存|拒绝不兼容写；不清库、不吞未保存输入；只删除确认的 ws；回退受 schema 限制|
|A14 / M2|桌面/窄屏、键盘、200%缩放、屏幕阅读器、关闭重开|无焦点陷阱、误翻页或遮挡；保存/离线状态与事务及网络证据一致|

跨端验收用受控测试账号与合成书，用户样本/真实账号仅在获当时授权后最小使用。协议向量、浏览器行为、Android 真机三类证据分开记，不用一个绿勾替代另一类。

性能只设目标，不报告实测：选定普通桌面及合法 10 MiB EPUB，缓存冷开到可读目标≤3秒、暖开≤1秒；翻页输入响应目标≤100ms；本机保存反馈目标≤500ms；千本书架使用分页/虚拟列表不整库解码封面。M0 记录设备、浏览器、书大小、章节复杂度、p50/p95、内存及失败率后再调整；不得牺牲事务/隔离换数字。

### 9.2 决策负责人和停止门禁

|待确认/待实测|owner|通过/停止门禁|
|---|---|---|
|公开 v1 固定范围、是否接受标签只读/无上传|用户|批准后才进入实现；新增上传须独立设计文件/metadata 中断恢复，不偷塞 M2|
|Vite/React/TS/Dexie、双 origin、许可证清单|用户作范围决策；集成者作技术审阅|M0 前冻结接口与依赖；不同意见回设计，不默认为已批准|
|目标桌面浏览器、Firefox legacy 处理、引擎 File 入口兼容|集成者记录；用户确认支持矩阵|M0 真实浏览器通过，不能以 UA/Node fixture 替代|
|双源 SW、顶层初始化、CSP/章节资源、离线冷启动|集成者与安全审阅者|任一隔离/离线核心失败则阻断相关发布并回审，不同源降级|
|实际 DAV 的 CORS/写权限/最终 URL/MOVE 行为|用户授权目标；集成者执行最小测试|无授权不访问；不支持直连则明确不支持该配置，不建公开代理|
|正式域名/证书/静态托管与外部部署权限|用户|仅给部署清单；未经授权不上线；两源产物成对回退|
|容量限额、备份恢复、性能预算与可访问性|集成者提出证据；用户确认取舍|M1/M2 对应验收通过后才能声明支持，不把目标写成实测|

参考资料（说明平台约束，不代表本项目已实测）：[Storage quotas/eviction](https://developer.mozilla.org/en-US/docs/Web/API/Storage_API/Storage_quotas_and_eviction_criteria)、[CORS](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/CORS)、[Web Locks](https://developer.mozilla.org/en-US/docs/Web/API/Web_Locks_API)、[双源各自 Service Worker](https://developer.mozilla.org/en-US/docs/Web/API/Service_Worker_API/Using_Service_Workers)、[postMessage origin/source/targetOrigin](https://developer.mozilla.org/en-US/docs/Web/API/Window/postMessage)。

外层/内层 sandbox 的平台约束另参见 [MDN iframe](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Elements/iframe)，其能力仍须在目标浏览器及实际双源配置下验证。
