import assert from "node:assert/strict";
import test from "node:test";
import { createDeletionHandler } from "../functions/delete-account/handler.ts";
import { sha256, verifyAppleToken } from "../functions/delete-account/apple.ts";

const rsa = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
const jwk = { ...await crypto.subtle.exportKey("jwk", rsa.publicKey), kid: "test-key", alg: "RS256" };
const ec = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const config = { clientID: "com.example.test", teamID: "TESTTEAM", keyID: "TESTKEY", privateKey: `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", ec.privateKey)).toString("base64")}\n-----END PRIVATE KEY-----` }; // gitleaks:allow -- ephemeral test key generated at runtime
const nonce = "fresh-test-nonce-with-entropy";
const encode = value => Buffer.from(JSON.stringify(value)).toString("base64url");
async function token(overrides = {}) {
  const now = Math.floor(Date.now() / 1000);
  const head = encode({ alg: "RS256", kid: "test-key" });
  const body = encode({ iss: "https://appleid.apple.com", aud: config.clientID, iat: now, exp: now + 300, sub: "apple-subject", nonce: await sha256(nonce), ...overrides });
  const input = `${head}.${body}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", rsa.privateKey, new TextEncoder().encode(input));
  return `${input}.${Buffer.from(sig).toString("base64url")}`;
}

async function harness(options = {}) {
  const identityToken = await token(options.claims);
  const exchangedToken = await token(options.exchangeClaims);
  const events = [];
  const rows = new Map();
  let failStorage = options.failStorage;
  let failFinish = options.failFinish;
  let failHandover = options.failHandover;
  let authenticated = !options.unauthenticated;
  const userID = "00000000-0000-4000-8000-000000000001";
  const store = {
    async find(digest) { return rows.get(digest) ?? null; },
    async remember(digest, id) { events.push("remember"); rows.set(digest, { user_id: id, phase: "apple_revoked" }); },
    async finish(digest) { events.push("finish"); if (failFinish) { failFinish = false; throw new Error("storage unavailable"); } rows.set(digest, { user_id: null, phase: "complete" }); },
    async user(jwt) { events.push("user"); return !authenticated || jwt !== "original-session" ? null : { id: userID, identities: [{ provider: "apple", identity_data: { sub: options.userSubject ?? "apple-subject" } }] }; },
    async signOut() { events.push("sessions"); },
    async removeStorage(id) { assert.equal(id, userID); events.push("storage"); if (failStorage) { failStorage = false; throw new Error("storage unavailable"); } },
    async handOverSharedItems(id) { assert.equal(id, userID); events.push("handover"); if (failHandover) { failHandover = false; throw new Error("database unavailable"); } },
    async deleteUser(id) { assert.equal(id, userID); events.push("delete"); for (const row of rows.values()) row.user_id = null; },
  };
  const counts = { keys: 0 };
  const fetcher = async (url, init) => {
    if (url.endsWith("/keys")) { counts.keys++; return Response.json({ keys: [jwk] }); }
    if (url.endsWith("/token")) {
      events.push("exchange");
      assert.equal(init.body.get("code"), "fresh-code");
      const clientSecret = init.body.get("client_secret");
      const [head, payload, signature] = clientSecret.split(".");
      assert.equal(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, ec.publicKey, Buffer.from(signature, "base64url"), new TextEncoder().encode(`${head}.${payload}`)), true);
      assert.equal(JSON.parse(Buffer.from(payload, "base64url")).sub, config.clientID);
      return Response.json({ id_token: exchangedToken, refresh_token: "test-refresh-token" });
    }
    if (url.endsWith("/revoke")) {
      events.push("revoke");
      assert.equal(init.body.get("token"), "test-refresh-token");
      return new Response(null, { status: options.failRevoke ? 503 : 200 });
    }
    throw new Error("Unexpected endpoint");
  };
  const handler = createDeletionHandler(store, config, fetcher);
  const request = (overrides = {}, bearer = "original-session") => new Request("https://example.test/delete-account", {
    method: "POST", headers: { Authorization: `Bearer ${bearer}` },
    body: JSON.stringify({ authorizationCode: "fresh-code", identityToken, nonce, ...overrides }),
  });
  return { handler, request, rows, events, fetcher, counts, expireSession() { authenticated = false; } };
}

test("fresh Apple proof revokes provider and sessions before storage/auth deletion; exact retry is idempotent", async () => {
  const h = await harness();
  const result = await h.handler(h.request({ userId: "victim-ignored" }));
  assert.equal(result.status, 200);
  assert.deepEqual(await result.json(), { deleted: true });
  assert.deepEqual(h.events, ["user", "exchange", "revoke", "remember", "sessions", "storage", "handover", "delete", "finish"]);
  // Both Apple tokens verify against one memoized JWKS fetch (G-13).
  assert.equal(h.counts.keys, 1);
  const before = h.events.length;
  assert.equal((await h.handler(h.request())).status, 200);
  assert.equal(h.events.length, before);
  assert.match([...h.rows.keys()][0], /^[a-f0-9]{64}$/);
});

test("wrong Apple identity, mismatched code identity, invalid nonce and missing session never delete", async () => {
  for (const [options, expected] of [[{ userSubject: "different-person" }, 409], [{ exchangeClaims: { sub: "different-person" } }, 409], [{ claims: { nonce: "wrong" } }, 401], [{ unauthenticated: true }, 401]]) {
    const h = await harness(options);
    assert.equal((await h.handler(h.request())).status, expected);
    assert.equal(h.events.includes("delete"), false);
    assert.equal(h.events.includes("remember"), false);
    assert.equal(h.events.includes("revoke"), false);
  }
});

test("failed revocation leaves data intact; failed cleanup resumes without reusing a consumed code", async () => {
  const revoke = await harness({ failRevoke: true });
  assert.equal((await revoke.handler(revoke.request())).status, 502);
  assert.equal(revoke.events.includes("remember"), false);
  assert.equal(revoke.events.includes("storage"), false);
  const cleanup = await harness({ failStorage: true });
  assert.equal((await cleanup.handler(cleanup.request())).status, 500);
  assert.equal(cleanup.events.includes("delete"), false);
  assert.equal((await cleanup.handler(cleanup.request())).status, 200);
  assert.equal(cleanup.events.filter(e => e === "exchange").length, 1);
  assert.equal(cleanup.events.filter(e => e === "revoke").length, 1);
  // Shared items are never cascade-deleted: a failed handover stops before Auth deletion.
  const handover = await harness({ failHandover: true });
  assert.equal((await handover.handler(handover.request())).status, 500);
  assert.equal(handover.events.includes("delete"), false);
  assert.equal((await handover.handler(handover.request())).status, 200);
  assert.deepEqual(handover.events.slice(-3), ["handover", "delete", "finish"]);
});

test("lost completion checkpoint after auth cascade is safely recognized on retry", async () => {
  const h = await harness({ failFinish: true });
  assert.equal((await h.handler(h.request())).status, 500);
  assert.equal((await h.handler(h.request())).status, 200);
  assert.equal(h.events.filter(e => e === "delete").length, 1);
});

test("only the exact verified tuple resumes after session expiry; modified credentials cannot reuse its checkpoint", async () => {
  const h = await harness({ failStorage: true });
  assert.equal((await h.handler(h.request())).status, 500);
  h.expireSession();
  for (const request of [h.request({}, "different-session"), h.request({ authorizationCode: "different-code" }),
    h.request({ identityToken: await token({ sub: "different-person" }) }), h.request({ nonce: "different-long-enough-nonce" })]) {
    assert.equal((await h.handler(request)).status, 401);
    assert.equal(h.events.includes("delete"), false);
  }
  const reads = h.events.filter(event => event === "user").length;
  assert.equal((await h.handler(h.request())).status, 200);
  assert.equal(h.events.filter(event => event === "user").length, reads);
  assert.equal(h.events.filter(event => event === "revoke").length, 1);
});

test("Apple cryptography rejects invalid audience, issuer, expiry, signature and stale reauthentication", async () => {
  const h = await harness();
  for (const claims of [{ aud: "another-app" }, { iss: "https://attacker.test" }, { exp: 1 }, { iat: 1 }]) {
    await assert.rejects(verifyAppleToken(await token(claims), config.clientID, nonce, h.fetcher));
  }
  const valid = await token();
  const parts = valid.split(".");
  parts[1] = encode({ sub: "attacker" });
  await assert.rejects(verifyAppleToken(parts.join("."), config.clientID, nonce, h.fetcher));
});

test("Apple signing keys are memoized per isolate and honor Cache-Control max-age", async () => {
  const valid = await token();
  const counting = (cacheControl) => {
    const fetcher = async () => { fetcher.calls++; return Response.json({ keys: [jwk] }, { headers: cacheControl ? { "Cache-Control": cacheControl } : {} }); };
    fetcher.calls = 0;
    return fetcher;
  };
  for (const [cacheControl, expected] of [["public, max-age=600", 1], [undefined, 1], ["max-age=0", 3]]) {
    const fetcher = counting(cacheControl);
    for (let i = 0; i < 3; i++) await verifyAppleToken(valid, config.clientID, nonce, fetcher);
    assert.equal(fetcher.calls, expected, String(cacheControl));
  }
  const failing = async () => new Response(null, { status: 503 });
  await assert.rejects(verifyAppleToken(valid, config.clientID, nonce, failing), error => error.status === 502);
});
