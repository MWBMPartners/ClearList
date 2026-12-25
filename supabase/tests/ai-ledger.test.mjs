// The AI ledger for more than the inbox (20261224100000_ai_gateway_ledger; docs/clearlist-v2/PLAN.md P3-3): the new feature
// is off and refuses by default, has its own limits, and shares the breaker and the global caps; the inbox's answers are
// the same with and without the file.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, other, owner, pending, PENNY, queueFixture, stranger } from "./inbox-fixture.mjs";

const HAIKU = "claude-haiku-5-5";
const LIMITS = { monthly_tasks: 20, task_ceiling_pence: 1, monthly_spend_cap_pence: 20, daily_cap_pence: 100, max_concurrent: 2, tasks_per_minute: 10, calls_per_task: 2 };

async function withFixture(fn, { open = true, limits = {} } = {}) {
  const f = await queueFixture();
  const setLimits = row => f.service(`UPDATE clearlist_ai_feature_limits SET ${Object.keys(row).map((k, i) => `${k} = $${i + 1}`).join(", ")}`, Object.values(row));
  const agree = (uid, version = 1) => f.svc("clearlist_ai_set_consent", { p_user: uid, p_feature: "assistant", p_version: version });
  const a = {
    ...f, setLimits, agree,
    reserve: (uid, unit = randomUUID(), feature = "assistant", lane = "instant") => f.svc("clearlist_ai_reserve", { p_user: uid, p_feature: feature, p_unit_ref: unit, p_lane: lane }),
    settle: id => f.must("clearlist_ai_settle", { p_task: id }),
    release: (id, reason = "call_failed") => f.svc("clearlist_ai_release", { p_task: id, p_reason: reason }),
    call: (task, max = PENNY / 2, mode = "standard") => f.begin(task, max, { model: HAIKU, mode }),
    age: (task, minutes) => f.db.query("UPDATE clearlist_ai_tasks SET reserved_at = reserved_at - make_interval(mins => $2) WHERE id = $1", [task, minutes]),
  };
  try {
    if (open) {
      await f.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 1000 });
      await f.enable("purpose:assistant");
      await setLimits({ ...LIMITS, ...limits });
      for (const uid of [owner, other]) assert.equal((await agree(uid)).data.consented, true);
    }
    await fn(a);
  } finally { await f.db.close(); }
}
const reason = r => { assert.equal(r.ok, true, JSON.stringify(r)); assert.equal(r.data.reserved ?? r.data.allowed, false); return r.data.reason; };
const taskOf = async p => { const r = await p; assert.equal(r.data?.reserved, true, JSON.stringify(r)); return r.data.task_id; };

test("as applied, the new feature refuses everything: no flag, no consent, limits of 0, and each is needed on its own", () => withFixture(async a => {
  await a.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 1000 });
  assert.deepEqual((await a.db.query("SELECT * FROM clearlist_ai_feature_limits ORDER BY feature")).rows.map(({ updated_at, ...r }) => ({ ...r, task_ceiling_pence: Number(r.task_ceiling_pence), monthly_spend_cap_pence: Number(r.monthly_spend_cap_pence) })),
    [["assistant", 1, null], ["lists", 2, 1], ["recipes", 1, null]].map(([feature, consent_version, oldest_consent_version]) => ({ feature, monthly_tasks: 0, task_ceiling_pence: 0, monthly_spend_cap_pence: 0, daily_cap_pence: 0, max_concurrent: 0, tasks_per_minute: 0, calls_per_task: 0, consent_version, oldest_consent_version, monthly_total_cap_pence: null })));
  assert.equal((await a.db.query("SELECT count(*)::int AS n FROM clearlist_inbox_flags WHERE key LIKE 'purpose:%'")).rows[0].n, 0);

  assert.equal(reason(await a.reserve(owner)), "purpose_disabled");
  // The inbox's switch and consent open nothing here.
  await a.enable("ai", "ingest");
  await a.consent(owner);
  assert.equal(reason(await a.reserve(owner)), "purpose_disabled");
  await a.enable("purpose:assistant");
  assert.equal(reason(await a.reserve(owner)), "consent_required");
  await a.agree(owner);
  assert.equal(reason(await a.reserve(owner)), "quota_exhausted");
  await a.setLimits({ monthly_tasks: 5 });
  assert.equal(reason(await a.reserve(owner)), "spend_cap");
  await a.setLimits({ monthly_spend_cap_pence: 5, task_ceiling_pence: 1 });
  assert.equal(reason(await a.reserve(owner)), "busy");
  await a.setLimits({ max_concurrent: 1 });
  assert.equal(reason(await a.reserve(owner)), "rate_limited");
  await a.setLimits({ tasks_per_minute: 5 });
  const task = await taskOf(a.reserve(owner));
  assert.equal(reason(await a.call(task)), "call_limit");
  await a.setLimits({ calls_per_task: 1 });
  assert.equal(reason(await a.call(task)), "feature_daily_cap");
  await a.setLimits({ daily_cap_pence: 1 });
  assert.equal((await a.call(task)).data.allowed, true);
}, { open: false }));

