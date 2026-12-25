# ClearList V2: acceptance

A line is "Passed" only with a run recorded in [PROGRESS.md](PROGRESS.md) or, for the journey tests, below. A test that exists but has no recorded run on the merged code is not a pass.

| Status | Meaning |
| --- | --- |
| Passed | The named tests cover the line and ran; where and when is given |
| Tested in part | Something is proved; what is missing is named |
| Waiting for the final run | Code and tests are merged; no recorded run on the merged code |
| Needs the owner | Only the owner can finish it (see [BLOCKERS.md](BLOCKERS.md)) |

The recorded runs used below (24 to 25 December 2026, branch `v2-dev`), unless a line says otherwise:

- **Server:** all 2,741 server tests passed, and every function type-checks.
- **iPhone unit tests:** all 2,965 passed on iOS 26.5 and on iOS 27.2 (simulators).
- **iPhone screen tests:** run on both versions. Those that failed in that pass were fixed and rerun, and after the last fix (lists opened by a link) those that open a list or go Back; four for wide and folding screens skip on the two phones used.
- **Android:** the whole `./gradlew check`, 12,173 tests, 0 failed, 34 skipped, screenshots compared with the recorded pictures (Robolectric, no device).
- **The rest of `scripts/release-check.sh`, part by part:** the website's tests and build, the iPhone's rules on macOS, the Release build for a phone, the widgets, the Watch app, its 93 tests and its standalone build, the two phones'
  rules compared on random questions, and CodeQL (0 findings). Not run as one command, which would repeat the hours of screen tests above.

## Definition of done (BRIEF §13)

| Line | Status | Evidence and what is missing |
| --- | --- | --- |
| V1 build and features preserved; full regression run | Passed | V1 baseline at `83d935562` (PROGRESS, Phase 0); every part of `scripts/release-check.sh` ran (above). Not run: the V1 app itself against V2's server |
| Home, Lists, Folders; Insights; start preference; works with Smart Features off | Passed | Both iPhone versions: `V2ShellUITests` (10), journey A, `FoldersUITests.testTheTabsAreTheSameWithSmartFeaturesOff`. Android `V2ShellFlowTest`, journey A. Simulators and Robolectric only |
| Empty, loading, offline, permission and failed states; accessibility; screenshots | Tested in part | `V2ShellUITests` `testDark`, `testLargestText`, `testRightToLeft`, `testAccessibilityAudit` on both versions; `V2StyleTourUITests` (iOS 26.5); Android screenshots. Missing: every tour picture looked at, and two known large-text and right-to-left faults noted in PROGRESS (22 Dec, 04:35) |
| Folder and project permissions, revocation, concurrent edits, migration | Tested in part | Server `groups-rls`, `projects-links`, `projects-lifecycle`, `v2-rollback`. iPhone `UpgradeSafetyTests`; Android `UpgradeSafetyTest`, `MigrationChainTest`. Missing: a real second person |
| AI boundary: routing, schemas, minimisation, approval; requests intercepted in tests | Passed, mock providers only | `ai-gateway`, `ai-egress`, `assistant*` (server). Says nothing about a live model |
| Quotas, reservations, limits, breaker, measured cost | Tested in part | `ai-ledger` (server). Measured on the live model: reading a picture (PROGRESS, 22 Dec 17:45: about 0.08p) and an Ask question (23 Dec 17:44: about 0.04p). The other features' costs are calculated |
| Capture, matching, review, undo, rules, digest; device check | Needs the owner | Server and iPhone tests are in the runs above; device check is B5 |
| Assistant | Tested in part | Server `assistant*`; iPhone `AskUITests` on both versions; journey E below. The real Haiku answered 95% rightly on made-up lists, outside the apps (PROGRESS, 23 Dec 17:44). A live answer in the app and Siri on a device are not shown (B5) |
| Recipes, meal plan, scaled shopping, cooking | Tested in part | Server `recipes-meals`, `cooking`; iPhone `Recipe*`, `Cook*` suites, `RecipeUITests`, `CookingUITests`; Android recipe and cooking tests. Missing: three phones cooking together |
| Itinerary and where to stay | Tested in part | iPhone `StayVectorsTests`, `TripHubSyncTests`, `TripHubWriterTests` (in `TripHubStorageTests.swift`), `TripHubUITests`; Android `TripHubScreenTest`. Made-up prices only: live hotel prices are B7 |
| Model holdout and automation validation | Tested in part; needs the owner for silent filing | Real Haiku on made-up pictures nobody had tuned on: the hidden set 86% read correctly (of 327); a fresh set of everyday ones 93% in the right list first, 98% said what it is, 88% dates, 84% every detail; nothing filed unasked. 25 pictures through the iPhone app. All in [MODEL_EVALUATION.md](MODEL_EVALUATION.md). Silent filing needs about 300 independent live results (B22) |
| Privacy, threat model, adversarial tests, independent review | Tested in part | Threat model in SECURITY_PRIVACY.md; V2 security review of 22 December (no critical or high; fixes in `v2/review-fixes`). Not reviewed: running on devices, Android Ask actions and share stores, iPhone project links, parts of `_shared/ai`. Legal review is B9 |
| Owner's review and explicit production approval | Needs the owner | B2 |
| No advertised feature that doesn't work | Passed | Checked per phase, and every part of `scripts/release-check.sh` ran (above). The journeys below list what can't be reached |

