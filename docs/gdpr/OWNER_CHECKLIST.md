# GDPR sweep: owner checklist

Everything the owner must do or decide for the GDPR sweep (`docs/gdpr/PLAN.md`). Gathered from `FINDINGS.md` and the sweep documents cited on each item. Nothing here is deployed, approved or applied. The Smart Inbox checklist (`docs/universal-inbox/OWNER_CHECKLIST.md`) still applies to the inbox.

## Production (each a separate yes)

1. **Approve the six new migrations**, after the Smart Inbox set (its item 19): `20261218140000_push_e2e_keys`, `20261218150000_gdpr_account_erasure`, `20261218150100_gdpr_inbox_minimise`, `20261218150200_gdpr_account_export`, `20261218150300_gdpr_personal_backup_prune`, `20261218160000_inbox_known_names`. None is live (`BASELINE_DB.md` §9; `PUSH_E2E.md` §8).
2. **Approve the changed functions**, deployed from the same commit: `parse-receipt`, `list-notify`, `inbox-worker`, `inbox-ingest`, `inbox-api`, `trip-ai`, `link-preview`, `places`, with their `_shared` modules. Dry run first, and follow `supabase/ROLLOUT.md` for each step.
3. **Deploy order: server before apps.** Migrations, then functions, then the iOS and Android builds. An app that redacts photos on an older `parse-receipt` gets 422 and makes no photo scan (`IMAGE_REDACTION.md` §9 step 1). An app that sends push keys on an older database gets `PGRST202` and retries without the key (`PUSH_E2E.md` §8).
4. **`PUSH_LEGACY_PLAINTEXT`** (`PUSH_E2E.md` E-10, §8). Unset, devices without a key still get the full alert text. When enough phones run keyed builds, set it to `off` on `list-notify` and `inbox-worker` with `supabase secrets set`. Then remove the legacy branch and the TRANSITION list in `supabase/tests/gdpr-third-party.test.mjs` together. Decide the date.

## Apple and Google

5. **Apple Developer portal**, before the iOS build with the new target: register the App ID `com.mwbm.Clearlist.NotificationService`, and give the app and the extension the keychain group `Y5XK559SV9.com.mwbm.Clearlist.push`, and no other target (`PUSH_E2E.md` §10; FINDINGS 3P-04).
6. **Play data-safety rows and the App Store privacy labels.** The Smart Inbox rows in `android/docs/PLAY_DATA_SAFETY.md` are marked DRAFT (DEV-06). The App Store labels are yours to fill in (`AUDIT_CLIENT.md` §9).

## Device checks (the simulator does not count)

7. **Sealed push** on an iPhone and an Android phone: the lock screen shows today's text, a tap opens the right list, and with the extension disabled the generic text still opens it (`PUSH_E2E.md` §10).
8. **Photo redaction** on a printed receipt, a bill and a boarding pass: the painted JPEG from the debug export, the restored booking reference, and how often Vision answers a part of a row with the whole row (`IMAGE_REDACTION.md` §9 step 2, §12).
9. **Share extension and booking PDFs**: a PDF with a text layer, a scanned PDF (held, then read by the background refresh), a photo shared from Photos, and the extension's memory limit (`IMAGE_REDACTION.md` §13).

## Decisions

10. **DB-02, a leaver's typed text in shared trips, lists and bills** (`BASELINE_DB.md` §10): (a) keep it and say so in the policy and on the delete page; (b) scrub identifiers in it; (c) let the leaver choose per list; or (d) remove the notes and free-text fields of the leaver's items.
11. **P1-M3, a second clock** for applied-action payloads and entity snapshots, which undo and reconciliation read (`BASELINE_DB.md` §9). A shorter payload clock needs a client change first.
12. **DB-09, capture-key labels after "Delete Smart Inbox Data"** (`BASELINE_DB.md` §10): keep them and say so in the sheet, blank them, or revoke the keys.
13. **AI-07, invoice payee bank details.** `INVOICE_SCHEMA` has no field for them, so the read drops them. Add a field, or accept the loss (`PII_LAYER.md`, "Exceptions").
14. **DEV-08, nutrition lookups.** Names are now generic, but the device IP still goes to Open Food Facts by default. The Settings switch is not built. Decide whether to add it.
15. **DB-07, where "Download My Data" sits.** It is in Settings ▸ Smart Inbox now. Decide whether to move it to the Account section; the Legal draft names its current place.
16. **Photos, three questions** (`IMAGE_REDACTION.md` §11). (Q1) a per-scan "send the photo as it is" for when redaction can't run: the design says no. (Q2) the own-key path: built as proposed, painted when a plan exists. (Q3) faces and signatures: not blacked out on receipts and bookings; adding face detection is a new Android dependency.
17. **DEV-10, list text on the Lock Screen.** Accepted. You may choose `.privacySensitive()` on the widgets and notifications.