test("limits can't be set so that a full month costs more than its cap", () => withFixture(async a => {
  await assert.rejects(a.setLimits({ monthly_tasks: 21 }), e => e.code === "23514");
}));

test("one unit is one task: a repeat finds it with its state, whether running or answered, and nobody else can", () => withFixture(async a => {
  const unit = randomUUID();
  const first = await a.reserve(owner, unit);
  assert.deepEqual({ ...first.data, task_id: null }, { reserved: true, existing: false, task_id: null, lane: "instant", fallback: false, tier: "free", reason: null, state: "reserved" });
  const again = await a.reserve(owner, unit);
  assert.deepEqual([again.data.existing, again.data.state, again.data.task_id], [true, "reserved", first.data.task_id]);
  await a.settle(first.data.task_id);
  assert.deepEqual([(await a.reserve(owner, unit)).data.state, (await a.settle(first.data.task_id)).changed], ["settled", false]);
  const taken = await a.reserve(other, unit);
  assert.deepEqual([taken.ok, taken.code, taken.hint], [false, "22023", "invalid_request"]);
  // The same id under the inbox is another unit.
  assert.equal((await a.reserve(owner, unit, "inbox")).data.existing, false);
  for (const bad of [await a.reserve(owner, "has spaces"), await a.reserve(null), await a.reserve(owner, randomUUID(), "assistant", "overnight"), await a.reserve(owner, randomUUID(), "scan")]) {
    assert.deepEqual([bad.ok, bad.hint], [false, "invalid_request"]);
  }
  assert.equal((await a.reserve(pending)).hint, "account_unavailable");
}));

test("reservations asked for together never pass a limit: tasks at once and tasks a month", () => withFixture(async a => {
  const many = async n => (await Promise.all(Array.from({ length: n }, () => a.reserve(owner)))).map(r => r.data);
  const got = await many(6);
  assert.deepEqual([got.filter(r => r.reserved).length, new Set(got.filter(r => !r.reserved).map(r => r.reason))], [2, new Set(["busy"])]);
  assert.equal(got.find(r => !r.reserved).retry_after_s, 5);
  assert.equal((await a.reserve(other)).data.reserved, true, "one person's tasks never block another's");
  for (const r of got.filter(r => r.reserved)) await a.settle(r.task_id);

  await a.setLimits({ max_concurrent: 20, monthly_tasks: 4 });
  const month = await many(6);
  assert.deepEqual([month.filter(r => r.reserved).length, new Set(month.filter(r => !r.reserved).map(r => r.reason))], [2, new Set(["quota_exhausted"])]);
}));