## Journeys (BRIEF §11)

One test per journey and phone, through the real screens, with made-up data and canned replies (no network, no model):
`ios/ClearlistUITests/JourneyUITests.swift` (`testJourneyAListsFirst` … `testJourneyFAbuse`) and
`android/app/src/test/kotlin/com/mwbm/clearlist/JourneyFlowTest.kt` (`journey A, lists first` … `journey F, abuse`; Robolectric, no device).

All twelve ran on the same code in the runs above, the iPhone six on both iOS versions.

Faults the journeys found, fixed in `v2/journeys`: an open inbox did not work its suggestion or "What I learned" card out again after a choice; two lists of one name got identical "Which list?" buttons; the "Added to …" notice could time out behind the calendar's editor; the iPhone card's identifier replaced its buttons' own.

| Journey | iPhone | Android | Not shown by the test |
| --- | --- | --- | --- |
| A. Lists first | Passed (25 Dec, simulators) | Passed (Robolectric) | An upgrade over V1's data (`UpgradeSafetyTests`, `UpgradeSafetyTest`), scanning, a second person |
| B. Travel through capture | Passed (25 Dec, simulators) | Tested in part: passed; where-to-stay is offered, not opened | Reading a real file with a model, live prices (B7). Android does not open where-to-stay: its native map can't load on the JVM (`TripHubScreenTest` compares and adds) |
| C. Dinner party | Tested in part: passed; see the finding | Tested in part: passed; see the finding | **Finding:** no on-device step turns one dinner request into a draft plan; it goes to the model, so the test stops at consent and builds the project by hand. A real timer notification; three phones cooking together; allergies per person (B17) |
| D. Learning | Passed (25 Dec, simulators) | Passed (Robolectric) | A rule not firing for a revoked folder or hostile document (server `inbox-rules-policy`, `inbox-destinations`) |
| E. Ask and Siri | Passed (25 Dec, simulators) | Passed (Robolectric) | Siri and a refused microphone (B5); a live answer in the app itself |
| F. Abuse | Passed (25 Dec, simulators) | Passed (Robolectric) | Removed members, queued changes, repeated requests, account deletion (server `inbox-*`, `projects-links`, `ai-ledger`, `account-deletion`); sharing from another app |

## The addendum's release checks (UNI-09)

"Passed" here means the named tests ran on both phones or on the server, with made-up material.

