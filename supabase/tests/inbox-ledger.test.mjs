// Smart Inbox task ledger (20261218100100_inbox_queue_ledger; docs/universal-inbox/PLAN.md §0 decisions 8 and 9, §2 and
// §5; batch S1-02): reserve, settle and release; what a task is (charged only for an AI-processed result); the per-call
// ceilings; tester grants; the shared ledger across channels; the default lane; and clearlist_ai_balance(), which shows
// the inbox next to the receipt-scan and trip-ai meters without changing them.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { envelope, other, owner, pending, PENNY, queueFixture, stranger, textItem } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
const refused = (r, code, hint) => r.ok === false && r.code === code && r.hint === hint;
const reserve = (f, uid, unit, lane = "instant", feature = "inbox") =>
  f.svc("clearlist_ai_reserve", { p_user: uid, p_feature: feature, p_unit_ref: unit, p_lane: lane });
/** The first of next month, 00:00 UTC, as the balance prints it. */
const nextMonth = () => { const d = new Date(); return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1)).toISOString().replace(".000Z", "Z"); };

test("reserve: one task per unit, found again rather than charged again; settle and release happen once and never cross", () => withFixture(async f => {
  const unit = randomUUID();
  const first = await reserve(f, owner, unit);
  assert.deepEqual({ ...first.data, task_id: undefined }, { reserved: true, existing: false, task_id: undefined, lane: "instant", fallback: false, tier: "free", reason: null });
  const again = await reserve(f, owner, unit, "overnight");
  assert.deepEqual([again.data.existing, again.data.task_id, again.data.lane], [true, first.data.task_id, "instant"]);
  assert.equal(await count(f, "clearlist_ai_tasks"), 1);
  const [task] = await f.tasks(owner);
  assert.deepEqual([task.feature, task.unit_ref, task.state, task.ceiling_micro_usd, task.cost_micro_usd],
    ["inbox", unit, "reserved", Math.floor(2.5 * PENNY), 0]);
  // Another account can't take the unit over.
  assert.equal(refused(await reserve(f, other, unit), "22023", "invalid_request"), true);

  const settle = id => f.svc("clearlist_ai_settle", { p_task: id });
  const release = (id, reason = "failed") => f.svc("clearlist_ai_release", { p_task: id, p_reason: reason });
  assert.deepEqual((await settle(task.id)).data, { task_id: task.id, state: "settled", changed: true });
  assert.deepEqual((await settle(task.id)).data, { task_id: task.id, state: "settled", changed: false });
  assert.deepEqual((await release(task.id)).data, { task_id: task.id, state: "settled", changed: false });
  assert.equal((await reserve(f, owner, unit)).data.existing, true, "a settled task is found, never charged again");

  const other_ = (await reserve(f, owner, randomUUID())).data.task_id;
  assert.deepEqual((await release(other_, "not_charged")).data, { task_id: other_, state: "released", changed: true });
  assert.deepEqual((await settle(other_)).data, { task_id: other_, state: "released", changed: false });
  assert.deepEqual((await f.db.query("SELECT state, release_reason FROM clearlist_ai_tasks WHERE id = $1", [other_])).rows, [{ state: "released", release_reason: "not_charged" }]);

  // Refusals.
  for (const r of [await reserve(f, owner, randomUUID(), "instant", "scan"), await reserve(f, owner, randomUUID(), "daytime"),
    await reserve(f, owner, "has spaces"), await reserve(f, null, randomUUID()), await release(task.id, "Not A Code")]) {
    assert.equal(refused(r, "22023", "invalid_request"), true, JSON.stringify(r));
  }
  assert.equal(refused(await reserve(f, pending, randomUUID()), "42501", "account_unavailable"), true);
  assert.equal(refused(await settle(randomUUID()), "P0002", "not_found"), true);
  assert.equal(refused(await release(randomUUID()), "P0002", "not_found"), true);
}));

