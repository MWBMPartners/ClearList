# V2 Phase 1 shell audit (read-only; repo /Users/xavim/ClearList-v2 @ 83d935562)

Path shorthands: I = ios/Clearlist/, A = android/, S = A app/src/main/kotlin/com/mwbm/clearlist/shell/
Verification: everything with a file:line was READ (some via grep hit only). "INFERRED" marks judgement. No builds or tests run.

## 0. Naming trap (read first)
- iOS `HomeView` (I ViewsHomeView.swift:14) and Android `HomeScreen`/`HomeRoute`/`feature:home` are the **Lists** screen. The V2 Home needs another name (e.g. `TodayHomeView` / `DashboardRoute`). INFERRED recommendation.

## 1. Current shell

### iOS
- Root: I ClearlistApp.swift:268 `ContentView()` behind the auth gate; `.id(supabase.accountGeneration)` remounts on account change (state resets).
- Two tabs, Int selection: I ContentView.swift:32 `selectedTab = 0`, :73 `TabView`, :74-76 HomeView tag 0 "Lists", :77-87 `NavigationStack { AnalyticsView }` tag 1.
- Native style uses the system bar; Ledger/Tint/Soft/Compact hide it (`styleTabBarVisibility`, ViewsComponentsStyleKit.swift:222) and draw `StyleTabBar` (:17).
- **Two tabs are hard-coded**: StyleKit.swift:21 `tabs` array, `ForEach(0..<2)` at :65,:121,:140,:172. Side rail (iPhone Duo): ViewsComponentsVerticalBars.swift:140 `StyleRailTabs{selection: Binding<Int>}`, :212 `tabItems`, `0..<2` at :272,:295,:309,:331. StyleTabBar also hosts "New list" (Lists only). Three tabs need layout checks: Soft pill + plus, Ledger words + capsule, Duo rail height.
- Lists is a `NavigationSplitView` (ViewsHomeView.swift ~:235, sidebar + detail with its own `NavigationStack`). Selection is `@State selectedList`, not a `NavigationPath`. `.environment(\.styleRailTabs…)` is passed into the detail column; ViewsListDetailView.swift:536 toggles system tab bar visibility beside lists.
- Navigation paths: no typed routes or per-tab path. Analytics pushes with plain `NavigationLink`s.
- State restoration: none (no SceneStorage / NSUserActivity restoration found). Cold launch = Lists tab.
- Account startup, scenePhase, queues, link handling and alerts are all modifiers on ContentView's TabView (ContentView.swift ~:90-280). A V2 shell must keep them: swap only the TabView.

### iOS routing into the shell
- `onOpenURL` / universal link -> ContentView.swift:651 `handleDeepLink`: first `DeepLinkRoute.parse` (UtilitiesDeepLinkRoute.swift:12-49: add, shop, review, scan, inbox, group, directions) -> :701 `handleRoute`; else `LinkWriteGate`/`LinkIntake.parse` (IncomingLink.swift:186: joinList, additems, list, recipe).
- **All routes resolve through the Lists screen.** They write `clearlist.openListID` / `openReceiptScanner` / `openInboxRequest` / `openSettingsRequest`; the consumers live in HomeView (ViewsHomeView.swift:175-181, `.onChange` ~:425-442, `openRequestedList` :1596). ContentView.swift:246 and scan/inbox cases force `selectedTab = 0`. If Lists moves to index 1, or V2 Home is first and HomeView is not yet mounted, these silently break unless the tab is selected (or consumers are hoisted). `.task(id: openListID)` expires a request after 30 s, and also lives in HomeView.
- Sheets owned by HomeView: Settings (:398), Inbox (:409), New list, Archive, Buy Again, receipt scanner. V2 Home header needs Settings + Inbox, so hoist them to the shell or duplicate.
- Group link: ContentView.swift ~:715 sets openListID = group id, so the group opens in the Lists detail column (not a Groups tab).
- Notifications: AppDelegate `didReceive` -> `AlertRoute.store` (ClearlistApp.swift:97-126) or `InboxNotifyRoute.store`; same UserDefaults keys.
- Controls/App Intents: AppIntentsControlIntents.swift:20 and AppIntentsStartShoppingIntent.swift:26 write `clearlist.openListID`. SaveToClearList sets openSettingsRequest. **No intent/shortcut opens Analytics** (the five "Analytics"-category intents only return data).
- Widgets: links are clearlist://list, add, review, group, inbox, directions, or bare `clearlist://` (TodayWidget.swift:169…; parses to nothing = opens app on default tab; with a Home start preference it lands on Home). No widget or Watch link to Analytics.
- Account switch clears open-request keys (ServicesSupabaseManager.swift ~:893).
- DEBUG: `-ClearlistGallery analytics` sets selectedTab=1 (ContentView.swift:115).

