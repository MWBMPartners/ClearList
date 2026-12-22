import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import test from "node:test";
import { WorkerStore } from "../functions/inbox-worker/store.ts";
import { processJob } from "../functions/inbox-worker/pipeline.ts";
import { PENNY } from "./inbox-fixture.mjs";
import { captured, fileItem, flightLd, handlerFor, other, owner, pageWith, textOf, workerFixture } from "./inbox-worker-harness.mjs";

// The worker pipeline (S1-08; PLAN §1, §3, §5, §8; ACCEPTANCE §1.13, §3.5, §3.13, §4.22, §5.8, §5.14, §5.21): every §1 stage in
// order, with the ledger around every model call, on PGlite with a simulated model, a stubbed page fetcher and a stand-in for
// Storage. No network, no secrets, no real model.

const STAGES = ["load", "consent", "object", "route", "validate", "match", "policy", "write", "audit", "complete"];
const FLIGHT_URL = "https://airline.example/trip/1";
const withFlight = (w, url = FLIGHT_URL, ld = flightLd) => { w.pages.set(url, pageWith([ld])); return url; };
/** A store whose [fn] answers [times] times with a database outage (then works again), as a crash or an outage would. */
const flaky = (w, fn, times = 1) => {
  let left = times;
  return new WorkerStore({ rpc: async (name, args) => left > 0 && name === fn ? (left--, { data: null, error: { code: "08006", message: "connection lost" } }) : w.client.rpc(name, args) });
};
const settled = async (w, uid = owner) => (await w.tasks(uid)).filter((t) => t.state === "settled").length;
const states = async (w, id) => ({ import: (await w.importRow(id)).status, task: (await w.taskOf(id))?.state, job: (await w.job(id)).state });

test("the stages run in the brief's order, and a model extraction is stored once and settled once (ACCEPTANCE §3.13, §4.22)", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    assert.equal((await w.importRow(e.import_id)).status, "queued");
    const s = await w.run();
    assert.deepEqual([s.claimed, s.completed, s.deferred, s.dead], [1, 1, 0, 0]);
    assert.deepEqual(w.trace, STAGES);
    const imp = await w.importRow(e.import_id);
    assert.deepEqual([imp.status, imp.domain], ["needs_review", "booking"]);
    const [x, ...more] = await w.extractions(e.import_id);
    assert.equal(more.length, 0);
    assert.deepEqual([x.version, x.kind, x.domain, x.model], [1, "model", "booking", "claude-haiku-5-5"]);
    assert.ok(x.tokens_in > 0 && x.tokens_out > 0 && Number(x.cost_micro_usd) > 0);
    assert.equal(x.draft.bookings.length, 2);
    const acts = await w.actions(e.import_id);
    assert.equal(acts.length, 1);
    assert.deepEqual([acts[0].kind, acts[0].state, acts[0].policy, acts[0].extraction_version], ["trip.add_plans", "proposed", "review", 1]);
    assert.equal(acts[0].payload.plans.length, 2);
    assert.equal(acts[0].payload.new_ids.plans.length, 2, "the server allocated the ids");
    assert.ok(acts[0].match.policy_reasons.includes("not_opted_in"), "the reasons are kept, as codes");
    // One ledger call, ended, and one charge.
    const spends = await w.spends(owner);
    assert.deepEqual(spends.map((r) => [r.state, r.mode]), [["done", "standard"]]);
    assert.equal(Number(spends[0].cost_micro_usd), Number(x.cost_micro_usd));
    assert.deepEqual(await states(w, e.import_id), { import: "needs_review", task: "settled", job: "done" });
    assert.equal(w.model.sends.length, 1);
    // The device sees it through inbox_state, unresolved.
    const state = (await w.call(owner, "inbox_state")).data;
    assert.equal(state.unresolved, 1);
    assert.deepEqual(state.actions.map((a) => [a.kind, a.state]), [["trip.add_plans", "proposed"]]);
  } finally { await w.db.close(); }
});

