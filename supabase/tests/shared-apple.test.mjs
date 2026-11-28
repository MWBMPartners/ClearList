import assert from "node:assert/strict";
import test from "node:test";
import { abandon, AppleError, BREAKER_DEFAULT } from "../functions/_shared/apple.ts";
import { isObject } from "../functions/_shared/json.ts";
import { tokenCache } from "../functions/_shared/jwt.ts";

test("AppleError carries its kind and retryAfter, defaulting to the breaker's", () => {
  const e = new AppleError("quota", 77);
  assert.deepEqual([e instanceof Error, e.kind, e.retryAfter], [true, "quota", 77]);
  assert.equal(new AppleError("refused").retryAfter, BREAKER_DEFAULT);
  assert.equal(new AppleError("failed").kind, "failed");
});

test("abandon cancels the body, logs once if asked, then throws the error it was given", async () => {
  const logs = [];
  const original = console.error;
  console.error = (...a) => logs.push(a);
  try {
    let cancelled = 0;
    const body = new ReadableStream({ cancel() { cancelled++; } });
    const err = new AppleError("refused");
    await assert.rejects(abandon(new Response(body), err, "Apple Maps refused the key"), e => e === err);
    assert.deepEqual([cancelled, logs], [1, [["Apple Maps refused the key"]]]);
    await assert.rejects(abandon(new Response(null), new AppleError("failed")), { kind: "failed" });
    assert.equal(logs.length, 1);
  } finally { console.error = original; }
});

test("isObject is true for objects only: not null, arrays or primitives", () => {
  assert.deepEqual([{}, { a: 1 }].map(isObject), [true, true]);
  assert.deepEqual([null, undefined, [], [1], "s", 1, true].map(isObject), Array(7).fill(false));
});

test("tokenCache reuses a token for under 50 minutes per key, then re-signs; drop and reset forget it", async () => {
  const c = tokenCache();
  let n = 0;
  const mint = async () => `jwt${++n}`;
  assert.equal(await c.token("k", 1000, mint), "jwt1");
  assert.equal(await c.token("k", 1000 + 50 * 60 - 1, mint), "jwt1");
  assert.equal(await c.token("k", 1000 + 50 * 60, mint), "jwt2");
  assert.equal(await c.token("other", 1000 + 50 * 60, mint), "jwt3");
  c.drop("jwt2"); // not the cached one: kept
  assert.equal(await c.token("other", 1000 + 50 * 60, mint), "jwt3");
  c.drop("jwt3");
  assert.equal(await c.token("other", 1000 + 50 * 60, mint), "jwt4");
  c.reset();
  assert.equal(await c.token("other", 1000 + 50 * 60, mint), "jwt5");
  await assert.rejects(c.token("bad", 0, async () => { throw new Error("no key"); }), /no key/);
  assert.equal(await c.token("other", 1000 + 50 * 60, mint), "jwt5"); // a failed mint cached nothing
});
