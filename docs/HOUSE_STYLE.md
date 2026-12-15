# ClearList house style (the rules the UI clean-up follows)

Every change in this package follows these rules. Use them for any new UI work too, on iOS and Android alike.

## Rules that keep both apps in step

- Keep every `accessibilityIdentifier` and Android `testTag` unchanged.
- Never weaken, skip or delete a test. Update a pinned string or a tap to match the new UI instead.
  - `android/**/strings.xml` copies the iOS strings, with comments citing the Swift file and lines.
  - The `*SourcesTest.kt` tests read the Swift files and assert on exact iOS text and calls.
  - So for every iOS string or call you change: `grep -rn "<old text>" ios android docs` and update every match: Android strings, Android source tests, iOS unit and UI tests (`ios/ClearlistTests`, `ios/ClearlistUITests`), and docs that quote the UI.
  - Keep each `strings.xml` citation pointing at the right Swift lines if they move.
- **iOS rules** (`ios/CLAUDE.md`):
  - Use the `Color` extensions (`Color.warningText`, theme colours), never `Color(.systemX)`.
  - No `import UIKit` in views.
  - Use `.appFont(size:)` (scales with Dynamic Type) where you touch a font.
- **Android:** Kotlin and Compose, explicit API mode, ktlint at 140 columns. Strings go in resources, never hard-coded.
- **Product rule, "Suggest, don't decide":** never make the app save something the user didn't choose.


## House style: the decisions (apply them everywhere you work)

1. **Brand:** "ClearList", never "Clearlist", in anything a user sees: permission prompts, display names, alerts, help text, Android strings. Code identifiers, bundle IDs, `com.mwbm.Clearlist`, file names and URLs stay as they are.
2. **Sheet buttons:**
   - "Done" or the confirming action goes top right: `ToolbarItem(placement: .confirmationAction)`, using `BarButton` like the other sheets.
   - "Cancel" goes top left: `.cancellationAction`.
   - A sheet that only shows information says "Done", not "Close".
3. **Capitalisation:**
   - **Title Case** for buttons, menu items, navigation titles, section headers, alert titles and row labels.
   - **Sentence case** for footers, help text, alert messages and descriptions.
   - Let `Section` headers style themselves; don't upper-case by hand.
4. **Ellipsis:**
   - Always the single character "…", never "...".
   - On a button or menu item, use "…" only when it opens something that asks for more input before acting (a sheet, form, picker or confirmation). Otherwise no "…".
5. **Menus:**
   - Group related items with `Section` (Android: dividers).
   - Destructive items (Delete, Clear, Remove, Leave) go **last**, in their own section, with `role: .destructive` (Android: error colour).
   - Never start a menu with a destructive item.
6. **Alerts:**
   - Delete with a name: title `Delete “Name”?` (curly quotes). Without one: `Delete Receipt?` (Title Case).
   - Failures: title "Couldn't <Verb> <Thing>" (e.g. "Couldn't Share List"), message in sentence case.
   - Use "can't", "don't" and "couldn't", not "cannot" or "could not", in user-facing text.
   - A button that does the same as another button must not exist; keep one.
7. **British English** in user-facing text: Colour, Optimise, Organise, Cancelled, Favourite. The app already says "Icon & Colour" and "Optimise".
8. **Colour for warnings and inline errors:**
   - iOS: `Color.warningText` (passes contrast). Never raw `.orange` or `.red` for text.
   - Android: the matching theme token the codebase already uses for iOS's `warningText` (find it).
   - Red stays only for destructive buttons, via their role.
9. **Tap targets:** at least 44×44 pt on iOS (`.frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())` around small glyphs) and 48 dp on Android. The glyph can stay small.
10. **Plurals:**
    - iOS: `Text("^[\(n) item](inflect: true)")` (automatic grammar agreement). Where a plain `String` is needed rather than `Text`, use `String(AttributedString(localized: "^[\(n) item](inflect: true)").characters)`.
    - Android: `<plurals>` with `pluralStringResource`.
    - Never "1 items".
