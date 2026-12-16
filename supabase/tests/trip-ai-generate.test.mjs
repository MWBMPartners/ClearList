import assert from "node:assert/strict";
import test from "node:test";
import { ANTHROPIC_URL, FALLBACK_BETA } from "../functions/parse-receipt/anthropic.ts";
import { promptOf } from "../functions/trip-ai/anthropic.ts";
import { GenerationError } from "../functions/trip-ai/generate.ts";
import { MAX_CANDIDATES, MODEL } from "../functions/trip-ai/limits.ts";
import { activity, anthropicStub, claudeMessage, consoleOf, edgeFixture, stubbedGenerator } from "./trip-ai-harness.mjs";
import { owner, R, S1, T1 } from "./trip-ai-fixture.mjs";

// The Anthropic gateway of the trip-ai model stage (AI trips plan B4): the request it sends, how each provider
// failure ends a run, retries, deadlines and usage. Through the real handler, store and SQL (the AI trip fixture's
// PGlite database) where a run's end matters, and against the Generator alone for timing. Anthropic is a stubbed
// fetch; nothing reaches a network.

const PREFS = { interests: ["food", "culture"], transport: ["walk", "transit"], pace: "balanced", budget: "medium", startHour: 9, endHour: 18,
  maxWalkMinutes: 60, avoid: ["crowds"], needs: { children: false, stepFree: false, meals: true } };
const SCOPE = { listIds: [S1, T1], days: ["2027-03-02"] };
const GOOD_PAYLOAD = () => ({ activities: [activity(0), activity(1, { name: "Villa Farnesina", query: "Villa Farnesina Rome" })] });
const GOOD = claudeMessage(GOOD_PAYLOAD());

const ok = (r, status = 200) => { assert.equal(r.status, status, JSON.stringify(r.body)); return r.body; };
/** A generation by Olive on R (S1 and T1 on 2 March) run to its end; the run's row. */
async function generate(h, { replaceIds } = {}) {
  const run = ok(await h.send(owner, { op: "consent", tripId: R, mode: "once" })).run.id;
  ok(await h.send(owner, { op: "questions", tripId: R, runId: run, scope: SCOPE }));
  ok(await h.send(owner, { op: "generate", tripId: R, runId: run, preferences: PREFS, ...(replaceIds ? { replaceIds } : {}) }), 202);
  await h.settle();
  return (await h.db.query("SELECT id, status, error_code, model, input_tokens, output_tokens FROM trip_ai_runs WHERE id=$1", [run])).rows[0];
}
const usageRows = async h => (await h.db.query(`SELECT success, error_code, model, input_tokens, output_tokens, latency_ms FROM clearlist_api_usage
  WHERE endpoint='trip-ai-generation' ORDER BY called_at, id`)).rows;

// A local trip's snapshot for the Generator alone: a root, two stops (one with a sub-plan list of plans), Bath's zone.
const T = "7b000000-0000-4000-8000-000000000001", A = "7b000000-0000-4000-8000-000000000002", B = "7b000000-0000-4000-8000-000000000003";
const place = (name, lat, lng) => ({ name, address: "1 Street", lat, lng, tz: "Europe/London" });
const SNAPSHOT = {
  nodes: [{ id: T, parentId: null, name: "England", zone: null, startDate: null, endDate: null, place: null },
    { id: A, parentId: T, name: "Bath", zone: "Europe/London", startDate: "2027-05-01", endDate: "2027-05-02", place: place("Bath", 51.381, -2.359) },
    { id: B, parentId: T, name: "Wells", zone: "Europe/London", startDate: "2027-05-02", endDate: "2027-05-03", place: place("Wells", 51.209, -2.647) }],
  plans: [],
};
const runInput = (over = {}) => ({ runId: "7b000000-0000-4000-8000-0000000000ff", actor: "7b000000-0000-4000-8000-0000000000fe", tripId: T, mode: "local",
  snapshot: SNAPSHOT, hash: "0".repeat(64), scope: { listIds: [A, B], days: ["2027-05-01", "2027-05-02"] }, preferences: PREFS, replaceIds: [],
  local: SNAPSHOT, ...over });
