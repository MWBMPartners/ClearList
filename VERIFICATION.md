# Clearlist verification — 26 September 2026

**Production verdict: FAIL — release blocked.** The reviewed application has substantial local fixes, but account isolation and account deletion are incomplete, and the database cannot be rebuilt from this checkout. Passing simulator tests cannot resolve those release criteria.

Verified implementation and CI source: `b60b4d7`, on branch `iterate/2026-09-26`, starting at `7dd0469`. The accompanying `PROJECT.md` describes the review scope. Depth: deep across application architecture, shopping/sync paths, companion mutations, backend authorization, build setup, and core UI. This is a scoped code review with executable regressions, not a claim that every feature or deployment configuration has been exercised.

## What the app does

Clearlist is a local-first household shopping and list app. Users create grocery, general, and packing lists, check off shopping together, reuse templates, capture receipts, and review spending. SwiftData/CloudKit store personal data; Supabase supplies authentication, collaborative lists, invitations, and receipt parsing. Widgets, Siri, a share extension, and Apple Watch provide companion entry points.

## Improvements made

- Enabled the shared test scheme and replaced placeholder UI coverage with a create/add/collect/shop/relaunch persistence test.
- Made shopping order include categories omitted from a saved aisle order. Removed state that hid remotely unchecked items. Combined shopping excludes viewer lists and derives checked state from the live source item.
- Added durable item and list-metadata journals. Item sends serialize per item, preserve quick reversals, retain acknowledged baselines across restarts, and reconcile older installations with a full pull. Deletion tombstones persist before I/O and wait for in-flight inserts. Clearing a shared budget sends an explicit null.
- Guarded viewer edits in item sheets, combined shopping, extension mutations, and permanent cleanup. Companion mutations validate the owning list and save successfully before consuming queue entries. Snapshots refresh after local saves. Watch stores received snapshots and waits for connectivity activation before accepting toggles.
- Fixed decimal-comma currency entry and quantity suggestions that mixed incompatible units.
- Refined welcome-screen spacing, scrolling, text sizing, dark-mode controls, and touch targets. Improved shopping typography and progress accessibility.
- Made receipt-photo detection an explicit opt-in. Enabling starts the scan immediately; disabling cancels pending work and clears the banner. New users no longer receive a Photos permission prompt on arrival at Home.
- Closed the legacy unauthenticated receipt proxy and added an ownership check before the privileged `share_list` function grants membership. The PostgreSQL regression reproduces the old takeover and verifies the replacement.
- Validated receipt request streams and provider responses against the Swift decoding contract, including finite prices and integer quantities. Added a 60-attempt rolling daily ceiling alongside the existing 30-success allowance. Pinned the receipt handler's Supabase SDK and type-checked its complete entry point.
- Added repeatable Apple checks, backend security tests, CI, setup documentation, and this release record.

## Integration evidence

The local shopping integration check passes. It creates a list, adds Milk and Bread, checks off Milk, opens shopping mode at one of two items, and confirms the same collected state after relaunch. Both the welcome screen and the shopping flow are asserted with XCTest.

| Final check | Result |
| --- | --- |
| Swift unit regressions | 92 tests in 19 suites passed |
| Core XCTest UI cases | 2 passed, including fresh-start Photos opt-in and relaunch persistence |
| Unsigned iOS Release build | Passed |
| Watch simulator build | Passed |
| Proxy, receipt-handler/validation, and PostgreSQL regressions | 10 passed |
| Complete receipt Edge function Deno typecheck | Passed with pinned Supabase JS 2.117.2 |
| Shell syntax, CI YAML parse, diff whitespace | Passed |

Commands, tool versions, result summaries, and full local artifact locations are retained in [check-results.txt](docs/review/check-results.txt). The final Apple command exited 0. Source fingerprints of every Swift file matched the isolated verification copy. Screenshots and a compact evidence summary are committed; generated Xcode build products and full result bundles are not.

The Apple verification uses a fresh source copy excluding local tooling and build products, Xcode 26.6, and an isolated iPhone 17 Pro simulator on iOS 26.5. `scripts/check.sh` runs unit/core UI tests, an unsigned iOS Release build, and the Watch simulator build. The UI test asserts item collection and persisted state after terminating and relaunching the app. It does not authenticate to a live service.

