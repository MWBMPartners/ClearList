# V2 security and privacy review 2 (22 December 2026)

Read-only. Branch `v2/security-review-2` at d393997df, V2 against V1 (`git diff 83d935562...HEAD`). It covers what the first review left out: the AI gateway and Ask, Android's Ask actions and sharing stores, project links, deep links and App Intents, both watches, the latest merges and the newest migrations.

**Result: nothing critical or high. Two medium, one low to medium, three low.** No route was found where a model's answer, an outside link or another person's text changes anything without the person's tap.

Method: whole paths read on both phones and the server, plus two throwaway PGlite checks (end of file). Nothing was run on a device or simulator.

I = `ios/Clearlist/`, D = `android/core/data/src/main/kotlin/com/mwbm/clearlist/core/data/`

| | Severity | Finding | Fix before the owner tests? |
| --- | --- | --- | --- |
| F1 | Medium | A backed-up list moved into a shared trip shows members its uncut details | Yes |
| F2 | Medium | Ask's "move my booking": iPhone loses the item's details; both phones share them without saying so | Yes |
| F3 | Low to medium | The recipe import sheet loads the page's picture with no limits | Advisable, small |
| F4 | Low | Ask's tick, reminder and assign cards don't name the list | No |
| F5 | Low | iPhone's shopping sheet doesn't say a list is shared | No |
| F6 | Low | The iPhone recipe page fetch checks its size cap after downloading | No |

## Findings

### F1. Medium: a list moved into a shared trip shows its uncut details

**Where.** Android `D/SharedListSyncEngine.kt:1146` `uploadTreeLists` (list rows at :1189, items afterwards) and :1243 `uploadItems`. iPhone `I/ServicesSharedListSyncEngine.swift:1613` and :1701.

**What happens.** A personal list's backup keeps everything in an item's `facts` except its source (`ItemFactsWire.shared`: Android `SupabaseRows.kt:108`, iPhone `ServicesSupabaseManager.swift:777`), including quoted words and camera accuracy. That is right while only the owner can read it. Moving the list into a shared trip sends the list row first, so members can read its items at once. The cut rows (`ItemFactsWire.forList`) go in a second request.

**It can last.** If the second request fails, `uploadItems` returns quietly. Its comment says the first pull pushes the items instead, but that pull pushes only items the server doesn't have (Android :2932-2943, iPhone :2555-2567), and the backup already put these there. `queueUnsentUniversal` doesn't catch them either: it looks only for rows whose facts the server lacks. They stay uncut until each item is edited.

**Shown.** In PGlite with all migrations, after the list row moved and before any item was sent, the trip's editor and viewer both read the made-up quote and `accuracy: 12`. Before the move they read nothing. A stranger read nothing throughout.

**Example.** A private "Madrid weekend" list has a hotel captured from a photo, with a quoted door code. The owner moves it into a trip shared with four people and loses signal in the lift. All four can read the door code. `SECURITY_PRIVACY.md` says every row sent to a shared list is cut to what a preview shows, with no quoted words.

**Smallest general fix.** For any list the server already has, send the cut item rows before the list row moves, and leave the list pending until they land. `moveListIntoGroup` already uses that order on both phones. Correct the two comments, and test the failed second request.

### F2. Medium: Ask's "move my booking into the trip" and an item's details

**Where.** iPhone `I/ServicesAskBooking.swift:106` `copy`, :99 `remove`, :54 `moveNotice`. Android `D/ask/AskBooking.kt:70` `moveNotice`, :149 `copy`.

**iPhone loses data.** `copy` lists the fields it carries and leaves out `factsJSON`; the original is then deleted. The item's V2 details are gone, and Undo copies back from the moved row, so it doesn't restore them. It also skips `ItemPlaces.handOver`, so other rows that show this item lose what it held. The other copies (`ModelsList.swift`, `ItemPlaces`) do carry the facts.

**Both phones say too little.** On a shared trip the notice names only the booking reference, note and price. Android also carries the details; both carry the link. Showing an item on a shared list anywhere else shares only the parts the person picked.

**Example.** "Move my theatre booking into the London trip". The card says others will see it "with its booking reference". On Android a membership number in its details goes too. On iPhone that number disappears, even after Undo.

**Smallest general fix.** One description of what an item holds, used by both the copy and the notice. Carry the facts and hand over linked rows on iPhone; name "details" and "link" in the notice on both phones. Test move then Undo with facts on the item.

### F3. Low to medium: `ViewsRecipeImportSheet.swift:113` needs the capped loader

**Yes, it does.** `AsyncImage` loads whatever address the page's own recipe data names, by itself, as soon as the page is read. The only check is that it is https (`ServicesRecipeImportService.swift`). There is no size or pixel cap, no public-host check, no recheck on redirects, and it uses the shared cookies and cache. V1 has the same line.

**Example.** A recipe page names a picture of several hundred megabytes, or an https address on the home network. The app requests it without a tap.

**Smallest general fix.** Load it with `LinkImageLoader` (`ServicesLinkPreviewService.swift`: public https hosts, redirects rechecked, 2 MiB, 15 seconds, no cookies, scaled down), as the recipe page already does through `RecipePictureView`. Android shows no recipe picture, so it has nothing to fix.

### F4. Low: Ask's cards for one item don't name its list

