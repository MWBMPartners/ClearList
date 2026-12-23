# GDPR sweep: database baseline (S-DB)

Measured on 18 Dec 2026 on branch `local/gdpr-erasure` (cut from `claude/gdpr-sweep`), by `supabase/tests/gdpr-erasure.test.mjs`. It passes at baseline: 7 tests, 12 with the scanner's. The residue it lists is today's behaviour, not a pass mark. Nothing here is legal advice.

## 1. Method

- **World.** The full migrated schema in PGlite (`schema-fixture.mjs`, every migration to `20261218130100`). Two fake people from `gdpr/personas.mjs`: the leaver **ava** and **kai**, who stays. They share a trip (Ava owns it, Kai edits; a stop, plans, votes, RSVP, activity, an invite, trip AI), a list (Kai owns it, Ava edits), bills (a scanned bill with a guest, claims, three settlements, two recurring templates) and each has a full inbox. Ava also has a private list, a public recipe, push device, usage rows, plan grant, sessions and storage objects.
- **Seeding every column.** `gdpr/db-world.mjs` writes Ava's rows by hand, then lists `information_schema.columns` and writes a canary into every text-like or JSON column the hand-written rows left empty ("salted"). A column the database refuses is recorded with the reason. A new table or free-text column with no canary fails the first test, until it is seeded or explained in `gdpr/erasure-known.mjs`.
- **Operations, as production runs them.**
  - Account deletion: the real `supabaseDeletionStore` of `delete-account/handler.ts` in the handler's order (`remember`, `signOut` with `clearlist_revoke_deletion_sessions`, `removeStorage` via `clearlist_deletion_storage`, `clearlist_handover_shared_items`, `clearlist_release_bills`, the Auth delete, `finish`), on a Storage stand-in.
  - `inbox_delete_my_data()` as Ava, then the worker's `drainStoragePurge`.
  - `clearlist_inbox_retention_purge()` with `retention_days` 0 (an hour on) and 30 (31 days on).
- **Scan.** Every row of every table of `public`, `auth` and `storage`, every cell: canaries in text-like and JSON columns (`scan.mjs findLeaks`), her user id and device id (hyphenated and compact) in any column. Each hit is keyed `table.column#origin`: `#kai` the row quotes Ava but Kai typed it; `#live` an import still in review; `#ava` anything else.
- **Seeding is an upper bound.** A "salted" column is one the schema allows free text in; whether an app or Edge function ever writes personal data there is not shown. Hand-written columns are the realistic ones. Both are marked.
- **Classes.** (a) kept legitimately: Kai's own text, shared content that now belongs to Kai, or kept by design. (b) residue: her name, e-mail or ids copied somewhere and left, orphan, audit or usage rows, tokens.
- **Ratchet.** `gdpr/erasure-known.mjs` `KNOWN` lists every survivor with its class and why. A new survivor fails; a listed one that has gone fails too ("remove it", and for an "a" entry it means Kai lost data). Fixing a (b) means deleting its entry.

Run: `node --test --test-concurrency=1 supabase/tests/gdpr-*.test.mjs`. `GDPR_DUMP=1` prints the raw survivors, coverage and export tables.

## 2. Table and column inventory

65 base tables in `public`, `auth` (stand-in: `users`, `sessions`, `refresh_tokens`) and `storage` (`objects`, `buckets`). Personal-data columns below; "hand" = written by a hand-made seed row, "salted" = filled by the generic pass, "ids" = holds her user id or device id, "code-only" = the number of text columns a CHECK limits to codes, a fixed set or a format (they cannot hold free text; not listed).

