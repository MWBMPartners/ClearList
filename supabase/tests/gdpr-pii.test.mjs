// GDPR sweep, decision G-D1 (docs/gdpr/PII_LAYER.md): the shared personal-data detector and its placeholders
// (supabase/functions/_shared/pii). Every value here is invented for this file and belongs to no persona of the egress
// corpus (gdpr/personas.mjs), so a detector tuned to the corpus would fail here: detection must come from labels,
// shapes and checksums. Positives, near-miss negatives, round trips, and the ReDoS bound.
import assert from "node:assert/strict";
import test from "node:test";
import { inspect } from "node:util";
import { detect } from "../functions/_shared/pii/detect.ts";
import { blank, maskCard, PiiMap, placeholders, restore, restoreJson, tokenise } from "../functions/_shared/pii/tokenise.ts";

/** The spans of [kind] in [text], as values. */
const found = (text, kind, ctx) => detect(text, ctx).filter((s) => !kind || s.kind === kind).map((s) => s.value);
/** Asserts each [value] is found as [kind] in [text]. */
const finds = (text, kind, ...values) => {
  const got = found(text, kind);
  for (const v of values) assert.ok(got.includes(v), `${kind} ${JSON.stringify(v)} in ${JSON.stringify(text)}: got ${JSON.stringify(detect(text))}`);
};
/** Asserts no span touches any of [values] in [text] (they stay in clear). */
const keeps = (text, ...values) => {
  const spans = detect(text);
  for (const v of values) {
    const at = text.indexOf(v);
    assert.ok(at >= 0, `${v} is in the text`);
    const hit = spans.find((s) => s.start < at + v.length && at < s.end);
    assert.equal(hit, undefined, `${JSON.stringify(v)} must stay in clear in ${JSON.stringify(text)}, but ${hit?.kind} took ${JSON.stringify(hit?.value)}`);
  }
};

// ---------------------------------------------------------------- detectors

test("e-mails: plain and obfuscated", () => {
  finds("Write to lena.voss@example.org today", "email", "lena.voss@example.org");
  finds("Contact: lena.voss [at] example [dot] org", "email", "lena.voss [at] example [dot] org");
  finds("Reply to t.okafor(at)mail(dot)example(dot)com please", "email", "t.okafor(at)mail(dot)example(dot)com");
  finds("send it to pablo at correo dot es", "email", "pablo at correo dot es");
  keeps("Dinner at Casa Pepe then drinks at nine", "Casa Pepe", "nine");
  keeps("Tickets at the venue dot matrix display", "venue dot matrix");
});

test("phones: UK, IE, US, ES, DE, FR, international and national; dates, amounts and times beside them stay whole", () => {
  finds("Mobile: +44 7700 900123", "phone", "+44 7700 900123");
  finds("call 020 7946 0018 after six", "phone", "020 7946 0018");
  finds("Tel 0345 600 1234 13/12/2026 14:32", "phone", "0345 600 1234");
  keeps("Tel 0345 600 1234 13/12/2026 14:32", "13/12/2026", "14:32");
  finds("Phone (212) 555-0143", "phone", "(212) 555-0143");
  finds("ring 212-555-0143", "phone", "212-555-0143");
  finds("+353 1 555 0199", "phone", "+353 1 555 0199");
  finds("móvil 655 12 34 56", "phone", "655 12 34 56");
  finds("Handy: +49 30 1234567", "phone", "+49 30 1234567");
  finds("Portable : 06 12 34 56 78", "phone", "06 12 34 56 78");
  finds("Call us on 087 123\n4567 for help", "phone", "087 123\n4567");
  keeps("Total £1,234.56 paid 2026-12-13 at 09:30, flight BA0117 seat 32A, train 9014", "£1,234.56", "2026-12-13", "09:30", "BA0117", "32A", "9014");
});

test("a business's own phone is kept: the hotel's, the reception's", () => {
  keeps("Hotel tel: +33 1 42 68 53 00", "+33 1 42 68 53 00");
  keeps("Reception: +44 20 7946 0999", "+44 20 7946 0999");
  finds("Guest mobile: +44 20 7946 0999", "phone", "+44 20 7946 0999");
});

