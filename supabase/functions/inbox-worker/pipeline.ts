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
 *    - no consent: the import is held as consent_held and no model is called. */

import {
  type AdapterRegistry, type DomainDraft, type EvidenceMap, type ExtractionInput, inputFromItem, type ProposedAction, SLICE_DOMAINS,
  type SliceDomain, type StructuredData,
} from "../_shared/inbox/adapter.ts";
import type { InboxEnvelope, InboxItem } from "../_shared/inbox/contract.ts";
import { callCostMicroUsd, estimateInputTokens, worstCaseMicroUsd } from "../_shared/inbox/cost.ts";
import { type Candidate, factsOf, matchDraft, type MatchResult, matchRecord, tripFacts } from "../_shared/inbox/match.ts";
import { type BatchPoll, type MessagesBody, MODEL_TIMEOUT_MS, type ModelClient, type ModelResult } from "../_shared/inbox/model.ts";
import { decideRules, scopesOf } from "../_shared/inbox/rules.ts";
import { allocateIds, decide, fromRoute, type PolicyInput } from "../_shared/inbox/policy.ts";
import { policyDomainOf } from "../_shared/inbox/adapter.ts";
import { SCHEMA_VERSION } from "../_shared/inbox/schemas.ts";
import { type Extraction, type RouteResult, routeImport } from "../_shared/inbox/router.ts";
import { ALL_ADAPTERS, proposeBareLink } from "../_shared/inbox/adapters/index.ts";
import { allocateSiblings, hasAdapter, proposeActions, siblingRows, typedProposals, writeTypedDrafts } from "./domains.ts";
import { type InboxStorage, StorageUnavailable } from "../_shared/inbox/storage.ts";
import { type ActionRow, type ExtractionRow, type Job, type Loaded, StoreError, type WorkerStore } from "./store.ts";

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
  newUuid: () => string;
  adapters?: AdapterRegistry;
  /** D6: the domain's benchmark threshold is met (S2-15's report approved). Off until then, so nothing auto-files. */
  thresholdMet?: boolean;
  /** The wall-clock instant after which no model call may start (the Edge limit less the call's own timeout). */
  deadlineAt?: number;
  trace?: (stage: Stage) => void;
  /** Codes and counts only. */
  log?: (line: Record<string, string | number | boolean>) => void;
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

const HELD_DELAYS: Record<string, number> = { ai_disabled: 300, breaker_open: 300, global_daily_cap: 1800, global_monthly_cap: 3600, account_unavailable: 3600 };

function heldFor(reason: string | null): Error {
  switch (reason) {
    case "consent_required": return new ConsentHeld();
    case "task_ceiling": return new OverCeiling();
    case "task_not_reserved": return new Unrunnable("task_not_reserved");
    default: return new AiHeld(reason ?? "ai_held", HELD_DELAYS[reason ?? ""] ?? 300);
  }
}

// ---------------------------------------------------------------- the ledger around every model call

const ZERO = { tokensIn: 0, tokensOut: 0, cacheRead: 0, cacheWrite: 0 };

/** Usage and cost of a finished call, for clearlist_ai_call_end. A timeout may still bill, so its cost is unknown (the
 *  maximum stays held); a model the catalog doesn't price keeps the maximum too. */
export function callUsage(r: ModelResult, mode: "standard" | "batch"): { usage: typeof ZERO; cost: number | null } {
  if (!r.ok) return { usage: ZERO, cost: r.error === "timeout" ? null : 0 };
  const usage = { ...ZERO };
  let cost: number | null = 0;
  for (const a of r.reply.attempts) {
    usage.tokensIn += a.usage.inputTokens; usage.tokensOut += a.usage.outputTokens;
    usage.cacheRead += a.usage.cacheReadTokens ?? 0; usage.cacheWrite += a.usage.cacheWriteTokens ?? 0;
    const c = callCostMicroUsd(a.model, mode, a.usage);
    cost = cost === null || c === null ? null : cost + c;
  }
  return { usage, cost };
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
};

export class Meter implements ModelClient {
  readonly mode: ModelClient["mode"];
  /** The last input count the router asked for: the call it precedes is the one it counted. */
  private counted = 0;
  private hint: { pdfPages?: number | null } = {};
  lastFailure: string | null = null;
  calls = 0;
  private readonly raw: ModelClient;
  private readonly store: WorkerStore;
  private readonly task: string | null;
  private readonly opts: MeterOptions;
  constructor(raw: ModelClient, store: WorkerStore, task: string | null, opts: MeterOptions) {
    this.raw = raw; this.store = store; this.task = task; this.opts = opts; this.mode = raw.mode;
  }