| Table | Cols | Personal (hand) | Personal (salted) | Ids | Code-only |
| --- | --- | --- | --- | --- | --- |
| `auth.sessions` | 2 | - | - | user_id | - |
| `auth.users` | 2 | email | - | id | - |
| `bill_claims` | 9 | - | - | last_modified_by | - |
| `bill_lines` | 12 | name | - | last_modified_by | - |
| `bill_participants` | 11 | name | - | user_id, last_modified_by | - |
| `bill_recurrences` | 19 | name, payer_guest | - | created_by, payer_user_id, shares, last_modified_by | 2 |
| `bill_settlements` | 25 | to_guest | - | from_user_id, to_user_id, created_by, last_modified_by, confirmed_by | 4 |
| `bills` | 29 | merchant | - | created_by, last_modified_by | 8 |
| `clearlist_ai_spend` | 14 | - | - | user_id | 3 |
| `clearlist_ai_tasks` | 13 | - | - | user_id | 6 |
| `clearlist_api_usage` | 10 | error_code | endpoint, model | user_id | - |
| `clearlist_apple_cache` | 3 | value | - | - | - |
| `clearlist_inbox_beta_users` | 2 | - | - | user_id | - |
| `clearlist_list_notifications` | 4 | - | - | actor_id | - |
| `clearlist_notification_prefs` | 4 | - | - | user_id | - |
| `clearlist_plan_grants` | 9 | granted_by | - | user_id | 2 |
| `clearlist_profiles` | 23 | display_name, email | avatar_url, default_list_type, currency, locale, tier | id | 3 |
| `clearlist_push_devices` | 5 | - | - | token, user_id | 2 |
| `clearlist_trip_ai_beta_users` | 2 | - | - | user_id | - |
| `grocery_lists` | 33 | name, store_name, event_place, place_name, place_address | emoji, list_type, accent_color_hex, archive_reason, cloudkit_record_id | user_id, last_modified_by | 3 |
| `inbox_actions` | 19 | payload, match, question | applied_ids | owner_id, claim_device | 3 |
| `inbox_attachments` | 12 | sidecar_text | - | owner_id, object_path | 3 |
| `inbox_capture_keys` | 10 | label | - | owner_id, device_id | 2 |
| `inbox_entities` | 9 | - | - | owner_id | 2 |
| `inbox_entity_refs` | 7 | - | - | owner_id | 2 |
| `inbox_entity_versions` | 12 | snapshot | - | owner_id | 3 |
| `inbox_events` | 7 | detail | - | owner_id | 2 |
| `inbox_extractions` | 16 | draft, evidence, validation | - | owner_id | 5 |
| `inbox_imports` | 24 | source, text_body, url | - | owner_id, device_id | 7 |
| `inbox_jobs` | 15 | carry | - | - | 4 |
| `inbox_notifications` | 9 | - | - | owner_id | 2 |
| `inbox_notify_prefs` | 5 | - | - | owner_id | 1 |
| `inbox_rule_evidence` | 12 | value_key, label, fields | - | owner_id | 4 |
| `inbox_rules` | 21 | value_key, label, fields | - | owner_id | 4 |
| `inbox_settings` | 12 | - | - | owner_id | 1 |
| `inbox_storage_purge` | 7 | - | - | object_path, owner_id | 1 |
| `inbox_typed_drafts` | 11 | draft | - | owner_id | 3 |
| `list_activity` | 9 | user_name, item_name | item_emoji, target_name | user_id | 1 |
| `list_items` | 49 | name, checked_by, added_by, notes, link, place_name, place_address, booking_ref | emoji, unit, category, source, recipe_source, cloudkit_record_id | user_id, last_modified_by | 6 |
| `list_rsvps` | 4 | - | - | user_id | 1 |
| `list_shares` | 7 | display_name | - | user_id | 1 |
| `plan_votes` | 6 | - | - | user_id | - |
| `recipe_ingredients` | 12 | name | normalized_name, emoji, unit, grocery_category, substitution_note | - | - |
| `recipes` | 21 | title, description, source_url, tags | emoji, cuisine, meal_type, difficulty, share_code | author_id | - |
| `share_invites` | 13 | - | - | invited_by, used_by | 1 |
| `trip_admins` | 4 | - | - | granted_by | - |
| `trip_ai_consents` | 6 | - | - | user_id | - |
| `trip_ai_runs` | 23 | scope, preferences | model | user_id | 6 |
| `trip_ai_suggestions` | 34 | name, reason, place_name, place_address | - | owner_user_id, decided_by | 10 |
| `trip_ai_votes` | 5 | - | - | user_id | 1 |
| `storage.objects` | 5 | - | - | name, owner, owner_id | - |

