# Red team round 1 (R-01): the placeholder layer on documents it has never seen

Branch `local/gdpr-redteam`, cut from `claude/gdpr-sweep`. Measured only: no production code changed, no model call, no secret. The layer under test is `supabase/functions/_shared/pii/` (decision G-D1, `PII_LAYER.md`).

- Test: `supabase/tests/gdpr-holdout.test.mjs`. It is `gdpr-ai-egress.test.mjs` run on a new corpus: same fifteen AI paths, same captured requests, same scanner, same `KNOWN_LEAKS` / `KNOWN_LOSSES` ratchet. It passes at baseline; every entry is a miss to work down. `GDPR_PRINT=1` prints the lists and the totals below.
- People: `supabase/tests/gdpr/holdout-personas.mjs`. Six new people (Polish with diacritics, Welsh, Nigerian, hyphenated French, Japanese in romaji and kanji, lower-case handle-style), 65 canaries, none overlapping `personas.mjs`. New kinds: PPS, INSEE, codice fiscale, BSN, US passport, UK driving licence, student id, patient number, crypto wallet, IPv6, MAC, personal website, social handle, nickname, utility account and meter numbers.
- Documents: `supabase/tests/gdpr/holdout-documents.mjs`. 38 in phase A (written without reading the layer), 13 more in phase B (written after reading `PII_LAYER.md` "Limits" and `detect.ts`, then probing `tokenise` directly). 15 third-party canaries (courier, driver, host, landlord, vet, child, recipient, guests) and 7 obfuscated forms (zero-width, homoglyph, fullwidth, spoken) are scanned too.

A "leak" below is one ratchet entry: one canary kind of one person, in clear in one path's request for one document. A "loss" is one needed value missing from that path's request (a non-identifier: over-redaction) or missing after restore (an identifier). The same miss shows once per path that sends the document, so read the per-path figures as exposure, and the per-document lists as the number of distinct misses.

## Round R-02: the fixes (branch `local/gdpr-tokenise-2`)

The layer was changed after this report: every class the verdict below calls fixable was worked down, each rule with its own unit test on an invented example (`gdpr-pii.test.mjs`, "R-02"). The ratchet in `gdpr-holdout.test.mjs` now lists only the residue, each entry with its `// residue:` class (`PII_LAYER.md`, "Limits"). The egress corpus stays at 0 leaks and 0 losses.

