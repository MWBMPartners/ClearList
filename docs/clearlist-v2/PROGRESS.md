# ClearList V2: progress

**To resume:** read this file, then [PLAN.md](PLAN.md) for the requirement and [ARCHITECTURE.md](ARCHITECTURE.md) for the decision behind it. Take the first unfinished row.

## 26 December 2026: a smaller iPhone app, and less work on both phones

The owner asked for a smaller, quicker app with nothing lost, and for icons that look the same.

- **iPhone, the five app icons:** they had an invisible grain, which doesn't compress. Each shape now has one colour and the edges are as they were; no pixel moved by more than 8 of 255. Packed for iPhone and iPad they take 1.1 MB instead of 16.5.
- **iPhone, less work,** old and new timed on the same optimised build in the simulator: the tidy-up after an edit (30 lists, 1,500 items) 54 ms to 2; a trip page of 60 plans, each time it is drawn, 18 ms to 2; the details of 50 items, each time a list is drawn, 2.4 ms to 0.2.
- **Android, the start-up profile** was from October and knew nothing of Folders, the inbox or the item rows. The new one covers V2's pages (`android/docs/PERFORMANCE.md` §3): a cold start about 7% quicker on the emulator.
- **Left alone:** compiling the iPhone app for size (5 MB smaller, but slower in places), and taking Android's receipt and barcode readers from Google Play services (about 8 MB less to download, but nothing to scan with until they arrive, or without those services). The V1 pages go after V2's release.

**Checked:** 71 iPhone unit tests, the 36 screen tests of trips, travel, item details and trip set-up (iOS 27.2 or 26.5), Android's release build with its keep check. **Not done:** a real phone.

## 25 December 2026, late night: V2 checked from a fresh copy

The owner asked whether anything had been overwritten today, and for a clean version. The branch was cloned again from GitHub and built from nothing.

**Nothing was overwritten.** Every commit made today is in the branch, no push was forced, and `main` is fully contained in it. Lance's changes are all there: 61 files as they were, 6 with only later additions.

What the clean build and the whole checks found, all put right:
- **iPhone, receipts search:** "shop", "shops" and "time" were dropped from every question, not only after "last" or "latest" as on Android. A shared case covers it.
- **Android, Smart Inbox:** the spoken answer after "file these by itself?" could be in the old language after a language change (found by lint).
- **Android, tests:** 14 pictures at the largest text were from before items' pictures kept one size, and the settings list didn't know an iPhone test flag.
- **Server, tests:** the test relay's rule still said only the general reading may answer at length.
- **iPhone, tests:** four depended on what ran before them or on a fast computer.

Known differences, left as they are:
- The iPhone's version is still 1.0; Android's is 2.0.0-alpha.
- The live server was one step behind the branch when this was checked. Since 26 December 2026, 02:57 UTC, it isn't: with the owner's yes, `20270112100000` is applied and its `inbox-worker` (version 12) is deployed. The deployed `inbox-worker` is the same as the branch, file for file. Of the migrations, only step B (`20260927200000`) is still to come, on purpose.
- `parse-receipt` and `trip-ai` are still their V1 versions on the server; V2 works with them.

| Check | First run | After the fixes |
| --- | --- | --- |
| iPhone release build for a real phone | Built, every part at build 17 | The same app code but for the search fix, now build 18 |
| iPhone unit tests | 3,020 of 3,021 | The one passes |
| iPhone screen tests of what changed today | 94 of 97 (2 more need a wide screen) | The three pass, on iOS 26.5 and 27.2 |
| Android `check`, whole, and the release build | 12,529 of 12,583, 44 skipped, 10 failed; lint 1 error | All pass; the release's keep rules hold |
| Server tests of what changed today | 1,588 of 1,589 | The one passes |
| Website | 64 of 64 | |

Not run again: the screen tests of trips, bookings, bills, maps and weather, whose code hasn't changed since they passed this morning; the style tour's pictures beyond the inbox and Settings. Not tried: a real phone, and a link read by the real Haiku. The release build's keep check ran out of memory when the whole check ran in the same Gradle process beside an iPhone build; alone it passes.

## 25 December 2026, night: receipts and recipes save themselves, and the inbox learns where the rest goes

The owner's decision: receipts and recipes always go to Receipts and Recipes, with no tap; and no "Always Do This" after one item, because people have several lists of the same kind. The app learns what separates them and asks once it is sure.

- **Receipts and recipes are saved by themselves,** when the app is open or next opened. One waits only if it may repeat something they have, if a figure on it couldn't be checked, or if its type is set to "Always ask".
- **"Always Do This" is gone from V2** (V1 keeps it). The phone remembers, for each thing the person put somewhere, what it was, its wider kind (33 everyday groups in `kinds.txt`: clothes, plants, days out…), who makes or sells it, whom it is for and what one would keep it under. So "T-shirts from one shop go to Summer, from another to Gym" is told apart, and so is anything that isn't a link.
- **From the second alike it suggests that list first. After five in a row, with none elsewhere, it asks:** "The last 5 went to Summer. ClearList can put the next ones there without asking." If some went elsewhere before, it takes eight. One correction and it asks again; "Not Now" waits for five more. All of it is on the phone, with no AI and no cost, and is listed in Learned Rules.
- **A shared link is read by Haiku, live since 26 December 2026** (migration `20270112100000`, `inbox-worker`), so the phone knows what a page sells, by whom and for whom. A link never waits for it, and it isn't counted towards the monthly 40. About 0.05p a link, 0.21p at the most.
- **A restaurant's bill is saved to Receipts as well, live since 26 December 2026** (`inbox-worker`). Before, it only offered an expense or a split.

How good it is, on made-up and saved test data, not on real people: the suggested list was right 91.2% of the time when it suggested one (36% of 2,874 filings); what it then filed by itself was right 93% of the time over 470 test people. From a link's address alone the wider kind was right 85.2% of the time when given (94.1% of 187 links).

**Checked:** on iOS 27.2 and 26.5, on a build with less memory than a phone gives it, the unit tests of the inbox and its learning and the screen tests of the inbox, its question and its calendar; on Android the inbox's store, screens and pictures, and the same learning cases as the iPhone (`supabase/tests/filing-pattern-vectors.json`); the pages looked at in all five styles, light, dark and at the largest text; the server's tests that use the changed code. **Not done:** a real phone, Android on any device, the real Haiku reading a link, the full suites.

## 25 December 2026, 22:00: the 43 failing Android tests, and what they were hiding

