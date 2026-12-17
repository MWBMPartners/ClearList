// Smart Inbox retention, export and account deletion (20261218110200_inbox_ops; docs/universal-inbox/BRIEF.md §1 "data
// retention and deletion" and §5 "Security", PLAN.md §4 and D7, batch S2-12): the hourly retention pass (0, 30 or 90
// days after an import ends), its storage half (the purge queue the worker drains through the Storage API), the prunes,
// the UK GDPR export (own data only, complete, with signed links from inbox-api), and an account deletion that leaves
// no inbox row or object behind.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { supabaseDeletionStore } from "../functions/delete-account/handler.ts";
import { drainStoragePurge } from "../functions/_shared/inbox/purge.ts";
import { EXPORT_URL_SECONDS } from "../functions/inbox-api/handler.ts";
import { BUCKET, editor, envelope, objectPath, other, owner, pending, queueFixture, serviceClient, storageClient, textItem } from "./inbox-fixture.mjs";
import { fileOf, ingestFixture, PDF } from "./inbox-ingest-harness.mjs";

async function withFixture(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const DAY = 86400e3;
/** An instant [days] (and [hours]) from now, as an ISO string. */
const from = (days, hours = 0) => new Date(Date.now() + days * DAY + hours * 3600e3).toISOString();
/** The retention pass at [at] (its clock; as the superuser, as pg_cron runs it). */
const purge = async (f, at) => (await f.db.query("SELECT public.clearlist_inbox_retention_purge($1::timestamptz) AS r", [at])).rows[0].r;
const ok = (r, label) => { assert.equal(r.ok, true, `${label ?? ""} ${r.message ?? ""}`); return r.data; };
const invalid = r => r.ok === false && r.hint === "invalid_request";
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
const attachment = async (f, id) => (await f.db.query("SELECT * FROM inbox_attachments WHERE id = $1", [id])).rows[0];
const queued = async f => (await f.db.query("SELECT object_path, owner_id, attachment_id, reason FROM inbox_storage_purge ORDER BY object_path")).rows;
const objects = async f => (await f.db.query("SELECT name FROM storage.objects WHERE bucket_id = $1 ORDER BY name", [BUCKET])).rows.map(r => r.name);
/** An import of [uid] that ended as [status] (resolved now for filed, dismissed and undone), with a stored PDF original. */
const ended = async (f, uid, status = "filed", row = {}) => {
  const imp = await f.seedImport(uid, { kind: "file", status, content_hash: randomUUID().replace(/-/g, "").padEnd(64, "0"),
    ...(["filed", "dismissed", "undone"].includes(status) ? { resolved_at: new Date().toISOString() } : {}), ...row });
  return { imp, att: await f.seedAttachment(imp, { sidecar_text: "Booking QX7RTZ, Olive Owner" }) };
};
const live = async (f, a) => (await attachment(f, a.att.id)).deleted_at === null;

// ── The retention pass ──────────────────────────────────────────────────────────────────────────────────────────────

test("originals go retention_days after their import ends: 0 at once, 30 by default, 90 when chosen; the bytes are queued for the Storage API", () => withFixture(async f => {
  ok(await f.setSettings(owner, { retention_days: 0 }));
  ok(await f.setSettings(other, { retention_days: 90 }));
  const zero = await ended(f, owner), ninety = await ended(f, other), thirty = await ended(f, editor); // Eddie has no settings row: 30.

  let r = await purge(f, from(0, 1));
  assert.equal(r.originals, 1);
  assert.deepEqual([await live(f, zero), await live(f, thirty), await live(f, ninety)], [false, true, true]);
  const gone = await attachment(f, zero.att.id);
  assert.equal(gone.sidecar_text, null, "the device's text of the original goes with it");
  assert.deepEqual(await queued(f), [{ object_path: zero.att.object_path, owner_id: owner, attachment_id: zero.att.id, reason: "retention" }]);
  const [event] = (await f.db.query("SELECT actor, detail FROM inbox_events WHERE import_id = $1 AND event = 'original.deleted'", [zero.imp.id])).rows;
  assert.deepEqual(event, { actor: "system", detail: { attachment_id: zero.att.id, retention_days: 0 } });

  await purge(f, from(29, 23));
  assert.deepEqual([await live(f, thirty), await live(f, ninety)], [true, true]);
  await purge(f, from(30, 1));
  assert.deepEqual([await live(f, thirty), await live(f, ninety)], [false, true]);
  await purge(f, from(89, 23));
  assert.equal(await live(f, ninety), true);
  r = await purge(f, from(90, 1));
  assert.equal(r.originals, 1);
  assert.equal(await live(f, ninety), false);

  // Idempotent: the same pass again finds nothing, queues nothing more, writes no event.
  const before = { queue: await queued(f), events: await count(f, "inbox_events") };
  // (bodies: S1-15's text retention, the import's own body on the same clock; these were blanked in the passes above.)
  assert.deepEqual(await purge(f, from(90, 1)), { holds_expired: 0, originals: 0, bodies: 0, orphans: 0, events: 0, notifications: 0, jobs: 0, batches: 0, ops_log: 0 });
  assert.deepEqual({ queue: await queued(f), events: await count(f, "inbox_events") }, before);
  // The objects stay until the worker removes them; then the device's view no longer offers the original.
  assert.equal((await objects(f)).length, 3);
  assert.equal((await f.serviceCall("inbox_import_json", { p_import: zero.imp.id })).original, null);
}));

test("which imports have ended: filed, dismissed, undone, duplicate and failed lose their originals; in flight, in review, ready and held keep them", () => withFixture(async f => {
  const gone = {}, kept = {};
  for (const s of ["filed", "dismissed", "undone", "duplicate", "failed"]) gone[s] = await ended(f, owner, s);
  for (const s of ["received", "queued", "processing", "needs_review", "ready", "quota_held", "consent_held"]) kept[s] = await ended(f, owner, s);
  await f.db.query("UPDATE inbox_imports SET retain_until = $1 WHERE id = $2", [from(400), kept.quota_held.imp.id]);
  const r = await purge(f, from(31));
  assert.equal(r.originals, 5);
  for (const [s, a] of Object.entries(gone)) assert.equal(await live(f, a), false, s);
  for (const [s, a] of Object.entries(kept)) assert.equal(await live(f, a), true, s);
  // A filed import that was undone and filed again counts from when it last ended.
  const refiled = await ended(f, owner, "filed", { resolved_at: from(25) });
  await purge(f, from(31));
  assert.equal(await live(f, refiled), true);
  await purge(f, from(56));
  assert.equal(await live(f, refiled), false);
}));

test("holds past their limit end as failed 'hold_expired' (a quota hold at retain_until, a consent hold after quota_hold_days), and their originals then go", () => withFixture(async f => {
  const quota = await ended(f, owner, "quota_held", { last_error: "quota_exhausted", retain_until: from(10) });
  const consent = await ended(f, owner, "consent_held");
  let r = await purge(f, from(9));
  assert.equal(r.holds_expired, 0);
  r = await purge(f, from(11));
  assert.equal(r.holds_expired, 1);
  assert.deepEqual([(await f.importRow(quota.imp.id)).status, (await f.importRow(quota.imp.id)).last_error], ["failed", "hold_expired"]);
  assert.equal((await f.importRow(consent.imp.id)).status, "consent_held");
  assert.equal((await purge(f, from(44))).holds_expired, 0, "a consent hold lasts quota_hold_days (45)");
  r = await purge(f, from(46));
  assert.equal(r.holds_expired, 1);
  assert.equal((await f.importRow(consent.imp.id)).status, "failed");
  const holds = (await f.db.query("SELECT import_id, detail FROM inbox_events WHERE event = 'import.hold_expired' ORDER BY id")).rows;
  assert.deepEqual(holds, [{ import_id: quota.imp.id, detail: { hold: "quota" } }, { import_id: consent.imp.id, detail: { hold: "consent" } }]);
  // Ended now, they follow the owner's retention like any failed import (here the simulated clock is already past it).
  assert.deepEqual([await live(f, quota), await live(f, consent)], [false, false]);
  assert.equal((await purge(f, from(46))).holds_expired, 0, "idempotent");
}));

test("the worker drains the queue through the Storage API; orphans are queued too; a Storage failure only delays it; nothing is left behind", () => withFixture(async f => {
  const storage = storageClient(f);
  const client = serviceClient(f, storage);
  ok(await f.setSettings(owner, { retention_days: 0 }));
  const a = await ended(f, owner), b = await ended(f, owner, "dismissed");
  const keep = await ended(f, owner, "needs_review");
  // An orphan: an object of Olive's that no attachment names; one whose attachment is already marked deleted (its queue
  // row lost); and look-alikes that aren't anyone's.
  const orphan = objectPath(owner, randomUUID(), randomUUID());
  const lost = await ended(f, other, "filed");
  await f.db.query("UPDATE inbox_attachments SET deleted_at = now() WHERE id = $1", [lost.att.id]);
  const stranger = objectPath(randomUUID(), randomUUID(), randomUUID());
  await f.db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ($1, $2), ($1, $3), ($1, 'not-a-user/x/y'), ('receipts', $4)",
    [BUCKET, orphan, stranger, objectPath(owner, randomUUID(), randomUUID())]);

  const r = await purge(f, from(0, 1));
  assert.deepEqual([r.originals, r.orphans], [2, 2]);
  assert.deepEqual((await queued(f)).map(q => [q.object_path, q.reason]).sort(), [
    [a.att.object_path, "retention"], [b.att.object_path, "retention"], [orphan, "orphan"], [lost.att.object_path, "orphan"]].sort());
  assert.equal((await purge(f, from(0, 1))).orphans, 0, "queued once");

  // Storage is down: nothing is removed, the batch stays claimed, and a second worker doesn't take it for 10 minutes.
  storage.fail("remove");
  assert.deepEqual(await drainStoragePurge(client, storage, { batch: 3 }), { removed: 0, batches: 1, stopped: "storage" });
  assert.deepEqual(await drainStoragePurge(client, storage, { batch: 3 }), { removed: 1, batches: 1, stopped: null }, "only the unclaimed one");
  await f.db.query("UPDATE inbox_storage_purge SET claimed_at = claimed_at - interval '11 minutes'");
  assert.deepEqual(await drainStoragePurge(client, storage, { batch: 3 }), { removed: 3, batches: 1, stopped: null });
  assert.deepEqual(await queued(f), []);
  assert.deepEqual((await f.db.query("SELECT max(attempts) AS n FROM inbox_storage_purge")).rows[0].n, null);

  // No orphans: every object left in the bucket is named by a live attachment (and the outsiders nobody owns are left alone).
  const left = await objects(f);
  const named = (await f.db.query("SELECT object_path FROM inbox_attachments WHERE deleted_at IS NULL")).rows.map(x => x.object_path);
  assert.deepEqual(left.filter(o => !named.includes(o)).sort(), ["not-a-user/x/y", stranger].sort());
  assert.ok(left.includes(keep.att.object_path));
  // A storage call only ever named the bucket and the queued paths.
  assert.ok(storage.calls.every(c => c[0] === "remove" && c[1] === BUCKET));
  // The database side refuses nonsense.
  for (const [fn, args] of [["inbox_purge_claim", { p_limit: 0 }], ["inbox_purge_claim", { p_limit: 1001 }], ["inbox_purge_done", { p_paths: null }]]) {
    assert.equal(invalid(await f.svc(fn, args)), true, fn);
  }
  assert.equal(ok(await f.svc("inbox_purge_done", { p_paths: ["nobody/x/y"] })), 0);
}));

