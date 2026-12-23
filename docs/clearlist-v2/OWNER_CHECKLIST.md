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
| Reading what your lists are for with Haiku, on phones that can't do it themselves: may a renamed list be read again (at most 3 times), and may a shared list's name be sent? | It stays off for everyone |
| Set the monthly and daily limits for Ask | They are 0, so Ask can't run |
| Also remove card numbers, phones and emails written in rarer ways before V1's inbox sends text? (B14) | V1 stays as it is |

## 3. Legal and website
- [ ] A lawyer's check of the privacy notice, the impact assessment and the AI terms (B9).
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
