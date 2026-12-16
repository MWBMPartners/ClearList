# Shared AI trip itineraries and trip admins

Date: 16 December 2026. Status: implementation plan; no feature implementation or deployment.

## 1. Outcome and agreed scope

A trip has a small sparkle action, labelled “Suggest itinerary”. An authorised host/admin chooses the days to plan, consents to sharing relevant trip data with Anthropic, answers a short checkbox-based questionnaire, and receives proposed activities inside the correct stops and days. Every trip member sees these proposals. Hosts/admins can accept, edit, discard, or open voting; members can vote, and hosts/admins make the final decision.

Agreed requirements:

- Multiple hosts/admins are allowed. Only hosts/admins can use AI generation, including the questionnaire, regeneration and AI-assisted replacements.
- The creator starts with control. Control can be delegated or handed over from a logical place in the trip.
- This is a guided flow, without a chat interface or general free-text preference box.
- Consent offers Allow once, Always allow for this trip, and Cancel, before any trip data goes to AI.
- Suggestions are shared with all current trip members and remain visibly unconfirmed until accepted.
- Existing plans stay fixed. Proposed activities must account for dates, local time zones, places, travel, and duplicates.
- Transport preferences include own/rental car, taxis and walking; public transport and combinations are also supported.
- Voting is optional and advisory. A vote never automatically confirms a plan.
- Implement equivalent behaviour in iOS and Android with a common backend contract.

The sections below specify recommended implementation choices. Subscription packaging, exact generation allowances and the live places/opening-hours provider still require product/provider decisions; they do not change the agreed flow.

## 2. Permissions and terminology

Use “Trip admin” for the shared management role. The creator initially appears as “Owner · Admin”. Multiple admins have equal AI planning powers. Keep one transferable underlying owner for the existing trip tree and account lifecycle; an admin is not tied to one device.

| Capability | Owner | Trip admin | Editor | Viewer |
|---|---|---|---|---|
| View shared suggestions and poll results | Yes | Yes | Yes | Yes |
| Cast/change/remove own vote | Yes | Yes | Yes | Yes |
| Consent and generate/regenerate with AI | Yes | Yes | No | No |
| Edit, confirm, discard or restore an AI draft | Yes | Yes | No | No |
| Open/close a suggestion poll | Yes | Yes | No | No |
| Add an admin or remove another delegated admin | Yes | Yes | No | No |
| Remove/demote the owner, transfer ownership, delete/stop sharing the trip | Owner only | No | No | No |
| Edit ordinary confirmed plans | Existing owner/editor permissions; admin promotion requires editor access | | | |

Recommended delegation policy: admins can appoint other admins and remove delegated admins, but cannot remove or demote the owner. Show these powers before promotion. Record role changes in the trip's activity history. The owner can always revoke delegated admin access.

Entry point: Trip → People & permissions, extending the existing sharing/member-management sheet. Each eligible member has “Make trip admin” / “Remove admin”. Promoting a viewer explicitly promotes their base membership to editor in the same transaction. Revoking admin leaves editor access unless a separate permission change is chosen. An editor-to-viewer downgrade also revokes admin in that transaction.

The owner also has “Transfer ownership” on an existing member. Its confirmation identifies the recipient and says the previous owner will remain an admin; they can subsequently step down or leave. Transfer is online and atomic across the trip tree and all ownership-dependent records. It must preserve plans, members, suggestions, polls and votes. Never infer a safe transfer from changing a single `user_id`.

The owner cannot leave without a transfer or the existing explicit delete/stop-sharing flow. Account deletion must not silently pick a new owner: integrate the existing deletion workflow, warning of its consequences and offering transfer first. Admins do not bypass existing owner-only tree shaping or unrelated billing powers in this feature.

## 3. User journey

