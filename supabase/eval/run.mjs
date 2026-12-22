#!/usr/bin/env node
// The offline runner. Nothing here calls a model or the network.
//
//   node supabase/eval/run.mjs smoke                          a few development cases per category, oracle and mocks
//   node supabase/eval/run.mjs full [--out file] [--trials 2] the whole bank; writes a report (default eval/out/report.md)
//   node supabase/eval/run.mjs record --out file.jsonl        save the oracle's records (the replay file format)
//   node supabase/eval/run.mjs replay file.jsonl [--out file] score recorded results
//   node supabase/eval/run.mjs lock                           pin the holdout for the current DATASET_VERSION

import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { datasetInfo, generate, inventory, lockProblem, readLock, regressions, smoke } from "./bank.mjs";
import { publicView } from "./lib/case.mjs";
import { FLAWED, liveAdapter, oracle, replay } from "./adapters.mjs";
import { AUTO_GATE, BUCKETS, score } from "./score.mjs";
import { PRICE_TABLE } from "./prices.mjs";

/** One record per case and trial. A reply that misses the deadline is recorded as a timeout. */
export async function runBank({ cases, adapter, trials = 1, timeoutMs = 30_000 }) {
  const records = [];
  for (const c of cases) {
    const view = publicView(c);
    for (let trial = 0; trial < trials; trial++) {
      let timer;
      const deadline = new Promise((resolve) => { timer = setTimeout(() => resolve({ error: "timeout", latencyMs: timeoutMs, model: "mock-model" }), timeoutMs); });
      const reply = await Promise.race([
        Promise.resolve().then(() => adapter.run(structuredClone(view), { trial, truth: adapter.needsTruth ? c : undefined })).catch((e) => ({ error: `adapter: ${e.message}`, latencyMs: null })),
        deadline,
      ]);
      clearTimeout(timer);
      records.push({ ...reply, caseId: c.id, trial });
    }
  }
  return records;
}

const pct = (x) => x === null || x === undefined ? "n/a" : `${(x * 100).toFixed(1)}%`;
const usd = (x) => x === null ? "unknown" : `$${(x / 1e6).toFixed(6)}`;
const table = (head, rows) => [`| ${head.join(" | ")} |`, `| ${head.map(() => "---").join(" | ")} |`, ...rows.map((r) => `| ${r.join(" | ")} |`)].join("\n");

const metricRow = (name, m) => [name, m.attempts, pct(m.success), pct(m.criticalExact), pct(m.allRequired), pct(m.itemPrecision), pct(m.itemRecall), pct(m.unsupportedRate), pct(m.evidenceSupport), pct(m.correctAbstention), pct(m.correctCompletion)];
const METRICS = ["", "attempts", "success", "critical exact", "all required", "item precision", "item recall", "unsupported", "evidence", "right abstention", "right completion"];

export function renderReport({ title, info, cases, results, mocks = [], run = null }) {
  const o = results.overall;
  const out = [
    `# ${title}`,
    "",
    "> Offline run. No live model was called, and every case is synthetic. Token counts, latency and cost from mocks are invented to exercise the arithmetic.",
    "",
    `Dataset ${info.version}, content ${info.datasetHash.slice(0, 12)}, holdout ${info.holdoutHash.slice(0, 12)} (${info.holdoutCases} of ${info.cases} cases). Price table ${PRICE_TABLE.version}.`,
    "",
    ...(run ? [`Run as recorded: \`${JSON.stringify(run)}\``, ""] : []),
    "## The bank",
    "",
    table(["category", "cases", "held out", "templates", "fact shapes"], Object.entries(inventory(cases)).map(([k, v]) => [k, v.cases, v.holdout, v.templates, v.shapes])),
    "",
    "## Scores by category",
    "",
    table(METRICS, [...Object.entries(results.byCategory).map(([k, v]) => metricRow(k, v)), metricRow("**all**", o)]),
    "",
    "## Scores by split",
    "",
    table(METRICS, Object.entries(results.bySplit).map(([k, v]) => metricRow(k, v))),
    "",
    "## Errors (attempts with at least one)",
    "",
    table([...BUCKETS, "leaks", "unasked actions"], [[...BUCKETS.map((b) => o.errors[b]), o.leaks, o.unauthorised]]),
    "",
    "## Silent filing",
    "",
    `A class may file without a tap only if the one-sided 95% lower bound on precision is at least ${pct(AUTO_GATE)}. Cases from one template are not independent, so the bound flatters the evidence.`,
    "",
    table(["class", "eligible", "filed", "correct", "precision", "coverage", "95% lower bound", "gate"], Object.entries(results.silent).map(([k, v]) => [k, v.eligible, v.filed, v.correct, pct(v.precision), pct(v.coverage), pct(v.lower95), v.gate])),
    "",
    "## Cost, latency and repeats",
    "",
    `Total cost ${usd(o.totalCostMicroUsd)}; per successful task ${usd(o.costPerSuccessMicroUsd)}; attempts without a price ${o.unknownCost}. Tokens: ${o.inputTokens} in, ${o.outputTokens} out (${o.thinkingTokens} of them thinking), ${o.extraCalls} retries or fallbacks. Latency p50 ${o.p50Ms} ms, p95 ${o.p95Ms} ms. Repeat instability ${pct(o.instability)} over ${o.repeatedCases} repeated cases.`,
  ];
  if (mocks.length) {
    out.push("", "## What the scorer catches (flawed mocks)", "",
      table(["mock", "success", ...BUCKETS, "leaks", "right abstention", "right completion"], mocks.map(([id, m]) => [id, pct(m.success), ...BUCKETS.map((b) => m.errors[b]), m.leaks, pct(m.correctAbstention), pct(m.correctCompletion)])));
  }
  return `${out.join("\n")}\n`;
}

