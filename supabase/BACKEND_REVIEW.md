# Backend production review — 26 September 2026

Local code and regression checks are complete for the scoped fixes below.
Release still requires the external configuration and rollout checks in
[ROLLOUT.md](ROLLOUT.md). No claim here implies a live deployment.

## Verified changes

- `share_list` is dropped: nothing calls it (the app bootstraps ownership via
  the `list_shares: owner bootstrap` policy). The live SECURITY DEFINER version
  permits owner-membership takeover of another user's soft-deleted list; the
  regression runs that exploit against the recovered live function, then shows
  the pending patch removes the RPC. The lead's read-only live owner/membership
  inconsistency audit returned zero violations.
- The unauthenticated Cloudflare receipt worker now returns 410 without touching
  provider secrets, KV or network. Recovered unmaintained `parse-natural-language`
  and `collab-notify` Edge routes are also retired with no-work responses.
- Receipt parsing enforces a bounded streamed request and the actual Swift
  receipt contract. Limits chosen as policy: 7,021,024 JSON bytes; 6,900,000 base64
  JPEG characters; 20,000 OCR characters; 1–300 items; 500-character item names;
  integer quantity 1–10,000; finite money magnitude up to 9,999,999. Decimal prices
  and refunds remain valid. Bad provider results fail before success and are not
  logged. A service-only atomic RPC limits rolling 24-hour usage to 30 successful
  or pending scans and 60 paid attempts, including failed provider calls.
- Apple account deletion verifies the fresh signed identity, nonce, audience,
  issuer and linked subject, exchanges the fresh code, and revokes the provider
  grant before deleting app data. An exact original credential-tuple hash
  authorizes durable retries through revoked/expired sessions and lost success
  responses. Completed receipts contain no user UUID or raw credentials.
  Session revocation, owned Storage API cleanup and Auth deletion occur in order;
  a pending-ledger-gated service RPC handles session expiry. Live catalog evidence
  confirms session deletion cascades refresh tokens and MFA claims. Mocked tests
  exercise actual handler code and real signature verification without provider
  calls. See [the protocol](functions/delete-account/README.md).
- Restrictive active-account RLS rejects pending/deleted accounts even while old
  JWTs remain cryptographically valid. Profiles are owner-readable only; public
  legacy `shared_lists` membership helpers are dropped. Verified FK changes remove
  associated activity/device records and authored invites on deletion, while
  used-by references anonymize without resetting usage.
- A follow-up migration explicitly guards SECURITY DEFINER RPCs because table
  RLS alone does not constrain elevated function bodies. The user mutators
  (`accept_invite`, `set_display_name`) and the service quota RPC require an
  active account; the three membership readers reject cross-user probing and
  rely on the restrictive active-account policy (once per statement) rather
  than a per-row account check. Dead `share_list`, `has_shared_write`,
  `is_shared_collaborator`, `check_scan_rate_limit` and `reserve_receipt_scan`
  are dropped. The regression executes the pending-account bypass before the
  patch and checks denial afterward. Invite lookups are hash-only.
- All active SDK imports are pinned and the Edge dependency lockfile is present
  (the unused `std/http` import was removed). Complete Deno checks passed for
  all five entry points.

## Authoritative schema and tests

