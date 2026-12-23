// Drives the real app in the iPhone simulator (README.md): serves it, gives it chosen images one at a time through the inbox's
// own Add button, and checks in the database where each one landed and that Undo took it back.
//   node supabase/eval/live/simulator.mjs --images <folder> --person <key> --sim <simulator id> --derived <derived data>
//        [--count 25] [--only id,id] [--accounts <file>] [--out <folder>] [--way mock|key|relay]
// The app and its tests must be built already (build-for-testing) and the simulator booted. The app is removed from that
// simulator first, with anything saved in it. The tapping is ios/ClearlistUITests/InboxLiveUITests.swift.

import { spawn } from "node:child_process";
import { appendFile, copyFile, mkdir, readdir, readFile, realpath, rm, writeFile } from "node:fs/promises";
import { homedir } from "node:os";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { loadFolder } from "./cases.mjs";
import { inspection } from "./run.mjs";
import { flag, serve } from "./server.mjs";
import { HOME, pounds } from "./spend.mjs";
import { modelWay, WAYS } from "./ways.mjs";
import { openWorld, readAccounts } from "./world.mjs";

const APP = "com.mwbm.Clearlist", WAITING = ["received", "queued", "processing"];
const reply = (body) => new Response(JSON.stringify(body), { headers: { "Content-Type": "application/json" } });

/** `count` of a person's cases that between them show every quality, language and difficulty: each next one is the first in
 *  the file that adds the most not seen yet. What a case comes after is brought along, before it. */
export function choose(cases, person, count, only = null) {
  const byId = new Map(cases.map((c) => [c.id, c])), mine = cases.filter((c) => c.person === person && (!only || only.includes(c.id)));
  const seen = new Map(), out = new Set(), marks = (c) => [`q:${c.quality}`, `l:${c.language}`, ...c.difficulty.map((d) => `d:${d}`)];
  const take = (c) => {
    if (out.has(c.id)) return;
    for (const a of c.after) if (byId.get(a).person === person) take(byId.get(a));
    out.add(c.id);
    for (const m of marks(c)) seen.set(m, (seen.get(m) ?? 0) + 1);
  };
  while (out.size < count) {
    const left = mine.filter((c) => !out.has(c.id));
    if (!left.length) break;
    const worth = (c) => marks(c).reduce((n, m) => n + 1 / (1 + (seen.get(m) ?? 0)) ** 2, 0);
    take(left.reduce((a, b) => worth(b) > worth(a) ? b : a));
  }
  return [...out].map((id) => byId.get(id));
}

/** Did it land where it should? null: it wasn't filed to a chosen place, or the case doesn't say where it belongs. */
export const landing = (c, chosen) => !c.expected.list?.ids.length || chosen === null ? null : c.expected.list.ids.includes(chosen);

/** Whether anything is saved as a step left it: an action still applied, or a list with something new. */
const filedSomething = (s) => s.states.includes("applied") || Object.keys(s.lists).length > 0;

