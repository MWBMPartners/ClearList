import assert from "node:assert/strict";
import test from "node:test";
import { parseBookingJson, BookingParseError, scrubbed } from "../functions/parse-receipt/booking-validation.ts";
import { entries, entry, flight, heathrow, jfk, emptyPlace } from "./booking-fixtures.mjs";

const TODAY = "2026-11-12";
const parse = (list, today = TODAY) => parseBookingJson(JSON.stringify(entries(list)), today);
const first = (fields, today) => parse([entry({ title: "X", ...fields })], today).entries[0];

test("the example flight parses to the documented reply shape", () => {
  assert.deepEqual(parse([{ ...flight, startDate: "2026-12-03", endDate: "2026-12-03" }]), {
    entries: [{
      kind: "flight", title: "British Airways", number: "BA117", reference: "XKCD42",
      start: { date: "2026-12-03", time: "10:30", place: { name: "London Heathrow Terminal 5", address: null, city: "London",
        country: "United Kingdom", code: "LHR", timeZone: "Europe/London" } },
      end: { date: "2026-12-03", time: "13:05", place: { name: "John F. Kennedy International Airport Terminal 7", address: null,
        city: "New York", country: "United States", code: "JFK", timeZone: "America/New_York" } },
      costMinor: 45200, currency: "GBP", details: "Seat 32A",
    }],
    truncated: false,
  });
  assert.deepEqual(Object.keys(parse([flight]).entries[0]),
    ["kind", "title", "number", "reference", "start", "end", "costMinor", "currency", "details"]);
  assert.deepEqual(Object.keys(parse([flight]).entries[0].start.place), ["name", "address", "city", "country", "code", "timeZone"]);
});

test("kind is case-insensitive and unknown kinds become other", () => {
  assert.equal(first({ kind: "Flight" }).kind, "flight");
  assert.equal(first({ kind: "spaceship" }).kind, "other");
  assert.equal(first({ kind: 7 }).kind, "other");
});

test("the title falls back to the number, then the start place, then the end place, else the entry is dropped", () => {
  assert.equal(parse([entry({ number: "BA117" })]).entries[0].title, "BA117");
  assert.equal(parse([entry({ startPlace: heathrow, endPlace: jfk })]).entries[0].title, heathrow.name);
  assert.equal(parse([entry({ endPlace: jfk })]).entries[0].title, jfk.name);
  assert.equal(parse([entry({ title: "anna@example.com", number: "TR9" })]).entries[0].title, "TR9");
  assert.equal(parse([entry(), entry({ title: "Kept" })]).entries.length, 1);
  assert.throws(() => parse([entry()]), error => error instanceof BookingParseError && error.code === "NO_BOOKINGS");
  assert.throws(() => parse([]), error => error instanceof BookingParseError && error.code === "NO_BOOKINGS");
});

test("dates must be real and inside the window; times are HH:MM and need their date", () => {
  assert.equal(first({ startDate: "2026-02-30" }).start, null);
  assert.equal(first({ startDate: "2031-01-01" }).start, null);
  assert.equal(first({ startDate: "2026-11-12" }).start.date, "2026-11-12");
  // today + 1,100 days is the last day; one more is out. today - 400 days is the first.
  assert.equal(first({ startDate: "2029-11-16" }).start?.date, "2029-11-16");
  assert.equal(first({ startDate: "2029-11-17" }).start, null);
  assert.equal(first({ startDate: "2025-10-08" }).start?.date, "2025-10-08");
  assert.equal(first({ startDate: "2025-10-07" }).start, null);
  assert.equal(first({ startDate: "2026-12-01", startTime: "24:00" }).start.time, null);
  assert.equal(first({ startDate: "2026-12-01", startTime: "9:30" }).start.time, null);
  assert.equal(first({ startDate: "2026-12-01", startTime: "09:30" }).start.time, "09:30");
  assert.equal(first({ startDate: "2026-12-01", startTime: "23:59" }).start.time, "23:59");
  assert.equal(first({ startDate: "2026-12-01", startTime: "12:60" }).start.time, null);
  // A time without a date is dropped, and an endpoint with nothing left is null.
  assert.equal(first({ startTime: "09:30" }).start, null);
  assert.deepEqual(first({ startTime: "09:30", startPlace: heathrow }).start.time, null);
  assert.equal(first({ startDate: 20261201 }).start, null);
});

