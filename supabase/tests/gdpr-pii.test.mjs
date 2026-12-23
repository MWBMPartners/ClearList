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

test("a known name that is also a common word is placeholdered only in a person context", () => {
  const ctx = { knownNames: ["Rose Marchetti", "Bill Okonkwo", "Mark Ellery", "Ottilie Brandt"] };
  // Kept: an ordinary word, a brand, a bill.
  assert.deepEqual(found("Rose wine for the table", "name", ctx), []);
  assert.deepEqual(found("Bill total is 42.10", "name", ctx), []);
  assert.deepEqual(found("Mark the date in the diary", "name", ctx), []);
  // Found: after a verb or preposition, before a surname, after a label or a greeting, alone on a line.
  assert.deepEqual(found("Remind Rose about the gate", "name", ctx), ["Rose"]);
  assert.deepEqual(found("Dinner with Mark Ellery on Friday", "name", ctx), ["Mark Ellery"]);
  assert.deepEqual(found("Dinner with Bill", "name", ctx), ["Bill"]);
  assert.deepEqual(found("Guest: Rose", "name", ctx), ["Rose"]);
  assert.deepEqual(found("Hi Bill,\nsee you soon", "name", ctx), ["Bill"]);
  assert.deepEqual(found("Notes\nRose\nrose wine", "name", ctx), ["Rose"]);
  // Any other known name is found everywhere, as before.
  assert.deepEqual(found("A gift for the shed, Ottilie said so", "name", ctx), ["Ottilie"]);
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
    // R-03: the Portuguese postcode on a personal address line is a placeholder too (it was left in clear).
    ["Address: Rua da Rosa 120, 2º Esq, 1200-389 Lisboa, Portugal", "Address: ⟦ADDRESS_1⟧, ⟦POSTCODE_1⟧ Lisboa, Portugal"],
    ["Thanks for riding, Priya\nPickup: 221B Baker Street, London NW1 6XE", "Thanks for riding, ⟦NAME_1⟧\nPickup: ⟦ADDRESS_1⟧, London ⟦POSTCODE_1⟧"],
    ["Your driver was Kwame. Total 12.40", "Your driver was ⟦NAME_1⟧. Total 12.40"],
    ["Deliver to: Ms K. Brown, 3 Holly Close, Bath BA2 4QS", "Deliver to: Ms ⟦NAME_1⟧, ⟦ADDRESS_1⟧, Bath ⟦POSTCODE_1⟧"],
    // A merchant's long order number is kept for the model (REDTEAM_1, over-redaction); a booking code is a reference.
    ["Order no. 204-5551234-7766021", "Order no. 204-5551234-7766021"],
    ["Order no. K7Q2ZP", "Order no. ⟦REF_1⟧"],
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

// ---------------------------------------------------------------- red team round 1 (docs/gdpr/REDTEAM_1.md)
// Each rule below has its own invented example, never a hold-out document's (gdpr/holdout-documents.mjs).

test("R-02 over-redaction: prices, event titles, business names, merchant numbers, venues, airports and pets stay", () => {
  keeps("Amount charged: £42.10 via Stripe (receipt to you)", "42.10", "via Stripe");
  keeps("Transfer €310.00 via Wise by Friday", "310.00", "via Wise");
  keeps("HIGH MEADOW GREEN FAIR 2028 - day ticket", "HIGH MEADOW GREEN FAIR 2028");
  finds("Indirizzo: Via Nizza 34, 10125 Torino", "address", "Via Nizza 34");
  keeps("Booked with Sunset Coast Tours for Monday", "Sunset Coast Tours");
  keeps("Settled with Google Pay at the desk", "Google Pay");
  keeps("Shuttle transfer to Bristol Airport Terminal at 06:10", "Bristol Airport Terminal");
  keeps("Your driver was Skoda Octavia, grey", "Skoda Octavia");
  keeps("Pay by bank transfer to Riverside Vets Ltd, ref INV-55120\nRiverside Veterinary Hospital", "Riverside Veterinary Hospital", "INV-55120");
  keeps("From: Hermes Parcel <alerts@hermes.example>", "Hermes Parcel");
  keeps("Order # 112-9934721-0045512\nItem number: 285117390042", "112-9934721-0045512", "285117390042");
  keeps("Your parcel from Zalando (ref 7741 2290 18) arrives today", "7741 2290 18");
  finds("Order K7Q2ZP is confirmed", "ref", "K7Q2ZP");
  finds("Booking reference 4418827731", "ref", "4418827731");
  keeps("Drop-off 07:10  Bristol Airport, Lulsgate, BS48 3DY", "BS48 3DY");
  keeps("museum at 4 Abbey Road 11:00\nmeeting point 7 Market Street, Ludlow\nDinner at 18 Harbour Road at 7",
    "4 Abbey Road", "7 Market Street", "18 Harbour Road");
  keeps("The apartment is at Rua do Norte 31, check-in from 16:00", "Rua do Norte 31");
  finds("My flat is at 22 Rowan Close, ring twice", "address", "22 Rowan Close");
  keeps("Consultation - Dr Ferrand, 9 rue Mercière, 69002 Lyon", "9 rue Mercière");
  keeps("GRAND HOTEL, BRIGHTON   97 Kings Road, Brighton BN1 2FW\nFolio 5521", "97 Kings Road", "BN1 2FW");
  keeps("Patient: Biscuit (dog, 3y, spayed)", "Biscuit");
  finds("Patient: Lowri Bevan (adult)", "name", "Lowri Bevan");
});

test("R-02 names: more labels, markup, lists, possessives, particles, surname first, days and months, lower case, CJK", () => {
  finds("Tenant: Ilse Brandvold", "name", "Ilse Brandvold");
  finds("Parent/guardian: Rhodri Pugh", "name", "Rhodri Pugh");
  finds("Guests: Ilse Brandvold and Tomasz Lis", "name", "Ilse Brandvold", "Tomasz Lis");
  finds("<tr><td>Passenger:</td><td>Ilse Brandvold</td></tr>", "name", "Ilse Brandvold");
  finds("Name on card\nIlse Brandvold\nExpires 09/29", "name", "Ilse Brandvold");
  finds("Name on account:\nIlse\nBrandvold\nSort code 20-00-00", "name", "Ilse\nBrandvold");
  finds("Seen by Hamish Corrie BVSc today", "name", "Hamish Corrie BVSc");
  finds("Received from Ilse Brandvold the sum of £300.00", "name", "Ilse Brandvold");
  finds("Hello! I'm Hamish Corrie, your guide for the day.", "name", "Hamish Corrie");
  finds("My name is Ilse Brandvold and I booked a table", "name", "Ilse Brandvold");
  keeps("I'm Spanish, so the menu was easy", "Spanish");
  finds("Hello Ilse!\nTell Ilse Brandvold's sister the room is ready", "name", "Ilse Brandvold's");
  finds("Guest 2: Monday Eze", "name", "Monday Eze");
  finds("Passenger: June Okafor", "name", "June Okafor");
  keeps("Guest: Friday 12 March, late arrival", "Friday");
  finds("Guest: Rhys ab Owain", "name", "Rhys ab Owain");
  finds("Guest: Salma al-Haddad", "name", "Salma al-Haddad");
  finds("Passenger: Lindqvist, Sara", "name", "Lindqvist, Sara");
  finds("first name: ilse\nguest name: brandvold ilse", "name", "ilse", "brandvold ilse");
  keeps("name: n/a\ncustomer: walk in", "n/a", "walk in");
  finds("お客様: 佐藤 花子 様", "name", "佐藤 花子 様");
  finds("氏名: 鈴木 一郎", "name", "鈴木 一郎");
  finds("thanks Wilhelmina for the flowers", "name", "Wilhelmina");
  finds("presents for Wilhelmina's birthday", "name", "Wilhelmina");
  keeps("cake for Mum's birthday", "Mum");
  finds("Name | Phone | Paid\nIlse Brandvold | 07700 900461 | 20.00", "name", "Ilse Brandvold");
  finds("From: GB33BUKB20201555555555   Ilse Brandvold", "name", "Ilse Brandvold");
  finds("To: Tomasz Lis\nIBAN: GB33BUKB20201555555555", "name", "Tomasz Lis");
  finds("Statement 3 May\nIlse Brandvold\n4 Rowan Close, Leeds LS6 2AB", "name", "Ilse Brandvold");
});

test("R-02 addresses: Welsh and Irish street types, a Japanese address and postcode, an address's last line", () => {
  finds("Delivered to: 8 Heol y Felin, Pontypridd", "address", "8 Heol y Felin");
  finds("Collect from 3 Stryd Fawr at noon", "address", "3 Stryd Fawr");
  finds("Fflat 1, 14 Lôn Las, Bangor", "address", "Fflat 1, 14 Lôn Las");
  finds("Seoladh: 12 Sráid an Droichid, Gaillimh", "address", "12 Sráid an Droichid");
  finds("ご住所: 〒100-0005 東京都千代田区丸の内1-9-1 グラン1201", "address");
  finds("お届け先\n〒100-0005 東京都千代田区丸の内1-9-1 グラン1201", "postcode", "〒100-0005");
  finds("Ship to\nAna Ruiz\n7 rue des Lilas\n69003 Lyon, France", "postcode", "69003");
});

test("R-02 new shapes: crypto wallets (bech32 checksum), MAC addresses, handles, personal sites, entry codes", () => {
  finds("Send it to bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq today", "bank", "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq");
  finds("BTC wallet: bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdx", "bank", "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdx");
  keeps("Code bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdx printed", "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdx");
  finds("Refund to 0x52908400098527886E0F7030069857D2E4169EE7", "bank", "0x52908400098527886E0F7030069857D2E4169EE7");
  finds("router mac 3C-22-FB-7A-91-0E", "id", "3C-22-FB-7A-91-0E");
  finds("device id 3C22FB7A910E", "id", "3C22FB7A910E");
  finds("Instagram: @ilse.travels and find me on tiktok ilse_b88", "name", "@ilse.travels", "ilse_b88");
  keeps("@media screen { td { padding: 0 } }", "@media");
  assert.deepEqual(found("Contact: ilse.b [at] example [dot] org", "id"), []);
  finds("Portfolio: https://ilse-makes.example.net/work?ref=x\nsite: ilse-makes.example.net", "id", "https://ilse-makes.example.net/work", "ilse-makes.example.net");
  keeps("site: tbc, see the venue page", "tbc");
  // R-03: an entry code is a secret (never restored), no longer an id.
  finds("Key safe code: 5512. The gate code is 0923#", "secret", "5512", "0923#");
  finds("entry pin 4471 then lift to 3", "secret", "4471");
  keeps("Postcode 4471 and promo code 2244", "4471", "2244");
});

test("R-02 ids: PPSN, BSN (eleven-test), INSEE (key), UK driving licence, student, patient, account, pass and DL numbers", () => {
  finds("PPS No. 7654321G", "id", "7654321G");
  finds("Number on file 1234567FA", "id", "1234567FA");
  keeps("SKU 1234567FB", "1234567FB");
  finds("BSN 271828183", "id", "271828183");
  finds("sofinummer 2718 28 183", "id", "2718 28 183");
  keeps("Order 3141 59 267", "3141 59 267");
  finds("Sécurité sociale 1 85 05 78 006 084 91", "id", "1 85 05 78 006 084 91");
  finds("lic MORGA753116SM9IJ", "id", "MORGA753116SM9IJ");
  finds("Student number: s-2023-11842\nMatriculation no. EDN-4410982", "id", "s-2023-11842", "EDN-4410982");
  finds("Patient ID: K8812043\nHospital no. RM-5532091", "id", "K8812043", "RM-5532091");
  finds("Account no: GB-77120934", "bank", "GB-77120934");
  finds("Pass no PX5521093\nDL no MORGA753116SM9IJ", "id", "PX5521093", "MORGA753116SM9IJ");
  finds("Passport checked at the desk: PX5521093 (NZL)", "id", "PX5521093");
});

test("R-02 obfuscation: invisible characters and fullwidth forms are folded first; spans stay on the original text", () => {
  const zw = "Tel: 07700​900461 please";
  const [phone] = detect(zw);
  assert.equal(phone.kind, "phone");
  assert.equal(phone.value, "07700​900461");
  assert.equal(zw.slice(phone.start, phone.end), phone.value);
  const wide = "電話 ０９０－４４１２－７７０１";
  finds(wide, "phone", "０９０－４４１２－７７０１");
  finds("Mail: ilse​.brand​vold@example.org", "email", "ilse​.brand​vold@example.org");
  finds("write to ilse dot brandvold at example dot org", "email", "ilse dot brandvold at example dot org");
  // A fullwidth value round trips exactly: the original comes back, not its folded form.
  const t = tokenise(`Tel ${"０７７００ ９００４６１"} or ${zw}`);
  assert.ok(!/[０-９]/.test(t.text), t.text);
  assert.equal(restore(t.text, t.map), `Tel ${"０７７００ ９００４６１"} or ${zw}`);
  keeps("Piso 4º B, Nº 12", "4º");
});

test("R-02 wrapped values and repeats: an e-mail split at its @, a check letter under its number, a reference printed twice", () => {
  finds("Email: ilse.b\n@example.org", "email", "ilse.b\n@example.org");
  finds("receipt to ilse.b@\nexample.org", "email", "ilse.b@\nexample.org");
  finds("PPS 7654321\nG", "id", "7654321\nG");
  const html = "<td>Reference:</td><td><b>QX7T2M</b></td>\n<a href=\"https://hotel.example/manage/QX7T2M\">manage</a>";
  assert.equal(found(html, "ref").length, 2, JSON.stringify(detect(html)));
  keeps("Invoice INV-55120 dated 3 May\nPlease quote ref INV-55120", "INV-55120");
});

test("R-02 Article 9: named medicines, more conditions, devices and needs, a body part's state; over-the-counter stays", () => {
  finds("She takes apixaban daily", "health", "apixaban");
  finds("He has been on metformin since May", "health", "metformin");
  finds("Note: sickle cell disease, avoid cold rooms", "health", "sickle cell disease");
  finds("Please use latex-free gloves", "health", "latex-free");
  finds("bring his inhaler to the match", "health", "inhaler");
  finds("Crohn's flare last week, aisle seat", "health", "Crohn's");
  finds("his knee is sore after the run", "health", "his knee is sore");
  finds("I have a bad hip, so ground floor please", "health", "a bad hip");
  keeps("Paracetamol 16s 1.50\nOmeprazole 14s 4.20", "Paracetamol", "Omeprazole");
  keeps("my back garden is big and the back door is open", "back garden", "back door");
  keeps("Meal prep for the week: rice, beans", "prep");
});

// ---------------------------------------------------------------- red team round 2 (docs/gdpr/REDTEAM_2.md)
// Round R-03: every rule below has its own invented example, never a second hold-out document's (gdpr/holdout2-*.mjs).

test("R-03 names: Turkish, Greek, Arabic and Portuguese labels, finance and insurance roles, a seller, an organiser", () => {
  finds("Müşteri: Kerem Aydınlı\nTutar 120,00 TL", "name", "Kerem Aydınlı");
  finds("Veli: Gülten Oralkan   Sınıf: Lale", "name", "Gülten Oralkan");
  finds("Öğrenci: Ece Tunalı (4 yaş)", "name", "Ece Tunalı");
  finds("Teslimat: Burak Sezgin, Çınar Sokak No: 4", "name", "Burak Sezgin");
  finds("Πελάτης: Σπύρος Καλλιγάς\nΤηλ. 210 555 0199", "name", "Σπύρος Καλλιγάς");
  finds("ΕΠΙΒΑΤΗΣ: ΑΡΙΣΤΕΙΔΗΣ ΒΟΥΡΤΣΑΣ", "name", "ΑΡΙΣΤΕΙΔΗΣ ΒΟΥΡΤΣΑΣ");
  finds("الضيف: Inês Carvalhal", "name", "Inês Carvalhal");
  finds("اسم النزيل: سليم حداد\nالغرفة 210", "name", "سليم حداد");
  finds("Hóspede: Rui Vasconcelos Amaral", "name", "Rui Vasconcelos Amaral");
  finds("Versicherungsnehmer: Jonas Pfleiderer, geb. 02.03.1971", "name", "Jonas Pfleiderer");
  finds("Versicherte: Hanna Rümelin", "name", "Hanna Rümelin");
  finds("Borrower: Moira Tennant   Card LB-2210-5531", "name", "Moira Tennant");
  finds("Applicant: Dev Malhotra", "name", "Dev Malhotra");
  finds("Policyholder: Agnes Kowalczyk", "name", "Agnes Kowalczyk");
  finds("Seller is Bruno Esteves, call after six", "name", "Bruno Esteves");
  finds("Organiser: Hamish Ure <h.ure@club.example.org>", "name", "Hamish Ure");
  // A name in brackets after a name is the same person in another script or spelling.
  finds("Πελάτης: Σπύρος Καλλιγάς (Spyros Kalligas)", "name", "Spyros Kalligas");
  // "name-day" is a word, not a label and its value.
  keeps("Her name-day party, Sunday at 14:00", "day party");
  keeps("Guest: Nell Garvie (Adult)", "Adult");
});

test("R-03 names: greetings in four more languages and after a sentence, a middle initial, a sole trader, a label after a name", () => {
  finds("City Pharmacy #22: Hi Leona Marsh, your order is ready.", "name", "Leona Marsh");
  finds("Merhaba Ayşe Korkmaz,\nSiparişiniz yolda.", "name", "Ayşe Korkmaz");
  finds("Sayın Ufuk Tanrıverdi,", "name", "Ufuk Tanrıverdi");
  finds("Αγαπητή Ελένη Ζαχαρίου,", "name", "Ελένη Ζαχαρίου");
  finds("Olá Mafalda Queirós,", "name", "Mafalda Queirós");
  finds("Prezada Sílvia Antunes,", "name", "Sílvia Antunes");
  // A middle initial between a known part (or an e-mail's) and the surname.
  assert.deepEqual(found("Note for Kavya S. Raghunathan", "name", { knownNames: ["Kavya Raghunathan"] }), ["Kavya S. Raghunathan"]);
  finds("Reply to kavya.r@mail.example.net (Kavya S. Raghunathan)", "name", "Kavya S. Raghunathan");
  // A sole trader's own invoice line.
  finds("From: Ines Varga, piano lessons (sole trader)\nTo: Lake School", "name", "Ines Varga");
  keeps("From: London Gatwick, North Terminal", "London Gatwick");
  // An id's label after a name ends the name; both are found.
  finds("Employee: Ines Valdés SIN 317 942 100", "name", "Ines Valdés");
  finds("Employee: Ines Valdés SIN 317 942 100", "id", "317 942 100");
  // Words after a surname that run into a business word are the business's name: the surname alone is the person's.
  assert.deepEqual(found("Hywel Garden Services\nceri.hywel@mail.example.org", "name"), ["Hywel"]);
});

test("R-03 chat speakers and calendar attendees", () => {
  finds("[03/02/2027, 09:12:44] Tomasz Wierzbicki: see you at the gate\n[03/02/2027, 09:13:02] Lou: ok!", "name", "Tomasz Wierzbicki", "Lou");
  finds("03/02/2027, 09:12 - Ines: running late", "name", "Ines");
  finds("Ivo Sander: are you coming tonight\nMarta Quell: yes after work\nIvo Sander: bring the keys please\nMarta Quell: will do my best",
    "name", "Ivo Sander", "Marta Quell");
  // A form's labels, each on two lines, are not two people talking.
  keeps("Depart: Mon 4 Jan 07:10 Bristol\nArrive: Mon 4 Jan 09:30 Faro\nDepart: Fri 8 Jan 10:00 Faro\nArrive: Fri 8 Jan 12:20 Bristol", "Depart", "Arrive");
  const ics = "BEGIN:VEVENT\nATTENDEE;ROLE=REQ-PARTICIPANT;CN=Petra Lindgren;RSVP=TRUE:mailto:p@example.org\nORGANIZER;CN=\"Okoye, Chidi\":mailto:c@example.org\nLOCATION:Café Sol\\, Rua Augusta 40\\, Lisboa\nEND:VEVENT";
  finds(ics, "name", "Petra Lindgren", "Okoye, Chidi");
  keeps(ics, "Rua Augusta 40");
});

test("R-03 ids: SIN, TFN, Medicare, Steuer-ID, AHV and personnummer by check digit; work, student and library numbers; MRZ, VIN, IMEI; brackets", () => {
  finds("number 317 942 100 on file", "id", "317 942 100");
  finds("TFN (571 933 006) on file", "id", "571 933 006");
  finds("Medicare 3152 88047 1", "id", "3152 88047 1");
  finds("Medicare number 3152 88047 1 is on the form", "id", "3152 88047 1");
  finds("Steuer-ID 57 306 192 484", "id", "57 306 192 484");
  finds("Ihre steuerliche Identifikationsnummer: 57 306 192 484", "id", "57 306 192 484");
  finds("AHV-Nr. 756.3182.4059.79", "id", "756.3182.4059.79");
  finds("född 791122-4587", "id", "791122-4587");
  finds("Employee no. EMP-55120 starts Monday", "id", "EMP-55120");
  finds("Staff ID: ST-88213", "id", "ST-88213");
  finds("Sicil no: KRT-10442. Teslim yarın.", "id", "KRT-10442");
  finds("Matrikelnummer 04417286. Semester fee", "id", "04417286");
  finds("Library card PL-5512-0091", "id", "PL-5512-0091");
  finds("Rx# 4471902 ready", "id", "4471902");
  finds("your NIF (123456789) please", "id", "123456789");
  finds("and your date of birth (3 March 1979) confirmed", "dob", "3 March 1979");
  // The ICAO specimen passport: names in the first line, the document's numbers in the second.
  const mrz = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\nL898902C36UTO7408122F1204159ZE184226B<<<<<10";
  finds(mrz, "name", "ERIKSSON<<ANNA<MARIA");
  finds(mrz, "id", "L898902C36UTO7408122F1204159ZE184226B<<<<<10");
  finds("chassis WF0KXXGCXK0P31872 serviced", "id", "WF0KXXGCXK0P31872");
  // An IMEI is Luhn-valid: after its label it is an id, not a card.
  finds("Phone handed over, IMEI 358471092543165.", "id", "358471092543165");
  finds("Face ID enrolled (bio_tpl_7f3a9c21d0)", "id", "bio_tpl_7f3a9c21d0");
  keeps("use snake_case_names here", "snake_case_names");
  keeps("Card ending 6308, Card 1 of 3", "ending 6308", "1 of 3");
  keeps("Habitación doble sin IVA 123,45", "IVA 123,45");
});

test("R-03 business values stay: a receipt's and an order's number, a company's tax number, a clinic's letterhead, a shop's pick-up street, a rate", () => {
  keeps("Receipt 20270101-0042\nTotal 12.00", "20270101-0042");
  keeps("Kvitto 5512-0091 2027-01-02 10:11", "5512-0091");
  keeps("Sipariş No: 1234-5678-9012\nToplam 99,00 TL", "1234-5678-9012");
  keeps("Lavandaria Sol, Lda   NIF 501 234 567", "501 234 567");
  finds("NIF cliente: 234 567 899", "id", "234 567 899");
  keeps("INVOICE 2027/118\nTipografia Ribeiro & Filhos, Lda   NIF 507 111 222\nRua das Flores 9, 4050 Porto\nCliente: Rui Matos", "Rua das Flores 9");
  keeps("Booking confirmed - Harbour Physio Clinic\n33 Quay Street, Suite 2, Oban", "33 Quay Street");
  keeps("Your order is ready. Pick up by Jan 9 at 12 Market Street.", "12 Market Street");
  finds("Pick up Lara at 12 Elm Road", "address", "12 Elm Road");
  keeps("Total c/ IVA 21% EUR 54,00", "c/ IVA 21%");
  keeps("LOCATION:Trattoria Lucca\\, Kungsgatan 12\\, Stockholm", "Kungsgatan 12");
  // A city an e-mail spells is a name only in a person context.
  keeps("Title: Lisbon long weekend\nBook flights, ask r.lisbon@mail.example.org", "Lisbon long weekend");
  finds("Remind Lisbon to send it, r.lisbon@mail.example.org", "name", "Lisbon");
});

test("R-03 addresses and postcodes: Canada, Portugal, Greece, Turkey, a bare code beside a home street; Odos, Rathad, Sokak; OCR gaps", () => {
  finds("Address: 88 Larch Crescent, Unit 5, Ottawa K1A 0B1", "postcode", "K1A 0B1");
  finds("Morada: Rua do Salitre 14, 1250-198 Lisboa", "postcode", "1250-198");
  finds("Διεύθυνση: Σόλωνος 12, 106 71 Αθήνα", "postcode", "106 71");
  finds("Διεύθυνση: Σόλωνος 12, 106 71 Αθήνα", "address", "Σόλωνος 12");
  keeps("Διεύθυνση: Σόλωνος 12, 106 71 Αθήνα", "Αθήνα");
  finds("Teslimat adresi: Lale Sokak No: 9 Daire 3, Beşiktaş / İstanbul 34353", "address", "Lale Sokak No: 9 Daire 3");
  finds("Teslimat adresi: Lale Sokak No: 9 Daire 3, Beşiktaş / İstanbul 34353", "postcode", "34353");
  finds("Stay at Odos Athinas 22, 2nd floor", "address", "Odos Athinas 22, 2nd floor");
  finds("Patient: Mairi Lamont\n14 Rathad na Mara, Tarbert", "address", "14 Rathad na Mara");
  finds("Finanzamt Köln\nHerr Lars Ebbing\nAachener Straße 220, 50931 Köln", "address", "Aachener Straße 220");
  // An OCR column's gaps don't split a street ("12  Thistle   Mews"): the span keeps the original spacing.
  finds("ACCOUNT\n12  Thistle   Mews  Flat 3   LEEDS", "address", "12  Thistle   Mews  Flat 3");
  // Never a year, a date's day or a number off a home's line.
  keeps("To: Ana Lee, 4 Elm Row, Leeds LS1 4AB\nDate: 18 December 2026 Due: 20 December 2026", "18 December 2026", "20 December 2026");
  keeps("Order 55120 shipped from Leeds", "55120");
  keeps("The flat is at Rua das Flores 88, 3.o Esq, 4050-262 Porto.", "4050-262");
});

test("R-03 secrets: Wi-Fi passwords, passcodes and PINs are SECRET placeholders, never restored; words after the label stay", () => {
  finds("The Wi-Fi is Seagull!Harbour77 if you need it", "secret", "Seagull!Harbour77");
  finds("- WLAN Birke-Linde-4471", "secret", "Birke-Linde-4471");
  finds("WLAN-Passwort: 84729163", "secret", "84729163");
  finds("password: tR33house", "secret", "tR33house");
  finds("Dial in, PIN 5521 0094#", "secret", "5521 0094#");
  finds("the lockbox code 2280", "secret", "2280");
  keeps("Free Wi-Fi throughout. Wifi password is on the fridge. Wi-Fi: available", "Wi-Fi throughout", "on the fridge", "available");
  const t = tokenise("Door code 4417, Wi-Fi Kestrel-Moss-55");
  assert.equal(t.text, "Door code ⟦SECRET_1⟧, Wi-Fi ⟦SECRET_2⟧");
  assert.equal(t.map.size, 0, "a secret is never in the map");
  assert.equal(restore("Code ⟦SECRET_1⟧ at the door", t.map), "Code at the door");
});

test("R-03 Article 9: ADHD medicines, a dosed prescription cue in six more languages; a recipe stays", () => {
  finds("Recept: Ritalin 10 mg, 30 st", "health", "Recept: Ritalin 10 mg");
  finds("Resept: Elvanse 30 mg", "health", "Resept: Elvanse 30 mg");
  finds("Reçete: metilfenidat 18 mg", "health", "Reçete: metilfenidat 18 mg");
  finds("started methylphenidate last week", "health", "methylphenidate");
  finds("collect the Medikinet on Friday", "health", "Medikinet");
  keeps("Recept: pannenkoeken met appel", "pannenkoeken");
});

test("R-03 known names: a member's Greek or Cyrillic name in Latin letters, an address as an initial and a surname, a place only as a person", () => {
  assert.deepEqual(found("Dinner with Spyros Kalligas tonight", "name", { knownNames: ["Σπύρος Καλλιγάς"] }), ["Spyros Kalligas"]);
  assert.deepEqual(found("Olga Brusilova arrives at 10", "name", { knownNames: ["Ольга Брусилова"] }), ["Olga Brusilova"]);
  assert.deepEqual(found("Ask Lindqvist about it", "name", { knownNames: ["mlindqvist@mail.example.org"] }), ["Lindqvist"]);
  assert.deepEqual(found("Title: Porto weekend", "name", { knownNames: ["Inês Porto"] }), []);
  assert.deepEqual(found("Remind Porto about the keys", "name", { knownNames: ["Inês Porto"] }), ["Porto"]);
});

test("R-03 strict mode: a sensitive document keeps its date, time, clinic, room and city; names, numbers and specialties go", () => {
  const letter = "Riverside Health Centre\n14 Harbour Road, Portree\nYour psychiatry review is on Wednesday 3 March 2027 at 11:15, Room 6. Morag Lindsay will see you.\n" +
    "Bring referral 55821 and your partner Eilidh Grant. Fee £240.00. Flight BA1442 if travelling.";
  const normal = tokenise(letter).text, strict = tokenise(letter, { strict: true }).text;
  for (const v of ["Morag Lindsay", "55821", "Eilidh Grant", "psychiatry"]) assert.ok(normal.includes(v) && !strict.includes(v), `${v} goes in strict mode only`);
  for (const v of ["Riverside Health Centre", "14 Harbour Road", "Portree", "Wednesday 3 March 2027", "11:15", "Room 6", "£240.00", "BA1442"]) {
    assert.ok(strict.includes(v), `${v} stays in strict mode: ${strict}`);
  }
  const t = tokenise(letter, { strict: true });
  assert.equal(restore(t.text, t.map), letter, "strict placeholders are restored like any other");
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

// ---------------------------------------------------------------- values a line break splits

test("a value a line break splits is one value: after its hyphen, between its groups, in the middle of a group, under a split label", () => {
  const cases = [
    // [text, kind, the value as it is printed]
    ["Wages go to sort code 30-\n94-57 on Friday", "bank", "30-\n94-57"],
    ["Wages go to sort code 30-94-\n57", "bank", "30-94-\n57"],
    ["Wages go to sort code 30\n-94-57", "bank", "30\n-94-57"],
    ["Wages go to sort code 30 94\n57", "bank", "30 94\n57"],
    ["Wages go to sort code 3094\r\n  57", "bank", "3094\r\n  57"],
    ["Please pay account 5577 1204, sort code\n30-94-57 before Friday", "bank", "30-94-57"],
    ["Please pay account 5577 1204, sort\ncode 30-94-57 before Friday", "bank", "30-94-57"],
    ["Transfer it to account 5577\n1204 by noon", "bank", "5577\n1204"],
    ["Transfer it to account number\n55771204 by noon", "bank", "55771204"],
    ["Transfer it to account 5577-\n1204 by noon", "bank", "5577-\n1204"],
    ["Refund sent to GB33BUKB2020\n1555555555 today", "iban", "GB33BUKB2020\n1555555555"],
    ["Refund sent to GB33 BUKB 2020 15\n55 5555 55 today", "iban", "GB33 BUKB 2020 15\n55 5555 55"],
    ["Card 4111-1111-\n1111-1111 was charged", "card", "4111-1111-\n1111-1111"],
    ["Card 4111 1111 11\n11 1111 was charged", "card", "4111 1111 11\n11 1111"],
    ["Booking reference: QV-\n771803 for two", "ref", "QV-\n771803"],
    ["Booking reference: QV/\n771803 for two", "ref", "QV/\n771803"],
    ["Hello there\nYour booking reference: QV77\n1803\nSee you soon", "ref", "QV77\n1803"],
    ["Passport number 5333\n80006 was checked", "id", "5333\n80006"],
    ["Passport\nnumber 533380006 was checked", "id", "533380006"],
    ["We checked your passport number 53338\n0006 at the desk\nThank you", "id", "53338\n0006"],
    ["Driving licence MORGA753\n116SM9IJ was seen", "id", "MORGA753\n116SM9IJ"],
    ["Passport number:\n533380006 was checked", "id", "533380006"],
    ["Device 3f2b8c1e-77aa-4d10-\n9b1c-0f5e6a7d8c9b paired", "id", "3f2b8c1e-77aa-4d10-\n9b1c-0f5e6a7d8c9b"],
    ["Send it to 0x52908400098527886E0F\n7030069857D2E4169EE7", "bank", "0x52908400098527886E0F\n7030069857D2E4169EE7"],
    ["NHS number 943\n476 5919 on the letter", "id", "943\n476 5919"],
    ["Social security 219-09-\n9999 on file", "id", "219-09-\n9999"],
    ["NI number JG 10 37\n59 A on file", "id", "JG 10 37\n59 A"],
    ["Date of birth 14 March\n1987, Leeds", "dob", "14 March\n1987"],
    ["Ring me on 07700-\n900461 later", "phone", "07700-\n900461"],
  ];
  for (const [text, kind, value] of cases) finds(text, kind, value);
  for (const [text, , value] of cases) {
    const { text: sent, map } = tokenise(text);
    // A card keeps its last four digits, as on one line.
    if (!/^4111/.test(value)) for (const part of value.split(/\s+/)) if (part.replace(/\W/g, "").length > 2) assert.ok(!sent.includes(part), `${JSON.stringify(part)} left in ${JSON.stringify(sent)}`);
    if (!/^4111/.test(value)) assert.equal(restore(sent, map), text);
  }
});

test("a value whole on its line stays whole, or at least hidden, whatever begins the next line", () => {
  const values = [["phone", "07700 900 461"], ["phone", "+44 7700 900461"], ["phone", "(020) 7946 0958"], ["iban", "GB33 BUKB 2020 1555 5555 55"], ["card", "4111 1111 1111 1111"], ["ip", "203.0.113.42"],
    ["dob", "14/03/1987", "Date of birth: "], ["id", "943 476 5919", "NHS number: "], ["bank", "5577 1204", "Account number: "], ["plate", "CW23 KRV", "Registration: "], ["ref", "QV771803", "Booking reference: "]];
  // An address, a contact or a payment block: an e-mail address under a number begins with its own first letter.
  for (const [kind, value, label = ""] of values) for (const email of ["ana.ruiz@example.test", "j_ruiz77@mail.example.com", "billing@brook.example"]) for (const br of ["\n", "\r\n", "\n  "]) {
    const text = `${label}${value}${br}${email}\nSee you soon`;
    for (const context of [{}, { wide: true }, { codes: true }]) {
      assert.deepEqual(detect(text, context).map((s) => [s.kind, s.value]), [[kind, value], ["email", email]], JSON.stringify([text, context]));
    }
  }
  // Two lines that do read as one value: what is left of the other is hidden too.
  for (const [first, label = ""] of [["QV771803", "Booking reference: "], ["SMITH903116A99AB", "5. "], ["533380006", "Passport number: "]]) for (const next of ["07700 900 461", "203.0.113.42", "14 Mill Row, Leeds", "GB33 BUKB 2020 1555 5555 55"]) {
    const { text: sent, map } = tokenise(`${label}${first}\n${next}\nSee you soon`);
    for (const part of [first, ...next.split(/[ .]/).filter((p) => /\d/.test(p))]) assert.ok(!sent.replace(/⟦\w+⟧/g, "").includes(part), JSON.stringify([part, sent]));
    assert.equal(restore(sent, map), `${label}${first}\n${next}\nSee you soon`);
  }
});

test("a whole reference leaves the first number of the line under it alone", () => {
  // Six characters is what most bookings go by: what is under them is a date, a flight, a seat or somebody's number.
  for (const label of ["Booking reference: ", "PNR: ", "Confirmation code: "]) for (const next of ["12 January 2027", "3rd of May 2027", "2 adults, 1 child", "BA0117 London to Porto", "24A window seat", "12 Mill Row", "19:30 Tuesday"]) {
    const text = `Weir House\n${label}QV7RTZ\n${next}\nSee you soon`;
    for (const context of [{}, { wide: true }]) {
      assert.deepEqual(detect(text, context).filter((s) => s.kind === "ref").map((s) => s.value), ["QV7RTZ"], JSON.stringify([text, context]));
    }
    if (/20\d\d|adults|:/.test(next)) assert.ok(tokenise(text).text.includes(next), JSON.stringify(tokenise(text).text));
  }
  assert.deepEqual(detect("Booking reference: QV7RTZ\n07700 900 461").map((s) => [s.kind, s.value]), [["ref", "QV7RTZ"], ["phone", "07700 900 461"]]);
  // The line begins with a day, however long the reference over it is.
  assert.deepEqual(detect("Booking reference: QV77\n12 January 2027").map((s) => s.value), ["QV77"]);
});

test("a birth date is found with the spaces a picture's reader leaves at its marks", () => {
  for (const value of ["14/03 / 1988", "14 / 03 / 1988", "14 -03- 1988", "1988. 03 .14"]) {
    assert.deepEqual(detect(`Date of birth: ${value}\nWard 6`).map((s) => [s.kind, s.value]), [["dob", value]], value);
  }
  keeps("Clinic on 14 / 03 / 2027", "14 / 03 / 2027");
});

test("numbers that only stand under each other stay", () => {
  for (const [text, ...stay] of [
    ["Eggs 12\nMilk 2\nFlour 1500", "12", "2", "1500"],
    ["Quantity\n12\n30\n45", "12", "30", "45"],
    ["Sort code 30-94-57\n12 people came", "12 people"],
    ["Account 55771204\n20 items left", "20 items"],
    ["Account 55771344\n20\n35", "20", "35"],
    ["Booking reference: QV771803\n14 February 2027", "14 February 2027"],
    ["Booking reference: QV771803\n2 adults\n2027", "2 adults", "2027"],
    ["Order 4471\n1250\n1300", "1250", "1300"],
    ["Your reservation is open\n22 March, 7 pm", "open", "22 March"],
    ["Your booking is complete\n09 June 2027", "complete", "09 June"],
    ["Reservation pending\n24 guests", "pending", "24 guests"],
    ["Ticket 12\n10115 Berlin", "10115 Berlin"],
    ["Bring your passport\n45 minutes before we leave", "45 minutes"],
    ["Bring your passport\n12345 people came", "12345"],
    ["Open an account\n2026-12-24 is the last day", "2026-12-24"],
    ["Order:\n1250g flour", "1250g"],
    ["Order:\n2 x cola", "2 x cola"],
    ["Reservation:\n2027 season", "2027"],
    ["Your passport number 533380006\n2400 people came", "2400"],
    ["Seats 12-\n14, row 5", "12-", "14"],
    ["Open 09:00-\n17:30 daily", "09:00", "17:30"],
    ["Season 2026-\n2027", "2026", "2027"],
    ["555 120\n250\n118 340", "555 120", "250", "118 340"],
    ["Total 1,240.00\n36.50\n12.99", "1,240.00", "36.50", "12.99"],
    ["Sort code 30\n\n94 57 21", "94 57 21"],
  ]) keeps(text, ...stay);
  // The general reading takes a long code by its shape: broken where the line ran to its edge, never a year and the code under it.
  const codes = (text) => detect(text, { codes: true }).map((s) => s.value);
  assert.deepEqual(codes("Könyvtárjegy 7714\n0362\nKöszönjük"), ["7714\n0362"]);
  assert.deepEqual(codes("We set off again on 4 March 2027\nQXV-7718\nCheers"), []);
  assert.deepEqual(codes("The shelf has numbers up to 1500\nQXV-7718\nCheers"), []);
});

test("every kind of value is masked whole when a line break splits it: in a word, in a group, after its label, over three lines", () => {
  // [text, what must not stay readable, in the parts the break leaves]
  const cases = [
    ["Email mina.\nstrand@example.org if late", "mina.", "strand@example.org"],
    ["Write to mina.strand@exam\nple.org if late", "mina.strand@exam", "ple.org"],
    ["Write to mina.strand@example.\norg if late", "mina.strand@example.", "org"],
    ["Write to mina.str-\nand@example.org if late", "mina.str", "and@example.org"],
    ["NHS number 6\n00 000 0136 on file", "6", "00 000 0136"],
    ["Passport no 418\n220 957", "418", "220 957"],
    ["Passport number K\nT4182209 was seen", "K", "T4182209"],
    ["AHV-Nr. 756.9217.\n0769.85 liegt vor", "756.9217.", "0769.85"],
    ["N\u00b0 1 85 05 78 0\n06 084 91 au dossier", "1 85 05 78 0", "06 084 91"],
    ["Steuer-ID 86 095 7\n42 719 liegt vor", "86 095 7", "42 719"],
    ["Car reg: GX\n19 KRD, silver", "GX", "19 KRD"],
    ["Car reg: GX19\n     KRD, silver", "GX19", "KRD"],
    ["Kennzeichen: B-M\nT 4410", "B-M", "T 4410"],
    ["Guest: Ylva\nThorsdottir", "Ylva", "Thorsdottir"],
    ["Guest: Ylva Thors-\ndottir", "Ylva Thors", "dottir"],
    ["Guest:\n    Ylva Thorsdottir", "Ylva Thorsdottir"],
    ["Dear\nYlva Thorsdottir, your table is ready", "Ylva Thorsdottir"],
    ["Passenger: THORSDOTTIR/\nYLVA", "THORSDOTTIR/", "YLVA"],
    ["Address: 14\nJuniper Mews, Ely", "14", "Juniper Mews"],
    ["Address: 14 Juniper\nMews, Ely", "14 Juniper", "Mews"],
    ["Address: 14 Juni\nper Mews, Ely", "14 Juni", "per Mews"],
    ["Address: 14 Juni-\nper Mews, Ely", "14 Juni", "per Mews"],
    ["Postcode CB7\n4XQ", "CB7", "4XQ"],
    ["Postcode C\nB7 4XQ", "C", "B7 4XQ"],
    ["Postcode\nCB7 4XQ", "CB7 4XQ"],
    ["Door code 58-31-4", "58-31-4"],
    ["Door code 58-\n31-4", "58-", "31-4"],
    ["Door code 58 3\n1", "58 3", "1"],
    ["The key safe code is\n771 204 for the week", "771 204"],
    ["PIN 58\n31", "58", "31"],
    ["Wi-Fi password: Otter!Mea\ndow58", "Otter!Mea", "dow58"],
    ["Signed in from 198.51.\n100.23 today", "198.51.", "100.23"],
    ["Signed in from 198.5\n1.100.23 today", "198.5", "1.100.23"],
    ["Signed in from 2001:db8:7a\n11::9f2c today", "2001:db8:7a", "11::9f2c"],
    ["Date of birth 14 Mar\nch 1987", "14 Mar", "ch 1987"],
    ["Date of birth 14/03/19\n87", "14/03/19", "87"],
    ["Open https://a.example/v?t=Ab12\nCd34&u=9 now", "?t=Ab12", "Cd34&u=9"],
    ["Note: nut\nallergy", "nut", "allergy"],
    ["Follow @ylva_\nthors58", "ylva_", "thors58"],
    ["Portfolio: https://thorsdottir-pri\nnts.example/work", "https://thorsdottir-pri", "nts.example/work"],
    ["Mobile +47 41\n2 34 567", "+47 41", "2 34 567"],
    ["Wallet\n0x52908400098527\n886E0F70300698\n57D2E4169EE7\nThank you", "0x52908400098527", "886E0F70300698", "57D2E4169EE7"],
  ];
  const left = [];
  for (const [text, ...parts] of cases) {
    const spans = detect(text);
    let from = 0;
    for (const part of parts) {
      const at = text.indexOf(part, from);
      assert.ok(at >= 0, part);
      from = at + part.length;
      for (let i = at; i < from; i++) if (/[\p{L}\p{N}]/u.test(text[i]) && !spans.some((s) => s.start <= i && i < s.end)) { left.push(`${JSON.stringify(part)} in ${JSON.stringify(text)}`); break; }
    }
    // What is put back is what was there (a secret never is).
    const { text: sent, map } = tokenise(text);
    if (!sent.includes("\u27e6SECRET")) assert.equal(restore(sent, map), text);
  }
  assert.deepEqual(left, []);
});

test("lines that only stand under each other stay two things: names above places, a postcode's shape at a gate, a street under a year", () => {
  for (const [text, ...stay] of [
    ["Hello,\nTarn Supply\nYour booking is confirmed", "Tarn Supply"],
    ["Guest: Ylva Thorsdottir\nHotel Miramar", "Hotel Miramar"],
    ["Guest: Ylva\nLisbon", "Lisbon"],
    ["Guest: Ylva\nPhone: ask at the desk", "Phone"],
    ["Dinner with Mr Thorsen\nand Anna", "and"],
    ["STAFF ONLY\nPlease knock", "Please knock"],
    ["GATE B12\n3RD FLOOR", "B12", "3RD FLOOR"],
    ["Seat F36\nR360.00", "F36", "R360.00"],
    ["Open since 1954\nPlease ring the bell", "1954", "Please ring"],
    ["Bus 12\n40\nHigh Street stop", "Bus 12"],
    ["Dairy\nFree delivery", "Dairy", "Free delivery"],
    ["Contact us.\nana@example.org", "Contact us."],
    ["Write to ana@example.org\nand bring cake", "and bring cake"],
    ["https://a.example/v?t=Ab12\nThanks a lot", "Thanks a lot"],
    ["1.\n2.\n3.\n4.", "1.", "4."],
    ["Version 1.\n2.3.4", "2.3.4"],
    ["Door code 4821\n20 guests", "20 guests"],
    ["The door code changes on 12-06-2026", "12-06-2026"],
    ["Door code: 12-06-2026", "12-06-2026"],
    ["Booking reference: QV771803\nThank you", "Thank you"],
    ["Your order\nBA2490 departs at noon", "BA2490"],
    ["Stand 1250 1310\n1400 1520\n1600 1760", "1250 1310", "1400 1520", "1600 1760"],
    ["Order 4471\n1250\n1300", "1250", "1300"],
    ["Wi-Fi password: Otter!Meadow58\n2nd floor, on the left", "2nd floor"],
    ["Home address: 22 Rowan Close,\nLeeds", "Leeds"],
  ]) keeps(text, ...stay);
});

// ---------------------------------------------------------------- the ReDoS bound

/** What is left of [text] when every span is taken out: letters and digits of any of [values] there fail the test. */
const hides = (text, ...values) => {
  const spans = detect(text);
  let from = 0;
  for (const v of values) {
    const at = text.indexOf(v, from);
    assert.ok(at >= 0, `${v} is in the text`);
    for (let i = at; i < at + v.length; i++) if (/[\p{L}\p{N}]/u.test(text[i])) assert.ok(spans.some((s) => s.start <= i && i < s.end), `${JSON.stringify(v)} must be masked whole in ${JSON.stringify(text)}: got ${JSON.stringify(spans)}`);
    from = at + v.length;
  }
};

test("an identity document's fields are masked by their place on it: names, birth date and place, numbers, address; issue and expiry stay", () => {
  // By number, with a letter for a digit in the document's number, and as a line of its own.
  const licence = "DRIVING LICENCE\n1. HOLLOWAY\n2. MR EDRIC JOHN\n3. 19.07.1983 NORWICH\n4a. 02.05.2021 4c. DVLA\n4b. 01.05.2031\n5. HOLL0807193EJ9GX 41\n7.\n8. 6 FENLAND ROW, ELY, CB7 9ZZ\n9. AM/B1/B";
  hides(licence, "HOLLOWAY", "EDRIC JOHN", "19.07.1983 NORWICH", "HOLL0807193EJ9GX 41", "6 FENLAND ROW, ELY, CB7 9ZZ");
  keeps(licence, "02.05.2021", "DVLA", "01.05.2031", "AM/B1/B", "DRIVING LICENCE");
  hides(licence.replace("DRIVING LICENCE\n", ""), "HOLLOWAY", "19.07.1983", "HOLL0807193EJ9GX", "6 FENLAND ROW");
  hides(licence.replace(/^(\d[abc]?\.) /gm, "$1\n"), "HOLLOWAY", "EDRIC JOHN", "19.07.1983 NORWICH", "HOLL0807193EJ9GX", "6 FENLAND ROW, ELY, CB7 9ZZ");
  // Under a long message, lists in it included.
  hides("Shopping\n4 eggs\n4. Milk\n".repeat(300) + licence, "HOLLOWAY", "EDRIC JOHN", "19.07.1983 NORWICH", "HOLL0807193EJ9GX 41", "6 FENLAND ROW, ELY, CB7 9ZZ");
  // A field number misread ("l." for "1.") or lost.
  hides(licence.replace("1. ", "l. ").replace("2. ", ""), "HOLLOWAY", "EDRIC JOHN", "19.07.1983");
  // The numbers first, the values after them.
  hides("PATENTE DI GUIDA\n1.\n2.\n3.\n4a.\n4b.\n5.\nBELLUCCINI\nORSOLA\n04/11/1979 LECCE (LE)\n12/06/2022\n04/11/2032\nLE5O82213K", "BELLUCCINI", "ORSOLA", "04/11/1979 LECCE", "LE5O82213K");
  // By label, on the line above, in two languages; a passport's own numbers; an American licence.
  const card = "PERSONALAUSWEIS IDENTITY CARD\nL7ZC9FN0K\nName/Surname/Nom\nHAGEDORN\nVornamen/Given names/Prénoms\nWIEBKE\nGeburtstag/Date of birth\n09.02.1991\nGeburtsort/Place of birth\nHUSUM\nGültig bis/Date of expiry\n30.08.2029";
  hides(card, "L7ZC9FN0K", "HAGEDORN", "WIEBKE", "09.02.1991", "HUSUM");
  keeps(card, "30.08.2029");
  const passport = "REISEPASS\n1. HAGEDORN\n2. WIEBKE\n3. DEUTSCH\n4. 09.02.1991\n5. F\n6. HUSUM\n7. 01.09.2019\n8. Stadt Husum\n9. 31.08.2029";
  hides(passport, "HAGEDORN", "WIEBKE", "09.02.1991", "HUSUM");
  keeps(passport, "DEUTSCH", "01.09.2019", "31.08.2029");
  hides("DRIVER LICENSE\n4d DLN RJ204417  9 CLASS D\n3 DOB 03/28/1990\n4b EXP 03/28/2031  4a ISS 04/02/2023\n1 PETTIBONE\n2 LORNA\n8 512 ASPEN CT\nMILLBROOK, OH 43001", "RJ204417", "03/28/1990", "PETTIBONE", "LORNA", "512 ASPEN CT\nMILLBROOK, OH 43001");
});

test("a numbered list is no identity document: recipes, agendas, receipts, what to bring, a tour's dates", () => {
  for (const text of [
    "Flapjacks\n1. Melt 150 g butter\n2. Stir in 300 g oats\n3. Press into a 20 cm tin\n4. Bake for 30 minutes\n5. Cut into 16",
    "AGENDA\n1. Welcome\n2. Minutes\n3. 21.03.2027 deadline\n4a. 22.03.2027 budget\n4b. 23.03.2027 staff\n5. Room 204518 booked",
    "Documents to bring\n1. Passport\n2. Driving licence\n3. Proof of address\nAppointment 14.01.2027 at 10:40",
    "Your driving licence\nRenew it by 18.01.2027\n1. Take a photo\n2. Pay 14.00\n3. Post the old card",
    "RECEIPT\n1. Passport photos 9.99\n2. Laminating 2.50\n3. Envelope 0.85\nTotal 13.34\n12/12/2026 11:08",
    "Timeline\n1. 14.03.1921 First hall\n2. 02.06.1954 East wing\n4a. 05.05.2019 Shop\n4b. 01.02.2027 Garden\n5. Open daily",
    "Passport\n1. First book 01.02.1915\n2. New format\n3. 04.07.1988 burgundy cover\n4. Blue cover 10.03.2020\n5. Exhibition 12.01.2027",
    "TEAM SHEET\n1. LANTERN\n2. KETTLE\n3. FINCH\n4. MARLOW\n5. TILE\nKick-off 15:00, 09.01.2027",
  ]) assert.deepEqual(detect(text), [], text);
  // A flight with a passport's details in it: the person's are masked, the journey and its price stay.
  const flight = "BOOKING CONFIRMED\nFlight MX4471 14 FEB 2027 07:45\nPassenger\nEDRIC HOLLOWAY\nPASSPORT\nNationality\nBRITISH\nDate of birth\n19 JUL 1983\nExpiry date\n01 MAY 2031\nSeat 14A\nTotal EUR 214.00";
  hides(flight, "EDRIC HOLLOWAY", "19 JUL 1983");
  keeps(flight, "MX4471 14 FEB 2027 07:45", "01 MAY 2031", "14A", "EUR 214.00");
});

test("a name ends at a full stop: a business before one is no person, and a person is still found", () => {
  keeps("Thank you for booking with Larkmoor. Doors open at 18:00.", "Larkmoor", "Doors");
  keeps("Lunch with Quillfeather. Table 9 is yours.", "Quillfeather", "Table");
  keeps("Hello Larkmoor. Great evening", "Great");
  keeps("Thank you for dining with Amber Thimble. See you soon.", "Amber Thimble", "See");
  keeps("Your order with Amber Thimble is on its way", "Amber Thimble");
  assert.deepEqual(found("Lunch with Edric Holloway. Table 9 is yours.", "name"), ["Edric Holloway"]);
  assert.deepEqual(found("Your host is Wiebke. Doors open at 18:00.", "name"), ["Wiebke"]);
  assert.deepEqual(found("Your appointment is with Ms Lorna Pettibone. Please arrive early.", "name"), ["Lorna Pettibone"]);
  assert.deepEqual(found("Guest: Thos. Hollowell", "name"), ["Thos. Hollowell"]);
  assert.deepEqual(found("Dinner with Ma. Orsola Belluccini", "name"), ["Ma. Orsola Belluccini"]);
  // A name found elsewhere in the text is a name in that sentence too.
  assert.deepEqual(found("Your host: Edric Holloway\nThank you for booking with Edric Holloway.", "name"), ["Edric Holloway", "Edric Holloway"]);
});

test("codes: a long number or code is read by its shape, whatever its label says, and only when asked for", () => {
  // Labels in languages and words the lexicon doesn't have: a gym's, a library's, a pool's, a loyalty scheme's.
  for (const [text, value] of [["Könyvtárjegy 7714 0362", "7714 0362"], ["Kartotek GH 3308 517", "GH 3308 517"], ["Αριθμός μέλους: 660-18442", "660-18442"], ["मेम्बर M-481920", "M-481920"], ["רשום 6601844", "6601844"], ["شماره ۶۶۰۱ ۸۴۴۲", "۶۶۰۱ ۸۴۴۲"],
    ["wellness tk6601844", "tk6601844"], ["Zwemkaart 66 018 44", "66 018 44"], ["Kaart 6601844B", "6601844B"], ["6601844 EXPIRES SOON", "6601844"]]) {
    assert.deepEqual(detect(text), [], text);
    assert.deepEqual(detect(text, { codes: true }).map((s) => [s.kind, s.value]), [["number", value]], text);
    const { text: sent, map } = tokenise(text, { codes: true });
    assert.ok(!sent.includes(value));
    assert.equal(restore(sent, map), text);
  }
  // What a person needs the reading to see: a seat, a flight, a price, a quantity, a size, a date, hours, a product.
  for (const text of ["Row F seat 23, block 114", "Flight TP1363, gate 47B", "Order no. 7714036", "¥7714036", "7714036 ₸", "3 400 000 kWh", "1220 x 2440 mm", "21 08 2027", "20270821", "08212027", "2027-2029", "1030-1845", "Lens RF24-105", "EN 62471:2008", "https://shop.example/p/7714036", "Bay 12 14 16"]) {
    assert.deepEqual(detect(text, { codes: true }), detect(text), text);
  }
});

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
    // R-02: folded characters, new shapes and labels.
    zeroWidth: rep("1​"), fullwidth: rep("０"), nbsp: rep("Aa "), bech: rep("bc1q"), hex40: rep(`0x${"a".repeat(40)} `),
    handles: rep("@a_ "), macs: rep("aa:"), sites: rep("site: a."), access: rep("gate code "), cjk: rep("東京都渋谷区1-"),
    cjkNames: rep("中村 様 "), pipes: rep("Name | "), lowerLabels: rep("name: aa "), lists: rep("Guests: Aa and "),
    lifeEvents: rep("Aa's birthday "), intros: rep("I'm Aa, your "), bodies: rep("my back is "), idWords: rep("Passport aa aa aa aa "),
    venues: rep("museum at 1 Aa Street "), letterhead: `THE AA, AA   ${rep("1 Aa Road, ")}`,
    // Thousands of different names: each found name is looked for again everywhere.
    manyNames: Array.from({ length: 60_000 }, (_, i) => `Guest: Ab${i.toString(36)} Cd${(i * 7).toString(36)}\n`).join("").slice(0, MB),
    // R-03: every new pattern, fed what it reads.
    secrets: rep("Wi-Fi is "), secretValues: rep("password: a!"), pins: rep("PIN 1234 "), wlan: rep("WLAN-Passwort "),
    chatStamped: rep("[1/1/2026, 10:00:00] "), chatNames: rep("[1/1/2026, 10:00] Aa Bb: hi there you\n"), chatPlain: rep("Aa Bb: hi there you\n"),
    ical: rep("ATTENDEE;CN=A;"), icalLines: rep("\nORGANIZER;CN=\"A"), bracketNames: rep("Guest: Aa (Bb) "), brackets: rep("NIF (1 "),
    mrz: rep("P<AAA" + "<".repeat(39) + "\n"), mrzDigits: rep("1".repeat(44) + "\n"), vins: rep("1HGCM82633A004352 "), vinLong: rep("A1"),
    opaque: rep("ab_cd_12345678"), underscores: rep("a_"), contextPostcodes: rep("12 Aa Street 12345 105 63 1234-567 "),
    labelledParts: `Address: ${rep("1, ")}`, greetingsMid: rep(": Hi Aa "), idCased: rep("SIN (1 "), taxAfterCompany: rep("Ltd NIF "),
    rxDosed: rep("recept: aaa 1 mg "), arabic: rep("النزيل: ب "), arabicWords: rep("ب "), greek: rep("Πελάτης: Αα "),
    nineGrouped: rep("123 456 789 "), personnummer: rep("123456-1234 "), ahv: rep("756.1234.5678.9"), initials: rep("Aa B. "),
    houseNo: rep("Aa Sokak No: 1 "), ocrGaps: rep("12   Aa   Mews   "), letterheadTitle: `INVOICE 1\n${rep("Aa & Bb, Lda NIF 1 ")}`,
    pickups: rep("pick up by Aa 1 at "), latinNames: rep("Spyros Kalligas "),
  };
  detect("warm up: Guest: Ann Lee, 12 High Street, +44 7700 900123, a@b.co, Rx ramipril 5mg");
  detect("warm up: Wi-Fi is Aa1!", { strict: true, knownNames: ["Σπύρος Καλλιγάς"] });
  const cpu = () => { const u = process.cpuUsage(); return (u.user + u.system) / 1000; };
  const slow = [];
  // R-03: strict mode, with a Greek known name (read in Latin letters too), runs on every input as well.
  const contexts = { plain: {}, strict: { strict: true, knownNames: ["Σπύρος Καλλιγάς"] }, codes: { codes: true } };
  for (const [name, text] of Object.entries(inputs)) {
    for (const [mode, ctx] of Object.entries(contexts)) {
      // CPU time (a busy machine's waits aren't work), the best of two runs per stage (nor is a garbage collection).
      const best = {};
      for (let k = 0; k < 2; k++) {
        const timings = {};
        detect(text, ctx, timings, cpu);
        for (const [stage, ms] of Object.entries(timings)) best[stage] = Math.min(best[stage] ?? Infinity, ms);
      }
      for (const [stage, ms] of Object.entries(best)) if (ms >= 500) slow.push(`${name}/${mode}/${stage} ${Math.round(ms)} ms`);
    }
  }
  assert.deepEqual(slow, []);
});