test("cards: Luhn-valid runs of 13 to 19 digits in any grouping, masked for good", () => {
  finds("VISA 4111 1111 1111 1111 exp 12/29", "card", "4111 1111 1111 1111");
  finds("card 4111-1111-1111-1111", "card", "4111-1111-1111-1111");
  finds("pan 5555555555554444", "card", "5555555555554444");
  finds("AMEX 3714 496353 98431", "card", "3714 496353 98431");
  finds("Card 4 1 1 1  1111\n1111 1111 thanks", "card", "4 1 1 1  1111\n1111 1111");
  assert.deepEqual(found("Card 4111 1111 1111 1112", "card"), [], "a Luhn-invalid run is not a card");
  keeps("Paid with card ending 1111; VISA ************1111", "1111", "************1111");
  assert.equal(maskCard("4111 1111 1111 1111"), "•••• 1111");
  assert.equal(tokenise("VISA 4111 1111 1111 1111").text, "VISA •••• 1111");
});

test("IBANs by mod 97, and labelled sort codes and accounts", () => {
  finds("IBAN GB82 WEST 1234 5698 7654 32", "iban", "GB82 WEST 1234 5698 7654 32");
  finds("IBAN: DE89370400440532013000.", "iban", "DE89370400440532013000");
  assert.deepEqual(found("IBAN GB82 WEST 1234 5698 7654 33", "iban"), [], "a failed checksum is no IBAN");
  finds("Sort code: 20-00-00  Account number: 55779911", "bank", "20-00-00", "55779911");
  finds("Kontonummer 0532013000", "bank", "0532013000");
  keeps("Account holder: see below; Account type: current", "current");
});

test("national ids: UK NI, Spanish DNI and NIE, US SSN, NHS by checksum or label", () => {
  finds("NI number AB 12 34 56 C", "id", "AB 12 34 56 C");
  finds("Their NINO is AB123456C.", "id", "AB123456C");
  finds("DNI 12345678Z", "id", "12345678Z");
  finds("NIE X1234567L", "id", "X1234567L");
  finds("SSN 123-45-6789", "id", "123-45-6789");
  finds("patient 943 476 5919", "id", "943 476 5919");
  finds("NHS no: 401 023 2137", "id", "401 023 2137");
  assert.deepEqual(found("DNI-like 12345678A", "id"), [], "a wrong DNI letter is no DNI");
  assert.deepEqual(found("ref 000-12-3456", "id"), [], "area 000 is no SSN");
});

test("passports and dates of birth, labelled, in five languages", () => {
  finds("Passport no: 120382978", "id", "120382978");
  finds("Reisepass: C4J7K2M9X", "id", "C4J7K2M9X");
  finds("Pasaporte PAB123456 issued 2020", "id", "PAB123456");
  finds("Date of birth: 02/05/1990", "dob", "02/05/1990");
  finds("DOB 7 Jan 1984", "dob", "7 Jan 1984");
  finds("Geburtsdatum: 2. Mai 1990", "dob", "2. Mai 1990");
  finds("Fecha de nacimiento: 3 de mayo de 1985", "dob", "3 de mayo de 1985");
  finds("Date de naissance : 12 juin 1979", "dob", "12 juin 1979");
  finds("Data di nascita: 1990-05-02", "dob", "1990-05-02");
  keeps("Check-in 02/05/2027, flight on 7 Jan 2027", "02/05/2027", "7 Jan 2027");
});

test("IP addresses, v4 and v6; versions, dates and times are not", () => {
  finds("from IP 203.0.113.9 at noon", "ip", "203.0.113.9");
  finds("client 2001:db8::1 connected", "ip", "2001:db8::1");
  keeps("Version 1.2.3 on 12.12.2026 at 10:00:00", "1.2.3", "12.12.2026", "10:00:00");
});

test("number plates: labelled, and the UK format", () => {
  finds("Vehicle AB51 CDE parked", "plate", "AB51 CDE");
  finds("Kennzeichen: B-AB 1234", "plate", "B-AB 1234");
  finds("Matrícula 1234 BCD", "plate", "1234 BCD");
  keeps("Vehicle: Ford Focus estate", "Ford Focus");
  keeps("Flight BA0117 from T5, gate B32", "BA0117", "B32");
});

