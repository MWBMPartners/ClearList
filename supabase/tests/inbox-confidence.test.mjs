// When Haiku's reading stands and when Sonnet reads the item too (_shared/inbox/confidence.ts and router.ts), on both lanes.
// Synthetic documents and made-up replies: this shows what the code does with a reading, not how often Haiku is right.
import { test } from "node:test";
import assert from "node:assert/strict";
import { doubtsOf } from "../functions/_shared/inbox/confidence.ts";
import { SLICE_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { laneCeilingMicroUsd, worstCaseMicroUsd } from "../functions/_shared/inbox/cost.ts";
import { cannedMessage, createModelClient, emptyReply } from "../functions/_shared/inbox/model.ts";
import { prepareSource } from "../functions/_shared/inbox/prompts.ts";
import { resumeOvernight, routeChange, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { SCHEMAS, validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { fixture, HAIKU, HAIKU_FIRST, POLICY, REPLIES, SONNET, spy } from "./inbox-replies.mjs";

const context = async (id) => ({ haystack: prepareSource(await fixture(id)).evidence, locale: "en_GB", capturedDay: "2026-12-18", url: null, flags: [] });
/** A client whose Haiku and Sonnet answer with these payloads (or canned results). */
const pair = (haiku, sonnet, over = {}) => spy(createModelClient({ simulator: (body) => {
  const a = body.model === HAIKU ? haiku : sonnet;
  return typeof a === "function" ? a(body) : cannedMessage(body, a);
}, ...over }));
const deps = (client, over = {}) => ({ adapters: {}, client, models: HAIKU_FIRST, policy: POLICY, ...over });
const asked = (client) => client.sends.map((b) => b.model);
const PHOTO = { kind: "file", text: null, url: null, title: null, file: { mime: "image/jpeg", pages: null, base64: "/9j/4AAQ" }, capturedAt: "2026-12-18T09:30:00Z", timeZone: "Europe/London", locale: "en_GB", structured: null };
const combined = (domain, draft, over = {}) => ({ ...emptyReply(SCHEMAS.combined), domain, booking_kind: "none", sensitive: "none", ...(draft ? { [domain]: draft } : {}), ...over });
const held = (name, reason) => Object.assign(new Error(reason), { name, reason });

test("a reading is doubted for what it lacks or can't back up, not for a detail left out", async () => {
  const doubts = async (id, domain, change = () => {}) => { const raw = structuredClone(REPLIES[id]); change(raw); return doubtsOf(domain, validateDraft(domain, raw, await context(id))); };
  for (const [id, domain] of [["flight", "booking"], ["hotel", "booking"], ["train", "booking"], ["event", "booking"], ["receipt", "receipt"], ["recipe", "recipe"]]) assert.deepEqual(await doubts(id, domain), [], id);
  assert.deepEqual(await doubts("hotel", "booking", (r) => { r.bookings[0].start.quote = "Check-in: Friday 19 February 2027"; }), ["unsupported:bookings[0].start.date", "unsupported:bookings[0].start.time", "missing:bookings[0].start.date"]);
  assert.deepEqual(await doubts("hotel", "booking", (r) => { r.bookings[0].start = { date: "", time: "", quote: "", place: "", time_zone: "" }; }), ["missing:bookings[0].start.date"]);
  assert.deepEqual(await doubts("hotel", "booking", (r) => { r.bookings[0].title = "Seaview Hotel"; }), ["unsupported:bookings[0].title"]);
  assert.deepEqual(await doubts("hotel", "booking", (r) => { r.bookings[0].price.quote = "EUR 999"; }), [], "a price it couldn't back up is only left out");
  assert.deepEqual(await doubts("receipt", "receipt", (r) => { r.savings = { amount: null, quote: "" }; }), ["failed:totals_mismatch"]);
  assert.deepEqual(await doubts("receipt", "receipt", (r) => { r.total = { amount: null, quote: "" }; }), ["missing:total_minor"]);
  assert.deepEqual(await doubts("recipe", "recipe", (r) => { r.ingredients[0] = "2 tbsp butter"; }), ["dropped:ingredients"]);
  assert.deepEqual(await doubts("recipe", "recipe", (r) => { r.ingredients = []; }), ["missing:ingredients"]);
  assert.deepEqual(await doubts("receipt", "receipt", (r) => { r.owner_id = "x"; }), ["failed:unexpected_field", "missing:draft"]);
});

test("a photo Haiku reads well is read once; one it can't place goes to Sonnet, inside the same ceiling", async () => {
  const sure = pair(combined("recipe", REPLIES.recipe), null);
  assert.equal((await routeImport(PHOTO, deps(sure))).extraction.model, HAIKU);
  assert.deepEqual(asked(sure), [HAIKU]);

  const unsure = pair(combined("unknown", null), combined("booking", REPLIES.hotel, { booking_kind: "hotel" }));
  const r = await routeImport(PHOTO, deps(unsure));
  assert.deepEqual([r.status, r.domain, r.bookingKind, r.extraction.model, r.charge], ["extracted", "booking", "hotel", SONNET, true]);
  assert.deepEqual(r.calls.map((c) => [c.role, c.model]), [["extract", HAIKU], ["escalate", SONNET]]);
  assert.equal(r.mustReview, true, "a photo is always for a person to check");

  // A big photo: with all that Haiku could have cost already spent, Sonnet still fits, with a little less room to answer.
  const big = pair(combined("unknown", null), combined("recipe", REPLIES.recipe));
  big.countTokens = async () => 7_688;
  const spent = worstCaseMicroUsd({ model: HAIKU, mode: "standard", inputTokens: 7_688, maxTokens: 1500, fallback: false });
  assert.equal((await routeImport(PHOTO, deps(big, { spentMicroUsd: spent }))).extraction.model, SONNET);
  const last = big.sends.at(-1);
  assert.ok(last.max_tokens >= 1200 && last.max_tokens < 1500, String(last.max_tokens));
  assert.ok(spent + worstCaseMicroUsd({ model: SONNET, mode: "standard", inputTokens: 7_688, maxTokens: last.max_tokens, fallback: false }) <= laneCeilingMicroUsd(POLICY, "instant"));
});

test("a sensitive item stops at the first model that says so", async () => {
  const client = pair(combined("unknown", null, { sensitive: "identity" }), combined("recipe", REPLIES.recipe));
  const r = await routeImport(PHOTO, deps(client));
  assert.deepEqual([r.status, r.reason, r.sensitive], ["review", "sensitive", "identity"]);
  assert.deepEqual(asked(client), [HAIKU]);
  const later = pair(combined("unknown", null), combined("recipe", REPLIES.recipe, { sensitive: "health" }));
  assert.deepEqual([(await routeImport(PHOTO, deps(later))).sensitive, asked(later)], ["health", [HAIKU, SONNET]]);
});

test("a refusal by Haiku, which has no fallback of its own, is asked of Sonnet; both refusing leaves it to the person", async () => {
  const refuse = (body) => cannedMessage(body, "", { stop_reason: "refusal", content: [] });
  const one = pair(refuse, combined("recipe", REPLIES.recipe));
  assert.equal((await routeImport(PHOTO, deps(one))).status, "extracted");
  const both = pair(refuse, refuse);
  const r = await routeImport(PHOTO, deps(both));
  assert.deepEqual([r.status, r.reason, r.charge, asked(both)], ["review", "model_refused", false, [HAIKU, SONNET]]);
});

test("a worse or failed second reading never replaces the first", async () => {
  const input = await fixture("hotel");
  const shaky = structuredClone(REPLIES.hotel);
  shaky.bookings[0].title = "Seaview Hotel";
  for (const [name, second] of [["down", (body) => ({ ...cannedMessage(body, {}), result: { ok: false, error: "unavailable", retryable: true, retryAfterS: null } })], ["empty", { bookings: [] }]]) {
    const client = pair(shaky, second);
    if (name === "down") { const send = client.send; client.send = (b) => b.model === SONNET ? (client.sends.push(b), Promise.resolve({ ok: false, error: "unavailable", retryable: true, retryAfterS: null })) : send(b); }
    const r = await routeImport(input, deps(client));
    assert.deepEqual([r.status, r.extraction.model, r.extraction.draft.bookings[0].reference, r.mustReview], ["extracted", HAIKU, "58213907", true], name);
    assert.deepEqual(asked(client), [HAIKU, SONNET], name);
  }
});

test("no money for a second reading: the first stands. No time: the job is tried again. No consent: nothing more is sent", async () => {
  const input = await fixture("hotel");
  const shaky = structuredClone(REPLIES.hotel);
  shaky.bookings[0].title = "Seaview Hotel";
  const run = (error) => {
    const client = pair(shaky, REPLIES.hotel), send = client.send;
    client.send = (b) => b.model === SONNET ? Promise.reject(error) : send(b);
    return routeImport(input, deps(client));
  };
  for (const e of [held("OverCeiling", undefined), held("AiHeld", "global_daily_cap"), held("AiHeld", "breaker_open")]) {
    const r = await run(e);
    assert.deepEqual([r.status, r.extraction.model, r.mustReview], ["extracted", HAIKU, true]);
  }
  for (const e of [held("AiHeld", "deadline"), held("ConsentHeld", undefined), held("Unrunnable", undefined), new Error("other")]) await assert.rejects(run(e), (x) => x === e);
});

test("overnight: the second reading is the next batch request, and says what stands without it", async () => {
  const client = pair(combined("unknown", null), combined("booking", REPLIES.hotel, { booking_kind: "hotel" })), d = deps(client);
  const first = await routeOvernight(PHOTO, d);
  assert.deepEqual([first.kind, first.body.model, first.otherwise], ["batch", HAIKU, undefined]);
  const second = await resumeOvernight(PHOTO, first.state, await client.send(first.body), d);
  assert.deepEqual([second.kind, second.body.model, second.state.role, second.state.previous], ["batch", SONNET, "escalate", null]);
  assert.deepEqual([second.otherwise.status, second.otherwise.reason, second.otherwise.charge], ["review", "unknown_domain", false]);
  const last = await resumeOvernight(PHOTO, second.state, await client.send(second.body), d);
  assert.deepEqual([last.result.status, last.result.domain, last.result.extraction.model], ["extracted", "booking", SONNET]);
  assert.ok(second.state.spentMicroUsd + last.result.costMicroUsd <= laneCeilingMicroUsd(POLICY, "overnight"));

  const input = await fixture("hotel"), shaky = structuredClone(REPLIES.hotel);
  shaky.bookings[0].title = "Seaview Hotel";
  const text = pair(shaky, REPLIES.hotel), t = deps(text);
  const one = await routeOvernight(input, t);
  const two = await resumeOvernight(input, one.state, await text.send(one.body), t);
  assert.deepEqual([two.otherwise.status, two.otherwise.extraction.model], ["extracted", HAIKU]);
  assert.deepEqual((await resumeOvernight(input, two.state, { ok: false, error: "expired", retryable: true, retryAfterS: null }, t)).result.extraction.model, HAIKU, "a lost second reading leaves the first");
});

test("a change notice Haiku can't confirm, though the rules saw one, is read by Sonnet", async () => {
  const text = "Harbourview Hotel Porto\nBooking number 58213907\nYour booking has been cancelled.";
  const input = { ...PHOTO, kind: "text", text, file: null };
  const none = emptyReply(SCHEMAS.change), notice = { ...structuredClone(none), kind: "cancellation", references: ["58213907"], statement: "Your booking has been cancelled.", cancellation: { scope: "all", numbers: [] } };
  const client = pair({ ...none, kind: "none" }, notice);
  const r = await routeChange(input, deps(client, { adapters: SLICE_ADAPTERS }));
  assert.deepEqual([r.status, r.change.draft.kind, r.model, asked(client)], ["read", "cancellation", SONNET, [HAIKU, SONNET]]);
  const sure = pair(notice, null);
  assert.deepEqual([(await routeChange(input, deps(sure))).model, asked(sure)], [HAIKU, [HAIKU]]);
});
