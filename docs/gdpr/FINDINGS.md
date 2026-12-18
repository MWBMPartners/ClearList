# GDPR sweep: findings

One row per finding. Severity: **high** (personal data reaches a third party or survives erasure with no need), **medium** (more than the feature needs, or a right not fully met), **low** (hardening, wording). Status: open, fixed (commit), accepted (reason), owner (needs the owner's or a lawyer's answer).

| Id | Surface | Severity | Finding | Status |
| --- | --- | --- | --- | --- |
| DEV-01 | S-DEV | high | Receipt and bill photos go to Anthropic whole, with no notice before the first scan (booking import has one) | open: wave 3 (notice + on-device redaction) |
| DEV-02 | S-WEB | medium | The policy says OCR text is sent for scans; the apps send only the image | fixed `cebdc23b` (text; OWNER REVIEW marks) |
| DEV-03 | S-DEV | medium | Inbox images keep EXIF and GPS (share extension, picker, App Intents, Android share) | fixed `d917964a` (Android), `7c880a0d` (iOS) |
| DEV-04 | S-DEV | medium | A personal Anthropic key silently re-sends a failed scan from the device | open: wave 3 (one line of notice) |
| DEV-05 | S-DB | medium | Deleting a list or item in the app leaves its server backup copy until account deletion | server fixed `22994c68` (`clearlist_backup_prune`, API_CONTRACT §8.1); apps: wave E-01 |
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
| 3P-01 | S-3P | medium | Link fetches forward `email=`, `mc_eid=`, `utm_*` and token parameters to the target site | fixed `08fcd6fe` (first hop of safeFetch: link-preview and the inbox page fetch; what is stored stays as shared) |
| 3P-02 | S-3P | low | `Accept-Language` and a ClearList user agent go with link fetches | accepted: no person identified |
| 3P-03 | S-3P | low | Place ETA sends the origin at about 0.1 m | fixed `e6aaf801` (origin and destinations at 4 decimals) |
| 3P-04 | S-3P | medium | List alerts carry the actor's full display name through Apple and Google | fixed: backend `1c28b04a` (P-01), apps `c1f2225e` (PC-01: iOS Notification Service Extension, Android). Apple and Google see "ClearList / New activity" plus ciphertext. Owner: register the NotificationService App ID and push keychain group; set `PUSH_LEGACY_PLAINTEXT=off` once old app versions are gone |
| 3P-05 | S-3P | low | The list name is the alert title | as 3P-04 |
| 3P-06 | S-3P | medium | Item names and note text (possibly Article 9) go in list alerts | as 3P-04 |
| 3P-07 | S-3P | low | Bill and settlement alerts carry merchant, payer name and amount | as 3P-04 |
| AI-01 | S-AI | high | parse-receipt text parts have no scrub: a pharmacy receipt sends the NHS number and medication; booking text sends passport, date of birth and references | open: T-01 (placeholder layer) |
| AI-02 | S-AI | high | Inbox extract, change, batch and count_tokens send the whole text; only classify blanks anything | open: T-01 |
| AI-03 | S-AI | high | Article 9 phrases (allergy, wheelchair, halal, pregnancy, medication) reach the provider on every path | open: T-01 |
| AI-04 | S-AI | medium | Classify blanks only e-mails, links, + phones and 10-digit runs; names, addresses, references, passports, dates of birth and plates go | open: T-01 |
| AI-05 | S-AI | medium | The extraction `Link:` line carries the URL query (e-mail, `mc_eid`) | open: T-01 |
| AI-06 | S-AI | medium | trip-ai sends typed names and addresses in plan names; coordinates to 4 decimals; the opted-in needs flags | open: T-01 (names, addresses); needs flags are the feature, under opt-in |
| AI-07 | S-AI | medium | The sensitive gate holds back a sole trader's invoice (payee IBAN) and a shopping note naming a medication | open: T-01 to check whether placeholders let them through |
| AI-08 | S-AI | medium | Images and PDFs with no text go to the provider as bytes; the server can't scrub them (60 opaque parts in the corpus) | open: wave 3 (device OCR plus region redaction) |
| DB-01 | S-DB | medium | A deleted person's display name stays on other people's list items and feed rows | fixed `b6974096` (`20261218150000`: names and ids become NULL; both apps already render NULL) |
| DB-02 | S-DB | medium | Text a leaver typed into shared trips, lists and bills stays whole with the group, including special-category notes | owner: keep (the group's content), scrub identifiers in it, or offer the leaver a choice |
| DB-03 | S-DB | low | A deleted person's user id stays in `last_modified_by` on lists and items | fixed `b6974096` |
| DB-04 | S-DB | low | Account deletion misses owner-less storage objects outside `inbox-private` | fixed `b6974096` (every bucket) |
| DB-05 | S-DB | medium | Derived inbox data (evidence, drafts, payloads, snapshots) outlives the retention purge, even at 0 days (P1-M3) | fixed `b6974096` (`20261218150100`: at the purge, derived data shrinks to what matching, reconciliation and undo read; quotes, validation, questions and typed drafts go). Applied-action payloads stay for undo: owner may choose a second clock (P1-M3) |
| DB-06 | S-DB | low | `inbox_jobs.carry` and `inbox_events.detail` run on their own clocks; events.detail held content | fixed `b6974096` (carry purged with the body; events.detail kept to ids, codes and counts on every write) |
| DB-07 | S-DB | medium | No account-wide export: access and portability are met for the inbox only | server fixed `22994c68` (`clearlist_account_export`, API_CONTRACT §12; leaver coverage 15 → 43 of 50 tables); apps: wave E-01 |
| DB-08 | S-DB | low | The Apple Maps cache can hold an address for up to 24 hours after deletion | accepted: the cache key is an HMAC with the functions' secret, so no row links to a person; entries expire in 24 h |
| DB-09 | S-DB | low | Capture-key and plan-grant labels survive "Delete Smart Inbox Data" by design | owner: say so in the sheet's wording |
| DB-10 | S-DB | info | Supabase Auth internals, Edge logs and backups can't be measured here | owner: ask Supabase |
| DB-11 | S-DB | info | Ledger rows stay, with no link to the person | accepted: not personal data once unlinked |
