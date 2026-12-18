# The personal-data placeholder layer (decision G-D1)

Code: `supabase/functions/_shared/pii/` (`detect.ts`, `tokenise.ts`, `lexicon.ts`). Tests: `supabase/tests/gdpr-pii.test.mjs` (detectors, round trips, ReDoS) and `supabase/tests/gdpr-ai-egress.test.mjs` (every AI path, the ratchet).

## Design

Before a model call the outgoing text goes through `tokenise(text, ctx)`. Each personal value becomes a typed placeholder, so the provider never sees it. The map from placeholder to value stays in memory for that request. After the call, `restore(reply, map)` walks the reply's strings and puts the values back, before anything is validated or stored. The person still gets every value. The validators still check every quote against the original text.

- `detect(text, ctx?, timings?, clock?) -> Span[]` returns `{start, end, kind, value}` in order, never overlapping. Indices are UTF-16 code units of the input.
- `tokenise(text, ctx) -> {text, map}`. It is deterministic: the same text and context give the same placeholders.
- `placeholders(text, ctx) -> {text, map, spans}` is tokenise's result with each span's label (its placeholder, or a card's mask). The photo redaction plan uses it, so a label drawn on a photo is the placeholder the scan's text gets (`IMAGE_REDACTION.md`).
- `restore(value, map)` returns a new value. `restoreJson(text, map)` does the same for a reply that is still JSON text.
- `blank(text, ctx, "…")` replaces every span with the mark and keeps no map (trip-ai).
- `ctx.knownNames` takes names or e-mail addresses of people known to be involved. Each is found however it is spaced, cased or accented, including "ü" written as "ue".

## Where it runs

| Path | Sent | Restored |
| --- | --- | --- |
| inbox classify | the placeholdered text, suspect lines dropped, links blanked, at most 2,000 characters (`prompts.ts` `minimalText`) | the quote is checked against the excerpt with its placeholders restored |
| inbox extract: text, sidecar, guided one-pass | the placeholdered `Title:`, `Link:` and text (`router.ts` `extractionContent`) | `router.ts` `interpret`, before `validateDraft` |
| inbox change | the same | `routeChange`, before `validateChange` |
| inbox overnight batch | the same body in Message Batches | `resumeOvernight` rebuilds the map from the stored item (nothing is kept). The state carries `pii`, a 64-bit digest of what was sent. If the rebuilt text differs (a deploy changed a detector), nothing is restored: the import goes to review, uncharged. |
| inbox `count_tokens` | the same body as the call it prices | n/a |
| parse-receipt (grocery, bill, booking) | `ocrText` or `text`, placeholdered (`mode-scan.ts` `placeholderBody`). The caller's Auth e-mail and display name are known names. | `scanWithMode`, before the mode's parser |
| parse-receipt, a photo the device redacted | the photo with the plan's runs painted on the device, and its `ocrText` placeholdered as above (`IMAGE_REDACTION.md`) | as above; a label the model copies off the photo is restored too |
| trip-ai | trip, stop, place and plan names, every span blanked as "…" before the old rules (`sanitize.ts` `outgoing`) | nothing: the reply proposes new places and needs no value from the trip. Restoring could only put a name into a reason every member reads. The `PERSONAL` filter on reasons stays. |

Images and PDFs from today's apps go as they are. A device can now redact a photo first, with spans the server finds (`parse-receipt` `mode: "redact-plan"`, `IMAGE_REDACTION.md`); the apps don't do it yet.

## Detectors

Every detector is general: it works from labels, shapes, checksums and a bounded lexicon, in English, Spanish, German, French and Italian. None names a person.

| Kind | Placeholder | How it is found |
| --- | --- | --- |
| email | `EMAIL` | the plain form; obfuscated `name [at] host [dot] org` and `(at)`/`(dot)`; bare `at`/`dot` only before a known top-level domain |
| phone | `PHONE` | runs of digit groups: international (`+`, `00`); national with a leading 0 (9 to 12 digits); US 3-3-4; Spanish 3-2-2-2 and 3-3-3; any 7 to 15 digits after a phone label, a line break included. Dates, times and amounts are never joined to a run. A phone right after a business label ("Hotel tel:", "Reception:") is kept. |
| card | `•••• 1234` | Luhn-valid runs of 13 to 19 digits in any grouping, a line break included. Never restorable. |
| iban | `IBAN` | mod 97, with the country's length when known |
| bank | `BANK` | labelled sort codes, routing numbers and account numbers |
| id | `ID` | a UUID; UK NI (the shape, and QQ, HMRC's published example prefix); DNI and NIE (checksum letter); SSN (dashed, invalid areas excluded); NHS and CHI (mod 11, unlabelled 3-3-4, or labelled); codice fiscale; labelled passport, identity, licence and tax numbers |
| dob | `DOB` | a date after a date-of-birth label, numeric or with month names |
| ip | `IP` | IPv4 by octet; IPv6 with `::` or eight groups |
| plate | `PLATE` | the current UK format; any format after a plate label |
| ref | `REF` | the value after a booking, PNR, confirmation, order, ticket, e-ticket, loyalty, membership or frequent-flyer label (about 115 labels), or inline ("your booking X7K9QZ") when it holds a digit; a boarding pass's bar-code PNR. Invoice numbers, flight and train numbers, seats, dates, times and amounts are never refs. |
| name | `NAME` | about 110 field labels (Guest, Passenger, Titular, Gast, Nom, Ospite…); phrases ("served by", "booked under", "card for", "your driver was", "transfer to"); greetings ("Dear", "Hola", "Sehr geehrte Frau") and thank-yous; honorifics; a signature after "Best regards,"; "with" and two name words; an e-mail header; `SURNAME/GIVEN`; a boarding pass's name field; a name found once, wherever else it appears; known names; and names an e-mail address in the text spells (`s.nibhriain@…` finds "Ní Bhriain"). A name is cut at the first word of a bounded list of words that are not names (roles, businesses, food, days). |
| address | `ADDRESS` | a street from its type word (about 105, in seven languages, plus German and Dutch compounds), with its house number and any unit (Apt, Flat, 4º B, 3F2). It is personal when labelled, in a block after Bill to, Ship to or Account holder, carrying a unit, after a person's name, or unlabelled with no business before it. It is kept after a business name ("Hôtel Lutetia, 45 Boulevard Raspail"), a business label, or in a letterhead. City and country stay. |
| postcode | `POSTCODE` | UK, Irish Eircode, US ZIP+4 and state ZIP, five digits before a city (DE, ES, FR, IT), Dutch. Personal on a personal line; kept on a business line. Alone, a UK, Irish or US code is personal and a five-digit city code is kept. |
| query | `QUERY` | a link's query and fragment. Scheme, host and path stay. |
| health | `HEALTH` | Article 9: allergies and intolerances, access needs, pregnancy, religion-linked meals, about 50 conditions, and medication (after an Rx or prescription cue, or one of 56 drug-class suffixes with a dose). Paracetamol, ibuprofen and aspirin are left alone. About 220 alternatives in five categories, all in `lexicon.ts` `HEALTH`. |
| number | `NUM` | any other run of ten or more digits |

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

- A name with no label, honorific, greeting or phrase, or a single first name in running text ("Dinner with Sam"), is missed unless it is a known name or appears labelled elsewhere in the same text. Lowercase names are missed.
- An unlabelled street is personal unless a business name comes before it, so a business address in a note is sometimes placeholdered. It is still restored, but the model reads less.
- A person's own business (a sole trader's trading name) reads as a business.
- Free-text health beyond the lexicon ("my back is bad") is missed.
- Values split across lines are found only where a rule allows it: labelled phones, cards, a name label's next line, and a labelled value (reference, id, date of birth, plate, bank number, or a name) alone on the line under a label that ends its own line, and starts it when there is no colon ("BOOKING REF" above "K8DPQ2").
- A detector change between an overnight submit and its result sends that import to review (the digest check) instead of risking a wrong restore.
- Cold start: the first call compiles the patterns (about 0.5 to 1 s per isolate). Each stage then takes under 500 ms of CPU on 1 MB of hostile input (tested, about 40 shapes; typically 100 to 250 ms).