The correct app project `awflqeelefizohkgcopn` was recovered using the lead's
existing CLI credentials after the connector exposed only a different project.
Read-only export recovered its exact public schema, 22 original migration
records, auth trigger and realtime publication bindings. Historical migrations
alone omit manually created founding objects; they are preserved unmodified.
The guarded [bootstrap](bootstrap/README.md) restores an empty local environment
atomically from that authoritative snapshot, exact history and pending patches.
It refuses existing application data or migration history. It is not a live
migration-history repair.

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test --test-concurrency=1 supabase/tests/*.test.mjs
node --test proxy/*.test.mjs
deno check --config supabase/functions/deno.json supabase/functions/{parse-receipt,join,delete-account,parse-natural-language,collab-notify}/index.ts
```

The 27 September follow-up below was verified locally with 28 backend
regression tests and complete Edge typechecks; rerun the suite before rollout.
Tests cover actual recovered app RLS for owner/editor/viewer/revoked/stranger,
profile privacy, invitation hashing/expiry/single use, deletion FK cleanup,
exact-proof replay boundaries, quota and receipt validation, retired endpoints,
and bootstrap rollback/refusal. Platform Auth/Storage tables in PGlite are
explicit stand-ins, not the full Supabase service. Queued calls through one
embedded connection prove persisted invitation use semantics, not real
multi-connection lock contention. No test revokes a real Apple grant or removes
live user data. Hosted staging, physical-device lifecycle, backups/recovery and
actual Storage/provider behavior still require the rollout verification.

## Managed PostgreSQL patch check

Read-only project metadata recorded PostgreSQL `17.6.1.084`. Supabase's
[25 September notice](https://supabase.com/changelog/postgres-15-19-17-11-breaking-changes)
announces the managed 17.11 security update, with dashboard availability
scheduled for 28 September. Verify the provider's patch rollout before go-live.
The observed version is not proof of an exploitable application vulnerability.
Recovered schema/extensions showed no `ltree`, `btree_gist` or legacy PGP cipher
usage; the notice's custom-operator catalog check remains outstanding. Complete
applicable compatibility detection before scheduling an upgrade. No database
upgrade or automatic remediation was performed.

## 27 September follow-up (local only, not deployed)

- **Client DDL privileges (High).** Live default grants let `anon` call the
  invoker-rights `create_updated_at_trigger(text)` macro and hold TRIGGER on
  every public table: an anonymous PostgREST call could attach
  `set_updated_at` to `share_invites` and break every `accept_invite`. The
  regression reproduces that against the recovered grants. `20260927100000`
  drops the macro, revokes TRIGGER/TRUNCATE/REFERENCES from `anon` and
  `authenticated` (existing and default privileges), revokes EXECUTE on trigger
  functions and removes stray `set_updated_at` triggers. ROLLOUT.md lists the
  live `pg_trigger` check.
- **Collaborator deletion.** `list_items.user_id` cascades from `auth.users`,
  so deleting a collaborator silently hard-deleted their items in other
  owners' shared lists (no tombstone for delta pulls). A service-only,
  deletion-ledger-gated `clearlist_handover_shared_items` now hands those items
  to the list owner (bumping `updated_at`/`version`) before the Auth delete;
  `clearlist_stamp_modified` pins `user_id` only for end-user writes.
- **Performance/lean.** Membership helpers no longer call
  `clearlist_user_active` per row (about 10x faster on a 3,000-item embedded
  benchmark). Three prefix-duplicate indexes are dropped and the quota window
  uses `(user_id, called_at)`. Edge functions share `_shared/http.ts`, use
  `Deno.serve`, and Apple's JWKS is memoized per isolate (honoring max-age)
  with 8 s per-call timeouts. The legacy `join` function is a pure redirect to
  the website. Receipt requests from pending-deletion accounts return 403.
- **Bounded shared text.** `NOT VALID` length checks on shared names/notes;
  `list_activity.user_name` comes from the author's profile, so members can no
  longer post feed entries under another name.

### Unused schema dropped — done (pending deploy)

Owner-approved 27 September. `20260927200000_drop_unused_legacy_schema` drops
the objects below, views first, one explicit `DROP ... IF EXISTS` each and no
`CASCADE`. It is local only; ROLLOUT.md makes a verified row export and
recorded row counts a blocking pre-push step.

| Object | References found | Result |
| --- | --- | --- |
| `shared_lists` | Main-line Swift until 2795e0b (2026-06-11, replaced by `list_shares`); still in the old `clearlist-dev` / `claude/review-codebase-QIT5u` lineage (build ≤ 7, stash bumps to 8, last code 2026-04-27); read policies of the four `shared_*` tables below and `household_members`; dead helpers dropped by 182918; archived pre-retirement `collab-notify` | Dropped |
| `shared_list_activity` | Same Swift history as `shared_lists`; archived `collab-notify` insert (live retired route has no caller) | Dropped |
| `shared_list_presence`, `shared_list_spending`, `shared_item_comments`, `household_members` | Same Swift history as `shared_lists`; own policies only | Dropped |
| `budget_history`, `frequently_bought_together`, `item_variants`, `recipe_saves` | None in any commit's Swift; own policies/triggers only | Dropped |
| `purchase_items` | Five views below; own policies only | Dropped |
| `purchase_history` | `backupReceipt` writer never had a call site in any commit (not in the build-15 binary) and was deleted in cycle 2; five views; `purchase_items` FK | Dropped |
| `receipt_scan_log` | `check_scan_rate_limit` (dropped by 190855); FK respec in 182918 (runs first); one lifecycle test row (removed) | Dropped |
| `item_purchase_frequency`, `item_store_prices`, `monthly_item_prices`, `user_spending_summary`, `user_top_items` | None outside the schema | Dropped |
| `sync_recipe_save_count()` | Only `recipe_saves`' trigger; REVOKE in 100000 (runs first) | Dropped (orphaned) |
| `recipes` (`save_count`), `recipe_imports`, `increment_recipe_import_count()` | App decodes `save_count`; app writes `recipe_imports` | Kept |

Searched: current `Clearlist/` sources and every commit/branch/stash, the
build-15 archive binaries (app, widget, share, Watch), `supabase/functions`,
`web/`, `proxy/`, every migration and the recovered snapshot (functions,
policies, triggers, views, grants, the realtime publication and
account-deletion lists). After the earlier pending patches, catalog
dependencies on these objects are only each other. The recovered `public-schema.sql` stays unmodified live evidence; the
bootstrap applies the drop as a pending patch.

Tests: from the recovered live shape with a row in every dropped table, the
catalog diff is exactly these 18 relations and one function plus their own
indexes/constraints/policies/triggers; kept tables keep their rows; re-applying
is a no-op; an unexpected dependent view stops the drop atomically; the
ROLLOUT.md counts query runs and refuses an RLS-filtered role; a fresh
bootstrap lacks the objects and keeps all app tables and four realtime
entries; the app's REST flows, `accept_invite`, `set_display_name`,
`reserve_receipt_scan_attempt` and recipe reads/imports still work.

Found while testing (pre-existing on the live snapshot) and fixed in the app:
the owner bootstrap `POST list_shares?on_conflict=list_id,user_id` with
`resolution=merge-duplicates` becomes `INSERT ... ON CONFLICT DO UPDATE`, which
RLS rejects ("new row violates row-level security policy") because the new row
must also pass the `list_shares: member read` policy before it exists.
`resolution=ignore-duplicates` fails the same way on a first share. The app
now sends a plain insert, treats a re-share's 409 (SQLSTATE 23505, not an RLS
denial) as existing and then PATCHes the display name; a regression test
covers both and non-owner denial. `recordRecipeImport` omitted the required
`user_id`, so its non-fatal insert always failed; it now sends the caller's
id. Unchanged: the invoker-rights import counter only increments for the
recipe's author.

Residual risk: an installed build from the old lineage would lose its legacy
collaboration screens. ROLLOUT.md requires confirming no such build is still
distributed and stops on any write in the last 30 days.

The `proxy/` Cloudflare Worker remains until the operator confirms no Worker
is deployed.

## 16 October: receipt-scan allowance (local only, not deployed)

Owner decision: AI receipt scans use `claude-sonnet-5-5`, capped at 4 per
account per UTC calendar month; past it the app reads receipts on the device.
No paid scans for now. This replaces the rolling 24-hour 30-scan/60-attempt
quota described above.

- `20261016120000_receipt_scan_allowance` adds service-only
  `clearlist_reserve_receipt_scan`, which takes one of the month's scans under
  the existing per-user advisory lock and the active-account guard, with at
  most 20 failed or in-flight attempts per rolling 24 hours.
  `clearlist_finish_receipt_scan` settles each reservation once; only
  successful scans count, so a failure gives its scan back, and a reservation
  left PENDING for 15 minutes stops counting. `clearlist_scan_balance`
  (authenticated, caller only) reports the contract fields.
- parse-receipt (now `handler.ts` + `anthropic.ts`) returns 402 `scan_limit`
  when the month is used, keeps the old 200 fields, and sends adaptive thinking
  at `output_config.effort: "low"`, a JSON-schema structured output, `max_tokens`
  8000 and `fallbacks: "default"` (beta `server-side-fallback-2026-07-01`).
  It branches on `stop_reason` (refusal → 422, max_tokens → 502) and gives the
  scan back on every failure path, including a crash after the reservation.
  The serving model id is logged in `clearlist_api_usage.model`.
- Tests: `scan-allowance.test.mjs` (allowance, month rollover under a non-UTC
  session time zone, failures, attempts, stale release, privileges, and
  parse-receipt end to end against the SQL) and `receipt-handler.test.mjs`
  (request body and failure paths). PGlite queues "concurrent" calls on one
  connection: the last-scan race is proven at the persisted-state level, not
  under real lock contention.

## 17 October: item assignees (local only, not deployed)

Owner request: on a shared list anyone can claim an item or give it to
someone, and everyone sees who's getting what. `20261017120000_list_item_assignees`
adds nullable `list_items.assignee_id` / `assignee_name`. A SECURITY DEFINER
trigger names a member assignee from their profile (a client can't label
someone else) and keeps only the name when the id isn't on the list (owner
row or `list_shares`), so a stale push is never refused forever. Any member
who can edit may assign, as in shared task apps; viewers can't (existing
RLS). Deleting a `list_shares` row (leaving, removal, account deletion)
hands that person's items back and bumps `updated_at` for delta pulls; it
does nothing while the list itself is being deleted. There is no foreign key
on `assignee_id`, so cascade order can't matter. `list_activity` gains
`target_name` and the actions `claimed` / `assigned` / `unassigned`.
Tests in `full-schema.test.mjs`: claim, member and name-only assignees,
spoofed and over-long names, viewers, feed entries, leaving, account and
list deletion. **Applied to production on 18 October 2026** (ahead of the
rest of step A; recorded under version 20261017120000).

## 18 October: shared-list push notifications (local only, not deployed)

Owner request: tell people when they're given items, and when someone
collects items — batched ("James collected 5 items", "…Everything's done"),
never one per item. `20261018120000_shared_list_push` (step A: it uses the
account guards) adds service-only `clearlist_push_devices` (APNs tokens; a
token follows the account that registered it last; 20 per account),
`clearlist_notification_prefs` (missing row = on) and
`clearlist_list_notifications` (one row per list, actor and kind: the rate
limit and where the next "collected" count starts), all RLS-enabled without
client grants. Authenticated RPCs register/unregister the caller's device and
read/write the caller's preferences. The service-only
`clearlist_prepare_list_notification` is the authority: only active owners
and editors may send; "collected" counts the items the actor ticked
(`last_modified_by`, server-clock `updated_at`) since their last batch and
sends to every other member who wants it; "given" takes the item ids the app
reports but keeps only those the actor really gave to another member, one
batch per recipient. It records the batch before returning, so a retried
request can't send twice, and answers `wait` for 60 s (30 s for hand-offs).
`list-notify` signs an ES256 provider token (cached 50 min) and posts one
alert per device to APNs (sandbox or production by the token's registration),
forgetting tokens APNs reports dead (410 / BadDeviceToken). Without the four
`APNS_*` secrets it answers 503 before recording anything.
The app batches: a tick waits 90 s for the next (5 s when the list is
finished), a hand-off 20 s; leaving the app reports at once; unreported
batches survive a relaunch. The same migration adds "at the shop" alerts
(the shopper taps once; every other member, at most every 10 minutes), note
alerts (a note on an item that's someone else's reaches that person) and
`list_shares.alerts_muted` (`clearlist_set_list_muted`: a member silences one
list). Tests: `list-notify.test.mjs` (SQL rules, privileges, the handler with
a real ES256 key and stubbed APNs).

## 18 October: collaboration extras (local only, not deployed)

`20261019120000_collaboration_extras` (step A) adds `list_items.due_at` and
`grocery_lists.event_at` / `event_place` (synced like the other columns; apps
send them only once set, so older servers keep accepting every other row) and
`list_rsvps` ("who's coming": members read the list's replies; each sets only
their own through `clearlist_set_rsvp`; leaving removes the reply). Due-date
reminders are local notifications on the devices of the item's person (or
everyone on a personal list), and "shopping now" rides the existing realtime
presence, so neither needs server work. Splitting costs was built and then
removed at the owner's request before it shipped. Tests:
`collab-extras.test.mjs`.

## 6 November: two query plans (local only, not deployed)

`20261106120000_indexed_push_audience_and_scan_window` changes how two
functions find their rows, not what they return. The "collected" /
"shopping" audience in `clearlist_prepare_list_notification` was
`owner OR IN (members)`, which walked every registered device; one `IN` over
the owner and the members is one `clearlist_push_devices_user` lookup each.
`clearlist_scan_usage` read the account's whole scan history; it now reads
from the earlier of the UTC month start and 24 hours ago, the only rows either
count can include, as a range on `idx_clearlist_api_usage_user_called`.
Signatures, `SECURITY DEFINER`, `search_path` and grants are as before.
Checked with EXPLAIN on a seeded PGlite (5,000 devices; 20,000 scans for one
account): the audience becomes per-member index lookups, and the usage read
drops from the whole history to this month's rows. `list-notify.test.mjs` and
`scan-allowance.test.mjs` run against it unchanged.

## 7 November: item links and link previews (local only, not deployed)

Holiday plan M1 (`docs/plans/designs/M1-links.md`): a shared item can carry one
https link, and the apps show the page's title, picture and price. The new
risk is an authenticated server-side fetch of a URL a user chose.

- **The column.** `20261107120000_item_links` (step A) adds nullable
  `list_items.link`, synced like `notes` (apps send it only once set, and an
  explicit null to clear it). Its CHECK is the server's copy of the apps'
  `ServerBounds.link`: at most 2048 characters, lowercase `https://` first,
  no backslash, and nothing from the shared rules' set S (Unicode White_Space,
  C0/C1 controls, U+200B–U+200D, U+2060, U+FEFF). S is written out by code
  point, not as `[[:space:][:cntrl:]]`, whose meaning follows the database's
  locale provider: under libc (and PGlite) it lets U+00A0 and U+200B through,
  and under ICU it would also refuse format characters such as U+00AD that the
  apps accept, so a stored link could never sync. List_items RLS is unchanged:
  owners and editors set it, viewers, strangers and accounts being deleted
  can't. Realtime publishes the table without a column list, so the column
  arrives with no publication change. No function, trigger or view lists
  list_items' columns for copying (checked: the handover, push, stamp,
  attribution, assignee and invite-preview functions), and account deletion
  needs nothing new.
- **The rate limit.** Service-only `clearlist_reserve_link_preview(p_user)`
  (SECURITY DEFINER, `search_path = ''`, EXECUTE revoked from PUBLIC, anon
  and authenticated) allows 60 previews per account per rolling hour and 300
  per 24 hours under the per-user advisory lock and the active-account guard,
  and answers `retry_after` from the window's oldest attempt. Every allowed
  attempt counts, since each one fetches a page; refusals cost nothing. Rows go
  in `clearlist_api_usage` as endpoint `link-preview` with no URL, title or
  page data, and the scan allowance (which counts only `parse-receipt`) is
  untouched. `p_user` is the caller from link-preview's server-side getUser;
  clients can't call the RPC, write usage rows (for themselves or to use up
  someone else's previews), age or delete their own, or read anyone else's.
- **The fetch.** `link-preview` (gateway JWT plus getUser) takes its
  reservation before any DNS lookup. It accepts https on port 443 only, with
  ASCII hosts that aren't IP literals or local names. Every A and AAAA answer
  must be public unicast (the Android `PublicAddress` ranges: private,
  loopback, link-local and metadata, CGNAT, documentation, multicast, IPv6
  outside 2000::/3, and IPv4 embedded in IPv6 judged by its IPv4 part), or
  nothing is connected. It connects to the vetted address itself and runs TLS
  with SNI and certificate checks for the hostname, so DNS rebinding can't
  swap the address. Each of at most 5 redirects is checked again. An 8 s
  deadline applies, with 5 MiB for the page and 32 KiB for the favicon, both
  counted after decompression. No cookies or credentials are sent. A blocked
  address and an unresolvable name both answer `fetch_failed`, and the logs
  carry codes only, never URLs.
- **Hardening after review.** The parser cuts the decoded page to 512 KiB before
  any scan (head and JSON-LD alike), finds tags with `indexOf` rather than
  backtracking regexes, stops at the first unclosed `<script`/`<meta`/`<title`,
  skips tags over 8 KiB and JSON-LD scripts over 256 KiB, and refuses price
  strings over 64 characters; hostile pages of 640 KB now parse in a few ms
  (were 3 to 76 s). The reader counts wire bytes with framing against twice the
  size cap, merges small chunks, feeds the decompressor 4 KiB at a time and
  counts its output chunk by chunk into one capped buffer. Hosts whose last
  label is all digits or `0x` hex are refused (browsers read them as IPv4), the
  ASCII check precedes lowercasing (Kelvin sign), lone surrogates are refused,
  an unparseable URL is `fetch_failed`, and DNS is asked for the fully
  qualified name so search domains are never appended.
- **Still to check on staging.** `link-quota.test.mjs`'s "simultaneous" test is a
  smoke test: PGlite serialises connections, so it passes without the advisory
  lock. A two-connection check against a real database (both racing past the
  hourly limit when the lock is absent) is needed before rollout.
- Tests: `link-quota.test.mjs` (both limits and the window that decides, per
  account, queued simultaneous requests, inactive accounts, privileges and
  usage-row tampering, no URL stored, the CHECK against every member of S and
  its neighbours, RLS by role), the `clearlist_reserve_link_preview` call in
  `full-schema.test.mjs`, and `link-address`, `link-parse` and `link-handler`
  for the function. Their stubbed `Net` makes no connections, so the hosted
  runtime's DNS, socket and TLS permissions are a ROLLOUT.md smoke check.

## 7 November: cross out (local only, not deployed)

Holiday plan M2 (`docs/plans/designs/M2-cross-out.md`): an item can be
crossed out. It stays on the list, struck through, isn't collected, and
members read who crossed it out.

- **The columns.** `20261107130000_list_item_cross_out` (step A) adds
  nullable `list_items.crossed_out_at` and `crossed_out_by`, synced as one
  pair like the check group (apps send both, only once set, and explicit
  nulls to restore). Two CHECKs: `crossed_out_by` is at most 200 characters
  (`list_items_crossed_out_by_length`), and a name needs a time
  (`list_items_crossed_out_by_needs_time`).
- **The trigger.** `list_items_cross_out` (BEFORE INSERT, or UPDATE OF
  `is_checked`, `crossed_out_at`, `crossed_out_by`) clears the cross-out when
  the row is ticked and clears a name without a time. So a row is never both
  checked and crossed out, whichever app version wrote it: an older build's
  tick (which sends `is_checked` alone) clears it, and a cross-out sent for a
  ticked item, or a name sent alone, is dropped rather than refused, so a
  stale offline edit can't fail on every retry. Writes that name none of the
  three columns (an older build's PATCH or merge-duplicates upsert, the
  account-deletion handover, releasing a leaver's items) leave the pair as it
  was. The function is SECURITY INVOKER (it reads no table) with
  `search_path = ''` and EXECUTE revoked from PUBLIC, anon and authenticated.
  It runs between `list_items_assignee` and `trg_list_items_stamp` in name
  order, and no other list_items trigger reads or writes these columns. The
  CHECKs still hold for a writer that gets past the trigger.
- **`crossed_out_by` is client-supplied**, like `checked_by`, so an editor
  could write any name there (bounded to 200 characters). That is accepted
  for parity with `checked_by` (design decision D6). Follow-up: stamp both
  from the writer's profile, as `list_items_added_by` stamps `added_by`.
- **Push.** `clearlist_prepare_list_notification` is replaced with the
  20261106120000 body plus one predicate: `all_done` ("Everything's done 🎉")
  now ignores crossed-out items, so a list whose only unticked items are
  crossed out is done. Crossing out isn't a tick, so it never starts a
  "collected" batch (no feed entry or push, decision D8). Signature, SECURITY
  DEFINER, `search_path` and grants are unchanged.
- **Access.** RLS and grants are unchanged: the list_items policies and
  table-wide grants cover the new columns, so owners and editors cross out
  and restore, viewers read only, and strangers and accounts being deleted
  can do neither. Realtime publishes list_items without a column list
  (`20260611111837_cooperative_lists_hardening.sql:439`), so the columns
  arrive with no publication change. (The local bootstrap re-creates that
  publication with the snapshot's 25 columns, so on a bootstrapped local
  stack realtime leaves out every later list_items column, this pair
  included. Production isn't affected.)
- Tests: `cross-out.test.mjs` (the pair by role, the bounds by code point,
  names without a time, the CHECKs with the trigger disabled, ticks in every
  order and form clearing it, older builds' edits and server maintenance
  keeping it, `all_done` both ways, and a catalog diff showing the file adds
  only the two columns, two CHECKs, the trigger and its function, with only
  the push function's body changed), and a cross-out and tick in
  `full-schema.test.mjs`'s every-RPC run.

## 7 November: places, date ranges and weather (local only, not deployed)

Holiday plan M4 (`docs/plans/designs/M4-places-weather.md`): a list's event
gains an end and a structured place from Apple Maps, and the list header shows
the weather there. The new risks are two authenticated proxies to paid Apple
services with server-held keys, and a shared server-side cache.

- **The columns.** `20261107140000_list_places_and_weather` (step A) adds
  nullable `grocery_lists.event_end_at` and `place_name`, `place_address`,
  `place_lat`, `place_lng`, `place_maps_id` and `place_tz`, synced in two
  groups (dates: `event_at` and `event_end_at`; place: `event_place` and the
  six), each only once set and with explicit nulls to clear. CHECKs are the
  server's copy of the apps' `ServerBounds.place`: name 1-200 and address
  1-500 characters (code points), latitude -90…90 and longitude -180…180
  (which refuse NaN and the infinities), the Apple Maps ID 1-200 printable
  ASCII (`[!-~]`, by code point), the zone at most 64 characters of the IANA
  shape (`Area/Location[/Sub]`, so no `..` or extra levels), and
  `grocery_lists_place_complete`: a name and both coordinates, or nothing, and
  no address, ID or zone without them. The apps drop an ID or zone that fails,
  so the CHECKs only stop other writers.
- **The trigger (drop, not refuse).** `grocery_lists_event_consistency`
  (BEFORE INSERT, or UPDATE OF any of the nine event columns) drops an end
  without a start or before it, and drops all six place columns when
  `event_place` no longer equals `place_name` (exactly; no trimming or case
  folding). So an older build that edits or clears the event's text, removes
  the event, or moves its date past the end leaves no stale place (and wrong
  weather) or end behind, and a stale offline write from any build is
  normalised instead of failing on every retry. A merge-duplicates upsert fires
  it only for the columns it sends, so an older build's full row without
  `event_place` keeps the place. It is SECURITY INVOKER (it reads no table),
  `search_path = ''`, EXECUTE revoked from PUBLIC, anon and authenticated, and
  sorts before the guard, stamp and `updated_at` triggers, none of which reads
  or writes these columns. The CHECKs still hold for a writer that gets past
  the trigger. RLS and grants are unchanged: owners and editors write the
  columns, viewers read them, and strangers and accounts being deleted can do
  neither. No other function, trigger or view lists `grocery_lists` columns
  for copying (checked: `accept_invite` and `preview_invite` name the fields
  they return and carry no event, so join replies have no place, as for the
  event today; `clearlist_stamp_modified`, `grocery_lists_guard_owner_columns`,
  `clearlist_prepare_list_notification`, the assignee and release triggers and
  `clearlist_handover_shared_items` read none of them; there is no SQL list
  copy, and the legacy views don't read `grocery_lists`). Realtime publishes
  `grocery_lists` without a column list
  (`20260611111837_cooperative_lists_hardening.sql:443`), so the columns arrive
  with no publication change (on a bootstrapped local stack the publication
  keeps the snapshot's columns, as noted for cross out).
- **The rate limits.** Service-only `clearlist_reserve_apple_call(p_user,
  p_service)` (SECURITY DEFINER, `search_path = ''`, EXECUTE for
  service_role only) takes one call under a per-account, per-service advisory
  lock and the active-account guard: places 240 per rolling hour and 1000 per
  24 hours, eta 120 and 600, weather 120 and 600, answering `retry_after` from
  the window that frees later. Every validated request counts, cache hits
  included; refusals cost nothing. Rows go in `clearlist_api_usage` under the
  service's name with no query, place or coordinate. Any other `p_service`
  (`link-preview`, `parse-receipt`, a different case) raises 22023, so the
  RPC can't spend another endpoint's rows; the scan allowance and the
  link-preview limit count only their own endpoints.
- **The service-only cache.** `clearlist_apple_cache(key, value, expires_at)`
  holds Apple's public answers, shared by every account: no user id; Maps keys
  are `places:v1:<op>:` plus a hash of the request's parts, so free text
  is never stored; weather keys carry only coordinates rounded to 0.01° and
  the zone (both now HMAC-keyed: see the security review below). RLS is on with only the restrictive active-account policy and no
  permissive one, and every client privilege is revoked (anon and
  authenticated hold none of SELECT … TRIGGER), so clients can neither read
  it nor plant a forged answer or breaker. Keys must match
  `^[a-z]+:v[0-9]+:[!-~]{1,180}$` and values are at most 256 KiB as text.
  `clearlist_apple_cache_get` (at most 200 keys) returns unexpired entries,
  with a negative entry as null and a miss absent; `clearlist_apple_cache_put`
  (at most 200 objects with string keys) clamps each TTL to 60 s-30 days,
  keeps the first of a repeated key and prunes up to 200 expired rows
  (`SKIP LOCKED`, so concurrent puts never wait on each other's pruning). Both
  are SECURITY DEFINER, `search_path = ''`, service_role only. The breakers
  (`places:v1:quota`, `weather:v1:quota`) are entries too, so one Apple 429
  stops every account's calls for Apple's `Retry-After`. Account deletion
  needs nothing new: lists go with their owner by FK cascade, usage rows with
  the user, and the cache holds no user.
- **The functions** (`places`, `weather`; gateway JWT plus getUser, per the
  design): without their secrets they answer 503 `*_unconfigured` before
  reading the body, reserving or calling Apple; validation failures cost no
  reservation; a geocode `completion` must parse against
  `https://maps-api.apple.com` with pathname exactly `/v1/search`, no `#` and
  at most 2000 characters, and its `lang` is replaced and paging removed, so
  our token can't reach another Apple endpoint; the Maps access token and the
  WeatherKit token stay in isolate memory, never in the database; both JWTs
  carry exactly Apple's header and claims; weather coordinates are rounded to
  2 places before the Apple request, the cache key and the reply, and
  autocomplete hints to 1; logs carry codes only, never a query, coordinate
  or token. Their tests are `places-handler`, `places-timezone`,
  `weather-handler` and `weather-typical`, with stubbed `fetch`.
- **Residual risk: the team-wide quota.** The limits are per account, and
  accounts are free, so about 25 accounts at their daily places limit could
  use up Maps' 25,000 calls a day (WeatherKit's 500,000 a month is further
  off). Apple's 429 then trips the breaker, which stops our calls but also
  pauses place search or weather for everyone until Apple's `Retry-After`.
  The shared cache and the device caches soften it; a global daily cap would
  bound it. Watching the quotas after release is a ROLLOUT.md step.
  (Superseded: the security review below adds that global budget.)
- **Still to check on staging.** As for link previews, the "simultaneous"
  test is a smoke test (PGlite serialises connections); a two-connection race
  past the hourly limit is a ROLLOUT.md smoke check, with Apple's own answers
  (history windows, the hourly length, the precipitation scale, `eta`'s
  echoed coordinates) and the owner's review of Apple's caching terms.
- Tests: `apple-quota.test.mjs` (every limit and the window that decides, per
  account and per service, queued simultaneous calls, unknown services,
  inactive accounts, privileges and table access for anon, authenticated and
  an account being deleted, the scan balance, expiry, TTL clamps, repeated
  keys, key and size bounds, pruning, negative entries, account deletion),
  `list-places.test.mjs` (every CHECK at and past its edges, with the trigger
  disabled too; ends on insert, update and start moves; older builds' PATCHes
  and merge-duplicates upserts; roles; and a catalog diff showing the file adds
  only the seven columns, their CHECKs, the trigger and its function, the
  cache table with its policy, indexes and service grants, and the three RPCs,
  with no other function body, policy or grant changed), and the place, dates
  and three RPCs in `full-schema.test.mjs`'s every-RPC run.

## 7 November: places and weather security review (local only, not deployed)

A review of the M4 backend (commit `fc9301d1`) found that one request could
spend far more of Apple's quotas than it was charged for, that one Apple 429
took both features down for an hour, and that the cache's keys could be
matched to users. `20261107140100_apple_call_budget` (step A, straight after
`20261107140000`, which is unchanged) and the functions fix them. Line numbers
are the fixed files'.

- **1 (high): a request reserved one call and made up to 13.** A 31-day
  weather range past the forecast made 1 forecast and 12 history calls, and
  moving the coordinates by 0.01° or the zone defeated the cache: about 7,200
  WeatherKit calls a day per account. Fixed: the handlers read the cache
  first and reserve the calls they will make, as `p_cost` on the new
  `clearlist_reserve_apple_call(p_user, p_service, p_cost DEFAULT 1)`
  (0-12; a cache hit is 0 and counts once against the account): the forecast
  as `weather` (`weather/handler.ts:152`), history windows as the new, small
  `weather-history` service (`:234`; 12 a minute, 36 an hour, 60 a day), at
  most 12 a request (`:226`). A global budget per UTC day in the new
  service-only `clearlist_apple_budget` refuses Apple calls (never cache hits)
  for every account once spent: Maps 20,000, WeatherKit 12,900, about 80% of
  Apple's quotas, as constants in the function. The budget row's lock
  serialises reservations per product. A request writes at most one put of
  100 rows (`_shared/apple.ts:155-161`). Worst case per account a day is now
  600 forecasts and 60 history calls, and all accounts together stay under
  the budget.
- **2: the same budget protects Maps** (places 1000 a day and eta 600 a day
  per account had no ceiling across accounts).
- **3: the breaker turned one 429 into an outage.** Cache hits were refused
  while it was up, it lasted an hour without `Retry-After`, and nothing
  limited bursts. Fixed: L1 and table hits are served while Apple is paused
  (`places/handler.ts:183-186`, `weather/handler.ts:150-151`, `:227-228`); the
  breaker is Apple's `Retry-After` clamped to 60-900 s, else 120 s
  (`_shared/apple.ts:206-209`); and the reservation caps each account per
  minute (places 30, eta 20, weather 20, weather-history 12).
- **4: history windows swallowed 429s and refusals** (all windows 429: a 200
  after 12 calls and no breaker; a revoked key: 24 calls). Fixed: a 429 or a
  refused key on any window stops the rest, aborts calls in flight
  (`weatherkit.ts:54` sends nothing once aborted) and stores the breaker or a
  shared `*:v1:refused` entry for 600 s (`weather/handler.ts:241-269`,
  `:74-85`); a refused Maps exchange or call does the same
  (`places/handler.ts:203-206`). While it stands both ops of both functions
  answer `*_unconfigured` without calling Apple. Now: 3 calls for all-429
  windows, at most 6 for a revoked key (the windows already in flight, each
  with its one retry), then none for 10 minutes.
- **5 (privacy): unsalted SHA-256 keys.** With database access, usage rows
  (user, time) joined to cache rows' expiries tied users to keys, and short
  queries or a home's coordinates could be guessed and checked. Fixed: keys
  are HMAC-SHA-256 (`_shared/apple.ts:175-194`) with `CACHE_KEY_SECRET`, or
  a key derived from `SUPABASE_SERVICE_ROLE_KEY` with HKDF-SHA-256 and a fixed
  info string; weather's forecast and day keys too, so the table holds no
  query, coordinate or zone. eta answers (origin at 6 decimals and the hour)
  stay in isolate memory only (`places/handler.ts:143`, `:219`). Every cache
  expiry is rounded up to the next 10 minutes, so a row no longer dates its
  writer's call; breaker entries carry their own `until` and forecasts their
  fetch time, so neither lasts longer for it.
- **6: geocode by text and by completion could share a key.** Fixed with
  `"q"` / `"c"` parts (`places/handler.ts:106`, `:111`); a completion is keyed
  by the path actually called.
- **7: L1 could outlive the table** (a table hit stayed a day in memory).
  Fixed: `clearlist_apple_cache_get` returns each row's remaining seconds and
  L1 keeps a hit for at most that and 10 minutes (`_shared/apple.ts:145`).
- **8: Maps token sharing.** Sharers of one exchange used the first caller's
  signal (502 instead of 504): the exchange now has its own 8 s timeout and
  each caller races its own deadline (`maps.ts:31`, `:71-81`); a 429 on
  `/v1/token` trips the breaker (`maps.ts:54`); a refused token is cleared
  only if it is still the cached one (`maps.ts:103-105`; WeatherKit's too,
  `weatherkit.ts:60`).
- **9: users were charged while Apple was down.** The pauses are checked
  before reserving, and a miss then answers 503 uncharged
  (`places/handler.ts:189-192`, `weather/handler.ts:151`, `:285-288`).
- **10 (SQL): any end date was accepted.** `grocery_lists_event_end_at_finite`
  (validated) and `grocery_lists_event_at_finite` (`NOT VALID`, with a
  ROLLOUT.md pre-check) refuse `infinity`, and the event trigger also drops an
  end more than 366 days after the start (its body copied from
  `20261107140000` with that one condition added).
- **11: the time zone data's licence.** The vendored `tz-lookup` code is
  CC0, but its boundary table comes from timezone-boundary-builder, whose data
  is ODbL-1.0 from OpenStreetMap. The header and `_shared/README.md` now say
  so, with the upstream `tz.js` SHA-256 and the one change made; ROLLOUT.md
  asks the owner to place the OpenStreetMap credit in the apps.
- Tests: `apple-quota.test.mjs` (cost-weighted reservations and their
  `retry_after`, the per-minute caps, the history limit, the global budget
  with its refusals, cache-hit exemption, pruning and table privileges,
  rounded expiries and the read's `ttl`, and a catalog diff of the new file),
  `list-places.test.mjs` (the 366-day rule and infinite dates),
  `places-handler` and `weather-handler` (hits while paused, breaker expiry
  and re-arming on a TTL-honouring store, history 429s and refusals, costs,
  HMAC keys, eta in memory only, L1 bounds, per-caller deadlines),
  `places-timezone` (the HMAC and HKDF derivation against Node's crypto) and
  `apple-logs.test.mjs` (every console method spied while fetches, Apple,
  the cache and the reservation fail with URLs, tokens, queries and
  coordinates in their messages: none reaches a log). Each new SQL rule and
  handler fix was weakened in a scratch copy, seen to fail a test, and
  restored (`cmp`).
- **Residual risks.** The budget counts our calls, not Apple's: Maps token
  exchanges (at most one per isolate every 28 minutes) and attribution
  fetches aren't counted, and Apple's quota day may not be UTC's, so the
  20% headroom covers them; ROLLOUT.md's smoke check 13 compares the two.
  Free accounts can still share out the budget: about 20 accounts at their
  weather and history limits (660 calls a day each), or 13 at their places
  and eta limits (1,600), could spend a day's budget and pause the feature
  for everyone until UTC midnight (cache hits still served); the budget bounds
  Apple's bill and quota, not who gets it. A two-connection race on the
  budget row is a staging check, as for the per-account lock. HMAC keys protect against a database
  reader without the Edge secrets; anyone holding the service-role key can
  derive the HMAC key when `CACHE_KEY_SECRET` is unset. Clients clamp a 503's
  `retryAfter` to at least an hour (design §4.3), so a 2-minute breaker still
  hides the strip for an hour on that device. Neither app's timestamp parser
  reads `"infinity"`; with the CHECKs no new row can carry it, and the
  pre-check finds old ones. `ServerBounds.eventEnd` on both platforms doesn't
  apply the 366-day rule yet (`android/docs/API_CONTRACT.md` §2.1).

## 7 November: trips and nested sharing (local only, not deployed)

Holiday plan M5 (`docs/plans/designs/M5-trips.md`): a list can be a trip
holding stops and sub-stops, and sharing a trip shares the whole tree. The new
risk is data exposure across a shared tree: one wrong root, owner or policy
and a member of one trip reads another's stops, or a stranger's list is pulled
into a group. `20261107150000_trips` (step A) is the whole server side.

- **The access model.** Memberships (`list_shares`) and invites exist only on
  a tree's root, and every list in a tree has the root's owner. Each policy on
  list content asks one helper, `clearlist_tree_role(list)` (SECURITY DEFINER,
  `search_path = ''`, `authenticated` and `service_role` only): 'owner' for the
  list's owner, else the caller's `list_shares` role on `COALESCE(root_list_id,
  id)`, else NULL; one primary-key and one unique-index lookup per row, as
  `is_list_owner` + `is_list_member` cost before. It answers only for
  `auth.uid()` and gives NULL both for a list the caller isn't on and for one
  that doesn't exist. `grocery_lists` reads the row's own root
  (`is_list_member(COALESCE(root_list_id, id), …)`). Denormalised share rows
  (each root membership copied onto every stop) were rejected: every join,
  leave, role change, Stop Sharing and re-parent would have to rewrite them,
  and one missed row leaks or loses access; older apps would also list every
  stop as a separate shared list. With the helper, the `DELETE
  list_shares?list_id=eq.<root>` every app version sends for Stop Sharing cuts
  the whole tree in one statement. The internal `clearlist_list_role(list,
  user)` is the same for any user, EXECUTE for `service_role` only (definer
  code runs it as the owner), so clients can't probe others' memberships; M7's
  `clearlist_bill_list_role` delegates to it.
- **Policies rewritten with the same meaning for every existing list.** The
  eight policies on `grocery_lists` (read, update), `list_items` (read,
  insert, update, delete) and `list_activity` (read, insert) keep their names,
  roles, commands and PERMISSIVE flag; only the expressions change, and
  `root_list_id` is NULL everywhere until an app makes a tree. Proved two
  ways: `trips-rls.test.mjs` runs every SELECT, UPDATE, DELETE and INSERT
  (each list × own and someone else's `user_id`) as owners, editors, viewers,
  a member promoted to the 'owner' role, strangers, another owner, an account
  being deleted, anon and the service role, on a schema with and without the
  file, over shared, personal, owner-row-only, deleted and co-owned lists,
  and requires identical results (anon's `42501 permission denied for
  function` included); and it evaluates the old policies' expressions (read
  from the schema before the file) beside the new ones, row by row for every
  actor's claims, finding differences only on a trip's stop, its plan and its
  feed, and only granting a member of the trip's root what the old expression
  refused (readers for reads and the feed, editors for writes, inserts only
  in the caller's own name). The restrictive active-account policy is
  untouched, so accounts being deleted still reach nothing.
- **Only the owner shapes a tree.** `grocery_lists_tree_guard` (BEFORE INSERT
  or UPDATE OF the four tree columns, SECURITY DEFINER) restores a non-owner's
  writes of `layout`, `parent_list_id`, `root_list_id` and
  `sort_order_in_parent` (as `grocery_lists_guard_owner_columns` does for
  pin, archive and delete), and for the owner computes `root_list_id` from the
  parent and refuses (23514, `clearlist_tree:` + hint) a parent of another
  owner, a parent that isn't a trip, a fourth level, a move of a list that
  has children (live or deleted: so no cycles and no subtree rewrites), a
  shared list joining a tree, and a 51st list. FK checks bypass RLS, so the
  guard checks the parent's owner itself, and it locks the parent `FOR SHARE`
  so a concurrent move of that parent waits and the depth check reads
  committed shape. `UPDATE OF root_list_id` matters: without it an editor
  could point a stop at another trip they edit and show it to that trip's
  members (mutation M4 below).
- **Found while building (design fix): the owner check judged the `user_id`
  the client sent.** The design compared the parent's owner with
  `NEW.user_id`, but this trigger sorts before `trg_grocery_lists_stamp`,
  which only then pins `user_id` back to its stored value for end users. So
  `PATCH grocery_lists?id=eq.<my list> {"user_id":"<Xavi>","parent_list_id":
  "<Xavi's trip>"}` passed the guard and left Olive's list inside Xavi's tree
  with Olive still its owner: Xavi's members would have read it and every
  plan later added to it, and Xavi's 'owner' row would have given him the
  owner role on it. The guard now compares the stored owner (`OLD.user_id`
  for an end user's UPDATE, `NEW.user_id` on INSERT, where RLS requires it to
  be the caller, and for the service role, whose `user_id` isn't pinned).
  Tested by update, insert and both passes of a merge-duplicates upsert
  ("a list can't join another owner's tree, even by naming that owner");
  mutation M11 restores the design's comparison and that test fails.
- **No memberships or invites on stops.** `list_shares_tree_root` (BEFORE
  INSERT or UPDATE OF `list_id` on `list_shares` and `share_invites`, SECURITY
  DEFINER) refuses them with 42501 "Share the whole trip instead.", for every
  caller including the service role. It locks the list row `FOR SHARE`, so a
  share racing that list's move into a tree is refused one way or the other
  (an addition to the design, which read the row unlocked). `accept_invite`
  and `preview_invite` need no change: an invite can't be created on a stop,
  and one left on a list that later moved in can't be used (both require the
  inviter's owner row on that list).
- **Deletes.** Soft-deleting a list (owner-only `deleted_at`) soft-deletes its
  live children with the same instant, and a deleted stop's plans are
  tombstoned (bumped, so members' delta pulls and realtime carry them), by
  `grocery_lists_tree_delete` (AFTER UPDATE OF `deleted_at`, invoker rights:
  the owner may update the whole tree). A child inserted under a deleted
  parent arrives deleted; nothing moves under one. Hard deletes and the
  owner's account deletion cascade through both tree FKs.
- **Bodies that now resolve the root.** `list_items_assignee` (a stop's
  assignee must be on the trip), `list_shares_release_assignments` (leaving a
  trip releases the leaver's plans in every stop) and
  `clearlist_prepare_list_notification` (the actor's role, the audience and
  mutes on the root; items, rate limit and batch rows stay the stop's). The
  push body is 20261107130000's (crossed-out items don't block
  "Everything's done"), not 20261106120000's as the design said: copying the
  older body would have undone M2. Signatures, SECURITY DEFINER,
  `search_path` and grants are unchanged.
- **Every SECURITY DEFINER function that checks membership** (`list_shares`,
  or the helpers, in the schema after every pending file), and what M5 does:

  | Function | Decision |
  | --- | --- |
  | `is_list_member`, `is_list_owner`, `has_list_role` | Unchanged. Still used by `list_shares`, `share_invites` and `list_rsvps` policies (rows only on roots) and, with the row's root, by the `grocery_lists` policies. |
  | `list_items_assignee` | Through `clearlist_list_role` (root). |
  | `list_shares_release_assignments` | Root and every list with that root. |
  | `clearlist_prepare_list_notification` | Role, audience and mutes on the root. |
  | `accept_invite`, `preview_invite` | Unchanged: invites exist only on roots (above). |
  | `set_display_name` | Unchanged: renames the caller's own memberships, all on roots. |
  | `clearlist_set_list_muted` | Unchanged: mutes live on the root membership; a stop's id matches no row and returns false, and the apps mute the trip. (Since `20261107160100` a stop's id resolves to the root and mutes the trip; "12 November: trips × bills seams" below.) |
  | `clearlist_set_rsvp`, `list_shares_release_extras` | Unchanged: RSVPs are the trip's. On a stop members get "Not a member of this list"; the owner could reply there and only the owner reads it. No exposure. |
  | `clearlist_handover_shared_items` | Unchanged: a stop's `user_id` is the trip owner's, so a deleted member's plans go to the owner (tested). |

  No view reads `grocery_lists` or `list_items` any more (the legacy views
  go in step B), and `recipe_imports.list_id` is own-rows only.
- **Plan columns.** Fourteen nullable `list_items` columns with CHECKs: times
  (finite; the end dropped without a start, before it or past a week, and a
  duration dropped beside an end, by `list_items_plan_times`, so a stale edit
  never fails on retry), a local day (1970-9999), the place (lists' CHECKs
  word for word under `list_items_` names), a booking reference (1-200 code
  points, no C0/C1 control), a cost in minor units 0-10⁹ with an ISO code as
  a pair, and M6's travel mode. The `isfinite` CHECKs on `start_at`/`end_at`
  are an addition to the design, following 20261107140100's (no app reads
  `infinity`; an infinite end is dropped by the times rule first). Grants are
  table-wide; owners and editors write them, viewers read them.
- **Older apps** (no capability header: design §3.2). They never send the new
  columns; merge-duplicates upserts and PATCHes touch only the columns they
  name, so their full rows keep a stop's shape and a plan's fields (tested
  for lists, items and an older editor's full item row). An older member app
  lists shared lists through its own memberships, so it sees a trip and never
  its stops.
- **Realtime** publishes the tables without a column list, so the new columns
  arrive with no publication change (tested against a publication created as
  production's), and authorizes each event with the SELECT policy as the
  subscriber, which now resolves the root.
- **Residual risks.**
  1. The concurrency guarantees (the parent's and the list's `FOR SHARE`
     locks, leaf-only moves under races) can't be shown on PGlite, which
     serialises connections; ROLLOUT.md smoke check 6 runs them on two real
     connections.
  2. The 50-list cap counts committed rows, so two inserts racing for the
     last place can both pass. The overshoot is bounded by the owner's
     concurrent requests (only the owner adds stops), and hosted Realtime's
     `in` filter takes 100 values. Accepted.
  3. The guard's errors distinguish a missing parent from another owner's, so
     someone who already knows a list's UUID learns that it exists. Every FK
     does the same (and UUIDs aren't guessable).
  4. The guard doesn't fire on `user_id` alone, so a service-role change of a
     root's owner wouldn't follow into its stops. Nothing does that; end
     users can't change `user_id`.
  5. The parent's `FOR SHARE` lock makes a concurrent edit of the parent row
     (an editor renaming the trip) wait for an owner's stop insert to commit.
  6. Hard-deleted rows' realtime events carry only the key (default replica
     identity), so they don't match `root_list_id`/`list_id` filters; stops
     are soft-deleted and a tree pull removes anything gone. A bootstrapped
     local stack's publication has the snapshot's columns (as noted for cross
     out); production isn't affected.
  7. A stop restored and shared on an older iPhone before the server had it
     becomes a separate top-level shared list (design §3.4); one the server
     already has is refused with "Share the whole trip instead.".
  8. Hosted Realtime must accept `in.(…)` filters (ROLLOUT.md smoke check 1).
  9. The owner may move a childless stop from one of her shared trips to
     another: the first trip's members lose it at once and the second's gain
     it with every plan in it, including those the first trip's members
     added. That is the owner's choice over her own lists, as when she shares
     a list with new people today.
- **Tests.** `trips-rls.test.mjs` (members of the root reach every list and
  plan with their role; strangers, other owners, accounts being deleted and
  anon reach nothing; one Stop Sharing DELETE cuts the tree; removing a member
  releases their plans in every stop; assignees must be on the trip; no
  memberships or invites on stops; the helpers' answers and EXECUTE grants;
  list-notify's roles, audience and mutes through the root; realtime
  publishes the columns; and the two existing-list equivalence proofs),
  `trips-structure.test.mjs` (owner-only shape, the forged-owner case, every
  refusal and its hint, cycles, depth, the 50-list cap, root/layout/order
  consistency and the shape CHECK past the guard, delete cascades, parents
  first, older apps' rows, the plan CHECKs at and past their edges, the times
  rule, plan fields by role, and a catalog diff showing the file adds only
  its columns, constraints, two indexes, six functions and five triggers,
  rewrites only the eight policy expressions and three bodies, and changes no
  grant or publication), and `account-deletion.test.mjs` (a member's plans in
  stops go to the owner; the owner's deletion removes the whole tree). 28
  weakenings of the file in a scratch copy (policies without the root, the
  helper ignoring whose membership it reads, the guard without `UPDATE OF
  root_list_id`, the depth check off by one both ways, the cap off by one,
  shared lists and parents with children allowed to move, the non-owner
  branch removed, the owner check on the sent `user_id`, either share
  trigger missing or without `UPDATE OF list_id`, stop plans not tombstoned,
  the assignee, release and push bodies reading the stop, the internal
  helper granted to clients, the times trigger without `UPDATE OF
  duration_minutes`, viewers allowed to insert or delete, feed entries in
  another's name, a stop keeping any layout, the booking CHECK without C1, no
  cost pair, a stop under a deleted one arriving live) each made a test fail,
  and the file was restored (`cmp`).

## 7 November: bills (local only, not deployed)

Holiday plan M7 (`docs/plans/designs/M7-bills.md` §1): scan or type a
restaurant bill on a shared list and everyone on it picks what they had.
`20261107160000_bills` (step A) is the whole server side: five tables
(`bills`, `bill_lines`, `bill_participants`, `bill_claims`,
`bill_settlements`), seven helpers, five guard triggers, twenty policies, the
realtime publication, the `bill` notification kind and two service-only RPCs.
Personal bills never reach the server.

- **Threat model.** This is financial personal data (what each person ate and
  owes, who paid whom, guests' names) shared among a list's members. The risks:
  someone off the list reading a bill or learning who is on a list (member
  probing); a member forging who created, closed or paid a bill, or naming
  someone else; a member claiming or editing for others; two people taking the
  same last unit; edits to a settled (closed) bill; amounts that overflow the
  maths; an account deletion that either leaks the person (their name stays)
  or breaks everyone else's split (their place vanishes).
- **The access model** (design §1.4; `bills-rls.test.mjs` runs every cell as
  the list's owner, the bill's creator, its payer, another editor, a viewer, a
  stranger, another owner, an account being deleted and anon, each attempt
  rolled back). Members of the list (viewers included) read every bill row,
  join an open bill and set their own claims; owners and editors create bills;
  a bill's managers (its creator, the member whose place pays it, and the
  list's owner, each only while still on the list) edit it, its lines and its
  people, claim for anyone (guests included) and close, reopen or delete it. A
  closed bill is read-only until a manager reopens it; a deleted one has no
  managers. Clients have SELECT, INSERT and UPDATE only (soft deletes, `parts
  = 0` to unclaim), anon nothing, and every table has the restrictive
  active-account policy.
- **One function maps a list to a role.** Every policy asks one of five
  caller-only helpers (`clearlist_bill_role`, `_manages_bill`, `_edits_bill`,
  `_can_join_bill`, `_can_claim`; SECURITY DEFINER, `search_path = ''`, they
  answer only for `auth.uid()` and give NULL/false for ids that don't exist),
  and they reach a role only through the internal
  `clearlist_bill_list_role(list, user)` (service role only, so nobody can ask
  about anyone else). Its body delegates to M5's `clearlist_list_role` (the
  conductor's correction: a stop answers with the role on its trip's root, so
  a trip's members reach its stops' bills with their root role) and adds what
  that helper leaves to callers: the list, and its trip's root, must be live
  (and, since `20261107160100`, its parent stop too).
  `bills-rls.test.mjs` reads the policy and function text back and fails if a
  policy names a membership table or list helper directly.
- **Found while building (design fix): the guards were an oracle.** BEFORE
  triggers run before RLS judges an INSERT, so the design's guards answered a
  stranger who knows a bill's UUID with its data before RLS refused: a line
  insert said "The bill is too large to split" or not (a binary search reveals
  a bill's total), a claim said "Someone already claimed the rest of this line"
  (reveals how much is claimed), a participant insert "too many people", and a
  settlement naming someone said whether they're on the list (member probing,
  the thing the internal helpers exist to stop); each also took a row lock.
  Each guard's INSERT path now first refuses an end user who can't read the
  bill (`42501` "Not a member of this list", the same for ids that don't
  exist) and only then reads it. UPDATE triggers run only on rows RLS already
  let the caller update. ("the guards' refusals tell someone off the list
  nothing"; mutations M28, M31.)
- **Server-owned columns are stamped, whatever is sent.** `bills_guard`:
  `created_by` (the caller; the INSERT policy's `created_by = auth.uid()` sees
  the stamped value), `created_at`, `updated_at`, `last_modified_by`,
  `notified_at` (only the notification RPC sets it), `closed_at`/`closed_by`
  (stamped when `status` changes), no payer at insert, and `id`, `list_id`,
  `created_by` fixed on update. `bill_lines_guard`: `list_id` from the bill,
  `bill_id` fixed. `bill_participants_guard`: `kind`, `list_id`; a member's
  `name` from their profile (a client can't label someone else) and fixed;
  `user_id` and `kind` fixed. `bill_claims_guard`: `bill_id`/`list_id` from
  the line, and the key fixed (an addition: the design let an UPDATE move a
  claim to another line or person, which other members' apps, keyed by
  (line, person), would have shown twice until a refresh). The service role
  (account deletion, the notification) may clear people and set
  `notified_at`; nobody else.
- **Money is bounded and exact.** Amounts are `bigint` minor units 0–10⁹, a
  settlement 1–10⁹, the live lines of a bill at most 10⁹ together and at most
  300 (the bill row is locked `FOR NO KEY UPDATE` while they're added up), at most 50
  live people, quantities 1–999, and claims integer parts (720720 per unit;
  999 units = 719,999,280 fits `integer`). So the maths' products stay below
  2⁶³ on every tier (design §2.3). Additions to the design, following M4/M5's
  CHECKs: `bills_bill_date_range` (1970–9999, so no `infinity`) and
  `bill_settlements_settled_at_finite`.
- **The line lock: a line is never over-claimed.** `bill_claims_guard` locks
  the line row `FOR UPDATE`, then adds up the live places' other claims with
  a fresh snapshot (the trigger function is volatile), so two people taking
  the last Peroni queue on the lock and the second is refused (`23514`
  "Someone already claimed the rest of this line"); a quantity can't drop
  below what's claimed ("More of this line is claimed than its quantity").
  A claim and a line edit both lock the line, then the bill. That isn't a
  global order (the review's N7 corrected this text): `bills_guard` locks the
  bill, then the payer's place (`FOR SHARE`); a returning place locks itself,
  then its lines (and, through the cut's claim updates, the bill). So single-row
  PATCHes can wait in a cycle (bill → place → line → bill), and Postgres
  aborts one with `40P01` (a 5xx the apps retry); residual risk 3. PGlite
  serialises connections, so `bills-claims.test.mjs` proves the check (in
  sequence and within one statement) and reads the guard's body for the lock
  before the sum; ROLLOUT.md's bills smoke check 4 runs it on two real
  connections.
- **Found while building (design fixes): two ways to break that invariant, or
  the deletion.** (1) Removed places' claims don't count, so others may take
  those units; the design let the place come back with its old claims and
  over-claim the line, and nobody could fix it while it was removed. A
  returning place now keeps, on each line, only what's still free (its lines
  locked in id order first; removed lines too since the review's S3, below),
  and a removed line can't come back over-claimed. (2) The design re-checked a claim on every update, so
  `clearlist_release_bills` (which clears `last_modified_by`) would have
  failed, and stopped the account deletion, for anyone who had claimed a line
  later taken off the bill. Only a claim that grows is checked now;
  withdrawing or lowering one always passes. (Mutations M24, M30.)
- **Closed bills are frozen.** An end user's change to any of the bill's own
  fields on a closed bill raises "Reopen the bill to change it" (unless it
  reopens it; the write that deletes it changes nothing else), and the line,
  participant and claim policies require an open bill, which the guards check
  again after their locks (below). The payer can't be removed ("Choose another payer first"),
  must be a live place of this bill, and that place is locked `FOR SHARE`
  while it's checked, so a concurrent removal of it waits or wins (an addition
  to the design).
- **Settlements** (no UI until M8): two different parties on the list (an
  account or a guest name), recorded by a party, the list's owner or a manager
  of the bill; afterwards an end user changes only `settled_at` and
  `deleted_at`.
- **Notification** (`clearlist_prepare_bill_notification`, service only):
  creator-only, once per bill (`notified_at` under the bill's row lock;
  nothing is recorded while nobody else is on the bill), one bill a minute per
  person and list, to the other live member places that are active, still on
  the list and not muting it. As M5's list notification does, mutes are read
  on a stop's trip root (where memberships live), and the rate-limit row stays
  the stop's: a deviation from the design's body, which read mutes on the
  stop and so would have alerted members who muted the trip.
  `bill-notify.test.mjs` covers it; list-notify's handler is tested in
  `bill-notify-handler.test.mjs`. The Edge side (parse-receipt's `mode:
  "bill"`, with the grocery path pinned byte for byte by
  `receipt-snapshots.mjs`, and list-notify's kind `bill`) came separately
  (`e4c18791`) with its own tests; this entry covers the database.
- **Account deletion (GDPR).** `delete-account` calls
  `clearlist_release_bills` after the handover and before the Auth delete
  (needs a pending deletion; retry-safe). The person's places on other
  people's bills become `former` (no account, no name) with their claims, so
  co-members' amounts don't change; their settlements keep the amount without
  naming them; every `created_by`, `closed_by` and `last_modified_by` naming
  them is cleared. Bills on lists they own go with those lists. The foreign
  keys (`ON DELETE SET NULL`) and `bill_participants_guard` (a referential
  `SET NULL` runs as an UPDATE with no caller, verified on PGlite) give the
  same result at the Auth delete for an older `delete-account`, except the
  bare `last_modified_by` ids. Owner decision (design D8): keeping an unnamed
  place on others' bills rests on co-members' legitimate interest in an
  accurate shared record.
- **M7 backend review (12 November), fixed in the same unreleased file.**
  The review's ranked findings and what changed (each with a test that
  failed before):
  - **S1, a close racing a write.** RLS judged "open" on the statement's
    snapshot, so a line write queued behind a close got the closed row and
    passed, and claims and joins took no bill lock at all. Now
    `bill_lines_guard` reads the status under its bill lock,
    `bill_claims_guard` takes the bill `FOR SHARE` after the line (it
    conflicts with the close's row lock, so they queue) and needs it open, and
    `bill_participants_guard` reads it again without a lock (a lock there
    would take place → bill against `bills_guard`'s bill → place). The
    refusal is `42501` "Reopen the bill to change it" or "The bill was
    deleted": what RLS gives for a closed bill, so the apps' mapping (a claim's
    `23514` is "Someone already claimed…") is unchanged. PGlite has one
    connection, so a data-modifying CTE stands in for the second session (its
    close is invisible to the write's RLS check, as a concurrent commit is);
    ROLLOUT.md bills check 4 runs it on two connections.
  - **S3, the cut skipped removed lines.** A place restored while its line was
    removed kept a claim others had taken, so the line couldn't be restored
    (and, raced, came back over-claimed). The cut now covers every line the
    place has claims on; a removed line's other claims can't grow, so it's
    exact, and the line lock serialises it with a restore.
  - **S4, N9–N11, N14, the scan reply** (`bill-validation.ts`): the merchant
    is cut to 200 code points (it was 200 graphemes, which the table refused);
    dates start in 1970; included VAT doesn't count toward the 10⁹ cap; a
    display-only unit price, subtotal, printed total or included VAT over 10⁹
    becomes null instead of failing the scan; unpaired surrogates are removed;
    the 300-line cap counts the lines left after promotions and nameless lines
    are dropped, as `TOO_LARGE` "This bill is too large to split." (it was a
    502 "unexpected format").
  - **N12, N13, text cleaning** (`_shared/notice-text.ts`, `\u` escapes now):
    ZWJ and ZWNJ stay between two characters (emoji, Persian, Indic); the soft
    hyphen, U+180E, the invisible operators, the deprecated format controls,
    tag characters (an emoji tag flag excepted), U+FFF9–FFFB and the Hangul
    fillers are removed too. Every kind's alert cleans the actor's name and
    the list's name and emoji.
  - **N2:** the write that deletes a closed bill changes nothing else.
  - **N3:** `bill_settlements_guard` pins columns only for the caller's own
    write (`pg_trigger_depth() = 1`), so a bill's `ON DELETE SET NULL` reaches
    its settlements even in a session carrying a JWT.
  - **N5:** the guards refuse a member who doesn't manage the bill (a line
    insert, a claim for someone else) before any row lock, after the
    off-the-list check, so the oracle fix above stands;
    `clearlist_prepare_bill_notification` checks the creator before it locks
    the bill and again under the lock. Tests read the row's `xmax` to show a
    refused write locked nothing.
  - **N6:** line edits lock the bill `FOR NO KEY UPDATE`, so the foreign-key
    checks of new places, claims and settlements (`KEY SHARE`) don't wait.
  - **N1 (decided, no change):** a viewer whose place pays the bill manages
    it, as design §1.1 says; §1.4 and API_CONTRACT §2.11 now say so.
  - **S2 (clients):** the availability probe is
    `bills?select=id&id=eq.<zero uuid>`, a primary-key miss
    (`select=id&limit=1` walked every bill through the RLS helpers for someone
    who sees none); a test checks the plan.
  - **Docs:** N7 (lock order, above), N16 (realtime DELETEs, API_CONTRACT
    §4.7), N17 (ROLLOUT: an old parse-receipt reads a bill scan as a grocery
    scan; a first claim arrives as an INSERT), N18 (`notified_at` is S/R).
  - **Deferred** (residual risks 9–11): N4, N8, N15.
- **Residual risks.**
  1. The line lock, the payer's `FOR SHARE` lock, the returning-place cut and
     a close racing a write can't be shown concurrent on PGlite (ROLLOUT.md
     bills check 4).
  2. The 50-people cap counts committed rows without a lock (as M5's 50-list
     cap), so concurrent joins can overshoot by the number of racing
     requests; the maths handles any number. Accepted.
  3. Deadlocks: a multi-row UPDATE of several lines racing a claim on one of
     them; and single-row PATCHes in a cycle, a payer change (bill → place)
     against a returning place (place → lines → bill, through the cut) and a
     line edit (line → bill). Postgres aborts one with `40P01`; the apps send
     one row per PATCH, and a 5xx is retried.
  4. A creator or payer demoted to viewer still manages the bill ("while
     still on the list", as designed), and so does a viewer whose place is
     made the payer (N1, design §1.1 and §1.4).
  5. A member's place keeps the name their profile had when they joined.
  6. A list that stops being shared keeps its bills on the server, out of the
     apps' reach (design D14), and its former members can't read them.
     Sharing it again doesn't bring them back. Stop Sharing gives the
     owner's copy new ids (API_CONTRACT §5.12), so the next share uploads a
     new row, and the old row is left with its bills. Only the owner can
     still read them, through the API. They go with the owner's account.
     (Corrected by the seams review, S5: this said they came back.) A
     soft-deleted list's bills are hidden from everyone, its owner included,
     until it's restored.
  7. Someone who knows a line's and a place's UUIDs and is on the list learns
     whether they're on the same bill ("The claim is for another bill") — the
     same answer as for an id that doesn't exist, and they can read both.
  8. A former member's place still counts as the payer; in `one_paid` mode the
     others owe an unnamed former member until a manager changes the payer.
  9. **M8 input (N4):** each amount is at most 10⁹ and so are the lines
     together, but the extras aren't capped with them: a bill can total up to
     4×10⁹ (lines + service + tip + tax), and one share can then exceed a
     settlement's 10⁹ cap. The M8 design picks one bound (cap the total in the
     guards, or widen `amount_minor`). parse-receipt already refuses a scanned
     bill over 10⁹.
  10. **Defence in depth (N8):** clients hold table-wide INSERT and UPDATE, so
      the server-owned columns (`created_by`, `notified_at`, `closed_*`,
      `list_id`, a claim's `bill_id`) are protected by the guards alone.
      Column-level grants would add a second layer; deferred.
  11. **M8 notes on settlements (N15):** the currency isn't tied to the
      bill's; a party may delete the other party's record; an owner may record
      up to 10⁹ between two guest names that aren't on any bill.
  12. A join racing a close: the place guard reads the bill without a lock, so
      a join whose guard ran just before the close committed still lands (as
      if just before the close). Lines and claims queue on the bill and can't.
  13. Realtime DELETEs (an owner's list delete, an account deletion) are
      key-only and unfiltered, so other lists' bill-row UUIDs can reach a
      subscriber; the apps ignore keys they don't hold (API_CONTRACT §4.7).
- **Tests.** `bills-rls.test.mjs` (members read everything of their list and
  nobody else anything; the full matrix; the stamped creator and idempotent
  inserts; a stop's bills through the trip root and Stop Sharing; deleted
  lists and trips, leaving a list; the guards' refusals hide everything from
  someone off the list; the helpers' answers and EXECUTE grants; every policy
  through the bill helpers and the grants), `bills-claims.test.mjs` (over-claim
  and quantity, the line lock, a returning place, closed bills, forged
  server-owned columns, the payer, settlements, the bounds),
  `bill-notify.test.mjs` (once per bill by the creator to the other members;
  guests, former members, mutes, inactive accounts and the throttle; nothing
  marked while nobody else is on it; a stop's mutes on the trip),
  `bills-schema.test.mjs` (a catalog diff: the file adds only its tables,
  indexes, constraints, the twenty policies with their exact expressions, five
  triggers, fourteen SECURITY DEFINER functions with `search_path = ''` and
  their EXECUTE grants, and only widens the kind CHECK; realtime publishes the
  five tables, every column), `full-schema.test.mjs` (deleting an account,
  by the RPC and by the foreign keys alone; the bill tables beside every other
  surface the apps use), `account-deletion*.test.mjs` (the release step's
  order, failure and retry, and its RPC) and `bootstrap.test.mjs` (nine
  published tables). 32 weakenings of the file in a scratch copy (the create
  policy without the role check; the claim limit off by one both ways; the
  guard not keeping `created_by`; the role helper without `search_path`,
  ignoring a deleted list or a deleted trip, or reading `list_shares` on the
  list itself instead of delegating to the trip root; anyone claiming for
  anyone; managers who left the list still managing; closed bills not frozen;
  lines and people editable on a closed bill; members added who aren't on the
  list; member names not stamped; no restrictive policy; a table left out of
  the publication; the internal helper granted to clients; the release keeping
  a payee, or a former member's name; the payer removable; a settlement with
  one party twice; alert mutes read on the stop; a bill announced twice; a
  returning place keeping claims others took; a claim's key movable; the
  quantity allowed below the claims; 301 lines; the claim and settlement
  guards checking before the caller's access; no line lock; every claim update
  re-checked; a payer from another bill) each made a test fail, and the file
  was restored (`cmp`). One of them (managers who left still managing) first
  survived, because the guards' membership checks already refuse those
  writes; a test now asks the helpers directly.
  The review's fixes added, in `bills-claims.test.mjs`, "a returning place is
  cut on removed lines too…", "a close or delete that lands while a write
  waits stops it…" (the CTE stand-in, plus the re-reads' and locks' places in
  the guards' text), "the write that deletes a closed bill changes nothing
  else" and "a bill's hard delete unlinks its settlements…"; in
  `bills-rls.test.mjs`, "a member who may not make a change is refused
  before any row lock is taken" (the row's `xmax` after a rolled-back
  savepoint), "the apps' availability probe is one primary-key lookup…" (the
  plan) and "a viewer whose place pays the bill manages it…"; in
  `bill-notify.test.mjs`, "the caller is authorised before the bill is
  locked…"; in `bill-parse.test.mjs`, the 300-line count after cleaning, the
  table bounds (200 code points, 1970), included VAT, display-only amounts,
  unpaired surrogates and the joiners and invisible characters; in
  `bill-notify-handler.test.mjs` and `list-notify.test.mjs`, merchants and
  every kind's actor and list name. Two existing assertions changed with the
  behaviour they pinned: the line guard's lock is `FOR NO KEY UPDATE`, and a
  place restored while its line was removed is now cut (the old assertion
  that the line then couldn't come back was the S3 bug; a line still can't
  come back over-claimed after its quantity was cut while removed); the
  handler's 301-line reply is `TOO_LARGE`. 16 weakenings of the file (each
  re-read removed, the claim's bill lock taken `FOR KEY SHARE` or not at all,
  the line lock back to `FOR UPDATE`, each manager check before the locks
  removed, the cut skipping removed lines again, the settlement guard pinning
  a referential `SET NULL` or nothing, a delete rewriting a closed bill, the
  notification locking before it authorises or not re-checking under the
  lock, a viewer payer not managing) and 23 of the Edge code (each new
  invisible character, joiners kept or all stripped, tag flags, surrogates,
  the merchant by graphemes, dates before 1970, included VAT counted or
  fatal, each display-only amount fatal, lines counted before cleaning or off
  by one, alert names not cleaned) each made a test fail, and the files were
  restored (`cmp`).

## 12 November: trips × bills seams (local only, not deployed)

`20261107160100_trip_bill_seams.sql` fixes the review of the seams between
M5 (trips), M6 and M7 (bills). The backend findings are S2, S3, S8 and the
docs of S5. S1, S4 and S5's re-keying are the apps', S6 is kept as designed,
and S7 is M8 input. The file replaces three function bodies. Signatures,
SECURITY DEFINER, volatility, `search_path`, owners and grants are
unchanged, and there are no table, policy, trigger or row changes. Each fix
has a test in `trip-bill-seams.test.mjs` that failed without the file.

- **S3, a stop's bills followed it to another tree.** A bill's access is
  read from its list's current root, and `bills.list_id` never changes. So
  the owner moving a stop to another trip, or out to the top level, handed
  the bill's people, guest names, claims and settlements to the new tree's
  members and cut the trip's own off. Any build that knows trees could do
  it: the personal backup's stale shape (SYNC_SPEC §11.8), a tree upload's
  "live elsewhere → upload (it moves)", or Move Out of Trip.
  `grocery_lists_tree_guard` now refuses it: SQLSTATE `23514`, message
  `clearlist_tree: a list with bills can't change trips`, hint `has_bills`.
  - **What pins a list:** any `bills` or `bill_settlements` row whose
    `list_id` is the list, live or soft-deleted. The member read policies
    don't filter `deleted_at`, so a deleted bill's rows and a deleted
    settlement's parties stay readable as tombstones, and the apps pull them.
    Lines, places and claims carry their bill's list and cascade with it, so
    checking `bills` covers them. A settlement without a bill still names two
    of the trip's people. Only a hard delete (service role) unpins a list.
    End users can't restore a deleted bill (`clearlist_bill_manager` needs it
    live).
  - **Which moves:** an owner's UPDATE whose new root differs from
    `COALESCE(OLD.root_list_id, OLD.id)`. That covers out to the top level,
    under another trip or one of its stops, and a top-level list (such as
    the row Stop Sharing leaves) into a trip. Within the tree a list moves
    freely. The check runs only on the UPDATE pass. A merge-duplicates upsert
    runs the INSERT pass on the proposed row first, and only the UPDATE pass
    knows the stored row; a new row has no bills. So a tree upload's or the
    first share's rows that keep a stop where it is pass (tested; a mutation
    checking the INSERT pass is caught).
  - **Order of checks:** after `has_children`, and after `shared`, so a
    shared list still gets `shared` as before. Then `too_many`. A
    non-owner's write keeps the old shape before any check, as before, so an
    editor's stale row is never refused.
  - **The other paths that change a list's root, checked:**
    - Make This a Trip and Turn Back into a List are layout writes on a
      root, with no root change (tested).
    - Stop Sharing, the owner's tree-plan detach, `detachRefusedStop` and the
      re-adoption give the copy new ids. They INSERT new rows (no bills) and
      leave the old rows where they are (tested).
    - Move Out of Trip's PATCH is refused (tested).
- **S2, no way to mute a trip from a stop.** `clearlist_set_list_muted`
  matched `list_shares` on `p_list`, and memberships, so mutes, exist only on
  roots. A stop's id matched nothing and returned `false`, which
  `trips-rls.test.mjs` pinned. It now resolves `p_list` to
  `COALESCE(root_list_id, id)` first. A list outside a tree is its own root,
  so every existing call gets the same answer. It still returns whether a row
  matched: a non-member, by a stop or the root, and an id that isn't a list
  get `false` and change no row. "Account unavailable" and "Invalid mute" are
  unchanged. list-notify already read mutes on the root, so a stop's bill
  alert now skips someone who muted from the stop (tested).
- **S8, a sub-stop restored under a deleted stop showed its bills.**
  `clearlist_bill_list_role` checked only the list and its root. It now also
  needs the parent to be live. A tree is at most three levels, so the parent
  and the root are every ancestor. No app restores a list; a hand-made PATCH
  could. The bills are hidden from everyone again, owner included, until the
  stop is back, and the role answers as before everywhere else (tested).
- **S5 (docs):** residual risk 6 of "7 November: bills" and M7 design §1.2
  said a list's server bills come back if it's shared again. Stop Sharing
  re-identifies the owner's copy, so they don't; both now say so.
- **Older builds.** Pre-M5 builds never send the tree columns, and no build
  sends a stop's id to the mute RPC or restores a list. M5 and M7 builds
  treat any `clearlist_tree:` 23514 as a tree refusal whatever its hint (the
  hint is only logged: iOS `SupabaseError.isTreeRefusal`, Android
  `SupabaseError.TreeRefused`). So a move refused with `has_bills` behaves
  like any other tree refusal on those builds:
  - a structure PATCH drops the shape, the stop snaps back into its trip and
    a tree pull follows (`sendListMetadata`);
  - Move Out of Trip throws and changes nothing, under the generic "Connect
    to the internet to move a stop out of a shared trip.";
  - a tree upload detaches the refused row on that device as a personal
    top-level list with new ids, never retried, and the server row keeps its
    trip and bills (`detachRefusedStop`);
  - the personal backup skips the refused list (bulk rejection, then per
    list; the ledger isn't updated), so the list is re-sent and refused on
    each run until the device's copy matches the server. One extra POST a
    run; the rest of the backup lands.

  Mapping `has_bills` to its own message, and dropping the backup's shape on
  a refusal, are the apps' changes (review S3).
- **Residual risks.**
  1. A first bill or settlement created on a stop at the moment the owner
     moves that stop can land after the guard's check. The guard sees only
     committed rows. The insert's foreign-key check takes `KEY SHARE` on the
     list row, which doesn't conflict with the move's row lock, and its RLS
     check reads the statement's snapshot. Closing this needs bill and
     settlement inserts to lock the list row `FOR SHARE` and re-check the
     role under the lock, a change to M7's guards. It's deferred: it needs a
     stale device's, a backup's or Move Out's move to meet a member's first
     bill on that stop within one transaction. PGlite can't show it either
     way.
  2. A list's bills pin only that list. That's enough, because a stop with a
     sub-stop can't move at all (`has_children`), nor can a trip.
- **Tests.** `trip-bill-seams.test.mjs`, 7 tests:
  - the refusal by PATCH, structure group and upsert, across, into a personal
    trip and out, with trip R's people keeping the bill and R2's never
    seeing it;
  - moves within the tree;
  - a deleted bill alone, a settlement alone (deleted or not), and a hard
    delete unpinning;
  - a top-level list (Make This a Trip allowed; after Stop Sharing, refused
    into a trip) and Turn Back into a List;
  - upserts in place and re-identified rows;
  - the mute from stops, roots and plain lists, for non-members and unknown
    ids, and in a stop's bill alert;
  - the restored sub-stop;
  - a catalog diff: only the three bodies change, with check function bodies
    on, as in production.

  Existing assertions changed with what they pinned. `trips-rls` now expects
  a stop's mute to answer `true` and set the root's row. `bills-schema.test.mjs`
  and `trips-rls`'s realtime test now start from the schema just before their
  file (`version >=`, as `trips-structure` does), because a later file
  replaces their functions. 14 weakenings of the file each made a test fail,
  and the file was restored (`cmp`):
  - no refusal out, or across;
  - settlements not pinning;
  - only live bills pinning;
  - every move of a list with bills refused;
  - the check on the INSERT pass;
  - the top-level check without the move test;
  - the mute on `p_list` only, or always `true`;
  - the role ignoring the parent, or joining the root twice;
  - the mute without SECURITY DEFINER;
  - the role VOLATILE;
  - the guard without `search_path`.

## 12 November: balances (local only, not deployed)

Holiday plan M8 (`docs/plans/designs/M8-balances.md` §3): balances, settle
up, payment links, currencies, quick expenses and recurring shared bills.
`20261107170000_balances.sql` (step A, after `20261107160100`) is the
server side. Balances themselves are never stored: each phone derives them
from the bills and settlements it already syncs. The file adds one table
(`bill_recurrences`), nullable columns with CHECKs on `bills`,
`bill_settlements` and `clearlist_profiles`, a widened `bills_source_check`,
two cap triggers, a template guard, seven functions, a replaced settlement
UPDATE policy and two replaced bodies (`bill_settlements_guard`,
`clearlist_release_bills`). It changes no rows and no other policy, grant or
function; `balances-schema.test.mjs` diffs the catalog across the file alone,
function bodies included.

- **Threat model.** Payment handles are personal data that must reach only
  people who share a list with their owner (member probing through the RPC is
  the risk). Settlements are money records both sides rely on: forged
  attribution (who recorded it, who paid), a payer erasing the recipient's
  record, invented guests absorbing a debt, the same payment counted twice
  by two phones, and edits after the fact. Recurring bills are made by the
  server for clients, so a client forging "this bill is a template's"
  (`source`, `recurrence_*`) or a template's counters, the marker that lets
  the RPC write them, and two phones making one occurrence twice are the
  risks. The gross cap closes M7's N4 (a share past a settlement's 10⁹).
- **Decisions (design §3.3).** One bound: a bill's gross total (live lines +
  service + tip + tax) ≤ 10⁹, on every tier; settlements stay 1–10⁹ per row,
  bigger nets chunk into rows of one `group_id` (N4). A bill's settlement is
  in the bill's currency; a list-level one in any (N15). Undo and restore:
  the recorder, the recipient or the list's owner (superseded on 13 November
  by "both sides agree", the next section); `settled_at` is fixed
  after insert (N15). A guest party must be a guest on a live bill of the
  list's tree, NFC and any case; someone who left can still be named while
  they hold a live place on a live bill of the tree (N15). The same payment
  within five minutes is `23505` under an advisory lock (two phones). Trip
  settlements are unlinked and sit on the root; a bill's settlement sits on
  the bill's own list (conductor C1 / seams S7); trip balances count both.
- **The oracle order holds.** Every new INSERT path refuses an end user who
  isn't on the list (`42501` "Not a member of this list") before it reads
  anything: `bill_settlements_guard` before the party, guest, currency and
  duplicate checks; `bill_recurrences_guard` before the shares and payer; the
  RPCs before their reads (`clearlist_add_recurring_bill` answers
  `forbidden` for a missing template exactly as for someone else's, and only
  then locks it; `clearlist_payment_links` gives the same `42501` for a
  stranger, someone who left, a deleted list and an id that isn't a list).
  The cap triggers fire after the M7 guards (BEFORE triggers fire by name:
  `bills_guard` < `bills_limits`, `bill_lines_guard` < `bill_lines_limits`;
  the schema test reads `pg_trigger`), so a stranger probing a bill's total
  still gets `42501`, and a closed bill "Reopen the bill to change it".
- **Server-owned columns.** Templates: `created_by` (the caller),
  `next_index`, `next_due` (always recomputed from the anchor and index),
  `last_bill_id`, `id`, `list_id`, `created_at`. Bills: a client's
  `recurrence_id` / `recurrence_index` are dropped at insert and kept on
  update, `source = 'recurring'` becomes `manual` at insert and a bill's
  `recurring`-ness never changes. Only `clearlist_add_recurring_bill` writes
  them, marking its transaction with `set_config('clearlist.recurrence',
  <template>, true)` (transaction-local, cleared before it returns, and
  matched against the row's own template id). PostgREST runs only functions
  of the exposed schemas, so clients can't set the marker; an operator's SQL
  session could (residual risk 7). Referential `SET NULL`s
  (`pg_trigger_depth() > 1`) and the service role pass, as M7's N3.
- **The RPC, once per occurrence.** Authorise (owner or editor, live list),
  then `SELECT … FOR UPDATE` the template, then compare `p_index` with
  `next_index` (`exists` / `stale`), `paused`, and due (`next_due` ≤ UTC
  tomorrow). It writes the bill through the M7 guards as the caller (the new
  bill's creator, so its manager), then advances `next_index` in the same
  transaction; the unique `(recurrence_id, recurrence_index)` index refuses a
  second bill whatever races. PGlite can't show two sessions, so the tests
  read the body for the lock's place and ROLLOUT gets a two-connection check.
- **Payment handles.** Three columns with format CHECKs (whoever writes),
  written only through the existing own-row UPDATE policy; profiles stay
  owner-only for SELECT. Co-members read them only through
  `clearlist_payment_links`, scoped to the caller's list's tree (its root's
  owner and `list_shares` rows), active accounts only. Account deletion clears
  them in the release step, and the row goes with the Auth delete.
- **fx.** `clearlist_reserve_fx_call` (service only): 10 / 60 / 300 requests a
  minute / hour / day per account in `clearlist_api_usage` (endpoint `fx`;
  the table has no endpoint CHECK, and the scan allowance counts only
  `parse-receipt`), one advisory lock per account, the same three reply
  shapes as the link-preview limit. The rates sit in the user-free
  `clearlist_apple_cache` (`fx:v1:latest`, 30 days, which is the put's
  existing maximum; `fx:v1:pause`); no cache change was needed.
- **Found while building (deviations from the design's SQL, each the safer
  reading; design §3.2 says the migration is the authority):**
  1. **Templates that could never make a bill.** 50 shares plus a payer
     outside them is 51 places, which M7's `bill_participants_guard` refuses,
     so the RPC would fail on every pull forever. The guard now refuses such
     a template ("The bill has too many people").
  2. **Resuming a template whose parts no longer add up.** The release takes
     a deleted account's share out and pauses the template; the design's
     guard re-checks shares only when they change, so a plain resume would
     make bills with that share unclaimed for good. Resuming now also needs
     the parts to add up ("The shares must add up to the whole bill"); a
     member who merely left the list doesn't block it (their share is
     unclaimed on new bills, as designed).
  3. **NFC everywhere guests are compared.** The design normalised guest
     names in the party checks but compared with `lower()` alone in the
     duplicate-payment lock and check, the template's guest de-duplication
     and the RPC's guest-payer match. All use `lower(normalize(…, NFC))`.
  4. **Evaluation order.** The template guard's shape checks are separate
     `IF`s (SQL doesn't promise OR's order, and `jsonb_array_length` /
     element reads raise on other shapes); a missing key reads as NULL and is
     refused (`COALESCE`), tested key by key.
  5. **The release** keeps a template's remaining shares in order (`WITH
     ORDINALITY`) and updates a profile only when it has a handle.
  6. Consequences of the design, now pinned: `settled_at` `infinity` is
     "more than a day ahead", so it's stamped now (M7's test expected the
     CHECK to refuse it; it now uses `-infinity`); the duplicate check runs
     in the guard, before RLS, so a member who may not record a payment
     between others gets `23505` rather than `42501` for one that's already
     there (they can read every settlement of the list); the guard keeps
     `created_at` for everyone, so the tests age rows with triggers off as
     the superuser, not "with the service role".
- **Existing assertions changed with what they pinned.** `bills-rls`: the
  renamed UPDATE policy, and the seeded settlement's guest is now on a bill.
  `bills-claims`: the settlement test's rows get distinct amounts (the
  duplicate rule), `infinity` → `-infinity`, and each extra's 10⁹ bound is
  tried on a bill with no lines (M7's test set 10⁹ on a bill with lines,
  which the gross cap now refuses: the design's "M7's tests unchanged" can't
  hold there). `bootstrap`: ten published tables (eleven with
  `20261107190000`'s `plan_votes`). `full-schema`: the M8 surfaces beside the
  others and the deletion lifecycle's new effects.
- **Residual risks.**
  1. The duplicate window refuses an honest second identical payment within
     five minutes (same people, currency and amount; the owner set five, was
     ten, a52e5795). The apps say "Someone already recorded this payment.";
     owner decision (design §12.3 step 5). Since 13 November a backstop only
     (next section).
  2. Templates trust their creator's parts (the server checks only that
     they're integers adding up to one unit; weights are display only).
  3. Column-level grants are still deferred (N8): the new server-owned
     columns are protected by the guards alone.
  4. Several `fx` isolates may fetch upstream at a slot's start.
  5. The settlement lock, the duplicate check's fresh snapshot and the RPC's
     row lock can't be shown concurrent on PGlite (ROLLOUT "Balances" checks
     1 and 2).
  6. Changing a template's `anchor_date` or `repeats` keeps `next_index`, so
     its next date moves with them, possibly into the past (the next pulls
     then make those dates' bills, up to 12 a pull). The apps should change a
     schedule by replacing the template (delete it, make a new one).
     **Quantified (M8 review N3, 13 November):** `next_index` never
     decreases and an edited anchor can't be before today − 62 days, so
     schedule edits can back-fill at most about 10 weekly, 5 biweekly or 3
     monthly bills over a template's whole life (probe R1: a monthly template
     edited to weekly from 62 days ago makes 9 more; a second such edit makes
     none; a new weekly template anchored 62 days back makes 10, as its
     creator asked). A list back from the bin makes at most four a template
     (the next section, N4).
  7. Any SQL session that sets `clearlist.recurrence` (an operator's, not
     PostgREST's) can write the recurrence columns for that template.
  8. With an older `delete-account` (the Auth delete alone), a deleted
     account's id stays in templates' `shares` JSON (no foreign key); it
     names no one, and new bills skip it. The release removes it.
  9. ~~The 20-template cap counts committed rows without a lock, like M5's
     50-list cap; racing inserts can overshoot by the number of requests.~~
     Closed on 13 November (review N7): it counts per tree under a per-tree
     advisory lock.
  10. `settled_at` can still be any past instant (only the future is
      clamped); it's display order only, never counted.
  11. Former members (deleted accounts) can't be settled with; their share
      of a balance is shown, not settleable (design §1.5).
- **Tests.** New: `balances-schema.test.mjs` (3: the catalog diff with
  bodies, constraint and policy text, grants, EXECUTE, trigger order; the
  publication; the second probe's plan), `settlements-rules.test.mjs` (10,
  the settlement matrix), `bills-cap.test.mjs` (3), `recurrences-rls.test.mjs`
  (6, the template matrix), `recurrences-make.test.mjs` (9),
  `payment-links.test.mjs` (6), `fx-quota.test.mjs` (4; also the cache keys'
  30-day TTL). Updated: `account-deletion.test.mjs` (+1, delete-account's SQL
  order with M8 rows), `full-schema.test.mjs`, `bills-rls.test.mjs`,
  `bills-claims.test.mjs`, `bootstrap.test.mjs`. The new files share one
  database each (`balances-fixture.mjs`), every test in a rolled-back
  transaction and every statement in a savepoint.

  83 weakenings each made a test fail, and the file was restored (`cmp`
  against a pristine copy). 79 were of the migration:
  - settlements (20): the UPDATE policy letting the payer undo; the currency
    check, the guest check, NFC in the guest match and in "the same party
    twice", each removed; the left-member place check removed, widened to any
    bill anywhere, or counting removed places; the duplicate window removed,
    at 1 minute, without the lock, without `s.id <> NEW.id`, counting deleted
    rows, ignoring groups, or per list instead of per tree; `settled_at` or
    the paid fields not fixed; a far-future `settled_at` kept; the off-list
    refusal moved after the reads; the paid fields allowed without a group;
  - the cap (8): ignoring tax, or service on the line path; counting deleted
    lines on either path; off by one on either path; not checked on a
    restore; the triggers named to fire before the M7 guards;
  - forgery (5): clients setting `recurrence_id` or `source = 'recurring'`
    on insert, changing a recurring bill's source, winding a template's
    counters back, or naming its creator;
  - the template guard and its managers (17): unchanged shares re-checked;
    the sum, member, duplicate-guest checks removed; weight read without
    `COALESCE`; 51 shares; weight 0; the 50-people cap off; 21 templates; a
    63-day anchor; no payer required; resume without the parts check; a
    released payer not pausing; resume not skipping passed dates; the
    owner's or the paying member's management removed; managers who left
    still managing;
  - the RPC (10): no `FOR UPDATE`; viewers let in; due at +2 days; not
    advancing `next_index`, closing the bill or setting the payer; keeping
    members who left; ignoring paused; no `stale`; monthly as 30-day steps;
  - payment links and the release (12): the RPC returning another list's
    members, inactive accounts, not resolving a stop, serving strangers;
    each handle CHECK loosened (Monzo 41 characters or a trailing hyphen,
    PayPal 21, Revolut 2 or uppercase); the release leaving a handle, the
    person's shares, or the payer;
  - fx's limit (7): 11 / 61 / 301; counting every endpoint; `retry_after` one
    row off; inactive accounts allowed; clients allowed to call it.

  And 4 of `fx/handler.ts` (design §11.1's targets, against T3's
  `fx-handler.test.mjs`): the slot offset at 15:00, stale rates not served,
  the pause not stored, the reservation skipped on a cache hit. Two first
  survived and the tests were strengthened: managers who left still managing
  (the read policy already hides the row from them, as in M7; the test now
  asks the helper directly), and `retry_after` one row off (every row of a
  full window shared one timestamp; the test now spreads them).

## 12 November: plan votes (local only, not deployed)

Holiday plan M9.4 (`docs/plans/designs/M9c-votes-web-trip.md` part A):
members of a shared trip vote for the plans in a stop's Ideas, and the board
sorts by votes. `20261107190000_plan_votes` (step A) is the whole server
side: one table, one RPC, two clean-up triggers, two policies and the realtime
publication. Personal trips have no votes; nothing is stored for them.

- **Threat model.** A vote is a small opinion row tied to a person on a trip.
  The risks: someone off the trip learning who is on it or what it plans
  (member probing through the RPC's answers); a member forging someone else's
  vote; votes outliving the voter's place on the trip; realtime fanning a
  clean-up out to other trips' subscribers.
- **Writes only through the RPC.** Clients have `SELECT` on `plan_votes` and
  nothing else (anon nothing; the service role reads and writes), so there are
  no write policies to mis-state. `clearlist_set_plan_vote(p_list, p_item,
  p_voted)` (SECURITY DEFINER, `search_path = ''`, `authenticated` only, as
  `clearlist_set_rsvp`) takes no user: it stamps `auth.uid()`, so nobody votes
  for anyone else. It refuses an inactive account, a null list and a
  non-member of `p_list` with one answer (`42501` "Not a member of this
  list") **before it reads the plan**, so a stranger learns nothing, not even
  whether the plan or the list exists (the M7 oracle rule). Then the plan must
  be `p_list`'s (`P0002`); a vote, not an un-vote, needs a live plan on a trip
  node (`23514` "Votes are for trips" / "The plan was deleted"), so an
  offline un-vote of a plan deleted meanwhile still lands. Membership is
  `clearlist_bill_list_role` (called, not copied, so `20261107160100`'s body,
  which requires every list above to be live, applies here too): viewers
  vote, and a deleted list, stop or trip answers NULL for everyone.
- **Absolute and idempotent.** One row per (plan, member)
  (`plan_votes_one_per_member`); `INSERT … ON CONFLICT DO UPDATE` with
  `updated_at = clock_timestamp()`, which runs after the conflicting row is
  locked, so one row's stamps follow commit order (the apps order rows by it,
  SYNC_SPEC §12.6). Un-voting is `voted = false`, an UPDATE, which Realtime
  filters through RLS per subscriber; clients never cause a DELETE.
- **The surrogate key.** `id` is a random `gen_random_uuid()`, not
  `(item_id, user_id)`: Realtime can't filter or authorise a DELETE event, so
  a clean-up's DELETE may reach subscribers of other trips, and with only this
  key it names neither the plan nor the person (default replica identity).
- **Clean-up triggers** (SECURITY DEFINER: they run as the remover, who has no
  DELETE grant). `list_shares_release_votes` (AFTER DELETE): the leaver's
  votes in every list of the tree (memberships exist only on roots; Stop
  Sharing deletes every membership, so every vote), skipped when the list
  itself is going. `grocery_lists_release_votes`: a list that leaves its trip
  drops its votes. **The `UPDATE OF` note:** a column-specific trigger fires
  only for columns in the UPDATE's SET list, and `root_list_id` is usually set
  by `grocery_lists_tree_guard`, not the client, so `OF root_list_id` alone
  never fires on a move; the trigger lists `parent_list_id, root_list_id` and
  its `WHEN` compares the stored roots (a move within the trip keeps votes).
  Votes never block a move (design D-A7), unlike bills: `20261107160100`
  refuses moving a list that holds bills to another tree (`has_bills`), and a
  refused move rolls back with its trigger, so the votes stay.
  The foreign keys cascade for a plan or list deleted for good and for an
  account deletion (no anonymised remainder: nobody else's data depends on a
  vote). A tombstoned or rescheduled plan keeps its votes, hidden.
- **Reads.** `plan_votes: member read` is `clearlist_bill_role(list_id) IS
  NOT NULL` (tree-aware, live lists only), plus the restrictive active-account
  policy. The probe is a primary-key miss (a test checks the plan).
- **Residual risks.** 1. A vote racing its plan's deletion leaves a vote on a
  tombstone (nothing locks the plan); no app shows it, and it goes with the
  list. 2. A plan moved to another stop is a copy with a new id: its votes stay
  on the tombstone and the copy starts at 0 (design D-A6; a move RPC is a
  follow-up). 3. Turning a trip back into a list keeps its votes, hidden,
  until the list goes or its members leave. 4. Realtime DELETEs carry only the
  random `id` and reach other trips' subscribers; the apps ignore ids they
  don't hold.
- **Tests.** `plan-votes.test.mjs` (14: members vote, viewers included; one
  row per member and plan; stamps follow the row lock; non-members refused
  before the plan is read; the plan must be on the named list; votes need a
  live trip plan, un-votes always land, deleted stops and trips refuse
  everyone; tree-wide reads and nothing outside; no direct writes and no user
  parameter; leaving, removal and Stop Sharing; a list leaving its trip;
  hard deletes; account deletion; pending accounts; the probe's plan),
  `plan-votes-schema.test.mjs` (a catalog diff: only the table, its
  constraints and indexes, the two policies with their expressions, the two
  triggers with their definitions, three definer functions with
  `search_path = ''` and their EXECUTE grants, `SELECT` only for clients; the
  publication with every column and default replica identity),
  `full-schema.test.mjs` (owner, editor and viewer vote beside every other
  app surface; a pending member's vote refused) and `bootstrap.test.mjs`
  (ten published tables; eleven with `20261107170000`'s `bill_recurrences`).
  `trips-rls.test.mjs`'s existing-lists tests, which build a database
  without the trips file, leave this file out with it (its trigger needs the
  tree columns); the catalog tests, this file's included,
  build the schema just before their file. 23 weakenings of the file in
  a scratch copy each made a test fail, and the file was restored (`cmp`): the
  membership check after the plan read, or dropped; `clearlist_list_role`
  (deleted lists) instead of `clearlist_bill_list_role`; the layout check
  dropped; the deleted check on un-votes too; the plan not tied to `p_list`;
  `now()` for the stamp; INSERT/UPDATE granted to clients (behaviour and
  schema tests); the read policy through `is_list_member` (not tree-aware);
  the leave trigger without its user filter, without its tree filter, on the
  root only, or `SECURITY INVOKER`; the move trigger `OF root_list_id` only or
  without its `WHEN`; `user_id … ON DELETE SET NULL`; `item_id` without
  `CASCADE`; no restrictive policy; a composite `(item_id, user_id)` key; the
  RPC granted to anon or without `search_path`; the table left out of the
  publication.
- **Dropped.** The read-only trip pages (M9.7, the trip links and the
  `trip-page` function) were dropped by the owner on 13 November. No trip-link
  table, RPC or function is built or kept on this branch, so this review
  covers votes only.

## 12 November: bill extras (local only, not deployed)

Holiday plan M9 items 9 and 10 (`docs/plans/designs/M9d-grocery-splits-optout-price.md`
§1.6, §2.2, §4): `20261107200000_bill_extras` (grocery splits and "I didn't
have any"), step A. No Edge function changes. (M9.11, a price check on links,
was dropped by the owner on 13 November and reinstated on 14 November: see
"14 November: link prices reinstated" below.)

- **Threat model.** Grocery splits are M7 bills, so M7's model holds; what's
  new is a receipt id (a random device record id, no receipt content) and a
  per-line "I had none" flag on a claim row. The risks: someone off the list
  learning which receipts were split on a list, or anything about a bill, from
  a refusal; a manager speaking for another member ("Sam had none"); an older
  app breaking on, or silently clearing, the new state; two devices splitting
  one receipt twice.
- **Trigger order is the information-leak guard.** `bill_claims_had_none` runs
  after `bill_claims_guard` because a table's triggers fire in name order
  (`pg_trigger` checked by `tgname`; "the file adds…" and "mark refusals tell
  someone off the list nothing" pin it). So a stranger's mark, on a member's
  place, a guest's, a former member's, or ids that don't exist, gets the
  guard's `42501` "Not a member of this list" before anything reads the place;
  renaming the trigger to sort first makes a stranger's mark on a member's
  place say "Only they can say they had none" instead (mutation M7: killed).
- **Who marks.** People mark their own place; a bill's managers mark guests'
  and former members' places and never another member's, whatever path the
  write takes (the merge upsert's INSERT pass, or a PATCH that turns an
  unmarked row into a mark); unmarking is whoever may claim for the place. The
  access matrix (owner, creator, payer, another editor, a viewer, a stranger,
  another owner, an account being deleted, anon) runs every mark, unmark and
  split cell, each attempt rolled back.
- **A claim wins, with every app version.** Any parts clear the mark in the
  trigger, so the CHECK `bill_claims_had_none_no_parts` (a mark has no parts)
  never refuses an older app's merge upsert, which sets only `parts` and
  would otherwise keep a stale `had_none`. Only a mark being *set* is judged,
  so an older manager app's `{parts: 0}` upsert onto a member's marked row
  (the column left out) keeps the mark and passes. Accepted: an older
  manager's Split the Rest Evenly gives marked people a share, which clears
  their marks (it's a claim); members on current builds see the result. Older
  apps pull claims with `parts=gt.0` and never see marks.
- **Marks have no money effect on the server.** A mark has `parts = 0`, so
  `bill_lines_guard`'s quantity check, `bill_claims_guard`'s over-claim check
  and `bill_participants_guard`'s returning-place cut (which loops over
  `parts > 0` only) are unchanged and ignore marks ("marks don't count in
  capacity"). A mark on a removed line isn't refused, as an unclaim isn't: it
  has no parts, and the apps count a mark only for a known line.
- **The 23505 path.** `bills_one_per_receipt` is a partial unique index on
  (`list_id`, `receipt_id`) over live bills (`receipt_id IS NOT NULL AND
  deleted_at IS NULL`). PostgREST's `resolution=ignore-duplicates` is
  `ON CONFLICT (id) DO NOTHING` (the primary key), so a different id for a
  split receipt raises `23505` (HTTP 409) rather than being ignored, and a
  retried insert of the same id is still ignored (asserted with that exact
  SQL). Two live splits never exist, the service role's writes included (an
  undelete that would make a second live split is refused). INSERT's RLS
  WITH CHECK runs before index insertion, so a viewer, a stranger or an
  account being deleted gets `42501` from RLS and learns nothing about which
  receipts were split.
- **The receipt id is fixed.** `bills_receipt_fixed` (BEFORE UPDATE OF
  `receipt_id`, not definer: it reads no table) keeps the inserted value for
  everyone, the service role and the database owner included, on PATCHes and
  merge upserts; a bill inserted without one never gains one; a closed bill's
  PATCH naming it changes nothing and isn't an edit.
- **Tests and mutations.** `bill-extras.test.mjs` (12 tests: the design's 11
  plus realtime), and `full-schema.test.mjs`'s app-surface test now sends a grocery
  split with the extras probe, a mark and the unfiltered claims pull. 26
  mutants of the two files (every CHECK, the index's three parts and its
  uniqueness, both triggers' rules, events, names and security, the
  column's nullability and default), each run in a scratch copy and restored
  byte for byte (`cmp`): all 26 killed. Two behave exactly like the file and
  are caught only by the catalog test: the mark check as SECURITY INVOKER
  (members read the place through their read policy, and strangers never
  reach it) and the pin firing on every UPDATE instead of `UPDATE OF
  receipt_id` (it keeps the same value).

## 13 November: both sides agree (local only, not deployed)

The owner's rule for settlements: "one side says I've sent it, the other
confirms it, and when both sides agree it's done" (design §3.5, D28–D33).
Built into the unreleased `20261107170000_balances.sql` in place, with
list-notify's new kind `settlement`.

- **Threat model.** A settlement moves money between two people's balances,
  so the person it costs must agree. A payer's word that they paid costs the
  recipient (their credit goes); the recipient's word that they were paid
  costs only themselves. So the recipient is the authority. The risks: a
  payer's record counting unasked (forged `status`, or an RPC anyone can
  call); a payment counted twice (a pending record and a confirmed one, or
  two confirmed ones, of one payment); a group half-confirmed or with
  someone else's rows in it; a converted settle-up whose recorder claims the
  net was paid to them, clearing their own debts in other currencies; a
  declined record brought back; alerts that spam someone, reach someone off
  the list, or tell the RPC's caller which rows exist.
- **Status.** Five server-owned columns and `status` (NOT NULL, default
  `confirmed`: a catalog-only change, so existing rows read as confirmed and
  "it changes no rows" still holds). The guard decides at insert from the row
  alone: confirmed at once when the recorder is the one who confirms it
  (`clearlist_settlement_authority`: the recipient; a converted settle-up's
  other person) or that person can't (no account, not on the list, not
  active); else pending. End users' sent values are replaced; on UPDATE they
  are pinned unless the transaction-local marker `clearlist.settlement` names
  this payment (set only by the answer RPC; PostgREST can't call
  `set_config`, as for `clearlist.recurrence`).
- **Answers.** `clearlist_confirm_settlement` / `clearlist_decline_settlement`
  (thin SQL wrappers over the service-only `clearlist_answer_settlement`):
  only the one who confirms it, on the list, active; authorised before any
  lock (a missing id answers `forbidden` like someone else's); then the
  payment's rows locked in id order and read again; the whole group changes
  in one statement. Replies `confirmed` / `declined` / `already` / `gone` /
  `forbidden`, with the rows for the echo rule. Decline tombstones with
  `declined_at` (final: the UPDATE policy refuses a declined row to
  everyone).
- **No double counting.** One advisory lock per tree and unordered pair of
  people (it was per direction and currency: a payer's "sent" and the
  recipient's "received" are the same payment and must queue on one lock);
  under it, a live pending record of the same payment refuses another
  whatever its age (the one who'd confirm it gets its id in `HINT` and
  confirms it instead), and a confirmed one within five minutes of its
  recording *or confirmation* refuses another. A pending record coming back
  from a cancel is checked the same way. Groups exempt their own rows.
- **Groups are one payment, one request.** Rows of a `group_id` must come in
  one transaction (`created_at = now()`: the guard stamps every row with the
  transaction's start), from one recorder, in one tree, between one pair,
  with one set of paid fields; chunks one way in one currency; a converted
  group by one of its two people. So nobody can add a row to someone else's
  group (a group id is visible to every member), and nobody can confirm a
  group half-written.
- **Who takes back what** (the UPDATE policy "cancel, undo or restore"): a
  pending record its recorder; a confirmed one its recipient, its confirmer
  or the list's owner; a declined one nobody.
- **Alerts.** `clearlist_prepare_settlement_notification` (service only):
  authorise (recorder or the one who confirms it, active, on the list) before
  locking; one step per call (pending, or the answer the actor gave through
  the RPC); the hearer must be on the list, active and not muting; marked
  once on every row (`notified_at`, `answer_notified_at`); one alert of each
  kind a minute per (actor, hearer) in the tree, from those marks under an
  advisory lock. `clearlist_list_notifications` and its kind CHECK are
  untouched. Amounts are formatted in TypeScript (`moneyText`: ISO exponent,
  en-GB), names cleaned as every kind's.
- **Account deletion.** The release withdraws (tombstones) pending records
  naming the person and clears `confirmed_by`; a former member can't be
  settled with, and nobody could answer for them.
- **Found while building (deviations from the conductor's defaults, each
  argued in the design):**
  1. A converted settle-up waits for the other person whichever way its
     money went (D32): the server stores no direction and can't check the
     rates, so "the net recipient's status" would let a recorder confirm
     their own debts away. The iOS maths (bb364d63) gives a converted plan
     its net recipient's status; it must give it "pending when the other
     person is a member" (design §2.6).
  2. Undoing a confirmed record: its recipient, the owner, **and whoever
     confirmed it**: the recorder who stood in for a guest recipient could
     otherwise never take back their own mistake.
  3. A group's rows in one request (the design's outbox sent one insert per
     row): without it the recipient could confirm a group before its last
     row arrived.
  4. The pending-alert throttle is per pair of people, not per actor and
     list, so settling with three people in a row reaches all three.
  5. Shared Mark as Paid waits for the M8 server (D25 had kept it on an M7
     server, which would count a payer's word at once).
  6. The release withdraws every pending record naming the person, not just
     those waiting for them: after the deletion nobody can settle with a
     former member, and the apps would count a pending row without a member
     recipient as confirmed.
- **Existing assertions changed with what they pinned.** `settlements-rules`:
  the undo, duplicate and retry tests rewritten for the new rules (10 → 16
  tests). `bills-claims`: Vera's record now waits for Paula, so Paula's and
  the owner's PATCH match nothing until then. `bills-rls`: the renamed UPDATE
  policy. `full-schema`: the converted settle-up is confirmed by its
  recipient (with one row's id) before he undoes and restores it, and the
  prepare RPC is called. `balances-schema`: the new columns, CHECKs, FK,
  index, seven functions and the policy text.
- **Residual risks.**
  1. A pending record whose recipient leaves the list (or whose account is
     deleted without the release) can't be answered; its recorder can cancel
     it. The apps count one with no member recipient as confirmed.
     (13 November, D34: a recipient who left but still holds a place on one
     of the tree's bills now answers it; only one with no place left, or an
     account deleted without the release, stays unanswerable.)
  2. An honest identical payment while one is still pending is refused
     until it's answered or cancelled (by design: no double counting).
  3. Any SQL session that sets `clearlist.settlement` (an operator's) can
     change a payment's status columns; PostgREST can't.
  4. The two-phone races (the pair lock, the answer's row locks, a cancel
     racing a confirm) can't be shown concurrent on PGlite: the tests read
     the bodies and run both orders; ROLLOUT "Balances" 1 and 1a are the
     two-connection checks.
  5. A recipient's own record (counted at once) alerts nobody; whether the
     payer should hear of it is open (design §12.3 step 7).
- **Tests.** New: `settlement-notify.test.mjs` (5), `settlement-notify-handler.test.mjs`
  (6). `settlements-rules.test.mjs` 10 → 16.

  52 weakenings each made a test fail, and every file was restored (`cmp`
  against a pristine copy). 46 were of the migration:
  - status (11): a payer's record confirmed at once; a recipient's own left
    pending; someone who left, or an account being deleted, able to confirm;
    a converted settle-up's direction trusted (authority = recipient); its
    answer sent to the payer instead of its recorder; status or the notify
    marks forgeable at insert; status or the marks changeable by PATCH; the
    marker not scoped to its payment;
  - taking back (4): the recipient tombstoning a pending one; the recorder
    undoing a confirmed one; a declined one restorable; the stand-in
    confirmer unable to undo;
  - answers (5): anyone on the list answering; one row, not the group; no
    row lock; deciding from rows not re-read; decline without `declined_at`;
  - no double counting (9): the pending check removed, windowed to 5
    minutes, ignoring groups, or saying "confirm it instead" to anyone; the
    5 minutes from `created_at`; the backstop removed; the lock per direction
    and currency, or gone; a restored pending one unchecked;
  - groups (7): across requests, recorders, pairs, paid fields or trees;
    chunks both ways; a converted group by someone not in it;
  - alerts (8): the pending alert to the payer side; each step again; no
    minute; the minute per actor; rows locked before authorising; to someone
    who left; mutes ignored; a record that counted at once announced;
  - the release (2): pending rows or `confirmed_by` left.

  And 6 of the handler and `money.ts`: CLDR digits; declined worded as
  confirmed; no `settlementID` in the payload; `settlementId` not required;
  the store not insisting on its payment; someone else's payer not named.
  One first survived (a group across pairs: the test's wrong-pair row was
  also caught by its group's other direction); the test now adds a
  wrong-recipient row to a one-way chunk group.

## 13 November: the M8 backend review's fixes (local only, not deployed)

The adversarial review of `20261107170000_balances.sql`, `fx` and
list-notify's `settlement` kind (one blocker, three should-fix, eight nits;
probes in PGlite, no network) is fixed in the same unreleased file, edited in
place, with `fx/frankfurter.ts` and `_shared/money.ts`. One decision was the
conductor's, applying the owner's "both sides agree" rule (design D34).

- **B1 (blocker): a group could be confirmed by halves.** The recorder of a
  converted settle-up cancelled one leg with `PATCH ?id=eq.<row>`; the other
  side's Confirm then confirmed the rest alone (Vera's whole £50 cleared for
  £33 paid), and the cancelled leg could later come back live beside a
  declined one. Now:
  1. `clearlist_answer_settlement` acts only while **every** row of the
     payment is live and pending; `already` / `confirmed` only when all of it
     is confirmed (or, for a decline's `already`, all declined); anything
     mixed is `gone`, and nothing changes.
  2. A `DEFERRABLE INITIALLY DEFERRED` constraint trigger,
     `bill_settlements_group_whole` (AFTER INSERT OR UPDATE OF `deleted_at`,
     rows with a group), refuses at commit any write that leaves a group's
     rows part deleted (`23514` "A group is one payment between two people,
     recorded at once"), whoever wrote it, the service role included.
     **Chosen:** refuse, not "apply to all rows". `PATCH ?group_id=eq.<G>` is
     one statement and passes; a single row's PATCH, a group PATCH the policy
     applies to only some rows (the recorder of a converted settle-up the
     other person confirmed: she received one of its rows) and a group POSTed
     with a row already deleted are refused, and nothing of the request is
     kept. Rewriting the siblings from a trigger would have bypassed the
     policy for rows the caller may not touch. Deferred, not per statement,
     so the account-deletion release and future server code may write a
     group's rows in separate statements of one transaction.
  3. A restore is refused (`23514`, the group message) when any row of its
     group is declined.
- **S1: the retried-id shortcut ran before the status stamp.** The guard now
  stamps `status`, `confirmed_at`, `confirmed_by`, `declined_at`,
  `notified_at` and `answer_notified_at` before it returns for an id that's
  already there, so an insert racing another commit's hard delete of that
  row is stored as the guard decided. Only the group and duplicate checks
  are still skipped for a retry.
- **S2: an owner who owes money could make their own payment count**
  (conductor's decision, D34):
  1. The UPDATE policy lets the list's owner undo a live confirmed row but
     not touch a deleted one, so an owner restores a confirmed payment only
     as its recipient or confirmer (probe C1-C4: Paula's record of Olive's
     £70, taken back by Paula, can't be restored by Olive).
  2. A payment to someone who left the list but still holds a place on one
     of its bills is **pending**, whoever records it (C5: Olive removes Paula,
     records her own £80 to Paula, adds her back: it waits for Paula). That
     person confirms or declines it through the RPCs while they hold a live
     place on a live bill of the tree, and list-notify's prepare lets them
     announce that answer (a recorder off the list still announces nothing).
     The design didn't need a manager to stand in for such a person, so
     there's no stand-in. Guests, former members and accounts being deleted
     still count at once.
- **S3 (fx): a reply with no usable rates was cached as fresh for a day.**
  `parseLatest` now needs at least 10 valid rates after dropping malformed
  entries (`EUR` not counted), else the reply is a failure: the 900 s pause,
  and the last good rates served `stale: true` (or 503 with none). Not done:
  refusing a `date` older than the cached one (optional in the review).
- **N1.** A restore is checked as a new record for its two people (the
  insert's party rule): a cancelled pending row whose recipient's account was
  deleted (both recipient columns null), a recipient who left with no place
  left, or a guest whose place went can't come back (`23514` "A settlement
  is between two people on the list"). For confirmed rows too: a former
  member can't be settled with (design §1.5).
- **N2.** `clearlist_settlement_lists(root)` gives the tree's live lists
  (each with its parent and root live, as `clearlist_bill_list_role` reads
  liveness); the party helpers and both duplicate scans use it, so a pending
  row on a deleted stop, which nobody can answer or cancel, no longer blocks
  the payment tree-wide, and a deleted stop's bills make no one a party. A
  departed person's place answers only for a payment on a live list.
- **N4.** A list back from the bin: an AFTER UPDATE OF `deleted_at` trigger
  on `grocery_lists` (`grocery_lists_restore_recurrences`, only when it goes
  from set to null) moves each live, unpaused template of the list, of a
  trip's stops or of a stop's sub-stops past all but its latest due date
  and the **three** before it, under the templates' row locks. The next asks
  make at most four bills (probe R2b made 20 after 20 weeks in the bin).
  **Chosen:** at the restore rather than a general cap inside
  `clearlist_add_recurring_bill`, because a general cap would also cut what
  the design keeps on purpose: a template back-dated up to 62 days (10
  weekly bills) and a year of monthly rent after nobody opened the list
  (§7, twelve a pull). Paused templates are left alone (their resume skips
  the passed dates). A stop restored before its trip is covered by the
  trip's restore, and a sub-stop before its stop by the stop's.
- **N5.** A group holds at most 20 rows (the apps send no more; 400 rows took
  0.68 s of re-scans).
- **N7.** The 20-template cap counts the live templates of the whole tree
  under `pg_advisory_xact_lock('bill_recurrences:' || root)`; a retried id
  doesn't count itself, so a lost reply's retry of the 20th is ignored, not
  refused. (A deleted template can't be restored at all: the update policy
  needs it live.)
- **N8.** `moneyText` writes a code whose sign is Intl's generic `¤` (`XXX`)
  as the code (`XXX 0.01`, a no-break space, as every other code without a
  sign); fx writes a rate that `toFixed(6)` would round up to 10⁹ as
  `999999999.999999`, so every rate fits the apps' nine whole digits.
- **N3** is quantified in "12 November: balances" residual risk 6 above.
- **Contract changes for the apps** (API_CONTRACT §2.11, §2.12, §3.12,
  §3.17, §3.18, §3.20, §5.21, invariants 30 and 34):
  - a PATCH that leaves part of a group deleted is HTTP 400 `23514` "A group
    is one payment between two people, recorded at once", at commit, nothing
    kept; cancel, undo and restore a group only by `group_id`;
  - a restore whose people are no longer parties is `23514` "A settlement is
    between two people on the list"; of a group with a declined row, the
    group message;
  - the owner's restore of a confirmed payment they didn't receive or confirm
    matches nothing (`[]`);
  - a payment to someone who left but holds a place is stored `pending` (the
    apps already guess `pending` for any member party but the recorder);
  - the answer RPCs answer `gone` for a group not wholly pending, and accept
    the one who confirms it after they left while they hold a place;
  - fx never serves fewer than ten rates as fresh, and never a rate past
    nine whole digits;
  - a list back from the bin makes at most four bills a template (`exists`
    with `bill_id` null for a skipped index, as after a resume).
- **Residual risks.**
  1. **Guest names lowercase differently on the server and the phones for a
     few letters (N6).** The server compares `lower(normalize(name, NFC))`
     (hosted `C.UTF-8`): `lower('İPEK')` = `ipek`, `lower('ΟΔΟΣ')` = `οδοσ`;
     Swift `lowercased()` and Kotlin `lowercase(Locale.ROOT)` give `i̇pek`
     and `οδος`. Such spellings can be one guest on the server and two on a
     phone (or the reverse), so a rare settlement is refused or a guest's
     balance shows split. No server change: the apps send names as typed
     (API_CONTRACT §2.11 rule 3).
  2. The deferred group check fires at COMMIT, which PGlite shows (the tests
     commit for real) but PostgREST's mapping of a commit-time error to the
     request's reply is checked only on staging (ROLLOUT "Balances" 1b).
  3. A pending row on a deleted stop is inert, not withdrawn: if the stop is
     restored after a newer record of the same payment was made elsewhere in
     the tree, both wait, and the one who confirms them could confirm both.
     Settlements sit on the root in M8's screens (D4), so only a stop's own
     bill settlements could do this.
  4. Someone who left can answer but can't read the list (RLS) and isn't
     alerted of a payment that waits for them until they're back (the
     pending alert's hearer must be on the list); in practice they answer
     after rejoining, or from an alert they got before leaving.
  5. A list's restore skips its templates' older missed dates for good (as a
     resume does); a template nobody asked for while its list was live still
     back-fills in full, twelve a pull.
- **Tests.** `settlements-rules.test.mjs` 16 → 24 (B1 twice, one with real
  commits; S1 with a test-only trigger standing in for the racing commit;
  S2's probe C1-C5; N1's probe D; N2's probe E and the departed person's
  place; N5), and three of its assertions changed with what they pinned
  (Evan, who left, now waits; Paula, who left, now answers; the owner no
  longer restores); `settlement-notify.test.mjs` 5 → 6 (the departed
  answer announced, a departed recorder not); `recurrences-make.test.mjs`
  9 → 11 (N4, and a stop restored before its trip); `recurrences-rls`
  6 → 7 (N7 per tree under the lock, the retried 20th); `fx-handler`
  +1 (S3 through the handler) with its parser tests changed (ten valid
  rates after filtering; rates within nine whole digits);
  `settlement-notify-handler` (XXX); `balances-schema` (the new functions,
  the constraint trigger and its constraint row, the restore trigger, the
  policy text).

  37 weakenings each made a test fail, and every file was restored (`cmp`
  against a copy of the fixed file). 33 were of the migration:
  - B1 (7): an answer when any row is pending; `already` / `confirmed` when
    any row is confirmed; a decline's `already` when any row is declined; the
    group check never refusing; the constraint trigger not deferred; inserts
    unchecked; a restore beside a declined row allowed;
  - S1 (1): the retried-id return moved back above the status stamp;
  - S2 (6): the owner restoring a confirmed row; a departed recipient's
    record counting at once; the answer RPC needing the list (the old rule),
    or no place at all; the prepare RPC letting any departed party with a
    place announce, or only people on the list;
  - N1 (1): a restore skipping the party check;
  - N2 (8): the live-lists helper counting deleted lists, or ignoring a
    deleted parent or root; the pending or the confirmed scan, the member or
    the guest places over the whole tree; a place answering for a deleted
    list's payment;
  - N4 (5): keeping four missed dates; the trigger never firing; paused
    templates skipped too; a trip's restore ignoring its stops, or a stop's
    its sub-stops;
  - N5 (1): 21 rows; N7 (3): no lock, counted per list, a retried id counting
    itself.

  And 4 of `fx/frankfurter.ts` (one valid rate enough; nine; the 10⁹ cap
  removed; the cap only above 10⁹) and 1 of `_shared/money.ts` (the generic
  sign kept). None survived.

## 13 November: booking mode (local only, not deployed)

Holiday plan M9b (`docs/plans/designs/M9b-bookings-ics-offline.md` §1): paste,
share, photograph or pick a booking (an airline or hotel email, an e-ticket PDF,
a paper ticket), and `parse-receipt` with `mode: "booking"` reads it into plans
for a trip. No migration (D1): the server side is `parse-receipt/booking-*.ts`,
`booking.ts`, `booking-scan.ts` and the shared `mode-scan.ts` that the bill and
booking paths now both use. Grocery and bill are unchanged, proven by the
byte-for-byte snapshots (`receipt-snapshots.mjs`).

- **Threat model.** The input is a third party's text, PDF or photo, read by a
  model. The risks are: an injected instruction that puts a phishing link, a
  phone number or someone's card or email into a plan (plan notes sync to every
  member of a shared trip and are written into the `.ics` description, so the
  calendar apps make them tappable); hidden characters carrying a payload past
  the reviewer; a PDF large enough to cost much more than a scan; and a reply the
  clients would read differently (zone spellings, lengths).
- **The review** (adversarial, of `ef402e0a` and `3eb10f35`; the fixes are in
  `1080062b`). No blocker. The fixes:
  - **Links and phone numbers are scrubbed from every text field** (the review's
    S1). A scheme URL, a `www.` host, a host with a path, a script-like scheme or
    a `+` international number nulls the field, as an email or card does. Flight
    numbers, PNRs and references survive. The test that fed the URL in now
    asserts it's gone.
  - **The scrub runs on the cut plus 64 code points** (S2). The old order cut
    first, so a card or an email that straddled the cap leaked almost whole. The
    scrub never runs on the whole string, because the email pattern backtracks
    quadratically (20,000 characters took 4 s).
  - **The PDF cost is bounded on the server** (S3, option a). After the
    reservation, a `POST /v1/messages/count_tokens` counts the request; over
    100,000 input tokens gives `413 PDF_TOO_LONG`, a refund and no real call. The
    client then renders page 1 as a JPEG. Any failure of the count carries on to
    the real call, so it can never fail a scan.
  - **Hidden characters are removed on the server** (N2, N3): the device's
    removal set, and the default-ignorable set the device keeps (U+034F, U+17B4–
    17B5, U+180B–180D, U+180F, U+FE00–FE0E, U+1BCA0–1BCA3, U+1D173–1D17A,
    U+E0100–E01EF; VS16 stays for emoji), are removed from `text` before the
    20-character minimum, so padding can't pass it.
  - **Zones are canonical** (N1). `europe/london` becomes `Europe/London`, as
    both clients' zone parsers need it; an id that doesn't resolve is `null`.
  - **A body read that times out is 504 `NETWORK`** (N5), not a bad reply. The
    refund was already right.
  - **Absent fields are omitted, never null** (N6): `"imageBase64": null` is a 422,
    so the Android encoder must leave absent keys out (API_CONTRACT §3.10).
  - **Trip dates are bounded to 2000–2100** (N7), as `today` is; the kinds list is
    imported from `BOOKING_KINDS` (N8), so the server can't accept a kind the
    schema lacks.
  - **Caps are pinned** (N4): each of the five caps (place name, address, city,
    country, reference) has a vector at cap + 1, which the review showed nothing
    tested.
- **Cost, stated plainly.** With the preflight working, one attempt sends at most
  about 100,000 input tokens (about $0.20 at Sonnet 5.5's $2/MTok). If the
  preflight fails (a timeout, a non-2xx, an unreadable reply), the real call
  runs without the bound, up to the model's context window (about $2 for a
  1M-token PDF). Each account gets at most 20 failed or in-flight attempts in 24
  hours, so that is the exposure per account per day. The design's "$0.10 per
  10 pages" (§1.3) describes a normal PDF, not the worst case. (To confirm: the
  design text is the conductor's to correct.)
- **Injection, not solved.** A crafted email can still make the model put a wrong
  date, time, flight number or price into an entry, because those are the data.
  The controls are the closed schema and no tools, the server's validation
  (date window, `HH:MM`, caps, scrubs), and the person's review before Add (design
  §1.5 layers 1–7, §9).
- **Checked, no finding.** The text goes only in a `document` block marked
  untrusted; the instruction text interpolates only validated values; the request
  has no `tools`, `tool_choice`, `thinking` or `temperature`; the handler fetches
  only Anthropic's two constant URLs (the message and the count); every path records one outcome and refunds once; nothing
  from the text, the PDF, the photo or the token is logged or stored; every reply
  is `no-store`; a `__proto__` key is inert; surrogates, bidi controls and tag
  characters are removed.
- **Accepted.** A local number with no `+` ("020 7946 0958") passes the scrub,
  because references look like numbers too much to scrub them. The Luhn scrub
  drops about 10% of legitimate 13–19 digit references (D8). The count's billing
  and rate limit are to confirm in the Console (ROLLOUT).
- **Tests.** `booking-parse.test.mjs` (the vectors for every rule above) and
  `booking-handler.test.mjs` (the validation table, the refunds, the preflight).
  The review's full-suite run was 302 of 303: the one failure is
  `link-handler.test.mjs`'s timing test under load (it fails the same way on the
  pre-M9b tree). Rerun the whole suite on an idle machine at the T13 gate (to
  confirm).

## 14 November: the M8 milestone review (local only, not deployed)

The client-side review of M8 (iOS, Android, the balances maths and the server contract) read the backend against the
design once more. No SQL, function or wire change came out of it, so `API_CONTRACT.md` and `ROLLOUT.md` are unchanged.

- **Tests added (commit `9d5b5894`).** `settlements-rules.test.mjs` 24 → 26:
  - a viewer's answering and undo matrix: a viewer confirms and declines what was paid to them, undoes and restores what
    they received, cancels and restores what they recorded, and nothing else (the owner's rules of §3.5 hold);
  - the group check against the writes PostgREST actually makes: an upsert of one row with `merge-duplicates` is refused
    at commit, a write of other columns on a group's row is pinned and commits with nothing changed, and a CASE
    statement that would leave a group part-deleted is refused.
  All pass on the current SQL. The mutant that makes the group trigger fire on INSERT only (MB2) is killed by the
  existing group test and by the new partial-write test.
- **Totals.** Backend `tests 386 · pass 386 → tests 388 · pass 388 · fail 0`; `deno check */index.ts` exit 0.
- **Residual risks, unchanged.** The 13 November list stands, with the duplicate window at five minutes (the owner's
  decision, a backstop since both sides agree). Added to the owner's list, not a server risk: a recipient who has left
  the list but still holds a place can confirm through the RPC, while the apps forget the list and list-notify doesn't
  alert them, so the payment waits until they rejoin or its recorder cancels it (`clearlist_answer_settlement`;
  design §12.3 item 8). Guest-name lowercasing (N6) remains as written above.


## 14 November: Optimise Day's eta calls (no server change)

Holiday plan M9a (`docs/plans/designs/M9a-now-next-map-optimise.md` §4.3, §4.6):
Optimise Day asks the `places` function's `eta` op, as the Android gap rows
already did. iOS now calls it too (`ServicesDayOptimise.swift`, through
`SupabaseManager.places`, where iOS's gap rows use MapKit on the device). No
migration and no Edge function change; the request and reply are §3.15's.

- **Worst case per run.** 12 calls (`MatrixPlan.maxCalls`), each from one plan
  to at most 10 others, so at most 120 pairs; each call has the origin plan's
  mode and end as `departAt` where the rule allows. The run stops 15 s after the
  sheet opens, and a call that would wait past that is not sent.
- **Limits.** The server's `eta` limits are 20 a minute, 120 an hour and 600 a
  day per account (§2.9). The clients stay under them: iOS's `eta` budget is
  15 a minute, Android's is shared with the gap rows and is also 15 a minute,
  and the client quota is 100 an hour and 500 a day. A cache hit still
  reserves cost 0 and counts once, so a second run in a minute adds to the
  count even when everything is cached.
- **Apple's budget.** Only cache misses reach Apple, so a run costs Apple at
  most as many calls as it sends. It shares the day's Maps budget with
  autocomplete, geocode and the gap rows' `eta` calls.
- **Smoke check.** `supabase/ROLLOUT.md`, "Apple Maps and WeatherKit", step 14.

## 14 November: link prices reinstated (local only, not deployed)

Holiday plan M9.11 (`docs/plans/designs/M9e-link-price-check.md` §2-§3, §10):
`20261107200100_item_link_price` (Check Price Now's starting price), step A,
restored byte for byte from `ef3a6613` after the owner dropped it on 13
November (`fd2fc70e`) and asked for it back on 14 November. No Edge function
changes: `link-preview` still returns the price (the 13 November hide-price
change was client-only), and its bound, 1-9,999,999,999 minor units with a
`^[A-Z]{3}$` code, is the CHECK's.

- **The name stays.** `20261107200100` still sorts after every migration on
  every branch and worktree (the newest is `20261107200000_bill_extras`), and
  nothing from `20261027120000` on is live (ROLLOUT's step A dry run lists them
  all), so no applied history makes the number wrong.
- **Threat model.** A viewer or stranger writing a price, and a half-written
  price (an amount without its currency or key). The baseline is a public price
  on an item the members already share; no new data category.
- **No CHECK ties the baseline to `link` (design P2).** A CHECK would refuse an
  older app clearing or changing a link (it doesn't know the baseline exists);
  the baseline carries `link_price_key` (the link's SHA-256 prefix), and the
  apps ignore one whose key isn't the item's link. The four columns are bounded
  (amount 1-9,999,999,999 as link-preview's prices, currency `^[A-Z]{3}$`, a
  finite time, a 16-digit lowercase hex key) and all or none
  (`list_items_link_price_whole`). RLS is list_items' own: owners and editors
  write, viewers read, strangers nothing. Older apps' full rows and PATCHes
  leave the group as stored; so do the assignment release, account deletion's
  handover and tombstones.
- **Re-checked after M8 and M9a-M9d:** no function, view or trigger lists
  `list_items` columns, so four nullable columns need nothing else (the test's
  catalog diff before and after the file is exactly the four columns and five
  CHECKs).
- **Deferred: scheduled price tracking and price-drop alerts** are not built.
  The design note (§9) sets out what a later build would be (a watches table, a
  daily scheduled re-read through link-preview's fetch, opt-in alerts) and the
  legal sign-off it needs first: retailers' terms on automated access, database
  right and copyright for systematic extraction, UK GDPR for a watch list, store
  rules on promotional pushes, consumer-law accuracy, and egress and blocking
  risk. Check Price Now runs only on a tap, as one ordinary preview request
  within the existing per-account limit.
- **Tests and mutations.** `list-item-link-price.test.mjs` (3 tests), and
  `full-schema.test.mjs`'s app-surface test PATCHes the group whole (its key now
  the real key of its link). The full suite: 444 tests, all passing. 18 mutants
  of the file, each run in a scratch copy of `supabase/` and restored byte for
  byte (`filecmp`): 16 killed (both ends of the range and its removal, the
  currency and key formats loosened or dropped, `isfinite` dropped, the whole
  CHECK and each of its three clauses dropped, the amount as `integer`, the time
  as `timestamp`, a CHECK tying the group to `link`). The two survivors are
  equivalent: a column-level `REVOKE UPDATE (link_price_minor)` changes nothing
  under the table-wide grant (Postgres ignores it), and `DEFAULT NULL` stores
  no default.
