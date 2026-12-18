// The final review's open low findings that need SQL (batch S2-22; docs/universal-inbox/SECURITY_REVIEW_P1.md; migration
// 20261218130100_inbox_p1_lows): P1-L1 (server half), P1-L13 and P1-L15. Each test fails on the code before its fix.
// The P1-L1 reconcile.ts half is in inbox-reconcile.test.mjs; P1-L12 and P1-L11 are in inbox-worker-secrets (here) and
// inbox-deploy-scripts.test.mjs. PGlite, no network, no secrets.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readdirSync, readFileSync } from "node:fs";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { editor, other, owner, queueFixture, stranger, textItem, viewer } from "./inbox-fixture.mjs";
import { handlerFor, workerFixture } from "./inbox-worker-harness.mjs";

const ACTOR = "p1-lows";
const withQueue = async (fn) => { const f = await queueFixture(); try { await fn(f); } finally { await f.db.close(); } };
const ok = (r) => { assert.equal(r.ok, true, r.message); return r.data; };
/** One leased job of [uid]. */
const leased = async (f, uid) => {
  assert.equal((await f.submit(uid, [textItem(`Item ${randomUUID()}`)])).ok, true);
  const [job] = await f.claim();
  return job;
};
const write = (f, job, actions) => f.svc("inbox_worker_write", { p_job: job.job_id, p_token: job.lease_token,
  p_extraction: { kind: "det", schema_version: "inbox-schemas-v2", domain: "booking", draft: { title: "x" } }, p_actions: actions, p_domain: "booking" });
const link = (row) => ({ ordinal: 0, kind: "list.add_link", payload: { new_ids: { item: randomUUID() }, url: "https://example.test/" }, match: {}, question: null, ...row });
const place = (to = "EDI") => [{ field: "place", from: null, to }];

test("P1-L13: the worker never stores an approval under the review policy; auto approvals and proposals still go through", () => withQueue(async (f) => {
  await f.open();
  let job = await leased(f, owner);
  const refused = await write(f, job, [link({ policy: "review", state: "approved" })]);
  assert.equal(refused.ok, false);
  assert.equal(refused.hint, "invalid_request");
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_actions WHERE state = 'approved' AND policy = 'review'")).rows[0].n, 0);
  assert.equal((await write(f, job, [link({ policy: "review", state: "proposed" })])).ok, true);
  assert.equal((await write(f, job, [link({ policy: "auto", state: "approved" })])).ok, true);
  // A person's approval of a review action (inbox_decide) is the one way to {approved, review}, and still works.
  const [row] = (await f.db.query("SELECT id, version FROM inbox_actions WHERE state = 'proposed' LIMIT 1")).rows;
  if (row) assert.equal((await f.call(owner, "inbox_decide", { p_action: row.id, p_decision: "confirm", p_version: row.version })).ok, true);
}));

/** Owner [uid]'s applied booking action (the plans [plans]), and a leased job of another import of theirs. */
async function booking(f, uid, plans = [randomUUID()]) {
  const origin = await f.seedImport(uid, { status: "filed" });
  await f.seedExtraction(origin);
  const action = await f.seedAction(origin, { kind: "trip.add_plans", state: "applied", payload: { new_ids: { plans }, plans: plans.map((_, i) => ({ kind: "flight", title: `Leg ${i}` })) } });
  return { origin, action, plans };
}
const update = (target, ids) => ({ ordinal: 0, kind: "trip.update_plans", policy: "review", state: "proposed", match: {}, question: null,
  payload: { new_ids: {}, target: { action: target }, plans: ids.map((id) => ({ id, changes: place() })) } });

