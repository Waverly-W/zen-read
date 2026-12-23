#!/usr/bin/env bash
# Builds the web client for https://zenread.magcraft.cn/app/ and puts it live, using this
# machine's aliyun CLI. App and reader switch together (one symlink); older releases stay under
# /var/www/zenread-web/releases, so rolling back is pointing "current" at one of them.
# Server set-up (nginx files, certificate) is in deploy/nginx and is not touched here.
set -euo pipefail
cd "$(dirname "$0")/.."
export WEB_APP_ORIGIN=https://zenread.magcraft.cn WEB_READER_ORIGIN=https://reader.zenread.magcraft.cn
REGION=cn-hangzhou INSTANCE=i-bp1famhb69tdbcqb5rhb BUCKET=zenread-download

npm run build
npm run verify:engine
npm run verify:licenses
id=$(node -p 'JSON.parse(require("fs").readFileSync("dist/app/build-manifest.json")).buildId')
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
# Real mtimes matter: nginx derives the ETag from mtime and size, and two builds of a file often
# have the same size, so a fixed mtime would let browsers keep a stale copy.
tar --sort=name --mtime=now --owner=0 --group=0 --numeric-owner -czf "$work/web.tar.gz" -C dist app reader
sum=$(sha256sum "$work/web.tar.gz" | cut -d' ' -f1)
key=site/web/$id-${sum:0:12}.tar.gz
aliyun ossutil cp "$work/web.tar.gz" "oss://$BUCKET/$key" --region "$REGION" -f --content-type application/gzip

cat > "$work/remote.sh" <<REMOTE
#!/bin/bash
set -euo pipefail
root=/var/www/zenread-web; release=\$root/releases/$id
work=\$(mktemp -d); trap 'rm -rf "\$work"' EXIT
curl -fsS --retry 3 -m 90 -o "\$work/web.tar.gz" "https://dl.magcraft.cn/$key"
echo "$sum  \$work/web.tar.gz" | sha256sum -c --quiet
mkdir "\$work/web"
tar -xzf "\$work/web.tar.gz" -C "\$work/web" --no-same-owner --no-same-permissions
test -s "\$work/web/app/index.html" -a -s "\$work/web/reader/index.html"
chmod -R u=rwX,go=rX "\$work/web"
mkdir -p "\$root/releases"
# A rebuild of the same sources has the same id and bytes; keep the copy that may be live.
[ -d "\$release" ] || mv "\$work/web" "\$release"
ln -sfn "releases/$id" "\$root/current.new"
mv -T "\$root/current.new" "\$root/current"
echo "live: \$(readlink "\$root/current")"
REMOTE
invoke=$(aliyun ecs RunCommand --RegionId "$REGION" --Type RunShellScript --InstanceId.1 "$INSTANCE" --Timeout 180 \
  --ContentEncoding Base64 --CommandContent "$(base64 -w0 "$work/remote.sh")" | python3 -c 'import json,sys; print(json.load(sys.stdin)["InvokeId"])')
status=Pending
for _ in $(seq 60); do
  result=$(aliyun ecs DescribeInvocationResults --RegionId "$REGION" --InvokeId "$invoke")
  status=$(echo "$result" | python3 -c 'import json,sys; r=json.load(sys.stdin)["Invocation"]["InvocationResults"]["InvocationResult"]; print(r[0]["InvocationStatus"] if r else "Pending")')
  case "$status" in Pending|Running) sleep 3 ;; *) break ;; esac
done
echo "$result" | python3 -c 'import base64,json,sys; r=json.load(sys.stdin)["Invocation"]["InvocationResults"]["InvocationResult"]; print(base64.b64decode(r[0].get("Output","")).decode("utf-8","replace") if r else "")'
[ "$status" = Success ] || { echo "deployment ended with $status" >&2; exit 1; }
echo "published build $id"
