// Values one pass of placeholders leaves in an inbox text (functions/_shared/pii/tokenise.ts `placeholderAll`): the text is
// read again until the egress check has nothing to refuse, so an import V1 could read is still read; a batch submitted
// before that change still comes back.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { SLICE_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { cannedMessage, createModelClient, emptyReply, inboxRefusal } from "../functions/_shared/inbox/model.ts";
import { minimalText, placeholdered, placeholderedOnce, prepareSource, sendable } from "../functions/_shared/inbox/prompts.ts";
import { resumeOvernight, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { restore, tokenise } from "../functions/_shared/pii/tokenise.ts";
import { DOCUMENTS } from "./gdpr/documents.mjs";
import { DOCUMENTS as HOLDOUT } from "./gdpr/holdout-documents.mjs";
import { bodyFor, HAIKU_FIRST, POLICY, SONNET } from "./inbox-replies.mjs";
import { owner, workerFixture } from "./inbox-worker-harness.mjs";

const BENCH = new URL("../bench/fixtures/", import.meta.url);
const receipt = await readFile(new URL("restaurant-receipt.txt", BENCH), "utf8");
const DRAFT = JSON.parse(await readFile(new URL("replies.json", BENCH), "utf8")).extract.restaurant;
const RECIPE = "Lemon cake\nServes 4\nIngredients\n200 g flour\n2 lemons\nMethod\nMix and bake.";
// Made-up people and test card numbers. Each leaves something behind after one pass.
const LEFT = ["From anna@example.org4111111111111111", "From anna_lee@example.org_ben@example.org", "Guests: anna@example.comben@example.org",
  "anna.lee@example.com-ben.kay@example.com", "GB29NWBK601613319268194111 1111 1111 1111"];
const input = (text, over = {}) => ({ kind: "text", text, url: null, title: null, file: null, capturedAt: "2026-12-18T09:30:00Z", timeZone: "Europe/London", locale: "en_GB", structured: null, ...over });
const refusal = text => {
  const body = structuredClone(bodyFor(input("x"), "recipe", SONNET));
  body.messages[0].content[0].source.data = text;
  return inboxRefusal(body);
};

test("what one pass leaves is taken out too, and restores; a text one pass clears is the very same text", () => {
  let changed = 0;
  for (const line of LEFT) {
    const source = prepareSource(input(`${RECIPE}\n${line}`)), pii = placeholdered(source);
    if (refusal(placeholderedOnce(source).text) === "egress_identifier") changed++;
    assert.equal(refusal(pii.text), null, line);
    assert.equal(refusal(minimalText(source, pii)), null, line);
    for (const v of ["anna", "ben", "4111 1111", "41111111", "GB29"]) assert.equal(pii.text.includes(v), false, `${line}: ${v}`);
    if (!/\d{4}/.test(line)) assert.equal(restore(pii.text, pii.map), source.text);
  }
  assert.ok(changed >= 3, "the examples are real ones");
  for (const d of [...DOCUMENTS, ...HOLDOUT]) {
    const source = prepareSource(input(d.text)), once = tokenise(source.text);
    if (refusal(once.text) === null) assert.equal(placeholdered(source).text, once.text, d.id);
    assert.equal(refusal(placeholdered(source).text), null, d.id);
  }
  // A cut can make a value of what wasn't one: it becomes an ellipsis, never a refused request.
  assert.equal(sendable("Lemon cake\nanna@example.org"), "Lemon cake\n…");
  assert.equal(sendable("Lemon cake"), "Lemon cake");
});

test("the worker reads those imports as V1 did, in both lanes", async () => {
  const w = await workerFixture();
  try {
    for (const line of LEFT) for (const lane of ["instant", "overnight"]) {
      const e = await w.submitText(owner, `${RECIPE}\n${line}\n${lane}`, { lane });
      if (lane === "instant") await w.run(); else { await w.submitNight(); await w.poll(); }
      const row = await w.importRow(e.import_id);
      assert.deepEqual([row.status, row.last_error], ["needs_review", "low_evidence"], `${lane}: ${line}`);
    }
  } finally { await w.db.close(); }
});

// The state the worker of 890d56b02 (before V2) kept for this text: written down from a run of that code, not of this one.
const NIGHT = `${receipt}\nReceipt sent to anna_lee@example.org_ben@example.org and anna@example.org4111111111111111`;
const V1_STATE = { v: 1, task: "receipt", domain: "receipt", bookingKind: null, role: "extract", spentMicroUsd: 0, flags: [], worstMicroUsd: 443, trimmed: false, previous: null, pii: "f3e3ba55601984e5" };
const night = () => {
  const sent = [];
  const client = createModelClient({ mode: "simulated", simulator: body => { sent.push(body); return cannedMessage(body, emptyReply(body.output_config.format.schema)); } });
  return { sent, deps: { adapters: SLICE_ADAPTERS, client, models: HAIKU_FIRST, policy: POLICY } };
};
const result = (payload, model = HAIKU_FIRST.extract) => ({ ok: true, reply: { model, text: JSON.stringify(payload), toolUse: false, stopReason: "end_turn", attempts: [{ model, usage: { inputTokens: 1500, outputTokens: 250 } }] } });

test("a batch submitted before the deploy is read after it, and charged as usual", async () => {
  const { deps } = night();
  const step = await routeOvernight(input(NIGHT), deps);
  // A reply may be longer since 25 December (a long receipt was cut off), so the most a call can cost is more than V1 kept.
  assert.deepEqual({ ...step.state, pii: null }, { ...V1_STATE, pii: null, worstMicroUsd: 1068 });
  assert.notEqual(step.state.pii, V1_STATE.pii, "today's text is another one");
  for (const state of [V1_STATE, step.state]) {
    const done = await resumeOvernight(input(NIGHT), JSON.parse(JSON.stringify(state)), result(DRAFT), deps);
    assert.deepEqual([done.kind, done.result.status, done.result.charge, done.result.extraction.draft.kind], ["done", "extracted", true, "restaurant"]);
  }
  // The reply is restored with the map of what was sent: a placeholder that text never held is dropped, not filled in.
  const named = structuredClone(DRAFT);
  const field = Object.keys(named).find(k => typeof named[k] === "string" && /merchant|name/.test(k));
  assert.ok(field);
  named[field] = "⟦EMAIL_3⟧";
  const old = await resumeOvernight(input(NIGHT), V1_STATE, result(named), deps), today = await resumeOvernight(input(NIGHT), step.state, result(named), deps);
  assert.equal(JSON.stringify(old).includes("anna@example.org"), false);
  assert.notDeepEqual(old.result.extraction, today.result.extraction);
});

test("a second request after such a batch is made from today's text, which may leave", async () => {
  const { deps } = night();
  const next = await resumeOvernight(input(NIGHT), V1_STATE, result({ nonsense: true }), deps);
  assert.deepEqual([next.kind, next.state.role, next.body.model], ["batch", "escalate", SONNET]);
  assert.equal(inboxRefusal(next.body), null);
  assert.equal(JSON.stringify(next.body).includes("ben@example.org"), false);
  const done = await resumeOvernight(input(NIGHT), JSON.parse(JSON.stringify(next.state)), result(DRAFT, SONNET), deps);
  assert.deepEqual([done.result.status, done.result.extraction.model], ["extracted", SONNET]);
});

test("a text that changed since is still refused, whichever way it was sent", async () => {
  const { deps } = night();
  for (const over of [{ text: `${NIGHT} x` }, { knownNames: [receipt.split("\n")[0]] }]) {
    const r = await resumeOvernight(input(NIGHT, over), V1_STATE, result(DRAFT), deps);
    assert.deepEqual([r.kind, r.result.status, r.result.reason, r.result.charge], ["done", "review", "validation_failed", false]);
  }
});
