#!/usr/bin/env bash
# Publishes a release APK to the download bucket behind https://dl.magcraft.cn. Used by the
# "Publish release to OSS" workflow and for manual uploads.
#
#   publish-oss.sh <tag> <apk>        e.g. publish-oss.sh v0.8.1 zen-read-0.8.1.apk
#
# Needs the aliyun CLI with credentials that may write to the bucket and refresh the CDN.
# The bucket is private: downloads go through the CDN (OSS refuses to serve APKs on its own
# domain), which reads the bucket with private-origin authentication. Layout:
#   releases/<tag>/zen-read-<version>.apk   one copy per release, cached for a year
#   latest/zen-read.apk                     always the newest release (the landing page links here),
#                                           cached for an hour
#   latest/latest.json                      version, size, SHA-256, links and release notes of the
#                                           newest release; the app's update check reads it
# The versioned copy goes up first and latest.json last, so latest.json never points at a
# file that is not there yet.
#
# The release notes (the GitHub release body, Markdown) come from $RELEASE_NOTES, or from
# `gh release view` when gh is available; without either, latest.json has no notes.
set -euo pipefail

TAG=${1:?usage: publish-oss.sh <tag> <apk>}
APK=${2:?usage: publish-oss.sh <tag> <apk>}
BUCKET=${OSS_BUCKET:-zenread-download}
REGION=${OSS_REGION:-cn-hangzhou}
PUBLIC_BASE=${PUBLIC_BASE:-https://dl.magcraft.cn}

VERSION=${TAG#v}
NAME="zen-read-$VERSION.apk"
SHA256=$(sha256sum "$APK" | cut -d' ' -f1)
SIZE=$(stat -c %s "$APK")
APK_TYPE=application/vnd.android.package-archive

put() { aliyun ossutil cp "$@" --region "$REGION" -f; }

put "$APK" "oss://$BUCKET/releases/$TAG/$NAME" \
  --content-type "$APK_TYPE" --cache-control "public, max-age=31536000, immutable" \
  --content-disposition "attachment; filename=\"$NAME\""

# Cached for an hour rather than no-cache, so each download does not go back to OSS (and get
# billed twice); the CDN refresh at the end of this script drops the old copy on every release.
put "$APK" "oss://$BUCKET/latest/zen-read.apk" \
  --content-type "$APK_TYPE" --cache-control "public, max-age=3600" \
  --content-disposition "attachment; filename=\"$NAME\""

JSON=$(mktemp)
trap 'rm -f "$JSON"' EXIT
if [ -z "${RELEASE_NOTES:-}" ] && command -v gh >/dev/null; then
  RELEASE_NOTES=$(gh release view "$TAG" --repo "${GITHUB_REPOSITORY:-Waverly-W/zen-read}" --json body -q .body || true)
fi
VERSION="$VERSION" TAG="$TAG" NAME="$NAME" SIZE="$SIZE" SHA256="$SHA256" PUBLIC_BASE="$PUBLIC_BASE" \
  NOTES="${RELEASE_NOTES:-}" python3 - > "$JSON" <<'PY'
import json, os, time
e = os.environ
base, tag, name = e["PUBLIC_BASE"], e["TAG"], e["NAME"]
latest = {
    "version": e["VERSION"],
    "tag": tag,
    "name": name,
    "size": int(e["SIZE"]),
    "sha256": e["SHA256"],
    "url": f"{base}/releases/{tag}/{name}",
    "latestUrl": f"{base}/latest/zen-read.apk",
    "releaseNotes": f"https://github.com/Waverly-W/zen-read/releases/tag/{tag}",
    "publishedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
}
if e.get("NOTES", "").strip():
    latest["notes"] = e["NOTES"]
print(json.dumps(latest, ensure_ascii=False, indent=2))
PY
put "$JSON" "oss://$BUCKET/latest/latest.json" \
  --content-type "application/json; charset=utf-8" --cache-control "no-cache"

# The CDN may still hold the previous release under latest/; drop it and wait until it is gone.
TASK=$(aliyun cdn RefreshObjectCaches --ObjectType File \
  --ObjectPath "$PUBLIC_BASE/latest/zen-read.apk"$'\n'"$PUBLIC_BASE/latest/latest.json" |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["RefreshTaskId"])')
for _ in $(seq 1 60); do
  STATUS=$(aliyun cdn DescribeRefreshTaskById --TaskId "$TASK" |
    python3 -c 'import json,sys; t=json.load(sys.stdin)["Tasks"]; print(" ".join(x["Status"] for x in t))')
  case " $STATUS " in *" Pending "*|*" Refreshing "*) sleep 5 ;; *) break ;; esac
done
echo "CDN refresh $TASK: $STATUS"

# Check what the public sees.
for path in "releases/$TAG/$NAME" latest/zen-read.apk; do
  got=$(curl -fsSI --retry 3 "$PUBLIC_BASE/$path" | tr -d '\r' | awk 'tolower($1)=="content-length:"{print $2}')
  [ "$got" = "$SIZE" ] || { echo "::error::$PUBLIC_BASE/$path has size '$got', expected $SIZE" >&2; exit 1; }
done
curl -fsS --retry 3 "$PUBLIC_BASE/latest/latest.json" | grep -q "\"$SHA256\"" ||
  { echo "::error::$PUBLIC_BASE/latest/latest.json is not the new release" >&2; exit 1; }
echo "Published $NAME ($SIZE bytes, sha256 $SHA256)"
echo "  $PUBLIC_BASE/latest/zen-read.apk"
echo "  $PUBLIC_BASE/releases/$TAG/$NAME"
