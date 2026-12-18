# Smart Inbox runbooks

Status: operator procedures for Smart Inbox Part 1, drafted by S2-17. Each step names the function or script it uses and the file that defines it. Nothing here has been run against a live project: the inbox migrations are not applied to any database (`supabase/ROLLOUT.md`, "Smart Inbox core"), and every production step needs the owner's yes (`BLOCKERS.md` B6).

Conventions:
- Operator calls run as the service role (SQL editor or `psql`) unless a step says JWT or app.
- `<actor>` is the operator's name. `<reason>` is a short code: lower-case letters, digits and underscores (`supabase/scripts/inbox-flags.sql`, header).
- Every operator change is logged to `clearlist_inbox_ops_log` with actor, reason and keys, never content (CONTRACT §16.1).
- Never paste a key, secret or database URL into chat, a file, a commit or shell history (`supabase/scripts/inbox-rollout.md`, "Secrets checklist").

---

## 1. Deploy

**When:** the owner has approved B6 items 1 to 3 for this release (`BLOCKERS.md`).

1. Preflight, read-only: `bash supabase/scripts/inbox-preflight.sh --project-ref <ref>`. It checks the CLI login, that the linked ref matches, the pending inbox migrations, pg_cron, pg_net and Vault, and the secret names.
2. Dry run, which changes nothing: `bash supabase/scripts/inbox-deploy.sh --project-ref <ref>`. Read the plan. Only inbox files may be pending, and the step B drop file must not appear (`inbox-rollout.md`, Order 2; `ROLLOUT.md`, "Review and apply the migration plan").
3. If the plan is not what ROLLOUT lists, stop. ROLLOUT calls an unexpected plan a stop condition.
4. Apply, only after the owner's yes: `bash supabase/scripts/inbox-deploy.sh --project-ref <ref> --apply`, then type the ref at the terminal prompt. The script refuses unless the tree is clean, the branch is expected, and the linked ref matches. Add `--also <function>` or `--since <git-ref>` for changed shared functions.
5. Deploy `inbox-ingest`, `inbox-api` and `inbox-worker` from the same commit (ROLLOUT, "Smart Inbox review follow-ups"). The worker reserves tasks that submit no longer reserves.
6. Set the secrets, enable pg_net, create the Vault secrets and run `supabase/scripts/inbox-cron.sql` (`inbox-rollout.md`, Order 4 and 5). Set the ops caps, then the baseline flags (Order 6).

**Confirm:** re-run `inbox-preflight.sh`; no inbox migration is pending. `select inbox_ops_alerts();` returns `ok` with every flag still off (`inbox-rollout.md`, Stage 0).

**Roll back:** migrations are forward-only, so switch flags and the breaker off instead (runbooks 2 to 4). To roll back a function, deploy the previous commit's function from that commit's checkout with `inbox-deploy.sh --apply --also <name>` (`inbox-rollout.md`, "Rolling back a deploy").

---

## 2. Staged rollout, and rollback per stage

**When:** after the deploy, and at each stage the owner approves (B6 item 7).

1. Run the BASELINE block of `supabase/scripts/inbox-flags.sql` (every flag `off`). It is idempotent and never changes an existing flag.
2. Add testers to `clearlist_inbox_beta_users` (the `--> INSERT` line, one per tester).
3. For one stage only, remove the `--> ` prefix from its lines and run them. Then restore the prefix. Stages run in order. Wait at least a day between stages, and a week before stage 5 (`inbox-rollout.md`, Stages).
4. Watch the signals listed for the stage (below). Use `select * from inbox_queue_health();` and `select inbox_ops_alerts();`.

