/**
 * assistant — Supabase Edge Function
 * ===================================
 * Ask ClearList (docs/clearlist-v2/BRIEF.md §4, ARCHITECTURE.md A7; contract android/docs/API_CONTRACT.md §17). It answers a
 * question the app couldn't understand by itself, from the few records the person was shown and chose, and it suggests
 * changes; it never makes one that wasn't approved. No action here deletes, shares, invites, pays or sends a message.
 *
 * OFF until the owner turns it on (docs/clearlist-v2/OPERATIONS.md): it needs the flag `purpose:assistant`, limits above 0
 * in clearlist_ai_feature_limits, both secrets below, and each person's own consent. Any one missing and nothing is read,
 * sent or spent. The person's rights are the database's: records are read and approved changes written with the caller's own
 * session, so row-level security and the list rules decide. The service role is used only for the session, the switch,
 * consent, the names to hide and the spend ledger. Handler: ./handler.ts; records: ./records.ts.
 *
 * What each of a person's lists is for (API_CONTRACT §17.9) is a setting of its own, OFF in the same way: the flag
 * `purpose:lists`, its own limits and its own consent. So is the menu of them a capture is read with (§20), with one flag more:
 * `lists_menu`.
 *
 * Reading a recipe from its pictures (API_CONTRACT §21) is one more, OFF in the same way: the flag `purpose:recipes`.
 *
 * Secrets: ANTHROPIC_API_KEY (as parse-receipt) and ASSISTANT_APPROVAL_KEY (at least 32 random characters: it signs
 * approvals and undos; changing it cancels the ones given out). SUPABASE_URL and SUPABASE_ANON_KEY are the platform's.
 * Optional: ASSISTANT_SECOND_READING=on lets Sonnet answer again when Haiku isn't sure enough. Unset, Haiku answers alone.
 *
 * REQUEST  (POST /functions/v1/assistant, a JSON object of at most 262144 bytes, or about 6.5 MB for `recipe`; unknown keys anywhere are refused)
 *   Authorization: Bearer <supabase_jwt>
 *   { "op": "status" }                                                whether to show Ask at all
 *   { "op": "consent", "version": 1 | null }                          agree to that wording, or take it back
 *   { "op": "ask", "request": IntelligenceRequest, "picked": [ids] }   picked: the shared lists chosen for this question
 *   { "op": "revise", "requestId", "index", "proposal", "timeZone" }    an edited proposal: checked, with a token of its own
 *   { "op": "approve", "requestId", "index", "proposal", "token", "timeZone" }   index: its place in the answer
 *   { "op": "undo", "undo" }
 *   { "op": "lists_status" } and { "op": "lists_consent", "version": 1 | null }   the same two for the optional setting below
 *   { "op": "lists_private", "set": [{ id, state }] } and { "op": "lists_menu", "lists": [{ id, name, kind, words, shared }] }   which lists
 *     the AI may see, and what it sees of them when a capture is read (API_CONTRACT §20); neither asks a model anything
 *   { "op": "lists", "unit", "locale", "lists": [{ id, own: { name, kind, items } | null }] }   what each list is for
 *   { "op": "recipe_status" }, { "op": "recipe_consent", "version": 1 | null } and { "op": "recipe", "unit", "pictures": [base64 JPEG, 1 to 6] }
 *
 * RESPONSE 200, or { error, code, ...extra } (API_CONTRACT §17).
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { liveAdapter } from "../_shared/ai/anthropic.ts";
import { STRONG_MODEL } from "../_shared/inbox/cost.ts";
import { serviceAdapter } from "../_shared/supabase.ts";
import { createAssistantHandler } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const apiKey = env("ANTHROPIC_API_KEY"), url = env("SUPABASE_URL"), anonKey = env("SUPABASE_ANON_KEY");

Deno.serve(createAssistantHandler({
  client: serviceAdapter,
  person: (jwt) => {
    const client = createClient(url, anonKey, { auth: { persistSession: false, autoRefreshToken: false }, global: { headers: { Authorization: `Bearer ${jwt}` } } });
    return { rpc: (fn, args) => client.rpc(fn, args) };
  },
  providers: apiKey && url && anonKey ? { anthropic: liveAdapter({ apiKey, fetch }) } : null,
  approvalKey: env("ASSISTANT_APPROVAL_KEY"),
  second: env("ASSISTANT_SECOND_READING") === "on" ? STRONG_MODEL : undefined,
  now: () => Date.now(),
}));
