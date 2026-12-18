# GDPR sweep: findings

One row per finding. Severity: **high** (personal data reaches a third party or survives erasure with no need), **medium** (more than the feature needs, or a right not fully met), **low** (hardening, wording). Status: open, fixed (commit), accepted (reason), owner (needs the owner's or a lawyer's answer).

| Id | Surface | Severity | Finding | Status |
| --- | --- | --- | --- | --- |
| DEV-01 | S-DEV | high | Receipt and bill photos go to Anthropic whole, with no notice before the first scan (booking import has one) | open: wave 3 (notice + on-device redaction) |
| DEV-02 | S-WEB | medium | The policy says OCR text is sent for scans; the apps send only the image | open: G-05 (text) |
| DEV-03 | S-DEV | medium | Inbox images keep EXIF and GPS (share extension, picker, App Intents, Android share) | open: G-05 |
| DEV-04 | S-DEV | medium | A personal Anthropic key silently re-sends a failed scan from the device | open: wave 3 (one line of notice) |
| DEV-05 | S-DB | medium | Deleting a list or item in the app leaves its server backup copy until account deletion | open: wave 2 (SQL) |
| DEV-06 | S-DEV | medium | Play data-safety notes lack the Smart Inbox; the extension privacy manifests declare nothing; the manifest says place search stays on the device | open: G-05 (text) |
| DEV-07 | S-DEV | low-medium | Shared and Safari URLs go with their fragment and token or tracking parameters | open: G-05 |
| DEV-08 | S-3P | low-medium | Printed item names go to Open Food Facts with the device IP, by default | open: G-05 (send the canonical name) |
| DEV-09 | S-LOG | low | Android release builds log error text | open: G-05 |
| DEV-10 | S-DEV | low | Widgets and notifications show list text on the Lock Screen | accepted: the glanceable list is the feature; owner may choose `.privacySensitive()` |
| DEV-11 | S-DEV | low | No app-switcher masking; Android backup includes receipts (deliberate, disclosed in draft) | accepted: disclosure via WEB-01 |
| DEV-12 | S-DEV | low | Android inbox files get no on-device OCR sidecar, so the model sees the whole image | open: wave 3 |
| DEV-13 | S-DEV | low | MapKit search text goes to Apple; plain place search is not disclosed | open: G-05 (text) |
| WEB-01 | S-WEB | high | The published privacy page omits the Article 13 sections (they are draft-flagged off): lawful bases, processors, transfers, retention, rights, controller address, Smart Inbox | owner: approve text, fill address and company number, then publish |
| WEB-02 | S-WEB | medium | Draft text discloses FCM, OpenFreeMap, backup, usage records and transfers that the published page doesn't | owner: with WEB-01 |
| WEB-03 | S-WEB | low | No Content-Security-Policy | open: G-05 |
| WEB-04 | S-WEB | low | The invite token in `/join?token=` reaches the host's access logs | owner: moving it to the fragment changes the invite format on both apps |
| WEB-05 | S-WEB | low | Visitor IPs are processed by the host; host log retention unknown | owner: ask DreamHost |
| LOG-01 | S-LOG | low | list-notify logged the push provider's `reason` verbatim | fixed `7040f27c` |
| LOG-02 | S-LOG | low | The worker logged a database error's `hint` unchecked | fixed `7040f27c` |
| 3P-01 | S-3P | medium | Link fetches forward `email=`, `mc_eid=`, `utm_*` and token parameters to the target site | open: server-side strip with G-05's vectors (tracking always; tokens for previews) |
| 3P-02 | S-3P | low | `Accept-Language` and a ClearList user agent go with link fetches | accepted: no person identified |
| 3P-03 | S-3P | low | Place ETA sends the origin at about 0.1 m | open: round to 4 decimals (about 11 m) |
| 3P-04 | S-3P | medium | List alerts carry the actor's full display name through Apple and Google | backend fixed (P-01, `docs/gdpr/PUSH_E2E.md`): a device with a key gets ciphertext and "ClearList" / "New activity". Open until the apps send keys; then a transition for older apps until the owner sets `PUSH_LEGACY_PLAINTEXT=off` |
| 3P-05 | S-3P | low | The list name is the alert title | as 3P-04 |
| 3P-06 | S-3P | medium | Item names and note text (possibly Article 9) go in list alerts | as 3P-04 |
| 3P-07 | S-3P | low | Bill and settlement alerts carry merchant, payer name and amount | as 3P-04 |