11. **Empty states:** iOS `ContentUnavailableView(title, systemImage:, description:)` with at most one action, and no forced "\n" in text. Android: the existing empty-state composable, the same way.
12. **Undo:** one toast design, `UndoDeleteBar`'s look (`ios/Clearlist/ViewsComponentsListDeletionUndo.swift`), wording "Deleted “X”" / "Undo", and a VoiceOver announcement.
13. **Words for things:** one word per action.
    - Collect / Uncollect: an item put in the basket, and taken back out. Used in swipe, menu and VoiceOver alike.
    - Restore: only for un-crossing-out a crossed-out item.
    - Permanent: the list that is reused. Swipe and menu both use "Make Permanent" / "Remove Permanent", or "Permanent" / "Not Permanent" where space is short. Never "Lock" (a permanent list can still be edited).
    - "No Time": a plan without a time. Not "Any Time".
    - "Start List": making a list from a template, everywhere.
    - "Directions": opening a route in Maps. One symbol: `arrow.triangle.turn.up.right.diamond`.
    - "Plan": a thing inside a day of a trip. "Stop": a place on the trip.
    - "Rename" and "Edit": `pencil` icon.
14. **Don't repeat:**
    - The same sentence twice on one screen.
    - The same value twice (e.g. the store name).
    - Two empty states.
    - Two buttons for the same action in one place.
15. **Text never truncates important information:**
    - Prefer `lineLimit(2)` (or none) over `lineLimit(1)` for names and messages.
    - Use `minWidth` rather than a fixed `width` for fields.
16. **Show only what applies:**
    - Hide tips and banners that can't apply (e.g. "add items" tips for view-only members).
    - Hide edit prompts from people who can't edit.


## Added in pass 2

### 17. Dynamic Type: text grows with the user's text size

In your iOS files, replace `.font(.app(size: X…))` with `.appFont(size: X…)`, keeping the same arguments (`weight:`, `design:`). `appFont` picks the matching text style from the size (`UtilitiesStyle.swift` `ScaledAppFont`).

Do **not** convert in these cases, and log them under "Skipped":

- The receiver must stay a `Text`:
  - `Text(...) + Text(...)` concatenation;
  - a func, var or closure declared `-> Text`;
  - a `Text` inside string interpolation;
  - anything stored as `let x: Text`.
  - `appFont` returns `some View`.
- The value is a `Font`, not a view modifier: `let f: Font = .app(...)`, `.environment(\.font, ...)`, arguments typed `Font`.
- The text sits in a fixed-size box where growing would clip or overlap: a glyph or emoji in a circle with `.frame(width:height:)`, a fixed-height badge, flip-clock digits, chart axis labels in a fixed-height chart, tab-bar-like chips with fixed height. Widgets and the Watch app are out of scope for this item.

`Font.appNumber(...)` and other `Font` helpers stay as they are.

Then grep the Android tests for each Swift file you converted and the old call: `grep -rn "font(.app(size" android --include=*Test.kt`. Update any pin that quotes a call you changed to the new `.appFont(size: …)` text. Don't change what Android draws: Android's `sp` already scales.

If a row could obviously overflow at the largest sizes (a label and a value side by side with fixed widths), log it under "Check on device". Don't redesign it.

### 18. Ellipsis in menus (decision, corrected in pass 3)

Follow Apple's rule.

- A menu item or button gets "…" only when it opens something where the person must **give more information or make more choices** before it acts:
  - a sheet with a form or fields;
  - a rename dialog with a text field;
  - a picker;
  - a share sheet is NOT one of these (it acts at once).
  - Examples: "Rename…", "Import Recipe…", "Icon & Colour…", "Add Expense…", "Scan Bill…", "Add Stay…", "Pick Another Stop…".
- It gets **no "…"** when it acts at once, opens a screen to look at, or only asks to confirm (a yes/no "Are you sure?" alert or confirmation dialog).
  - So: "Delete Receipt", "Archive", "Clear Collected (3)", "Leave List", "Sign Out", "Remove from List" have no "…".

Apply this to the menus in your files on both platforms and update the pins.

### 19. A fresh look

After your listed items, go through each of your screens as a first-time user and ask:

- Can this take fewer taps?
- Is any word unclear or jargon?
- Does anything say the same thing twice?
- Is anything inconsistent with the rest of the app or with the other platform?
- Is any text hard to read (contrast, truncation, tiny size)?

Fix what is a clean-up. Anything that would add behaviour goes in "High-value ideas".


### 21. Ellipsis correction (applies to everyone)

§18 is corrected: an item that only asks to confirm (an "Are you sure?" alert or confirmation dialog) gets **no** "…".

Pass 2 added "…" to some of these, e.g. "Archive…", "Clear Collected (3)…", "Delete Stop…", "Delete Receipt…", "Delete Line…". Remove it from every one in your area, on both platforms, and update the pins.

Keep "…" where the item opens a form, a name field, a picker or a sheet asking for choices.
