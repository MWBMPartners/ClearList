# GDPR sweep: findings

## Summary

54 rows. Counted from each row's Status column as it stands on this branch. A status that reads "as 3P-04" or "as AI-08" takes the referenced row's status (fixed).

| Status | Rows | high | medium | low-medium | low | info |
| --- | --- | --- | --- | --- | --- | --- |
| fixed | 42 | 6 | 19 | 2 | 15 | 0 |
| open | 0 | 0 | 0 | 0 | 0 | 0 |
| accepted | 6 | 0 | 1 | 0 | 4 | 1 |
| owner | 6 | 1 | 1 | 0 | 3 | 1 |
| **Total** | **54** | **7** | **21** | **2** | **22** | **2** |

- Eight fixed rows still carry an owner step (DEV-01, DEV-02, DEV-06, DEV-08, 3P-04, AI-07, DB-05, DB-07). They count as fixed; the steps are in `docs/gdpr/OWNER_CHECKLIST.md`.
- AI-06 counts as fixed for its names and addresses; its coordinates and opted-in flags are accepted.
- The six owner rows: WEB-01 (high); WEB-02 (medium); DB-02 was decided (keep, admins delete) on 18 Dec; WEB-04, WEB-05 and DB-09 (low); DB-10 (info).

One row per finding. Severity: **high** (personal data reaches a third party or survives erasure with no need), **medium** (more than the feature needs, or a right not fully met), **low** (hardening, wording). Status: open, fixed (commit), accepted (reason), owner (needs the owner's or a lawyer's answer).

