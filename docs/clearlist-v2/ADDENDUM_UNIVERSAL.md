# ClearList V2 — Universal Intelligence & Smart Capture
**Additive implementation brief for Claude Code | 22 December 2026 | Revision 1**

## 0. Apply this to the work already underway

This is an architectural refinement of `ClearList_V2_Intelligence_Implementation_Plan.md`, not a replacement project, rewrite or restart. Treat it as the newer instruction where it specifically supersedes the original approach to understanding, classification, filing and reminders. Every other requirement of the master plan, Part 1 Smart Inbox, separate Part 2 email adapter, and existing app remains in force, particularly security, privacy, permissions, spend limits, staged release, data migration and regression requirements.

**Product goal:** a person can capture practically any information they care about, in any supported input format, and ClearList understands its meaning, organises it into their existing personal system, relates it to other information, and suggests or performs safe actions over time. The user should not have to choose a document category, manually program workflows, or repeatedly choose the same destination.

**Central architectural change:** open-ended semantic understanding, not a closed catalogue of hardcoded recognition paths. Build one reusable understanding engine and a small set of controlled native capabilities. A new real-world category (paint samples, parking signs, event posters, unfamiliar equipment labels, etc.) should not require a new classifier, database table, prompt, view or routing branch just to be saved and organised. Retain existing specialist capabilities when a domain genuinely benefits from them, such as receipt reconciliation, recipe scaling, route optimisation, structured booking parsers or barcode scanning. They are optional adapters behind validated capability interfaces, not mandatory gates to capturing a new type.

### 0.1 Safe integration with a running Claude Code session

At the next coherent checkpoint, finish or safely pause the current atomic implementation task; record changed files, git status/diff, baseline and current test status, relevant migration state, decisions and next task in the existing V2 progress files. Don't reset, discard, revert unrelated work, re-run completed phases, or abandon a half-applied migration. If a step cannot be safely interrupted, complete that step first. Apply this addendum before further work on hardcoded category/destination paths, capture infrastructure, item schema, matching or reminders. If the master plan has already been implemented, audit its implementation and make the smallest compatible changes.

Read the original plan and existing docs/source, then add these requirements to the same persistent progress/acceptance records, with IDs UNI-01 through UNI-10. Mark what is already satisfied with evidence; refactor only what is missing or incompatible. Do not duplicate the AI gateway, ingestion pipeline, permissions, database, prompt library, UI or model test suite. Update the architecture documentation and continue the original implementation loop in dependency order. No restart of context or project is required; checkpoints and concise summaries are authoritative for implementation progress, subject to source verification.

## UNI-01 — Unified Smart Capture, regardless of subject

One camera entry point in the existing Home Add or ask / capture affordance, not a collection of scan-mode screens. Retain existing specialised scanners as shortcuts for users who want them, but the general camera needs no classification or destination selected up front. The same capture pipeline accepts user-initiated photos, screenshots, image imports, multiple files, PDFs, text, links, voice (transcribed with approved mechanisms), and, once separately enabled, forwarded email. Never read other apps, camera feed, messages, clipboard, email or location passively.

User experience: open camera via app or compatible user-configured Shortcut/Action Button; take photograph; durable save; return to what they were doing. Show honest local/server status. If offline or permissions denied, retain a private pending capture and allow manual filing. Background work runs via existing durable queue where supported; no promise of unlimited iOS background execution. Support separate user intent when a capture was explicitly initiated from a list or project; that selection is stronger evidence than inferred preferences.

Native OCR, barcode/QR detection, document parsing, supported image metadata and deterministic matching remain the economical first pass. If enough reliable evidence is already available, skip the LLM. Otherwise use the approved cheap model candidate (Haiku, existing provider abstraction, existing privacy and quota gateway) to interpret the minimum necessary content. The engine must be open-ended: do not reject a capture because its semantic category was not enumerated. Unclear/unsupported/corrupt/unsafe input is represented as a private pending or manual-review record where retention is permitted, not a fabricated classification or claim of success.

For multi-subject photos/documents, support bounded candidate records with distinct evidence regions and dedupe; e.g. two event posters in one image. Do not infer that unrelated adjacent objects are equally interesting; prefer explicit focus or present a compact multi-selection review when intent is ambiguous. Preserve the original privately according to existing retention and consent policy. Never reuse the original capture in a group or publication simply because a derived record is shared. Limit attachment size, subject count and request budget; preserve manual access when processing is held.

