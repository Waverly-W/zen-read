// User-facing text. Chinese when the locale says so (LC_ALL / LC_MESSAGES / LANG), else English.

const zh = {
    locale: 'zh-CN',
    usage: `用法：zenread <命令> [选项]

命令：
  login [URL]        连接 WebDAV（和 App 里「设置 → 同步」填同一个地址）
  sync               同步书架和阅读进度，并下载 EPUB / MOBI / FB2 书籍
  ls                 列出书架
  read [书]          在终端里读书：书架序号、书名的一部分或文件路径；不写就打开最近读的
  config [项 值]     查看或修改阅读设置：lines（每页行数）、width（每行宽度），值可以是 auto；
                     disguise（伪装成命令行输出），值为 on 或 off
  logout             删除保存的账号

选项：
  -u, --user <名字>  WebDAV 用户名（login）
  --no-sync          登录后不立即同步（login）
  --no-books         只同步记录，不下载书籍（sync）
  --private          包括私密书籍（sync、ls、read）
  --lines <行数>     这次阅读每页显示多少行（read）
  --offline          阅读前后不同步（read）
  --disguise         这次阅读伪装成命令行输出，q 隐藏 / 显示，Ctrl-C 退出（read）
  --json             以 JSON 输出（ls）
  --purge            同时删除下载的书和本地缓存（logout）
  -h, --help         显示帮助
  -v, --version      显示版本

密码也可以用环境变量 ZENREAD_PASSWORD 提供。`,
    unknownCommand: c => `未知命令：${c}。运行 zenread --help 查看用法。`,
    notLoggedIn: '还没有登录。先运行 zenread login <WebDAV 地址>。',
    promptUrl: 'WebDAV 地址：',
    promptUser: '用户名：',
    promptPassword: '密码：',
    passwordRequired: '需要密码：在终端里运行，或设置环境变量 ZENREAD_PASSWORD。',
    connecting: label => `正在连接 ${label}…`,
    loggedIn: label => `已登录 ${label}。`,
    cloudHasData: '云端已有 Zen Read 数据。',
    cloudNoData: '云端还没有 Zen Read 数据。先在 App 的「设置 → 同步」里同步一次，再运行 zenread sync。',
    passwordSaved: file => `账号已保存到 ${file}（仅本人可读）。`,
    loggedOut: '已删除保存的账号。',
    purged: '已删除下载的书和本地缓存。',
    phase: {
        connecting: '连接中…',
        reading: (d, t) => (t ? `读取云端记录 ${d}/${t}…` : '读取云端记录…'),
        publishing: '上传阅读进度…',
        books: (d, t) => `下载书籍 ${d + 1}/${t}…`,
    },
    syncDone: r => `同步完成：云端 ${r.records} 条记录，上传 ${r.pushed} 条，下载 ${r.downloaded.length} 本书。`,
    syncCloudEmpty: '云端还没有 Zen Read 数据，没有可同步的内容。先在 App 里同步一次。',
    missingBooks: n => `${n} 本书的文件还不在云端：在 App 的「设置 → 同步」里打开「书籍文件」后同步。`,
    failedBook: (title, message) => `跳过《${title}》：${message}`,
    lastSync: time => `上次同步：${time}`,
    neverSynced: '还没有同步过。运行 zenread sync。',
    emptyShelf: '书架是空的。',
    columns: { index: '#', title: '书名', author: '作者', format: '格式', progress: '进度', state: '' },
    downloaded: '已下载',
    cloudOnly: '云端',
    unsupportedHidden: n => `另有 ${n} 本 PDF / 漫画，只能在 App 中阅读。`,
    privateHidden: n => `${n} 本私密书籍未显示（加 --private 显示）。`,
    read: {
        needTerminal: 'zenread read 需要在终端里运行。',
        noBooks: '书架上没有可以在终端里读的书。先运行 zenread sync。',
        notFound: q => `书架上没有找到「${q}」。运行 zenread ls 查看书架。`,
        ambiguous: q => `「${q}」匹配到多本书，请写得更具体，或者用序号：`,
        downloading: title => `正在下载《${title}》…`,
        notDownloaded: title => `《${title}》还没有下载。先运行 zenread sync，或去掉 --offline 再试。`,
        missingInCloud: title => `《${title}》的文件不在云端：在 App 的「设置 → 同步」里打开「书籍文件」后同步。`,
        unsupported: '这个文件不能在终端里读：只支持 EPUB、MOBI、AZW3 和 FB2。',
        syncing: '正在同步阅读进度…',
        syncFailed: m => `同步失败，使用本机的进度：${m}`,
        opening: title => `正在打开《${title}》…`,
        synced: p => `阅读进度 ${p} 已同步。`,
        savedLocally: p => `阅读进度 ${p} 已保存在本机，下次 zenread sync 时上传。`,
        localOnly: '这本书不在书架上，阅读进度不会保存。',
    },
    reader: {
        imageLabel: '图片',
        footer: ({ percent, page, pages }) => `${percent}   本章 ${page}/${pages} 页   ? 帮助`,
        tooFewRows: n => `（终端只能显示 ${n} 行）`,
        edge: '已经到头了。',
        noToc: '这本书没有目录。',
        linesSet: n => `每页 ${n} 行`,
        linesAuto: n => `每页行数：跟随终端（${n} 行）`,
        helpTitle: '按键',
        help: [
            '空格  →  l  PgDn      下一页',
            'b  ←  h  PgUp         上一页',
            'j  ↓  回车 / k  ↑      下一行 / 上一行',
            ']  /  [               下一章 / 本章开头、上一章',
            't                     目录',
            '+  /  -               每页多一行 / 少一行（会记住）',
            'q                     退出并保存进度',
        ],
        helpDisguise: [
            'q  Esc                隐藏 / 显示书的内容',
            'Ctrl-C                退出并保存进度',
        ],
        helpHint: '按任意键返回',
        tocTitle: '目录',
        tocHint: '↑ ↓ 选择   回车 跳转   q 返回',
    },
    config: {
        show: ({ lines, width, disguise }) => `lines（每页行数）：${lines ?? 'auto（跟随终端高度）'}\nwidth（每行宽度）：${width ?? 'auto（最多 80 列）'}\ndisguise（伪装成命令行）：${disguise ? 'on' : 'off'}`,
        invalid: (key, min, max) => `${key} 的值应为 ${min}–${max} 之间的整数，或 auto。`,
        invalidSwitch: key => `${key} 的值应为 on 或 off。`,
        unknownKey: key => `未知设置：${key}。可用的设置：lines、width、disguise。`,
        saved: (key, value) => `已设置 ${key} = ${value === true ? 'on' : value === false ? 'off' : value ?? 'auto'}。`,
    },
    locked: '另一个 zenread sync 正在运行。',
    error: {
        config: m => `设置有误：${m}`,
        unauthorized: () => '用户名或密码错误。',
        forbidden: () => '服务器拒绝访问这个文件夹（HTTP 403）。检查地址和权限。',
        notFound: () => '服务器上找不到这个地址（HTTP 404）。检查 WebDAV 地址。',
        rateLimited: ms => `服务器要求放慢请求，请在 ${Math.ceil(ms / 60000)} 分钟后重试。`,
        http: m => `服务器出错：${m}`,
        protocol: m => `云端数据有问题：${m}`,
        incompatible: () => '云端数据来自更新版本的 Zen Read，请升级：npm i -g zenread',
        network: m => `连不上服务器：${m}`,
    },
}

