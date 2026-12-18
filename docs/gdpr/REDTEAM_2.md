# Red-team round R-02: a second hold-out

Round R-01's hold-out was used to fix the placeholder layer. R-02 asks how well that fix generalises to people and documents
neither round has seen. The author wrote it black-box: the layer's source and its docs were not read, only its output.
Nothing in production changed.

- People: `supabase/tests/gdpr/holdout2-personas.mjs`. Six invented people: Turkish (ş, ğ, ı), Greek (Latin and Greek script),
  Portuguese with two surnames, Indian with a middle initial, Scottish Gaelic, a single-word name. Reserved ranges where one
  exists; checksum-valid cards, IBANs, TC Kimlik, AFM, AMKA, NIF, NHS, TFN, Medicare, AHV, Steuer-ID, personnummer, SIN, IMEI, VIN.
  Plus Article 9: mental health, trade union, religion, sexual orientation (an RSVP), biometrics.
- Documents: `supabase/tests/gdpr/holdout2-documents.mjs`. 42 documents. 17 are tagged `hard` (OCR mess, right-to-left,
  voice note, WhatsApp, iCal, forwarded chain, CSV, markdown, Greek and Turkish and German and Swedish text).
- Test: `supabase/tests/gdpr-holdout2.test.mjs`. Same 16 paths, same capture, same scanner, same ratchet as
  `gdpr-holdout.test.mjs`. `GDPR_PRINT=1 node supabase/tests/gdpr-holdout2.test.mjs` prints the lists and totals (run it as plain
  `node`, `node --test` swallows the output of the after-hook).

The harness gives the layer no profile: it does not tell it who the member is, so a known-name pass, if production has one,
is not exercised (same as R-01). See "Design gaps".

## Totals

Counting is as the ratchet counts: one entry per (path, document, canary). "Unique" is the same (document, canary) across paths.

| | ratchet entries | unique |
| --- | --- | --- |
| Leaks (a canary reached the provider in clear) | 398 | 67 |
| Losses (a needed value gone, or an identifier not restored) | 39 | 11 |

Split by the verdict classes below (a regex or label fix, b inherent to pattern matching, c design gap):

| | a | b | c |
| --- | --- | --- | --- |
| Leaks, unique | 41 | 19 | 7 |
| Leaks, ratchet entries | 268 | 123 | 7 |
| Losses, unique | 9 | 1 | 1 |
| Losses, ratchet entries | 34 | 4 | 1 |

On the text paths a document holds 153 (document, canary) pairs; 59 of them (39 %) reached the provider in clear. Phase: `plain`
documents 174 leaks / 23 losses, `hard` documents 224 / 16 (the hard ones leak more per document: 17 documents, 56 % of the
leaks).

### Per path

| Path | docs sent / docs | canaries held | leaks | a / b / c | losses |
| --- | --- | --- | --- | --- | --- |
| inbox.classify | 38 / 38 | 158 | 60 | 41 / 19 / 0 | 7 |
| inbox.extract.text | 37 / 42 | 153 | 59 | 40 / 19 / 0 | 8 |
| inbox.extract.sidecar | 37 / 42 | 153 | 59 | 40 / 19 / 0 | 8 |
| inbox.batch | 37 / 42 | 153 | 59 | 40 / 19 / 0 | 8 |
| inbox.change | 26 / 30 | 109 | 38 | 25 / 13 / 0 | 2 |
| inbox.count | 42 / 42 | 177 | 60 (the classify set) | 41 / 19 / 0 | 0 |
| inbox.extract.file (bytes) | 42 / 42 | 177 unseen | 0 seen | | 0 |
| inbox.extract.page | 0 / 1 | | 0 | | 0 |
| receipt.booking | 26 / 26 | 106 | 39 | 20 / 13 / 6 | 4 |
| receipt.booking_image / _pdf / _count | 26 / 26 | 106 unseen | 0 seen | | 0 |
| receipt.grocery | 4 / 4 | 22 | 5 | 5 / 0 / 0 | 2 |
| receipt.grocery_image | 4 / 4 | 22 unseen | 5 (the OCR text that goes with it) | | 0 |
| receipt.bill | 5 / 5 | 24 | 11 | 9 / 1 / 1 | 0 |
| trip.generate | 2 / 2 | 6 | 3 | 2 / 1 / 0 | 0 |

Five documents never reach the provider on the Inbox paths (the sensitive gate holds them back): the pharmacy SMS, the NHS
letter, the mental-health appointment and the passport MRZ mail (`inbox.change` also skips them); the iCal file is handled before the
model. The same four are sent on `receipt.booking`, see class c. `inbox.extract.page` sent nothing for the one URL document.

### Per kind (unique leaks; held / leaked on the text path in brackets)

