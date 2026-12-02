# zenread

Zen Read 的命令行版：通过 WebDAV 同步书架和阅读进度，在终端里看书，进度和手机互通。

A command-line companion to the [Zen Read](https://github.com/Waverly-W/zen-read) Android app: it syncs your library and reading progress over WebDAV and lets you read in the terminal, picking up where your phone left off.

## 安装

需要 Node.js 22.22 / 24.15 或更新版本。

```bash
npm install -g zenread
```

## 用法

先在 App 的「设置 → 同步」里用 WebDAV 同步一次，再在电脑上登录同一个地址：

```bash
zenread login https://dav.jianguoyun.com/dav/ -u you@example.com
```

登录时会测试连接，然后立即同步一次。之后需要同步时运行：

```bash
zenread sync
```

查看书架：

```bash
zenread ls
```

```
上次同步：2026/12/2 14:54:50

#  书名                    作者               格式  进度
1  The Left Hand of Dark…  Ursula K. Le Guin  EPUB   25%  已下载
2  三体                    刘慈欣             EPUB     —  已下载

另有 1 本 PDF / 漫画，只能在 App 中阅读。
```

| 命令 | 说明 |
|---|---|
| `zenread login [URL] [-u 用户名]` | 连接 WebDAV。加 `--no-sync` 只登录、不同步 |
| `zenread sync` | 同步书架和阅读进度，下载还没下载的书。加 `--no-books` 只同步记录 |
| `zenread ls` | 列出书架，最近读过的排在前面。加 `--json` 输出 JSON |
| `zenread read [书]` | 在终端里阅读，见下文 |
| `zenread config [项 值]` | 查看或修改阅读设置，见下文 |
| `zenread logout` | 删除保存的账号。加 `--purge` 同时删除下载的书和缓存 |

`sync`、`ls` 和 `read` 默认不包括私密书籍，加 `--private` 才会包括。

## 在终端里阅读

```bash
zenread read          # 打开最近读的书
zenread read 2        # ls 里的第 2 本
zenread read 三体     # 按书名或作者查找
zenread read ~/书/某书.epub   # 直接打开本地文件（不在书架上时不同步进度）
```

打开前会先同步一次，从手机上读到的位置继续；书还没下载时自动下载。退出时保存位置并同步，App 下次同步就会跳到这里。没有网络时加 `--offline`，位置先存在本机，下次 `zenread sync` 时上传。

| 按键 | 作用 |
|---|---|
| 空格、PgDn、→、`l`、`n` | 下一页 |
| PgUp、←、`h`、`p`、`b` | 上一页 |
| ↓、`j`、回车 / ↑、`k` | 下移 / 上移一行 |
| `]` / `[` | 下一章 / 本章开头（已在开头时到上一章） |
| `t` | 目录，回车跳转 |
| `+` / `-` | 每页多一行 / 少一行，会记住 |
| `?` | 帮助 |
| `q`、Esc、Ctrl-C | 退出（伪装模式下 `q` 和 Esc 是隐藏，见下文） |

### 每页行数和行宽

默认每页占满终端（终端高度减去标题和进度两行），每行最多 80 列。可以固定下来：

```bash
zenread config lines 25     # 每页 25 行
zenread config width 60     # 每行最多 60 列
zenread config lines auto   # 恢复为占满终端
zenread config              # 查看当前设置
```

`lines` 可以是 1–500，`width` 可以是 20–400。终端放不下时按终端大小显示，页脚会提示。阅读时按 `+` / `-` 调整的行数也会保存到这里。只想这一次用别的行数，加 `--lines`：

```bash
zenread read --lines 15
```

中文段落首行缩进两个汉字，标点不出现在行首；图片显示为「[图片]」和替代文字。

### 伪装模式

```bash
zenread read --disguise       # 这一次伪装
zenread config disguise on    # 以后每次都伪装（off 关闭）
```

整个终端看上去是一段普通的命令行会话：`git status`、`npm test`、`tail` 日志、`kubectl get pods` 之类的命令和输出，书的内容是其中一条 `sed -n '41,60p' docs/notes.md` 命令的输出。没有书名和标题栏，进度显示在最后一行提示符的右边，像电量和时钟（`45% 14:03`）。

| 按键 | 作用 |
|---|---|
| `q`、Esc | 隐藏书的内容：换成另一段命令输出，屏幕上只剩命令。再按一次显示 |
| Ctrl-C、Ctrl-D | 退出并保存进度 |

隐藏时其他按键都不起作用，不会翻页。翻页等按键与普通模式相同。提示符里的用户名、主机名和目录取自你自己的环境。

伪装模式下每页默认只占屏幕的三分之二左右，上方留给假的命令输出；用 `zenread config lines` 或 `+` / `-` 设置行数后按设置显示。退出时不打印阅读进度，进度照常保存和同步。

## 支持的格式

EPUB、MOBI、AZW3 和 FB2。在 App 里导入的 TXT 会转换成 EPUB，所以也支持。PDF 和漫画（CBZ 等）只能在 App 中阅读，`ls` 不列出这些书，`sync` 不下载，`read` 也打不开。

App 只有打开了「设置 → 同步 → 书籍文件」才会上传书籍文件。没有上传的书会出现在书架上，但 `sync` 下载不到，同步结束时会提示。

## 文件和密码

| 内容 | 位置 |
|---|---|
| 账号（含密码）、阅读设置 | `~/.config/zenread/config.json`，权限 0600（只有你能读） |
| 下载的书、同步缓存 | `~/.local/share/zenread/` |

设置了 `XDG_CONFIG_HOME` / `XDG_DATA_HOME` 时使用对应目录；Windows 上都在 `%APPDATA%\zenread`。设置 `ZENREAD_HOME` 可以把所有文件放进同一个目录。

不想把密码存进文件时，用环境变量提供：

```bash
export ZENREAD_PASSWORD='…'
zenread login https://dav.example.com/dav/ -u me
```

用环境变量登录时，密码不会写进配置文件，之后每次同步都需要这个环境变量。

## 和 App 一起使用是否安全

- 命令行版只上传它自己产生的记录（目前只有阅读进度），不改动、不重新上传 App 写入的书籍、标注和分组，也不删除云端的任何文件。云端记录的压缩由 App 负责。
- 遇到更新版本 App 写入的云端数据时，命令行版拒绝写入并提示升级。
- 坚果云按账号限制请求次数。命令行版和 App 一样，在本机最多使用 480 次 / 30 分钟。服务器要求放慢时，会暂停到服务器给出的时间之后。
- 合并按记录的修改时间进行，后修改的胜出，所以电脑的系统时间需要准确。

同步格式见 [ARCHITECTURE.md §5](../ARCHITECTURE.md#5-数据与同步)。

## 开发

```bash
cd cli
npm install
npm test
node bin/zenread.js --help
```

测试使用 `test/fake-webdav.js` 中的内存 WebDAV 服务器，不需要网络。`test/fixtures/interop/` 是 App 同步引擎实际写出的云端文件，加上命令行版在其上写的一个进度分段；App 和命令行版两边的测试都会读取它，用来保证两边格式一致。

## 许可

GPL-3.0-or-later，与 Zen Read 相同。
