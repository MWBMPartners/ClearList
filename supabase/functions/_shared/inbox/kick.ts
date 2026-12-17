// The instant-worker kick (docs/universal-inbox/PLAN.md §0 decision 2). inbox-ingest and inbox-api call it through
// EdgeRuntime.waitUntil after the response is ready, when an import waits on the instant lane.
//
// It asks the inbox-worker function for one instant-lane pass over HTTP, so the pass has its own wall clock rather than
// borrowing the caller's: POST <SUPABASE_URL>/functions/v1/inbox-worker with the shared secret INBOX_WORKER_SECRET. The worker
// answers 202 at once and runs the pass in the background. Rules (S1-07):
//   - It takes no owner and no import: the worker claims globally, so a kick can never name whose data to touch.
//   - It never throws into the caller (callers also catch), and it logs no user content: one line with an outcome code.
//   - A kick is only a hint. pg_cron's sweep and the minute pg_net call still run every job, so a lost kick
//     delays work but never loses it. Without SUPABASE_URL and INBOX_WORKER_SECRET on the calling function it does nothing.

/** Starts one instant-lane worker pass. */
export type KickHook = () => Promise<void>;

export type KickConfig = { url: string; secret: string; fetch: typeof fetch; timeoutMs?: number };

const SENT = "sent", UNCONFIGURED = "unconfigured", FAILED = "failed";

/** A kick that posts to [config] (resolved at each call, so a missing secret is noticed then). */
export function createKick(config: () => KickConfig | null, report: (outcome: string) => void = () => {}): KickHook {
  return async () => {
    try {
      const c = config();
      if (!c || !c.url || !c.secret) return report(UNCONFIGURED);
      const res = await c.fetch(c.url, {
        method: "POST", headers: { "Content-Type": "application/json", Authorization: `Bearer ${c.secret}` },
        body: JSON.stringify({ mode: "instant" }), signal: AbortSignal.timeout(c.timeoutMs ?? 5000),
      });
      await res.body?.cancel();
      report(res.status === 202 ? SENT : `${FAILED}:${res.status}`);
    } catch { try { report(FAILED); } catch { /* nothing to tell */ } }
  };
}

function fromEnv(): KickConfig | null {
  const env = (globalThis as unknown as { Deno?: { env?: { get(name: string): string | undefined } } }).Deno?.env;
  const base = env?.get("SUPABASE_URL"), secret = env?.get("INBOX_WORKER_SECRET");
  if (!base || !secret) return null;
  return { url: `${base.replace(/\/+$/, "")}/functions/v1/inbox-worker`, secret, fetch: (...a) => fetch(...a) };
}

/** The production hook: the worker's URL from SUPABASE_URL, the secret from INBOX_WORKER_SECRET. */
export const kickInstantWorker: KickHook = createKick(fromEnv, outcome => console.log(JSON.stringify({ fn: "inbox-kick", outcome })));
