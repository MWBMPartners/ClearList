import assert from "node:assert/strict";
import test from "node:test";
import { createDeletionHandler, supabaseDeletionStore } from "../functions/delete-account/handler.ts";
import { DeletionError, sha256, verifyAppleToken } from "../functions/delete-account/apple.ts";
import { editor, id, other, owner, p1, pR, pT, R, S1, T1, TREE, tripFixture, viewer, XR, XS } from "./trips-fixture.mjs";
import { ec, encode, jwk, signToken } from "./deletion-fixtures.mjs";
import { billFixture, editor2, L } from "./bills-fixture.mjs";
import { alice, bob, carol, fcmToken, list, sharedList, token as pushToken } from "./scan-fixture.mjs";

const config = { clientID: "com.example.test", teamID: "TESTTEAM", keyID: "TESTKEY", privateKey: ec.pem };
const nonce = "fresh-test-nonce-with-entropy";
async function token(overrides = {}) {
  const now = Math.floor(Date.now() / 1000);
  return signToken({ iss: "https://appleid.apple.com", aud: config.clientID, iat: now, exp: now + 300, sub: "apple-subject", nonce: await sha256(nonce), ...overrides });
}

async function harness(options = {}) {
  const identityToken = await token(options.claims);
  const exchangedToken = await token(options.exchangeClaims);
  const events = [];
  const rows = new Map();
  let failStorage = options.failStorage;
  let failFinish = options.failFinish;
  let failHandover = options.failHandover;
  let failRelease = options.failRelease;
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
    async releaseBills(id) { assert.equal(id, userID); events.push("release"); if (failRelease) { failRelease = false; throw new Error("database unavailable"); } },
    async deleteUser(id) { assert.equal(id, userID); events.push("delete"); for (const row of rows.values()) row.user_id = null; },
  };
  const counts = { keys: 0 };
  const fetcher = async (url, init) => {
    if (url.endsWith("/keys")) { counts.keys++; return Response.json({ keys: [jwk] }); }
    if (url.endsWith("/token")) {
      events.push("exchange");
      assert.equal(init.body.get("code"), "fresh-code");
      const clientSecret = init.body.get("client_secret");
      if (options.config?.clientSecret && !options.config.privateKey) { assert.equal(clientSecret, options.config.clientSecret); return Response.json({ id_token: exchangedToken, refresh_token: "test-refresh-token" }); }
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
  const handler = createDeletionHandler(store, options.config ?? config, fetcher);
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
  assert.deepEqual(h.events, ["user", "exchange", "revoke", "remember", "sessions", "storage", "handover", "release", "delete", "finish"]);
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
  assert.deepEqual(handover.events.slice(-4), ["handover", "release", "delete", "finish"]);
  // Nor are places on others' bills: a failed release stops before Auth deletion too, and the retry resumes.
  const release = await harness({ failRelease: true });
  assert.equal((await release.handler(release.request())).status, 500);
  assert.equal(release.events.includes("delete"), false);
  assert.equal((await release.handler(release.request())).status, 200);
  assert.deepEqual(release.events.slice(-4), ["handover", "release", "delete", "finish"]);
  assert.deepEqual(release.events.filter(e => e === "release" || e === "delete"), ["release", "release", "delete"]);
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

// ── The Supabase store adapter, against a supabase-js stand-in ──────────────

/** Records every call as [name, ...args] and answers from [replies]: a { data, error } value, or a function of the call's arguments. */
function fakeClient(replies = {}) {
  const calls = [];
  const reply = async (name, ...args) => {
    calls.push([name, ...args]);
    const answer = replies[name];
    return typeof answer === "function" ? answer(...args) : answer ?? { data: null, error: null };
  };
  const client = {
    rpc: (fn, args) => reply(fn, args),
    from: table => ({
      upsert: (row, options) => reply(`upsert ${table}`, row, options),
      update: row => ({ eq: (column, value) => reply(`update ${table}`, row, column, value) }),
    }),
    auth: {
      getUser: jwt => reply("getUser", jwt),
      admin: { signOut: (jwt, scope) => reply("signOut", jwt, scope), deleteUser: (id, soft) => reply("deleteUser", id, soft) },
    },
    storage: { from: bucket => ({ remove: names => reply(`remove ${bucket}`, names) }) },
  };
  return { client, calls, names: () => calls.map(call => call[0]) };
}
const failure = status => ({ data: null, error: Object.assign(new Error("client failure"), { status }) });
const user = { id: "00000000-0000-4000-8000-000000000001", identities: [{ provider: "apple", identity_data: { sub: "apple-subject" } }] };

test("delete-account store: the ledger calls, and their errors propagate", async () => {
  const ok = fakeClient({ clearlist_find_deletion_request: { data: [{ user_id: user.id, phase: "apple_revoked" }], error: null } });
  const store = supabaseDeletionStore(ok.client);
  assert.deepEqual(await store.find("proof"), { user_id: user.id, phase: "apple_revoked" });
  await store.remember("proof", user.id);
  await store.finish("proof");
  await store.handOverSharedItems(user.id);
  await store.releaseBills(user.id);
  assert.deepEqual(ok.calls, [
    ["clearlist_find_deletion_request", { p_hash: "proof" }],
    ["upsert clearlist_account_deletions", { request_hash: "proof", user_id: user.id, phase: "apple_revoked" }, { onConflict: "request_hash", ignoreDuplicates: true }],
    ["update clearlist_account_deletions", { phase: "complete", user_id: null }, "request_hash", "proof"],
    ["clearlist_handover_shared_items", { p_user: user.id }],
    ["clearlist_release_bills", { p_user: user.id }],
  ]);
  assert.equal(await supabaseDeletionStore(fakeClient({ clearlist_find_deletion_request: { data: [], error: null } }).client).find("proof"), null);

  const broken = failure(500);
  const failing = supabaseDeletionStore(fakeClient({
    clearlist_find_deletion_request: broken, "upsert clearlist_account_deletions": broken,
    "update clearlist_account_deletions": broken, clearlist_handover_shared_items: broken, clearlist_release_bills: broken,
  }).client);
  for (const call of [() => failing.find("proof"), () => failing.remember("proof", user.id), () => failing.finish("proof"), () => failing.handOverSharedItems(user.id),
    () => failing.releaseBills(user.id)]) {
    await assert.rejects(call(), error => error === broken.error);
  }
});

test("delete-account store: which Auth statuses are tolerated by user, signOut and deleteUser", async () => {
  assert.deepEqual(await supabaseDeletionStore(fakeClient({ getUser: { data: { user }, error: null } }).client).user("jwt"), user);
  // A refused session is "not signed in"; anything else is an outage.
  for (const status of [401, 403, 404]) {
    assert.equal(await supabaseDeletionStore(fakeClient({ getUser: { ...failure(status), data: { user: null } } }).client).user("jwt"), null, String(status));
  }
  for (const status of [400, 500, undefined]) {
    await assert.rejects(supabaseDeletionStore(fakeClient({ getUser: failure(status) }).client).user("jwt"), /client failure/, String(status));
  }

  // An expired or already-revoked session still gets the service-side revocation.
  for (const status of [null, 401, 404]) {
    const fake = fakeClient({ signOut: status ? failure(status) : { data: null, error: null } });
    await supabaseDeletionStore(fake.client).signOut("jwt", user.id);
    assert.deepEqual(fake.calls, [["signOut", "jwt", "global"], ["clearlist_revoke_deletion_sessions", { p_user: user.id }]], String(status));
  }
  for (const status of [403, 500]) {
    const fake = fakeClient({ signOut: failure(status) });
    await assert.rejects(supabaseDeletionStore(fake.client).signOut("jwt", user.id), /client failure/);
    assert.deepEqual(fake.names(), ["signOut"]);
  }
  const revokeFails = failure(500);
  await assert.rejects(supabaseDeletionStore(fakeClient({ clearlist_revoke_deletion_sessions: revokeFails }).client).signOut("jwt", user.id),
    error => error === revokeFails.error);

  // A user Auth already deleted is done; a 401 here is not.
  for (const status of [null, 404]) {
    const fake = fakeClient({ deleteUser: status ? failure(status) : { data: { user: null }, error: null } });
    await supabaseDeletionStore(fake.client).deleteUser(user.id);
    assert.deepEqual(fake.calls, [["deleteUser", user.id, false]]);
  }
  for (const status of [401, 500]) {
    await assert.rejects(supabaseDeletionStore(fakeClient({ deleteUser: failure(status) }).client).deleteUser(user.id), /client failure/, String(status));
  }
});

test("delete-account store: storage goes in batches per bucket, any failure throws, and 20 full batches answer 502", async () => {
  const batches = [
    [{ bucket_id: "receipts", name: "a.jpg" }, { bucket_id: "avatars", name: "me.jpg" }, { bucket_id: "receipts", name: "b.jpg" }],
    [{ bucket_id: "receipts", name: "c.jpg" }],
    [],
  ];
  const fake = fakeClient({ clearlist_deletion_storage: () => ({ data: batches.shift(), error: null }) });
  await supabaseDeletionStore(fake.client).removeStorage(user.id);
  assert.deepEqual(fake.calls, [
    ["clearlist_deletion_storage", { p_user: user.id }],
    ["remove receipts", ["a.jpg", "b.jpg"]], ["remove avatars", ["me.jpg"]],
    ["clearlist_deletion_storage", { p_user: user.id }],
    ["remove receipts", ["c.jpg"]],
    ["clearlist_deletion_storage", { p_user: user.id }],
  ]);

  // One bucket failing fails the batch, and no further batch is read.
  const removeFails = failure(500);
  const partial = fakeClient({
    clearlist_deletion_storage: { data: [{ bucket_id: "receipts", name: "a.jpg" }, { bucket_id: "avatars", name: "me.jpg" }], error: null },
    "remove avatars": removeFails,
  });
  await assert.rejects(supabaseDeletionStore(partial.client).removeStorage(user.id), error => error === removeFails.error);
  assert.equal(partial.names().filter(name => name === "clearlist_deletion_storage").length, 1);
  const listFails = failure(500);
  await assert.rejects(supabaseDeletionStore(fakeClient({ clearlist_deletion_storage: listFails }).client).removeStorage(user.id),
    error => error === listFails.error);

  // Storage that never empties stops after 20 batches with the retryable 502.
  const endless = fakeClient({ clearlist_deletion_storage: { data: [{ bucket_id: "receipts", name: "a.jpg" }], error: null } });
  await assert.rejects(supabaseDeletionStore(endless.client).removeStorage(user.id), error =>
    error instanceof DeletionError && error.status === 502 && !error.retryWithFreshAppleAuthorization
    && error.message === "Your photos are still being removed. Please try again to finish deletion.");
  assert.equal(endless.names().filter(name => name === "clearlist_deletion_storage").length, 20);
  assert.equal(endless.names().filter(name => name === "remove receipts").length, 20);

  // The handler answers that 502 as is, and deletes nothing.
  const retry = fakeClient({
    clearlist_find_deletion_request: { data: [{ user_id: user.id, phase: "apple_revoked" }], error: null },
    clearlist_deletion_storage: { data: [{ bucket_id: "receipts", name: "a.jpg" }], error: null },
  });
  const handler = createDeletionHandler(supabaseDeletionStore(retry.client), config, () => assert.fail("no Apple call on a resumed deletion"));
  const response = await handler(new Request("https://example.test/delete-account", {
    method: "POST", headers: { Authorization: "Bearer original-session" },
    body: JSON.stringify({ authorizationCode: "fresh-code", identityToken: "identity", nonce }),
  }));
  assert.equal(response.status, 502);
  assert.deepEqual(await response.json(), { error: "Your photos are still being removed. Please try again to finish deletion.", retryWithFreshAppleAuthorization: false });
  assert.equal(retry.names().includes("deleteUser"), false);
  assert.equal(retry.names().includes("clearlist_handover_shared_items"), false);
  assert.equal(retry.names().includes("clearlist_release_bills"), false);
});

// Trips (20261107150000): what delete-account's SQL steps do to a shared tree,
// in the handler's order (handover, then the Auth delete and its cascades).
// Since 20261217120000 the handover first gives an owner's shared trip to its
// successor (members-succession.test.mjs has the rest); only a trip nobody
// else can take over goes with the account, as before.
test("an owner's deletion hands their trip on, or removes it when nobody is left; a member's plans in stops go to the owner", async () => {
  const f = await tripFixture();
  try {
    const eddiesPlans = [id(40), id(41)];
    await f.as(editor, "INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$3,$5,'Vatican'),($2,$4,$5,'Supplì')", [...eddiesPlans, S1, T1, editor]);
    await f.as(owner, "UPDATE list_items SET assignee_id=$1 WHERE id=$2", [editor, pT]);
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked'),($3,$4,'apple_revoked')",
      ["e".repeat(64), editor, "f".repeat(64), owner]);
    // A member: his plans in the stops are handed to the trip's owner (bumped for delta pulls), then his membership goes.
    assert.deepEqual(await f.service("SELECT clearlist_handover_shared_items($1) AS n", [editor]), [{ n: 2 }]);
    for (const plan of eddiesPlans) assert.equal((await f.row("list_items", plan, "user_id")).user_id, owner, plan);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [editor]);
    assert.deepEqual(await f.visible(viewer, "list_items", "id = ANY($1)", [eddiesPlans]), [...eddiesPlans].sort());
    assert.deepEqual(await f.row("list_items", pT, "assignee_id, assignee_name"), { assignee_id: null, assignee_name: null });
    // The owner: Vera is still on the trip (Pat's account is being deleted too), so the whole tree is hers, with
    // the plans Olive had, Eddie's included.
    assert.deepEqual(await f.service("SELECT clearlist_handover_shared_items($1) AS n", [owner]), [{ n: 6 }]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [owner]);
    assert.deepEqual((await f.db.query("SELECT DISTINCT user_id FROM grocery_lists WHERE id = ANY($1) OR root_list_id = $2", [TREE, R])).rows, [{ user_id: viewer }]);
    assert.deepEqual((await f.db.query("SELECT DISTINCT user_id FROM list_items WHERE id = ANY($1)", [[pR, p1, pT, ...eddiesPlans]])).rows, [{ user_id: viewer }]);
    // Then Vera's: nobody with an active account is left to take over, so the whole tree goes with her account, by
    // user_id and the tree's foreign keys, members' plans included (Pat's membership with it).
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES($1,$2,'apple_revoked')", ["a".repeat(64), viewer]);
    assert.deepEqual(await f.service("SELECT clearlist_handover_shared_items($1) AS n", [viewer]), [{ n: 0 }]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [viewer]);
    assert.deepEqual((await f.db.query("SELECT id FROM grocery_lists WHERE id = ANY($1) OR root_list_id = $2", [TREE, R])).rows, []);
    assert.deepEqual((await f.db.query("SELECT id FROM list_items WHERE id = ANY($1)", [[pR, p1, pT, ...eddiesPlans]])).rows, []);
    assert.deepEqual((await f.db.query("SELECT id FROM list_shares WHERE list_id=$1", [R])).rows, []);
    // Another owner's trip is untouched.
    assert.deepEqual(await f.visible(other, "grocery_lists"), [XR, XS].sort());
  } finally { await f.db.close(); }
});

