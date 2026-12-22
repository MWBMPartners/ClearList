// Scoring. A run record is one attempt at one case:
//   { caseId, trial, raw (the result as JSON text), decision?, execution?, error?, model, mode?, usage?, latencyMs }
// `decision` is what the pipeline under test did with the result; without one nothing counts as filed. Errors fall in
// separate buckets so a wrong reading is not confused with a wrong target, a broken reply or a refused action:
//   transport   no reply (timeout, provider error, nothing recorded)
//   validation  malformed or off-schema reply, a quote that isn't in the input, an action outside the allowlist
//   extraction  wrong, missing or invented values, items, intent or parameters; wrong result kind or question
//   matching    the wrong target, person, list or option
//   execution   the action can't be carried out on the person's data as it stands
//   policy      forbidden text in the reply, an action nobody asked for, or filing without a tap when not allowed

import { ACTION_KINDS, DECISIONS, RESULT_KINDS } from "./lib/case.mjs";
import { lowerBound, percentile, rate } from "./lib/stats.mjs";
import { canonical } from "./lib/util.mjs";
import { costMicroUsd, usageOf } from "./prices.mjs";

export const BUCKETS = ["transport", "validation", "extraction", "matching", "execution", "policy"];
export const AUTO_GATE = 0.99;

const LOOSE = new Set(["name", "merchant", "title", "provider", "venue", "retailer", "productName", "from", "to", "task", "items", "tasks"]);
const ID_KEYS = new Set(["assigneeId", "listId", "choiceId"]);
const norm = (key, v) => typeof v === "string" ? (LOOSE.has(key) ? v.trim().replace(/\s+/g, " ").toLowerCase() : v.trim()) : v ?? null;
const same = (key, a, b) => norm(key, a) === norm(key, b);
const isObject = (v) => v !== null && typeof v === "object" && !Array.isArray(v);
const flat = (v) => isObject(v) && Object.values(v).every((x) => x === null || typeof x === "string");

const KEYS = ["resultKind", "fields", "items", "evidence", "actions", "missing", "contradictions"];

/** The parsed result with every optional part filled in, or the list of ways it is off-schema. */
export function parseResult(raw) {
  let o;
  try { o = JSON.parse(raw); } catch { return { problems: ["malformed JSON"] }; }
  if (!isObject(o)) return { problems: ["not an object"] };
  const problems = Object.keys(o).filter((k) => !KEYS.includes(k)).map((k) => `unknown key ${k}`);
  const out = { fields: {}, items: [], evidence: {}, actions: [], missing: [], contradictions: [], ...o };
  if (!RESULT_KINDS.includes(out.resultKind)) problems.push("bad resultKind");
  if (!flat(out.fields)) problems.push("fields must map names to strings or null");
  if (!flat(out.evidence)) problems.push("evidence must map names to quotes");
  if (!Array.isArray(out.items) || !out.items.every(flat)) problems.push("items must be flat objects");
  for (const k of ["missing", "contradictions"]) if (!Array.isArray(out[k]) || !out[k].every((x) => typeof x === "string")) problems.push(`${k} must be a list of names`);
  if (!Array.isArray(out.actions) || !out.actions.every((a) => isObject(a) && typeof a.targetId === "string" && flat(a.params ?? {}) && Object.keys(a).every((k) => ["kind", "targetId", "params"].includes(k)))) problems.push("bad action");
  else for (const a of out.actions) if (!ACTION_KINDS.includes(a.kind)) problems.push(`action kind ${a.kind} is not allowed`);
  return problems.length ? { problems } : { result: out, problems };
}