test("prunes: events after 365 days, notification records after 90, finished jobs and batches after 30, dead jobs after 90, the operator's log after 400", () => withFixture(async f => {
  await f.open();
  await f.seedEvent(owner);
  ok(await f.svc("inbox_notify_record", { p_owner: owner, p_kind: "digest", p_ref: { local_day: "2026-12-17", items: 1 } }));
  ok(await f.svc("inbox_set_flag", { p_key: "ai", p_state: "off", p_actor: "ops", p_reason: null }));
  const r1 = await f.submit(owner, [textItem("One"), textItem("Two")]);
  assert.equal(r1.ok, true);
  const [j1, j2] = await f.claim("instant", 2);
  await f.complete(j1.job_id, j1.lease_token, "needs_review");
  await f.fail(j2.job_id, j2.lease_token, "provider_4xx", false);
  const [batch] = (await f.db.query("INSERT INTO inbox_batches(state, provider_batch_id, submitted_at, ended_at) VALUES ('ended', 'msgbatch_1', now(), now()) RETURNING id")).rows;
  // Events other than the body.deleted one S1-15's text retention writes when the failed import's 30 days are up.
  const counts = async () => ({ events: await count(f, "inbox_events", "event <> 'body.deleted'"), notifications: await count(f, "inbox_notifications"),
    done: await count(f, "inbox_jobs", "state = 'done'"), dead: await count(f, "inbox_jobs", "state = 'dead'"),
    batches: await count(f, "inbox_batches", "id = $1", [batch.id]), log: await count(f, "clearlist_inbox_ops_log") });
  const start = await counts();
  assert.deepEqual({ ...start, events: start.events > 0 }, { events: true, notifications: 1, done: 1, dead: 1, batches: 1, log: 1 });
  await purge(f, from(29));
  assert.deepEqual(await counts(), start);
  await purge(f, from(31));
  assert.deepEqual({ ...(await counts()), events: undefined }, { ...start, events: undefined, done: 0, batches: 0 });
  await purge(f, from(91));
  assert.deepEqual({ ...(await counts()), events: undefined }, { ...start, events: undefined, done: 0, batches: 0, notifications: 0, dead: 0 });
  assert.equal((await counts()).events, start.events, "events kept a year");
  assert.equal(await count(f, "inbox_events", "event = 'body.deleted'"), 1, "the failed import's text went after its 30 days");
  const r = await purge(f, from(366));
  assert.equal(r.events, start.events + 1, "and that event goes after a year too");
  assert.equal((await counts()).log, 1);
  await purge(f, from(401));
  assert.equal((await counts()).log, 0);
  // The import a dead job failed stays failed: the job is gone, the history of what happened is in the (now pruned) events.
  assert.equal((await f.importRow(j2.import_id)).status, "failed");
}));

