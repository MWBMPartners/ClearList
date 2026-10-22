/**
 * ai-notify — Supabase Edge Function
 * ==================================
 * Push notifications for bring-your-own AI agents, to the list's owner:
 *   "Wedding — Claude has a question about ‘Book the venue’: Saturday or Sunday?"
 *   "Wedding — Claude finished 3 items: ‘Florist’, ‘Cake’ and 1 more"
 *   "Wedding — Claude couldn't do ‘Order invitations’: the site needs a login"
 * The database (pg_net, 20261022120000_ai_agents) wakes this function when an
 * agent finishes with an item; questions go at once, the rest at most once a
 * minute per list. Muting a list's alerts in the app mutes these too.
 *
 * REQUEST  (POST /functions/v1/ai-notify, from pg_net only)
 *   x-webhook-secret: <AI_WEBHOOK_SECRET>        { "list_id": "<uuid>" }
 * RESPONSES 200 { sent, waitSeconds? } · 400 body · 401 secret · 405 method ·
 *           503 APNS_* secrets not set (events stay waiting)
 *
 * SECRETS: AI_WEBHOOK_SECRET (shared with notify-slack; Vault ai_webhook_secret),
 * and the APNS_* secrets list-notify already uses. Deploy with JWT
 * verification off: pg_net sends the secret, not a JWT.
 */
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { type AIBatch, createAINotifyHandler } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const client = createClient(env("SUPABASE_URL"), env("SUPABASE_SERVICE_ROLE_KEY"), {
  auth: { persistSession: false, autoRefreshToken: false },
});
const apns = { teamID: env("APNS_TEAM_ID"), keyID: env("APNS_KEY_ID"), privateKey: env("APNS_PRIVATE_KEY"),
               bundleID: env("APNS_BUNDLE_ID") };

Deno.serve(createAINotifyHandler({
  secret: env("AI_WEBHOOK_SECRET"),
  async takeBatch(listID) {
    const { data, error } = await client.rpc("ai_notify_take_batch", { p_list_id: listID });
    if (error) throw error;
    return data as AIBatch | { wait_seconds: number } | null;
  },
  async forget(tokens) {
    const { error } = await client.rpc("clearlist_forget_push_devices", { p_tokens: tokens });
    if (error) throw error;
  },
  apns: Object.values(apns).every(Boolean) ? apns : null,
}));
