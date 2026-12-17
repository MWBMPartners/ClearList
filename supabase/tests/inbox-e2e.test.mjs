import assert from "node:assert/strict";
import test from "node:test";
import { captured, confirmAndApply, deviceOf, flightLd, gateFixture, handlerFor, other, owner, pageWith, syntheticAdapter, textItem, textOf, urlItem } from "./inbox-gate-harness.mjs";

// The Smart Inbox slice, end to end (S1-13; ACCEPTANCE §1.5, §1.13, §3.5, §4.6, §4.10, §4.21, §5.8, §5.14): a test_synthetic capture
// through submitTrusted, the worker (inbox-worker handler) on RECORDED model replies, inbox_state, then a simulated device that
// decides, claims, acknowledges and undoes. PGlite, no network, no real model, no secrets.

const SENTINELS = ["QX7RTZ", "Skylark", "Gatwick", "Lisbon", "GREENLEAF", "BANANAS", "A. Traveller", "secret-airline", "token=abc", "148.20", "airline.example", "Harbourview"];

/** A world whose owner submits through the trusted entry as a synthetic adapter would. */
async function world(options) {
  const w = await gateFixture(options);
  const adapter = syntheticAdapter(w, () => owner);
  const as = (uid) => syntheticAdapter(w, () => uid);
  /** One item captured through the trusted entry; its import entry. */
  const capture = async (item, uid = owner, row) => {
    const out = await as(uid).submit([item], { row });
    assert.equal(out.ok, true, JSON.stringify(out));
    return out.body.imports[0];
  };
  const text = (id, uid) => capture(textItem(textOf(id)), uid);
  const page = (url, ld, uid) => { w.pages.set(url, pageWith(ld)); return capture(urlItem(url), uid); };
  /** The worker handler runs one pass, exactly as the kick or cron would. */
  const pass = async () => {
    const h = handlerFor(w);
    const { lines } = await captured(async () => { assert.equal((await h.call({ mode: "instant" })).status, 202); await h.settled(); });
    return lines;
  };
  return { w, adapter, capture, text, page, pass };
}
const status = async (w, e) => (await w.importRow(e.import_id)).status;
const only = async (w, e) => { const acts = (await w.actions(e.import_id)).filter((a) => a.state !== "superseded"); assert.equal(acts.length, 1); return acts[0]; };

test("a booking with JSON-LD: no model call, no charge; the user confirms, the device applies, the user undoes (ACCEPTANCE §3.5, §4.25)", async () => {
  const { w, page, pass } = await world();
  try {
    const e = await page("https://airline.example/trip/1", [flightLd]);
    assert.equal(e.status, "queued", "captured: nothing waits on AI, nothing was organised yet");
    assert.equal((await w.importRow(e.import_id)).channel, "test_synthetic");
    assert.equal((await w.call(owner, "inbox_state")).data.unresolved, 0, "a queued capture is not an exception");
    await pass();
    // Deterministic: no model, no ledger row, the task released uncharged.
    assert.equal(w.model.sends.length + w.model.counts, 0);
    assert.deepEqual(await w.spends(owner), []);
    assert.deepEqual([(await w.taskOf(e.import_id)).state, (await w.taskOf(e.import_id)).release_reason], ["released", "not_charged"]);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 0);
    assert.equal(await status(w, e), "needs_review", "auto-filing is opt-in: a private draft waits");
    const device = deviceOf(w, owner);
    const state = await device.state();
    assert.equal(state.unresolved, 1);
    const action = await device.actionOf(e.import_id);
    assert.deepEqual([action.kind, action.state, action.policy], ["trip.add_plans", "proposed", "review"]);
    assert.ok(action.payload.new_ids.trip && action.payload.new_ids.plans.length === 1, "the server allocated the ids");
    // Decide, claim, ack.
    const applied = await confirmAndApply(device, action);
    assert.deepEqual([applied.action.state, applied.import.status, applied.unresolved], ["applied", "filed", 0]);
    assert.equal(await status(w, e), "filed");
    assert.equal((await device.state()).unresolved, 0);
    // Undo.
    const undone = await device.undo(action.id, applied.action.version);
    assert.equal(undone.ok, true, undone.message);
    assert.deepEqual([undone.data.action.state, undone.data.import.status], ["undone", "undone"]);
    assert.deepEqual((await w.balance(owner)).data.inbox.tasksUsed, 0, "undo changes no charge");
    assert.deepEqual(await w.spends(owner), []);
  } finally { await w.db.close(); }
});

