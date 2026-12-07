#!/usr/bin/env python3
"""pre-push hook: releasing Zen Read is pushing a version bump to GitHub main.

Installed by `git config core.hooksPath .githooks` (see docs/releasing.md). On every push to
main of github.com/Waverly-W/zen-read it:

  1. checks that the landing page's 更新日志 matches release-notes/ (scripts/release/changelog.py);
  2. reads versionName from app/build.gradle.kts in the pushed commit. If GitHub already has the
     release v<versionName>, that is all: the push goes ahead.
  3. Otherwise it releases that commit before letting the push through:
     build and sign app-release.apk locally (the keystore never leaves this machine), check the
     signature, version and ABIs, push the tag v<versionName>, and create the GitHub release with
     zen-read-<version>.apk and release-notes/<version>.md (plus the install section and SHA-256).

GitHub Actions does the rest: the published release starts "Publish release to OSS" (the CDN
download and latest.json); the push of main itself, which carries the regenerated website/,
starts "Deploy landing page".

Environment:
  ZENREAD_SKIP_RELEASE=1      push without the release step (the changelog check still runs)
  ZENREAD_RELEASE_DRY_RUN=1   build and check everything, then stop the push without tagging
                              or releasing (the release notes are left in dist/ for a look)
`git push --no-verify` skips the hook entirely.
"""
import datetime
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import zoneinfo

sys.dont_write_bytecode = True  # no __pycache__ in the work tree
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import changelog  # noqa: E402

ROOT = changelog.ROOT
REPO = "Waverly-W/zen-read"
REPO_URL = re.compile(r"github\.com[:/]Waverly-W/zen-read(\.git)?/?$", re.IGNORECASE)
MAIN = "refs/heads/main"
ZERO = "0" * 40
PACKAGE = "com.zenread.reader"
ABIS = {"arm64-v8a"}
APK_OUT = ROOT / "app/build/outputs/apk/release/app-release.apk"
TZ = zoneinfo.ZoneInfo("Asia/Shanghai")

INSTALL = """## 安装
如果已经装了 0.6.0 或更新的版本，打开应用后会自动提示更新，也可以在「设置 → 关于 → 检查更新」里手动检查。也可以下载 `{apk}` 直接安装，会覆盖旧版本，数据保留。需要 Android 8.0 及以上的 64 位手机。

SHA-256：`{sha256}`
"""


class Stop(Exception):
    """Stops the push with a message."""


def say(message):
    print(f"[release] {message}", file=sys.stderr, flush=True)


def run(*cmd, check=True, env=None, cwd=ROOT):
    result = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, env=env)
    if check and result.returncode != 0:
        raise Stop(f"命令失败：{' '.join(cmd)}\n{result.stderr.strip() or result.stdout.strip()}")
    return result


def git(*args, check=True):
    return run("git", *args, check=check)


def app_version(rev):
    gradle = git("show", f"{rev}:app/build.gradle.kts").stdout
    name = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', gradle, re.M)
    code = re.search(r"^\s*versionCode\s*=\s*(\d+)", gradle, re.M)
    if not name or not code:
        raise Stop(f"在 {rev[:10]} 的 app/build.gradle.kts 里找不到 versionName / versionCode")
    if not re.fullmatch(r"\d+\.\d+\.\d+", name.group(1)):
        raise Stop(f"versionName {name.group(1)!r} 不是 X.Y.Z 格式")
    return name.group(1), int(code.group(1))


def release_state(tag):
    """'published', 'draft' or None."""
    result = run("gh", "release", "view", tag, "--repo", REPO, "--json", "isDraft", "-q", ".isDraft", check=False)
    if result.returncode == 0:
        return "draft" if result.stdout.strip() == "true" else "published"
    if "not found" in (result.stderr + result.stdout).lower():
        return None
    raise Stop("查询 GitHub Release 失败（网络或 gh 登录问题？）。只推代码可以用 "
               f"ZENREAD_SKIP_RELEASE=1 git push。\n{result.stderr.strip()}")


def remote_tags(remote):
    """{tag name: commit sha} on the remote, with annotated tags peeled."""
    tags = {}
    for line in git("ls-remote", "--tags", remote).stdout.splitlines():
        sha, ref = line.split("\t")
        name = ref.removeprefix("refs/tags/")
        if name.endswith("^{}"):
            tags[name[:-3]] = sha
        else:
            tags.setdefault(name, sha)
    return tags


def version_key(version):
    return tuple(int(part) for part in version.split("."))


