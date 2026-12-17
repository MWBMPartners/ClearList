/**
 * inbox-api — Supabase Edge Function
 * ===================================
 * Two small user-only operations beside inbox-ingest (docs/universal-inbox/CONTRACT.md §12). The gateway checks the
 * JWT (verify_jwt = true) and the handler checks it again with getUser; a capture key is not accepted here.
 *   POST { "op": "original", "import_id": uuid }  ->  200 { v, url, expires_in: 60, mime, byte_size }
 *        a signed URL for the retained original of one of the caller's imports; 404 when there is none (also for
 *        another account's import). The URL lives 60 seconds and is never logged.
 *   POST { "op": "kick" }                          ->  202 { v, kicked: true }
 *        asks the instant worker to run a pass (kickInstantWorker, _shared/inbox/kick.ts: a POST to inbox-worker with
 *        SUPABASE_URL and INBOX_WORKER_SECRET; without them it does nothing); at most once every 10 s.
 * ERRORS  {"error": code, "message", "retryable"} as inbox-ingest (404 adds "not_found").
 */

import { serviceAdapter, serviceClient } from "../_shared/supabase.ts";
import { kickInstantWorker } from "../_shared/inbox/kick.ts";
import { supabaseInboxStorage } from "../_shared/inbox/storage.ts";
import { createInboxApiHandler } from "./handler.ts";

const edge = (globalThis as unknown as { EdgeRuntime?: { waitUntil(task: Promise<unknown>): void } }).EdgeRuntime;

Deno.serve(createInboxApiHandler({
  client: serviceAdapter,
  storage: supabaseInboxStorage(serviceClient.storage),
  kick: kickInstantWorker,
  background: start => { const task = start(); if (edge) edge.waitUntil(task); },
  now: () => Date.now(),
}));
