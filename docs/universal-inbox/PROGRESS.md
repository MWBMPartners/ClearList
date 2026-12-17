# Smart Inbox Part 1: progress

The persistent state for the run. Resume from here after a context reset: read `PLAN.md` §9 and §10, then the last row of the stage log.

## Baseline (17 December 2026; taken from `HANDOFF.md`, not rerun)

The branch `claude/smart-inbox` starts at `25360cbf`. `3b301cd7` then adds the brief and the audit.

| Area | Status | Source |
| --- | --- | --- |
| Android | `./gradlew check` fully green with Temurin 21, zero failures. `tools/test_port_map.py --check` finds 0 gaps across 1,952 iOS tests. | `HANDOFF.md:23` |
| Backend | 784/784 tests pass; `deno check` clean. | `HANDOFF.md:24` |
| Website | Tests and build pass. | `HANDOFF.md:24` |
| iOS build | Test build, Release build and Watch build succeed at the final head. | `HANDOFF.md:25` |
| iOS simulator tests | Blocked: Xcode 27.3 needs CoreSimulator 1215.3 and an admin password (`BLOCKERS.md` B1). The last full gate, before the final test-only fixes, passed all 1,952 unit tests on iOS 26.5 and 27.2. | `HANDOFF.md:7-11`, `:25` |

## Stage log

One row per merged batch. "Proof" is the exact command from `PLAN.md` §9; "Result" gives counts, for example "BE 812/812".

