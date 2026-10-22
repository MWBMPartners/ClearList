/**
 * mcp — Supabase Edge Function
 * ============================
 * The MCP connector for bring-your-own AI agents (docs/ai-agent-spec.md,
 * docs/connect-your-ai.md). A person adds this URL as a custom connector in
 * Claude, ChatGPT/Dots or any MCP client; the client signs them in through
 * Supabase Auth's OAuth 2.1 server and the consent page on the website.
 *
 *   URL      https://<project-ref>.supabase.co/functions/v1/mcp
 *   Tools    list_ai_lists, get_items, claim_next_item, add_note,
 *            complete_item, ask_user, cannot_complete, release_item   (./tools.ts)
 *
 * Every tool call uses the person's own token (never the service role), so
 * the database's AI rules decide what the agent sees and does. Clearlist
 * makes no AI model calls: the person's agent does the work.
 *
 * ENV (all optional except those Supabase provides):
 *   SUPABASE_URL, SUPABASE_ANON_KEY   provided by Supabase
 *   MCP_PUBLIC_URL                    override the advertised URL
 *   MCP_RATE_PER_MINUTE, MCP_RATE_PER_DAY
 *                                     lower the database ceilings (60, 2,000)
 * Deploy with JWT verification off (config.toml): an unauthenticated request
 * must get the 401 that starts the OAuth sign-in.
 */
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { tokenClaims } from "../_shared/jwt.ts";
import { createMcpHandler } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const supabaseURL = env("SUPABASE_URL").replace(/\/+$/, "");
const anonKey = env("SUPABASE_ANON_KEY");
const limit = (name: string) => {
  const value = Number.parseInt(env(name), 10);
  return Number.isFinite(value) && value > 0 ? value : undefined;
};

const auth = createClient(supabaseURL, anonKey, { auth: { persistSession: false, autoRefreshToken: false } });

Deno.serve(createMcpHandler({
  resourceURL: env("MCP_PUBLIC_URL") || `${supabaseURL}/functions/v1/mcp`,
  authorizationServer: `${supabaseURL}/auth/v1`,
  async verify(token) {
    // Supabase Auth checks the signature, expiry and that the session still
    // exists (revoked connections have none).
    const { data, error } = await auth.auth.getUser(token);
    if (error) {
      if (error.status && error.status >= 500) throw error;
      return null;
    }
    const claims = tokenClaims(token);
    return data.user && claims?.sub === data.user.id ? claims : null;
  },
  rpcFor(token) {
    const client = createClient(supabaseURL, anonKey, {
      auth: { persistSession: false, autoRefreshToken: false },
      global: { headers: { Authorization: `Bearer ${token}` } },
    });
    return async (fn, args) => {
      const { data, error } = await client.rpc(fn, args);
      return { data, error };
    };
  },
  limits: { perMinute: limit("MCP_RATE_PER_MINUTE"), perDay: limit("MCP_RATE_PER_DAY") },
}));