test("failed tasks come back, but what they cost still counts against the person's month of money", () => withFixture(async a => {
  for (let i = 0; i < 2; i++) {
    const task = await taskOf(a.reserve(owner));
    const call = await a.call(task, PENNY);
    await a.end(call.data.spend_id, PENNY);
    await a.release(task);
  }
  // 2p spent of 4p: two more whole tasks fit, a third doesn't, though four tasks are still unused.
  const more = (await Promise.all([1, 2, 3].map(() => a.reserve(owner)))).map(r => r.data);
  assert.deepEqual(more.map(r => [r.reserved, r.reason]), [[true, null], [true, null], [false, "spend_cap"]]);
}, { limits: { monthly_tasks: 4, monthly_spend_cap_pence: 4, max_concurrent: 20 } }));

test("a burst is limited per person, failed tasks included, and passes after a minute", () => withFixture(async a => {
  for (let i = 0; i < 3; i++) await a.release(await taskOf(a.reserve(owner)));
  const r = await a.reserve(owner);
  assert.deepEqual([reason(r), r.data.retry_after_s], ["rate_limited", 60]);
  assert.equal((await a.reserve(other)).data.reserved, true);
  await a.db.query("UPDATE clearlist_ai_tasks SET reserved_at = reserved_at - interval '2 minutes' WHERE user_id = $1", [owner]);
  assert.equal((await a.reserve(owner)).data.reserved, true);
}, { limits: { tasks_per_minute: 3 } }));

test("each call holds its worst case until it ends, once; the task's ceiling, its calls, the day's cap and the global caps all hold", () => withFixture(async a => {
  const task = await taskOf(a.reserve(owner));
  assert.equal(reason(await a.call(task, PENNY + 1)), "task_ceiling");
  const one = await a.call(task, 0.6 * PENNY);
  assert.deepEqual(one.data, { allowed: true, spend_id: one.data.spend_id, reason: null, remaining_micro_usd: 0.4 * PENNY });
  assert.equal(reason(await a.call(task, 0.6 * PENNY)), "task_ceiling", "the first call is still held at its maximum");
  assert.equal((await a.end(one.data.spend_id, 100)).data.changed, true);
  assert.equal((await a.end(one.data.spend_id, 0)).data.changed, false, "ending twice changes nothing");
  assert.equal((await a.call(task, 0.6 * PENNY)).data.allowed, true);
  assert.equal(reason(await a.call(task, 1)), "call_limit");
  assert.equal(reason(await a.call(task, 1, "batch")), "purpose_disabled", "only standard calls");
  assert.deepEqual((await a.db.query("SELECT DISTINCT feature FROM clearlist_ai_spend")).rows, [{ feature: "assistant" }]);

  // Calls started together never pass the day's cap, whoever asks: 0.6p is held already, so 2p takes two more of 0.6p.
  await a.setLimits({ daily_cap_pence: 2, calls_per_task: 10 });
  const mine = await taskOf(a.reserve(owner)), theirs = await taskOf(a.reserve(other));
  const together = (await Promise.all([a.call(mine, 0.6 * PENNY), a.call(theirs, 0.6 * PENNY), a.call(theirs, 0.6 * PENNY)])).map(r => r.data);
  assert.deepEqual(together.map(r => r.allowed), [true, true, false]);
  assert.equal(reason(await a.call(mine, 0.3 * PENNY)), "feature_daily_cap");
  await a.setLimits({ daily_cap_pence: 100 });
  await a.setOps({ global_daily_cap_pence: 2 });
  assert.equal(reason(await a.call(mine, 0.3 * PENNY)), "global_daily_cap");
  await a.setOps({ global_daily_cap_pence: 1000, global_monthly_cap_pence: 2 });
  assert.equal(reason(await a.call(mine, 0.3 * PENNY)), "global_monthly_cap");
  await a.setOps({ global_monthly_cap_pence: 1000, breaker_open: true });
  assert.equal(reason(await a.call(mine, 0.3 * PENNY)), "breaker_open");
  await a.release(theirs);
  assert.equal(reason(await a.reserve(other)), "breaker_open");
}));