| Check | Status | Evidence and what is missing |
| --- | --- | --- |
| A kind of thing nobody planned for is saved and shown with typed details, with no code, prompt or schema change | Tested in part | Server `inbox-understand` "a kind of thing nobody listed…", guard `open-world-guard`; iPhone `OpenWorldTests.thingsNobodyListedAreShownAsSaidAndCanBeChanged`; Android `OpenWorldTest`. Missing: an end-to-end run through both apps with a holdout example |
| An unrecognisable photo is kept, labelled honestly, and nothing is invented | Tested in part | Server "nothing recognised: an honest proposal…"; `OpenWorldTests.anUnclearOneClaimsNothing…`; Android `OpenWorldSaveTest`. On live Haiku the model still invented something in 33 of 325 tuning pictures, mostly extra objects (PROGRESS, 22 Dec 17:45) |
| The same capture goes to different lists for different people, from their own choices only | Tested in part | Server `inbox-rls`, `inbox-redteam` "cross-tenant…"; iPhone `UniversalListsTests.twoFilingsBringAPlayfullyNamedListFirst…`; Android `ListPurposeVectorsTest`. No single test files one capture for two accounts and compares the lists |
| Several likely places: ask, never pick; one correction helps next time; a conflict or lost access cancels it | Tested in part | Shared cases `ListPurposeVectors.json`, `DestinationVectors.json` (Android `ListPurposeVectorsTest`, `DestinationVectorsTest`); server `inbox-rules` "conflict: …". On live Haiku "asked between lists" was right 5 of 21 (PROGRESS, 22 Dec 17:45) |
| Several subjects in one photo | Tested in part | Server "several subjects are several proposals…"; text grouping `TextBlocksVectors.json` (Android `TextBlocksVectorsTest`). No phone test of choosing one of several |
| A place is confirmed only by a sign and a location together | Tested in part | `PlaceMatchVectors.json` through iPhone `WhenWhereTests.theSharedCases` and Android `PlaceMatchVectorsTest`. Never tried with a real camera and position (B5) |
| No reminder for an issue date or a past date; passed is not attended | Passed | `ItemDatesVectors.json` ("never from a date that is issued", "issued never makes it pass") on both phones: Android `ItemDatesVectorsTest`, iPhone `check-item-facts.sh` |
| A changed or repeated booking updates one item and its reminders | Tested in part | Server `inbox-reconcile` "an amendment updates the booking without duplicating it…"; iPhone `WhenWhereTests.aChangedDateReplacesItsReminder…`, `InboxDestinationTests.aChangedConfirmationAsksAboutTheBookingAlreadyOnATrip`; Android `InboxLearnedAndFiledTest` "a changed booking is reviewed instead of confirmed"; journey B imports the same booking twice. No notification seen on a device |
| One item in several lists: no double cost or reminder, nothing private shared, safe if access is removed | Tested in part | iPhone `UniversalListsTests.oneItemInTwoListsCountsOnce…`, `aSharedListGetsOnlyTheApprovedParts`, `keptForLaterIsNeverSharedOrGrouped`, `WhenWhereTests.anItemInTwoListsRemindsOnce`; Android `SameItemVectorsTest`, `ListExtrasTest` "an item in several lists reminds once…". No screen test |
| Suggesting a list for related things, with preview and Undo | Tested in part | iPhone `UniversalListsTests.aSuggestedListTakesWhatWasLeftInItAndUndoPutsItAllBack`. No screen test on either phone |
| Screens: capture without choosing a type, waiting, done, review, unknown, one-tap change | Tested in part | `InboxDestinationUITests` (suggestion, one-tap change), `InboxUITests` (review, confirm, dismiss, Undo), `ItemDetailsUITests.testADetailIsAddedAndUndone`, both versions. No screen test of using the camera, or of the waiting or unknown states |
| Hidden instructions in a sign, poster, email or code; another person's data; location or photo data leaving; oversized input; quota bypass | Tested in part | Server `inbox-injection`, `inbox-redteam`, `ai-egress`, `ai-ledger`, `inbox-understand` "coordinates are blanked…" and "no place and no item detail is ever in a request"; iPhone `InboxImageMetadataTests`. No hidden instruction was obeyed on the live run. Missing: a QR code through the app on a device |
| V1 unchanged | Passed | Every part of `scripts/release-check.sh` ran (above) |
| The item page shows whatever details a screenshot held, neatly, in five styles; one can be added by hand or from a later capture; an item with none looks as before | Tested in part | `ItemDetailsPageTests`, `ItemDetailsUITests`; Android `ItemDetailsVectorsTest` and item page screenshots. Not recorded: the iPhone page looked at in all five styles |
| No category is hardcoded: a test that fails if one is added | Passed (server suite, 24 Dec) | `supabase/tests/open-world-guard.test.mjs`. It checks the server and both phones' general path |

