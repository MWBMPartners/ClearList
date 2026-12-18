/** The inbox-worker handler (docs/universal-inbox/PLAN.md §0 decision 2, §3): one POST starts one worker pass and answers 202
 *  at once, because pg_net's call times out at 5 seconds and a pass takes up to 150: the pass runs in the background
 *  (EdgeRuntime.waitUntil in production). The caller is authenticated by a shared secret in the bearer header, compared in
 *  constant time, never by a user session: pg_cron (through pg_net and Vault), the ingest function's kick and the app's
 *  manual kick (through inbox-api) are the callers, and none of them carries user data in the request.
 *
 *    POST {"mode": "instant" | "batch-submit" | "batch-poll"}  ->  202 {"v":1,"started":true,"mode":...}
 *
 *  Passes are bounded (SECURITY_REVIEW_S1.md S1-M2), so even a leaked secret can't start unlimited passes:
 *    - a cheap reject first, with no database call: a mode this isolate already runs at its limit, or more than 60 accepted
 *      starts in a minute here, answers 202 {"started":false,"reason":"busy"};
 *    - then a pass lease from the database (inbox_worker_pass_begin): at most 2 instant passes and 1 of each batch mode at
 *      once, across every isolate, and a minimum gap between starts (clearlist_inbox_guards). A refused start answers 202
 *      {"started":false,"reason":"busy"|"rate"} and runs nothing. The lease ends with the pass.
 *  A lost start only delays work: pg_cron starts the next pass within a minute.
 *
 *  Two secrets (SECURITY_REVIEW_S1.md S1-M2 step 3). INBOX_CRON_SECRET belongs to pg_cron's lanes and may start any mode.
 *  INBOX_WORKER_SECRET is the one inbox-ingest and inbox-api hold for their kick, so it may start `instant` only once a
 *  cron secret is set: a leaked ingest or api secret can't drive the scheduled batch lanes. Until the cron secret is set
 *  the worker secret alone is accepted for every mode (the old single-secret setup keeps working).
 *
 *  Errors are {error, message}: 405, 401 (a wrong secret), 403 (the worker secret, for a mode only the cron secret may
 *  start), 400 (a bad body) and 503 (no secret configured on the function: the worker is off until the owner sets one). One log line per request: status and mode. Never content. */

import { json } from "../_shared/http.ts";
import { pollOvernight, submitOvernight } from "./batch.ts";
import { type PassSummary, runInstant, type WorkerDeps } from "./pipeline.ts";

export const MODES = ["instant", "batch-submit", "batch-poll"] as const;
export type Mode = (typeof MODES)[number];

/** The passes one isolate runs at once, by mode (the database bounds them across isolates). */
export const ISOLATE_PASSES: Readonly<Record<Mode, number>> = { instant: 2, "batch-submit": 1, "batch-poll": 1 };
/** Accepted starts one isolate takes in a minute before it refuses without asking the database. */
export const ISOLATE_STARTS_PER_MINUTE = 60;

export interface WorkerHandlerDeps {
  /** INBOX_WORKER_SECRET (the kick secret of inbox-ingest and inbox-api); empty or missing, and with no [cronSecret], means
   *  the function is not configured. */
  secret: string;
  /** INBOX_CRON_SECRET (pg_cron's lanes). Once set, [secret] may start `instant` passes only. */
  cronSecret?: string;
  worker: () => WorkerDeps;
  /** EdgeRuntime.waitUntil in production. */
  background: (start: () => Promise<void>) => void;
  now?: () => number;
}

const log = (status: number, fields: Record<string, string | number | boolean> = {}) => console.log(JSON.stringify({ fn: "inbox-worker", status, ...fields }));
const fail = (status: number, message: string) => json({ error: status === 401 ? "unauthenticated" : status === 403 ? "forbidden" : status === 503 ? "unconfigured" : "invalid_request", message }, status);

