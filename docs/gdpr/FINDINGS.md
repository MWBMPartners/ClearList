# GDPR sweep: findings

One row per finding. Severity: **high** (personal data reaches a third party or survives erasure with no need), **medium** (more than the feature needs, or a right not fully met), **low** (hardening, wording). Status: open, fixed (commit), accepted (reason), owner (needs the owner's or a lawyer's answer).

| Id | Surface | Severity | Finding | Status |
| --- | --- | --- | --- | --- |
| DEV-01 | S-DEV | high | Receipt and bill photos go to Anthropic whole, with no notice before the first scan (booking import has one) | open: wave 3 (notice + on-device redaction) |
| DEV-02 | S-WEB | medium | The policy says OCR text is sent for scans; the apps send only the image | fixed `cebdc23b` (text; OWNER REVIEW marks) |
| DEV-03 | S-DEV | medium | Inbox images keep EXIF and GPS (share extension, picker, App Intents, Android share) | fixed `d917964a` (Android), `7c880a0d` (iOS) |
| DEV-04 | S-DEV | medium | A personal Anthropic key silently re-sends a failed scan from the device | open: wave 3 (one line of notice) |
| DEV-05 | S-DB | medium | Deleting a list or item in the app leaves its server backup copy until account deletion | open: wave 2 (SQL) |
| DEV-06 | S-DEV | medium | Play data-safety notes lack the Smart Inbox; the extension privacy manifests declare nothing; the manifest says place search stays on the device | fixed `c51af9c5`, `92d561a5` (Play rows DRAFT for owner) |
| DEV-07 | S-DEV | low-medium | Shared and Safari URLs go with their fragment and token or tracking parameters | fixed `b0d6a977` (Android), `edf54d1b` (iOS); vectors `supabase/tests/url-sanitize-vectors.json` |
| DEV-08 | S-3P | low-medium | Printed item names go to Open Food Facts with the device IP, by default | fixed `7d8abf88`, `1fb2df25` (canonical name); a Settings switch is an owner choice |
| DEV-09 | S-LOG | low | Android release builds log error text | fixed `75f4d922` |
| DEV-10 | S-DEV | low | Widgets and notifications show list text on the Lock Screen | accepted: the glanceable list is the feature; owner may choose `.privacySensitive()` |
| DEV-11 | S-DEV | low | No app-switcher masking; Android backup includes receipts (deliberate, disclosed in draft) | accepted: disclosure via WEB-01 |
| DEV-12 | S-DEV | low | Android inbox files get no on-device OCR sidecar, so the model sees the whole image | open: wave 3 |
| DEV-13 | S-DEV | low | MapKit search text goes to Apple; plain place search is not disclosed | fixed `92d561a5` (manifest comment) |
| WEB-01 | S-WEB | high | The published privacy page omits the Article 13 sections (they are draft-flagged off): lawful bases, processors, transfers, retention, rights, controller address, Smart Inbox | owner: approve text, fill address and company number, then publish |
| WEB-02 | S-WEB | medium | Draft text discloses FCM, OpenFreeMap, backup, usage records and transfers that the published page doesn't | owner: with WEB-01 |
| WEB-03 | S-WEB | low | No Content-Security-Policy | fixed `580c5a7b` (CSP, checked in headless Chrome) |
| WEB-04 | S-WEB | low | The invite token in `/join?token=` reaches the host's access logs | owner: moving it to the fragment changes the invite format on both apps |
| WEB-05 | S-WEB | low | Visitor IPs are processed by the host; host log retention unknown | owner: ask DreamHost |
| LOG-01 | S-LOG | low | list-notify logged the push provider's `reason` verbatim | fixed `7040f27c` |
| LOG-02 | S-LOG | low | The worker logged a database error's `hint` unchecked | fixed `7040f27c` |
| 3P-01 | S-3P | medium | Link fetches forward `email=`, `mc_eid=`, `utm_*` and token parameters to the target site | open: server-side strip with G-05's vectors (tracking always; tokens for previews) |
| 3P-02 | S-3P | low | `Accept-Language` and a ClearList user agent go with link fetches | accepted: no person identified |
| 3P-03 | S-3P | low | Place ETA sends the origin at about 0.1 m | open: round to 4 decimals (about 11 m) |
| 3P-04 | S-3P | medium | List alerts carry the actor's full display name through Apple and Google | open: wave 3, encrypted push payloads (same text on screen, ciphertext to Apple and Google) |
| 3P-05 | S-3P | low | The list name is the alert title | open: with 3P-04 |
| 3P-06 | S-3P | medium | Item names and note text (possibly Article 9) go in list alerts | open: with 3P-04 |
| 3P-07 | S-3P | low | Bill and settlement alerts carry merchant, payer name and amount | open: with 3P-04 |
| AI-01 | S-AI | high | parse-receipt text parts have no scrub: a pharmacy receipt sends the NHS number and medication; booking text sends passport, date of birth and references | open: T-01 (placeholder layer) |
| AI-02 | S-AI | high | Inbox extract, change, batch and count_tokens send the whole text; only classify blanks anything | open: T-01 |
| AI-03 | S-AI | high | Article 9 phrases (allergy, wheelchair, halal, pregnancy, medication) reach the provider on every path | open: T-01 |
| AI-04 | S-AI | medium | Classify blanks only e-mails, links, + phones and 10-digit runs; names, addresses, references, passports, dates of birth and plates go | open: T-01 |
| AI-05 | S-AI | medium | The extraction `Link:` line carries the URL query (e-mail, `mc_eid`) | open: T-01 |
| AI-06 | S-AI | medium | trip-ai sends typed names and addresses in plan names; coordinates to 4 decimals; the opted-in needs flags | open: T-01 (names, addresses); needs flags are the feature, under opt-in |
| AI-07 | S-AI | medium | The sensitive gate holds back a sole trader's invoice (payee IBAN) and a shopping note naming a medication | open: T-01 to check whether placeholders let them through |
| AI-08 | S-AI | medium | Images and PDFs with no text go to the provider as bytes; the server can't scrub them (60 opaque parts in the corpus) | open: wave 3 (device OCR plus region redaction) |
