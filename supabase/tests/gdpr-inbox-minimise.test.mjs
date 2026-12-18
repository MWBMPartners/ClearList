// GDPR sweep S-01 (docs/gdpr/BASELINE_DB.md DB-05, DB-06; SECURITY_REVIEW_P1 P1-M3): what an ended import keeps once its
// body is purged (20261218150100_gdpr_inbox_minimise), and that every later reader still gets what it reads.
//
// - The body purge leaves of the derived rows only what matching, reconciliation, undo and the apps still read, and the
//   facts matching computes from a minimised draft are exactly those of the full draft.
// - Event details hold ids, codes, counts and flags only, from every writer, on every write.
// - Undo still works on a purged import; "Delete Smart Inbox Data" still removes everything.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { factsOf } from "../functions/_shared/inbox/match.ts";
import { AVA, KAI, retention, seed, sha, world } from "./gdpr/db-world.mjs";
import { findLeaks } from "./gdpr/scan.mjs";

const HOUR = 3600e3;
const leaks = v => findLeaks(v, { personas: ["ava"] }).leaks.map(l => l.kind);
const one = async (w, sql, p = []) => (await w.q(sql, p)).rows[0];

/** A seeded world with retention_days 0 (Ava's ended imports are purged an hour on). */
async function seeded() {
  const w = await world();
  const ids = await seed(w, { retentionDays: 0 });
  return { w, ids };
}

/** An ended import of Ava's with one extraction (version 1) and [actions], each {state, payload, ordinal}. */
async function importWith(w, status, actions, { domain = "booking", draft = {} } = {}) {
  const imp = await w.put("inbox_imports", { owner_id: AVA.userId, capture_id: randomUUID(), item_id: randomUUID(), channel: "ios_share", kind: "text",
    status, content_hash: sha(randomUUID()), text_body: `Note for ${AVA.displayName}`, source: { name: AVA.displayName }, resolved_at: new Date().toISOString() });
  await w.put("inbox_extractions", { import_id: imp.id, owner_id: AVA.userId, version: 1, kind: "det", schema_version: "v1", domain, draft });
  const rows = [];
  for (const [ordinal, a] of actions.entries()) {
    rows.push(await w.put("inbox_actions", { import_id: imp.id, owner_id: AVA.userId, extraction_version: 1, ordinal, kind: "list.add_link", ...a }));
  }
  return { imp, actions: rows };
}

test("the body purge keeps of an import's derived rows only what a later reader reads", async () => {
  const { w, ids } = await seeded();
  try {
    const before = await one(w, "SELECT payload FROM inbox_actions WHERE import_id = $1", [ids.inbox.text]);
    const summary = await retention(w, new Date(Date.now() + HOUR));
    assert.equal(summary.bodies >= 3, true, "Ava's three ended imports lose their bodies");

    // Extraction: the matching facts, the references' verified flags, no validation.
    const x = await one(w, "SELECT draft, evidence, validation FROM inbox_extractions WHERE import_id = $1", [ids.inbox.text]);
    assert.deepEqual(x.draft, { bookings: [{ kind: "taxi", title: "Taxi to the airport", reference: "X7K9QZ", number: null,
      start: { date: "2027-03-01", place: "14 Quillfeather Lane" }, end: { date: "2027-03-01", place: "Heathrow T5" } }] });
    assert.deepEqual(x.evidence, { "bookings[0].reference": { verified: true } });
    assert.deepEqual(x.validation, {});

    // Action: applied, so its payload stays whole for undo; the question goes, match keeps ids and codes, applied_ids its ids.
    const a = await one(w, "SELECT state, payload, match, question, applied_ids FROM inbox_actions WHERE import_id = $1", [ids.inbox.text]);
    assert.equal(a.state, "applied");
    assert.deepEqual(a.payload, before.payload);
    assert.equal(a.question, null);
    assert.deepEqual(a.match, { trip: ids.trip });
    assert.deepEqual(Object.keys(a.applied_ids), a.payload.new_ids.plans);

    // Snapshot: the keys reconciliation reads, values untouched.
    const v = await one(w, "SELECT snapshot FROM inbox_entity_versions WHERE import_id = $1", [ids.inbox.text]);
    assert.deepEqual(Object.keys(v.snapshot).sort(), ["kind", "legs", "price", "provider", "v"]);
    assert.deepEqual(v.snapshot.legs[0], { plan: a.payload.new_ids.plans[0], kind: "taxi", number: null, title: "Taxi to the airport", start_date: "2027-03-01",
      place: "14 Quillfeather Lane" });

    // Typed drafts, the job's carry and content in events are gone.
    assert.equal((await one(w, "SELECT count(*)::int AS n FROM inbox_typed_drafts WHERE owner_id = $1", [AVA.userId])).n, 0);
    assert.deepEqual((await w.q("SELECT carry FROM inbox_jobs WHERE import_id = $1", [ids.inbox.text])).rows.map(r => r.carry), [null]);
    for (const { detail } of (await w.q("SELECT detail FROM inbox_events WHERE owner_id = $1", [AVA.userId])).rows) assert.deepEqual(leaks(detail), [], JSON.stringify(detail));

    // The import still in review, and Kai's (his clock hasn't run), keep everything.
    const live = await one(w, "SELECT text_body, body_purged_at FROM inbox_imports WHERE id = $1", [ids.inbox.live]);
    assert.equal(live.body_purged_at, null);
    assert.notEqual(live.text_body, null);
    const kai = await one(w, "SELECT draft FROM inbox_extractions WHERE owner_id = $1", [KAI.userId]);
    assert.deepEqual(kai.draft, { note: `kai typed: ${AVA.displayName}` });

    // Running the minimisation again changes nothing (each statement writes only a row that would differ).
    const stamp = async () => (await w.q("SELECT updated_at FROM inbox_actions WHERE owner_id = $1 ORDER BY id", [AVA.userId])).rows.map(r => String(r.updated_at));
    const was = await stamp();
    await w.q("SELECT public.clearlist_inbox_minimise($1)", [ids.inbox.text]);
    assert.deepEqual(await stamp(), was);
  } finally { await w.db.close(); }
});