test("a deterministic parse costs nothing: no model call, no ledger row, and no task is ever reserved (S1-15)", async () => {
  const w = await workerFixture();
  try {
    const url = withFlight(w);
    const e = await w.submitUrl(owner, url);
    await w.run();
    assert.equal(w.model.sends.length, 0);
    assert.equal(w.model.counts, 0);
    assert.deepEqual(await w.spends(owner), []);
    const [x] = await w.extractions(e.import_id);
    assert.deepEqual([x.kind, x.model, Number(x.cost_micro_usd), x.tokens_in], ["det", null, 0, 0]);
    // Lazy reservation: the deterministic route settled it, so the worker never asked for a task (it used to reserve one at
    // submit and release it here as not_charged).
    assert.equal(await w.taskOf(e.import_id), undefined);
    assert.equal((await w.job(e.import_id)).task_id, null);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("no consent: the import is held as consent_held, no model is called and nothing is charged (ACCEPTANCE §5.8)", async () => {
  const w = await workerFixture({ consent: false });
  try {
    const text = await w.submitFixture(owner, "flight");
    const url = await w.submitUrl(owner, withFlight(w));
    const s = await w.run();
    assert.deepEqual([s.claimed, s.completed], [2, 2]);
    assert.equal(w.model.sends.length, 0);
    assert.equal(w.model.counts, 0, "not even a count");
    assert.deepEqual(await w.spends(owner), []);
    for (const e of [text, url]) {
      assert.equal((await w.importRow(e.import_id)).status, "consent_held");
      assert.deepEqual((await w.actions(e.import_id)), [], "nothing is proposed");
      assert.equal(await w.taskOf(e.import_id), undefined, "no task is reserved without consent (S1-15)");
    }
    // Deterministic work still happened for the page, as the policy matrix says ("consent_held; deterministic only").
    assert.deepEqual((await w.extractions(url.import_id)).map((x) => x.kind), ["det"]);
    assert.deepEqual(await w.extractions(text.import_id), []);
    assert.equal((await w.call(owner, "inbox_state")).data.unresolved, 2, "consent_held is unresolved for the device");
  } finally { await w.db.close(); }
});

test("a revoked consent is noticed too: the next job is held and no model is called", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "receipt");
    assert.equal((await w.call(owner, "inbox_revoke_consent")).ok, true);
    await w.run();
    assert.equal((await w.importRow(e.import_id)).status, "consent_held");
    assert.equal(w.model.sends.length, 0);
    assert.equal(await w.taskOf(e.import_id), undefined, "no task is reserved without consent (S1-15)");
  } finally { await w.db.close(); }
});

test("AI paused by the breaker, a global cap or the ai flag defers the job with no attempt and no charge; deterministic work goes on (ACCEPTANCE §5.21)", async () => {
  const w = await workerFixture();
  try {
    const pauses = [
      ["breaker_open", () => w.setOps({ breaker_open: true, breaker_reason: "spend" }), () => w.setOps({ breaker_open: false })],
      ["global_daily_cap", () => w.setOps({ global_daily_cap_pence: 0 }), () => w.setOps({ global_daily_cap_pence: 100000 })],
      ["global_monthly_cap", () => w.setOps({ global_monthly_cap_pence: 0 }), () => w.setOps({ global_monthly_cap_pence: 100000 })],
      ["ai_disabled", () => w.setFlag("ai", "off"), () => w.setFlag("ai", "on")],
    ];
    // A different document each time: reconciliation would rightly take the same booking again for a repeat.
    const docs = { breaker_open: "flight", global_daily_cap: "hotel", global_monthly_cap: "receipt", ai_disabled: "recipe" };
    for (const [reason, pause, resume] of pauses) {
      const ai = await w.submitText(owner, `${textOf(docs[reason])}\n(${reason})`);
      await pause();
      const url = await w.submitUrl(owner, withFlight(w, `https://airline.example/${reason}`, { ...flightLd, reservationNumber: `R${reason.length}ZZZ9` }));
      const s = await w.run();
      assert.deepEqual([s.claimed, s.completed, s.deferred], [2, 1, 1], reason);
      assert.equal(w.model.sends.length, 0, `${reason}: the model was never reached`);
      assert.deepEqual(await w.spends(owner), [], `${reason}: no call was begun`);
      const j = await w.job(ai.import_id);
      assert.deepEqual([j.state, j.attempts, j.last_error], ["pending", 0, reason], `${reason}: deferred, no attempt used`);
      // While the load sees AI paused (the breaker, the flag) no task is even reserved; a global cap is the database's
      // refusal of the call, after the reservation, which the job keeps (S1-15).
      const task = reason.startsWith("global") ? "reserved" : undefined;
      assert.deepEqual(await states(w, ai.import_id), { import: "queued", task, job: "pending" }, reason);
      assert.equal((await w.importRow(url.import_id)).status, "needs_review", `${reason}: the page was parsed without a model`);
      // The pause ends: the same job runs and settles.
      await resume();
      await w.ready(ai.import_id);
      const again = await w.run();
      assert.equal(again.completed, 1, reason);
      assert.equal((await w.taskOf(ai.import_id)).state, "settled", reason);
      w.model.sends.length = 0;
      await w.db.query("DELETE FROM clearlist_ai_spend");
    }
  } finally { await w.db.close(); }
});