test("time zones: the M4 pattern and Intl; codes are uppercased", () => {
  const tz = timeZone => first({ startDate: "2026-12-01", startPlace: { ...heathrow, timeZone } }).start.place.timeZone;
  assert.equal(tz("Europe/Lndon"), null);
  assert.equal(tz("../../etc"), null);
  assert.equal(tz("Asia/Calcutta"), "Asia/Calcutta");
  assert.equal(tz("Europe/London"), "Europe/London");
  // N1: the canonical id, so both clients' case-sensitive parsers accept it.
  assert.equal(tz("europe/london"), "Europe/London");
  assert.equal(tz("EUROPE/LONDON"), "Europe/London");
  assert.equal(tz("uTc"), "UTC");
  const code = c => first({ startDate: "2026-12-01", startPlace: { ...heathrow, code: c } }).start.place.code;
  assert.equal(code("lhr"), "LHR");
  assert.equal(code("LHR1234"), null);
  assert.equal(code("L"), null);
});

test("prices become minor units at the ISO exponent; a bad price never fails the entry", () => {
  const cost = (priceAmount, priceCurrency) => { const e = first({ priceAmount, priceCurrency }); return [e.costMinor, e.currency]; };
  assert.deepEqual(cost(452, "gbp"), [45200, "GBP"]);
  assert.deepEqual(cost(3500, "JPY"), [3500, "JPY"]);
  assert.deepEqual(cost(12.3456, "KWD"), [12346, "KWD"]);
  assert.deepEqual(cost(0, "EUR"), [0, "EUR"]);
  assert.deepEqual(cost(-5, "GBP"), [null, null]);
  assert.deepEqual(cost(2e21, "GBP"), [null, null]);
  assert.deepEqual(cost(10_000_000.01, "GBP"), [null, null]);
  assert.deepEqual(cost(10_000_000, "GBP"), [1_000_000_000, "GBP"]);
  assert.deepEqual(cost(5, "XXX"), [null, null]);
  assert.deepEqual(cost(5, ""), [null, null]);
  assert.deepEqual(cost(null, "GBP"), [null, null]);
  assert.deepEqual(cost("5", "GBP"), [null, null]);
});

test("scrubs: cards and emails become null, other numbers survive", () => {
  assert.equal(first({ reference: "4111 1111 1111 1111" }).reference, null);
  assert.equal(first({ reference: "4111-1111-1111-1111" }).reference, null);
  assert.equal(first({ reference: "PAY 4111111111111111 OK" }).reference, null);
  assert.equal(first({ details: "Card ****1111" }).details, "Card ****1111");
  assert.equal(first({ title: "anna@example.com", number: "N1" }).title, "N1");
  assert.equal(first({ details: "Contact anna@example.com" }).details, null);
  assert.equal(first({ details: "Gate A@12" }).details, "Gate A@12");
  // Luhn-valid 13 digits is lost (design D8); an invalid run, or a short valid one, is kept.
  assert.equal(first({ reference: "4222222222222" }).reference, null);
  assert.equal(first({ reference: "4222222222225" }).reference, "4222222222225");
  assert.equal(first({ reference: "0000000000018" }).reference, null);
  assert.equal(first({ reference: "1234567890" }).reference, "1234567890");
  assert.equal(first({ startDate: "2026-12-01", startPlace: { ...heathrow, address: "4111 1111 1111 1111" } }).start.place.address, null);
  assert.equal(scrubbed("call 020 7946 0958"), false);
});

