/** The worker's database calls (docs/universal-inbox/PLAN.md §3): the queue and ledger RPCs of 20261218100100 and the
 *  worker RPCs of 20261218100300, behind one small typed class. The client is rpc-only, so this module, the handler and
 *  the pipeline run unchanged on PGlite in node tests and on the service client in production. Nothing here logs. */

import type { MenuList } from "../_shared/ai/choice.ts";
import type { StructuredData } from "../_shared/inbox/adapter.ts";
import type { MessagesBody } from "../_shared/inbox/model.ts";
import type { ItemDetails, VisibleTrip } from "../_shared/inbox/details.ts";
import type { EntityView, ReconcileRecord, RefKey } from "../_shared/inbox/reconcile.ts";
import type { GeneralSoFar } from "../_shared/inbox/router.ts";
import type { Rule } from "../_shared/inbox/rules.ts";
import type { SavedBefore } from "../_shared/inbox/same.ts";

export interface RpcClient {
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

/** An RPC refused or failed. `hint` is the database's error code (`stale_lease`, `invalid_request`), when it gave one. */
export class StoreError extends Error {
  readonly fn: string; readonly hint: string | null; readonly code: string | null;
  constructor(fn: string, error: unknown) {
    const e = (error ?? {}) as { hint?: unknown; code?: unknown };
    super(`${fn} failed`);
    this.name = "StoreError";
    this.fn = fn;
    this.hint = typeof e.hint === "string" ? e.hint : null;
    this.code = typeof e.code === "string" ? e.code : null;
  }
  /** The job isn't leased under that token any more: someone else owns it now. */
  get stale(): boolean { return this.hint === "stale_lease"; }
  /** inbox_reconcile_record: another import moved the entity first (reconcile again from its new version). */
  get staleEntity(): boolean { return this.hint === "stale_entity"; }
}

export type Job = {
  job_id: string; lease_token: string; import_id: string; owner_id: string; task_id: string | null; lane: "instant" | "overnight";
  stage: string; attempts: number; leased_until: string;
};

export type Json = Record<string, unknown>;

/** What `inbox_worker_load` answers (only the fields the pipeline reads). */
export type Loaded = {
  job: { id: string; attempts: number; lane: "instant" | "overnight"; carry: Carry | Kept | null };
  import: {
    id: string; owner_id: string; kind: "text" | "url" | "file"; channel: string; status: string; lane: string; content_hash: string;
    text_body: string | null; url: string | null; source: Json; captured_at: string | null; created_at: string;
  };
  attachment: {
    id: string; object_path: string; sniffed_mime: string; declared_mime: string; byte_size: number; page_count: number | null;
    sidecar_text: string | null;
  } | null;
  consent: boolean;
  settings: { smart_filing: boolean; auto_file: boolean };
  flags: Record<string, boolean>;
  ops: { breaker_open: boolean; model_classify: string; model_extract: string; model_escalate: string | null; usd_per_gbp: number | string };
  /** The owner's tier's task ceiling (20261218120000), for planning before a task is reserved. */
  ceiling_pence?: number | string | null;
  task: { id: string; state: string; lane: "instant" | "overnight"; ceiling_micro_usd: number; cost_micro_usd: number; ceiling_pence: number | string | null } | null;
  extraction: {
    version: number; kind: "det" | "model"; model: string | null; prompt_version: string | null; schema_version: string; domain: string;
    draft: unknown; evidence: unknown; validation: Json & { job_id?: string };
  } | null;
  actions: { ordinal: number; kind: string; state: string; payload: Json }[];
  related: Related[];
  shared_trips: { id: string; name: string; stops: string[]; plans: string[] }[];
  /** The owner's and their co-members' names, for the placeholder detector only (20261218160000; G-D1). Never stored or sent. */
  known_names?: string[];
};

export type { SavedBefore };
export type Related = {
  id: string; status: string; content_hash: string; url: string | null; created_at: string; domain: string | null;
  draft: unknown; evidence: unknown; trip_id: string | null;
};

/** The item a capture was started from, as its owner may change it now (inbox_worker_item). `facts` only when they may. */
export type OriginItem = { id: string; state: "ok" | "unknown" | "gone" | "view_only" | "archived"; facts: Record<string, unknown> | null };

/** What an overnight job keeps between the batch submit and the batch result (inbox_jobs.carry). */
export type Carry = { v: 1; batch_id: string; custom_id: string; spend_id: number; state: unknown; model: string; worst_micro_usd: number };
/** What a job waiting for another attempt keeps there instead (V2 UNI): what its paid calls have settled (router.ts). */
export type Kept = { v: 1; general: GeneralSoFar };

export type ActionRow = { ordinal: number; kind: string; payload: unknown; match: unknown; question: unknown; policy: "auto" | "review"; state: "proposed" | "approved" };
export type ExtractionRow = {
  kind: "det" | "model"; model: string | null; prompt_version: string | null; schema_version: string; domain: string;
  draft: unknown; evidence: unknown; validation: unknown; tokens_in: number; tokens_out: number; cost_micro_usd: number;
};

export type BatchRow = { batch_id: string; provider_batch_id: string | null; job_ids: string[]; created_at: string };

/** What inbox_reserve_for_job answers (20261218120000, unchanged by 20261221100000): a task to call the model under, or why
 *  the job ended its lease. `moved`: the task is in the other lane, so the job went there (a fallback, or the lane the
 *  import prefers). */
export type Reservation = {
  reserved: boolean; deferred: boolean; existing: boolean; task_id: string | null; lane: "instant" | "overnight" | null; moved: boolean;
  reason: string | null;
};

/** What inbox_worker_pass_begin answers. */
export type PassStart = { started: boolean; token: string | null; reason: "busy" | "rate" | null; retry_after_ms: number | null };

export type { MessagesBody, StructuredData };

export class WorkerStore {
  private readonly client: RpcClient;
  constructor(client: RpcClient) { this.client = client; }

