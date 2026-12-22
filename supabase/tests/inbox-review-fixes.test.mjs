// The slice review's follow-ups (batch S1-15; docs/universal-inbox/SECURITY_REVIEW_S1.md and its "two known gaps",
// 20261218120000_inbox_s1_fixes): one regression test per finding fixed here, each of which fails on the code before its
// fix. The end-to-end cases (Free after 4, the consent resume, an amendment through reconcile) are in inbox-e2e.test.mjs.
// PGlite, no network, no secrets, no real model.
import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { createInboxApiHandler } from "../functions/inbox-api/handler.ts";
import { createWorkerHandler, ISOLATE_PASSES } from "../functions/inbox-worker/handler.ts";
import { fetchableLink, requestDomain as requestDomainOf } from "../functions/inbox-worker/pipeline.ts";
import { drainStoragePurge } from "../functions/_shared/inbox/purge.ts";
import { WorkerStore } from "../functions/inbox-worker/store.ts";
import { ORIGINAL_CACHE_CONTROL, supabaseInboxStorage } from "../functions/_shared/inbox/storage.ts";
import { holdsNul, rpcRefusal } from "../functions/_shared/inbox/submit.ts";
import { catalog, DESTINATIONS_VERSION, DISMISS_REVIEW_VERSION, envelope, other, owner, pending, queueFixture, REVIEWED_VERSION, UNIVERSAL_VERSION, UNIVERSAL_WIDENED, S1_FIX_INTERNAL, S1_FIX_TABLES, S1_FIXES_VERSION, textItem, tripAiFixture, urlItem }
  from "./inbox-fixture.mjs";
import { fileOf, ingestFixture, jwtOf, PDF } from "./inbox-ingest-harness.mjs";
import { captured, flightLd, pageWith, textOf, workerFixture } from "./inbox-worker-harness.mjs";
import { patch } from "./schema-fixture.mjs";

