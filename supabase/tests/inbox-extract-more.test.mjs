// Smart Inbox, the remaining domains (S2-09; docs/universal-inbox/PLAN.md §7 and §8, BRIEF §3 "Domain adapters"): the
// shopping-list and invoice schemas, receipt adjustments and the service-charge totals the benchmark asked for, place
// categories, guided one-pass classification, the new Actions v1 kinds (expense.create, bill.draft_split, list.add_items)
// with their SQL twin, and typed drafts (stored behind a flag, never applied). Every model reply here is simulated: no
// network, no key.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { EXTRACT_DOMAINS, MORE_DOMAINS, policyDomainOf, SLICE_DOMAINS } from "../functions/_shared/inbox/adapter.ts";
import { SLICE_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { classifyByRules, readClassification, ruleGuess } from "../functions/_shared/inbox/classify.ts";
import {
  ACTION_KINDS, DOMAIN_ACTION_KINDS, MAX_BILL_MINOR, REVIEW_ONLY_ACTION_KINDS, TYPED_DRAFT_FLAGS, TYPED_DRAFT_KINDS, validateActionPayload,
  validateTypedDraft,
} from "../functions/_shared/inbox/contract.ts";
import { laneCeilingMicroUsd, worstCaseMicroUsd } from "../functions/_shared/inbox/cost.ts";
import { cannedMessage, combinedReply, createModelClient, emptyReply } from "../functions/_shared/inbox/model.ts";
import { decide, fromRoute } from "../functions/_shared/inbox/policy.ts";
import { guidedTask, leastOutputTokens, MAX_OUTPUT_TOKENS, prepareSource, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { resumeOvernight, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { parseReply, SCHEMAS, totalsAddUp, validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { DOMAINS_SERVICE_RPCS, DOMAINS_TABLES, inboxDeviceFixture, owner, queueFixture, textItem } from "./inbox-fixture.mjs";

const BENCH = new URL("../bench/fixtures/", import.meta.url);
const benchReplies = JSON.parse(await readFile(new URL("replies.json", BENCH), "utf8"));
const vectors = JSON.parse(await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"));
const POLICY = { taskCeilingPence: 2.5, usdPerGbp: 1.25 };
const SONNET = "claude-sonnet-5-6";
const MODELS = { classify: SONNET, extract: SONNET, escalate: null };
const OPEN_GATES = { consent: true, quota: "ok", autoFile: true, flagsOn: ["auto_file"], thresholdMet: true, match: null, duplicate: false };
const U = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

const input = (text, over = {}) => ({ kind: "text", text, url: null, title: null, file: null, capturedAt: "2026-12-18T09:30:00Z",
  timeZone: "Europe/London", locale: "en_GB", structured: null, ...over });
const ctxOf = (text) => ({ haystack: prepareSource(input(text)).evidence, locale: "en_GB", capturedDay: "2026-12-18", url: null, flags: [] });
const restaurantText = await readFile(new URL("restaurant-receipt.txt", BENCH), "utf8");
const restaurantReply = benchReplies.extract.restaurant;
const restaurantClass = benchReplies.classify.restaurant;
const clone = (v) => structuredClone(v);

/** A simulated client answering each task from `byTask` (a payload or a function of the body), counting the tasks sent. */
function simulated(byTask) {
  const tasks = [];
  const client = createModelClient({ mode: "simulated", simulator: (body) => {
    const task = Object.keys(SYSTEM_PROMPTS).find((k) => SYSTEM_PROMPTS[k] === body.system);
    tasks.push(task);
    const answer = typeof byTask[task] === "function" ? byTask[task](body) : byTask[task];
    return cannedMessage(body, answer ?? emptyReply(body.output_config.format.schema));
  } });
  return { client, tasks };
}
/** Answers a classification, a guided or file one-pass read, and the domain's own extraction from two replies. */
const fromReplies = (classification, draft, domain) => (task) =>
  task === "classify" ? classification : task.startsWith("combined") ? combinedReply(classification, draft, task) : task === domain ? draft : undefined;
const allTasks = (classification, draft, domain) => Object.fromEntries(Object.keys(SYSTEM_PROMPTS).map((t) => [t, fromReplies(classification, draft, domain)(t)]));
const deps = (client, over = {}) => ({ adapters: SLICE_ADAPTERS, client, models: MODELS, policy: POLICY, ...over });

// ---------------------------------------------------------------- schemas

test("schemas: the new ones are closed and typed; the classifier names every domain; a file's one pass keeps the slice's four objects and a guided pass one", () => {
  const walk = (s, path) => {
    if (s.anyOf) return s.anyOf.forEach((x, i) => walk(x, `${path}|${i}`));
    if (s.type === "object") {
      assert.equal(s.additionalProperties, false, path);
      assert.deepEqual([...s.required].sort(), Object.keys(s.properties).sort(), `${path}: the model is asked for every key`);
      for (const [k, v] of Object.entries(s.properties)) walk(v, `${path}.${k}`);
    } else if (s.type === "array") walk(s.items, `${path}[]`);
    else assert.ok(["string", "number", "integer", "null"].includes(s.type), path);
  };
  for (const task of ["shopping_list", "invoice", ...EXTRACT_DOMAINS.map(guidedTask)]) walk(SCHEMAS[task], task);
  assert.deepEqual(SCHEMAS.classify.properties.domain.enum, [...EXTRACT_DOMAINS, "unknown"]);
  assert.deepEqual(MORE_DOMAINS, ["shopping_list", "invoice"]);
  const CLASS = ["domain", "booking_kind", "sensitive"];
  assert.deepEqual(Object.keys(SCHEMAS.combined.properties), [...CLASS, ...SLICE_DOMAINS], "a shopping list or an invoice is read by a second call");
  for (const d of EXTRACT_DOMAINS) {
    const t = guidedTask(d);
    assert.deepEqual(Object.keys(SCHEMAS[t].properties), [...CLASS, d], t);
    assert.deepEqual(SCHEMAS[t].properties[d].anyOf, [SCHEMAS[d], { type: "null" }], t);
    assert.equal(MAX_OUTPUT_TOKENS[t], MAX_OUTPUT_TOKENS[d], t);
    for (const other of EXTRACT_DOMAINS.filter((o) => o !== d)) assert.ok(!SYSTEM_PROMPTS[t].includes(`\n${other}:\n`), `${t} carries only ${d}'s fields`);
  }
  // The receipt asks for a kind and its adjustments; a reply written to the earlier schema, without them, still conforms.
  assert.deepEqual(SCHEMAS.receipt.properties.kind.enum, ["shop", "restaurant"]);
  const v2 = clone(restaurantReply);
  delete v2.kind; delete v2.adjustments;
  assert.equal(parseReply("receipt", JSON.stringify(v2)).ok, true);
  assert.deepEqual(parseReply("receipt", JSON.stringify({ ...v2, adjustments: [{ kind: "cashback", amount: 1, quote: "x" }] })).issue, { code: "shape", path: "$.adjustments[0].kind" });
  assert.deepEqual(parseReply("receipt", JSON.stringify({ ...v2, adjustments: [{ kind: "tip", amount: 1, quote: "x", note: "y" }] })).issue,
    { code: "unexpected_field", path: "$.adjustments[0].note" });
  assert.deepEqual(parseReply("receipt", JSON.stringify({ ...v2, kind: "cafe" })).issue, { code: "shape", path: "$.kind" });
});

// ---------------------------------------------------------------- receipt totals with adjustments (benchmark finding 2)

test("service-charge totals: the bench's restaurant bill adds up with its service charge, is a restaurant bill, and goes to review as a split, not for summing wrong", async () => {
  const v = validateDraft("receipt", clone(restaurantReply), ctxOf(restaurantText));
  assert.equal(v.validation.checks.totals, "ok");
  assert.equal(v.validation.level, "verified");
  assert.deepEqual([v.draft.kind, v.draft.adjustments, v.draft.total_minor], ["restaurant", [{ kind: "service", amount_minor: 480 }], 5280]);
  assert.equal(v.evidence["adjustments[0].amount_minor"].quote, "Service charge (10%) 4.80");
  // Before S2-09 the same bill, with no adjustment read, failed the totals check.
  const before = clone(restaurantReply);
  delete before.adjustments; delete before.kind;
  const old = validateDraft("receipt", before, ctxOf(restaurantText));
  assert.equal(old.validation.checks.totals, "mismatch");
  assert.deepEqual(old.validation.issues, [{ code: "totals_mismatch", path: "total_minor" }]);
  assert.equal("kind" in old.draft || "adjustments" in old.draft, false, "a v2 reply's draft is unchanged");

  // Through the router and the policy, with every auto-filing gate open: review, as a split, with nothing flagged.
  const { client } = simulated(allTasks(restaurantClass, restaurantReply, "receipt"));
  const route = await routeImport(input(restaurantText), deps(client));
  assert.deepEqual([route.status, route.domain, route.extraction.draft.kind], ["extracted", "receipt", "restaurant"]);
  assert.equal(policyDomainOf(route.domain, route.extraction.draft), "restaurant_split");
  const d = decide({ ...fromRoute(route), domain: policyDomainOf(route.domain, route.extraction.draft), action: null, ...OPEN_GATES });
  assert.deepEqual([d.status, d.policy, d.reasons], ["needs_review", "review", ["split"]]);
  assert.deepEqual(d.fieldFlags, []);
  // A shop's receipt keeps its own domain.
  assert.equal(policyDomainOf("receipt", { ...v.draft, kind: "shop" }), "receipt");
  assert.equal(policyDomainOf("receipt", old.draft), "receipt");
});

const CAFE = `Harbour Cafe
Date: 02/12/2026
Flat white 3.40
Croissant 2.80
Subtotal 6.20
Tip 1.00
Bag charge 0.10
Discount -0.50
Rounding -0.02
VAT included 1.03
TOTAL £6.78`;
const cafe = (adjustments, over = {}) => ({
  merchant: "Harbour Cafe", date: { value: "2026-12-02", quote: "Date: 02/12/2026" }, currency: "GBP", total: { amount: 6.78, quote: "TOTAL £6.78" },
  savings: { amount: null, quote: "" },
  items: [{ name: "Flat white", quantity: null, amount: 3.4, quote: "Flat white 3.40" }, { name: "Croissant", quantity: null, amount: 2.8, quote: "Croissant 2.80" }],
  kind: "shop", adjustments, ...over,
});
const ALL = [
  { kind: "tip", amount: 1, quote: "Tip 1.00" }, { kind: "fee", amount: 0.1, quote: "Bag charge 0.10" },
  { kind: "discount", amount: 0.5, quote: "Discount -0.50" }, { kind: "rounding", amount: -0.02, quote: "Rounding -0.02" },
  { kind: "tax_included", amount: 1.03, quote: "VAT included 1.03" },
];

test("adjustment lines: a tip, a fee, a discount and a rounding count only as printed; tax inside the prices doesn't; a total line can't pass as a service charge", () => {
  const ok = validateDraft("receipt", cafe(ALL), ctxOf(CAFE));
  assert.equal(ok.validation.checks.totals, "ok");
  assert.deepEqual(ok.draft.adjustments, [{ kind: "tip", amount_minor: 100 }, { kind: "fee", amount_minor: 10 }, { kind: "discount", amount_minor: 50 },
    { kind: "rounding", amount_minor: -2 }, { kind: "tax_included", amount_minor: 103 }]);
  assert.equal(ok.draft.kind, "restaurant", "a printed tip makes it a restaurant bill, whatever the model said");

  const without = (i) => ALL.filter((_, k) => k !== i);
  const check = (adjustments, totals, abstained, label) => {
    const v = validateDraft("receipt", cafe(adjustments), ctxOf(CAFE));
    assert.equal(v.validation.checks.totals, totals, label);
    assert.deepEqual(v.validation.abstained.filter((a) => a.path === "adjustments").map((a) => a.reason), abstained, label);
  };
  check(without(0), "mismatch", [], "a missing tip");
  check([...without(4), { kind: "tax_added", amount: 1.03, quote: "VAT included 1.03" }], "mismatch", [], "tax inside the prices read as added");
  check([...without(3), { kind: "rounding", amount: 0.02, quote: "Rounding -0.02" }], "mismatch", ["inconsistent"], "a rounding read without its minus");
  check([...without(3), { kind: "rounding", amount: -0.02, quote: "Rounding 0.02" }], "mismatch", ["no_evidence"], "a minus the line doesn't print");
  check([...without(0), { kind: "tip", amount: -1, quote: "Tip 1.00" }], "mismatch", ["invalid"], "a negative tip");
  // A line without evidence is dropped, not counted: the printed lines still add up.
  check([...ALL, { kind: "service", amount: 6.78, quote: "TOTAL £6.78" }], "ok", ["inconsistent"], "the total line as a service charge");
  check([...ALL, { kind: "fee", amount: 0.3, quote: "Bag charge 0.10" }], "ok", ["inconsistent"], "an amount its line doesn't print");
  check([...ALL, { kind: "fee", amount: 0.3, quote: "Delivery 0.30" }], "ok", ["no_evidence"], "a line the receipt doesn't print");
  check([...without(3), { kind: "rounding", amount: -1.5, quote: "Rounding -0.02" }], "mismatch", ["inconsistent"], "a rounding its line doesn't print");
  const ROUND = CAFE.replace("Rounding -0.02", "Rounding -1.50").replace("TOTAL £6.78", "TOTAL £5.30");
  const v = validateDraft("receipt", cafe([...without(3), { kind: "rounding", amount: -1.5, quote: "Rounding -1.50" }], { total: { amount: 5.3, quote: "TOTAL £5.30" } }), ctxOf(ROUND));
  assert.deepEqual(v.validation.abstained, [{ path: "adjustments", reason: "out_of_range" }], "a rounding is under one major unit");
  // A discount given both as savings and as a discount line counts once.
  const twice = validateDraft("receipt", cafe(ALL, { savings: { amount: 0.5, quote: "Discount -0.50" } }), ctxOf(CAFE));
  assert.equal(twice.validation.checks.totals, "ok");
  // More than ten adjustment lines is too many.
  assert.ok(validateDraft("receipt", cafe(Array(11).fill(ALL[0])), ctxOf(CAFE)).validation.issues.some((i) => i.code === "too_many" && i.path === "adjustments"));

  // A sales tax added on top (US style), and the rule itself.
  const US = "Corner Diner\nDate: 12/02/2026\nBurger 10.00\nSales tax 0.80\nTOTAL $10.80";
  const us = { merchant: "Corner Diner", date: { value: "2026-12-02", quote: "Date: 12/02/2026" }, currency: "USD", total: { amount: 10.8, quote: "TOTAL $10.80" },
    savings: { amount: null, quote: "" }, items: [{ name: "Burger", quantity: null, amount: 10, quote: "Burger 10.00" }],
    adjustments: [{ kind: "tax_added", amount: 0.8, quote: "Sales tax 0.80" }], kind: "restaurant" };
  const usCtx = { ...ctxOf(US), locale: "en_US" };
  assert.equal(validateDraft("receipt", us, usCtx).validation.checks.totals, "ok");
  assert.equal(validateDraft("receipt", { ...us, adjustments: [{ ...us.adjustments[0], kind: "tax_included" }] }, usCtx).validation.checks.totals, "mismatch");
  assert.equal(totalsAddUp(1000, [{ total_minor: 900 }], null, [{ kind: "service", amount_minor: 90 }, { kind: "rounding", amount_minor: 10 }]), true);
  assert.equal(totalsAddUp(1000, [{ total_minor: 1100 }], 100, [{ kind: "discount", amount_minor: 100 }]), true, "savings and a discount line: once");
  assert.equal(totalsAddUp(1000, [{ total_minor: 1200 }], 100, [{ kind: "discount", amount_minor: 100 }]), true, "savings and a separate discount: both");
  assert.equal(totalsAddUp(1000, [{ total_minor: 1000 }], null, [{ kind: "tax_included", amount_minor: 167 }]), true);
  assert.equal(totalsAddUp(1000, [{ total_minor: 1000 }], null, [{ kind: "tax_added", amount_minor: 167 }]), false);
});

// ---------------------------------------------------------------- shopping lists, invoices and places

test("shopping lists: names as printed, each once; a quantity or a unit only on the item's own printed line; an invented item is dropped", () => {
  const LIST = "Shopping\nmilk\neggs x12\nflour 1.5 kg\nMilk\nbananas";
  const reply = { title: "Shopping", items: [
    { name: "milk", quantity: null, unit: "", quote: "milk" }, { name: "eggs", quantity: 12, unit: "", quote: "eggs x12" },
    { name: "flour", quantity: 1.5, unit: "kg", quote: "flour 1.5 kg" }, { name: "Milk", quantity: null, unit: "", quote: "Milk" },
    { name: "bananas", quantity: 6, unit: "bunch", quote: "bananas" }, { name: "chocolate", quantity: null, unit: "", quote: "chocolate" },
  ] };
  const v = validateDraft("shopping_list", reply, ctxOf(LIST));
  assert.deepEqual(v.draft, { title: "Shopping", items: [
    { name: "milk", quantity: null, unit: null }, { name: "eggs", quantity: 12, unit: null }, { name: "flour", quantity: 1.5, unit: "kg" },
    { name: "bananas", quantity: null, unit: null },
  ] });
  assert.deepEqual(v.validation.abstained, [
    { path: "items[3].quantity", reason: "inconsistent" }, { path: "items[3].unit", reason: "inconsistent" }, { path: "items", reason: "no_evidence" },
  ]);
  assert.equal(v.validation.level, "partial");
  // A quantity on another item's line doesn't count, and the list's limit holds.
  assert.equal(validateDraft("shopping_list", { title: "", items: [{ name: "milk", quantity: 12, unit: "", quote: "eggs x12" }] }, ctxOf(LIST)).draft.items[0].quantity, null);
  const many = { title: "", items: Array.from({ length: 101 }, () => ({ name: "milk", quantity: null, unit: "", quote: "milk" })) };
  assert.ok(validateDraft("shopping_list", many, ctxOf(LIST)).validation.issues.some((i) => i.code === "too_many"));
  assert.equal(validateDraft("shopping_list", { title: "", items: [] }, ctxOf(LIST)).draft, null, "nothing to buy is no draft");
});

const INVOICE = `Brightwater Plumbing Ltd
INVOICE
Invoice number: BW-2291
Invoice date: 01/12/2026
Due date: 31/12/2026
Total: £180.00
Amount due: £180.00`;
const invoiceReply = (over = {}) => ({
  supplier: "Brightwater Plumbing Ltd", reference: "BW-2291", issued: { value: "2026-12-01", quote: "Invoice date: 01/12/2026" },
  due: { value: "2026-12-31", quote: "Due date: 31/12/2026" }, currency: "GBP", total: { amount: 180, quote: "Total: £180.00" },
  amount_due: { amount: 180, quote: "Amount due: £180.00" }, status: "due", status_quote: "", ...over,
});

test("invoices: every field on evidence; paid only on a printed paid line with nothing left to pay; due needs an amount to pay or a due date", () => {
  const due = validateDraft("invoice", invoiceReply(), ctxOf(INVOICE));
  assert.deepEqual(due.draft, { supplier: "Brightwater Plumbing Ltd", reference: "BW-2291", issued_on: "2026-12-01", due_on: "2026-12-31", currency: "GBP",
    total_minor: 18000, amount_due_minor: 18000, status: "due" });
  assert.equal(due.validation.level, "verified");

  const PAID = INVOICE.replace("Amount due: £180.00", "Amount due: £0.00\nPaid in full on 03/12/2026, thank you");
  const paid = validateDraft("invoice", invoiceReply({ amount_due: { amount: 0, quote: "Amount due: £0.00" }, status: "paid", status_quote: "Paid in full on 03/12/2026, thank you" }), ctxOf(PAID));
  assert.equal(paid.draft.status, "paid");
  const status = (reply, text = INVOICE) => { const v = validateDraft("invoice", reply, ctxOf(text)); return [v.draft?.status, v.validation.abstained.filter((a) => a.path === "status").map((a) => a.reason)]; };
  assert.deepEqual(status(invoiceReply({ status: "paid", status_quote: "Amount due: £180.00" })), ["unknown", ["inconsistent"]], "a line that doesn't say paid");
  assert.deepEqual(status(invoiceReply({ status: "paid", status_quote: "Paid in full on 03/12/2026, thank you" })), ["unknown", ["no_evidence"]], "a paid line not printed");
  const TOBE = INVOICE.replace("Amount due: £180.00", "Amount to be paid by 31/12/2026");
  assert.deepEqual(status(invoiceReply({ amount_due: { amount: null, quote: "" }, status: "paid", status_quote: "Amount to be paid by 31/12/2026" }), TOBE),
    ["unknown", ["inconsistent"]], "to be paid is not paid");
  const DEPOSIT = `${INVOICE}\nDeposit paid on 03/12/2026`;
  assert.deepEqual(status(invoiceReply({ status: "paid", status_quote: "Deposit paid on 03/12/2026" }), DEPOSIT), ["unknown", ["inconsistent"]],
    "paid with £180.00 still due is not paid");
  assert.deepEqual(status(invoiceReply({ due: { value: "", quote: "" }, amount_due: { amount: null, quote: "" } })), ["unknown", ["no_evidence"]], "due with nothing to pay or date");
  // An invented supplier, number or amount is dropped; with no supplier there is no draft.
  const invented = validateDraft("invoice", invoiceReply({ supplier: "Aqua Fix Ltd", reference: "ZZ-1", total: { amount: 250, quote: "Total: £180.00" } }), ctxOf(INVOICE));
  assert.equal(invented.draft, null);
  assert.deepEqual(invented.validation.abstained.map((a) => [a.path, a.reason]).slice(0, 3),
    [["supplier", "no_evidence"], ["reference", "no_evidence"], ["total_minor", "inconsistent"]]);
});

test("places: a category is kept only with the place it describes", async () => {
  const PAGE = "Casa Lumen\nA small Italian restaurant by the harbour.\n12 Quay Street, Brightside";
  const reply = (over = {}) => ({ kind: "place", title: "Casa Lumen", description: "", place: { name: "Casa Lumen", address: "12 Quay Street", city: "Brightside", country: "", category: "restaurant" }, ...over });
  assert.equal(validateDraft("link", reply(), ctxOf(PAGE)).draft.place.category, "restaurant");
  const v2 = reply();
  delete v2.place.category;
  assert.equal("category" in validateDraft("link", v2, ctxOf(PAGE)).draft.place, false, "a reply to the earlier schema has no category");
  assert.equal(validateDraft("link", reply({ kind: "link", place: { name: "", address: "", city: "", country: "", category: "museum" } }), ctxOf(PAGE)).draft.place, null);
  assert.deepEqual(validateDraft("link", reply({ place: { ...reply().place, category: "nightclub" } }), ctxOf(PAGE)).validation.issues, [{ code: "shape", path: "$.place.category" }]);
});

// ---------------------------------------------------------------- one-pass classification (benchmark finding 3)

test("one pass: a text the rules guessed is classified and extracted in one call, for less than two, within both ceilings", async () => {
  assert.equal(classifyByRules(input(restaurantText), prepareSource(input(restaurantText))), null, "the rules can't settle it");
  assert.equal(ruleGuess(prepareSource(input(restaurantText))), "receipt");
  const one = simulated(allTasks(restaurantClass, restaurantReply, "receipt"));
  const r = await routeImport(input(restaurantText), deps(one.client));
  assert.deepEqual(one.tasks, ["combined_receipt"]);
  assert.deepEqual(r.calls.map((c) => [c.task, c.role, c.outcome]), [["combined_receipt", "extract", "ok"]]);
  assert.deepEqual([r.status, r.reason, r.domain, r.charge], ["extracted", "extracted", "receipt", true]);
  // The router as before S2-09: a classifying call, then the receipt's prompt. Same draft, one more call, more money.
  const two = simulated(allTasks(restaurantClass, restaurantReply, "receipt"));
  const before = await routeImport(input(restaurantText), deps(two.client, { onePass: false }));
  assert.deepEqual(two.tasks, ["classify", "receipt"]);
  assert.deepEqual(before.extraction.draft, r.extraction.draft);
  assert.ok(r.costMicroUsd < before.costMicroUsd, `${r.costMicroUsd} < ${before.costMicroUsd}`);
  // Its worst case fits the instant ceiling (2.5p) and, batched, the overnight one (1.25p).
  const max = leastOutputTokens("combined_receipt");
  assert.ok(r.costMicroUsd <= laneCeilingMicroUsd(POLICY, "instant"));
  assert.ok(worstCaseMicroUsd({ model: SONNET, mode: "batch", inputTokens: r.calls[0].inputTokens, maxTokens: max, fallback: false }) <= laneCeilingMicroUsd(POLICY, "overnight"));

  // Overnight: one batch request, no standard classifying call before it, read back as the same draft.
  const night = simulated(allTasks(restaurantClass, restaurantReply, "receipt"));
  const step = await routeOvernight(input(restaurantText), deps(night.client));
  assert.equal(step.kind, "batch");
  assert.deepEqual([step.state.task, step.calls.length, step.body.system === SYSTEM_PROMPTS.combined_receipt], ["combined_receipt", 0, true]);
  assert.ok(step.state.worstMicroUsd <= laneCeilingMicroUsd(POLICY, "overnight"));
  const result = { ok: true, reply: { model: SONNET, text: JSON.stringify(combinedReply(restaurantClass, restaurantReply, "combined_receipt")), toolUse: false,
    stopReason: "end_turn", attempts: [{ model: SONNET, usage: { inputTokens: 1500, outputTokens: 250 } }] } };
  const done = await resumeOvernight(input(restaurantText), step.state, result, deps(night.client));
  assert.equal(done.kind, "done");
  assert.deepEqual([done.result.status, done.result.domain, done.result.extraction.draft.kind, done.result.calls[0].mode], ["extracted", "receipt", "restaurant", "batch"]);
});

test("one pass falls back: another domain is read by its own prompt; no guess or a tie classifies an excerpt first; a text too long for one pass is classified, then trimmed", async () => {
  // The model names another domain than the rules guessed: a second call reads it with that domain's prompt.
  const other = simulated({ combined_receipt: combinedReply({ domain: "recipe", booking_kind: "none", sensitive: "none" }, null, "combined_receipt") });
  const r = await routeImport(input(restaurantText), deps(other.client));
  assert.deepEqual(other.tasks, ["combined_receipt", "recipe"]);
  assert.deepEqual([r.status, r.reason, r.charge], ["review", "low_evidence", false]);
  // Unknown or sensitive in one pass: nothing is kept and nothing charged.
  for (const [sensitive, reason] of [["none", "unknown_domain"], ["bank", "sensitive"]]) {
    const c = simulated({ combined_receipt: combinedReply({ domain: sensitive === "none" ? "unknown" : "receipt", sensitive }, restaurantReply, "combined_receipt") });
    const u = await routeImport(input(restaurantText), deps(c.client));
    assert.deepEqual([u.status, u.reason, u.extraction, u.charge, c.tasks.length], ["review", reason, null, false, 1], reason);
  }
  // A tie between two domains (the flight's PDF text) and a text with no domain word: the excerpt classifier first.
  const flightPdf = await readFile(new URL("flight-confirmation.pdf.txt", BENCH), "utf8");
  assert.equal(ruleGuess(prepareSource(input(flightPdf))), null);
  const tie = simulated({ classify: benchReplies.classify["flight-pdf"], booking: benchReplies.extract["flight-pdf"] });
  assert.deepEqual([(await routeImport(input(flightPdf), deps(tie.client))).status, tie.tasks], ["extracted", ["classify", "booking"]]);
  const note = simulated({});
  await routeImport(input("Don't forget the thing for next week.\nAsk about it on Thursday."), deps(note.client));
  assert.deepEqual(note.tasks, ["classify"]);
  // Too long to read whole in one pass under the ceiling: the excerpt is classified, then the receipt's prompt reads it cut.
  const long = `SHOP RECEIPT\nTOTAL £1.00\n${Array.from({ length: 2500 }, (_, i) => `ITEM NUMBER ${i} WITH A LONG NAME 1.00`).join("\n")}`;
  const big = simulated({ classify: { domain: "receipt", booking_kind: "none", sensitive: "none", evidence: "TOTAL" } });
  const cut = await routeImport(input(long), deps(big.client));
  assert.deepEqual(big.tasks, ["classify", "receipt"]);
  assert.ok(cut.flags.includes("truncated"));
  assert.ok(cut.costMicroUsd <= laneCeilingMicroUsd(POLICY, "instant"));
});

test("a remaining domain is read only once its adapter is registered (S2-10); until then it goes to review with nothing charged", async () => {
  // The rules settle an invoice: with no invoice adapter, no call at all.
  assert.equal(classifyByRules(input(INVOICE + "\nPayment terms: 30 days"), prepareSource(input(INVOICE + "\nPayment terms: 30 days"))).domain, "invoice");
  const none = simulated({});
  const r = await routeImport(input(INVOICE + "\nPayment terms: 30 days"), deps(none.client));
  assert.deepEqual([r.status, r.reason, r.domain, none.tasks, r.charge], ["review", "no_extractor", "invoice", [], false]);
  // Registered: the invoice's own prompt reads it.
  const stub = { domain: "invoice", actionKind: "expense.create", deterministic: () => null, propose: () => null };
  const reg = simulated({ invoice: invoiceReply() });
  const read = await routeImport(input(INVOICE + "\nPayment terms: 30 days"), deps(reg.client, { adapters: { ...SLICE_ADAPTERS, invoice: stub } }));
  assert.deepEqual([read.status, read.extraction.draft.status, reg.tasks, read.charge], ["extracted", "due", ["invoice"], true]);
  // The model may name the new domains (and the rest stay unknown).
  assert.equal(readClassification(JSON.stringify({ domain: "shopping_list", booking_kind: "none", sensitive: "none", evidence: "milk" }), "Shopping\nmilk").domain, "shopping_list");
  // A list as text (a note, or a photo's OCR sidecar): the rules see no domain word, the excerpt classifier names it, and
  // its own prompt reads it once its adapter exists.
  const listClass = { domain: "shopping_list", booking_kind: "none", sensitive: "none", evidence: "milk" };
  const listStub = { domain: "shopping_list", actionKind: "list.add_items", deterministic: () => null, propose: () => null };
  const listReply = { title: "Shopping", items: [{ name: "milk", quantity: null, unit: "", quote: "milk" }] };
  const LIST = "Shopping\nmilk\neggs";
  const t = simulated({ classify: listClass, shopping_list: listReply });
  const text = await routeImport(input(LIST), deps(t.client, { adapters: { ...SLICE_ADAPTERS, shopping_list: listStub } }));
  assert.deepEqual([text.status, text.domain, t.tasks, text.extraction.draft.items], ["extracted", "shopping_list", ["classify", "shopping_list"],
    [{ name: "milk", quantity: null, unit: null }]]);
  const t2 = simulated({ classify: listClass });
  assert.deepEqual([(await routeImport(input(LIST), deps(t2.client))).reason, t2.tasks], ["no_extractor", ["classify"]], "no adapter: not read");
  // A photo with no text: its one pass names a shopping list. A second read of the image can't fit the 2.5p ceiling after
  // the first, so it goes to review uncharged either way (the device's OCR sidecar is the cheap path, S2-07).
  const photo = input(null, { kind: "file", file: { mime: "image/jpeg", pages: null, base64: "/9j/4AAQ" } });
  for (const [adapters, reason] of [[SLICE_ADAPTERS, "no_extractor"], [{ ...SLICE_ADAPTERS, shopping_list: listStub }, "over_ceiling"]]) {
    const a = simulated({ combined: combinedReply(listClass, null), shopping_list: listReply });
    const unread = await routeImport(photo, deps(a.client, { adapters }));
    assert.deepEqual([unread.status, unread.reason, a.tasks, unread.charge], ["review", reason, ["combined"], false], reason);
  }
});

// ---------------------------------------------------------------- the new Actions v1 kinds

const expense = (over = {}) => ({ new_ids: { bill: U(1), line: U(2) }, title: "The Copper Pot Bistro", spent_on: "2026-11-27", currency: "GBP", amount_minor: 5280, ...over });
const split = (over = {}) => ({ new_ids: { bill: U(1), lines: [U(3)] }, merchant: "The Copper Pot Bistro", currency: "GBP", lines: [{ name: "Soup", total_minor: 650 }], ...over });
const splitLine = (line) => split({ lines: [{ name: "Soup", total_minor: 650, ...line }] });
const items = (over = {}) => ({ new_ids: { items: [U(4)] }, items: [{ name: "milk" }], ...over });
const item = (it) => items({ items: [{ name: "milk", ...it }] });
const rawWith = (payload, field, raw) => JSON.stringify(payload).replace(`"${field}":"@"`, `"${field}":${raw}`);
const emoji = (n) => "🍝".repeat(n);
/** [name, kind, payload (an object, or raw JSON text)]: SQL and TypeScript must give the same answer. */
const AGREE = [
  ["an expense", "expense.create", expense()],
  ["an expense of 1,000,000,000", "expense.create", expense({ amount_minor: MAX_BILL_MINOR })],
  ["an expense of 1,000,000,001", "expense.create", expense({ amount_minor: MAX_BILL_MINOR + 1 })],
  ["an expense of 0.5", "expense.create", expense({ amount_minor: 0.5 })],
  ["an expense as text", "expense.create", expense({ amount_minor: "5280" })],
  ["an expense JavaScript rounds to an integer", "expense.create", rawWith(expense({ amount_minor: "@" }), "amount_minor", "5280.0000000000001")],
  ["a 200-emoji title", "expense.create", expense({ title: emoji(200) })],
  ["a 201-emoji title", "expense.create", expense({ title: emoji(201) })],
  ["an empty title", "expense.create", expense({ title: "" })],
  ["the bill id in upper case as the line id", "expense.create", expense({ new_ids: { bill: U(1), line: U(1).toUpperCase() } })],
  ["no line id", "expense.create", expense({ new_ids: { bill: U(1) } })],
  ["an extra id", "expense.create", expense({ new_ids: { bill: U(1), line: U(2), lines: [U(3)] } })],
  ["29 February 2028", "expense.create", expense({ spent_on: "2028-02-29" })],
  ["29 February 2027", "expense.create", expense({ spent_on: "2027-02-29" })],
  ["a currency of four letters", "expense.create", expense({ currency: "GBPX" })],
  ["an owner deep in an expense", "expense.create", expense({ new_ids: { bill: U(1), line: U(2), Owner_Ref: U(9) } })],
  ["a split", "bill.draft_split", split()],
  ["a split with every extra", "bill.draft_split", split({ billed_on: "2026-11-27", service_minor: 0, tip_minor: 500, tax_minor: 120, discount_minor: 100, total_minor: 1170 })],
  ["a split with an extra of 1,000,000,001", "bill.draft_split", split({ service_minor: MAX_BILL_MINOR + 1 })],
  ["a split with a null tip", "bill.draft_split", split({ tip_minor: null })],
  ["a split with a fractional total", "bill.draft_split", split({ total_minor: 11.5 })],
  ["a split with a bad day", "bill.draft_split", split({ billed_on: "2026-13-01" })],
  ["a split with a 201-character merchant", "bill.draft_split", split({ merchant: "m".repeat(201) })],
  ["a split of 200 lines", "bill.draft_split", split({ new_ids: { bill: U(1), lines: Array.from({ length: 200 }, (_, i) => U(1000 + i)) },
    lines: Array.from({ length: 200 }, () => ({ name: "x", total_minor: 1 })) })],
  ["a split of 201 lines", "bill.draft_split", split({ new_ids: { bill: U(1), lines: Array.from({ length: 201 }, (_, i) => U(1000 + i)) },
    lines: Array.from({ length: 201 }, () => ({ name: "x", total_minor: 1 })) })],
  ["a split with two lines under one id", "bill.draft_split", split({ new_ids: { bill: U(1), lines: [U(3), U(3).toUpperCase()] }, lines: [{ name: "a", total_minor: 1 }, { name: "b", total_minor: 2 }] })],
  ["a line of 999", "bill.draft_split", splitLine({ quantity: 999 })],
  ["a line of 1000", "bill.draft_split", splitLine({ quantity: 1000 })],
  ["a line of 0", "bill.draft_split", splitLine({ quantity: 0 })],
  ["a line quantity as text", "bill.draft_split", splitLine({ quantity: "2" })],
  ["a line quantity JavaScript rounds to an integer", "bill.draft_split", rawWith(splitLine({ quantity: "@" }), "quantity", "2.0000000000000001")],
  ["a line of 1,000,000,001", "bill.draft_split", splitLine({ total_minor: MAX_BILL_MINOR + 1 })],
  ["a negative line", "bill.draft_split", splitLine({ total_minor: -1 })],
  ["a line with a unit price", "bill.draft_split", splitLine({ unit_minor: 650 })],
  ["a line that is text", "bill.draft_split", split({ lines: ["Soup"] })],
  ["a split with no bill id", "bill.draft_split", split({ new_ids: { lines: [U(3)] } })],
  ["items", "list.add_items", items({ list_hint: "Groceries" })],
  ["100 items", "list.add_items", items({ new_ids: { items: Array.from({ length: 100 }, (_, i) => U(2000 + i)) }, items: Array.from({ length: 100 }, () => ({ name: "x" })) })],
  ["101 items", "list.add_items", items({ new_ids: { items: Array.from({ length: 101 }, (_, i) => U(2000 + i)) }, items: Array.from({ length: 101 }, () => ({ name: "x" })) })],
  ["a quantity of 9999", "list.add_items", item({ quantity: 9999 })],
  ["a quantity of 9999.5", "list.add_items", item({ quantity: 9999.5 })],
  ["a quantity of 0.25", "list.add_items", item({ quantity: 0.25 })],
  ["a negative quantity", "list.add_items", item({ quantity: -1 })],
  ["a null quantity", "list.add_items", item({ quantity: null })],
  ["a quantity that rounds to 0", "list.add_items", rawWith(item({ quantity: "@" }), "quantity", "1e-400")],
  ["a 20-character unit", "list.add_items", item({ unit: "u".repeat(20) })],
  ["an empty unit", "list.add_items", item({ unit: "" })],
  ["a 200-emoji name", "list.add_items", item({ name: emoji(200) })],
  ["a 201-emoji name", "list.add_items", item({ name: emoji(201) })],
  ["a 201-character hint", "list.add_items", items({ list_hint: "h".repeat(201) })],
  ["an item that is text", "list.add_items", items({ items: ["milk"] })],
  ["one item id short", "list.add_items", items({ items: [{ name: "a" }, { name: "b" }] })],
  ["an item id that isn't a UUID", "list.add_items", items({ new_ids: { items: ["milk-1"] } })],
];
const tsAnswer = (kind, payload) => { const r = validateActionPayload(kind, typeof payload === "string" ? JSON.parse(payload) : clone(payload)); return r.ok ? null : r.body.message; };

test("the new kinds: the shared vectors cover them, and the SQL check gives contract.ts's answer word for word, on every vector and edge case", async () => {
  assert.deepEqual(DOMAIN_ACTION_KINDS, ["expense.create", "bill.draft_split", "list.add_items"]);
  for (const kind of DOMAIN_ACTION_KINDS) {
    assert.ok(ACTION_KINDS.includes(kind), kind);
    assert.ok(vectors.actions.valid.some((v) => v.kind === kind) && vectors.actions.invalid.some((v) => v.kind === kind), kind);
  }
  assert.deepEqual(REVIEW_ONLY_ACTION_KINDS, ["trip.cancel_plans", "receipt.refund", "expense.create", "bill.draft_split", "item.save", "item.set_details"]);
  // The paired expense and split of the vectors share one bill id: two ways to record one payment.
  const [e] = vectors.actions.valid.filter((v) => v.kind === "expense.create"), [s] = vectors.actions.valid.filter((v) => v.kind === "bill.draft_split");
  assert.equal(e.payload.new_ids.bill, s.payload.new_ids.bill);
  // A typed draft is never an action.
  for (const kind of TYPED_DRAFT_KINDS) assert.equal(tsAnswer(kind, { new_ids: {} }), `Unknown action kind: ${kind}.`);

  const f = await inboxDeviceFixture();
  try {
    let accepted = 0, refused = 0;
    for (const v of vectors.actions.valid.concat(vectors.actions.invalid).filter((x) => DOMAIN_ACTION_KINDS.includes(x.kind))) {
      assert.equal(await f.payloadError(v.kind, v.payload), tsAnswer(v.kind, v.payload), `vector ${v.name}`);
    }
    // SQL is stricter, never looser (CONTRACT §11.7): it compares numbers exactly, so it refuses one JavaScript rounds into range.
    const STRICTER = ["an expense JavaScript rounds to an integer", "a line quantity JavaScript rounds to an integer"];
    for (const [name, kind, payload] of AGREE) {
      const ts = tsAnswer(kind, payload);
      const sql = await f.payloadError(kind, payload);
      if (STRICTER.includes(name)) { assert.equal(ts, null, `TypeScript accepts ${name}`); assert.notEqual(sql, null, `SQL refuses ${name}`); continue; }
      if (ts === null) accepted++; else refused++;
      assert.equal(sql, ts, name);
    }
    assert.ok(accepted >= 14 && refused >= 30, `${accepted} accepted, ${refused} refused`);

    // An expense or a split is never written auto; shopping items may be (the policy still reviews them).
    const imp = await f.seedImport(owner, { status: "needs_review" });
    await f.seedExtraction(imp);
    for (const [kind, payload] of [["expense.create", expense()], ["bill.draft_split", split()]]) {
      await assert.rejects(f.seedAction(imp, { ordinal: 5, kind, payload, policy: "auto", state: "approved" }), (err) => err.code === "23514", kind);
    }
    const ok = await f.seedAction(imp, { ordinal: 1, kind: "expense.create", payload: expense({ new_ids: { bill: randomUUID(), line: randomUUID() } }), state: "approved" });
    assert.equal(ok.state, "approved", "a valid expense can be approved (for review)");
    assert.equal((await f.seedAction(imp, { ordinal: 2, kind: "list.add_items", payload: items({ new_ids: { items: [randomUUID()] } }), policy: "auto", state: "approved" })).policy, "auto");
    await assert.rejects(f.seedAction(imp, { ordinal: 3, kind: "bill.draft_split", payload: split({ lines: [] }), state: "approved" }),
      (err) => err.code === "22023" && err.hint === "invalid_payload" && err.detail === "lines must hold 1 to 200 lines.");
    // A typed-draft kind can't be approved as an action either.
    await assert.rejects(f.seedAction(imp, { ordinal: 4, kind: "place.save", payload: { new_ids: {}, name: "Casa Lumen" }, state: "approved" }),
      (err) => err.hint === "invalid_payload" && err.detail === "Unknown action kind: place.save.");
  } finally { await f.db.close(); }
});

// ---------------------------------------------------------------- typed drafts

const TYPED = [
  ["budget.expense", { merchant: "FARMGATE FOODS", purchased_on: "2026-12-03", currency: "GBP", total_minor: 595 }],
  ["budget.expense", { merchant: "FARMGATE FOODS", purchased_on: "2026-12-03", currency: "GBP", total_minor: -1 }],
  ["budget.expense", { merchant: "FARMGATE FOODS", purchased_on: "2026-12-03", currency: "GBP" }],
  ["budget.expense", { merchant: "FARMGATE FOODS", purchased_on: "2026-12-03", currency: "GBP", total_minor: 595, items: [] }],
  ["place.save", { name: "Casa Lumen", url: "https://casalumen.example/", address: "12 Quay Street", city: "Brightside", country: "UK", category: "restaurant" }],
  ["place.save", { name: "Casa Lumen" }],
  ["place.save", { name: "Casa Lumen", category: "nightclub" }],
  ["place.save", { name: "Casa Lumen", url: "javascript:alert(1)" }],
  ["place.save", { name: "Casa Lumen", city: "c".repeat(101) }],
  ["place.save", { name: "", city: "Brightside" }],
  ["place.save", { name: "Casa Lumen", created_by: U(9) }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", reference: "BW-2291", issued_on: "2026-12-01", due_on: "2026-12-31", currency: "GBP", amount_minor: 18000 }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", due_on: "2026-12-31" }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", currency: "GBP", amount_minor: 18000 }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd" }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", amount_minor: 18000 }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", currency: "GBP", amount_minor: 0 }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", due_on: "2026-02-30" }],
  ["reminder.suggest", { supplier: "Brightwater Plumbing Ltd", due_on: "2026-12-31", reference: "r".repeat(41) }],
  ["bill.reminder", { supplier: "Brightwater Plumbing Ltd" }],
];

test("typed drafts: the TypeScript and SQL checks agree; the table is service-only and goes with its import; the worker's writer fills slots under its lease and supersedes", async () => {
  assert.deepEqual(TYPED_DRAFT_FLAGS, { "budget.expense": "domain:budget", "place.save": "domain:places", "reminder.suggest": "domain:invoices" });
  const f = await queueFixture();
  try {
    let accepted = 0;
    for (const [kind, draft] of TYPED) {
      const r = validateTypedDraft(kind, clone(draft));
      const ts = r.ok ? null : r.body.message;
      if (ts === null) accepted++;
      assert.equal(await f.serviceCall("inbox_typed_draft_error", { p_kind: kind, p_draft: JSON.stringify(draft) }), ts, `${kind} ${JSON.stringify(draft).slice(0, 60)}`);
    }
    assert.equal(accepted, 6);
    // As for action payloads, the SQL URL rule is stricter: no userinfo.
    const userinfo = { name: "Casa Lumen", url: "https://user:pw@casalumen.example/" };
    assert.equal(validateTypedDraft("place.save", userinfo).ok, true);
    assert.equal(await f.serviceCall("inbox_typed_draft_error", { p_kind: "place.save", p_draft: JSON.stringify(userinfo) }), "url must be an http or https URL.");

    // Service-only: RLS on, only the restrictive policy, no client privilege; the writer and the check service-only.
    const [table] = DOMAINS_TABLES;
    assert.equal((await f.db.query("SELECT relrowsecurity AS on FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].on, true);
    assert.deepEqual((await f.db.query("SELECT policyname, permissive FROM pg_policies WHERE tablename = $1", [table])).rows,
      [{ policyname: "clearlist: active account", permissive: "RESTRICTIVE" }]);
    for (const role of ["anon", "authenticated"]) {
      assert.equal((await f.db.query("SELECT has_table_privilege($1, $2, 'SELECT') AS ok", [role, `public.${table}`])).rows[0].ok, false, role);
    }
    for (const fn of DOMAINS_SERVICE_RPCS) {
      const can = async (role) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
      assert.deepEqual([await can("anon"), await can("authenticated"), await can("service_role")], [false, false, true], fn);
    }
    await assert.rejects(f.as(owner, `SELECT * FROM public.${table}`), (e) => e.code === "42501");

    // A job of Olive's, leased, with its extraction written.
    await f.open();
    await f.consent(owner);
    const submitted = await f.submit(owner, [textItem("FARMGATE FOODS receipt")]);
    assert.equal(submitted.ok, true, submitted.message);
    const [job] = await f.claim();
    await f.must("inbox_worker_write", { p_job: job.job_id, p_token: job.lease_token, p_extraction: { kind: "model", model: SONNET, prompt_version: "inbox-prompts-v3",
      schema_version: "inbox-schemas-v3", domain: "receipt", draft: { merchant: "FARMGATE FOODS" }, evidence: {}, validation: {} }, p_actions: [], p_domain: "receipt" });
    const write = (drafts, token = job.lease_token) => f.svc("inbox_worker_write_drafts", { p_job: job.job_id, p_token: token, p_drafts: drafts });
    const rows = async () => (await f.db.query("SELECT ordinal, kind, flag, state, draft FROM inbox_typed_drafts WHERE import_id = $1 ORDER BY ordinal",
      [job.import_id])).rows;
    const budget = { merchant: "FARMGATE FOODS", purchased_on: "2026-12-03", currency: "GBP", total_minor: 595 };
    const first = await write([{ ordinal: 0, kind: "budget.expense", draft: budget }]);
    assert.equal(first.ok, true, first.message);
    assert.equal(first.data.version, 1);
    assert.deepEqual(await rows(), [{ ordinal: 0, kind: "budget.expense", flag: "domain:budget", state: "held", draft: budget }]);
    // A rerun rewrites the same slot; a slot it leaves out is superseded; nothing is ever applied.
    const place = { name: "Casa Lumen", category: "restaurant" };
    assert.equal((await write([{ ordinal: 0, kind: "budget.expense", draft: budget }, { ordinal: 1, kind: "place.save", draft: place }])).ok, true);
    assert.equal((await write([{ ordinal: 1, kind: "place.save", draft: place }])).data.drafts[0].kind, "place.save");
    assert.deepEqual((await rows()).map((r) => [r.ordinal, r.flag, r.state]), [[0, "domain:budget", "superseded"], [1, "domain:places", "held"]]);
    // Refused: a draft that fails the check (with the check's reason), two drafts in one slot, a stale lease.
    const bad = await write([{ ordinal: 0, kind: "reminder.suggest", draft: { supplier: "Brightwater" } }]);
    assert.deepEqual([bad.ok, bad.code, bad.hint, bad.detail], [false, "22023", "invalid_payload", "A reminder needs a due date or an amount."]);
    assert.equal((await write([{ ordinal: 0, kind: "place.save", draft: place }, { ordinal: 0, kind: "place.save", draft: place }])).hint, "invalid_request");
    assert.equal((await write([{ ordinal: 9, kind: "place.save", draft: place }])).hint, "invalid_request");
    assert.equal((await write([], randomUUID())).hint, "stale_lease");
    // The table refuses a flag that isn't the kind's, and a draft that fails the check, whoever writes.
    const base = { import_id: job.import_id, owner_id: owner, extraction_version: 1, ordinal: 3, kind: "place.save", draft: JSON.stringify(place) };
    await assert.rejects(f.insert("inbox_typed_drafts", { ...base, flag: "domain:budget" }), (e) => e.code === "23514");
    await assert.rejects(f.insert("inbox_typed_drafts", { ...base, flag: "domain:places", draft: JSON.stringify({ name: "" }) }), (e) => e.code === "23514");
    // An empty list supersedes them all; the import's deletion takes them with it.
    assert.equal((await write([])).ok, true);
    assert.deepEqual((await rows()).map((r) => r.state), ["superseded", "superseded"]);
    await f.db.query("DELETE FROM inbox_imports WHERE id = $1", [job.import_id]);
    assert.deepEqual(await rows(), []);
  } finally { await f.db.close(); }
});
