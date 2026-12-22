# ClearList V2 audit: Phase 6 (recipes, meals, cooking) and Phase 7 (trips, where to stay)

Repo /Users/xavim/ClearList-v2 at 83d935562. Read-only: no builds, no tests run. "Verified" = read in source. "Inferred" = judgement or not checked at runtime.
Path prefixes: `i/` = ios/Clearlist/ · `a/` = android/ (core paths are a/core/<m>/src/main/kotlin/com/mwbm/clearlist/core/<m>/…; shortened to the file name after the module) · `s/` = supabase/.

Note on the brief: §9 (BRIEF.md:266) says Android is future scope unless it exists. It exists, so parity is in play (CLAUDE.md: iOS is the reference, Android ports it).

## 1. Recipes

| Requirement | Status (iOS / Android) | Evidence (verified) | Needed change |
|---|---|---|---|
| Recipe model | partial / partial | i/ModelsRecipe.swift:13-29: name, sourceURL, imageURL, servings (String), prepTime/cookTime (display strings), ingredientsJSON and instructionsJSON ([String]), list?. a/model Recipe.kt, a/database entity/RecipeEntity.kt:33-47 (same) | Structured ingredients (amount, unit, name, note, optional), structured steps (duration, attention, dependencies), numeric servings and times, author/licence, a library not tied to one list |
| Recipe library / browse screen | missing / missing | No view queries recipes to show them; only heads-ups (i/ViewsInboxHeadsUp.swift:44), inbox dedupe (i/ServicesInboxApplier.swift:1109-1118) and dup-list re-parenting (i/ServicesSharedListSyncEngine.swift:3777-3781). a/model Recipe.kt doc: "Nothing reads it back yet, on iOS either". a/database dao/RecipeDao.kt:20 observeRecipes has no UI caller | New screens both platforms |
| Lifetime | gap | Cascade-deleted with its list (i/ModelsList.swift:58-59; RecipeEntity.kt FK CASCADE). Inbox-created recipes have NO list (i/ServicesInboxApplier.swift:1120-1125; a/database RoomInboxStores.kt ~60): kept but unreachable (i/ViewsInboxRow.swift:56, i/ViewsInboxSheet.swift:144) | Make list optional link; change delete rule to nullify (data-safety change); surface orphans |
| Import by URL | exists / exists | i/ServicesRecipeImportService.swift:103-175 (JSON-LD only, 5 MB :100, https + public host :67); sheet i/ViewsRecipeImportSheet.swift:328-389; a/features-logic RecipeImport.kt, a/network RecipePageFetcher.kt:55-102,192 (DNS-pinned), a/data RecipeImports.kt | No fallback for pages without JSON-LD; HowToSection nesting not handled (parseInstructions reads text/name only, so section names instead of steps: inferred); HTML entities not decoded on device (server adapter does) |
| Import by share code | partial (read only) / partial | i/ContentView.swift:851 importLinkedRecipe; i/ServicesSupabaseManager.swift:1465-1527; a/network Recipes.kt. Adds ingredients to a list; saves NO Recipe locally (i/ServicesCompanionInbox.swift:262-268). No client creates recipes rows | Publisher path, or retire |
| Import from text / photo | partial (server + inbox, flag-gated) / partial | s/functions/_shared/inbox/adapters/recipe.ts:1-84 (JSON-LD deterministic; text/screenshot by model) → `recipe.create` {title, source_url, servings int, ingredients[], steps[]}; applied i/ServicesInboxApplier.swift:355-385,1106-1129; a/data inbox/InboxApplier.kt:983. No manual "type a recipe" UI. Prod flag state not checked (memory: inbox switch-on pending) | Reuse this as the only AI path; add manual entry and review editor |
| Attribution | partial | sourceURL kept and host shown (i/ViewsRecipeImportSheet.swift ~125); item.recipeSource = recipe NAME only (:364; synced s/…001:206). No author, publisher, licence; no link from item to recipe id | Add author/publisher, recipe id link on items |
| Steps | partial | Flat strings, shown only in import preview (ViewsRecipeImportSheet.swift ~130-147); inbox shows them for review | Structured step model |
| Servings scaling | missing / missing | No scaling code anywhere; no arithmetic chosen. servings is free text ("4-6" possible; server takes a number only if exactly one, recipe.ts `servingsOf`) | New pure engine with shared cross-platform vectors. Use exact rationals/decimal, not Double (precedent: integer-minor BillMath, i/UtilitiesBillMath.swift) |
| Ingredient parsing | missing | Imported line becomes the item name verbatim, quantity 1 "each" (ViewsRecipeImportSheet.swift:355-366). i/UtilitiesTypedAmount.swift parses leading "500g mince"/"2 milk" (units kg,g,lb,oz,L,ml,pack,bunch,dozen; no tsp/tbsp/cup/clove, fractions, ranges) but recipe import does not call it. Android twin: features-logic TypedAmount | Extend a shared ingredient parser; keep original line |
| Unit conversion | missing | ItemUnit is 10 labels (i/ModelsEnums.swift:205-216), no conversion factors found | New conversion table (mass↔mass, volume↔volume only; no density guessing) |
| Ingredient combining | missing | Recipe add always appends new items; add-bar "increment" matches by name and bumps (i/ViewsListDetailView.swift:2015-2025), not unit-aware. i/ModelsCombinedSession.swift:113 merges items across lists for shopping (name-based) | Unit-aware merge proposal; must be a suggestion, never rewrite user items (CLAUDE.md product rule) |
| Allergens / dietary | missing | No allergen or dietary field; HouseholdMember has name/emoji/colour only (i/ModelsHouseholdMember.swift:10-40). Only trip-ai "needs" (never stored as a profile) and Open Food Facts nutrition | New opt-in, per-person, scoped data (health data: special category under GDPR, inferred). Unknown must stay unknown (BRIEF §11 C) |
| Search | missing | No recipe search. Server has trigram/tag indexes (s/…001:490-491) unused | Local search |
| Sharing | partial | Only server `share_code` read path. Recipe is not part of list sharing/sync (only item.recipe_source). Server RLS: read own or is_public (s/…20260408181414:105-109) | Group-scoped recipe sharing needs new tables/policies; public publishing is out of scope (BRIEF §12) |
| Sync ownership | partial | iOS: SwiftData + CloudKit private DB (in schema, i/ClearlistApp.swift:195,205). Android: Room on device only. No Supabase sync/backup of Recipe found. Server `recipes`, `recipe_ingredients`, `recipe_imports` exist (s/…001:450-600; in GDPR export s/…20261218150200:78-81); `recipe_saves` dropped (s/…20260927200000:42-47) | DECIDE source of truth before building. Cross-platform / cooperative cooking cannot use CloudKit; Supabase must own shared recipes |

