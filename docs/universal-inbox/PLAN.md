# Smart Inbox Part 1: build plan

Plan v1, 17 December 2026, branch `claude/smart-inbox`. Inputs: `BRIEF.md` (the spec), `AUDIT.md` (repository facts, cited here as A§n), and the owner facts of 17 December. Out of scope: email, Cloudflare, DNS, StoreKit, production deploys, and real model calls before budget B4 is approved (`BLOCKERS.md`). The gates are in `ACCEPTANCE.md` and the run log is in `PROGRESS.md`.

## 0. Decisions

| # | Decision | Why |
| --- | --- | --- |
| 1 | The queue is a plain Postgres table: leases taken with `FOR UPDATE SKIP LOCKED`, a fencing token, attempts, backoff and a `dead` state. Not pgmq. | PGlite cannot load pgmq (A§10). The job, the ledger reservation and the import status must change in one transaction. It also means one fewer production extension. |
| 2 | Three kicks. Ingest runs instant jobs through `EdgeRuntime.waitUntil` (the trip-ai precedent, A§5). pg_cron runs the lease sweep in plain SQL. In production, pg_cron and pg_net call `inbox-worker` every minute and at night (the owner enables pg_net at deploy, B6). The app also kicks when it comes to the foreground. | The worker then runs without the app in production. Everything except the HTTP hop can be tested in PGlite. |
| 3 | One import is one shared item (a text, URL or file). A share of N items makes N imports, grouped by `capture_id`. | Each item gets its own status, task charge and dedupe. |
| 4 | The server never writes personal domain data. It keeps typed drafts and proposed actions, and the device applies each action once, under ids the server allocated. | Personal data lives only in CloudKit, and the backup only pushes (A§4). The trip-ai local-apply precedent works this way. |
| 5 | Personal targets (for example, which trip) are resolved on the device by deterministic matching. The server matches only what it can see: the user's other imports and the shared trips the user can access. | No personal history is uploaded, which keeps data to a minimum. |
| 6 | The share extension authenticates with a per-device capture key: submit-only, stored hashed, revocable. It sits in the Keychain under the App Group access group. The extension never holds or refreshes the Supabase session. | No refresh-token race with the app. A late background send survives an expired session. Least privilege. |
| 7 | No new SwiftData model. The outbox and the status cache are App Group files. The apply-once marker reuses `AppliedInboxOperation(operationID, accountScope)` (`ServicesAccountLifecycle.swift:56`). | A new model would need a CloudKit schema deployed by hand. |
| 8 | Every inbox channel shares one task ledger, `clearlist_ai_tasks`. Receipt scans and trip-ai keep their own RPCs and charges, and `clearlist_ai_balance()` shows all three meters together. Pooling them is owner decision D1. | The owner asked us to align them, not double-count and not change today's charges. |
| 9 | Testers get Pro through a service-only table, `clearlist_plan_grants`. `clearlist_profiles.tier` is ignored. | Users can write `clearlist_profiles`: it has an owner update policy and `GRANT ALL` to authenticated (`supabase/bootstrap/public-schema.sql:1828`, `:2149`). |
| 10 | Model calls reuse the raw-HTTP client shape of `parse-receipt/anthropic.ts` (`fallbacks:"default"`, `effort:"low"`, json_schema output). Model ids come from a config row. | Handlers stay SDK-free for `node --test`, and no model id is hard-coded. |
| 11 | The server parses no untrusted file format; it only sniffs magic bytes. PDF text and OCR text come from the device as a sidecar. Without a sidecar, the file goes to the model as a document or image, within the cost ceiling. | This is how parsing stays sandboxed: no native parser runs in the Edge runtime. |

## 1. Pipeline and states

- **Device states:** `saved_on_device` (the outbox; brief §3's "local pending"), then `uploading`, then `received` (when the server's 202 or 200 arrives).
- **Server states** (`inbox_imports.status`): `received` → `queued` → `processing` → one of `needs_review`, `ready`, `duplicate`, `failed`, `quota_held` or `consent_held`. Then `ready` → `filed` (the device acknowledged it); `needs_review` → `ready` (confirmed or corrected) or `dismissed`; `filed` → `undone`.
- **Stage order:**
  - ingest authenticates, validates and stores privately;
  - `inbox_submit_core` dedupes, reserves the task and enqueues, in one transaction;
  - the worker runs the deterministic parse, then classify and extract (model only if needed), validate, match, policy, write actions, audit, and finally settles or releases the task.
- **Words in the app** (iOS; Android copies them): "Saved on Device", "Received", "Organising", "Waiting for Tonight", "Needs You", "Organised", "Filed", "On Hold", "Couldn't Read". The app never shows "Received" before the server's reply.
- **What "organised" means before the device next opens:**
  - **On the server:** the original is stored and deduplicated; a typed draft is extracted, validated and grouped with related imports (same capture, booking reference or overlapping dates); the policy is decided; and the proposed action is written with server-allocated ids, match hints and reasons. The status is then `ready` or `needs_review`, and the unresolved count is correct.
  - **On the device:** nothing appears in trips, receipts or recipes until a device applies the action, at the next foreground (background refresh comes in S2-13). Applying is local and deterministic, with no AI wait.

## 2. Data model (`supabase/migrations`, timestamps fixed in §9)

