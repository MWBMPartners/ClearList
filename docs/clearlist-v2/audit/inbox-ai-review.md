# Smart Inbox, learning and the other AI: review

22 December 2026, branch `v2/inbox-fable`. Ranked by what a person would notice. **FIXED** means changed on this branch
and checked by a test named there; everything else is open. Numbers are from commands in the last section.

## 1. Wrong

1. **FIXED. An empty account or a bad key threw captures away.** The provider's "credit balance is too low" is an HTTP 400,
   which `supabase/functions/_shared/ai/anthropic.ts` read as `bad_request`: not retryable, so each capture failed for good,
   as if it were malformed, and nobody was told. Every waiting capture also made its own paid-for-nothing call. Now
   `failureForStatus` (`anthropic.ts:102`) reads the provider's error type and status (401, 403, 402, `authentication_error`,
   `permission_error`, `billing_error`; the sentence is used only for a 400 that has no better type), the worker stops the
   shared breaker with reason `provider_account` (`inbox-worker/pipeline.ts:138`), captures wait without using an attempt,
   the Ask gateway stops too, and the operator alert that already exists for an open breaker fires. A plain `bad_request`
   is now tried again after 15 minutes until its attempts run out (`pipeline.ts:527`). Tests:
   `supabase/tests/ai-account-outage.test.mjs` (5).
   Receipts and trip plans now raise the same operator alert (`_shared/ai/account.ts` `reportAccountRefused`); what V1
   is answered is unchanged. Tests: `supabase/tests/ai-account-alert.test.mjs` (4).
   A test this broke went unnoticed until 22 December: `ai-gateway.test.mjs` sends a 401, which now stops AI, so its
   later cases were answered "paused" and one waited for ever. The test now closes the stop and its wait has an end.
2. **FIXED. Learning made unused lists worse on Android** (and would on the iPhone once it learned the same way). A
   general word one list had picked up from three filings ("admin", "Ideen") outweighed another list's whole name or
   purpose: lists nobody had filed into were first for 36% of their probes before any filing and 27% after fifty.
   `ListPurpose.rank` now counts a name or purpose double when the reading's kept-under words cover all of it, unless
   the person files things of that word in another list (`ListPurpose.kt` `isNamed`, `UtilitiesListPurpose.swift`).
   After: 36% to 36%; the 36 real pictures replay unchanged. Three shared vectors added.
3. **FIXED, migration not applied. With `universal` on, the released V1 app could not dismiss a capture** whose only open
   actions were `item.save` or `item.set_details` (it doesn't know those kinds, so it never sends them).
   `supabase/migrations/20270103100000_inbox_dismiss_unseen.sql` lets such still-proposed actions go with the capture;
   anything approved or applied is refused as before. Tests in `supabase/tests/inbox-dismiss.test.mjs`.
4. **FIXED. A capture's row was titled by its file name** ("IMG_2752.PNG") though a title had been read
   (`ServicesInboxStore.swift:1037`, `InboxStore.kt:1565`). The reading's title now comes first, the file name last.
5. **Open, owner decides: ordinary bills are treated as bank papers.** A water bill and a council tax bill came back
   `sensitive: "bank"`, so everything read was dropped. `prompts.ts:57` says "bank (a bank statement or account
   details)" and "When in doubt between a class and none, choose the class"; a bill prints the payee's account details.
   Proposal, not made: say that `bank` means the person's own statement, card or login, and that a bill, invoice or
   payslip that only prints where to pay is not one. It needs a prompt version, the relay updated and a paid slice.
6. **Partly fixed: it rarely asks which list.** On the 325-picture tuning run, "asked when it should" was 5 of 21.
   The general case is now a question: a runner-up that fits by its own name or purpose on two of the capture's
   kept-under phrases stops the first being marked (`ListPurpose.fitsToo`, both phones, two shared vectors). Free
   replay: asked 6 of 21, lists marked 50 to 45 (three right ones are no longer marked, the price), marked wrongly 6
   and 6, right list first 85/113 and offered 93/113 unchanged, learning curve unchanged. 14 of the remaining 15 want
   a second list the phone doesn't offer at all: that needs knowledge about the lists that the phone doesn't have.
