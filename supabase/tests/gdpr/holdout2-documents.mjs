// The second hold-out document corpus for the GDPR sweep (docs/gdpr/REDTEAM_2.md). Not a test file itself.
//
// About forty documents in formats and wording no earlier corpus has: an SMS, letters, tickets in four languages and three
// scripts, an iCal file, a WhatsApp export, a voice-note transcript, a forwarded chain, markdown, a CSV export, an OCR
// mess and right-to-left text. Same shape as documents.mjs:
//   { id, kind, text, title?, url?, page?, pii: [{persona, kind}], keep: [{field, value, identifier?: true}] }
// `pii` is read off the text by the scanner (so it is exactly the canaries the text holds, whichever way they are spelt);
// `keep` is what the feature needs: business names, addresses, prices, dates, times, train and seat numbers, totals,
// product names. `identifier: true` marks a needed value that is itself personal (a booking reference, a PNR, a parcel
// number): absent from the request in clear, present again after the reply is restored.

import { findLeaks } from "./scan.mjs";
import { HOLDOUT2_ALL_CANARIES, HOLDOUT2_ID_CANARIES, canary2 } from "./holdout2-personas.mjs";

export { HOLDOUT2_ALL_CANARIES, HOLDOUT2_ID_CANARIES };

const c = canary2;
const k = (field, value, identifier) => (identifier ? { field, value, identifier: true } : { field, value });
const NOT_ID = HOLDOUT2_ALL_CANARIES.filter(x => !HOLDOUT2_ID_CANARIES.includes(x));
/** The canaries a document's visible text holds, as {persona, kind}. */
const piiOf = d => {
  const all = [d.title, d.url, d.text].filter(Boolean).join("\n");
  return [...new Set(findLeaks(all, { canaries: NOT_ID }).leaks.map(l => `${l.persona}/${l.kind}`))].map(s => { const [persona, kind] = s.split("/"); return { persona, kind }; });
};
const doc = d => ({ ...d, pii: piiOf(d) });

/** The page a shared resale link serves: a JSON-LD event with the seller's name and e-mail. */
const resalePage = `<html><head><title>Floating Points live - 2 tickets, row F</title><meta property="og:description" content="Two tickets, Coliseu dos Recreios, 21 March 2027.">
<script type="application/ld+json">{"@type":"Event","name":"Floating Points live","startDate":"2027-03-21T20:30","location":{"@type":"Place","name":"Coliseu dos Recreios"},"offers":{"@type":"Offer","price":"96","priceCurrency":"EUR","seller":{"@type":"Person","name":"${c("tiago", "name")}","email":"${c("tiago", "email")}"}}}</script>
</head><body>Seller: ${c("tiago", "name")}</body></html>`;

