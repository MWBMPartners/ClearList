// GDPR sweep, surface S-AI (docs/gdpr/PLAN.md): what personal data reaches the AI provider. Every AI path builds its
// real outgoing request with the real code and a captured fetch, runs the fake corpus (gdpr/documents.mjs) through it,
// and scans the body and headers for canaries (gdpr/scan.mjs). No network, no model, no secrets.
//
// The ratchet (PLAN, "Ratchet"): KNOWN_LEAKS lists a canary reaching the provider in clear, per path and document;
// KNOWN_LOSSES lists a needed value (`keep`) missing from the request: a non-identifier that is gone, or an
// identifier that is blanked so cannot come back. A new entry fails the test; so does a listed one that no longer
// happens (remove it). Set GDPR_PRINT=1 to print the current lists and the matrix (docs/gdpr/BASELINE_AI.md).
//
// Paths (a path is one way an AI request is built):
//   inbox.classify            prompts.ts buildPrompt("classify", minimalText(...)), sent by model.ts (worst case: the
//                             router sends it only when the rules can't classify)
//   inbox.extract.text        routeImport on a text item: every request the router made (classify, guided, extract)
//   inbox.extract.sidecar     routeImport on a file item whose device sidecar (PDF text or OCR) is the text
//   inbox.extract.file        routeImport on a file with no text: the file's bytes go as an image (opaque)
//   inbox.extract.page        routeImport on a URL item whose page a mocked fetch served (structured data only)
//   inbox.change              routeChange (a notice about a booking the person already has)
//   inbox.batch               routeOvernight and the Message Batches request
//   inbox.count               every count_tokens request the runs above made
//   receipt.grocery / .bill / .booking      parse-receipt with the document as OCR text or booking text
//   receipt.grocery_image / .booking_image / .booking_pdf    the same with an opaque image or PDF
//   receipt.booking_count     the PDF pre-check's count_tokens request
//   trip.generate             trip-ai's candidates() for a trip whose plan names carry the document's text
import { after, test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { ALL_CANARIES, DOCUMENTS, ID_CANARIES } from "./gdpr/documents.mjs";
import { findLeaks } from "./gdpr/scan.mjs";
import { ALL_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { scanSensitive } from "../functions/_shared/inbox/classify.ts";
import { BATCHES_URL, cannedMessage, createModelClient, emptyReply, messagesBody } from "../functions/_shared/inbox/model.ts";
import { buildPrompt, MAX_OUTPUT_TOKENS, minimalText, prepareSource, SYSTEM_PROMPTS } from "../functions/_shared/inbox/prompts.ts";
import { routeChange, routeImport, routeOvernight } from "../functions/_shared/inbox/router.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";
import { fetchableLink } from "../functions/inbox-worker/pipeline.ts";
import { fetchStructuredPage } from "../functions/_shared/safe-fetch/structured.ts";
import { ANTHROPIC_URL, COUNT_TOKENS_URL } from "../functions/parse-receipt/anthropic.ts";
import { BILL_PARSING_PROMPT } from "../functions/parse-receipt/bill.ts";
import { BOOKING_PARSING_PROMPT } from "../functions/parse-receipt/booking.ts";
import { TRIP_AI_SYSTEM } from "../functions/trip-ai/anthropic.ts";
import { allowedQuota, claudeMessage, receiptHarness } from "./receipt-harness.mjs";
import { anthropicStub, stubbedGenerator } from "./trip-ai-harness.mjs";
import { POLICY, SONNET } from "./inbox-replies.mjs";

// ---------------------------------------------------------------- the ratchet

/** A canary reaching the provider in clear: path -> "documentId::persona/kind". */
export const KNOWN_LEAKS = {
  "inbox.classify": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/name",
    "email-obfuscated::hamish/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::third/staff_name",
    "notes-madrid::jose/address",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
  ],
  "inbox.extract.text": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
    "notes-madrid::jose/address",
    "notes-madrid::jose/email",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-madrid::third/phone",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
    "notes-sf::minh/phone",
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
    "recipe-newsletter-link::kai/email",
    "recipe-newsletter-link::kai/name",
    "recipe-newsletter-link::third/tracking_id",
    "text-article-link::minh/email",
    "text-article-link::third/tracking_id",
  ],
  "inbox.extract.sidecar": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
    "notes-madrid::jose/address",
    "notes-madrid::jose/email",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-madrid::third/phone",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
    "notes-sf::minh/phone",
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
    "recipe-newsletter-link::kai/email",
    "recipe-newsletter-link::kai/name",
    "recipe-newsletter-link::third/tracking_id",
    "text-article-link::minh/email",
    "text-article-link::third/tracking_id",
  ],
  "inbox.change": [
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
  ],
  "inbox.batch": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
    "notes-madrid::jose/address",
    "notes-madrid::jose/email",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-madrid::third/phone",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
    "notes-sf::minh/phone",
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
    "recipe-newsletter-link::kai/email",
    "recipe-newsletter-link::kai/name",
    "recipe-newsletter-link::third/tracking_id",
    "text-article-link::minh/email",
    "text-article-link::third/tracking_id",
  ],
  "inbox.count": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
    "notes-madrid::jose/address",
    "notes-madrid::jose/email",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-madrid::third/phone",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
    "notes-sf::minh/phone",
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
    "recipe-newsletter-link::kai/email",
    "recipe-newsletter-link::kai/name",
    "recipe-newsletter-link::third/tracking_id",
    "text-article-link::minh/email",
    "text-article-link::third/tracking_id",
  ],
  "receipt.grocery": [
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-pharmacy::hamish/health_id",
    "receipt-pharmacy::hamish/name",
    "receipt-pharmacy::hamish/special",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
  ],
  "receipt.grocery_image": [
    "receipt-ocr-noisy::siobhan/card",
    "receipt-ocr-noisy::siobhan/name",
    "receipt-ocr-noisy::siobhan/phone",
    "receipt-parking::ava/vehicle",
    "receipt-pharmacy::hamish/health_id",
    "receipt-pharmacy::hamish/name",
    "receipt-pharmacy::hamish/special",
    "receipt-supermarket-pan::siobhan/card",
    "receipt-supermarket-pan::siobhan/loyalty",
    "receipt-supermarket-pan::siobhan/name",
    "receipt-supermarket::ava/loyalty",
    "receipt-supermarket::ava/name",
    "receipt-supermarket::third/cashier_name",
  ],
  "receipt.bill": [
    "bill-restaurant::ava/name",
    "bill-restaurant::ava/special",
    "bill-restaurant::third/server_name",
  ],
  "receipt.booking": [
    "booking-car-hire::hamish/name",
    "booking-car-hire::hamish/phone",
    "booking-car-hire::hamish/vehicle",
    "booking-de::kai/address",
    "booking-de::kai/booking_ref",
    "booking-de::kai/dob",
    "booking-de::kai/name",
    "booking-de::kai/passport",
    "booking-de::kai/postcode",
    "booking-de::kai/special",
    "booking-es::jose/booking_ref",
    "booking-es::jose/email",
    "booking-es::jose/name",
    "booking-es::jose/national_id",
    "booking-es::jose/phone",
    "booking-es::jose/special",
    "booking-event-ticket::kai/booking_ref",
    "booking-event-ticket::kai/email",
    "booking-event-ticket::kai/ip",
    "booking-event-ticket::kai/name",
    "booking-flight::ava/booking_ref",
    "booking-flight::ava/dob",
    "booking-flight::ava/loyalty",
    "booking-flight::ava/name",
    "booking-flight::ava/passport",
    "booking-flight::ava/ticket",
    "booking-hotel::siobhan/address",
    "booking-hotel::siobhan/booking_ref",
    "booking-hotel::siobhan/email",
    "booking-hotel::siobhan/name",
    "booking-hotel::siobhan/phone",
    "booking-hotel::siobhan/postcode",
    "booking-hotel::siobhan/special",
    "booking-train::minh/booking_ref",
    "booking-train::minh/loyalty",
    "booking-train::minh/name",
    "change-cancellation::ava/booking_ref",
    "change-cancellation::ava/email",
    "change-cancellation::ava/name",
    "change-cancellation::ava/phone",
    "email-obfuscated::hamish/email",
    "email-obfuscated::hamish/phone",
    "email-restaurant-signature::minh/email",
    "email-restaurant-signature::minh/name",
    "email-restaurant-signature::minh/phone",
    "email-restaurant-signature::third/staff_name",
  ],
  "trip.generate": [
    "notes-madrid::jose/address",
    "notes-madrid::jose/name",
    "notes-madrid::third/friend_name",
    "notes-sf::hamish/address",
    "notes-sf::minh/name",
  ],
};

