/**
 * ai-test-relay — Supabase Edge Function, TEMPORARY and not part of a release
 * ===========================================================================
 * Lets the test bench (supabase/eval/live) use the project's Anthropic key without ever seeing it. README.md beside this file
 * says exactly how to deploy, check and delete it, and what a captured request could do. handler.ts says what it refuses.
 * SECRETS  ANTHROPIC_API_KEY: already there. No other, and no database: who may call it is the public key in allowed.ts.
 * LOGS     nothing.
 */

import { ALLOWED } from "./allowed.ts";
import { createRelay } from "./handler.ts";

Deno.serve(createRelay({ key: Deno.env.get("ANTHROPIC_API_KEY") ?? "", allowed: ALLOWED, fetch: (...a) => fetch(...a), now: () => Date.now() }));
