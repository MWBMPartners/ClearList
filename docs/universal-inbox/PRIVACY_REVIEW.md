# Smart Inbox privacy review pack (DRAFT)

**Not legal advice.** This is draft review material for the owner, prepared by S2-17 from the repository's own documents. It is not legal certification (`BLOCKERS.md` B7; `BRIEF.md` §5). S2-19 resolved every earlier check marker that the code or the repository could answer. What is left is worded as an **Owner question** (the owner, Apple, Anthropic, Supabase or a lawyer must answer it) and needs a decision or a source before the wording is used.

Sources: `CONTRACT.md` (cited as CONTRACT §), `PLAN.md`, `SECURITY_REVIEW_S1.md`, `PROGRESS.md`, `BENCHMARK.md`, `supabase/ROLLOUT.md` (cited by its section heading) and `supabase/scripts/inbox-rollout.md`. Sections 2 to 4 also cite the GDPR sweep documents in `docs/gdpr/` (by file and section) and commits on `claude/gdpr-sweep`.

---

## 1. What data is processed

| Category | What it is | Where it is defined |
| --- | --- | --- |
| Captured content | Files (PDF, JPEG, PNG, HEIC, HEIF or plain text), text, shared URLs, the source title and URL. Device-made PDF or OCR text as a sidecar, up to 40 KB encoded. | CONTRACT §2, §6; ROLLOUT "Smart Inbox core"; PROGRESS S2-07 |
| Originals | The stored files, in the private bucket `inbox-private`, under the account's prefix. The bucket limit is 10,000,000 bytes. | ROLLOUT "Smart Inbox core" |
| Extracted fields | The model or parser output for an import (`inbox_extractions`), and typed drafts (budget expense, place, bill split, shopping items). | PLAN §2; CONTRACT §17.3 |
| Proposed and applied actions | Trip plans, receipts, recipes, list links, and cancellations or refunds, each with its state and its undo marker. | PLAN §2; CONTRACT §8, §11 |
| Rules | Learned rules and the evidence for them, from the owner's own decisions. Corrections are recorded as evidence. | CONTRACT §14; PLAN §2 |
| Events and operator records | `inbox_events` (ids, codes and counts, no content). `clearlist_inbox_ops_log` (operator actions, never content). | CONTRACT §13, §16.1 |
| Notification records | What the notifier sent, and the digest and urgent preferences (digest time, time zone). APNs payloads carry only a count. | CONTRACT §16.6; ROLLOUT "Smart Inbox digest and urgent alerts" |
| Settings and consent | `inbox_settings` (`consent_version`, `consent_at`, `consent_revoked_at`, `default_lane`, `auto_file`, `retention_days`). | PLAN §2 |
| Device and access | Device id in the capture envelope. Capture keys, stored as hashes, with a 256-bit secret. | CONTRACT §2; PLAN §2; SECURITY_REVIEW_S1, "Checked and sound" |
| Usage meters | AI task ledger (`clearlist_ai_tasks`), spend (`clearlist_ai_spend`), plan grants. | ROLLOUT "Smart Inbox queue and ledger" |
| Queue state | Jobs and batches, including a job's carried state for overnight work. | PLAN §2; CONTRACT §13 |
| Reference keys | Keyed hashes of booking references and order numbers, used to match amendments. No raw reference is stored. | CONTRACT §15; ROLLOUT "Smart Inbox reconciliation" |

---

## 2. Where it is stored and for how long

Default retention is 30 days (D7). The owner may choose 0, 30 or 90.