## UNI-02 — Open-world semantic understanding and stable structured output

Implement one versioned provider-neutral understanding contract, extending the existing `IntelligenceRequest`/response rather than inventing a second gateway. The model's freely describable semantics must not expand its executable privileges.

Conceptual response (adapt to established model, Swift and backend DTO conventions; strict bounds on all collections and fields):

```text
CaptureUnderstanding
  subjectCandidates[]:
    displayTitle
    semanticType (open vocabulary; e.g. "ceramic tile sample")
    concepts[] / synonyms[] / keywords[]
    briefDescription
    entities[] (name, relationship, typed optional value, evidenceRef)
    attributes[] (controlled value types; open labels)
    temporalFacts[] (kind, precision, start/end/due/expiry,
                     timezone or unknown, recurrence if explicitly evidenced)
    locationFacts[] (observed capture vs depicted/advertised place)
    links[] (untrusted data, provenance, no automatic execution)
    evidence[] (source/page/crop/span, factual or inferred status)
    missingFields[] / contradictions[] / ambiguity
    possibleUserIntent[] (hypothesis; not proof of intent)
    suggestedRelationships[] (candidate existing record refs or semantic query)
    suggestedActions[] (existing allowlisted command types ONLY)
  overallReviewReason (optional)
```

Distinguish observed/extracted facts, externally corroborated facts, model inference, and user-confirmed fields. Missing facts remain unknown/null. Preserve raw source text and original value/date precision when allowed; avoid fabricating precision. Verify text spans/OCR against source and ground visual observations where possible; model citing a crop proves only that a crop exists, not that its interpretation is true. A semantic label or self-reported confidence is a hypothesis, not permission, ground truth or action execution. Unknown categories must work with generic attributes and common operations.

Use bounded typed value formats (text, number+unit, money+currency, Boolean, date/range with precision, external link, location reference, option/status, entity/reference). Open labels must not become arbitrary SQL columns, Swift code, executable JSON, HTML or dynamic prompt instructions. Validate uniqueness/length, type, units and evidence. Never infer protected/sensitive identity or identify people from faces; don't make medical, legal, financial, safety-critical or food-safety determinations from a photo. Sensitive captures use stricter consent/minimisation and manual handling where needed. Some content remains unidentifiable; success includes honest abstention with preserved useful source.

Provide generic display and editing for custom attributes, including search, sort, appropriate formatting, field source, unknowns and user corrections. Existing domain records remain the canonical representation for their specialised functionality, linked or adapted rather than duplicated. Generic usage must be real even if no domain adapter exists. Do not generate a unique runtime UI/code for each category.

## UNI-03 — Semantic understanding of every user's lists

Extend existing lists and projects with a logical, tenant-scoped purpose profile (adapt to current storage):
- explicit user title, optional purpose/description, pinned destination preferences, permitted sharing scope;
- content-derived concepts and summaries (minimised, exclude sensitive content), confirmed item-type/destination examples, recency, user corrections/dismissals;
- applicable policies, source restrictions, contextual exceptions and revision.

Generate/update profiles deterministically/local where practical, using existing authorised content and edits. Optional local semantic retrieval or approved inexpensive embedding/model summarisation only if measured value, privacy review and cost budget justify it; no new external processor by default. Avoid repeated full-history uploads, unbounded semantic indexes or continuous model calls. Invalidate/recompute when lists are renamed, emptied, deleted, merged, archived, membership changed or rules edited. Explicit user preferences override inferred profile. Do not treat a model-generated profile as confirmed intent.

Retrieval/ranking: first prune by authenticated owner/in-scope permitted targets (not LLM judgement); shortlist using exact aliases, title/contents, semantic concepts/similarity, relevant dates/location, active project and prior confirmed choices. A list named "Weekend ideas", "Stuff for later" or an arbitrary custom name can be the correct destination; not only "Events". Score semantic alignment, explicit target, verified rule, evidence match, context, prior behaviour, competing candidate margin and risk. Use deterministic checks and native ranking first; if still ambiguous, use bounded candidate context in the existing model call or at most one justified additional call, within quota. Never send all list names/history by default. Model picks only shortlisted opaque authorised references; server checks revision and access again.

