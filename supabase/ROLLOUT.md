# Backend release runbook

> **URGENT: live exposure until step A below is deployed.** On the live
> database today:
>
> - any signed-in user (anyone with Sign in with Apple) can read every
>   `clearlist_profiles` row: all users' emails, display names and preferences.
>   Closed by `20260926182918_account_deletion_lifecycle` (owner-only read).
> - any member of a shared list, viewers included, can post activity under any
>   name (e.g. "Owner … deleted Everything"). Closed by
>   `20260927100200_bound_shared_text_and_activity_names` (the author name comes
>   from the author's profile).
> - an unused invite link that outlives Stop Sharing lets whoever holds it join
>   the list and read/edit it. Closed by
>   `20260927100300_accept_invite_requires_sharing_owner`.
>
> None of these fixes needs the legacy-table export. Push the non-destructive
> set (step A) now; only the table drop (step B) waits for the export. Evidence:
> `supabase/tests/full-schema.test.mjs` ("rollout order", "R2-J3-04").

These are operator commands, not a record of actions already taken. The lead
verified the target project and read-only migration plan. Do not print secret
values, commit credential files, or use the bootstrap to repair production.

## Verify locally

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test --test-concurrency=1 supabase/tests/*.test.mjs
node --test proxy/*.test.mjs
deno check --frozen --config supabase/functions/deno.json supabase/functions/{parse-receipt,redeem-scan-pack,join,delete-account,parse-natural-language,collab-notify}/index.ts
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

Pending migrations go out in two pushes. Step A (twelve files, no table drops)
closes the live exposures above and goes out now. Step B, the one destructive
file, waits for the legacy-table export. Three step A files sort after the drop
(`20261011120000`, `20261014120000`, `20261016120000`), so production applies
them before it while a version-order bootstrap applies them after it; that is
safe because the drop touches only the 13 legacy tables, 5 views and
`sync_recipe_save_count()`, which no step A file references. The "rollout order" test fails if a pending
file is missing from the step A list below (in version order), or if a file
sorting after the drop references anything it removes.

Before either push: verify CLI project identity is `awflqeelefizohkgcopn` and
an appropriate backup exists. Review the pending SQL. `--include-all` is
required because pending filenames precede migrations already in remote
history. Never rename or repair already-applied historical migrations. An
unexpected plan is a stop condition. Test RLS/invite/deletion behavior in
staging before each production step.

### Step A: non-destructive set (push now)

Run the "Text bounds" and "Client DDL privileges" pre-checks below first. The
Supabase CLI has no per-file exclude, so push from a staged copy of the
migrations folder without the drop file (the checkout is not modified):

```sh
CLEARLIST_STAGE="$(mktemp -d)"
mkdir -p "$CLEARLIST_STAGE/supabase"
cp supabase/config.toml "$CLEARLIST_STAGE/supabase/"
cp -R supabase/migrations "$CLEARLIST_STAGE/supabase/"
rm "$CLEARLIST_STAGE/supabase/migrations/20260927200000_drop_unused_legacy_schema.sql"
supabase --workdir "$CLEARLIST_STAGE" link --project-ref awflqeelefizohkgcopn
supabase --workdir "$CLEARLIST_STAGE" migration list --linked
supabase --workdir "$CLEARLIST_STAGE" db push --linked --include-all --dry-run
# Expected, exactly these twelve files, in this order:
#   20260926081115_drop_unused_share_list
#   20260926081816_bound_receipt_scan_attempts
#   20260926182918_account_deletion_lifecycle
#   20260926190855_guard_deleting_account_rpc_access
#   20260927100000_revoke_client_ddl_privileges
#   20260927100100_index_cleanup_and_quota_index
#   20260927100200_bound_shared_text_and_activity_names
#   20260927100300_accept_invite_requires_sharing_owner
#   20260927100400_server_invite_expiry
#   20261011120000_strengthen_invite_token_entropy
#   20261014120000_list_item_attribution
#   20261016120000_receipt_scan_billing
supabase --workdir "$CLEARLIST_STAGE" db push --linked --include-all
rm -rf "$CLEARLIST_STAGE"
```

Then immediately deploy the Edge functions ("Configure Apple and deploy"
below): step A drops `reserve_receipt_scan`, which the currently deployed
parse-receipt may still call, and creates the RPCs the new parse-receipt,
redeem-scan-pack and delete-account call. Run the post-push checks of "Client DDL privileges". Then
confirm the exposures are closed, signed in as a disposable staging user who
shares no list: `GET /rest/v1/clearlist_profiles?select=id` returns only that
user's row.

Compatibility: apps already in use keep working. They read only their own
profile, the activity author name is overwritten server-side, invites are
always created after the owner's membership row (so 20260927100300 never
rejects a live share), and the expiry they send is replaced by the server's
7 days (20260927100400). Builds from the next release also stop Stop Sharing
when the invite DELETE fails, instead of leaving links behind.
`20261014120000` takes each new shared item's `added_by` ("Added … by Sam")
from the adder's own profile and freezes it for end users; older apps never
send `added_by`, so they are unaffected. Its backfill names every live item
after the profile of the user who inserted it and bumps `updated_at`, so the
next delta pull on each device downloads those rows once (expect one realtime
UPDATE per backfilled row). Items handed to a list owner by an account
deletion (`clearlist_handover_shared_items`) are attributed to that owner.
`20261016120000` adds receipt-scan billing (30 free AI scans per UTC calendar
month, then purchased scan credits; see "In-App Purchase setup" below). It
creates three service-only tables and RPCs and adds a nullable
`clearlist_api_usage.scan_source` column; it changes no existing rows, and
this month's earlier scans count toward the free allowance. It keeps
`reserve_receipt_scan_attempt` (same per-user lock) so a parse-receipt deployed
from an earlier checkout cannot race the new one; nothing here calls it, and
it can be dropped once the new parse-receipt is live. Older app builds keep
working: the 200 body still has `scansUsedToday` (now this month's AI scans)
and `scansRemaining` (free left plus credits), and the new 402 shows them its
`error` text. They cannot buy scan packs; on-device OCR stays free.

### Step B: legacy-table drop (export-gated)

**STOP. Do not push step B until "Export the legacy tables" below is
complete**: the file permanently drops 13 tables and 5 views. After that export,
from the normal checkout:

```sh
supabase migration list --linked
supabase db push --linked --include-all --dry-run
# Expected, exactly this one file:
#   20260927200000_drop_unused_legacy_schema
supabase db push --linked --include-all
```

History: the earlier read-only plan contained the first four step A files (then
named `..._guard_share_list_existing_ownership` for 081115; that file was never
applied and now only drops the unused RPC). The `20260927` files were added
locally afterwards, so re-run each dry run.

### Export the legacy tables (mandatory; blocks step B)

`20260927200000_drop_unused_legacy_schema` drops `budget_history`,
`frequently_bought_together`, `household_members`, `item_variants`,
`purchase_history`, `purchase_items`, `receipt_scan_log`, `recipe_saves`,
`shared_item_comments`, `shared_list_activity`, `shared_list_presence`,
`shared_list_spending`, `shared_lists`, the views `item_purchase_frequency`,
`item_store_prices`, `monthly_item_prices`, `user_spending_summary`,
`user_top_items`, and the orphaned trigger function `sync_recipe_save_count()`.
Nothing in the app, website or Edge functions uses them (evidence in
[BACKEND_REVIEW.md](BACKEND_REVIEW.md)), but they may hold user rows. The
export contains personal data (names, receipts, device tokens): keep it outside
the checkout and any synced folder, owner-only, on an encrypted volume. Use
PostgreSQL 17 client tools and the project's `postgres` connection string
(Dashboard → Connect; direct or session pooler), entered without echo:

```sh
umask 077
export CLEARLIST_DROP_EXPORT="$HOME/clearlist-private/legacy-schema-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$CLEARLIST_DROP_EXPORT"
read -rs CLEARLIST_DB_URL && export CLEARLIST_DB_URL   # not echoed, not in history
pg_dump --version                                      # must be 17.x

# 1. Exact row count and latest write per table (read-only). It aborts if the
#    role is subject to RLS, which would filter both counts and the dump.
psql "$CLEARLIST_DB_URL" --no-psqlrc --quiet -v ON_ERROR_STOP=1 --csv \
  -f supabase/rollout/drop-unused-schema-counts.sql > "$CLEARLIST_DROP_EXPORT/row-counts.csv"

# 2. Schema and data of every dropped table and view (restorable archive).
pg_dump "$CLEARLIST_DB_URL" --format=custom --no-owner --no-privileges \
  --table=public.budget_history --table=public.frequently_bought_together \
  --table=public.household_members --table=public.item_variants \
  --table=public.purchase_history --table=public.purchase_items \
  --table=public.receipt_scan_log --table=public.recipe_saves \
  --table=public.shared_item_comments --table=public.shared_list_activity \
  --table=public.shared_list_presence --table=public.shared_list_spending \
  --table=public.shared_lists --table=public.item_purchase_frequency \
  --table=public.item_store_prices --table=public.monthly_item_prices \
  --table=public.user_spending_summary --table=public.user_top_items \
  --file="$CLEARLIST_DROP_EXPORT/legacy-schema.dump"

# 3. The dropped trigger function (pg_dump --table does not include functions).
psql "$CLEARLIST_DB_URL" --no-psqlrc -v ON_ERROR_STOP=1 -At \
  -c "SELECT pg_get_functiondef('public.sync_recipe_save_count()'::regprocedure) || ';'" \
  > "$CLEARLIST_DROP_EXPORT/sync_recipe_save_count.sql"

# 4. Verify the archive, then checksum everything.
pg_restore --list "$CLEARLIST_DROP_EXPORT/legacy-schema.dump" | grep -c ' TABLE DATA public '  # expect 13
pg_restore --list "$CLEARLIST_DROP_EXPORT/legacy-schema.dump" | grep -c ' VIEW public '        # expect 5
(cd "$CLEARLIST_DROP_EXPORT" && shasum -a 256 row-counts.csv legacy-schema.dump sync_recipe_save_count.sql > SHA256SUMS)
cat "$CLEARLIST_DROP_EXPORT/row-counts.csv"
```

Record the 13 `row_count` values (counts only, no row data), the export path
and the `SHA256SUMS` line for `legacy-schema.dump` in the release record. Stop
conditions: the role check fails; either `pg_restore --list` count differs;
any `last_write` is within the last 30 days, meaning something still writes
there (identify it from API/Edge logs before continuing; the pre-retirement
`collab-notify` is the only known writer, to `shared_list_activity`); or App
Store Connect shows any build older than 11 June 2026 still available to
testers or customers. Builds from the old `clearlist-dev` /
`claude/review-codebase-QIT5u` lineage (build 7 or 8) call `shared_lists`,
`shared_list_*`, `shared_item_comments` and `household_members`.

Immediately before step B's `supabase db push`, prove nothing changed since the export
(any diff output means re-export):

```sh
psql "$CLEARLIST_DB_URL" --no-psqlrc --quiet -v ON_ERROR_STOP=1 --csv \
  -f supabase/rollout/drop-unused-schema-counts.sql | diff "$CLEARLIST_DROP_EXPORT/row-counts.csv" - && echo "unchanged since export"
```

The migration uses explicit per-object drops without `CASCADE`: an object
created outside migrations that depends on these tables stops step B with a
"depends on" error instead of being removed; review it before continuing.
After step B, this must return zero rows:

```sql
SELECT t FROM unnest(ARRAY['budget_history','frequently_bought_together','household_members',
  'item_variants','purchase_history','purchase_items','receipt_scan_log','recipe_saves',
  'shared_item_comments','shared_list_activity','shared_list_presence','shared_list_spending',
  'shared_lists','item_purchase_frequency','item_store_prices','monthly_item_prices',
  'user_spending_summary','user_top_items']) t
WHERE to_regclass('public.' || t) IS NOT NULL;
```

Restoring, if ever needed (rehearse in staging first; grants were not
exported, so re-grant deliberately):

```sh
psql "$CLEARLIST_DB_URL" --no-psqlrc -v ON_ERROR_STOP=1 -f "$CLEARLIST_DROP_EXPORT/sync_recipe_save_count.sql"
pg_restore --single-transaction --no-owner --dbname "$CLEARLIST_DB_URL" "$CLEARLIST_DROP_EXPORT/legacy-schema.dump"
```

Keep the export only as long as a restore may be needed, then delete it
securely; an account deletion after the export also applies to its rows.

### Client DDL privileges and stray triggers (run before and after step A)

Live grants let `anon`/`authenticated` call `create_updated_at_trigger(text)`
and hold TRIGGER/TRUNCATE/REFERENCES on every public table, so a client could
attach triggers. `20260927100000` drops the macro, revokes those privileges
(including default privileges for future tables) and drops any `set_updated_at`
trigger on a table without an `updated_at` column, logging a WARNING for each.
Check the live catalog read-only before step A (to detect prior abuse) and
after it:

```sql
SELECT c.relname, t.tgname, p.proname
FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid
JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_proc p ON p.oid = t.tgfoid
WHERE n.nspname = 'public' AND NOT t.tgisinternal
  AND (t.tgname LIKE 'trg\_%\_updated\_at' OR p.proname = 'set_updated_at')
ORDER BY 1, 2;
-- Expected exactly one trg_<table>_updated_at -> set_updated_at row for each of:
-- clearlist_profiles, grocery_lists, list_items, recipes; until step B also
-- frequently_bought_together, item_variants, purchase_history, purchase_items
-- (20260927200000 drops those tables).
-- (share_invites_server_expiry, added by step A, is not matched by this query.)

SELECT table_name, grantee, privilege_type FROM information_schema.role_table_grants
WHERE table_schema = 'public' AND grantee IN ('anon', 'authenticated')
  AND privilege_type IN ('TRIGGER', 'TRUNCATE', 'REFERENCES');
-- Expected after step A: zero rows.
```

Any other row before step A is a stray, client-created trigger: record it,
review auth/API logs for the creating request, and confirm step A removed it
(a stray trigger on a table that 20260927200000 drops, e.g.
`shared_list_spending`, goes with the table in step B; on a kept table that has
`updated_at`, drop it manually after review).

### Text bounds

`20260927100200` adds `NOT VALID` length checks (item/list names 1,000; notes
10,000; activity/display names 200) and derives `list_activity.user_name` from
the author's profile. Existing rows are not rescanned, but an update to an
over-long existing row fails. Before step A, count violators read-only:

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
step A. If all are zero, `ALTER TABLE ... VALIDATE CONSTRAINT ...` may follow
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
# Deploy immediately after step A. Step A drops reserve_receipt_scan,
# which the currently deployed parse-receipt may still call: until the new
# version is live, receipt scans fail closed with 500 (no provider call).
# The new delete-account calls clearlist_handover_shared_items, created by
# step A. The pre-retirement collab-notify reads shared_lists and writes
# shared_list_activity (dropped by step B; it has no caller); its retired
# replacement touches no database, so it may also be deployed before step A,
# and must be live before step B.
# The new parse-receipt reserves and settles scans through
# clearlist_reserve_receipt_scan / clearlist_finish_receipt_scan, and
# redeem-scan-pack grants through clearlist_grant_scan_credits, all created by
# step A (20261016120000); before step A both fail closed with 500.
# redeem-scan-pack answers 503 store_unconfigured until the In-App Purchase
# secrets below are set, so deploying it first is harmless.
# Shared helpers in functions/_shared are bundled on deploy.
supabase functions deploy parse-receipt --project-ref awflqeelefizohkgcopn
supabase functions deploy redeem-scan-pack --project-ref awflqeelefizohkgcopn
supabase functions deploy join --project-ref awflqeelefizohkgcopn
supabase functions deploy delete-account --project-ref awflqeelefizohkgcopn
supabase functions deploy parse-natural-language --project-ref awflqeelefizohkgcopn
supabase functions deploy collab-notify --project-ref awflqeelefizohkgcopn
```

Use the checked-in gateway configuration: receipt, scan-pack and retired
routes require JWTs; public join and deletion retries do not use gateway JWT verification.
Deletion internally authorizes all new requests with server getUser and Apple
proof. Confirm deployed configuration matches; do not enable gateway checking
on deletion because expired original-bearer retries must reach the handler.

## In-App Purchase setup (scan packs)

Beyond 30 free AI scans a month, a receipt scan spends one scan credit. The
app sells credits as StoreKit 2 consumables and sets each purchase's
`appAccountToken` to the Supabase user id; `redeem-scan-pack` looks the
transaction up with the App Store Server API (production, then sandbox on
404), checks bundle, product, type, revocation and `appAccountToken`, and
grants the product's credits once per transaction. Credits per product come
from `public.clearlist_scan_products` (seeded by `20261016120000`), not the
app. Owner checklist:

1. **App Store Connect → the app → Monetization → In-App Purchases**: create
   two **Consumable** products with exactly these product IDs, then add
   pricing, a display name/description and a review screenshot for each and
   submit them with the next app version:

   | Product ID | Credits | Suggested price |
   | --- | --- | --- |
   | `com.mwbm.Clearlist.scans10` | 10 | £0.99 |
   | `com.mwbm.Clearlist.scans50` | 50 | £2.99 |

   Accept the Paid Apps agreement and complete banking/tax first, or
   purchases stay unavailable. Changing what a pack is worth later is a row
   update in `clearlist_scan_products`, not an app release.
2. **App Store Connect → Users and Access → Integrations → In-App Purchase**:
   generate an In-App Purchase key. Note its **Key ID** and the **Issuer ID**
   shown on that page, and download the `.p8` once (it cannot be downloaded
   again). Keep it outside the checkout and any synced folder.
3. Set the four server secrets from a protected env file outside the checkout
   (`APPSTORE_PRIVATE_KEY` is the full `.p8` contents; the CLI must preserve
   its line breaks, or write them as literal `\n`):

   ```sh
   # CLEARLIST_APPSTORE_ENV_FILE holds APPSTORE_ISSUER_ID, APPSTORE_KEY_ID,
   # APPSTORE_PRIVATE_KEY and APPSTORE_BUNDLE_ID=com.mwbm.Clearlist.
   supabase secrets set --project-ref awflqeelefizohkgcopn --env-file "$CLEARLIST_APPSTORE_ENV_FILE"
   ```

   Until all four are set, redemption answers 503 `store_unconfigured`; the
   app keeps the purchase unfinished and retries, so nothing is lost. Apple
   rejecting the key (401) also answers 503.
4. Test with a Sandbox Apple account on a TestFlight build: buy a pack,
   confirm `POST /rest/v1/rpc/clearlist_scan_balance` shows the credits,
   redeem the same transaction again (200, `alreadyRedeemed: true`), and
   confirm a scan beyond the free allowance spends one credit and a failed
   scan gives it back. Sandbox purchases are accepted on the production
   server (App Review buys in sandbox), so TestFlight testers get credits
   without paying; their rows record `environment = 'Sandbox'`.
5. **Follow-up, not built:** App Store Server Notifications V2 (a `REFUND`
   notification would remove the refunded credits). Today a pack refunded
   after redemption keeps its credits; a refund before redemption is refused
   (410). Review `clearlist_scan_redemptions` against App Store Connect refund
   reports until notifications exist.

## Anthropic spend limit

Every AI scan, including refused or failed ones (at most 20 failed per account
per 24 hours), is billed to the server's `ANTHROPIC_API_KEY`. Receipt parsing
now uses `claude-sonnet-5-5` at low effort, with server-side fallback that can
re-run a declined request on another model. In the Anthropic Console, set a
monthly spend limit on the organization or workspace that owns that key,
sized to 30 scans per active account plus purchased credits with headroom,
and an email alert well below it; give the key its own workspace so the limit
covers nothing else. When the limit is hit every AI scan fails (refunded) and
the app falls back to on-device OCR. Recheck the model's own rate-limit tier
before a launch spike.

## Smoke and lifecycle checks

- An unauthenticated receipt request must fail 401 before a paid provider call.
- An unauthenticated deletion POST must fail 401 without removing data.
- A legacy `/functions/v1/join?token=…` link must 302 to
  `https://clearl1st.mwbm.io/join?token=…` (no/invalid token: `/join`), and
  private list rows must remain inaccessible before authentication/membership.
- A staging account with 30 AI scans this month and no credits must get 402
  `scan_limit` before a paid provider call; `clearlist_scan_balance` returns
  only the caller's numbers, and anon/authenticated cannot read the
  `clearlist_scan_*` tables.
- `redeem-scan-pack` without a JWT must fail 401; before the In-App Purchase
  secrets are set it must answer 503 `store_unconfigured`.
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