1. Show the sparkle generation action only to current owner/admin accounts. All members can open the shared suggestions and voting views. Direct API calls by other roles are rejected too.
2. Select Whole trip, This stop or Selected days. Default to filling gaps around fixed plans. Collect missing destinations/dates through ordinary structured trip controls.
3. Show the consent sheet before the questionnaire request. Display the exact planning-data preview and identify Anthropic and the mapping providers receiving locations.
4. Generate destination-relevant interest options, using an app-owned question schema and controlled category identifiers. Present one short form: interests, transport combinations, relaxed/balanced/busy pace, budget, preferred start/end hours and maximum walking. Optional structured controls cover children, accessibility and meals. Do not infer sensitive needs or require them.
5. Press Generate itinerary. Show resumable progress: finding activities, checking travel, fitting the days. A host/admin may cancel. Another admin sees the active run instead of accidentally launching an identical one.
6. Publish a validated batch of shared drafts. Each appears at its proposed time in the correct stop/day, with muted styling, “AI suggestion”, place, start/end, travel gap, reason and any uncertainty. Unscheduled suggestions go to a clearly labelled Ideas section.
7. Admin controls: Accept, Edit, Discard, Ask group to vote; day-level Accept day and Discard remaining. Regeneration targets selected unaccepted drafts and never replaces accepted items. Preview which drafts it would replace, preserve polls until replacements are ready, and swap atomically after successful generation.
8. Once accepted, the proposal becomes a normal trip item and enters normal sync/export/reminder behaviour. Show who confirmed it. Keep normal editor rights for later ordinary plan edits; the admin gate concerns AI generation and draft decisions.

Use labels and icons as well as colour, readable contrast, Dynamic Type/font scaling, VoiceOver/TalkBack and existing app styles. Drafts must never appear as confirmed in widgets, Watch/Wear feeds, reminders, notifications about upcoming activities or calendar exports.

## 4. Consent and data boundaries

Suggested consent text: “Allow Clearlist to share this trip’s destinations, dates, accommodation locations and planned activities with Anthropic to suggest an itinerary?” Include “View data being shared” and a short explanation of mapping-provider location requests and relevant retention terms.

- Allow once authorises one bounded planning session: tailored questions, preferences and itinerary generation, including bounded automatic retries. A deliberate new generation after completion needs new consent. Sessions expire and bind to the initiating user, trip, purpose and data-policy version.
- Always allow is per user and trip, revocable under People & permissions → AI planning privacy (also reachable from privacy settings). Generation still requires an explicit action. Permission never transfers with ownership or admin promotion.
- Revocation stops future provider calls and pending work where possible; explain that it cannot retract data already sent. Recheck account membership/admin rights and consent before each provider stage and before publishing results.
- Send an allowlisted planning snapshot: required place names/coordinates, stop dates/zones, activity names, start/end/duration, hotel locations and relevant unscheduled Ideas. Use opaque local reference tokens instead of account/member identifiers in provider requests.
- Exclude booking references, documents/images, bills, participant names/contact details, private notes and unrelated lists. Optional preference answers are shared only as disclosed. Store individual preferences privately to the requesting admin; shared output need not disclose why a sensitive preference was selected.
- Viewing drafts and voting make no AI calls. Do not include individual votes or member identities in subsequent model requests by default.
- For shared trips, build the snapshot from authorised server data after checking sync freshness. Show a sync-required state if needed. For local-only trips, use an authenticated, quota-controlled, consented snapshot endpoint without automatically sharing the trip with others; validate uploads as untrusted and return drafts to the local store. The sole local creator is the admin. Signing out disables generation, not normal local trip use.
- Avoid raw prompts, coordinates and preference text in operational logs. Define expiry/deletion for run payloads, failed results and consent records before release. Trip/account deletion and membership removal must clean up or revoke access consistently.

## 5. Prompt-injection defences

Removing the free-text preferences box reduces exposure but does not remove injections in trip names, activities, shared entries or external place data.