No personal text can reach (`NO_USER_DATA` and neighbours): `clearlist_account_deletions` (request hash only; `user_id` is nulled when the deletion finishes, checked), `clearlist_apple_budget`, `clearlist_inbox_flags`, `clearlist_inbox_guards`, `clearlist_inbox_ops`, `clearlist_inbox_ops_log` (every writer, `clearlist_inbox_ops_note`, records flag keys, counts and codes), `clearlist_plan_tiers`, `clearlist_trip_ai_settings`, `inbox_batches`, `inbox_notify_cursor`, `inbox_worker_passes`, `recipe_imports` (ids of Kai's import), `storage.buckets`, `auth.refresh_tokens`.

Text columns left empty of canaries although Ava has a row (all in `UNSEEDED_OTHER`, with reasons): `bill_participants.kind` and `list_items.crossed_out_by` (triggers overwrite them), `bill_recurrences.shares` (ids only), the primary-key codes `clearlist_list_notifications.kind` and `trip_ai_consents.mode`, `clearlist_plan_grants.tier` (foreign key), `inbox_actions.kind` (payload validator), `share_invites.token` and `token_hash` (hashes), `clearlist_apple_cache.key` (HMAC), `inbox_attachments.object_path`, `inbox_storage_purge.object_path` and `storage.objects` columns (paths and ids; covered by the id scan), `clearlist_push_devices.token` (carries her device id).

**Tables with no foreign key to her, where her id or name sits in a column anyway:** `list_items.last_modified_by`, `grocery_lists.last_modified_by` (ids, no foreign key); `list_items.added_by`, `checked_by`, `crossed_out_by`, `assignee_name`, `list_activity.user_name`, `target_name`, `list_shares.display_name`, `bill_participants.name` (name copies). The bill tables' `last_modified_by` are cleared by `clearlist_release_bills`; the list tables' are not.

**Added since (V2, `20270108100000_ai_lists`, not applied anywhere):**

| Table | Holds | Goes with |
| --- | --- | --- |
| `clearlist_ai_list_menu` | list id, name, kind, up to 6 words, shared, sensitive, when sent | the account; the agreement; "Delete Smart Inbox Data"; 90 days after it was last sent |
| `clearlist_ai_list_locks` | list id, private or open | the account only: "Delete Smart Inbox Data" keeps it, because it only ever keeps something back |

Both are service role only and in the account export (`ai_list_menu`, `ai_list_locks`).

## 3. What survives, per operation

### 3.1 Account deletion

Gone (checked): profile, push devices, API usage, plan grant, inbox (all 20 inbox tables, objects removed through the Storage API), sessions, her own feed rows, votes, RSVPs, invites she made, her private list, recipe, trip AI runs, consents and local drafts, her payment handles. Her rows on others' bills survive anonymised (below). The deletion ledger holds no id after `finish`.

Survivors, 48 keys: 40 (a), 8 (b).

**(b) residue**

| Table.column | Canary / id | Why |
| --- | --- | --- |
| `list_items.added_by` | name | The display name, copied onto every item by `list_items_added_by`. The handover keeps her items, so her name stays on Kai's list. |
| `list_items.checked_by` | name | Text name of whoever ticked an item; no id beside it, so it cannot be found by id. |
| `list_items.last_modified_by` | user id | No foreign key; `clearlist_release_bills` clears only the bill tables. |
| `grocery_lists.last_modified_by` | user id | Same, on lists now Kai's. |
| `list_activity.target_name`, `item_emoji` | name | Feed rows Kai's actions wrote about her ("assigned to Ava", "made Ava an admin") keep her display name; her own rows go by cascade. `item_emoji` is salted. |
| `clearlist_apple_cache.value` | address, postcode | Shared Maps cache, 24 h, keyed by an HMAC, no user link. Expired rows are dropped only when a later put runs (`clearlist_apple_cache_put`). Upper bound. |
| `storage.objects.name` | user id | Two objects under her prefix with no owner, outside `inbox-private` (`avatars/<ava>/avatar.jpg`, `receipts/<ava>/scan-9.jpg`), are not found by `clearlist_deletion_storage`. No app code writes outside `inbox-private`; this is a gap for a service-role or legacy upload. |

**(a) kept.** All 8 `#kai` keys (Kai's own text that quotes her: list items and notes, bill lines, a guest participant and settlement named after her, a feed row, his inbox import and extraction). 32 `#ava` keys in shared content: her typed text on the trip and list that are now Kai's (`grocery_lists`: name, place_name, place_address, event_place, store_name; `list_items`: name, notes, link, place_*, booking_ref; `bills.merchant`, `bill_lines.name`, `bill_recurrences.name` and `payer_guest`, `bill_settlements.to_guest`, `bill_participants.name` of a guest she named; `trip_ai_suggestions` name, reason, place_*), plus 11 salted free-text columns of the same rows (`emoji`, `unit`, `category`, `source`, `recipe_source`, `cloudkit_record_id`, `list_type`, `accent_color_hex`, `archive_reason`). The handover keeps shared content whole by design; there is no per-person scrub or leaver choice (DB-02). Her special-category canary (`severe peanut allergy`) is in this set.

**Orphans (rows kept, her links nulled, no canary in them).** `bill_claims` 2, `bill_settlements` 4 (2 hold her guest text), `bill_participants` 3, `bill_recurrences` 2 (paused), `bills` 1, `clearlist_ai_spend` 1 (`user_id` and `task_id` null: model, tokens, cost, timestamp), `share_invites` 1 (`used_by` null). These are the split maths and the ledger the stayers need; nothing in them names her.

Ids: after deletion her user id remains only in `list_items.last_modified_by`, `grocery_lists.last_modified_by` and `storage.objects.name`. Her device id remains nowhere (`inbox_capture_keys`, `inbox_imports.device_id`, `inbox_actions.claim_device` cascade; the push token goes with `clearlist_push_devices`).

### 3.2 `inbox_delete_my_data()` (inbox scope)

Removes imports (with attachments, extractions, actions, typed drafts, jobs, entity links), account events, rules, evidence, entities, notifications; queues every object under her prefix (3 of 3 here, including one no attachment names); the drain removes them. Kai's inbox and objects are untouched. **(b): none.** **(a):** `inbox_capture_keys.label` (account configuration kept by design: "settings and keys stay"), `clearlist_plan_grants.granted_by` (operator's grant record, salted), and Kai's two `#kai` keys. Not touched, by design: `inbox_settings`, `inbox_notify_prefs`, capture keys, `clearlist_ai_tasks` and `clearlist_ai_spend` (ledger: ids and counts), `inbox_storage_purge` rows until drained.

### 3.3 Retention purge (inbox scope)

`clearlist_inbox_retention_purge`: hold expiry, originals (`deleted_at`, `sidecar_text` null, object queued), bodies (`text_body`, `url`, `source` name, title, source_title, source_url null, `body_purged_at`), orphan objects, then prunes. **Measured: originals, bodies, sidecar text and objects of ended imports go; derived data stays (P1-M3).** The import still in review keeps everything, by design. With `retention_days` 30 at +31 days Kai's own default clock has also run, so his import body goes too (the first test asserts `originals` is 1 at 0 days and 2 at 30).

Surviving canaries after the pass (class b unless noted; same at 0 and 30 days, except `inbox_jobs.carry`):

| Table.column | Kinds that survive | Note |
| --- | --- | --- |
| `inbox_extractions.draft` | name, email, phone, address, card, booking_ref | Every extracted field. Matching reads earlier drafts. |
| `inbox_extractions.evidence` | name, email, booking_ref | Verbatim quote of each field's line. Nothing reads it after the import ends. |
| `inbox_extractions.validation` | name | Same. |
| `inbox_actions.payload` | name, phone, address, booking_ref | A plan's title, a link, a receipt's lines. Undo reads it. |
| `inbox_actions.match`, `question` | address; name | |
| `inbox_actions.applied_ids` | name, passport | Salted. |
| `inbox_entity_versions.snapshot` | name, phone, booking_ref | Reconciliation reads it months on. |
| `inbox_typed_drafts.draft` | name, email, address, postcode | |
| `inbox_events.detail` | name, email, phone | Events live 365 days. Production writers record ids, codes and counts only: upper bound. |
| `inbox_jobs.carry` (0 days only) | name, email | A done job lives 30 days (step 4), so at `retention_days` 0 it outlives the body by a month. Upper bound. |

(a): `inbox_rules` and `inbox_rule_evidence` (`label`, `value_key`, `fields`: own 180-day clock, owner can reset), `inbox_capture_keys.label`, `clearlist_plan_grants.granted_by`, the import in review (`text_body`, `source`, `sidecar_text`), and Kai's draft (and, at 0 days, his body).

Storage after the retention pass and drain: the ended import's original and both orphans (hers and Kai's) are removed; the original of the import in review stays, as designed.

