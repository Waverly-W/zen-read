#!/usr/bin/env python3
"""Renders the landing page's 更新日志 timeline from release-notes/*.md.

    changelog.py            rewrite the timeline in website/index.html
    changelog.py --check    exit 1 if website/index.html is out of date (used by the pre-push
                            hook and the deploy-site workflow)
    changelog.py --check --rev <commit>
                            check the files as they are in <commit> instead of the work tree

Each release-notes/<version>.md starts with a small header the landing page uses; the rest of
the file is the GitHub release body (the pre-push hook adds the install section and SHA-256):

    ---
    date: 2026-12-07
    summary: 一句话摘要，显示在时间线上。
    highlights:
      - 几条要点（可省略）
    ---
    ## 变化
    ...

The timeline lives between the "changelog:start" and "changelog:end" markers; everything else
in index.html is left alone. Only the standard library is used, so it also runs on CI as is.
"""
import argparse
import datetime
import html
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
NOTES_DIR = "release-notes"
INDEX = "website/index.html"
VISIBLE = 5  # releases shown before "查看更早的 N 个版本"
START = "<!-- changelog:start -->"
END = "<!-- changelog:end -->"
VERSION_FILE = re.compile(r"^(\d+)\.(\d+)\.(\d+)\.md$")


class NotesError(Exception):
    pass


def parse_notes(name, text):
    """Returns (front matter dict, body) of one release-notes file."""
    if not text.startswith("---\n"):
        raise NotesError(f"{name}: 缺少开头的 --- 头部")
    try:
        header, body = text[4:].split("\n---\n", 1)
    except ValueError:
        raise NotesError(f"{name}: 头部没有用 --- 结束") from None
    meta, key = {"highlights": []}, None
    for line in header.splitlines():
        if not line.strip():
            continue
        if line.startswith("  - ") and key == "highlights":
            meta["highlights"].append(line[4:].strip())
        elif ":" in line and not line.startswith(" "):
            key, value = (part.strip() for part in line.split(":", 1))
            if key not in ("date", "summary", "highlights"):
                raise NotesError(f"{name}: 不认识的字段 {key}")
            if key != "highlights":
                meta[key] = value
            elif value:
                raise NotesError(f"{name}: highlights 的每条要单独一行，以「  - 」开头")
        else:
            raise NotesError(f"{name}: 看不懂这一行：{line!r}")
    for required in ("date", "summary"):
        if not meta.get(required):
            raise NotesError(f"{name}: 缺少 {required}")
    try:
        datetime.date.fromisoformat(meta["date"])
    except ValueError:
        raise NotesError(f"{name}: date 要写成 2026-12-07 这样") from None
    if not body.strip():
        raise NotesError(f"{name}: 头部后面还要有发布说明正文")
    return meta, body.lstrip("\n")


def read_files(rev):
    """Returns {relative path: text} for the notes files and index.html, from disk or a commit."""
    if rev is None:
        files = {f"{NOTES_DIR}/{p.name}": p.read_text(encoding="utf-8") for p in (ROOT / NOTES_DIR).glob("*.md")}
        files[INDEX] = (ROOT / INDEX).read_text(encoding="utf-8")
        return files

    def show(path):
        return subprocess.run(["git", "show", f"{rev}:{path}"], cwd=ROOT, check=True,
                              capture_output=True).stdout.decode("utf-8")

    names = subprocess.run(["git", "ls-tree", "--name-only", rev, f"{NOTES_DIR}/"], cwd=ROOT, check=True,
                           capture_output=True, text=True).stdout.split()
    files = {name: show(name) for name in names if name.endswith(".md")}
    files[INDEX] = show(INDEX)
    return files


def load_releases(files):
    releases = []
    for path, text in files.items():
        match = VERSION_FILE.match(path.rsplit("/", 1)[-1])
        if path.startswith(NOTES_DIR + "/") and match:
            meta, _ = parse_notes(path, text)
            releases.append((tuple(map(int, match.groups())), meta))
    releases.sort(key=lambda release: release[0], reverse=True)
    return releases


def render_release(version, meta, latest):
    v = "v" + ".".join(map(str, version))
    day = meta["date"]
    badge = '<span class="release-badge">最新</span>' if latest else ""
    items = "".join(f"<li>{html.escape(h, quote=False)}</li>" for h in meta["highlights"])
    return (f'<li class="release"><div class="release-meta"><span class="release-version">{v}</span>'
            f'<time datetime="{day}">{day.replace("-", ".")}</time>{badge}</div>'
            f'<h3>{html.escape(meta["summary"], quote=False)}</h3>'
            + (f"<ul>{items}</ul>" if items else "") + "</li>")


def render_timeline(releases):
    indent = " " * 10
    rows = [indent + render_release(version, meta, i == 0) for i, (version, meta) in enumerate(releases)]
    shown, older = rows[:VISIBLE], rows[VISIBLE:]
    lines = ['        <ol class="release-list">', *shown, "        </ol>"]
    if older:
        lines += [
            '        <details class="release-more"><summary><span class="more-closed">'
            f'查看更早的 {len(older)} 个版本</span><span class="more-open">收起更早的版本</span>'
            '<span class="more-sign" aria-hidden="true">+</span></summary>',
            '        <ol class="release-list">', *older, "        </ol>", "        </details>",
        ]
    return "\n".join(lines)


def updated_index(index, releases):
    if index.count(START) != 1 or index.count(END) != 1:
        raise NotesError(f"{INDEX} 里要各有一个 {START} 和 {END}")
    head, rest = index.split(START, 1)
    _, tail = rest.split(END, 1)
    return f"{head}{START}\n{render_timeline(releases)}\n        {END}{tail}"


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument("--check", action="store_true", help="only check, do not write")
    parser.add_argument("--rev", help="read the files from this commit (with --check)")
    args = parser.parse_args()
    if args.rev and not args.check:
        parser.error("--rev only works with --check")
    try:
        files = read_files(args.rev)
        releases = load_releases(files)
        if not releases:
            raise NotesError(f"{NOTES_DIR}/ 里没有发布说明")
        wanted = updated_index(files[INDEX], releases)
    except (NotesError, subprocess.CalledProcessError, OSError) as error:
        detail = getattr(error, "stderr", None)
        print(f"changelog: {error}" + (f"\n{detail.decode(errors='replace')}" if detail else ""), file=sys.stderr)
        return 2
    if args.check:
        if wanted != files[INDEX]:
            where = f"提交 {args.rev[:10]} 中" if args.rev else ""
            print(f"changelog: {where}{INDEX} 的更新日志和 {NOTES_DIR}/ 不一致，"
                  "请运行 scripts/release/changelog.py 后提交", file=sys.stderr)
            return 1
        print(f"changelog: {INDEX} 已包含 {len(releases)} 个版本，最新 v{'.'.join(map(str, releases[0][0]))}")
        return 0
    if wanted != files[INDEX]:
        (ROOT / INDEX).write_text(wanted, encoding="utf-8")
        print(f"changelog: 已更新 {INDEX}（{len(releases)} 个版本）")
    else:
        print(f"changelog: {INDEX} 无需改动")
    return 0


if __name__ == "__main__":
    sys.exit(main())
