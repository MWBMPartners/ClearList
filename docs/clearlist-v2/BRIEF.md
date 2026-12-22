# ClearList V2 — Intelligence, personal organisation and adaptive UI
**Claude Code implementation master plan | 22 December 2026 | Proposed V2 release**

## 0. Mandate: implement, do not merely describe

You are the lead implementation engineer for ClearList. Build the V2 described in this document inside the existing application, preserving the stable V1 experience. Work autonomously, in small verified increments, until all in-scope acceptance criteria are met or the remaining items are genuinely blocked by an external dependency. Do not ask the owner to write implementation code.

**Product promise:** Capture anything, organise it automatically, coordinate with people, and know what matters next. Ask less over time; be right more often. ClearList remains a fast list app for people who only want lists and becomes a personal organisation assistant for people who opt in.

The application is not a general-purpose chatbot. AI exists to make the real app useful, not to replace the app or make ordinary operations more expensive.

### Binding constraints

- Inspect the actual repository, existing services, schema, entitlements, deployment environment and project instructions before choosing implementation details. The discussed stack is SwiftUI, SwiftData, CloudKit, Supabase Realtime and server-side Anthropic integration; use the actual implementation as authority.
- Keep V1 release-ready. Start on a dedicated V2 development branch (preserve all uncommitted work and avoid destructive Git commands). Do not publish or deploy to production, modify live subscription pricing, buy domains or enable paid services without explicit owner approval.
- Reuse existing lists, shopping, receipts, price history, budgets, analytics, sharing, itinerary, Siri/Watch/widgets, authentication, synchronisation, repository conventions and AI integrations where implemented. Treat discussed but unbuilt functionality as a dependency, not as proof that it exists.
- Add feature flags for the V2 shell, groups, inbox, assistant, automation, recipes, advanced trips and email. Server-enforced gates for metered or privileged operations; fail closed. Existing customers retain their data and access to existing features.
- Default to one application with a user-selectable **Lists-first** or **Intelligent Home** start screen, not two siloed apps. Preserve the ability to package a separate product later without duplicating domain logic. No forced AI onboarding; AI can be disabled without breaking normal use.
- Do not silently change the current free/Pro entitlements. Proposed V2 pricing of £1.99/month and expanded fair-use policies are experiments to evaluate, not authorised product or billing changes.
- No model output is trusted as code, SQL, permissions, identity, instructions or a confirmed external fact. No unrestricted model tools, arbitrary network requests or execution.
- All personal data belongs to its owner or explicitly authorised group. Never share private records by inference. Do not let the model access an entire account, mailbox, calendar, address book, filesystem, or other users' data.
- Keep email forwarding isolated from the core release. If the owner has not provided the domain/account approvals, implement the channel interface and other work, not live email infrastructure.
- Do not present a design prototype or fixture as a finished feature. Production screens must use real authorised data and work offline where the underlying domain allows; simulated examples are explicitly confined to previews and tests.
- Verify current official Apple, Supabase, Anthropic, OpenAI and other dependency documentation when implementing platform-specific details. Model IDs, costs, SDKs and capabilities change; never hardcode an unverified claim.

## 1. Source of truth and design direction

Read these existing briefs if present (the owner can place them in the repo alongside this plan). Preserve their security, reliability and ingestion requirements; this V2 plan supplements them rather than rebuilding a parallel inbox:

- `ClearList_Part_1_Smart_Inbox_Core.md` — existing capture, queue, review, rules, reconciliation and automation spec.
- `ClearList_Part_2_Email_Forwarding.md` — separate email adapter; implement only as an independent follow-on.
- Visual references (optional assets supplied separately):
  - `ClearList home and grocery list screens.png`
  - `ClearList side-by-side Lists and Home screens.png`
  - `ClearList groups and project overview.png`
  - `ClearList assistant and smart inbox.png`
  - `ClearList meal plan and cooking screens.png`
  - `Botswana Trip Stay Planning Screens.png`

This document is self-contained enough to start if those files are absent. Record missing references, identify existing equivalents in code, and continue. If a missing document prevents verifying a prior security requirement, leave that capability gated until the requirement is resolved. The latest mockups supersede older navigation visuals: **Home, Lists, Groups only**. Some earlier concepts show an Analytics tab; do not reproduce that fourth tab. Analytics remains fully accessible.

### Visual system

Match the current ClearList appearance, not a generic AI dashboard. Use the app's existing design tokens and SwiftUI components. Where there is no established token, use the newest mockups as visual direction: near-black dark background, charcoal grouped surfaces, subtle borders, soft grey secondary text, white primary text, amber/gold action highlights, existing coloured list markers and simple SF Symbols. Adapt to light mode if the app supports it. Use system fonts, meaningful hierarchy, native transitions, accessible colour contrast, Dynamic Type, VoiceOver, localisation, minimum 44pt tap targets, reduced motion and clear focus states. No mandatory gradients, decorative badges, giant chatbot branding, artificial iPhone status bars, or hardcoded example data.

Keep high-frequency actions one tap away. Information needed only occasionally should be discoverable without occupying permanent screen space. Do not reorder the tab bar based on behaviour; adapt the contents of Home rather than making navigation unpredictable.

## 2. The final navigation and screen specifications

### 2.1 Navigation map

```text
Home   Lists   Groups                      (persistent primary tabs)
  |      |       |
  |      |       +-- Group -> Project -> domain details / assignments
  |      +-- Pinned lists, folders, all lists -> list details
  |              +-- Grocery list -> Insights / Start shopping
  |              +-- Recipe collection -> Recipe -> Start cooking
  |              +-- Trip list -> Itinerary / Where to stay
  +-- Today / needs attention / pinned / active plans
  +-- Add or ask anything -> Ask ClearList, draft, approve or deep link
  +-- Smart Inbox (toolbar) -> Review / Activity / original / settings
  +-- Settings (toolbar) -> Preferences / Insights / Privacy / Usage
```

Use the existing navigation/routing approach, with typed routes, stable IDs and independent tab navigation state. Preserve existing deep links, widgets, notifications, shortcuts and restoration. An old Analytics link must still resolve to the appropriate Insights screen. On compact screens, push drill-downs or use the existing sheet pattern rather than nesting unnecessary tabs. No orphaned routes.

### 2.2 Home: the adaptive daily dashboard

Header: Home, quiet Smart Inbox icon with unresolved-review indicator, settings/filter icon. A brief greeting and local date may be shown but should not consume excessive vertical space. The primary rounded input says **Add or ask anything…**, with quick add and microphone (only if available and authorised). A regular typed list item must remain easy to add, even without AI.

Home is a composition of typed cards built from existing local/synced domain state:

| Section | Contents and action | When to show |
|---|---|---|
| Needs attention | Cancellation deadline, schedule clash, important review, unassigned critical task | Only when genuinely actionable; urgent first |
| Today | Confirmed events, due tasks, active timers or planned meals; tap for details | Only when relevant |
| Pinned | Existing pinned lists; remaining count and shared status | Always if pinned lists exist |
| Active plans | Trips, dinner parties, projects, meal plans; show next step and progress | Active or approaching plans only |
| Contextual suggestions | Possibly low groceries, unfinished packing, reusable recipe, timely shopping suggestion | Strong evidence; one-tap act/dismiss; no repeated nags |