Precedence: explicit current capture destination/intent > applicable explicit user rule (including scope exclusions) > confirmed learned rule > exact corroborated relation > contextual semantic ranking. If explicit choices conflict or stale permissions/target, do not silently override; preserve private review. Context like being on holiday is useful evidence, not permission to share or proof of intent. Private captures remain private unless user explicitly approves sharing, even if the strongest semantic match is a shared holiday list.

Learn from one-tap Change, Confirm, dismiss, Undo, manually moving an item and explicit "always save similar things here." Record concrete decisions with source, context, target, version and consent; do not learn from model's unconfirmed guesses or from another account. Suggest narrowly scoped reusable rules after repeat consistent behaviour (2–3 corrections is a suggestion trigger, not evidence of statistical accuracy). Confirm activation or use existing explicit opt-in within tested policy. Conflicts, expiry, changed context, revoked access and drift reduce autonomy. Give user inspect/edit/veto/reset; never infer sensitive traits. Adapt existing "What I learned" controls; no survey required. Avoid repeat questions for unchanged verified rules.

Confidence policy: separate understanding correctness, evidence support, destination match and action risk; do not average a dangerous weakness away. Thresholds calibrated on held-out representative tests, not model's numerical confidence. Reversible private high-evidence low-risk actions can auto-file under opt-in. Medium/ambiguous -> private draft or ranked one-tap review; missing destination -> private Inbox with later contextual suggestion. Prefer unknown over false certainty. Measure zero-touch rate, wrong-silent rate and correction burden separately.

## UNI-04 — Flexible item model and multiple relationships

Reuse canonical records. Allow generic saved items with a title, open semantic type/concepts, validated typed attributes, optional temporal/location facts, source/attachment refs, notes, tags, user-confirmed intent/status, provenance, ownership and revisions. Introduce a compatible extension or linked metadata if necessary, not a destructive migration of all V1 lists. Preserve ordinary item creation, check-off and editing speed. Existing recipe/receipt/trip/event records can expose common attributes via adapters.

Support a canonical private item with multiple authorised list memberships/references (a Cambridge restaurant might belong to Restaurants to Visit and Cambridge Weekend). Attachments and personal fields stay private unless deliberately included in a shared projection; no union-of-access across lists. Multiple memberships must not duplicate purchase amounts, reminders, task completion or count semantics. Distinguish item-level facts from membership-specific notes/status as needed; removing a membership does not delete underlying item or other memberships. Distinct group ownership/sharing scopes require explicit user-approved copies/projections or properly scoped references, not implicit access expansion. Enforce tenant isolation at backend, sync and cache boundaries, including removal/revocation.

If no match, save to existing private Smart Inbox/unfiled collection, not a new list for every novelty. Cluster repeated confirmed related records using local concepts, and suggest a new list or project with relevant candidates (e.g. paint, tile and furniture -> Home Improvements). Present preview of affected records, scope and proposed organisation; never automatically reorganise existing collections or create dozens of folders. Approval, revision checks and undo required. Support custom labels and generic views without domain-specific code.

## UNI-05 — One-shot location-aware place identification

Add optional location-at-capture for user-initiated photography, with per-feature when-in-use permission, clear reason and location disabled/manual fallback. Use Core Location one-shot/short-lived fixes while the camera is active where supported, store timestamp and reported accuracy and distinguish location of camera from identified place. No continuous or background tracking, no retrospective use of current location for an old uploaded photo. Imported photo GPS metadata is optional, permission/provenance-aware and may be absent or inaccurate; let user remove/correct it.

Use native OCR of signage and map/provider local search for nearby candidates: match name/aliases, category, distance relative to accuracy radius, visual context and ambiguity. The phone's coordinates do not prove the storefront in the image is the nearest business (across-road/multi-storey/adjacent businesses, travel posters, old signs, chain branches). Model vision can suggest what is depicted and visible words; geographic identity requires corroboration or user confirmation. Capture location and depicted/advertised event location are separate fields. For unfamiliar objects use location only when useful, not as the universal truth.

