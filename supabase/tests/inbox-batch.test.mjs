import assert from "node:assert/strict";
import test from "node:test";
import { OVERNIGHT } from "../functions/inbox-worker/batch.ts";
import { cannedMessage } from "../functions/_shared/inbox/model.ts";
import { captured, flightLd, handlerFor, other, owner, pageWith, recordedSimulator, textOf, workerFixture } from "./inbox-worker-harness.mjs";

// The overnight lane (S1-08; PLAN §3, §5; ACCEPTANCE §3.24): a batch submit at night and a poll, against the simulated Message
// Batches API (model.ts). Results are read by custom_id, never by position; the ledger brackets each request; an errored or
// expired result is retried the next night and then goes to review. No completion time is promised.

const night = { lane: "overnight" };
const batches = async (w) => (await w.db.query("SELECT * FROM inbox_batches ORDER BY created_at, id")).rows;
const settledCount = async (w, uid = owner) => (await w.tasks(uid)).filter((t) => t.state === "settled").length;

test("the overnight round trip: submit at night, a poll that finds nothing yet, then a poll that finishes it (ACCEPTANCE §3.24)", async () => {
  const w = await workerFixture({ polls: 1 });
  try {
    const e = await w.submitFixture(owner, "flight", night);
    const waiting = (await w.call(owner, "inbox_state")).data.imports[0];
    assert.deepEqual([waiting.status, waiting.lane], ["queued", "overnight"], "the app says Waiting for Tonight");
    assert.equal((await w.run()).claimed, 0, "the instant lane leaves it for the night");

    const s = await w.submitNight();
    assert.deepEqual([s.mode, s.claimed, s.batched, s.completed], ["batch-submit", 1, 1, 0]);
    // One batch request for the task, under the job's id; no fallbacks (Batches refuses them); priced at batch rates.
    assert.equal(w.model.submits.length, 1);
    const [req] = w.model.submits[0];
    const job = await w.job(e.import_id);
    assert.equal(req.customId, job.id, "custom_id is the job id");
    assert.equal("fallbacks" in req.body, false, "Message Batches refuses server-side fallbacks");
    assert.equal(req.body.output_config.format.type, "json_schema");
    const [b] = await batches(w);
    assert.deepEqual([b.state, b.job_ids, /^msgbatch_/.test(b.provider_batch_id)], ["submitted", [job.id], true]);
    // The job keeps its lease for the night (26 hours), its state rides on it, and the ledger holds the request's worst case.
    assert.equal(job.state, "leased");
    assert.ok(new Date(job.leased_until) - Date.now() > 25 * 3_600_000 && OVERNIGHT.leaseSeconds === 93_600);
    assert.deepEqual([job.carry.batch_id, job.carry.custom_id], [b.id, job.id]);
    const [held] = await w.spends(owner);
    assert.deepEqual([held.state, held.mode, held.id === job.carry.spend_id], ["pending", "batch", true]);
    assert.equal(Number((await w.taskOf(e.import_id)).cost_micro_usd), Number(held.max_cost_micro_usd), "the hold counts against the task");
    assert.equal((await w.importRow(e.import_id)).status, "processing");
    assert.equal((await w.extractions(e.import_id)).length, 0, "nothing is stored until the result is");

    // The provider is still working: nothing changes, and no completion time is invented.
    const early = await w.poll();
    assert.deepEqual([early.claimed, early.completed], [0, 0]);
    assert.equal((await batches(w))[0].state, "submitted");
    assert.equal((await w.importRow(e.import_id)).status, "processing");

    const done = await w.poll();
    assert.deepEqual([done.claimed, done.completed], [1, 1]);
    assert.deepEqual(w.trace.slice(-10), ["load", "consent", "object", "route", "validate", "match", "policy", "write", "audit", "complete"]);
    const [x] = await w.extractions(e.import_id);
    assert.deepEqual([x.kind, x.domain, x.draft.bookings.length], ["model", "booking", 2]);
    const [a] = await w.actions(e.import_id);
    assert.deepEqual([a.kind, a.state], ["trip.add_plans", "proposed"]);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    const [spend] = await w.spends(owner);
    assert.deepEqual([spend.state, spend.mode], ["done", "batch"]);
    assert.equal(Number(spend.cost_micro_usd), Number(x.cost_micro_usd));
    assert.ok(Number(spend.cost_micro_usd) < Number(spend.max_cost_micro_usd));
    assert.equal((await w.job(e.import_id)).carry, null, "the carried state is gone with the result");
    assert.equal((await batches(w))[0].state, "ended");
    assert.deepEqual([(await w.taskOf(e.import_id)).state, await settledCount(w)], ["settled", 1]);
    assert.equal(w.model.polls, 2);
  } finally { await w.db.close(); }
});

