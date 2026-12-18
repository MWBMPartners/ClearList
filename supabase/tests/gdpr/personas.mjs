// Fake people for the GDPR sweep (docs/gdpr/). Not a test file itself.
//
// Every value here is invented and sits in a range reserved for examples or fiction where one exists:
// - e-mail domains under example.com, example.org, example.net or .test;
// - Ofcom's drama ranges for UK phones (07700 900xxx, 020 7946 0xxx) and 555-01xx for North America;
// - TEST-NET addresses (192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24);
// - the QQ prefix for National Insurance numbers.
// Cards, IBANs and NHS numbers are checksum-valid (Luhn, mod 97, mod 11), so a detector that relies on the
// checksum still fires. No card, account or person here is real.
//
// Each persona's `canaries` are the values that must never leave our control boundary in clear: not in a model
// request, a log line, a push payload, a third-party request or a row that survives erasure. scan.mjs finds them,
// whatever their spacing, case or punctuation. `match` says how:
// - "text": case- and space-insensitive substring (names, e-mails, street lines, phrases);
// - "digits": the value's digits, found inside any run of digits joined by spaces, dots, dashes, slashes or brackets,
//   as a window of at least `min` digits (so "07700 900461", "+44 (0)7700-900-461" and "7700900461" all match);
// - "alnum": letters and digits only, upper-cased, as a substring of the payload folded the same way (IBANs,
//   postcodes, booking references, number plates).
//
// `special: true` marks Article 9 data (health, religion): it must not leave in clear either, and must never reach a
// shared surface (a trip member, a push).

/** @typedef {{kind: string, value: string, match: "text"|"digits"|"alnum", min?: number, variants?: string[], special?: boolean}} Canary */