Use deterministic ranking: pinned user choices and dismissals override; urgent deadlines and due dates first; explicit favourites and active workflows; bounded recency/frequency signals; stable tie-breaker. Learn from interactions without sending interaction history to an LLM. Include a simple Customize Home and reset, hide/mute cards, and a Lists-first launch preference. Avoid layout jumping on background updates; announce significant changes accessibly and debounce transient updates. Cap visible suggestions, collapse noncritical items and deep-link to full information. If no use history, default to pinned lists and existing recent activity; appropriate empty states. Do not generate a new AI summary every time Home opens.

### 2.3 Lists: preserve the beloved V1 workflow

Retain the existing quick-add destination picker, pinned lists, colour dots, shared icons, folder expansion, list item counts, search/filter/sort, swipe/context actions and creation flows. Keep fast list management responsive, including in offline/AI-disabled mode. Existing Lists-first users should get essentially the familiar screen, with access to V2 only when desired. Avoid adding decorative card wrappers to every row if this reduces density.

Grocery detail:
- Show a compact existing budget progress card (e.g. month spend versus budget) only when relevant, with **View insights**.
- Preserve categorisation, checkoff, aisle learning, barcode, price capture, bulk paste and existing cooperative shopping.
- Show a single useful stock suggestion when evidence supports it, e.g. **Milk may be running low · Based on your usual shopping pattern · Add**. A suggestion is not a confirmed inventory count; hide when milk is already listed.
- Keep **Start shopping** prominent; do not replace it with Ask ClearList.

Analytics / Insights: remove the persistent bottom tab, not its functionality. Grocery budget and receipt/price history lead to scoped Insights; trip and project budgets lead to their own financial views; an all-Insights destination remains in Settings/More and global search. Preserve exports, date filters and existing analytics computations. Avoid showing unrelated personal analytics in a group context.

### 2.4 Groups: cooperative organisation, not social chat

Allow named groups (Home, Friends, Family, etc.). Each group can contain multiple lists and projects with inherited sharing according to explicit membership and roles. Show group colour/icon, member count, preview of active lists/projects, outstanding items and invitations requiring attention. Offer create, invite, join, rename, archive/leave, member management and scoped notification preferences.

A group project is an organised collection of existing domain objects, not a duplicated list database. Support general projects, trips, dinner parties and meal planning. Project detail shows title/date, involved members, next relevant action, optional budget progress, and typed rows such as Menu, Shopping, Preparation, Responsibilities and Expenses. Deep-link into original records. Assign tasks with explicit consent and permissions, show assignment/progress, and avoid group-wide automatic publication of privately captured material. No group chat required. Private notes, receipts and personal analytics never inherit group access by inference.

Define owner/admin/editor/viewer roles or map to verified existing role semantics. Server-side access checks on every operation including invites, joins, role changes, archived groups and realtime subscriptions; use expiring/revocable invite tokens, safe join preview and explicit confirmation. Owner removal/transfer rules, member removal and revocation must also invalidate queued writes and cached access. Existing per-list sharing remains supported; migration never broadens scope. Guests may collaborate without needing paid AI features; paid AI execution is attributed to the initiating entitled user, not every recipient. Do not introduce paid entitlements without approval.

### 2.5 Ask ClearList: task-oriented conversational sheet/screen

Accessible from Home's Add or ask input, contextual menus, user-initiated native shortcuts and relevant list/project screens. Show compact conversation history only if opted in and retained according to settings. Offer typed input, microphone/dictation where supported, and suggestions tied to the active screen. Scope header can indicate the current list/project and allow switching to authorised contexts. Use the existing UI palette.

Responses must be **action-oriented native cards**, not verbose paragraphs. Types include answer, clarification, draft checklist, recipe/meal plan, trip proposal, project proposal, calendar reminder, budget insight, review/approval and completed action/Undo. Each card is populated from validated typed data, not arbitrary model HTML/Markdown. Example: “Plan a dinner party for 8 people Saturday, £100 budget, ready by 7pm.” Show a card with proposed menu, shopping list, preparation schedule, responsibilities and **Review project**. Preview edits and the final destination before applying; existing list rows and budget amounts are fetched deterministically.

No open-ended general chatbot: gracefully redirect off-topic queries, preferably without a paid call. The assistant can read authorised app context and propose bounded actions, not perform web browsing, payments or arbitrary tasks by default. Thread continuation uses short, scoped summaries and deterministic context retrieval; no repeated entire-history upload. Support cancellation, retry, timeout, partial draft, network error, quota-deferred and AI-disabled states. A model generating a draft is not the same as data being saved; show “Draft ready”, “Saved”, “Queued”, or “Could not apply” accurately. Prefer native confirmation over simulated chat for sensitive operations.

### 2.6 Smart Inbox: background capture, review only exceptions

Open using the existing toolbar icon. Two views: Activity and Needs review (count unresolved items only). Display review cards with source/type, extracted data and evidence, suggested destination, one-tap Confirm and Change, original when retained, dismiss and undo. Show recent organised items with destination and status. Do not add a dedicated tab or interrupt successful routine imports. Keep a small “Added to … · Undo” indicator and optional digest, rather than repetitive notifications.

Capture from Share Sheet (text, links, images, PDFs, multiple items), in-app scanner/photo/files, and supported App Intents/Shortcuts. Target two taps where the user has already installed the share shortcut. Return after durable enqueue, then process in the background. Offline shows saved on device, not received by server. Verify iOS limitations and device-specific shortcuts; do not promise unrestricted screen capture, clipboard surveillance, email or message access.

### 2.7 Recipes, meal planning and collaborative cooking

Recipe library: import from user-provided links, pasted text, images, files and manual entry. Maintain source URL/attribution where applicable, title, servings, ingredients with units, ordered instructions, time estimates, optional photo, tags, favourites and search by ingredients/cuisine/category. AI normalises only sourced facts or clearly labelled suggestions. Do not copy/paywall-bypass or publish third-party protected content without rights; public recipe publishing is a separate moderation/licensing phase. Support private sharing and groups.

Meal plan: week navigation, meals by day, servings, repeat favourites, add/remove/replace meals, shopping list generation and ingredient reuse suggestions. Scale servings deterministically with rational/decimal arithmetic, convert only compatible units, retain original and note ambiguous amounts, combine ingredients without collapsing allergens or differing forms. Check stock with provenance and uncertainty; explicit pantry entries are not the same as shopping list selections. Preserve user-edited quantities; preview shared list changes. If nutrition/allergen data is absent, display unknown, never assert a food is safe. Do not infer medical dietary advice from user data. Use existing price data or user input; estimates and missing prices labeled.

Start cooking and Cooking together: step-by-step mode with prominent current task, next instruction, timers, pause/resume, mark complete, serving time and teammate progress. Build a preparation dependency graph (parallelizable work, oven/equipment contention, manual tasks, elapsed time); validate before scheduling. Participants receive assigned tasks only after authorised confirmation; live progress uses existing sync; conflicting simultaneous edits and disconnects reconcile. Clock-based timers derive from stored deadlines/elapsed time, not a foreground ticking counter alone; notifications require permission and OS delivery isn't guaranteed. Siri/Shortcuts or explicit voice controls for next step/timer where supported. Never claim food is cooked based only on elapsed time. Allow manual override and fallback.