**Where.** Android `core/features-logic/.../AskCards.kt:327`, :335, :403. iPhone `I/UtilitiesAskCards.swift:258`, :261, :295.

**What happens.** The cards for ticking, reminding and assigning name the item only. If two lists hold "Milk", or injected text steers the model to the wrong one, the person can't see which will change. A shared item does get the general "others will see" notice, and the tap is still needed.

**Smallest general fix.** Add the list's name as a line on every card whose target is an item.

### F5. Low: iPhone's shopping sheet doesn't say a list is shared

**Where.** `I/ViewsShoppingSheet.swift:75`. Android says "Others on this list will see these changes." (`ShoppingSheet.kt:474`).

**What happens.** Items added from one recipe carry its title (`recipeSource`: `I/ServicesMealPlanner.swift:232`, `D/MealPlanner.kt:340`) and the row shows it. A plan calls an unshared recipe "Private recipe", but its title goes to members this way.

**Example.** Someone adds the ingredients of "Birthday cake for Sam" to the shared weekly shop, and Sam reads the title.

**Smallest general fix.** Show Android's line on iPhone, and say on both that the recipe's name goes with the items. Shopping from a plan sends no recipe name.

### F6. Low: the iPhone recipe page fetch caps too late

**Where.** `I/ServicesRecipeImportService.swift:137-139`.

**What happens.** `session.data(for:)` holds the whole reply before the 5 MB check, and a reply of unknown length passes the first check. A page that never stops sending can use up the app's memory. V1 has the same code.

**Smallest general fix.** Read it as a stream and stop at the cap, as `LinkImageLoader` does.

## Notes, no action needed now

- Approving on iPhone applies the change before recording the approval; Android records first. A crash in between could let the same change be made twice.
- A 401, 402 or 403 from the provider opens the breaker for everyone. Whether a proxy in between can return a 403 wasn't checked.
- `ai-test-relay` reads up to 7.2 MB before it checks the signature. It needs a signed-in token, its committed `ALLOWED` permits nothing, and it is due to be deleted after testing.
- `revise` and `approve` have no per-minute limit. They cost database reads, not model calls.
- A meal planned while the plan was personal keeps the recipe's name when the plan is shared.
- `CookingTimerIntent` can mark a step done from a locked phone, as the Live Activity's buttons do. It shows nothing private.
- `parse-receipt` and `trip-ai` still run outside the ledger and breaker (BLOCKERS B19).

## Checked and found sound

**1. AI gateway and Ask**
- Everything in `_shared/ai/` reaches the model through the guarded client. Order: strict request, allowed purpose, size, placeholders, egress refusal, price, reservation, then the call. Retries are bounded, and every call is settled or released.
- Assistant operations recheck availability and consent, except status, consent and undo.
- Shared records are read again as the person, under row security. Shared lists that weren't picked are refused.
- Members' text goes in as cleaned record lines that can't fake a header. Injected text can still colour an answer or a suggestion; it can't act.
- Proposals come from a fixed set of kinds, with links and markup refused. An approval is signed over the person, request, target, revision, values and risk, and lasts ten minutes. It is applied with the person's own rights.

**2. Android Ask actions, sharing stores, export**
- The preview shows the exact lines to be sent. Nothing changes without a tap; revision and account are checked again on the tap. No delete, invite, pay or message action exists.
- Other people's recipes and links are held in memory only, and dropped on account change or when access ends. Linking shares nothing until the author chooses.
- Export holds only the current account's visible records, and its temporary file is removed.

**3. Project links, deep links, App Intents**
- An outside link can open a screen or fill Ask's field. Joining, adding items and importing a recipe wait for a confirmation.
- App Intents that open Ask only fill the field. The next cooking step needs an unlocked phone.
- A private link target shows other people only that it is private.

**4. Wear OS and the Watch**
- They receive the current cooking step, number and times, not the recipe. The cache is per account and cleared at sign-out.
- After removal from a session the next sync clears the step, alerts and Live Activity. An offline phone or watch keeps the last step until it connects or the step expires.

**5. Latest merges**
- `ReminderAnswerReceiver` is not exported and its intents are immutable. Both phones' reminder buttons only store an answer or a snooze.
- `ItemFactsWire` cuts the same things on both phones. The gap is the order of requests in F1, not the allowlist.
- Capture places are off by default, stay on the device, and are limited to 30 days and 50 places. They are cleared at sign-out, by Delete Smart Inbox Data and on account deletion.
- Migrations 20261223… to 20270103…: every function pins its `search_path`, every public table has row security, and the new tables give clients no direct write. The only function open to signed-out callers is V1's `preview_invite`. Roles are checked again under lock.
- Android group activity uses the existing feed and rules. Archive, leave and delete ask first.

## Not checked

- Any device, simulator, watch or real notification. No live model, provider, proxy or production data.
- F1 was proved on the database and by reading both clients, not by running an app. F2 to F6 are from reading only.
- The iPhone's Ask session, the end of `DinnerPlanWriter`, share-extension and photo-text changes, and the inbox worker's `understand.ts` were read in part.
- V1 code outside the diff, except where a finding says so.

## What was run

Two scratch scripts, not committed, both finished without error:
- `catalog.mjs`: all migrations in PGlite, then grants, row security, SECURITY DEFINER and `search_path` from the catalogue.
- `move.mjs`: the list move in F1, read as owner, editor, viewer and stranger.

No whole suite, Gradle or xcodebuild.