test("a batch is half the price of the same read on the instant lane", async () => {
  const w = await workerFixture();
  try {
    const a = await w.submitFixture(owner, "receipt");
    await w.run();
    const b = await w.submitText(other, textOf("receipt"), night);
    await w.submitNight();
    assert.equal((await w.poll()).completed, 1);
    assert.equal((await w.extractions(a.import_id)).length + (await w.extractions(b.import_id)).length, 2);
    const [si] = await w.spends(owner), [sn] = await w.spends(other);
    assert.deepEqual([si.mode, sn.mode], ["standard", "batch"]);
    assert.deepEqual([si.tokens_in, si.tokens_out], [sn.tokens_in, sn.tokens_out], "the same read");
    // Same prompt, so the same tokens; the batch bills 50% of every token.
    assert.ok(Math.abs(Number(sn.cost_micro_usd) * 2 - Number(si.cost_micro_usd)) <= 2, `${sn.cost_micro_usd} x 2 vs ${si.cost_micro_usd}`);
  } finally { await w.db.close(); }
});

test("results are read by custom_id, never by position: several jobs in one batch each get their own document", async () => {
  const w = await workerFixture();
  try {
    const ids = ["flight", "hotel", "receipt", "recipe"];
    const entries = {};
    for (const id of ids) entries[id] = await w.submitFixture(owner, id, night);
    const s = await w.submitNight();
    assert.deepEqual([s.claimed, s.batched], [4, 4]);
    assert.equal(w.model.submits.length, 1, "one batch for the night");
    assert.equal(w.model.submits[0].length, 4);
    assert.equal(new Set(w.model.submits[0].map((r) => r.customId)).size, 4);
    const p = await w.poll();
    assert.equal(p.completed, 4);
    // The simulated batch answers in reverse order; each import still has its own draft.
    const domainOf = async (id) => (await w.extractions(entries[id].import_id))[0];
    assert.equal((await domainOf("flight")).draft.bookings[0].reference, "QX7RTZ");
    assert.equal((await domainOf("hotel")).draft.bookings[0].kind, "hotel");
    assert.equal((await domainOf("receipt")).draft.merchant, "GREENLEAF MARKET");
    assert.equal((await domainOf("recipe")).draft.title, "Weeknight Tomato Soup");
    assert.equal(await settledCount(w), 4);
  } finally { await w.db.close(); }
});

for (const [name, canned] of [["expired", { expired: true }], ["errored", { status: 529 }]]) {
  test(`an ${name} result is retried the next night, then goes to review with no charge`, async () => {
    const w = await workerFixture({ polls: 0, simulator: (body, mode) => mode === "batch" ? canned : recordedSimulator(body) });
    try {
      const e = await w.submitFixture(owner, "flight", night);
      await w.submitNight();
      const first = await w.poll();
      assert.deepEqual([first.claimed, first.retried, first.completed], [1, 1, 0]);
      let j = await w.job(e.import_id);
      assert.deepEqual([j.state, j.attempts, j.carry], ["pending", 1, null]);
      assert.match(j.last_error, /^batch_/);
      assert.equal((await w.importRow(e.import_id)).status, "queued");
      assert.equal((await w.taskOf(e.import_id)).state, "reserved");
      assert.equal((await w.spends(owner))[0].state, "done", "the first request's hold was ended");
      assert.equal(Number((await w.spends(owner))[0].cost_micro_usd), 0, "an expired or refused request cost nothing");

      // The next night.
      await w.ready(e.import_id);
      const again = await w.submitNight();
      assert.equal(again.batched, 1);
      const second = await w.poll();
      assert.deepEqual([second.claimed, second.completed, second.retried], [1, 1, 0]);
      const imp = await w.importRow(e.import_id);
      assert.deepEqual([imp.status, imp.last_error], ["needs_review", "batch_failed"]);
      assert.deepEqual([(await w.taskOf(e.import_id)).state, (await w.taskOf(e.import_id)).release_reason], ["released", "not_charged"]);
      assert.equal(await settledCount(w), 0, "nothing is charged");
      assert.equal((await w.actions(e.import_id)).length, 0);
      assert.equal((await batches(w)).length, 2);
      assert.ok((await batches(w)).every((b) => b.state === "ended"));
    } finally { await w.db.close(); }
  });
}

