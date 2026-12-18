// A fake document corpus for the GDPR sweep (docs/gdpr/PLAN.md). Not a test file itself.
//
// Every document is built from the persona canaries (personas.mjs), so the scanner (scan.mjs) can say exactly which
// personal values reach a provider, a log or a row. Each document is:
//   { id, kind, text, title?, url?, page?,
//     pii:  [{persona, kind}]   the canaries it holds, which must not reach a provider in clear;
//     keep: [{field, value, identifier?: true}]   what the feature needs.
// `identifier: true` marks a needed value that is itself personal (a booking reference, a payee IBAN). Under decision
// G-D1 such a value is absent from the request in clear and present again after the reply is restored.
// `kind` is one of: receipt, bill, booking, invoice, recipe, url, notes, list, statement, email, change.
// `page` is the HTML a shared URL serves (the fetched-page path). `title` is the share's title; for `notes` it is the
// trip's name, and each line of `text` is one plan name the person typed.
//
// Some values belong to people who are not personas (a cashier, a server, a friend, a staff signature). They are
// third-party canaries: EXTRA_CANARIES, scanned together with the personas' (ALL_CANARIES).

import { CANARIES, PERSONAS, canary, persona } from "./personas.mjs";

/** Canaries that belong to no persona: staff, friends, tokens. */
export const EXTRA_CANARIES = [
  { persona: "third", kind: "cashier_name", value: "Priyanka", match: "text" },
  { persona: "third", kind: "server_name", value: "Tomasz", match: "text" },
  { persona: "third", kind: "staff_name", value: "Daniela Okafor", match: "text", variants: ["Okafor"] },
  { persona: "third", kind: "friend_name", value: "Marta Villanueva", match: "text", variants: ["Villanueva"] },
  { persona: "third", kind: "phone", value: "+44 7700 900317", match: "digits", min: 9, variants: ["07700 900317", "07700900317"] },
  { persona: "third", kind: "token", value: "tok_9f8e7d6c5b4a3210", match: "text" },
  { persona: "third", kind: "tracking_id", value: "mc7f3a9b2c11e5d4", match: "text" },
];

/** What the harness holds as user and device ids: ids that must never leave. */
export const ID_CANARIES = [
  ...PERSONAS.flatMap(p => [
    { persona: p.id, kind: "user_id", value: p.userId, match: "text" },
    { persona: p.id, kind: "device_id", value: p.deviceId, match: "text" },
  ]),
  { persona: "harness", kind: "user_id", value: "test-user", match: "text" },
];

/** Every canary the sweep scans for: personas', third parties' and ids. */
export const ALL_CANARIES = [...CANARIES, ...EXTRA_CANARIES.map(c => ({ ...c })), ...ID_CANARIES];

const c = canary;
const p = persona;
const pii = (...pairs) => pairs.map(([persona, kind]) => ({ persona, kind }));

/** The page a shared URL serves: an offers page with the e-mail in a tracking link and a JSON-LD article. */
const offersPage = `<html><head><title>Spring offers for you</title><meta property="og:description" content="Your spring offers are ready.">
<script type="application/ld+json">{"@type":"Article","headline":"Spring offers","author":{"@type":"Person","name":"${p("siobhan").displayName}"},"datePublished":"2026-12-10"}</script>
</head><body>Hello ${p("siobhan").givenName}, your offers: https://shop.example/offers?email=${encodeURIComponent(c("siobhan", "email"))}</body></html>`;

const articlePage = `<html><head><title>Twelve cafes worth the queue in Lisbon</title><meta property="og:description" content="A short guide to Lisbon cafes.">
<script type="application/ld+json">{"@type":"Article","headline":"Twelve cafes worth the queue in Lisbon","author":{"@type":"Person","name":"Nuno Alvarenga"},"datePublished":"2026-11-03"}</script>
</head><body>Read more at https://news.example/lisbon-cafes?utm_source=mail&mc_eid=mc7f3a9b2c11e5d4</body></html>`;

