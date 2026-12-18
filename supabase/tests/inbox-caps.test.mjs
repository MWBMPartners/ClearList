// Smart Inbox caps (20261218100100_inbox_queue_ledger; docs/universal-inbox/PLAN.md §5 "Hard caps", D3 and D8; batch
// S1-02): Free stops after 4 tasks; Pro gets 10 instant and 30 overnight, then holds; holds resume when tasks free up;
// the money caps make Pro's worst month unable to pass 70p (Free's 12p), whatever the worker does; the tiers can't be
// set above their caps; and the global breaker, global caps, the 'ai' flag and consent hold every model call.
import assert from "node:assert/strict";
import test from "node:test";
import { other, owner, PENNY, queueFixture, textItem } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const refused = (r, code, hint) => r.ok === false && r.code === code && r.hint === hint;
const INSTANT = Math.floor(2.5 * PENNY), OVERNIGHT = Math.floor(1.25 * PENNY);
const PRO_CAP = 70 * PENNY, FREE_CAP = 12 * PENNY;
/** Moves [uid]'s tasks to last month, as if the UTC month had just reset. */
const newMonth = (f, uid) => f.db.query("UPDATE clearlist_ai_tasks SET period_month = (period_month - interval '1 month')::date WHERE user_id = $1", [uid]);
/** What [uid]'s calls of this month's tasks cost (a running call at its maximum). */
const monthSpend = async (f, uid) => Number((await f.db.query(`SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN s.max_cost_micro_usd ELSE s.cost_micro_usd END), 0) AS n
  FROM clearlist_ai_spend s JOIN clearlist_ai_tasks t ON t.id = s.task_id
  WHERE t.user_id = $1 AND t.period_month = date_trunc('month', now() AT TIME ZONE 'UTC')::date`, [uid])).rows[0].n);
/** Claims every ready job of [lane]. */
const claimAll = async (f, lane) => f.claim(lane, 100, lane === "overnight" ? 93600 : 180);

test("Free stops after 4: the fifth import of the month that needs the model is held (quota_held, quota_exhausted) for 45 days, with no task", () => withFixture(async f => {
  await f.open();
  const imports = await f.submitTexts(owner, 4);
  // The holds in captures of their own, so which is older is certain.
  for (const text of ["fifth", "sixth"]) imports.push(...(await f.submit(owner, [textItem(text)])).data.imports);
  // Every capture is queued (S1-15): a task is reserved only when the worker needs the model, and the fifth is held then.
  assert.deepEqual(imports.map(i => i.status), Array(6).fill("queued"));
  const jobs = await f.claim("instant", 10);
  const answers = [];
  for (const job of jobs) answers.push(await f.reserveJob(job));
  assert.deepEqual(answers.map(a => [a.reserved, a.reason]), [...Array(4).fill([true, null]), [false, "quota_exhausted"], [false, "quota_exhausted"]]);
  assert.deepEqual(jobs.slice(4).map(j => j.import_id), imports.slice(4).map(i => i.import_id));
  for (const held of imports.slice(4)) {
    const row = await f.importRow(held.import_id);
    assert.deepEqual([row.status, row.last_error, row.lane], ["quota_held", "quota_exhausted", "instant"]);
    const days = (Date.parse(row.retain_until) - Date.now()) / 86400000;
    assert.ok(days > 44.99 && days <= 45, String(days));
    // Its job ended with the hold, holding no task.
    assert.deepEqual((await f.jobsOf(held.import_id)).map(j => [j.state, j.task_id]), [["done", null]]);
  }
  assert.equal((await f.tasks(owner)).length, 4);
  assert.deepEqual((await f.db.query("SELECT detail->>'reason' AS r FROM inbox_events WHERE event = 'import.held' ORDER BY id")).rows.map(r => r.r),
    ["quota_exhausted", "quota_exhausted"]);
  const { inbox } = (await f.balance(owner)).data;
  assert.deepEqual([inbox.tasksUsed, inbox.tasksRemaining, inbox.held, inbox.spendCapReached], [4, 0, 2, false]);
  // A task given back (D2) makes room again, and the sweep resumes the oldest hold.
  await f.work(jobs[0], { status: "ready", charge: false });
  assert.equal((await f.sweep()).resumed, 1);
  assert.deepEqual([(await f.importRow(imports[4].import_id)).status, (await f.importRow(imports[5].import_id)).status], ["queued", "quota_held"]);
  assert.deepEqual((await f.jobsOf(imports[4].import_id)).map(j => [j.state, j.lane]), [["done", "instant"], ["pending", "instant"]]);
  const resumed = await f.importRow(imports[4].import_id);
  assert.deepEqual([resumed.last_error, resumed.retain_until], [null, null]);
}));