| Table | Key columns | Authenticated client |
| --- | --- | --- |
| `inbox_imports` | `id`, `owner_id`→auth.users cascade, `capture_id`, `item_id`, `channel`, `contract_version`, `status`, `lane`, `domain`, `content_hash`, `duplicate_of`, `source` jsonb (≤4 KiB), `text_body` (≤100k chars), `url`, `retain_until`, `last_error`, timestamps. Unique on (`owner_id`, `capture_id`, `item_id`) | select own |
| `inbox_attachments` | `id`, `import_id` cascade, `owner_id`, `object_path`, `sniffed_mime`, `declared_mime`, `byte_size` ≤10,000,000, `sha256`, `page_count`, `sidecar_text` (≤50k), `deleted_at` | select own |
| `inbox_extractions` | `id`, `import_id`, `version` (this is the history), `kind` (det\|model), `model`, `prompt_version`, `schema_version`, `domain`, `draft`, `evidence`, `validation`, `tokens_in`/`tokens_out`, `cost_micro_usd`. Unique on (`import_id`, `version`) | select own |
| `inbox_actions` | `id`, `import_id`, `owner_id`, `kind`, `payload` (v1 schema with server-allocated `new_ids`), `match` (hints and reasons), `question`, `policy` (auto\|review), `state` (proposed, approved, applying, applied, dismissed, undone, superseded), `claim_device`, `claim_until`, `applied_ids`, `version` | select own; writes go through RPCs |
| `inbox_events` | `id`, `owner_id`, `import_id`, `actor` (system\|user\|device\|operator), `event`, `detail` (redacted) | select own |
| `inbox_settings` | `owner_id` pk, `smart_filing`, `consent_version`, `consent_at`, `consent_revoked_at`, `default_lane`, `auto_file`, `digest`, `urgent_alerts`, `retention_days` | select own; writes through an RPC |
| `inbox_capture_keys` | `id`, `owner_id`, `key_hash`, `platform`, `label`, `created_at`, `last_used_at`, `revoked_at` | select own, without the hash |
| `inbox_jobs` | `id`, `import_id`, `stage`, `lane`, `state` (pending\|leased\|done\|dead), `attempts`, `max_attempts` 5, `run_after`, `lease_token`, `leased_until`, `last_error` | none |
| `inbox_batches` | `id`, `provider_batch_id`, `state`, `job_ids`, `submitted_at`, `ended_at` | none |
| `clearlist_ai_tasks` | `id`, `user_id`, `feature`, `unit_ref` (unique per feature), `lane`, `state` (reserved\|settled\|released), `period_month` (UTC), `cost_micro_usd` | select own |
| `clearlist_ai_spend` | `id`, `user_id`, `task_id`, `model`, `mode` (standard\|batch), tokens in/out/cache, `cost_micro_usd`, `at` | none |
| `clearlist_plan_tiers` | `tier`, `monthly_tasks`, `instant_tasks`, `overnight_tasks`, `task_ceiling_pence`, `monthly_spend_cap_pence` | select |
| `clearlist_plan_grants` | `user_id`, `tier`, `reason`, `granted_by`, `starts_at`, `expires_at`, `revoked_at` | select own |
| `clearlist_inbox_flags`, `clearlist_inbox_beta_users`, `clearlist_inbox_ops` | flag key → off\|beta\|on. The ops row holds the caps, `usd_per_gbp`, model id per role and the breaker | none |
| `inbox_rules` (S2-01) | `id`, `owner_id`, `scope`, `action`, `origin` (explicit\|learned), `evidence_count`, `state`, `expires_at` | select own; writes through RPCs |
| `inbox_entity_refs` (S2-03) | `owner_id`, `ref_kind`, `ref_hash`, `import_id`, `extraction_version` | none |

**RLS, for every table:**
- RLS is on. Authenticated users only select their own rows and never insert, update or delete. Anon gets nothing.
- Every write is a `SECURITY DEFINER` RPC that pins `auth.uid()` and sets `search_path`. The worker uses the service role; service-only RPCs grant EXECUTE to `service_role` alone.
- Account deletion: every table cascades from `auth.users`, and `clearlist_deletion_storage` lists the user's prefix in `inbox-private` (A§6).

**Seeds:** Free has 4 tasks (≤4 instant, ≤4 overnight), a 2.5p task ceiling and a 12p monthly spend cap. Pro has 40 (10 instant, 30 overnight), the same ceiling and a 70p cap. All flags start `off`, and everyone is Free unless a grant row says otherwise.

## 3. Queue and worker

- **SQL, all service-only:**
  - `inbox_claim_jobs(lane, limit, lease_s)` runs `UPDATE … WHERE id IN (SELECT … WHERE state='pending' AND run_after<=now() ORDER BY run_after FOR UPDATE SKIP LOCKED LIMIT n) RETURNING id, lease_token`.
  - `inbox_complete_job` and `inbox_fail_job` refuse a stale token, so a late worker cannot overwrite a job someone else reclaimed.
- **Failure:** below max attempts, the job goes back to `pending` with `run_after = now() + min(30 s·2^attempts, 1 h)` plus jitter. At max, it is marked `dead`, the import becomes `failed`, the task is released and an event is written.
- **Sweep:** `inbox_sweep()` runs from pg_cron every minute. It requeues expired leases (or marks them dead), releases reservations older than 30 minutes, and ends held imports past retention. Operators requeue dead jobs with `inbox_requeue_dead` (S2-12).
- **Instant worker:** it stops claiming after 110 s of wall clock (the Free limit is 150 s, A§11); leases last 180 s, the model timeout is 60 s, and a run takes at most 5 jobs. Each step is idempotent: an extraction is keyed by (`import_id`, `version`) and its actions are rewritten under the same version, so a rerun after a crash duplicates nothing.
- **Overnight lane:** at 01:00 UTC, `mode=batch-submit` claims overnight jobs with a 26 h lease and sends one Message Batches request per task (`custom_id` = job id). `mode=batch-poll` runs every 15 minutes and reads results by `custom_id`, never by position. An errored or expired result is retried the next night, then goes to review. No completion time is promised.
- **PGlite tests:** PGlite has one connection, so the tests interleave steps by hand: claim, expire, reclaim, then a late complete with the old token, which must be refused.

## 4. Attachment storage

