// Smart Inbox operations (20261218110200_inbox_ops; docs/universal-inbox/BRIEF.md §5 "Operations", PLAN.md §3 and §5,
// batch S2-12): the catalog of what the file adds, the internal dashboard (service role only), the kill switches at the
// SQL level, the operator's recall and dead-letter requeue, notification preferences and the candidates S2-13 sends.
// Retention, export and account deletion are in inbox-retention.test.mjs.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { ACTORS, catalog, editor, OPS_CLIENT_RPCS, OPS_FLAGS, OPS_INTERNAL, OPS_OWNER_TABLES, OPS_SERVICE_RPCS, OPS_TABLES,
  OPS_TRIGGER_FUNCTIONS, OPS_VERSION, DISMISS_REVIEW_VERSION, S1_FIXES_VERSION, LOOSE_ENDS_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION, UNIVERSAL_WIDENED, other, owner, pending, queueFixture, textItem, tripAiFixture } from "./inbox-fixture.mjs";
import { baseDb, patch } from "./schema-fixture.mjs";
import { flightLd, pageWith, workerFixture } from "./inbox-worker-harness.mjs";

const ACTOR = "ops-test";
async function withFixture(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const denied = e => e.code === "42501";
const invalid = r => r.ok === false && r.hint === "invalid_request";
const ok = (r, label) => { assert.equal(r.ok, true, `${label ?? ""} ${r.message ?? ""}`); return r.data; };
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
/** The operator's log, oldest first, as "<actor> <action> <reason>". */
const opsLog = async f => (await f.db.query("SELECT actor || ' ' || action || ' ' || COALESCE(reason, '-') AS l FROM clearlist_inbox_ops_log ORDER BY id")).rows.map(r => r.l);
/** A user's call, with the DETAIL some refusals carry. */
const call = async (f, uid, fn, args = {}) => {
  const names = Object.keys(args);
  try {
    return { ok: true, data: (await f.as(uid, `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`, Object.values(args)))[0].r };
  } catch (e) { return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null }; }
};
/** One leased job of [uid]: a text captured and claimed. */
const leased = async (f, uid, text = `Item ${randomUUID()}`) => {
  const r = await f.submit(uid, [textItem(text)]);
  assert.equal(r.ok, true, r.message);
  const [job] = await f.claim();
  return job;
};
/** The worker's write of one automatic approval (a list.add_link of [domain]) for leased [job]: the state it was stored in. */
const writeAuto = async (f, job, domain = "link") => {
  const w = await f.must("inbox_worker_write", { p_job: job.job_id, p_token: job.lease_token,
    p_extraction: { kind: "det", schema_version: "link-v1", domain, draft: { title: "Da Enzo" } },
    p_actions: [{ ordinal: 0, kind: "list.add_link", payload: { new_ids: { item: randomUUID() }, url: "https://example.test/" },
      match: { policy_reasons: [] }, question: null, policy: "auto", state: "approved" }], p_domain: domain });
  const [row] = (await f.db.query("SELECT state, policy, match FROM inbox_actions WHERE id = $1", [w.actions[0].id])).rows;
  return { returned: w.actions[0].state, ...row };
};

// ── The catalog ─────────────────────────────────────────────────────────────────────────────────────────────────────

test("catalog: the new tables have RLS and exactly their policies and grants; every function is pinned, with exactly one caller role", () => withFixture(async ({ db }) => {
  const rls = (await db.query("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relname = ANY($1) AND relrowsecurity ORDER BY 1",
    [OPS_TABLES])).rows.map(r => r.relname);
  assert.deepEqual(rls, [...OPS_TABLES].sort());
  const policies = (await db.query(`SELECT tablename || ': ' || policyname || ' ' || permissive || ' ' || roles::text || ' ' || cmd AS p, qual
    FROM pg_policies WHERE schemaname = 'public' AND tablename = ANY($1) ORDER BY 1`, [OPS_TABLES])).rows;
  assert.deepEqual(policies.map(p => p.p), [
    ...OPS_TABLES.map(t => `${t}: clearlist: active account RESTRICTIVE {authenticated} ALL`),
    ...OPS_OWNER_TABLES.map(t => `${t}: ${t}: owner read PERMISSIVE {authenticated} SELECT`),
  ].sort());
  for (const p of policies.filter(p => p.p.includes("owner read"))) assert.equal(p.qual, "(owner_id = ( SELECT auth.uid() AS uid))");
  for (const table of OPS_TABLES) {
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"]) {
      const has = async role => (await db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok;
      assert.equal(await has("anon"), false, `anon ${priv} ${table}`);
      assert.equal(await has("authenticated"), OPS_OWNER_TABLES.includes(table) && priv === "SELECT", `authenticated ${priv} ${table}`);
      assert.equal(await has("service_role"), ["SELECT", "INSERT", "UPDATE", "DELETE"].includes(priv), `service_role ${priv} ${table}`);
    }
  }

  const fn = async sig => (await db.query(`SELECT prosecdef, proconfig, has_function_privilege('anon', oid, 'EXECUTE') AS anon,
    has_function_privilege('authenticated', oid, 'EXECUTE') AS auth, has_function_privilege('service_role', oid, 'EXECUTE') AS service
    FROM pg_proc WHERE oid = $1::regprocedure`, [`public.${sig}`])).rows[0];
  for (const sig of OPS_CLIENT_RPCS) assert.deepEqual(await fn(sig), { prosecdef: true, proconfig: ['search_path=""'], anon: false, auth: true, service: false }, sig);
  for (const sig of OPS_SERVICE_RPCS) assert.deepEqual(await fn(sig), { prosecdef: true, proconfig: ['search_path=""'], anon: false, auth: false, service: true }, sig);
  for (const sig of [...OPS_TRIGGER_FUNCTIONS, ...OPS_INTERNAL]) {
    const r = await fn(sig);
    assert.deepEqual([r.proconfig, r.anon, r.auth, r.service], [['search_path=""'], false, false, false], sig);
    assert.equal(r.prosecdef, false, `${sig} runs as its caller`);
  }
  // The backstop fires only for an automatic approval, before the payload check (alphabetical order of BEFORE triggers).
  const [trigger] = (await db.query("SELECT pg_get_triggerdef(oid) AS d FROM pg_trigger WHERE tgname = 'inbox_actions_auto_file_gate'")).rows;
  assert.match(trigger.d, /BEFORE INSERT OR UPDATE OF state, policy ON public\.inbox_actions FOR EACH ROW WHEN \(\(\(new\.state = 'approved'::text\) AND \(new\.policy = 'auto'::text\)\)\) EXECUTE FUNCTION inbox_hold_auto_file\(\)/);
  // The new flags start off; the hourly retention pass is scheduled outside the inbox-* names S1-02 owns.
  assert.deepEqual((await db.query("SELECT key, state FROM clearlist_inbox_flags WHERE key = ANY($1) ORDER BY key", [OPS_FLAGS])).rows,
    [...OPS_FLAGS].sort().map(key => ({ key, state: "off" })));
  assert.deepEqual((await db.query("SELECT schedule, command FROM cron.job WHERE jobname = 'clearlist-inbox-retention'")).rows,
    [{ schedule: "23 * * * *", command: "SELECT public.inbox_retention_purge()" }]);
  // No foreign key from the new tables into an inbox row (S1-01's "nothing outside points into the inbox" holds).
  const fks = (await db.query(`SELECT conrelid::regclass::text AS tbl, confrelid::regclass::text AS ref, confdeltype AS action FROM pg_constraint
    WHERE contype = 'f' AND conrelid::regclass::text = ANY($1) ORDER BY 1`, [OPS_TABLES])).rows;
  assert.deepEqual(fks, ["inbox_notifications", "inbox_notify_prefs", "inbox_storage_purge"].map(tbl => ({ tbl, ref: "auth.users", action: "c" })));
}));

