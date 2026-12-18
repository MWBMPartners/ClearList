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

Found with TalkBack on the emulator (iteration 115, §5) and fixed; `TalkBackScreensTest` walks each main screen's unmerged semantics, as Compose hands them to TalkBack, for each kind:

- **A label read with the words it labels.** Compose reads a merged element's `contentDescription` *before* its children's words, not in place of them as an iOS `accessibilityLabel` does: an item row read "Milk, details. Milk. Button" (and a note or quantity after it). The row's own words are hidden from TalkBack (`hideFromAccessibility`, ItemRow's `labelledByRow`; tests still find them); it reads "Milk, details. Button", its checkbox and Who's getting it apart.
- **A stop inside a button.** The Collected toggle read "Show collected items", then its title again, "Collected. 1. Heading", as a stop of its own. The title is the toggle's face now (StyleSectionTitle's `labelledByParent`) and the toggle is the heading: "3 collected. Show collected items. Button. Heading".
- **Text out of TalkBack's order.** The mic tip is a text with an icon in its line, so not a leaf: Compose leaves it out of the order it gives TalkBack, and TalkBack focuses it anyway, as text with nothing focusable around it, wherever its own search finds it: between a list's last row and that row's checkbox. It is one merged stop now, after the add bar.
- **Actions TalkBack couldn't reach.** A sheet's grabber had Expand, Collapse and Dismiss and no words, and TalkBack focuses only what is merged, acts or speaks, so it was never focused and its actions menu never offered them. It reads "Sheet Grabber", UIKit's label for its own; Expand, Collapse and Dismiss work from TalkBack's actions menu.
- **"Not selected" before every row.** Shopping rows, Quick Add chips, the add bar's suggestions, Ledger's suggested words, Shake's suggestions and Quick Add More's rows set `selected = false` until done, which TalkBack reads as "Not selected"; iOS adds `.isSelected` only when it is (ViewsComponentsSwipeableRow.swift:33) and says nothing otherwise. They set it only when true. Pickers (styles, accent colours, list kinds, currencies, tabs, radio buttons) keep Android's "Not selected" for the options not chosen, as Android's own pickers say it.

## 2. Font scale

iOS's text styles (`Font.app(.body)`) follow Dynamic Type; most of its text is `Font.app(size:)`, `fixedSize` (UtilitiesStyle.swift:514-531), which doesn't. Android sets every size in sp (inventory §3.6), so at Android's largest scale, 2.0, all text doubles: lines wrap, rows grow and lists scroll, and text shrinks to fit only where iOS lets it (Analytics' nutrition figures, `minimumScaleFactor(0.8)`), by a fifth of its scaled size at most. `FontScaleScreensTest` records the main screens at 2.0 (`app/src/test/screenshots/fontscale/`) and fails on text cut off: a line wider than its box, more than half a line below it, or words lost past `maxLines` with no "…". Found and fixed:

- **Placeholders lost words** ("Search lists and", "Add an"): they now end in "…", as iOS's do.
- **Settings ▸ Style's names were cut** ("Nativ", "Ledge"): when a name is wider than its share of the row, each swatch takes the widest name's room and the row scrolls sideways.
- **Analytics ▸ Categories' percentages lost their "%"**: the column is iOS's 36 dp at least and grows to fit.