| Stage | Flags | Watch | Roll back |
| --- | --- | --- | --- |
| 0 Deployed, off | baseline, every flag off | `inbox_ops_alerts()` is `ok`; cron jobs exist | Unschedule block of `inbox-cron.sql` |
| 1 Capture, beta | `ingest`, `channel:ios_share`, `domain:link`, `domain:booking` = `beta` | `inbox_queue_health()`; `dead_letter`, `queue_stale`, `lease_expired`; B2 device checks | `ingest` off |
| 2 AI, beta | `ai`, `domain:receipt`, `domain:recipe` = `beta`; `INBOX_MODEL_MODE=live`; caps set | `inbox_cost_summary(7)`; `spend_daily`, `spend_monthly`, `spend_cap_holds`, `batch_stale`, `overnight_stale` | Runbook 3 (breaker), then `ai` off |
| 3 More channels and domains, beta | remaining `channel:*` and `domain:*` = `beta` | As stage 2, per domain; `inbox_cost_daily(7)` by model and lane | Runbook 5 (`pause:<domain>`) or the channel flag off |
| 4 Everyone | `ingest`, `ai`, `channel:ios_share` = `on` | All alerts; `purge_backlog`; support signals | Back to `beta`, or the switches in runbooks 3 to 5 |
| 5 Auto-filing, last | `auto_file` = `beta`, then `on` | `action.recalled` and undo events in `inbox_events`; duplicate checks | Runbook 4 |

**Confirm each stage:** the watch items stay clean for the wait period before the next stage is run.

---

## 3. Turn AI off (the breaker)

**When:** a provider outage, a cost incident, or bad model output that is still arriving (also runbook 11).

