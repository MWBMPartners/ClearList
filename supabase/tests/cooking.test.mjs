import assert from "node:assert/strict";
import test from "node:test";
import {
  A, cookPlan, cookPlanVectors, D, G, GA, GE, GV, id, INVALID, J, K, LE, mealsFixture, NOT_ON_LIST, O, refused, replay, READ_ONLY, X,
} from "./meals-fixture.mjs";

// Cooking together (20261226110000_cooking_sessions; docs/clearlist-v2/ARCHITECTURE.md A6; android/docs/API_CONTRACT.md §16.6).

const STEPS = JSON.parse(cookPlan()).steps;
let taps = 700;
const tap = (kind, step, ago = 0, seen) => ({ id: id(taps++), kind, step, ago, ...(seen === undefined ? {} : { seen }) });
/** The server stamps each call as it arrives, so a busy machine puts a few seconds between two replies. */
const near = (got, want) => assert.ok(got <= want && want - got <= 20, `${got} is not just before ${want}`);
const states = reply => replay(STEPS, reply.events, reply.now);

test("the replay used below answers as CookPlan.live does, on the shared vectors", () => {
  const steps = cookPlanVectors.livePlan.steps;
  let checked = 0;
  for (const c of cookPlanVectors.live) {
    if (c.plan || c.livePlan) continue;
    const got = replay(steps, c.events.map(([kind, step, at, by]) => ({ kind, step, at, by })), c.now);
    for (const [step, { late, ...expected }] of Object.entries(c.steps ?? {})) {
      for (const [field, value] of Object.entries(expected)) { assert.deepEqual(got[step][field], value, `${c.case}: ${step}.${field}`); checked++; }
    }
  }
  assert.ok(checked > 100, String(checked));
});

test("starting: an owner or editor, one session a project, joined by whoever taps Start next; nothing for outsiders", async () => {
  const f = await mealsFixture();
  try {
    const none = (await f.sync(GV, J, null)).data;
    assert.deepEqual([none.sessionId, none.projectId, typeof none.now], [null, J, "number"]);
    const first = (await f.start(GE, J, [GA, GE])).data;
    assert.deepEqual([first.started, first.projectId, first.plan, first.events, first.endedAt], [true, J, first.plan, [], null]);
    assert.deepEqual(first.cooks, [{ id: GA, onProject: true }, { id: GE, onProject: true }]);
    assert.equal(first.expiresAt, JSON.parse(first.plan).serveAt + 12 * 3600);
    // Gail taps Start at the same moment, with another plan: the same session, and the first plan.
    const second = (await f.start(GA, J, [GA], cookPlan({ equipment: {} }))).data;
    assert.deepEqual([second.started, second.sessionId, second.plan, second.cooks], [false, first.sessionId, first.plan, first.cooks]);
    // A viewer watches; someone on another list of the group, and a stranger, get one answer for any project.
    assert.deepEqual((await f.sync(GV, J, null)).data.sessionId, first.sessionId);
    for (const r of [await f.start(GV, J, [GA]), await f.sync(GV, J, first.sessionId, 0, [tap("started", "a/chop")]), await f.end(GV, J, first.sessionId)]) {
      refused(assert, r, "42501", READ_ONLY, "read_only");
    }
    for (const uid of [LE, X]) for (const project of [J, id(999)]) {
      for (const r of [await f.start(uid, project, [uid]), await f.sync(uid, project, null), await f.sync(uid, project, first.sessionId), await f.end(uid, project, first.sessionId)]) {
        refused(assert, r, "42501", NOT_ON_LIST, "forbidden");
      }
    }
    refused(assert, await f.sync(D, J, null), "42501", NOT_ON_LIST, "account_unavailable");
    // On their own project, a session of someone else's is simply not there.
    const probe = (await f.sync(LE, K, first.sessionId)).data;
    assert.deepEqual([probe.sessionId, probe.plan, probe.events], [null, undefined, undefined]);
    // Not a project; a cook who can't edit it; more than 20 starts a day.
    refused(assert, await f.start(O, A, [O]), "23514", /^clearlist_cook: /, "not_a_project");
    for (const cook of [GV, LE, X, id(999)]) refused(assert, await f.start(O, K, [O, cook]), "23514", /^clearlist_cook: /, "not_a_cook");
    await f.tx(async () => {
      for (let i = 0; i < 20; i++) { const s = (await f.start(O, K, [O])).data; assert.equal(s.started, true); await f.end(O, K, s.sessionId); }
      refused(assert, await f.start(O, K, [O]), "23514", /^clearlist_cook: /, "too_many");
      assert.equal((await f.start(GE, K, [GE])).data.started, true);
    });
  } finally { await f.db.close(); }
});