test("a deleted original is gone for good: inbox-api signs nothing, a replayed capture uploads nothing, and an operator can't requeue it", async () => {
  const f = await ingestFixture();
  try {
    ok(await f.setSettings(owner, { retention_days: 0 }));
    const pdf = PDF();
    const env = envelope([fileOf(pdf)]);
    const first = await f.post(owner, env, { "file-0": pdf });
    assert.equal(first.res.status, 202, first.text);
    const importID = first.json.imports[0].import_id;
    // The worker dead-letters it; the original goes with the next pass.
    const [job] = await f.claim();
    await f.fail(job.job_id, job.lease_token, "provider_4xx", false);
    assert.equal((await purge(f, from(0, 1))).originals, 1);
    const signed = await f.apiCall(owner, { op: "original", import_id: importID });
    assert.equal(signed.res.status, 404, signed.text);
    f.client.storage.calls.length = 0;
    const replay = await f.post(owner, env, { "file-0": pdf });
    assert.equal(replay.res.status, 200, replay.text);
    assert.deepEqual(f.uploads(), [], "no upload of a deleted original");
    assert.deepEqual(ok(await f.svc("inbox_requeue_dead", { p_jobs: [job.job_id], p_actor: "ops", p_reason: null })).skipped,
      [{ job_id: job.job_id, reason: "original_purged" }]);
  } finally { await f.db.close(); }
});

