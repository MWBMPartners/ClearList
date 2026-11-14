# F1. Owner UI feedback, round 1 (14 Nov 2026)

On 14 November the owner reviewed 61 iPhone screenshots of M1–M9d.
- **Approved:** 57 screens.
- **Unmarked:** 2.
- **Change requests:** 2, covered by this note.

Both platforms change together: iOS first, then the Android port (CLAUDE.md, "Working across platforms").

## 1. Stop screen: day by day

The owner's note on the stop screen (`stop-ideas`):

> The ordinary view should be day by day, so when in this Tuesday 17 is selected (like how it's highlighted with the weather) it should only show that day, user should be able to select each day and another option to show full itinerary as shown now but default should be day by day

**Owner's choice:** Ideas and All become chips in the day strip.

Today's screen (`ViewsStopAgendaView.swift`) is one continuous agenda: Ideas, then every day. A chip tap only scrolls the agenda, and the last days can't reach the top.

### 1.1 The strip

The chips run in this order: **Ideas**, one chip per day (unchanged), then **All**. Exactly one chip is selected at a time, filled with the accent colour as today.

All three chip kinds use the day chip's three-slot layout (caption / big line / small symbol):

| Chip | Caption | Big line | Symbol slot | Accessibility label | Hint | Identifier |
|---|---|---|---|---|---|---|
| Ideas | "Ideas" | the idea count | `lightbulb` | "Ideas, N" | "Shows the ideas" | `day-chip-ideas` |
| Day | weekday (unchanged) | day of month (unchanged) | weather (unchanged) | unchanged | "Shows the day" (was "Scrolls to the day") | `day-chip-<yyyy-mm-dd>` (unchanged) |
| All | "All" | `list.bullet` symbol, at the number's size | empty | "All Days" | "Shows the full itinerary" | `day-chip-all` |

A day chip's long press and its "Open Day" action still open the day's timeline.

The strip shows only when the stop has days, as today. A stop without days keeps today's screen: the no-dates card, then the Ideas, with no strip.

### 1.2 What the screen shows

The selection is one of `ideas`, `day(d)` or `all`.

- **`day(d)`.** Only day d's section:
  - its `DayHeader` (title, weather, › to the timeline, drop target);
  - its plans, with the travel gaps between them, or "Nothing planned";
  - the weather attribution (and "Updated …") below, when there's weather.

  No Ideas and no other days are shown.
- **`ideas`.** Only the Ideas section:
  - the header ("Ideas N", "Most votes first");
  - the empty text;
  - the idea cards, with votes.

  The attribution row is not shown.
- **`all`.** Today's continuous agenda, unchanged: Ideas first, then every day with pinned headers, the travel gaps and the attribution.
  - In All, scrolling no longer moves the chip highlight; All stays selected.
  - Internally the screen still tracks the day in view, for the add bar (§1.4).

The empty-trip card, the no-dates card and the zone note stay where they are, above whichever view shows.

### 1.3 The opening selection

- **When the screen first appears:**
  - `day(today)` if today's date, taken in the stop's zone (`TripTime.localDate(now, zone:)`), is one of the stop's days;
  - otherwise `day(first day)`;
  - with no days, the no-strip screen.
- **Not remembered between visits.** Each time a stop screen is created it opens day by day.
- **Pushing a day's timeline and coming back** keeps the current selection.
- **If the selected day stops existing** (the dates were shortened or turned off), apply the opening rule again. If the stop has no days left, show the no-strip screen.

Put the rule in a pure function next to `TripAddBar` (`UtilitiesTripText.swift`), for example `StopAgendaSelection.opening(days:today:)` and `.reconciled(_:days:today:)`, and unit-test it.

### 1.4 Adding from the bar

| Selection | Placeholder | Where the plan goes |
|---|---|---|
| `day(d)` | "Add a plan to <d>…" | day d |
| `ideas` | "Add an idea…" | Ideas |
| `all` | today's rule (`TripAddBar.targetDay(selected:days:ideasAtTop:)` with the day in view) | today's rule |

Add a selection-based overload in `TripAddBar` and unit-test it. Keep the existing function, since All uses it.

### 1.5 Moving plans

- **Day chips** accept dropped plans, as today.
- **The Ideas chip** also accepts dropped plans and moves them to Ideas, like the Ideas header does.
- **The All chip** is not a drop target.
- **A drop never changes the selection.** A plan dropped onto another day's chip leaves the day on screen.
- The cards' menu equivalents are unchanged.

### 1.6 Accessibility and motion

- Chips are buttons, with the selected trait on the selected one.
- At the largest text sizes the strip scrolls sideways, as today.
- Switching views under Reduce Motion uses no animation; otherwise a short cross-fade at most.

### 1.7 Not in this change

- Swiping between days on the stop screen. The day timeline keeps its swipe.
- Remembering All between visits.

## 2. Renaming a link item

The owner's note on the link chip (`linkchip`):

> User should be able to edit the name of the item if link names isn't appropriate

**Owner's choice:** a rename prompt after adding, plus a clearer name field.

The name could already be changed by tapping it in Item Details (`ViewsItemDetailSheet.swift:255`), but nothing showed that it could be edited.

### 2.1 The prompt after adding a link

- **When it shows.** After `addLinkItem` (`ViewsListDetailView.swift`) adds an item, a toast shows in the list's toast position and style (as `UndoToast`).
- **Its text.** **"Named from the link"**, with a **Rename** button.
  - The text is the same whether the name came from the page's title or the site's host.
- **Rename** opens Item Details for that item with the name field focused and all of its text selected.
- **When it hides:**
  - after 6 seconds;
  - when Rename is tapped;
  - when another toast replaces it (the newest toast wins);
  - when the person leaves the list.
- **Several links added at once:** the toast names the last one added.
- **VoiceOver:** the toast is announced ("Named from the link"), and Rename is reachable. Follow the existing toast's VoiceOver handling (for example, a longer time on screen).
- A read-only share adds no items, so it never shows the toast.

### 2.2 Item Details

- **A pencil beside the name.** It uses the `pencil` symbol and shows whenever the item can be edited.
  - Tapping it focuses the name field and selects its text.
  - Accessibility label: "Rename". Identifier: `item-name-edit`.
  - It's hidden when the item is read-only.
- **The name field** is still directly tappable, as today.
- **Opening "for rename"** (from the toast or the menu) focuses the field and selects its text when the sheet appears.

### 2.3 The long-press menu

- The list row's context menu gains **Rename** (`pencil`), right after "View Details", on lists that aren't read-only.
- It opens Item Details as in §2.2.
- It applies to every item, not only link items.

### 2.4 Unchanged

- An emptied name is restored when the sheet closes.
- A page title that arrives late never overwrites a name the person changed (`LinkItemNaming.lateName`).

## 3. Android

Port §1 and §2 under the run's parity rules:
- strings verbatim, citing the Swift file:line;
- testTags equal to the iOS identifiers;
- `*SourcesTest` pins for the new strings and identifiers;
- tests named after the iOS tests.

**Where each part goes:**
- **Stop screen:** `feature/trip/.../StopAgendaScreen.kt` and its view model. Both icons already exist in `SfSymbolDrawables`: `lightbulb` and `list.bullet`.
- **The link toast:** the list's existing snackbar or toast pattern.
- **Rename in the row's long-press menu.**
- **The pencil:** `pencil` → `ic_sym_edit`, beside the name in Item Details. A rename opening uses a focus requester with the selection set to the whole name.

**Screenshots** change on purpose: the strip gains two chips, and the default view shows one day.
- Re-record only the affected captures, and check each with shotdiff.
- List them in the commit message.
- Add captures for the Ideas view, the All view, the link toast and the pencil.

## 4. Tests

**iOS unit tests:**
- the opening and reconciled selection:
  - today in range and out of range;
  - today in the stop's zone when it differs from the device's zone;
  - no days;
  - a selected day removed;
- the add bar's target and placeholder for each selection.

**iOS UI tests:**
- The stop opens on its first day (the seeds are in the future), showing only Day 1's plans: Day 2's plans and the Ideas are absent.
- Ideas shows only the ideas.
- All shows the continuous agenda.
- An idea dragged from the Ideas view onto a day chip lands on that day.
- A plan dragged onto the Ideas chip moves to Ideas.
- Links:
  - adding a link shows "Named from the link";
  - Rename opens Item Details with the name focused; a new name is typed and saved;
  - the row shows the new name and keeps its link chip;
  - long-press → Rename does the same;
  - the pencil shows for an editable item.

**Existing UI tests** that read the continuous agenda now reach their screens through the chips.
- Each keeps its assertions. Rename a test only when its name no longer describes it.
- Header drops are tested in All.

**Gallery captures:**
- the default day view;
- the Ideas view;
- the All view;
- the link toast;
- Item Details with the pencil.
