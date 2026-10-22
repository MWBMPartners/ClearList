/**
 * notify-slack — Supabase Edge Function
 * =====================================
 * Optional Slack bridge for bring-your-own AI agents: when items are queued
 * on a list whose owner connected a Slack incoming webhook, the database
 * (pg_net, 20261022120000_ai_agents) calls this function, which posts
 *   "New Clearlist task on *Party*: Order a cake — @Claude please pick this up."
 * so an agent living in Slack (Dots, Claude in Slack) starts at once.
 * At most one post per list per minute; later items wait for the batch.
 *
 * REQUEST  (POST /functions/v1/notify-slack, from pg_net only)
 *   x-webhook-secret: <AI_WEBHOOK_SECRET>        { "list_id": "<uuid>" }
 * RESPONSES 200 { posted, items? | waitSeconds? } · 400 body · 401 secret ·
 *           405 method · 422 stored URL isn't Slack's · 502 Slack refused
 *
 * SECRETS: AI_WEBHOOK_SECRET (shared with ai-notify; also in Vault as
 * ai_webhook_secret, with ai_functions_url = …/functions/v1). The webhook URLs
 * themselves stay encrypted in Vault and only this function (service role) reads them.
 * Deploy with JWT verification off: pg_net sends the secret, not a JWT.
 */
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { createSlackHandler, type SlackBatch } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const client = createClient(env("SUPABASE_URL"), env("SUPABASE_SERVICE_ROLE_KEY"), {
  auth: { persistSession: false, autoRefreshToken: false },
});

Deno.serve(createSlackHandler({
  secret: env("AI_WEBHOOK_SECRET"),
  async takeBatch(listID) {
    const { data, error } = await client.rpc("ai_slack_take_batch", { p_list_id: listID });
    if (error) throw error;
    return data as SlackBatch | { wait_seconds: number } | null;
  },
  async post(url, body) {
    const response = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(10_000),
    });
    await response.body?.cancel();
    return { ok: response.ok, status: response.status };
  },
}));
