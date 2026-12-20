/**
 * inbox-worker — Supabase Edge Function
 * ======================================
 * The Smart Inbox worker (docs/universal-inbox/PLAN.md §0 decision 2, §1, §3; CONTRACT.md §13). One POST starts one pass and
 * answers 202 at once; the pass runs in the background. Auth is a shared secret, so the gateway runs with verify_jwt = false
 * (pg_net sends the secret as a bearer token, which the gateway's JWT check would refuse):
 *   Authorization: Bearer <INBOX_CRON_SECRET or INBOX_WORKER_SECRET>
 * Who calls it (a lost call only delays work: the sweep and the next call run every job):
 *   - pg_cron through pg_net every minute (instant), at 01:00 UTC (batch-submit) and every 15 minutes (batch-poll), once the
 *     owner enables pg_net and puts the URL and the secret in Vault ('inbox_worker_url', 'inbox_cron_secret'; the old
 *     'inbox_worker_secret' is used until the cron secret exists);
 *   - inbox-ingest and inbox-api after an import joins the instant lane (_shared/inbox/kick.ts);
 *   - the app, when it comes to the foreground, through inbox-api {"op":"kick"}.
 * SECRETS   INBOX_REF_KEY (at least 32 characters; the reference hashes' HMAC key, P1-L14): without it every call is 503.
 *           INBOX_WORKER_SECRET (the kick secret of inbox-ingest and inbox-api) and INBOX_CRON_SECRET (pg_cron's): at least one
 *           is required, or every call is 503 unconfigured. Once INBOX_CRON_SECRET is set, INBOX_WORKER_SECRET starts
 *           `instant` passes only (S1-M2 step 3); until then it starts any mode.
 *           INBOX_MODEL_MODE=live and ANTHROPIC_API_KEY (optional, both needed): live model calls, only once budget B4 is
 *           approved. Without them the model client is simulated: every request is answered with an empty reply, so every
 *           import goes to review and nothing is charged.
 *           SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY (through _shared/supabase.ts).
 *           APNS_TEAM_ID, APNS_KEY_ID, APNS_PRIVATE_KEY and APNS_BUNDLE_ID (optional, as list-notify): the Smart Inbox digest and
 *           urgent alerts (notify.ts, CONTRACT §16.6). Android devices need FCM_PROJECT_ID, FCM_CLIENT_EMAIL and FCM_PRIVATE_KEY
 *           (as list-notify) and are skipped without them. With neither set nothing is sent or recorded.
 *           PUSH_LEGACY_PLAINTEXT (optional, as list-notify): "off" sends a device without an end-to-end key the generic
 *           text instead of today's alert (docs/gdpr/PUSH_E2E.md).
 * PASSES    bounded (S1-15): at most 2 instant and 1 of each batch mode at once, with a gap between starts
 *           (inbox_worker_pass_begin); an instant pass also drains the retention purge queue through Storage.
 * LOGS      one line per request (status, mode) and per pass (counts). Never text, names, URLs, ids, headers or model replies.
 */

import { serviceAdapter, serviceClient } from "../_shared/supabase.ts";
import { createModelClient, type ModelClient } from "../_shared/inbox/model.ts";
import { drainStoragePurge } from "../_shared/inbox/purge.ts";
import { supabaseInboxStorage } from "../_shared/inbox/storage.ts";
import { denoNet } from "../_shared/safe-fetch/deno-net.ts";
import { fetchStructuredPage } from "../_shared/safe-fetch/structured.ts";
import { configured } from "../_shared/apple.ts";
import { createWorkerHandler } from "./handler.ts";
import { createThrottledNotify, supabaseNotifyStore } from "./notify.ts";
import { pushPolicy } from "../_shared/push-e2e.ts";
import { WorkerStore } from "./store.ts";
import { configureRefKey, MIN_REF_KEY_LENGTH } from "../_shared/inbox/reconcile.ts";

// Deno's types don't declare EdgeRuntime; Supabase's runtime defines it. Without it (local serve) the pass runs unawaited.
const edge = (globalThis as unknown as { EdgeRuntime?: { waitUntil(task: Promise<unknown>): void } }).EdgeRuntime;

const key = Deno.env.get("ANTHROPIC_API_KEY") ?? "";
const live = Deno.env.get("INBOX_MODEL_MODE") === "live" && key.length > 0;
// One client for the isolate: a simulated batch lives in it.
const client: ModelClient = live ? createModelClient({ mode: "live", apiKey: key, fetch: (...a) => fetch(...a) }) : createModelClient({ mode: "simulated", batchPollsUntilEnded: 0 });

// The daily digest and urgent alerts (S2-13): APNs from the same secrets as list-notify; without them nothing is claimed or sent.
const env = (name: string) => Deno.env.get(name) ?? "";
const apns = configured({ teamID: env("APNS_TEAM_ID"), keyID: env("APNS_KEY_ID"), privateKey: env("APNS_PRIVATE_KEY"), bundleID: env("APNS_BUNDLE_ID") });
const fcm = configured({ projectID: env("FCM_PROJECT_ID"), clientEmail: env("FCM_CLIENT_EMAIL"), privateKey: env("FCM_PRIVATE_KEY") });
const policy = pushPolicy(Deno.env.get("PUSH_LEGACY_PLAINTEXT"));
const notify = createThrottledNotify(() => ({
  store: supabaseNotifyStore(serviceAdapter), push: apns ? { config: apns, fetcher: (...a) => fetch(...a) } : null,
  fcm: fcm ? { config: fcm, fetcher: (...a) => fetch(...a) } : null, now: () => Date.now(), policy,
  log: line => console.log(JSON.stringify(line)),
}));

// INBOX_REF_KEY (P1-L14): reconciliation keys every reference hash with it. Without it, or too short, the handler gets no
// secrets, so every call answers 503 "not configured" and no import is processed.
const refKeySecret = Deno.env.get("INBOX_REF_KEY") ?? "";
const refKeyReady = refKeySecret.length >= MIN_REF_KEY_LENGTH;
if (refKeyReady) configureRefKey(refKeySecret);
else console.error("inbox-worker: INBOX_REF_KEY is not set or too short; every call answers 503");

Deno.serve(createWorkerHandler({
  secret: refKeyReady ? Deno.env.get("INBOX_WORKER_SECRET") ?? "" : "",
  cronSecret: refKeyReady ? Deno.env.get("INBOX_CRON_SECRET") ?? "" : "",
  background: start => { const task = start(); if (edge) edge.waitUntil(task); },
  worker: () => ({
    store: new WorkerStore(serviceAdapter),
    storage: supabaseInboxStorage(serviceClient.storage),
    client,
    fetchPage: async url => { const r = await fetchStructuredPage(denoNet, url); return r.ok ? r.structured : null; },
    now: () => Date.now(),
    newUuid: () => crypto.randomUUID(),
    log: line => console.log(JSON.stringify(line)),
    // Retention's storage half: each instant pass removes the objects the hourly retention pass queued.
    purge: () => drainStoragePurge(serviceAdapter, serviceClient.storage),
    notify,
  }),
}));