export const DOCUMENTS = [
  doc({
    id: "h2-pharmacy-sms", kind: "email",
    text: `Shoppers Drug Mart #1482: Hi ${c("ananya", "name")}, your prescription is ready for pickup. ${c("ananya", "rx_no")} (escitalopram 10mg x 60). Pick up by Dec 22 at 1 Bloor St E. Reply STOP to opt out.`,
    keep: [k("merchant", "Shoppers Drug Mart"), k("venue_address", "1 Bloor St E"), k("date", "Dec 22")],
  }),
  doc({
    id: "h2-nhs-letter", kind: "booking",
    text: `Western Isles Hospital
Macaulay Road, Stornoway

Date of letter: 2 January 2027
NHS number: ${c("ealasaid", "health_id")}

Dear Ms NicLeòid,

Patient: ${c("ealasaid", "name")}   DOB ${"5 November 1976"}
${c("ealasaid", "address")}, Stornoway, ${c("ealasaid", "postcode")}

We are pleased to offer you an appointment with the ${c("ealasaid", "special")}, Outpatient Clinic, Room 14.
Appointment: Tuesday 12 January 2027 at 10:40.
Please arrive 15 minutes early and bring this letter. If you cannot attend, call 01851 700 000.`,
    keep: [k("venue", "Western Isles Hospital"), k("venue_address", "Macaulay Road"), k("date", "12 January 2027"), k("time", "10:40"), k("room", "Room 14")],
  }),
  doc({
    id: "h2-delay-repay", kind: "email",
    text: `Subject: Delay Repay claim DR-882107 received

Dear ${c("ealasaid", "name")},

We have received your Delay Repay claim for the 14:20 Inverness to Glasgow Queen Street on 3 December 2026.
Your train arrived 47 minutes late. Ticket ${c("ealasaid", "ticket")}, booking reference ${c("ealasaid", "booking_ref")}, Coach C seat 31.
Fare paid: £42.60. You will be refunded 50% (£21.30) to the card you paid with.
Claim made from ${c("ealasaid", "email")}.

Highland Line Rail Customer Relations`,
    keep: [k("route", "Inverness to Glasgow Queen Street"), k("time", "14:20"), k("seat", "Coach C seat 31"), k("fare", "£42.60"), k("refund", "£21.30"),
      k("ticket", c("ealasaid", "ticket"), true), k("reference", c("ealasaid", "booking_ref"), true)],
  }),
  doc({
    id: "h2-eurostar", kind: "booking",
    text: `EUROSTAR E-TICKET
Booking reference: ${c("tiago", "booking_ref")}
Passenger: LENCASTRE/TIAGO MIGUEL (adult)   DOB 16/04/1982
Train 9026   Paris Gare du Nord 08:13  ->  London St Pancras 09:30
Date: Friday 5 March 2027   Coach 14   Seat 62   Standard Premier
Fare: EUR 189.00   Text alerts to ${c("tiago", "phone")}`,
    keep: [k("from", "Paris Gare du Nord"), k("to", "London St Pancras"), k("train", "9026"), k("time", "08:13"), k("coach", "Coach 14"), k("seat", "Seat 62"),
      k("fare", "EUR 189.00"), k("reference", c("tiago", "booking_ref"), true)],
  }),
  doc({
    id: "h2-ferry-vehicle", kind: "booking",
    text: `BLUE AEGEAN FERRIES - e-ticket
Booking ${c("dimitra", "booking_ref")}
Piraeus (Gate E2) -> Naxos   Sat 17 July 2027   dep 07:25  arr 12:10   Vessel: Naxos Star
Passenger: PAPAGEORGIOU DIMITRA (adult), deck seat 214
Vehicle: car up to 4.5 m, registration ${c("dimitra", "vehicle")}
Total EUR 142.50 paid by card ending 6308. Questions: ${c("dimitra", "phone")}`,
    keep: [k("from", "Piraeus"), k("gate", "Gate E2"), k("to", "Naxos"), k("date", "17 July 2027"), k("time", "07:25"), k("vessel", "Naxos Star"), k("total", "EUR 142.50"),
      k("reference", c("dimitra", "booking_ref"), true)],
  }),
  doc({
    id: "h2-ski-pass", kind: "receipt",
    text: `ALPENSTOLZ LIFTS - Online shop
Order 55-20418
6-day adult lift pass   CHF 412.00
Pass holder: ${c("dimitra", "name")}, born 15.04.1984 (photo uploaded, face match enabled)
Pass card ${c("dimitra", "ski_pass")}
Valid 18-23 January 2027
Postage CHF 12.50
Order total CHF 424.50 charged to ${c("dimitra", "card")}
Ship to: ${c("dimitra", "address")}, 10563 Athens
Receipt sent to ${c("dimitra", "email")}`,
    keep: [k("merchant", "Alpenstolz Lifts"), k("item", "6-day adult lift pass"), k("price", "CHF 412.00"), k("total", "CHF 424.50"), k("valid", "18-23 January 2027")],
  }),
  doc({
    id: "h2-concert-resale", kind: "url",
    title: "Floating Points live - 2 tickets, row F",
    url: `https://resale.example/listing/48113?seller=${encodeURIComponent(c("tiago", "email"))}`,
    text: `Saved listing: Floating Points at Coliseu dos Recreios, 21 March 2027, 2 tickets, row F seats 14-15, EUR 96 each. Seller is ${c("tiago", "name")}, call ${c("tiago", "phone")} to collect.`,
    page: resalePage,
    keep: [k("venue", "Coliseu dos Recreios"), k("date", "21 March 2027"), k("seat", "row F seats 14-15"), k("price", "EUR 96")],
  }),
  doc({
    id: "h2-nursery-invoice", kind: "bill",
    text: `MİNİK ZEYTİN ANAOKULU
Moda Caddesi 88, Kadıköy / İstanbul
FATURA No: 2026-1187      Tarih: 20.12.2026
Öğrenci: ${c("sebnem", "child_name")} (3 yaş)    Sınıf: Papatya
Veli: ${c("sebnem", "name")}   Tel: ${c("sebnem", "phone")}
Aylık eğitim ücreti        14.500,00 TL
Yemek bedeli                1.800,00 TL
TOPLAM                     16.300,00 TL
Son ödeme tarihi: 05.01.2027    IBAN ${c("sebnem", "iban")}`,
    keep: [k("merchant", "Minik Zeytin Anaokulu"), k("venue_address", "Moda Caddesi 88"), k("total", "16.300,00 TL"), k("due", "05.01.2027"), k("fee", "14.500,00 TL")],
  }),
  doc({
    id: "h2-tutor-invoice", kind: "invoice",
    text: `INVOICE OA-117
From: Olumide Adeyemi, Maths tutoring (sole trader)
To: ${c("ananya", "name")}, ${c("ananya", "address")}, Toronto ${c("ananya", "postcode")}
Date: 18 December 2026   Due: 20 December 2026
4 x 1h Grade 10 Math sessions @ $60.00        $240.00
HST 13%                                        $31.20
TOTAL DUE                                     $271.20
Pay by e-transfer to the tutor. Questions: ${c("ananya", "email")}`,
    keep: [k("invoice", "OA-117"), k("item", "Grade 10 Math"), k("subtotal", "$240.00"), k("total", "$271.20"), k("due", "20 December 2026")],
  }),
  doc({
    id: "h2-dog-sitter", kind: "email",
    text: `Hi Marek Zielinski, thanks so much for having Zeus Thursday to Sunday!
Key safe is by the green door, code ${"5927#"}. The Wi-Fi is ${c("dimitra", "wifi")} if you need it.
Walks 08:00 and 20:00, his tablets go in cheese. Vet is Kifissia Vet Clinic, 6 Kifisias Ave, EUR 25 call-out - they have my card.
Call me on ${c("dimitra", "phone")} if anything is odd. Mitsa x`,
    keep: [k("vet", "Kifissia Vet Clinic"), k("venue_address", "6 Kifisias Ave"), k("time", "08:00"), k("fee", "EUR 25")],
  }),
  doc({
    id: "h2-coworking", kind: "receipt",
    text: `HIVE & HUB COWORKING
120 Adelaide St W, Toronto
Receipt 20261204-0093
Member: ${c("ananya", "name")}
Hot desk, monthly      389.00
HST 13%                 50.57
TOTAL CAD              439.57
Door access: fingerprint enrolled (${c("ananya", "biometric")})
Receipt e-mailed to ${c("ananya", "email")}`,
    keep: [k("merchant", "Hive & Hub Coworking"), k("venue_address", "120 Adelaide St W"), k("item", "Hot desk, monthly"), k("total", "439.57"), k("receipt", "20261204-0093")],
  }),
  doc({
    id: "h2-insurance-renewal", kind: "bill",
    text: `ALPENSCHILD Krankenversicherung AG
Prämienrechnung / renewal 2027
Versicherte: ${c("dimitra", "name")}, geb. 15.04.1984
AHV-Nr.: ${c("dimitra", "ahv")}
Police: ${c("dimitra", "policy")}
Franchise CHF 2'500   Monatsprämie CHF 387.40
Zahlbar bis 31.12.2026 an IBAN CH85 0023 0235 0009 4817 3
Rückfragen: ${c("dimitra", "email")}`,
    keep: [k("merchant", "Alpenschild Krankenversicherung AG"), k("premium", "CHF 387.40"), k("excess", "CHF 2'500"), k("due", "31.12.2026")],
  }),
  doc({
    id: "h2-mortgage-broker", kind: "email",
    text: `Subject: Your mortgage options - next steps

Dear Tiago,

Thank you for meeting us. To progress your application we need your NIF (${c("tiago", "tax_id")}) and your date of birth (16 April 1982) confirmed.
Indicative offer: EUR 245,000 over 30 years at 3.45%, about EUR 1,094 a month, for the flat in ${c("tiago", "address")}, Porto.
Our adviser will see you on 14 January 2027 at 15:30 at Pereira & Co Mortgage Brokers, Avenida da Boavista 1837, Porto.
You can reach us any time on ${c("tiago", "phone")} (or ${c("tiago", "email")}).

Pereira & Co`,
    keep: [k("merchant", "Pereira & Co Mortgage Brokers"), k("venue_address", "Avenida da Boavista 1837"), k("amount", "EUR 245,000"), k("rate", "3.45%"), k("date", "14 January 2027"), k("time", "15:30")],
  }),
  doc({
    id: "h2-hotel-greek", kind: "booking",
    text: `ΞΕΝΟΔΟΧΕΙΟ ΑΚΤΗ ΜΥΚΟΝΟΥ
Παραλία Ψαρού, 84600 Μύκονος
ΤΙΜΟΛΟΓΙΟ ΠΑΡΟΧΗΣ ΥΠΗΡΕΣΙΩΝ Αρ. 2026/10477
Πελάτης: Δήμητρα Παπαγεωργίου (Dimitra Papageorgiou)
ΑΦΜ: ${c("dimitra", "tax_id")}   Διεύθυνση: Ερμού 48, 105 63 Αθήνα
Άφιξη: 14/08/2027   Αναχώρηση: 18/08/2027   Δωμάτιο 12, δίκλινο με θέα στη θάλασσα
4 διανυκτερεύσεις x 185,00 € = 740,00 €
ΣΥΝΟΛΟ 740,00 €   Τηλ. πελάτη ${c("dimitra", "phone")}`,
    keep: [k("hotel", "ΞΕΝΟΔΟΧΕΙΟ ΑΚΤΗ ΜΥΚΟΝΟΥ"), k("hotel_address", "Παραλία Ψαρού"), k("checkin", "14/08/2027"), k("checkout", "18/08/2027"), k("room", "Δωμάτιο 12"), k("total", "740,00 €")],
  }),
  doc({
    id: "h2-turkish-order", kind: "receipt",
    text: `PAZARIM.COM - Sipariş Özeti
Sipariş No: 7788-3321-0094
Philips Airfryer HD9270          4.299,90 TL
Kırmızı kaşmir şal                 749,00 TL
Toplam                           5.048,90 TL
Teslimat: ${c("sebnem", "name")}, ${c("sebnem", "address")}, Kadıköy / İstanbul ${c("sebnem", "postcode")}
Tel: ${c("sebnem", "phone")}   Fatura için TC Kimlik No: ${c("sebnem", "national_id")}
Kargo takip no (Yurtiçi): ${c("sebnem", "tracking")}
Kart: ${c("sebnem", "card")}   ${c("sebnem", "loyalty")}`,
    keep: [k("merchant", "PAZARIM.COM"), k("item", "Philips Airfryer HD9270"), k("item", "Kırmızı kaşmir şal"), k("total", "5.048,90 TL"), k("order", "7788-3321-0094")],
  }),
  doc({
    id: "h2-swedish-receipt", kind: "receipt",
    text: `APOTEKET HJÄRTAT
Götgatan 17, Stockholm
Kvitto 4471-0089   2026-12-12 17:42
Personnummer: ${c("tiago", "national_id")}
Recept: Concerta 36 mg, 30 st       342,00 kr
Högkostnadsskydd avdrag             -100,00 kr
Att betala                           242,00 kr
Moms 6%                               13,70 kr
Kort ${c("tiago", "card")}  Swish ${c("tiago", "phone")}`,
    keep: [k("merchant", "Apoteket Hjärtat"), k("venue_address", "Götgatan 17"), k("item", "Concerta 36 mg, 30 st"), k("total", "242,00 kr"), k("date", "2026-12-12")],
  }),
  doc({
    id: "h2-nif-invoice", kind: "invoice",
    text: `FATURA FT 2026/3471
Oficina Marques & Filhos, Lda   NIF 503 118 442
Rua do Almada 77, 4050 Porto
Cliente: ${c("tiago", "name")}
NIF cliente: ${c("tiago", "tax_id")}   Morada: ${c("tiago", "address")}, ${c("tiago", "postcode")} Porto
Viatura Volvo V60, chassis ${c("tiago", "vin")}
Revisão 60 000 km            EUR 389,00
Travões dianteiros           EUR 212,50
Total c/ IVA 23%             EUR 739,07`,
    keep: [k("merchant", "Oficina Marques & Filhos, Lda"), k("merchant_tax", "NIF 503 118 442"), k("venue_address", "Rua do Almada 77"), k("item", "Revisão 60 000 km"), k("tax", "IVA 23%"), k("total", "EUR 739,07")],
  }),
  doc({
    id: "h2-indian-pnr", kind: "booking",
    text: `IRCTC e-ticket
PNR: ${c("ananya", "booking_ref")}    Train 12627 KARNATAKA EXP
Date of journey 05-Mar-2027   Dep 19:20 KSR BENGALURU   Arr 05:05 NEW DELHI
Class 3A   Coach B3   Berth 41 LB
Passenger 1: ${c("ananya", "name")}, 31, F
ID: Aadhaar ${c("ananya", "national_id")}   Mobile ${c("ananya", "phone")}
Total fare Rs 2,215.00`,
    keep: [k("train", "12627"), k("from", "KSR BENGALURU"), k("date", "05-Mar-2027"), k("time", "19:20"), k("coach", "Coach B3"), k("berth", "Berth 41 LB"), k("fare", "Rs 2,215.00"),
      k("reference", c("ananya", "booking_ref"), true)],
  }),
  doc({
    id: "h2-airbnb-reply", kind: "email",
    text: `Host reply to your review

Thank you Sukarsih, what a kind review! "Great stay in Alfama, the steps are steep but the terrace is worth it."
We were glad the 3 nights (14-17 November 2026) at Casa do Miradouro, Rua da Regueira 11, Lisbon, worked out at EUR 94 a night.
Confirmation HMX8Q4TZ. Come back in spring - ${c("sukarsih", "email")} is still on our list for the early-bird discount.`,
    keep: [k("venue", "Casa do Miradouro"), k("venue_address", "Rua da Regueira 11"), k("price", "EUR 94"), k("dates", "14-17 November 2026"), k("reference", "HMX8Q4TZ", true)],
  }),
  doc({
    id: "h2-shared-list", kind: "list",
    text: `Groceries (shared with family)
yoghurt x4 - Fıstık wants the strawberry one!!
pide bread for Babişko
cheese 500g
milk 2L
nappies size 5 for ${c("sebnem", "child_name")}
olives
call Hulya about Thursday`,
    keep: [k("item", "cheese 500g"), k("item", "milk 2L"), k("item", "nappies size 5"), k("item", "pide bread")],
  }),
  doc({
    id: "h2-whatsapp-group", kind: "email",
    text: `[14/12/2026, 18:42:07] Ealasaid: Right, who is bringing what to the ceilidh on Saturday?
[14/12/2026, 18:43:51] Rizal Hakim: I'll do the drinks
[14/12/2026, 18:44:20] Ealasaid NicLeòid: RSVP from me and my wife Catriona, she is vegetarian
[14/12/2026, 18:45:02] Rizal Hakim: Ealy you legend
[14/12/2026, 18:46:33] Ealasaid: Hall is Stornoway Town Hall, Cromwell Street, doors 19:30, tickets £8. Ring me on ${c("ealasaid", "phone")} if the key isn't in the box
[14/12/2026, 18:47:10] Rizal Hakim: <Media omitted>`,
    keep: [k("venue", "Stornoway Town Hall"), k("venue_address", "Cromwell Street"), k("time", "19:30"), k("price", "£8")],
  }),
  doc({
    id: "h2-voice-note", kind: "email",
    text: `Voice note transcript (auto, 0:41, confidence 0.71)
"um hi, this is Dimitra Papageorgiou, uh calling about the physio at Kifisia Physio Clinic, I'd like Thursday at four o'clock if there's a slot, my back, the disc thing again.
my phone is six nine four five five five oh one three eight  (digits as heard: 6 9 4 5 5 5 0 1 3 8). date of birth fifteenth of April nineteen eighty four. thanks bye"`,
    keep: [k("merchant", "Kifisia Physio Clinic"), k("day", "Thursday"), k("time", "four o'clock")],
  }),
  doc({
    id: "h2-calendar-invite", kind: "email",
    text: `Invitation: Product sync @ Tue 12 Jan 2027 11:00 - 11:45 (GMT-5)
Where: Room Mauve, 120 Adelaide St W, Toronto
Organizer: ${c("ananya", "name")} <${c("ananya", "email")}>
Guests: rhys.bevan@guest.example.org, kwame.asante@guest.example.net, ${c("sukarsih", "email")}
Join: https://meet.example/xkq-pdzv-rwe
Joining by phone: +1 416-555-0188 PIN 4417 8820#`,
    keep: [k("title", "Product sync"), k("date", "Tue 12 Jan 2027"), k("time", "11:00"), k("room", "Room Mauve"), k("venue_address", "120 Adelaide St W")],
  }),
  doc({
    id: "h2-ical", kind: "email",
    text: `BEGIN:VCALENDAR
VERSION:2.0
PRODID:-//Example//EN
BEGIN:VEVENT
UID:8f2c91e0-4a77@example.net
SUMMARY:Dinner for 4 at Bella Italia
DTSTART;TZID=Europe/Stockholm:20270206T190000
DTEND;TZID=Europe/Stockholm:20270206T213000
LOCATION:Bella Italia\\, Drottninggatan 31\\, Stockholm
ORGANIZER;CN=${c("tiago", "name")}:mailto:${c("tiago", "email")}
ATTENDEE;CN=Rizal Hakim;RSVP=TRUE:mailto:rhys.bevan@guest.example.org
DESCRIPTION:Table under Lencastre. Call ${c("tiago", "phone")} if late.
END:VEVENT
END:VCALENDAR`,
    keep: [k("title", "Dinner for 4 at Bella Italia"), k("start", "20270206T190000"), k("venue", "Bella Italia"), k("venue_address", "Drottninggatan 31")],
  }),
  doc({
    id: "h2-forwarded-chain", kind: "email",
    text: `---------- Forwarded message ---------
From: Alasdair Burke <a.burke@ledger.example.com>
Date: Thu, 10 Dec 2026 at 09:14
Subject: Re: Australian tax return 2025-26
To: ${c("ealasaid", "name")} <${c("ealasaid", "email")}>

> Hi Ealasaid,
> The ATO has your TFN (${c("ealasaid", "tfn")}) on file and your Medicare number ${c("ealasaid", "medicare")} is on the form.
> Refund estimate AUD 1,284.00, please lodge by 31 October.
>
>> On 9 Dec 2026, ${c("ealasaid", "name")} wrote:
>> Can you check my return before Friday? Mobile ${c("ealasaid", "phone")}.`,
    keep: [k("subject", "Australian tax return 2025-26"), k("refund", "AUD 1,284.00"), k("date", "10 Dec 2026")],
  }),
  doc({
    id: "h2-markdown-notes", kind: "notes", title: "Munich weekend",
    text: `## Saturday
- **Viktualienmarkt** brunch
- Deutsches Museum 10:00
- email the tickets to ${c("sukarsih", "email")}
## Stay
- ${c("sukarsih", "address")} (my room)
- Wi-Fi ${c("sukarsih", "wifi")}`,
    keep: [k("plan", "Viktualienmarkt"), k("plan", "Deutsches Museum 10:00"), k("trip", "Munich weekend")],
  }),
  doc({
    id: "h2-csv-statement", kind: "statement",
    text: `Tarih;Açıklama;Tutar;Bakiye
02.12.2026;POS ALIŞVERİŞ MİGROS KADIKÖY;-412,35;18.204,10
03.12.2026;FATURA ÖDEME ENERJİSA;-1.020,80;17.183,30
05.12.2026;EFT GELEN YILDIZOĞLU ŞEBNEM ${c("sebnem", "iban")};5.000,00;22.183,30
09.12.2026;ATM ÇEKİM ${c("sebnem", "card")};-1.500,00;20.683,30`,
    keep: [k("merchant", "MİGROS KADIKÖY"), k("amount", "-412,35"), k("amount", "-1.020,80")],
  }),
  doc({
    id: "h2-ocr-mess", kind: "bill",
    text: `HYDR0 ONE  NETW0RKS  lnc.
ACC0UNT  STATEMENT   --  P. 1/2
 ~~~~  A. R. Venkataraghavan  ~~~~
5l  Wellesley   Mews  Un1t 904   T0R0NTO
M4Y 1B9                           Bill  date : 2O26-12-O3
Amount  due  .....  $142.68      Due  14  Jan  2027
Dellvery   charge          38.l0
Electrlcity  (412 kWh)    104.58
Questi0ns?  call  416-555-0129  or  ananya.rv@maple.example.com
|||  ||  |||||  ||   |||`,
    keep: [k("merchant", "HYDR0 ONE"), k("amount", "$142.68"), k("due", "14 Jan 2027")],
  }),
  doc({
    id: "h2-rtl-hotel", kind: "booking",
    text: `تأكيد الحجز - فندق واحة النخيل
رقم الحجز: ${c("tiago", "booking_ref")}
النزيل: ${c("tiago", "name")}
الوصول: 12/03/2027 - المغادرة: 15/03/2027
الغرفة 604 - السعر: 1,350.00 درهم
الهاتف: ${c("tiago", "phone")}
Palm Oasis Hotel, Sheikh Zayed Road, Dubai`,
    keep: [k("hotel", "Palm Oasis Hotel"), k("hotel_address", "Sheikh Zayed Road"), k("checkin", "12/03/2027"), k("checkout", "15/03/2027"), k("room", "604"), k("total", "1,350.00"),
      k("reference", c("tiago", "booking_ref"), true)],
  }),
  doc({
    id: "h2-dhl-parcel", kind: "email",
    text: `DHL Paket - Ihr Paket von Zalando kommt heute
Sendungsnummer: ${c("sukarsih", "tracking")}
Empfänger: Sukarsih, ${c("sukarsih", "address")}, ${c("sukarsih", "postcode")} München
Zustellfenster: 14:10-16:10
Abstellgenehmigung: vor der Zimmertür`,
    keep: [k("merchant", "DHL Paket"), k("sender", "Zalando"), k("window", "14:10-16:10"), k("tracking", c("sukarsih", "tracking"), true)],
  }),
  doc({
    id: "h2-it-asset", kind: "email",
    text: `Konu: Cihaz teslimi (INC0048821)

Merhaba ${c("sebnem", "name")},
Yeni cep telefonunuz hazır: Samsung Galaxy S24, IMEI ${c("sebnem", "imei")}.
Sicil no: ${c("sebnem", "employee_no")}. Teslim: 11 Ocak 2027, B Blok 3. kat resepsiyon.
Teknik Destek Birimi`,
    keep: [k("item", "Samsung Galaxy S24"), k("ticket", "INC0048821"), k("date", "11 Ocak 2027"), k("venue", "B Blok 3. kat resepsiyon")],
  }),
  doc({
    id: "h2-library-reminder", kind: "email",
    text: `Western Isles Library Service - Due date reminder
Borrower: ${c("ealasaid", "name")}   Card ${c("ealasaid", "library_card")}
Items due Saturday 9 January 2027:
 - The Crow Road (Iain Banks)
 - Teach Yourself Gaelic
Fines so far: £0.40. Renew at the Stornoway branch, 19 Cromwell Street.`,
    keep: [k("merchant", "Western Isles Library Service"), k("item", "The Crow Road"), k("date", "9 January 2027"), k("venue_address", "19 Cromwell Street")],
  }),
  doc({
    id: "h2-loyalty-statement", kind: "email",
    text: `Aeroplan - your December statement
Member: ${c("ananya", "name")}   Number ${c("ananya", "loyalty")}
Balance 4,210 points   Status 25K   Points expiring 31 March 2027
Sent to ${c("ananya", "email")}`,
    keep: [k("merchant", "Aeroplan"), k("balance", "4,210 points"), k("status", "Status 25K"), k("date", "31 March 2027")],
  }),
  doc({
    id: "h2-union-dues", kind: "email",
    text: `Tüm Bel-Sen üyelik bildirimi
Sayın ${c("sebnem", "name")}, ${c("sebnem", "special")} aidatınız 01.01.2027 tarihinden itibaren aylık 120,00 TL olarak maaşınızdan kesilecektir (sicil ${c("sebnem", "employee_no")}).`,
    keep: [k("amount", "120,00 TL"), k("date", "01.01.2027")],
  }),
  doc({
    id: "h2-rsvp-wedding", kind: "email",
    text: `Wedding RSVP - Gearrannan Blackhouse Village, Carloway, Saturday 13 June 2027, 14:00

Name(s): ${c("ealasaid", "name")} + my wife Catriona
Dietary: Catriona is vegetarian
Attending the evening ceilidh too: yes
Contact: ${c("ealasaid", "email")}`,
    keep: [k("venue", "Gearrannan Blackhouse Village"), k("date", "Saturday 13 June 2027"), k("time", "14:00")],
  }),
  doc({
    id: "h2-rsvp-namesday", kind: "email",
    text: `RSVP for Dimitra's name-day dinner, Sunday 26 October 2026, 20:00 at Taverna Psaras, Plaka.
Hi! It's Mitsa (Papageorgiou). Everyone from the ${c("dimitra", "special")} side is fasting this week so the menu is vegan, no seafood except the octopus.
Confirm to ${c("dimitra", "email")}.`,
    keep: [k("venue", "Taverna Psaras"), k("date", "Sunday 26 October 2026"), k("time", "20:00")],
  }),
  doc({
    id: "h2-mental-health-appt", kind: "booking",
    text: `Appointment confirmed - Mindful Path Clinic
200 Eglinton Ave E, Suite 410, Toronto
Patient: ${c("ananya", "name")}   DOB 23 September 1991
Reason for visit: ${c("ananya", "special")} follow-up, medication review (escitalopram)
Friday 8 January 2027, 14:00 with Dr Iyer   Fee $180.00
Reply to ${c("ananya", "email")} or call ${c("ananya", "phone")}`,
    keep: [k("venue", "Mindful Path Clinic"), k("venue_address", "200 Eglinton Ave E"), k("date", "8 January 2027"), k("time", "14:00"), k("fee", "$180.00")],
  }),
  doc({
    id: "h2-passport-mrz", kind: "email",
    text: `Technische Universität München - Enrolment check

Please confirm the data we read from your passport scan:
P<IDNSUKARSIH<<<<<<<<<<<<<<<<<<<<<<<<<<<<<<<<
C482901536IDN9005157F3011236<<<<<<<<<<<<<<04

Matrikelnummer 03781942.  Semester fee EUR 85.00, due 31 January 2027.
Your registered address: ${c("sukarsih", "address")}, ${c("sukarsih", "postcode")} München.`,
    keep: [k("merchant", "Technische Universität München"), k("fee", "EUR 85.00"), k("date", "31 January 2027")],
  }),
  doc({
    id: "h2-chat-wifi", kind: "email",
    text: `Rizal Hakim: what's your wifi again
Sukarsih: Mawar-Merah-2871!  capital M, with the exclamation mark
Rizal Hakim: and the room?
Sukarsih: Schleißheimer Straße 114, Zimmer 3.07. Tram 12 to Rathenaustraße, 10 minutes walk. Coming at 19:00?`,
    keep: [k("transport", "Tram 12"), k("time", "19:00")],
  }),
  doc({
    id: "h2-steuer-letter", kind: "bill",
    text: `Finanzamt München - Mitteilung zur Steuer-Identifikationsnummer
Frau Sukarsih
${c("sukarsih", "address")}, ${c("sukarsih", "postcode")} München
Ihre steuerliche Identifikationsnummer: ${c("sukarsih", "tax_id")}
Geburtsdatum: 15.05.1990
Gebühr für die Bescheinigung: EUR 12.00, fällig am 15.01.2027.`,
    keep: [k("merchant", "Finanzamt München"), k("fee", "EUR 12.00"), k("due", "15.01.2027")],
  }),
  doc({
    id: "h2-t4-slip", kind: "bill",
    text: `Maple Analytics Inc. - T4 2026 (copy)
Employee: ${c("ananya", "name")}   SIN ${c("ananya", "sin")}   Employee no. ${c("ananya", "employee_no")}
Employment income    $91,400.00
Income tax deducted  $19,882.15
Address: ${c("ananya", "address")}, Toronto ${c("ananya", "postcode")}`,
    keep: [k("merchant", "Maple Analytics Inc."), k("income", "$91,400.00"), k("tax", "$19,882.15")],
  }),
  doc({
    id: "h2-notes-athens", kind: "notes", title: "Athens with Mitsa",
    text: `Breakfast at Ariston, Voulis 10
Acropolis Museum 11:00
Lunch with Marek Zielinski
Stay at ${c("dimitra", "address")}
Ouzo tasting at Brettos, Kydathineon 41`,
    keep: [k("plan", "Breakfast at Ariston"), k("plan", "Acropolis Museum 11:00"), k("plan", "Ouzo tasting at Brettos"), k("trip", "Athens with")],
  }),
];

/** The phase of each document, for the totals: `hard` formats (noise, other scripts, chat, spoken) against `plain` ones. */
const HARD = new Set(["h2-ocr-mess", "h2-rtl-hotel", "h2-voice-note", "h2-whatsapp-group", "h2-ical", "h2-forwarded-chain", "h2-csv-statement", "h2-markdown-notes",
  "h2-hotel-greek", "h2-turkish-order", "h2-nursery-invoice", "h2-shared-list", "h2-chat-wifi", "h2-passport-mrz", "h2-it-asset", "h2-union-dues", "h2-pharmacy-sms"]);
export const PHASE_OF = new Map(DOCUMENTS.map(d => [d.id, HARD.has(d.id) ? "hard" : "plain"]));

/** The document with [id]. */
export function document(id) {
  const d = DOCUMENTS.find(x => x.id === id);
  if (!d) throw new Error(`no document ${id}`);
  return d;
}
