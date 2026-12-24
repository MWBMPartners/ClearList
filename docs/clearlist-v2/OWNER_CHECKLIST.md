# ClearList V2: what you need to do before release

Everything below needs you: a decision, a password, a device or an approval. A ticked line is done. V2 is off for everyone until step 5. The details are in [BLOCKERS.md](BLOCKERS.md) (the B numbers) and [OPERATIONS.md](OPERATIONS.md).

## 1. Try it
- [ ] Look around V2 in the simulators on this Mac, on iPhone and Android.
- [ ] Try it on a real iPhone, Apple Watch and Android phone. The share sheet, Siri, notifications, timers and the camera can't be proved in a simulator (B5).
- [ ] On your iPhone, built from `clearlist-v2` (24 December or later): open a list, go Back, and open Find a Place from Add Stop. The delay and the freeze should be gone; say if either is still there.
- [ ] Read the new wording in [WORDING.md](WORDING.md). It starts with the few places where the app may name one thing two ways; the full list, about 1,750 lines, follows by screen. Android uses the same words.

## 2. Decide

**Decided on 23 December:**
- **Location wording:** agreed (B20).
- **"Let the AI See My Lists":** its notice and the drafted privacy paragraphs are agreed. A lawyer's check is still to come (section 3).
- **Ask's limits:** 100 questions a person a month and £10 a month for everyone together. No £1-a-day limit. Your overall limits on all AI (£2 a day, £20 a month) still stand and cover Ask too.
- **V1 gets no update of its own.** Its bug fixes and the stricter removal of private details (B14) arrive with V2.
- **Full calendar access:** yes, to undo an added event and warn about clashes (B13).
- **What the inbox has learned should stay with your account,** not with one phone: planned as the first update after V2 (`docs/IDEAS.md`, 51). In V2 it stays on each phone and starts again after signing out.
- **Every iPhone screen test runs on both iOS versions** before V2 is called finished.
- **Ask was tried with the real AI** (your yes of 23 December): 95% right after fixes, about 0.04p a question. The test function is deleted.

**Decided on 24 December:** groups are called folders, for sharing or just for tidying; folders and their lists show only in the Folders tab; the new tabs are for everyone, with V2 switched on or off; Lists gets filters, "Not Used Lately" and suggested folders, and no choice of sort order.

Still open. If you don't answer one, the last column is what happens.

| Question | If you say nothing |
| --- | --- |
| Which folder you keep a shared list or a trip in syncs between your own iPhones through iCloud. The server's backup can't hold it, so on Android it stays on that phone, and restoring from the backup doesn't bring it back. Should the server learn it? | Not in V2. It needs a small server change, so it can come with the first update after |
| Store people's allergies and diets? It is health information (B17) | No |
| When someone asks a question about a shared list, may what other members wrote go to the AI if only the asker agrees? (B15) | Yes, and only for a list they pick for that question. Ask stays off until you turn it on |
| Should each part of V2 have its own switch? (B18) | One switch on the phone for all of it |
| "Let the AI See My Lists": may a renamed list be read again (at most 3 times)? May a list that looks sensitive, once you unlock it yourself, have its name and words go with a reading (its items are still never read)? | A renamed list is read again; an unlocked sensitive list's name and words go |
| Should a receipt be offered a choice of list, like other captures? Today a receipt keeps its own place | No change |
| Should Android carry a small on-device model (about 6 MB) so it can match a capture to a list by meaning, as the iPhone does with Apple's own? | No. Android matches by words only |
| A notice that prints the reference of a booking you saved: when two different bookings share that reference, should the one already known be suggested? It is only ever a suggestion to review. On a deliberately hostile set it was suggested in 47% of such pairs | Yes, as a suggestion to review, never by itself |
| Two fixes add one more Haiku reading in rare cases: a cancellation of something not yet known, and the roughly 1% of captures the rules send straight to a specialist reader (so they get a type and extra details). Each is about 0.08p and counts towards the same limits | Both stay |
| A notice that says something was changed or cancelled can now find its booking by any code the page prints, even one with no label we know ("we have you under…"), when the page also names the booking or gives its exact start. For that, a new booking keeps hashed copies of up to 14 distinctive codes or numbers its page prints, whatever they are (never the codes themselves). On the third set this took changes and cancellations from 73% to 93% (fair half) and 59% to 90% (hard half), but on notices nobody had seen 49% were tied to their booking, then 56% after a second fix, and 0% to a wrong one. A third fix is being made. It also keeps hashed copies of up to 10 names from the booking's page (never the names themselves; one can be a person's). They stay as long as the booking's inbox record, which has no end date, and go with "Delete my data" or the account | Yes: it stays, always as a suggestion to review |
| Should the town after a home address be hidden from the AI too? Today the street, number and postcode are hidden and the town and country stay, because bookings need them | No change: town and country stay |
| At the largest text size a trip day's pinned header (the day strip, the day's title and its weather) leaves a little over a quarter of the screen for the plans. Should the title and weather scroll away with the plans at those sizes? (1.66 in `docs/IOS_RECOMMENDED_CHANGES.md`) | No change |

## 3. Legal and website
- [ ] A lawyer's check of the privacy notice, the impact assessment and the AI terms (B9).
- [ ] The same check for "Let the AI See My Lists": its notice (in [WORDING.md](WORDING.md)) and the paragraphs "Lists the AI may see" and "Private lists" in `web/src/pages/Legal.tsx`. Two limits the wording has to stay honest about: the check that starts sensitive-looking lists as Private caught about 60% of sensitive names it had not seen, and in a test with lists named like instructions the AI's choice went to one of them in 4% of readings (it only orders suggestions; nothing is filed).
- [ ] Publish the privacy page. It is drafted; GitHub billing blocks the website from updating.

## 4. Put the server parts live
Each of these needs your yes first. Do them at a quiet time, after checking that the day's backup finished.
- [ ] First, V1's app from the store tried against a test copy of the new server. V1's own server tests pass against it (every difference explained in PROGRESS, 23 December 11:04), but the real app hasn't been run with it.
- [ ] The database changes, in the order in `supabase/ROLLOUT.md`. They only add; V1 keeps working.
- [ ] The server functions.
- [x] The temporary AI test function is gone (deleted and checked, 23 December).
- [ ] Deploy the new iCloud fields in Apple's CloudKit console (B6; the list is in OPERATIONS.md). Without them, V2 details don't sync between a person's own devices.

## 5. Release
- [ ] Run `scripts/release-check.sh`: every test on this Mac, and the code scan.
- [ ] Send the iPhone and Android apps to the stores.
- [ ] Turn V2 on for a few test accounts, then for everyone. How to turn each part on and off is in OPERATIONS.md.

## V1 faults found while building V2
V2 has all of these fixed. V1 needs an app update to get them.
- An inbox item that couldn't be read had no way to be removed. The Dismiss button is ready on the branch `fix/v1-bugs`.
- Items deleted while a list was private can show to people the first time it is shared.
- At the largest text sizes, the cards at the top of Lists leave almost no room for the lists.
- After choosing a place, the search bar can stay on screen and hide Cancel and Add.
- On a shared list, a tick can come undone on screen for a moment when an older download arrives late. Nothing is lost.
- A recipe's picture is downloaded with no size limit, and a web page's limit is checked only after it is downloaded.