/** The script's half of InboxLiveUITests: which image is next, whether it has been read, and what each step left behind. */
export function director({ cases, person, world, record, place = async () => {} }) {
  let at = -1, before = new Set(), row = null, steps = {};
  const known = new Map([...person.listIds].map(([key, id]) => [id, key]));
  const imports = () => world.query("SELECT id, status FROM public.inbox_imports WHERE owner_id = $1 ORDER BY created_at", [person.id]);
  const actions = async () => row ? await world.query("SELECT id, kind, state FROM public.inbox_actions WHERE import_id = $1 ORDER BY created_at, id", [row.id]) : [];
  /** What the person's lists hold, so a step's own rows can be told from what was there. */
  const held = async () => new Map((await world.query("SELECT l.id, count(i.id)::int AS n FROM public.grocery_lists l LEFT JOIN public.list_items i ON i.list_id = l.id AND i.deleted_at IS NULL WHERE l.user_id = $1 GROUP BY l.id", [person.id])).map((r) => [r.id, r.n]));
  const grew = (a, b) => Object.fromEntries([...b].filter(([id, n]) => n !== (a.get(id) ?? 0) || !a.has(id)).map(([id, n]) => [known.get(id) ?? "a new list", n - (a.get(id) ?? 0)]));
  let start = new Map();
  async function look(step) {
    const see = async () => {
      const now = await actions(), state = row ? await world.call(person.id, "inbox_state_v2", { p_limit: 100, p_contract: 2 }) : null;
      const acted = (state?.actions ?? []).filter((a) => a.import_id === row.id), chosen = acted.map((a) => a.destination).find((d) => d?.id || d?.calendar);
      return { states: now.map((a) => a.state), chosen: chosen?.id ? known.get(chosen.id) ?? "a new list" : chosen?.calendar ? "calendar" : null, lists: grew(start, await held()) };
    };
    // The app saves (or removes) on the phone first and sends it on: wait a little for it to arrive, and no longer than it takes,
    // because the notice with Undo goes after ten seconds. What has a place of its own (a trip, a recipe, the calendar) grows no list.
    const settled = (s) => step === "filed" ? Object.keys(s.lists).length > 0 || s.states.includes("applied") && (s.chosen === null || s.chosen === "calendar")
      : step === "undone" ? !filedSomething(s) : true;
    let seen = await see();
    for (let i = 0; i < 20 && !settled(seen); i++) { await new Promise((ok) => setTimeout(ok, 500)); seen = await see(); }
    steps[step] = seen;
    if (step === "filed") steps.right = landing(cases[at], seen.chosen);
    if (step === "undone") seen.back = steps.filed && filedSomething(steps.filed) ? !filedSomething(seen) : null;
  }
  async function finish() {
    if (at < 0) return;
    const { right = null, ...rest } = steps;
    await record({ caseId: cases[at].id, status: row?.status ?? null, right, steps: rest });
  }
  return async (request) => {
    const url = new URL(request.url);
    if (url.pathname === "/bench/next") {
      await finish();
      at++;
      steps = {}; row = null;
      if (at >= cases.length) return reply({ state: "done" });
      before = new Set((await imports()).map((r) => r.id));
      start = await held();
      const file = `Picture ${String(at + 1).padStart(2, "0")}`;
      await place(cases[at], file);
      return reply({ state: "add", file });
    }
    if (url.pathname === "/bench/import") {
      row = (await imports()).find((r) => !before.has(r.id)) ?? null;
      if (!row || WAITING.includes(row.status)) return reply({ state: "wait" });
      const want = cases[at].expected.list?.ids[0];
      return reply({ state: "review", row: row.id, actions: (await actions()).filter((a) => a.state === "proposed").map((a) => a.id),
        ...(want ? { place: person.listIds.get(want), placeName: person.lists?.find((l) => l.key === want)?.name } : {}) });
    }
    if (url.pathname === "/bench/note") { await look(url.searchParams.get("step") ?? "?"); return reply({ state: "ok" }); }
    return null;
  };
}

export function page(cases, records, spend, way) {
  const byId = new Map(records.map((r) => [r.caseId, r])), yes = (v) => v === null || v === undefined ? "–" : v ? "yes" : "**no**";
  const rows = cases.filter((c) => byId.has(c.id)).map((c) => {
    const r = byId.get(c.id), filed = r.steps.filed;
    return `| ${c.id} | ${c.quality} | ${r.status ?? "**not added**"} | ${filed && filedSomething(filed) ? filed.chosen ?? "its own place" : r.steps["not-shown"] ? "**not shown**" : "nothing filed"} | ${filed ? Object.entries(filed.lists).map(([k, n]) => `${k} ${n >= 0 ? "+" : ""}${n}`).join(", ") || "nothing" : "–"} | ${yes(r.right)} | ${yes(r.steps.undone?.back)} | ${r.personal} |`;
  });
  return `# The Smart Inbox in the simulator

${byId.size} of ${cases.length} images, way: ${way}.${way === "mock" ? " **The AI was a stand-in: what was read says nothing about the real AI.**" : ` ${pounds(spend.spentMicroUsd)} spent in every run so far.`}
Pictures of each step are in \`screenshots\`, numbered in this order. "Personal" counts personal details in what was sent to the AI, and must be 0.

| Case | Quality | Came back as | Filed to | What the lists gained | Right place | Undo took it back | Personal |
| --- | --- | --- | --- | --- | --- | --- | ---: |
${rows.join("\n")}
`;
}

const run = (cmd, args, options = {}) => new Promise((ok) => { const p = spawn(cmd, args, { stdio: "inherit", ...options }); p.on("error", () => ok(-1)); p.on("exit", (code) => ok(code ?? -1)); });
const output = (cmd, args) => new Promise((ok) => { let out = ""; const p = spawn(cmd, args, { stdio: ["ignore", "pipe", "ignore"] }); p.stdout.on("data", (d) => { out += d; }); p.on("error", () => ok("")); p.on("close", () => ok(out.trim())); });

/** Where the simulator's Files app keeps "On My iPhone". */
async function onMyPhone(sim) {
  const groups = join(homedir(), "Library/Developer/CoreSimulator/Devices", sim, "data/Containers/Shared/AppGroup");
  for (const g of await readdir(groups).catch(() => [])) {
    if (await output("plutil", ["-extract", "MCMMetadataIdentifier", "raw", join(groups, g, ".com.apple.mobile_container_manager.metadata.plist")]) === "group.com.apple.FileProvider.LocalStorage") return join(groups, g, "File Provider Storage");
  }
  throw new Error("this simulator has no Files storage yet: boot it and open Files once");
}

