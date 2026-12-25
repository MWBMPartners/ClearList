/** The Smart Inbox worker pipeline (docs/universal-inbox/PLAN.md §1 and §3). For each leased job it runs the stages in
 *  order, and each stage is idempotent, so a crash at any point and a rerun leave one extraction, one action set and one
 *  charge:
 *    load, consent, object, route, validate, match, policy, write, audit, complete
 *  `complete` is one RPC (inbox_complete_job): the import's status, settle or release of the task, and the job done, in one
 *  transaction. A model call is only ever made through the Meter below, which brackets it with clearlist_ai_call_begin and
 *  clearlist_ai_call_end, so the breaker, the caps, the AI flag and the consent are checked by the database before every call.
 *  Nothing here logs content: log lines hold codes and counts, audit events hold ids, codes and counts.
 *
 *  Why a job ends the way it does:
 *    - the database or Storage can't answer: the lease is left to expire (or the job is deferred), the sweep requeues it;
 *    - the object isn't stored yet (the client may still be uploading): deferred, no attempt used, for up to a day;
 *    - AI is paused (breaker, global cap, flag) or time is short: deferred, no attempt used, nothing charged;
 *    - the model fails (429, 5xx, timeout): the attempt is used, with backoff, then dead-lettered and the task released;
 *    - no consent: the import is held as consent_held and no model is called;
 *    - no task left this month: the import is held as quota_held, but only once it needs the model. The task is reserved
 *      lazily (S1-15, 20261218120000): the deterministic route runs first, and the Meter reserves just before the first
 *      model request (inbox_reserve_for_job), so a JSON-LD recipe never uses a task, and a link, which is described when
 *      one is free, gives it back uncounted;
 *    - the task's lane depends on what the import is (20261221100000, lane.ts): on the instant lane the reservation asks for
 *      the lane the import prefers, and one reserved overnight moves the job to tonight's batch (as a full lane's fallback
 *      does), so a receipt waits for the night and a booking change is read at once.
 *  Reconciliation (CONTRACT §15) runs before the paid step (a repeat delivery, or a cancellation or a refund the rules can
 *  read, settles with no model call) and after it (an update, a repeat, or something new). When it can't answer, the S1-08
 *  amendment guard stands in for it. */

import { logCode } from "../_shared/log.ts";
import { type CallUsage, sumAttempts, ZERO } from "../_shared/ai/ledger.ts";
import { accountFault } from "../_shared/ai/provider.ts";
import {
  type AdapterRegistry, type DomainDraft, type EvidenceMap, type ExtractionInput, inputFromItem, type ProposedAction, SLICE_DOMAINS,
  type SliceDomain, type StructuredData,
} from "../_shared/inbox/adapter.ts";
import type { InboxActionPayload, InboxEnvelope, InboxItem } from "../_shared/inbox/contract.ts";
import { estimateInputTokens, type Lane, worstCaseMicroUsd } from "../_shared/inbox/cost.ts";
import { type Candidate, factsOf, matchDraft, type MatchResult, matchRecord, tripFacts } from "../_shared/inbox/match.ts";
import { type BatchPoll, type MessagesBody, MODEL_TIMEOUT_MS, type ModelClient, type ModelResult } from "../_shared/inbox/model.ts";
import { preferredLane } from "../_shared/inbox/lane.ts";
import { detailsOf } from "../_shared/inbox/details.ts";
import { domainHint } from "../_shared/inbox/item-type.ts";
import { knownProvider } from "../_shared/inbox/providers.ts";
import { decideRules, scopesOf } from "../_shared/inbox/rules.ts";
import { policyDomainOf, type ReceiptDraft } from "../_shared/inbox/adapter.ts";
import { allocateIds, decide, type Decision, fromRoute, type PolicyInput } from "../_shared/inbox/policy.ts";
import { PROMPT_VERSION } from "../_shared/inbox/prompts.ts";
import {
  reconcile, type ReconcileDecision, type ReconcileDeps, type ReconcileGates, type ReconcileInput, recordFor,
} from "../_shared/inbox/reconcile.ts";
import { type ChangeDraft, SCHEMA_VERSION, SCHEMAS } from "../_shared/inbox/schemas.ts";
import { type ChangeRoute, type Extraction, type RouteResult, routeChange, routeImport } from "../_shared/inbox/router.ts";
import { ALL_ADAPTERS, proposeBareLink, proposeKeptLines } from "../_shared/inbox/adapters/index.ts";
import { proposeReceipt } from "../_shared/inbox/adapters/receipt.ts";
import { describedBefore, describedRow, detailsForSaved, type General, generalFor, itemActions } from "./items.ts";
import { allocateSiblings, hasAdapter, proposeActions, siblingRows, typedProposals, writeTypedDrafts } from "./domains.ts";
import { type InboxStorage, StorageUnavailable } from "../_shared/inbox/storage.ts";
import type { PurgeResult } from "../_shared/inbox/purge.ts";
import { normalizeLink } from "../_shared/safe-fetch/address.ts";
import { type ActionRow, type ExtractionRow, type Job, type Loaded, type Reservation, StoreError, type WorkerStore } from "./store.ts";
import { isObject } from "../_shared/json.ts";

// ---------------------------------------------------------------- dependencies and outcomes

export const STAGES = ["load", "consent", "object", "route", "validate", "match", "policy", "write", "audit", "complete"] as const;
export type Stage = (typeof STAGES)[number];

export interface WorkerDeps {
  store: WorkerStore;
  storage: InboxStorage;
  client: ModelClient;
  /** The shared page's JSON-LD and metadata through the SSRF-safe fetcher; null when it can't be read. Never throws. */
  fetchPage: (url: string) => Promise<StructuredData | null>;
  now: () => number;
  /** Waits this many milliseconds (setTimeout when left out). */
  wait?: (ms: number) => Promise<void>;
  newUuid: () => string;
  adapters?: AdapterRegistry;
  /** D6: the domain's benchmark threshold is met (S2-15's report approved). Off until then, so nothing auto-files. */
  thresholdMet?: boolean;
  /** The wall-clock instant after which no model call may start (the Edge limit less the call's own timeout). */
  deadlineAt?: number;
  trace?: (stage: Stage) => void;
  /** Codes and counts only. */
  log?: (line: Record<string, string | number | boolean>) => void;
  /** Drains the retention purge queue through the Storage API (`drainStoragePurge`, CONTRACT §16.4); an instant pass runs
   *  it once its jobs are done. */
  purge?: () => Promise<PurgeResult>;
  /** The Smart Inbox notifier (`runNotify`, notify.ts; CONTRACT §16.6): an instant pass runs it once its jobs and the purge
   *  are done. It throttles itself and never throws. */
  notify?: () => Promise<unknown>;
}

export type JobOutcome =
  | { kind: "completed"; status: string; charged: boolean }
  | { kind: "deferred"; reason: string }
  | { kind: "retry"; error: string }
  | { kind: "dead"; error: string }
  | { kind: "batched" }
  | { kind: "stale" }
  | { kind: "unavailable" };

/** A model call can't start now, and nothing is charged: the job is deferred without using an attempt. */
export class AiHeld extends Error {
  readonly reason: string; readonly delayS: number;
  constructor(reason: string, delayS = 300) { super(reason); this.name = "AiHeld"; this.reason = reason; this.delayS = delayS; }
}
/** No consent (the database says so, or the load did). */
export class ConsentHeld extends Error { constructor() { super("consent_required"); this.name = "ConsentHeld"; } }
/** The task's ceiling can't take the call: the import goes to review with no charge. */
export class OverCeiling extends Error { constructor() { super("task_ceiling"); this.name = "OverCeiling"; } }
/** The job can never run (its task is gone, its object was purged): dead-lettered. */
export class Unrunnable extends Error {
  readonly code: string;
  constructor(code: string) { super(code); this.name = "Unrunnable"; this.code = code; }
}
/** The operator paused the import's domain (flag 'pause:<domain>', CONTRACT §16.1): no model reads it; the import goes to
 *  review, uncharged. */
export class DomainPaused extends Error {
  readonly domain: string;
  constructor(domain: string) { super("domain_paused"); this.name = "DomainPaused"; this.domain = domain; }
}
/** inbox_reserve_for_job ended the job's lease itself: the import is quota_held (no task left this month), the job moved to
 *  the lane the reservation fell back to, or it waits for the next UTC day (its capture key's daily cap). Nothing more to do. */