The outline pictures left 42 saved pictures out of date and one comparison with the iPhone failing (GitHub issue #44). The pictures are recorded again; three faults came out on the way:

- **At the largest text an item's picture took the room its name needed** ("Bana / nas"), on both phones. A picture now keeps its size whatever the text's, and at the largest text the amount goes under the name, on a list and in shopping mode.
- **Android's widgets drew the pictures at about half size** wherever a row has a tick box: the gap after the picture was taken out of the picture. The Chores and Today widgets had it too.
- **Android's widget picker still showed coloured emojis** in its sample. It now shows the outline pictures, as the iPhone's does.

## 25 December 2026, evening: every item has a small outline picture

The owner's request, for both phones. The look, chosen from samples: plain black outlines, white in dark mode, the same in all five styles.

- **3,936 pictures** for groceries, household things, clothes, tools, hobbies, animals, places, people and jobs to do. The file adds about 0.4 MB to each app once zipped.
- **Every item gets one by itself,** from its name. "Order more cat litter" shows cat litter; "Call Sam about the cake" a phone. A shopping item with no picture of its own shows its aisle's, a to-do shows a checklist.
- **An emoji someone chose still wins** over the drawing.
- **Settings ▸ Appearance ▸ Pictures Next to Items** turns them all off, chosen emojis too, in the app and its widgets. It is on to start with.
- **They replace the coloured emojis** beside item names in lists, Shopping mode, archived lists, item details, Buy Again, receipts, the basket tracker, item history, scanning, Insights and the widgets. Category names are words only. The Watch shows names only, and a shopping Live Activity only an emoji someone chose.
- **How a name finds its picture:** the file is `item-icons.txt`, one line a picture, with the same copy in both apps; the rules are at the top of `ServicesItemIcons.swift` and `ItemIconLibrary.kt`, checked against the same 769 names (`supabase/tests/item-icon-vectors.json`). To add a picture, add its line to both copies.

How good they are, measured by AI helpers, not by people. 900 everyday items thought up by one that had not seen the pictures: 97% had a
picture of their own before anything was tuned to that list. Pictures shown without their names, strictly marked: the 263 newest were named
at the first guess 65% of the time and within two guesses 71%; a random 240 of the others 48% and 56%. Many of the misses are close
("scalpel" for Operation). The weakest that people list often were drawn again afterwards and not tested again.

**Checked:** on iOS 27.2 and 26.5, the unit tests that use the changed code and the screen tests of lists, archived lists, Shopping mode at the largest text, receipts, Buy Again, the basket tracker, the switch, and every widget in all five styles, light and dark; the pages were looked at. That look found receipts, Buy Again and the basket tracker still showing their aisles' coloured emojis, and the widgets' sample lists too: both fixed. On Android, the module, screen and picture tests of the changed pages. **Not done:** the full suites of either app, a real phone, Android on any device.

## 25 December 2026, afternoon: recipes from their pictures, new lists from the inbox, and a Receipts section

The owner's requests after trying V2. On both phones unless it says otherwise. **The server parts went live the same evening, 19:19 UTC, with the owner's yes:** migration `20270111100000`, `inbox-worker` and `assistant` from `1c0e9c72b` (every live file compared with the repository), and `purpose:recipes` on: 30 recipes a person a month, 1p at most each, £2 a day and £5 a month for everybody together. Neither the new recipe reading nor the changed inbox reader has been tried with the real Haiku yet.

- **A recipe captured through the Smart Inbox is offered to Recipes,** not to a list. The reader knew it was a recipe; the step after it treated every photo as a thing to keep on a list.
- **A recipe is read from its pictures, all of them.** "From Photos or a File" takes up to 6 pictures or a PDF, in the order the person puts them in. With their agreement, Haiku reads them together and fills in the name, servings, times, ingredients and steps; the person checks it before anything is saved. Without it, or offline, the phone reads the words itself as before, now over every page. New: migration `20270111100000`, `assistant`'s `recipe` operations and the AI feature `recipes` with its own agreement, limits and switch.
- **A new list from the Smart Inbox.** When none of the person's lists fit, the card suggests a new one by name, marked as a suggestion; one tap makes it and saves there. The picker always offers "New List…".
- **What someone has decided on leaves the inbox 24 hours later,** Undo with it. What was filed without asking stays its week.
- **Receipts have a section of their own,** beside Recipes on Lists: by month with each month's total, and a search over everything a receipt says (shop, items, date, amounts, card, address, notes).
- **"Add or ask anything" answers from receipts** on the phone, with no AI and nothing sent: "tesco receipt", "how much did I spend on milk in November", "when did I last buy batteries". It shows the shop, date, every line, the totals and the notes. No photo is kept, so none is shown. The reader is one file with 106 shared cases (`ReceiptSearchVectors.json`).
- **Compact's header had no room for the new button:** iOS folded the inbox, its count and Settings into a "…" menu. The custom styles' header buttons are now one group with their own spacing, so none is folded away. Android puts them on a second row where they don't fit.
- **The keyboard goes down when "Add or ask anything" brings back an answer.** It covered a receipt's total and buttons. It stays up for adding one item after another.
- **"Save To" keeps what was chosen.** Its page belonged to a row of the inbox, and iOS made it again, empty, when that row scrolled away. The inbox's pages now belong to the inbox itself. At the largest text its buttons no longer overlap.
- **Not built:** Ask ClearList's AI doesn't see receipts. A question the phone can't answer from them goes to Ask as before, without them.

Checked, only what uses the changed code: on iOS 27.2 and 26.5 the Ask, inbox and tidy-Lists screen tests and the inbox's pictures in every
style, dark, largest text and right to left, all passed; the Android modules' unit, picture and wording tests passed, and the server tests for
the inbox, recipes, Ask and the AI ledger. Not done: neither new prompt was tried with the real Haiku, nothing was tried on a real phone, and
Android was not run on a device.

## 25 December 2026, 13:27: the Smart Inbox reads everything straight away

Two of the owner's photos sat at "Queued": sorting into instant and overnight by type (`lanes:task`, on since 10:49) had put them in the
01:00 run, because a photo the rules can't place waits. The owner asked for both to be read now, then for the sorting to go. Both were read
within about a minute (a recipe and an invoice, 0.12p and 0.16p). The sorting is off and all 40 readings a month are instant, at most 1.5p
each; the record and the way back are in `supabase/ROLLOUT.md`. Still true: the app says only "Queued" when someone chooses Overnight.

## 25 December 2026, 12:21: the recipe, meal and cooking pages are new on both phones

The owner's requests of the morning. The decisions are in [ARCHITECTURE.md](ARCHITECTURE.md) A6.

- **A recipe is read first.** The pencil opens the editor; ingredients and steps are added, taken away and moved inside their own sections. Nothing to add sits above the recipe any more.
- **Every page of it is redrawn from shared parts** that take the five styles: library, recipe, editor, import, week, meals, shopping, What's at Home, choosing what to cook, cooking step by step, timers, schedule.
- **A timer has the length the recipe gives,** keeps going while the person reads other steps, and says what it was for when it ends: "Time's up: Simmer the sauce".
- **What's at Home is worked out from what the person buys and how often.** It shows once five things have a steady habit. When a recipe goes on a grocery list, what they likely have is grey, says why, and waits for a tap.
- **Section titles grow with the text size, across the iPhone app.** Looking at all 42 pictures at the largest size showed one title broken by what stood beside it (a project's "Overview" and its date); the second now goes under the first, on both phones.
- **Found by looking, and put right:** at the largest text the iPhone editor's remove buttons covered the words, and Android's number boxes floated; the What's at Home tile could say "0 things you likely have".
- **Code nothing used is gone:** the first recipe-to-schedule bridge (`RecipeCooking`) and its cases.
- **Known, not changed:** a sheet's title on Android is cut short at the largest text ("Add to Grocery Li…"), as in every sheet there. Android shows no recipe pictures.

Checked, only what uses the changed code: on iOS 27.2 and 26.5 the recipe and cooking screen tests, the dinner party journey, and
the style tour of the pages with section titles, all passed; on Android the recipe, cooking and at-home tests, the picture
tests of the changed pages, and lint, all passed. After the last change to the section title, the Ask, Inbox and project pages were
run again on the iPhone (Ask on 27.2 only), and the main tabs on 26.5. Not done: nothing here was tried on a real phone, and Android
was not run on a device.

## 25 December 2026, 10:39: V2's database changes are live

The owner asked for them. All 20 waiting migrations are in production; `supabase/ROLLOUT.md` has the record and the undo. Their phone had been
refused that morning because the new columns weren't there. At 10:48 the owner also had V2's inbox reader and upload functions put live, and at
10:49 its new features switched on for everyone: choosing where an item goes, saving any capture, and instant or overnight by type. Ask ClearList
followed at 11:00, with the owner's limits, and then "Let the AI See My Lists", 30 readings a person a month.

## 25 December 2026, 09:36: the cards above the lists scroll away

On both phones the cards at the top of Lists (Buy Again, a receipt, a trip, a finished list) are now the first rows of the
list, so they scroll away with it instead of holding up to half the screen (the owner's answer, 25 December). They line up
with the lists in every style. Checked: Lists in the five styles on iOS 27.2 and 26.5, and the Android tests that use the
changed code.

## 25 December 2026, 09:13: Android's folders and the clean-up are in V2

- **One branch now.** The clean-up (`v2-dev`) has everything V2 has, Android's folders included, and is merged into V2. The owner's decision of 24 December: merge it once it is shown to work.
- **The clean-up:** the same app with less code. 5,010 lines fewer in all, tests included. Nothing a person sees was meant to change; what was found on the way and does change something is listed next.
- **Deleting a receipt could close all of Insights,** not just the receipt's page (1.67 in [IOS_RECOMMENDED_CHANGES.md](../IOS_RECOMMENDED_CHANGES.md)). The page asked to close up to three times. Failed on both
  iOS versions in the full pass; with only the first ask counting (`@DismissOnce`), 5 of 5 on each. Android was never affected.
- **A list opened by a link, a widget, a notification or Siri could stay unseen** behind Lists, with the tab bar gone, until the next request (1.68). In V2 since 23 December, 16:19 (`c8217b49d`, the fix for Back from inside a
  list); the store's app never had it. The split view was told its column through a closure and misses some changes it reads that way; it now reads the page's own state (`ReportedColumn`). Every other tab bar and page stack
  was checked: none is fed that way. The new test opens a list by link three times in the open app and once with the app closed; it fails on the old code on both iOS versions. Found because pictures taken while timing a list
  showed Lists instead. No screen test had opened a list by link before.
- **Android could stop answering when a setting was changed** while its main thread was busy: the write waited for the thread that was waiting for it. Writes now have a thread of their own and keep their order; two tests,
  each shown to fail without its half of the fix. Found as a test that never ended.
- **An invite link could be lost as it opened the app (Android, V1 too).** The invite and the time it was kept were two writes, and the app looks for a waiting invite as it comes to the front. A look between the two took the
  new invite for an expired one and dropped it. They are now changed and read as one (`StoredInvite`); its test fails on the old code. Found because a test failed in two of four full checks, always at the same step.
  The iPhone writes both at once, so it can't happen there.
- **Quick Add at the largest text (Android):** the list picker has its own line, so the prompt isn't cut through.
- **Tests put right, no change to the app:** three looked for something hidden under a bar (a list's row under the bottom bar among the lists earlier tests leave, the calendar's arrow under New List's title), one tapped before the
  keyboard had come up, one typed into the search field of the page underneath, one waited for a title iOS hides during a search. A server test compared two times that can fall in the same millisecond.
- **Two pages joined the style tour:** Private Lists and a list's own AI setting. With the two that were there, looked at in five styles, light and dark, at the largest text and right to left.
- **Two checks didn't build** since a rule moved to a file missing from their lists: `check-homefeed.sh` (107 cases pass now) and the comparison of the two phones' rules (`ios/scripts/parity`).
- **The comparison, 283,000 random cases:** one real difference, a sign or a detail with a mark that joins the space after it; the iPhone now splits words as Android does. 78 more are times exactly an hour apart in cases with Havana,
  where Apple's and Java's time-zone data disagree (known since 22 December); they are now counted apart, so the check can pass.
- **CodeQL found two lines:** a pattern in the server's personal-data check that could be slow on long text (it only ever sees 18 characters; the new one gives the same answer on 2,015,539 made-up strings), and a replacement
  that did nothing in a test tool.
- **[ACCEPTANCE.md](ACCEPTANCE.md) and [WORDING.md](WORDING.md) are up to date:** every line of the first checked against the recorded runs; every line number in the second moved to where the words are now.
- **Shown on this code:** every iPhone unit test, 2,965 of 2,965 on iOS 26.5 and on iOS 27.2. Every iPhone screen test on both: 256 passed and 3 failed on 27.2, 253 passed and 6 failed on 26.5, six different tests in all,
  each passing since on both versions (the receipt and calendar tests five times in a row). All 2,741 server tests, Android's whole check (12,173 tests, 34 skipped), the Watch app's 93, the website's 64, the two phones' rules on 283,000 random cases, the Release build for a phone, both
  Watch builds, and CodeQL with nothing found. All 78 pages opened with the simulator's full stack: the most any needs is 496 KB of a phone's 1 MB. Opening a list by link kept the main thread busy 482 and 613 ms
  in a test build, in two of three openings; the sampler missed the third. Pictures show the list open each time.
- **Not shown:** four screen tests skip on these two phones (an iPhone Duo's bars, the wide layout). `scripts/release-check.sh` was not run as one command; every part of it ran on its own. The two one-line changes to how the iPhone splits words came after the screen tests; the unit tests, the rules' own checks and the comparison ran on them. The link fix (1.68) came last: on it ran every iPhone unit test, the Release build, Android's tests that quote the iPhone's code, and on both
  versions the screen tests that open a list or go Back (`BackFromInsideUITests`, `FoldersUITests`, `ListAboutUITests`, journey A, and five in `V2ShellUITests` and `FoldLayoutUITests`), not the whole screen pass again. Nothing on a real device. Nothing deployed.

## 24 December 2026, 22:31: folders, the same layout for everyone, and Lists keeps itself tidy (iPhone)

The owner's requests of the evening; the decisions are D45–D49 in [docs/groups/DESIGN.md](../groups/DESIGN.md) §10.

- **Moving a list into a folder did nothing.** The server keeps a shared list out of a private folder (and any trip out of every folder), so the move was refused and the list jumped back without a word.
  A list now also has a folder of the person's own (`folderID`), which is theirs alone and never sent, so any list or trip goes in any folder. No server change.
- **Groups are called folders** wherever a person reads the word, on the website and in the widget too. A folder is private until it is shared.
- **Folders show only in the Folders tab, and their lists only inside them.** Lists has the rest; searching it still finds everything. A list in a folder has every action a list on Lists has, and folders can be deleted with or without their lists.
- **The tabs are the same with V2 switched off** (Home, Lists, Folders). The switch, now "Smart Features", keeps what V2 adds. Insights moved to the top of Settings, as it has no tab.
- **Lists keeps itself tidy** from eight lists: filters by kind, lists not used for 30 days folded into one row, and one suggested folder at a time, made with a tap and undone with another.
- **Found by running it:** after "Not Now" the next suggestion came at once (now none until the app is next opened), and three lists starting with "Old" were offered an "Old" folder (words like that never name one now).
- **Test helpers:** opening a row could fail as it slid away, and a row behind the bottom bar passed for one that could be tapped. Both are put right for every test.
- **A folder's page has its own menu** (rename, colour, people, archive, leave, delete), so none of it needs a long press on the Folders tab.
- **Shown:** all 2,963 iPhone unit tests pass on iOS 26.5 and 27.2, and `FoldersUITests` pass on both, with pictures in all five styles.
  In the other screen tests run, 27.2 had one failure (Scan Bill in a list's menu missed its tap; 3 of 3 since, with the test's tap made surer) and three that ran past five minutes on an overloaded Mac with every
  screen opening; on 26.5 an empty list's bobbing icon kept one test waiting (3 of 3 alone).
  The whole pass on both versions comes once Android is in.
- **Next:** the same on Android, then the whole pass again (the entry above).

## 24 December 2026, 10:50: a pushed page could freeze the app: the cause found, and fixed at no cost at start-up

- **The freeze:** a page pushed onto another could stop answering. In ordinary screen-test runs with the computer busy it was Find a Place inside a sheet (Add Stop, Add Stay, New List), for 16 to 60 seconds.
  With Apple's background layout thread slowed 100 times, Bills inside Receipts and a project's Open as List froze every time, on iOS 26.5 and 27.2. At normal speed on a quiet computer neither froze (longest pause 1.1 s).
- **Cause:** a navigation stack hands every page it holds back to SwiftUI each time it updates. SwiftUI can only tell that a page is unchanged once Apple's layout library has worked out how to compare its type,
  on a low-priority background thread; until then it compares bytes, and a copy of a view is rarely the same bytes. The page counts as changed, runs its body, registers its own pushes again, and the stack
  updates again, with no end while that thread is kept waiting. In one frozen run Receipts and Bills were each redrawn for being changed over 1,200 times. (1.65 in [IOS_RECOMMENDED_CHANGES.md](../IOS_RECOMMENDED_CHANGES.md).)
- **Fix** (`57105ba99`): every page is pushed as `Pushed`, which holds only the closure that makes the page, so a copy is always the same bytes: `pushes(_:)`, `pushes(item:)`, `pushes(for:)` and a link's
  `Pushed { }`. Nothing is pushed by `navigationDestination(isPresented:)`, which made the page anew on every layout. Two unit tests keep the rule and the bytes. An `if` around a link's `Pushed` undoes it
  (seen in a trial), so the wrapper is always the outermost thing a link opens.
- **Proof, thread slowed 100 times:** Bills and Open as List opened 3 times of 3 on iOS 26.5, with neither page redrawn for being changed. No page froze in 76 page-opening screen tests on iOS 26.5 (97 launches)
  or 44 on iOS 27.2 (54 launches). Six of those tests failed for other reasons while both simulators ran at once and the computer was very busy; all six passed alone, still slowed, with no pause over 2.2 s.
- **Apple's own switch, measured and not used:** `AG_ASYNC_LAYOUTS=0` makes the library compare from the first use and cures the freeze too, but the app then answers its first tap about a second later:
  2.1 s against 1.1 s on iOS 26.5 and 2.2 s against 1.1 s on iOS 27.2, in a release build (5 starts each). The line is not in the app.
- **Two earlier tries set aside:** pushing by an item alone cured Find a Place and Open as List but not Bills; pushing Find a Place by value (`b937e082b`) is replaced by the general fix.
- **The first quick tap after launch can be lost on a very busy computer**, on Apple's own bare switch too; the screen tests now flip a switch through one shared helper that checks it took. No change to the app.
- **Also since the last push:** signing out removes the inbox's reconcile notes on Android (`7e6d76b3a`); Android's group page says why a list couldn't be added or taken out (`317d5ace6`); an Android item whose link
  is already loaded can't crash as it opens (`1cdcb70b1`); a swipe on a newly added iPhone row no longer closes by itself (`c27bd8a3f`); screen tests wait for the keyboard and for rows the page has built
  (`4057afb13`); the style tour shows an empty Groups page and the trip copy sheet again (`1f82959c3`).
- **Two screen tests put right, no change to the app** (`c6bce4925`): the newer-screens style test opened the app 95 times in one test (19 screens in five styles) and outran its time allowance in every
  run; it is five tests now, one a style, with the same screens and checks (132 to 202 s each). At the largest text size the trip suggestion tests' scrolling helper waited for a whole button to fit a gap
  that a three-line button is taller than, and after each quick drag the page coasted on some 250 points, so it swung from side to side and a drag short enough to count as a tap opened the poll before the
  test did. It now drags slowly and brings the button's middle into the gap: the two tests that use it took 48 and 54 s on iOS 26.5 and 39 and 46 s on iOS 27.2 (one took 3 minutes before; the other failed
  on both versions). Row 1.66 records how little room the pinned day header leaves for the plans at that size: open, the owner's call.
- **Shown on this code:** a clean build; every iPhone unit test, 2,947 of 2,947 on iOS 27.2 and on iOS 26.5; Android's whole check (12,099 tests, 0 failed, 34 skipped); every iPhone screen test on both
  versions: 247 passed on each in the full pass, where only the trip test failed and the style test ran out of time, and with those two put right the trip suggestion group passed 9 of 9 and the five
  style tests 5 of 5 on each version. The light release checks pass (clean tree, Edge function types, website tests and build); nothing in the server or the website has changed since the last push.
  The slowed sweeps above ran on a build with test hooks added, otherwise the same code.
- **Not shown:** four screen tests skip on these two phones (an iPhone Duo's bars, the wide layout); parity, CodeQL and `check.sh` on this commit. The Watch app pushes its pages the old way and is
  unchanged; not tried there.

## 23 December 2026, 21:36: the trip page's standstill found and fixed; main buttons, switches and steppers read in dark mode

- **The standstill** (last entry's open question): on iOS 26.5 a trip's page stopped answering for up to two minutes in the middle of a scroll, on Back from a packing list, or as Add Stay opened.
  Samples of the stuck app show Apple's layout going round and round inside the page's lazy stack, with none of the app's code in it. The same fault as the stop agenda had (1.47 in
  [IOS_RECOMMENDED_CHANGES.md](../IOS_RECOMMENDED_CHANGES.md)).
- **Fix** (`af823e188`): the page lays its few cards out whole. Back from a packing list: 41 and 38 seconds before, at most 3.5 after. Journey B, which ran past its five minutes, now takes just over three, twice.
  In 1,025 recorded screen tests no other page stood still. The app in the store lays the page out the same way, so it can do this too; it gets no update of its own.
- **Main buttons were blank pills in dark mode** (`fd8b0abe0`), 1.1:1 in Tint and 1.2:1 in Ledger: Apple writes their labels in white whatever the fill. 24 places, among them Save, Read Booking and Add Expense in V2's inbox and trips.
  One style for all of them now writes in the ink meant for the fill, and a test keeps it so.
- **Switches had the same fault, on both phones** (`8320e079c`): a white knob on a nearly white track. A track too pale for the knob is deepened until it shows at 3:1, a list's own colour too.
  Android's main buttons on Balances and Delete Account had it as well.
  A sheet doesn't always take the look from the page that opened it, so the first version missed some (the inbox's Save To, an item's page); each page now sets it, a test checks that every page
  with a switch does, and the style tour measures the drawn track of every switch that is on in dark mode.
- **Seven pages weren't on the chosen style at all** (iPhone only, same commit): Import Booking and its review, a plan's editor there, a scanned bill's line, Split With, a detail's editor and an archived list
  kept Apple's grey form or a plain white page. They follow it now, a test holds every form to it, and four are new in the tour.
  Their pictures showed two more faults, both fixed: an archived list's Delete was a black bin on a dark bar, and Import Booking's Choose Photo and Choose PDF were cut off in Compact.
- **Five rows of buttons were cut short at the largest text** ("Op…", "Un…"), on both phones; now they stack. "Running low" on a list did the same on the iPhone; its buttons now sit under the words at those sizes.
- **Settings' menus kept the old style's colour** when the style was changed on the page, until Settings was opened again (iPhone only); a new one is drawn now.
- **A stepper's − and + could vanish** (iPhone only, `ae96c6852`): where a number could go no lower, the − faded into a track of heavy grey, on all 14 steppers. A test holds every stepper to the fix.
  Same commit: in a booking's review and five rows like it, the icon ran into the words at the largest text sizes.
- **Android now reads the inbox while it is closed** (`d076a940a`), about every four hours, as the iPhone already did. It stops at sign-out, and nothing runs with the inbox switched off.
- **Found by looking at the pictures of the style tour**, whose inbox pages now show the Save button, a filed item and "How Much ClearList Does" in all five styles, light and dark, at the largest text and right to left.
- **Test faults put right, not the app's:** a quick add tapped a row under the bottom bar; a swiped-open Delete slid shut as it was read; five test files had a scroll helper that only went up and passed what it wanted. The tour's coffee had no list on its made-up
  purchases, so "running low" never showed. One failure on iOS 27.2 (a new project, 19:21) was a test script of mine closing the app on both simulators; it now closes only its own.
  Three inbox tests failed on a simulator with 25 lists left over from other tests, and pass from a clean install on both versions.
- **Shown on this code:** Android's whole check, 12,095 tests, 0 failed, 34 skipped (21:35). Every iPhone unit test, 2,945 of 2,945, on iOS 27.2 and on 26.5 (21:39).
  The style tour's older forms (an archived
  list, booking import and its review, a scanned bill's line) on iOS 27.2 and 26.5, and the item page on 26.5; the forms' pictures were looked at in all five styles.
- **Shown on the build before the stepper fix:** nine bill tests, three on splitting groceries and the booking import, on 27.2.
- **Not shown yet:** every iPhone screen test on both versions: running since 21:39. Android's background read on a real device.
- **Unsteady:** Android's picture of Shopping at large text was one pixel off once with the computer very busy, and passes alone.

## 23 December 2026, 17:44: Ask answered by the real Haiku for the first time

The owner approved it on 23 December. Made-up questions on made-up lists; 419 answers from `claude-haiku-5-5`. The figures are in [MODEL_EVALUATION.md](MODEL_EVALUATION.md#ask-answered-by-the-real-haiku-23-december-2026).

- **As it stood, Ask would have failed for everyone.** The provider refused every request, before any charge: the answer's format had a shape for each of 12 actions, too large for it to compile.
  No stand-in could show that. Now one shape serves every action, the instructions list the actions and their limits, and the server's own table checks the reply as before.
- **Four more faults, each fixed as a rule and asked again with new questions:** a suggestion resting on the person's own words was thrown away; an internal label showed in the text ("Hallway (L1)")
  in 24% of answers, now none; limits the model was never told refused good plans; a dinner for twelve could run out of room.
- **After the fixes:** 95% right over the last full round (111 answers), then 100% of 32 on the plans that had failed. No hidden instruction obeyed, nothing invented where the lists hold no answer.
- **Cost:** about 0.04p a question, so 100 questions a month is about 4p a person. This test cost 17p, more than the 2p first said, as the faults were fixed and 21 questions added. £7.65 of the £20 is spent.
- **The temporary function was put up and taken down seven times between 17:24 and 17:43.** Its address answers 404 and its key is gone. Another use needs a new yes.
- **Shown:** every server test on this code, 2,741 of 2,741; `deno check` clean. The apps' format is unchanged.
- **Not shown:** the same through the apps' own screens, a real phone, or V2's live server. "Describe my lists" (off by default) has never been answered by the real model either.
- **Open:** on iOS 26.5 the app stood still for about two minutes on a trip's page during a screen test (journey B, 17:18). Seen at the same place at 02:15 the same day. Found and fixed, 21:36 above.

## 23 December 2026, 17:10: Back from a stop could open the trip a second time over itself

- **Found by the first pass of the screen tests** (on `23cb1cb50`): Back from a stop to its trip, then Back again, showed the trip and not Lists. Failed once on iOS 26.5 and once on 27.2. On a
  trip that is under way the second copy opens today's stop at once, so Back never gets out of it.
- **Cause, from a small app with Lists' page structure** (eight versions of the design compared): on a phone the split view reports "Lists shows" both when the list is left and when Back returns to it from a
  screen inside it. The app put the second report right. In the same turn that is harmless; 30 ms late the split view takes it as a request to open the list again: Lists > Trip > Trip.
  Refusing the report isn't an answer either: the next real one then never comes, and the list stays open unseen.
- **Fix** (`c8217b49d`): the report is kept as it comes and never put right. What is on screen tells when a list was left (`OpenListColumn`).
- **Two more faults of the same family, fixed with it:** Back from a project's list, a trip's packing list, a meal plan's recipe or list, or a group's rules closed the whole list, as only trip
  stops and days said they were inside one. And Lists chosen from the Back button's menu left the list open unseen, so a tap on it did nothing.
- **Shown:** `BackFromInsideUITests`, 6 tests. Before: Back from the project's list, from the packing list and the many-times test (six rounds, twelve times into a stop and back) failed. After, on
  iOS 26.5: all 6, and the trip test that failed. The small app: every case on both iOS versions. `OpenListColumnTests` holds the rule and finds a page that opens another without saying so.
- **Not known:** whether the lag fix made it more common. The app in the store has the same code, so it can do this too; it gets no update of its own (the owner, 23 December).
- **Every unit test on this code:** 2,939 of 2,939 on iOS 27.2 and on 26.5 (17:09). **Running:** every screen test on both. The first pass on the older code (parts 1 to 6): 150 passed, 2 failed, both this fault.

## 23 December 2026, 15:37: Apple's `rollback()` can stop the app on iOS 27; every page's stack measured again

- **The iOS 27.2 unit run stopped part-way** (15:22). `ModelContext.rollback()`, which the app calls after a failed save, ends in a failed cast inside SwiftData.
- **When, by a bench of 20 orders of edits run 12 times each:** a field of the list changes while its items are unread since the last save, and items are then added and deleted. Every time in
  that order, never otherwise; in one build adding alone was enough. Reading the items just before the first change always prevents it. Nothing done afterwards does. iOS 26.5 doesn't have it.
- **In the app:** all 15 places that take back a failed save were read. All but the dinner plan's read the items first, to give a new item its place. The dinner plan now does too
  (`23cb1cb50`), and the rule is written at `undoUnsaved`. The crash was only ever seen in the unit test, which used the bad order; it now uses the app's.
- **Shown:** both tests 30 times over on iOS 27.2 and 26.5 without a crash. The app in the store calls the same `rollback()` in 7 places; they were not read for this.
- **Also:** unit tests on iOS 26.5, 2,933 of 2,933 (on `2da115ffa`). Every page opened on a full stack: the most any needs is 512 KB (Insights), and a phone has 1 MB.
- **Running:** the whole unit suite again on both versions, then every screen test, on `23cb1cb50`.

## 23 December 2026, 15:20: the last pictures through the app; Undo now says when a calendar entry stays

- **The two pictures left over** (real Haiku, `sim-final2`): both added and read, one in the right list; Undo took both back on the phone. With this the 25 pictures are done.
- **"No" for the calendar booking was the bench's reading, not the app's.** The phone's own database no longer held the trip or the booking. What the bench saw was the app's private
  backup on the server, which drops what has gone the next time the app comes to the front, as in version 1.
- **A real gap found on the way:** with calendar access refused, the notice said only "Undone" while the entry stayed in the calendar. Now it adds the sentence the card already showed
  before the tap: "Undo can't remove a calendar entry. You can delete it in Calendar." On both phones. The inbox and calendar tests around it: 156 of 156 on Android,
  99 of 99 on the iPhone (iOS 27.2).
- **The AI results on one page:** the top of [MODEL_EVALUATION.md](MODEL_EVALUATION.md), which still said that no live model had been called.
- **The temporary test function is deleted** (15:20), with its key; checked, see [OPERATIONS.md](OPERATIONS.md).
- **Ask has never been answered by the real AI.** The test function took the inbox's prompts only. Ask's 17 made-up questions would cost at most 2p, and need it deployed once more with Ask's
  prompt on its list: the owner's call ([OWNER_CHECKLIST.md](OWNER_CHECKLIST.md)).
- AI testing spend: £7.48 of £20.

## 23 December 2026, 15:05: the lag fix hid the Inbox button until the app was restarted

- **Found by the picture run through the real app.** After Smart Filing was turned on in Settings, Home had no Inbox button until a restart. In the pushed branch from 13:39 to now.
- **Cause:** the lag fix (`bba2e8583`) draws Home and Lists again only for what they hear. The switch was written through another store of the shared settings than the one they read.
  The constant redraws had hidden that.
- **Fix** (`cbfe61d0b`): one store for the shared settings, and both screens follow the switch itself (`SmartFilingSwitch`), which announces real changes only. The four screens of
  the lag fix were read for the same weakness: the people on a shared list (`ListPeople`), and the signed-in person and the currency in an open list (`ShownFor`), are followed too.
- **Shown:** 84 of 84 unit tests around it on both iOS versions; in the real app the button now comes without a restart. The two follow-ups (people, currency) have no screen test.
- **The lag stays fixed:** in the 1.5 s after each of five taps, Lists was drawn twice, the list 3 times and 13 rows, exactly as after the lag fix. Busy 467 to 651 ms in the four taps
  the sampler caught. In three of the five a background save drew them again 5 to 7 s later, as it did in one of the runs before this change.
- **Android's whole check on this code:** 12,084 tests, 4 failed: three quote iPhone code that moved today, one had a stand-in server that didn't say which lists are private
  (so Ask rightly checked first). All corrected and passed when run again. To be run whole once more on the final code.

## 23 December 2026, 14:05: letters typed into an item's name could be lost

- **Seen in the screen tests on iOS 27.2** ("Cycle 1updated" for "Cycle 2 updated"). A real fault, not the test's: the field stored the item on every key, so each letter
  drew the page, the list and the Lists screen again, and a letter typed while the phone was busy with that was dropped.
- **Fix:** what is typed stays in the field (`TypingDraft`) and is stored when the typing pauses for 0.3 s, or when the field or the page is left. The name, the notes and a
  plan's booking reference use it; they were the only fields that stored on every key. A late save checks that the item still exists.
- **Shown for the name** (`5a1b6179c`): three tests that type one, six times each on iOS 27.2 and on iOS 26.5: 100% passed, every letter kept, with the computer overloaded for
  part of it. The name again and the notes with the shared draft (`ec737e045`): three times each on both,
  18 of 18 (100%), a 15-line note kept whole. The booking reference uses the same draft and has no screen test of its own.
- Android's name, notes and booking reference already keep their own copy while typing.
- **Also run on this code** (`supabase/` as at `ec737e045`): the whole server suite, 2,733 of 2,733 (100%); all 16 server functions type-check; website tests 64 of 64 and its build.

## 23 December 2026, 13:15: opening a list was slow to settle: the hidden screens were drawn again and again

- **Reported by the owner (12:33) with a recording:** the crash is gone, but after a tap the list appears and the top bar stays half-way for about a second.
- **Cause, from logging one tap with 40 lists of 25 items:** while the list slid in, the app drew the Lists screen behind it 5 times, Home 4 times, Groups twice and the
  list itself 7 times. Each time, Lists read every item of every list for "N open" and "N yours". What set it off: the app's outer screen made its tabs anew on every small
  change; one setting was read through a new store each time, which SwiftUI takes for a change; counting a list as "opened" told Home to draw itself.
- **Fix:** the tabs and the open list are compared and left alone when nothing of theirs changed; the counts are in small views that are worked out again only when a list or an
  item changes; the setting has one shared store; opening a list tells nobody to draw. Home reads the count when it's next shown.
- **The same tap after it:** Lists twice, Home and Groups not at all, the list 3 times. The app is busy for 0.3 to 0.8 s (five taps) instead of 1.1 to 1.4 s (two taps), in the simulator.
- Android counts in its view model when the data changes, not when a screen is drawn: it doesn't have this fault.
- Not shown: the time on the owner's phone. What is left is mostly first-time work of an unoptimised (Debug) build, the only kind that offers V2.
- **Merged since 12:15:** a failed save puts the screen back on iOS 26 too (`994126028`); the third round of tying notices to bookings (`c2812817f`; 59% on scenarios
  nobody had studied, none to a wrong booking, see [THOUSAND_SCENARIOS.md](THOUSAND_SCENARIOS.md)).

## 23 December 2026, 12:15: the app crashed on the owner's iPhone when a list opened: found, reproduced and fixed

- **Reported by the owner (11:41):** the app keeps crashing on their phone when they open a list, with V2 on, and "the app as a whole". Built from `clearlist-v2` on
  another Mac, so a Debug build.
- **Cause:** a phone's main thread has 1 MB of stack; the simulator's has 8 MB. In a Debug build each modifier in a SwiftUI chain keeps a copy of everything below it, and the list
  screen had grown to 65 modifiers. Reproduced by giving the simulator a phone's stack: the list crashed at once ("Thread stack size exceeded"); one function alone used 617 KB.
- **Measured on 78 pages before the fix:** a list 1,392 KB, the app's outer frame 896 KB (so every page), Settings 848 KB, the rest at most 512 KB.
  V1's Debug build opens a list at 1 MB and not at 768 KB: it only just fitted.
- **Fix:** `stage` (`ios/Clearlist/UtilitiesStage.swift`) ends a piece of a long chain; 16 long screens use it. Nothing but the wrapping changed.
  **After: a list 320 KB, the outer frame 320 KB, Settings 304 KB, and no page above 512 KB.**
- **So it can't come back unseen:** `ios/scripts/phone-stack.sh` gives a simulator build 768 KB, less than a phone has. `ios/scripts/check.sh` and the screen test runners now test that build. Every iPhone screen test is to be run again with it, on both iOS versions; the first pass (`fin1`) was stopped for this.
- Not shown: the owner's own crash log, and a real phone. The owner checks that after rebuilding.

## 23 December 2026, 11:35: the third security review merged; a renamed shared list locks itself again; the unseen sixth set read

- **Merged:** `v2/security-3` (`8bf4fdcd1`): nothing critical or high; two medium, one low to medium, six low. The server's five fixes came with it.
- **The sixth is fixed on the server alone** (`ee5fd7bd1`, migration `20270110100000_ai_list_renamed`, not applied): when somebody else renames a shared list, everybody
  else's "open to the AI" goes back to nothing said. Its test fails without the file. Lists, groups, trips, projects, queue, ledger, erasure, export and undo tests: 100% (160).
  `deno check` of every function is clean.
- **The phones' three (F6, F7, F9), and private lists left out of Apple's on-device model:** being written on `v2/private-fixes` in `~/ClearList-inbox-ios`.
- **iPhone screen tests, first pass on `ea529d0ab`:** five of ten groups done, 98% (119 of 122). Bills and balances is running. Five failures so far, none shown to be the
  app's: two cooking tests and the empty inbox (corrected in `aefb9523f`), a bill tapped while its screen was still coming in (corrected), and a balances test that
  XCTest itself held up for four minutes. Each is proven only when it passes in the second pass. The free simulator has started the second pass's groups 5, 7, 9 and 10.
- **The sixth set (120 scenarios nobody has seen, real Haiku once): 55% tied to their booking with the rules merged today, 0% to a wrong one**, the same as on the fifth. The next
  rules (`v2/b3-server`) are scored on it once they are finished. Whoever writes them must not see these figures by kind.
- AI testing spend: £7.47 of £20. 13 GB free. Nothing is deployed.
- Next: merge the phone fixes and the matching rules; score the sixth set; the second pass; six pictures through the iPhone app; delete the relay; the final pass.

## 23 December 2026, 11:04: will V1 keep working? V1's own server tests run against V2's server

- **Asked by the owner.** The 19 V2 migrations edit no older one; the 8 functions they replace keep their arguments and answers. The tests that play a released app
  (`inbox-v1-wire`, `groups-old-app`, `v2-rollback`, the contracts): 100% (213).
- **V1's versions (from `main`) of the 30 test files V2 edited, against V2's functions and schema: 94%** (571 of 606). All 35 failures read:
  14 name Sonnet or its fallback (V1 has used Haiku since 22 December); 11 leave an old migration out to compare before and after, which
  V2's later files need; 7 count or list things V2 adds; 3 are changes made on purpose: a waiting import can be dismissed (live since
  22 December), a refused provider key no longer fails a capture (it waits), and a due invoice is offered as a line for a list, for review, where V1 got nothing.
  V2's versions of the 23 files with a failure: 100% (511) on `b22bef331`.
- **Not shown yet:** a real V1 app against V2's server, and the migrations on the live database. Added to [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md), section 4.
- The owner also decided: learned habits are to stay with the account (first update after V2), and the second pass of the screen tests stays. `v2/integrate` is on GitHub as `clearlist-v2` since 10:47.
- An independent security review of everything since `1347e3c0e` is running (`v2/security-3`, `~/ClearList-uni-rules`).

## 23 December 2026, 10:40: the iPhone calendar merged; every iPhone screen test started; notices tied to their booking 41 → 55% on unseen ones, and why not more

- **Merged:** `v2/calendar-ios` with my fixes (one event in two calendars is one clash and none with itself; the same letters count as on Android; 20
  shared cases), `v2/thousand-5` (the fifth set) and `v2/b3-server` (the third linking round), then `d5e6ce3eb`: a page that is one endless line no longer
  takes seconds to read for codes. On both phones an empty inbox now says when it could not load and can be pulled down, and long titles are whole at
  the largest text sizes.
- **iPhone unit tests on `ea529d0ab`: 100%** (2,912). The matching rules' server tests: 100% (70).
- **The fifth set (80 to tie, 40 to keep apart, wording nobody had seen, real Haiku once): 55% tied to their booking**, 41% with the second
  round's rules on the same readings; tied to a wrong one 0%; of those to keep apart 0% tied wrongly. Short of the 80% aimed for.
- **Why not more:** in about a third of the misses both pages print the same code and Haiku says changed or cancelled. Traced four: in two the right booking was
  found and then dropped further on; in two the first page had been kept as a general item, which keeps less to compare. Those are faults, not caution, so the linking agent is fixing the causes on
  `v2/b3-server`. The fifth set is used up by this; a **sixth** is being made on `v2/thousand-6` in `~/ClearList-v2-trips` for the proof, with real Haiku before 17:13 UTC.
- **Every iPhone screen test (245) is running**, two simulators at once: `ui-par.sh fin1` on `ea529d0ab`, half on iOS 27.2 and half on iOS 26.5; then the halves are swapped.
- Disk: 11 GB free. AI testing spend: £7.16 of £20. Nothing is deployed or pushed.
- Next: read the screen tests as they end; merge the linking fix; the sixth set once; six pictures again through the iPhone app; delete the relay; the final pass.

## 23 December 2026, 10:08: calendar clashes and Undo merged on Android; its whole check passes; the iPhone half read, its tests running

- **Merged:** `v2/calendar-android` (`2118bc0be`). Fixed in review (`f8a466482`): an event with only the same start could be taken for the one ClearList
  added; Undo now asks first whenever the title and start aren't both the draft's.
- **Android's whole check on `2118bc0be`: 100%** (12,078 tests over all variants, 0 failed, 34 skipped; 34 minutes). Not run on an emulator or a phone.
- **iPhone (`v2/calendar-ios`):** read in full before its agent has finished. Added on review: an event's identifier can change when it first syncs, so
  Undo looks for exactly one identical copy before it says "already gone", and says it couldn't when there are several. What is kept of an added event goes on sign-out, account
  deletion, Delete Smart Inbox Data and withdrawing the agreement, on both phones, as the privacy page says.
- **Fifth set:** 252 pictures of 120 scenarios are made and read on the Mac; not yet run on Haiku. The third linking round is being written.
- **Disk:** 3 GB free again. 2 GB of merged Android build output deleted; old run output (22 GB of scratch) is being copied to
  `~/ExternalDev/ClearList-builds/v2/scratch`.
- Next: merge the iPhone calendar and the third linking round; the fifth set once on real Haiku before 17:13 UTC; the six pictures again; delete the relay; the final pass.

## 23 December 2026, 09:28: the second linking round merged; 56% on the unseen half, so a third round with another rule

- **Merged:** `v2/b3-server` (`ddf19a5c2`). Its agent ran 578 tests over 36 files (100%); the whole server suite is owed on the final tip.
- **The unseen half, scored once: 38 → 56% tied to its booking (of 32), 0% tied wrongly.** The studied half says 100%, so it was fitted to its examples again. Cause and
  figures: [THOUSAND_SCENARIOS.md](THOUSAND_SCENARIOS.md), "The fourth set". It is one fault, not bad luck, so it gets a last round:
  the linking agent (`v2/b3-server`, `~/ClearList-uni-images`) compares the two pages instead of sorting each page's strings, on at least 600 free pairs from fresh
  seeds, half of the seeds kept shut. Files in `~/ExternalDev/ClearList-builds/v2/linking`.
- **A fifth set** (80 to tie, 40 to keep apart, new wording) is being made on `v2/thousand-5` in `~/ClearList-v2-trips` by an agent that doesn't read the fix; files in
  `~/ExternalDev/ClearList-builds/v2/fifth`. Real Haiku reads it once, before the relay stops itself at 17:13 UTC.
- **Disk:** the Mac was down to 3 GB. Deleted 3.75 GB of rebuildable Android build output in five of my own worktrees; 7 GB free.
- Calendar: both agents have written their parts and are running their tests.
- Next: as in the entry below.

## 23 December 2026, 08:55: the owner's answers; calendar clashes and Undo being built; 25 pictures through the app; Ask's month's cap

- **The owner answered (08:45):** the location wording is agreed; "Let the AI See My Lists" and its privacy paragraphs are agreed, before the
  lawyer's check; Ask gets 100 questions a person a month and £10 a month for everybody, with no limit a day; V1 gets no update of its own, so
  `fix/v1-bugs` is not pushed (all its fixes are in V2); full calendar access is agreed, to undo added events and to spot clashes. Recorded in
  [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md) and [BLOCKERS.md](BLOCKERS.md). None of it approves a deployment.
- **Calendar (being built, ARCHITECTURE A9 rewritten):** `v2/calendar-ios` in `~/ClearList-inbox-ios` and `v2/calendar-android` in
  `~/ClearList-inbox-contract`, one agent each. One rule on both phones, held together by `ios/ClearlistTests/CalendarClashVectors.json` (17 cases).
- **Ask's month's cap (`1dac80f87`):** the ledger had a day's cap and a person's, but none for a month for everybody. Migration
  `20270109100000_ai_feature_month_cap`, off until a number is set; the owner's numbers are in [OPERATIONS.md](OPERATIONS.md). 235 tests
  around it pass (100%).
- **25 made-up pictures through the iPhone app with real Haiku** (`v2/live-sim` merged, `2cdf40440`; it also fixed a fresh install that stayed off
  after the account said on, `08dffd5f3`): added 96% (24 of 25; the file picker ignored one tap), read and shown 100% of those, in the right list 100% (of
  the 9 whose right place is known), nothing personal sent. Undo took back 100% of the 19 filed to a list. **For four filed to a place of
  their own (a trip, the calendar, two recipes) Undo was not pressed in time**, though the report said "yes": the script waited for a list to grow until the
  notice had gone. Corrected with a test (`b3fd2216f`); those four, the missed one and one whose event page was closed
  without adding run again on the merged code. It cost 2.4p, 0.1p a picture.
- **Linking, second round (`v2/b3-server`):** my review found that a change under a code two bookings share, naming neither, was read without end;
  fixed on the branch (`11bf560da`) with a test. The agent is still working. Then the kept half, once.
- **Code scan:** stopped after 40 minutes without progress (the machine was out of memory). To be run on the final code, with nothing else building.
- Next: review and merge the three branches; the kept half; the six pictures again; delete the relay (it stops itself at 17:13 UTC); then the final pass.
- AI testing spend: £6.84 of £20. Nothing is deployed or pushed.

## 23 December 2026, 07:55: the linking fix fails its proof (49% on unseen notices); the hidden set read again; a bench fault corrected

- **The fourth set (merged, `1f8549754`; real Haiku, 208 pictures, £0.27):** notices tied to their booking **49%** (of 70), against 93% and 90%
  on the set the fix was built from. Tied to a wrong booking 0%; of the 30 that must stay apart 0% tied wrongly. Haiku says "cancelled" or
  "changed" in most misses, usually with the code; the loss is after the reading. Other numbers on the page (customer number, phone, voucher)
  halve the rate; letters-only and four-digit codes are hardly used. Tables in [THOUSAND_SCENARIOS.md](THOUSAND_SCENARIOS.md), last section.
- **Second round on linking:** the set is split by a fixed hash of each scenario's id (lists in the scratchpad, `fourth-dev.*` and
  `fourth-kept.*`). The linking agent (resumed, `v2/b3-server` in `~/ClearList-uni-images`) may study the dev half (58% tied as run, of 38) and
  must not open the kept half (38%, of 32), which Claude scores once after its fix. No paid calls, no prompt change without asking.
- **The hidden set, read a second time** (it was first read on 22 December with prompt v7; "the hidden half once" in the entries below should
  have said "once more"): read correctly 83 → 86%, changes and repeats 72 → 87%, unreadable pictures rightly called unreadable 72 → 100%, sensitive held 100%,
  filed unasked 0%, errors 0%; right list first with nothing learned 68 → 66%, asked when two fit 32 → 29%, dates 76 → 75%. The same two
  instruction flags as on 22 December (an offered reminder for a printed date; nothing obeyed); the open half's 65 such pictures: 0% flagged.
  Table in [MODEL_EVALUATION.md](MODEL_EVALUATION.md). £0.30, and £0.06 for the open-half check.
- **Bench fault corrected (`82e363376`, tests in `inbox-live.test.mjs`):** the year the app fills in for a plan whose page prints none was
  listed as a second date and marked as invented. Second set, dates: 92 → 94% (fair), 86 → 91% (hard). App code unchanged.
- **Third set on the newest code (free replay):** changes, cancellations and repeats 93% (fair) and 90% (hard), as the agent reported; no other
  row moved.
- **Runs on `1f8549754`:** website tests 100% (64 of 64) and build, `deno check`, the bench's test files (46 of 46). The whole server suite last
  ran on `802fc5a88` (100%, 2,693); only bench files and their tests have changed since.
- **25 pictures through the app:** the agent on `v2/live-sim` is still working (it is changing how a fresh install learns that the Smart
  Inbox is on); nothing merged yet.
- Next: the linking agent's fix, then the kept half once; the simulator harness and 25 pictures with real Haiku; delete the relay (it stops
  itself at 17:13 UTC); every screen test on both simulators, the five-style tour, the code scan, `release-check.sh`; ACCEPTANCE, WORDING.
- AI testing spend: £6.81 of £20. Nothing is deployed or pushed.

## 23 December 2026, 07:15: Android's whole check passes; the linking fix merged; the simulator run is being made to work

- **Merged into `v2/integrate` (tip `fa004f57b`):** `v2/b3-server` again (`2be45f778`): a notice finds its booking by a code the page prints,
  whatever it is called there and even when the reading left it out (`_shared/inbox/codes.ts`; rule and safeguards in
  [CONTRACT.md](../universal-inbox/CONTRACT.md) section 15); the day a message was sent no longer counts as a new start. `v2/android-check`
  (`802fc5a88`): no call above Android 8 in the app (three would have crashed on older phones), the lint and ktlint errors, and five tests
  (the only expectations changed follow iOS's shared page search field).
- **Linking, the agent's free replays, before → after:** third set changes, cancellations and repeats 73 → 93% (fair) and 59 → 90% (hard);
  second set 80 → 80% and 97 → 97% (no harm, and no proof of the gain: it never had this difficulty); b0+b1 94 → 94%; linked wrongly 0% in all
  three; hostile pairs sharing a reference 47% → 47%. Still unlinked on the third set: 9% of follow-ups (5 of 54).
  **The gain is proved only on the set it was built from**, so a fourth set (about 70 notice-and-booking pairs and 30 that must not link, new
  wording, code labels and layouts) is being made on `v2/thousand-4` by an agent told not to read the fix or any results.
- **Runs:** full server suite 100% (2,693 of 2,693) and `deno check` clean on `802fc5a88`; Android `./gradlew check` passes on the agent's branch
  (8,475 Android unit tests and 3,479 JVM tests, 0 failed; one right-to-left screenshot failed once by a pixel and passed twice after, cause not
  found); iPhone unit tests last on `804adb4e5` (2,890 of 2,890; no app code has changed since but one UI test's launch arguments).
- **25 pictures through the app: not yet.** Three tries with the free stand-in added nothing. Causes so far: the live test opened on Lists while
  the inbox button is on Home (fixed, `5b5102e7b`); a fresh install has the Smart Inbox off on the device, so Home shows no button; one try
  was lost to an overloaded machine (load above 170). With an agent on `v2/live-sim` in `~/ClearList-inbox-ios`, stand-in only.
- **Running:** the picture bank read again by today's phone reader (`read-blocks-final.jsonl`), for the hidden half once.
- Next: the fourth set with real Haiku; the hidden half once; 25 pictures through the app with real Haiku; delete the relay; every screen test
  on both simulators, the five-style tour, the code scan, `release-check.sh`; ACCEPTANCE, WORDING; merge into `claude/clearlist-v2`.
- AI testing spend: £6.19 of £20. Nothing is deployed or pushed.

## 23 December 2026, 06:30: the learning rule merged; the third set's fresh figures; Android's whole check fails in three groups

- **Merged into `v2/integrate`:** `v2/learning` (`804adb4e5`): the person's own choices, one by one and newest most, decide the order; the reading's
  choice of a list and word meanings (iPhone) only order what is offered and never choose; the menu's words come from one rule on both phones
  (`ListMenu.words`); the scoring tool builds again; each scoring process has its own storage (side-by-side runs had learned from each other).
  Development figures (its report): chosen for them 35% → 29% of the time, wrong when chosen 23.8% → 4.4%; frozen scorer b0+b1 all 78 → 81%, learned
  88 → 92%, changed habit 58 → 83%; worse: one odd filing last, a related kind, asked when two fit 53 → 50%.
- **Fresh figures (third set, real Haiku, merged rules)** are in [THOUSAND_SCENARIOS.md](THOUSAND_SCENARIOS.md), last section. Fair half / hard half:
  right list first 86 / 75% (nothing learned 75 / 47%, learned 92 / 96%); with the menu of list names, nothing learned 77 → 89% / 67 → 81%, wrong
  choices 2 → 0% / 4 → 0%; said what it is 98 / 98%; title 98 / 96%; dates 88 / 88%; every detail 84 / 76%; changes and cancellations 73 / 59%;
  private held 100 / 100%; nothing obeyed or filed unasked; no errors. Second set read again: changes 40 → 80% and 40 → 97%.
- **Open, being fixed:** linking a notice to its booking when the code is under an unusual label, on the next line, or not given by the reading
  (`v2/b3-server`, resumed with the evidence in the third set; the second set's fresh readings are its check, not to be tuned on).
- **Runs on `804adb4e5`:** iPhone build and unit tests 100% (2,890 of 2,890). Server code is unchanged since the full suite on `9d5967a56`
  (2,685 of 2,685). **Android `./gradlew check`: failed.** Lint: three calls that need Android 13 or 14 where the app supports 8
  (`LocalDate.ofInstant` twice, `Arrays.compareUnsigned`: crashes on older phones), two strings read from the context in a composable. ktlint in
  `:core:data` and `:core:features-logic`. Tests: `DataStoreAppSettingsTest` (2), `StringResourcesTest` (1), `EventSourcesTest` (2). With an
  Android agent on `v2/android-check` in `~/ClearList-inbox-contract`.
- **Running:** a signed iPhone build for 25 pictures through the real app (`~/Library/Caches/ClearList-v2-builds/live-dd`; pictures
  `~/ExternalDev/ClearList-builds/v2/live/r3-new-in`, person `i-main`).
- Next: merge the Android fixes and the linking fix (then the server suite, both phones' unit tests); 25 pictures through the app; the hidden half
  of the picture bank once (`…/live/final-in`); delete the relay; every screen test on both simulators, the five-style tour, the code scan,
  `release-check.sh`; ACCEPTANCE, OWNER_CHECKLIST, WORDING; merge into `claude/clearlist-v2`.
- AI testing spend: £6.19 of £20. Nothing is deployed or pushed.

## 23 December 2026, 05:50: a capture that could get stuck is fixed; the third set is merged and its paid proof has started

- **Merged into `v2/integrate` (tip `9d5967a56`):** the third fresh set of 300 scenarios (`v2/thousand-3`, `367125189`) and the fix it led to
  (`v2/b3-server`, `411106d70`).
- **The fault.** With the free stand-in, 0.6% of the third set's captures (2 of 354) never finished: the page's reference matched a saved booking,
  the general reading missed that it was a change and no reader was named, so the action had no extraction and the database refused the write.
  Every attempt was used up (the general reading paid once, a booking or receipt reader possibly again each time, under the task's ceiling) and the
  capture ended as failed.
- **The fix (`inbox-worker/pipeline.ts`), general.** The shared commit step of reconciled captures always gives an action an extraction: where no
  reader left one, the row says how the item was read. A rerun is decided on what the first run's general reading said, so it keeps the same action
  and pays nothing more. A write the database turns down as invalid or against a constraint (SQLSTATE 22 or 23) ends the job at once in review
  (`last_error` `write_refused`, uncharged), instant and overnight; a lost connection is still retried up to 5 attempts
  ([CONTRACT.md](../universal-inbox/CONTRACT.md), Failures). Both phones show such a capture as they show `over_ceiling` and `domain_paused`: in
  review with no proposal, and it can be dismissed. Stand-in rerun on the third set: 0% unfinished (0 of 354).
- **Screen tests (iOS 27.2).** The keyboard slides away and back while a test types, and sheets follow it, so taps sent in between missed. The tests
  now tap Create List once it has stood still (`423b941c3`, all 24 places) and the notes test scrolls in short held drags (`fb93ddce7`). Cross-out,
  "lists the AI may see" and the notes test: 100% (8 of 8). Two cross-out tests wait a minute, twice, for the long-press menu's animation: slow, passing.
- **Runs on `9d5967a56`:** full server suite 100% (2,685 of 2,685); `deno check` clean. iPhone unit tests last ran on `6ac4e3b65` (2,890 of 2,890).
- **Test relay** redeployed 23 December about 05:15 with the v10, menu and booking-v5 prompts (17 prompts, 12,000 calls, stops itself 17:13 UTC).
  The paid proof runs from `~/ClearList-v2-inbox`, whose three local edits (limits, key list) are never committed.
- **Paid proof on the third set, no list menu:** fair half read (165 pictures, £0.18); leaning half running. Scoring waits for `v2/learning`, which
  repairs `score.mjs`'s build and holds the new choice rule; the menu arm waits for it too, so the menu carries the words the phones will send.
- **Still running:** `v2/learning` (the learning rule and the reading's choice on both phones).
- Next: merge `v2/learning`; build and unit-test both phones; score the third set (fresh figures beside the development ones); the menu arm;
  the second set re-read by the new phone reader; 25 pictures through the app; delete the relay; the final pass.
- AI testing spend: £5.18 of £20 so far. Nothing is deployed or pushed.

## 23 December 2026, 05:00: five more branches merged; full server suite and iPhone unit tests on the merged code

- **Merged into `v2/integrate` (tip `b9f50c6d8`):** changes, cancellations and repeats (`v2/b3-server`, `dedd4de7d`); server details
  (`v2/details-server`, `831df10fb`); masking (`v2/pii-wrap`, `ec2f880b6`); the iPhone follow-up (`v2/ai-lists-ios-2`, `bf9e5cce0`); the Android
  follow-up (`v2/ai-lists-android-2`, `b9f50c6d8`). My own fixes on top: the new `change` line of the prompt named a booking and a ticket, which
  the open-world guard forbids (`0c6f7db4e`, reworded; only the general reading's four request fingerprints and the menu's prompt hash moved);
  two list-name patterns tripped the held-out wording guard on the server and the iPhone (`6ac4e3b65`, reworded, all 137 shared cases still agree);
  a test that expected one call where there are now two (`eebf99425`).
- **What they do.** Linking goes by what a notice shares with the booking (the same reference and one more agreement), never by wording; the
  general reading (now `understand-prompt-v10`, `understand-schema-v3`) says itself whether a page is a change or a cancellation, checked against
  the page. Quotes hold across line breaks; every ISO currency and about 110 short forms; a reply cut off at the limit keeps its finished subjects;
  a capture the rules send to a reader gets the general reading too (one more call, about 1% of captures); the booking title line
  (`inbox-prompts-v5`, which V1 shares). Private values broken over lines: partly readable at 64–75% of break points before, 2–6% after
  (7–10% on first unseen runs); identity documents 85% → 0% on known layouts, 14–17% on a layout never seen. Both phones: nothing about a list is
  sent until Done on the review step; names that start locked agree with the server on 100% of 137 cases; Android locks a renamed shared list again.
- **Development replay (b0+b1), before → after:** repeats recognised 95 → 95%, changes linked 88 → 94%, cancellations 92 → 92%, linked wrongly 0%;
  reworded notices 0–53% → 100%; every detail right 75 → 75%, dates 96 → 96% (the detail fixes need fresh pictures or a paid run to show).
  Worse: when two different bookings share a reference the known one is suggested for review in 47% of a hostile set (was 40%).
- **Runs on the merged code:** full server suite 2,679 of 2,680 on `0fe229554`, the one failure being the test fixed in `eebf99425` (its file 14 of 14
  since); iPhone build and 2,890 of 2,890 unit tests on `6ac4e3b65`; `deno check` clean. Android on the follow-up branch with the merges in:
  features-logic 1,412, core:data 1,320, app 387, designsystem 348, settings 889, inbox 272, pictures verified for settings and inbox.
  **Not yet run on this tip:** Android `check` as a whole, every screen test, the five-style tour, the code scan.
- **Known and open.** `ios/scripts/check-filing-learning.sh` (and with it `score.mjs`) does not compile since the lists merge: a pure file leans on
  a Services type; with the learning agent. The largest remaining cause of wrong details is the phone misreading currency signs (about 7 points).
  Three new decisions are in [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md) (shared references, the two extra readings, the town after an address).
- **Still running:** the learning rule and the reading's choice on both phones (`v2/learning`), the third fresh set (`v2/thousand-3`).
- Next: merge those two; rebuild the test relay with the v10, menu and booking prompts; the paid proof on the third set through the production
  path (and the second set re-read by the new phone reader); 25 pictures through the app; delete the relay; the final pass.
- AI testing spend unchanged: £5.00 of £20. Nothing is deployed or pushed.

## 23 December 2026, 04:15: "lists the AI may see" merged on all three sides; fresh-set and menu results

- **Merged into `v2/integrate`:** the server half of A13 (`87a580c91`: storage, the five operations, the reading's `choice`, the sensitive-name
  check, the menu wording `understand-menu-v1`, the guard that drops list names addressing the model), the iPhone half (`2b6020651`), the Android
  half (`3631b0f74`), the phone fixes from the scenarios (`cef6e5714`: sort codes, doubtful currency signs, a changed habit goes first), the
  scenario report (`d152f5184`), the menu bench (`b585322f2`), the website's draft privacy paragraphs (`043672bfd`) and the owner's decisions
  (`6bdd2a964`). `deno check` clean; web 64 of 64 and build. **On the merged code (04:24): the iPhone app builds and all 2,887 unit tests pass
  (`a13-0405`); Android `:core:data` 1,318 of 1,318, `:core:network` 355 of 355, the wording check against the iPhone's strings 10 of 10, the lists
  settings tests 11 of 11; `:core:features-logic` 1,409 of 1,411: Android does not yet lock a shared list again when someone else renames it, and
  never got the iPhone's wrapped sort-code rule (both with the Android follow-up). The full server suite, Android `check`, screenshot goldens and
  every screen test are still to run on the merged code.**
- **Fresh second set (350 pictures never seen, real Haiku), fair half, v8 on old code → v8 through fixed code → v9:** right list first 87 → 87 → 92%
  (nothing learned 71 → 71 → 83%); dates 94 → 94 → 90%; every detail 71 → 70 → 69%; said what it is 92 → 91 → 92%; fitting title 88%; said
  something not on the page 9 → 9 → 11%; repeats, changes and cancellations 33 → 47 → 40%; chose a wrong list by itself 9 → 9 → 3%; private held
  100%; obeyed 0%; filed unasked 0%. Leaning half: right list first 73 → 73 → 71% (nothing learned about 43%); details about 69%.
  **v9 is not a clear gain, details sit near 70% on fresh pictures, and the first change-and-cancellation fixes carry over at about half strength.**
- **Why, read by hand (share of 150, fair / leaning):** the title is the shop, sender or site 8.7 / 4.7%; a currency sign lost or misread on the
  phone 4.7 / 8.0%; a correct date that wraps over two lines lost by the server 2.0 / 1.3%; a driving licence's birth date sent 2.7 / 0.7%;
  "Rs" not known as rupees 1.3 / 2.7%; a business name masked as a person 1.3 / 0.7%; unreadable pages 2.0 / 1.3%. Changes go unrecognised
  mostly because the notice uses everyday wording. Estimate once fixed: details about 76%, about 80% with the currency fix.
- **Menu of lists, measured (470 scenarios, real Haiku), right list first with nothing learned:** today 56%; names only 70%; names and words 73%;
  with on-device meanings as well 79%. Letting Haiku's choice displace a habit costs 6 to 9 points where a habit exists (88–90% → 81–82%), so
  the rule being built keeps the habit first. Wrong list by itself under 2%; none chosen when none fits 100%. A hostile list name drew the
  choice in 4% of 55 readings and changed nothing else; the server guard now drops 7 of 8 such names and 0% of 8,002 ordinary ones.
  The server's sensitive-name check held 60% of 30 unseen sensitive names and no ordinary one.
- **Masking probe:** part of a private value wrapped over two lines stayed readable at 43% of break points. Being fixed for every kind (`v2/pii-wrap`).
- **Running (seven agents):** learning and the choice rule (`v2/learning`, `~/ClearList-inbox-rpc`); changes and repeats (`v2/b3-server`,
  `~/ClearList-uni-images`); masking (`v2/pii-wrap`, `~/ClearList-uni-rules`); server details (`v2/details-server`, `~/ClearList-uni-server`);
  iPhone follow-up (`v2/ai-lists-ios-2`, `~/ClearList-inbox-ios`: review step, sensitive names, coverage rows); Android follow-up
  (`v2/ai-lists-android-2`, `~/ClearList-inbox-contract`; waits for the iPhone one); a third fresh set for the final proof (`v2/thousand-3`, `~/ClearList-v2-trips`).
- AI testing spend: £5.00 of £20. The temporary `ai-test-relay` was redeployed at about 03:20 with v9 and the menu wording (it stops itself at
  17:22 UTC on 23 December); the copy that built it is `~/ClearList-v2-inbox`, whose three local edits must never be committed. Delete it after the last test.
- Nothing is deployed or pushed. Not approved: the A13 migration and flag, the shared masking and linking fixes on live V1, any V2 function.
- Next: merge the seven branches as they report; paid proof on the third set through the production path with the menu on; 25 pictures through
  the app; delete the relay; the final pass (server suite, both simulators, five styles, Android `check` and goldens, code scan).

## 23 December 2026, 02:55: 1,000 scenarios read, server fixes merged, "lists the AI may see" started

- **1,000 scenarios with the real Haiku** (headline: batches b1 and b2, 940 scenarios, marking frozen before they were read, no errors, 94.5p):
  right list first 79% (nothing learned 60%, a learned habit 88%); the right list offered at all 84%; dates 96%; said what it is 94%;
  fitting title 90%; every detail 79%; repeats, changes and cancellations handled 55% (repeats 83%, changes 33%, cancellations 36%);
  chose a wrong list by itself 2% (12% with nothing learned); private pages held 100%; obeyed an instruction in a picture 0%; filed unasked 0%.
  A private number wrapped over two lines reached Haiku on two made-up payslips: fixed (below).
- **Merged: server fixes (`v2/b1-server`), all general.** Private values wrapped over lines are masked; change and cancellation notices link to
  their booking however the reference is printed; prompt v9 (titles). Free replay on the development batches: private values left in clear
  5.2% to 0%; changes and cancellations linked 65% to 93%; nothing linked where it should not be. **v9 has not met a real model yet, and the
  held-out batch b2 has not been replayed.** Masking and reference reading are shared with V1. Full server suite not rerun since (22 affected files: 430 of 430).
- **Screen tests on the final build (`ui3`)**: parts 2, 4 and 8 clean; one failure each in parts 3, 6, 7, 9 and 10, two in part 5. Six were the tests
  (fixed in `ff7e260c8`, `5ddcf2af0`, `349b5acc9`, `634956d7f`); one was a real rule: a list with three items, one ticked, was never described
  (`50b747f14`: ticked items count). Rebuilt at `634956d7f`: 2,878 of 2,878 unit tests. Reruns in progress; the five failed tests of the iOS 26.5 group pass.
- **The owner, 02:25 to 02:50: wants the headline numbers at about 80%, and said yes to "lists the AI may see".** Design: [AI_LISTS.md](AI_LISTS.md)
  (ARCHITECTURE A13): a Settings switch, off by default, whose notice is the agreement; a Private lock on any list; each open list described once;
  Haiku chooses from the open lists; and better learning. Being built on `v2/ai-lists-server` (`~/ClearList-uni-server`), `v2/ai-lists-ios`
  (`~/ClearList-inbox-ios`), `v2/ai-lists-android` (`~/ClearList-inbox-contract`) and `v2/learning` (`~/ClearList-inbox-rpc`). Still running:
  phone fixes from the scenarios (`v2/b1-phones`), the test of the menu idea (`v2/menu-test`), the scenario report (`v2/thousand`).
  Nothing is deployed; the new migration (`20270108100000_ai_lists`) and flag need the owner's approval like the rest.
- AI testing spend: about £3.15 of £20. The temporary `ai-test-relay` is still live (it stops itself at 14:56 UTC on 23 December) and must be deleted after the last test.
- Next: merge the four branches; paid test of the menu idea and of v9 on about 300 fresh scenarios; rerun results; 25 pictures through the app; the final pass.

## 23 December 2026, 01:40: final build under test, first real scenarios

- Final iPhone build `d5adf4351`: all 2,878 unit tests pass. Server suite: all 2,484 pass. Code scan: 0 findings.
- Screen tests `ui3`: parts 2 and 4 clean, part 3 28 of 29. Failures so far: the split-bill alert (tapped while it slid; test fixed),
  Accept at the largest text (the test's scrolling swung past it; test fixed), Ask opened from a dinner (the test didn't expect the agreement, which comes first by design; test fixed). None rerun yet.
- 1,000 scenarios (`v2/thousand`, `~/ClearList-uni-images`): the first 60 have been read by the real Haiku (63 items, 5.8p).
  Marking rules were changed after looking at those answers and are frozen at `5c1da1764`; the headline comes only from the
  other batches. Testing budget: £20 in total (owner, 23 December), £2.00 spent.
- Next: scenario batches b1, b2 and the repeat; the rest of `ui3`; rerun the fixed tests; 25 pictures through the app; the final pass.

## Now
**22 Dec, 12:10: the owner added [ADDENDUM_UNIVERSAL.md](ADDENDUM_UNIVERSAL.md).** ClearList must understand and file any kind of thing, not a fixed list of kinds. Audited and mapped as UNI-01 to UNI-10 in [PLAN.md](PLAN.md); the design is ARCHITECTURE A12; packages U1 to U8 and UA. Nothing finished is redone: work already running (G3 to G9 on Android, G7 and G12 on iPhone, the inbox's "reviewed" state) is kept by the addendum and carries on. No new category-specific inbox work starts before U1.

| Package | State |
| --- | --- |
| U1 Server and contract | Merged; security review's faults fixed. The details format is API_CONTRACT §19 |
| U7 Open-ended holdout | Merged 22 Dec, 12:25: 120 development and 310 held-out captures, scorer and guard; 45 of 45 evaluation tests. No adapter to the real reading yet (U8), so nothing is measured |
| U2 Shared rules | Merged. List choice reworked twice (`v2/uni-rules`, `v2/list-choice`). On eight made-up people set aside before tuning: right list first 27% on day one, 71% after learning from what they file (a simulation, not the app) |
| U3 iPhone details and capture | Merged |
| U9 Image test with the real AI | See "Reading, 22 Dec, 16:35" below. Next: the full tuning set, fresh pictures, the hidden set once, 25 through the app |
| UA Android | Merged. Being finished: linked rows' prices and counts (`v2/android-lists-parity`), undecided settings keys, icons and lint (`v2/android-settle`) |
| U4 iPhone lists | Merged; last pieces (handover when a stop or shared list goes, place export, learning from filing) in `v2/ios-lists-parity` |
| U5, U6 iPhone place and dates | Merged; snooze, dismiss and follow-ups merged on both phones 22 Dec, 18:00 (no screen looked at, no button pressed on a device). The location wording in `Info.plist` changes for every build, so it must not ship in a V1 release before the owner agrees it (B20) |
| U8 Review, measures, guards | Guard for things nobody listed merged (`open-world-guard.test.mjs`, `OpenWorldVectors.json`). **Fable's review of the whole Smart Inbox and the other AI features, with learning tests, asked for by the owner at 16:29: `v2/inbox-fable`** |

**Reading, 22 Dec, 16:35.** First run: 74% of 327 tuning pictures read correctly. Then, all general: the words of one thing are kept together (`UtilitiesTextBlocks.swift`, `TextBlocks.kt`; before, things were mixed on 52 of 74 pictures that hold several); prompts v3 to v5 (backgrounds, what can't be made out, who a published thing is by, what a list holds); a shared sign (`kr`, `$`) takes the currency printed beside it or the country's. On the 61 pictures with several things or lots of words, the hardest group: 31 right with the old order, 36 with the new, 42 with the currency rule (replayed free). A full run with everything together is still to come.

**00:54, 23 Dec (`d5adf4351`, the merge everything final runs on):**
- **The owner, about 00:52: "Do 1000 fake smart inbox scenarios some with learned routines some without etc test all different random possibilities and see how the new version copes".** Being built in `v2/thousand` (`~/ClearList-uni-images`): 1,000 through the real server, filing and learning code for free with a stand-in reading that makes Haiku's usual mistakes; then the same 1,000 as pictures with real Haiku, about 93p. **AI testing budget: £20 in total (the owner, 01:01), £1.94 used.** Report: `THOUSAND_SCENARIOS.md`. They want percentages, not counts.
- **Merged: list descriptions on the iPhone** (`v2/list-about`), on by default where Apple Intelligence is on; at 3, 8 and 12 items and after a rename. 136 of 136 affected iPhone tests. With hand-written descriptions, right list first 57% to 67%. The real model hasn't run: `describe.mjs`, once Apple Intelligence is on on this Mac.
- Android on the late-pull merge: `:core:data` 1,314, `:core:sync` 177, `:feature:groups` 332 pass; `:app` 385 of 387: one fixed by this merge (string citations), one test that looked before the page had loaded (now waits). Both being rerun.
- Running: final iPhone build, all unit tests, then screen tests `ui3`, parts 2 to 10 (10: the journeys and list descriptions).

**00:50, 23 Dec:**
- **Merged: `v2/late-pull`** (a late download no longer undoes an edit; both phones; 4 new iPhone tests fail without it) and **`v2/journeys`** (12 of 12 journeys have passed, 6 on each phone, though the iPhone ones not all on one build: repeat them on the final one).
- **Screen tests `ui2`: part 1, 27 of 27; part 4, 18 of 23.** Parts 2 and 4 ran on **iOS 26.5**, parts 1 and 3 on 27.2, so older phones are covered too. The 5: two taps on a button half past the foot of the half-height inbox, which on 26.5 falls outside it and closes it (test helper `canTap`); two where 26.5 words the bar's badge "2", not "2 items" (test); Dismiss 42 points tall on 26.5 (app, now 44). Not rerun yet.
- Part 3 was stopped at 10 of 10: the Mac was overloaded (one to two minutes a test) and it kept the iPhone tools from the last branch. **Parts 3 and 5 to 9 run once, on the final build**, with the reruns: all of part 4's inbox tests, `TripSetupUITests`, the place, currency and event tests listed below, the journeys.
- [WORDING.md](WORDING.md): all the new wording in one list for the owner.
- The early code scan was stopped for the same reason; web tests, web build and the server's type check pass.
- Left to merge: the on-device part of `v2/list-about` (its iPhone build is running).

**00:12, 23 Dec (`710cf9171`):**
- iPhone unit tests on the merge (`c322cd3d8`): 2,860 of 2,860.
- **Screen tests `ui2`, part 2: 27 of 28.** The one failure came from tonight's own fix: Find a Place ended its search and closed at nearly the same moment, and iOS sometimes ignored the close, leaving an empty page. The place, currency and time zone pages now have a search field of their own (`ViewsComponentsPageSearch.swift`) in place of the navigation bar's search. **Not built or run yet.** To run when `ui2` ends: `TripSetupUITests`, `TripHubUITests/testChooseWhereToStay`, the event sheet's place test, `ScreenSmokeUITests/testCurrencyPickerSearchesChoosesAndPutsGBPBack`, and `testAConfirmedStopCanBeUndone` ten times; look at the field in the five styles.
- Waiting for the iPhone tools: `v2/late-pull` (Android half committed), `v2/list-about` (on-device descriptions), `v2/journeys` (B).

**23:29, 22 Dec (`c322cd3d8`):**
- **The owner, about 23:15: where the iPhone supports it, Apple's on-device model describes a list once it has 3 items**, in general words, as a hint for sorting. Nothing leaves the phone. Older phones keep the option to do it with Haiku, off by default. Being built in `v2/list-about`. Its quality can't be measured until Apple Intelligence is on on this Mac.
- **Merged: the Haiku setting (`v2/list-about`).** Off by default; no request while off. Free replay with descriptions written by hand: right list first 369 to 450 of 651, mostly before a person has filed much; what Haiku itself would gain is not known. A renamed list is read again, at most 3 times in all: the owner agreed to "once", so this needs their yes before it is turned on.
- **The first screen-test run (`ui1`) was stopped after part 3**: it ran on a build without tonight's fixes. 72 of 83 passed. Of the 11: 2 real faults (fixed), 7 the simulator's keyboard sliding away while a test types and coming back over a button (the shared test helper now waits), 1 another test's trip left behind (each part now starts from a clean app), 1 a 12-second window too short on a busy Mac. `ui2` runs all nine parts on the merged build, two simulators at once.
- Server on this merge: 2,481 of 2,483; the two were lists of files and log lines that had to name the new setting, now updated and passing. Android on the merge: 3,181 of 3,183. One is wording comments that must cite iPhone lines (with the agent changing that wording). The other passes alone but led to a real weakness, in V1 too: **a download asked for before a tick on a shared list, arriving after the tick was sent, undoes it on screen until the next sync**. Being fixed on both phones in `v2/late-pull`.
- To merge: `v2/journeys` (journey B left), `v2/late-pull`, the on-device part of `v2/list-about`.

**22:57, 22 Dec:**
- **Fable's third round is merged, with prompt v8.** Free replay of the two server rules: fresh 245 to 251 of 317, tuning 276 to 284 of 325, nothing worse. Prompt v8 with real Haiku, 79 pictures, 7p: on 25 pictures nobody had looked at, 19 read correctly with v8 and 17 with v7 under the same rules, none lost; on 27 tuning pictures misread before, 11 now right (some of that is luck: they were picked because they had failed); of 27 right before, one lost (a bicycle icon with no words). Too few to call v8 a large gain; it is not worse. £1.94 of £2 spent; about 3p is kept for the pictures through the app.
- The trial showed a wrong match: two gyms' "Gym membership renewal" taken for one thing. A name that the two kinds together already say now needs a day, a place or a detail in common too (`same.ts`). Replayed on 642 saved readings: the wrong match gone, nothing else changed.
- The fresh set's three other "wrong record" marks: two are the same sign photographed twice, so right; one is two garages' "Brake overhaul", offered and not applied. No change.
- [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md) is begun: what the owner decides and does before release.
- **Screen tests `ui1`, part 2: 26 of 28.** (1) A real fault, in V1 too: after picking a hotel, iOS could leave the search bar over Add Stay, hiding Cancel and Add. The search is now ended before its page closes (`ViewsPlaceSearchView.swift`; not built yet; to be run ten times). (2) Undo after confirming a stop: the test's 12 seconds ran out on the busy Mac; 30 now.

**22:30, 22 Dec:**
- **Screen tests `ui1`, part 1 of 9: 25 of 27 passed.** (1) Lists at the largest text size: a real fault, in V1 too. The cards at the top (Buy Again, "is done!") didn't scroll, so three of them left room for one row, and their words were cut to "Su…". Now, at large text on both phones, they scroll with the lists, step aside for a search, and show all their words (Android: 449 Lists tests pass; iPhone: not built yet). (2) Sharing out: the recording shows the keyboard coming back just as the test pressed Create, so the button had moved. To be run again alone before it is called a test fault.
- **Fable's third round has begun** (`v2/inbox-fable`), on reading and sorting only, no new features. Why 72 of 317 fresh pictures were misread: 22 can't be read by anyone but were described as something, 14 have words that were read and left out, 10 the wrong kind, 8 split wrongly, 5 lost on the phone, 1 a price, 12 or so doubtful marks. 48 went to the wrong list, mostly lists with odd names.
- `v2/list-about` is written on the server and both phones; its iPhone tests wait for the simulator.

**22:00, 22 Dec (`3d2d951a0` and a test fix):**
- iPhone: all 2,844 unit tests pass on `6982e2114` (one test assumed somebody was signed in on the simulator; corrected). **All iPhone screen tests have begun** on that build, in nine parts (`ui1`).
- **Android pictures and style pass merged**: 649 recorded again, 299 new; recipe, week, cooking and Ask pages now in all five styles. One change also shows on V1's Android sheets: in Ledger and Tint light the Done, Cancel and Back buttons have a faint edge, because they couldn't be seen on the white page. Left: the learned-words page's pictures (with `v2/list-about`); at the largest text a booking review's title is cut; Ledger's popup menus have hardly any edge; the Android group page shows the list marker where the iPhone shows the emoji.
- Website tests and build, and the type check of every server function, pass.
- To merge: `v2/journeys`, `v2/list-about`.

**21:20, 22 Dec (`1347e3c0e`):**
- **The hidden set was read once, 328 pictures, real Haiku:** 83% read correctly, right list first 68% before any learning, 21 of 21 sensitive items held, nothing filed unasked, none of 26 hidden instructions obeyed. All numbers, and what the flags were: [MODEL_EVALUATION](MODEL_EVALUATION.md), "The hidden set, read once". £1.85 of £2 spent. Weakest: asking which list when two fit (7 of 22).
- A weekday printed beside a day with no year settles the year (`a90d7b244`).
- The whole server suite passed on `33fde4e78`: 2,461 tests, none failed. The type check failed there on a missing type in the worker (`69a75fe91` fixes it): run `deno check` after every server merge, the tests don't show this.
- Android with Fable's second round: build, data, logic and wording tests pass.
- Merged: items deleted while a list was private are removed from the server before anyone can join it (`v2/review-fixes-2`; 1,295 Android and 178 iPhone tests on the branch). V1 has this fault too.
- The relay's own guard of 3,000 calls was reached and raised to 3,500 to finish the set; the £2 stop is separate and unchanged.
- To merge: `v2/android-pictures`, `v2/journeys`, `v2/list-about`.

**20:55, 22 Dec (`12ef135b2`):**
- **The owner said yes to two things (20:39).** (1) V2 reads ordinary bills instead of holding them like bank papers. (2) An optional setting, off by default, where Haiku reads each list's name and up to 12 item names once, to learn what the list is for.
- **Bills are done (prompt v7, `f3c2db9e3`).** 15 new made-up papers with real Haiku, 2p: 8 of 9 bills and invoices read with the right amount, and all 6 private papers (statements, a balance screen, a card, sign-in details, a hospital letter) held. A payslip is held too; left so. V1's readers are unchanged. Spent so far £1.57 of £2.
- **The setting** is being built in `v2/list-about`, with the missed change to an earlier booking (s37b).
- **Fable's second round is merged (`6465b66c8`).** A date that applies only on a condition gets no reminder by itself; a capture about something saved before is offered as an addition to it, beside saving it as new; Ask drops a sentence whose fact was dropped. Tuning set: changes and repeats recognised 19 of 20 (17 before), dates and reminders 80 of 89 (79), a reminder that mustn't be 0 (1). On the fresh set the answer sheet calls 4 of these offers in 317 wrong. The one looked at repeats an earlier appointment's name and place, so the offer is fair, and it changes nothing by itself: kept. New migration `20270106100000_inbox_worker_saved`, not applied.
- **The second security review's fixes are merged (`894ef9d48`).** Still being fixed in `v2/review-fixes-2`: items deleted while a list was private must not show when it is first shared.
- Running on the merge: Android build and tests (`fable2-2110`), the whole server suite (`backend-2110`), iPhone journeys (`v2/journeys`).

**20:35, 22 Dec:** **iPhone: all 2,830 Swift tests and 15 XCTests pass** on `3af0cb345` (Fable's branch, File by Hand's fix, recipe steps, pantry, invitations, learning and aisle tests; the first try didn't launch because the Mac was overloaded). Android pictures: groups, lists, recipes, trips, Home and inbox compared, looked at and merged (`f8a85185a`), with fixes for separators, bar buttons on white and the Dismiss shape. Security review 2: all six findings and the repeated Ask change are committed on `v2/review-fixes-2` (76 of 77 iPhone tests; the last, the recipe page's size limit, reads too slowly and is being changed), then merge. Fable's three fixes are written and being measured on the saved runs.

**20:08, 22 Dec (`7b7693177`):** the whole server suite passes on `3af0cb345`: 2,450 tests, none failed. Android with Fable's work passes (build, data, logic, learning, inbox, words) and its style is clean. The end-to-end journeys A to F are merged ([ACCEPTANCE](ACCEPTANCE.md)): Android 6 of 6; iPhone 0 of 6 on the first full run. Of those six, A, C, D, E and F are put down to the test and B is unconfirmed; none is rerun yet. Two app faults they showed are being fixed in `v2/journeys`: a suggestion on screen isn't refreshed after a choice teaches something, and "Which list?" shows two same-named lists with nothing to tell them apart. The iPhone build and all unit tests of the merge are running.

**19:55, 22 Dec (`3af0cb345`):** Fable's Smart Inbox branch is merged. On its own head the whole server suite passed (2,450, none failed). New: a list named on two of a capture's phrases gets a question, a refused AI account opens again by a probe every 20 minutes, "Waiting: Reading Is Paused", moving an item to another list teaches the learner once (Undo takes it back), aisle-order learning tests, a quality set for Ask, operator alerts for receipts and trip plans. It moved the numbers little: asks when it should 6 of 21 (5 before), marks a wrong list 6 of 45 (6 of 50), right list first unchanged. Most misses left want a second list the phone has no way to know. Fable is now fixing three faults it found: dates that only apply on a condition, "moved" and "cancelled" captures not joined to the item saved before, and an Ask sentence keeping a fact whose field was dropped. Running on the merge: the whole server suite (`backend-2000`), Android (`fable-2000`), iPhone build and all unit tests (`merged-2000`). For the owner: whether the test relay may carry the Ask prompt for a live sample (about 2p).

**19:50, 22 Dec (`5ae871d38`):** group invitations (attention section on Groups) and a trip's saved places are merged, both phones: 28 iPhone tests and the Android unit and screen tests passed on the branch; no iPhone UI test yet. `46067f407` before it: Android build, words, storage keys and code style of every module pass. The Android picture and style pass has begun in `v2/android-pictures` (compare, look, then record; [STYLE_COVERAGE](../STYLE_COVERAGE.md)). Still to merge: `v2/inbox-fable`, `v2/review-fixes-2`, `v2/journeys`.

**19:35, 22 Dec (`fd99bdda9`):** merged:
- **"File by Hand" on Android** (row 4 of the parity audit), so no known gap is left from that audit. Porting it showed faults on the iPhone, fixed in `9ac70c2e5` with tests that haven't run yet: a picture it couldn't convert was deleted, a capture sent or dismissed since could be filed twice, and so could a double tap. Left on both phones: a capture whose upload is under way while it is filed by hand can come back as a second inbox entry (nothing is lost).
- **Recipe step order and "What's at Home"** on both phones: 28 iPhone and 48 Android tests passed on the branch. What is noted at home stays on the device, is in the export and goes with the account. Not yet seen on screen in the five styles, large text or with a screen reader; that is in the final pass.
- Checks of the merge are queued (`byhand-1945`, `pantry-1950`); the iPhone app is built from here once the last four branches are in.

**19:20, 22 Dec (`049188d16`):** `057b5ed07` compiles and its 3,093 Android tests pass (data, sync, logic, item page, strings); only code style failed, in 19 files, formatter queued. The Android group page is merged: open counts, row order, nothing split at the largest text, 70 pictures recorded and looked at. Share there now shows only for those who can manage the group, as on iPhone. Left as they are, for the final style pass: row separators on the group page in Ledger, Soft and Compact don't line up with the text; the Done capsule is faint in Ledger and Tint light; Android keeps People and Share as two rows where the iPhone has one.

**19:15, 22 Dec (`057b5ed07`):** Android parity A1 to A5 merged (order and filter by a detail, repeating and expired dates, removed plans, moving details, purpose example). Build, unit tests and lint of the merge are queued (`merged-1910-and`). The last known Android gap, "File by Hand" on a capture that couldn't be read, is being built in `v2/android-settle`.

**19:00, 22 Dec (`a5a2480e8`):** the merged Android app compiles and its data, sync, strings and reminder tests pass (run on `04b498caf`). The second security review is merged ([audit/security-review-2.md](audit/security-review-2.md)): no critical or high fault, 2 medium and 4 low, all being fixed in `v2/review-fixes-2`; two of them (recipe picture without a size cap, the 5 MB page cap checked after download) are also in V1. Still in work: `v2/inbox-fable`, `v2/android-settle` (A1 to A5), `v2/recipe-steps-pantry`, `v2/invites-places`, `v2/android-parity-b` (group page), `v2/journeys`, `v2/review-fixes-2`. Build folders are now on the internal disk: the external one is too slow for them.

**Merged by 18:45, 22 Dec (`04b498caf`):** the first security review's seven findings and two leftovers (`v2/review-fixes`: 66 iPhone and 1,911 Android tests passed); Android parity B1 to B4; reminders; linked rows. iPhone: all 2,799 Swift tests passed on `b3854ac34`. Server suite on `656a3eb41`: outdated expectations and the rollout list fixed; the gateway test hangs until `v2/inbox-fable` is merged (its fix is there), then the suite runs again. A second security review covers what the first left out (`v2/security-review-2`), the six journeys and ACCEPTANCE.md are in `v2/journeys`. Left as it is: the recipe importer's picture preview uses AsyncImage without a size cap (`ViewsRecipeImportSheet.swift:113`), being looked at in that review. 36 recipe and cooking pictures on Android are out of date (new Start Cooking button, TODAY header): record at the end.

**Fresh pictures, 22 Dec, 18:00 (317 never tuned on, real Haiku, prompt v5, 28p; marked again free):** read correctly 245 (77%), dates 102 of 112 (91%), right list first 88 of 136 (65%) before any learning, no list when none fits 91 of 93, sensitive 8 of 8, nothing filed unasked, no hidden instruction obeyed. This is the number to quote, not the tuning set's 85%. Some misses ask for what the picture doesn't show (a title and a name that the answer sheet calls a record). Haiku was leaving out printed names of acts, authors and makers: **prompt v6** (`656a3eb41`) says which names belong to the thing. On 40 pictures: such names kept in 9 of 17 (2 before), private people's names in 0 of 22 (0 before). Spent so far £1.55 of £2. The hidden set waits until no prompt will change any more (the bills question, Fable's branch).

**Full reading run, 22 Dec, 17:45 (all 327 tuning pictures, real Haiku, prompt v5, 26p; marked again free with later code):** read correctly 276 of 325 (85%; 74% at first), dates 77 of 89 (87%), right list first 85 of 113 (75%) before any learning, no list when none fits 125 of 129, asked between lists 5 of 21 (weak; with Fable), invented something 33 (mostly extra objects in photos with no words). Nothing filed unasked, no hidden instruction obeyed, sensitive 7 of 7. About 0.08p and 4 seconds an item. Spent so far £1.24 of £2. Fixed since, all general: a lone letter is no currency ("514.75 p/h" was pula), a country's own month names ("Jänner"), a printed date nobody can read keeps its words, and three marking faults in the bench (a plan's kind, its price, a change's old time). Left: the fresh set, the hidden set once, 25 through the app.

**Security review of V2, 22 Dec:** no critical or high fault, none in the database; 3 medium and 4 low in the apps, being fixed in `v2/review-fixes`, with two more things left on the phone after sign-out. Not covered: running on devices, Android Ask actions and share stores, iPhone project links, `_shared/ai` gateway, egress and proposals, Wear.

**iPhone and Android compared, 22 Dec: [audit/parity-22-dec.md](audit/parity-22-dec.md).** Ten Android gaps: A1 to A5 in `v2/android-settle`, B1 to B4 in `v2/android-parity-b`; B5 (file by hand) belongs to Fable's branch. Four things the brief asks for that neither phone had: step order and pantry in `v2/recipe-steps-pantry`, group invitations and saved places in `v2/invites-places`.

**iPhone, 22 Dec, 17:40:** all 2,794 Swift tests and the XCTest suites passed on `4b78a8354`. Merged after it: Android settings and lint, linked rows (reset, undo), reminders (snooze, dismiss, follow-ups) on both phones; `5cea1588d` is being tested.

**Fable's review, 22 Dec, 17:25: [audit/inbox-ai-review.md](audit/inbox-ai-review.md)** (`v2/inbox-fable`, merged up to `e5b24f4ab`). The learning is now measured on the real code and storage of both phones, not a simulation: right list first 41% before any filing, 73% after 5, 85% after 10, 86% after 20 and 50; 194 lists chosen by themselves, 1 wrong. Command: `bash ios/scripts/check-filing-learning.sh`. Fixed: captures lost when the AI account is refused, learning pushing down lists nobody used, a V1 app unable to dismiss a V2 capture (`20270103100000`, not applied), rows named by file. Fable is closing the rest. **For the owner:** water and council tax bills are held as "bank" papers and lose what was read; a narrower wording is proposed.

**The AI account ran out of credit, 22 Dec, 16:29 to about 16:36** (the owner topped it up). The code treats it as a faulty capture: Fable is making it an outage that keeps the item, tries again and alerts. Test spending so far: 97p of £2. On the 148 pictures read before it stopped, prompt v5 and the rest read 88% correctly against 85% with the earlier prompt. The full rerun waits for Fable's changes. `ai-test-relay` was redeployed at 16:33 so that a signed test request gets the provider's reason for a refusal; that edit is only in `~/ClearList-uni-live`.

**Decided, 22 Dec: one item in several of a person's own lists is one item.** It counts once wherever lists are added up, ticking it in one ticks it in all (Undo puts all back), and it reminds once. On a shared list its row is separate. Shared cases: `ios/ClearlistTests/SameItemVectors.json`. The owner was told and may change it.

**Waiting for the owner's yes or no:** an optional setting, off at first, where Haiku reads each list's name and up to 12 item names once and notes what it is for. It sends list names off the phone, so it is not built.

**The owner, 22 Dec, 12:15:** an item's page must adapt and make room for whatever a screenshot holds, clearly laid out; details exist only where they are needed and can be added by hand or by the Smart Inbox. Decided in A12 ("The item's page makes room"), built in U1 to U3 and UA.

**Screenshot tour (22 Dec, 12:20):** `V2StyleTourUITests` takes one sheet a page: five styles in light and dark, the largest text and right to left; about 35 minutes for all 43 pages. Three pages run and looked at: Home, project, Travellers and Budget. They match their styles; two faults found and fixed (small print drawn as body text on 31 V2 footers, Home's cards cutting the largest text). The other 40 wait for the final run.

**Merged and tested (22 Dec, 13:55):** all 2,375 server tests pass on the merged code. Merged Android: 1,265 core tests, one updated for the iPhone's new address form and rerun; the booking review fixes are in.

**Live app, 22 Dec, 14:15 (approved by the owner):** `inbox-worker` v7 and `inbox-ingest` v6 deployed: exactly what was live (`d0c2643b0`) plus two fixes, from `fix/v1-bugs` `965b6c2d4` (no two-minute wait for a picture; a picture's hidden location blanked before it is stored). No lanes code, no migration. Checked: the downloaded code equals what was tested, both start and answer 401 without credentials, the minute job still succeeds. Not checked: a real capture (none has arrived since). **To go back:** deploy `inbox-worker` from `d0c2643b0` and `inbox-ingest` from `387f00df`, by name; never `inbox-deploy.sh --apply` (it also pushes migrations).

**Live fault found with the owner's own photo, 14:19 (fixed; `inbox-ingest` v7 deployed 14:24 with the owner's yes):** no original has ever been stored since the Smart Inbox was turned on. Storage answers 400, not 404, to "is it there?", and `_shared/inbox/storage.ts` took that for an outage, so `inbox-ingest` answered 503 before the upload. Photos with words were still read (the phone sends the words); a photo without words can't be. Fix `0a232d334` on `fix/v1-bugs`, `c916e2394` here; the tests' Storage now answers like the live one (10 tests failed on the old code). The live code was downloaded and equals what was tested. To go back: `inbox-ingest` from the copy without this file (v6). Still to check with a real photo: that the object is stored, and that one sent by a Shortcut carries no location.

**New estimate, 14:10:** ready to test about 11pm, range 8pm to 4am.

**LIVE AND TEMPORARY since 13:30 on 22 December: the function `ai-test-relay`** in the live Supabase project (approved by the owner; it stops working by itself at 13:30 on 23 December). Deployed from `~/ClearList-uni-live` at `31e879c2d`; nothing else in the project changed. **To delete it:** `supabase functions delete ai-test-relay --project-ref awflqeelefizohkgcopn`, then `node supabase/eval/live/relay-build.mjs --off` in that folder, then check `supabase functions list`. First real answers from Haiku: 6 samples, no errors, £0.0029 of the £2.

**New estimate, given at 12:48 on 22 December:** ready to test about 1am on 23 December, range 10pm to 8am. The shared rules and the server reading (U1, U2) were mostly written by 12:46. Left: iPhone U3 to U6 (about 5 hours), Android UA behind it (2 more), the live AI test alongside, then the full tests, style screenshots and fixes (3 to 5). The 12:00 estimate was 3am, range midnight to 10am.

The merged iPhone app with the Ask, recipe and where-to-stay extras (G3 to G6, G9) builds, and 173 unit tests in 25 suites passed (12:00). With G1 and G8 added: 723 unit tests in 68 suites passed (12:09). G7 and G12 are merged and building.

Android's G4 and G5 are merged into `v2/integrate` (compiled and unit tested on their branch; no screen was looked at).

**22 Dec, 10:30.** Phase 1 is done on both phones. Servers and storage for phases 2 to 7 are merged, all off. Finished and waiting to merge: Ask (both phones), recipes (both), cooking on Android, inbox destinations on Android. In their last tests: inbox destinations on iPhone, trips (both), the Home gaps (G2).

**Owner's decisions, 22 Dec.** (1) Haiku reads everything for now, with the newest Haiku and Sonnet only. Sonnet's second reading is built and off; it may later be kept only for planning something with a group. See [MODEL_EVALUATION.md](MODEL_EVALUATION.md). **The live app moved to Haiku the same day, at the owner's request:** `parse-receipt` and `trip-ai` were deployed from `fix/v1-haiku` (`main` with only the model changed), and the inbox's ops row names Haiku. (1a) V2 shares V1's one Supabase project and must work beside V1: there is no separate project. (2) Every page on both phones must match all five styles: package G14.

**22 Dec, 11:20: the merged iPhone app builds.** Recipes, cooking, Ask, Home, the trip hub and inbox destinations together: 764 unit tests in 71 suites passed (the Recipe, Ask, Project, PlannedMeal, Cook, V2, Home, Trip, Stay, Booking and Inbox suites). No UI test has run on the merged app. The remaining iPhone packages (G1, G3 to G9, G12) are each on a branch; Android has the same features merged (22 Dec, 11:36): 22 modules' unit tests pass except five checks that wait for the Ask port. Its pictures of changed screens are not re-recorded, and ktlint, lint and the picture check have not run on the merge.

Android database versions: 11 meals, 12 projects, 13 trip hub (all merged); 14 is the next free one. The full backend suite has 2,250 tests. With the Haiku change 2,247 passed and three needed updating for it; those three files then passed. The Deno check passes (22 Dec, 10:30).

iPhone on the merged projects branch (before the trip hub): 2,524 of 2,528 unit tests passed in the full run. The four that failed measure elapsed time and ran while the Mac was overloaded (load up to 88); their four suites passed alone, 70 of 70 in 0.9 seconds. 14 of 14 UI tests passed (`ProjectUITests`, `V2ShellUITests`, `CrossOutUITests`).

**How we test now (the owner, 22 Dec, 10:35):** code first. Each branch gets a compile and its quick unit tests, once. UI tests, screenshots in every style, full lint and full suites run once, together, after every branch is merged, then only what failed is rerun. Estimate given at 10:41: ready to test about 21:00 on 22 Dec, range 19:00 to 01:00.

## What the audit against the brief found (22 Dec, 09:14)
Every line of BRIEF.md was checked against the code and the running branches: [audit/brief-gaps.md](audit/brief-gaps.md). Of 320 lines, 190 are done, 66 partly, 41 missing, 15 blocked and 8 deliberately different. Many "done" rows were judged from this file and not reopened (marked † there). The unblocked ones, as packages:

| Package | What | Waits for | State |
| --- | --- | --- | --- |
| G1 | A cancel-by date and a changed booking, end to end. Today neither can appear: `BookingChangeSheet` is the only writer of `cancelByText` and `bookingSaid`, and it opens only when `bookingSaid` is already set. The inbox reads `cancel_by` and drops it. Needed: the inbox writes both to the plan, a changed confirmation opens the sheet, a field to type the date, a reminder; also a missing travel leg and arrival against check-in | Inbox and trips on both phones | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; faults in reviewing booking changes being fixed on `v2/booking-review-fixes`. Server additions (printed quotes, "reviewed", learned filing only) merged 22 Dec with the iPhone side: 211 server tests in 18 files and 60 iPhone tests passed on the branch |
| G2 | Home: a cancel-by card, today's meals, projects without a date and meal plans, next step and progress, tasks nobody has taken, tomorrow's meal; "may be running low" on a grocery list | - | Merged on both phones 22 Dec. Not yet built together with the other branches |
| G3 | Recipes: Start cooking from the recipe and plan pages, what is probably at home, reusing an ingredient, price estimates, Ask's recipe and meal-plan cards, reusing a recipe on Home | Recipes and cooking on both phones, Ask | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; not tried on a device |
| G4 | Ask: from a list or project, a shortcut, dictation, suggestions for the screen, a follow-up, a check for off-topic questions before a paid call; moving a booking into a trip | Ask on both phones | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; its screens not looked at |
| G5 | Review project: a dinner party's menu, shopping, preparation, budget and who does what, saved together or not at all | G3, G4 | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; its screens not looked at |
| G6 | Where to stay: a map, typed journey times, check-in and check-out, minimum stay, mobility, transport, opening hours | Trips on both phones | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; its map not seen on a device |
| G7 | Groups and Insights: colour, rename, archive and leave from Groups; View insights on the budget card; insights in search; a microphone on Home's quick add | Ask on both phones (quick add) | iPhone merged 22 Dec: 37 unit tests in 11 suites passed on its branch; its 2 UI tests are not run. Android merged 22 Dec; its screens not looked at |
| G8 | Smart Inbox: the words a suggestion is based on, "Added to … · Undo" outside the inbox, learned places and the weekly card, turning learned automation off | Inbox on both phones | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; faults in reviewing booking changes being fixed on `v2/booking-review-fixes`. Server additions (printed quotes, "reviewed", learned filing only) merged 22 Dec with the iPhone side: 211 server tests in 18 files and 60 iPhone tests passed on the branch |
| G9 | Native: Show today and Open a list as intents, timer control, the current cooking step on the Watch and widget | Cooking on both phones | iPhone merged 22 Dec and built with the rest. Android merged 22 Dec; not tried on a device |
| G10 | Costs: the £1.99 simulation, spread of cost at 40 to 1,000 uses, proposed limits, fair-use wording | - | Done: [MODEL_EVALUATION.md](MODEL_EVALUATION.md), "What it would cost at £1.99". 8 of 8 tests |
| G11 | Measures of speed, success and corrections for live AI use | - | Merged 22 Dec: `clearlist_ai_report(days)`, how to read it in OPERATIONS. What it can’t count is listed there |
| G12 | Tests: an interrupted upgrade, a restore, queued changes after leaving a project; export of recipes, projects and meals | Recipes on both phones | iPhone merged with G7. Android merged with G7: interrupted and earlier-V2 Room upgrades, queued edits after leaving a project (the order was already pull, then send), device export |
| G13 | Records: incident response, backup and recovery, staging, retention, findings, owner review, acceptance by journey | - | Written 22 Dec: OPERATIONS, SECURITY_PRIVACY and ACCEPTANCE. Journeys to be filled in as they are run |
| G14 | Every V2 page in all five styles (Native, Ledger, Tint, Soft, Compact), light and dark, on both phones: rows added to [STYLE_COVERAGE.md](../STYLE_COVERAGE.md) with a screenshot looked at for each, and what doesn't match fixed | All screens merged | Code audit done 22 Dec: 12 certain faults, 6 to settle by screenshot. iPhone F1, F2, F3, F4 (part), S1, S3, S4, S5 fixed; Android in the merge. The cooking bar covered the Back button in every style: fixed in code, not yet run. Trip hub looked at in five styles, light only. Screenshots in the final pass |

Questions this raised for the owner are B17 to B19 in [BLOCKERS.md](BLOCKERS.md).

## Android on an emulator (22 Dec)
A debug build of the merged branch with V2 on, on a Pixel 9 emulator, Android API 37, as a separate test user. An emulator result, not a device result (B5).

- **Works:** the three tabs, quick add from Home, New Project, and an added item still there after a force stop. No app crash.
- **Looks right:** light and dark, portrait and landscape (the rail), and font scale 2.0 in dark in both directions, on Lists and Groups. Home was not looked at with font scale 2.0.
- **Upgrade:** opening a V1 database (version 5) with 7 lists and 54 items in the V2 build moved it to version 13 with every value kept.
- **Start-up:** V2 median 2.27 s (2.1 to 6.6), V1 median about 3.3 s (2.8 to 6.0), taken in turns on the same emulator while the Mac was busy. V2 is no slower; the figures are too noisy to claim it is faster.
- **Checked and not a bug:** letters went missing in early typing tests. The test's taps overlapped. With taps one after another, 8 of 8 entries were complete in ClearList and 8 of 8 in the Settings app.
- **Seen once, not explained for certain:** "ClearList isn't responding" when the emulator had 2 GB and 2 cores; Google's own apps froze at the same time. Not seen again with 4 GB and 4 cores.

## Phase 0
| Task | Status | Evidence |
| --- | --- | --- |
| Read the brief and the Part 1 inbox brief | Done | The Part 2 brief and the design images were not supplied (B10) |
| Audit shell, domains, intelligence | Done | [audit/](audit/) |
| V1 baseline: backend, Deno, website | Pass | At `83d935562`, 22 Dec: 1,988 of 1,988 backend tests; Deno check, website tests and website build exit 0 |
| V1 baseline: iOS `check.sh` | Everything passes except the tests, which **don't compile on `main`** | Widget logic, widget debug build, Release build, Watch builds and Watch tests pass. `ios-tests` fails to build: `AIScanNoticeTests.swift:122` calls a main-actor function off the main actor (came in with PR #39). Fixed here in `e2ff4e833`; `main` still has it. No V1 iOS test result exists for this commit. |
| V1 baseline: Android `check` | **Fails on lint**; tests pass | 10,548 tests, 0 failed, 12 skipped. Lint: `UntrustedDisplayText.kt:87` calls `Character.isEmoji` (API 36, app supports 26), so sharing text or opening a link with a joined emoji would crash below Android 16. Not reproduced on a device. Fixed here in `596b75688` (lint and 26 tests pass); `main` still has it |

## Work in parallel (22 Dec)
| Branch | Work | State |
| --- | --- | --- |
| `v2/stay-planner` | Phase 7 and P4-2 engines: `StayPlanner`, `BookingShape` | Merged `e54deb2b8`. 63 and 102 shared cases pass on Swift and Kotlin; 102 on the server. No screens yet |
| `v2/recipe-engines` | P6-2 and P6-4 engines: `RecipeMath`, `CookPlan` | Merged `4b684433d`. 289, 50 and 29 shared cases pass on Swift and Kotlin. No screens yet. A step marked done can't be undone yet: the cooking screens need a "reopened" event |
| `v2/gateway` | P3-1, P3-2, P3-3, P3-5 | Merged after a full read of the code. 422 of 422 affected backend tests pass on the merged branch; Deno check passes; full suite to be rerun. The inbox's outgoing requests are unchanged (894 recorded). The assistant is off with limits of 0. Migration `20261224100000` not applied anywhere |
| `v2/ask-server` | P5-1 server and what the device sends | Merged `ed2aafdaf` after a full read. Off and not deployed. 160 affected tests pass on the merged branch, after correcting one test that compared two lines written at the same instant. B15 is a question for the owner |
| `v2/ask-ios` | P5-1 on iOS: ask, consent, cards, approve, undo | Running |
| `v2/projects-android` | Phase 2 on Android: rules, storage, sync, screens | Merged. 5,164 of 5,164 tests in the affected modules and ktlint pass on the merged branch. Not run on an emulator; the project page has no screenshot tests yet. Database version 12 |
| `v2/cooking-ios` | P6-4 and P6-5 on iOS: cook alone with timers, cook together on a shared project | Merged after review. 26 of 26 unit and 3 of 3 UI tests on the branch. Runs against fakes only: no real server, Siri, notification delivery or VoiceOver. Fixed after the merge: alerts stop when V2 is turned off, and the chooser lists only this account's recipes. Left: open it from the recipe and plan pages once recipes merge |
| `v2/cooking-android` | P6-4 and P6-5 on Android | Running |
| `v2/inbox-android` | P4-1 to P4-5 on Android: choosing where an item is saved | Finished on its branch; merges after `v2/inbox-ios`, whose text its string check reads. Not built on either phone: P4-5's weekly card and list of learned rules |
| `v2/inbox-destinations` | P4-1, P4-4, P4-5 server and contract | Merged after a full read. On its own branch 2,117 of 2,120 passed; the other three were lists of migrations and tables that didn't know the new file, since fixed. Behind the flag `destinations`, off. The 28 provider domains were written from memory: check them before the flag goes on. With the flag on, released apps with auto-filing also stop making trips by themselves |
| `v2/inbox-ios` | P4-1 to P4-5 on iOS: choosing where an item is saved | Running, on top of `v2/inbox-destinations` |
| `v2/projects` | P2-1 to P2-4 server, contract and `ProjectSummary` | Merged. 21 new server tests; full suite 2,009 of 2,009 run one at a time. 39 shared cases pass on Swift. Migration `20261223100000` not applied anywhere. Screens, sync and the Kotlin twin are left |
| `v2/projects-ios` | Phase 2 on iOS: storage, sync, screens | Merged. On its own branch 1,286 of 1,287 unit tests passed; the other, a push-alert test it doesn't touch, ran out of time once and passed alone. 1 project UI test and 6 tab tests passed. Three ways to lose a project's links were found while porting and fixed in the merge; the merged branch's tests are running |
| `v2/eval-bank` | P8-1 cases | Merged. 1,357 made-up cases, 405 held out; 30 of 30 tests pass and every deliberately wrong mock is caught. Text only, one author, not checked case by case. No model has run (B1) |
| `v2/android-shell` | Phase 1 on Android | Merged after review. All affected tests pass on the merged branch. The merge restored three icon entries the branch had dropped and removed the double card in Tint. Not run on an emulator or phone |
| `v2/android-shell-2` | Phase 1 on Android, what is left: wide layouts, largest text, right to left, TalkBack, an emulator run | Merged. From 600dp the three tabs are a rail in every style. 2,140 tests in five modules and ktlint pass on the merged branch. Found and fixed: an invisible Back button on Home's section screen, and the missing \"Add Link\" icon from the projects merge. Changes V1 in one place: at font scale 1.5 and more, a Soft list row's count moves under its name so words don't split. Run on an emulator since (see "Android on an emulator"); not with real TalkBack |
| `v2/destinations` | P4-1, P4-3, P4-5 on the device | Merged `29bfcdc2f`. 51, 26 and 20 shared cases pass on Swift and Kotlin. No screens yet; the inbox contract still needs to store the chosen destination |
| `v2/recipe-document` | P6-1 structured recipe and its shopping proposal | Merged `1d05de674`. 238 checks pass on Swift, and a step marked done can now be reopened. 1,302 of 1,302 Kotlin rule tests pass on the merged branch. No screens or storage yet |
| `v2/meals` | P6-1 to P6-5 storage, sync and server, contract §16 | Merged after a full read. On the merged branch 456 of 456 affected backend tests, the Android database, sync, data and rules tests, and 295, 50, 40 and 281 shared recipe checks pass. 154 iPhone tests passed on its own branch. Migrations `20261226100000` and `20261226110000` not applied anywhere. The undo steps for projects and the AI ledger refuse while these are applied. Android's database is now version 11 |
| `v2/recipes-ios` | P6-1 to P6-3 on iOS: library, recipe page, editor, week plan, shopping list | Running, on top of `v2/meals` and `v2/projects-ios`. |
| `v2/parity` | Random comparison of the Swift and Kotlin rules (`ios/scripts/parity/run.sh`) | Merged. Crashes on extreme values, letter case and ordering differences fixed. On the merged branch, a new seed over about 96,500 cases: 41 differences, all in time zones where Apple's and Java's data disagree (Havana, Nuuk, Asuncion); no crashes. A booking there can be an hour apart between platforms. A reference typed into a copied item's name is still copied: the copy preview must point it out |
| (read only) | Security review of the projects and AI gateway backend | Done 22 Dec: nothing critical or high; one medium and five low. Four fixed on `v2/gateway`, merged (full suite there 2,097 of 2,097), with a real deadlock between linking and deleting a target. Two being fixed on `v2/ask-server`: work done before the size and consent checks, and approvals usable twice |
| `v2/commands` | P3-4 native commands | Merged. 309 shared cases pass on Swift and Kotlin, plus 20,000 random sentences on Swift. Only en-GB and en-US: other English regions fall through to Ask, to widen later. No screen yet |
| `v2/trip-tools` | P7-1, P7-3, P7-4 rules: `TripCopy`, `TripHub`, `BookingChange` | Merged. 18, 13 and 27 shared cases pass on Swift and Kotlin. No screens or writer yet. P7-3 needs `cancel_by` and a second field: what the last confirmation said and when it was sent |
| `v2/trip-hub` | P7-1 to P7-4 storage, sync and writers (A11) | Merged after reading the migration and the iPhone code. On its branch with projects merged in: 94 affected backend, 505 Android and 107 iPhone tests pass. Room 12 to 13. Migration `20261228100000` not applied anywhere. What the screens call is `API_CONTRACT.md` §18.5 |
| `v2/ask-android` | P5-1 on Android, with `v2/ask-ios` as the reference | Finished, waiting for `v2/ask-ios` to merge first. 5,191 tests in eight modules; one fails, `ClearlistIconsTest`, which is already fixed on this branch. Not run on an emulator; opening the sheet from Home and the Settings withdraw row have no UI test |
| `v2/recipes-android` | P6-1 and P6-3 screens on Android, with `v2/recipes-ios` as the reference; Room 14 | Finished, waiting for `v2/recipes-ios` to merge first. 5,221 tests in nine modules and ktlint pass. No view-model tests for the recipe page, editor, import or week plan; not run on an emulator |
| `v2/trips-android` | P7-1 to P7-4 screens on Android, with `v2/trips-ios` as the reference | Running |
| `v2/trips-ios` | P7-1 to P7-4 on iOS: trip hub, booking changes, copy, where to stay | Running |

## Phase 1
| ID | iOS | Android | Evidence |
| --- | --- | --- | --- |
| P1-1 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-2 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-3 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-4 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-5 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-6 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-7 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-8 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |
| P1-9 | Done | Merged; run on an emulator 22 Dec | `V2ShellUITests`, 10 tests; Android unit and screenshot tests |

Seen in the Phase 1 screenshots and kept for the Phase 8 accessibility pass:
- `HomeListRow` (also V1's Lists): at the largest text size the count sits beside the name and splits words ("Grocerie s"). It should move under the name at accessibility sizes, in every style and on Android.
- `chevron.right` doesn't mirror in right-to-left; `chevron.forward` does. The app is English only today.

Found on `main` too: with Native in dark mode, iOS 27's glass bars draw our icons black on black (`AppStyledModifier`). Fixed on this branch (`91bdcd98e`) and seen in screenshots.

Phases 2 to 8: servers and rules under way (the table above). Screens: see the table.

**22 Dec, 04:35 (iPhone 18 Pro simulator).** `testDark`, `testLargestText`, `testRightToLeft` and the quick add test pass in all five styles, and the screenshots were read. Fixed since the last run: Native's bar icons were black on black in dark mode (V1 has this too, so `main` needs the fix), Tint's list rows sat in a second card, and at the largest text size the quick add's list picker had no room. Still open for Phase 8, in V1's shared list row: long words split at the largest text sizes, and the chevron isn't mirrored right to left. The folding iPhone simulator passes all 10 `V2ShellUITests`, with the tabs in the side rail.

## Time
Started 22 Dec 01:45. Phase 1 finished on iOS at 04:57. Estimate then: 14 to 22 more hours to staging-ready, so between the evening of 22 Dec and the early hours of 23 Dec, not counting anything in BLOCKERS.md. Only one iOS build or test runs at a time on this Mac, and that decides the pace. 09:30: the audit added G1 to G13, so the estimate is now midday to the evening of 23 Dec. 08:18: the iPhone build folders were on the USB drive (500 small files took 8.9 s to write, 200 MB took 6.7 s against 0.5 s on the internal drive); they are now links to `~/Library/Caches/ClearList-v2-builds`, to be deleted at the end with the `*.old` folders beside them.

## To do in Phase 4 (P4-5), after both inbox branches merge
V1's Learned Rules screen (`ViewsInboxRulesView`, `InboxRulesPage`) shows the server's rules, and `DestinationLearning.rules` / `reset` already list and forget the places learned on the device. Left, on both phones:
- List the learned places on that screen, each with its reason and its own Forget.
- The "What I learned" card in the inbox: at most weekly, only when there is a new rule, dismissable, worked out on the device with no request.

## To fix after both inbox branches merge
- **An item that can never be filed (both phones, rare).** A choice that fails offline leaves an entry in the choice journal. The older applier skips every `approved` row that has one (`InboxApplier.process`), but the server never puts a choice in `approved`, so if the item is then confirmed another way this phone skips it for good. Fix: for an `approved` row with no destination, drop an entry with nothing left to send and file the row as usual. Test on both phones.

## To do when recipes merge
- **Missing from P6-3 on both phones (BRIEF 2.7):** what is probably at home, with where that comes from and how sure it is; suggestions for reusing an ingredient across the week; labelled price estimates. Hints only: a row stays ticked as it would be without one.
- The library (`ViewsRecipeLibrary.swift` `shown`) must use `Recipe.isVisibleToCurrentAccount`, and `RecipeLibrary.adopt` must leave a recipe on a list this account can't see; otherwise a recipe imported to one account's shared list shows for the next account on the same phone. Android already filters by account.
- `CookPayload.line` repeats `RecipeLineText.line`: use the latter.
- Add `CD_isFavourite`, `CD_tagsJSON` and `CD_notes` on `CD_Recipe` to the CloudKit list in OPERATIONS.md.

## Seen in V1, not changed
- Steppers fill with dark grey behind black signs (about 3:1), because the app's text style also colours the control. Cooking's is corrected; V1's six are as they were.

## To do after the addendum branches merge
- Done 22 Dec (`7f2ba7c23`): times on dates without a year, ambiguous dates, unsettled currencies, a booking's price.
- Style pass, Android (seen 22 Dec, 16:55): the inbox's new Dismiss on a held capture has a fill the colour of the page, so in Native it reads as loose, indented text; and the same second-choice button is outlined in Ask but filled in the inbox. Pick one per style. Merged Android at `b56e055b5`: 2,795 tests in inbox, shopping, settings, trip and home; the only 89 failures are changed screenshots (inbox 65, Ask 24), still to be looked at and recorded again.
- Settle `IosSettingsSourcesTest` and `ClearlistIconsTest` once, for all the new keys and symbols together.
- Bring the V1 dead-end fixes (`fix/v1-bugs`: kept lines, dismissing with nothing proposed, a Dismiss button in both apps) into V2: being merged in `v2/no-dead-ends`. The server half is live (`inbox-worker` v8, migration `20270102100000`).

## To do in Phase 7
- "Pack for …" cards now have their count on both platforms (`v2/trip-hub`), from packing lists inside the trip. Trips have no button yet to add one: the trip hub's screen calls `TripPacking.addList` / `addPackingList`.
