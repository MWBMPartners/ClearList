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
