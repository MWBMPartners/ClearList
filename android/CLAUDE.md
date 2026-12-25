# ClearList Android: working rules

This app must behave exactly like the iOS app in `../ios/` and sync with it through the same Supabase backend in `../supabase/`. Read PLAN.md first, then the doc for your area:
- `docs/API_CONTRACT.md`: what goes over the wire.
- `docs/SYNC_SPEC.md`: the shared-list algorithm and the iOS tests to port.
- `docs/IOS_FEATURE_INVENTORY.md`: screens, strings, styles, models.

## Non-negotiables
- **The iOS code is the source of truth.** If a doc is wrong, fix the doc in the same change and cite the iOS file:line.
- **Wire format:**
  - Lowercase UUIDs.
  - Whole-second UTC `Z` timestamps when sending.
  - Never send `deleted_at` (except a tombstone), `updated_at`, `created_at`, `version` or `last_modified_*`.
  - Send `(is_checked, checked_by, checked_at)` together, and `(assignee_id, assignee_name)` together.
  - Explicit JSON `null` when clearing a field.
  - Optional columns (`assignee_*`, `due_at`, `event_*`) stay out of full rows until they are set.
- **Bounds:** apply `ServerBounds` before every snapshot or push, and keep the cut values locally, as iOS cuts its own models: a shared list's rows where they're written (`ListRepository`), a backed-up personal list's when the backup snapshots it, any other stored row the engine sends in one transaction with its read (`SharedListStore.updateList`/`updateItem`). Text limits count Unicode scalars and cut at grapheme boundaries.
- **Tests:**
  - A sync behaviour is done only when its ported iOS test passes. Name it after the iOS test.
  - Never skip, disable or weaken a test to get green.
  - No test reaches a real server: `:testing:network-guard` fails one that looks up any host but this machine's. Script the server (a fake `HttpTransport`, MockWebServer, the Hilt graph's `TestServer`) and fake the realtime socket.
- **No secrets in git.** The service-role key, Anthropic key, Firebase admin JSON, keystores and `google-services.json` are all excluded (the last is supplied per environment and git-ignored). The Supabase anon key is public and fine.
- **JVM-module code must also run on ART at minSdk 26**, whose regex (ICU), number and date formats, collation, text breaking and java.* differ from the JDK's the tests run on. `:compat:lint` lints their sources at minSdk 26 (part of `check` with an SDK) and `:compat:device` runs their tests on a device (`connectedDebugAndroidTest`). Give any new regex, locale, formatting, text-breaking, URL or crypto use a JVM test that pins one answer for both, and run it there. Compile regexes with `\d`, `\s`, `\w`, `\b` or case-insensitivity through `UnicodeRegex`.
- **Android SDK may be missing** in some environments. JVM modules must always build and test with `./gradlew check`. Android code that couldn't be compiled goes under "Unverified Android code" in STATUS.md and is never described as working.

## Code style
- Kotlin, `explicitApi()` in library modules.
- Coroutines and Flow. No RxJava.
- Pure logic in JVM modules. Android modules stay thin.
- Comment density and naming follow the surrounding code. Prefer the iOS names for ported types (`SyncedItemFields`, `OfflineItemJournal`, …) so the two codebases can be read side by side.
- UI strings live in `strings.xml`, copied verbatim from iOS.
- testTags match the iOS accessibility identifiers (inventory §6).

## Workflow
- The store identity (`applicationId`) is `ltd.mwbmpartners.clearlist` (docs/decisions/004); the Kotlin packages and namespaces stay `com.mwbm.clearlist`.
- The version is in `version.properties`. `build` only ever goes up (`scripts/play-testing.sh bump`); never set a version in a module's build file.
- Testing releases: docs/PLAY_TESTING.md. `offerV2` in `version.properties` puts V2 in them: not before the server has V2's changes, and such a build is never promoted to production.
- Work on a branch of this repository, with one draft PR to `main`.
- Update STATUS.md in every commit that finishes a task.
- Backend changes go in `../supabase/`, with PGlite / handler tests there. The iOS app uses the same backend, so check it still matches.