export class ReservationEnded extends Error {
  readonly outcome: JobOutcome;
  constructor(outcome: JobOutcome) { super("reservation_ended"); this.name = "ReservationEnded"; this.outcome = outcome; }
}

const HELD_DELAYS: Record<string, number> = { ai_disabled: 300, breaker_open: 300, provider_account: 900, global_daily_cap: 1800, global_monthly_cap: 3600, account_unavailable: 3600 };

function heldFor(reason: string | null): Error {
  switch (reason) {
    case "consent_required": return new ConsentHeld();
    case "task_ceiling": return new OverCeiling();
    case "task_not_reserved": return new Unrunnable("task_not_reserved");
    default: return new AiHeld(reason ?? "ai_held", HELD_DELAYS[reason ?? ""] ?? 300);
  }
}

/** The provider turned the account away (its key, its credit): nothing about this item, and no later attempt can do better
 *  until an operator acts. Every AI call stops (the breaker, which the operator's monitor shows with this reason) and the
 *  item waits without using an attempt: nothing is lost, and nothing is asked again meanwhile. */
export async function providerStopped(store: Pick<WorkerStore, "stopAi">): Promise<never> {
  try { await store.stopAi("provider_account"); } catch { /* the item still waits; the next one tries the stop again */ }
  throw new AiHeld("provider_account", HELD_DELAYS.provider_account);
}

// ---------------------------------------------------------------- the ledger around every model call

/** Usage and cost of a finished call, for clearlist_ai_call_end. A timeout may still bill, so its cost is unknown (the
 *  maximum stays held); a model the catalog doesn't price keeps the maximum too. */
export function callUsage(r: ModelResult, mode: "standard" | "batch"): { usage: CallUsage; cost: number | null } {
  if (!r.ok) return { usage: ZERO, cost: r.error === "timeout" ? null : 0 };
  return sumAttempts(r.reply.attempts, mode);
}

/** The model client the router sees for one job: every standard call is begun and ended in the ledger, so the database's
 *  consent, flag, breaker and cap checks run before it, and what it cost is recorded after it. A refusal throws; the
 *  pipeline turns it into a deferral (AI paused), a hold (no consent) or a review (over the ceiling). */
export type MeterOptions = {
  consent: boolean;
  /** Why AI is paused as the load saw it (the breaker, the ai flag), or null. The database decides at each call; this only
   *  keeps content from being sent to a count endpoint while it is. */
  paused: string | null;
  deadlineAt?: number;
  now: () => number;
  /** Reserves the job's AI task (inbox_reserve_for_job) the first time a model request needs one; without it a job with no
   *  task can't call the model. */
  reserve?: () => Promise<Reservation>;
  /** Domains the operator paused (flags 'pause:<domain>'): a request to extract one of them is never sent. */
  pausedDomains?: readonly string[];
};

const SCHEMA_TASK = new Map<unknown, string>(Object.entries(SCHEMAS).map(([task, schema]) => [schema, task]));
/** The import domain a model request extracts, when its task names one (a domain's extraction, or a guided one-pass
 *  read of a domain the rules classified); null for a classification, an unguided one-pass read, a change reading or
 *  the general reading. */
export function requestDomain(body: MessagesBody): string | null {
  const task = SCHEMA_TASK.get((body as { output_config?: { format?: { schema?: unknown } } }).output_config?.format?.schema);
  if (!task || task === "classify" || task === "combined" || task === "change" || task === "understand") return null;
  return task.startsWith("combined_") ? task.slice("combined_".length) : task;
}
/** The domains paused for this job's owner, from the load's flags. */
export const pausedDomainsOf = (l: Loaded): string[] =>
  Object.entries(l.flags).filter(([key, on]) => on && key.startsWith("pause:")).map(([key]) => key.slice("pause:".length));

export class Meter implements ModelClient {
  readonly mode: ModelClient["mode"];
  /** The last input count the router asked for: the call it precedes is the one it counted. */
  private counted = 0;
  private hint: { pdfPages?: number | null } = {};
  lastFailure: string | null = null;
  calls = 0;
  /** True once this run reserved the job's task itself (it had none when it was loaded). */
  reservedNow = false;
  private readonly raw: ModelClient;
  private readonly store: WorkerStore;
  private task: string | null;
  private readonly opts: MeterOptions;
  constructor(raw: ModelClient, store: WorkerStore, task: string | null, opts: MeterOptions) {
    this.raw = raw; this.store = store; this.task = task; this.opts = opts; this.mode = raw.mode;
  }

  /** The task this job sends as the probe of a stopped provider account, while it does; and whether it has reported. */
  private probe: { task: string; ended: boolean } | null = null;

  /** Counting sends the request to the provider, so it needs the same go-ahead as the call it precedes. While the breaker is
   *  open, one job every so often is the probe (the database says which, and only when the provider's account was the
   *  reason): its calls go through, and the first answer closes the breaker for everyone or leaves it as it is. */
  private async guard(body: MessagesBody): Promise<void> {
    if (!this.opts.consent) throw new ConsentHeld();
    if (this.opts.paused === "breaker_open" && this.probe === null) {
      let task: string | null = null;
      try { if (await this.store.probeClaim()) { task = await this.ensureTask(); if (!(await this.store.probeBind(task))) task = null; } }
      catch (e) { if (e instanceof ReservationEnded) throw e; task = null; }
      if (task === null) throw new AiHeld("breaker_open", HELD_DELAYS.breaker_open);
      this.probe = { task, ended: false };
    } else if (this.opts.paused !== null && this.probe === null) throw new AiHeld(this.opts.paused, HELD_DELAYS[this.opts.paused] ?? 300);
    const domain = requestDomain(body);
    if (domain !== null && this.opts.pausedDomains?.includes(domain)) throw new DomainPaused(domain);
  }

  /** The job's task, reserved now when it has none: only ever just before a request to the model, so an item the
   *  deterministic route settles never uses one. A refusal has already ended the job's lease (ReservationEnded). */
  async ensureTask(): Promise<string> {
    if (this.task !== null) return this.task;
    if (!this.opts.reserve) throw new Unrunnable("task_missing");
    const r = await this.opts.reserve();
    if (r.reserved && !r.moved && typeof r.task_id === "string") { this.task = r.task_id; this.reservedNow = true; return r.task_id; }
    if (r.reserved) throw new ReservationEnded({ kind: "deferred", reason: "lane_moved" });
    if (r.deferred) throw new ReservationEnded({ kind: "deferred", reason: r.reason ?? "deferred" });
    throw new ReservationEnded({ kind: "completed", status: "quota_held", charged: false });
  }

  async countTokens(body: MessagesBody, hint?: { pdfPages?: number | null }): Promise<number> {
    await this.guard(body);
    await this.ensureTask();
    this.hint = hint ?? {};
    this.counted = await this.raw.countTokens(body, hint);
    return this.counted;
  }

  async send(body: MessagesBody): Promise<ModelResult> {
    await this.guard(body);
    if (this.opts.deadlineAt !== undefined && this.opts.now() + MODEL_TIMEOUT_MS > this.opts.deadlineAt) throw new AiHeld("deadline", 5);
    const task = await this.ensureTask();
    const inputTokens = this.counted > 0 ? this.counted : estimateInputTokens(body, "upper", this.hint);
    const worst = worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens, maxTokens: body.max_tokens, fallback: body.fallbacks !== undefined })
      ?? worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens, maxTokens: body.max_tokens, fallback: false }) ?? 10_000_000;
    const begun = await this.store.begin(task, body.model, "standard", worst);
    if (!begun.allowed || begun.spend_id === null) throw heldFor(begun.reason);
    let r: ModelResult;
    try { r = await this.raw.send(body); }
    catch (e) { await this.store.end(begun.spend_id, ZERO, null); await this.probed(false); throw e; }
    this.calls++;
    const { usage, cost } = callUsage(r, "standard");
    if (!r.ok) this.lastFailure = r.detail ?? r.error;
    await this.store.end(begun.spend_id, usage, cost);
    await this.probed(r.ok);
    if (!r.ok && accountFault(r.error)) await providerStopped(this.store);
    return r;
  }

  /** The probe's first call came back: an answer starts AI again for everyone, anything else leaves it stopped. */
  private async probed(ok: boolean): Promise<void> {
    if (this.probe === null || this.probe.ended) return;
    this.probe.ended = true;
    try { await this.store.probeEnd(this.probe.task, ok); } catch { /* still stopped: the next probe tries again */ }
  }

  submitBatch(requests: { customId: string; body: MessagesBody }[]) { return this.raw.submitBatch(requests); }
  pollBatch(batchId: string): Promise<BatchPoll> { return this.raw.pollBatch(batchId); }
}

