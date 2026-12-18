# On-device redaction of receipt and booking photos (DV-01)

Findings DEV-01 and AI-10. Today the whole photo of a receipt, bill or booking goes to the AI provider, whatever is printed on it. The placeholder layer (`PII_LAYER.md`, decision G-D1) covers every text path; this closes the photo path. The device paints over each personal value before the photo leaves the phone, using spans the server finds. The server side is built and tested (`parse-receipt`, `redact-plan.ts`). The clients are not built yet: section 4 is their spec.

## 1. In brief

1. The device runs OCR on the photo it is about to send.
2. It sends the OCR lines to `parse-receipt` as `{"mode": "redact-plan"}`. The server runs `detect` over all the lines together and answers with the runs to paint, per line, in UTF-16 units. Each run carries the placeholder to draw in it. No model call, no scan used, nothing logged or stored.
3. The device fills each run's box with black and draws the placeholder in white. It also fills every barcode. Then it encodes the JPEG without metadata.
4. The scan call sends the painted photo, the same OCR text, and the plan's digest.
5. The server turns the OCR text into placeholders again, with the same numbering. It checks the digest, tells the model what the boxes are, and restores the placeholders the model copies, as it does for text.

So once the device has painted the plan, the provider sees no value the detector finds in the OCR text: not on the photo, and not in the text. The person still gets every field. A booking reference painted over comes back through restore, from the device's own OCR text.

The design keeps detection in one place, the server, rather than porting `detect` to Swift and Kotlin. The clients only draw.

## 2. Protocol (version 1)

### 2.1 The plan call

```
POST {URL}/functions/v1/parse-receipt
Authorization: Bearer <access_token>
Content-Type: application/json

{"mode":"redact-plan","version":1,
 "lines":["ELECTRONIC TICKET","BOOKING REF","K8DPQ2","PASSENGER","VOSS/LENA MS","BA0117  LHR T5 to JFK T7","Tue 12 Jan 2027  Depart 08:25"]}
```

`lines` are the OCR lines in reading order. Each line is a string with no CR or LF. There are 1 to 1,000 lines, and at least one is not blank. Joined with `"\n"` they are at most 20,000 UTF-16 units: the scan's `ocrText` cap.

Reply 200 (`Cache-Control: no-store`):

```json
{"version":1,
 "spans":[{"line":2,"start":0,"end":6,"kind":"ref","label":"⟦REF_1⟧","draw":"label"},
          {"line":4,"start":0,"end":12,"kind":"name","label":"⟦NAME_1⟧","draw":"label"}],
 "digest":"6cb1debfc6f8dbac120e4dd5e394fc41"}
```

- `line` indexes `lines`. `start` and `end` are UTF-16 units of that line, end exclusive. They work as Swift `NSRange(location: start, length: end - start)` on the line as `NSString`, and as Kotlin `line.substring(start, end)`. A run is never empty and never starts or ends with white space.
- `kind` is one of the detector's kinds: `email`, `phone`, `card`, `iban`, `bank`, `id`, `dob`, `ip`, `plate`, `ref`, `name`, `address`, `postcode`, `query`, `health`, `number`, and since round R-03 `secret` (a password, a PIN, an entry code: its placeholder is never restored). Both apps read `kind` as a string, so a kind added later paints like any other.
- `label` is the placeholder the scan's OCR text will carry in that place (`⟦REF_1⟧`). For a card it is the mask (`•••• 1111`), which is never restored.
- `draw` is `"label"` on the first run of a value, and `"fill"` on the rest. A value broken across lines, such as a card number, is one run per line:

```json
{"lines":["Card no 4111 1111","1111 1111  EXP 09/28","TOTAL 9.99"]}
→ {"version":1,"spans":[{"line":0,"start":8,"end":17,"kind":"card","label":"•••• 1111","draw":"label"},
                        {"line":1,"start":0,"end":9,"kind":"card","label":"•••• 1111","draw":"fill"}],
   "digest":"32067d006eabcdb744ce9d2605d8801d"}
```