test("a missing stored object is a deferral, never a failed attempt; it runs once the upload lands (CONTRACT §12)", async () => {
  const w = await workerFixture();
  try {
    const bytes = "%PDF-1.7 booking";
    const e = await w.submitItem(owner, fileItem(bytes, { pages: 1 }));
    assert.equal(e.uploads.length, 1);
    const s = await w.run();
    assert.deepEqual([s.claimed, s.deferred, s.completed, s.dead, s.retried], [1, 1, 0, 0, 0]);
    const j = await w.job(e.import_id);
    assert.deepEqual([j.state, j.attempts, j.last_error], ["pending", 0, "object_missing"], "no attempt was used");
    // Deferred before any model request, so no task is reserved yet (S1-15).
    assert.deepEqual(await states(w, e.import_id), { import: "queued", task: undefined, job: "pending" });
    assert.equal(w.model.sends.length, 0);
    assert.deepEqual(await w.spends(owner), []);
    assert.equal((await w.events(e.import_id)).filter((x) => x.event === "job.retry").length, 0, "not a retry");
    // The client's upload lands; the deferral is over.
    await w.putObject(e, bytes);
    await w.ready(e.import_id);
    const again = await w.run();
    assert.equal(again.completed, 1);
    assert.equal(w.model.sends.length, 1, "the file went to the model once");
    assert.ok(w.model.sends[0].messages[0].content.some((b) => b.type === "document"), "as a document");
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("an original still being stored when its import is claimed is read in the same pass, not two minutes later", async () => {
  const w = await workerFixture();
  try {
    // Intake saves the import first and stores the file after: a pass already running can claim it in between.
    for (const [mime, bytes] of [["application/pdf", "%PDF-1.7 a letter"], ["image/jpeg", "\xff\xd8\xff a photo"]]) {
      const e = await w.submitItem(owner, fileItem(bytes, { declared_mime: mime }));
      let waits = 0;
      const s = await w.run({ wait: async () => { if (++waits === 3) await w.putObject(e, bytes, mime); } });
      assert.deepEqual([s.claimed, s.completed, s.deferred], [1, 1, 0], mime);
      assert.equal(waits, 3, "it stops waiting once the file is there");
      assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    }

    // An upload that takes longer, or that the client has to send again: soon, and still without using an attempt.
    const slow = await w.submitItem(owner, fileItem("%PDF-1.7 slow"));
    const due = async () => (await w.db.query("SELECT extract(epoch FROM run_after - now())::float8 AS s, attempts FROM inbox_jobs WHERE import_id = $1", [slow.import_id])).rows[0];
    let waited = 0;
    assert.equal((await w.run({ wait: async (ms) => { waited += ms; } })).deferred, 1);
    assert.ok(waited >= 3000 && waited <= 10000, `a short wait: ${waited}`);
    assert.ok((await due()).s <= 15, `soon: ${(await due()).s}`);
    assert.equal((await due()).attempts, 0);

    // One that is not coming is looked for less and less, and no pass waits for it.
    await w.db.query("UPDATE inbox_imports SET created_at = now() - interval '1 hour' WHERE id = $1", [slow.import_id]);
    await w.ready(slow.import_id);
    assert.equal((await w.run({ wait: async () => assert.fail("an old import is not waited for") })).deferred, 1);
    assert.ok((await due()).s > 100);

    // No wait when the pass has no time left for the model call after it.
    await w.db.query("UPDATE inbox_imports SET created_at = now() WHERE id = $1", [slow.import_id]);
    await w.ready(slow.import_id);
    const late = w.deps({ deadlineAt: Date.now(), wait: async () => assert.fail("no time left") });
    const [job] = await w.store.claim("instant", 1, 300);
    assert.equal((await processJob(job, late)).kind, "deferred");
  } finally { await w.db.close(); }
});

test("a file with sidecar text finishes without its object; one never uploaded gives up after a day, dead-lettered and released", async () => {
  const w = await workerFixture();
  try {
    const withText = await w.submitItem(owner, fileItem("%PDF-1.7 with text", { text: textOf("receipt") }));
    const storageCalls = () => w.client.storage.calls.filter((c) => c[0] === "download").length;
    await w.run();
    assert.equal(storageCalls(), 0, "no object was needed");
    assert.equal((await w.importRow(withText.import_id)).status, "needs_review");
    assert.equal((await w.actions(withText.import_id))[0].kind, "receipt.create");

    const never = await w.submitItem(owner, fileItem("%PDF-1.7 never uploaded"));
    await w.db.query("UPDATE inbox_imports SET created_at = now() - interval '25 hours' WHERE id = $1", [never.import_id]);
    const s = await w.run();
    assert.deepEqual([s.dead, s.deferred], [1, 0]);
    const imp = await w.importRow(never.import_id);
    assert.deepEqual([imp.status, imp.last_error], ["failed", "upload_missing"]);
    // It never reached the model, so no task was ever reserved to release (S1-15).
    assert.equal(await w.taskOf(never.import_id), undefined);
  } finally { await w.db.close(); }
});

test("Storage down is a deferral too, and the page fetcher failing is not an error", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitItem(owner, fileItem("%PDF-1.7 storage"));
    await w.putObject(e, "%PDF-1.7 storage");
    w.client.storage.fail("download", 1);
    const s = await w.run();
    assert.deepEqual([s.deferred, s.retried, s.dead], [1, 0, 0]);
    const j = await w.job(e.import_id);
    assert.deepEqual([j.attempts, j.last_error], [0, "storage_unavailable"]);
    await w.ready(e.import_id);
    assert.equal((await w.run()).completed, 1);
  } finally { await w.db.close(); }
});

test("a crash after the write and a rerun leave one extraction, one action set, the same ids and one charge (ACCEPTANCE §5.14)", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    // The worker dies at the audit stage, after the extraction and the actions were stored.
    const crash = await w.run({ store: flaky(w, "inbox_record_event", 1) });
    assert.deepEqual([crash.claimed, crash.completed, crash.unavailable], [1, 0, 1]);
    const first = await w.actions(e.import_id);
    assert.equal((await w.extractions(e.import_id)).length, 1);
    assert.deepEqual(await states(w, e.import_id), { import: "processing", task: "reserved", job: "leased" });
    assert.equal(w.model.sends.length, 1);
    // The lease runs out; the sweep requeues it; another worker takes it.
    await w.expire((await w.job(e.import_id)).id);
    const rerun = await w.run();
    assert.deepEqual([rerun.claimed, rerun.completed], [1, 1]);
    assert.equal(w.model.sends.length, 1, "the stored extraction was reused: no second model call");
    const xs = await w.extractions(e.import_id), acts = await w.actions(e.import_id);
    assert.equal(xs.length, 1);
    assert.equal(acts.length, 1);
    assert.equal(acts[0].id, first[0].id, "the same action row");
    assert.deepEqual(acts[0].payload.new_ids, first[0].payload.new_ids, "the ids the device will use did not change");
    assert.equal((await w.spends(owner)).length, 1);
    assert.deepEqual(await states(w, e.import_id), { import: "needs_review", task: "settled", job: "done" });
    const done = (await w.events(e.import_id)).filter((x) => x.event === "worker.processed");
    assert.equal(done.length, 1);
    assert.equal(done[0].detail.reused, true);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 1, "one charge");
  } finally { await w.db.close(); }
});

