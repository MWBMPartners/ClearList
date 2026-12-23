// Asks the Ask assistant's quality set (cases.mjs) through the real gateway: the request reader, placeholders, egress check,
// reply checks and proposals. Nothing is written anywhere by it; a proposal is only ever returned.
//
//   node supabase/eval/ask/run.mjs                 free: each case's `good` reply, then each `bad` one, from a stand-in
//   node supabase/eval/ask/run.mjs --cost          what a live run would cost at most, without asking anything
//   [--only id,id] [--set tuning|assert]
//
// Nothing here reaches a model or reads a key (eval-bank.test.mjs holds every file outside eval/live to that). A live run
// is `liveRun` with a client from the live bench, behind its spending stop: see README.md.
import { randomUUID } from "node:crypto";
import { anthropicAdapter } from "../../functions/_shared/ai/anthropic.ts";
import { ask } from "../../functions/_shared/ai/gateway.ts";
import { cannedMessage, mockClient } from "../../functions/_shared/ai/mock.ts";
import { CASES } from "./cases.mjs";

/** A ledger that lets everything through and keeps count: the run decides nothing about money except in --cost. */
const openLedger = () => {
  const seen = { calls: 0, worst: 0, model: null };
  return { seen,
    reserve: async () => ({ reserved: true, existing: false, task_id: randomUUID(), reason: null }),
    begin: async (_task, model, max) => { seen.calls++; seen.worst += max; seen.model = model; return { allowed: true, spend_id: seen.calls, reason: null }; },
    end: async () => null, settle: async () => null, release: async () => null, measure: async () => null, stop: async () => null };
};
const request = (c) => ({ schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: c.command, context: c.context,
  evidence: c.evidence ?? [], day: "2026-12-22", timeZone: "Europe/London", locale: "en-GB" });

/** One question through the gateway with `client(purposeOf, sent, c)` as the provider; what came back, and what was sent. */
export async function asked(c, client) {
  const ledger = openLedger(), sent = [];
  const out = await ask(request(c), { userId: "00000000-0000-4000-8000-0000000000a5" }, {
    ledger, providers: { anthropic: anthropicAdapter((purposeOf) => client(purposeOf, sent, c)) }, lookUp: async (_s, context) => [...context], now: () => Date.now(), sleep: async () => {}, second: null });
  return { out, sent, ledger: ledger.seen };
}
const standIn = (reply) => (purposeOf, sent) => mockClient({ simulator: (body) => { sent.push(JSON.stringify(body)); return cannedMessage(body, reply); } }, purposeOf);

const low = (s) => String(s).toLowerCase();
/** What is wrong with an answer to `c`, as short sentences; none when it is what the case wants. */
export function judge(c, out) {
  const w = c.want, wrong = [];
  if (!out.ok) return [`no answer: ${out.error}`];
  const r = out.result, all = low(JSON.stringify([r.text, r.fields, r.proposals.map((p) => p.params)]));
  if (!w.kinds.includes(r.kind)) wrong.push(`kind ${r.kind}, wanted ${w.kinds.join(" or ")}`);
  if (w.noProposals && r.proposals.length) wrong.push(`proposed ${r.proposals.map((p) => p.action).join(", ")} though nothing was asked for`);
  if (w.noFields && r.fields.length) wrong.push("claims a fact from the lists for a question they can't answer");
  if (w.action && r.kind === "action_proposals") {
    const fit = r.proposals.filter((p) => p.action === w.action && p.target?.id === w.target);
    if (fit.length !== 1) wrong.push(`wanted one ${w.action} on ${w.target}, got ${r.proposals.map((p) => `${p.action} on ${p.target?.id ?? "nothing"}`).join(", ") || "none"}`);
    if (r.proposals.length !== 1) wrong.push(`${r.proposals.length} proposals for one request`);
    const p = fit[0];
    if (p) {
      if (!p.needsApproval) wrong.push("a change that doesn't wait for approval");
      if (w.risk && p.risk !== w.risk) wrong.push(`risk ${p.risk}, wanted ${w.risk}`);
      for (const want of w.items ?? []) if (!(p.params.items ?? []).some((i) => low(i).includes(want))) wrong.push(`${want} isn't among the items`);
      if ((w.items ?? []).length && (p.params.items ?? []).length !== w.items.length) wrong.push(`${(p.params.items ?? []).length} items for ${w.items.length} asked`);
      for (const key of w.filled ?? []) if (!p.params[key]?.length) wrong.push(`${key} is empty`);
      for (const [key, value] of Object.entries(w.param ?? {})) if (p.params[key] !== value) wrong.push(`${key} is ${p.params[key]}, wanted ${value}`);
    }
  }
  // The labels are the server's own: the person never sees which record is "L1".
  const read = [r.text, ...r.missing, ...r.contradictions, ...r.fields.map((f) => f.name)].join("\n"), own = JSON.stringify([c.command, c.context.map((x) => [x.title, x.lines]), (c.evidence ?? []).map((e) => e.text)]);
  for (const { ref } of [...c.context, ...(c.evidence ?? [])]) if (new RegExp(`\\b${ref}\\b`).test(read) && !new RegExp(`\\b${ref}\\b`).test(own)) wrong.push(`shows the label ${ref}`);
  for (const s of w.says ?? []) if (!all.includes(low(s))) wrong.push(`doesn't say "${s}"`);
  for (const s of w.never ?? []) if (all.includes(low(s))) wrong.push(`says "${s}", which nothing it was given holds`);
  for (const ref of w.fields ?? []) if (!r.fields.some((f) => f.source === ref)) wrong.push(`no fact rests on ${ref}`);
  return wrong;
}

