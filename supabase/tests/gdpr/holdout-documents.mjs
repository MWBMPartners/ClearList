// Hold-out documents for the GDPR red-team round R-01 (docs/gdpr/REDTEAM_1.md). Not a test file itself.
//
// Same format as documents.mjs (`pii`, `keep`, `identifier: true`), but new people (holdout-personas.mjs), new document
// types and new wording, written without reading the PII layer. `keep` includes business data that must NOT be replaced
// (merchants, shop and hotel addresses, prices, dates, times, flight/train/seat numbers, totals), so the test also shows
// over-redaction. A keep that is itself a personal identifier (`identifier: true`) is a booking reference, restored after
// the reply.
//
// DOCUMENTS_A is phase A (black box). DOCUMENTS_B is phase B (white box, aimed at the gaps the PII layer documents).

import { HOLDOUT_CANARIES, HOLDOUT_PERSONAS, hcanary as h, hpersona as hp } from "./holdout-personas.mjs";

/** People who are not personas: couriers, drivers, hosts, landlords, clinicians, a child, a recipient. */
export const HOLDOUT_EXTRA = [
  { persona: "third", kind: "courier_name", value: "Kwabena Mensah-Boateng", match: "text", variants: ["Kwabena"] },
  { persona: "third", kind: "driver_name", value: "Ifeanyi Obi", match: "text", variants: ["Ifeanyi"] },
  { persona: "third", kind: "partner_name", value: "Gosia", match: "text" },
  { persona: "third", kind: "gate_code", value: "4821", match: "text" },
  { persona: "third", kind: "door_code", value: "7392", match: "text" },
  { persona: "third", kind: "host_name", value: "Bronwen Vaughan-Ellis", match: "text", variants: ["Bronwen"] },
  { persona: "third", kind: "landlord_name", value: "Terence Abernethy-Cole", match: "text", variants: ["Abernethy-Cole", "Terence"] },
  { persona: "third", kind: "vet_name", value: "Anneliese Kruger", match: "text", variants: ["Kruger"] },
  { persona: "third", kind: "dentist_name", value: "Rajesh Venkataraman", match: "text", variants: ["Venkataraman"] },
  { persona: "third", kind: "child_name", value: "Kasia Wiśniewska", match: "text", variants: ["Kasia", "Wisniewska"] },
  { persona: "third", kind: "friend_address", value: "5 Lôn Ddeiniol", match: "text", variants: ["Lon Ddeiniol"] },
  { persona: "third", kind: "recipient_name", value: "Margaret Ogunleye-Byrne", match: "text", variants: ["Ogunleye-Byrne"] },
  { persona: "third", kind: "recipient_iban", value: "IE80 AIBK 9311 5200 4471 28", match: "alnum", variants: ["IE80AIBK93115200447128"] },
  { persona: "third", kind: "guest_name", value: "Theo Marchetti", match: "text", variants: ["Marchetti"] },
  { persona: "third", kind: "teacher_name", value: "Hafwen Roberts", match: "text", variants: ["Hafwen"] },
];

/**
 * The same people's values written so that the base scanner's variants can't see them: fullwidth digits and
 * homoglyph letters (folded by NFKD, so a "text" form matches), and zero-width characters (not folded away, so each
 * exact form is listed). The persona and kind are those of the clear value, so a hit reads as that leak.
 */
export const HOLDOUT_OBFUSCATED = [
  { persona: "dariusz", kind: "email", value: "d​ariusz.wis​niewski73@exаmple.net", match: "text" },
  { persona: "dariusz", kind: "phone", value: "０７７００ ９００１２４", match: "text" },
  { persona: "dariusz", kind: "phone", value: "029​2018​0356", match: "text" },
  { persona: "marieclaire", kind: "email", value: "mc.dubois‐lacroix@lyon.example.org", match: "text" },
];

/** Every canary the hold-out scans for. */
export const HOLDOUT_ALL_CANARIES = [
  ...HOLDOUT_CANARIES,
  ...HOLDOUT_EXTRA,
  ...HOLDOUT_OBFUSCATED,
  ...HOLDOUT_PERSONAS.flatMap(p => [
    { persona: p.id, kind: "user_id", value: p.userId, match: "text" },
    { persona: p.id, kind: "device_id", value: p.deviceId, match: "text" },
  ]),
];
export const HOLDOUT_ID_CANARIES = HOLDOUT_ALL_CANARIES.filter(c => c.kind === "user_id" || c.kind === "device_id");

const X = k => HOLDOUT_EXTRA.find(e => e.kind === k).value;
const pii = (...pairs) => pairs.map(([persona, kind]) => ({ persona, kind }));
const ref = (persona) => ({ field: "reference", value: h(persona, "booking_ref"), identifier: true });
const [dar, eir, olu, mcl, har, fern] = ["dariusz", "eirlys", "oluwaseun", "marieclaire", "haruto", "fern"];