test("a receipt: one model call, one charge; filed on confirm, undone, and the charge stays (ACCEPTANCE §1.10, §4.10)", async () => {
  const { w, text, pass } = await world();
  try {
    const e = await text("receipt");
    await pass();
    assert.equal(w.model.sends.length, 1);
    const [x] = await w.extractions(e.import_id);
    assert.deepEqual([x.kind, x.domain], ["model", "receipt"]);
    const spends = await w.spends(owner);
    assert.deepEqual(spends.map((s) => [s.state, s.mode]), [["done", "standard"]]);
    assert.equal(Number(spends[0].cost_micro_usd), Number(x.cost_micro_usd));
    assert.deepEqual([(await w.taskOf(e.import_id)).state, (await w.balance(owner)).data.inbox.tasksUsed], ["settled", 1]);
    const device = deviceOf(w, owner);
    const action = await device.actionOf(e.import_id);
    assert.deepEqual([action.kind, action.state], ["receipt.create", "proposed"]);
    const applied = await confirmAndApply(device, action);
    assert.equal(applied.import.status, "filed");
    assert.equal((await device.undo(action.id, applied.action.version)).data.import.status, "undone");
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 1, "an undone import was still a processed task");
    assert.equal((await w.spends(owner)).length, 1);
  } finally { await w.db.close(); }
});

test("a recipe: saved with its suggested items marked not on a list (ACCEPTANCE §1.11)", async () => {
  const { w, text, pass } = await world();
  try {
    const e = await text("recipe");
    await pass();
    const device = deviceOf(w, owner);
    const action = await device.actionOf(e.import_id);
    assert.deepEqual([action.kind, action.state], ["recipe.create", "proposed"]);
    assert.ok(action.payload.suggested_items.length > 0);
    assert.ok(action.payload.suggested_items.every((s) => s.status === "not_on_list"), "suggestions, not list items");
    assert.equal((await confirmAndApply(device, action)).import.status, "filed");
  } finally { await w.db.close(); }
});

test("a link keeps its URL: a bare list.add_link, no model, no charge, filed on confirm (ACCEPTANCE §2.12)", async () => {
  const { w, capture, pass } = await world();
  try {
    const e = await capture(urlItem("https://blog.example/unreachable-page"));
    await pass();
    assert.equal(w.model.sends.length + w.model.counts, 0);
    assert.deepEqual(await w.spends(owner), []);
    const device = deviceOf(w, owner);
    const action = await device.actionOf(e.import_id);
    assert.deepEqual([action.kind, action.state, action.payload.url], ["list.add_link", "proposed", "https://blog.example/unreachable-page"]);
    assert.equal((await confirmAndApply(device, action)).import.status, "filed");
  } finally { await w.db.close(); }
});

test("an ambiguous trip becomes one which_trip question; nothing is filed until the user answers (ACCEPTANCE §4.2)", async () => {
  const { w, text, page, pass } = await world();
  try {
    await page("https://a.example/1", [{ ...flightLd, reservationNumber: "AAAAA1" }]);
    await pass();
    await page("https://a.example/2", [{ ...flightLd, reservationNumber: "BBBBB2" }]);
    await pass();
    const e = await text("flight");
    await pass();
    const act = await only(w, e);
    assert.equal(await status(w, e), "needs_review");
    assert.deepEqual([act.state, act.policy], ["proposed", "review"]);
    assert.equal(act.question.kind, "which_trip");
    assert.equal(act.question.options.length, 2);
    assert.equal(act.question.allow_new, true);
    assert.ok(act.match.policy_reasons.includes("ambiguous_target"));
    const device = deviceOf(w, owner);
    const seen = (await device.state()).actions.find((a) => a.id === act.id);
    assert.equal(seen.question.kind, "which_trip", "the device is asked");
    assert.equal(seen.state, "proposed");
    // The answer is the device's (it chooses a trip locally); the confirmation then files it.
    assert.equal((await confirmAndApply(device, seen)).import.status, "filed");
  } finally { await w.db.close(); }
});

