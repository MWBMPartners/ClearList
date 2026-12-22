import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { merchantKey } from "../functions/_shared/inbox/rules.ts";
import { catalog, DESTINATIONS_FLAG, pending, queueFixture, REVIEWED_CLIENT_RPCS, REVIEWED_GATE, REVIEWED_INTERNAL, REVIEWED_TABLES, REVIEWED_VERSION, UNIVERSAL_VERSION, UNIVERSAL_WIDENED, tripAiFixture } from "./inbox-fixture.mjs";
import { hotelLd, propose, rpc, transcript } from "./inbox-v1-wire.mjs";
import { other, owner, pageWith, textOf, workerFixture } from "./inbox-worker-harness.mjs";
import { patch } from "./schema-fixture.mjs";

// Closing a reviewed change, the printed words behind a suggestion and learned filing on its own switch
// (20261231100000_inbox_reviewed; android/docs/API_CONTRACT.md §15.1, §15.7 and §15.8), over the real worker's proposals.
// Card and account numbers below are published test numbers.

async function withWorld(fn, options = {}, on = true) {
  const w = await workerFixture(options);
  try {
    if (on) await w.enable(DESTINATIONS_FLAG);
    const app = (uid = owner) => {
      const call = rpc(w, uid);
      return { call, review: (a, version = a.version) => call("inbox_mark_reviewed", { p_action: a.id, p_version: version }),
        state: async () => (await call("inbox_state_v2", {})).data, v1: async () => (await call("inbox_state", {})).data };
    };
    await fn({ w, app });
  } finally { await w.db.close(); }
}
const count = async (w, sql, params = []) => (await w.db.query(`SELECT count(*)::int AS n FROM ${sql}`, params)).rows[0].n;
const row = async (w, a) => (await w.db.query("SELECT * FROM inbox_actions WHERE id = $1", [a.id])).rows[0];
let page = 0;
/** The first action of a page holding [jsonLd]. */
async function capture(w, jsonLd, uid = owner) {
  const url = `https://stays.example/reviewed/${++page}`;
  w.pages.set(url, pageWith([jsonLd]));
  const { import_id } = await w.submitUrl(uid, url);
  await w.run();
  return (await w.actions(import_id))[0];
}
/** A hotel [uid] filed, then a message that moves its check-in: the update that waits. */
async function change(w, call, hour = 17) {
  const first = await capture(w, hotelLd), device = randomUUID();
  await call("inbox_decide", { p_action: first.id, p_decision: "confirm", p_version: 1 });
  await call("inbox_claim_apply", { p_action: first.id, p_device: device });
  assert.ok((await call("inbox_ack_applied", { p_action: first.id, p_device: device, p_applied: null })).ok);
  const update = await capture(w, { ...hotelLd, checkinTime: `2027-01-12T${hour}:00:00+00:00` });
  assert.deepEqual([update.kind, update.state], ["trip.update_plans", "proposed"]);
  return { first, update };
}

// ---------------------------------------------------------------- the migration

test("the migration adds one closed table and its functions, and drops nothing", async () => {
  const before = await tripAiFixture({ skip: [REVIEWED_VERSION, UNIVERSAL_VERSION] });
  const after = await tripAiFixture();
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    assert.deepEqual([...b].filter((k) => !a.has(k) && !UNIVERSAL_WIDENED.test(k)), []);
    assert.doesNotMatch(patch(REVIEWED_VERSION), /\bDROP\b|\bTRUNCATE\b|CREATE OR REPLACE/);
    const { db } = after;
    for (const [fns, expected] of [[REVIEWED_CLIENT_RPCS, [false, true, false]], [REVIEWED_GATE, [false, false, true]], [REVIEWED_INTERNAL, [false, false, false]]]) {
      for (const fn of fns) {
        assert.deepEqual((await db.query(`SELECT ARRAY[has_function_privilege('anon', $1, 'EXECUTE'), has_function_privilege('authenticated', $1, 'EXECUTE'),
          has_function_privilege('service_role', $1, 'EXECUTE')] AS r, (SELECT proconfig FROM pg_proc WHERE oid = $1::regprocedure) AS config`, [`public.${fn}`])).rows[0],
        { r: expected, config: ['search_path=""'] }, fn);
      }
    }
    for (const table of REVIEWED_TABLES) {
      assert.deepEqual((await db.query(`SELECT relrowsecurity AS rls, (SELECT count(*)::int FROM pg_policies WHERE tablename = $1 AND permissive = 'RESTRICTIVE') AS n,
        has_table_privilege('authenticated', $2, 'SELECT, INSERT, UPDATE, DELETE') OR has_table_privilege('anon', $2, 'SELECT, INSERT, UPDATE, DELETE') AS client
        FROM pg_class WHERE oid = $2::regclass`, [table, `public.${table}`])).rows[0], { rls: true, n: 1, client: false }, table);
    }
  } finally { await before.db.close(); await after.db.close(); }
});