  /** Counting sends the request to the provider, so it needs the same go-ahead as the call it precedes. */
  private guard(): void {
    if (!this.opts.consent) throw new ConsentHeld();
    if (this.opts.paused !== null) throw new AiHeld(this.opts.paused, HELD_DELAYS[this.opts.paused] ?? 300);
  }

  async countTokens(body: MessagesBody, hint?: { pdfPages?: number | null }): Promise<number> {
    this.guard();
    this.hint = hint ?? {};
    this.counted = await this.raw.countTokens(body, hint);
    return this.counted;
  }

  async send(body: MessagesBody): Promise<ModelResult> {
    this.guard();
    if (this.task === null) throw new Unrunnable("task_missing");
    if (this.opts.deadlineAt !== undefined && this.opts.now() + MODEL_TIMEOUT_MS > this.opts.deadlineAt) throw new AiHeld("deadline", 5);
    const inputTokens = this.counted > 0 ? this.counted : estimateInputTokens(body, "upper", this.hint);
    const worst = worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens, maxTokens: body.max_tokens, fallback: body.fallbacks !== undefined })
      ?? worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens, maxTokens: body.max_tokens, fallback: false }) ?? 10_000_000;
    const begun = await this.store.begin(this.task, body.model, "standard", worst);
    if (!begun.allowed || begun.spend_id === null) throw heldFor(begun.reason);
    let r: ModelResult;
    try { r = await this.raw.send(body); }
    catch (e) { await this.store.end(begun.spend_id, ZERO, null); throw e; }
    this.calls++;
    const { usage, cost } = callUsage(r, "standard");
    if (!r.ok) this.lastFailure = r.error;
    await this.store.end(begun.spend_id, usage, cost);
    return r;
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
/** Import statuses whose content is not a live copy of the user's intent (the submit core ignores them for dedupe too). */
const NOT_A_DUPLICATE_OF = new Set(["duplicate", "failed", "dismissed", "undone"]);

type Prepared = { ok: true; ctx: Context } | { ok: false; outcome: JobOutcome };

/** The envelope and item the extraction input is built from, rebuilt from the stored import. */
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
  return inputFromItem(envelope, item, extra);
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
        const bytes = await deps.storage.download(a.object_path);
        if (bytes === null) {
          // The client may still be retrying its upload: a deferral, never a failed attempt. A day later it gives up.
          if (deps.now() - Date.parse(loaded.import.created_at) > DAY_MS) throw new Unrunnable("upload_missing");
          await store.defer(job, "object_missing", 120);
          return { ok: false, outcome: { kind: "deferred", reason: "object_missing" } };
        }
        fileBase64 = toBase64(bytes);
      }
    } else if (loaded.import.kind === "url" && loaded.import.url) {
      structured = (await deps.fetchPage(loaded.import.url).catch(() => null)) ?? undefined;
    }
  }

  const input = inputFor(loaded, { fileBase64, structured });
  const meter = new Meter(deps.client, store, loaded.task?.id ?? null, {
    consent, paused: loaded.ops.breaker_open ? "breaker_open" : loaded.flags.ai === true ? null : "ai_disabled", deadlineAt: deps.deadlineAt, now: deps.now,
  });
  const routerDeps = {
    adapters: deps.adapters ?? ALL_ADAPTERS, client: meter,
    models: { classify: loaded.ops.model_classify, extract: loaded.ops.model_extract, escalate: loaded.ops.model_escalate },
    policy: { taskCeilingPence: Number(loaded.task?.ceiling_pence ?? 2.5), usdPerGbp: Number(loaded.ops.usd_per_gbp) },
    spentMicroUsd: Number(loaded.task?.cost_micro_usd ?? 0),
  };
  return { ok: true, ctx: { job, loaded, input, meter, routerDeps } };
}

// ---------------------------------------------------------------- stages 5 to 10

const isSlice = (d: string): d is SliceDomain => (SLICE_DOMAINS as readonly string[]).includes(d);
const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);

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
 *  Until reconciliation lands (S2-03) it is never filed without a person (BENCHMARK finding 1). */
export function possibleAmendment(domain: string, match: MatchResult | null): boolean {
  if (domain !== "booking" || !match) return false;
  return [...match.matches, ...match.excluded].some((s) => s.ref.kind === "import" && s.reasons.some((r) => r.signal === "reference" || r.signal === "unverified_reference"));
}

