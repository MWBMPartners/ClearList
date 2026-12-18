#!/usr/bin/env bash
# Smart Inbox staged deploy. DRY RUN BY DEFAULT (supabase/ROLLOUT.md "Step A", docs/universal-inbox/BRIEF.md section 2).
#
#   bash supabase/scripts/inbox-deploy.sh                                      # plan only; the supabase CLI is not called
#   bash supabase/scripts/inbox-deploy.sh --project-ref <ref>                  # + link the staged copy and `db push --dry-run`
#   bash supabase/scripts/inbox-deploy.sh --project-ref <ref> --apply          # changes the project, after a typed confirmation
#   Options: --also <function> (repeatable), --since <git-ref> (list functions changed since it)
#
# Gates, all required before anything changes the project: --apply, --project-ref, a clean working tree, an expected
# branch, a ref that matches the linked project, and the ref typed back at an interactive terminal (read from /dev/tty).
# The step B drop file is never staged or pushed. Secrets are never read, printed or set here (see inbox-rollout.md).
set -u
set -o pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DROP_PATTERN='*drop_unused_legacy_schema*'
CORE_FUNCTIONS="inbox-ingest inbox-api inbox-worker"
# Expected branches (override with INBOX_DEPLOY_BRANCHES, a space separated list of glob patterns).
BRANCHES="${INBOX_DEPLOY_BRANCHES:-claude/smart-inbox local/inbox-* release/*}"

APPLY=0; REF=""; ALSO=""; SINCE=""
# An option that takes a value refuses when it is last: `shift 2` fails there under macOS's bash 3.2, and the loop never
# ended (S2-18, P1-L11).
while [ $# -gt 0 ]; do
  case "$1" in
    --apply) APPLY=1; shift ;;
    --project-ref) [ $# -ge 2 ] || { echo "--project-ref needs a value" >&2; exit 2; }; REF="${2:-}"; shift 2 ;;
    --project-ref=*) REF="${1#*=}"; shift ;;
    --also) [ $# -ge 2 ] || { echo "--also needs a value" >&2; exit 2; }; ALSO="$ALSO ${2:-}"; shift 2 ;;
    --since) [ $# -ge 2 ] || { echo "--since needs a value" >&2; exit 2; }; SINCE="${2:-}"; shift 2 ;;
    -h|--help) sed -n '2,12p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

die() { echo "REFUSED: $*" >&2; exit 1; }
say() { echo "$*"; }

if [ -n "$REF" ] && ! printf '%s' "$REF" | grep -Eq '^[a-z0-9]{10,40}$'; then die "--project-ref must be a project ref (lowercase letters and digits)"; fi
if [ "$APPLY" -eq 1 ] && [ -z "$REF" ]; then die "--apply needs --project-ref <ref>"; fi

# Guards: a clean tree on an expected branch.
git -C "$ROOT" rev-parse --git-dir >/dev/null 2>&1 || die "not a git checkout"
BRANCH="$(git -C "$ROOT" rev-parse --abbrev-ref HEAD 2>/dev/null)"
BRANCH_OK=0
for p in $BRANCHES; do case "$BRANCH" in $p) BRANCH_OK=1 ;; esac; done
DIRTY="$(git -C "$ROOT" status --porcelain 2>/dev/null)"
if [ "$APPLY" -eq 1 ]; then
  [ -z "$DIRTY" ] || die "the working tree is dirty; commit or stash first"
  [ "$BRANCH_OK" -eq 1 ] || die "branch '$BRANCH' is not one of: $BRANCHES"
else
  [ -z "$DIRTY" ] || say "note: the working tree is dirty (--apply would refuse)"
  [ "$BRANCH_OK" -eq 1 ] || say "note: branch '$BRANCH' is not an expected one (--apply would refuse)"
fi

if [ "$APPLY" -eq 1 ]; then say "MODE: APPLY (project $REF)"; else say "MODE: DRY RUN (nothing is changed)"; fi