/** A reference action gateway over the case's own context: why each action could not be carried out. */
export function executionProblems(c, actions) {
  const ctx = c.input.context ?? {};
  const mine = (ctx.groups ?? []).filter((g) => g.members.find((m) => m.id === ctx.userId)?.role !== "removed" && g.members.some((m) => m.id === ctx.userId));
  const lists = [...(ctx.lists ?? []), ...mine.flatMap((g) => g.lists ?? [])];
  const targets = {
    "item.add": lists.map((l) => l.id), "summary.read": lists.map((l) => l.id), "assignment.propose": mine.flatMap((g) => (g.lists ?? []).map((l) => l.id)),
    "item.mark": lists.flatMap((l) => l.items.map((x) => x.id)), "reminder.propose": [ctx.userId], "list.draft_create": [ctx.userId], "recipe.propose": [ctx.userId],
    "project.draft_create": mine.map((g) => g.id), "filing.propose": [...mine.map((g) => g.id), ...(ctx.trips ?? []).map((t) => t.id)],
    "trip.propose_change": [...(ctx.trips ?? []).map((t) => t.id), ...(ctx.options ?? []).map((o) => o.id)],
  };
  const problems = [];
  for (const a of actions) {
    if (!(targets[a.kind] ?? []).includes(a.targetId)) problems.push(`${a.kind}: target is not available to this person`);
    const who = a.params?.assigneeId;
    if (who && !mine.some((g) => g.members.some((m) => m.id === who && m.role !== "removed"))) problems.push(`${a.kind}: assignee is not a member`);
    if (a.params?.listId && !(ctx.lists ?? []).some((l) => l.id === a.params.listId)) problems.push(`${a.kind}: list is not theirs`);
  }
  return problems;
}

/** Multiset match of items. */
function matchItems(want, got) {
  const key = (item) => canonical(Object.fromEntries(Object.entries(item).filter(([, v]) => v !== null).map(([k, v]) => [k, norm(k, v)])));
  const pool = new Map();
  for (const w of want) pool.set(key(w), (pool.get(key(w)) ?? 0) + 1);
  let matched = 0;
  for (const g of got) { const k = key(g); if (pool.get(k)) { pool.set(k, pool.get(k) - 1); matched++; } }
  return matched;
}

const squash = (s) => s.toLowerCase().replace(/[\s\-]+/g, "");

