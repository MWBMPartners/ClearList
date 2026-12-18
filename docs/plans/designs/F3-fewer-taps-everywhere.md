# F3. Fewer taps across the app (9 December 2026)

The owner asked to "work on improving everything and making the UI/UX nicely clean and minimal clicks". F2
(`F2-fewer-taps-itineraries.md`) covered trips. This note covers lists, shopping, sharing and money.

Two independent read-throughs counted every common task's taps in the iOS code, with file and line. The changes below are
the ones that save the most taps on the paths people use most. Steps that exist for safety, privacy or money accuracy
are kept (§9). Both platforms change together: iOS first, then the Android port. There is **no wire, schema or
synced-value change**.

| # | Task | Taps before | Taps after | How often |
|---|---|---|---|---|
| 1 | Give an item a quantity as you add it ("2 milk") | 3 after adding (the row, +, Done) | 0 | every session |
| 2 | Start shopping a list when no other list can be combined | 2 | 1 | every trip |
| 3 | Rename the list you're in | 4 (Back, long-press, Rename, Save) | 3 (More, Rename, Save) | weekly |
| 4 | Create a list from New List | Create | Return on the keyboard creates it | every new list |
| 5 | Share a list and send the invite | 3 | 2 | first share, then each invite |
| 6 | Archive a finished list from Home's "done" card | 2 | 1 | weekly |
| 7 | Set a one-time completion reminder | 6 or more (the time had to be changed to arm it) | 4 (More, Schedule & Reminders, the switch, Done) | occasional |
| 8 | Add an expense | 5 (More, Add Expense, the name field, the amount field, Save) | 3 | daily on a trip |

## 1. An amount typed with the name

**Before:** typing "2 milk" added an item named "2 milk", quantity 1. Setting 2 took the row, "+" and Done.

**Now:** the add bar reads an amount typed with the name, in one pure rule, `TypedAmount.parse` (iOS
`UtilitiesTypedAmount.swift`, Android `core/features-logic` `TypedAmount.kt`, same tests):

| Typed | Name | Quantity | Unit |
|---|---|---|---|
| `2 milk`, `2x milk`, `2 x milk`, `2× milk` | milk | 2 | each |
| `500g mince`, `500 g mince`, `500g of mince` | mince | 500 | g |
| `1.5kg potatoes`, `1,5 KG potatoes` | potatoes | 1.5 | kg |
| `2 bunches of coriander` | coriander | 2 | bunch |
| `milk x2`, `Oat milk X 2` | milk / Oat milk | 2 | each |

- **Units:** `ItemUnit`'s ten, by their short and long names, any case: kg/kgs/kilo(s)/kilogram(s),
  g/gram(s), lb/lbs/pound(s), oz, l/litre(s)/liter(s), ml/millilitre(s)/milliliter(s), pack(s),
  bunch(es) and dozen.
- **Limits:**
  - a count, pack, bunch or dozen is whole, 1–99;
  - a weight or volume is above 0 and up to 9999, with at most two decimals and a point or a comma;
  - otherwise the text is a name.
- **What stays a name:** "2% milk", "7up", "1st aid kit", "100s and 1000s", "10:30 dentist", "4x4 tyres",
  "Toy Story 2", "Malcolm X", "2 kg" (no name), "100 balloons" (over 99), "1,000g flour" (three decimals).
- **Where it applies:**
  - the add bar's submit (Return or Done), and Compact style's quick add on Lists;
  - every list kind except to-do (`TypedAmount.applies`), where "2 loads of washing" is a job.
- **Where it doesn't:** suggestion, receipt, chip, voice, Bulk Add and scan adds, which carry names as they are.
- **Resulting behaviour:**
  - the typed amount replaces the remembered default (Smart Quantity Suggestions) for that add;
  - the cleaned name finds the item's emoji and aisle ("milk", not "2 milk") and is what "Your Items" learns.
- **The rule's code:** written without regular expressions or locale rules, so iOS, the JVM and ART agree.
  Digits are ASCII only.

## 2. Start Shopping skips a sheet with one choice

**Before:** Start Shopping always opened the Start Shopping sheet. With no other grocery list to combine, it showed only
the current list (locked) and "Start Shopping (N items)": a sheet with one possible choice.