- **Bucket:** `inbox-private`, `public=false`, `file_size_limit` 10,000,000. Allowed types: PDF, JPEG, PNG, HEIC, HEIF and plain text.
- **Paths and writes:** objects live at `<owner_id>/<import_id>/<attachment_id>`. Only `inbox-ingest` (service role) writes, after the magic bytes match the declared type family, and the bucket gets no client policy.
- **Originals:** `inbox-api` checks ownership, then returns a signed URL that expires in 60 s. Signed URLs are never logged.
- **Retention:** originals are deleted `retention_days` after an import is filed or dismissed. The default is 30 days, and the user can choose 0, 30 or 90 (D7). Purging, export and the deletion hooks come in S2-12 and S2-14.
- **PGlite:** S1-01 adds a `storage.buckets` stand-in to `schema-fixture.mjs` (only `storage.objects` exists today). Uploads go through an injected adapter that tests stub.

## 5. Ledger, caps and cost

- **What a task is:** one import item processed by AI and settled. Deterministic results, duplicates and failures charge nothing, and retries or escalation inside a task never charge again. This matches today's scan rule: only successes count, and a failure refunds the reservation (A§5). Owner decision D2.
- **Reservation:** the worker reserves lazily, just before an import's first model request (S1-15, `inbox_reserve_for_job`), under a per-user advisory lock, and checks the month total, the lane's allowance and the spend cap.
  - **Lanes by task (SL-1):** the 10 instant and 30 overnight tasks are not "the first 10 instant". The task is reserved in the lane the import prefers (CONTRACT §13 "Lanes by task"): a change notice, a booking or a quick note prefers instant; a receipt, a recipe, an invoice, a link or a scan prefers overnight; a person who chose overnight always prefers overnight. Behind the flag `lanes:task`.
  - If the preferred lane's tasks are used up, the task falls back to the other lane, and the job moves with it (overnight is "Waiting for Tonight").
  - If both are used up, it is `quota_held` until the UTC month resets, for at most 45 days (D8).
  - A unique `unit_ref` per task means a replay never charges twice.
- **Balance:** `clearlist_ai_balance()` returns the inbox meters, `clearlist_scan_balance` and the trip-ai counters, without changing any of them. A test proves inbox tasks leave the scan balance alone.

**Prices** come from the claude-api skill (its model table is cached as of 6 October 2026). S2-15 re-checks them on the live pricing page before any figure reaches the owner.

| Model id | Input $/MTok | Output $/MTok | Notes |
| --- | --- | --- | --- |
| `claude-sonnet-5-5` | 2.00 | 10.00 | Cache read 0.20. The owner's default, used with `effort:"low"`. Thinking cannot be set to `disabled`, and it is billed as output. |
| `claude-haiku-5-5` | 0.10 | 0.50 | For prompts up to 100K tokens (0.50 and 2.50 above that). No server-side refusal fallback. A first-pass candidate (D5). |

Message Batches cost 50% of every token; most finish within 1 h, and results expire at 24 h. Cache writes cost 1.25× (5-minute TTL), reads about 0.1×.

**Budget:** about 70p per subscriber a month. A typical Pro user uses about 20 tasks (owner), so about 3.5p a task. The worst case uses all 40, about 1.75p a task.

**Hard caps** (in pence; prices are in USD, and the operator sets the `usd_per_gbp` rate, D4):
- **Per-task ceiling: 2.5p at standard rates**, which is 1.25p when batched. Before each call, the worker counts input with `count_tokens` (the existing pattern) and adds `max_tokens` × the output price, summed across the task's retries and escalations. Over the ceiling, it sends fewer pages; if that is still too much, the import goes to review with no charge. At an illustrative 1.25 $/£, the ceiling is about 8k input plus 1.5k output tokens on Sonnet 5.5.
- **Worst case for Pro:** 10 instant × 2.5p plus 30 overnight × 1.25p is 62.5p. A 7.5p allowance for failed calls brings it to the **70p monthly cap per user**. Reaching the cap holds the import with reason `spend_cap` and raises an ops alert.
- **Worst case for Free:** 4 × 2.5p is 10p; the cap is 12p (D3).
- **Global limits:** a daily and a monthly spend cap, plus a circuit breaker that pauses only AI. S2-15 proposes the values (B6).

**Benchmark report (S2-15)**, for each type, model and mode: tokens in, out and image, retries, escalations, storage and egress, and cost per successful import. Two scenarios:
- **Typical:** 20 tasks, at lane splits of 5/15 and 10/10, compared with 3.5p a task.
- **Worst case:** 40 tasks at the ceiling and at the measured 95th percentile, compared with 70p.

**Cost levers, in order:**
1. Dedupe by hash or booking reference.
2. Deterministic parsing (JSON-LD, ICS, link metadata).
3. The device's text sidecar instead of images.
4. Only the relevant pages (at most 10).
5. A small typed schema.
6. `effort:"low"`.
7. Overnight batches.
8. A cached fixed prompt, where the prefix is long enough.
9. Escalation only after a validation failure (D5).

## 6. Contract outline (S1-03 writes it in full to `docs/universal-inbox/CONTRACT.md` and `android/docs/API_CONTRACT.md`)

- **Version and transport:** v1. `POST /functions/v1/inbox-ingest` as `multipart/form-data`: a part `envelope` (JSON, ≤64 KiB) and parts `file-<n>`. One request carries a whole capture, so one background upload-from-file is enough.

```json
{"v":1,"capture_id":"uuid","channel":"ios_share","device_id":"uuid","captured_at":"2026-12-18T09:30:00Z",
 "time_zone":"Europe/London","locale":"en_GB","source":{"title":"…","url":"…"},
 "items":[{"item_id":"uuid","kind":"file","part":"file-0","name":"Booking.pdf","declared_mime":"application/pdf",
           "byte_size":182311,"sha256":"hex","pages":3,"text":"optional PDF text or OCR, ≤50k"},
          {"item_id":"uuid","kind":"url","url":"https://…","title":"…"},{"item_id":"uuid","kind":"text","text":"…"}]}
```

