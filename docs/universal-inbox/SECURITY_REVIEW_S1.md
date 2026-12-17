# Smart Inbox slice: security review (S1-14)

Batch S1-14 of `PLAN.md` §9, 17 December 2026, worktree `local/inbox-sec` (from `claude/smart-inbox` at `f09d0a20`, the whole Stage 1 slice merged). It reviews the slice adversarially, fixes every critical and high finding with a regression test, and lists the rest for S1-15.

- **Scope:**
  - the migrations `20261218100000` to `100300`;
  - `supabase/functions/{inbox-ingest,inbox-api,inbox-worker}`;
  - `supabase/functions/_shared/{inbox,safe-fetch}`;
  - the iOS `ServicesInbox*`, `UtilitiesInbox*`, `ViewsInbox*` and `ServicesCompanionInbox.swift`, and `ios/ClearlistShare/*`.
- **Method:** the SQL, the worker, the ledger and the payload rules were read line by line. Two independent reviewers covered SSRF, ingest, sniffing and logs (part A) and the iOS client (part B). A proof of concept was run wherever a finding says "executed".
- **Limits:** no production access, no deploy, no secret, no model call and no network. PGlite is the only database (see "Not verifiable here").

## Summary

| Severity | Count | Ids |
| --- | --- | --- |
| Critical | 0 | |
| High | 1 | S1-H1 |
| Medium | 5 | S1-M1 to S1-M5 |
| Low | 15 | S1-L1 to S1-L15 |
| Info | 5 | S1-I1 to S1-I5 |

- **Fixed in this batch:**
  - S1-H1, the only high finding;
  - two findings whose fix was a few lines with a clear test: S1-M1 (ingest memory) and S1-L14 (the reachability test).
- **Fixed in S1-15b (iOS):** S1-M3, S1-M4 and S1-L4 to S1-L9. Their tests are written and compile; they await the simulator.
- **Left for S1-15:** the rest, each with a recommended fix below. S1-15 (backend) fixed S1-M2, S1-M5, S1-L1, S1-L2, S1-L3, S1-L10, S1-L11, S1-L12, S1-L13 and S1-L15 and both known gaps (`386e2bbf`; regression tests in `supabase/tests/inbox-review-fixes.test.mjs`, `4a5e6b5b`); the iOS findings are S1-15b's. No finding needed a database change, so there is no `20261218120000` migration (see "The gate's three risks", 1).
- **The two known gaps:** neither is a security or billing hole; both fail closed. The verdicts and fixes are in their own section.

| Id | Severity | Area | Title | Status |
| --- | --- | --- | --- | --- |
| S1-H1 | High | Worker, safe-fetch | A hostile web page stalls the shared worker for minutes, and other users' jobs are dead-lettered | Fixed, `5c53065c` |
| S1-M1 | Medium | Ingest | Tiny body chunks multiply ingest memory about 500 times | Fixed, final S1-14 commit |
| S1-M2 | Medium | Worker | The worker's door is one shared secret with no limit on concurrent passes | Fixed (S1-15), `386e2bbf`; rotation runbook in ROLLOUT |
| S1-M3 | Medium | iOS | Smart Inbox markers are pruned at every launch, so Undo does nothing after a relaunch | Fixed, S1-15b (iOS: markers under `inbox:<scope>`) |
| S1-M4 | Medium | iOS | A reused `new_ids.trip` is never looked up, so two trips can share one id | Fixed, S1-15b (iOS: the reused id is looked up first) |
| S1-M5 | Medium | Retention | Imports that end without an action are kept indefinitely, and the user can't remove them | Fixed (S1-15), `386e2bbf` (dismiss, deadlines); purge by S2-12; text bodies by S1-15a |
| S1-L1 | Low | Worker, safe-fetch | The worker's first fetch skips `normalizeLink` | Fixed (S1-15), `386e2bbf` |
| S1-L2 | Low | Ingest, API | Every replay kicks the worker; the API's kick throttle is per isolate | Fixed (S1-15), `386e2bbf` |
| S1-L3 | Low | Storage | Originals are stored cacheable for an hour | Fixed (S1-15), `386e2bbf` (headers to check on a dev project, B3) |
| S1-L4 | Low | iOS | A huge receipt `quantity` crashes the app on every foreground | Fixed on iOS, S1-15b (clamp; the server-side bound stays with S1-15) |
| S1-L5 | Low | iOS | Undo trusts the server's `applied_ids` | Fixed, S1-15b (iOS: a local ledger and the payload `new_ids`) |
| S1-L6 | Low | iOS | The device's payload check is looser than contract §8 | Fixed, S1-15b (iOS: strict shape, claim check, shared vectors) |
| S1-L7 | Low | iOS | Account deletion and a forced sign-out leave inbox data and the capture key on the device | Fixed, S1-15b (iOS: sign-out, forced sign-out, deletion) |
| S1-L8 | Low | iOS | The original opens in the default browser | Fixed, S1-15b (iOS: host-pinned, in-app Quick Look) |
| S1-L9 | Low | iOS | The review screen hides fields the user confirms | Fixed, S1-15b (iOS: every written field is shown) |
| S1-L10 | Low | SQL | Concurrent sweeps can deadlock, and a sweep blocks users' submits | Fixed (S1-15), `386e2bbf` (single-flight; staging proves it, B3) |
| S1-L11 | Low | SQL | A device decision between the worker's write and its completion is overwritten | Fixed (S1-15), `386e2bbf` |
| S1-L12 | Low | API | `inbox_import_json` isn't scoped to the caller | Fixed (S1-15), `386e2bbf` |
| S1-L13 | Low | Ingest | A text holding U+0000 gets a retryable 503 forever | Fixed (S1-15), `386e2bbf` |
| S1-L14 | Low | Tests | The "`submitTrusted` has no route" test misses `inbox-worker` and transitive imports | Fixed (test only), `d33a04ad` |
| S1-L15 | Low | Capture key | A stolen capture key can spend its owner's month, and a key lives a year whatever its use | Fixed (S1-15), `386e2bbf` (server side; the Settings "Revoke" row is iOS) |
| S1-I1 to S1-I5 | Info | | See "Information" | |