test("Free: 4 tasks, the 5th capture is held as quota_held with its status shown, and no model reads it (ACCEPTANCE §4.20, §4.24)", async () => {
  const { w, text, capture, pass } = await world({ pro: false });
  try {
    const entries = [];
    for (const id of ["flight", "hotel", "receipt", "recipe"]) entries.push(await text(id));
    const fifth = await text("train");
    assert.deepEqual([...entries, fifth].map((e) => e.status), ["queued", "queued", "queued", "queued", "quota_held"]);
    await pass();
    assert.equal(w.model.sends.length, 4);
    for (const e of entries) assert.equal(await status(w, e), "needs_review");
    const held = await w.importRow(fifth.import_id);
    assert.deepEqual([held.status, held.last_error], ["quota_held", "quota_exhausted"]);
    assert.deepEqual(await w.actions(fifth.import_id), []);
    const balance = (await w.balance(owner)).data.inbox;
    assert.deepEqual([balance.tier, balance.tasksUsed, balance.tasksRemaining], ["free", 4, 0]);
    const state = await deviceOf(w, owner).state();
    assert.equal(state.unresolved, 5, "four to review and one on hold");
    assert.ok(state.imports.some((i) => i.id === fifth.import_id && i.status === "quota_held"));
    // Every capture reserves a task at submit, before it is known to be deterministic, so past 4 even a plain link is held
    // (a limit of the reservation design, recorded in PROGRESS.md for the security review and S1-15).
    const link = await capture(urlItem("https://blog.example/free-link"));
    assert.equal(link.status, "quota_held");
  } finally { await w.db.close(); }
});

test("no consent: the capture is held as consent_held, nothing is read or charged, and a later capture runs once the user consents (ACCEPTANCE §5.8)", async () => {
  const { w, text, pass } = await world({ consent: false });
  try {
    const e = await text("receipt");
    await pass();
    assert.equal(await status(w, e), "consent_held");
    assert.equal(w.model.sends.length + w.model.counts, 0);
    assert.deepEqual(await w.spends(owner), []);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 0);
    const device = deviceOf(w, owner);
    assert.equal((await device.state()).unresolved, 1, "consent_held is an exception the user sees");
    assert.deepEqual(await w.actions(e.import_id), []);
    // The user consents. A NEW capture is then organised; the held one has no resume path yet (recorded in PROGRESS.md for S1-15).
    assert.equal((await w.consent(owner)).ok, true);
    const next = await text("recipe");
    await pass();
    assert.equal(await status(w, next), "needs_review");
    assert.equal(w.model.sends.length, 1);
    assert.equal(await status(w, e), "consent_held", "the earlier capture stays held and visible, never silently read");
  } finally { await w.db.close(); }
});

test("a duplicate resubmit is charged once: a retried capture replays, a second copy of the same content is a duplicate at once (ACCEPTANCE §3.21, §4.6)", async () => {
  const { w, adapter, pass } = await world();
  try {
    const items = [textItem(textOf("receipt"))];
    const row = { capture_id: crypto.randomUUID() };
    const first = await adapter.submit(items, { row });
    assert.equal(first.status, 202);
    const replay = await adapter.submit(items, { row });
    assert.equal(replay.status, 200, "the same capture again is a replay");
    assert.deepEqual(replay.body, first.body);
    assert.equal(await w.count("inbox_imports"), 1);
    assert.equal(await w.count("clearlist_ai_tasks"), 1, "one reservation");
    // The same content captured again, as a new capture: found before any paid extraction (CONTRACT §6).
    const again = await adapter.submit([textItem(textOf("receipt"))]);
    assert.equal(again.status, 202);
    const [one, two] = [first.body.imports[0], again.body.imports[0]];
    assert.equal(two.status, "duplicate");
    assert.equal(await w.count("clearlist_ai_tasks"), 1, "no second reservation");
    await pass();
    assert.deepEqual([(await w.importRow(one.import_id)).status, (await w.importRow(two.import_id)).status], ["needs_review", "duplicate"]);
    assert.equal((await w.importRow(two.import_id)).duplicate_of, one.import_id);
    assert.equal(w.model.sends.length, 1, "read once");
    assert.equal((await w.spends(owner)).length, 1);
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 1, "charged once for two captures");
    assert.deepEqual(await w.actions(two.import_id), []);
  } finally { await w.db.close(); }
});