- **Auth boundary:** `Authorization: Bearer <Supabase JWT>` from inside the app, or `X-ClearList-Capture: <key_id>.<secret>` (plus the public `apikey` header) from the extension, shortcuts or background sends. `verify_jwt=false` in `config.toml`, as `delete-account` does, so the function checks both itself. The owner comes only from the token, and an envelope that names an owner gets a 400.
- **Idempotency:** the key is (owner, `capture_id`, `item_id`). A replay with the same content gets a 200 with the original import ids and statuses: no new rows, objects or charges. A replay with different content gets a 409.
- **Limits:** ≤10 items; ≤10 MB a file; ≤30 MB a request; text ≤100k chars; URL ≤2,048 chars (https or http); sidecar ≤50k chars; ≤10 PDF pages processed (the rest kept for review). Per account: 60 items an hour, 300 a day, and 20 failed AI tasks a day.
- **Responses and errors.** Every error body is `{error, message, retryable}`.

| Status | Code | Client action |
| --- | --- | --- |
| 202 / 200 | — | Mark Received (200 is a replay). |
| 400 | `invalid_envelope`, `unsupported_version` | Keep the item, show "Couldn't Send", log it as a bug. |
| 401 | `unauthenticated` | Keep the item. The app registers a new key on next open, then retries. |
| 403 | `channel_disabled`, `not_enabled` | Keep the item and retry when the flag or setting changes. |
| 409 | `idempotency_conflict` | Keep the item and report it. |
| 413 / 415 | `too_large`, `unsupported_type` | Show "Too Large" or "Can't Read This Type". Never retry. |
| 429 | `rate_limited` (with `Retry-After`) | Retry after the given time. |
| 5xx / 503 | `unavailable` | Back off. After 24 h, ask the user. |

- **Device RPCs** (JWT): `inbox_state(since)` (cursor, unresolved count, imports, actions); `inbox_decide(action, confirm|correct|dismiss|needs_review, payload, version)` (optimistic version check); `inbox_claim_apply`, `inbox_ack_applied` and `inbox_undo`; `inbox_register_capture_key` (returns the secret once) and `inbox_revoke_capture_key`; `inbox_set_settings`; `clearlist_ai_balance`. `inbox-api` serves `GET ?original=` (the 60 s signed URL) and `POST kick`.
- **Actions v1** for the slice: `trip.add_plans` (optionally with `new_trip`), `receipt.create`, `recipe.create`, `list.add_link`. Each carries `new_ids` for everything the device will create.
- **Trusted-service entry** (for future channels):
  - **SQL:** `inbox_submit_core(owner, channel, envelope, attachments)`, `SECURITY DEFINER`, executable only by `service_role`.
  - **TypeScript:** `submitTrusted()` in `_shared/inbox/trusted.ts`. `inbox-ingest` calls it after authentication. There is no HTTP route to it.
  - **Channels:** public are `ios_share`, `ios_app`, `ios_shortcut`, `ios_safari`, `android_share` and `android_app`. Trusted-only is `test_synthetic`, which proves a second adapter reaches the same pipeline. `email` is reserved for Part 2; a check constraint and a test reject it in Part 1.

## 7. Domain adapters and how results reach the device

| Domain | Deterministic first | Model (only when needed) | Server match | Action applied by the device | Batches |
| --- | --- | --- | --- | --- | --- |
| Flight, hotel, train, event | schema.org reservation JSON-LD; booking-reference pattern; ICS (S2-10) | The booking schema reused from `parse-receipt/booking.ts` and `booking-validation.ts` | Other imports by reference, date or place; shared trips the user can see (proposal only) | `trip.add_plans`. The device picks the personal trip by reference, then by date overlap plus destination. No match: a private draft trip. More than one: one question. | S1-09, S1-11 |
| Grocery receipt | — | The grocery schema, reused (minor units, ISO 4217, totals check) | Duplicate receipts among imports (merchant, date and total) | `receipt.create`. There is no budget module (A§3), so nothing is written to a budget; flag `domain:budget`, with the dependency reported. | S1-09, S1-11 |
| Recipe | JSON-LD Recipe through the safe fetcher (a port of `ServicesRecipeImportService`) | Only for text or screenshots | The device skips it if a recipe with the same `sourceURL` exists | `recipe.create`, plus suggested items marked "on a list" or "not on a list". Never "in the pantry". | S1-09, S1-11 |
| Other link | Title and description through the safe fetcher | None | — | `list.add_link`; review asks which list | S1-09, S1-11 |
| Restaurant receipt | — | The bill schema (`mode:"bill"`) | — | `expense.create`, plus `bill.draft_split` (always review) | S2-09–S2-11 |
| Shopping list | Line split | Only for screenshots | The device dedupes against the target list | `list.add_items` (review) | S2-09–S2-11 |
| Restaurant, attraction | JSON-LD FoodEstablishment or TouristAttraction | A small place schema | — | Typed draft `place.save` behind flag `domain:places` (no module exists) | S2-09–S2-11 |
| Invoice | — | Invoice schema | — | Typed draft `reminder.suggest` behind flag `domain:invoices` | S2-09–S2-11 |
| Unknown or sensitive | — | Classifier only, on minimal text | — | Review; never automatic | S1-05 |

**How results reach the device:**
1. The device reads `inbox_state` when it comes to the foreground, every 30 s while the sheet is open, and later on background refresh or silent push (S2-13).
2. It claims the action. The claim lasts 24 h and belongs to one device.
3. It checks the `AppliedInboxOperation` marker (keyed by action id, synced through CloudKit) and whether the `new_ids` already exist.
4. It inserts the records and the marker in one save, then calls `inbox_ack_applied`. A second device that sees the marker or the ids acknowledges without inserting.

**Shared targets** (trips and lists) are always review-only. After the user confirms, the device writes through the existing shared-list sync.

**Undo** removes only the records the device inserted that are unchanged since (checked by fingerprint), and never touches a user-edited field. If something was edited, the app says so: "You've changed this since; it was kept."