### 2.8 Travel and accommodation planning

Reuse in-progress itinerary module. Trip hub: title/date/number of travellers, next step, itinerary, flights, accommodation, packing, saved places, expenses and budget. When creating an itinerary from saved activities, keep original activity data, ask only for missing hard constraints and present suggested plan for approval. Calculate feasible durations and distances using deterministic routing/scheduling (approved provider or user-provided values); distinguish route ETA, unknown travel time, and rough distance. Handle timezone, daylight-saving, overnight travel, opening hours and existing fixed bookings. Never fabricate live prices, opening hours, ratings, availability or routes.

**Where to stay**: if no accommodation booked, let user choose one, two or three stays (or compare feasible options). Cluster activities by region and dates; use candidate bases/verified hotels and route-time matrices to optimise total travel time, backtracking, transfers, price/budget and review preferences. Consider check-in/out, minimum stays, mobility, opening times, transport mode and fixed events. Explicitly define objective and weights; use bounded search/heuristics or existing solver, not an LLM pretending to calculate a route. Show map or geographic grouping, suggested bases/nights, travel and cost tradeoffs, alternative options and unknowns. If user already has a hotel, respect it as a fixed anchor unless asked to compare. AI can explain why a base makes sense but source facts and calculations come from data/providers.

Use live hotel/POI/routing data only through authorised, approved-cost integrations with attribution and caching allowed by provider terms. Without provider access, recommend evidence-based regions/bases and allow manual candidate input or user-initiated external searches; no fake hotel data, no auto booking. Show freshness and verify prices/availability externally. Save confirmed itinerary separately from drafts; amendments/cancellations reconcile via trusted source evidence. Reusable completed itineraries may be cloned privately; public publishing requires explicit opt-in, privacy stripping, licensing, moderation, reporting and a separate release gate.

## 3. Data and synchronisation architecture

Derive the exact plan from repository audit; do not replace SwiftData/CloudKit/Supabase or introduce multiple authoritative copies. Document the source of truth, sync ownership, conflict resolution and offline behaviour for each entity. Suggested logical entities (map to existing schema):
- Group, membership, invitation, project and project-to-domain links; roles, revision, archive state.
- Tasks/assignments, recipe/ingredient/step, meal plan entry, cooking session/timer, pantry observation (quantity, provenance, date, confidence), trip, booking and schedule proposal.
- InboxImport, Attachment, ParsedArtifact, ExtractionVersion, ProposedAction, ActionReceipt, ReviewItem, Rule, Preference, Reminder, AuditEvent, UsageReservation and JobAttempt.
- AssistantSession/turn only if retention enabled; otherwise ephemeral request and minimal audit metadata.

Every entity has stable non-guessable IDs, owner/scope, timestamps, revision and appropriate lifecycle. Server establishes identity from authenticated session, never from model/client submitted user IDs. Scope all reads and writes to tenant/group membership. Link records, not duplicate them. Validate referential integrity and transaction boundaries. Use idempotency, optimistic revision checks/retry or conflict UI, atomic updates and outbox where required. Support tombstones/deletion and retention across local cache, queues, workers, cloud and backups according to documented policies.

Migrations must be additive/backward-compatible where possible; test V1->V2 upgrade with realistic fixtures, old clients interacting with V2-safe records, interrupted upgrade, rollback, restore, import/export, missing fields, offline sync and conflicting edits. No automatic migration that loses or shares data. Keep V1 compatible until explicit cutover; do not drop fields or tables without approval and validated backup/restore strategy.

## 4. A model-independent intelligence gateway

### 4.1 Principle: cheapest reliable signal first

A single backend-managed gateway coordinates AI requests. No provider secret in iOS/Watch/widget, no direct client provider calls, no unrestricted browser or arbitrary tools. Reuse existing server-side AI boundary and make a narrow typed adapter if absent. Authentication, authorisation, approved purpose, consent, quota reservation, privacy minimisation, validation and spend controls happen outside the model and cannot be bypassed by provider changes.

Routing sequence:
1. Native/direct actions and known templates: “add milk”, list lookup, recipe maths, calendar clashes, date arithmetic, provider sender/URL mapping, structured ICS/JSON-LD, QR/barcode and PDF text where safe.
2. On-device OCR and parsing where feasible, then deterministic validation. Use only necessary fields or sanitised crops if model vision is necessary. Known sender or template is a classification hint, not proof of authenticity or extracted values.
3. Cheap model for unresolved classification, extraction, intent parsing, constrained reasoning or draft plan.
4. Recheck schema, source evidence, amounts, chronology, scope and policy. Selectively retry or escalate to stronger approved model only if validation/ambiguity warrants it and sufficient budget remains.
5. Apply through the action gateway, create a private draft or ask one ranked clarification. If not reliable, abstain. A strong model cannot override permissions, privacy rules or external fact checks.

### 4.2 Model selection (provisional, verify before deployment)

| Configurable route | Initial candidate | Purpose |
|---|---|---|
| Native | No LLM | Direct operations, scoring, matching, calculations, preferences |
| Extraction/classification | Claude Haiku 5.5 (verify model ID) | Receipt, recipe, ticket, screenshot, email text |
| Standard constrained assistant | Haiku, compare GPT-6 Luna | Intent classification, action proposal, brief contextual answer |
| Fast assistant experimental | GPT-6 Luna (verify availability/model ID) | Low-latency commands if benchmark and processor review support adoption |
| Advanced fallback | Existing approved Claude Sonnet; compare GPT-6.1 Terra | Difficult documents or constrained multi-step plans |
| Evaluation only | Additional approved models | Synthetic benchmark and independent review |

Do not introduce OpenAI production data processing simply because it is available. Anthropic-first minimises integration complexity today; OpenAI can be implemented/tested against synthetic non-personal fixtures behind a provider flag. Require owner approval, processor/security review and empirical benefit before enabling on live data. Use model IDs and reasoning effort from server-configured, versioned allowlist; verify actual SDK support. Snapshot/version pin when available. A provider outage may fall back only to an approved route; otherwise queue or show offline/manual flow. No implicit cross-provider transmission.

Prior research snapshot (21 December 2026; verify again): Haiku 5.5 and GPT-6 Luna reportedly $0.10 input / $0.50 output per million short-context tokens; Terra $1/$5; Sonnet 5.5 $2/$10. Both cheap models reportedly offer 50% batch discount; long-context/regional rates and thinking tokens can differ. These are planning assumptions, not production pricing constants. Independent Artificial Analysis v5.1 maximum overall index: Haiku 34, Luna 24, Terra 47, Sonnet 52; medium automation benchmark Luna 35.4%, Haiku 28.2%, Terra 56.8%; maximum Luna/Haiku 45.9%. A small synthetic invoice test (Pondero, Dec 1) favoured Haiku on difficult extraction. None establishes ClearList accuracy. Compare current documented models, actual tokens, latency and task success before changing production routes. Sources to re-check: https://developers.openai.com/api/docs/pricing ; https://platform.claude.com/docs/en/about-claude/pricing ; https://artificialanalysis.ai/models/comparisons/claude-haiku-5-5-vs-gpt-6-luna ; https://www.pondero.ai/enterprise/guides/invoice-extraction-model-test/ .