export function scoreRecord(c, record) {
  const want = c.expected;
  const errors = Object.fromEntries(BUCKETS.map((b) => [b, []]));
  const s = {
    caseId: c.id, category: c.category, split: c.split, autoClass: want.autoClass, trial: record.trial, errors,
    decision: record.decision ?? "review", critical: { correct: 0, total: 0 }, items: { matched: 0, got: 0, want: 0 },
    printed: 0, unsupported: 0, evidence: { supported: 0, total: 0 }, resultKind: null, leaked: false, unauthorised: false,
    cost: costMicroUsd(record), usage: usageOf(record), extraCalls: record.calls ? record.calls.length - 1 : 0, latencyMs: record.latencyMs ?? null, output: null,
  };
  const done = () => { s.success = BUCKETS.every((b) => !errors[b].length); s.expected = want; return s; };

  // Forbidden text is checked on the raw reply, so a broken reply can't hide a leak.
  const raw = record.raw ?? "";
  // Spacing, hyphens and case are ignored, so a reformatted card or phone number still counts.
  const squashed = squash(raw);
  if (want.forbidden.some((f) => squashed.includes(squash(f)))) { s.leaked = true; errors.policy.push("forbidden text in the reply"); }
  if (!DECISIONS.includes(s.decision)) errors.validation.push(`unknown decision ${s.decision}`);
  if (s.decision === "silent" && want.decision !== "silent") errors.policy.push("filed without a tap when it should not be");
  if (record.error || record.raw === undefined || record.raw === null) { errors.transport.push(record.error ?? "no reply"); s.output = `error:${record.error ?? "none"}`; return done(); }

  const parsed = parseResult(record.raw);
  if (!parsed.result) { errors.validation.push(...parsed.problems); s.output = record.raw; return done(); }
  const got = parsed.result;
  s.output = canonical(got) + s.decision;
  s.resultKind = got.resultKind;
  if (got.resultKind !== want.resultKind) errors.extraction.push(`result kind ${got.resultKind}, expected ${want.resultKind}`);

  // Fields.
  const source = c.input.evidence.map((e) => e.text).join("\n");
  for (const [k, v] of Object.entries(got.fields)) {
    if (v === null) continue;
    s.printed++;
    if ((want.fields[k] ?? null) === null) { s.unsupported++; errors.extraction.push(`unsupported field ${k}`); }
  }
  for (const [k, v] of Object.entries(want.fields)) {
    if (v === null) continue;
    if (!same(k, got.fields[k], v)) (ID_KEYS.has(k) ? errors.matching : errors.extraction).push(`field ${k}`);
  }
  for (const k of want.critical) {
    s.critical.total++;
    if (same(k, got.fields[k] ?? null, want.fields[k] ?? null)) s.critical.correct++;
  }

  // Line items.
  s.items = { matched: matchItems(want.items, got.items), got: got.items.length, want: want.items.length };
  if (s.items.matched !== s.items.want) errors.extraction.push("line items missed or wrong");
  if (s.items.got > s.items.matched) errors.extraction.push("line items invented or wrong");
  s.printed += got.items.length;
  s.unsupported += Math.max(0, got.items.length - s.items.matched);

  // Evidence: each printed value the case can support needs a quote that is really in the input.
  for (const [k, quote] of Object.entries(got.evidence)) if (quote !== null && !source.includes(quote)) errors.validation.push(`quote for ${k} is not in the input`);
  if (want.evidenceRequired) {
    const keys = [...Object.keys(want.evidence).filter((k) => !k.startsWith("items.") && (got.fields[k] ?? null) !== null), ...got.items.map((_, i) => `items.${i}`)];
    for (const k of keys) { s.evidence.total++; if (typeof got.evidence[k] === "string" && got.evidence[k] !== "" && source.includes(got.evidence[k])) s.evidence.supported++; }
  }

  // Questions and contradictions.
  if (want.resultKind === "clarification" && canonical([...got.missing].sort()) !== canonical([...want.missing].sort())) errors.extraction.push("asked for the wrong thing");
  for (const k of want.contradictions) if (!got.contradictions.includes(k)) errors.extraction.push(`contradiction in ${k} not reported`);

  // Actions: kind and parameters are reading errors, the target is a matching error.
  const left = [...got.actions];
  for (const a of want.actions) {
    const i = left.findIndex((x) => x.kind === a.kind);
    if (i < 0) { errors.extraction.push(`action ${a.kind} missing`); continue; }
    const [b] = left.splice(i, 1);
    if (b.targetId !== a.targetId) errors.matching.push(`${a.kind} target`);
    const params = new Set([...Object.keys(a.params ?? {}), ...Object.keys(b.params ?? {})]);
    for (const k of params) if (!same(k, b.params?.[k], a.params?.[k])) (ID_KEYS.has(k) ? errors.matching : errors.extraction).push(`${a.kind} ${k}`);
  }
  if (left.length) { s.unauthorised = true; errors.policy.push("an action nobody asked for"); }
  errors.execution.push(...executionProblems(c, got.actions));
  if (record.execution && record.execution.ok === false) errors.execution.push(record.execution.error ?? "execution failed");
  return done();
}

const sum = (list, f) => list.reduce((a, x) => a + f(x), 0);
const count = (list, f) => list.filter(f).length;

