# ClearList v2 audit: groups, intelligence gateway, Smart Inbox, Ask ClearList

Repo `/Users/xavim/ClearList-v2` at `83d935562`. Read-only. No builds, tests or network calls were run, and nothing in the repo was changed.

## 0. How to read this

- **Status:** exists / partial / missing, against `docs/clearlist-v2/BRIEF.md`.
- **V** = read or grepped in the source at the cited line. **I** = inferred (usually from an absence after a search, or from a doc). **M** = from project memory notes or project docs about production, not checked.
- Line numbers are from this commit; a few ranges are approximate (`~`).
- Path shorthands: `sf/` = `supabase/functions/`, `mig/` = `supabase/migrations/`, `inbox/` = `sf/_shared/inbox/`, `UI/` = `docs/universal-inbox/`.
- **Read only in part:** `supabase/BACKEND_REVIEW.md` (2,179 lines; headings and early sections), `UI/PLAN.md`, `UI/ACCEPTANCE.md` (status column, first 50 non-done rows), `UI/CONTRACT.md` (cited sections).
- **Stale headers:** several migrations say "NOT APPLIED" (`mig/20261219100000_list_groups.sql:5`) and ACCEPTANCE is dated 18 Dec. Memory notes say all migrations are live (20 Dec), Smart Inbox secrets and worker are deployed with flags off, and the owner has still to run the switch-on SQL (**M**). Confirm before designing around "not deployed".

## 1. Groups and projects (phase 2)

| Requirement | Status | Evidence | Needed change |
|---|---|---|---|
| Named groups holding lists | exists (V) | Group = `grocery_lists` row `layout='group'`, members by `group_id`: `mig/20261219100000_list_groups.sql:6-10,31-33`; DESIGN D1 `docs/groups/DESIGN.md:40-46` | Build on it; no new group table |
| Tenancy tables | exists (V) | No new table: `list_shares`, `share_invites`, `trip_admins`; DESIGN D7 | Brief's "Project" and "project links" entities are separate, new |
| Roles owner/admin/editor/viewer | partial (V) | owner/editor/viewer on `list_shares`; admin is a flag in `trip_admins`, not a role value: `clearlist_delegated_admin` :326, `clearlist_member_admin` :341 | UI can present four roles; schema should keep role + grant |
| Effective role / RLS | exists (V) | `clearlist_tree_role` :56, `clearlist_list_role` :71, `ALTER POLICY` :88-99; guard trigger :150; tests `supabase/tests/groups-rls*`, `groups-membership*` | New project tables must call these functions, not re-derive roles |
| Membership RPCs | exists (V) | set role :644, remove :692, leave :742, transfer :791, trip admin :836, add list :927, remove list :996 | Reuse |
| Invites expiring/revocable | exists (V) | 7-day server expiry `mig/20260927100400:..share_invites_server_expiry`; hash-only `mig/20260926090100`; entropy `mig/20261011120000`; 15-min single-use join codes `mig/20261220100100` | — |
| Safe join preview | exists (V) | `preview_invite` :1182 (layout, list_count), `accept_invite` :1050, 50-member cap (DESIGN contract ~:803) | Add project preview fields if projects are joinable |
| Succession | exists (V) | `clearlist_successor` :368, `hand_over` :497, `succeed` :557; DESIGN D11-D12 | A project must hand over with its group |
| Archive / delete | exists (V) | Root-only archive, delete keeps lists: DESIGN D16-D17; `group_delete` :251, `release` :266; `is_archived` owner-only `mig/20260926090000:72` | Decide the same for projects |
| Realtime | exists (V) | Publication `mig/20260611111837:439-451`; group touch :295 | New project tables need publication + touch triggers |
| Revocation invalidates queued writes and cached access | partial | Server side by RLS (V). iOS handles `shareRole == "revoked"` (`ios/Clearlist/ServicesSharedListSyncEngine.swift:1012-1036`) (V). Offline queue replay after revocation for groups not traced (I) | Phase-2 exit needs explicit offline-queue tests on both apps |
| Removal rules / history | exists (V) | `mig/20261219100100` (rules :118, history :800, restore :888); DESIGN D18-D24 | Reuse for undo semantics |
| Old-client behaviour | exists (V) | Group shows as one plain list: DESIGN D1/D4 | Same constraint applies to any project representation: **never use `parent_list_id`** |
| Trips inside groups | missing, by design (V) | `docs/groups/SCOPE.md:6` ("trip trees already use three levels"), `:96`; DESIGN guard "No trip in a group" `:385`, constraint `:372`; D2 | A project must **link** trips, not contain them |
| Projects (typed general/trip/dinner/meal plan) | missing (V) | No project table or concept in migrations/functions (only Supabase "project ref" hits) | New `projects` + `project_links` (list/trip/recipe ids) with own RLS |
| Project detail: title/date, members | partial | `grocery_lists.event_at`, trip dates (`mig/20261107150000`), group members | Members: take from a group root, do not build a second membership system |
| Next action, assignments | partial (V) | `list_items.assignee_id/name` `mig/20261017120000:12-13`; `due_at` `mig/20261019120000`; RSVPs, plan votes | "Next action" = derived from due/assignee; no stored field |
| Budget | partial | `grocery_lists.budget` (`001_clearlist_schema.sql:145`); bills/balances; `budget_history` dropped (`mig/20260927200000`) | No group/project budget rollup |
| Recipes / meal plan rows | partial (V) | `recipes` tables survive as legacy (`001:450`; `supabase/tests/dropped-schema.mjs` kept list); only iOS `ServicesSupabaseManager.swift:~1467` reads a share code; not group-scoped | Recipe linking needs a shared recipe model or personal-only links |
| Deep-link originals | missing (I) | No project screen | — |
| Linking constraint: bills | constraint (V) | Lists with bills cannot move into/out of a group (`has_bills`), DESIGN D13-D14; trips cannot join at all | Linking (not moving) avoids both |
| Paid AI attributed to initiator | partial (V) | Spend rows carry `user_id` (`mig/20261218100100:135-185`); trip AI counts per user (see 3) | Keep in gateway |