## High

### S1-H1. A hostile web page stalls the shared worker for minutes, and other users' jobs are dead-lettered

- **Location:** `supabase/functions/_shared/safe-fetch/structured.ts`. Three regexes ran over up to 1 MiB of page text:
  - the JSON-LD pattern, `/<script[^>]*type…[^>]*>([\s\S]*?)<\/script>/gi`;
  - `/<meta\b[^>]*>/gi`, run again for each of the 6 meta keys;
  - `/<title[^>]*>([\s\S]{0,2000}?)<\/title>/i`.
- **Why it's slow:** on `<meta<meta<meta…` (or `<script…`, `<title…`) with no closing `>`, every match attempt scans to the end of the text, so the work grows with the square of the page.
- **Proof (executed):**
  - At 200 KiB, `extractStructured` took 16.7 s on `<meta` repeated, 2.9 s on `<script` and 3.4 s on `<title`. It took 0.26 s at 25 KiB and 4.2 s at 100 KiB.
  - Through the real `fetchStructuredPage` over a stub network, a 150 KiB page returned after 13.5 s. A 100 ms timer never fired: the event loop was blocked.
  - At the 1 MiB cap this extrapolates to about 6 minutes per meta key, six times over.
- **Why it matters:**
  - The fetch and the parse run in `prepare()` (`inbox-worker/pipeline.ts:251`), before any consent or AI check. The 8 s fetch deadline doesn't cover the parse, which is synchronous.
  - An instant pass claims 5 jobs and runs them together (`pipeline.ts:521`). The Edge CPU limit then kills the whole pass, the other users' jobs included.
  - Each claim uses an attempt (`20261218100100_inbox_queue_ledger.sql:642`), and the sweep dead-letters a job at 5 (`:818-822`). So the jobs claimed alongside a hostile one stall 180 s each time and end `failed` ("Couldn't Read") after 5 such passes.
  - Any free account can share such a link, 60 an hour. So can an innocent user who shares a hostile site.
  - Cross-tenant availability and lost imports, at no cost to the attacker: high.
- **Fix:**
  - `structured.ts` now finds tags with `indexOf`. A tag that never closes ends the scan, the first `>` and `</title>` are cached, and the only regexes left run on one tag at a time.
  - Each scan returns exactly what the regex it replaces returned. A one-off run on 20,000 random pages built from tag fragments gave identical results, and the regression test keeps the comparison (4,000 random pages plus the edge cases: upper case, `<metadata>`, a tag inside a tag, an unclosed block before a closed one, a title 2,000 and 2,001 characters long).
- **Test:** `supabase/tests/inbox-security.test.mjs`:
  - six hostile shapes (`<meta`, `<META`, `<script`, `<title`, a JSON-LD tag that never closes, a `</title>` too far away), 256 to 512 KiB each, must be read within 1 s. The fix reads each in under 6 ms. The old code took 2.9 s (JSON-LD), 5.7 s (`<title`) and 9.7 s (`<script`) and failed; `<meta` takes minutes;
  - a 1 MiB page of every shape at once is read within 1 s (4 ms);
  - the comparison with the old regexes.
- **Status:** fixed in `5c53065c`.

## Medium

### S1-M1. Tiny body chunks multiply ingest memory about 500 times

- **Location:** `inbox-ingest/multipart.ts:106`, `:139` and `:147`: each read builds a small array (`concat`), and a sink gets a view (`subarray`) into it. `FileVerifier.write` (`_shared/inbox/submit.ts:103`) and the envelope sink (`inbox-ingest/handler.ts:95`) kept every view, and each view kept its whole parent array alive.
- **Proof (executed, the real `readMultipart` and `FileVerifier`):**

  | Chunk size | File size | Extra memory | Held per file byte |
  | --- | --- | --- | --- |
  | 64 KiB | 2 MB | +5 MB | 2.7 bytes |
  | 16 bytes | 2 MB | +110 MB | 55 bytes |
  | 1 byte | 1 MB | +507 MB | about 500 bytes |

- **Impact:**
  - Any signed-in account can send a file in 1-byte pieces (a slow drip through the gateway). About 0.5 MB of file data then exhausts a 256 MB isolate, and every request running in it fails.
  - The `ingest` flag and the rate limits are only checked after the body has been read.
  - The device outbox retries, so captures are delayed, not lost: medium.