  private async call<T>(fn: string, args: Record<string, unknown> = {}): Promise<T> {
    let r: { data: unknown; error: unknown };
    try { r = await this.client.rpc(fn, args); } catch (e) { throw new StoreError(fn, e); }
    if (r.error) throw new StoreError(fn, r.error);
    return r.data as T;
  }

  async claim(lane: "instant" | "overnight", limit: number, leaseSeconds: number): Promise<Job[]> {
    return (await this.call<Job[] | null>("inbox_claim_jobs", { p_lane: lane, p_limit: limit, p_lease_s: leaseSeconds })) ?? [];
  }
  load(job: Pick<Job, "job_id" | "lease_token">): Promise<Loaded> {
    return this.call("inbox_worker_load", { p_job: job.job_id, p_token: job.lease_token });
  }
  write(job: Pick<Job, "job_id" | "lease_token">, extraction: ExtractionRow | null, actions: ActionRow[], domain: string | null, duplicateOf: string | null): Promise<{ version: number | null; actions: { ordinal: number; id: string; state: string }[] }> {
    return this.call("inbox_worker_write", {
      p_job: job.job_id, p_token: job.lease_token, p_extraction: extraction, p_actions: actions, p_domain: domain, p_duplicate_of: duplicateOf,
    });
  }
  /** The typed drafts of the extraction this job wrote, in their slots (S2-09 `inbox_worker_write_drafts`, wired by S2-10). */
  writeDrafts(job: Pick<Job, "job_id" | "lease_token">, drafts: { ordinal: number; kind: string; draft: unknown }[]): Promise<unknown> {
    return this.call("inbox_worker_write_drafts", { p_job: job.job_id, p_token: job.lease_token, p_drafts: drafts });
  }
  /** V2 (20261225100000): the shared trips the owner can add to, and what was read about the import, for newer apps. Both are
   *  only called for an owner with the flag 'destinations' on. */
  async trips(job: Pick<Job, "job_id" | "lease_token">): Promise<VisibleTrip[]> {
    return (await this.call<VisibleTrip[] | null>("inbox_worker_trips", { p_job: job.job_id, p_token: job.lease_token })) ?? [];
  }
  details(job: Pick<Job, "job_id" | "lease_token">, details: ItemDetails): Promise<void> {
    return this.call("inbox_worker_details", { p_job: job.job_id, p_token: job.lease_token, p_details: details });
  }
  /** V2 UNI (20270101100000), only called while the owner has the general reading: the item the capture was started from, or
   *  null; what the same person's same content was understood as before, under the same versions; and what it is now. */
  originItem(job: Pick<Job, "job_id" | "lease_token">): Promise<OriginItem | null> {
    return this.call("inbox_worker_item", { p_job: job.job_id, p_token: job.lease_token });
  }
  /** 20270106100000: what the same person's other captures were saved as (waiting or accepted), newest first. */
  saved(job: Pick<Job, "job_id" | "lease_token">): Promise<SavedBefore[]> {
    return this.call("inbox_worker_saved", { p_job: job.job_id, p_token: job.lease_token });
  }
  /** 20270108100000 (A13): the lists the job's owner lets the AI see, as they may be sent now; null when there are none. */
  listMenu(job: Pick<Job, "job_id" | "lease_token">): Promise<MenuList[] | null> {
    return this.call("inbox_worker_list_menu", { p_job: job.job_id, p_token: job.lease_token });
  }
  understood(job: Pick<Job, "job_id" | "lease_token">, key: Record<string, string>): Promise<{ understanding: unknown; own: boolean } | null> {
    return this.call("inbox_worker_understood", { p_job: job.job_id, p_token: job.lease_token, p_key: key });
  }
  understand(job: Pick<Job, "job_id" | "lease_token">, key: Record<string, string>, understanding: unknown): Promise<void> {
    return this.call("inbox_worker_understand", { p_job: job.job_id, p_token: job.lease_token, p_key: key, p_understanding: understanding });
  }
  /** Ends the job; `status` is where the import ended (its live actions decide once there are any: S1-L11). */
  complete(job: Pick<Job, "job_id" | "lease_token">, status: string, charge: boolean, error: string | null): Promise<{ task_state: string | null; status?: string }> {
    return this.call("inbox_complete_job", { p_job: job.job_id, p_token: job.lease_token, p_status: status, p_charge: charge, p_error: error });
  }
  /** Stops every AI call until an operator starts them again (the breaker): the provider turned the account away. */
  stopAi(reason: string): Promise<unknown> {
    return this.call("inbox_set_breaker", { p_open: true, p_actor: "inbox-worker", p_reason: reason });
  }
  /** While the breaker is open because the provider turned the account away: true for one caller every 20 minutes, which
   *  may then send one capture's calls as a probe (inbox_breaker_probe_*). */
  probeClaim(): Promise<boolean> { return this.call("inbox_breaker_probe_claim", {}); }
  probeBind(task: string): Promise<boolean> { return this.call("inbox_breaker_probe_bind", { p_task: task }); }
  /** Ends the probe; when the provider answered, AI starts again for everyone. */
  probeEnd(task: string, ok: boolean): Promise<boolean> { return this.call("inbox_breaker_probe_end", { p_task: task, p_ok: ok }); }
  fail(job: Pick<Job, "job_id" | "lease_token">, error: string, retryable: boolean, retryAfterS: number | null): Promise<{ state: string }> {
    return this.call("inbox_fail_job", { p_job: job.job_id, p_token: job.lease_token, p_error: error, p_retryable: retryable, p_retry_after_s: retryAfterS });
  }
  defer(job: Pick<Job, "job_id" | "lease_token">, reason: string, delayS: number): Promise<unknown> {
    return this.call("inbox_defer_job", { p_job: job.job_id, p_token: job.lease_token, p_reason: reason, p_delay_s: delayS });
  }
  sweep(): Promise<unknown> { return this.call("inbox_sweep"); }
  /** The owner's learned rules and the automation read the policy step uses (S2-01 `inbox_rules_for`). */
  async rulesFor(owner: string): Promise<{ automation: boolean; rules: Rule[] }> {
    const r = await this.call<{ automation?: boolean; rules?: Rule[] } | null>("inbox_rules_for", { p_owner: owner });
    return { automation: r?.automation === true, rules: Array.isArray(r?.rules) ? r!.rules! : [] };
  }
  /** Notes that [rule] filed something (S2-01 `inbox_rule_used`). */
  ruleUsed(owner: string, rule: string): Promise<boolean> { return this.call("inbox_rule_used", { p_owner: owner, p_rule: rule }); }
  /** Reserves the job's AI task just before its first model request (lazy reservation, 20261218120000), preferring lane
   *  [prefer] (20261221100000; lane.ts). Without a preference the call is today's two-argument one: the job's own lane.
   *  A database without the third argument yet (PostgREST answers PGRST202: the migration, or its schema-cache reload, is
   *  still to come) gets the two-argument call, so deploying this worker first only delays lanes by task. */
  async reserveForJob(job: Pick<Job, "job_id" | "lease_token">, prefer: "instant" | "overnight" | null = null): Promise<Reservation> {
    const args = { p_job: job.job_id, p_token: job.lease_token };
    if (!prefer) return this.call<Reservation>("inbox_reserve_for_job", args);
    try { return await this.call<Reservation>("inbox_reserve_for_job", { ...args, p_prefer: prefer }); }
    catch (e) {
      if (e instanceof StoreError && e.code === "PGRST202") return this.call<Reservation>("inbox_reserve_for_job", args);
      throw e;
    }
  }
  /** The job's task when one is free in its own lane, else null and nothing has changed: for a call the import can do without. A
   *  database without the function (20270112100000) has none free. */
  async reserveIfFree(job: Pick<Job, "job_id" | "lease_token">): Promise<Reservation | null> {
    try { return await this.call<Reservation | null>("inbox_reserve_if_free", { p_job: job.job_id, p_token: job.lease_token }); }
    catch (e) { if (e instanceof StoreError && (e.code === "PGRST202" || e.code === "42883")) return null; throw e; }
  }
  /** The owner's entities known by any of [refs] (CONTRACT §15). */
  async reconcileLookup(owner: string, importId: string, refs: RefKey[]): Promise<EntityView[]> {
    return (await this.call<EntityView[] | null>("inbox_reconcile_lookup", { p_owner: owner, p_import: importId, p_refs: refs })) ?? [];
  }
  /** Records a reconciliation decision; `stale_entity` when another import moved the entity first. */
  reconcileRecord(owner: string, importId: string, record: ReconcileRecord): Promise<{ entity: string; version: number | null; relation: string; existing: boolean }> {
    return this.call("inbox_reconcile_record", { p_owner: owner, p_import: importId, p_record: record });
  }
  /** A pass lease for [mode] (S1-M2): at most so many at once, at most so often. */
  passBegin(mode: "instant" | "batch-submit" | "batch-poll"): Promise<PassStart> { return this.call("inbox_worker_pass_begin", { p_mode: mode }); }
  passEnd(mode: "instant" | "batch-submit" | "batch-poll", token: string): Promise<boolean> {
    return this.call("inbox_worker_pass_end", { p_mode: mode, p_token: token });
  }
  event(owner: string, importId: string, event: string, detail: Json): Promise<unknown> {
    return this.call("inbox_record_event", { p_owner: owner, p_import: importId, p_actor: "system", p_event: event, p_detail: detail });
  }

