#!/usr/bin/env bash
# Deploys the landing page on the web server. This exact script is registered as the Cloud
# Assistant command "zenread-deploy-site"; the "Deploy landing page" workflow can only invoke it,
# not run anything else, and it takes no parameters. Re-register it after changing this file:
#   aliyun ecs ModifyCommand --RegionId cn-hangzhou --CommandId <id> \
#     --CommandContent "$(base64 -w0 .github/scripts/deploy-site.sh)"
#
# It fetches the site archive the workflow published (public content, over HTTPS from the
# download CDN), checks it against the published SHA-256, refuses anything but plain files and
# folders with simple names, and swaps it into /var/www/zenread in one rename.
set -euo pipefail

BASE=https://dl.magcraft.cn/site
ROOT=/var/www/zenread
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

curl -fsS --retry 3 -m 60 -o "$WORK/site.tar.gz" "$BASE/website.tar.gz"
expected=$(curl -fsS --retry 3 -m 20 "$BASE/website.sha256" | tr -d '[:space:]')
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || { echo "bad checksum file"; exit 1; }
echo "$expected  $WORK/site.tar.gz" | sha256sum -c --quiet

# Only regular files (-) and directories (d), names made of [A-Za-z0-9._-/], no "..".
if tar -tvzf "$WORK/site.tar.gz" | cut -c1 | grep -qv '^[-d]$'; then
  echo "refusing: archive has entries that are not plain files or folders"; exit 1
fi
if tar -tzf "$WORK/site.tar.gz" | grep -qvE '^[A-Za-z0-9._/-]+$' ||
   tar -tzf "$WORK/site.tar.gz" | grep -qE '(^/|\.\.)'; then
  echo "refusing: archive has unexpected file names"; exit 1
fi
mkdir "$WORK/site"
tar -xzf "$WORK/site.tar.gz" -C "$WORK/site" --no-same-owner --no-same-permissions
[ -s "$WORK/site/index.html" ] || { echo "archive has no index.html"; exit 1; }

chmod -R u=rwX,go=rX "$WORK/site"
rm -rf "$ROOT.new" "$ROOT.old"
mv "$WORK/site" "$ROOT.new"
[ -d "$ROOT" ] && mv "$ROOT" "$ROOT.old"
mv "$ROOT.new" "$ROOT"
rm -rf "$ROOT.old"
echo "deployed $expected ($(find "$ROOT" -type f | wc -l) files)"