test("what a task is: an AI-processed result settles its task only when a model call was made; every other outcome releases it", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.grant(owner);
  // [status, charge, calls, the task's state and release reason, a task reserved though no call followed]
  const outcomes = [
    ["ready", true, [{ max: PENNY }], "settled", null],
    ["needs_review", true, [{ max: PENNY, cost: 500 }], "settled", null],
    ["ready", true, [], "released", "not_charged", true],
    ["needs_review", false, [{ max: PENNY }], "released", "not_charged"],
    ["duplicate", false, [], "released", "not_charged", true],
    ["consent_held", false, [], "released", "not_charged", true],
    ["failed", false, [{ max: PENNY }], "released", "failed"],
    // Lazy reservation (S1-15): an outcome reached with no model call never reserved a task at all.
    ["ready", true, [], null, null],
    ["duplicate", false, [], null, null],
  ];
  const imports = await f.submitTexts(owner, outcomes.length);
  const jobs = await f.claim("instant", 10);
  assert.equal(jobs.length, outcomes.length);
  for (const [i, [status, charge, calls, state, reason, reserve]] of outcomes.entries()) {
    const job = jobs.find(j => j.import_id === imports[i].import_id);
    if (reserve) await f.reserveJob(job);
    const { done } = await f.work(job, { status, charge, calls });
    assert.equal(done.ok, true, done.message);
    assert.equal(done.data.task_state, state, `${status} ${charge}`);
    const [t] = job.task_id ? (await f.db.query("SELECT state, release_reason FROM clearlist_ai_tasks WHERE id = $1", [job.task_id])).rows : [];
    assert.deepEqual(t ? [t.state, t.release_reason] : [null, null], [state, reason], `${status} ${charge}`);
    const row = await f.importRow(job.import_id);
    assert.deepEqual([row.status, row.last_error], [status, status === "failed" ? "failed" : null]);
    assert.equal((await f.db.query("SELECT detail->>'charged' AS c FROM inbox_events WHERE import_id = $1 AND event = 'job.completed'", [job.import_id])).rows[0].c,
      String(state === "settled"));
  }
  // Only the two settled tasks count against the month; the failed one's call still counts against its money.
  const { inbox } = (await f.balance(owner)).data;
  assert.deepEqual([inbox.tasksUsed, inbox.tasksRemaining], [2, 38]);
  assert.equal(await f.spent(owner), 3 * PENNY + 500);
  // A charge needs an AI-processed status.
  const [extra] = await f.submitTexts(owner, 1, "extra");
  const [job] = await f.claim();
  for (const status of ["failed", "duplicate", "consent_held"]) {
    assert.equal(refused(await f.complete(job.job_id, job.lease_token, status, true), "22023", "invalid_request"), true, status);
  }
  assert.equal(refused(await f.complete(job.job_id, job.lease_token, "filed"), "22023", "invalid_request"), true);
  assert.equal(refused(await f.complete(job.job_id, job.lease_token, "ready", false, "Bad code"), "22023", "invalid_request"), true);
  assert.equal((await f.importRow(extra.import_id)).status, "processing");
}));

test("a replay with the same idempotency key charges nothing and returns the same import, before and after the task settles", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  const env = envelope([textItem("Lunch receipt £12.40")]);
  const first = (await f.submit(owner, env)).data;
  const replay1 = (await f.submit(owner, env)).data;
  assert.deepEqual([replay1.replay, replay1.imports], [true, first.imports]);
  // No task at submit (S1-15: the worker reserves one before its first model call), nor for the replay.
  assert.equal((await f.tasks(owner)).length, 0);
  const [job] = await f.claim();
  await f.work(job, { calls: [{ max: 2 * PENNY, cost: PENNY }] });
  const before = { tasks: await f.tasks(owner), spend: await count(f, "clearlist_ai_spend"), balance: (await f.balance(owner)).data.inbox };
  const replay2 = (await f.submit(owner, env)).data;
  assert.deepEqual([replay2.replay, replay2.imports.map(i => [i.item_id, i.import_id, i.status])],
    [true, [[first.imports[0].item_id, first.imports[0].import_id, "ready"]]]);
  assert.deepEqual({ tasks: await f.tasks(owner), spend: await count(f, "clearlist_ai_spend"), balance: (await f.balance(owner)).data.inbox }, before);
  assert.equal(before.balance.tasksUsed, 1);
}));