- **Fix:**
  - `FileVerifier` copies each chunk into one buffer of the declared size (the size check runs first, so the buffer never grows), and `take()` hands that buffer over.
  - The envelope sink copies into one buffer of at most 64 KiB.
  - Bytes the server hashed can no longer change afterwards either: a reader that reuses its buffer can't alter what gets stored.
- **Test:** `inbox-security.test.mjs`:
  - a verifier fed 1-byte views of a buffer that is then overwritten still hands over the bytes it hashed; the old code handed over the overwritten ones and failed;
  - the size and type checks still hold at any chunking;
  - a whole capture streamed into `inbox-ingest` one byte at a time is received (202), and the stored original is the one sent.
- **Status:** fixed in the final S1-14 commit.

### S1-M2. The worker's door is one shared secret with no limit on concurrent passes

- **Location:** `inbox-worker/handler.ts`; `_shared/inbox/kick.ts`; `clearlist_inbox_kick` and the Vault secrets (`20261218100100:1250`).
- **What a leaked `INBOX_WORKER_SECRET` can do:**
  - It can start any number of passes of any mode at any time.
  - Each instant pass runs `inbox_sweep()` (up to 4 × 1,000 rows, plus per-owner advisory locks) and claims jobs for up to 110 s.
  - `batch-submit` at any hour claims every pending overnight job (26 h lease) and submits it. That only runs overnight work early, at half price.
  - The cost is database and Edge load, and Edge invocations. Many parallel passes also make more parallel model calls, so the provider answers 429, which uses attempts and can dead-letter users' jobs. Concurrent sweeps can deadlock (S1-L10).
- **What it can't do:**
  - The body is only `{"mode"}`: it names no owner, import, job or payload.
  - The answer is a bare 202: nothing can be read.
  - `submitTrusted` is imported by no function (now tested transitively, S1-L14).
  - Flags, caps, grants and the breaker are database rows it can't reach.
  - Every model call is still checked by the database against the per-task ceiling, the user's month and the global caps. So spend can't exceed what users already submitted.