test("an amendment-like booking never files by itself, even with every auto-filing gate open (BENCHMARK finding 1, ACCEPTANCE §4.1)", async () => {
  const { w, page } = await world({ autoFile: true });
  try {
    await w.enable("auto_file");
    const gates = { thresholdMet: true };
    const run = () => w.run(gates);
    const first = await page("https://airline.example/original", [flightLd]);
    await run();
    assert.equal(await status(w, first), "ready", "the first booking is verified, private and reversible: filed");
    assert.deepEqual((await w.actions(first.import_id)).map((a) => [a.state, a.policy]), [["approved", "auto"]]);
    const amended = { ...flightLd, reservationFor: { ...flightLd.reservationFor, departureTime: "2027-01-12T09:10:00+00:00", arrivalTime: "2027-01-12T12:30:00+00:00" } };
    const second = await page("https://airline.example/amended", [amended]);
    await run();
    assert.equal(await status(w, second), "needs_review");
    const act = await only(w, second);
    assert.deepEqual([act.state, act.policy, act.match.possible_amendment, act.match.show_both], ["proposed", "review", true, true]);
    // Nothing but the user can resolve it; the device sees both.
    const device = deviceOf(w, owner);
    assert.equal((await device.state()).unresolved, 1);
    assert.equal(await w.count("inbox_actions", "state = 'approved' AND import_id = $1", [second.import_id]), 0);
  } finally { await w.db.close(); }
});

test("the ledger and the queue after a mixed session add up: every import accounted for, one charge per model task (ACCEPTANCE §4.10, §4.22)", async () => {
  const { w, text, page, pass } = await world();
  try {
    const entries = [await text("flight"), await text("receipt"), await text("recipe"), await page("https://airline.example/x", [flightLd])];
    await pass();
    const tasks = await w.tasks(owner);
    assert.deepEqual(tasks.map((t) => t.state).sort(), ["released", "settled", "settled", "settled"]);
    const spends = await w.spends(owner);
    assert.equal(spends.length, 3);
    const total = spends.reduce((n, s) => n + Number(s.cost_micro_usd), 0);
    assert.equal(tasks.reduce((n, t) => n + Number(t.cost_micro_usd), 0), total, "task costs equal call costs");
    assert.ok(spends.every((s) => s.state === "done" && Number(s.cost_micro_usd) <= Number(s.max_cost_micro_usd)));
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 3);
    assert.equal(await w.count("inbox_jobs", "state = 'done'"), entries.length);
    // Running the worker again changes nothing.
    const before = JSON.stringify([await w.spends(owner), await w.tasks(owner)]);
    await pass();
    assert.equal(JSON.stringify([await w.spends(owner), await w.tasks(owner)]), before);
    // Another user's meters are untouched.
    assert.equal((await w.balance(other)).data.inbox.tasksUsed, 0);
  } finally { await w.db.close(); }
});

test("no content appears in any log line or audit event from capture to undo (PLAN §9)", async () => {
  const { w, adapter, pass } = await world();
  try {
    const all = [];
    const cap = await captured(async () => {
      await adapter.submit([textItem(textOf("flight"))]);
      await adapter.submit([urlItem("https://secret-airline.example/booking/QX7RTZ?token=abc")]);
      w.pages.set("https://secret-airline.example/booking/QX7RTZ?token=abc", pageWith([{ ...flightLd, reservationNumber: "QX7RTZ" }]));
      await adapter.submit([textItem(textOf("receipt"))]);
    });
    all.push(...cap.lines);
    all.push(...(await pass()), ...w.logs.map((l) => JSON.stringify(l)));
    const device = deviceOf(w, owner);
    const applied = [];
    const ops = await captured(async () => {
      for (const a of (await device.state()).actions) {
        const r = await confirmAndApply(device, a);
        applied.push([a, r]);
      }
      const [first, ack] = applied[0];
      await device.undo(first.id, ack.action.version);
    });
    all.push(...ops.lines);
    for (const r of (await w.db.query("SELECT detail, event, actor FROM inbox_events")).rows) all.push(JSON.stringify(r));
    assert.ok(all.length > 8, "there is something to check");
    for (const line of all) for (const s of SENTINELS) assert.ok(!line.includes(s), `${s} in: ${line.slice(0, 160)}`);
  } finally { await w.db.close(); }
});
