// GDPR red-team round R-03 (docs/gdpr/REDTEAM_2.md, "Outcome"; docs/gdpr/PII_LAYER.md, "Strict mode"): parse-receipt's
// booking path reads a sensitive document (a clinic's letter, a pharmacy's message, an identity check) in strict mode,
// where the Inbox's gate refuses it. Both outcomes are tested on one invented letter, plus the cases strict mode must
// leave alone: an ordinary booking, and a redacted photo's OCR text (its labels are the device's plan). Every value
// here is invented for this file.
import assert from "node:assert/strict";
import test from "node:test";
import { ALL_ADAPTERS } from "../functions/_shared/inbox/adapters/index.ts";
import { cannedMessage, createModelClient } from "../functions/_shared/inbox/model.ts";
import { routeImport } from "../functions/_shared/inbox/router.ts";
import { BOOKING_MODE } from "../functions/parse-receipt/booking-scan.ts";
import { placeholderBody } from "../functions/parse-receipt/mode-scan.ts";
import { allowedQuota, claudeMessage, receiptHarness } from "./receipt-harness.mjs";
import { POLICY, SONNET } from "./inbox-replies.mjs";

/** A clinic's appointment letter: a health document by its words ("patient", "diagnosis"), and a booking by its date. */
const LETTER = `Harbourside Clinic
14 Harbour Road, Portree

Patient: Morag Lindsay   DOB 12 May 1984
Your follow-up for the diagnosis we discussed is on Wednesday 3 March 2027 at 11:15, Room 6.
Eilidh Grant will see you. Please bring referral 55821.
Fee £240.00. Call 01478 555 019 to rearrange.`;

/** What a booking needs from it, which strict mode keeps in clear. */
const NEEDED = ["Harbourside Clinic", "14 Harbour Road", "Portree", "Wednesday 3 March 2027", "11:15", "Room 6", "£240.00"];
/** What names or describes the person, which strict mode leaves out (in normal mode some of it is sent). */
const PERSONAL = ["Morag Lindsay", "12 May 1984", "Eilidh Grant", "55821", "diagnosis", "01478 555 019"];

/** The text the provider read on parse-receipt's booking path, and the booking the device got back. */
async function scanBooking(text, entry) {
  const h = receiptHarness({ quota: allowedQuota({ free_remaining: 3 }), knownNames: ["Morag Lindsay"] });
  h.provider = () => {
    const doc = h.requests.at(-1).body.messages[0].content[0].source.data;
    return Response.json(claudeMessage({ entries: [entry(doc)] }));
  };
  const res = await h.handler(h.request({ mode: "booking", text, today: "2026-12-18", locale: "en-GB" }));
  return { status: res.status, sent: h.requests.map(r => r.body.messages[0].content[0].source.data).join("\n"), reply: await res.json() };
}
const place = (name, city) => ({ name, address: "", city, country: "", code: "", timeZone: "" });
const entryOf = (title, reference) => ({ kind: "event", title, number: "", reference, startDate: "2027-03-03", startTime: "11:15",
  startPlace: place(title, "Portree"), endDate: "", endTime: "", endPlace: place("", ""), priceAmount: 240, priceCurrency: "GBP", details: "" });

test("a sensitive booking is read in strict mode: the appointment's date, time, clinic, room and city stay; names, numbers and diagnosis words go", async () => {
  assert.equal(placeholderBody({ text: LETTER }, {}, BOOKING_MODE.sensitive).strict, true, "the letter is a sensitive document");
  // The model copies the referral's placeholder into the reference, as the prompt asks: the device gets the number back.
  const { status, sent, reply } = await scanBooking(LETTER, doc => entryOf("Harbourside Clinic", doc.match(/⟦NUM_\d+⟧/)?.[0] ?? ""));
  assert.equal(status, 200);
  for (const v of NEEDED) assert.ok(sent.includes(v), `${v} reaches the model: ${sent}`);
  for (const v of PERSONAL) assert.ok(!sent.includes(v), `${v} never reaches the model: ${sent}`);
  const booking = reply.booking.entries[0];
  assert.equal(booking.title, "Harbourside Clinic");
  assert.equal(booking.reference, "55821", "a strict placeholder is restored like any other");
  assert.equal(booking.start.date, "2027-03-03");
  assert.equal(booking.start.time, "11:15");
});

test("the same letter in normal mode would send more: strict mode is what keeps the second name, the number and the diagnosis out", () => {
  const normal = placeholderBody({ text: LETTER }, {}).body.text;
  assert.ok(["Eilidh Grant", "55821", "diagnosis"].every(v => normal.includes(v)), normal);
});

test("the Inbox's gate refuses the same letter outright: no model reads it there", async () => {
  const calls = [];
  const fetch = async (url, init) => { calls.push(url); return Response.json(cannedMessage(JSON.parse(init.body), {}).message); };
  const client = createModelClient({ mode: "live", apiKey: "sk-ant-test", fetch });
  const route = await routeImport({ capturedAt: "2026-12-18T10:00:00Z", timeZone: "Europe/London", locale: "en-GB", structured: null, kind: "text",
    text: LETTER, url: null, title: null, file: null }, { adapters: ALL_ADAPTERS, client, models: { classify: SONNET, extract: SONNET, escalate: null }, policy: POLICY });
  assert.equal(route.status, "review");
  assert.equal(route.reason, "sensitive");
  assert.equal(route.sensitive, "health");
  assert.deepEqual(calls, [], "nothing is sent");
});

test("an ordinary booking is not strict: a band's name, a seat and an order number are read as they are", async () => {
  const ticket = `Your e-ticket: Floating Gardens live at the Usher Hall, Edinburgh
Saturday 6 March 2027, doors 19:00. Row F, seat 22. Order 55-20418. Total £48.50.`;
  assert.equal(placeholderBody({ text: ticket }, {}, BOOKING_MODE.sensitive).strict, false);
  const { status, sent } = await scanBooking(ticket, () => entryOf("Floating Gardens", ""));
  assert.equal(status, 200);
  for (const v of ["Floating Gardens", "Usher Hall", "seat 22", "55-20418", "£48.50"]) assert.ok(sent.includes(v), `${v} is read: ${sent}`);
});

test("a redacted photo's OCR text is never strict: its placeholders must be the ones the device drew from the plan", () => {
  const r = placeholderBody({ imageBase64: "/9j/AAAA", ocrText: LETTER }, {}, BOOKING_MODE.sensitive);
  assert.equal(r.strict, false);
  assert.ok(r.body.ocrText.includes("Eilidh Grant"), "the plan's placeholders, not strict mode's");
});
