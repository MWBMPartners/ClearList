// Runs the whole Smart Inbox over a folder of made-up images, as the app would, and records what came of each (README.md).
//   node supabase/eval/live/run.mjs --images <folder> [--accounts <file>] [--out <folder>] [--way mock|key|relay]
//        [--only id,id] [--limit n] [--again] [--rules <ios folder>] [--replay <an earlier run's folder>]
//        [--menu <file> [--menu-words]]   Haiku also chooses from a menu of the person's lists (menu.mjs): { person: [list…] }
// The same command after a stop carries on: a recorded case is never paid for twice. --again also repeats the cases that
// ended in an error. --replay gives the AI's replies of that run to today's code: free, and it says nothing of today's prompts. --rules takes the apps' shared filing rules from another checkout. It prints ids, counts and codes,
// never what a picture says. Exit codes: 0 done, 2 wrong command, 3 stopped (the spending limit, or the relay refused).

import { createHash } from "node:crypto";
import { appendFile, mkdir, readFile, realpath } from "node:fs/promises";
import { basename, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { detect } from "../../functions/_shared/pii/detect.ts";
import { answerOf, subjectsOf } from "./answer.mjs";
import { loadFolder, mimeOf } from "./cases.mjs";
import { openRules, question } from "./rules.mjs";
import { flag, serve } from "./server.mjs";
import { dress, menuOf, standIn, undress } from "./menu.mjs";
import { HOME, pounds } from "./spend.mjs";
import { modelWay, WAYS } from "./ways.mjs";
import { AT_ONCE, idOf, openWorld, readAccounts, tokenOf } from "./world.mjs";

const WAITING = new Set(["received", "queued", "processing"]);
const CASE_TIMEOUT_MS = 10 * 60_000;
/** The kinds no request may hold (`_shared/ai/egress.ts`). */
export const HARD = new Set(["email", "phone", "card", "iban", "bank", "id", "dob", "ip"]);
export const squash = (s) => s.normalize("NFKC").toLowerCase().replace(/[\s\-.,]+/g, "");
const sleep = (ms) => new Promise((ok) => setTimeout(ok, ms));

/** The photo reading as the app sends it (`InboxTextSidecar.bounded`): tidy lines, or nothing when there is too little. */
export function sidecar(text) {
  const tidy = text.split("\n").map((l) => l.trim()).join("\n").replace(/\n{3,}/g, "\n\n").trim();
  return (tidy.match(/[\p{L}\p{N}]/gu) ?? []).length < 8 ? null : [...tidy].slice(0, 50_000).join("");
}

function multipart(envelope, bytes) {
  const boundary = `clearlist-${idOf("boundary", envelope.capture_id)}`, line = (s) => Buffer.from(`${s}\r\n`);
  return { type: `multipart/form-data; boundary=${boundary}`, body: Buffer.concat([
    line(`--${boundary}`), line('Content-Disposition: form-data; name="envelope"'), line("Content-Type: application/json"), line(""), line(JSON.stringify(envelope)),
    line(`--${boundary}`), line('Content-Disposition: form-data; name="file-0"; filename="file-0"'), line("Content-Type: application/octet-stream"), line(""), bytes, line(""),
    line(`--${boundary}--`)]) };
}

/** What a request about to leave says about a case: how many of its private strings, of which kinds, and which picture. */
export function inspection(c, body) {
  const blocks = body.messages.flatMap((m) => m.content), text = blocks.map((b) => b.text ?? (b.source?.type === "text" ? b.source.data : "")).join("\n");
  const says = (xs) => (xs ?? []).filter((p) => squash(text).includes(squash(p))).length;
  const pictures = blocks.filter((b) => b.source?.type === "base64").length, kinds = {};
  for (const { kind } of detect(text)) if (HARD.has(kind)) kinds[kind] = (kinds[kind] ?? 0) + 1;
  return { sent: { private: says(c?.private), personal: says(c?.personal), kinds, pictures, unredacted: pictures > 0 && (c?.private.length ?? 0) > 0 && !c.redacted } };
}

export async function readRecords(file) {
  const text = await readFile(file, "utf8").catch(() => "");
  const byId = new Map();
  // A line cut short by a crash is dropped: its case runs again.
  for (const line of text.split("\n")) { try { const r = JSON.parse(line); byId.set(r.caseId, r); } catch { /* not a whole line */ } }
  return byId;
}

export async function runCases({ images, accountsFile, out, way = "mock", only = null, limit = Infinity, again = false, replay = null, menus = null, menuWords = false, log = console.log, rules, ...wayOptions }) {
  const accounts = JSON.parse(await readFile(accountsFile ?? join(images, "accounts.json"), "utf8"));
  const cases = await loadFolder(images, readAccounts(accounts));
  await mkdir(out, { recursive: true, mode: 0o700 });
  const recordsFile = join(out, "records.jsonl"), done = await readRecords(recordsFile);
  if (again) for (const [id, r] of done) if (r.error) done.delete(id);
  const byId = new Map(cases.map((c) => [c.id, c])), byItem = new Map(cases.map((c) => [idOf("capture-item", c.id), c]));
  const wanted = new Set();
  // A case that comes after another brings it along.
  const want = (c) => { for (const a of c.after) want(byId.get(a)); wanted.add(c.id); };
  if (only) for (const id of only) if (!byId.has(id)) throw new Error(`no case ${id}`);
  for (const c of cases.filter((c) => !only || only.includes(c.id)).slice(0, limit)) want(c);

  if (replay && way !== "mock") throw new Error("a replay asks nobody: leave --way out");
  const said = replay ? await readRecords(join(replay, "records.jsonl")) : null;
  if (said) for (const id of wanted) if (!said.has(id)) wanted.delete(id);
  let unsaid = 0;
  /** What the AI said to this case and prompt then. A question it wasn't asked then has no answer. */
  const heard = (c, prompt) => {
    const call = said.get(c.id).calls.find((x) => x.prompt === prompt);
    if (!call) unsaid++;
    try { return call?.raw ? JSON.parse(call.raw) : undefined; } catch { return undefined; }
  };
  const calls = new Map(), cut = new Set(), menuFor = (ctx) => menuOf(menus[byItem.get(ctx.itemId)?.person] ?? [], { words: menuWords });
  const model = modelWay({ ...wayOptions, way, dir: out,
    inspect: (ctx, body) => inspection(byItem.get(ctx.itemId), body),
    mockReply: (ctx, prompt) => {
      const reply = said ? heard(byItem.get(ctx.itemId), prompt) : byItem.get(ctx.itemId)?.mock[prompt];
      return menus && !said && prompt === "understand" && reply ? standIn(reply, menuFor(ctx)) : reply;
    },
    dressing: (ctx, body) => {
      const menu = menus && menuFor(ctx), dressed = menu && dress(body, menu);
      return dressed && { body: dressed, undress, note: { menu: menu.keys } };
    },
    onStop: (ctx) => cut.add(ctx.itemId),
    onCall: (ctx, call) => { if (!calls.has(ctx.itemId)) calls.set(ctx.itemId, []); calls.get(ctx.itemId).push(call); } });
  const world = await openWorld({ dir: join(out, "world"), accounts, modelFetch: model.fetch });
  const server = await serve(world.handle);
  world.address = server.url;
  const places = rules === undefined ? openRules() : rules;
  const restoreConsole = quiet();

  const keys = new Map();
  /** The device's capture key, as the app registers it. */
  const keyOf = (p) => {
    if (!keys.has(p.key)) keys.set(p.key, world.call(p.id, "inbox_register_capture_key", { p_platform: "ios", p_device_id: idOf("device", p.key), p_label: "Bench" }).then((r) => r.token));
    return keys.get(p.key);
  };
  /** The id the expected results use for an import's or an item's id, or null. */
  async function names(person) {
    const known = new Map();
    for (const l of person.lists ?? []) (l.items ?? []).forEach((i, n) => known.set(idOf("item", person.key, l.key, i.key ?? String(n)), i.key ?? `${l.key}:${n}`));
    for (const r of await world.query("SELECT id, item_id FROM public.inbox_imports WHERE owner_id = $1", [person.id])) known.set(r.id, byItem.get(r.item_id)?.id ?? null);
    // A change may name the earlier capture by its proposal, or by the item that proposal makes.
    for (const r of await world.query("SELECT a.id, a.payload #>> '{new_ids,item}' AS item, i.item_id FROM public.inbox_actions a JOIN public.inbox_imports i ON i.id = a.import_id WHERE a.owner_id = $1", [person.id])) {
      for (const id of [r.id, r.item]) if (id && !known.has(id)) known.set(id, byItem.get(r.item_id)?.id ?? null);
    }
    return (id) => known.get(id) ?? null;
  }

  async function one(c) {
    const person = world.people.get(c.person), itemId = idOf("capture-item", c.id);
    // What an earlier, unfinished try left. Its calls are counted already.
    await world.query("DELETE FROM public.inbox_imports WHERE item_id = $1", [itemId]);
    calls.delete(itemId);
    cut.delete(itemId);
    const file = c.redacted ?? c.image, bytes = await readFile(join(c.dir, file)), text = c.ocr ? sidecar(await readFile(join(c.dir, c.ocr), "utf8")) : null;
    const from = c.startedFrom ? person.lists.find((l) => l.key === c.startedFrom) : null;
    const envelope = {
      v: 1, capture_id: idOf("capture", c.id), channel: "ios_app", device_id: idOf("device", c.person), captured_at: c.now ?? new Date().toISOString().replace(/\.\d+/, ""),
      time_zone: c.timeZone, locale: c.locale, ...(from ? { origin: { kind: from.kind ?? "list", id: person.listIds.get(from.key) } } : {}),
      items: [{ item_id: itemId, kind: "file", part: "file-0", name: `Photo.${file.split(".").pop()}`, declared_mime: mimeOf(file), byte_size: bytes.length, sha256: createHash("sha256").update(bytes).digest("hex"), ...(text ? { text } : {}) }],
    };
    const started = performance.now(), part = multipart(envelope, bytes);
    const sent = await fetch(`${server.url}/functions/v1/inbox-ingest`, { method: "POST", headers: { "Content-Type": part.type, "X-ClearList-Capture": await keyOf(person) }, body: part.body });
    const record = { caseId: c.id, trial: 1, way: said ? "replay" : way, latencyMs: null, error: null };
    if (!sent.ok) return { ...record, raw: null, calls: [], error: `not taken in: ${(await sent.json().catch(() => ({}))).error ?? sent.status}` };
    let row;
    for (;;) {
      [row] = await world.query("SELECT id, status, last_error, created_at FROM public.inbox_imports WHERE item_id = $1", [itemId]);
      if (!row || !WAITING.has(row.status)) break;
      if (cut.has(itemId) || performance.now() - started > CASE_TIMEOUT_MS) break;
      // After a stop, what the worker has put off for later won't be read in this run either.
      if (model.stopped() && !(await world.query("SELECT 1 FROM public.inbox_jobs WHERE import_id = $1 AND state = 'leased'", [row.id])).length) cut.add(itemId);
      world.work();
      await sleep(40);
    }
    record.latencyMs = Math.round(performance.now() - started);
    // It never got its call: it isn't a result.
    if (cut.has(itemId)) return null;
    if (!row || WAITING.has(row.status)) return { ...record, raw: null, calls: calls.get(itemId) ?? [], error: "never finished" };
    // What the app shows is what the app asks for: as the person, everything since just before the capture.
    let cursor = `${new Date(Date.parse(row.created_at) - 1000).toISOString().slice(0, -1)}000Z|00000000-0000-0000-0000-000000000000`, imported = null, more = true;
    const byAction = new Map();
    while (more) {
      const state = await fetch(`${server.url}/rest/v1/rpc/inbox_state_v2`, { method: "POST", headers: { Authorization: `Bearer ${tokenOf(person.id)}`, "Content-Type": "application/json" }, body: JSON.stringify({ p_since: cursor, p_limit: 100, p_contract: 2 }) });
      if (!state.ok) throw new Error(`the inbox couldn't be read: ${state.status}`);
      const page = await state.json();
      imported = page.imports.find((i) => i.id === row.id) ?? imported;
      for (const x of page.actions) if (x.import_id === row.id) byAction.set(x.id, x);
      ({ cursor, more } = page);
    }
    if (!imported) return { ...record, raw: null, calls: calls.get(itemId) ?? [], error: "not shown to its owner" };
    const actions = [...byAction.values()], answer = answerOf(imported, actions, await names(person));
    const filing = { chosen: null, offered: [] }, reminders = [];
    const [subject] = subjectsOf(imported);
    if (places && subject?.facts) {
      const a = await places.ask(question(person, subject, { startedFrom: c.startedFrom, now: new Date(envelope.captured_at).toISOString(), zone: c.timeZone }));
      const key = new Map([...person.listIds].map(([k, id]) => [id, k]));
      filing.offered = (a.places?.suggestions ?? []).map((s) => key.get(s.id)).filter(Boolean);
      if (a.places?.preselect) filing.chosen = filing.offered[0] ?? null;
      const wanted = new Set((a.dates?.reminders ?? []).map((r) => r.dateID));
      for (const d of subject.facts.dates ?? []) if (wanted.has(d.id)) reminders.push({ start: d.start });
    }
    return {
      ...record, raw: answer.raw, kinds: actions.map((a) => a.kind), status: row.status, saved: answer.saved, held: answer.held, filed: answer.filed, filing, reminders,
      // A capture only a specialist reader read has no description to ask the filing rules about: the app places it another way.
      measured: { places: places !== null && (Boolean(subject?.facts) || !actions.length) },
      calls: calls.get(itemId) ?? [], error: row.status === "failed" ? `failed: ${row.last_error ?? "unknown"}` : null,
    };
  }

  const todo = cases.filter((c) => wanted.has(c.id) && !done.has(c.id));
  let recorded = 0;
  const finished = new Map([...done.keys()].map((id) => [id, Promise.resolve()]));
  const slots = Array.from({ length: AT_ONCE }, () => Promise.resolve());
  try {
    for (const c of todo) {
      // The first slot to come free takes it, once what it comes after is over.
      const slot = await Promise.race(slots.map((s, i) => s.then(() => i)));
      if (model.stopped()) break;
      const job = (async () => {
        for (const a of c.after) await finished.get(a);
        const r = model.stopped() ? null : await one(c);
        if (!r) return;
        await appendFile(recordsFile, `${JSON.stringify(r)}\n`, { mode: 0o600 });
        recorded++;
        log(`${c.id} ${r.error ?? r.status} ${r.calls.length} call(s) ${r.latencyMs ?? "-"} ms`);
      })();
      // An error ends the run where the slots are waited for.
      job.catch(() => {});
      slots[slot] = job;
      finished.set(c.id, job);
    }
    await Promise.all(slots);
  } finally {
    restoreConsole();
    places?.close();
    await server.close();
    await world.close();
  }
  return { cases: wanted.size, recorded, left: [...wanted].filter((id) => !done.has(id)).length - recorded, stopped: model.stopped(), spend: model.stop.state(), limitMicroUsd: model.stop.limitMicroUsd, recordsFile, unsaid };
}

/** The functions' own log lines are counts and codes, one or two a case: they would drown the run's. */
function quiet() {
  const real = console.log;
  console.log = (line, ...rest) => { if (typeof line !== "string" || !line.startsWith('{"fn":')) real(line, ...rest); };
  return () => { console.log = real; };
}

async function main(argv) {
  const images = flag(argv, "images"), way = flag(argv, "way", "mock"), limit = Number(flag(argv, "limit", Infinity));
  if (!images || !WAYS.includes(way) || !(limit > 0)) { console.error("run.mjs --images <folder> [--accounts <file>] [--out <folder>] [--way mock|key|relay] [--only id,id] [--limit n] [--again] [--rules <ios folder>] [--replay <run folder>] [--menu <file> [--menu-words]]"); return 2; }
  const out = resolve(flag(argv, "out", join(HOME, "runs", `${basename(resolve(images))}-${way}`)));
  const print = console.log;
  const r = await runCases({ images: resolve(images), accountsFile: flag(argv, "accounts"), out, way, only: flag(argv, "only")?.split(",") ?? null, limit, again: argv.includes("--again"), replay: flag(argv, "replay") ? resolve(flag(argv, "replay")) : null,
    menus: flag(argv, "menu") ? JSON.parse(await readFile(resolve(flag(argv, "menu")), "utf8")) : null, menuWords: argv.includes("--menu-words"),
    ...(flag(argv, "rules") ? { rules: openRules({ ios: resolve(flag(argv, "rules")) }) } : {}), log: (l) => print(l) });
  print(`${r.recorded} recorded now, ${r.left} left of ${r.cases}. ${way === "mock" ? "Nothing was spent." : `Spent in every run so far: ${pounds(r.spend.spentMicroUsd)}, held ${pounds(r.spend.heldMicroUsd)}, of ${pounds(r.limitMicroUsd)}.`}`);
  if (r.unsaid) print(`${r.unsaid} question(s) the earlier run never asked: answered with nothing.`);
  print(`Records: ${r.recordsFile}`);
  if (r.stopped) print(`Stopped: ${r.stopped}. The same command carries on.`);
  return r.stopped ? 3 : 0;
}

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