const en = {
    locale: 'en',
    usage: `Usage: zenread <command> [options]

Commands:
  login [URL]        Connect to WebDAV (the same address as Settings → Sync in the app)
  sync               Sync the library and reading progress; download EPUB / MOBI / FB2 books
  ls                 List the library
  read [BOOK]        Read in the terminal: a number from ls, part of a title, or a file path;
                     without one, the book read most recently
  config [KEY VALUE] Show or change reading settings: lines (per page), width (per line), a number
                     or auto; disguise (look like shell output), on or off
  logout             Forget the saved account

Options:
  -u, --user <name>  WebDAV user name (login)
  --no-sync          Do not sync right after logging in (login)
  --no-books         Sync records only, download no books (sync)
  --private          Include private books (sync, ls, read)
  --lines <n>        Lines per page for this reading session (read)
  --offline          Do not sync before and after reading (read)
  --disguise         Read disguised as shell output this time; q hides / shows, Ctrl-C quits (read)
  --json             Print JSON (ls)
  --purge            Also delete downloaded books and local caches (logout)
  -h, --help         Show this help
  -v, --version      Show the version

The password can also come from the ZENREAD_PASSWORD environment variable.`,
    unknownCommand: c => `Unknown command: ${c}. Run zenread --help for usage.`,
    notLoggedIn: 'Not logged in. Run zenread login <WebDAV URL> first.',
    promptUrl: 'WebDAV URL: ',
    promptUser: 'User name: ',
    promptPassword: 'Password: ',
    passwordRequired: 'A password is needed: run in a terminal, or set ZENREAD_PASSWORD.',
    connecting: label => `Connecting to ${label}…`,
    loggedIn: label => `Logged in to ${label}.`,
    cloudHasData: 'The cloud folder has Zen Read data.',
    cloudNoData: 'The cloud folder has no Zen Read data yet. Sync once from Settings → Sync in the app, then run zenread sync.',
    passwordSaved: file => `Account saved to ${file} (readable only by you).`,
    loggedOut: 'Saved account removed.',
    purged: 'Downloaded books and local caches deleted.',
    phase: {
        connecting: 'Connecting…',
        reading: (d, t) => (t ? `Reading cloud records ${d}/${t}…` : 'Reading cloud records…'),
        publishing: 'Uploading reading progress…',
        books: (d, t) => `Downloading books ${d + 1}/${t}…`,
    },
    syncDone: r => `Synced: ${r.records} cloud records, ${r.pushed} uploaded, ${r.downloaded.length} books downloaded.`,
    syncCloudEmpty: 'The cloud folder has no Zen Read data yet; nothing to sync. Sync once from the app first.',
    missingBooks: n => `${n} book file(s) are not in the cloud yet: turn on "Book files" in the app's Settings → Sync, then sync there.`,
    failedBook: (title, message) => `Skipped "${title}": ${message}`,
    lastSync: time => `Last sync: ${time}`,
    neverSynced: 'Never synced. Run zenread sync.',
    emptyShelf: 'The library is empty.',
    columns: { index: '#', title: 'Title', author: 'Author', format: 'Format', progress: 'Read', state: '' },
    downloaded: 'local',
    cloudOnly: 'cloud',
    unsupportedHidden: n => `${n} more PDF / comic book(s) can only be read in the app.`,
    privateHidden: n => `${n} private book(s) not shown (add --private).`,
    read: {
        needTerminal: 'zenread read must run in a terminal.',
        noBooks: 'No books to read in the terminal. Run zenread sync first.',
        notFound: q => `No book matches "${q}". Run zenread ls to see the library.`,
        ambiguous: q => `"${q}" matches several books; be more specific or use a number:`,
        downloading: title => `Downloading "${title}"…`,
        notDownloaded: title => `"${title}" is not downloaded yet. Run zenread sync, or try again without --offline.`,
        missingInCloud: title => `The file of "${title}" is not in the cloud: turn on "Book files" in the app's Settings → Sync, then sync there.`,
        unsupported: 'This file cannot be read in the terminal: only EPUB, MOBI, AZW3 and FB2.',
        syncing: 'Syncing reading progress…',
        syncFailed: m => `Sync failed; using the progress saved here: ${m}`,
        opening: title => `Opening "${title}"…`,
        synced: p => `Reading progress ${p} synced.`,
        savedLocally: p => `Reading progress ${p} saved here; it will upload on the next zenread sync.`,
        localOnly: 'This book is not in the library; the reading position will not be saved.',
    },
    reader: {
        imageLabel: 'Image',
        footer: ({ percent, page, pages }) => `${percent}   Page ${page}/${pages} of chapter   ? help`,
        tooFewRows: n => `(the terminal fits ${n} lines)`,
        edge: 'Nothing more in this direction.',
        noToc: 'This book has no table of contents.',
        linesSet: n => `${n} lines per page`,
        linesAuto: n => `Lines per page: fill the terminal (${n})`,
        helpTitle: 'Keys',
        help: [
            'Space  →  l  PgDn     Next page',
            'b  ←  h  PgUp         Previous page',
            'j  ↓  Enter / k  ↑     Next line / previous line',
            ']  /  [               Next chapter / start of chapter, previous chapter',
            't                     Table of contents',
            '+  /  -               One line more / fewer per page (remembered)',
            'q                     Quit and save the position',
        ],
        helpDisguise: [
            'q  Esc                Hide / show the book',
            'Ctrl-C                Quit and save the position',
        ],
        helpHint: 'Press any key to go back',
        tocTitle: 'Contents',
        tocHint: '↑ ↓ choose   Enter go   q back',
    },
    config: {
        show: ({ lines, width, disguise }) => `lines (per page): ${lines ?? 'auto (terminal height)'}\nwidth (per line): ${width ?? 'auto (up to 80 columns)'}\ndisguise (look like shell output): ${disguise ? 'on' : 'off'}`,
        invalid: (key, min, max) => `${key} must be a whole number from ${min} to ${max}, or auto.`,
        invalidSwitch: key => `${key} must be on or off.`,
        unknownKey: key => `Unknown setting: ${key}. Settings: lines, width, disguise.`,
        saved: (key, value) => `${key} = ${value === true ? 'on' : value === false ? 'off' : value ?? 'auto'}`,
    },
    locked: 'Another zenread sync is running.',
    error: {
        config: m => `Invalid settings: ${m}`,
        unauthorized: () => 'Wrong user name or password.',
        forbidden: () => 'The server denies access to this folder (HTTP 403). Check the URL and permissions.',
        notFound: () => 'Nothing at this address (HTTP 404). Check the WebDAV URL.',
        rateLimited: ms => `The server asked us to slow down; try again in ${Math.ceil(ms / 60000)} min.`,
        http: m => `Server error: ${m}`,
        protocol: m => `Problem with the cloud data: ${m}`,
        incompatible: () => 'The cloud data comes from a newer Zen Read; update with npm i -g zenread',
        network: m => `Cannot reach the server: ${m}`,
    },
}

export function messages(env = process.env) {
    const locale = env.LC_ALL || env.LC_MESSAGES || env.LANG || Intl.DateTimeFormat().resolvedOptions().locale || ''
    return /^zh/i.test(locale) ? zh : en
}
