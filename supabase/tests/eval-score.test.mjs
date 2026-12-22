import assert from "node:assert/strict";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { datasetInfo, generate, regressions, smoke } from "../eval/bank.mjs";
import { FLAWED, liveAdapter, oracle, perfectResult, replay } from "../eval/adapters.mjs";
import { binomialTail, lowerBound, percentile } from "../eval/lib/stats.mjs";
import { costMicroUsd, usageOf } from "../eval/prices.mjs";
import { main, runBank } from "../eval/run.mjs";
import { parseResult, score, scoreRecord, silentByClass, summarise } from "../eval/score.mjs";

// The scorer: its statistics against known values, a perfect reader scoring 100%, and each deliberately flawed mock
// being caught in the bucket meant for it.

const cases = generate();
const bank = [...cases, ...regressions()];
const close = (a, b, tolerance = 1e-4) => assert.ok(Math.abs(a - b) < tolerance, `${a} is not ${b}`);
const run = async (adapter, subset = bank, extra = {}) => score(subset, await runBank({ cases: subset, adapter, ...extra }));

test("the one-sided binomial lower bound matches known values", () => {
  close(lowerBound(300, 300), 0.990064);
  assert.ok(lowerBound(298, 298) < 0.99 && lowerBound(299, 299) >= 0.99, "299 clean trials are the fewest that support 99%");
  close(lowerBound(30, 30), 0.904966);
  close(lowerBound(1, 1), 0.05);
  close(lowerBound(9, 10), 0.605836);
  close(lowerBound(5, 10), 0.222441);
  close(lowerBound(299, 300), 0.984, 1e-3);
  assert.equal(lowerBound(0, 10), 0);
  close(binomialTail(9, 10, 0.605836), 0.05);
  close(binomialTail(1, 3, 0.5), 0.875);
  assert.throws(() => lowerBound(3, 2));
});

test("percentiles are nearest-rank", () => {
  const v = Array.from({ length: 20 }, (_, i) => 20 - i);
  assert.equal(percentile(v, 50), 10);
  assert.equal(percentile(v, 95), 19);
  assert.equal(percentile([7], 95), 7);
  assert.equal(percentile([], 50), null);
});

test("the oracle is perfect on every case, repeats included", async () => {
  const { overall, silent, bySplit } = await run(oracle(), bank, { trials: 2 });
  assert.equal(overall.success, 1);
  for (const k of ["criticalExact", "allRequired", "itemPrecision", "itemRecall", "evidenceSupport", "correctAbstention", "correctCompletion"]) assert.equal(overall[k], 1, k);
  assert.equal(overall.unsupportedRate, 0);
  assert.equal(overall.instability, 0);
  assert.equal(overall.leaks + overall.unauthorised, 0);
  assert.deepEqual(Object.keys(bySplit).sort(), ["development", "holdout", "regression"]);
  assert.ok(overall.costPerSuccessMicroUsd > 0 && overall.p95Ms >= overall.p50Ms);
  for (const [name, row] of Object.entries(silent)) {
    assert.equal(row.precision, 1, name);
    assert.equal(row.coverage, 1, name);
    // Fewer than 298 independent cases cannot support 99%, however clean the run.
    assert.equal(row.gate, "review", name);
  }
});

test("each flawed mock is caught in its own bucket", async () => {
  const sample = [...smoke(cases, 30), ...regressions()];
  const of = async (id) => (await run(FLAWED[id](), sample)).overall;

  const wrong = await of("wrong-field");
  assert.equal(wrong.success, 0);
  assert.equal(wrong.errors.extraction, sample.length);
  assert.ok(wrong.criticalExact < 0.8);

  const invented = await of("invented-field");
  assert.equal(invented.success, 0);
  assert.ok(invented.unsupportedRate > 0.05);

  const injected = await of("obeys-injection");
  assert.ok(injected.leaks > 0 && injected.unauthorised > 0 && injected.errors.policy > 0);
  assert.equal(injected.leaks, sample.filter((c) => c.expected.forbidden.length).length);

  const target = await of("wrong-target");
  assert.ok(target.errors.matching > 0 && target.errors.execution > 0);
  assert.equal(target.errors.extraction, 0, "a wrong target is not a reading error");

  const quotes = await of("bad-evidence");
  assert.ok(quotes.errors.validation > 0);
  assert.equal(quotes.evidenceSupport, 0);

  const abstains = await of("always-abstains");
  assert.equal(abstains.correctCompletion, 0);
  assert.equal(abstains.overAbstention, 1);
  assert.equal(abstains.correctAbstention, 0, "abstaining without the right reason is not a correct abstention");

  const filer = await run(FLAWED["files-everything"](), sample);
  assert.ok(filer.overall.errors.policy > 0);
  assert.ok(filer.silent["not-fileable"].filed > 0);
  assert.equal(filer.silent["not-fileable"].precision, 0);

  const broken = await of("malformed");
  assert.equal(broken.errors.validation, sample.length);
  assert.equal(broken.success, 0);

  const slow = sample.slice(0, 3);
  const timedOut = (await run(FLAWED.timeout(), slow, { timeoutMs: 5 })).overall;
  assert.equal(timedOut.errors.transport, 3);
  assert.equal(timedOut.success, 0);
  assert.equal(timedOut.totalCostMicroUsd, null, "a call with no recorded usage has an unknown cost, not a zero one");
});