## 2. Meal planning

| Requirement | Status | Evidence | Needed change |
|---|---|---|---|
| Week plan | missing both | Only a "Meal plan" list kind preset (i/ViewsComponentsListKinds.swift:88; a/catalog ListKind.kt:211) and a shortcut-pack prompt (i/ViewsAIShortcutsPackView.swift:107-114) | New meal-plan entity (date, slot, recipe, servings) |
| Shopping generation | partial | Single recipe → selected lines into one list (i/ViewsRecipeImportSheet.swift:348-389; a/data RecipeImports.add). Server suggestions always `not_on_list`, device re-marks (i/ServicesInboxApplier.swift:1139-1149) | Multi-recipe scaled, combined, reviewable proposal |
| Pantry / stock | missing | Deliberately none: "ClearList has no pantry" (i/UtilitiesInboxChecks.swift:17); InboxApplier.swift:1138 "nothing is ever in the pantry"; s checks recipe_suggestion :438 | Pantry observation (quantity, source, date, confidence); wording must not assert possession |
| Purchase-interval signal | partial (reusable) | PurchaseHistory (i/ModelsPurchaseHistory.swift); record/resolvedDefaults/frequentItems/suggestedItems (i/ServicesPurchaseHistoryService.swift:25,58,126,150); averageDaysBetween (i/ServicesAnalyticsService.swift:210,635); shown i/ViewsItemDetailSheet.swift:616,795. Android has PurchaseHistory entity/DAO | Derive "probably have / probably out" as a confidence-labelled estimate; device-local data, not shared across group members |
| Price estimate with missing-cost data | partial | Item estimatedPrice (ModelsListItem.swift:32), receipts/price history, list budget (ModelsList.swift:113, :373) | Show unknown count; never invent |