def sdk_tool(name):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    props = ROOT / "local.properties"
    if not sdk and props.exists():
        match = re.search(r"^sdk\.dir=(.+)$", props.read_text(), re.M)
        sdk = match and match.group(1).strip()
    tools = sorted((pathlib.Path(sdk or "/nonexistent") / "build-tools").glob(f"*/{name}"),
                   key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.parent.name)])
    if not tools:
        raise Stop(f"找不到 Android SDK build-tools 里的 {name}（local.properties 的 sdk.dir 或 ANDROID_HOME）")
    return str(tools[-1])


def keystore_cert_sha256():
    props_file = ROOT / "key.properties"
    if not props_file.exists():
        raise Stop("缺少 key.properties，发布版无法签名")
    props = dict(line.split("=", 1) for line in props_file.read_text().splitlines() if "=" in line and not line.startswith("#"))
    store = pathlib.Path(props["storeFile"].strip()).expanduser()
    if not store.is_absolute():
        store = ROOT / "app" / store  # Gradle resolves it from the app module
    env = dict(os.environ, ZENREAD_STOREPASS=props["storePassword"].strip())
    out = run("keytool", "-list", "-v", "-keystore", str(store), "-alias", props["keyAlias"].strip(),
              "-storepass:env", "ZENREAD_STOREPASS", env=env).stdout
    match = re.search(r"SHA256:\s*([0-9A-F:]+)", out)
    if not match:
        raise Stop("读不出签名证书的 SHA-256")
    return match.group(1).replace(":", "").lower()


def check_apk(apk, version, code):
    signers = run(sdk_tool("apksigner"), "verify", "--print-certs", str(apk)).stdout
    # "Signer #1 certificate SHA-256 digest: …" in older build-tools, "V2 Signer: certificate
    # SHA-256 digest: …" in newer ones; every signer must be the release certificate.
    signed = set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", signers))
    if signed != {keystore_cert_sha256()}:
        raise Stop("APK 不是用发布密钥签名的（key.properties 里的 keystore），已停止")
    badging = run(sdk_tool("aapt2"), "dump", "badging", str(apk)).stdout
    package = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    if not package or package.groups() != (PACKAGE, str(code), version):
        raise Stop(f"APK 的包名或版本不对：{package and package.groups()}，应为 {(PACKAGE, str(code), version)}")
    abis = set(re.findall(r"'([^']+)'", (re.search(r"^native-code:(.*)$", badging, re.M) or [None, ""])[1]))
    if abis != ABIS:
        raise Stop(f"APK 的 ABI 是 {sorted(abis)}，发布版只应包含 {sorted(ABIS)}（是否带了 -Pzenread.extraAbis？）")


