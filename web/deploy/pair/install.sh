#!/usr/bin/env bash
# Puts the pairing relay on the web server, or updates it: relay.py, its systemd unit and the two
# nginx files that lead to it. Uses this machine's aliyun CLI. Nginx is reloaded only if its
# configuration is valid; otherwise the old files come back. `--print` shows the remote script.
set -euo pipefail
cd "$(dirname "$0")/.."
REGION=cn-hangzhou INSTANCE=i-bp1famhb69tdbcqb5rhb
python3 pair/test_relay.py
embed() { printf 'put %s %s\n' "$2" "$(gzip -9nc "$1" | base64 -w0)"; }
remote=$(cat <<'REMOTE'
#!/bin/bash
set -Eeuo pipefail
backup=/root/zenread-pair-backup-$(date +%Y%m%d%H%M%S); mkdir -p "$backup"
changed=()
put() {
  if [ -e "$1" ]; then cp -a "$1" "$backup/$(basename "$1")"; fi
  changed+=("$1"); mkdir -p "$(dirname "$1")"
  base64 -d <<< "$2" | gzip -d > "$1.new"; chmod 644 "$1.new"; mv "$1.new" "$1"
}
restore() {
  for file in "${changed[@]}"; do
    old="$backup/$(basename "$file")"
    if [ -e "$old" ]; then cp -a "$old" "$file"; else rm -f "$file"; fi
  done
  echo "failed; the previous files are back" >&2
}
trap restore ERR
REMOTE
embed pair/relay.py /opt/zenread-pair/relay.py
embed pair/zenread-pair.service /etc/systemd/system/zenread-pair.service
embed nginx/zenread-pair-limit.conf /etc/nginx/conf.d/zenread-pair-limit.conf
embed nginx/zenread-web-app.conf /etc/nginx/snippets/zenread-web-app.conf
cat <<'REMOTE'
systemctl daemon-reload
systemctl enable zenread-pair.service
systemctl restart zenread-pair.service
name=$(head -c 16 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
for _ in 1 2 3 4 5 6 7 8 9 10; do
  code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "http://127.0.0.1:18464/pair/v1/$name" || true)
  [ "$code" = 201 ] && break; sleep 0.5
done
[ "$code" = 201 ]
nginx -t
systemctl reload nginx
trap - ERR
echo "relay $(systemctl is-active zenread-pair.service); backup in $backup"
REMOTE
)
if [ "${1:-}" = --print ]; then printf '%s\n' "$remote"; exit; fi
invoke=$(aliyun ecs RunCommand --RegionId "$REGION" --Type RunShellScript --InstanceId.1 "$INSTANCE" --Timeout 60 \
  --ContentEncoding Base64 --CommandContent "$(printf '%s\n' "$remote" | base64 -w0)" | python3 -c 'import json,sys; print(json.load(sys.stdin)["InvokeId"])')
status=Pending
for _ in $(seq 30); do
  result=$(aliyun ecs DescribeInvocationResults --RegionId "$REGION" --InvokeId "$invoke")
  status=$(echo "$result" | python3 -c 'import json,sys; r=json.load(sys.stdin)["Invocation"]["InvocationResults"]["InvocationResult"]; print(r[0]["InvocationStatus"] if r else "Pending")')
  case "$status" in Pending|Running) sleep 2 ;; *) break ;; esac
done
echo "$result" | python3 -c 'import base64,json,sys; r=json.load(sys.stdin)["Invocation"]["InvocationResults"]["InvocationResult"]; print(base64.b64decode(r[0].get("Output","")).decode("utf-8","replace") if r else "")'
[ "$status" = Success ] || { echo "installation ended with $status" >&2; exit 1; }
name=$(head -c 16 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "https://zenread.magcraft.cn/pair/v1/$name")
[ "$code" = 201 ] || { echo "https://zenread.magcraft.cn/pair/ answers $code" >&2; exit 1; }
echo "https://zenread.magcraft.cn/pair/ works"
