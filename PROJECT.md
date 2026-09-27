# Clearlist

## Inferred purpose

Clearlist is a local-first household shopping app that helps individuals and households plan shopping lists, shop them together in real time, and understand what they spend. Primary surfaces: Lists home, list detail, shopping mode, receipts & analytics, plus Siri/App Intents, widgets & Live Activity, Share extension and Apple Watch; Supabase backs sign-in, shared lists and receipt parsing; a small public website serves invites.

## Run record

- last-run: 2026-09-27
- map-commit: 4163fd5
- branch: iterate/2026-09-27 (not merged, not pushed)
- cycles-done: 3 — cycle 1 `c1a4a76` (correctness & stability), cycle 2 `bac6ff9` (efficiency & redundancy), cycle 3 `4163fd5` (UX polish & accessibility)
- status: run stopped — no High-impact backlog items remain; branch ready for owner review/merge
- owner request: "review this code and find any issues … refine every feature … no crashes, lean efficient code with no redundancy"

## Codebase Map

map-commit/updated: 4163fd5 / 2026-09-27

**Stack & build.** SwiftUI + SwiftData/CloudKit, Swift 5 language mode, default MainActor isolation, iOS/watchOS 26.2 minimum, Xcode 26, no third-party Swift packages. Targets: `Clearlist` (app), `ClearlistWidgetExtension`, `ClearlistShare`, `ClearlistWatch Watch App` (+ its Tests/UITests), `ClearlistTests`, `ClearlistUITests`. Sources use file-system-synchronized groups. Cross-target membership: `UtilitiesAppGroup.swift` → app+widget+share+watch; `UtilitiesExtensions.swift` → app+widget+watch; `ModelsEnums.swift` → app+watch; `ModelsShoppingActivity.swift`, `AppIntentsToggleItemIntent.swift`, `UtilitiesCurrency.swift` → app+widget; `ServicesTravelParsing.swift` → app+share. Build/test: `scripts/check.sh` or `xcodebuild -scheme Clearlist -only-testing:ClearlistTests`. Backend tests: `node --test --test-concurrency=1 supabase/tests/*.test.mjs`. Web: `cd web && npm test && npm run build`. App target ≈32.6k Swift LOC (down from ≈33.9k baseline — dedup/dead-code removal across cycles 2–3 outweighed the new shared components).

**Architecture.** `ClearlistApp.swift` builds the SwiftData `ModelContainer` (CloudKit mirroring with local fallback) and switches AuthView/ContentView on `.id(accountGeneration)`. `ContentView.swift` is the app-shell: TabView (Lists/Analytics), launch/foreground pipeline (migrations, sync-engine config, App Group inbox queues for widget/Siri/Share/Watch, permanent-list clearing, budget carryover, companion refresh, deep links), and owns most singleton wiring. Personal iCloud data works independently of Supabase sign-in; shared/collaborative copies carry account ownership via `AccountLease`/`AccountLifecycle`.

**Surfaces.** Lists home (`ViewsHomeView.swift`) → list detail (`ViewsListDetailView.swift`) → shopping mode (solo `ViewsShoppingModeView.swift` / combined `ViewsCombinedShoppingModeView.swift`) → receipts (`ViewsReceiptScannerView.swift` → `ViewsReceiptReviewView.swift` → history/basket tracker) → Analytics tab (`ViewsAnalyticsView.swift`, 8 sections). Plus: Settings, Share extension (text/URL import), App Intents (Siri/Shortcuts), home-screen widget + Dynamic Island Live Activity, Apple Watch companion app.

**Data model.** SwiftData `@Model` types: `ClearList`, `ListItem`, `Category`/`StoreLayout`, `UserCustomItem`, `Receipt`/`ReceiptItem`, `PurchaseHistory`, `DetectedTrip`, `LoyaltyCard`, `Recipe`/ingredients, `NutritionCache`; enums (`ModelsEnums.swift`) stored raw in CloudKit-backed models. The unused `Item.swift` (outside the schema) was deleted in cycle 2 cleanup.