| Date | Batch | Model | Commit | Proof run | Result | Notes and blockers |
| --- | --- | --- | --- | --- | --- | --- |
| 2026-12-17 | S1-03 | Sonnet | `ff913ded` (merge `c1a911a8`) | BE, DENO | BE 890/890 (106 inbox); deno clean | `email` and `test_synthetic` refused on the public route (403 `channel_disabled`), accepted on the trusted route |
| 2026-12-17 | S1-04 | Sonnet | `694c0ec3` | IOS | build-for-testing and Release OK, ClearlistShare included | 2 warnings: main-actor `AppGroup.identifier` used as a default argument (S1-10 fixes) |
| 2026-12-17 | S1-01 | Opus | `154b4361` (merge `409bdc81`) | BE | BE 911/911 on the merged branch (21 inbox-core) | Deviations from PLAN §2 are listed in the S1-01 commit. S1-02 and S1-06 must add their files to ROLLOUT's step A list (rollout-order test) |
| 2026-12-17 | S1-10 | Sonnet | `a3c70a2c` (merge `e97ee243`) | IOS | build-for-testing and Release OK, ClearlistShare included; the S1-04 warnings are cleared | Adds `ServicesInboxShareCapture.swift` and an outbox `channel` field. With smart filing off, an image-only share shows "Smart Filing Is Off". The success body is now pinned in CONTRACT §7 |
| 2026-12-17 | S1-05 | Opus | `ef6b3cde` (merge `673873d3`) | BE, DENO | BE 973/973 on the merged branch (62 new); deno clean | Prices in `cost.ts` come from the claude-api skill (Sonnet 5.5 $2/$10, batch $1/$5); S2-15 confirms them live. Sonnet for every role, no escalation (D5). A file without text is classified and extracted in one call. FOLLOW-UP: trip-ai's `outgoing()` leaves a UUID's first 8 characters unblanked (live in production; the fix needs a trip-ai redeploy, so ask the owner) |
| 2026-12-17 | S1-09 | Sonnet | `c7371a94`, `724832ea` (merge `9a265cb0`) | BE, DENO | BE 1042/1042 on the merged branch (69 new); deno clean; vector copies identical | Actions: `trip.add_plans` (date-only plans use `start_date`/`end_date`, never an invented time), `receipt.create`, `recipe.create` (suggestions `not_on_list`), `list.add_link`. Typed drafts: `budget.expense` (`domain:budget`), `place.save` (`domain:places`). `link-preview` now uses `_shared/safe-fetch`. iOS still has to read `recipe-jsonld-vectors.json` (S1-11) |
| 2026-12-17 | S2-15 | Sonnet | `509afdf8` | BE | BE 1049/1049; recorded bench produces `BENCHMARK.md` | SIMULATED, Sonnet only: typical month 31p, worst 62p (62.5p at the ceilings) against 70p. FINDINGS: (1) an amended booking auto-files as a new plan: S1-08 must hold a booking whose reference matches an earlier import for review until S2-03; (2) a restaurant receipt with a service charge fails the totals check, so it goes to review (S2-10 must allow service, tip and discount lines); (3) 4 fixtures needed a second classifier call (cost; S2-09 to look at one-pass classify and extract) |
| 2026-12-17 | S1-06 | Opus | `65afd85d`, `bd5bbf97` | BE | BE 1063/1063 (14 new); mutation checks fail as expected | Restarted from an interrupted draft. Undo is recorded on the action row (`undo_id`, `undone_at`). `unresolved` includes `consent_held` (S1-11 aligns iOS). SQL URL and number checks are a strict subset of `contract.ts` (CONTRACT §11.7). A trigger refuses approving a kind with no SQL schema |
| 2026-12-17 | S1-02 | Opus | `a2d5cb7c`, `2d7520bc`, `e58c6068` | BE | BE 1096/1096 on the merged branch (33 new); ROLLOUT, API_CONTRACT and fixture conflicts with S1-06 resolved by keeping both | Restarted from an interrupted draft. Holds are `quota_held` with `last_error` `quota_exhausted` or `spend_cap`, kept 45 days. Spend caps are in `clearlist_plan_tiers` (Pro 70p, Free 12p), with a CHECK that the worst month fits. Per-call `clearlist_ai_call_begin`/`_end`. The overnight lane falls back to instant. Real multi-connection concurrency isn't tested (PGlite) |
| 2026-12-17 | S1-07 | Sonnet | `d6ac4c46`, `61f777f3` | BE, DENO | BE 1121/1121 (25 new); deno clean | `kickInstantWorker()` is a stub in `_shared/inbox/kick.ts` (S1-08 fills it in). Storage failure after submit: 503 plus an `import.upload_failed` event; the client's retry is a 200 replay that uploads only missing objects; the worker defers on a missing object. Signed URL lives 60 s |
| 2026-12-17 | S1-11 | Sonnet | `f5bcf4a1` | IOS | build-for-testing and Release OK | `InboxStore.shared` (@Observable). `consentHeld` added to `InboxStatus`. Recipe vectors copied. NOT WIRED yet (S1-12 wires start, foreground and sign-out). Confirm: unmatched links go to a new "Saved Links" list; plans with no trip go to a private "Imported plans" trip |
| 2026-12-17 | S1-12 | Sonnet | `28b25b22` | IOS | build-for-testing and Release OK; `check.sh` syntax OK | Toolbar `inbox-button` and `inbox-badge` (hidden unless smart filing is on or rows exist); sheet groups Questions, Needs You, On Its Way and Organised; Settings section; launch, foreground and sign-out wiring. FIXED an S1-11 bug: a "which trip" answer was never used (`InboxTripChoices`); Android A-03 needs the same. Copy marked OWNER REVIEW in `ViewsInboxSettingsSection.swift` and `UtilitiesInboxSheetModel.swift` |
| 2026-12-17 | S1-08 | Sonnet | `56f07751`…`e2bed82a` | BE, DENO | BE 1169/1169 (48 new); deno clean | New migration `20261218100300_inbox_worker` (worker RPCs, `inbox_jobs.carry`). pg_cron to pg_net kick (needs pg_net and Vault `inbox_worker_url`/`inbox_worker_secret`, B6); `kickInstantWorker` POSTs with `INBOX_WORKER_SECRET`. The model is simulated unless `INBOX_MODEL_MODE=live` plus the key. Amendment guard tested. A timeout keeps its maximum held, so the retry goes to review. GAP: typed drafts (`budget.expense`, `place.save`) aren't stored (S2-10 must store them) |
| 2026-12-17 | S1-13 | Sonnet | see the Slice gate section | BE, DENO, IOS, AND, website | BE 1184/1184 (15 new); deno clean; iOS build-for-testing and Release OK; Android check green; port map `--check` OK; website 58/58 and build OK | Adds `inbox-e2e`, `inbox-channel-contract`, `inbox-gate-harness`. Android parity gates needed bookkeeping for the iOS inbox (see below). Rewrote every `ACCEPTANCE.md` status |
| 2026-12-17 | S2-01 | Opus | `73e8869b`, `62df585e`, `68f1e15c` | BE, DENO | BE 1200/1200 on the merged branch (16 new); 7 deliberate breakages each caught | Migration `20261218110000_inbox_rules`. Suggested after 3 consistent choices; acts alone at 5, and only with auto-file plus the operator flag on; a contrary choice pauses; 180-day expiry; daily sweep. Evidence comes from an AFTER UPDATE trigger, owner session only. Adds `inbox_rule_from_action` for explicit "always do this" rules. CONTRACT §14 (renumbered from §13 at merge) |
| 2026-12-17 | S2-03 | Opus | `d8f5bc86`…`30d8f3ab` | BE, DENO | BE 1249/1249 on the merged branch (49 new); vectors identical | Migration `20261218110100_inbox_reconcile`; kinds `trip.update_plans`, `trip.cancel_plans` and `receipt.refund` (a CHECK blocks auto-filing cancellations and refunds); keyed-hash references; `inbox_entity_history`. NOT WIRED into the worker yet: call `reconcile()` before `routeImport`/`routeOvernight` (CONTRACT §15, renumbered at merge; Android §11.3). iOS apply is S2-04. `BENCHMARK.md` regenerated |
| 2026-12-17 | S1-14 | Opus | `d9b129e8`, `5c53065c`, `d33a04ad` and the final fix commit | BE, DENO (iOS untouched) | BE 1198/1198 (14 new in `inbox-security`); deno clean | `SECURITY_REVIEW_S1.md`: 0 critical, 1 high, 5 medium, 15 low, 5 info. FIXED: S1-H1 (a hostile page's HTML made the worker's regexes quadratic, stalling passes and dead-lettering other users' jobs), S1-M1 (ingest memory with tiny chunks), S1-L14 (the `submitTrusted` route test is now transitive). No database fix was needed, so no `20261218120000` migration. S1-15: the other mediums (the worker secret's blast radius, iOS undo markers pruned at launch, trip id reuse, retention of action-less imports) and the lows. Gaps: neither is a security or billing hole (both fail closed); the fixes are recommended in the review |
| 2026-12-17 | S2-02 | Sonnet | `9ad88703` (merge `a5dfbf28`) | BE, DENO, IOS | BE 1260/1260 merged (11 new); iOS bft and Release OK | Rules in `policy.ts` and the worker (a rule never lifts a hard gate); `ViewsInboxRulesView`; "Always Do This". The pipeline accepts `source.source_url` as well as the contract's `source.url` (S1-15b to drop it) |
| 2026-12-17 | S2-04 | Sonnet | `0e1c5ec6` (merge `1a9141fe`) | IOS, BE | BE 1289/1289 and iOS bft on the merged tree (ViewsInboxRow conflict with S2-02 resolved) | A cancel uses `crossedOutAt` and never deletes; guarded updates; refund line; shared guard cases `inbox-reconcile-guard-cases.json` (TS and Swift) |
| 2026-12-17 | S1-15b | Sonnet | `2c906eae` | IOS | bft and Release OK | Fixed S1-M3, S1-M4, S1-L4–L9 (iOS). Markers live under `inbox:<scope>`; `forget` clears the outbox, cache and key on sign-out and deletion; originals open in-app. LEFT: server-side receipt `quantity` bound in `contract.ts` and SQL (S1-L4, server half) goes to S2-10 |
| 2026-12-17 | S2-12 | Opus | `d8cbc409` (merge `f9972dda`) | BE | BE 1325/1325 merged (22 new) | Migration `110200_inbox_ops`. Dashboard and operator functions (service only); `pause:<domain>` flags plus an auto-file gate trigger; hourly retention purge that queues objects in `inbox_storage_purge`; `inbox_export` and inbox-api `op:export`; notification preferences and candidates. CONTRACT §16, Android §11.4. FOLLOW-UPS (to S1-15a): `decide()` honours `pause:<domain>`; wire `drainStoragePurge` into the worker; text and URL bodies follow retention |
| 2026-12-17 | S2-09 | Opus | `87423724`…`834968f5` (merge `67ee7425`) | BE, DENO | BE 1359/1359 merged (34 new); vectors identical | Migration `110300_inbox_domains`. Kinds `expense.create`, `bill.draft_split` and `list.add_items` (always review); `inbox_typed_drafts` plus `inbox_worker_write_drafts`. `PARSERS.md` (ICS and JSON-LD). One-pass classification costs 19% less instant and 41% less overnight on the affected fixtures; service charges now add up. CONTRACT §17 (renumbered at merge), Android §11.5. FOR S2-10: call the drafts writer, fix the `booking.ts` UTC-offset bug, bound the receipt quantity on the server, add drafts to the export. FOR S2-11: the iOS validator must learn the 3 new kinds, or the S1-15b vector test fails |
| 2026-12-17 | S2-06 | Sonnet | `5ad237f6` (merge `ef6cacb3`) | IOS | bft and Release OK | `SaveToClearListIntent` (files, texts and links; no app launch; "Saved on device."), `CaptureWithClearListIntent` (a STUB key `clearlist.inbox.captureRequest` for S2-07), 10th App Shortcut, channel `ios_shortcut`. No ControlWidget (would need pbxproj); no on-screen support claimed |
| 2026-12-18 | S1-15a | Opus | `386e2bbf`, `4a5e6b5b` and the final S1-15 commit (merge of `claude/smart-inbox` `9f072fe9`) | BE, DENO | BE 1382/1382 on the merged tree (21 new in inbox-review-fixes, 2 in inbox-e2e); deno clean | Migration `120000_inbox_s1_fixes`. LAZY RESERVATION: a capture reserves nothing; the worker reserves (`inbox_reserve_for_job`) just before its first model request, so JSON-LD and links never use a task and are never `quota_held`. Consent resume and import dismiss RPCs; bounded worker passes; reconcile wired into the worker (guard kept as fallback); lows L1, L2, L3, L10-L13, L15. After S2-12: `pause:<domain>` in `decide` and the worker, the purge drained by instant passes, text and URL bodies follow `retention_days`. Expected values moved with lazy reservation are listed in `386e2bbf`'s message. NOT DONE: separate cron and kick secrets (S1-M2 (3)) |
| 2026-12-17 | S2-10 | Sonnet | `5e32db43`…`8201d90b` (merge `f6544a18`) | BE, DENO | BE 1389/1389 | Adapters: restaurant receipt (expense plus split), shopping list, invoice, places, event JSON-LD (`not_booked`), ICS (`_shared/ics.ts`, 30 shared vectors), schema.org Order; `ALL_ADAPTERS`. Typed drafts written through `inbox_worker_write_drafts`; migration `110400` (export includes drafts, quantity 1..999). Booking keeps the printed UTC offset. OPEN: an ICS cancellation isn't wired to reconcile |
| 2026-12-17 | S2-05 | Sonnet | `1f7f4d88`…`9bf60f8f` (merge `7e903856`) | BE, DENO, IOS | BE 1447/1447; iOS bft and Release OK | Checks: overlap (15 min or more), arrival gap (22:00 or later, or a night with no stay), missing segment, duplicate receipt (45 days, 3.00 or more), receipt totals (0.50 or 2%), recipe suggestions (never pantry). Urgent means today to +2 days. `proactiveForOwner` for S2-13. iOS "Heads Up" group. CONTRACT §18 |
| 2026-12-17 | S2-07 | Sonnet | `5ff56376` (merge `097f2b45`) | IOS | bft and Release OK on the merged tree (ViewsInboxSheet conflict with S2-05 resolved) | Inbox sheet "Add": Files, Photos, Scan (VisionKit, 10 pages); camera intent key consumed; Vision and PDFKit text sidecar (≤40 KB encoded); channel `ios_app`. OPEN: a scanned PDF with no text layer gets no OCR |
| 2026-12-17 | S1-15a | Opus | `386e2bbf`…`cd966762`, merge with S2-10 `b4dc3565` (merge `14ec6ba0`) | BE, DENO | BE 1412/1412 on the merged branch | Fixed S1-M2 (except separate cron and kick secrets), M5, L1, L2, L3, L10, L11, L12, L13, L15; consent resume; LAZY reservation (`inbox_reserve_for_job` before the first model call); `reconcile()` in the worker (S1-08 guard as fallback); `pause:<domain>`; storage purge drained each pass; text and URL bodies follow retention (`body_purged_at`). Migration `120000_inbox_s1_fixes`. OPEN: the rules SQL reads `source->>'url'` but imports store `source_url`; `inbox_requeue_dead` reserves eagerly |
| 2026-12-17 | S2-16 | Sonnet | `a5b6f461` (merge `aa0987d9`) | BE | BE 1463/1463 on its branch (16 new) | `supabase/scripts/inbox-{preflight,deploy}.sh`, `inbox-{flags,cron}.sql`, `inbox-rollout.md`. Dry run by default; `--apply` needs the ref, a clean tree, the branch, a linked match and the ref typed at a tty; the drop file is never staged. Six rollout stages, auto-file last |
| 2026-12-17 | A-01 | Sonnet | `0ee1c98f` (merge `c71244b0`) | AND | `./gradlew check` green; port map --check OK (real gaps 165 to 126) | Android `InboxOutbox`, `InboxCaptureKeyStore` (Keystore), `InboxUploader` and WorkManager scheduler, `InboxSmartFiling` (off); channel `android_share`; shared vectors read from `supabase/tests`. Parity lists updated for new iOS keys and intents (not loosened). NOT YET: capture-key registration and the device RPCs (A-03) |
| 2026-12-18 | A-02 | Sonnet | `6a54160d` | AND | `./gradlew check` green; port map OK (gaps 134 to 127) | `ShareActivity` takes images and multiple items, smart filing saves with no prompt; `InboxApi` (state, decide, claim, ack, undo, register, revoke); `InboxAccountLifecycle`. Icons `folder` and `doc.viewfinder` drawn (count 280, golden re-recorded and checked). iOS test `theActivationRuleLeavesPhotosAndFileLinksAlone` is now stale (IOS_RECOMMENDED_CHANGES 1.51), so the loose-ends batch must update it |