test("calls: a task's calls together stay within its lane's ceiling (2.5p instant, 1.25p batched overnight), retries and escalations included", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.submitTexts(owner, 1, "instant");
  const [job] = await f.claimReserved();
  const ceiling = Math.floor(2.5 * PENNY);
  // Over the ceiling: refused, nothing held.
  assert.deepEqual((await f.begin(job.task_id, ceiling + 1)).data, { allowed: false, spend_id: null, reason: "task_ceiling", remaining_micro_usd: ceiling });
  const a = (await f.begin(job.task_id, 20000)).data;
  assert.deepEqual([a.allowed, a.remaining_micro_usd], [true, ceiling - 20000]);
  // While a call runs its maximum is held: a second call can't take what the first may still spend.
  assert.equal((await f.begin(job.task_id, ceiling - 19999)).data.reason, "task_ceiling");
  assert.deepEqual((await f.end(a.spend_id, 8000, { tokensIn: 2400, tokensOut: 300 })).data, { spend_id: a.spend_id, cost_micro_usd: 8000, changed: true });
  assert.deepEqual((await f.end(a.spend_id, 1)).data, { spend_id: a.spend_id, cost_micro_usd: 8000, changed: false });
  // An escalation may use what is left, and a timeout (cost unknown) keeps its maximum.
  const b = (await f.begin(job.task_id, ceiling - 8000, { model: "claude-opus-5-5" })).data;
  assert.equal(b.allowed, true);
  await f.end(b.spend_id, null);
  assert.deepEqual((await f.begin(job.task_id, 1)).data, { allowed: false, spend_id: null, reason: "task_ceiling", remaining_micro_usd: 0 });
  const [t] = (await f.db.query("SELECT cost_micro_usd::int AS cost FROM clearlist_ai_tasks WHERE id = $1", [job.task_id])).rows;
  assert.equal(t.cost, ceiling);
  assert.deepEqual((await f.db.query("SELECT model, mode, state, tokens_in, tokens_out, cost_micro_usd::int AS cost FROM clearlist_ai_spend ORDER BY id")).rows, [
    { model: "claude-sonnet-5-5", mode: "standard", state: "done", tokens_in: 2400, tokens_out: 300, cost: 8000 },
    { model: "claude-opus-5-5", mode: "standard", state: "done", tokens_in: 1000, tokens_out: 200, cost: ceiling - 8000 },
  ]);
  // Once the task ends, no call may start for it.
  await f.complete(job.job_id, job.lease_token, "ready", true);
  assert.equal((await f.begin(job.task_id, 1)).data.reason, "task_not_reserved");
  assert.equal((await f.begin(randomUUID(), 1)).data.reason, "task_not_reserved");

  // Overnight: half the money for the same tokens at batch prices.
  await f.setSettings(owner, { default_lane: "overnight" });
  await f.submitTexts(owner, 1, "overnight");
  const [night] = await f.claimReserved("overnight", 1, 93600);
  assert.equal((await f.begin(night.task_id, Math.floor(1.25 * PENNY) + 1, { mode: "batch" })).data.reason, "task_ceiling");
  assert.equal((await f.begin(night.task_id, Math.floor(1.25 * PENNY), { mode: "batch" })).data.allowed, true);

  for (const args of [{ max: 0 }, { max: 10000001 }, { max: 1, mode: "turbo" }, { max: 1, model: "Claude Sonnet" }]) {
    assert.equal(refused(await f.begin(night.task_id, args.max, args), "22023", "invalid_request"), true, JSON.stringify(args));
  }
  assert.equal(refused(await f.end(999999), "P0002", "not_found"), true);
  assert.equal(refused(await f.end(a.spend_id, -1), "22023", "invalid_request"), true);
}));