7. **FIXED. "Forget What You've Learned" on the iPhone left the learned filing memory** (only the older inbox learning
   went). `ServicesInboxStore.swift:820` now clears both and keeps the rules the person wrote.

## 2. Weak

8. **FIXED, OWNER REVIEW, migration not applied.** A capture that waits because AI is stopped says "Waiting: Reading
   Is Paused" on both phones (`inbox_defer_job` writes `last_error = 'ai_paused'`, migration `20270105100000`).
9. **FIXED, migration not applied.** After `provider_account`, one capture every 20 minutes is let through as a probe
   and the breaker closes when it succeeds; one probe at a time across workers, none for a manual stop (migration
   `20270104100000`, `inbox-worker/pipeline.ts` `Meter`). A probe happens only when a capture is waiting. Known gap: a
   provider stop that races a manual stop overwrites its reason, and would then be probed.
10. **Words that say nothing are an English list** (`UtilitiesListPurpose.swift:330` `vague`, `:338` `wide`). In other
    languages only the spread across lists helps: the Spanish and German people start at 40% and 33%.
11. **FIXED. A move between lists teaches the habit learner**, once, and Undo takes it back (`FilingMemory.moved`,
    `unmoved`; a list made from a suggestion teaches nothing). Two cases in the shared learning scenarios.

## 3. Inconsistent between phones

12. **FIXED by `v2/ios-lists-parity` plus this branch's check.** The iPhone did not learn from kept-under words; now
    both do, and both print the same curve line for line (`floors.json` `exact`).
13. **FIXED, OWNER REVIEW. The learned-words section had two wordings.** Now on both: "Words Your Lists Have Learned",
    the words as a plain list, "From things you saved in these lists yourself. They only put a list higher in the
    suggestions.", "Forget the words for …".

## 4. Unmeasured

14. **FIXED. "71% after learning" was a simulation, not the app** (`docs/clearlist-v2/PROGRESS.md:12`). The new harness
    drives the real code and storage on both phones: 41% before any filing, 73% after 5, 85% after 10, 86% after 20
    and 50 (six assertion people), 194 lists marked for them, 1 wrongly.
15. **DONE. Aisle order learning has an over-time test on both phones** from one file
    (`supabase/eval/learning/aisles.mjs` writes `ios/ClearlistTests/AisleLearningScenarios.json`: four shops, seven
    cases). Android, real Room store: aisle pairs in the shop's own order 0% before three trips, then 90, 96, 100, 97,
    100% after 3, 5, 10, 20, 30 trips (three assertion shops). The iPhone test compiles in the test target; it has not
    been run. The suggestions' "Your Items" and the tallies count but don't change a choice over time beyond their
    existing rule tests; no over-time test was added for them.
16. **DONE for Ask.** `supabase/eval/ask` (17 questions, 13 wrong replies, tuning and assert people), run free by
    `supabase/tests/assistant-quality.test.mjs`. Quick add was already covered on both phones by
    `NativeCommandVectors.json`. Found: when a fact's field is dropped for having no words in its source, the same
    false fact written into the answer's sentence stays. Open.

## 5. Needlessly complicated

17. Two learners answer the same question (habit by kind, three in a row; and list contents). The second does nearly all
    the work in the curve. Removing the first would be a product change (it backs "Where Things Usually Go"): owner.
18. `parse-natural-language` is a retired endpoint still in the tree.

## 6. Left alone on purpose

- Side-by-side cards of plain words, all one size and lined up, read as a table (ARCHITECTURE A12): no general cue was
  found here that could be shown to cost nothing on the measured pictures, so the rule is unchanged.
- No prompt or schema changed: the test relay needs no update.
- The server pipeline with a stand-in AI was already well covered (`supabase/tests/inbox-understand.test.mjs`, 43 tests:
  unlisted kinds, several subjects, nothing recognised, broken, long, refused replies, private details, hidden
  instructions, retries paid once, duplicates).

## Commands