### 3.4 Totals

| Operation | Survivor keys | (a) | (b) |
| --- | --- | --- | --- |
| Account deletion | 48 | 40 | 8 |
| `inbox_delete_my_data` | 4 | 4 | 0 |
| Retention, 0 days | 24 | 13 | 11 |
| Retention, 30 days | 22 | 12 | 10 |

## 4. Storage

| Check | Result |
| --- | --- |
| Account deletion, `inbox-private/<ava>/...` (live attachments, an unreferenced object) | Removed through the Storage API, owner-less objects included (listing by prefix). |
| Account deletion, objects with `owner`/`owner_id` = Ava in any bucket | Removed. |
| Account deletion, owner-less objects under her prefix outside `inbox-private` | **Not listed, not removed** (2 here). DB-04. |
| Account deletion, `inbox_storage_purge` rows | Cascade away with the user; safe because the listing already removed the objects. |
| `inbox_delete_my_data`, every object under her prefix | Queued in `inbox_storage_purge` (live attachments and strays); the drain removes all. |
| Retention, ended import's original, orphans | Queued (`retention`, `orphan`), drained. The live import's original is not queued. |
| Buckets that exist | Only `inbox-private` is created by a migration. No app or function code writes to any other bucket (searched ios, android, web, functions). Legacy buckets in the live project cannot be checked from the repo. |
| Bytes | The stand-in drops the bytes with the row; the real bytes are removed only by the Storage API (the existing design, and why SQL deletion of `storage.objects` is avoided). |

