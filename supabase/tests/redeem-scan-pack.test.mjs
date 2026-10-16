import assert from "node:assert/strict";
import test from "node:test";
import { alice, billingFixture, bob, nextMonthUTC } from "./billing-fixture.mjs";
import { createRedeemHandler, supabaseRedeemStore } from "../functions/redeem-scan-pack/handler.ts";
import { APPSTORE_PRODUCTION, APPSTORE_SANDBOX } from "../functions/redeem-scan-pack/appstore.ts";

// The actual handler, store adapter and grant SQL, with the App Store Server
// API stubbed (no Apple calls): the stub verifies our ES256 bearer token with
// an ephemeral key and answers like GET /inApps/v1/transactions/{id}.
const ec = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
const pem = `-----BEGIN PRIVATE KEY-----\n${Buffer.from(await crypto.subtle.exportKey("pkcs8", ec.privateKey)).toString("base64")}\n-----END PRIVATE KEY-----`; // gitleaks:allow -- ephemeral test key generated at runtime
const config = { issuerID: "57246542-96fe-1a63-e053-0824d011072a", keyID: "TESTKEY123", privateKey: pem, bundleID: "com.mwbm.Clearlist" };
const b64 = value => Buffer.from(JSON.stringify(value)).toString("base64url");
const transaction = (id, overrides = {}) => ({
  transactionId: id, originalTransactionId: id, bundleId: "com.mwbm.Clearlist", productId: "com.mwbm.Clearlist.scans10",
  type: "Consumable", appAccountToken: alice, environment: "Production", purchaseDate: Date.now(), quantity: 1,
  inAppOwnershipType: "PURCHASED", signedDate: Date.now(), ...overrides,
});

function apple() {
  const a = { production: new Map(), sandbox: new Map(), calls: [], status: null, fail: false };
  a.fetcher = async (url, init) => {
    const u = new URL(url);
    a.calls.push(u.origin);
    const [head, payload, signature] = init.headers.Authorization.replace(/^Bearer /, "").split(".");
    assert.equal(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, ec.publicKey, Buffer.from(signature, "base64url"), new TextEncoder().encode(`${head}.${payload}`)), true);
    assert.deepEqual(JSON.parse(Buffer.from(head, "base64url")), { alg: "ES256", kid: config.keyID, typ: "JWT" });
    const claims = JSON.parse(Buffer.from(payload, "base64url"));
    assert.deepEqual({ ...claims, iat: 0, exp: claims.exp - claims.iat }, { iss: config.issuerID, iat: 0, exp: 300, aud: "appstoreconnect-v1", bid: config.bundleID });
    assert.ok(Math.abs(claims.iat - Date.now() / 1000) < 60);
    assert.ok(init.signal instanceof AbortSignal);
    if (a.fail) throw new Error("network down");
    if (a.status) return Response.json({ errorCode: 0 }, { status: a.status });
    const id = u.pathname.match(/^\/inApps\/v1\/transactions\/([0-9]+)$/)[1];
    const found = (u.origin === APPSTORE_PRODUCTION ? a.production : u.origin === APPSTORE_SANDBOX ? a.sandbox : assert.fail(u.origin)).get(id);
    if (!found) return Response.json({ errorCode: 4040010, errorMessage: "Transaction id not found." }, { status: 404 });
    return Response.json(found.raw ?? { signedTransactionInfo: `${b64({ alg: "ES256", x5c: ["test"] })}.${b64(found)}.c2lnbmF0dXJl` });
  };
  return a;
}

async function harness(overrides = {}) {
  const f = await billingFixture();
  const a = apple();
  const handler = createRedeemHandler(supabaseRedeemStore(f.client), { ...config, ...overrides }, a.fetcher);
  const redeem = async (body, token = "alice-session") => {
    const res = await handler(new Request("https://example.test/redeem-scan-pack", {
      method: "POST", headers: token ? { Authorization: `Bearer ${token}` } : {}, body: typeof body === "string" ? body : JSON.stringify(body),
    }));
    return { status: res.status, body: await res.json().catch(() => null), headers: res.headers };
  };
  return { f, a, handler, redeem };
}