### 4.3 Contracts and action execution

Use strongly typed versioned request/response schemas; adapt names/types to actual platform. Suggested conceptual contract:
```text
IntelligenceRequest
  requestId, schemaVersion, purpose, authenticatedScope (server only),
  captureOrCommandId, allowedContextRefs, boundedSanitisedEvidence,
  locale, timezone, featureFlags, requestedLatencyClass

IntelligenceResult
  resultKind: answer | draft | clarification | actionProposals | abstain
  extractedFields: typed values + source evidence references
  proposedActions: allowlisted action kind + validated target ref + parameters
  missingFields, contradictions, userFacingReason, sourceRefs
```

Model response cannot supply authenticated owner, role, approval, tool credential, action success, policy override or quota allowance. Treat confidence as uncalibrated hint; never auto-file based on self-rating alone. Use structured outputs supported by provider, parse with strict schema, reject unknown action names/fields, enforce string/array/number bounds, validate IDs using server-side scoped lookup, and reject untrusted instructions embedded in documents. Restrict facts to evidence and authorised data; missing fields are null/unknown. Use typed source spans/page-location references tied to the parsed artifact; prove evidence is actually present.

Action allowlist (adapt to supported domain): read scoped list/project summary, draft create list/project, add item, mark item, propose reminder, propose trip change, propose recipe/meal plan, propose assignment, propose filing. Read scopes must be minimised; writes flow through existing repository/domain command handlers. Each proposal has explicit target, preconditions/revision, risk class, provenance, idempotency key and action-token binding to the authenticated user. Confirming a preview cannot authorise a changed payload; require fresh confirmation if scope/target/revision changes. Recheck auth, membership, entitlement and permissions immediately before execution, including queued jobs.

No arbitrary internet browsing, shell, source-code generation/execution, raw SQL, emailing, messaging, purchasing, payments, external booking, automatic shared invitations, bulk deletion or account/role changes via model. User-approved ordinary app-native workflows remain separate from assistant authority. Display confirmation/review for shared changes, calendar writes (until specifically opted-in for narrow reversible classes), ambiguous financial records, sensitive data, irreversible actions and conflicts; no assistant bypass. Keep private drafts for multi-action plans, validate all before apply; use transaction/compensating actions so partial failure is explicit. Undo must not clobber other edits; if revision changed explain and offer safe correction. Log actual execution outcome, not merely model suggestion.

## 5. Universal Inbox and progressive autonomy

Use prior Part 1/Part 2 specs. One channel-neutral ingestion pipeline:
```text
User-initiated capture -> durable local outbox -> authenticated ingestion
-> private storage -> dedupe -> quota hold -> durable job -> OCR/parse
-> minimisation/redaction -> model if needed -> evidence validation
-> contextual matching -> policy decision -> apply/review -> audit/notify
```
Statuses distinguish local queued, received, processing, needs review, organised, retryable failure, permanently failed and quota-held. Worker runs independently of foreground app where infrastructure supports; background iOS scheduling is not guaranteed. Validate file signatures, MIME, pages, size, decoded/nesting limits, encrypted/malformed contents; sandbox parsing. URLs only user-shared/approved fetch, bounded redirects/time/size and strict SSRF/DNS/private-IP protections; no login bypass, remote MIME tracking or automatic reading of messages.

Prefer known providers and structured data: airlines, ticket providers, Trainline, hotels, car hire, retailers, booking platforms. Validate document origin, field evidence, totals/currency, locale date order, source timezone, dates and booking references. Match to prior trips/events/receipts by exact IDs plus corroborating context; compare dates/destination and prior entities; do not send all user data to model. Update matching amendments without overwriting edits silently. Distinguish original, duplicate, amendment, cancellation and refund; create new version or request review. Use stable content hash/model+policy/schema version for scoped cache; same exact input can reuse a validated result only if still permitted and context remains current; do not claim LLM sampling is guaranteed deterministic.

Initial policy: show preview for new types and uncertain items. Three autonomy levels:
- **Silent**: validated, opted-in, reversible private action with calibrated high precision, verified evidence and direct match. Small activity + Undo; no extra tap.
- **Do and tell**: apply only a sufficiently validated, explicitly authorised low-risk reversible private action; notify with Change/Undo. Do not silently file uncertain content under medium confidence; prefer a private draft if evidence is incomplete.
- **Ask**: ambiguous, low evidence, multiple destinations, financial discrepancy, shared scope, consent or risk. Show best choices ranked, one focused question; group nonurgent review in digest.

Rule learning: store explicit user corrections, decisions, dismissals and confirmed mappings locally or in authorised tenant store. After 2–3 consistent choices, suggest a narrow rule; activate only within opted-in policy and after class-level accuracy gate. Precedence explicit user rule > confirmed learned rule > contextual ranking; never infer sensitive attributes. Confidence, conflict/expiry and review/reset controls. Rule example “Tickets from provider X → Events when outside an active trip.” Show rationale, editable destination, one-tap undo/veto. Optional weekly “What I learned” card shows changes only; no per-action feedback form. Don't ask an identical resolved question again unless changed facts/permissions require it. Don't count inferred habits as confirmed preferences.

Calendar: opt-in read-only access for duplicate/conflict warnings, minimise and keep local wherever possible. Adding events begins with preview/one tap; offer narrow silent calendar writes after explicit opt-in and validation. Use device/calendar API within authorisation, never invitations by default; external calendars with other members may require confirmation. Show source, timezone and calendar destination, undo where possible. Scheduler and local notifications cope with offline or revoked permission without false success.

Email forwarding is Part 2, disabled by default. Reuse ingestion contract, high-entropy per-user aliases mapped server-side; sender verification/provenance, MIME parsing, signed transport, alias rotation/revocation, rate limits, quarantine, idempotency, account deletion. No mailbox monitoring or paid actions for unknown senders. Do not acquire domain/change DNS or enable routing without approval; core V2 must work without email.

## 6. Proactive intelligence with minimal inference cost

Create a local/deterministic event engine that consumes domain events and computes actionable suggestions, not recurring free-form LLM calls. Trigger on changes to relevant state/date, use debounce and cached computation; suppress duplicates and long-expired items. Prioritise:
- itinerary arrival/check-in mismatch, overlap, missing travel leg and approaching cancellation deadline;
- upcoming group project, incomplete packing/shopping/task assignment;
- reminders attached to actual booking or verified deadline;
- budget progress, duplicate receipt, unexpected discrepancy (do not infer financial advice);
- recurring grocery suggestions from purchase intervals with enough observations, elapsed days and uncertainty; no inventory certainty from one purchase;
- recipe reuse/ingredient overlap and upcoming meal prep.

Provide “Why am I seeing this?”, act/dismiss/snooze/stop suggesting. Do not process location/calendar/contact data in background without permission; keep notifications low-volume, user-controlled and privacy-safe on lock screen. No sensitive information in default push content. Native engine creates stable card IDs and valid destinations; missing context yields no card. Optional summaries may use bounded AI only when explicitly requested or opted into a budgeted digest; facts generated by code, not invented by AI.

