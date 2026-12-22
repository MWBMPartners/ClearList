// What a reading keeps when its own proposal can't be made (_shared/inbox/adapters/kept-lines.ts): a line for a list the
// person picks, which every released app shows and can dismiss. The pure lines, then the worker on simulated replies.
import assert from "node:assert/strict";
import { test } from "node:test";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { cannedMessage, emptyReply } from "../functions/_shared/inbox/model.ts";
import { ALL_ADAPTERS, proposeKeptLines, receiptAdapter } from "../functions/_shared/inbox/adapters/index.ts";
import { allocateIds } from "../functions/_shared/inbox/policy.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { fileItem, owner, workerFixture } from "./inbox-worker-harness.mjs";
import "./inbox-test-ref-key.mjs";

const checked = (totals) => ({ level: "partial", abstained: [], issues: [], checks: totals ? { totals } : {}, flags: [] });
const lines = (domain, draft, totals) => proposeKeptLines(domain, draft, checked(totals))?.payload.items.map((i) => i.name) ?? null;
const receipt = (over = {}) => ({ merchant: null, purchased_on: null, currency: null, total_minor: null, savings_minor: null, items: [], ...over });
const invoice = (over = {}) => ({ supplier: "Northwind Utilities", reference: null, issued_on: null, due_on: null, currency: "GBP", total_minor: 12040, amount_due_minor: null, status: "due", ...over });
const link = (over = {}) => ({ kind: "link", url: null, title: null, description: null, place: null, ...over });
const item = (name) => ({ name, quantity: null, total_minor: 100 });

test("only what was read becomes a line: a title, a shop, a total with its currency", () => {
  assert.deepEqual(lines("link", link({ title: "Ten walks near Bath" })), ["Ten walks near Bath"]);
  assert.deepEqual(lines("link", link({ kind: "place", place: { name: "Casa Lumen", address: null, city: null, country: null } })), ["Casa Lumen"]);
  assert.deepEqual(lines("receipt", receipt({ purchased_on: "2026-12-20", currency: "GBP", total_minor: 2340 }), "unchecked"), ["Receipt, £23.40"]);
  assert.deepEqual(lines("receipt", receipt({ merchant: "Harbour Stores", currency: "JPY", total_minor: 4953 }), "ok"), ["Harbour Stores, JP¥4,953"]);
  assert.deepEqual(lines("receipt", receipt({ merchant: "Harbour Stores" })), ["Harbour Stores"], "no total: the shop alone");
  assert.deepEqual(lines("receipt", receipt({ merchant: "Harbour Stores", currency: "GBP", total_minor: 2340 }), "mismatch"), ["Harbour Stores"], "a total that failed its check is left out");
  assert.deepEqual(lines("receipt", receipt({ purchased_on: "2026-12-20", items: [item("Milk"), item("Bread"), item("Milk")] })), ["Milk", "Bread"]);
  assert.deepEqual(lines("invoice", invoice()), ["Northwind Utilities, £120.40"]);
  assert.deepEqual(lines("invoice", invoice({ amount_due_minor: 6000 })), ["Northwind Utilities, £60.00"], "what is left to pay");
  assert.deepEqual(lines("recipe", { title: "Leek soup", servings: null, ingredients: ["2 leeks"], steps: [] }), ["Leek soup"]);
  assert.deepEqual(lines("booking", { bookings: [{ title: "Skylark 214" }, { title: null }] }), ["Skylark 214"]);
});

test("nothing a person would know it by: no line", () => {
  assert.equal(lines("link", link({ description: "A page" })), null);
  assert.equal(lines("receipt", receipt({ purchased_on: "2026-12-20" })), null);
  assert.equal(lines("receipt", receipt({ currency: "GBP", total_minor: 2340 }), "mismatch"), null);
  assert.equal(lines("booking", { bookings: [{ title: null }] }), null);
  assert.equal(lines("shopping_list", { title: "Shopping", items: [] }), null);
});

test("every line fits the action's contract, however long or many", () => {
  const long = "\u{1F9ED}".repeat(500);
  for (const [domain, draft] of [
    ["link", link({ title: long })], ["receipt", receipt({ merchant: long, currency: "GBP", total_minor: 1 })],
    ["receipt", receipt({ items: Array.from({ length: 200 }, (_, i) => item(`Thing ${i}`)) })],
  ]) {
    const made = allocateIds(proposeKeptLines(domain, draft, checked()), () => crypto.randomUUID());
    assert.equal(made.ok, true, JSON.stringify(made.body));
    assert.equal(validateActionPayload("list.add_items", made.value.payload).ok, true);
  }
});

// ---------------------------------------------------------------- the worker

/** Answers every one-pass read with [domain]'s [draft], as a model that read a picture would. */
const reads = (domain, draft, over = {}) => (body) => body.output_config.format.schema === SCHEMAS.combined
  ? cannedMessage(body, { ...emptyReply(SCHEMAS.combined), domain, booking_kind: "none", sensitive: "none", [domain]: { ...emptyReply(SCHEMAS[domain]), ...draft }, ...over })
  : cannedMessage(body, emptyReply(body.output_config.format.schema));