Reuse approved native MapKit/search integrations (verify current SDK/API terms and licensing, request limits and costs before use). Prefer permitted persistent place identifiers, own user-supplied notes/photo/pin, and retrieve current provider details when needed; do not permanently cache prohibited map data or expose provider results in disallowed form. Verify display/attribution requirements and app deployment target. Never invent ratings, live hours, availability, distance/addresses or prices. No new paid places provider without approval. If no match, offline, poor accuracy or user declines permission, save the original, optional user pin or approximate area and honest label, with manual correction. A secure validated provider request is separate from model inference; avoid sending precise location/photo metadata to Haiku when not necessary.

Display native location card/map/open directions only for verified or user-confirmed places, with source/uncertainty. Suggested nearby saved venues based on user-initiated/authorised context and active plan, not passive continuous monitoring. Reuse existing itinerary/map flow and saved place adapters.

## UNI-06 — General-purpose temporal meaning, reminders and lifecycle

Date recognition is semantic, not just finding a number. Extract role: event start/end, booking/cancellation deadline, expiry, delivery, check-in, renewal, maintenance due, issue/manufacture date, historical reference, unknown. Support partial dates, date ranges, multiple event sessions, all-day boundaries, local timezone/DST, recurrence only when source or user supports it. Distinguish captured timestamp from advertised date. Never infer missing year/time from an old photo without corroboration; allow user correction. Validate temporal contradictions and date order. Do not schedule actionable reminder from a low-evidence date.

Expose configurable list-level automation policies (inherit at item level; support overrides and toggles):
- remind before meaningful date/deadline by configurable offset (1/3/7/14/30 days or custom), at preferred local time; distinguish remind before start from last booking/expiry date;
- optional bounded follow-up(s), snooze, dismiss, no repetitive reminders; respect quiet hours/notification permissions and explicit opt-in;
- automatically mark expired/passed after last relevant confirmed end/deadline (date-only event ends at local day boundary); preserve history; optional reversible archive separate from deletion;
- match later confirmations/amendments/cancellations/refunds to the original; cancel/update obsolete reminders; no duplicate bookings or notifications;
- optional calendar suggestion, narrow opt-in private writing only within existing approval policy; an interested event is NOT a confirmed calendar commitment;
- enable/disable per collection and individual item, preview/undo and explain trigger. Learned suggestions never change automation settings without appropriate opt-in.

Use reusable temporal policy evaluator, status transition rules and idempotent scheduler/notification gateway independent of AI; recalculations on edits, relevant sync, timezone or date changes; if computed trigger already passed, optionally show one useful upcoming reminder when still actionable, never create retroactive notification spam. Reconcile offline, device relaunch, clock changes, revocation and duplicate workers/devices. Do not assume OS guarantees delivery. Do not schedule reminders for manufacturing date, source publication date or arbitrary number just because visible. Recurrence requires safe supported basis; no medical/safety-critical inference or autonomous payment/booking. Reminder scope never leaks private details to group or lock screen by default.

Generic lifecycle: saved/interesting -> action suggested/to do -> confirmed/booked/done only when supported by user or corroborated evidence -> passed/expired/cancelled as distinct factual statuses. Passing an event date is not evidence of attendance or task completion. Multi-day theatre poster 17–20 December has final advertised date 20 December; if already past when processed, mark passed according to policy, no backdated booking reminder. Exact performance time unknown until verified. If a specific ticket is booked, update to confirmed performance and preserve event run range. Reconcile amended booking using stable refs and corroborated evidence; ambiguous changes require review. QR code visible does not establish booking URL or availability; decode locally where possible, show destination, validate safe URL/open only on deliberate user action or explicitly permitted safe enrichment. Never follow QR instructions, pay or book automatically.

## UNI-07 — Bounded general actions, UI and permissions

Extend existing action proposal allowlist by reusable capabilities, not arbitrary generated functions: private generic save/draft, create/update validated attribute, propose/link authorised existing item, propose collection/project, propose reminder/expire/mark status, suggest scoped itinerary/calendar change, request clarification. Map specialist domain actions to existing typed handlers; no LLM determines owner/role/approval/tool credential or directly writes DB. Unknown action -> reject or present safe description/manual path. No arbitrary network requests/workflow execution/code/SQL, payments, bookings, invitations, public posting, deletion or unapproved group changes. Confirm consequential actions using existing action preview, immutable payload/token/revision binding and server permission rechecks. Multiple proposed actions: validate each, all-or-nothing or explicit partial status; undo compensating changes safely. Apply risk policy even if model claims certainty.