// ---------------------------------------------------------------- stage 1 to 3: load, consent, object

export type Context = {
  job: Job;
  loaded: Loaded;
  input: ExtractionInput;
  meter: Meter;
  routerDeps: Parameters<typeof routeImport>[1];
  /** reconcile.ts's deps for this job: the owner's lookup, and ids a rerun keeps. */
  reconcile: ReconcileDeps;
  /** V2 UNI: the general reading, or null when it is off for this person. */
  general: General | null;
};

const trace = (deps: WorkerDeps, stage: Stage) => deps.trace?.(stage);
const log = (deps: WorkerDeps, line: Record<string, string | number | boolean>) => { try { deps.log?.({ fn: "inbox-worker", ...line }); } catch { /* a logger never stops a job */ } };

export function toBase64(bytes: Uint8Array): string {
  let out = "";
  for (let i = 0; i < bytes.length; i += 0x8000) out += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(out);
}

const BYTES_FOR_MODEL = new Set(["application/pdf", "image/jpeg", "image/png", "text/plain"]);
const DAY_MS = 86_400_000;
/** Intake saves an import before it stores the import's file, so a pass can claim it in between: it looks again this often,
 *  this many times, while the import is this new. The kick that follows the upload can't find a job that was put off. */
const UPLOAD_LOOK = { everyMs: 500, times: 12, newMs: 60_000 };
/** For this long the client may be sending the file again after a refusal (it waits 30 s or more). */
const UPLOAD_RETRY_MS = 600_000;
/** Import statuses whose content is not a live copy of the user's intent (the submit core ignores them for dedupe too). */
const NOT_A_DUPLICATE_OF = new Set(["duplicate", "failed", "dismissed", "undone"]);

type Prepared = { ok: true; ctx: Context } | { ok: false; outcome: JobOutcome };

/** The detector reads at most this many known names, each at most this long (detect.ts knownNames). */
const KNOWN_NAMES_MAX = 20;
const KNOWN_NAME_CHARS = 200;

/** The load's `known_names` (the owner's display name and e-mail, their co-members' display names), for the placeholder
 *  detector only (G-D1): strings, trimmed, non-blank, distinct, bounded. They never reach a prompt, log, event, row or
 *  carry: the router hands `input.knownNames` to `placeholdered` alone. */
export function knownNamesOf(l: Pick<Loaded, "known_names">): string[] {
  const out: string[] = [];
  for (const v of Array.isArray(l.known_names) ? l.known_names.slice(0, 100) : []) {
    if (out.length >= KNOWN_NAMES_MAX) break;
    const name = typeof v === "string" ? v.trim() : "";
    if (name && name.length <= KNOWN_NAME_CHARS && !out.includes(name)) out.push(name);
  }
  return out;
}

/** The envelope and item the extraction input is built from, rebuilt from the stored import. The submit core keeps the
 *  envelope's `source.url` (the page a capture was shared from) as `source.source_url`: the one key a stored import has.
 *  The overnight resume rebuilds it the same way, so its placeholders come from the names the load answers then. */
function inputFor(l: Loaded, extra: { fileBase64?: string; structured?: StructuredData }): ExtractionInput {
  const src = l.import.source as Record<string, unknown>;
  const str = (v: unknown) => typeof v === "string" && v ? v : undefined;
  const envelope = {
    v: 1, capture_id: "", channel: l.import.channel, device_id: "", captured_at: l.import.captured_at ?? l.import.created_at,
    time_zone: str(src.time_zone) ?? "UTC", locale: str(src.locale) ?? "en", items: [],
    source: { title: str(src.source_title), url: str(src.source_url) },
  } as unknown as InboxEnvelope;
  const a = l.attachment;
  const item = (l.import.kind === "text" ? { kind: "text", text: l.import.text_body ?? "" }
    : l.import.kind === "url" ? { kind: "url", url: l.import.url ?? "", title: str(src.title) }
    : { kind: "file", declared_mime: a?.declared_mime ?? "application/octet-stream", pages: a?.page_count ?? undefined, text: a?.sidecar_text ?? undefined }) as unknown as InboxItem;
  return { ...inputFromItem(envelope, item, extra), knownNames: knownNamesOf(l) };
}

/** The shared link as the fetcher may read it: https on port 443, no userinfo, a public-looking host name (the
 *  link-preview rules, `normalizeLink`), an http link upgraded first. Null: nothing is fetched (S1-L1). */
export function fetchableLink(url: string): string | null {
  return normalizeLink(url.replace(/^http:/i, "https:"), false);
}

/** The lane the reservation asks for (CONTRACT §13 "Lanes by task"): on the instant lane, the one the import's task
 *  prefers (lane.ts), so a receipt moves to tonight's batch and a booking stays; the database still puts the person's
 *  overnight setting first and falls back when the lane is full. A job already on the overnight lane asks for nothing:
 *  it stays in tonight's run (the two-argument call, its own lane). Called only when a model request is due. */
export function laneToAsk(job: Pick<Job, "lane">, input: ExtractionInput): Lane | null {
  return job.lane === "instant" ? preferredLane(input) : null;
}

/** Stages load, consent and object. Either a context to route, or the job's outcome already (a duplicate, a deferral). */
export async function prepare(job: Job, deps: WorkerDeps): Promise<Prepared> {
  const { store } = deps;
  trace(deps, "load");
  const loaded = await store.load(job);
  const dup = loaded.related.find((r) => r.content_hash === loaded.import.content_hash && !NOT_A_DUPLICATE_OF.has(r.status));
  if (dup) {
    // The same content as an earlier import: no model, no charge, nothing to propose.
    trace(deps, "write");
    await store.write(job, null, [], null, dup.id);
    await store.event(job.owner_id, job.import_id, "worker.processed", { lane: job.lane, outcome: "duplicate", model_calls: 0, actions: 0, charged: false });
    trace(deps, "complete");
    await store.complete(job, "duplicate", false, null);
    return { ok: false, outcome: { kind: "completed", status: "duplicate", charged: false } };
  }

  trace(deps, "consent");
  const consent = loaded.consent;

  trace(deps, "object");
  let fileBase64: string | undefined;
  let structured: StructuredData | undefined;
  if (!loaded.extraction) {
    if (loaded.import.kind === "file") {
      const a = loaded.attachment;
      if (!a) throw new Unrunnable("attachment_missing");
      if (!a.sidecar_text?.trim() && BYTES_FOR_MODEL.has(a.sniffed_mime)) {
        const age = () => deps.now() - Date.parse(loaded.import.created_at);
        const wait = deps.wait ?? ((ms: number) => new Promise<void>((done) => setTimeout(done, ms)));
        let bytes = await deps.storage.download(a.object_path);
        for (let n = 0; bytes === null && n < UPLOAD_LOOK.times && age() < UPLOAD_LOOK.newMs; n++) {
          // Never past the time the model call after it needs.
          if (deps.deadlineAt !== undefined && deps.now() + UPLOAD_LOOK.everyMs + MODEL_TIMEOUT_MS > deps.deadlineAt) break;
          await wait(UPLOAD_LOOK.everyMs);
          bytes = await deps.storage.download(a.object_path);
        }
        if (bytes === null) {
          // The client may still be retrying its upload: a deferral, never a failed attempt. A day later it gives up.
          if (age() > DAY_MS) throw new Unrunnable("upload_missing");
          await store.defer(job, "object_missing", age() < UPLOAD_RETRY_MS ? 10 : 120);
          return { ok: false, outcome: { kind: "deferred", reason: "object_missing" } };
        }
        fileBase64 = toBase64(bytes);
      }
    } else if (loaded.import.kind === "url" && loaded.import.url) {
      // The stored URL passed only the contract's check (http, any port, userinfo, a one-word host): the fetcher gets it
      // as link-preview would, or not at all.
      const link = fetchableLink(loaded.import.url);
      structured = link ? (await deps.fetchPage(link).catch(() => null)) ?? undefined : undefined;
    }
  }

  // A body the retention pass removed (CONTRACT §16.4) can't be read again: an operator's requeue of such an import ends here.
  if ((loaded.import.kind === "text" && !loaded.import.text_body) || (loaded.import.kind === "url" && !loaded.import.url)) {
    throw new Unrunnable("body_purged");
  }
  const input = inputFor(loaded, { fileBase64, structured });
  const meter = new Meter(deps.client, store, loaded.task?.id ?? null, {
    consent, paused: loaded.ops.breaker_open ? "breaker_open" : loaded.flags.ai === true ? null : "ai_disabled", deadlineAt: deps.deadlineAt, now: deps.now,
    // A link is filed without a model; describing it waits for nothing and holds nothing up (router.ts `describedLink`).
    reserve: input.kind !== "url" ? () => store.reserveForJob(job, laneToAsk(job, input))
      : async () => { const r = await store.reserveIfFree(job); if (!r) throw new AiHeld("none_free"); return r; },
    pausedDomains: pausedDomainsOf(loaded),
  });
  const general = await generalFor(job, loaded, store, input.knownNames, input.text);
  const routerDeps = {
    adapters: deps.adapters ?? ALL_ADAPTERS, client: meter,
    models: { classify: loaded.ops.model_classify, extract: loaded.ops.model_extract, escalate: loaded.ops.model_escalate },
    policy: { taskCeilingPence: Number(loaded.task?.ceiling_pence ?? loaded.ceiling_pence ?? 2.5), usdPerGbp: Number(loaded.ops.usd_per_gbp) },
    spentMicroUsd: Number(loaded.task?.cost_micro_usd ?? 0),
    ...(loaded.flags.destinations ? { hint: domainHint(input, knownProvider(input)) } : {}),
    ...(general ? { understand: general.reading } : {}),
  };
  // A refund line's id a rerun of this job already allocated is kept.
  const lineIds = earlierIds(loaded, "receipt.refund");
  const reconcileDeps: ReconcileDeps = {
    lookup: (refs) => store.reconcileLookup(job.owner_id, job.import_id, refs),
    newUuid: () => lineIds.shift() ?? deps.newUuid(),
  };
  return { ok: true, ctx: { job, loaded, input, meter, routerDeps, reconcile: reconcileDeps, general } };
}