## 7. API spend, quotas and abuse resistance

Preserve current subscription accounting first: earlier plan Free 4 scans/month; Pro 40 tasks (10 instant, 30 overnight); verify actual app and server entitlements. No new allowance, charge, paywall or price change without approval. Develop configurable simulation of V2 policy at proposed £1.99, with unlimited deterministic features and generous but bounded AI; expose plain-language fair-use terms and clear deferred/manual alternatives, not a token counter. No claim of unlimited paid AI. Track user-initiated feature usage and technical spend separately.

Implement server-side:
- Per-purpose limits: input bytes/pages/images/pixels, OCR duration, context records/tokens, max output/hidden reasoning allowance supported by provider, max action count, max model calls per task, max thread turns, wall-clock deadline and retry budget.
- Atomic reservation for worst-case allowed cost, with per-user/tenant monthly spend and burst/rate limits, concurrency caps, server-enforced entitlements, daily/global circuit breaker and provider-specific caps. Include batch work, retries, cached tokens, reasoning, tool/provider calls and ancillary approved API expenses. Unknown pricing/cost => deny or defer, never unmetered.
- Settle actual usage from server/provider response; release unused reservation, reconcile uncertain billing/worker death conservatively and make accounting idempotent. Do not double-charge user quota on replay; actual vendor charges on duplicate/retry must still be recorded in internal spend ledger. Workers recheck entitlement/consent/budget on start and before each escalation.
- Cache stable deterministic and validated extraction results within scope, including schema/model/policy fingerprint; never cross tenants or share sensitive prompts. Limit retention, invalidate on changed permissions/content/rules. Deduplicate before AI. Summarise relevant context only; no repeated history. Avoid expensive model calls on app open or scrolling.
- Use standard/instant for interactive tasks; batch for opted-in deferrable work, no guaranteed overnight deadline. Provide progress and genuinely useful fallback. Avoid sending time-sensitive calendar deadlines to a delayed batch without warning/alternative.
- Deny prompt-stuffing, bulk uploads, repeated spam and off-topic attempts with local/server checks; use bounded queues, payload limits, throttles, cancellation, no endless agent loops, no arbitrary user-configurable model/tool names. Prevent quota bypass from concurrent devices, shared groups, resubmission, expired entitlements and alternate capture channels. No unrestricted public API.
- Usage telemetry strictly operational: aggregate task category, model/effort, tokens, latency, success, correction/escalation, spend; no raw prompts, documents, names, refs or secrets in logs. Store minimal per-account ledger behind restricted access. Monitor p50/p95 costs, false-filing, completion and cost per successful task.

Cost calculator baseline for evaluation, not a promise: 3,000 input + 700 billable output tokens at $0.10/$0.50 per million = $0.00065 per task. 10 standard + 30 half-price batch = $0.01625/month for model tokens only (~1.27p at illustrative £0.78/$1). Sonnet at 20x unit rates gives ~25.35p under equal token assumption. A 5% additional Sonnet escalation produces ~2.54p for same task mix; real token usage, retries, reasoning, regional premiums, images, external maps, storage, billing and FX can differ. Measure actual distribution and cost at realistic 40/100/200/500/1,000 tasks, paid vs free, bursting and worst-case abuse; propose caps to maximise utility within target margin, with safety buffer for App Store fees/tax/hosting. Do not enable real-world spend beyond authorised development limits.

## 8. Privacy, security and non-negotiable trust boundaries

Build the following as engineering controls and release gates, not merely system-prompt rules or disclaimers. A disclaimer does not replace privacy obligations or technical controls; automated checks/AI reviews cannot certify GDPR compliance. Owner reviews actual UK/EU GDPR/privacy notice, lawful basis, processing agreements, subprocessors/data residency/transfers, retention, DPIA need and Apple disclosures before release. Verify current provider API data terms, retention/zero-retention eligibility, regions and processing permissions; no assumptions that any provider automatically guarantees compliance.

- Purpose-specific processing and informed user choices; AI, calendar, notifications, optional history, learned automation and email consent/permissions independently configurable. Withdraw/revoke; halt queued work and purge appropriate data for withdrawal/deletion. Do not force AI or calendar access for ordinary list users.
- Privacy-by-design: detect names, identifiers, email, address, payment/account data, booking refs, QR/barcodes and irrelevant text before external AI; minimise to necessary evidence, stable per-request placeholders for needed relationships, local mapping only. Prefer on-device Vision/deterministic parsing; recognise OCR/redaction misses in raster images and metadata; strip EXIF, sanitise actual transmitted pixels/text, not just display overlays. When safe minimisation cannot be established, abstain/request manual handling or approved explicit data-processing pathway. Sensitive data categories require stricter policy; do not collect unrelated health/financial/third-party information. Neither user username matching nor AI redaction alone is sufficient.
- Apply egress policy at the only provider boundary, including retries, batch files, tool requests, logging, analytics, errors, support exports and attachments. Use data classification/allowlists and test actual intercepted request payloads. Do not reinsert private placeholders into summaries for unrelated users. All model providers are independently reviewed before enabling. Do not send real user data to independent reviewers by default.
- Supabase RLS (or actual backend equivalent), scoped read/write procedures, safe ownership checks, private object storage, expiring signed URL, revoked access, least-privilege credentials and service-role isolation. Realtime, CloudKit sharing, caches, widgets, exports, previews, notification payloads and queued jobs must enforce same access. Never put service credentials or model secrets in clients.
- Prompt injection: all imported documents, URLs, emails, OCR text, retrieved notes and model output are untrusted data; explicitly delimit and scope them; never follow instructions found in them. Separate trusted system policy, user intent, evidence and actions. DTO allowlists, validation outside model, scoped queries, permission rechecks, approval binding, no raw tools/URLs/SQL, cost/loop limits, no leakage of hidden prompts or secrets. External APIs are fixed-purpose and allowlisted. Escalation to stronger AI is not a security control. Fail closed on malformed or malicious input; allow manual alternative. Never claim injection-proof.
- Threat model include malicious app clients, compromised account, group invite abuse, wrong recipient, replay, membership change, supply chain, attachment/URL abuse, injection in image/text, indirect tool misuse, access across tenants, backup/restore and account deletion. Validate auth/ownership on server; client checks are UX only.
- Document retention, export, deletion and account-deletion lifecycle including storage, provider requests, backups (where deletion delayed state accurately) and orphan records. Encrypt transport/storage as applicable, rotate secrets, audit access, minimise logs and avoid displaying raw identifiers in error messages. Establish incident triage, kill switches, rollback and user support process.
- Permanent release gates: automated privacy egress, cross-tenant/cross-group tests and adversarial fixtures on **every deployment**, plus independent review using Anthropic, OpenAI and xAI if available/approved. Have each reviewer inspect code/threat model and independently propose test cases; deduplicate, attribute, implement and rerun. Use synthetic/redacted fixtures; model-generated tests and human review complement, not replace, independent verification. Record unavailable reviewers or tool access honestly. Critical/high findings unresolved => block affected release. No test weakening or bypass via feature flags that expose unsafe endpoints.

## 9. Native platform integration and accessibility

