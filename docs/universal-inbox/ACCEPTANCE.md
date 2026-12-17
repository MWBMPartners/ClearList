# Smart Inbox Part 1: acceptance criteria

Every criterion in `BRIEF.md` has one row, in the brief's order (§ is the brief section).

- **Stage:** the batch in `PLAN.md` §9 that delivers the row. G1 is the slice gate (S1-13) and G2 the Part 1 gate (S2-19).
- **Status:** `done` (the evidence it names has been run and passes), `partial` (part of it is proven; the rest is named), `blocked: Bn` (see `BLOCKERS.md`), `todo (batch)` or `n/a` with a reason. A row is `done` only with the evidence it names, recorded in `PROGRESS.md`. Simulator-free or device-free evidence never marks a row `done` when the criterion needs a run or a device. Last reviewed at the slice gate (S1-13).
- **Short names:**
  - **BE:** the backend `node --test` suite;
  - **IOS-B:** iOS compiles, with the tests written;
  - **IOS-T:** iOS tests run on a simulator (needs B1);
  - **DEV:** a physical-device check (B2).

| ID | Criterion | Stage | Evidence needed | Status |
| --- | --- | --- | --- | --- |
| §1.1 | The complete non-email Smart Inbox, inside the existing app | G2 | Every row below passes or is blocked | todo (G2): needs every row below done or blocked |
| §1.2 | Email is excluded and does not block completion | G2 | No email code or setting; gates pass without email | partial: no email code or setting in Stage 1; `email` exists only as a reserved channel the trusted entry validates and the core refuses (`inbox-channel-contract`, `inbox-ingest`); repo search re-run at G2 |
| §1.3 | Reuses existing services, with integration points verified against the repo | All | `AUDIT.md`; reuse named in `PLAN.md` §0 and §7 | partial: `AUDIT.md`, `PLAN.md` §0 and §7; verified again at G2 |
| §1.4 | Current functionality and visual design preserved | G1, G2 | Full BE, Android check, iOS builds, then IOS-T | blocked: B1 (IOS-T). At S1-13: BE, DENO, Android check, port map, iOS build-for-testing, Release and the website are green (`PROGRESS.md`, Slice gate) |
| §1.5 | Capture now, organise automatically, review only exceptions | G1 | e2e test: share, then `ready` or `needs_review` with no app step | partial: server half proven, share to `needs_review` with no app step (`inbox-e2e`; ingest kick to worker in `inbox-worker`); the real share step needs B2 |
| §1.6 | Submitting needs no app opening, and nothing waits on AI | S1-10, S1-08 | Extension completes after persisting; worker runs without the app; DEV | blocked: B2 (DEV). Server half done: the worker runs from the kick with no app open (`inbox-worker`, `inbox-e2e`); code built and compiling, unit tests written (S1-10) |
| §1.7 | Example journey: flight PDF, hotel screenshot and restaurant page make one private trip | S1-09, S1-11, G1 | e2e fixture test plus `InboxApplierTests` | partial: matching and a `which_trip` question proven (`inbox-match`, `inbox-e2e`); the flight PDF and hotel screenshot need Vision OCR (S2-07) and the device applier run (B1, B2) |
| §1.8 | Related imports are connected, and a conflicting time is flagged | S1-09, S2-05 | `inbox-match`, `inbox-checks` tests | partial: matching and conflicts proven (`inbox-match`, `inbox-e2e`); overlap and gap checks are S2-05 |
| §1.9 | An amended booking updates without duplicating | S2-03, S2-04 | `inbox-reconcile` plus `InboxReconcileApplyTests` | todo (S2-03): until then an amendment-like booking is held for review and never auto-filed (`inbox-pipeline`, `inbox-e2e`) |
| §1.10 | A receipt is filed to a personal budget where one exists | S1-09, S1-11 | Receipt filed; no budget module, so it sits behind flag `domain:budget` with the dependency reported | partial: `receipt.create` proposed, confirmed, applied and undone (`inbox-e2e`); no budget module, so the budget half is a typed draft behind `domain:budget` that is not stored yet (S2-10) |
| §1.11 | A recipe is saved with suggested shopping items | S1-09, S1-11 | `recipe.create` applied; suggestions marked on or not on a list | partial: `recipe.create` with suggestions marked `not_on_list` proposed and applied through the RPCs (`inbox-e2e`, `inbox-adapters`); iOS applier tests await B1 |
| §1.12 | No silent monitoring of mail, messages, screens or browsing | S1-10, S2-06, S2-08 | Code review: only explicit share, intent or tap paths | partial: built and compiling (S1-10); code review at S1-14; device checks B2 |
| §1.13 | Processing runs server-side after capture | S1-07, S1-08 | `inbox-pipeline` test | done: `inbox-pipeline`, `inbox-worker` (ingest kick to worker), `inbox-e2e` |
| §1.14 | No automatic external bookings, payments, payment requests, messages, invites or collaborative changes | S1-09, S2-18 | Policy test rows; red-team test | partial: policy rows and the amendment guard proven (`inbox-policy`, `inbox-e2e`); the red-team test is S2-18 |
| §1.15 | Two taps (Share, then ClearList) | S1-10 | DEV share-sheet check | blocked: B2; code built and compiling, unit tests written (S1-10) |
| §1.16 | Optional one-gesture capture where supported | S2-06 | Intents build; DEV | blocked: B2 (build is S2-06) |
| §1.17 | No per-import category, destination or mode prompt | S1-10 | Extension source and UI test: no picker on the inbox path | partial: built, compiles (S1-10); UI test awaits B1 |
| §1.18 | Control returns right after a durable local enqueue | S1-10 | `completeRequest` after the outbox write; IOS-T | blocked: B1 |
| §1.19 | "Saved on Device", "Received" and "Organised" are distinct; nothing claims an upload before confirmation | S1-04, S1-12 | Status-model tests; UI test | partial: status model (S1-04) and sheet built (S1-12); server statuses seen in `inbox-e2e`; Swift tests await B1 |
| §1.20 | No new tab; a discreet toolbar icon | S1-12 | `ViewsHomeView` diff; UI test `inbox-button` | partial: iOS UI built (S1-12); tests await B1 |
| §1.21 | The count shows unresolved items only | S1-06, S1-12 | RPC count test; sheet model test | partial: RPC count test (`inbox-device-rpcs`) and `inbox-e2e` counts; sheet model test awaits B1 |
| §1.22 | Review sheet: source, destination, status, fields, original | S1-12 | `InboxSheetModelTests`; screenshot | partial: iOS UI built (S1-12); `InboxSheetModelTests` await B1; screenshot needs B1 |
| §1.23 | Confirm, correct, dismiss and undo | S1-06, S1-11, S1-12 | RPC tests plus applier tests | partial: decide, claim, ack and undo proven end to end through the RPCs (`inbox-e2e`, `inbox-device-rpcs`); applier tests await B1 |
| §1.24 | Deep links into the existing feature | S1-12 | Route test | partial: iOS UI built (S1-12); route test awaits B1 |
| §1.25 | Existing typography, colours, components, accessibility and localisation | S1-12 | `ios/CLAUDE.md` rules; identifiers; Dynamic Type UI test | blocked: B1 (UI run) |
| §1.26 | Setting: one-time AI and privacy consent | S1-01, S1-12 | Consent RPC test; worker refuses without consent | partial: RPC and worker refusal proven (`inbox-pipeline`, `inbox-e2e`); the consent wording awaits owner review (B7) |
| §1.27 | Setting: enable smart filing | S1-12 | Toggle gates the inbox share path | partial: iOS UI built (S1-12); tests await B1 |
| §1.28 | Setting: default instant or overnight | S1-12, S1-02 | Lane honoured in the ledger test | partial: lane honoured in the ledger and batch tests (`inbox-ledger`, `inbox-batch`); settings UI tests await B1 |
| §1.29 | Setting: optional daily digest | S2-13 | `inbox-notify` test | todo (S2-13) |
| §1.30 | Setting: urgent exception alerts | S2-13 | `inbox-notify` test | todo (S2-13) |
| §1.31 | Setting: learned rules (inspect, edit, reset) | S2-02 | `InboxRulesTests`; RPC tests | todo (S2-02) |
| §1.32 | Setting: capture shortcuts | S2-14 | Settings entry builds | todo (S2-14) |
| §1.33 | Setting: data retention and deletion | S2-14 | Retention purge test; export test | todo (S2-14) |
| §1.34 | Default: private drafts and review; auto-filing is opt-in and low-risk only | S1-09 | Policy matrix test; `auto_file` flag off | done: policy matrix, `auto_file` off by default and amendment guard (`inbox-policy`, `inbox-pipeline`, `inbox-e2e`); the thresholds themselves are D6 (B4, B8) |
| §1.35 | No interruptions for routine success; non-urgent questions grouped | S1-12, S2-13 | Suppression test; grouped sheet | partial: iOS UI built (S1-12); suppression and digest are S2-13 |
| §2.1 | Share extension takes text, URLs, images, screenshots, PDFs and multiple attachments | S1-10 | Activation rule; `ShareCapture` tests; DEV | blocked: B2 (DEV); code built and compiling, unit tests written (S1-10) |
| §2.2 | App Group and a durable local outbox | S1-04 | `InboxOutboxTests` | partial: written, not run (B1): `InboxOutboxTests` |
| §2.3 | Background URLSession, session handling, bounded resources, cancel, retry | S1-10 | `InboxUploaderTests`; DEV | blocked: B2 (DEV); code built and compiling, unit tests written (S1-10) |
| §2.4 | The request completes only after persisting; the main app is not launched | S1-10 | Source review; IOS-T | blocked: B1 (IOS-T); source review at S1-14 |
| §2.5 | Offline, locked-device and expired-session cases | S1-10 | Unit tests for 401 and offline; DEV for the lock | blocked: B2; code built and compiling, unit tests written (S1-10) |
| §2.6 | App Intents: Save to ClearList, shared-content import, camera capture | S2-06, S2-07 | Intent tests | todo (S2-06, S2-07) |
| §2.7 | User-configured Action Button, Back Tap, Siri and Lock Screen | S2-06, S2-14 | Help text; DEV | blocked: B2 (build is S2-06, S2-14) |
| §2.8 | On-screen content only when the host provides it, with a fallback | S2-06 | Intent with a fallback path; DEV | blocked: B2 (build is S2-06) |
| §2.9 | Shortcuts validated on devices; no claim of universal one-gesture | S2-06, S2-17 | DEV log; copy review | blocked: B2 (build is S2-06, S2-17) |
| §2.10 | Safari extension: Save with least privilege | S2-08 | Target builds; `activeTab` only; DEV | blocked: B5, B2 (build is S2-08) |
| §2.11 | In-app file, photo and scanner entry on the same pipeline | S2-07 | `InboxOCRTests`; same outbox | todo (S2-07) |
| §2.12 | Webpages: user content or a safe public fetch; no paywall or login bypass; URL kept with a screenshot fallback | S1-09 | safe-fetch tests; link adapter test | partial: safe fetch, link adapter and the bare-link fallback proven (`inbox-adapters`, `link-address`, `inbox-e2e`); the screenshot fallback is S2-07 |
| §2.13 | Provisioning inspected: signing, App Groups, APNs, Supabase, secrets | S2-16 | Checklist in `RUNBOOKS.md` | todo (S2-16) |
| §2.14 | Infrastructure as code and staging deploy scripts | S2-16 | Scripts pass `bash -n` and a dry run (staging = PGlite + deno) | todo (S2-16) |
| §2.15 | Owner asked only for unavoidable items; no plaintext secrets | All | `BLOCKERS.md`; secret scan of the diff | partial: `BLOCKERS.md` lists every owner action and no secret was requested; secret scan of the diff at G2 |
| §3.1 | Versioned, provider-neutral contract | S1-03 | `CONTRACT.md`; contract tests | done: `CONTRACT.md`, `inbox-contract` (S1-03) |
| §3.2 | Owner taken from auth; a client owner id is never trusted | S1-03, S1-07 | Owner field gets 400; RLS tests | partial: an owner field is refused on the HTTP route and the trusted entry (`inbox-ingest`, `inbox-channel-contract`), RLS matrix (`inbox-rls`); S1-14 review pending |
| §3.3 | Returns a durable import id and status | S1-07 | Ingest test | done: `inbox-ingest`, `inbox-channel-contract`, `inbox-e2e` |
| §3.4 | Internal trusted-service entry; no privileged endpoint exposed | S1-02, S1-07 | Service-only EXECUTE test; no route | done: service-only EXECUTE and no route for `submitTrusted` (`inbox-queue`, `inbox-ingest`); the public route refuses `test_synthetic` and `email` (`inbox-channel-contract`) |
| §3.5 | Classification, quota, dedupe, storage, notify, policy and filing all sit downstream of the contract | S1-08 | Pipeline test | done: `inbox-pipeline`, `inbox-e2e` |
| §3.6 | Contract tests with a synthetic second adapter | S1-13 | `inbox-channel-contract.test.mjs` | done: `inbox-channel-contract` (HTTP route with a capture key, and a synthetic adapter on the trusted entry) |
| §3.7 | Version, auth boundary, limits, errors and idempotency documented | S1-03 | `CONTRACT.md`, `API_CONTRACT.md` | done: `CONTRACT.md`, `API_CONTRACT.md` (S1-03) |
| §3.8 | Part 2 can reuse the exact contract | S1-03 | `email` reserved in the trusted entry; test | done: `email` reserved in the trusted entry (`inbox-ingest`); a synthetic adapter proves the path (`inbox-channel-contract`) |
| §3.9 | No Cloudflare, MX, inbound email, aliases, sender verification, email settings, email UI or live email tests | G2 | Repo search shows none | partial: no Cloudflare, MX, alias or email UI in the inbox code at S1-13 (repo search); re-run at G2 |
| §3.10 | No email credentials asked for; no placeholder email screens | G2 | `BLOCKERS.md`; UI review | todo (G2) |
| §3.11 | Mail apps can still share PDFs through the share sheet | S1-10 | Activation rule takes PDF; DEV | blocked: B2; code built and compiling, unit tests written (S1-10) |
| §3.12 | Core release criteria are independent of email | G2 | This table | todo (G2) |
| §3.13 | Pipeline stages run in the brief's order | S1-08 | Pipeline test asserts the order | done: stage order asserted (`inbox-pipeline`), and seen end to end (`inbox-e2e`) |
| §3.14 | Durable queue; workers run without the foreground app | S1-02, S1-08 | Queue tests; cron and pg_net schedule | partial: durable queue and a worker with no app open proven (`inbox-queue`, `inbox-worker`, `inbox-e2e`); the real pg_cron and pg_net schedule is not run (B6) |
| §3.15 | Local upload state reconciled with backend status | S1-11 | `InboxStoreTests` | partial: iOS applier built (S1-11); `InboxStoreTests` await B1 |
| §3.16 | Existing sync boundaries used; no competing source of truth | S1-11 | Device applies; server keeps only drafts | partial: iOS applier built (S1-11); the server keeps only drafts (`inbox-e2e`); device run awaits B1 |
| §3.17 | Entities: imports, attachments, extraction versions, actions, rules, audit, ledger, jobs | S1-01, S1-02, S2-01 | Schema test | partial: every Stage 1 entity exists and is tested (`inbox-rls`, `inbox-queue`, `inbox-ledger`); rules are S2-01 |
| §3.18 | Metadata, owner, hash, timestamps, status, versions, evidence and destination ids stored | S1-01 | Schema test | done: `inbox-rls`, `inbox-storage` and `inbox-queue` schema checks (S1-01) |
| §3.19 | Idempotency, atomic reservation, transactional writes, backoff, leases, dead letters | S1-02 | `inbox-queue`, `inbox-ledger` | partial: idempotency, reservation, backoff, leases and dead letters tested on PGlite (`inbox-queue`, `inbox-ledger`, `inbox-pipeline`); real concurrent connections are not tested (B3) |
| §3.20 | Statuses cover local pending, received, queued, processing, needs review, filed, failed, quota held | S1-01, S1-04 | Check constraint plus status model | partial: check constraint and statuses seen end to end (`inbox-queue`, `inbox-e2e`); Swift status model tests await B1 |
| §3.21 | Replays never duplicate writes or charge twice | S1-02, S1-07 | Replay tests | done: `inbox-queue`, `inbox-pipeline` (crash and rerun), `inbox-e2e` (replay and duplicate charge once) |
| §3.22 | Vision OCR and deterministic text and PDF parsing come first | S1-05, S2-07 | Router test; sidecar use | partial: router and deterministic parsing first (`inbox-extract`, `inbox-e2e`); Vision OCR is S2-07 |
| §3.23 | Only the needed content goes to an approved model; cheap model if validated; selective escalation | S1-05, S2-15 | Router test; benchmark | blocked: B4 (validation) |
| §3.24 | Overnight tasks batched; no exact completion time promised | S1-08 | `inbox-batch` test; copy | partial: overnight batching tested on the simulated client (`inbox-batch`); the real Batches API is unrun (B4) and copy awaits B7 |
| §3.25 | Bounded typed schemas; fields, totals, currency, date, time zone and evidence validated | S1-05, S1-09 | Extract and adapter tests | done: `inbox-extract`, `inbox-adapters`, `inbox-e2e` |
| §3.26 | Model output is untrusted; no tool calls or database writes | S1-05 | Injection test; no tools in the request | done: `inbox-injection`, `inbox-extract` (no tools in the request) |
| §3.27 | Matching reads only authorised, relevant records and scores ids, dates, place, merchant, total, rules | S1-09 | `inbox-match` test | done: `inbox-match`, `inbox-e2e` (`which_trip`, amendment) |
| §3.28 | Exact ids preferred; model confidence not relied on; reasons kept; abstain on conflict | S1-09 | Policy and match tests | done: `inbox-match`, `inbox-policy`, `inbox-e2e` |
| §3.29 | Thresholds calibrated on test data | S2-15 | `BENCHMARK.md` | blocked: B4 |
| §3.30 | A user's history is never sent to the model | S1-05 | Prompt builder test | done: prompt builder test, no history (`inbox-extract`) |
| §3.31 | Flights, hotels, trains and events go to the itinerary | S1-09, S2-10 | Adapter tests | partial: flights, hotels and trains proposed as `trip.add_plans` (`inbox-adapters`, `inbox-e2e`); events and device run pending (S2-10, B1) |
| §3.32 | Restaurants and attractions go to private saved places | S2-10 | Typed draft behind flag `domain:places` (no module) | todo (S2-10) |
| §3.33 | Grocery receipts go to purchases and budget | S1-09 | Receipt adapter test; budget flagged | partial: receipt adapter done (`inbox-adapters`, `inbox-e2e`); budget stays a typed draft behind `domain:budget` and is not stored yet (S2-10) |
| §3.34 | Restaurant receipts go to a personal expense and a draft split | S2-10, S2-11 | Adapter and applier tests | todo (S2-10, S2-11) |
| §3.35 | Shopping lists become proposed deduped items | S2-10, S2-11 | Dedupe test | todo (S2-10, S2-11) |
| §3.36 | Recipes become a recipe plus suggested items | S1-09 | Adapter test | done: `inbox-adapters`, `inbox-e2e` |
| §3.37 | Invoices become a private bill or reminder suggestion | S2-10 | Typed draft behind flag `domain:invoices` | todo (S2-10) |
| §3.38 | Unknown content goes to review | S1-05 | Classifier test | done: classifier and unreadable-note tests (`inbox-extract`, `inbox-pipeline`) |
| §3.39 | A domain with no module keeps a typed draft behind a flag; no invented modules | S2-09 | Flags plus dependency notes in `PROGRESS.md` | todo (S2-09) |
| §4.1 | Auto-file only opted-in, private, low-risk, reversible, high-evidence actions | S1-09 | Policy matrix test | done: policy matrix, auto column and amendment guard (`inbox-policy`, `inbox-pipeline`, `inbox-e2e`); thresholds D6 (B4, B8) |
| §4.2 | One trip matches: file it; none: private draft; several: one question | S1-09, S1-11 | Policy and applier tests | partial: one, none and several proven (`inbox-policy`, `inbox-match`, `inbox-e2e`); applier tests await B1 |
| §4.3 | User-edited fields never overwritten silently | S1-11, S2-04 | Fingerprint guard tests | partial: iOS applier built (S1-11); fingerprint guard tests await B1 |
| §4.4 | Sensitive, low-confidence, conflicting, shared, payment, external or ambiguous financial changes need approval | S1-09 | Policy rows | done: policy rows (`inbox-policy`), amendment and ambiguity in `inbox-e2e` |
| §4.5 | Original user records never deleted automatically | S1-11, S2-04 | Undo tests | partial: undo records a compensation and keeps the records (`inbox-device-rpcs`, `inbox-e2e`); the iOS undo tests await B1 |
| §4.6 | Duplicates found before any paid extraction | S1-02 | Dedupe test: no model call, no charge | done: a second copy is a duplicate with no model call and no charge (`inbox-pipeline`, `inbox-e2e`) |
| §4.7 | Amendments, cancellations and refunds matched by stable references and evidence | S2-03 | Reconcile fixtures | todo (S2-03) |
| §4.8 | Version history kept; only safe validated changes; update told apart from new; uncertainty flagged | S2-03, S2-04 | Reconcile tests | todo (S2-03, S2-04) |
| §4.9 | Undo uses compensating transactions without clobbering later edits | S1-11, S2-04 | Applier tests | partial: server compensation tested (`inbox-device-rpcs`); iOS applier tests await B1 |
| §4.10 | Never charged twice for one successful task | S1-02 | Ledger replay test | done: `inbox-ledger`, `inbox-pipeline`, `inbox-e2e` (settled once, replay changes nothing) |
| §4.11 | Corrections and decisions stored as tenant-scoped evidence | S2-01, S2-02 | Rules tests; RLS | todo (S2-01, S2-02) |
| §4.12 | Rules suggested or activated after repeated choices, only within opt-in | S2-01 | Rules test (at least 3 confirmations) | todo (S2-01) |
| §4.13 | Rule precedence, minimum evidence, conflicts, expiry, reset and explanations | S2-01, S2-02 | Rules tests | todo (S2-01, S2-02) |
| §4.14 | No global training on personal content; unconfirmed inferences are not preferences | S2-01 | Design note; only confirmed evidence counts | todo (S2-01) |
| §4.15 | Checks: overlap, arrival or check-in gaps, duplicate receipts, totals, missing segments | S2-05 | Check vectors on both sides | todo (S2-05) |
| §4.16 | Next actions suggested without external commitments | S2-05 | Check output is text only | todo (S2-05) |
| §4.17 | Recipe suggestions separate list items from pantry stock | S1-09 | Adapter test | done: `inbox-adapters` (marked `not_on_list`, never pantry), `inbox-e2e` |
| §4.18 | Low-value alerts suppressed; exceptions grouped; optional digest; deep links | S2-05, S2-13 | Notify tests | todo (S2-05, S2-13) |
| §4.19 | Existing entitlements audited; commercial rules unchanged without approval | S1-02 | Scan and trip-ai charges unchanged (test); D1 | done: `AUDIT.md`; scan and trip-ai meters unchanged (`inbox-ledger`); D1 stays an owner decision (B8) |
| §4.20 | Plan tiers: Free 4; Pro 40 (10 instant, 30 overnight) | S1-02 | Ledger tests; grants test | done: `inbox-ledger`, `inbox-caps`, `inbox-e2e` (Free: 4, the 5th held) |
| §4.21 | Every channel shares one ledger | S1-02, S1-13 | Synthetic channel charges the same ledger | done: `inbox-channel-contract` (HTTP and the synthetic adapter share one Free meter) |
| §4.22 | Atomic reservation before AI; release or settle on the outcome | S1-02, S1-08 | Ledger and pipeline tests | done: `inbox-ledger`, `inbox-pipeline`, `inbox-e2e` |
| §4.23 | Server limits for tokens, pages, attachments, retries, rate and spend | S1-02, S1-05, S1-07 | Caps tests | partial: ceilings, caps, retries, size, attachment and rate limits tested (`inbox-caps`, `inbox-ingest`, `inbox-pipeline`); the ingest rate limit 429 (`inbox-ingest`) |
| §4.24 | Excess imports held within retention, with their status shown | S1-02, S1-12 | `quota_held` test; "On Hold" row | partial: `quota_held` kept 45 days and shown to the device (`inbox-caps`, `inbox-e2e`); the "On Hold" row awaits B1 |
| §4.25 | Deterministic work makes no AI call; accounting semantics preserved | S1-05, S1-02 | Router and ledger tests | done: `inbox-extract`, `inbox-ledger`, `inbox-e2e` (JSON-LD booking: no model, no charge) |
| §4.26 | Benchmark per type and model: tokens, retries, escalation, batch, storage and egress, cost per success; typical 20-task and worst 40-task months | S2-15 | `BENCHMARK.md` from real calls | blocked: B4 |
| §4.27 | Configurable hard money limits and a global circuit breaker; values proposed to the owner | S1-02, S2-15 | Caps tests; proposal in `BENCHMARK.md` | partial: caps and breaker tested (`inbox-caps`); values proposed in `BENCHMARK.md` (simulated) await the owner (B8) |
| §4.28 | No unverified model name, price or escalation rate assumed | S1-05, S2-15 | Model ids from config; prices re-checked live | blocked: B4 (live price check, S2-15); ids come from config (S1-05) |
| §5.1 | Private storage and short-lived signed URLs | S1-01, S1-07 | Storage and signed-URL tests | partial: private bucket path and signed URL tests (`inbox-storage`, `inbox-ingest`) on the Storage stand-in; the real bucket policy is not run (B3, B6) |
| §5.2 | Tenant isolation through RLS; least-privilege service access | S1-01, S1-14 | RLS matrix; review | partial: RLS and the 9-actor matrix (`inbox-rls`, `inbox-device-rpcs`); S1-14 review pending |
| §5.3 | Server-side entitlement checks; secret management | S1-02, S2-16 | Ledger tests; secrets checklist | partial: ledger tests (`inbox-ledger`); secrets checklist is S2-16 |
| §5.4 | Secure webhook authentication | n/a | — | n/a: Part 1 has no inbound webhook (Batches results are polled) |
| §5.5 | MIME, file-signature and size validation; sandboxed parsing | S1-03, S1-07 | Sniff vectors; no server parser | done: sniff vectors, spoofed type refused on both routes (`inbox-contract`, `inbox-ingest`, `inbox-channel-contract`); no server parser |
| §5.6 | SSRF protection (redirects, private IPs, DNS rebinding) | S1-09 | Reuses the link-preview vectors | done: safe fetch reuses the link-preview vectors (`inbox-adapters`, `link-address`); the live DNS path is not run |
| §5.7 | Prompt-injection defence, schema allowlists, redacted logs, audit history | S1-05, S1-07 | Injection and log tests; events | partial: injection and log tests (`inbox-injection`, `inbox-e2e` no-content log test), events recorded; S1-14 review pending |
| §5.8 | Consent enforced before external AI processing | S1-08 | `consent_held` test | done: `inbox-pipeline`, `inbox-e2e` (`consent_held`, no model call, no charge) |
| §5.9 | Retention, deletion and export; data removed on account deletion | S2-12, S2-14, S1-01 | Retention, export and deletion tests | partial: deletion removes inbox rows and objects (`inbox-deletion`); retention and export are S2-12, S2-14 |
| §5.10 | Apple privacy and UK GDPR checked; owner review materials prepared | S2-17 | `PRIVACY_REVIEW.md` | blocked: B7 (approval) |
| §5.11 | Fixtures for each capture type, OCR and extraction (multi-page, handwritten, amended, cancelled) | S1-05, S2-03, S2-15 | Fixture set | partial: fixture set for text, URL and booking cases (S1-05); multi-page, handwritten, amended and cancelled are S2-03, S2-15 |
| §5.12 | Tests: correct fields, no hallucination, ambiguity, abstention, rule precedence, undo | S1-05, S1-09, S2-01 | Named tests | partial: fields, abstention, injection, ambiguity and undo are tested (`inbox-extract`, `inbox-injection`, `inbox-e2e`); rule precedence is S2-01 |
| §5.13 | Tests: duplicate delivery and concurrency, cross-account, malicious input, oversize files, quotas, billing idempotency | S1-02, S1-07, S2-18 | Named tests | partial: duplicates, cross-account, oversize, quotas and billing idempotency tested (`inbox-queue`, `inbox-ingest`, `inbox-e2e`); real concurrency (B3) and the red team (S2-18) are open |
| §5.14 | Tests: offline and expired auth, worker crash and retry, API or Supabase outages, notification suppression, sync conflicts | S1-08, S1-10, S1-11, S2-13 | Named tests; DEV for offline | blocked: B2 (DEV part); crash and retry and outage tests pass (`inbox-pipeline`); code built and compiling, unit tests written (S1-10) |
| §5.15 | Full regression suite plus new Swift unit and UI, backend integration and security tests | G1, G2 | BE, AND, IOS-B, IOS-T | blocked: B1 (IOS-T). BE, Android and iOS builds green at S1-13 |
| §5.16 | Billing simulated and documents synthetic by default | S1-05, S2-15 | Recorded mode is the default | done: the simulated client is the default; live needs `INBOX_MODEL_MODE=live` and a key (`inbox-pipeline`, `inbox-worker`) |
| §5.17 | Gate: all applicable tests pass, with evidence | G2 | `PROGRESS.md` log | blocked: B1 |
| §5.18 | Gate: no new high or critical security findings | S1-14, S2-18 | Review reports | todo (S1-14, S2-18) |
| §5.19 | Gate: no cross-tenant access, duplicated financial records or unauthorised actions | S2-18 | Red-team tests | todo (S2-18) |
| §5.20 | Gate: extraction and auto-filing precision and coverage reported per type; thresholds validated before auto-filing | S2-15 | `BENCHMARK.md` | blocked: B4 |
| §5.21 | Gate: cost ceilings and retry behaviour verified | S1-02, S1-08, S2-15 | Caps and retry tests | done: `inbox-caps`, `inbox-pipeline`, `inbox-batch` |
| §5.22 | Gate: physical iPhone checks before production, never taken from simulator evidence | O | Owner device log | blocked: B2 |
| §5.23 | Ops: flags per channel and domain; staged rollout; rollback; kill switch | S1-01, S2-16, S2-17 | Flag tests; runbooks | partial: flag tests (`inbox-ingest`, `inbox-queue`, `inbox-pipeline`); runbooks are S2-16, S2-17 |
| §5.24 | Ops: queue health and dead-letter alerts; access-controlled cost dashboard | S2-12 | Views are service-only (test) | todo (S2-12) |
| §5.25 | Ops: structured redacted logs and runbooks | S1-07, S2-17 | Log test; `RUNBOOKS.md` | partial: no-content log test (`inbox-ingest`, `inbox-e2e`); runbooks are S2-17 |
| §5.26 | No uncontrolled production changes; migrations, backup and restore, deploy and incident recovery documented | S2-16, S2-17 | Docs; `ROLLOUT.md` entries | todo (S2-16, S2-17) |
| §5.27 | Existing features keep working if ingestion is down | S1-10, G1 | Old share flows when off; nothing shared with the inbox tables | partial: built, compiles (S1-10); old share flows with the inbox off need B1 |
| §5.28 | `PLAN.md`, `PROGRESS.md`, `ACCEPTANCE.md` and `BLOCKERS.md` created | This commit | The files | done: the four files exist |
| §5.29 | Repo and platform docs audited; baseline recorded | `AUDIT.md`, `PROGRESS.md` | Baseline section | done: `AUDIT.md` and the `PROGRESS.md` baseline |
| §5.30 | Dedicated branch and staging environment | All | `claude/smart-inbox`; staging = PGlite + deno (B3) | done: branch `claude/smart-inbox`; staging is PGlite plus deno (B3 optional) |
| §5.31 | Build order (1)–(5); coherent commits; unrelated changes preserved | All | `PLAN.md` §9 and §10; git log | partial: coherent commits so far; judged at G2 |
| §5.32 | Targeted tests per stage; full regressions at gates; independent review | All, S1-14, S2-18 | `PROGRESS.md` log | partial: targeted tests per batch and the full regressions at S1-13; independent review S1-14, S2-18 |
| §5.33 | No endless loops or weakened tests; blockers recorded; resumable state | All | `PROGRESS.md`; diff review | partial: no weakened tests so far; judged at G2 |
| §5.34 | Spend, tool and session limits respected; owner actions grouped | All | `BLOCKERS.md`; at most 4 agents at once | partial: no secrets or owner asks so far; judged at G2 |
| §5.35 | No fabricated tests; no production deploy without approval | All | Evidence links; B6 | partial: no fabricated tests; nothing deployed (B6) |
| §5.36 | Deliverables: code, migrations, infra config, test reports, costs, screenshots, runbooks, rollback, owner checklist | G2 | Files listed in `PROGRESS.md` | todo (G2) |
| §5.37 | Complete only when every row is evidenced or blocked | G2 | This table | todo (G2) |
| §5.38 | Owner keeps approval of paid services, credentials, privacy wording, device acceptance and release | O | `BLOCKERS.md` | todo (O) |
| §5.39 | The owner needs to write no code | G2 | `OWNER_CHECKLIST.md` lists actions only | todo (G2) |