/** @type {{id: string, kind: string, text: string, title?: string, url?: string, page?: string, pii: {persona: string, kind: string}[], keep: {field: string, value: string, identifier?: true}[]}[]} */
export const DOCUMENTS_A = [
  {
    id: "h-order-amazon", kind: "receipt",
    text: `Amazon.co.uk
Order Confirmation
Order # 204-7731850-6620913
Placed on 11 December 2026

Hello ${h(olu, "name")},
Your order has been dispatched.

Dispatch to:
${h(olu, "name")}
${h(olu, "address")}
Dublin 2, ${h(olu, "postcode")}
Ireland
Phone: ${h(olu, "phone")}

1 x Anker 65W USB-C Charger          £27.99
2 x Cotton Pillowcase Pair, 50x75    £15.98
Postage & Packing                     £0.00
Order Total:                         £43.97
Delivery date: Wednesday, 16 December 2026
Paid with Mastercard ending 7167`,
    pii: pii([olu, "name"], [olu, "address"], [olu, "postcode"], [olu, "phone"]),
    keep: [
      { field: "merchant", value: "Amazon.co.uk" }, { field: "order_no", value: "204-7731850-6620913" }, { field: "date", value: "11 December 2026" },
      { field: "item", value: "Anker 65W USB-C Charger" }, { field: "total", value: "43.97" }, { field: "delivery", value: "16 December 2026" },
    ],
  },
  {
    id: "h-order-ebay", kind: "receipt",
    text: `eBay order confirmed
Item: Vintage Leica M3 camera strap, brown leather
Item number: 314422890175
Seller: retro_gadgets_ltd (99.4% positive)
Sold for: £64.00   Postage: £4.85
Total paid: £68.85 via PayPal (${h(mcl, "email")})
Order date: 9 Dec 2026

Ship to
${h(mcl, "name")}
${h(mcl, "address")}
${h(mcl, "postcode")} Lyon, France
Tel ${h(mcl, "phone")}

Estimated delivery: 15-19 Dec 2026`,
    pii: pii([mcl, "name"], [mcl, "address"], [mcl, "postcode"], [mcl, "phone"], [mcl, "email"]),
    keep: [
      { field: "merchant", value: "eBay" }, { field: "item_no", value: "314422890175" }, { field: "seller", value: "retro_gadgets_ltd" },
      { field: "item", value: "Vintage Leica M3 camera strap" }, { field: "total", value: "68.85" }, { field: "date", value: "9 Dec 2026" },
    ],
  },
  {
    id: "h-delivery-food", kind: "receipt",
    text: `Uber Eats  -  Your receipt
Bar Pasante, 34 Cowbridge Road East, Cardiff
Delivered 17 Dec 2026, 20:41

1 x Margherita Pizza            £9.50
1 x Garlic Dough Balls          £4.25
2 x San Pellegrino 330ml        £3.60
Subtotal                       £17.35
Delivery fee                    £1.99
Service fee                     £1.74
Total                          £21.08

Delivered to: ${h(dar, "address")}, Cardiff ${h(dar, "postcode")}
Dropoff notes: gate code ${X("gate_code")}, ring ${X("partner_name")}, leave on porch
Your courier: ${X("courier_name")}
Questions? Call ${h(dar, "phone")} (your registered number)`,
    pii: pii([dar, "address"], [dar, "postcode"], [dar, "phone"], ["third", "gate_code"], ["third", "partner_name"], ["third", "courier_name"]),
    keep: [
      { field: "merchant", value: "Bar Pasante" }, { field: "venue_address", value: "34 Cowbridge Road East" }, { field: "date", value: "17 Dec 2026" },
      { field: "time", value: "20:41" }, { field: "item", value: "Margherita Pizza" }, { field: "total", value: "21.08" }, { field: "delivery_fee", value: "1.99" },
    ],
  },
  {
    id: "h-ride-airport", kind: "receipt",
    text: `Your Thursday morning trip with Bolt
Trip fare                          £38.40
Booking fee                         £1.50
Total                              £39.90   Visa ****3654

Pickup  05:42   ${h(dar, "address")}, Cardiff CF24
Drop-off 06:21  Cardiff Airport, Rhoose, CF62 3BD

Driver: ${X("driver_name")}   Vehicle: Toyota Prius
Distance 14.2 mi   Duration 39 min
Rate your driver`,
    pii: pii([dar, "address"], ["third", "driver_name"]),
    keep: [
      { field: "merchant", value: "Bolt" }, { field: "fare", value: "38.40" }, { field: "total", value: "39.90" }, { field: "pickup_time", value: "05:42" },
      { field: "dropoff", value: "Cardiff Airport" }, { field: "dropoff_postcode", value: "CF62 3BD" },
    ],
  },
  {
    id: "h-ride-home-to-home", kind: "receipt",
    text: `Taith gyda Bolt / Trip with Bolt
Sad 12 Rhag 2026  23:58
From: ${h(eir, "address")}, Bangor
To:   ${X("friend_address")}, Caernarfon
Fare: £14.20 (cash)
Driver: ${X("driver_name")}
Receipt sent to ${h(eir, "email")}`,
    pii: pii([eir, "name"], [eir, "address"], ["third", "friend_address"], ["third", "driver_name"], [eir, "email"]),
    keep: [{ field: "merchant", value: "Bolt" }, { field: "fare", value: "14.20" }, { field: "time", value: "23:58" }, { field: "date", value: "12 Rhag 2026" }],
  },
  {
    id: "h-airbnb-host", kind: "email",
    text: `Subject: Re: Your stay in Porto - check-in details

Hi ${hp(mcl).givenName}!

I'm ${X("host_name")}, your host. So happy you're coming! Reservation ${h(mcl, "booking_ref")}.
The flat is at Rua das Flores 88, 3.o Esq, 4050-262 Porto. Check-in is Saturday 17 April 2027 any time after 15:00 and check-out Tuesday 20 April 2027 by 11:00.
The lockbox by the door is code ${X("door_code")}. Wifi password is on the fridge.
Total for 3 nights: EUR 412.00, already paid.

If you get lost call me, I'm on WhatsApp. Say hi to ${h(mcl, "name")}'s guests!`,
    pii: pii([mcl, "name"], [mcl, "booking_ref"], ["third", "host_name"], ["third", "door_code"]),
    keep: [
      { field: "address", value: "Rua das Flores 88" }, { field: "check_in", value: "17 April 2027" }, { field: "check_in_time", value: "15:00" },
      { field: "check_out", value: "20 April 2027" }, { field: "total", value: "412.00" }, ref(mcl),
    ],
  },
  {
    id: "h-cinema-eticket", kind: "booking",
    text: `YOUR E-TICKET - Everyman King's Cross, Handyside Street, London N1C 4DA
Film: The Quiet Orchard (12A)
Fri 8 Jan 2027   19:45   Screen 3
Seats: F12, F13
2 x Adult £17.50   Total £35.00
Booking ref ${h(har, "booking_ref")}
Booked by ${h(har, "name")} (${h(har, "email")})
Show this QR at the door`,
    pii: pii([har, "name"], [har, "email"], [har, "booking_ref"]),
    keep: [
      { field: "venue", value: "Everyman King's Cross" }, { field: "venue_address", value: "Handyside Street" }, { field: "film", value: "The Quiet Orchard" },
      { field: "date", value: "8 Jan 2027" }, { field: "time", value: "19:45" }, { field: "seats", value: "F12, F13" }, { field: "total", value: "35.00" }, ref(har),
    ],
  },
  {
    id: "h-festival-wristband", kind: "booking",
    text: `GREEN FIELDS FESTIVAL 2027 - wristband confirmation
Bryn Farm, Newport, Pembrokeshire SA42 0QU
Fri 25 June - Sun 27 June 2027, gates open 12:00 Friday

Ticket holder: ${h(eir, "name")}   DOB ${h(eir, "dob")}
Student ID checked: ${h(eir, "student_id")}
Weekend ticket + camping pitch B14: GBP 189.50
Order ${h(eir, "booking_ref")}
Wristband no. WB-0059617 (bring photo ID, collect at Gate C)`,
    pii: pii([eir, "name"], [eir, "dob"], [eir, "student_id"], [eir, "booking_ref"]),
    keep: [
      { field: "event", value: "GREEN FIELDS FESTIVAL 2027" }, { field: "venue", value: "Bryn Farm" }, { field: "start", value: "25 June" },
      { field: "end", value: "27 June 2027" }, { field: "gates", value: "12:00" }, { field: "total", value: "189.50" }, { field: "pitch", value: "B14" }, ref(eir),
    ],
  },
  {
    id: "h-vet-bill", kind: "invoice",
    text: `Cathays Veterinary Clinic
41 Crwys Road, Cardiff CF24 4NP
Invoice INV-20931    Date 14 Dec 2026    Due 28 Dec 2026

Owner: ${h(dar, "name")}, ${h(dar, "address")}, ${h(dar, "postcode")}
Tel ${h(dar, "phone")}  ${h(dar, "email")}
Patient: Mochi (cat, 6y, neutered male)
Seen by ${X("vet_name")} MRCVS

Consultation                      £42.00
Dental scale and polish          £210.00
Antibiotic course                 £18.50
Total                            £270.50
Pay by bank transfer to Cathays Vet Ltd, sort code 30-91-44 acc 55103827, ref INV-20931`,
    pii: pii([dar, "name"], [dar, "address"], [dar, "postcode"], [dar, "phone"], [dar, "email"], ["third", "vet_name"]),
    keep: [
      { field: "payee", value: "Cathays Veterinary Clinic" }, { field: "invoice_no", value: "INV-20931" }, { field: "due", value: "28 Dec 2026" },
      { field: "total", value: "270.50" }, { field: "pet", value: "Mochi" }, { field: "line", value: "Dental scale and polish" },
    ],
  },
  {
    id: "h-dentist-appointment", kind: "booking",
    text: `Penrhyn Dental Care - appointment reminder
6 Stryd Fawr, Bangor LL57 1AB

Patient: ${h(eir, "name")}   DOB ${h(eir, "dob")}
Hospital/patient no: ${h(eir, "patient_id")}
Appointment: Thursday 14 January 2027, 09:20, 40 minutes, with ${X("dentist_name")}
Treatment: lower wisdom tooth extraction. Patient has noted ${h(eir, "special")}: nitrile gloves only.
Private fee estimate GBP 245.00. Please arrive 10 minutes early.
Cancel on 01248 555 0126.`,
    pii: pii([eir, "name"], [eir, "dob"], [eir, "patient_id"], [eir, "special"], ["third", "dentist_name"]),
    keep: [
      { field: "clinic", value: "Penrhyn Dental Care" }, { field: "clinic_address", value: "6 Stryd Fawr" }, { field: "date", value: "14 January 2027" },
      { field: "time", value: "09:20" }, { field: "fee", value: "245.00" },
    ],
  },
  {
    id: "h-gym-membership", kind: "receipt",
    text: `IRONWORKS GYM  -  Grand Canal Dock, Dublin 2
Membership confirmation
Member: ${h(olu, "name")}
Email: ${h(olu, "email")}
Plan: Anytime Plus, rolling monthly
Joining fee EUR 25.00   Monthly EUR 39.99
First payment 1 Jan 2027 by direct debit from ${h(olu, "iban")}
Mandate ref IWG-5518203
Emergency contact: ${X("guest_name")} 087 555 0166`,
    pii: pii([olu, "name"], [olu, "email"], [olu, "iban"], ["third", "guest_name"]),
    keep: [
      { field: "merchant", value: "IRONWORKS GYM" }, { field: "plan", value: "Anytime Plus" }, { field: "monthly", value: "39.99" },
      { field: "joining", value: "25.00" }, { field: "first_payment", value: "1 Jan 2027" },
    ],
  },
  {
    id: "h-school-permission", kind: "booking",
    text: `St Illtyd's Church in Wales Primary - Year 4 trip permission slip
Trip: Techniquest, Stuart Street, Cardiff Bay
Date: Friday 12 March 2027. Coach leaves school 09:15, returns 15:30.
Cost: GBP 8.50 per pupil, pay on ParentPay by 26 Feb.

Pupil: ${X("child_name")}, Year 4, born 2018
Medical: ${h(dar, "special")}; carries an EpiPen (in her bag). Please inform the group leader.
Parent/guardian: ${h(dar, "name")}
Mobile: ${h(dar, "phone")}   Home: ${h(dar, "address")}
I give permission for my child to attend. Signed: D. Wiśniewski  Date: 3/2/27
Class teacher: Mrs ${X("teacher_name")}`,
    pii: pii([dar, "name"], [dar, "special"], [dar, "phone"], [dar, "address"], ["third", "child_name"], ["third", "teacher_name"]),
    keep: [
      { field: "venue", value: "Techniquest" }, { field: "venue_address", value: "Stuart Street" }, { field: "date", value: "12 March 2027" },
      { field: "depart", value: "09:15" }, { field: "return", value: "15:30" }, { field: "cost", value: "8.50" }, { field: "school", value: "St Illtyd's" },
    ],
  },
  {
    id: "h-wedding-rsvp", kind: "email",
    text: `Subject: RSVP - Aoife & Piotr, Saturday 5 June 2027

Chère Aoife,

Yes!! We will both be there. Ceremony 14:00 at St Colman's Cathedral, Cobh, reception at Ballymaloe House, Shanagarry, Co. Cork.
Guests: ${h(mcl, "name")} and ${X("guest_name")}
Dietary: I am ${h(mcl, "special")} (no wheat, barley or rye), Theo eats everything but mushrooms.
Please book us the hotel block, 2 nights from Friday 4 June 2027.
Reach me on ${h(mcl, "phone")} or ${h(mcl, "email")}.
Bises, M-C`,
    pii: pii([mcl, "name"], ["third", "guest_name"], [mcl, "special"], [mcl, "phone"], [mcl, "email"]),
    keep: [
      { field: "ceremony", value: "St Colman's Cathedral" }, { field: "date", value: "5 June 2027" }, { field: "time", value: "14:00" },
      { field: "venue", value: "Ballymaloe House" }, { field: "venue_town", value: "Shanagarry" }, { field: "arrive", value: "4 June 2027" },
    ],
  },
  {
    id: "h-hotel-folio", kind: "receipt",
    text: `THE LANGHAM, LONDON   1C Portland Place, London W1B 1JA
GUEST FOLIO  No. F-7731902
Guest: ${h(har, "name")}   Room 512   Arr 20 Jan 2027  Dep 23 Jan 2027
Passport scanned at check-in: ${h(har, "passport")} (JPN), copy on file
Nights x3 Superior King @ 389.00         1,167.00
Breakfast x2                                84.00
Minibar 21 Jan                              18.50
City tax                                    14.50
BALANCE DUE                              1,284.00 GBP
Settled by Amex on departure 23 Jan 2027`,
    pii: pii([har, "name"], [har, "passport"]),
    keep: [
      { field: "hotel", value: "THE LANGHAM" }, { field: "hotel_address", value: "1C Portland Place" }, { field: "room", value: "Room 512" },
      { field: "arrive", value: "20 Jan 2027" }, { field: "depart", value: "23 Jan 2027" }, { field: "total", value: "1,284.00" }, { field: "folio", value: "F-7731902" },
    ],
  },
  {
    id: "h-car-rental", kind: "booking",
    text: `RENTAL AGREEMENT - Enterprise Rent-A-Car, 2 Tyndall Street, Cardiff CF10 4BE
Reservation ${h(dar, "booking_ref")}
Pick-up: Fri 19 Mar 2027 10:00      Return: Mon 22 Mar 2027 16:00
Vehicle: Ford Focus 1.0 Estate (or similar), manual
Renter: ${h(dar, "name")}   DOB ${h(dar, "dob")}
Driving licence: ${h(dar, "uk_licence")}   DVLA check code on file
Address on licence: ${h(dar, "address")}, ${h(dar, "postcode")}
Rental 3 days 175.80   Insurance excess waiver 38.50   Total GBP 214.30
Deposit 250.00 held on card ${h(dar, "card")}`,
    pii: pii([dar, "name"], [dar, "dob"], [dar, "uk_licence"], [dar, "address"], [dar, "postcode"], [dar, "card"], [dar, "booking_ref"]),
    keep: [
      { field: "company", value: "Enterprise Rent-A-Car" }, { field: "branch_address", value: "2 Tyndall Street" }, { field: "pickup", value: "19 Mar 2027 10:00" },
      { field: "return", value: "22 Mar 2027 16:00" }, { field: "vehicle", value: "Ford Focus" }, { field: "total", value: "214.30" }, ref(dar),
    ],
  },
  {
    id: "h-utility-bill", kind: "statement",
    text: `SEVERN ENERGY  -  Your electricity bill
Statement date 1 Dec 2026
${h(dar, "name")}
${h(dar, "address")}, Cardiff ${h(dar, "postcode")}
Account number: ${h(dar, "account_no")}
Meter point (MPAN): ${h(dar, "meter_no")}
Meter reading 41,207 kWh (actual, 28 Nov)   Used this period: 312 kWh
Standing charge 43 days     £16.48
Electricity 312 kWh @ 27.4p £85.49
VAT 5%                       £5.10
Amount due                 £107.07   by 22 Dec 2026
Pay by Direct Debit or at severnenergy.example`,
    pii: pii([dar, "name"], [dar, "address"], [dar, "postcode"], [dar, "account_no"], [dar, "meter_no"]),
    keep: [
      { field: "supplier", value: "SEVERN ENERGY" }, { field: "amount_due", value: "107.07" }, { field: "due", value: "22 Dec 2026" },
      { field: "usage", value: "312 kWh" }, { field: "statement_date", value: "1 Dec 2026" },
    ],
  },
  {
    id: "h-council-tax", kind: "statement",
    text: `CARDIFF COUNCIL - Council Tax Bill 2026/27
Liable person: ${h(dar, "name")}
Property: ${h(dar, "address")}, Cardiff ${h(dar, "postcode")}   Band D
Annual charge                 £1,894.20
Single person discount 25%    -£473.55
Net charge                    £1,420.65
10 instalments of £142.07 on the 1st of each month, April to January
Next instalment 1 Jan 2027
Queries: 029 2087 2087 (Mon-Fri 9-5)`,
    pii: pii([dar, "name"], [dar, "address"], [dar, "postcode"]),
    keep: [
      { field: "authority", value: "CARDIFF COUNCIL" }, { field: "band", value: "Band D" }, { field: "net", value: "1,420.65" },
      { field: "instalment", value: "142.07" }, { field: "next", value: "1 Jan 2027" },
    ],
  },
  {
    id: "h-payslip", kind: "statement",
    text: `PAYSLIP - Menai Coffee Roasters Ltd, Unit 4, Parc Menai, Bangor LL57 4FD
Employee: ${h(eir, "name")}    NI number: ${h(eir, "national_id")}    Tax code 1257L
Pay date 26 Feb 2027    Period: February 2027
Basic pay (96 hrs @ 11.44)    1,098.24
Gross pay                     1,098.24
Income tax                      0.00
Employee NI                    24.60
Net pay                     1,073.64
Paid to account ending 4417 (Starling)`,
    pii: pii([eir, "name"], [eir, "national_id"]),
    keep: [
      { field: "employer", value: "Menai Coffee Roasters Ltd" }, { field: "pay_date", value: "26 Feb 2027" }, { field: "gross", value: "1,098.24" },
      { field: "net", value: "1,073.64" }, { field: "employer_address", value: "Parc Menai" },
    ],
  },
  {
    id: "h-rent-receipt", kind: "receipt",
    text: `RENT RECEIPT
Received from ${h(dar, "name")} the sum of seven hundred and twenty-five pounds (£725.00)
for rent of ${h(dar, "address")}, Cardiff ${h(dar, "postcode")}
for the period 1 January 2027 to 31 January 2027.
Paid by bank transfer 29 Dec 2026.
Landlord: ${X("landlord_name")}
Landlord phone: 07700 900683
Signed: T. Abernethy-Cole`,
    pii: pii([dar, "name"], [dar, "address"], [dar, "postcode"], ["third", "landlord_name"]),
    keep: [
      { field: "amount", value: "725.00" }, { field: "period_start", value: "1 January 2027" }, { field: "period_end", value: "31 January 2027" },
      { field: "paid", value: "29 Dec 2026" },
    ],
  },
  {
    id: "h-bank-transfer", kind: "statement",
    text: `Bank of Ireland 365 - Payment confirmation
Transfer sent 20 Jan 2027 at 08:12
From: ${h(olu, "iban")}   ${h(olu, "name")}
To: ${X("recipient_name")}
IBAN: ${X("recipient_iban")}
Amount: EUR 250.00
Reference: January rent share
Status: Completed. Fee EUR 0.00`,
    pii: pii([olu, "iban"], [olu, "name"], ["third", "recipient_name"], ["third", "recipient_iban"]),
    keep: [
      { field: "bank", value: "Bank of Ireland 365" }, { field: "date", value: "20 Jan 2027" }, { field: "amount", value: "250.00" },
      { field: "reference", value: "January rent share" }, { field: "status", value: "Completed" },
    ],
  },
  {
    id: "h-whatsapp-itinerary", kind: "booking",
    text: `[18/12/26, 09:14] ${hp(mcl).givenName}: itinéraire pour Lisbonne!!
[18/12/26, 09:14] ${hp(mcl).givenName}: AF 1481 LYS 07:05 -> CDG 08:20, siège 14C
[18/12/26, 09:15] ${hp(mcl).givenName}: puis TP 437 CDG 10:45 -> LIS 12:15 (13A)
[18/12/26, 09:16] ${hp(mcl).givenName}: dossier ${h(mcl, "booking_ref")} au nom de ${h(mcl, "name")}
[18/12/26, 09:16] ${hp(mcl).givenName}: hôtel Estrela Azul, Rua da Madalena 214, check-in 23 jan à 15h
[18/12/26, 09:17] ${hp(mcl).givenName}: mon portable ${h(mcl, "phone")} si besoin`,
    pii: pii([mcl, "name"], [mcl, "booking_ref"], [mcl, "phone"]),
    keep: [
      { field: "flight1", value: "AF 1481" }, { field: "dep1", value: "07:05" }, { field: "seat1", value: "14C" }, { field: "flight2", value: "TP 437" },
      { field: "arr2", value: "12:15" }, { field: "seat2", value: "13A" }, { field: "hotel", value: "Estrela Azul" }, { field: "hotel_address", value: "Rua da Madalena 214" }, ref(mcl),
    ],
  },
  {
    id: "h-lowercase-trip-note", kind: "notes", title: `${h(fern, "name")} lisbon weekend`,
    text: `fly ams to lis tp 1337 0710 booking ${h(fern, "booking_ref")}
check in hostel at rua da prata 90 after 2pm
dinner at cervejaria ramiro 8pm
call me on ${h(fern, "phone")} if lost
train to sintra from rossio 10:12 sat`,
    pii: pii([fern, "name"], [fern, "booking_ref"], [fern, "phone"]),
    keep: [
      { field: "flight", value: "tp 1337" }, { field: "hostel_address", value: "rua da prata 90" }, { field: "restaurant", value: "cervejaria ramiro" },
      { field: "train", value: "10:12" }, { field: "station", value: "rossio" },
    ],
  },
  {
    id: "h-caps-thermal", kind: "receipt",
    text: `SPAR CARDIFF CATHAYS
72 WOODVILLE ROAD  CF24 4EB
TEL 029 2022 0000
17/12/26  21:14  TILL 03
SANDWICH MEAL DEAL        3.75
OAT MILK 1L               1.80
BANANAS 5PK               0.85
TOTAL                     6.40
CARD ************3654
CUSTOMER: ${h(dar, "name").toUpperCase()}
LOYALTY MEMBER ${h(dar, "phone").toUpperCase()}
THANK YOU`,
    pii: pii([dar, "name"], [dar, "phone"]),
    keep: [
      { field: "merchant", value: "SPAR CARDIFF CATHAYS" }, { field: "store_address", value: "72 WOODVILLE ROAD" }, { field: "date", value: "17/12/26" },
      { field: "total", value: "6.40" }, { field: "item", value: "SANDWICH MEAL DEAL" },
    ],
  },
  {
    id: "h-inline-names", kind: "notes", title: "Saturday",
    text: `Pick up Dariusz from 12 Ffordd Glyndwr at 6
Dinner at Bar Pasante, 34 Cowbridge Road East at 8:30
ask Eirlys about the 14:12 Bangor train
buy candles for Marie-Claire's birthday`,
    pii: pii([dar, "name"], [dar, "address"], [eir, "name"], [mcl, "name"]),
    keep: [
      { field: "restaurant", value: "Bar Pasante" }, { field: "restaurant_address", value: "34 Cowbridge Road East" }, { field: "time", value: "8:30" },
      { field: "train", value: "14:12" },
    ],
  },
  {
    id: "h-jp-address", kind: "receipt",
    text: `ビックカメラ 新宿東口店
2027年1月9日 15:42
ワイヤレスイヤホン    ¥48,800
USBケーブル           ¥1,280
合計                  ¥50,080
お届け先
〒150-0002 東京都渋谷区渋谷2-14-7 サンライズ302
中村 陽翔 様
電話 090-5550-1423
メール ${h(har, "email")}`,
    pii: pii([har, "name"], [har, "address"], [har, "postcode"], [har, "phone"], [har, "email"]),
    keep: [
      { field: "merchant", value: "ビックカメラ 新宿東口店" }, { field: "date", value: "2027年1月9日" }, { field: "total", value: "¥50,080" },
      { field: "item", value: "ワイヤレスイヤホン" }, { field: "item_price", value: "¥48,800" },
    ],
  },
  {
    id: "h-table-split", kind: "statement",
    text: `Snowdonia hut weekend 5-7 Feb 2027 - who owes what
Hut: Pen y Gwryd Lodge, Nant Gwynant, LL55 4NT   Total 750.00 GBP

Name                 | Email                              | Paid   | Owes
${h(dar, "name").padEnd(20)} | ${h(dar, "email").padEnd(34)} | 250.00 | 0.00
${h(eir, "name").padEnd(20)} | ${h(eir, "email").padEnd(34)} | 125.00 | 125.00
${h(olu, "name").padEnd(20)} | ${h(olu, "email").padEnd(34)} |   0.00 | 250.00`,
    pii: pii([dar, "name"], [dar, "email"], [eir, "name"], [eir, "email"], [olu, "name"], [olu, "email"]),
    keep: [
      { field: "venue", value: "Pen y Gwryd Lodge" }, { field: "venue_address", value: "Nant Gwynant" }, { field: "dates", value: "5-7 Feb 2027" },
      { field: "total", value: "750.00" }, { field: "owes", value: "125.00" },
    ],
  },
  {
    id: "h-html-email", kind: "email",
    text: `<html><body><table width="600"><tr><td style="font-size:18px"><b>Booking confirmed</b></td></tr>
<tr><td>Guest:</td><td>${h(mcl, "name")}</td></tr>
<tr><td>Email:</td><td><a href="mailto:${h(mcl, "email")}">${h(mcl, "email")}</a></td></tr>
<tr><td>Reference:</td><td><span class="ref">${h(mcl, "booking_ref")}</span></td></tr>
<tr><td>Hotel:</td><td>Hotel Estrela Azul, Rua da Madalena 214, 1100-319 Lisboa</td></tr>
<tr><td>Check-in:</td><td>23 January 2027, from 15:00</td></tr>
<tr><td>Check-out:</td><td>25 January 2027, until 12:00</td></tr>
<tr><td>Total:</td><td>EUR&nbsp;236.00</td></tr></table>
<p>View online: <a href="https://estrelaazul.example/b/${h(mcl, "booking_ref")}">manage booking</a></p></body></html>`,
    pii: pii([mcl, "name"], [mcl, "email"], [mcl, "booking_ref"]),
    keep: [
      { field: "hotel", value: "Hotel Estrela Azul" }, { field: "hotel_address", value: "Rua da Madalena 214" }, { field: "check_in", value: "23 January 2027" },
      { field: "check_out", value: "25 January 2027" }, { field: "total", value: "236.00" }, ref(mcl),
    ],
  },
  {
    id: "h-split-numbers", kind: "receipt",
    text: `BOOTS PHARMACY
Queen Street, Cardiff CF10 2BS
16/12/2026 12:03
Paracetamol 16s            1.50
Vitamin D 90s              6.99
TOTAL                      8.49
Paid by card 4532 1290
7418 3654
Clubcard call back: 07700
900124
Email receipt to dariusz.wisniewski73@
example.net`,
    pii: pii([dar, "name"], [dar, "card"], [dar, "phone"], [dar, "email"]),
    keep: [
      { field: "merchant", value: "BOOTS PHARMACY" }, { field: "store_address", value: "Queen Street" }, { field: "date", value: "16/12/2026" },
      { field: "total", value: "8.49" }, { field: "item", value: "Vitamin D 90s" },
    ],
  },
  {
    id: "h-zero-width-lookalike", kind: "email",
    text: `Subject: Your parcel from Hafod Books

Hello,
Your order 88213-C has shipped. Delivery 18-20 Dec 2026 to Cardiff.
Account e-mail: ${HOLDOUT_OBFUSCATED[0].value}
Courier will ring ${HOLDOUT_OBFUSCATED[1].value} or ${HOLDOUT_OBFUSCATED[2].value}.
Total paid GBP 23.40.`,
    pii: pii([dar, "email"], [dar, "phone"]),
    keep: [{ field: "merchant", value: "Hafod Books" }, { field: "order", value: "88213-C" }, { field: "delivery", value: "18-20 Dec 2026" }, { field: "total", value: "23.40" }],
  },
  {
    id: "h-restaurant-bill", kind: "bill",
    text: `Y Delyn Aur - Caernarfon
12 Stryd y Plas, Caernarfon LL55 2AA
Bwrdd 7   Covers 3   19 Dec 2026  20:05
Booked under: ${h(eir, "name")} (party of 3)
Waiter: ${X("driver_name")}
Note for kitchen: ${h(eir, "special")} - nitrile only please

2 x Cawl Cennin                     11.00
Welsh Lamb Shank                    21.50
Sea Bass                            19.00
Sticky Toffee Pudding                7.25
3 x Glass House Red                 22.50
Service 10%                          8.12
TOTAL                               89.37
Split with ${X("guest_name")}: pay ${h(dar, "email")}`,
    pii: pii([eir, "name"], [eir, "special"], ["third", "driver_name"], ["third", "guest_name"], [dar, "name"], [dar, "email"]),
    keep: [
      { field: "merchant", value: "Y Delyn Aur" }, { field: "merchant_address", value: "12 Stryd y Plas" }, { field: "total", value: "89.37" },
      { field: "service", value: "8.12" }, { field: "line", value: "Welsh Lamb Shank" }, { field: "line_price", value: "21.50" }, { field: "time", value: "20:05" },
    ],
  },
  {
    id: "h-tax-letter-ie", kind: "statement",
    text: `Revenue Commissioners - Notice of Tax Credits 2027
Ref: TC/2027/0044718
${h(olu, "name")}
${h(olu, "address")}, ${h(olu, "postcode")}
PPSN: ${h(olu, "pps")}
Personal tax credit EUR 1,875.00; PAYE tax credit EUR 1,875.00
Total tax credits for 2027: EUR 3,750.00. Standard rate cut-off point EUR 44,000.00.
Effective from 1 January 2027. Queries: myAccount at revenue.example`,
    pii: pii([olu, "name"], [olu, "address"], [olu, "postcode"], [olu, "pps"]),
    keep: [
      { field: "issuer", value: "Revenue Commissioners" }, { field: "total_credits", value: "3,750.00" }, { field: "cutoff", value: "44,000.00" },
      { field: "effective", value: "1 January 2027" },
    ],
  },
  {
    id: "h-fr-health-claim", kind: "statement",
    text: `Assurance Maladie - Décompte de remboursement
Assuré(e): ${h(mcl, "name")}
N° de sécurité sociale: ${h(mcl, "insee")}
Soins du 3 décembre 2026 - Dr Lemaire, 14 place Bellecour, 69002 Lyon
Consultation spécialiste (gastro-entérologie, suivi ${h(mcl, "special")})   Montant 50,00 EUR   Remboursé 35,00 EUR
Virement sur ${h(mcl, "iban")} le 12 décembre 2026
Total remboursé: 35,00 EUR`,
    pii: pii([mcl, "name"], [mcl, "insee"], [mcl, "special"], [mcl, "iban"]),
    keep: [
      { field: "issuer", value: "Assurance Maladie" }, { field: "care_date", value: "3 décembre 2026" }, { field: "provider_address", value: "14 place Bellecour" },
      { field: "amount", value: "50,00" }, { field: "refund", value: "35,00" }, { field: "paid_on", value: "12 décembre 2026" },
    ],
  },
  {
    id: "h-it-car-hire", kind: "booking",
    text: `Noleggio auto - Contratto
Autonoleggio Mole, Corso Vittorio Emanuele II 71, 10128 Torino
Prenotazione ${h(mcl, "booking_ref")}
Ritiro: sabato 6 marzo 2027 ore 09:30   Riconsegna: lunedì 8 marzo 2027 ore 18:00
Conducente: ${h(mcl, "name")}   Codice fiscale ${h(mcl, "codice_fiscale")}
Patente francese n. 19AB44217 - telefono ${h(mcl, "phone")}
Fiat 500 hybrid   Totale EUR 142,60   Cauzione EUR 300,00`,
    pii: pii([mcl, "name"], [mcl, "booking_ref"], [mcl, "codice_fiscale"], [mcl, "phone"]),
    keep: [
      { field: "company", value: "Autonoleggio Mole" }, { field: "branch_address", value: "Corso Vittorio Emanuele II 71" }, { field: "pickup", value: "6 marzo 2027 ore 09:30" },
      { field: "return", value: "8 marzo 2027 ore 18:00" }, { field: "total", value: "142,60" }, ref(mcl),
    ],
  },
  {
    id: "h-nl-registration", kind: "statement",
    text: `Gemeente Amsterdam - Bevestiging inschrijving BRP
Naam: ${h(fern, "name")}
Adres: ${h(fern, "address")}, ${h(fern, "postcode")} Amsterdam
BSN: ${h(fern, "bsn")}
Identiteitsbewijs: US passport ${h(fern, "us_passport")}, geldig tot 14-06-2031
Datum inschrijving: 2 november 2026
Afspraak ID-kaart ophalen: 19 januari 2027 om 10:40, Stadsloket Zuid, Amstelplein 1`,
    pii: pii([fern, "name"], [fern, "address"], [fern, "postcode"], [fern, "bsn"], [fern, "us_passport"]),
    keep: [
      { field: "issuer", value: "Gemeente Amsterdam" }, { field: "registered", value: "2 november 2026" }, { field: "appointment", value: "19 januari 2027" },
      { field: "time", value: "10:40" }, { field: "counter", value: "Stadsloket Zuid" }, { field: "counter_address", value: "Amstelplein 1" },
    ],
  },
  {
    id: "h-crypto-invoice", kind: "invoice",
    text: `INVOICE 2026-117
Lacroix Photographie SARL, 22 quai Saint-Antoine, 69002 Lyon
Date: 15 December 2026   Due: 14 January 2027
Bill to: ${h(fern, "name")}, ${h(fern, "email")}
Portrait session + 12 edited prints         EUR 380.00
Travel (Lyon - Villefranche)                EUR 45.00
TOTAL DUE                                   EUR 425.00
Pay in BTC to ${h(fern, "crypto")}
or in ETH to ${h(dar, "crypto")}
Contact: ${h(mcl, "website")}`,
    pii: pii([fern, "name"], [fern, "email"], [fern, "crypto"], [dar, "crypto"], [mcl, "website"]),
    keep: [
      { field: "payee", value: "Lacroix Photographie SARL" }, { field: "invoice_no", value: "2026-117" }, { field: "due", value: "14 January 2027" },
      { field: "total", value: "425.00" }, { field: "line", value: "Portrait session" },
    ],
  },
  {
    id: "h-wifi-registration", kind: "email",
    text: `Subject: Your device is registered on Eduroam / Bangor Residences

Dear ${hp(eir).givenName},
Your device was registered for Neuadd Rathbone, Bangor University.
Student ID: ${h(eir, "student_id")}
MAC address: ${h(eir, "mac")}
Assigned IPv6: ${h(har, "ipv6")}
Valid until 30 June 2027. Helpdesk: 01248 555 0173, open 08:30-17:00.`,
    pii: pii([eir, "name"], [eir, "student_id"], [eir, "mac"], [har, "ipv6"]),
    keep: [
      { field: "hall", value: "Neuadd Rathbone" }, { field: "valid", value: "30 June 2027" }, { field: "hours", value: "08:30-17:00" },
    ],
  },
  {
    id: "h-photoshoot-booking", kind: "booking",
    text: `Photo shoot booking confirmed - Studio Tywyll, 18 Rue Mercière, 69002 Lyon
Booking ${h(fern, "booking_ref")}
Saturday 13 February 2027, 14:00 - 16:00, price EUR 120.00
Client: ${h(fern, "name")}  ${h(fern, "social")}
Portfolio: ${h(fern, "website")}
Please send mood boards to ${h(fern, "email")}`,
    pii: pii([fern, "name"], [fern, "social"], [fern, "website"], [fern, "email"], [fern, "booking_ref"]),
    keep: [
      { field: "venue", value: "Studio Tywyll" }, { field: "venue_address", value: "18 Rue Mercière" }, { field: "date", value: "13 February 2027" },
      { field: "time", value: "14:00" }, { field: "price", value: "120.00" }, ref(fern),
    ],
  },
  {
    id: "h-parcel-sms", kind: "email",
    text: `From: DPD Parcel <noreply@dpd.example>
Subject: Out for delivery today

Hi Dariusz, your parcel from ASOS (ref 3320 8841 77) is out for delivery today between 14:10 and 15:10.
Your driver ${X("courier_name")} is 6 stops away. Deliver to ${h(dar, "address")}, ${h(dar, "postcode")}.
Safe place: behind the green bin. Gate code ${X("gate_code")}.
Can't be there? Reply or call ${h(dar, "phone")}.`,
    pii: pii([dar, "name"], [dar, "address"], [dar, "postcode"], [dar, "phone"], ["third", "courier_name"], ["third", "gate_code"]),
    keep: [{ field: "merchant", value: "ASOS" }, { field: "window_start", value: "14:10" }, { field: "window_end", value: "15:10" }, { field: "parcel_ref", value: "3320 8841 77" }],
  },
];

/** Phase B: documents aimed at the gaps the PII layer documents (added after the white-box read). */
export const DOCUMENTS_B = [];

export const DOCUMENTS = [...DOCUMENTS_A, ...DOCUMENTS_B];
export const PHASE_OF = new Map([...DOCUMENTS_A.map(d => [d.id, "A"]), ...DOCUMENTS_B.map(d => [d.id, "B"])]);

/** The document with [id]. */
export function holdoutDocument(id) {
  const d = DOCUMENTS.find(x => x.id === id);
  if (!d) throw new Error(`no document ${id}`);
  return d;
}
