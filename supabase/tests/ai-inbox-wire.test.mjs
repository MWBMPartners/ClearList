// The inbox's outgoing requests are byte-identical to those it sent before it moved behind the AI boundary
// (docs/clearlist-v2/PLAN.md P3-2). ai-inbox-wire.json holds the SHA-256 of every raw request (method, URL, headers, body
// string) the code of commit 890d56b02 sent for the cases below, taken before supabase/functions/_shared/ai existed:
// every prompt task and content type on each lane, and the router's own requests for the whole made-up corpus.
//
// A deliberate prompt, schema or model change moves these hashes. Then, and only then, rewrite the file with
//   AI_WIRE_UPDATE=1 node --test supabase/tests/ai-inbox-wire.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";
import { DOCUMENTS } from "./gdpr/documents.mjs";
import { HAIKU, manifest, fixture, POLICY, SONNET } from "./inbox-replies.mjs";
import { ALL_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { BATCHES_URL, cannedMessage, createModelClient, emptyReply, messagesBody } from "../functions/_shared/inbox/model.ts";
import { buildPrompt, MAX_OUTPUT_TOKENS, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { routeChange, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { COUNT_TOKENS_URL } from "../functions/parse-receipt/anthropic.ts";

const FILE = new URL("./ai-inbox-wire.json", import.meta.url);
const KEY = "sk-ant-test-wire";
const CTX = { capturedAt: "2026-12-18T10:00:00Z", timeZone: "Europe/London", locale: "en-GB" };
const JPEG = `/9j/${"A".repeat(2000)}`, PDF = `JVBERi0${"A".repeat(1997)}`;

/** A live client whose fetch keeps every raw request and answers with the schema's empty reply (classify: a recipe). */
function wire() {
  const raw = [];
  const fetch = (url, init) => {
    raw.push(JSON.stringify([init.method, url, init.headers, init.body ?? null]));
    if (url === COUNT_TOKENS_URL) return Promise.resolve(Response.json({ input_tokens: 1500 }));
    if (url === BATCHES_URL) return Promise.resolve(Response.json({ id: "msgbatch_wire" }));
    const body = JSON.parse(init.body);
    const words = body.messages[0].content[0].source.data.split(/\s+/).slice(0, 4).join(" ");
    const reply = body.system === SYSTEM_PROMPTS.classify ? { domain: "recipe", booking_kind: "none", sensitive: "none", evidence: words } : emptyReply(body.output_config.format.schema);
    return Promise.resolve(Response.json(cannedMessage(body, reply).message));
  };
  return { client: createModelClient({ mode: "live", apiKey: KEY, fetch }), raw };
}
const deps = client => ({ adapters: ALL_ADAPTERS, client, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY });

/** case -> its raw requests, in order. */
async function requests() {
  const out = {};
  const contents = {
    text: { kind: "text", text: "Lemon cake\nServes 4\n⟦NAME_1⟧ said “bake it”" },
    pdf: { kind: "pdf", base64: PDF }, jpeg: { kind: "image", mime: "image/jpeg", base64: JPEG }, png: { kind: "image", mime: "image/png", base64: "iVBORw0KGgoA" },
  };
  for (const task of Object.keys(SYSTEM_PROMPTS)) for (const [kind, content] of Object.entries(contents)) {
    const { client, raw } = wire();
    for (const [model, fallback] of [[SONNET, true], [SONNET, false], [HAIKU, true]]) {
      const body = messagesBody(buildPrompt(task, content, CTX), SCHEMAS[task], model, MAX_OUTPUT_TOKENS[task], fallback);
      await client.countTokens(body);
      assert.equal((await client.send(body)).ok, true);
      assert.equal((await client.submitBatch([{ customId: "job-1", body }, { customId: "job-2", body }])).ok, true);
    }
    out[`task:${task}:${kind}`] = raw;
  }
  const base = { ...CTX, structured: null };
  const inputs = DOCUMENTS.map(d => [d.id, { ...base, kind: "text", text: d.text, url: d.url ?? null, title: d.title ?? null, file: null }]);
  for (const i of manifest.items) inputs.push([`fixture-${i.id}`, await fixture(i.id)]);
  for (const [id, input] of inputs) {
    const { client, raw } = wire();
    await routeImport(input, deps(client));
    await routeImport({ ...input, kind: "file", text: null, file: { mime: "image/jpeg", pages: null, base64: JPEG } }, deps(client));
    await routeImport({ ...input, kind: "file", text: null, file: { mime: "application/pdf", pages: 2, base64: PDF } }, deps(client));
    await routeChange(input, deps(client));
    const step = await routeOvernight(input, deps(client));
    if (step.kind === "batch") await client.submitBatch([{ customId: "job-1", body: step.body }]);
    out[`doc:${id}`] = raw;
  }
  return out;
}

test("every inbox request is byte for byte the one sent before the AI boundary existed", async () => {
  const sent = await requests();
  const now = Object.fromEntries(Object.entries(sent).map(([k, raw]) => [k, { requests: raw.length, sha256: createHash("sha256").update(raw.join("\n")).digest("hex") }]));
  if (process.env.AI_WIRE_UPDATE === "1") await writeFile(FILE, `${JSON.stringify(now, null, 1)}\n`);
  const golden = JSON.parse(await readFile(FILE, "utf8"));
  assert.deepEqual(now, golden);
  const all = Object.values(sent).flat().map(r => JSON.parse(r));
  // The cases reach every kind of request the inbox makes.
  for (const url of ["https://api.anthropic.com/v1/messages", "https://api.anthropic.com/v1/messages/count_tokens", "https://api.anthropic.com/v1/messages/batches"]) {
    assert.ok(all.filter(r => r[1] === url).length > 100, url);
  }
});
