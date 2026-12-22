# iPhone and Android parity, V2 (22 December 2026)

Read on `v2/integrate` at `4b78a8354`. By reading both codebases only: nothing was built or run, and no screen was looked at.

Paths: `ios/` = `ios/Clearlist/`, `and/` = `android/`. `.../` stands for `src/main/kotlin/com/mwbm/clearlist/<module>/`.
Sizes: S under half a day, M about a day, L more.

Left out as work in progress: reminder snooze and dismiss (`v2/uni-ios-when`), list resets and undo of a tick (`v2/ios-lists-parity`), the Smart Inbox and learning (`v2/inbox-fable`), settings keys, icons and lint (`v2/android-settle`). The inbox screens were therefore not compared in depth.

## Faults (largest effect first)

| # | iPhone | Android | Where | Size |
|---|--------|---------|-------|------|
| 1 | Share on a list inside a group you own first asks "Share {group}" or "Share this list only" (list, project, meal plan). | Share goes straight to the one list. The choice is built (`ShareChoice`) and only a screenshot test uses it, although `STATUS.md` (12-18) records it as built. A person who means to share the group shares one list. | iOS `ViewsGroupPage.swift:239-277`, `ViewsListDetailView.swift:652`, `ViewsProjectPage.swift:162`, `ViewsMealPlanPage.swift:87`. And `feature/groups/.../ShareChoice.kt` (no caller); `ShareListSheet` opened at `feature/listdetail/.../ListDetailScreen.kt:321`, `app/.../shell/ClearlistShell.kt:581`, `feature/trip/.../TripEntry.kt:159` | S |
| 2 | List menu: "Sort by Detail", "Reverse Order", "Filter" by detail; "Some items are hidden. Show All". | Only "Show on Rows". The ordering and filter logic is ported and unused. | iOS `ViewsListDetailsMenu.swift:24-55`, `ViewsListDetailView.swift:992-1010, 1404-1406`. And `feature/listdetail/.../ListDetailScreen.kt:1294-1320`; unused `core/features-logic/.../ItemDetailsLayout.kt` (`order`, `choices`), `ItemFacts.kt:977-995` | M |
| 3 | A repeating date says "· Every week / month / year / N …". An expiry date in the past says "Expired yesterday" / "Expired N days ago". | No repetition at all, and "Yesterday" / "N days ago" for an expired item. | iOS `UtilitiesItemDetailText.swift:40-46, 72-101`. And `core/designsystem/.../component/DetailText.kt:148-177` | S |
| 4 | A waiting capture that could not be read has "File by Hand". | No way to file it by hand. Check first that the inbox work in progress is not adding it. | iOS `ViewsInboxRow.swift:136-145`, `ViewsSmartCapture.swift:285-370`. And no counterpart (searched) | M |
| 5 | Home has a "Kept for later" row with a count. | No row on Home; the section exists only inside a list, so kept things are hard to find again. | iOS `ViewsDashboardView.swift:146, 199-236`. And `feature/home/.../DashboardScreen.kt:359-390` | S |
| 6 | Group page: "Activity" row; long-press a list row for "Remove from Group". | Neither. Removal is still possible from the Lists tab menu. The remove callback reaches `GroupPage` but no gesture calls it; `groups_page_activity` is unused. | iOS `ViewsGroupPage.swift:65-69, 104-108, 132`. And `feature/groups/.../GroupPage.kt:66`, `GroupScreen.kt:47`, `feature/home/.../HomeMenus.kt:100-102` | S (remove), M (activity: no group feed yet) |
| 7 | A meal plan or meal deleted or unshared while open says "Plan Not Available" / "Meal Not Available". | The meal plan screen goes blank; the strings for both messages are unused. | iOS `ViewsRecipeLibrary.swift:82`, `ViewsMealSheets.swift:298`. And `feature/listdetail/.../MealPlanScreen.kt:85`, `MealPlanViewModel.kt:146` | S |
| 8 | Item details can be moved with "Move Up" / "Move Down". | No reordering. | iOS `ViewsItemDetails.swift:302-322`. And `feature/itemdetail/.../ItemFactsEditor.kt:213-226`, `ItemFactsEditing.kt:259` | S |
| 9 | "What This List Is For" shows the example "For example: places to eat in Lisbon". | Empty box. | iOS `ViewsListPurpose.swift:60`. And `feature/listdetail/.../ListSmart.kt:64-130` | S |
| 10 | An Ask change this version does not know says "Update ClearList to use it." | "Update ClearList to use Ask ClearList." (`ask_update_to_use` is unused.) | iOS `UtilitiesAskCards.swift:300-301`. And `core/features-logic/.../AskCards.kt:408`, `feature/home/.../AskWords.kt:243` | S |

