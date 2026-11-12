import assert from "node:assert/strict";
import test from "node:test";
import { createDeletionHandler } from "../functions/delete-account/handler.ts";
import { sha256 } from "../functions/delete-account/apple.ts";

// Android accounts (owner request, 27 October 2026): a Google-only account
// proves itself with a fresh Google identity token; an Apple account signed in
// on Android proves itself through the Apple Services ID, revoked with that
// client. The iPhone request is covered by account-deletion.test.mjs.

const rsa = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
const jwk = { ...await crypto.subtle.exportKey("jwk", rsa.publicKey), kid: "test-key", alg: "RS256" };
const ec = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const webClient = "1234-web.apps.googleusercontent.com";
const config = {
  clientID: "com.example.test", servicesID: "com.example.test.signin", teamID: "TESTTEAM", keyID: "TESTKEY",
  privateKey: `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", ec.privateKey)).toString("base64")}\n-----END PRIVATE KEY-----`, // gitleaks:allow -- ephemeral test key generated at runtime
  googleClientIDs: [webClient],
};
const nonce = "fresh-android-nonce-with-entropy";
const userID = "00000000-0000-4000-8000-000000000002";
const encode = value => Buffer.from(JSON.stringify(value)).toString("base64url");

async function signed(claims) {
  const now = Math.floor(Date.now() / 1000);
  const input = `${encode({ alg: "RS256", kid: "test-key" })}.${encode({ iat: now, exp: now + 300, nonce: await sha256(nonce), ...claims })}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", rsa.privateKey, new TextEncoder().encode(input));
  return `${input}.${Buffer.from(sig).toString("base64url")}`;
}
const google = (claims = {}) => signed({ iss: "https://accounts.google.com", aud: webClient, sub: "google-subject", ...claims });
const apple = (claims = {}) => signed({ iss: "https://appleid.apple.com", aud: config.servicesID, sub: "apple-subject", ...claims });

function harness({ identities = [{ provider: "google", identity_data: { sub: "google-subject" } }], handlerConfig = config } = {}) {
  const events = [];
  const rows = new Map();
  const store = {
    async find(digest) { return rows.get(digest) ?? null; },
    async remember(digest, id) { events.push("remember"); rows.set(digest, { user_id: id, phase: "apple_revoked" }); },
    async finish(digest) { events.push("finish"); rows.set(digest, { user_id: null, phase: "complete" }); },
    async user(jwt) { events.push("user"); return jwt === "android-session" ? { id: userID, identities } : null; },
    async signOut() { events.push("sessions"); },
    async removeStorage() { events.push("storage"); },
    async handOverSharedItems() { events.push("handover"); },
    async releaseBills() { events.push("release"); },
    async deleteUser(id) { assert.equal(id, userID); events.push("delete"); for (const row of rows.values()) row.user_id = null; },
  };
  const calls = [];
  const fetcher = async (url, init) => {
    calls.push(url);
    if (url === "https://www.googleapis.com/oauth2/v3/certs" || url === "https://appleid.apple.com/auth/keys") return Response.json({ keys: [jwk] });
    if (url === "https://appleid.apple.com/auth/token") {
      events.push("exchange");
      // The code came from Android's Services ID: exchanged and revoked as that client.
      assert.equal(init.body.get("client_id"), config.servicesID);
      const [head, payload, signature] = init.body.get("client_secret").split(".");
      assert.equal(JSON.parse(Buffer.from(payload, "base64url")).sub, config.servicesID);
      assert.equal(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, ec.publicKey, Buffer.from(signature, "base64url"),
        new TextEncoder().encode(`${head}.${payload}`)), true);
      return Response.json({ id_token: await apple(), refresh_token: "android-refresh-token" });
    }
    if (url === "https://appleid.apple.com/auth/revoke") {
      events.push("revoke");
      assert.equal(init.body.get("client_id"), config.servicesID);
      return new Response(null, { status: 200 });
    }
    throw new Error(`Unexpected endpoint ${url}`);
  };
  const handler = createDeletionHandler(store, handlerConfig, fetcher);
  const post = (body, bearer = "android-session") => handler(new Request("https://example.test/delete-account", {
    method: "POST", headers: { Authorization: `Bearer ${bearer}` }, body: JSON.stringify(body),
  }));
  return { handler, post, events, rows, calls };
}

test("Google (Android) proof: verified against Google's keys, no Apple call, then the same cleanup; exact retry is idempotent", async () => {
  const h = harness();
  const proof = { provider: "google", identityToken: await google(), nonce };
  const result = await h.post(proof);
  assert.equal(result.status, 200);
  assert.deepEqual(await result.json(), { deleted: true });
  assert.deepEqual(h.events, ["user", "remember", "sessions", "storage", "handover", "release", "delete", "finish"]);
  assert.equal(h.calls.some(url => url.includes("apple.com")), false);
  const before = h.events.length;
  assert.equal((await h.post(proof)).status, 200);
  assert.equal(h.events.length, before);
  // Bound to the Google tuple, never an Apple one.
  assert.equal([...h.rows.keys()][0], await sha256(JSON.stringify(["android-session", "google", proof.identityToken, nonce])));
});

test("Google proof: wrong person, client, issuer, nonce or stale token, an Apple-only account, or no Google setup never delete", async () => {
  const now = Math.floor(Date.now() / 1000);
  for (const [claims, expected, options] of [
    [{ sub: "someone-else" }, 409], [{ aud: "another-client.apps.googleusercontent.com" }, 401],
    [{ iss: "https://attacker.test" }, 401], [{ nonce: "wrong" }, 401], [{ iat: now - 3600 }, 401],
    [{}, 409, { identities: [{ provider: "apple", identity_data: { sub: "google-subject" } }] }],
    [{}, 500, { handlerConfig: { ...config, googleClientIDs: [] } }],
  ]) {
    const h = harness(options);
    const response = await h.post({ provider: "google", identityToken: await google(claims), nonce });
    assert.equal(response.status, expected, JSON.stringify(claims));
    assert.equal((await response.json()).retryWithFreshAppleAuthorization, true);
    assert.deepEqual(h.events.filter(e => e !== "user"), [], JSON.stringify(claims));
  }
});

test("malformed proofs ask for the right provider again", async () => {
  const h = harness();
  for (const [body, message] of [
    [{ provider: "google", nonce }, "Sign in with Google again to delete your account."],
    [{ provider: "google", identityToken: "x", nonce: "short" }, "Sign in with Google again to delete your account."],
    [{ provider: "facebook", identityToken: "x", nonce }, "Authorize with Apple again to delete your account."],
    [{ identityToken: "x", nonce }, "Authorize with Apple again to delete your account."],   // Apple needs its code
  ]) {
    const response = await h.post(body);
    assert.equal(response.status, 409, JSON.stringify(body));
    assert.equal((await response.json()).error, message);
  }
  assert.deepEqual(h.events, []);
});

test("Apple on Android: a Services ID proof is accepted and revoked as that client", async () => {
  const h = harness({ identities: [{ provider: "apple", identity_data: { sub: "apple-subject" } }] });
  const result = await h.post({ authorizationCode: "android-code", identityToken: await apple(), nonce });
  assert.equal(result.status, 200);
  assert.deepEqual(h.events, ["user", "exchange", "revoke", "remember", "sessions", "storage", "handover", "release", "delete", "finish"]);
  // Without a configured Services ID the same proof is refused before any Apple call.
  const strict = harness({ identities: [{ provider: "apple", identity_data: { sub: "apple-subject" } }],
                           handlerConfig: { ...config, servicesID: "" } });
  assert.equal((await strict.post({ authorizationCode: "android-code", identityToken: await apple(), nonce })).status, 401);
  assert.deepEqual(strict.events, ["user"]);
});