test("references: booking, PNR, order, ticket, loyalty, in five languages; never flight, train, seat or a bare code", () => {
  finds("Booking reference: K8DPQ2", "ref", "K8DPQ2");
  finds("PNR: QWERTZ", "ref", "QWERTZ");
  finds("Your booking K8DPQ2 is confirmed", "ref", "K8DPQ2");
  finds("Order #A1B2C3D4 shipped", "ref", "A1B2C3D4");
  finds("E-ticket number: 157-2345678901", "ref", "157-2345678901");
  finds("Frequent flyer: LH 992001834", "ref", "LH 992001834");
  finds("Localizador: 7HJK2P", "ref", "7HJK2P");
  finds("Buchungsnummer: 4711-0815", "ref", "4711-0815");
  finds("Numéro de réservation : FR12345", "ref", "FR12345");
  finds("Codice di prenotazione: ABC123", "ref", "ABC123");
  finds("Membership no 88 1234 5678", "ref", "88 1234 5678");
  keeps("Order #A1B2C3D4", "Order");
  keeps("Code #A1B2C3D4 on the box", "#A1B2C3D4");
  keeps("Flight BA0117, train 9014, seat 32A, coach C, invoice INV-2041, total 1234.56", "BA0117", "9014", "32A", "INV-2041", "1234.56");
  keeps("Your booking is confirmed. Booking confirmed.", "confirmed");
});

test("names: labelled fields, honorifics, greetings, signatures, phrases and the airline form, in five languages", () => {
  finds("Guest: Lena Voss", "name", "Lena Voss");
  finds("Passenger: VOSS/LENA MRS", "name", "VOSS/LENA MRS");
  finds("Dear Mr Tomás Ferreira,\nthanks", "name", "Tomás Ferreira");
  finds("You were served by Ingrid", "name", "Ingrid");
  finds("Best regards,\nPaolo Rinaldi\nFront Office", "name", "Paolo Rinaldi");
  finds("Titular: Lucía Fernández de la Vega", "name", "Lucía Fernández de la Vega");
  finds("Gast: Jörg Bäumer", "name", "Jörg Bäumer");
  finds("Nom : Hélène Marchand", "name", "Hélène Marchand");
  finds("Cliente: Giulia Conti", "name", "Giulia Conti");
  finds("Cardholder: A. N. Other", "name", "A. N. Other");
  finds("Lunch with Priya Raman, 1pm", "name", "Priya Raman");
  finds("booked under Ödön Szabó", "name", "Ödön Szabó");
  finds("flowers for Maeve O'Connor", "name", "Maeve O'Connor");
  finds("Pay by transfer to Brennan/J", "name", "Brennan/J");
  finds("From: Ines Duarte <ines@example.pt>", "name", "Ines Duarte");
  finds("Customer Mar\ngarita Lopez", "name", "Mar\ngarita Lopez");
  keeps("Guest Relations Manager", "Guest Relations Manager");
  keeps("Dear Customer,\nwelcome", "Customer");
  keeps("Fly with British Airways today", "British Airways");
  keeps("Burger with Sweet Potato Fries 12.50", "Sweet Potato Fries");
  keeps("Coast Starlight 11 from LHR/JFK", "Coast Starlight", "LHR/JFK");
  keeps("Recipe: bake with the lemon and sugar", "lemon");
});

test("known names: the caller's own, and names spelled by an e-mail address in the text", () => {
  assert.deepEqual(found("Collect from Delgado's flat", "name"), []);
  assert.deepEqual(found("Collect from Delgado's flat", "name", { knownNames: ["Rosa Delgado"] }), ["Delgado"]);
  assert.deepEqual(found("Note for ROSA DELGADO and rosa", "name", { knownNames: ["Rosa Delgado"] }), ["ROSA DELGADO"]);
  assert.deepEqual(found("Jürgen Weiß will meet Juergen Weiss", "name", { knownNames: ["Jürgen Weiß"] }), ["Jürgen Weiß", "Juergen Weiss"]);
  finds("Contact emil.strand@example.com. Emil Strand meets you at the gate.", "name", "Emil Strand");
  finds("Questions? m.ohare@example.ie or ask for O'Hare", "name", "O'Hare");
  keeps("Mail info@shop.example for Info Desk hours", "Info Desk");
});