test("non-destructive: the file only adds, and applies where pg_cron is missing", async () => {
  const before = await tripAiFixture({ skip: [OPS_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  const after = await tripAiFixture();
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    assert.deepEqual([...b].filter(k => !a.has(k) && !UNIVERSAL_WIDENED.test(k)), []);
    const sql = patch(OPS_VERSION);
    assert.doesNotMatch(sql, /CREATE EXTENSION|\bDROP\b|CREATE OR REPLACE|\bTRUNCATE\b/i);
    assert.deepEqual([...sql.matchAll(/ALTER TABLE ([\w.%]+)/g)].map(m => m[1]), ["public.%I"]);
  } finally { await before.db.close(); await after.db.close(); }
  // 20261218120000 (S1-15) replaces this file's retention pass in place, so a database that applies this file last has
  // neither.
  const { db } = await baseDb({ skip: [OPS_VERSION, S1_FIXES_VERSION, LOOSE_ENDS_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION, DISMISS_REVIEW_VERSION] });
  try {
    await db.exec("DROP SCHEMA cron CASCADE");
    await db.exec(patch(OPS_VERSION));
    assert.equal((await db.query("SELECT to_regclass('cron.job') AS r")).rows[0].r, null);
  } finally { await db.close(); }
});

// ── The dashboard ───────────────────────────────────────────────────────────────────────────────────────────────────

test("the dashboard is the service role's only: every client, anon included, is refused the reports and the operator's tables", () => withFixture(async f => {
  const reports = ["SELECT * FROM public.inbox_queue_health()", "SELECT * FROM public.inbox_cost_daily(30)", "SELECT * FROM public.inbox_cost_summary(30)",
    "SELECT public.inbox_ops_alerts()", "SELECT * FROM public.inbox_purge_claim(1)", "SELECT public.inbox_notify_candidates(10)",
    "SELECT public.inbox_set_flag('ai', 'on', 'me', NULL)", "SELECT public.inbox_set_breaker(false, 'me', NULL)",
    "SELECT public.inbox_requeue_dead(ARRAY[gen_random_uuid()], 'me', NULL)", "SELECT public.inbox_retention_purge()"];
  for (const [name, uid] of ACTORS) {
    for (const sql of [...reports, "SELECT * FROM clearlist_inbox_ops_log", "SELECT * FROM inbox_storage_purge"]) {
      await assert.rejects(f.as(uid, sql), denied, `${name}: ${sql}`);
    }
  }
  // The service role reads them all.
  for (const sql of reports.slice(0, 4)) await f.service(sql);
  // The internal helpers can't be reached even by the service role.
  await assert.rejects(f.service("SELECT public.clearlist_inbox_ops_alerts(now())"), denied);
  await assert.rejects(f.service("SELECT public.clearlist_inbox_retention_purge(now())"), denied);
}));

test("queue health, cost and alerts: depth by lane and state, spend by day and model, cost per successful import, holds, and what pages the operator", () => withFixture(async f => {
  // An empty inbox raises nothing.
  assert.deepEqual((await f.must("inbox_ops_alerts")).alerts, []);
  await f.open();
  await f.grant(owner);
  await f.consent(owner);
  const r = await f.submit(owner, [textItem("A receipt"), textItem("A broken page"), textItem("A stalled one")]);
  assert.equal(r.ok, true, r.message);
  const [a, b, c] = await f.claim("instant", 3);
  // Each reserves its task just before its first model call, as the worker does (S1-15).
  for (const job of [a, b, c]) await f.reserveJob(job);
  // a: one call (4,000 µ$ of a 10,000 maximum), filed and charged; b: one call that cost 3,000, then dead-lettered; c's worker vanished.
  await f.work(a, { calls: [{ max: 10000, cost: 4000 }], status: "ready", charge: true });
  const bc = ok(await f.begin(b.task_id, 10000));
  assert.equal(bc.allowed, true);
  await f.end(bc.spend_id, 3000);
  assert.equal((await f.fail(b.job_id, b.lease_token, "provider_4xx", false)).data.state, "dead");
  await f.expire(c.job_id);
  // Free Xavi runs out of tasks: the worker reserves for 4 of his 5 items and holds the 5th (S1-15: at reservation, not at
  // submit); the 4 are put back (AI paused, no attempt used) and are due again.
  await f.submitTexts(other, 5, "xavi");
  for (const job of await f.claim("instant", 5)) {
    if ((await f.reserveJob(job)).reserved) { await f.defer(job.job_id, job.lease_token, "breaker_open", 1); await f.due(job.job_id); }
  }
  // Owner's "Waiting" has no task yet: none is reserved until a worker needs the model for it.
  await f.submit(owner, [textItem("Waiting")]);

  const health = await f.must("inbox_queue_health");
  assert.deepEqual(health.map(h => [h.lane, h.state, h.jobs, h.ready, h.retrying, h.lease_expired]), [
    // done: a's job, and the held item's (its job ends with the hold, S1-15).
    ["instant", "pending", 5, 5, 0, 0], ["instant", "leased", 1, 0, 0, 1], ["instant", "dead", 1, 0, 0, 0], ["instant", "done", 2, 0, 0, 0]]);
  assert.ok(health.every(h => h.oldest_at && h.oldest_age_s >= 0));

  const today = new Date().toISOString().slice(0, 10);
  const daily = await f.must("inbox_cost_daily", { p_days: 1 });
  assert.deepEqual(daily.map(d => ({ ...d, day: d.day instanceof Date ? d.day.toISOString().slice(0, 10) : d.day })), [{
    day: today, model: "claude-sonnet-5-5", lane: "instant", mode: "standard", calls: 2, pending: 0, tokens_in: 2000, tokens_out: 400,
    cache_read_tokens: 0, cache_write_tokens: 0, cost_micro_usd: 7000, cost_pence: "0.5600" }]);
  const [summary] = await f.must("inbox_cost_summary", { p_days: 1 });
  assert.deepEqual({ ...summary, day: undefined }, { day: undefined, tasks: 7, settled: 1, released: 1, open: 5, instant_settled: 1, overnight_settled: 0,
    cost_micro_usd: 7000, cost_per_success_micro_usd: 7000, cost_pence: "0.5600", held_quota: 1, held_spend_cap: 0, held_consent: 0 });
  assert.equal((await f.must("inbox_cost_summary", { p_days: 30 })).length, 30, "one row a day, quiet days included");
  for (const days of [0, 401, null]) assert.equal(invalid(await f.svc("inbox_cost_daily", { p_days: days })), true, String(days));

  // The operator's own signals: a breaker, a hold for money, spend near the day's cap (1p at 0.8 $/£ is 8,000 µ$; 7,000 spent).
  await f.seedImport(other, { status: "quota_held", last_error: "spend_cap" });
  ok(await f.svc("inbox_set_breaker", { p_open: true, p_actor: ACTOR, p_reason: "provider_outage" }));
  await f.setOps({ usd_per_gbp: 0.8, global_daily_cap_pence: 1, global_monthly_cap_pence: 10 });
  const alerts = await f.must("inbox_ops_alerts");
  assert.deepEqual(alerts.alerts.map(x => [x.code, x.severity, x.value]), [
    ["dead_letter", "warning", 1], ["breaker_open", "warning", "provider_outage"], ["spend_daily", "warning", 7000], ["spend_cap_holds", "warning", 1]]);
  assert.equal(alerts.ok, false);
  assert.deepEqual(alerts.summary.holds, { quota_exhausted: 1, spend_cap: 1, consent: 0 });
  assert.deepEqual(alerts.summary.jobs, { pending: 5, leased: 1, lease_expired: 0, dead_24h: 1, dead: 1 });
  assert.deepEqual(alerts.summary.spend_micro_usd, { today: 7000, today_cap: 8000, month: 7000, month_cap: 80000 });
  assert.equal(alerts.summary.flags_on.ai, "on");
  await f.setOps({ usd_per_gbp: 0.7 });
  assert.equal((await f.must("inbox_ops_alerts")).alerts.find(x => x.code === "spend_daily").severity, "critical", "at the cap");
  // Eleven minutes on, nothing has moved: the queue is stale and the sweep never took the lease back.
  const later = (await f.db.query("SELECT public.clearlist_inbox_ops_alerts(now() + interval '11 minutes') AS r")).rows[0].r;
  const stale = later.alerts.find(x => x.code === "queue_stale");
  assert.ok(stale.value > 600 && stale.severity === "warning", JSON.stringify(stale));
  assert.deepEqual(later.alerts.find(x => x.code === "lease_expired"), { code: "lease_expired", severity: "warning", value: 1, threshold: 1 });
}));

// ── Kill switches ───────────────────────────────────────────────────────────────────────────────────────────────────

test("kill switches hold AI at the SQL level: the 'ai' flag and the breaker refuse every model call, and both changes are logged", () => withFixture(async f => {
  await f.open();
  await f.consent(owner);
  const job = await leased(f, owner);
  await f.reserveJob(job);
  const begin = async () => (await f.begin(job.task_id, 1000)).data;
  assert.equal((await begin()).allowed, true);

  assert.deepEqual(ok(await f.svc("inbox_set_flag", { p_key: "ai", p_state: "off", p_actor: ACTOR, p_reason: "incident" })),
    { key: "ai", from: "on", to: "off", changed: true });
  assert.deepEqual([(await begin()).allowed, (await begin()).reason], [false, "ai_disabled"]);
  assert.equal((await f.settings(owner)).data.flags.ai, false, "the apps see it");
  assert.equal(ok(await f.svc("inbox_set_flag", { p_key: "ai", p_state: "off", p_actor: ACTOR })).changed, false, "a repeat changes nothing");
  ok(await f.svc("inbox_set_flag", { p_key: "ai", p_state: "on", p_actor: ACTOR }));

  const opened = ok(await f.svc("inbox_set_breaker", { p_open: true, p_actor: ACTOR, p_reason: "provider_outage" }));
  assert.deepEqual([opened.open, opened.reason, opened.changed], [true, "provider_outage", true]);
  assert.deepEqual([(await begin()).allowed, (await begin()).reason], [false, "breaker_open"]);
  assert.equal((await f.ops()).breaker_open, true);
  const closed = ok(await f.svc("inbox_set_breaker", { p_open: false, p_actor: ACTOR }));
  assert.deepEqual([closed.open, closed.reason, closed.changed], [false, null, true]);
  assert.equal((await begin()).allowed, true);

  // A channel switched off refuses new items at the submit core.
  ok(await f.svc("inbox_set_flag", { p_key: "channel:ios_share", p_state: "off", p_actor: ACTOR }));
  const refused = await f.submit(owner, [textItem("After the switch")]);
  assert.deepEqual([refused.ok, refused.hint], [false, "channel_disabled"]);

  assert.deepEqual(await opsLog(f), [`${ACTOR} flag.set incident`, `${ACTOR} flag.set -`, `${ACTOR} breaker.opened provider_outage`,
    `${ACTOR} breaker.closed -`, `${ACTOR} flag.set -`]);
  for (const args of [{ p_key: "AI", p_state: "on" }, { p_key: "ai", p_state: "maybe" }, { p_key: "ai", p_state: "on", p_actor: "" },
    { p_key: "ai", p_state: "on", p_reason: "Not a code" }, { p_key: "x".repeat(65), p_state: "on" }]) {
    assert.equal(invalid(await f.svc("inbox_set_flag", { p_actor: ACTOR, p_reason: null, ...args })), true, JSON.stringify(args));
  }
  assert.equal(invalid(await f.svc("inbox_set_breaker", { p_open: null, p_actor: ACTOR, p_reason: null })), true);
}));

test("kill switches hold auto-filing at the SQL level: an automatic approval written under a lease waits for review while the flag is off, the owner hasn't opted in, or the domain is paused", () => withFixture(async f => {
  await f.open();
  await f.grant(owner);
  ok(await f.setSettings(owner, { smart_filing: true, auto_file: true }));

  // The 'auto_file' flag off (as seeded): stored as a proposal, the code added to the reasons, and the worker reads it back.
  let w = await writeAuto(f, await leased(f, owner));
  assert.deepEqual([w.returned, w.state, w.policy, w.match.policy_reasons], ["proposed", "proposed", "review", ["auto_file_off"]]);
  // On: filed as the worker asked.
  ok(await f.svc("inbox_set_flag", { p_key: "auto_file", p_state: "on", p_actor: ACTOR }));
  w = await writeAuto(f, await leased(f, owner));
  assert.deepEqual([w.returned, w.state, w.policy, w.match.policy_reasons], ["approved", "approved", "auto", []]);
  // A paused domain: review only, whatever else is on; another domain still files.
  ok(await f.svc("inbox_set_flag", { p_key: "pause:link", p_state: "on", p_actor: ACTOR }));
  w = await writeAuto(f, await leased(f, owner));
  assert.deepEqual([w.state, w.policy, w.match.policy_reasons], ["proposed", "review", ["domain_paused"]]);
  w = await writeAuto(f, await leased(f, owner), "receipt");
  assert.deepEqual([w.state, w.policy], ["approved", "auto"]);
  // Any domain can be paused, seeded or not.
  ok(await f.svc("inbox_set_flag", { p_key: "pause:receipt", p_state: "beta", p_actor: ACTOR }));
  await f.addBeta(owner);
  w = await writeAuto(f, await leased(f, owner), "receipt");
  assert.deepEqual([w.state, w.match.policy_reasons], ["proposed", ["domain_paused"]]);
  // The owner's own opt-in off.
  ok(await f.setSettings(owner, { auto_file: false }));
  w = await writeAuto(f, await leased(f, owner), "recipe");
  assert.deepEqual([w.state, w.match.policy_reasons], ["proposed", ["not_opted_in"]]);

  // Outside a lease nothing is touched (the device tests seed approvals this way); nor is the owner's own decision.
  const imp = await f.seedImport(owner, { status: "ready" });
  await f.seedExtraction(imp);
  const seeded = await f.seedAction(imp, { state: "approved", policy: "auto" });
  assert.deepEqual([seeded.state, seeded.policy], ["approved", "auto"]);
  const job = await leased(f, owner);
  await f.seedExtraction({ id: job.import_id, owner_id: owner });
  const proposal = await f.seedAction({ id: job.import_id, owner_id: owner }, { policy: "auto" });
  const confirmed = await call(f, owner, "inbox_decide", { p_action: proposal.id, p_decision: "confirm", p_payload: null, p_version: proposal.version });
  assert.equal(confirmed.ok, true, confirmed.message);
  assert.deepEqual([confirmed.data.action.state, confirmed.data.action.policy], ["approved", "auto"], "the person decided: not held");
}));

test("the worker follows the backstop: with every gate open a booking files, and once its domain is paused the next one waits for review", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const page = (url, ld) => { w.pages.set(url, pageWith([ld])); return url; };
    const first = await w.submitUrl(owner, page("https://airline.example/one", flightLd));
    await w.run({ thresholdMet: true });
    assert.deepEqual([(await w.importRow(first.import_id)).status, (await w.actions(first.import_id)).map(a => [a.state, a.policy])],
      ["ready", [["approved", "auto"]]]);
    ok(await w.svc("inbox_set_flag", { p_key: "pause:booking", p_state: "on", p_actor: ACTOR, p_reason: "bad_filings" }));
    const other = { ...flightLd, reservationNumber: "ZZ9PLR", reservationFor: { ...flightLd.reservationFor, flightNumber: "512",
      departureTime: "2027-02-03T07:45:00+00:00", arrivalTime: "2027-02-03T11:05:00+00:00" } };
    const second = await w.submitUrl(owner, page("https://airline.example/two", other));
    await w.run({ thresholdMet: true });
    const [act] = await w.actions(second.import_id);
    assert.equal((await w.importRow(second.import_id)).status, "needs_review", "the worker's status follows the stored state");
    assert.deepEqual([act.state, act.policy], ["proposed", "review"]);
    assert.ok(act.match.policy_reasons.includes("domain_paused"));
  } finally { await w.db.close(); }
});