- Runs come in line order, then by `start`. The same value twice has the same label, and its label is drawn in both places.
- `digest` is 32 lowercase hex digits: SHA-256 of `"clearlist-redact-v1\n"` plus the placeholdered OCR text, cut to 128 bits. That text holds placeholders where the values were, so no value the detector found goes into the digest.
- The reply never echoes a value.
- **Numbering.** The plan text is `lines.join("\n")`, trimmed, exactly as the scan validates `ocrText`. Detection runs on the whole text, so a label on one line reads the value on the next. The labels come from `placeholders()` in `_shared/pii/tokenise.ts`, the function behind `tokenise`. The same text and the same caller always give the same plan. The caller's Auth e-mail and display name are known names in both calls, as on every parse-receipt path.

### 2.2 The redacted scan

The usual scan body, plus `ocrText` (the same lines joined with `"\n"`) and `redaction`:

```json
{"imageBase64":"<the painted JPEG>","ocrText":"TESCO EXTRA\n13/12/2026 14:32\n…","redaction":{"version":1,"digest":"0758d3e6bad84d88a95f4c36403d7d44"}}
{"mode":"bill","imageBase64":"…","ocrText":"…","currencyHint":"GBP","redaction":{"version":1,"digest":"…"}}
{"mode":"booking","imageBase64":"…","ocrText":"…","today":"2026-12-18","locale":"en-GB","redaction":{"version":1,"digest":"…"}}
```

- `redaction` needs both `imageBase64` and `ocrText`. In booking mode, `ocrText` is read only together with `imageBase64` and `redaction`. Otherwise it is ignored, as it always was.
- Before any reservation, the server makes placeholders from `ocrText` with the caller's known names and recomputes the digest. If the digest differs, the answer is **409 `REDACTION_STALE`** and no scan is used. This happens when the text differs from the planned text, the account's name changed in Auth, or a deploy changed a detector between the two calls.
- The model gets the photo and the placeholdered OCR text, with a heading that says what the boxes are:
  - grocery and bill: a text block starting `REDACTED_SUPPLEMENT` (`anthropic.ts`), in place of "Supplementary Apple Vision OCR text";
  - booking: a `document` block titled "Text of the photo" after the image, whose `context` says the same and marks it untrusted.
  
  The system prompts are unchanged. The booking prompt's rule 8 already asks the model to copy placeholders.
- The reply is restored with the scan's map (`mode-scan.ts`). A label the model copies off the photo or out of the text becomes the person's value again. The reply then goes through the same validators.

### 2.3 Errors

| Call | Status | Body | Device |
| --- | --- | --- | --- |
| plan | 401 | as a scan | plan failed |
| plan | 413 | `Too many lines.` / `Receipt text is too long.` | plan failed |
| plan | 422 | `Unsupported redaction version`; `lines must be a non-empty array of strings`; `A line can't hold a line break.` | plan failed |
| plan | 422 | `Unsupported mode` (a server older than this) | plan failed |
| plan | 429 | `{"error":"Too many redaction requests. Please try again shortly.","code":"rate_limited","retryAfter":n}`, `Retry-After: n` | plan failed |
| scan | 409 | `{"error":"The photo's redaction is out of date. Please try again.","code":"REDACTION_STALE"}` | plan again once, repaint the unpainted bitmap, resend; a second 409 is a plan failure |
| scan | 422 | `Invalid redaction`; `Unsupported redaction version`; `A redaction needs imageBase64 and ocrText.`; booking `ocrText must be a string`; 413 `Booking text is too long.` | a client bug: as any 422 |
| scan | others | as today (`API_CONTRACT.md` §3.10) | as today |

## 3. Drawing (version 1)

Both platforms draw the same thing. The constants are `RENDER` in `parse-receipt/redact-plan.ts`, copied into the vectors file.