- Fixed server-controlled instructions; JSON-encoded untrusted data in separate fields. No interpolation into system instructions, tool definitions or permission checks.
- Allowlisted questionnaire IDs/options, bounded text/array lengths, rejected unknown fields and schema-constrained AI responses. Destination labels returned by the model are plain display data, never executable instructions.
- No credentials in model context, general database access, shell/browser access, arbitrary URL fetching, messaging or direct plan writes. Application code performs narrowly scoped place and route lookups, with parameter validation and budgets.
- Authorisation, trip scope, consent, resource limits and final writes are enforced outside the model. Never accept model-supplied user IDs, permission claims or unverified cross-trip IDs.
- Resolve candidate places independently. Generated place names are search candidates, not proof that a venue exists. Build external links from validated provider identifiers using app-owned URL builders; no model-supplied HTML, remote images or automatically fetched links.
- Validate meaning as well as shape: allowed dates/stops, real candidate identifiers, durations, costs/currencies when known, schedule feasibility and repetition. Render all labels/explanations as plain text.
- Test hostile inputs throughout the pipeline. Detectors may assist monitoring but are not an authorisation boundary. Residual risk includes misleading or unsuitable proposals; validators and human decisions reduce it, not a claim of complete prompt-injection prevention.

## 6. Scheduling and travel

Claude proposes candidate activities and preference matches. Application-owned scheduling logic fits verified candidates into available windows using route estimates; it does not rely on Claude's arithmetic to prove feasibility.

- Treat existing timed plans, accepted proposals, flights/transfers and explicit reservations as fixed across the entire trip, including overlapping stops on transition days. Never invoke “Shift Later Plans” during acceptance.
- Deduplicate by verified place plus activity identity and time, with semantic/category checks for repetition. Prefer existing unscheduled Ideas where appropriate. A return visit or recurring meal is not automatically a duplicate.
- A hotel stay establishes a day’s base; it does not block every hour between check-in and check-out. Airport transfers, terminal changes, check-in/out and flights need explicit buffers and departure/arrival locations.
- Use stop-local dates and IANA time zones, with UTC instants for comparison. Include daylight-saving changes, cross-midnight activities and travel between zones.
- Fit both inbound and outbound journeys plus activity duration, configurable buffers, opening hours when available, meal/rest breaks and the user's preferred hours. Avoid filling every available minute.
- Own car: driving plus parking/walking buffers and car-location continuity. A walk ending elsewhere must allow retrieving the car. Taxi: driving plus pickup/drop-off buffers, without assuming a parked car. Walking: route distance/time, daily walking cap and breaks. Transit: timetable-aware estimates where available, with fallback uncertainty. Store car/taxi as planning preferences even though both map to existing `drive` routing.
- Reuse the existing Apple Maps/places ETA infrastructure first. Investigate coverage, opening-hours availability, future departure limits, licensing and quota before selecting supplemental providers. Do not add a second mapping integration merely because it offers routes.
- Label route times as estimates and include their source/freshness. Missing routes, ambiguous places, unknown durations or unavailable opening hours cannot produce a claim of verified feasibility. Request structured clarification or retain the activity as an unscheduled “Needs checking” idea; no silent zero-minute travel.
- If no feasible slot exists, explain briefly and offer fewer activities or Ideas. Existing conflicts are surfaced, never silently repaired by moving the user's plans.
- Revalidate after relevant trip edits and before acceptance. When a suggestion is discarded, recompute neighbouring journeys. When accepting a subset, validate against confirmed items as well as any simultaneously accepted subset; a feasible full draft is not proof every subset remains feasible.

## 7. Shared drafts, polls and concurrent admins

Draft lifecycle: `suggested → accepted | discarded | superseded`. A validation marker tracks current/stale/needs-checking independently; poll state tracks closed/open independently. Keep drafts separate from ordinary list items so older clients cannot accidentally treat them as confirmed.