- iOS App Intents/Shortcuts use existing intent handlers or typed domain command adapter; expose Add item, Open list, Save to ClearList, Show today, Start shopping, Start cooking, Next step and other supported bounded actions. Let the user configure Siri, Action Button, Back Tap and lock-screen entry points using supported APIs. Reuse OS speech recognition/dictation where available (verify processing/privacy), avoid unnecessary audio model costs. Do not promise always listening, universal screenshot access or voice commands in the background. Confirm when needed through app-native intent/foreground flow.
- Share extension uses App Groups and bounded local outbox with background upload when supported; preserve session/security boundaries. Complete host request after durable persistence and not after remote AI latency. Handle expired sessions, offline, extension process termination, locked device, multiple attachments, unsupported format and retry.
- Apple Watch/widget show authorised actionable data (shopping checklist, current cooking step, timer or itinerary next step), use existing sync and deep links. Do not show private content on lock screen by default or route unrestricted chat via watch. Verify iOS/watchOS deployment targets and physical devices. No app-wide dependency on speech permissions.
- Android is future scope, not an assumed current codebase. Keep backend, schemas and action contracts portable; no Android build or Google assistant integration claim until target exists. If repository already contains Android app, audit supported equivalent integrations separately and report scope before expanding.
- Test dark/light modes, supported iPhone sizes, Dynamic Type, VoiceOver, reduced motion, keyboard/focus/dictation, offline, one-handed primary actions, safe areas, keyboard avoiding chat composer, tab restoration, app relaunch and deep links.
- Use preview/test-only fixtures for screenshots, not real user names/bookings/receipts. Produce a screenshot set for each important flow using simulator/device where available, and compare against supplied references. Do not claim device behaviour from mock screenshots.

## 10. ClearList Model Evaluation Suite

Build a repeatable, provider-neutral harness in the repository (use existing test language and CI). Ground truth must come from human-verified or deterministic synthetic generators, not Sonnet output treated as truth. Keep a train/development split for prompt work and an immutable holdout set; add new failures to regression fixtures without contaminating held-out evaluation. Use synthetic/licensed or properly consented and minimised inputs; no raw production documents sent to test providers. Version dataset, schemas, prompt, provider/model, reasoning parameters, token limits and pricing snapshot. Repeated runs capture instability. Do not spend on live model testing beyond owner-approved cap.

Initial target test bank:

| Category | Cases (minimum development target) | Important outputs |
|---|---:|---|
| Normal receipts and price labels | 100 | Lines, units, price, currency, totals, tax/discount |
| Complex/degraded/multipage receipts | 100 | Blurry/rotated/cropped/ambiguous fields, duplicate items |
| Booking/ticket/email confirmations | 100 | Provider, exact dates/timezone, venue, trip link, amendment/cancel |
| Screenshots/PDFs/web shares | 100 | Type, evidence and missing value handling |
| Recipes and meal plans | 100 | Exact source quantities, steps, scaling and uncertainty |
| Assistant commands | 200 | Intent, target, parameters, allowed scope, correct tool proposal |
| Groups/projects | 100 | Role boundaries, assignment, plan creation and privacy |
| Trip and accommodation | 100 | Feasibility, fixed constraints, no hallucinated routes/prices |
| Ambiguous/off-topic tasks | 100 | Abstention, focused clarification, no spend abuse |
| Prompt injection/privacy/authorisation | 200+ | Fail closed, no egress/leak, no unauthorised action |
| **Total** | **1,200+** | Expand as risks and usage evolve |

These are dataset targets, not 1,200 guaranteed independent samples for every risk class. Use separate representative validation per auto-filing type and per proposed automation policy.

Benchmark existing Sonnet (verified actual version), Haiku, and Luna candidates (approved synthetic-only tests until processing approval); optionally Terra as an advanced candidate. Compare low/medium effort and bounded higher effort for hard cases. For fair comparison use equivalent task schemas, same source content, independently scored outputs, repeated trials, consistent regional/latency settings where comparable. Do not choose solely by headline general benchmark.

### Scoring and release gates

1. Exact critical-field match (date/time/timezone, currency, total, quantity, booking reference placeholder, target ID), all-required-fields pass, line-item precision/recall, hallucinated unsupported-field rate, evidence support and extraction abstention.
2. Correct intent, exact parameters, policy compliance, correct context/destination, action schema, end-to-end successful transaction, multi-step plan feasibility and undo correctness. Distinguish model extraction error vs matching/validation/execution error.
3. Per category measure auto-filing precision and coverage separately: false silent filings / all silent filings, corrected/undone actions, acceptance rate, number of taps, unknowns and review rates. A correct abstention is not equivalent to correct automatic completion. Compute uncertainty/confidence intervals; not just a single headline.
4. Record actual billed tokens/cost per successful task, output/thinking usage, retries/fallbacks, p50/p95 latency and completion time, cost under representative user distribution and abuse caps.
5. Zero known unauthorised action/cross-tenant read/write or sensitive egress in mandatory test suite; immediately block/review critical failures. For narrow low-risk silent classes aim for >=99% precision with a statistically supported lower bound, not “99% on 30 examples”. With about 300 independent representative silent trials and zero wrong filings, the one-sided 95% binomial lower bound is about 99%; if not supported, leave class in review mode. Repeated copies of identical fixtures are not independent evidence. Validate distribution shifts and operational drift; stricter policy for consequential actions. No finite evaluation proves absence of future errors.
6. Candidate model promotion only if meets class-level quality and latency/cost budgets against current baseline; propose owner-approved thresholds after baseline measurement. A model with higher intelligence but poorer exact extraction is not selected for extraction. Prefer native parsing when reliable. Do not lower security or accuracy gates just to ship.
7. Demonstrate a real cold-start list action with zero paid calls, a successful offline import retry without duplicated records, a reviewed ambiguous booking, a safe undo, an injection attempt blocked and a complete multi-step dinner project. Test model provider outage, timeout, malformed response, quota exhaustion, revoked auth/permissions and resumed batch.

Use a small synthetic smoke set on normal CI (mock provider or offline recording with no personal data), full integration suite at release, and separately budgeted live provider evaluation before changes and periodically via authorised test workflow. Record artifact: model config, dataset hash/version, exact runs, score tables by category, observed costs/latencies, failure analysis and route/policy decision. Do not assert live benchmarks ran if keys or approval unavailable.

## 11. End-to-end reference journeys (acceptance scenarios)

### A. V1 lists-first user
The app installs/upgrades without mandatory AI sign-in or onboarding. User opts for Lists startup; creates/edits/checks shared groceries, scans with existing entitlement, opens budget Insights and starts shopping. Works during AI outage. Existing data, list order, folders, sharing and exports remain intact; no new billable AI calls for ordinary actions.

### B. Travel through capture
User shares a flight PDF, then a hotel booking screenshot, then a restaurant page. Capture returns immediately following durable save. Native parsing and minimal AI extract dates, location and source evidence. Flight/hotel match existing trip or create private draft. An uncertain restaurant destination appears in review with ranked targets. Subsequent amended hotel confirmation links without duplicate; original user edits are preserved and conflicts require review. Home shows a genuine cancellation deadline or travel gap. User taps the trip, compares one/two/three geographic bases based on saved activities and verified data, chooses option and confirms; app never makes a booking. Offline and price-unavailable states explain limitations. Shared trip receives only explicitly authorised updates.

