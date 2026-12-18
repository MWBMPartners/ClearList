// Smart Inbox loose ends (batch S2-20, 20261218120200_inbox_loose_ends): one regression test per item that is SQL or
// worker code; each fails on the code before its fix. PGlite, no network, no secrets, no real model.
import assert from "node:assert/strict";
import test from "node:test";
import { envelope, owner, queueFixture, textItem } from "./inbox-fixture.mjs";
import { handlerFor, workerFixture } from "./inbox-worker-harness.mjs";

async function withQueue(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}

// ---------------------------------------------------------------- 1. rules learn from shared pages

test("a decision on an item captured from a shared page teaches the page's host (the import keeps it as source_url)", () => withQueue(async f => {
  await f.open();
  const page = "https://www.easyjet.com/en/booking/ABC123";
  const r = await f.submit(owner, envelope([textItem("Your flight LGW to BCN")], { source: { url: page, title: "Booking" } }));
  assert.equal(r.ok, true, r.message);
  const imp = await f.importRow(r.data.imports[0].import_id);
  assert.equal(imp.source.source_url, page, "the submit core stores the envelope's source.url as source_url");
  assert.equal(imp.source.url, undefined);

  await f.seedExtraction(imp);
  const action = await f.seedAction(imp, { kind: "trip.add_plans", state: "proposed",
    payload: { new_ids: { plans: ["8a1e4a7e-0000-4000-8000-000000000001"] }, plans: [{ kind: "flight", title: "LGW to BCN" }] } });
  assert.equal((await f.db.query("SELECT public.inbox_record_rule_evidence($1, 'confirmed') AS n", [action.id])).rows[0].n, 1);
  const evidence = (await f.db.query("SELECT domain, signal, value_key, outcome FROM inbox_rule_evidence WHERE owner_id = $1", [owner])).rows;
  assert.deepEqual(evidence, [{ domain: "booking", signal: "host", value_key: "easyjet.com", outcome: "file" }]);

  // "Always do this" from the same action derives the same host scope.
  const made = await f.as(owner, "SELECT public.inbox_rule_from_action($1, 'file', '{}'::jsonb) AS r", [action.id]);
  assert.deepEqual([made[0].r.rule.signal, made[0].r.rule.label], ["host", "easyjet.com"]);
}));

// ---------------------------------------------------------------- 3. a lazy requeue

test("requeueing a dead job reserves no task; the worker reserves just before its first model call", () => withQueue(async f => {
  await f.open();
  const r = await f.submit(owner, [textItem("Dies")]);
  assert.equal(r.ok, true, r.message);
  const [dead] = await f.claim("instant", 1);
  await f.reserveJob(dead);
  await f.fail(dead.job_id, dead.lease_token, "provider_4xx", false);
  const tasksBefore = (await f.tasks(owner)).length;
  const out = (await f.svc("inbox_requeue_dead", { p_jobs: [dead.job_id], p_actor: "ops", p_reason: "provider_fixed" })).data;
  assert.deepEqual(out.requeued.map(x => x.job_id), [dead.job_id]);
  const [job] = await f.jobsOf(dead.import_id);
  assert.deepEqual([job.state, job.task_id, job.attempts], ["pending", null, 0], "no task is attached");
  assert.equal((await f.tasks(owner)).filter(t => t.state === "reserved").length, 0, "nothing is reserved");
  assert.equal((await f.tasks(owner)).length, tasksBefore, "no new task row");
  assert.equal((await f.importRow(dead.import_id)).status, "queued");
}));

// ---------------------------------------------------------------- 4. separate cron and kick secrets