/** The GenerationError [promise] rejects with. */
async function rejection(promise) {
  try { await promise; } catch (e) { assert.ok(e instanceof GenerationError, String(e)); return e; }
  assert.fail("no GenerationError");
}

test("the request is the documented Messages call: model, effort, output budget, fallback, headers; no sampling, thinking or tools", async () => {
  const stub = anthropicStub(GOOD);
  const h = await edgeFixture({ generator: stubbedGenerator(stub) });
  try {
    assert.equal((await generate(h)).status, "ready");
    const [call] = stub.calls;
    assert.equal(call.url, ANTHROPIC_URL);
    assert.deepEqual(call.headers, { "x-api-key": "test-only", "anthropic-version": "2023-06-01", "anthropic-beta": FALLBACK_BETA,
      "content-type": "application/json" });
    const { model, max_tokens, fallbacks, output_config } = call.body;
    assert.deepEqual([model, max_tokens, fallbacks, output_config.effort, output_config.format.type], [MODEL, 16000, "default", "medium", "json_schema"]);
    assert.equal(MODEL, "claude-sonnet-5-5");
    for (const k of ["temperature", "top_p", "top_k", "thinking", "tools", "tool_choice", "stream", "metadata", "stop_sequences"]) assert.ok(!(k in call.body), k);
    // The data document asks for at most MAX_CANDIDATES: two stop-days at a balanced pace, one spare each.
    assert.deepEqual(JSON.parse(call.body.messages[0].content[1].text).request, { activities: 8 });
    const busy = promptOf(runInput({ preferences: { ...PREFS, pace: "busy" }, scope: { listIds: [A, B], days: ["2027-05-01", "2027-05-02", "2027-05-03"] } }));
    assert.equal(busy.data.request.activities, MAX_CANDIDATES, "four stop-days at a busy pace would be 20");
  } finally { await h.db.close(); }
});