async function withQueue(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const refused = (r, code, hint) => r.ok === false && r.code === code && r.hint === hint;
const deferred = () => { let release; const promise = new Promise((r) => { release = r; }); return { promise, release }; };

// ---------------------------------------------------------------- the migration

test("the migration only adds, replaces functions in place and widens two checks; its two tables are service-only and its helper runs for nobody", async () => {
  const before = await tripAiFixture({ skip: [S1_FIXES_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION, DISMISS_REVIEW_VERSION] });
  const after = await tripAiFixture();
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    // Nothing the earlier files made is gone, but for the two kind checks on inbox_imports, replaced by wider ones (a body
    // the retention pass blanked, S1-15a): every row that passed the old ones passes the new.
    assert.deepEqual([...b].filter((k) => !a.has(k) && !UNIVERSAL_WIDENED.test(k)).sort(), [
      "con:inbox_imports:inbox_imports_text_kind:CHECK (((kind <> 'text'::text) OR (text_body IS NOT NULL)))",
      "con:inbox_imports:inbox_imports_url_kind:CHECK (((kind <> 'url'::text) OR (url IS NOT NULL)))"]);
    assert.ok([...a].some((k) => k.startsWith("con:inbox_imports:inbox_imports_text_kind:") && k.includes("body_purged_at IS NOT NULL")));
    assert.ok([...a].some((k) => k.startsWith("con:inbox_imports:inbox_imports_url_kind:") && k.includes("body_purged_at IS NOT NULL")));
    assert.doesNotMatch(patch(S1_FIXES_VERSION), /CREATE EXTENSION|\bDROP (TABLE|FUNCTION|INDEX|POLICY|TRIGGER)\b|\bTRUNCATE\b/i);
    // Every replaced function keeps its signature (CREATE OR REPLACE can't change one) and its single grantee.
    const execute = async (role, fn) => (await after.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
    for (const [fn, role] of [["inbox_submit_core(uuid,text,jsonb,jsonb,uuid)", "service_role"], ["inbox_sweep()", "service_role"],
      ["inbox_complete_job(uuid,uuid,text,boolean,text)", "service_role"], ["inbox_worker_load(uuid,uuid)", "service_role"],
      ["inbox_resolve_capture_key(text)", "service_role"], ["clearlist_inbox_resume_holds(uuid)", null]]) {
      assert.deepEqual([await execute("anon", fn), await execute("authenticated", fn), await execute("service_role", fn)],
        [false, false, role === "service_role"], fn);
    }
    for (const fn of S1_FIX_INTERNAL) assert.deepEqual([await execute("anon", fn), await execute("authenticated", fn), await execute("service_role", fn)], [false, false, false], fn);
    for (const table of S1_FIX_TABLES) {
      assert.equal((await after.db.query("SELECT relrowsecurity AS r FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].r, true, table);
      for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
        const has = async (role) => (await after.db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok;
        assert.deepEqual([await has("anon"), await has("authenticated"), await has("service_role")], [false, false, true], `${priv} ${table}`);
      }
      assert.equal((await after.db.query("SELECT count(*)::int AS n FROM pg_policies WHERE tablename = $1 AND permissive = 'RESTRICTIVE'", [table])).rows[0].n, 1);
    }
  } finally { await before.db.close(); await after.db.close(); }
});

// ---------------------------------------------------------------- S1-M2 and S1-L10: bounded worker passes

test("S1-M2: pass leases hold at most 2 instant passes and 1 of each batch mode, with a gap between starts; an ended or expired pass frees its slot", () => withQueue(async (f) => {
  const begin = (mode) => f.must("inbox_worker_pass_begin", { p_mode: mode });
  const end = (mode, token) => f.must("inbox_worker_pass_end", { p_mode: mode, p_token: token });
  await f.db.query("UPDATE clearlist_inbox_guards SET instant_gap_ms = 0, batch_submit_gap_s = 0, batch_poll_gap_s = 0");
  const [a, b, c] = [await begin("instant"), await begin("instant"), await begin("instant")];
  assert.deepEqual([a.started, b.started, c.started, c.reason], [true, true, false, "busy"]);
  const s1 = await begin("batch-submit");
  assert.deepEqual([s1.started, (await begin("batch-submit")).reason, (await begin("batch-poll")).started], [true, "busy", true]);
  assert.equal(await end("instant", a.token), true);
  assert.equal(await end("instant", a.token), false, "once");
  const d = await begin("instant");
  assert.equal(d.started, true, "an ended pass frees its slot");
  // A pass that died without ending frees its slot when its lease runs out.
  await f.db.query("UPDATE inbox_worker_passes SET leased_until = now() - interval '1 second' WHERE token = $1", [b.token]);
  assert.equal((await begin("instant")).started, true);
  // The gap: a start too soon after the last is refused as 'rate', with how long to wait.
  await f.db.query("UPDATE clearlist_inbox_guards SET instant_passes = 5, instant_gap_ms = 60000");
  const soon = await begin("instant");
  assert.deepEqual([soon.started, soon.reason], [false, "rate"]);
  assert.ok(soon.retry_after_ms > 50000 && soon.retry_after_ms <= 60000, String(soon.retry_after_ms));
  // Defaults, and nonsense refused.
  await f.db.query("UPDATE clearlist_inbox_guards SET instant_passes = DEFAULT, batch_passes = DEFAULT, instant_gap_ms = DEFAULT, batch_submit_gap_s = DEFAULT, batch_poll_gap_s = DEFAULT");
  assert.deepEqual((await f.db.query("SELECT instant_passes, batch_passes, instant_gap_ms, batch_submit_gap_s, batch_poll_gap_s, pass_lease_s FROM clearlist_inbox_guards")).rows,
    [{ instant_passes: 2, batch_passes: 1, instant_gap_ms: 1000, batch_submit_gap_s: 3600, batch_poll_gap_s: 60, pass_lease_s: 170 }]);
  assert.equal(refused(await f.svc("inbox_worker_pass_begin", { p_mode: "everything" }), "22023", "invalid_request"), true);
}));

test("S1-M2: a leaked secret can't start unlimited passes: past the leases the handler answers 202 started:false and runs nothing, and an isolate at its own limit doesn't even ask the database", async () => {
  const w = await workerFixture();
  try {
    await w.submitFixture(owner, "flight");
    // Passes that stay running until released: the sweep each pass starts with waits on a gate.
    const gate = deferred();
    const slow = Object.assign(Object.create(w.store), { sweep: async () => { await gate.promise; return {}; } });
    const isolate = () => {
      const started = [];
      const h = createWorkerHandler({ secret: "s3cret", worker: () => ({ ...w.deps(), store: slow }), background: (s) => { started.push(s()); } });
      const call = async (mode) => (await h(new Request("https://p.test/functions/v1/inbox-worker", { method: "POST",
        headers: { Authorization: "Bearer s3cret" }, body: JSON.stringify({ mode }) }))).json();
      return { call, started };
    };
    const begins = () => w.client.calls.filter(([fn]) => fn === "inbox_worker_pass_begin").length;
    const one = isolate(), two = isolate();
    await captured(async () => {
      assert.deepEqual([await one.call("instant"), await one.call("instant")].map((r) => r.started), [true, true]);
      assert.equal(ISOLATE_PASSES.instant, 2);
      const asked = begins();
      assert.deepEqual(await one.call("instant"), { v: 1, started: false, mode: "instant", reason: "busy" });
      assert.equal(begins(), asked, "the cheap reject: no database call");
      // Another isolate is bounded by the database's lease.
      assert.deepEqual(await two.call("instant"), { v: 1, started: false, mode: "instant", reason: "busy" });
      assert.equal(begins(), asked + 1);
      assert.equal((await two.call("batch-submit")).started, true);
      assert.equal((await one.call("batch-submit")).reason, "busy");
      assert.equal(one.started.length + two.started.length, 3, "only the three leased passes run");
      gate.release();
      await Promise.all([...one.started, ...two.started]);
      // The passes ended their leases: the next start is free.
      assert.equal((await two.call("instant")).started, true);
      await Promise.all(two.started);
    });
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM inbox_worker_passes WHERE ended_at IS NULL")).rows[0].n, 0);
  } finally { await w.db.close(); }
});

test("S1-L10: the sweep is single-flight (a second one answers skipped at once) and never waits on an owner's lock", () => withQueue(async (f) => {
  const def = (await f.db.query("SELECT pg_get_functiondef('public.inbox_sweep()'::regprocedure) AS d")).rows[0].d;
  assert.match(def, /IF NOT pg_try_advisory_xact_lock\(hashtextextended\('inbox-sweep', 0\)\) THEN\s+RETURN jsonb_build_object\([^)]*'skipped', true\)/);
  assert.match(def, /CONTINUE WHEN NOT pg_try_advisory_xact_lock\(hashtextextended\('clearlist-ai-tasks:' \|\| v_owner::text, 0\)\)/);
  // Uncontended (PGlite has one connection; staging exercises two), it answers as before.
  assert.deepEqual(await f.sweep(), { requeued: 0, dead: 0, released: 0, expired: 0, resumed: 0 });
}));

// ---------------------------------------------------------------- S1-M5: action-less imports end and can be dismissed

test("S1-M5: an import that ended without an action gets a deadline and the owner can dismiss it; one with live actions or a running job can't be", () => withQueue(async (f) => {
  await f.open();
  await f.setSettings(owner, { retention_days: 90 });
  const days = (row) => (Date.parse(row.retain_until) - Date.now()) / 86400000;
  const seeded = {};
  for (const status of ["consent_held", "quota_held", "failed", "duplicate", "needs_review"]) seeded[status] = await f.seedImport(owner, { status, text_body: `${status} ${randomUUID()}` });
  // The trigger gives each its deadline: a hold quota_hold_days (45), an ended one the owner's retention_days (90).
  const rows = Object.fromEntries(await Promise.all(Object.entries(seeded).map(async ([s, i]) => [s, await f.importRow(i.id)])));
  for (const s of ["consent_held", "quota_held"]) assert.ok(days(rows[s]) > 44.99 && days(rows[s]) <= 45, s);
  for (const s of ["failed", "duplicate"]) assert.ok(days(rows[s]) > 89.99 && days(rows[s]) <= 90, s);
  assert.equal(rows.needs_review.retain_until, null);
  // A hold that resumes loses its deadline.
  await f.db.query("UPDATE inbox_imports SET status = 'queued' WHERE id = $1", [seeded.quota_held.id]);
  assert.equal((await f.importRow(seeded.quota_held.id)).retain_until, null);
  await f.db.query("UPDATE inbox_imports SET status = 'quota_held' WHERE id = $1", [seeded.quota_held.id]);

  const dismiss = (uid, id) => f.call(uid, "inbox_dismiss_import", { p_import: id });
  const unresolvedBefore = (await f.call(owner, "inbox_state")).data.unresolved;
  for (const s of ["consent_held", "quota_held", "failed", "duplicate"]) {
    const r = await dismiss(owner, seeded[s].id);
    assert.equal(r.ok, true, `${s}: ${r.message}`);
    assert.deepEqual([r.data.import.status, r.data.import.retain_until], ["dismissed", null], s);
    assert.ok(r.data.import.resolved_at, `${s}: retention counts from here`);
    assert.equal((await dismiss(owner, seeded[s].id)).data.import.status, "dismissed", `${s}: again, the same`);
  }
  assert.equal((await f.call(owner, "inbox_state")).data.unresolved, unresolvedBefore - 3, "the three unresolved ones leave the badge");
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_events WHERE event = 'import.dismissed' AND actor = 'user'")).rows[0].n, 4);
  // One that waits for review with nothing proposed can go too (20270102100000; inbox-dismiss.test.mjs has every state).
  assert.equal((await dismiss(owner, seeded.needs_review.id)).data.import.status, "dismissed");
  // Refused: a live action, a running job, someone else's, no session, a deleting account.
  const withAction = await f.seedImport(owner, { status: "failed", text_body: "had an action" });
  await f.seedExtraction(withAction);
  await f.seedAction(withAction, { state: "proposed" });
  assert.equal(refused(await dismiss(owner, withAction.id), "P0001", "invalid_state"), true);
  const [running] = (await f.submit(owner, [textItem("Being read")])).data.imports;
  await f.db.query("UPDATE inbox_imports SET status = 'failed' WHERE id = $1", [running.import_id]);
  assert.equal(refused(await dismiss(owner, running.import_id), "P0001", "invalid_state"), true, "its job is still pending");
  const theirs = await f.seedImport(other, { status: "failed" });
  assert.equal(refused(await dismiss(owner, theirs.id), "P0002", "not_found"), true);
  assert.equal(refused(await dismiss(owner, randomUUID()), "P0002", "not_found"), true);
  assert.equal(refused(await dismiss(pending, theirs.id), "42501", "account_unavailable"), true);
  await assert.rejects(f.as(null, "SELECT public.inbox_dismiss_import($1)", [theirs.id]), (e) => e.code === "42501");
  assert.equal((await f.importRow(theirs.id)).status, "failed");
}));

// ---------------------------------------------------------------- the known gaps

test("Gap 1: inbox_resume_consent_held queues only the caller's consent holds, once, and only after consent", () => withQueue(async (f) => {
  await f.open();
  const held = await f.seedImport(owner, { status: "consent_held", lane: "overnight", text_body: "Held receipt" });
  const theirs = await f.seedImport(other, { status: "consent_held", text_body: "Their held receipt" });
  const resume = (uid) => f.call(uid, "inbox_resume_consent_held");
  assert.equal(refused(await resume(owner), "P0001", "consent_required"), true, "consenting comes first");
  await f.consent(owner);
  const r = await resume(owner);
  assert.equal(r.ok, true, r.message);
  assert.equal(r.data.resumed, 1);
  const row = await f.importRow(held.id);
  assert.deepEqual([row.status, row.lane, row.retain_until, row.last_error], ["queued", "overnight", null, null]);
  assert.deepEqual((await f.jobsOf(held.id)).map((j) => [j.state, j.lane, j.task_id]), [["pending", "overnight", null]], "a job, and no task until the model is needed");
  assert.equal((await resume(owner)).data.resumed, 0, "idempotent");
  assert.equal((await f.jobsOf(held.id)).length, 1);
  assert.equal((await f.importRow(theirs.id)).status, "consent_held", "never another account's");
  assert.equal(refused(await resume(pending), "42501", "account_unavailable"), true);
}));

test("Gap 2: inbox_reserve_for_job reserves once under the lease, holds the import when the month is used, and never twice", () => withQueue(async (f) => {
  await f.open();
  const imports = await f.submitTexts(owner, 5);
  assert.deepEqual(await f.tasks(owner), [], "nothing reserved at submit");
  const jobs = await f.claim("instant", 5);
  const first = await f.reserveJob(jobs[0]);
  assert.deepEqual([first.reserved, first.existing, first.moved, first.lane], [true, false, false, "instant"]);
  const again = await f.reserveJob(jobs[0]);
  assert.deepEqual([again.reserved, again.existing, again.task_id], [true, true, first.task_id], "a rerun finds the same task");
  assert.equal((await f.jobsOf(imports[0].import_id))[0].task_id, first.task_id);
  for (const job of jobs.slice(1, 4)) await f.reserveJob(job);
  const fifth = await f.reserveJob(jobs[4]);
  assert.deepEqual([fifth.reserved, fifth.reason], [false, "quota_exhausted"]);
  assert.deepEqual((await f.jobsOf(jobs[4].import_id)).map((j) => [j.state, j.task_id, j.lease_token]), [["done", null, null]]);
  assert.equal((await f.tasks(owner)).length, 4);
  // A late worker can't reserve; nor can anything without the lease.
  assert.equal(refused(await f.svc("inbox_reserve_for_job", { p_job: jobs[0].job_id, p_token: randomUUID() }), "P0001", "stale_lease"), true);
  assert.equal(refused(await f.svc("inbox_reserve_for_job", { p_job: jobs[4].job_id, p_token: jobs[4].lease_token }), "P0001", "stale_lease"), true);
  // A model call still needs the reservation: a job's own id is no task.
  assert.equal((await f.begin(jobs[4].job_id, 1)).data.reason, "task_not_reserved");
}));

// ---------------------------------------------------------------- lows

test("S1-L1: the worker's first fetch goes through normalizeLink: no userinfo, no other port, no one-word host, http upgraded", async () => {
  assert.equal(fetchableLink("http://user:pw@example.com:8080/a"), null);
  assert.equal(fetchableLink("https://example.com:8443/a"), null);
  assert.equal(fetchableLink("https://intranet/a"), null);
  assert.equal(fetchableLink("https://printer.internal/a"), null);
  assert.equal(fetchableLink("http://Example.COM/Path?q=1"), "https://example.com/Path?q=1");
  const w = await workerFixture();
  try {
    const fetched = [];
    const deps = (over) => w.deps({ fetchPage: async (url) => { fetched.push(url); return null; }, ...over });
    const bad = await w.submitUrl(owner, "http://user:pw@example.com:8080/a");
    const plain = await w.submitUrl(owner, "http://Example.COM/menu");
    await w.run(deps());
    assert.deepEqual(fetched, ["https://example.com/menu"], "the unsafe one is never fetched; the plain one only as https");
    // Both still keep their URL for review.
    for (const e of [bad, plain]) assert.equal((await w.actions(e.import_id))[0].kind, "list.add_link");
  } finally { await w.db.close(); }
});

test("S1-L2: a replay no longer kicks the worker; storing a missing original still does; the API's kick throttle holds across isolates", async () => {
  const f = await ingestFixture();
  try {
    const env = envelope([textItem("Kick me once")]);
    await f.post(owner, env);
    for (let i = 0; i < 5; i++) assert.equal((await f.post(owner, env)).res.status, 200);
    assert.equal(f.kicks.count, 1, "one capture, five replays, one kick");
    // The API's throttle: a second isolate (another handler instance) refuses the same user within the interval.
    const api = (handler, uid) => f.run(() => handler(new Request("https://p.test/functions/v1/inbox-api", { method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${jwtOf(uid)}` }, body: JSON.stringify({ op: "kick" }) })));
    const [one, two] = [createInboxApiHandler(f.deps), createInboxApiHandler(f.deps)];
    assert.equal((await api(one, owner)).status, 202);
    const other_ = await api(two, owner);
    assert.equal(other_.status, 429);
    assert.ok(Number(other_.headers.get("Retry-After")) >= 1);
    assert.equal((await api(two, other)).status, 202, "per user");
    assert.equal(f.kicks.count, 3);
    // Once the interval has passed, it may kick again.
    await f.db.query("UPDATE inbox_events SET created_at = created_at - interval '11 seconds' WHERE event = 'worker.kicked'");
    assert.equal((await api(two, owner)).status, 202);
  } finally { await f.db.close(); }
});

test("S1-L3: originals are stored with Cache-Control max-age=0, so a signed URL's response isn't cached for an hour", async () => {
  const f = await ingestFixture();
  try {
    const pdf = PDF();
    const r = await f.post(owner, envelope([fileOf(pdf)]), { "file-0": pdf });
    assert.equal(r.res.status, 202, r.text);
    const [att] = await f.service("SELECT object_path FROM inbox_attachments");
    assert.equal(ORIGINAL_CACHE_CONTROL, "0");
    assert.deepEqual(f.client.storage.uploadOptions.get(`inbox-private/${att.object_path}`), { contentType: "application/pdf", upsert: false, cacheControl: "0" });
    // The adapter passes it on whatever the caller.
    const seen = [];
    const store = supabaseInboxStorage({ from: () => ({ upload: async (path, body, options) => { seen.push(options); return { data: {}, error: null }; } }) });
    await store.upload("a/b/c", new Uint8Array([1]), "image/png");
    assert.deepEqual(seen, [{ contentType: "image/png", upsert: false, cacheControl: "0" }]);
  } finally { await f.db.close(); }
});

test("an original that isn't stored yet is stored: Storage answers 400, not 404, for an object that isn't there", async () => {
  // storage-js's `exists` as it answers against the live project: false together with the error it got.
  const answers = (r) => supabaseInboxStorage({ from: () => ({ exists: async () => r }) }).exists("a/b/c");
  for (const status of [400, 404]) assert.equal(await answers({ data: false, error: { status, message: "{}" } }), false, `${status}`);
  assert.equal(await answers({ data: true, error: null }), true);
  // Anything else is no answer, and must not be taken for "not there".
  await assert.rejects(answers({ data: null, error: { status: 500 } }), { name: "StorageUnavailable" });
  await assert.rejects(answers({ data: null, error: { status: 403 } }), { name: "StorageUnavailable" });
});

test("S1-L11: a device's decision between the worker's write and its completion is kept: the import follows its live actions", () => withQueue(async (f) => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Decided in between")])).data.imports;
  const [job] = await f.claim();
  const written = await f.must("inbox_worker_write", { p_job: job.job_id, p_token: job.lease_token,
    p_extraction: { kind: "det", schema_version: "inbox-schemas-v2", domain: "link", draft: { title: "x" } },
    p_actions: [{ ordinal: 0, kind: "list.add_link", payload: { new_ids: { item: randomUUID() }, url: "https://example.test/" }, match: {}, question: null,
      policy: "review", state: "proposed" }], p_domain: "link" });
  const [action] = written.actions;
  // The device dismisses it while the import is still processing (inbox_refresh_import leaves a processing import alone).
  const version = (await f.db.query("SELECT version FROM inbox_actions WHERE id = $1", [action.id])).rows[0].version;
  assert.equal((await f.call(owner, "inbox_decide", { p_action: action.id, p_decision: "dismiss", p_version: version })).ok, true);
  assert.equal((await f.importRow(imp.import_id)).status, "processing");
  const done = await f.complete(job.job_id, job.lease_token, "needs_review");
  assert.equal(done.data.status, "dismissed");
  const row = await f.importRow(imp.import_id);
  assert.deepEqual([row.status, row.resolved_at !== null], ["dismissed", true], "not overwritten with needs_review");
  assert.equal((await f.call(owner, "inbox_state")).data.unresolved, 0);
}));

test("S1-L12: inbox-api asks for the caller's original only: another account's import is refused before Storage is touched", async () => {
  const f = await ingestFixture();
  try {
    const pdf = PDF();
    const r = await f.post(owner, envelope([fileOf(pdf)]), { "file-0": pdf });
    const id = r.json.imports[0].import_id;
    f.client.storage.calls.length = 0;
    const theirs = await f.apiCall(other, { op: "original", import_id: id });
    assert.equal(theirs.res.status, 404);
    assert.deepEqual(f.client.storage.calls, [], "no signed URL was even attempted");
    assert.equal(await f.serviceCall("inbox_import_original", { p_owner: other, p_import: id }), null);
    assert.equal((await f.serviceCall("inbox_import_original", { p_owner: owner, p_import: id })).mime, "application/pdf");
    assert.equal((await f.apiCall(owner, { op: "original", import_id: id })).res.status, 200);
  } finally { await f.db.close(); }
});

test("S1-L13: a capture holding U+0000 is refused as invalid (400, not retryable), never a 503 the client retries for a day", async () => {
  const f = await ingestFixture();
  try {
    for (const env of [envelope([textItem("before\u0000after")]), envelope([urlItem("https://example.test/")], { source: { title: "t\u0000" } })]) {
      const r = await f.post(owner, env);
      assert.equal(r.res.status, 400, r.text);
      assert.deepEqual([r.json.error, r.json.retryable], ["invalid_envelope", false]);
    }
    assert.equal(await f.count("inbox_imports"), 0);
    assert.equal(holdsNul({ a: [{ b: "x\u0000" }] }), true);
    assert.equal(holdsNul({ "k\u0000": 1 }), true);
    assert.equal(holdsNul({ a: ["fine"] }), false);
    // Should the database ever be handed one, it is the request's fault, not an outage.
    assert.equal(rpcRefusal({ code: "22P05", message: "unsupported Unicode escape sequence" }).status, 400);
  } finally { await f.db.close(); }
});

test("S1-L15: a capture key unused for 90 days stops working, and one key starts at most its day's AI tasks; the rest wait for tomorrow", async () => {
  const f = await ingestFixture();
  try {
    const resolved = async (token) => (await f.service("SELECT * FROM public.inbox_resolve_capture_key($1)", [token])).length === 1;
    const idle = await f.keyFor(owner, { last_used_at: new Date(Date.now() - 91 * 86400e3).toISOString() });
    const unused = await f.keyFor(owner, { created_at: new Date(Date.now() - 91 * 86400e3).toISOString() });
    const recent = await f.keyFor(owner, { created_at: new Date(Date.now() - 200 * 86400e3).toISOString(), last_used_at: new Date(Date.now() - 89 * 86400e3).toISOString() });
    assert.deepEqual([await resolved(idle.token), await resolved(unused.token), await resolved(recent.token)], [false, false, true]);
    assert.equal((await f.post({ key: idle.token }, envelope([textItem("x")]))).res.status, 401);

    // The day's cap, per key: 2 here. The third AI item from the key waits for the next UTC day, holding no task.
    await f.db.query("UPDATE clearlist_inbox_guards SET key_daily_tasks = 2");
    await f.grant(owner);
    const key = await f.keyFor(owner);
    const viaKey = [];
    for (let i = 0; i < 3; i++) viaKey.push((await f.post({ key: key.token }, envelope([textItem(`Key item ${i}`)]))).json.imports[0]);
    const viaJwt = (await f.post(owner, envelope([textItem("From the app")]))).json.imports[0];
    const answers = [];
    for (const job of await f.claim("instant", 10)) answers.push([job.import_id, await f.reserveJob(job)]);
    const by = Object.fromEntries(answers);
    assert.deepEqual(viaKey.map((i) => by[i.import_id].reserved), [true, true, false]);
    const capped = by[viaKey[2].import_id];
    assert.deepEqual([capped.deferred, capped.reason], [true, "key_daily_cap"]);
    const [job] = await f.jobsOf(viaKey[2].import_id);
    assert.deepEqual([job.state, job.task_id, job.attempts, job.last_error], ["pending", null, 0, "key_daily_cap"]);
    const tomorrow = new Date(); tomorrow.setUTCHours(24, 0, 0, 0);
    assert.equal(new Date(job.run_after).getTime(), tomorrow.getTime());
    assert.equal((await f.importRow(viaKey[2].import_id)).status, "queued");
    assert.equal(by[viaJwt.import_id].reserved, true, "the owner's own app is not capped by a key");
    // The sweep's resume of a hold respects the cap too.
    const held = await f.seedImport(owner, { status: "quota_held", capture_key_id: key.id, text_body: "Held via key" });
    await f.sweep();
    assert.equal((await f.importRow(held.id)).status, "quota_held");
  } finally { await f.db.close(); }
});

// ---------------------------------------------------------------- reconciliation in the worker (CONTRACT §15)

/** The original booking (JSON-LD, no model) processed and applied by the device; its action. */
async function appliedBooking(w) {
  w.pages.set("https://airline.example/original", pageWith([flightLd]));
  const e = await w.submitUrl(owner, "https://airline.example/original");
  await w.run();
  const [action] = await w.actions(e.import_id);
  await w.db.query("UPDATE inbox_actions SET state = 'applied' WHERE id = $1", [action.id]);
  await w.db.query("UPDATE inbox_imports SET status = 'filed', resolved_at = now() WHERE id = $1", [e.import_id]);
  return { e, action };
}
const CANCELLATION = [
  "Skylark Air",
  "Your booking has been cancelled.",
  "Booking reference: QX7RTZ",
  "Flight SK 214 from London Gatwick to Lisbon on 12 January 2027 will not take place.",
].join("\n");

test("reconcile before the paid step: a cancellation the rules can read is proposed for review with no model call and no task", async () => {
  const w = await workerFixture();
  try {
    const { action } = await appliedBooking(w);
    const e = await w.submitText(owner, CANCELLATION);
    const s = await w.run();
    assert.equal(s.completed, 1);
    assert.equal(w.model.sends.length + w.model.counts, 0, "read by rules");
    assert.equal(await w.taskOf(e.import_id), undefined, "no task");
    const [act] = await w.actions(e.import_id);
    assert.deepEqual([act.kind, act.state, act.policy, act.payload.target.action], ["trip.cancel_plans", "proposed", "review", action.id]);
    assert.equal(act.match.reconcile.outcome, "cancellation");
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    const history = await w.call(owner, "inbox_entity_history", { p_import: e.import_id });
    assert.deepEqual(history.data.versions.map((v) => [v.relation, v.action_id]), [["origin", action.id], ["cancels", act.id]]);
  } finally { await w.db.close(); }
});

test("reconcile before the paid step: the same text delivered again is a repeat, settled with no model call", async () => {
  const w = await workerFixture();
  try {
    const first = await w.submitFixture(owner, "receipt");
    await w.run();
    assert.equal(w.model.sends.length, 1);
    // The same e-mail from another app: other bytes (so the submit core can't tell), the same text.
    const again = await w.submitText(owner, textOf("receipt").replace(/\n/g, "\r\n"));
    await w.run();
    assert.equal(w.model.sends.length, 1, "no second read");
    const row = await w.importRow(again.import_id);
    assert.deepEqual([row.status, row.duplicate_of], ["duplicate", first.import_id]);
    assert.deepEqual([(await w.actions(again.import_id)).length, await w.taskOf(again.import_id)], [0, undefined]);
  } finally { await w.db.close(); }
});

test("reconcile after the paid step: another import moving the entity first fails the attempt as retryable with nothing written; the rerun reconciles again", async () => {
  const w = await workerFixture();
  try {
    await appliedBooking(w);
    const amended = { ...flightLd, reservationFor: { ...flightLd.reservationFor, departureTime: "2027-01-12T09:10:00+00:00", arrivalTime: "2027-01-12T12:30:00+00:00" } };
    w.pages.set("https://airline.example/amended", pageWith([amended]));
    const e = await w.submitUrl(owner, "https://airline.example/amended");
    let left = 1;
    const stale = new WorkerStore({ rpc: async (name, args) => name === "inbox_reconcile_record" && left > 0
      ? (left--, { data: null, error: { code: "P0001", message: "The inbox entity has changed", hint: "stale_entity", details: "{\"version\":2}" } })
      : w.client.rpc(name, args) });
    const s = await w.run({ store: stale });
    assert.deepEqual([s.retried, s.completed], [1, 0]);
    const job = await w.job(e.import_id);
    assert.deepEqual([job.state, job.last_error], ["pending", "stale_entity"]);
    assert.deepEqual(await w.actions(e.import_id), [], "the version move is recorded before anything is written");
    await w.ready(e.import_id);
    assert.equal((await w.run()).completed, 1);
    const [act] = await w.actions(e.import_id);
    assert.equal(act.kind, "trip.update_plans");
  } finally { await w.db.close(); }
});

// ---------------------------------------------------------------- after S2-12 (the lead's S1-15a items)

test("pause:<domain> (CONTRACT §16.1): the policy sends a paused domain to review ('domain_paused'), and the worker sends it no model request", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const gates = { thresholdMet: true };
    // Every gate open: a JSON-LD booking would file by itself (inbox-pipeline's baseline). Paused, it waits for a person.
    await w.setFlag("pause:booking", "on");
    w.pages.set("https://airline.example/paused", pageWith([flightLd]));
    const booking = await w.submitUrl(owner, "https://airline.example/paused");
    await w.run(gates);
    const [act] = await w.actions(booking.import_id);
    assert.deepEqual([act.state, act.policy], ["proposed", "review"]);
    assert.ok(act.match.policy_reasons.includes("domain_paused"), JSON.stringify(act.match.policy_reasons));
    // A paused domain that needs the model: no extraction request, no task, nothing charged; a person decides.
    await w.setFlag("pause:receipt", "on");
    const receipt = await w.submitFixture(owner, "receipt");
    await w.run(gates);
    assert.equal(w.model.sends.filter((b) => requestDomainOf(b) === "receipt").length, 0, "no receipt extraction was asked for");
    const row = await w.importRow(receipt.import_id);
    assert.deepEqual([row.status, row.last_error, row.domain], ["needs_review", "domain_paused", "receipt"]);
    assert.deepEqual(await w.actions(receipt.import_id), []);
    assert.equal(w.model.sends.filter((b) => requestDomainOf(b) !== null).length, 0);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 0, "nothing charged");
    // Unpaused, the same kind of item is read as before.
    await w.setFlag("pause:receipt", "off");
    const again = await w.submitText(owner, `${textOf("receipt")}\nThank you.`);
    await w.run(gates);
    assert.equal((await w.actions(again.import_id))[0]?.kind, "receipt.create");
  } finally { await w.db.close(); }
});

test("retention's storage half runs in the worker: an instant pass removes the queued objects (claim, remove, done), and the kick wakes it for them", async () => {
  const w = await workerFixture();
  try {
    await w.setSettings(owner, { retention_days: 0 });
    const imp = await w.seedImport(owner, { kind: "file", status: "filed", resolved_at: new Date(Date.now() - 3600e3).toISOString(),
      content_hash: "c".repeat(64) });
    const att = await w.seedAttachment(imp);
    assert.equal((await w.db.query("SELECT public.clearlist_inbox_retention_purge(now()) AS r")).rows[0].r.originals, 1);
    assert.deepEqual((await w.db.query("SELECT object_path FROM inbox_storage_purge")).rows.map((r) => r.object_path), [att.object_path]);
    // The kick asks for an instant pass for the queue alone (no job waiting).
    await w.db.exec(`CREATE SCHEMA net; CREATE TABLE net.calls (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, body jsonb);
      CREATE FUNCTION net.http_post(url text, body jsonb DEFAULT '{}', params jsonb DEFAULT '{}', headers jsonb DEFAULT '{}', timeout_milliseconds integer DEFAULT 5000)
      RETURNS bigint LANGUAGE sql AS $$ INSERT INTO net.calls(body) VALUES (body) RETURNING id $$;
      CREATE SCHEMA vault; CREATE TABLE vault.decrypted_secrets (name text, decrypted_secret text);
      INSERT INTO vault.decrypted_secrets VALUES ('inbox_worker_url', 'https://project.test/functions/v1/inbox-worker'), ('inbox_worker_secret', 's3cret');`);
    assert.notEqual((await w.db.query("SELECT public.clearlist_inbox_kick('instant') AS r")).rows[0].r, null);
    // The pass drains it through the Storage API.
    const s = await w.run({ purge: () => drainStoragePurge(w.client, w.client.storage) });
    assert.equal(s.claimed, 0);
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM storage.objects WHERE name = $1", [att.object_path])).rows[0].n, 0, "the bytes are gone");
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM inbox_storage_purge")).rows[0].n, 0);
    assert.ok(w.logs.some((l) => l.event === "purge" && l.removed === 1), JSON.stringify(w.logs));
    assert.equal((await w.db.query("SELECT public.clearlist_inbox_kick('instant') AS r")).rows[0].r, null, "nothing left to wake it for");
  } finally { await w.db.close(); }
});

test("text retention: a text or URL import's body follows retention_days like an original; the row stays, minimal; a requeue can't read it again", () => withQueue(async (f) => {
  await f.open();
  await f.setSettings(owner, { retention_days: 30 });
  const old = new Date(Date.now() - 31 * 86400e3).toISOString();
  const text = await f.seedImport(owner, { status: "filed", resolved_at: old, text_body: "Dinner at Da Enzo, 8pm, table for 2",
    source: { time_zone: "Europe/London", locale: "en_GB", source_title: "Mail", source_url: "https://mail.example/msg/1" } });
  const url = await f.seedImport(owner, { kind: "url", status: "dismissed", resolved_at: old, url: "https://blog.example/private?token=abc",
    content_hash: "d".repeat(64), source: { title: "A private page" } });
  const recent = await f.seedImport(owner, { status: "filed", resolved_at: new Date().toISOString(), text_body: "Kept a while" });
  const review = await f.seedImport(owner, { status: "needs_review", text_body: "Waiting on a person" });
  const r = await f.must("inbox_retention_purge");
  assert.equal(r.bodies, 2);
  const [t, u] = [await f.importRow(text.id), await f.importRow(url.id)];
  assert.deepEqual([t.text_body, t.url, t.source, t.status, t.content_hash], [null, null, { time_zone: "Europe/London", locale: "en_GB" }, "filed", text.content_hash]);
  assert.deepEqual([u.url, u.source, u.status], [null, {}, "dismissed"]);
  assert.ok(t.body_purged_at && u.body_purged_at);
  assert.equal((await f.importRow(recent.id)).text_body, "Kept a while", "30 days from when it ended");
  assert.equal((await f.importRow(review.id)).text_body, "Waiting on a person", "in review: kept");
  assert.deepEqual((await f.db.query("SELECT detail FROM inbox_events WHERE import_id = $1 AND event = 'body.deleted'", [text.id])).rows, [{ detail: { retention_days: 30 } }]);
  assert.equal((await f.must("inbox_retention_purge")).bodies, 0, "idempotent");
  // The device sees the row without its text.
  const seen = (await f.call(owner, "inbox_state")).data.imports.find((i) => i.id === text.id);
  assert.deepEqual([seen.text_preview, seen.url], [null, null]);
  // The kind checks still hold for everything else: a text import with no body and no purge is refused.
  await assert.rejects(f.seedImport(owner, { text_body: null, content_hash: "e".repeat(64) }), (e) => e.code === "23514");
}));

test("text retention: a dead-lettered text import whose body went is never read again, even when an operator requeues it", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitText(owner, "A note that failed");
    const [job] = await w.claim();
    await w.fail(job.job_id, job.lease_token, "provider_4xx", false);
    await w.setSettings(owner, { retention_days: 0 });
    await w.db.query("UPDATE inbox_imports SET updated_at = now() - interval '1 hour' WHERE id = $1", [e.import_id]);
    assert.equal((await w.must("inbox_retention_purge")).bodies, 1);
    const out = await w.must("inbox_requeue_dead", { p_jobs: [job.job_id], p_actor: "ops", p_reason: "provider_fixed" });
    assert.equal(out.requeued.length, 1);
    const s = await w.run();
    assert.deepEqual([s.dead, w.model.sends.length + w.model.counts], [1, 0]);
    const row = await w.importRow(e.import_id);
    assert.deepEqual([row.status, row.last_error], ["failed", "body_purged"]);
  } finally { await w.db.close(); }
});
