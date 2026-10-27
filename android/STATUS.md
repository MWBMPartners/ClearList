# Build status

The build loop's live checklist (see PLAN.md §7). Tick tasks as they land and keep "Next up" accurate.

**Next up:** M2 item catalog: the 335 entries and `EmojiMatchingService.bestMatch` / `CustomEmojiService.resolve` rules (`ServicesEmojiService.swift`, `ServicesCustomEmojiService.swift`)

## Environment
| Check | State |
|---|---|
| JDK | 21 (OpenJDK) |
| Gradle | wrapper 9.8.2 · Kotlin 2.4.21 · JVM target 17 |
| Android SDK | ❌ not available: `dl.google.com` blocked by the session network policy (owner decision D1) |
| Maven Central / Google Maven / Gradle plugin portal | ✅ reachable, but Maven Central answers 429 (rate limit) on cold downloads: rerun with `--max-workers=2` until dependencies are cached |
| GitHub push to MWBMPartners/clearlist-android | ❌ the Claude GitHub App has no access to the repo yet |

## Owner decisions (PLAN.md §10)
- [ ] D1 allow `dl.google.com` · [ ] D2 CI trigger · [ ] D3 Firebase · [ ] D4 OAuth clients + Services ID · [ ] D5 personal-list sync (default V1) · [ ] D6 font licence · [ ] D7 Play account · [ ] D8 minSdk 26

## M0 Bootstrap
- [x] M0.1 Gradle wrapper, `settings.gradle.kts` with the Android-optional switch, version catalog, `build-logic` convention plugins (kotlin-jvm, android-library, android-application, compose)
- [x] M0.2 JVM module skeletons: `core/model`, `core/common`, `core/catalog`, `core/sync`, `core/network`, `core/features-logic`, each with one passing test
- [x] M0.3 ktlint wired into `check` (ktlint_official, 140 columns). **detekt deferred:** stable 1.23.8 targets Kotlin 2.0, and Kotlin 2.4 support is only in 2.0.0-alpha. Add it when 2.0 is stable.
- [x] M0.4 GitHub Actions workflow: `./gradlew check` on JDK 21; runs on manual dispatch or a `run-ci` PR label (D2 default). Not run yet: no push access.
- [ ] M0.5 README, CLAUDE.md, docs in place; draft PR opened

## M1 Domain + bounds (`core/model`, `core/common`)
- [x] Enums with raw values: ListType, AisleCategory (+ display, emoji, colour, default aisle order), ItemUnit, ShareRole/InviteRole (iOS labels), RsvpStatus (+ summary), ListAlertKind, ActivityAction, PushPlatform, TripType, WeatherCategory, RecurringInterval, NutriScore, NovaGroup. UI-only enums (AppStyle, ShareOutStrategy, TimePeriod) move to their feature milestones.
- [x] ServerBounds: grapheme-safe scalar cutting (1000/10000/200), amounts, quantity, epoch seconds clamp. Grapheme boundaries come from `java.text.BreakIterator`: extended clusters on JDK 20+ and on Android (ICU).
- [x] Timestamps: parse every server form; emit whole-second `Z`
- [x] Id rules: lowercase emit, case-insensitive compare, strict UUID shape
- [x] QuantityFormat (locale-aware, ≤2 decimals, half-even)
- [x] Currency formatting (`UtilitiesCurrency.swift`): symbols, minor digits, locale formatting, strict input parsing, exact penny sums rounded half away from zero (Swift `rounded()`)
- [x] Tests ported: TimestampParsingTests (7/7), ServerBoundsTests.textIsCut…, EpochSecondsCrashTests.nonFiniteAndHugeDates…, plus the clamp rules behind ServerBoundsClampTests. The item- and journal-level versions (ServerBoundsClamp, modelsAreBrought…, JournalNumberSanitising, everySyncPath…, aRemoteCheckedAt…) come with SyncedItemFields in M3.

## M2 Catalog + list kinds (`core/catalog`)
- [x] 36 list kinds (symbol, emoji, type, colour, keywords) + matching rules + legacy emoji map (107), generated from the Swift source; accent presets and type defaults in `core/model`
- [ ] 335-entry item catalog + EmojiMatchingService.bestMatch rules
- [ ] Suggestion bank, seasonal chips, emoji-shown rules, custom emoji mapping semantics

## M3 Sync core (`core/sync`)
- [ ] SyncedItemFields: from-remote, merging, changes (PATCH), fullBodyFields, apply
- [ ] SyncedListMetadata + ListMetadataJournal
- [ ] OfflineItemJournal + SerialItemPushCoordinator
- [ ] SharedPullCursor, CoalescingRunner, ListSubscriberCounts, CoalescedWrite
- [ ] ItemAttribution
- [ ] ListAlerts batching + outcome mapping
- [ ] All SYNC_SPEC §9.1–9.9 tests ported and green

## M4 Network (`core/network`)
- [ ] Auth client (id_token, refresh coalescing, retry-once, 400/401 sign-out)
- [ ] PostgREST calls exactly per API_CONTRACT §5 (MockWebServer shape tests)
- [ ] Keyset pull + PagedPull tests
- [ ] RPCs + Edge functions + error mapping
- [ ] Realtime client + RealtimeJoinRef/backoff tests + presence

## M5–M14
See PLAN.md §4. These get broken into tasks here when M4 is done.

## Unverified Android code
(Code written without an SDK to compile it. Must be built and tested before ticking.)
- none yet

## Log
- 2026-10-27 · iteration 5: M2 list kinds ported with ListIconTests and ListKindTests. Icons keep their SF Symbol name as the shared identity; the design system maps it to Android drawables. 41 tests green.
- 2026-10-27 · iteration 4: M1 complete. CurrencyFormat ported, with CurrencyFormattingTests, CurrencyInputTests, NumericCrashSafetyTests (money) and the moneySum checks. 36 tests green.
- 2026-10-27 · iteration 3: M1 ServerBounds, SupabaseTimestamp, Ids, QuantityFormat ported, with their iOS tests. 25 tests green.
- 2026-10-27 · iteration 2 (cont.): M1 enums copied from `ModelsEnums.swift`/`ViewsShareListSheet.swift`, with every raw value pinned by tests (12 tests green).
- 2026-10-27 · iteration 2: M0.3–M0.4. ktlint in `check`, with its first finding auto-fixed. CI workflow added (manual or labelled).
- 2026-10-27 · iteration 1: M0.1–M0.2. Gradle 9.8.2 + `build-logic` convention plugin `clearlist.kotlin.library` (explicit API, warnings as errors, JVM 17, JUnit 6). Six JVM modules; Android modules gated on SDK presence. `./gradlew check`: 6/6 tests pass.
- 2026-10-27: plan, contract, sync spec and feature inventory written from the iOS source (ClearList `dc33df7`). Backend Android prerequisites in ClearList PR #3.
