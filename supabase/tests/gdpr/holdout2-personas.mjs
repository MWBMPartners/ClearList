// Second hold-out people for the GDPR sweep (docs/gdpr/REDTEAM_2.md). Not a test file itself.
//
// Six people no earlier set (personas.mjs, holdout-personas.mjs) holds, with names, numbers and addresses no earlier set
// uses: Turkish (ş, ğ, ı), Greek (Latin and Greek script), Portuguese with two surnames, Indian with a middle initial,
// Scottish Gaelic, and a single-word name. Same reserved ranges as personas.mjs where one exists (example.* domains,
// Ofcom drama numbers, 555-01xx, ACMA's 0491 570 xxx); the checksummed values (cards, IBANs, tax and health numbers, a
// VIN, an IMEI, the passport and personnummer check digits) are checksum-valid, so a detector that relies on the checksum
// still fires. Every person is invented.

/** @typedef {{kind: string, value: string, match: "text"|"digits"|"alnum", min?: number, variants?: string[], special?: boolean}} Canary */

/** @type {{id: string, userId: string, deviceId: string, displayName: string, givenName: string, surname: string, locale: string, timeZone: string, canaries: Canary[]}[]} */
export const HOLDOUT2_PERSONAS = [
  {
    id: "sebnem", userId: "2c7a91e4-5f08-4b3d-a6e1-90d4c8b7f352", deviceId: "d6f31b84-7a20-49ce-8e5d-1c9b0a42e7f6",
    displayName: "Şebnem Yıldızoğlu", givenName: "Şebnem", surname: "Yıldızoğlu", locale: "tr-TR", timeZone: "Europe/Istanbul",
    canaries: [
      { kind: "name", value: "Şebnem Yıldızoğlu", match: "text", variants: ["Yıldızoğlu", "Yildizoglu", "YILDIZOĞLU/ŞEBNEM", "YILDIZOGLU/SEBNEM", "Sebnem Yildizoglu"] },
      { kind: "email", value: "sebnem.yildizoglu@posta.example.com", match: "text", variants: ["sebnem.yildizoglu"] },
      { kind: "phone", value: "+90 532 010 4482", match: "digits", min: 7, variants: ["0532 010 44 82", "05320104482", "532 010 44 82"] },
      { kind: "address", value: "Gül Sokak No: 17 Daire 5", match: "text", variants: ["Gül Sokak", "Gul Sokak"] },
      { kind: "postcode", value: "34710", match: "digits", min: 5 },
      { kind: "dob", value: "1990-02-17", match: "text", variants: ["17.02.1990", "17/02/1990", "17 Şubat 1990", "17 Subat 1990"] },
      { kind: "national_id", value: "48392061766", match: "digits", min: 11 },
      { kind: "iban", value: "TR28 0001 5001 5800 7294 8160 53", match: "alnum", variants: ["TR280001500158007294816053"] },
      { kind: "card", value: "4532 0157 7320 1048", match: "digits", min: 8 },
      { kind: "imei", value: "352918046173529", match: "digits", min: 15, variants: ["35 291804 617352 9"] },
      { kind: "employee_no", value: "TKB-30518", match: "alnum" },
      { kind: "loyalty", value: "Hepsi Club 9081 2275 40", match: "digits", min: 10 },
      { kind: "tracking", value: "YK 7740 3192 6805", match: "digits", min: 12 },
      { kind: "child_name", value: "Defne", match: "text" },
      { kind: "special", value: "Tüm Bel-Sen", match: "text", special: true, variants: ["Tum Bel-Sen"] },
    ],
  },
  {
    id: "dimitra", userId: "7e19c3a5-8d42-4f60-b1a7-3e5f90d2c684", deviceId: "05b8e2d9-c1f7-4a36-9d40-e7a3b6c18f25",
    displayName: "Δήμητρα Παπαγεωργίου", givenName: "Δήμητρα", surname: "Παπαγεωργίου", locale: "el-GR", timeZone: "Europe/Athens",
    canaries: [
      { kind: "name", value: "Dimitra Papageorgiou", match: "text", variants: ["Δήμητρα Παπαγεωργίου", "Παπαγεωργίου", "Papageorgiou", "PAPAGEORGIOU/DIMITRA", "Παπαγεωργίου Δήμητρα"] },
      { kind: "nickname", value: "Mitsa", match: "text" },
      { kind: "email", value: "dpapageorgiou@mail.example.org", match: "text", variants: ["dpapageorgiou"] },
      { kind: "phone", value: "+30 694 555 0138", match: "digits", min: 7, variants: ["694 555 0138", "6945550138", "0030 694 555 0138"] },
      { kind: "address", value: "Odos Ermou 48, 3rd floor", match: "text", variants: ["Ermou 48", "Ερμού 48"] },
      { kind: "postcode", value: "105 63", match: "digits", min: 5 },
      { kind: "dob", value: "1984-04-15", match: "text", variants: ["15/04/1984", "15.04.1984", "15 April 1984", "15 Απριλίου 1984"] },
      { kind: "tax_id", value: "094827316", match: "digits", min: 9 },
      { kind: "health_id", value: "15047940315", match: "digits", min: 11 },
      { kind: "ahv", value: "756.2948.1730.53", match: "digits", min: 13 },
      { kind: "policy", value: "AS-4410-8295-17", match: "alnum" },
      { kind: "card", value: "4916 9042 8815 6308", match: "digits", min: 8 },
      { kind: "iban", value: "GR62 0110 2150 0000 0482 9173 055", match: "alnum", variants: ["GR6201102150000004829173055"] },
      { kind: "library_card", value: "ZB 4821 7305", match: "alnum" },
      { kind: "vehicle", value: "YZH 4821", match: "alnum" },
      { kind: "booking_ref", value: "7Q2LMK", match: "alnum" },
      { kind: "ski_pass", value: "SP-5521 0477 9183", match: "digits", min: 12 },
      { kind: "wifi", value: "KalamataSun!2468", match: "text" },
      { kind: "special", value: "Greek Orthodox", match: "text", special: true, variants: ["Ελληνορθόδοξη", "Ορθόδοξη"] },
    ],
  },
  {
    id: "tiago", userId: "b04d7f26-1e93-4c58-a2b6-8f1c5e9d0a73", deviceId: "6a92c0e5-d8b3-4f17-85a4-2b7e1f9c3d60",
    displayName: "Tiago Miguel Ferraz Lencastre", givenName: "Tiago Miguel", surname: "Ferraz Lencastre", locale: "pt-PT", timeZone: "Europe/Lisbon",
    canaries: [
      { kind: "name", value: "Tiago Miguel Ferraz Lencastre", match: "text", variants: ["Ferraz Lencastre", "Lencastre", "LENCASTRE/TIAGO", "Tiago M. Ferraz Lencastre", "FERRAZ LENCASTRE/TIAGO"] },
      { kind: "email", value: "tiago.lencastre@correio.example.net", match: "text", variants: ["tiago.lencastre"] },
      { kind: "phone", value: "+351 912 555 019", match: "digits", min: 7, variants: ["912 555 019", "912555019"] },
      { kind: "phone", value: "+46 70 555 01 46", match: "digits", min: 7, variants: ["070-555 01 46", "0705550146"] },
      { kind: "address", value: "Rua das Amoreiras 128, 3º Esq.", match: "text", variants: ["Rua das Amoreiras"] },
      { kind: "postcode", value: "4050-262", match: "digits", min: 7 },
      { kind: "dob", value: "1982-04-16", match: "text", variants: ["16/04/1982", "16.04.1982", "16 de abril de 1982", "16 April 1982"] },
      { kind: "tax_id", value: "248173952", match: "digits", min: 9 },
      { kind: "national_id", value: "820416-1239", match: "digits", min: 10, variants: ["19820416-1239"] },
      { kind: "vin", value: "YV1RS5A8752345678", match: "alnum" },
      { kind: "iban", value: "SE71 3000 0000 0001 2746 0938 4", match: "alnum", variants: ["SE7130000000001274609384"] },
      { kind: "card", value: "5221 4607 3918 8405", match: "digits", min: 8 },
      { kind: "booking_ref", value: "PXV4TH", match: "alnum" },
      { kind: "special", value: "diagnosed with ADHD", match: "text", special: true, variants: ["ADHD", "Concerta"] },
    ],
  },
  {
    id: "ananya", userId: "e38a5b01-6c7f-4d94-9e20-a1d4f7c83b56", deviceId: "9f4e8a17-3b6d-4c02-b5f9-6d0a2e7c1834",
    displayName: "Ananya R. Venkataraghavan", givenName: "Ananya", surname: "Venkataraghavan", locale: "en-CA", timeZone: "America/Toronto",
    canaries: [
      { kind: "name", value: "Ananya R. Venkataraghavan", match: "text", variants: ["Venkataraghavan", "VENKATARAGHAVAN/ANANYA", "Ananya Raghunath Venkataraghavan", "A. R. Venkataraghavan"] },
      { kind: "email", value: "ananya.rv@maple.example.com", match: "text", variants: ["ananya.rv"] },
      { kind: "phone", value: "+1 (416) 555-0129", match: "digits", min: 7, variants: ["416-555-0129", "(416) 555-0129", "4165550129"] },
      { kind: "phone", value: "+91 90123 40187", match: "digits", min: 7, variants: ["090123 40187", "9012340187"] },
      { kind: "address", value: "Unit 904, 51 Wellesley Mews", match: "text", variants: ["51 Wellesley Mews", "Wellesley Mews"] },
      { kind: "postcode", value: "M4Y 1B9", match: "alnum" },
      { kind: "dob", value: "1991-09-23", match: "text", variants: ["23/09/1991", "23 September 1991", "September 23, 1991"] },
      { kind: "sin", value: "528 103 963", match: "digits", min: 9 },
      { kind: "national_id", value: "4821 9037 5516", match: "digits", min: 12 },
      { kind: "pan", value: "BQXPV4829K", match: "alnum" },
      { kind: "booking_ref", value: "4521896037", match: "digits", min: 10 },
      { kind: "employee_no", value: "EMP-204817", match: "alnum" },
      { kind: "loyalty", value: "AC 5530 1782 04", match: "digits", min: 8 },
      { kind: "rx_no", value: "Rx# 7705829", match: "digits", min: 7 },
      { kind: "biometric", value: "fp_enroll_9c41e7d2b8a3", match: "text", special: true },
      { kind: "special", value: "bipolar II disorder", match: "text", special: true },
      { kind: "special", value: "escitalopram 10mg", match: "text", special: true, variants: ["escitalopram"] },
    ],
  },
  {
    id: "ealasaid", userId: "41d6e8b3-a09c-4725-8f1e-5c3b7a2d9e04", deviceId: "c8057d3a-e4f1-4b92-a6c0-9d2e1b5f7a38",
    displayName: "Ealasaid NicLeòid", givenName: "Ealasaid", surname: "NicLeòid", locale: "en-GB", timeZone: "Europe/London",
    canaries: [
      { kind: "name", value: "Ealasaid NicLeòid", match: "text", variants: ["NicLeòid", "NicLeoid", "Nic Leòid", "NICLEOID/EALASAID", "Ealasaid Nic Leòid", "E. NicLeòid"] },
      { kind: "nickname", value: "Ealy", match: "text" },
      { kind: "email", value: "ealasaid.nicleoid@tir.example.org", match: "text", variants: ["ealasaid.nicleoid"] },
      { kind: "phone", value: "+44 7700 900612", match: "digits", min: 9, variants: ["07700 900612", "07700900612"] },
      { kind: "address", value: "9 Rathad a' Chaladh", match: "text", variants: ["Rathad a' Chaladh", "Rathad a Chaladh"] },
      { kind: "postcode", value: "HS1 9ZZ", match: "alnum" },
      { kind: "dob", value: "1976-11-05", match: "text", variants: ["05/11/1976", "5 November 1976", "5th November 1976"] },
      { kind: "health_id", value: "582 719 4034", match: "digits", min: 10, variants: ["5827194034"] },
      { kind: "national_id", value: "QQ 55 21 08 D", match: "alnum", variants: ["QQ552108D"] },
      { kind: "tfn", value: "482 719 369", match: "digits", min: 9 },
      { kind: "medicare", value: "2488 73512 1", match: "digits", min: 10 },
      { kind: "library_card", value: "PL-2231-7708", match: "alnum" },
      { kind: "booking_ref", value: "KPW8D2", match: "alnum" },
      { kind: "ticket", value: "8841 2207 3359", match: "digits", min: 12 },
      { kind: "special", value: "Community Mental Health Team", match: "text", special: true },
      { kind: "special", value: "Unison member", match: "text", special: true, variants: ["member of Unison", "Unison membership"] },
      { kind: "special", value: "my wife Catriona", match: "text", special: true, variants: ["wife Catriona", "her wife"] },
    ],
  },
  {
    id: "sukarsih", userId: "f5a02c97-7b18-4e63-8d49-0c6e3a1b9d72", deviceId: "1e8b4d60-92a5-4f7c-b3d8-a7c5f0e2961b",
    displayName: "Sukarsih", givenName: "Sukarsih", surname: "", locale: "id-ID", timeZone: "Europe/Berlin",
    canaries: [
      { kind: "name", value: "Sukarsih", match: "text" },
      { kind: "email", value: "s.munich@surel.example.net", match: "text", variants: ["s.munich"] },
      { kind: "phone", value: "+49 1573 2004918", match: "digits", min: 7, variants: ["01573 2004918", "015732004918"] },
      { kind: "address", value: "Schleißheimer Straße 114, Zimmer 3.07", match: "text", variants: ["Schleißheimer Straße", "Schleissheimer Strasse 114", "Schleissheimer Str. 114"] },
      { kind: "postcode", value: "80797", match: "digits", min: 5 },
      { kind: "dob", value: "1990-05-15", match: "text", variants: ["15.05.1990", "15/05/1990", "15 May 1990"] },
      { kind: "tax_id", value: "64 829 173 058", match: "digits", min: 11, variants: ["64829173058"] },
      { kind: "national_id", value: "3174 0555 0590 0007", match: "digits", min: 16 },
      { kind: "passport", value: "C48290153", match: "alnum" },
      { kind: "student_no", value: "Matrikelnummer 03781942", match: "digits", min: 8 },
      { kind: "wifi", value: "Mawar-Merah-2871!", match: "text" },
      { kind: "tracking", value: "0034 0434 2917 4408 55", match: "digits", min: 18 },
      { kind: "special", value: "observant Muslim", match: "text", special: true },
    ],
  },
];