async function main(argv) {
  const need = Object.fromEntries(["images", "person", "sim", "derived"].map((k) => [k, flag(argv, k)])), way = flag(argv, "way", "mock"), count = Number(flag(argv, "count", 25));
  if (Object.values(need).some((v) => !v) || !/^[0-9A-F-]{36}$/i.test(need.sim) || !WAYS.includes(way) || !(count > 0)) { console.error("simulator.mjs --images <folder> --person <key> --sim <id> --derived <folder> [--count 25] [--only id,id] [--accounts <file>] [--out <folder>] [--way mock|key|relay]"); return 2; }
  const images = resolve(need.images), accounts = JSON.parse(await readFile(flag(argv, "accounts") ?? join(images, "accounts.json"), "utf8"));
  const out = resolve(flag(argv, "out", join(HOME, "runs", `simulator-${new Date().toISOString().slice(0, 16).replace(":", "")}`)));
  const people = readAccounts(accounts), cases = choose(await loadFolder(images, people), need.person, count, flag(argv, "only")?.split(",") ?? null);
  if (!cases.length) { console.error("no such person, or none of these cases are theirs"); return 2; }
  await mkdir(out, { recursive: true, mode: 0o700 });
  // One start, one folder: the app's own copy starts empty too.
  if ((await readdir(out)).length) { console.error("--out must be a new folder"); return 2; }
  const phone = await onMyPhone(need.sim), records = [], sent = [], placed = [];
  let current = null;
  const model = modelWay({ way, dir: out, inspect: (_, body) => inspection(current, body), mockReply: (_, prompt) => current?.mock[prompt],
    onCall: (_, c) => sent.push({ caseId: current?.id ?? null, ...c }) });
  const world = await openWorld({ dir: join(out, "world"), accounts, modelFetch: model.fetch }), person = world.people.get(need.person);
  const bench = director({
    cases, person, world,
    place: async (c, name) => {
      current = c;
      await mkdir(phone, { recursive: true });
      // A name that says nothing: the app sends it along.
      const file = join(phone, `${name}.${c.image.split(".").pop()}`);
      placed.push(file);
      await copyFile(join(images, c.image), file);
    },
    record: async (r) => {
      const calls = sent.filter((x) => x.caseId === r.caseId), personal = calls.reduce((n, x) => n + x.sent.private + Object.values(x.sent.kinds).reduce((a, b) => a + b, 0), 0);
      records.push({ ...r, personal, calls });
      await appendFile(join(out, "records.jsonl"), `${JSON.stringify(records.at(-1))}\n`, { mode: 0o600 });
      console.log(`${records.length}/${cases.length} ${r.caseId} ${r.status ?? "not added"}`);
    },
  });
  const server = await serve(async (request) => await bench(request) ?? await world.handle(request));
  world.address = server.url;
  const sweep = setInterval(() => world.work(), 5_000);
  let code = 1;
  try {
    // A new app: nothing of an earlier test, and no account of anyone's.
    await run("xcrun", ["simctl", "uninstall", need.sim, APP]);
    const result = join(out, "result.xcresult");
    code = await run("xcodebuild", ["test-without-building", "-project", fileURLToPath(new URL("../../../ios/Clearlist.xcodeproj", import.meta.url)), "-scheme", "Clearlist", "-destination", `id=${need.sim}`,
      "-derivedDataPath", resolve(need.derived), "-resultBundlePath", result, "-parallel-testing-enabled", "NO", "-only-testing:ClearlistUITests/InboxLiveUITests"],
    { stdio: ["ignore", "ignore", "inherit"], env: { ...withoutSecrets(process.env), TEST_RUNNER_CLEARLIST_LIVE_PORT: String(server.port), TEST_RUNNER_CLEARLIST_LIVE_PERSON: person.id } });
    await run("xcrun", ["xcresulttool", "export", "attachments", "--path", result, "--output-path", join(out, "screenshots")]);
  } finally {
    clearInterval(sweep);
    for (const f of placed) await rm(f, { force: true });
    await server.close();
    await world.close();
  }
  await writeFile(join(out, "simulator.md"), page(cases, records, model.stop.state(), way));
  console.log(`${records.length} of ${cases.length} images. ${join(out, "simulator.md")}${model.stopped() ? `\nStopped: ${model.stopped()}.` : ""}`);
  return code === 0 && records.length === cases.length ? 0 : 1;
}

/** The test's own programs never see the key or the relay's token. */
export const withoutSecrets = (env) => Object.fromEntries(Object.entries(env).filter(([k]) => !/^CLEARLIST_(?:TEST_ANTHROPIC|RELAY)_/.test(k)));

if (process.argv[1] && await realpath(process.argv[1]) === fileURLToPath(import.meta.url)) process.exitCode = await main(process.argv.slice(2));
