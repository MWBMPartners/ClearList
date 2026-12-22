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
   Still open: receipts (`parse-receipt/mode-scan.ts`) and trip plans (`trip-ai/anthropic.ts:315`) answer "temporarily
   unavailable", which is honest and loses nothing, but they don't use the breaker and raise no alert on their own.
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
6. **Open: it never asks which list.** On the saved real run, "asked when it should" is 0 of 15, and a list was marked
   in 7 of those 15 and in 3 of 12 captures that belong nowhere. Most need knowledge the phone doesn't have; the one
   general case is two lists fitting on different words of the same capture.
7. **FIXED. "Forget What You've Learned" on the iPhone left the learned filing memory** (only the older inbox learning
   went). `ServicesInboxStore.swift:820` now clears both and keeps the rules the person wrote.

## 2. Weak

8. **While AI is stopped a capture just says "Queued"** (`ModelsInboxStatus.swift:47`); neither phone has words for
   "paused, nothing is lost". Wording is the owner's.
9. **The breaker stays open until an operator closes it** after `provider_account` (no probe closes it by itself).
   Safe, but a person waits until someone acts. Owner decision.
10. **Words that say nothing are an English list** (`UtilitiesListPurpose.swift:330` `vague`, `:338` `wide`). In other
    languages only the spread across lists helps: the Spanish and German people start at 40% and 33%.
11. **A move between lists never tells the habit learner.** `DestinationLearning.correct` and `prune`
    (`DestinationLearning.kt:175`, `:215`; Swift `:97`, `:128`) are called by neither app. The contents learner follows
    the moved item, which is why the cases pass; either wire `correct` to a move or delete both.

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
15. Aisle order learning (`ServicesAisleMemoryService.swift`, `Shopping.kt` `AisleMemory`) has rule tests on Android and
    no over-time test on either phone. Not done here.
16. The Ask assistant's answers have no quality set beyond its context and command vectors. Not done here.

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
