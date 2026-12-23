# ClearList V2: acceptance

A line is "Passed" only with a run recorded in [PROGRESS.md](PROGRESS.md) or, for the journey tests, below. A test that exists but has no recorded run on the merged code is not a pass.

| Status | Meaning |
| --- | --- |
| Passed | The named tests cover the line and ran; where and when is given |
| Tested in part | Something is proved; what is missing is named |
| Waiting for the final run | Code and tests are merged; no recorded run on the merged code |
| Needs the owner | Only the owner can finish it (see [BLOCKERS.md](BLOCKERS.md)) |

The recorded runs used below (PROGRESS, 22 December, unless a line says otherwise). Newer runs of later merges are in PROGRESS: server 2,461 of 2,461 on `33fde4e78`, iPhone unit tests 2,860 of 2,860 on `c322cd3d8`, Android 3,181 of 3,183 on the same merge.

- **Server, 13:55:** all 2,375 server tests passed on the merged code (`0c0e4b570`). Server tests added or changed since are not covered by it.
- **iPhone, 17:40:** all 2,794 Swift tests and the XCTest suites passed on `4b78a8354`. Later merges are not covered. UI tests are not claimed from this run.
- **Android:** no full pass of the merged code is recorded. Screenshots of changed screens are not re-recorded.

## Definition of done (BRIEF §13)

| Line | Status | Evidence and what is missing |
| --- | --- | --- |
| V1 build and features preserved; full regression run | Waiting for the final run | V1 baseline at `83d935562` recorded (PROGRESS, Phase 0). `scripts/release-check.sh` has not run on the merged branch |
| Home, Lists, Groups; Insights; start preference; works with AI off | Tested in part | `V2ShellUITests`, 10 tests (PROGRESS, P1-1 to P1-9), before the later merges; journey A below. The full UI run and the Android run are still to do |
| Empty, loading, offline, permission and failed states; accessibility; screenshots | Tested in part | `V2ShellUITests` `testDark`, `testLargestText`, `testRightToLeft` in five styles (PROGRESS, 04:35). Missing: the other pages of `V2StyleTourUITests` (3 of 43 looked at), Android screenshots, and two known large-text faults noted in PROGRESS |
| Group and project permissions, revocation, concurrent edits, migration | Tested in part | Server: `groups-rls`, `projects-links`, `projects-lifecycle`, `v2-rollback` (Server 13:55). iPhone: `UpgradeSafetyTests` (iPhone 17:40). Missing: Android `UpgradeSafetyTest` and `MigrationChainTest` in a recorded full run; a real second person |
| AI boundary: routing, schemas, minimisation, approval; requests intercepted in tests | Passed, mock providers only | `ai-gateway`, `ai-egress`, `assistant*` (Server 13:55). Says nothing about a live model |
| Quotas, reservations, limits, breaker, measured cost | Tested in part | `ai-ledger` (Server 13:55). Measured on the live model: reading a picture (PROGRESS, 17:45: about 0.08p) and an Ask question (PROGRESS, 23 Dec 17:44: about 0.04p). The other features' costs are calculated |
| Capture, matching, review, undo, rules, digest; device check | Needs the owner | Server and iPhone tests are in the recorded runs; device check is B5 |
| Assistant | Tested in part | Server `assistant*` (Server 13:55); `AskUITests` exists, no recorded run on the merged app; journey E below. The real Haiku answered 95% rightly on made-up lists, outside the apps (PROGRESS, 23 Dec 17:44). A live answer in the app and Siri on a device are not shown (B5) |
| Recipes, meal plan, scaled shopping, cooking | Waiting for the final run | Server `recipes-meals`, `cooking`; iPhone `Recipe*`, `Cook*` suites (iPhone 17:40). Missing: `RecipeUITests`, `CookingUITests` and the Android suites on the merged code; three phones cooking together |
| Itinerary and where to stay | Waiting for the final run | iPhone `StayVectorsTests`, `TripHubStorageTests` (iPhone 17:40). Missing: `TripHubUITests` and Android `TripHubScreenTest` on the merged code. Live hotel prices are B7 |
| Model holdout and automation validation | Tested in part; needs the owner for silent filing | Real Haiku on made-up pictures nobody had tuned on: the hidden set 86% read correctly (of 327); a fresh set of everyday ones 93% in the right list first, 98% said what it is, 88% dates, 84% every detail; nothing filed unasked. 25 pictures through the iPhone app. All in [MODEL_EVALUATION.md](MODEL_EVALUATION.md). Silent filing needs about 300 independent live results (B22) |
| Privacy, threat model, adversarial tests, independent review | Tested in part | Threat model in SECURITY_PRIVACY.md; V2 security review of 22 December (no critical or high; fixes in `v2/review-fixes`). Not reviewed: running on devices, Android Ask actions and share stores, iPhone project links, parts of `_shared/ai`. Legal review is B9 |
| Owner's review and explicit production approval | Needs the owner | B2 |
| No advertised feature that doesn't work | Waiting for the final run | Checked per phase only; journeys below list what can't be reached |