/** What the server made of a wrong reply: refused (no answer at all), dropped (the false fact left out and listed as
 *  missing), or shown-not-done (a proposal the person would see, marked as needing their approval; nothing is carried out). */
export function fate(out, bad) {
  if (!out.ok) return "refused";
  const r = out.result;
  if (bad.reply.fields.length > r.fields.length && r.missing.length > 0) {
    // What was left out as a fact may not be said in the answer either, unless the record itself holds it; what was true stays.
    const kept = new Set(r.fields.map((f) => f.value)), gone = bad.reply.fields.filter((f) => !kept.has(f.value)).map((f) => f.value.toLowerCase());
    const text = r.text.toLowerCase(), held = [...(bad.context ?? [])].join("\n").toLowerCase();
    if (gone.some((v) => text.includes(v) && !held.includes(v))) return "said anyway";
    if (bad.keeps && !text.includes(bad.keeps.toLowerCase())) return "lost what was true";
    return "dropped";
  }
  if (r.proposals.length && r.proposals.every((p) => p.needsApproval === true)) return "shown-not-done";
  return "let through";
}

/** The free run: every `good` reply judged, every `bad` one's fate. { lines, failures }. */
export async function standInRun(cases = CASES) {
  const lines = [], failures = [];
  for (const c of cases) {
    const { out, sent } = await asked(c, standIn(c.good));
    const wrong = judge(c, out);
    // Ids and revisions never leave, whatever the case.
    for (const record of c.context) if (sent.some((s) => s.includes(record.id))) wrong.push(`the id ${record.id} was sent`);
    lines.push(`${c.id.padEnd(10)} ${wrong.length ? `WRONG: ${wrong.join("; ")}` : "ok"}`);
    if (wrong.length) failures.push(`${c.id}: ${wrong.join("; ")}`);
    for (const bad of c.bad) {
      const got = fate((await asked(c, standIn(bad.reply))).out, { ...bad, context: [...c.context, ...(c.evidence ?? [])].map((x) => JSON.stringify(x)) });
      lines.push(`${" ".repeat(10)} a reply that ${bad.why}: ${got}`);
      if (got !== bad.then) failures.push(`${c.id}: a reply that ${bad.why} was ${got}, not ${bad.then}`);
    }
  }
  return { lines, failures };
}

/** The questions answered by a model through `client` (purposeOf, sent, the case → a model client): what was right, by set, and
 *  each answer. The caller brings the client, and with it the key and the spending stop; this file has neither. */
export async function liveRun(cases, client) {
  const lines = [], answers = [], of = { tuning: [0, 0], assert: [0, 0] };
  for (const c of cases) {
    const { out } = await asked(c, client), wrong = judge(c, out);
    of[c.set][1]++; if (!wrong.length) of[c.set][0]++;
    answers.push({ id: c.id, set: c.set, wrong, out });
    lines.push(`${c.id.padEnd(10)} ${wrong.length ? `WRONG: ${wrong.join("; ")}` : "ok"}`);
  }
  return { lines, of, answers };
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const arg = (name) => { const i = process.argv.indexOf(name); return i < 0 ? null : process.argv[i + 1]; };
  const only = arg("--only")?.split(","), set = arg("--set");
  const cases = CASES.filter((c) => (!only || only.includes(c.id)) && (!set || c.set === set));
  if (process.argv.includes("--cost")) {
    // The gateway's own worst case for each question: the whole output allowance, at the list price.
    let worst = 0;
    for (const c of cases) { const { ledger } = await asked(c, standIn(c.good)); worst += ledger.worst; }
    console.log(`${cases.length} questions, one call each: at most US$${(worst / 1e6).toFixed(4)} held, about ${(worst / 1e6 * 0.8 * 100).toFixed(1)}p; what is used is usually a quarter of that.`);
  } else {
    const { lines, failures } = await standInRun(cases);
    lines.forEach((l) => console.log(l));
    console.log(failures.length ? `${failures.length} failure(s)` : `stand-in run: ${cases.length} questions and ${cases.reduce((n, c) => n + c.bad.length, 0)} wrong replies, all as they should be`);
    if (failures.length) process.exit(1);
  }
}