test("P1-L1: the worker stores an update, a cancellation or a refund only for plans and a receipt its target action created, in the same account", () => withQueue(async (f) => {
  await f.open();
  const mine = await booking(f, owner, [randomUUID(), randomUUID()]);
  const theirs = await booking(f, other);
  const receiptImp = await f.seedImport(owner, { status: "filed" });
  await f.seedExtraction(receiptImp);
  const receiptId = randomUUID();
  const receipt = await f.seedAction(receiptImp, { kind: "receipt.create", payload: { new_ids: { receipt: receiptId, items: [] }, items: [] } });
  const job = await leased(f, owner);
  const refused = [
    ["a plan the target never made", update(mine.action.id, [randomUUID()])],
    ["one right plan and one foreign", update(mine.action.id, [mine.plans[0], theirs.plans[0]])],
    ["another account's action as the target", update(theirs.action.id, theirs.plans)],
    ["a target that doesn't exist", update(randomUUID(), mine.plans)],
    ["a cancellation of another plan", { ...update(mine.action.id, [randomUUID()]), kind: "trip.cancel_plans", payload: { new_ids: {}, target: { action: mine.action.id }, plans: [{ id: randomUUID() }] } }],
    ["a refund of another receipt", { ordinal: 0, kind: "receipt.refund", policy: "review", state: "proposed", match: {}, question: null,
      payload: { new_ids: { line: randomUUID() }, target: { action: receipt.id, receipt: randomUUID() }, currency: "EUR", amount_minor: 100 } }],
  ];
  for (const [label, action] of refused) {
    const r = await write(f, job, [action]);
    assert.equal(r.ok, false, label);
    assert.equal(r.hint, "invalid_request", label);
  }
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_actions WHERE kind IN ('trip.update_plans', 'trip.cancel_plans', 'receipt.refund')")).rows[0].n, 0);
  // Its own plans (any case), and its own receipt, go through.
  assert.equal((await write(f, job, [update(mine.action.id, mine.plans.map((p) => p.toUpperCase()))])).ok, true);
  const good = await write(f, job, [{ ordinal: 0, kind: "receipt.refund", policy: "review", state: "proposed", match: {}, question: null,
    payload: { new_ids: { line: randomUUID() }, target: { action: receipt.id, receipt: receiptId }, currency: "EUR", amount_minor: 100 } }]);
  assert.equal(good.ok, true, good.message);
}));

test("P1-L1: a person's correction can't repoint the target or the plan ids; it can still change the fields", () => withQueue(async (f) => {
  const mine = await booking(f, owner);
  const theirs = await booking(f, other);
  const imp = await f.seedImport(owner, { status: "needs_review" });
  await f.seedExtraction(imp);
  const act = await f.seedAction(imp, { kind: "trip.update_plans", payload: { new_ids: {}, target: { action: mine.action.id }, plans: [{ id: mine.plans[0], changes: place("EDI") }] } });
  const correct = async (payload) => {
    try { return { ok: true, data: await f.as(owner, "SELECT public.inbox_decide($1::uuid, 'correct', $2::jsonb, 1)", [act.id, payload]) }; }
    catch (e) { return { ok: false, hint: e.hint, detail: e.detail, message: e.message }; }
  };
  const base = { new_ids: {}, target: { action: mine.action.id }, plans: [{ id: mine.plans[0], changes: place("LIS") }] };
  for (const [label, payload] of [["a foreign plan", { ...base, plans: [{ id: theirs.plans[0], changes: place() }] }],
    ["an invented plan", { ...base, plans: [{ id: randomUUID(), changes: place() }] }],
    ["another account's target", { ...base, target: { action: theirs.action.id }, plans: [{ id: theirs.plans[0], changes: place() }] }]]) {
    const r = await correct(payload);
    assert.equal(r.ok, false, label);
    assert.equal(r.hint, "invalid_payload", label);
  }
  assert.equal((await f.db.query("SELECT payload #>> '{plans,0,changes,0,to}' AS to, version FROM inbox_actions WHERE id = $1", [act.id])).rows[0].to, "EDI", "nothing was stored");
  const fine = await correct(base);
  assert.equal(fine.ok, true, JSON.stringify(fine));
}));

test("P1-L1: the reconcile lookup answers the ids the origin action allocated", () => withQueue(async (f) => {
  const mine = await booking(f, owner, [randomUUID(), randomUUID()]);
  const [entity] = (await f.db.query("INSERT INTO inbox_entities(owner_id, kind, origin_import, origin_action) VALUES ($1, 'booking', $2, $3) RETURNING id",
    [owner, mine.origin.id, mine.action.id])).rows;
  const hash = "a".repeat(64);
  await f.db.query("INSERT INTO inbox_entity_refs(owner_id, entity_id, import_id, ref_kind, ref_hash) VALUES ($1, $2, $3, 'ref', $4)", [owner, entity.id, mine.origin.id, hash]);
  const asker = await f.seedImport(owner, { status: "processing" });
  const [e] = ok(await f.svc("inbox_reconcile_lookup", { p_owner: owner, p_import: asker.id, p_refs: [{ kind: "ref", hash }] }));
  assert.deepEqual([...e.origin_ids.plans].sort(), [...mine.plans].sort());
  assert.equal(e.origin_ids.receipt, null);
}));