1. Open the breaker: `select public.inbox_set_breaker(true, '<actor>', '<reason>');`. No model call starts; deterministic work goes on (CONTRACT §16.1).
2. To switch AI off for every account through the flag as well: `select public.inbox_set_flag('ai', 'off', '<actor>', '<reason>');` (ROLLOUT, "Smart Inbox operations and retention", operator's switches).

**Confirm:** the answer shows `changed: true`. `inbox_ops_alerts()` shows `breaker_open`. Jobs are deferred, not dead: a deferral uses no attempt (CONTRACT §13, `route`).

**Reopen** once the cause is fixed: `select public.inbox_set_breaker(false, '<actor>', 'resolved');`. Then restore `ai` to its stage value with `inbox_set_flag` (`inbox-flags.sql`, rollback block).

---

## 4. Turn auto-filing off

**When:** a bad automatic filing is found, or any time the owner asks.

1. Switch the flag off: `select public.inbox_set_flag('auto_file', 'off', '<actor>', '<reason>');`. From then on the gate trigger `inbox_actions_auto_file_gate` stores any automatic approval as a proposal (CONTRACT §16.1).
2. Pull back what no device has claimed: `select public.inbox_recall_auto_approved('<actor>', '<reason>');`. It answers `{recalled, more}`. A call recalls at most 1,000 actions; `more` is true when it stopped at that cap, so run it again until `more` is false (checked in the code, S2-18: `20261218110200` `inbox_recall_auto_approved`).
3. Actions already applied are not recalled. Each person undoes theirs in the app (device RPC `inbox_undo`, CONTRACT §11.5). An undo is compensating and does not overwrite later edits (BRIEF §4).

**Confirm:** `action.recalled` events exist in `inbox_events` for each recalled action. `inbox_ops_alerts()` is clean. The `auto_file` flag reads `off`.

---

## 5. Pause a domain

**When:** one domain (booking, receipt, recipe, link, or another domain with a `pause:` key) produces bad results or cost.

1. `select public.inbox_set_flag('pause:<domain>', 'on', '<actor>', '<reason>');`. The seeded keys are `pause:booking`, `pause:receipt`, `pause:recipe` and `pause:link`; any `pause:<domain>` key works (ROLLOUT, "Smart Inbox operations and retention").
2. Effect: `decide` sends the domain to review (reason `domain_paused`), and the worker sends no model request for it, so the import goes to review with no proposal and no charge (CONTRACT §16.1, §13 `route`).

**Confirm:** new imports of that domain end as `needs_review` with `last_error` `domain_paused`. `inbox_cost_daily(1)` shows no new calls for the domain.

**Reopen:** set the flag back to `off`. Flag states are `off`, `beta` and `on`, and for `pause:` keys `on` means paused (CONTRACT §16.1; check: no reopen example is written in the files).

---

## 6. Dead-letter backlog

**When:** the `dead_letter` alert fires (warning from 1 job dead in 24 h, critical from 10; CONTRACT §16.3).

1. Look at the queue and the alerts: `select * from inbox_queue_health();` and `select inbox_ops_alerts();`.
2. List the dead jobs and their errors: `select id, last_error from inbox_jobs where state = 'dead';`. Group by `last_error`. (Columns `state` and `last_error` are used by ROLLOUT's example; check the full column list before use.)
3. Fix the cause first. A 401 or 400 dead-letters at once, and a 429, 5xx or timeout dead-letters after 5 attempts (CONTRACT §13, "Failures"). A 401 often means a secret mismatch (runbook 9).
4. Requeue, 1 to 500 jobs per call: `select public.inbox_requeue_dead(array[<job ids>], '<actor>', '<reason>');`. It answers `{requeued, skipped}`. Requeued jobs are `pending` with attempts reset, and each writes a `job.requeued` event (CONTRACT §16.2).
5. Skipped reasons: `not_found`, `not_dead`, `import_not_failed`, `account_unavailable`, `original_purged` (the file is past retention and cannot be processed again), `already_queued`, `quota_exhausted`, `spend_cap`.

**Confirm:** requeued jobs show `pending` in `inbox_queue_health()`. The `dead_letter` alert clears once the 24-hour window has passed. The `job.requeued` events exist.

**Caution:** PROGRESS (S1-15a row) lists as OPEN that `inbox_requeue_dead` reserves a task eagerly. On a Free account a requeue can therefore hold an import as `quota_held`. Check the account's tasks first.

---

## 7. Storage purge backlog

**When:** the `purge_backlog` alert fires (warning when an item has waited over an hour, critical over a day; CONTRACT §16.3).

1. Normal path: each instant pass of `inbox-worker` drains `inbox_storage_purge` after its jobs (CONTRACT §16.4). Check the instant job is scheduled with the read-only query in `supabase/scripts/inbox-cron.sql`: `SELECT jobname, schedule, active FROM cron.job WHERE jobname LIKE 'inbox-%' OR jobname LIKE 'clearlist-inbox-%' ORDER BY jobname;`.
2. Manual drain, only if the worker path is down (service role):
   - `SELECT * FROM inbox_purge_claim(100);` (1 to 1,000). A claim older than 10 minutes is taken again.
   - Remove the returned paths from the `inbox-private` bucket through the Storage API.
   - `SELECT inbox_purge_done(ARRAY[<removed paths>]);` It answers the rows deleted (CONTRACT §16.4).

**Confirm:** `purge_backlog` clears, and the removed paths are gone from `inbox_storage_purge`.

**Note:** a failure at any step only delays removal. The database cannot delete bytes, which is why the queue exists (CONTRACT §16.4).

---

## 8. Cost spike

**When:** `spend_daily` or `spend_monthly` reaches 80% (warning) or 100% (critical), or the cost per success rises (CONTRACT §16.3).

1. Find where the spend is: `select * from inbox_cost_daily(7);` (by day, model, lane and mode; a running call counts at its maximum).
2. Compare the effective cost: `select * from inbox_cost_summary(7);`, column `cost_per_success_micro_usd`. Also read `held_spend_cap` and `held_quota`.
3. Check the alerts and the queue: `select inbox_ops_alerts();` (`overnight_stale`, `batch_stale`, `spend_cap_holds`) and `select * from inbox_queue_health();`.
4. Compare with the plan: a typical Pro user is about 3.5p a task, the worst case is 40 tasks at 70p a month, the per-task ceiling is 2.5p instant and 1.25p overnight (PLAN §5).
5. Contain, quickest first:
   - breaker on (runbook 3);
   - pause the domain that costs most (runbook 5);
   - `ai` off (runbook 3).
6. Caps: the global caps are on the row `clearlist_inbox_ops` (`global_daily_cap_pence`, `global_monthly_cap_pence`, `usd_per_gbp`). Change them only to values the owner has approved (B6 item 5). Do not raise them to clear holds without that approval.
7. Provider side: the key's monthly spend limit in the Anthropic console is set on its own workspace (ROLLOUT, "Anthropic spend limit"). That key is shared with receipt scans and trip-ai, so that limit covers them too.

**Confirm:** `spend_daily` is back under 80% for the window. `cost_per_success_micro_usd` is back in range. No spend alert remains in `inbox_ops_alerts()`.

---

## 9. Rotate the worker secrets

**When:** after an exposure, or when someone with access leaves. **Owner question:** how often should the secrets be rotated on a schedule? No schedule is set in the repository.

The same value sits in four places: the function secret `INBOX_WORKER_SECRET` (read by `inbox-worker`, `inbox-ingest` and `inbox-api`) and the Vault secret `inbox_worker_secret` (read by `clearlist_inbox_kick`). Rotate both together. The cron lanes have their own pair, `INBOX_CRON_SECRET` and the Vault secret `inbox_cron_secret` (S1-M2 (3), built; it must differ from the worker secret, and the worker refuses the batch lanes when the two are equal). Rotate that pair the same way, with its own names.

1. Make the new value and set the function secret with the recipe in `inbox-rollout.md` ("The recipe for the two shared secrets"): the value goes through the environment and stdin only, never an argument. `export S="$(openssl rand -hex 32)"; printf 'INBOX_WORKER_SECRET=%s\n' "$S" | supabase secrets set --env-file /dev/stdin --project-ref <ref>`. (The older step list in ROLLOUT, "Rotating the worker secret", is the same order of steps; use this recipe's form for the value.)
2. In the same minute, update Vault with the same `\bind` form, so the value is a parameter and never part of the statement text: in `psql -X -q -v ON_ERROR_STOP=1 -o /dev/null`, `\set s `printenv S`` then `select vault.update_secret((select id from vault.secrets where name = 'inbox_worker_secret'), $1) \bind :s \g`, then `unset S`. The `\bind` form is the one `inbox-rollout.md` uses for `vault.create_secret`; no staging project exists to run the update against a real Vault (B3), so try it there first if one is made.
3. A pass that starts with the old value in the gap only delays work (ROLLOUT, "Rotating the worker secret").

**Confirm:** the next minute's `inbox-worker-instant` call answers 202 in `net._http_response`. A capture's kick logs `inbox-kick` `sent` (ROLLOUT). A 401 from the worker means the two values differ (CONTRACT §13, "Entry").

**Model key:** set with `supabase secrets set ANTHROPIC_API_KEY` (`inbox-rollout.md`). After the new key is live, the owner revokes the old one in the Anthropic console (an owner action in Anthropic's own console; nothing in the repository can do it).

**A stolen capture key:** the owner revokes it (device RPC `inbox_revoke_capture_key`, PLAN §6). An operator revokes it as the service role: `update public.inbox_capture_keys set revoked_at = now() where id = '<key id>' and revoked_at is null;`. `inbox_resolve_capture_key` refuses a key with `revoked_at` set (`20261218120000`), so it gets the same 401 at once. The user's RPC also writes the event `capture_key.revoked`; the direct update doesn't, so note it in the incident record. To stop a whole account's keys, run the same update with `where owner_id = '<user>'`.

---

## 10. User data export or deletion request

**Export.**
1. The user exports in the app (S2-14 Settings), or calls `inbox-api` with `{"op":"export","cursor"?,"limit"?}` and their JWT, or the `inbox_export(p_cursor, p_limit)` RPC (CONTRACT §16.5). The limit is 1 to 100, default 25.
2. Pass `cursor` back while `more` is true.
3. Originals come as signed URLs for 600 seconds. Download each one at once into the export file (CONTRACT §16.5).
4. For an operator-run request, the service twin `inbox_export_for(p_owner, p_cursor, p_limit)` returns the same page (CONTRACT §16.5). **Owner question:** how should an operator-run export be delivered to the person (the channel, and how the person's identity is confirmed first)? The repository defines neither.

Left out of an export: secrets (a capture key's hash) and the keyed reference hashes (CONTRACT §16.5).

**Confirm:** pages run until `more` is false. The first page records `export.requested`.

**Deletion.**
1. Account deletion uses the existing `delete-account` function. Every inbox table cascades from `auth.users`, and `clearlist_deletion_storage` removes the account's `inbox-private` prefix (PLAN §2; ROLLOUT, "Smart Inbox core"). Queue rows cascade (CONTRACT §16.4).
2. A single import: the user dismisses it (`inbox_dismiss_import`, CONTRACT §11.8). Its retention clock then starts. Originals and bodies go when retention ends (CONTRACT §16.4). There is no operator per-import delete: the only deletes are the user's (`inbox_dismiss_import`, `inbox_delete_my_data`) and account deletion. Whether one is needed is `PRIVACY_REVIEW.md` open question 6.
3. Retention 0 means the original is deleted by the next hourly retention pass after the import ends (CONTRACT §16.4).

**Confirm:** no inbox rows remain for the account (`select count(*) from inbox_imports where owner_id = '<user>'`; every inbox table names its owner `owner_id`, the ledger tables `user_id`). The account's prefix is empty in `inbox-private` (objects live at `<owner_id>/<import_id>/<id>`; `select count(*) from storage.objects where bucket_id = 'inbox-private' and name like '<user>/%'` answers 0 once the purge queue has drained, which the worker does each pass). Capture keys for a deleting account get 401 (SECURITY_REVIEW_S1, "Checked and sound").

---

## 11. A model returned bad data

**When:** a wrong field, a wrong filing or a bad action is found in review or reported.

1. Stop it spreading: breaker on (runbook 3) if the faults continue; `auto_file` off and recall (runbook 4); pause the domain (runbook 5).
2. Scope it with ids and counts, not content. Use `inbox_events` (column `event`: `action.recalled`, `worker.processed`) and `inbox_actions` filtered to the automatic policy (`policy = 'auto'`). Worker logs hold codes and counts only (CONTRACT §13). Reading an import's content is a service-role act. **Owner question:** under what rule may an operator read an import's content during an incident, and who is logged? No access rule is defined in the repository (`PRIVACY_REVIEW.md` open question 5); until one is set, do not read content.
3. Tell the people concerned. They undo applied actions in the app (`inbox_undo`, CONTRACT §11.5). **Owner question:** what should support tell the people concerned? No support wording exists in the repository.
4. Fix the cause: prompt, schema, adapter or rule. If a learned rule caused it, the user can disable it in Learned Rules (S2-02).
5. Requeue the affected jobs only after the fix (runbook 6).
6. Keep `auto_file` off until the benchmark gates have been measured again (BENCHMARK, "Measured gates the live run must meet").

**Confirm:** no new automatic approvals in the affected window. The scoped set matches what was recalled. A repeat recall answers `recalled: 0`.

---

## 12. Backup and restore

The inbox files do not define their own backup or restore procedure. Use `supabase/ROLLOUT.md` for:

- **Before any push:** confirm the project identity and that "an appropriate backup exists" (ROLLOUT, "Review and apply the migration plan").
- **Restore drill:** "a full local Supabase and hosted staging restore drill remains separate" (ROLLOUT, "Verify locally"). Managed upgrade and restore verification must be coordinated separately; none was done (ROLLOUT, "Verify the managed PostgreSQL patch rollout").
- **Rollback:** flags, breaker and function redeploys, not table drops (`inbox-rollout.md`, "Rolling back a deploy").
- **Step B** (the legacy-table drop) is a separate destructive push that waits for the legacy export (ROLLOUT, "Step B"). Do not bundle it with the inbox push.

Open for a restore, and only Supabase or a staging drill can answer it: whether a database restore brings back `inbox-private` objects (Storage objects are files held apart from the database), and whether a restore to before a purge would re-create rows whose originals are gone. **Owner question:** ask Supabase, or run a drill on a staging project (B3), before relying on either. If a restore does bring back purged rows, run `select public.inbox_retention_purge();` once afterwards so retention is applied to them (it runs hourly anyway).