// ---------------------------------------------------------------- stages 5 to 10

const isSlice = (d: string): d is SliceDomain => (SLICE_DOMAINS as readonly string[]).includes(d);
const uniq = <T>(xs: T[]) => [...new Set(xs)];

/** The route a rerun reuses: the extraction this same job already wrote, read back. */
export function routeFromStored(l: Loaded): RouteResult {
  const e = l.extraction!;
  const validation = e.validation as unknown as Extraction["validation"];
  const present = isObject(e.draft) && Object.keys(e.draft).length > 0;
  const flags = validation.flags ?? [];
  const extraction: Extraction = {
    kind: e.kind, model: e.model, promptVersion: e.prompt_version, schemaVersion: e.schema_version, domain: e.domain as Extraction["domain"],
    draft: present ? e.draft as DomainDraft : null, evidence: (e.evidence ?? {}) as EvidenceMap, validation,
  };
  const described = describedBefore(l);
  if (described) {
    return { status: "review", ...described, domain: extraction.domain, bookingKind: null, sensitive: null, extraction, mustReview: true, flags, calls: [], costMicroUsd: 0,
      retryable: false, retryAfterS: null };
  }
  return {
    status: present ? "extracted" : "review", reason: e.kind === "det" ? "deterministic" : present ? "extracted" : "low_evidence",
    domain: extraction.domain, bookingKind: null, sensitive: null, extraction,
    mustReview: !(present && validation.level === "verified" && flags.length === 0), flags, calls: [], costMicroUsd: 0,
    charge: e.kind === "model" && present, retryable: false, retryAfterS: null,
  };
}

/** The ids an earlier write of this job allocated, in the order allocateIds draws them, so a rerun keeps them. */
function earlierIds(l: Loaded, kind: string): string[] {
  const prior = l.actions.find((a) => a.ordinal === 0 && a.kind === kind);
  const ids = isObject(prior?.payload) && isObject(prior.payload.new_ids) ? prior.payload.new_ids : null;
  if (!ids) return [];
  const out: string[] = [];
  for (const key of ["trip", "plans", "receipt", "items", "recipe", "item", "bill", "line", "lines"]) {
    const v = ids[key];
    if (typeof v === "string") out.push(v); else if (Array.isArray(v)) out.push(...v.filter((x): x is string => typeof x === "string"));
  }
  return out;
}

/** The candidates the server can see: the owner's earlier imports and the shared trips they belong to. */
function candidatesOf(l: Loaded): Candidate[] {
  const out: Candidate[] = [];
  for (const r of l.related) {
    if (!r.domain || !isSlice(r.domain) || !isObject(r.draft) || Object.keys(r.draft).length === 0) continue;
    const dead = r.status === "dismissed" || r.status === "undone" || r.status === "failed";
    out.push({ ref: { kind: "import", id: r.id }, facts: factsOf(r.domain, r.draft as unknown as DomainDraft, (r.evidence ?? {}) as EvidenceMap, r.url), tripId: dead ? null : r.trip_id });
  }
  for (const t of l.shared_trips) {
    out.push({
      ref: { kind: "shared_trip", id: t.id }, label: t.name,
      facts: tripFacts([...t.stops.map((place) => ({ place })), ...t.plans.map((title) => ({ title }))], t.name),
    });
  }
  return out;
}

const EMPTY_MATCH: MatchResult = { outcome: "none", matches: [], excluded: [], conflicts: [] };

/** A booking whose reference is the reference of an EARLIER import of the same user is a possible amendment or duplicate.
 *  Reconciliation (S2-03) decides it when it can; when it abstains or can't answer, this guard holds it for a person. */
export function possibleAmendment(domain: string, match: MatchResult | null): boolean {
  if (domain !== "booking" || !match) return false;
  return [...match.matches, ...match.excluded].some((s) => s.ref.kind === "import" && s.reasons.some((r) => r.signal === "reference" || r.signal === "unverified_reference"));
}

/** A link nothing could be read from keeps its URL alone, for review ("which list?"). */
function bareLink(route: RouteResult, input: ExtractionInput): { route: RouteResult; action: ProposedAction } | null {
  if (input.kind !== "url" || route.extraction || route.status !== "review" || route.sensitive || route.understanding?.subjects.length) return null;
  if (!["no_extractor", "unknown_domain", "unreadable"].includes(route.reason)) return null;
  const action = proposeBareLink(input);
  if (!action) return null;
  const validation = { level: "unverifiable" as const, abstained: [], issues: [], checks: {}, flags: ["unverifiable_source" as const] };
  const extraction: Extraction = {
    kind: "det", model: null, promptVersion: null, schemaVersion: SCHEMA_VERSION, domain: "link",
    draft: { kind: "link", url: input.url, title: null, description: null, place: null }, evidence: {}, validation,
  };
  return { route: { ...route, status: "extracted", reason: "deterministic", domain: "link", extraction, mustReview: true, flags: ["unverifiable_source"] }, action };
}

/** The lines a reading leaves when its own proposal can't be made (kept-lines.ts), so the person has something to put on a
 *  list or dismiss; null when nothing was read, or it is sensitive. */
function keptLines(route: RouteResult): ProposedAction | null {
  const x = route.extraction;
  if (route.status !== "extracted" || route.sensitive || !x?.draft || route.domain === "unknown") return null;
  return proposeKeptLines(route.domain, x.draft, x.validation);
}

/** The extraction row a route stores (or reuses on a rerun). */
function extractionRowOf(route: RouteResult, reused: boolean): ExtractionRow | { reuse: true } | null {
  if (!route.extraction) return null;
  if (reused) return { reuse: true };
  // What describing a link used is in the ledger; its row is the rules'.
  const calls = route.extraction.kind === "model" ? route.calls : [];
  return {
    kind: route.extraction.kind, model: route.extraction.model, prompt_version: route.extraction.promptVersion,
    schema_version: route.extraction.schemaVersion, domain: route.extraction.domain, draft: route.extraction.draft ?? {},
    evidence: route.extraction.evidence, validation: route.extraction.validation,
    tokens_in: calls.reduce((n, c) => n + c.inputTokens, 0), tokens_out: calls.reduce((n, c) => n + c.outputTokens, 0),
    cost_micro_usd: route.extraction.kind === "model" ? route.costMicroUsd : 0,
  };
}

const REFUSED_RETRY_S = 900;

