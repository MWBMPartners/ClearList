#!/usr/bin/env bash
# Serve web/dist with Apache and curl known routes vs unknown paths.
# Usage: bash web/scripts/check-htaccess-404.sh [dist-dir]
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DIST=$(cd "${1:-$ROOT/web/dist}" && pwd)
PORT=${PORT:-8765}
RUNTIME=$(mktemp -d)
PID="$RUNTIME/httpd.pid"
CONF="$RUNTIME/httpd.conf"
URL="http://127.0.0.1:$PORT"

cleanup() {
  if [[ -f "$PID" ]]; then
    kill "$(cat "$PID")" 2>/dev/null || true
    wait "$(cat "$PID")" 2>/dev/null || true
  fi
  rm -rf "$RUNTIME"
}
trap cleanup EXIT

if ! command -v apache2 >/dev/null; then
  echo "apache2 is not installed; cannot check HTTP status codes."
  exit 2
fi
for need in .htaccess 404.html index.html invite.html open-app.html; do
  [[ -f "$DIST/$need" ]] || { echo "Missing $DIST/$need"; exit 1; }
done

MODS=/usr/lib/apache2/modules
cat > "$CONF" <<EOF
ServerName localhost
ServerRoot /etc/apache2
PidFile $PID
ErrorLog $RUNTIME/error.log
TypesConfig /etc/mime.types
Listen 127.0.0.1:$PORT
# mod_unixd is compiled into this Apache; do not LoadModule it.
LoadModule mpm_event_module $MODS/mod_mpm_event.so
LoadModule authz_core_module $MODS/mod_authz_core.so
LoadModule authz_host_module $MODS/mod_authz_host.so
LoadModule dir_module $MODS/mod_dir.so
LoadModule mime_module $MODS/mod_mime.so
LoadModule rewrite_module $MODS/mod_rewrite.so
LoadModule headers_module $MODS/mod_headers.so
DefaultRuntimeDir $RUNTIME
DocumentRoot "$DIST"
<Directory "$DIST">
  AllowOverride All
  Require all granted
  Options FollowSymLinks
</Directory>
EOF

if ! apache2 -f "$CONF" -k start; then
  echo "Apache failed to start. Error log:"
  cat "$RUNTIME/error.log" || true
  exit 1
fi
for _ in 1 2 3 4 5 6 7 8 9 10; do
  curl -sf -o /dev/null "$URL/" && break
  sleep 0.2
done

pass=0
fail=0
check() {
  local path=$1 expect=$2 marker=$3
  local body="$RUNTIME/body"
  local status
  status=$(curl -sS -o "$body" -w "%{http_code}" "$URL$path")
  local mark=present
  grep -q -F -- "$marker" "$body" || mark=absent
  if [[ "$status" == "$expect" && "$mark" == present ]]; then
    printf 'PASS %s %s\n' "$status" "$path"
    pass=$((pass + 1))
  else
    printf 'FAIL %s (expected %s, marker %s) %s\n' "$status" "$expect" "$mark" "$path"
    fail=$((fail + 1))
  fi
}

# Known routes.
check / 200 'id="root"'
check /privacy 200 'id="root"'
check /privacy/ 200 'id="root"'
check /support 200 'id="root"'
check /support/ 200 'id="root"'
check /delete-account 200 'id="root"'
check /delete-account/ 200 'id="root"'
check /auth 200 'id="root"'
check /auth/ 200 'id="root"'
check /auth/callback 200 'id="root"'
check /auth/callback/ 200 'id="root"'
check /lists 200 'id="root"'
check /lists/ 200 'id="root"'
check /lists/abc/items/1 200 'id="root"'
check /lists/abc/items/1/ 200 'id="root"'
check /join 200 'data-page="invite"'
check /join/ 200 'data-page="invite"'
check '/join?token=abc123' 200 'data-page="invite"'
check /get 200 'data-page="get"'
check /get/ 200 'data-page="get"'
check /favicon.svg 200 '<svg'
check /public-site.css 200 'box-sizing'
check /.well-known/apple-app-site-association 200 'applinks'

# Unknown paths: 404 status and the 404 page, not the app.
check /nope 404 'data-page="missing"'
check /nonexistent 404 'data-page="missing"'
check /join/abc 404 'data-page="missing"'
check /privacy/extra 404 'data-page="missing"'
check /get/x 404 'data-page="missing"'
check /.well-known/assetlinks.json 404 'data-page="missing"'

header=$(curl -sSI "$URL/nope" | tr -d '\r')
if grep -q 'HTTP/1.1 404' <<<"$header" && grep -q 'Referrer-Policy: no-referrer' <<<"$header"; then
  echo "PASS 404 Referrer-Policy on /nope"
  pass=$((pass + 1))
else
  echo "FAIL headers on /nope"
  printf '%s\n' "$header"
  fail=$((fail + 1))
fi

echo "RESULTS pass=$pass fail=$fail"
[[ "$fail" -eq 0 ]]