test("addresses: labelled, units, postcodes (UK, IE, US, DE, ES, FR, NL); cities and countries and business streets stay", () => {
  finds("Home address: 22 Rowan Close, Leeds LS6 2AB, UK", "address", "22 Rowan Close");
  finds("Home address: 22 Rowan Close, Leeds LS6 2AB, UK", "postcode", "LS6 2AB");
  keeps("Home address: 22 Rowan Close, Leeds LS6 2AB, UK", "Leeds", "UK");
  finds("Lieferadresse: Lindenstraße 14, 50674 Köln", "address", "Lindenstraße 14");
  finds("Lieferadresse: Lindenstraße 14, 50674 Köln", "postcode", "50674");
  finds("Dirección: Calle de Alcalá 101, 3º izq, 28009 Madrid", "address", "Calle de Alcalá 101, 3º izq");
  finds("Ship to: Dana Kim\n1450 Maple Avenue, Apt 2C\nSpringfield, IL 62704-1234", "address", "1450 Maple Avenue, Apt 2C");
  finds("Ship to: Dana Kim\n1450 Maple Avenue, Apt 2C\nSpringfield, IL 62704-1234", "postcode", "62704-1234");
  finds("Pick up at Flat 3, 12 Elm Road", "address", "Flat 3, 12 Elm Road");
  finds("Eircode: Leave at A65 F4E2 please", "postcode", "A65 F4E2");
  finds("Adresse : 7 rue des Lilas, 69003 Lyon", "address", "7 rue des Lilas");
  finds("Adres: Prinsengracht 263, 1016 GV Amsterdam", "address", "Prinsengracht 263");
  keeps("Hotel Aurora, 9 Via Garibaldi, 00184 Roma, Italy", "9 Via Garibaldi", "00184", "Roma", "Italy");
  keeps("Your table at Café Sol, 14 Harbour Street, Whitby", "14 Harbour Street");
  keeps("The Daily Grind\n4 Market Square, York\n12/12/2026 Flat white 3.20", "4 Market Square", "Flat white");
  keeps("Gate 12, Terminal 5, row 12 seat 8, Block C", "Gate 12", "Terminal 5", "row 12");
});

test("links keep scheme, host and path; the query and fragment are personal", () => {
  const t = "Read https://news.example/a/b?email=x%40y.example&utm_source=mail#top now";
  finds(t, "query", "?email=x%40y.example&utm_source=mail#top");
  keeps(t, "https://news.example/a/b");
  keeps("See https://news.example/plain.", "https://news.example/plain");
});

test("Article 9: allergies, access needs, pregnancy, religion-linked meals, conditions and medication; a bounded lexicon", () => {
  finds("Note: severe tree nut allergy", "health", "severe tree nut allergy");
  finds("allergic to penicillin", "health", "allergic to penicillin");
  finds("Requests: wheelchair user, kosher meals", "health", "wheelchair user", "kosher meals");
  finds("She is 20 weeks pregnant", "health", "20 weeks pregnant");
  finds("Rx amoxicillin 500mg x21", "health", "Rx amoxicillin 500mg");
  finds("ramipril 5 mg daily", "health", "ramipril 5 mg");
  finds("Prescription: Lisinopril 10mg", "health", "Prescription: Lisinopril 10mg");
  finds("Petición: menú halal; embarazada", "health", "menú halal", "embarazada");
  finds("Bitte Rollstuhl bereitstellen; Diabetiker", "health", "Rollstuhl", "Diabetiker");
  finds("fauteuil roulant demandé", "health", "fauteuil roulant");
  finds("serve una sedia a rotelle", "health", "sedia a rotelle");
  keeps("Paracetamol 500mg x16 1.20; Ibuprofen 200mg 2.10; Praline 100g 3.00; vegetarian pizza", "Paracetamol 500mg", "Ibuprofen 200mg", "Praline 100g", "vegetarian");
});

test("long numbers no detector names are placeholders too; dates, amounts and short codes are not", () => {
  finds("Code 12345678901 on the box", "number", "12345678901");
  keeps("Store 2041 till 3 receipt 0042 at 13/12/2026 14:32 total 2310.00", "2041", "0042", "13/12/2026", "2310.00");
});

