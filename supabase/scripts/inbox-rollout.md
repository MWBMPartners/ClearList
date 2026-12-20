# Smart Inbox rollout, rollback and secrets checklist

Staged, dry-run-first deploy of the Smart Inbox (batches S1-01 to S2-15). It follows `supabase/ROLLOUT.md` ("Step A"); the
owner approves each production step separately (`docs/universal-inbox/BLOCKERS.md` B6). Nothing here contains a secret value.

| File | What it does |
| --- | --- |
| `inbox-preflight.sh` | Read-only: CLI version and login, linked ref, pending inbox migrations, pg_cron, pg_net and Vault, secret names. |
| `inbox-deploy.sh` | Stages the migrations without the step B drop file, dry-runs `db push`, lists the functions. `--apply` plus `--project-ref` plus a typed ref to change anything. |
| `inbox-cron.sql` | The six pg_cron jobs (worker kicks through pg_net, sweep, retention, rule sweep), with an unschedule block. |
| `inbox-flags.sql` | Baseline (every flag off) and the staged flag changes, with rollbacks. |

## Order

1. `bash supabase/scripts/inbox-preflight.sh --project-ref <ref>`.
2. `bash supabase/scripts/inbox-deploy.sh --project-ref <ref>` (dry run). Read the plan: only inbox files should be pending, and the drop file is never in it.
3. Owner approval (B6 items 1 to 3), then the same command with `--apply`; type the ref when asked. It pushes the migrations and deploys `inbox-ingest`, `inbox-api` and `inbox-worker` with `--use-api`. Add `--also <function>` or `--since <git-ref>` for changed shared functions.
4. Create the `inbox-private` bucket if the migration did not (B6 item 2) and set the secrets below.
5. Enable pg_net, create the Vault secrets (`inbox_worker_url`, `inbox_cron_secret`, `inbox_worker_secret`), run `inbox-cron.sql` (B6 item 4).
6. Set the ops caps (below), then `inbox-flags.sql` baseline and stage 1 onwards (B6 items 5 to 7).

## Secrets checklist

Never paste a value into chat, a file, a commit or a shell history. Generate and set in one command so the value is never echoed:

| Name | Where | How |
| --- | --- | --- |
| `INBOX_WORKER_SECRET` and `inbox_worker_secret` (its Vault twin) | Function secret (read by `inbox-worker`, `inbox-ingest`, `inbox-api`: the kick secret) and Vault (read by `clearlist_inbox_kick` only until `inbox_cron_secret` exists). The two must be equal. Once `INBOX_CRON_SECRET` is set on the worker, this one starts `instant` passes only. | Generate once and send it straight to both places with the recipe under this table (no echo, nothing on a command line). Or paste into the dashboard (Project settings, Vault). Rotate both together. |
| `INBOX_CRON_SECRET` and `inbox_cron_secret` (its Vault twin) | Function secret (read by `inbox-worker` only: set it on the project, `inbox-ingest` and `inbox-api` never use it) and Vault (read by `clearlist_inbox_kick`). The two must be equal, and different from the worker secret. | The same recipe with a new value and the names `INBOX_CRON_SECRET` and `inbox_cron_secret`. Set the function secret first, then the Vault one (a cron call made in the gap only delays work). Until both exist the old single secret is accepted for every mode, so rolling this out in two steps is safe; rotate with `vault.update_secret`. A leaked ingest or api secret then can't start the batch lanes. |
| `INBOX_REF_KEY` | Function secret (read by `inbox-worker` only) | The HMAC key of reconciliation's reference hashes (P1-L14): at least 32 characters, never stored anywhere else. Without it the worker answers 503 to every call. Generate and set it in one step so the value is never echoed: `printf 'INBOX_REF_KEY=%s\n' "$(openssl rand -hex 32)" \| supabase secrets set --env-file /dev/stdin --project-ref <ref>`. Rotating it changes every hash, so rotate only with a re-key of `inbox_entity_refs` (or while the inbox is empty). |
| `inbox_worker_url` | Vault | Not secret, but kept beside the other: `https://<ref>.supabase.co/functions/v1/inbox-worker`. |
| `ANTHROPIC_API_KEY` | Function secret | Only for `INBOX_MODEL_MODE=live`. Have it in your shell environment (not typed on a command line), then `printf 'ANTHROPIC_API_KEY=%s\n' "$ANTHROPIC_API_KEY" \| supabase secrets set --env-file /dev/stdin --project-ref <ref>`. Use a key with a spend limit set in the Anthropic console (budget B4). |
| `INBOX_MODEL_MODE` | Function secret | Unset or anything but `live` means the simulated client (no charge, everything goes to review). `live` only at stage 2, after the caps. |
| Budget caps | Database row `clearlist_inbox_ops`, not a function secret | Owner-approved values only (B6 item 5): `update public.clearlist_inbox_ops set usd_per_gbp = <rate>, global_daily_cap_pence = <pence>, global_monthly_cap_pence = <pence>;`. Defaults are 0, which blocks every model call. Per-account caps come from the plan tiers. |