## Wording to approve

18. **Every OWNER REVIEW string** (from `git diff main...HEAD | grep -n "OWNER REVIEW"`; the docs that only describe the marker are left out). By file:
    - `web/src/pages/Legal.tsx`: published sentences from G-05 (Camera: receipt, bill and booking) and D-01 (the first-use AI notice). This sweep's draft wording, marked in the file: placeholders before AI, blacked-out photos, the booking paragraph, the Anthropic entries under Who receives and International transfers, backup pruning, retention, sealed push, and Download My Data.
    - `ios/Clearlist/ServicesAIScanNotice.swift`: "Read With AI?", its message, Continue, Use On-Device, and "Read with your own Anthropic key."
    - `android/feature/receipts/src/main/res/values/strings.xml`: the same notice strings and the own-key line. `AiScanNotice.kt` and `AiScanNoticeSourcesTest.kt` point at it.
    - `ios/Clearlist/ServicesPhotoRedactionLogic.swift` and `android/core/features-logic/src/main/kotlin/com/mwbm/clearlist/core/featureslogic/PhotoRedaction.kt`: "Personal details couldn't be hidden on the photo, so it stayed on your phone."
    - `ios/Clearlist/ViewsInboxSettingsSection.swift` and `android/feature/settings/src/main/res/values/strings_inbox.xml`: the consent title and message, the footer, and the row title "Download My Data" (was "Export Smart Inbox Data").
    - `ios/Clearlist/ServicesInboxExport.swift` and `android/core/network/src/main/kotlin/com/mwbm/clearlist/core/network/inbox/InboxExport.kt`: the zip's name and the README note.
    - Added by TXT-01: the AI notice's new sentence, identical on both apps: (Replaced by TXT-02, on the owner's instruction: the notice no longer says details are blacked out. It now reads "ClearList sends this photo to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings." The scan record and its 90 days are in the privacy policy draft, not the notice; the Legal drafts follow, and Settings › Receipt AI has a new "Forget AI Scan Choice" row to withdraw it. Both OWNER REVIEW.) `web/src/pages/Legal.tsx` also has a new draft "Smart Inbox" section (`#smart-inbox`): what is captured, what is read on the device, placeholders, consent and withdrawal, retention (0, 30 or 90 days), Download My Data, Delete Smart Inbox Data, sealed alerts. It is inside a draft block and marked OWNER REVIEW.
    - Not yet in code, to decide: the AI notice does not say that text the phone can't read is sent as it is (`IMAGE_REDACTION.md` §9 step 3, §13); and the Smart filing setting has no line for files the phone can't read (`IMAGE_REDACTION.md` §13).

## Published wording that is now out of date

19. The published sentences below no longer match the code. The draft replacement for the first is in `Legal.tsx`. The others need your approval of new wording. The published text was not changed in this sweep.
    - Privacy, "Cloud backup of personal lists": "Deleting a personal list or item … not its backed-up copy" (DEV-05). The backup prune removes it at the next run.
    - Privacy, "Camera and photos": "text read on the device stays on it". A redacted scan now sends the recognised text, with personal details replaced by labels (DV-02).
    - Delete page, "What is kept": "Your display name stays on them as plain text" (DB-01, `b6974096`: the name is removed; items stay).
    - Delete page, "Delete some data": "Deleting a personal list or item in the app doesn't delete its cloud-backup copy" (DEV-05).
    - Privacy: no Smart Inbox text at all, though Smart Inbox sends content to Anthropic once it is on. A draft section now exists in `Legal.tsx` (TXT-01); it needs approval and publishing before it reaches users.

## Legal

20. **WEB-01 (high) and WEB-02 (medium): publish the policy.** Approve the Article 13 text, fill `[POSTAL ADDRESS — owner to supply]` and `[COMPANY NUMBER — owner to supply]`, and move the text out of the `DraftPolicy` blocks.
21. **WEB-04 (low).** The invite token in `/join?token=` reaches the host's access logs. Moving it to the fragment changes the invite format on both apps. Decide.
22. **WEB-05 (low).** Ask DreamHost how long host access logs and visitor IPs are kept.
23. **DB-10 (info).** On the live project, read-only: check that `auth.identities`, `auth.audit_log_entries` and the MFA and one-time-token tables are cleared on delete, and how long Edge and Supabase logs and backups keep data. Then fill `[SUPABASE BACKUP / PITR WINDOW]` in the Legal draft, and decide the deletion-receipt period, which the repo does not set (`[DELETION RECEIPT PERIOD]`).