// ── Export ──────────────────────────────────────────────────────────────────────────────────────────────────────────

/** A full inbox for [uid]: every kind of row the export covers, through the paths that write them. Their ids. */
async function fullInbox(f, uid, tag) {
  ok(await f.consent(uid));
  ok(await f.setSettings(uid, { smart_filing: true, digest: true, retention_days: 90 }));
  ok(await f.call(uid, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ digest_time: "07:15", time_zone: "Europe/London" }) }));
  const key = ok(await f.register(uid, { label: `${tag} phone` }));
  await f.grant(uid);
  // Submitted and worked: a task, a model call and its spend.
  const sub = await f.submit(uid, [textItem(`${tag}: dinner at Da Enzo, 8pm`), textItem(`${tag}: a second note`), textItem(`${tag}: a third`)]);
  assert.equal(sub.ok, true, sub.message);
  const jobs = await f.claim("instant", 3);
  const mine = jobs.filter(j => j.owner_id === uid);
  await f.work(mine[0], { calls: [{ max: 5000, cost: 2000 }], status: "needs_review", charge: true });
  // A file import with its original, its extraction, an action, and one whose original is past retention.
  const file = await f.seedImport(uid, { kind: "file", status: "needs_review", content_hash: randomUUID().replace(/-/g, "").padEnd(64, "a"),
    source: { name: `${tag}.pdf` } });
  const att = await f.seedAttachment(file, { sidecar_text: `${tag} booking text` });
  const ext = await f.seedExtraction(file, { kind: "model", model: "claude-sonnet-5-5", domain: "booking", schema_version: "booking-v1", draft: { reference: `${tag}REF` } });
  const action = await f.seedAction(file, { kind: "trip.add_plans", payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "flight", title: `${tag} flight` }] } });
  const old = await f.seedImport(uid, { kind: "file", status: "filed", resolved_at: new Date().toISOString(), content_hash: randomUUID().replace(/-/g, "").padEnd(64, "b") });
  const oldAtt = await f.seedAttachment(old, { deleted_at: new Date().toISOString() }, { object: false });
  // Reconciliation: an entity, its version history and a keyed-hash reference.
  const [entity] = (await f.db.query("INSERT INTO inbox_entities(owner_id, kind, origin_import, origin_action) VALUES ($1, 'booking', $2, $3) RETURNING id",
    [uid, file.id, action.id])).rows;
  const refHash = randomUUID().replace(/-/g, "").padEnd(64, "c");
  await f.db.query("INSERT INTO inbox_entity_versions(owner_id, entity_id, import_id, relation, version, snapshot) VALUES ($1, $2, $3, 'origin', 1, $4)",
    [uid, entity.id, file.id, JSON.stringify({ v: 1, kind: "booking", provider: [`${tag} Air`], legs: [], price: null })]);
  await f.db.query("INSERT INTO inbox_entity_refs(owner_id, entity_id, ref_kind, ref_hash, import_id) VALUES ($1, $2, 'ref', $3, $4)", [uid, entity.id, refHash, file.id]);
  // Learned rules and their evidence.
  const [rule] = (await f.db.query(`INSERT INTO inbox_rules(owner_id, origin, domain, signal, value_key, label, outcome, counted_from)
    VALUES ($1, 'explicit', 'link', 'host', $2, $2, 'file', now()) RETURNING id`, [uid, `${tag.toLowerCase()}.example`])).rows;
  const [evidence] = (await f.db.query(`INSERT INTO inbox_rule_evidence(owner_id, action_id, kind, domain, signal, value_key, label, outcome, supports)
    VALUES ($1, $2, 'confirmed', 'link', 'host', $3, $3, 'file', true) RETURNING id`, [uid, action.id, `${tag.toLowerCase()}.example`])).rows;
  const note = ok(await f.svc("inbox_notify_record", { p_owner: uid, p_kind: "urgent", p_ref: { action_id: action.id, reason: "time_conflict" } }));
  const imports = (await f.db.query("SELECT id FROM inbox_imports WHERE owner_id = $1", [uid])).rows.map(r => r.id);
  return { key, file, att, ext, action, old, oldAtt, entity: entity.id, refHash, rule: rule.id, evidence: Number(evidence.id), note: note.id, imports,
    texts: [`${tag}: dinner at Da Enzo, 8pm`, `${tag} booking text`] };
}
/** Every page of [uid]'s export ([limit] imports a page). */
const exportAll = async (f, uid, limit = 2) => {
  const pages = [];
  let cursor = null;
  do {
    const page = ok(await f.call(uid, "inbox_export", { p_cursor: cursor, p_limit: limit }));
    pages.push(page);
    cursor = page.cursor;
    if (!page.more) break;
  } while (pages.length < 50);
  return pages;
};