**The recipe for the two shared secrets** (needs psql 16 or later; the connection comes from `PGSERVICE`, or `PGHOST`, `PGUSER`, `PGPASSWORD` and `PGDATABASE`, in your environment, never from an argument). The value goes through the environment and stdin only, so `ps` never shows it. `\bind` sends it to Postgres as a parameter, so a failing rerun never writes it into the Postgres error log either (a statement with the value written into it would):

```bash
export S="$(openssl rand -hex 32)"          # use INBOX_WORKER_SECRET / inbox_worker_secret, then INBOX_CRON_SECRET / inbox_cron_secret
printf 'INBOX_WORKER_SECRET=%s\n' "$S" | supabase secrets set --env-file /dev/stdin --project-ref <ref>
psql -X -q -v ON_ERROR_STOP=1 -o /dev/null <<'SQL'
\set s `printenv S`
select vault.create_secret($1, 'inbox_worker_secret') \bind :s \g
SQL
unset S
```

The cron secret must differ from the worker secret: the worker refuses the batch lanes when the two are equal, and `inbox-preflight.sh` blocks on it (it compares the digests and prints neither).

`inbox-preflight.sh` reports which of these names are set (names only).

## Stages

Each stage is one block of `inbox-flags.sql`. Wait at least a day (stage 5: a week) with clean signals before the next.

| Stage | Flags | Watch (service role, CONTRACT section 16.3) | Rollback |
| --- | --- | --- | --- |
| 0 Deployed, off | baseline: every flag off | `inbox_ops_alerts()` is `ok`; the cron jobs exist (`inbox-cron.sql` read-only query) | Unschedule block of `inbox-cron.sql`; nothing else is live. |
| 1 Capture, beta only | `ingest`, `channel:ios_share`, `domain:link`, `domain:booking` = `beta`, plus testers in `clearlist_inbox_beta_users` | `inbox_queue_health()` (nothing stale), `dead_letter`, `queue_stale`, `lease_expired` alerts; physical-device checks B2 | `ingest` off (new captures refused, existing app features untouched). |
| 2 AI, beta only | `ai`, `domain:receipt`, `domain:recipe` = `beta`; `INBOX_MODEL_MODE=live`; caps set | `inbox_cost_summary(7)` (`cost_per_success_micro_usd`, `held_*`), `spend_daily`, `spend_monthly`, `spend_cap_holds`, `batch_stale`, `overnight_stale` | `inbox_set_breaker(true, ...)` stops model calls at once; then `ai` off. |
| 3 More channels and domains, beta | the remaining `channel:*` and `domain:*` = `beta` | The same, per domain; `inbox_cost_daily(7)` by model and lane | `pause:<domain>` on (review only) or the channel flag off. |
| 4 Everyone | `ingest`, `ai`, `channel:ios_share` = `on` | All alerts; `purge_backlog`; support signals | Back to `beta`, or the kill switches below. |
| 5 Auto-filing, last | `auto_file` = `beta`, then `on`; needs the benchmark thresholds (D6) and each user's opt-in | Recalls and undos in `inbox_events`, `inbox_ops_alerts()`, duplicate-record checks | `auto_file` off, then `inbox_recall_auto_approved(...)` (pulls back approvals no device has claimed; applied ones can be undone by the person). |

## Kill switches (run as the service role)

- Stop all model calls now: `select public.inbox_set_breaker(true, 'operator', 'incident');` Reopen: `select public.inbox_set_breaker(false, 'operator', 'resolved');`
- Stop auto-filing: `select public.inbox_set_flag('auto_file', 'off', 'operator', 'incident');` then `select public.inbox_recall_auto_approved('operator', 'incident');`
- Stop one domain filing automatically: `inbox_set_flag('pause:<domain>', 'on', ...)`. One channel: `inbox_set_flag('channel:<channel>', 'off', ...)`.
- Stop the whole inbox: `inbox_set_flag('ingest', 'off', ...)`. The rest of the app keeps working.
- Stop the worker running: the unschedule block of `inbox-cron.sql`. Queued work waits; nothing is lost.
- Dead jobs: `inbox_requeue_dead(array[<job ids>], 'operator', 'incident_fixed')`.

Every change is written to `clearlist_inbox_ops_log` (actor, reason code, keys, counts; never content).

## Rolling back a deploy

Migrations are forward-only: roll back by switching flags and the breaker off, not by dropping tables. Functions roll back by deploying the previous commit's function with `inbox-deploy.sh --apply --also <name>` from that commit's checkout. Backups and restore follow `supabase/ROLLOUT.md`.
