# Backend release runbook

These are operator commands, not a record of actions already taken. The lead
verified the target project and read-only migration plan. Do not print secret
values, commit credential files, or use the bootstrap to repair production.

## Verify locally

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test --test-concurrency=1 supabase/tests/*.test.mjs
node --test proxy/*.test.mjs
deno check --frozen --config supabase/functions/deno.json supabase/functions/{parse-receipt,join,delete-account,parse-natural-language,collab-notify}/index.ts
npm test --prefix web && npm run build --prefix web
python3 supabase/bootstrap/bootstrap.py --emit-sql /tmp/clearlist-bootstrap.sql
# On a separately initialized empty local Supabase platform, set the localhost
# URL in CLEARLIST_BOOTSTRAP_DATABASE_URL, then:
python3 supabase/bootstrap/bootstrap.py --apply-local
```

The snapshot includes no user data. A full local Supabase and hosted staging
restore drill remains separate from the passing embedded PostgreSQL fixture.

## Verify the managed PostgreSQL patch rollout

The observed live version was `17.6.1.084`. Before go-live, confirm Supabase's
17.11 rollout status and review its [compatibility notice](https://supabase.com/changelog/postgres-15-19-17-11-breaking-changes).
Its dashboard upgrade availability is scheduled for 28 September 2026. The
recorded version alone does not demonstrate an application exploit. Recovered
schema/extensions show no `ltree`, `btree_gist` or legacy PGP cipher usage;
the read-only custom-operator check returned zero unexpected operators. Review
the applicable notice detections again against the deployment-time state.
Empty detection results require no application compatibility changes. Coordinate
any managed upgrade and restore verification separately; none was performed here.

## Review and apply the migration plan

Verify CLI project identity is `awflqeelefizohkgcopn` and an appropriate backup
exists. Review the pending SQL and use `--include-all` because two new patch
filenames precede migrations already present in remote history.

```sh
supabase migration list --linked
supabase db push --linked --include-all --dry-run
# Expected, exactly these seven files:
#   20260926081115_drop_unused_share_list
#   20260926081816_bound_receipt_scan_attempts
#   20260926182918_account_deletion_lifecycle
#   20260926190855_guard_deleting_account_rpc_access
#   20260927100000_revoke_client_ddl_privileges
#   20260927100100_index_cleanup_and_quota_index
#   20260927100200_bound_shared_text_and_activity_names
# After reviewing that concrete plan:
supabase db push --linked --include-all
```

Never rename or repair already-applied historical migrations. An unexpected
plan is a stop condition. The earlier read-only plan contained the first four
(then named `..._guard_share_list_existing_ownership` for 081115; that file was
never applied and now only drops the unused RPC). The three `20260927` files
were added locally afterwards, so re-run the dry run. Test target-specific
RLS/invite/deletion behavior in staging before the production application step.

### Client DDL privileges and stray triggers (run before and after the push)

Live grants let `anon`/`authenticated` call `create_updated_at_trigger(text)`
and hold TRIGGER/TRUNCATE/REFERENCES on every public table, so a client could
attach triggers. `20260927100000` drops the macro, revokes those privileges
(including default privileges for future tables) and drops any `set_updated_at`
trigger on a table without an `updated_at` column, logging a WARNING for each.
Check the live catalog read-only before the push (to detect prior abuse) and
after it:

```sql
SELECT c.relname, t.tgname, p.proname
FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_proc p ON p.oid = t.tgfoid
WHERE n.nspname = 'public' AND NOT t.tgisinternal
  AND (t.tgname LIKE 'trg\_%\_updated\_at' OR p.proname = 'set_updated_at')
ORDER BY 1, 2;
-- Expected exactly one trg_<table>_updated_at -> set_updated_at row for each of:
-- clearlist_profiles, frequently_bought_together, grocery_lists, item_variants,
-- list_items, purchase_history, purchase_items, recipes.

SELECT table_name, grantee, privilege_type FROM information_schema.role_table_grants
WHERE table_schema = 'public' AND grantee IN ('anon', 'authenticated')
  AND privilege_type IN ('TRIGGER', 'TRUNCATE', 'REFERENCES');
-- Expected after the push: zero rows.
```

Any other row before the push is a stray, client-created trigger: record it,
review auth/API logs for the creating request, and confirm the push removed it
(or drop it manually after review if it is on a table that has `updated_at`,
e.g. `shared_list_spending`, which the migration deliberately leaves alone).

### Text bounds

`20260927100200` adds `NOT VALID` length checks (item/list names 1,000; notes
10,000; activity/display names 200) and derives `list_activity.user_name` from
the author's profile. Existing rows are not rescanned, but an update to an
over-long existing row fails. Before the push, count violators read-only:

```sql
SELECT (SELECT count(*) FROM list_items WHERE char_length(name) > 1000 OR char_length(notes) > 10000) AS items,
       (SELECT count(*) FROM grocery_lists WHERE char_length(name) > 1000) AS lists,
       (SELECT count(*) FROM list_activity WHERE char_length(user_name) > 200 OR char_length(item_name) > 1000) AS activity,
       (SELECT count(*) FROM list_shares WHERE char_length(display_name) > 200) AS shares,
       (SELECT count(*) FROM clearlist_profiles WHERE char_length(display_name) > 200) AS profiles;
```

Any non-zero count is a stop condition: a `NOT VALID` check still rejects every
later UPDATE of an over-long row, including collaborator edits and the
account-deletion handover (`clearlist_handover_shared_items`), which would then
fail on every retry. Review and shorten those rows with the service role before
the push. If all are zero, `ALTER TABLE ... VALIDATE CONSTRAINT ...` may follow
later.

## Configure Apple and deploy

Set a protected local environment file outside the checkout with the server-only
values `APPLE_CLIENT_ID`, `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_PRIVATE_KEY`.
The private key is the Apple `.p8` contents. Native client ID must match the
configured Supabase Apple provider. As a rotation-sensitive fallback,
`APPLE_CLIENT_SECRET` may replace team/key/private key if it matches that client
ID and remains unexpired. Do not retrieve or echo a provider secret in logs.
The live Edge-function secret store currently lacks these Apple revocation
credentials. Apple sign-in itself is enabled; reading its provider configuration
did not recover a usable native client-secret JWT.

```sh
# CLEARLIST_APPLE_ENV_FILE points at that existing protected file; no values
# appear in shell history. CLI parsing must preserve multiline key contents.
supabase secrets set --project-ref awflqeelefizohkgcopn --env-file "$CLEARLIST_APPLE_ENV_FILE"
# Deploy immediately after the db push. The push drops reserve_receipt_scan,
# which the currently deployed parse-receipt may still call: until the new
# version is live, receipt scans fail closed with 500 (no provider call).
# The new delete-account calls clearlist_handover_shared_items, created by
# the push. Shared helpers in functions/_shared are bundled on deploy.
supabase functions deploy parse-receipt --project-ref awflqeelefizohkgcopn
supabase functions deploy join --project-ref awflqeelefizohkgcopn
supabase functions deploy delete-account --project-ref awflqeelefizohkgcopn
supabase functions deploy parse-natural-language --project-ref awflqeelefizohkgcopn
supabase functions deploy collab-notify --project-ref awflqeelefizohkgcopn
```

Use the checked-in gateway configuration: receipt and retired routes require
JWTs; public join and deletion retries do not use gateway JWT verification.
Deletion internally authorizes all new requests with server getUser and Apple
proof. Confirm deployed configuration matches; do not enable gateway checking
on deletion because expired original-bearer retries must reach the handler.

## Smoke and lifecycle checks

- An unauthenticated receipt request must fail 401 before a paid provider call.
- An unauthenticated deletion POST must fail 401 without removing data.
- A legacy `/functions/v1/join?token=…` link must 302 to
  `https://clearl1st.mwbm.io/join?token=…` (no/invalid token: `/join`), and
  private list rows must remain inaccessible before authentication/membership.
- A receipt request from an account with a pending deletion must fail 403
  "Account unavailable" before a paid provider call.
- Call retired Edge routes with a disposable valid staging JWT: expect 410 and
  no work. If the legacy Cloudflare Worker exists, deploy its retirement with
  the appropriate Worker account and confirm 410; remove obsolete provider
  secrets afterward. No configured live Worker identity was recovered here.
- In staging, verify Apple matching/wrong identity, revoked authorization,
  failed provider/storage cleanup, network-loss retry, expired original bearer,
  app relaunch recovery and eventual removal of Auth users/storage/owned rows.
  Test with disposable accounts and data only. Verify other accounts survive,
  and that items a deleted collaborator added to another owner's shared list
  remain (now owned by the list owner) and reach other members' delta pulls.
- Verify real simultaneous invite redemption yields one successful use, and
  editor/viewer/revoked access behaves as in embedded regression tests.
- Verify backups and a restore in an isolated environment, realtime publication
  delivery and app account-switch isolation on physical Apple devices.

Configure website release URL and pinned SFTP host keys separately per
[web/README.md](../web/README.md). Neither placeholder URLs nor absent Apple
credentials are release-ready. Repository branch-rule protection requires a
repository administrator; access for this session is not administrative.