test("the worker's two secrets: the cron secret starts any mode; once it is set, the kick secret starts instant passes only", async () => {
  const w = await workerFixture();
  try {
    const status = async (h, mode, auth) => { const res = await h.call({ mode }, { auth }); await h.settled(); return res.status; };
    // Before the cron secret exists the one secret keeps working for every mode (backward compatible).
    const old = handlerFor(w, { secret: "kick" });
    assert.deepEqual([await status(old, "batch-poll", "Bearer kick"), await status(old, "instant", "Bearer kick")], [202, 202]);
    assert.equal(await status(old, "instant", "Bearer cron"), 401);

    const both = handlerFor(w, { secret: "kick", cronSecret: "cron" });
    assert.equal(await status(both, "batch-submit", "Bearer cron"), 202);
    assert.equal(await status(both, "batch-poll", "Bearer cron"), 202);
    assert.equal(await status(both, "instant", "Bearer cron"), 202);
    assert.equal(await status(both, "instant", "Bearer kick"), 202, "ingest and api can still kick the instant lane");
    assert.equal(await status(both, "batch-submit", "Bearer kick"), 403, "a leaked kick secret can't drive the scheduled lanes");
    assert.equal(await status(both, "batch-poll", "Bearer kick"), 403);
    assert.equal(await status(both, "instant", "Bearer wrong"), 401);
    assert.equal(await status(both, "instant", null), 401);

    // Only the cron secret configured: it works, and the kick secret doesn't exist to accept.
    const cronOnly = handlerFor(w, { secret: "", cronSecret: "cron" });
    assert.equal(await status(cronOnly, "batch-poll", "Bearer cron"), 202);
    assert.equal(await status(cronOnly, "instant", "Bearer "), 401);
    // Neither: unconfigured.
    assert.equal(await status(handlerFor(w, { secret: "", cronSecret: "" }), "instant", "Bearer x"), 503);
  } finally { await w.db.close(); }
});

test("the cron kick sends the cron secret from Vault, and falls back to the worker secret until it exists", () => withQueue(async f => {
  await f.db.exec(`CREATE SCHEMA net; CREATE TABLE net.calls (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, headers jsonb);
    CREATE FUNCTION net.http_post(url text, body jsonb DEFAULT '{}', params jsonb DEFAULT '{}', headers jsonb DEFAULT '{}', timeout_milliseconds integer DEFAULT 5000)
    RETURNS bigint LANGUAGE sql AS $$ INSERT INTO net.calls(headers) VALUES (headers) RETURNING id $$;
    CREATE SCHEMA vault; CREATE TABLE vault.decrypted_secrets (name text, decrypted_secret text);
    INSERT INTO vault.decrypted_secrets VALUES ('inbox_worker_url', 'https://project.test/functions/v1/inbox-worker'), ('inbox_worker_secret', 'kick');`);
  await f.open();
  await f.submit(owner, [textItem("Kick me")]);
  const bearer = async () => {
    await f.db.query("DELETE FROM net.calls");
    assert.notEqual((await f.db.query("SELECT public.clearlist_inbox_kick('instant') AS r")).rows[0].r, null);
    return (await f.db.query("SELECT headers->>'Authorization' AS a FROM net.calls")).rows[0].a;
  };
  assert.equal(await bearer(), "Bearer kick", "the old single secret still works");
  await f.db.query("INSERT INTO vault.decrypted_secrets VALUES ('inbox_cron_secret', 'cron')");
  assert.equal(await bearer(), "Bearer cron");
}));

// ---------------------------------------------------------------- 7. adapter flags shown as review reasons

test("an adapter's flags (zone_assumed, recurrence_ignored) are written to match.policy_reasons, and the item stays in review even with every gate open", async () => {
  const w = await workerFixture();
  try {
    await w.enable("auto_file");
    const cases = [
      ["zone_assumed", "BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\nUID:f1@example.test\nDTSTART:20270322T180000\nSUMMARY:Choir\nEND:VEVENT\nEND:VCALENDAR\n"],
      ["recurrence_ignored", "BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\nUID:f2@example.test\nDTSTART:20270322T180000Z\nRRULE:FREQ=WEEKLY\nSUMMARY:Rehearsal\nEND:VEVENT\nEND:VCALENDAR\n"],
    ];
    for (const [flag, ics] of cases) {
      const e = await w.submitText(owner, ics);
      await w.run();
      const [action] = await w.actions(e.import_id);
      assert.ok(action.match.policy_reasons.includes(flag), `${flag}: ${JSON.stringify(action.match.policy_reasons)}`);
      assert.ok(action.match.policy_reasons.includes("low_evidence"));
      assert.deepEqual([action.policy, action.state], ["review", "proposed"], `${flag} is never auto-filed`);
    }
  } finally { await w.db.close(); }
});
