/** The overnight lane (docs/universal-inbox/PLAN.md §3): at 01:00 UTC `batch-submit` claims overnight jobs with a 26 hour
 *  lease, runs each one's stages up to the extraction call, and sends every extraction request in one Message Batches
 *  request (`custom_id` = the job id). Every 15 minutes `batch-poll` reads the ended batches and finishes each job from its
 *  result, found by `custom_id`, never by position. No completion time is promised: a batch can take up to 24 hours.
 *
 *  The ledger brackets a batch request as it does a standard call: clearlist_ai_call_begin at submit (the request's worst
 *  case at batch prices, held against the task and the global caps), clearlist_ai_call_end when the result is read. What a job
 *  needs in between is kept on the job (`inbox_jobs.carry`), so it goes with the import and its owner's account.
 *
 *  A request that errors or expires is retried the next night (the job goes back to pending), and goes to review after the
 *  second night, with no charge. The provider's client here is the simulated Message Batches API unless live mode is set. */

import { logCode } from "../_shared/log.ts";
import { withMenuNow } from "../_shared/ai/choice.ts";
import { accountFault } from "../_shared/ai/provider.ts";
import type { OvernightState } from "../_shared/inbox/router.ts";
import { resumeOvernight, routeOvernight } from "../_shared/inbox/router.ts";
import { inboxRefusal, type MessagesBody, type ModelResult } from "../_shared/inbox/model.ts";
import {
  beforePaidStep, callUsage, emptySummary, finalize, guarded, type JobOutcome, type PassSummary, prepare, routeFromStored, tally, type WorkerDeps,
  AiHeld, ConsentHeld, OverCeiling, Unrunnable,
} from "./pipeline.ts";
import { keptOf } from "./items.ts";
import { type Carry, type Job, StoreError } from "./store.ts";

export const OVERNIGHT = { limit: 50, rounds: 4, leaseSeconds: 93_600, nights: 2, lostAfterMs: 3_600_000 } as const;

type Entry = { job: Job; spendId: number; state: OvernightState; body: MessagesBody };

const ZERO = { tokensIn: 0, tokensOut: 0, cacheRead: 0, cacheWrite: 0 };
const log = (deps: WorkerDeps, line: Record<string, string | number | boolean>) => { try { deps.log?.({ fn: "inbox-worker", ...line }); } catch { /* a logger never stops a job */ } };

/** Begins the ledger call for a batch request under [task] (the job's, reserved by the Meter before its first model
 *  request), or throws what the database refused with. */
async function beginBatch(deps: WorkerDeps, task: string | null, body: MessagesBody, worstMicroUsd: number): Promise<number> {
  if (task === null) throw new Unrunnable("task_missing");
  // The client refuses a whole batch for one bad request, so each is checked before it joins one.
  const refused = inboxRefusal(body);
  if (refused) throw new Unrunnable(refused);
  const begun = await deps.store.begin(task, body.model, "batch", worstMicroUsd);
  if (begun.allowed && begun.spend_id !== null) return begun.spend_id;
  switch (begun.reason) {
    case "consent_required": throw new ConsentHeld();
    case "task_ceiling": throw new OverCeiling();
    case "task_not_reserved": throw new Unrunnable("task_not_reserved");
    default: throw new AiHeld(begun.reason ?? "ai_held", begun.reason === "global_monthly_cap" ? 3600 : 300);
  }
}

/** Stages load to route for one overnight job. A job that settles without a batch (a deterministic parse, a review, a
 *  reconciliation before the paid step) is finished here; one that needs the model joins [entries]. Its task is reserved
 *  just before its first model request (a model classification, or the batch request's count), never before. */
async function prepareOvernight(job: Job, deps: WorkerDeps, entries: Entry[]): Promise<JobOutcome> {
  return await guarded(job, deps, async () => {
    const p = await prepare(job, deps);
    if (!p.ok) return p.outcome;
    const settled = await beforePaidStep(p.ctx, deps, "overnight");
    if (settled) return settled;
    deps.trace?.("route");
    if (p.ctx.loaded.extraction) return finalize(p.ctx, routeFromStored(p.ctx.loaded), deps, true);
    const step = await routeOvernight(p.ctx.input, p.ctx.routerDeps);
    if (step.kind === "done") return finalize(p.ctx, step.result, deps, false);
    if (!p.ctx.loaded.consent) throw new ConsentHeld();
    const spendId = await beginBatch(deps, await p.ctx.meter.ensureTask(), step.body, step.state.worstMicroUsd);
    entries.push({ job, spendId, state: step.state, body: step.body });
    return { kind: "batched" };
  });
}