## 5. Export (access and portability)

**There is no account-wide export on the server.** The only server path is the inbox export: `inbox_export(p_cursor, p_limit)` and `inbox-api {"op":"export"}` (CONTRACT section 16.5), implemented by `clearlist_inbox_export`, with the originals as signed links. iOS has local CSV exports of receipts and an App Intent export of on-device data (SwiftData, CloudKit-backed), neither from Supabase. The person's own iOS data lives in CloudKit, which Apple holds; this sweep does not measure it.

Coverage of Ava's rows (measured: row ids found in the export pages, then each column):

| Table | Exported | Path / what is missing |
| --- | --- | --- |
| `inbox_imports`, `inbox_attachments`, `inbox_extractions`, `inbox_actions`, `inbox_typed_drafts` | yes | `imports[].import`, `.attachments`, `.extractions`, `.actions`, `.typed_drafts` |
| `inbox_events` | yes | `imports[].events` and `account.events` |
| `inbox_entities`, `inbox_entity_versions` | yes | `account.entities[].entity`, `.versions`, `imports[].entity_link` |
| `inbox_rules`, `inbox_rule_evidence`, `inbox_notifications`, `inbox_settings`, `clearlist_plan_grants` | yes | `account.*` |
| `inbox_capture_keys` | yes | `account.capture_keys` without `key_hash` |
| `clearlist_ai_tasks` | yes | `imports[].task` |
| `clearlist_ai_spend` | partial | `imports[].calls` omits id, task_id, user_id, max_cost_micro_usd |
| `inbox_entity_refs` | partial | `account.entities[].refs` omits id, entity_id and `ref_hash` (a keyed hash, not personal text) |
| `inbox_notify_prefs` | partial | `account.notify_prefs` omits created_at, updated_at |
| `inbox_jobs`, `inbox_storage_purge` | no | queue state and a transient purge queue |
| `clearlist_profiles` (name, e-mail, avatar, payment handles, locale) | **no** | no path |
| `grocery_lists`, `list_items`, `list_shares`, `list_activity`, `list_rsvps`, `plan_votes`, `share_invites`, `trip_admins` | **no** | no path (her lists, trips, plans, items she typed) |
| `bills`, `bill_lines`, `bill_participants`, `bill_claims`, `bill_settlements`, `bill_recurrences` | **no** | no path |
| `recipes`, `recipe_ingredients` | **no** | no path |
| `trip_ai_runs`, `trip_ai_suggestions`, `trip_ai_votes`, `trip_ai_consents` | **no** | no path |
| `clearlist_api_usage`, `clearlist_push_devices`, `clearlist_notification_prefs`, `clearlist_list_notifications`, `clearlist_inbox_beta_users`, `clearlist_trip_ai_beta_users` | **no** | no path |
| `storage.objects` (non-inbox) | no | none exist in practice |

## 6. Candidate findings

Severity as in FINDINGS.md. Evidence is a test key or a measured row; the lead merges these into FINDINGS.md.