test("export: the caller's own inbox, complete and page by page, with no other account's row and no secret", () => withFixture(async f => {
  await f.open();
  const mine = await fullInbox(f, owner, "Olive");
  const theirs = await fullInbox(f, other, "Xavi");
  const pages = await exportAll(f, owner);
  assert.ok(pages.length >= 2, "more than one page");
  assert.deepEqual(pages.map(p => p.account === null), [false, ...pages.slice(1).map(() => true)], "the account part comes once, first");
  assert.ok(pages.every(p => p.owner_id === owner && p.v === 1));
  const all = JSON.stringify(pages);
  const imports = pages.flatMap(p => p.imports);
  const ids = key => imports.flatMap(i => [].concat(i[key] ?? []).map(x => x.id));

  // Complete: every row of hers, in every table.
  assert.deepEqual(imports.map(i => i.import.id).sort(), [...mine.imports].sort());
  const db = async (sql, params = [owner]) => (await f.db.query(sql, params)).rows.map(r => typeof r.id === "string" ? r.id : Number(r.id)).sort();
  assert.deepEqual(ids("attachments").sort(), await db("SELECT id FROM inbox_attachments WHERE owner_id = $1"));
  assert.deepEqual(ids("extractions").sort(), await db("SELECT id FROM inbox_extractions WHERE owner_id = $1"));
  assert.deepEqual(ids("actions").sort(), await db("SELECT id FROM inbox_actions WHERE owner_id = $1"));
  const account = pages[0].account;
  assert.deepEqual([...ids("events"), ...account.events.map(e => e.id)].map(Number).sort((a, b) => a - b),
    (await f.db.query("SELECT id FROM inbox_events WHERE owner_id = $1 AND event <> 'export.requested' ORDER BY id", [owner])).rows.map(r => Number(r.id)));
  assert.deepEqual(imports.map(i => i.task?.id).filter(Boolean).sort(), await db("SELECT id FROM clearlist_ai_tasks WHERE user_id = $1"));
  assert.equal(imports.flatMap(i => i.calls).length, await count(f, "clearlist_ai_spend", "user_id = $1", [owner]));
  assert.deepEqual(account.capture_keys.map(k => k.id), [mine.key.key_id]);
  assert.deepEqual(account.rules.map(r => r.id), [mine.rule]);
  assert.deepEqual(account.rule_evidence.map(e => Number(e.id)), [mine.evidence]);
  assert.deepEqual(account.entities.map(e => [e.entity.id, e.versions.length, e.refs.map(r => r.ref_kind)]), [[mine.entity, 1, ["ref"]]]);
  assert.deepEqual(account.notifications.map(n => Number(n.id)), [mine.note]);
  assert.equal(account.plan_grants.length, 1);
  assert.deepEqual([account.settings.retention_days, account.settings_effective.consent.given, account.notify_prefs.digest_time], [90, true, "07:15"]);
  assert.deepEqual(account.counts, { imports: mine.imports.length, originals: 1 });
  for (const text of mine.texts) assert.ok(all.includes(text), text);
  // The retained original is listed for a signed link; the one past retention is in the history but not offered.
  assert.deepEqual(pages.flatMap(p => p.originals), [{ import_id: mine.file.id, attachment_id: mine.att.id, mime: "application/pdf", byte_size: 182311, page_count: 3 }]);
  assert.ok(ids("attachments").includes(mine.oldAtt.id));

  // Own data only, and no secret: nothing of Xavi's, no capture-key hash, no reference hash.
  for (const id of [other, theirs.file.id, theirs.att.id, theirs.action.id, theirs.entity, theirs.rule, theirs.key.key_id, ...theirs.imports, ...theirs.texts]) {
    assert.equal(all.includes(id), false, `leaked ${id}`);
  }
  assert.equal(all.includes("key_hash"), false);
  assert.equal(all.includes(mine.refHash), false);
  assert.equal(all.includes(theirs.refHash), false);
  // The first page is recorded, once per export.
  assert.equal(await count(f, "inbox_events", "owner_id = $1 AND event = 'export.requested'", [owner]), 1);
}));