test("P1-L15: every eligible owner is reached over successive calls, not only the first page by id", () => withQueue(async (f) => {
  for (const k of ["notify:digest", "notify:urgent"]) ok(await f.svc("inbox_set_flag", { p_key: k, p_state: "on", p_actor: ACTOR }));
  const owners = [owner, editor, viewer, stranger];
  for (const uid of owners) {
    ok(await f.setSettings(uid, { digest: true }));
    const imp = await f.seedImport(uid, { status: "needs_review" });
    await f.seedExtraction(imp);
    await f.seedAction(imp, { payload: { new_ids: {} } });
  }
  const page = async (limit) => ok(await f.svc("inbox_notify_owners", { p_limit: limit })).map((o) => o.owner_id);
  const seen = new Set();
  const first = await page(2), second = await page(2);
  for (const id of [...first, ...second]) seen.add(id);
  assert.equal(first.length, 2);
  assert.deepEqual(first.filter((id) => second.includes(id)), [], "the second page starts where the first stopped");
  assert.deepEqual([...seen].sort(), [...owners].sort());
  // It wraps around: a third call starts again from the beginning, and a page larger than the pool gives everyone once.
  assert.deepEqual((await page(2)).sort(), first.sort());
  assert.deepEqual((await page(10)).sort(), [...owners].sort());
}));

test("P1-L15: an account that wants neither alert doesn't use up a place in the page", () => withQueue(async (f) => {
  for (const k of ["notify:digest", "notify:urgent"]) ok(await f.svc("inbox_set_flag", { p_key: k, p_state: "on", p_actor: ACTOR }));
  const owners = [owner, editor, viewer];
  const wanting = [...owners].sort().at(-1);
  for (const uid of owners) {
    ok(await f.setSettings(uid, { digest: false, urgent_alerts: uid === wanting }));
    const imp = await f.seedImport(uid, { status: "needs_review" });
    await f.seedExtraction(imp);
    await f.seedAction(imp, { payload: { new_ids: {} } });
  }
  assert.deepEqual(ok(await f.svc("inbox_notify_owners", { p_limit: 1 })).map((o) => o.owner_id), [wanting]);
}));

test("the S2-22 migration is one file in the step A list, and clients and anon can't touch the cursor", () => withQueue(async (f) => {
  const files = readdirSync(fileURLToPath(new URL("../migrations/", import.meta.url))).filter((n) => n.startsWith("20261218130100_"));
  assert.deepEqual(files, ["20261218130100_inbox_p1_lows.sql"]);
  assert.match(readFileSync(fileURLToPath(new URL("../ROLLOUT.md", import.meta.url)), "utf8"), /#   20261218130100_inbox_p1_lows/);
  for (const role of ["anon", "authenticated"]) {
    assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.inbox_notify_cursor', 'SELECT') AS ok", [role])).rows[0].ok, false, role);
  }
  await assert.rejects(f.as(owner, "SELECT * FROM public.inbox_notify_cursor"), (e) => e.code === "42501");
}));

test("P1-L12: with the cron secret equal to the kick secret, the batch lanes don't start, and instant passes still do", async () => {
  const w = await workerFixture();
  try {
    const status = async (h, mode, auth) => { const res = await h.call({ mode }, { auth }); await h.settled(); return res.status; };
    const same = handlerFor(w, { secret: "same-secret", cronSecret: "same-secret" });
    for (const bearer of ["Bearer same-secret"]) {
      assert.equal(await status(same, "batch-submit", bearer), 503);
      assert.equal(await status(same, "batch-poll", bearer), 503);
      assert.equal(await status(same, "instant", bearer), 202);
    }
    // Two different secrets are unchanged: the cron secret starts every mode.
    const differ = handlerFor(w, { secret: "kick", cronSecret: "cron" });
    assert.equal(await status(differ, "batch-submit", "Bearer cron"), 202);
    assert.equal(await status(differ, "batch-poll", "Bearer kick"), 403);
  } finally { await w.db.close(); }
});
