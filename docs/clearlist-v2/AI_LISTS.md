# Lists the AI may see (A13)

Decided by the owner on 23 December 2026, after the 1,000 made-up scenarios (`THOUSAND_SCENARIOS.md`). The aim: the right list
offered first about 80% of the time for somebody who has taught the app nothing yet (it was 56–60%; with a learned habit 83–88%).

## Why

Haiku never saw the person's lists. It wrote five or six words for where a thing might be kept, and the phone matched those words
to list names by spelling, so "boat parts" did not find a list called "Narrowboat". Now, when the person allows it, the reading
gets a short menu of their lists and says which one fits. Habits and rules still come first, and nothing is filed without a tap.

## What the person sees

- **One switch**, Settings ▸ Smart Inbox, off by default. It replaces "Learn What My Lists Are For". Turning it on shows the
  notice once, and that tap is the agreement. Off, the app works as before. Turning it off removes what was learned and the
  menu the server holds.
- **A Private lock on each list**, offered only while the switch is on: in the list's own settings, and on one page that shows
  every list with its lock. A private list's name, description and items are never sent to the AI provider.
  It starts locked when the list is shared (it holds other people's words), looks sensitive (the existing check: health,
  identity, bank or legal matters), or is kept only on this phone. The person may unlock the first two; a list kept only on
  the phone stays out. A shared list they unlocked is locked again when somebody else renames it.
- **A private list still gets suggestions**: from what the person files there, worked out on the phone.
- **A description of each list that isn't private**, made once when it has three items, and again after a rename. Shown in the
  list's settings and in Learned Rules, where it can be corrected or removed. On an iPhone with Apple's on-device model the
  phone writes it and nothing is sent for it.
- **One suggestion to turn it on**, once, after a capture for which no list was offered or the person chose a list that was not
  offered. One tap opens the notice; dismissed, it never comes back. (Suggest, don't decide.)
- **Why a list was suggested** stays on the card, in words: a habit, a rule, or that it fits what the list is for.
- **Ask ClearList** never takes a private list by itself. One the person picks for a question is shown before it goes, as now.
- A capture is read before it is filed, so a picture that ends up in a private list was still read. The notice says private
  lists are "left out", never that the AI sees nothing.

## What is sent, and where it is kept

| What | From | To | Kept |
| --- | --- | --- | --- |
| The agreement (version 2) | phone | our server | until withdrawn |
| Which lists are private or unlocked | phone | our server | with the account |
| The menu: each open list's id, name, kind, up to 6 general words, whether shared | phone, when lists change | our server | until the switch goes off |
| The menu, as codes with names, kinds and words | our server | Anthropic, inside the one reading call | not kept by us beyond the call |
| A list's name and up to 12 item names, once | phone | Anthropic through our server | only the words that come back, on the phone |

The server keeps the menu so every way in (the app, the share sheet, a Shortcut, the overnight lane) is read with it, and so the
lock is enforced in one place: the server drops a private list, and a name its own sensitive check holds, whatever a phone sends.

## The wire (additive; `android/docs/API_CONTRACT.md` §20 is the authority once written)

On the `assistant` function, beside `lists_status`, `lists_consent` and `lists`:

- `lists_status` also answers `menu` (the server offers this), and `private`: `[{ id, state }]`, state `private` or `open`.
- `lists_consent` takes version 2. Withdrawing deletes the menu and keeps the locks.
- `lists_private`: `{ set: [{ id, state: "private" | "open" | "auto" }] }` answers the whole set. A lock shows as on only once
  the server has it.
- `lists_menu`: `{ lists: [{ id, name, kind, words, shared }] }`, at most 60, answers how many were kept. An empty list clears it.

A reading's subject gains `choice` beside `belongs`: `{ list: id | null, also: [id, id], fit: "well" | "loosely" | "none" }`.
An older app ignores it.

## Choosing, in order

1. Where it was started, a rule the person wrote or accepted, a certain relation (unchanged).
2. A habit: where they put things like this themselves, the most alike and the newest counting most (`Habit`). Once there is one,
   the reading's choice only settles what is about even, and is otherwise offered behind it.
3. With no habit, the reading's choice: ahead of everything when it fits well; when it fits loosely, only where little else does.
4. What fits by words, as before.
5. Where nothing was found: the lists used last, then up to two whose words mean about the same (`WordMeaning`, iPhone only so
   far; Android has the input, `CaptureContext.alike`, with nothing behind it).
The reading's choice orders and never preselects. A shared list it chose, with no habit or rule behind it, is offered last.
Two that fit about equally are both offered and none is chosen. A list is preselected only on strong evidence: the last three
things like it (or all there are) went there, and so did the last thing with any word of it. The person confirms.

The words a list has in the menu come from `ListMenu.words` on both phones: at most six, from the person's purpose, the list's
description and what at least two things they put there are kept under. Never a word of an item's name.

What the person does teaches both sides: the habit on the phone, and the general words the menu carries for that list.

## Not done by this

No list is created, renamed or filed to by the AI. No list's items are sent at capture time. Nothing here is deployed: the
migration and the functions wait for the owner (ROLLOUT.md).