test("recall: approvals no device has claimed go back to review (one domain or all), with an operator event each; claimed ones are left to undo", () => withFixture(async f => {
  const approved = async (domain, state = "approved") => {
    const imp = await f.seedImport(owner, { status: "ready", domain });
    await f.seedExtraction(imp, { domain });
    return f.seedAction(imp, { state, policy: "auto", ...(state === "applying" ? { claim_device: randomUUID(), claim_until: new Date(Date.now() + 3600e3).toISOString() } : {}) });
  };
  const link = await approved("link"), booking = await approved("booking"), claimed = await approved("link", "applying");
  const mine = await f.seedImport(other, { status: "ready", domain: "link" });
  await f.seedExtraction(mine);
  const reviewed = await f.seedAction(mine, { state: "approved", policy: "review" });

  assert.deepEqual(ok(await f.svc("inbox_recall_auto_approved", { p_actor: ACTOR, p_reason: "bad_filings", p_domain: "link" })), { recalled: 1, more: false });
  const row = async id => (await f.db.query("SELECT state, policy, version, match FROM inbox_actions WHERE id = $1", [id])).rows[0];
  const l = await row(link.id);
  assert.deepEqual([l.state, l.policy, l.version, l.match.policy_reasons], ["proposed", "review", link.version + 1, ["recalled"]]);
  assert.equal((await f.importRow(link.import_id)).status, "needs_review");
  assert.equal((await row(booking.id)).state, "approved", "another domain is left");
  assert.deepEqual(ok(await f.svc("inbox_recall_auto_approved", { p_actor: ACTOR, p_reason: null, p_domain: null })), { recalled: 1, more: false });
  assert.equal((await row(booking.id)).state, "proposed");
  assert.equal((await row(claimed.id)).state, "applying", "a device holds it: undo is the way back");
  assert.equal((await row(reviewed.id)).state, "approved", "a person approved it: not an automatic filing");
  assert.equal(await count(f, "inbox_events", "actor = 'operator' AND event = 'action.recalled'"), 2);
  assert.deepEqual(await opsLog(f), [`${ACTOR} actions.recalled bad_filings`, `${ACTOR} actions.recalled -`]);
  assert.equal(invalid(await f.svc("inbox_recall_auto_approved", { p_actor: ACTOR, p_reason: null, p_domain: "Link!" })), true);
}));

