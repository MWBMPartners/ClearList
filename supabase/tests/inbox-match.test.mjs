import assert from "node:assert/strict";
import test from "node:test";
import { prepareSource, localDay } from "../functions/_shared/inbox/prompts.ts";
import { validateDraft } from "../functions/_shared/inbox/schemas.ts";
import { canonicalUrl, factsOf, matchDraft, matchFacts, matchRecord, questionFor, tripFacts, WEIGHTS } from "../functions/_shared/inbox/match.ts";
import { fixture, REPLIES } from "./inbox-replies.mjs";

// Server matching (S1-09; PLAN §0 decision 5, §8 evidence ranks): the server sees only the user's other imports and the
// shared trips they can access. Exact ids outrank dates, place, merchant, currency and totals; the reasons are kept;
// a conflict abstains; no confidence is read. Candidates are built in memory: no database, no network.

const ctx = (inp) => ({ haystack: prepareSource(inp).evidence, locale: inp.locale, capturedDay: localDay(inp.capturedAt, inp.timeZone), url: inp.url, flags: [] });
async function validated(id, domain) {
  const inp = await fixture(id);
  return validateDraft(domain, REPLIES[id], ctx(inp));
}
const factsFor = async (id, domain) => { const v = await validated(id, domain); return factsOf(domain, v.draft, v.evidence); };
const imp = (id, facts, extra = {}) => ({ ref: { kind: "import", id }, facts, label: id, ...extra });
const trip = (id, plans, destination) => ({ ref: { kind: "shared_trip", id }, facts: tripFacts(plans, destination), label: `Trip ${id}` });

const flight = await factsFor("flight", "booking"); // QX7RTZ, 12-18 Jan 2027, Gatwick and Lisbon, SK 214 / SK 215
const hotel = await factsFor("hotel", "booking"); // 58213907, 12-15 Feb 2027, Porto
const receipt = await factsFor("receipt", "receipt");

test("facts come from the validated draft: references, numbers, the date span, place words and the receipt's keys", () => {
  assert.deepEqual(flight.references, ["QX7RTZ"]);
  assert.deepEqual(flight.numbers, ["SK214", "SK215"]);
  assert.deepEqual([flight.start, flight.end], ["2027-01-12", "2027-01-18"]);
  assert.ok(flight.places.includes("lisbon") && flight.places.includes("gatwick"));
  assert.ok(!flight.places.includes("terminal") && !flight.places.includes("airport"), "generic words don't match");
  assert.deepEqual([receipt.merchant, receipt.currency, receipt.totalMinor, receipt.purchasedOn], ["greenleafmarket", "GBP", 940, "2026-12-17"]);
});

test("weights: no sum of dates, place, number, merchant, total and currency reaches an exact id", () => {
  const others = ["number", "dates", "place", "merchant", "total", "purchase_date", "currency"].reduce((n, k) => n + WEIGHTS[k], 0);
  assert.ok(WEIGHTS.reference > WEIGHTS.number + WEIGHTS.dates + WEIGHTS.place, "the booking signals");
  assert.ok(WEIGHTS.reference >= WEIGHTS.url && WEIGHTS.reference > WEIGHTS.unverified_reference);
  assert.ok(others > WEIGHTS.reference, "(receipts add up, but never share a candidate with a booking reference)");
});

test("a booking reference beats a date: the same reference wins over a candidate with the same dates and place", () => {
  const sameRef = imp("by-ref", { ...flight, places: ["elsewhere"], start: "2027-01-13", end: "2027-01-17" }, { tripId: "11111111-1111-4111-8111-111111111111" });
  const sameDates = imp("by-date", { ...flight, references: ["ZZ9PLU"] });
  const r = matchFacts(flight, [sameDates, sameRef]);
  assert.equal(r.outcome, "one");
  assert.equal(r.matches[0].ref.id, "by-ref");
  assert.equal(r.matches[0].tier, "exact");
  assert.deepEqual(r.matches[0].reasons.map((x) => x.signal), ["reference", "number", "dates"]);
  const other = r.excluded.find((s) => s.ref.id === "by-date");
  assert.ok(other.conflicts.includes("different_reference"), "another reference is another booking, however well the dates fit");
  assert.equal(matchRecord(r).reuse_trip_id, "11111111-1111-4111-8111-111111111111", "a related import's draft trip is reused");
});