## Lists the AI may see (ARCHITECTURE A13, [AI_LISTS.md](AI_LISTS.md))

Added on 23 December after the owner's yes. Merged into `v2-dev`, with the review step and the phone rule that uses the choice. Not deployed; no live model is called by these tests.

| Check | Status | Evidence and what is missing |
| --- | --- | --- |
| Off by default; nothing about a list leaves until the person has agreed and tapped Done on the review step | Passed, mock providers only | Server `ai-lists.test.mjs` "the status says what is offered, agreed to and locked…", "a withdrawn agreement sends no menu…". iPhone `ListAboutTests`, `ListAboutUITests.testTheNoticeComesFirstThenTheWordsAndPrivateListsAndItTurnsOff` (both versions). Android `ListAboutSettingsTest`. Descriptions made on a capable phone itself are on from the start and send nothing |
| A private list's name, words and items are never in a request, whatever a phone sends | Passed, mock providers only | Server "PRIVATE LISTS NEVER LEAVE…", "version 2: a private list…", "egress: a menu goes only with the one purpose that declares it…". Phones: shared cases `ListAccessVectors.json` through `ListAboutTests` and Android `ListAccessTest` |
| Shared, sensitive-looking and phone-only lists start locked; a shared list renamed by someone else locks again | Tested in part | Server "a list named after a health, identity, money or legal matter starts locked…" (cases `supabase/tests/list-matter-vectors.json`). The server check held 60% of 30 unseen sensitive names and wrongly held 0% of 60 ordinary ones: it is a default, not a safeguard, and the notice must not promise it. The relock on rename is the server's since `20270110100000_ai_list_renamed` ("a shared list somebody else renames is locked again…"), beside each phone's own look; on two real phones not tried |
| Switching off, 90 days without use, or "Delete Smart Inbox Data" removes the stored menu | Passed (server); not deployed | Server `ai-lists.test.mjs`, `lists-about.test.mjs`; the export test "the export has both…". Migration `20270108100000_ai_lists.sql` is not applied anywhere |
| The reading's choice only orders what is offered: it never files, never preselects, and alone never puts a shared list first | Passed | Server "the reading gets the lists as codes…", "a list shared, archived or deleted since the menu was sent isn't…"; the same cases on both phones: Android `ListPurposeVectorsTest`, iPhone `check-item-facts.sh` |
| A list named like an instruction changes nothing | Tested in part | Server "a list named like an instruction changes nothing…", "the guard goes by a name…". On real Haiku, before the guard, a hostile name drew the choice in 4% of 55 readings and changed nothing else; the guard drops 7 of 8 such names and 0% of 8,002 ordinary names. Not yet measured on real Haiku with the guard on |
| What is sent is what was measured | Tested in part | Server "what goes is what the bench measured: the same prompt and schema (understand-menu-v1)…". The paid proof through the production path on a fresh set needs a live model |
| It helps: right list first with nothing learned | Tested in part | Real Haiku, 470 made-up scenarios: today 56%; list names only 70%; names and words 73%; with on-device meanings 79%. Habits must stay first: letting the choice displace one cost 6 to 9 points. Fresh-set proof with the final phone rule still to run |
| The new pages in five styles on both phones | Passed (simulators, Robolectric) | iPhone `V2StyleTourUITests.testListsTheAIMaySee`: the four pages in five styles, light and dark, at the largest text and right to left; pictures looked at on 25 December. Android `PrivateListsStylesScreenshotTest` compared with recorded pictures |
| The notice and the privacy paragraphs say what happens and promise nothing more | Needs the owner | Wording marked OWNER REVIEW in `ios/Clearlist/ServicesListAbout.swift` and the unpublished draft in `web/src/pages/Legal.tsx`; [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md) |