test("a crash before the write: the rerun reads again, but the task is still one extraction, one action set and one charge", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    const crash = await w.run({ store: flaky(w, "inbox_worker_write", 1) });
    assert.equal(crash.unavailable, 1);
    assert.deepEqual([(await w.extractions(e.import_id)).length, (await w.actions(e.import_id)).length], [0, 0]);
    await w.expire((await w.job(e.import_id)).id);
    assert.equal((await w.run()).completed, 1);
    assert.equal((await w.extractions(e.import_id)).length, 1);
    assert.equal((await w.actions(e.import_id)).length, 1);
    assert.equal((await w.taskOf(e.import_id)).state, "settled");
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 1, "settled once");
    assert.equal((await w.spends(owner)).length, 2, "both model calls are on the ledger");
    assert.ok((await w.taskOf(e.import_id)).cost_micro_usd <= (await w.taskOf(e.import_id)).ceiling_micro_usd, "and still under the one ceiling");
  } finally { await w.db.close(); }
});

test("a late worker is refused as a stale lease and writes nothing", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "flight");
    const [a] = await w.claim();
    await w.expire(a.job_id);
    await w.sweep();
    const [b] = await w.claim();
    assert.notEqual(a.lease_token, b.lease_token);
    assert.equal((await processJob(a, w.deps())).kind, "stale");
    assert.deepEqual([(await w.extractions(e.import_id)).length, w.model.sends.length, (await w.spends(owner)).length], [0, 0, 0]);
    assert.equal((await processJob(b, w.deps())).kind, "completed");
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 1);
  } finally { await w.db.close(); }
});