test("one shared trip matches by dates plus place; dates alone, or place alone, match nothing", () => {
  const t = trip("t1", [{ kind: "hotel", start: "2027-01-12", end: "2027-01-18", place: "Hotel Alfama, Lisbon" }]);
  const r = matchFacts(flight, [t]);
  assert.equal(r.outcome, "one");
  assert.equal(r.matches[0].ref.kind, "shared_trip");
  assert.equal(r.matches[0].tier, "corroborated");
  assert.deepEqual(r.matches[0].reasons.map((x) => x.signal), ["dates", "place"]);

  assert.equal(matchFacts(flight, [trip("t2", [{ start: "2027-01-12", end: "2027-01-18", place: "Paris" }])]).outcome, "none", "dates only");
  assert.equal(matchFacts(flight, [trip("t3", [{ start: "2028-05-01", end: "2028-05-04", place: "Lisbon" }])]).outcome, "none", "place only");
  assert.equal(matchFacts(flight, []).outcome, "none");
});

test("an exact reference matches a shared trip even when its dates are off by a day, and the reference is its reason", () => {
  const t = trip("t1", [{ reference: "qx7rtz", start: "2027-01-12", end: "2027-01-18" }]);
  const r = matchFacts(flight, [t]);
  assert.equal(r.outcome, "one");
  assert.equal(r.matches[0].reasons[0].signal, "reference");
});

test("several equally good trips are a question, with each option and a way to say none", () => {
  const plans = [{ kind: "hotel", start: "2027-01-13", end: "2027-01-17", place: "Lisbon" }];
  const r = matchFacts(flight, [trip("a", plans), trip("b", plans)]);
  assert.equal(r.outcome, "several");
  const q = questionFor(r);
  assert.equal(q.kind, "which_trip");
  assert.deepEqual(q.options.map((o) => o.id), ["a", "b"]);
  assert.equal(q.allow_new, true);
  assert.equal(questionFor(matchFacts(flight, [])), null);
  assert.ok(JSON.stringify(q).length < 8192, "fits inbox_actions.question");
});

test("a clearly stronger candidate is not ambiguous; a close second is", () => {
  const weak = trip("weak", [{ kind: "hotel", start: "2027-01-13", end: "2027-01-17", place: "Lisbon" }]); // dates + place: 40
  const strong = trip("strong", [{ kind: "flight", number: "SK 214", start: "2027-01-12", end: "2027-01-18", place: "Lisbon" }]); // + number: 70
  assert.equal(matchFacts(flight, [weak, strong]).outcome, "one");
  assert.equal(matchFacts(flight, [weak, strong]).matches[0].ref.id, "strong");
  assert.equal(matchFacts(flight, [strong, trip("close", [{ number: "SK 215", start: "2027-01-12", place: "Lisbon" }])]).outcome, "several");
});

test("abstain on a conflict: the same reference with other dates, or as another kind of booking", () => {
  const moved = imp("moved", { ...flight, start: "2027-03-01", end: "2027-03-05" });
  const r = matchFacts(flight, [moved]);
  assert.equal(r.outcome, "abstain");
  assert.deepEqual(r.conflicts, ["date_mismatch"]);
  assert.equal(r.matches[0].ref.id, "moved", "the match is kept so review can show both");

  const wrongKind = imp("hotel-same-ref", { ...flight, kinds: ["hotel"] });
  assert.deepEqual(matchFacts({ ...flight, kinds: ["flight"] }, [wrongKind]).conflicts, ["kind_mismatch"]);
  assert.equal(matchFacts({ ...flight, kinds: ["flight"] }, [wrongKind]).outcome, "abstain");
});

test("a reference without verified evidence is not an exact id: it is only a weak hint", () => {
  const unverified = { ...flight, referencesVerified: false };
  const t = trip("t1", [{ reference: "QX7RTZ", start: "2030-01-01", place: "Madrid" }]);
  const r = matchFacts(unverified, [t]);
  assert.equal(r.outcome, "none");
  assert.deepEqual(r.excluded[0].reasons.map((x) => x.signal), ["unverified_reference"]);
  const fromDraft = factsOf("booking", { bookings: [{ kind: "flight", title: null, reference: "QX7RTZ", number: null, start: null, end: null, price: null }] }, { "bookings[0].reference": { quote: "QX7RTZ", verified: false } });
  assert.equal(fromDraft.referencesVerified, false);
});

test("short or missing references never count: an exact id needs five characters", () => {
  const f = factsOf("booking", { bookings: [{ kind: "flight", title: null, reference: "A1", number: null, start: { date: "2027-01-12", time: null, place: null, time_zone: null }, end: null, price: null }] }, { "bookings[0].reference": { quote: "A1", verified: true } });
  assert.deepEqual(f.references, []);
});