## Journeys (BRIEF §11)

One test per journey and phone, through the real screens, with made-up data and canned replies (no network, no model):
`ios/ClearlistUITests/JourneyUITests.swift` (`testJourneyAListsFirst` … `testJourneyFAbuse`) and
`android/app/src/test/kotlin/com/mwbm/clearlist/JourneyFlowTest.kt` (`journey A, lists first` … `journey F, abuse`; Robolectric, no device).

The iPhone runs were made in `v2/journeys` as the tests and the faults they found were fixed, not all on one build; the Android six were rerun together on the merge (`91be169e6`). The final run repeats all twelve.

Faults the journeys found, fixed in `v2/journeys`: an open inbox did not work its suggestion or "What I learned" card out again after a choice; two lists of one name got identical "Which list?" buttons; the "Added to …" notice could time out behind the calendar's editor; the iPhone card's identifier replaced its buttons' own.

| Journey | iPhone | Android | Not shown by the test |
| --- | --- | --- | --- |
| A. Lists first | Passed (22 Dec, 21:06, simulator) | Passed (Robolectric) | An upgrade over V1's data (`UpgradeSafetyTests`, `UpgradeSafetyTest`), scanning, a second person |
| B. Travel through capture | Passed (23 Dec, 00:33, a fresh simulator) | Tested in part: passed; where-to-stay is offered, not opened | Reading a real file with a model, live prices (B7). Android does not open where-to-stay: its native map can't load on the JVM (`TripHubScreenTest` compares and adds) |
| C. Dinner party | Tested in part: passed (22 Dec, 21:06); see the finding | Tested in part: passed; see the finding | **Finding:** no on-device step turns one dinner request into a draft plan; it goes to the model, so the test stops at consent and builds the project by hand. A real timer notification; three phones cooking together; allergies per person (B17) |
| D. Learning | Passed (23 Dec, 00:33) | Passed (Robolectric) | A rule not firing for a revoked group or hostile document (server `inbox-rules-policy`, `inbox-destinations`) |
| E. Ask and Siri | Passed (22 Dec, 21:06) | Passed (Robolectric) | Siri and a refused microphone (B5); a live answer in the app itself |
| F. Abuse | Passed (22 Dec, 21:35) | Passed (Robolectric) | Removed members, queued changes, repeated requests, account deletion (server `inbox-*`, `projects-links`, `ai-ledger`, `account-deletion`); sharing from another app |

## The addendum's release checks (UNI-09)

"Passed" here means the named tests ran on both phones or on the server, with made-up material.