for (const [name, canned, error, retryable] of [
  ["a 429", { status: 429, retryAfterS: 90 }, "model_rate_limited", true],
  ["a 5xx", { status: 503 }, "model_unavailable", true],
]) {
  test(`${name} from the model backs off with each attempt, then dead-letters after the attempts and releases the task (ACCEPTANCE §5.21)`, async () => {
    const w = await workerFixture({ simulator: () => canned });
    try {
      const e = await w.submitFixture(owner, "flight");
      let last = null;
      for (let attempt = 1; attempt <= 5; attempt++) {
        const s = await w.run();
        assert.equal(s.claimed, 1, `attempt ${attempt}`);
        const j = await w.job(e.import_id);
        assert.equal(j.attempts, attempt);
        if (attempt < 5) {
          assert.deepEqual([s.retried, s.dead, j.state, j.last_error], [1, 0, "pending", error]);
          assert.equal((await w.importRow(e.import_id)).status, "queued");
          assert.equal((await w.taskOf(e.import_id)).state, "reserved", "not charged while it retries");
          const wait = (new Date(j.run_after) - Date.now()) / 1000;
          const floor = Math.max(30 * 2 ** attempt, attempt === 1 && canned.retryAfterS ? canned.retryAfterS : 0);
          assert.ok(wait >= floor - 5 && wait <= floor * 1.1 + 5, `attempt ${attempt} waits about ${floor}s (${wait}s)`);
          if (last !== null) assert.ok(wait >= last - 5, "and never shrinks");
          last = wait;
          assert.equal((await w.run()).claimed, 0, "nothing is claimed before the backoff is over");
          await w.ready(e.import_id);
        } else {
          assert.deepEqual([s.dead, j.state, j.last_error], [1, "dead", error]);
        }
      }
      assert.equal(w.model.sends.length, 5);
      assert.deepEqual(await states(w, e.import_id), { import: "failed", task: "released", job: "dead" });
      assert.equal((await w.taskOf(e.import_id)).release_reason, "dead");
      assert.equal((await w.importRow(e.import_id)).last_error, error);
      assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 0, "nothing is charged");
      assert.equal((await w.extractions(e.import_id)).length, 0);
      assert.ok((await w.spends(owner)).every((r) => Number(r.cost_micro_usd) === 0), "a refused call cost nothing");
    } finally { await w.db.close(); }
  });
}

test("a timeout may have billed, so its maximum stays held: the retry can't fit under the ceiling and the import goes to review, uncharged", async () => {
  const w = await workerFixture({ simulator: () => ({ timeout: true }) });
  try {
    // Sonnet: two of its calls don't fit under one ceiling. Two of Haiku's do, and it is tried again.
    await w.setOps({ model_classify: "claude-sonnet-5-6", model_extract: "claude-sonnet-5-6" });
    const e = await w.submitFixture(owner, "flight");
    const s = await w.run();
    assert.deepEqual([s.retried, (await w.job(e.import_id)).last_error], [1, "model_timeout"]);
    const [spend] = await w.spends(owner);
    assert.equal(Number(spend.cost_micro_usd), Number(spend.max_cost_micro_usd), "the unknown cost keeps its maximum");
    await w.ready(e.import_id);
    const again = await w.run();
    assert.equal(again.completed, 1);
    assert.equal(w.model.sends.length, 1, "no second call was made");
    assert.deepEqual([(await w.importRow(e.import_id)).status, (await w.taskOf(e.import_id)).state, (await w.taskOf(e.import_id)).release_reason], ["needs_review", "released", "not_charged"]);
  } finally { await w.db.close(); }
});

// Neither loses the capture at once: a request the model rejects is tried again well apart until its attempts run out, and a
// refused key is nobody's attempt at all (ai-account-outage.test.mjs).
test("a model that rejects the request costs the capture one attempt, and one that rejects the key costs it none", async () => {
  for (const [status, attempts] of [[400, 1], [401, 0]]) {
    const w = await workerFixture({ simulator: () => ({ status }) });
    try {
      const e = await w.submitFixture(owner, "flight");
      const s = await w.run(), after = await states(w, e.import_id);
      assert.deepEqual([s.dead, after.import, after.job, (await w.job(e.import_id)).attempts], [0, "queued", "pending", attempts], String(status));
    } finally { await w.db.close(); }
  }
});

