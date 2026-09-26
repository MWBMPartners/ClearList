# Backend production review — 26 September 2026

Status: **release blocked**. Local security fixes are verified below; they have
not been deployed. This review does not certify the live database or provider
configuration.

## Verified local fixes

1. **High: `share_list` could grant an attacker owner membership on another
   user's soft-deleted list.** The June sharing function filters out tombstones,
   attempts `INSERT ... ON CONFLICT DO NOTHING`, then assumes the caller owns
   the row. Its SECURITY DEFINER membership insert bypasses RLS. A race against
   another creator has the same authorization flaw. Migration
   `20260926081115_guard_share_list_existing_ownership.sql` inserts if absent,
   locks the actual row, checks its real owner, and rejects tombstones before
   granting membership. The original function is executed in the regression
   test and demonstrably grants the unauthorized role; the replacement rejects
   it. Owner creation, repeat sharing, existing names, and EXECUTE grants are
   also checked. No existing memberships are automatically removed: audit any
   deployed database for membership/owner inconsistencies before rollout.

2. **High if deployed: the legacy Cloudflare receipt route was unauthenticated.**
   Caller-selected device UUIDs and a non-atomic KV read/write cannot protect
   paid API usage. The endpoint now always returns 410 for scans and does not
   read request bodies, provider secrets, or KV or make outbound requests. The
   shipped default proxy URL is empty; authenticated receipt scanning remains
   in Supabase. Previously configured custom proxy users must use the signed-in
   receipt flow. Deployment of this retirement and removal of old Cloudflare
   secrets are still required if a Worker is live.

3. **Receipt request and provider validation now enforce the Swift contract.**
   The Edge handler reads at most 7,021,024 JSON body bytes even when
   Content-Length is absent or false, validates a JSON object with string OCR
   and/or base64 JPEG data, and rejects invalid provider shapes before returning
   success. Chosen policy limits: 6,900,000 base64 characters; 20,000 OCR
   characters; 1–300 items; item names up to 500 characters; quantities 1–10,000;
   monetary magnitude at most 9,999,999. Decimal prices and negative refunds
   remain valid. Quantities must be integers because `SupabaseReceiptItem`
   decodes `Int`. Missing confidence defaults to 0.5 so users review uncertainty.
   Empty, truncated, non-finite, malformed, and impossible-date responses fail
   with 502 rather than an invalid success payload. Provider response bodies
   are no longer logged.

4. **Paid scan attempts have a separate atomic ceiling.** New RPC
   `reserve_receipt_scan_attempt` keeps the 30-successful-scan allowance but
   caps all reserved attempts (including failed model calls) at 60 per user
   per rolling 24 hours. Pending calls also occupy successful-scan slots until
   finalized. The RPC validates quota arguments and remains service-role-only.
   It uses the existing usage table and the same advisory lock as the old RPC.
   Apply `20260926081816_bound_receipt_scan_attempts.sql` before deploying the
   revised function. Without that RPC the function fails closed before a paid
   call. Older deployed functions retain their original quota behavior until
   replaced; nothing in this review was deployed.

Validation performed:

```sh
node --test proxy/*test*
# 3 passed: 40 concurrent rotated device IDs, malformed/auth-bearing input,
# and preflight/path/method behavior. Provider/env access throws in the test.

# Test-only @electric-sql/pglite is pinned to 0.3.16 in package-lock.json.
npm ci --prefix supabase/tests --ignore-scripts
node --test supabase/tests/*.test.mjs
# 7 passed: original ownership exploit/replacement, attempt quota, request and
# response validation, and actual Edge handler with mocked dependencies.
```

The SQL test uses a minimal contract fixture, not a recovered production schema.
It does not validate full Supabase RLS, realtime, or concurrent transactions.
Both suites run in CI. The lockfile reuses the integrity/resolution from an
existing npm lockfile; installation was verified locally with `npm ci --offline`.
`deno check --no-config --no-remote supabase/functions/parse-receipt/validation.ts`
passes. The lead also successfully checked the complete Edge entry point with
`DENO_DIR=/tmp/clearlist-deno-cache deno check supabase/functions/parse-receipt/index.ts`
(log: `/tmp/clearlist-deno-check.log`). The receipt handler now pins the resolved,
typechecked `@supabase/supabase-js` version to `2.117.2`. Node handler tests strip
TypeScript using Node's built-in API and replace only dependency imports,
executing actual handler code without paid calls. CI selects current Node 22,
which supports this API.

## Release blockers

- **The database cannot be reconstructed from checked-in migrations.** No file
  creates `list_shares`, `share_invites`, or `list_activity`, yet April migrations
  alter their policies. `20260408180306_security_fixes.sql` also alters
  `accept_invite(text)` and views such as `user_top_items` before any checked-in
  creation. The June cooperative migration explicitly assumes an existing
  “002–008” substrate. `clearlist_profiles.email` is used without a checked-in
  column addition. Recover the exact missing migrations from the correct
  project's `supabase_migrations.schema_migrations` or a trusted backup,
  reconcile history, and replay everything on a fresh local database. Do not
  guess this historical schema or blindly push this repository to production.
- **The available Supabase connection is for a different project.** The app
  targets `awflqeelefizohkgcopn`; connector discovery returned only inactive
  `puuyawhfjpttffyqfbrb`. The stale config comment is corrected. No schema,
  migration-history, auth, secrets, realtime, or advisor checks of the app's
  live project were possible. Verify project identity before any future link,
  migration, or function deployment.
- **In-app account deletion is absent.** The app supports account creation/sign-in
  but source inspection found no account deletion flow or backend endpoint.
  Implement and verify deletion of account-associated cloud data and Sign in
  with Apple token revocation as applicable before App Store submission. Apple's
  [account deletion requirement](https://developer.apple.com/support/offering-account-deletion-in-your-app/)
  applies to apps supporting account creation. A sign-out control is insufficient.
- **Public download page still needs the actual App Store destination.** The
  parent review observed an `id000000000` placeholder at
  `https://clearl1st.mwbm.io/get`. Website source is outside this repository.

## Remaining findings and verification gaps

- The receipt handler pins `@supabase/supabase-js@2.117.2`, but the `join` Edge
  handler still uses `@supabase/supabase-js@2`; no Edge dependency lockfile is
  committed. Pin and verify remaining dependencies before deployment.
- Final profile-read policy originates in the missing substrate. June comments
  describe broad authenticated profile reads while profiles contain email and
  preferences. Verify actual column exposure and grants before claiming user
  privacy or policy correctness; this is an unresolved question, not a proven
  live disclosure.
- Full two-user RLS tests (owner/editor/viewer/revoked member), invite contention,
  account switching, JWT gateway behavior, CloudKit/Realtime delivery, storage
  access, backups/restore, and provider timeouts still require an accessible
  staging project and physical-device verification.

The new migration's timestamp was generated by the installed Supabase CLI.
The repository already contains later timestamps on the same day; this patch
replaces `share_list` and creates a new receipt quota RPC; neither later
migration replaces those functions.
Reconcile remote migration history before applying, rather than renaming
already-applied migration files.
