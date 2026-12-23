# Baseline: AI egress (surface S-AI)

Measured on branch `local/gdpr-ai` (from `claude/gdpr-sweep`), 18 Dec 2026. Real request-building code, a captured `fetch`, no network, no model. Harness: `supabase/tests/gdpr-ai-egress.test.mjs`. Corpus: `supabase/tests/gdpr/documents.mjs` (25 fake documents, six personas plus third-party canaries). Scanner: `supabase/tests/gdpr/scan.mjs`, run string by string over headers and body. Regenerate every number below with `GDPR_PRINT=1 node --test supabase/tests/gdpr-ai-egress.test.mjs`.

The ratchet lists are `KNOWN_LEAKS` (472 entries) and `KNOWN_LOSSES` (2 entries) in the test. A new entry fails, and so does a listed one that stops. Today nothing is placeholdered or masked anywhere, so the baseline is "everything printed goes, except what two regex passes blank".

## 1. What is sent: the short version

| Path | Sanitiser before the call | Effect |
| --- | --- | --- |
| inbox classify | `outgoing()`: blanks e-mails, links, `+` phones, digit runs of 10 or more, UUIDs | Names, addresses, refs, passport, DOB, plates, health phrases all go |
| inbox extract, change, batch, count | `prepareSource` -> `plain()`: control and bidi characters only | The whole text goes unchanged, plus `Title:` and `Link:` lines |
| inbox, file with no text | none | Image or PDF bytes (opaque) |
| inbox, URL item | none needed | The page is fetched but only its structured data (JSON-LD, meta) is kept. **No model request is made** (`inputFromItem` is never given `pageText`) |
| parse-receipt grocery, bill | none | The OCR text goes unchanged (and the image, if any) |
| parse-receipt booking | hidden characters removed | The booking text goes unchanged |
| trip-ai generate | `outgoing()` on trip, stop, place and plan names | Phones, e-mails and links blanked; names and addresses typed in a plan name go |

**Added since (V2, all off, not deployed):** the inbox's general reading may carry a second document, the person's menu of lists: for each open list a code, a kind, its name and up to 6 general words, never an id or an item. Only with an agreement to version 2 of the `lists` notice. purpose `inbox.understand_menu`, content class `own_lists`. Details: `docs/clearlist-v2/SECURITY_PRIVACY.md`, "The lists the AI may see".

Clean on every request (asserted by the test "every request"): headers hold only `x-api-key`, `anthropic-version`, `anthropic-beta`, `content-type`; no `metadata` or `user` field; the system prompt is always a fixed constant and holds no canary; the batch `custom_id` is a random UUID; no persona user id, device id or the harness user id appears anywhere. Trip members, notes, place addresses, run and trip ids and the actor id never reach the trip-ai request.

The sensitive gate (`classify.ts:scanSensitive`) stops 4 of the 24 text documents from reaching extraction at all: the sole-trader invoice (reads as bank: sort code plus IBAN), the pharmacy receipt (health), the bank statement, and a shopping note naming a medication. parse-receipt has no such gate: the same pharmacy receipt goes out in full.

## 2. The matrix

Each cell is leaked / held, over the documents of that kind actually sent on the path; `clean` means held but absent from the request (blanked); `lost n` means a needed identifier was blanked and so could not come back. `-` means no document of the path holds that kind.