| Id | Surface | Severity | Finding | Status |
| --- | --- | --- | --- | --- |
| DEV-01 | S-DEV | high | Receipt and bill photos go to Anthropic whole, with no notice before the first scan (booking import has one) | fixed: notice (D-01) and on-device photo redaction for receipts, bills and booking photos (`18a9b45c` server, `bf0ca5f0` apps; fail closed). Owner: device check of real photos (IMAGE_REDACTION §9 step 2) |
| DEV-02 | S-WEB | medium | The policy says OCR text is sent for scans; the apps send only the image | fixed `cebdc23b` (text; OWNER REVIEW marks) |
| DEV-03 | S-DEV | medium | Inbox images keep EXIF and GPS (share extension, picker, App Intents, Android share) | fixed `d917964a` (Android), `7c880a0d` (iOS); the server does it too since 22 December 2026, for captures no app sent (`_shared/inbox/image-metadata.ts`; not deployed) |
| DEV-04 | S-DEV | medium | A personal Anthropic key silently re-sends a failed scan from the device | fixed `faf3d847`, `936616b6` ("Read with your own Anthropic key.") |
| DEV-05 | S-DB | medium | Deleting a list or item in the app leaves its server backup copy until account deletion | fixed: server `22994c68`, apps `956091b1` (backup prune after every backup run) |
| DEV-06 | S-DEV | medium | Play data-safety notes lack the Smart Inbox; the extension privacy manifests declare nothing; the manifest says place search stays on the device | fixed `c51af9c5`, `92d561a5` (Play rows DRAFT for owner) |
| DEV-07 | S-DEV | low-medium | Shared and Safari URLs go with their fragment and token or tracking parameters | fixed `b0d6a977` (Android), `edf54d1b` (iOS); vectors `supabase/tests/url-sanitize-vectors.json` |
| DEV-08 | S-3P | low-medium | Printed item names go to Open Food Facts with the device IP, by default | fixed `7d8abf88`, `1fb2df25` (canonical name); a Settings switch is an owner choice |
| DEV-09 | S-LOG | low | Android release builds log error text | fixed `75f4d922` |
| DEV-10 | S-DEV | low | Widgets and notifications show list text on the Lock Screen | accepted: the glanceable list is the feature; owner may choose `.privacySensitive()` |
| DEV-11 | S-DEV | low | No app-switcher masking; Android backup includes receipts (deliberate, disclosed in draft) | accepted: disclosure via WEB-01 |
| DEV-12 | S-DEV | low | Android inbox files get no on-device OCR sidecar, so the model sees the whole image | fixed `84e6d457` (ML Kit sidecar, PDFs up to 5 pages) |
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
| AI-01 | S-AI | high | parse-receipt text parts have no scrub: a pharmacy receipt sends the NHS number and medication; booking text sends passport, date of birth and references | fixed `01c7de0f` (T-01: parse-receipt text placeholdered; the caller's name and e-mail are known names) |
| AI-02 | S-AI | high | Inbox extract, change, batch and count_tokens send the whole text; only classify blanks anything | fixed `01c7de0f` (every inbox path placeholdered; restore before validation) |
| AI-03 | S-AI | high | Article 9 phrases (allergy, wheelchair, halal, pregnancy, medication) reach the provider on every path | fixed `cfd1db35` (Article 9 lexicon: `⟦HEALTH_n⟧`, restored) |
| AI-04 | S-AI | medium | Classify blanks only e-mails, links, + phones and 10-digit runs; names, addresses, references, passports, dates of birth and plates go | fixed `cfd1db35` |
| AI-05 | S-AI | medium | The extraction `Link:` line carries the URL query (e-mail, `mc_eid`) | fixed `cfd1db35` (query and fragment become `⟦QUERY_n⟧`) |
| AI-06 | S-AI | medium | trip-ai sends typed names and addresses in plan names; coordinates to 4 decimals; the opted-in needs flags | names and addresses fixed (blanked, never restored); coordinates to 4 decimals and the opted-in needs flags accepted: they are the feature, under its opt-in |
| AI-07 | S-AI | medium | The sensitive gate holds back a sole trader's invoice (payee IBAN) and a shopping note naming a medication | fixed for the invoice (`01c7de0f`); statements and pharmacy receipts still held, as they should be. Owner: the invoice schema has no payee-bank field |
| AI-08 | S-AI | medium | Images and PDFs with no text go to the provider as bytes; the server can't scrub them (60 opaque parts in the corpus) | fixed for every path a phone can read (`bf0ca5f0`, `1e827233`); see IMAGE_REDACTION §13 |
| DB-01 | S-DB | medium | A deleted person's display name stays on other people's list items and feed rows | fixed `b6974096` (`20261218150000`: names and ids become NULL; both apps already render NULL) |
| DB-02 | S-DB | medium | Text a leaver typed into shared trips, lists and bills stays whole with the group, including special-category notes | decided (owner, 18 Dec 2026): keep. A leaver's items stay with the group, and only admins and the owner can delete them; everyone else deletes only items they added (built with list groups, `claude/list-groups`) |
| DB-03 | S-DB | low | A deleted person's user id stays in `last_modified_by` on lists and items | fixed `b6974096` |
| DB-04 | S-DB | low | Account deletion misses owner-less storage objects outside `inbox-private` | fixed `b6974096` (every bucket) |
| DB-05 | S-DB | medium | Derived inbox data (evidence, drafts, payloads, snapshots) outlives the retention purge, even at 0 days (P1-M3) | fixed `b6974096` (`20261218150100`: at the purge, derived data shrinks to what matching, reconciliation and undo read; quotes, validation, questions and typed drafts go). Applied-action payloads stay for undo: owner may choose a second clock (P1-M3) |
| DB-06 | S-DB | low | `inbox_jobs.carry` and `inbox_events.detail` run on their own clocks; events.detail held content | fixed `b6974096` (carry purged with the body; events.detail kept to ids, codes and counts on every write) |
| DB-07 | S-DB | medium | No account-wide export: access and portability are met for the inbox only | fixed: server `22994c68`, apps `956091b1`; moved to Settings ▸ Account on the owner's decision (DMD `234ee553`, `38e7d1fc`), shown to every signed-in person |
| DB-08 | S-DB | low | The Apple Maps cache can hold an address for up to 24 hours after deletion | accepted: the cache key is an HMAC with the functions' secret, so no row links to a person; entries expire in 24 h |
| DB-09 | S-DB | low | Capture-key and plan-grant labels survive "Delete Smart Inbox Data" by design | owner: say so in the sheet's wording |
| DB-10 | S-DB | info | Supabase Auth internals, Edge logs and backups can't be measured here | owner: ask Supabase |
| DB-11 | S-DB | info | Ledger rows stay, with no link to the person | accepted: not personal data once unlinked |
| AI-09 | S-AI | low | Classify's digit rule ate a date next to a phone and blanked a hotel's own phone | fixed `cfd1db35` (dates, times and amounts never join a phone; business labels keep their phone) |
| AI-10 | S-AI | low | Image and PDF parts are opaque to any server check | as AI-08 |
| AI-11 | S-AI | low | `count_tokens` is a second full copy of each request | fixed `01c7de0f` (same placeholdered body) |
| RT-1 | S-AI | high | Red team (51 unseen documents): 649 leaks and 127 business-data losses: names under unlisted labels, Welsh streets, wallets, MACs, handles, missing ID labels, zero-width and fullwidth tricks, CJK, gate codes, Article 9 beyond the lexicon; over-redaction of prices ("via"), venues and business names | fixed `e6f31326` (T-02): holdout leaks 651 → 63, losses 127 → 1; inbox known names (migration `20261218160000`). Residue: bare first names of non-members, a nickname, a lower-case name, a spoken phone number (pattern matching cannot catch these); T-03 fixes the last loss |
| DEV-14 | S-DEV | medium | Bytes still go to the model unredacted in two places: a booking PDF read whole, and Smart Inbox files captured by the iOS share extension or App Intents (no OCR sidecar there) | fixed `1e827233` (DV-03): booking PDFs go as placeholdered text or a painted page 1, never bytes; iOS share and App Intent files get a sidecar (PDFKit text; photos read by the app before upload). Raw bytes remain only for unreadable files and the signed-out own-key path. Follow-up: read photos in the extension or background refresh, so shares are not delayed |
| RT-2 | S-AI | high | Red team round 2 (42 unseen documents, blind): 59 of 153 canaries in clear (67 unique leaks: 41 fixable, 19 inherent, 7 design) and 10 losses. Names under foreign labels, postcodes after a masked street, local ID labels and checksums, Wi-Fi passwords, bracketed values, chat and iCal names; booking scans had no sensitive gate | fixed `be0927fc` (T-04): on holdout 2, fixable and design leaks 48 → 0; 14 inherent residue left with known names (18 without). Strict mode for sensitive booking scans; SECRET kind (never restored). One deliberate "loss": a medicine on a receipt is placeholdered as HEALTH and restored |
| CON-01 | S-DEV | medium | The AI scan notice promised removal and had no way to withdraw the remembered "Continue" | fixed `ebb3d725` (TXT-02): short notice ("some may still be shared… By continuing, you agree… You can change this in Settings") and Settings ▸ Receipt AI ▸ Forget AI Scan Choice on both apps |
| DEV-15 | S-DB | medium | Android does not stop Smart Inbox uploads already in flight when the person deletes their inbox data, signs out or deletes the account (iOS does), so a capture can still reach the server after erasure | fixed `06e9f4b9` (AC-01: `InboxUploader.cancelAll(scope)` before delete, sign-out and account deletion; the three iOS tests ported) |
