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