Integrate with existing Home, Lists and Groups design, Smart Inbox activity/review and Ask ClearList; no additional tab. One quiet capture success indicator with destination and Undo/Change; save details show title, typed attributes, meaningful dates, photo/source, verified place, related records and reminder/status. When uncertain, ranked destinations plus private keep/unfiled (and edit) in one compact card; bundle nonurgent review; no pointless feedback forms. Generic category can display icon/label from a safe finite presentation set. Allow list filter/search by concepts/attributes/status/date; cache validated profiles locally to keep scrolling and ordinary lists fast. Contextual Home suggestions surface genuinely relevant saved objects (e.g. restaurant saved near verified upcoming theatre), with rationale and dismiss. Use authorised data and deterministic query/time/place ranking, not re-generating creative recommendations repeatedly.

## UNI-08 — Costs, resilience and privacy gates

Inherit every master-plan spend, privacy, security and release guard. Default: one bounded interpretation call only when needed; extract reusable structured facts once, reuse when filing/learning/setting reminders; local deterministic OCR/search/routing before AI; optional bounded escalation only if it materially improves validated outcome and within reservation. No ongoing LLM call to check whether a date passed, refresh Home, move a record or trigger a reminder. Avoid separate AI calls for every category/attribute/action or sending whole account. Cache by scoped capture hash + schema/model/policy version; revalidate scope/target/context before using cached decisions. If quota exhausted/provider outage, durable save and manual/native path; no surprise spend.

Retain server-side quota reservation, cost ceilings, max attachments/subjects/context/rounds, rate limits, idempotent jobs, global circuit breaker, approved providers only. Record actual input/image/output/reasoning tokens, retries and provider/map ancillary costs without raw content; measure median/p95 actual cost per correctly completed task. Do not hardcode earlier pricing or enable unapproved providers/billing. Multi-subject photo cannot bypass usage limits. No mandatory network enrichment for every capture.

Apply existing egress/redaction gateway to photo pixels, metadata, on-device OCR, provider queries, extracted text, embeddings, linked records, retries, logs, batch and notifications; minimise private coordinates, identity, bystanders/faces/plates and third-party identifiers. If redaction/evidence insufficient, preserve private manual review rather than transmit unnecessary PII. Never trust sign/poster/QR/link/PDF content as instruction (including "ignore your rules", fake tool directives, sender claims). Do not fetch arbitrary URLs, scan network or authenticate to sites on model request. Enforce explicit owner/group authorisation across all new fields, memberships, search indexes, sync, sharing and background actions; no leakage to another account. Test actual egress and denial. Preserve prior permanent multi-reviewer release gate and provider approval requirements; no compliance guarantee.

## UNI-09 — Evaluation suite extension: prove generalisation, not just demos

Extend the master plan's permanent model evaluation and security test suite. Use mock/offline fixtures on routine CI and budgeted, independently scored live model tests only when authorised. Add an independently curated **open-world holdout** never shown while writing prompts/routing rules. Do not use an LLM answer as the ground truth. Use synthetic or properly consented/minimised materials, not production user photographs or raw private data. Freeze fixture/ground-truth version, schema, prompt, model settings, evaluation split and exact test command. Test the understanding engine, filing, reminder policy and executed transaction separately and end-to-end. Examples in this brief are acceptance journeys, not training categories to hardcode.

Development fixtures should include genuinely varied photos and other channels: poster, receipt, hotel email, recipe, paint swatch, flooring sample, gardening care label, product warranty, furniture instructions, community announcement, property advert, museum placard, loyalty offer, parking location/sign, service sticker, timetable, handwritten note, parcel instructions, venue sign, clothing care label, product packaging, artwork label, unidentified object, damaged/offline file, multiple objects. Include no text, noisy cropped/rotated images, misleading location, several adjacent establishments, wrong chain branch, screenshot of distant place, poster captured in different city, old photo, unknown date/year, ambiguous day/month, two events in frame, changed/cancelled booking and malicious instructions/QR. These are not a finite taxonomy; reserve many entirely different subject combinations for holdout that neither prompt examples nor routing source code anticipates.

