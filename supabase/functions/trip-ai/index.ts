/**
 * trip-ai — Supabase Edge Function
 * =================================
 * AI trip itineraries (design docs/plans/designs/2026-12-16-ai-trip-itineraries.md; contract
 * android/docs/API_CONTRACT.md §3.30). The owner or a delegated admin of a trip (on a local trip, its own account)
 * consents, picks stops and days, answers the questionnaire, and starts a generation that runs in the background
 * (EdgeRuntime.waitUntil) through checkpoints that recheck the account, admin rights, consent and cancellation
 * before every stage. Every refusal, quota and state comes from SQL (20261216150000_trip_ai), called as the service
 * role with the authenticated account as p_actor; each function checks that account's rights again itself. Reads
 * and the non-AI writes (state, vote, poll, discard, restore, revoke consent, admins) are PostgREST RPCs, not ops
 * here. Never logs a request, a trip, a model reply or a place. Handler: ./handler.ts; pipeline: ./generate.ts.
 *
 * Batch B3 is the frame: consent, questions, generate and cancel. Batch B4 is the model stage (./anthropic.ts, text
 * rules in ./sanitize.ts): one Anthropic Messages call (limits.ts MODEL) with fixed
 * instructions and the trip as a cleaned JSON document without ids, its reply schema-constrained and validated again.
 * Batch B5a is the scheduler (./schedule.ts). Batch B5b is Apple (./apple.ts, ./planner.ts): each candidate's place
 * searched near its stop and the routes between places, on the `trip-ai` Apple service's own budget (at most 48 calls
 * a generation, 12 a decision; cache hits free), and accept and edit (./decide.ts): every draft checked against the
 * trip as it is now (the hard rules, and the travel from the plan before it and to the one after) before SQL commits
 * it under the trip lock.
 *
 * Secrets: ANTHROPIC_API_KEY, APPLE_TEAM_ID, MAPS_KEY_ID, MAPS_PRIVATE_KEY (the .p8 PEM). Until all are set, consent,
 * questions and generate answer 503 generation_unavailable after authentication, with nothing read from the database;
 * cancel, accept and edit don't need them. CACHE_KEY_SECRET is optional: the Apple cache keys' HMAC secret, otherwise
 * derived from SUPABASE_SERVICE_ROLE_KEY (as places). The server switch clearlist_trip_ai_settings.generation
 * ('off' | 'beta' | 'on') gates new sessions and generations.
 *
 * REQUEST  (POST /functions/v1/trip-ai, a JSON object of at most 262144 bytes; unknown keys anywhere are refused)
 *   Authorization: Bearer <supabase_jwt>
 *   { "op": "consent",   "tripId", "mode": "once" | "always" }
 *   { "op": "questions", "tripId", "runId", "scope": { "listIds": [1-10 stop ids], "days": [1-7 YYYY-MM-DD] }, "localSnapshot"? }
 *   { "op": "generate",  "tripId", "runId", "preferences": {…}, "replaceIds"?: [≤ 50 draft ids], "localSnapshot"? }
 *   { "op": "cancel",    "tripId", "runId" }
 *   { "op": "accept",    "tripId", "items": [1-24 { "suggestionId", "revision" }], "acknowledgeChecks"?, "localSnapshot"? }
 *   { "op": "edit",      "tripId", "suggestionId", "revision", "changes": {…}, "acknowledgeChecks"?, "localSnapshot"? }
 *   localSnapshot: required on a local trip for questions, generate, accept and edit; refused on a shared trip and
 *   on consent and cancel (no trip data leaves the device before consent).
 *
 * RESPONSE (the state object of API_CONTRACT §3.22)
 *   200 consent (run.status "questions"), cancel; questions adds "questions": { "interests": [...], "avoid": [...] }
 *   202 generate: the generating run (a repeat while it runs: the same run, no new charge); 200 once it is ready
 *   200 accept: adds "acceptedItemIds": { "<suggestionId>": "<itemId>" }; edit: the state
 *
 * ERRORS  { error, code, ...extra } (401 is { error } only; 429 and 503 add retryAfter and a Retry-After header)
 *   400/413 invalid_body / body_too_large        422 invalid_request, invalid_snapshot, snapshot_required,
 *   403 account_unavailable, forbidden,               snapshot_not_allowed, invalid_preferences, run_not_found,
 *       consent_required                              scope_invalid (+reason), trip_incomplete (+listIds),
 *   409 run_active (+state), trip_changed,            checks_required (+suggestionIds)
 *       conflict (+conflicts)                     429 rate_limited (+retryAfter)
 *   503 generation_unavailable, budget_exhausted (+retryAfter)    500 { error }
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { cacheKeyer, configured, supabaseAppleStore } from "../_shared/apple.ts";
import { createTripAIHandler } from "./handler.ts";
import { anthropicGenerator } from "./anthropic.ts";
import { reportAccountRefused } from "../_shared/ai/account.ts";
import { supabaseTripAIStore } from "./store.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const anthropicKey = env("ANTHROPIC_API_KEY");
// Deno's types don't declare EdgeRuntime; Supabase's runtime defines it. Without it (local serve) a generation runs
// before the 202 is sent.
const edge = (globalThis as unknown as { EdgeRuntime?: { waitUntil(task: Promise<unknown>): void } }).EdgeRuntime;

Deno.serve(createTripAIHandler(
  supabaseTripAIStore(serviceAdapter),
  {
    anthropicKey,
    maps: configured({ teamID: env("APPLE_TEAM_ID"), keyID: env("MAPS_KEY_ID"), privateKey: env("MAPS_PRIVATE_KEY") }),
  },
  {
    fetcher: fetch,
    now: () => Date.now(),
    background: start => edge ? edge.waitUntil(start()) : start(),
    apple: supabaseAppleStore(serviceAdapter),
    cacheKey: cacheKeyer(env("CACHE_KEY_SECRET"), env("SUPABASE_SERVICE_ROLE_KEY")),
    // Without the key the handler refuses generate before this is needed. The planner is Apple's (planner.ts), on the
    // handler's own Apple sessions.
    generator: anthropicKey ? anthropicGenerator({ apiKey: anthropicKey, fetcher: fetch,
      accountRefused: () => reportAccountRefused((fn, args) => serviceAdapter.rpc(fn, args), "trip-ai") }) : null,
  },
));