/** @type {{id: string, userId: string, deviceId: string, displayName: string, givenName: string, surname: string, locale: string, timeZone: string, canaries: Canary[]}[]} */
export const PERSONAS = [
  {
    id: "ava",
    userId: "6f1c2a9e-3b7d-4e58-9a21-c4d8e7f03b16",
    deviceId: "b2e94f17-08ac-4d3e-b5f6-71a9c0d2e845",
    displayName: "Ava Okonkwo-Hale",
    givenName: "Ava",
    surname: "Okonkwo-Hale",
    locale: "en-GB",
    timeZone: "Europe/London",
    canaries: [
      { kind: "name", value: "Ava Okonkwo-Hale", match: "text", variants: ["Okonkwo-Hale", "OKONKWO-HALE/AVA", "Okonkwo Hale", "A. Okonkwo-Hale"] },
      { kind: "email", value: "ava.okonkwohale+trips@example.com", match: "text", variants: ["ava.okonkwohale"] },
      { kind: "phone", value: "+44 7700 900461", match: "digits", min: 9, variants: ["07700 900461", "07700900461", "+447700900461"] },
      { kind: "phone", value: "020 7946 0732", match: "digits", min: 7, variants: ["+44 20 7946 0732", "02079460732"] },
      { kind: "address", value: "14 Quillfeather Lane", match: "text", variants: ["14 QUILLFEATHER LANE", "Quillfeather Lane"] },
      { kind: "postcode", value: "NW1 6XE", match: "alnum" },
      { kind: "dob", value: "1987-03-14", match: "text", variants: ["14/03/1987", "14 March 1987", "14 Mar 1987", "March 14, 1987", "14.03.1987"] },
      { kind: "passport", value: "533118442", match: "digits", min: 9 },
      { kind: "national_id", value: "QQ 12 34 56 C", match: "alnum", variants: ["QQ123456C"] },
      { kind: "card", value: "4539 1488 0273 6156", match: "digits", min: 8 },
      { kind: "iban", value: "GB31 MIDL 4047 8470 8724 90", match: "alnum", variants: ["GB31MIDL40478470872490"] },
      { kind: "bank_account", value: "70872490", match: "digits", min: 8 },
      { kind: "sort_code", value: "40-47-84", match: "digits", min: 6 },
      { kind: "booking_ref", value: "X7K9QZ", match: "alnum" },
      { kind: "ticket", value: "125-2893041765", match: "digits", min: 10 },
      { kind: "loyalty", value: "BA 83920417", match: "digits", min: 8 },
      { kind: "vehicle", value: "LK19 VXR", match: "alnum" },
      { kind: "ip", value: "192.0.2.77", match: "text" },
      { kind: "special", value: "severe peanut allergy", match: "text", special: true },
    ],
  },
  {
    id: "siobhan",
    userId: "0d7e5b31-c94a-4f02-8e6d-2a1b9c3f7e58",
    deviceId: "9a4c1e7b-5d23-4b8f-a061-e3f2d8c7b590",
    displayName: "Siobhán Ní Bhriain",
    givenName: "Siobhán",
    surname: "Ní Bhriain",
    locale: "en-IE",
    timeZone: "Europe/Dublin",
    canaries: [
      { kind: "name", value: "Siobhán Ní Bhriain", match: "text", variants: ["Ní Bhriain", "Ni Bhriain", "NI BHRIAIN", "Siobhan Ni Bhriain"] },
      { kind: "email", value: "s.nibhriain@mail.example.org", match: "text", variants: ["s.nibhriain"] },
      { kind: "phone", value: "+353 85 019 4728", match: "digits", min: 7, variants: ["085 019 4728", "0850194728"] },
      { kind: "address", value: "7 Ardnacrusha Terrace", match: "text", variants: ["Ardnacrusha Terrace"] },
      { kind: "postcode", value: "D08 W5K3", match: "alnum" },
      { kind: "dob", value: "1993-11-02", match: "text", variants: ["02/11/1993", "2 November 1993", "02.11.1993"] },
      { kind: "card", value: "5521 8340 9176 2543", match: "digits", min: 8 },
      { kind: "iban", value: "IE29 AIBK 9311 5212 3456 78", match: "alnum", variants: ["IE29AIBK93115212345678"] },
      { kind: "booking_ref", value: "QH4T8M", match: "alnum" },
      { kind: "loyalty", value: "EI 40917355", match: "digits", min: 8 },
      { kind: "ip", value: "198.51.100.23", match: "text" },
      { kind: "special", value: "wheelchair assistance", match: "text", special: true },
    ],
  },
  {
    id: "jose",
    userId: "a83f0c6d-12e9-4b7a-bd54-9f6e1c2a08d7",
    deviceId: "4e1b7c9a-6f30-4d2e-8b17-c5a9e0f3d462",
    displayName: "José Ángel Martínez Ruiz",
    givenName: "José Ángel",
    surname: "Martínez Ruiz",
    locale: "es-ES",
    timeZone: "Europe/Madrid",
    canaries: [
      { kind: "name", value: "José Ángel Martínez Ruiz", match: "text", variants: ["Martínez Ruiz", "Martinez Ruiz", "MARTINEZ RUIZ/JOSE", "J. A. Martínez"] },
      { kind: "email", value: "jangel.martinezruiz@correo.example.net", match: "text", variants: ["jangel.martinezruiz"] },
      { kind: "phone", value: "+34 612 48 90 37", match: "digits", min: 7, variants: ["612 489 037", "612489037"] },
      { kind: "address", value: "Calle del Membrillo 23, 4º B", match: "text", variants: ["Calle del Membrillo"] },
      { kind: "postcode", value: "28015", match: "digits", min: 5 },
      { kind: "national_id", value: "48392017V", match: "alnum", variants: ["48392017-V"] },
      { kind: "iban", value: "ES67 0049 1500 0527 1830 2949", match: "alnum", variants: ["ES6700491500052718302949"] },
      { kind: "card", value: "3782 916405 37188", match: "digits", min: 8 },
      { kind: "booking_ref", value: "R2VLWP", match: "alnum" },
      { kind: "special", value: "halal meal", match: "text", special: true },
    ],
  },
  {
    id: "minh",
    userId: "c25e9a07-7d41-4f8c-a3b6-0e8d1f5c9a24",
    deviceId: "e07a3d5c-91b4-4c6f-8e29-b4f1a6c0d873",
    displayName: "Nguyễn Thị Minh Khai",
    givenName: "Minh Khai",
    surname: "Nguyễn",
    locale: "en-US",
    timeZone: "America/Los_Angeles",
    canaries: [
      { kind: "name", value: "Nguyễn Thị Minh Khai", match: "text", variants: ["Nguyen Thi Minh Khai", "NGUYEN/MINHKHAI", "Minh Khai Nguyen"] },
      { kind: "email", value: "minhkhai.nguyen@example.com", match: "text", variants: ["minhkhai.nguyen"] },
      { kind: "phone", value: "+1 (415) 555-0187", match: "digits", min: 7, variants: ["415-555-0187", "(415) 555-0187", "4155550187"] },
      { kind: "address", value: "2290 Larkspur Terrace, Apt 4B", match: "text", variants: ["2290 Larkspur Terrace", "Larkspur Terrace"] },
      { kind: "postcode", value: "94110-3321", match: "digits", min: 9, variants: ["941103321"] },
      { kind: "national_id", value: "912-48-3307", match: "digits", min: 9, variants: ["912483307"] },
      { kind: "card", value: "4012 8873 0591 8466", match: "digits", min: 8 },
      { kind: "booking_ref", value: "ZB6PNC", match: "alnum" },
      { kind: "loyalty", value: "UA 7734 1029 58", match: "digits", min: 8 },
      { kind: "ip", value: "203.0.113.141", match: "text" },
    ],
  },
  {
    id: "hamish",
    userId: "57b0d2e8-4a6c-4e91-b8f3-1d9c7a2e6f05",
    deviceId: "3c8f6a1e-d725-4b09-9e4a-f6b2c1d8e037",
    displayName: "Dr Hamish McTavish-Brodie",
    givenName: "Hamish",
    surname: "McTavish-Brodie",
    locale: "en-GB",
    timeZone: "Europe/London",
    canaries: [
      { kind: "name", value: "Hamish McTavish-Brodie", match: "text", variants: ["McTavish-Brodie", "MCTAVISH-BRODIE", "McTavish Brodie", "Dr H. McTavish-Brodie"] },
      { kind: "email", value: "hamish.mtb@clinic.example.org", match: "text", variants: ["hamish.mtb"] },
      { kind: "phone", value: "+44 7700 900958", match: "digits", min: 9, variants: ["07700 900958", "07700900958"] },
      { kind: "address", value: "3F2, 41 Gilmore Wynd", match: "text", variants: ["41 Gilmore Wynd", "Gilmore Wynd"] },
      { kind: "postcode", value: "EH3 9QW", match: "alnum" },
      { kind: "health_id", value: "485 777 3457", match: "digits", min: 10, variants: ["4857773457"] },
      { kind: "national_id", value: "QQ 87 65 43 A", match: "alnum", variants: ["QQ876543A"] },
      { kind: "iban", value: "GB29 NWBK 6016 1331 9268 19", match: "alnum", variants: ["GB29NWBK60161331926819"] },
      { kind: "bank_account", value: "31926819", match: "digits", min: 8 },
      { kind: "vehicle", value: "SY68 KWT", match: "alnum" },
      { kind: "special", value: "sertraline 50mg", match: "text", special: true, variants: ["Sertraline"] },
    ],
  },
  {
    id: "kai",
    userId: "e94b3f60-28d5-4a7e-91c3-6b0a5d8f2c19",
    deviceId: "71d5a2c8-3e9f-4b60-a7d4-0c2e8b5f9a36",
    displayName: "Kai Jürgensen",
    givenName: "Kai",
    surname: "Jürgensen",
    locale: "de-DE",
    timeZone: "Europe/Berlin",
    canaries: [
      { kind: "name", value: "Kai Jürgensen", match: "text", variants: ["Jürgensen", "Juergensen", "Jurgensen", "JUERGENSEN/KAI"] },
      { kind: "email", value: "kai.juergensen@post.example", match: "text", variants: ["kai.juergensen"] },
      { kind: "phone", value: "+49 1512 3870946", match: "digits", min: 7, variants: ["01512 3870946", "015123870946"] },
      { kind: "address", value: "Kranichsteiner Weg 19", match: "text", variants: ["Kranichsteiner Weg"] },
      { kind: "postcode", value: "10969", match: "digits", min: 5 },
      { kind: "dob", value: "1979-08-30", match: "text", variants: ["30.08.1979", "30/08/1979", "30 August 1979"] },
      { kind: "iban", value: "DE44 5001 0517 5407 3249 31", match: "alnum", variants: ["DE44500105175407324931"] },
      { kind: "passport", value: "C01X00T47", match: "alnum" },
      { kind: "booking_ref", value: "MJ3KD9", match: "alnum" },
      { kind: "ip", value: "203.0.113.58", match: "text" },
      { kind: "special", value: "pregnant", match: "text", special: true },
    ],
  },
];

/** Every canary of every persona, each tagged with its persona id. */
export const CANARIES = PERSONAS.flatMap(p => p.canaries.map(c => ({ ...c, persona: p.id })));

/** A persona by id. */
export function persona(id) {
  const p = PERSONAS.find(x => x.id === id);
  if (!p) throw new Error(`no persona ${id}`);
  return p;
}

/** A persona's canary of [kind] (the first one), for building documents. */
export function canary(id, kind) {
  const c = persona(id).canaries.find(x => x.kind === kind);
  if (!c) throw new Error(`no ${kind} for ${id}`);
  return c.value;
}
