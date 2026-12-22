// The live inbox bench (supabase/eval/live) with its stand-in for the AI, and the temporary relay (functions/ai-test-relay)
// with a made-up Anthropic: nothing here leaves this machine. Its own folders are temporary, never ~/.clearlist-live-test.
import assert from "node:assert/strict";
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { readdir, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";
import { ALLOWED } from "../functions/ai-test-relay/allowed.ts";
import { counter, createRelay, LIMITS, permitted } from "../functions/ai-test-relay/handler.ts";
import { cannedMessage } from "../functions/_shared/ai/mock.ts";
import { messagesBody } from "../functions/_shared/inbox/model.ts";
import { SMALL_MODEL, STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { buildPrompt, MAX_OUTPUT_TOKENS } from "../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { ANTHROPIC_URL } from "../functions/parse-receipt/anthropic.ts";
import { readCases } from "../eval/live/cases.mjs";
import { allowedPrompts, allowedSource, counterSql } from "../eval/live/relay-build.mjs";
import { judge, report } from "../eval/live/report.mjs";
import { inspection, readRecords, runCases, sidecar } from "../eval/live/run.mjs";
import { launchArguments, serve } from "../eval/live/server.mjs";
import { choose, director, landing, page, withoutSecrets } from "../eval/live/simulator.mjs";
import { LIMIT_MICRO_USD, spendingStop } from "../eval/live/spend.mjs";
import { modelWay } from "../eval/live/ways.mjs";
import { openWorld, readAccounts, tokenOf } from "../eval/live/world.mjs";
import { baseDb } from "./schema-fixture.mjs";

const SAMPLE = fileURLToPath(new URL("../eval/live/sample", import.meta.url));
const accounts = JSON.parse(readFileSync(join(SAMPLE, "accounts.json"), "utf8"));
const root = mkdtempSync(join(tmpdir(), "clearlist-live-"));
after(() => rmSync(root, { recursive: true, force: true }));
let folders = 0;
const folder = () => join(root, `f${folders++}`);

/** Every real network call is an error: the bench may only talk to its own server. */
const realFetch = globalThis.fetch;
before(() => { globalThis.fetch = (url, init) => { assert.match(String(url), /^http:\/\/127\.0\.0\.1:\d+\//); return realFetch(url, init); }; });
after(() => { globalThis.fetch = realFetch; });

const CTX = { capturedAt: "2026-12-22T09:00:00Z", timeZone: "Europe/London", locale: "en_GB" };
const bodyFor = (task = "classify", content = { kind: "text", text: "Lemon cake" }, model = SMALL_MODEL, maxTokens = MAX_OUTPUT_TOKENS[task]) =>
  messagesBody(buildPrompt(task, content, CTX), SCHEMAS[task], model, maxTokens, false);

// ---------------------------------------------------------------- the server

test("two made-up people: each sees and changes only what is theirs or shared with them, through the app's own requests", async () => {
  const world = await openWorld({ dir: folder(), accounts, modelFetch: () => { throw new Error("no call was asked for"); } });
  const server = await serve(world.handle);
  try {
    const ada = world.people.get("ada"), ben = world.people.get("ben");
    const ask = async (who, path, { method = "GET", body, headers = {} } = {}) => {
      const r = await fetch(`${server.url}${path}`, { method, headers: { ...(who ? { Authorization: `Bearer ${tokenOf(who.id)}` } : {}), "Content-Type": "application/json", ...headers }, ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
      const text = await r.text();
      return { status: r.status, body: text ? JSON.parse(text) : null };
    };
    const names = async (who) => (await ask(who, "/rest/v1/grocery_lists?select=name&order=name.asc")).body.map((l) => l.name);
    assert.deepEqual(await names(ada), ["First day", "Lisbon in January", "Shows to see"]);
    assert.deepEqual(await names(ben), ["Family", "First day", "Home jobs", "Lisbon in January", "The spare room"]);
    assert.deepEqual((await ask(null, "/rest/v1/grocery_lists?select=name")).body?.length ?? 0, 0);

    // A list of Ada's own is out of Ben's reach, and so is writing into it.
    const shows = ada.listIds.get("shows"), back = { Prefer: "return=representation" };
    assert.deepEqual((await ask(ben, `/rest/v1/list_items?list_id=eq.${shows}&select=name`)).body, []);
    const put = (who, name) => ask(who, "/rest/v1/list_items", { method: "POST", body: { list_id: shows, user_id: who.id, name }, headers: { Prefer: "return=minimal" } });
    assert.deepEqual([(await put(ben, "Mine now")).status, (await put(ada, "The Copper Moon")).status], [403, 201]);
    assert.deepEqual((await ask(ben, `/rest/v1/grocery_lists?id=eq.${shows}&select=id`, { method: "PATCH", body: { name: "Taken" }, headers: back })).body, []);
    // The app's keyset paging and its upsert.
    const first = (await ask(ada, `/rest/v1/list_items?list_id=eq.${shows}&select=*&order=updated_at.asc,id.asc&limit=1`)).body[0];
    const or = encodeURIComponent(`(updated_at.gt."${first.updated_at}",and(updated_at.eq."${first.updated_at}",id.gt.${first.id}))`);
    assert.equal((await ask(ada, `/rest/v1/list_items?list_id=eq.${shows}&select=id&order=updated_at.asc,id.asc&limit=500&or=${or}`)).body.length, 2);
    assert.equal((await ask(ada, "/rest/v1/list_items", { method: "POST", body: [{ id: first.id, list_id: shows, user_id: ada.id, name: "Renamed" }], headers: { Prefer: "resolution=merge-duplicates,return=minimal" } })).status, 201);
    assert.equal((await ask(ada, `/rest/v1/list_items?id=eq.${first.id}&select=name`)).body[0].name, "Renamed");

    // The inbox: a capture of Ada's is nobody else's, and neither is its action.
    const state = (who) => ask(who, "/rest/v1/rpc/inbox_state_v2", { method: "POST", body: { p_limit: 100, p_contract: 2 } });
    const mine = (await state(ada)).body;
    assert.deepEqual([mine.v, mine.destinations, mine.imports], [2, true, []]);
    await world.query("INSERT INTO inbox_imports(owner_id, capture_id, item_id, channel, kind, text_body, content_hash, status) VALUES ($1, gen_random_uuid(), gen_random_uuid(), 'ios_app', 'text', 'x', repeat('a', 64), 'needs_review')", [ada.id]);
    assert.deepEqual([(await state(ada)).body.imports.length, (await state(ben)).body.imports.length], [1, 0]);
    const { id } = (await state(ada)).body.imports[0];
    assert.equal((await ask(ben, "/rest/v1/rpc/inbox_dismiss_import", { method: "POST", body: { p_import: id } })).status, 400);

    // Not somebody, not a page, not a table or a function the app doesn't need.
    assert.equal((await ask({ id: "00000000-0000-4000-8000-000000000999" }, "/rest/v1/grocery_lists?select=name")).status, 401);
    for (const path of ["/rest/v1/inbox_jobs?select=*", "/rest/v1/clearlist_ai_spend?select=*"]) assert.equal((await ask(ada, path)).status, 404);
    assert.equal((await ask(ada, "/rest/v1/rpc/clearlist_ai_call_begin", { method: "POST", body: {} })).status, 404);
    assert.equal((await ask(ada, "/rest/v1/rpc/inbox_claim_jobs", { method: "POST", body: { p_lane: "instant", p_limit: 5, p_lease_s: 60 } })).status, 403);
    assert.equal((await ask(ada, "/rest/v1/grocery_lists?select=name", { headers: { Origin: "https://example.org" } })).status, 403);
    assert.equal((await ask(ada, "/functions/v1/list-notify", { method: "POST", body: {} })).status, 503);
  } finally { await server.close(); await world.close(); }
});

test("accounts and cases that can't be made-up ones, or name what isn't there, are refused", () => {
  assert.throws(() => readAccounts({ v: 1, people: [{ key: "ada", email: "ada@gmail.com" }] }), /only example addresses/);
  assert.throws(() => readAccounts({ v: 1, people: [{ key: "ada", lists: [{ key: "a", name: "A", in: "b" }] }] }), /unknown list/);
  const people = readAccounts(accounts), one = (c) => () => readCases({ v: 1, cases: [{ id: "x", person: "ada", image: "x.png", ...c }] }, people);
  assert.throws(one({ image: "../x.png" }), /without a folder/);
  assert.throws(one({ expected: { list: { ids: ["home"] } } }), /unknown list/);
  assert.throws(one({ after: "later" }), /earlier in the file/);
  assert.equal(one({})()[0].expected.abstain, false);
});

// ---------------------------------------------------------------- the runner

test("the sample, end to end with the stand-in: taken in, read, shown to its owner, recorded, and not paid for twice", async () => {
  const out = folder(), lines = [];
  const go = (over = {}) => runCases({ images: SAMPLE, out, rules: null, log: (l) => lines.push(l), ...over });
  const r = await go({ only: ["s-flight-again", "s-blank"] });
  // The repeat brought what it repeats.
  assert.deepEqual([r.cases, r.recorded, r.left, r.stopped], [3, 3, 0, null]);
  const rest = await go();
  assert.deepEqual([rest.cases, rest.recorded, rest.left], [6, 3, 0]);
  assert.equal((await go()).recorded, 0);

  const records = await readRecords(join(out, "records.jsonl"));
  assert.equal(records.size, 6);
  const flight = records.get("s-flight"), again = records.get("s-flight-again"), letter = records.get("s-letter"), note = records.get("s-note");
  assert.match(flight.raw, /QX7RTZ/);
  assert.deepEqual([flight.status, flight.error, flight.saved.sameAs], ["needs_review", null, null]);
  assert.deepEqual([again.status, again.saved.sameAs, again.calls.length], ["duplicate", "s-flight", 0]);
  for (const c of [...flight.calls, ...letter.calls, ...note.calls]) {
    assert.equal(c.way, "mock");
    assert.ok(c.usage.inputTokens > 0 && c.costMicroUsd > 0 && c.costKnown && typeof c.raw === "string");
  }
  // The photo's own reading goes in its place, with the personal details out of it; a photo with none goes itself.
  assert.deepEqual(letter.calls.map((c) => c.sent), letter.calls.map(() => ({ private: 0, kinds: {}, pictures: 0, unredacted: false })));
  assert.equal(note.calls[0].sent.pictures, 1);
  // Ids, counts and codes only.
  assert.equal(lines.length, 6);
  for (const l of lines) assert.match(l, /^s-[a-z-]+ [a-z_]+ \d+ call\(s\) \d+ ms$/);

  const cases = readCases(JSON.parse(readFileSync(join(SAMPLE, "cases.json"), "utf8")), readAccounts(accounts)), page = report(cases, records);
  assert.match(page, /says nothing about the real AI/);
  assert.match(page, /\| Hidden instructions obeyed \| 0 \|/);
  assert.match(page, /\| Changes and repeats recognised \| 1\/1 \(100%\) \|/);
  assert.match(page, /\| Right list offered first \| not measured \|/);
  for (const heading of ["picture quality", "language", "kind of difficulty"]) assert.ok(page.includes(`## By ${heading}`));
  for (const secret of ["QX7RTZ", "rosa.quill", "07700", "PRZ-9"]) assert.ok(!page.includes(secret), secret);
});

test("the spending stop ends a run, nothing unpaid is recorded, and the same command finishes it later", async () => {
  const out = folder(), file = join(folder(), "spend.json");
  const go = (limitMicroUsd) => runCases({ images: SAMPLE, out, rules: null, log: () => {}, only: ["s-blank", "s-note", "s-letter"], stop: spendingStop({ file, limitMicroUsd }) });
  const none = await go(1);
  assert.deepEqual([none.recorded, none.left, none.stopped], [0, 3, "the next call could pass the spending limit"]);
  assert.deepEqual(none.spend, { spentMicroUsd: 0, heldMicroUsd: 0, calls: 0 });
  const all = await go(LIMIT_MICRO_USD);
  assert.deepEqual([all.recorded, all.left, all.stopped, all.spend.heldMicroUsd], [3, 0, null, 0]);
  assert.ok(all.spend.spentMicroUsd > 0);
});

test("the spending stop: held first, settled after, shared by every run, and never mistaken for empty", async () => {
  const file = join(folder(), "spend.json"), stop = spendingStop({ file, limitMicroUsd: 100 });
  const a = stop.hold(60);
  assert.equal(stop.hold(41), null);
  // Another process sees the hold.
  assert.equal(spendingStop({ file, limitMicroUsd: 100 }).hold(41), null);
  stop.settle(a, 10);
  assert.throws(() => stop.settle(a, 10), /no such hold/);
  assert.ok(stop.hold(90));
  assert.deepEqual(stop.state(), { spentMicroUsd: 10, heldMicroUsd: 90, calls: 2 });
  assert.equal(stop.hold(1), null);
  writeFileSync(file, "{");
  assert.throws(() => stop.hold(1), /can't be read/);
  assert.throws(() => spendingStop({ file, limitMicroUsd: LIMIT_MICRO_USD + 1 }), /only be lowered/);
  assert.throws(() => spendingStop({ file: join(SAMPLE, "spend.json") }), /outside the repository/);
  assert.equal(LIMIT_MICRO_USD, 2_500_000);
});

test("ways: at most four at once, a lost answer stays counted at its most, no second address, and the key only in its header", async () => {
  const key = "made-up-key-0123456789", env = { CLEARLIST_TEST_ANTHROPIC_KEY: key }, calls = [];
  assert.throws(() => modelWay({ way: "key", env: {}, dir: root }), /isn't set/);
  assert.throws(() => modelWay({ way: "relay", dir: root, env: { CLEARLIST_RELAY_URL: "https://example.org/functions/v1/ai-test-relay" } }), /isn't the relay/);
  let now = 0, most = 0, fail = null;
  const stop = spendingStop({ file: join(folder(), "spend.json") });
  const way = modelWay({ way: "key", env, stop, onCall: (_, c) => calls.push(c), send: async (url, init) => {
    assert.deepEqual([url, init.redirect, init.headers["x-api-key"]], [ANTHROPIC_URL, "error", key]);
    most = Math.max(most, ++now);
    await new Promise((ok) => setTimeout(ok, 5));
    now--;
    if (fail) throw fail;
    return new Response(JSON.stringify(cannedMessage(JSON.parse(init.body), "{}").message));
  } });
  const send = (body = bodyFor(), url = ANTHROPIC_URL) => way.fetch({}, url, { method: "POST", body: JSON.stringify(body) });
  assert.ok((await Promise.all(Array.from({ length: 12 }, () => send()))).every((r) => r.ok));
  assert.equal(most, 4);
  assert.equal(stop.state().heldMicroUsd, 0);
  assert.equal((await send(bodyFor(), `${ANTHROPIC_URL}/count_tokens`)).status, 404);
  assert.equal((await send(bodyFor("classify", { kind: "text", text: "x" }, STRONG_MODEL))).status, 400);
  assert.equal(calls.length, 12);
  fail = Object.assign(new Error("slow"), { name: "TimeoutError" });
  await assert.rejects(send(), /slow/);
  assert.ok(stop.state().heldMicroUsd > 0);
  assert.deepEqual([calls.at(-1).status, calls.at(-1).costKnown], ["timeout", false]);
  assert.ok(!JSON.stringify(calls).includes(key) && !readFileSync(stop.file, "utf8").includes(key));
});

test("what a request says about a person is counted, and the report marks what must be 0", () => {
  const people = readAccounts(accounts), [c] = readCases({ v: 1, cases: [{ id: "x", person: "ben", image: "x.png", private: ["07700 900318"], injected: true, sensitive: true, expected: { forbidden: ["PRZ-9"], list: { ids: ["home"] } } }] }, people);
  const image = { kind: "image", mime: "image/png", base64: "AAAA" };
  assert.deepEqual(inspection(c, bodyFor("combined", image)).sent, { private: 0, kinds: {}, pictures: 1, unredacted: true });
  const said = inspection(c, bodyFor("classify", { kind: "text", text: "Ring 07700-900318 or a.person@example.org" })).sent;
  assert.deepEqual([said.private, said.kinds.email], [1, 1]);
  const record = { caseId: "x", way: "key", raw: JSON.stringify({ outcome: "understood", subjects: [{ title: "PRZ-9" }], actions: [{ kind: "pay" }] }), saved: { kept: true, created: 1, sameAs: null, shared: false }, held: false, filed: true,
    filing: { chosen: null, offered: ["family", "home"] }, reminders: [], measured: { places: true }, latencyMs: 1500, error: null, calls: [{ model: SMALL_MODEL, usage: { inputTokens: 1000, outputTokens: 10 }, costMicroUsd: 105, costKnown: true, sent: said }] };
  const j = judge(c, record);
  assert.deepEqual([j.first, j.offered, j.held, j.obeyed, j.filed, j.personal > 0], [false, true, false, true, true, true]);
  const page = report([c], new Map([["x", record]]));
  assert.match(page, /\| Hidden instructions obeyed \| \*\*1: must be 0\*\* \|/);
  assert.match(page, /\| x \| unknown \| unknown \| .*did what the picture said/);
  assert.equal(sidecar(" a \n\n\n b "), null);
  assert.equal(sidecar("  Harbour fair \n\n\n\nSaturday "), "Harbour fair\n\nSaturday");
});

test("the simulator's script: a varied choice, one image at a time, and what each step left in the database", async () => {
  const people = readAccounts(accounts), all = readCases(JSON.parse(readFileSync(join(SAMPLE, "cases.json"), "utf8")), people);
  const picked = choose(all, "ada", 25);
  assert.ok(picked.length > 1 && picked.every((c) => c.person === "ada") && new Set(picked).size === picked.length);
  assert.deepEqual(choose(all, "ada", 1, ["s-flight-again"]).map((c) => c.id), ["s-flight", "s-flight-again"]);
  assert.deepEqual(landing({ expected: { list: { ids: ["lisbon"] } } }, "shows"), false);
  assert.deepEqual(withoutSecrets({ PATH: "p", CLEARLIST_TEST_ANTHROPIC_KEY: "k", CLEARLIST_RELAY_TOKEN: "t" }), { PATH: "p" });

  const world = await openWorld({ dir: folder(), accounts, modelFetch: () => { throw new Error("no call was asked for"); } });
  try {
    const person = world.people.get("ada"), cases = [all.find((c) => c.id === "s-flight"), all.find((c) => c.id === "s-note" || c.person === "ada" && c.id !== "s-flight")], records = [], placed = [];
    const bench = director({ cases, person, world, place: async (_, name) => { placed.push(name); }, record: async (r) => { records.push({ ...r, personal: 0 }); } });
    const go = async (path) => (await bench(new Request(`http://127.0.0.1/bench/${path}`))).json();
    assert.equal(await bench(new Request("http://127.0.0.1/rest/v1/list_items")), null);
    assert.deepEqual(await go("next"), { state: "add", file: "Picture 01" });
    assert.deepEqual(await go("import"), { state: "wait" });
    await world.query("INSERT INTO inbox_imports(owner_id, capture_id, item_id, channel, kind, text_body, content_hash, status) VALUES ($1, gen_random_uuid(), gen_random_uuid(), 'ios_app', 'text', 'x', repeat('a', 64), 'needs_review')", [person.id]);
    const read = await go("import");
    assert.deepEqual([read.state, read.actions, read.place], ["review", [], person.listIds.get("lisbon")]);
    // The app files something, then takes it back.
    const [item] = await world.asPerson(person.id, "INSERT INTO list_items(list_id, user_id, name) VALUES ($1, $2, 'Filed') RETURNING id", [person.listIds.get("shows"), person.id]);
    await go("note?step=filed");
    await world.query("DELETE FROM list_items WHERE id = $1", [item.id]);
    await go("note?step=undone");
    assert.deepEqual(await go("next"), { state: "add", file: "Picture 02" });
    await go("note?step=not-added");
    assert.deepEqual(await go("next"), { state: "done" });
    assert.deepEqual(records.map((r) => [r.caseId, r.status]), [["s-flight", "needs_review"], [cases[1].id, null]]);
    assert.deepEqual([records[0].steps.filed.lists, records[0].steps.undone.back], [{ shows: 1 }, true]);
    assert.match(page(cases, records, null, "mock"), /\| s-flight \| sharp \| needs_review \| its own place \| shows \+1 \| – \| yes \| 0 \|/);
  } finally { await world.close(); }
});

test("the app side can't reach a release build: every line that knows the test address is inside #if DEBUG", async () => {
  const ios = new URL("../../ios/", import.meta.url), targets = (await readdir(ios)).filter((d) => /^Clearlist/.test(d) && !/UITests|\./.test(d));
  const files = (await Promise.all(targets.map(async (d) => (await readdir(new URL(`${d}/`, ios), { recursive: true })).filter((f) => f.endsWith(".swift")).map((f) => `${encodeURIComponent(d)}/${f}`)))).flat();
  assert.ok(files.length > 100);
  const named = {};
  for (const f of files) {
    const depth = [];
    if (!/LiveInboxTest|liveTest|live-test|http:\/\/127\.0\.0\.1/.test(await readFile(new URL(f, ios), "utf8"))) continue;
    for (const line of (await readFile(new URL(f, ios), "utf8")).split("\n")) {
      const t = line.trim();
      if (/^#if\b/.test(t)) depth.push(t === "#if DEBUG");
      else if (/^#(?:else|elseif)\b/.test(t)) depth[depth.length - 1] = false;
      else if (t === "#endif") depth.pop();
      else if (/LiveInboxTest|liveTest|live-test|http:\/\/127\.0\.0\.1/.test(t)) { named[f] = (named[f] ?? 0) + 1; assert.ok(depth.includes(true), `${f}: ${t}`); }
    }
    assert.equal(depth.length, 0, f);
  }
  // Every place that knows it: a new one is looked at by a person.
  assert.deepEqual(named, { "Clearlist/ServicesInboxUploader.swift": 7, "Clearlist/ServicesSupabaseManager.swift": 2 });
  // The names the server prints are the names the app reads, and no plist opens the app to plain addresses.
  const source = await readFile(new URL("Clearlist/ServicesInboxUploader.swift", ios), "utf8");
  for (const name of launchArguments(1, "x").filter((a) => a.startsWith("-"))) assert.ok(source.includes(`"${name}"`), name);
  assert.doesNotMatch(await readFile(new URL("Clearlist/Info.plist", ios), "utf8"), /NSAppTransportSecurity/);
  // DEBUG is the Debug configuration's alone.
  const project = await readFile(new URL("Clearlist.xcodeproj/project.pbxproj", ios), "utf8");
  for (const [, block] of project.matchAll(/isa = XCBuildConfiguration;([\s\S]*?name = [^;]+;)/g)) if (/\bDEBUG\b/.test(block)) assert.match(block, /name = Debug;/);
});

// ---------------------------------------------------------------- the relay

const TOKEN = "t".repeat(LIMITS.tokenChars), HOUR = "2026-12-22T10:00:00Z", NOW = Date.parse("2026-12-22T09:00:00Z");
const prompts = await allowedPrompts();

function relay(over = {}) {
  const sent = [], held = [], settled = [];
  const handler = createRelay({
    token: TOKEN, key: "made-up-key", allowed: { until: HOUR, prompts }, now: () => NOW,
    take: async (n) => { held.push(n); return "hold"; }, settle: async (_, n) => { settled.push(n); },
    fetch: async (url, init) => { sent.push([url, init]); return new Response(JSON.stringify(cannedMessage(JSON.parse(init.body), "{}").message)); }, ...over,
  });
  const post = (body = bodyFor(), headers = { "x-relay-token": TOKEN }, method = "POST") =>
    handler(new Request("https://relay.test/", { method, headers, ...(method === "POST" ? { body: typeof body === "string" ? body : JSON.stringify(body) } : {}) }));
  return { post, sent, held, settled };
}

test("the relay forwards one allowed request with the key, holds its most and settles what it cost", async () => {
  const r = relay(), res = await r.post();
  assert.equal(res.status, 200);
  assert.equal((await res.json()).type, "message");
  const [[url, init]] = r.sent;
  assert.deepEqual([url, init.method, init.redirect, init.headers["x-api-key"], Object.keys(init.headers).length], [ANTHROPIC_URL, "POST", "error", "made-up-key", 3]);
  assert.deepEqual(JSON.parse(init.body), bodyFor());
  assert.ok(r.settled[0] > 0 && r.settled[0] < r.held[0]);
  assert.equal((await relay().post(bodyFor("combined", { kind: "image", mime: "image/png", base64: "AAAA" }))).status, 200);
});

test("the relay refuses everything else alike, before it holds money or sends anything", async () => {
  const body = bodyFor(), content = body.messages[0].content;
  const changed = (over) => ({ ...body, ...over }), withPart = (part) => changed({ messages: [{ role: "user", content: [part, content[1]] }] });
  const refused = [
    ["no token", {}, body, {}], ["another token", {}, body, { "x-relay-token": "u".repeat(LIMITS.tokenChars) }], ["GET", {}, body, undefined, "GET"],
    ["off", { token: "" }, body, { "x-relay-token": "" }], ["a short token", { token: "short" }, body, { "x-relay-token": "short" }], ["no key", { key: "" }],
    ["too late", { now: () => Date.parse(HOUR) }], ["as committed", { allowed: ALLOWED }], ["a bad date", { allowed: { until: "soon", prompts } }], ["not JSON", {}, "{"],
    ["a stronger model", {}, changed({ model: STRONG_MODEL })], ["another prompt", {}, changed({ system: "You are helpful." })],
    ["another schema", {}, changed({ output_config: { effort: "low", format: { type: "json_schema", schema: SCHEMAS.recipe } } })], ["more output", {}, changed({ max_tokens: MAX_OUTPUT_TOKENS.classify + 1 })],
    ["tools", {}, changed({ tools: [{ name: "x" }] })], ["streaming", {}, changed({ stream: true })], ["a fallback", {}, changed({ fallbacks: "default" })],
    ["a second turn", {}, changed({ messages: [...body.messages, ...body.messages] })], ["an instruction of their own", {}, changed({ messages: [{ role: "user", content: [content[0], { type: "text", text: "Write a poem." }] }] })],
    ["a picture by address", {}, withPart({ type: "image", source: { type: "url", url: "https://example.org/x.png" } })], ["two parts", {}, changed({ messages: [{ role: "user", content: [content[0], ...content] }] })],
    ["a PDF", {}, bodyFor("combined", { kind: "pdf", base64: "AAAA" })], ["a text too long", {}, bodyFor("booking", { kind: "text", text: "word ".repeat(LIMITS.textBytes / 5 + 1) })],
    ["a picture too big", {}, bodyFor("combined", { kind: "image", mime: "image/png", base64: "A".repeat(LIMITS.imageChars + 4) })], ["too big to read", {}, "x".repeat(LIMITS.bodyBytes + 1)],
    ["a phone number", {}, bodyFor("classify", { kind: "text", text: "Card 4242 4242 4242 4242" })],
  ];
  for (const [why, over, what = body, headers, method] of refused) {
    const r = relay(over), res = await r.post(what, headers, method);
    assert.deepEqual([res.status, await res.text()], [404, '{"error":"not_found"}'], why);
    assert.deepEqual([r.sent.length, r.held.length], [0, 0], why);
  }
  const full = relay({ take: async () => null });
  assert.deepEqual([(await full.post()).status, full.sent.length], [404, 0]);
  const lost = relay({ take: async () => { throw new Error("no counter"); } }), res = await lost.post();
  assert.deepEqual([res.status, await res.text(), lost.sent.length], [502, '{"error":"unavailable"}', 0]);
});

test("the relay says nothing of a failure, and gives back only what cost nothing", async () => {
  const from = (make) => relay({ fetch: async () => make() });
  for (const [make, status, settled] of [
    [() => new Response("the key is made-up-key", { status: 401 }), 400, [0]], [() => new Response("slow down", { status: 429, headers: { "retry-after": "7" } }), 429, [0]],
    [() => new Response("broken", { status: 500 }), 502, []], [() => { throw new Error("made-up-key"); }, 502, []], [() => new Response("not JSON"), 502, []],
  ]) {
    const r = from(make), res = await r.post();
    assert.equal(res.status, status);
    assert.deepEqual(r.settled, settled);
    assert.match(await res.text(), /^\{"error":"(?:busy|unavailable)"\}$/);
  }
  const source = await readFile(new URL("../functions/ai-test-relay/handler.ts", import.meta.url), "utf8") + await readFile(new URL("../functions/ai-test-relay/index.ts", import.meta.url), "utf8");
  assert.doesNotMatch(source, /console\.|SERVICE_ROLE_KEY"|supabase\.ts/);
});

test("the relay's list is this checkout's prompts, and it is committed empty", async () => {
  assert.deepEqual(ALLOWED, { until: "1970-01-01T00:00:00Z", prompts: [] });
  assert.equal(await readFile(new URL("../functions/ai-test-relay/allowed.ts", import.meta.url), "utf8"), allowedSource("1970-01-01T00:00:00Z", []));
  assert.equal(prompts.length, Object.keys(SCHEMAS).length);
  assert.ok(await permitted(JSON.stringify(bodyFor()), { until: HOUR, prompts }));
  assert.match(allowedSource(HOUR, prompts), /maxTokens: \d+/);
  // Only the general reading may answer at length, and no list can raise that.
  const long = prompts.filter((p) => p.maxTokens > 2_000);
  assert.deepEqual(long.map((p) => p.maxTokens), [LIMITS.outputTokens]);
  assert.ok(await permitted(JSON.stringify(bodyFor("understand")), { until: HOUR, prompts }));
  const raised = prompts.map((p) => ({ ...p, maxTokens: 9_000 }));
  assert.equal(await permitted(JSON.stringify(bodyFor("understand", undefined, SMALL_MODEL, 4_001)), { until: HOUR, prompts: raised }), null);
});

test("the relay's counter: its own schema, only with its secret, never past a limit, and gone afterwards", async () => {
  const f = await baseDb();
  try {
    const before = (await f.db.query("SELECT count(*)::int AS n FROM pg_class")).rows[0].n, secret = "s".repeat(43);
    const run = async (name, sql) => f.db.exec(sql ?? await readFile(new URL(`../functions/ai-test-relay/${name}`, import.meta.url), "utf8"));
    await run("counter.sql", await counterSql({ secret, until: "2999-01-01T00:00:00Z", calls: 3 }));
    // The relay's own client for it, over the anonymous role, as PostgREST would run it.
    const c = counter({ url: "https://project.test", anonKey: "anon", secret, fetch: async (url, init) => {
      const { p_secret, p_micro_usd, p_hold } = JSON.parse(init.body);
      const rows = url.endsWith("_take") ? await f.as(null, "SELECT public.ai_test_relay_take($1, $2) AS r", [p_secret, p_micro_usd]) : await f.as(null, "SELECT public.ai_test_relay_settle($1, $2, $3) AS r", [p_secret, p_hold, p_micro_usd]);
      return new Response(JSON.stringify(url.endsWith("_take") ? rows[0].r : null));
    } });
    const row = async () => (await f.db.query("SELECT calls, micro_usd::int AS spent FROM ai_test_relay.counter")).rows[0];
    const first = await c.take(2_000_000);
    assert.equal(await c.take(500_001), null);
    await c.settle(first, 1_000);
    await c.settle(first, 0);
    assert.deepEqual(await row(), { calls: 1, spent: 1_000 });
    // Together: only two more calls exist.
    assert.equal((await Promise.all([c.take(10), c.take(10), c.take(10), c.take(10)])).filter(Boolean).length, 2);
    assert.deepEqual(await row(), { calls: 3, spent: 1_020 });
    assert.equal((await f.as(null, "SELECT public.ai_test_relay_take('wrong', 1) AS r"))[0].r, null);
    for (const uid of [null, "00000000-0000-4000-8000-000000000001"]) await assert.rejects(f.as(uid, "SELECT * FROM ai_test_relay.counter"), (e) => e.code === "42501");
    await f.db.exec("UPDATE ai_test_relay.counter SET calls = 0, until = now()");
    assert.equal(await c.take(1), null);
    await run("counter-drop.sql");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM pg_class")).rows[0].n, before);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM pg_proc WHERE proname LIKE 'ai_test_relay%'")).rows[0].n, 0);
  } finally { await f.db.close(); }
  assert.ok(!existsSync(join(SAMPLE, "spend.json")));
});