test("text is cleaned and bounded", () => {
  assert.equal(first({ reference: "  AB  12 \n C " }).reference, "AB 12 C");
  assert.equal(first({ title: "Hotel‮ evil \u{E0049}\u{E0047}​ Name" }).title, "Hotel evil Name");
  assert.equal(first({ title: "A".repeat(300) }).title.length, 200);
  assert.equal(first({ number: "B".repeat(30) }).number.length, 20);
  assert.equal(first({ details: "d".repeat(400) }).details.length, 300);
  assert.equal(first({ reference: "   " }).reference, null);
  assert.equal(first({ details: 5 }).details, null);
});

test("places: city fills a missing name; a place with neither is null", () => {
  const where = startPlace => first({ startDate: "2026-12-01", startPlace }).start;
  assert.deepEqual(where({ ...emptyPlace, city: "Paris" }).place,
    { name: "Paris", address: null, city: "Paris", country: null, code: null, timeZone: null });
  assert.equal(where({ ...emptyPlace, country: "France", address: "1 Rue X" }).place, null);
  assert.deepEqual(where(emptyPlace), { date: "2026-12-01", time: null, place: null });
  assert.equal(where("Paris").place, null);
});

test("more than 20 entries are cut to 20 and flagged; 20 are not", () => {
  const many = n => parse(Array.from({ length: n }, (_, i) => entry({ title: `T${i}` })));
  const cut = many(21);
  assert.equal(cut.entries.length, 20);
  assert.equal(cut.truncated, true);
  assert.equal(cut.entries[19].title, "T19");
  assert.equal(many(25).entries.length, 20);
  assert.equal(many(20).truncated, false);
  // Dropped (nameless) entries don't count toward the 20.
  const mixed = parse([...Array.from({ length: 20 }, (_, i) => entry({ title: `T${i}` })), entry()]);
  assert.equal(mixed.truncated, false);
});

test("malformed replies are errors, not NO_BOOKINGS", () => {
  assert.throws(() => parseBookingJson('{"entries":"x"}', TODAY), error => !(error instanceof BookingParseError));
  assert.throws(() => parseBookingJson('{"entries":["x"]}', TODAY), error => !(error instanceof BookingParseError));
  assert.throws(() => parseBookingJson("[]", TODAY), error => !(error instanceof BookingParseError));
  assert.throws(() => parseBookingJson("nope", TODAY));
  assert.throws(() => parseBookingJson(" ".repeat(100_001), TODAY));
  assert.equal(parseBookingJson("```json\n" + JSON.stringify(entries([flight])) + "\n```", TODAY).entries.length, 1);
});

test("S1: links, scheme URLs and international phone numbers null the field; names that look like hosts survive", () => {
  for (const value of ["Visit https://evil.example/pay", "Manage at www.ba.example", "Call +44 20 3000 0000", "ba-manage.example/login",
    "javascript:alert(1)", "tel:+442030000000", "MAILTO:a", "ftp://x", "see data:text/html,hi", "+1 (212) 555-0100"]) {
    assert.equal(scrubbed(value), true, value);
    assert.equal(first({ details: value }).details, null, value);
    assert.equal(first({ reference: value }).reference, null, value);
  }
  assert.equal(first({ title: "javascript:alert(1)", number: "N1" }).title, "N1");
  const where = name => first({ startDate: "2026-12-01", startPlace: { ...heathrow, name, city: "" } }).start.place;
  assert.equal(where("javascript:alert(1)"), null);
  assert.equal(first({ startDate: "2026-12-01", startPlace: { ...heathrow, address: "x.example/a" } }).start.place.address, null);
  for (const value of ["Booking.com", "XKCD42", "BA117", "St. Pancras", "Terminal 5", "Seat 32A", "020 7946 0958", "Gate 4/5", "12:30"]) {
    assert.equal(scrubbed(value), false, value);
  }
  assert.equal(first({ title: "Booking.com" }).title, "Booking.com");
  assert.equal(first({ reference: "XKCD42" }).reference, "XKCD42");
});

