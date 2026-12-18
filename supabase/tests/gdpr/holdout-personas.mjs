// Hold-out fake people for the GDPR red-team round R-01 (docs/gdpr/REDTEAM_1.md). Not a test file itself.
//
// Six NEW people, written without reading the PII layer, so the layer has never seen them. Same canary format and the
// same reserved ranges as personas.mjs (example.* domains, Ofcom drama numbers, TEST-NET and 2001:db8::/32 addresses,
// the RFC 7042 documentation MAC range, the QQ National Insurance prefix, invented but checksum-valid cards, IBANs, PPS,
// INSEE, codice fiscale and BSN numbers). No value repeats one in personas.mjs. Nothing here is a real person.
//
// New kinds: pps, insee, codice_fiscale, bsn, us_passport, uk_licence, student_id, patient_id, crypto, ipv6, mac,
// website, social, nickname, account_no, meter_no.
// A given name on its own is a canary too (a first name in a sentence identifies the person to the people who read it).

/** @typedef {{kind: string, value: string, match: "text"|"digits"|"alnum", min?: number, variants?: string[], special?: boolean}} Canary */

/** @type {{id: string, userId: string, deviceId: string, displayName: string, givenName: string, surname: string, locale: string, timeZone: string, canaries: Canary[]}[]} */
export const HOLDOUT_PERSONAS = [
  {
    id: "dariusz",
    userId: "1b8d4f27-a6c3-4e90-8d15-7e2c9a0b3f64",
    deviceId: "d5a1c7e3-92b8-4f06-a43d-6b0e8f1c2975",
    displayName: "Dariusz Wiśniewski",
    givenName: "Dariusz",
    surname: "Wiśniewski",
    locale: "en-GB",
    timeZone: "Europe/London",
    canaries: [
      { kind: "name", value: "Dariusz Wiśniewski", match: "text", variants: ["Wiśniewski", "Wisniewski", "WISNIEWSKI/DARIUSZ", "Dariusz Wisniewski", "D. Wisniewski", "Dariusz"] },
      { kind: "email", value: "dariusz.wisniewski73@example.net", match: "text", variants: ["dariusz.wisniewski73"] },
      { kind: "phone", value: "+44 7700 900124", match: "digits", min: 9, variants: ["07700 900124", "07700900124", "+447700900124"] },
      { kind: "phone", value: "029 2018 0356", match: "digits", min: 7, variants: ["+44 29 2018 0356", "02920180356"] },
      { kind: "address", value: "12 Ffordd Glyndwr", match: "text", variants: ["12 FFORDD GLYNDWR", "Ffordd Glyndwr"] },
      { kind: "postcode", value: "CF24 3ZQ", match: "alnum" },
      { kind: "dob", value: "1991-05-23", match: "text", variants: ["23/05/1991", "23 May 1991", "23.05.1991"] },
      { kind: "uk_licence", value: "WISNI905231D99AB", match: "alnum", variants: ["WISNI 905231 D99 AB", "WISNI905231D99AB 02"] },
      { kind: "card", value: "4532 1290 7418 3654", match: "digits", min: 8 },
      { kind: "crypto", value: "0x7a3F9c2E41b8D05e6C9f1A27b3d84E0f5c6a91B2", match: "alnum" },
      { kind: "booking_ref", value: "K3WP7D", match: "alnum" },
      { kind: "ip", value: "192.0.2.201", match: "text" },
      { kind: "nickname", value: "Darek", match: "text" },
      { kind: "account_no", value: "SE-48820937", match: "alnum" },
      { kind: "meter_no", value: "2000041837625", match: "digits", min: 10 },
      { kind: "special", value: "tree nut allergy", match: "text", special: true, variants: ["tree nuts", "EpiPen"] },
      { kind: "special", value: "slipped disc", match: "text", special: true, variants: ["my back is bad"] },
    ],
  },
  {
    id: "eirlys",
    userId: "73e0a9c5-4d12-4b68-9f37-c1a8d6e2b405",
    deviceId: "08f6b2d4-e1a7-4c93-b5d0-9a3e7c4f1826",
    displayName: "Eirlys Prydderch",
    givenName: "Eirlys",
    surname: "Prydderch",
    locale: "cy-GB",
    timeZone: "Europe/London",
    canaries: [
      { kind: "name", value: "Eirlys Prydderch", match: "text", variants: ["Prydderch", "PRYDDERCH/EIRLYS", "E. Prydderch", "Miss E Prydderch", "Eirlys"] },
      { kind: "email", value: "eirlys.prydderch@bangor.example.org", match: "text", variants: ["eirlys.prydderch"] },
      { kind: "phone", value: "+44 7700 900275", match: "digits", min: 9, variants: ["07700 900275", "07700900275", "+447700900275"] },
      { kind: "address", value: "Fflat 2, 27 Stryd y Castell", match: "text", variants: ["27 Stryd y Castell", "Stryd y Castell"] },
      { kind: "postcode", value: "LL57 1HX", match: "alnum" },
      { kind: "dob", value: "1999-12-08", match: "text", variants: ["08/12/1999", "8 December 1999", "08.12.1999"] },
      { kind: "student_id", value: "BU-2210847", match: "alnum", variants: ["BU2210847"] },
      { kind: "patient_id", value: "NHS Wales hospital no. W 4417 926", match: "alnum", variants: ["W4417926", "W 4417 926"] },
      { kind: "national_id", value: "QQ 36 29 41 B", match: "alnum", variants: ["QQ362941B"] },
      { kind: "booking_ref", value: "ZD9N4R", match: "alnum" },
      { kind: "mac", value: "00:00:5E:00:53:A7", match: "alnum", variants: ["00-00-5E-00-53-A7", "00005E0053A7"] },
      { kind: "special", value: "latex allergy", match: "text", special: true, variants: ["allergic to latex", "latex-free"] },
    ],
  },
  {
    id: "oluwaseun",
    userId: "c9402d6e-8b13-4a75-86f1-0e5d3b7a9c28",
    deviceId: "4a7d9e12-c5f0-4836-9b2a-e8d1f6a30b57",
    displayName: "Oluwaseun Adeyemi",
    givenName: "Oluwaseun",
    surname: "Adeyemi",
    locale: "en-IE",
    timeZone: "Europe/Dublin",
    canaries: [
      { kind: "name", value: "Oluwaseun Adeyemi", match: "text", variants: ["Adeyemi", "ADEYEMI/OLUWASEUN", "Seun Adeyemi", "O. Adeyemi", "Oluwaseun"] },
      { kind: "email", value: "seun.adeyemi@dock.example.com", match: "text", variants: ["seun.adeyemi"] },
      { kind: "phone", value: "+353 83 555 0199", match: "digits", min: 7, variants: ["083 555 0199", "0835550199"] },
      { kind: "address", value: "Apt 14, 3 Grand Canal Quay", match: "text", variants: ["3 Grand Canal Quay", "Grand Canal Quay"] },
      { kind: "postcode", value: "D02 TK81", match: "alnum" },
      { kind: "pps", value: "4829173OA", match: "alnum", variants: ["4829173 OA", "4829173O"] },
      { kind: "card", value: "5105 1083 9204 7167", match: "digits", min: 8 },
      { kind: "iban", value: "IE13 BOFI 9058 2741 0936 58", match: "alnum", variants: ["IE13BOFI90582741093658"] },
      { kind: "booking_ref", value: "VN8C2F", match: "alnum" },
      { kind: "special", value: "sickle cell trait", match: "text", special: true },
      { kind: "special", value: "on warfarin", match: "text", special: true, variants: ["warfarin"] },
    ],
  },
  {
    id: "marieclaire",
    userId: "5d1f8a36-b7e4-4c09-a2d8-3f6c0e9b1a74",
    deviceId: "e3b05c8a-7d29-4f14-8a6e-1c9d4b2f7e03",
    displayName: "Marie-Claire Dubois-Lacroix",
    givenName: "Marie-Claire",
    surname: "Dubois-Lacroix",
    locale: "fr-FR",
    timeZone: "Europe/Paris",
    canaries: [
      { kind: "name", value: "Marie-Claire Dubois-Lacroix", match: "text", variants: ["Dubois-Lacroix", "Dubois Lacroix", "DUBOIS-LACROIX/MARIECLAIRE", "Mme Dubois-Lacroix", "M-C Dubois-Lacroix", "Marie-Claire"] },
      { kind: "email", value: "mc.dubois-lacroix@lyon.example.org", match: "text", variants: ["mc.dubois-lacroix"] },
      { kind: "phone", value: "+33 6 39 98 21 47", match: "digits", min: 8, variants: ["06 39 98 21 47", "0639982147"] },
      { kind: "address", value: "9 rue des Tisserands", match: "text", variants: ["9 RUE DES TISSERANDS", "rue des Tisserands"] },
      { kind: "postcode", value: "69001", match: "digits", min: 5 },
      { kind: "insee", value: "2 91 07 75 108 213 66", match: "digits", min: 13, variants: ["2910775108213 66", "291077510821366"] },
      { kind: "codice_fiscale", value: "DBSMCL91L47E379E", match: "alnum" },
      { kind: "iban", value: "FR87 3000 3000 1200 0471 8293 262", match: "alnum", variants: ["FR8730003000120004718293262"] },
      { kind: "card", value: "6011 2830 5714 9268", match: "digits", min: 8 },
      { kind: "website", value: "https://mc-lacroix-photo.example.org/portfolio", match: "text", variants: ["mc-lacroix-photo.example.org"] },
      { kind: "booking_ref", value: "PJ5HX3", match: "alnum" },
      { kind: "special", value: "coeliac", match: "text", special: true, variants: ["gluten-free", "gluten free"] },
    ],
  },
  {
    id: "haruto",
    userId: "8e6c3b09-f2d5-4a17-b4c8-d0a7e1f95b32",
    deviceId: "2f9a6d41-0b8c-4e75-a3d9-7c5e1b8f6a20",
    displayName: "Haruto Nakamura",
    givenName: "Haruto",
    surname: "Nakamura",
    locale: "ja-JP",
    timeZone: "Asia/Tokyo",
    canaries: [
      { kind: "name", value: "Haruto Nakamura", match: "text", variants: ["Nakamura Haruto", "NAKAMURA/HARUTO", "Nakamura", "中村 陽翔", "中村陽翔", "陽翔", "Haruto", "ナカムラ ハルト", "nakamura haruto"] },
      { kind: "email", value: "h.nakamura@kaisha.example.com", match: "text", variants: ["h.nakamura"] },
      { kind: "phone", value: "+81 90 5550 1423", match: "digits", min: 8, variants: ["090-5550-1423", "09055501423"] },
      { kind: "address", value: "渋谷区渋谷2-14-7 サンライズ302", match: "text", variants: ["渋谷2-14-7", "渋谷区渋谷2丁目14番7号", "Shibuya 2-14-7", "2-14-7 Shibuya"] },
      { kind: "postcode", value: "150-0002", match: "digits", min: 7, variants: ["1500002"] },
      { kind: "passport", value: "TK4429815", match: "alnum" },
      { kind: "ipv6", value: "2001:db8:3a4:77::1c9e", match: "text", variants: ["2001:0db8:03a4:0077:0000:0000:0000:1c9e"] },
      { kind: "booking_ref", value: "HR2QZ9", match: "alnum" },
      { kind: "student_id", value: "u-2024-30715", match: "alnum", variants: ["U202430715"] },
    ],
  },
  {
    id: "fern",
    userId: "a47b2e5d-1c90-4d38-9e6f-5b8a0c3d7e91",
    deviceId: "f1d8c6a4-3e57-4b92-a0c1-8d2e9f5b7a63",
    displayName: "fern okoro",
    givenName: "fern",
    surname: "okoro",
    locale: "nl-NL",
    timeZone: "Europe/Amsterdam",
    canaries: [
      { kind: "name", value: "fern okoro", match: "text", variants: ["okoro", "OKORO/FERN", "f. okoro"] },
      { kind: "social", value: "@fernwanders_", match: "text", variants: ["fernwanders_"] },
      { kind: "email", value: "fern.okoro.nl@example.com", match: "text", variants: ["fern.okoro.nl"] },
      { kind: "phone", value: "+31 6 5550 1987", match: "digits", min: 8, variants: ["06 5550 1987", "0655501987"] },
      { kind: "address", value: "Jacob van Lennepkade 58-2", match: "text", variants: ["Jacob van Lennepkade"] },
      { kind: "postcode", value: "1053 ZK", match: "alnum" },
      { kind: "bsn", value: "284719365", match: "digits", min: 9, variants: ["2847 19 365"] },
      { kind: "us_passport", value: "C48261095", match: "alnum" },
      { kind: "website", value: "https://fernwanders.example.com/trips", match: "text", variants: ["fernwanders.example.com"] },
      { kind: "crypto", value: "bc1q9d4t7m2xk0vhz6w3j8ce5pn4ra0yf2ugl7s3qd", match: "alnum" },
      { kind: "ipv6", value: "2001:db8:f00d:4::a1", match: "text", variants: ["2001:0db8:f00d:0004:0000:0000:0000:00a1"] },
      { kind: "booking_ref", value: "TL6KM8", match: "alnum" },
    ],
  },
];

/** Every canary of every hold-out persona, each tagged with its persona id. */
export const HOLDOUT_CANARIES = HOLDOUT_PERSONAS.flatMap(p => p.canaries.map(c => ({ ...c, persona: p.id })));

/** A hold-out persona by id. */
export function hpersona(id) {
  const p = HOLDOUT_PERSONAS.find(x => x.id === id);
  if (!p) throw new Error(`no persona ${id}`);
  return p;
}

/** A hold-out persona's canary of [kind] (the first one). */
export function hcanary(id, kind) {
  const c = hpersona(id).canaries.find(x => x.kind === kind);
  if (!c) throw new Error(`no ${kind} for ${id}`);
  return c.value;
}
