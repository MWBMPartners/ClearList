# Parity audit: every iOS screen and entry point against Android

Iteration 116, on `android/app-build` from `dc345b7c`, where every STATUS task through M14d was ticked and 5,044 tests were green.

## Why and how

M14a's accessibility pass found the add bar's "Scan text with camera" doing nothing. iOS's whole OCR scan sheet had never been ported (it's now M12q), and no STATUS task had named it. This audit looks for anything else like it: an iOS screen, sheet, menu entry, button, swipe, confirmation, toast or haptic that Android lacks, or has but can't reach.

**What was covered:**
- Every SwiftUI view in `ios/Clearlist/` (the `Views*.swift` files and their components), the widget, the Live Activity, the share extension, the Watch app, the App Intents, and what notifications show and open.
- For each view, every way iOS presents something: `.sheet`, `.fullScreenCover`, `NavigationLink`, `Menu` entries, toolbar and plain buttons, `.swipeActions`, `.contextMenu`, `.alert` and `.confirmationDialog` with their actions, empty states' buttons, conditional banners and toasts, haptics, and the `.task`/`.onAppear` work a person sees.
- Each was followed to its Android composable and through its lambdas to the production wiring: the shell (`ClearlistShell.kt`) and each screen's view model. A parameter whose default is `{}` or `null`, and which production never passes, counts as a dead entry point.