test("a released app's answers are the same without the migration, with it, and with learned filing off", async () => {
  const seen = [];
  for (const [base, off] of [[true, false], [false, false], [false, true]]) {
    const w = base ? await (async () => {
      const f = await queueFixture({ skip: [REVIEWED_VERSION, UNIVERSAL_VERSION] });
      await f.open();
      return workerFixture({ base: f });
    })() : await workerFixture();
    try {
      if (off) await rpc(w, owner)("inbox_set_learned_filing", { p_on: false });
      seen.push(await transcript(w));
    } finally { await w.db.close(); }
  }
  assert.deepEqual(seen[1], seen[0]);
  assert.deepEqual(seen[2], seen[0]);
});

// ---------------------------------------------------------------- reviewed

test("a reviewed change closes once, leaves no evidence, and a released app reads it as closed", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { first, update } = await change(w, me.call);
  // Filing the booking taught the rules something, so evidence is being kept here.
  const evidence = () => count(w, "inbox_rule_evidence WHERE owner_id = $1", [owner]);
  const learnt = await evidence(), said = (await me.state()).imports.find((i) => i.id === first.import_id).booking;
  assert.equal((await me.state()).actions.find((a) => a.id === update.id).reviewed, false);

  // Refused, and nothing moves: another account, no version, an old version, one already filed, and a kind that isn't a booking.
  const { link } = await propose(w, ["link"]);
  assert.deepEqual([(await app(other).review(update)).hint, (await me.review(update, null)).hint], ["not_found", "invalid_request"]);
  const stale = await me.review(update, 7);
  assert.deepEqual([stale.code, stale.hint, JSON.parse(stale.detail)], ["P0001", "stale_version", { version: 1, state: "proposed" }]);
  assert.deepEqual([(await me.review(await row(w, first))).hint, (await me.review(link)).hint], ["invalid_state", "invalid_request"]);
  assert.equal((await rpc(w, null)("inbox_mark_reviewed", { p_action: update.id, p_version: 1 })).code, "42501");
  assert.deepEqual([(await row(w, update)).state, await count(w, "inbox_events WHERE event = 'action.reviewed'")], ["proposed", 0]);

  const answer = await me.review(update);
  assert.equal(answer.ok, true, answer.message);
  assert.deepEqual([answer.data.action.state, answer.data.action.version, answer.data.action.reviewed, answer.data.import.status], ["dismissed", 2, true, "dismissed"]);
  // A double tap, or an answer that was lost: the same again.
  assert.deepEqual((await me.review(update)).data, answer.data);
  assert.equal((await me.review(update, 2)).hint, "invalid_state");
  assert.deepEqual((await w.events(update.import_id)).filter((e) => e.event.startsWith("action.") && e.actor === "user"),
    [{ actor: "user", event: "action.reviewed", detail: { action_id: update.id, version: 2 } }]);
  assert.ok(learnt > 0);
  assert.equal(await evidence(), learnt, "no evidence");

  // What a released app sees: states it knows, nothing to file, no new key; the booking still says what was last filed.
  const v1 = await me.v1();
  const old = v1.actions.find((a) => a.id === update.id);
  assert.deepEqual([old.state, "reviewed" in old, v1.imports.find((i) => i.id === update.import_id).status], ["dismissed", false, "dismissed"]);
  assert.deepEqual((await me.state()).imports.find((i) => i.id === first.import_id).booking, said);
  for (const [fn, args] of [["inbox_claim_apply", { p_action: update.id, p_device: randomUUID() }], ["inbox_undo", { p_action: update.id, p_version: 2 }]]) {
    assert.equal((await me.call(fn, args)).hint, "invalid_state", fn);
  }
}));

test("dismissing a change still dismisses it: not reviewed, and reviewing it afterwards is refused", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { update } = await change(w, me.call);
  await me.call("inbox_decide", { p_action: update.id, p_decision: "dismiss", p_version: 1 });
  assert.equal((await me.state()).actions.find((a) => a.id === update.id).reviewed, false);
  assert.equal((await me.review(update)).hint, "stale_version");
  assert.equal((await me.review(update, 2)).hint, "invalid_state");
}));

