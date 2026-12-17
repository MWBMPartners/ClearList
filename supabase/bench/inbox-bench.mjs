#!/usr/bin/env node
// The Smart Inbox benchmark harness (S2-15; docs/universal-inbox/PLAN.md §5, BRIEF §4 last bullet).
//
// It runs every synthetic fixture in bench/fixtures/ through the REAL router and adapters (router.ts, adapters/*), then
// the real policy (policy.ts), and records the path (deterministic or model), tokens (input, output, image), retries,
// escalation, the batch lane, cost at the prices in cost.ts, field precision and coverage against the expected
// fields, abstention, and whether the policy would auto-file or send the item to review.
//
// Modes
//   recorded (default)  Answers come from bench/fixtures/replies.json, written by hand: SIMULATED, not measured. There
//                       is no network: `fetch` is replaced by a function that throws for the whole run.
//   live                Refuses to start unless ALL of: --live, INBOX_BENCH_BUDGET_USD (a hard cap, in US dollars) and
//                       ANTHROPIC_API_KEY in the environment. The harness sums cost BEFORE each call (the worst case of
//                       that call) and makes no call that could pass the cap. The key is never printed or logged.
//                       Not run without the owner's budget approval (docs/universal-inbox/BLOCKERS.md, B4).
//
// Usage: node supabase/bench/inbox-bench.mjs [--only id,id] [--models sonnet|haiku-first] [--out path] [--no-write]
//        INBOX_BENCH_BUDGET_USD=20 ANTHROPIC_API_KEY=... node supabase/bench/inbox-bench.mjs --live [--trials 3]