Backend tests use Node and pinned PGlite in an isolated PostgreSQL fixture. They never invoke paid providers or alter a live project. The fixture establishes specific function behavior, not full RLS or migration-history correctness.

Screenshots inspected at the standard simulator text size: [welcome before](docs/review/welcome-before.png), [welcome after](docs/review/welcome-after.png), [home](docs/review/home-after.png), [shopping](docs/review/shopping-after.png), and [persisted list](docs/review/persisted-list-after.png). These capture the passing fresh-install flow; they are not a complete accessibility matrix.

## Release blockers, in priority order

1. **Account isolation is incomplete.** Signing out or switching accounts leaves global shared SwiftData copies, journals, channels, and asynchronous work in place. A new account that is also a member of a shared list can replay the old account's queued edits under its identity. Add account-scoped persistence, an identity/generation barrier across requests and reconciliation, cancellation/channel teardown, and two-account integration tests. Merely renaming UserDefaults keys is insufficient. Relevant entry points: `ServicesSupabaseManager.signOut`, `SharedListSyncEngine.configure`, queue loading and asynchronous sends.
2. **The authoritative database baseline is missing.** Checked-in migrations reference `list_shares`, `share_invites`, `list_activity`, functions, views, and profile columns without their creation history. Recover the real history from the intended project, reconcile migration order, and demonstrate a clean database replay. Do not invent a replacement historical schema or blindly run `db push`.
3. **The app's live Supabase project was unavailable to this review.** The app targets `awflqeelefizohkgcopn`; the available connector exposed only a different, inactive project. Live RLS, auth, realtime, secrets, storage, migration state, and backups remain unverified. Apply and validate the local security fixes in a staging environment before production rollout; audit existing owner memberships for the previously vulnerable sharing path.
4. **In-app account deletion is absent.** Sign-out does not delete an account or associated cloud data. Implement the account lifecycle and Apple token revocation where applicable, then test ownership/shared-data consequences. See Apple's [account deletion requirement](https://developer.apple.com/support/offering-account-deletion-in-your-app/).
5. **The public download link is a placeholder.** The reviewed [Get Clearlist page](https://clearl1st.mwbm.io/get) linked to App Store ID `000000000`. Its source is outside this checkout. Supply the real distribution URL and update that site. The served association file matched the app identifier and `/join`/`/get` paths, but this does not prove signed-device universal-link handling.
6. **Signed-device and multi-user integration checks remain.** Validate Sign in with Apple, CloudKit schema and entitlements, owner/editor/viewer/revoked-member behavior, invite contention, offline reconciliation, real Watch pairing, widgets/Siri/share extension, permissions, receipt providers/timeouts, and a signed archive. No production deployment, App Store submission, or paid API invocation was performed.

## Remaining limitations

- A combined-shopping session snapshots membership when opened. Newly added remote items require reopening; remotely deleted source items can leave a stale row. Checked-state changes do update live.
- App Group mutation queues use cross-process UserDefaults read/modify/write. Saving before consumption fixes a local failure mode, but concurrent extension writers still need a transactional queue design and device stress tests.
- Offline local sync regressions exercise the production journal/coordinator and controlled transport ordering. They do not certify the whole Supabase/Realtime/CloudKit lifecycle, especially account changes.
- The repository does not contain the public website despite its legacy SFTP workflow. Remote CI execution, branch protection, release signing, and distribution were not changed or verified.
- Existing asset-catalog warnings include unused app-icon images. Builds are not claimed to be warning-free. Dark mode, large accessibility text, iPad, VoiceOver navigation, performance, and every optional feature still need a broader device matrix.
- Edge dependency pinning and deployed profile-column exposure need verification; details and backend evidence are in [supabase/BACKEND_REVIEW.md](supabase/BACKEND_REVIEW.md).

## Per-claim results

Checked: 22. VERIFIED: 14; FAILED: 5; UNVERIFIABLE: 3; DRIFTED/HOLLOW: 0. Counts cover the scoped claims below, not every optional feature. The critical failed criteria determine the overall FAIL verdict despite the passing local integration flow.

| ID | Claim | Verdict | Severity | Confidence | Evidence |
| --- | --- | --- | --- | --- | --- |
| V-001 | Shared scheme runs substantive unit regressions | VERIFIED | high | high | 92 Swift Testing tests in 19 suites; placeholder unit test removed. |
| V-002 | Local create/add/collect/shop/relaunch flow works | VERIFIED | critical | high | Both selected XCTest UI cases pass; persisted collection state asserted. |
| V-003 | Unsigned iOS Release builds | VERIFIED | high | high | Final ios-release.log: BUILD SUCCEEDED; not a signed distribution archive. |
| V-004 | Watch simulator target builds | VERIFIED | high | high | watch-build.log: BUILD SUCCEEDED; physical pairing not exercised. |
| V-005 | Shopping ordering and checked-state regressions are fixed | VERIFIED | high | high | ShoppingOrderingTests and CombinedSessionTests; independent source review. |
| V-006 | Item journal/coordinator handles restart, reversal, upgrade, and ordered deletion | VERIFIED | high | high | OfflineItemJournalTests use the production coordinator with suspended transport. |
| V-007 | Metadata journal preserves changes and explicit budget clearing | VERIFIED | high | high | ListMetadataJournalTests and review of serialized PATCH/NSNull wiring. |
| V-008 | Reviewed local viewer mutation paths are guarded | VERIFIED | high | high | Combined-session/extension regressions and guarded item-sheet bindings; server RLS separate. |
| V-009 | Companion mutations validate ownership; Watch caches snapshots and gates readiness | VERIFIED | high | medium | ExtensionItemMutationTests, save-before-consume source review, Watch build; no paired-device test. |
| V-010 | Decimal-comma input and same-unit history suggestions are corrected | VERIFIED | medium | high | CurrencyInputTests and PurchaseHistorySuggestionTests with SwiftData fixtures. |
| V-011 | Welcome/core UI renders and initial Home avoids unsolicited Photos access | VERIFIED | medium | high | Inspected screenshots; fresh-install UI test asserts absence of Photos prompt. |
| V-012 | Retired proxy cannot invoke paid APIs | VERIFIED | high | high | 3 proxy tests, including 40 concurrent requests and throwing provider/environment access. |
| V-013 | Patched share_list rejects another owner and tombstones | VERIFIED | critical | high | PGlite executes original exploit and replacement; deployed state not checked. |
| V-014 | Receipt input/output validation and attempt ceiling work locally | VERIFIED | high | high | Actual-handler mocks, validation and PostgreSQL quota tests; complete Deno typecheck. |
| V-015 | Database can be rebuilt from checked-in migrations | FAILED | critical | high | Missing foundational collaboration tables, functions, views, and profile-column history. |
| V-016 | Account switching isolates shared persistence and asynchronous work | FAILED | critical | high | Global journals/model copies/channels persist; signOut has no account-generation teardown. |
| V-017 | Account creation has a supported deletion lifecycle | FAILED | critical | high | No in-app deletion flow/backend endpoint found; signOut only. |
| V-018 | Public download page points to a real release | FAILED | high | high | Reviewed /get page linked to App Store ID 000000000; website source absent. |
| V-019 | Live services and signed-device integrations are production-ready | UNVERIFIABLE | critical | high | Correct Supabase project inaccessible; no signed-device/cloud/paid-provider evidence. |
| V-020 | Remote CI and repository release controls are green | UNVERIFIABLE | medium | high | Local script and YAML verified; workflow was not pushed/run remotely, rules/signing not checked. |
| V-021 | Combined shopping membership tracks remote additions/deletions live | FAILED | medium | medium | Session membership is constructed on open; checked-state refresh alone does not rebuild it. |
| V-022 | App Group queues deliver reliably under concurrent process writers | UNVERIFIABLE | high | medium | UserDefaults read/modify/write remains; no transactional queue or device contention evidence. |

## Review method and completeness

Independent reviewers rechecked item send ordering, restarts, upgrades, deletion ordering, metadata, viewer guards, queue consumption, and the backend fixes. Their findings resulted in additional fixes before the final run. A passing test or source inspection is reported only for the behavior it establishes. No overall coverage percentage or guarantee of perfect operation is asserted.

This is the first verification record. The baseline test scheme could not run tests, and existing UI tests were placeholders. The review preserves the pre-existing untracked `.claude/` directory. The final result and per-claim counts are recorded alongside this document in `verdict.json`.