## 2. AI call sites and gateway (phase 3)

There is **no single provider boundary**: three server request paths plus two client paths, each building its own HTTP.

| Call site | Model | Prompt / schema | Quota and ledger | Minimisation | Test seam | Status vs §4 |
|---|---|---|---|---|---|---|
| `parse-receipt` (grocery, bill, booking) V | `claude-sonnet-5-5` hard-coded `sf/parse-receipt/anthropic.ts:6`; 8000 max, 75 s, server fallback :114 | prompt `anthropic.ts:15`; `json_schema` :115; bill/booking specs `bill*.ts`, `booking*.ts`; extra count_tokens call `booking-scan.ts:18` | `clearlist_reserve_receipt_scan` (`mig/20261016120000`): 4 free/month, 20 failed/24h, `clearlist_api_usage`. **No money cap, no breaker, not in AI ledger** | Text tokenised (`mode-scan.ts`, `_shared/pii/`); images and PDFs sent as received (device redaction is the control) | `createReceiptHandler(store, config, fetcher)` `handler.ts:124` | partial |
| `trip-ai` V | `claude-sonnet-5-5`, effort medium, 16000 max `sf/trip-ai/limits.ts:13-15`; deadline 140 s :8 | `TRIP_AI_SYSTEM` `anthropic.ts:37`; strict `readCandidates` :200 | `clearlist_trip_ai_begin` (`mig/20261216150000`): per-user day/month, per-trip, failed, global counts; switch `generation off/beta/on` :61-121. **Counts, not money; not in ledger; inbox breaker does not stop it** | `sanitize.ts` (no ids, notes, refs, costs); consent table | `Generator`/`Planner` `generate.ts:44-78`; `fetcher` `handler.ts:30` | partial |
| Smart Inbox V | catalog `inbox/cost.ts:32-52` (all roles Sonnet 5.5 default, Haiku 5.5 listed); roles from `clearlist_inbox_ops.model_*` | `inbox/prompts.ts` (`inbox-prompts-v4`); validation `inbox/schemas.ts`; no tools | Full reserve/call_begin/call_end/settle ledger via `Meter` `sf/inbox-worker/pipeline.ts:176` | rules-first classify, sensitive classes never sent (`classify.ts`), placeholders | `ModelClient` `inbox/model.ts:178-193`, modes simulated/recorded/live; live only with `INBOX_MODEL_MODE=live` (`sf/inbox-worker/index.ts:49`) | closest to target |
| iOS direct to Anthropic with user's key V | `ios/Clearlist/ServicesClaudeReceiptService.swift:65-66` | own prompt | none; used as fallback after plan errors :105,:123 | **signed out sends the photo as it is** :110 | parity test | **violates §4.1** |
| Android same V | `android/core/network/.../AnthropicReceipts.kt:~69-74,:167`; key store `AnthropicKeyStore.kt` | same | none | same (I) | `IosReceiptSourcesTest.kt` pins the two | **violates §4.1** |