name 19 (32 / 17), postcode 7 (9 / 7), nickname 5 (5 / 5), address 6 (13 / 4), special (Article 9) 5 (5 / 5), wifi 3 (3 / 3), friend_name 3 (2 / 2), employee_no 3 (3 / 3),
child_name 2 (2 / 2), partner_name 2 (2 / 2), and one each of tax_id (4 / 1), dob (5 / 1), booking_ref (5 / 1), tfn, sin, biometric, library_card,
cashier_name, tutor_name, rx_no, passport, student_no.
Kinds the layer closed completely on this corpus: e-mail (16 held, 0 leaked), phone (16 / 0), card (4 / 0), IBAN (2 / 0),
national ID (3 / 0), AHV, IMEI, VIN, ski-pass, loyalty, tracking, key-safe code, ticket, vehicle plate, health ID, Medicare,
policy. Every reference or number with a recognised label held. The misses are almost all names, and numbers
behind a label the layer does not know.

## Top misses, each with a minimal example

Examples are the text as it reached the provider (after masking).

1. Names behind a label in a language the layer lacks. 10 documents. `Veli: Şebnem Yıldızoğlu`, `Teslimat: Şebnem Yıldızoğlu, …`,
   `Merhaba Şebnem Yıldızoğlu,`, `Sayın Şebnem Yıldızoğlu,` (Turkish); `Πελάτης: Δήμητρα Παπαγεωργίου (Dimitra Papageorgiou)` (Greek);
   `Versicherte: Dimitra Papageorgiou` (German); `النزيل: Tiago Miguel Ferraz Lencastre` (Arabic); `Borrower: Ealasaid NicLeòid`;
   `Seller is Tiago Miguel Ferraz Lencastre`; `Hi Ananya R. Venkataraghavan` after a greeting. Class a, one label each.
2. A middle initial splits the name. `To: ⟦NAME_1⟧ R. Venkataraghavan` (tutor invoice), `Organizer: ⟦NAME_1⟧ R. Venkataraghavan <…>`
   (calendar invite). Only the first word is masked; the surname with the initial is left. Class a.
3. Postcodes outside the UK/US/Spanish shapes, left behind when the street was masked. Canadian `M4Y 1B9` (three documents),
   Portuguese `4050-262`, Turkish `34710`, Greek `105 63`, German bare `80797`. 7 unique leaks. Class a.
4. Employee, card and student numbers behind a local label, and a label swallowed by a name. `Sicil no: TKB-30518`, `Employee no. EMP-204817`,
   `Card PL-2231-7708`, `Matrikelnummer 03781942`; and `Employee: ⟦NAME_1⟧ 528 103 963` where the name span ate the word `SIN` and
   left the Canadian SIN in clear. Class a.
5. Wi-Fi passwords. `The Wi-Fi is KalamataSun!2468`, `- Wi-Fi Mawar-Merah-2871!` (markdown notes, which also reach `trip.generate`).
   3 of 3 leaked on every path. Class a for the labelled forms (the chat reply `what's your wifi again / Sukarsih: Mawar-Merah-2871!` is b).
6. A label followed by a bracket. `NIF (248173952)`, `date of birth (16 April 1982)`, `TFN (482 719 369)` while `Medicare number ⟦NUM_1⟧`
   in the same sentence was masked. Class a.
7. Chat-export speaker tags. `[14/12/2026, 18:44:20] Ealasaid NicLeòid: …`, `Rizal Hakim: I'll do the drinks`, and the iCal
   `ATTENDEE;CN=Rizal Hakim`. The timestamped WhatsApp shape and the `CN=` parameter are fixed formats. Class a.
8. Named brand medicine and local street words. `Recept: Concerta 36 mg, 30 st` (the diagnosis was masked in the other documents),
   `Stay at Odos Ermou 48, 3rd floor`, `9 Rathad a' Chaladh` (Gaelic road), `Gül Sokak`. Also the biometric token
   `fingerprint enrolled (fp_enroll_9c41e7d2b8a3)`. Class a (a lexicon or a token shape each).

Partial masks the scanner does not count, but which show a part of the value: `Steuer-Identifikationsnummer: 64 ⟦PHONE_1⟧` (first
two digits), `Sendungsnummer: ⟦PHONE_1⟧ 55` (last two), `chassis YV1RS5A⟦NUM_1⟧`, `CN=⟦NAME_1⟧ Miguel Ferraz ⟦NAME_2⟧`. The
tracking number's tail also makes the restored value wrong (a loss).

## Over-redactions (losses)

11 needed values, 39 ratchet entries. All are on text paths unless noted.

- Merchant and venue addresses masked as a home address: `Rua do Almada 77` (workshop, Portuguese invoice), and on `receipt.booking`
  `1 Bloor St E` (pharmacy) and `200 Eglinton Ave E` (clinic). A street with a house number is treated as personal wherever it stands.
- `Total c/ IVA 23%` became `Total ⟦ADDRESS_3⟧%`: the tax label was eaten (class a).
- `Title: ⟦NAME_1⟧ weekend`: the city Munich was masked as a name, so the trip title was lost (class a).
- Order and receipt numbers masked: `Sipariş No: ⟦NUM_1⟧`, `Receipt ⟦NUM_1⟧` (receipt number and order number are needed to match a receipt
  to a purchase; masked without a way back). Class a.