// Balances (20261107170000): what the release step now also does, in the
// handler's order (handover, release, then the Auth delete).
test("an account deletion clears the person's payment handles and releases their recurring templates", async () => {
  const f = await billFixture();
  try {
    const shares = JSON.stringify([{ user_id: owner, weight: 1, parts: 360360 }, { user_id: editor2, weight: 1, parts: 360360 }]);
    await f.db.query("UPDATE clearlist_profiles SET pay_monzo='evan', pay_paypal='evan', pay_revolut='evan' WHERE id=$1", [editor2]);
    await f.as(owner, `INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
      VALUES ($1,$2,'Rent','GBP',100000,'monthly',(now() AT TIME ZONE 'UTC')::date,$3,$4)`, [id(90), L, editor2, shares]);
    await f.as(editor2, `INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
      VALUES ($1,$2,'Wifi','GBP',3000,'monthly',(now() AT TIME ZONE 'UTC')::date,$3,$4)`, [id(91), L, owner, shares]);
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["9".repeat(64), editor2]);
    // While the deletion is pending, co-members no longer get his handles.
    assert.deepEqual(await f.as(owner, "SELECT clearlist_payment_links($1) AS r", [L]), [{ r: [] }]);
    await f.service("SELECT clearlist_handover_shared_items($1)", [editor2]);
    await f.service("SELECT clearlist_release_bills($1)", [editor2]);
    assert.deepEqual(await f.row("clearlist_profiles", editor2, "pay_monzo, pay_paypal, pay_revolut"), { pay_monzo: null, pay_paypal: null, pay_revolut: null });
    assert.deepEqual((await f.db.query("SELECT id, payer_user_id, created_by, paused, shares FROM bill_recurrences ORDER BY id")).rows, [
      { id: id(90), payer_user_id: null, created_by: owner, paused: true, shares: [{ user_id: owner, weight: 1, parts: 360360 }] },
      { id: id(91), payer_user_id: owner, created_by: null, paused: true, shares: [{ user_id: owner, weight: 1, parts: 360360 }] }]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [editor2]);
    assert.equal(await f.row("clearlist_profiles", editor2, "id"), undefined);
    // The templates stay with the list (paused until a manager gives them a payer and whole shares).
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM bill_recurrences WHERE list_id=$1", [L])).rows[0].n, 2);
  } finally { await f.db.close(); }
});

