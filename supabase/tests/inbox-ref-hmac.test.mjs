// P1-L14 (docs/universal-inbox/SECURITY_REVIEW_P1.md): reconciliation's reference hashes are HMACs under the server
// secret INBOX_REF_KEY, so a short booking reference can't be recovered from a database copy and the owner id.
import { TEST_REF_KEY } from "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import { createHash, createHmac, randomUUID } from "node:crypto";
import { readFileSync } from "node:fs";
import test from "node:test";
import { configureRefKey, keyedHash, MIN_REF_KEY_LENGTH } from "../functions/_shared/inbox/reconcile.ts";

const RECONCILE = new URL("../functions/_shared/inbox/reconcile.ts", import.meta.url);
const message = (owner, kind, value) => `clearlist-inbox-ref-v2\u0000${owner.toLowerCase()}\u0000${kind}\u0000${value}`;
/** A separate instance of the module, with no key loaded (each query string is its own module). */
const freshModule = () => import(`${RECONCILE.href}?fresh=${randomUUID()}`);

test("a reference hash is HMAC-SHA256 under INBOX_REF_KEY, not a plain digest", async () => {
  const owner = randomUUID();
  const got = await keyedHash(owner, "ref", "ZK4M9P");
  assert.equal(got, createHmac("sha256", TEST_REF_KEY).update(message(owner, "ref", "ZK4M9P")).digest("hex"));
  assert.notEqual(got, createHash("sha256").update(message(owner, "ref", "ZK4M9P")).digest("hex"), "not v1's plain SHA-256");
  // The owner is lower-cased, as before: one account's hashes don't depend on how its id was written.
  assert.equal(await keyedHash(owner.toUpperCase(), "ref", "ZK4M9P"), got);
});

test("the same reference under another key hashes apart, so a hash is worthless without the key", async () => {
  const other = await freshModule();
  other.configureRefKey("another-server-key-fedcba9876543210-xyz");
  const owner = randomUUID();
  assert.notEqual(await other.keyedHash(owner, "ref", "ZK4M9P"), await keyedHash(owner, "ref", "ZK4M9P"));
});

test("without INBOX_REF_KEY nothing is hashed: keyedHash refuses rather than falling back to a plain digest", async () => {
  const unkeyed = await freshModule();
  await assert.rejects(unkeyed.keyedHash(randomUUID(), "ref", "ZK4M9P"), /INBOX_REF_KEY is not configured/);
});

test("a key shorter than the minimum is refused when it is loaded", async () => {
  const m = await freshModule();
  assert.equal(MIN_REF_KEY_LENGTH, 32);
  assert.throws(() => m.configureRefKey(""), /at least 32 characters/);
  assert.throws(() => m.configureRefKey("x".repeat(31)), /at least 32 characters/);
  assert.doesNotThrow(() => configureRefKey(TEST_REF_KEY));
});

test("inbox-worker withholds both secrets from the handler when INBOX_REF_KEY is missing, so every call is 503", () => {
  const src = readFileSync(new URL("../functions/inbox-worker/index.ts", import.meta.url), "utf8");
  assert.match(src, /const refKeyReady = refKeySecret\.length >= MIN_REF_KEY_LENGTH;/);
  assert.match(src, /if \(refKeyReady\) configureRefKey\(refKeySecret\);/);
  assert.match(src, /secret: refKeyReady \? Deno\.env\.get\("INBOX_WORKER_SECRET"\) \?\? "" : "",/);
  assert.match(src, /cronSecret: refKeyReady \? Deno\.env\.get\("INBOX_CRON_SECRET"\) \?\? "" : "",/);
});
