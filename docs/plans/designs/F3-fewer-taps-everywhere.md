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

Home's completion card says "{name} is done! All {n} items checked off. Ready to archive?".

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

- **Pure rules, same names on both platforms:** `TypedAmountTests` / `TypedAmountTest`, 7 cases.
- **Android screen tests:**
  - Start Shopping opens shopping mode directly with nothing to combine, and still opens the sheet with something to
    combine;
  - the reminder stores the time shown when switched on;
  - the source pins below.
- **Source pins:**
  - the add bar's typed path;
  - Rename in the More menu;
  - New List's Return;
  - Share's immediate send;
  - the done card's Completed;
  - Add Expense's focus.
- **iOS UI tests:** existing flows go through `startSoloShopping()`. Nothing else in them changes.

## 12. Verification

Written in a container with no Xcode and no Android SDK. The pure rules compile and pass here, but every screen change on
both platforms is **unverified** until the owner's Mac gate: `bash ios/scripts/check.sh`, and `cd android && ./gradlew
check`.