// ── Dead letters ────────────────────────────────────────────────────────────────────────────────────────────────────

test("requeue: an operator sends dead jobs back lazily (no task until the first model call) and an operator event; anything else is skipped with its reason", () => withFixture(async f => {
  await f.open();
  const r = await f.submit(owner, [textItem("Dies"), textItem("Finishes")]);
  assert.equal(r.ok, true, r.message);
  const [dead, done] = await f.claim("instant", 2);
  // It died after a model call, so it had reserved its task (S1-15).
  await f.reserveJob(dead);
  await f.fail(dead.job_id, dead.lease_token, "provider_4xx", false);
  await f.complete(done.job_id, done.lease_token, "needs_review");
  const before = (await f.tasks(owner)).find(t => t.id === dead.task_id);
  assert.deepEqual([before.state, before.release_reason, (await f.importRow(dead.import_id)).status], ["released", "dead", "failed"]);

  // Pat's account is being deleted: his dead job stays.
  const patImport = await f.seedImport(pending, { status: "failed" });
  const [patJob] = (await f.db.query("INSERT INTO inbox_jobs(import_id, lane, state) VALUES ($1, 'instant', 'dead') RETURNING id", [patImport.id])).rows;
  // A file whose original is past retention can't be read again.
  const file = await f.seedImport(owner, { kind: "file", status: "failed", content_hash: "b".repeat(64) });
  await f.seedAttachment(file, { deleted_at: new Date().toISOString() }, { object: false });
  const [fileJob] = (await f.db.query("INSERT INTO inbox_jobs(import_id, lane, state) VALUES ($1, 'instant', 'dead') RETURNING id", [file.id])).rows;
  const missing = randomUUID();

  const out = ok(await f.svc("inbox_requeue_dead", { p_jobs: [dead.job_id, done.job_id, missing, dead.job_id, patJob.id, fileJob.id],
    p_actor: ACTOR, p_reason: "provider_fixed" }));
  assert.deepEqual(out, {
    requeued: [{ job_id: dead.job_id, import_id: dead.import_id, lane: "instant" }],
    skipped: [{ job_id: done.job_id, reason: "not_dead" }, { job_id: missing, reason: "not_found" }, { job_id: patJob.id, reason: "account_unavailable" },
      { job_id: fileJob.id, reason: "original_purged" }],
  });
  const [job] = await f.jobsOf(dead.import_id);
  assert.deepEqual([job.state, job.attempts, job.last_error, job.task_id, job.lease_token], ["pending", 0, null, null, null], "lazy: no task yet");
  const after = (await f.tasks(owner)).find(t => t.id === dead.task_id);
  assert.deepEqual([after.state, after.release_reason], ["released", "dead"], "the released task stays released until the worker reserves");
  const imp = await f.importRow(dead.import_id);
  assert.deepEqual([imp.status, imp.last_error], ["queued", null]);
  const [event] = (await f.db.query("SELECT actor, detail FROM inbox_events WHERE import_id = $1 AND event = 'job.requeued'", [dead.import_id])).rows;
  assert.deepEqual(event, { actor: "operator", detail: { job_id: dead.job_id, attempts: 1, error: "provider_4xx", lane: "instant" } });
  assert.deepEqual(await opsLog(f), [`${ACTOR} jobs.requeued provider_fixed`]);
  assert.deepEqual((await f.db.query("SELECT detail FROM clearlist_inbox_ops_log")).rows[0].detail, { asked: 6, requeued: 1, skipped: 4 });

  // Again: it's no longer dead. And the worker takes it as any other job.
  assert.deepEqual(ok(await f.svc("inbox_requeue_dead", { p_jobs: [dead.job_id], p_actor: ACTOR })).skipped, [{ job_id: dead.job_id, reason: "not_dead" }]);
  const [again] = await f.claim();
  assert.equal(again.job_id, dead.job_id);
  await f.reserveJob(again);
  const reserved = (await f.tasks(owner)).find(t => t.id === dead.task_id);
  assert.deepEqual([reserved.state, reserved.release_reason], ["reserved", null], "the worker's reservation takes the import's task again, in place");
  assert.equal(ok(await f.complete(again.job_id, again.lease_token, "needs_review")).status, "needs_review");

  for (const args of [{ p_jobs: [] }, { p_jobs: null }, { p_jobs: [dead.job_id], p_actor: null }, { p_jobs: Array.from({ length: 501 }, randomUUID) }]) {
    assert.equal(invalid(await f.svc("inbox_requeue_dead", { p_actor: ACTOR, p_reason: null, ...args })), true);
  }
  await assert.rejects(f.as(owner, "SELECT public.inbox_requeue_dead(ARRAY[$1::uuid], 'me', NULL)", [dead.job_id]), denied);
}));