| Id | Sev | Finding | Evidence |
| --- | --- | --- | --- |
| DB-01 | medium | **Her name stays on other people's content.** `list_items.added_by` (copied by trigger) and `checked_by` keep her display name on every item the handover keeps, and the feed rows Kai's actions wrote about her keep it in `list_activity.target_name`. `checked_by` has no id beside it, so it cannot be cleared by id. | `account` b entries |
| DB-02 | medium (owner decision) | **No per-person scrub of shared content.** Text she typed into a shared trip, list or bill (her address, passport number, a special-category note such as an allergy) stays whole with the new owner. The handover is deliberate (shared items are never cascade-deleted) but there is no choice for the leaver and no scrub of identifiers inside it. | 32 `#ava` (a) keys |
| DB-03 | low | **Her user id on lists and items.** `last_modified_by` has no foreign key on `list_items` and `grocery_lists`; the bill tables are cleared, these are not. | `account` b entries |
| DB-04 | low | **Owner-less objects outside `inbox-private` are missed.** `clearlist_deletion_storage` lists by `owner`, `owner_id` or the inbox prefix. A service-role upload under her id in another bucket survives. Nothing writes there today. | `STORAGE_KNOWN.account` |
| DB-05 | medium (owner decision P1-M3) | **Derived data outlives the body purge.** After retention (also at `retention_days` 0) the extraction `draft`, `evidence`, `validation`, action `payload`, `match`, `question`, entity `snapshot` and typed `draft` keep name, e-mail, phone, address, card number and booking reference, until delete-my-data or account deletion. `evidence` and `validation` are read by nothing after the import ends. | `retention_0`, `retention_30` b entries |
| DB-06 | low | **`inbox_jobs.carry` and `inbox_events.detail` run on their own clocks** (30 and 365 days), not `retention_days`. Production writers may keep them free of content; unverified. | `retention_0` |
| DB-07 | medium | **No account-wide export.** Access and portability are met only for the inbox. The profile, lists, trips, plans, bills, settlements, recipes, trip AI data and usage are in Supabase and not exportable (CloudKit holds the on-device copy). | section 5 |
| DB-08 | low | **Apple Maps cache.** A cached answer for her address stays up to 24 h after deletion and is dropped only when a later put runs (`clearlist_apple_cache_put`). Unlinkable by design. | `account` b entry |
| DB-09 | low | **Capture-key labels and plan-grant labels survive "Delete Smart Inbox Data"** by design. The label is typed by the owner and may be a name ("Ava's iPhone"). Worth saying in the sheet's wording. | `delete_my_data` a entries |
| DB-10 | info (owner question) | **Not measurable here.** Supabase Auth's own tables beyond users, sessions and refresh tokens (`auth.identities`, `auth.audit_log_entries`, MFA and one-time-token tables), Edge function logs, and backups. PGlite has the stand-in only. Check on the live project that the Auth delete removes identities and what the audit log retains (IP, e-mail). | PRIVACY_REVIEW open questions 7 and 14 |
| DB-11 | info | **Ledger rows stay anonymised.** `clearlist_ai_spend` (user_id and task_id null) and the bill rows keep model, token and money facts with no link to her. Fine if the owner agrees they are not personal data. | orphans list |

## 7. What a fix would touch (the (b) items)

| (b) item | SQL to change |
| --- | --- |
| `list_items.added_by`, `checked_by`, `crossed_out_by`, `last_modified_by` | `clearlist_handover_shared_items(uuid)`: before its `UPDATE list_items SET user_id = gl.user_id`, scrub `added_by`, `checked_by`, `crossed_out_by` (to null or a "Former member" label) and `last_modified_by` for items whose `user_id = p_user` (and `last_modified_by = p_user`). Writers: `list_items_added_by()` (trigger), `clearlist_stamp_modified()` (stamps `last_modified_by`). `checked_by` and `crossed_out_by` carry no id: matching on `user_id` of the checker needs a new id column, or a name match. |
| `grocery_lists.last_modified_by` | Same function; also `clearlist_hand_over(uuid,uuid,boolean)` and `clearlist_stamp_modified()`. Alternative: a foreign key `ON DELETE SET NULL` (a migration) for both tables. |
| `list_activity.target_name` (and `user_name` on rows she wrote that are kept) | `clearlist_release_bills(uuid)` is the existing "release her links" step: add a feed step (or a new `clearlist_release_feed(uuid)` called by the handler). Writers: `list_activity_author_name()`, `list_activity_admin_actions()`, `clearlist_members_feed(uuid,uuid,text,uuid,timestamptz)`, `list_items_assignee()`. The rows to clear are found by `target_name` equal to her display name or `list_shares.display_name` at the time. |
| `storage.objects` owner-less outside the inbox | `clearlist_deletion_storage(uuid)`: add `OR starts_with(o.name, p_user::text || '/')` for every bucket (or restrict by bucket), and keep the 500 batch limit. |
| `clearlist_apple_cache.value` | `clearlist_apple_cache_put(jsonb)` (drops expired rows only on a put): shorten the TTL for address queries or add a cron job. Not user-linked, so erasure cannot target it. |
| Derived data after retention | `clearlist_inbox_retention_purge(timestamptz)`, step 2b "Bodies": blank `inbox_extractions.evidence` and `validation`; then a second clock for `inbox_extractions.draft`, `inbox_actions.payload`/`match`/`question`, `inbox_entity_versions.snapshot`, `inbox_typed_drafts.draft` (CONTRACT 16.4; OWNER_CHECKLIST E2). `inbox_actions_payload` and `inbox_rule_evidence_hook` triggers must tolerate the blanked rows. |
| `inbox_jobs.carry` at retention 0 | Same function, step "jobs": delete done jobs of ended imports, or null `carry`. |
| `inbox_events.detail` | Same function, step "events": keep `detail` but drop content keys, if any writer ever adds them (`inbox_record_event(uuid,uuid,text,text,jsonb)`). |
| Shared content typed by her (DB-02) | `clearlist_handover_shared_items(uuid)`: an owner decision first (keep, scrub identifiers, or let the leaver choose per list). |
| Export (DB-07) | A new account export RPC next to `clearlist_inbox_export(uuid,text,integer)` and an `inbox-api`-style route. No existing function covers it. |

