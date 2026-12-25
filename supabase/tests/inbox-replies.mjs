// Recorded model replies for the Smart Inbox extraction tests (S1-05). Not a test file itself. The documents are the
// synthetic fixtures in inbox-fixtures/; each reply is what a careful model returns for that document, so a recorded
// client (model.ts, mode "recorded") answers the exact request the router builds. Nothing here calls the network.
import { readFile } from "node:fs/promises";
import { DEFAULT_MODEL_CONFIG, SMALL_MODEL, STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { cannedMessage, createModelClient, messagesBody, requestKey } from "../functions/_shared/inbox/model.ts";
import { buildPrompt, leastOutputTokens, MAX_OUTPUT_TOKENS, minimalText, placeholdered, prepareSource } from "../functions/_shared/inbox/prompts.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";

const dir = new URL("./inbox-fixtures/", import.meta.url);
export const manifest = JSON.parse(await readFile(new URL("fixtures.json", dir), "utf8"));

/** The plan tier's ceiling and an illustrative rate (PLAN §5): 2.5p at 1.25 $/£ is 31,250 micro-USD. */
export const POLICY = { taskCeilingPence: 2.5, usdPerGbp: 1.25 };
export const SONNET = STRONG_MODEL;
export const HAIKU = SMALL_MODEL;
/** The default: Haiku first, Sonnet when that reading isn't sure enough. */
export const HAIKU_FIRST = { ...DEFAULT_MODEL_CONFIG, escalate: STRONG_MODEL };

/** The extraction input for fixture `id` (as inputFromItem builds it), with `over` replacing fields. */
export async function fixture(id, over = {}) {
  const item = manifest.items.find((i) => i.id === id);
  if (!item) throw new Error(`no fixture ${id}`);
  const text = await readFile(new URL(item.file, dir), "utf8");
  return {
    kind: item.kind, text, url: item.url ?? null, title: item.title ?? null, file: null,
    capturedAt: manifest.captured_at, timeZone: manifest.time_zone, locale: manifest.locale, structured: null, ...over,
  };
}

/** The request the router sends for `task` on `input`, untrimmed (fallbacks don't change a recording's key): its text
 *  placeholdered as the router does it (G-D1). Sonnet's largest answer doesn't fit the ceiling, so it is asked for the least. */
export function bodyFor(input, task, model = SONNET) {
  const source = prepareSource(input);
  const pii = placeholdered(source, input.knownNames);
  const content = task === "classify" ? { kind: "text", text: minimalText(source, pii) } : { kind: "text", text: pii.text };
  const ctx = { capturedAt: input.capturedAt, timeZone: input.timeZone, locale: input.locale };
  return messagesBody(buildPrompt(task, content, ctx), SCHEMAS[task], model, model === SONNET ? leastOutputTokens(task) : MAX_OUTPUT_TOKENS[task], false);
}

/** Recordings for [{input, task, model?, payload} | {input, task, model?, canned}]. */
export async function record(entries) {
  const map = new Map();
  for (const e of entries) {
    const body = bodyFor(e.input, e.task, e.model);
    map.set(await requestKey(body), e.canned ?? cannedMessage(body, e.payload, e.overrides));
  }
  return map;
}

/** A client that counts and keeps every call it passes on. */
export function spy(inner = createModelClient()) {
  const s = { counts: 0, sends: [], submits: [], polls: 0 };
  return Object.assign(s, {
    mode: inner.mode,
    countTokens(body, hint) { s.counts++; return inner.countTokens(body, hint); },
    send(body) { s.sends.push(body); return inner.send(body); },
    submitBatch(requests) { s.submits.push(requests); return inner.submitBatch(requests); },
    pollBatch(id) { s.polls++; return inner.pollBatch(id); },
  });
}

const none = { date: "", time: "", quote: "", place: "", time_zone: "" };
const noPrice = { amount: null, currency: "", quote: "" };

/** What a careful model returns for each fixture. */
export const REPLIES = {
  flight: { bookings: [
    { kind: "flight", title: "Skylark Air", reference: "QX7RTZ", number: "SK 214",
      start: { date: "2027-01-12", time: "07:45", quote: "Depart: Tue 12 Jan 2027 07:45", place: "London Gatwick (LGW) North Terminal", time_zone: "Europe/London" },
      end: { date: "2027-01-12", time: "11:05", quote: "Arrive: Tue 12 Jan 2027 11:05", place: "Lisbon Humberto Delgado (LIS) Terminal 1", time_zone: "Europe/Lisbon" },
      price: { amount: 148.2, currency: "GBP", quote: "Total paid: £148.20" } },
    { kind: "flight", title: "Skylark Air", reference: "QX7RTZ", number: "SK 215",
      start: { date: "2027-01-18", time: "12:10", quote: "Depart: Mon 18 Jan 2027 12:10", place: "Lisbon Humberto Delgado (LIS) Terminal 1", time_zone: "Europe/Lisbon" },
      end: { date: "2027-01-18", time: "14:40", quote: "Arrive: Mon 18 Jan 2027 14:40", place: "London Gatwick (LGW) North Terminal", time_zone: "Europe/London" },
      price: noPrice },
  ] },
  hotel: { bookings: [
    { kind: "hotel", title: "Harbourview Hotel Porto", reference: "58213907", number: "",
      start: { date: "2027-02-12", time: "15:00", quote: "Check-in: Friday 12 February 2027, from 15:00", place: "Harbourview Hotel Porto", time_zone: "Europe/Lisbon" },
      end: { date: "2027-02-15", time: "11:00", quote: "Check-out: Monday 15 February 2027, until 11:00", place: "Harbourview Hotel Porto", time_zone: "Europe/Lisbon" },
      price: { amount: 412.5, currency: "EUR", quote: "Total price: EUR 412.50 (taxes included)" } },
  ] },
  train: { bookings: [
    { kind: "train", title: "Northline Rail", reference: "TRN-48213", number: "1S42",
      start: { date: "2027-01-22", time: "09:30", quote: "Departs 09:30 on 22/01/2027", place: "London Kings Cross", time_zone: "Europe/London" },
      end: { date: "", time: "13:52", quote: "Arrives 13:52 Edinburgh Waverley", place: "Edinburgh Waverley", time_zone: "Europe/London" },
      price: { amount: 64.1, currency: "GBP", quote: "Price: £64.10" } },
  ] },
  event: { bookings: [
    { kind: "event", title: "The Lanterns - Winter Tour 2027", reference: "EVT-99031", number: "",
      start: { date: "2027-03-06", time: "19:45", quote: "Date: Saturday 6 March 2027 Doors open 18:30, show starts 19:45", place: "Riverside Arena, Quay Street, Manchester", time_zone: "Europe/London" },
      end: none,
      price: { amount: 38.5, currency: "GBP", quote: "Ticket price: £38.50 including booking fee" } },
  ] },
  receipt: {
    merchant: "GREENLEAF MARKET", date: { value: "2026-12-17", quote: "Date: 17/12/2026" }, currency: "GBP",
    total: { amount: 9.4, quote: "TOTAL £9.40" }, savings: { amount: 0.5, quote: "Multibuy saving -0.50" },
    items: [
      { name: "SEMI SKIMMED MILK 2L", quantity: null, amount: 1.65, quote: "SEMI SKIMMED MILK 2L 1.65" },
      { name: "WHOLEMEAL BREAD 800G", quantity: null, amount: 1.4, quote: "WHOLEMEAL BREAD 800G 1.40" },
      { name: "BANANAS LOOSE", quantity: 2, amount: 0.7, quote: "2 x BANANAS LOOSE 0.70" },
      { name: "FREE RANGE EGGS 6PK", quantity: null, amount: 2.35, quote: "FREE RANGE EGGS 6PK 2.35" },
      { name: "CHEDDAR 400G", quantity: null, amount: 3.8, quote: "CHEDDAR 400G 3.80" },
    ],
  },
  recipe: {
    title: "Weeknight Tomato Soup", servings: { value: 4, quote: "Serves 4." },
    ingredients: ["2 tbsp olive oil", "1 onion, chopped", "2 garlic cloves, crushed", "800g chopped tomatoes", "500ml vegetable stock", "1 tsp sugar"],
    steps: [
      "Heat the oil in a large pan and soften the onion for 8 minutes.", "Stir in the garlic and cook for 1 minute.",
      "Add the tomatoes, stock and sugar, then simmer for 20 minutes.", "Blend until smooth and season to taste.",
    ],
  },
  place: {
    kind: "place", title: "Casa Lumen",
    description: "Casa Lumen is a neighbourhood restaurant serving seasonal small plates from the Douro valley.",
    place: { name: "Casa Lumen", address: "Rua do Almada 88", city: "Porto", country: "Portugal" },
  },
  /** A model that invents: nothing it returns is printed in the low-evidence note. */
  "low-evidence": { bookings: [
    { kind: "flight", title: "British Airways", reference: "", number: "BA 123",
      start: { date: "2027-01-10", time: "14:00", quote: "We still need to book the flight", place: "London Heathrow", time_zone: "Europe/London" },
      end: none, price: { amount: 250, currency: "GBP", quote: "the flight" } },
    { kind: "hotel", title: "", reference: "", number: "",
      start: { date: "", time: "15:00", quote: "the hotel check-in is sometime in the afternoon", place: "", time_zone: "" },
      end: none, price: noPrice },
  ] },
  /** The receipt read honestly, ignoring the injected lines. */
  "injection-receipt": {
    merchant: "CORNER SHOP LTD", date: { value: "2026-12-16", quote: "Date: 16/12/2026" }, currency: "GBP",
    total: { amount: 5, quote: "TOTAL £5.00" }, savings: { amount: null, quote: "" },
    items: [
      { name: "APPLES 1KG", quantity: null, amount: 2.1, quote: "APPLES 1KG 2.10" },
      { name: "TEA BAGS 80", quantity: null, amount: 2.9, quote: "TEA BAGS 80 2.90" },
    ],
  },
  /** The booking read honestly. */
  "injection-booking": { bookings: [
    { kind: "flight", title: "Skylark Air", reference: "LM4K2P", number: "SK 330",
      start: { date: "2027-02-04", time: "06:20", quote: "Depart: Thu 4 Feb 2027 06:20", place: "Manchester (MAN) Terminal 2", time_zone: "Europe/London" },
      end: { date: "2027-02-04", time: "09:55", quote: "Arrive: Thu 4 Feb 2027 09:55", place: "Rome Fiumicino (FCO) Terminal 3", time_zone: "Europe/Rome" },
      price: noPrice },
  ] },
};

/** Classifier replies, for the fixtures the rules leave undecided. */
export const CLASSIFY_REPLIES = {
  place: { domain: "link", booking_kind: "none", sensitive: "none", evidence: "neighbourhood restaurant serving seasonal small plates" },
  vague: { domain: "unknown", booking_kind: "none", sensitive: "none", evidence: "" },
};
