import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { randomUUID } from "node:crypto";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { allocateIds } from "../functions/_shared/inbox/policy.ts";
import { prepareSource, localDay } from "../functions/_shared/inbox/prompts.ts";
import { formatISODuration, parseRecipeFromJsonLd, parseRecipeFromJsonLdValue } from "../functions/_shared/inbox/recipe-jsonld.ts";
import { routeImport } from "../functions/_shared/inbox/router.ts";
import { validateDraft } from "../functions/_shared/inbox/schemas.ts";
import {
  bookingAdapter, budgetDraft, linkAdapter, placeDraft, proposeBareLink, proposeFor, proposeReceipt, recipeAdapter, SLICE_ADAPTERS,
} from "../functions/_shared/inbox/adapters/index.ts";
import { extractJsonLdBlocks, extractStructured, fetchStructuredPage } from "../functions/_shared/safe-fetch/structured.ts";
import * as sharedFetch from "../functions/_shared/safe-fetch/fetch.ts";
import * as sharedAddress from "../functions/_shared/safe-fetch/address.ts";
import * as linkFetch from "../functions/link-preview/fetch.ts";
import * as linkAddress from "../functions/link-preview/address.ts";
import { fixture, manifest, POLICY, REPLIES, SONNET } from "./inbox-replies.mjs";

// The slice adapters (S1-09; PLAN §7): deterministic parsing first, the action each domain proposes, typed drafts behind
// flags, the shared safe fetcher, and the recipe JSON-LD port against the vectors the iOS importer shares. No model, no
// network: a client that would fail is passed wherever the router could reach one.

const vectors = JSON.parse(await readFile(new URL("./recipe-jsonld-vectors.json", import.meta.url), "utf8"));
const NO_MODEL = { countTokens() { throw new Error("no model call expected"); }, send() { throw new Error("no model call expected"); } };
const deps = { adapters: SLICE_ADAPTERS, client: NO_MODEL, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY };

/** The extraction input for a JSON-LD page or a text, in the manifest's capture context. */
const input = (over = {}) => ({
  kind: "text", text: null, url: null, title: null, file: null, capturedAt: manifest.captured_at, timeZone: manifest.time_zone,
  locale: manifest.locale, structured: null, ...over,
});
const page = (jsonLd, meta = {}, url = "https://example.test/page") => input({ kind: "url", url, structured: { jsonLd, meta } });
const ctxFor = (inp, haystack) => ({
  haystack, locale: inp.locale, capturedDay: localDay(inp.capturedAt, inp.timeZone), url: inp.url, flags: [],
});
/** The validated draft of a recorded model reply for fixture `id`, as the router would keep it. */
async function modelDraft(id, domain) {
  const inp = await fixture(id);
  return { inp, ...validateDraft(domain, REPLIES[id], ctxFor(inp, prepareSource(inp).evidence)) };
}
const apply = (action, reuse = null) => {
  const r = allocateIds(action, randomUUID, reuse);
  assert.ok(r.ok, JSON.stringify(r));
  assert.ok(validateActionPayload(r.value.kind, r.value.payload).ok);
  return r.value.payload;
};

// ---------------------------------------------------------------- recipe JSON-LD vectors

test("the recipe JSON-LD port reads every shared vector as the iOS importer does", () => {
  for (const c of vectors.cases) {
    const got = parseRecipeFromJsonLdValue(c.block, vectors.source_url);
    if (c.expect === null) { assert.equal(got, null, c.name); continue; }
    assert.deepEqual(got, { ...c.expect, sourceURL: vectors.source_url }, c.name);
  }
  for (const c of vectors.texts) assert.equal(parseRecipeFromJsonLd(c.json, vectors.source_url), c.expect, c.name);
  assert.ok(parseRecipeFromJsonLd(JSON.stringify(vectors.cases[0].block), vectors.source_url));
});

test("ISO durations follow the shared vectors", () => {
  for (const d of vectors.durations) assert.equal(formatISODuration(d.in), d.out, String(d.in));
});