def release(remote, sha, remote_sha, dry_run):
    version, code = app_version(sha)
    tag = f"v{version}"
    state = release_state(tag)
    if state == "published":
        say(f"{tag} 已经发布过，这次只推送代码。")
        return
    if state == "draft":
        raise Stop(f"GitHub 上有 {tag} 的草稿 Release，请先在网页上删除或发布它")

    say(f"main 上的版本 {version}（versionCode {code}）还没有发布，开始发版。")

    # The release goes out before main does, so make sure main will not then be rejected.
    if remote_sha != ZERO and git("cat-file", "-e", f"{remote_sha}^{{commit}}", check=False).returncode == 0:
        if git("merge-base", "--is-ancestor", remote_sha, sha, check=False).returncode != 0:
            raise Stop("这次推送不是快进（GitHub main 上有本地没有的提交），请先合并再推送")

    # Release notes: the file is the GitHub release body and feeds the landing page.
    notes_path = f"{changelog.NOTES_DIR}/{version}.md"
    shown = git("show", f"{sha}:{notes_path}", check=False)
    if shown.returncode != 0:
        raise Stop(f"缺少 {notes_path}：请写好发布说明（格式见 docs/releasing.md），运行 "
                   "scripts/release/changelog.py 后一起提交")
    meta, body = changelog.parse_notes(notes_path, shown.stdout)
    today = datetime.datetime.now(TZ).date().isoformat()
    if meta["date"] != today:
        raise Stop(f"{notes_path} 的 date 是 {meta['date']}，今天是 {today}。改好日期并重新运行 "
                   "scripts/release/changelog.py 后提交")

    # The version must move forward from the newest release on GitHub.
    tags = remote_tags(remote)
    released = sorted((t for t in tags if re.fullmatch(r"v\d+\.\d+\.\d+", t) and t != tag),
                      key=lambda t: version_key(t[1:]))
    if released:
        newest = released[-1]
        if version_key(version) <= version_key(newest[1:]):
            raise Stop(f"版本 {version} 不比已发布的 {newest} 新，请先提高 versionName")
        if git("cat-file", "-e", f"{tags[newest]}^{{commit}}", check=False).returncode == 0:
            _, newest_code = app_version(tags[newest])
            if code <= newest_code:
                raise Stop(f"versionCode {code} 没有比 {newest} 的 {newest_code} 大，已安装的应用无法升级")
    if tag in tags and tags[tag] != sha:
        raise Stop(f"GitHub 上的标签 {tag} 指向 {tags[tag][:10]}，不是这次推送的 {sha[:10]}")
    local_tag = git("rev-parse", "-q", "--verify", f"refs/tags/{tag}^{{commit}}", check=False).stdout.strip()
    if local_tag and local_tag != sha:
        raise Stop(f"本地标签 {tag} 指向 {local_tag[:10]}，不是这次推送的 {sha[:10]}；确认后用 git tag -d {tag} 删除")

    # Build exactly the commit being pushed.
    if git("rev-parse", "HEAD").stdout.strip() != sha:
        raise Stop(f"要发布的是 {sha[:10]}，但当前检出的是 HEAD。请先切到这个提交再推送")
    if git("status", "--porcelain", "--untracked-files=no").stdout.strip():
        raise Stop("工作区有未提交的改动，打包结果会和提交不一致。请先提交或暂存后再推送")

    say("打包：./gradlew :app:assembleRelease（需要几分钟）…")
    build = subprocess.run(["./gradlew", ":app:assembleRelease", "--console=plain"], cwd=ROOT,
                           stdout=sys.stderr, stderr=sys.stderr)
    if build.returncode != 0:
        raise Stop("打包失败，已停止推送")
    # An up-to-date task leaves the APK as it was, which Gradle guarantees matches this commit;
    # check_apk below still checks its version and signature.
    if not APK_OUT.exists():
        raise Stop(f"没有找到打出的 {APK_OUT.relative_to(ROOT)}")

    check_apk(APK_OUT, version, code)
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)
    apk = dist / f"zen-read-{version}.apk"
    shutil.copy2(APK_OUT, apk)
    sha256 = run("sha256sum", str(apk)).stdout.split()[0]
    say(f"已打包并校验签名：{apk.relative_to(ROOT)}（{apk.stat().st_size / 1048576:.1f} MB，SHA-256 {sha256}）")

    notes = body.rstrip() + "\n\n" + INSTALL.format(apk=apk.name, sha256=sha256)
    if dry_run:
        preview = dist / f"release-notes-{tag}.md"
        preview.write_text(notes, encoding="utf-8")
        raise Stop(f"演练模式：没有打标签、没有发布，也没有推送。发布说明预览在 {preview.relative_to(ROOT)}")

    if not local_tag:
        git("tag", "-a", tag, "-m", f"Zen Read {version}", sha)
    if tag not in tags:
        say(f"推送标签 {tag}…")
        git("push", "--no-verify", remote, f"refs/tags/{tag}")
    with tempfile.NamedTemporaryFile("w", suffix=".md", encoding="utf-8", delete=False) as handle:
        handle.write(notes)
    try:
        say(f"创建 GitHub Release {tag}…")
        url = run("gh", "release", "create", tag, str(apk), "--repo", REPO, "--title", f"Zen Read {version}",
                  "--notes-file", handle.name, "--verify-tag", "--latest").stdout.strip()
    finally:
        os.unlink(handle.name)
    say(f"已发布：{url}")
    say("GitHub Actions 接下来：Publish release to OSS 把 APK 放到 dl.magcraft.cn；"
        "这次推送的 website/ 变动会触发 Deploy landing page。查看：gh run list --repo " + REPO)


def main():
    remote, url = sys.argv[1], sys.argv[2]
    if not REPO_URL.search(url):
        return 0
    pushes = [line.split() for line in sys.stdin.read().splitlines() if line.strip()]
    mains = [(local_sha, remote_sha) for _, local_sha, remote_ref, remote_sha in pushes
             if remote_ref == MAIN and local_sha != ZERO]
    if not mains:
        return 0
    sha, remote_sha = mains[0]
    try:
        check = subprocess.run([sys.executable, str(ROOT / "scripts/release/changelog.py"), "--check", "--rev", sha],
                               cwd=ROOT, stdout=sys.stderr, stderr=sys.stderr)
        if check.returncode != 0:
            raise Stop("落地页的更新日志没有和 release-notes/ 同步")
        if os.environ.get("ZENREAD_SKIP_RELEASE"):
            say("ZENREAD_SKIP_RELEASE 已设置，跳过发版。")
            return 0
        release(remote, sha, remote_sha, bool(os.environ.get("ZENREAD_RELEASE_DRY_RUN")))
    except (Stop, changelog.NotesError) as stop:
        say(str(stop))
        say("推送已取消。")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