  // The ledger.
  begin(task: string, model: string, mode: "standard" | "batch", maxCostMicroUsd: number): Promise<{ allowed: boolean; spend_id: number | null; reason: string | null; remaining_micro_usd: number }> {
    return this.call("clearlist_ai_call_begin", { p_task: task, p_model: model, p_mode: mode, p_max_cost_micro_usd: Math.max(1, Math.ceil(maxCostMicroUsd)) });
  }
  end(spend: number, usage: { tokensIn: number; tokensOut: number; cacheRead: number; cacheWrite: number }, costMicroUsd: number | null): Promise<unknown> {
    return this.call("clearlist_ai_call_end", {
      p_spend: spend, p_tokens_in: usage.tokensIn, p_tokens_out: usage.tokensOut, p_cache_read_tokens: usage.cacheRead,
      p_cache_write_tokens: usage.cacheWrite, p_cost_micro_usd: costMicroUsd === null ? null : Math.ceil(costMicroUsd),
    });
  }

  // The overnight lane.
  setCarry(job: Pick<Job, "job_id" | "lease_token">, carry: Carry | Kept | null): Promise<void> {
    return this.call("inbox_worker_set_carry", { p_job: job.job_id, p_token: job.lease_token, p_carry: carry });
  }
  batchOpen(jobIds: string[]): Promise<string> { return this.call("inbox_worker_batch_open", { p_job_ids: jobIds }); }
  batchMark(batch: string, state: "submitted" | "ended" | "failed", providerBatchId: string | null = null): Promise<void> {
    return this.call("inbox_worker_batch_mark", { p_batch: batch, p_state: state, p_provider_batch_id: providerBatchId });
  }
  async batchList(state: "preparing" | "submitted"): Promise<BatchRow[]> {
    return (await this.call<BatchRow[] | null>("inbox_worker_batch_list", { p_state: state })) ?? [];
  }
  async batchJobs(batch: string): Promise<(Job & { carry: Carry | null })[]> {
    return (await this.call<(Job & { carry: Carry | null })[] | null>("inbox_worker_batch_jobs", { p_batch: batch })) ?? [];
  }
}