test("the plan: only the keys everyone may read, inside its limits; a dietary note can't travel in it", async () => {
  const f = await mealsFixture();
  try {
    const step = extra => ({ ...STEPS[0], ...extra }), dish = extra => ({ key: "a", title: "secret", servings: 4, ingredients: [], ...extra });
    const now = Math.floor(Date.now() / 1000);
    const bad = ["", "secret", "[]", "null", cookPlan({ version: 2 }), cookPlan({ dietary: ["secret"] }), cookPlan({ dishes: [dish({ dietary: ["secret"] })] }),
      cookPlan({ steps: [step({ note: "secret" })] }), cookPlan({ dishes: [] }), cookPlan({ steps: [] }), cookPlan({ steps: [step(), step()] }),
      cookPlan({ steps: [step({ minutes: 0 })] }), cookPlan({ steps: [step({ minutes: "10" })] }), cookPlan({ steps: [step({ id: "" })] }), cookPlan({ steps: [step({ handsOn: 1 })] }),
      cookPlan({ steps: [step({ after: [1] })] }), cookPlan({ steps: [step({ after: "x" })] }), cookPlan({ steps: ["secret"] }), cookPlan({ dishes: [dish({ ingredients: [{}] })] }),
      cookPlan({ serveAt: now + 700000 }), cookPlan({ serveAt: now - 90000 }), cookPlan({ serveAt: 1.5 }), cookPlan({ serveAt: null }), cookPlan({ equipment: { oven: 101 } }),
      cookPlan({ equipment: [] }), cookPlan({ steps: Array.from({ length: 201 }, (_, i) => step({ id: `s${i}` })) }), cookPlan({ steps: [step({ text: "s".repeat(300000) })] })];
    for (const plan of bad) refused(assert, await f.start(O, J, [O], plan), "22023", INVALID, "invalid_request");
    for (const cooks of [null, [], [O, O], [O, null], Array.from({ length: 21 }, (_, i) => id(800 + i))]) refused(assert, await f.start(O, J, cooks), "22023", INVALID, "invalid_request");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM cooking_sessions")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("two people finish one step, offline and out of order, with repeats: every phone ends on the same answer", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA, GE])).data.sessionId;
    await f.age(s, 3600);
    await f.sync(GA, J, s, 0, [tap("started", "a/chop", 1800)]);
    // Gene finished it 20 minutes ago while offline; Gail finished it 10 minutes ago and is the first to reach the server.
    const gail = tap("finished", "a/chop", 600), gene = tap("finished", "a/chop", 1200);
    await f.sync(GA, J, s, 1, [gail]);
    const bake = tap("started", "a/bake", 500);
    await f.sync(GA, J, s, 2, [bake]);
    const late = (await f.sync(GE, J, s, 1, [gene])).data;
    assert.deepEqual(late.events.map(e => [e.seq, e.by]), [[2, GA], [3, GA], [4, GE]]);
    // The same calls again, and all of them mixed in one: nothing is added.
    for (const events of [[gene], [bake, gail], [gene, gene]]) for (const uid of [GA, GE]) assert.equal((await f.sync(uid, J, s, 0, events)).data.events.length, 4);
    const everyone = [];
    for (const uid of [O, GA, GE, GV]) everyone.push((await f.sync(uid, J, s)).data);
    for (const reply of everyone) assert.deepEqual(reply.events, everyone[0].events);
    // The first to finish is who finished it; the oven timer is untouched by the late tap.
    const now = states(everyone[0]);
    assert.deepEqual([now["a/chop"].status, now["a/chop"].by], ["done", GE]);
    near(now["a/chop"].doneAt, everyone[0].now - 1200);
    assert.equal(now["a/bake"].status, "running");
    near(now["a/bake"].endsAt, everyone[0].now - 500 + 2400);
    // In any order of arrival the replay is the same.
    const events = everyone[0].events;
    for (const order of [[3, 2, 1, 0], [1, 3, 0, 2]]) assert.deepEqual(replay(STEPS, order.map(i => events[i]), everyone[0].now), now);
    // One id twice in one call is one tap.
    const twice = tap("paused", "a/bake");
    assert.equal((await f.sync(GA, J, s, 4, [twice, twice])).data.events.length, 1);
  } finally { await f.db.close(); }
});

