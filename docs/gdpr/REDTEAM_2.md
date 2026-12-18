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

## Outcome (round R-03)

Round R-03 fixed classes a and c and the losses, on the rules' own invented examples (`gdpr-pii.test.mjs`, "R-03 …"), never
on the hold-out's strings: no person's name, number or address from `holdout2-*.mjs` is in production code. The harness now
passes the member's own display name and e-mail as known names on the Inbox and parse-receipt paths, as production does (the
member is the person the document holds most canaries of), and keeps a run with none (`<path>.nonames`) for the worst case.
Hold-out 1 runs the same way. Measured with `GDPR_PRINT=1 node supabase/tests/gdpr-holdout2.test.mjs`.

| Hold-out 2 | Before | After, known names (production) | After, no names |
| --- | --- | --- | --- |
| Leaks, unique (a / b / c) | 67 (41 / 19 / 7) | 14 (0 / 14 / 0) | 18 (0 / 18 / 0) |
| Leaks, ratchet entries | 398 | 91 | 115 |
| Losses, unique | 10 (9 a, 1 b) | 1 (a choice, below) | 1 |
| Losses, ratchet entries | 38 | 6 | 6 |

Every remaining entry is marked `// residue:` (PII_LAYER.md, "Limits"): bare first names of people who are not the member (4),
nicknames (5), free-text Article 9 (4), a secret given in a chat reply with no label (1), and, with no names only, the member's
own name with no label (4: the bank line, the OCR noise, "Mitsa (Papageorgiou)", the voice note's "this is …"). One class b
entry closed by rule: the untimestamped chat's speaker ("Sukarsih: …"). Hold-out 1: 10 unique leaks (63 entries) before; 8 on
the Inbox paths with known names (the member's own bare name in two notes closes), 10 with none; no loss either way. The egress
corpus stays at 0 leaks and 0 losses, and the redaction plan's shared vectors are unchanged.

What closed which finding:

- **Names (a):** labels in Turkish, Greek (both scripts), Arabic (with an Arabic-script value too) and Portuguese; German
  insurance and English finance roles; `Seller is`, `Organizer:`; greetings in those languages and after a sentence's end
  (`#1482: Hi …`); a middle initial; a name in brackets after a name; chat-export speakers (`[date, time] Name:`, and plain
  `Name:` when two speakers each write two prose lines); iCalendar `CN=`; a sole trader's `From:` line. An id's label after
  a name ends it, so `Employee: … SIN 528 …` gives both. Known names: Greek and Cyrillic in Latin letters, and a member's
  e-mail as initial and surname.
- **Postcodes (a):** Canadian `A1A 1A1` everywhere; Portuguese, Greek and Swedish, Polish, Brazilian and bare five- or
  six-digit codes only beside a personal street, under one or after an address label (never a year).
- **Ids (a):** check digits for SIN, TFN, Medicare, Steuer-ID, AHV, personnummer and VIN; labels for those and for AFM, TC
  Kimlik, employee, staff and `sicil` numbers, Matrikelnummer, library cards, an Rx number, an IMEI (above the card rule);
  passport MRZ lines; an opaque `fp_enroll_…` token; a value in brackets after its label.
- **Secrets (a):** a new `SECRET` kind, never restored (no schema field takes one; the booking prompt forbids one): Wi-Fi,
  WLAN, password, passcode and PIN values that read as secrets; entry codes moved here from `ID`.
- **Lexicon and streets (a):** ADHD medicines; a dosed prescription cue in the languages where it also means "recipe";
  `Odos`, `Rathad`, `Sokak`, `Caddesi`, `ul.`, Scandinavian compounds; `No: 17` house numbers; `Daire` and `3rd floor`.
- **c1, `receipt.booking`:** strict mode, chosen over a refusal (PII_LAYER.md, "Strict mode"). A booking text the Inbox's gate
  would stop is placeholdered more strictly: name-like runs, numbers that are not dates, times, prices, flight or train
  numbers or a venue's room or gate, and specialty words. The pharmacy SMS, the NHS letter, the mental-health appointment and
  the passport MRZ mail go strict on this path and keep every needed value (date, time, clinic, room, city); all their
  canaries are held. `gdpr-booking-strict.test.mjs` tests both outcomes on one invented letter: the strict read on
  parse-receipt and the Inbox's refusal.
- **c2, `receipt.bill`:** the paths differed because the Inbox's `prepareSource` collapses runs of white space before
  placeholdering, while parse-receipt placeholders the OCR text as printed; the street rule allowed two spaces at most
  between a street's words, so `Wellesley   Mews` was missed on the bill path only. It now reads up to three (an OCR
  column's padding). Folding wide gaps for every rule was tried and dropped: it joined a name to the next column's label.
- **c3, known names:** above.
- **Losses:** receipt and order numbers are kept (`Receipt …`, `Kvitto`, `Sipariş No`); a company's tax number after its
  legal form is kept (the class b loss); `c/ IVA 23%` is a rate, not a street; a letterhead under a document title or with
  a legal form and tax number, and `Appointment confirmed - … Clinic`, keep their streets; a shop's `Pick up by Dec 22 at …`
  keeps its street; a city an e-mail spells is a name only in a person context (`Munich weekend`); the Arabic booking label
  and the German parcel label make the reference and the tracking number restorable.

One loss is new and kept on purpose: the Swedish pharmacy receipt's `Concerta 36 mg, 30 st` is an item the corpus wants in
clear, and an Article 9 medicine the brief wants hidden. It is a `HEALTH` placeholder, restored in the reply, so the receipt
line still reaches the person; the ratchet lists it as `// residue: Article 9 placeholder over a plain item`.
