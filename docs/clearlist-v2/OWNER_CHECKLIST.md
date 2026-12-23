# ClearList V2: what you need to do before release

Everything below needs you: a decision, a password, a device or an approval. Nothing here has been done yet. V2 is off for everyone until step 5. The details are in [BLOCKERS.md](BLOCKERS.md) (the B numbers) and [OPERATIONS.md](OPERATIONS.md).

## 1. Try it
- [ ] Look around V2 in the simulators on this Mac, on iPhone and Android.
- [ ] Try it on a real iPhone, Apple Watch and Android phone. The share sheet, Siri, notifications, timers and the camera can't be proved in a simulator (B5).
- [ ] Read the new wording in [WORDING.md](WORDING.md). It starts with the few places where the app may name one thing two ways; the full list, about 1,750 lines, follows by screen. Android uses the same words.

## 2. Decide

If you don't answer one, the last column is what happens.

| Question | If you say nothing |
| --- | --- |
| Ask for full calendar access, so an added event can be undone and clashes noticed? (B13) | No. The phone's own calendar screen is used |
| Store people's allergies and diets? It is health information (B17) | No |
| When someone asks a question about a shared list, may what other members wrote go to the AI if only the asker agrees? (B15) | Yes, and only for a list they pick for that question. Ask stays off until you turn it on |
| Agree to the new wording when the app asks for location with the camera? It would show in V1 releases too (B20) | V2 can't be released with it until you agree |
| Should each part of V2 have its own switch? (B18) | One switch on the phone for all of it |
| "Let the AI See My Lists" (you said yes to building it on 23 December; [AI_LISTS.md](AI_LISTS.md)): do you agree to its notice and to the privacy paragraphs drafted for the website? It replaces "Learn What My Lists Are For". With it on, our server keeps the names of your lists that aren't private, and sends them with each capture that is read | It stays off for everyone |
| The same setting: may a renamed list be read again (at most 3 times)? May a list that looks sensitive, once you unlock it yourself, have its name and words go with a reading (its items are still never read)? | A renamed list is read again; an unlocked sensitive list's name and words go |
| Should a receipt be offered a choice of list, like other captures? Today a receipt keeps its own place | No change |
| Should Android carry a small on-device model (about 6 MB) so it can match a capture to a list by meaning, as the iPhone does with Apple's own? | No. Android matches by words only |
| A notice that prints the reference of a booking you saved: when two different bookings share that reference, should the one already known be suggested? It is only ever a suggestion to review. On a deliberately hostile set it was suggested in 47% of such pairs | Yes, as a suggestion to review, never by itself |
| Two fixes add one more Haiku reading in rare cases: a cancellation of something not yet known, and the roughly 1% of captures the rules send straight to a specialist reader (so they get a type and extra details). Each is about 0.08p and counts towards the same limits | Both stay |
| A notice that says something was changed or cancelled can now find its booking by any code the page prints, even one with no label we know ("we have you under…"), when the page also names the booking or gives its exact start. For that, a new booking keeps hashed copies of up to 20 codes its page prints (never the codes themselves). On the third set this took changes and cancellations from 73% to 93% (fair half) and 59% to 90% (hard half), but on a fourth set of notices nobody had seen only 49% were tied to their booking, and 0% to a wrong one. A second fix is being made | Yes: it stays, always as a suggestion to review |
| Should the town after a home address be hidden from the AI too? Today the street, number and postcode are hidden and the town and country stay, because bookings need them | No change: town and country stay |
| Set the monthly and daily limits for Ask. Claude's suggestion: 100 questions a person a month, and no more than £1 a day and £10 a month for everyone together (calculated at about 0.07p a question with Haiku, not measured) | They are 0, so Ask can't run |
| Put the V1 bug fixes (branch `fix/v1-bugs`) on GitHub and open a pull request into `main`? | They stay on this Mac, and V1 doesn't get them |
| Also remove card numbers, phones and emails written in rarer ways before V1's inbox sends text? (B14) | V1 stays as it is |

## 3. Legal and website
- [ ] A lawyer's check of the privacy notice, the impact assessment and the AI terms (B9).
- [ ] The same check for "Let the AI See My Lists": its notice (in [WORDING.md](WORDING.md)) and the paragraphs "Lists the AI may see" and "Private lists" in `web/src/pages/Legal.tsx`. Two limits the wording has to stay honest about: the check that starts sensitive-looking lists as Private caught about 60% of sensitive names it had not seen, and in a test with lists named like instructions the AI's choice went to one of them in 4% of readings (it only orders suggestions; nothing is filed).
- [ ] Publish the privacy page. It is drafted; GitHub billing blocks the website from updating.

## 4. Put the server parts live
Each of these needs your yes first. Do them at a quiet time, after checking that the day's backup finished.
- [ ] The database changes, in the order in `supabase/ROLLOUT.md`. They only add; V1 keeps working.
- [ ] The server functions.
- [ ] Check that the temporary AI test function is gone.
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