- **The checks that are sound:**
  - **Comparison:** `safeEqual` hashes both sides with SHA-256 and compares the digests without an early exit (`handler.ts:30`, `:55`).
  - **Order:** a wrong secret is refused before the body is read.
  - **Replay:** a captured request can be replayed (there's no nonce or timestamp). That gives no more than the secret itself, and TLS protects it in transit.
- **Rotation:** the same secret sits in three Edge functions' environments and in Vault (`inbox_worker_secret`), with no runbook yet.
- **Fix (S1-15, with S2-16 and S2-17):**
  1. A single-flight sweep: `IF NOT pg_try_advisory_xact_lock(…'inbox-sweep'…) THEN RETURN …skipped`. This also closes S1-L10.
  2. A pass lease per mode in the database (for example, 2 instant passes and 1 batch pass at a time). A pass that can't take one answers 202 and exits.
  3. Separate secrets for the cron caller and the kick callers. Alternatively, an HMAC over the mode and a timestamp, refused when older than 60 s.
  4. A rotation runbook that changes the three functions' environments and Vault together.
  5. S1-L2.
- PGlite has one connection, so (1) and (2) can't be tested there; staging must exercise them.
- **Status (S1-15):** (1), (2) and (5) fixed, plus a cheap in-isolate reject (2 instant, 1 per batch mode, 60 starts a minute) before any database call; (3) not done (one secret, now bounded); (4) the rotation runbook is in ROLLOUT's "Smart Inbox review follow-ups". The leases are tested sequentially on PGlite.

### S1-M3. Smart Inbox markers are pruned at every launch, so Undo does nothing after a relaunch

- **Location:**
  - `ServicesCompanionInbox.swift:290-296` deletes every `AppliedInboxOperation` of the account scope whose id isn't a pending companion App Group operation.
  - `ContentView.swift:129-132` runs it at each launch and activation.
  - Smart Inbox writes its action and undo markers into the same model and scope (`ServicesInboxApplier.swift:540`, PLAN §0 decision 7), and the deletion syncs to the other devices through CloudKit.
- **Effect:**
  - After any relaunch, `compensate` finds no marker (`ServicesInboxApplier.swift:946`) and returns nil. The server records the undo and the app says "Undone", but no device removes anything.
  - A lost acknowledgement re-applies with no marker, finds the ids already there, and acks `{}`. The saved fingerprints are overwritten with nothing, so the records can never be undone.
  - Undo is the user's remedy for content that came from an untrusted document.
- **Fix:** keep the legacy prune away from Smart Inbox markers. Write them under `accountScope: "inbox:" + scope` (no schema change; the prune compares scopes exactly) and read them the same way, or run the legacy prune once only.
- **Test:** `InboxApplierTests.swift`: apply, run `pruneAppliedMarkers()`, undo, and expect the record removed.

### S1-M4. A reused `new_ids.trip` is never looked up, so two trips can share one id

- **Location:**
  - **Server:** a booking related to an earlier import reuses that import's trip id (`_shared/inbox/policy.ts:135`, `:196`; `match.ts:243`; `inbox_worker_load` `trip_id`). The match is scored on facts the model extracted.
  - **Device:** `InboxTripMatcher.resolve` ignores `payload.tripID`. When no personal trip matches, `makeTrip` sets `trip.id = id` with no lookup (`ServicesInboxApplier.swift:729-733`, `:759`).
- **How it happens:** the first trip was shared meanwhile (shared trips are excluded at `:431`; sharing keeps the id), archived or renamed, or CloudKit hasn't delivered it to this device yet.
- **Effect:** two `ClearList`s with one id. Lookups by id become ambiguous: `TripTree.uniqueLists` hides one; `InboxDestination.resolve` and undo take `.first`. The new plans can land in a trip that can't be seen.
- **Fix:** before `.createNew`, fetch the `ClearList` with that id. If it is a live, personal, in-scope itinerary, use it (`.existing`). Otherwise send the action back to review, or create the trip under a fresh local id.
- **Test:** `InboxApplierTests.swift`: "a reused trip id joins the existing personal trip"; "the reused id of a shared or archived trip never makes a duplicate".

### S1-M5. Imports that end without an action are kept indefinitely, and the user can't remove them

- **Location:**
  - `inbox_complete_job` (`20261218100100:667`) ends imports as `consent_held`, `failed` or `duplicate` without setting `retain_until`. The sweep's `hold_expired` makes `failed` imports the same way.
  - Retention counts from `resolved_at` (PLAN §4: "after an import is filed or dismissed"), which these never reach.
  - The device RPCs act on actions only, so an import without one can't be dismissed.
- **What stays until the account is deleted:**
  - `text_body` (up to 100,000 characters);
  - the sidecar text;
  - the original in `inbox-private`, except for a duplicate, which keeps no copy;
  - the URL.
- **Why it matters:** brief §5 requires retention and deletion, and UK GDPR's storage limitation applies.
- **Fix:**
  - **S1-15:** a client RPC `inbox_dismiss_import(import, version)` for imports in `consent_held`, `failed`, `quota_held` and `duplicate`. It sets them to `dismissed`, stamps `resolved_at`, and refuses an import with live actions.
  - **S2-12:** the purge counts these statuses from `updated_at`. A `consent_held` import also gets a `retain_until`, as a quota hold does.
- **Status:** fixed. `inbox_dismiss_import(p_import)` (no version: a status other than the four is `invalid_state`, so a resumed import can't be dismissed by a stale screen), and a trigger stamps `retain_until` on held, failed and duplicate imports. S2-12's retention pass ends consent holds and purges originals; S1-15a extends it to text and URL bodies.

## Low

- **S1-L1. The worker's first fetch skips `normalizeLink`.**
  - `pipeline.ts:251` passes the stored URL to `fetchStructuredPage`, then to `safeFetch` (`fetch.ts:321`). The contract's `validUrl` accepts `http:`, any port, userinfo, IP literals and one-word or `.internal` names.
  - **Proof (executed):** `http://user:pw@example.com:8080/a b` was fetched as `GET /a%20b` over TLS to port 443.
  - Every resolved address is still checked, and TLS always goes to 443, so there's no exploit. What's lost is the host-name blocklist, and a non-443 link fetches a different resource.
  - **Fix:** run `normalizeLink(url.replace(/^http:/i, "https:"), false)` first; null means `unavailable`.
- **S1-L2. Every replay kicks the worker; the API's kick throttle is per isolate.**
  - `submit.ts:232` kicks whenever the core's `kick` is true, and the core sets it for any replayed import still queued on the instant lane. **Proof (executed):** 1 capture and 50 replays made 51 kicks and 1 import.
  - `inbox-api/handler.ts:54` keeps its 10 s throttle per isolate and clears it for everyone once 1,000 users are tracked.
  - **Fix:** kick only when the core queued a new item or this request stored a missing original. Keep the API throttle in the database (for example, a `last_kick_at` on `inbox_settings`).
- **S1-L3. Originals are stored cacheable for an hour.**
  - `_shared/inbox/storage.ts:48` uploads without `cacheControl`, so storage-js's default, `max-age=3600`, is served with the signed URL. A personal document can then sit in an HTTP cache well past the URL's 60 s, and past its deletion.
  - **Fix:** upload with `cacheControl: "0"` (or `private, no-store`), and check the headers on a dev project.
- **S1-L4. A huge receipt `quantity` crashes the app on every foreground.**
  - `ServicesInboxApplier.swift:818`: `Int(line.quantity?.rounded() ?? 1)` traps at 2^63 or more. The device, `contract.ts` and the SQL `positive` rule all accept up to about 1.8e308.
  - The crash comes after the claim, so the action stays `applying` for that device and is retried on every foreground.
  - Today only the user's own `correct`, a future adapter or a server fault can produce it, because the worker clamps model quantities to 1-999 (`schemas.ts:451`).
  - **Fix:** `Int(exactly:)` with a clamp on the device, and a bound on `quantity` (for example, at most 100,000) in `contract.ts` and in the SQL twin together.
- **S1-L5. Undo trusts the server's `applied_ids`.**
  - `compensate` (`ServicesInboxApplier.swift:949-969`) deletes any `ListItem`, `Receipt`, `Recipe` or `ClearList` whose id is a key in `applied_ids` and whose fingerprint matches. It doesn't check that the key is one of this action's `new_ids`, or that the model type fits the kind.
  - The server already limits the keys to `new_ids` (`inbox_ack_applied`, `20261218100200:770`), so only a server fault or compromise reaches it.
  - **Fix:** intersect with the parsed `new_ids` and restrict the types by kind.
- **S1-L6. The device's payload check is looser than contract §8.**
  - `InboxPayloads` (`ServicesInboxApplier.swift:156-244`) ignores unknown and owner keys.
  - `InboxContractVectorTests.swift` never runs the vectors' `actions` section.
  - The claim's answer isn't checked: the same action id, `state == "applying"`, and `claim_device` equal to this device.
  - No field it ignores is ever written, so the effect is small, but the contract says the device validates too.
  - **Fix:** add the two key checks, use the claim's `kind`, and run the shared action vectors on iOS.
- **S1-L7. Account deletion and a forced sign-out leave inbox data and the capture key on the device.**
  - `InboxOutbox.removeAccountData` (`ServicesInboxOutbox.swift:223`) is never called. `AppGroupService.removeAccountData` clears only the companion queue (`UtilitiesAppGroup.swift:1190-1192`).
  - `InboxStore.forget` runs only from the Settings sign-out.
  - What stays: shared documents in the outbox, `Library/Caches/inbox/<scope>.json` (payloads and previews), pending acknowledgements, and the Keychain capture key.
  - **Fix:** call `InboxOutbox.removeAccountData`, `InboxStore.forget` and `InboxKeychain.delete` in the deletion path and on a forced sign-out.
- **S1-L8. The original opens in the default browser.**
  - `ViewsInboxRow.swift:325-328` hands the signed URL to `openURL`. The bearer URL (valid about a minute) can then go to a third-party browser's history and sync.
  - **Fix:** pin the host to the project's storage host, download to a protected temporary file, and show it with QuickLook.
- **S1-L9. The review screen hides fields the user confirms.**
  - `UtilitiesInboxSheetModel.swift:263-303` doesn't show a new trip's destination and dates, the plans' end times, a recipe's source URL, ingredients, steps and suggestions, or a receipt's lines. Everything shown is plain text, so nothing is hidden behind markup.
  - **Fix:** show them, at least read-only.
- **S1-L10. Concurrent sweeps can deadlock, and a sweep blocks users' submits.**
  - `inbox_sweep` (`20261218100100:804`) resumes holds owner by owner inside one transaction. Through `clearlist_ai_reserve`, it takes each owner's advisory transaction lock and keeps it until the sweep commits.
  - **Deadlock:** two sweeps (cron, plus any worker pass) order the owners by their own snapshot's oldest hold. When a hold expires or resumes in between, they can take the same two locks in opposite orders: deadlock 40P01, and one sweep rolls back.
  - **Blocking:** while a sweep runs, the affected users' `inbox_submit_core` waits on the same locks.
  - Real Postgres only; PGlite can't show it.
  - **Fix:** the single-flight lock of S1-M2 (1). Alternatively, resume each owner in its own call from the worker, not inside the sweep's transaction.
- **S1-L11. A device decision between the worker's write and its completion is overwritten.**
  - `inbox_worker_write` commits the actions; `inbox_complete_job` then sets the import's status, in a separate transaction.
  - A device that decides or acknowledges in between has its `inbox_refresh_import` skipped, because the import is still `processing`. The completion then writes `needs_review` or `ready` over it: a dismissed import stays `needs_review` and is counted as unresolved for good.
  - **Fix:** `inbox_complete_job` derives the status from the live actions when there are any (the `inbox_refresh_import` rule), or the write and the completion become one call.
- **S1-L12. `inbox_import_json` isn't scoped to the caller.**
  - `inbox-api/handler.ts:64` reads any import by id. Only the `<caller>/…` path prefix stops another account's original being signed: for another account's import, the object doesn't exist, so the answer is 404.
  - A path through storage is also slower, a small timing difference, though the ids are random UUIDs.
  - **Fix:** pass the owner to the call and refuse a mismatch before touching storage.
- **S1-L13. A text holding U+0000 gets a retryable 503 forever.**
  - `jsonb` refuses `\u0000` (22P05, checked on PGlite). `rpcRefusal` maps an error without a hint to `unavailable` (503, retryable), so the client retries the capture for a day, then asks the user.
  - Text from pages and models is already cleaned of control characters (checked: a page title holding U+0000 arrives clean).
  - **Fix:** `validateEnvelope` refuses U+0000 in any string (400 `invalid_envelope`), or the client strips it. Update CONTRACT §2 and `API_CONTRACT.md` together.
- **S1-L14. The "`submitTrusted` has no route" test misses `inbox-worker` and transitive imports.**
  - `inbox-ingest.test.mjs:458` read only the files in `inbox-ingest/` and `inbox-api/`. `inbox-worker` is a public URL too, and an import of an import would have passed.
  - Nothing reaches it today.
  - **Fix:** `inbox-security.test.mjs` walks the import graph from every `supabase/functions/*/index.ts` and fails if any of them reaches `_shared/inbox/trusted.ts`. Checked: it fails when `inbox-worker/store.ts` imports `trusted.ts`.
  - **Status:** fixed in `d33a04ad` (a test; no code needed changing).
- **S1-L15. A stolen capture key can spend its owner's month, and a key lives a year whatever its use.**
  - A key is submit-only, so a thief can't read anything. It can still submit 60 items an hour as its owner, using up their tasks (4 on Free, 40 on Pro) and filling their inbox, until the owner revokes it or registers a new key on that device.
  - Keys expire after 365 days, used or not (`20261218100000:271`).
  - Nobody can spend another user's quota without that user's credential: tasks are keyed by import, and imports by owner.
  - **Fix:** an idle expiry (for example, 90 days without use), and the key's `last_used_at` shown in Settings with a "Revoke".

## Information

- **S1-I1. pg_net holds the worker secret while a request is queued.**
  - `clearlist_inbox_kick` puts the bearer secret in a pg_net request; it sits in `net.http_request_queue` until sent.
  - The `net` schema must stay out of PostgREST's exposed schemas (it isn't exposed by default), and no client role may read `vault.decrypted_secrets`. Check both on staging.
- **S1-I2. Error messages repeat client field names.**
  - `contract.ts:157-164` echoes an unknown or owner-like key in `message`, against CONTRACT §7's "never contains user content".
  - The message goes back to the caller only and is never logged.
- **S1-I3. One harmless range is treated as public.** `192.88.99.0/24` (the old 6to4 relay range).
- **S1-I4. This is the first migration to create a policy on `storage.objects`.**
  - `20261218100000:428` creates it.
  - Hosted Supabase allows `CREATE POLICY` there from the migration role as far as the documentation shows. Confirm it on staging (B3) before step A, because a refusal fails the whole file.
- **S1-I5. Per-user caps don't bound many accounts.**
  - Free gives each account 4 tasks. Many accounts give many tasks, and only the global daily and monthly caps (0 until the owner sets them, B6) bound the total.
  - Set the global caps, and keep `ingest` at `beta`, before any wider rollout.

## The gate's three risks

### 1. Only PGlite has run the migrations

PGlite is real Postgres compiled to WebAssembly. Grants, RLS (the tests switch to `anon`, `authenticated` and `service_role` with `SET ROLE`), definer rights and the catalog behave as they do on a server. What it can't do is run two connections. So the definers, grants and RLS were reviewed for their real-Postgres meaning, and the races by reasoning.

**Definer functions.** The four files define 56 functions, and each one was checked mechanically.
- Every client or service entry point is `SECURITY DEFINER` with `SET search_path = ''`.
- Every internal helper and trigger function has EXECUTE revoked from `PUBLIC`, `anon`, `authenticated` and `service_role`. Firing a trigger, and calling from a definer (run as its owner), need no EXECUTE.
- EXECUTE is revoked from `PUBLIC`, the Postgres default, and from `anon` and `authenticated`, Supabase's default privileges. Each function is then granted to exactly one role.
- The catalog tests pin all of this: `inbox-rls`, `inbox-queue` and `inbox-device-rpcs`.
- The only unqualified calls are `pg_catalog` built-ins (`gen_random_uuid`, `now`, `hashtextextended`, the `jsonb_*` functions), which resolve first even with an empty path. pgcrypto is always called as `extensions.*`.

**Owner derivation.**
- **Client RPCs** take the owner only from `auth.uid()`, and refuse a null or deleting account.
- **Service RPCs** take an owner only from callers that have authenticated it:
  - ingest resolves the capture key or the JWT;
  - the worker's owner comes from the job row under its lease;
  - `clearlist_ai_reserve` refuses a task whose `unit_ref` belongs to someone else.
- No service RPC is granted to `anon` or `authenticated`.

**Grants and RLS.**
- **Tables:** every inbox table has RLS on, all grants taken back, and only the select grants of PLAN §2.
- **Sequences:** revoked.
- **Restrictive policy:** "active account" sits on every table.
- **Other exposed surfaces:** pg_graphql and Realtime both follow grants and RLS, so they see nothing more.
- **Membership:** the shared trips the worker reads come only from `list_shares`, which holds accepted members only (rows are inserted on acceptance).

**Storage.**
- The restrictive policy keeps `anon` and `authenticated` out of `inbox-private`, whatever permissive policy is added later. Only the service role writes there, and it bypasses RLS.
- Signed URLs come only from `inbox-api`, for the caller's own prefix (S1-L12), and live 60 s.
- One real-only check remains: S1-I4.

**Snapshots.** Every writer is `VOLATILE`. Under READ COMMITTED, each statement after the per-user advisory lock therefore gets a fresh snapshot, so the reservation check sees the previous holder's commit. A `STABLE` writer would reuse its snapshot and miss it. A new test pins it: every function that takes an advisory transaction lock is `VOLATILE`.

**Leases and the ledger.**
- **Claims:** `inbox_claim_jobs` picks and leases in one statement, with `FOR UPDATE SKIP LOCKED`, so concurrent workers never share a job.
- **Fencing:** every completion, failure, deferral, write and carry is fenced by the lease token under a row lock, so a late worker is refused.
- **Lock order:** the worker locks job, then task, then import, then action; the device locks import, then action. There is no cycle.
- **Reservations:** they serialize on one advisory lock per user. Model calls serialize on one global lock, so concurrent calls can't pass a cap together. The unique `(feature, unit_ref)` stops a replay charging twice.
- **Two real-only hazards:** S1-L10 and S1-L11, both low.

**No migration.** No database finding was high or critical, so S1-14 adds no `20261218120000_inbox_security_s1.sql` and no ROLLOUT line. The fixes for S1-M2 (1) and (2), S1-M5, S1-L10, S1-L11 and S1-L12 are SQL for S1-15. They go in a new migration (`20261218120000` is still free) with its step A line, and are tested on staging for the concurrent parts.

### 2. The public worker URL and its shared secret

See S1-M2. In short, a leaked secret gives availability and cost leverage only. It gives no data, no owner and no spend beyond the caps.
- The comparison is constant-time, and the secret is checked before the body is read.
- `submitTrusted` (which takes any owner id) is reachable from no route. The new test walks every entry point's imports to prove it (S1-L14).
- What's missing is a limit on concurrent passes and a rotation runbook.

### 3. Untrusted model and page content becomes device writes

**The SQL twin against `contract.ts`.** `inbox_action_payload_error` and `validateActionPayload` were compared rule by rule.

| Rule | `contract.ts` | SQL | Same? |
| --- | --- | --- | --- |
| Kinds | the four Actions v1 kinds | the same; later kinds can't be approved | yes |
| Keys | closed at every level | the same key lists | yes |
| Owner keys | 12 names, any case, `_` and `-` ignored, depth 0 to 8 | the same names and depth | yes |
| `new_ids` | one distinct UUID per plan or line; `new_trip` and `trip` together | the same | yes |
| Text lengths | counted in code points (`chars`) | `char_length` | yes |
| Days | `validCalendarDay` | the same proleptic calendar, year 0 a leap year | yes |
| Timestamps | regex plus `Date.parse` | regex plus V8's ranges | yes |
| Numbers | JavaScript doubles | compared exactly | SQL is stricter (exact; a value that would round into range is refused) |
| URLs | WHATWG | a strict subset (ASCII host, no userinfo or IPv6 literal, no space or control character) | SQL is stricter |
| Lone surrogates, U+0000 | accepted | refused by `jsonb` itself | SQL is stricter |

- The only differences make SQL stricter, which is safe: a payload the server approves always passes the device's own check.
- A new differential test feeds thousands of mutated payloads to both and requires "SQL accepts" to imply "`contract.ts` accepts".
- S1-L4 found one bound both sides lack: `quantity`.

**Injection defences.**
- **Prompts:**
  - the system prompts are constants;
  - the content goes in its own document block, labelled untrusted;
  - lines that read as instructions are flagged, never count as evidence and send the import to review;
  - no tools are offered;
  - only validated values are interpolated into the fixed instruction.
- **Replies:** every model reply is parsed against a closed schema, and every value must be quoted from the content (`schemas.ts`). Text is cleaned of control, bidi and zero-width characters, and links, e-mail addresses, phone and card numbers are refused (`incoming`). A tool call, a cut-off or a refusal is never read as a draft.
- **Deterministic path:** a hostile page's JSON-LD and meta values go through the same validators. Checked: a title holding U+0000 and U+0007 arrives as "Cafe menu".
- **Policy:** nothing auto-files in Part 1. That needs the user's opt-in, the `auto_file` flag and the benchmark threshold (`thresholdMet`, off until S2-15 is approved). So every action an injected document produces waits for a person.
- **Ids:** they come from the server (`allocateIds`), never from the model. The one exception is the reused trip id of S1-M4, which is the user's own earlier id.
- **SQL trigger:** an action can't become `approved`, `applying` or `applied` with a payload that fails the SQL twin, whoever writes it.

**The iOS applier validates again before writing.**
- It parses the claim's payload again (not a stored copy) and checks kinds, counts, lengths, days, currency, integer ranges and URLs (http or https with a host; item links https only). Shared trips and lists are never written without review. An existing id is never overwritten.
- Model text is shown only as plain `Text`: no Markdown, HTML or web view.
- Gaps: S1-L4, S1-L5, S1-L6, S1-M3 and S1-M4.

## The two known gaps

### Gap 1: a `consent_held` import has no way back

- **Verdict:** not a security or billing problem. It fails closed:
  - no model sees the content;
  - the task is released `not_charged`;
  - nothing leaves the server.
- **Two real problems:**
  - the held content is kept with no expiry, and the user can't remove it (S1-M5);
  - the badge counts it forever.
- **Status (S1-15):** fixed as recommended, with lazy reservation: the RPC queues each held import with a job and no task, and the worker reserves only if the item needs the model. Tested in `inbox-review-fixes` and end to end in `inbox-e2e`.
- **Recommended fix (S1-15):**
  - **The RPC:** `inbox_resume_consent_held()`, a client RPC that pins `auth.uid()` and requires `inbox_consent_ok`. For each of the caller's `consent_held` imports it reserves through `clearlist_ai_reserve` and queues a job, or holds the import as `quota_held` when the month is used.
    - `clearlist_ai_reserve` reserves the released task again in place (`unit_ref` = the import id), so this can never make a second charge.
    - It is not one more way to spend: the same caps apply.
  - **The app:** calls it only when the user chooses "Organise the N held items" on the consent screen. A share made before consent is then processed only by an explicit choice, not as a side effect of consenting.
  - **Retention:** give `consent_held` a `retain_until` (as `quota_held` has) and the dismiss RPC of S1-M5.

### Gap 2: every capture reserves an AI task at submit

- **Verdict:** not a security problem and not a billing leak:
  - it can't overcharge (a deterministic result releases its task `not_charged`);
  - it can't double-charge (`unit_ref` is unique);
  - it can't spend another user's quota.
- **It errs the other way: too strict.** Once a Free user has 4 settled tasks in the month, a link or a JSON-LD booking is `quota_held` for up to 45 days and then fails, although it needs no model. Brief §4 says "Deterministic operations need no AI call". (Within a month that still has room, a capture of more items than the free tasks waits only about a minute: the deterministic items release their tasks, and the sweep resumes the rest.)
- **Status (S1-15):** implemented as designed (`inbox_reserve_for_job`; the Meter reserves before its first request to the model, a count included). The tests that assumed reservation at submit were moved, keeping their assertions (see the S1-15 commit). The e2e "Free after 4" case now files a JSON-LD recipe and a plain link and holds the receipt.
- **Recommended design (S1-15 implements it):**
  1. **Submit:** queue every new, non-duplicate import with a job and no task (`inbox_jobs.task_id` null). Keep the lane the user chose.
  2. **Worker:** run the deterministic route first. Only when it needs the model, call a new service RPC, `inbox_reserve_for_job(job, token)`, before the first `clearlist_ai_call_begin`. It is fenced by the lease and runs under the same per-user advisory lock, the same caps and the same lane fallback. If the fallback changes the lane, the job is moved to it.
  3. **Holds:** a refusal ends the job with the import `quota_held` (`quota_exhausted` or `spend_cap`), and the existing sweep resumes it.
  4. **The guarantee:** `clearlist_ai_call_begin` keeps refusing `task_not_reserved`, so no model call can ever start without a reservation. A reservation still holds the lane's whole ceiling before the first call, so the monthly spend-cap proof is unchanged.
  5. **The overnight lane:** it reserves at `batch-submit`, before `beginBatch`. A file without text needs the reservation before its classify call.
- **Tests to move:**
  - the `inbox-ledger` and `inbox-caps` cases that expect a reservation at submit;
  - `inbox-e2e`'s "Free after 4" case, which should then show a fifth deterministic link filed and a fifth receipt held.

## Checked and sound

- **SSRF:**
  - **Rebinding:** the address that was checked is the one connected to (`connect(ip)`, then TLS on the host name), so DNS is never resolved twice.
  - **Redirects:** every hop is normalised again and resolved again. At most 3 hops for the worker (5 for link-preview), https only, port 443, and no userinfo or IP literal of any form.
  - **Address ranges:** all private and reserved IPv4 and IPv6 ranges are refused, mapped, NAT64, 6to4 and Teredo forms included, and octal, hex and decimal IPv4 too (47 cases). Only `2000::/3` is allowed.
  - **Requests:** no cookies or auth headers are sent.
  - **Responses:** the head is limited; duplicate length and encoding headers are refused; only 200 is accepted; wire and decompressed bytes are both capped.
- **Ingest:**
  - **Credentials** are checked before the body is read. Unknown, revoked, expired and deleting-account keys get the same 401, and a format error raises nothing. The secret has 256 bits, and its hash is compared.
  - **Parts:** the envelope comes first; duplicate, extra and missing parts are refused; streamed and declared sizes are both enforced.
  - **Hashes:** the SHA-256 is checked, and the server's own hash is stored.
  - **Types:** the sniffed type is what's stored; SVG and HTML are never accepted.
  - **Object paths** are generated from UUIDs.
  - **Owner fields** are refused at any depth.
  - **The route** is fixed to `"public"`, so `test_synthetic` and `email` get 403.
- **inbox-api:** JWT only, a 1 KiB body, 60 s signed URLs never logged, and `no-store` answers.
- **Logs:** every `console.*` call in ingest, API, worker, batch, store, kick, submit and link-preview writes only statuses, codes, counts, a SQLSTATE or `err.name`. The S1-13 sentinel test scans a whole capture-to-undo run, and `inbox_events.detail` holds ids, codes and counts.
- **Ledger:**
  - a model call needs a reserved task and the database's go-ahead (the `ai` flag, consent, the breaker, the task ceiling and the global caps);
  - a timeout keeps its maximum;
  - a released task's spend still counts against the month;
  - failed tasks are limited to 20 a day;
  - dedupe and tasks are per owner;
  - settling needs a recorded call.
- **iOS:**
  - **Keychain:** `AfterFirstUnlockThisDeviceOnly`, not synchronisable, App Group access group, never logged or copied.
  - **The extension** uses only the capture key (in a header, never in the body file).
  - **The outbox:** file protection `completeUntilFirstUserAuthentication`, mode 0600, UUID paths, file names cleaned before they go in a header.
  - **Transport:** no ATS exceptions.
  - **Logging:** no `print`, `os_log` or `Logger` in scope.

## Not verifiable here

These need staging or a device (B3, B6):
- real concurrent claims, sweeps and reservations;
- the storage policy on a hosted project (S1-I4);
- the cache headers served with a signed URL (S1-L3);
- pg_cron and pg_net with Vault;
- the gateway's chunking of a slow upload (S1-M1);
- Edge CPU and memory limits.