test("a refused submit ends the holds at no cost, requeues the jobs with an attempt used, and keeps no carried state", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight", night);
    const real = w.model.submitBatch.bind(w.model);
    w.model.submitBatch = async () => ({ ok: false, error: "rate_limited", retryable: true, retryAfterS: 120 });
    const s = await w.submitNight();
    assert.deepEqual([s.claimed, s.retried, s.batched], [1, 1, 0]);
    const j = await w.job(e.import_id);
    assert.deepEqual([j.state, j.attempts, j.last_error, j.carry], ["pending", 1, "batch_rate_limited", null]);
    assert.equal((await batches(w))[0].state, "failed");
    const [spend] = await w.spends(owner);
    assert.deepEqual([spend.state, Number(spend.cost_micro_usd)], ["done", 0]);
    assert.equal((await w.taskOf(e.import_id)).state, "reserved");
    // And a later night works.
    w.model.submitBatch = real;
    await w.ready(e.import_id);
    assert.equal((await w.submitNight()).batched, 1);
  } finally { await w.db.close(); }
});

test("a submit that times out may have created the batch: its cost stays held, and a retry that can't fit goes to review uncharged", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight", night);
    w.model.submitBatch = async () => ({ ok: false, error: "timeout", retryable: true, retryAfterS: null });
    await w.submitNight();
    const [spend] = await w.spends(owner);
    assert.equal(Number(spend.cost_micro_usd), Number(spend.max_cost_micro_usd));
    assert.equal((await w.job(e.import_id)).last_error, "batch_timeout");
  } finally { await w.db.close(); }
});

test("AI paused at night (breaker, a cap, the flag): the jobs are deferred, no batch is made, nothing is charged", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight", night);
    await w.setOps({ breaker_open: true, breaker_reason: "spend" });
    const s = await w.submitNight();
    assert.deepEqual([s.claimed, s.deferred, s.batched], [1, 1, 0]);
    assert.deepEqual(await batches(w), []);
    assert.deepEqual(await w.spends(owner), []);
    assert.deepEqual([(await w.job(e.import_id)).attempts, (await w.job(e.import_id)).last_error, (await w.importRow(e.import_id)).status], [0, "breaker_open", "queued"]);
    assert.equal(w.model.submits.length, 0);
    await w.setOps({ breaker_open: false });
    await w.ready(e.import_id);
    assert.equal((await w.submitNight()).batched, 1);
  } finally { await w.db.close(); }
});

test("no consent at night: consent_held, no batch and no model call", async () => {
  const w = await workerFixture({ consent: false });
  try {
    const e = await w.submitFixture(owner, "flight", night);
    const s = await w.submitNight();
    assert.deepEqual([s.completed, s.batched], [1, 0]);
    assert.equal((await w.importRow(e.import_id)).status, "consent_held");
    assert.deepEqual([w.model.submits.length, w.model.sends.length, w.model.counts, (await batches(w)).length], [0, 0, 0, 0]);
  } finally { await w.db.close(); }
});