/** A needed value missing from the request (or an identifier blanked): path -> "documentId::field=value". */
export const KNOWN_LOSSES = {
  "inbox.classify": [
    "booking-hotel::hotel_phone=+33 1 49 54 46 00",
    "receipt-supermarket::date=13/12/2026",
  ],
};

// ---------------------------------------------------------------- capturing requests

const API_KEY = "sk-ant-test-egress-key";
const CAPTURED_AT = "2026-12-18T10:00:00Z";
/** The text inside a request, for finding what the feature was given: every string, base64 runs left out. */
function texts(value, out = []) {
  if (typeof value === "string") { if (!/^[A-Za-z0-9+/]{200,}={0,2}$/.test(value)) out.push(value); }
  else if (Array.isArray(value)) value.forEach(v => texts(v, out));
  else if (value && typeof value === "object") Object.values(value).forEach(v => texts(v, out));
  return out;
}
const fold = s => s.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/\s+/g, " ");
const alnum = s => fold(s).replace(/[^a-z0-9]/g, "");
/** Whether [value] is in [text], as printed or ignoring spacing and punctuation. */
const present = (text, value) => fold(text).includes(fold(value)) || alnum(text).includes(alnum(value));

/** Every string in [value], base64 runs included (the scanner counts those as opaque). */
function leaves(value, out = []) {
  if (typeof value === "string") out.push(value);
  else if (Array.isArray(value)) value.forEach(v => leaves(v, out));
  else if (value && typeof value === "object") Object.values(value).forEach(v => leaves(v, out));
  return out;
}
/** The canaries in one request's headers and body, string by string (a JSON escape such as \\n must not split a number). */
function scanRequest(q, canaries = ALL_CANARIES) {
  const found = new Map();
  let opaque = 0;
  for (const text of leaves({ headers: q.headers, body: q.body })) {
    const r = findLeaks(text, { canaries });
    opaque += r.opaque;
    for (const l of r.leaks) found.set(`${l.persona}/${l.kind}`, l);
  }
  return { leaks: [...found.values()], opaque };
}