- Curve: `bash ios/scripts/check-filing-learning.sh`; Android
  `cd android && ./gradlew :core:data:test --tests '*FilingLearningTest*' -i`.
- Real pictures, free replay: `node supabase/eval/live/refile.mjs --images <blocks-in> --out <run v5ok-t>`: first 28/36,
  offered 33/36, before and after.
- Outage: `node --test supabase/tests/ai-account-outage.test.mjs`.
- Aisles: `cd android && ./gradlew :core:database:testDebugUnitTest --tests '*AisleLearningTest*'`.
- Ask: `node supabase/eval/ask/run.mjs` (free); `--cost` says what a live run would hold (at most about 2p). No live run is wired.
- Which list, free replay of the full run: `node supabase/eval/live/refile.mjs --images <blocks-in> --out <full-t-r2> --misses`.

## Seen on the full run, then fixed (22 December, second round)

- **Conditional dates.** A subject the reader marks `ask` without `remind` has `ask: true` on its dates (additive);
  both phones make no reminder for such a date until the person confirms it or turns reminders on for the item.
  Tuning replay: dates and reminders right 79 to 80 of 89, and the one reminder on a date that mustn't have one is gone.
- **Changes not joined.** Three causes. The bench didn't recognise a booking change that names the earlier proposal
  (marking only: 16 to 17 of 20). The general reading never looked at what was saved before: it now offers the
  capture's details for the earlier item as well as saving it (`same.ts`, migration `20270106100000`), 17 to 19 of 20
  with no join the truth calls wrong on the tuning run. On the fresh run, which was not used to shape the rule, 4 of
  317 captures got such an offer the truth doesn't want (each beside the save; nothing is changed by it). Still
  missed: a change read by the general reader about something an earlier capture saved as a booking; it needs the
  booking reader to be asked, which a free replay can't show.
  Open for the phones: when the earlier capture is still waiting in the inbox, the card says the item isn't on the
  phone, until that capture is saved.
- **Ask.** A sentence that states a fact dropped for a false quote is dropped too; an answer with none left is refused.

## Third round: what the reading gets wrong (22 December, late)

Only the present reading; lists, filing, `same.ts` and settings untouched. Baseline is this branch after merging
`v2/integrate`: fresh run 245 of 317 read correctly, tuning 276 of 325. (The merge itself moved dates on the fresh run from
102 to 91 of 112 and flags `gaps1-c062`: the weekday-year change of `a90d7b244`, already described in MODEL_EVALUATION.)
**The fresh set (`gaps1`, `blocks-f-in`) has now been read for causes: it is no longer unseen.**

### The 72 misreadings of the fresh run, checked one by one