# Stage the migrations without the step B drop file.
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
mkdir -p "$STAGE/supabase"
cp "$ROOT/supabase/config.toml" "$STAGE/supabase/"
cp -R "$ROOT/supabase/migrations" "$STAGE/supabase/"
find "$STAGE/supabase/migrations" -name "$DROP_PATTERN" -exec rm -f {} +
if find "$STAGE/supabase/migrations" -name "$DROP_PATTERN" | grep -q .; then die "the drop file is still staged"; fi
N_ALL="$(ls "$ROOT/supabase/migrations" | grep -c '\.sql$')"
N_STAGED="$(ls "$STAGE/supabase/migrations" | grep -c '\.sql$')"
say "staged $N_STAGED of $N_ALL migrations (step B drop file excluded: $((N_ALL - N_STAGED)))"
say "inbox migrations in the stage:"
ls "$STAGE/supabase/migrations" | grep '_inbox_' | sed 's/^/  /'

# Functions to deploy.
FUNCS="$CORE_FUNCTIONS"
for f in $ALSO; do
  printf '%s' "$f" | grep -Eq '^[a-z][a-z0-9-]*$' || die "bad function name: $f"
  [ -d "$ROOT/supabase/functions/$f" ] || die "no such function: $f"
  case " $FUNCS " in *" $f "*) ;; *) FUNCS="$FUNCS $f" ;; esac
done
if [ -n "$SINCE" ]; then
  git -C "$ROOT" rev-parse --verify "$SINCE^{commit}" >/dev/null 2>&1 || die "unknown git ref for --since: $SINCE"
  CHANGED="$(git -C "$ROOT" diff --name-only "$SINCE" -- supabase/functions | awk -F/ '{print $3}' | sort -u)"
  for f in $CHANGED; do
    [ -d "$ROOT/supabase/functions/$f" ] || continue
    case "$f" in _shared) say "note: _shared changed since $SINCE; redeploy every function that imports it (use --also)"; continue ;; esac
    case " $FUNCS " in *" $f "*) ;; *) FUNCS="$FUNCS $f"; say "changed since $SINCE: $f" ;; esac
  done
fi
say "functions to deploy:"
for f in $FUNCS; do say "  $f"; done

if [ -z "$REF" ]; then
  say
  say "No --project-ref: the supabase CLI was not called. Planned commands:"
  say "  supabase --workdir <stage> link --project-ref <ref>"
  say "  supabase --workdir <stage> migration list --linked"
  say "  supabase --workdir <stage> db push --linked --include-all --dry-run"
  for f in $FUNCS; do say "  supabase --workdir <repo> functions deploy $f --project-ref <ref> --use-api   (--apply only)"; done
  say "  supabase --workdir <stage> db push --linked --include-all   (--apply only)"
  exit 0
fi

command -v supabase >/dev/null 2>&1 || die "supabase CLI not found"
if [ "$APPLY" -eq 1 ]; then
  LINKED=""
  [ -f "$ROOT/supabase/.temp/project-ref" ] && LINKED="$(tr -d '[:space:]' < "$ROOT/supabase/.temp/project-ref")"
  if [ -n "$LINKED" ] && [ "$LINKED" != "$REF" ]; then die "this checkout is linked to $LINKED, not $REF"; fi
fi

say
say "supabase link (staged copy only), migration list, and a dry-run push:"
supabase --workdir "$STAGE" link --project-ref "$REF" || die "link failed"
supabase --workdir "$STAGE" migration list --linked || die "migration list failed"
supabase --workdir "$STAGE" db push --linked --include-all --dry-run || die "the dry run failed"

if [ "$APPLY" -ne 1 ]; then
  say
  say "Dry run complete. Review the plan above; nothing was changed. To apply: add --apply."
  exit 0
fi

# The typed confirmation, from the terminal itself (never from a pipe or an argument).
say
say "About to PUSH the migrations above and DEPLOY: $FUNCS"
say "to project $REF. Type the project ref to continue."
if ! { : </dev/tty; } 2>/dev/null; then die "no interactive terminal for the typed confirmation"; fi
printf 'project ref> ' >/dev/tty
IFS= read -r TYPED </dev/tty || die "no confirmation typed"
[ "$TYPED" = "$REF" ] || die "the typed ref did not match; nothing was changed"

supabase --workdir "$STAGE" db push --linked --include-all || die "db push failed; stop and read the output"
for f in $FUNCS; do
  supabase --workdir "$ROOT" functions deploy "$f" --project-ref "$REF" --use-api || die "deploy of $f failed; stop and read the output"
done
say
say "Applied. Next: bash supabase/scripts/inbox-preflight.sh --project-ref $REF, then the stages in supabase/scripts/inbox-rollout.md."