test("the switch, the consent and its wording are read again before every call", () => withFixture(async a => {
  const task = await taskOf(a.reserve(owner));
  await a.setFlag("purpose:assistant", "off");
  assert.equal(reason(await a.call(task)), "purpose_disabled");
  await a.setFlag("purpose:assistant", "beta");
  assert.equal(reason(await a.call(task)), "purpose_disabled");
  await a.addBeta(owner);
  assert.equal((await a.call(task)).data.allowed, true);
  assert.deepEqual((await a.agree(owner, null)).data, { feature: "assistant", version: 1, consented: false });
  assert.equal(reason(await a.call(task)), "consent_required");
  assert.equal(reason(await a.reserve(owner)), "consent_required");
  assert.equal((await a.agree(owner)).data.consented, true);
  await a.setLimits({ consent_version: 2 });
  assert.equal(reason(await a.reserve(owner)), "consent_required", "new wording asks again");
  assert.equal((await a.agree(owner, 1)).hint, "invalid_request", "the old wording can't be agreed to");
  assert.equal((await a.agree(owner, 2)).data.consented, true);
  assert.equal((await a.reserve(owner)).data.reserved, true);
  assert.equal((await a.agree(pending, 2)).hint, "account_unavailable");
  assert.equal((await a.svc("clearlist_ai_set_consent", { p_user: owner, p_feature: "inbox", p_version: 1 })).hint, "invalid_request");
}));

test("a server that dies mid-call: the task takes no more calls, lapses at the person's next request, and its money stays held", () => withFixture(async a => {
  const unit = randomUUID();
  const task = await taskOf(a.reserve(owner, unit));
  assert.equal((await a.call(task, 0.5 * PENNY)).data.allowed, true); // and nothing ends it
  assert.equal(reason(await a.reserve(owner)), "busy");
  await a.age(task, 11);
  assert.equal(reason(await a.call(task, 1)), "task_not_reserved");
  const next = await taskOf(a.reserve(owner));
  const [dead] = (await a.db.query("SELECT state, release_reason, cost_micro_usd::int AS cost FROM clearlist_ai_tasks WHERE id = $1", [task])).rows;
  assert.deepEqual(dead, { state: "released", release_reason: "orphaned", cost: 0.5 * PENNY });
  assert.equal((await a.settle(task)).state, "released", "a late settle charges nothing");
  await a.settle(next);
  // The same command may run again, on the same task: its ceiling and its calls carry over.
  const again = await a.reserve(owner, unit);
  assert.deepEqual([again.data.existing, again.data.task_id], [false, task]);
  assert.equal(reason(await a.call(task, 0.6 * PENNY)), "task_ceiling");
}, { limits: { max_concurrent: 1 } }));

test("the assistant's tasks never count against the inbox's month, and its failures never block a capture", () => withFixture(async a => {
  const before = (await a.balance(owner)).data.inbox;
  for (let i = 0; i < 2; i++) { const t = await taskOf(a.reserve(owner)); const c = await a.call(t); await a.end(c.data.spend_id, 1000); await a.settle(t); }
  assert.deepEqual((await a.balance(owner)).data.inbox, before);
  for (let i = 0; i < 4; i++) assert.equal((await a.reserve(owner, randomUUID(), "inbox")).data.reserved, true, "the free month's four");
  assert.equal((await a.reserve(owner, randomUUID(), "inbox")).data.reason, "quota_exhausted");
  assert.equal((await a.reserve(owner)).data.reserved, true, "nor the other way round");
  const t = await taskOf(a.reserve(other));
  for (const r of ["failed", "dead"]) { const x = await a.release(t, r); assert.deepEqual([x.ok, x.code], [false, "23514"], r); }
}));

