# Simplify and test everything: plan (started 15 November 2026)

The owner asked for lean, efficient code across the whole repository, with every behaviour kept, and for tests
of every flow and edge case that has none. This plan comes from three read-only scoping reviews. Their ledgers
hold the evidence for each item: files, lines, the grep proofs and the risks.

- iOS: `run-notes/simplify-scope-ios.md` (IOS-S, IOS-E and IOS-T items, batches B1–B10 and TB1–TB9)
- Android: `run-notes/simplify-scope-android.md` (AND-* items; see §4)
- Backend and website: `run-notes/simplify-scope-backend-web.md` (BE-* and WEB-* items, batches B1–B8)

The `run-notes/` folder is `~/.claude/projects/-Users-xavim-ClearList/run-notes/`, outside the repository.
The batch notes are kept there too.

## 1. What the scoping found

| Area | Code that can go | Runtime | Tests |
|---|---|---|---|
| iOS (78k lines) | About 400–500 lines. The code is already lean: the dead-code sweep found only delegate methods and intents that the system discovers. The largest items are the shared bills and votes outbox copies, about 100 lines; bill APIs that only tests call, about 77 lines; and `ContentView`'s four add-item loops. | E01: one bill made elsewhere arrives as about 65 realtime rows, and each row rebuilds and re-renders the list's bills, so about 65 rebuilds. E02: Balances fetches every settlement 3× per list on every render. E03: 26 sorts build UUID strings on every comparison. Plus per-render work in Home, List Detail and Trip, cache pruning on every write, and an ETA cache written to disk on every answer. | The app is 63.9% covered by lines, the widget 30%, the share extension 44% and the Watch app 46%. Not tested at all: the sync engine's share, join, member and delete flows and its offline delete queue; realtime frame handling; the App Intents; the companion inbox; RecurringBills; Export; the SSRF guard in recipe import. 23 UI tests aren't in `check.sh`, and the Watch test target is an empty template. |
| Backend (5.4k lines of TypeScript, 15k of tests) | About 320 lines. parse-receipt hand-copies the grocery scan, and its three Claude request builders build the same envelope (about 190 lines). link-preview and fx copy the shared body reader and the 403/429 mapping (about 65 lines). About 200 test lines repeat setup: the PEM keys alone are pasted in 7 places. | The test suite rebuilds the schema about 180 times per run. Cloning a data directory saves about 60 s per run. pdfPreflight serializes a 6 MB request three times. | CI type-checks 6 of the 10 Edge entry points. There are 25 gaps; see §3 for the four that are bugs. |
| Website (670 lines) | Lean. There's one dead branch in the deploy workflow. | — | No tests for route-file and AASA parity, security headers or sign-out. |
| Android (146k lines, 165k of tests) | About 1,500 lines, mostly in tests and build files (§4). | The list screen redraws every row on every change, and account-wide observers re-read every item on every write (§4). | Logic is well covered. The gaps are lifecycle, trip deletion, month-end resets, accessibility on 5 screens, and the migration chain. |

## 2. How the work runs

- **A worktree per batch.** Each batch is `ClearList-s-<batch>` on `local/s-<batch>`, cut from `local/simplify`.
  - One agent works per batch, and at most 3–4 agents run at once.
  - Sonnet implements and writes tests; opus scopes, reviews, and takes sync and money batches. Agents never
    amend, rebase or push.
- **Tests come first.** A batch that changes code first writes characterization tests for that code, so a
  regression has to fail a test. Batches that only add tests run alongside the others.
- **What "the same behaviour" means:**
  - The same wire bytes: the parse-receipt snapshots and `API_CONTRACT.md` hold.
  - The same pixels. A simplification that moves a Roborazzi or XCTest screenshot has changed behaviour, so it
    is reverted, not re-recorded.
  - The same test names and assertions. Tests are only ever added; none are weakened.
- **Checks per batch:**
  - Backend: `node --test`, plus `deno check` and the website checks where the batch touches them.
  - iOS: the affected unit and UI suites, plus the Android modules whose source pins read the iOS files that
    moved.
  - Android: the affected modules' `check`.
- **Integration gate.** After a few batches merge into `local/simplify`, the full §8 gate runs on its own on the
  gate simulator: Android `check`, iOS `check.sh`, deno, backend and website. A green gate merges
  `local/simplify` into `feature/holiday-planning`, which is then pushed. A red gate is fixed or reverted per batch.
- **Never touched:**
  - applied migrations;
  - the SwiftData, CloudKit and Room schemas;
  - wire formats and App Group formats;
  - the owner's uncommitted files;
  - screenshots (no re-records to get green).
  - Nothing is ever deployed.

## 3. Order

| Wave | Batches | Why this order |
|---|---|---|
| 1 (running) | Backend B1 (parse-receipt fold) and B4 (test fixtures); iOS B4 (the companion inbox, with its tests T17, T25 and T28) | They touch no files in common. |
| 2 | Backend B5 (test speed), B6 (CI and website tests) and B2 (shared Edge plumbing); iOS TB1 (money tests), then B1 (bill APIs only tests use) | Each area's tests come before its code changes. |
| 3 | Backend B3 (after B2), B7a and B7b (new tests that pass today); iOS B2 (shared outbox), then B5 (bills runtime E01–E03), plus B3 (small dedupes) | B1 → B2 → B5 all edit `ServicesSharedBills.swift`, so they run in that order. |
| 4 | iOS TB2 (sync, realtime and auth tests), TB4 (sharing), then B7 (sync engine); B6 (views runtime); B8 (caches) | The sync engine is only touched once its tests exist. |
| 5 | iOS TB3, TB5–TB9 (data loss, parsing, dates, accessibility, extensions and the rest); B9 (test hygiene, and the 23 missing UI tests added to `check.sh`) | B9 makes the gate run every UI test. |
| Android | §4 | It runs in parallel waves. Every iOS change re-runs the Android modules that pin it. |