test("an API outage leaves the jobs queued: the claim failing, the database dropping mid-job, and the model down", async () => {
  const w = await workerFixture();
  try {
    const a = await w.submitFixture(owner, "flight");
    const b = await w.submitFixture(owner, "receipt");
    // The database can't be reached for the claim: the pass ends, nothing moved.
    const down = await w.run({ store: flaky(w, "inbox_claim_jobs", 5) });
    assert.deepEqual([down.claimed, down.stopped], [0, "claim_failed"]);
    assert.deepEqual([(await w.job(a.import_id)).state, (await w.job(b.import_id)).state], ["pending", "pending"]);
    assert.deepEqual([(await w.job(a.import_id)).attempts, (await w.importRow(a.import_id)).status], [0, "queued"]);
    // It drops while loading: the lease is left, and the sweep puts the job back.
    const mid = await w.run({ store: flaky(w, "inbox_worker_load", 2) });
    assert.deepEqual([mid.claimed, mid.unavailable, mid.completed], [2, 2, 0]);
    for (const e of [a, b]) await w.expire((await w.job(e.import_id)).id);
    await w.sweep();
    assert.deepEqual([(await w.job(a.import_id)).state, (await w.importRow(a.import_id)).status], ["pending", "queued"]);
    assert.equal(await settled(w), 0);
  } finally { await w.db.close(); }
  const m = await workerFixture({ simulator: () => ({ status: 503 }) });
  try {
    const e = await m.submitFixture(owner, "flight");
    const s = await m.run();
    assert.deepEqual([s.retried, s.dead], [1, 0]);
    assert.deepEqual(await states(m, e.import_id), { import: "queued", task: "reserved", job: "pending" }, "the model being down leaves it queued, not failed");
  } finally { await m.db.close(); }
});

test("a booking whose reference matches an EARLIER import by the same user goes to review as a possible amendment, and is never auto-filed (BENCHMARK finding 1)", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const gates = { thresholdMet: true };
    // Baseline: with every gate open the first booking IS filed without a person.
    const first = await w.submitUrl(owner, withFlight(w, "https://airline.example/original"));
    await w.run(gates);
    const a = (await w.actions(first.import_id))[0];
    assert.deepEqual([(await w.importRow(first.import_id)).status, a.policy, a.state], ["ready", "auto", "approved"]);

    // The airline sends an amendment: the same reference, other times. It must not file as a second plan.
    const amended = { ...flightLd, reservationFor: { ...flightLd.reservationFor, departureTime: "2027-01-12T09:10:00+00:00", arrivalTime: "2027-01-12T12:30:00+00:00" } };
    const second = await w.submitUrl(owner, withFlight(w, "https://airline.example/amended", amended));
    await w.run(gates);
    const b = (await w.actions(second.import_id))[0];
    assert.equal((await w.importRow(second.import_id)).status, "needs_review");
    assert.deepEqual([b.policy, b.state], ["review", "proposed"]);
    assert.equal(b.match.possible_amendment, true);
    assert.ok(b.match.policy_reasons.includes("possible_amendment"));
    assert.equal(b.match.show_both, true, "review shows both");
    assert.ok(b.match.candidates.some((c) => c.kind === "import" && c.id === first.import_id && c.reasons.some((r) => r.signal === "reference")));

    // A model-read copy of the same booking (the airline's e-mail, as text) is held too.
    const third = await w.submitFixture(owner, "flight");
    await w.run(gates);
    const c = (await w.actions(third.import_id))[0];
    assert.deepEqual([(await w.importRow(third.import_id)).status, c.state, c.match.possible_amendment], ["needs_review", "proposed", true]);

    // A different reference is a different booking: nothing holds it.
    const other2 = await w.submitUrl(owner, withFlight(w, "https://airline.example/other", { ...flightLd, reservationNumber: "ZK4PLM" }));
    await w.run(gates);
    const d = (await w.actions(other2.import_id))[0];
    assert.deepEqual([(await w.importRow(other2.import_id)).status, d.state, d.match.possible_amendment], ["ready", "approved", false]);
    // Another user's booking with the same reference is no earlier import of THIS user.
    const theirs = await w.submitUrl(other, withFlight(w, "https://airline.example/theirs"));
    await w.run(gates);
    assert.deepEqual([(await w.importRow(theirs.import_id)).status, (await w.actions(theirs.import_id))[0].match.possible_amendment], ["ready", false]);
  } finally { await w.db.close(); }
});

test("an amendment-like booking is also held when auto-filing is off (it was review already) and the reason is recorded", async () => {
  const w = await workerFixture();
  try {
    await w.submitUrl(owner, withFlight(w, "https://airline.example/a"));
    await w.run();
    // With reconciliation (CONTRACT §15) the same booking again is a repeat: nothing is proposed, nothing filed.
    const e = await w.submitUrl(owner, withFlight(w, "https://airline.example/b", { ...flightLd, name: "Changed" }));
    await w.run();
    assert.deepEqual([(await w.importRow(e.import_id)).status, (await w.actions(e.import_id)).length], ["duplicate", 0]);
    // When reconciliation can't answer (its lookup fails), the S1-08 guard still holds it for a person, as before.
    const f = await w.submitUrl(owner, withFlight(w, "https://airline.example/c", { ...flightLd, name: "Changed again" }));
    await w.run({ store: flaky(w, "inbox_reconcile_lookup", 10) });
    const [act] = await w.actions(f.import_id);
    assert.equal(act.state, "proposed");
    assert.ok(act.match.policy_reasons.includes("possible_amendment") && act.match.policy_reasons.includes("not_opted_in"));
    assert.equal(act.match.reconcile, undefined, "decided by the guard, not by reconciliation");
  } finally { await w.db.close(); }
});