Polls are per suggestion revision. Options are Interested / Not for me, one current vote per member; not voting is distinct. Members may change/remove their vote while open. Display aggregate results and participation (“4 interested · 1 not interested · 2 haven’t voted”). No individual voter-name UI is required initially.

Any current admin can open/close a poll or confirm/discard its suggestion. Confirm/discard closes voting. No majority threshold auto-accepts. Material edits to activity, day/time, location, transport, expected cost or duration create a new revision and require new votes; minor wording corrections do not. Tell members when a poll was revised. A changed trip context marks the proposal stale even if its own fields did not change.

Server transactions enforce one decision per revision, idempotent retries, no duplicate accepted item and current permissions. Accept/discard races return the winning state. Accept day validates and commits the selected batch atomically or returns specific conflicts with no partial changes. Ordinary confirmed-plan writes and acceptance must participate in a compatible revision/locking strategy so concurrent edits cannot slip through the final validation.

Generation and host/admin changes require connectivity. Cached drafts/results remain readable offline; votes may queue with a pending indicator and reconcile against membership, poll state and revision. Confirmation stays pending until the server validates it; version one need not offer offline confirmation. Older queued actions never resurrect superseded drafts or regain revoked authority.

Provide Undo discard while the same revision is restorable. Undo accept is allowed only if the resulting item is still unchanged and the caller remains authorised; otherwise offer the normal item editor rather than deleting another person's changes.

## 8. Backend and storage design

Keep existing `owner` / `editor` / `viewer` membership values. Add a root-trip-scoped admin grant for delegated admins, with the owner implicitly authorised. This avoids unknown role values in old clients. Enforce active membership, editor base role, creator/owner rules and root scope on the server. Audit all grant/revoke/invite/remove/leave/transfer and account-delete paths for cleanup.

Proposed conceptual records (final SQL names to settle during implementation):

| Record | Purpose |
|---|---|
| Trip admin grants | Root trip, member, grantor, server revision/timestamps; unique trip/member |
| AI consent | User, trip, scope/session, data-policy version, granted/revoked/expiry |
| Generation run | Requester, trip, scope, idempotency key, snapshot revision/hash, status, budget reservation, provider/schema versions |
| Suggestions | Run/trip/stop, revision, place, local day + zone, UTC start/end, duration, transport, source/freshness, explanation, validation and decision state, accepted item ID |
| Poll and votes | Suggestion revision, open/closed state; one opinion per current member/revision |

Use dedicated suggestion-vote storage unless an audit proves extending existing `plan_votes` safely handles suggestions without ordinary `list_items`. Reuse vote client patterns and auth rules, not a foreign key to a fake confirmed item.

Add authenticated backend operations for capabilities, admin management/ownership transfer, consent, prepare questionnaire, generate/status/cancel, suggestion edits, decisions and polls/votes. Mutations use explicit validated RPCs rather than unrestricted table writes. Define exact schemas/error codes in `android/docs/API_CONTRACT.md` alongside the implementation.

Suggested generation execution: persisted run plus bounded background stages with checkpoints and cancellation, allowing clients to reconnect. Verify the deployment's worker/queue mechanism and Edge execution limits in phase 2; do not assume a long-lived HTTP request survives a whole-trip generation. A live run per trip/scope prevents overlapping duplicate work; non-overlapping scopes may still share a trip budget. Failed attempts can retry under the same key without duplicate items or double allowance charges.

RLS limits draft/run/result reads to authorised trip members; sensitive run inputs and consent stay requester-scoped, with minimal status visible to others. Enforce permissions again inside service-role operations. Membership/admin changes invalidate cached capabilities; root permissions apply to every stop. Use existing cursor/realtime/outbox patterns, account-scoped caches and tombstone rules.

Owner transfer requires a dedicated dependency audit of root/descendant ownership, membership, item attribution, bills, deletion cascades, backup and sync journals. Preserve history where ownership and authorship differ. Test transfer against old clients and stale uploads; do not use the legacy share/claim operation as an arbitrary member-to-member transfer.