async function safeEqual(a: string, b: string): Promise<boolean> {
  const hash = async (s: string) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
  const [x, y] = await Promise.all([hash(a), hash(b)]);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

/** Runs one pass of [mode]. With a simulated model client the batch lane is submitted and polled in the same pass: a
 *  simulated batch lives only in this process, so a later poll could not find it. */
export async function runMode(mode: Mode, deps: WorkerDeps): Promise<PassSummary> {
  if (mode === "instant") return await runInstant(deps);
  if (mode === "batch-poll") return await pollOvernight(deps);
  const submitted = await submitOvernight(deps);
  if (deps.client.mode === "live") return submitted;
  const polled = await pollOvernight(deps);
  return { ...submitted, completed: submitted.completed + polled.completed, retried: submitted.retried + polled.retried, dead: submitted.dead + polled.dead };
}

export function createWorkerHandler(deps: WorkerHandlerDeps): (req: Request) => Promise<Response> {
  const now = deps.now ?? (() => Date.now());
  // This isolate's passes by mode, and the times of its accepted starts in the last minute.
  const running: Record<Mode, number> = { instant: 0, "batch-submit": 0, "batch-poll": 0 };
  let starts: number[] = [];
  const notStarted = (mode: Mode, reason: string) => {
    log(202, { mode, started: false, reason });
    return json({ v: 1, started: false, mode, reason }, 202);
  };
  return async (req) => {
    try {
      if (req.method !== "POST") { const res = fail(405, "Use POST."); res.headers.set("Allow", "POST"); log(405); return res; }
      const cronSecret = deps.cronSecret ?? "";
      if (!deps.secret && !cronSecret) { log(503); return fail(503, "The worker is not configured."); }
      const header = req.headers.get("Authorization") ?? "";
      if (!header.startsWith("Bearer ")) { log(401); return fail(401, "Not authorised."); }
      const bearer = header.slice(7);
      // Both comparisons always run, so the time taken doesn't say which secret was close.
      const [isCron, isKick] = await Promise.all([cronSecret ? safeEqual(bearer, cronSecret) : false, deps.secret ? safeEqual(bearer, deps.secret) : false]);
      if (!isCron && !isKick) { log(401); return fail(401, "Not authorised."); }
      const text = await req.text();
      let mode: unknown;
      try { mode = text.length > 256 ? null : (JSON.parse(text) as { mode?: unknown })?.mode; } catch { mode = null; }
      if (typeof mode !== "string" || !(MODES as readonly string[]).includes(mode)) { log(400); return fail(400, "Send {\"mode\": \"instant\", \"batch-submit\" or \"batch-poll\"}."); }
      const chosen = mode as Mode;
      if (!isCron && cronSecret && chosen !== "instant") { log(403, { mode: chosen }); return fail(403, "This secret may start instant passes only."); }
      // P1-L12: with both secrets equal the split protects nothing (the kick secret would start every mode), so the batch
      // lanes don't start at all until the two differ. Instant passes still run.
      if (chosen !== "instant" && cronSecret && deps.secret && await safeEqual(cronSecret, deps.secret)) {
        console.error("inbox-worker: INBOX_CRON_SECRET equals INBOX_WORKER_SECRET; batch passes are refused");
        log(503, { mode: chosen });
        return fail(503, "The worker secrets are misconfigured.");
      }

      // The cheap reject: nothing reaches the database.
      const at = now();
      starts = starts.filter((t) => at - t < 60_000);
      if (running[chosen] >= ISOLATE_PASSES[chosen] || starts.length >= ISOLATE_STARTS_PER_MINUTE) return notStarted(chosen, "busy");

      // The pass lease, across isolates.
      const worker = deps.worker();
      let token: string;
      try {
        const lease = await worker.store.passBegin(chosen);
        if (!lease.started || !lease.token) return notStarted(chosen, lease.reason ?? "busy");
        token = lease.token;
      } catch { return notStarted(chosen, "unavailable"); }

      starts.push(at);
      running[chosen]++;
      deps.background(async () => {
        try { await runMode(chosen, worker); }
        catch (e) { console.error("inbox-worker pass failed", e instanceof Error ? e.name : "unknown"); }
        finally {
          running[chosen]--;
          try { await worker.store.passEnd(chosen, token); } catch { /* the lease runs out by itself */ }
        }
      });
      log(202, { mode: chosen });
      return json({ v: 1, started: true, mode: chosen }, 202);
    } catch (e) {
      console.error("inbox-worker unhandled", e instanceof Error ? e.name : "unknown");
      return fail(503, "The worker is unavailable.");
    }
  };
}