### Android
- S/ShellRoutes.kt:16-60 type-safe routes; :63-70 `enum ShellTab { LISTS(ListsTab, HomeRoute), ANALYTICS(AnalyticsTab, AnalyticsRoute) }`; :85 `select` uses save/restore multi-back-stacks.
- S/ClearlistShell.kt:588 `MainShell`; :641 `startDestination = ListsTab`; :647 lists graph (Home, ListRoute, GroupRoute); :662 analytics graph (Analytics, Receipts, Receipt, BasketTracker, Basket).
- Bars: S/TabBars.kt `SystemTabBar` iterates `ShellTab.entries` and maps to `ClearlistTab` (core/designsystem …/component/StyleTabBar.kt:53-61, two entries; bar drawn by `entries.forEach` :110-306, so mostly ready for 3). No navigation rail for wide screens in the shell.
- State restoration: exists (NavController saveState; `rememberSaveable` sheet flags, ClearlistShell.kt:157ff).
- Links: MainActivity `openLink` -> ShellViewModel.receive -> core/data AppLinks.kt:184 `open`; :353 `applyOpenList`, :364 `openWidgetLink` set AppSetting OPEN_* keys. Manifest hosts AndroidManifest.xml:53-63 + `shortcut` :69.
- Shell reacts: ClearlistShell.kt:610 openListId -> `ShellTab.LISTS.select`; :228-246 scan/inbox/group -> LISTS.
- `ListsTabEffects` (:555) and the Settings/Inbox/NewList/Share sheets run **only while `selected == LISTS`** (:624). Home tab needs its own hosting, or settings/inbox hoisted out.
- Android-only Analytics entry: Inbox "open receipt" selects ANALYTICS then Receipts -> Receipt (ClearlistShell.kt:379-381). iOS shows the receipt inside the inbox sheet (ViewsInboxSheet.swift:77).
- Launcher shortcuts/App Actions (shortcuts/LauncherShortcuts.kt, res/xml/shortcuts.xml): Start Shopping, Read Grocery List, Count, Spending; reply in dialogs; none opens Analytics. GetFullAnalyticsExport opens share sheet only.

## 2. Current Lists screen

iOS (I ViewsHomeView.swift):
- `homeScreen` :294; top cards: receipt-detected banner :307, Buy Again :314, detected-trip suggestion :319 (1), completion/archive nudges (max 2, `completionNudgeLists`). No inbox row: entry is a toolbar tray icon with badge, shown only when smart filing is on or inbox non-empty (`InboxSheetModel.showsToolbarButton`).
- `listContent` :1004: header per style (Soft greeting, Ledger big count, Compact quick-add `CompactQuickAdd`), Pinned :1024 (Soft = grid), Lists, Templates :1052, "Items in Lists" search matches :1061.
- **No folders.** Groups appear as expandable `GroupCard` rows among lists (:37, `groupCardRow`); lists inside a group are hidden from the flat list, pinned groups are not pinned rows (:30).
- **No active-trip card** (only the DetectedTrip suggestion). Trips are ordinary rows.
- Quick add: only Compact style has the inline field + destination picker (there is no global quick add in other styles; "New List" is in the bottom bar). The brief's "existing quick-add destination picker" is Compact-only on this screen.
- Toolbar :479: inbox, archive (when count>0), settings (`slider.horizontal.3`); Compact adds New list. Search `.searchable` :418. Title "Lists" :345. Rail header duplicates toolbar for Duo.
- Filter/sort controls: none seen beyond search and updatedAt order (INFERRED from the reads).

Android (A feature/home): HomeScreen.kt:106 (params onOpenList, onOpenGroup, onShowSettings, inbox, onBuyAgain…), HomeHeader/HomeCards (BuyAgain, TripSuggestion, CompletionNudge)/HomeGroups/HomeList; content model core/features-logic Home.kt:24 `HomeContent` (sections, stats, yours, openTotals, primaryWritableList, groups). Cards store: core/data HomeCardsStore.kt.