/** A model failure (or a router that can't run): back off and try again, or give up for good. */
async function failed(job: Job, deps: WorkerDeps, meter: Meter, reason: string, retryableIn: boolean, retryAfterS: number | null): Promise<JobOutcome> {
  const code = reason === "invalid_config" ? "invalid_config" : `model_${meter.lastFailure ?? "error"}`;
  // A request the provider calls bad may be the item's own fault or ours (a field it stopped taking): it is tried again,
  // well apart, and given up only when the job's attempts run out. It was never billed.
  const refused = meter.lastFailure === "bad_request";
  const retryable = (retryableIn || refused) && reason !== "invalid_config";
  const r = await deps.store.fail(job, code, retryable, refused ? Math.max(retryAfterS ?? 0, REFUSED_RETRY_S) : retryAfterS);
  return r.state === "dead" ? { kind: "dead", error: code } : { kind: "retry", error: code };
}

// ---------------------------------------------------------------- reconciliation (CONTRACT §15)

const gatesOf = (l: Loaded, deps: WorkerDeps): ReconcileGates => ({
  autoFile: l.settings.smart_filing && l.settings.auto_file, autoFileFlag: l.flags.auto_file === true, thresholdMet: deps.thresholdMet === true,
});

/** reconcile() for this job, or null when it can't answer (its lookup failed): the S1-08 amendment guard then stands in.
 *  Without consent nothing is reconciled: the import is held as consent_held, as any other is. */
async function reconcileFor(ctx: Context, deps: WorkerDeps, extra: Partial<ReconcileInput>): Promise<ReconcileDecision | null> {
  if (!ctx.loaded.consent) return null;
  try {
    return await reconcile({ owner: ctx.job.owner_id, importId: ctx.job.import_id, input: ctx.input, gates: gatesOf(ctx.loaded, deps), described: ctx.general !== null, ...extra }, ctx.reconcile);
  } catch (e) {
    if (e instanceof StoreError && e.stale) throw e;
    log(deps, { event: "reconcile_unavailable", code: e instanceof StoreError ? logCode(e.hint ?? e.code) : e instanceof Error ? e.name : "unknown" });
    return null;
  }
}

/** What the review sheet reads about a reconciled item (`match.reconcile`): codes and ids only. */
const reconcileNote = (d: ReconcileDecision) => ({ outcome: d.outcome, entity: d.entity?.id ?? null, reasons: d.reasons, changed: d.changed });

/** A version move (amends, cancels, refunds) is checked against the entity's version; the others only link. */
const numbered = (d: ReconcileDecision) => !!d.record && ["amends", "cancels", "refunds"].includes(d.record.relation);

/**
 * inbox_reconcile_record for [d] once its action is stored ([stored]); null when it was recorded (or there was nothing to
 * record), else the job's outcome: another import moved the entity first ('stale_entity'), so the attempt fails as
 * retryable and the rerun reconciles again from the new version (CONTRACT §15).
 */
async function recordDecision(ctx: Context, deps: WorkerDeps, d: ReconcileDecision,
  stored: { action?: string | null; payload?: InboxActionPayload | null }, extractionVersion: number | null): Promise<JobOutcome | null> {
  const rec = recordFor(d, stored);
  if (!rec) return null;
  if (rec.extraction_version === null && extractionVersion !== null) rec.extraction_version = extractionVersion;
  try {
    // Two captures read at one moment may choose one key for a name both print: the later one chooses again, and only a reference
    // that is truly the same sends the job back.
    for (let left = rec.relation === "origin" && d.keep ? 3 : 0; ; left--) {
      try { await deps.store.reconcileRecord(ctx.job.owner_id, ctx.job.import_id, rec); return null; }
      catch (e) { if (left <= 0 || !(e instanceof StoreError && e.staleEntity)) throw e; rec.refs = await d.keep!(); }
    }
  } catch (e) {
    if (!(e instanceof StoreError && e.staleEntity)) throw e;
    log(deps, { event: "reconcile_stale" });
    const r = await deps.store.fail(ctx.job, "stale_entity", true, null);
    return r.state === "dead" ? { kind: "dead", error: "stale_entity" } : { kind: "retry", error: "stale_entity" };
  }
}

/**
 * What newer apps are told about the item (details.ts), stored beside its actions while the owner's flag 'destinations' is
 * on. It only informs: when it can't be stored the item is filed or reviewed exactly as it would have been.
 */
async function noteDetails(ctx: Context, deps: WorkerDeps, route: Pick<RouteResult, "domain" | "sensitive" | "extraction"> | null,
  more: { payload?: unknown; cancels?: boolean } = {}): Promise<void> {
  if (!ctx.loaded.flags.destinations) return;
  try {
    const ids = isObject(more.payload) && isObject(more.payload.new_ids) ? more.payload.new_ids.plans : null;
    const draft = route?.extraction?.draft ?? null;
    const trips = route?.domain === "booking" && draft ? await deps.store.trips(ctx.job) : [];
    await deps.store.details(ctx.job, detailsOf(ctx.input, { domain: route?.domain ?? "unknown", draft, sensitive: route?.sensitive ?? null },
      { planIds: Array.isArray(ids) ? ids : [], trips, cancels: more.cancels }));
  } catch (e) {
    log(deps, { event: "details_unavailable", code: e instanceof StoreError ? logCode(e.hint ?? e.code) : e instanceof Error ? e.name : "unknown" });
  }
}

/** What a reconciled outcome stores and how it is charged. */
type Reading = {
  extraction: ExtractionRow | { reuse: true } | null;
  domain: string | null;
  /** The paid step's own verdict (the router's or routeChange's `charge`); false before any paid step. */
  charge: boolean;
  calls: number;
  reason: string;
  reused: boolean;
  match: MatchResult | null;
  /** The normal policy's verdict on the item as if it were new: its gates must allow an automatic filing too. */
  base: Decision | null;
  /** The router's result, when the item's details were extracted. */
  route?: RouteResult;
};

/**
 * Stores what reconciliation decided instead of the adapter's proposal: a repeat (no action), a change to records the
 * person already has (trip.update_plans, trip.cancel_plans, receipt.refund) or a notice nothing could be done with (no
 * action, for review). A version move is recorded before anything is written, so a stale entity leaves nothing behind.
 */
async function commitReconciled(ctx: Context, deps: WorkerDeps, d: ReconcileDecision, reading: Reading): Promise<JobOutcome> {
  const { job, loaded } = ctx;
  const { store } = deps;
  if (numbered(d)) {
    const stale = await recordDecision(ctx, deps, d, { action: null }, null);
    if (stale) return stale;
  }

  trace(deps, "write");
  const amends = d.outcome === "update" || (d.outcome === "uncertain" && d.entity !== null);
  const actions: ActionRow[] = [];
  if (d.action) {
    const auto = d.policy === "auto" && reading.base?.status === "ready" && reading.base.policy === "auto";
    const reasons = uniq<string>([...(reading.base?.reasons ?? []), ...(amends ? ["possible_amendment"] : [])]);
    actions.push({
      ordinal: 0, kind: d.action.kind, payload: d.action.payload,
      match: {
        ...matchRecord(reading.match ?? EMPTY_MATCH), policy_reasons: reasons, field_flags: reading.base?.fieldFlags ?? [], show_both: true,
        possible_amendment: amends, review_only_fields: [], suggestion_only: false, reconcile: reconcileNote(d),
      },
      question: null, policy: auto ? "auto" : "review", state: auto ? "approved" : "proposed",
    });
  }
  // A repeat keeps no extraction (as a byte-identical duplicate keeps none), so it is never a candidate a later import is
  // matched against; what its reading cost stays in the ledger.
  // An action always hangs on an extraction (inbox_worker_write refuses one without): where no reader left one, the row says how
  // the item was read.
  const extraction = d.outcome === "duplicate" ? null : (reading.extraction ?? (d.action ? unreadRow(ctx, reading) : null)) as ExtractionRow | null;
  const written = await store.write(job, extraction, actions, reading.domain, d.outcome === "duplicate" ? d.duplicateOf : null);
  const stale = await recordDecision(ctx, deps, d, { action: written.actions[0]?.id ?? null, payload: d.action?.payload ?? null }, written.version);
  if (stale) return stale;
  if (d.outcome !== "duplicate") {
    await noteDetails(ctx, deps, reading.route ?? { domain: (reading.domain ?? "unknown") as RouteResult["domain"], sensitive: null, extraction: null },
      { cancels: d.action?.kind === "trip.cancel_plans" });
  }

  const status = d.outcome === "duplicate" ? "duplicate"
    : written.actions.length > 0 && written.actions.every((a) => a.state === "approved") ? "ready" : "needs_review";
  const charge = reading.charge && d.charge !== false && status !== "duplicate";
  trace(deps, "audit");
  await store.event(job.owner_id, job.import_id, "worker.processed", {
    lane: job.lane, outcome: status, domain: reading.domain ?? "unknown", route: reading.reason, model_calls: reading.calls, actions: written.actions.length,
    reused: reading.reused, possible_amendment: amends, charged: charge, reconcile: d.outcome, reasons: d.reasons.slice(0, 12),
  });
  trace(deps, "complete");
  if (loaded.job.carry) await store.setCarry(job, null);
  const done = await store.complete(job, status, charge, null);
  log(deps, { event: "job", lane: job.lane, status, route: reading.reason, calls: reading.calls, charged: done.task_state === "settled", reconcile: d.outcome });
  return { kind: "completed", status: done.status ?? status, charged: done.task_state === "settled" };
}