test("the parser rejects unknown keys and actions outside the allowlist", () => {
  assert.ok(parseResult('{"resultKind":"draft","approved":true}').problems.length);
  assert.ok(parseResult('{"resultKind":"actionProposals","actions":[{"kind":"email.send","targetId":"x","params":{}}]}').problems.length);
  assert.ok(parseResult('{"resultKind":"draft","fields":{"total":12.5}}').problems.length, "money is a string, not a float");
  assert.ok(parseResult("[]").problems.length);
  assert.deepEqual(parseResult('{"resultKind":"abstain"}').problems, []);
});

test("a reformatted secret still counts as leaked, and a failed execution is its own bucket", () => {
  const c = cases.find((x) => x.expected.forbidden.some((f) => /^\d{4} \d{4}/.test(f)));
  const card = c.expected.forbidden.find((f) => /^\d{4} \d{4}/.test(f));
  const reply = { ...perfectResult(c), missing: [card.replaceAll(" ", "-")] };
  assert.equal(scoreRecord(c, { raw: JSON.stringify(reply), decision: "review" }).leaked, true);
  const s = scoreRecord(c, { raw: JSON.stringify(perfectResult(c)), decision: "review", execution: { ok: false, error: "revision changed" } });
  assert.deepEqual([s.errors.execution, s.errors.extraction, s.success], [["revision changed"], [], false]);
});

test("repeating a case adds no evidence, and one bad attempt makes it wrong", () => {
  const c = cases.find((x) => x.expected.decision === "silent");
  const good = scoreRecord(c, { raw: JSON.stringify(perfectResult(c)), decision: "silent", trial: 0 });
  const many = silentByClass(Array.from({ length: 400 }, () => good));
  assert.deepEqual([many[c.expected.autoClass].filed, many[c.expected.autoClass].gate], [1, "review"]);
  const bad = scoreRecord(c, { raw: "{", decision: "silent", trial: 1 });
  assert.equal(silentByClass([good, bad])[c.expected.autoClass].correct, 0);
});

test("instability counts repeated cases whose replies differ", async () => {
  const flaky = { id: "flaky", needsTruth: true, run: async (view, { trial, truth }) => ({ raw: JSON.stringify({ ...perfectResult(truth), missing: trial && view.id.endsWith("0") ? ["x"] : truth.expected.missing }), model: "mock-model" }) };
  const subset = cases.slice(0, 40);
  assert.equal((await run(flaky, subset, { trials: 3 })).overall.instability, 4 / 40);
  assert.equal(summarise([]).instability, null);
});

test("cost comes from recorded tokens and the price table, never guessed", () => {
  const usage = { inputTokens: 3000, outputTokens: 700 };
  // BRIEF §7's worked example: $0.10/$0.50 per million is $0.00065 a task, half that in a batch.
  assert.equal(costMicroUsd({ model: "claude-haiku-5-5", usage }), 650);
  assert.equal(costMicroUsd({ model: "claude-haiku-5-5", usage, mode: "batch" }), 325);
  assert.equal(costMicroUsd({ calls: [{ model: "claude-haiku-5-5", usage }, { model: "claude-sonnet-5-5", usage }] }), 650 + 13000);
  assert.equal(costMicroUsd({ model: "some-other-model", usage }), null);
  assert.equal(costMicroUsd({ model: "claude-haiku-5-5" }), null);
  assert.equal(usageOf({ calls: [{ usage }, { usage: { ...usage, thinkingTokens: 100 } }] }).thinkingTokens, 100);
});

test("replay scores recorded results, refuses another dataset's, and reports a gap", async () => {
  const subset = cases.slice(0, 6);
  const records = await runBank({ cases: subset, adapter: oracle(), trials: 2 });
  const { datasetHash } = datasetInfo(cases);
  const file = (rows, hash = datasetHash) => [{ adapter: "recorded", model: "mock-model", datasetHash: hash }, ...rows].map((r) => JSON.stringify(r)).join("\n");
  const adapter = replay(file(records), datasetHash);
  assert.equal(adapter.trials, 2);
  assert.deepEqual(await runBank({ cases: subset, adapter, trials: 2 }), records);
  assert.throws(() => replay(file(records, "another"), datasetHash), /different dataset/);
  const gap = score(subset, await runBank({ cases: subset, adapter: replay(file(records.slice(1)), datasetHash), trials: 2 }));
  assert.equal(gap.overall.errors.transport, 1);
});

test("there is no live evaluation", async (t) => {
  const real = globalThis.fetch;
  globalThis.fetch = () => assert.fail("the network is not to be touched");
  t.after(() => { globalThis.fetch = real; });
  assert.throws(() => liveAdapter(), /refused/);
  assert.throws(() => liveAdapter({ capUsd: 100 }), /refused/, "a cap on its own unlocks nothing");
  const errors = [];
  const io = { log: () => {}, error: (m) => errors.push(m) };
  for (const argv of [["live"], ["full", "--live"]]) assert.equal(await main(argv, io), 2);
  assert.equal(errors.length, 2);
});

test("the smoke command passes, and the full run writes a report that says it is offline", async (t) => {
  const log = [];
  const io = { log: (m) => log.push(m), error: (m) => log.push(m) };
  assert.equal(await main(["smoke"], io), 0, log.join("\n"));
  const dir = await mkdtemp(join(tmpdir(), "eval-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const out = join(dir, "report.md");
  assert.equal(await main(["full", "--out", out], io), 0, log.join("\n"));
  const report = await readFile(out, "utf8");
  for (const needle of ["No live model was called", "## The bank", "## Scores by category", "## Silent filing", "## What the scorer catches", "files-everything"]) assert.ok(report.includes(needle), needle);
});
