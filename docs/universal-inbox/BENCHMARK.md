# Smart Inbox benchmark (S2-15)

> **SIMULATED, not measured: needs the live run (B4).** Every number below comes from hand-written replies run through the real router, adapters and policy. Token counts are local estimates (about 4 bytes a token) and the replies are what a careful model would return, not what any model returned. Nothing here is a measurement of Sonnet 5.5 or Haiku 5.5. The live run needs the owner's budget approval (BLOCKERS B4).

## Method

- **Fixtures:** 16 synthetic, de-identified documents in `supabase/bench/fixtures/` (a flight as text and as a PDF-text sidecar, hotel, train, event, amended and cancelled bookings, a noisy grocery receipt, a restaurant receipt, a multi-page receipt, a handwritten-style receipt with messy OCR, a recipe with and without JSON-LD, a plain link, a shopping list and an unknown document). Each has expected fields (`manifest.json`). No real person, confirmation number or address appears.
- **Pipeline:** the real `routeImport` (instant lane) and `routeOvernight` / `resumeOvernight` (overnight lane, a Message Batches round trip), the real adapters (`ALL_ADAPTERS`), validation (`schemas.ts`) and policy (`decide`). The policy is run with every gate open (opted in, `auto_file` on, threshold met) to show what it WOULD do once auto-filing is enabled (D6); today it never auto-files.
- **Replies:** simulated: `replies.json`, hand-written. Input tokens are the client's typical estimate, output tokens are estimated from the reply length.
- **Prices:** `cost.ts` `MODEL_CATALOG`, read 2026-12-17 (claude-api skill, 'Current Models' table (cached 2026-10-06) and shared/models.md; Message Batches bill 50% of every token (shared/cost-optimization.md §2.5); Sonnet 5.5's server-side fallback re-runs cyber and frontier_llm refusals on Claude Sonnet 5 (shared/model-migration.md, Migrating to Claude Sonnet 5.5)). Batch calls bill half. Pence use an illustrative $1.25 per £1 (D4 sets the real rate).
- **Precision** is the share of the fields the pipeline printed that equal the expected value; **coverage** is the share of the expected fields it printed correctly. An abstained field lowers coverage, never precision. n/a means nothing was printed.
- **Retries** are repeat calls for the same task and role; **escalated** means a stronger model was called after a validation failure (none is configured in the default Sonnet-only set).
- **Image tokens** are 0 throughout: no fixture sends an image (receipts reach the server as on-device OCR text or a PDF-text sidecar). A real image costs about 5,000 tokens (cost.ts estimate).
- **Mode label:** SIMULATED, not measured: needs the live run (B4)

## Results by type, instant lane, Sonnet 5.5 only (SIMULATED, not measured: needs the live run (B4))

| fixture | path | calls | in tok | out tok | img tok | retry | esc | batch | cost | precision | coverage | abstained | policy | ideal |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| flight (flight) | model | 1 | 1174 | 180 | 0 | 0 | no | no | 0.332p | 100% | 100% | no | auto-file | auto |
| flight-pdf (flight (PDF text sidecar)) | model | 2 | 1971 | 225 | 0 | 0 | no | no | 0.495p | 100% | 100% | no | auto-file | auto |
| hotel (hotel) | model | 1 | 1167 | 185 | 0 | 0 | no | no | 0.335p | 100% | 100% | no | auto-file | auto |
| train (train) | model | 1 | 1143 | 165 | 0 | 0 | no | no | 0.315p | 100% | 100% | no | auto-file | auto |
| event (event ticket) | model | 1 | 1159 | 160 | 0 | 0 | no | no | 0.313p | 100% | 100% | no | auto-file | auto |
| amended (amended booking) | model | 1 | 1174 | 180 | 0 | 0 | no | no | 0.332p | 100% | 100% | no | auto-file | review |
| cancelled (cancelled booking) | model | 1 | 1525 | 50 | 0 | 0 | no | no | 0.284p | n/a | n/a | yes | review (no_action) | review |
| grocery (grocery receipt (noisy OCR)) | model | 1 | 1244 | 205 | 0 | 0 | no | no | 0.363p | 100% | 100% | no | auto-file | auto |
| restaurant (restaurant receipt) | model | 1 | 1621 | 262 | 0 | 0 | no | no | 0.469p | 100% | 100% | no | review (split) | review |
| multipage (multi-page receipt) | model | 1 | 1598 | 191 | 0 | 0 | no | no | 0.408p | 100% | 100% | no | auto-file | auto |
| handwritten (handwritten-style receipt (messy OCR)) | model | 2 | 2011 | 208 | 0 | 0 | no | no | 0.488p | n/a | 0% | yes | review (validation_failed, no_action) | review |
| recipe-jsonld (recipe page (JSON-LD)) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 100% | 100% | no | auto-file | auto |
| recipe-text (recipe page (no JSON-LD)) | model | 1 | 693 | 129 | 0 | 0 | no | no | 0.214p | 100% | 100% | no | review (recipe_not_structured) | review |
| plain-link (plain link) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 100% | 100% | no | review (link_needs_list) | review |
| shopping-list (shopping list) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 0% | n/a | no | review (list_needs_target) | review |
| unknown (unknown document) | model | 1 | 810 | 45 | 0 | 0 | no | no | 0.166p | n/a | n/a | yes | review (no_action) | review |

## Results by type, overnight lane (batch), Sonnet 5.5 only (SIMULATED, not measured: needs the live run (B4))

| fixture | path | calls | in tok | out tok | img tok | retry | esc | batch | cost | precision | coverage | abstained | policy | ideal |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| flight (flight) | model | 1 | 1174 | 180 | 0 | 0 | no | yes | 0.166p | 100% | 100% | no | auto-file | auto |
| flight-pdf (flight (PDF text sidecar)) | model | 2 | 1971 | 225 | 0 | 0 | no | yes | 0.335p | 100% | 100% | no | auto-file | auto |
| hotel (hotel) | model | 1 | 1167 | 185 | 0 | 0 | no | yes | 0.167p | 100% | 100% | no | auto-file | auto |
| train (train) | model | 1 | 1143 | 165 | 0 | 0 | no | yes | 0.157p | 100% | 100% | no | auto-file | auto |
| event (event ticket) | model | 1 | 1159 | 160 | 0 | 0 | no | yes | 0.157p | 100% | 100% | no | auto-file | auto |
| amended (amended booking) | model | 1 | 1174 | 180 | 0 | 0 | no | yes | 0.166p | 100% | 100% | no | auto-file | review |
| cancelled (cancelled booking) | model | 1 | 1525 | 50 | 0 | 0 | no | yes | 0.142p | n/a | n/a | yes | review (no_action) | review |
| grocery (grocery receipt (noisy OCR)) | model | 1 | 1244 | 205 | 0 | 0 | no | yes | 0.182p | 100% | 100% | no | auto-file | auto |
| restaurant (restaurant receipt) | model | 1 | 1621 | 262 | 0 | 0 | no | yes | 0.234p | 100% | 100% | no | review (split) | review |
| multipage (multi-page receipt) | model | 1 | 1598 | 191 | 0 | 0 | no | yes | 0.204p | 100% | 100% | no | auto-file | auto |
| handwritten (handwritten-style receipt (messy OCR)) | model | 2 | 2011 | 208 | 0 | 0 | no | yes | 0.327p | n/a | 0% | yes | review (validation_failed, no_action) | review |
| recipe-jsonld (recipe page (JSON-LD)) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 100% | 100% | no | auto-file | auto |
| recipe-text (recipe page (no JSON-LD)) | model | 1 | 693 | 129 | 0 | 0 | no | yes | 0.107p | 100% | 100% | no | review (recipe_not_structured) | review |
| plain-link (plain link) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 100% | 100% | no | review (link_needs_list) | review |
| shopping-list (shopping list) | deterministic | 0 | 0 | 0 | 0 | 0 | no | no | 0.000p | 0% | n/a | no | review (list_needs_target) | review |
| unknown (unknown document) | model | 1 | 810 | 45 | 0 | 0 | no | no | 0.166p | n/a | n/a | yes | review (no_action) | review |

## What the pipeline did, per type (pipeline behaviour, not reply quality)

- **amended** (amended booking): status extracted/extracted; policy auto; ideal review; later work: S2-03 (matching an amendment to the earlier booking); auto-filed an item that should go to review.
- **shopping-list** (shopping list): status extracted/deterministic; policy review (list_needs_target); ideal review; domain shopping_list, expected unknown; wrong or unexpected fields: title="Shopping" (not expected); items[0].name="milk" (not expected); items[1].name="eggs" (not expected); items[2].name="bread" (not expected); items[3].name="bananas" (not expected); items[4].name="washing up liquid" (not expected).

Ended where they should (14): flight, flight-pdf, hotel, train, event, cancelled (abstained), grocery, restaurant, multipage, handwritten (abstained), recipe-jsonld, recipe-text, plain-link, unknown (abstained).

Notes (pipeline behaviour, which is real even in a simulated run):
- One-pass classification (S2-09): 3 of 16 fixtures the rules could not settle were read and classified in one call, with the prompt of the domain the rules guessed (cancelled, restaurant, multipage). 3 still needed a classifying call first (flight-pdf, handwritten, unknown): the rules saw no domain word in them, or two domains equally, so only a minimal excerpt went to the classifier.
- An amended booking is auto-filed as a NEW plan today, because nothing can tell it replaces the earlier booking until S2-03. Keep amended and cancelled bookings out of auto-filing until then.
- A restaurant bill with a service charge now adds up (S2-09: service, tip, tax, fee, discount and rounding lines count when each is printed), so it is no longer sent to review for summing wrong. It goes to review as a split, as every restaurant bill does: a personal expense plus a draft split, once S2-10 wires them.

## One-pass classification (S2-09): one call instead of two (SIMULATED, not measured: needs the live run (B4))

When the rules can't settle the domain but one domain has more of its words than any other, the router now classifies and extracts in one call, with that domain's prompt only, if the whole text fits the task ceiling (2.5p instant, 1.25p overnight). The model confirms the domain or names another, which a second call reads. Otherwise (no guess, a tie, or no fit) it classifies a minimal excerpt first and then uses the domain's own prompt, as before. Same fixtures, same replies, the router as before (two passes) and now:

| fixture | lane | calls before | cost before | calls now | cost now | change |
| --- | --- | --- | --- | --- | --- | --- |
| cancelled (cancelled booking) | instant | 2 | 0.382p | 1 | 0.284p | -0.098p |
| restaurant (restaurant receipt) | instant | 2 | 0.562p | 1 | 0.469p | -0.093p |
| multipage (multi-page receipt) | instant | 2 | 0.497p | 1 | 0.408p | -0.088p |
| cancelled (cancelled booking) | overnight | 2 | 0.278p | 1 | 0.142p | -0.136p |
| restaurant (restaurant receipt) | overnight | 2 | 0.367p | 1 | 0.234p | -0.132p |
| multipage (multi-page receipt) | overnight | 2 | 0.332p | 1 | 0.204p | -0.128p |

- instant: these 3 fixtures cost 1.44p before and 1.16p now (-19%).
- overnight: these 3 fixtures cost 0.977p before and 0.581p now (-41%).
- Mean simulated cost per charged task across all fixtures: instant 0.376p before, 0.358p now; overnight 0.214p before, 0.188p now. Every call stays under its ceiling: the cost guard refuses one before it could pass it.
- A guess the model doesn't confirm costs a second call, and an item that turns out to be unknown costs a full extraction prompt instead of an excerpt classification; texts with no domain word, or a tie, stay on the excerpt path, which keeps that rare.

## Monthly cost model against 70p (SIMULATED, not measured: needs the live run (B4))

Pro is planned at £0.99 a month, which leaves about 70p after VAT and Apple's cut. A typical user does 20 tasks a month; the worst case is 40, of which 10 are instant and 30 overnight. The ceilings are 2.5p per instant task and 1.25p per overnight task. A task is a model extraction that produced a draft (D2); deterministic imports cost nothing. The typical month uses the worst case's 1:3 instant to overnight mix (5 instant, 15 overnight).

### Sonnet 5.5 for everything (the owner's plan, D5)

| scenario | per instant task | per overnight task | typical month (20) | worst month (40) | vs 70p |
| --- | --- | --- | --- | --- | --- |
| fixture size (simulated tokens) | 0.358p | 0.188p | 4.60p | 9.20p | worst-case 60.80p under |
| plan-sized task (8k in, 1.5k out) | 2.48p | 1.24p | 31.00p | 62.00p | worst-case 8.00p under |
| every task at its ceiling | 2.50p | 1.25p | 31.25p | 62.50p | worst-case 7.50p under |

claude-sonnet-5-5: standard $2 in / $10 out per MTok; batch half. At the ceilings the worst month is 62.50p, which is the hard upper bound the cost guard enforces (every call is refused before it could pass its ceiling), so the worst case cannot exceed it whatever the model returns.

### Haiku 5.5 first, Sonnet 5.5 on a validation failure (the alternative)

| scenario | per instant task | per overnight task | typical month (20) | worst month (40) | vs 70p |
| --- | --- | --- | --- | --- | --- |
| fixture size (simulated tokens) | 0.035p | 0.026p | 0.562p | 1.12p | worst-case 68.88p under |
| plan-sized task (8k in, 1.5k out) | 0.124p | 0.062p | 1.55p | 3.10p | worst-case 66.90p under |
| every task at its ceiling | 2.50p | 1.25p | 31.25p | 62.50p | worst-case 7.50p under |

claude-haiku-5-5: standard $0.1 in / $0.5 out per MTok; batch half. At the ceilings the worst month is 62.50p, which is the hard upper bound the cost guard enforces (every call is refused before it could pass its ceiling), so the worst case cannot exceed it whatever the model returns.

> SIMULATED, not measured: needs the live run (B4). The fixtures are short, so the "fixture size" row understates real documents; the "plan-sized" row (8,000 input tokens and 1,500 output tokens, the plan's own sizing) is the better guide until the live run measures real token counts and the retry and escalation rates.

## Proposed conservative auto-filing thresholds

Proposals for the owner, to be validated by the live run (B4) before D6 turns auto-filing on. No number below is measured.

An item is auto-filed only if ALL of these hold (the policy already enforces the first group):
- Policy gates: the user opted in, the `auto_file` flag is on, not sensitive, no flag, validation level `verified`, every printed field has evidence, no duplicate or conflicting match.
- Receipts: the totals check is `ok` (items less savings equal the printed total). Restaurant receipts, handwritten or noisy ones with any abstained field stay in review.
- Recipes: only from structured JSON-LD (deterministic); a recipe read from plain text stays in review.
- Bookings: every plan has a start date. Amended and cancelled bookings stay in review until S2-03 can match them to the original.
- Links and places: never auto-filed (they need a list the server can't see).

Measured gates the live run must meet, per domain, before the flag is turned on for that domain:
- at least 30 fixture-trials in the domain (80 fixtures x 3 trials is planned);
- field precision on auto-eligible items of at least 99%, and zero auto-filed items with a wrong field (the lower 95% bound of the auto-file precision at least 97%);
- coverage of at least 90% on the items that would auto-file (lower coverage only means more review, never a wrong filing);
- the cost per task at or under its ceiling on at least 99% of trials, with retries under 5% and escalation under 10%;
- if any gate fails, that domain stays in review.

Initial thresholds to seed (conservative, all in review until measured): `precision_min` 0.99, `coverage_min` 0.90, `min_trials` 30, `max_wrong_auto` 0.

## Running the live benchmark (after B4 is approved)

Put the key in the shell yourself; the harness never prints it. The budget is a hard cap in US dollars: the harness adds each call's worst case to what it has spent and makes no call that could pass the cap. It refuses to start without `--live`, the budget and the key.

```
INBOX_BENCH_BUDGET_USD=20 ANTHROPIC_API_KEY=... node supabase/bench/inbox-bench.mjs --live --trials 3 --models sonnet
```

The live report is written to `docs/universal-inbox/BENCHMARK.live.md` (the simulated `BENCHMARK.md` is left alone). Repeat with `--models haiku-first` to compare Haiku 5.5. Prices are re-checked against the live pricing page at that point (ACCEPTANCE §4.28).

