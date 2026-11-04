# Accessibility: TalkBack, font scale, touch targets

What M14a checked and changed. The iOS app is the reference: its VoiceOver labels, hints, values and traits (inventory §6), its Dynamic Type, its 44-point targets. Commands run from `android/`, as in README.md.

## 1. TalkBack

**Every iOS accessibility modifier has its Android twin.** iOS sets 155 (`accessibilityLabel`, `Hint`, `Value`, `AddTraits`, `Element(children:)`, `Hidden`, `Action`, one announcement) across the app, the share extension and the Live Activity. Each was checked against the Android element it belongs to:

| | |
|---|---|
| Match | 132 (130 in M14a, Scan List's 2 in M12q): the label as `contentDescription` (or the merged text reads it), a value as `stateDescription`, `.isHeader` as `heading()`, `.isSelected` as `selected`, `.isButton` as `Role.Button`, `children: .combine` as `mergeDescendants`, `.ignore` plus a label as `clearAndSetSemantics`, a hidden image with no label, a named action as a custom action, the Undo bar's announcement as a live region |
| Fixed in M14a | 4, below |
| No Android twin | 19: the Live Activity's 16 (Android's shopping notification instead), the forced emoji keyboard's field (the Jetpack emoji picker), ContentView's temporary-store banner (none on Android) |

Fixed:

- **An item row read its texts, then "Double-tap to Milk, details".** iOS's row button is labelled "Milk, details" (ViewsListDetailView.swift:850), apart from its checkbox; the row's merged node now says that, as `contentDescription`.
- **Shopping mode read each row's emoji.** iOS hides it (ViewsShoppingModeView.swift:750); it is now hidden.
- **Hints read as "Double-tap to Shows the list's items".** TalkBack says "Double-tap to" before an action's label, so iOS's hints are worded to follow it, as the checkbox's already were ("mark collected"): "show the list's items" (ViewsArchivedListsView.swift:137), "show the event details" (ViewsListEventSheet.swift:165), "manage who it's shared with" (ViewsListDetailView.swift:1923), "choose who's getting it" (:839). **Owner decision**: Android wording of iOS's hints.

Found by the screen walk (§3) and fixed:

- **A sheet's dim was an unlabelled button** filling the screen (a tap on it closes the sheet). VoiceOver never lands on iOS's dimming view; TalkBack now doesn't either, and closes a sheet with the grabber's Dismiss action or Back, as before.
- **An opened swipe button on a short row was unlabelled**: it draws its symbol alone below 91 dp. Each now has its action's name and the button role (the row also offers every action in TalkBack's actions menu, as before).

## 2. Font scale

iOS's text styles (`Font.app(.body)`) follow Dynamic Type; most of its text is `Font.app(size:)`, `fixedSize` (UtilitiesStyle.swift:464-480), which doesn't. Android sets every size in sp (inventory §3.6), so at Android's largest scale, 2.0, all text doubles: lines wrap, rows grow and lists scroll, and text shrinks to fit only where iOS lets it (Analytics' nutrition figures, `minimumScaleFactor(0.8)`), by a fifth of its scaled size at most. `FontScaleScreensTest` records the main screens at 2.0 (`app/src/test/screenshots/fontscale/`) and fails on text cut off: a line wider than its box, more than half a line below it, or words lost past `maxLines` with no "…". Found and fixed:

- **Placeholders lost words** ("Search lists and", "Add an"): they now end in "…", as iOS's do.
- **Settings ▸ Style's names were cut** ("Nativ", "Ledge"): when a name is wider than its share of the row, each swatch takes the widest name's room and the row scrolls sideways.
- **Analytics ▸ Categories' percentages lost their "%"**: the column is iOS's 36 dp at least and grows to fit.

