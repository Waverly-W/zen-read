# Zen Read 网页版

在桌面浏览器里读手机书架上的 EPUB，读到的位置和手机互通。设计见 [`docs/web-client.md`](../docs/web-client.md)，进度见 [`docs/plans/2026-12-20-web-client.md`](../docs/plans/2026-12-20-web-client.md)。

## 现在能做什么

- 导入本地 EPUB。书只留在这个浏览器里，不上传。
- 用手机应用扫码，或手动填写账号，连接 WebDAV。
- 看到 Android 应用同步的书架，按需下载 EPUB，阅读位置写回云端。
- 高亮、下划线、写笔记、加书签，和手机双向同步。标签只能看。
- 把一本书或全部笔记导出为 Markdown。
- 把书库下载成备份文件；打开备份时是单独的只读书库，确认后才合并。
- 目录、书内搜索、排版、键盘翻页；已下载的书断网可读。窗口够宽时，目录和笔记可以同时开着。

还不能：写标签、上传书、整理云端书架、打开 PDF 和漫画。私密书不显示。

浏览器：在 Chrome、Firefox 和 Edge 上测试；手机上只在 Android 模拟器的 Chrome 里试过。Safari 没有测过。

## 连接 WebDAV

先在 Android 应用里用同一个地址同步过一次。网页只能访问明确允许它的服务器，所以要在 WebDAV 服务或它前面的反向代理上加这些响应头，并让 `OPTIONS` 请求不需要密码就返回 204：

```
Access-Control-Allow-Origin: https://zenread.magcraft.cn
Access-Control-Allow-Methods: GET, PUT, MOVE, PROPFIND, OPTIONS
Access-Control-Allow-Headers: Authorization, Content-Type, Depth, Destination, Overwrite
Access-Control-Expose-Headers: Link, Retry-After, WWW-Authenticate
```

- 服务器必须是 HTTPS，并支持 Basic 登录；只支持 Digest 的服务器连不上。
- 公共网盘大多不能自己加响应头，加不了就只能继续用 Android 应用同步。
- 密码只留在当前标签页的内存里，刷新后要重输或重新扫码。

### 扫码连接

在应用的「设置 → 同步」里点「扫码连接网页版」，扫连接页上的二维码。应用会先检查上面这些条件，不满足就说明原因，不发送密码。

- 二维码里只有会话号和这个页面的一次性公钥。手机用它加密账号，经 `deploy/pair/relay.py` 转给页面，页面收到后走和手动填写相同的连接流程。
- 中转只在内存里存密文，两分钟过期，取一次就删，解不开内容。
- 加密防不住骗人扫码：扫了别人的二维码并确认，密码就会发给那个人。所以手机上要先看确认页，再验证锁屏。
- 消息格式见 `src/pairing/message.ts`，Android 端是 `data/sync` 的 `PairingMessage.kt`，两边用 `test/fixtures/pairing/v1.json` 对照。

## 备份

在「设置」里下载。备份包含书架、阅读位置、标注和笔记，可以选择带上书的文件。私密的书、用户名和密码不会放进去。文件没有加密，请自己保管好。

- 合并到本机书库：全部内容都会合并，同一处两边都有时保留较新的。
- 合并到 WebDAV 账号：只补上制作备份时还没同步的修改，其余内容云端已经有了。要先连接原来的账号。

## 开发

需要 Node.js 22.22 / 24.15 或更新版本。试扫码连接还要在 `web/` 里另开一个终端运行 `python3 deploy/pair/relay.py --port 4176 --origin http://localhost:4173`；调试版应用填 `http://localhost:4175/…` 这样的地址时，会和本机的网页版配对（先用 `adb reverse` 转发 4173 和 4175）。应用和阅读画布是两个独立的源，本地是 `http://localhost:4173/app/` 和 `http://localhost:4174`；书的内容只在画布里渲染，碰不到账号和书库。

```bash
npm ci --ignore-scripts
npm run typecheck
npm run test:unit
npm run build -- --mode development
npm run serve
```

`src/domain` 是界面用的数据合同和阅读流程，`src/storage` 是浏览器数据库，`src/sync` 是 WebDAV 同步，`app/src` 是界面，`reader-host` 是画布。合并和校验规则与命令行版共用 `packages/sync-core`，阅读引擎与 Android 共用 `reader/engine`。

### 浏览器测试

先做一次开发构建，测试会自己启动 4173–4176 四个端口（4176 是扫码中转，需要 Python 3.11 或更新版本）：

```bash
npm run test:browser -- --project=chrome --project=firefox --workers=2
# 加测 Edge：--project=edge。没有安装、只是解压出来的 Edge，用 ZEN_READ_EDGE 指向它的 msedge 文件
```

- Chrome 用系统安装的版本；Firefox 用 Playwright 下载的，位置由 `PLAYWRIGHT_BROWSERS_PATH` 指定。
- WebDAV 是 `test/fixtures/dav/library.mjs` 里的模拟服务器，不访问真实账号。
- `test/fixtures/interop` 是网页写出的同步分段，Android 的 `WebInteropTest` 读同一份。有意改动写出的格式后，用 `ZENREAD_UPDATE_FIXTURES=1 npm run test:unit` 更新，再跑 `./gradlew :data:sync:testDebugUnitTest`。
- 开发构建另带 `/app/m0.html` 试验页，供底层隔离测试使用；正式构建不含它。

## 发布

`deploy/publish.sh` 构建并发布到 https://zenread.magcraft.cn/app/ ，两个源一起切换。旧版本留在服务器的 `/var/www/zenread-web/releases`，把 `current` 指回去即可回退。步骤见 [`docs/releasing.md`](../docs/releasing.md#网页版)。