test("a confirmation read as new teaches 'dismiss' when dismissed, and nothing when reviewed", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { flight, concert } = await propose(w, ["flight", "concert"]);
  const outcomes = async (a) => (await w.db.query("SELECT DISTINCT outcome FROM inbox_rule_evidence WHERE action_id = $1", [a.id])).rows.map((r) => r.outcome);
  await me.call("inbox_decide", { p_action: flight.id, p_decision: "dismiss", p_version: 1 });
  assert.deepEqual(await outcomes(flight), ["dismiss"]);
  const closed = (await me.review(concert)).data;
  assert.deepEqual([closed.action.state, closed.action.reviewed, await outcomes(concert)], ["dismissed", true, []]);
}));

test("reviewing works with the flag off, so an app never has to dismiss instead", () => withWorld(async ({ w, app }) => {
  const { update } = await change(w, app().call);
  assert.equal((await app().review(update)).data.action.reviewed, true);
}, {}, false));

test("the report counts a reviewed change as suggested, not as dismissed or corrected", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { update } = await change(w, me.call);
  const second = await capture(w, { ...hotelLd, checkinTime: "2027-01-12T18:00:00+00:00" });
  for (const a of [update, second]) {
    const [t] = await w.service(`INSERT INTO clearlist_ai_tasks(user_id, feature, unit_ref, tier, lane, state, period_month, ceiling_micro_usd, ended_at)
      VALUES ($1, 'inbox', $2, 'free', 'instant', 'settled', date_trunc('month', now())::date, 100000, now()) RETURNING id`, [owner, a.import_id]);
    await w.service(`INSERT INTO clearlist_ai_spend(user_id, task_id, feature, model, mode, state, max_cost_micro_usd, cost_micro_usd, ended_at)
      VALUES ($1, $2, 'inbox', 'claude-haiku-5-5', 'standard', 'done', 100, 10, now())`, [owner, t.id]);
  }
  await me.review(update);
  assert.equal((await me.call("inbox_decide", { p_action: second.id, p_decision: "dismiss", p_version: 1 })).ok, true);
  const r = (await w.service("SELECT suggested, accepted, corrected, dismissed FROM clearlist_ai_report(1) WHERE feature = 'inbox'"))[0];
  assert.deepEqual(r, { suggested: 2, accepted: 0, corrected: 1, dismissed: 1 });
}));

// ---------------------------------------------------------------- quotes

const quoteOf = async (w, text) => (await w.db.query("SELECT clearlist_inbox_quote($1) AS q", [text])).rows[0].q;

test("a quote is one short line, and never one that could hold a card or account number", () => withWorld(async ({ w }) => {
  for (const said of ["Saturday 14 March 2027, 19:30", "Doors 18:30, 2027-03-14 19:30 to 2027-03-15 01:00", "Ref HB20931", "Visa ending 4242", "£1,284.50", "Rua Nova 12, 1100-292 Lisboa", "Café № 5… ½ price"]) {
    assert.equal(await quoteOf(w, said), said);
  }
  assert.equal(await quoteOf(w, "Corn\u202e \u200bHall"), "Corn Hall", "characters nobody sees");
  assert.equal(await quoteOf(w, "  Your booking\n\thas   moved "), "Your booking has moved");
  const long = await quoteOf(w, `Your stay ${"moves ".repeat(40)}`);
  assert.ok([...long].length <= 80 && long.endsWith("…"), long);
  assert.equal([...(await quoteOf(w, "x".repeat(80)))].length, 80);
  for (const no of [null, "", " \n ", "2027-03-14T19:30:00+00:00", "2027-03-14 19:30 +00:00", "Paid with 4242 4242 4242 4242", "4242-4242-4242-4242 on 14/03/2027", "4242424242424242", "4242.4242.4242.4242",
    "４２４２ ４２４２ ４２４２ ４２４２", "4242\u200b4242\u200b4242\u200b4242", "٤٢٤٢ ٤٢٤٢ ٤٢٤٢ ٤٢٤٢", "3782 822463 10005", "GB29 NWBK 6016 1331 9268 19", "gb29nwbk60161331926819",
    "DE89 3704 0044 0532 0130 00", "Account number: 31926819", "Sort code 60-16-13", "Card no. 424242", `${"Your stay has moved. ".repeat(6)}4242 4242 4242 4242`]) {
    assert.equal(await quoteOf(w, no), null, String(no));
  }
}));