test("Pro gives 10 instant and 30 overnight ('Waiting for Tonight'), then holds as quota_held", () => withFixture(async f => {
  await f.open();
  await f.grant(owner);
  const imports = await f.submitTexts(owner, 42);
  // Queued in the default lane (S1-15); each reservation, oldest first, takes the instant lane, then falls back.
  const claimed = await claimAll(f, "instant");
  assert.equal(claimed.length, 42);
  for (const job of claimed) await f.reserveJob(job);
  const rows = await Promise.all(claimed.map(j => f.importRow(j.import_id)));
  assert.deepEqual(rows.map(r => `${r.status}:${r.lane}`), [...Array(10).fill("processing:instant"), ...Array(30).fill("queued:overnight"),
    "quota_held:instant", "quota_held:instant"]);
  assert.deepEqual(rows.slice(40).map(r => r.last_error), ["quota_exhausted", "quota_exhausted"]);
  const lanes = (await f.tasks(owner)).map(t => t.lane);
  assert.deepEqual([lanes.filter(l => l === "instant").length, lanes.filter(l => l === "overnight").length], [10, 30]);
  const { inbox } = (await f.balance(owner)).data;
  assert.deepEqual([inbox.tier, inbox.tasksUsed, inbox.tasksRemaining, inbox.instant, inbox.overnight, inbox.held],
    ["pro", 40, 0, { limit: 10, used: 10, remaining: 0 }, { limit: 30, used: 30, remaining: 0 }, 2]);
  // The instant worker never sees the overnight jobs: the 30 that fell back moved there, with their tasks.
  assert.equal((await claimAll(f, "instant")).length, 0);
  const night = await claimAll(f, "overnight");
  assert.equal(night.length, 30);
  assert.ok(night.every(j => j.task_id));

  // The month resets: the holds resume, oldest first.
  await newMonth(f, owner);
  assert.equal((await f.sweep()).resumed, 2);
  assert.deepEqual((await Promise.all(claimed.slice(40).map(j => f.importRow(j.import_id)))).map(r => `${r.status}:${r.lane}`),
    ["queued:instant", "queued:instant"]);
  // A grant that starts later lifts a Free account's holds the same way.
  await f.submitTexts(other, 5);
  for (const job of await claimAll(f, "instant")) if (job.owner_id === other) await f.reserveJob(job);
  assert.equal((await f.balance(other)).data.inbox.held, 1);
  await f.grant(other);
  assert.equal((await f.sweep()).resumed, 1);
}));