Ellipsised text is allowed where iOS also keeps it to a line (a list's name on Home, a category on Analytics).

**The largest font and display size together** (iteration 115, on the emulator: a Pixel 9's largest display size is 540 dpi, 320 × 718 dp, beside font scale 2.0) found what 2.0 at 360 dp didn't. `LargestDisplayScreensTest` records the main screens there (`app/src/test/screenshots/largest/`), and both tests now also fail on a word split across two lines and on a text running into the next on its line, less than 4 dp from it (`TextFit`; a centred line may measure a pixel past the box its text is rounded to, as Done Shopping's does, drawn whole). Fixed:

- **Item Details' price split "0.00"** across two lines in iOS's 70-point field: the field grows with its text's size.
- **Labels ran into their values** ("CreatedNov 4, 2026 a…", "Category🍞 Bakery", "Estimated Price£", Settings' "Version1.0 (1)"): SwiftUI's `Spacer` keeps 8 points, Android's weighted `Spacer` none. Item Details' rows are `LabelValueRow`: the value at the trailing edge, 8 dp from the label, or under it when the label's longest word and the value can't share the line, as a Form lays out its rows at iOS's accessibility sizes. Side by side it lays out exactly as the Rows it replaces (no screenshot at the usual sizes changed).
- **"Enable AI & Automation" split "Automation"** beside its switch: a switch goes under its title when the title's longest word won't fit beside it (Settings' and the shared form's toggle rows).
- **"Grocery / Shopping" lost its letters** (Settings ▸ Default List Type, stacked): the value ends in "…", as iOS's menu picker's does.

At those sizes the list screen shows about three rows between its header and its add panel, as iOS's layout would if its text grew (iOS pins both too); everything stays reachable by scrolling.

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
| Settings ▸ Default Accent Colour | 30-point circles 14 apart, each with a 44-point target | 18 apart |
| Scan List's Select All / Deselect All (M12q) | its 13-point line in the section header, 47 points between the bar's buttons and the card | the header's 48 dp, 2 below the buttons so Rescan keeps its reach; the card 3 lower |
| New List's and Icon & Colour's colour circles | 34-point circles 12 apart, each with a 44-point target | 14 apart |
| A list's Collected "Clear" | a 44-point target over the row's padding | 48 dp around the pill, which stays where it was drawn |
| AI Shortcuts' "How to Set Up" and its action | a `DisclosureGroup` and a button 10 apart | 48 dp tall each |

Where nothing else is near, an element keeps its 44 dp and relies on Compose's reach. Where it's only a target around something smaller (a row, a box around a glyph or a pill), it's at least `MinTouch` (48 dp, `core/designsystem`).

`AccessibilityScreensTest` walks each main screen's semantics (Home, a list, Item Details, Settings, shopping mode, Analytics, a list in each of the other four styles, whose add panels, toolbars and rows are their own, and Scan List's sources and lines, M12q) and works out what Compose gives each element to touch, its neighbours taken into account; it fails on anything under 48 × 48 dp, on anything a person can tap, hold, type in or toggle that has no label, on anything tapped that has no role for TalkBack to say (button, tab, switch: VoiceOver says iOS's traits; a field and a toggle say what they are themselves), and on a screen with no heading (iOS's navigation titles and section headers are headers to VoiceOver). The window's top edge doesn't stop a reach (the status bar, drawn over edge to edge, takes touches for the app; Robolectric's windows have none).

## 4. The Accessibility Test Framework

`AccessibilityScreensTest` also runs Google's Accessibility Test Framework (`ui-test-junit4-accessibility`, `enableAccessibilityChecks`) over every window of each main screen. Under Robolectric, though, ATF 4.1 evaluates no Composable content (its results say "Composable content is not evaluated in this environment"), so it checks only the views around Compose; `AccessibilityChecksTest` pins that, and fails once ATF starts evaluating Compose here, when its findings would count. The screen walk (§3) covers what its checks would have caught (unlabelled elements, small targets); contrast and the rest are device checks (§5).

## 5. On a device (iteration 115)

Checked on the API 37 emulator (Pixel 9, Google Play image, TalkBack 17.0), mostly on the debug-signed release build, with the debug build's style gallery for Analytics' charts and a fuller Home. TalkBack was driven through the emulator console (`adb emu event mouse`: its touches are real to TalkBack, where `adb shell input`'s swipes weren't always recognised) and read from its verbose log (TalkBack ▸ Developer settings ▸ Log output level, "Speaking fragment text=…"). `uiautomator dump` restarts TalkBack, so the walks used only gestures.

- **TalkBack, as §5 asked:**
  - Home: "Settings. Button", "Archived lists (1). Button", "Lists. Heading", the search field, each section a heading, "New List. Button", the tabs ("selected. Lists. Tab. 1 of 2"). A row reads "Button. Groceries. 4": TalkBack says a merged row's role first when its words come from a layout inside it, and after them when they are its direct children (Buy Again's card: "🔄. Buy Again. From Tesco · 27 Oct 2026. Button"). VoiceOver says "Groceries, 4, Button". Left as TalkBack reads it.
  - A list: "Milk, details. Button" (after the fix above), its checkbox "Not collected. Milk. Check box" then "Double-tap to mark collected"; TalkBack orders state, name, role, where VoiceOver reads iOS's "Milk, Not collected, Button, Double-tap to mark collected". "4 collected. Show collected items. Button. Heading", "Clear 4 collected items. Button", "Start Shopping. Button", the chips, the add bar's field and its three buttons, the tip. The swipe actions are in TalkBack's actions menu (Collect, Delete), and Collect from it collects. Who's getting it needs a shared list (D4).
  - Item Details: "Item Details. Heading", "Done. Button", "None. Add Emoji. Button", the name field, "Add Photo. Button", "Off. Due. Switch", "Decrease Quantity. Button", "1", "Increase Quantity. Button", Unit and Category as drop-down lists, the price field, Notes, Info, "Delete Item. Button". Remove Photo needs a photo (the emulator has none).
  - Settings: "Selected. Native: Clean, familiar lists. Button" and "Not selected. Ledger: Black and white, editorial. Button" and so on, the Light & Dark radio buttons ("1 of 3"), the accent colours ("1 of 11"), every switch with its state, every button, the About rows.
  - Shopping mode: "Close Shopping Mode. Button", "4 of 5 items", "4 of 5 items collected. Shopping progress", each aisle a heading, each row its name with "Actions available" (Collect, which collects), "Show Collected (3). Button", "Done Shopping. Button"; the summary keeps TalkBack in itself ("✅", "4 of 5", "items collected", Scan Receipt, Finish, Keep Shopping), as iOS's reads its emoji too. TalkBack announced the shopping notification once, when it was first posted ("Progress. Next: Bananas, 4 of 8 items · 🥬 Produce"); updates weren't announced.
  - Analytics: the toolbar's two buttons, "Analytics. Heading", the section tabs ("selected. Overview. Tab"), the period tabs, each figure, "Spending by Category: Dairy & Eggs, £20.58, 35%; …" as one element, then the legend's rows (iOS reads its legend's texts one by one too).
  - A sheet's grabber (after the fix above): "Sheet Grabber", "Actions available"; Expand raised the Start Shopping sheet to large, Collapse lowered it, Dismiss closed it and TalkBack went back to Start Shopping. The dim is never focused, and touching it says nothing.
  - Headings: every screen has them (titles, sections, Item Details' DETAILS, NOTES and INFO, which TalkBack reads in capitals as drawn; iOS writes them "Details" with `.textCase(.uppercase)` and doesn't mark them as headers).
  - ar-XB: TalkBack reads the pseudo-locale's words; its own words ("selected", "1 of 2") stay English, as TalkBack has no ar-XB.
- **Accessibility Scanner** couldn't be installed: Play Store needs a Google account, and the emulator has none (signing in would take the owner's). So ATF hasn't evaluated Compose content on a device yet, contrast included (§4). Worked out from the design tokens instead, these iOS colours are below ATF's 4.5:1 for text, so Play's pre-launch report (M14g), which runs ATF, will likely list them: UIKit's placeholder (`#3C3C43` at 30%, 1.7:1 on white), Item Details' tertiary label (`#BBBBC1`, 1.7:1, "Created"), Native's textTertiary (`#8A8A8E`, 3.1:1 on the canvas: the mic tip, "Added 2 hr ago"; since raised to `#6E6E73`, 4.5:1, in both apps), white on systemGreen (2.2:1, Done Shopping), Settings' half-strength captions (4.0:1). **Owner decision**: keep iOS's colours (both apps read the same) or darken them on Android, and on iOS (an iOS note).
- **The largest font size (2.0) and display size (540 dpi)** on Home, a list, Item Details, Settings, shopping mode and Analytics: the fixes in §2. Nothing else was cut off or out of reach; lists' names, Analytics' "highest (…" and "Basket Trac…" end in "…" where iOS also keeps them to a line.