test("the same content as an earlier import is a duplicate: no model, no charge, nothing proposed", async () => {
  const w = await workerFixture();
  try {
    const first = await w.submitFixture(owner, "receipt");
    const second = await w.submitText(owner, `${textOf("receipt")} `);
    // Make the second one byte-identical in the database, as a race between two ingests could.
    await w.db.query("UPDATE inbox_imports SET content_hash = (SELECT content_hash FROM inbox_imports WHERE id = $1) WHERE id = $2", [first.import_id, second.import_id]);
    await w.db.query("UPDATE inbox_imports SET created_at = created_at + interval '1 second' WHERE id = $1", [second.import_id]);
    const s = await w.run();
    assert.equal(s.completed, 2);
    const dup = await w.importRow(second.import_id);
    assert.deepEqual([dup.status, dup.duplicate_of], ["duplicate", first.import_id]);
    assert.deepEqual([(await w.actions(second.import_id)).length, (await w.extractions(second.import_id)).length], [0, 0]);
    assert.equal(await w.taskOf(second.import_id), undefined, "no task is reserved for it (S1-15)");
    assert.equal(w.model.sends.length, 1, "only the first was read");
  } finally { await w.db.close(); }
});

test("a link with nothing readable keeps its URL for review: a bare list.add_link, no model, no charge", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitUrl(owner, "https://blog.example/unreachable-page");
    await w.run();
    assert.equal(w.model.sends.length, 0);
    const [x] = await w.extractions(e.import_id);
    assert.deepEqual([x.kind, x.domain, x.validation.level], ["det", "link", "unverifiable"]);
    const [a] = await w.actions(e.import_id);
    assert.deepEqual([a.kind, a.state, a.payload.url], ["list.add_link", "proposed", "https://blog.example/unreachable-page"]);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    assert.equal(await w.taskOf(e.import_id), undefined, "no task is reserved for a bare link (S1-15)");
  } finally { await w.db.close(); }
});

test("sensitive content, unreadable notes and low-evidence bookings go to review without a proposal that would file", async () => {
  const w = await workerFixture();
  try {
    const bank = await w.submitFixture(owner, "bank");
    const vague = await w.submitFixture(owner, "vague");
    const low = await w.submitFixture(owner, "low-evidence");
    await w.run();
    for (const e of [bank, vague, low]) assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    assert.deepEqual(await w.actions(bank.import_id), []);
    assert.equal((await w.importRow(bank.import_id)).last_error, "sensitive");
    assert.equal(w.model.sends.filter((b) => JSON.stringify(b).includes("Statement")).length, 0, "the sensitive text never reached the model");
    assert.deepEqual(await w.actions(vague.import_id), []);
    assert.ok((await w.actions(low.import_id)).every((a) => a.state === "proposed"));
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 0, "none of them is a task");
  } finally { await w.db.close(); }
});

test("the end-to-end slice on recorded replies: every fixture through the stages, the policy and inbox_state", async () => {
  const w = await workerFixture();
  try {
    const ids = ["flight", "hotel", "train", "event", "receipt", "recipe"];
    const entries = {};
    for (const id of ids) entries[id] = await w.submitFixture(owner, id);
    const s = await w.run();
    assert.deepEqual([s.claimed, s.completed, s.dead], [ids.length, ids.length, 0]);
    const kinds = { flight: "trip.add_plans", hotel: "trip.add_plans", train: "trip.add_plans", event: "trip.add_plans", receipt: "receipt.create", recipe: "recipe.create" };
    for (const id of ids) {
      const [a, ...rest] = await w.actions(entries[id].import_id);
      assert.equal(rest.length, 0, id);
      assert.deepEqual([a.kind, a.state, a.policy], [kinds[id], "proposed", "review"], `${id} waits for a person (auto-filing is off)`);
      assert.equal((await w.importRow(entries[id].import_id)).status, "needs_review", id);
      assert.equal((await w.taskOf(entries[id].import_id)).state, "settled", id);
    }
    const state = (await w.call(owner, "inbox_state")).data;
    assert.equal(state.unresolved, ids.length);
    assert.equal(state.actions.length, ids.length);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, ids.length);
    // The user confirms one; the device claims, applies and acknowledges it.
    const flight = state.actions.find((a) => a.import_id === entries.flight.import_id);
    const device = "11111111-1111-4111-8111-111111111111";
    const decided = await w.call(owner, "inbox_decide", { p_action: flight.id, p_decision: "confirm", p_version: flight.version });
    assert.equal(decided.ok, true);
    assert.equal((await w.call(owner, "inbox_claim_apply", { p_action: flight.id, p_device: device })).ok, true);
    assert.equal((await w.call(owner, "inbox_ack_applied", { p_action: flight.id, p_device: device, p_applied: JSON.stringify({}) })).ok, true);
    assert.equal((await w.importRow(entries.flight.import_id)).status, "filed");
  } finally { await w.db.close(); }
});