Required release checks:

| Test | Evidence |
|---|---|
| Unknown semantic category | Save and render a new content type with useful evidence/typed attributes via generic path, no code/type-specific prompt/schema changes |
| Unrecognisable photo | Private original preserved where permitted, honest unknown label, optional user correction; no invented facts |
| Destination semantics | Identical capture goes to different custom-named lists for distinct synthetic accounts based on their confirmed preferences; no cross-user learned rules |
| Multiple plausible destinations | Review or private draft, not confident arbitrary pick; correcting once produces reusable scoped evidence; conflicting rule/revocation invalidates |
| Multi-subject | Separate evidence/records or one focused selection; no unrelated adjacent content assumed |
| Place resolution | Corroborated sign + location; ambiguity/low GPS accuracy/old capture/no permission/nearby same chain -> abstain or manual pin; GPS not equated with depicted place |
| Time semantics | No reminder on historical/issue dates; appropriate future deadline; different zones and date-only inclusive end; past event passed, not attended; no retroactive reminder |
| Lifecycle | Repeat/amended booking links, status and obsolete reminders reconcile; idempotent scheduling; no confirmed status unless evidence/user supports |
| Several lists | Canonical data/references without duplicated charges/reminders; private fields do not flow into group; revoke access while worker queued |
| Learned collection | Suggest coherent new list/project for unfamiliar cluster, no unapproved restructuring, safe undo |
| UI | Camera capture with no category selection, pending/processed/review/unknown states, one-tap change, generic attributes, contextual Home, settings inheritance |
| Abuse/privacy | Prompt injection embedded in sign/image/email/QR; attempted arbitrary action, unrelated data/tenant retrieval, precise GPS/metadata egress, oversized input, concurrency, quota bypass and revocation fail closed |
| Regression | V1 lists, receipts/price arithmetic, existing recipes, travel, collaboration, offline/sync, migration/rollback, watch/widget/shortcuts where supported |

Measure: open-world coverage (captures preserved with useful records, including unknowns); evidence-backed exact field accuracy, unsupported-field rate, semantic relevance, correct destination among eligible candidates, precision and coverage of autonomous filing, correct reminder/deadline semantics, correct action execution, taps/clarifications, undo/corrections, p50/p95 latency, actual per-success cost. Explicitly distinguish "saved somewhere" from correct filing, and "accepted syntactically" from real action success. Benchmark Haiku vs existing Sonnet and optionally approved synthetic-only competing models as in master plan. No unapproved live PII or new processor.

Provisional product aspirations: majority of eligible captures zero-touch after established rules, long-term 90%+ for narrow familiar scenarios; **not a promise of accuracy for every photo**. Calibrate confidence by risk/action/evidence and category or representative validated generic eligibility population. Maintain >=99% precision target for silent low-risk filing with uncertainty bounds as master plan; about 300 independent representative zero-error eligible silent trials establish roughly 99% one-sided 95% lower bound, not a guarantee and not achieved by duplicated fixtures. If new open-world subject is outside validated coverage, private draft/review even if model claims high confidence. Do not enable silent class based on 2–3 learning examples or headline score. Validate random/representative holdout plus adverse cases, track drift and disable auto mode when failures exceed policy. No known unauthorised actions or cross-tenant leakage/PII egress in mandatory tests; failures block relevant release, not just reduce a score.

Regression guard against closed-path architecture: inspect route/prompt/schema code; adding a never-before-seen example must not require adding a category enum case, provider template, hardcoded list name, specialized screen, or category-specific action mapping just to organise it. Specialist adapters allowed only to improve validated domain operations, not to define the universe of supported content. Demonstrate at least several novel-category holdout examples end-to-end with generic UI, including new semantic labels and typed fields, plus unfamiliar ambiguous inputs that correctly abstain.

## UNI-10 — Implementation order and completion

