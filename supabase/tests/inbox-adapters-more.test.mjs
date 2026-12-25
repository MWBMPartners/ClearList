import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { policyDomainOf } from "../functions/_shared/inbox/adapter.ts";
import { ALL_ADAPTERS, bookingAdapter, proposeAllFor, proposeBookings, SLICE_ADAPTERS, typedDraftsFor } from "../functions/_shared/inbox/adapters/index.ts";
import { ACTION_KINDS, TYPED_DRAFT_KINDS, validateActionPayload, validateTypedDraft } from "../functions/_shared/inbox/contract.ts";
import { cannedMessage, combinedReply, createModelClient, emptyReply } from "../functions/_shared/inbox/model.ts";
import { allocateIds, decide, fromRoute } from "../functions/_shared/inbox/policy.ts";
import { localDay, prepareSource, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { routeImport } from "../functions/_shared/inbox/router.ts";
import { SCHEMAS, validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { readIcs } from "../functions/_shared/ics.ts";
import { DESTINATIONS_FLAG, UNIVERSAL_FLAG } from "./inbox-fixture.mjs";
import { other, owner, pageWith, workerFixture } from "./inbox-worker-harness.mjs";

// Smart Inbox, the adapters for the remaining domains (S2-10; docs/universal-inbox/PLAN.md §7, PARSERS.md, CONTRACT.md
// §16 and §17): restaurant bills, shopping lists, invoices, places, events and calendar files, the typed drafts the worker now
// stores (and never applies), the export that holds them, the booking time-zone fix and the receipt quantity bound. Every
// model reply is simulated or absent (a client that throws wherever a deterministic parse should have settled it); no
// network, no key.

const BENCH = new URL("../bench/fixtures/", import.meta.url);
const text = (name) => readFile(new URL(name, BENCH), "utf8");
const benchReplies = JSON.parse(await text("replies.json"));
const icsVectors = JSON.parse(await readFile(new URL("./ics-import-vectors.json", import.meta.url), "utf8"));
const contractVectors = JSON.parse(await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"));
const SONNET = "claude-sonnet-5-6";
const MODELS = { classify: SONNET, extract: SONNET, escalate: null };
const POLICY = { taskCeilingPence: 2.5, usdPerGbp: 1.25 };
const NO_MODEL = { countTokens() { throw new Error("no model call expected"); }, send() { throw new Error("no model call expected"); } };
const OPEN_GATES = { consent: true, quota: "ok", autoFile: true, flagsOn: ["auto_file"], thresholdMet: true, match: null, duplicate: false };
const deps = (client = NO_MODEL) => ({ adapters: ALL_ADAPTERS, client, models: MODELS, policy: POLICY });

const input = (over = {}) => ({
  kind: "text", text: null, url: null, title: null, file: null, capturedAt: "2026-12-18T09:30:00Z", timeZone: "Europe/London",
  locale: "en_GB", structured: null, ...over,
});
const page = (jsonLd, meta = {}, url = "https://example.test/page") => input({ kind: "url", url, structured: { jsonLd, meta } });
/** The deterministic route of `inp` with no model available, its proposals and its policy decision (every gate open). */
async function settle(inp) {
  const route = await routeImport(inp, deps());
  const draft = route.extraction?.draft ?? null;
  const actions = route.status === "extracted" && draft ? proposeAllFor(route.domain, draft, inp) : [];
  const typed = route.status === "extracted" && draft ? typedDraftsFor(route.domain, draft, inp) : [];
  const decision = decide({
    ...fromRoute(route), domain: policyDomainOf(route.domain, draft), action: actions[0] ?? null, ...OPEN_GATES,
    typedDrafts: typed.map(({ kind, flag }) => ({ kind, flag })),
  });
  return { route, draft, actions, typed, decision };
}
const payloadOf = (action, shared = {}) => {
  const r = allocateIds(action, randomUUID, null, shared);
  assert.ok(r.ok, JSON.stringify(r));
  assert.ok(validateActionPayload(r.value.kind, r.value.payload).ok);
  return r.value.payload;
};
const PERSONAL = /sam@example|pat@example|mailto|\+44|020 7946|customer|telephone|555-01|iban/i;

// ---------------------------------------------------------------- the registry

test("the router reads every domain it has an adapter for, and the order puts the generic link last", () => {
  assert.deepEqual(Object.keys(SLICE_ADAPTERS), ["booking", "receipt", "recipe", "link"]);
  assert.deepEqual(Object.keys(ALL_ADAPTERS), ["booking", "receipt", "recipe", "invoice", "shopping_list", "link"]);
  for (const [domain, a] of Object.entries(ALL_ADAPTERS)) assert.equal(a.domain, domain);
  assert.ok(ACTION_KINDS.includes(ALL_ADAPTERS.invoice.actionKind) && ACTION_KINDS.includes(ALL_ADAPTERS.shopping_list.actionKind));
});

// ---------------------------------------------------------------- restaurant receipt

const restaurantText = await text("restaurant-receipt.txt");
function scripted(byTask) {
  const calls = [];
  const client = createModelClient({ mode: "simulated", simulator: (body) => {
    const task = Object.keys(SYSTEM_PROMPTS).find((k) => SYSTEM_PROMPTS[k] === body.system);
    calls.push(task);
    const answer = typeof byTask[task] === "function" ? byTask[task](body) : byTask[task];
    return cannedMessage(body, answer ?? emptyReply(body.output_config.format.schema));
  } });
  return { client, calls };
}
const restaurantTasks = Object.fromEntries(Object.keys(SYSTEM_PROMPTS).map((t) => [t, t === "classify" ? benchReplies.classify.restaurant
  : t.startsWith("combined") ? combinedReply(benchReplies.classify.restaurant, benchReplies.extract.restaurant, t) : t === "receipt" ? benchReplies.extract.restaurant : undefined]));

test("restaurant receipt: an expense and a draft split of one bill, always reviewed, with no budget draft", async () => {
  const { client } = scripted(restaurantTasks);
  const inp = input({ text: restaurantText });
  const route = await routeImport(inp, deps(client));
  assert.equal(route.status, "extracted");
  assert.equal(route.extraction.draft.kind, "restaurant");
  const actions = proposeAllFor(route.domain, route.extraction.draft, inp);
  assert.deepEqual(actions.map((a) => a.kind), ["expense.create", "bill.draft_split"]);
  const shared = {};
  const [expense, split] = actions.map((a) => payloadOf(a, shared));
  assert.equal(expense.new_ids.bill, split.new_ids.bill, "alternatives share one bill");
  assert.notEqual(expense.new_ids.line, expense.new_ids.bill);
  assert.deepEqual([expense.title, expense.spent_on, expense.currency, expense.amount_minor], ["The Copper Pot Bistro", "2026-11-27", "GBP", 5280]);
  assert.deepEqual(split.lines.map((l) => [l.name, l.quantity, l.total_minor]), [["SOUP OF THE DAY", 1, 650], ["HOUSE BURGER", 2, 2400], ["VEGETABLE CURRY", 1, 1250], ["SPARKLING WATER", 2, 500]]);
  assert.deepEqual([split.service_minor, split.total_minor, split.billed_on, split.tip_minor, split.discount_minor], [480, 5280, "2026-11-27", undefined, undefined]);
  assert.equal(typedDraftsFor(route.domain, route.extraction.draft, inp).length, 0, "its expense is an action, not a budget draft");
  const d = decide({ ...fromRoute(route), domain: policyDomainOf(route.domain, route.extraction.draft), action: actions[0], ...OPEN_GATES, typedDrafts: [] });
  assert.deepEqual([d.policy, d.status, d.reasons.includes("split")], ["review", "needs_review", true]);
});

test("restaurant receipt: a bill that lacks what an action needs proposes only the other, and nothing is filled in", () => {
  const base = { merchant: "Cafe", purchased_on: "2026-11-27", currency: "GBP", total_minor: 900, savings_minor: null, kind: "restaurant", items: [{ name: "Tea", quantity: null, total_minor: 900 }] };
  const propose = (draft) => proposeAllFor("receipt", draft, input()).map((a) => a.kind);
  assert.deepEqual(propose(base), ["expense.create", "bill.draft_split"]);
  assert.deepEqual(propose({ ...base, purchased_on: null }), ["bill.draft_split"]);
  assert.deepEqual(propose({ ...base, items: [] }), ["expense.create"]);
  assert.deepEqual(propose({ ...base, total_minor: null }), ["bill.draft_split"]);
  assert.deepEqual(propose({ ...base, currency: null }), []);
  const split = proposeAllFor("receipt", { ...base, savings_minor: 100, adjustments: [{ kind: "tip", amount_minor: 90 }, { kind: "tax_added", amount_minor: 20 }, { kind: "tax_included", amount_minor: 150 }] }, input())[1];
  assert.deepEqual([split.payload.tip_minor, split.payload.tax_minor, split.payload.discount_minor, split.payload.service_minor], [90, 20, 100, undefined], "tax already inside the prices is not carried; savings are the discount");
});

// ---------------------------------------------------------------- shopping list

test("shopping list: the bench note is read with no model, as items for a list the person picks", async () => {
  const s = await settle(input({ text: await text("shopping-list.txt") }));
  assert.deepEqual([s.route.status, s.route.reason, s.route.domain, s.route.extraction.kind], ["extracted", "deterministic", "shopping_list", "det"]);
  assert.deepEqual(s.draft.items.map((i) => i.name), ["milk", "eggs", "bread", "bananas", "washing up liquid"]);
  assert.equal(s.draft.title, "Shopping");
  assert.deepEqual(s.actions.map((a) => a.kind), ["list.add_items"]);
  const payload = payloadOf(s.actions[0]);
  assert.equal(payload.items.length, 5);
  assert.equal(payload.new_ids.items.length, 5);
  assert.equal(payload.list_hint, "Shopping");
  assert.deepEqual([s.decision.policy, s.decision.status, s.decision.reasons], ["review", "needs_review", ["list_needs_target"]]);
  assert.equal(s.decision.action.kind, "list.add_items", "the action is kept for the person to pick a list");
});

test("shopping list: quantities and units only where the line prints them; prose, prices and links are not a list", async () => {
  const list = await settle(input({ text: "Groceries:\n- 2 x eggs\n* 500g flour\n[ ] milk x3\n1. 1.5 kg apples\n3 tins of tomatoes\nmilk\nEggs" }));
  assert.equal(list.route.reason, "deterministic");
  assert.deepEqual(list.draft.items.map((i) => [i.name, i.quantity, i.unit]), [
    ["eggs", 2, null], ["flour", 500, "g"], ["milk", 3, null], ["apples", 1.5, "kg"], ["tomatoes", 3, "tins"],
  ], "the same name twice (case aside) is kept once");
  for (const bad of [
    "Shopping\nbuy milk, then call Sam about the thing tomorrow evening please!\nbread",
    "Shopping\nmilk £1.20\nbread £0.90",
    "Shopping\nhttps://shop.example/x\nbread",
    "Shopping\nmilk",
    "Meeting notes\nagenda\nbudget\nhiring",
    `Shopping\n${Array.from({ length: 101 }, (_, i) => `item${i}`).join("\n")}`,
  ]) assert.equal(ALL_ADAPTERS.shopping_list.deterministic(input({ text: bad })), null, bad.slice(0, 30));
});

// ---------------------------------------------------------------- invoice

const invoiceLd = (over = {}) => ({
  "@context": "https://schema.org", "@type": "Invoice", provider: { "@type": "Organization", name: "Northwind Utilities" },
  confirmationNumber: "INV-20417", paymentDueDate: "2027-01-12", paymentStatus: "https://schema.org/PaymentDue",
  totalPaymentDue: { "@type": "MonetaryAmount", value: "120.40", currency: "GBP" },
  customer: { "@type": "Person", name: "Sam Example", email: "sam@example.test" }, accountId: "99-88-77", paymentMethodId: "IBAN GB00 0000", ...over,
});

test("invoice: a due invoice is a reminder suggestion behind domain:invoices, reviewed, with no action", async () => {
  const s = await settle(page([invoiceLd()], { title: "Your bill" }));
  assert.deepEqual([s.route.reason, s.route.domain, s.draft.status], ["deterministic", "invoice", "due"]);
  assert.deepEqual([s.draft.supplier, s.draft.reference, s.draft.due_on, s.draft.amount_due_minor, s.draft.currency], ["Northwind Utilities", "INV-20417", "2027-01-12", 12040, "GBP"]);
  assert.deepEqual(s.actions, [], "a due invoice is no expense");
  assert.deepEqual(s.typed.map((t) => [t.kind, t.flag, t.draft]), [["reminder.suggest", "domain:invoices", {
    supplier: "Northwind Utilities", reference: "INV-20417", due_on: "2027-01-12", currency: "GBP", amount_minor: 12040,
  }]]);
  assert.ok(validateTypedDraft("reminder.suggest", s.typed[0].draft).ok);
  assert.deepEqual([s.decision.policy, s.decision.reasons.includes("invoice")], ["review", true]);
  assert.doesNotMatch(JSON.stringify([s.draft, s.route.extraction.evidence, s.typed]), PERSONAL, "the customer, account and payment method are never read");
});

test("invoice: a paid one is an expense only with its printed issue date; a status that isn't printed is unknown; a person as provider is not read", async () => {
  const paid = await settle(page([invoiceLd({ paymentStatus: "http://schema.org/PaymentComplete", paymentDueDate: undefined })]));
  assert.deepEqual([paid.draft.status, paid.draft.total_minor, paid.draft.amount_due_minor], ["paid", 12040, null]);
  assert.deepEqual(paid.actions, [], "schema.org's Invoice has no issue date: no expense, the draft is reviewed");
  assert.deepEqual(paid.typed, [], "a paid invoice suggests no reminder");
  assert.equal(paid.decision.policy, "review");
  // From text, with the issue date printed (the model's draft, simulated): the expense.
  const printed = "Northwind Utilities\nInvoice INV-20417\nIssued 10/12/2026\nTotal GBP 120.40\nPaid in full, thank you";
  const raw = { supplier: "Northwind Utilities", reference: "INV-20417", issued: { value: "2026-12-10", quote: "Issued 10/12/2026" }, due: { value: "", quote: "" },
    currency: "GBP", total: { amount: 120.4, quote: "Total GBP 120.40" }, amount_due: { amount: null, quote: "" }, status: "paid", status_quote: "Paid in full" };
  const v = validateDraft("invoice", raw, { haystack: prepareSource(input({ text: printed })).evidence, locale: "en_GB", capturedDay: "2026-12-18", url: null, flags: [] });
  assert.equal(v.draft.status, "paid");
  const [expense] = proposeAllFor("invoice", v.draft, input({ text: printed }));
  assert.equal(payloadOf(expense).title, "Northwind Utilities INV-20417");
  assert.deepEqual([expense.payload.spent_on, expense.payload.amount_minor], ["2026-12-10", 12040]);
  const unknown = await settle(page([invoiceLd({ paymentStatus: undefined, paymentDueDate: undefined })]));
  assert.deepEqual([unknown.draft.status, unknown.typed[0].draft.amount_minor], ["unknown", 12040]);
  assert.equal(ALL_ADAPTERS.invoice.deterministic(page([invoiceLd({ provider: { "@type": "Person", name: "Sam Example" } })])), null);
  assert.equal(ALL_ADAPTERS.invoice.deterministic(page([invoiceLd({ provider: "Northwind" })])), null);
});

// ---------------------------------------------------------------- places

const restaurantLd = {
  "@context": "https://schema.org", "@type": "Restaurant", name: "Casa Lumen", url: "https://casalumen.example/",
  address: { "@type": "PostalAddress", streetAddress: "4 Harbour Row", postalCode: "TR11 3AA", addressLocality: "Falmouth", addressCountry: "GB" },
  telephone: "+44 1326 555 0100", email: "hello@casalumen.example", openingHours: "Mo-Su 12:00-22:00", priceRange: "££",
  geo: { latitude: 50.1, longitude: -5.07 }, aggregateRating: { ratingValue: 4.6 },
};

test("places: a restaurant is a link to file and a place.save draft behind domain:places, with its category and no private field", async () => {
  const s = await settle(page([restaurantLd], { title: "Casa Lumen, Falmouth", description: "Seafood by the harbour" }, "https://casalumen.example/menu"));
  assert.deepEqual([s.route.reason, s.draft.kind], ["deterministic", "place"]);
  assert.deepEqual(s.draft.place, { name: "Casa Lumen", address: "4 Harbour Row, TR11 3AA", city: "Falmouth", country: "GB", category: "restaurant" });
  assert.deepEqual(s.actions.map((a) => a.kind), ["list.add_link"]);
  assert.deepEqual(s.typed.map((t) => [t.kind, t.flag, t.draft]), [["place.save", "domain:places", {
    name: "Casa Lumen", url: "https://casalumen.example/", address: "4 Harbour Row, TR11 3AA", city: "Falmouth", country: "GB", category: "restaurant",
  }]]);
  assert.equal(s.decision.policy, "review");
  assert.doesNotMatch(JSON.stringify([s.draft, s.route.extraction.evidence, s.typed, s.actions]), /555|hello@|Mo-Su|££|50\.1|4\.6/);
});

test("places: the most specific type wins, an @graph and a full-URL type are read, and a page with no name has no place", async () => {
  const both = await settle(page([{ "@type": "LocalBusiness", name: "Casa Lumen Group" }, { "@type": "Restaurant", name: "Casa Lumen" }]));
  assert.deepEqual([both.draft.place.name, both.draft.place.category], ["Casa Lumen", "restaurant"]);
  const cafe = await settle(page([{ "@context": "https://schema.org", "@graph": [{ "@type": "WebSite", name: "x" }, { "@type": ["Thing", "CafeOrCoffeeShop"], name: "Bean There" }] }]));
  assert.equal(cafe.draft.place.category, "cafe");
  const museum = await settle(page([{ "@type": "http://schema.org/Museum", name: "Maritime Museum" }]));
  assert.equal(museum.draft.place.category, "museum");
  const shop = await settle(page([{ "@type": "BookStore", name: "Pages" }]));
  assert.equal(shop.draft.place.category, "shop");
  const other = await settle(page([{ "@type": "LocalBusiness", name: "Plumbers Ltd" }]));
  assert.equal(other.draft.place.category, "other");
  const nameless = await settle(page([{ "@type": "Restaurant" }], { title: "A page" }));
  assert.equal(nameless.draft.kind, "link");
  assert.deepEqual(nameless.typed, []);
  // The node's own url when it is http(s), else the shared page.
  assert.equal((await settle(page([{ "@type": "Park", name: "Hill Park", url: "javascript:alert(1)" }], {}, "https://a.example/p"))).typed[0].draft.url, "https://a.example/p");
});

// ---------------------------------------------------------------- events

test("event JSON-LD: a listing is a plan that is never filed by itself; a day's endDate is inclusive; an offset is kept", async () => {
  const music = await settle(page([{ "@type": "MusicEvent", name: "Harbour Sessions", startDate: "2027-05-14T19:30:00+01:00", endDate: "2027-05-14T22:00:00+01:00",
    location: { "@type": "Place", name: "The Quay Hall" }, offers: { price: "20.00", priceCurrency: "GBP" }, performer: { name: "Sam" } }]));
  assert.deepEqual([music.route.reason, music.route.domain], ["deterministic", "booking"]);
  assert.deepEqual(music.route.flags, ["not_booked"]);
  const [plan] = music.actions[0].payload.plans;
  assert.deepEqual(plan, { kind: "event", title: "Harbour Sessions", starts_at: "2027-05-14T19:30:00+01:00", ends_at: "2027-05-14T22:00:00+01:00", place: "The Quay Hall" });
  assert.ok(music.decision.reasons.includes("not_booked") && music.decision.policy === "review", "reviewed even with every gate open");
  const days = await settle(page([{ "@type": "Festival", name: "Folk Weekend", startDate: "2027-06-05", endDate: "2027-06-07" }]));
  assert.deepEqual(days.actions[0].payload.plans[0], { kind: "event", title: "Folk Weekend", start_date: "2027-06-05", end_date: "2027-06-07" });
  const floating = await settle(page([{ "@type": "Event", name: "Open mic", startDate: "2027-06-05T20:00:00" }]));
  assert.deepEqual(floating.route.flags.sort(), ["not_booked", "zone_assumed"]);
  for (const status of ["EventCancelled", "EventPostponed"]) {
    assert.equal(bookingAdapter.deterministic(page([{ "@type": "Event", name: "Gone", startDate: "2027-06-05", eventStatus: `https://schema.org/${status}` }])), null, status);
  }
  const virtual = await settle(page([{ "@type": "EducationEvent", name: "Webinar", startDate: "2027-06-05", location: { "@type": "VirtualLocation", url: "https://x.example/room" } }]));
  assert.equal(virtual.actions[0].payload.plans[0].place, undefined);
  // A reservation still wins over an event on the same page, and is not flagged.
  const both = await settle(page([{ "@type": "Event", name: "Gig", startDate: "2027-05-14" },
    { "@type": "EventReservation", reservationNumber: "HLT31877", reservationFor: { "@type": "Event", name: "The Paper Moon", startDate: "2027-05-14T19:30:00" } }]));
  assert.deepEqual([both.route.flags, both.actions[0].payload.plans.length, both.actions[0].payload.plans[0].reference], [[], 1, "HLT31877"]);
});

test("a schema.org Order is a shop receipt read with no model, with quantities priced from the printed unit price", async () => {
  const order = {
    "@type": "Order", seller: { "@type": "Organization", name: "Lamp & Co" }, orderNumber: "ORD-5521", orderDate: "2026-12-10T10:00:00Z",
    priceCurrency: "GBP", price: "27.00", discount: "0.00",
    acceptedOffer: [{ "@type": "Offer", itemOffered: { "@type": "Product", name: "Desk lamp" }, price: "9.00", priceCurrency: "GBP", eligibleQuantity: { value: 2 } },
      { "@type": "Offer", itemOffered: { name: "Bulb" }, price: "9.00", priceCurrency: "GBP" }],
    customer: { name: "Sam Example", email: "sam@example.test" }, billingAddress: { streetAddress: "1 Hidden Lane" }, paymentMethod: "Visa",
  };
  const s = await settle(page([order]));
  assert.deepEqual([s.route.reason, s.route.domain, s.draft.kind, s.route.extraction.validation.checks.totals], ["deterministic", "receipt", "shop", "ok"]);
  assert.deepEqual(s.draft.items, [{ name: "Desk lamp", quantity: 2, total_minor: 1800 }, { name: "Bulb", quantity: null, total_minor: 900 }]);
  assert.deepEqual([s.draft.merchant, s.draft.purchased_on, s.draft.total_minor], ["Lamp & Co", "2026-12-10", 2700]);
  assert.match(s.route.extraction.evidence["items[0].total_minor"].quote, /2 x Desk lamp @ GBP 9\.00 = GBP 18\.00/);
  assert.match(s.route.extraction.evidence["items[0].total_minor"].quote, /18\.00/);
  assert.deepEqual(s.actions.map((a) => a.kind), ["receipt.create"]);
  assert.deepEqual(s.typed.map((t) => t.kind), ["budget.expense"]);
  assert.doesNotMatch(JSON.stringify([s.draft, s.route.extraction.evidence]), PERSONAL);
  assert.doesNotMatch(JSON.stringify([s.draft, s.route.extraction.evidence]), /Hidden Lane|Visa/);
  for (const orderStatus of ["https://schema.org/OrderCancelled", "OrderReturned"]) assert.equal(ALL_ADAPTERS.receipt.deterministic(page([{ ...order, orderStatus }])), null, orderStatus);
  const noTotal = await settle(page([{ ...order, price: undefined, priceCurrency: undefined }]));
  assert.equal(noTotal.route.extraction.validation.checks.totals, "unchecked");
  assert.equal(noTotal.decision.policy, "review");
});

test("250 nodes: only the first 200 are read", async () => {
  const filler = Array.from({ length: 200 }, (_, i) => ({ "@type": "Thing", name: `t${i}` }));
  const late = [...filler, { "@type": "Restaurant", name: "Late Cafe" }];
  assert.equal(ALL_ADAPTERS.link.deterministic(page(late)), null, "the 201st node is not read");
  const early = [{ "@type": "Restaurant", name: "Early Cafe" }, ...Array.from({ length: 249 }, (_, i) => ({ "@type": "Thing", name: `t${i}` }))];
  assert.equal((await settle(page(early))).draft.place.name, "Early Cafe");
});

// ---------------------------------------------------------------- ICS

const icsInput = (v) => input({ kind: "text", text: v.ics, capturedAt: v.captured_at, timeZone: v.time_zone });

/** A vector's result as the pipeline gives it: the ICS reader, the validator and proposeBookings. */
function icsResult(v) {
  const inp = icsInput(v);
  const read = readIcs(v.ics, { timeZone: v.time_zone });
  if (read === null) { assert.equal(bookingAdapter.deterministic(inp), null, v.name); return null; }
  if (read.kind === "notice") { assert.equal(bookingAdapter.deterministic(inp), null, `${v.name}: a notice proposes no plan`); return { notice: read.notice }; }
  const det = bookingAdapter.deterministic(inp);
  const validated = validateDraft("booking", det.raw, { haystack: prepareSource({ ...inp, text: det.evidence }).evidence, locale: inp.locale, capturedDay: localDay(inp.capturedAt, inp.timeZone), url: null, flags: [] });
  assert.ok(validated.draft, v.name);
  for (const quote of Object.values(validated.evidence)) assert.ok(quote.verified, `${v.name}: every kept field rests on the evidence`);
  const plans = proposeBookings(validated.draft, inp).payload.plans;
  assert.doesNotMatch(JSON.stringify([det, plans]), PERSONAL, `${v.name}: no personal data`);
  return { plans, flags: [...(det.flags ?? [])], notice: null };
}

test("ICS: every shared vector reads as PARSERS section 1 says", () => {
  assert.ok(icsVectors.vectors.length >= 30, `${icsVectors.vectors.length} vectors`);
  for (const v of icsVectors.vectors) assert.deepEqual(icsResult(v), v.expect, v.name);
  const names = icsVectors.vectors.map((v) => v.name).join("\n");
  for (const must of ["all-day", "three-day", "UTC event", "Europe/Paris", "New_York", "unknown TZID", "floating", "PT1H30M", "folded", "RRULE", "METHOD:CANCEL", "STATUS:CANCELLED", "25 events", "before DTSTART", "does not exist", "twice", "VALARM", "CRLF", "no VEVENT", "not a calendar", "attendees"]) {
    assert.ok(new RegExp(must, "i").test(names), `a vector for ${must}`);
  }
});

test("ICS: a calendar needs no model and arrives as text, as a file's text or as the page's structured text", async () => {
  const v = icsVectors.vectors.find((x) => x.name.startsWith("one all-day"));
  const route = await routeImport(icsInput(v), deps());
  assert.deepEqual([route.status, route.reason, route.domain], ["extracted", "deterministic", "booking"]);
  const asFile = await routeImport({ ...icsInput(v), kind: "file", file: { mime: "text/plain", pages: null, base64: null } }, deps());
  assert.equal(asFile.reason, "deterministic");
  const structured = await routeImport(input({ kind: "url", url: "https://example.test/cal.ics", structured: { ics: v.ics } }), deps());
  assert.equal(structured.reason, "deterministic");
  // An ICS plan stays in review: a flagged import (zone, recurrence) or a verified one with the policy's other gates shut.
  const flagged = icsVectors.vectors.find((x) => x.name.startsWith("RRULE"));
  const s = await settle(icsInput(flagged));
  assert.deepEqual(s.route.flags, ["recurrence_ignored"]);
  assert.equal(s.decision.policy, "review");
});

test("ICS: bounded, never expanded, never reading a person", () => {
  const huge = ["BEGIN:VCALENDAR", ...Array.from({ length: 6000 }, (_, i) => `X-JUNK-${i}:${"x".repeat(20)}`), "BEGIN:VEVENT", "DTSTART:20270320T090000Z", "SUMMARY:Late", "END:VEVENT", "END:VCALENDAR"].join("\n");
  assert.equal(readIcs(huge, { timeZone: "UTC" }), null, "past 5,000 lines the rest is ignored");
  const long = readIcs(`BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART:20270320T090000Z\nSUMMARY:${"s".repeat(5000)}\nEND:VEVENT\nEND:VCALENDAR\n`, { timeZone: "UTC" });
  assert.ok(long.bookings[0].title.length <= 200);
  const many = readIcs(["BEGIN:VCALENDAR", ...Array.from({ length: 60 }, (_, i) => `BEGIN:VEVENT\nDTSTART;VALUE=DATE:20270${i < 30 ? "4" : "5"}${String((i % 28) + 1).padStart(2, "0")}\nSUMMARY:e${i}\nEND:VEVENT`), "END:VCALENDAR"].join("\n"), { timeZone: "UTC" });
  assert.deepEqual([many.bookings.length, many.flags.includes("truncated")], [20, true]);
  assert.equal(readIcs("BEGIN:VCALENDAR\nEND:VCALENDAR", { timeZone: "UTC" }), null);
  assert.equal(readIcs("hello", { timeZone: "UTC" }), null);
  assert.equal(readIcs(null, { timeZone: "UTC" }), null);
  const html = readIcs("BEGIN:VCALENDAR\nBEGIN:VEVENT\nDTSTART;VALUE=DATE:20270320\nSUMMARY:<b>Fish</b> &amp; chips&#33;\\nTonight\nEND:VEVENT\nEND:VCALENDAR", { timeZone: "UTC" });
  assert.equal(html.bookings[0].title, "Fish & chips! Tonight");
});

// ---------------------------------------------------------------- the booking time-zone fix

test("booking: a reservation keeps its printed UTC offset, so a flight leaving Amsterdam is not filed in London time", async () => {
  const flight = (over = {}) => ({
    "@type": "FlightReservation", reservationNumber: "KL1234", reservationFor: { "@type": "Flight", flightNumber: "KL1000", airline: { name: "Dutch Air", iataCode: "KL" },
      departureAirport: { name: "Amsterdam Schiphol" }, departureTime: "2027-01-12T10:50:00+01:00",
      arrivalAirport: { name: "London Heathrow" }, arrivalTime: "2027-01-12T11:05:00+00:00", ...over },
  });
  const inp = page([flight()]);
  const s = await settle(inp);
  const [plan] = s.actions[0].payload.plans;
  assert.equal(plan.starts_at, "2027-01-12T10:50:00+01:00", "the printed offset is kept");
  assert.equal(plan.ends_at, "2027-01-12T11:05:00+00:00");
  assert.equal(Date.parse(plan.starts_at), Date.parse("2027-01-12T09:50:00Z"), "an hour before it would have been filed");
  assert.deepEqual(s.route.extraction.draft.bookings[0].start.utc_offset, "+01:00");
  assert.equal(s.route.extraction.validation.abstained.length, 0);
  assert.equal(s.route.extraction.validation.level, "verified");
  // Z is +00:00; a compact offset is read; summer time in the capture's zone does not change a printed offset.
  const z = (await settle(page([flight({ departureTime: "2027-07-12T10:50:00Z" })]))).actions[0].payload.plans[0];
  assert.equal(z.starts_at, "2027-07-12T10:50:00+00:00");
  const compact = (await settle(page([flight({ departureTime: "2027-07-12T10:50:00+0530" })]))).actions[0].payload.plans[0];
  assert.equal(compact.starts_at, "2027-07-12T10:50:00+05:30");
  // No printed offset: the capture's zone, as before.
  const floating = (await settle(page([flight({ departureTime: "2027-07-12T10:50:00" })]))).actions[0].payload.plans[0];
  assert.equal(floating.starts_at, "2027-07-12T10:50:00+01:00");
  assert.equal((await settle(page([flight({ departureTime: "2027-01-12T10:50:00" })]))).actions[0].payload.plans[0].starts_at, "2027-01-12T10:50:00+00:00");
  // A model's reply can't carry an offset: the schema has no such key, and a stray one is refused whole.
  const forged = { bookings: [{ kind: "flight", title: "", reference: "ZK4M9P", number: "", start: { date: "2027-03-20", time: "08:15", quote: "2027-03-20 08:15", place: "", time_zone: "", offset: "+09:00" },
    end: { date: "", time: "", quote: "", place: "", time_zone: "", offset: "" }, price: { amount: null, currency: "", quote: "" } }] };
  const model = validateDraft("booking", { bookings: [{ ...forged.bookings[0], start: { ...forged.bookings[0].start } }] }, { haystack: "booking reference zk4m9p 2027-03-20 08:15", locale: "en_GB", capturedDay: "2026-12-18", url: null, flags: [] });
  assert.equal(model.draft.bookings[0].start.utc_offset, undefined, "an offset not in the evidence is dropped");
  assert.ok(model.validation.abstained.some((a) => a.path.endsWith("utc_offset")));
  const viaSchema = SCHEMAS.booking.properties.bookings.items.properties.start.properties;
  assert.equal(Object.hasOwn(viaSchema, "offset"), false, "the model is never asked for an offset");
});

test("booking: an end that is before the start by instant is dropped, whatever zone each time was printed in", async () => {
  const s = await settle(page([{ "@type": "FlightReservation", reservationNumber: "KL1234", reservationFor: { "@type": "Flight", flightNumber: "KL1000", airline: { name: "Dutch Air", iataCode: "KL" },
    departureAirport: { name: "A" }, departureTime: "2027-01-12T10:50:00+01:00", arrivalAirport: { name: "B" }, arrivalTime: "2027-01-12T09:00:00+00:00" } }]));
  assert.ok(s.route.extraction.validation.issues.some((i) => i.code === "end_before_start"));
  assert.equal(s.actions[0].payload.plans[0].ends_at, undefined);
});

// ---------------------------------------------------------------- the receipt quantity bound

test("receipt.create: a quantity is a whole number from 1 to 999, on the contract, the vectors and the SQL twin", async () => {
  const valid = contractVectors.actions.valid.find((v) => v.name === "receipt.create");
  const withQty = (q) => { const p = structuredClone(valid.payload); if (q === undefined) delete p.items[0].quantity; else p.items[0].quantity = q; return p; };
  for (const q of [undefined, 1, 2, 999]) assert.equal(validateActionPayload("receipt.create", withQty(q)).ok, true, String(q));
  for (const q of [0, 1.5, -1, 1000, "2", null, 0.5]) {
    const r = validateActionPayload("receipt.create", withQty(q));
    assert.equal(r.ok, false, String(q));
    assert.equal(r.body.message, "quantity must be a whole number from 1 to 999.");
  }
  for (const name of ["receipt.create with the largest quantity, 999"]) assert.ok(contractVectors.actions.valid.some((v) => v.name === name));
  for (const name of ["receipt line with half a unit", "receipt line with a quantity of 0", "receipt line with a negative quantity", "receipt line with a quantity of 1000"]) {
    assert.ok(contractVectors.actions.invalid.some((v) => v.name === name), name);
  }
  const ios = await readFile(new URL("../../ios/ClearlistTests/InboxContractVectors.json", import.meta.url), "utf8");
  assert.equal(ios, await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"), "the two vector copies are identical");
  const icsIos = await readFile(new URL("../../ios/ClearlistTests/IcsImportVectors.json", import.meta.url), "utf8");
  assert.equal(icsIos, await readFile(new URL("./ics-import-vectors.json", import.meta.url), "utf8"), "the ICS vector copies are identical");
  // The same answers from the database's twin.
  const w = await workerFixture();
  try {
    for (const q of [undefined, 1, 999, 0, 1.5, -1, 1000, "2", null]) {
      const ts = validateActionPayload("receipt.create", withQty(q));
      assert.equal(await w.serviceCall("inbox_action_payload_error", { p_kind: "receipt.create", p_payload: JSON.stringify(withQty(q)) }), ts.ok ? null : ts.body.message, String(q));
    }
  } finally { await w.db.close(); }
});

// ---------------------------------------------------------------- the worker: typed drafts stored, never applied; the export

const pageUrl = "https://casalumen.example/visit";
const TYPED_KINDS = new Set(TYPED_DRAFT_KINDS);
const draftRows = async (w, importId) => (await w.db.query("SELECT * FROM inbox_typed_drafts WHERE import_id = $1 ORDER BY extraction_version, ordinal", [importId])).rows;

test("the worker stores a place's typed draft under its lease, behind its flag, and never applies it", async () => {
  const w = await workerFixture();
  try {
    w.pages.set(pageUrl, pageWith([restaurantLd], { title: "Casa Lumen" }));
    const e = await w.submitUrl(owner, pageUrl);
    await w.run();
    const rows = await draftRows(w, e.import_id);
    assert.equal(rows.length, 1);
    assert.deepEqual([rows[0].kind, rows[0].flag, rows[0].state, rows[0].ordinal], ["place.save", "domain:places", "held", 0]);
    assert.equal(rows[0].draft.name, "Casa Lumen");
    assert.equal(rows[0].draft.category, "restaurant");
    assert.equal(validateTypedDraft("place.save", rows[0].draft).ok, true);
    const actions = await w.actions(e.import_id);
    assert.deepEqual(actions.map((a) => [a.kind, a.state, a.policy]), [["list.add_link", "proposed", "review"]]);
    assert.ok(actions.every((a) => !TYPED_KINDS.has(a.kind)), "no action of a typed kind exists");
    assert.equal(rows[0].extraction_version, (await w.extractions(e.import_id)).at(-1).version);
    assert.equal((await w.events(e.import_id)).find((x) => x.event === "worker.processed").detail.typed_drafts, 1);
    // The database refuses to approve an action of a typed kind, whatever the worker does.
    const refused = await w.serviceCall("inbox_action_payload_error", { p_kind: "place.save", p_payload: JSON.stringify(rows[0].draft) });
    assert.match(refused, /Unknown action kind/);
  } finally { await w.db.close(); }
});

test("the worker stores a due invoice's reminder and a shop receipt's budget entry; a restaurant bill stores two actions and no draft", async () => {
  const simulator = (body) => {
    const task = Object.entries(SCHEMAS).find(([, s]) => s === body.output_config.format.schema)?.[0];
    const answer = task === "classify" ? benchReplies.classify.restaurant : task?.startsWith("combined") ? combinedReply(benchReplies.classify.restaurant, benchReplies.extract.restaurant, task) : task === "receipt" ? benchReplies.extract.restaurant : null;
    return cannedMessage(body, answer ?? emptyReply(body.output_config.format.schema));
  };
  const w = await workerFixture({ simulator });
  try {
    w.pages.set("https://bills.example/inv", pageWith([invoiceLd()], { title: "Your bill" }));
    w.pages.set("https://shop.example/order", pageWith([{ "@type": "Order", seller: { name: "Lamp & Co" }, orderDate: "2026-12-10", priceCurrency: "GBP", price: "9.00",
      acceptedOffer: [{ itemOffered: { name: "Bulb" }, price: "9.00", priceCurrency: "GBP" }] }]));
    const inv = await w.submitUrl(owner, "https://bills.example/inv");
    const order = await w.submitUrl(owner, "https://shop.example/order");
    const meal = await w.submitText(owner, restaurantText);
    await w.run();
    const [reminder] = await draftRows(w, inv.import_id);
    assert.deepEqual([reminder.kind, reminder.flag, reminder.state], ["reminder.suggest", "domain:invoices", "held"]);
    assert.equal(reminder.draft.amount_minor, 12040);
    assert.deepEqual((await w.actions(inv.import_id)).map((a) => [a.kind, a.policy, a.state, a.payload.items]),
      [["list.add_items", "review", "proposed", [{ name: "Northwind Utilities, £120.40" }]]], "a due invoice is no expense: a line the person can keep or dismiss");
    assert.equal((await w.importRow(inv.import_id)).status, "needs_review");
    const [budget] = await draftRows(w, order.import_id);
    assert.deepEqual([budget.kind, budget.flag, budget.draft], ["budget.expense", "domain:budget", { merchant: "Lamp & Co", purchased_on: "2026-12-10", currency: "GBP", total_minor: 900 }]);
    assert.deepEqual((await w.actions(order.import_id)).map((a) => [a.kind, a.policy]), [["receipt.create", "review"]]);
    const rows = await w.actions(meal.import_id);
    assert.deepEqual(rows.map((a) => [a.ordinal, a.kind, a.state, a.policy]), [[0, "expense.create", "proposed", "review"], [1, "bill.draft_split", "proposed", "review"]]);
    assert.equal(rows[0].payload.new_ids.bill, rows[1].payload.new_ids.bill, "one bill id; only one of the two can be applied");
    assert.equal((await draftRows(w, meal.import_id)).length, 0);
    assert.equal((await w.importRow(meal.import_id)).status, "needs_review");
  } finally { await w.db.close(); }
});

test("in V2 a restaurant bill is a receipt as well: its own ids, and what it can become in Bills is still theirs to choose", async () => {
  const simulator = (body) => {
    const task = Object.entries(SCHEMAS).find(([, s]) => s === body.output_config.format.schema)?.[0];
    const answer = task === "understand" ? { sensitive: "none", helper: "receipt", subjects: [] } : task === "receipt" ? benchReplies.extract.restaurant : null;
    return cannedMessage(body, answer ?? emptyReply(body.output_config.format.schema));
  };
  const w = await workerFixture({ simulator });
  try {
    for (const flag of [DESTINATIONS_FLAG, UNIVERSAL_FLAG]) await w.enable(flag);
    const meal = await w.submitText(owner, restaurantText);
    await w.run();
    const rows = await w.actions(meal.import_id);
    assert.deepEqual(rows.map((a) => [a.ordinal, a.kind, a.state, a.policy]),
      [[0, "expense.create", "proposed", "review"], [1, "bill.draft_split", "proposed", "review"], [2, "receipt.create", "proposed", "review"]]);
    const { payload } = rows[2];
    assert.deepEqual([payload.merchant, payload.purchased_on, payload.currency, payload.total_minor, payload.items.length], ["The Copper Pot Bistro", "2026-11-27", "GBP", 5280, 4]);
    assert.ok(payload.new_ids.receipt && payload.new_ids.bill === undefined, "saving it takes nothing from the other two");
    assert.deepEqual(rows[2].match.policy_reasons, rows[0].match.policy_reasons);
    // What the phone reads before it saves a receipt without asking (InboxSelfFiling).
    for (const hold of ["possible_duplicate", "possible_amendment", "validation_failed", "conflict", "shared_target"]) assert.ok(!rows[2].match.policy_reasons.includes(hold), hold);
  } finally { await w.db.close(); }
});

test("shopping lists from the bench reach review through the worker with no model call", async () => {
  const w = await workerFixture();
  try {
    const e = await w.submitText(owner, await text("shopping-list.txt"));
    await w.run();
    assert.equal(w.model.sends.length, 0);
    assert.equal(w.model.counts, 0);
    const [action] = await w.actions(e.import_id);
    assert.deepEqual([action.kind, action.policy, action.state, action.payload.items.length], ["list.add_items", "review", "proposed", 5]);
    assert.ok(action.match.policy_reasons.includes("list_needs_target"));
    assert.equal((await w.importRow(e.import_id)).status, "needs_review");
    // S1-15a reserves lazily, before the first model call: this import made none, so no task exists and nothing is charged.
    assert.equal(await w.taskOf(e.import_id), undefined, "nothing reserved, nothing charged");
  } finally { await w.db.close(); }
});

test("a calendar file shared as text is filed as plans for review, with no model call", async () => {
  const w = await workerFixture();
  try {
    const v = icsVectors.vectors.find((x) => x.name.startsWith("a TZID=Europe/Paris event with a LOCATION, in winter"));
    const e = await w.submitText(owner, v.ics);
    await w.run();
    assert.equal(w.model.sends.length, 0);
    const [action] = await w.actions(e.import_id);
    assert.equal(action.kind, "trip.add_plans");
    assert.deepEqual(action.payload.plans, v.expect.plans.map((p) => p));
  } finally { await w.db.close(); }
});

test("the export holds each import's typed drafts, held or superseded, and nobody else's", async () => {
  const w = await workerFixture();
  try {
    w.pages.set(pageUrl, pageWith([restaurantLd], { title: "Casa Lumen" }));
    w.pages.set("https://other.example/p", pageWith([{ "@type": "Museum", name: "Theirs" }], { title: "Theirs" }));
    const mine = await w.submitUrl(owner, pageUrl);
    const text2 = await w.submitText(owner, "just a note, nothing to read");
    const theirs = await w.submitUrl(other, "https://other.example/p");
    await w.run();
    const page1 = (await w.db.query("SELECT public.clearlist_inbox_export($1, NULL, 25) AS r", [owner])).rows[0].r;
    const entry = page1.imports.find((i) => i.import.id === mine.import_id);
    assert.equal(entry.typed_drafts.length, 1);
    const stored = (await draftRows(w, mine.import_id))[0];
    const { id, owner_id, import_id, extraction_version, ordinal, kind, flag, draft, state } = entry.typed_drafts[0];
    assert.deepEqual({ id, owner_id, import_id, extraction_version, ordinal, kind, flag, draft, state },
      { id: stored.id, owner_id: stored.owner_id, import_id: stored.import_id, extraction_version: stored.extraction_version, ordinal: stored.ordinal,
        kind: stored.kind, flag: stored.flag, draft: stored.draft, state: stored.state }, "the row as stored");
    assert.deepEqual(page1.imports.find((i) => i.import.id === text2.import_id).typed_drafts, []);
    assert.ok(page1.imports.every((i) => i.typed_drafts.every((d) => d.owner_id === owner)));
    assert.ok(page1.imports.every((i) => i.import.id !== theirs.import_id), "nobody else's import");
    assert.equal((await draftRows(w, theirs.import_id)).length, 1, "their draft exists, and is in their export only");
    // A superseded draft is exported too: a second version without it.
    await w.db.query("UPDATE inbox_typed_drafts SET state = 'superseded' WHERE import_id = $1", [mine.import_id]);
    const page2 = (await w.db.query("SELECT public.clearlist_inbox_export($1, NULL, 25) AS r", [owner])).rows[0].r;
    assert.equal(page2.imports.find((i) => i.import.id === mine.import_id).typed_drafts[0].state, "superseded");
    // The signed-in owner's own RPC and the service twin give the same entry.
    const twin = await w.svc("inbox_export_for", { p_owner: owner });
    assert.equal(twin.ok, true);
    assert.equal(twin.data.imports.find((i) => i.import.id === mine.import_id).typed_drafts.length, 1);
  } finally { await w.db.close(); }
});

test("a consent-held import stores no typed draft, and the writer is not called", async () => {
  const w = await workerFixture({ consent: false });
  try {
    w.pages.set(pageUrl, pageWith([restaurantLd], { title: "Casa Lumen" }));
    const e = await w.submitUrl(owner, pageUrl);
    await w.run();
    assert.equal((await w.importRow(e.import_id)).status, "consent_held");
    assert.equal((await draftRows(w, e.import_id)).length, 0, "a consent-held import stores no draft");
    assert.equal(w.client.calls.filter(([fn]) => fn === "inbox_worker_write_drafts").length, 0);
  } finally { await w.db.close(); }
});

// ---------------------------------------------------------------- no invented fields

test("no invented fields: every deterministic draft's values are on its evidence, and a typed draft is a closed object with nothing null", async () => {
  const sources = [
    page([restaurantLd], { title: "Casa Lumen" }), page([invoiceLd()]), page([{ "@type": "MusicEvent", name: "Gig", startDate: "2027-05-14T19:30:00+01:00" }]),
    input({ text: await text("shopping-list.txt") }), icsInput(icsVectors.vectors[5]),
    page([{ "@type": "Order", seller: { name: "Lamp & Co" }, orderDate: "2026-12-10", priceCurrency: "GBP", price: "9.00", acceptedOffer: [{ itemOffered: { name: "Bulb" }, price: "9.00", priceCurrency: "GBP" }] }]),
  ];
  for (const inp of sources) {
    const s = await settle(inp);
    assert.equal(s.route.reason, "deterministic");
    const v = s.route.extraction.validation;
    assert.deepEqual(v.abstained, [], "the parser prints nothing the validator drops");
    assert.ok(Object.values(s.route.extraction.evidence).every((e) => e.verified && e.quote.length > 0));
    for (const t of s.typed) {
      assert.deepEqual(Object.entries(t.draft).filter(([, x]) => x === null || x === undefined || x === ""), []);
      assert.ok(validateTypedDraft(t.kind, t.draft).ok);
      assert.equal(validateTypedDraft(t.kind, { ...t.draft, extra: 1 }).ok, false);
      assert.equal(validateTypedDraft(t.kind, { ...t.draft, owner_id: owner }).ok, false);
    }
    for (const a of s.actions) assert.ok(validateActionPayload(a.kind, payloadOf(a)).ok);
  }
  // An invoice that prints no amount at all is not a draft; a place with no address keeps only what is printed.
  const bareInv = ALL_ADAPTERS.invoice.deterministic(page([invoiceLd({ paymentDueDate: undefined, totalPaymentDue: undefined })]));
  assert.equal(validateDraft("invoice", bareInv.raw, { haystack: prepareSource(input({ text: bareInv.evidence })).evidence, locale: "en_GB", capturedDay: "2026-12-18", url: null, flags: [] }).draft, null);
  const noAddress = await settle(page([{ "@type": "Restaurant", name: "Plain Cafe" }]));
  assert.deepEqual(noAddress.typed[0].draft, { name: "Plain Cafe", url: "https://example.test/page", category: "restaurant" });
});