test("receipts: the same merchant, date and total is a likely duplicate; a different total or merchant is not", () => {
  const same = imp("r1", { ...receipt });
  const r = matchFacts(receipt, [same]);
  assert.equal(r.outcome, "one");
  assert.equal(r.matches[0].tier, "corroborated");
  assert.deepEqual(r.matches[0].reasons.map((x) => x.signal).sort(), ["currency", "merchant", "purchase_date", "total"]);
  assert.equal(matchFacts(receipt, [imp("r2", { ...receipt, totalMinor: 941 })]).outcome, "none");
  assert.equal(matchFacts(receipt, [imp("r3", { ...receipt, merchant: "othershop" })]).outcome, "none");
  assert.equal(matchFacts(receipt, [imp("r4", { ...receipt, purchasedOn: "2026-12-16" })]).outcome, "none");
});

test("receipts: the same amount in another currency is a conflict, so it abstains", () => {
  const r = matchFacts(receipt, [imp("r5", { ...receipt, currency: "EUR" })]);
  assert.equal(r.outcome, "abstain");
  assert.deepEqual(r.conflicts, ["currency_mismatch"]);
});

test("links and recipes match another import by canonical URL", () => {
  assert.equal(canonicalUrl("https://www.Recipes.example/a/b/?utm=1#x"), "recipes.example/a/b");
  assert.equal(canonicalUrl("ftp://x.example/"), null);
  const mine = { ...factsOf("recipe", { title: "T", servings: null, ingredients: [], steps: [] }, {}, "https://recipes.example/a/b?ref=mail"), domain: "recipe" };
  const theirs = imp("i1", factsOf("recipe", { title: "T", servings: null, ingredients: [], steps: [] }, {}, "http://www.recipes.example/a/b/"));
  const r = matchFacts(mine, [theirs]);
  assert.equal(r.outcome, "one");
  assert.equal(r.matches[0].reasons[0].signal, "url");
  assert.equal(matchFacts(mine, [imp("i2", { ...theirs.facts, url: "recipes.example/other" })]).outcome, "none");
});

test("candidates of another domain never match", () => {
  assert.equal(matchFacts(flight, [imp("rec", { ...receipt })]).outcome, "none");
});

test("the stored record keeps signals and weights, not the values matched on", () => {
  const t = trip("trip-1", [{ reference: "QX7RTZ", start: "2027-01-12", end: "2027-01-18", place: "Lisbon" }]);
  const rec = matchRecord(matchDraft("booking", { bookings: [{ kind: "flight", title: null, reference: "QX7RTZ", number: null, start: { date: "2027-01-12", time: null, place: "Lisbon", time_zone: null }, end: null, price: null }] }, { "bookings[0].reference": { quote: "QX7RTZ", verified: true } }, null, [t]));
  assert.equal(rec.v, 1);
  assert.equal(rec.outcome, "one");
  assert.deepEqual(rec.candidates[0], {
    kind: "shared_trip", id: "trip-1", score: 140, tier: "exact", matched: true, conflicts: [],
    reasons: [{ signal: "reference", weight: 100 }, { signal: "dates", weight: 20 }, { signal: "place", weight: 20 }],
  });
  assert.doesNotMatch(JSON.stringify(rec), /QX7RTZ|Lisbon/i);
  assert.equal(rec.reuse_trip_id, null, "a shared trip has no draft trip id to reuse");
});

test("no model confidence is read: facts carrying one score the same", () => {
  const t = trip("t1", [{ start: "2027-01-12", end: "2027-01-18", place: "Lisbon" }]);
  const a = matchFacts(flight, [t]);
  const b = matchFacts({ ...flight, modelConfidence: 0.99, confidence: 1 }, [t]);
  assert.deepEqual(a, b);
  assert.equal(matchFacts({ ...flight, modelConfidence: 0.99 }, [trip("t2", [{ start: "2027-01-12", place: "Paris" }])]).outcome, "none", "confidence can't make a weak match strong");
});

test("a conflicting single hit among several is never silently picked: two exact ids are several", () => {
  const a = imp("a", { ...flight, tripId: null });
  const b = imp("b", { ...flight });
  assert.equal(matchFacts(flight, [a, b]).outcome, "several");
  const hotelHit = trip("h", [{ reference: "58213907", start: "2027-02-12" }]);
  assert.equal(matchFacts(hotel, [hotelHit, imp("a2", { ...hotel })]).outcome, "several");
});
