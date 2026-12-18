# The personal-data placeholder layer (decision G-D1)

Code: `supabase/functions/_shared/pii/` (`detect.ts`, `tokenise.ts`, `lexicon.ts`). Tests: `supabase/tests/gdpr-pii.test.mjs` (detectors, round trips, ReDoS) and `supabase/tests/gdpr-ai-egress.test.mjs` (every AI path, the ratchet).

## Design

Before a model call the outgoing text goes through `tokenise(text, ctx)`. Each personal value becomes a typed placeholder, so the provider never sees it. The map from placeholder to value stays in memory for that request. After the call, `restore(reply, map)` walks the reply's strings and puts the values back, before anything is validated or stored. The person still gets every value. The validators still check every quote against the original text.

- `detect(text, ctx?, timings?, clock?) -> Span[]` returns `{start, end, kind, value}` in order, never overlapping. Indices are UTF-16 code units of the input.
- Before any detector runs, the text is folded (R-02): invisible characters go (zero-width spaces and joiners, bidi controls, word joiners, the BOM, a soft hyphen), every other character is NFKC-folded (fullwidth `０９０－５５５０` reads `090-5550`, a non-breaking space a space), and `‐` `‑` read `-`. The Spanish ordinals `º` `ª` stay. Each folded code unit keeps its original range, so a span maps back to the original text: a value is restored as it was printed, and a redaction plan draws on the original line.
- `tokenise(text, ctx) -> {text, map}`. It is deterministic: the same text and context give the same placeholders.
- `placeholders(text, ctx) -> {text, map, spans}` is tokenise's result with each span's label (its placeholder, or a card's mask). The photo redaction plan uses it, so a label drawn on a photo is the placeholder the scan's text gets (`IMAGE_REDACTION.md`).
- `restore(value, map)` returns a new value. `restoreJson(text, map)` does the same for a reply that is still JSON text.
- `blank(text, ctx, "…")` replaces every span with the mark and keeps no map (trip-ai).
- `ctx.knownNames` takes names or e-mail addresses of people known to be involved. Each is found however it is spaced, cased or accented, including "ü" written as "ue". A known first name found alone takes the surname words after it ("Ana" known, "Ana Ruiz-Vidal's" in the text).

## Where it runs

| Path | Sent | Restored |
| --- | --- | --- |
| inbox classify | the placeholdered text, suspect lines dropped, links kept as scheme, host and path (the query and fragment are `⟦QUERY_n⟧`, a labelled personal website stays a placeholder; only `javascript:`, `data:`, `tel:`, `mailto:` and similar links are blanked), at most 2,000 characters (`prompts.ts` `minimalText`, `trip-ai/sanitize.ts` `withHosts`) | the quote is checked against the excerpt with its placeholders restored |
| inbox extract: text, sidecar, guided one-pass | the placeholdered `Title:`, `Link:` and text (`router.ts` `extractionContent`) | `router.ts` `interpret`, before `validateDraft` |
| inbox change | the same | `routeChange`, before `validateChange` |
| inbox overnight batch | the same body in Message Batches | `resumeOvernight` rebuilds the map from the stored item (nothing is kept). The state carries `pii`, a 64-bit digest of what was sent. If the rebuilt text differs (a deploy changed a detector), nothing is restored: the import goes to review, uncharged. |
| inbox `count_tokens` | the same body as the call it prices | n/a |
| parse-receipt (grocery, bill, booking) | `ocrText` or `text`, placeholdered (`mode-scan.ts` `placeholderBody`). The caller's Auth e-mail and display name are known names. | `scanWithMode`, before the mode's parser |
| inbox known names (all inbox paths above) | the owner's display name and e-mail, and the display names of the people who share a live list or trip with the owner (`inbox_worker_load` `known_names`, `20261218160000`, at most 20), as `knownNames`. Only `detect` reads them: never sent, logged, stored or carried. A member's bare first name in a note ("Remind Ottilie …") becomes a placeholder. A known name that is also an ordinary word or brand (`lexicon.ts` `COMMON_WORD_NAMES`, about 60: Mark, Rose, Olive, Will, Grace, Amber, Jack, Bill, Art, Summer, Apple…) is a placeholder only in a person context: after a name label, a greeting or "with / from / for / ask / remind / call / text / ring", before a capitalised surname, or alone on its line. "Rose wine" and "Bill total" are kept; "Remind Rose" and "Dinner with Mark Ellery" are not. A full known name ("Rose Marchetti") is always a placeholder. | as above |
| parse-receipt, a photo the device redacted | the photo with the plan's runs painted on the device, and its `ocrText` placeholdered as above (`IMAGE_REDACTION.md`) | as above; a label the model copies off the photo is restored too |
| trip-ai | trip, stop, place and plan names, every span blanked as "…" before the old rules (`sanitize.ts` `outgoing`) | nothing: the reply proposes new places and needs no value from the trip. Restoring could only put a name into a reason every member reads. The `PERSONAL` filter on reasons stays. |

Images and PDFs from today's apps go as they are. A device can now redact a photo first, with spans the server finds (`parse-receipt` `mode: "redact-plan"`, `IMAGE_REDACTION.md`); the apps don't do it yet.

## Detectors

Every detector is general: it works from labels, shapes, checksums and a bounded lexicon, in English, Spanish, German, French and Italian, with Dutch, Welsh, Irish and Japanese labels and street words since round R-02. None names a person. Each rule has a unit test with its own invented example (`gdpr-pii.test.mjs`), never a hold-out document's.

| Kind | Placeholder | How it is found |
| --- | --- | --- |
| email | `EMAIL` | the plain form; obfuscated `name [at] host [dot] org` and `(at)`/`(dot)`; bare `at`/`dot` only before a known top-level domain, the local part spelled out too (`ana dot ruiz at host dot com`); an address broken across two lines at its `@` |
| phone | `PHONE` | runs of digit groups: international (`+`, `00`); national with a leading 0 (9 to 12 digits); US 3-3-4; Spanish 3-2-2-2 and 3-3-3; any 7 to 15 digits after a phone label, a line break included. Dates, times and amounts are never joined to a run. A phone right after a business label ("Hotel tel:", "Reception:") is kept. |
| card | `•••• 1234` | Luhn-valid runs of 13 to 19 digits in any grouping, a line break included. Never restorable. |
| iban | `IBAN` | mod 97, with the country's length when known |
| bank | `BANK` | labelled sort codes, routing numbers and account numbers (a letter prefix too: `Account no: SE-48820937`; `acc`, MPAN and meter labels); crypto wallets: bech32 (`bc1…`) by its checksum, or beside a crypto word when the checksum fails; Ethereum (`0x` and forty hex digits) by shape; base58 (`1…`, `3…`) beside a crypto word |
| id | `ID` | a UUID; UK NI (the shape, and QQ, HMRC's published example prefix); DNI and NIE (checksum letter); SSN (dashed, invalid areas excluded); NHS and CHI (mod 11, unlabelled 3-3-4, or labelled); codice fiscale; Irish PPSN (mod 23); Dutch BSN (eleven-test, printed 4-2-3, or labelled); French INSEE / NIR (key 97, one span); the UK driving licence shape; labelled passport, identity, licence, tax, PPS, BSN, INSEE, student, matriculation, patient, hospital, MRN, `pass no`, `DL no`, `ID checked` and device ids (up to four words between a label and its colon: `Passport scanned at check-in: …`); a check letter wrapped onto the next line; MAC addresses; a personal website after its label (portfolio, website, site, homepage, blog, `Contact:` with a link); an entry code after gate, door, lockbox, key safe, alarm or intercom |
| dob | `DOB` | a date after a date-of-birth label, numeric or with month names |
| ip | `IP` | IPv4 by octet; IPv6 with `::` or eight groups |
| plate | `PLATE` | the current UK format; any format after a plate label |
| ref | `REF` | the value after a booking, PNR, confirmation, order, ticket, e-ticket, loyalty, membership or frequent-flyer label (about 130 labels, with Dutch and Japanese `予約番号`), or inline ("your booking X7K9QZ") when it holds a digit; a boarding pass's bar-code PNR; after markup (`Reference:</td><td>…`). A value found once (a reference, an id, a wallet, a handle, a website's host) is replaced wherever else it is printed, a link's path included. A merchant's order, item, parcel or tracking number (mostly digits: `Order # 204-7731850-6620913`, `ref 3320 8841 77` on a parcel line) is kept, as the model matches a later notice on it; a short code with letters after "Order" is still a reference. Invoice numbers (and a "ref" that repeats one), flight and train numbers, seats, dates, times and amounts are never refs. |
| name | `NAME` | about 170 field labels (Guest, Passenger, Titular, Gast, Nom, Ospite, Naam, `氏名`, `お客様`, `ご宿泊者名`…), numbered (`Guest 2:`), with markup before the value; roles and relations that need a colon (tenant, landlord, pupil, parent/guardian, liable person, employee, courier, vet, waiter…); lists after a label (`Guests: A and B`); a surname first (`Guest: Lindqvist, Sara`); a given name and a surname on two lines under a label that ends its line; English days and months as name words in a labelled field (`Guest: Sunday Adebanjo`, never before a date); a lower-case name filling a name field (`first name: haruto`); particles `ap`, `ab`, `ní`, `al-`; phrases ("served by", "booked under", "seen by", "received from", "card for", "your driver was", "transfer to"); introductions ("my name is", "I'm X, your host"); greetings and thank-yous, a line-start "cheers X"; "X's birthday" and other life events; honorifics; a signature after "Best regards,"; "with" and two name words; an e-mail header; `SURNAME/GIVEN`; a boarding pass's name field; a name column in a table; an account holder beside an IBAN or under "To:" above one; a name alone above a personal address; a Japanese name with 様; a social handle (`@handle`, or after a network's name); a name found once, wherever else it appears; known names; names an e-mail address spells. A name is cut at the first word of a bounded list of words that are not names (roles, businesses, food, days, family words). A name that runs into a business word ("Thomas Cook Travel", "Apple Pay", "Riverside Vets Ltd") or starts with a car make ("Skoda Octavia") is not a person; nor is a name label's value followed by a species (`Patient: Biscuit (dog, …)`). |
| address | `ADDRESS` | a street from its type word (about 125, in nine languages with Welsh, Irish and Scots, plus German and Dutch compounds), with its house number and any unit (Apt, Flat, Fflat, 4º B, 3F2). Names follow a type word only for types that come first in their language (`Calle`, `rue`, `Via`, `Stryd`, `Heol`), so an event title ("GREEN FIELDS FESTIVAL 2027") is no street; `via` only with its number after it ("£68.85 via PayPal" is a payment). A house number is never a date, a time, an amount or a price. It is personal when labelled (`Home:` too), in a block after Bill to, Ship to, Account holder, Liable person or Owner, carrying a unit, after a person's name, or unlabelled with no business before it. It is kept after a business label or a place someone visits ("meeting point 1 Castle Street", "museum at …", "Dinner at …", "the flat is at …", not after "my" or "our"), after a business name and a comma that is not a person's, after a practitioner ("Dr Lemaire, 14 place Bellecour"), or in a letterhead (on its own line, or after the business on the same line: "THE LANGHAM, LONDON   1C Portland Place"). A Japanese address (prefecture, ward, block numbers, building and room) is personal unless a letterhead. City and country stay. |
| postcode | `POSTCODE` | UK, Irish Eircode, US ZIP+4 and state ZIP, five digits before a city (DE, ES, FR, IT), Dutch, Japanese `〒123-4567`. Personal on a personal line or on the line under a personal street; kept on a business line, after a venue word on its line ("Cardiff Airport, Rhoose, CF62 3BD") or in a letterhead. Alone, a UK, Irish or US code is personal and a five-digit city code is kept. |
| query | `QUERY` | a link's query and fragment. Scheme, host and path stay. |
| health | `HEALTH` | Article 9: allergies and intolerances, access needs, pregnancy, religion-linked meals, about 90 conditions (R-02 added sickle cell, thalassaemia, haemophilia, Crohn's, lupus, migraine, slipped disc and others), devices and needs (latex-free, nitrile only, inhaler, CPAP, catheter), and medication: about 65 prescription-only medicines by name alone (warfarin, metformin, insulin, apixaban, sertraline…; never an over-the-counter one a receipt prints, such as paracetamol, ibuprofen, omeprazole or cetirizine), or any word after an Rx or prescription cue, or one of 56 drug-class suffixes with a dose. A body part and its state ("my back is bad", "her knee is sore", "a bad hip"), from two bounded lists. About 330 alternatives in seven categories, all in `lexicon.ts` `HEALTH`, `BODY_PARTS` and `BODY_STATES`. |
| number | `NUM` | any other run of ten or more digits |

No new kind was added in R-02, so the redaction plan's `kind` list (`IMAGE_REDACTION.md`) is unchanged: a crypto wallet is `bank`; a MAC address, a personal website and an entry code are `id`; a social handle is `name`.

## Placeholder grammar

`⟦KIND_n⟧`. `KIND` is one of the labels above, and `n` counts from 1 per kind in order of first appearance. The same value (case and spacing aside) gets the same placeholder within a request. A `⟦` or `⟧` already in the input becomes `[` or `]`, so the input can't forge a placeholder. The prompts tell the model to copy a placeholder exactly where its value belongs, and never to invent one.

## Restore rules

- Every string in the reply is walked; keys and non-strings are unchanged.
- A known placeholder becomes its original. Spaces inside the brackets are tolerated.
- An unknown placeholder (the model's invention) and stray brackets are removed, and the spaces around them tidied.
- A card mask stays a mask.
- The map can't be printed: `JSON.stringify`, `String` and `inspect` give `[pii map: not printable]`. It is never logged, stored or sent.

## The sensitive gate (AI-07)

`classify.ts` `sensitiveGate` reads identity and legal from the original text, because they describe what the document is. It reads bank and health from the placeholdered text, and an Article 9 placeholder counts as a weak health sign. So a sole trader's invoice with the payee's IBAN and sort code goes through, and its supplier, number, total and due date are read. A bank statement (its balances) is still stopped, and so is a pharmacy receipt (NHS number, patient) or a clinic letter. A shopping note naming a medication never needed a model: the list adapter reads it deterministically, flagged for review.

## Exceptions (outside the ratchet)

- **The invoice's payee bank details** (IBAN, sort code, account) are placeholdered, but `INVOICE_SCHEMA` has no field for them and its prompt forbids bank details, so no restore can bring them back. Adding a field is an owner decision.
- **Images and PDFs** (60 parts on the corpus, plus 25 in `count_tokens`) are opaque to the server. A photo the device redacted first is a "redacted image" stub in the harness, its painted lines scanned apart: 0 opaque parts and 0 leaks on the 16 receipt, bill and booking documents (`IMAGE_REDACTION.md` §10). PDFs and inbox files stay opaque.

## Limits: what a regex can't promise

Measured on the red team's hold-out corpus (`gdpr-holdout.test.mjs`, 51 documents it was never built against, `docs/gdpr/REDTEAM_1.md`). After round R-02 every remaining entry of its ratchet carries a `// residue:` class, and `GDPR_PRINT=1` writes the class back. An entry counts once per AI path that sends the document, so the distinct misses are fewer.

| Residue class | Entries | Distinct misses | Example |
| --- | --- | --- | --- |
| A bare first name in running text, of someone who is not a known member | 44 | 7 | "remind Gosia the gate code", "ring Gosia", "pick up keys from Bronwen", "lunch with Marie-Claire and Theo" |
| A nickname in running text | 6 | 1 | "text Darek when we land" |
| A lower-case name with no label | 6 | 1 | a note titled "fern okoro lisbon weekend" |
| A number spoken as words | 7 | 1 | "oh seven seven double oh nine double oh one two four" |

Not chased, because every rule that would catch them would also placeholder ordinary words a feature needs:

- A name with no label, honorific, greeting, phrase or table column, or a single first name in running text ("Dinner with Sam"), is missed unless it is a known name (the caller's own; in the inbox also the owner's co-members) or appears labelled elsewhere in the same text. A lower-case name is found only in a labelled name field ("first name: haruto").
- Spoken digits and spelled-out numbers. A spelled-out e-mail is found when it ends in a known top-level domain.
- Free-text health beyond the lexicon and the body-part rule ("my back is bad" is found; "I've not been well lately" is not).
- An unlabelled street is personal unless a business name, a business label or a place someone visits ("museum at", "meeting point", "Dinner at", "the flat is at") comes before it, or it is a letterhead. A business address in a note is sometimes placeholdered: it is restored, but the model reads less. "Dinner at 12 Elm Road" is kept even when it is a friend's home.
- A person's own business (a sole trader's trading name) reads as a business, and its letterhead street is kept unless it carries a unit ("Fflat 2, …").
- A known name part that is a common word (`COMMON_WORD_NAMES`) is placeholdered only in a person context. So "Rose" in a plain sentence with no cue ("Rose arrived late") is sent as written: the price of keeping "Rose wine" readable. Names off the list are still found wherever they are capitalised.
- Values split across lines are found only where a rule allows it: labelled phones, cards, an e-mail broken at its `@`, a check letter under an id, a name label's next line (and the line after it for a surname), and a labelled value alone on the line under a label that ends its own line.
- A detector change between an overnight submit and its result sends that import to review (the digest check) instead of risking a wrong restore. So does a change in the owner's co-members (the inbox's known names).
- Cold start: the first call compiles the patterns (about 0.5 to 1 s per isolate). Each stage then takes under 500 ms of CPU on 1 MB of hostile input (tested, about 60 shapes; typically 100 to 300 ms).