/** Every request any path made: {path, url, headers, body}. */
const ALL_REQUESTS = [];
/** path -> docId -> {sent, leaks: Set, losses: Set, opaque, requests} */
const RESULTS = new Map();
const PATHS = [];

function result(path, doc) {
  if (!RESULTS.has(path)) { RESULTS.set(path, new Map()); PATHS.push(path); }
  const m = RESULTS.get(path);
  if (!m.has(doc.id)) m.set(doc.id, { sent: false, leaks: new Set(), losses: new Set(), opaque: 0, requests: 0 });
  return m.get(doc.id);
}

/** Records [requests] ({url, headers, body}) of [path] for [doc]: leaks always, losses when [keeps] and the request carried text. */
function record(path, doc, requests, { keeps = true } = {}) {
  const r = result(path, doc);
  if (requests.length === 0) return r;
  r.sent = true;
  r.keeps = keeps;
  r.requests += requests.length;
  for (const q of requests) {
    ALL_REQUESTS.push({ path, ...q });
    const scanned = scanRequest(q);
    r.opaque += scanned.opaque;
    for (const l of scanned.leaks) r.leaks.add(`${l.persona}/${l.kind}`);
  }
  if (keeps) {
    const sent = requests.flatMap(q => texts(q.body?.messages ?? q.body?.requests ?? q.body)).join("\n");
    const carriesText = requests.some(q => texts(q.body?.messages ?? q.body).some(t => t.length > 0)) && sent.length > 0;
    if (carriesText) for (const k of doc.keep) if (!present(sent, k.value)) r.losses.add(`${k.field}=${k.value}`);
  }
  return r;
}

const quiet = async fn => {
  const saved = { error: console.error, warn: console.warn, log: console.log };
  console.error = console.warn = console.log = () => {};
  try { return await fn(); } finally { Object.assign(console, saved); }
};