- A business tax ID: `NIF ⟦ID_1⟧` for the garage (class b: it is an ID by shape, the layer cannot tell a seller's from a buyer's).
- `PAZARIM.COM` blanked in the classify excerpt (class c: the known "classify excerpt blanks link-shaped text").
- Not scored, seen in the masked text: the hospital's switchboard (`call ⟦PHONE_1⟧`), `name-⟦NAME_1⟧` for "name-day",
  `Dr ⟦NAME_2⟧`, `UID:⟦EMAIL_1⟧` in iCal (harmless).
- The identifier `PXV4TH` after an Arabic label and the tracking number `0034 … 55` count as losses, but they are the leak seen from the other side: an
  identifier that is not placeholdered cannot be echoed back and restored.
- Identifier keeps on receipt, bill and invoice documents were dropped from the corpus: the echo model returns placeholders only
  in a booking's reference field, so a masked identifier in those domains can never come back in this harness (it would be a
  harness loss, not a layer one).

## Verdict

### (a) A regex or label fix: 41 unique leaks (268 entries), 9 unique losses (34)

All of the list above except what follows. They are one rule each, but there are many of them and the next language will
bring its own: Turkish labels (`Veli`, `Teslimat`, `Merhaba`, `Sayın`, `Sicil no`, `Öğrenci`), Greek (`Πελάτης`, `Διεύθυνση`, `Odos`, the
`xxx xx` postcode), German (`Versicherte`, `Matrikelnummer`, bare PLZ plus street on its own line), Arabic (`النزيل`, `رقم الحجز`), an initial in a name,
postcodes (CA, PT, TR, GR, DE), bracketed labels, `Wi-Fi`/`WLAN` passwords, `Rx#`, `Card`/`Borrower`/`Seller`, the WhatsApp tag,
`CN=`, MRZ lines, Concerta and other brand medicines, the SIN label. Over-redaction fixes: a street name needs a business-name
or no-label guard; `c/ IVA 23%`; a city is not a surname after `Title:`.

### (b) Inherent to pattern matching: 19 unique leaks (123 entries), 1 loss (4)

- Bare first names in prose: `nappies size 5 for Defne`, `call Hulya about Thursday`, `It's Mitsa (Papageorgiou)`, `Catriona is vegetarian`.
- Nicknames: `Fıstık wants the strawberry one`, `pide bread for Babişko`, `Ealy you legend`, `Athens with Mitsa`, `Mitsa x`.
- A name with no label in noise or a bank line: `EFT GELEN YILDIZOĞLU ŞEBNEM …`, `~~~~ A. R. Venkataraghavan ~~~~` (OCR),
  `Sukarsih: Mawar-Merah-2871!` (an unlabelled chat line).
- Free-text Article 9 about people: `my wife Catriona` (sexual orientation in an RSVP, 2 documents), `the Greek Orthodox side is fasting`
  (religion), `Tüm Bel-Sen aidatınız` (a union by name, Turkish).
- The spoken digits `six nine four five five five oh one three eight` (the numerals written next to it were masked; the spoken form is not scored because the
  scanner cannot find it).
- A seller's business NIF (the one loss).

The layer cannot close these by rule without masking half of every sentence; they need either the member's own names given to
the layer, or a model-side instruction.

### (c) Design gap: 7 unique leaks (7 entries), 1 loss (1)

1. `receipt.booking` has no sensitive gate. The pharmacy SMS, the NHS letter, the mental-health appointment and the passport MRZ mail are
   withheld on every Inbox path and are sent on this one. Six leaks exist only there: the NHS address `9 Rathad a' Chaladh`, the MRZ name and
   passport number, the Matrikelnummer, the Rx number and the patient's name in the SMS; a health document is sent with
   fewer protections than the same document on the Inbox path. (Each also has an (a) fix, but exposure is the gap.)
2. `receipt.bill` masks differently from the Inbox: the OCR'd electricity bill's address `5l Wellesley Mews` leaks only there. Different
   normalisation per path; not checked further.
3. Opaque media. 42 file items, 26 booking images, 26 booking PDFs and 4 grocery images go to the provider as bytes; the scanner
   can only count them (177 canaries "unseen" on `inbox.extract.file`). This holds for R-01 too. It is the device-side redaction's job, not this layer's.
4. Not exercised: the harness never hands the layer the member's own name, e-mail, phone or address. If production does, the
   owner's own name in the 17 leaked name instances on the text paths would be closed by a known-value pass; if it does not,
   that pass is the cheapest fix for a large part of class a and b (names are 19 of 67 unique leaks).

## What to do first

Name labels per language and the middle-initial rule remove the most leaks per change; then postcodes and ID labels; then give the
member's own values to the layer. Pass `receipt.booking` through the same sensitive gate as the Inbox before any more rules.

## Method notes

- `pii` in the corpus is read off the text by the scanner, so it is exactly what the text holds under any spelling; `keep` entries are checked
  to be in the text by the corpus test.
- Corpus checks: every canary found is about someone the document holds, unique ids, 35 or more documents, and the common
  request checks (headers, no metadata, fixed system prompts) all pass.
- Checksum-valid values were generated, not looked up; none belongs to a real person.