| canary kind | classify | extract (text; sidecar identical) | change | batch (= extract) | receipt grocery | receipt bill | receipt booking | trip generate |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| name | 15/16 | 16/16 | 12/12 | 16/16 | 4/4 | 1/1 | 9/9 | 2/2 |
| email | 1/9 (the obfuscated one) | 9/9 | 6/6 | 9/9 | - | - | 6/6 | clean 1 |
| phone | clean 9 | 9/9 | 7/7 | 9/9 | 1/1 (OCR-noisy) | - | 6/6 | clean 2 |
| address | 4/4 | 4/4 | 2/2 | 4/4 | - | - | 2/2 | 2/2 |
| postcode | 2/2 | 2/2 | 2/2 | 2/2 | - | - | 2/2 | - |
| booking_ref (identifier) | 7/7 | 7/7 | 7/7 | 7/7 | - | - | 7/7 | - |
| ticket | clean 1 | 1/1 | 1/1 | 1/1 | - | - | 1/1 | - |
| loyalty | 3/4 | 4/4 | 4/4 | 4/4 | 2/2 | - | 2/2 | - |
| card | clean 2 | 2/2 | 2/2 | 2/2 | 2/2 | - | - | - |
| passport | 2/2 | 2/2 | 2/2 | 2/2 | - | - | 2/2 | - |
| dob | 2/2 | 2/2 | 2/2 | 2/2 | - | - | 2/2 | - |
| national_id | 1/1 | 1/1 | 1/1 | 1/1 | - | - | 1/1 | - |
| vehicle | 2/2 | 2/2 | 2/2 | 2/2 | 1/1 | - | 1/1 | - |
| ip | 1/1 | 1/1 | 1/1 | 1/1 | - | - | 1/1 | - |
| health_id | - | - | - | - | 1/1 | - | - | - |
| special (Art. 9) | 4/4 | 4/4 | 3/3 | 4/4 | 1/1 | 1/1 | 3/3 | - |
| tracking_id (URL) | clean 2 | 2/2 | - | 2/2 | - | - | - | - |
| cashier, server, staff, friend (third parties) | 4/4 | 4/4 | 1/1 | 4/4 | 1/1 | 1/1 | 1/1 | 1/1 |
| iban, sort_code, bank_account, token | not sent (sensitive gate, or no URL text) | not sent | - | not sent | - | - | - | - |

Totals per path (leak entries / loss entries; documents sent of documents tried; requests):

| Path | Leaks | Losses | Sent | Requests | Note |
| --- | --- | --- | --- | --- | --- |
| inbox.classify | 48 | 2 | 20/20 | 20 | worst case: the router sends it only when the rules can't classify (2 documents reached it end to end) |
| inbox.extract.text | 72 | 0 | 20/24 | 22 | includes classify, guided and extract calls the router made |
| inbox.extract.sidecar | 72 | 0 | 20/24 | 22 | same text, as a PDF or OCR sidecar |
| inbox.extract.file | 0 | 0 | 25/25 | 25 | all 25 carry one opaque image part; title and URL are not sent |
| inbox.extract.page | 0 | 0 | 0/2 | 0 | no model request for a URL item |
| inbox.change | 56 | 0 | 14/15 | 14 | pharmacy receipt stopped by the sensitive gate |
| inbox.batch | 72 | 0 | 20/24 | 22 | same body as extract, without `fallbacks` |
| inbox.count | 72 | 0 | 25/25 | 105 | `count_tokens` carries the full `system` and `messages` |
| receipt.grocery | 13 | 0 | 5/5 | 5 | receipt, parking, pharmacy and OCR-noisy documents |
| receipt.grocery_image | 13 | 0 | 5/5 | 5 | 5 opaque images; the OCR supplement still goes in clear |
| receipt.bill | 3 | 0 | 1/1 | 1 | |
| receipt.booking | 46 | 0 | 10/10 | 10 | |
| receipt.booking_image | 0 | 0 | 10/10 | 10 | 10 opaque images |
| receipt.booking_pdf | 0 | 0 | 10/10 | 10 | 10 opaque PDFs |
| receipt.booking_count | 0 | 0 | 10/10 | 10 | the PDF pre-check's `count_tokens`; 10 opaque PDFs |
| trip.generate | 5 | 0 | 2/2 | 2 | |
| **Total** | **472** | **2** | | | **opaque parts: 25 + 5 + 10 + 10 + 10 (+25 in count) = 60 (+25)** |

The two losses are classify-only and harmless to the feature: the hotel's own phone (business data) is blanked, and `Tel 0345 677 9000 13/12/2026` loses the day (`…/12/2026`) because the digit rule joins the phone to the date. **No identifier keep is blanked today, because nothing is placeholdered:** every booking reference (7 documents) is sent in clear. After decision G-D1 each of those becomes "absent in clear, present after restore", and the harness will then fail any that does not come back. The invoice's payee IBAN, sort code and account number have no field in the reply schema (`INVOICE_SCHEMA`, and its prompt forbids bank details), so a restore cannot bring them back: that is a feature decision, not a placeholder one.

## 3. Where the outgoing text is assembled