// ── Notification preferences ────────────────────────────────────────────────────────────────────────────────────────

test("notification preferences: defaults, the device's zone, partial changes, whole refusals, each caller their own", () => withFixture(async f => {
  const get = uid => call(f, uid, "inbox_get_notify_prefs");
  const set = (uid, prefs) => call(f, uid, "inbox_set_notify_prefs", { p_prefs: prefs === null ? null : JSON.stringify(prefs) });
  assert.deepEqual(ok(await get(owner)), { digest: false, digest_time: "08:00", time_zone: "Europe/London", time_zone_source: "default",
    urgent_alerts: true, next_digest_at: null });
  // A capture from New York: the digest follows the device until a zone is set.
  await f.seedImport(owner, { source: { time_zone: "America/New_York" } });
  assert.deepEqual([ok(await get(owner)).time_zone, ok(await get(owner)).time_zone_source], ["America/New_York", "device"]);

  const set1 = ok(await set(owner, { digest: true, digest_time: "18:30", time_zone: "Europe/Paris", urgent_alerts: false }));
  assert.deepEqual({ ...set1, next_digest_at: undefined }, { digest: true, digest_time: "18:30", time_zone: "Europe/Paris", time_zone_source: "set",
    urgent_alerts: false, next_digest_at: undefined });
  const next = new Date(set1.next_digest_at);
  assert.ok(next > new Date() && next - new Date() <= 24 * 3600e3, set1.next_digest_at);
  assert.equal(new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Paris", hour: "2-digit", minute: "2-digit" }).format(next), "18:30");
  // The on/off switches are the settings' own: inbox_get_settings agrees.
  const settings = ok(await f.settings(owner));
  assert.deepEqual([settings.digest, settings.urgent_alerts], [true, false]);
  // Keys left out keep their value; null follows the device again.
  assert.deepEqual(ok(await set(owner, { urgent_alerts: true })).digest_time, "18:30");
  assert.deepEqual([ok(await set(owner, { time_zone: null })).time_zone_source], ["device"]);
  const kept = ok(await get(owner));
  for (const bad of [{ digest: "yes" }, { digest_time: "24:00" }, { digest_time: "8:00" }, { digest_time: "08:00:30" }, { time_zone: "Mars/Olympus" },
    { time_zone: "../etc/passwd" }, { time_zone: 1 }, { digest: true, extra: 1 }, [], null, "digest"]) {
    const r = typeof bad === "string" ? await call(f, owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify(bad) }) : await set(owner, bad);
    assert.equal(invalid(r), true, JSON.stringify(bad));
  }
  assert.deepEqual(ok(await get(owner)), kept, "a refusal changes nothing");
  assert.deepEqual(ok(await set(owner, {})), kept, "nothing to change");
  assert.equal(await count(f, "inbox_events", "owner_id = $1 AND event = 'notify_prefs.updated'", [owner]), 3);

  // Each caller their own: Xavi's are untouched and he reads none of Olive's rows.
  assert.equal(ok(await get(other)).digest, false);
  assert.deepEqual(await f.as(other, "SELECT owner_id FROM inbox_notify_prefs"), []);
  assert.deepEqual((await f.as(owner, "SELECT owner_id FROM inbox_notify_prefs")).map(r => r.owner_id), [owner]);
  for (const uid of [pending]) {
    assert.equal((await get(uid)).hint, "account_unavailable");
    assert.equal((await set(uid, { digest: true })).hint, "account_unavailable");
  }
  await assert.rejects(f.as(null, "SELECT public.inbox_get_notify_prefs()"), denied);
}));