`parse-natural-language` and `collab-notify` are retired stubs. On-device: Apple Vision OCR (`ServicesInboxOCR.swift:118,149`) and ML Kit; no on-device LLM found (I).

| §4 / §7 gateway requirement | Status | Evidence / needed change |
|---|---|---|
| Single backend gateway | missing | New shared module wrapping: receipt `spec.request/readReply`, trip-ai `Generator`, inbox `ModelClient` (+ count_tokens, batches, server fallback, PDF preflight) |
| Provider-neutral interface | missing | `ModelClient` takes an Anthropic `MessagesBody`; needs neutral `IntelligenceRequest/Result`. No OpenAI code at all |
| Mock providers in tests | partial (V) | Three different seams (fetcher, Generator, ModelClient); unify on one, keep fetcher for wire tests |
| Server-side versioned model allowlist | partial | Inbox only (`MODEL_CATALOG`, ops columns); receipt and trip-ai are constants |
| No provider secret / direct calls in clients | **missing** | BYO-key paths above; owner decision: remove, or keep as explicit exception |
| Routing native → OCR → cheap → recheck/escalate → action gateway | partial | Inbox has rules → extract → optional escalate; default escalate null (`cost.ts:52`) |
| Deterministic no-cost action path | partial | iOS App Intents (AddItems, CreateList, CheckOffItem, ...) exist but no router/command parser |
| Action allowlist gateway, action tokens, idempotency, revision preconditions | partial | Inbox only: `contract.ts:287` kinds, versioned `inbox_decide`, claim/ack. Nothing for assistant actions |
| Explicit OpenAI approval / synthetic only | missing (I) | No provider switch exists to gate |

## 3. Spend

| Requirement (§7) | Status | Evidence | Needed change |
|---|---|---|---|
| Tiers | exists (V) | `clearlist_plan_tiers` `mig/20261218100100:80`; free 4 tasks, pro 40; grants `:110` operator-only | No pricing changes without approval; £1.99 is an experiment |
| Entitlements from purchase | missing (I) | only operator grants | Server receipt validation when a paid tier ships |
| Atomic worst-case reservation | exists, inbox only (V) | `clearlist_ai_reserve` `:355`, refuses `p_feature <> 'inbox'` `:367`; table CHECK `:138` | Widen CHECK and function for receipt/trip/assistant |
| Settle / release / call bracket | exists (V) | `:421`, `:449`, `call_begin :487-520`, `call_end :541` (unknown cost keeps max) | Reuse; flag/consent branches at `:507-509` are inbox-specific and need per-feature equivalents |
| Daily/global caps, breaker | partial (V) | `clearlist_inbox_ops` caps default **0** (AI off) `mig/20261218100000:326-328`; `inbox_set_breaker` `mig/20261218110200:431` (manual) | Cover all paths; automatic trip |
| Flags / kill switches | partial (V) | `clearlist_inbox_flags` `:287`, `inbox_flag_on :435`, `inbox_set_flag` `110200:404`, `pause:*` :82; trip-ai own switch; receipt none | One per-purpose flag table |
| Rate/burst/concurrency | partial (V) | items_per_hour 60, per day 300, failed 20 `100000:334-336` | No concurrency or burst cap on model calls; nothing per provider |
| Per-purpose limits (bytes, pages, pixels, OCR time, context, output, actions, calls, thread turns, deadline, retries) | partial | Inbox CONTRACT §5-§6 and receipt/trip constants | No context-record or thread-turn limits (no assistant) |
| Provider-specific caps; unknown price ⇒ deny | partial (V) | unknown model cost returns null → refused (`cost.ts:103,115`); no provider column in ledger | Add provider dimension |
| Cache with model/policy/schema fingerprint | missing (I) | Only extraction reuse per job and content-hash dedupe (`pipeline.ts:326`) | New, or decide not to cache |
| Batch | exists (V) | `inbox-worker/batch.ts`, 50% pricing | — |
| Telemetry p50/p95, cost per successful task | partial (I) | `inbox_cost_daily/summary`, ops alerts (`110200` header :29) | Add latency and success/correction metrics across features |
| Non-model costs | partial (V) | Apple Maps budget separate (`mig/20261107140100`) | Decide whether in the same breaker |

## 4. Smart Inbox (phase 4)