## 3. Analytics

Entry points (complete per grep):
- iOS: only the tab (ContentView.swift:78; other hit is the #Preview). No in-list link, no parameters: `AnalyticsView` has no init args.
- Android: tab, plus inbox -> receipt (above).
- **Only reachable via Analytics** (both platforms): Receipts history (iOS ViewsAnalyticsView.swift toolbar/rail ~:101-175), Export Spending, Basket Tracker (:397), and via Receipts: receipt detail, personal Bills (ViewsReceiptsHistoryView.swift:170), Split a Bill, receipt scanning. Removing the tab without a replacement orphans all of these.
Scope available today: `TimePeriod` 1W/1M/3M/6M/1Y/All (:1715), `AnalyticsSection` overview, spending, categories, stores, items, nutrition, loyaltyPoints, household (:1683), item-name lookup, spend interval. All `@State` (:26-28), over **all** receipts (:19-20). No list/trip/group scope: `Receipt` has no listID/groupID (ModelsReceipt.swift:14-38). Android: same enums (features-logic AnalyticsScreen.kt:16,47); selection in AnalyticsViewModel (:206-215).
So "scoped Insights" in Phase 1 can honestly mean: initial section + period (add init params). Per-list grocery spend cannot be computed. Trip/list money exists separately in Bills/Balances (`Bill.listID`, ModelsBill.swift:23).
Grocery detail budget: `budgetBanner` (ViewsListDetailView.swift:470, :748) is the list's estimated total vs budget, **not month spend vs budget** as brief 2.3 example says; there is no monthly budget.

## 4. Groups

- Model: a group is a ClearList with layout "group"; lists join via `groupID`; one level, max 50, no trips, no projects (I ModelsGroups.swift header, :20). Sharing/roles reuse list sharing.
- iOS screens: GroupCard (ViewsGroupCard.swift:15), GroupPage (ViewsGroupPage.swift:20; `init(group:onOpen:)`), NewGroupSheet / AddListsPicker / MoveToGroupSheet (ViewsNewGroupSheet.swift:17,55,123), ShareEntrySheet/ShareChoice (ViewsGroupPage.swift:182,229), ListRulesView, ShareListSheet (people).
- Reach: Lists screen card (tap, long-press menu), New List sheet -> New Group (ViewsNewListSheet.swift:146), list menu "Move to Group…", clearlist://group (Group widget). No list-of-groups screen, no invitations-inbox screen (joins are link confirm dialogs).
- Android: feature/groups (GroupScreen, GroupPage, NewGroup, MoveToGroup, GroupPeople, ShareChoice, ListRulesPage, HistoryPage, PendingTicks); route GroupRoute in the lists graph; card HomeGroups.kt; `HomeContent.groups`.
- Phase 1 "Groups" tab: needs a new index screen (name, emoji/colour, member count, open items, New group, empty/signed-out state); `GroupTree.groups/lists` (ModelsGroups.swift:188,197) and Android `HomeContent.groups` supply data. Projects are Phase 2. Member-only-of-a-list users see no group (D8).

## 5. Data for Home cards (no new storage)

| Card | Existing source | Status |
|---|---|---|
| Today: next itinerary plan / leave-by | `NowNextCollector.collect` ServicesNowNext.swift:96, `NowNext.upcoming` UtilitiesNowNext.swift:63; Android NowNext.kt:65 | Real |
| Today: due + overdue items, assigned to me, shopping | **`TodayModel.make`** UtilitiesWidgetModels.swift:155 (input: widget snapshots via `ContentView.widgetSnapshots`); Android WidgetModels.kt:195 | Real, deterministic, both platforms. Best starting point |
| Assignments count | `ListAssignments.openItemsForMe` ServicesListAssignments.swift:189; Android ListAssignments.kt:167 | Real |
| Approvals pending (chores) | `ChoresModel.make` UtilitiesWidgetModels.swift:209 | Real |
| Pinned lists + remaining + shared | Home @Query / `HomeContent` | Real |
| Active/approaching trips | `TripTree` roots + trip days; `TripToday.stop` UtilitiesTripToday.swift:17; Android TripToday.kt:21 | Real (no ready "active trips" function; small one needed) |
| Detected trips | `DetectedTrip` query / `HomeCardsStore.pendingTrips` | Real, this device only |
| Event countdown | list `eventDate` (ModelsList.swift:28), `EventCountdownEvent.events` ServicesNowNext.swift:63 | Real |
| Plan overlap ("schedule clash") | `TripDayRows.overlaps` UtilitiesTripText.swift:288; Android TripText.kt:381 | Real, within a trip day only |
| List reminders | ModelsList.swift:144-151; `NotificationService.reconcile` :200; Android DueReminders/ListReminders | Stored; no "today's reminders" query |
| Bills due (recurring) | `RecurrenceDates.isDue` UtilitiesRecurrence.swift:57/:201; ServicesSharedBills.swift:2354 (auto-generates); Android Recurrence.kt:77,224 | Real but recurring templates only, no one-off due date; mostly already materialised by sync |
| Balances owed | UtilitiesBalances.swift | Real, per list |
| Inbox needs review | `InboxStore.unresolvedCount` ServicesInboxStore.swift:87; Android InboxStore.kt:155 | Real; server flags OFF in prod (memory), so usually absent |
| Budget progress | `ClearList.budgetUsageRatio` ModelsList.swift:373; `AnalyticsService.suggestedBudget` :863 | Per list estimate only; no monthly budget |
| Spending this month | `AnalyticsService.overview` :125 | Real (global) |
| Possibly-low groceries | `PurchaseHistoryService.suggestedItems` :150 (>=2 buys in 56 days, not on list; used at ViewsListDetailView.swift:2382); `checkOffFrequency` gives averageDaysBetween + lastCheckedOff (ServicesAnalyticsService.swift:582, :742). Android PurchaseHistory.kt:165, Analytics.kt:221 | **No interval prediction exists**; ingredients do. New pure function needed (min observations, elapsed days) |
| Buy Again / completion nudge | existing cards; Android HomeRows.kt:188 | Real |
| Cancellation deadlines | none (inbox schema prompt only mentions ignoring "free cancellation" text, supabase/functions/_shared/inbox/schemas.ts:770) | None: omit |
| Meal planning / today's meals | none; only a "Meal plan" list kind; `Recipe` model exists (no schedule) | None: omit |
| Active timers | none | None |
| "Unassigned critical task" | no criticality field | None |
| Projects / next step / progress | none | Phase 2 |
| Unfinished packing | packing list unchecked counts | Derivable |
| Ranking / dismiss / snooze / recency | only per-card ad hoc dismissals (`clearlist.buyAgainDismissedReceiptID`, session-only nudge set) | New: needs small local prefs store |

## 6. Flags and preferences

iOS:
- `@AppStorage`/UserDefaults with `clearlist.*` keys; app-group suite for values extensions need (e.g. ViewsHomeView.swift:68 smart filing, CurrencyFormat.sharedDefaults). Static accessor enums (e.g. `InboxSmartFiling`, ServicesInboxUploader.swift:26-32; `AISettings` UtilitiesAISettings.swift:35). Launch args `-clearlist.x` override defaults in UI tests.
- No debug menu and no FeatureFlag service. Compile-time switches exist (`CLEARLIST_WATCH_STANDALONE`, ServicesJoinCodes.swift:12-19). DEBUG-only galleries via launch args (UtilitiesStyleGallery.swift, UtilitiesFoldGallery.swift).
Android:
- `AppSetting<T>` typed keys (core/data AppSettings.kt:74, same iOS key strings, `backedUp` flag; register new ones in the list ~:299) over DataStore (core/datastore). Debug launch arguments (LaunchArguments.kt + app/src/debug). No debug menu.
Server:
- **No general client feature-flag table.** Only inbox: `clearlist_inbox_flags` (off/beta/on) + `clearlist_inbox_beta_users` + `inbox_flag_on(key,user)` (20261218100000_inbox_core.sql:287,303,435), service-role only, surfaced to clients as `flags` in `inbox_get_settings` (ServicesInboxSettings.swift:29-49; missing flag reads as ON). Join codes have a server switch answering `.off` (ServicesJoinCodes.swift). A V2 server flag would be new; Phase 1 is UI only (no metered operation), so a local default-off flag is enough (INFERRED). CLAUDE.md: ask before any deploy.

## 7. Tests that pin the shell (need V2 twins; V1 ones must stay green with flag off)

iOS UI: StylesAndKindsUITests.swift:91-122 (system + 4 style bars, "Analytics" tab, navbar "Analytics"); DuoBarsUITests.swift:28-48 (rail Lists/Analytics); GrocerySplitUITests.swift:149-154; BillUITests.swift:333-343; ClearlistUITests.swift (uses analyticsTab); AnalyticsUITests.swift; UITestLayout.swift:17 (`navigationBars["Lists"]`), :47-55 (`systemTab`, `analyticsTab`); InboxUITests.swift:73; many tests use id `new-list` (lives in bottom bar; must exist on Lists in V2).
iOS unit: VerticalBarsTests.swift:23-75 (StyleBarPlacement, listsColumn, tabsInDetailRail). DeepLinkRouteTests, LinkWriteGateTests (routing parsers). No iOS snapshot tests (docs/IDEAS.md:75 T1 open; memory says a test-expansion run may be adding them elsewhere).
Android: app/src/test AppShellTest.kt:201-215 (tabs by title); AnalyticsTabTest.kt; BuyAgainFlowTest.kt:149, ExportFlowTest.kt:114, NutritionFlowTest.kt:168, BasketTrackerFlowTest.kt:107, ReceiptReviewFlowTest.kt:149 (all `tab("Analytics")`); shell/ShellScreenshotTest.kt + 10 goldens app/src/test/screenshots/shell/lists-{style}-{mode}.png; core/designsystem goldens screenshots/components/tab-bar/*.png (10) + ComponentScreenshotTest/BehaviourTest; feature/home and feature/analytics samples draw StyleTabBar(ClearlistTab.LISTS/ANALYTICS) (HomeSamples.kt:140-154, AnalyticsSamples.kt:319-320) so their goldens change if the bar gains a tab by default. So the bar must take its tab set as a parameter defaulting to the V1 two.
Gate: A app/src/test StringResourcesTest.kt:86 — **every Android string must be iOS text, with a comment citing Swift file:line** (or ANDROID_ONLY); :123 no words in Kotlin. So iOS V2 strings must be written first.

## 8. Design tokens/components for cards

iOS: `Theme.current` (UtilitiesStyleTokens.swift:49-99: canvas, surface, field, separator, text*, accent, cta, cardRadius…); `.cardStyle(accentColor:)` (UtilitiesTheme.swift:63-92, used by existing Home cards); `.styledCard(fill:)` (UtilitiesStyle.swift:232, group card); `StyleSectionTitle` (StyleKit:236); `ListMarker` (:286), `StyleIconButton` (:324), `CardDismissButton` (:366), `StyleProgressBar` (:412); `HomeListRow` (ViewsComponentsListCard.swift:17); `GroupCard`; `LeavePromptCard`; `TactilePressStyle`; `.appFont`/`.appNumberFont` (Dynamic Type); `.styledCanvas/.styledList/.styledRow`; `AppTheme.Motion`. Rules (ios/CLAUDE.md): no `import UIKit` in views, Color extensions only.
Android: `ClearlistTheme.colors/metrics/style`; `Modifier.styledCard` (StyledCard.kt:18); `StyleSectionTitle`; `StyleProgressBar`/`ProgressRing` (Progress.kt:31,56); `CountdownPill`; `ListMarker`; `AppFont`; HomeCards.kt `CardFrame`/`DismissButton` (private, promote to reuse). Five styles x light/dark for goldens. Amber "action highlight" in the brief is only Compact's accentFill; follow the style tokens.
Product rule (CLAUDE.md "Suggest, don't decide"): Home suggestions accept in one tap, never overwrite user settings.

## 9. Suggested shape (INFERRED)
1. Typed tab enum replacing Int/two-entry assumptions; bar and rail take `[Tab]`; V1 set unchanged when flag off.
2. Hoist Settings/Inbox/scanner presentation and open-request consumers out of the Lists screen (or make each route select the Lists tab first and verify cold launch with Home as start).
3. Start preference decides initial tab only when no pending open request.
4. Insights = AnalyticsView/AnalyticsScreen reused, pushed (Settings, Grocery list, Home), with optional initial section/period; keep Receipts/Export/Basket/Bills inside it; Android inbox->receipt route and gallery "analytics" retargeted when V2.
5. Pure `HomeFeed` ranking function on both platforms (shared JSON vectors, as the repo already does for other logic), fed by TodayModel + the sources above.