test("export refusals: a bad cursor or limit, an account being deleted, anon, and the service role on the client RPC; the service twin is inbox-api's", () => withFixture(async f => {
  await f.seedImport(owner);
  for (const [cursor, limit] of [["yesterday", 25], ["2026-12-17T00:00:00.000000Z|nope", 25], [null, 0], [null, 101], [null, null]]) {
    assert.equal(invalid(await f.call(owner, "inbox_export", { p_cursor: cursor, p_limit: limit })), true, `${cursor} ${limit}`);
  }
  assert.equal((await f.call(pending, "inbox_export", {})).hint, "account_unavailable");
  await assert.rejects(f.as(null, "SELECT public.inbox_export()"), e => e.code === "42501");
  await assert.rejects(f.service("SELECT public.inbox_export()"), e => e.code === "42501");
  await assert.rejects(f.as(owner, "SELECT public.inbox_export_for($1)", [owner]), e => e.code === "42501");
  const twin = ok(await f.svc("inbox_export_for", { p_owner: owner }));
  assert.equal(twin.imports.length, 1);
  assert.equal((await f.svc("inbox_export_for", { p_owner: pending })).hint, "account_unavailable");
  // An empty inbox exports cleanly.
  const empty = ok(await f.call(editor, "inbox_export", {}));
  assert.deepEqual([empty.imports, empty.originals, empty.more, empty.cursor, empty.account.counts], [[], [], false, null, { imports: 0, originals: 0 }]);
}));