test("the owner gets up to three verified quotes for each waiting action, only in the newer state, and they go with the text", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { concert } = await propose(w, ["concert"]);
  const quotes = async () => (await me.state()).imports.find((i) => i.id === concert.import_id).details.quotes;
  const evidence = (e) => w.db.query("UPDATE inbox_extractions SET evidence = $2 WHERE import_id = $1", [concert.import_id, JSON.stringify(e)]);
  const real = await quotes();
  assert.ok(real.length >= 1 && real.length <= 3 && real.every((q) => q.action === concert.id && !/\d\d:\d\d$/.test(q.text)), JSON.stringify(real));

  const v = (quote, verified = true) => ({ quote, verified });
  await evidence({ "bookings[0].reference": v("Ref GX4401"), "bookings[0].title": v("The Lanterns"), "bookings[0].start.place": v("Corn Hall"), "bookings[0].start.date": v("Fri 5 March 2027"),
    "bookings[0].price.amount_minor": v("£42.00"), "bookings[1].title": v("Another night") });
  const [date, place, title] = [["date", "Fri 5 March 2027"], ["place", "Corn Hall"], ["title", "The Lanterns"]].map(([field, text]) => ({ action: concert.id, field, text }));
  assert.deepEqual(await quotes(), [date, place, title]);
  assert.doesNotMatch(JSON.stringify(await me.v1()), /Fri 5 March|quotes/, "not in a released app's state");
  assert.equal((await app(other).state()).imports.length, 0);
  // A photo's words weren't checked against any text, and a number that looks like a card's is left out: the next field takes its place.
  await evidence({ "bookings[0].start.date": v("Fri 5 March 2027", false), "bookings[0].start.place": v("Hall 4242 4242 4242 4242"), "bookings[0].title": v("The Lanterns"), "bookings[0].reference": v("Ref GX4401") });
  assert.deepEqual(await quotes(), [title, { action: concert.id, field: "reference", text: "Ref GX4401" }]);

  // Deleting the text (retention) takes them too.
  await w.db.query("UPDATE inbox_imports SET body_purged_at = now(), text_body = NULL WHERE id = $1", [concert.import_id]);
  assert.deepEqual(await quotes(), []);
}));

test("a decided action has no quotes; an update quotes its statement first", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { first, update } = await change(w, me.call);
  await w.db.query("UPDATE inbox_extractions SET evidence = $2 WHERE import_id = ANY($1)", [[first.import_id, update.import_id], JSON.stringify({
    statement: { quote: "Check-in is now from 17:00", verified: true }, "bookings[0].start.date": { quote: "12 January", verified: true },
    "references[0]": { quote: "HB20931", verified: true }, "bookings[0].reference": { quote: "No. HB20931", verified: true } })]);
  const quotes = async (a) => (await me.state()).imports.find((i) => i.id === a.import_id).details.quotes;
  assert.deepEqual(await quotes(first), []);
  assert.deepEqual((await quotes(update)).map((q) => [q.field, q.text]), [["statement", "Check-in is now from 17:00"], ["date", "12 January"], ["reference", "HB20931"]]);
  assert.deepEqual((await me.review(update)).data.import.details.quotes, []);
}));

// ---------------------------------------------------------------- learned filing

let n = 0;
/** A receipt from Greenleaf Market, worked with filing by itself allowed: its action and the import's status. [uid]'s earlier
 *  ones go first, or it would be a duplicate. */
async function receipt(w, uid = owner) {
  await w.db.query("DELETE FROM inbox_entities WHERE owner_id = $1", [uid]);
  await w.db.query("DELETE FROM inbox_imports WHERE owner_id = $1", [uid]);
  const e = await w.submitItem(uid, { kind: "text", text: `${textOf("receipt")}${" ".repeat(n++)}`, item_id: randomUUID() });
  await w.run({ thresholdMet: true });
  return { act: (await w.actions(e.import_id))[0], status: (await w.importRow(e.import_id)).status };
}
const rule = (w, origin, uid = owner) => w.db.query(`INSERT INTO inbox_rules (id, owner_id, origin, domain, signal, value_key, label, outcome, fields, min_evidence, counted_from, support, against, last_evidence_at, expires_at)
  VALUES ($1, $2, $3, 'receipt', 'merchant', $4, 'Greenleaf Market', 'file', '{}', 3, now() - interval '1 day', 5, 0, now(), now() + interval '90 days')`,
  [randomUUID(), uid, origin, merchantKey("GREENLEAF MARKET")]);
const AUTO = { autoFile: true };