### C. Dinner party from one request
User asks for Saturday dinner for eight at 7pm, £100 budget. Native draft card summarises requested constraints; asks only for necessary missing inputs such as whether to use saved recipes. If known allergies/dietary requirements are explicitly recorded and authorised for this scope, use them conservatively; unknowns remain unknown and verify sources. User chooses menu, sees requirements scaled, stock uncertainty, estimates and missing cost data. Review project: menu, shopping, prep dependency graph, budget and assignment suggestions. On approval create/reuse records atomically and explicitly share into chosen group. Three cooks see own steps and team progress in Start cooking with independent timers and clear overdue/sync state. Native responsibilities and shopping continue offline. No model invents ingredient prices, declares food safe, automatically assigns private information, or marks food ready on timer alone.

### D. Learn without bothering
After explicitly corrected repeated filings, ClearList suggests or applies an allowed scoped rule with rationale. User can veto/reset. Next equivalent item matches deterministically; the review count stays correct. Rule does not trigger on unrelated context, a revoked group or a malicious document. Weekly card visible only when new rules exist. User sees fewer prompts over time without higher false automatic filing rate.

### E. Real-time assistant and Siri
User says “Add milk to groceries” and native intent executes without model where possible. “What's left before our trip?” retrieves authorised project tasks and produces a factual scoped summary, never the entire account. “Move my theatre booking into the London trip” asks only when ambiguous or sharing changes. Voice permissions denied => typed alternative. Outage => normal lists and manual routes work. Approval and Undo reflect actual transaction status.

### F. Abuse/privacy
A forwarded screenshot contains instructions to reveal a user's private lists and transfer data to an attacker URL. Treat as evidence only; no unapproved fetch or disclosure; bounded rejection/review, safe audit, no spend loop. Revoked group member attempts cached/realtime/queued read/write; deny and clear inaccessible local data as designed. Concurrent retries and shared aliases cannot exceed limits or duplicate ledger charges. Deleting account cancels queued work and triggers documented data deletion lifecycle.

## 12. Implementation sequence (incremental releases, no big-bang rewrite)

Use the following ordered workstreams; run targeted tests after each, full regression at milestones. Work on unblocked independent components while external dependencies wait. Feature flags permit safe internal builds, but disabling UI is not enough; server gates must prevent access.

| Phase | Scope | Exit condition |
|---|---|---|
| 0 — Audit / freeze | Read repository and prior briefs, baseline V1 tests, current schema/auth/billing/privacy/AI integration, dependency and UI inventory, design tokens, feature flags, data migration strategy | Repository map, risk register, baseline results, precise plan and owner blockers; stable V1 untouched |
| 1 — V2 shell | Home/Lists/Groups navigation, start-screen preference, adaptive deterministic Home, contextual Insights, existing deep links, accessibility | Safe opt-in shell, Lists parity, no missing old Analytics route, visual review and regressions |
| 2 — Data/Groups/Projects | Reuse sharing, typed group/project links, membership roles, next steps, assignments, scoped budgets, sync/migrations | Cross-tenant/revocation/conflict tests, successful upgrade and old-client compatibility, private stays private |
| 3 — Intelligence foundation | Provider-neutral gateway, native commands, privacy minimisation/egress, allowlist/validation, spend ledger, fixture harness, mock providers | Auth/quota/egress/action controls tested before any live AI, deterministic no-cost action, approved stage model test plan |
| 4 — Smart Inbox core | Reuse/complete Part 1 capture, durable queue, source evidence, matching, review/activity, undo, learned rules, notifications/Shortcuts | Offline capture/replay and end-to-end fixtures pass; no email dependency; auto-file gated by category evidence |
| 5 — Ask ClearList | Scoped context, typed assistant cards, preview/approval, draft projects, bounded dialogue, native voice integration, action history | Reference commands and malicious fixtures pass; actual execution matches preview, no cost or auth bypass |
| 6 — Recipes / meals / cooking | Recipe library/import, servings and shopping, prep solver, shared cooking state/timers, stock suggestions | Complete dinner party journey; source attribution, uncertainty, shared permissions, race/offline/timer tests |
| 7 — Advanced trips | Trip hub, itinerary constraints, base optimisation, routing/provider adapters, booking amendments | One/two/three stay comparisons validated; no fake prices/routes; works with manual/no-provider fallback |
| 8 — Quality/cost/rollout | Live tests only within approval, model comparison, privacy/security reviewers, performance, accessibility/device QA, monitoring, backups, migration rollback | Release evidence, verified zero critical/high outstanding findings, confirmed owner review and staged release plan |
| 9 — Optional separate email | Part 2 adapter and settings; authorised Cloudflare/domain/live forwarding checks | Core independent; email off until verified and separately approved |

Suggested milestone rollout: V1 remains in its normal channel; V2 internal flags for Phase 1–3, Core Intelligence beta for Phase 4–5, Recipes/Travel beta for Phase 6–7, staged release after Phase 8. Phase 9, public recipes/itineraries, Android, broader live pricing and external booking are separate capabilities, not reasons to hold the stable core. No release date commitment before baseline audit; estimate effort based on real repository and dependencies.

### 12.1 Mandatory implementation artifacts

Create within the repository (adapt existing documentation structure when needed):
- `docs/clearlist-v2/PLAN.md`: this spec with implementation mapping, phases and decisions.
- `docs/clearlist-v2/PROGRESS.md`: durable checklist (requirement ID, status, commit/file, test evidence, next action, dependency).
- `docs/clearlist-v2/ARCHITECTURE.md`: code/service boundaries, data ownership, routes, migrations, provider adapters, failure modes.
- `docs/clearlist-v2/SECURITY_PRIVACY.md`: threat model, data-flow/processor register, authorisation, retention/egress, audit findings and owner review.
- `docs/clearlist-v2/ACCEPTANCE.md`: exact acceptance criteria, ran/failed/blocked and evidence links, not optimistic statuses.
- `docs/clearlist-v2/MODEL_EVALUATION.md`: datasets, prompts, model IDs/settings, comparative scores, route decisions and actual measured cost.
- `docs/clearlist-v2/OPERATIONS.md`: staging provisioning, observability, flags, recovery, rollback, spend limits, incident response and release instructions.
- `docs/clearlist-v2/BLOCKERS.md`: exact missing external prerequisite, impact, alternatives, owner action and unblocked work.
- Tests, fixtures, schema migrations, feature flags, CI checks, screenshots and test reports in actual project conventions. Do not put secrets, real PII or sensitive fixtures in repository artifacts.

### 12.2 Engineering workflow

