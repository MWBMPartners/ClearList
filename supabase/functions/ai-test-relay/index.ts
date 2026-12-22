/**
 * ai-test-relay — Supabase Edge Function, TEMPORARY and not part of a release
 * ===========================================================================
 * Lets the test bench (supabase/eval/live) use the project's Anthropic key without ever seeing it. README.md beside this file
 * says exactly how to deploy, check and delete it, and what it could do at worst. handler.ts says what it refuses.
 * SECRETS  AI_TEST_RELAY_TOKEN (at least 43 characters): without it every call is 404. AI_TEST_RELAY_COUNTER: the counter's
 *          own secret (counter.sql). ANTHROPIC_API_KEY: already there. SUPABASE_URL and SUPABASE_ANON_KEY: the platform's.
 *          It never reads the service key.
 * LOGS     nothing.
 */

import { ALLOWED } from "./allowed.ts";
import { counter, createRelay } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const send: typeof fetch = (...a) => fetch(...a);

Deno.serve(createRelay({
  token: env("AI_TEST_RELAY_TOKEN"), key: env("ANTHROPIC_API_KEY"), allowed: ALLOWED, fetch: send, now: () => Date.now(),
  ...counter({ url: env("SUPABASE_URL"), anonKey: env("SUPABASE_ANON_KEY"), secret: env("AI_TEST_RELAY_COUNTER"), fetch: send }),
}));
