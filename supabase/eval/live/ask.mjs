// Asks the Ask assistant's quality set (eval/ask/cases.mjs) through the real gateway and, unless it is the stand-in, the real AI:
//   node supabase/eval/live/ask.mjs --out <new folder> [--way mock|key|relay] [--set tuning|assert] [--only id,id] [--times n]
// Behind the bench's spending stop, like every other run (README.md). The folder keeps each answer, the raw replies, their tokens
// and their cost; what is printed is ids, what was wrong, percentages and the cost. --times asks each question n times: one answer
// to each says little about how often it is right. For the relay: relay-build.mjs --ask.
// Exit codes: 0 done, 2 wrong command, 3 stopped (the spending limit, or the relay refused).

import { mkdir, realpath, writeFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { anthropicClient } from "../../functions/_shared/ai/anthropic.ts";
import { CASES } from "../ask/cases.mjs";
import { liveRun } from "../ask/run.mjs";
import { flag } from "./server.mjs";
import { pounds } from "./spend.mjs";
import { modelWay, WAYS } from "./ways.mjs";

const percent = ([right, all]) => all ? `${Math.round((right / all) * 100)}%` : "none asked";

/** Each question `times` times over. { answers, calls, of, stopped }. `more`: ways.mjs's own options. */
export async function askRun({ cases = CASES, times = 1, dir, way = "mock", ...more }) {
  const calls = [], answers = [], of = { tuning: [0, 0], assert: [0, 0] };
  const model = modelWay({ way, dir, mockReply: (id) => CASES.find((c) => c.id === id)?.good, onCall: (id, call) => calls.push({ id, ...call }), ...more });
  // The key is the relay's or ways.mjs's own; the client only has to be given one.
  const client = (purposeOf, _sent, c) => anthropicClient({ apiKey: "none", fetch: (url, init) => model.fetch(c.id, url, init) }, purposeOf);
  for (let time = 1; time <= times && !model.stopped(); time++) for (const c of cases) {
    const run = await liveRun([c], client);
    // A question that wasn't asked because the run was stopped is no wrong answer.
    if (model.stopped()) break;
    answers.push(...run.answers.map((a) => ({ time, ...a })));
    for (const set of Object.keys(of)) run.of[set].forEach((n, i) => { of[set][i] += n; });
  }
  return { answers, calls, of, stopped: model.stopped(), spent: model.stop.state() };
}

async function main(argv) {
  const out = flag(argv, "out"), way = flag(argv, "way", "mock"), set = flag(argv, "set"), only = flag(argv, "only")?.split(","), times = Number(flag(argv, "times", 1));
  const cases = CASES.filter((c) => (!set || c.set === set) && (!only || only.includes(c.id)));
  if (!out || !WAYS.includes(way) || cases.length === 0 || !(Number.isInteger(times) && times >= 1 && times <= 10)) { console.error("ask.mjs --out <new folder> [--way mock|key|relay] [--set tuning|assert] [--only id,id] [--times 1-10]"); return 2; }
  const dir = resolve(out.replace(/^~(?=\/)/, homedir()));
  await mkdir(dir, { recursive: true });
  const run = await askRun({ cases, times, dir, way });
  await writeFile(join(dir, "answers.json"), JSON.stringify(run, null, 1), { flag: "wx" });
  for (const a of run.answers) console.log(`${a.id.padEnd(10)} ${a.wrong.length ? `WRONG: ${a.wrong.join("; ")}` : "ok"}`);
  const cost = run.calls.reduce((n, c) => n + c.costMicroUsd, 0), waits = run.calls.map((c) => c.ms).sort((a, b) => a - b);
  console.log(`right: ${percent(run.of.assert)} of the assertion questions, ${percent(run.of.tuning)} of the tuning ones (${way}, ${run.answers.length} answers, ${run.calls.length} calls)`);
  if (waits.length) console.log(`cost ${pounds(cost)}, ${pounds(Math.round(cost / run.calls.length))} a call; the wait for the AI: middle ${waits[Math.floor(waits.length / 2)]} ms, longest ${waits.at(-1)} ms; all runs so far ${pounds(run.spent.spentMicroUsd + run.spent.heldMicroUsd)}`);
  if (run.stopped) { console.error(`stopped: ${run.stopped}`); return 3; }
  return 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