test("grants: a tester grant gives Pro; an expired, revoked or future one doesn't, and the user-writable profile tier never does", () => withFixture(async f => {
  const tier = async uid => (await f.must("clearlist_plan_tier", { p_user: uid }));
  assert.equal(await tier(owner), "free");
  // Users can write their own profile's tier (decision 9), so it is never read.
  await f.as(owner, "UPDATE clearlist_profiles SET tier = 'pro', tier_expires_at = now() + interval '1 year' WHERE id = $1", [owner]);
  assert.equal((await f.db.query("SELECT tier FROM clearlist_profiles WHERE id = $1", [owner])).rows[0].tier, "pro");
  assert.equal(await tier(owner), "free");
  assert.equal((await f.balance(owner)).data.inbox.tier, "free");

  await f.grant(owner, { reason: "tester", granted_by: "Xavier" });
  assert.equal(await tier(owner), "pro");
  const { inbox } = (await f.balance(owner)).data;
  assert.deepEqual([inbox.tier, inbox.tasksPerMonth, inbox.instant.limit, inbox.overnight.limit], ["pro", 40, 10, 30]);
  assert.equal((await reserve(f, owner, randomUUID())).data.tier, "pro");

  await f.grant(other, { starts_at: "2020-01-01T00:00:00Z", expires_at: "2020-02-01T00:00:00Z" });
  await f.grant(other, { revoked_at: new Date().toISOString() });
  await f.grant(other, { starts_at: new Date(Date.now() + 86400000).toISOString() });
  assert.equal(await tier(other), "free");
  await f.grant(other, { expires_at: new Date(Date.now() + 86400000).toISOString() });
  assert.equal(await tier(other), "pro");

  // A grant names a real tier other than Free; the window is sane.
  await assert.rejects(f.grant(stranger, { tier: "free" }), e => e.code === "23514");
  await assert.rejects(f.grant(stranger, { tier: "platinum" }), e => e.code === "23503");
  await assert.rejects(f.grant(stranger, { starts_at: "2027-01-01T00:00:00Z", expires_at: "2026-01-01T00:00:00Z" }), e => e.code === "23514");

  // Reads: a user sees their own grants and tasks and every tier; nothing else, and no spend row.
  await reserve(f, other, randomUUID());
  assert.deepEqual((await f.as(owner, "SELECT user_id, tier, reason FROM clearlist_plan_grants")).map(g => [g.user_id, g.tier, g.reason]), [[owner, "pro", "tester"]]);
  assert.deepEqual((await f.as(owner, "SELECT user_id FROM clearlist_ai_tasks")).map(t => t.user_id), [owner]);
  assert.deepEqual((await f.as(stranger, "SELECT tier FROM clearlist_plan_tiers ORDER BY tier")).map(t => t.tier), ["free", "pro"]);
  await assert.rejects(f.as(owner, "SELECT * FROM clearlist_ai_spend"), e => e.code === "42501");
  for (const table of ["clearlist_plan_tiers", "clearlist_plan_grants", "clearlist_ai_tasks"]) {
    await assert.rejects(f.as(null, `SELECT * FROM ${table}`), e => e.code === "42501", table);
    assert.deepEqual(await f.as(pending, `SELECT * FROM ${table}`), [], `deleting ${table}`);
  }
  await assert.rejects(f.as(owner, "UPDATE clearlist_plan_grants SET expires_at = NULL"), e => e.code === "42501");
}));

test("balance: the inbox meters sit next to the receipt-scan and trip-ai meters, and inbox tasks leave those unchanged", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.db.query(`INSERT INTO clearlist_api_usage(user_id, endpoint, success, error_code) VALUES
    ($1, 'parse-receipt', true, NULL), ($1, 'parse-receipt', true, NULL), ($1, 'parse-receipt', false, 'TIMEOUT'),
    ($1, 'trip-ai-generation', true, NULL)`, [owner]);
  const scans = async () => (await f.call(owner, "clearlist_scan_balance")).data;
  const usageRows = () => count(f, "clearlist_api_usage");
  const scanBefore = await scans();
  assert.equal(scanBefore.freeScansRemaining, 2);
  const rowsBefore = await usageRows();
  const fresh = (await f.balance(owner)).data;
  assert.deepEqual(Object.keys(fresh).sort(), ["inbox", "receiptScans", "tripAi"]);
  assert.deepEqual(fresh.receiptScans, scanBefore);
  assert.deepEqual(fresh.tripAi, { generationsPerMonth: 20, generationsUsed: 1, generationsPerDay: 5, generationsToday: 1, resetsAt: nextMonth() });
  assert.deepEqual(fresh.inbox, { tier: "free", tasksPerMonth: 4, tasksUsed: 0, tasksRemaining: 4, instant: { limit: 4, used: 0, remaining: 4 },
    overnight: { limit: 4, used: 0, remaining: 4 }, held: 0, spendCapReached: false, resetsAt: nextMonth() });

  // Inbox work of every kind: a settled task, a released one, an open one and a held one (each reserved by the worker
  // before a model call, S1-15).
  await f.submitTexts(owner, 3);
  const [one, two] = await f.claimReserved("instant", 3);
  await f.work(one, { calls: [{ max: 2 * PENNY }] });
  await f.work(two, { status: "ready", charge: false });
  await f.setSettings(owner, { default_lane: "overnight" });
  await f.submitTexts(owner, 3, "more");
  for (const night of await f.claim("overnight", 3, 93600)) await f.reserveJob(night);
  const after = (await f.balance(owner)).data;
  assert.deepEqual(after.receiptScans, scanBefore);
  assert.deepEqual(after.tripAi, fresh.tripAi);
  assert.deepEqual(await scans(), scanBefore);
  assert.equal(await usageRows(), rowsBefore, "the inbox writes no usage row");
  assert.deepEqual(after.inbox, { tier: "free", tasksPerMonth: 4, tasksUsed: 4, tasksRemaining: 0, instant: { limit: 4, used: 2, remaining: 0 },
    overnight: { limit: 4, used: 2, remaining: 0 }, held: 1, spendCapReached: false, resetsAt: nextMonth() });

  // Only the signed-in user, and not once their deletion has started.
  assert.equal(refused(await f.balance(pending), "42501", "account_unavailable"), true);
  await assert.rejects(f.as(null, "SELECT public.clearlist_ai_balance()"), e => e.code === "42501");
  await assert.rejects(f.service("SELECT public.clearlist_ai_balance()"), e => e.code === "42501");
  assert.equal((await f.balance(other)).data.inbox.tasksUsed, 0);
}));

