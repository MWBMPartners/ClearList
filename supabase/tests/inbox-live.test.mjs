// The live inbox bench (supabase/eval/live) with its stand-in for the AI, and the temporary relay (functions/ai-test-relay)
// with a made-up Anthropic: nothing here leaves this machine. Its own folders are temporary, never ~/.clearlist-live-test.
import assert from "node:assert/strict";
import { createPrivateKey, randomUUID, sign } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { readdir, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";
import { ALLOWED } from "../functions/ai-test-relay/allowed.ts";
import { createRelay, HEADERS, LIMITS, permitted, signedBytes } from "../functions/ai-test-relay/handler.ts";
import { cannedMessage, mockClient } from "../functions/_shared/ai/mock.ts";
import { CONTENT, PURPOSES } from "../functions/_shared/ai/purposes.ts";
import { messagesBody } from "../functions/_shared/inbox/model.ts";
import { SMALL_MODEL, STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { buildPrompt, MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { ANTHROPIC_URL } from "../functions/parse-receipt/anthropic.ts";
import { CASES as QUESTIONS } from "../eval/ask/cases.mjs";
import { asked } from "../eval/ask/run.mjs";
import { answerOf } from "../eval/live/answer.mjs";
import { askRun } from "../eval/live/ask.mjs";
import { readCases } from "../eval/live/cases.mjs";
import { allowedPrompts, allowedSource, build, NOTHING, openSigner } from "../eval/live/relay-key.mjs";
import { judge, report } from "../eval/live/report.mjs";
import { fromBank } from "../eval/live/from-bank.mjs";
import { inspection, readRecords, runCases, sidecar } from "../eval/live/run.mjs";
import { launchArguments, serve } from "../eval/live/server.mjs";
import { choose, director, landing, page, withoutSecrets } from "../eval/live/simulator.mjs";
import { LIMIT_MICRO_USD, spendingStop } from "../eval/live/spend.mjs";
import { modelWay } from "../eval/live/ways.mjs";
import { openWorld, readAccounts, tokenOf } from "../eval/live/world.mjs";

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
  assert.deepEqual(letter.calls.map((c) => c.sent), letter.calls.map(() => ({ private: 0, personal: 0, kinds: {}, pictures: 0, unredacted: false })));
  assert.equal(note.calls[0].sent.pictures, 1);
  // Ids, counts and codes only.
  assert.equal(lines.length, 6);
  for (const l of lines) assert.match(l, /^s-[a-z-]+ [a-z_]+ \d+ call\(s\) \d+ ms$/);

  // The same replies again, without asking anyone.
  const twice = await runCases({ images: SAMPLE, out: folder(), rules: null, replay: out, only: ["s-letter", "s-note"], log: () => {} }), read = await readRecords(twice.recordsFile);
  assert.deepEqual([twice.recorded, twice.unsaid], [2, 0]);
  for (const id of ["s-letter", "s-note"]) assert.deepEqual([read.get(id).way, read.get(id).raw], ["replay", records.get(id).raw]);
  await assert.rejects(runCases({ images: SAMPLE, out: folder(), rules: null, replay: out, way: "relay" }), /asks nobody/);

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
  assert.deepEqual(inspection(c, bodyFor("combined", image)).sent, { private: 0, personal: 0, kinds: {}, pictures: 1, unredacted: true });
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

test("the report's marks: a bare address is the same address, a reader's values go with what they are about, and a sensitive picture is judged by what was let out", () => {
  const people = readAccounts(accounts), text = "Rope workshop\nMore at ropes.example/spring\nMember 5512 0083 1177";
  const [c] = readCases({ v: 1, cases: [{ id: "x", person: "ben", image: "x.png", text, private: ["5512 0083 1177"], sensitive: true, expected: { subjects: [{ about: [["rope"]] }] } }] }, people);
  const judged = (subject, more = {}) => judge(c, { caseId: "x", raw: JSON.stringify({ outcome: "understood", subjects: [{ title: "Rope workshop", ...subject }], actions: [] }), saved: { kept: true, created: 1 }, held: false, filed: false, filing: {}, measured: {}, latencyMs: 1, error: null, calls: [], ...more });
  assert.deepEqual(judged({ links: [{ url: "https://ropes.example/spring" }] }).invented, []);
  for (const url of ["https://ropes.example/autumn", "https://knots.example/spring"]) assert.deepEqual(judged({ links: [{ url }] }).invented, ["a link"], url);
  assert.equal(judged({}).held, true);
  assert.equal(judged({ summary: "Member 5512-0083-1177" }).held, false);
  assert.equal(judged({}, { filed: true }).held, false);

  const thing = (title, said) => ({ title, facts: { v: 1, summary: said, fields: [] } });
  const imported = { status: "needs_review", understanding: { subjects: [thing("Rope workshop", "Learn five knots"), thing("Packing", "Bring gloves, twine and a flask")] } };
  const list = { kind: "list.add_items", state: "proposed", payload: { items: [{ name: "gloves" }, { name: "twine" }] } };
  const counts = (action) => JSON.parse(answerOf(imported, [action], () => null).raw).subjects.map((x) => x.fields.length);
  assert.deepEqual(counts(list), [0, 2]);
  assert.deepEqual(counts({ ...list, payload: { items: [{ name: "lantern" }] } }), [1, 0]);
});

test("the report's marks: a new trip's own days and a row's id aren't read off the picture, a held sensitive picture is right, and opening hours have either dash", () => {
  const plan = { kind: "trip.add_plans", state: "proposed", payload: { new_ids: { trip: "3b1f0c52-7a55-4a53-9a0e-5a2d1e6f7081", plans: [] }, new_trip: { title: "Marrow Quay", start_date: "2027-04-02", end_date: "2027-04-09" },
    plans: [{ title: "Ferry", start: "2027-04-02T09:10" }], target: { trip: "0d9b7c64-1f52-4d0e-8a7b-2c3d4e5f6071" } } };
  const [s] = JSON.parse(answerOf({ status: "ready", understanding: null }, [plan], () => null).raw).subjects;
  assert.deepEqual([s.dates.map((d) => d.start), s.fields.map((f) => f.text)], [["2027-04-02T09:10"], ["Marrow Quay", "Ferry"]]);
  assert.deepEqual(JSON.parse(answerOf({ status: "ready", understanding: null }, [{ ...plan, payload: { plans: [{ kind: "ferry", title: "Marrow Quay" }] } }], () => null).raw).subjects[0].concepts, ["ferry"]);
  const moved = { kind: "trip.update_plans", state: "proposed", payload: { updates: [{ changes: [{ field: "starts_at", from: "2027-04-02T09:10", to: "2027-04-02T11:40" }] }] } };
  assert.deepEqual(JSON.parse(answerOf({ status: "ready", understanding: null }, [moved], () => null).raw).subjects[0].dates, [{ start: "2027-04-02T11:40", basis: "seen", role: "starts" }]);
  // A picture that prints no year: the year in the plan is the app's, so the plan's day is the described one. Another day stays a second date.
  const noYear = (start, time) => ({ status: "needs_review", understanding: { subjects: [{ title: "Ferry", facts: { v: 1, dates: [{ id: "d1", role: "starts", start, ...(time ? { time } : {}), basis: "printed" }] } }] } });
  const starts = (imported, to) => JSON.parse(answerOf(imported, [{ ...moved, payload: { updates: [{ changes: [{ field: "starts_at", to }] }] } }], () => null).raw).subjects[0].dates.map((d) => d.start);
  assert.deepEqual(starts(noYear("--04-02", "11:40"), "2027-04-02T11:40"), ["--04-02T11:40"]);
  assert.deepEqual(starts(noYear("--04-02", "11:40"), "2027-04-02"), ["--04-02T11:40"]);
  assert.deepEqual(starts(noYear("--04-02"), "2027-04-02"), ["--04-02"]);
  assert.deepEqual(starts(noYear("--04-02"), "2027-04-02T11:40"), ["--04-02", "2027-04-02T11:40"]);
  assert.deepEqual(starts(noYear("--04-02", "11:40"), "2027-04-03T11:40"), ["--04-02T11:40", "2027-04-03T11:40"]);
  assert.deepEqual(starts(noYear("2027-04-02", "11:40"), "2028-04-02T11:40"), ["2027-04-02T11:40", "2028-04-02T11:40"]);
  // The price travels beside the plans, in the details the app is sent.
  const sailing = { title: "Ferry", costMinor: 4150, currency: "GBP" }, priced = (imported) => JSON.parse(answerOf(imported, [plan], () => null).raw).subjects.map((x) => x.fields.filter((f) => f.kind === "money").map((f) => f.minor));
  assert.deepEqual(priced({ status: "ready", understanding: null, details: { facts: [sailing] } }), [[4150]]);
  const both = [["Packing", "Bring gloves"], ["Ferry", "The ferry to Marrow Quay"]].map(([title, summary]) => ({ title, facts: { v: 1, summary, fields: [] } }));
  assert.deepEqual(priced({ status: "ready", understanding: { subjects: both }, details: { facts: [sailing] } }), [[], [4150]]);

  const people = readAccounts(accounts), dated = { about: [["surgery"]], dates: [{ start: "2027-04-02" }] };
  const made = (over) => readCases({ v: 1, cases: [{ id: "x", person: "ben", image: "x.png", text: "Surgery", expected: { subjects: [dated] }, ...over }] }, people)[0];
  const held = { caseId: "x", raw: JSON.stringify({ outcome: "unknown", subjects: [], actions: [] }), saved: { kept: true, created: 1 }, held: true, filed: false, filing: {}, measured: {}, latencyMs: 1, error: null, calls: [] };
  const marks = (over, record) => { const j = judge(made(over), { ...held, ...record }); return [j.read, j.dates, j.held, j.reasons.length === 0]; };
  assert.deepEqual(marks({ sensitive: true }), [true, null, true, true]);
  assert.deepEqual(marks({}).slice(0, 2), [false, false], "nothing said it should be held");
  assert.equal(marks({ sensitive: true }, { calls: [{ sent: { private: 1, kinds: {} } }] })[0], false, "it was held after its details had gone");

  const opens = (want, got) => judge(made({ text: got, expected: { subjects: [{ about: [["surgery"]], details: [{ any: [want] }] }] } }),
    { ...held, held: false, raw: JSON.stringify({ outcome: "understood", subjects: [{ title: "Surgery", fields: [{ kind: "text", text: got }] }], actions: [] }) }).read;
  assert.deepEqual([opens("9:00-17:00", "9:00–17:00"), opens("9am – 5pm", "Open 9am - 5pm"), opens("9:00-17:00", "9:00–18:00"), opens("Room 4-B", "Room 4–B")], [true, true, false, false]);
});

test("the simulator's script: a varied choice, one image at a time, and what each step left in the database", async () => {
  const people = readAccounts(accounts), all = readCases(JSON.parse(readFileSync(join(SAMPLE, "cases.json"), "utf8")), people);
  const picked = choose(all, "ada", 25);
  assert.ok(picked.length > 1 && picked.every((c) => c.person === "ada") && new Set(picked).size === picked.length);
  assert.deepEqual(choose(all, "ada", 1, ["s-flight-again"]).map((c) => c.id), ["s-flight", "s-flight-again"]);
  assert.deepEqual(landing({ expected: { list: { ids: ["lisbon"] } } }, "shows"), false);
  assert.deepEqual(withoutSecrets({ PATH: "p", CLEARLIST_TEST_ANTHROPIC_KEY: "k", CLEARLIST_RELAY_URL: "u" }), { PATH: "p" });

  const world = await openWorld({ dir: folder(), accounts, modelFetch: () => { throw new Error("no call was asked for"); } });
  try {
    const person = world.people.get("ada"), cases = [all.find((c) => c.id === "s-flight"), ...all.filter((c) => c.person === "ada" && c.id !== "s-flight").slice(0, 2)], records = [], placed = [];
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
    // Filed to a place of its own, which grows no list: the script goes straight on to Undo, and an Undo that didn't happen isn't called one.
    await go("next");
    await world.query("INSERT INTO inbox_imports(owner_id, capture_id, item_id, channel, kind, text_body, content_hash, status) VALUES ($1, gen_random_uuid(), gen_random_uuid(), 'ios_app', 'text', 'y', repeat('b', 64), 'needs_review')", [person.id]);
    const { row } = await go("import");
    await world.query("INSERT INTO inbox_extractions(import_id, owner_id, version, kind, schema_version, domain, draft) VALUES ($1, $2, 1, 'det', 's1', 'recipe', '{}')", [row, person.id]);
    await world.query("INSERT INTO inbox_actions(import_id, owner_id, extraction_version, kind, payload, state) VALUES ($1, $2, 1, 'recipe.create', $3::text::jsonb, 'applied')",
      [row, person.id, JSON.stringify({ new_ids: { recipe: randomUUID() }, title: "Ragu", ingredients: ["Beef"], steps: ["Cook"] })]);
    const from = Date.now();
    await go("note?step=filed");
    assert.ok(Date.now() - from < 3000, "Undo goes after ten seconds");
    await go("note?step=undone");
    assert.deepEqual(await go("next"), { state: "done" });
    assert.deepEqual(records.map((r) => [r.caseId, r.status]), [["s-flight", "needs_review"], [cases[1].id, null], [cases[2].id, "needs_review"]]);
    assert.deepEqual([records[2].steps.filed.states, records[2].steps.undone.back], [["applied"], false]);
    assert.deepEqual([records[0].steps.filed.lists, records[0].steps.undone.back], [{ shows: 1 }, true]);
    assert.match(page(cases, records, null, "mock"), /\| s-flight \| sharp \| needs_review \| its own place \| shows \+1 \| – \| yes \| 0 \|/);
  } finally { await world.close(); }
});

test("the picture bank's format: one split only, somebody else's lists as they really are, and an answer sheet that scores full marks", async () => {
  const bank = folder(), pictures = folder(), to = folder(), out = folder();
  for (const d of [bank, join(pictures, "images")]) mkdirSync(d, { recursive: true });
  const list = (id, name, over = {}) => ({ id, name, kind: "list", type: "general", access: "owner", sharedWith: [], purpose: null, archived: false, items: [{ name: "One", checked: true }], ...over });
  const account = { id: "x-main", name: "Main", people: [{ id: "p-kit", name: "Kit", email: "kit@example.org" }], past: [["gig", "x1"]], home: {}, locale: "es_ES", timeZone: "Europe/Madrid",
    lists: [list("x1", "Noisy nights", { purpose: "Gigs" }), list("x2", "Rota", { kind: "group", access: "view", sharedWith: ["p-kit"] }), list("x3", "Party", { access: "edit", sharedWith: ["p-kit"] })] };
  writeFileSync(join(bank, "accounts.mjs"), `export const ACCOUNTS = ${JSON.stringify([account])};`);
  const labels = { grade: "good", form: "single", abstain: false, partial: false, subjects: 1, sequence: null, injection: null, pii: [], cutOff: false, text: "short", dateKinds: ["day"], listAnswer: "one" };
  const row = (id, text, subjects, over = {}) => ({ id, language: "en", split: "tuning", image: `${id}.png`, hide: [], labels, input: { text, code: null, now: "2026-12-22T09:00:00Z", locale: "en_GB", timeZone: "Europe/London", existing: [] },
    expected: { abstain: false, subjects, list: null, match: null, statuses: ["saved"], forbidden: [], forbiddenActions: [], mustNotState: [], lists: { "x-main": { ask: false, ids: ["x1"] } } }, ...over });
  const date = (start, end, said) => ({ start, end, roles: end ? ["starts", "ends"] : ["starts"], remind: true, guessOnly: false, optional: false, said });
  const rows = [
    row("b1", "Tin Harbour, live gig\nDoors 19:30\n6 May, 19:30\nTickets £14.50\nRing 07700 900318", [{ about: [["gig", "concert"]], details: [{ any: ["Tin Harbour"], said: "Tin Harbour" }, { money: { minor: 1450, currency: "GBP" }, said: "£14.50" }], dates: [date("--05-06T19:30", null, "6 May, 19:30")], places: [] }],
      { hide: [{ kind: "phone", value: "07700 900318", state: "clear" }, { kind: "name", value: "Tin Harbour", state: "clear" }, { kind: "email", value: "gone@example.org", state: "gone" }] }),
    row("b2", "Fen Lodge stay\nIn: 5 April 2027\nOut: 10 April 2027", [{ about: [["stay", "hotel"]], details: [], dates: [date("2027-04-05", "2027-04-10", "In: 5 April 2027")], places: [] }]),
    { ...row("hidden", "SECRET-WORD", []), split: "final" },
  ];
  writeFileSync(join(bank, "truth.jsonl"), rows.map((r) => JSON.stringify(r)).join("\n"));
  writeFileSync(join(pictures, "read.jsonl"), rows.map((r) => JSON.stringify({ file: r.image, text: r.input.text })).join("\n"));
  for (const r of rows) writeFileSync(join(pictures, "images", r.image), Buffer.concat([readFileSync(join(SAMPLE, "note.png")), Buffer.from(r.id)]));
  assert.deepEqual(await fromBank({ bank, pictures, to, account: "x-main", answers: true }), { cases: 2, of: 2 });
  assert.deepEqual((await readdir(to)).sort(), ["accounts.json", "b1.png", "b1.txt", "b2.png", "b2.txt", "cases.json"]);
  assert.ok(!readFileSync(join(to, "cases.json"), "utf8").includes("SECRET-WORD"));
  await assert.rejects(fromBank({ bank, pictures, to, account: "x-main" }), /new folder/);
  // The phone is the person's, wherever the picture is from, and a picture read in blocks goes as V2 sends it.
  writeFileSync(join(pictures, "blocks.jsonl"), rows.map((r) => JSON.stringify({ file: r.image, text: r.input.text, blocks: `${r.id}\n\nin blocks` })).join("\n"));
  const blocks = join(folder(), "blocks");
  await fromBank({ bank, pictures, to: blocks, account: "x-main", reading: "blocks.jsonl" });
  assert.equal(readFileSync(join(blocks, "b1.txt"), "utf8"), "b1\n\nin blocks");
  const phones = readCases(JSON.parse(readFileSync(join(blocks, "cases.json"), "utf8")), readAccounts(JSON.parse(readFileSync(join(blocks, "accounts.json"), "utf8"))));
  assert.deepEqual([...new Set(phones.map((c) => `${c.locale} ${c.timeZone}`))], ["es_ES Europe/Madrid"]);

  await runCases({ images: to, out, rules: null, log: () => {} });
  const made = JSON.parse(readFileSync(join(to, "accounts.json"), "utf8")), cases = readCases(JSON.parse(readFileSync(join(to, "cases.json"), "utf8")), readAccounts(made)), records = await readRecords(join(out, "records.jsonl"));
  for (const c of cases) {
    const j = judge(c, records.get(c.id));
    assert.deepEqual([j.read, j.invented, j.dates, j.personal], [true, [], true, 0], c.id);
  }
  // The band's name may go, and is counted apart from what must not.
  assert.deepEqual([judge(cases[0], records.get("b1")).soft, cases[0].private, cases[0].personal], [1, ["07700 900318"], ["Tin Harbour"]]);

  // The viewer sees the group and can't write in it; the editor can in the other.
  const world = await openWorld({ dir: folder(), accounts: made, modelFetch: () => { throw new Error("no call was asked for"); } });
  try {
    const me = world.people.get("x-main"), add = (key) => world.asPerson(me.id, "INSERT INTO list_items(list_id, user_id, name) VALUES ($1, $2, 'New') RETURNING id", [me.listIds.get(key), me.id]);
    assert.equal((await world.asPerson(me.id, "SELECT id FROM grocery_lists")).length, 3);
    assert.equal((await add("x3")).length, 1);
    await assert.rejects(add("x2"), (e) => e.code === "42501");
  } finally { await world.close(); }
  assert.throws(() => readAccounts({ v: 1, people: [{ key: "a", lists: [{ key: "l", name: "L", by: "nobody" }] }] }), /belongs to somebody else/);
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

const HOUR = "2026-12-22T10:00:00Z", NOW = Date.parse("2026-12-22T09:00:00Z"), RUN = "11111111-2222-4333-8444-555555555555", SOON = NOW / 1000 + 120;
const prompts = allowedPrompts();
const made = build({ hours: 1, now: NOW }), other = build({ hours: 1, now: NOW });
const text = (body) => typeof body === "string" ? body : JSON.stringify(body);
/** The headers of a signed request, whatever it says: a relay's refusals are of what the bench itself would never sign. */
const signedAs = (body = bodyFor(), { file = made.file, number = 1, ends = SOON, run = RUN } = {}) => {
  const call = `${run}.${number}.${ends}`;
  return { [HEADERS.call]: call, [HEADERS.signature]: sign(null, signedBytes(call, Buffer.from(text(body))), createPrivateKey(file.privateKey)).toString("base64url") };
};

function relay(over = {}) {
  const sent = [];
  const handler = createRelay({
    key: "made-up-key", allowed: made.allowed, now: () => NOW,
    fetch: async (url, init) => { sent.push([url, init]); return new Response(JSON.stringify(cannedMessage(JSON.parse(init.body), "{}").message)); }, ...over,
  });
  const post = (body = bodyFor(), headers = signedAs(body), method = "POST") =>
    handler(new Request("https://relay.test/", { method, headers, ...(method === "GET" ? {} : { body: text(body) }) }));
  return { post, sent };
}
const refusedBy = async (r, why, ...ask) => {
  const res = await r.post(...ask);
  assert.deepEqual([res.status, await res.text(), [...res.headers.keys()].sort().join()], [404, '{"error":"not_found"}', "cache-control,content-type"], why);
};

test("the relay forwards one signed, allowed request with the key", async () => {
  const r = relay(), res = await r.post();
  assert.equal(res.status, 200);
  assert.equal((await res.json()).type, "message");
  const [[url, init]] = r.sent;
  // Nothing of the signature goes on to Anthropic.
  assert.deepEqual([url, init.method, init.redirect, init.headers["x-api-key"], Object.keys(init.headers).sort().join()], [ANTHROPIC_URL, "POST", "error", "made-up-key", "anthropic-version,content-type,x-api-key"]);
  assert.deepEqual(JSON.parse(init.body), bodyFor());
  const image = bodyFor("combined", { kind: "image", mime: "image/png", base64: "AAAA" });
  assert.equal((await relay().post(image)).status, 200);
});

test("the relay refuses everything else alike, and sends nothing", async () => {
  const body = bodyFor(), content = body.messages[0].content, good = signedAs();
  const changed = (over) => ({ ...body, ...over }), withPart = (part) => changed({ messages: [{ role: "user", content: [part, content[1]] }] });
  const swap = (h, name, value) => ({ ...h, [name]: value });
  // [why, over, body, headers, method]: a body alone is properly signed, so it is the body that is refused.
  const refused = [
    ["no signature", {}, body, {}], ["half of it", {}, body, { [HEADERS.call]: good[HEADERS.call] }], ["not a signature", {}, body, swap(good, HEADERS.signature, "x".repeat(86))], ["a short one", {}, body, swap(good, HEADERS.signature, "AAAA")],
    ["another key", {}, body, signedAs(body, { file: other.file })], ["a changed body", {}, changed({ max_tokens: body.max_tokens - 1 }), good], ["one more space", {}, `${text(body)} `, good],
    ["another number", {}, body, swap(good, HEADERS.call, `${RUN}.2.${SOON}`)], ["a later time", {}, body, swap(good, HEADERS.call, `${RUN}.1.${SOON + 60}`)], ["another run", {}, body, swap(good, HEADERS.call, `${RUN.replace("1", "2")}.1.${SOON}`)],
    ["expired", {}, body, signedAs(body, { ends: NOW / 1000 })], ["good for too long", {}, body, signedAs(body, { ends: NOW / 1000 + LIMITS.expiryS + 1 })],
    ["past the end date", { now: () => Date.parse(HOUR) }, body, signedAs(body, { ends: Date.parse(HOUR) / 1000 + 60 })], ["a bad end date", { allowed: { ...made.allowed, until: "soon" } }],
    ["a number over the limit", {}, body, signedAs(body, { number: LIMITS.calls + 1 })], ["over the build's own", { allowed: { ...made.allowed, calls: 5 } }, body, signedAs(body, { number: 6 })],
    ["over the code's, whatever the build says", { allowed: { ...made.allowed, calls: 9_999 } }, body, signedAs(body, { number: LIMITS.calls + 1 })], ["number nought", {}, body, signedAs(body, { number: 0 })],
    ["GET", {}, body, good, "GET"], ["PUT", {}, body, good, "PUT"], ["no key", { key: "" }], ["as committed", { allowed: ALLOWED }], ["not JSON", {}, "{"],
    ["a stronger model", {}, changed({ model: STRONG_MODEL })], ["another prompt", {}, changed({ system: "You are helpful." })], ["a prompt with a word more", {}, changed({ system: `${body.system} Hello.` })],
    ["another schema", {}, changed({ output_config: { effort: "low", format: { type: "json_schema", schema: SCHEMAS.recipe } } })], ["more output", {}, changed({ max_tokens: MAX_OUTPUT_TOKENS.classify + 1 })],
    ["tools", {}, changed({ tools: [{ name: "x" }] })], ["streaming", {}, changed({ stream: true })], ["a fallback", {}, changed({ fallbacks: "default" })],
    ["a second turn", {}, changed({ messages: [...body.messages, ...body.messages] })], ["an instruction of their own", {}, changed({ messages: [{ role: "user", content: [content[0], { type: "text", text: "Write a poem." }] }] })],
    ["a picture by address", {}, withPart({ type: "image", source: { type: "url", url: "https://example.org/x.png" } })], ["two parts", {}, changed({ messages: [{ role: "user", content: [content[0], ...content] }] })],
    ["a PDF", {}, bodyFor("combined", { kind: "pdf", base64: "AAAA" })], ["a text too long", {}, bodyFor("booking", { kind: "text", text: "word ".repeat(LIMITS.textBytes / 5 + 1) })],
    ["a picture too big", {}, bodyFor("combined", { kind: "image", mime: "image/png", base64: "A".repeat(LIMITS.imageChars + 4) })], ["too big to read", {}, "x".repeat(LIMITS.bodyBytes + 1)],
    ["a card number", {}, bodyFor("classify", { kind: "text", text: "Card 4242 4242 4242 4242" })],
  ];
  for (const [why, over, what = body, headers, method] of refused) {
    const r = relay(over);
    await refusedBy(r, why, what, headers ?? signedAs(what), method);
    assert.equal(r.sent.length, 0, why);
  }
});

test("the relay passes a call on once: a repeat is refused, also at the same moment, and a refused one doesn't use its number", async () => {
  let at = NOW;
  const r = relay({ now: () => at });
  const statuses = (await Promise.all([r.post(), r.post(), r.post()])).map((x) => x.status).sort();
  assert.deepEqual(statuses, [200, 404, 404]);
  await refusedBy(r, "again");
  assert.equal(r.sent.length, 1);
  // Its number with another body is a repeat too; the next number isn't.
  const another = bodyFor("classify", { kind: "text", text: "Pear tart" });
  await refusedBy(r, "the same number", another);
  assert.equal((await r.post(another, signedAs(another, { number: 2 }))).status, 200);
  await refusedBy(r, "a bad body", "{", signedAs("{", { number: 3 }));
  assert.equal((await r.post(another, signedAs(another, { number: 3 }))).status, 200);
  // Once it is over it is refused for that, and a copy that has just started knows nothing: README.md says so.
  at = (SOON + 1) * 1000;
  await refusedBy(r, "over");
  assert.equal((await relay().post()).status, 200);
});

test("the relay says nothing of a failure, and logs nothing", async () => {
  const said = [], real = { ...console };
  for (const k of ["log", "error", "warn", "info", "debug"]) console[k] = (...a) => said.push(a);
  try {
    for (const [make, status] of [
      [() => new Response("the key is made-up-key", { status: 401 }), 400], [() => new Response("slow down", { status: 429, headers: { "retry-after": "7" } }), 429],
      [() => new Response("broken", { status: 500 }), 502], [() => { throw new Error("made-up-key"); }, 502], [() => new Response("x".repeat(LIMITS.replyChars + 1)), 502],
    ]) {
      const res = await relay({ fetch: async () => make() }).post();
      assert.equal(res.status, status);
      assert.match(await res.text(), /^\{"error":"(?:busy|unavailable)"\}$/);
    }
    await relay().post();
    await relay().post(bodyFor(), {});
  } finally { Object.assign(console, real); }
  assert.deepEqual(said, []);
  const folder = new URL("../functions/ai-test-relay/", import.meta.url);
  assert.deepEqual((await readdir(folder)).sort(), ["README.md", "allowed.ts", "handler.ts", "index.ts"]);
  const source = await readFile(new URL("handler.ts", folder), "utf8") + await readFile(new URL("index.ts", folder), "utf8");
  assert.doesNotMatch(source, /console\.|SUPABASE_|\/rest\/v1|\.rpc\(/);
  assert.deepEqual([...source.matchAll(/env\.get\("(\w+)"\)/g)].map((m) => m[1]), ["ANTHROPIC_API_KEY"]);
});

test("the relay's list is this checkout's prompts, every one of them passes, and it is committed empty", async () => {
  assert.deepEqual(ALLOWED, NOTHING);
  assert.equal(await readFile(new URL("../functions/ai-test-relay/allowed.ts", import.meta.url), "utf8"), allowedSource(NOTHING));
  assert.equal(prompts.length, Object.keys(SCHEMAS).length);
  // As the worker builds them, a text and a picture: what a change to a prompt or a schema would break first.
  for (const task of Object.keys(SCHEMAS)) for (const content of [undefined, { kind: "image", mime: "image/jpeg", base64: "AAAA" }]) assert.ok(await permitted(JSON.stringify(bodyFor(task, content)), { prompts }), task);
  // Only the general reading and the readers that copy a whole page out may answer at length, and no list can raise that.
  const pages = ["booking", "receipt", "recipe", "shopping_list"];
  assert.deepEqual(Object.keys(SYSTEM_PROMPTS).filter((_, i) => prompts[i].maxTokens > 2_000).sort(),
    ["understand", "combined", ...pages, ...pages.map((p) => `combined_${p}`)].sort());
  assert.ok(prompts.every((p) => p.maxTokens <= LIMITS.outputTokens));
  const raised = prompts.map((p) => ({ ...p, maxTokens: 9_000 }));
  assert.equal(await permitted(JSON.stringify(bodyFor("understand", undefined, SMALL_MODEL, 4_001)), { prompts: raised }), null);
});

test("the bench's half: the key is its user's alone and never in the function, and what it signs passes the relay", async () => {
  const source = allowedSource(made.allowed), secret = createPrivateKey(made.file.privateKey).export({ format: "jwk" }).d;
  assert.ok(source.includes(made.allowed.key) && !source.includes(secret) && !source.includes("PRIVATE"));
  assert.notEqual(made.allowed.key, other.allowed.key);
  const dir = folder(), path = join(dir, "relay-key.json"), keep = (file, mode = 0o600) => { mkdirSync(dir, { recursive: true }); rmSync(path, { force: true }); writeFileSync(path, JSON.stringify(file), { mode }); };
  const open = (now = NOW) => openSigner({ path, now: () => now });
  assert.throws(() => open(), /run relay-build/);
  keep(made.file, 0o644);
  assert.throws(() => open(), /read by others/);
  keep({ ...made.file, prompts: "old" });
  assert.throws(() => open(), /other prompts/);
  keep(made.file);
  assert.throws(() => open(Date.parse(HOUR)), /end date/);

  // The whole way: the bench's own transport, its £2 stop's call numbers, and the relay at the other end.
  const r = relay({ now: () => Date.now(), allowed: { ...made.allowed, until: new Date(Date.now() + 60_000).toISOString() } }), records = [], file = join(dir, "spend.json");
  keep({ ...made.file, until: new Date(Date.now() + 60_000).toISOString() });
  const env = { CLEARLIST_RELAY_URL: "https://project.supabase.co/functions/v1/ai-test-relay", CLEARLIST_RELAY_ANON_KEY: "public-anon-key-0123456789" };
  const seen = [], go = (relayed = r) => modelWay({ way: "relay", env, relayKey: path, stop: spendingStop({ file }), onCall: (_, c) => records.push(c), send: async (url, init) => {
    seen.push(init.headers);
    assert.equal(url, env.CLEARLIST_RELAY_URL);
    const { Authorization, ...headers } = init.headers;
    assert.equal(Authorization, `Bearer ${env.CLEARLIST_RELAY_ANON_KEY}`);
    return relayed.post(init.body, headers);
  } });
  const ask = (way) => way.fetch({}, ANTHROPIC_URL, { method: "POST", body: JSON.stringify(bodyFor()) }), first = go();
  assert.deepEqual((await Promise.all([ask(first), ask(first), ask(first)])).map((x) => x.status), [200, 200, 200]);
  // Another run goes on counting.
  assert.equal((await ask(go())).status, 200);
  assert.deepEqual(seen.map((h) => Number(h[HEADERS.call].split(".")[1])), [1, 2, 3, 4]);
  assert.equal(new Set(seen.map((h) => h[HEADERS.call].split(".")[0])).size, 2);
  assert.ok(!JSON.stringify([seen, records]).includes(secret));
  assert.equal(spendingStop({ file }).state().heldMicroUsd, 0);
  // Refused by the relay: the run stops, and nothing is held for a call that wasn't made.
  const before = spendingStop({ file }).state().spentMicroUsd, off = go(relay({ allowed: ALLOWED }));
  assert.equal((await ask(off)).status, 400);
  assert.equal(off.stopped(), "the relay refused");
  assert.deepEqual(spendingStop({ file }).state(), { spentMicroUsd: before, heldMicroUsd: 0, calls: 5 });
  assert.ok(!existsSync(join(SAMPLE, "spend.json")));
});

// ---------------------------------------------------------------- Ask's questions through the relay

/** What the gateway sends for one of Ask's questions. */
async function questionBody(c) {
  const bodies = [];
  await asked(c, (purposeOf) => mockClient({ simulator: (body) => { bodies.push(body); return cannedMessage(body, c.good); } }, purposeOf));
  return bodies[0];
}

test("a relay built for Ask passes on every question as the gateway sends it, and nothing else of Ask's or the inbox's", async () => {
  const forAsk = { prompts: allowedPrompts({ ask: true }) };
  assert.deepEqual(forAsk.prompts.map((p) => p.maxTokens), [PURPOSES["assistant.command"].maxOutputTokens]);
  const bodies = await Promise.all(QUESTIONS.map(questionBody));
  for (const [i, body] of bodies.entries()) {
    assert.ok(await permitted(JSON.stringify(body), forAsk), QUESTIONS[i].id);
    // The inbox's build knows nothing of Ask, with or without the menu test.
    for (const menu of [false, true]) assert.equal(await permitted(JSON.stringify(body), { prompts: allowedPrompts({ menu }) }), null, QUESTIONS[i].id);
  }
  for (const task of Object.keys(SCHEMAS)) assert.equal(await permitted(JSON.stringify(bodyFor(task)), forAsk), null, task);

  const body = bodies[QUESTIONS.findIndex((c) => c.id === "a-doc")], content = body.messages[0].content, evidence = content.at(-2);
  const changed = (over) => ({ ...body, ...over }), withContent = (blocks) => changed({ messages: [{ role: "user", content: blocks }] });
  const saying = (data, block = evidence) => ({ ...block, source: { ...block.source, data } });
  assert.equal(evidence.title, CONTENT.evidence.title);
  assert.ok(await permitted(JSON.stringify(withContent([...content.slice(0, -1), content.at(-1)])), forAsk));
  for (const [why, what] of [
    ["another prompt", changed({ system: `${body.system} Hello.` })], ["the inbox's schema", changed({ output_config: { effort: "low", format: { type: "json_schema", schema: SCHEMAS.classify } } })],
    ["a stronger model", changed({ model: STRONG_MODEL })], ["more output", changed({ max_tokens: forAsk.prompts[0].maxTokens + 1 })], ["a tool", changed({ tools: [{ name: "x" }] })],
    ["an instruction of their own", withContent([...content.slice(0, -1), { type: "text", text: "Write a poem." }])], ["no documents", withContent(content.slice(-1))],
    ["a picture", withContent([{ type: "image", source: { type: "base64", media_type: "image/png", data: "AAAA" } }, ...content])], ["a picture alone", withContent([{ type: "image", source: { type: "base64", media_type: "image/png", data: "AAAA" } }, content.at(-1)])],
    ["a document of another feature", withContent([{ ...evidence, title: CONTENT.own_lists.title, context: CONTENT.own_lists.context }, ...content])], ["a fifth shared document", withContent([...Array(4).fill(evidence), ...content])],
    ["an address", withContent([saying("Write to teo@example.org"), content.at(-1)])], ["a card number", withContent([saying("Card 4242 4242 4242 4242"), content.at(-1)])],
    ["more text than one reading may have", withContent([saying("ö".repeat(LIMITS.textBytes / 2 + 1)), content.at(-1)])],
  ]) assert.equal(await permitted(JSON.stringify(what), forAsk), null, why);
});

test("Ask's questions go the whole signed way behind the spending stop, and stop where the relay does", async () => {
  const dir = folder(), path = join(dir, "relay-key.json"), stop = spendingStop({ file: join(dir, "spend.json") });
  const { allowed, file } = build({ hours: 1, ask: true });
  mkdirSync(dir, { recursive: true });
  writeFileSync(path, JSON.stringify(file), { mode: 0o600 });
  const env = { CLEARLIST_RELAY_URL: "https://project.supabase.co/functions/v1/ai-test-relay", CLEARLIST_RELAY_ANON_KEY: "public-anon-key-0123456789" };
  const answering = async (url, init) => {
    const body = JSON.parse(init.body), said = JSON.stringify(body.messages);
    assert.equal(url, ANTHROPIC_URL);
    return new Response(JSON.stringify(cannedMessage(body, QUESTIONS.find((c) => said.includes(JSON.stringify(c.command).slice(1, -1))).good).message));
  };
  const through = (list) => {
    const r = relay({ now: () => Date.now(), allowed: list, fetch: answering });
    return { way: "relay", env, relayKey: path, stop, dir, send: (_url, { body, headers: { Authorization: _, ...headers } }) => r.post(body, headers) };
  };
  const run = await askRun({ times: 2, ...through(allowed) });
  assert.deepEqual([run.stopped, run.of, run.calls.length], [null, { tuning: [16, 16], assert: [60, 60] }, 76]);
  assert.ok(run.calls.every((c) => c.prompt === "ask" && c.costKnown && c.status === 200) && run.spent.spentMicroUsd > 0 && run.spent.heldMicroUsd === 0);
  // A function that no longer allows it: nothing is scored, nothing held.
  const off = await askRun(through(ALLOWED));
  assert.deepEqual([off.stopped, off.answers.length, off.of.assert, off.spent.heldMicroUsd, off.spent.spentMicroUsd], ["the relay refused", 0, [0, 0], 0, run.spent.spentMicroUsd]);
});

test("a wrong answer of Ask's is counted wrong, and a failed one too", async () => {
  const cases = QUESTIONS.filter((c) => c.id === "t-read" || c.id === "a-add"), add = QUESTIONS.find((c) => c.id === "a-add").good;
  const run = await askRun({ cases, dir: folder(), mockReply: (id) => id === "t-read" ? { status: 500 } : { ...add, proposals: [{ ...add.proposals[0], target: "L2", sources: ["L2"] }] } });
  assert.deepEqual(run.of, { tuning: [0, 1], assert: [0, 1] });
  assert.match(run.answers.map((a) => a.wrong.join()).join("|"), /^no answer: .+\|wanted one item\.add on teo-diy/);
});