test("learned filing off holds only what a learned rule decided, and says so; the default and turning it back on file as before", () => withWorld(async ({ w, app }) => {
  await w.enable("auto_file");
  const me = app(), set = (on) => me.call("inbox_set_learned_filing", { p_on: on });
  assert.deepEqual((await me.call("inbox_learned_filing")).data, { learned_filing: true });
  await rule(w, "learned");
  const before = await receipt(w);
  assert.deepEqual([before.status, before.act.policy, before.act.state, before.act.match.rule.source], ["ready", "auto", "approved", "learned"]);
  const rules = (await me.call("inbox_rules")).data;
  assert.equal(rules.rules[0].state, "active");

  assert.deepEqual((await set(false)).data, { learned_filing: false });
  assert.deepEqual((await set(false)).data, { learned_filing: false });
  assert.deepEqual((await me.call("inbox_learned_filing")).data, { learned_filing: false });
  assert.deepEqual((await app(other).call("inbox_learned_filing")).data, { learned_filing: true }, "only this account's");
  assert.equal((await me.call("inbox_get_settings")).data.auto_file, true, "filing by itself stays on");
  assert.equal((await row(w, before.act)).state, "approved", "one already on its way isn't called back");
  const held = await receipt(w);
  assert.deepEqual([held.status, held.act.policy, held.act.state], ["needs_review", "review", "proposed"]);
  assert.ok(held.act.match.policy_reasons.includes("rule_not_automated"));
  assert.deepEqual([held.act.match.rule.source, held.act.match.rule.automated], ["learned", false]);
  assert.match(held.act.match.rule.explanation, /You confirm it\.$/);
  const off = (await me.call("inbox_rules")).data;
  assert.deepEqual([off.automation, off.rules[0].state], [true, "suggested"]);
  assert.match(off.rules[0].explanation, /Only a suggestion while filing from what was learned is off\./);
  // The other account learned the same and hasn't touched the setting.
  await rule(w, "learned", other);
  assert.equal((await receipt(w, other)).status, "ready");

  await set(true);
  assert.equal((await receipt(w)).status, "ready");
  assert.deepEqual((await me.call("inbox_rules")).data.rules.map((r) => [r.state, r.explanation]), rules.rules.map((r) => [r.state, r.explanation]));
  assert.equal((await set(null)).hint, "invalid_request");
  assert.equal((await rpc(w, null)("inbox_set_learned_filing", { p_on: false })).code, "42501");
}, AUTO));

test("learned filing off leaves the rest: a rule the person stated and the item's own reading still file; auto_file off still stops all", () => withWorld(async ({ w, app }) => {
  await w.enable("auto_file");
  const me = app();
  await me.call("inbox_set_learned_filing", { p_on: false });
  assert.equal((await receipt(w)).status, "ready", "no rule");
  await rule(w, "explicit");
  const stated = await receipt(w);
  assert.deepEqual([stated.status, stated.act.match.rule.source], ["ready", "explicit"]);
  await me.call("inbox_set_learned_filing", { p_on: true });
  await w.setSettings(owner, { auto_file: false });
  assert.equal((await receipt(w)).status, "needs_review");
}, AUTO));

// ---------------------------------------------------------------- export and deletion

test("the export has the setting and the review; inbox deletion keeps the setting, account deletion takes it", () => withWorld(async ({ w, app }) => {
  const me = app();
  const { update } = await change(w, me.call);
  await me.review(update);
  assert.equal((await me.call("inbox_export", { p_cursor: null, p_limit: 100 })).data.account.learned_filing, null, "not set");
  await me.call("inbox_set_learned_filing", { p_on: false });
  await app(other).call("inbox_set_learned_filing", { p_on: false });
  const { data } = await me.call("inbox_export", { p_cursor: null, p_limit: 100 });
  assert.deepEqual([data.account.learned_filing.owner_id, data.account.learned_filing.enabled], [owner, false]);
  assert.ok(data.imports.flatMap((i) => i.events).some((e) => e.event === "action.reviewed" && e.detail.action_id === update.id));

  assert.ok((await me.call("inbox_delete_my_data")).ok);
  assert.deepEqual([await count(w, "inbox_events WHERE event = 'action.reviewed'"), (await me.call("inbox_learned_filing")).data.learned_filing], [0, false]);
  await w.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
  assert.deepEqual((await w.db.query("SELECT owner_id FROM inbox_learned_filing")).rows, [{ owner_id: other }]);
}));

test("an account being deleted can't use any of it", () => withWorld(async ({ app }) => {
  const them = app(pending);
  for (const [fn, args] of [["inbox_learned_filing", {}], ["inbox_set_learned_filing", { p_on: false }], ["inbox_mark_reviewed", { p_action: randomUUID(), p_version: 1 }]]) {
    assert.equal((await them.call(fn, args)).hint, "account_unavailable", fn);
  }
}));