## 8. Policy matrix

The auto column applies only when all of these hold: the user opted in (`auto_file`), the `auto_file` flag is on, and the domain's threshold is met (D6). `auto_file` stays off until S2-15's report is approved.

| Case | Default (review) | Auto-file |
| --- | --- | --- |
| Exact duplicate (same hash, or same reference and content) | `duplicate`; no AI, no charge, not counted | Same |
| Booking; one personal trip matches by reference, or by dates and place | Needs You | File into that trip |
| Booking; no trip matches | Needs You (draft trip ready) | Create a private draft trip |
| Booking; several trips match | One focused question | One focused question |
| Target is shared (trip or list) | Review | Review (it would be a collaborative change) |
| Conflicts with an existing plan, or touches a user-edited field | Review, showing both | Review |
| Grocery receipt whose totals reconcile | Review | File the receipt |
| Totals, currency or date fail validation | Review, with the field flagged | Review |
| Recipe with JSON-LD | Review | Save the recipe; shopping suggestions stay in review |
| Other link; restaurant split; payments; invoices | Review | Review |
| Sensitive class (health, identity, bank, legal) | Review; no AI after the classifier | Review |
| Low evidence, or only the model's own confidence | Review | Review |
| No consent | `consent_held`; deterministic only | Same |
| Out of tasks or spend | `quota_held` | Same |
| External action (book, pay, message, invite) | Never; a text suggestion only | Never |

- **Evidence ranks:** exact ids (booking reference, order number) first, then dates plus place, then merchant plus total plus date, then a model claim. The model's own confidence never decides. The reasons are stored in `inbox_actions.match`. Conflicting evidence means abstain.
- **Learned rules (S2-01):** precedence is explicit rule, then verified learned rule, then inference. A rule needs at least 3 consistent confirmations, flags conflicts, expires after 180 days, can be reset, and comes with an explanation.

## 9. Batches

**Rules for every batch:**
- Work in a worktree off `claude/smart-inbox` and use a Conventional Commit, with the platform in the scope. Don't push or deploy.
- No real model calls and no secrets. Never weaken an existing test.
- iOS work is verified by compiling. List the tests you wrote in `PROGRESS.md` under "iOS tests awaiting simulator".
- iOS identifiers are kebab-case and start with `inbox-`. Copy follows `docs/HOUSE_STYLE.md`.
- Logs never contain text bodies, file names, URL paths or queries, or model replies.
- If the same failure happens twice, stop and record it; the lead hands it to Opus.
- New files in `ios/Clearlist/` and `ios/ClearlistShare/` join their own target automatically (synchronized folders). A file the extension also needs goes in the ClearlistShare `membershipExceptions` list in `project.pbxproj`; only one batch that touches `project.pbxproj` runs at a time.
- When the wire contract moves, update `android/docs/API_CONTRACT.md` in the same batch.

**Proof commands:**

| Name | Command |
| --- | --- |
| BE | `npm ci --prefix supabase/tests --ignore-scripts && node --test --test-concurrency=1 supabase/tests/inbox-*.test.mjs && node --test --test-concurrency=1 supabase/tests/*.test.mjs` (0 failures; 784 + new) |
| DENO | `deno check --frozen --config supabase/functions/deno.json supabase/functions/*/index.ts` |
| IOS | `cd ios && xcodebuild -jobs 2 -project Clearlist.xcodeproj -scheme Clearlist -destination 'generic/platform=iOS Simulator' build-for-testing CODE_SIGNING_ALLOWED=NO`, then the `ios-release` step of `ios/scripts/check.sh` (`-configuration Release -destination 'generic/platform=iOS' build CODE_SIGNING_ALLOWED=NO`). If `xcrun simctl` stalls, use the shim described in `HANDOFF.md`. |
| AND | `cd android && ./gradlew check && python3 tools/test_port_map.py --check` |

### Stage 1: the vertical slice

**S1-01 · Opus · Core schema, RLS and storage.** Depends on nothing; runs alongside S1-03 and S1-04.
- **Builds:** the §2 tables except jobs, ledger and rules; the bucket and its policies; capture-key register, revoke and resolve; settings and consent RPCs; flag, beta and ops tables; the deletion hooks.
- **Files:** `supabase/migrations/20261218100000_inbox_core.sql`; `supabase/tests/{inbox-fixture.mjs,inbox-rls.test.mjs,inbox-storage.test.mjs,inbox-deletion.test.mjs}`; `supabase/tests/schema-fixture.mjs` (`storage.buckets` stand-in); `supabase/ROLLOUT.md` (a "not applied" entry).
- **Tests:** cross-tenant reads and writes are refused for the 9-actor matrix; anon gets nothing; the key is returned once and stored hashed; a revoked key fails; deletion removes the rows and the prefix. **Proof:** BE.

**S1-02 · Opus · Queue, ledger, caps and submit core.** Depends on S1-01.
- **Builds:** jobs and batches (claim, complete, fail, sweep); the pg_cron sweep (plus a pg_net kick, scheduled only if pg_net exists); tiers, grants, `clearlist_ai_tasks` and `clearlist_ai_spend`; reserve, settle and release, with the lane fallback, caps and breaker; `inbox_submit_core` (idempotency, hash dedupe, reservation and enqueue in one transaction); `clearlist_ai_balance`.
- **Files:** `supabase/migrations/20261218100100_inbox_queue_ledger.sql`; `supabase/tests/{inbox-queue.test.mjs,inbox-ledger.test.mjs,inbox-caps.test.mjs}`.
- **Tests:** stale tokens are refused; backoff works; dead-lettering releases the task; a replay charges nothing; Free stops after 4; Pro allows 10 instant and 30 overnight, then holds; the 70p cap holds; the scan balance is unchanged; a tester grant works. **Proof:** BE.