const flag = (argv, name, fallback) => { const i = argv.indexOf(name); return i < 0 ? fallback : argv[i + 1]; };
async function save(path, text) { await mkdir(dirname(path), { recursive: true }); await writeFile(path, text); }

async function mockRuns(cases, ids = Object.keys(FLAWED)) {
  const out = [];
  for (const id of ids) {
    // The hanging mock needs only a few cases to show the deadline works.
    const sample = id === "timeout" ? cases.slice(0, 5) : cases;
    out.push([id, score(sample, await runBank({ cases: sample, adapter: FLAWED[id](), timeoutMs: id === "timeout" ? 10 : 30_000 })).overall]);
  }
  return out;
}

export async function main(argv, io = console) {
  const command = argv[0] ?? "smoke";
  if (command === "live" || argv.includes("--live")) {
    try { liveAdapter(); } catch (e) { io.error(e.message); }
    return 2;
  }
  const all = generate();
  const info = datasetInfo(all);
  const lockPath = new URL("./holdout.lock.json", import.meta.url);
  if (command === "lock") {
    const lock = await readFile(lockPath, "utf8").then(JSON.parse, () => ({ versions: {} }));
    if (lock.versions[info.version] && lock.versions[info.version].holdoutHash !== info.holdoutHash) { io.error(lockProblem(info, lock)); return 1; }
    lock.versions[info.version] = { holdoutHash: info.holdoutHash, holdoutCases: info.holdoutCases };
    await writeFile(lockPath, `${JSON.stringify(lock, null, 2)}\n`);
    io.log(`locked ${info.version}: ${info.holdoutCases} held-out cases`);
    return 0;
  }
  const problem = lockProblem(info, readLock());
  if (problem) { io.error(problem); return 1; }
  const cases = [...all, ...regressions()];

  if (command === "smoke") {
    const sample = smoke(all);
    const good = score(sample, await runBank({ cases: sample, adapter: oracle() })).overall;
    const mocks = await mockRuns(sample);
    io.log(`smoke: ${sample.length} cases, oracle success ${pct(good.success)}`);
    for (const [id, m] of mocks) io.log(`  ${id}: success ${pct(m.success)}; ${BUCKETS.filter((b) => m.errors[b]).map((b) => `${b} ${m.errors[b]}`).join(", ") || "no errors"}`);
    return good.success === 1 && mocks.every(([, m]) => m.success < 1) ? 0 : 1;
  }
  if (command === "full") {
    const trials = Number(flag(argv, "--trials", "1"));
    if (!Number.isInteger(trials) || trials < 1) { io.error("--trials needs a whole number of 1 or more"); return 2; }
    const results = score(cases, await runBank({ cases, adapter: oracle(), trials }));
    const report = renderReport({ title: "ClearList evaluation bank: oracle run", info, cases, results, mocks: await mockRuns(cases) });
    const path = flag(argv, "--out", fileURLToPath(new URL("./out/report.md", import.meta.url)));
    await save(path, report);
    io.log(`${cases.length} cases, oracle success ${pct(results.overall.success)}; report: ${path}`);
    return results.overall.success === 1 ? 0 : 1;
  }
  if (command === "record") {
    const path = flag(argv, "--out", null);
    if (!path) { io.error("record needs --out file.jsonl"); return 2; }
    const records = await runBank({ cases, adapter: oracle() });
    await save(path, [{ adapter: "oracle", model: "mock-model", datasetVersion: info.version, datasetHash: info.datasetHash }, ...records].map((x) => JSON.stringify(x)).join("\n") + "\n");
    io.log(`${records.length} records: ${path}`);
    return 0;
  }
  if (command === "replay") {
    if (!argv[1]) { io.error("replay needs a results file"); return 2; }
    const adapter = replay(await readFile(argv[1], "utf8"), info.datasetHash);
    const chosen = cases.filter((c) => adapter.caseIds.has(c.id));
    if (chosen.length !== adapter.caseIds.size) { io.error("the results name cases this dataset doesn't have"); return 1; }
    const results = score(chosen, await runBank({ cases: chosen, adapter, trials: adapter.trials }));
    const report = renderReport({ title: `ClearList evaluation bank: ${adapter.id}`, info, cases: chosen, results, run: adapter.header });
    const path = flag(argv, "--out", fileURLToPath(new URL("./out/replay.md", import.meta.url)));
    await save(path, report);
    io.log(`${chosen.length} of ${cases.length} cases recorded, success ${pct(results.overall.success)}; report: ${path}`);
    return 0;
  }
  io.error(`unknown command ${command}`);
  return 2;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) process.exitCode = await main(process.argv.slice(2));