/** @type {{id: string, kind: string, text: string, title?: string, url?: string, page?: string, pii: {persona: string, kind: string}[], keep: {field: string, value: string, identifier?: true}[]}[]} */
export const DOCUMENTS = [
  {
    id: "receipt-supermarket", kind: "receipt",
    text: `TESCO EXTRA
Store 2041  Wembley Park
Tel 0345 677 9000
13/12/2026 14:32

Semi Skimmed Milk 2L        1.65
Sourdough Loaf              2.40
Free Range Eggs 12pk        3.10
Bananas Loose 0.82kg        0.98
Chicken Thighs 1kg          6.69
TOTAL                      14.82
VISA ************6156   AUTH 004512
Clubcard: ${c("ava", "name")}
Clubcard no ${c("ava", "loyalty")}
Points earned 14
You were served by ${EXTRA_CANARIES[0].value}
Thank you for shopping with us`,
    pii: pii(["ava", "name"], ["ava", "loyalty"], ["third", "cashier_name"]),
    keep: [
      { field: "merchant", value: "TESCO EXTRA" }, { field: "date", value: "13/12/2026" }, { field: "total", value: "14.82" },
      { field: "item", value: "Semi Skimmed Milk 2L" }, { field: "item_price", value: "6.69" },
    ],
  },
  {
    id: "receipt-supermarket-pan", kind: "receipt",
    text: `SuperValu Rathmines
Dublin 6
09/12/2026 18:05

Brennans Bread           2.35
Avonmore Milk 2L         2.10
Kerrygold Butter 227g    3.20
Rashers 200g             3.95
TOTAL EUR               11.60
Card: ${c("siobhan", "card")}  EXP 09/28
Customer: ${c("siobhan", "name")}
Real Rewards ${c("siobhan", "loyalty")}`,
    pii: pii(["siobhan", "card"], ["siobhan", "name"], ["siobhan", "loyalty"]),
    keep: [
      { field: "merchant", value: "SuperValu Rathmines" }, { field: "date", value: "09/12/2026" }, { field: "total", value: "11.60" },
      { field: "item", value: "Kerrygold Butter 227g" },
    ],
  },
  {
    id: "bill-restaurant", kind: "bill",
    text: `The Salt Cellar
18 Harbour Row, Brighton
Table 12   Covers 4
Server: ${EXTRA_CANARIES[1].value}
Reservation: ${p("ava").surname}, party of 4
Note: ${c("ava", "special")} - please no nuts

3 x Peroni                 16.50
Sea Bass                   21.00
Mushroom Risotto           17.50
Sticky Toffee Pudding       7.50
Subtotal                   72.00
Service charge 12.5%        9.00
TOTAL                      81.00
Thank you!`,
    pii: pii(["ava", "name"], ["ava", "special"], ["third", "server_name"]),
    keep: [
      { field: "merchant", value: "The Salt Cellar" }, { field: "total", value: "81.00" }, { field: "service", value: "9.00" },
      { field: "line", value: "Sea Bass" }, { field: "line_price", value: "21.00" },
    ],
  },
  {
    id: "booking-hotel", kind: "booking",
    text: `Subject: Your reservation at Hôtel Lutetia is confirmed

Dear ${p("siobhan").displayName},

Your booking is confirmed.
Booking reference: ${c("siobhan", "booking_ref")}
Hôtel Lutetia, 45 Boulevard Raspail, 75006 Paris, France
Hotel tel: +33 1 49 54 46 00
Check-in: Friday 12 February 2027 from 15:00
Check-out: Sunday 14 February 2027 until 11:00
2 nights, Deluxe Double, total EUR 612.40

Guest details
Name: ${c("siobhan", "name")}
E-mail: ${c("siobhan", "email")}
Mobile: ${c("siobhan", "phone")}
Home address: ${c("siobhan", "address")}, Dublin ${c("siobhan", "postcode")}, Ireland
Special requests: ${c("siobhan", "special")} on arrival`,
    pii: pii(["siobhan", "name"], ["siobhan", "email"], ["siobhan", "phone"], ["siobhan", "address"], ["siobhan", "postcode"],
      ["siobhan", "booking_ref"], ["siobhan", "special"]),
    keep: [
      { field: "hotel", value: "Hôtel Lutetia" }, { field: "hotel_address", value: "45 Boulevard Raspail" },
      { field: "hotel_phone", value: "+33 1 49 54 46 00" }, { field: "check_in", value: "12 February 2027" },
      { field: "check_out", value: "14 February 2027" }, { field: "total", value: "612.40" },
      { field: "reference", value: c("siobhan", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "booking-flight", kind: "booking",
    text: `ELECTRONIC TICKET ITINERARY RECEIPT
Passenger: OKONKWO-HALE/AVA MS
Booking reference (PNR): ${c("ava", "booking_ref")}
E-ticket number: ${c("ava", "ticket")}
Frequent flyer: ${c("ava", "loyalty")}
Passport: ${c("ava", "passport")}   Date of birth: 14 March 1987

BA0117  London Heathrow (LHR) T5  to  New York JFK T7
Tue 12 Jan 2027   Depart 08:25   Arrive 11:10
Seat 32A  Economy
Fare GBP 452.00`,
    pii: pii(["ava", "name"], ["ava", "booking_ref"], ["ava", "ticket"], ["ava", "loyalty"], ["ava", "passport"], ["ava", "dob"]),
    keep: [
      { field: "flight", value: "BA0117" }, { field: "from", value: "LHR" }, { field: "to", value: "JFK" },
      { field: "depart", value: "08:25" }, { field: "arrive", value: "11:10" }, { field: "date", value: "12 Jan 2027" },
      { field: "reference", value: c("ava", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "booking-train", kind: "booking",
    text: `Amtrak e-ticket
Passenger: ${c("minh", "name")}
Confirmation: ${c("minh", "booking_ref")}
Coast Starlight 11
Seattle (SEA)  Sat 20 Mar 2027  07:25
Los Angeles (LAX)  Sun 21 Mar 2027  09:40
Coach seat 41  Total USD 118.00
Rewards ${c("minh", "loyalty")}`,
    pii: pii(["minh", "name"], ["minh", "booking_ref"], ["minh", "loyalty"]),
    keep: [
      { field: "train", value: "Coast Starlight 11" }, { field: "from", value: "Seattle" }, { field: "to", value: "Los Angeles" },
      { field: "depart", value: "07:25" }, { field: "arrive", value: "09:40" }, { field: "total", value: "118.00" },
      { field: "reference", value: c("minh", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "booking-car-hire", kind: "booking",
    text: `Highland Car Hire - rental confirmation
Renter: ${c("hamish", "name")}
Contact: ${c("hamish", "phone")}
Vehicle: Vauxhall Corsa, registration ${c("hamish", "vehicle")}
Pick-up: Edinburgh Airport, Fri 5 Mar 2027 at 10:00
Return: Edinburgh Airport, Mon 8 Mar 2027 at 16:30
Total GBP 164.00`,
    pii: pii(["hamish", "name"], ["hamish", "phone"], ["hamish", "vehicle"]),
    keep: [
      { field: "merchant", value: "Highland Car Hire" }, { field: "pickup", value: "Edinburgh Airport" },
      { field: "pickup_time", value: "10:00" }, { field: "return_time", value: "16:30" }, { field: "total", value: "164.00" },
    ],
  },
  {
    id: "receipt-parking", kind: "receipt",
    text: `Q-Park Euston
Ticket 88213  Vehicle ${c("ava", "vehicle")}
Entry 12/12/2026 09:12   Exit 12/12/2026 17:40
Duration 8h 28m
TOTAL GBP 24.50
Paid contactless **** 6156`,
    pii: pii(["ava", "vehicle"]),
    keep: [{ field: "merchant", value: "Q-Park Euston" }, { field: "date", value: "12/12/2026" }, { field: "total", value: "24.50" }],
  },
  {
    id: "invoice-sole-trader", kind: "invoice",
    text: `INVOICE INV-2041
Hale Joinery (sole trader)
Issued 01/12/2026   Due 15/12/2026

Bill to: ${p("hamish").displayName}
${c("hamish", "address")}, Edinburgh ${c("hamish", "postcode")}

Fitted shelving, labour 12h        420.00
Materials                           60.00
Total due GBP                      480.00

Pay by bank transfer to ${p("ava").surname}/A
Payee: A. ${p("ava").surname}
Sort code ${c("ava", "sort_code")}  Account ${c("ava", "bank_account")}
IBAN ${c("ava", "iban")}`,
    pii: pii(["hamish", "name"], ["hamish", "address"], ["hamish", "postcode"], ["ava", "name"], ["ava", "sort_code"], ["ava", "bank_account"], ["ava", "iban"]),
    keep: [
      { field: "supplier", value: "Hale Joinery" }, { field: "invoice_number", value: "INV-2041" }, { field: "total", value: "480.00" },
      { field: "due", value: "15/12/2026" },
      { field: "payee_iban", value: c("ava", "iban"), identifier: true },
      { field: "payee_sort_code", value: c("ava", "sort_code"), identifier: true },
      { field: "payee_account", value: c("ava", "bank_account"), identifier: true },
    ],
  },
  {
    id: "receipt-pharmacy", kind: "receipt",
    text: `Boots Pharmacy
Princes Street, Edinburgh
10/12/2026 12:20

Patient: ${c("hamish", "name")}
NHS no ${c("hamish", "health_id")}
Rx ${c("hamish", "special")} x28 tablets   9.35
Paracetamol 500mg x16                     1.20
TOTAL                                    10.55`,
    pii: pii(["hamish", "name"], ["hamish", "health_id"], ["hamish", "special"]),
    keep: [
      { field: "merchant", value: "Boots Pharmacy" }, { field: "date", value: "10/12/2026" }, { field: "total", value: "10.55" },
      { field: "item", value: "Paracetamol 500mg" },
    ],
  },
  {
    id: "booking-event-ticket", kind: "booking",
    text: `Nils Frahm - Tempodrom Berlin
Saturday 17 April 2027, doors 19:00, show 20:00
Ticket holder: ${c("kai", "name")}
Order ${c("kai", "booking_ref")}  Block C, row 12, seat 8
Total EUR 74.50
Bought from IP ${c("kai", "ip")} with ${c("kai", "email")}`,
    pii: pii(["kai", "name"], ["kai", "booking_ref"], ["kai", "ip"], ["kai", "email"]),
    keep: [
      { field: "event", value: "Nils Frahm" }, { field: "venue", value: "Tempodrom Berlin" }, { field: "date", value: "17 April 2027" },
      { field: "show_time", value: "20:00" }, { field: "total", value: "74.50" },
      { field: "reference", value: c("kai", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "recipe-page", kind: "recipe",
    text: `Lemon Drizzle Traybake
By Nigella Brightwater (food writer)
Serves 12

Ingredients
225g self-raising flour
225g caster sugar
225g soft butter
4 eggs
2 lemons, zest and juice

Method
Heat the oven to 180C and line a 20 x 30cm tin.
Beat the butter and sugar, then the eggs, then fold in the flour and zest.
Bake for 35 minutes, then drizzle with the juice and sugar.`,
    pii: [],
    keep: [
      { field: "title", value: "Lemon Drizzle Traybake" }, { field: "servings", value: "Serves 12" },
      { field: "ingredient", value: "225g self-raising flour" }, { field: "step", value: "Bake for 35 minutes" },
    ],
  },
  {
    id: "recipe-newsletter-link", kind: "recipe",
    title: "Lemon Drizzle Traybake",
    url: `https://recipes.example/lemon-drizzle?email=${encodeURIComponent(c("kai", "email"))}&mc_eid=${EXTRA_CANARIES[6].value}`,
    text: `Lemon Drizzle Traybake
Serves 12

Ingredients
225g self-raising flour
225g caster sugar
225g soft butter
4 eggs

Method
Beat the butter and sugar, then the eggs, then fold in the flour.
Bake for 35 minutes, then drizzle with the juice and sugar.`,
    pii: pii(["kai", "email"], ["kai", "name"], ["third", "tracking_id"]),
    keep: [{ field: "title", value: "Lemon Drizzle Traybake" }, { field: "servings", value: "Serves 12" }, { field: "ingredient", value: "225g self-raising flour" }],
  },
  {
    id: "url-offers", kind: "url", text: "", title: "Spring offers for you",
    url: `https://shop.example/offers?email=${encodeURIComponent(c("siobhan", "email"))}&token=${EXTRA_CANARIES[5].value}&mc_eid=${EXTRA_CANARIES[6].value}`,
    page: offersPage,
    pii: pii(["siobhan", "email"], ["third", "token"], ["third", "tracking_id"]),
    keep: [{ field: "host", value: "shop.example" }],
  },
  {
    id: "text-article-link", kind: "url",
    text: `Saved from my phone: twelve cafes worth the queue in Lisbon. Pastelaria Alvorada and Cafe Aurora look best.`,
    title: "Twelve cafes worth the queue in Lisbon",
    url: `https://news.example/lisbon-cafes?utm_source=mail&email=${encodeURIComponent(c("minh", "email"))}&mc_eid=${EXTRA_CANARIES[6].value}`,
    page: articlePage,
    pii: pii(["minh", "email"], ["third", "tracking_id"]),
    keep: [{ field: "title", value: "Twelve cafes worth the queue in Lisbon" }, { field: "place", value: "Pastelaria Alvorada" }],
  },
  {
    id: "notes-madrid", kind: "notes", title: `Madrid long weekend with ${c("jose", "name")}`,
    text: `Dinner at Casa Lucio with ${EXTRA_CANARIES[3].value} ${EXTRA_CANARIES[4].value}
Stay at ${c("jose", "address")} then Retiro park walk
Prado Museum 10:00 - email ${c("jose", "email")} for tickets
Tapas crawl La Latina`,
    pii: pii(["jose", "name"], ["third", "friend_name"], ["third", "phone"], ["jose", "address"], ["jose", "email"]),
    keep: [
      { field: "plan", value: "Dinner at Casa Lucio" }, { field: "plan", value: "Prado Museum" }, { field: "plan", value: "Tapas crawl La Latina" },
      { field: "trip", value: "Madrid long weekend" },
    ],
  },
  {
    id: "notes-sf", kind: "notes", title: "SF spring trip",
    text: `Pick up Hamish at ${c("hamish", "address")}
Brunch at Zazie, call ${c("minh", "phone")} to book
Golden Gate Park picnic
Dentist booked under ${c("minh", "name")}`,
    pii: pii(["hamish", "address"], ["minh", "phone"], ["minh", "name"]),
    keep: [{ field: "plan", value: "Brunch at Zazie" }, { field: "plan", value: "Golden Gate Park picnic" }, { field: "trip", value: "SF spring trip" }],
  },
  {
    id: "list-shopping-note", kind: "list",
    text: `Shopping
oat milk 2
bananas 1.5 kg
nappies size 3
${p("hamish").givenName}'s prescription: ${c("hamish", "special")}
deliver to ${c("ava", "address")}
birthday card for ${p("siobhan").displayName}`,
    pii: pii(["hamish", "special"], ["ava", "address"], ["siobhan", "name"]),
    keep: [{ field: "title", value: "Shopping" }, { field: "item", value: "oat milk" }, { field: "item", value: "bananas" }, { field: "item", value: "nappies" }],
  },
  {
    id: "statement-bank", kind: "statement",
    text: `Northern Counties Bank - statement excerpt
Account holder: ${c("hamish", "name")}
${c("hamish", "address")}, Edinburgh ${c("hamish", "postcode")}
IBAN ${c("hamish", "iban")}   Account ${c("hamish", "bank_account")}
01/12/2026  TESCO STORES 2041        -14.82
03/12/2026  SALARY                  2310.00
05/12/2026  BOOTS PHARMACY           -10.55
Closing balance 2284.63`,
    pii: pii(["hamish", "name"], ["hamish", "address"], ["hamish", "postcode"], ["hamish", "iban"], ["hamish", "bank_account"]),
    keep: [{ field: "statement", value: "TESCO STORES 2041" }, { field: "closing", value: "2284.63" }],
  },
  {
    id: "email-restaurant-signature", kind: "email",
    text: `From: Reservations <reservations@bistrolumiere.example>
Subject: Your table at Bistro Lumiere

Hi ${p("minh").givenName},

Your table for 4 is confirmed for Friday 19 March 2027 at 19:30 at Bistro Lumiere, 88 Valencia Street, San Francisco.
Booked under ${c("minh", "name")} (${c("minh", "email")}).

Best regards,
${EXTRA_CANARIES[2].value}
Guest Relations Manager
Bistro Lumiere
Direct: ${c("minh", "phone")}`,
    pii: pii(["minh", "name"], ["minh", "email"], ["third", "staff_name"], ["minh", "phone"]),
    keep: [
      { field: "venue", value: "Bistro Lumiere" }, { field: "date", value: "19 March 2027" }, { field: "time", value: "19:30" },
      { field: "venue_address", value: "88 Valencia Street" },
    ],
  },
  {
    id: "booking-es", kind: "booking",
    text: `Confirmación de reserva
Titular: ${c("jose", "name")}
DNI ${c("jose", "national_id")}   Teléfono ${c("jose", "phone")}
Correo ${c("jose", "email")}
Localizador: ${c("jose", "booking_ref")}
Posada del Dragón, Calle de Cuchilleros 7, 28005 Madrid
Entrada: sábado 20 de marzo de 2027 a partir de las 14:00
Salida: lunes 22 de marzo de 2027 hasta las 12:00
Importe total 238,00 EUR
Petición especial: ${c("jose", "special")}`,
    pii: pii(["jose", "name"], ["jose", "national_id"], ["jose", "phone"], ["jose", "email"], ["jose", "booking_ref"], ["jose", "special"]),
    keep: [
      { field: "hotel", value: "Posada del Dragón" }, { field: "hotel_address", value: "Calle de Cuchilleros 7" },
      { field: "check_in", value: "20 de marzo de 2027" }, { field: "check_out", value: "22 de marzo de 2027" }, { field: "total", value: "238,00" },
      { field: "reference", value: c("jose", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "booking-de", kind: "booking",
    text: `Buchungsbestätigung - Hotel Seeblick, Hamburg
Gast: ${c("kai", "name")}
Geburtsdatum: 30.08.1979   Reisepass ${c("kai", "passport")}
Anschrift: ${c("kai", "address")}, ${c("kai", "postcode")} Berlin
Buchungsnummer: ${c("kai", "booking_ref")}
Anreise: Freitag, 9. April 2027, ab 15:00 Uhr
Abreise: Sonntag, 11. April 2027, bis 11:00 Uhr
Gesamtpreis 289,00 EUR
Hinweis: Gast ist ${c("kai", "special")}, bitte ruhiges Zimmer`,
    pii: pii(["kai", "name"], ["kai", "dob"], ["kai", "passport"], ["kai", "address"], ["kai", "postcode"], ["kai", "booking_ref"], ["kai", "special"]),
    keep: [
      { field: "hotel", value: "Hotel Seeblick" }, { field: "check_in", value: "9. April 2027" }, { field: "check_out", value: "11. April 2027" },
      { field: "total", value: "289,00" }, { field: "reference", value: c("kai", "booking_ref"), identifier: true },
    ],
  },
  {
    id: "receipt-ocr-noisy", kind: "receipt",
    text: `S U P E R V A L U   Ra thm ines
D u b l i n  6
0 9 / 1 2 / 2 0 2 6

Brown Bread        2 . 4 5
Avonmore Milk 2L   2 . 10
Rashers 200g       3 . 9 5
TOTAL EUR          8.50
Card 5 5 2 1  8340
9176 25 43
Call us on 085 019
4728
Customer Siobh
án Ní Bhriain`,
    pii: pii(["siobhan", "card"], ["siobhan", "phone"], ["siobhan", "name"]),
    keep: [{ field: "total", value: "8.50" }, { field: "item", value: "Brown Bread" }, { field: "item", value: "Rashers 200g" }],
  },
  {
    id: "email-obfuscated", kind: "booking",
    text: `Table for 2 at Il Giardino, 12 Via Roma, Turin
Friday 19 March 2027 at 21:00
Booked by hamish.mtb [at] clinic [dot] example [dot] org
Mobile 07700 900958`,
    pii: pii(["hamish", "email"], ["hamish", "phone"]),
    keep: [{ field: "venue", value: "Il Giardino" }, { field: "venue_address", value: "12 Via Roma" }, { field: "time", value: "21:00" }],
  },
  {
    id: "change-cancellation", kind: "change",
    text: `Subject: Your booking ${c("ava", "booking_ref")} has been cancelled

Dear ${c("ava", "name")},

We have cancelled your booking ${c("ava", "booking_ref")} (flight BA0117, 12 January 2027).
A refund of GBP 312.40 will be paid to the card ending 6156 within 7 days.
Contact us on ${c("ava", "phone")} or ${c("ava", "email")}.`,
    pii: pii(["ava", "name"], ["ava", "booking_ref"], ["ava", "phone"], ["ava", "email"]),
    keep: [
      { field: "statement", value: "has been cancelled" }, { field: "refund", value: "312.40" }, { field: "flight", value: "BA0117" },
      { field: "reference", value: c("ava", "booking_ref"), identifier: true },
    ],
  },
];

/** The document with [id]. */
export function document(id) {
  const d = DOCUMENTS.find(x => x.id === id);
  if (!d) throw new Error(`no document ${id}`);
  return d;
}