## 3. Cooking

| Requirement | Status | Evidence | Needed change |
|---|---|---|---|
| Step-by-step cooking mode | missing both | No view; no deep link/intent (i/UtilitiesDeepLinkRoute.swift:14-43 has add/shop/scan/inbox/review/group/directions) | New |
| Timers | missing as feature | Countdown rendering only (i/ (widget) ClearlistWidget/EventCountdownActivityWidget.swift:92-106, TripNowNextLiveActivity.swift:71); local notification trigger i/ServicesNowNext.swift:191; Android exact alarms core/platform AlarmManagerDueReminderAlarms.kt | Timer engine (absolute end instants, synced), iOS AlarmKit/notifications (check official docs), Android alarms/ongoing notification |
| Live Activities | reusable | Three: shopping (i/ModelsShoppingActivity.swift:14; push-updated i/ServicesShoppingActivityService.swift:63-104; table clearlist_live_activities s/…20261220100000), trip now/next, event countdown. Android AndroidNowNext / AndroidShoppingNotices / AndroidEventCountdown | Cooking activity; shopping's push pipeline is the model for shared state |
| Watch | partial reusable | Watch lists/shopping/chores, outbox (ios/ClearlistWatch Watch App/WatchOutbox.swift); Wear module android/wear. No steps/timers | Current step + timer payload |
| Shared cooking state | missing | Realtime client + offline journal + merge exist (i/ServicesRealtimeClient.swift, ServicesOfflineItemJournal.swift, ServicesSharedListItemMerge.swift; a/core/sync) ; presence in realtime | New session/step-state tables with per-row revision and idempotent writes |
| Assignments | exists (items) | item assignedTo/assignedToUserID/dueDate (ModelsListItem.swift:37-42); AssignablePerson, ShareOut strategies, takeTurns (i/ServicesListAssignments.swift:87,245,277); push (list-notify); a/features-logic ListAssignments.kt, AssignablePerson.kt | Reuse for step owners; suggestions only |
| Prep dependency graph / solver | missing | No dependsOn/blockedBy anywhere. Closest: trip-ai scheduler (s/functions/trip-ai/schedule.ts:273, pure, deterministic, places around fixed items with buffers) and items' startAt/durationMinutes (ModelsListItem.swift:68-72) | New backwards-from-serve-time solver (active vs passive time, oven/hob/cook capacity); pure + shared vectors. Don't reuse plan fields by putting steps into trip lists |
| Overdue / never "ready on timer alone" | missing | — | Explicit human confirm state |

## 4. Trips