test("one ledger for every channel: the trusted test_synthetic channel draws on the same tasks as the apps", () => withFixture(async f => {
  await f.open();
  const statuses = [];
  const ids = [];
  for (const channel of ["ios_share", "android_app", "test_synthetic", "ios_shortcut", "test_synthetic"]) {
    const r = await f.submit(owner, [textItem(`via ${channel} ${randomUUID()}`)], { channel });
    assert.equal(r.ok, true, r.message);
    statuses.push(r.data.imports[0].status);
    ids.push(r.data.imports[0].import_id);
  }
  // Every capture is queued (S1-15); Free's 4 tasks go to the first four that need the model, whatever their channel.
  assert.deepEqual(statuses, ["queued", "queued", "queued", "queued", "queued"]);
  for (const job of await f.claim("instant", 5)) await f.reserveJob(job);
  assert.deepEqual(await Promise.all(ids.map(async id => (await f.importRow(id)).status)), ["processing", "processing", "processing", "processing", "quota_held"]);
  assert.deepEqual((await f.db.query(`SELECT i.channel, t.feature FROM clearlist_ai_tasks t JOIN inbox_imports i ON i.id::text = t.unit_ref
    ORDER BY t.reserved_at, i.channel`)).rows.map(r => `${r.channel}:${r.feature}`).sort(),
  ["android_app:inbox", "ios_share:inbox", "ios_shortcut:inbox", "test_synthetic:inbox"]);
}));

test("lanes: the account's default lane comes first; overnight falls back to instant, and each reservation says when it fell back", () => withFixture(async f => {
  await f.open();
  await f.grant(owner);
  await f.setSettings(owner, { default_lane: "overnight" });
  const imports = await f.submitTexts(owner, 41);
  // Every capture is queued in the default lane (S1-15); the lane is chosen when the worker reserves a task.
  assert.deepEqual((await Promise.all(imports.map(i => f.importRow(i.import_id)))).map(r => [r.lane, r.status]), Array(41).fill(["overnight", "queued"]));
  // Reserved in the order the worker claims them (oldest first).
  const claimed = await f.claim("overnight", 41, 93600);
  const answers = [];
  for (const job of claimed) answers.push(await f.reserveJob(job));
  assert.deepEqual(answers.map(a => [a.reserved, a.lane, a.moved]), [...Array(30).fill([true, "overnight", false]), ...Array(10).fill([true, "instant", true]),
    [false, null, false]]);
  const rows = await Promise.all(claimed.map(j => f.importRow(j.import_id)));
  // The held one keeps the default lane until a task frees up and the reservation picks one; one that fell back moves to
  // the instant lane, its job with it, to run there at once.
  assert.deepEqual(rows.map(r => r.lane), [...Array(30).fill("overnight"), ...Array(10).fill("instant"), "overnight"]);
  assert.deepEqual(rows.map(r => r.status), [...Array(30).fill("processing"), ...Array(10).fill("queued"), "quota_held"]);
  const moved = await Promise.all(claimed.slice(30, 40).map(async j => (await f.jobsOf(j.import_id))[0]));
  assert.ok(moved.every(j => j.state === "pending" && j.lane === "instant" && j.task_id && j.attempts === 0));
  const fallbacks = (await f.db.query("SELECT detail->>'fallback' AS fb FROM inbox_events WHERE owner_id = $1 AND event = 'task.reserved' ORDER BY id", [owner])).rows;
  assert.deepEqual(fallbacks.map(r => r.fb), [...Array(30).fill("false"), ...Array(10).fill("true")]);
  // Free has no lane limit beyond its 4.
  await f.setSettings(other, { default_lane: "overnight" });
  const theirs = await f.submitTexts(other, 5);
  assert.deepEqual(theirs.map(i => i.status), Array(5).fill("queued"));
  for (const job of await f.claim("overnight", 5, 93600)) await f.reserveJob(job);
  assert.deepEqual((await Promise.all(theirs.map(async i => (await f.importRow(i.import_id)).status))).sort(), [...Array(4).fill("processing"), "quota_held"]);
  assert.deepEqual((await f.tasks(other)).map(t => t.lane), Array(4).fill("overnight"));
}));