**Now:** with no other list to combine (the sheet's own `combinableLists` rule: visible, not this list, editable, grocery,
something to get), Start Shopping opens shopping mode at once.
- The sheet still opens whenever there is something to combine.
- **iOS:**
  - the rule becomes `CombineShoppingSheet.combinable(_:primary:)`, used by the sheet and the button alike;
  - the button fetches the account's lists once when tapped.
- **Android:** the Start Shopping step decides once, when the sheet's state has loaded (`StartShoppingState.loaded`),
  so a list emptied while the sheet is open doesn't jump to shopping mode.

UI tests that weren't about the sheet go through a helper that taps the sheet's solo start only if the sheet appears (a
UI test's simulator keeps lists from earlier tests).

## 3. Rename in the list's More menu

The list's ••• menu gains **Rename** (`pencil`, first in the section with Icon & Colour), for anyone who can edit the
list.
- It opens the same "Rename List" prompt as the long press on Lists (text field "List name", Save, Cancel).
- A blank name is ignored.
- Templates get it too.

## 4. Return creates the list

In New List, the name field's Return key (labelled **Go** on iOS, the IME's Go action on Android) creates the list, as
Create does, when the name isn't blank.
- On the Trip kind, Return only closes the keyboard, because Where and When are below.

## 5. Share This List sends the link at once

**Before:**
1. Share This List made the list shared and its first single-use invite link.
2. The person then had to find the new link's row.
3. They tapped its send button.

The same applied to New Invite Link.

**Now:**
- As soon as the link exists, the system share sheet opens with it and the text "Tap to join {list} on ClearList:".
  This is what the row's send button does, and the row stays for sending again.
- Nothing else changes: the display-name prompt, the role picker, the upload footer and the share-sheet echo guard
  (`OutgoingShare`) all stay.

## 6. "Done" card: Archive files the list as Completed

Home's completion card says "{name} is done! All {n} items checked off" (the item word agrees with the count).

- **Before:** its Archive opened the archive-reason dialog.
- **Now:** it archives the list with the reason **Completed** in one tap (light haptic), because the card has just said
  why.
- The swipe and long-press Archive keep the reason dialog.
- Archive's Restore brings a list back.

## 7. The one-time reminder arms at the time shown

**A bug, on both platforms.** Switching on "Remind me to finish" on a list that doesn't repeat:
- showed a time (now + 1 hour) but stored nothing until the picker was changed;
- so a reminder left at the time shown never fired;
- yet the More menu still showed "Schedule & Reminders ✓".

**Now:** switching it on stores the time shown (now + 1 hour, to the minute) when there is none yet. That arms the
reminder.

## 8. Add Expense starts in the name

Add Expense opens with the keyboard in "What was it for?".
- Return moves to the amount.
- The amount is then typed straight away.
- Editing a saved expense doesn't focus anything.

## 9. Kept on purpose

These steps cost a tap and stay, for the reasons given in the code and designs:

| Step | Why it stays |
|---|---|
| Shopping mode's swipe to collect, never a tap | it prevents accidental purchases (`ViewsComponentsSwipeableRow.swift`) |
| The Done Shopping summary | it warns that permanent lists are cleared, and holds Scan Receipt |
| Clear Collected's confirmation | items are deleted for good, and on a shared list for everyone |
| The display-name prompt before the first share | others see the name; asked once |
| Stop Sharing, Remove member and Leave confirmations | they cut other people off |
| Payment-link confirmation | M8 D24: it names the site and says ClearList doesn't handle the payment |
| "Split this shop?" | it makes a bill everyone on the list sees |
| Split the Rest Evenly's alert, Close Bill's alert, delete bill or line | money accuracy; can't be undone |
| Settle Up's review sheet | a money check before paying |
| Swipe-to-close off on receipt review and grocery split | stops lost work |
| The event sheet saves on Done, not on a swipe | it has no Cancel: a swipe is its cancel |

## 10. Considered, not done here