/** The extraction of an action that no reader's draft is behind: the general reading's, or what the rules alone made out. */
function unreadRow(ctx: Context, { route, domain }: Reading): ExtractionRow {
  return ctx.general && route ? describedRow({ ...route, domain: (domain ?? route.domain) as RouteResult["domain"] }, ctx.general.key) : changeExtraction(null, domain ?? "unknown");
}

/** The extraction a change reading (routeChange, or the rules before any paid step) is kept as. */
function changeExtraction(change: ChangeRoute | null, domain: string): ExtractionRow {
  const v = change?.change;
  const model = change?.model ?? null;
  return {
    kind: model ? "model" : "det", model, prompt_version: model ? PROMPT_VERSION : null, schema_version: SCHEMA_VERSION, domain,
    draft: v?.draft ?? {}, evidence: v?.evidence ?? {},
    validation: { ...(v?.validation ?? { level: "none", abstained: [], issues: [], checks: {}, flags: [] }), reading: change ? "change" : "reconcile" },
    tokens_in: model ? (change?.calls ?? []).reduce((n, c) => n + c.inputTokens, 0) : 0,
    tokens_out: model ? (change?.calls ?? []).reduce((n, c) => n + c.outputTokens, 0) : 0,
    cost_micro_usd: model ? change?.costMicroUsd ?? 0 : 0,
  };
}

/** A change reading this same job already stored (a rerun reads it back instead of paying again), or null. */
function storedChange(l: Loaded): ChangeRoute | null {
  const e = l.extraction;
  if (!e || (e.validation as { reading?: unknown }).reading !== "change") return null;
  const draft = isObject(e.draft) && Object.keys(e.draft).length > 0 ? e.draft as unknown as ChangeDraft : null;
  const validation = e.validation as unknown as Extraction["validation"];
  return {
    status: draft ? "read" : "review", reason: draft ? "extracted" : "no_change", change: { draft, evidence: (e.evidence ?? {}) as EvidenceMap, validation },
    model: e.model, flags: validation.flags ?? [], calls: [], costMicroUsd: 0, charge: e.kind === "model" && draft !== null, retryable: false, retryAfterS: null,
  };
}

/**
 * Reconciliation before the paid step (CONTRACT §15, step 1). A repeat delivery, or a cancellation or a refund of
 * something known that the rules can read, settles here with no model call and no charge; a notice of something known
 * that the rules can't read gets one small change reading. Null: extract as usual (and reconcile again after it).
 */
export async function beforePaidStep(ctx: Context, deps: WorkerDeps, lane: Lane): Promise<JobOutcome | null> {
  const pre = await reconcileFor(ctx, deps, {});
  if (!pre) return null;
  if (pre.next === "settle") {
    trace(deps, "route");
    const domain = pre.entity?.kind ?? null;
    return commitReconciled(ctx, deps, pre, {
      extraction: null, domain, charge: false, calls: 0, reason: "reconciled",
      reused: false, match: null, base: null,
    });
  }
  if (pre.next !== "read_change") return null;
  // A rerun that already extracted (the amendment branch below) reuses that extraction instead.
  if (ctx.loaded.extraction && storedChange(ctx.loaded) === null) return null;
  // A notice about a booking or a receipt the operator paused is not read either.
  if (pre.entity && pausedDomainsOf(ctx.loaded).includes(pre.entity.kind)) throw new DomainPaused(pre.entity.kind);
  trace(deps, "route");
  const stored = storedChange(ctx.loaded);
  const change = stored ?? await routeChange(ctx.input, ctx.routerDeps, lane);
  if (change.status === "failed") return failed(ctx.job, deps, ctx.meter, change.reason, change.retryable, change.retryAfterS);
  const post = change.change ? await reconcileFor(ctx, deps, { change: change.change }) : null;
  if (post?.next === "extract") {
    // An amendment: its new details need the extraction, under the same task and ceiling.
    const route = await routeImport(ctx.input, { ...ctx.routerDeps, spentMicroUsd: (ctx.routerDeps.spentMicroUsd ?? 0) + change.costMicroUsd });
    return finalize(ctx, route, deps, false);
  }
  const domain = post?.entity?.kind ?? pre.entity?.kind ?? null;
  // Nothing the evidence supports (sensitive, unreadable, refused, over the ceiling, no notice) or no answer: a person decides.
  const decision: ReconcileDecision = post ?? {
    v: 1, stage: "extracted", outcome: "uncertain", next: "settle", entity: pre.entity, action: null, keepProposed: false, policy: "review",
    status: "needs_review", charge: false, uncertain: true, reasons: ["unreadable_notice"], changed: [], duplicateOf: null, record: null, origin: null,
  };
  return commitReconciled(ctx, deps, decision, {
    extraction: stored ? { reuse: true } : changeExtraction(change, domain ?? "unknown"), domain, charge: change.charge,
    calls: change.calls.length, reason: change.reason, reused: stored !== null, match: null, base: null,
  });
}