test("matching reads the same facts from a minimised draft as from the whole one (match.ts factsOf)", async () => {
  const { w } = await seeded();
  try {
    const minimise = async (domain, draft, evidence) => (await one(w, `SELECT public.clearlist_inbox_match_facts($1, $2::jsonb) AS d,
      (SELECT COALESCE(jsonb_object_agg(e.key, jsonb_build_object('verified', e.value -> 'verified')), '{}'::jsonb) FROM jsonb_each($3::jsonb) e
       WHERE e.key ~ '^bookings\\[[0-9]{1,3}\\]\\.reference$' AND jsonb_typeof(e.value -> 'verified') = 'boolean') AS ev`,
      [domain, JSON.stringify(draft), JSON.stringify(evidence)]));
    const leg = (i, extra = {}) => ({ kind: i ? "train" : "flight", title: `Leg ${i} to Rome Fiumicino`, reference: i ? null : "AB12CD", number: i ? "FR 9611" : "BA 548",
      start: { date: `2027-04-0${i + 1}`, time: "09:15", place: "London Heathrow", time_zone: "Europe/London" },
      end: { date: `2027-04-0${i + 2}`, time: "12:40", place: "Roma Termini", time_zone: "Europe/Rome", utc_offset: "+02:00" }, price: { amount_minor: 12900, currency: "GBP" }, ...extra });
    const cases = [
      ["booking", { bookings: [leg(0), leg(1), leg(2, { reference: "ZZ98XY", start: null })] },
        { "bookings[0].reference": { quote: "Ref AB12CD for Ava", verified: true }, "bookings[2].reference": { quote: "ZZ98XY", verified: false },
          "bookings[0].start.place": { quote: "Heathrow", verified: true } }],
      ["booking", { bookings: [leg(0)] }, { "bookings[0].reference": { quote: "AB12CD", verified: false } }],
      ["receipt", { merchant: "Dishoom King's Cross", purchased_on: "2027-01-02", currency: "GBP", total_minor: 4250, savings_minor: null, kind: "restaurant",
        items: [{ name: "Black daal", quantity: 1, total_minor: 1150 }], adjustments: [{ kind: "service", amount_minor: 500 }] }, {}],
      ["receipt", { merchant: null, purchased_on: null, currency: "EUR", total_minor: 990, savings_minor: null, items: [] }, {}],
      ["link", { kind: "place", url: "https://example.test/p", title: "Ava's place", description: null, place: { name: "Home", address: "14 Quillfeather Lane", city: null, country: null } }, {}],
      ["recipe", { title: "Curry", servings: 2, ingredients: ["ghee"], steps: ["cook"] }, {}],
    ];
    for (const [domain, draft, evidence] of cases) {
      const m = await minimise(domain, draft, evidence);
      // The URL is the import's (the body step blanks it), so both sides see none.
      assert.deepEqual(factsOf(domain, m.d, m.ev, null), factsOf(domain, draft, evidence, null), `${domain} ${JSON.stringify(draft).slice(0, 60)}`);
      // A candidate exists after as before for the slice domains that carry facts (pipeline.ts candidatesOf skips an empty draft).
      if (domain === "booking" || domain === "receipt") assert.notDeepEqual(m.d, {});
      assert.deepEqual(leaks(m.d).filter(k => !["address"].includes(k)), [], "only what matching reads is left");
    }
  } finally { await w.db.close(); }
});