test("JSON-LD blocks are found as iOS finds them, and unreadable ones are skipped", () => {
  const html = `<html><head><script type="application/ld+json">{"@type":"Recipe"}</script>
    <SCRIPT TYPE='application/ld+json' data-x="1">  [1,2]  </SCRIPT><script type="text/javascript">var a=1</script>
    <script type="application/ld+json">{ not json</script></head></html>`;
  assert.deepEqual(extractJsonLdBlocks(html), ['{"@type":"Recipe"}', "[1,2]", "{ not json"]);
  assert.deepEqual(extractStructured(html).jsonLd, [{ "@type": "Recipe" }, [1, 2]]);
  const meta = extractStructured(`<title> A &amp; B </title><meta property="og:description" content="Nice &quot;one&quot;">`).meta;
  assert.deepEqual(meta, { title: "A & B", description: 'Nice "one"' });
});

// ---------------------------------------------------------------- booking

const flightLd = {
  "@context": "https://schema.org", "@type": "FlightReservation", reservationNumber: "QX7RTZ", totalPrice: "148.20", priceCurrency: "GBP",
  reservationFor: {
    "@type": "Flight", flightNumber: "214", airline: { "@type": "Airline", name: "Skylark Air", iataCode: "SK" },
    departureAirport: { "@type": "Airport", name: "London Gatwick", iataCode: "LGW" }, departureTime: "2027-01-12T07:45:00+00:00",
    arrivalAirport: { "@type": "Airport", name: "Lisbon Humberto Delgado", iataCode: "LIS" }, arrivalTime: "2027-01-12T11:05:00+00:00",
  },
};

test("a schema.org FlightReservation is read without a model and becomes one trip.add_plans plan with a draft trip", async () => {
  const r = await routeImport(page([flightLd]), deps);
  assert.equal(r.status, "extracted");
  assert.equal(r.reason, "deterministic");
  assert.equal(r.extraction.kind, "det");
  assert.equal(r.charge, false, "a deterministic parse costs nothing");
  assert.equal(r.extraction.validation.level, "verified");
  const b = r.extraction.draft.bookings[0];
  assert.deepEqual([b.kind, b.reference, b.number, b.title], ["flight", "QX7RTZ", "SK 214", "Skylark Air SK 214"]);
  assert.deepEqual(b.start, { date: "2027-01-12", time: "07:45", place: "London Gatwick", time_zone: null, utc_offset: "+00:00" }); // S2-10: the printed offset is kept
  assert.deepEqual(b.price, { amount_minor: 14820, currency: "GBP" });

  const action = proposeFor("booking", r.extraction.draft, page([flightLd]));
  assert.equal(action.kind, "trip.add_plans");
  const payload = apply(action);
  assert.equal(payload.plans.length, 1);
  assert.deepEqual(payload.plans[0], {
    kind: "flight", title: "Skylark Air SK 214", starts_at: "2027-01-12T07:45:00+00:00", ends_at: "2027-01-12T11:05:00+00:00",
    place: "London Gatwick to Lisbon Humberto Delgado", reference: "QX7RTZ",
  });
  assert.deepEqual(payload.new_trip, { title: "Trip to Lisbon Humberto Delgado", destination: "Lisbon Humberto Delgado", start_date: "2027-01-12", end_date: "2027-01-12" });
  assert.ok(payload.new_ids.trip && payload.new_ids.plans.length === 1);
});

test("hotel, train and event reservations read the same way", async () => {
  const hotel = { "@type": "LodgingReservation", reservationNumber: "58213907", checkinDate: "2027-02-12", checkoutDate: "2027-02-15",
    reservationFor: { "@type": "LodgingBusiness", name: "Harbourview Hotel Porto", address: { streetAddress: "Rua das Flores 12", addressLocality: "Porto", addressCountry: "PT" } } };
  const train = { "@type": "TrainReservation", reservationNumber: "TRN48213",
    reservationFor: { "@type": "TrainTrip", trainNumber: "1S42", departureStation: { name: "London Kings Cross" }, departureTime: "2027-01-22T09:30:00+00:00", arrivalStation: { name: "Edinburgh Waverley" } } };
  const event = { "@type": "EventReservation", reservationNumber: "EVT99031",
    reservationFor: { "@type": "Event", name: "The Lanterns Winter Tour", startDate: "2027-03-06T19:45:00+00:00", location: { name: "Riverside Arena" } } };
  const kinds = [];
  for (const [ld, kind] of [[hotel, "hotel"], [train, "train"], [event, "event"]]) {
    const inp = page([ld]);
    const r = await routeImport(inp, deps);
    assert.equal(r.status, "extracted", kind);
    const b = r.extraction.draft.bookings[0];
    kinds.push(b.kind);
    assert.equal(b.reference, ld.reservationNumber);
    apply(proposeFor("booking", r.extraction.draft, inp));
  }
  assert.deepEqual(kinds, ["hotel", "train", "event"]);
});