| Requirement | Status (both unless said) | Evidence | Needed change |
|---|---|---|---|
| Tree | exists | 3 levels (trip/stop/sub-stop), max 50 lists, one owner (i/ModelsTrip.swift:21-30,81-200; s/…20261107150000_trips.sql; a/features-logic TripTree.kt) | Keep within limits; only owner shapes tree |
| Trip hub | exists | ViewsTripRootView/Overview/Day, StopAgenda; a/feature/trip | Extend |
| Itinerary / plan fields | exists | start/end/duration/day/place/bookingRef/cost+currency/travel mode (s/…trips.sql list_items columns; ModelsListItem.swift:68-89) | — |
| Constraints (fixed/flexible, opening hours, cancel-by) | partial | Only timed vs untimed and ≥12 h = stay (trip-ai/schedule.ts header, limits.ts:54-55). No cancellation deadline, lock flag, check-in window, opening hours | Additive columns; BRIEF journey B needs a cancellation deadline |
| Bookings import | exists | i/UtilitiesBookingImport.swift:19 (flight…hotel,car,event,restaurant), ServicesBookingImportService.swift:386; hotel stays = two plans "Check in:/Check out:" (TripStay :1101-1150); parse-receipt booking mode; a BookingImport.kt | Stay is inferred from name prefix: fragile; consider a typed stay record |
| Amendments / cancellations, preserve edits | exists (inbox, flag-gated) | s/…/inbox/reconcile.ts:1-13; contract.ts:294,341 (never auto; cancel marks, never deletes); i/ServicesInboxReconcile.swift; a/data inbox/InboxReconcile.kt. Manual import only de-duplicates (BookingImport.swift:932-950) | Reuse; add to trip screen; verify journey B end to end |
| Scheduling engines | partial (reusable) | DayOptimise order solver (i/UtilitiesDayOptimise.swift:40-270; vectors OptimiseVectors.json; a DayOptimise.kt); trip-ai scheduler (server, pure) | DayOptimise: untimed only, one day, one stop |
| Routing / travel times | exists | iOS MapKit MKDirections behind TravelETAProviding (i/ServicesTravelETA.swift:37,42); cache 24 h fresh/7 d (:86-90); Android + server via Apple Maps Server API (s/functions/places/index.ts; a TravelMatrix.kt); straight-line estimate fallback (UtilitiesDayOptimise.swift:348-375; schedule.ts FALLBACK_MINUTES :29) | Good provider adapter already; no timetable/fares/flights provider |
| Budgets | partial | Per-plan costMinor+currency; bills, balances, FX on trips (i/UtilitiesTripBills.swift); list budget Double (ModelsList.swift:113). No trip budget UI found in Trip overview/root views | Trip budget roll-up (minor units + currency), unknowns shown |
| Saved places | partial | Place on items/lists only (i/ModelsPlace.swift:17-23); "Ideas" = untimed plans; no saved-places library, category, priority | Add priority/category on idea plans (needed for base optimisation) |
| Map | exists | iOS MapKit day map (ViewsDayMapSheet); Android MapLibre + OpenFreeMap (M9a design §3.1; MapLibreDayMap.kt). Day level only | Trip-level map of bases/places |
| Time zones | exists | TripTree.zone (ModelsTrip.swift ~150-170), UtilitiesTripZone.swift, a TripTime/TripZoneText.kt; server schedule.ts:81-127 | Reuse |
| Votes | exists | plan_votes (s/…20261107190000:21-51), i/ServicesSharedVotes.swift; trip_ai_votes (s/…20261216150000:515) | Option voting for stay choices needs a new target or reuse of idea plans |
| Templates / cloning | missing for trips | Lists have isTemplate (i/ViewsHomeView.swift:1536); makeTrip refuses templates (ModelsTrip.swift:210) and import excludes them | Clone-tree with date shift, strip bookingRef/cost/assignees/votes |
| trip-ai | exists (server + both clients) | s/functions/trip-ai/index.ts header: consent, questions, generate, accept, edit; model limits.ts:13; caps limits.ts:20-41 (10 stops, 7 days, 16 candidates, 48 Apple calls); server switch off/beta/on; tables s/…20261216150000 (trip_admins, consents, runs, suggestions, votes). Prod switch state not checked | Reuse drafts→review→accept pattern; do not add a second |
| Calendar export | exists | .ics share: i/ServicesTripCalendarExport.swift, a TripCalendarShare.kt | — |

## 5. Where to stay

| Requirement | Status | Evidence | Needed change |
|---|---|---|---|
| Base optimisation / clustering / 1-2-3 base comparison | missing | No accommodation choice code. Nearest primitives: F8 "hotel is near which stop" (i/UtilitiesBookingImport.swift:642-660), TripStay legs by distance (:1150-1200), stay = day base (trip-ai/schedule.ts header; planner.ts:41 anchorOf), TravelEstimate, matrix batching | New pure engine: cluster saved places by travel time, k=1..3, transfer-day penalty; shared vectors |
| Place data | partial | name, address, lat/lng, Apple Maps id, time zone ONLY (i/ModelsPlace.swift:17-23). No opening hours, price, rating, category, availability: "Opening hours not checked" (i/UtilitiesTripAIText.swift:20); M9a design §4.5 (:1205-1213) | Manual entry of hours/prices with provenance; no live accommodation data |
| Source / licence limits | constraint | Apple only (MapKit on iOS; Apple Maps Server via `places`), no Google. Caches 24 h; quotas: places 30/min,240/h,1000/day, eta 20/120/600, global 20,000/day (places/index.ts header). Owner confirmation of Apple caching/storage terms still listed open (docs/plans/designs/M4-places-weather.md:1426,1662,1715). Google rejected for billing (M9a §3.1) | INFERRED, needs check: Android shows Apple-sourced coordinates on an OSM/MapLibre map; confirm Apple terms allow it before building a bigger map feature. OpenFreeMap terms re-check at release |
| Manual / no-provider fallback | partial | Straight-line estimate exists; functions answer 503 *_unconfigured and apps hide features | Engine must run on estimates, labelled |

