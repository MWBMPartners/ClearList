import assert from "node:assert/strict";
import test from "node:test";
import { createKick, kickInstantWorker } from "../functions/_shared/inbox/kick.ts";
import { MODES, runMode } from "../functions/inbox-worker/handler.ts";
import { INSTANT } from "../functions/inbox-worker/pipeline.ts";
import { WorkerStore } from "../functions/inbox-worker/store.ts";
import { ingestFixture, multipartBody } from "./inbox-ingest-harness.mjs";
import { captured, flightLd, handlerFor, owner, pageWith, textOf, workerFixture } from "./inbox-worker-harness.mjs";

// The worker's entry and its claim loop (S1-08; PLAN §0 decision 2, §3): who may start a pass, how a pass is bounded, how the
// ingest kick reaches the worker, and what the production triggers are. PGlite, a simulated model, no network.

const claims = (w) => w.client.calls.filter(([fn]) => fn === "inbox_claim_jobs");

test("the handler: POST only, a shared secret in constant time, a known mode; it answers 202 before the pass runs", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    const h = handlerFor(w);
    const { lines } = await captured(async () => {
      assert.equal((await h.call({}, { method: "GET", auth: null })).status, 405);
      assert.equal((await h.call({ mode: "instant" }, { auth: null })).status, 401);
      assert.equal((await h.call({ mode: "instant" }, { auth: "Bearer wrong" })).status, 401);
      assert.equal((await h.call({ mode: "instant" }, { auth: "s3cret" })).status, 401, "not a bearer header");
      for (const bad of ["not json", "[]", {}, { mode: "everything" }, { mode: 1 }, JSON.stringify({ mode: "instant", pad: "x".repeat(300) })]) {
        const res = await h.call(bad);
        assert.equal(res.status, 400, JSON.stringify(bad).slice(0, 40));
        assert.equal((await res.json()).error, "invalid_request");
      }
      assert.equal(h.started.length, 0, "nothing ran for any of them");
      assert.equal((await w.importRow(e.import_id)).status, "queued");
      const res = await h.call({ mode: "instant" });
      assert.equal(res.status, 202);
      assert.deepEqual(await res.json(), { v: 1, started: true, mode: "instant" });
      assert.equal(res.headers.get("Cache-Control"), "no-store");
      assert.equal((await w.importRow(e.import_id)).status, "queued", "the answer comes before the pass");
      await h.settled();
    });
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    assert.ok(lines.length >= 8 && lines.every((l) => !/s3cret/.test(l)), "the secret is never logged");
    assert.deepEqual(MODES, ["instant", "batch-submit", "batch-poll"]);
  } finally { await w.db.close(); }
});

test("without a configured secret every call is 503 and nothing runs", async () => {
  const w = await workerFixture();
  try {
    await w.submitFixture(owner, "flight");
    const h = handlerFor(w, { secret: "" });
    await captured(async () => {
      for (const auth of ["Bearer ", "Bearer anything", null]) {
        const res = await h.call({ mode: "instant" }, { auth });
        assert.equal(res.status, 503);
        assert.equal((await res.json()).error, "unconfigured");
      }
    });
    assert.equal(h.started.length, 0);
    assert.equal(w.model.sends.length, 0);
  } finally { await w.db.close(); }
});