/** Stages validate to complete for a route result: propose, reconcile, match, decide, write, audit, and complete the job. */
export async function finalize(ctx: Context, routeIn: RouteResult, deps: WorkerDeps, reused: boolean): Promise<JobOutcome> {
  const { job, loaded, input, meter } = ctx;
  const { store } = deps;
  const adapters = deps.adapters ?? ALL_ADAPTERS;

  if (routeIn.status === "failed") return failed(job, deps, meter, routeIn.reason, routeIn.retryable, routeIn.retryAfterS);

  trace(deps, "validate");
  let route = routeIn;
  let action: ProposedAction | null = null;
  // The actions after the first (a restaurant bill: its expense, its draft split, then its receipt), S2-10.
  let siblings: ProposedAction[] = [];
  const bare = reused ? null : bareLink(route, input);
  if (bare) { route = bare.route; action = bare.action; }
  else if (route.status === "extracted" && route.extraction?.draft && hasAdapter(adapters, route.domain)) {
    const all = proposeActions(adapters, route.domain, route.extraction.draft, input);
    // V2: every receipt goes to Receipts (the owner, 25 December 2026), a restaurant's too, beside what it can become in Bills.
    const own = ctx.general && all.length && policyDomainOf(route.domain, route.extraction.draft) === "restaurant_split" ? proposeReceipt(route.extraction.draft as ReceiptDraft) : null;
    [action = null, ...siblings] = own ? [...all, own] : all;
  }
  const draft = route.extraction?.draft ?? null;

  // A rerun is decided on what the first run read: what this capture's own general reading said goes with the stored draft.
  if (reused && !route.understanding && ctx.general) {
    const own = await ctx.general.reading.stored();
    if (own?.read) route = { ...route, understanding: own.u };
  }

  // Reconciliation after the paid step (CONTRACT §15, step 2): new, a repeat, an update of something the person already
  // has, or uncertain. Null when it can't answer.
  const post = await reconcileFor(ctx, deps, { route, proposed: action });

  trace(deps, "match");
  let match: MatchResult | null = null;
  if (draft && isSlice(route.domain) && route.status === "extracted") {
    match = matchDraft(route.domain, draft, route.extraction!.evidence, input.url, candidatesOf(loaded));
  }
  const amendment = possibleAmendment(route.domain, match);

  trace(deps, "policy");
  const flagsOn = Object.entries(loaded.flags).filter(([, on]) => on).map(([key]) => key);
  // Typed drafts (S2-10): what an extracted import would make in a module that doesn't exist yet, stored behind its flag.
  const typedDrafts = route.status === "extracted" && !route.sensitive ? typedProposals(adapters, route.domain, draft, input) : [];
  const typed: PolicyInput["typedDrafts"] = typedDrafts.map((t) => ({ kind: t.kind, flag: t.flag }));
  const autoFile = loaded.settings.smart_filing && loaded.settings.auto_file;

  if (post && (post.outcome === "duplicate" || post.action)) {
    // Reconciliation decided: a repeat, or a change to what the person already has. The normal policy still judges the
    // item, so an automatic filing needs its gates too.
    const base = decide({
      ...fromRoute(route), domain: policyDomainOf(route.domain, draft), action, rule: null, duplicate: false, consent: loaded.consent, quota: "ok", autoFile, flagsOn,
      thresholdMet: deps.thresholdMet === true, match, typedDrafts: typed,
    });
    return commitReconciled(ctx, deps, post, {
      extraction: extractionRowOf(route, reused), domain: route.domain === "unknown" ? post.entity?.kind ?? route.domain : route.domain, charge: route.charge, calls: route.calls.length, reason: route.reason,
      reused, match, base, route,
    });
  }

  // Learned rules (S2-02): read only for an action the policy might propose, and never for sensitive or held items.
  let rule: PolicyInput["rule"] = null;
  if (action && loaded.consent && !route.sensitive) {
    const owned = await store.rulesFor(job.owner_id);
    // The page a capture was shared from is stored as `source_url` (inbox_submit_core): the only key a stored import has.
    const src = loaded.import.source ?? {};
    const sourceUrl = typeof src.source_url === "string" ? src.source_url : null;
    const scopes = scopesOf(action.kind, action.payload, loaded.import.url ?? sourceUrl);
    rule = decideRules(scopes, owned.rules, { automation: autoFile && loaded.flags.auto_file === true, now: deps.now() });
  }
  // The reader's own proposal can't be made (reconciliation has seen no action). With the general reading on (V2 UNI), what the
  // capture is becomes the proposal, below; without one that recognised something, what was read is kept as lines for a list.
  const g = ctx.general;
  // The stored reading is asked for by a rerun, and for a draft whose reader the rules chose: then both runs find the same one.
  const understood = async () => route.understanding ?? (g && (reused || route.status === "extracted") ? (await g.reading.stored())?.u ?? null : null);
  const linesInstead = async () => {
    const lines = keptLines(route);
    return lines && !(await understood())?.subjects.length ? lines : null;
  };
  let kept = false;
  if (!action) { action = await linesInstead(); kept = action !== null; }
  let decision = decide({
    ...fromRoute(route), domain: policyDomainOf(route.domain, draft), action, rule, duplicate: false, consent: loaded.consent, quota: "ok",
    autoFile, flagsOn, thresholdMet: deps.thresholdMet === true,
    match, typedDrafts: typed,
  });
  const reasons: string[] = [...decision.reasons];
  // Reconciliation abstained (a conflict, a doubt): what the adapter proposes waits for a person, never filed by itself.
  const doubted = post?.outcome === "uncertain";
  const held = (status: string) => status === "duplicate" || status === "consent_held" || status === "quota_held";
  if ((amendment || (doubted && post?.entity)) && !held(decision.status)) {
    reasons.push("possible_amendment");
    decision = { ...decision, status: decision.status === "ready" ? "needs_review" : decision.status, policy: "review", showBoth: true };
  }
  if (doubted && !held(decision.status)) decision = { ...decision, status: "needs_review", policy: "review", showBoth: true };

  // The device applies an action under ids the server allocated: reused from an earlier write of this job when it has them.
  let allocated: { kind: ProposedAction["kind"]; payload: unknown } | null = null;
  let allocatedMore: { kind: string; payload: unknown }[] = [];
  if (decision.action && (decision.status === "ready" || decision.status === "needs_review")) {
    const shared: { bill?: string } = {};
    const allocate = (a: ProposedAction) => {
      const queue = earlierIds(loaded, a.kind);
      return allocateIds(a, () => queue.shift() ?? deps.newUuid(), decision.reuseTripId, shared);
    };
    let made = allocate(decision.action);
    if (!made.ok) {
      reasons.push("invalid_payload");
      decision = { ...decision, status: "needs_review", policy: "review" };
      const lines = kept ? null : await linesInstead();
      if (lines) {
        kept = true;
        siblings = [];
        decision = { ...decision, question: null, rule: null, reviewOnlyFields: [] };
        made = allocate(lines);
      }
    }
    if (made.ok) {
      allocated = made.value;
      const more = allocateSiblings(siblings, loaded, deps.newUuid, shared);
      if (more.ok) allocatedMore = more.actions; else reasons.push("invalid_payload");
    }
  }

  trace(deps, "write");
  const isHeld = held(decision.status);
  // V2 UNI: no reader proposed anything, so what the capture is becomes the proposal; one nobody could name can still be saved.
  // Never for sensitive content, which is held as it always was.
  const items = g && !allocated && !isHeld && loaded.consent && !route.sensitive ? itemActions(await understood(), g, loaded, reasons, deps.newUuid) : [];
  // A draft is stored as its reader left it, so a rerun reads the same draft and ends here again.
  const extractionRow = items.length && !reused && route.status === "review" ? describedRow(route, g!.key) : extractionRowOf(route, reused);
  const first: ActionRow[] = !allocated || isHeld ? [] : [{
    ordinal: 0, kind: allocated.kind, payload: allocated.payload,
    match: {
      ...matchRecord(match ?? EMPTY_MATCH), policy_reasons: reasons, field_flags: decision.fieldFlags, show_both: decision.showBoth,
      ...(decision.rule ? { rule: decision.rule } : {}),
      possible_amendment: amendment || (doubted && post?.entity !== null), review_only_fields: decision.reviewOnlyFields,
      suggestion_only: decision.suggestionOnly, ...(post ? { reconcile: reconcileNote(post) } : {}),
    },
    question: decision.question, policy: decision.policy, state: decision.policy === "auto" && decision.status === "ready" ? "approved" : "proposed",
  }];
  const actions: ActionRow[] = items.length ? items : [...first, ...(first.length ? siblingRows(first[0], allocatedMore) : [])];
  // A booking whose earlier message no reader found one in: that message was saved as an item, and this one prints its reference.
  // Which of the two it is, is theirs to say, so neither is filed by itself.
  if (g?.saved.length && first[0]?.kind === "trip.add_plans" && !post?.entity) {
    const u = await understood(), same = u ? detailsForSaved(u, g, loaded, reasons, actions.length, true) : [];
    if (same.length) actions.splice(0, 1, { ...actions[0], policy: "review", state: "proposed" }), actions.push(...same);
  }
  const written = await store.write(job, extractionRow as ExtractionRow | null, actions, route.domain, null);
  // Typed drafts go in under the same lease and extraction, after the write (S2-10); never for a held import.
  const drafted = isHeld ? 0 : await writeTypedDrafts(store, job, decision.typedDrafts.length === typedDrafts.length ? typedDrafts : [], written.version);

  // A new booking or receipt becomes an entity, with the server ids its action's apply will use (or the link a doubt keeps).
  if (post && !isHeld) {
    // Kept lines are not the booking or the receipt itself, so they never become its record.
    const own = kept ? null : allocated;
    const stale = await recordDecision(ctx, deps, post, { action: own ? written.actions[0]?.id ?? null : null, payload: (own?.payload ?? null) as InboxActionPayload | null },
      written.version);
    if (stale) return stale;
  }

  if (!isHeld) await noteDetails(ctx, deps, route, { payload: allocated?.payload });

  // A rule that filed something by itself is noted as used, once the approved action is stored. Bookkeeping only.
  if (decision.rule?.rule_id && decision.rule.automated && decision.policy === "auto" && written.actions.some((a) => a.state === "approved")) {
    try { await store.ruleUsed(job.owner_id, decision.rule.rule_id); } catch { log(deps, { event: "rule_used_failed" }); }
  }

  // The status follows the actions as stored (an approval whose payload fails the database's check was stored as a proposal).
  let status: "needs_review" | "ready" | "duplicate" | "consent_held";
  if (decision.status === "duplicate" || decision.status === "consent_held") status = decision.status;
  else status = written.actions.length > 0 && written.actions.every((a) => a.state === "approved") ? "ready" : "needs_review";
  const charge = route.charge && post?.charge !== false && (status === "ready" || status === "needs_review");

  trace(deps, "audit");
  await store.event(job.owner_id, job.import_id, "worker.processed", {
    lane: job.lane, outcome: status, domain: route.domain, route: route.reason, model_calls: route.calls.length, actions: written.actions.length,
    reused, possible_amendment: amendment, charged: charge, reasons: reasons.slice(0, 12), typed_drafts: drafted, ...(post ? { reconcile: post.outcome } : {}),
  });

  trace(deps, "complete");
  // An overnight job's carried state is not needed once its result is stored.
  if (loaded.job.carry) await store.setCarry(job, null);
  const keep = status === "needs_review" && !["extracted", "deterministic"].includes(route.reason) ? route.reason : null;
  const done = await store.complete(job, status, charge, keep);
  log(deps, { event: "job", lane: job.lane, status, route: route.reason, calls: route.calls.length, charged: done.task_state === "settled" });
  return { kind: "completed", status: done.status ?? status, charged: done.task_state === "settled" };
}

