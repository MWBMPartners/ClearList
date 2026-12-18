import assert from "node:assert/strict";
import { mkdtemp, readFile, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { worstCaseMicroUsd } from "../functions/_shared/inbox/cost.ts";
import { createModelClient } from "../functions/_shared/inbox/model.ts";
import {
  liveGuard, loadFixtures, main, MODEL_SETS, renderReport, runBench, score, SIMULATED_LABEL, withBudget,
} from "../bench/inbox-bench.mjs";

// The benchmark harness (S2-15): recorded mode is the default and never touches the network; live mode refuses without
// the flag, the budget and the key; the budget cap stops further calls; the report has the promised shape. Live mode is
// never run here.

const SUBSET = ["flight", "grocery", "recipe-jsonld", "cancelled", "shopping-list"];
const KEY = "sk-ant-test-key-never-printed";

/** Replaces fetch with a counter that throws, for the length of one test. */
function noFetch(t) {
  const real = globalThis.fetch;
  const seen = { calls: 0 };
  globalThis.fetch = () => { seen.calls++; throw new Error("network is forbidden in these tests"); };
  t.after(() => { globalThis.fetch = real; });
  return seen;
}
const sink = () => { const out = { log: [], error: [] }; return { out, io: { log: (m) => out.log.push(m), error: (m) => out.error.push(m) } }; };

test("recorded mode runs a subset through the real router with no network call, and records the metrics", async (t) => {
  const net = noFetch(t);
  const { items } = await loadFixtures(SUBSET);
  assert.equal(items.length, SUBSET.length);
  const run = await runBench({ items, modelSets: ["sonnet"] });
  assert.equal(net.calls, 0);
  assert.equal(run.rows.length, SUBSET.length * 2, "each fixture runs on both lanes");
  const by = (id, lane = "instant") => run.rows.find((r) => r.id === id && r.lane === lane);
  for (const r of run.rows) {
    for (const k of ["path", "inputTokens", "outputTokens", "imageTokens", "retries", "escalated", "batch", "costMicroUsd", "precision", "coverage", "abstained", "decision"]) assert.ok(k in r, `${r.id} has ${k}`);
  }
  assert.equal(by("recipe-jsonld").path, "deterministic");
  assert.equal(by("recipe-jsonld").costMicroUsd, 0);
  assert.equal(by("flight").path, "model");
  assert.ok(by("flight").costMicroUsd > 0 && by("flight").inputTokens > 0 && by("flight").outputTokens > 0);
  assert.equal(by("flight").batch, false);
  assert.equal(by("flight", "overnight").batch, true, "the overnight lane goes through the batch lane");
  assert.ok(by("flight", "overnight").costMicroUsd < by("flight").costMicroUsd, "batch bills half");
  assert.deepEqual([by("flight").precision, by("flight").coverage], [1, 1]);
  assert.equal(by("flight").decision, "auto");
  // S2-10: the note is read deterministically now (a heading and short lines), so nothing is abstained and no model is called.
  assert.deepEqual([by("shopping-list").path, by("shopping-list").abstained, by("shopping-list").costMicroUsd], ["deterministic", false, 0]);
  assert.equal(by("shopping-list").decision, "review");
  assert.equal(by("cancelled").decision, "review");
  assert.ok(MODEL_SETS.sonnet.escalate === null);
});

test("the default command writes the simulated report and never calls fetch", async (t) => {
  const net = noFetch(t);
  const stubbed = globalThis.fetch;
  const dir = await mkdtemp(join(tmpdir(), "bench-"));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const { out, io } = sink();
  const file = join(dir, "r.md");
  assert.equal(await main(["--only", SUBSET.join(","), "--out", file], {}, io), 0);
  assert.equal(net.calls, 0);
  assert.equal(globalThis.fetch, stubbed, "fetch is put back after the run");
  const text = await readFile(file, "utf8");
  assert.match(out.log[0], /SIMULATED/);
  assert.ok(text.includes(SIMULATED_LABEL));
});

test("live mode refuses without the flag, the budget and the key, and never prints the key", async (t) => {
  const net = noFetch(t);
  for (const [argv, env, missing] of [
    [[], { INBOX_BENCH_BUDGET_USD: "5", ANTHROPIC_API_KEY: KEY }, null], // not live at all: recorded mode, so it runs
    [["--live"], {}, ["INBOX_BENCH_BUDGET_USD", "ANTHROPIC_API_KEY"]],
    [["--live"], { ANTHROPIC_API_KEY: KEY }, ["INBOX_BENCH_BUDGET_USD"]],
    [["--live"], { INBOX_BENCH_BUDGET_USD: "5" }, ["ANTHROPIC_API_KEY"]],
    [["--live"], { INBOX_BENCH_BUDGET_USD: "0", ANTHROPIC_API_KEY: KEY }, ["INBOX_BENCH_BUDGET_USD"]],
    [["--live"], { INBOX_BENCH_BUDGET_USD: "lots", ANTHROPIC_API_KEY: KEY }, ["INBOX_BENCH_BUDGET_USD"]],
    [["--live"], { INBOX_BENCH_BUDGET_USD: "5", ANTHROPIC_API_KEY: "  " }, ["ANTHROPIC_API_KEY"]],
    [["--live"], { INBOX_BENCH_BUDGET_USD: "-3", ANTHROPIC_API_KEY: KEY }, ["INBOX_BENCH_BUDGET_USD"]],
  ]) {
    const g = liveGuard(argv, env);
    if (missing === null) { assert.equal(g.ok, false); assert.ok(g.problems.some((p) => p.includes("--live"))); continue; }
    assert.equal(g.ok, false, JSON.stringify([argv, Object.keys(env)]));
    for (const m of missing) assert.ok(g.problems.some((p) => p.includes(m)), `${m} is named`);
    assert.equal(g.problems.length, missing.length);
    const { out, io } = sink();
    assert.equal(await main(argv, env, io), 2, "exit code 2, nothing run");
    assert.match(out.error.join("\n"), /live mode refused/);
    assert.ok(!out.error.concat(out.log).join("\n").includes(KEY), "the key is never printed");
  }
  assert.deepEqual(liveGuard(["--live"], { INBOX_BENCH_BUDGET_USD: "20", ANTHROPIC_API_KEY: KEY }), { ok: true, budgetUsd: 20 });
  assert.equal(net.calls, 0);
});

test("the budget cap refuses a call that could pass it, then every later call", async () => {
  const { items } = await loadFixtures(["flight"]);
  const sent = [];
  const inner = createModelClient({ mode: "simulated" });
  const spy = { ...inner, mode: inner.mode, countTokens: (b, h) => inner.countTokens(b, h), send: (b) => { sent.push(b); return inner.send(b); }, submitBatch: (r) => inner.submitBatch(r), pollBatch: (i) => inner.pollBatch(i) };

  // A cap below one call's worst case: nothing is sent at all.
  const tiny = withBudget(spy, 100);
  const run = await runBench({ items, modelSets: ["sonnet"], clientFor: () => tiny, shouldStop: () => tiny.state.stopped });
  assert.equal(sent.length, 0, "no call passed the guard");
  assert.equal(tiny.state.stopped, true);
  assert.ok(tiny.state.refused >= 1);
  assert.ok(run.rows.every((r) => r.path !== "model" || r.costMicroUsd === 0), "a refused call costs nothing");
  assert.equal(run.stopped, true, "the harness stops asking after the first refusal");
  assert.equal(run.rows.length, 1, "it stopped before the next fixture and lane");

  // A cap for exactly one call: the first is sent, the next is refused, and spending never passes the cap.
  const body = (await (async () => { const r = []; const probe = { ...inner, send: (b) => { r.push(b); return inner.send(b); } }; await runBench({ items, lanes: ["instant"], clientFor: () => probe }); return r[0]; })());
  const worst = worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens: await inner.countTokens(body), maxTokens: body.max_tokens, fallback: false });
  const one = withBudget(spy, worst + 100);
  const first = await one.send(body);
  assert.ok(first.ok);
  assert.ok(one.state.spentMicroUsd > 0 && one.state.spentMicroUsd <= worst + 100);
  const before = sent.length;
  const second = await one.send(body);
  assert.deepEqual([second.ok, second.error], [false, "canceled"]);
  assert.equal(sent.length, before, "the second call never reached the client");
  assert.equal(one.state.stopped, true);
  assert.equal((await one.send(body)).ok, false, "it stays stopped");
  assert.throws(() => withBudget(spy, 0), /positive/);
});