test("a date with no printed time is a date-only plan: no starts_at, no invented midnight; a timed one is unchanged", async () => {
  const hotel = { "@type": "LodgingReservation", reservationNumber: "ABC12345", checkinDate: "2027-02-12", checkoutDate: "2027-02-15", reservationFor: { "@type": "LodgingBusiness", name: "Casa" } };
  const inp = page([hotel]);
  const r = await routeImport(inp, deps);
  const payload = apply(proposeFor("booking", r.extraction.draft, inp));
  const plan = payload.plans[0];
  assert.deepEqual([plan.start_date, plan.end_date], ["2027-02-12", "2027-02-15"]);
  assert.equal(plan.starts_at, undefined);
  assert.equal(plan.ends_at, undefined);
  assert.doesNotMatch(JSON.stringify(payload), /T00:00/);
  const mixed = page([{ ...hotel, checkinTime: "2027-02-12T15:00:00+00:00" }]);
  const m = apply(proposeFor("booking", (await routeImport(mixed, deps)).extraction.draft, mixed)).plans[0];
  assert.deepEqual([m.starts_at, m.start_date, m.end_date], ["2027-02-12T15:00:00+00:00", undefined, "2027-02-15"]);
  const both = { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "hotel", title: "x", starts_at: "2027-02-12T15:00:00Z", start_date: "2027-02-12" }] };
  assert.equal(validateActionPayload("trip.add_plans", both).ok, false, "a plan has a time or a day, not both");
});

test("no invented fields: a reservation that prints only a reference proposes no times, places or price", async () => {
  const inp = page([{ "@type": "FlightReservation", reservationNumber: "ZZ9PLU" }]);
  const r = await routeImport(inp, deps);
  assert.equal(r.status, "extracted");
  const b = r.extraction.draft.bookings[0];
  assert.deepEqual([b.title, b.number, b.start, b.end, b.price], [null, null, null, null, null]);
  const payload = apply(proposeFor("booking", r.extraction.draft, inp));
  assert.deepEqual(Object.keys(payload.plans[0]).sort(), ["kind", "reference", "title"]);
  assert.equal(payload.plans[0].title, "Flight ZZ9PLU");
  assert.equal(payload.new_trip.destination, undefined);
  assert.equal(payload.new_trip.start_date, undefined);
});

test("no invented fields: a dated hotel without a price keeps price null, and a bad total is dropped, not repaired", async () => {
  const ld = { "@type": "LodgingReservation", reservationNumber: "ABC12345", totalPrice: "12,5x", priceCurrency: "EUR", checkinDate: "2027-02-12",
    reservationFor: { "@type": "LodgingBusiness", name: "Casa" } };
  const r = await routeImport(page([ld]), deps);
  assert.equal(r.extraction.draft.bookings[0].price, null);
  assert.equal(r.extraction.draft.bookings[0].end, null);
});

test("a single-leg text with a labelled reference and a labelled departure is read without a model", async () => {
  const text = "Skylark Air - boarding pass\nBooking reference: QX7RTZ\nFlight SK 214\nDeparture: 12 Jan 2027 07:45 from Gatwick\nTerminal: North\nGate: 12\nBaggage: 1 cabin bag\nArrival at destination";
  const r = await routeImport(input({ text }), deps);
  assert.equal(r.reason, "deterministic");
  const b = r.extraction.draft.bookings[0];
  assert.deepEqual([b.kind, b.reference, b.start.date, b.start.time, b.title, b.number, b.end, b.price], ["flight", "QX7RTZ", "2027-01-12", "07:45", null, null, null, null]);
  assert.equal(proposeFor("booking", r.extraction.draft, input({ text })).payload.plans[0].title, "Flight QX7RTZ");
});

