/**
 * inbox-ingest — Supabase Edge Function
 * ======================================
 * Smart Inbox capture: one multipart request is one capture (docs/universal-inbox/CONTRACT.md §2 to §7; Android
 * summary android/docs/API_CONTRACT.md §11). Auth is done in code, so the gateway runs with verify_jwt = false (the
 * share extension and background sends carry a capture key, not a session):
 *   Authorization: Bearer <supabase_jwt>          the signed-in app, or
 *   X-ClearList-Capture: <key_id>.<secret>        the per-device capture key (submit-only, hashed, revocable)
 * The owner comes only from the credential, resolved here (inbox_resolve_capture_key / auth.getUser); an owner
 * named in the envelope is a 400. The body is streamed (./multipart.ts) with byte caps, each file is sniffed against
 * its declared type, and inbox_submit_core does the rest (idempotency, dedupe, limits, reservation, queue) in one
 * transaction. The originals are then stored in the private bucket through _shared/inbox/storage.ts.
 *
 * RESPONSE  202 new, 200 replay: {"v":1,"capture_id","imports":[{"item_id","import_id","status"}]}
 * ERRORS    {"error": code, "message", "retryable"} with the contract's status; Retry-After on 429 and 503.
 * LOGS      one line per request: status, code, counts. Never content, names, URLs, ids or headers.
 * KICK      an instant-lane import calls kickInstantWorker (_shared/inbox/kick.ts) through EdgeRuntime.waitUntil.
 *           It posts to the inbox-worker function (SUPABASE_URL and INBOX_WORKER_SECRET); without them it does nothing.
 * Trusted channels (email, test_synthetic) never come here: server code uses submitTrusted (_shared/inbox/trusted.ts).
 */

import { serviceAdapter, serviceClient } from "../_shared/supabase.ts";
import { kickInstantWorker } from "../_shared/inbox/kick.ts";
import { supabaseInboxStorage } from "../_shared/inbox/storage.ts";
import { createIngestHandler } from "./handler.ts";

// Deno's types don't declare EdgeRuntime; Supabase's runtime defines it. Without it (local serve) the kick runs
// unawaited.
const edge = (globalThis as unknown as { EdgeRuntime?: { waitUntil(task: Promise<unknown>): void } }).EdgeRuntime;

Deno.serve(createIngestHandler({
  client: serviceAdapter,
  storage: supabaseInboxStorage(serviceClient.storage),
  kick: kickInstantWorker,
  background: start => { const task = start(); if (edge) edge.waitUntil(task); },
}));