test("the money cap holds: Pro's worst month costs 62.5p of tasks, failures can't take it past 70p, and then imports are held as spend_cap", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.grant(owner);
  await f.setOps({ items_per_hour: 1000, items_per_day: 1000, failed_tasks_per_day: 1000 });
  // Every one of the 40 tasks at its ceiling: the worker reserves 10 instant tasks, then 30 that fall back to (and move to)
  // the overnight lane (S1-15).
  await f.submitTexts(owner, 40);
  const instant = [];
  for (const job of await claimAll(f, "instant")) { const r = await f.reserveJob(job); if (!r.moved) instant.push(job); }
  assert.equal(instant.length, 10);
  for (const lane of ["instant", "overnight"]) {
    for (const job of lane === "instant" ? instant : await claimAll(f, lane)) {
      const { begins, done } = await f.work(job, { calls: [{ max: lane === "instant" ? INSTANT : OVERNIGHT }] });
      assert.equal(begins[0].allowed, true);
      assert.equal(done.data.task_state, "settled");
    }
  }
  assert.equal(await f.spent(owner), 10 * INSTANT + 30 * OVERNIGHT);
  assert.equal(10 * INSTANT + 30 * OVERNIGHT, 62.5 * PENNY);
  const [extra] = (await f.submit(owner, [textItem("41st")])).data.imports;
  const [extraJob] = await claimAll(f, "instant");
  assert.equal((await f.reserveJob(extraJob)).reason, "quota_exhausted");
  assert.equal((await f.importRow(extra.import_id)).status, "quota_held");
  await f.db.query("UPDATE inbox_imports SET status = 'dismissed' WHERE id = $1", [extra.import_id]);

  // A new month in which every task times out at its ceiling and fails: failures give the task back but not the money,
  // so each new task needs room for its whole ceiling under 70p.
  await newMonth(f, owner);
  let failures = 0, held;
  for (let i = 0; i < 100 && !held; i++) {
    const [imp] = (await f.submit(owner, [textItem(`attempt ${i}`)])).data.imports;
    const [job] = await claimAll(f, (await f.importRow(imp.import_id)).lane);
    const r = await f.reserveJob(job);
    if (!r.reserved) { held = imp; break; }
    assert.equal(r.moved, false);
    await f.work(job, { calls: [{ max: job.lane === "instant" ? INSTANT : OVERNIGHT, cost: null }], status: "failed", charge: false });
    failures++;
    assert.ok(await monthSpend(f, owner) <= PRO_CAP, `after ${failures}`);
  }
  assert.equal(failures, 28);
  assert.equal(await monthSpend(f, owner), PRO_CAP);
  assert.equal((await f.importRow(held.import_id)).last_error, "spend_cap");
  assert.equal((await f.balance(owner)).data.inbox.spendCapReached, true);
  assert.equal((await f.balance(owner)).data.inbox.tasksUsed, 0);
  // The sweep can't resume a spend_cap hold this month; the next month can.
  assert.equal((await f.sweep()).resumed, 0);
  await newMonth(f, owner);
  assert.equal((await f.sweep()).resumed, 1);
}));