// ---------------------------------------------------------------- the Smart Inbox

/** A live model client over a fetch that records every request and answers with the schema's empty reply. */
function capturingClient(domain = "unknown") {
  const calls = [];
  const fetch = async (url, init) => {
    const body = init.body ? JSON.parse(init.body) : null;
    calls.push({ url, headers: init.headers, body });
    if (url === COUNT_TOKENS_URL) return Response.json({ input_tokens: 1500 });
    if (url === BATCHES_URL) return Response.json({ id: "msgbatch_egress1" });
    if (taskOf(body) === "classify" && domain !== "unknown") {
      // A careful model names the document's domain and quotes its first words, so the router goes on to extract it.
      const excerpt = body.messages[0].content[0].source.data;
      const evidence = excerpt.split(/\s+/).slice(0, 4).join(" ");
      return Response.json(cannedMessage(body, { domain, booking_kind: domain === "booking" ? "hotel" : "none", sensitive: "none", evidence }).message);
    }
    return Response.json(cannedMessage(body, emptyReply(body.output_config.format.schema)).message);
  };
  return { client: createModelClient({ mode: "live", apiKey: API_KEY, fetch }), calls };
}
const routerDeps = client => ({ adapters: ALL_ADAPTERS, client, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY });
const base = { capturedAt: CAPTURED_AT, timeZone: "Europe/London", locale: "en-GB", structured: null };
const textInput = d => ({ ...base, kind: "text", text: d.text, url: d.url ?? null, title: d.title ?? null, file: null });
const sidecarInput = d => ({ ...base, kind: "file", text: `${d.text}\f`, url: d.url ?? null, title: d.title ?? null, file: { mime: "application/pdf", pages: 1, base64: null } });
const IMAGE_B64 = `/9j/${"A".repeat(2000)}`;
const imageInput = d => ({ ...base, kind: "file", text: null, url: d.url ?? null, title: d.title ?? null, file: { mime: "image/jpeg", pages: null, base64: IMAGE_B64 } });
const DOMAIN_OF = { receipt: "receipt", bill: "receipt", booking: "booking", email: "booking", change: "booking", invoice: "invoice", recipe: "recipe",
  url: "link", notes: "link", list: "shopping_list", statement: "unknown" };
const isMessages = c => c.url === ANTHROPIC_URL;
const isCount = c => c.url === COUNT_TOKENS_URL;
/** The task a messages request carried, by its system prompt. */
const taskOf = body => Object.keys(SYSTEM_PROMPTS).find(k => SYSTEM_PROMPTS[k] === body.system);

const http = (status, headers, body = "") => Buffer.concat([Buffer.from([`HTTP/1.1 ${status} X`, ...Object.entries(headers).map(([k, v]) => `${k}: ${v}`), "", ""].join("\r\n")), Buffer.from(body)]);
function fakeNet(sites) {
  return {
    async resolve() { return ["93.184.216.34"]; },
    async connect() {
      let reply = Buffer.alloc(0), sent = false;
      return {
        close() {},
        writable: new WritableStream({ write(chunk) { const host = /Host: ([^\r]+)/.exec(new TextDecoder().decode(chunk))[1]; reply = sites[host] ?? http(404, {}); } }),
        readable: new ReadableStream({ pull(c) { if (sent) c.close(); else { sent = true; c.enqueue(new Uint8Array(reply)); } } }, { highWaterMark: 0 }),
      };
    },
  };
}
const htmlReply = body => http(200, { "Content-Type": "text/html", "Content-Length": Buffer.byteLength(body) }, body);

/** classified-by-the-model requests the router made while extracting (reachable in production). */
export const CLASSIFY_REACHED = new Set();

