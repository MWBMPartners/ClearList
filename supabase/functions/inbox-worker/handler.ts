/** The inbox-worker handler (docs/universal-inbox/PLAN.md §0 decision 2, §3): one POST starts one worker pass and answers 202
 *  at once, because pg_net's call times out at 5 seconds and a pass takes up to 150: the pass runs in the background
 *  (EdgeRuntime.waitUntil in production). The caller is authenticated by a shared secret in the bearer header, compared in
 *  constant time, never by a user session: pg_cron (through pg_net and Vault), the ingest function's kick and the app's
 *  manual kick (through inbox-api) are the callers, and none of them carries user data in the request.
 *
 *    POST {"mode": "instant" | "batch-submit" | "batch-poll"}  ->  202 {"v":1,"started":true,"mode":...}
 *
 *  Errors are {error, message}: 405, 401 (a wrong secret), 400 (a bad body) and 503 (no secret configured on the function:
 *  the worker is off until the owner sets one). One log line per request: status and mode. Never content. */

import { json } from "../_shared/http.ts";
import { pollOvernight, submitOvernight } from "./batch.ts";
import { type PassSummary, runInstant, type WorkerDeps } from "./pipeline.ts";

export const MODES = ["instant", "batch-submit", "batch-poll"] as const;
export type Mode = (typeof MODES)[number];

export interface WorkerHandlerDeps {
  /** INBOX_WORKER_SECRET; empty or missing means the function is not configured. */
  secret: string;
  worker: () => WorkerDeps;
  /** EdgeRuntime.waitUntil in production. */
  background: (start: () => Promise<void>) => void;
}

const log = (status: number, fields: Record<string, string | number | boolean> = {}) => console.log(JSON.stringify({ fn: "inbox-worker", status, ...fields }));
const fail = (status: number, message: string) => json({ error: status === 401 ? "unauthenticated" : status === 503 ? "unconfigured" : "invalid_request", message }, status);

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
  return async (req) => {
    try {
      if (req.method !== "POST") { const res = fail(405, "Use POST."); res.headers.set("Allow", "POST"); log(405); return res; }
      if (!deps.secret) { log(503); return fail(503, "The worker is not configured."); }
      const header = req.headers.get("Authorization") ?? "";
      if (!header.startsWith("Bearer ") || !(await safeEqual(header.slice(7), deps.secret))) { log(401); return fail(401, "Not authorised."); }
      const text = await req.text();
      let mode: unknown;
      try { mode = text.length > 256 ? null : (JSON.parse(text) as { mode?: unknown })?.mode; } catch { mode = null; }
      if (typeof mode !== "string" || !(MODES as readonly string[]).includes(mode)) { log(400); return fail(400, "Send {\"mode\": \"instant\", \"batch-submit\" or \"batch-poll\"}."); }
      const chosen = mode as Mode;
      deps.background(async () => {
        try { await runMode(chosen, deps.worker()); }
        catch (e) { console.error("inbox-worker pass failed", e instanceof Error ? e.name : "unknown"); }
      });
      log(202, { mode: chosen });
      return json({ v: 1, started: true, mode: chosen }, 202);
    } catch (e) {
      console.error("inbox-worker unhandled", e instanceof Error ? e.name : "unknown");
      return fail(503, "The worker is unavailable.");
    }
  };
}