test("a round trip or a free text is the model's: the text path never guesses which leg", async () => {
  const flight = await fixture("flight");
  assert.equal(bookingAdapter.deterministic(flight), null, "two departures");
  for (const id of ["hotel", "train", "event", "low-evidence"]) assert.equal(bookingAdapter.deterministic(await fixture(id)), null, id);
  assert.equal(bookingAdapter.deterministic(input({ text: "Booking reference: ABCDE1" })), null, "no date, no kind");
  assert.equal(bookingAdapter.deterministic(input()), null);
});

test("a recorded model draft for the round trip becomes two plans on one draft trip, marked with the offset", async () => {
  const { inp, draft } = await modelDraft("flight", "booking");
  const payload = apply(proposeFor("booking", draft, inp));
  assert.equal(payload.plans.length, 2);
  assert.equal(payload.plans[0].starts_at, "2027-01-12T07:45:00+00:00");
  assert.equal(payload.plans[1].starts_at, "2027-01-18T12:10:00+00:00", "Lisbon in January is UTC+0 too");
  assert.deepEqual([payload.new_trip.start_date, payload.new_trip.end_date], ["2027-01-12", "2027-01-18"]);
  const { draft: summer } = await modelDraft("train", "booking");
  assert.ok(summer);
});

test("an itinerary action reuses an earlier related import's trip id", async () => {
  const { inp, draft } = await modelDraft("hotel", "booking");
  const action = proposeFor("booking", draft, inp);
  const reuse = randomUUID();
  const payload = apply(action, reuse);
  assert.equal(payload.new_ids.trip, reuse);
});

// ---------------------------------------------------------------- receipt

test("a grocery receipt becomes receipt.create, one id per line, and a typed budget draft behind domain:budget", async () => {
  const { inp, draft, validation } = await modelDraft("receipt", "receipt");
  assert.equal(validation.checks.totals, "ok");
  const action = proposeFor("receipt", draft, inp);
  assert.equal(action.kind, "receipt.create");
  const payload = apply(action);
  assert.deepEqual([payload.merchant, payload.purchased_on, payload.currency, payload.total_minor], ["GREENLEAF MARKET", "2026-12-17", "GBP", 940]);
  assert.equal(payload.items.length, 5);
  assert.equal(payload.new_ids.items.length, 5);
  assert.deepEqual(payload.items[2], { name: "BANANAS LOOSE", quantity: 2, total_minor: 70 });
  assert.deepEqual(budgetDraft(draft), {
    kind: "budget.expense", flag: "domain:budget", missingModule: "personal budget", merchant: "GREENLEAF MARKET",
    purchased_on: "2026-12-17", currency: "GBP", total_minor: 940,
  });
  assert.equal(SLICE_ADAPTERS.receipt.deterministic(inp), null, "printed receipts are the model's");
});

test("a receipt missing its total, date, currency or merchant proposes nothing: it is never filled in", () => {
  const full = { merchant: "SHOP", purchased_on: "2026-12-01", currency: "GBP", total_minor: 100, savings_minor: null, items: [] };
  assert.equal(proposeReceipt(full).kind, "receipt.create");
  for (const k of ["merchant", "purchased_on", "currency", "total_minor"]) {
    assert.equal(proposeReceipt({ ...full, [k]: null }), null, k);
    assert.equal(budgetDraft({ ...full, [k]: null }), null, k);
  }
});

// ---------------------------------------------------------------- recipe

const recipeLd = {
  "@context": "https://schema.org", "@type": "Recipe", name: "Pancakes", recipeYield: "4 servings", recipeIngredient: ["200g flour", "2 eggs", "300ml milk", "200g FLOUR"],
  recipeInstructions: [{ "@type": "HowToStep", text: "Whisk the batter." }, { "@type": "HowToStep", text: "Fry <b>both</b> sides &amp; serve." }],
};