The integration gates come after waves 1, 2, 3 and so on.

## 4. Android

From `run-notes/simplify-scope-android.md`: 15 simplifications, 12 efficiency items, 31 test gaps, 14 batches.

- **Runtime:**
  - **AND-E01 and E02.** Every visible row on the list screen recomposes on every change. Each row takes the whole
    `ListDetailState`; `ListItem` comes from a JVM module with no Compose stability configuration; and the view
    model rebuilds its content from about 15 upstream flows. So a tick, a toast, a link preview or a Find a Place
    keystroke redraws every row.
  - **AND-E03 and E04.** `ListReminders` and the Now and Next feed join every item in the account, then filter in
    Kotlin. Dedicated DAO queries fix this with no schema change.
  - **Smaller items:** formatters built on every call (E07 and E08); `TripState` rescanning the trip 34 times per
    render (E05); a ticker restarted on every recomposition (E06).
- **Code:** about 1,500 lines, mostly in tests and build files:
  - 28 hand-rolled iOS source-pin helpers (about 450 lines);
  - fakes and in-memory Room builders repeated 13–22 times (about 350);
  - 15 feature build files with the same plugins and dependencies (about 230);
  - `Symbol` and `appText` copied into 11–12 modules (about 210);
  - an unused Ktor client;
  - dead code, including two `SDK_INT < O` checks below minSdk 26.
- **Tests:** logic and sync are well covered. Every money, bills, backup, deletion and invite check is ported under
  another name. The gaps:
  - **lifecycle:** ON_STOP and ON_PAUSE commit pending deletes;
  - trip deletion;
  - an account change while the profile is being read;
  - month-end resets on the 29th–31st;
  - **accessibility:** font-scale 2 and right-to-left for sharing, share, receipts, archive and the widget;
  - Room migrations from every old version to 9;
  - the parity map extended to all 115 iOS suites.

| Wave | Batches |
|---|---|
| A1 (running) | B1, build logic: a feature convention plugin, one iOS-inputs helper, one NetworkGuard, and Ktor dropped. It goes first because B2 and B3 build on it. |
| A2 | B2 (source-pin helpers), B3 (test fakes and Room fixture), B5 (dead code), B13 (migration chain), B11 (data-loss, auth and date tests) |
| A3 | B4 (designsystem helpers), then B7 (list-screen recomposition, tests first); B6 (formatter caches, tests first); B8 (Room observers, tests first); B9 (trip) |
| A4 | B12 (accessibility tests), B14 (parity map), then B10 (view-model lifetimes), one view model at a time. B10 is the riskiest and goes last. |

`feature/listdetail` is shared by B4, B7 and B10, which run in that order. B11 and B12 only add tests.

## 5. Owner decisions (nothing here is done without a yes)

| # | Item | What changes | Cost |
|---|---|---|---|
| 1 | **BE-T01: a data-integrity hole** | A list editor can insert an item stamped `updated_at` 9999-12-31. Every member's delta-pull cursor then jumps to it, and later edits stop arriving. Fix: a new migration that stamps `updated_at`, `created_at` and `version` on INSERT, as the bills guards do. The apps never send those columns (API_CONTRACT §5.2). Optionally, the clients clamp their cursor too. | A new migration and a deploy step |
| 2 | BE-T11: push wording | Item names and notes are cleaned like actor names (bidi overrides, newlines), and the payload is capped under Apple's 4 KB limit. | Edge deploy |
| 3 | BE-E03/T12: list-notify body cap | Bodies over 64 KiB are refused. The largest real body is about 22 KB. | Edge deploy |
| 4 | BE-T02: realtime presence is public | Removed members who know a list's ID can see who is shopping. Fix: private channels plus a policy. That's a client contract change, on both apps. | App work on both platforms, plus a migration |
| 5 | BE-E05: usage-log retention | `clearlist_api_usage` grows forever. Choose a period (35 days covers the monthly allowance); the Legal page still says "to confirm". | A migration and the Legal text |
| 6 | BE-S09: drop the dead RPC | Drop `reserve_receipt_scan_attempt` after the new parse-receipt is live (already in ROLLOUT). | A migration, after the Edge deploy |
| 7 | IOS-S19: the plan parser's "AI hook" | Remove an interface that has one conformer and no caller (iOS and Android). | — |
| 8 | AND-E04: view-model lifetimes | 44 view models keep their state flows running for as long as the app lives (`SharingStarted.Eagerly`), so Home keeps rebuilding underneath a list. The change, to `WhileSubscribed(5_000)`, is made one view model at a time, last. | — |
| 9 | IOS-S20/S21: old one-time migrations | Remove the pre-account-scope migrations, the API-key move to the Keychain, the legacy session decode and the old currency key. The app hasn't shipped, but the owner's own devices may still hold old data. | — |