| Data | Where | How long (from the documents) |
| --- | --- | --- |
| Originals | `inbox-private` | Kept for the owner's `retention_days` after the import ends. An import has ended when it is filed, dismissed or undone (counted from `resolved_at`), or duplicate or failed (counted from its last change). Imports in flight, in review, `ready` or held keep their originals. With no settings row, 30 days (CONTRACT §16.4, step 2). |
| Text and URL bodies | The import row | The same clock as originals. The body, the file name and the title and links in `source` are blanked; `body_purged_at` is set and the row stays (CONTRACT §16.4, "Bodies"). The job's carried state (`inbox_jobs.carry`) is cleared with it (DB-06, `b6974096`). |
| Held imports (quota or consent) | The import row | `retain_until` is 45 days (`quota_hold_days`). A `quota_held` import past that is `failed` with `hold_expired`. A `consent_held` import untouched for 45 days is `failed` the same way (CONTRACT §11.8, §16.4 step 1). |
| Storage objects | `inbox-private` | Queued for deletion, then removed by the worker. A failure only delays removal. An orphan object is queued too (CONTRACT §16.4, steps 3 and "Storage objects"). |
| Events | `inbox_events` | Pruned after 365 days (CONTRACT §16.4 step 4). Since `b6974096` (migration `20261218150100`, DB-06) each write keeps only ids, codes, counts and flags. |
| Notification records | `inbox_notifications` | Pruned after 90 days. |
| Jobs and batches | Queue tables | Finished ones after 30 days; dead jobs after 90 days. |
| Operator log | `clearlist_inbox_ops_log` | Pruned after 400 days. |
| Learned-rule evidence | `inbox_rule_evidence` | Pruned after 180 days. Learned rules that nothing supports any more are removed, and rules turned off a year ago are removed (CONTRACT §14, §16.4; PLAN §2). |
| Capture keys | `inbox_capture_keys` | A key unused for 90 days (`key_idle_days`) is refused (ROLLOUT "Smart Inbox review follow-ups"). |
| Typed drafts | `inbox_typed_drafts` | Cascade with their import (CONTRACT §17.3). |
| Content hash | The import row | Kept after the body is blanked, with the status, ledger and history (CONTRACT §16.4). It is a hash of personal content (see open question 9). |
| Extracted fields after body purge | `inbox_extractions`, `inbox_actions`, `inbox_typed_drafts`, `inbox_entity_versions` | Minimised at the body purge since `b6974096` (migration `20261218150100`, DB-05). The purge now blanks each extraction's verbatim quotes (`evidence`, except the verified flag of a booking reference, which matching reads), `validation`, `question`, the non-code free text of `match`, typed-draft and snapshot keys that no reader reads, and the free text of an applied or undone action beyond its ids (check the exact keys in the migration). It keeps what a later step reads: the extraction's draft facts (matching against later imports), the verified flag, each applied or undone action's payload (undo has no time limit, and both apps parse it whole), and each entity's snapshot (reconciliation). Those stay until "Delete Smart Inbox Data" (`inbox_delete_my_data`) or account deletion. A second, shorter clock for them is an owner decision (P1-M3; `docs/gdpr/BASELINE_DB.md` §9). |
| On the device | App Group files and the Keychain | Undo markers are kept under `inbox:<scope>`; `forget` clears the outbox, cache and key on sign-out and on deletion (PROGRESS, S1-15b row). The Keychain item is `AfterFirstUnlockThisDeviceOnly` and not synchronised (SECURITY_REVIEW_S1, "Checked and sound"). |
| Account deletion | All inbox tables | Every table cascades from `auth.users`. The account's `inbox-private` prefix is removed by `clearlist_deletion_storage` (PLAN §2; ROLLOUT "Smart Inbox core"). Since `b6974096` (DB-01 to DB-04) the account's prefix is removed from every storage bucket, and a leaver's name and id are removed from the shared lists, trips and bills they were on, which keep the items and text the leaver typed. Whether that typed text should be scrubbed is an owner decision (DB-02; `docs/gdpr/BASELINE_DB.md` §10). |
| Backups | Supabase backups | Not covered by the repository. **Owner question:** how long do Supabase's backups keep deleted data on this project's plan, and does a restore bring purged rows or originals back (open question 7)? |

---

## 3. Who it is shared with