const carryOf = (e: Entry, batchId: string): Carry =>
  ({ v: 1, batch_id: batchId, custom_id: e.job.job_id, spend_id: e.spendId, state: e.state, model: e.body.model, worst_micro_usd: e.state.worstMicroUsd });

/** [e] as it may be sent now. A night's requests are made one after another and sent together, minutes later: a list locked in between,
 *  or the agreement withdrawn, comes off its request here. If that can't be asked, no list goes. */
async function asOfNow(deps: WorkerDeps, e: Entry): Promise<Entry> {
  const { menu, ...state } = e.state;
  if (!menu) return e;
  const lists = await deps.store.listMenu(e.job).catch((err) => { if (err instanceof StoreError && err.stale) throw err; return null; });
  const now = withMenuNow(e.body, menu, (lists ?? []).map((l) => l.id));
  return { ...e, body: now.body, state: now.ids ? e.state : state };
}

/** Sends [entries] as one Message Batches request. On success the jobs stay leased for the poller; on a refusal their ledger
 *  calls end and they are retried (the attempt is used). */
async function submitEntries(deps: WorkerDeps, entries: Entry[], summary: PassSummary): Promise<void> {
  const { store, client } = deps;
  const live: Entry[] = [];
  const batchId = await store.batchOpen(entries.map((e) => e.job.job_id));
  for (const made of entries) {
    try { const e = await asOfNow(deps, made); await store.setCarry(e.job, carryOf(e, batchId)); live.push(e); }
    catch (err) { if (err instanceof StoreError && err.stale) { summary.batched--; summary.stale++; } else throw err; }
  }
  if (live.length === 0) { await store.batchMark(batchId, "failed"); return; }
  const sent = await client.submitBatch(live.map((e) => ({ customId: e.job.job_id, body: e.body })));
  if (!sent.ok) {
    // A timeout may have created the batch anyway, so what it would cost stays held; any other refusal cost nothing.
    for (const e of live) {
      await store.end(e.spendId, ZERO, sent.error === "timeout" ? null : 0);
      try { await store.setCarry(e.job, keptOf(carryOf(e, batchId))); } catch { /* the lease is gone: nothing to clear */ }
      summary.batched--;
      // The account was turned away: the item waits for an operator without using an attempt.
      if (accountFault(sent.error)) { await store.defer(e.job, "provider_account", 3600).catch(() => null); summary.deferred++; continue; }
      const r = await store.fail(e.job, `batch_${sent.error}`, sent.retryable, sent.retryAfterS).catch(() => null);
      if (r?.state === "dead") summary.dead++; else summary.retried++;
    }
    if (accountFault(sent.error)) await store.stopAi("provider_account").catch(() => null);
    await store.batchMark(batchId, "failed");
    log(deps, { event: "batch_refused", error: sent.error, requests: live.length });
    return;
  }
  await store.batchMark(batchId, "submitted", sent.batchId);
  log(deps, { event: "batch_submitted", requests: live.length });
}

/** The 01:00 UTC pass: claim overnight jobs, prepare each, submit one batch. Never throws. */
export async function submitOvernight(deps: WorkerDeps): Promise<PassSummary> {
  const summary = emptySummary("batch-submit");
  try { await deps.store.sweep(); } catch { /* the cron job sweeps too */ }
  const entries: Entry[] = [];
  for (let round = 0; round < OVERNIGHT.rounds; round++) {
    let jobs: Job[];
    try { jobs = await deps.store.claim("overnight", OVERNIGHT.limit, OVERNIGHT.leaseSeconds); }
    catch { summary.stopped = "claim_failed"; break; }
    if (jobs.length === 0) break;
    summary.claimed += jobs.length;
    for (let i = 0; i < jobs.length; i += 5) {
      for (const o of await Promise.all(jobs.slice(i, i + 5).map((j) => prepareOvernight(j, deps, entries)))) tally(summary, o);
    }
  }
  if (entries.length > 0) {
    try { await submitEntries(deps, entries, summary); }
    catch (e) { log(deps, { event: "submit_failed", code: e instanceof StoreError ? logCode(e.hint ?? e.code) : "unknown" }); summary.unavailable += entries.length; summary.batched -= entries.length; }
  }
  return summary;
}

// ---------------------------------------------------------------- polling

