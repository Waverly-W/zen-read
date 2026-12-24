#!/usr/bin/env bash
# Deploys the landing page (website/) to https://zenread.magcraft.cn from this machine, for when
# GitHub Actions cannot run. Same steps as .github/workflows/deploy-site.yml; keep them in step.
#
#   scripts/release/deploy_site.sh            deploy; does nothing if this version is already live
#   scripts/release/deploy_site.sh --check    pack and compare with the live site, change nothing
#   scripts/release/deploy_site.sh --force    deploy again even if this version is already live
#
# Needs the aliyun CLI, logged in with access to the bucket, the CDN and Cloud Assistant.
# Only what is already on GitHub main is deployed, as the workflow does: push first.
set -euo pipefail
cd "$(dirname "$0")/../.."

BUCKET=zenread-download
REGION=cn-hangzhou
PUBLIC_BASE=https://dl.magcraft.cn/site
INSTANCE_ID=i-bp1famhb69tdbcqb5rhb
COMMAND_ID=c-hz074qqkaun1dkw  # "zenread-deploy-site" = .github/scripts/deploy-site.sh
SITE=https://zenread.magcraft.cn
MAIN=${ZENREAD_MAIN_REF:-github/main}
POLL=${ZENREAD_POLL_SECONDS:-5}

say() { echo "[site] $*"; }
die() { echo "[site] $*" >&2; exit 1; }

mode=deploy
case "${1:-}" in
  '') ;;
  --check) mode=check ;;
  --force) mode=force ;;
  *) die "用法：$0 [--check|--force]" ;;
esac
[ $# -le 1 ] || die "用法：$0 [--check|--force]"

# The archive is made from the work tree, so nothing uncommitted or ignored may slip in.
[ -z "$(git status --porcelain --ignored -- website release-notes scripts/release/changelog.py)" ] ||
  die "website/ 或 release-notes/ 里有未提交或被忽略的文件，请先提交或移走"
git rev-parse -q --verify "$MAIN^{commit}" > /dev/null || die "找不到 $MAIN，请先 git fetch github"
git diff --quiet "$MAIN" HEAD -- website release-notes scripts/release/changelog.py ||
  die "当前内容和 $MAIN 不一致，请先推送：git push github native:main"
python3 -B scripts/release/changelog.py --check

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
# Reproducible: same files give the same archive and checksum as in the workflow.
tar --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -cf - -C website . | gzip -n > "$work/website.tar.gz"
sha=$(sha256sum "$work/website.tar.gz" | cut -d' ' -f1)
echo "$sha" > "$work/website.sha256"
say "已打包 $(stat -c %s "$work/website.tar.gz") 字节，SHA-256 $sha"

fetch() { curl -fsS --connect-timeout 10 -m 60 --retry 2 -H 'Cache-Control: no-cache' "$@"; }
site_matches() {
  local f
  for f in index.html main.js styles.css; do
    fetch -o "$work/live" "$SITE/$f" || return 1
    cmp -s "$work/live" "website/$f" || { say "$SITE/$f 和仓库不同"; return 1; }
  done
}
published=$(fetch "$PUBLIC_BASE/website.sha256" | tr -d '[:space:]') || published=
live=no
if [ "$published" = "$sha" ] && site_matches; then live=yes; fi

if [ "$mode" = check ]; then
  if [ $live = yes ]; then say "线上已经是这一版"; else say "线上还不是这一版，运行 $0 部署"; fi
  exit 0
fi
if [ "$mode" = deploy ] && [ $live = yes ]; then say "线上已经是这一版，不用部署"; exit 0; fi

put() { aliyun ossutil cp "$1" "oss://$BUCKET/site/$1" --region "$REGION" -f --cache-control no-cache --content-type "$2"; }
say "上传到 OSS…"
# The checksum goes up last, so the server never sees a checksum without its archive.
(cd "$work" && put website.tar.gz application/gzip && put website.sha256 "text/plain; charset=utf-8")

task=$(aliyun cdn RefreshObjectCaches --ObjectType File \
  --ObjectPath "$PUBLIC_BASE/website.tar.gz"$'\n'"$PUBLIC_BASE/website.sha256" |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["RefreshTaskId"])')
for _ in $(seq 1 60); do
  status=$(aliyun cdn DescribeRefreshTaskById --TaskId "$task" |
    python3 -c 'import json,sys; print(" ".join(t["Status"] for t in json.load(sys.stdin)["Tasks"]))')
  case " $status " in *" Pending "*|*" Refreshing "*) sleep "$POLL" ;; *) break ;; esac
done
say "CDN 刷新：$status"
[ "$(fetch "$PUBLIC_BASE/website.sha256" | tr -d '[:space:]')" = "$sha" ] ||
  die "CDN 上还是旧的校验值，网站没有改动。过几分钟再运行一次"

say "在服务器上部署…"
invoke=$(aliyun ecs InvokeCommand --RegionId "$REGION" --CommandId "$COMMAND_ID" --InstanceId.1 "$INSTANCE_ID" |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["InvokeId"])')
for _ in $(seq 1 60); do
  aliyun ecs DescribeInvocationResults --RegionId "$REGION" --InvokeId "$invoke" > "$work/result.json"
  status=$(python3 -c 'import json,sys; r=json.load(open(sys.argv[1]))["Invocation"]["InvocationResults"]["InvocationResult"]; print(r[0]["InvocationStatus"] if r else "Pending")' "$work/result.json")
  case "$status" in Success|Failed|Error|Timeout|Cancelled|Terminated|Aborted) break ;; esac
  sleep "$POLL"
done
python3 -c 'import base64,json,sys; r=json.load(open(sys.argv[1]))["Invocation"]["InvocationResults"]["InvocationResult"]; print(base64.b64decode(r[0].get("Output","")).decode("utf-8","replace").strip() if r else "")' "$work/result.json"
[ "$status" = Success ] || die "服务器部署没有成功，状态：$status（云助手执行记录 $invoke）"

site_matches || die "服务器说部署成功，但线上内容和仓库不一致，请检查 $SITE"
say "已上线：$SITE（提交 $(git rev-parse --short HEAD)）"