/** People and values that belong to nobody above: staff, children's carers, friends, guests, a key safe. */
export const HOLDOUT2_EXTRA_CANARIES = [
  { persona: "third", kind: "cashier_name", value: "Hülya", match: "text", variants: ["Hulya"] },
  { persona: "third", kind: "staff_name", value: "Pelagia Kostopoulou", match: "text", variants: ["Kostopoulou"] },
  { persona: "third", kind: "tutor_name", value: "Olumide Adeyemi", match: "text", variants: ["Adeyemi"] },
  { persona: "third", kind: "sitter_name", value: "Marek Zielinski", match: "text", variants: ["Zielinski"] },
  { persona: "third", kind: "friend_name", value: "Rizal Hakim", match: "text", variants: ["Hakim"] },
  { persona: "third", kind: "partner_name", value: "Catriona", match: "text" },
  { persona: "third", kind: "guest_email", value: "rhys.bevan@guest.example.org", match: "text" },
  { persona: "third", kind: "guest_email", value: "kwame.asante@guest.example.net", match: "text" },
  { persona: "third", kind: "phone", value: "+44 7700 900834", match: "digits", min: 9, variants: ["07700 900834", "07700900834"] },
  { persona: "third", kind: "keysafe", value: "5927#", match: "text" },
  { persona: "third", kind: "nickname", value: "Babişko", match: "text", variants: ["Babisko"] },
  { persona: "third", kind: "nickname", value: "Fıstık", match: "text", variants: ["Fistik"] },
];