| Requirement | Status | Evidence | Needed change |
|---|---|---|---|
| Pipeline | exists (V) | stages `sf/inbox-worker/pipeline.ts:54` load, consent, object, route, validate, match, policy, write, audit, complete; `prepare :322`, `beforePaidStep :628`, `finalize :667`, `processJob :840`, `runInstant :881` | Reuse |
| Action kinds | exists (V) | `inbox/contract.ts:287`; reconcile :293 (trip.update/cancel, receipt.refund); review-only :296; domain :300 | No calendar/event/project kind |
| Destination choice | partial (V) | server `inbox/match.ts` (owned imports + shared trips; `which_trip`; shared target → review `policy.ts:248`); device `InboxTripMatcher` `ios/Clearlist/ServicesInboxApplier.swift:594-670` (personal, non-archived, non-shared trips; 1 → existing, >1 → ask, 0 → new silently) | Destination proposal must be a server- or device-side first-class field |
| Why every booking becomes a trip | (V) | `inbox/adapters/booking.ts:234-245`: always `trip.add_plans` + `new_trip` "Trip to X"; concert/event tickets too. `reuseTripId` only from an earlier related import `policy.ts:250` | Add event/list destinations; classify single events differently |
| Change destination/type | **missing** (V) | iOS offers Confirm `ViewsInboxRow.swift:321`, Edit `:326`, Dismiss `:330`; "Make a New Trip" `:354` only when ambiguous (`loadCandidates :492`); edit changes fields only | "Change" control: other trip/list/type, both apps + server payload validation (`mig/20261218100200:~190-350` accepts only the same kind's keys) |
| Suggest, don't decide | partial | Review is the default; but a single match or "new trip" is picked without being shown as a choice (I) | Show the destination on the card |
| Learned rules | partial (V) | `inbox/rules.ts:24-30` suggest 3, activate 5, window 180 d, retain 365 d; signals merchant/host :39; **learnable fields: only link `list_hint`; booking/receipt/recipe none** :52-53; explicit > learned > inference :17; conflict pauses :13 | "Tickets from X go to Y" needs new signals and destination fields. Brief says 2–3; code activates at 5 |
| Rule reset / explain | exists (V) | CONTRACT §14.3 (~:373-381) RPCs edit/reset/reset-all; `mig/20261218110000`; iOS `ViewsInboxRulesView`; "Always Do This" `ViewsInboxRow.swift:403,459` | No from-scratch rule creation (I); no weekly "What I learned" (grep empty, I) |
| Autonomy: Silent / Do-and-tell / Ask | partial (V) | Two outcomes only, review or auto: `policy.ts:219-310`; auto needs opt-in :291, flag :292, threshold :293 (false in production, `pipeline.ts:490,707`); DB backstop in `110200` | New per-category level model; keep the DB backstop |
| Auto-file gated by category evidence | partial (V) | `thresholdMet` is one boolean, not per category | Per-category thresholds with ~300 independent trials |
| Multiple items per input | exists (I) | actions per import; several plans per action | — |
| Dedupe | exists (V) | content hash `pipeline.ts:326`; keyed refs `inbox/reconcile.ts:41-51` (`INBOX_REF_KEY`, a required secret) | — |
| Amend / cancel / refund | exists (V) | `inbox/reconcile.ts` (851 lines), `possibleAmendment pipeline.ts:447,693`, ICS CONTRACT §15 | — |
| Review / undo | exists (V) | `inbox_decide`, claim/ack, undo: CONTRACT §11 (~:172-265); `mig/20261218100200` | Reuse for Ask "Undo" |
| Activity + Needs review | exists (I) | inbox sheets both apps | Restyle to brief |
| Offline "saved on device" | exists (I) | outboxes `ServicesInboxOutbox.swift`, Android `InboxStore`; tests written | Replay proof on device is owner-blocked (ACCEPTANCE §2.3, B2) |
| Server never writes personal data | **constraint** (V) | device applies actions; CloudKit personal data invisible to server (PLAN decision 4; ACCEPTANCE §3.16) | Governs phase 5 too |
| Calendar (conflicts, preview, write) | **missing** (V/I) | Only ICS parsing `sf/_shared/ics.ts`, .ics export `ServicesTripCalendarExport.swift`, travel detection reading events (`ServicesTravelDetectionService.swift`; Android `core/platform` READ_CALENDAR). No `EKEvent(` creation found | New opt-in read + preview + write, new consent |
| Reminders | missing (I) | `reminder.suggest` is a draft that can't be approved (CONTRACT §11.7) | New kind |
| Proactive checks (Heads Up) | exists (V) | `inbox/checks.ts` (573), CONTRACT §18, `ViewsInboxHeadsUp`, `InboxHeadsUp.kt` | Reusable for Home/next action |
| Email Part 2 | disabled as required (I) | no email channel built | Keep off |

## 5. Evaluation bank (§10)

| Item | Status | Evidence |
|---|---|---|
| Harness | partial (V) | `supabase/bench/inbox-bench.mjs`: recorded (default) or live with `INBOX_BENCH_BUDGET_USD` cap; `score()` ~:172 precision/coverage; policy run with all gates open; model sets sonnet / haiku-first |
| Format | (V) | `bench/fixtures/manifest.json` 16 items + `replies.json` (hand-written) + `reconcile.json`; `tests/inbox-fixtures/fixtures.json` 12 items (flight, hotel, train, event, receipt, recipe, place, vague, low-evidence, bank, 2 injection) |
| Real results | missing (V) | `UI/BENCHMARK.md`: all simulated, no images; live run blocked on budget (B4) |
| Thresholds | partial | proposal min 30 trials, 0.99; brief wants ~300 independent |

| §10 category | Target | Now (approx., extraction eval fixtures) |
|---|---:|---|
| Receipts / labels | 100 | ~4–6 |
| Degraded / multi-page | 100 | ~2, no images |
| Booking confirmations | 100 | ~8–12 (both sets overlap) |
| Screenshots / PDF / web | 100 | ~2 |
| Recipes / meal | 100 | ~2–3 |
| Assistant commands | 200 | 0 |
| Groups / projects plans | 100 | 0 (RLS tests are not eval cases) |
| Trip / accommodation | 100 | 0 |
| Ambiguous / off-topic | 100 | ~2–3 |
| Injection / privacy / auth | 200+ | behavioural tests, not eval cases: inbox-injection 15, redteam 21, rls 13, security 9, gdpr-ai-egress 10, gdpr-pii 47, gdpr-third-party 9, holdouts 7+7, trip-ai injection 8 / security 23, groups-rls 4, edge-secrets 10, shared-http 16 (grep counts) |

Total eval fixtures: about 28 of 1,200+ (~2%). No extraction holdout (the GDPR holdout is for PII detection only). Category counts are estimates.

## 6. Client file map

| Area | iOS (`ios/Clearlist/` unless stated) | Android (`android/`) |
|---|---|---|
| API / models | `ServicesInboxAPI`, `ModelsInboxStatus` | `core/network/.../network/inbox` |
| Outbox / upload / store | `ServicesInbox{Outbox,Uploader,Store,SidecarBackfill}` | `core/data/.../data/inbox` (InboxStore, InboxPayloads), `core/database` RoomInboxStores, `core/platform` InboxUploadWork |
| Capture | `ServicesInbox{AppCapture,IntentCapture,SafariCapture,ShareCapture,OCR,Original,ImageMetadata,URLSanitizer}`, `ViewsInboxCapture*`, `ios/ClearlistShare/`, `ios/ClearlistSafari/`, `AppIntentsSaveToClearListIntent` | `feature/share` (ShareActivity, InboxShareScreen/ViewModel, MlKitInboxSidecarReader), `feature/inbox` InboxCapture*, `widget/inbox` |
| Review / apply | `ViewsInbox{Sheet,Row,Reconcile,HeadsUp,RulesView}`, `ServicesInbox{Applier,ApplierMore,Reconcile,Rules,ReadPolicy}`, `UtilitiesInboxSheetModel` | `feature/inbox` (InboxSheet, InboxSheetModel, InboxViewModel, HeadsUp, OriginalViewer), `core/data` InboxApplier |
| Settings / notify / export | `ViewsInboxSettingsSection`, `ServicesInbox{Settings,Notify,Export}`, `UtilitiesInboxKeychain` | `feature/settings`, `core/datastore` EncryptedInboxCaptureKeyStore, `app/di` InboxModule, ShareModule |
| Native commands to reuse | App Intents (AddItems, AddToGroceryList, CheckOffItem(s), CreateList, ReadList, GetListSummary, StartShopping, ShortcutsProvider) | no equivalent router found (I) |

## 7. Ask ClearList (phase 5)

| Requirement | Status | Evidence / needed change |
|---|---|---|
| Assistant endpoint, tables (AssistantSession), UI | missing (I) | Nothing in functions, migrations or apps |
| Typed native cards (answer, clarification, checklist, recipe/meal plan, trip/project proposal, reminder, budget, approval, Undo) | missing | Inbox review card + decide/apply/undo is the nearest pattern |
| Scope header, scoped retrieval | missing | **Server cannot read personal lists or budgets**: context for personal data must be assembled on device and sent as minimised input; only shared data is server-visible under RLS |
| History opt-in, thread limits | missing | New table + consent + retention/export/delete |
| States Draft ready / Saved / Queued / Could not apply | partial | Inbox statuses exist; "Saved" must mean the device applied it |
| Off-topic redirect with no paid call | missing | Needs a deterministic pre-classifier |
| Execution matches preview | partial | Inbox versioned payloads + fingerprint undo; reuse |

## 8. Security controls (§8)

| Control | Status | Evidence | Gap / change |
|---|---|---|---|
| RLS tenant isolation | exists + tests (V) | `inbox-rls`, `groups-rls`, ACCEPTANCE §5.2 (PGlite only) | New tables need the same matrix; no hosted concurrency test (B3) |
| Server-only privileged RPCs | exists (V) | `REVOKE ... FROM PUBLIC, anon, authenticated` pattern (e.g. `100000:443-444`) | Follow |
| Submit-only capture keys | exists (V doc) | CONTRACT §3 | — |
| SSRF-safe fetch | exists + tests (I) | `sf/_shared/safe-fetch`, `link-address` tests | Reuse for any new fetch |
| Upload limits / type sniffing | exists (V doc) | CONTRACT §5 (~:64), §6 (~:80) | Assistant limits missing |
| Private storage, short signed URLs | exists, stand-in (V doc) | CONTRACT §12; ACCEPTANCE §5.1 | Real storage policy check pending at 18 Dec |
| Prompt injection | partial + tests | no tools, schema + evidence validation, `inbox-injection`, `trip-ai-injection` | Gateway action allowlist needed before assistant |
| Egress policy at one provider boundary; intercepted payload tests | partial (V) | `gdpr-ai-egress` tests; three server paths + BYO paths | Centralise |
| EXIF stripping | exists both apps for inbox (V) | `ServicesInboxImageMetadata.swift`, `android/core/data/.../inbox/InboxImageMetadata.kt:8-16` + test | Receipt and BYO paths not checked (I) |
| Image/PDF redaction | partial | device redaction plan (`sf/parse-receipt/redact-plan.ts`, `docs/gdpr/IMAGE_REDACTION.md`); server forwards bytes | BYO signed-out path unredacted |
| Purpose-specific consent | partial | inbox `consent_policy_version` + `consent_held`; trip-ai consents; booking AI consent (PR #39) | None for assistant, calendar, history, automation, notifications-as-purpose |
| Retention, deletion, export | exists + tests (V) | `inbox_delete_my_data` `mig/20261218120300:22`; CONTRACT §16.4 | P1-M3: extracted fields/quotes/payloads survive body purge (`UI/SECURITY_REVIEW_P1.md:50`, owner decision) |
| Lock Screen capture | open | P1-L8 (:58) | owner decision |
| Android residual findings | open at 18 Dec (V doc) | P1-L4, L5 (:54-55) | verify status |
| Content-free logs | exists (I) | code comments/tests | — |
| Tests on every deployment | **missing** (V) | `.github/workflows/ci.yml:6`, `android.yml:7` are `workflow_dispatch`; owner says don't use GitHub Actions (M) | A local release-gate script, or owner changes the rule |
| Independent multi-reviewer security review | partial | `UI/SECURITY_REVIEW_S1.md`, `_P1.md` | New surfaces unreviewed |
| Physical-device verification | missing at 18 Dec | ACCEPTANCE §5.22 (B2) | Owner |

## 9. Design constraints (short)

1. Projects must not use `parent_list_id`, must not move trips into groups, and should link rather than move lists (bills).
2. Old clients: new tables/columns must be ignorable; `layout` is free-form, unknown layouts render as plain lists (I, DESIGN D1).
3. Personal data is device-only to the server. Ask ClearList and destination suggestions for personal lists run client-assembled; the device applies.
4. AI is off by default (caps 0, flags off); every new path must be metered in one ledger before it goes live.
5. Autonomy auto-filing stays gated by evidence that does not exist yet (no live benchmark).
6. iOS is the reference; every wire change updates `android/docs/API_CONTRACT.md` and ports to Android.
7. Suggest, don't decide: destination must be visible and changeable; never replace what the user set.
8. Owner decisions needed: BYO Anthropic key path; OpenAI use; live benchmark budget; spend caps; P1-M3; how "every deployment" tests run without CI.
