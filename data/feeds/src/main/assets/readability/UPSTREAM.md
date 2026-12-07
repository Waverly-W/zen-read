# Readability.js（上游副本）

来源：Mozilla Readability，<https://github.com/mozilla/readability>
版本：0.6.0（tag `0.6.0`，提交 `04fd32f72b448c12b02ba6c40928b67e510bac49`；npm `@mozilla/readability@0.6.0` 为同一版本）
许可：Apache-2.0，Copyright (c) 2010 Arc90 Inc，见同目录 `LICENSE.md`（上游原文）与仓库根目录 `LICENSES/Readability.js-Apache-2.0.txt`。

| 文件 | SHA-256 |
|---|---|
| `Readability.js` | `34dcab3d0832d0019f02990eed6b6124e029e8c32b9f0c6f2550544ff8dff174` |
| `Readability-readerable.js` | `a98d28805804c1986ceed470678a3f409f150ee7f1d227f8c8239c005d21de65` |
| `LICENSE.md` | `a5b1e8181751ce05b85b7bfaa832b785e87086250a5148e679d17ca9bdcfa958` |

**未做任何修改。** 两个脚本由 `com.zenread.data.feeds.extract.ArticleExtractor` 用 `evaluateJavascript` 注入离屏 WebView，
在全局作用域定义 `Readability` 与 `isProbablyReaderable`（末尾的 `module.exports` 分支在浏览器里不执行）。

升级时：替换这两个文件和 `LICENSE.md`，更新上表的版本、提交与哈希，再跑 `data:feeds` 的 instrumented test。