test("inbox-api export: one page with a signed link for each retained original under the caller's own prefix, cursor paging, and refusals", async () => {
  const f = await ingestFixture();
  try {
    const capture = async uid => {
      const pdf = PDF();
      const r = await f.post(uid, envelope([fileOf(pdf)]), { "file-0": pdf });
      assert.equal(r.res.status, 202, r.text);
      return r.json.imports[0].import_id;
    };
    const a = await capture(owner), b = await capture(owner), x = await capture(other);
    await f.post(owner, envelope([textItem("Just a note")]));
    f.client.storage.calls.length = 0;
    const first = await f.apiCall(owner, { op: "export", limit: 2 });
    assert.equal(first.res.status, 200, first.text);
    assert.equal(first.res.headers.get("Cache-Control"), "no-store");
    assert.deepEqual([first.json.v, first.json.more, first.json.imports.length, first.json.account !== null], [1, true, 2, true]);
    assert.deepEqual(first.json.originals.map(o => [o.import_id, o.expires_in, o.url.includes(`/${owner}/${o.import_id}/${o.attachment_id}`)]),
      [[a, EXPORT_URL_SECONDS, true], [b, EXPORT_URL_SECONDS, true]]);
    assert.ok(f.client.storage.calls.every(c => c[0] === "createSignedUrl" && c[2].startsWith(`${owner}/`) && c[3] === EXPORT_URL_SECONDS));
    const second = await f.apiCall(owner, { op: "export", cursor: first.json.cursor, limit: 2 });
    assert.equal(second.res.status, 200, second.text);
    assert.deepEqual([second.json.more, second.json.account, second.json.imports.map(i => i.import.kind), second.json.originals], [false, null, ["text"], []]);
    assert.equal(JSON.stringify([first.json, second.json]).includes(x), false, "nothing of Xavi's");
    // No link is ever logged.
    assert.equal(f.logs.some(l => l.includes("storage.test") || l.includes(owner)), false);
    for (const body of [{ op: "export", cursor: "nope" }, { op: "export", limit: 0 }, { op: "export", limit: 101 }, { op: "export", limit: "2" },
      { op: "export", extra: true }]) {
      const r = await f.apiCall(owner, body);
      assert.deepEqual([r.res.status, r.json.error], [400, "invalid_envelope"], JSON.stringify(body));
    }
    assert.equal((await f.apiCall(null, { op: "export" })).res.status, 401);
    // Storage down: a retryable 503, and nothing half-signed.
    f.client.storage.fail("createSignedUrl");
    const down = await f.apiCall(owner, { op: "export" });
    assert.deepEqual([down.res.status, down.json.error, down.json.retryable], [503, "unavailable", true]);
  } finally { await f.db.close(); }
});

// ── Account deletion ────────────────────────────────────────────────────────────────────────────────────────────────