test("ids: a UUID is taken whole, with or without hyphens", () => {
  finds("Desk f47ac10b-58cc-4372-a567-0e02b2c3d479 at nine", "id", "f47ac10b-58cc-4372-a567-0e02b2c3d479");
  finds("id 12345678123412341234123456789012 ok", "id", "12345678123412341234123456789012");
});

test("spans are UTF-16 ranges of the input, in order, never overlapping", () => {
  const text = "Gast: Jörg Bäumer 🙂, Tel +49 30 1234567, E-Mail j.b@example.de";
  const spans = detect(text);
  let last = 0;
  for (const s of spans) {
    assert.equal(text.slice(s.start, s.end), s.value);
    assert.ok(s.start >= last, "in order, no overlap");
    last = s.end;
  }
  assert.deepEqual(spans.map((s) => s.kind), ["name", "phone", "email"]);
  assert.deepEqual(detect(""), []);
});

test("a label alone at the end of its line, its value alone on the next (OCR splits a label from the value under it)", () => {
  finds("BOOKING REF\nK8DPQ2\nCheck-in 12/02/2027", "ref", "K8DPQ2");
  finds("Booking reference:\n  K8DPQ2", "ref", "K8DPQ2");
  finds("Membership\n12345678", "ref", "12345678");
  finds("Passport\nP1234567", "id", "P1234567");
  finds("Date of birth\n14/03/1987", "dob", "14/03/1987");
  finds("PASSENGER\nVOSS/LENA MS\nFLIGHT BA0117", "name", "VOSS/LENA MS");
  finds("Passenger name\nLena Voss\nSeat 32A", "name", "Lena Voss");
  // Never the next line when it holds more than the value, when the label is inside a sentence, or a word before a number.
  keeps("Order\n2 x Peroni 16.50", "2 x Peroni 16.50");
  keeps("Please quote your booking reference\nK8DPQ2", "K8DPQ2");
  keeps("Order number\nTotal 12.40", "Total 12.40");
  keeps("Clubcard\nPoints 14", "Points 14");
  keeps("Ticket\nAdult", "Adult");
  keeps("Customer\nMERCHANT COPY", "MERCHANT COPY");
});

test("held-out formats: a rental stay, a ride, a delivery, letters in four languages, a boarding pass, a free-text note", () => {
  const cases = [
    ["Your stay at Lisbon Loft with Joana Ferreira is confirmed.", "Your stay at Lisbon Loft with ⟦NAME_1⟧ is confirmed."],
    ["Address: Rua da Rosa 120, 2º Esq, 1200-389 Lisboa, Portugal", "Address: ⟦ADDRESS_1⟧, 1200-389 Lisboa, Portugal"],
    ["Thanks for riding, Priya\nPickup: 221B Baker Street, London NW1 6XE", "Thanks for riding, ⟦NAME_1⟧\nPickup: ⟦ADDRESS_1⟧, London ⟦POSTCODE_1⟧"],
    ["Your driver was Kwame. Total 12.40", "Your driver was ⟦NAME_1⟧. Total 12.40"],
    ["Deliver to: Ms K. Brown, 3 Holly Close, Bath BA2 4QS", "Deliver to: Ms ⟦NAME_1⟧, ⟦ADDRESS_1⟧, Bath ⟦POSTCODE_1⟧"],
    ["Order no. 204-5551234-7766021", "Order no. ⟦REF_1⟧"],
    ["Rechnung an: Herr Thomas Müller, Gartenstraße 5, 80331 München", "Rechnung an: Herr ⟦NAME_1⟧, ⟦ADDRESS_1⟧, ⟦POSTCODE_1⟧ München"],
    ["Madame Claire Dubois, 8 avenue Victor Hugo, 75116 Paris", "Madame ⟦NAME_1⟧, ⟦ADDRESS_1⟧, ⟦POSTCODE_1⟧ Paris"],
    ["Gentile Sig. Marco Bianchi,", "Gentile Sig. ⟦NAME_1⟧,"],
    ["Estimada Sra. Lucía Gómez:", "Estimada Sra. ⟦NAME_1⟧:"],
    ["M1SMITH/JOHN MR       EABC123 LHRJFKBA 0117 012Y032A0001 100", "M1⟦NAME_1⟧       E⟦REF_1⟧ LHRJFKBA 0117 012Y032A0001 100"],
    ["Bill To:\nJane Doe\n12 Oak Street, Springfield, IL 62704", "Bill To:\n⟦NAME_1⟧\n⟦ADDRESS_1⟧, Springfield, IL ⟦POSTCODE_1⟧"],
    ["Kind regards,\nSarah Lindqvist | Account Manager", "Kind regards,\n⟦NAME_1⟧ | Account Manager"],
    ["I'm diabetic and use a wheelchair. My passport number is 925076473 and my DOB is 4th July 1985.",
      "I'm ⟦HEALTH_1⟧ and use a ⟦HEALTH_2⟧. My passport number is ⟦ID_1⟧ and my DOB is ⟦DOB_1⟧."],
  ];
  for (const [text, want] of cases) assert.equal(tokenise(text).text, want, text);
});

