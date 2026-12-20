#!/usr/bin/env bash
# Smart Inbox preflight: read-only checks before a deploy (docs/universal-inbox/BRIEF.md section 2, supabase/ROLLOUT.md).
#
#   bash supabase/scripts/inbox-preflight.sh [--project-ref <ref>]
#
# It changes nothing. It checks: the Supabase CLI version and login, the linked project ref, which inbox migrations are
# still pending, whether pg_cron, pg_net and Vault exist (needs the libpq environment, PGSERVICE or PGHOST with PGUSER,
# PGPASSWORD and PGDATABASE; otherwise it prints the query to run in the SQL editor) and which function secrets are set.
# It reports secret NAMES only. It never prints a value, a digest, a key or a connection string, and it never puts a
# credential on a command line, where `ps` would show it (S2-22, P1-L11).
set -u
set -o pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REF=""
# An option that takes a value refuses when it is last: `shift 2` fails there under macOS's bash 3.2, and the loop never
# ended (S2-18, P1-L11).
while [ $# -gt 0 ]; do
  case "$1" in
    --project-ref) [ $# -ge 2 ] || { echo "--project-ref needs a value" >&2; exit 2; }; REF="${2:-}"; shift 2 ;;
    --project-ref=*) REF="${1#*=}"; shift ;;
    -h|--help) sed -n '2,10p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

FAIL=0
ok()   { echo "  ok       $*"; }
warn() { echo "  WARN     $*"; }
bad()  { echo "  BLOCKER  $*"; FAIL=1; }
trim() { sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'; }

echo "Smart Inbox preflight (read-only)"

echo "[1] Supabase CLI"
if ! command -v supabase >/dev/null 2>&1; then
  bad "supabase CLI not found on PATH"
  echo "preflight: BLOCKED"; exit 1
fi
VER="$(supabase --version 2>/dev/null | head -n1 | trim)"
[ -n "$VER" ] && ok "version $VER" || bad "supabase --version gave nothing"
if supabase projects list >/dev/null 2>&1; then ok "logged in"; else bad "not logged in (run: supabase login)"; fi

echo "[2] Linked project"
LINKED=""
[ -f "$ROOT/supabase/.temp/project-ref" ] && LINKED="$(tr -d '[:space:]' < "$ROOT/supabase/.temp/project-ref")"
if [ -z "$LINKED" ]; then
  warn "no linked project in this checkout (supabase/.temp/project-ref)"
else
  ok "linked ref $LINKED"
fi
if [ -n "$REF" ]; then
  if [ -n "$LINKED" ] && [ "$LINKED" != "$REF" ]; then bad "linked ref $LINKED differs from --project-ref $REF"; else ok "target ref $REF"; fi
else
  REF="$LINKED"
  [ -z "$REF" ] && bad "no project ref: pass --project-ref <ref> or link the project"
fi

echo "[3] Pending inbox migrations"
if ML="$(supabase --workdir "$ROOT" migration list --linked 2>/dev/null)"; then
  # Columns: Local | Remote | Time. Pending means a local version with an empty remote column.
  PENDING="$(printf '%s\n' "$ML" | awk -F'|' 'NF>=2 { l=$1; r=$2; gsub(/[[:space:]]/,"",l); gsub(/[[:space:]]/,"",r); if (l ~ /^[0-9]+$/ && r == "") print l }')"
  INBOXP=""
  for v in $PENDING; do
    f="$(ls "$ROOT/supabase/migrations/${v}_"*.sql 2>/dev/null | head -n1)"
    case "$f" in *_inbox_*) INBOXP="$INBOXP $(basename "$f" .sql)" ;; esac
  done
  if [ -z "$INBOXP" ]; then ok "no inbox migrations pending"; else
    for m in $INBOXP; do echo "  pending  $m"; done
  fi
  OTHER="$(printf '%s\n' "$PENDING" | grep -c . || true)"
  echo "  (all pending migrations: $OTHER)"
else
  bad "migration list --linked failed"
fi