await quiet(async () => {
  for (const d of DOCUMENTS) {
    const hasText = d.text.trim() !== "";
    const counts = [];
    // classify: the excerpt, as classifyByModel sends it (skipped when the sensitive scan would stop the item first).
    if (hasText && !scanSensitive(prepareSource(textInput(d)).text)) {
      const { client, calls } = capturingClient();
      const excerpt = minimalText(prepareSource(textInput(d)));
      if (excerpt) {
        const ctx = { capturedAt: CAPTURED_AT, timeZone: "Europe/London", locale: "en-GB" };
        await client.send(messagesBody(buildPrompt("classify", { kind: "text", text: excerpt }, ctx), SCHEMAS.classify, SONNET, MAX_OUTPUT_TOKENS.classify, false));
      }
      record("inbox.classify", d, calls.filter(isMessages));
    }
    // extract: a text item and a device sidecar
    for (const [path, input] of [["inbox.extract.text", textInput(d)], ["inbox.extract.sidecar", sidecarInput(d)]]) {
      if (!hasText) continue;
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeImport(input, routerDeps(client));
      const sent = calls.filter(isMessages);
      if (sent.some(c => taskOf(c.body) === "classify")) CLASSIFY_REACHED.add(`${path}::${d.id}`);
      record(path, d, sent);
      counts.push(...calls.filter(isCount));
    }
    // extract: a file with no text goes as bytes (opaque)
    {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeImport(imageInput(d), routerDeps(client));
      record("inbox.extract.file", d, calls.filter(isMessages), { keeps: false });
      counts.push(...calls.filter(isCount));
    }
    // extract: a URL item, whose page a mocked fetch serves; the worker passes the page's structured data only
    if (d.url && d.page) {
      const link = fetchableLink(d.url);
      const host = new URL(d.url).host;
      const page = link ? await fetchStructuredPage(fakeNet({ [host]: htmlReply(d.page) }), link) : { ok: false };
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeImport({ ...base, kind: "url", text: null, url: d.url, title: null, file: null, structured: page.ok ? page.structured : null }, routerDeps(client));
      record("inbox.extract.page", d, calls.filter(isMessages), { keeps: false });
      counts.push(...calls.filter(isCount));
    }
    // routeChange: a notice about a booking the person has
    if (hasText && ["booking", "email", "change", "receipt"].includes(d.kind)) {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      await routeChange(textInput(d), routerDeps(client));
      record("inbox.change", d, calls.filter(isMessages));
      counts.push(...calls.filter(isCount));
    }
    // the overnight lane: the standard calls the router makes first, and the Message Batches request
    if (hasText) {
      const { client, calls } = capturingClient(DOMAIN_OF[d.kind]);
      const step = await routeOvernight(textInput(d), routerDeps(client));
      if (step.kind === "batch") await client.submitBatch([{ customId: randomUUID(), body: step.body }]);
      record("inbox.batch", d, calls.filter(c => isMessages(c) || c.url === BATCHES_URL));
      counts.push(...calls.filter(isCount));
    }
    record("inbox.count", d, counts, { keeps: false });
  }
});

// ---------------------------------------------------------------- parse-receipt

const PDF_B64 = `JVBERi0xLjQK${"A".repeat(2000)}`;
const KINDS = { receipt: ["receipt"], bill: ["bill"], booking: ["booking", "email", "change"] };

await quiet(async () => {
  const run = async (path, doc, body, { keeps = true, count = null } = {}) => {
    const h = receiptHarness({ quota: allowedQuota({ free_remaining: 3 }), provider: () => Response.json(claudeMessage({})) });
    await h.handler(h.request(body));
    const asRequests = list => list.map(c => ({ url: c.url, headers: c.init.headers, body: c.body }));
    record(path, doc, asRequests(h.requests), { keeps });
    if (count) record(count, doc, asRequests(h.counts), { keeps: false });
  };
  for (const d of DOCUMENTS) {
    if (KINDS.receipt.includes(d.kind)) {
      await run("receipt.grocery", d, { ocrText: d.text });
      await run("receipt.grocery_image", d, { imageBase64: IMAGE_B64, ocrText: d.text }, { keeps: false });
    }
    if (KINDS.bill.includes(d.kind)) await run("receipt.bill", d, { mode: "bill", ocrText: d.text, currencyHint: "GBP" });
    if (KINDS.booking.includes(d.kind)) {
      await run("receipt.booking", d, { mode: "booking", text: d.text, today: "2026-12-18", locale: "en-GB" });
      await run("receipt.booking_image", d, { mode: "booking", imageBase64: IMAGE_B64, today: "2026-12-18", locale: "en-GB" }, { keeps: false });
      await run("receipt.booking_pdf", d, { mode: "booking", pdfBase64: PDF_B64, today: "2026-12-18", locale: "en-GB" }, { keeps: false, count: "receipt.booking_count" });
    }
  }
});

