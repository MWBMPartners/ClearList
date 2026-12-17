// The instant-worker kick (docs/universal-inbox/PLAN.md §0 decision 2). inbox-ingest and inbox-api call it through
// EdgeRuntime.waitUntil after the response is ready, when an import waits on the instant lane.
//
// S1-07 ships a no-op stub. S1-08 (the worker) replaces the body: run, or invoke over HTTP, one pass of the
// instant lane (claim up to 5 jobs, stop claiming after 110 s of wall clock). Keep these rules:
//   - It takes no owner and no import: the worker claims globally, so a kick can never name whose data to touch.
//   - It never throws into the caller (callers also catch), and it logs no user content.
//   - A kick is only a hint. pg_cron's sweep and the minute pg_net call still run every job, so a lost kick
//     delays work but never loses it.

/** Starts one instant-lane worker pass. */
export type KickHook = () => Promise<void>;

/** The S1-08 hook. Until then it does nothing. */
export const kickInstantWorker: KickHook = async () => {};