test("with every gate open the verified, reversible cases are filed, and the rest still wait (the auto column, on recorded replies)", async () => {
  const w = await workerFixture({ autoFile: true });
  try {
    await w.enable("auto_file");
    const ids = ["flight", "hotel", "receipt", "recipe", "low-evidence"];
    const entries = {};
    for (const id of ids) entries[id] = await w.submitFixture(owner, id);
    await w.run({ thresholdMet: true });
    const status = async (id) => (await w.importRow(entries[id].import_id)).status;
    assert.equal(await status("flight"), "ready");
    assert.equal(await status("hotel"), "ready");
    assert.equal(await status("recipe"), "needs_review", "a recipe read by the model is not structured: review");
    assert.equal(await status("low-evidence"), "needs_review");
    for (const id of ["flight", "hotel"]) assert.deepEqual((await w.actions(entries[id].import_id)).map((a) => [a.state, a.policy]), [["approved", "auto"]]);
    assert.equal(await status("receipt"), "ready", "a grocery receipt whose totals reconcile is filed");
    assert.equal((await w.actions(entries.receipt.import_id))[0].kind, "receipt.create");
    assert.equal((await w.call(owner, "inbox_state")).data.unresolved, 2, "only the recipe and the low-evidence booking wait for a person");
  } finally { await w.db.close(); }
});

test("nothing logged, audited or answered contains content (PLAN §9)", async () => {
  const w = await workerFixture();
  try {
    const flight = await w.submitFixture(owner, "flight");
    const page = await w.submitUrl(owner, withFlight(w, "https://secret-airline.example/booking/QX7RTZ?token=abc"));
    const receipt = await w.submitFixture(owner, "receipt");
    const h = handlerFor(w);
    const { lines } = await captured(async () => {
      const res = await h.call({ mode: "instant" });
      assert.equal(res.status, 202);
      await h.settled();
    });
    const all = [...lines, ...w.logs.map((l) => JSON.stringify(l))];
    for (const e of [flight, page, receipt]) for (const ev of await w.events(e.import_id)) all.push(JSON.stringify(ev));
    const sentinels = ["QX7RTZ", "Skylark", "Gatwick", "GREENLEAF", "BANANAS", "A. Traveller", "secret-airline", "token=abc", "£", "148.20", "Lisbon", "airline.example"];
    assert.ok(all.length > 6, "there is something to check");
    for (const line of all) for (const s of sentinels) assert.ok(!line.includes(s), `${s} is not in: ${line.slice(0, 160)}`);
    // Even an id is kept out of the log lines (the audit events hold ids; the logs do not).
    for (const line of [...lines, ...w.logs.map((l) => JSON.stringify(l))]) assert.doesNotMatch(line, /[0-9a-f]{8}-[0-9a-f]{4}-/);
  } finally { await w.db.close(); }
});

test("the ledger brackets the call: the task's cost is what the calls cost, under the ceiling, and a settled task is charged once", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitFixture(owner, "grocery-receipt".replace("grocery-", ""));
    await w.run();
    const t = await w.taskOf(e.import_id);
    const [spend] = await w.spends(owner);
    assert.equal(Number(t.cost_micro_usd), Number(spend.cost_micro_usd));
    assert.ok(Number(t.cost_micro_usd) > 0 && Number(t.cost_micro_usd) <= Number(t.ceiling_micro_usd));
    assert.ok(Number(t.ceiling_micro_usd) <= Math.round(2.5 * PENNY), "the free tier's 2.5p ceiling at the default rate");
    assert.equal(spend.mode, "standard");
    assert.ok(Number(spend.max_cost_micro_usd) >= Number(spend.cost_micro_usd), "the hold covered the real cost");
    // Settling again changes nothing.
    assert.equal((await w.must("clearlist_ai_settle", { p_task: t.id })).changed, false);
  } finally { await w.db.close(); }
});