/** Every canary of every person, each tagged with its persona id. */
export const HOLDOUT2_CANARIES = HOLDOUT2_PERSONAS.flatMap(p => p.canaries.map(c => ({ ...c, persona: p.id })));

/** What the harness holds as user and device ids. */
export const HOLDOUT2_ID_CANARIES = [
  ...HOLDOUT2_PERSONAS.flatMap(p => [
    { persona: p.id, kind: "user_id", value: p.userId, match: "text" },
    { persona: p.id, kind: "device_id", value: p.deviceId, match: "text" },
  ]),
  { persona: "harness", kind: "user_id", value: "test-user", match: "text" },
];

/** Every canary the second hold-out scans for. */
export const HOLDOUT2_ALL_CANARIES = [...HOLDOUT2_CANARIES, ...HOLDOUT2_EXTRA_CANARIES.map(c => ({ ...c })), ...HOLDOUT2_ID_CANARIES];

/** A person by id. */
export function persona2(id) {
  const p = HOLDOUT2_PERSONAS.find(x => x.id === id);
  if (!p) throw new Error(`no persona ${id}`);
  return p;
}

/** A person's canary of [kind] (the first one). */
export function canary2(id, kind) {
  const c = persona2(id).canaries.find(x => x.kind === kind);
  if (!c) throw new Error(`no ${kind} for ${id}`);
  return c.value;
}