## iOS tests awaiting the simulator (B1)

| Batch | Test file and class | Written in commit | Run result |
| --- | --- | --- | --- |
| S1-04 | `ios/ClearlistTests/InboxOutboxTests.swift` (11 tests) | `694c0ec3` | not run (B1) |
| S1-10 | `InboxUploaderTests.swift`, `InboxContractVectorTests.swift` | `a3c70a2c` | not run (B1) |
| S1-11 | `InboxApplierTests`, `InboxStoreTests`, `InboxRecipeParityTests`, plus registration and wire tests | `f5bcf4a1` | not run (B1) |
| S1-12 | `InboxSheetModelTests` (18), `InboxUITests` (5, in `check.sh`) | `28b25b22` | not run (B1) |
| S2-02 | `InboxRulesTests` (14), `InboxUITests.testAlwaysDoThisOnAConfirmedItemMakesARule` | `9ad88703` | not run (B1) |
| S2-04 | `InboxReconcileApplyTests` (12) | `0e1c5ec6` | not run (B1) |
| S1-15b | `InboxReviewFixTests`, the forget test in `InboxStoreTests`, the 55-vector test in `InboxContractVectorTests`, `InboxOriginalTests` | `2c906eae` | not run (B1) |
| S2-06 | `SaveToClearListIntentTests` | `5ad237f6` | not run (B1) |
| S2-05 | `InboxChecksTests` | `b8814fcc` | not run (B1) |
| S2-07 | `InboxOCRTests` (8) | `5ff56376` | not run (B1) |