| Rule | Value |
| --- | --- |
| Where | On the upright bitmap that will be uploaded (after the resize to at most 2000 px, before the JPEG encode). Run OCR on that same bitmap, so boxes are already in upload pixels. |
| Box | The run's characters, at word granularity or finer (section 4). Within one fragment the run is one box: the union of its character or word boxes, as a quad along the text, not its axis-aligned bounds when the text is tilted. A run that touches two fragments (two columns joined) has one box in each, and the gap between them is never painted. |
| Padding | Grow the box on every side by 0.15 × its height, at least 2 px, then clip it to the photo. |
| Fill | `#000000`, fully opaque, no blending, no antialiasing gaps: every pixel inside the padded box is replaced. |
| Label | Only on `draw: "label"` runs, in the run's first box. White (`#FFFFFF`), the system monospaced bold font (iOS `UIFont.monospacedSystemFont(ofSize:weight: .bold)`, Android `Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)`). One line, centred, rotated to the text's angle. |
| Label size | Font size in pixels = 0.6 × the padded box height, reduced until the label fits the box width less 0.04 of it on each side. Below 9 px there is no label: the box is filled only. The OCR text still carries the placeholder in that place. |
| Brackets | Draw the label exactly, `⟦` and `⟧` included. If the font chain can't draw them (Android `Paint.hasGlyph("⟦")` false; iOS `CTFontGetGlyphsForCharacters` fails on the cascade), draw the label without them (`REF_1`). The text carries the exact placeholder in the same place, and the heading tells the model to copy it from there. |
| Barcodes | Fill every barcode and 2D code the platform finds (iOS `VNDetectBarcodesRequest`; Android ML Kit barcode scanning, already a dependency). No label. A boarding pass's code holds the name and the booking reference. |
| Encode | The existing upload encoders (`receiptUploadJPEG`, Android `ReceiptJpeg.encode`). They write no EXIF or GPS. Never keep or send the unpainted bitmap. |

## 4. Client steps

### 4.1 Both platforms

1. Make the upload bitmap: upright, at most 2000 px.
2. Run OCR on it. Build the lines the way Android's `OcrLayout.lines` does. Fragments whose centres share a printed row, after taking out the tilt, are joined left to right with one space, each fragment trimmed. Port it to Swift with the same constants (`LONG_RUN` 3.0, `SAME_LINE` 0.5, median slope of the long runs) so both apps send the same lines for the same photo. For each line, keep its fragments, and for each fragment the UTF-16 offset of its first character in the line and the number of characters trimmed from its start.
3. Remove CR and LF from every line. Send the plan call, with a 15 s timeout and the scan's headers.
4. For each run, find its box (sections 4.2 and 4.3). Paint all runs and all barcodes (section 3) on a copy of the bitmap. Encode it.
5. Send the scan with `ocrText = lines.joined("\n")`, the lines exactly as planned, and `redaction: {version: 1, digest}`.
6. On 409 `REDACTION_STALE`, go back to step 3 once, with the same lines and the unpainted bitmap.
7. Handle the reply as today. Show the restored booking reference in the review screen as it is: it comes from the device's OCR (section 6).

Mapping a run to fragments: a run `[start, end)` of a line touches each fragment whose range `[offset, offset + length)` overlaps it. In that fragment's own text (before trimming) the range is `[max(start, offset) − offset + trimmed, min(end, offset + length) − offset + trimmed)`. A run that touches two fragments is painted in each one, as separate boxes. The gap between columns is never painted (section 3, Box).

### 4.2 iOS (Vision)

- `VNRecognizeTextRequest`, `.accurate`. Turn `usesLanguageCorrection` off for this pass, because the restored reference comes from this text and correction can rewrite a code. Use `automaticallyDetectsLanguage` (iOS 16+), or the detector's five languages (`en-GB`, `es`, `de`, `fr`, `it`). One pass can serve both redaction and the on-device fallback parse.
- A fragment is a `VNRecognizedTextObservation` and its `topCandidates(1).first`. For a run's range in the candidate string, convert the UTF-16 offsets with `String.Index(utf16Offset:in:)` and call `candidate.boundingBox(for: range)`. That gives a `VNRectangleObservation` in normalised coordinates with the origin at the bottom left. Map its four corners with `VNImagePointForNormalizedPoint` and flip y. With `.accurate`, Vision returns word boxes: a run inside a word paints the whole word, which is acceptable.
- If `boundingBox(for:)` throws or returns nil, don't fall back to the observation's box, which can be the whole row ("TOTAL 14.82  VISA 4111…"). The photo isn't sent (section 5). Treat a box for a range that doesn't cover the whole candidate the same way when it equals the observation's own box, give or take 1%: some Vision versions answer with the whole line. The device check (section 9) shows how often this happens.
- Paint with Core Graphics on a `CGContext` over the bitmap: fill a `CGPath` of the padded quad, then draw the label with Core Text, rotated.