Smaller, not worth holding a test for: group page row subtitle "N open" on iPhone, a bare number on Android, and the group emoji in the title on iPhone only; accepting a suggested list purpose closes the sheet on iPhone and stays open with Undo on Android.

## Platform differences that are fitting, or nearly

- Siri phrases against App Actions; "on this iPhone" against "on this phone"; iPhone-only capture help (Action Button, Back Tap, Safari extension); Live Activity against an ongoing notification; Android's own wording for the microphone permission.
- Shortcuts app actions "Start Cooking", "Next Cooking Step" and "Cooking Timer" (`ios/AppIntentsStartCookingIntent.swift`, `...CookingNextStepIntent.swift`, `...CookingTimerIntent.swift`) have no Android shortcut (`and/app/src/main/res/xml/shortcuts.xml`). The notification buttons cover a session already running; starting one by voice or shortcut is iPhone only. S; owner's choice.

## Dead ends on Android (code or words nobody can reach)

- `ShareChoice` (fault 1); `ItemDetailsLayout.order`/`choices` and `ItemFacts.sortKey` (fault 2).
- Unused strings behind faults 6, 7 and 10: `groups_page_activity`, `plan_gone_title`, `plan_gone_body`, `meal_gone_title`, `meal_gone`, `meal_close`, `ask_update_to_use`.
- iPhone: no SwiftUI view without a caller was found (script over `struct …: View` names).
- The packing-list add on trips is **not** a dead end any more: both phones offer "Add Packing List" (`ios/ViewsTripHubSection.swift:300-332`; `and/feature/trip/.../TripHubCards.kt:409`, `TripScreen.kt:340`) to the owner of a non-Packing trip that has none. `PROGRESS.md` ("To do in Phase 7") is out of date.

## Switches and text

- No switch that does nothing was found (not proven exhaustively).
- "New Home and Groups" turns on all of V2 (Ask, recipes, cooking, trip hub as well), so its name and footer say less than it does, on both phones (`ios/ViewsSettingsView.swift:433-447`; `and/feature/settings` `settings_v2_footer`). S.
- `STATUS.md` 12-18 says the share choice is built; it is not reachable (fault 1).

## Promised for V2, reachable on neither phone

From `brief-gaps.md`, rechecked:

- "Invitations requiring attention" on the Groups tab (link invitations have no recipient to list).
- A "saved places" section in the trip hub (only the V1 Ideas).
- Setting step order or parallel steps ("after") by hand in the recipe editor (`ios/ViewsRecipeEditor.swift`, about :157); the planner supports it. **Built 22 Dec** (`v2/recipe-steps-pantry`).
- Pantry entries. **Built 22 Dec** on the device only (`v2/recipe-steps-pantry`).
- Also: list notes by Haiku are deliberately not built, awaiting the owner (`PROGRESS.md`).

Older items in `brief-gaps.md` that are now done: microphone on Home; unassigned, cancel-by and meal cards; start cooking; Ask from menus; the booking change sheet; a writer for cancel-by; the learned-list weekly card.

## Compared and found the same

Home cards, words, menus, Customise Home and announcements; quick add; Groups tab and New Project; project page menu; Ask entry points, review sheets (recipe, meal, dinner), dictation and settings; recipes, meal plans, cooking screen actions, kitchen hints; Watch cooking row; trip hub cards and agenda; cancel-by, booking compare and its reminder; stay sheet and map; Date Reminders and Passed; items in several lists; budget insights and Insights search; capture from Home, list, project and item; V2 settings section and start screen; device export keys; Lists' Recipes button, kept section and delete wording.

## Suggested split (no shared files)

- **A, lists and items:** 2, 3, 7, 8, 9 (`feature/listdetail`, `feature/itemdetail`, `core/designsystem`, `core/features-logic`).
- **B, groups, Home, sharing, Ask:** 1, 5, 6, 10, then 4 (`feature/sharing`, `feature/groups`, `feature/home`, `feature/inbox`). For 1, put the choice inside `feature/sharing` (it can depend on `feature/groups` without a cycle), so none of the three callers changes.

`v2/android-settle` and `v2/uni-ios-when` have unmerged work touching `feature/listdetail`, `feature/trip`, settings and item details, so start after they land.

## Not checked

The inbox screens in depth; pixel layout and the five styles; accessibility beyond identifiers and the main labels; Watch and widgets beyond the cooking row and group roots; other gaps `STATUS.md` records as not done for groups (the realtime group channel).