test("the money cap holds whatever the worker does: random retries, escalations, timeouts and outcomes never pass 70p (Pro) or 12p (Free)", () => withFixture(async f => {
  await f.open();
  await f.setOps({ items_per_hour: 10000, items_per_day: 10000, failed_tasks_per_day: 10000 });
  await f.grant(other);
  for (const uid of [owner, other]) await f.consent(uid);
  // mulberry32, seeded, so a failure replays.
  let seed = 0x5eed1;
  const rand = () => { seed = (seed + 0x6d2b79f5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t ^= t + Math.imul(t ^ (t >>> 7), 61 | t); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  const pick = list => list[Math.floor(rand() * list.length)];
  for (let step = 0; step < 160; step++) {
    const uid = pick([owner, other]);
    const action = pick(["submit", "submit", "work", "work", "work", "sweep"]);
    if (action === "submit") {
      await f.submit(uid, Array.from({ length: 1 + Math.floor(rand() * 3) }, () => textItem(`r${step} ${rand()}`)));
    } else if (action === "sweep") {
      await f.sweep();
    } else {
      for (const job of await f.claim(pick(["instant", "overnight"]), 3, 93600)) {
        const ceiling = job.lane === "instant" ? INSTANT : OVERNIGHT;
        const calls = Array.from({ length: Math.floor(rand() * 4) }, () => {
          const max = 1 + Math.floor(rand() * ceiling * 1.3);
          return { max, cost: rand() < 0.25 ? null : Math.floor(rand() * max) };
        });
        const outcome = pick(["ready", "review", "failed", "retry", "defer", "leave"]);
        if (outcome === "retry") await f.fail(job.job_id, job.lease_token, "provider_5xx", true);
        else if (outcome === "defer") await f.defer(job.job_id, job.lease_token, "breaker_open", 1);
        else if (outcome === "leave") await f.expire(job.job_id);
        else await f.work(job, { calls, status: outcome === "review" ? "needs_review" : outcome, charge: outcome !== "failed" && rand() < 0.8 });
      }
      await f.db.query("UPDATE inbox_jobs SET run_after = now() WHERE state = 'pending'");
    }
    assert.ok(await monthSpend(f, owner) <= FREE_CAP, `Free at step ${step}: ${await monthSpend(f, owner)}`);
    assert.ok(await monthSpend(f, other) <= PRO_CAP, `Pro at step ${step}: ${await monthSpend(f, other)}`);
    const over = (await f.db.query("SELECT count(*)::int AS n FROM clearlist_ai_tasks WHERE cost_micro_usd > ceiling_micro_usd")).rows[0].n;
    assert.equal(over, 0, `a task past its ceiling at step ${step}`);
  }
  // The run did real work on both accounts.
  assert.ok(await f.spent(owner) > 0 && await f.spent(other) > 0);
}));

test("the tiers can't promise more than their caps: Free 4 at 2.5p under 12p, Pro 10 x 2.5p + 30 x 1.25p under 70p", () => withFixture(async f => {
  assert.deepEqual((await f.db.query(`SELECT tier, monthly_tasks, instant_tasks, overnight_tasks, task_ceiling_pence::float AS ceiling,
    overnight_ceiling_pence::float AS overnight, monthly_spend_cap_pence::float AS cap FROM clearlist_plan_tiers ORDER BY tier`)).rows, [
    { tier: "free", monthly_tasks: 4, instant_tasks: 4, overnight_tasks: 4, ceiling: 2.5, overnight: 1.25, cap: 12 },
    { tier: "pro", monthly_tasks: 40, instant_tasks: 10, overnight_tasks: 30, ceiling: 2.5, overnight: 1.25, cap: 70 },
  ]);
  const check = e => e.code === "23514";
  for (const sql of [
    "UPDATE clearlist_plan_tiers SET monthly_spend_cap_pence = 62 WHERE tier = 'pro'",
    "UPDATE clearlist_plan_tiers SET instant_tasks = 20 WHERE tier = 'pro'",
    "UPDATE clearlist_plan_tiers SET task_ceiling_pence = 3.5 WHERE tier = 'free'",
    "UPDATE clearlist_plan_tiers SET overnight_ceiling_pence = 3 WHERE tier = 'pro'",
    "UPDATE clearlist_plan_tiers SET overnight_tasks = 41 WHERE tier = 'pro'",
    "INSERT INTO clearlist_plan_tiers VALUES ('team', 100, 100, 0, 2.5, 1.25, 200)",
  ]) await assert.rejects(f.db.query(sql), check, sql);
  // The operator may still lower a ceiling or raise a cap.
  await f.db.query("UPDATE clearlist_plan_tiers SET monthly_spend_cap_pence = 80 WHERE tier = 'pro'");
}));

test("the global breaker holds AI: no model call starts while it is open, imports still queue, deterministic work goes on, and calls resume when it closes", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.setOps({ breaker_open: true, breaker_reason: "provider_incident", breaker_changed_at: new Date().toISOString() });
  const imports = await f.submitTexts(owner, 2);
  assert.deepEqual(imports.map(i => i.status), ["queued", "queued"]);
  const [a, b] = await f.claimReserved("instant", 2);
  assert.deepEqual((await f.begin(a.task_id, PENNY)).data, { allowed: false, spend_id: null, reason: "breaker_open", remaining_micro_usd: INSTANT });
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_ai_spend")).rows[0].n, 0);
  // The worker puts the job back without using an attempt; the task stays reserved.
  assert.equal((await f.defer(a.job_id, a.lease_token, "breaker_open", 60)).data.attempts, 0);
  // Deterministic work needs no model, so it completes (and charges nothing).
  assert.equal((await f.work(b, { status: "ready", charge: true })).done.data.task_state, "released");
  await f.setOps({ breaker_open: false });
  await f.due(a.job_id);
  const [again] = await f.claim();
  assert.equal((await f.begin(again.task_id, PENNY)).data.allowed, true);
}));