test("S2: an email or card that straddles a length cap is scrubbed whole, never leaked in part", () => {
  const e = first({
    title: "x".repeat(179) + " anna.smith@example.com", reference: "R".repeat(181) + " 4111 1111 1111 1111",
    details: "d".repeat(285) + " pay@corp.example.org", number: "N1",
  });
  assert.deepEqual([e.title, e.reference, e.details], ["N1", null, null]);
  // A value past the window is only cut, never scrubbed whole: no quadratic blow-up on a huge field.
  const started = performance.now();
  assert.equal(first({ details: "a@a.co ".repeat(9000) }).details, null);
  assert.ok(first({ details: "a@".repeat(30_000) }).details.length >= 299);
  assert.ok(first({ details: "a ".repeat(30_000) }).details.length >= 299);
  assert.ok(performance.now() - started < 3000);
  // An email entirely beyond the 64-point window is cut off, not leaked: the kept text has none of it.
  assert.equal(first({ details: "d".repeat(400) + " a@b.com" }).details.includes("@"), false);
});

test("N2: hidden code points are removed; card and email checks see through separators and fullwidth forms", () => {
  const hidden = ["\u034F", "\u17B4", "\u17B5", "\u180B", "\u180C", "\u180D", "\uFE00", "\uFE0E", "\u{E0100}", "\u{E01EF}",
    "\u{1BCA0}", "\u{1BCA3}", "\u{1D173}", "\u{1D17A}"];
  for (const ch of hidden) assert.equal(first({ title: `Ri${ch}tz` }).title, "Ritz", JSON.stringify(ch));
  assert.equal(first({ title: "Ritz" + Array.from("IGNORE", c => String.fromCodePoint(0xE0100 + c.charCodeAt(0))).join("") }).title, "Ritz");
  assert.equal(first({ title: "Pizza \uFE0F\u2764\uFE0F" }).title, "Pizza \uFE0F\u2764\uFE0F");   // VS16 is kept
  for (const card of ["4111–1111–1111–1111", "4111.1111.1111.1111", "4111 - 1111 - 1111 - 1111", "４１１１１１１１１１１１１１１１",
    "4111\u034F1111\u034F1111\u034F1111", "4111\uFE0F1111\uFE0F1111\uFE0F1111", "4111\u20111111\u20121111\u20131111"]) {
    assert.equal(first({ reference: card }).reference, null, JSON.stringify(card));
  }
  assert.equal(first({ title: "anna＠example.com", number: "N1" }).title, "N1");
  assert.equal(first({ title: "a\u034Fnna@example.com", number: "N1" }).title, "N1");
  assert.equal(first({ reference: "2026-12-03 10:30" }).reference, "2026-12-03 10:30");
});

test("N4: the field caps are exactly 200, 500, 100, 100, 200 and 10", () => {
  const place = fields => first({ startDate: "2026-12-01", startPlace: { ...heathrow, ...fields } }).start.place;
  assert.equal(place({ name: "n".repeat(201) }).name.length, 200);
  assert.equal(place({ name: "n".repeat(200) }).name.length, 200);
  assert.equal(place({ address: "a".repeat(501) }).address.length, 500);
  assert.equal(place({ address: "a".repeat(500) }).address.length, 500);
  assert.equal(place({ city: "c".repeat(101) }).city.length, 100);
  assert.equal(place({ country: "k".repeat(101) }).country.length, 100);
  assert.equal(first({ reference: "r".repeat(201) }).reference.length, 200);
  assert.equal(first({ reference: "r".repeat(200) }).reference.length, 200);
  assert.equal(place({ code: "ABCDEFGHIJKL" }).code, null);
});