test("the batch lane is guarded too: a batch that could pass the cap is not submitted", async () => {
  const { items } = await loadFixtures(["flight"]);
  const inner = createModelClient({ mode: "simulated" });
  let submitted = 0;
  const spy = { ...inner, mode: inner.mode, countTokens: (b, h) => inner.countTokens(b, h), send: (b) => inner.send(b), submitBatch: (r) => { submitted++; return inner.submitBatch(r); }, pollBatch: (i) => inner.pollBatch(i) };
  const guard = withBudget(spy, 50);
  const run = await runBench({ items, modelSets: ["sonnet"], lanes: ["overnight"], clientFor: () => guard, shouldStop: () => guard.state.stopped });
  assert.equal(submitted, 0);
  assert.equal(guard.state.stopped, true);
  assert.notEqual(run.rows[0].status, "extracted", "nothing was extracted without a call");
});

test("scoring: precision counts wrong printed fields, coverage counts missed expected ones", () => {
  const s = score({ a: "1", b: "2", c: "3", "x.place": "ignored" }, { a: "1", b: "x", d: "4" });
  assert.equal(s.printed, 3);
  assert.equal(s.correct, 1);
  assert.equal(Math.round(s.precision * 100), 33);
  assert.equal(Math.round(s.coverage * 100), 33);
  assert.deepEqual(score(null, { a: "1" }), { printed: 0, expected: 1, correct: 0, precision: null, coverage: 0, wrong: [] });
});