// ---------------------------------------------------------------- tokenise and restore

const SAMPLE = `Dear Lena Voss,
Booking reference: K8DPQ2 (Lena Voss)
Mobile: +44 7700 900123
Card 4111 1111 1111 1111
Your booking K8DPQ2 is confirmed.`;

test("tokenise: typed placeholders, the same value the same placeholder, cards masked, deterministic", () => {
  const t = tokenise(SAMPLE);
  assert.equal(t.text, `Dear ⟦NAME_1⟧,
Booking reference: ⟦REF_1⟧ (⟦NAME_1⟧)
Mobile: ⟦PHONE_1⟧
Card •••• 1111
Your booking ⟦REF_1⟧ is confirmed.`);
  assert.equal(t.map.size, 3, "the card is not in the map: it can't come back");
  assert.equal(t.map.get("⟦REF_1⟧"), "K8DPQ2");
  const again = tokenise(SAMPLE);
  assert.equal(again.text, t.text);
  assert.equal(again.map.get("⟦NAME_1⟧"), t.map.get("⟦NAME_1⟧"));
  assert.equal(tokenise("").text, "");
  assert.equal(tokenise("Nothing personal here: 2 eggs, 1.65").text, "Nothing personal here: 2 eggs, 1.65");
});

test("placeholders: tokenise's text and map, with each span's label (its placeholder, or a card's mask)", () => {
  const p = placeholders(SAMPLE);
  const t = tokenise(SAMPLE);
  assert.equal(p.text, t.text);
  assert.deepEqual([...p.spans.map((s) => s.label)], ["⟦NAME_1⟧", "⟦REF_1⟧", "⟦NAME_1⟧", "⟦PHONE_1⟧", "•••• 1111", "⟦REF_1⟧"]);
  for (const s of p.spans) assert.equal(SAMPLE.slice(s.start, s.end), s.value);
  assert.deepEqual(placeholders("").spans, []);
});

test("tokenise: a placeholder already in the input is neutralised, so it can't be forged", () => {
  const t = tokenise("Guest: Lena Voss\nRef ⟦NAME_1⟧ and ⟦NAME_2⟧");
  assert.equal(t.text, "Guest: ⟦NAME_1⟧\nRef [NAME_1] and [NAME_2]");
  assert.deepEqual(restore({ q: "[NAME_2] ⟦NAME_1⟧" }, t.map), { q: "[NAME_2] Lena Voss" });
});

test("restore: deep, originals back, invented placeholders removed, keys and other values unchanged", () => {
  const { map } = tokenise(SAMPLE);
  const reply = { bookings: [{ reference: "⟦REF_1⟧", title: "Hotel ⟦NAME_9⟧ Aurora", n: 2, ok: true, none: null, quote: "Booking reference: ⟦ REF_1 ⟧" }], "⟦REF_1⟧": "key" };
  const out = restore(reply, map);
  assert.deepEqual(out, { bookings: [{ reference: "K8DPQ2", title: "Hotel Aurora", n: 2, ok: true, none: null, quote: "Booking reference: K8DPQ2" }], "⟦REF_1⟧": "key" });
  assert.equal(reply.bookings[0].reference, "⟦REF_1⟧", "the reply itself is not modified");
  assert.equal(restore("stray ⟦ brace ⟧", map), "stray brace");
  assert.equal(restore("•••• 1111", map), "•••• 1111");
});