## 6. Calendar access

| Platform | Status | Evidence | Needed |
|---|---|---|---|
| iOS | full access, read only in use | requestFullAccessToEvents (i/ServicesTravelDetectionService.swift:32-41); NSCalendars(FullAccess)UsageDescription i/Info.plist:24-27 (trip detection only). No event writes found | Availability checks (dinner party/trip) need updated purpose string + separate consent; write via .ics today |
| Android | read only | READ_CALENDAR (a/platform AndroidManifest.xml:37), AndroidCalendarEvents.kt:18-106. No WRITE_CALENDAR | Same |

## 7. PR #40 `cursor/ios-recipe-ssrf-639a` (draft, mergeable, checks UNSTABLE: one FAILURE status)

Files: i/ServicesRecipeImportService.swift, new i/UtilitiesPublicAddress.swift, i/ViewsRecipeImportSheet.swift (image URL gate only), tests, docs/TEAM_STATUS.md.
- Adds DNS-resolved IP checks on every hop, streaming 5 MB cap, 16 redirects, `previewImageURL`; marks ParsedRecipe/RecipeImportError/parsers `nonisolated`. Parsing behaviour unchanged.
- Overlap: any Phase 6 work on the import service or sheet will conflict (large rewrite of the fetch half). Land or rebase on #40 first; keep parsing/model work in new files.
- Behaviour change: single-label hosts now rejected. Residual DNS rebinding stated in the PR (URLSession cannot pin).
- i/ServicesLinkPreviewService.swift:676 keeps its own copy of the older guard (not in the PR's files). Server has its own safe fetcher s/functions/_shared/safe-fetch.
- The PR body says it was checked on Linux; no Xcode test run verified here.

## 8. Schema and migration constraints

| Area | Verified facts | Implication |
|---|---|---|
| SwiftData | Single unversioned Schema, no VersionedSchema/SchemaMigrationPlan (i/ClearlistApp.swift:176-208); CloudKit `.automatic` with local then in-memory fallback (:217-240) | Additive only: every property defaulted/optional, to-many optional, no unique, no drops/renames (PROJECT.md:42; ModelsList.swift:22 comment). New record types/fields need CloudKit Production schema deploy (ModelsListItem.swift:25-26): owner step. Brief's "interrupted upgrade/rollback" testing has no existing harness (inferred) |
| Room | VERSION 10 (a/database ClearlistDatabase.kt:133), exported schemas 1-10, explicit Migration(n-1,n) with data tests, never destructive (ClearlistMigrations.kt:9-12) | Each new entity = v11+ migration + test |
| Supabase | No pantry, meal plan, cooking, timer, stay-option or trip-template tables. recipes/recipe_ingredients/recipe_imports exist but are v1 "future Recipe app" shape (no steps table, no group scope, public-read flag) | New additive migrations, RLS + grants per table, "clearlist: active account" restrictive policy (pattern s/…plan_votes:49), account deletion + GDPR export (s/…20261218150200) coverage, realtime publication, server flags, PGlite tests, android/docs/API_CONTRACT.md |
| Old clients | Trip tree/plan columns added additively; older apps never send them (trips.sql header) | Same rule for new columns; cooking/meal data in new tables, not new meanings on list_items |
| Deploy | Production changes need owner approval; GitHub CI not used (memory) | Local verification only |

## Not verified
Runtime behaviour; production flag/switch states (inbox, trip-ai); HowToSection parsing outcome; Apple terms; whether personal Supabase backup omits recipes beyond a grep; Android UI for inbox recipe review beyond InboxSheetModel.