**S1-03 · Sonnet · Contract v1.** Depends on nothing.
- **Builds:** envelope types and a validator; the limits and error codes; the magic-byte sniffer; the Actions v1 payload types; the docs; shared vectors (valid and invalid envelopes, sniff cases).
- **Files:** `supabase/functions/_shared/inbox/contract.ts`; `docs/universal-inbox/CONTRACT.md`; `android/docs/API_CONTRACT.md` (an Inbox section); `supabase/tests/inbox-contract-vectors.json` with a copy at `ios/ClearlistTests/InboxContractVectors.json`; `supabase/tests/inbox-contract.test.mjs`.
- **Tests:** every vector; an owner field is rejected; `email` is refused on the public route. **Proof:** BE, DENO.

**S1-04 · Sonnet · iOS outbox and capture-key store.** Depends on nothing.
- **Builds:** an App Group outbox `InboxOutbox/` (the `AppGroupInbox` cross-process lock and atomic replace; file protection `completeUntilFirstUserAuthentication`); the item states; a Keychain wrapper for the capture key (access group = App Group, `AfterFirstUnlockThisDeviceOnly`).
- **Files:** `ios/Clearlist/{ServicesInboxOutbox,UtilitiesInboxKeychain,ModelsInboxStatus}.swift`, added to the ClearlistShare exceptions in `project.pbxproj`; `ios/ClearlistTests/InboxOutboxTests.swift`. **Proof:** IOS.

**S1-05 · Opus · Extraction design.** Depends on S1-03.
- **Builds:** a classifier (domain and sensitive class); typed JSON schemas per slice domain; fixed system prompts that mark content as untrusted; a router that tries deterministic parsing first; a model client (standard and Batches; recorded and simulated modes; `count_tokens` pre-check); a cost guard; the `DomainAdapter` interface; sanitising, reusing `trip-ai/sanitize.ts`.
- **Files:** `supabase/functions/_shared/inbox/{classify,schemas,prompts,router,model,cost,adapter}.ts`; `supabase/tests/inbox-fixtures/` (synthetic); `supabase/tests/{inbox-replies.mjs,inbox-extract.test.mjs,inbox-injection.test.mjs}`.
- **Tests:** no invented fields; abstains on low evidence; injection text is ignored; the ceiling refuses an oversize task. **Proof:** BE, DENO.

**S1-06 · Opus · Device RPCs.** Depends on S1-01; runs alongside S1-02.
- **Builds:** `inbox_state`, `inbox_decide`, `inbox_claim_apply`, `inbox_ack_applied` and `inbox_undo`; the action-payload checks; the unresolved count.
- **Files:** `supabase/migrations/20261218100200_inbox_device_rpcs.sql`; `supabase/tests/inbox-device-rpcs.test.mjs`; `CONTRACT.md` and `android/docs/API_CONTRACT.md` (the RPC section).
- **Tests:** only one of two devices can claim; a stale version is refused; a replayed ack is harmless; cross-tenant access is refused; the count excludes ready and filed. **Proof:** BE.

**S1-07 · Sonnet · Ingest and API functions.** Depends on S1-02 and S1-03.
- **Builds:** `inbox-ingest` (JWT or capture-key auth, streamed multipart with byte caps, sniffing, the storage adapter, `submitTrusted`, a `waitUntil` kick); `inbox-api` (the signed URL for an original, and a kick); `config.toml` entries.
- **Files:** `supabase/functions/inbox-ingest/{index,handler,multipart}.ts`; `supabase/functions/inbox-api/{index,handler}.ts`; `supabase/functions/_shared/inbox/{trusted,storage}.ts`; `supabase/config.toml`; `supabase/tests/{inbox-ingest.test.mjs,inbox-api.test.mjs,edge-entrypoints.test.mjs}`.
- **Tests:** every error code; a replay returns 200; a spoofed MIME type is refused; an expired or revoked key gets 401; nothing is logged. **Proof:** BE, DENO.

**S1-08 · Sonnet · Worker pipeline.** Depends on S1-02, S1-05, S1-06, S1-07 and S1-09.
- **Builds:** the claim loop with a deadline; every §1 stage, with settle and release; the overnight batch submit and poll, against a simulated Batches API.
- **Files:** `supabase/functions/inbox-worker/{index,handler,pipeline,batch}.ts`; `supabase/tests/{inbox-worker.test.mjs,inbox-pipeline.test.mjs,inbox-batch.test.mjs}`.
- **Tests:** a crash mid-job then a rerun leaves one extraction and one charge; a 429 or 5xx backs off and then dead-letters; an API outage leaves jobs queued; the breaker holds AI. **Proof:** BE, DENO.

**S1-09 · Sonnet · Slice adapters, matching and policy.** Depends on S1-05.
- **Builds:** the booking, receipt, recipe and link adapters; server matching; the §8 policy matrix; the `link-preview` fetcher moved to `_shared/safe-fetch/` (link-preview re-exports it, and its tests stay green); a JSON-LD recipe port with shared vectors.
- **Files:** `supabase/functions/_shared/inbox/adapters/{booking,receipt,recipe,link}.ts`; `supabase/functions/_shared/inbox/{match,policy}.ts`; `supabase/functions/_shared/safe-fetch/*`; `supabase/tests/{inbox-adapters.test.mjs,inbox-policy.test.mjs,inbox-match.test.mjs,recipe-jsonld-vectors.json}`.
- **Tests:** a row for every policy case; ambiguity produces a question; the link-preview SSRF cases still pass. **Proof:** BE, DENO.