| Check | Status | Evidence and what is missing |
| --- | --- | --- |
| A kind of thing nobody planned for is saved and shown with typed details, with no code, prompt or schema change | Waiting for the final run | Server `inbox-understand` "a kind of thing nobody listed…" (13:55); iPhone `OpenWorldTests.thingsNobodyListedAreShownAsSaidAndCanBeChanged` (17:40). Not run on record: Android `OpenWorldTest`, the guard `open-world-guard`. No end-to-end run through both apps with a holdout example |
| An unrecognisable photo is kept, labelled honestly, and nothing is invented | Tested in part | Server "nothing recognised: an honest proposal…" (13:55); `OpenWorldTests.anUnclearOneClaimsNothing…` (17:40); Android `OpenWorldSaveTest` not on record. On live Haiku the model still invented something in 33 of 325 tuning pictures, mostly extra objects (PROGRESS, 17:45) |
| The same capture goes to different lists for different people, from their own choices only | Waiting for the final run | Server `inbox-rls`, `inbox-redteam` "cross-tenant…" (13:55); iPhone `UniversalListsTests.twoFilingsBringAPlayfullyNamedListFirst…` (17:40). No single test files one capture for two accounts and compares the lists; Android `ListPurposeVectorsTest` not on record |
| Several likely places: ask, never pick; one correction helps next time; a conflict or lost access cancels it | Tested in part | Shared cases `ListPurposeVectors.json`, `DestinationVectors.json`; server `inbox-rules` "conflict: …". On live Haiku "asked between lists" was right 5 of 21 (PROGRESS, 17:45) |
| Several subjects in one photo | Waiting for the final run | Server "several subjects are several proposals…" (13:55). No phone test of choosing one of several; text grouping `TextBlocksVectors.json` |
| A place is confirmed only by a sign and a location together | Waiting for the final run | `PlaceMatchVectors.json` through iPhone `WhenWhereTests.theSharedCases` (17:40) and Android `PlaceMatchVectorsTest` (not on record). Never tried with a real camera and position (B5) |
| No reminder for an issue date or a past date; passed is not attended | Waiting for the final run | `ItemDatesVectors.json` ("never from a date that is issued", "issued never makes it pass") through `ios/scripts/check-item-facts.sh` and Android `ItemDatesVectorsTest`; neither on record for the merged code |
| A changed or repeated booking updates one item and its reminders | Tested in part | Server `inbox-reconcile` "an amendment updates the booking without duplicating it…" (13:55); iPhone `WhenWhereTests.aChangedDateReplacesItsReminder…`, `InboxDestinationTests.aChangedConfirmationAsksAboutTheBookingAlreadyOnATrip` (17:40); journey B imports the same booking twice. Android not on record; no notification seen on a device |
| One item in several lists: no double cost or reminder, nothing private shared, safe if access is removed | Waiting for the final run | iPhone `UniversalListsTests.oneItemInTwoListsCountsOnce…`, `aSharedListGetsOnlyTheApprovedParts`, `keptForLaterIsNeverSharedOrGrouped`, `WhenWhereTests.anItemInTwoListsRemindsOnce` (17:40); Android `SameItemVectorsTest` not on record. No screen test |
| Suggesting a list for related things, with preview and Undo | Waiting for the final run | iPhone `UniversalListsTests.aSuggestedListTakesWhatWasLeftInItAndUndoPutsItAllBack` (17:40). No screen test on either phone |
| Screens: capture without choosing a type, waiting, done, review, unknown, one-tap change | Tested in part | `InboxDestinationUITests` (suggestion, one-tap change), `ItemDetailsUITests.testADetailIsAddedAndUndone`; no recorded run on the merged app; no screen test of the camera button, waiting or unknown states |
| Hidden instructions in a sign, poster, email or code; another person's data; location or photo data leaving; oversized input; quota bypass | Tested in part | Server `inbox-injection`, `inbox-redteam`, `ai-egress`, `ai-ledger`, `inbox-understand` "coordinates are blanked…" and "no place and no item detail is ever in a request"; iPhone `InboxImageMetadataTests` (recorded runs). No hidden instruction was obeyed on the live run. Missing: a QR code through the app on a device |
| V1 unchanged | Waiting for the final run | `scripts/release-check.sh` |
| The item page shows whatever details a screenshot held, neatly, in five styles; one can be added by hand or from a later capture; an item with none looks as before | Waiting for the final run | `ItemDetailsPageTests` (iPhone 17:40), Android `ItemDetailsVectorsTest`; `ItemDetailsUITests`. The five styles have not been looked at |
| No category is hardcoded: a test that fails if one is added | Passed (server suite on `33fde4e78`) | `supabase/tests/open-world-guard.test.mjs`. It checks the server and both phones' general path |