test("restoreJson: a JSON reply restored with its strings escaped; a fenced reply too; null stays null", () => {
  // An OCR line break inside a name: the value holds a newline, which must be escaped inside a JSON string.
  const { map } = tokenise("Customer Mar\ngarita Lopez\nBooking reference: K8DPQ2");
  assert.equal(map.get("⟦NAME_1⟧"), "Mar\ngarita Lopez");
  assert.deepEqual(JSON.parse(restoreJson('{"t":"⟦NAME_1⟧","r":"⟦REF_1⟧","x":"⟦ID_4⟧"}', map)), { t: "Mar\ngarita Lopez", r: "K8DPQ2", x: "" });
  const fenced = restoreJson('```json\n{"t":"⟦NAME_1⟧"}\n```', map);
  assert.equal(fenced, '```json\n{"t":"Mar\\ngarita Lopez"}\n```');
  assert.equal(restoreJson(null, map), null);
});

test("the map can't be printed, logged or serialised", () => {
  const { map } = tokenise(SAMPLE);
  for (const shown of [JSON.stringify({ map }), String(map), inspect(map), `${map}`]) {
    assert.ok(!/K8DPQ2|Lena|7700/.test(shown), shown);
  }
  assert.deepEqual(Object.keys(map), []);
  assert.ok(map instanceof PiiMap);
});

test("blank: the same spans as an ellipsis, for text no reply restores", () => {
  assert.equal(blank("Dinner with Ana Ruiz, call +44 7700 900123"), "Dinner with …, call …");
  assert.equal(blank("Prado Museum 10:00"), "Prado Museum 10:00");
});

// ---------------------------------------------------------------- the ReDoS bound

test("ReDoS: a megabyte of hostile input takes under 500 ms of CPU in every detector", () => {
  const MB = 1 << 20;
  const rep = (s) => s.repeat(Math.ceil(MB / s.length)).slice(0, MB);
  const inputs = {
    letters: rep("a"), capitals: rep("A"), words: rep("Aa "), digits: rep("1"), spacedDigits: rep("1 "), dottedDigits: rep("1."),
    plus: rep("+1 ("), ats: rep("a@"), dots: rep("a.a"), labels: rep("Guest: "), labelled: rep("Guest: Aaaa "), greetings: rep("\nDear Aa"),
    withs: rep("with Aa Aa "), streets: rep("12 Aa Aa Street "), calles: rep("Calle Aa Aa Aa "), braces: rep("⟦"), link: `http://a${rep("a")}`,
    query: `https://a.b/?${rep("a")}`, plates: rep("AB12 "), ni: rep("QQ 12 34 56 "), ips: rep("1.1.1.1."), hex: rep("1:"),
    refs: rep("Booking reference: "), health: rep("severe peanut "), honorifics: rep("Dr. "), units: rep("Flat 1, "), postcodes: rep("EH3 9QW "),
    obfuscated: rep("a [at] b [dot] "), phones: rep("Tel 07700 "), cards: rep("4539 "), closings: rep("Best regards,\n"), compounds: rep("Aaaweg 1 "),
    mixed: rep("Passenger: SMITH/JOHN MR Booking ref: AB12CD Tel +44 7700 900123 "),
    // Thousands of different names: each found name is looked for again everywhere.
    manyNames: Array.from({ length: 60_000 }, (_, i) => `Guest: Ab${i.toString(36)} Cd${(i * 7).toString(36)}\n`).join("").slice(0, MB),
  };
  detect("warm up: Guest: Ann Lee, 12 High Street, +44 7700 900123, a@b.co, Rx ramipril 5mg");
  const cpu = () => { const u = process.cpuUsage(); return (u.user + u.system) / 1000; };
  const slow = [];
  for (const [name, text] of Object.entries(inputs)) {
    // CPU time (a busy machine's waits aren't work), the best of two runs per stage (nor is a garbage collection).
    const best = {};
    for (let k = 0; k < 2; k++) {
      const timings = {};
      detect(text, {}, timings, cpu);
      for (const [stage, ms] of Object.entries(timings)) best[stage] = Math.min(best[stage] ?? Infinity, ms);
    }
    for (const [stage, ms] of Object.entries(best)) if (ms >= 500) slow.push(`${name}/${stage} ${Math.round(ms)} ms`);
  }
  assert.deepEqual(slow, []);
});