test("refusal, max_tokens, 429/529/5xx after one retry, other HTTP errors, a network failure, malformed replies and a timeout each fail with their code, refund and keep earlier drafts", async () => {
  const many = { activities: Array.from({ length: MAX_CANDIDATES + 1 }, (_, i) => activity(0, { name: `Place ${i}` })) };
  const cases = [
    // [label, replies, run error, calls, input tokens recorded]
    ["refusal", [claudeMessage(many, { stop_reason: "refusal" })], "provider_refused", 1, 1200],
    ["max_tokens", [claudeMessage('{"activities": [{"stop": 0, "na', { stop_reason: "max_tokens" })], "provider_truncated", 1, 1200],
    ["context window", [claudeMessage(many, { stop_reason: "model_context_window_exceeded" })], "provider_truncated", 1, 1200],
    // A usable reply under any stop reason but end_turn or stop_sequence is still refused.
    ["another stop reason", [claudeMessage(GOOD_PAYLOAD(), { stop_reason: "tool_use" })], "invalid_provider_response", 1, 1200],
    ["pause_turn", [claudeMessage(GOOD_PAYLOAD(), { stop_reason: "pause_turn" })], "invalid_provider_response", 1, 1200],
    ["no stop reason", [claudeMessage(GOOD_PAYLOAD(), { stop_reason: null })], "invalid_provider_response", 1, 1200],
    ["text that isn't JSON", [claudeMessage("Sure! Here are some ideas: the Colosseum.")], "invalid_provider_response", 1, 1200],
    ["no text block", [claudeMessage(many, { content: [{ type: "thinking", thinking: "", signature: "s" }] })], "invalid_provider_response", 1, 1200],
    ["the wrong shape", [claudeMessage({ activities: "Colosseum" })], "invalid_provider_response", 1, 1200],
    ["too many activities", [claudeMessage(many)], "invalid_provider_response", 1, 1200],
    ["an envelope that isn't JSON", [() => new Response("<html>Bad gateway</html>", { status: 200 })], "invalid_provider_response", 1, null],
    ["an envelope over a megabyte", [() => Response.json({ ...GOOD, padding: "x".repeat(1_000_000) })], "invalid_provider_response", 1, null],
    ["a reply text over 64 000 characters", [claudeMessage(JSON.stringify(GOOD_PAYLOAD()) + " ".repeat(64_000))], "invalid_provider_response", 1, 1200],
    ["529 twice", [529, 529], "provider_unavailable", 2, null],
    ["503 twice", [503, 503], "provider_unavailable", 2, null],
    ["429 twice", [429, 429], "provider_unavailable", 2, null],
    ["400", [400], "provider_unavailable", 1, null],
    ["401", [401], "provider_unavailable", 1, null],
    ["a network failure", ["network"], "provider_unavailable", 1, null],
    ["a timeout", ["hang"], "provider_timeout", 1, null],
    ["no activities", [claudeMessage({ activities: [] })], "no_candidates", 1, 1200],
    ["only unusable activities", [claudeMessage({ activities: [activity(5), activity(0, { name: "https://evil.example" })] })], "no_candidates", 1, 1200],
  ];
  for (const [label, replies, code, calls, tokens] of cases) {
    const stub = anthropicStub(...replies);
    const h = await edgeFixture({ generator: stubbedGenerator(stub, label === "a timeout" ? { timeoutMs: 40 } : {}) });
    try {
      const [earlier] = await h.seedDrafts({ poll_open: true });
      let run;
      await consoleOf(async () => { run = await generate(h, { replaceIds: [earlier] }); });
      assert.deepEqual([run.status, run.error_code], ["failed", code], label);
      assert.equal(stub.calls.length, calls, label);
      assert.equal(run.input_tokens, tokens, label);
      // Refunded with the code; the usage row has the model and the counts, nothing else.
      const [u] = await usageRows(h);
      assert.deepEqual([u.success, u.error_code, u.model, u.input_tokens], [false, code, MODEL, tokens], label);
      assert.ok(Number.isInteger(u.latency_ms) && u.latency_ms >= 0, label);
      // The draft the run would have replaced is untouched; nothing new was published.
      assert.deepEqual((await h.db.query("SELECT id, status, poll_open FROM trip_ai_suggestions")).rows, [{ id: earlier, status: "suggested", poll_open: true }], label);
    } finally { await h.db.close(); }
  }
  // A 5xx then a reply: one retry, and the run publishes.
  for (const first of [500, 503, 529, 429]) {
    const stub = anthropicStub(first, GOOD);
    const h = await edgeFixture({ generator: stubbedGenerator(stub) });
    try {
      let run;
      assert.deepEqual(await consoleOf(async () => { run = await generate(h); }), [`Trip AI model call failed: HTTP ${first}`]);
      assert.deepEqual([run.status, stub.calls.length], ["ready", 2], String(first));
      assert.equal(stub.calls[0].raw, stub.calls[1].raw, "the retry sends the same request");
    } finally { await h.db.close(); }
  }
});

test("the run's deadline aborts the model call and the wait before a retry, ending the run with deadline; the stage's own timeout is provider_timeout", async () => {
  // Aborted already: no call at all.
  const idle = anthropicStub();
  const gone = new AbortController();
  gone.abort();
  assert.equal((await rejection(stubbedGenerator(idle).candidates(runInput(), gone.signal))).code, "deadline");
  assert.equal(idle.calls.length, 0);
  // Aborted during the call, and during the wait before a retry (10 s, cut short).
  for (const replies of [["hang"], [503, GOOD]]) {
    const stub = anthropicStub(...replies);
    const run = new AbortController();
    const started = Date.now();
    setTimeout(() => run.abort(), 30);
    let e;
    await consoleOf(async () => { e = await rejection(stubbedGenerator(stub, { backoffMs: 10_000 }).candidates(runInput(), run.signal)); });
    assert.equal(e.code, "deadline", String(replies));
    assert.ok(Date.now() - started < 2_000, "stopped at once");
    assert.equal(stub.calls.length, 1);
    assert.deepEqual(Object.keys(e.usage).sort(), ["latencyMs", "model"]);
  }
  // The stage's own deadline covers every attempt and the waits: a long wait after a 503 is a timeout.
  const slow = anthropicStub(503, GOOD);
  let e;
  await consoleOf(async () => { e = await rejection(stubbedGenerator(slow, { backoffMs: 10_000, timeoutMs: 40 }).candidates(runInput(), new AbortController().signal)); });
  assert.deepEqual([e.code, slow.calls.length], ["provider_timeout", 1]);
});