test("account deletion leaves nothing: every inbox, rules, reconciliation, ledger, notification and purge row, and every object, goes; nobody else loses anything", () => withFixture(async f => {
  await f.open();
  const mine = await fullInbox(f, owner, "Olive");
  await fullInbox(f, other, "Xavi");
  await f.addBeta(owner, other);
  // A purge queue row of hers, and the object it names, still waiting for the worker.
  ok(await f.setSettings(owner, { retention_days: 0 }));
  await ended(f, owner, "filed");
  await purge(f, from(0, 1));
  assert.ok((await queued(f)).some(q => q.owner_id === owner));

  // Every public table that names an account (owner_id or user_id) and belongs to the inbox or its ledger.
  const tables = (await f.db.query(`SELECT DISTINCT c.table_name AS t, c.column_name AS col FROM information_schema.columns c
    JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE'
    WHERE c.table_schema = 'public' AND c.column_name IN ('owner_id', 'user_id')
      AND (c.table_name LIKE 'inbox\\_%' OR c.table_name LIKE 'clearlist\\_inbox\\_%' OR c.table_name LIKE 'clearlist\\_ai\\_%' OR c.table_name LIKE 'clearlist\\_plan\\_%')
    ORDER BY 1`)).rows;
  const KNOWN = ["clearlist_ai_spend", "clearlist_ai_tasks", "clearlist_inbox_beta_users", "clearlist_plan_grants", "inbox_actions",
    "inbox_attachments", "inbox_capture_keys", "inbox_entities", "inbox_entity_refs", "inbox_entity_versions", "inbox_events", "inbox_extractions",
    "inbox_imports", "inbox_notifications", "inbox_notify_prefs", "inbox_rule_evidence", "inbox_rules", "inbox_settings", "inbox_storage_purge"];
  for (const t of KNOWN) assert.ok(tables.some(r => r.t === t), t);
  const rowsOf = async uid => {
    const out = {};
    for (const { t, col } of tables) out[t] = await count(f, `public.${t}`, `${col} = $1`, [uid]);
    out.inbox_jobs = await count(f, "inbox_jobs j", "EXISTS (SELECT 1 FROM inbox_imports i WHERE i.id = j.import_id AND i.owner_id = $1)", [uid]);
    out.objects = await count(f, "storage.objects", "bucket_id = $1 AND starts_with(name, $2)", [BUCKET, `${uid}/`]);
    return out;
  };
  const before = await rowsOf(owner);
  for (const t of [...KNOWN, "inbox_jobs", "objects"]) assert.ok(before[t] > 0, `the world has a row of hers in ${t}`);
  const othersBefore = await rowsOf(other);
  const spend = (await f.db.query("SELECT id FROM clearlist_ai_spend WHERE user_id = $1", [owner])).rows.map(r => r.id);
  const jobs = (await f.db.query("SELECT j.id FROM inbox_jobs j JOIN inbox_imports i ON i.id = j.import_id WHERE i.owner_id = $1", [owner])).rows.map(r => r.id);

  // delete-account as deployed: her deletion starts, the Storage step removes her prefix (purge-queued objects included),
  // then the Auth delete cascades.
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')",
    [randomUUID().replace(/-/g, "").padEnd(64, "0"), owner]);
  const storage = storageClient(f);
  await supabaseDeletionStore(serviceClient(f, storage)).removeStorage(owner);
  assert.equal((await rowsOf(owner)).objects, 0);
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);

  assert.deepEqual(await rowsOf(owner), Object.fromEntries(Object.keys(before).map(k => [k, 0])));
  assert.equal(await count(f, "inbox_jobs", "id = ANY($1)", [jobs]), 0);
  // Her model calls stay for the global caps, with no account or task (no content is kept there).
  assert.deepEqual((await f.db.query("SELECT DISTINCT user_id, task_id FROM clearlist_ai_spend WHERE id = ANY($1)", [spend])).rows, [{ user_id: null, task_id: null }]);
  // The export, the purge and the candidates no longer know her; Xavi keeps everything.
  assert.deepEqual(await rowsOf(other), othersBefore);
  assert.equal((await f.svc("inbox_export_for", { p_owner: owner })).hint, "account_unavailable");
  assert.equal(mine.imports.length > 0, true);
}));