// ── Notification candidates ─────────────────────────────────────────────────────────────────────────────────────────

const today = () => new Date().toISOString().slice(0, 10);
const at = (day, time) => `${day}T${time}Z`;
const tomorrow = () => new Date(Date.now() + 86400e3).toISOString().slice(0, 10);
const candidates = async (f, now, limit = 200) =>
  (await f.db.query("SELECT public.clearlist_inbox_notify_candidates($1::timestamptz, $2) AS r", [now, limit])).rows[0].r;
const record = (f, uid, kind, ref) => f.svc("inbox_notify_record", { p_owner: uid, p_kind: kind, p_ref: ref });
/** An import of [uid] waiting for review with one proposal of [kind] ([row]: the action's other columns). */
const proposal = async (f, uid, kind = "receipt.create", row = {}, imp = {}) => {
  const i = await f.seedImport(uid, { status: "needs_review", ...imp });
  await f.seedExtraction(i);
  return { imp: i, action: await f.seedAction(i, { kind, payload: { new_ids: {} }, ...row }) };
};

test("digest candidates: due in the account's own zone, grouped, low-value items suppressed, at most once a day, and only when something new needs the person", () => withFixture(async f => {
  ok(await f.setSettings(owner, { digest: true }));
  ok(await call(f, owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ digest_time: "08:00", time_zone: "UTC" }) }));
  const q = await proposal(f, owner, "trip.add_plans", { question: { kind: "which_trip", prompt: "Which trip?", options: [] } });
  const r = await proposal(f, owner, "receipt.create");
  const l = await proposal(f, owner, "list.add_link");
  const failed = await f.seedImport(owner, { status: "failed", last_error: "no_extractor" });
  const expired = await f.seedImport(owner, { status: "failed", last_error: "hold_expired" });
  const consent = await f.seedImport(owner, { status: "consent_held" });
  const held = await f.seedImport(owner, { status: "quota_held", last_error: "quota_exhausted" });
  for (const status of ["ready", "filed", "queued", "duplicate", "dismissed"]) await f.seedImport(owner, { status });
  const nine = at(today(), "09:00:00");

  // The operator's switch is off as seeded: nothing.
  assert.deepEqual((await candidates(f, nine)).digest, []);
  ok(await f.svc("inbox_set_flag", { p_key: "notify:digest", p_state: "on", p_actor: ACTOR }));
  assert.deepEqual((await candidates(f, at(today(), "07:59:00"))).digest, [], "not yet 08:00 in UTC");
  const [d] = (await candidates(f, nine)).digest;
  assert.deepEqual({ ...d, groups: undefined }, { owner_id: owner, local_day: today(), time_zone: "UTC", unresolved: 7, total: 7, new: 7, groups: undefined });
  assert.deepEqual(d.groups.map(g => [g.group, g.count, g.new, g.low_value, g.import_ids]), [
    ["questions", 1, 1, false, [q.imp.id]], ["review", 1, 1, false, [r.imp.id]], ["couldnt_read", 1, 1, false, [failed.id]],
    ["needs_consent", 1, 1, false, [consent.id]], ["links", 1, 1, true, [l.imp.id]], ["on_hold", 1, 1, true, [held.id]],
    ["expired", 1, 1, true, [expired.id]]]);
  // The account's zone decides "due": 09:00 UTC is 04:00 in New York.
  ok(await call(f, owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ time_zone: "America/New_York" }) }));
  assert.deepEqual((await candidates(f, nine)).digest, []);
  ok(await call(f, owner, "inbox_set_notify_prefs", { p_prefs: JSON.stringify({ time_zone: "UTC" }) }));

  // S2-13 records it before sending: once a day.
  assert.equal(ok(await record(f, owner, "digest", { local_day: today(), items: 7 })).recorded, true);
  assert.deepEqual(ok(await record(f, owner, "digest", { local_day: today(), items: 7 })), { recorded: false, id: null });
  assert.deepEqual((await candidates(f, nine)).digest, []);
  // Tomorrow, nothing new: the same backlog isn't sent again.
  const nineTomorrow = at(tomorrow(), "09:00:00");
  assert.deepEqual((await candidates(f, nineTomorrow)).digest, []);
  // Something new but low-value (a link waiting for a list): still nothing.
  await proposal(f, owner, "list.add_link");
  assert.deepEqual((await candidates(f, nineTomorrow)).digest, []);
  // Something new that needs the person: a digest, with the backlog counted and the new items marked.
  const fresh = await proposal(f, owner, "receipt.create");
  const [d2] = (await candidates(f, nineTomorrow)).digest;
  assert.deepEqual([d2.local_day, d2.total, d2.new], [tomorrow(), 9, 2]);
  assert.deepEqual(d2.groups.find(g => g.group === "review"), { group: "review", count: 2, new: 1, low_value: false, import_ids: [fresh.imp.id, r.imp.id] });
  // An item an urgent alert already covered, unchanged since, is left out.
  ok(await record(f, owner, "urgent", { action_id: fresh.action.id, reason: "cancellation" }));
  assert.deepEqual((await candidates(f, nineTomorrow)).digest, [], "the only new item was alerted already");

  // Only low-value items, the digest off, or an account being deleted: nothing.
  ok(await f.setSettings(other, { digest: true }));
  await proposal(f, other, "list.add_link");
  await f.seedImport(other, { status: "quota_held", last_error: "quota_exhausted" });
  await f.seedSettings(pending, { digest: true });
  await f.seedImport(pending, { status: "failed", last_error: "no_extractor" });
  ok(await f.setSettings(editor, { digest: false }));
  await f.seedImport(editor, { status: "failed", last_error: "no_extractor" });
  assert.deepEqual((await candidates(f, nineTomorrow)).digest.map(x => x.owner_id), []);
  for (const [kind, ref] of [["digest", { local_day: "2026-02-30" }], ["digest", { local_day: today(), extra: 1 }], ["weekly", { local_day: today() }],
    ["urgent", { action_id: "nope", reason: "cancellation" }], ["urgent", { action_id: fresh.action.id, reason: "Bad reason" }]]) {
    assert.equal(invalid(await record(f, owner, kind, ref)), true, JSON.stringify(ref));
  }
  assert.equal((await record(f, other, "urgent", { action_id: fresh.action.id, reason: "cancellation" })).hint, "not_found", "not Xavi's action");
}));