test("the claim loop takes 5 jobs at a time, runs them side by side and stops when the lane is empty", async () => {
  const w = await workerFixture();
  try {
    const entries = [];
    for (let i = 0; i < 7; i++) {
      const url = `https://airline.example/many/${i}`;
      w.pages.set(url, pageWith([{ ...flightLd, reservationNumber: `LOOP${i}ZZ` }]));
      entries.push(await w.submitUrl(owner, url));
    }
    const s = await w.run();
    assert.deepEqual([s.claimed, s.completed, s.stopped], [7, 7, "empty"]);
    assert.deepEqual(claims(w).map(([, a]) => [a.p_lane, a.p_limit, a.p_lease_s]), [["instant", 5, 180], ["instant", 5, 180], ["instant", 5, 180]], "5, then 2, then none");
    assert.equal(INSTANT.limit, 5);
    assert.ok(INSTANT.claimWindowMs <= 110_000 && INSTANT.hardStopMs < 150_000 && INSTANT.leaseSeconds === 180);
    for (const e of entries) assert.equal((await w.importRow(e.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("a pass stops claiming after its window, well inside the Edge wall time, and the rest stay queued", async () => {
  const w = await workerFixture();
  try {
    for (let i = 0; i < 10; i++) {
      const url = `https://airline.example/slow/${i}`;
      w.pages.set(url, pageWith([{ ...flightLd, reservationNumber: `SLOW${i}ZZ` }]));
      await w.submitUrl(owner, url);
    }
    let clock = 1_000_000;
    // Every read of the clock is a minute later, so the 110 s window closes after the first round.
    const s = await w.run({ now: () => (clock += 60_000) });
    assert.equal(s.stopped, "deadline");
    assert.deepEqual([s.claimed, s.completed], [5, 5]);
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM inbox_jobs WHERE state = 'pending'")).rows[0].n, 5, "the rest stay queued");
    // Nothing is lost: the next pass finishes them.
    const next = await w.run();
    assert.equal(next.claimed, 5);
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM inbox_jobs WHERE state = 'done'")).rows[0].n, 10);
    // A zero window claims nothing at all.
    assert.deepEqual([(await w.run({}, { claimWindowMs: 0 })).claimed], [0]);
  } finally { await w.db.close(); }
});

test("no model call starts after the hard stop: the job is deferred with no attempt, while deterministic work finishes", async () => {
  const w = await workerFixture();
  try {
    const ai = await w.submitFixture(owner, "flight");
    const url = "https://airline.example/fast";
    w.pages.set(url, pageWith([flightLd]));
    const det = await w.submitUrl(owner, url);
    const { runInstant } = await import("../functions/inbox-worker/pipeline.ts");
    const s = await runInstant(w.deps(), { hardStopMs: 1_000 });
    assert.deepEqual([s.completed, s.deferred], [1, 1]);
    assert.equal(w.model.sends.length, 0);
    const j = await w.job(ai.import_id);
    assert.deepEqual([j.attempts, j.last_error, j.state], [0, "deadline", "pending"]);
    assert.equal((await w.importRow(det.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("a pass runs the sweep first: a job whose worker died is requeued and finished by the next pass, with no cron", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    await w.claim();
    await w.expire((await w.job(e.import_id)).id);
    const s = await w.run();
    assert.deepEqual([s.claimed, s.completed], [1, 1]);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("a pass never throws: with the database gone it ends at the claim, and the jobs stay queued", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    const gone = new WorkerStore({ rpc: async () => ({ data: null, error: { code: "08006", message: "connection lost" } }) });
    const s = await w.run({ store: gone });
    assert.deepEqual([s.claimed, s.stopped], [0, "claim_failed"]);
    assert.deepEqual([(await w.importRow(e.import_id)).status, (await w.job(e.import_id)).attempts], ["queued", 0]);
    assert.ok(w.logs.some((l) => l.event === "claim_failed"));
  } finally { await w.db.close(); }
});

test("the kick posts one instant pass to the worker with the shared secret, never throws, and does nothing unconfigured", async () => {
  const seen = [];
  const config = (fetch, extra = {}) => () => ({ url: "https://project.supabase.co/functions/v1/inbox-worker", secret: "s3cret", fetch, ...extra });
  const ok = async (url, init) => { seen.push([url, init.method, init.headers, init.body]); return new Response(JSON.stringify({ started: true }), { status: 202 }); };
  const outcomes = [];
  await createKick(config(ok), (o) => outcomes.push(o))();
  assert.deepEqual(seen, [["https://project.supabase.co/functions/v1/inbox-worker", "POST", { "Content-Type": "application/json", Authorization: "Bearer s3cret" }, '{"mode":"instant"}']]);
  assert.deepEqual(outcomes, ["sent"]);
  assert.deepEqual(Object.keys(JSON.parse(seen[0][3])), ["mode"], "it names no owner and no import");
  // Failures are swallowed: a network error, a 500, a hang, a throwing config.
  for (const fetch of [async () => { throw new Error("network down"); }, async () => new Response("no", { status: 500 }), async () => new Response("no", { status: 401 })]) {
    const out = [];
    await createKick(config(fetch), (o) => out.push(o))();
    assert.equal(out.length, 1);
    assert.match(out[0], /^failed/);
  }
  const hang = (url, init) => new Promise((_, reject) => init.signal.addEventListener("abort", () => reject(new Error("aborted"))));
  const out = [];
  const t0 = Date.now();
  await createKick(config(hang, { timeoutMs: 30 }), (o) => out.push(o))();
  assert.ok(Date.now() - t0 < 2000 && out[0] === "failed");
  for (const none of [() => null, () => ({ url: "", secret: "x", fetch: ok }), () => ({ url: "https://x", secret: "", fetch: ok }), () => { throw new Error("config"); }]) {
    const before = seen.length, out2 = [];
    await createKick(none, (o) => out2.push(o))();
    assert.equal(seen.length, before, "no request without a URL and a secret");
  }
  // The production hook reads SUPABASE_URL and INBOX_WORKER_SECRET; here (no Deno) it is unconfigured, silent and harmless.
  const { lines } = await captured(() => kickInstantWorker());
  assert.deepEqual(lines.map((l) => JSON.parse(l)), [{ fn: "inbox-kick", outcome: "unconfigured" }]);
});

test("ingest to worker: a capture that joins the instant lane kicks the worker, which organises it with no app open (ACCEPTANCE §1.6, §1.13)", async () => {
  const ing = await ingestFixture();
  const w = await workerFixture({ base: ing });
  try {
    const h = handlerFor(w);
    const reached = [];
    // The ingest function's kick, wired to the worker's handler as the network would.
    ing.deps.kick = createKick(() => ({ url: "https://project.supabase.co/functions/v1/inbox-worker", secret: "s3cret", fetch: async (url, init) => { reached.push(url); return h.call(JSON.parse(init.body), { auth: init.headers.Authorization }); } }));
    const env = { v: 1, capture_id: crypto.randomUUID(), channel: "ios_share", device_id: crypto.randomUUID(), captured_at: "2026-12-18T09:30:00Z", time_zone: "Europe/London", locale: "en_GB",
      items: [{ item_id: crypto.randomUUID(), kind: "text", text: textOf("flight") }] };
    const user = owner;
    const { res, json } = await captured(() => ing.post(user, env)).then((c) => c.result);
    assert.equal(res.status, 202);
    assert.deepEqual(reached, ["https://project.supabase.co/functions/v1/inbox-worker"]);
    await captured(() => h.settled());
    const id = json.imports[0].import_id;
    assert.equal((await w.importRow(id)).status, "needs_review");
    assert.equal((await w.extractions(id)).length, 1);
    // The device's next poll sees it.
    assert.equal((await w.call(owner, "inbox_state")).data.unresolved, 1);
  } finally { await ing.db.close(); }
});

test("a mode runs its own pass: instant and batch-poll differ, and a simulated client submits and polls the night in one pass", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight", { lane: "overnight" });
    assert.equal((await w.run()).claimed, 0, "the instant lane doesn't take overnight jobs");
    const night = await runMode("batch-submit", w.deps());
    assert.equal(night.mode, "batch-submit");
    assert.equal((await w.importRow(e.import_id)).status, "needs_review", "submitted and read in the same pass: a simulated batch lives only in this process");
    assert.deepEqual((await runMode("batch-poll", w.deps())).claimed, 0);
  } finally { await w.db.close(); }
});