test("reconciliation's snapshots keep every key it reads; anything else goes", async () => {
  const { w } = await seeded();
  try {
    const keep = async s => (await one(w, "SELECT public.clearlist_inbox_snapshot_keys($1::jsonb) AS s", [JSON.stringify(s)])).s;
    // As recordFor builds them (reconcile.ts:810-837) and the cancel and update paths rewrite them.
    const booking = { v: 1, kind: "booking", provider: ["British Airways"], price: { amount_minor: 25800, currency: "GBP" },
      legs: [{ plan: randomUUID(), kind: "flight", number: "BA548", title: "London to Rome", starts_at: "2027-04-01T09:15:00Z", ends_at: "2027-04-01T12:40:00Z", place: "Heathrow" },
        { plan: randomUUID(), kind: "hotel", number: null, title: "Hotel Artemide", start_date: "2027-04-01", end_date: "2027-04-05", place: "Via Nazionale 22", cancelled: true }] };
    const receipt = { v: 1, kind: "receipt", receipt: randomUUID(), merchant: "Dishoom", purchased_on: "2027-01-02", currency: "GBP", total_minor: 4250, refunded_minor: 500 };
    assert.deepEqual(await keep(booking), booking);
    assert.deepEqual(await keep(receipt), receipt);
    assert.deepEqual(await keep({ ...booking, passenger: AVA.displayName, legs: [{ ...booking.legs[0], seat: "12A", email: "x@example.com" }] }),
      { ...booking, legs: [booking.legs[0]] });
    assert.equal(await keep(null), null);
  } finally { await w.db.close(); }
});

test("payloads: kept whole while undo or the app can read them; a superseded action, or a dismissed one on a hidden import, keeps its ids", async () => {
  const { w } = await seeded();
  try {
    const payload = (n) => ({ new_ids: { item: randomUUID() }, url: `https://example.test/${n}?e=${AVA.canaries[1].value}`, title: `${AVA.displayName} ${n}`, list_hint: "Reading" });
    const hidden = await importWith(w, "dismissed", [{ state: "dismissed", payload: payload("dismissed") }]);
    const shown = await importWith(w, "filed", [
      { state: "applied", payload: payload("applied"), applied_ids: {} },
      { state: "dismissed", payload: payload("other") },
      { state: "superseded", payload: payload("old") },
      { state: "undone", payload: payload("undone") },
    ]);
    const undone = await importWith(w, "undone", [{ state: "undone", payload: payload("undone2") }, { state: "dismissed", payload: payload("alt") }]);
    await retention(w, new Date(Date.now() + HOUR));
    const states = async imp => Object.fromEntries((await w.q("SELECT state, payload FROM inbox_actions WHERE import_id = $1", [imp.id])).rows.map(r => [r.state, r.payload]));
    const idsOnly = a => ({ new_ids: a.payload.new_ids });
    assert.deepEqual(await states(hidden.imp), { dismissed: idsOnly(hidden.actions[0]) });
    const s = await states(shown.imp);
    assert.deepEqual(s.applied, shown.actions[0].payload, "undo parses the whole payload");
    assert.deepEqual(s.undone, shown.actions[3].payload, "a device that hasn't compensated yet still parses it");
    assert.deepEqual(s.dismissed, shown.actions[1].payload, "a filed import's card still shows its dismissed proposal");
    assert.deepEqual(s.superseded, idsOnly(shown.actions[2]));
    const u = await states(undone.imp);
    assert.deepEqual([u.undone, u.dismissed], [undone.actions[0].payload, idsOnly(undone.actions[1])]);
  } finally { await w.db.close(); }
});