const total = { date: { value: "2026-12-17", quote: "17/12/2026" }, currency: "GBP", total: { amount: 23.4, quote: "TOTAL £23.40" }, kind: "shop" };

/** Runs one shared picture through the worker; [then] reads the result. */
async function picture(simulator, then, options = {}) {
  const w = await workerFixture({ simulator, ...options });
  try {
    if (options.autoFile) await w.enable("auto_file");
    const bytes = "\xff\xd8\xff a photo";
    const e = await w.submitItem(owner, fileItem(bytes, { declared_mime: "image/jpeg", name: "IMG_0001.JPG" }));
    await w.putObject(e, bytes, "image/jpeg");
    await w.run({ ...(options.autoFile ? { thresholdMet: true } : {}), ...options.deps });
    await then(w, e.import_id, await w.actions(e.import_id));
  } finally { await w.db.close(); }
}

for (const [name, domain, draft, line] of [
  ["a link read from a picture: a title and no address", "link", { kind: "link", title: "Ten walks near Bath" }, "Ten walks near Bath"],
  ["a receipt with a total, no shop and no items", "receipt", total, "Receipt, £23.40"],
]) {
  test(`${name}: one line for a list the person picks, never filed by itself, and it can be dismissed`, () => picture(reads(domain, draft), async (w, id, acts) => {
    assert.deepEqual(acts.map((a) => [a.kind, a.state, a.policy]), [["list.add_items", "proposed", "review"]], "every gate for filing by itself is open");
    assert.deepEqual(acts[0].payload.items, [{ name: line }]);
    assert.equal(acts[0].payload.list_hint, undefined, "no list is guessed");
    assert.ok(acts[0].match.policy_reasons.includes("list_needs_target"));
    assert.equal(acts[0].question, null);
    const row = await w.importRow(id);
    assert.deepEqual([row.status, row.domain], ["needs_review", domain]);
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM inbox_entities")).rows[0].n, 0, "it is not recorded as the receipt itself");
    const r = await w.call(owner, "inbox_decide", { p_action: acts[0].id, p_decision: "dismiss", p_version: acts[0].version });
    assert.equal(r.ok, true, r.message);
    assert.deepEqual([(await w.importRow(id)).status, (await w.call(owner, "inbox_state")).data.unresolved], ["dismissed", 0]);
  }, { autoFile: true }));
}

test("a whole receipt keeps its own proposal; one the contract refuses falls back to what was read", async () => {
  const whole = reads("receipt", { ...total, merchant: "Harbour Stores" });
  await picture(whole, async (w, id, acts) => assert.deepEqual(acts.map((a) => a.kind), ["receipt.create"]));
  const broken = { ...receiptAdapter, proposeAll: (d, i) => receiptAdapter.proposeAll(d, i).map((a) => ({ ...a, payload: { ...a.payload, merchant: "x".repeat(201) } })) };
  await picture(whole, async (w, id, acts) => {
    assert.deepEqual(acts.map((a) => [a.kind, a.policy, a.payload.items]), [["list.add_items", "review", [{ name: "Harbour Stores, £23.40" }]]]);
    assert.ok(acts[0].match.policy_reasons.includes("invalid_payload"));
  }, { deps: { adapters: { ...ALL_ADAPTERS, receipt: broken } } });
});

test("sensitive pictures and unreadable ones still propose nothing", async () => {
  await picture(reads("receipt", total, { sensitive: "health" }), async (w, id, acts) => {
    assert.deepEqual(acts, []);
    assert.deepEqual([(await w.importRow(id)).status, (await w.importRow(id)).last_error], ["needs_review", "sensitive"]);
  });
  await picture(reads("receipt", { kind: "shop" }), async (w, id, acts) => {
    assert.deepEqual(acts, []);
    assert.deepEqual([(await w.importRow(id)).status, (await w.importRow(id)).last_error], ["needs_review", "low_evidence"]);
  });
});

test("a rerun after a crash keeps the line, its id and one charge", async () => {
  const w = await workerFixture({ simulator: reads("link", { kind: "link", title: "Ten walks near Bath" }) });
  try {
    const bytes = "\xff\xd8\xff a photo";
    const e = await w.submitItem(owner, fileItem(bytes, { declared_mime: "image/jpeg" }));
    await w.putObject(e, bytes, "image/jpeg");
    const real = w.store.complete.bind(w.store);
    w.store.complete = async () => { throw new Error("crash"); };
    await w.run();
    const [before] = await w.actions(e.import_id);
    w.store.complete = real;
    await w.ready(e.import_id);
    await w.run();
    const after = await w.actions(e.import_id);
    assert.deepEqual(after.map((a) => [a.id, a.payload]), [[before.id, before.payload]]);
    assert.equal(w.model.sends.length, 1);
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});
