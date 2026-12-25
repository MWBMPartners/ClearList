# ClearList for Android: build plan

**Goal:** a native Android app that is the same product as the iOS ClearList app (`ios/` in this repository). It has the same features, the same look in all five styles, and the same words. It shares the same Supabase backend, so an iPhone user and an Android user can keep one shared list together in real time.

**Definition of done:**
1. Every row in [§6 Parity matrix](#6-parity-matrix) is ✅. Each row ends ❌ only where Android has no equivalent; those are listed in §6.3 with the reason and what replaces it.
2. The cross-platform acceptance checklist (§8.3) passes on a real iPhone and a real Android phone sharing a list.
3. Play Store release requirements (§9) are met.

Reference documents in this folder. Read them before touching the matching area:

| Doc | What it pins |
|---|---|
| [docs/API_CONTRACT.md](docs/API_CONTRACT.md) | Every request the iOS client makes: tables, columns, bounds, RPCs, Edge functions, realtime frames, headers |
| [docs/SYNC_SPEC.md](docs/SYNC_SPEC.md) | The shared-list sync algorithm (journals, three-way merge, cursors, tombstones) and **every iOS sync test to port 1:1** |
| [docs/IOS_FEATURE_INVENTORY.md](docs/IOS_FEATURE_INVENTORY.md) | Every screen, control, string, style token, model, enum, setting and platform integration in the iOS app |
| [STATUS.md](STATUS.md) | Live progress: the task list the build loop works through |
| [CLAUDE.md](CLAUDE.md) | Conventions for anyone (human or Claude) working on the Android app |

The iOS source of truth is `ios/Clearlist/*.swift` and `supabase/`, in this repository. When the Android docs and the iOS code disagree, **the iOS code wins**: update the doc in the same change.

---

## 1. Principles

1. **Interop first.** Anything another device reads must match iOS byte for byte. That covers rows, PATCH bodies, timestamps, id casing, text bounds, merge outcomes and push registration. Shared lists must converge between iPhone and Android, and neither may undo the other's edits. This is tested, not assumed (§8).
2. **Port the tests, not just the code.** SYNC_SPEC §9 lists ~150 iOS test cases that pin sync behaviour. Each one gets a Kotlin twin with the same name (camelCase → backticked sentence). A behaviour isn't done until its twin passes.
3. **Same product, Android manners.** Keep the iOS layout, wording, colours, fonts, spacing, animation timings and all five styles. Use Android conventions where users expect them: system back and predictive back, edge-to-edge, Material ripple on touch, Android share sheet, notification channels, runtime permissions, and Dynamic Color off by default (the app has its own styles).
4. **Pure logic stays pure.** Everything that doesn't need Android lives in plain Kotlin/JVM modules, so it builds and tests anywhere (including CI without an Android SDK). This covers the domain model, bounds, merge, journals, cursors, REST and realtime protocol, invite parsing, list kinds, the item catalog, packing generator, CSV export, analytics maths and route learning.
5. **Small, verified steps.** Each change compiles, has tests, and leaves the app runnable. Never commit a failing build to the working branch.

---

## 2. Architecture

### 2.1 Modules

```
android/
├─ build-logic/                 Gradle convention plugins (kotlin-jvm, android-library, compose, hilt)
├─ core/
│  ├─ model/        (JVM)       Entities and enums mirroring SwiftData models: ListType, AisleCategory, ItemUnit, roles…
│  ├─ common/       (JVM)       ServerBounds, timestamps, UUID/case rules, Result types, clock abstraction
│  ├─ catalog/      (JVM)       335-entry item catalog, list kinds (36), keyword matching, emoji rules, suggestion bank
│  ├─ sync/         (JVM)       SyncedItemFields, three-way merge, OfflineItemJournal, ListMetadataJournal,
│  │                            SerialItemPushCoordinator, SharedPullCursor, CoalescingRunner, ListSubscriberCounts,
│  │                            SharedCopyDeduplicator (if needed), attribution, alert batching (ListAlerts)
│  ├─ network/      (JVM)       OkHttp client: auth (token, refresh coalescing), PostgREST calls exactly as API_CONTRACT §5,
│  │                            RPCs, Edge functions, Phoenix realtime client over OkHttp WebSocket (heartbeat, join_ref,
│  │                            backoff 1-2-4-8-16-30), presence
│  ├─ features-logic/ (JVM)     Packing generator, travel detection parser, recipe JSON-LD parser, receipt OCR parser,
│  │                            CSV/text export, analytics aggregations, aisle-route learning, share-out/take-turns,
│  │                            budget suggestion, frequently-bought-together, quantity suggestions
│  ├─ database/     (Android)   Room: entities, DAOs, migrations; scope-aware (accountScope, id) keys
│  ├─ data/         (JVM)       SharedListSyncEngine (the orchestrator) over store interfaces that :core:database implements;
│  │                            repositories binding Room ⇄ engine ⇄ network. JVM so the engine is tested without an SDK.
│  ├─ wear/         (JVM)       The phone ⇄ watch wire format (snapshot, queued ticks, answers), the watch's ordered queue
│  │                            and its session logic (iOS WatchConnectivity); :app and :wear both build on it.
│  ├─ datastore/    (Android)   Preferences (settings keys mirror iOS `clearlist.*`), encrypted secrets (Tink)
│  ├─ designsystem/ (Android)   Theme tokens for the 5 styles, fonts, AppFont (.app/.appNumber), components:
│  │                            ListMarker, ItemRow, CheckboxButton, ConfettiView, chips (glassPill), StyleTabBar,
│  │                            StyleSectionTitle, swipe-action row, sheets, toasts/undo bar, countdown pill
│  └─ platform/     (Android)   Notifications/channels, FCM, alarms/WorkManager, geofencing, calendar, speech,
│                               camera/ML Kit, haptics, shake detector, keep-screen-on
├─ feature/                     (Android, Compose) one module per area:
│  auth, home, newlist, listdetail, itemdetail, shopping, sharing, event, schedule, archive,
│  receipts, analytics, settings, loyalty, household, stores, recipes, travel, export
├─ app/                         Single Activity, NavHost, Hilt app, deep links/App Links, start-up pipeline
├─ compat/                      (Android, never shipped) the JVM modules as the app runs them on ART:
│  lint                         their sources compiled once more as an Android library at minSdk 26, for Android lint
│  device                       their test classes on a device or emulator (`connectedDebugAndroidTest`)
├─ baselineprofile/             (Android test, never shipped) the app's baseline profile and start-up benchmarks,
│                               run on a device (docs/PERFORMANCE.md)
├─ widget/                      Glance widget (small/medium/large) + config activity
├─ wear/                        Wear OS companion app and Tile (same applicationId; Wear OS release track)
└─ docs/
```

**Build switch:** Android modules (`:core:database` and everything Android) are included only when an SDK is present (`local.properties` `sdk.dir`, `ANDROID_HOME`, or `-Pclearlist.android=true`). Without one, `./gradlew test` still builds and tests every JVM module. This keeps the sync logic verifiable in environments without the Android SDK.

### 2.2 Stack

Pin exact versions in `gradle/libs.versions.toml` at bootstrap. Use the latest stable releases at that time, and record them in STATUS.md.

| Concern | Choice | Why |
|---|---|---|
| Language/UI | Kotlin 2.x, Jetpack Compose (BOM), Material3 as a base only | Native; Compose maps cleanly from SwiftUI |
| DI | Hilt (KSP) | Standard, testable |
| Navigation | Navigation Compose (type-safe routes) | Two tabs with independent back stacks, deep links |
| Local DB | Room (KSP), WAL | Mirrors SwiftData models; Flow queries |
| Prefs | DataStore Preferences, a file per account scope for sync state; secrets (session, invite tokens, the Anthropic key) sealed by Tink with a key in the Android Keystore, outside backups | iOS Keychain/UserDefaults equivalents |
| Network | **Own thin client on OkHttp + kotlinx.serialization**, not supabase-kt | API_CONTRACT needs exact Prefer headers, keyset paging, raw timestamp strings and explicit nulls. iOS also hand-rolls this. A thin client is fully testable with MockWebServer. |
| Realtime | Own Phoenix v1 client on OkHttp WebSocket | Same reason; must reproduce join_ref handling, heartbeat and backoff exactly (SYNC_SPEC §2.7) |
| Background | WorkManager (sync flush, periodic refresh, receipt scan, widget refresh); AlarmManager for exact reminders | |
| Auth | Credential Manager + Google ID (`signInWithIdToken` Google), the only sign-in on Android | Owner decision 2026-11-06: no Sign in with Apple on Android (§6.3) |
| Push | Firebase Cloud Messaging | Backend `list-notify` already sends FCM (ClearList PR #3) |
| Camera/ML | CameraX, ML Kit Text Recognition v2, ML Kit Barcode Scanning | On-device, like Vision |
| Speech | `SpeechRecognizer` (on-device where available) | Like SFSpeechRecognizer |
| Charts | Vico (Compose) | Line/area/bar/donut equivalents of Swift Charts |
| Barcodes (display) | ZXing core for Code128/QR; EAN-13 ported from iOS module tables | Scanners must accept them |
| Emoji picker | `androidx.emoji2:emoji2-emojipicker` | Android can't force the emoji keyboard |
| Images | Coil | |
| Reorder | Compose `LazyColumn` + a reorderable helper | Drag within an aisle |
| Widgets | Jetpack Glance | Interactive large widget |
| Wear | Compose for Wear OS + Data Layer API | Watch parity |
| Tests | JUnit, kotlinx-coroutines-test, Turbine, MockWebServer, Robolectric, Compose UI test, Roborazzi (screenshots) | |

**SDK levels:** minSdk 26, target/compileSdk = latest stable (36 at the time of writing). Package / applicationId: `ltd.mwbmpartners.clearlist`.

### 2.3 Data and accounts

- **Shared lists:** Room is the working copy and Supabase is the source of truth, exactly as SYNC_SPEC describes. Local keys are `(accountScope, id)`, so two accounts' copies of one list never collide (SYNC_SPEC §1.2).
- **Personal lists:**
  - **V1:** stored in Room only, plus the same write-only Supabase backup iOS performs (API_CONTRACT §8), so nothing is lost if the phone is lost.
  - **V2 (owner decision, §10):** restore and two-way sync of personal lists across a user's own devices via Supabase. iOS doesn't do this today (it uses iCloud), so it needs a backend and iOS change first.
- **Account lifecycle:** account leases and generations; nothing from an old account may touch a new one (SYNC_SPEC §2.12).
- **Backups:** Auto Backup and device transfer carry `clearlist.db` and the backed-up settings only (what iOS restores through iCloud). Sync state and secrets never leave the device; a restored install drops its shared copies before anything reads them, and they come back from Supabase after sign-in (STATUS M5d).
- **No companion inbox:** the widget, share target and shortcuts run in the app process and write through repositories. Only Wear OS toggles need the idempotent queue (operation IDs).

### 2.4 Design system

The five styles are **Native, Ledger, Tint, Soft and Compact**. Each has colour tokens (light and dark), corner radii, chip shape, add-bar shape, header layout, row layout and tab bar. They are encoded once in `:core:designsystem` as `ClearlistTheme(style, darkMode)`, with values copied from `UtilitiesTheme.swift` / `UtilitiesStyle.swift` (IOS_FEATURE_INVENTORY §3).

- **Fonts:** bundle the same font files as iOS (`ios/Clearlist/Fonts/`), after checking their licences permit redistribution on Android.
- **Icons:** SF Symbols map to Material Symbols (IOS_FEATURE_INVENTORY §3.12). Where no good match exists, draw a vector that matches the SF glyph's meaning. Apple's SF Symbols licence does not allow shipping SF Symbols on Android.
- **Motion:** iOS spring(response, damping) maps to Compose `spring(dampingRatio = damping, stiffness = (2π/response)²)`. All durations come from the inventory.
- **Haptics:** the inventory's light/medium/success/warning table maps to `HapticFeedbackConstants`.
- **Every screen has a screenshot test in all 5 styles × light/dark** (Roborazzi). PRs show them next to the iOS reference screenshots, so a reviewer can compare.

---

## 3. Server contract (summary)

Full detail is in API_CONTRACT.md. The key points are:

- **Project:** `https://awflqeelefizohkgcopn.supabase.co` with the public anon key (RLS enforces access). The service-role key never goes in the app.
- **Ids:** send lowercase UUIDs and compare them case-insensitively. Timestamps are sent as whole-second UTC `…Z`. Received timestamps are microsecond offsets.
- **Item writes:**
  - With no baseline: full upsert `POST list_items` with `Prefer: resolution=merge-duplicates`.
  - Otherwise: field PATCH `?id=eq.X&deleted_at=is.null&select=id` with `return=representation`. If no row comes back, fall back to the upsert.
  - Never send `deleted_at`, `updated_at`, `created_at`, `version` or `last_modified_*`.
- **Grouped columns:** `(is_checked, checked_by, checked_at)` and `(assignee_id, assignee_name)` are always sent together.
- **Pull:** `updated_at=gt.<floor-second>`, keyset paging `(updated_at, id)` of 500, collect every page before applying anything. The cursor advances only from completed pulls.
- **Realtime:** one channel `realtime:coop:<list>` per open list, with 4 postgres bindings, presence `{name, shopping, user_id}`, a heartbeat every 25 s, and echo suppression by `last_modified_by`.
- **Push:**
  - Register with `clearlist_register_push_device(p_token, 'production', 'fcm')`.
  - Create notification channel **`shared_lists`**.
  - Open `data.listID` when tapped.
  - Report through `list-notify` with the iOS batching rules: collected after 90 s or 5 s, given/noted after 20 s, shopping immediately.
- **Invites:** `https://clearl1st.mwbm.io/join?token=` (App Links) and `clearlist://joinList?token=`. Accept with `accept_invite`.
- **Account deletion:** `delete-account` with `{"provider":"google", identityToken, nonce}` (Android accounts are Google accounts).

**Backend prerequisites** (already merged or pending in ClearList PR #3, applied per `supabase/ROLLOUT.md` → Android):
- migration `20261027120000_android_push_devices`;
- FCM secrets;
- the Google provider;
- `GOOGLE_CLIENT_IDS`;
- `assetlinks.json` (needs the Play signing SHA-256).

---

## 4. Milestones

Each milestone ends with: all tests green, the app runnable, STATUS.md updated, and a PR or PR update with screenshots. Later milestones may start once their dependencies are done. M2 and M3 can run in parallel with M4.

| # | Milestone | Scope | Acceptance |
|---|---|---|---|
| **M0** | Bootstrap | Gradle (version catalog, convention plugins, Android-optional build switch), JVM modules skeleton, ktlint/detekt, JUnit, CI workflow, README/CLAUDE.md | `./gradlew check` green with and without the SDK |
| **M1** | Domain + bounds | `:core:model`, `:core:common`: every enum with raw values; ServerBounds (grapheme-safe scalar cutting); timestamp parse/format; id rules; QuantityFormat; currency formatting | Port TimestampParsingTests, Cycle2 ServerBounds, Round2 date-clamp tests |
| **M2** | Catalog + list kinds | 36 list kinds + keyword matching + legacy emoji map; 335-item catalog + aisle classification; suggestion bank; seasonal chips; emoji-shown rules | Unit tests for every rule in inventory §3.10–3.11 |
| **M3** | Sync core (pure) | SyncedItemFields + merge + PATCH/full bodies; SyncedListMetadata; OfflineItemJournal; ListMetadataJournal; SerialItemPushCoordinator; SharedPullCursor; CoalescingRunner; ListSubscriberCounts; CoalescedWrite; ItemAttribution; ListAlerts batching | **All SYNC_SPEC §9 tests in the 9.1–9.9 families ported and passing** |
| **M4** | Network | Auth client (id_token, refresh coalescing and retry rules), PostgREST calls (exact paths/headers), keyset pull, RPCs, Edge functions, error mapping ("Account unavailable"), Phoenix realtime client (frames, join_ref staleness, heartbeat, backoff, token refresh, presence) | MockWebServer tests asserting exact requests for every API_CONTRACT §5 call; PagedPull and RealtimeJoinRef tests ported |
| **M5** | Android shell + DB | Room entities/DAOs for every model (inventory §4); DataStore settings; Hilt; single Activity; two-tab NavHost; style-aware tab bar; deep links; start-up pipeline (seed Groceries, archive ended trips…) | Robolectric DB tests; app launches to empty Home in all 5 styles |
| **M6** | Design system | Theme tokens for 5 styles × light/dark, fonts, components (ListMarker, ItemRow, Checkbox + confetti, chips, section titles, swipe rows, undo bar, toasts, sheets with detents, countdown pill) | Roborazzi screenshots for each component in every style |
| **M7** | Lists & items (personal) | Home (all 5 header/row variants, search, cards, templates, swipe/long-press, undo), New List sheet, List detail (sections, sort, reorder, collected, budget banner, add panel, chips, autocomplete, bulk add, paste detection), Item detail, Emoji picker, Archive, Templates | UI tests per inventory §2.2–2.7, 2.14; screenshot parity set |
| **M8** | Sign-in & sharing | Google sign-in (no Apple on Android, owner decision 2026-11-06), profile/display name prompt, SharedListSyncEngine (Room ⇄ sync core ⇄ network), share/join/leave/stop/delete flows, roles, revocation, members + presence, activity feed, invites (App Links), personal backup | **Cross-platform checklist §8.3 items 1–10 pass** against staging |
| **M9** | Collaboration extras | Assignees, people filter, Share Out, Take Turns, stars on chores, notes alerts, due dates and reminders, events + countdown + RSVPs, mute, FCM push + prefs | Checklist §8.3 items 11–16 |
| **M10** | Shopping | Solo and combined shopping mode, swipe-to-confirm, aisle routing + route learning, basket total, summary/finish, permanent-list trips, keep-screen-on, "Tell everyone", shopping presence, ongoing/Live Update notification | Inventory §2.8–2.9; screenshots |
| **M11** | Receipts & analytics | Receipt scanner (camera/library/PDF), parse-receipt + scan allowance + own-key fallback + ML Kit OCR parser, review/verify, history/detail, Buy Again, FBT, quantity suggestions, nutrition (Open Food Facts + cache), barcode scan, 8 analytics sections, basket tracker, CSV/text export (find-receipts-in-photos is iPhone-only, §6.3) | Parser tests ported; analytics maths unit-tested |
| **M12** | Everything else | Recipes (URL import + share-code link), travel detection (CalendarContract) + packing generator, loyalty cards (barcodes), household, store geofences, voice input, shake to suggest, schedule & reminders, settings (every key), AI & Automation switches, account deletion, offline recovery | Inventory §5 rows all ✅ |
| **M13** | Platform integrations | Glance widget (3 sizes, interactive, countdown), share target, app shortcuts / App Actions, Wear OS app, notification channels polish | Widget + Wear tests |
| **M14** | Release | Accessibility pass (TalkBack labels from inventory §6, font scale 2.0), localisation scaffolding, performance (baseline profiles), privacy policy/data safety form, Play listing, signing, `assetlinks.json` fingerprints sent to the website | Play pre-launch report clean; §9 done |

---

## 5. How the shared-list engine maps

| iOS (`ios/Clearlist/…`) | Android |
|---|---|
| `ServicesSharedListItemMerge.swift` (ServerBounds, SyncedItemFields, ItemAttribution) | `:core:common` `ServerBounds`, `:core:sync` `SyncedItemFields`, `ItemAttribution` |
| `ServicesOfflineItemJournal.swift` | `:core:sync` `OfflineItemJournal`, `SerialItemPushCoordinator` (coroutines + Mutex per item) |
| `ServicesListMetadataJournal.swift` | `:core:sync` `ListMetadataJournal` |
| `ServicesSharedListSyncEngine.swift` | `:core:data` `SharedListSyncEngine` (JVM orchestration over a `SharedListStore` interface that Room implements), with pure parts in `:core:sync` |
| `ServicesRealtimeClient.swift` | `:core:network` `RealtimeClient` |
| `ServicesSupabaseManager.swift` | `:core:network` `SupabaseApi` + `AuthClient` |
| `ServicesListAlerts.swift` | `:core:sync` `ListAlerts` + `:core:platform` FCM |
| `ServicesAccountLifecycle.swift` | `:core:data` `AccountLifecycle` (leases, deletion) |
| UserDefaults `clearlist.coopQueue.<scope>.*` | DataStore files per scope (same semantics; keys may differ) |
| SwiftData save observer | Repository write path calls the engine directly (no observer needed); hot paths as SYNC_SPEC §2.9 |

---

## 6. Parity matrix

Status: ⬜ not started · 🟨 in progress · ✅ done · ❌ no Android equivalent (see §6.3). The live copy is in STATUS.md. This is the starting inventory, grouped by IOS_FEATURE_INVENTORY section.

### 6.1 Screens (inventory §1.2)
⬜ Auth gate / sheet · ⬜ Home · ⬜ New List · ⬜ Settings · ⬜ Archive + detail · ⬜ Buy Again · ⬜ Receipt scanner + review · ⬜ List detail · ⬜ Item detail · ⬜ Emoji picker · ⬜ Image picker · ⬜ Quick-add More · ⬜ Bulk Add · ⬜ OCR scan · ⬜ Barcode scanner · ⬜ Recipe import · ⬜ Shake suggest · ⬜ Combine shopping · ⬜ Shopping (solo) · ⬜ Shopping (combined) · ⬜ Shopping summary · ⬜ Share list · ⬜ Display-name prompt · ⬜ Share Out · ⬜ Event · ⬜ Schedule & Reminders · ⬜ Icon & Colour · ⬜ Activity feed · ⬜ Analytics (8 sections) · ⬜ Export · ⬜ Receipts history + detail · ⬜ Basket tracker + create + detail · ⬜ Currency picker · ⬜ Loyalty cards + add + detail · ⬜ Household + add · ⬜ Store locations · ⬜ AI Shortcuts pack · ⬜ Credits · ⬜ Offline recovery · ⬜ Delete account

### 6.2 Features (inventory §5)
⬜ Lists (5.1) · ⬜ Items (5.2) · ⬜ Aisles + learned routes (5.3) · ⬜ Templates (5.4) · ⬜ Budgets (5.5) · ⬜ Shopping mode (5.6) · ⬜ Receipts (5.7) · ⬜ Barcode (5.8) · ⬜ Nutrition (5.9) · ⬜ Analytics (5.10) · ⬜ Recipes (5.11) · ⬜ Packing/travel (5.12) · ⬜ Loyalty (5.13) · ⬜ Geofences (5.14) · ⬜ Household (5.15) · ⬜ Sharing & collaboration (5.16) · ⬜ Voice (5.17) · ⬜ Siri → shortcuts/App Actions (5.18) · ⬜ Widgets (5.19) · ⬜ Live Activity → Live Update notification (5.20) · ⬜ Share target (5.21) · ⬜ Wear OS (5.22) · ⬜ Settings (5.23) · ⬜ CSV/text export (5.24) · ⬜ AI export (5.25) · ⬜ Auth/account (5.26) · ⬜ Account deletion (5.27) · ⬜ Currency (5.28) · ⬜ Archive/undo/search (5.29) · ⬜ Smart extras (5.30) · ⬜ Notifications (5.31)

### 6.3 Platform substitutions (decided)

| iOS | Android | Note |
|---|---|---|
| Sign in with Apple (native) | Sign in with Google (Credential Manager) only | Owner decision 2026-11-06. Same Supabase backend; an account that signs in only with Apple (made on an iPhone) can't sign in on Android, and nothing on Android offers Apple. Lists shared between an iPhone Apple account and an Android Google account work through the normal sharing flow |
| iCloud (CloudKit) personal sync | Room + Supabase backup (V1) | §2.3, §10. Settings ▸ Data's iCloud Sync row (the iCloud account, or a store opened in memory) has nothing in its place: Room never falls back to memory, and Account's footer says personal data stays on the device |
| APNs | FCM | Backend ready |
| Siri / App Intents spoken replies | App shortcuts + App Actions; the reply shown in an alert (a toast for Start Shopping, which opens the list), not spoken | Best effort; Assistant → Gemini transition; App Actions need Google's review in the Play Console (M13c) |
| Live Activity / Dynamic Island | Ongoing notification; Android 16 Live Updates (ProgressStyle, promoted ongoing) | |
| WidgetKit timer text | Glance + RemoteViews Chronometer for the countdown | |
| Forced emoji keyboard | Emoji2 EmojiPickerView in a sheet | |
| Apple Watch | Wear OS app + Tile | |
| Settings ▸ Features ▸ Find Receipts in Photos and Home's receipt-detected card (ViewsSettingsView.swift:560-569, ViewsHomeView.swift:153-156, :631-680; ServicesReceiptPhotoDetector.swift) | None (❌) | iPhone-only by owner decision (2026-11-06). It reads the photo library itself, which on Android needs `READ_MEDIA_IMAGES`, a permission Google Play keeps for apps whose core function needs broad photo access (PLAY_DATA_SAFETY §8.2). Android has no setting, card, library scan or photo permission; receipts are scanned with the camera, picked one at a time with the system photo picker (no permission) or opened from Files |
| SF Symbols | Material Symbols / custom vectors | Licence |
| App Group inbox | In-process repositories | Simpler |
| Settings ▸ Account's offline recovery: "Older Offline Changes Need Recovery", "Recover Older Queued Changes (n)", "Export Pending Changes (n)" and the Offline Recovery sheet (ViewsSettingsView.swift:201-238, :304-318) | None (❌) | Nothing to recover (M12f). The first row recovers shared copies saved before iOS scoped them to an account (`sharedAccountScope == nil && !legacyRecoveryCompleted`, `AccountDataMigration.recoverLegacyCopies`, ServicesAccountLifecycle.swift:113-146): Android keyed every shared copy by its account from its first build (Room's `(accountScope, id)`, SYNC_SPEC §1.2) and drops a restored install's copies (STATUS M5d), so none can exist. The other two export operations a widget, the Watch, Siri or the share extension queued in the App Group inbox for an unverified or this account (`AppGroupService.quarantinedOperationCount`, `pendingOperationCount`, `export…OperationsData`, UtilitiesAppGroup.swift:743-767): Android's widget and share target write through the app's repositories in its own process (§2.3, the row above), so nothing is ever queued. Settings shows none of the rows; Back Up Unassigned Personal Lists is ported |

---

## 7. Work rules for the build loop

The loop runs `/loop` in a Claude Code session and works through STATUS.md one task per iteration.

1. **Start of iteration:**
   - `git pull`.
   - Read STATUS.md, then the "Next up" task's sections in the three docs.
   - Check the toolchain: is the Android SDK available? Record the answer in STATUS.md.
2. **Pick** the first unchecked task whose dependencies are done. Without an Android SDK, pick the next **JVM-module** task, or write Android code that can only be compiled later. Mark that code `unverified-build` in STATUS.md and never claim it works.
3. **Implement** with tests first for logic. For a port of an iOS test, cite the iOS test name in the KDoc.
4. **Verify:** `./gradlew check` (JVM modules; plus Android modules when an SDK is present). Fix every failure before committing. Never skip, disable or loosen a test to get green.
5. **Commit** on a branch of this repository with a clear message, then push. Keep one draft PR to `main` and update its checklist. The owner merges.
6. **Update STATUS.md:** tick the task, add any follow-ups found, set "Next up", and note blockers and owner decisions needed.
7. **Stop and ask** (end the loop iteration with a question instead of guessing) when:
   - a decision in §10 is needed;
   - a backend change is needed (it goes in `supabase/` and affects the iOS app too);
   - a secret or account is needed;
   - the iOS behaviour is ambiguous.
8. **Never** put secrets in the repo. That includes the service-role key, the Anthropic key, Firebase admin credentials and signing keys. `google-services.json` is supplied per environment (git-ignored); the build must work without it (FCM disabled).

---

## 8. Testing strategy

### 8.1 Automated
- **JVM unit tests** (most logic):
  - every SYNC_SPEC §9 test;
  - API request-shape tests with MockWebServer: exact path, query, headers and JSON, including explicit nulls and absent keys;
  - realtime frame tests;
  - parsers, generators, analytics maths.
- **The JVM tests on ART** (`:compat:device`, `connectedDebugAndroidTest` on a device or emulator): the same test classes, so the JVM modules behave on Android as on the JDK. `:compat:lint` lints their sources at minSdk 26.
- **Robolectric:** Room DAOs and migrations; DataStore; WorkManager workers; notification building.
- **Compose UI tests:** flows from the inventory, using the same testTags as the iOS accessibility identifiers (inventory §6).
- **Screenshot tests (Roborazzi):** every screen × 5 styles × light/dark, plus font scale 1.0 and 2.0 on key screens.
- **Contract fixtures:** JSON fixtures of real server rows (captured from staging, or written from API_CONTRACT). Decoding and merging tests run against them.
- **No test reaches a real server.** `:testing:network-guard` is on every module's test runtime: it resolves only this machine's names, fails the JUnit 5 or Robolectric test that looked up any other (even when the code took the refusal for being offline), and fails the test task if anything else tried. The Hilt test graph's server is a `TestServer` (offline until a test scripts it) and its realtime socket a fake.

### 8.2 Backend-side checks (in `supabase/`)
When Android needs a backend change, add the PGlite / handler tests in `supabase/tests/`, as was done for FCM and Google deletion.

### 8.3 Cross-platform acceptance checklist (manual, iPhone + Android, staging accounts)
1. iPhone shares a list; Android joins via the `https://clearl1st.mwbm.io/join` link (App Link opens the app).
2. Android shares a list; iPhone joins.
3. Add, rename, quantity change, check and uncheck on each side appear on the other within ~1 s while both are open.
4. Both edit **different fields** of one item at the same time: both changes survive on both phones.
5. Android offline: edit 3 items and delete 1; iPhone edits one of those items meanwhile; Android back online. The result matches the merge rules: the delete wins, other edits merge.
6. Owner deletes an item while a member has an unsent edit: the item stays deleted everywhere.
7. Viewer role on Android: no edits possible. Demoted mid-session: unsent edits are dropped and the list re-pulls.
8. Owner stops sharing: the member's copy becomes read-only in Archive (both directions).
9. Member leaves: the list disappears for them, the owner keeps it, and the activity feed shows "left".
10. Text at the bounds: a 1000-character name with an emoji at the boundary is cut identically on both.
11. Assign an item iPhone → Android user: the Android phone gets the push "X gave you …".
12. Android user collects items: the iPhone gets "X collected …" after ~90 s (5 s when done).
13. Notes, due dates, event date/place and RSVPs sync both ways; the countdown matches.
14. Mute a list on Android: no pushes from it.
15. Presence: "X is shopping now" shows on the other device.
16. Account deletion on Android (a Google account): data removed, shared items handed over.

---

## 9. Release requirements (Play)
- Google Play developer account (organisation account recommended: it avoids the 12-tester/14-day closed-test rule for new personal accounts; check current policy).
- App signing via Play App Signing. Send the SHA-256 fingerprints to the website build (`ANDROID_CERT_SHA256`) and the SHA-1s to the Google OAuth Android client.
- Data safety form, privacy policy URL (the website's `/privacy`), in-app and web account deletion. **The answers are in [docs/PLAY_DATA_SAFETY.md](docs/PLAY_DATA_SAFETY.md)** (M14d): each data type with the code that sends it, every manifest permission with its reason (`PlayDataSafetyTest` fails on a new one), the deletion paths, the privacy policy's gaps for Android, and the Play declarations (background location, photos) as owner steps. Settings ▸ About ▸ Privacy Policy links `/privacy` in the app, as Play's User Data policy asks (iOS has the same row since the UI clean-up's pass 4).
  - **Web deletion path (owner step, found in M12e):** Play's account-deletion policy wants a web page, entered in the Play Console's Data safety section, where someone can ask for their account and data to be deleted without the app. The website doesn't have one for Android yet: `/support` and `/privacy` (`web/src/pages/Legal.tsx`) send people to "Settings → Delete account in the iPhone app", or to email only for older email accounts. It needs a page (or `/support` reworded) that names ClearList for Android, says how to delete in the app (Settings ▸ Delete Account) and how to ask by email for any account (from the address linked to it), what is deleted and what is kept (personal lists stay on the device; a non-identifying deletion receipt is kept), and how long it takes. (Android accounts sign in with Google only, so the in-app sheet always confirms with Google; no Apple path is needed.)
- Target the latest API level Play requires; foreground-service and background-location declarations only if used (geofencing needs background location, which needs a justification).
- `POST_NOTIFICATIONS` runtime prompt; exact alarms only if justified (reminders), otherwise inexact.

---

## 10. Owner decisions needed

| # | Decision | Default if not answered |
|---|---|---|
| D1 | Network access for the build environment: allow `dl.google.com` (Android SDK) | JVM-only progress; Android modules marked unverified |
| D2 | CI minutes: run GitHub Actions on PRs, or manual dispatch only (as in ClearList) | Manual dispatch + PR label trigger |
| D3 | Firebase project + `google-services.json`; FCM secrets on Supabase | Push disabled in builds |
| D4 | Google OAuth clients (Web + Android). No Apple Services ID: Android signs in with Google only (owner decision 2026-11-06) | Sign-in screens built; real sign-in blocked |
| D5 | Personal lists: device-only + backup (V1), or cross-device sync (V2, needs iOS work) | V1 |
| D6 | Fonts licence for Android redistribution | Fall back to closest open-licence font |
| D7 | Play Console account type (organisation vs personal) | — |
| D8 | Minimum Android version (proposed 8.0 / API 26) | API 26 |