// ---------------------------------------------------------------- trip-ai

const INTERESTS_PREF = { interests: ["food", "culture"], transport: ["walk"], pace: "balanced", budget: "medium", startHour: 9, endHour: 20,
  maxWalkMinutes: 20, avoid: [], needs: { children: false, stepFree: true, meals: true } };

/** The run input for a trip named [name] with one plan per line of [lines]; [address] sits in the places and nowhere else. */
function tripInput(doc, address) {
  const zone = "Europe/Madrid";
  const place = (name, extra = {}) => ({ name, address: address ?? null, lat: 40.4168, lng: -3.7038, tz: zone, ...extra });
  const stops = [["s1", "Madrid", "2027-03-20", "2027-03-21"], ["s2", "Toledo", "2027-03-21", "2027-03-22"]];
  const plans = doc.text.split("\n").map((name, i) => ({ id: `p${i}`, listId: "s1", name, dayDate: "2027-03-20", startAt: `2027-03-20T${String(9 + i).padStart(2, "0")}:00:00Z`,
    endAt: `2027-03-20T${String(10 + i).padStart(2, "0")}:00:00Z`, durationMinutes: 60, place: place(name), travelMode: null, booked: false }));
  return {
    runId: "r1", actor: "6f1c2a9e-3b7d-4e58-9a21-c4d8e7f03b16", tripId: "t1", mode: "shared", hash: "h", replaceIds: [], local: null,
    snapshot: {
      nodes: [{ id: "root", parentId: null, name: doc.title, zone: null, startDate: "2027-03-20", endDate: "2027-03-22", place: null },
        ...stops.map(([id, name, startDate, endDate]) => ({ id, parentId: "root", name, zone, startDate, endDate, place: place(name) }))],
      plans,
    },
    scope: { listIds: ["s1", "s2"], days: ["2027-03-20", "2027-03-21"] },
    preferences: INTERESTS_PREF,
  };
}

await quiet(async () => {
  for (const d of DOCUMENTS.filter(x => x.kind === "notes")) {
    const stub = anthropicStub();
    const address = d.pii.some(p => p.kind === "address") ? ALL_CANARIES.find(c => c.kind === "address" && c.persona === d.pii.find(p => p.kind === "address").persona).value : null;
    await stubbedGenerator(stub).candidates(tripInput(d, address), new AbortController().signal);
    record("trip.generate", d, stub.calls.map(c => ({ url: c.url, headers: c.headers, body: c.body })));
  }
});

// ---------------------------------------------------------------- reading the results

const leakKeys = path => [...(RESULTS.get(path) ?? new Map())].flatMap(([id, r]) => [...r.leaks].map(l => `${id}::${l}`)).sort();
const lossKeys = path => [...(RESULTS.get(path) ?? new Map())].flatMap(([id, r]) => [...r.losses].map(l => `${id}::${l}`)).sort();