**Key modules / file map** (grouped by area):
- *Sync/collab*: `ServicesSharedListSyncEngine.swift` (`@MainActor` singleton; SwiftData is the working copy, Supabase the source of truth; hot-path hooks + 400ms-debounced didSave observer; realtime channel per open list + delta reconcile; `OfflineItemJournal`/`ListMetadataJournal`/`SharedListItemMerge` durable pending edits with 3-way merge). Cycle 1–2 additions: `ListDeletion` (member leaves / owner stops-sharing-then-deletes / revoked forgets locally), `SharedCopyDeduplicator` (CloudKit duplicate-row dedup), `SharedPullCursor`, `CoalescedWrite`/`CoalescingRunner` (write coalescing), `ListSubscriberCounts` (ref-counted realtime subscribe), `ServerBounds`/`fitServerBounds`, `SupabaseRows`, `Notification.savedIdentifiers`, `SupabaseError.accountLifecycle`. `ServicesRealtimeClient.swift` (hand-rolled Phoenix websocket, presence, heartbeat, backoff reconnect); `ServicesSupabaseManager.swift` (auth incl. Sign in with Apple, REST, invites, deletion, legacy backup); `ServicesSupabaseService.swift` (bulk personal-list backup, now SHA-256-fingerprinted change detection); `ServicesAccountLifecycle.swift`; Views: `ViewsShareListSheet.swift`, `ViewsDeleteAccountView.swift`, `ViewsAuthView.swift`, `ViewsHouseholdView.swift`.
- *App shell / Home / ListDetail*: `ContentView.swift`, `ViewsHomeView.swift` (cards, search, sheets, navigation; now backed by `HomeListSections`), `ViewsListDetailView.swift` (chips, sort/reorder, split mode, sharing, undo-delete, budget, templates, shake; add-bar typing state moved into `AddItemPanel`), `ViewsArchivedListsView.swift`, components (`ListCard`, `ItemRow`, `QuickAddChips`, `EmojiPickerSheet`, `SwipeableShoppingRow`, `AvatarCircle`, `FlowLayout`), `TemplateStartRequest`/`startFromTemplateAlert` (one template start/save path), `UtilitiesListViewSafety` (stale-model/reorder guards).
- *Models/sheets/Settings/services*: `ModelsList.swift`, `ModelsListItem.swift`, `ModelsCategory.swift`, `ViewsItemDetailSheet.swift` (live sheet — the dead `ViewsItemEditSheet.swift` and the `ViewsNutritionDetailSheet.swift` only reachable from it were both deleted, see Proposed-Features ledger), `ViewsSettingsView.swift`, `ServicesAisleMemoryService.swift`, `ServicesVoiceInputService.swift`, `ViewsShakeSuggestSheet.swift`, `ImagePickerView`/`ImageSourcePicker` (`ViewsComponentsImagePicker.swift`, one shared picker replacing three near-duplicates).
- *Shopping/receipts*: `ViewsShoppingModeView.swift` / `ViewsCombinedShoppingModeView.swift` (fullScreenCover) now share `ShoppingModeScaffold`/`ShoppingModeRow`/`ShoppingModeItem` and `ShoppingItemOrdering`/`ShoppingTrip` (replaced ~200 lines of duplication); `ServicesPurchaseHistoryService.swift`, `ServicesShoppingActivityService.swift` (Live Activity), `ViewsReceiptScannerView.swift`/`ViewsReceiptReviewView.swift`, `ServicesClaudeReceiptService.swift` (Supabase Edge / user Anthropic key) with `ServicesReceiptScannerService.swift` fallback (Vision OCR + regex, `publicNormalizeName`), `ViewsReceiptsHistoryView.swift`/`ViewsBasketTrackerView.swift`, `ViewsOCRScanSheet.swift`, `ViewsBarcodeScannerSheet.swift` (Open Food Facts), `ServicesSplitShoppingService.swift`. Receipt photos now stored ≤1600px/≤500KB.
- *Analytics/misc*: `ViewsAnalyticsView.swift` + `ServicesAnalyticsService.swift` (stateless aggregations over Receipt/ReceiptItem/PurchaseHistory), `ServicesAIExportService.swift` (App Group JSON export for intents), `ServicesExportService.swift` (CSV), `ServicesNutritionService.swift` (Open Food Facts + `NutritionCache`), `ViewsLoyaltyCardsView.swift`, `ServicesLocationService.swift`/`ViewsStoreLocationsView.swift` (CoreLocation geofences), `ServicesTravelDetectionService.swift` (EventKit) + `ServicesPackingListGenerator.swift`, `ServicesRecipeImportService.swift`. One emoji/category catalog now: `CustomEmojiService.resolve` + `EmojiMatchingService.bestMatch` in `ServicesEmojiService.swift` (the 3 competing catalogs and the unused JSON file are gone).
- *Companions*: `AppIntents*.swift` (Siri/Shortcuts, run in main app process) including `AppIntentsToggleItemIntent.swift` (`ToggleItemIntent` moved here, now a `LiveActivityIntent`, app+widget); `ClearlistWidget/` (widget + Dynamic Island; `ClearlistWidgetControl.swift` template stub deleted); `ClearlistShare/ShareView.swift` (text/URL import); `"ClearlistWatch Watch App"/` (own inbox/outbox, `WatchConnectivityManager`); `UtilitiesAppGroup.swift` (locked atomic file inbox, immutable op IDs) + `CompanionInbox` helper; `ServicesWatchConnectivityService.swift`, `ServicesExtensionItemMutation.swift`.
- *Backend/web*: `supabase/` — tables `grocery_lists`, `list_items`, `list_shares`, `share_invites`, `list_activity`, `clearlist_profiles`, `recipes`/ingredients/imports; realtime on `list_items`/`grocery_lists`/`list_activity`/`list_shares`; RPCs `accept_invite`, `preview_invite`, `set_display_name`, `reserve_receipt_scan_attempt`, deletion functions; Edge functions `parse-receipt`, `delete-account` (live), `join` (legacy redirect), `parse-natural-language`/`collab-notify` (410 stubs); `ServicesReceiptProxy.swift` deleted (dead). `web/` — routes `/`, `/get`, `/join`, `/privacy`, `/support`. Dead tables with no writers are catalogued in `supabase/BACKEND_REVIEW.md` (see Proposed-Features ledger).