| Path | file:function |
| --- | --- |
| classify | `_shared/inbox/prompts.ts:minimalText` (via `prepareSource`), called by `_shared/inbox/router.ts:classifyByModel`; body by `prompts.ts:buildPrompt` and `model.ts:messagesBody` |
| extract (text, sidecar, guided, one-pass) | `prompts.ts:prepareSource` (title, link, cleaned lines, at most 10 pages) -> `router.ts:extractionContent` -> `router.ts:plan` -> `prompts.ts:buildPrompt` (document block, then `instruction`) |
| file with no text | `router.ts:extractionContent` (base64 PDF or JPEG/PNG) -> `buildPrompt` |
| fetched page | `inbox-worker/pipeline.ts:prepare` (`fetchableLink`, `deps.fetchPage` = `_shared/safe-fetch/structured.ts:fetchStructuredPage`) -> `_shared/inbox/adapter.ts:inputFromItem` (`text` stays null) |
| routeChange | `router.ts:routeChange` (`run.source.text` as is) |
| overnight batch | `router.ts:routeOvernight` -> `batchOf`; `model.ts:batchParams`, `liveClient.submitBatch`; sent by `inbox-worker/batch.ts:submitOvernight` |
| count_tokens (inbox) | `model.ts:liveClient.countTokens`, called from `router.ts:plan` for every call |
| parse-receipt grocery, bill | `parse-receipt/anthropic.ts:photoOrOcr` + `claudePayload`; `receiptRequest`; `parse-receipt/bill.ts:billRequest` (body accepted by `validation.ts:validateRequestBody`, no scrub) |
| parse-receipt booking | `parse-receipt/booking.ts:bookingContent` + `bookingPayload`; `booking-validation.ts:validateBookingBody` (hidden characters only); `booking-scan.ts:pdfPreflight` for the count |
| trip-ai | `trip-ai/anthropic.ts:promptOf` (names via `sanitize.ts:outgoing`) + `candidatePayload`. Sent: trip name, per stop name, place name, lat/lng to 4 decimals, zone, days; per plan name, day, start and end times; preferences including `needs.children`, `needs.stepFree`, `needs.meals` |

## 4. Where the reply is parsed into what is stored (Wave 2's restore hooks)

| Path | file:function | Stored where |
| --- | --- | --- |
| classify | `router.ts:classifyByModel` -> `classify.ts:readClassification` | in memory; domain steers the next call |
| extract, one-pass, batch | `router.ts:interpret` -> `schemas.ts:parseReply` -> `schemas.ts:validateDraft`; batch: `router.ts:resumeOvernight` | `inbox-worker/pipeline.ts:finalize` -> `store.ts:WorkerStore.write` (`inbox_extractions`, `inbox_actions`); adapters' `propose` build the actions |
| change | `router.ts:routeChange` -> `schemas.ts:validateChange` | reconcile, then `commitReconciled` -> `store.write` |
| parse-receipt (all three modes) | `parse-receipt/mode-scan.ts:scanWithMode`, the line `spec.parse(reply.text, body)`: `validation.ts:parseReceiptJson`, `bill-validation.ts:parseBillJson`, `booking-validation.ts:parseBookingJson` | not stored on the server; returned to the device. One seam covers all three modes |
| trip-ai | `trip-ai/anthropic.ts:readCandidates` -> `generate.ts:runGeneration` | draft rows through `trip-ai/store.ts` |

Constraint for the restore design: the inbox validators check every quote and value against the **original** text (`prepareSource(...).evidence`, used in `router.ts:interpret` and `routeChange`). A reply written against placeholders must be restored before `validateDraft`, or the evidence text must be placeholdered with the same map, or every quote fails.

## 5. Reply fields that would need a placeholder restored

Inbox (`schemas.ts`), only where the field copies printed text:
- booking: `bookings[].reference`, `number`, `title`, `start.place`, `end.place`, every `quote`;
- receipt: `merchant`, `items[].name`, every `quote`, `adjustments[].quote`;
- invoice: `reference`, `supplier`, `status_quote`, every `quote` (payee bank details have no field);
- change: `references[]`, `statement`, `cancellation.numbers[]`, `refund.quote`;
- link: `title`, `description`, `place.name`, `place.address`;
- shopping list: `items[].name`, `quote`; recipe: `title`, `ingredients`, `steps`.

parse-receipt: grocery `storeName`, `paymentMethod`, `items[].name`; bill `merchant`, `lines[].name`; booking `entries[].reference`, `number`, `title`, `details` (free text), `startPlace` and `endPlace` text.