/** One job of an ended batch: end its ledger call, then finish it from its result. */
async function resolve(job: Job & { carry: Carry | null }, result: ModelResult, deps: WorkerDeps): Promise<JobOutcome> {
  const { store } = deps;
  return await guarded(job, deps, async () => {
    const carry = job.carry;
    if (!carry) { await store.defer(job, "batch_lost", 60); return { kind: "deferred", reason: "batch_lost" }; }
    // The request's ledger call ends first, with what the result says it used: the money was spent whatever happens next.
    const { usage, cost } = callUsage(result, "batch");
    await store.end(carry.spend_id, usage, cost);
    const p = await prepare(job, deps);
    if (!p.ok) return p.outcome;
    deps.trace?.("route");
    if (p.ctx.loaded.extraction) return finalize(p.ctx, routeFromStored(p.ctx.loaded), deps, true);
    const step = await resumeOvernight(p.ctx.input, carry.state as OvernightState, result, p.ctx.routerDeps);
    if (step.kind === "batch") {
      // A second reading: its own request, in its own batch, read at a later poll. If the money or a pause stops it, the first
      // reading stands and a person reviews it, rather than waiting for a later day.
      let spendId: number;
      try { spendId = await beginBatch(deps, await p.ctx.meter.ensureTask(), step.body, step.state.worstMicroUsd); }
      catch (e) {
        if (step.otherwise && (e instanceof AiHeld || e instanceof OverCeiling)) return finalize(p.ctx, step.otherwise, deps, false);
        throw e;
      }
      const sent = emptySummary("batch-submit");
      sent.batched = 1;
      await submitEntries(deps, [{ job, spendId, state: step.state, body: step.body }], sent);
      return sent.batched > 0 ? { kind: "batched" } : sent.dead > 0 ? { kind: "dead", error: "batch_refused" } : sent.stale > 0 ? { kind: "stale" } : { kind: "retry", error: "batch_refused" };
    }
    if (step.result.status === "failed") {
      // Errored or expired: the next night's batch retries it; after the second night it goes to review, with no charge.
      const error = `batch_${result.ok ? "error" : result.error}`;
      if (job.attempts < OVERNIGHT.nights && step.result.retryable) {
        await store.setCarry(job, keptOf(carry));
        const r = await store.fail(job, error, true, null);
        return r.state === "dead" ? { kind: "dead", error } : { kind: "retry", error };
      }
      await store.setCarry(job, null);
      await store.write(job, null, [], step.result.domain, null);
      await store.complete(job, "needs_review", false, "batch_failed");
      return { kind: "completed", status: "needs_review", charged: false };
    }
    return finalize(p.ctx, step.result, deps, false);
  });
}

/** Jobs a lost batch left leased go back to the queue; their calls end, and what they might have cost stays held. */
async function release(deps: WorkerDeps, batchId: string, reason: string): Promise<number> {
  const { store } = deps;
  let n = 0;
  for (const job of await store.batchJobs(batchId)) {
    try {
      if (job.carry) await store.end(job.carry.spend_id, ZERO, null);
      await store.setCarry(job, keptOf(job.carry));
      await store.defer(job, reason, 60);
      n++;
    } catch (e) { if (!(e instanceof StoreError)) throw e; }
  }
  return n;
}

/** The 15-minute pass: finish the jobs of every batch the provider has ended. Never throws. */
export async function pollOvernight(deps: WorkerDeps): Promise<PassSummary> {
  const { store, client } = deps;
  const summary = emptySummary("batch-poll");
  try {
    for (const b of await store.batchList("preparing")) {
      // A submit that died before the provider answered: its jobs are requeued.
      if (deps.now() - Date.parse(b.created_at) < OVERNIGHT.lostAfterMs) continue;
      summary.deferred += await release(deps, b.batch_id, "batch_lost");
      await store.batchMark(b.batch_id, "failed");
    }
    for (const b of await store.batchList("submitted")) {
      if (!b.provider_batch_id) continue;
      const polled = await client.pollBatch(b.provider_batch_id);
      if (!polled.ok) {
        // A batch the provider doesn't know (or has dropped) is lost; a passing error is tried again at the next poll.
        if (!polled.retryable || polled.error === "expired") { summary.deferred += await release(deps, b.batch_id, "batch_lost"); await store.batchMark(b.batch_id, "failed"); }
        continue;
      }
      if (polled.status === "in_progress") continue;
      const jobs = await store.batchJobs(b.batch_id);
      summary.claimed += jobs.length;
      const missing: ModelResult = { ok: false, error: "expired", retryable: true, retryAfterS: null };
      for (let i = 0; i < jobs.length; i += 5) {
        const outcomes = await Promise.all(jobs.slice(i, i + 5).map((j) => resolve(j, polled.results.get(j.job_id) ?? missing, deps)));
        for (const o of outcomes) tally(summary, o);
      }
      await store.batchMark(b.batch_id, "ended");
    }
  } catch (e) {
    log(deps, { event: "poll_failed", code: e instanceof StoreError ? logCode(e.hint ?? e.code) : "unknown" });
    summary.stopped = "claim_failed";
  }
  log(deps, { event: "pass", mode: "batch-poll", claimed: summary.claimed, completed: summary.completed, retried: summary.retried, dead: summary.dead });
  return summary;
}