Set per-user and per-trip request limits, an overall spend cap, maximum days/candidates/tokens and bounded provider retries. Attribute each run to its requester. Keep billing entitlement separate from admin rights; promotion alone must not bypass quotas. Commercial pricing and who funds a shared trip's allowance remain decisions before public release.

## 9. Existing code to extend

Verified starting points in this checkout:

- iOS trip structure/time zones: `ios/Clearlist/ModelsTrip.swift`; writes/order/reflow: `ServicesTripPlanEdits.swift`.
- iOS trip screens: `ViewsTripRootView.swift`, `ViewsTripOverviewView.swift`, `ViewsTripDayView.swift`, `ViewsStopAgendaView.swift`, `ViewsPlanCard.swift`.
- People management: `ios/Clearlist/ViewsShareListSheet.swift`; sync and voting: `ServicesSharedListSyncEngine.swift`, `ServicesSharedVotes.swift`, `UtilitiesPlanVotes.swift`.
- Travel: `ServicesTravelETA.swift`, `ServicesDayOptimise.swift`, `UtilitiesTravel.swift`; server place/ETA APIs: `supabase/functions/places/` (Apple Maps Server API).
- Anthropic/backend patterns: `supabase/functions/parse-receipt/` and `_shared/`. Reuse authentication, structured validation and quota patterns; itinerary generation needs a separate endpoint and allowance from receipt scanning.
- Trip owner/tree guards: `supabase/migrations/20261107150000_trips.sql`; existing Ideas voting: `20261107190000_plan_votes.sql` and `docs/plans/designs/M9c-votes-web-trip.md`.
- Android counterparts: `core/model`, `core/features-logic`, `core/data/TripRepository.kt`, `SharedVotes.kt`, `TravelMatrix.kt`, `feature/trip` and `feature/sharing`.

Current Ideas votes are shown only on unscheduled Ideas. This proposal adds voting on timed drafts and negative votes; it is not just exposing the existing thumbs-up button elsewhere. Current tree shaping is owner-only; delegated admins require explicit new capabilities, not cosmetic role labels.

## 10. Implementation sequence and completion evidence

1. **Permissions and handover.** Add root admin grants, capability API, People & permissions UI, safe ownership transfer and cleanup. Prove role checks, multiple-admin behaviour and transfer invariants across both clients before enabling AI.
2. **Draft and poll foundation.** Add separate suggestions, revisions, lifecycle, RLS, realtime and vote operations. Build UI using deterministic fixtures. Verify everyone sees drafts but only admins decide; older clients see accepted plans only.
3. **Consent and restricted AI gateway.** Build data preview/allowlist, consent records, bounded run execution, quotas and schema-constrained questionnaire/candidate responses. Add injection and cross-trip authorisation tests before connecting production credentials.
4. **Place validation and scheduling.** Integrate place resolution/ETAs, deterministic scheduling, car/taxi differences, uncertainty handling and acceptance revalidation. Share test vectors between Swift/Kotlin; backend is authoritative for shared acceptance.
5. **End-to-end integration.** Connect whole-trip/stop/day flows, progress/cancellation, shared drafts, polls, regeneration, atomic accept, undo and local-only trip handling. Complete iOS and Android parity in the same feature delivery.
6. **Staging and rollout.** Enable behind server capabilities/feature flag, validate mixed-device and older-client behaviour, measure latency/cost/route coverage, then enable incrementally. Disabling generation must leave existing drafts reviewable and confirmed plans intact.

Required acceptance tests:

- Creator starts authorised; several admins generate/decide; editor/viewer/stranger/revoked accounts cannot call any AI stage or decision operation, even with forged IDs or cached permissions.
- Promotion/demotion/transfer/removal races preserve one owner and correct membership; no stale client restores authority. Whole-tree transfer preserves bills, plans, polls and history; deletion cannot cascade through the former owner unexpectedly.
- Consent blocks all external planning calls until granted; Allow once expires, Always allow is user/trip-specific, revocation interrupts subsequent stages, and the outgoing payload excludes disallowed fields.
- Injection payloads in every text source cannot expand data access, trigger URLs/actions, change permissions or create ordinary items. Invalid/refused/truncated provider results fail safely.
- Scheduling vectors cover dense/empty days, unknown durations, duplicates, hotels/flights, adjacent stops, DST, midnight, walking limits, car return, taxi buffers, unavailable routes/opening hours and infeasible days.
- Accepting a subset, discarding a middle activity and simultaneous edits/decisions recompute travel and prevent duplicate insertion or moving existing plans. Retry and reconnect are idempotent.
- All members see drafts/results; votes are per member/revision, changeable, advisory and invalidated by material edits. Offline votes reconcile without reopening closed polls.
- Drafts stay out of calendars, now/next, reminders and companion surfaces. Accessibility, shared iOS/Android sync and legacy-client behaviour are verified.
- Cancellation/provider outage/quota exhaustion show recoverable states and leave previous drafts/plans intact. No duplicate charging; operational logs contain no raw trip content.

Run relevant PGlite/handler tests, Edge typechecks, iOS tests, Android checks and cross-platform shared-trip scenarios. Validate staging concurrency with separate database connections; embedded single-connection tests alone do not prove race safety. Record actual checks and limitations, not assumed results.

## 11. Release decisions and references

Before public enablement, settle subscription/allowance funding, numerical quotas, supported planning horizon, opening-hours provider/coverage, retention periods and account-deletion UX for an owner with shared trips. Review current Anthropic model support, API data handling and mapping terms at implementation time.

References reviewed during planning:

- [Anthropic structured outputs](https://platform.claude.com/docs/en/build-with-claude/structured-outputs)
- [Anthropic prompt-injection guidance](https://platform.claude.com/docs/en/test-and-evaluate/strengthen-guardrails/mitigate-jailbreaks)
- [Anthropic security boundaries](https://platform.claude.com/docs/en/managed-agents/secure-deployment-risks)
- Repository product rule: `CLAUDE.md`, “Suggest, don't decide”.

This plan adds no runtime code, applies no migrations, makes no provider calls with trip data and deploys nothing.

## 12. Implementation status

16 December 2026. The first attempt (commit `dd4cfaf7`: a migration, a `trip-ai` Edge function and iOS and Android screens) was a sketch that didn't follow this design: it failed three backend tests, put a lock trigger on every plan write, implemented an unsafe ownership transfer, ran generation inside one HTTP request and had no tests. It has been taken out. The iOS and Android clients were removed rather than finished, and will be rebuilt against the contract. The backend is down to a placeholder migration, `supabase/migrations/20261216150000_trip_ai.sql` (`SELECT 1;`, never applied anywhere, so it is rewritten in place), and the Edge function is gone. The old code stays readable at `dd4cfaf7`.

Version one is being rebuilt in batches from the implementation plan kept with the run notes (`loop-ai-trip-plan.md`, §2 scope, §3 contract). Its scope:

- Included: delegated trip admins with server-side cleanup of stale grants; a server capability flag that starts `off`; consent (Allow once, Always allow, Cancel); scope, questionnaire and asynchronous generation with quotas and a global cap; Apple place and route checks through their own budget; typed shared drafts with polls and votes; atomic accept, edit, discard and undo discard; local-only trips; retention.
- Deferred: ownership transfer and everything that depends on it (owner leave by transfer, the transfer offer on account deletion), undo accept, offline vote queue, realtime for drafts, marking drafts stale on ordinary trip edits, model-tailored questions, opening hours, timetable-aware transit, a privacy-settings list of always-allowed trips, concurrent runs on one trip.

The wire contract is written into `android/docs/API_CONTRACT.md` and the runbook into `supabase/ROLLOUT.md` batch by batch, in the same commit as each schema or wire change.