trip-ai: none needed in principle (the reply proposes new places). `name`, `query` and `reason` could echo a placeholder if a plan name carried one; the reply is refused if it holds a link, e-mail, number or markup (`sanitize.ts:incoming`), and a `⟦…⟧` token passes that check.

## 6. Candidate findings

| ID | Severity | Finding | Evidence |
| --- | --- | --- | --- |
| AI-01 | high | parse-receipt sends the OCR or booking text unscrubbed and with no sensitive gate: NHS number, medication, passport, date of birth, national id, booking and e-ticket numbers go to the provider | `receipt.grocery` 13 leaks incl. `receipt-pharmacy::hamish/health_id` and `/special`; `receipt.booking` 46 leaks, 7 of 7 booking references |
| AI-02 | high | Inbox extraction, change, batch and count_tokens send the whole shared text; the only cleaning is control characters (`plain()`). The "contact details blanked" claim holds for classify only | `inbox.extract.text` 72 leaks over 20 documents; `inbox.change` 56; `inbox.count` 72 |
| AI-03 | high | Article 9 phrases (allergy, wheelchair, halal, pregnancy, medication) reach the provider on every ungated path, classify included; the sensitive gate only catches whole health, identity, bank or legal documents | `special` leaked 4/4 classify, 4/4 extract, 3/3 change, 3/3 booking, 1/1 grocery, 1/1 bill |
| AI-04 | medium | Classify's `outgoing()` blanks only e-mails, links, `+` phones and 10-digit runs: names, addresses, booking refs, passport, DOB, plates, loyalty numbers, IPs go | `inbox.classify` 48 leaks; `booking-flight` leaks name, ref, passport, DOB, loyalty |
| AI-05 | medium | The extraction `Link:` line carries the share's URL with its query: e-mail, token and campaign ids (`mc_eid`). Classify strips links, extraction does not | `recipe-newsletter-link::kai/email`, `third/tracking_id` leaked on extract.text, batch, count |
| AI-06 | medium | trip-ai sends free-text trip, stop and plan names: a typed address, a friend's name or the traveller's name goes (phones and e-mails are blanked). It also sends coordinates to about 11 m, and `needs.children`, `needs.stepFree`, `needs.meals` flags, which imply health or family status | `trip.generate` 5 leaks: `notes-madrid::jose/address`, `jose/name`, `third/friend_name`, `notes-sf::hamish/address`, `minh/name` |
| AI-07 | medium | The sensitive gate stops an invoice that prints its payee IBAN and sort code, and a shopping note naming a medication. The privacy outcome is right but the invoice feature never reads such an invoice; G-D1 placeholders would let it. The reply schema has no payee-bank field anyway | `NOT_SENT`: `invoice-sole-trader`, `list-shopping-note`, `statement-bank`, `receipt-pharmacy` |
| AI-08 | low | Obfuscated e-mails (`name [at] host [dot] org`) and OCR-noisy numbers evade `outgoing()`: the obfuscated address survives classify; noisy phone and card survive extract (the digit rule did catch the noisy card in classify) | `email-obfuscated::hamish/email` on classify; `receipt-ocr-noisy::siobhan/phone`, `card` on extract and grocery |
| AI-09 | low | Classify's digit rule eats a date next to a phone, and blanks a hotel's own phone: two harmless losses today, but the same rule will cut a needed value when it runs on extraction | `KNOWN_LOSSES`: `receipt-supermarket::date=13/12/2026`, `booking-hotel::hotel_phone` |
| AI-10 | low | Image and PDF parts are opaque to any server-side check, and carry the whole printed document including everything above. Only on-device redaction can reduce them | 60 opaque parts across file, image, PDF and pre-check requests (+25 in count_tokens) |
| AI-11 | low (design note) | `count_tokens` is a second full copy of every request, free but still a disclosure; it must use the same placeholdered body | `inbox.count` 105 requests, 72 leaks; `receipt.booking_count` 10 opaque |

Clean, worth keeping as regression: no account, device or auth identifier in any request or header; batch `custom_id` is random; the URL item sends nothing; system prompts hold no personal value.

## 7. Limits of this baseline

- The model's replies are empty (abstaining), so reply-side behaviour (a model echoing a name into a field) is not measured here.
- `inbox.classify` is built directly (the router sends it only when the rules can't classify); every other inbox path is the router's own request.
- Image and PDF contents are not scanned: counted as opaque.
- The scanner cannot see a name split by an OCR line break inside the word.
