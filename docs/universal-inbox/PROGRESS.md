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

## iOS tests awaiting the simulator (B1)

| Batch | Test file and class | Written in commit | Run result |
| --- | --- | --- | --- |
| S1-04 | `ios/ClearlistTests/InboxOutboxTests.swift` (11 tests) | `694c0ec3` | not run (B1) |
| S1-10 | `InboxUploaderTests.swift`, `InboxContractVectorTests.swift` | `a3c70a2c` | not run (B1) |
| S1-11 | `InboxApplierTests`, `InboxStoreTests`, `InboxRecipeParityTests`, plus registration and wire tests | `f5bcf4a1` | not run (B1) |
| S1-12 | `InboxSheetModelTests` (18), `InboxUITests` (5, in `check.sh`) | `28b25b22` | not run (B1) |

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