## Device checks awaiting the owner (B2)

| Check | Batch | Result | Date |
| --- | --- | --- | --- |
| The real share sheet and its activation rule; a background upload from the extension; relaunch through `handleEventsForBackgroundURLSession`; a send from a locked device; the extension's memory and time limits | S1-10 | not run (B2) | |

## Domain dependencies reported (brief §3: typed draft behind a flag)

| Domain | Missing module | Flag | Batch |
| --- | --- | --- | --- |
| Grocery receipt to budget | Personal budget | `domain:budget` | S1-09 |
| Restaurants and attractions | Saved places | `domain:places` | S2-10 |
| Invoices | Bill or reminder object | `domain:invoices` | S2-10 |

## Slice gate (S1-13)

Run on `local/inbox-gate` (from `claude/smart-inbox` at `f0abf1d5`, every Stage 1 batch except the S1-14 review merged), 17 December 2026. No production access, no deploy, no secrets, no real model call, no simulator touched.

| Proof | Command | Result |
| --- | --- | --- |
| BE | `npm ci --prefix supabase/tests --ignore-scripts && node --test --test-concurrency=1 supabase/tests/*.test.mjs` | **1184 pass, 0 fail, 0 skipped** (1169 before this batch, plus 15: 11 in `inbox-e2e`, 4 in `inbox-channel-contract`) |
| DENO | `deno check --frozen --config supabase/functions/deno.json supabase/functions/*/index.ts` | **14 entry points checked, exit 0** |
| IOS build-for-testing | `xcodebuild … -scheme Clearlist -destination 'generic/platform=iOS Simulator' build-for-testing CODE_SIGNING_ALLOWED=NO`, under the lock | **TEST BUILD SUCCEEDED** (nothing is run: B1) |
| IOS Release | `xcodebuild … -configuration Release -destination 'generic/platform=iOS' build CODE_SIGNING_ALLOWED=NO`, under the lock | **BUILD SUCCEEDED** |
| AND | `./gradlew check --continue --console=plain` (JDK 21), under the lock | **BUILD SUCCESSFUL**; 8,277 test cases in the result files, 0 failures, 0 errors, 0 skipped. It first FAILED, see "Found and fixed" |
| AND port map | `python3 tools/test_port_map.py --check` | **exit 0**; 2,085 iOS cases: 1,528 ported by name, 26 by a normalised name, 260 renamed, 169 n/a, **102 real gaps** (all Smart Inbox, listed below) |
| Website | `npm test --prefix web && npm run build --prefix web` | **58/58 tests pass** (6 files); build OK |

