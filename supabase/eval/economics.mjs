// What V2's AI would cost at a proposed £1.99 a month (docs/clearlist-v2/BRIEF.md §7). A calculation, not a measurement: no
// model is called. Prices, prompt sizes and output budgets are the server's own; everything in ASSUMPTIONS
// is a guess until real use is measured. It changes no plan, price or limit.
//
//   node supabase/eval/economics.mjs            # the tables, as Markdown
//   node supabase/eval/economics.mjs --json

import { pathToFileURL } from "node:url";
import { ASSISTANT_SCHEMA, ASSISTANT_SYSTEM } from "../functions/_shared/ai/assistant.ts";
import { PURPOSES } from "../functions/_shared/ai/purposes.ts";
import { callCostMicroUsd, estimateInputTokens, PRICE_READ_ON, SMALL_MODEL, STRONG_MODEL, TOKEN_ESTIMATE } from "../functions/_shared/inbox/cost.ts";
import { MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { percentile } from "./lib/stats.mjs";
import { rng } from "./lib/util.mjs";

export const SONNET = STRONG_MODEL;
export const HAIKU = SMALL_MODEL;

export const ASSUMPTIONS = {
  /** `clearlist_inbox_ops.usd_per_gbp` as shipped. */
  usdPerGbp: 1.25,
  /** Pence. UK VAT is inside the price; the store's cut is of what is left. */
  price: 199, vat: 0.2, storeCut: { "small business rate (15%)": 0.15, "standard rate (30%)": 0.3 },
  /** Hosting, support and refunds for each subscriber, pence a month. */
  otherCosts: 15,
  /** The most AI may take of what is left: a proposal, for the owner to set. */
  aiShare: 0.25,
  /** The live monthly cap on everyone's AI together, pence (the owner's, 20 December). Not a guess. */
  sharedCap: 2000,
  /** Share of tasks that are Ask requests; the rest are Smart Inbox items, a quarter of them read at once. */
  askShare: 0.4, instantShare: 0.25,
  /** Inbox items by kind, and tokens of content: [fewest, usual, most]. */
  kinds: [
    { share: 0.5, images: 1, text: [0, 0, 0] },
    { share: 0.35, images: 0, text: [80, 500, 4000] },
    { share: 0.15, images: 0, pages: [1, 2, 6], text: [0, 0, 0] },
  ],
  /** Share of the output budget used, thinking included. */
  output: [0.15, 0.4, 1],
  /** Tokens of a general reading's answer (flag `universal`), thinking included: up to its whole budget. */
  described: [300, 700, MAX_OUTPUT_TOKENS.understand],
  /** Tokens of the person's records and words sent with an Ask request. */
  askContext: [100, 1200, 7000],
  /** Calls that fail after being billed and are made again. */
  retry: 0.03,
  /** People differ: each one's content is this much smaller or larger than usual. */
  personal: [0.6, 1, 1.8],
};

/** Who reads the item, and how often the first reader isn't sure enough: V2 has Haiku first (the owner, 22 December 2026);
 *  how often Sonnet is then needed is unknown until it is measured. */
export const STRATEGIES = [
  { name: "Sonnet reads everything", inbox: SONNET, escalate: 0 },
  { name: "Haiku, 10% checked by Sonnet", inbox: HAIKU, escalate: 0.1 },
  { name: "Haiku, 20% checked by Sonnet", inbox: HAIKU, escalate: 0.2 },
  { name: "Haiku, 50% checked by Sonnet", inbox: HAIKU, escalate: 0.5 },
  { name: "Haiku reads everything", inbox: HAIKU, escalate: 0 },
  // `general`: the general reading describes every inbox item, and names a specialist reader for this share of them, which reads
  // it again. How often it will is unknown: half, and the most it could be.
  { name: "The same, described first, half with a reader", inbox: HAIKU, escalate: 0, general: 0.5 },
  { name: "The same, described first, all with a reader", inbox: HAIKU, escalate: 0, general: 1 },
];
/** Free's four a month, then BRIEF §7's levels. */
export const TASK_COUNTS = [4, 40, 100, 200, 500, 1000];

const size = (system, schema) => estimateInputTokens({ system, output_config: { format: schema } }, "typical");
const INBOX_PROMPT = size(SYSTEM_PROMPTS.combined, SCHEMAS.combined), GENERAL_PROMPT = size(SYSTEM_PROMPTS.understand, SCHEMAS.understand);
/** The receipt reader stands for them all: it has the longest prompt. */
const READER_PROMPT = size(SYSTEM_PROMPTS.receipt, SCHEMAS.receipt);
const ASK_PROMPT = size(ASSISTANT_SYSTEM, ASSISTANT_SCHEMA);

/** A draw from [fewest, usual, most], most of them near usual. */
function between(r, [low, mode, high]) {
  if (high <= low) return low;
  const u = r.next(), c = (mode - low) / (high - low);
  return u < c ? low + Math.sqrt(u * (high - low) * (mode - low)) : high - Math.sqrt((1 - u) * (high - low) * (high - mode));
}

/** One task's calls. Every one is billed, the first reader's included when Sonnet reads again. */
export function drawCalls(r, strategy, personal, a = ASSUMPTIONS) {
  const calls = [];
  const add = (model, mode, inputTokens, budget, output = budget * between(r, a.output)) => {
    const usage = { inputTokens: Math.round(inputTokens), outputTokens: Math.round(output) };
    calls.push({ model, mode, usage, maxTokens: budget });
    if (r.next() < a.retry) calls.push({ model, mode, usage, maxTokens: budget });
  };
  if (r.next() < a.askShare) {
    const { maxOutputTokens } = PURPOSES["assistant.command"], input = ASK_PROMPT + personal * between(r, a.askContext);
    add(strategy.inbox, "standard", input, maxOutputTokens);
    if (r.next() < strategy.escalate) add(SONNET, "standard", input, maxOutputTokens);
    return calls;
  }
  const mode = r.next() < a.instantShare ? "standard" : "batch";
  let pick = r.next();
  const kind = a.kinds.find((k) => (pick -= k.share) < 0) ?? a.kinds.at(-1);
  const content = (kind.images ?? 0) * TOKEN_ESTIMATE.image.typical + personal * between(r, kind.text)
    + Math.round(personal * (kind.pages ? between(r, kind.pages) : 0)) * TOKEN_ESTIMATE.pdfPage.typical;
  if (strategy.general !== undefined) {
    add(strategy.inbox, mode, GENERAL_PROMPT + content, MAX_OUTPUT_TOKENS.understand, between(r, a.described));
    if (r.next() < strategy.general) add(strategy.inbox, mode, READER_PROMPT + content, MAX_OUTPUT_TOKENS.receipt);
    return calls;
  }
  const input = INBOX_PROMPT + content;
  add(strategy.inbox, mode, input, MAX_OUTPUT_TOKENS.combined);
  if (r.next() < strategy.escalate) add(SONNET, mode, input, MAX_OUTPUT_TOKENS.combined);
  return calls;
}

const pence = (microUsd, a) => microUsd / 1e6 / a.usdPerGbp * 100;
const cost = (calls) => calls.reduce((sum, c) => sum + callCostMicroUsd(c.model, c.mode, c.usage), 0);

/** Pence a month for each of `people` who use exactly `tasks`. */
export function months(tasks, strategy, { people = 400, seed = 1, a = ASSUMPTIONS } = {}) {
  const r = rng(`economics:${seed}:${tasks}:${strategy.name}`);
  return Array.from({ length: people }, () => {
    const personal = between(r, a.personal);
    let total = 0;
    for (let i = 0; i < tasks; i++) total += cost(drawCalls(r, strategy, personal, a));
    return pence(total, a);
  });
}

/** What is left of the price for everything, and the part AI may take. */
export function budget(cut, a = ASSUMPTIONS) {
  const net = a.price / (1 + a.vat) * (1 - cut);
  return { net, ai: Math.max(0, (net - a.otherCosts) * a.aiShare) };
}

/** The most inbox items a month whose 95th-percentile person stays inside `limit` pence. Costs grow in step with use. */
export function affordable(limit, strategy, options) {
  const per = percentile(months(200, strategy, options), 95) / 200;
  return Math.floor(limit / per);
}

export function simulate(options = {}) {
  const a = options.a ?? ASSUMPTIONS;
  return {
    pricesReadOn: PRICE_READ_ON,
    budgets: Object.entries(a.storeCut).map(([name, cut]) => ({ name, ...budget(cut, a) })),
    rows: STRATEGIES.map((s) => ({
      name: s.name,
      months: TASK_COUNTS.map((n) => {
        const all = months(n, s, options);
        return { tasks: n, mean: all.reduce((x, y) => x + y, 0) / all.length, p50: percentile(all, 50), p95: percentile(all, 95), max: Math.max(...all) };
      }),
      shared: Math.floor(a.sharedCap / (months(200, s, options).reduce((x, y) => x + y, 0) / (options.people ?? 400) / 200)),
      affordable: Object.values(a.storeCut).map((cut) => affordable(budget(cut, a).ai, s, options)),
    })),
    // The server's bound, whatever anyone sends: `clearlist_plan_tiers` as shipped.
    worst: [{ who: "Free, 4 items", pence: 12 }, { who: "Pro, 10 at once and 30 overnight", pence: 70 }],
  };
}

export function render(s) {
  const p = (n) => `${n < 10 ? n.toFixed(1) : Math.round(n)}p`;
  const lines = [
    `Prices read on ${s.pricesReadOn}. Model tokens only. Nothing here was measured.`, "",
    "| Reader | " + TASK_COUNTS.map((n) => `${n} uses`).join(" | ") + " | " + s.budgets.map((b) => `Fits in ${p(b.ai)}`).join(" | ") + " | £20 covers |",
    "| --- |" + " ---: |".repeat(TASK_COUNTS.length + s.budgets.length + 1),
    ...s.rows.map((r) => `| ${r.name} | ${r.months.map((m) => `${p(m.p50)} / ${p(m.p95)}`).join(" | ")} | ${r.affordable.map((n) => `${n} uses`).join(" | ")} | ${r.shared} uses |`), "",
    "Each cell is the middle person's month and the 95th percentile's.", "",
    ...s.budgets.map((b) => `- Of £1.99, at the ${b.name}: ${p(b.net)} is left after VAT and the store, and AI may take ${p(b.ai)}.`),
    ...s.worst.map((w) => `- The most the server allows, ${w.who}: ${p(w.pence)} a month.`),
  ];
  return lines.join("\n");
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const s = simulate();
  console.log(process.argv.includes("--json") ? JSON.stringify(s, null, 2) : render(s));
}
