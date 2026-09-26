# Clearlist production review

## Current status

**Production verdict: FAIL — release blocked.** The production review on `iterate/2026-09-26` now includes a follow-up for the user's build 14 list-opening crash. Candidate **build 15** contains the confirmed cast fix and bounded lifecycle/arithmetic defenses; its 133 unit tests in 25 suites and all four final UI cases passed; the development-signed Release archive also passed all four bundle checks. Current code and Swift verification reference: `f06cbfe`. The previous reviewed baseline was `f4ba6e0`, with Swift verification at `389c5f0` (backend `7318062` / `db22629`, website `8de05b0`). Those Apple results are historical, not verification of the new working tree. [VERIFICATION.md](VERIFICATION.md) and [verdict.json](verdict.json) distinguish executed local evidence from external release gates.

The user authorized review, refinement and implementation of the remaining items. No live deployment, production data mutation, paid provider call or App Store submission has been performed. A final declarations-only privacy manifest amendment passed source and signed-bundle validation. The pre-existing untracked `.claude/` directory is outside the review.

## Product and architecture

Clearlist helps individuals and households plan shopping, collect items together, and understand spending. It supports grocery/general/packing lists, templates, receipt capture, history, shared lists, Siri, widgets, a share extension and Apple Watch.

- SwiftUI/SwiftData/CloudKit, Swift 5 language mode, iOS 26.2 minimum; Xcode project `Clearlist/Clearlist.xcodeproj`, no third-party Swift packages.
- `ClearlistApp.swift` creates persistence and remounts the account UI on generation changes; `ContentView.swift` handles queues, navigation and snapshots.
- Personal device/iCloud data remains available independently of Supabase sign-in. Collaborative copies and supplementary server backups carry account ownership. Unknown legacy ownership is preserved for explicit recovery, never automatically reassigned.
- `ServicesSharedListSyncEngine.swift` reconciles scoped collaborative models through durable item/metadata journals. `ServicesSupabaseManager.swift` manages account leases, requests and atomic secure session/deletion-proof persistence.
- `UtilitiesAppGroup.swift` supplies a locked atomic file inbox with immutable operation IDs and scope-aware snapshots. SwiftData receipt markers share the save transaction with imported data; Watch sequences prevent out-of-order replay.
- `supabase/` contains Edge services, migrations, exact recovered schema and guarded bootstrap; `web/` contains the restored public website and release/deployment gates. Browser signup/editing is intentionally withdrawn until its account lifecycle is verified.
- Follow `Clearlist/CLAUDE.md` for platform-safe SwiftUI conventions.

## Implemented in this review

The first pass enabled substantive tests, corrected shopping order and sync concurrency, refined welcome/shopping UI, made Photos scanning opt-in, guarded viewers, fixed currency/unit handling, and hardened receipts and sharing.

The second pass added account isolation and explicit legacy recovery, resumable Apple-confirmed deletion, transactional companion queues and ordered Watch delivery, live combined-shopping membership, recovered database bootstrap/full-schema regressions, pinned Edge dependencies, retired unused unsafe functions, and restored the public website with a validated release URL and pinned SFTP host identity. Independent review also closed deletion proof loss, ignored Keychain failures, concurrent deletion proof overwrite, skipped-import loss, destructive docroot normalization and deployment concurrency defects.

A final backend review found that SECURITY DEFINER functions can bypass restrictive account policies. A separate guard migration and executable prepatch/postpatch regression close the bypass; independent review and the final 23-test backend run passed. The dry-run migration plan contains exactly the four reviewed pending migrations.

## Recovered evidence and decisions

- Local Supabase CLI credentials access the correct healthy project `awflqeelefizohkgcopn`; an earlier connector account mismatch no longer blocks read-only investigation. Live owner/membership inconsistency audit: zero violations.
- Exact schema export, 22 recorded migrations, auth trigger and realtime bindings are checked into `supabase/bootstrap/`. A guarded transactional bootstrap replaces guessing missing history; live migration history is not rewritten.
- GitHub reports repository write permission, but pushing the workflow changes was rejected because the OAuth credential lacks workflow scope; SSH fallback failed public-key authentication. No remote CI started. Repository admin permission is unavailable. Required checks/rules must not be claimed enabled without administrator evidence.
- Website source recovered from `origin/cursor/shared-lists-website-5f3d` (`4cdc76f`) is now present and reviewed. A real App Store/TestFlight destination remains an external requirement.
- A paired iPhone and development signing identities are available. The development archive now passes signature and entitlement checks; device/cloud integration, iPad/accessibility and remote CI still require separate evidence.

## Crash follow-up — candidate build 15

UUID-matched device symbolication identifies the main-thread SwiftData generic `registeredModel` cast in `SharedListSyncEngine.handleDidSave` as the build 14 SIGABRT cause. A focused reproduction aborts with exit -6; existential resolution and conditional casting exit 0. The fix dispatches saved models by actual type and context. Additional guards cover stale views, async list identity/lifecycle after suspension (including reconciliation), drag reordering and numeric boundaries. Simulator tests now use ad-hoc signing for App Group entitlements and bounded XCTest execution. These source changes have been independently reviewed; the newest unit run passed 133 tests in 25 suites in 0.385 seconds, and all four final UI cases passed across the signed run and a focused test-only correction rerun. The development-signed Release archive passed all four bundle signature/App Group/privacy/version checks. See the [sanitized crash evidence](docs/review/crash-fix-2026-09-26.md).

The local App Store distribution export failed because Xcode has no usable account/token and no iOS Distribution certificate. The development-signed Release archive is valid, but a TestFlight/App Store package remains blocked until distribution signing is configured. No upload or device installation was performed.

## Verification and next gates

Current evidence: website 18 tests/build/audit zero plus 12 desktop/mobile/light/dark browser checks, production inbox cross-process 200-operation check, and the final 23-test backend run/all-five-Edge typecheck pass. Before the crash follow-up, Swift unit tests passed 117 tests in 21 suites; unsigned iOS Release and Watch simulator builds passed at `389c5f0`. That baseline’s UI run was unverifiable after simulator startup failures, including a 120-second bounded boot retry. Candidate build 15 passed 133 unit tests in 25 suites in 0.385 seconds with ad-hoc simulator signing; all four final UI cases passed across the signed run and focused rerun. The Watch simulator compiled for both architectures as a signed-test dependency; the development-signed build 15 Release archive also passed all four bundle signature/App Group/privacy/version checks. Signed development archive `f4ba6e0` passed all four bundle signature/capability/privacy checks; real-device integration and App Store distribution remain separate release gates. Historical Apple evidence is 92 unit tests, two UI cases, unsigned Release and Watch builds; it is not a pass for the current working tree.

Configure Xcode account/distribution signing for the blocked App Store export and complete remaining device/integration checks, configure/verify server-only Apple revocation credentials, apply reviewed backend changes in staging, authorize CloudKit management and validate signed/cloud/multi-user integrations, supply the release URL and hosting configuration, refresh GitHub workflow authorization, run remote CI and configure administrator-owned release controls. See the prioritized gates in [VERIFICATION.md](VERIFICATION.md).