test("the inbox's ledger answers the same with and without the file", async () => {
  const run = async f => {
    try {
      await f.setOps({ global_daily_cap_pence: 6, global_monthly_cap_pence: 1000 });
      await f.enable("ai");
      const ids = new Map(), out = [];
      const say = r => out.push(JSON.parse(JSON.stringify(r, (k, v) => typeof v === "string" && /^[0-9a-f-]{36}$/.test(v) ? (ids.has(v) || ids.set(v, `#${ids.size}`), ids.get(v)) : v)));
      const reserve = async (uid, unit, lane = "instant", feature = "inbox") => { const r = await f.svc("clearlist_ai_reserve", { p_user: uid, p_feature: feature, p_unit_ref: unit, p_lane: lane }); say(r); return r.data?.task_id; };
      await f.consent(owner);
      const t1 = await reserve(owner, "u1"), t2 = await reserve(owner, "u2", "overnight");
      await reserve(owner, "u1"); await reserve(other, "u1"); await reserve(owner, "u9", "instant", "scan"); await reserve(pending, "u8");
      const c1 = await f.begin(t1, 20000); say(c1);
      say(await f.begin(t1, 20000)); say(await f.begin(t2, 1000, { mode: "batch" })); say(await f.end(c1.data.spend_id, 5000)); say(await f.end(c1.data.spend_id, null));
      say(await f.svc("clearlist_ai_settle", { p_task: t1 })); say(await f.svc("clearlist_ai_release", { p_task: t2, p_reason: "failed" })); say(await f.begin(t1, 10));
      const t3 = await reserve(other, "u3"); say(await f.begin(t3, 10)); // no consent
      const more = []; for (const u of ["u4", "u5", "u6", "u7"]) more.push(await reserve(owner, u));
      for (const t of more.filter(Boolean)) say(await f.begin(t, 30000));
      await f.setOps({ breaker_open: true }); say(await f.begin(more[0], 10));
      await f.setFlag("ai", "off"); say(await f.begin(more[0], 10));
      say((await f.balance(owner)).data);
      say((await f.db.query("SELECT feature, unit_ref, tier, lane, state, ceiling_micro_usd, cost_micro_usd, release_reason FROM clearlist_ai_tasks ORDER BY unit_ref")).rows);
      say((await f.db.query("SELECT model, mode, state, max_cost_micro_usd, cost_micro_usd, tokens_in, tokens_out FROM clearlist_ai_spend ORDER BY id")).rows);
      say((await f.db.query("SELECT tier, monthly_tasks, instant_tasks, overnight_tasks, task_ceiling_pence, overnight_ceiling_pence, monthly_spend_cap_pence FROM clearlist_plan_tiers ORDER BY tier")).rows);
      return out;
    } finally { await f.db.close(); }
  };
  const [without, withIt] = [await run(await queueFixture({ skip: [AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION] })), await run(await queueFixture())];
  assert.deepEqual(withIt, without);
  const said = JSON.stringify(withIt);
  for (const r of ["quota_exhausted", "task_ceiling", "task_not_reserved", "consent_required", "global_daily_cap", "ai_disabled", "invalid_request", "account_unavailable"]) assert.ok(said.includes(r), `the script reaches ${r}`);
});