test("redeem: 401 and 400 first, then 503 store_unconfigured without any Apple call while a secret is missing", async () => {
  const { f, a, handler, redeem } = await harness();
  try {
    assert.equal((await handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
    assert.equal((await handler(new Request("https://example.test", { method: "GET" }))).status, 405);
    assert.equal((await redeem({ transactionId: "1" }, null)).status, 401);
    assert.equal((await redeem({ transactionId: "1" }, "expired-session")).status, 401);
    for (const body of ["{", "null", "[]", "\"1\"", {}, { transactionId: 2000000000000001 }, { transactionId: "" },
      { transactionId: "20000000000000a1" }, { transactionId: "1".repeat(33) }, { transactionId: "1", padding: "x".repeat(5000) }]) {
      const result = await redeem(body);
      assert.equal(result.status, 400, JSON.stringify(body));
      assert.equal(result.body.code, "invalid_request");
    }
    for (const missing of ["issuerID", "keyID", "privateKey", "bundleID"]) {
      const unconfigured = createRedeemHandler(supabaseRedeemStore(f.client), { ...config, [missing]: "" }, a.fetcher);
      const res = await unconfigured(new Request("https://example.test", { method: "POST", headers: { Authorization: "Bearer alice-session" }, body: '{"transactionId":"2000000000000001"}' }));
      assert.equal(res.status, 503);
      assert.equal(res.headers.get("Cache-Control"), "no-store");
      assert.equal((await res.json()).code, "store_unconfigured");
    }
    assert.equal(a.calls.length, 0);
  } finally { await f.db.close(); }
});

test("redeem: a verified purchase adds its catalog credits once; repeats return alreadyRedeemed", async () => {
  const { f, a, redeem } = await harness();
  try {
    a.production.set("2000000000000001", transaction("2000000000000001"));
    a.production.set("2000000000000002", transaction("2000000000000002", { productId: "com.mwbm.Clearlist.scans50", appAccountToken: alice.toUpperCase() }));
    const first = await redeem({ transactionId: "2000000000000001" });
    assert.equal(first.status, 200);
    assert.deepEqual(first.body, { creditsAdded: 10, scanCredits: 10, alreadyRedeemed: false });
    assert.deepEqual(a.calls, [APPSTORE_PRODUCTION]);
    assert.deepEqual((await redeem({ transactionId: "2000000000000001" })).body, { creditsAdded: 0, scanCredits: 10, alreadyRedeemed: true });
    // appAccountToken compares as a UUID (case-insensitive).
    assert.deepEqual((await redeem({ transactionId: "2000000000000002" })).body, { creditsAdded: 50, scanCredits: 60, alreadyRedeemed: false });
    assert.deepEqual(await f.balance(alice), { freeScansRemaining: 30, freeScansPerMonth: 30, scanCredits: 60, resetsAt: nextMonthUTC() });
    assert.deepEqual((await f.db.query("SELECT transaction_id, user_id, environment FROM clearlist_scan_redemptions ORDER BY 1")).rows, [
      { transaction_id: "2000000000000001", user_id: alice, environment: "Production" },
      { transaction_id: "2000000000000002", user_id: alice, environment: "Production" },
    ]);
  } finally { await f.db.close(); }
});

test("redeem: sandbox is tried after a production 404; unknown transactions are 404", async () => {
  const { f, a, redeem } = await harness();
  try {
    a.sandbox.set("3000000000000001", transaction("3000000000000001", { environment: "Sandbox" }));
    const sandbox = await redeem({ transactionId: "3000000000000001" });
    assert.deepEqual([sandbox.status, sandbox.body], [200, { creditsAdded: 10, scanCredits: 10, alreadyRedeemed: false }]);
    assert.deepEqual(a.calls, [APPSTORE_PRODUCTION, APPSTORE_SANDBOX]);
    assert.equal((await f.db.query("SELECT environment FROM clearlist_scan_redemptions")).rows[0].environment, "Sandbox");
    const unknown = await redeem({ transactionId: "3000000000000002" });
    assert.deepEqual([unknown.status, unknown.body.code], [404, "unknown_transaction"]);
    a.status = 400; // InvalidTransactionIdError
    assert.equal((await redeem({ transactionId: "3000000000000003" })).status, 404);
  } finally { await f.db.close(); }
});

test("redeem: another account's, refunded, foreign, non-consumable and unknown-product purchases add nothing", async () => {
  const { f, a, redeem } = await harness();
  try {
    const cases = [
      ["4000000000000001", { appAccountToken: bob }, 409, "other_account"],
      ["4000000000000002", { appAccountToken: undefined }, 409, "other_account"],
      ["4000000000000003", { revocationDate: Date.now(), revocationReason: 1 }, 410, "revoked"],
      ["4000000000000004", { bundleId: "com.example.other" }, 409, "wrong_bundle"],
      ["4000000000000005", { type: "Non-Consumable" }, 409, "wrong_product"],
      ["4000000000000006", { productId: "com.mwbm.Clearlist.scans999" }, 409, "wrong_product"],
      ["4000000000000007", { transactionId: "4000000000000099" }, 502, "store_unavailable"],
    ];
    for (const [id, overrides, status, code] of cases) {
      a.production.set(id, transaction(id, overrides));
      const result = await redeem({ transactionId: id });
      assert.deepEqual([result.status, result.body.code], [status, code], id);
    }
    assert.equal(await f.credits(alice), 0);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_scan_redemptions")).rows[0].n, 0);
    // Bob presents Alice's redeemed transaction: Apple names Alice as its account.
    a.production.set("4000000000000010", transaction("4000000000000010"));
    assert.equal((await redeem({ transactionId: "4000000000000010" })).status, 200);
    assert.deepEqual([(await redeem({ transactionId: "4000000000000010" }, "bob-session")).status, await f.credits(bob)], [409, 0]);
    assert.equal(await f.credits(alice), 10);
    // A deletion-pending account cannot gain credits.
    a.production.set("4000000000000011", transaction("4000000000000011", { appAccountToken: "00000000-0000-4000-8000-000000000003" }));
    assert.equal((await redeem({ transactionId: "4000000000000011" }, "pending-session")).status, 403);
  } finally { await f.db.close(); }
});

test("redeem: App Store outages and a rejected key keep the transaction retryable", async () => {
  const { f, a, redeem } = await harness();
  try {
    a.fail = true;
    const offline = await redeem({ transactionId: "5000000000000001" });
    assert.deepEqual([offline.status, offline.body.code], [502, "store_unavailable"]);
    a.fail = false;
    for (const [status, expected, code] of [[500, 502, "store_unavailable"], [429, 502, "store_unavailable"], [401, 503, "store_unconfigured"]]) {
      a.status = status;
      const result = await redeem({ transactionId: "5000000000000001" });
      assert.deepEqual([result.status, result.body.code], [expected, code], String(status));
    }
    a.status = null;
    a.production.set("5000000000000002", { raw: { unexpected: true } });
    assert.equal((await redeem({ transactionId: "5000000000000002" })).status, 502);
    a.production.set("5000000000000003", { raw: { signedTransactionInfo: "not-a-jws" } });
    assert.equal((await redeem({ transactionId: "5000000000000003" })).status, 502);
    const calls = a.calls.length;
    const { f: f2, redeem: badKey } = await harness({ privateKey: "-----BEGIN PRIVATE KEY-----\nnot-a-key\n-----END PRIVATE KEY-----" });
    try {
      const result = await badKey({ transactionId: "5000000000000001" });
      assert.deepEqual([result.status, result.body.code], [503, "store_unconfigured"]);
    } finally { await f2.db.close(); }
    assert.equal(a.calls.length, calls);
    assert.equal(await f.credits(alice), 0);
  } finally { await f.db.close(); }
});