### 4.3 Android (ML Kit Text Recognition v2)

- Extend `ReceiptTextRecognizer` so each `OcrFragment` keeps its ML Kit `Text.Line`: its `elements` (words, with `cornerPoints` and `boundingBox`), and each element's `symbols` (characters, with boxes; `text-recognition` 16.0.0 and later).
- Map line text to elements by walking `line.text` with a cursor. Find each element's text in order (`indexOf(element.text, cursor)`) and record its UTF-16 range. For a run's range within a fragment:
  - use the symbols that cover it, summing each symbol's `text.length` (a symbol can be two UTF-16 units);
  - with no symbols, use the whole element (word) quad.
- If an element can't be found in the line text, or the fragment has no corners or box, don't fall back to the line's box. The photo isn't sent.
- Paint on a mutable copy (`Bitmap.copy(ARGB_8888, true)`) with a `Canvas`. Fill a `Path` of the padded quad with a `Paint` (`BLACK`, `FILL`). Draw the label with `canvas.rotate` and `drawText`, after the `hasGlyph` check.

### 4.4 Test vectors

`supabase/tests/redact-plan-vectors.json` holds 11 cases: OCR lines in, spans, labels and digest out, the `ocrText` to send, and `covered[i]`, the text each span covers. The cases include:
- a label on one line with its value on the next;
- a card number across two lines;
- a card beside a total on one line;
- an emoji before a name, to check UTF-16 counting;
- blank first and last lines;
- a repeated value;
- a document with nothing to paint.

The file also holds `render`. Client tests should check, for every vector:
- that their slicing of `lines[line]` gives `covered`;
- that their fragment mapping finds the right characters;
- that their constants equal `render`.

The vectors were made with no known names. A real account's own name and e-mail can add spans. The file is generated by `gdpr-redact-plan.test.mjs`, and that test fails if it drifts.

## 5. Failure behaviour: fail closed

A device that supports redaction never sends an unpainted photo to `parse-receipt`.