**The AI provider (Anthropic, through `ANTHROPIC_API_KEY`).** Only after consent.

- **Consent gate.** Without consent there is no model call. A deterministic parse still runs, and the import is `consent_held` (CONTRACT §13, "consent, object"). The database checks consent again at every model call (`clearlist_ai_call_begin`, CONTRACT §13, "route").
- **What is sent (checked in the code, S2-18; SECURITY_REVIEW_P1, fact 4).** Only after consent, and only for an item the rules could not read. A JSON-LD page, an ICS file, a plain link, a duplicate and a reconciliation the rules settle send nothing.
  - **Personal values go as placeholders (decision G-D1, December 2026; `docs/gdpr/PII_LAYER.md`).** Before any text leaves, names, e-mails, phones, addresses, postcodes, booking and loyalty references, passport, national and NHS numbers, dates of birth, IBANs and bank details, plates, IPs, link queries and Article 9 phrases (health, access needs, pregnancy, religion-linked meals) become typed placeholders such as `⟦NAME_1⟧`. Card numbers are masked for good ("•••• 1234"). The map stays in memory for the request; the reply is restored before it is validated or stored, so the person still gets the values. On the fake corpus no persona value reaches the provider on any text path (`gdpr-ai-egress.test.mjs`, zero leaks). On a 51-document hold-out set the detector still let 63 values through and over-redacted one business detail (counted once per AI path that sends each document, so the distinct misses are fewer; `docs/gdpr/REDTEAM_1.md`, `e6f31326`). Detection is by pattern and label, so it is not a guarantee (PII_LAYER, "Limits").
  - **Classification**, when the rules can't tell the domain: the placeholdered text, at most 2,000 characters, with suspect lines removed. A link keeps its scheme, host and path, with its query and fragment as a placeholder; only script, data, tel and mail links are blanked (`prompts.ts` `minimalText`; `docs/gdpr/PII_LAYER.md`).
  - **Extraction:** one document block titled "Shared content", marked untrusted. It holds "Title:" (the share's title), "Link:" (the shared or source URL, its query and fragment a placeholder), then the item's cleaned and placeholdered text, at most 10 pages, cut at a line boundary. The text is a text item's body, the device's sidecar (PDF text or OCR), a `text/plain` file's own text, or the fetched page's text.
  - **A file the phone read no text from:** its bytes instead, as a PDF document or a JPEG or PNG image, within the cost ceiling. These are not placeholdered, because the server can't read inside them. A file with readable text goes as placeholdered text instead: the phone reads PDFs and photos before upload (`1e827233`, DV-03; `docs/gdpr/IMAGE_REDACTION.md` §13). Painting the photo on the phone is done for receipts, bills and bookings, not for Smart Inbox files.
  - **A fixed instruction after it:** the capture's local date, its IANA time zone and the device's locale.
  - **A `count_tokens` call** with the same content before a large request, and one small `routeChange` call for a change notice the rules couldn't read.
  - **The overnight lane:** the same request in a Message Batches call. The map is not kept overnight: the result is restored with a map rebuilt from the stored item, and only if a digest shows the rebuilt request is the one sent.
  - **Receipt, bill and booking scans (parse-receipt):** the photo is blacked out on the phone first (receipts, bills and booking photos), and its OCR text is placeholdered the same way; the reply is restored before it is parsed. A booking PDF with usable text goes as placeholdered text only; a PDF without it goes as a painted picture of its first page. Where the phone can't black out a photo, it is not sent (`docs/gdpr/IMAGE_REDACTION.md` §12-13). **Trip AI:** names in the trip are blanked ("…"), not placeholdered, and nothing is restored.
- **Limits on what is sent.** At most 10 relevant pages (PLAN §5, lever 4). The per-task ceiling applies (PLAN §5). BRIEF §3 asks that a user's whole history is not sent. Context matching runs on the server against the owner's earlier imports and shared trips the owner belongs to (CONTRACT §13, "load"), after the model call: the request holds the one item only, never the matching context, the person's other imports, trips, lists, receipts or rules (checked in the code, S2-18; `prompts.ts` `buildPrompt`).
- **What is never sent, as the documents describe it:**
  - no personal history is uploaded to the server for device matching (PLAN §0 #5);
  - the server never writes personal domain data (PLAN §0 #4);
  - no global model is trained on personal content (BRIEF §4, "Learning");
  - logs never carry text, names, URLs, ids, headers or model replies (CONTRACT §13, "Logs").
- **Identifiers (checked in the code, S2-18).** No owner id, device id, capture key, import id or account detail is in a model request. The headers carry the API key and the API version only, and no `metadata` field is sent. The one identifier is the overnight lane's `custom_id`, the job's random server UUID, which names nothing outside the database (`model.ts`, `batch.ts`). The content itself could identify the person; since G-D1 the personal values in text are placeholders, but a raw image or PDF (the two cases in `docs/gdpr/IMAGE_REDACTION.md` §13) still carries whatever it prints, and a value no detector recognises (PII_LAYER, "Limits") still goes.
- **The trip-ai path (fixed).** `trip-ai` v1's `outgoing()` left part of a UUID unblanked. v2 was deployed on 17 December 2026 with every id blanked whole (`supabase/ROLLOUT.md`, header note; commit `13b96e6b`). It was never in the inbox path, but it was a disclosure to the same provider (open question 3, now closed).

**Supabase** hosts the database, Storage, the Edge functions and the cron jobs (ROLLOUT; `inbox-rollout.md`). `supabase/config.toml` records the project's region as `eu-west-1` (Ireland, inside the EEA). **Owner question:** confirm the region in the Supabase dashboard, and put Supabase's processor terms (data processing addendum) in place; they are not in the repository.

**Apple.** APNs carries a content-free push. The body is only a count, and `importID` is sent only for one urgent alert (CONTRACT §16.6).

**Shared link targets.** The server requests a shared URL directly, with no cookies or auth headers. The target site sees the server's request (CONTRACT §13; SECURITY_REVIEW_S1, "Checked and sound"). Since `08fcd6fe` the first request of a link fetch drops tracking, token and e-mail parameters (`utm_*`, `mc_eid`, `email` and similar), and the apps drop them, and the fragment, when a link is queued (`b0d6a977`, `edf54d1b`; DEV-07, 3P-01). The target site still sees the server's address and a ClearList user agent (3P-02, accepted). Users should be told this (open question 12).

**Not used in Part 1.** Email (trusted only, reserved for Part 2; CONTRACT §4).

---

## 4. Consent and withdrawal; export and deletion

**Consent**
- Consent is recorded in `inbox_settings` as `consent_version` and `consent_at` (PLAN §2). The consent sheet text is an OWNER REVIEW string (PROGRESS, S1-12 row).
- Consenting reads nothing that is already held. The user chooses "organise the held items", which calls `inbox_resume_consent_held()`. Consent alone reads nothing shared before (CONTRACT §11.8).
- A capture made before consent is `consent_held` until the user chooses to organise it.

**Withdrawal**
- `inbox_revoke_consent()` (authenticated) records a withdrawal: it sets `inbox_settings.consent_revoked_at` and writes the event `consent.revoked`; `consent_at` stays as the record of when consent was given. The iOS Settings section calls it (`ServicesInboxSettings.swift`). Checked in the code, S2-18.
- Once consent is gone, the database refuses the next model call, so no new content goes to the provider (CONTRACT §13, "route").
- A batch already sent to the overnight lane before withdrawal can't be recalled from the provider. When its result is read, the worker finds no consent: the import is held `consent_held` with no action and no charge, and the call's cost still counts against the month (`batch.ts` `resolve`, `policy.ts` `decide`). Checked in the code, S2-18.

**Export (access and portability)**
- `inbox_export` (authenticated), or `inbox-api` `{"op":"export"}` with the JWT. One page at a time, 1 to 100 items, default 25 (CONTRACT §16.5).
- The export holds the account settings, the notification preferences, capture keys (without their hashes), plan grants, rules and evidence, entities and their versions, events, and each import with its attachments, extractions, actions, events, task, calls and drafts. Originals come as 600-second signed URLs.
- Left out: secrets and the keyed reference hashes (CONTRACT §16.5).
- The file format (read from `ServicesInboxExport.swift` and Android A-04's `InboxExportFiles`): one zip, "ClearList Smart Inbox export.zip", holding `clearlist-smart-inbox-export.json` (every page joined), a `README.txt` and an `originals/` folder of the retained originals. An original that can't be downloaded is listed in the README by its ids and the rest carries on; the signed links never reach the file.
- **Account-wide export (DB-07).** Server `22994c68` (`clearlist_account_export`, migration `20261218150200`, paged); apps `956091b1` (E-01). Settings ▸ Account ▸ Download My Data (moved from Smart Inbox, 12-18) builds one zip: `clearlist-account-export.json` (profile, lists, items, trips, plans, votes, RSVPs, invites, bills, splits, settlements, recurring bills, recipes, trip-AI data, usage and the AI ledger, and push devices without their tokens), the Smart Inbox folder when the account has the inbox, and a README. A server without the RPC gives the inbox-only zip, and its README says the account data is not there yet. Every signed-in person sees the row. Secrets are left out, including the sealed-push key table. Owner: consider moving the row to the Account section (`docs/gdpr/OWNER_CHECKLIST.md`).
- **Personal backup prune (DEV-05).** Server `22994c68` (`clearlist_backup_prune`, migration `20261218150300`); apps `956091b1` (API_CONTRACT §8.1). After each backup run the apps send the item ids of every personal list that uploaded, and the lists the device no longer holds. The server deletes the backed-up items and lists that are not shared and not someone else's. A failed call is retried at the next run, and a server without the RPC (`PGRST202`) is skipped. Deleting a personal list or item in the app therefore reaches its backup at the next run, not only at account deletion.

**Deletion (erasure)**
- Account deletion: the existing `delete-account` flow cascades every inbox table and removes the account's prefix in `inbox-private` (PLAN §2; ROLLOUT "Smart Inbox core"). Since `b6974096` (DB-04) it removes the account's prefix in every storage bucket.
- One import: the user dismisses it (`inbox_dismiss_import`, CONTRACT §11.8). Its originals and body then go when retention ends (CONTRACT §16.4).
- Storage removal is asynchronous through the purge queue. A failure only delays it (CONTRACT §16.4).

**Correction (rectification).** The user corrects a field in the review sheet (`inbox_decide` with `correct`, PLAN §1). Each correction is kept as evidence for learned rules.

---

## 5. Security controls (summary of SECURITY_REVIEW_S1)

- **Result.** 0 critical, 1 high (S1-H1, fixed), 5 medium, 15 low and 5 informational findings (SECURITY_REVIEW_S1, Summary).
- **Access.** Row-level security on every inbox table, with a restrictive active-account policy. Service-only tables have no client privilege (CONTRACT §16; ROLLOUT "Smart Inbox core"). The owner comes only from the credential; an envelope that names an owner is refused (CONTRACT §3).
- **Storage.** Private bucket. The restrictive policy `inbox-private: no client access`. Object paths come from UUIDs. The signed URL lives 60 seconds on the device route (PROGRESS, S1-07 row) and 600 seconds in an export.
- **Capture keys.** 256-bit secrets, stored hashed and compared by hash. Unknown, revoked, expired and deleting-account keys all get the same 401 (SECURITY_REVIEW_S1, "Checked and sound"). A key unused for 90 days is refused. Its daily allowance is 20 tasks (ROLLOUT "Smart Inbox review follow-ups").
- **Worker.** Two secrets, checked in constant time: `INBOX_WORKER_SECRET` (the kick secret of `inbox-ingest` and `inbox-api`, which may start `instant` passes only once `INBOX_CRON_SECRET` is set) and `INBOX_CRON_SECRET` (pg_cron's lanes); the worker refuses the batch lanes if the two are equal (S1-M2 (3), P1-L12; `inbox-worker/handler.ts`). Passes are bounded and single-flight (CONTRACT §13).
- **SSRF.** Every private and reserved range is refused, including the mapped and NAT64 forms. DNS is pinned to the checked address. Redirects are limited to 3 for the worker, and only https on 443 is allowed (SECURITY_REVIEW_S1, "Checked and sound").
- **Ingest.** The sniffed type is what is stored. SVG and HTML are refused. The SHA-256 is checked, and the size is limited in transit and after decoding (SECURITY_REVIEW_S1, "Checked and sound").
- **Prompt injection and untrusted output.** Model output and fetched pages produce action payloads. The device applies them only under server-allocated ids. The SQL payload check mirrors `contract.ts` (SECURITY_REVIEW_S1, risk 3; CONTRACT §11.7).
- **Spend.** Every model call needs a reserved task and the database's go-ahead. Global daily and monthly caps are 0 until the owner sets them (CONTRACT §16.1; SECURITY_REVIEW_S1, "Checked and sound"; S1-I5).
- **Logs.** Codes, counts and ids only. A sentinel test scans a full capture-to-undo run (PROGRESS, S1-13 row).
- **Device.** Outbox files are protected and mode 0600. The Keychain item is not synchronised. Originals open in-app, pinned to the host (SECURITY_REVIEW_S1, "Checked and sound"; S1-L8).
- **Open security items:**
  - pg_net holds the bearer secret while a request is queued; `net` must stay out of exposed schemas (S1-I1);
  - the storage policy on a hosted project is to be confirmed on staging (S1-I4);
  - the final security review, S2-18, is done (`SECURITY_REVIEW_P1.md`); its open items are the owner decisions P1-M3, P1-L14 and P1-L8 (`OWNER_CHECKLIST.md`, section E2).
- **Not verified here.** Only PGlite has run the migrations. Real concurrency, real Storage policies, pg_cron and pg_net are untested (SECURITY_REVIEW_S1, "Not verifiable here"; PROGRESS, "Risks").

---

## 6. What the App Store privacy labels likely need to declare

These are candidates drawn from the data in section 1 and from the app's own privacy manifest (`ios/Clearlist/PrivacyInfo.xcprivacy`), not answers. **Owner question (Apple):** the final category and "linked to you" answers are Apple's to define in App Store Connect; confirm each against Apple's current guidance when the labels are filled in.

- **User content** (photos, files, texts, links): collected, linked to the user. The manifest already declares `OtherUserContent` and `PhotosorVideos`, both linked. Tracking: none (`NSPrivacyTracking` is false, with no tracking domains, in the app, Share and Safari manifests; the code has no App Tracking Transparency use).
- **Financial information** (receipts, invoices, budget amounts): the receipt and invoice domains (CONTRACT §17.1). The manifest already declares `OtherFinancialInfo` and `PurchaseHistory`, linked; the inbox adds no new category.
- **Location**: the inbox collects none. The envelope carries the device's time zone and locale only (section 3), and no coordinates are read. Places printed in a shared document are user content. The app's manifest already declares precise and coarse location for the weather and places features.
- **Identifiers**: the capture envelope's `device_id` is a random UUID the app makes for itself, and the capture key is a credential for the account. The manifest already declares `DeviceID` and `UserID`, linked, which cover both; the inbox adds no new category.
- **Diagnostics**: server logs are redacted (CONTRACT §13). Searched the iOS project and the Android build for a crash or analytics SDK (Firebase Analytics or Crashlytics, Sentry, Mixpanel, Amplitude, PostHog, MetricKit): there is none. Android's only Firebase dependency is `firebase-messaging` (push), and the manifest declares no diagnostics data.
- **Push notifications**: the token is stored in `clearlist_push_devices` (`token`, `user_id`, `environment`, `platform`; `20261018120000`, `20261027120000`), removed when the person turns alerts off or signs out (`forgetDevice`, and the P1-L7 re-keying in S2-22), and covered by account deletion. Alerts are content-free (CONTRACT §16.6). Android's token is an FCM token, so Google's FCM service also handles it.
- **Privacy manifests** (B7): the inbox code uses `UserDefaults` (the App Group store) and reads only a file's size (`fileSizeKey`). The app, Share and Safari manifests each declare `NSPrivacyAccessedAPICategoryUserDefaults` (`CA92.1` and `1C8F.1`). The inbox code reads no file dates, disk space or boot time, so it needs no other required-reason entry. **Owner question (Apple):** App Store Connect's upload checks are the authority on whether the manifests are complete; the first TestFlight upload will report any gap.
- **Safari extension**: reads only the URL, title and selection (PROGRESS, S2-08 row). This should match the labels.

---

## 7. UK GDPR points for the owner to confirm

- **Roles.** **Owner question (legal):** confirm that ClearList is the controller for the user's content, and that Supabase, Anthropic and Apple are processors or sub-processors for their parts. The repository can't decide roles.
- **Processor agreements.** Put a written processor agreement in place with each provider. **Owner question (Anthropic):** what do Anthropic's current terms say about retention, abuse logging and any training use for the API and for Message Batches? They are not in the repository.
- **Lawful basis (Article 6).** Consent is the gate for AI processing. **Owner question (legal):** what is the basis for the other processing (storing captures, logs, security, the ledger)? It is the owner's choice.
- **Special category data (Article 9).** Bookings, receipts, recipes and invoices can contain health, religious or other sensitive information. The brief requires approval before sensitive information is handled (BRIEF §4). **Owner question (legal):** is an Article 9 condition needed, and does the sensitive-content gate (a sensitive item always goes to review, never filed automatically; `policy.ts`) suffice?
- **Consent standard.** Consent must be specific, informed, freely given and as easy to withdraw as to give (UK GDPR Article 7). The consent sheet today reads: "To file a booking, receipt, recipe or link you send, ClearList reads it with an AI service. It keeps the original for 30 days, and nothing is filed until you confirm it, unless you turn on automatic filing. You can withdraw this at any time." (`ViewsInboxSettingsSection.swift`, `consentMessage`). Withdrawal is in the same section ("Withdraw Consent", with one confirmation), so it is as easy as giving it. Against the standard the text does not yet: name the provider (it says "an AI service"), say that a shared link's address is requested by our server, say that a batch already sent can't be recalled (open question 4), or say that extracted fields outlive the original (P1-M3). **Owner question:** approve the wording, or the changes above, before AI processing is turned on for anyone.
- **DPIA.** A DPIA is advisable. The processing is new, uses AI on personal content, and may involve a transfer to a US provider (**Owner question (legal):** which transfer mechanism covers the US provider, and is the DPIA done?).
- **Records of processing (Article 30).** Add entries for the inbox processing, its recipients and its retention periods.
- **Transparency (Articles 13 and 14).** Update the Privacy Policy (B7).
- **Rights.** Access and portability are the export (section 4). Erasure is account deletion and retention (section 4). Rectification is the review sheet (section 4). Objection and restriction have no dedicated control. The nearest are withdrawing consent (stops any new model call), the smart-filing switch, "Delete Smart Inbox Data" and the per-rule disable in Learned Rules. **Owner question (legal):** are those enough to answer an objection or restriction request?
- **Breach notification.** **Owner question:** who decides and who reports to the ICO within 72 hours? No procedure exists in the repository; `RUNBOOKS.md` covers only the technical response.
- **Minimisation.** The documents minimise data: sidecar text instead of images, at most 10 pages, no whole-history context (PLAN §5), deterministic parsing first (CONTRACT §13).
- **Children.** The Privacy Policy page says ClearList is for people aged 18 and over and not directed at children (`web/src/pages/Legal.tsx`), and Play's target audience is 18+. The apps have no age gate. **Owner question:** is the statement alone enough, and what age rating will the App Store listing use?

---

## 8. Open questions

1. **Anthropic terms.** What do the API and Message Batches terms say about retention, abuse logging and training? Is a data processing agreement in place?
2. **Model request contents.** Answered (S2-18): none of them. See section 3, "What is sent" and "Identifiers".
3. **trip-ai UUID leak.** Closed: `trip-ai` v2 is deployed (17 December 2026) and blanks every id whole.
4. **Withdrawal.** Answered (S2-18): `inbox_revoke_consent()`. A batch already sent can't be recalled, but its result is held, not filed (section 4). Is that acceptable, and should the consent text say so?
5. **Operator access.** May an operator read an import's content for support or an incident? By what rule, and who is logged?
6. **Operator-run deletion.** There is no operator procedure for a deletion request from a user without app access (RUNBOOKS 10). Is one needed?
7. **Backups.** How long do Supabase backups keep deleted data? Does restoring a backup bring back purged originals, and would that breach the retention promise? (RUNBOOKS 12.)
8. **Extracted fields after body purge. Closed for the body step** by `b6974096` (migration `20261218150100`, DB-05; section 2): the purge now blanks the verbatim quotes, `validation`, `question` and the non-code free text of `match`. Still open, as P1-M3: whether the applied-action payloads and entity snapshots, which undo and reconciliation read, get a second, shorter clock. Owner decision (`docs/gdpr/BASELINE_DB.md` §9, §10).
9. **Content hash.** The hash of personal content is kept after the body is blanked (CONTRACT §16.4). Is it personal data for the owner's purposes? Is it needed, and for how long?
10. **Retention wording.** Confirm that a retention of 0 means the original goes at the next hourly pass after the import ends, and say so in the consent text (D7; CONTRACT §16.4).
11. **Held imports.** Is 45 days (D8) right for held content the user has not chosen to organise (CONTRACT §11.8)?
12. **Shared links. Answered in part** by `08fcd6fe` (the first request of a link fetch drops tracking, token and e-mail parameters), and by `b0d6a977` and `edf54d1b` (the apps drop them, and the fragment, when a link is queued; DEV-07, 3P-01). Still open: is the disclosure to the target site acceptable, given that it still sees the server's address, and does the consent text say so? Owner decision (`docs/gdpr/OWNER_CHECKLIST.md`).
13. **Hosting.** `config.toml` records `eu-west-1` (Ireland). Confirm it in the dashboard. Anthropic's processing is outside the UK and EEA: which transfer mechanism covers it?
14. **Log retention.** **Owner question (Supabase):** how long do Edge function logs and Supabase logs keep request metadata on this plan? The code logs codes, counts and ids only (CONTRACT §13).
15. **Shared secret.** Closed in code: the cron lanes have their own secret (`INBOX_CRON_SECRET`). The owner only has to set it (`OWNER_CHECKLIST.md` item 18); until then the one secret starts every mode.
16. **Capture key lifetime.** The S1-L15 finding said a key lived a year whatever its use; the fix is server side (PROGRESS, S1-15a). Answered by the code: a key expires 365 days after it is made (`inbox_capture_keys.expires_at`), and stops working after 90 days unused (`key_idle_days`, 90 by default, counted from its last use; `inbox_resolve_capture_key`, `20261218120000`). Is 90 days right?
17. **Beta testers.** What do testers see about processing before they are granted access (`clearlist_inbox_beta_users`, ROLLOUT)? Is it the same consent text?