test("undo still works on a purged import, and Delete Smart Inbox Data still removes everything", async () => {
  const { w, ids } = await seeded();
  try {
    await retention(w, new Date(Date.now() + HOUR));
    const a = await one(w, "SELECT id, version, payload FROM inbox_actions WHERE import_id = $1", [ids.inbox.text]);
    const r = await w.call(AVA.userId, "inbox_undo", { p_action: a.id, p_version: a.version });
    assert.equal(r.ok, true, r.message);
    assert.equal(r.data.action.state, "undone");
    assert.deepEqual(r.data.action.payload, a.payload);
    assert.deepEqual(Object.keys(r.data.action.applied_ids), a.payload.new_ids.plans);
    assert.equal((await w.call(AVA.userId, "inbox_delete_my_data")).ok, true);
    for (const t of ["inbox_imports", "inbox_extractions", "inbox_actions", "inbox_entity_versions", "inbox_events", "inbox_typed_drafts"]) {
      assert.equal((await one(w, `SELECT count(*)::int AS n FROM ${t} WHERE owner_id = $1`, [AVA.userId])).n, 0, t);
    }
  } finally { await w.db.close(); }
});

test("events: every writer's ids, codes, counts and flags are kept; content never is, on any write", async () => {
  const { w, ids } = await seeded();
  try {
    const record = async detail => {
      const id = (await one(w, "SELECT public.inbox_record_event($1, $2, 'system', 'test.event', $3::jsonb) AS id", [AVA.userId, ids.inbox.text, JSON.stringify(detail)])).id;
      return (await one(w, "SELECT detail FROM inbox_events WHERE id = $1", [id])).detail;
    };
    // What the writers record (the migrations' inbox_record_event calls and pipeline.ts's worker.processed), kept as they are.
    const real = [
      { lane: "instant", outcome: "needs_review", domain: "booking", route: "extracted", model_calls: 2, actions: 1, reused: false, possible_amendment: true,
        charged: true, reasons: ["possible_amendment", "content_repeat"], typed_drafts: 0, reconcile: "update" },
      { job_id: randomUUID(), attempts: 3, error: "model_timeout" }, { job_id: randomUUID(), status: "ready", charged: false },
      { channel: "ios_share", kind: "file", lane: "overnight", fallback: true }, { action_id: randomUUID(), version: 4, device: AVA.deviceId, records: 2 },
      { action_id: randomUUID(), version: 2, undo_id: randomUUID() }, { rule_id: randomUUID(), evidence: 5 }, { rules: 3, evidence: 12 },
      { entity: randomUUID(), version: 2, action: null }, { keys: ["digest", "time_zone"] }, { key_id: randomUUID(), platform: "android" },
      { attachment_id: randomUUID(), retention_days: 30 }, { hold: "quota" }, { from: "needs_review" }, { duplicate_of: randomUUID(), channel: "web", kind: "url" },
    ];
    for (const d of real) assert.deepEqual(await record(d), d);
    // Content, under a writer's key or any other, is dropped; so are nested objects.
    assert.deepEqual(await record({ by: AVA.displayName, email: "ava@example.com", error: "Ava Okonkwo-Hale not found", kind: "booking",
      reasons: ["new", "for Ava Okonkwo-Hale"], detail: { name: "x" }, status: "Filed for +44 7700 900461" }), { kind: "booking", reasons: ["new"] });
    // A direct insert and an update are cleaned the same way.
    const direct = await w.put("inbox_events", { owner_id: AVA.userId, actor: "system", event: "account.note", detail: { name: AVA.displayName, lane: "instant" } });
    assert.deepEqual(direct.detail, { lane: "instant" });
    await w.q("UPDATE inbox_events SET detail = $2::jsonb WHERE id = $1", [direct.id, JSON.stringify({ phone: "+44 7700 900461", attempts: 1 })]);
    assert.deepEqual((await one(w, "SELECT detail FROM inbox_events WHERE id = $1", [direct.id])).detail, { attempts: 1 });
    // The table's own CHECK still refuses a detail that isn't an object of at most 4 KiB.
    await assert.rejects(w.put("inbox_events", { owner_id: AVA.userId, actor: "system", event: "x.y", detail: { error: "x".repeat(5000) } }), /inbox_events_detail_shape/);
  } finally { await w.db.close(); }
});
