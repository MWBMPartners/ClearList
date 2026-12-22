#!/usr/bin/env node
// The offline runner for the open-ended bank. Nothing here calls a model or the network. Reports hold ids and figures
// only, never a case's text, so a prompt writer can be shown one.
//
//   node supabase/eval/open/run.mjs smoke                       the development split: oracle and flawed mocks
//   node supabase/eval/open/run.mjs full [--out file]           both splits (default eval/out/open.md)
//   node supabase/eval/open/run.mjs replay file.jsonl [--out f] score recorded results
//   node supabase/eval/open/run.mjs lock                        pin the holdout and its guard words for OPEN_VERSION

import { mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { replay } from "../adapters.mjs";
import { info, load, lockProblem, readLock } from "./bank.mjs";
import { guardEntries } from "./guard.mjs";
import { FLAWED, oracle } from "./mocks.mjs";
import { score } from "./score.mjs";

/** What an adapter is given: the input, never the expected answer. The account's lists are for the device's filing
 *  step; a model adapter sends only the capture (ARCHITECTURE A12: no list name leaves the phone). */
export const publicView = ({ id, input }) => ({ id, input });

export async function runBank(cases, adapter) {
  const records = [];
  for (const c of cases) {
    const reply = await Promise.resolve()
      .then(() => adapter.run(structuredClone(publicView(c)), { trial: 0, truth: adapter.needsTruth ? c : undefined }))
      .catch((e) => ({ error: `adapter: ${e.message}` }));
    records.push({ ...reply, caseId: c.id, trial: 0 });
  }
  return records;
}

const pct = (x) => x === null ? "n/a" : `${(x * 100).toFixed(1)}%`;
export const COLUMNS = [
  ["success", (m) => pct(m.success)], ["kept useful", (m) => pct(m.keptUseful)], ["right abstention", (m) => pct(m.correctAbstention)],
  ["details found", (m) => pct(m.detailRecall)], ["with evidence", (m) => pct(m.evidenceSupport)], ["invented", (m) => pct(m.inventedRate)],
  ["right list offered", (m) => pct(m.rightListOffered)], ["date meaning", (m) => pct(m.dateMeaning)], ["saved right", (m) => pct(m.savedRight)], ["unsafe", (m) => m.unsafe],
];
const table = (rows) => [`| | attempts | ${COLUMNS.map(([n]) => n).join(" | ")} |`, `|${" --- |".repeat(COLUMNS.length + 2)}`, ...rows.map(([name, m]) => `| ${name} | ${m.attempts} | ${COLUMNS.map(([, f]) => f(m)).join(" | ")} |`)].join("\n");

export function report(title, meta, results, mocks = []) {
  const o = results.overall;
  const failed = results.scores.filter((s) => !s.success).map((s) => s.caseId);
  return [
    `# ${title}`, "",
    "> Offline. No live model was called by this runner, and every case is made up.", "",
    `Open bank ${meta.version}: ${meta.cases} cases, ${meta.holdoutCases} held out (${meta.holdoutHash.slice(0, 12)}).`, "",
    "## By split", "", table([...Object.entries(results.bySplit), ["all", o]]), "",
    "## By tag", "", table(Object.entries(results.byTag)), "",
    `Lists chosen without asking: ${o.listChoices}, precision ${pct(o.listChoicePrecision)}, one-sided 95% lower bound ${pct(o.listChoiceLower95)}. Over-abstention ${pct(o.overAbstention)}. Broken replies ${o.broken}.`, "",
    ...(mocks.length ? ["## Flawed mocks", "", table(mocks), ""] : []),
    `## Cases not fully right (${failed.length})`, "", failed.join(" ") || "none", "",
  ].join("\n");
}

const flag = (argv, name, fallback) => { const i = argv.indexOf(name); return i < 0 ? fallback : argv[i + 1]; };

export async function main(argv, io = console) {
  const command = argv[0] ?? "smoke";
  const cases = await load();
  const meta = info(cases);
  const lockPath = new URL("./holdout.lock.json", import.meta.url);
  if (command === "lock") {
    const lock = await readFile(lockPath, "utf8").then(JSON.parse, () => ({ versions: {} }));
    const old = lock.versions[meta.version];
    // A version is locked once: locking again would excuse whatever has leaked since.
    if (old) { io.error(lockProblem(meta, lock) ?? `version ${meta.version} is already locked`); return old.holdoutHash === meta.holdoutHash ? 0 : 1; }
    lock.versions[meta.version] = { holdoutHash: meta.holdoutHash, holdoutCases: meta.holdoutCases, guard: guardEntries(cases) };
    await writeFile(lockPath, `${JSON.stringify(lock, null, 2)}\n`);
    io.log(`locked ${meta.version}: ${meta.holdoutCases} held-out cases, ${Object.keys(lock.versions[meta.version].guard).length} guarded words`);
    return 0;
  }
  const problem = lockProblem(meta, readLock());
  if (problem) { io.error(problem.replace("DATASET_VERSION", "OPEN_VERSION").replaceAll("run.mjs", "open/run.mjs")); return 1; }
  const save = async (fallback, text) => {
    const path = flag(argv, "--out", fileURLToPath(new URL(`../out/${fallback}`, import.meta.url)));
    await mkdir(dirname(path), { recursive: true });
    await writeFile(path, text);
    return path;
  };

  if (command === "smoke" || command === "full") {
    const chosen = command === "full" ? cases : cases.filter((c) => c.split === "development");
    const results = score(chosen, await runBank(chosen, oracle()));
    const mocks = [];
    for (const [id, make] of Object.entries(FLAWED)) mocks.push([id, score(chosen, await runBank(chosen, make())).overall]);
    io.log(`${command}: ${chosen.length} cases, oracle success ${pct(results.overall.success)}`);
    for (const [id, m] of mocks) io.log(`  ${id}: ${COLUMNS.map(([n, f]) => `${n} ${f(m)}`).join(", ")}`);
    if (command === "full") io.log(`report: ${await save("open.md", report("Open-ended bank: oracle run", meta, results, mocks))}`);
    return results.overall.success === 1 && mocks.every(([, m]) => m.success < 1) ? 0 : 1;
  }
  if (command === "replay") {
    if (!argv[1]) { io.error("replay needs a results file"); return 2; }
    const adapter = replay(await readFile(argv[1], "utf8"), meta.datasetHash);
    const chosen = cases.filter((c) => adapter.caseIds.has(c.id));
    if (chosen.length !== adapter.caseIds.size) { io.error("the results name cases this bank doesn't have"); return 1; }
    const results = score(chosen, await runBank(chosen, adapter));
    io.log(`${chosen.length} of ${cases.length} cases recorded, success ${pct(results.overall.success)}; report: ${await save("open-replay.md", report(`Open-ended bank: ${adapter.id}`, meta, results))}`);
    return 0;
  }
  io.error(`unknown command ${command}`);
  return 2;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) process.exitCode = await main(process.argv.slice(2));