test("catalog: both tables are closed to clients, the new functions are pinned, and only the consent setter is callable, by the service role", () => withFixture(async a => {
  for (const table of ["clearlist_ai_feature_limits", "clearlist_ai_consents"]) {
    assert.equal((await a.db.query("SELECT relrowsecurity FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].relrowsecurity, true);
    for (const uid of [owner, other, stranger]) await assert.rejects(a.as(uid, `SELECT * FROM ${table}`), e => e.code === "42501", table);
    for (const role of ["anon", "authenticated"]) for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"]) {
      assert.equal((await a.db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok, false, `${role} ${priv} ${table}`);
    }
  }
  const fns = { "clearlist_ai_set_consent(uuid,text,integer)": true, "clearlist_ai_feature_consent_ok(uuid,text)": false, "clearlist_ai_feature_lease()": false,
    "clearlist_ai_reserve_feature(uuid,text,text,text)": false, "clearlist_ai_feature_refusal(clearlist_ai_tasks,text,bigint)": false,
    "clearlist_ai_reserve(uuid,text,text,text)": true, "clearlist_ai_call_begin(uuid,text,text,bigint)": true, "clearlist_ai_usage(uuid)": false };
  for (const [fn, service] of Object.entries(fns)) {
    const can = async role => (await a.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
    assert.deepEqual([await can("anon"), await can("authenticated"), await can("service_role")], [false, false, service], fn);
    assert.deepEqual((await a.db.query("SELECT proconfig FROM pg_proc WHERE oid = $1::regprocedure", [`public.${fn}`])).rows[0].proconfig, ['search_path=""'], fn);
  }
  // A person sees their own tasks and no one else's, whichever the feature.
  await taskOf(a.reserve(owner));
  assert.deepEqual([(await a.as(owner, "SELECT feature FROM clearlist_ai_tasks")).map(r => r.feature), await a.as(other, "SELECT feature FROM clearlist_ai_tasks")], [["assistant"], []]);
}));

test("a cap for the month holds for everybody together, from the first of the month, and leaves the day's and the shared caps as they were", () => withFixture(async a => {
  const cap = pence => a.db.query("UPDATE clearlist_ai_feature_limits SET monthly_total_cap_pence = $1 WHERE feature = 'assistant'", [pence]);
  const spent = async (feature, pence, at) => a.db.query(`INSERT INTO clearlist_ai_spend(feature, model, mode, state, max_cost_micro_usd, cost_micro_usd, at, ended_at)
    VALUES ($1, $2, 'standard', 'done', $3, $3, ${at}, ${at})`, [feature, HAIKU, pence * PENNY]);
  const month = "date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC'";
  // Last month's, and the inbox's of this month, don't count towards it.
  await spent("assistant", 50, `${month} - interval '1 second'`);
  await spent("inbox", 50, month);
  await cap(10);
  const mine = await taskOf(a.reserve(owner)), theirs = await taskOf(a.reserve(other));
  assert.equal((await a.call(mine, 0.5 * PENNY)).data.allowed, true);
  // The first second of this month does, and a call still running counts at its highest price: 9p + 0.5p held leaves 0.5p, whoever asks.
  await spent("assistant", 9, month);
  assert.equal(reason(await a.call(theirs, 0.6 * PENNY)), "feature_monthly_cap");
  assert.equal((await a.call(theirs, 0.5 * PENNY)).data.allowed, true);
  assert.equal(reason(await a.call(mine, 1)), "feature_monthly_cap");
  // 0 is a cap; none is none.
  await cap(0);
  assert.equal(reason(await a.call(mine, 1)), "feature_monthly_cap");
  await cap(null);
  await a.setOps({ global_monthly_cap_pence: 20 });
  assert.equal(reason(await a.call(mine, 1)), "global_monthly_cap", "the shared cap still holds");
  await a.setOps({ global_monthly_cap_pence: 1000 });
  assert.equal((await a.call(mine, 1)).data.allowed, true);
  await assert.rejects(cap(-1), e => e.code === "23514");
}, { limits: { calls_per_task: 5 } }));

test("deleting the account deletes its consent and tasks; what its calls cost stays, without the person, and still counts", () => withFixture(async a => {
  const task = await taskOf(a.reserve(owner));
  await a.call(task, 5000);
  await a.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
  assert.equal((await a.db.query("SELECT count(*)::int AS n FROM clearlist_ai_consents WHERE user_id = $1", [owner])).rows[0].n, 0);
  assert.equal((await a.db.query("SELECT count(*)::int AS n FROM clearlist_ai_tasks WHERE feature = 'assistant'")).rows[0].n, 0);
  assert.deepEqual((await a.db.query("SELECT user_id, task_id, feature, max_cost_micro_usd::int AS max FROM clearlist_ai_spend")).rows, [{ user_id: null, task_id: null, feature: "assistant", max: 5000 }]);
  await a.setLimits({ daily_cap_pence: 0 });
  assert.equal(reason(await a.call(await taskOf(a.reserve(other)), 1)), "feature_daily_cap");
}));