import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { SLICE_ADAPTERS, proposeFor } from "../functions/_shared/inbox/adapters/index.ts";
import {
  callCostMicroUsd, DEFAULT_MODEL_CONFIG, laneCeilingMicroUsd, MODEL_CATALOG, PRICE_READ_ON, PRICE_SOURCE, TOKEN_ESTIMATE,
  worstCaseMicroUsd,
} from "../functions/_shared/inbox/cost.ts";
import { policyDomainOf } from "../functions/_shared/inbox/adapter.ts";
import { cannedMessage, combinedReply, createModelClient, emptyReply } from "../functions/_shared/inbox/model.ts";
import { decide, fromRoute } from "../functions/_shared/inbox/policy.ts";
import { SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { resumeOvernight, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";

const FIXTURES = new URL("./fixtures/", import.meta.url);
export const DEFAULT_REPORT = fileURLToPath(new URL("../../docs/universal-inbox/BENCHMARK.md", import.meta.url));
export const SIMULATED_LABEL = "SIMULATED, not measured: needs the live run (B4)";

/** The plan tier's ceiling and an illustrative exchange rate (PLAN §5; owner decision D4 sets the real rate). */
export const POLICY = { taskCeilingPence: 2.5, usdPerGbp: 1.25 };
const SONNET = DEFAULT_MODEL_CONFIG.extract;
const HAIKU = Object.values(MODEL_CATALOG).find((m) => m.selectable && m.rank === 1).id;
export const MODEL_SETS = {
  sonnet: { classify: SONNET, extract: SONNET, escalate: null },
  "haiku-first": { classify: SONNET, extract: HAIKU, escalate: SONNET },
};
/** The owner's numbers (PLAN §5): Pro at 99p leaves about 70p; a typical month is 20 tasks, the worst 40 (10 instant, 30 overnight). */
export const OWNER = { budgetPence: 70, typicalTasks: 20, worst: { instant: 10, overnight: 30 } };

// ---------------------------------------------------------------- fixtures

export async function loadFixtures(only = null) {
  const manifest = JSON.parse(await readFile(new URL("manifest.json", FIXTURES), "utf8"));
  const replies = JSON.parse(await readFile(new URL("replies.json", FIXTURES), "utf8"));
  const items = [];
  for (const item of manifest.items) {
    if (only && !only.includes(item.id)) continue;
    const text = item.file ? await readFile(new URL(item.file, FIXTURES), "utf8") : null;
    const base = { text, url: item.url ?? null, title: item.title ?? null, capturedAt: manifest.captured_at, timeZone: manifest.time_zone, locale: manifest.locale, structured: item.structured ?? null };
    const input = item.kind === "file"
      ? { ...base, kind: "file", file: { mime: item.mime, pages: item.pages ?? null, base64: null } }
      : { ...base, kind: item.kind, file: null };
    items.push({ ...item, input, reply: replies.extract[item.id], classifyReply: replies.classify[item.id], combinedReply: replies.combined?.[item.id] });
  }
  return { items, manifest };
}

// ---------------------------------------------------------------- clients

/** A simulated client for one fixture: classification and extraction replies come from replies.json; a task without a
 *  reply gets the schema's empty reply, so the pipeline abstains. A one-pass read (S2-09) answers with replies.json's
 *  `combined` reply when it has one, else with what the classification and extraction replies say together. */
function simulatedClient(item) {
  const simulator = (body) => {
    const task = Object.keys(SYSTEM_PROMPTS).find((k) => SYSTEM_PROMPTS[k] === body.system);
    const payload = task === "classify" ? item.classifyReply
      : task.startsWith("combined") ? item.combinedReply ?? combinedReply(item.classifyReply, item.reply, task) : item.reply;
    return cannedMessage(body, payload ?? emptyReply(body.output_config.format.schema));
  };
  return createModelClient({ mode: "simulated", simulator });
}

/** Wraps a client: counts every call and keeps every request body (for image blocks). */
function instrument(inner) {
  const log = { sends: 0, counts: 0, batches: 0, bodies: [] };
  return {
    log, mode: inner.mode,
    countTokens(body, hint) { log.counts++; return inner.countTokens(body, hint); },
    send(body) { log.sends++; log.bodies.push(body); return inner.send(body); },
    submitBatch(requests) { log.batches++; for (const r of requests) log.bodies.push(r.body); return inner.submitBatch(requests); },
    pollBatch(id) { return inner.pollBatch(id); },
  };
}

const failure = (error) => ({ ok: false, error, retryable: false, retryAfterS: null });

/** The budget guard: before each call it adds that call's worst case to what has been spent and refuses any call that
 *  could pass the cap (`capMicroUsd`). After a call it adds what the reply's usage cost. Once a call is refused the
 *  guard stays stopped: nothing more is sent. */
export function withBudget(inner, capMicroUsd) {
  if (!Number.isFinite(capMicroUsd) || capMicroUsd <= 0) throw new Error("the budget cap must be a positive number");
  const state = { spentMicroUsd: 0, calls: 0, refused: 0, stopped: false, capMicroUsd };
  const worstOf = async (body, mode) => worstCaseMicroUsd({
    model: body.model, mode, inputTokens: await inner.countTokens(body), maxTokens: body.max_tokens, fallback: body.fallbacks !== undefined,
  });
  const admit = async (bodies, mode) => {
    if (state.stopped) { state.refused++; return false; }
    let worst = 0;
    for (const b of bodies) {
      const w = await worstOf(b, mode);
      if (w === null) { state.stopped = true; state.refused++; return false; }
      worst += w;
    }
    if (state.spentMicroUsd + worst > capMicroUsd) { state.stopped = true; state.refused++; return false; }
    state.reserved = worst;
    return true;
  };
  const settle = (result, mode) => {
    if (result?.ok && result.reply) for (const a of result.reply.attempts) state.spentMicroUsd += callCostMicroUsd(a.model, mode, a.usage) ?? 0;
    return result;
  };
  return {
    state, mode: inner.mode,
    countTokens: (body, hint) => inner.countTokens(body, hint),
    async send(body) {
      if (!(await admit([body], "standard"))) return failure("canceled");
      state.calls++;
      return settle(await inner.send(body), "standard");
    },
    async submitBatch(requests) {
      if (!(await admit(requests.map((r) => r.body), "batch"))) return failure("canceled");
      state.calls++;
      // A batch's spend is added when its results are read; reserve its worst case now so the next admit sees it.
      state.spentMicroUsd += state.reserved;
      state.reservedForBatch = (state.reservedForBatch ?? 0) + state.reserved;
      return inner.submitBatch(requests);
    },
    async pollBatch(id) {
      const r = await inner.pollBatch(id);
      if (r.ok && r.status === "ended") {
        // Swap the reservation for the real cost.
        state.spentMicroUsd -= state.reservedForBatch ?? 0; state.reservedForBatch = 0;
        for (const result of r.results.values()) settle(result, "batch");
      }
      return r;
    },
  };
}

/** Whether live mode may start. It needs the flag, a positive budget in USD and an API key; the key is only tested for
 *  presence, never returned. */
export function liveGuard(argv, env) {
  const problems = [];
  if (!argv.includes("--live")) problems.push("--live was not given");
  const raw = env.INBOX_BENCH_BUDGET_USD;
  const budget = raw === undefined || raw === "" ? NaN : Number(raw);
  if (!Number.isFinite(budget) || budget <= 0) problems.push("INBOX_BENCH_BUDGET_USD is not set to a positive number of US dollars");
  if (typeof env.ANTHROPIC_API_KEY !== "string" || env.ANTHROPIC_API_KEY.trim() === "") problems.push("ANTHROPIC_API_KEY is not set in the environment");
  return problems.length ? { ok: false, problems } : { ok: true, budgetUsd: budget };
}

// ---------------------------------------------------------------- scoring

function leaves(value, path = "", out = {}) {
  if (value === null || value === undefined || value === "") return out;
  if (Array.isArray(value)) { value.forEach((v, i) => leaves(v, `${path}[${i}]`, out)); return out; }
  if (typeof value === "object") { for (const [k, v] of Object.entries(value)) leaves(v, path ? `${path}.${k}` : k, out); return out; }
  out[path] = value;
  return out;
}

/** Precision: the share of the printed fields that match the expected value. Coverage: the share of the expected
 *  fields that were printed correctly. `precision` is null when nothing was printed. */
export function score(draft, expected) {
  const got = draft ? leaves(draft) : {};
  const keys = Object.keys(got);
  const want = Object.keys(expected);
  // Place, zone, link and description text are printed but not scored when the fixture doesn't list them: only the
  // fields in `expected`, and any other printed field, count against precision.
  const extra = (k) => !(k in expected) && /(?:\.place|\.time_zone|^url|^description|^kind)$/.test(k);
  const scored = keys.filter((k) => !extra(k));
  const wrong = scored.filter((k) => !(k in expected) || String(got[k]) !== String(expected[k]));
  const right = want.filter((k) => k in got && String(got[k]) === String(expected[k]));
  return {
    printed: scored.length, expected: want.length, correct: scored.length - wrong.length,
    precision: scored.length ? (scored.length - wrong.length) / scored.length : null,
    coverage: want.length ? right.length / want.length : null,
    wrong: wrong.map((k) => `${k}=${JSON.stringify(got[k])}${k in expected ? ` (expected ${JSON.stringify(expected[k])})` : " (not expected)"}`),
  };
}

const imageTokens = (bodies) => {
  let n = 0;
  for (const b of bodies) for (const m of b.messages ?? []) for (const c of Array.isArray(m.content) ? m.content : []) if (c.type === "image") n += TOKEN_ESTIMATE.image.typical;
  return n;
};

// ---------------------------------------------------------------- one run

const OPEN_GATES = { consent: true, quota: "ok", autoFile: true, flagsOn: ["auto_file"], thresholdMet: true, match: null, duplicate: false };

async function drive(item, lane, deps, client, polls) {
  const calls = [];
  let batches = 0;
  if (lane === "instant") {
    const route = await routeImport(item.input, deps);
    return { route, calls: route.calls, batches };
  }
  let step = await routeOvernight(item.input, deps);
  for (let guard = 0; guard < 4 && step.kind === "batch"; guard++) {
    calls.push(...step.calls);
    const customId = "job_bench";
    const sub = await client.submitBatch([{ customId, body: step.body }]);
    batches++;
    let result = sub.ok ? null : sub;
    while (sub.ok && !result) {
      const p = await client.pollBatch(sub.batchId);
      if (!p.ok) { result = p; break; }
      if (p.status === "ended") { result = p.results.get(customId) ?? failure("expired"); break; }
      await polls();
    }
    step = await resumeOvernight(item.input, step.state, result, deps);
  }
  if (step.kind === "batch") throw new Error("the overnight lane did not settle");
  calls.push(...step.result.calls);
  return { route: step.result, calls, batches };
}

/** One fixture, one lane, one model set. `clientFor(item)` supplies the (simulated or live) client. `onePass: false` runs
 *  the router as before S2-09 (a classifying call first, then the domain's prompt), to show the one-pass effect. */
export async function runFixture(item, { lane, models, clientFor, polls = async () => {}, onePass = true }) {
  const client = instrument(clientFor(item));
  const deps = { adapters: SLICE_ADAPTERS, client, models, policy: POLICY, onePass };
  const { route, calls, batches } = await drive(item, lane, deps, client, polls);
  const draft = route.extraction?.draft ?? null;
  const action = route.status === "extracted" && draft && route.domain !== "unknown" ? proposeFor(route.domain, draft, item.input) : null;
  // A restaurant bill is the policy's restaurant_split (S2-09): always reviewed, as the worker will decide it.
  const decision = decide({ ...fromRoute(route), domain: policyDomainOf(route.domain, draft), action, ...OPEN_GATES });
  const sc = score(draft, item.expected);
  const mode = lane === "instant" ? "standard" : "batch";
  const cost = calls.reduce((s, c) => s + (c.costMicroUsd ?? 0), 0);
  const modelCalls = calls.length;
  const retried = new Map();
  let retries = 0;
  for (const c of calls) { const k = `${c.task}/${c.role}`; if (retried.has(k)) retries++; retried.set(k, true); }
  const abstained = route.status !== "extracted" || !draft || (item.expected && Object.keys(item.expected).length > 0 && sc.printed === 0) || (route.extraction?.validation?.abstained?.length ?? 0) > 0;
  const autoFiled = decision.policy === "auto";
  const mistakes = [];
  if (route.domain !== item.domain) mistakes.push(`domain ${route.domain}, expected ${item.domain}`);
  if (sc.wrong.length) mistakes.push(`wrong or unexpected fields: ${sc.wrong.join("; ")}`);
  if (autoFiled && item.ideal !== "auto") mistakes.push("auto-filed an item that should go to review");
  if (autoFiled && sc.wrong.length) mistakes.push("auto-filed with a wrong field");
  return {
    id: item.id, type: item.type, lane, mode, models: models.extract === SONNET ? "sonnet" : "haiku-first", onePass,
    tasks: calls.map((c) => c.task), totals: route.extraction?.validation?.checks?.totals ?? null,
    path: route.extraction?.kind === "det" ? "deterministic" : modelCalls > 0 ? "model" : "none",
    status: route.status, reason: route.reason, domain: route.domain, expectedDomain: item.domain,
    modelCalls, inputTokens: calls.reduce((s, c) => s + c.inputTokens, 0), outputTokens: calls.reduce((s, c) => s + c.outputTokens, 0),
    imageTokens: imageTokens(client.log.bodies), retries, escalated: calls.some((c) => c.role === "escalate"), batch: batches > 0,
    costMicroUsd: cost, charge: route.charge, validation: route.extraction?.validation?.level ?? "none",
    precision: sc.precision, coverage: sc.coverage, printed: sc.printed, expectedFields: sc.expected, correctFields: sc.correct,
    abstained, decision: autoFiled ? "auto" : "review", reasons: decision.reasons, ideal: item.ideal, later: item.later ?? null,
    mistakes, endMode: mode,
  };
}

/** Runs the fixtures through both lanes (instant and overnight) for each model set. Stops early when the budget guard
 *  stops (`shouldStop`). */
export async function runBench({ items, modelSets = ["sonnet"], lanes = ["instant", "overnight"], clientFor = simulatedClient, polls, shouldStop = () => false, onePass = true }) {
  const rows = [];
  let stopped = false;
  for (const setName of modelSets) {
    for (const lane of lanes) {
      for (const item of items) {
        if (shouldStop()) { stopped = true; break; }
        rows.push(await runFixture(item, { lane, models: MODEL_SETS[setName], clientFor, polls, onePass }));
      }
    }
  }
  return { rows, stopped };
}

// ---------------------------------------------------------------- aggregates and the cost model

const usd = (micro) => micro / 1e6;
export const pence = (micro, rate = POLICY.usdPerGbp) => (usd(micro) / rate) * 100;
const fmtP = (p) => `${p.toFixed(p < 1 ? 3 : 2)}p`;
const pct = (v) => (v === null || v === undefined ? "n/a" : `${(v * 100).toFixed(0)}%`);

/** What a plan-sized task costs: the ceiling's own budget (PLAN §5): about 8k input and 1.5k output on the model. */
export function planTaskMicro(model, lane) {
  return callCostMicroUsd(model, lane === "instant" ? "standard" : "batch", { inputTokens: 8000, outputTokens: 1500 });
}

/** Monthly cost of `instant` + `overnight` tasks at per-task costs (micro-USD), in pence. */
export const monthPence = (instant, overnight, perInstant, perOvernight) => pence(instant * perInstant + overnight * perOvernight);

function summarise(rows) {
  const model = rows.filter((r) => r.path === "model" && r.charge);
  const mean = (lane) => {
    const rs = model.filter((r) => r.lane === lane);
    return rs.length ? rs.reduce((s, r) => s + r.costMicroUsd, 0) / rs.length : 0;
  };
  return { instant: mean("instant"), overnight: mean("overnight"), n: model.length };
}

/** The monthly cost model for one model id: simulated fixture cost and the plan-sized (8k + 1.5k) cost, against 70p. */
export function costModel(rows, modelsName) {
  const mine = rows.filter((r) => r.models === modelsName);
  const s = summarise(mine);
  const id = MODEL_SETS[modelsName].extract;
  const plan = { instant: planTaskMicro(id, "instant"), overnight: planTaskMicro(id, "overnight") };
  const ceiling = { instant: laneCeilingMicroUsd(POLICY, "instant"), overnight: laneCeilingMicroUsd(POLICY, "overnight") };
  const sets = {
    "fixture size (simulated tokens)": s,
    "plan-sized task (8k in, 1.5k out)": plan,
    "every task at its ceiling": ceiling,
  };
  const typicalInstant = Math.round(OWNER.typicalTasks * OWNER.worst.instant / (OWNER.worst.instant + OWNER.worst.overnight));
  const typical = { instant: typicalInstant, overnight: OWNER.typicalTasks - typicalInstant };
  return Object.entries(sets).map(([name, per]) => ({
    name, perInstant: per.instant, perOvernight: per.overnight,
    typical: monthPence(typical.instant, typical.overnight, per.instant, per.overnight),
    worst: monthPence(OWNER.worst.instant, OWNER.worst.overnight, per.instant, per.overnight),
    typicalMix: typical,
  }));
}

// ---------------------------------------------------------------- report

function table(head, body) {
  return [`| ${head.join(" | ")} |`, `| ${head.map(() => "---").join(" | ")} |`, ...body.map((r) => `| ${r.join(" | ")} |`)].join("\n");
}

/** The BENCHMARK.md text. `meta.mode` is "recorded" or "live"; a recorded run labels every number as simulated. */
export function renderReport(run, meta) {
  const live = meta.mode === "live";
  const tag = live ? "MEASURED (live run)" : SIMULATED_LABEL;
  const rows = run.rows;
  const primary = rows.filter((r) => r.models === "sonnet");
  const lines = [];
  const L = (s = "") => lines.push(s);
  L("# Smart Inbox benchmark (S2-15)");
  L();
  if (!live) {
    L(`> **${SIMULATED_LABEL}.** Every number below comes from hand-written replies run through the real router, adapters and policy. Token counts are local estimates (about 4 bytes a token) and the replies are what a careful model would return, not what any model returned. Nothing here is a measurement of Sonnet 5.5 or Haiku 5.5. The live run needs the owner's budget approval (BLOCKERS B4).`);
  } else {
    L(`> **${tag}.** Real calls, capped at $${meta.budgetUsd} (spent $${usd(meta.spentMicroUsd ?? 0).toFixed(4)}).`);
  }
  L();
  L("## Method");
  L();
  L(`- **Fixtures:** ${meta.fixtureCount} synthetic, de-identified documents in \`supabase/bench/fixtures/\` (a flight as text and as a PDF-text sidecar, hotel, train, event, amended and cancelled bookings, a noisy grocery receipt, a restaurant receipt, a multi-page receipt, a handwritten-style receipt with messy OCR, a recipe with and without JSON-LD, a plain link, a shopping list and an unknown document). Each has expected fields (\`manifest.json\`). No real person, confirmation number or address appears.`);
  L("- **Pipeline:** the real `routeImport` (instant lane) and `routeOvernight` / `resumeOvernight` (overnight lane, a Message Batches round trip), the real adapters (`SLICE_ADAPTERS`), validation (`schemas.ts`) and policy (`decide`). The policy is run with every gate open (opted in, `auto_file` on, threshold met) to show what it WOULD do once auto-filing is enabled (D6); today it never auto-files.");
  L(`- **Replies:** ${live ? "live Messages API calls under a hard cap, counted by `count_tokens`; usage comes from each reply." : "simulated: `replies.json`, hand-written. Input tokens are the client's typical estimate, output tokens are estimated from the reply length."}`);
  L(`- **Prices:** \`cost.ts\` \`MODEL_CATALOG\`, read ${PRICE_READ_ON} (${PRICE_SOURCE}). Batch calls bill half. Pence use an illustrative $${POLICY.usdPerGbp} per £1 (D4 sets the real rate).`);
  L("- **Precision** is the share of the fields the pipeline printed that equal the expected value; **coverage** is the share of the expected fields it printed correctly. An abstained field lowers coverage, never precision. n/a means nothing was printed.");
  L("- **Retries** are repeat calls for the same task and role; **escalated** means a stronger model was called after a validation failure (none is configured in the default Sonnet-only set).");
  L("- **Image tokens** are 0 throughout: no fixture sends an image (receipts reach the server as on-device OCR text or a PDF-text sidecar). A real image costs about 5,000 tokens (cost.ts estimate).");
  L(`- **Mode label:** ${tag}`);
  L();
  const resultsFor = (lane) => table(
    ["fixture", "path", "calls", "in tok", "out tok", "img tok", "retry", "esc", "batch", "cost", "precision", "coverage", "abstained", "policy", "ideal"],
    primary.filter((r) => r.lane === lane).map((r) => [
      `${r.id} (${r.type})`, r.path, r.modelCalls, r.inputTokens, r.outputTokens, r.imageTokens, r.retries, r.escalated ? "yes" : "no", r.batch ? "yes" : "no",
      fmtP(pence(r.costMicroUsd)), pct(r.precision), pct(r.coverage), r.abstained ? "yes" : "no",
      r.decision === "auto" ? "auto-file" : `review${r.reasons.length ? ` (${r.reasons.join(", ")})` : ""}`, r.ideal,
    ]));
  L(`## Results by type, instant lane, Sonnet 5.5 only (${tag})`);
  L();
  L(resultsFor("instant"));
  L();
  if (primary.some((r) => r.lane === "overnight")) {
    L(`## Results by type, overnight lane (batch), Sonnet 5.5 only (${tag})`);
    L();
    L(resultsFor("overnight"));
    L();
  }

  // Findings: real pipeline behaviours, as opposed to simulated replies.
  L("## What the pipeline did, per type (pipeline behaviour, not reply quality)");
  L();
  const instant = primary.filter((r) => r.lane === "instant");
  const issues = instant.filter((r) => r.mistakes.length || r.decision !== (r.ideal === "auto" ? "auto" : "review"));
  const quiet = instant.filter((r) => !issues.includes(r));
  if (issues.length === 0) L("Every fixture ended where it should.");
  for (const r of issues) {
    L(`- **${r.id}** (${r.type}): status ${r.status}/${r.reason}; policy ${r.decision}${r.reasons.length ? ` (${r.reasons.join(", ")})` : ""}; ideal ${r.ideal}${r.later ? `; later work: ${r.later}` : ""}${r.mistakes.length ? `; ${r.mistakes.join("; ")}` : ""}.`);
  }
  L();
  L(`Ended where they should (${quiet.length}): ${quiet.map((r) => `${r.id}${r.abstained ? " (abstained)" : ""}`).join(", ") || "none"}.`);
  L();

  const one = instant.filter((r) => r.tasks.length === 1 && r.tasks[0].startsWith("combined"));
  const two = instant.filter((r) => r.tasks.includes("classify"));
  L("Notes (pipeline behaviour, which is real even in a simulated run):");
  L(`- One-pass classification (S2-09): ${one.length} of ${instant.length} fixtures the rules could not settle were read and classified in one call, with the prompt of the domain the rules guessed (${one.map((r) => r.id).join(", ") || "none"}). ${two.length} still needed a classifying call first (${two.map((r) => r.id).join(", ") || "none"}): the rules saw no domain word in them, or two domains equally, so only a minimal excerpt went to the classifier.`);
  for (const r of instant) {
    if (r.id === "amended" && r.decision === "auto") L("- An amended booking is auto-filed as a NEW plan today, because nothing can tell it replaces the earlier booking until S2-03. Keep amended and cancelled bookings out of auto-filing until then.");
    if (r.id === "restaurant" && r.decision === "review" && r.reasons.includes("validation_failed")) L("- A restaurant receipt with a service charge fails the totals check (items do not add up to the printed total) and goes to review. That is the safe outcome, but it means restaurant receipts will rarely auto-file.");
    if (r.id === "restaurant" && r.totals === "ok" && r.decision === "review" && r.reasons.includes("split")) L("- A restaurant bill with a service charge now adds up (S2-09: service, tip, tax, fee, discount and rounding lines count when each is printed), so it is no longer sent to review for summing wrong. It goes to review as a split, as every restaurant bill does: a personal expense plus a draft split, once S2-10 wires them.");
  }
  L();

  // The one-pass effect: the same fixtures with the router as before S2-09.
  if (meta.twoPass?.length) {
    const key = (r) => `${r.id}|${r.lane}`;
    const before = new Map(meta.twoPass.filter((r) => r.models === "sonnet").map((r) => [key(r), r]));
    const changed = primary.filter((r) => before.has(key(r)) && before.get(key(r)).modelCalls !== r.modelCalls);
    L(`## One-pass classification (S2-09): one call instead of two (${tag})`);
    L();
    L("When the rules can't settle the domain but one domain has more of its words than any other, the router now classifies and extracts in one call, with that domain's prompt only, if the whole text fits the task ceiling (2.5p instant, 1.25p overnight). The model confirms the domain or names another, which a second call reads. Otherwise (no guess, a tie, or no fit) it classifies a minimal excerpt first and then uses the domain's own prompt, as before. Same fixtures, same replies, the router as before (two passes) and now:");
    L();
    L(table(["fixture", "lane", "calls before", "cost before", "calls now", "cost now", "change"], changed.map((r) => {
      const b = before.get(key(r));
      return [`${r.id} (${r.type})`, r.lane, b.modelCalls, fmtP(pence(b.costMicroUsd)), r.modelCalls, fmtP(pence(r.costMicroUsd)), `${fmtP(pence(r.costMicroUsd - b.costMicroUsd))}`];
    })));
    L();
    const sum = (rows, lane) => rows.filter((r) => r.lane === lane).reduce((s, r) => s + r.costMicroUsd, 0);
    const beforeRows = changed.map((r) => before.get(key(r)));
    for (const lane of ["instant", "overnight"]) {
      const b = sum(beforeRows, lane), a = sum(changed, lane);
      if (b > 0) L(`- ${lane}: these ${changed.filter((r) => r.lane === lane).length} fixtures cost ${fmtP(pence(b))} before and ${fmtP(pence(a))} now (${((a - b) / b * 100).toFixed(0)}%).`);
    }
    const fixtureMean = (rows) => summarise(rows.filter((r) => r.models === "sonnet"));
    const was = fixtureMean(meta.twoPass), now = fixtureMean(rows);
    L(`- Mean simulated cost per charged task across all fixtures: instant ${fmtP(pence(was.instant))} before, ${fmtP(pence(now.instant))} now; overnight ${fmtP(pence(was.overnight))} before, ${fmtP(pence(now.overnight))} now. Every call stays under its ceiling: the cost guard refuses one before it could pass it.`);
    L("- A guess the model doesn't confirm costs a second call, and an item that turns out to be unknown costs a full extraction prompt instead of an excerpt classification; texts with no domain word, or a tie, stay on the excerpt path, which keeps that rare.");
    L();
  }

  // Cost model.
  L(`## Monthly cost model against ${OWNER.budgetPence}p (${tag})`);
  L();
  L(`Pro is planned at £0.99 a month, which leaves about ${OWNER.budgetPence}p after VAT and Apple's cut. A typical user does ${OWNER.typicalTasks} tasks a month; the worst case is ${OWNER.worst.instant + OWNER.worst.overnight}, of which ${OWNER.worst.instant} are instant and ${OWNER.worst.overnight} overnight. The ceilings are ${POLICY.taskCeilingPence}p per instant task and ${POLICY.taskCeilingPence / 2}p per overnight task. A task is a model extraction that produced a draft (D2); deterministic imports cost nothing. The typical month uses the worst case's 1:3 instant to overnight mix (${OWNER.typicalTasks / 4} instant, ${OWNER.typicalTasks * 3 / 4} overnight).`);
  L();
  for (const setName of [...new Set(rows.map((r) => r.models))]) {
    const id = MODEL_SETS[setName].extract;
    L(`### ${setName === "sonnet" ? "Sonnet 5.5 for everything (the owner's plan, D5)" : "Haiku 5.5 first, Sonnet 5.5 on a validation failure (the alternative)"}`);
    L();
    const cm = costModel(rows, setName);
    L(table(
      ["scenario", "per instant task", "per overnight task", "typical month (20)", "worst month (40)", "vs 70p"],
      cm.map((c) => [c.name, fmtP(pence(c.perInstant)), fmtP(pence(c.perOvernight)), fmtP(c.typical), fmtP(c.worst),
        c.worst <= OWNER.budgetPence ? `worst-case ${fmtP(OWNER.budgetPence - c.worst)} under` : `worst-case ${fmtP(c.worst - OWNER.budgetPence)} OVER`]),
    ));
    L();
    L(`${id}: standard $${MODEL_CATALOG[id].standard.input / 1000} in / $${MODEL_CATALOG[id].standard.output / 1000} out per MTok; batch half. At the ceilings the worst month is ${fmtP(monthPence(OWNER.worst.instant, OWNER.worst.overnight, laneCeilingMicroUsd(POLICY, "instant"), laneCeilingMicroUsd(POLICY, "overnight")))}, which is the hard upper bound the cost guard enforces (every call is refused before it could pass its ceiling), so the worst case cannot exceed it whatever the model returns.`);
    L();
  }
  L(`> ${tag}. The fixtures are short, so the "fixture size" row understates real documents; the "plan-sized" row (8,000 input tokens and 1,500 output tokens, the plan's own sizing) is the better guide until the live run measures real token counts and the retry and escalation rates.`);
  L();

  // Thresholds.
  L("## Proposed conservative auto-filing thresholds");
  L();
  L(`Proposals for the owner, to be validated by the live run (B4) before D6 turns auto-filing on. ${live ? "" : "No number below is measured."}`);
  L();
  L("An item is auto-filed only if ALL of these hold (the policy already enforces the first group):");
  L("- Policy gates: the user opted in, the `auto_file` flag is on, not sensitive, no flag, validation level `verified`, every printed field has evidence, no duplicate or conflicting match.");
  L("- Receipts: the totals check is `ok` (items less savings equal the printed total). Restaurant receipts, handwritten or noisy ones with any abstained field stay in review.");
  L("- Recipes: only from structured JSON-LD (deterministic); a recipe read from plain text stays in review.");
  L("- Bookings: every plan has a start date. Amended and cancelled bookings stay in review until S2-03 can match them to the original.");
  L("- Links and places: never auto-filed (they need a list the server can't see).");
  L();
  L("Measured gates the live run must meet, per domain, before the flag is turned on for that domain:");
  L("- at least 30 fixture-trials in the domain (80 fixtures x 3 trials is planned);");
  L("- field precision on auto-eligible items of at least 99%, and zero auto-filed items with a wrong field (the lower 95% bound of the auto-file precision at least 97%);");
  L("- coverage of at least 90% on the items that would auto-file (lower coverage only means more review, never a wrong filing);");
  L("- the cost per task at or under its ceiling on at least 99% of trials, with retries under 5% and escalation under 10%;");
  L("- if any gate fails, that domain stays in review.");
  L();
  L("Initial thresholds to seed (conservative, all in review until measured): `precision_min` 0.99, `coverage_min` 0.90, `min_trials` 30, `max_wrong_auto` 0.");
  L();

  // Live command.
  L("## Running the live benchmark (after B4 is approved)");
  L();
  L("Put the key in the shell yourself; the harness never prints it. The budget is a hard cap in US dollars: the harness adds each call's worst case to what it has spent and makes no call that could pass the cap. It refuses to start without `--live`, the budget and the key.");
  L();
  L("```");
  L("INBOX_BENCH_BUDGET_USD=20 ANTHROPIC_API_KEY=... node supabase/bench/inbox-bench.mjs --live --trials 3 --models sonnet");
  L("```");
  L();
  L("The live report is written to `docs/universal-inbox/BENCHMARK.live.md` (the simulated `BENCHMARK.md` is left alone). Repeat with `--models haiku-first` to compare Haiku 5.5. Prices are re-checked against the live pricing page at that point (ACCEPTANCE §4.28).");
  L();
  return lines.join("\n") + "\n";
}

// ---------------------------------------------------------------- command line

function arg(argv, name) {
  const i = argv.indexOf(name);
  return i >= 0 && i + 1 < argv.length ? argv[i + 1] : null;
}

export async function main(argv = process.argv.slice(2), env = process.env, io = { log: console.log, error: console.error }) {
  const live = argv.includes("--live");
  const only = arg(argv, "--only")?.split(",") ?? null;
  const setName = arg(argv, "--models") ?? "sonnet";
  if (!(setName in MODEL_SETS)) { io.error(`unknown --models ${setName}`); return 2; }
  const { items } = await loadFixtures(only);
  if (items.length === 0) { io.error("no fixtures selected"); return 2; }

  if (live) {
    const g = liveGuard(argv, env);
    if (!g.ok) { io.error(`live mode refused: ${g.problems.join("; ")}.`); return 2; }
    const trials = Math.max(1, Math.min(10, Number(arg(argv, "--trials") ?? 1) || 1));
    const cap = Math.floor(g.budgetUsd * 1e6);
    const inner = createModelClient({ mode: "live", apiKey: env.ANTHROPIC_API_KEY, fetch: globalThis.fetch });
    const budgeted = withBudget(inner, cap);
    const rows = [];
    let stopped = false;
    for (let t = 0; t < trials && !stopped; t++) {
      const r = await runBench({ items, modelSets: [setName], clientFor: () => budgeted, polls: () => new Promise((res) => setTimeout(res, 30_000)), shouldStop: () => budgeted.state.stopped });
      rows.push(...r.rows); stopped = r.stopped;
    }
    const text = renderReport({ rows }, { mode: "live", fixtureCount: items.length, budgetUsd: g.budgetUsd, spentMicroUsd: budgeted.state.spentMicroUsd });
    const out = arg(argv, "--out") ?? DEFAULT_REPORT.replace(/BENCHMARK\.md$/, "BENCHMARK.live.md");
    await writeFile(out, text);
    io.log(`live run done: ${rows.length} rows, spent $${usd(budgeted.state.spentMicroUsd).toFixed(4)} of $${g.budgetUsd}${stopped ? " (stopped at the cap)" : ""}; report ${out}`);
    return stopped ? 3 : 0;
  }

  // Recorded mode: no network, whatever happens.
  const realFetch = globalThis.fetch;
  globalThis.fetch = () => { throw new Error("network is forbidden in recorded mode"); };
  try {
    const sets = argv.includes("--models") ? [setName] : ["sonnet", "haiku-first"];
    const run = await runBench({ items, modelSets: sets });
    // The router as before S2-09 (a classifying call, then the domain's prompt), for the one-pass comparison.
    const twoPass = sets.includes("sonnet") ? (await runBench({ items, modelSets: ["sonnet"], onePass: false })).rows : [];
    const text = renderReport(run, { mode: "recorded", fixtureCount: items.length, twoPass });
    if (!argv.includes("--no-write")) await writeFile(arg(argv, "--out") ?? DEFAULT_REPORT, text);
    io.log(`recorded run done: ${run.rows.length} rows (${SIMULATED_LABEL})${argv.includes("--no-write") ? "" : `; report ${arg(argv, "--out") ?? DEFAULT_REPORT}`}`);
    return 0;
  } finally { globalThis.fetch = realFetch; }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) process.exitCode = await main();