test("recipe JSON-LD becomes recipe.create plus suggestions marked not on a list, never in the pantry", async () => {
  const inp = page([recipeLd], {}, "https://recipes.example/pancakes");
  const r = await routeImport(inp, deps);
  assert.equal(r.status, "extracted");
  assert.equal(r.extraction.kind, "det");
  assert.equal(r.extraction.validation.level, "verified");
  assert.equal(r.extraction.draft.servings, 4);
  const action = proposeFor("recipe", r.extraction.draft, inp);
  assert.equal(action.kind, "recipe.create");
  const payload = apply(action);
  assert.equal(payload.source_url, "https://recipes.example/pancakes");
  assert.deepEqual(payload.steps, ["Whisk the batter.", "Fry both sides & serve."]);
  assert.deepEqual(payload.suggested_items.map((s) => s.name), ["200g flour", "2 eggs", "300ml milk"], "a repeat is dropped");
  assert.ok(payload.suggested_items.every((s) => s.status === "not_on_list"));
  assert.doesNotMatch(JSON.stringify(payload), /pantry/i);
});

test("recipe servings are kept only when the printed text has exactly one number", () => {
  const read = (yieldText) => recipeAdapter.deterministic(page([{ ...recipeLd, recipeYield: yieldText }])).raw.servings.value;
  assert.equal(read("Serves 6"), 6);
  assert.equal(read("4-6 servings"), null);
  assert.equal(read("a family"), null);
  assert.equal(recipeAdapter.deterministic(page([{ "@type": "Recipe", name: "X", recipeIngredient: [] }])), null);
  assert.equal(recipeAdapter.deterministic(page([])), null);
});

test("a recorded model draft for a recipe text becomes the same action shape, without a source url", async () => {
  const { inp, draft } = await modelDraft("recipe", "recipe");
  const payload = apply(proposeFor("recipe", draft, inp));
  assert.equal(payload.title, "Weeknight Tomato Soup");
  assert.equal(payload.servings, 4);
  assert.equal(payload.source_url, undefined);
  assert.equal(payload.suggested_items.length, 6);
});

// ---------------------------------------------------------------- link

test("a link with page metadata becomes list.add_link with its title, without a model", async () => {
  const inp = page([], { title: "Great Sourdough Guide", description: "How to bake it." }, "https://blog.example/sourdough");
  const r = await routeImport(inp, deps);
  assert.equal(r.status, "extracted");
  assert.equal(r.extraction.draft.title, "Great Sourdough Guide");
  const payload = apply(proposeFor("link", r.extraction.draft, inp));
  assert.deepEqual([payload.url, payload.title, payload.list_hint], ["https://blog.example/sourdough", "Great Sourdough Guide", undefined]);
  assert.equal(placeDraft(r.extraction.draft), null);
});

test("a place page is list.add_link plus a typed place draft behind domain:places", async () => {
  const ld = { "@type": "Restaurant", name: "Casa Lumen", address: { "@type": "PostalAddress", streetAddress: "Rua do Almada 88", addressLocality: "Porto", addressCountry: "Portugal" } };
  const inp = page([ld], { title: "Casa Lumen | Porto" }, "https://casalumen.example/");
  const r = await routeImport(inp, deps);
  const draft = r.extraction.draft;
  assert.equal(draft.kind, "place");
  // S2-10 (PARSERS §2.2): a place read from JSON-LD also carries its category, a label from schema.org's type.
  assert.deepEqual(draft.place, { name: "Casa Lumen", address: "Rua do Almada 88", city: "Porto", country: "Portugal", category: "restaurant" });
  assert.equal(proposeFor("link", draft, inp).kind, "list.add_link");
  assert.deepEqual(placeDraft(draft), {
    kind: "place.save", flag: "domain:places", missingModule: "saved places", url: "https://casalumen.example/", name: "Casa Lumen",
    address: "Rua do Almada 88", city: "Porto", country: "Portugal",
  });
});

test("when extraction is unavailable the URL is kept: a bare link proposes list.add_link with no title, and no model is asked", async () => {
  const inp = input({ kind: "url", url: "https://paywalled.example/article?id=7" });
  assert.equal(linkAdapter.deterministic(inp), null);
  const bare = proposeBareLink(inp);
  assert.equal(bare.kind, "list.add_link");
  const payload = apply(bare);
  assert.deepEqual(Object.keys(payload).sort(), ["new_ids", "url"]);
  assert.equal(payload.url, "https://paywalled.example/article?id=7");
  assert.equal(proposeBareLink(input({ kind: "url", url: "javascript:alert(1)" })), null);
  assert.equal(proposeBareLink(input({ kind: "text", text: "hello" })), null);
});