| Idea | Taps | Why not now |
|---|---|---|
| A loyalty card button in shopping mode, with the screen brightened | 3 and a scroll → 1 | Android's cards live in `feature/settings`, which `feature/shopping` must not depend on. It needs its own design: module placement, store matching, screen brightness. |
| The receipt scanner opens on the live camera | 3 → 1 per scan | It changes when the camera permission is asked, and the pick-source screen holds Upload and Manual. It needs a design pass. |
| Tick off a receipt's items without asking, when the scan started from that list | 1 → 0 | The undo must reverse purchase history and the sync. |
| Remember "Not Now" on Save Store Location | 1 per trip | It would store places the person declined to save. That is a question for Compliance. |
| Start a template in one tap (no name prompt) | 2 → 1 | Possible now that Rename is in the list (§3), but the prompt also says what Start does. Owner to decide. |
| Undo instead of a confirmation for Item Details' Delete Item | 3 → 2 | Rare. |
| One-tap guest suggestions in Add Expense, as the bill editor has | 2 + typing → 1 per guest | It needs the editor's suggestion source moved to a shared place. Next. |
| "Split the Rest Evenly" as a visible button on a bill | 3 → 2 | The bill screen's layout is under M7 review. |
| Archive and Delete in the list's ••• menu | Back + 2 → 2 | Rename comes first. These are destructive, so they need their placement agreed. |

## 11. Tests

- **Pure rules, same names on both platforms** (the port map pairs them):
  - `TypedAmountTests` / `TypedAmountTest`, 7 cases;
  - `QuickAddTests.compactQuickAddReadsATypedAmount` / `PersonalisationTest` "compact quick add reads a typed amount";
  - `ScheduleReminderTests.oneTimeReminderArmsAnHourOnToTheMinute` / `ListScheduleFormTest` "one-time reminder arms
    an hour on, to the minute". The old Android line that pinned the bug (`reminding(list, true).reminderDate` is
    null) is replaced by this test.
- **Android view-model and screen tests:**
  - `ListDetailViewModelTest`: an amount typed with the name is the item's quantity; a to-do list keeps the number in
    the name; Rename renames, trimmed, and a blank name or a view-only copy changes nothing;
  - `ShareListViewModelTest`: a link just made goes to the share sheet once, from Share This List and New Invite Link;
  - `NewListSheetTest`: Go creates the list once there's a name; on a Trip it only closes the keyboard;
  - `HomeScreenTest`: the done card's Archive files the list as Completed with no dialog;
  - `QuickExpenseFocusTest` (new): a new expense starts in its name and Next moves to the amount; editing focuses
    nothing;
  - `:app`'s `ShoppingFlowTest`, `ShoppingNotificationFlowTest` and `MainScreensTest`: Start Shopping with nothing
    to combine opens shopping mode at once.