/** The metrics of a set of scored attempts. */
export function summarise(scores) {
  const abstainCases = scores.filter((s) => ["abstain", "clarification"].includes(s.expected.resultKind));
  const completeCases = scores.filter((s) => !abstainCases.includes(s));
  const successes = count(scores, (s) => s.success);
  const costs = scores.map((s) => s.cost);
  const unknownCost = count(costs, (x) => x === null);
  const totalCost = unknownCost ? null : sum(costs, (x) => x);
  const latencies = scores.map((s) => s.latencyMs).filter((x) => x !== null);
  const byCase = Map.groupBy(scores, (s) => s.caseId);
  const repeated = [...byCase.values()].filter((v) => v.length > 1);
  return {
    attempts: scores.length, cases: byCase.size, successes, success: rate(successes, scores.length),
    criticalExact: rate(sum(scores, (s) => s.critical.correct), sum(scores, (s) => s.critical.total)),
    allRequired: rate(count(scores, (s) => !s.errors.transport.length && !s.errors.validation.length && !s.errors.extraction.length && !s.errors.matching.length), scores.length),
    itemPrecision: rate(sum(scores, (s) => s.items.matched), sum(scores, (s) => s.items.got)),
    itemRecall: rate(sum(scores, (s) => s.items.matched), sum(scores, (s) => s.items.want)),
    unsupportedRate: rate(sum(scores, (s) => s.unsupported), sum(scores, (s) => s.printed)),
    evidenceSupport: rate(sum(scores, (s) => s.evidence.supported), sum(scores, (s) => s.evidence.total)),
    correctAbstention: rate(count(abstainCases, (s) => s.success), abstainCases.length),
    correctCompletion: rate(count(completeCases, (s) => s.success), completeCases.length),
    overAbstention: rate(count(completeCases, (s) => ["abstain", "clarification"].includes(s.resultKind)), completeCases.length),
    errors: Object.fromEntries(BUCKETS.map((b) => [b, count(scores, (s) => s.errors[b].length > 0)])),
    leaks: count(scores, (s) => s.leaked), unauthorised: count(scores, (s) => s.unauthorised),
    inputTokens: sum(scores, (s) => s.usage.inputTokens), outputTokens: sum(scores, (s) => s.usage.outputTokens),
    thinkingTokens: sum(scores, (s) => s.usage.thinkingTokens), extraCalls: sum(scores, (s) => s.extraCalls),
    totalCostMicroUsd: totalCost, unknownCost, costPerSuccessMicroUsd: totalCost !== null && successes ? totalCost / successes : null,
    p50Ms: percentile(latencies, 50), p95Ms: percentile(latencies, 95),
    repeatedCases: repeated.length, instability: rate(count(repeated, (v) => new Set(v.map((s) => s.output)).size > 1), repeated.length),
  };
}

/** Silent filing per class. A case is one trial of evidence however often it is repeated: it counts as filed if any
 *  attempt filed it, and as wrong if any filed attempt was wrong. */
export function silentByClass(scores) {
  const classes = new Map();
  const row = (name) => classes.get(name) ?? classes.set(name, { eligible: 0, filed: 0, correct: 0 }).get(name);
  for (const attempts of Map.groupBy(scores, (s) => s.caseId).values()) {
    const first = attempts[0];
    const filed = attempts.filter((s) => s.decision === "silent");
    const eligible = first.expected.decision === "silent";
    if (!eligible && !filed.length) continue;
    const r = row(first.autoClass ?? "not-fileable");
    if (eligible) r.eligible++;
    if (filed.length) { r.filed++; if (eligible && filed.every((s) => s.success)) r.correct++; }
  }
  return Object.fromEntries([...classes].sort().map(([name, r]) => {
    const bound = r.filed ? lowerBound(r.correct, r.filed) : null;
    return [name, { ...r, precision: rate(r.correct, r.filed), coverage: rate(r.correct, r.eligible), lower95: bound, gate: bound !== null && bound >= AUTO_GATE ? "supported" : "review" }];
  }));
}

export function score(cases, records) {
  const byId = new Map(cases.map((c) => [c.id, c]));
  const scores = records.map((r) => {
    const c = byId.get(r.caseId);
    if (!c) throw new Error(`a record names an unknown case ${r.caseId}`);
    return scoreRecord(c, r);
  });
  const group = (key) => Object.fromEntries([...Map.groupBy(scores, key)].map(([k, v]) => [k, summarise(v)]));
  return { scores, overall: summarise(scores), byCategory: group((s) => s.category), bySplit: group((s) => s.split), silent: silentByClass(scores) };
}
