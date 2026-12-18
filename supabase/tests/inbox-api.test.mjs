// inbox-api (batch S1-07; docs/universal-inbox/CONTRACT.md §12, PLAN.md §4): a signed URL for a retained original,
// owner only and short-lived, and a manual kick. The real handler on PGlite and the Storage stand-in.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { KICK_INTERVAL_MS } from "../functions/inbox-api/handler.ts";
import { SIGNED_URL_SECONDS } from "../functions/_shared/inbox/storage.ts";
import { BUCKET, envelope, fileOf, ingestFixture, other, owner, PDF, textItem } from "./inbox-ingest-harness.mjs";

async function withWorld(fn) {
  const f = await ingestFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
/** Olive captures a PDF through inbox-ingest; its import id, attachment and object path. */
async function capture(f, uid = owner) {
  const pdf = PDF();
  const env = envelope([fileOf(pdf)]);
  const r = await f.post(uid, env, { "file-0": pdf });
  assert.equal(r.res.status, 202, r.text);
  const importID = r.json.imports[0].import_id;
  const [att] = await f.service("SELECT id, object_path FROM inbox_attachments WHERE import_id = $1", [importID]);
  return { importID, attachment: att.id, path: att.object_path, pdf };
}
const isError = (r, status, code) => {
  assert.equal(r.res.status, status, r.text);
  assert.deepEqual(Object.keys(r.json).sort(), ["error", "message", "retryable"]);
  assert.equal(r.json.error, code);
};

test("the owner gets a signed URL for their original, valid for 60 seconds (a few minutes at most), for exactly that object", () => withWorld(async f => {
  const c = await capture(f);
  f.client.storage.calls.length = 0;
  const r = await f.apiCall(owner, { op: "original", import_id: c.importID });
  assert.equal(r.res.status, 200, r.text);
  assert.deepEqual(Object.keys(r.json).sort(), ["byte_size", "expires_in", "mime", "url", "v"]);
  assert.equal(r.json.v, 1);
  assert.equal(r.json.expires_in, SIGNED_URL_SECONDS);
  assert.ok(r.json.expires_in > 0 && r.json.expires_in <= 300);
  assert.equal(r.json.mime, "application/pdf");
  assert.equal(r.json.byte_size, c.pdf.byteLength);
  assert.deepEqual(f.client.storage.calls, [["createSignedUrl", BUCKET, c.path, SIGNED_URL_SECONDS]]);
  assert.ok(r.json.url.includes(c.path) && r.json.url.includes(`expiresIn=${SIGNED_URL_SECONDS}`));
  assert.equal(r.res.headers.get("Cache-Control"), "no-store");
}));

test("it is owner only: another account, a capture key and no credential get nothing, and another account's import looks like no import", () => withWorld(async f => {
  const c = await capture(f);
  const body = { op: "original", import_id: c.importID };
  f.client.storage.calls.length = 0;
  // Xavi names Olive's import: 404, the same as an import that doesn't exist, and nothing is signed.
  const theirs = await f.apiCall(other, body);
  isError(theirs, 404, "not_found");
  const missing = await f.apiCall(other, { op: "original", import_id: randomUUID() });
  isError(missing, 404, "not_found");
  assert.equal(theirs.json.message, missing.json.message);
  const signed = f.client.storage.calls.filter(x => x[0] === "createSignedUrl");
  assert.ok(signed.every(x => x[2].startsWith(`${other}/`)), "only ever the caller's own prefix");
  // No credential, a bad JWT, and the capture key of the owner herself: 401.
  isError(await f.apiCall(null, body), 401, "unauthenticated");
  isError(await f.apiCall({ headers: { Authorization: `Bearer jwt-${randomUUID()}` } }, body), 401, "unauthenticated");
  const key = await f.keyFor(owner);
  isError(await f.apiCall({ key: key.token }, body), 401, "unauthenticated");
  isError(await f.apiCall({ headers: { "X-ClearList-Capture": key.token } }, body), 401, "unauthenticated");
  // Olive still can.
  assert.equal((await f.apiCall(owner, body)).res.status, 200);
}));

test("no original, a deleted original, a missing object and bad requests are refused with the contract's body", () => withWorld(async f => {
  const c = await capture(f);
  const text = await f.post(owner, envelope([textItem("no file here")]));
  isError(await f.apiCall(owner, { op: "original", import_id: text.json.imports[0].import_id }), 404, "not_found");
  // Retention removed the object: the row may linger, the signed URL doesn't exist.
  await f.db.query("DELETE FROM storage.objects WHERE name = $1", [c.path]);
  isError(await f.apiCall(owner, { op: "original", import_id: c.importID }), 404, "not_found");
  const c2 = await capture(f);
  await f.service("UPDATE inbox_attachments SET deleted_at = now() WHERE import_id = $1", [c2.importID]);
  isError(await f.apiCall(owner, { op: "original", import_id: c2.importID }), 404, "not_found");

  for (const body of [{ op: "original" }, { op: "original", import_id: "nope" }, { op: "original", import_id: c.importID, attachment_id: c.attachment },
    { op: "nope" }, {}, [], "null", "{bad", { op: "kick", extra: 1 }]) {
    const r = await f.apiCall(owner, body);
    isError(r, 400, "invalid_envelope");
  }
  isError(await f.apiCall(owner, { op: "original", import_id: c.importID, pad: "x".repeat(2000) }), 413, "too_large");
  const get = await f.apiCall(owner, null, { method: "GET" });
  assert.equal(get.res.status, 405);
  // A storage outage is a retryable 503 with Retry-After.
  const c3 = await capture(f);
  f.client.storage.fail("createSignedUrl", 1);
  const down = await f.apiCall(owner, { op: "original", import_id: c3.importID });
  isError(down, 503, "unavailable");
  assert.ok(Number(down.res.headers.get("Retry-After")) >= 1);
}));

test("a manual kick needs a user, schedules one background kick, and is throttled per user", () => withWorld(async f => {
  const r = await f.apiCall(owner, { op: "kick" });
  assert.equal(r.res.status, 202, r.text);
  assert.deepEqual(r.json, { v: 1, kicked: true });
  assert.equal(f.kicks.count, 1);
  const again = await f.apiCall(owner, { op: "kick" });
  isError(again, 429, "rate_limited");
  assert.ok(Number(again.res.headers.get("Retry-After")) >= 1 && Number(again.res.headers.get("Retry-After")) <= KICK_INTERVAL_MS / 1000);
  assert.equal(f.kicks.count, 1);
  // Another user isn't throttled by it.
  assert.equal((await f.apiCall(other, { op: "kick" })).res.status, 202);
  assert.equal(f.kicks.count, 2);
  // Unauthenticated callers can't kick.
  isError(await f.apiCall(null, { op: "kick" }), 401, "unauthenticated");
  const key = await f.keyFor(owner);
  isError(await f.apiCall({ key: key.token }, { op: "kick" }), 401, "unauthenticated");
  assert.equal(f.kicks.count, 2);
}));

test("inbox-api logs a status and nothing else: no URL, id, path or token", () => withWorld(async f => {
  const c = await capture(f);
  f.logs.length = 0;
  const ok = await f.apiCall(owner, { op: "original", import_id: c.importID });
  await f.apiCall(other, { op: "original", import_id: c.importID });
  await f.apiCall(owner, { op: "kick" });
  f.client.storage.fail("createSignedUrl", 1);
  await f.apiCall(owner, { op: "original", import_id: c.importID });
  const all = f.logs.join("\n");
  assert.ok(f.logs.length >= 3);
  for (const secret of [ok.json.url, c.importID, c.attachment, c.path, owner, other, `jwt-${owner}`, "token=signed"]) assert.ok(!all.includes(secret), secret.slice(0, 12));
  for (const line of f.logs) assert.equal(JSON.parse(line).fn, "inbox-api");
}));