## 8. Tests

`supabase/tests/gdpr-erasure.test.mjs` (7 tests): seeding coverage, account deletion, delete-my-data, retention 0, retention 30, export coverage, ids. Helpers `supabase/tests/gdpr/db-world.mjs`, classification `supabase/tests/gdpr/erasure-known.mjs`. Together with the scanner's 5, 12 pass.

## 9. After S-01 (branch `local/gdpr-sql`)

Four new migrations, none live (`supabase/ROLLOUT.md` "GDPR erasure, minimisation and export"). The ratchet (`gdpr/erasure-known.mjs`) was worked down with them; every remaining entry has its reason there.

| Operation | Before: keys (a / b) | After: keys (a / b) |
| --- | --- | --- |
| Account deletion | 48 (40 / 8) | 42 (41 / 1) |
| `inbox_delete_my_data` | 4 (4 / 0) | 4 (4 / 0) |
| Retention, 0 days | 24 (13 / 11) | 16 (16 / 0) |
| Retention, 30 days | 22 (12 / 10) | 14 (14 / 0) |

| Finding | Fix | Where |
| --- | --- | --- |
| DB-01, DB-03 | `clearlist_handover_shared_items` (with `clearlist_leaver_names` and `clearlist_release_list_names`): `added_by` on the leaver's items, `checked_by`, `crossed_out_by` and `list_activity.target_name` holding one of the leaver's names (profile and memberships) on the lists of every tree the leaver is on, and `last_modified_by` holding the leaver's id on any list or item, become NULL. Items, lists and feed rows stay with the group. Both apps render NULL with no change ("Added 2 min ago", no "Collected by", "someone" in the feed). | `20261218150000_gdpr_account_erasure` |
| DB-04 | `clearlist_deletion_storage` lists the leaver's prefix in every bucket. `STORAGE_KNOWN.account` is now empty. | same |
| DB-05 | A trigger on `inbox_imports.body_purged_at` runs `clearlist_inbox_minimise` when the retention pass blanks a body: the table in `docs/universal-inbox/CONTRACT.md` §16.4 ("Derived data at the body purge"). Blanked: `evidence` quotes, `validation`, `question`, typed drafts, non-code `match`, anything in `applied_ids` but ids and fingerprints, a superseded or hidden dismissed payload beyond its ids, any draft or snapshot key no reader reads. | `20261218150100_gdpr_inbox_minimise` |
| DB-06 | `inbox_jobs.carry` is cleared with the body; a trigger on `inbox_events` keeps only the writers' keys with ids, codes, counts and flags on every write (and the migration cleans what is stored). The writers were already content-free; only seeded or future content is dropped. | same |
| DB-07 | `clearlist_account_export(cursor, limit)`, authenticated, paged: profile, auth e-mail, push devices without tokens, lists, items, trips, plans, votes, RSVPs, invites, bills, splits, settlements, recurring bills, recipes, trip-AI data, usage and the AI ledger, and a pointer to the inbox export. Coverage of Ava's tables went from 15 of 49 "yes" to 43 of 50 (the 50th is the sealed-push key table, a secret); `EXPORT_KNOWN` keeps the rest with reasons. Wire contract: `android/docs/API_CONTRACT.md` §12. | `20261218150200_gdpr_account_export` |
| DEV-05 | `clearlist_backup_prune(p_lists, p_forget)`: deletes the items of a personal list the device no longer holds and the personal lists it deleted, and skips anything shared or not the caller's. Needs the apps to call it: API_CONTRACT §8.1. | `20261218150300_gdpr_personal_backup_prune` |
| DB-08 | Accepted, not changed: the Maps cache has no user link (its key is an HMAC with the functions' secret, which SQL doesn't hold), and one would add personal data and a cross-user link. Rows live 24 h plus at most 10 minutes. An owner option: a daily cron that deletes expired rows (today they go only when a later put runs). | none |

