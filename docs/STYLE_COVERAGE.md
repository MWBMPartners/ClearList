# Style coverage: every new screen in each of the five styles

Native, Ledger, Tint, Soft and Compact (Settings ▸ Appearance ▸ Style). A cell is ✓ when the screen follows the style the way its older peers do (Household, Loyalty, Stores): iOS through `styledList`, `styledRow`, `styledCard`, `styledCanvas` and `Theme.current`; Android through `ClearlistTheme` tokens, `styledCard` and the `Form` components, **and** a Roborazzi golden in that style. `G` means the code follows but no golden exists. Native is the shipped look and is unchanged by this work.

Scope: screens added or substantially changed since `main` on this branch (Smart Inbox, trip AI, range calendar, the receipt-scan notice, PR #13). Older screens that only gained rows (Settings, Home, Receipts) keep their existing per-style goldens.

| # | Screen | iOS (Native Ledger Tint Soft Compact) | Android (Native Ledger Tint Soft Compact) | iOS source | Android source |
|---|---|---|---|---|---|
| 1 | Smart Inbox sheet: list, groups, empty state, capture status and Add | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxSheet.swift:97-170 | InboxSheet.kt:284-400 |
| 2 | Inbox row, proposal and expense/split cards | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxRow.swift:213,256 | InboxSheet.kt:698,883 |
| 3 | Reconcile cards (update, cancel, refund) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxReconcile.swift (inside the row card) | InboxReconcileText.kt, InboxSheet.kt:698 |
| 4 | Heads Up rows | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxSheet.swift:115 (rows), ViewsInboxHeadsUp.swift:69 | InboxHeadsUp.kt:148 |
| 5 | Inbox toolbar button and count badge | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxSheet.swift:28 | feature/home (existing goldens) |
| 6 | Settings ▸ Smart Inbox section (Download My Data moved to Settings ▸ Account, 12-18) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsSettingsView.swift:142 (Group styledRow) | InboxSettingsSection.kt |
| 7 | Learned Rules page and Edit Rule sheet | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxRulesView.swift:59-70,181-183 | InboxRulesPage.kt |
| 8 | Capture Shortcuts help | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxCaptureHelp.swift:73-90 | InboxCaptureHelpPage.kt |
| 9 | Trip AI sheet: scope, consent, data preview, questions, progress, done | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsTripAISheet.swift:209,362,398 | TripAiSheet.kt |
| 10 | Trip AI Edit Suggestion sheet | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsTripAIDraftCard.swift:541-543 | TripAiEditSheet.kt |
| 11 | Trip AI draft card | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsTripAIDraftCard.swift:187 | TripAiCard.kt:87 |
| 12 | Range calendar | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsRangeCalendar.swift (accent and text tokens) | RangeCalendar.kt |
| 13 | Receipt-scan notice dialog | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsReceiptScannerView.swift:120 (confirmationDialog) | ReceiptScannerScreen.kt:290 (AlertDialog) |
| 14 | "Read with your own Anthropic key" line | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsReceiptReviewView.swift:98 | ReceiptReviewScreen.kt:247 |
| 15 | Smart Inbox in-app capture: Add button and menu (Files, Photos, Scan Document), "Reading and saving on device…" and result line | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsInboxCapture.swift:100-150 | InboxCaptureViews.kt (goldens `feature/inbox/src/test/screenshots/inbox-capture`: add, saving, saved, menu) |
| 16 | Settings ▸ Account: Download My Data row (with Sign Out and Delete Account) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsSettingsView.swift:378 (`accountActionsSection`, the neighbours' row style) | SettingsSections.kt `accountActionsSection` (goldens `feature/settings/src/test/screenshots/account-styles`: actions, busy) |

| 17 | Folders tab, and Lists with its filter row, "Not Used Lately" and folder suggestion | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsGroupsHomeView.swift, ViewsListTidy.swift; `FoldersUITests` (pictures in every style, the smart features off), `V2ShellUITests` (on) | GroupsHomeScreen.kt, HomeList.kt, ListTidyViews.kt (goldens `feature/groups/src/test/screenshots/groups`: groups-home; `feature/home/src/test/screenshots/list-tidy`) |
| 18 | Folder page | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsGroupPage.swift (`styledList`, `styledRow`); gallery `-ClearlistGallery grouppage` | GroupPage.kt (goldens `feature/groups/src/test/screenshots/groups`: group-page, group-page-other-items; with its lists' own rows, `feature/home/src/test/screenshots/folder-page`) |
| 19 | New Group sheet and Add Lists picker | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsNewGroupSheet.swift; gallery `-ClearlistGallery newgroup` | NewGroup.kt (new-group, new-group-empty, add-lists) |
| 20 | Move to Group picker and its confirmation | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsNewGroupSheet.swift (`MoveToGroupSheet`); gallery `-ClearlistGallery movetogroup` | MoveToGroup.kt (move-to-group, move-confirmation, remove-confirmation) |
| 21 | Share sheet: Share group or Share this list only | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsGroupPage.swift (`ShareChoiceContent`); gallery `-ClearlistGallery sharegroup` | ShareChoice.kt (share-choice) |
| 22 | Group People sheet (the People sheet on the group root) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsShareListSheet.swift (unchanged chrome); gallery `-ClearlistGallery grouppeople` | GroupPeople.kt (group-people, list-only-people) |
| 23 | List Rules: presets, switches, following or customised | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsListRulesView.swift; gallery `-ClearlistGallery listrules` | ListRulesPage.kt (rules-everyday, rules-chores, rules-custom, rules-following-group, rules-customised, rules-read-only) |
| 24 | Pending tick row (dashed ring, clock) and the admin banner | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsComponentsItemRow.swift, ViewsPendingTicksSheet.swift; gallery `-ClearlistGallery pendingticks` | PendingTicks.kt, `CheckboxButton` `isPending` (pending-tick, item-row-pending) |
| 25 | Review sheet: approve, reject, approve all | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsPendingTicksSheet.swift; gallery `-ClearlistGallery pendingreview` | PendingTicks.kt `PendingTicksSheet` (pending-review-admin, pending-review-member) |
| 26 | Done and removed history with Restore and Empty history | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsItemHistoryView.swift; gallery `-ClearlistGallery history` | HistoryPage.kt (history-admin, history-member, history-empty-asking) |
| 27 | Bulk-clear undo toast | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsListDetailView.swift (`ToastBar`); gallery `-ClearlistGallery cleartoast` | UndoBar with `cleared_toast` (clear-toast) |
| 28 | Archive with groups: an archived group and its lists, a live group's archived lists (GI-02) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsArchivedListsView.swift (`styledList`, `StyleSectionTitle`, the existing row); gallery `-ClearlistGallery archivegroup` | ArchiveSheet.kt (`ArchivedRow`, `ArchivedGroupHeading`; goldens `feature/home/src/test/screenshots/archive`: groups) |
| 29 | People sheet of a list in a group: "Through {group}" and the note to use the group (GI-02) | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ViewsShareListSheet.swift (the sheet's own chrome); gallery `-ClearlistGallery grouppeoplelist` | ShareListSheet.kt (`ThroughGroupSection`, the leave-via-group note; goldens `feature/sharing/src/test/screenshots/share`: share-in-group-owner, share-in-group-listonly, and the group's own sheet share-group-owner) |
| 30 | Today widget: small, medium, large and the Lock Screen rectangular | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ClearlistWidget/TodayWidget.swift (`WidgetLook`); gallery `-ClearlistGallery widgets` | `today/TodayWidget.kt`; goldens `android/widget/src/test/screenshots/today/` (full, due-only, shopping-only, empty) |
| 31 | Group widget: small, medium, large | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ClearlistWidget/GroupWidget.swift (`WidgetLook`); gallery `-ClearlistGallery widgets` | `group/GroupWidget.kt`; goldens `android/widget/src/test/screenshots/group/` (filled, one-list, empty) |
| 32 | Chores widget: approvals, a child's chores and the notice line | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ClearlistWidget/ChoresWidget.swift (`WidgetLook`, `WidgetNoticeLine`); gallery `-ClearlistGallery widgets` | `chores/ChoresWidget.kt`; goldens `android/widget/src/test/screenshots/chores/` (approvals, approvals-notice, mine-with-waiting, all-done, nothing-to-approve) |
| 33 | Smart Inbox widget: small, Lock Screen circular and inline | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ClearlistWidget/InboxWidget.swift (`WidgetLook`; the accessory families use the system's own look); gallery `-ClearlistGallery widgets` | `inbox/InboxWidget.kt`; goldens `android/widget/src/test/screenshots/inbox/` (n-items, one-item, none, off; small only) |
| 34 | List widget: the P2-I5 families and states, drawn again in the gallery | ✓ ✓ ✓ ✓ ✓ | ✓ ✓ ✓ ✓ ✓ | ClearlistWidget/ClearlistWidgetViews.swift; gallery `-ClearlistGallery widgets` | `android/widget` goldens |
| 35 | Shopping Live Activity: Lock Screen card and Dynamic Island (compact, expanded, minimal) | ✓ ✓ ✓ ✓ ✓ | G G G G G | ClearlistWidget/ShoppingActivityViews.swift (`ShoppingCardView`, `ShoppingIsland`); ShoppingActivityWidget.swift (the island's regions); gallery `-ClearlistGallery widgets` (Live Activities) | AndroidShoppingNotices.kt (`NoticeColors`); unit tests `ShoppingNotificationsTest`, no golden |
| 36 | Trip day Live Activity: Lock Screen card and Dynamic Island; Android: the Now and Next notice | ✓ ✓ ✓ ✓ ✓ | G G G G G | ClearlistWidget/TripNowNextLiveActivity.swift (`TripCardView`, `TripSmallView`); gallery `-ClearlistGallery widgets` (Live Activities) | AndroidNowNext.kt (`NoticeColors`); unit tests `NowNextNotificationTest`, no golden |
| 37 | Event countdown Live Activity: Lock Screen card and Dynamic Island; Android: the Event notice | ✓ ✓ ✓ ✓ ✓ | G G G G G | ClearlistWidget/EventCountdownActivityWidget.swift (`EventCountdownCardView`); gallery `-ClearlistGallery widgets` (Live Activities) | AndroidEventCountdown.kt (`NoticeColors`); unit tests `EventCountdownNotificationTest`, no golden |
| 38 | Share sheet: "Code for a Watch" (the invite row's button and the code sheet), hidden while the standalone switch is off | G G G G G | ✓ ✓ ✓ ✓ ✓ | ViewsShareListSheet.swift:404-416 (the button in `inviteRow`), :1010 (`JoinCodeSheet`, on the style's canvas with the code on the style's card) | ShareListSheet.kt (`CodeForWatchRow`, `WatchCodeDialog`); goldens `android/feature/sharing/src/test/screenshots/share/` (share-owner-watchcode, share-watchcode-counting, share-watchcode-expired) |
| 39 | Apple Watch home; Wear OS home | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatch Watch App/WatchHomeView.swift` (`WatchLook`, the style from the context) | `wear/.../ui/WatchHomeScreen.kt`; goldens `android/wear/src/test/screenshots/watch-styles/home-<style>-<shape>.png` |
| 40 | Apple Watch list detail; Wear OS list detail | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatch Watch App/WatchListDetailView.swift` (`WatchLook`) | `wear/.../ui/WatchListDetailScreen.kt`; goldens `watch-styles/detail-<style>-<shape>.png` |
| 41 | Apple Watch Shopping; Wear OS Shopping | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatch Watch App/WatchShoppingView.swift` (`WatchLook`) | `wear/.../ui/WatchShoppingScreen.kt`; goldens `watch-styles/shopping-<style>-<shape>.png` |
| 42 | Apple Watch Approvals; Wear OS Approvals | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatch Watch App/WatchApprovalsView.swift` (`WatchLook`) | `wear/.../ui/WatchApprovalsScreen.kt`; goldens `watch-styles/approvals-<style>-<shape>.png` |
| 43 | Apple Watch Chores; Wear OS Chores | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatch Watch App/WatchChoresView.swift` (`WatchLook`) | `wear/.../ui/WatchChoresScreen.kt`; goldens `watch-styles/chores-<style>-<shape>.png` |
| 44 | Apple Watch Add Item; Wear OS Add Item | — | G G G G G | `ClearlistWatch Watch App/WatchAddItemView.swift` (the system's own text entry, no `WatchLook`) | `wear/.../ui/WatchAddItem.kt` (`LocalWatchLook`); no golden |
| 45 | Watch complication: List (the ring and the count left) | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ClearlistWatchWidgets/WatchListComplication.swift` (`WatchComplicationLook.swift`); previews only | `wear/.../complication/WatchComplications.kt` (the ring's colour); goldens `complication/list-ring-<progress or done>-<style>.png` |
| 46 | Watch complication: Next Stop (iOS) and next items (Wear) | — | — | `ClearlistWatchWidgets/WatchNextStopComplication.swift` (system text and colours) | `wear/.../complication/WatchComplications.kt` (`nextItems`, `nextStop`: text only; the goldens are Native only) |
| 47 | Wear OS tile: home-style tile, chores tile (done, empty, progress, approve, mine, none) | — | ✓ ✓ ✓ ✓ ✓ | watchOS has no tiles (its complications are rows 45 and 46) | `wear/.../tile/ClearlistTileService.kt`, `tile/ChoresTileService.kt`; goldens `android/wear/src/test/screenshots/tile/` (round and square) |
| 48 | Smart Inbox calendar: clash line, the question after the tap, what Undo did (ARCHITECTURE A9) | G G G G G | ✓ ✓ ✓ ✓ ✓ | `ViewsInboxCalendar.swift` (`warningText` and an icon, inside the existing card; system alerts) | `feature/inbox/.../InboxCalendarViews.kt`; goldens `feature/inbox/src/test/screenshots/inbox-calendar/` |
| Total | | 185 of 225 | 215 of 235 | | |

Before this change: iOS 30 of 70 (Native on every row, plus rows 6, 12, 13, 14 in the other four styles); Android 14 of 70 (the inbox toolbar in all five styles, and Native on nine screens; the others had no per-style golden and four drew a fixed 12 dp card).

## What changed

- **iOS.** New `styledCard()` (`UtilitiesStyle.swift`): the style's card radius and, outside Native, a hairline in `theme.separator`. Inbox lists, Learned Rules, Capture Shortcuts and the trip AI lists now use `styledList()` and `styledRow()` as Household and Loyalty do; the empty state uses `styledCanvas()`. The inbox badge text uses `onAccentFill` outside Native, because Ledger's and dark Tint's accent is near-white or near-black; Native keeps white. The trip AI draft card takes `theme.cardRadius` (12 in Native). The range calendar's selected-day text uses `Theme.current.text` (equal to the label colour in Native).
- **Android.** New `Modifier.styledCard()` (`core/designsystem/.../component/StyledCard.kt`), the port of the above, used by the inbox proposal and expense/split cards, Heads Up rows and (as radius) the trip AI draft card.
- **Screenshots.** New goldens only; no existing golden changed. Folders: `feature/inbox/src/test/screenshots/inbox-styles` (every-group, empty, heads-up, reconcile-update: 40), `feature/settings/.../inbox-styles` (settings-on, settings-off, rules, rules-empty, capture-shortcuts: 50), `feature/trip/.../trip-ai-sheet-styles` (scope, consent, data-preview, questions, progress, done-ready: 60), `trip-ai-card-styles` (4 states: 40), and `edit-<style>-<mode>` (the Edit Suggestion sheet: 10) in `trip-ai-sheet-styles`, `core/designsystem/.../range-calendar` (range, awaiting-last: 20), `feature/receipts/.../receipts` (`scanner-notice-*` 10, `review-personal-key-*` 10).
- **iOS gallery.** `-ClearlistGallery inbox | inboxrules | inboxhelp | rangecalendar | tripai` (`UtilitiesStyleGallery.swift`, `ViewsHomeView.swift`, `ViewsTripRootView.swift`); `StylesAndKindsUITests.newerScreensShow(in:)` captures each in all five styles. It is not in `check.sh`'s list and needs a simulator, so it has not run.

## Groups, item rules and List Rules (rows 17-27, GI-01)

- **iOS.** Every screen draws through `styledList`, `styledRow`, `styledCard`, `styledCanvas`, `appFont` and `StyleSectionTitle`; the preset chips take `theme.selection`. The pure views (`ListRulesForm`, `ItemHistoryContent`, `PendingTicksContent`, `ShareChoiceContent`, `GroupCard`) take values, so `UtilitiesGroupGallery.swift` draws them with no server: `-ClearlistGallery groupcard | grouppage | newgroup | movetogroup | sharegroup | grouppeople | listrules | pendingticks | pendingreview | history | cleartoast`, captured in all five styles by `StylesAndKindsUITests.newerScreensShow(in:)`.
- **Compile-checked only.** The simulator is blocked, so none of rows 17-27 has been looked at on screen in any style.
- **Android (GA-01).** Every row draws through `ClearlistTheme` tokens, the Form rows and `Modifier.styledCard()`, with a Roborazzi golden per style, light and dark: 240 in `feature/groups/src/test/screenshots/groups` (24 states plus the pending row, ×10), 20 in `feature/home/src/test/screenshots/home-groups`. New goldens only; no existing golden changed. The Android screens are compile- and golden-checked, not looked at on a device or emulator.
- **Widgets and Watch (GI-02).** The pending glyph (a clock in place of the circle, read as "Waiting for approval") is the system's own symbol in the widget and Watch rows. The Watch follows the style too since WW-3 (rows 39-44 below), so this sentence is out of date. Android's List and Now and Next widgets follow the style (Match App, a fixed style or Material You): Roborazzi goldens in `android/widget/src/test/screenshots/` cover each look, light and dark (`docs/widgets/DESIGN.md`, Build notes (WA-1)). The pending glyph is the same in all five.

## Notes and exceptions

- **Row 13, the scan notice.** iOS uses a `confirmationDialog` and Android an `AlertDialog`: system dialogs, acceptable unstyled as for the peers. Android goldens show the sheet beneath it per style.
- **Share extension result (iOS `ClearlistShare`, Android `InboxShareScreen.kt`).** Not scored. It reproduces Apple's system share sheet chrome (`ShareColors`), which no style touches on either platform.
- **Row 10, the Edit Suggestion sheet.** Reached on Android through the trip harness (stop, day chip, a draft's Edit) and on iOS through `-ClearlistGallery tripaiedit` (`GalleryTripAIEdit`, the sheet over a sample draft; added to `newerScreensShow(in:)`).
- **Android layout differs by design.** iOS draws the inbox rows as list rows (Tint's row fill is its field grey); Android draws cards straight on the canvas, so in Tint the hairline carries the card edge. Native on both is unchanged.
- **Range calendar day tiles** keep a 10 pt radius in every style, as the existing event-sheet and stop-sheet goldens pin.
- **Not verified on screen.** The simulator is blocked, so the iOS look in the four other styles is compile-checked only.

## Widgets, phase 2 on iOS (rows 30-34, WI-2b)

- **iOS.** Every widget draws through `WidgetLook` (the five styles' palette, type and shapes, `docs/widgets/DESIGN.md` §3) and `WidgetStyled`, so each follows Match App or a fixed style, light and dark, and the tinted and clear Home Screen rendering. Each file has a `#Preview` per style and family, and per state (empty, notice, hidden).
- **Gallery.** `-ClearlistGallery widgets` (`UtilitiesWidgetGallery.swift`, Debug only) draws every widget at each family's point size in the style `-ClearlistStyle` names; `WidgetGalleryUITests.testEveryWidgetDrawsInEveryStyleLightAndDark` attaches a screenshot per widget, style and scheme. Nothing compares the images.
- **Compile-checked only.** The simulator is blocked, so none of rows 30-34 has been looked at on screen, in the canvas or on a device. The accessory families (circular, rectangular, inline) use the system's own look in every style, as `W4` says.
- **Android.** Rows 30-33 follow the style on Android too (WA-2a and WA-2b). Their goldens are in `android/widget/src/test/screenshots/`, every state in all five styles, light and dark.

## Widgets, Live Activities, Watch and Wear, phase 3 (rows 35-47, P3-D1)

- **Totals.** `G` means the code follows the style and no golden exists. `—` means the surface does not change with the style (or the platform has no such surface), so it is not counted. Rows 35-47 add 50 possible cells on iOS and 60 on Android. The Total row counts ✓ only: every other counted cell is `G`, so every counted surface follows the style (iOS 35 `G` cells, Android 20), and the `G` ones still want a look on a device.
- **Compile-checked or golden-checked only.** Nothing in Phase 3 has been run on a device, and no picture of the Watch, the island or a Live Activity was taken for review (WI-3, WW-3). By platform:
  - **iOS Live Activities** (rows 35-37): compiled, with the Live Activity section of `-ClearlistGallery widgets`. `WidgetGalleryUITests` checks that the section draws, and nothing compares the images.
  - **iOS Watch** (rows 39-43, 45): compiled and unit-tested. The screens and the list complication have no gallery or golden, so their cells are `G`.
  - **Android notices** (rows 35-37): unit tests only (WA-3). No notification layout is rendered in a screenshot, so the cells are `G`.
  - **Code for a Watch** (row 38): on Android, goldens for the row and the dialog. The test sets `WatchCodeUi(available = true)`, so the golden shows the row even though the app hides it (`WatchCodes.isOn` is `BuildConfig.WATCH_STANDALONE`, false). On iOS the button is hidden while `WatchStandalone.isEnabled` is off, and `JoinCodeSheet` draws on the style's canvas with the code on the style's card (`styledCanvas`, `styledCard`), with no gallery entry, so the iOS cells are `G`.
  - **Wear OS** (rows 39-47): goldens (WO-3). The list ring is drawn in each style. The text complications (rows 46, Next Stop and next items) have Native goldens only, because their text does not change with the style.
- **Shape of the Android Watch goldens.** In `watch-styles`, the square shape exists only for Native (`WatchStylesScreenshotTest`'s `only()`). Every style has the round shape.
- **Android has no Lock Screen families.** Row 30's rectangular, and row 33's circular and inline, have no Android counterpart (DESIGN §3.6), so those Android cells cover the Home Screen sizes only.
- **Running activities.** A Shopping activity restyles when the style changes. A Trip day or Event activity keeps its style until its next update (WI-3).
- **Watch icon.** The Apple Watch keeps its own `AppIcon` in every style, because watchOS has no alternate-icon API (DESIGN §8.7). The Wear OS launcher icon follows the style: five activity aliases in `android/wear/src/main/AndroidManifest.xml` (Native, Ledger, Tint, Soft, Compact), set on the phone (DESIGN §9.4).
- **Copy.** Every new string in this phase is OWNER REVIEW, as the build notes list it.

## ClearList V2: Where to Stay (G6)

| Screen | iOS | Android (Native Ledger Tint Soft Compact) | Android source |
|---|---|---|---|
| Where to Stay sheet: inputs, map, options and preview | not checked | ✓ ✓ ✓ ✓ ✓, light and dark; the map is its drawn stand-in | TripStaySheet.kt, TripStayParts.kt (goldens `feature/trip/src/test/screenshots/trip-stay`) |

## ClearList V2: what a list is for, places and Kept for Later (U4, iOS)

Built from the shared style parts. No screenshot or UI test has been run for these, in any style.

| Screen | iOS | Android |
|---|---|---|
| What This List Is For sheet | not checked | see Android's own entry |
| Ranked places in the item review | not checked | see Android's own entry |
| Kept for Later: move bar, suggested list card | not checked | see Android's own entry |
| Show in Another List, parts to share | not checked | see Android's own entry |
| Where Things Usually Go, Your Rules (Settings) | not checked | see Android's own entry |

## Android pictures, final V2 pass (22 December 2026)

The Roborazzi pictures were recorded again where the app's drawing had changed, and the changed and new ones were looked at (contact sheets; no device or emulator). iOS was compared by reading its Swift source only: no simulator ran, so nothing here says anything new about the iOS columns above.

| Android page | Styles drawn (light and dark) | Largest text | Right to left | Source |
|---|---|---|---|---|
| Recipe library, recipe page, week plan, shopping preview | all five | all five | all five | RecipeScreenshotTest (`v2-recipe-*`) |
| Cooking: plan, cooking, together, running bar | all five | all five | all five (320 dp: Native) | CookingScreenshotTest (`cooking/`) |
| Start Cooking on the recipe page and week plan | all five | not drawn | not drawn | CookingEntryScreenshotTest (`v2-cook-*`) |
| What's at Home and its form | all five | all five (light) | not drawn | PantryAndStepsScreenshotTest (`v2-pantry*`) |
| Recipe editor: step order | all five | all five (light) | not drawn | PantryAndStepsScreenshotTest (`v2-recipe-editor-steps`) |
| List ▸ Details menu and "Some items are hidden" | all five | all five (light) | not drawn | ListDetailsHiddenScreenshotTest (`details-*`) |
| Smart Inbox: File by Hand row, nothing-found row | all five | File by Hand only (light) | not drawn | InboxStylesScreenshotTest (`inbox-styles/`) |
| Smart Inbox: adding to the calendar (the clash line, the two questions, what Undo did) | all five | all five | all five | InboxCalendarScreenshotTest (`inbox-calendar/`) |
| Home: Kept for Later row | all five | all five (light) | not drawn | DashboardScreenshotTest (`dashboard/home-kept-*`) |
| Ask sheet, preview, cards, a change that names its list, a booking's move | all five | all five | all five | AskScreenshotTest (`feature/home` `ask/`) |

Not checked here: Settings ▸ the "words your lists have learned" page, which another branch is still changing; its pictures are to be recorded after it.

Faults fixed in this pass: group rows' separators now start under the text in Ledger, Soft and Compact; sheet bar buttons (Done, Cancel, Back) have a faint edge on the white page of Ledger and Tint light, so they no longer disappear (this shows on older pages too); a waiting capture's Dismiss button keeps its shape in every style.

Seen and left: at the largest text the booking review's title is cut to "R…"; right to left with English sample text moves full stops and numbers to the wrong end; Ledger's pop-up menus have hardly any edge; the Android group page shows the list marker where iOS shows the list's emoji.

## Lists the AI may see (A13, iOS)

Built with the shared style parts and **not yet looked at** in any style. Tour pages (`-ClearlistTourPage`): the five below and `lists-review`.

| Screen | Tour page | iOS (Native Ledger Tint Soft Compact) | iOS source |
|---|---|---|---|
| Settings ▸ Smart Inbox: the switch off, with what was learned | `lists-about` | not yet looked at | ViewsListAbout.swift `ListAboutSettingsRows` |
| The same, switch on | `lists-about-on` | not yet looked at | ViewsListAbout.swift `ListAboutSettingsRows` |
| The same where the phone's own model reads the lists | `lists-about-phone` | not yet looked at | ViewsListAbout.swift `ListAboutSettingsRows` |
| Private Lists | `lists-private` | not yet looked at | ViewsListAbout.swift `PrivateListsView` |
| Choose What Stays Private (the look before anything goes) | `lists-review` | not yet looked at | ViewsListAbout.swift `PrivateListsView`, `ListReviewRow` |
| A list's own settings: its lock and what it is for | `list-settings-ai` | not yet looked at | ViewsListAbout.swift `ListAccessSections` |
| The mark on Lists and the one suggestion in the inbox | none | not yet looked at | ViewsListAbout.swift `PrivateListMark`, `ListAccessOfferSection` |