test("a retry happens once, after the backoff, and only for 429, 529 and 5xx", async () => {
  const signal = new AbortController().signal;
  const stub = anthropicStub(503, GOOD);
  await consoleOf(async () => { await stubbedGenerator(stub, { backoffMs: 60 }).candidates(runInput(), signal); });
  assert.equal(stub.calls.length, 2);
  assert.ok(stub.calls[1].at - stub.calls[0].at >= 50, `waited ${stub.calls[1].at - stub.calls[0].at} ms`);
  for (const [replies, calls] of [[[529, 529, GOOD], 2], [[404, GOOD], 1], [[413, GOOD], 1], [["network", GOOD], 1]]) {
    const s = anthropicStub(...replies);
    let e;
    await consoleOf(async () => { e = await rejection(stubbedGenerator(s).candidates(runInput(), signal)); });
    assert.deepEqual([e.code, s.calls.length], ["provider_unavailable", calls], String(replies));
  }
});

test("usage records the serving model, tokens and latency, and no content", async () => {
  // A fallback model served it: its name is recorded. A name SQL wouldn't take is recorded as the requested model,
  // so the run still publishes (a refused usage would leave it unended).
  for (const [served, recorded] of [["claude-sonnet-5", "claude-sonnet-5"], ["Claude Sonnet:5@fallback", MODEL], ["claude_sonnet_5", MODEL]]) {
    const stub = anthropicStub(claudeMessage(GOOD_PAYLOAD(), { model: served, usage: { input_tokens: 2345, output_tokens: 678, cache_read_input_tokens: 9 } }));
    const h = await edgeFixture({ generator: stubbedGenerator(stub) });
    try {
      const run = await generate(h);
      assert.deepEqual([run.status, run.model, run.input_tokens, run.output_tokens], ["ready", recorded, 2345, 678], served);
      const [u] = await usageRows(h);
      assert.deepEqual([u.success, u.error_code, u.model, u.input_tokens, u.output_tokens], [true, null, recorded, 2345, 678]);
      assert.ok(Number.isInteger(u.latency_ms) && u.latency_ms >= 0);
    } finally { await h.db.close(); }
  }
  // The Generator's usage: exactly the counts, numbers only.
  const { candidates, usage } = await stubbedGenerator(anthropicStub(GOOD)).candidates(runInput(), new AbortController().signal);
  assert.equal(candidates.length, 2);
  assert.deepEqual(Object.keys(usage).sort(), ["inputTokens", "latencyMs", "model", "outputTokens"]);
  assert.deepEqual([usage.model, usage.inputTokens, usage.outputTokens], [MODEL, 1200, 300]);
  // Odd token counts in the envelope are recorded as zero, never as text.
  const odd = await stubbedGenerator(anthropicStub(claudeMessage(GOOD_PAYLOAD(), { usage: { input_tokens: "1200", output_tokens: -4 } })))
    .candidates(runInput(), new AbortController().signal);
  assert.deepEqual([odd.usage.inputTokens, odd.usage.outputTokens], [0, 0]);
});
test("identical snapshots produce byte-identical model requests, whatever order the scope came in", async () => {
  const stub = anthropicStub(GOOD);
  const h = await edgeFixture({ generator: stubbedGenerator(stub) });
  try {
    await generate(h);
    await generate(h);
    assert.equal(stub.calls.length, 2);
    assert.equal(stub.calls[0].raw, stub.calls[1].raw);
  } finally { await h.db.close(); }
  const a = promptOf(runInput());
  const b = promptOf(runInput({ scope: { listIds: [B, A], days: ["2027-05-02", "2027-05-01"] } }));
  assert.deepEqual(b, a);
  assert.deepEqual(a.listIds, [A, B]);
  assert.deepEqual(a.data.stops.map(s => [s.stop, s.name, s.days]), [[0, "Bath", ["2027-05-01", "2027-05-02"]], [1, "Wells", ["2027-05-02"]]]);
});