**S1-10 · Sonnet · iOS uploader and share extension.** Depends on S1-03 and S1-04.
- **Uploader:** a multipart body file writer, checked against the vectors; background `URLSession` uploads (the app uses `com.mwbm.Clearlist.inbox.app`, the extension one identifier per launch, and both set `sharedContainerIdentifier` to the App Group); 401 handling, retry and cancel. The app handles `handleEventsForBackgroundURLSession`.
- **Extension:** reads every `NSExtensionItem` and attachment, adding images and screenshots to the activation rule, and streams copies rather than loading whole files. With smart filing on, it persists, shows "Saved on Device" and calls `completeRequest`, with no prompt. With smart filing off, today's flows stay.
- **Files:** `ios/Clearlist/{ServicesInboxUploader,UtilitiesInboxMultipart}.swift` (shared with the extension); `ios/ClearlistShare/{ShareViewController.swift,ShareView.swift,Info.plist,PrivacyInfo.xcprivacy}`; `ios/Clearlist/ClearlistApp.swift`; `project.pbxproj`; `ios/ClearlistTests/{InboxUploaderTests,InboxContractVectorTests}.swift`.
- **Proof:** IOS.

**S1-11 · Sonnet · iOS inbox store and applier.** Depends on S1-03, S1-04 and S1-06.
- **Builds:** the state poll; claim, apply and acknowledge, using existing models (the trip tree and the `BookingImportModel` add path, `Receipt`, `Recipe`, list items); the marker ledger; undo by fingerprint; key registration on sign-in and revocation on sign-out.
- **Files:** `ios/Clearlist/{ServicesInboxStore,ServicesInboxApplier,ServicesInboxAPI}.swift`; `ios/ClearlistTests/{InboxApplierTests,InboxStoreTests}.swift`.
- **Tests:** a second apply is a no-op; undo keeps edited records; another account's actions are ignored. **Proof:** IOS.

**S1-12 · Sonnet · iOS inbox UI.** Depends on S1-11.
- **Builds:** an `inbox-button` toolbar icon with an unresolved-count badge, copying the Archive pattern (A§8); a review sheet (`[.medium, .large]`) showing source, destination, status, fields and the original, with confirm, correct, dismiss and undo, grouped questions and deep links; a Settings "Smart Inbox" section (consent, enable, default lane, auto-file opt-in); a UI seed, with `InboxUITests` added to `check.sh`.
- **Files:** `ios/Clearlist/{ViewsHomeView,ViewsInboxSheet,ViewsInboxRow,ViewsInboxSettingsSection,ViewsSettingsView,ContentView,UtilitiesInboxUITestSeed}.swift`; `ios/ClearlistTests/InboxSheetModelTests.swift`; `ios/ClearlistUITests/InboxUITests.swift`; `ios/scripts/check.sh`. **Proof:** IOS.

**S1-13 · Sonnet · Slice gate.** Depends on all of S1.
- **Builds:** an end-to-end PGlite test (`test_synthetic` through `submitTrusted`, the worker on recorded replies, `inbox_state`, then a simulated decide, claim and ack); the same flow through `inbox-ingest`; updates to `ACCEPTANCE.md` and `PROGRESS.md`.
- **Files:** `supabase/tests/{inbox-e2e,inbox-channel-contract}.test.mjs`. **Proof:** BE, DENO, IOS, AND (Android unchanged).

**S1-14 · Opus · Slice security review.** Depends on S1-13.
- **Reviews:** RLS and cross-tenant access, the capture key, storage and signed URLs, sniffing, SSRF, injection, logs, and idempotency and billing.
- **Fixes:** it writes `docs/universal-inbox/SECURITY_REVIEW_S1.md` and fixes high or critical findings, with tests; the rest go to a Sonnet follow-up, S1-15. **Proof:** BE, DENO, IOS.

### Stage 2: the rest of Part 1 (each batch depends on S1-14 unless noted)