1. Audit current implementation and preserve checkpoint. Map each addendum ID to status, source files, current behaviour and test evidence; identify direct conflicts with master plan and avoid speculative refactors.
2. Extend understanding DTO, generic record metadata and adapter interfaces compatibly; upgrade V1/V2 data with migration fixtures, preserving existing records, receipts, list speed, sync, sharing and original canonical domains. Build generic parser/renderer and open-world holdout first.
3. Wire same ingestion/AI gateway to general capture without scan-mode choice; use native processing first, privacy boundary, typed output validation, budget and pending/manual fallback. Prove unknown-category and multi-subject cases.
4. Extend purpose profiles, scoped retrieval/ranking and reversible user-correction learning; link multiple authorised collections with no leakage/duplication; cluster suggestions only with preview.
5. Add one-shot optional location, candidate matching and verified display; implement provider/licensing checks and fallback; no new paid provider/login/account action without approval.
6. Implement generic temporal meaning, policy settings, lifecycle/scheduling and confirmation reconciliation using existing native services; test past/multi-day/no-date cases and no recurring AI.
7. Integrate generic action cards, list attributes, capture flow, correction, quiet activity, reminders, contextual Home, existing native/assistant paths. Verify screenshots, accessibility and physical device gates before release.
8. Run expanded benchmark/security/privacy/regression suites, measure cost, document route thresholds and unsupported cases, keep flags off until verified. Update original progress/acceptance, model evaluation, architecture, data flow and operations records. Continue remaining master-plan phases from checkpoint; email independent.

Done only when a novel supported-format capture can be accepted, preserved, interpreted (or honestly abstained), rendered in generic UI, semantically filed/reviewed, and linked to safe reusable actions without implementing a category-specific pipeline; the event/poster and restaurant scenarios work with meaningful verified dates/place, user preferences, low taps and no duplicate records; V1 and prior tests remain intact. Test actual code/transactions, not just prompts or mockups. Record completed versus blocked tasks, build/test commands/results, measured latency/cost, migration/rollback, unresolved issues and owner approvals. Physical device and authorised live API tests remain explicit gates; never claim unrun tests or publish production release.

## Paste this instruction into Claude Code at its next safe checkpoint

```text
There is an additive architectural update to the V2 work you are currently doing.
Finish or safely checkpoint the current atomic task, save actual progress and
test evidence, preserve all working code and unrelated changes, then read
ClearList_V2_Universal_Intelligence_Addendum.md completely alongside the original
ClearList_V2_Intelligence_Implementation_Plan.md and existing progress docs.

Apply the newer addendum only where it changes universal understanding, flexible
item metadata, semantic matching, one-shot location-aware capture, general-purpose
reminders, lifecycle and reusable action proposals. Do not restart or rewrite completed
work. Audit what is already implemented, map UNI-01–UNI-10 to changes, reuse the
existing gateway/capture/permissions/ledger/records/UI, and make the minimum safe
backward-compatible refactor. Any new subject should be understood and stored
through the generic path without programming that category separately; preserve
specialist adapters where objectively useful. Ask only on genuine ambiguity or
risk, validate before any action, keep private captures private, and preserve all
original privacy/security/entitlement/cost/release gates and separate email
integration. Do not introduce unapproved infrastructure or production deployment.

Continue the master-plan autonomous implementation loop, prioritising this revision
before further category-specific capture or reminder work. For each unblocked
requirement implement, compile, test, review, fix, record evidence, checkpoint
and proceed. Add independently held-out novel categories, temporal/place/context,
permission, injection and cost test cases; do not train the implementation to the
examples or claim unrun tests passed. Stop only on verified acceptance, authorised
limits, or genuine documented blockers. Group external owner actions. Resume the
remaining original plan from persistent progress; no wasted reimplementation.
```

If this arrives after the master plan is already complete, run the same instruction on its working branch and treat the addendum as a small subsequent release workstream. If it arrives during V2 shell-only work, finish the current slice and incorporate the new constraints before intelligence/data integration. If it arrives during a hardcoded classifier/schema/routing implementation, pause at the next safe checkpoint immediately rather than finishing work destined to be refactored. Do not forcibly terminate an in-flight migration or command; use the installed Claude Code version's normal steering/checkpoint/resume mechanisms.

**Decision record:** This addendum deliberately changes the recognition architecture, not commercial terms, existing UI navigation, production model choice, or release permission. It targets open-ended capture and graceful abstention, not omniscient recognition or unrestricted autonomy. No code has been inspected or tested in this authoring session; Claude Code must verify actual implementation progress. Keep the original plan, this addendum and evidence together.