// Live Activities (20261220100000, docs/widgets/DESIGN.md §7.1): what delete-account's SQL steps and the Auth delete do
// to a person's registered activities. Their device rows go with the account, and the activities with them; a row on a
// phone that has since signed into someone else's account goes through user_id. Nobody else's is touched.
test("an account deletion removes the person's Live Activities, through the device and through the account", async () => {
  const f = await sharedList();
  try {
    const register = (uid, device, activity) => f.as(uid, "SELECT clearlist_register_live_activity($1,'shopping',$2,$3)", [device, [list], activity]);
    await f.register(bob, pushToken("b"));
    await f.register(bob, pushToken("d"));
    await f.register(alice, pushToken("a"));
    await f.register(carol, fcmToken("c"), "production", "fcm");
    await register(bob, pushToken("b"), "1".repeat(64));
    await register(bob, pushToken("d"), "2".repeat(64));
    await register(alice, pushToken("a"), "3".repeat(64));
    await f.as(carol, "SELECT clearlist_register_live_activity($1,'shopping',$2)", [fcmToken("c"), [list]]);
    await f.register(alice, pushToken("d"));   // one of Bob's phones now signs into Alice
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["7".repeat(64), bob]);
    await f.service("SELECT clearlist_handover_shared_items($1)", [bob]);
    await f.service("SELECT clearlist_release_bills($1)", [bob]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [bob]);
    const left = (await f.db.query("SELECT user_id, activity_token FROM clearlist_live_activities ORDER BY user_id")).rows;
    assert.deepEqual(left, [{ user_id: alice, activity_token: "3".repeat(64) }, { user_id: carol, activity_token: null }]);
  } finally { await f.db.close(); }
});