The simulator is still unusable (B1: CoreSimulator 1174.21 against the 1215.3 that Xcode needs), so no iOS test was run. `ACCEPTANCE.md` rows that need an iOS run or a device stay `blocked`.

### What the new tests prove

- `supabase/tests/inbox-e2e.test.mjs` runs the whole slice on PGlite with the recorded replies and no network: a `test_synthetic` capture through `submitTrusted`, then the `inbox-worker` handler, `inbox_state`, then a simulated device that decides, claims, acknowledges and undoes. Cases: a JSON-LD booking (no model call, no ledger row, released uncharged); a receipt (one call, one charge, the charge stays after undo); a recipe (suggestions `not_on_list`); a link (bare `list.add_link`); an ambiguous trip (one `which_trip` question, two options, a new trip allowed); Free after 4 (the 5th is `quota_held`, four model calls only); a consent hold (`consent_held`, no model, no charge); a duplicate resubmit (a replay is 200 with one reservation; a second copy is `duplicate` at submit; charged once); an amendment-like booking (held for review with every gate open); ledger totals (task cost equals call cost, a rerun changes nothing, the other user's meters are untouched); and a no-content log test that scans console output, worker logs and `inbox_events` from capture to undo for twelve sentinel strings.
- `supabase/tests/inbox-channel-contract.test.mjs` sends the same five documents through the HTTP `inbox-ingest` handler (multipart, capture key) and through a synthetic adapter on the trusted entry. It asserts the same success body, the same outcome row for row (status, domain, extraction, actions, task), the same ledger and the same device view. It also shows one Free meter shared by both channels, a PDF landing the same way (private object under the owner's prefix), an owner field refused on both, and the public route refusing `test_synthetic` and `email`. This is the contract Part 2's email adapter will use.
- `supabase/tests/inbox-gate-harness.mjs` is the shared world (ingest handlers, trusted entry, worker and a simulated device over one PGlite database). It is not a test file.

### Found and fixed

- **Android parity gates failed on the iOS inbox work** (`IosSettingsSourcesTest`, `ClearlistIconsTest`, and a stale `docs/TEST_PORT_MAP.md`). Android code is unchanged, but these checks read the iOS sources: the inbox added 8 `clearlist.*` keys, one SF Symbol (`tray.and.arrow.down`) and 102 test cases. Fixed in commit `cb416016` without weakening a test: the keys go in the test's iOS-only list and the symbol in `sfSymbolsNotDrawn`, each saying "Smart Inbox, not on Android yet"; the port map was regenerated. The 102 cases stay real gaps (not marked n/a) until the Android inbox port.

### Findings for S1-14 and S1-15 (nothing changed in code; each is recorded, not hidden)

1. **A `consent_held` import has no way back.** Granting consent later organises new captures only. The held one stays `consent_held` and visible, and the user has to capture it again. Pinned in `inbox-e2e` (the test says so). `clearlist_inbox_resume_holds` resumes `quota_held` only. Needs a resume path or a documented "capture again" (S1-15).
2. **Every capture reserves an AI task at submit, before anyone knows it is deterministic.** On Free, a plain link or a JSON-LD booking after the 4th is `quota_held` although it would cost nothing. This follows the PLAN's reservation design (BE tests in `inbox-ledger` expect it), so it is a product decision for the owner (D2, D3), not a bug.
3. The S1-08 gap stands: typed drafts (`budget.expense`, `place.save`) are not stored (S2-10).
4. The S2-15 finding stands: a restaurant receipt with a service charge fails the totals check and goes to review (S2-10).
5. Nothing exercises real Postgres concurrency, real Storage policies, pg_cron or pg_net (PGlite only; B3 and B6).

### Risks to look at first in the security review (S1-14)

1. **PGlite is the only database that ever ran the migrations.** The `SECURITY DEFINER` RPCs, the RLS matrix, the Storage bucket policy and the lease and reservation races have no real-Postgres or multi-connection run. Check search paths, grants and each definer's use of `auth.uid()` by reading, not by the tests.
2. **The worker's only door is one shared secret.** `inbox-worker` is a public Edge URL guarded by `INBOX_WORKER_SECRET` (constant-time compare), kicked from `inbox-ingest` and from pg_cron through pg_net with a Vault secret. Check its logs, rotation, what a leaked secret can do (run passes, spend within the caps), and that the `submitTrusted` entry, which takes any owner id, is reachable from no route.
3. **Untrusted content becomes device writes.** Model output and fetched pages produce action payloads that the device applies under server-allocated ids. Check the SQL twin of the payload rules against `contract.ts` (CONTRACT §11.7), the injection handling, the safe-fetch path (live DNS and redirects are not exercised) and the signed URL for originals.