Also deleted in cycles 2–3 (dead files, no functional change): `ViewModelsREADME.md`, `AppIconMinimal@2x.png`/`@3x.png`, `Resourcesemoji-dictionary.json`.

**Conventions.** Follow `Clearlist/CLAUDE.md` for platform-safe SwiftUI rules. `ListViewSafety` stale-model/bounds guards before touching fetched models after async gaps. CloudKit schema constraints: all `@Model` properties defaulted/optional, to-many relationships optional, no `@Attribute(.unique)`. Shared helpers to reuse rather than reimplement: `QuantityFormat`, `CurrencyFormat` (app+widget), `ClearList.nextSortOrder`, `.companionInboxChanged` notification, `ListDeletion` (see decision log d), `PurchaseHistoryService.record`/`unrecord`, `ReceiptScannerService.publicNormalizeName`, `EmojiMatchingService.bestMatch`, `TravelParsing` (app+share), `ServerBounds`/`fitServerBounds` (client-side mirror of the server's text-length limits, decision log n).

**External integrations.** Supabase (REST, Realtime websocket, Edge Functions, Postgres RLS), Open Food Facts (nutrition + barcode lookup), Anthropic via `parse-receipt` Edge function or user's own key, CloudKit (SwiftData mirroring), EventKit (travel detection), CoreLocation (store geofences), ActivityKit (Live Activity), WatchConnectivity.

**Known characteristics.** Cycles 1–3 remediated every High/Med item found in the initial audit: shared-list delete tombstones, CloudKit duplicate rows, dropped realtime subscriptions during Shopping Mode, O(n) keystroke recomputation, the cross-system "refresh storm" on every save, the Open Food Facts search bug, the Live Activity self-ending race, and the anon-exploitable backend privilege escalation. See Backlog for what shipped in which cycle and Decision log for the semantics chosen. Only Low-severity/accepted-risk items remain open — see Backlog → Remaining.

## Backlog

Cycles 1–3 shipped every High- and Medium-impact item. Full per-item rationale for shipped items lives in the cycle commits and the original audit reports; ids below are grouped by what shipped when. Only Low-severity/accepted-risk items and proposed features remain open.

### Shipped — cycle 1, correctness & stability (`c1a4a76`)

A-01, A-02 (wave 2), A-03, A-04, A-05, A-06, A-07, A-08, A-11, A-12, A-13, A-14, A-15, A-20, B-01–B-05, B-09, B-11–B-14, C-01, C-02, C-04–C-11, C-13, C-14, C-15 (=E-08), C-16, D-01–D-07, D-09–D-12, D-14, D-15, D-16, E-01–E-11, E-15, E-16, E-17, E-18 (relabeling part only — layout part shipped cycle 3), E-19, F-01–F-07, F-11, F-15–F-19, G-01–G-07, G-09–G-13.

### Shipped — cycle 2, efficiency & redundancy (`bac6ff9`)

A-09, A-10, A-16, A-17, B-06, B-07 (= F-09, E-14), B-10, B-15, B-18, B-19, C-03, C-12, C-17, C-18, C-19, D-08, D-17 (= G-08), D-18, D-19, D-20, E-12 (non-schema part — cheap data-token; `.externalStorage` schema change still proposed), E-13, E-14, E-20, F-08, F-09, F-10, F-12, F-14.

### Shipped — cycle 3, UX polish & accessibility (`4163fd5`)

A-18, A-19, B-16, B-17, B-20, D-13, E-18 (layout-visibility remainder).

### Remaining — Low severity / accepted risk (open, not blocking)

- CloudKit dedup (A-02) re-parenting may still pick a stale copy during a rare CloudKit-lag window.
- A CloudKit-synced inbox marker may be swept by another device before the sender's own ack arrives (negligible impact).
- Analytics can show a remote edit to an existing receipt — or a single iCloud batch that deletes one receipt and adds another — as a blip on next visit.
- Multi-day all-day calendar events still count as trips (E-03 residual).
- Emoji/category exact-match uses a 4-character prefix threshold (C-07), not the originally proposed 3.
- The Share sheet doesn't reopen automatically after sign-in — one extra tap (A-19 residual).
- Personal backup no longer re-sends unchanged lists (A-10 fix) — a lost server row for an unchanged list only restores on the next local change to it.
- **B-08**, **C-20**, **F-13** — see Proposed-Features ledger (B-08/C-20 awaiting owner approval, F-13 rejected).

## Proposed-Features ledger

- **B-08 — view archived lists read-only.** `PermanentListCycle` already archives dated history copies of permanent lists, but `ViewsArchivedListsView.swift` only offers Restore/Delete — nobody can open one to look. Purpose-fit: surfaces history the app already keeps; small and low-risk. Needs a UI decision (read-only `ListDetailView` vs. a lightweight summary sheet).
- **C-20 — currency picker in Settings.** Currency is hard-coded GBP. Must write the chosen currency into the App Group defaults so the widget and Live Activity follow it too, not just the main app. SPEC-GATE: which currencies, where the setting lives, whether historical receipts re-format or keep their original currency.
- **Item-level nutrition in the item sheet.** The old `ViewsNutritionDetailSheet.swift` was only reachable from the dead `ViewsItemEditSheet.swift`; both were deleted in cycle 2 (C-03) rather than wired up, since a real entry-point decision was owed, not a pointer fix. Nutrition data (Open Food Facts + `NutritionCache`) is still a first-class Analytics feature — this item is about giving it a per-item entry point again from the live `ViewsItemDetailSheet.swift`.
- **`@Attribute(.externalStorage)` for receipt/item photos.** Inline `Data` blobs still fault the full image on every fetch. Urgency is lower than when first flagged: cycle 2 (D-08) already caps stored receipt photos at ≤1600px/≤500KB, cutting the worst-case cost per row substantially. Still proposed as a schema change requiring a CloudKit-safe migration test before landing.
- **Drop unused backend tables.** `shared_lists`, `shared_list_*`, `shared_item_comments`, `household_members`, `budget_history`, `frequently_bought_together`, `item_variants`, `recipe_saves`, `purchase_items`, `receipt_scan_log` — catalogued with no writers in `supabase/BACKEND_REVIEW.md`. Destructive and irreversible; gated on an operator confirming a data export first.
- **Permanent UI test for the template flows.** Cycle 3 unified the three different start/save-as-template paths (B-17) by hand; nothing locks the unified behavior in place, so a future edit could silently re-fork it.
- **F-13 intent consolidation — REJECTED.** Overlapping public Shortcuts intents look redundant, but merging them would break shortcuts users have already saved with the current intent names/parameters. Internal duplication was deduped instead (F-12) without touching the public intent surface.

## Trajectory ledger

Baseline — 2026-09-27, `dfeaf85`:
- Unit tests: 133 passing, 25 suites
- App build warnings: 0 (22 test-target Swift 6 isolation warnings confined to `AppGroupInboxTests`)
- Backend tests: 20/20; Web tests: 18/18, `npm run build` clean
- Web bundle: 144 KB gz (supabase-js ≈58 KB of it)
- Swift LOC: ≈33.9k in the app target

Cycle 1 checkpoint — `c1a4a76`:
- Unit tests 133/25 suites → 226/49 suites, 0 app build warnings
- UI tests 4/4; backend 24/24; web 18/18 → 8/8 (dead-code tests removed); web bundle 144.64 → 86.60 KB gz; deno check 5/5

Cycle 2 checkpoint — `bac6ff9`:
- Unit tests: 292 passing, 65 suites, 0 warnings including the test target; UI tests 4/4; app sources 32,411 lines
- Perf: 10 shopping check-offs 360 → 10 SwiftData fetches; AI export (450 receipts) 4.12s → 0.17s; Analytics Item Lookup 1,313ms → 7.8ms/keystroke; Nutrition 2.79s → 0.69–0.71s; Overview (500 synthetic receipts) 209ms → ~90ms; journal writes per 200-row pull 800–1,600 → 4; offline personal-backup requests 121 → 0; Home search ~2.7× faster; add-bar keystrokes re-rendering the list screen 1 → 0; stored receipt photo (12MP synthetic) 1.08MB → 0.42MB

Cycle 3 checkpoint — `4163fd5`:
- Unit tests: 309 passing, 68 suites; UI tests 4/4; 0 warnings; app sources 32,609 lines

Whole run vs. `dfeaf85`: 194 files changed, +10,494/−9,062 lines.

## Checkpoint log

**Cycle 1 — correctness & stability — 2026-09-27 (`c1a4a76`).** On track. All cycle-1 backlog items fixed. Verified by 5 independent checkers (K1–K5), who also fixed: TravelDetection `extractDestinationFromText` range crash on case-changing characters (e.g. "İ"); a stale-model read in `deleteList`; a missing deleted-list guard in `ShoppingModeView`; stale access during receipt-nutrition fetch; a missing guard in the loyalty detail view; legacy receipt-derived `PurchaseHistory` rows filtered out of suggestions (non-destructive); realtime rejoin now triggers a catch-up reconcile; the packing-list intent now clamps its day count exactly once.

**Cycle 2 — efficiency & redundancy — 2026-09-27 (`bac6ff9`).** On track. All cycle-2 backlog items shipped. Checkers KA/KB/KC also fixed: a receipt-save race during off-main photo encoding (Cancel/swipe now disabled while a save is in flight); a "skip if already running" backup guard that could silently drop a Settings-triggered backup, removed; a stale-account persist guard; a `refreshCompanionData` scope guard; a Chocolate Box aisle regression introduced mid-cycle; photo-decode cancellation; a currency-symbol cache; a hollow timing test deleted rather than patched.

**Cycle 3 — UX polish & accessibility — 2026-09-27 (`4163fd5`).** On track. All cycle-3 backlog items shipped. The cycle-3 checker additionally fixed a double VoiceOver read in Bulk Add.

## Current status

Run complete. Cycles 1–3 shipped every High- and Medium-impact backlog item; no High-impact items remain open (see Backlog → Remaining for what's left — all Low severity or accepted risk). Branch `iterate/2026-09-27` is not merged and not pushed — ready for owner review.

Next steps for the owner:
- Device checks that can't be verified from a simulator: shake-to-suggest + shake-to-undo, Live Activity start/tap/end ordering, realtime `join_ref`/DELETE behaviour with two real accounts, Open Food Facts search from a device, barcode-scanner camera-permission states, sign-in-from-Share-sheet return.
- Backend staged deploy per `supabase/ROLLOUT.md`: 7 pending migrations including the text-bounds pre-check (G-12); deploy `parse-receipt` immediately after the db push, `delete-account` after that.
- The previous run's release gates remain open and are unaffected by this run: App Store distribution signing, CloudKit schema/management authorization, hosting configuration, GitHub workflow authorization/remote CI, administrator-owned release controls.

## Decision log

2026-09-27:
- (a) Work proceeds on a new branch `iterate/2026-09-27` cut from `dfeaf85` — the IDE's branch snapshot was stale relative to the actual repo state.
- (b) The owner's "go" is treated as approval for non-feature improvement work (correctness, perf, redundancy, UX polish). Anything that adds new product surface goes to the Proposed-Features ledger for explicit approval instead of being built unattended.
- (c) Shared builds are serialized through one lock-protected `xcodebuild` helper — the host has 16 GB RAM / 17 GB free disk, not enough for concurrent Xcode builds across parallel workstreams.
- (d) Shared-list delete semantics: member deleting their copy → leave the list; owner deleting → stop sharing first (members keep their own read-only copy) then delete locally; a revoked copy → forget it locally only. No path may tombstone another member's items.
- (e) Receipt saves stop writing a `PurchaseHistory` row per line item. `PurchaseHistory` is redefined as check-off history only; unchecking an item undoes its record rather than leaving a stale entry.
- (f) No-op toggles are removed rather than wired up: "Trip Suggestions", "Household Spending", and the no-op "Convert" swipe action — each was dead UI promising behavior the app never delivered.
- (g) Backend changes (all G-* items) are staged as migrations and tests only; nothing is deployed to the live Supabase project by this run.
- (h) Open Food Facts search uses `uk.openfoodfacts.org/cgi/search.pl` without country-tag params, because the tag-filtered endpoint returns HTTP 503 to anonymous clients.
- (i) Stale Live Activity cleanup runs on first foreground activation rather than in `didFinishLaunching`, because a `LiveActivityIntent` can relaunch the app in the background, where cleanup would run before there's anything to clean up.
- (j) Location fix is requested when Shopping Mode opens rather than on every launch/foreground, to save battery.
- (k) CloudKit duplicate dedup (A-02): survivor = earliest `createdAt` with stable tie-breaks; a 1-hour forced full pull runs on touched lists afterward to self-heal cross-device double-deletion windows.
- (l) Accepted risks carried forward rather than fixed: multi-day all-day calendar events still count as trips; 4-character emoji prefix threshold, not 3; A-02 dedup re-parenting may still pick a stale copy in rare CloudKit-lag windows; an owner deleting a shared list soft-deletes the old server row rather than hard-deleting it; the backend default-privilege revoke (G-01) covers postgres-owned tables only, the ROLLOUT post-check catches any others; old `/functions/v1/join` links redirect through the website rather than being fully retired.
- (m) Backup change-detection uses a per-account SHA-256 fingerprint of the rows actually sent, not timestamps — timestamps alone missed many real edits.
- (n) Server-side text-length bounds (G-12) are counted in Unicode scalars to match Postgres `char_length`; client-side truncation cuts on Character (grapheme cluster) boundaries.
- (o) Emoji/category catalog conflicts (C-17) resolve by the catalog's own precedence, not alphabetical/first-match: e.g. Biscuits → 🍪 (UK usage), and the more specific aisle wins when two entries could both apply.
- (p) Legacy receipt-derived `PurchaseHistory` rows (pre-dating decision e) are filtered out of suggestions, not deleted — no user data is destroyed by this run.
- (q) Template start/save actions (B-17) are grouped into one control only when both actions actually apply to the current list; otherwise they stay separate.
- (r) The app's own account-lifecycle refusals surface as a dedicated `SupabaseError.accountLifecycle` case shown verbatim; a plain server HTTP 409 still shows with its "Supabase error 409:" prefix so the two remain distinguishable.
- (s) A usage-limit interruption mid-cycle-2 was resumed from the exact working tree with no lost work — builders picked back up where they left off rather than restarting the cycle.

---

## Previous run record (2026-09-26 production review, condensed)

**Verdict: FAIL — release blocked** at the time. Candidate build 15 fixed a main-thread SwiftData cast crash in `SharedListSyncEngine.handleDidSave` (root cause: UUID-matched device symbolication of the build-14 SIGABRT) plus bounded lifecycle/arithmetic defenses; passed 133 unit tests/25 suites and all 4 final UI cases; dev-signed Release archive passed all 4 bundle checks. Reference commits: code/Swift verification `f06cbfe`; previous baseline `f4ba6e0` (Swift `389c5f0`; backend `7318062`/`db22629`; website `8de05b0`). Full detail: `VERIFICATION.md`, `verdict.json`, `docs/review/crash-fix-2026-09-26.md`.

Work completed that pass: substantive test coverage, shopping-order/sync-concurrency fixes, opt-in Photos scanning, currency/unit fixes, receipt/sharing hardening, account isolation + legacy recovery, resumable Apple-confirmed deletion, transactional companion queues, ordered Watch delivery, recovered DB bootstrap/schema, pinned Edge dependencies, a restored public website, and a closed SECURITY DEFINER policy-bypass (guarded migration, 23-test backend run).

Not done that pass, and unaffected by cycles 1–3 above — still open: App Store distribution signing (no usable Xcode account/token or iOS Distribution certificate), server-only Apple revocation credentials, staged backend migrations awaiting live deploy, CloudKit management authorization, real-device/multi-user integration evidence, GitHub workflow authorization + remote CI, administrator-owned release controls, release URL/hosting configuration.