echo "[4] Extensions and Vault"
CHECK_SQL="select 'pg_cron' as item, exists(select 1 from pg_extension where extname='pg_cron') as present
union all select 'pg_net', exists(select 1 from pg_extension where extname='pg_net')
union all select 'vault', exists(select 1 from pg_extension where extname='supabase_vault')
union all select 'vault secret inbox_worker_url', exists(select 1 from vault.secrets where name='inbox_worker_url')
union all select 'vault secret inbox_worker_secret', exists(select 1 from vault.secrets where name='inbox_worker_secret')
union all select 'vault secret inbox_cron_secret (optional until set)', exists(select 1 from vault.secrets where name='inbox_cron_secret');"
if [ -n "${INBOX_PREFLIGHT_DB_URL:-}" ]; then
  warn "INBOX_PREFLIGHT_DB_URL is no longer read (a connection string on a command line shows in ps): export PGSERVICE, or PGHOST, PGUSER, PGPASSWORD and PGDATABASE"
fi
# psql takes its connection from the libpq environment; the query is read from stdin, so nothing secret is on argv.
if { [ -n "${PGSERVICE:-}" ] || [ -n "${PGHOST:-}" ]; } && command -v psql >/dev/null 2>&1; then
  if OUT="$(printf '%s\n' "$CHECK_SQL" | psql -X -A -t -F '|' -v ON_ERROR_STOP=1 2>/dev/null)"; then
    printf '%s\n' "$OUT" | while IFS='|' read -r item present; do
      [ -z "$item" ] && continue
      if [ "$present" = "t" ]; then echo "  ok       $item"; else echo "  missing  $item"; fi
    done
  else
    warn "the database check failed (the URL is not shown)"
  fi
else
  warn "not checked: export PGSERVICE (or PGHOST, PGUSER, PGPASSWORD, PGDATABASE: a read-only login, never printed) or run this in the SQL editor:"
  printf '%s\n' "$CHECK_SQL" | sed 's/^/           /'
fi

echo "[5] Function secrets (names only)"
if [ -n "$REF" ]; then
  if SL="$(supabase secrets list --project-ref "$REF" 2>/dev/null)"; then
    NAMES="$(printf '%s\n' "$SL" | awk -F'|' 'NF>=2 { n=$1; gsub(/[[:space:]]/,"",n); if (n ~ /^[A-Z][A-Z0-9_]*$/ && n != "NAME") print n }')"
    # The two worker secrets must differ (P1-L12): the digests are compared and never printed.
    DIG_W="$(printf '%s\n' "$SL" | awk -F'|' 'NF>=2 { n=$1; d=$2; gsub(/[[:space:]]/,"",n); gsub(/[[:space:]]/,"",d); if (n == "INBOX_WORKER_SECRET") print d }')"
    DIG_C="$(printf '%s\n' "$SL" | awk -F'|' 'NF>=2 { n=$1; d=$2; gsub(/[[:space:]]/,"",n); gsub(/[[:space:]]/,"",d); if (n == "INBOX_CRON_SECRET") print d }')"
    for want in INBOX_WORKER_SECRET INBOX_CRON_SECRET INBOX_REF_KEY INBOX_MODEL_MODE ANTHROPIC_API_KEY; do
      if printf '%s\n' "$NAMES" | grep -qx "$want"; then echo "  set      $want"; else
        case "$want" in
          INBOX_WORKER_SECRET) bad "INBOX_WORKER_SECRET is not set (the worker answers 503 unconfigured)" ;;
          INBOX_REF_KEY) bad "INBOX_REF_KEY is not set (the reference hashes' HMAC key, P1-L14: the worker answers 503 unconfigured without it)" ;;
          INBOX_CRON_SECRET) warn "INBOX_CRON_SECRET is not set (the one worker secret still starts every mode; set it so a leaked ingest secret can't drive the batch lanes)" ;;
          *) warn "$want is not set (fine while the model is simulated; required for INBOX_MODEL_MODE=live)" ;;
        esac
      fi
    done
    if [ -n "$DIG_W" ] && [ -n "$DIG_C" ]; then
      if [ "$DIG_W" = "$DIG_C" ]; then bad "INBOX_CRON_SECRET equals INBOX_WORKER_SECRET (the kick secret would start every mode; the worker refuses the batch lanes until they differ)"; else ok "the cron and kick secrets differ"; fi
    fi
  else
    bad "secrets list failed"
  fi
else
  warn "skipped: no project ref"
fi

echo
if [ "$FAIL" -eq 0 ]; then echo "preflight: OK (nothing was changed)"; else echo "preflight: BLOCKED (nothing was changed)"; fi
exit "$FAIL"