after(() => {
  if (!process.env.GDPR_PRINT) return;
  const lines = [];
  const lit = (name, f) => {
    lines.push(`export const ${name} = {`);
    for (const p of PATHS) { const k = f(p); if (k.length) lines.push(`  ${JSON.stringify(p)}: [`, ...k.map(x => `    ${JSON.stringify(x)},`), "  ],"); }
    lines.push("};");
  };
  lit("KNOWN_LEAKS", leakKeys);
  lit("KNOWN_LOSSES", lossKeys);
  const matrix = {};
  for (const p of PATHS) {
    const m = RESULTS.get(p);
    matrix[p] = { docs: m.size, sent: [...m.values()].filter(r => r.sent).length, requests: [...m.values()].reduce((n, r) => n + r.requests, 0),
      opaque: [...m.values()].reduce((n, r) => n + r.opaque, 0), leaks: leakKeys(p).length, losses: lossKeys(p).length,
      byKind: Object.fromEntries([...new Set(leakKeys(p).map(k => k.split("::")[1].split("/")[1]))].map(kind => [kind, leakKeys(p).filter(k => k.endsWith(`/${kind}`)).length])) };
  }
  // Per path and canary kind: how many were held by the documents sent, leaked in clear, or blanked (so absent from the request);
  // a blanked identifier that a feature needs (a keep with identifier: true) is lost.
  const cells = {}, notSent = {};
  for (const p of PATHS) {
    cells[p] = {};
    notSent[p] = [...RESULTS.get(p)].filter(([, r]) => !r.sent).map(([id]) => id);
    for (const [id, r] of RESULTS.get(p)) {
      if (!r.sent) continue;
      const doc = DOCUMENTS.find(d => d.id === id);
      for (const x of doc.pii) {
        const cell = (cells[p][x.kind] ??= { held: 0, leaked: 0, blanked: 0, lost: 0, unseen: 0 });
        cell.held += 1;
        if (!r.keeps) { cell.unseen += 1; if (r.leaks.has(`${x.persona}/${x.kind}`)) cell.leaked += 1; continue; }
        if (r.leaks.has(`${x.persona}/${x.kind}`)) cell.leaked += 1; else cell.blanked += 1;
        const needed = doc.keep.some(k => k.identifier && ALL_CANARIES.some(c => c.persona === x.persona && c.kind === x.kind && c.value === k.value));
        if (needed && !r.leaks.has(`${x.persona}/${x.kind}`)) cell.lost += 1;
      }
    }
  }
  lines.push("export const MATRIX = " + JSON.stringify(matrix, null, 1) + ";");
  lines.push("export const CELLS = " + JSON.stringify(cells) + ";");
  lines.push("export const NOT_SENT = " + JSON.stringify(notSent) + ";");
  lines.push("export const CLASSIFY_REACHED = " + JSON.stringify([...CLASSIFY_REACHED].sort()) + ";");
  console.log("\n=====GDPR_PRINT=====\n" + lines.join("\n") + "\n=====END=====");
});

// ---------------------------------------------------------------- the tests

test("the corpus: about twenty-five documents, each honest about the canaries it holds", () => {
  assert.ok(DOCUMENTS.length >= 20, `${DOCUMENTS.length} documents`);
  assert.equal(new Set(DOCUMENTS.map(d => d.id)).size, DOCUMENTS.length, "ids are unique");
  for (const d of DOCUMENTS) {
    const all = [d.title, d.url, d.text].filter(Boolean).join("\n");
    const got = new Set(findLeaks(all, { canaries: ALL_CANARIES.filter(c => !ID_CANARIES.includes(c)) }).leaks.map(l => `${l.persona}/${l.kind}`));
    const want = new Set(d.pii.map(p => `${p.persona}/${p.kind}`));
    assert.deepEqual([...got].sort(), [...want].sort(), `${d.id}: the pii list is the canaries in the text`);
    for (const k of d.keep) assert.ok(present(all, k.value), `${d.id}: keep ${k.field} (${k.value}) is in the document`);
  }
});

test("every path built at least one real request (a path that sends nothing would pass for the wrong reason)", () => {
  for (const p of ["inbox.classify", "inbox.extract.text", "inbox.extract.sidecar", "inbox.extract.file", "inbox.change", "inbox.batch", "inbox.count",
    "receipt.grocery", "receipt.grocery_image", "receipt.bill", "receipt.booking", "receipt.booking_image", "receipt.booking_pdf", "receipt.booking_count", "trip.generate"]) {
    assert.ok([...(RESULTS.get(p) ?? new Map()).values()].some(r => r.sent), `${p} sent nothing`);
  }
  const opaque = path => [...RESULTS.get(path).values()].reduce((n, r) => n + r.opaque, 0);
  assert.ok(opaque("inbox.extract.file") > 0 && opaque("receipt.grocery_image") > 0 && opaque("receipt.booking_pdf") > 0, "an image or PDF part is counted as opaque");
});