test("the report has the promised shape, labels every number simulated and carries the live command", async () => {
  const { items } = await loadFixtures();
  const run = await runBench({ items, modelSets: ["sonnet", "haiku-first"] });
  const text = renderReport(run, { mode: "recorded", fixtureCount: items.length });
  for (const h of ["## Method", "## Results by type, instant lane", "## Results by type, overnight lane", "## Monthly cost model against 70p", "## Proposed conservative auto-filing thresholds", "## Running the live benchmark"]) {
    assert.ok(text.includes(h), h);
  }
  // Every results and cost heading is labelled simulated, and nothing claims to be measured.
  for (const line of text.split("\n").filter((l) => /^## (Results|Monthly cost)/.test(l))) assert.ok(line.includes(SIMULATED_LABEL), line);
  assert.ok(text.startsWith("# Smart Inbox benchmark (S2-15)\n\n> **SIMULATED, not measured: needs the live run (B4).**"));
  assert.ok(!/MEASURED \(live/.test(text));
  const rows = text.split("\n").filter((l) => /^\| [\w-]+ \(/.test(l));
  assert.equal(rows.length, items.length * 2, "one row per fixture per lane");
  assert.ok(text.includes("typical month (20)") && text.includes("worst month (40)") && text.includes("70p"));
  assert.ok(text.includes("INBOX_BENCH_BUDGET_USD=20 ANTHROPIC_API_KEY=... node supabase/bench/inbox-bench.mjs --live"));
  assert.ok(!text.includes(KEY));
  // The worst case never passes the owner's 70p at the ceilings.
  const m = text.match(/At the ceilings the worst month is ([\d.]+)p/);
  assert.ok(m && Number(m[1]) <= 70);
  // Fixtures use no real-looking identifiers: every fixture file is listed and example-only.
  const manifest = JSON.parse(await readFile(new URL("../bench/fixtures/manifest.json", import.meta.url), "utf8"));
  assert.ok(manifest.items.length >= 15);
  for (const need of ["flight", "flight-pdf", "hotel", "train", "event", "amended", "cancelled", "grocery", "restaurant", "multipage", "handwritten", "recipe-jsonld", "recipe-text", "plain-link", "shopping-list", "unknown"]) {
    assert.ok(manifest.items.some((i) => i.id === need), `fixture ${need}`);
  }
});