**Sweeps over the Android sources:**
- **Unused strings:** every string and plural in `src/main/res/values` is referenced by main code (0 of 1,116 unused).
- **Uncalled composables:** every `@Composable` in main code has a caller. Only `HomePlaceholder` (kept for the shell's own tests), `FormValueRow` and `ProgressRing` (spare design-system pieces) have none.
- **Clashing resource names:** a name that two modules define with different words. The app merges every module's strings into one value per name. This found gaps 2 and 3 below; `StringResourcesTest` now fails on any such clash.
- **`TODO`s and stale seams:** one stale comment, "Scan Receipt comes with its milestone" (gap 1).

The work was split by area over seven read-only passes. Every gap was then checked again in the code before it was fixed or written up.

**Status key:**
- ✅ ported and reachable.
- ❌ deliberately not ported, with the reason in PLAN §6.3 or the STATUS task named in the row.
- **GAP** not ported, or ported but unreachable. Each one is ranked below, and either fixed (with its commit) or given a STATUS task line.

Look-only differences don't count: fonts, Material Symbols, glass drawn flat, Material dialogs for iOS alerts, Material pickers. Each task's "Still differs" lists them.

## Summary

Each row is one presentation or entry point; closely related ones share a row.

| Area | ✅ | ❌ | GAP |
|---|---:|---:|---:|
| A. Home, New List, Archive, sign-in, the shell and app-wide links | 70 | 8 | 4 |
| B. The list screen | 60 | 0 | 6 |
| C. The sheets a list opens | 42 | 2 | 0 |
| D. Shopping and sharing | 33 | 1 | 0 |
| E. Analytics and receipts | 36 | 1 | 2 |
| F. Settings | 26 | 6 | 0 |
| G. Widget, Live Activity, share target, Watch, App Intents, notifications | 31 | 8 | 4 |
| **Total** | **298** | **26** | **16** |

The 16 GAP rows are 13 gaps: Analytics' two titles share one cause, the share target's title and alert another, and the two missing haptics are one gap. Ten are fixed here, each with a test that fails on the old code. Three are STATUS tasks.

Tests: 5,044 before; 5,055 after, none skipped.

## Gaps, ranked by what they cost a person

Most user impact first: a missing everyday entry point, then wrong words a person reads, then lost smart defaults and controls, then rare stale states, then haptics and looks. "Fixed" gaps have a test that fails on the old code.

1. **A grocery list's More menu has no Scan Receipt.** iOS ViewsListDetailView.swift:989-996, with the sheet at :544-546 (`ReceiptScannerView(targetList: list)`).
   - **What the person lost:** iOS's way to scan a receipt for a list. Its review then checks off that list's items. Android reached the scanner only from Analytics, Receipts, Home's receipt card and the shopping summary, and their check-off goes to the oldest permanent grocery list.
   - **Where:** M11b's "Still differs" listed it as not wired yet. A stale comment at `ListDetailScreen.kt:848` said "Scan Receipt comes with its milestone".
   - **Fixed in `434b9db9`:** More ▸ Scan Receipt (`doc.text.viewfinder`) after Import Recipe, on grocery lists that aren't view-only, as iOS's. It opens `ReceiptScanner(targetListId = list)`. Tests: `ListDetailContent.offersScanReceipt`, the menu's entries and order, and an app-graph scan that checks off the list it came from rather than the permanent one.
   - **For iOS:** iOS offers it on a grocery template too, and then checks off the template's items. Android copies that; recorded for both apps.
2. **Analytics' Stores and Household sections had Settings' titles.** In the app they read "Store Locations" and "Household" instead of "Store Comparison" and "Household Spending" (ViewsAnalyticsView.swift:1230, :969).
   - **Why:** `:feature:analytics` and `:feature:settings` both define `stores_title` and `household_title`. The app merges every module's strings into one table, one value per name, so Settings' words won. Each module's own screenshot tests use its own strings, so none caught it.
   - **Fixed in `1f49f958`.** Found by the clashing-names script.
3. **The share target was titled "Share List", and its alert "Sharing Error".** iOS's are "Add to Clearlist" (ShareView.swift:173) and "Couldn't Save Changes" (:55). Same cause: `:feature:share` and `:feature:sharing` shared `share_title` and `share_error_title`. M13b's emulator check had seen "Share List" without noticing.
   - **Fixed in `1f49f958`:** both modules' strings have names of their own.
   - **Guarded:** `StringResourcesTest` now fails on any name two modules give different words. The app-graph tests check the share target's title and both Analytics titles.
4. **Compact's quick add ignored the usual amount and didn't learn the item.** iOS `ListDetailView.addItem(named:to:)`, ViewsListDetailView.swift:1278-1292.
   - **What the person saw:** an item added from Compact's Lists field always came in as 1 each, even with Smart Quantity Suggestions on, and never joined "Your Items". The add bar on a list does both.
   - **Where:** M7b's "Not like iOS yet".
   - **Fixed in `e62d7755`:** `HomeViewModel.quickAdd` reads the item's purchase history and learns the name, as `ListDetailViewModel.insert` does.
5. **Home's search field had no clear button, and the keyboard's Search key did nothing.** UIKit's `.searchable` draws a clear button while editing and ends the editing on Search (ViewsHomeView.swift:236). Before this, a search had to be deleted character by character.
   - **Fixed in `7437f16e`:** the clear button while the field is being edited, with the currency picker's "Clear text" label, and Search ends the editing. The search screenshots, which aren't editing, are unchanged.
6. **A shake could open "Forgotten something?" over another sheet.** This happened with Import Recipe, Icon & Colour, Scan Receipt and a template's Start from Template prompt.
   - **Why:** iOS's `isPresentingSomething` counts them all (ViewsListDetailView.swift:102-110). Android's guard predated M12k, M12p and this audit's Scan Receipt.
   - **Fixed in `ec4a5b9e`.**
7. **A list asked to open just before an account change could open for the next account.** iOS clears `clearlist.openListID` in `prepareIdentityTransition` (ServicesSupabaseManager.swift:542).
   - **Where:** M8g's "Found" called it small and left it.
   - **Fixed in `b14f2447`:** `SharedListAccountTransitions.prepare` forgets it. `SignInFlow` already asks for its list again once the change is complete.
8. **Home's prompts outlived their list.** Rename, archive reasons, Clear Collected and Start from Template stayed up for a list that sync had since deleted. Tapping them then did nothing.
   - **Why:** iOS drops them (`dropUnavailableListReferences`, ViewsHomeView.swift:1301-1315). Android never cleared the dialog.
   - **Fixed in `d911c54e`:** a list archived elsewhere keeps its prompt, as on iOS.
9. **Dragging a row doesn't scroll a long aisle.** iOS's `List` `.onMove` does (ViewsListDetailView.swift:785). On Android a row moves only as far as the screen shows, and a long move takes several drags.
   - **Where:** STATUS M7d "Later".
   - **Fixed in M12r (iteration 119):** `ReorderColumn` scrolls the list while the dragged row is within 48 dp of its top or bottom edge, faster nearer it (1,200 dp a second at the edge). The row stays under the finger and stops at its aisle's first and last rows, and the scrolling stops there too. An edge the row is picked up near waits until the row has left it. TalkBack's Move Up and Move Down are unchanged. Tests: two Compose drags on a 30-item aisle in a short window (down to the last place, and up to the first), the drop's order through `ListDetailViewModel.reorder`, and `ReorderTest`.
10. **Native's system tab bar stays on a list.** iOS hides it there (ViewsListDetailView.swift:395).
    - **Where:** STATUS M7d "Later".
    - **Fixed in M12s (iteration 120):** `MainShell` leaves out `SystemTabBar` on `ListRoute` only. Receipts, a receipt, the Basket Tracker and a basket keep it, as iOS's do. This reverses M5e's rule that the bar is on every screen. Five `ShellNavigationTest` tests that tapped a tab on a list now use Analytics' pushed screens or `ShellTab.select`, keeping what each tests, and `AppShellTest`'s widget link checks the bar is gone on the list and Lists selected back on Home. New test: the bar is gone on a list and back on Home, in every style. Re-recorded: `fontscale`, `largest` and `rtl` `list` and `item-details`.
11. **The phone said nothing when it refused a Watch tick.** On iOS the open phone app also shows "Couldn't Save Changes" with the reason (ServicesWatchConnectivityService.swift:150-155 → ContentView.swift:180-182, :206-212). Android only answered the watch, which shows "Couldn't Sync Changes".
    - **Fixed in `c99e250c`:** `WatchCompanion.refusal`, and the shell's alert.
    - **For iOS:** its phone wording is odd ("Reopen this action and try again"). Recorded for iOS.
12. **Two haptics were missing.**
    - A barcode-scanned product was added without iOS's success haptic (`addItem`, ViewsListDetailView.swift:540-542, :1343-1346).
    - Someone Else's Add gave the item away without the light haptic every other way of giving it plays (`assign`, :1466-1470).
    - **Fixed in `665124cc`.**
13. **The watch's empty Home has no "Clearlist" title.** iOS's `.navigationTitle` covers the empty state too (WatchHomeView.swift:23).
    - **Fixed in M13f (iteration 118):** `WatchEmptyHome` draws the `ListHeader` with "Clearlist" where Home's list puts it, and the empty state centred under it. Large text on a small watch scrolls rather than being cut off. Tests: `WatchScreensTest`'s title over the empty state, and its large-text scroll; `home-empty-round` and `home-empty-square` re-recorded.

**Checked on the API 37 emulator (iteration 122),** on the debug build, the titles also on a debug-signed release:
- Gap 1: More ▸ Scan Receipt (after Import Recipe) on a second grocery list, Weekend Shop. A rendered receipt chosen through Upload Screenshot or Photo was read by ML Kit into the review; Save Receipt asked "Found 4 matching items in Weekend Shop.", and Check Off ticked them there, leaving the permanent Groceries' Milk unticked.
- Gaps 2 and 3: Analytics' sections read "Store Comparison" and "Household Spending"; the share target is titled "Add to Clearlist". (Its "Couldn't Save Changes" alert wasn't raised.)
- Gap 4: with Juice once bought in litres, Compact's quick add put it on another list as "1 L".
- Gap 5: Home's search shows its clear button while edited, which empties the field, and the keyboard's Search key closes the keyboard and keeps the search.
- Gap 6: a shake (the emulator's accelerometer, from its console) opened "Forgotten something? 🤔" on a grocery list, and nothing over Import Recipe, Icon & Colour or Scan Receipt, then or after they closed.
- Gaps 9, 10 and 13: STATUS M12r, M12s and M13f (the crown on the watch's empty Home was fixed then).
- Gap 12: the scanned product's haptic wasn't observed. The emulator's virtual-scene camera stayed black without a window, so no barcode could be read.

**Also found, not a parity gap (Android only, security):** `MainActivity` is exported, so any installed app (not just a web page, which `CATEGORY_BROWSABLE` already stops) can send `clearlist://shortcut/<Intent>` and run the write intents (Add Items, Create List, Check Off), limited only by the AI & Automation switches. iOS's App Intents can't be run by URL, though iOS's `clearlist://addItems` link has the same exposure on both apps. Worth an owner decision before App Actions ship (M13c). Options: an activity alias for the shortcuts that only the launcher and Assistant can reach, or a per-install token in the dynamic shortcuts.

## The full table

iOS references are to `ios/Clearlist/` unless another folder is named; a bare `:123` is a line of the section's file. Android references are file names under the module that owns them, with line numbers as of `dc345b7c` (before this iteration's fixes).

### A. Home, New List, Archive, sign-in, the shell and app-wide links


**ViewsHomeView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Settings toolbar button (:329-337) | `HomeChrome.kt:204`, `:231` → shell `ClearlistShell.kt:149`, `:191` `SettingsSheet` | ✅ |  |
| Archive button, only with archived lists; Compact's badge (:300-316, :340-350) | `HomeChrome.kt:201-203`, `:230` → `HomeScreen.kt:123`, `:368` `ArchiveSheet` | ✅ |  |
| Compact's toolbar New list (:305-311) | `HomeChrome.kt:198-200` → shell New List | ✅ |  |
| Ledger's and Compact's leading titles (:289-298) | `HomeChrome.kt:184-192` | ✅ |  |
| Native's New List at the foot, once there are lists (:356-379) | `HomeChrome.kt:328`, `HomeScreen.kt:314-315` | ✅ |  |
| The style tab bars' New list (not Compact, once there are lists) (:381-382) | shell `ClearlistShell.kt:375-380` → `StyleTabBar` | ✅ |  |
| Search, "Search lists and items" (:236) | `HomeChrome.kt:269-321` → `HomeViewModel.search` | **GAP** | G5: no clear button; the keyboard's Search key does nothing. **Fixed in `7437f16e`** |
| No results (:785-799) | `HomeChrome.kt:399`, `HomeScreen.kt:308` | ✅ |  |
| Empty state, Create a list (:176, :1607-1657) | `HomeChrome.kt:354-395`, `HomeScreen.kt:307` | ✅ |  |
| Receipt-detected card: Scan, ✕ (:153-156, :631-680, :266-274) | None | ❌ | Find Receipts in Photos is iPhone-only by owner decision (2026-11-06; PLAN §6.3, PLAY_DATA_SAFETY §8.2); M11h removed |
| Buy Again card: open, ✕ (:159-163, :515-556; sheet :228-232) | `HomeCards.kt:88-115` → shell `:157-160` → `BuyAgainSheet` | ✅ |  |
| Trip card: Create Packing List (success haptic, opens it), ✕ (:165-168, :560-626) | `HomeCards.kt:122-164`, `HomeScreen.kt:393-406` | ✅ | M12j |
| Calendar scan as Home shows (:257-264) | `HomeScreen.kt:114` → `HomeViewModel.scanCalendar` | ✅ | M12j |
| Completion nudge: Archive asks a reason, ✕ (:171-174, :446-499) | `HomeCards.kt:171-208`, `HomeScreen.kt:408-418` | ✅ |  |
| The five headers (:700-779) | `HomeHeader.kt:75-206` | ✅ |  |
| Compact's quick add: field, list menu with tick, success haptic, focus kept (:769-774, :1532-1603) | `HomeHeader.kt:223-320` → `HomeViewModel.quickAdd` | **GAP** | G4: no remembered amount, not learnt for Your Items. **Fixed in `e62d7755`** |
| Section titles, Compact's "n open" (:812-856, :875-899) | `HomeList.kt:94-141`, `:167-191` | ✅ |  |
| Row tap opens the list (:1036-1045, :237-242) | `HomeList.kt:359` → shell `:146` → `ListDetailScreen` | ✅ |  |
| Row entrance and press scale (:1046-1055, :1465-1471) | `HomeList.kt:351`, `:398-419` | ✅ |  |
| Swipe right: Pin/Unpin, Lock/Unlock, not on a view-only copy (:1057-1078) | `HomeList.kt:323-341` | ✅ |  |
| Swipe left: Delete with Undo and the medium haptic, Archive; not on permanent lists (:1080-1096) | `HomeList.kt:342-350`, `HomeScreen.kt:272-276` | ✅ |  |
| List long-press menu: Rename, Pin, Make/Remove Permanent, Clear Collected (n), Template ▸ Save Copy / Move to Templates, Archive, Delete (:1101-1165) | `HomeMenus.kt:31-94` | ✅ |  |
| Soft's pinned cards: tap and menu (:917-931) | `HomeList.kt:423-454` | ✅ |  |
| Compact's New list row at the foot (:933-948) | `HomeList.kt:458-474` | ✅ |  |
| Search's item-match rows (:960-1006) | `HomeList.kt:556-615` | ✅ |  |
| Template row tap → Start from Template (:1173-1175) | `HomeList.kt:504` → `HomeScreen.kt:264-266` | ✅ |  |
| Template swipe Delete (:1205-1212) | `HomeList.kt:503` | ✅ |  |
| Template menu: Start List, Edit Template, Rename, Move to Lists, Delete Template (:1213-1243) | `HomeMenus.kt:101-125` | ✅ |  |
| Archive reasons with the light haptic (:391-412, :1317-1326) | `HomeDialogs.kt:110-126`, `HomeScreen.kt:322-331` | ✅ |  |
| Rename List, Rename Template for a template (:414-424) | `HomeDialogs.kt:128-158` | ✅ |  |
| Start from Template: Start (success haptic, opens it), Cancel (:425, :1433-1461) | `HomeDialogs.kt:162-187`, `HomeScreen.kt:352-365` | ✅ |  |
| Clear Collected confirmation (:426-441, :1262-1273) | `HomeDialogs.kt:191-205` | ✅ |  |
| Undo bar, Couldn't Delete List, committed on background (:186) | `HomeScreen.kt:312`, `:369`, `:435-446`; shell `:285` | ✅ |  |
| New List, Settings and Archive sheets (:222-235) | shell `:191-200`, `HomeScreen.kt:368` | ✅ |  |
| `openListID`: opened once it exists, 30 s expiry (:243-256, :1282-1294) | `HomeViewModel.kt:241-259`, shell `:176-179` | ✅ |  |
| Prompts forget a list sync removed (`dropUnavailableListReferences`, :243-246, :1301-1315) | `HomeScreen.kt:247`: the dialog is never cleared | **GAP** | G8. **Fixed in `d911c54e`** |

**ViewsComponentsListCard.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Rows in five styles and their summary lines (:36-271) | `HomeListRow.kt:54-344` | ✅ |  |
| "Shared", "Pinned", "n to get" labels (:80, :133, :206, :212) | `HomeListRow.kt:165`, `:251`, `:267` | ✅ |  |

**ViewsComponentsListDeletionUndo.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Hidden for 6 s, medium haptic, "… Undo available." (:36-51) | `DeleteWithUndo.kt`, `Toasts.kt:64`, `HomeScreen.kt:274` | ✅ |  |
| Deleted / Deleted and stopped sharing / Left (:83-87) | `DeleteWithUndo.kt:50` | ✅ |  |
| Undo (`undo-delete`) (:106-115, :130-154) | `HomeScreen.kt:435-446`, `ArchiveSheet.kt:594-607` | ✅ |  |
| Committed on background (:116-118) | shell `:285` | ✅ |  |
| Couldn't Delete List (:119-127) | `HomeDialogs.kt:209-218` | ✅ |  |

**ViewsNewListSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel (:105-108) | `NewListSheet.kt:245-266` | ✅ |  |
| Template chips, select and deselect (:154-206) | `NewListSheet.kt:302-352` | ✅ |  |
| Name focused; the kind follows the name (:110-111, :125-150, :226-230) | `NewListSheet.kt:359-419` | ✅ |  |
| Kinds and colours (:210-248, :333-357) | `NewListSheet.kt:224-225` | ✅ |  |
| Budget, the suggested amount and its helper (:252-297) | `NewListSheet.kt:427-502`, `NewListViewModel.kt:116-127` | ✅ |  |
| Create List / Create with n Items, then the list opens (:307-320, :376-400) | `NewListSheet.kt:511-539`, `:163-171` | ✅ |  |
| A template deleted meanwhile is forgotten (:115-117, :369-374) | `NewListViewModel.kt:95-108` | ✅ |  |
| Keyboard Done bar (:102) | the keyboard's own Done key | ❌ | M7c |

**ViewsArchivedListsView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Done (:45-47) | `ArchiveSheet.kt:198` | ✅ |  |
| Row tap → read-only view (:96-138) | `ArchiveSheet.kt:249-250`, `:167-177` | ✅ |  |
| Restore with the success haptic (:141-154, :204-210) | `ArchiveSheet.kt:291-301`, `:143-146` | ✅ |  |
| Swipe left Delete with Undo, right Restore (:161-178) | `ArchiveSheet.kt:247-248` | ✅ |  |
| Nothing archived (:183-199) | `ArchiveSheet.kt:322-335` | ✅ |  |
| The view goes when the list leaves the archive (:60-62) | `ArchiveSheet.kt:133` | ✅ |  |

**ViewsArchivedListDetailView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Delete and Restore (:64-71) | `ArchiveSheet.kt:385-392`, `:504-529` | ✅ |  |
| Summary, reason, date; No items; aisles in the learned order (:41-112) | `ArchiveSheet.kt:395-432`, `:490-500` | ✅ |  |

**ViewsAuthView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Sign in with Apple, native (:128-142) | Sign in with Google only (`SignInScreen.kt` `Buttons`, `SignInLaunchers.kt`) | ❌ | PLAN §6.3: no Sign in with Apple on Android (owner decision 2026-11-06), M8b |
| Signing in…, the error (:124-150) | `SignInScreen.kt:290-302` | ✅ |  |
| Continue without signing in (:152-164) | `SignInScreen.kt:303-319` → `ShellViewModel.continueWithoutSigningIn` | ✅ |  |
| The sheet's Cancel, off while signing in (:80-85) | `SignInScreen.kt:431-463`; opened from Settings and Share List | ✅ |  |
| `returnToListID` (:204-206) | `SignInFlow.kt:215` | ✅ |  |

**ViewsComponentsDisplayNamePrompt.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Asked once per account before a join or a share (:21-46, :69-91) | `DisplayNamePrompter`, shell `:267` | ✅ | M8c |
| Cancel, Save with spinner, the field, the refusal (:114-152) | `DisplayNamePromptSheet.kt:102-176` | ✅ |  |

**ContentView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Tabs (:60-73) | shell `MainShell`, `TabBars.kt`, `StyleTabBar` | ✅ |  |
| Temporary-store banner (:74-76, :831-849) | none | ❌ | M5e: Room never falls back to memory |
| Start-up `.task`, foreground, background (:78-156) | `AppStartup.kt`, `AppSession` | ✅ |  |
| iCloud changes, AI permissions republish, companion inbox (:157-187) | none | ❌ | PLAN §6.3: CloudKit, App Group inbox |
| `openListID` brings Lists forward (:188-191) | shell `:332`, `closeSheets` `:129-137` | ✅ | Settings closes too (iteration 108, deliberate) |
| Links: join, addItems, list, recipe (:192-197, :661-817) | `MainActivity.kt:58-120` → `AppLinks.kt:147-159` | ✅ |  |
| Couldn't Join List; Couldn't Import Recipe (:198-205, :682-723, :784, :814) | shell `JoinNoticeDialog`, `RecipeNoticeDialog` | ✅ |  |
| "Added to {list}" for redirected imports (:492-495) | the share sheet says it itself (`ShareSheet.kt:214-219`) | ❌ | PLAN §6.3: no App Group inbox |
| "Couldn't Save Changes" for stuck inbox imports (:254, :497-500, :614-654) | none | ❌ | PLAN §6.3: no App Group inbox |
| `openListID` cleared at every account change (`prepareIdentityTransition`, ServicesSupabaseManager.swift:542) | `SharedListAccountTransitions` never clears it | **GAP** | G7: found in M8g, never done. **Fixed in `b14f2447`** |

**ClearlistApp.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Gate, invite kept on the sign-in screen, `.id(accountGeneration)`, style and Light & Dark (:180-204) | shell `:90-98`, `ShellViewModel.kt:96-126` | ✅ |  |
| A push's banner while the app is open (:36-39) | heads-up notification | ❌ | M9g |
| A notification's tap opens its list (:42-46) | `MainActivity.kt:129-134`, `clearlist://list` notices | ✅ |  |

**ViewsComponentsStyleKit.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Style tab bars with the light haptic; New list (`new-list`) (:16-177) | `StyleTabBar.kt:75-193`, shell `:417-425` | ✅ |  |
| Native keeps the system bar (:184-190) | `TabBars.kt:26-52` | ✅ |  |

**UtilitiesOutgoingShare.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| An invite shared as text, its own echo ignored for 2 s (:24-49) | `OutgoingShare`, `InviteSharing.kt:11-35`, `AppLinks.kt:142`, `:152` | ✅ |  |

### B. The list screen


**ViewsListDetailView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| A list that goes closes the screen, its details and its Undo (:253-268) | `ListDetailViewModel` `isGone` → `ListDetailScreen.kt:264` | ✅ |  |
| Chores cheer with the success haptic (:279-282) | `ListDetailViewModel.kt:487-505`, `ListDetailScreen.kt:431` | ✅ | M9c |
| Event sheet from the card and More (:283-285, :372, :1012) | `ListDetailScreen.kt:546`, `:615`, `:933-936` | ✅ |  |
| Icon & Colour from More (:286-288, :986) | `ListDetailScreen.kt:639`, `:903-912` | ✅ | M12p |
| RSVPs read as a shared list with an event opens (:308-312) | `ListDetailViewModel.kt:512-518` | ✅ |  |
| Share Out from More, off with nothing left (:313-315, :1021-1024) | `ListDetailScreen.kt:606`, `:938-948` | ✅ | M9b |
| Clear Who's Getting What? (:316-327) | `ListDetailScreen.kt:660` → `clearAssignments` | ✅ |  |
| Someone Else: name, Add, Cancel (:328-343) | `ListDetailScreen.kt:656` → `assignToSomeoneElse` | **GAP** | G12: no light haptic (iOS `assign`, :1470). **Fixed in `665124cc`** |
| Header in five styles; its people open Share List (:349, :1812-1958) | `ListDetailHeader.kt:48-224` | ✅ |  |
| AI hint, Dismiss Tip (:351-354) | `ListDetailScreen.kt:542` | ✅ | "Google Assistant" for Siri (M12o) |
| Template banner, Start List (:356-358, :668-690) | `ListDetailBanners.kt:55` → shell `StartFromTemplatePrompt` | ✅ |  |
| Budget banner → Set Budget (:361-364, :593-664) | `ListDetailBanners.kt:96`, `ListDetailScreen.kt:544` | ✅ |  |
| Shopping now (:366-369) | `ListDetailBanners.kt:163` | ✅ |  |
| People filter with the light haptic (:375-380, :2035-2096) | `Assignments.kt:197` | ✅ |  |
| Empty states (:383-384, :694-718, :765-773) | `ListDetailItems.kt:311`, `:573` | ✅ |  |
| The tab bar hidden on a list (:395) | `ClearlistShell.kt:360-364` | ✅ | G10: fixed in M12s |
| Set Budget: Save, Remove Budget, Cancel (:399-420) | `ListDetailScreen.kt:644`, `:1084` | ✅ |  |
| Item Details from a row's tap and View Details (:422-429, :823, :873) | `ListDetailScreen.kt:356-358` | ✅ |  |
| More sheet from the More chip (:430-436) | `ListDetailScreen.kt:586` | ✅ |  |
| Start Shopping → the Start Shopping sheet, solo or combined (:437-451, :1105-1115) | `AddPanel.kt:114-115` → `StartShopping` | ✅ |  |
| Share List from the toolbar and the header (:452-454, :940-947) | `ListDetailScreen.kt:360-362`, `:793-819` | ✅ |  |
| Schedule & Reminders from More (:455-457, :1008-1011) | `ListDetailScreen.kt:626`, `:929-932` | ✅ | M12n |
| A shared list asks once for notifications (:458-462) | `ListDetailScreen.kt:267` `AskForNotifications` | ✅ | M9e |
| Tip count, learned route and chips at open (:463-484) | `ListDetailViewModel.kt:401-418` | ✅ |  |
| Realtime held while shown; pending delete committed on leaving (:485-502, :585-588) | `ListDetailScreen.kt:254-262` | ✅ |  |
| Clear N collected items? with shared and personal wording (:503-514) | `ListDetailScreen.kt:663`, `:1130` | ✅ |  |
| Activity from More on a shared list (:515-520, :1053) | `ListDetailScreen.kt:363`, `:983-992` | ✅ | M8f |
| Bulk Add on a paste (:528-532, :1152-1155) | `ListDetailScreen.kt:458-465`, `:594` | ✅ |  |
| Scan List from the add bar's camera (:534-538) | `ListDetailScreen.kt:331`, `:369-378` | ✅ | M12q |
| Barcode scanner from the add bar; its product added with the success haptic (:539-543, :1343-1346) | `ListDetailScreen.kt:367` → `addScanned` | **GAP** | G12: no success haptic. **Fixed in `665124cc`** |
| More ▸ Scan Receipt on grocery lists, not on a view-only copy → `ReceiptScannerView(targetList:)` (:989-996, :544-546) | none: `ListDetailScreen.kt:848`, `:899-900` said "comes with M11" | **GAP** | G1. **Fixed in `434b9db9`** |
| Import Recipe from More (:547-549, :989) | `ListDetailScreen.kt:379-381`, `:913-922` | ✅ | M12k |
| Forgotten something? after a shake, never over another sheet (`isPresentingSomething`, :102-110, :550-571, :1617-1652) | `ListDetailScreen.kt:340-341`, `:492-503`: Import Recipe, Icon & Colour and the Start from Template prompt not counted | **GAP** | G6. **Fixed in `ec4a5b9e`** |
| Microphone Access Required (:573-584) | `Voice.kt:96`, `ListDetailScreen.kt:659` | ✅ | M12l |
| Aisle sections with counts; sort (:737-790) | `ListDetailItems.kt:194`, `ListEntry.of` | ✅ |  |
| Collected: toggle, red Clear (:797-815, :1671-1708) | `ListDetailItems.kt:265` | ✅ |  |
| Checkbox: haptic, purchases, reminders (:843-845, :1387-1410) | `CheckboxButton`, `ListDetailViewModel.toggle` | ✅ |  |
| Assign button and menu: I'll Get It / Do It, Give To, Someone Else…, Nobody, light haptic (:831-842, :1436-1470) | `Assignments.kt:61-90`, `ListDetailItems.kt:366-368` | ✅ | M9a |
| Swipe right Collect/Restore (:853-861) | `ListDetailItems.kt:346-358` | ✅ |  |
| Swipe left Delete with Undo and the warning haptic (:863-871, :1502-1520) | `ListDetailItems.kt:360-365` | ✅ |  |
| Long press: View Details, Mark (Un)collected, Who's Getting It, Delete (:872-895) | `ListDetailItems.kt:383-401`, `Menus.kt:128` | ✅ |  |
| Toolbar: Compact's title, Share/Manage (not templates), Done in edit mode (:900-953) | `ListDetailScreen.kt:731-840` | ✅ |  |
| More ▸ Clear Collected (n) (:957-963) | `ListDetailScreen.kt:881-890` | ✅ |  |
| More ▸ Sort By, Reorder Items (:965-982) | `ListDetailScreen.kt:872-898` | ✅ |  |
| More ▸ Set / Edit Budget (:997-1002) | `ListDetailScreen.kt:924-927` | ✅ |  |
| More ▸ Take Turns with its toast; Clear Who's Getting What (:1025-1034, :1495-1498) | `ListDetailScreen.kt:949-961` | ✅ |  |
| More ▸ Start List from Template / Save Copy as Template with its toast (:1038-1051) | `ListDetailScreen.kt:963-980` | ✅ |  |
| More ▸ Mute / Unmute Alerts with their toasts (:1056-1059, :1420-1431) | `ListDetailScreen.kt:993-1001` | ✅ | M8f |
| Clear collected: success haptic, the group closes (:1083-1096) | `ListDetailScreen.kt:667-669` | ✅ |  |
| Quick Add chips (:1118-1127, :1595-1612) | `AddPanel.kt:135-137` | ✅ |  |
| Viewer footer (:1130-1141) | `AddPanel.kt:116-133` | ✅ |  |
| Mic tip, the first five opens (:1165-1173) | `Voice.kt:41` | ✅ | M12l |
| Frequently bought together with ✕ (:1193-1207, :2599-2653) | `AddPanel.kt:150-153`, `:325` | ✅ |  |
| Added N items (:1210-1222) | `Voice.kt:79` | ✅ |  |
| Undo toast; template and alerts toasts (:1226-1244) | `AddPanel.kt:158-161`, `:390` | ✅ |  |
| Typed adds: success haptic, text cleared with focus kept, learnt, the filtered person, scrolled to (:1300-1364) | `ListDetailScreen.kt:467-471`, `ListDetailViewModel.kt:928-968` | ✅ |  |
| Autocomplete, You usually buy…, From receipts: (:2150-2172) | `AddPanel.kt:139-148` | ✅ |  |
| Paste detection, off while dictating (:2246-2250, :2360-2388) | `ListDetailViewModel.typed` | ✅ |  |
| Mic: start, stop, permission, error haptic, transcript (:2311-2351) | `ListDetailScreen.kt:475-518` | ✅ | M12l: Android's recogniser stops on a pause |
| Reorder within an aisle (:785-787, :1556-1560) | `Reorder.kt`, `ListDetailItems.kt:561` | ✅ |  |
| Dragging scrolls a long aisle (List's `.onMove`, :785) | `Reorder.kt:145-199`, `ListDetailItems.kt:214-217` | ✅ | G9: fixed in M12r |

**ViewsComponentsItemRow.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Checkbox bounce, haptic, confetti; emoji, second line, meta, wash, glow (:33-311) | `ItemRow.kt`, `CheckboxButton.kt:57-115` | ✅ |  |

**ViewsComponentsQuickAddChips.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Chips with the 0.75 s tick, seasonal dot, Ledger's words, More (:14-138) | `Chips.kt:207-318` | ✅ |  |
| More sheet: search, Done, sections, success haptic (:142-257) | `AddSheets.kt:116-186` | ✅ |  |

**ViewsComponentsAIHintBanner.swift, ViewsComponentsCollaboratorAvatars.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| AI hint with Dismiss Tip (:26-52); avatars, three then +N (:32-65) | `AiHintBanner`, `ListDetailHeader.kt:187` | ✅ |  |

**UtilitiesListViewSafety.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Budget ratio clamped; duplicate ids once; pending delete committed if the list went; reorder of what's shown (:8-61) | `ListDetail`, `ItemDeleteUndo`, `ListRepository.reorder` | ✅ |  |

### C. The sheets a list opens


**ViewsItemDetailSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Opened from a row's tap and View Details (ListDetailView:422-428) | `ListDetailScreen.kt:222`, `ItemDetailSheet.kt:161-189` | ✅ |  |
| Done; closes when the item or list goes (:73-82, :113-117) | `ItemDetailSheet.kt:223`, `:237` | ✅ |  |
| Emptied name put back, due reminders re-armed on closing (:185-190, :621-624) | `ItemDetailViewModel.kt:388-396` | ✅ |  |
| Emoji tile → Emoji, off on a view-only copy (:119-123, :201-225) | `ItemDetailSheet.kt:251-258`, `:320-347` | ✅ |  |
| Name (:228-231) | `ItemDetailSheet.kt:348-396` | ✅ |  |
| Add Photo: the library (:125-136, :274-289) | `ItemDetailSheet.kt:438-454` (photo picker) | ✅ | both apps offer the library only |
| Remove Photo (:256-269) | `ItemDetailSheet.kt:411-437` | ✅ |  |
| Who's getting it, with the light haptic (:334-376) | `ItemDetailSheet.kt:527-593` | ✅ | M9a |
| Due and Due by (:298-326) | `ItemDetailSheet.kt:601-665` | ✅ | M9e |
| Stepper, Unit, Category, Estimated Price (:394-489) | `ItemDetailSheet.kt:492-516`, `:758-920` | ✅ |  |
| Purchase Intelligence, Notes, Info (:498-570) | `ItemDetailSheet.kt:925-1035` | ✅ |  |
| Delete Item and `Delete "name"?` (:149-161, :586-596) | `ItemDetailSheet.kt:259-268`, `:1053-1090` | ✅ |  |
| Read-only on a view-only copy (:37-39, :90-99) | `ItemDetailViewModel` `isReadOnly` | ✅ |  |

**ViewsComponentsEmojiPicker.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel, Remove Emoji (:41-47, :67-69) | `EmojiPickerSheet.kt:79`, `:104-114` | ✅ |  |
| An emoji typed on the forced emoji keyboard (:50-53) | `EmojiPickerView` (`EmojiPickerSheet.kt:117-129`) | ❌ | PLAN §6.3, M7f |

**ViewsComponentsImagePicker.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| UIKit's picker, camera or library (:13-40) | CameraX camera and the photo picker | ❌ | PLAN §6.3 (M11b) |
| Source picker: camera only with one, library, Files (:44-99) | `ImageSourcePicker.kt:37-65` | ✅ |  |

**ViewsOCRScanSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| From the add bar's camera (ListDetailView:534-538) | `ListDetailScreen.kt:331`, `:369-377` | ✅ | M12q |
| Cancel, Rescan (:57-66) | `OcrScanSheet.kt:229-230` | ✅ |  |
| Take a Photo (with a camera), Choose from Library; picker cancel (:76-100) | `OcrScanSheet.kt:148-243` | ✅ |  |
| Reading text…; rows; Select / Deselect All (:104-161) | `OcrScanSheet.kt:244-421` | ✅ |  |
| Add N Items / Select Items to Add (:171-197) | `OcrScanSheet.kt:246-327`; success haptic `ListDetailScreen.kt:370-376` | ✅ |  |
| No Text Found, Try Again; reading stopped on closing (:81-84, :204-224) | `OcrScanSheet.kt:140-143`, `:430-465` | ✅ |  |

**ViewsBarcodeScannerSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cover from the add bar, the camera asked for (ListDetailView:539-543; :79, :176-184) | `BarcodeScannerScreen.kt:103-112`, `:363-395` | ✅ | M11e |
| Cancel drops the lookup (:58-61) | `BarcodeScannerScreen.kt:120-124`, `:204-222` | ✅ |  |
| Status pill; Denied with Open Settings, Restricted, No Camera (:86-158, :117-135) | `BarcodeScannerScreen.kt:226-338` | ✅ |  |

**ViewsRecipeImportSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| From More (ListDetailView:989-991) | `ListDetailScreen.kt:913-921` | ✅ | M12k |
| Cancel; closes when the list goes or turns view-only (:31-52, :237) | `RecipeImportSheet.kt:122-138` | ✅ |  |
| URL, Import Recipe, the reason (:74-104) | `RecipeImportSheet.kt:173-246` | ✅ |  |
| Preview, Select All, ingredient toggles (:118-190) | `RecipeImportSheet.kt:265-300` | ✅ |  |
| Add N Items to {list}, success haptic, closes (:195-208, :235-276) | `RecipeImportSheet.kt:302-312`, `RecipeImportViewModel.kt:129-142` | ✅ |  |

**ViewsShakeSuggestSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Title, personal or common (:58-68) | `ShakeSheet.kt:90-100` | ✅ | M12m |
| A chip adds once with the success haptic (:73-83, :110-153) | `ShakeSheet.kt:101-177` | ✅ |  |
| Dismiss / Done · N added; dismissals counted (:89-103; ListDetailView:550-557) | `ShakeSheet.kt:81-125` → `shakeDismissed` | ✅ |  |

**ViewsListEventSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Card with countdown, when, where, replies; its tap (:94-167) | `ListDetailBanners.kt:193-249` | ✅ | M9f |
| Done saves; Date & Time, Starts; Place; Open in Maps (:195-244) | `EventSheet.kt:158-421`, `:552-563` | ✅ |  |
| Who's Coming: Your Reply, members, failure (:255-316) | `EventSheet.kt:244-523` | ✅ |  |
| Remove Event Details; replies read on opening (:218-227, :250, :318-321) | `EventSheet.kt:132`, `:179-185`, `:258-259` | ✅ |  |

**ViewsListScheduleSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Done; Repeat (owner on a shared list), On / Day of Month / Time (:52-82) | `ScheduleSheet.kt:94-180` | ✅ | M12n |
| Remind Me to Finish, Remind At; footers; notifications asked (:87-187) | `ScheduleSheet.kt:87-343` | ✅ |  |

**ViewsShareOutSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel; person cards; Add Someone (:76-167, :96-105) | `ShareOutSheet.kt:112-276` | ✅ | M9b |
| "Choose at least two people.", How?, Keep what people already have, Preview (:136-237) | `ShareOutSheet.kt:125-440` | ✅ |  |
| Share Out N Items, closes (:81-95) | `ShareOutSheet.kt:131-151` | ✅ |  |

**ViewsComponentsListKinds.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Kind picker scrolled to the kind; Icon & Colour's Done, kinds and colours (:193-330) | `ListLookPickers.kt:61-206`, `ListLookSheet.kt:72-96` | ✅ | M12p |

### D. Shopping and sharing


**ViewsShoppingModeView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cover from the Start Shopping sheet, for the person filter (ListDetailView:437-443) | `StartShopping.kt:110-129` → `ShoppingModeScreen.kt:127-173` | ✅ | M10a |
| Closes when the list goes (:181-189) | `ShoppingModeScreen.kt:153` | ✅ |  |
| Title and count; Tell everyone (:129-148, :541-560) | `ShoppingModeScreen.kt:381-433` | ✅ | editors of shared lists only, as iOS |
| Close Shopping Mode (:565-573) | `ShoppingModeScreen.kt:394-402` | ✅ | Back closes too |
| Progress bar; Sorted by your usual path (:582-611) | `ShoppingModeScreen.kt:437-485` | ✅ |  |
| Pinned aisle titles (:639-641, :785-798) | `ShoppingModeScreen.kt:497`, `:538-544` | ✅ |  |
| Swipe right to collect, left to put back; medium haptic; Collect / Mark Not Collected for TalkBack (SwipeableRow:32-129) | `SwipeRows.kt:281-412` → `collect`/`uncollect` | ✅ |  |
| Half-second green flash; purchases recorded (:331-364) | `ShoppingModeViewModel.kt:311-335` | ✅ |  |
| Show / Hide Collected (n) (:645-683) | `ShoppingModeScreen.kt:624-656` | ✅ |  |
| Basket and "of £budget" (:696-724) | `ShoppingModeScreen.kt:680-715` | ✅ |  |
| Done Shopping → the summary (:208-218, :726-729) | `ShoppingModeScreen.kt:716-722` | ✅ |  |
| Summary: dim tap keeps shopping; Scan Receipt; Finish; Keep Shopping; the permanent-list note (:263-283, :816-868) | `ShoppingModeScreen.kt:760-831`, `StartShopping.kt:119-128` | ✅ |  |
| Save Store Location? (:284-310, :401-408) | `ShoppingModeScreen.kt:213-241` | ✅ | M12i |
| Shown: subscribe, shopping presence, position, screen kept on (:221-247) | `ShoppingModeViewModel.kt:272-298`, `KeepScreenOn` | ✅ |  |
| Live Activity (:249-251, :367-389) | ongoing notification / Live Update | ❌ | PLAN §6.3, M10c |

**ViewsCombinedShoppingModeView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cover from Start Combined; closes with no lists left (:62-71) | `StartShopping.kt:130-137`, `CombinedShoppingModeScreen.kt:82-122` | ✅ | M10b |
| Title, sources, no basket, route line or Tell everyone (:76-96) | `CombinedShoppingModeScreen.kt:141-181` | ✅ |  |
| Swipes tick every source, signed, with purchases; membership refreshed (:111-115, :202-242) | `CombinedShoppingViewModel.kt:154-318` | ✅ |  |
| Subscribed, no shopping presence (:97-124) | `CombinedShoppingViewModel.kt:246-267` | ✅ |  |
| Summary: 🎉, Finish, Keep Shopping (:88-192) | `CombinedShoppingModeScreen.kt:194-266` | ✅ |  |

**ViewsCombineShoppingSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| From Start Shopping; closes when the list goes; Cancel (:63-74, :127-131) | `StartShopping.kt:99-260` | ✅ |  |
| Current List, Combine With, the merge footer, Summary (:81-118) | `StartShopping.kt:269-439` | ✅ |  |
| Start Combined (n items); Just {name} / Start Shopping (n items) (:136-163) | `StartShopping.kt:298-321` | ✅ |  |

**ViewsShareListSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| From the toolbar and the header; closes when the list goes; Done (:56-86) | `ListDetailScreen.kt:315`, `:361`; `ShareListSheet.kt:241`, `:271` | ✅ | M8d |
| Signed out: Sign In → sign-in sheet back to this list (:91-93, :142-167) | `ShareListSheet.kt:197-201`, `:386-412` | ✅ |  |
| New members can; Share This List after the name prompt; the footer (:187-233) | `ShareListSheet.kt:447-527` → `share` | ✅ |  |
| Couldn't load…, Try Again (:257-266) | `ShareListSheet.kt:557-580` | ✅ |  |
| Invite rows: send, Copy Link, swipe Revoke; New Invite Link (:276-361) | `ShareListSheet.kt:625-724` | ✅ |  |
| Members: online, roles, Remove and its question (:382-468) | `ShareListSheet.kt:322-332`, `:728-853` | ✅ |  |
| Recent Activity (:496-515) | `ShareListSheet.kt:880-913` | ✅ |  |
| Stop Sharing, Leave List and their questions (:521-572) | `ShareListSheet.kt:304-321`, `:917-936` | ✅ |  |
| Sharing Error (:95-102) | `ShareListSheet.kt:333-340` | ✅ |  |

**ViewsComponentsCollaborationUI.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Activity from More; Done; rows; empty state (:73-131) | `ActivityFeedSheet.kt:54-171` | ✅ | M8f |

**ViewsComponentsListAlertsSection.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| In Settings when signed in; Turn On Notifications (in Settings); two switches; failures (:22-82) | `SettingsSections.kt:79`, `:253-285` | ✅ | M9g |

### E. Analytics and receipts


**ViewsAnalyticsView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Export Spending → Export Data (:93, :127) | `AnalyticsScreen.kt:117` → shell `:210`, `:263` | ✅ | M11g |
| Receipts (:97) | `AnalyticsScreen.kt:118` → shell `ReceiptsRoute` | ✅ |  |
| AI hint with Dismiss Tip (:63) | `AnalyticsScreen.kt:127` | ✅ | M12o |
| Section, period and interval pickers (:255-310) | `AnalyticsScreen.kt:175-264` | ✅ |  |
| Loyalty Points card → Points (:359-386) | `AnalyticsSections.kt:137-149` | ✅ |  |
| Basket Tracker card, once a basket exists (:389-417) | `AnalyticsSections.kt:151-160` → shell `BasketTrackerRoute` | ✅ | same rule as iOS (M11f owner's call) |
| Empty: Scan Receipt (:525-544, :122) | `AnalyticsSections.kt:161`, `:250-266` → `ReceiptScanner` | ✅ |  |
| Spending, Price Changes (:1062-1130) | `AnalyticsSections.kt:271-326` | ✅ |  |
| Categories (:1170) | `AnalyticsSections.kt:331` | ✅ |  |
| Stores: "Store Comparison" (:1224-1230) | `AnalyticsSections.kt:401`: read "Store Locations" in the app (a resource name Settings defines too) | **GAP** | G2. **Fixed in `1f49f958`** |
| Items, Shopping Frequency, Item Lookup (:1291-1497) | `AnalyticsSections.kt:453-600` | ✅ |  |
| Nutrition (:548-818) | `AnalyticsSections.kt:713-790` | ✅ |  |
| Points (:851-956) | `AnalyticsSections.kt:973-1041` | ✅ |  |
| Household: "Household Spending" (:960-1058) | `AnalyticsSections.kt:1053`: read "Household" in the app (the same clash) | **GAP** | G2. **Fixed in `1f49f958`** |

**ViewsReceiptsHistoryView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Search; sort menu; camera → scanner (:65-100) | `ReceiptsScreen.kt:96-211` | ✅ | M11a |
| This Month; a card's tap → the receipt (:116-131, :62) | `ReceiptsScreen.kt:117-272` → shell `ReceiptRoute` | ✅ |  |
| No Receipts Yet with Scan Receipt (:165-192) | `ReceiptsScreen.kt:106`, `:276-297` | ✅ |  |

**ViewsReceiptDetailView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Share as text (:94) | `ReceiptDetailScreen.kt:115-116` | ✅ |  |
| Header, items by aisle, totals, nutrition, notes (:133-550) | `ReceiptDetailScreen.kt:189-468` | ✅ |  |
| Buy Again → Buy Again or No List to Add To (:117-123, :552, :598-616) | `ReceiptDetailScreen.kt:470` → shell `BuyAgainRequest.FromReceipt` | ✅ | M11d |
| Delete Receipt? (:106-116, :564) | `ReceiptDetailScreen.kt:139-150`, `:474` | ✅ |  |
| Closes when the receipt goes (:64-70) | `ReceiptDetailScreen.kt:109` | ✅ |  |

**ViewsReceiptScannerView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel (:66) | `ReceiptScannerScreen.kt:246-248` | ✅ | M11b |
| Scan Paper Receipt, Upload Screenshot or Photo, Import from Files (:82-104) | `ReceiptScannerScreen.kt:166-192`, `:292-301` | ✅ | CameraX for UIKit's camera (PLAN §6.3) |
| Allowance line; processing; the fallback banner (:110-171) | `ReceiptScannerScreen.kt:303-341` | ✅ |  |
| No Items Found: Try Another Photo, Enter Items Manually (:197-214) | `ReceiptScannerScreen.kt:387-401` → `ReceiptScannerViewModel.kt:129-136` | ✅ |  |
| Receipt-scan Live Activity (:232) | ongoing notification | ❌ | M10c |

**ViewsReceiptReviewView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel; the fallback note; Store, Date, Payment, Card, By (:83-206) | `ReceiptReviewScreen.kt:207-433` | ✅ | M11c |
| Rows, editor, Verified with haptic, Remove Item; Add Missing Item (:237-456) | `ReceiptReviewScreen.kt:217-683` | ✅ |  |
| Totals, mismatch, Add as Miscellaneous (:464-508) | `ReceiptReviewScreen.kt:688-777` | ✅ |  |
| Needs review, Mark All Verified, Save Receipt with haptics (:529-579) | `ReceiptReviewScreen.kt:235-242`, `:782-827` | ✅ |  |
| Check off grocery items? (:114-122) | `ReceiptReviewScreen.kt:245`, `:851-863` | ✅ |  |

**ViewsBuyAgainSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel, receipt picker, toggles, Add with "N items added", the empty states (:67-297) | `BuyAgainSheet.kt:157-416`, `BuyAgainViewModel.kt:172-218` | ✅ | M11d |

**ViewsBasketTrackerView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| + → Create Basket; a card's tap → its detail (:42-89) | `BasketTrackerScreen.kt:93-126` → shell `BasketRoute` | ✅ | M11f |
| Swipe Delete and its question (:59-95) | `BasketTrackerScreen.kt:135-241` | ✅ |  |
| Track Basket Costs with Create Basket (:144-165) | `BasketTrackerScreen.kt:115`, `:196-220` | ✅ |  |
| Create Basket: Cancel, Save, name, emoji, search, chips, Weekly Essentials (:185-338) | `CreateBasketSheet.kt:162-413` | ✅ |  |
| Detail: period, chart, Items, Highlights; closes when it goes (:361-594) | `BasketDetailScreen.kt:81-230` | ✅ |  |

**ViewsExportSheet.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Close, From/To, three exports to the share sheet, Preparing export..., Export Failed (:35-114) | `ExportSheet.kt:112-373` | ✅ | M11g |

### F. Settings


**ViewsSettingsView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Section order; Done (:113-140) | `SettingsSections.kt:77-90`, `SettingsSheet.kt:575` | ✅ | M12a |
| Scan allowance, display name, history count read as it opens (:142-158) | `SettingsViewModel.kt:236-287` | ✅ |  |
| iCloud status and its footer; the iCloud Sync row (:141, :801-814, :930-954) | none | ❌ | PLAN §6.3, M12b |
| Signed out: the prompt, Sign In → sign-in sheet (:159-161, :329-339) | `SettingsSections.kt:122-141`, `SettingsSheet.kt:295`, `:328` | ✅ | "Sign In" for "Sign In with Apple" (M12a) |
| Signed in, display name with Save / spinner / tick, its error (:265-302) | `SettingsSections.kt:143-161`, `:201-238` | ✅ |  |
| Older Offline Changes, Recover Queued, Export Pending and their dialogs and sheet (:201-238, :304-318) | none | ❌ | PLAN §6.3, M12f |
| Back Up Unassigned Personal Lists and its question (:190-200, :319) | `SettingsSections.kt:162-164`, `SettingsSheet.kt:493-507` | ✅ | M12f |
| Sign Out and its question (:177-189, :320-321) | `SettingsSections.kt:165-167`, `SettingsSheet.kt:459-473` | ✅ |  |
| Resume Account Deletion and its note; Delete Account, its question, the sheet (:171-176, :239, :322-327) | `SettingsSections.kt:168-189`, `SettingsSheet.kt:414`, `:474-492` | ✅ | M12e |
| Shared List Alerts after Account, signed in (:115) | `SettingsSections.kt:79` | ✅ | M9g |
| Style, Light & Dark, Default Accent Color, Currency (:376-415) | `SettingsSections.kt:303-328`, `Controls.kt`, `CurrencyPicker.kt` | ✅ |  |
| Shake to Suggest, Keep Screen On (:452-461) | `SettingsSections.kt:335-346` | ✅ |  |
| Learned routes and swipe Reset → Reset Learned Route? (:465-536) | `SettingsDataSections.kt:39-106`, `SettingsSheet.kt:508-522` | ✅ | M12b |
| Loyalty Cards, Household, Store Locations (:542-558) | `SettingsSections.kt:361-377` | ✅ |  |
| Find Receipts in Photos (:560-569) | None | ❌ | iPhone-only by owner decision (2026-11-06; PLAN §6.3), with `READ_MEDIA_IMAGES`; M11h removed |
| Receipt AI: scans, key, Active, clear, Save Key / Saved ✓ (:577-660) | `ReceiptAiSection.kt:68-203` | ✅ | M12c |
| AI & Automation, its five switches and AI Shortcuts Pack (:664-692) | `SettingsSections.kt:396-429` | ✅ | Assistant wording (M12a, M12o) |
| Calendar Scanning (asks for the calendar), Scan Calendar Now → Calendar Scan Complete (:699-732) | `SettingsSections.kt:442-458`, `SettingsSheet.kt:283-289`, `:523-531` | ✅ | M12j |
| Default List Type, Smart Quantity Suggestions (:738-749) | `SettingsSections.kt:467-477` | ✅ |  |
| Clear Purchase History? with the success haptic; Export Spending (CSV); Export All Lists (Text) (:240-252, :765-799) | `SettingsDataSections.kt:131-152`, `SettingsSheet.kt:268-330`, `:532-547` | ✅ |  |
| Version, Share ClearList, Get ClearList, Send Feedback, Credits (:833-889) | `SettingsSections.kt:494-510`, `Credits.kt` | ✅ | M12d: Android's credits |
| (no iOS row) Privacy Policy | `SettingsSections.kt:500-508` | ❌ | Android's own (M14d) |

**ViewsCurrencyPickerView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Common and All Currencies, a tap chooses and goes back, search, no results (:65-97) | `CurrencyPicker.kt:105-272` | ✅ |  |

**ViewsLoyaltyCardsView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| + and Add Card; Add Loyalty Card with its templates and Save (:38-287) | `LoyaltyCards.kt:103-122`, `LoyaltyCardSheets.kt:76-211` | ✅ | M12g |
| A card's detail; Done; it closes when the card goes (:58-60, :336-438) | `LoyaltyCards.kt:115-131`, `LoyaltyCardSheets.kt:275-308` | ✅ |  |
| Swipe Delete and its question; No Loyalty Cards (:61-163) | `LoyaltyCards.kt:132-228` | ✅ |  |

**ViewsHouseholdView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| + → Add Member; swipe Delete (not You) and its question; empty state; one You (:37-283) | `Household.kt:128-386`, `HouseholdViewModel.kt:49-63` | ✅ | M12h |

**ViewsStoreLocationsView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Banners and their buttons; Saved Stores; Linked List; swipe delete; + → Add Store; Location Unavailable (:49-239) | `StoreLocations.kt:206-473`, `StoreLocationsViewModel.kt:144-204` | ✅ | M12i |

**ViewsAIShortcutsPackView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Six cards, How to Set Up (:15-73) | `AiShortcutsPage.kt:117-206` | ✅ | M12o |
| Open Shortcuts App (:75-85) | Open Assistant, Share Data for AI (`AiShortcutsPage.kt:207-218`) | ❌ | M12o |

**ViewsDeleteAccountView.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Cancel off while deleting; Deleting account…; Retry and its note; errors; closes when deleted (:22-71) | `DeleteAccountSheet.kt:217-314` | ✅ | M12e |
| Sign in with Apple to confirm (:43-57, :74-103) | Continue with Google (`DeleteAccountSheet.kt` `DeleteAccountContent`) | ❌ | Android accounts are Google accounts (owner decision 2026-11-06, PLAN §6.3), M12e |

### G. Widget, Live Activity, share target, Watch, App Intents, notifications


**ClearlistWidget.swift, SelectListIntent.swift, ClearlistWidgetBundle.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| "Clearlist", "See your shopping list at a glance." (ClearlistWidget.swift:58-59) | `widget/.../strings.xml:4-5`, `clearlist_widget_info.xml:9` | ✅ | M13a |
| Small, medium and large families (:60) | one resizable widget drawn by size (`ClearlistWidget.kt:85-90`) | ❌ | M13a |
| Refreshed every 15 minutes and as lists change (:29-33) | `WidgetUpdates.kt:95`, `ClearlistApp.kt:57` | ✅ |  |
| Select List, else the primary list (:36-40; SelectListIntent.swift:21-53) | `SelectListActivity.kt:31-77`, `SelectListScreen.kt:48-117` | ✅ |  |
| The Live Activity in the bundle (:14) | ongoing notification | ❌ | PLAN §6.3 |

**ClearlistWidgetViews.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Small: ring, budget % (:32-83) | `WidgetViews.kt:172` | ✅ |  |
| Medium: header, four items, accent line (:89-142) | `WidgetViews.kt:277` | ✅ |  |
| Large: eight rows ticking their items, off on a view-only copy (:148-218) | `WidgetViews.kt:326-404` → `ToggleItemAction` → `CompanionToggles` | ✅ |  |
| A tap opens the list (`clearlist://list`) (:78, :137, :213, :239) | `WidgetViews.kt:117-127` | ✅ |  |
| Open Clearlist to sync lists (:222-234) | `WidgetViews.kt:490-494` | ✅ |  |

**ShoppingActivityWidget.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Lock screen, receipt scan, Dynamic Island (:40-353) | `AndroidShoppingNotices.kt:71-111`, `ShoppingNotice` | ❌ | PLAN §6.3, M10c |
| A row's tap ticks its item (:363-390) | notification actions → `ShoppingTapReceiver.kt:27-40` → `CompanionToggles` | ✅ | M10c |
| Tap opens the app; Done lingers 5 s; stale ones ended at the first foreground (ContentView.swift:223-227) | `AndroidShoppingNotices.kt:94`, `:109`; `AppStartup.kt:108`, `:140` | ✅ |  |
| Needs no permission on iOS | Android asks for POST_NOTIFICATIONS as shopping starts | ❌ | M10c |

**ClearlistShare/ShareView.swift, ShareViewController.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Text, or one web URL (ShareViewController.swift:76-127) | `feature/share` manifest `:10-23`, `ShareActivity.kt:45-58` | ✅ | M13b |
| Title "Add to Clearlist" (ShareView.swift:173) | `ShareSheet.kt:166`: read "Share List" in the app (a resource name `:feature:sharing` defines too) | **GAP** | G3. **Fixed in `1f49f958`** |
| Cancel; Add, off while there's nothing to add (:177-184) | `ShareSheet.kt:179-196` | ✅ |  |
| No lists found… (:122-127) | `ShareSheet.kt:231-241` | ✅ |  |
| Add to, From recipe, item rows, Add item (:129-169) | `ShareSheet.kt:243-336` | ✅ |  |
| Seeding: commas and new lines, 100 of 200; a single title takes the host as its recipe (:191-222) | `ShareImport.kt:241-275` | ✅ |  |
| Travel booking form; Switch to Item Import; Create Packing List (:62-113, :235-257) | `ShareSheet.kt:181-188`, `:372-467` | ✅ |  |
| "Couldn’t Save Changes" (:55-57) | `ShareSheet.kt:206-213`: titled "Sharing Error" in the app (the same clash) | **GAP** | G3. **Fixed in `1f49f958`** |
| "Added to {list}" after a redirect (ContentView.swift:492-495) | `ShareSheet.kt:214-221` | ✅ |  |

**ClearlistWatch Watch App**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Home: Clearlist, the grocery list featured, Other Lists, "{n} remaining" (WatchHomeView.swift:23-62, :81-102) | `WatchHomeScreen.kt:44-82` | ✅ | M13d |
| Empty Home: the title "Clearlist" over the icon and "Open Clearlist on your iPhone to sync" (:23-76) | `WatchHomeScreen.kt:49-52`, `:84-115`, `:136-157` | ✅ | G13: fixed in M13f. "your phone" is deliberate (M13d) |
| A row opens its list; Couldn't Sync Changes (:24-55) | `WatchApp.kt:46`, `:62-86` | ✅ |  |
| List: c of t, To Get, Collected (n), toggles, List not found (WatchListDetailView.swift:20-97) | `WatchListDetailScreen.kt:59-127` | ✅ |  |
| All Done! (WatchCompletionView.swift) | `WatchCompletionView.kt:28-53` | ✅ |  |
| Sync on activation; a refusal shown on the watch (WatchConnectivityManager.swift:98-243) | `WatchSession.kt:152`, `:230-235` | ✅ |  |
| The phone says "Couldn't Save Changes" when it refuses a Watch tick (ServicesWatchConnectivityService.swift:150-155 → ContentView.swift:180-182, :206-212) | `WatchCompanion.kt:161-177` only answers the watch | **GAP** | G11. **Fixed in `c99e250c`** |
| (no complication) | `ClearlistTileService.kt` | ❌ | Android's own Tile (M13d) |

**AppIntents*.swift, AppIntentsShortcutsProvider.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| 16 intents with their parameters and permission rules (each file) | `AppIntents.kt:28-166`, `ClearlistIntents.perform` | ✅ | M13c |
| Reached by Siri and Shortcuts | App Actions (`xml/shortcuts.xml`), `clearlist://shortcut/…`; four launcher shortcuts | ❌ | PLAN §6.3, M13c (Google's review first) |
| Nine App Shortcuts' phrases (ShortcutsProvider.swift:17-111) | `values/shortcuts.xml` | ❌ | M13c owner decision: parameters said in the phrase |
| Spoken or shown replies | an alert under the intent's title; Start Shopping a toast (shell `:432-456`) | ❌ | PLAN §6.3 |
| Start Shopping opens the grocery list (StartShoppingIntent.swift:20-28) | `AppIntentStores.kt:112` | ✅ |  |
| ToggleItemIntent for the widget and the Live Activity (ToggleItemIntent.swift:16-55) | `ToggleItemAction`, `ShoppingTapReceiver` → `CompanionToggles` | ✅ |  |

**ServicesNotificationService.swift, ServicesListAlerts.swift, ServicesLocationService.swift**

| iOS (file:line) | Android (file:line, how it's reached) | Status | Note |
|---|---|---|---|
| Reset notice and its tap (:58-66) | `ClearlistNotifications.postReminder` `:170-195` | ✅ | M12n |
| Completion reminder (:99-112) | `postReminder` | ✅ | M12n |
| Due item and its tap (:160-165) | `postDue` `:137-163` | ✅ | M9e |
| Store arrival and its tap (LocationService.swift:172-221) | `postStoreArrival` `:202-226` | ✅ | M12i |
| Shared-list push; its tap (ClearlistApp.swift:37-45) | `postSharedList` `:234-259`, `MainActivity.kt:129-134` | ✅ | M9g |
| Push registration (ListAlerts.swift:121-133) | `PushRegistration` | ✅ | M9g |

## iOS bugs, and where Android is better

These are handed to `docs/IOS_RECOMMENDED_CHANGES.md` (iteration 116). The Android side copies iOS unless the line says otherwise.

**Bugs on iOS that Android copies:**
- Scan Receipt is offered on a grocery template, and the review checks off the template's items (ViewsListDetailView.swift:992-996, ViewsReceiptReviewView.swift:753-757).
- On a view-only copy the checkbox still bounces, plays its haptic and shows confetti (ViewsComponentsItemRow.swift:256-267, before `toggleCheck`'s guard at ViewsListDetailView.swift:1388).
- "Couldn't change alerts" plays the success haptic (ViewsListDetailView.swift:1428 → `showTemplateToast`, :1071).
- A shake with nothing left to suggest still plays the haptic and starts the cooldown (ViewsListDetailView.swift:1625-1646).
- Export's From can be after To, and the export is then empty (ViewsExportSheet.swift:110-114).
- Loyalty Cards' Save and Household's Add accept a name of spaces only (ViewsLoyaltyCardsView.swift:285, ViewsHouseholdView.swift:267).
- Add Loyalty Card's Custom keeps the last template's colour and barcode format (ViewsLoyaltyCardsView.swift:211-219).
- A receipt saved with no lines counts as fully verified (ViewsReceiptReviewView.swift:621).
- Shopping under a person filter counts that person's collected rows over the whole list's total (ViewsShoppingModeView.swift:170-174, :198-199).
- "Add 1 Items to {list}" (ViewsRecipeImportSheet.swift:200).
- Clearing the Anthropic key says "Saved ✓" (ViewsSettingsView.swift:616-617). Android restarts the 2 s timer on each save, which iOS doesn't (:657).
- The phone's alert for a refused Watch tick says "Reopen this action and try again" (UtilitiesAppGroup.swift:349), which means nothing on the phone.

**Where Android is better:**
- The shake guard counts Schedule & Reminders; iOS's `isPresentingSomething` (ViewsListDetailView.swift:102-110) doesn't, so a shake under that sheet fires.
- `clearlist://addItems` matches ids in any case; iOS only its own upper-case spelling (ContentView.swift:737).
- Receipts' camera button is labelled "Scan Receipt" for TalkBack; iOS's has no label (ViewsReceiptsHistoryView.swift:82-84).
- A checkbox tap plays one haptic, where iOS plays two (ViewsComponentsItemRow.swift:259, ViewsListDetailView.swift:1391).
- Others are already in `docs/IOS_RECOMMENDED_CHANGES.md`: a new watch starts quietly; a notification tap closes Settings; the Privacy Policy row; Scan List's 48 dp Select All.

**For both apps to decide:**
- Item Details' Add Photo shows a camera glyph but opens only the photo library on both (ViewsItemDetailSheet.swift:125-126, ViewsComponentsImagePicker.swift:14).
- A full swipe on an invite link revokes it at once, with no question or undo (ViewsShareListSheet.swift:341-355).
- Combined shopping offers no Tell everyone, Scan Receipt or Save Store Location, and never shows "shopping now" (ViewsCombinedShoppingModeView.swift:97-198).