test("wrong clocks: no phone's clock is used; a tap is never in the future, before the session, or before what its sender had seen", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA, GE])).data;
    await f.age(s.sessionId, 1000);
    const sync = (uid, after, events) => f.sync(uid, J, s.sessionId, after, events).then(r => r.data);
    // "In five minutes", "ten years ago".
    let r = await sync(GA, 0, [tap("started", "a/chop", -300)]);
    assert.equal(r.events[0].at <= r.now, true);
    r = await sync(GE, 1, [tap("started", "a/bake", 3e8)]);
    assert.equal(r.events[0].at, r.startedAt);
    // Gene saw Gail's start, and a clock that jumped says the finish was before it: it still counts, just after it.
    r = await sync(GE, 1, [tap("finished", "a/chop", 900)]);
    const [start, finish] = (await sync(O, 0, [])).events.filter(e => e.step === "a/chop");
    assert.equal(finish.at, start.at + 1);
    assert.equal(states(await sync(O, 0, []))["a/chop"].status, "done");
    // Several taps in one second keep the order they were made in.
    await sync(GA, 3, [tap("paused", "a/bake", 5), tap("resumed", "a/bake", 5), tap("paused", "a/bake", 5)]);
    const bake = (await sync(O, 0, [])).events.filter(e => e.step === "a/bake").map(e => e.at);
    assert.deepEqual(bake, [...bake].sort((a, b) => a - b));
    assert.equal(new Set(bake).size, 4);
    assert.equal(states(await sync(O, 0, []))["a/bake"].status, "paused");
    // Gail finishes a step and reopens it. Olive, who had only seen it start, finished it in between: that keeps its real
    // moment, and doesn't undo the reopening.
    r = await sync(GA, 6, [tap("started", "a/plate", 500), tap("finished", "a/plate", 450), tap("reopened", "a/plate", 100)]);
    const seen = r.events[0].seq;
    r = await sync(O, seen, [tap("finished", "a/plate", 400)]);
    near(r.events.at(-1).at, r.now - 400);
    r = await sync(O, 0, []);
    assert.equal(states(r)["a/plate"].status, "running");
  } finally { await f.db.close(); }
});

test("a cook removed in the middle: refused at the next call with what they had queued; what they did before stays; a cook made a viewer watches", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA, GE])).data.sessionId;
    await f.sync(GE, J, s, 0, [tap("started", "a/chop")]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GE]);
    refused(assert, await f.sync(GE, J, s, 1, [tap("finished", "a/chop", 30)]), "42501", NOT_ON_LIST, "forbidden");
    for (const r of [await f.sync(GE, J, s), await f.sync(GE, J, null), await f.end(GE, J, s), await f.start(GE, J, [GE])]) refused(assert, r, "42501", NOT_ON_LIST, "forbidden");
    const seen = (await f.sync(GA, J, s)).data;
    assert.deepEqual(seen.events.map(e => [e.kind, e.by]), [["started", GE]]);
    assert.deepEqual(seen.cooks, [{ id: GA, onProject: true }, { id: GE, onProject: false }]);
    await f.db.query("UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [G, GA]);
    refused(assert, await f.sync(GA, J, s, 1, [tap("finished", "a/chop")]), "42501", READ_ONLY, "read_only");
    assert.equal((await f.sync(GA, J, s)).ok, true);
  } finally { await f.db.close(); }
});

