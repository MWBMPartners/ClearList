import assert from "node:assert/strict";
import test from "node:test";
import { affordable, ASSUMPTIONS, budget, drawCalls, HAIKU, months, render, simulate, SONNET, STRATEGIES, TASK_COUNTS } from "../eval/economics.mjs";
import { rng } from "../eval/lib/util.mjs";

// The cost calculation: the same tables every time, sums that can be checked by hand, and no call left out.

const [sonnet, , twenty, , haiku] = STRATEGIES;
const mean = (v) => v.reduce((a, b) => a + b, 0) / v.length;
/** Inbox items only, with nothing made again and everyone alike. */
const plain = { ...ASSUMPTIONS, askShare: 0, retry: 0, personal: [1, 1, 1] };

test("the same seed gives the same tables", () => {
  assert.equal(render(simulate({ people: 20 })), render(simulate({ people: 20 })));
});

test("what is left of the price is worked out after VAT and the store", () => {
  const b = budget(0.15, { ...ASSUMPTIONS, price: 120, vat: 0.2, otherCosts: 5, aiShare: 0.5 });
  assert.equal(b.net, 85);
  assert.equal(b.ai, 40);
  assert.equal(budget(0.3, { ...ASSUMPTIONS, price: 1 }).ai, 0, "never below nothing");
});

test("a second reading adds to the first one's cost", () => {
  const r = rng("escalated");
  const calls = drawCalls(r, { inbox: HAIKU, escalate: 1 }, 1, plain);
  assert.deepEqual(calls.map((c) => c.model), [HAIKU, SONNET]);
  assert.equal(calls[0].usage.inputTokens, calls[1].usage.inputTokens);
  assert.equal(calls[0].mode, calls[1].mode);
});

test("a call made again is billed again, and no answer passes its budget", () => {
  const r = rng("retried");
  for (let i = 0; i < 200; i++) {
    const calls = drawCalls(r, haiku, 1, { ...ASSUMPTIONS, retry: 1 });
    assert.equal(calls.length, 2);
    for (const c of calls) assert.ok(c.usage.outputTokens <= c.maxTokens);
  }
});

test("Ask uses the strategy's reader, and Sonnet as well only when a second reading is due", () => {
  const r = rng("ask"), ask = { ...ASSUMPTIONS, askShare: 1, retry: 0 };
  for (let i = 0; i < 200; i++) {
    assert.deepEqual(drawCalls(r, sonnet, 1, ask).map((c) => c.model), [SONNET]);
    assert.deepEqual(drawCalls(r, haiku, 1, ask).map((c) => c.model), [HAIKU]);
    assert.deepEqual(drawCalls(r, { inbox: HAIKU, escalate: 1 }, 1, ask).map((c) => c.model), [HAIKU, SONNET]);
  }
});

test("Sonnet costs twenty times Haiku for the same reading, and an overnight reading half", () => {
  const only = (strategy, over) => mean(months(100, strategy, { people: 200, a: { ...plain, ...over } }));
  const ratio = only(sonnet, {}) / only(haiku, {});
  assert.ok(ratio > 19 && ratio < 21, String(ratio));
  const half = only(haiku, { instantShare: 0 }) / only(haiku, { instantShare: 1 });
  assert.ok(half > 0.47 && half < 0.53, String(half));
});

test("described first: one call an item, and one more only when a reader is named", () => {
  const r = rng("general"), all = STRATEGIES.at(-1);
  for (let i = 0; i < 200; i++) {
    const calls = drawCalls(r, all, 1, plain);
    assert.deepEqual(calls.map((c) => c.model), [HAIKU, HAIKU]);
    assert.ok(calls.every((c) => c.usage.outputTokens <= c.maxTokens));
    assert.equal(drawCalls(r, { ...all, general: 0 }, 1, plain).length, 1);
  }
  const { rows } = simulate({ people: 60 }), at = rows.slice(-3).map((x) => x.months.at(-1).mean);
  assert.ok(at[0] < at[1] && at[1] < at[2]);
});

test("costs grow with use and with how often Sonnet checks", () => {
  const { rows } = simulate({ people: 60 });
  for (const { months: m } of rows) for (let i = 1; i < TASK_COUNTS.length; i++) assert.ok(m[i].mean > m[i - 1].mean);
  const at = (name) => rows.find((r) => r.name.includes(name)).months.at(-1).mean;
  assert.ok(at("Haiku reads") < at("10%") && at("10%") < at("20%") && at("20%") < at("50%") && at("50%") < at("Sonnet reads"));
});

test("the affordable number really is affordable", () => {
  const limit = 30, options = { people: 200 };
  const n = affordable(limit, twenty, options);
  const over = months(n, twenty, { ...options, seed: 9 }).filter((p) => p > limit).length;
  assert.ok(over / 200 < 0.15, `${over} of 200 people passed the limit at ${n} uses`);
});