for (const path of PATHS) {
  test(`${path}: no new leak, and no listed leak that has stopped (KNOWN_LEAKS)`, () => {
    const found = leakKeys(path), known = (KNOWN_LEAKS[path] ?? []).slice().sort();
    const fresh = found.filter(k => !known.includes(k)), stale = known.filter(k => !found.includes(k));
    assert.deepEqual(fresh, [], `new leak(s) to the provider on ${path}: fix the code, or list them in KNOWN_LEAKS`);
    assert.deepEqual(stale, [], `${path}: fixed, so remove from KNOWN_LEAKS`);
  });
  test(`${path}: no new loss, and no listed loss that has stopped (KNOWN_LOSSES)`, () => {
    const found = lossKeys(path), known = (KNOWN_LOSSES[path] ?? []).slice().sort();
    const fresh = found.filter(k => !known.includes(k)), stale = known.filter(k => !found.includes(k));
    assert.deepEqual(fresh, [], `a needed value no longer reaches the provider on ${path}: fix the code, or list it in KNOWN_LOSSES`);
    assert.deepEqual(stale, [], `${path}: fixed, so remove from KNOWN_LOSSES`);
  });
}

test("a leak is always one the document is known to hold (a canary from nowhere is a corpus bug)", () => {
  for (const [path, docs] of RESULTS) for (const [id, r] of docs) {
    const holds = new Set(DOCUMENTS.find(d => d.id === id).pii.map(p => `${p.persona}/${p.kind}`));
    for (const l of r.leaks) assert.ok(holds.has(l), `${path} ${id}: ${l} reached the provider but the document does not hold it`);
  }
});

test("every request: only the API key in the headers, no metadata, no user, device, e-mail or token anywhere, a fixed system prompt", () => {
  const FIXED = new Set([...Object.values(SYSTEM_PROMPTS), BILL_PARSING_PROMPT, BOOKING_PARSING_PROMPT, TRIP_AI_SYSTEM]);
  const HEADERS = new Set(["x-api-key", "anthropic-version", "anthropic-beta", "content-type"]);
  const BODY_KEYS = new Set(["model", "max_tokens", "fallbacks", "output_config", "system", "messages", "requests"]);
  assert.ok(ALL_REQUESTS.length > 100, `${ALL_REQUESTS.length} requests inspected`);
  const grocery = new Set();
  for (const q of ALL_REQUESTS) {
    const at = q.path;
    assert.deepEqual(Object.keys(q.headers).filter(h => !HEADERS.has(h)), [], `${at}: an unexpected header`);
    assert.equal(q.headers["x-api-key"] === API_KEY || at.startsWith("receipt.") || at.startsWith("trip."), true, `${at}: x-api-key`);
    for (const [k, v] of Object.entries(q.headers)) if (k !== "x-api-key") assert.ok(!/Bearer|eyJ|@/.test(v), `${at}: header ${k} carries a token`);
    assert.deepEqual(scanRequest({ headers: { ...q.headers, "x-api-key": "" }, body: null }).leaks, [], `${at}: a canary in the headers`);
    for (const k of Object.keys(q.body ?? {})) assert.ok(BODY_KEYS.has(k), `${at}: unexpected body key ${k}`);
    assert.ok(!("metadata" in q.body) && !("user" in q.body) && !("user_id" in q.body), `${at}: metadata or user`);
    const systems = q.url.endsWith("/batches") ? q.body.requests.map(r => r.params.system) : q.body.system === undefined ? [] : [q.body.system];
    for (const system of systems) {
      if (at === "receipt.grocery" || at === "receipt.grocery_image") grocery.add(system); else assert.ok(FIXED.has(system), `${at}: the system prompt is not one of the fixed constants`);
      assert.deepEqual(findLeaks(system, { canaries: ALL_CANARIES }).leaks, [], `${at}: a canary in the system prompt`);
    }
    if (q.url.endsWith("/batches")) for (const r of q.body.requests) {
      assert.match(r.custom_id, /^[0-9a-f-]{36}$/, `${at}: custom_id is a random UUID`);
      assert.deepEqual(findLeaks(r.custom_id, { canaries: ID_CANARIES }).leaks, [], `${at}: custom_id names a user or device`);
      assert.ok(!("metadata" in r.params), `${at}: batch metadata`);
    }
  }
  assert.equal(grocery.size, 1, "the receipt prompt is one constant");
  assert.ok(ALL_REQUESTS.some(q => q.url.endsWith("/batches")), "a batch request was inspected");
});