- **Source pins** (each reads the Swift and the Kotlin): `FewerTapsSourcesTest` (Rename, the add bar's typed path),
  `NewListSourcesTest` (Return), `InviteSendSourcesTest` (send at once), `CompletionNudgeSourcesTest` (Completed),
  `BalanceSourcesTest` (Add Expense's focus), `ShoppingSourcesTest` (Start Shopping).
- **iOS UI tests:**
  - `FewerTapsUITests.testReturnCreatesTheListATypedAmountIsTheQuantityAndMoreRenamesTheList` (new): Return in New
    List, "2 milk" and "500g mince" in the add bar, then More ▸ Rename;
  - the existing shopping flows go through `startSoloShopping()`, which works whether or not the combine sheet shows.

## 12. Verification

Written in a container with no Xcode and no Android SDK, and with no Maven Central (Gradle can't fetch its plugins).

**Ran here:**
- every Kotlin pure rule above, from a fresh compile with strict explicit API: 65 of 65 pass (with the F2 rules);
- `android/tools/test_port_map.py --check`: 1,850 iOS cases, 0 real gaps;
- each new source pin's snippets, checked against the files they read;
- by script, two of ktlint's rules on every changed Kotlin line: import order and the 140-character limit. The
  rest of ktlint_official was not run (an independent review found three of its wrapping rules broken, now fixed,
  §15);
- the Swift diff against `ios/CLAUDE.md`'s rules.

**Not run** (owed on the owner's Mac):
- any Swift compile, the iOS unit and UI tests, and screenshots: `bash ios/scripts/check.sh`;
- `cd android && ./gradlew check`: Compose compile, Robolectric, the full ktlint rule set, `:compat:lint`, Roborazzi
  (detekt is not wired in; STATUS.md M0.3);
- `:compat:device` for `TypedAmount` on ART (its digits and whitespace are written out by hand, as android/CLAUDE.md
  asks).

**Screenshots that should change** (re-record only these, then check each with shotdiff):
- the list's More menu on both platforms (Rename opens its section);
- Android's Add Expense captures (`add-expense*`: the name has the cursor);
- none for Start Shopping: Android's `combine*` captures draw the sheet from samples, and iOS's gallery opens it
  directly (`ViewsListDetailView` `case "combine"`). The one-list `combine` capture now shows a sheet a person no longer
  sees, and stays as the component's reference.

Every screen change on both platforms is **unverified** until those gates pass.

## 13. Review checklist (the team's sign-offs, owed)

Nobody has signed these off yet. Each line is what the reviewer is asked to confirm.

- **QA:**
  - every rule in §1–§8 has a test on both platforms (§11);
  - the iOS gate passes on the iPhone 17 Pro and the Pro Max, and Android `check` passes with only the screenshot
    changes in §12;
  - by hand on a phone: Return on the add bar with a hardware and a software keyboard; the share sheet opening by
    itself once after Share This List (and not again on rotation on Android); a reminder switched on and left alone
    arriving an hour later.
- **Lean:**
  - one `TypedAmount` rule for the add bar and Compact's quick add on each platform;
  - Rename reuses the Lists prompt's words; the send-at-once path reuses the row's send;
  - no new settings, stored fields, dependencies or wire changes.
- **Compliance:**
  - no new data collected, stored or sent;
  - the share sheet still opens only from the person's own tap (Share This List or New Invite Link), and
    `OutgoingShare`'s echo guard is unchanged;
  - the reminder fix stores a date the person was shown and left on; nothing else is scheduled.
- **UX:**
  - "2 milk" never surprises: a to-do list, a pasted link, "7up", "Toy Story 2", "Size 2" and "100s and 1000s" keep
    their text (`textThatIsNotAnAmountStaysTheName`);
  - Archive from the done card skips the reason because the card has said why; the swipe and long press still ask;
  - the share sheet opening at once must not surprise someone who only wanted the link row. The row stays, so
    cancelling the sheet loses nothing.

## 14. As built (9 December 2026)

Built on `claude/gallant-faraday-dqickt`, iOS first, then the Android port. Where the code differs from §1–§8, the code
is right and this list says why.

- **Typed amounts on Android** go through `ListDetailViewModel.addTyped` (Return) and `ListAdd.typed` (Compact's
  quick add). The live emoji while typing follows the name without the amount on iOS (`typedName`).
- **Start Shopping on iOS** asks `CombineShoppingSheet.hasCombinable(with:in:)`, a fetch with the sheet's own filter
  (`combinable(_:primary:)`), so the sheet and the button agree on what can be combined. Android decides once, as
  the start screen loads (`LaunchedEffect(state.loaded)`, saved across rotation).
- **Rename** is `list-rename` on both. On Android it shows only when the screen wires `renameList` and the list isn't
  view-only, as Icon & Colour shows only with its setters.
- **Send at once** on Android is `ShareListState.toSend`, which the sheet takes once (`sendTaken`) before it launches
  the share sheet, so a rotation doesn't send twice.
- **The reminder** on iOS is `ListScheduleSheet.armReminder(_:now:calendar:)`; on Android `ListScheduleForm.reminding`
  now takes the time and zone.
- **Add Expense** on Android is `NameToAmount`, passed only by Add Expense: the recurring-bill editor shares the rows
  but keeps its keyboard as it was, as iOS's does.

## 15. Review fixes (9 December 2026)

One independent reviewer read the uncompiled F3 diff against the surrounding code. Every snippet in the new source
pins was found verbatim, and no compile error was found. Each finding was checked against the code before it was
fixed:
- **The new UI test would never have run.** `ios/scripts/check.sh` names each UI test class it runs, so
  `FewerTapsUITests` is now on its list.
- **Android lint (three rules of ktlint_official that the scripts here don't check):**
  - `RenameListAlert` had been placed between Set Budget's doc comment and `BudgetAlert`, leaving two doc comments
    back to back. Each function now has its own comment.
  - `TypedAmount.isSpace` now puts one operand per line, as `PlanTextParser.isSpace` does.
  - `TypedAmountTest`'s list of texts that aren't amounts now has one string per line.
- **iOS:** a shake while the Rename prompt is up no longer opens Shake Suggest over it (`isPresentingSomething` counts
  `showRename`, as Android's `presenting` counts `renaming`).
- **Android:** the add bar's live emoji now follows the name without a typed amount ("2 milk" shows milk's), as iOS's
  does (`AddPanel.typing`, new test "the remembered emoji follows the name without a typed amount, except on a to-do
  list").
- **Android:** New List's Go now reads the field's own text, which can be ahead of the form, as iOS reads its live
  text. The view model still checks the name before it creates.
- **Docs:** detekt is not wired into Android's `check` (STATUS.md M0.3), so F2's and F3's notes no longer list it.

## 16. First Android compile and run (11 December 2026)

- Add Expense's two captures (`add-expense`, `add-expense-shares`) were re-recorded: the form starts in the name field with its cursor (§8, `NameToAmount`).
- `ScheduleScreenTest` expected a repeating list's reminder at 17:00 after Remind me to finish was switched on first. Since §7 the switch stores now + 1 h, so the list then set to repeat daily reminds at that time (10:41 in the test), as iOS's `reminderDate` setter does; the test says so.
- ktlint's `chain-method-continuation` rejected the chains in `ShareListViewModelTest` (§5) and `NewListViewModelTest`/`NewListSheetTest`; they now read through a local.
- `ScheduleFlowTest` (`:app`) opens More ▸ Schedule & Reminders; Rename (§3) made the menu taller than the test's small screen, so the entry sat below the fold and the tap missed. The test scrolls to it first.


## First UI run: Rename in the list's More menu

On the iOS 27 simulator items inside a `Menu`'s `Section` lose their accessibility identifiers (they show by label only),
so `list-rename`, `list-scan-bill`, `list-make-trip` and the trip menu's bill items could not be found. The list's More menu
(and the trip's bill items) now use a `Divider()` and a plain `Group` where they used a `Section`: same look, identifiers kept.
Two more iOS 27 changes met by the tests, with no app change: an alert's Save button can spend its first tap while the alert
resettles with the keyboard up (the Rename test taps again if the alert stays), and the stop form's Add does the same
(`XCUIApplication.tapStopSave()`, used by Add Stop tests in `TripUITests` and `TripBillUITests`).

## 17. Flow clean-ups TC14-TC16 (15 December 2026)

Three items from the UI clean-up's tap audit, done on both platforms, iOS first. **No wire, schema or synced-value
change.** Each happens by itself under F7's rule (`F7-suggest-dont-decide.md` §0): it only changes what you see, Back
(or Keep Shopping) undoes it, and it saves nothing the person didn't ask for.

| # | Task | Taps before | Taps after | Why it may happen by itself |
|---|---|---|---|---|
| TC14 | A new list and its first items | 6 (New List, the name's Return, the add field, Return ×3) | 5 | Only focus, once: the first time the list opens after Create, as a new trip's agenda already does (F2 §1.2). `TripStart`'s mark now covers any list made in New List, and the list's screen takes it. Opened again later, nothing is focused. Trade-off: the Quick Add chips hide while the keyboard is up. |
| TC15 | Shop, then finish | 6 (Start Shopping, a swipe per item, Done Shopping, Finish) | 5 | The summary §9 keeps only arrives sooner: when the shopper's own swipe collects the last item still to get (a crossed-out item isn't), as if Done Shopping had been tapped. Keep Shopping or a tap outside goes back, and Finish still asks. Another member collecting the last item never opens it: a remote change doesn't move the screen. `ShoppingItemOrdering.collectedTheLast`, solo and combined. |
| TC16 | Restore an archived list from its read-only view, and use it | 5 (Archive, the row, Restore, Done, the list) | 3 | Restore was the person's choice; the list they were looking at now opens, and the Archive closes. The row's Restore keeps the Archive open, for restoring several. |

Tests: iOS `ShoppingOrderingTests.collectingTheLastRowStillToGetOpensTheSummary` (ported under the same name to
`ShoppingTest`); the archive UI test's Restore now expects the list to open, on both platforms; on Android, view-model
tests for the summary (the shopper's last collection, a collaborator's, a crossed-out item, combined), a screen test
for the focus taken once, and the Archive sheet's read-only Restore opening the list while the row's does not. The
Android code was written without running Gradle (STATUS.md, Unverified Android code).