// BE-T05: the static client secret (ROLLOUT.md) is used only for the client it names, and only with time left.
const staticSecret = claims => `${encode({ alg: "ES256" })}.${encode({ iss: "TESTTEAM", aud: "https://appleid.apple.com", sub: config.clientID, exp: Math.floor(Date.now() / 1000) + 3600, ...claims })}.sig`;
const staticConfig = clientSecret => ({ clientID: config.clientID, clientSecret });

test("a static Apple client secret with the right sub, aud and over a minute left is sent as it is", async () => {
  const secret = staticSecret({ exp: Math.floor(Date.now() / 1000) + 120 });
  const h = await harness({ config: staticConfig(secret) });
  assert.equal((await h.handler(h.request())).status, 200);
  assert.deepEqual(h.events, ["user", "exchange", "revoke", "remember", "sessions", "storage", "handover", "release", "delete", "finish"]);
});

test("a static Apple client secret for another client, audience, or with 60 s or less left is a 500 before the code is exchanged", async () => {
  const now = Math.floor(Date.now() / 1000);
  const bad = [{ sub: "com.other.app" }, { aud: "https://attacker.test" }, { exp: now + 30 }, { exp: now - 5 }, { exp: now + 3600.5 }, { exp: "9999999999" }, { exp: undefined }];
  for (const claims of bad) {
    const h = await harness({ config: staticConfig(staticSecret(claims)) });
    const res = await h.handler(h.request());
    assert.equal(res.status, 500, JSON.stringify(claims));
    assert.deepEqual(await res.json(), { error: "Account deletion is not configured. Please contact support.", retryWithFreshAppleAuthorization: true });
    assert.deepEqual(h.events, ["user"], JSON.stringify(claims));
    assert.equal(h.rows.size, 0);
  }
});