test("urgent candidates: a cancellation, a moved time or a conflicting date, soon and recent, once each and at most five a day", () => withFixture(async f => {
  const day = n => new Date(Date.now() + n * 86400e3).toISOString().slice(0, 10);
  const instant = n => `${day(n)}T09:00:00+00:00`;
  // A cancellation: its booking's legs (the entity's current version) are in five days.
  const origin = await f.seedImport(owner, { status: "filed" });
  await f.seedExtraction(origin);
  const plan = randomUUID();
  const originAction = await f.seedAction(origin, { kind: "trip.add_plans", state: "applied", payload: { new_ids: { plans: [plan] }, plans: [{ kind: "flight", title: "LGW to LIS" }] } });
  const cancel = await proposal(f, owner, "trip.cancel_plans", { payload: { new_ids: {}, target: { action: originAction.id }, plans: [{ id: plan }] } });
  const [entity] = (await f.db.query("INSERT INTO inbox_entities(owner_id, kind, origin_import, origin_action) VALUES ($1, 'booking', $2, $3) RETURNING id",
    [owner, origin.id, originAction.id])).rows;
  await f.db.query(`INSERT INTO inbox_entity_versions(owner_id, entity_id, import_id, relation, version, snapshot) VALUES
    ($1, $2, $3, 'origin', 1, $4), ($1, $2, $5, 'uncertain', NULL, NULL)`,
    [owner, entity.id, origin.id, JSON.stringify({ v: 1, kind: "booking", provider: [], price: null, legs: [{ plan, kind: "flight", number: "SK214",
      title: "LGW to LIS", starts_at: instant(5) }] }), cancel.imp.id]);
  // An update moving a plan's time tomorrow; a new plan whose dates conflict with the trip it matched, in three days.
  const moved = await proposal(f, owner, "trip.update_plans", { payload: { new_ids: {}, target: { action: originAction.id },
    plans: [{ id: plan, changes: [{ field: "starts_at", from: instant(1), to: `${day(1)}T11:00:00+00:00` }] }] } });
  const conflict = await proposal(f, owner, "trip.add_plans", { match: { conflicts: ["date_mismatch"], policy_reasons: ["conflict"] },
    payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "hotel", title: "Casa", start_date: day(3) }] } });
  // Not urgent: a title-only update, a conflict 90 days out, a move ten days ago, a receipt, a plain booking.
  await proposal(f, owner, "trip.update_plans", { payload: { new_ids: {}, target: { action: originAction.id },
    plans: [{ id: plan, changes: [{ field: "title", from: "A", to: "B" }] }] } });
  await proposal(f, owner, "trip.add_plans", { match: { conflicts: ["date_mismatch"] }, payload: { new_ids: { plans: [randomUUID()] },
    plans: [{ kind: "hotel", title: "Later", start_date: day(90) }] } });
  await proposal(f, owner, "trip.update_plans", { payload: { new_ids: {}, target: { action: originAction.id },
    plans: [{ id: plan, changes: [{ field: "start_date", from: day(-12), to: day(-10) }] }] } });
  await proposal(f, owner, "receipt.create");
  await proposal(f, owner, "trip.add_plans", { payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "event", title: "Gig", start_date: day(2) }] } });
  const now = new Date().toISOString();

  assert.deepEqual((await candidates(f, now)).urgent, [], "the operator's switch is off as seeded");
  ok(await f.svc("inbox_set_flag", { p_key: "notify:urgent", p_state: "on", p_actor: ACTOR }));
  const urgent = (await candidates(f, now)).urgent;
  assert.deepEqual(urgent.map(u => [u.action_id, u.reason, u.kind, u.owner_id, u.import_id]), [
    [cancel.action.id, "cancellation", "trip.cancel_plans", owner, cancel.imp.id],
    [moved.action.id, "schedule_change", "trip.update_plans", owner, moved.imp.id],
    [conflict.action.id, "time_conflict", "trip.add_plans", owner, conflict.imp.id]]);
  // Two days on, they are no longer news (the digest carries them).
  assert.deepEqual((await candidates(f, new Date(Date.now() + 49 * 3600e3).toISOString())).urgent, []);
  // Recorded: once each.
  for (const u of urgent) assert.equal(ok(await record(f, owner, "urgent", { action_id: u.action_id, reason: u.reason })).recorded, true);
  assert.equal(ok(await record(f, owner, "urgent", { action_id: cancel.action.id, reason: "cancellation" })).recorded, false);
  assert.deepEqual((await candidates(f, now)).urgent, []);

  // At most five an account in 24 hours (three sent already); another account isn't affected; urgent alerts off means none.
  const more = [];
  for (let i = 0; i < 3; i++) more.push((await proposal(f, owner, "trip.add_plans", { match: { conflicts: ["date_mismatch"] },
    payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "hotel", title: `H${i}`, start_date: day(2) }] } })).action.id);
  const xavi = await proposal(f, other, "trip.cancel_plans", { payload: { new_ids: {}, target: { action: originAction.id }, plans: [{ id: randomUUID() }] } });
  const mute = await proposal(f, editor, "trip.cancel_plans", { payload: { new_ids: {}, target: { action: originAction.id }, plans: [{ id: randomUUID() }] } });
  ok(await f.setSettings(editor, { urgent_alerts: false }));
  assert.ok(mute.action.id);
  const next = (await candidates(f, now)).urgent;
  assert.deepEqual(next.map(u => u.action_id), [...more.slice(0, 2), xavi.action.id]);
  assert.equal(invalid(await f.svc("inbox_notify_candidates", { p_limit: 0 })), true);
  assert.equal(ok(await f.svc("inbox_notify_candidates", { p_limit: 1 })).urgent.length, 1);
}));