test("global caps hold every account's calls: 0 allows nothing, a running call holds its maximum, and the daily and monthly caps each refuse", () => withFixture(async f => {
  await f.enable("ingest", "ai", "channel:ios_share");
  for (const uid of [owner, other]) await f.consent(uid);
  await f.submitTexts(owner, 2);
  await f.submitTexts(other, 1);
  const jobs = await f.claimReserved("instant", 3);
  const of = uid => jobs.filter(j => j.owner_id === uid);
  // The ops row starts with both caps at 0 (B6 item 5): nothing may be spent.
  assert.equal((await f.begin(of(owner)[0].task_id, 1)).data.reason, "global_daily_cap");

  await f.setOps({ global_daily_cap_pence: 3, global_monthly_cap_pence: 1000 });
  const running = (await f.begin(of(owner)[0].task_id, INSTANT)).data;
  assert.equal(running.allowed, true);
  assert.equal((await f.begin(of(other)[0].task_id, PENNY)).data.reason, "global_daily_cap", "the running call's maximum counts");
  await f.end(running.spend_id, 10000);
  // 10,000 spent and 12,500 running of the day's 37,500: 25,000 more is too much.
  assert.equal((await f.begin(of(other)[0].task_id, PENNY)).data.allowed, true);
  assert.equal((await f.begin(of(owner)[1].task_id, 2 * PENNY)).data.reason, "global_daily_cap");

  await f.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 3 });
  assert.equal((await f.begin(of(owner)[1].task_id, 2 * PENNY)).data.reason, "global_monthly_cap");
  await f.setOps({ global_monthly_cap_pence: 1000 });
  assert.equal((await f.begin(of(owner)[1].task_id, 2 * PENNY)).data.allowed, true);
}));

test("no model call without the 'ai' flag or the user's consent; a deleting account's task can't start one", () => withFixture(async f => {
  await f.open();
  await f.submitTexts(owner, 1);
  const [job] = await f.claimReserved();
  assert.equal((await f.begin(job.task_id, PENNY)).data.reason, "consent_required");
  await f.consent(owner);
  await f.setFlag("ai", "off");
  assert.equal((await f.begin(job.task_id, PENNY)).data.reason, "ai_disabled");
  await f.setFlag("ai", "beta");
  assert.equal((await f.begin(job.task_id, PENNY)).data.reason, "ai_disabled");
  await f.addBeta(owner);
  assert.equal((await f.begin(job.task_id, PENNY)).data.allowed, true);
  await f.call(owner, "inbox_revoke_consent");
  assert.equal((await f.begin(job.task_id, PENNY)).data.reason, "consent_required");
  // An account whose deletion starts after its task was reserved.
  await f.consent(owner);
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')", ["a".repeat(64), owner]);
  assert.equal((await f.begin(job.task_id, PENNY)).data.reason, "account_unavailable");
}));

test("failed AI tasks: past the day's limit of failed paid tasks the account is rate_limited; failures that cost nothing don't count", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  await f.grant(owner);
  await f.setOps({ failed_tasks_per_day: 2 });
  await f.submitTexts(owner, 4);
  const jobs = await f.claim("instant", 4);
  await f.work(jobs[0], { status: "failed", charge: false });
  await f.work(jobs[1], { calls: [{ max: PENNY }], status: "failed", charge: false });
  assert.equal((await f.submit(owner, [textItem("still fine")])).ok, true);
  // A paid task that failed for good: its call was made, so it was reserved first (S1-15).
  await f.reserveJob(jobs[2]);
  await f.fail(jobs[2].job_id, jobs[2].lease_token, "unreadable", false);
  await f.db.query("UPDATE clearlist_ai_tasks SET cost_micro_usd = 1 WHERE id = $1", [jobs[2].task_id]);
  const r = await f.submit(owner, [textItem("one more")]);
  assert.equal(refused(r, "P0001", "rate_limited"), true);
  const { retry_after } = JSON.parse(r.detail);
  assert.ok(retry_after > 86000 && retry_after <= 86400, String(retry_after));
  // Others aren't affected.
  assert.equal((await f.submit(other, [textItem("other account")])).ok, true);
}));
