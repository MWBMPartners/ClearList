# Clearlist production review

## Current status

Review on `iterate/2026-09-26`, starting from `7dd0469` (2026-09-26). **Production verdict: FAIL — release blocked.** See [VERIFICATION.md](VERIFICATION.md) for the independent checks and remaining criteria.
The initial tracked working tree was clean. The existing untracked `.claude/` folder is outside this review.

The user authorized a codebase review, fixes, refinement, and cleaner UI, and subsequently instructed the review to continue. This run implements improvements to existing behavior; it does not deploy services or introduce new product capabilities.

## Inferred purpose

Clearlist helps individuals and households plan shopping, collect items together, and understand spending. The local-first iPhone app supports general and packing lists alongside groceries, with receipts, reusable templates, shared lists, Siri, widgets, a share extension, and an Apple Watch companion.

## Codebase map

- **Stack:** Swift 5 language mode, SwiftUI, SwiftData, CloudKit; iOS 26.2 minimum. Xcode project at `Clearlist/Clearlist.xcodeproj`. No third-party Swift package dependencies.
- **Entry points:** `ClearlistApp.swift` creates the persistent model container and auth gate. `ContentView.swift` owns navigation, foreground maintenance, extension queues, and companion snapshots.
- **Surfaces:** `ViewsHomeView.swift` lists/searches lists and templates; `ViewsListDetailView.swift` edits items; shopping views handle collection; Analytics and receipt views cover purchases; Settings controls account, appearance, and integrations.
- **Data:** `ClearList` and `ListItem` plus receipts, purchase history, recipes, stores, aisle memory, household members, and travel suggestions. SwiftData is the local working copy; CloudKit handles private device sync.
- **Collaboration:** `ServicesSharedListSyncEngine.swift` and `ServicesSharedListItemMerge.swift` reconcile cooperative lists with Supabase. `ServicesSupabaseManager.swift` handles sessions and HTTP APIs. Non-shared lists use supplementary bulk backup.
- **Companions:** `UtilitiesAppGroup.swift` holds snapshots and mutation queues consumed by widgets, share extension, Siri, and WatchConnectivity.
- **Backend:** `supabase/migrations/`, receipt and invite edge functions; `proxy/` contains a legacy receipt worker. No website source is present despite the website deployment workflow.
- **Conventions:** flat prefixed Swift source names; Swift Testing model tests and XCTest UI tests. Follow `Clearlist/CLAUDE.md` for platform-safe colors and SwiftUI modifiers.

## Verification baseline

- iOS Debug build, including widget/share extensions: **passed** using Xcode 26.6, iPhone 17 Pro/iOS 26.5 simulator.
- Simulator installation and launch: **passed**; sign-in screen captured at `/tmp/clearlist-before.png`.
- `xcodebuild test`: **failed before tests ran** because the shared Clearlist scheme has no testables.
- UI tests are generated launch-only placeholders, so there is no existing end-to-end core-flow coverage.
- The test scheme was enabled, baseline tests were run, and subsequent regressions, iOS Release, and Watch builds were checked. Current results supersede this baseline and are recorded in `VERIFICATION.md`.
- Physical-device integrations and live multi-user behavior require separate evidence; a successful build does not establish them.

## Prioritized backlog and cycle contracts

| Cycle | Scope | Impact / effort / risk | Acceptance |
| --- | --- | --- | --- |
| 1 | Test setup and reproducible checks | High / S / Low | Shared scheme runs real unit and UI targets; core create/add/check/relaunch flow has assertions. |
| 2 | Shopping correctness and UI | High / M / Medium | Partial aisle order never hides items; remote unchecks return; viewer lists cannot be mutated by combined shopping; controls remain accessible without extra navigation. |
| 3 | Offline sync and companions | High / M / Medium | Persisted pending item edits survive restart and unrelated remote edits; Watch caches received snapshots; companion snapshots update after local saves. |
| 4 | Backend production hardening | High / M / Medium | Confirmed access-control flaws receive local regression evidence; missing historical schema is recovered or explicitly blocks release; no live mutations. |
| 5 | Integration, CI, and handoff | High / M / Low | Debug tests, Release and Watch builds checked; CI added for actual app; README and verification report distinguish proven behavior from release blockers. |

Each cycle preserves existing capabilities, adds no dependencies without lead review, and confines changes to the responsible files. Regression tests precede behavior changes where practical. UI polish must preserve or reduce steps and visible controls. External deployment and irreversible operations are outside this run.

## Proposed features

None selected. The review refined existing features. Account isolation/deletion and deployment requirements are explicit outstanding release work in `VERIFICATION.md`; they are not marked implemented.

## Run record

- map-commit: `7dd0469`
- last-run: 2026-09-26
- Local review cycles: test setup, shopping/UI, offline sync/companions, backend hardening, and CI/documentation.
- Independent review caught additional item-write reversal, normal-restart baseline, upgrade reconciliation, and insert/delete ordering failures. Each received production-path changes and regression coverage before final verification.
- Fresh-install UI testing found an unsolicited Photos permission prompt. Receipt-photo detection now requires opt-in and the core UI test checks the initial permission behavior.
- Security changes are local only. No remote deployment, release submission, production data mutation, or paid provider call was made.
- Next release work: recover the authoritative database history and correct project access; implement account-scoped lifecycle and deletion; verify staging, signed-device integrations, and actual distribution links. See the prioritized evidence in `VERIFICATION.md` and `supabase/BACKEND_REVIEW.md`.