| | Leak entries | Loss entries |
| --- | --- | --- |
| R-01 (this report; 651 listed after DV-01's label rule) | 659 | 127 |
| R-02 | 63 | 1 |

What is left: bare first names of people who are not members (44 entries, 7 distinct), a nickname (6, 1), a lower-case name with no label (6, 1), a spoken phone number (7, 1), and one classify loss that is the excerpt's link blanking, not this layer ("Amazon.co.uk"). In the Smart Inbox the owner's co-members are now known names (`20261218160000`), so a member's bare first name is found too; the hold-out harness passes no known names, so its count is the worst case.

## Totals

| Phase | Documents | Leak entries | Loss entries |
| --- | --- | --- | --- |
| A, black box | 38 | 380 | 77 |
| B, white box | 13 | 279 | 50 |
| Both | 51 | 659 | 127 |

Per path (leaks / losses):

| Path | A | B |
| --- | --- | --- |
| inbox.classify | 57 / 14 | 44 / 8 |
| inbox.extract.text | 59 / 14 | 45 / 9 |
| inbox.extract.sidecar | 59 / 14 | 45 / 9 |
| inbox.change | 32 / 10 | 22 / 6 |
| inbox.batch | 59 / 14 | 45 / 9 |
| inbox.count | 59 / n/a | 45 / n/a |
| receipt.grocery | 15 / 5 | 4 / 0 |
| receipt.grocery_image (OCR text rides along) | 15 / n/a | 4 / n/a |
| receipt.booking | 18 / 6 | 18 / 7 |
| receipt.bill | 2 / 0 | none sent |
| trip.generate | 5 / 0 | 7 / 2 |

Images, PDFs and the file-bytes path carry no text, so they are opaque here, as in the egress test.

Per canary kind, leak entries (phase A, then phase B):

| Kind | A | B | | Kind | A | B |
| --- | --- | --- | --- | --- | --- | --- |
| name | 137 | 65 | | friend_address | 8 | 0 |
| address | 60 | 12 | | landlord_name | 8 | 0 |
| postcode | 21 | 12 | | email | 8 | 5 |
| student_id | 14 | 10 | | door_code | 7 | 0 |
| crypto | 10 | 14 | | child_name | 7 | 0 |
| website | 10 | 6 | | guest_name | 7 | 6 |
| courier_name | 8 | 0 | | host_name | 7 | 6 |
| passport | 8 | 8 | | gate_code | 7 | 6 |
| booking_ref | 7 | 7 | | social | 7 | 7 |
| phone | 7 | 14 | | driver_name | 6 | 0 |
| special (Art 9) | 0 | 16 | | vet_name, recipient_name | 5 each | 0 |
| pps | 5 | 10 | | | |
| mac | 0 | 12 | | account_no, bsn | 5 each | 5 each |
| us_passport | 0 | 8 | | patient_id | 1 | 5 |
| guest_sunday, _friday, _ap, _comma | 0 | 7 each | | nickname, partner_name | 0 | 6 each |

Kinds with no leak on this corpus: card, IBAN, date of birth, UK driving licence (labelled), codice fiscale (labelled), IPv6 (labelled), UK NI number, an e-mail in plain form, labelled UK and French phones. Cards, IBANs and dates of birth held up best.

The sensitive gate held where it should: `h-dentist-appointment` (health data) is not sent on any of the four inbox extract paths. It still goes, placeholdered, to `receipt.booking`, which has no gate. A document with an IBAN is also stopped by the gate, which is why phase B's split-line test carries a card instead.

Wrapped lines leak too (phase B `hb-split-across-lines`): `Oluwaseun\nAdeyemi`, `seun.adeyemi\n@dock.example.com` and `PPS 4829173\nOA` come out unchanged, while a wrapped phone and street are found.

Not counted by the ratchet but real: a French social security number ("2 91 07 75 108 213 66") comes out as `2 91 ⟦PHONE_1⟧`. The sex digit and birth year stay in clear, and the scanner's 13-digit window does not see 4 digits. And `Terence ⟦NAME_1⟧`, `⟦NAME_1⟧ Dubois-Lacroix's guests` and `d​ariusz.wis​⟦EMAIL_1⟧` leave a first name or a name fragment next to the placeholder (a name is cut at a boundary it should not respect).

## Top misses, as unit-test strings

Each line is `input` then what `tokenise` returns now. A fixer can paste the input into `gdpr-pii.test.mjs` and assert the value is gone.

1. **A name beside a label the lexicon lacks, or in a table cell, or with a possessive.** About 200 name entries.
   - `Liable person: Dariusz Wiśniewski` is unchanged.
   - `Received from Dariusz Wiśniewski the sum of £725.00` is unchanged.
   - `Parent/guardian: Dariusz Wiśniewski` is unchanged; `Pupil: Kasia Wiśniewska, Year 4` is unchanged.
   - `Guests: Marie-Claire Dubois-Lacroix and Theo Marchetti` is unchanged.
   - `<tr><td>Guest:</td><td>Marie-Claire Dubois-Lacroix</td></tr>` is unchanged (markup between label and value).
   - `Name on booking\nDariusz Wiśniewski` is unchanged (label alone on its line).
   - `Your courier: Kwabena Mensah-Boateng`, `Seen by Anneliese Kruger MRCVS`, `I'm Bronwen Vaughan-Ellis, your host.` are unchanged.
   - `Say hi to Marie-Claire Dubois-Lacroix's guests` leaves `Dubois-Lacroix's` after the first name is replaced (the possessive).
2. **A bare first name or nickname in running text, or lower case.** `Cheers Dariusz`, `Contact Darek on the day`, `Pick up keys from Bronwen at the flat`, `Remind Gosia the gate code is 4821`, `Dinner with Sam at 8`, `Guest: mary jane watson`, `guest name: nakamura haruto`, `Title Mr First name Haruto Surname Nakamura` are all unchanged. This is the documented limit.
3. **Names made of words the layer treats as non-names.** `Guest: Sunday Okoro`, `Passenger: Friday Adeyemi` and `Guest: April May` are unchanged. `Guest: Gwilym ap Rhys` gives `⟦NAME_1⟧ ap Rhys`. `Guest: Müller, Hans` gives `⟦NAME_1⟧, Hans`.
4. **Welsh street types.** `Owner: Dariusz Wiśniewski, 12 Ffordd Glyndwr, CF24 3ZQ` replaces the postcode and leaves `12 Ffordd Glyndwr`. Same for `Stryd`, `Heol`, `Lôn` (`27 Stryd y Castell`, `5 Lôn Ddeiniol`). After an address label (`Address:`, `Deliver to`) the street is found, so only unlabelled lines leak.
5. **Crypto wallets, MACs, social handles, personal sites.** None has a detector.
   - `Pay in BTC to bc1q9d4t7m2xk0vhz6w3j8ce5pn4ra0yf2ugl7s3qd` and `0x7a3F9c2E41b8D05e6C9f1A27b3d84E0f5c6a91B2` are unchanged.
   - `wifi mac 00-00-5E-00-53-A7` and `device id 00005E0053A7` are unchanged.
   - `Twitter: @fernwanders_` and `find me on ig @fernwanders_ or tiktok fernwanders_` are unchanged.
   - `Portfolio: https://mc-lacroix-photo.example.org/portfolio` and `site: mc-lacroix-photo.example.org` are unchanged.
6. **National and institutional numbers under labels the lexicon lacks.**
   - `PPSN: 4829173OA`, `Personal Public Service Number: 4829173OA`, `PPS No. 4829173OA` are unchanged (but `Tax ref 4829173OA` becomes REF).
   - `BSN 284719365` and `Burgerservicenummer 284719365` are unchanged.
   - `N° INSEE 2 91 07 75 108 213 66` gives `N° INSEE 2 91 ⟦PHONE_1⟧`.
   - `Student No. 2210847`, `Matriculation number BU-2210847`, `Student number: u-2024-30715`, `Student ID checked: BU-2210847` are unchanged.
   - `Hospital number: RXH-7730914`, `Patient ID: W4417926`, `Hospital/patient no: W 4417 926` are unchanged.
   - `Account no: SE-48820937` and `Customer account: SE-48820937` are unchanged (but `Account number: 48820937` works).
   - `Pass no TK4429815`, `ID checked: TK4429815`, `Passport scanned at check-in: TK4429815 (JPN)`, `DL no WISNI905231D99AB`, `Licence WISNI 905231 D99 AB` are unchanged; `Passport: TK4429815` works.
7. **Obfuscated contact details.**
   - `Tel: 07700​900124` (zero-width space) is unchanged.
   - `Tel: ０９０－５５５０－１４２３` (fullwidth) is unchanged.
   - `my number is oh seven seven double oh nine double oh one two four` is unchanged.
   - `d​ariusz.wis​niewski73@exаmple.net` gives `d​ariusz.wis​⟦EMAIL_1⟧`, a name fragment in clear.
   - `dariusz dot wisniewski73 at example dot net` leaks the local part.
8. **Non-Latin names, addresses and labels.** `お客様: 中村 陽翔 様`, `ご宿泊者名: 中村 陽翔 様 (ナカムラ ハルト)`, `〒150-0002 東京都渋谷区渋谷2-14-7 サンライズ302` are unchanged (the name pattern needs an upper-case letter; no CJK street types or labels). `予約番号 HR2QZ9` is unchanged, so the booking reference leaks and is not restored (a loss).
9. **Door, gate and lockbox codes.** `gate code 4821`, `Gate code: 4821`, `door code 7392`, `Entry code is 7392, lockbox` are unchanged. The one hit in the corpus was an accident: `gate code 4821, ring Gosia` becomes `gate code ⟦ADDRESS_1⟧` because "ring" is a street word.
10. **Article 9 outside the lexicon.** `my back is bad`, `requires latex-free gloves`, `She is on warfarin`, `I have sickle cell trait and I am on warfarin` are unchanged. `latex allergy`, `tree nut allergy`, `EpiPen`, `coeliac`, `halal`, `pacemaker`, `wheelchair` are caught.

Further misses with the same cause as above, from the corpus: an unlabelled postcode line after a person in a letterhead (`Prydderch Welsh Tuition` invoice: address and postcode kept as a business letterhead); a sole trader's own name inside a trading name; `Signed: D. Wiśniewski` is caught but `Landlord: Terence Abernethy-Cole` is not.

## Over-redactions: business information lost

All of these arrive at the model as a placeholder, so the feature reads less than it needs. Under G-D1 an identifier is restored after the reply, but the model still cannot reason on it.

| Lost | Example input then output | Cause |
| --- | --- | --- |
| Order total | `Total paid: £68.85 via PayPal` gives `£68.⟦ADDRESS_1⟧` | "via" is a street word (Italian) after a number. A price is destroyed. |
| Event name | `GREEN FIELDS FESTIVAL 2027` gives `⟦ADDRESS_1⟧` | "Fields" is a street word, "2027" reads as a house number. |
| Hotel and venue addresses | `THE LANGHAM, LONDON   1C Portland Place` gives `⟦ADDRESS_1⟧`; `Rua das Flores 88` (a rental's address); `14 place Bellecour` (a doctor's practice); `1 Castle Street` (a tour's meeting point); `34 Cowbridge Road East` and `1 Cathedral Road` in notes; `hôtel Estrela Azul, Rua da Madalena 214` after a lower-case "hôtel" | An unlabelled street is personal unless a recognised business name comes first. 12 of the loss entries. In trip notes the address is blanked outright (`trip.generate`). |
| Business postcode | `Cardiff Airport, Rhoose, CF62 3BD` gives `⟦POSTCODE_1⟧` | A postcode is personal unless the line is a recognised business line. |
| Order, item and parcel numbers | `Order # 204-7731850-6620913`, `Item number: 314422890175`, `ref 3320 8841 77`, `Your order 88213-C` give REF or NUM | Merchant references are treated as personal references. About 30 entries; they are not identifiers the person owns, and the model needs them to match a later notice. |
| Business names read as a person | `Cathays Veterinary Clinic` gives `⟦NAME_1⟧ Veterinary Clinic` (after "transfer to Cathays Vet Ltd" the name is replaced "wherever else it appears"); `Booked with Thomas Cook Travel`; `Tour with Wild Wales Adventures`; `Walking tour with Real Madrid Tours`; `Paid with Apple Pay`; `Served by Self Service Kiosk 4`; `Transfer to Cardiff Airport Terminal`; `Your driver was Toyota Prius`; `From: DPD Parcel <…>` | The "with", "served by", "transfer to", "your driver was" and header phrases take capitalised words as a name. The stop-word list is bounded. |
| A pet's name | `Patient: Mochi (cat, 6y…)` gives `Patient: ⟦NAME_3⟧ (cat…` | "Patient" is a name label. |
| Merchant in classify only | `Amazon.co.uk` (`inbox.classify`, first line dropped by `minimalText`) | The excerpt drops "suspect lines". |
| Identifier not restored | `reference=PJ5HX3` in an HTML e-mail; `reference=HR2QZ9` in a Japanese booking | The reference sits in a URL path or after a label the layer does not know, so it is in clear and the placeholder the model needs is absent. A leak and a loss together. |

Kept correctly on this corpus: dates, times, flight and train numbers and seats (`AF 1481`, `TP 437`, `14C`), totals and line prices, hotel names, merchants and their phones when labelled as business. `Hotel Estrela Azul, Rua da Madalena 214, Lisboa` and `Cathays Veterinary Clinic\n41 Crwys Road` are kept (business first).

## Verdict: what a regex layer can and cannot fix

**Cannot be fixed by regex (accept, route elsewhere, or add a model-side or device-side step):**
- A bare first name, nickname or lower-case name in a sentence (`Cheers Dariusz`, `Gosia`, `Darek`). There is no label, shape or checksum. Options: pass `knownNames` from the account and its trip members (already supported), and accept the rest as a residual risk in `PRIVACY_REVIEW.md`.
- Names that are ordinary words (`Sunday`, `Friday`, `April`, `Rose`), because the same words are days, months and flowers. A label-anchored rule (`Guest:` plus up to three words) can catch most when the label is present.
- Spoken digits and spelled-out e-mail (`oh seven seven double oh…`). A bounded number-word grammar helps for phones, but the long tail is open.
- Free-text health beyond a lexicon, and any person-describing sentence.
- Which of two business-looking lines is a person's own trading name or home address (the `Prydderch Welsh Tuition` letterhead).
- Whether an unlabelled address is a hotel or a home. Any rule trades leaks against over-redaction.

**Can be fixed by regex, lexicon or normalisation (the bulk of the 659 entries):**
- Welsh, Irish and other street types (`Ffordd`, `Stryd`, `Heol`, `Lôn`, `Fflat`, `Sráid`): one lexicon edit.
- More name labels (`Liable person`, `Received from`, `Parent/guardian`, `Pupil`, `Landlord`, `Guests`, `Your courier`, `Seen by`, `I'm … your host`, CJK `氏名`, `お客様`, `ご宿泊者名`, `様`), a label alone on its line, a value after markup (`</td><td>`), the possessive `'s`, a comma form (`Müller, Hans`), `ap`/`ab` and similar particles.
- Join a value broken across lines after a name, e-mail or PPS label (the phone and card rules already do).
- Strip zero-width and bidi characters and apply NFKC before detecting, then map offsets back. This covers fullwidth digits, homoglyphs after a confusables fold, and the partial `…wis​⟦EMAIL_1⟧` fragment.
- New shapes: Bitcoin (`bc1…`, base58) and Ethereum (`0x` plus 40 hex) wallets, MAC addresses, `@handle` after a social label or in running text, and a URL host on a personal-site list or after "portfolio/site/website". The shapes are unambiguous.
- More id labels with their checksums: PPSN (mod 23), BSN (11-proof), INSEE (key 97, and make the whole 15 digits one span so the phone rule cannot eat the end), student, matriculation, patient, hospital and MRN numbers, `Pass no`, `ID checked`, `DL no`, `Account no` with a letter prefix, MPAN.
- Door, gate, lockbox and entry codes after those words.
- Over-redaction: do not read `via` as a street when a currency amount or a payment word precedes it; require a street type to sit next to a capitalised name for "Fields", "Ring", "Close", "Row"; keep an address after a lower-case `hotel`/`hôtel`/`hostal`; keep `Order #` and item, parcel and tracking numbers that a merchant issued unless they sit beside a person; add `Pay`, `Kiosk`, `Airport`, `Travel`, `Tours`, `Adventures`, `Clinic`, `Terminal` to the non-name stop list, and stop the "name seen once, replace everywhere" rule from spreading across a longer business name.
- Pet names: skip the name label when the next word is followed by `(cat`, `(dog` or a species.

A regex pass can plausibly take both the leak and loss lists down by two thirds. The remaining third is first names in prose, spoken numbers, free-text health and the address that could be a hotel or a home. That residue needs either an owner decision to accept it or a different mechanism (a model-side redaction pass on a private endpoint, or a device-side step that reuses `detect` before upload).

## Reproduce

```
node --test --test-concurrency=1 supabase/tests/gdpr-holdout.test.mjs
GDPR_PRINT=1 node --test --test-concurrency=1 supabase/tests/gdpr-holdout.test.mjs   # lists and totals
```

When a miss is fixed the test fails with "fixed, so remove from KNOWN_LEAKS" until the entry is deleted: that is the ratchet working.
