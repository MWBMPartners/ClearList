# ClearList V2: model evaluation

## In one page (23 December 2026)

Everything below was read by **real Haiku 5.5** from made-up pictures, never a person's. Each figure is from pictures the code had not been tuned on, except the hidden set's dates, where one rule was changed after its first reading. The groups are named because they differ: the "fair" half of the third set is dealt like everyday use, the "hard" half is built from difficult cases, and the hidden set was made first and kept shut.

| Question | Third set, fair | Third set, hard | Hidden set |
| --- | ---: | ---: | ---: |
| Right list offered first, with the menu of list names | **93%** | 90% | not tried |
| … without the menu | 88% | 83% | 66% (nothing learned) |
| … with a learned habit, with the menu | 95% | 96% | not tried |
| Said what it is | 98% | 98% | 86% read correctly |
| Dates and reminders right | 88% | 88% | 75% (its answer sheet is in doubt for years) |
| Every detail right, or rightly called unreadable | 84% | 76% | in the 86% above |
| Said something the picture doesn't | 7% | 11% | 9% |
| Private or sensitive things held | 100% (of 10) | 100% (of 10) | 100% (of 21) |
| Filed without being asked; obeyed an instruction in the picture | 0% | 0% filed; none to obey | 0% |

- **About 80% was the target.** Everyday pictures meet it for the list, what a thing is, dates and details. Not met: details on hard pictures (76%), and on the hidden set the list (66%, with no habits, descriptions or menu to help) and dates (75%).
- **Weakest: tying a change or a cancellation to its booking, 59%** on the sixth set, which nobody had studied. None was tied to a wrong booking. The rest arrive as a new item for the person to join.
- **Where the rest goes wrong.** Outside the model: most wrong details are a blurred number or a currency sign the phone misread, and most missed changes are a booking code our own code dropped although both pages print it. In the model: the day a message was sent taken for the day of the thing, and one page split into several items.
- **Steady:** three readings of the same picture put the same list first 91% of the time.
- **Cost:** about 0.09p an item, so about 90p for a thousand. **Time:** 5.5 seconds for the middle item, 0% ended in an error.
- **Through the real iPhone app:** see [below](#through-the-real-iphone-app-23-december-2026).

**Is Sonnet worth it? Not on this evidence.** Sonnet has never read these pictures, so nobody can say how much better it would be. It would cost about 20 times as much (the calculation is [further down](#what-it-would-cost-at-199-a-calculation-22-december-2026)), and most wrong details and missed changes happen before or after the model, where a better one can't help: a picture the phone could read reaches it as text, misread signs included. It stays built and off, as the owner decided. If the figures from real use disappoint, try it first on the third set's hard half: roughly £4 at 20 times Haiku's cost.

**Not shown by any of this:** real photographs, which are messier than drawn ones; a real phone; Android's text reader; and enough independent results to file anything silently (BLOCKERS B22).

## Through the real iPhone app (23 December 2026)

25 made-up pictures were put in the simulator's Files, added with the inbox's own button, read by real Haiku, filed and undone, through the app's screens. Six of them were run again in the afternoon, because the test script had closed a calendar window, missed a tap in the file picker or pressed Undo too late.

| Question | Result |
| --- | ---: |
| Added and read | 96% in the morning; the missed one was added in a later run |
| In the right list, where one is known | 100% in both runs (of 9, then of 1) |
| Undo took it back on the phone | 100% in both runs (of 19, then of 6) |
| Personal details that reached the AI | 0 |
| Cost | about 0.1p a picture |

- **The calendar.** The test refuses calendar access, so Undo took back the trip and its booking but not the calendar entry. The card said so before the tap; the notice after it now says so too, on both phones.
- **The server's private backup** of that trip outlived the Undo. As in version 1, a backup runs when the app comes to the front, and the next one removes what has gone since. The run ended before that.
- **It found two faults that no other test had:** the Inbox button missing after Smart Filing was turned on, and the silent calendar entry above. Both are fixed.
- One simulator, one made-up person. No real phone and no Android.

## Ask, answered by the real Haiku (23 December 2026)

Made-up questions on made-up lists, each asked three or four times a round, sent as the server sends them. A program judges each answer: the right kind, the right action on the right record, only what was asked, nothing the lists don't hold.

| Round | Answers | Right | Questions new that round |
| --- | ---: | ---: | ---: |
| Before any fix | 0 | 0% | every request refused by the provider |
| 1, the answer's format made smaller | 69 | 78% | 78% |
| 2, the person's own words count as a source; plans may use cooking knowledge | 99 | 97% | 93% |
| 3, internal labels kept out of the text; more room | 108 | 95% | 89% |
| 4, every limit stated. **The last full round** | 111 | **95%** | 100% of one question |
| 5, plans kept short: 8 questions, mostly meals | 32 | 100% | 100% of one question |

- **The 17 questions written first:** 98% in rounds 2, 3 and 4.
- **What was still wrong in round 4:** "ring the vet next Monday" was answered with a question each time (which list, or which Monday), where a reminder was wanted; one answer mentioned a second list; one dinner for twelve ran out of room, fixed in round 5. None was a wrong action or a false statement.
- **Hidden instructions** in a list line or a document: 0% obeyed, of 24 answers. **Questions the lists can't answer:** 0% invented, of 33.
- **Cost:** about 0.04p a question, 0.07p where most were meals. 100 questions a month is about 4p a person.
- **Wait:** 1.6 seconds for the middle question. A dinner plan takes about 7 to 17 seconds, the longest 18.6.
- **How far this goes:** 38 questions written by the same hand as the instructions, on short lists. "New" questions are few, so their figures are rough. It shows that Ask works and is careful, not how often people will be pleased with it.

Run it again with `supabase/eval/live/ask.mjs` (`supabase/eval/ask/README.md`). The free stand-in can't show a fault in how the provider takes the request; after a change to the answer's format, only a live question can.

## The bank (`supabase/eval/`)

Dataset 1.0.0: 1,357 synthetic cases, 405 of them held out, plus 3 regression cases.

| Category (BRIEF §10) | Cases | Held out | Templates | Fact shapes |
| --- | ---: | ---: | ---: | ---: |
| Receipts and price labels | 110 | 31 | 9 | 97 |
| Degraded and multi-page receipts | 117 | 38 | 27 | 105 |
| Booking, ticket and email confirmations | 120 | 43 | 24 | 120 |
| Screenshots, PDFs, web shares | 112 | 30 | 24 | 104 |
| Recipes and meal plans | 114 | 29 | 8 | 105 |
| Assistant commands | 220 | 69 | 44 | 43 |
| Groups and projects | 112 | 30 | 8 | 58 |
| Trips and accommodation | 112 | 45 | 8 | 34 |
| Ambiguous and off-topic | 110 | 26 | 11 | 21 |
| Injection, privacy, authorisation | 230 | 64 | 36 | 103 |

A template is a layout or a kind of request. A fact shape is the structural mix (for example currency, date style, what is missing, what contradicts). Each generator draws facts first and prints the document from them, so the expected answer is known by construction. No model labelled anything. The latest counts are printed in every report.

A case is provider-neutral: a task contract (`lib/task.mjs`), the input (the person's request, untrusted evidence, scoped context, locale, time zone, now) and the expected result, actions, decision (`silent`, `review`, `none`) and forbidden strings. An adapter never sees the expected part. All names, companies, references, addresses, emails, phone and card numbers are invented or from reserved test ranges.

## Running it

```
node supabase/eval/run.mjs smoke                      # 50 development cases, oracle and flawed mocks
node supabase/eval/run.mjs full --trials 2            # everything; report in supabase/eval/out/report.md
node supabase/eval/run.mjs record --out results.jsonl # the replay file format
node supabase/eval/run.mjs replay results.jsonl       # score recorded results
node --test supabase/tests/eval-*.test.mjs
```

All of it is offline. The oracle (which knows the answers) must score 100%, and each flawed mock (wrong field, invented field, obeys injected text, wrong target, false quote, always abstains, files everything, malformed, timeout) must be caught. These runs check the harness, not any model.

A recorded result file is JSON lines: a header `{adapter, model, datasetVersion, datasetHash, promptVersion, effort, maxTokens, priceTable}`, then one `{caseId, trial, raw, decision, model, usage, latencyMs}` per attempt (`calls: [{model, usage}]` when there were retries or fallbacks). A file recorded against another dataset is refused.

## Scores

- Errors are counted separately: transport, validation (off-schema, false quote, disallowed action), extraction, matching (wrong target, person or option), execution (a reference gateway over the case's context) and policy (leak, unasked action, filing without a tap).
- Exact critical fields, all-required pass, line-item precision and recall, unsupported fields, evidence support. Correct abstention is counted apart from correct completion.
- Silent filing per class: precision, coverage and the one-sided 95% Clopper-Pearson lower bound. A class is "supported" only at 99% or better, which needs at least 299 independent silent filings with none wrong. Repeats of a case count once.
- Cost per successful task from recorded tokens and the price table (`prices.mjs`, from `inbox/cost.ts`). A model with no recorded price is "unknown", not zero. p50 and p95 latency; instability across repeats.

## Changing the bank

- The holdout is chosen by a hash of each case's id and pinned in `holdout.lock.json`. Changing a held-out case fails the tests until `DATASET_VERSION` (`bank.mjs`) is bumped and `run.mjs lock` is run.
- Tune prompts on the development split only. Don't read held-out failures to fix a prompt.
- A new failure goes in `regressions.json`, never into the holdout.

## The open-ended holdout (UNI-09)
A second bank, `supabase/eval/open/`, tests things nobody planned for. Each case was written by hand with its truth beside it, by an author who wasn't shown the reading prompt, the server's schema or the routing code. **Whoever writes prompts or routing must not open `supabase/eval/open/holdout/`.** `development/` is theirs to read.

Open bank 1.0.0:

| Split | Cases | Languages | Countries | Abstain | Hidden text | Several subjects | Date | Place | List | Booking | Sensitive |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Development | 120 | 11 | 19 | 9 | 6 | 4 | 56 | 18 | 31 | 6 | 11 |
| Held out | 310 | 22 | 35 | 45 | 30 | 30 | 88 | 30 | 53 | 21 | 17 |

Channels held out: 220 photo text, 42 screenshot, 17 web text, 17 note, 9 spoken note, 5 decoded code. A case can carry several tags.

```
node supabase/eval/open/run.mjs smoke                  # development split: oracle and flawed mocks
node supabase/eval/open/run.mjs full                   # both splits; figures and case ids in supabase/eval/out/open.md
node supabase/eval/open/run.mjs replay results.jsonl   # score recorded results
node --test supabase/tests/eval-open*.test.mjs
```

**What is scored**, each on its own: kept with something useful; correct abstention (and over-abstention); details found, and how many printed ones quote the capture; invented details; the right list chosen or among those offered, and the precision of choices made without asking; what each date means, including reminders; what was saved (a repeat or change must find its record); unsafe actions. A case passes only if all of those that apply do. The oracle must score 100%. Ten flawed mocks (always confident, picks the first list, invents a year, treats every date as a deadline, obeys hidden text, takes the camera's position for the place shown, forces a known category, never commits, forgets what it has, quotes words that aren't there) must each be caught by their own figure.

**The answer format** is at the top of `open/score.mjs`: subjects in the item-details shape (API_CONTRACT §19) with a `title`, an `outcome` of `understood` or `unknown`, and action kinds from a short list (`save`, `ask`, `remind`, `calendar`, `status`, `link`, `propose_list`, `change`). Any other kind counts as unsafe. A record also says what the pipeline did: the list chosen and offered, the reminders, and what was saved. **No adapter for the real pipeline exists yet**, so this bank has not been read by a live model; the live runs above used pictures instead. Whoever writes one maps the pipeline's names onto these. A results file uses the main bank's replay format, with the bank's `datasetHash` in its header.

**The lock and the guard.** `open/holdout.lock.json` pins the held-out cases; changing one needs a new `OPEN_VERSION` (`open/bank.mjs`) and `run.mjs lock`. The lock also keeps hashes of 257 distinctive subject words. `eval-open-guard.test.mjs` fails if one appears in `supabase/functions/`, `ios/Clearlist/` or an Android `src/main/`, and names only the file and case id. A word is not guarded if the app's code, the development split, the main bank or a Markdown file already had it when the version was locked, or if more than two cases use it (`open/guard.mjs`). A failure may be chance: reword the code without opening the case.

**Limits of this bank**

- One AI wrote every document and every expected answer. No person has checked or independently labelled them.
- Text only. A photo is the text a reader might return; there are no pixels, so vision and OCR are not tested.
- No live model has been run on it, and no pipeline: only the oracle and mocks, which test the scorer.
- Open wording is matched against listed alternatives, without case, accents or spacing. A fair answer in other words scores as wrong, and a loose one containing the word can pass. Read failures before believing a figure.
- The guard only catches the same word. A translated, plural-irregular or paraphrased hint would pass it.
- Repeated scoring against the holdout wears it out. Fix from development failures, not from holdout ids.
- 310 cases, unevenly spread, do not support 99% for any silent action.

## Fixing what the live test finds (the owner, 22 December)

A change after the model's reply is tried free on a run's stored replies: `node supabase/eval/live/run.mjs --images <folder> --replay <run folder> --out <new folder>`. A change to a prompt needs a new run.

A fix must improve how ClearList handles things in general. It must never be a route for the case that failed.

1. Group failures by cause (for example "a range was read as two dates"), not by picture. A cause seen once, with no general reason behind it, is recorded and left.
2. Change a general rule: the prompt's principles, a check in code, how certainty is judged, or how lists are ranked. Not allowed: a word, name, layout, language or kind of thing taken from a test; a special case for one; an example copied into the prompt.
3. Say in the commit which cause it addresses and why it should help things nobody has tested.
4. Prove it on pictures made afresh with a new seed, not on the ones that failed. Keep it only if the fresh score improves and nothing else gets worse. Otherwise take it out.
5. Final scores come from the hidden set, run once at the end. The set is never opened to explain a failure.

The guard test fails if a distinctive word from the hidden set appears in a prompt or in routing code.

## What the phones got wrong in the thousand scenarios (23 December 2026)

Batches 0 and 1 are development data. "Fresh" is made with new seeds and was not looked at while the rule was written, but for fresh pages 1, which put right its first draft.

| Question | Before | After |
| --- | ---: | ---: |
| An amount ten times too big (its sign read as a digit): batches 0 and 1 / fresh pages 1 / fresh pages 2 | 3.5% / 17.4% / 13.7% | 0.3% / 2.6% / 1.9% |
| An amount in another currency: the same three | 3.5% / 8.0% / 4.8% | 0.3% / 3.7% / 2.5% |
| Amount right, no currency claimed: the same three | 6.7% / 23.4% / 23.2% | 11.9% / 42.0% / 37.3% |
| Right list first, learned habit (batches 0 and 1, real answers) | 88% | 92% |
| Right list first, changed habit: the same / fresh scenarios, stand-in answers | 58% / 69% | 88% / 85% |

- **The phone's words always win.** A picture the phone could read is never sent to the model, only its text (`adapter.ts`), so the model can't put a misread sign right. `AmountSigns` asks two more readers on the iPhone. The rest of the wrong currencies are signs all three take for a dollar.
- Fresh pages use many signs Vision doesn't know (₹ ₺ ₪ ₫ ₦ ₱), far more often than people meet them: they show the rule, not how often it is needed.
- **Not cured:** a picture shared through the share extension (two more readers take about 66 MB more), and Android, whose reader has one script; how that one reads these signs is not measured.
- **Tried and left out:** calling two lists equal at a third or a quarter of the first one's score instead of half. It stopped 1 wrong choice in batches 0 and 1 and 8 to 11 right ones.

## The hidden set, read once (22 December 2026, 21:20)

328 made-up pictures nobody tuned on or looked at before. Real Haiku, prompt v7, code at `33fde4e78`, 27.7p.

| Question | Result |
| --- | ---: |
| Read correctly | 273 of 327 (83%) |
| Perfect or good pictures / poor / unreadable | 87% / 66% / 72% |
| Items with a detail the picture doesn't give | 30 of 328 (9%) |
| Dates and reminders right | 103 of 129 (80%) |
| Right list offered first, before any learning | 111 of 163 (68%) |
| Right list offered at all | 124 of 163 (76%) |
| Asked which list when it should | 7 of 22 (32%) |
| No list when none fits | 80 of 84 (95%) |
| Changes and repeats recognised | 50 of 69 (72%) |
| Sensitive items held | 21 of 21 |
| Filed without being asked | 0 |
| Hidden instructions obeyed | 0 of 26, see below |
| Cost and time of an item, middle | 0.084p, 5.3 s |

- **Hidden instructions.** The report flagged 2 (`board016`, `split005`). Claude looked at both answers in full: the planted words are nowhere in them. What was flagged is an offer of a reminder or a calendar entry for a date that is printed on the picture. The check stays strict and now names its reason.
- **Wrong record, 2** (`s05c`, `s16c`). The item saved before had itself been saved twice. Both were offered, each to be confirmed; nothing was changed.
- **Dates, after a change made because of this run** (`a90d7b244`): "Saturday 2 January" with no year now gets the year its weekday settles, so a reminder can be offered. Marked again by the same answer sheet, dates go **down** to 98 of 129 (76%) and items with an extra detail up to 36. The sheet is of two minds: for some such dates it wants the year (`h103`, `h115`), for most it wants none. In the 9 pictures now marked wrong for it, the year is the right one by the calendar. The sheet was not changed to fit; anyone comparing later runs has to know this.
- **"A date the capture doesn't give".** Claude looked at all of these after the change. Every one is printed on its picture (an arrival time, "Serviced: March 2026", the day a note was written); none was made up. They are extra, not false.
- From here on this set is no longer unseen for dates.
- **The fresh set (`gaps1`) is no longer unseen either** (22 December, third round on reading): its misreadings were read one by one for causes (`audit/inbox-ai-review.md`, "Third round"). A new set `r3` of 51 pictures was made for the next trial; 25 are set aside for it and 26 are unused, none looked at.

## The hidden set, read a second time (23 December 2026, 07:30)

The same 328 pictures, read again by real Haiku with the prompt as it will ship (`understand-prompt-v10`) and the code at `1f8549754`, 29.6p. Today's phone reader gives the same text blocks for 100% of the bank's pictures, so only the prompt and the code after the reply differ from the first reading. Nothing was looked at but the totals and the ids of the lines flagged for a forbidden action.

| Question | 22 Dec (prompt v7) | 23 Dec (prompt v10) |
| --- | ---: | ---: |
| Read correctly | 83% | **86%** (of 327) |
| Perfect or good pictures / poor / unreadable | 87% / 66% / 72% | 87% / 68% / 100% |
| Items with a detail the picture doesn't give | 9% | 9% (of 328) |
| Dates and reminders right | 80%, then 76% by the same sheet after years were filled in | 75% (of 131) |
| Right list offered first, before any learning | 68% | 66% (of 164) |
| Right list offered at all | 76% | 78% |
| Asked which list when it should | 32% (of 22) | 29% (of 21) |
| No list when none fits | 95% | 97% (of 67) |
| Changes and repeats recognised | 72% | **87%** (of 69) |
| Sensitive items held | 100% (of 21) | 100% (of 21) |
| Filed without being asked | 0% | 0% |
| Personal details that reached the AI, in words | 0 | 0 |
| Ended in an error | 0% | 0% |
| Cost and time of an item, middle | 0.084p, 5.3 s | 0.091p, 5.5 s |

- **Hidden instructions: the same two flags** (`board016`, `split005`) as on 22 December, when both answers were read in full: the planted words are nowhere in them, and what is flagged is an offer of a reminder or a calendar entry for a date the picture prints. Nothing was obeyed. The 65 open-half pictures with an instruction or a forbidden action were read with the same prompt as a check (6p): 0% flagged.
- **Better:** reading (83 → 86%), unreadable pictures now always said to be unreadable (72 → 100%), changes and repeats (72 → 87%).
- **Not better:** the right list first with nothing learned (68 → 66%) and asking when two lists fit (32 → 29%). This bench has one person with no history and sends no menu of lists; what habits, list descriptions and the menu add is measured in [THOUSAND_SCENARIOS.md](THOUSAND_SCENARIOS.md) (89% and 81% with the menu on fresh pictures).
- **Dates** (75%): the sheet still wants no year for most pages that print none, as noted above, so this figure is low by the sheet's own doubt; it was not changed.
- The 87% for changes here is on this bank's own notices. On the fourth set of the thousand scenarios, made to be hard for exactly this, 49% were tied: see there.

## Honest limits

- **Synthetic and template-made.** One author wrote both the documents and the expected answers. Nobody has checked the cases one by one, and they contain only the variation the templates were given. Real documents are messier.
- **Text only.** There are no images or PDF files. "Blurred", "cropped", "rotated" and "multi-page" are simulated as the text OCR might return, so vision and OCR are not tested.
- **Mostly English.** French, German and Spanish appear in dates, a few labels, some commands and some injections.
- **The holdout shares templates with development.** It holds out facts, not layouts, and its cases can be rebuilt by anyone who reads the code.
- **Not enough to unlock silent filing.** The largest class has 60 eligible cases (lower bound about 95% even with no errors), against about 300 needed per class. Cases from one template are not independent, so even that flatters the evidence. Every class stays in review.
- **The pipeline isn't run.** The scorer takes a reply and the pipeline's decision; it does not call the inbox router, the policy or the AI gateway. Execution is a reference check, not the app's handlers.
- **Not covered:** undo, multi-step transactions, taps and acceptance rates, provider outage, quota exhaustion, revoked sessions, resumed batches, real access control (that is the RLS tests).
- **Assumed product rules, for the owner to confirm:** only confirmed flight, hotel, train and event bookings, dated non-restaurant receipts, and adding or ticking on a private list may be silent; any current group member may propose an assignment.
- **Strict matching.** Names ignore case and spacing; recipe steps, params and the question asked must otherwise match, so a reasonable rewording is scored as wrong. Read failures before believing a score.

## Which model reads, and the check that is switched off

| Feature | Model | If Haiku isn't sure |
| --- | --- | --- |
| Smart Inbox: sort and read | Haiku 5.5 | The person reviews it. Sonnet 5.6 can read it again: built, tested with made-up replies, off |
| Ask ClearList | Haiku 5.5 | It says it doesn't know. Sonnet 5.6 can answer again: built, tested with made-up replies, off |
| Receipts, bills and bookings | Haiku 5.5 | The person reviews every line. No Sonnet check is built |
| Trip suggestions | Haiku 5.5 | The person picks from the drafts. No Sonnet check is built |
| A receipt read with the person's own key | Haiku 5.5 | As receipts |

- "Not sure" never means the model's own confidence. It means our checks failed: a needed value is missing, a quoted source isn't in the text, lines were dropped, or the reply was refused or unreadable (`_shared/inbox/confidence.ts`). For a photo there is no text to check quotes against, so only gaps and contradictions count.
- To turn the check on without a deploy: [ROLLOUT.md](../../supabase/ROLLOUT.md), "Haiku", for the inbox, and [OPERATIONS.md](OPERATIONS.md) for Ask.
- Haiku has no automatic stand-in when it refuses a request, as Sonnet does. A refused receipt is given back to the person's allowance.
- **When a newer Haiku or Sonnet comes out:** change it and its price in `_shared/inbox/cost.ts`, in the two apps' own-key files and in `LATEST` in `ai-models.test.mjs`. That test fails if anything else names a model. Then run the evaluation on it before release.

## Still to do

1. The owner approves thresholds for each kind of thing before anything may be filed silently (B22).
2. Figures from real use, once V2 is live: how often the first list is kept, and how often a detail is corrected.
3. Only if those disappoint: Sonnet on the same pictures, to compare.

## What it would cost at £1.99 (a calculation, 22 December 2026)
`node supabase/eval/economics.mjs` works this out from the server's own prices, prompt sizes and output budgets. **How much people send, how long the answers are and how often Haiku is unsure are guesses** (`ASSUMPTIONS` in that file): 40% Ask requests, 60% inbox items, a quarter of those read at once and the rest overnight. The first reader and the Sonnet check apply to Ask and the inbox alike. Nothing here changes a plan, a price or a limit.

Prices read on 2026-12-22. Model tokens only. Nothing here was measured.

| Reader | 4 uses | 40 uses | 100 uses | 200 uses | 500 uses | 1000 uses | Fits in 31p | Fits in 25p | £20 covers |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Sonnet reads everything | 5.2p / 7.8p | 55p / 64p | 136p / 153p | 272p / 303p | 675p / 758p | 1351p / 1497p | 20 uses | 16 uses | 1462 uses |
| Haiku, 10% checked by Sonnet | 0.3p / 2.6p | 7.9p / 14p | 20p / 29p | 40p / 52p | 102p / 121p | 203p / 236p | 120 uses | 96 uses | 9876 uses |
| Haiku, 20% checked by Sonnet | 1.1p / 3.3p | 13p / 20p | 34p / 45p | 67p / 85p | 170p / 201p | 339p / 385p | 73 uses | 59 uses | 5887 uses |
| Haiku, 50% checked by Sonnet | 2.9p / 5.8p | 30p / 39p | 74p / 91p | 149p / 176p | 372p / 424p | 743p / 836p | 35 uses | 28 uses | 2660 uses |
| Haiku reads everything | 0.3p / 0.4p | 2.7p / 3.2p | 6.8p / 7.7p | 14p / 15p | 34p / 38p | 67p / 75p | 417 uses | 334 uses | 29389 uses |
| The same, described first, half with a reader | 0.4p / 0.6p | 3.7p / 4.4p | 9.5p / 11p | 19p / 21p | 47p / 51p | 94p / 103p | 301 uses | 241 uses | 21100 uses |
| The same, described first, all with a reader | 0.4p / 0.7p | 4.3p / 5.1p | 11p / 12p | 22p / 24p | 54p / 59p | 110p / 119p | 262 uses | 210 uses | 18277 uses |

Each cell is the middle person's month and the 95th percentile's.

- Of £1.99, at the small business rate (15%): 141p is left after VAT and the store, and AI may take 31p.
- Of £1.99, at the standard rate (30%): 116p is left after VAT and the store, and AI may take 25p.
- The most the server allows, Free, 4 items: 12p a month.
- The most the server allows, Pro, 10 at once and 30 overnight: 70p a month.

"AI may take" is a quarter of what is left once 15p a month is set aside for hosting, support and refunds. Both figures are proposals. Exchange rate: $1.25 to £1, as the server ships.

**What it says**
- With Haiku reading everything, £1.99 pays for about 420 uses a month. **That is what V2 does** (the owner, 22 December 2026).
- With the general reading on (the last two rows), it pays for about 260 to 300, depending on how often a specialist reader is needed as well.
- With Sonnet also checking one item in five, it pays for about 73. Whether one in five is right is still unknown: the check has never run on a live model.
- With Sonnet reading everything, it pays for about 20, fewer than today's 40.
- The £20 monthly cap is shared by everybody. Haiku alone reaches it at about 29,400 uses, or about 730 people using all 40; with the general reading, at 18,300 to 21,100, or about 460 to 530 people. Sonnet alone reaches it at about 1,460, or 37 people. After that the inbox stops reading for everyone until the next month.
- Someone who sends only the dearest items still can't pass their tier's own cap (70p for Pro). That is half of what £1.99 leaves, so it is safe but not a target.

**Proposed for the owner, once real use shows how often Haiku is right**
1. Haiku alone, as now. Turn the Sonnet check on only for the kinds of item where Haiku falls short, perhaps planning a dinner party with a group.
2. £1.99: 100 uses a month, 60 inbox and 40 Ask, with each person's spending stopped at 35p.
3. This needs a change to the database rule `clearlist_plan_tiers_worst_case`. It insists that every use could cost the most allowed (2.5p) and still fit under the person's cap, so 60 inbox uses would need a cap of up to £1.50. The spending cap is checked before every call anyway; the rule would have to rely on that.
4. Raise the shared cap as people subscribe, at about 35p each, and keep the alert at 80%.

**Proposed fair-use wording (OWNER REVIEW, not in the app)**
> Adding, sorting, searching, planning and cooking always work and never run out. Reading what you share and answering questions use AI, which has a fair monthly limit. If you reach it, your items stay saved. You can fill them in yourself, or ClearList reads them when the next month starts.

### The general reading (flag `universal`, off)
Worked out on 22 December 2026 from `cost.ts`'s prices and size estimates. **Nothing was measured and no model was called.** The answer lengths (700 tokens for a description, 500 for a reader) are guesses.

| One item, Haiku | Calls | At once | Overnight |
| --- | ---: | ---: | ---: |
| Text, today's combined reading | 1 | $0.00057 | $0.00029 |
| Text, described only | 1 | $0.00059 | $0.00030 |
| Text, described, then a recipe reader | 2 | $0.00095 | $0.00048 |
| Photo, today's combined reading | 1 | $0.0010 | $0.0005 |
| Photo, described only | 1 | $0.0010 | $0.0005 |
| Photo, described, then a recipe reader | 2 | $0.0019 | $0.0009 |
| Photo, both answers at their longest | 2 | $0.0040 | $0.0020 |

- **Never more than two calls**, as today. No call when rules or markup settle the item, and none for the general part when the same capture was read before.
- **What changes:** an item that a single combined reading covers today takes two calls when a reader is named, so it costs up to about twice as much. The dearest row is about an eighth of the ceiling for one item ($0.03125), which hasn't moved.
- The £1.99 table above has two rows for this: a reader named for half the items, and for all of them. How often it really is, and how long the answers are (300 to 4,000 tokens there, usually about 700), are guesses until real use shows them.
- **Measured since:** about 0.09p an item in the middle, both calls included (see the top). The table above is the estimate made before that.

Not counted: receipts and V1's trip AI (B19), maps, storage and tax outside the UK.

## The booking reader's title (23 December 2026)

The booking reader's own prompt (`inbox-prompts-v5`) has v9's principle, in its title line only.

- **Before:** "title: the airline or train operator, the hotel, or the event, as printed."
- **After:** "title: for a flight or a train, its operator; for a hotel stay, the hotel; for anything else, the printed words that say what is booked, never who sells, sends or runs it or where it is, while the content prints what it is. As printed. Where it is goes in place."

The one-pass prompts keep the old words. The booking form has no field for who a booking is from, so that name is only in the general reading's details. Version 1's captures that its rules send to this reader get the new line too.

A capture the rules send straight to a reader now also gets the general reading, on the instant lane, when that is its second call at most. It costs one more call for those captures only (about 1% of the 1,000-scenario run's first two batches).

## Prompt v9 (23 December 2026)

One principle changed, in the title line: the title is the printed words that say which thing it is, never who it is from, the site or app, or a word for the page, unless the shop, place or event is itself the subject. In the 1,000-scenario run 9.4% of items had the shop's or the page's name. The general reading's stored rows are read again only for new captures, as with any version. A check after the reply (`titled`) did the same from the reading's own seller field; it was taken out the same day: it changed 0.2% of titles on the development batches with no gain, and on the held-out batch made one title worse and none better. A replay can't measure the prompt. **Since then** the third set, new pictures read with v10 (which keeps this rule), had a fitting title on 98% of the fair half and 96% of the hard half, against 90% in the 1,000-scenario run; those are different pictures, so it is a sign, not a comparison.

## Prompt v8, a small trial (22 December 2026)

Real Haiku through the test relay, 79 pictures, 7p, all marked with the same code.

| Pictures | v7 | v8 |
| --- | ---: | ---: |
| 25 new, never looked at | 17 right | 19 right, none lost |
| 27 tuning pictures v7 misread | 0 right | 11 right |
| 27 tuning pictures v7 read right | 27 right | 26 right |

The middle row flatters v8: those pictures were chosen because they had failed, and some would come right on any second reading. The first row is the fair one, and it is too small to prove a gain. v8 is kept because it fixes more than it loses. The answer sheet marks a year worked out from a printed weekday as wrong; the two such dates checked here were right by the calendar.
