import assert from "node:assert/strict";
import test from "node:test";
import { aiMessage, createAINotifyHandler } from "../functions/ai-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";

// ai-notify with a recording database and Apple stub: no network, no real key.
const LIST = "00000000-0000-4000-8000-000000000010";
const devices = [{ token: "a".repeat(64), environment: "production" }, { token: "b".repeat(64), environment: "sandbox" }];
const event = (kind, item, detail = null, agent = "Claude") => ({ kind, item, detail, agent });

async function testKey() {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", pair.privateKey)).toString("base64");
  return `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join("\n")}\n-----END PRIVATE KEY-----`; // gitleaks:allow -- ephemeral test key generated at runtime
}

async function harness(batch, { apnsStatus = () => 200, configured = true } = {}) {
  resetProviderToken();
  const h = { taken: [], forgotten: [], pushes: [] };
  const apns = configured ? { teamID: "TEAM", keyID: "KEY", privateKey: await testKey(), bundleID: "com.mwbm.Clearlist" } : null;
  h.handler = createAINotifyHandler({
    secret: "s3cret-value",
    async takeBatch(listID) { h.taken.push(listID); return batch; },
    async forget(tokens) { h.forgotten.push(...tokens); },
    apns,
    fetcher: async (url, init) => {
      h.pushes.push({ url, payload: JSON.parse(init.body), topic: init.headers["apns-topic"] });
      const status = apnsStatus(url);
      return new Response(status === 200 ? null : JSON.stringify({ reason: status === 410 ? "Unregistered" : "BadTopic" }), { status });
    },
  });
  h.send = (headers = { "x-webhook-secret": "s3cret-value" }, body = JSON.stringify({ list_id: LIST })) =>
    h.handler(new Request("https://example.test/ai-notify", { method: "POST", headers, body }));
  return h;
}

test("the wording: a question leads; finished and couldn't-do items are summed up", () => {
  const msg = events => aiMessage({ list_name: "Wedding", events }).body;
  assert.deepEqual(aiMessage({ list_name: "Wedding", events: [event("done", "Find a florist", "Bloom & Wild, from £900")] }),
    { title: "Wedding", body: "Claude finished ‘Find a florist’: Bloom & Wild, from £900" });
  assert.equal(msg([event("needs_input", "Book the venue", "Saturday or Sunday?")]),
    "Claude has a question about ‘Book the venue’: Saturday or Sunday?");
  assert.equal(msg([event("failed", "Order invitations", "The site needs a login")]),
    "Claude couldn't do ‘Order invitations’: The site needs a login");
  assert.equal(msg([event("done", "Cake"), event("done", "Florist"), event("done", "Music")]),
    "Claude finished 3 items: ‘Cake’, ‘Florist’ and 1 more");
  assert.equal(msg([event("done", "Cake"), event("failed", "Invites")]), "Claude finished ‘Cake’ and couldn't do ‘Invites’");
  assert.equal(msg([event("done", "Cake"), event("needs_input", "Venue", "Sat or Sun?"), event("done", "Music")]),
    "Claude has a question about ‘Venue’: Sat or Sun? (and 2 more updates)");
  assert.equal(msg([event("done", "Cake", null, null)]), "Your AI finished ‘Cake’");
  assert.ok(msg([event("needs_input", "Venue", "x".repeat(400))]).length <= 178);
});

test("sends one push per owner device, opening the list, and forgets dead tokens", async () => {
  const h = await harness({ list_id: LIST, list_name: "Wedding", events: [event("done", "Find a florist")], devices },
    { apnsStatus: url => url.includes("b".repeat(64)) ? 410 : 200 });
  const response = await h.send();
  assert.deepEqual(await response.json(), { sent: 1 });
  assert.deepEqual(h.taken, [LIST]);
  assert.equal(h.pushes.length, 2);
  assert.ok(h.pushes[0].url.startsWith("https://api.push.apple.com/3/device/") && h.pushes[1].url.startsWith("https://api.sandbox.push.apple.com/"));
  assert.deepEqual(h.pushes[0].payload, { aps: { alert: { title: "Wedding", body: "Claude finished ‘Find a florist’" }, sound: "default",
    "thread-id": LIST }, listID: LIST });
  assert.equal(h.pushes[0].topic, "com.mwbm.Clearlist");
  assert.deepEqual(h.forgotten, ["b".repeat(64)]);
});

test("rejects a missing or wrong secret before touching the database; waits and unconfigured send nothing", async () => {
  const h = await harness({ list_id: LIST, list_name: "Wedding", events: [event("done", "Cake")], devices });
  for (const headers of [{}, { "x-webhook-secret": "nope" }]) assert.equal((await h.send(headers)).status, 401);
  assert.equal((await h.send(undefined, "{}")).status, 400);
  assert.deepEqual([h.taken, h.pushes], [[], []]);
  const waiting = await harness({ wait_seconds: 30 });
  assert.deepEqual(await (await waiting.send()).json(), { sent: 0, waitSeconds: 30 });
  const off = await harness({ list_id: LIST, list_name: "Wedding", events: [event("done", "Cake")], devices }, { configured: false });
  assert.equal((await off.send()).status, 503);
  assert.deepEqual(off.taken, [], "events stay waiting until push is set up");
});