/** A link nothing could be read from keeps its URL alone, for review ("which list?"). */
function bareLink(route: RouteResult, input: ExtractionInput): { route: RouteResult; action: ProposedAction } | null {
  if (input.kind !== "url" || route.extraction || route.status !== "review" || route.sensitive) return null;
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

/** Stages validate to complete for a route result: propose, match, decide, write, audit, and complete the job. */
export async function finalize(ctx: Context, routeIn: RouteResult, deps: WorkerDeps, reused: boolean): Promise<JobOutcome> {
  const { job, loaded, input, meter } = ctx;
  const { store } = deps;
  const adapters = deps.adapters ?? ALL_ADAPTERS;

  if (routeIn.status === "failed") {
    // The model failed or the router can't run: back off and try again, or give up for good.
    const code = routeIn.reason === "invalid_config" ? "invalid_config" : `model_${meter.lastFailure ?? "error"}`;
    const retryable = routeIn.retryable && routeIn.reason !== "invalid_config";
    const r = await store.fail(job, code, retryable, routeIn.retryAfterS);
    return r.state === "dead" ? { kind: "dead", error: code } : { kind: "retry", error: code };
  }

  trace(deps, "validate");
  let route = routeIn;
  let action: ProposedAction | null = null;
  // The actions after the first (a restaurant bill: its expense, then its draft split), S2-10.
  let siblings: ProposedAction[] = [];
  const bare = reused ? null : bareLink(route, input);
  if (bare) { route = bare.route; action = bare.action; }
  else if (route.status === "extracted" && route.extraction?.draft && hasAdapter(adapters, route.domain)) [action = null, ...siblings] = proposeActions(adapters, route.domain, route.extraction.draft, input);
  const draft = route.extraction?.draft ?? null;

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
  // Learned rules (S2-02): read only for an action the policy might propose, and never for sensitive or held items.
  const autoFile = loaded.settings.smart_filing && loaded.settings.auto_file;
  let rule: PolicyInput["rule"] = null;
  if (action && loaded.consent && !route.sensitive) {
    const owned = await store.rulesFor(job.owner_id);
    // The page a capture was shared from is stored as `source_url` (inbox_submit_core); `url` is what the rules seed uses.
    const src = loaded.import.source ?? {};
    const sourceUrl = typeof src.source_url === "string" ? src.source_url : typeof src.url === "string" ? src.url : null;
    const scopes = scopesOf(action.kind, action.payload, loaded.import.url ?? sourceUrl);
    rule = decideRules(scopes, owned.rules, { automation: autoFile && loaded.flags.auto_file === true, now: deps.now() });
  }
  let decision = decide({
    ...fromRoute(route), domain: policyDomainOf(route.domain, draft), action, rule, duplicate: false, consent: loaded.consent, quota: "ok",
    autoFile: loaded.settings.smart_filing && loaded.settings.auto_file, flagsOn, thresholdMet: deps.thresholdMet === true,
    match, typedDrafts: typed,
  });
  const reasons: string[] = [...decision.reasons];
  if (amendment) {
    reasons.push("possible_amendment");
    decision = { ...decision, status: decision.status === "ready" ? "needs_review" : decision.status, policy: "review", showBoth: true };
  }

  // The device applies an action under ids the server allocated: reused from an earlier write of this job when it has them.
  let allocated: { kind: ProposedAction["kind"]; payload: unknown } | null = null;
  let allocatedMore: { kind: string; payload: unknown }[] = [];
  if (decision.action && (decision.status === "ready" || decision.status === "needs_review")) {
    const queue = earlierIds(loaded, decision.action.kind);
    const shared: { bill?: string } = {};
    const made = allocateIds(decision.action, () => queue.shift() ?? deps.newUuid(), decision.reuseTripId, shared);
    if (made.ok) {
      allocated = made.value;
      const more = allocateSiblings(siblings, loaded, deps.newUuid, shared);
      if (more.ok) allocatedMore = more.actions; else reasons.push("invalid_payload");
    }
    else { reasons.push("invalid_payload"); decision = { ...decision, status: "needs_review", policy: "review" }; }
  }

  trace(deps, "write");
  const held = decision.status === "duplicate" || decision.status === "consent_held" || decision.status === "quota_held";
  const extractionRow: ExtractionRow | { reuse: true } | null = !route.extraction ? null : reused ? { reuse: true } : {
    kind: route.extraction.kind, model: route.extraction.model, prompt_version: route.extraction.promptVersion,
    schema_version: route.extraction.schemaVersion, domain: route.extraction.domain, draft: route.extraction.draft ?? {},
    evidence: route.extraction.evidence, validation: route.extraction.validation,
    tokens_in: route.calls.reduce((n, c) => n + c.inputTokens, 0), tokens_out: route.calls.reduce((n, c) => n + c.outputTokens, 0),
    cost_micro_usd: route.extraction.kind === "model" ? route.costMicroUsd : 0,
  };
  const first: ActionRow[] = !allocated || held ? [] : [{
    ordinal: 0, kind: allocated.kind, payload: allocated.payload,
    match: {
      ...matchRecord(match ?? EMPTY_MATCH), policy_reasons: reasons, field_flags: decision.fieldFlags, show_both: decision.showBoth,
      ...(decision.rule ? { rule: decision.rule } : {}),
      possible_amendment: amendment, review_only_fields: decision.reviewOnlyFields, suggestion_only: decision.suggestionOnly,
    },
    question: decision.question, policy: decision.policy, state: decision.policy === "auto" && decision.status === "ready" ? "approved" : "proposed",
  }];
  const actions: ActionRow[] = [...first, ...(first.length ? siblingRows(first[0], allocatedMore) : [])];
  const written = await store.write(job, extractionRow as ExtractionRow | null, actions, route.domain, null);
  // Typed drafts go in under the same lease and extraction, after the write (S2-10); never for a held import.
  const drafted = held ? 0 : await writeTypedDrafts(store, job, decision.typedDrafts.length === typedDrafts.length ? typedDrafts : [], written.version);

  // A rule that filed something by itself is noted as used, once the approved action is stored. Bookkeeping only.
  if (decision.rule?.rule_id && decision.rule.automated && decision.policy === "auto" && written.actions.some((a) => a.state === "approved")) {
    try { await store.ruleUsed(job.owner_id, decision.rule.rule_id); } catch { log(deps, { event: "rule_used_failed" }); }
  }

  // The status follows the actions as stored (an approval whose payload fails the database's check was stored as a proposal).
  let status: "needs_review" | "ready" | "duplicate" | "consent_held";
  if (decision.status === "duplicate" || decision.status === "consent_held") status = decision.status;
  else status = written.actions.length > 0 && written.actions.every((a) => a.state === "approved") ? "ready" : "needs_review";
  const charge = route.charge && (status === "ready" || status === "needs_review");

  trace(deps, "audit");
  await store.event(job.owner_id, job.import_id, "worker.processed", {
    lane: job.lane, outcome: status, domain: route.domain, route: route.reason, model_calls: route.calls.length, actions: written.actions.length,
    reused, possible_amendment: amendment, charged: charge, reasons: reasons.slice(0, 12), typed_drafts: drafted,
  });

  trace(deps, "complete");
  // An overnight job's carried state is not needed once its result is stored.
  if (loaded.job.carry) await store.setCarry(job, null);
  const keep = status === "needs_review" && !["extracted", "deterministic"].includes(route.reason) ? route.reason : null;
  const done = await store.complete(job, status, charge, keep);
  log(deps, { event: "job", lane: job.lane, status, route: route.reason, calls: route.calls.length, charged: done.task_state === "settled" });
  return { kind: "completed", status, charged: done.task_state === "settled" };
}

// ---------------------------------------------------------------- one job

/** Turns whatever a job's run throws into its outcome. A refusal from the database means the job isn't ours any more or
 *  can't be reached: it is left alone, because its lease runs out and the sweep requeues it. */
export async function guarded(job: Job, deps: WorkerDeps, run: () => Promise<JobOutcome>): Promise<JobOutcome> {
  const { store } = deps;
  try { return await run(); }
  catch (e) {
    try {
      if (e instanceof StoreError) { log(deps, { event: "store_error", code: e.hint ?? e.code ?? "unknown" }); return e.stale ? { kind: "stale" } : { kind: "unavailable" }; }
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
    catch (e) { log(deps, { event: "claim_failed", code: e instanceof StoreError ? e.hint ?? e.code ?? "unknown" : "unknown" }); summary.stopped = "claim_failed"; break; }
    if (jobs.length === 0) break;
    summary.claimed += jobs.length;
    for (const o of await Promise.all(jobs.map((j) => processJob(j, pass)))) tally(summary, o);
  }
  log(deps, { event: "pass", mode: "instant", claimed: summary.claimed, completed: summary.completed, deferred: summary.deferred, retried: summary.retried, dead: summary.dead });
  return summary;
}