| Batch | Model | Goal | Files | Tests and proof |
| --- | --- | --- | --- | --- |
| S2-01 | Opus | Learned rules: SQL plus the precedence engine | `migrations/20261218100300_inbox_rules.sql`, `_shared/inbox/rules.ts` | `inbox-rules.test.mjs`. BE |
| S2-02 | Sonnet | Rules in the policy step; corrections as evidence; iOS Learned Rules inspect, edit and reset. Depends on S2-01. | `_shared/inbox/policy.ts`, `ios/Clearlist/ViewsInboxRulesView.swift` | `inbox-rules-policy.test.mjs`, `InboxRulesTests.swift`. BE, IOS |
| S2-03 | Opus | Reconciliation: entity references, version history, amendment, cancellation and refund schemas and prompt, update or new, undo semantics | `migrations/20261218100400_inbox_reconcile.sql`, `_shared/inbox/reconcile.ts`, amended and cancelled fixtures | `inbox-reconcile.test.mjs`. BE |
| S2-04 | Sonnet | Update and cancel actions applied on iOS, with field guards and an undo that restores only unchanged fields. Depends on S2-03. | `ServicesInboxApplier.swift`, `CONTRACT.md`, `API_CONTRACT.md` | `InboxReconcileApplyTests.swift`. IOS, BE |
| S2-05 | Sonnet | Proactive deterministic checks (overlap, arrival or check-in gap, duplicate receipt, totals, missing segment), grouped and suppressed | `_shared/inbox/checks.ts`, `ios/Clearlist/UtilitiesInboxChecks.swift`, `ProactiveCheckVectors.json` (shared) | `inbox-checks.test.mjs`, `InboxChecksTests.swift`. BE, IOS |
| S2-06 | Sonnet | App Intents: Save to ClearList (file, text or URL), shared-content import, camera capture, on-screen content when the host provides it. A 10th App Shortcut phrase (the limit is 10, A§2). | `ios/Clearlist/AppIntentsSaveToClearList*.swift`, `AppIntentsShortcutsProvider.swift` | `SaveToClearListIntentTests.swift`. IOS |
| S2-07 | Sonnet | In-app Files, Photos and VisionKit scanner capture, with a Vision OCR sidecar, into the same outbox | `ios/Clearlist/ViewsInboxCapture.swift`, `ServicesInboxOCR.swift` | `InboxOCRTests.swift`. IOS |
| S2-08 | Sonnet (Opus after two failures) | Safari Web Extension target: `activeTab` only, sends URL, title and selection to the outbox, no cookies or page scraping | new `ios/ClearlistSafari/`, `project.pbxproj` | Build only (B5). IOS |
| S2-09 | Opus | Design for the remaining domains: schemas and prompts, ICS and JSON-LD specs, flags for domains with no module | `_shared/inbox/schemas.ts`, `prompts.ts`, `CONTRACT.md`, `API_CONTRACT.md` | `inbox-extract-more.test.mjs`. BE |
| S2-10 | Sonnet | Server adapters for the remaining domains, plus an ICS import parser with shared vectors. Depends on S2-09. | `_shared/inbox/adapters/*`, `_shared/ics.ts`, `IcsImportVectors.json` | `inbox-adapters-more.test.mjs`. BE, DENO |
| S2-11 | Sonnet | iOS appliers for expenses, draft splits, shopping items and typed drafts. Depends on S2-10. | `ServicesInboxApplier.swift`, `ViewsInboxRow.swift` | `InboxApplierMoreTests.swift`. IOS |
| S2-12 | Opus | Ops and retention SQL: queue-health and cost views (service only), dead-job requeue, retention purge cron, export RPC, digest candidates, notification preferences | `migrations/20261218100500_inbox_ops.sql` | `inbox-ops.test.mjs`, `inbox-retention.test.mjs`. BE |
| S2-13 | Sonnet | Digest and urgent alerts: `_shared/push.ts` taken from `list-notify`, a service-role send, suppression; iOS toggles, routing and BGAppRefresh pull. Depends on S2-12. | `_shared/push.ts`, `functions/inbox-worker/notify.ts`, `ios/Clearlist/ServicesInboxNotify.swift` | `inbox-notify.test.mjs`, the `list-notify` tests, `InboxNotifyTests.swift`. BE, DENO, IOS |
| S2-14 | Sonnet | Settings for retention, deletion, export and capture-shortcut help. Depends on S2-12. | `ViewsInboxSettingsSection.swift`, `ServicesInboxExport.swift` | `InboxExportTests.swift`, `account-deletion*`. BE, IOS |
| S2-15 | Sonnet | Benchmark harness: de-identified fixtures for each type; recorded mode by default; live mode only with B4; cost report (§5) | `supabase/bench/inbox-bench.mjs`, `supabase/bench/fixtures/`, `docs/universal-inbox/BENCHMARK.md` | `inbox-bench.test.mjs` (recorded). BE. Can start after S1-09. |
| S2-16 | Sonnet | Config and deploy scripts as dry runs (flag seeds, secrets checklist, cron and pg_net SQL, staged rollout) | `supabase/scripts/inbox-*.sh`, `supabase/scripts/inbox-flags.sql` | `bash -n` plus a dry run. BE |
| S2-17 | Haiku | Runbooks, the owner checklist and a draft privacy review pack | `docs/universal-inbox/{RUNBOOKS.md,OWNER_CHECKLIST.md,PRIVACY_REVIEW.md}` | Docs only |
| S2-18 | Opus | Final security review and red-team tests. Depends on all of S2. | `SECURITY_REVIEW_P1.md`, `supabase/tests/inbox-redteam.test.mjs` | BE, DENO, IOS |
| S2-19 | Sonnet | Part 1 gate: full regressions plus the evidence in `ACCEPTANCE.md` | `ACCEPTANCE.md`, `PROGRESS.md` | BE, DENO, IOS, AND |

### Stage A: Android port (all Sonnet; testTags match the iOS ids, and strings are pinned to the iOS sources)

| Batch | Goal | Depends on | Proof |
| --- | --- | --- | --- |
| A-01 | Contract client, capture key (Keystore-backed), file outbox and WorkManager upload (`core/data/.../inbox/`) | S1-14 | AND |
| A-02 | Share target: `SEND` and `SEND_MULTIPLE`, images, PDF, text and URL into the outbox; no prompt when smart filing is on (`feature/share`) | A-01 | AND |
| A-03 | State, applier (`AppliedInboxOperationEntity`), review sheet and the `HomeTopBar` icon with its count (`feature/inbox`, `HomeChrome.kt`) | A-01, S1-12 | AND |
| A-04 | Settings: consent, filing, lane, rules, digest, retention and shortcuts | A-03, S2-02, S2-14 | AND |
| A-05 | Port of the Stage 2 behaviour: reconciliation apply, the remaining appliers, checks and notification routing | S2-04, S2-11, S2-13 | AND |

### Running at once (3 or 4 at most)

| Wave | Batches |
| --- | --- |
| W1 | S1-01 (Opus), S1-03, S1-04 |
| W2 | S1-02 (Opus), S1-05 (Opus), S1-10 |
| W3 | S1-06 (Opus), S1-07, S1-09 |
| W4 | S1-08, S1-11, S2-15 |
| W5 | S1-12, then S1-13, then S1-14 |

Stage 2 then runs as the dependencies allow, with the Opus SQL batches (S2-01, S2-03, S2-09, S2-12) ahead of their Sonnet consumers. A-01 to A-03 can run alongside Stage 2.

## 10. Merge order

1. **Stage 1:** merge into `claude/smart-inbox` one batch at a time, in this order: S1-01, S1-03, S1-04, S1-02, S1-05, S1-10, S1-06, S1-07, S1-09, S1-08, S1-11, S1-12, S1-13, S1-14, S1-15.
2. **Stage 2** follows in numeric order; S2-15 may merge as soon as it is green.
3. **Android:** A-01 to A-05 last.
4. **Migrations** land in timestamp order. A merged migration is never edited; a fix goes in a new migration.
5. **Before each merge:** rebase, rerun the batch's proof, add a row to the stage log in `PROGRESS.md` and update the matching `ACCEPTANCE.md` rows.
6. **Gates:** S1-13 and S2-19 run every suite. Nothing is pushed or deployed without the owner (B6).