test("a malformed static Apple client secret is a 500 before the code is exchanged", async () => {
  for (const secret of ["not-a-jwt", "a.!!!.c", `a.${Buffer.from("[]").toString("base64url")}.c`, `a.${Buffer.from("not json").toString("base64url")}.c`]) {
    const h = await harness({ config: staticConfig(secret) });
    assert.equal((await h.handler(h.request())).status, 500, secret);
    assert.deepEqual(h.events, ["user"], secret);
  }
});

test("a signing key wins over a static secret, so the secret's claims are not read", async () => {
  const h = await harness({ config: { ...config, clientSecret: "not-a-jwt" } });
  assert.equal((await h.handler(h.request())).status, 200);
});

// BE-T06: delete-account reads the header with its own regex and caps the token, both before any store call.
test("delete-account: a lowercase scheme, no token, extra words, odd spacing or a 16,385-char token is 401 with { error } before any store call", async () => {
  const h = await harness();
  const call = auth => h.handler(new Request("https://example.test/delete-account", {
    method: "POST", headers: auth === undefined ? {} : { Authorization: auth },
    body: JSON.stringify({ authorizationCode: "fresh-code", identityToken: "x", nonce }),
  }));
  const long = "a".repeat(16_385);
  for (const auth of [undefined, "bearer original-session", "Bearer ", "Bearer", "Bearer  original-session", "Bearer a b", "Basic original-session", `Bearer ${long}`]) {
    const res = await call(auth);
    assert.equal(res.status, 401, String(auth).slice(0, 30));
    assert.deepEqual(await res.json(), { error: "Sign in to delete your account." });
  }
  assert.deepEqual(h.events, []);
  // The boundary: 16,384 characters pass the cap, so the store is asked and refuses the unknown token.
  assert.equal((await call(`Bearer ${"a".repeat(16_384)}`)).status, 401);
  assert.deepEqual(h.events, ["user"]);
});