test("the trip document is bounded: names cut, at most sixty plans on the run's stops and days, local times, no stop without a day", () => {
  const plans = Array.from({ length: 70 }, (_, i) => ({ id: `7b000000-0000-4000-8000-${String(1000 + i).padStart(12, "0")}`, listId: i % 2 ? A : B,
    name: `${"P".repeat(200)}${i}`, dayDate: i < 60 ? "2027-05-02" : null, startAt: i < 30 ? `2027-05-02T${String(8 + (i % 10)).padStart(2, "0")}:00:00Z` : null,
    endAt: null, durationMinutes: 60, place: null, travelMode: null, booked: false }));
  // Plans on another day, on a stop outside the scope, and on the root are left out.
  plans.push({ ...plans[0], id: "7b000000-0000-4000-8000-000000009001", dayDate: "2027-05-03", name: "Other day" },
    { ...plans[0], id: "7b000000-0000-4000-8000-000000009002", listId: T, name: "On the trip" });
  const nodes = SNAPSHOT.nodes.map(n => n.id === A ? { ...n, name: "B".repeat(300), place: { ...n.place, name: "N".repeat(300) } } : n);
  const { data, listIds } = promptOf(runInput({ snapshot: { nodes, plans } }));
  assert.deepEqual([data.stops[0].name.length, data.stops[0].place.name.length], [100, 100]);
  assert.equal(data.plans.length, 60);
  assert.ok(data.plans.every(p => p.name.length === 80 && p.name.startsWith("P")));
  // Ordered by stop, then day (undated last), then start (untimed last).
  const order = data.plans.map(p => [p.stop, p.day ?? "~", p.start ?? "~"]);
  assert.deepEqual(order, [...order].sort((x, y) => x[0] - y[0] || (x[1] < y[1] ? -1 : x[1] > y[1] ? 1 : 0) || (x[2] < y[2] ? -1 : x[2] > y[2] ? 1 : 0)));
  // Times are the stop's local time (London is UTC+1 in May).
  assert.ok(data.plans.some(p => p.start === "09:00"));
  // Only plans on the run's stops, on a scope day or undated, go out (checked below the cap).
  const plan = (n, listId, dayDate) => ({ ...plans[0], id: `7b000000-0000-4000-8000-00000000800${n}`, listId, dayDate, startAt: null, name: `Plan ${n}` });
  const few = promptOf(runInput({ snapshot: { nodes: SNAPSHOT.nodes, plans: [plan(1, A, "2027-05-01"), plan(2, A, "2027-05-03"), plan(3, B, null),
    plan(4, T, "2027-05-01"), plan(5, B, "2027-04-30"), plan(6, B, "2027-05-02")] } }));
  assert.deepEqual(few.data.plans.map(p => [p.stop, p.name, p.day]), [[0, "Plan 1", "2027-05-01"], [1, "Plan 6", "2027-05-02"], [1, "Plan 3", null]]);
  // A scope stop with none of the scope's days gets no index; with none left, no call is made.
  const one = promptOf(runInput({ scope: { listIds: [A, B], days: ["2027-05-03"] } }));
  assert.deepEqual([one.listIds, one.data.stops.map(s => s.name)], [[B], ["Wells"]]);
  assert.deepEqual(promptOf(runInput({ scope: { listIds: ["7b000000-0000-4000-8000-00000000dead"], days: ["2027-05-01"] } })).listIds, []);
  assert.deepEqual(listIds, [A, B]);
});

test("no stop to plan: no model call and no candidates", async () => {
  const stub = anthropicStub(GOOD);
  const result = await stubbedGenerator(stub).candidates(runInput({ scope: { listIds: [A], days: ["2027-05-03"] } }), new AbortController().signal);
  assert.deepEqual(result, { candidates: [], usage: {} });
  assert.equal(stub.calls.length, 0);
});