test("the end: by anyone who can edit, or 12 hours after serving; later taps are dropped, a new session can start, and a day later it is gone", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA])).data.sessionId;
    await f.sync(GA, J, s, 0, [tap("started", "a/chop")]);
    assert.deepEqual((await f.end(GE, J, s)).data, { sessionId: s, ended: true });
    assert.deepEqual((await f.end(O, J, s)).data, { sessionId: s, ended: false });
    const after = (await f.sync(GA, J, s, 1, [tap("finished", "a/chop")])).data;
    assert.deepEqual([typeof after.endedAt, after.events], ["number", []]);
    assert.equal((await f.sync(GA, J, null)).data.sessionId, null);
    const next = (await f.start(GA, J, [GA])).data;
    assert.deepEqual([next.started, next.sessionId === s], [true, false]);
    // Nobody ends that one.
    await f.age(next.sessionId, 15 * 3600);
    const over = (await f.sync(GA, J, next.sessionId, 0, [tap("started", "a/chop")])).data;
    assert.deepEqual([over.endedAt, over.events], [over.expiresAt, []]);
    assert.equal((await f.sync(O, J, null)).data.sessionId, null);
    assert.equal((await f.end(O, J, next.sessionId)).data.ended, false);
    const third = (await f.start(O, J, [O])).data;
    assert.equal(third.started, true);
    const purge = async () => (await f.service("SELECT public.clearlist_purge_cooking() AS n")).rows?.[0]?.n;
    await purge();
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM cooking_sessions")).rows[0].n, 3);
    await f.age(s, 25 * 3600);
    await f.age(next.sessionId, 24 * 3600);
    await purge();
    assert.deepEqual((await f.db.query("SELECT id FROM cooking_sessions")).rows, [{ id: third.sessionId }]);
    assert.deepEqual((await f.sync(GA, J, s, 1, [tap("finished", "a/chop")])).data.sessionId, null);
    // A deleted project closes it at once, and a day later it is deleted.
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [J]);
    refused(assert, await f.sync(O, J, third.sessionId), "42501", NOT_ON_LIST, "forbidden");
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() - interval '25 hours' WHERE id=$1", [J]);
    await purge();
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM cooking_events")).rows[0].n, 0);
    assert.deepEqual((await f.db.query("SELECT schedule, command FROM cron.job WHERE jobname='purge-cooking'")).rows, [{ schedule: "47 * * * *", command: "SELECT public.clearlist_purge_cooking()" }]);
  } finally { await f.db.close(); }
});

test("limits: 100 taps a call, 200 a minute, 2,000 a session, and a tap is what it says it is; a refusal stores none", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA])).data.sessionId;
    const many = n => Array.from({ length: n }, () => tap("paused", "a/chop"));
    const count = async () => (await f.db.query("SELECT count(*)::int AS n FROM cooking_events")).rows[0].n;
    const ok = tap("started", "a/chop");
    for (const events of [many(101), {}, [{ ...ok, id: "x" }], [{ ...ok, kind: "burnt" }], [{ ...ok, step: "" }], [{ ...ok, step: "s".repeat(121) }], [{ ...ok, ago: "1" }],
      [{ ...ok, ago: undefined }], [{ ...ok, seen: "1" }], ["x"], [ok, null]]) refused(assert, await f.sync(GA, J, s, 0, events), "22023", INVALID, "invalid_request");
    refused(assert, await f.sync(GA, J, null, 0, [ok]), "22023", INVALID, "invalid_request");
    refused(assert, await f.sync(GA, J, s, -1), "22023", INVALID, "invalid_request");
    assert.equal(await count(), 0);
    const batch = many(100);
    for (const events of [batch, many(100)]) assert.equal((await f.sync(GA, J, s, 0, events)).ok, true);
    refused(assert, await f.sync(GA, J, s, 0, [ok]), "42501", "rate_limited", "rate_limited");
    assert.equal((await f.sync(GA, J, s, 0, batch)).ok, true); // a retry
    assert.equal((await f.sync(GE, J, s, 0, [tap("started", "a/chop")])).ok, true); // someone else
    assert.equal(await count(), 201);
    await f.db.query(`INSERT INTO cooking_events(session_id,seq,id,kind,step,at,by_user,created_at)
      SELECT $1, n, gen_random_uuid(), 'paused', 'a/chop', 0, $2, now() - interval '1 hour' FROM generate_series(202,1999) n`, [s, O]);
    refused(assert, await f.sync(GE, J, s, 0, many(2)), "23514", /^clearlist_cook: /, "too_many");
    assert.equal((await f.sync(GE, J, s, 1999, [ok])).data.events[0].seq, 2000);
    refused(assert, await f.sync(GE, J, s, 2000, many(1)), "23514", /^clearlist_cook: /, "too_many");
  } finally { await f.db.close(); }
});