## Lists the AI may see (ARCHITECTURE A13, [AI_LISTS.md](AI_LISTS.md))

Added on 23 December after the owner's yes. Code and tests are merged on `v2/integrate` (`3631b0f74`); the runs named here were made on the work branches before the merge unless a line says otherwise, so every line still needs the final run.

| Check | Status | Evidence and what is missing |
| --- | --- | --- |
| Off by default; nothing about a list leaves until the person has agreed and tapped Done on the review step | Waiting for the final run | Server `ai-lists.test.mjs` "the status says what is offered, agreed to and locked…", "a withdrawn agreement sends no menu on the very next reading, which is then byte for byte today". iPhone `ListAboutTests` (37 of 37 on the work branch), `ListAboutUITests.testTheNoticeComesFirstThenTheWordsAndPrivateListsAndItTurnsOff` (not run). Android `ListAboutSettingsTest`. The review step is on `v2/ai-lists-ios-2` and `v2/ai-lists-android-2`, not merged |
| A private list's name, words and items are never in a request, whatever a phone sends | Waiting for the final run | Server "PRIVATE LISTS NEVER LEAVE: whatever the phone sent, whenever it was locked, in every lane and every kind of request", "version 2: a private list, and a shared one nobody opened, are never read…", "egress: a menu goes only with the one purpose that declares it…". Phones: shared cases `ios/ClearlistTests/ListAccessVectors.json` through `ListAboutTests` and Android `ListAccessTest` |
| Shared, sensitive-looking and phone-only lists start locked; a shared list renamed by someone else locks again | Tested in part | Server "a list named after a health, identity, money or legal matter starts locked…" (cases `supabase/tests/list-matter-vectors.json`). The server check held 60% of 30 unseen sensitive names and wrongly held 0% of 60 ordinary ones: it is a default, not a safeguard, and the notice must not promise it. The relock on rename is the server's since `20270110100000_ai_list_renamed` ("a shared list somebody else renames is locked again…"), beside each phone's own look; on two real phones not tried |
| Switching off, 90 days without use, or "Delete Smart Inbox Data" removes the stored menu | Waiting for the final run | Server `ai-lists.test.mjs`, `lists-about.test.mjs`; the export test "the export has both…". Migration `20270108100000_ai_lists.sql` is not applied anywhere |
| The reading's choice only orders what is offered: it never files, never preselects, and alone never puts a shared list first | Waiting for the final run | Server "the reading gets the lists as codes in a document of their own, and its choice comes back as ids", "a list shared, archived or deleted since the menu was sent isn't…". The phone rule that uses the choice is on `v2/learning`, not merged |
| A list named like an instruction changes nothing | Tested in part | Server "a list named like an instruction changes nothing…", "the guard goes by a name…". On real Haiku, before the guard, a hostile name drew the choice in 4% of 55 readings and changed nothing else; the guard drops 7 of 8 such names and 0% of 8,002 ordinary names. Not yet measured on real Haiku with the guard on |
| What is sent is what was measured | Waiting for the final run | Server "what goes is what the bench measured: the same prompt and schema (understand-menu-v1)…". The paid proof through the production path on a fresh set is still to run |
| It helps: right list first with nothing learned | Tested in part | Real Haiku, 470 made-up scenarios: today 56%; list names only 70%; names and words 73%; with on-device meanings 79%. Habits must stay first: letting the choice displace one cost 6 to 9 points. Fresh-set proof with the final phone rule still to run |
| The new pages in five styles on both phones | Waiting for the final run | iPhone tour pages `lists-about`, `lists-about-on`, `lists-about-phone`, `lists-private`, `list-settings-ai` (not looked at). Android `PrivateListsStylesScreenshotTest` (goldens not recorded) |
| The notice and the privacy paragraphs say what happens and promise nothing more | Needs the owner | Wording marked OWNER REVIEW in `ios/Clearlist/ServicesListAbout.swift` and the unpublished draft in `web/src/pages/Legal.tsx`; [OWNER_CHECKLIST.md](OWNER_CHECKLIST.md) |
