import assert from "node:assert/strict";
import test from "node:test";
import { randomUUID } from "node:crypto";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { matchFacts, tripFacts, factsOf } from "../functions/_shared/inbox/match.ts";
import { allocateIds, decide, fromRoute, overwrittenEdits, preserveEdits } from "../functions/_shared/inbox/policy.ts";
import { prepareSource, localDay } from "../functions/_shared/inbox/prompts.ts";
import { routeImport } from "../functions/_shared/inbox/router.ts";
import { validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { budgetDraft, placeDraft, proposeFor, SLICE_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { fixture, manifest, POLICY, REPLIES, SONNET } from "./inbox-replies.mjs";

// The §8 policy matrix, one row per case (S1-09; ACCEPTANCE §1.14, §1.34, §3.28, §4.1-§4.4). Each row is run twice, in
// the default (review) column and in the auto column (opted in, `auto_file` flag on, threshold met), and says what the
// matrix says for both. Inputs come from real extractions of the fixtures: nothing here calls a model or the network.

const NO_MODEL = { countTokens() { throw new Error("no model"); }, send() { throw new Error("no model"); } };
const deps = { adapters: SLICE_ADAPTERS, client: NO_MODEL, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY };
const input = (over = {}) => ({ kind: "text", text: null, url: null, title: null, file: null, capturedAt: manifest.captured_at, timeZone: manifest.time_zone, locale: manifest.locale, structured: null, ...over });
const page = (jsonLd, meta = {}, url = "https://example.test/page") => input({ kind: "url", url, structured: { jsonLd, meta } });

const flightLd = { "@type": "FlightReservation", reservationNumber: "QX7RTZ", reservationFor: { "@type": "Flight", flightNumber: "214", airline: { name: "Skylark Air", iataCode: "SK" },
  departureAirport: { name: "London Gatwick" }, departureTime: "2027-01-12T07:45:00+00:00", arrivalAirport: { name: "Lisbon Humberto Delgado" }, arrivalTime: "2027-01-12T11:05:00+00:00" } };
const recipeLd = { "@type": "Recipe", name: "Pancakes", recipeYield: "4", recipeIngredient: ["200g flour", "2 eggs"], recipeInstructions: ["Whisk.", "Fry."] };

/** A routed, proposed extraction ready for the policy. */
async function routed(inp, domain) {
  const route = await routeImport(inp, deps);
  assert.equal(route.status, "extracted", `${domain} routes`);
  return { route, inp, action: proposeFor(domain, route.extraction.draft, inp), facts: factsOf(domain, route.extraction.draft, route.extraction.evidence, inp.url) };
}
async function modelRouted(id, domain, reply = REPLIES[id]) {
  const inp = await fixture(id);
  const v = validateDraft(domain, reply, { haystack: prepareSource(inp).evidence, locale: inp.locale, capturedDay: localDay(inp.capturedAt, inp.timeZone), url: inp.url, flags: [] });
  const route = { status: "extracted", domain, sensitive: null, flags: v.validation.flags, mustReview: v.validation.level !== "verified" || v.validation.flags.length > 0,
    extraction: { kind: "model", draft: v.draft, validation: v.validation, evidence: v.evidence } };
  return { route, inp, action: proposeFor(domain, v.draft, inp), facts: factsOf(domain, v.draft, v.evidence, inp.url) };
}

const DEFAULT = { consent: true, quota: "ok", autoFile: false, flagsOn: [], thresholdMet: false, match: null, duplicate: false };
const AUTO = { ...DEFAULT, autoFile: true, flagsOn: ["auto_file"], thresholdMet: true };
const policyFor = (r, extra = {}) => ({ ...fromRoute(r.route), action: r.action, ...extra });
const both = (r, extra = {}) => [decide(policyFor(r, { ...DEFAULT, ...extra })), decide(policyFor(r, { ...AUTO, ...extra }))];

const booking = await routed(page([flightLd]), "booking");
const receipt = await modelRouted("receipt", "receipt");
const recipeDet = await routed(page([recipeLd], {}, "https://recipes.example/p"), "recipe");
const link = await routed(page([], { title: "Sourdough guide" }, "https://blog.example/s"), "link");
const privateTrip = (id, plans) => ({ ref: { kind: "shared_trip", id }, facts: tripFacts(plans), label: id });
const privateImport = (id, facts, tripId) => ({ ref: { kind: "import", id }, facts, label: id, tripId });

test("the baseline: with every gate open, a verified booking, a reconciled grocery receipt and a JSON-LD recipe go ready", () => {
  for (const [name, r] of [["booking", booking], ["receipt", receipt], ["recipe", recipeDet]]) {
    const d = decide(policyFor(r, AUTO));
    assert.deepEqual([d.status, d.policy, d.reasons], ["ready", "auto", []], name);
  }
});

// ---------------------------------------------------------------- one row per matrix case

test("row: an exact duplicate is `duplicate` in both columns: nothing proposed, nothing charged", () => {
  for (const d of both(booking, { duplicate: true })) assert.deepEqual([d.status, d.policy, d.action, d.reasons], ["duplicate", "review", null, ["duplicate"]]);
});

test("row: a booking that matches one trip by reference goes to review by default and is filed when opted in", () => {
  const mine = privateImport("imp-1", booking.facts, "11111111-1111-4111-8111-111111111111");
  const [def, auto] = both(booking, { match: matchFacts(booking.facts, [{ ...mine, facts: { ...booking.facts } }]) });
  assert.deepEqual([def.status, def.policy], ["needs_review", "review"]);
  assert.deepEqual([auto.status, auto.policy, auto.reuseTripId], ["ready", "auto", "11111111-1111-4111-8111-111111111111"]);
  const filed = allocateIds(auto.action, randomUUID, auto.reuseTripId);
  assert.equal(filed.value.payload.new_ids.trip, "11111111-1111-4111-8111-111111111111");
});

test("row: a booking that matches no trip: review with a draft trip ready by default, a private draft trip when opted in", () => {
  const [def, auto] = both(booking, { match: matchFacts(booking.facts, []) });
  assert.deepEqual([def.status, def.policy, def.question], ["needs_review", "review", null]);
  assert.deepEqual([auto.status, auto.policy], ["ready", "auto"]);
  assert.ok(auto.action.payload.new_trip && auto.action.newIds.trip, "the draft trip travels with the action");
  assert.equal(auto.reuseTripId, null);
});

test("row: a booking that matches several trips is one focused question in both columns", () => {
  const plans = [{ kind: "hotel", start: "2027-01-13", end: "2027-01-17", place: "Lisbon" }];
  const match = matchFacts(booking.facts, [privateTrip("a", plans), privateTrip("b", plans)]);
  assert.equal(match.outcome, "several");
  for (const d of both(booking, { match })) {
    assert.deepEqual([d.status, d.policy, d.reasons], ["needs_review", "review", ["ambiguous_target"]]);
    assert.equal(d.question.kind, "which_trip");
    assert.deepEqual(d.question.options.map((o) => o.id), ["a", "b"]);
  }
});

test("row: a shared trip or list target is review in both columns (it would be a collaborative change)", () => {
  const match = matchFacts(booking.facts, [privateTrip("shared", [{ start: "2027-01-12", end: "2027-01-18", place: "Lisbon" }])]);
  assert.equal(match.matches[0].ref.kind, "shared_trip");
  for (const d of both(booking, { match })) assert.deepEqual([d.status, d.policy, d.reasons], ["needs_review", "review", ["shared_target"]]);
});

test("row: a conflict with an existing plan is review showing both, in both columns", () => {
  const match = matchFacts(booking.facts, [privateImport("moved", { ...booking.facts, start: "2027-05-01", end: "2027-05-04" })]);
  assert.equal(match.outcome, "abstain");
  for (const d of both(booking, { match })) {
    assert.deepEqual([d.status, d.policy, d.showBoth], ["needs_review", "review", true]);
    assert.ok(d.reasons.includes("conflict"));
  }
});

test("row: touching a user-edited field is review showing both; the edit is kept, never overwritten", () => {
  const previous = structuredClone(booking.action.payload);
  previous.plans[0].title = "My flight to Lisbon";
  const edit = { previous, edited: ["plans[0].title"] };
  assert.deepEqual(overwrittenEdits(previous, booking.action.payload, edit.edited), ["plans[0].title"]);
  for (const d of both(booking, { edit })) {
    assert.deepEqual([d.status, d.policy, d.showBoth, d.fieldFlags], ["needs_review", "review", true, ["plans[0].title"]]);
    assert.ok(d.reasons.includes("user_edited"));
    assert.equal(d.action.payload.plans[0].title, "My flight to Lisbon", "the user's title survives the new extraction");
    assert.equal(d.action.payload.plans[0].reference, "QX7RTZ", "the other fields are the new ones");
  }
  const untouched = { previous: structuredClone(booking.action.payload), edited: ["plans[0].title"] };
  assert.equal(decide(policyFor(booking, { ...AUTO, edit: untouched })).policy, "auto", "an edit the new action agrees with is no conflict");
});

test("preserveEdits puts back only the edited paths, at any depth, without touching the original", () => {
  const previous = { merchant: "Mine", items: [{ name: "Milk", total_minor: 100 }, { name: "Eggs", total_minor: 200 }], total_minor: 300 };
  const next = { merchant: "SHOP LTD", items: [{ name: "MILK 2L", total_minor: 100 }, { name: "EGGS", total_minor: 200 }], total_minor: 300 };
  const merged = preserveEdits(previous, next, ["merchant", "items[1].name"]);
  assert.deepEqual(merged, { merchant: "Mine", items: [{ name: "MILK 2L", total_minor: 100 }, { name: "Eggs", total_minor: 200 }], total_minor: 300 });
  assert.equal(next.merchant, "SHOP LTD");
});

test("row: a grocery receipt whose totals reconcile is review by default and filed when opted in; its budget draft waits behind domain:budget", () => {
  assert.equal(receipt.route.extraction.validation.checks.totals, "ok");
  const typed = [{ kind: "budget.expense", flag: "domain:budget" }];
  const [def, auto] = both(receipt, { typedDrafts: typed });
  assert.deepEqual([def.status, def.policy], ["needs_review", "review"]);
  assert.deepEqual([auto.status, auto.policy], ["ready", "auto"]);
  assert.deepEqual(auto.typedDrafts, [{ kind: "budget.expense", flag: "domain:budget", enabled: false }], "stored, but not enabled: no budget module");
  const on = decide(policyFor(receipt, { ...AUTO, flagsOn: ["auto_file", "domain:budget"], typedDrafts: typed }));
  assert.equal(on.typedDrafts[0].enabled, true);
  assert.equal(budgetDraft(receipt.route.extraction.draft).flag, "domain:budget");
});

test("row: totals, currency or date failing validation is review with the field flagged, in both columns", async () => {
  const bad = await modelRouted("receipt", "receipt", { ...REPLIES.receipt, savings: { amount: null, quote: "" } }); // lines add up to 9.90, not 9.40
  assert.equal(bad.route.extraction.validation.checks.totals, "mismatch");
  for (const d of both(bad)) {
    assert.deepEqual([d.status, d.policy], ["needs_review", "review"]);
    assert.ok(d.fieldFlags.includes("total_minor") && d.reasons.includes("validation_failed"));
  }
  const badCurrency = await modelRouted("receipt", "receipt", { ...REPLIES.receipt, currency: "XYZ" });
  const badDate = await modelRouted("receipt", "receipt", { ...REPLIES.receipt, date: { value: "2026-12-17", quote: "Time: 18:42" } });
  assert.ok(decide(policyFor(badCurrency, AUTO)).fieldFlags.includes("currency"));
  assert.ok(decide(policyFor(badDate, AUTO)).fieldFlags.includes("purchased_on"));
  for (const r of [badCurrency, badDate]) assert.equal(decide(policyFor(r, AUTO)).policy, "review");
});

test("row: a receipt that has no line items to reconcile against is review even when everything else is clean", async () => {
  const noItems = await modelRouted("receipt", "receipt", { ...REPLIES.receipt, items: [], savings: { amount: null, quote: "" } });
  assert.equal(noItems.route.extraction.validation.checks.totals, "unchecked");
  assert.deepEqual([decide(policyFor(noItems, AUTO)).policy, decide(policyFor(noItems, AUTO)).reasons], ["review", ["totals_unchecked"]]);
});

test("row: a recipe with JSON-LD is review by default; opted in, the recipe is saved and its shopping suggestions stay in review", () => {
  const [def, auto] = both(recipeDet);
  assert.deepEqual([def.status, def.policy], ["needs_review", "review"]);
  assert.deepEqual([auto.status, auto.policy, auto.reviewOnlyFields], ["ready", "auto", ["suggested_items"]]);
  assert.ok(auto.action.payload.suggested_items.length > 0, "the suggestions travel with the action, held for the person");
});

test("row: a recipe read from text or a screenshot (not JSON-LD) is review in both columns", async () => {
  const text = await modelRouted("recipe", "recipe");
  assert.equal(text.route.extraction.validation.level, "verified");
  for (const d of both(text)) assert.deepEqual([d.status, d.policy], ["needs_review", "review"]);
  assert.deepEqual(decide(policyFor(text, AUTO)).reasons, ["recipe_not_structured"]);
});

test("row: an other link, a restaurant split, a payment and an invoice are review in both columns", () => {
  for (const d of both(link)) assert.deepEqual([d.status, d.policy], ["needs_review", "review"]);
  assert.deepEqual(decide(policyFor(link, AUTO)).reasons, ["link_needs_list"]);
  for (const [domain, reason] of [["restaurant_split", "split"], ["payment", "payment"], ["invoice", "invoice"]]) {
    for (const d of both(booking, { domain })) assert.deepEqual([d.policy, d.reasons], ["review", [reason]], domain);
  }
});

test("row: a sensitive class (health, identity, bank, legal) is review in both columns, with no action", () => {
  for (const sensitive of ["health", "identity", "bank", "legal"]) {
    for (const d of both(booking, { sensitive })) assert.deepEqual([d.status, d.policy, d.action, d.reasons], ["needs_review", "review", null, ["sensitive"]], sensitive);
  }
});

test("row: low evidence is review in both columns: a partial draft, a flag, an unverified source, or only the model's own confidence", () => {
  const partial = { ...booking.route, extraction: { ...booking.route.extraction, validation: { ...booking.route.extraction.validation, level: "partial" } }, mustReview: true };
  assert.ok(decide({ ...policyFor({ ...booking, route: partial }, AUTO) }).reasons.includes("low_evidence"));
  const flagged = decide(policyFor(booking, { ...AUTO, flags: ["injection_suspected"] }));
  assert.deepEqual([flagged.policy, flagged.reasons], ["review", ["low_evidence"]]);
  const unverified = decide(policyFor(booking, { ...AUTO, validation: { ...booking.route.extraction.validation, level: "unverifiable" } }));
  assert.equal(unverified.policy, "review");
  // The model says it is certain; nothing verified backs it. Confidence is read for nothing.
  const sure = decide(policyFor(booking, { ...AUTO, validation: { ...booking.route.extraction.validation, level: "unverifiable" }, mustReview: true, modelConfidence: 1 }));
  assert.deepEqual([sure.policy, sure.reasons], ["review", ["low_evidence"]]);
  const lowConf = decide(policyFor(booking, { ...AUTO, modelConfidence: 0 }));
  assert.equal(lowConf.policy, "auto", "and a low self-reported confidence doesn't veto verified evidence either: it is never read");
});

test("row: no consent is consent_held and out of tasks is quota_held, in both columns", () => {
  for (const d of both(booking, { consent: false })) assert.deepEqual([d.status, d.reasons, d.action], ["consent_held", ["consent_missing"], null]);
  for (const d of both(booking, { quota: "held" })) assert.deepEqual([d.status, d.reasons, d.action], ["quota_held", ["quota_held"], null]);
});

test("row: an external action (book, pay, message, invite) is never done: a text suggestion only, in both columns", () => {
  for (const d of both(booking, { external: true })) {
    assert.deepEqual([d.status, d.policy, d.suggestionOnly, d.action], ["needs_review", "review", true, null]);
    assert.deepEqual(d.reasons, ["external_action"]);
  }
});

// ---------------------------------------------------------------- the auto gates, and what no gate can open

test("auto needs every gate: the opt-in, the auto_file flag and the domain threshold", () => {
  const cases = [[{ autoFile: false }, "not_opted_in"], [{ flagsOn: [] }, "auto_file_off"], [{ thresholdMet: false }, "threshold_not_met"]];
  for (const [over, reason] of cases) {
    const d = decide(policyFor(booking, { ...AUTO, ...over }));
    assert.deepEqual([d.policy, d.reasons], ["review", [reason]]);
  }
});

test("auto never files an action that lacks a dated anchor: a booking without a start time is review", async () => {
  const bare = await routed(page([{ "@type": "FlightReservation", reservationNumber: "ZZ9PLU" }]), "booking");
  assert.deepEqual([decide(policyFor(bare, AUTO)).policy, decide(policyFor(bare, AUTO)).reasons], ["review", ["unanchored"]]);
});

test("a failed or empty extraction proposes nothing: review, with no action", () => {
  const failed = decide({ ...policyFor(booking, AUTO), status: "failed" });
  assert.deepEqual([failed.policy, failed.action, failed.reasons], ["review", null, ["extraction_failed"]]);
  const none = decide({ ...policyFor(booking, AUTO), action: null });
  assert.deepEqual([none.policy, none.reasons], ["review", ["no_action"]]);
  assert.equal(decide({ ...policyFor(booking, AUTO), domain: "unknown", status: "review" }).policy, "review");
});

test("a receipt that looks like one already imported is review (a likely duplicate), never auto", () => {
  const match = matchFacts(receipt.facts, [{ ref: { kind: "import", id: "earlier" }, facts: { ...receipt.facts } }]);
  assert.equal(match.outcome, "one");
  const d = decide(policyFor(receipt, { ...AUTO, match }));
  assert.deepEqual([d.policy, d.reasons], ["review", ["possible_duplicate"]]);
});

test("no setting, flag or match can make sensitive, shared, external or payment content automatic", () => {
  const everything = { ...AUTO, flagsOn: ["auto_file", "domain:budget", "domain:places", "domain:invoices"], match: null };
  for (const extra of [{ sensitive: "bank" }, { external: true }, { domain: "payment" }, { domain: "invoice" }, { domain: "restaurant_split" }, { consent: false }, { quota: "held" }, { duplicate: true }]) {
    const d = decide(policyFor(booking, { ...everything, ...extra }));
    assert.ok(d.status !== "ready" && d.policy !== "auto", JSON.stringify(extra));
  }
});

test("typed drafts for places sit behind domain:places and are stored either way", () => {
  const placeLink = link;
  const draft = { kind: "place", url: "https://x.example/", title: "Casa", description: null, place: { name: "Casa", address: null, city: "Porto", country: null } };
  const typed = [{ kind: placeDraft(draft).kind, flag: placeDraft(draft).flag }];
  const d = decide(policyFor(placeLink, { ...AUTO, typedDrafts: typed }));
  assert.deepEqual(d.typedDrafts, [{ kind: "place.save", flag: "domain:places", enabled: false }]);
  assert.equal(d.policy, "review");
});

// ---------------------------------------------------------------- allocation

test("allocateIds gives every record a fresh id and the payload passes the v1 contract; a trip id is reused when told", () => {
  for (const r of [booking, receipt, recipeDet, link]) {
    const a = allocateIds(r.action, randomUUID);
    assert.ok(a.ok, r.action.kind);
    assert.ok(validateActionPayload(a.value.kind, a.value.payload).ok);
  }
  const twice = [allocateIds(booking.action, randomUUID).value.payload, allocateIds(booking.action, randomUUID).value.payload];
  assert.notEqual(twice[0].new_ids.plans[0], twice[1].new_ids.plans[0]);
  const bad = allocateIds({ ...receipt.action, payload: { ...receipt.action.payload, currency: "gbp" } }, randomUUID);
  assert.equal(bad.ok, false, "a payload the contract refuses is never stored");
});
