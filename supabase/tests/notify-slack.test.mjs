import assert from "node:assert/strict";
import test from "node:test";
import { createSlackHandler, sameSecret, slackMessage, slackText } from "../functions/notify-slack/handler.ts";

// The notify-slack handler with a recording database and Slack: no network.
const LIST = "00000000-0000-4000-8000-000000000010";
const HOOK = "https://hooks.slack.com/services/T0000/B0000/abcdEFGHwxyz";

function harness(batch) {
  const h = { taken: [], posts: [] };
  h.handler = createSlackHandler({
    secret: "s3cret-value",
    async takeBatch(listID) { h.taken.push(listID); return batch; },
    async post(url, body) { h.posts.push({ url, body }); return { ok: true, status: 200 }; },
  });
  h.send = (headers = { "x-webhook-secret": "s3cret-value" }, body = JSON.stringify({ list_id: LIST }), method = "POST") =>
    h.handler(new Request("https://example.test/notify-slack", { method, headers, ...(method === "POST" ? { body } : {}) }));
  return h;
}

test("rejects anything without the shared secret, before touching the database", async () => {
  const h = harness({ webhook_url: HOOK, list_name: "Party", mention: null, items: ["Cake"], total: 1 });
  for (const headers of [{}, { "x-webhook-secret": "" }, { "x-webhook-secret": "s3cret-valuf" }, { "x-webhook-secret": "s3cret-value-and-more" }]) {
    assert.equal((await h.send(headers)).status, 401);
  }
  assert.equal((await h.send(undefined, undefined, "GET")).status, 405);
  assert.equal((await h.send(undefined, "not json")).status, 400);
  assert.equal((await h.send(undefined, JSON.stringify({ list_id: "1; drop table" }))).status, 400);
  assert.deepEqual([h.taken, h.posts], [[], []]);
  assert.equal(sameSecret("", ""), false, "an unset secret never matches");
});

test("posts one task, or a batch, with the person's text shown as typed", async () => {
  const one = harness({ webhook_url: HOOK, list_name: "Party", mention: "@Claude", items: ["Order a <cake> & candles"], total: 1 });
  const response = await one.send();
  assert.deepEqual(await response.json(), { posted: true, items: 1 });
  assert.deepEqual(one.posts, [{ url: HOOK,
    body: { text: "New Clearlist task on *Party*: Order a &lt;cake&gt; &amp; candles — @Claude please pick this up." } }]);
  assert.equal(slackText("<!channel> hi"), "&lt;!channel&gt; hi", "no pinging the whole channel from an item");
  const many = slackMessage({ webhook_url: HOOK, list_name: "Wedding", mention: "<@U012AB3CD>",
    items: Array.from({ length: 10 }, (_, i) => `Task ${i + 1}`), total: 12 });
  assert.match(many, /^New Clearlist tasks on \*Wedding\*:\n• Task 1\n/);
  assert.match(many, /…and 2 more\n<@U012AB3CD> please pick these up\.$/);
  assert.match(slackMessage({ webhook_url: HOOK, list_name: "L", mention: null, items: ["x"], total: 1 }), /@your-agent please/);
});

test("waits inside the minute, and never posts to a URL that isn't Slack's", async () => {
  const waiting = harness({ wait_seconds: 40 });
  assert.deepEqual(await (await waiting.send()).json(), { posted: false, waitSeconds: 40 });
  const nothing = harness(null);
  assert.deepEqual(await (await nothing.send()).json(), { posted: false, waitSeconds: null });
  const odd = harness({ webhook_url: "https://evil.test/hook", list_name: "L", mention: null, items: ["x"], total: 1 });
  assert.equal((await odd.send()).status, 422);
  assert.deepEqual([waiting.posts, nothing.posts, odd.posts], [[], [], []]);
});
