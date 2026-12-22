// No capture can be stuck (20270102100000_inbox_dismiss_needs_review; docs/universal-inbox/CONTRACT.md §11.8): an import
// that waits with nothing proposed is dismissed as an import, one with an open action through the action. Every status
// against every kind of action, the retention that follows, the migration on the live V1 schema alone, and its undo.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { DISMISS_REVIEW_VERSION, IMPORT_STATUSES, other, owner, queueFixture, S1_FIXES_VERSION, SMART_LANES_VERSION, UNRESOLVED_STATUSES } from "./inbox-fixture.mjs";
import { ALL_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { cannedMessage } from "../functions/_shared/inbox/model.ts";
import { fileItem, flightLd, pageWith, recordedSimulator, workerFixture } from "./inbox-worker-harness.mjs";
import { baseDb, patch, pendingPatches } from "./schema-fixture.mjs";
import "./inbox-test-ref-key.mjs";

/** The later file that replaces the same function (the last test here): left out where the earlier one is tested alone. */
const DISMISS_UNSEEN_VERSION = "20270103100000";

async function withQueue(fn, options) {
  const f = await queueFixture(options);
  try { await fn(f); } finally { await f.db.close(); }
}
const dismiss = (f, uid, id) => f.call(uid, "inbox_dismiss_import", { p_import: id });
const refused = (r) => [r.ok, r.code, r.hint];
const INVALID = [false, "P0001", "invalid_state"];
/** The action states that are open (dismissed or undone through the action), and the ones that are over. */
const OPEN = ["proposed", "approved", "applying", "applied"], OVER = ["dismissed", "undone", "superseded"];

/** An import of the owner's in [status], with an action in [state] (null: none). */
async function seed(f, status, state) {
  const imp = await f.seedImport(owner, { status, text_body: `${status} ${state} ${randomUUID()}` });
  if (!state) return { imp, action: null };
  await f.seedExtraction(imp);
  return { imp, action: await f.seedAction(imp, { state }) };
}

test("dismissing an import: every status with no action, an open one and one that is over", () => withQueue(async (f) => {
  const accepted = ["needs_review", "consent_held", "quota_held", "failed", "duplicate"];
  for (const status of IMPORT_STATUSES) {
    for (const state of [null, ...OPEN, ...OVER]) {
      const { imp } = await seed(f, status, state);
      const r = await dismiss(f, owner, imp.id);
      const label = `${status} with ${state ?? "no action"}`;
      if (status === "dismissed" || (accepted.includes(status) && !OPEN.includes(state))) {
        assert.equal(r.ok, true, `${label}: ${r.message}`);
        assert.equal(r.data.import.status, "dismissed", label);
      } else {
        assert.deepEqual(refused(r), INVALID, label);
        assert.equal((await f.importRow(imp.id)).status, status, `${label}: nothing changed`);
      }
    }
  }
}));

test("there is always a way out: whatever waits for the person leaves the inbox by dismissing what it shows", () => withQueue(async (f) => {
  for (const status of UNRESOLVED_STATUSES) {
    for (const state of [null, "proposed", ...OVER]) {
      const { imp, action } = await seed(f, status, state);
      if (state === "proposed") {
        const r = await f.call(owner, "inbox_decide", { p_action: action.id, p_decision: "dismiss", p_version: action.version });
        assert.equal(r.ok, true, `${status}: ${r.message}`);
      }
      if (UNRESOLVED_STATUSES.includes((await f.importRow(imp.id)).status)) assert.equal((await dismiss(f, owner, imp.id)).ok, true, `${status} with ${state}`);
      assert.equal((await f.importRow(imp.id)).status, "dismissed", `${status} with ${state}`);
    }
  }
  assert.equal((await f.call(owner, "inbox_state")).data.unresolved, 0);
}));

test("a job still running, another account and a repeat are answered as before", () => withQueue(async (f) => {
  await f.open();
  const { imp } = await seed(f, "needs_review", null);
  assert.deepEqual(refused(await dismiss(f, other, imp.id)), [false, "P0002", "not_found"]);
  await f.db.query("INSERT INTO inbox_jobs (import_id, lane) VALUES ($1, 'instant')", [imp.id]);
  assert.deepEqual(refused(await dismiss(f, owner, imp.id)), INVALID, "it is being read");
  await f.db.query("UPDATE inbox_jobs SET state = 'done' WHERE import_id = $1", [imp.id]);
  const first = await dismiss(f, owner, imp.id);
  assert.equal(first.ok, true, first.message);
  assert.equal(first.data.unresolved, 0);
  assert.deepEqual((await dismiss(f, owner, imp.id)).data.import, first.data.import, "again, the same");
  const events = (await f.db.query("SELECT actor, detail FROM inbox_events WHERE import_id = $1 AND event = 'import.dismissed'", [imp.id])).rows;
  assert.deepEqual(events, [{ actor: "user", detail: { from: "needs_review" } }]);
}));

test("its original, its text and its body go retention_days after it is dismissed, not after it was captured", () => withQueue(async (f) => {
  const DAY = 86400e3;
  const purge = (days) => f.db.query("SELECT public.clearlist_inbox_retention_purge($1::timestamptz)", [new Date(Date.now() + days * DAY).toISOString()]);
  const imp = await f.seedImport(owner, { kind: "file", status: "needs_review", content_hash: "a".repeat(64), source: { name: "IMG_0001.JPG" } });
  const att = await f.seedAttachment(imp, { sidecar_text: "TOTAL 23.40" });
  const live = async () => (await f.db.query("SELECT deleted_at IS NULL AS live, sidecar_text FROM inbox_attachments WHERE id = $1", [att.id])).rows[0];
  await purge(400);
  assert.equal((await live()).live, true, "while it waits for the person the original stays");
  assert.equal((await dismiss(f, owner, imp.id)).ok, true);
  await purge(29);
  assert.equal((await live()).live, true, "30 days without a settings row");
  await purge(31);
  assert.deepEqual(await live(), { live: false, sidecar_text: null });
  assert.deepEqual((await f.db.query("SELECT object_path, reason FROM inbox_storage_purge WHERE attachment_id = $1", [att.id])).rows, [{ object_path: att.object_path, reason: "retention" }]);
  const row = await f.importRow(imp.id);
  assert.ok(row.body_purged_at);
  assert.equal(row.source.name, undefined);
}));

// ---------------------------------------------------------------- every way the worker leaves nothing to review

const night = { lane: "overnight" };
const twice = async (w, e, pass) => { await pass(); await w.ready(e.import_id); await pass(); };
/** Each path to needs_review with no action: the reason the import keeps, else the one in the worker's event ({reasons}),
 *  and how it comes about. */
const PATHS = [
  ["sensitive content", "sensitive", {}, async (w) => { const e = await w.submitFixture(owner, "bank"); await w.run(); return e; }],
  ["a picture nothing was read from", "unknown_domain", { simulator: undefined }, async (w) => {
    const e = await w.submitItem(owner, fileItem("\xff\xd8\xff blurred", { declared_mime: "image/jpeg" }));
    await w.putObject(e, "\xff\xd8\xff blurred", "image/jpeg");
    await w.run();
    return e;
  }],
  ["a refused request", "model_refused", { simulator: (body) => cannedMessage(body, "", { stop_reason: "refusal", content: [] }) }, async (w) => { const e = await w.submitFixture(owner, "flight"); await w.run(); return e; }],
  ["no money left for another call", "over_ceiling", { simulator: () => ({ timeout: true }) }, async (w) => {
    // Haiku's two timeouts stay under the limit; a dearer model's don't.
    await w.setOps({ model_classify: STRONG_MODEL, model_extract: STRONG_MODEL });
    const e = await w.submitFixture(owner, "flight"); await twice(w, e, () => w.run());
    return e;
  }],
  ["a paused domain", "domain_paused", {}, async (w) => { await w.setFlag("pause:receipt", "on"); const e = await w.submitFixture(owner, "receipt"); await w.run(); return e; }],
  ["two nights that failed", "batch_failed", { simulator: (body, mode) => mode === "batch" ? { expired: true } : recordedSimulator(body) }, async (w) => {
    const e = await w.submitFixture(owner, "flight", night);
    await twice(w, e, async () => { await w.submitNight(); await w.poll(); });
    return e;
  }],
  ["a notice nobody could read, about something known", { reasons: "unreadable_notice" }, {}, async (w) => {
    w.pages.set("https://airline.example/b", pageWith([flightLd]));
    await w.submitUrl(owner, "https://airline.example/b");
    await w.run();
    const e = await w.submitText(owner, "Skylark Air\nBooking reference: QX7RTZ\nRefund: £20.00 £30.00 £40.00 to your card");
    await w.run();
    return e;
  }],
  ["a proposal the contract refuses, with nothing to keep", { reasons: "invalid_payload" }, {}, async (w) => {
    const none = { ...ALL_ADAPTERS.shopping_list, propose: () => ({ kind: "list.add_items", payload: { items: [] }, newIds: { items: 0 } }) };
    const e = await w.submitText(owner, "Shopping\nmilk\nbread");
    await w.run({ adapters: { ...ALL_ADAPTERS, shopping_list: none } });
    return e;
  }],
];
for (const [name, reason, options, make] of PATHS) {
  test(`${name}: nothing is proposed, and the import can be dismissed`, async () => {
    const w = await workerFixture(options);
    try {
      const e = await make(w);
      const row = await w.importRow(e.import_id);
      assert.equal(row.status, "needs_review");
      if (typeof reason === "string") assert.equal(row.last_error, reason);
      else assert.ok((await w.events(e.import_id)).find((x) => x.event === "worker.processed").detail.reasons.includes(reason.reasons));
      assert.deepEqual(await w.actions(e.import_id), []);
      const r = await w.call(owner, "inbox_dismiss_import", { p_import: e.import_id });
      assert.equal(r.ok, true, r.message);
      assert.equal(r.data.import.status, "dismissed");
    } finally { await w.db.close(); }
  });
}

// ---------------------------------------------------------------- the migration and its undo

/** Every public function with its text and grants, and every table, column, policy and trigger. */
const shape = async (db) => (await db.query(`
  SELECT p.oid::regprocedure::text || ' ' || md5(pg_get_functiondef(p.oid)) || ' ' || COALESCE(p.proacl::text, '') AS v FROM pg_proc p
    WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'
  UNION ALL SELECT c.table_name || '.' || c.column_name || ' ' || c.data_type FROM information_schema.columns c WHERE c.table_schema = 'public'
  UNION ALL SELECT tgrelid::regclass || ' ' || tgname FROM pg_trigger WHERE NOT tgisinternal
  UNION ALL SELECT tablename || ' ' || policyname FROM pg_policies WHERE schemaname = 'public' ORDER BY 1`)).rows.map((r) => r.v);
/** The files that wait while this one is live (ROLLOUT.md): the task-based lanes and V2's, all dated before it. */
const WAITING = pendingPatches.map((p) => p.version).filter((v) => v >= SMART_LANES_VERSION && v < DISMISS_REVIEW_VERSION);
const undo = [...(await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8")).matchAll(/```sql\n([\s\S]*?)```/g)]
  .map((m) => m[1]).filter((sql) => sql.startsWith("-- undo: dismiss needs_review\n"));
const check = [...(await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8")).matchAll(/```sql\n([\s\S]*?)```/g)]
  .map((m) => m[1]).filter((sql) => sql.startsWith("-- check: imports with nothing to review\n"));

test("on the live V1 schema (no task-based lanes, no V2) it applies alone and twice, changes one function's text and nothing else, and the undo gives it back", () => withQueue(async (f) => {
  const sql = patch(DISMISS_REVIEW_VERSION);
  const changed = (a, b) => a.filter((v) => !b.includes(v)).map((v) => v.split(" ")[0]);
  const grants = (rows) => rows.find((v) => v.startsWith("inbox_dismiss_import(uuid) ")).split(" ")[2];
  const before = await shape(f.db);
  const { imp } = await seed(f, "needs_review", null);
  assert.deepEqual(refused(await dismiss(f, owner, imp.id)), INVALID, "today's refusal");

  await f.db.exec(sql);
  await f.db.exec(sql);
  const after = await shape(f.db);
  assert.deepEqual([changed(before, after), changed(after, before)], [["inbox_dismiss_import(uuid)"], ["inbox_dismiss_import(uuid)"]]);
  assert.equal(grants(after), grants(before));
  assert.equal(check.length, 1);
  assert.deepEqual((await f.db.exec(check[0]))[0].rows.map((r) => r.id), [imp.id], "the runbook's query finds it");
  assert.equal((await dismiss(f, owner, imp.id)).ok, true);
  assert.deepEqual((await f.db.exec(check[0]))[0].rows, []);

  assert.equal(undo.length, 1);
  await f.db.exec(undo[0]);
  assert.deepEqual(await shape(f.db), before);
  assert.equal((await f.importRow(imp.id)).status, "dismissed", "what was dismissed stays dismissed");
  const { imp: next } = await seed(f, "needs_review", null);
  assert.deepEqual(refused(await dismiss(f, owner, next.id)), INVALID);
}, { skip: [...WAITING, ...pendingPatches.map((p) => p.version).filter((v) => v >= DISMISS_REVIEW_VERSION)] }));

test("production's order, with the twelve older files after this one, ends in the same database as version order", async () => {
  assert.equal(WAITING.length, 12);
  // Production has this file and nothing after it; the files after it go in with the older ones, in version order
  // (ROLLOUT.md step A). One of them edits a function that an older file makes, so it can only come after that file.
  const later = pendingPatches.map((p) => p.version).filter((v) => v > DISMISS_REVIEW_VERSION);
  const live = await baseDb({ skip: [...WAITING, ...later] }), fresh = await baseDb();
  try {
    for (const version of [...WAITING, ...later]) await live.db.exec(patch(version));
    assert.deepEqual(await shape(live.db), await shape(fresh.db));
  } finally { await live.db.close(); await fresh.db.close(); }
});

test("it holds no destructive statement and needs only the file that made the function", () => {
  const sql = patch(DISMISS_REVIEW_VERSION);
  assert.doesNotMatch(sql, /^\s*(DROP|TRUNCATE|DELETE|ALTER|CREATE (TABLE|EXTENSION))\b/im);
  assert.ok(DISMISS_REVIEW_VERSION > S1_FIXES_VERSION);
});

// 20270103100000_inbox_dismiss_unseen: with `universal` on, a capture may wait with only a proposal that inbox_state, which
// released apps read, never shows. Such an app must still be able to clear it.
test("a released app can dismiss a capture whose only proposals it can't see; anything decided or shown is still refused", () => withQueue(async (f) => {
  const UNSEEN = ["item.save", "item.set_details"];
  let ordinal = 0;
  const add = (imp, kind, state) => f.seedAction(imp, { kind, state, policy: "review", ordinal: ordinal++, payload: kind === "item.save" ? { new_ids: { item: randomUUID() }, title: "A thing", facts: { v: 1 } }
      : { new_ids: {}, target: { item: randomUUID(), checked: true }, parts: [{ part: "summary", new: "One line", old: null }] } });
  const waiting = async () => { ordinal = 0; const imp = await f.seedImport(owner, { status: "needs_review", text_body: `waits ${randomUUID()}` }); await f.seedExtraction(imp); return imp; };
  const actionsOf = async (imp) => (await f.db.query("SELECT kind, state, version FROM inbox_actions WHERE import_id = $1 ORDER BY ordinal, id", [imp.id])).rows;

  for (const kinds of [["item.save"], ["item.set_details"], UNSEEN, ["item.save", "item.save", "item.save"]]) {
    const imp = await waiting();
    const before = [];
    for (const kind of kinds) before.push(await add(imp, kind, "proposed"));
    // What a released app is shown: the capture, and none of these.
    const shown = await f.call(owner, "inbox_state", {});
    assert.equal(shown.ok, true, shown.message);
    assert.ok(!JSON.stringify(shown.data).includes(before[0].id), "inbox_state hides the kind");
    const r = await dismiss(f, owner, imp.id);
    assert.equal(r.ok, true, `${kinds}: ${r.message}`);
    assert.equal(r.data.import.status, "dismissed");
    assert.deepEqual(await actionsOf(imp), before.map((a) => ({ kind: a.kind, state: "dismissed", version: a.version + 1 })), "each proposal is dismissed as inbox_decide would");
    const events = (await f.db.query("SELECT event FROM inbox_events WHERE import_id = $1 AND actor = 'user' ORDER BY id", [imp.id])).rows.map((e) => e.event);
    assert.deepEqual(events, [...kinds.map(() => "action.dismissed"), "import.dismissed"]);
    assert.equal((await dismiss(f, owner, imp.id)).ok, true, "again is the same");
    assert.deepEqual(refused(await dismiss(f, other, imp.id)), [false, "P0002", "not_found"], "never another person's");
  }

  // Never what the person already decided, what is being filed or was filed, or a proposal the app does show.
  for (const [kind, state] of [...UNSEEN.flatMap((k) => ["approved", "applying", "applied"].map((s) => [k, s])), ["list.add_link", "proposed"], ["trip.add_plans", "proposed"]]) {
    for (const withUnseen of [false, true]) {
      const imp = await waiting();
      if (withUnseen) await add(imp, "item.save", "proposed");
      const row = kind.startsWith("item.") ? await add(imp, kind, state) : await f.seedAction(imp, { state, ordinal: ordinal++, ...(kind === "trip.add_plans" ? { kind, payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "flight", title: "LHR to FCO" }] } } : {}) });
      assert.deepEqual(refused(await dismiss(f, owner, imp.id)), INVALID, `${kind} ${state}`);
      assert.deepEqual((await actionsOf(imp)).map((a) => a.state).sort(), [state, ...(withUnseen ? ["proposed"] : [])].sort(), "nothing changed");
      assert.equal(row.state, state);
    }
  }
  // A capture that isn't waiting for review keeps the old rule, whatever its proposals are.
  for (const status of ["consent_held", "quota_held", "failed", "duplicate", "ready", "filed"]) {
    const imp = await f.seedImport(owner, { status, text_body: `${status} ${randomUUID()}` });
    await f.seedExtraction(imp);
    ordinal = 0;
    await add(imp, "item.save", "proposed");
    assert.deepEqual(refused(await dismiss(f, owner, imp.id)), INVALID, status);
  }
}));