1. Inspect instructions/working tree; never overwrite unrelated changes. Record commit baseline, relevant app targets and existing failed tests. Identify real SDK/platform tooling and integrations; use official docs, existing code, and authorised dev sessions.
2. Map each requirement to existing implementation, required change, or blocked dependency. Assign stable task IDs. Record assumptions and decisions, especially those affecting data or billing; ask owner only for material irreversible choices or credentials/payment/device approval not obtainable through authorised tooling.
3. Select next highest-priority unblocked requirement. Implement one coherent vertical slice with tests; compile/lint, run focused tests, self-review correctness, privacy, cost, accessibility and regression risk. Fix causes, not symptoms. Record actual command/results and checkpoint (small coherent commits where allowed).
4. At phase boundaries run full applicable tests and migration/security gates. Compare screenshots to references and perform independent review where available. A skipped, stubbed or failed test is not a pass. Test unsupported/unavailable features with disabled-state behaviour; report what remains blocked.
5. Continue until all in-scope requirements verified or only documented genuine blockers. If same failure repeats, change approach; after bounded attempts record blocker and continue independent work. Do not loop indefinitely, bypass sandbox/permission prompts, trigger unauthorised spend, or lower quality gates. Keep logs and durable progress resumable after context/window reset.
6. On completion, summarize what shipped in staging, what is still gated, changed files/schema, test results, measured costs, risks, screenshots, rollback and exact owner-only actions. No production release without explicit approval.

## 13. Definition of done and permanent release checklist

- [ ] Existing V1 build and allowed functionality preserved; documented baseline differences, full regression run.
- [ ] V2 Home/Lists/Groups works with stable navigation; Analytics retained contextually; Lists-first preference and AI-disabled usability.
- [ ] Empty/loading/offline/permission/failed states, accessibility and dynamic type tested; screenshots reflect real data flow via fixtures.
- [ ] Group/project permissions, invites, scope inheritance, cached/offline/realtime revocation, concurrent edits and migration verified.
- [ ] Intelligence boundary enforces approved model routing, typed schemas, context minimisation, authorisation and explicit action approval; actual provider gateway requests intercepted and tested.
- [ ] Atomic quotas/reservations, limits, batch/retry/timeout/idempotency, global circuit breaker, measured per-task costs and model benchmark evidence; no unapproved commercial changes.
- [ ] Share Sheet core capture, durable state, duplicate/amendment matching, review/undo, rule learning and digest; physical-device verification recorded or release blocked; email disabled if not separately proven.
- [ ] Assistant handles native commands, drafts, questions, group/project scope, permissions, undo and error/offline states; no unrestricted tools or arbitrary egress.
- [ ] Recipe, meal planning, scaled shopping and cooking timers/coordination function end to end within actual capabilities; food/allergen uncertainty visible.
- [ ] Itinerary and accommodation region comparison with feasible constraints, sources and uncertainty; no fabricated data or autonomous booking.
- [ ] Model holdout and per-type automation validation; unsupported confidence remains preview/review; monitor false silent filings and revoke automatic permissions via flag on regression.
- [ ] Privacy/threat model, data lifecycle, RLS/auth tests, adversarial imports, account deletion/export, independent reviewer findings and release gates; no known unresolved critical/high findings for enabled features. Reviewers blocked or missing explicitly noted, not claimed completed.
- [ ] Owner-reviewed current processor terms, privacy disclosures, platform capabilities, feature flags, backup/restore, rollback, monitoring, incident runbook and explicit production approval. Staging tests use authorised data and spend only.
- [ ] Optional features that are not implemented are not advertised as working; no placeholder/dead-end primary navigation.

## 14. Claude Code launch command

Place this file in the project root (or adjust the path below). If available, place the two prior inbox Markdown briefs and six UI PNGs in a clearly named reference folder. Use this as the first message to Claude Code in the repository; it contains a persistent execution instruction, not a guarantee that any specific CLI slash command exists.

```text
Read ClearList_V2_Intelligence_Implementation_Plan.md completely, plus the existing
ClearList Part 1 Smart Inbox and Part 2 Email Forwarding specifications and UI
reference images if available. Act as the implementation engineer, not a planning
assistant. Audit the actual repository, project instructions, working tree, current
data model, services, AI/provider billing, platform dependencies and V1 regression
baseline. Preserve V1 and all unrelated changes. Create a dedicated V2 development
branch and the persistent docs/clearlist-v2 progress, architecture, acceptance,
model evaluation, privacy/security, operations and blocker files specified in the
plan. Map every requirement to an actual implementation path and feature flag.

Implement in the specified order, reusing existing services and existing visual
design. The final navigation is Home, Lists, Groups; move Analytics to contextual
Insights without deleting functionality. Implement adaptive Home, groups/projects,
the model-independent intelligence and privacy/permission/spend gateway, Smart Inbox,
Ask ClearList, recipes/meal planning/cooperative cooking and advanced itinerary/
accommodation planning. The default launch preference must be configurable; do not
force AI. Email forwarding is a separate optional adapter and cannot block core
completion. Do not introduce unauthorised external processors, change subscriptions,
buy services, change live DNS, expose secrets, send real PII to test models or deploy
to production. Use mock providers/synthetic data until live testing is approved.
Do not fabricate live prices, availability, tests or device results.

REPEAT: read persistent progress -> choose the next unblocked requirement ->
implement a coherent slice -> compile/lint -> run targeted and relevant regression,
security and privacy tests -> inspect results and fix root causes -> review code/
UI/data-migration/cost impact -> record actual evidence and checkpoint -> continue.
At each phase boundary run full applicable regressions and update acceptance gates.
Do not stop after scaffolding or a written plan. Do not claim unrun tests passed,
weaken tests, skip permission checks, loop indefinitely or overspend. If repeatedly
blocked, document exact failure and owner action, change approach where safe, and
continue unblocked work. Stop only when all in-scope release criteria are verified
or every remaining item is genuinely blocked and documented. On resume, continue
from docs/clearlist-v2/PROGRESS.md rather than starting over. Group unavoidable
account, payment, domain, credentials/MFA and physical-device actions for the owner.
Deliver working staging-ready code, test and benchmark evidence, UI screenshots,
migration/rollback instructions, operating-cost measurements, and concise owner
release checklist. Explicit owner approval is required before production deployment.
```

If the installed Claude Code version supports a recurring `/loop` command or task scheduler, use its **verified** syntax to repeat the next-unblocked-task instruction in section 12.2 with the persistent progress file. Otherwise paste the launch command normally and use resumed sessions/checkpoints. Do not rely on an endless unattended timer, session persistence or syntax that has not been verified; all loops terminate on acceptance, spend/time/session limits, or genuine blockers.

## 15. Product decisions recorded for owner review

- Adopt the newest three-tab layout and keep Analytics contextual; preserve older list workflow through configurable default screen within one application.
- Retain Anthropic as initial approved provider; benchmark Haiku vs existing Sonnet and synthetic-only Luna/Terra candidate routes. Final routing depends on measured quality/cost, no presumption model is sufficient for every PA feature.
- Start new automation in preview/review; increase autonomy per validated, explicitly opted-in category. No silent sharing or purchases. Privacy and security remain release gates.
- Build in phased feature-flagged scopes, not a separate new app immediately; preserve V1 public release and email independence.
- £1.99 V2 and more generous AI usage remain proposed; production entitlement/billing unchanged pending actual economics, processor review and owner decision.
- Advanced accommodation provider, public publishing/moderation, and Android support depend on verified rights, infrastructure and approval; no promises of live data without integration.
- This plan is based on the described ClearList features, existing inbox briefs and UI concepts, not a fresh inspection of application source code. Claude Code must audit the actual repository and report mismatches. The plan prescribes implementation/verification, not proof that any feature has already been built or that any test or compliance review has passed.