test("the tables are closed and unpublished; a tap touches the project's row, a read and a repeat don't", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(O, J, [GA])).data.sessionId;
    for (const uid of [O, GA, X, null]) for (const table of ["cooking_sessions", "cooking_cooks", "cooking_events"]) {
      for (const sql of [`SELECT * FROM ${table}`, `DELETE FROM ${table}`]) refused(assert, await f.attempt(uid, sql), "42501", new RegExp(`permission denied for table ${table}`));
    }
    const fns = (await f.db.query(`SELECT p.proname AS n, p.prosecdef AND p.proconfig[1] = 'search_path=""' AS safe, has_function_privilege('anon', p.oid, 'EXECUTE') AS anon,
      has_function_privilege('authenticated', p.oid, 'EXECUTE') AS auth FROM pg_proc p WHERE p.proname ~ '^clearlist_(cook|purge_cook)' ORDER BY 1`)).rows;
    assert.deepEqual(fns.map(x => [x.n, x.safe, x.anon, x.auth]), [["clearlist_cook_end", true, false, true], ["clearlist_cook_start", true, false, true],
      ["clearlist_cook_state", true, false, false], ["clearlist_cook_sync", true, false, true], ["clearlist_purge_cooking", true, false, false]]);
    const touched = async run => {
      const stamp = async () => (await f.row("grocery_lists", J, "updated_at::text AS u")).u, a = await stamp();
      await run();
      return a !== await stamp();
    };
    const t = tap("started", "a/chop");
    assert.equal(await touched(() => f.sync(GA, J, s, 0, [t])), true);
    assert.equal(await touched(() => f.sync(GA, J, s, 0, [t])), false);
    assert.equal(await touched(() => f.sync(GV, J, s)), false);
    // Everyone's history and alerts say nothing about it.
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_activity WHERE list_id=$1", [J])).rows[0].n, 0);
    assert.equal(await touched(() => f.end(GA, J, s)), true);
  } finally { await f.db.close(); }
});

test("account deletion, export and handover: a cook's name goes and their taps stay; whoever started it takes the session with them", async () => {
  const f = await mealsFixture();
  try {
    const s = (await f.start(GE, J, [GA, GE])).data.sessionId;
    await f.sync(GA, J, s, 0, [tap("started", "a/chop")]);
    await f.sync(GE, J, s, 1, [tap("started", "a/bake")]);
    const sections = async uid => (await f.call(uid, "clearlist_account_export", {})).data.sections;
    const gail = await sections(GA), gene = await sections(GE);
    assert.deepEqual([gail.cooking_sessions, gail.cooking_cooks.map(c => c.user_id), gail.cooking_events.map(e => e.step)], [undefined, [GA], ["a/chop"]]);
    assert.deepEqual([gene.cooking_sessions.map(x => x.id), gene.cooking_events.map(e => e.step)], [[s], ["a/bake"]]);
    await f.tx(async () => { // the project changes hands and the cooking goes on
      assert.equal((await f.call(O, "clearlist_transfer_ownership", { p_list: G, p_new_owner: GE })).ok, true);
      assert.equal((await f.sync(O, J, s, 2, [tap("finished", "a/chop")])).data.events.length, 1);
    });
    await f.deleteAccount(GA);
    const left = (await f.sync(GE, J, s)).data;
    assert.deepEqual(left.cooks, [{ id: null, onProject: false }, { id: GE, onProject: true }]);
    assert.deepEqual(left.events.map(e => e.by), [null, GE]);
    await f.deleteAccount(GE);
    assert.equal((await f.db.query("SELECT (SELECT count(*) FROM cooking_sessions) + (SELECT count(*) FROM cooking_events) + (SELECT count(*) FROM cooking_cooks) AS n")).rows[0].n, 0);
    assert.equal((await f.sync(O, J, null)).data.sessionId, null);
  } finally { await f.db.close(); }
});