**What is kept by design after the body purge, and why (retention, `a` entries).**
- `inbox_extractions.draft`: matching a later import against an earlier one reads the booking kind, title, reference, number, dates and places, or a receipt's merchant, date, currency and total (`inbox_worker_load` related, `match.ts` `factsOf` :96-122). The test "matching reads the same facts" checks the facts are identical before and after.
- `inbox_extractions.evidence`: only each booking reference's `verified` flag (`match.ts:104`). The P1-M3 note that "nothing reads evidence after the import ends" was not quite right: matching reads the flag, so blanking it would demote a later match from `reference` to `unverified_reference`.
- `inbox_actions.payload` of an applied or undone action: undo has no time limit, and both apps parse the whole payload with strict parsers that require its free text (iOS `ServicesInboxApplier.swift:1212-1297`, Android `InboxApplier.kt:1389-1529`; a device that hasn't compensated an undo yet parses it too). Reducing it needs a client change first (below).
- `inbox_entity_versions.snapshot`: reconciliation checks an amendment, cancellation or refund against the latest version's legs, provider, price and receipt totals (`reconcile.ts:103-119`, `:479-560`, `:703-752`).

**Client changes for the lead to hand on.**
1. DEV-05: both apps call `clearlist_backup_prune` after each backup run (API_CONTRACT §8.1, with the tests to add).
2. DB-07: both apps add "Download My Data", fetching every page of `clearlist_account_export` and of the inbox export (API_CONTRACT §12).
3. Optional, to minimise applied payloads too: make undo's compensation parse only `new_ids`, `applied_ids` and the reconcile `changes` (lenient on missing free text) on both platforms; then the server can reduce an applied payload to those after a second clock (an owner decision, P1-M3).

**Fixed by E-01** (branch `local/gdpr-export-clients`): both client changes above are built, on iOS and Android.
- DEV-05: after each backup run both apps call `clearlist_backup_prune` (iOS `SupabaseSyncService.prune`, Android `PersonalBackup.prune`) with the full item ids of every list that landed and the lists gone from the device (`clearlist.backup.<scope>.forget`, kept until a call answers 200). A failure is quiet and retried next run; `PGRST202` skips. Never sent for a list that failed to upload, nor for an archived, template, shared or re-scoped list.
- DB-07: Settings ▸ Account row "Download My Data" (first built in Smart Inbox; moved to Account 12-18) (was "Export Smart Inbox Data") builds ONE zip: `clearlist-account-export.json` (every page of `clearlist_account_export`), the Smart Inbox files when the account has the inbox, and a README. A server without the RPC gets the inbox-only zip and a README that says so.
- Strings marked `OWNER REVIEW`: the row title "Download My Data", the zip's name "ClearList data export", and the new README text. iOS tests compile only (simulator blocked); Android tests run.

## 10. Owner decisions

Left unchanged on purpose. Each needs the owner's choice before any code.

**DB-02: a per-person scrub of shared content.** What the leaver typed into a shared list, trip or bill (an address, a passport number, an allergy note) stays whole with the new owner. Options:
- (a) Keep as now: shared content belongs to the group, like a message in a group chat. Say so in the policy and in the deletion sheet. No code.
- (b) Scrub identifiers only: on deletion, mask strings that look like cards, IBANs, passports, phones and e-mails inside the leaver's own items, notes and bill lines (the typed-placeholder rules of G-D1), leaving the text otherwise. Cheap and deterministic, but it edits the group's list under them and can't catch names or free-text health data.
- (c) Let the leaver choose per list: "leave my items" or "remove my items" in the deletion flow (a new `p_keep_items` on the handover, and an apps change). Removal can break the others' plans, splits and votes, so bills would keep their lines unnamed.
- (d) Remove the leaver's items' notes and free-text fields (`notes`, `link`, `booking_ref`, place fields) but keep the item names. A middle ground with a clear rule.

**DB-09: capture-key labels survive "Delete Smart Inbox Data".** The label is typed by the owner and may name them ("Ava's iPhone"). Options: (a) keep and say in the sheet that devices stay connected; (b) blank labels in `inbox_delete_my_data` (the key still works; the app shows "iPhone"); (c) revoke every key too (the next capture re-registers, iOS P1-L3 already revokes the device's key first).

**DB-10: Supabase-internal data the repo can't measure.** `auth.identities`, `auth.audit_log_entries` (IP addresses, e-mail), MFA and one-time-token tables, Edge function logs and backups. Options: (a) check on the live project, read-only, that the Auth delete removes identities and what the audit log keeps and for how long, then state it in the policy; (b) add a periodic deletion of old audit-log rows if the project allows it (Supabase manages that schema); (c) accept Supabase's retention and name it in the policy's retention table.

**DB-11: anonymised ledger rows.** `clearlist_ai_spend` (user and task nulled) and bill rows (places "former", settlements unnamed) keep model, token and money facts with no link to the person. Options: (a) accept: they are not personal data once unlinked, and the stayers' split maths and the operator's cost history need them; (b) delete the AI ledger rows on account deletion (cost history loses them; caps are per account, so nothing else changes); (c) aggregate them per day and model after N days, then delete the rows.