| Case | Behaviour |
| --- | --- |
| OCR finds no text, or only blank lines | The photo isn't sent. The on-device route runs, as when the AI scan fails today (the existing refusal path). |
| The plan call fails: offline, timeout, 401, 413, 422 (including an older server's `Unsupported mode`), 429, 5xx | The photo isn't sent. The on-device route runs. No scan is used. |
| The plan has no runs | The photo goes with only its barcodes painted, with `ocrText` and `redaction`. Nothing found is not the same as the plan failing. |
| A run's box isn't found at word level or finer | The photo isn't sent. Painting the whole OCR line instead could hide a total printed on the same row. |
| Painting or encoding fails | The photo isn't sent. |
| 409 `REDACTION_STALE` | Plan again once. A second 409 is a plan failure. |

The trade-off: the AI path is lost whenever redaction can't run. An unreadable or handwritten photo that the model could have read, but the device's OCR couldn't, no longer reaches the model. In return, nothing unredacted leaves through our server. Sending the OCR text alone instead was rejected: if the plan failed, the scan would most likely fail too, and an older server would send that text in clear.

**The personal-key path (DEV-04)** goes from the device straight to Anthropic with the person's own key, so there is no server to plan or restore. When a plan was already applied, send the painted photo there too. When there is none, the path is unchanged: it is the person's own account. This is owner question 2.

## 6. Accuracy: what the person keeps

- **Every field the scan returns today** (receipt: merchant, date, items, totals; bill: merchant, lines, extras; booking: dates, places, times) stays visible on the photo. Only a run's own characters are painted, never the rest of its line. On the corpus, every needed value is still on the painted photo (`gdpr-ai-egress.test.mjs`).
- **A card next to a total on one row:** only the card digits are painted, and its mask (`•••• 1111`) is drawn in their place, so `paymentMethod` still reads "VISA •••• 1111".
- **The booking reference** is painted with `⟦REF_1⟧`. The model copies the label and the server restores the value from the OCR text: all 7 references on the corpus come back. The value is the device's OCR reading, not the model's. An OCR misreading of a code (O for 0) reaches the person, where today the model reads the photo itself. Language correction off (section 4.2) and the review screen limit this.
- **Values the detector wrongly takes as personal** (for example, a business street with no business name before it) are painted and still restored where a field needs them. The model reads a little less of the photo, as it does in text.
- **Lines split by OCR:** all the lines go in one call, so `detect` reads neighbouring lines. In this change, a labelled reference, id, date of birth, plate or bank number is also found on the line under a label that ends its own line ("BOOKING REF" above "K8DPQ2"). So is a name under a name label with no colon (`PII_LAYER.md`).

## 7. Privacy, limits and cost

- **Privacy.** The plan call sends the OCR text to our own Edge function, which already receives the photo. It calls no model and no third party. It logs nothing, on success or failure, and the tests capture the console to check this. It stores nothing: no table, no migration. The reply holds runs and placeholders, not values. The digest is taken over the placeholdered text.
- **Abuse limit.** 30 plans per account in any minute, counted in the isolate's memory: an account id and times, for one minute, at most 10,000 accounts, oldest dropped first. Isolates are many and short-lived, so this stops a runaway loop, not a determined caller. A plan is bounded anyway: 1,000 lines, 20,000 UTF-16 units, about 7 MB of body, and the detector is linear (ReDoS-tested, `gdpr-pii.test.mjs`).
- **Cost.** No model call. Neither a plan nor a 409 counts against the 4 scans a month or the 20 failed attempts a day. The scan itself is charged as today.
- **Retention.** None in our code. The platform's request logs keep the metadata of every call (path, status, timing) as they do for scans; our code never logs a body.

## 8. Versioning and old app versions

- `version` is 1 in the plan request, the plan reply and the scan's `redaction`. Changing the reply's shape or the drawing rules raises it, and the server answers a version it doesn't know with 422. A detector change doesn't raise it: the digest catches a detector change between plan and scan.
- **Old app versions:** a request without `redaction` is handled exactly as before, byte for byte for grocery and bill (`receipt-snapshots.mjs`). A booking still ignores `ocrText` without a redaction.

## 9. Rollout

1. **Deploy `parse-receipt` with this change before any app that redacts ships.** A redacting app on an older server gets 422 `Unsupported mode` from the plan and, failing closed, makes no AI photo scans. This gate is the same as for bills and bookings in `supabase/ROLLOUT.md`. Not deployed here.
2. **Build the clients** (section 4) on both platforms, with unit tests over the vectors. Then the owner checks each device with a printed test receipt and a test boarding pass: look at the painted JPEG the app would send (a debug-only export) and at the restored reference.
3. **Ship on by default in the same release on both platforms.** The first-use notice another agent is adding to the scanner screens should say that personal details found on the photo are blacked out on the phone before it is sent, and that text the phone can't read is sent as it is.
4. **Update the policy text with the change.** `Legal.tsx`'s "the recognised text from on-device OCR is sent" (DEV-02, C1) becomes true for redacted scans, as placeholdered text. Update the Play data-safety note to match.

## 10. What is and isn't verified here

**Verified** by `supabase/tests/gdpr-redact-plan.test.mjs` (17 tests) and `gdpr-ai-egress.test.mjs` (3 redacted paths). These are server tests with no device, no pixels and no model:
- **Coverage.** The plan's runs cover every value the detector finds, at the right UTF-16 ranges of the right lines. The 11 vectors include multi-line, trimmed, emoji and card-beside-total cases.
- **Simulated painting.** Each corpus document's lines are painted as the device would paint them. In the recorded request, the image part is a "redacted image" stub. The simulated pixels and the placeholdered OCR text hold 0 canaries over 16 documents (5 receipts, 1 bill, 10 bookings), with 0 opaque parts.
- **Nothing needed is lost.** On the painted photos, every needed value of the corpus is still there.
- **Labels come back.** A stubbed model that reads only the photo copies its labels, and the server restores all 7 booking references.
- **Numbering and digest.** Labels equal the scan's placeholders and are deterministic. The digest refuses other text, other known names and a wrong digest, before any reservation.
- **The call itself.** Auth, validation, the abuse limit and no logs are tested. No scan is used and no model is called. Old requests are unchanged.

**Not verified**, and how to close each:
- **Pixels.** That the device paints the right boxes (geometry, orientation, scaling, padding), that the fill is opaque in the JPEG, and that labels are legible: client tests over the vectors, then the owner's device check (section 9).
- **OCR misses.** Text the device's OCR doesn't read stays on the photo: handwriting, logos, small or faint print, text inside images. So do faces and signatures. Barcodes are filled by the client rule, as far as the platform finds them.
- **Detector limits** (`PII_LAYER.md`, "Limits") apply as in text: for example, a lone unlabelled first name stays visible.
- **Real model behaviour** on painted photos, such as how reliably it copies a drawn label: an owner smoke test with real calls (none were made here).
- **The clients' fail-closed handling.** It belongs to the client agent's tests.

## 11. Owner questions

1. Should an explicit per-scan "Send the photo as it is" exist for when redaction can't run (fail open with consent)? This design says no.
2. On the personal-key path (DEV-04): should it send the painted photo when a plan exists, and what should it do when none exists? Proposed: painted when available, unchanged otherwise.
3. Should faces and signatures be filled too (Vision face detection; ML Kit face detection would be a new dependency)? They are not proposed for receipts and bookings.

## 12. Clients done (DV-02)

Both apps now redact before an AI photo scan, as section 4 specifies, with the server unchanged. Nothing was deployed or sent to a real server or model. Commits `feat(ios)` and `feat(android)` on `local/gdpr-image-redact-clients`.

**What the clients do.** Receipts, bills and booking photos (a booking photo, or the first page of a PDF too long to send whole) go through: OCR on the upload bitmap, the plan call (15 s), word-level boxes, painting by section 3 (every barcode filled), JPEG encode without metadata, then the scan with `ocrText` and `redaction`. A 409 `REDACTION_STALE` plans again once, from the unpainted bitmap. The D-01 notice still shows first. No screen was restyled.

| | iOS | Android |
| --- | --- | --- |
| OCR | Vision `.accurate`, language correction off | ML Kit Text Recognition v2, elements and symbols |
| Boxes | `VNRecognizedText.boundingBox(for:)`; a box equal to the whole row for part of it is refused | symbols covering the run, else the word; any word not found in the line text refuses |
| Barcodes | `VNDetectBarcodesRequest` | ML Kit barcode scanning (all formats); a reader failure refuses |
| Painting | Core Graphics, Core Text | `Canvas`, `Paint` (no antialiasing on fills) |
| Pure logic | `ServicesPhotoRedactionLogic.swift` | `PhotoRedaction.kt` in `:core:features-logic`, `PhotoRedactionWire.kt` in `:core:network` |

**Fail closed, as built.** No OCR text, a failed, refused or unusable plan (including a plan over 1,000 lines or 20,000 units), a box not found at word level, a failed paint or encode, or a second 409: the photo is not sent, and the existing on-device route runs (receipts, bills). A booking has no on-device route, as before, so it shows the line as its failure. A plan with no runs still sends, with barcodes painted.

**Decisions to confirm** (owner question 2 and others):
- **Personal key.** Signed in, after a 402, 429 or 5xx the fallback sends the same painted photo. A refused redaction does not fall back to the key: nothing unpainted goes anywhere. Signed out with a key there is no plan to ask for, so that photo goes as it is (the person's own account).
- **Not photos, so unchanged here.** Pasted booking text is placeholdered by the server (`PII_LAYER.md`). A PDF read whole was left for DV-03: see section 13.
- **CR and LF** inside an OCR fragment become spaces of the same length on both platforms, so every offset stays exact.
- **Android OCR size.** Android reads and paints the bitmap at upload size (at most 2000 px), as the spec says, not the 4096 px decode.
- **Painted label on the personal-key path** is not restored by anything (no server): the model sees `⟦REF_1⟧` on the photo.

**Strings for owner review** (marked `OWNER REVIEW` in code): "Personal details couldn't be hidden on the photo, so it stayed on your phone." (`PhotoRedactionFailure.message` in `ServicesPhotoRedactionLogic.swift`, `PhotoRedactionRefused.MESSAGE` in `PhotoRedaction.kt`; a test pins that the two are the same). It shows after "The AI didn't read this receipt, so your phone did. Check the items." and as a booking's failure message. The notice's wording (D-01) should still say that personal details found on the photo are blacked out before it is sent, and that text the phone can't read is sent as it is.

**Verified.**
- Both platforms against all 11 vectors: constants equal `render`, slicing gives `covered`, a run maps to its own characters' box (one fragment, and two fragments with the gap unpainted), the trimmed offsets, the label size and bracket rules.
- The fail-closed table (section 5) and the 409 retry, in each of the receipt, bill and booking scans on Android (`PhotoRedactionTest`, `ReceiptScanningTest`, `BillScannerTest`, `BookingImporterTest`); the wire bodies (`SupabaseRpcTest`, `BookingScanTest`).
- Pixels on Android (Robolectric native graphics, `PhotoRedactorTest`): every pixel in the padded box is `#000000`, every pixel outside is unchanged, a box off the photo is clipped, a tilted box is a quad, labels are white inside the box only, barcodes are filled, the JPEG has no EXIF and is at upload size. The same check on iOS ran natively with `swiftc` over Core Graphics.
- iOS builds: build-for-testing and Release. The iOS unit tests were compiled, not run (the simulator is blocked); their pure logic was run natively with `swiftc`.

**Not verified** (section 10 still stands): real ML Kit and Vision boxes on real photos (the Android unit tests stand in boxes for the recogniser, and the iOS simulator is blocked), so the owner's device check (section 9, step 2) is still needed: a printed receipt and a boarding pass, the painted JPEG, the restored reference, and how often Vision answers a part of a row with the whole row.

## 13. Booking PDFs and inbox files (DV-03, finding DEV-14)

Two places still sent a file's bytes to the model unredacted. Both are closed. Branch `local/gdpr-pdf-text`. Nothing was deployed or sent to a real server or model, and `supabase/` is unchanged.

**Gap 1: a booking PDF read whole.** The PDF's bytes are no longer sent, signed in or not (booking import needs an account on both apps, so it has no personal-key path).

1. A locked or damaged PDF is refused on the phone, as before.
2. The phone reads the PDF's text. iOS: PDFKit `PDFDocument.string`, page by page, up to 10 pages (`BookingPDF.maxPages`). Android has no text layer through `PdfRenderer`, so it reuses D-01's reader (`InboxSidecarReader`, `MlKitInboxSidecarReader`): the first 5 pages rendered one at a time and read with ML Kit.
3. The text is usable when it has at least **60 non-blank characters** and at least **70%** of them are letters or digits (`BookingPDFText.isUsable`, `BookingPdfText.isUsable`; the same numbers on both platforms). Usable text goes through the pasted-booking-text path (cut to 20,000 units as ever). The server placeholders and restores it.
4. Otherwise (a scan, a stamp, a garbled layer) page 1 is rendered and takes the painted-photo path of section 12, with its fail-closed rules. The person is told only page 1 was read, as for a long PDF before.
5. A PDF over 4.5 MB or 10 pages is no longer special: the text route has no such limit, and the old "too long to read" retry is gone because no PDF is sent.

**Gap 2: Smart Inbox files without a sidecar.** Who uploads: the share extension itself (a background `URLSession`, started by the extension), the app's uploader for the intents and in-app captures, and the app on the next open for anything left. The sidecar is stored beside the file when it is saved, so the choice is made at save time.

- **Share extension, PDFs:** PDFKit text layer, computed in the callback that copies the file (cheap, no rendering), under the same usable rule as Gap 1. Same 40,000-byte encoded bound and the same format as `ios_app` (`InboxTextSidecar.bounded`).
- **Share extension, images (decision, revised):** the extension reads the photo itself when it is safe (`InboxReadPolicy`). It makes a copy of at most 2,000 px with ImageIO (the full image is never decoded), reads it with Vision `.accurate` inside an `autoreleasepool`, with a 4 s budget, and only when `os_proc_available_memory()` shows at least 60 MB of headroom (an extension is capped near 120 MB). The text becomes the sidecar, in the same format, and the upload starts at once as before. When memory is short, the reading fails, finds no text or runs over 4 s, the item is **held** (a `.hold` marker; no process uploads it) until the app reads it. A scanned PDF is always held: rendering a page costs more than the photo copy.
- **When a held item is read:** (1) by the app's `BGAppRefresh` task (`InboxBackgroundRefresh`), which now runs `InboxUploader.app.drain` (read held items with Vision, then upload) before the inbox pull, within the task's time; a cancelled task leaves the file held. (2) By the app's next foreground or any in-app drain. The app asks for the refresh in 15 minutes while any item is held, otherwise every 4 hours; iOS decides the real time. The extension does not schedule it: a request made from an extension belongs to the extension's process and plist, and the handler (Vision, the drain) lives in the app, so only the app schedules (on each background and each run). So the delay appears only in the unusual case (low memory, slow or empty reading, a scanned PDF); most shares are read in the extension and upload at once. Nothing unread is ever uploaded.
- **App Intents (Shortcuts, Siri):** same rule as the extension (`InboxShareSidecar.plan`). Held items are read by the intent's own drain, which runs the backfill first, so in practice they upload at once.
- **A held file the phone can read no text from** is released after the app's reading, as it is. That is the only way its bytes go (see the table). A cancelled reading leaves the file held.
- **Android:** every capture path (the share target and the in-app add) goes through `InboxShareCapture`, which hands each file to D-01's `MlKitInboxSidecarReader`. Nothing needed changing. A test now pins that a PDF and a photo from the share path reach the envelope with the device's text.

### What reaches the model, path by path

| Path (signed in unless said) | What reaches the model | Why |
| --- | --- | --- |
| Receipt or bill photo (scan, library, receipt PDF page 1) | Painted photo, with placeholdered OCR text | Section 12 |
| Booking photo | Painted photo, with placeholdered OCR text | Section 12 |
| Booking PDF with a usable text layer (iOS) or usable OCR text (Android) | Placeholdered text only; no image, no PDF | This section, Gap 1 |
| Booking PDF with no usable text | Painted photo of page 1 (not sent at all if painting fails) | This section; fail closed |
| Pasted or shared booking text | Placeholdered text | `PII_LAYER.md` |
| Inbox, iOS app capture (Files, Photos, scanner) | Placeholdered sidecar text (PDF layer, else Vision) | D-01 |
| Inbox, iOS share extension or App Intent: PDF with a text layer | Placeholdered sidecar text | Gap 2 |
| Inbox, iOS share extension or App Intent: image, scanned PDF | Placeholdered sidecar text, after the app reads it (held until then) | Gap 2 |
| Inbox, Android share target or in-app add | Placeholdered sidecar text (ML Kit) | D-01 |
| Any inbox file where the phone read no text (blank or unreadable image, an Android read that timed out or failed, a PDF with no readable pages) | **Raw bytes** | Nothing to send instead; see below |
| Receipt or bill, signed out with the person's own key | **Raw photo**, straight to Anthropic on their key | Their own account; no plan service exists signed out |
| Receipt or bill photo that fails redaction (signed in) | Nothing: stays on the phone, the on-device route runs | Section 5 |

**Raw bytes remain in two cases only:** (1) the own-key, signed-out photo; (2) a file from which the phone could read no text at all (a photo with no printed text, handwriting, an unreadable scan, or a reader that timed out). Nothing placeholders pixels the phone can't read, so the server sends such a file as it is, as before.

**Disclosure.** Case 1 is the person's own account and is in Legal's "Your own Anthropic key". Case 2 is covered by the scanner notice's line that text the phone can't read is sent as it is (D-01, section 9 step 3). The inbox's own Smart filing settings text does not yet say it: owner to confirm the wording (OWNER REVIEW below). Not verified: real Vision and PDFKit reading on a device, and the extension in a real share (the simulator is blocked); the iOS logic was checked by unit tests compiled but not run, and `BookingPDFText` was run natively with `swiftc`.

**Strings.** No new user-visible string was added. OWNER REVIEW: whether the Smart filing setting needs a line saying that files the phone can't read are sent as they are.

**Wording decision (TXT-02, owner).** User-facing text does not promise that details are removed: we remove what we can, information may still be shared with Anthropic, and choosing Continue is the person's agreement. The redaction code is unchanged.