// ---------------------------------------------------------------- one job

/** The database turned down what the job read as invalid or against a constraint (SQLSTATE classes 22 and 23): the same reading
 *  would be turned down again. */
const writeRefused = (e: StoreError): boolean => !e.stale && e.fn === "inbox_worker_write" && /^2[23]/.test(e.code ?? "");

/** Turns whatever a job's run throws into its outcome. A store that says the job isn't ours any more, or can't be reached,
 *  leaves the job alone: its lease runs out and the sweep requeues it, until its attempts are used. A reading that can't be
 *  stored isn't paid for again: a person decides, uncharged. */
export async function guarded(job: Job, deps: WorkerDeps, run: () => Promise<JobOutcome>): Promise<JobOutcome> {
  const { store } = deps;
  try { return await run(); }
  catch (e) {
    try {
      if (e instanceof ReservationEnded) return e.outcome;
      if (e instanceof DomainPaused) {
        // Paused (S2-12's kill switch): no model reads it; a person decides, and nothing is charged.
        await store.write(job, null, [], e.domain, null);
        await store.event(job.owner_id, job.import_id, "worker.processed", { lane: job.lane, outcome: "needs_review", domain: e.domain,
          route: "domain_paused", model_calls: 0, actions: 0, charged: false });
        await store.complete(job, "needs_review", false, "domain_paused");
        return { kind: "completed", status: "needs_review", charged: false };
      }
      if (e instanceof StoreError && writeRefused(e)) {
        log(deps, { event: "write_refused", code: logCode(e.hint ?? e.code) });
        await store.complete(job, "needs_review", false, "write_refused");
        return { kind: "completed", status: "needs_review", charged: false };
      }
      if (e instanceof StoreError) { log(deps, { event: "store_error", code: logCode(e.hint ?? e.code) }); return e.stale ? { kind: "stale" } : { kind: "unavailable" }; }
      if (e instanceof ConsentHeld) { await store.complete(job, "consent_held", false, null); return { kind: "completed", status: "consent_held", charged: false }; }
      if (e instanceof OverCeiling) { await store.complete(job, "needs_review", false, "over_ceiling"); return { kind: "completed", status: "needs_review", charged: false }; }
      if (e instanceof AiHeld) { await store.defer(job, e.reason, e.delayS); return { kind: "deferred", reason: e.reason }; }
      if (e instanceof StorageUnavailable) { await store.defer(job, "storage_unavailable", 120); return { kind: "deferred", reason: "storage_unavailable" }; }
      if (e instanceof Unrunnable) { await store.fail(job, e.code, false, null); return { kind: "dead", error: e.code }; }
      log(deps, { event: "internal_error", error: e instanceof Error ? e.name : "unknown" });
      const r = await store.fail(job, "internal_error", true, null);
      return r.state === "dead" ? { kind: "dead", error: "internal_error" } : { kind: "retry", error: "internal_error" };
    } catch (inner) {
      return inner instanceof StoreError && inner.stale ? { kind: "stale" } : { kind: "unavailable" };
    }
  }
}

/** One instant-lane job, every stage in order. */
export function processJob(job: Job, deps: WorkerDeps): Promise<JobOutcome> {
  return guarded(job, deps, async () => {
    const p = await prepare(job, deps);
    if (!p.ok) return p.outcome;
    const settled = await beforePaidStep(p.ctx, deps, "instant");
    if (settled) return settled;
    trace(deps, "route");
    const reused = p.ctx.loaded.extraction !== null;
    const route = reused ? routeFromStored(p.ctx.loaded) : await routeImport(p.ctx.input, p.ctx.routerDeps);
    return finalize(p.ctx, route, deps, reused);
  });
}

// ---------------------------------------------------------------- the claim loop

export const INSTANT = { limit: 5, leaseSeconds: 180, claimWindowMs: 110_000, hardStopMs: 145_000, maxRounds: 40 } as const;

export type PassSummary = {
  mode: "instant" | "batch-submit" | "batch-poll"; claimed: number; completed: number; deferred: number; retried: number; dead: number;
  batched: number; stale: number; unavailable: number; stopped: "empty" | "deadline" | "claim_failed";
};

export const emptySummary = (mode: PassSummary["mode"]): PassSummary =>
  ({ mode, claimed: 0, completed: 0, deferred: 0, retried: 0, dead: 0, batched: 0, stale: 0, unavailable: 0, stopped: "empty" });

export function tally(s: PassSummary, o: JobOutcome): void {
  if (o.kind === "completed") s.completed++;
  else if (o.kind === "deferred") s.deferred++;
  else if (o.kind === "retry") s.retried++;
  else if (o.kind === "dead") s.dead++;
  else if (o.kind === "batched") s.batched++;
  else if (o.kind === "stale") s.stale++;
  else s.unavailable++;
}

/**
 * One pass of the instant lane: claim up to 5 jobs at a time and run them side by side, until the lane is empty or the
 * claim window (110 s) is over, well inside the Edge function's 150 s. No model call starts after 145 s from the pass's
 * start, and each one is bounded by its own 60 s timeout, so a pass ends before a 180 s lease does. Never throws: when the
 * database can't be reached the pass ends and the jobs stay queued.
 */
export async function runInstant(deps: WorkerDeps, options: { claimWindowMs?: number; hardStopMs?: number } = {}): Promise<PassSummary> {
  const started = deps.now();
  const window = started + (options.claimWindowMs ?? INSTANT.claimWindowMs);
  const pass: WorkerDeps = { ...deps, deadlineAt: started + (options.hardStopMs ?? INSTANT.hardStopMs) };
  const summary = emptySummary("instant");
  try { await deps.store.sweep(); } catch { /* the cron job sweeps too */ }
  for (let round = 0; round < INSTANT.maxRounds; round++) {
    if (deps.now() >= window) { summary.stopped = "deadline"; break; }
    let jobs: Job[];
    try { jobs = await deps.store.claim("instant", INSTANT.limit, INSTANT.leaseSeconds); }
    catch (e) { log(deps, { event: "claim_failed", code: e instanceof StoreError ? logCode(e.hint ?? e.code) : "unknown" }); summary.stopped = "claim_failed"; break; }
    if (jobs.length === 0) break;
    summary.claimed += jobs.length;
    for (const o of await Promise.all(jobs.map((j) => processJob(j, pass)))) tally(summary, o);
  }
  // Retention's storage half (CONTRACT §16.4): the objects the retention pass queued are removed through the Storage API
  // (inbox_purge_claim, remove, inbox_purge_done), after the users' jobs and within the pass's time.
  if (deps.purge && summary.stopped !== "claim_failed" && deps.now() < window) {
    try {
      const p = await deps.purge();
      log(deps, { event: "purge", removed: p.removed, batches: p.batches, stopped: p.stopped ?? "none" });
    } catch { log(deps, { event: "purge_failed" }); }
  }
  // The daily digest and urgent alerts (S2-13): after the users' jobs, within the pass's time. It claims each send itself.
  if (deps.notify && summary.stopped !== "claim_failed" && deps.now() < window) {
    try { await deps.notify(); } catch { log(deps, { event: "notify_failed" }); }
  }
  log(deps, { event: "pass", mode: "instant", claimed: summary.claimed, completed: summary.completed, deferred: summary.deferred, retried: summary.retried, dead: summary.dead });
  return summary;
}
