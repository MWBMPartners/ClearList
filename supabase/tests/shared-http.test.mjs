import assert from "node:assert/strict";
import test from "node:test";
import { readJson, readObject, refusal, requestLanguage, reservation } from "../functions/_shared/http.ts";

const post = (body, headers = {}) => new Request("https://edge.test/x", { method: "POST", body, headers });
/** `{"p":"aaa…"}` of exactly [bytes] bytes. */
const sized = bytes => `{"p":"${"a".repeat(bytes - 8)}"}`;
const body = async res => ({ status: res.status, json: await res.json() });

// The caps the functions pass today: fx 256, weather 2 KiB, places and link-preview 4 KiB, delete-account 32 KiB.
for (const cap of [256, 2048, 4096, 32768]) {
  test(`a ${cap}-byte cap takes a body of exactly ${cap} bytes and refuses one more`, async () => {
    assert.equal(sized(cap).length, cap);
    assert.equal((await readObject(post(sized(cap)), cap)).p.length, cap - 8);
    const over = await readObject(post(sized(cap + 1)), cap);
    assert.deepEqual(await body(over), { status: 413, json: { error: "Request body too large", code: "body_too_large" } });
  });
}

test("the cap counts bytes, not characters, and across chunks", async () => {
  const wide = `{"p":"${"é".repeat(124)}"}`; // 8 + 248 bytes
  assert.equal(new TextEncoder().encode(wide).length, 256);
  assert.ok(!(await readObject(post(wide), 256) instanceof Response));
  assert.equal((await readObject(post(wide + " "), 256)).status, 413);
  const chunks = new ReadableStream({ start(c) { c.enqueue(new TextEncoder().encode(sized(200))); c.enqueue(new TextEncoder().encode(" ".repeat(57))); c.close(); } });
  const res = await readObject(new Request("https://edge.test/x", { method: "POST", body: chunks, duplex: "half" }), 256);
  assert.equal(res.status, 413);
});

test("malformed JSON, an empty body and no body are 400 invalid_body", async () => {
  for (const req of [post("{nope"), post(""), new Request("https://edge.test/x", { method: "POST" })]) {
    assert.deepEqual(await body(await readObject(req, 256)), { status: 400, json: { error: "Invalid JSON body", code: "invalid_body" } });
  }
  await assert.rejects(readJson(post(""), 256), { message: "Invalid JSON body", tooLarge: false });
});

test("the content type is not checked: JSON under any type reads", async () => {
  for (const type of ["text/plain", "application/x-www-form-urlencoded", "application/json"]) {
    assert.deepEqual(await readObject(post('{"a":1}', { "Content-Type": type }), 256), { a: 1 });
  }
});

test("a body that is not an object gets the caller's text; a read that fails any other way gets its own", async () => {
  for (const text of ["[1]", "null", '"s"', "7"]) {
    assert.deepEqual(await body(await readObject(post(text), 256)), { status: 400, json: { error: "Expected a JSON object", code: "invalid_body" } });
    assert.deepEqual(await body(await readObject(post(text), 256, "x", "Expected { url }")), { status: 400, json: { error: "Expected { url }", code: "invalid_body" } });
  }
  const broken = new ReadableStream({ pull(c) { c.error(new Error("socket reset")); } });
  const req = new Request("https://edge.test/x", { method: "POST", body: broken, duplex: "half" });
  assert.deepEqual(await body(await readObject(req, 256)), { status: 400, json: { error: "Could not read request", code: "invalid_body" } });
  const req2 = new Request("https://edge.test/x", { method: "POST", body: new ReadableStream({ pull(c) { c.error(new Error("x")); } }), duplex: "half" });
  assert.equal((await body(await readObject(req2, 256, "Could not read link preview request"))).json.error, "Could not read link preview request");
});

test("requestLanguage keeps a BCP 47 tag and defaults to en-GB", () => {
  for (const ok of ["en", "fr-CA", "zh-Hant-TW", "es-419"]) assert.equal(requestLanguage(ok), ok);
  for (const bad of ["", "e", "english", "en_GB", "en-", "en-GB-a-b-c-d-e", 7, null, undefined, {}]) assert.equal(requestLanguage(bad), "en-GB");
});

test("reservation: allowed, each denial, and every malformed shape", () => {
  assert.deepEqual(reservation({ allowed: true }), { allowed: true, reason: null, retry_after: null });
  assert.deepEqual(reservation({ allowed: true, reason: "rate_limited", retry_after: 5 }), { allowed: true, reason: null, retry_after: null });
  assert.deepEqual(reservation({ allowed: false, reason: "rate_limited", retry_after: 30 }), { allowed: false, reason: "rate_limited", retry_after: 30 });
  assert.deepEqual(reservation({ allowed: false, reason: "account_unavailable" }), { allowed: false, reason: "account_unavailable", retry_after: null });
  assert.deepEqual(reservation({ allowed: false, reason: "account_unavailable", retry_after: 9 }), { allowed: false, reason: "account_unavailable", retry_after: 9 });
  assert.deepEqual(reservation({ allowed: false, reason: "account_unavailable", retry_after: -1 }), { allowed: false, reason: "account_unavailable", retry_after: null });
  assert.deepEqual(reservation({ allowed: false, reason: "budget_exhausted", retry_after: 60 }), { allowed: false, reason: "budget_exhausted", retry_after: 60 });
  for (const bad of [null, undefined, "x", 7, [], {}, { allowed: "true" }, { allowed: false }, { allowed: false, reason: "other", retry_after: 1 },
    { allowed: false, reason: "rate_limited" }, { allowed: false, reason: "rate_limited", retry_after: 0 },
    { allowed: false, reason: "rate_limited", retry_after: 1.5 }, { allowed: false, reason: "rate_limited", retry_after: "3" },
    { allowed: false, reason: "rate_limited", retry_after: 2 ** 60 }, { allowed: false, reason: "budget_exhausted" }]) {
    assert.throws(() => reservation(bad), /Invalid reservation/, JSON.stringify(bad));
  }
});

test("reservation without the budget reason (link-preview) refuses budget_exhausted", () => {
  assert.throws(() => reservation({ allowed: false, reason: "budget_exhausted", retry_after: 60 }, false), /Invalid reservation/);
  assert.deepEqual(reservation({ allowed: false, reason: "rate_limited", retry_after: 4 }, false), { allowed: false, reason: "rate_limited", retry_after: 4 });
});

test("refusal: 403 for an unavailable account, else 429 with its text, retryAfter and Retry-After", async () => {
  const forbidden = refusal({ allowed: false, reason: "account_unavailable", retry_after: 9 }, "Too many.");
  assert.deepEqual(await body(forbidden), { status: 403, json: { error: "Account unavailable", code: "account_unavailable" } });
  assert.equal(forbidden.headers.get("Retry-After"), null);
  const limited = refusal({ allowed: false, reason: "rate_limited", retry_after: 42 }, "Too many link previews. Please try again later.");
  assert.deepEqual(await body(limited), { status: 429, json: { error: "Too many link previews. Please try again later.", code: "rate_limited", retryAfter: 42 } });
  assert.equal(limited.headers.get("Retry-After"), "42");
  const open = refusal({ allowed: false, reason: "rate_limited", retry_after: null }, "Too many.");
  assert.deepEqual(await body(open), { status: 429, json: { error: "Too many.", code: "rate_limited", retryAfter: null } });
  assert.equal(open.headers.get("Retry-After"), null);
});