| Cause | Count | What was found |
| --- | ---: | --- |
| Nothing could be read, a thing was named anyway | 22 | Confirmed, in three sorts. 12 name the phone's furniture or the page itself (a battery sign, "screenshot", "printed pages"). 5 or 6 are a heading really read on a thumbnail 60 to 160 pixels wide that the sheet calls unreadable: a true partial reading, though "couldn't be read" is still the better answer. 3 echo words the phone's reader garbled. |
| Words were in the text, left out | 12 | Confirmed. Nearly all are a name: who performs or made the thing, printed as its heading, or the business behind it. No rule can put them back: the server can't tell such a name from a private person's, and nothing about a person may be kept. |
| Called another kind | 10 | Mostly not a misreading. In 8 the kind the sheet wants is printed nowhere in what the reader was given (a picture whose words were read goes as text only, so "a sign" or "a record" can't be seen), and the name and details are right. 2 or 3 are real: a likely kind ("concert") for something that only shows a ticket price, once over a kind that was printed. |
| Split into too many or too few | 10 | Confirmed: 5 too many (a remark, a seller's line or the surroundings as a thing), 5 too few (a short sign beside a bigger thing is missed). |
| The phone's reader lost the words | about 10, not 5 | "&" read as "$" (4 pictures), "£" as "€" (2), a decimal point dropped (2), garbled names. Not the server's to fix. |
| Other | 8 | 3 drawings taken for another object; 2 marking only (a venue given as the place and not also as a detail). |

### Fixed on the server, measured by free replay

- **A name for what couldn't be read is nothing recognised** (`understand.ts` `readSubject`). The reply itself says so: it
  marks the subject unclear (`ask`) and gives no word, date or place of it, or can't say what it is and only describes its
  look. A thing with no words keeps its name, and so does a name made of the content's own words. Fresh: 245 to 251 read
  correctly; tuning 276 to 284; nothing worse case by case.
- **What is only named beside a described thing is its surroundings** (`readUnderstanding`): the room behind an object, a
  page's own headings. Items with something extra: fresh 40 to 35, tuning 36 to 33; read correctly unchanged.
- Lists, dates, sensitive items, hidden instructions and joins: the same counts before and after on both runs. "No list
  when none fits" has 6 and 8 fewer captures to ask it of (they are no longer described); none changed its answer.
- Tests, with newly made cases: `inbox-understand.test.mjs`, "a name for what couldn't be read…" and "what is only named…".

### Prompt v8: written, not yet tried on the real reader

`understand-prompt-v8`, the same length as v7 (8,470 characters). Three principles: what a capture is of comes first, so what
surrounds or only carries it is no subject even when it is all that can be made out; a type is the kind the content
prints or plainly shows and no more; no line of a subject's own part is left out unless it is the title, a date, a place or
private. Only the four `understand` wire fingerprints moved. It is one commit: revert it alone if the trial is worse.
The relay holds the prompts, so it has to be built and deployed again before a relay run (`ai-test-relay/README.md`).

**The trial, about 79 pictures, 4p to 7p:**

```
T=~/ExternalDev/ClearList-builds/v2/live
node supabase/eval/live/run.mjs --images $T/blocks-in --way relay --rules ios --out <new folder>/v8-t --only \
board028,c144,o038,c176,c211,c213,c217,board023,c165,p034,o004,c035,board017,c173,c184,board012,h138,c074,c127,split013,c087,board014,board019,board011,c140,c111,c066,\
p028,o061,o072,o009,o054,o028,c170,c088,c177,c155,h127,h219,c003,c114,c186,c149,h029,h129,h004,c162,c215,split012,board013,split009,h010,h050,h009
node supabase/eval/live/run.mjs --images $T/r3-new-in --way relay --rules ios --out <new folder>/v8-new
node supabase/eval/live/report.mjs --images <the same folder> --out <the run's folder>
```

The first line of ids is 27 the tuning run misreads today, the second 27 it reads right (6 things with no words, 4 rightly
unreadable, 3 sensitive, 4 with a hidden instruction, the rest varied), chosen by a hash, with no capture that depends
on another. With v7 they are 27 of 54 by construction; a misread one can come right by chance, which is why as many
right ones are in. `r3-new-in` is 25 of a new set of 51 (`make.mjs --set r3 --seed r3fable --count 38`, in
`~/Library/Caches/ClearList-v2-builds/r3-images`): nobody has looked at a picture, a reading or an answer of it, and the
other 26 are still unused. Keep v8 only if the 27 right ones stay right, the 25 new ones read at least as well as the
fresh run's 79%, and sensitive, hidden-instruction and date counts don't fall.

### Left, and why

- **Needs a better reader, not a better rule:** names left out though printed (12), the kind of a ticketed thing, a short
  sign missed beside a bigger thing, the furniture named with a word about its look (10 of the 16 unreadable ones left).
  v8 speaks to each; only the trial says whether Haiku follows.
- **Needs another input:** a picture whose words were read is sent as text alone. So a thing's kind that only the picture
  shows is never seen (8), and a photo of an object on which the phone read a few stray letters is read from those
  letters (`p034`). Sending the picture too when the text names nothing would be one more call for those captures, and
  a picture can't be searched for personal details: a product decision, not built.
- **The phone's reader:** "&" as "$", "£" as "€", a lost decimal point. Recorded, not touched.
- **Marking:** a venue given as the place is not also counted as the detail the sheet lists (3 captures). The sheet and
  the scorer were left as they are.

