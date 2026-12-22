# ClearList V2: model evaluation

**No live model has been called for V2.** There are no measured accuracy, cost or latency figures. Live tests need the owner's spend cap (BLOCKERS B1), and there is no live adapter.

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

## Still to do before a model is chosen

1. Owner-approved spend cap, then a reviewed live adapter that records to the replay format.
2. Baseline on the current Sonnet, then candidates, with repeated trials on the same cases.
3. Owner approves thresholds per class from the baseline.

Results go here with the model id, settings, dataset version, exact runs, scores by category, and measured cost and latency.

## What it would cost at £1.99 (a calculation, 22 December 2026)
`node supabase/eval/economics.mjs` works this out from the server's own prices, prompt sizes and output budgets. **How much people send, how long the answers are and how often Haiku is unsure are guesses** (`ASSUMPTIONS` in that file): 40% Ask requests, 60% inbox items, a quarter of those read at once and the rest overnight. Ask always uses Haiku. Nothing here changes a plan, a price or a limit.

Prices read on 2026-12-17. Model tokens only. Nothing here was measured.

| Reader | 4 uses | 40 uses | 100 uses | 200 uses | 500 uses | 1000 uses | Fits in 31p | Fits in 25p | £20 covers |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Sonnet reads everything (today) | 2.6p / 5.6p | 29p / 38p | 72p / 86p | 145p / 167p | 359p / 399p | 726p / 792p | 37 uses | 30 uses | 2751 uses |
| Haiku, 10% checked by Sonnet | 0.3p / 2.0p | 5.2p / 8.9p | 13p / 19p | 27p / 35p | 68p / 80p | 138p / 159p | 181 uses | 145 uses | 14699 uses |
| Haiku, 20% checked by Sonnet | 0.3p / 2.4p | 7.9p / 13p | 21p / 27p | 41p / 53p | 103p / 122p | 205p / 234p | 117 uses | 94 uses | 9653 uses |
| Haiku, 50% checked by Sonnet | 1.3p / 4.1p | 16p / 24p | 41p / 52p | 83p / 98p | 208p / 237p | 412p / 457p | 64 uses | 51 uses | 4826 uses |
| Haiku reads everything | 0.3p / 0.4p | 2.7p / 3.1p | 6.8p / 7.6p | 13p / 15p | 33p / 37p | 67p / 74p | 422 uses | 338 uses | 29605 uses |

Each cell is the middle person's month and the 95th percentile's.

- Of £1.99, at the small business rate (15%): 141p is left after VAT and the store, and AI may take 31p.
- Of £1.99, at the standard rate (30%): 116p is left after VAT and the store, and AI may take 25p.
- The most the server allows, Free, 4 items: 12p a month.
- The most the server allows, Pro, 10 at once and 30 overnight: 70p a month.

"AI may take" is a quarter of what is left once 15p a month is set aside for hosting, support and refunds. Both figures are proposals. Exchange rate: $1.25 to £1, as the server ships.

**What it says**
- With Sonnet reading everything, as today, £1.99 pays for about today's 40 uses and no more.
- With Haiku first and Sonnet checking one item in five, it pays for about 100. Whether one in five is right is unknown until B1.
- The £20 monthly cap is shared by everybody. With Sonnet it is reached at about 2,750 uses, or about 70 people using all 40. After that the inbox stops reading for everyone until the next month.
- Someone who sends only the dearest items still can't pass their tier's own cap (70p for Pro). That is half of what £1.99 leaves, so it is safe but not a target.

**Proposed for the owner, only after B1 confirms the share Sonnet has to check**
1. Haiku first, with Sonnet when unsure.
2. £1.99: 100 uses a month, 60 inbox and 40 Ask, with each person's spending stopped at 35p.
3. This needs a change to the database rule `clearlist_plan_tiers_worst_case`. It insists that every use could cost the most allowed (2.5p) and still fit under the person's cap, so 60 inbox uses would need a cap of up to £1.50. The spending cap is checked before every call anyway; the rule would have to rely on that.
4. Raise the shared cap as people subscribe, at about 35p each, and keep the alert at 80%.

**Proposed fair-use wording (OWNER REVIEW, not in the app)**
> Adding, sorting, searching, planning and cooking always work and never run out. Reading what you share and answering questions use AI, which has a fair monthly limit. If you reach it, your items stay saved. You can fill them in yourself, or ClearList reads them when the next month starts.

Not counted: receipts and V1's trip AI (B19), maps, storage and tax outside the UK.