Ellipsised text is allowed where iOS also keeps it to a line (a list's name on Home, a category on Analytics).

## 3. Touch targets: 44 pt and 48 dp

iOS's minimum is 44 × 44 points (Human Interface Guidelines), and the app sizes its buttons to it (`frame(minWidth: 44, minHeight: 44)` in 14 views). Android's is 48 × 48 dp: Android's accessibility guidelines and Material set it, and the Accessibility Test Framework's touch-target check, which Play's pre-launch report runs, fails anything smaller. Android takes 48, its own platform's rule, as the app takes Android's back gesture and share sheet.

Compose reaches past an element drawn smaller than 48 dp: a touch within the 48 dp around it goes to it (`ViewConfiguration.minimumTouchTargetSize`), even inside a larger clickable around it, but not inside another element, and where two such reaches meet each gets the half nearer to it. So a 44 dp button keeps iOS's look and still has 48 dp to touch when nothing else is within 2 dp of it. Where neighbours took that space, the layout changed:

| Where | iOS | Android now |
|---|---|---|
| Native's list toolbar (Share, More) and Analytics' (Export Spending, Receipts) | two 44-point buttons side by side on one capsule | 4 dp apart on it |
| Analytics' period picker (1W … All) | capsules 6 apart, under the section picker | 9 apart, 3 dp lower |
| A list's Start Shopping | its text and 10 above and below (39 dp) | 48 dp tall |
| A list's Collected title | the title's line, 15 dp, toggles the group | the whole 52 dp row |
| The add bar's camera and barcode buttons | 38 wide | 48 wide |
| Compact's add bar mic | 40 points, 2 from the barcode button | 4 from it |
| Compact's Quick Add chips | 30 tall, 8 above and below | 9 above and below |
| Ledger's suggested words (and More…) | 36 tall, 2 above and below (More… its line) | 6 above and below (More… 36 tall) |
| Settings ▸ Default Accent Color | 30-point circles 10 apart | 18 apart |
| Scan List's Select All / Deselect All (M12q) | its 13-point line in the section header, 47 points between the bar's buttons and the card | the header's 48 dp, 2 below the buttons so Rescan keeps its reach; the card 3 lower |

`AccessibilityScreensTest` walks each main screen's semantics (Home, a list, Item Details, Settings, shopping mode, Analytics, a list in each of the other four styles, whose add panels, toolbars and rows are their own, and Scan List's sources and lines, M12q) and works out what Compose gives each element to touch, its neighbours taken into account; it fails on anything under 48 × 48 dp, on anything a person can tap, hold, type in or toggle that has no label, on anything tapped that has no role for TalkBack to say (button, tab, switch: VoiceOver says iOS's traits; a field and a toggle say what they are themselves), and on a screen with no heading (iOS's navigation titles and section headers are headers to VoiceOver). The window's top edge doesn't stop a reach (the status bar, drawn over edge to edge, takes touches for the app; Robolectric's windows have none).

## 4. The Accessibility Test Framework

`AccessibilityScreensTest` also runs Google's Accessibility Test Framework (`ui-test-junit4-accessibility`, `enableAccessibilityChecks`) over every window of each main screen. Under Robolectric, though, ATF 4.1 evaluates no Composable content (its results say "Composable content is not evaluated in this environment"), so it checks only the views around Compose; `AccessibilityChecksTest` pins that, and fails once ATF starts evaluating Compose here, when its findings would count. The screen walk (§3) covers what its checks would have caught (unlabelled elements, small targets); contrast and the rest are device checks (§5).

## 5. On a device (not yet checked)

- **TalkBack** on the emulator: Home (Settings, Archived lists (n), each row "Groceries, …", New list), a list (the toolbar, a row "Milk, details" with its checkbox "Milk, Not collected, Double-tap to mark collected", Who's getting it, Collected's "Show collected items, 3 collected", swipe actions in the actions menu), Item Details (Add Emoji/Change Emoji, Decrease/Increase Quantity, Remove Photo), Settings (each style "Native: Familiar iOS lists, selected"), shopping mode (Close Shopping Mode, Shopping progress, each row's Collect action), Analytics (the section and period tabs, each chart read as one element), a sheet's grabber (Expand, Collapse, Dismiss), Scan List (each line read as its name alone, "Selected" while chosen, a button; "6 items found" a heading).
- **Accessibility Scanner** (ATF on the device) over the same screens, for contrast and anything the walk can't see.
- **Font size and display size at their largest** (Settings ▸ Display), the same screens.