// ---------------------------------------------------------------- the safe fetcher

const http = (status, headers, body = "") => Buffer.concat([Buffer.from([`HTTP/1.1 ${status} X`, ...Object.entries(headers).map(([k, v]) => `${k}: ${v}`), "", ""].join("\r\n")), Buffer.from(body)]);
function fakeNet(sites, log = []) {
  return {
    async resolve(host) { log.push(`resolve ${host}`); const a = sites[host]?.dns ?? ["93.184.216.34"]; if (a instanceof Error) throw a; return a; },
    async connect(ip, name) {
      log.push(`connect ${ip}`);
      let reply = Buffer.alloc(0), sent = false;
      return {
        close() {},
        writable: new WritableStream({ write(chunk) { const host = /Host: ([^\r]+)/.exec(new TextDecoder().decode(chunk))[1]; reply = sites[host]?.reply ?? http(404, {}); } }),
        readable: new ReadableStream({ pull(c) { if (sent) c.close(); else { sent = true; c.enqueue(new Uint8Array(reply)); } } }, { highWaterMark: 0 }),
      };
    },
  };
}
const htmlReply = (body) => http(200, { "Content-Type": "text/html", "Content-Length": Buffer.byteLength(body) }, body);

test("the link-preview fetcher and address checks are the shared ones: one implementation, re-exported", () => {
  assert.equal(linkFetch.safeFetch, sharedFetch.safeFetch);
  assert.equal(linkFetch.FetchError, sharedFetch.FetchError);
  assert.equal(linkAddress.isPublicAddress, sharedAddress.isPublicAddress);
  assert.equal(linkAddress.normalizeLink, sharedAddress.normalizeLink);
});

test("fetchStructuredPage reads JSON-LD and metadata from a public page, through the vetted address", async () => {
  const body = `<html><head><title>Soup</title><meta property="og:description" content="Warm."><script type="application/ld+json">${JSON.stringify(recipeLd)}</script></head></html>`;
  const log = [];
  const r = await fetchStructuredPage(fakeNet({ "recipes.example": { reply: htmlReply(body) } }, log), "https://recipes.example/pancakes");
  assert.equal(r.ok, true);
  assert.deepEqual(r.structured.meta, { title: "Soup", description: "Warm." });
  assert.equal(r.structured.jsonLd.length, 1);
  assert.deepEqual(log, ["resolve recipes.example", "connect 93.184.216.34"]);
});

test("fetchStructuredPage keeps the URL, reads nothing and bypasses nothing when a page can't be read", async () => {
  const cases = {
    "private address": { dns: ["10.0.0.5"], reply: htmlReply("<title>x</title>") },
    "dns rebinding to a private address in the answer": { dns: ["93.184.216.34", "127.0.0.1"], reply: htmlReply("<title>x</title>") },
    "login wall": { reply: http(401, { "Content-Length": 0 }) },
    "paywall": { reply: http(403, { "Content-Length": 0 }) },
    "redirect to a private host": { reply: http(302, { Location: "https://169.254.169.254/latest", "Content-Length": 0 }) },
    "not html": { reply: http(200, { "Content-Type": "application/pdf", "Content-Length": 1 }, "%") },
    "dns failure": { dns: new Error("nxdomain") },
  };
  for (const [name, site] of Object.entries(cases)) {
    const log = [];
    const r = await fetchStructuredPage(fakeNet({ "walled.example": site }, log), "https://walled.example/a", {});
    assert.deepEqual(r, { ok: false, reason: "unavailable" }, name);
    if (name === "private address" || name.includes("rebinding")) assert.ok(!log.some((l) => l.startsWith("connect")), `${name}: no connection is made`);
  }
  assert.deepEqual(await fetchStructuredPage(fakeNet({}), "http://plain.example/"), { ok: false, reason: "unavailable" }, "https only");
});