test("a deterministic read on the overnight lane finishes at once and joins no batch", async () => {
  const w = await workerFixture();
  try {
    const url = "https://airline.example/night";
    w.pages.set(url, pageWith([flightLd]));
    const e = await w.submitUrl(owner, url, night);
    const s = await w.submitNight();
    assert.deepEqual([s.completed, s.batched], [1, 0]);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    assert.deepEqual(await batches(w), []);
    assert.equal(w.model.submits.length, 0);
    assert.equal(await w.taskOf(e.import_id), undefined, "no task is reserved for a deterministic read (S1-15)");
  } finally { await w.db.close(); }
});

test("a lost batch (the provider no longer knows it) requeues its jobs; what the request might have cost stays held", async () => {
  const w = await workerFixture({ polls: 1 });
  try {
    const e = await w.submitFixture(owner, "flight", night);
    await w.submitNight();
    w.model.pollBatch = async () => ({ ok: false, error: "expired", retryable: true, retryAfterS: null });
    const s = await w.poll();
    assert.equal(s.deferred, 1);
    const j = await w.job(e.import_id);
    assert.deepEqual([j.state, j.attempts, j.last_error, j.carry], ["pending", 0, "batch_lost", null]);
    assert.equal((await batches(w))[0].state, "failed");
    const [spend] = await w.spends(owner);
    assert.equal(Number(spend.cost_micro_usd), Number(spend.max_cost_micro_usd));
    assert.equal((await w.importRow(e.import_id)).status, "queued");
  } finally { await w.db.close(); }
});

test("a passing poll error is tried again at the next poll; a submit that died before the provider answered is released after an hour", async () => {
  const w = await workerFixture({ polls: 0 });
  try {
    const e = await w.submitFixture(owner, "flight", night);
    await w.submitNight();
    const real = w.model.pollBatch.bind(w.model);
    w.model.pollBatch = async () => ({ ok: false, error: "unavailable", retryable: true, retryAfterS: null });
    assert.equal((await w.poll()).claimed, 0);
    assert.equal((await batches(w))[0].state, "submitted", "still waiting");
    w.model.pollBatch = real;
    assert.equal((await w.poll()).completed, 1);

    // A batch left 'preparing' by a submit that died before the provider answered: its job is requeued after an hour.
    const f = await w.submitFixture(owner, "hotel", night);
    const [job] = await w.claim("overnight", 5, 93_600);
    const batch = await w.must("inbox_worker_batch_open", { p_job_ids: [job.job_id] });
    const quiet = await w.poll();
    assert.deepEqual([quiet.deferred, (await w.job(f.import_id)).state], [0, "leased"], "not yet an hour old");
    await w.db.query("UPDATE inbox_batches SET created_at = now() - interval '2 hours' WHERE id = $1", [batch]);
    const lost = await w.poll();
    assert.equal(lost.deferred, 1);
    assert.equal((await batches(w)).find((x) => x.id === batch).state, "failed");
    const j = await w.job(f.import_id);
    assert.deepEqual([j.state, j.attempts, j.last_error], ["pending", 0, "batch_lost"]);
  } finally { await w.db.close(); }
});

test("through the handler: a simulated client submits and polls in one pass; a live client leaves the poll to its own schedule", async () => {
  const w = await workerFixture({ polls: 0 });
  try {
    const a = await w.submitFixture(owner, "flight", night);
    const h = handlerFor(w);
    assert.equal((await h.call({ mode: "batch-submit" })).status, 202);
    await captured(() => h.settled());
    assert.equal((await w.importRow(a.import_id)).status, "needs_review", "a simulated batch lives only in this process, so it is polled at once");

    const b = await w.submitFixture(owner, "hotel", night);
    w.model.mode = "live";
    await captured(async () => { await h.call({ mode: "batch-submit" }); await h.settled(); });
    assert.equal((await w.importRow(b.import_id)).status, "processing", "submitted, not yet read");
    assert.equal((await batches(w)).filter((x) => x.state === "submitted").length, 1);
    await captured(async () => { assert.equal((await h.call({ mode: "batch-poll" })).status, 202); await h.settled(); });
    assert.equal((await w.importRow(b.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});
