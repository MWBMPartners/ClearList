import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import {
  ACTION_KINDS, INBOX_ERROR_CODES, INBOX_ERROR_STATUS, INBOX_LIMITS, PUBLIC_CHANNELS, TRUSTED_ONLY_CHANNELS,
  checkFileBytes, checkRequestSize, parseEnvelopeJson, sniffMime, validateActionPayload, validateEnvelope,
} from "../functions/_shared/inbox/contract.ts";

const vectors = JSON.parse(await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"));
/** The two kinds only newer apps know (V2 UNI). Not in the file above: released apps' tests run every action in it. */
const itemActions = JSON.parse(await readFile(new URL("./inbox-item-action-vectors.json", import.meta.url), "utf8"));
const iosCopy = await readFile(new URL("../../ios/ClearlistTests/InboxContractVectors.json", import.meta.url), "utf8");
const fromHex = (h) => Uint8Array.from(Buffer.from(h, "hex"));
const U = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const envelope = (over = {}) => ({
  v: 1, capture_id: U(1), channel: "ios_share", device_id: U(2), captured_at: "2026-12-18T09:30:00Z",
  time_zone: "Europe/London", locale: "en_GB", items: [{ item_id: U(10), kind: "text", text: "Hello" }], ...over,
});

test("the iOS copy of the vectors is identical", async () => {
  const mine = await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8");
  assert.equal(iosCopy, mine);
});

test("every error code has a status and the plan's table", () => {
  assert.deepEqual(Object.keys(INBOX_ERROR_STATUS).sort(), [...INBOX_ERROR_CODES].sort());
  assert.equal(INBOX_ERROR_STATUS.invalid_envelope, 400);
  assert.equal(INBOX_ERROR_STATUS.too_large, 413);
  assert.equal(INBOX_ERROR_STATUS.unsupported_type, 415);
  assert.equal(INBOX_ERROR_STATUS.idempotency_conflict, 409);
});

for (const v of vectors.envelopes.valid) {
  test(`valid envelope: ${v.name}`, () => {
    const r = validateEnvelope(structuredClone(v.envelope), v.route);
    assert.equal(r.ok, true, JSON.stringify(r));
  });
}

for (const v of vectors.envelopes.invalid) {
  test(`invalid envelope: ${v.name}`, () => {
    const r = validateEnvelope(structuredClone(v.envelope), v.route);
    assert.equal(r.ok, false);
    assert.equal(r.status, v.status);
    assert.equal(r.body.error, v.error);
    assert.equal(r.body.retryable, ["channel_disabled", "not_enabled", "unauthenticated", "rate_limited", "unavailable"].includes(v.error));
    assert.equal(typeof r.body.message, "string");
  });
}

for (const v of vectors.sniff) {
  test(`sniff: ${v.name}`, () => assert.equal(sniffMime(fromHex(v.hex)), v.sniffed));
}

for (const v of vectors.check) {
  test(`declared type check: ${v.name}`, () => {
    const r = checkFileBytes(v.declared, fromHex(v.hex));
    if (v.error === null) assert.equal(r.ok, true);
    else { assert.equal(r.ok, false); assert.equal(r.body.error, v.error); assert.equal(r.status, 415); }
  });
}

for (const v of [...vectors.actions.valid, ...itemActions.valid]) {
  test(`valid action: ${v.name}`, () => {
    const r = validateActionPayload(v.kind, structuredClone(v.payload));
    assert.equal(r.ok, true, JSON.stringify(r));
  });
}
for (const v of [...vectors.actions.invalid, ...itemActions.invalid]) {
  test(`invalid action: ${v.name}`, () => {
    const r = validateActionPayload(v.kind, structuredClone(v.payload));
    assert.equal(r.ok, false);
    assert.equal(r.body.error, "invalid_envelope");
  });
}

test("the vectors cover every action kind", () => {
  for (const kind of ACTION_KINDS) assert.ok([...vectors.actions.valid, ...itemActions.valid].some((v) => v.kind === kind), kind);
});

test("a client-supplied owner field is rejected at every depth and spelling, on both routes", () => {
  for (const key of ["owner", "owner_id", "ownerId", "user_id", "userId", "uid", "account_id", "created_by", "sub"]) {
    for (const route of ["public", "trusted"]) {
      const top = validateEnvelope(envelope({ [key]: U(9) }), route);
      assert.equal(top.ok, false, `${key} top ${route}`);
      assert.equal(top.status, 400);
      assert.equal(top.body.error, "invalid_envelope");
      const deep = validateEnvelope(envelope({ items: [{ item_id: U(10), kind: "text", text: "x", [key]: U(9) }] }), route);
      assert.equal(deep.ok, false, `${key} item ${route}`);
      assert.equal(deep.status, 400);
    }
  }
});

test("channel email is refused on the public route but accepted as a trusted-service channel", () => {
  const pub = validateEnvelope(envelope({ channel: "email" }), "public");
  assert.equal(pub.ok, false);
  assert.equal(pub.status, 403);
  assert.equal(pub.body.error, "channel_disabled");
  const trusted = validateEnvelope(envelope({ channel: "email" }), "trusted");
  assert.equal(trusted.ok, true);
  assert.equal(validateEnvelope(envelope({ channel: "test_synthetic" }), "trusted").ok, true);
  assert.equal(validateEnvelope(envelope({ channel: "test_synthetic" })).ok, false, "the default route is public");
  assert.deepEqual([...TRUSTED_ONLY_CHANNELS].sort(), ["email", "test_synthetic"]);
  for (const c of PUBLIC_CHANNELS) assert.equal(validateEnvelope(envelope({ channel: c }), "public").ok, true, c);
});

test("big limits, generated", () => {
  const text = (n, ch = "a") => envelope({ items: [{ item_id: U(10), kind: "text", text: ch.repeat(n) }] });
  assert.equal(validateEnvelope(text(INBOX_LIMITS.maxTextChars)).ok, true);
  const over = validateEnvelope(text(INBOX_LIMITS.maxTextChars + 1));
  assert.equal(over.status, 413);
  // Characters, not UTF-16 units: 100,000 emoji are within the limit.
  assert.equal(validateEnvelope(text(INBOX_LIMITS.maxTextChars, "😀")).ok, true);

  const url = (n) => envelope({ items: [{ item_id: U(10), kind: "url", url: "https://example.com/" + "a".repeat(n - 20) }] });
  assert.equal(validateEnvelope(url(2048)).ok, true);
  assert.equal(validateEnvelope(url(2049)).body.error, "invalid_envelope");

  const file = (text) => envelope({ items: [{ item_id: U(10), kind: "file", part: "file-0", name: "a.pdf", declared_mime: "application/pdf", byte_size: 10, sha256: "a".repeat(64), text }] });
  assert.equal(validateEnvelope(file("a".repeat(50_000))).ok, true);
  assert.equal(validateEnvelope(file("a".repeat(50_001))).status, 413);
});

test("envelope JSON: 64 KiB cap, object only, valid JSON", () => {
  assert.equal(parseEnvelopeJson('{"v":1}').ok, true);
  assert.equal(parseEnvelopeJson("{nope").body.error, "invalid_envelope");
  assert.equal(parseEnvelopeJson("[1]").body.error, "invalid_envelope");
  assert.equal(parseEnvelopeJson("null").body.error, "invalid_envelope");
  const big = JSON.stringify({ pad: "a".repeat(INBOX_LIMITS.maxEnvelopeBytes) });
  const r = parseEnvelopeJson(big);
  assert.equal(r.status, 413);
  assert.equal(r.body.error, "too_large");
});

test("request size cap is 30 MB", () => {
  assert.equal(checkRequestSize(30_000_000).ok, true);
  assert.equal(checkRequestSize(30_000_001).status, 413);
  assert.equal(checkRequestSize(Number.NaN).status, 400);
  assert.equal(checkRequestSize(-1).status, 400);
});

test("non-object envelopes are rejected", () => {
  for (const raw of [null, undefined, 1, "x", [], true]) assert.equal(validateEnvelope(raw).body.error, "invalid_envelope");
});

test("a file byte sample shorter than the signature is unknown, never a throw", () => {
  for (const h of ["", "ff", "89504e47", "0000"]) assert.equal(sniffMime(fromHex(h)), null);
});
