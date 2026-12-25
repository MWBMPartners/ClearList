// The Smart Inbox extraction router (docs/universal-inbox/PLAN.md §1 worker stages, §5 cost levers, §7, §8). For one
// import item it runs, in order, and stops at the first that settles it:
//   1. deterministic parsing by the domain adapters (no model, no charge);
//   2. the sensitive scan (a sensitive item goes to review: no model reads it);
//   3. classification, by rules, then by the model only when the rules can't decide;
//   4. extraction by the `extract` model, under the cost ceiling (count first; trim text to fit; refuse what can't).
//      A file with no text (an image, a PDF without a sidecar) is classified and extracted in one call, so it is
//      read, and paid for, once. So is a text the rules saw domain words in but couldn't settle (S2-09), when the whole
//      text fits the ceiling in that one call; otherwise, and for a text with no domain word at all, the model first
//      classifies a minimal excerpt, then the domain's own prompt extracts it (trimmed to fit);
//   5. when that reading isn't sure enough (confidence.ts), couldn't name what the item is, or was refused, one more by the
//      `escalate` model, if one is configured and it still fits. If it can't be made, the first reading stands. A sensitive
//      item is never sent on.
// With the general reading on (V2 UNI, `RouterDeps.understand`), 3 to 5 become: rules that settle the domain still lead
// straight to its reader; anything else gets one general reading, which describes the capture and may name one reader (or print
// the reference of a booking saved before, which names the booking reader); a reader that finds nothing leaves the description. Two calls at most. A link that 1 settled is described as well, from what
// its page says of itself. See "the general reading" below.
// Everything the model returns is validated (schemas.ts) and stays a draft: the router calls no tool, writes nothing
// and logs nothing. S1-08 calls `routeImport` on the instant lane, and `routeOvernight` then `resumeOvernight` around
// a Message Batches round trip on the overnight lane.

import {
  type AdapterRegistry, type BookingKind, type DomainDraft, type EvidenceMap, type ExtractDomain, type ExtractionInput, type Flag,
  type InboxDomain, type SensitiveClass, SLICE_DOMAINS, type Validated, type Validation,
} from "./adapter.ts";
import { pageLines } from "./adapters/link.ts";
import { type Classification, classifyByRules, readClassification, ruleGuess, scanSensitive, sensitiveGate } from "./classify.ts";
import { type ListMenu, withMenu } from "../ai/choice.ts";
import { MENU_SCHEMA } from "../ai/menu.ts";
import { changeDoubtsOf, doubtsOf } from "./confidence.ts";
import {
  type CallMode, callCostMicroUsd, type CostPolicy, estimateInputTokens, guardCall, type InboxModelConfig, type Lane,
  maxInputTokens, maxOutputTokens, modelConfigFrom, type ModelRole,
} from "./cost.ts";
import { messagesBody, type MessagesBody, type ModelClient, type ModelFailure, type ModelResult } from "./model.ts";
import {
  buildPrompt, type GuidedTask, guidedTask, localDay, MAX_OUTPUT_TOKENS, minimalText, placeholdered, placeholderedOnce, type PreparedSource, prepareSource,
  leastOutputTokens, PROMPT_VERSION, type PromptContent, type PromptTask, sendable,
} from "./prompts.ts";
import { restore, restoreJson, type Tokenised } from "../pii/tokenise.ts";
import {
  type ChangeDraft, parseReply, rejected, SCHEMA_VERSION, SCHEMAS, validateChange, validateDraft, type ValidationContext,
} from "./schemas.ts";
import { toldOf, toldReference } from "./happened.ts";
import { printedNumbers } from "./same.ts";
import { pageOf } from "./printed.ts";
import { finishedSubjects, readUnderstanding, type Understanding, withoutCoordinates } from "./understand.ts";

export type CallRecord = {
  role: ModelRole; task: PromptTask; model: string; mode: CallMode;
  inputTokens: number; outputTokens: number; cacheReadTokens: number; cacheWriteTokens: number;
  costMicroUsd: number;
  outcome: "ok" | "invalid" | "refused" | "truncated" | "failed";
};

/** One extraction, as `inbox_extractions` stores it (kind det|model, model, prompt and schema versions, draft,
 *  evidence, validation). `draft` is null when everything was dropped: the row still records why. */
export type Extraction = {
  kind: "det" | "model"; model: string | null; promptVersion: string | null; schemaVersion: string;
  /** "unknown" only for a one-pass reply rejected before it named a domain. */
  domain: InboxDomain; draft: DomainDraft | null; evidence: EvidenceMap; validation: Validation;
};

export type RouteReason =
  | "deterministic" | "extracted" | "sensitive" | "unknown_domain" | "no_extractor" | "unreadable" | "low_evidence"
  | "validation_failed" | "over_ceiling" | "model_refused" | "model_error" | "invalid_config";

export type RouteResult = {
  /** extracted: a draft to propose; review: nothing to propose, a person decides; failed: try again later (retryable)
   *  or give up. */
  status: "extracted" | "review" | "failed";
  reason: RouteReason;
  domain: InboxDomain;
  bookingKind: BookingKind | null;
  sensitive: SensitiveClass | null;
  extraction: Extraction | null;
  /** True unless the draft is fully evidenced with no flag: the policy (S1-09) may auto-file only when this is false. */
  mustReview: boolean;
  flags: Flag[];
  /** Every model call this invocation made, for `clearlist_ai_spend` (earlier invocations reported their own). */
  calls: CallRecord[];
  /** This invocation's spend; add it to the task's earlier spend. */
  costMicroUsd: number;
  /** Whether this counts as a task (D2): only a model extraction that produced a draft. */
  charge: boolean;
  retryable: boolean;
  retryAfterS: number | null;
  /** V2 UNI: what the general reading says the capture is, read now or stored before. Absent without one. */
  understanding?: Understanding;
};

/** What a capture was read as. `read`: this capture paid for the reading; false when it reuses another one's. */
type Read = { u: Understanding; read: boolean };

/** V2 UNI: what a capture's calls have settled so far. It is kept on the job, so neither a later attempt nor a change of model
 *  pays for any of it again. `nothing`: a reader already ran and found nothing, for this reason. */
export type GeneralSoFar = { u: Understanding | null; read: boolean; nothing: RouteReason | null };

/** V2 UNI: what the general reading needs from the worker. */
export type GeneralReading = {
  /** What an earlier attempt left on the job. */
  before: GeneralSoFar | null;
  /** Leaves it there for the next one. */
  keep: (s: GeneralSoFar) => Promise<void>;
  /** The same person's answer about the same content from the same model, prompt, schema and policy, or null. Asked only
   *  when the reading is due. */
  stored: () => Promise<Read | null>;
  /** Keeps a new answer before anything is built on it, so a second attempt never pays for it again. `menu`: it was made with one. */
  save: (u: Understanding, menu: boolean) => Promise<void>;
  /** The person's lists for the reading to choose from (A13), as they may be sent now, or null. Asked just before each request, so
   *  a list locked or an agreement withdrawn a moment ago counts. Absent: today's requests. */
  menu?: () => Promise<ListMenu | null>;
  /** The capture is about an item that exists: only its details matter, so no reader is run (A12, "Add from Photo or File"). */
  forItem: boolean;
  /** Whether a booking the same person saved from an earlier capture has one of these references (same.ts `printedNumbers`). */
  booked?: (references: string[]) => Promise<boolean>;
};

export type RouterDeps = {
  adapters: AdapterRegistry;
  client: ModelClient;
  /** Model per role, from the ops row (cost.ts `modelConfigFrom`). */
  models: InboxModelConfig;
  /** The tier's task ceiling and the operator's rate (D4). */
  policy: CostPolicy;
  /** What this task has already spent (earlier attempts), from the ledger. */
  spentMicroUsd?: number;
  /** S2-09: read a text the rules couldn't settle (but saw domain words in) in one call, classifying and extracting
   *  together, when it fits the ceiling. On unless false. */
  onePass?: boolean;
  /** V2: the domain to read a text with when its words name none (item-type.ts `domainHint`): one guided call, in which the
   *  model still confirms the domain or names another, instead of a classification first. Absent: today's requests. */
  hint?: ExtractDomain | null;
  /** V2 UNI: the general reading, when it is on for this person. Absent: today's requests and results. */
  understand?: GeneralReading;
};

// ---------------------------------------------------------------- the run

type Run = {
  input: ExtractionInput; deps: RouterDeps; models: InboxModelConfig; lane: Lane; source: PreparedSource; flags: Set<Flag>;
  /** The source as the model reads it: personal values as placeholders, and the map that restores them. In memory for
   *  this invocation only: never logged, stored or sent (G-D1). */
  pii: Tokenised;
  /** The task's spend so far, earlier invocations included; `calls` are this invocation's only. */
  spent: number; calls: CallRecord[];
  domain: InboxDomain; bookingKind: BookingKind | null; sensitive: SensitiveClass | null;
};

/** A short digest of [text] (two FNV-1a 32-bit hashes): enough to tell that a rebuilt request differs. */
function digest(text: string): string {
  let a = 0x811c9dc5, b = 0x01000193 ^ text.length;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    a = Math.imul(a ^ ch, 0x01000193) >>> 0;
    b = Math.imul(b ^ ch, 0x5bd1e995) >>> 0;
  }
  return a.toString(16).padStart(8, "0") + b.toString(16).padStart(8, "0");
}

/** `general`: on the general reading's path, where no request holds coordinates (understand.ts). */
function open(input: ExtractionInput, deps: RouterDeps, lane: Lane, carried?: { spent: number; flags: Flag[] }, general = deps.understand !== undefined): Run | RouteResult {
  const source = prepareSource(input, undefined, general);
  const spent = carried?.spent ?? Math.max(0, deps.spentMicroUsd ?? 0);
  // Before the placeholders, which can take one half of a pair and leave the other. A link's query is left to its own placeholder,
  // so a kept link comes back whole; the second pass is for one that got none.
  const queries = /(\bhttps?:\/\/[^\s?#]{0,500})([?#]\S*)/iu;
  const blanked = general ? source.text.split(queries).map((t, i) => i % 3 === 2 ? t : withoutCoordinates(t)).join("") : source.text;
  const tokens = placeholdered({ ...source, text: blanked }, input.knownNames, general);
  const pii = general ? { ...tokens, text: withoutCoordinates(tokens.text) } : tokens;
  const run: Run = {
    input, deps, models: deps.models, lane, source, pii, flags: new Set(carried?.flags ?? []), spent, calls: [],
    domain: "unknown", bookingKind: null, sensitive: null,
  };
  const models = modelConfigFrom(deps.models);
  if (!models.ok) return done(run, "failed", "invalid_config");
  run.models = models.value;
  if (source.suspectLines > 0) run.flags.add("injection_suspected");
  if (source.truncated) run.flags.add("truncated");
  return run;
}

function done(run: Run, status: RouteResult["status"], reason: RouteReason, extra: { extraction?: Extraction | null; failure?: ModelFailure } = {}): RouteResult {
  const extraction = extra.extraction ?? null;
  const flags = [...new Set([...run.flags, ...(extraction?.validation.flags ?? []), ...(run.sensitive ? ["sensitive" as Flag] : [])])];
  const verified = extraction?.draft != null && extraction.validation.level === "verified";
  return {
    status, reason, domain: run.domain, bookingKind: run.bookingKind, sensitive: run.sensitive, extraction,
    mustReview: !(status === "extracted" && verified && flags.length === 0),
    flags, calls: run.calls, costMicroUsd: run.calls.reduce((s, c) => s + c.costMicroUsd, 0),
    charge: status === "extracted" && extraction?.kind === "model",
    retryable: extra.failure?.retryable ?? false, retryAfterS: extra.failure?.retryAfterS ?? null,
  };
}

function validationContext(run: Run, haystack: string | null, flags: Iterable<Flag> = run.flags): ValidationContext {
  const page = run.deps.understand && haystack !== null && haystack === run.source.evidence ? { page: pageOf(run.source.text, haystack, run.input.locale) } : {};
  return { haystack, locale: run.input.locale, capturedDay: localDay(run.input.capturedAt, run.input.timeZone), url: run.input.url, flags: [...flags], ...page };
}

// ---------------------------------------------------------------- deterministic first

function deterministic(run: Run): RouteResult | null {
  const adapters = Object.values(run.deps.adapters ?? {}).filter((a) => a !== undefined);
  for (const adapter of adapters) {
    let found;
    try { found = adapter.deterministic(run.input); } catch { found = null; }
    if (!found || typeof found.evidence !== "string") continue;
    const evidence = prepareSource({ ...run.input, kind: "text", text: found.evidence, title: null, url: null, file: null });
    const flags = new Set(run.flags);
    if (evidence.suspectLines > 0) flags.add("injection_suspected");
    for (const f of found.flags ?? []) flags.add(f);
    const v = validateDraft(adapter.domain, found.raw, validationContext(run, evidence.hasText ? evidence.evidence : "", flags));
    if (v.draft === null) continue;
    run.domain = adapter.domain;
    run.sensitive = scanSensitive(run.source.text);
    for (const f of flags) run.flags.add(f);
    return done(run, "extracted", "deterministic", {
      extraction: { kind: "det", model: null, promptVersion: null, schemaVersion: SCHEMA_VERSION, domain: adapter.domain, ...v },
    });
  }
  return null;
}

// ---------------------------------------------------------------- planning and making a call

/** What an extraction call asks for: one domain, or the domain and its draft together (`combined` for a file with no
 *  text; `combined_<domain>` for a text whose domain the rules guessed, S2-09). */
export type ExtractTask = ExtractDomain | "combined" | GuidedTask;
const onePassTask = (task: PromptTask): task is "combined" | GuidedTask => task.startsWith("combined");
type Planned = { body: MessagesBody; task: PromptTask; role: ModelRole; mode: CallMode; worst: number; trimmed: boolean;
  /** The list behind each code of the menu it carries. */
  menu?: string[];
};

/** What the model reads for an extraction: the cleaned text when there is any, else the file when the API reads its
 *  type, else nothing (the item can't be read without a model it can't have). */
function extractionContent(run: Run): PromptContent | null {
  if (run.source.hasText) return { kind: "text", text: run.pii.text };
  const file = run.input.file;
  if (!file?.base64) return null;
  if (file.mime === "application/pdf") return { kind: "pdf", base64: file.base64 };
  if (file.mime === "image/jpeg" || file.mime === "image/png") return { kind: "image", mime: file.mime, base64: file.base64 };
  return null;
}

/** The least of a task's output budget a second reading is still worth making with. */
const ESCALATION_MIN_OUTPUT = 0.8;

/** Cut at a line boundary to at most `chars` characters. */
const cutText = (text: string, chars: number) => { const cut = text.slice(0, Math.max(0, chars)); const nl = cut.lastIndexOf("\n"); return nl > 0 && cut.length < text.length ? cut.slice(0, nl) : cut; };

/**
 * Plans one call under the lane's ceiling, or returns null when it can't fit. The local lower bound of what can't be
 * cut (a file, or the prompt around a text) refuses an oversize task before any call, even the free count; then the
 * count decides. Text that doesn't fit is cut at a line boundary (PLAN §5: fewer pages). A server-side fallback is
 * added only when its second attempt fits too. An answer's room is the task's whole budget when the ceiling takes it, else the
 * least it is worth asking for with. A second reading has what the first one left of the ceiling: it may ask for a
 * little less output (thinking included) before any text is cut.
 */
async function plan(run: Run, task: PromptTask, role: ModelRole, model: string, mode: CallMode, content: PromptContent, menu: ListMenu | null = null): Promise<Planned | null> {
  const { policy, client } = run.deps;
  const least = leastOutputTokens(task), leastTokens = role === "escalate" ? Math.ceil(least * ESCALATION_MIN_OUTPUT) : least;
  let maxTokens = role === "escalate" ? least : MAX_OUTPUT_TOKENS[task];
  const hint = { pdfPages: run.input.file?.pages ?? null };
  const ctx = { capturedAt: run.input.capturedAt, timeZone: run.input.timeZone, locale: run.input.locale };
  const build = (c: PromptContent, fallback: boolean) => {
    const body = messagesBody(buildPrompt(task, c, ctx), SCHEMAS[task], model, maxTokens, fallback);
    return menu ? withMenu(body, menu) : body;
  };
  const fits = (inputTokens: number, fallback = false) => guardCall(policy, run.lane, run.spent, { model, mode, inputTokens, maxTokens, fallback });

  // A one-pass read is never cut: what doesn't fit whole is classified first, then read by the domain's smaller prompt. Nor is
  // one with a menu: it is made without the menu instead (`planGeneral`).
  const cuttable = content.kind === "text" && task !== "classify" && !onePassTask(task) && !menu;
  let body = build(content, false);
  if (!guardCall(policy, run.lane, run.spent, { model, mode, maxTokens: leastTokens, fallback: false, inputTokens: estimateInputTokens(cuttable ? build({ kind: "text", text: "" }, false) : body, "lower", hint) }).ok) return null;
  let count = await client.countTokens(body, hint);
  let trimmed = false;
  if (!fits(count).ok && role !== "escalate" && maxTokens > leastTokens) { maxTokens = leastTokens; body = build(content, false); }
  if (!fits(count).ok) {
    const room = maxOutputTokens(policy, run.lane, run.spent, { model, mode, inputTokens: count });
    if (room >= leastTokens && room < maxTokens) { maxTokens = room; body = build(content, false); }
  }
  if (!fits(count).ok) {
    if (!cuttable || content.kind !== "text") return null;
    const budget = maxInputTokens(policy, run.lane, run.spent, { model, mode, maxTokens, fallback: false });
    let text = content.text;
    for (let i = 0; i < 3 && !fits(count).ok; i++) {
      text = sendable(cutText(text, Math.floor(text.length * Math.min(1, budget / Math.max(1, count)) * 0.95)));
      if (!text.trim()) return null;
      body = build({ kind: "text", text }, false);
      count = await client.countTokens(body, hint);
    }
    if (!fits(count).ok) return null;
    content = { kind: "text", text };
    trimmed = true;
  }
  const withFallback = mode === "standard" && fits(count, true).ok;
  if (withFallback) body = build(content, true);
  const guard = fits(count, withFallback);
  return guard.ok ? { body, task, role, mode, worst: guard.worstCaseMicroUsd, trimmed, ...(menu ? { menu: menu.ids } : {}) } : null;
}

/** Records a finished call's spend: the reply's billed attempts, or the reserved worst case when a timeout may have
 *  billed or a model isn't priced, so the ceiling holds across retries. */
function record(run: Run, p: Planned, r: ModelResult, outcome: CallRecord["outcome"]): void {
  let cost = 0, usage = { inputTokens: 0, outputTokens: 0, cacheReadTokens: 0, cacheWriteTokens: 0 };
  if (r.ok) {
    const costs = r.reply.attempts.map((a) => callCostMicroUsd(a.model, p.mode, a.usage));
    cost = costs.some((c) => c === null) ? p.worst : costs.reduce<number>((s, c) => s + (c ?? 0), 0);
    usage = { inputTokens: 0, outputTokens: 0, cacheReadTokens: 0, cacheWriteTokens: 0 };
    for (const a of r.reply.attempts) {
      usage.inputTokens += a.usage.inputTokens; usage.outputTokens += a.usage.outputTokens;
      usage.cacheReadTokens += a.usage.cacheReadTokens ?? 0; usage.cacheWriteTokens += a.usage.cacheWriteTokens ?? 0;
    }
  } else if (r.error === "timeout") cost = p.worst;
  run.spent += cost;
  run.calls.push({ role: p.role, task: p.task, model: p.body.model, mode: p.mode, ...usage, costMicroUsd: cost, outcome });
}

type Attempt =
  | { kind: "reply"; model: string; domain: InboxDomain; validated: Validated<DomainDraft> }
  | { kind: "classified"; reason: "sensitive" | "unknown_domain" }
  /** S2-09: a one-pass read named a remaining domain (a shopping list, an invoice): its own prompt reads it next. */
  | { kind: "routed"; domain: ExtractDomain }
  | { kind: "refused" }
  | { kind: "failed"; failure: ModelFailure };

/** Reads an extraction reply as untrusted data: a tool call, a cut-off or a refused reply is never read as a draft.
 *  A one-pass reply is read for its classification first: sensitive or unknown content keeps nothing. The reply's
 *  placeholders are restored first (G-D1), so every value and quote is checked against the original text. */
function interpret(run: Run, task: ExtractTask, p: Planned, r: ModelResult): Attempt {
  if (!r.ok) { record(run, p, r, "failed"); return { kind: "failed", failure: r }; }
  const reply = r.reply;
  const haystack = p.body.messages[0].content.some((b) => (b as { source?: { type?: string } }).source?.type === "text") ? run.source.evidence : null;
  const ctx = validationContext(run, haystack);
  if (p.trimmed) ctx.flags.push("truncated");
  if (reply.stopReason === "refusal") { record(run, p, r, "refused"); return { kind: "refused" }; }
  let domain: InboxDomain = onePassTask(task) ? "unknown" : task;
  let validated: Validated<DomainDraft>;
  if (reply.toolUse) validated = rejected(ctx, { code: "unexpected_field", path: "tool_use" });
  else if (reply.stopReason !== "end_turn") validated = rejected(ctx, { code: "shape", path: "stop_reason" });
  else {
    const parsed = parseReply(task, reply.text);
    if (!parsed.ok) validated = rejected(ctx, parsed.issue);
    else if (!onePassTask(task)) validated = validateDraft(task, restore(parsed.raw, run.pii.map), ctx);
    else {
      const raw = restore(parsed.raw, run.pii.map) as Record<string, unknown> & { domain: ExtractDomain | "unknown"; booking_kind: string; sensitive: string };
      record(run, p, r, "ok");
      if (raw.sensitive !== "none") { run.sensitive = raw.sensitive as SensitiveClass; return { kind: "classified", reason: "sensitive" }; }
      if (raw.domain === "unknown") return { kind: "classified", reason: "unknown_domain" };
      domain = run.domain = raw.domain;
      run.bookingKind = raw.domain === "booking" && raw.booking_kind !== "none" ? raw.booking_kind as BookingKind : null;
      // A domain this reply has no object for (S2-09: a shopping list or an invoice in a file's one pass; any domain but the
      // guessed one in a guided pass) is read by a second call with its own prompt.
      if (!Object.hasOwn((SCHEMAS[task] as { properties: Record<string, unknown> }).properties, raw.domain)) return { kind: "routed", domain: raw.domain };
      validated = validateDraft(raw.domain, raw[raw.domain], ctx);
      if (validated.validation.issues.length) run.calls[run.calls.length - 1].outcome = "invalid";
      return { kind: "reply", model: reply.model, domain, validated };
    }
  }
  record(run, p, r, validated.validation.issues.length ? (reply.stopReason === "max_tokens" ? "truncated" : "invalid") : "ok");
  return { kind: "reply", model: reply.model, domain, validated };
}

/** Whether another model should read the item too: a reading that isn't sure enough, one that couldn't say what the item is,
 *  or a refusal (the first model has no server-side fallback of its own). Never a sensitive item, and not a failed call,
 *  which is retried. */
const unsure = (a: Attempt): boolean =>
  a.kind === "refused" || (a.kind === "classified" && a.reason === "unknown_domain") || (a.kind === "reply" && doubtsOf(a.domain, a.validated).length > 0);

/** The better of two readings: one that read something, then fewer failed checks, then fewer doubts, then the stronger
 *  model's. A sensitive one wins. */
function better(first: Attempt, second: Attempt): Attempt {
  for (const a of [first, second]) if (a.kind === "classified" && a.reason === "sensitive") return a;
  if (second.kind === "failed") return first;
  if (second.kind !== "reply") return first.kind === "reply" ? first : second;
  if (first.kind !== "reply") return second;
  const score = (x: typeof first) => [x.validated.draft === null ? 1 : 0, x.validated.validation.issues.length, doubtsOf(x.domain, x.validated).length];
  const a = score(first), b = score(second), i = b.findIndex((n, at) => n !== a[at]);
  return i === -1 || b[i] < a[i] ? second : first;
}

/** Whether a second reading was refused by the worker for want of money or a pause, so the first one stands. Running out
 *  of time is not: the job is tried again, with time for both. Nor is a withdrawn consent or anything unexpected. */
const heldBack = (e: unknown): boolean => {
  const { name, reason } = (e ?? {}) as { name?: unknown; reason?: unknown };
  return name === "OverCeiling" || (name === "AiHeld" && reason !== "deadline");
};

function settle(run: Run, a: Attempt): RouteResult {
  if (a.kind === "failed") return done(run, "failed", "model_error", { failure: a.failure });
  if (a.kind === "refused") return done(run, "review", "model_refused");
  if (a.kind === "classified") return done(run, "review", a.reason);
  if (a.kind === "routed") return done(run, "review", "no_extractor");
  if (a.domain !== "unknown") run.domain = a.domain;
  const extraction: Extraction = { kind: "model", model: a.model, promptVersion: PROMPT_VERSION, schemaVersion: SCHEMA_VERSION, domain: a.domain, ...a.validated };
  if (a.validated.draft === null) return done(run, "review", a.validated.validation.issues.length ? "validation_failed" : "low_evidence", { extraction });
  // A remaining domain with no adapter yet (S2-10 registers them): the draft is kept for the record, nothing is proposed
  // and nothing is charged.
  if (a.domain !== "unknown" && !hasExtractor(run, a.domain)) return done(run, "review", "no_extractor", { extraction });
  return done(run, "extracted", "extracted", { extraction });
}

/** Whether `domain` is read at all: a slice domain always; a remaining domain (S2-09) once its adapter is registered. */
const hasExtractor = (run: Run, domain: ExtractDomain) => (SLICE_DOMAINS as readonly string[]).includes(domain) || !!run.deps.adapters?.[domain];

// ---------------------------------------------------------------- classification

/** `onePass`: a text read and classified in one call (S2-09); if that call doesn't fit the ceiling, the router falls back
 *  to `classifyByModel` and the domain's own prompt. */
type Classified = { ok: true; task: ExtractTask; content: PromptContent; onePass: boolean } | { ok: false; result: RouteResult };

async function classify(run: Run): Promise<Classified> {
  // The gate reads the placeholdered text for bank and health (AI-07): an invoice's payee details or a shopping list's
  // medication, once placeholders, no longer stop it; a statement or a prescription record still does.
  run.sensitive = sensitiveGate(run.source.text, run.pii.text);
  if (run.sensitive) return { ok: false, result: done(run, "review", "sensitive") };

  const content = extractionContent(run);
  const cls: Classification | null = classifyByRules(run.input, run.source, run.sensitive);
  if (!cls && !run.source.hasText) {
    // A file with no text is read once: classified and extracted in the same call.
    return content ? { ok: true, task: "combined", content, onePass: false } : { ok: false, result: done(run, "review", "unreadable") };
  }
  if (!cls) {
    // S2-09: the rules couldn't settle it but guessed a domain: one call classifies it and, if the guess is right, extracts it.
    const guess = run.deps.onePass !== false ? ruleGuess(run.source) ?? run.deps.hint ?? null : null;
    if (guess && content?.kind === "text" && hasExtractor(run, guess)) return { ok: true, task: guidedTask(guess), content, onePass: true };
    return classifyByModel(run, content);
  }
  return classified(run, cls, content);
}

/** The model classifies a minimal excerpt (contact details, links and ids blanked out), then the domain's prompt reads it. */
async function classifyByModel(run: Run, content: PromptContent | null): Promise<Classified> {
  const excerpt = minimalText(run.source, run.pii);
  if (!excerpt) return { ok: false, result: done(run, "review", "unknown_domain") };
  const first = await classifyWith(run, excerpt, "classify", run.models.classify);
  if ("status" in first) return { ok: false, result: first };
  if (first.domain !== "unknown" || first.sensitive || !run.models.escalate) return classified(run, first, content);
  // It couldn't say what this is: the stronger model looks once, if it can.
  let second: Classification | RouteResult | null = null;
  try { second = await classifyWith(run, excerpt, "escalate", run.models.escalate); } catch (e) { if (!heldBack(e)) throw e; }
  return classified(run, second && !("status" in second) ? second : first, content);
}

async function classifyWith(run: Run, excerpt: string, role: ModelRole, model: string): Promise<Classification | RouteResult> {
  const p = await plan(run, "classify", role, model, "standard", { kind: "text", text: excerpt });
  if (!p) return done(run, "review", "over_ceiling");
  const r = await run.deps.client.send(p.body);
  if (!r.ok) { record(run, p, r, "failed"); return done(run, "failed", "model_error", { failure: r }); }
  const usable = !r.reply.toolUse && r.reply.stopReason === "end_turn";
  // The quote is checked against the excerpt with its placeholders restored, as a draft's quotes are (G-D1).
  const cls: Classification = usable
    ? readClassification(restoreJson(r.reply.text, run.pii.map), restore(excerpt, run.pii.map))
    : { domain: "unknown", bookingKind: null, sensitive: null, by: "model", evidence: [] };
  record(run, p, r, r.reply.stopReason === "refusal" ? "refused" : usable && parseReply("classify", r.reply.text).ok ? "ok" : "invalid");
  return cls;
}

function classified(run: Run, cls: Classification, content: PromptContent | null): Classified {
  run.domain = cls.domain;
  run.bookingKind = cls.bookingKind;
  run.sensitive = cls.sensitive;
  if (cls.sensitive) return { ok: false, result: done(run, "review", "sensitive") };
  if (cls.domain === "unknown") return { ok: false, result: done(run, "review", "unknown_domain") };
  // A remaining domain with no adapter yet is not read (S2-09): nothing could be proposed from it.
  if (!hasExtractor(run, cls.domain)) return { ok: false, result: done(run, "review", "no_extractor") };
  // A link with nothing to read is the link adapter's job (PLAN §7: no model for a bare link).
  if (!content) return { ok: false, result: done(run, "review", cls.domain === "link" ? "no_extractor" : "unreadable") };
  return { ok: true, task: cls.domain, content, onePass: false };
}

// ---------------------------------------------------------------- entry points

/**
 * The instant lane: deterministic parse, sensitive scan, classification and extraction with standard calls, then one
 * more reading by the stronger model when the first isn't sure enough and it fits. The worker (S1-08) stores `extraction`, records `calls`, settles
 * or releases the task by `charge`, and backs off on a retryable failure.
 */
export async function routeImport(input: ExtractionInput, deps: RouterDeps): Promise<RouteResult> {
  const run = open(input, deps, "instant");
  if (!("source" in run)) return run;
  const det = deterministic(run);
  if (det) return describedLink(run, det);
  if (deps.understand) return generalImport(run, deps.understand);
  let c = await classify(run);
  if (!c.ok) return c.result;

  let first = await attemptExtraction(run, c.task, c.content, "extract", run.models.extract);
  if (first === null && c.onePass) {
    // It doesn't fit whole in one pass: classify the excerpt, then read it with the domain's prompt, trimmed to fit.
    c = await classifyByModel(run, c.content);
    if (!c.ok) return c.result;
    first = await attemptExtraction(run, c.task, c.content, "extract", run.models.extract);
  }
  if (first === null) return done(run, "review", "over_ceiling");
  if (first.kind === "routed") {
    // A shopping list or an invoice, named in one pass: read it with its own prompt (trimmed to fit), if it has an adapter.
    if (!hasExtractor(run, first.domain)) return done(run, "review", "no_extractor");
    c = { ok: true, task: first.domain, content: c.content, onePass: false };
    first = await attemptExtraction(run, c.task, c.content, "extract", run.models.extract);
    if (first === null) return done(run, "review", "over_ceiling");
  }
  return settle(run, await checked(run, c.task, c.content, first));
}

/** `first`, or the stronger model's reading of the same item when `first` isn't sure enough and that one is better. */
async function checked(run: Run, task: ExtractTask, content: PromptContent, first: Attempt): Promise<Attempt> {
  const model = run.models.escalate;
  if (!model || !unsure(first)) return first;
  const { domain, bookingKind } = run;
  let second: Attempt | null = null;
  try {
    second = await attemptExtraction(run, task, content, "escalate", model);
    if (second?.kind === "routed" && hasExtractor(run, second.domain)) second = await attemptExtraction(run, second.domain, content, "escalate", model);
  } catch (e) { if (!heldBack(e)) throw e; }
  const best = second ? better(first, second) : first;
  if (best === first) { run.domain = domain; run.bookingKind = bookingKind; }
  return best;
}

async function attemptExtraction(run: Run, task: ExtractTask, content: PromptContent, role: ModelRole, model: string): Promise<Attempt | null> {
  const p = await plan(run, task, role, model, "standard", content);
  if (!p) return null;
  return interpret(run, task, p, await run.deps.client.send(p.body));
}

/** What the worker keeps between submitting an overnight batch request and reading its result. JSON-serialisable. */
export type OvernightState = {
  v: 1;
  task: ExtractTask | "understand";
  domain: InboxDomain;
  bookingKind: BookingKind | null;
  role: "extract" | "escalate";
  /** The task's spend so far, earlier attempts included; this request's cost is added when its result is read. */
  spentMicroUsd: number;
  flags: Flag[];
  /** The planned request's worst case, recorded as spent if its result can't be priced. */
  worstMicroUsd: number;
  trimmed: boolean;
  /** The first reply, kept to compare with an escalation's. */
  previous: { model: string; domain: InboxDomain; validated: Validated<DomainDraft> } | null;
  /** A digest of the placeholdered text the request carried (G-D1). The map itself is never kept: the resume rebuilds
   *  it from the stored item, and this check refuses to restore with a map that would differ (a detector changed by a
   *  deploy in between). Absent on states written before G-D1. */
  pii?: string;
  /** V2 UNI: on the general reading's path. */
  general?: GeneralSoFar;
  /** A13: the list behind each code of the menu the request carried. Ids only. */
  menu?: string[];
};

/** `calls` on a batch step are the calls this invocation made before it (a model classification), for the ledger. */
export type OvernightStep =
  | { kind: "done"; result: RouteResult }
  /** `otherwise`: on a second reading, the first one's result, which stands if this request can't be made. */
  | { kind: "batch"; state: OvernightState; body: MessagesBody; calls: CallRecord[]; otherwise?: RouteResult };

/**
 * The overnight lane, first half: everything up to the extraction call, which comes back as a Message Batches request
 * (`body`, submitted under the job's id as `custom_id`) priced at batch rates under the overnight ceiling. A model
 * classification, when the rules can't decide, is a small standard call made now.
 */
export async function routeOvernight(input: ExtractionInput, deps: RouterDeps): Promise<OvernightStep> {
  const run = open(input, deps, "overnight");
  if (!("source" in run)) return { kind: "done", result: run };
  const det = deterministic(run);
  if (det) return { kind: "done", result: await describedLink(run, det) };
  if (deps.understand) return generalOvernight(run, deps.understand);
  let c = await classify(run);
  if (!c.ok) return { kind: "done", result: c.result };
  if (c.onePass) {
    const p = await plan(run, c.task, "extract", run.models.extract, "batch", c.content);
    if (p) return batchOf(run, p, c.task, "extract", null);
    // It doesn't fit whole in one pass: classify the excerpt now, then batch the domain's prompt, trimmed to fit.
    c = await classifyByModel(run, c.content);
    if (!c.ok) return { kind: "done", result: c.result };
  }
  return batchStep(run, c.task, c.content, "extract", run.models.extract, null);
}

async function batchStep(run: Run, task: ExtractTask, content: PromptContent, role: "extract" | "escalate", model: string, first: Attempt | null): Promise<OvernightStep> {
  const p = await plan(run, task, role, model, "batch", content);
  if (!p) return { kind: "done", result: first ? settle(run, first) : done(run, "review", "over_ceiling") };
  const previous = first?.kind === "reply" ? { model: first.model, domain: first.domain, validated: first.validated } : null;
  const step = batchOf(run, p, task, role, previous);
  return first && step.kind === "batch" ? { ...step, otherwise: settle(run, first) } : step;
}

function batchOf(run: Run, p: Planned, task: OvernightState["task"], role: "extract" | "escalate", previous: OvernightState["previous"]): OvernightStep {
  return {
    kind: "batch", body: p.body, calls: run.calls,
    state: { v: 1, task, domain: run.domain, bookingKind: run.bookingKind, role, spentMicroUsd: run.spent, flags: [...run.flags], worstMicroUsd: p.worst, trimmed: p.trimmed, previous, pii: digest(run.pii.text), ...(p.menu ? { menu: p.menu } : {}) },
  };
}

/**
 * The overnight lane, second half: the batch result for the request `routeOvernight` (or an earlier resume) returned.
 * When that reading isn't sure enough and an `escalate` model still fits, the second reading comes back as the next batch
 * request; otherwise the result is final.
 */
export async function resumeOvernight(input: ExtractionInput, state: OvernightState, result: ModelResult, deps: RouterDeps): Promise<OvernightStep> {
  const opened = open(input, deps, "overnight", { spent: state.spentMicroUsd, flags: state.flags }, state.general !== undefined);
  if (!("source" in opened)) return { kind: "done", result: opened };
  const run = opened;
  run.domain = state.domain;
  run.bookingKind = state.bookingKind;
  // The map is rebuilt from the same stored text; if the placeholders could differ from those sent, nothing is restored
  // with it: the item goes to a person, uncharged. A batch submitted before V2 was placeholdered in one pass.
  const now = run.pii;
  let sent = now;
  if (typeof state.pii === "string" && state.pii !== digest(sent.text)) sent = placeholderedOnce(run.source, input.knownNames);
  if (typeof state.pii === "string" && state.pii !== digest(sent.text)) return { kind: "done", result: done(run, "review", "validation_failed") };
  const model = state.role === "extract" ? run.models.extract : run.models.escalate ?? run.models.extract;
  const content = extractionContent(run);
  if (!content) return { kind: "done", result: done(run, "review", "unreadable") };
  // The request's model and content type, rebuilt from the same input: the reply is read against the same evidence.
  const ctx = { capturedAt: input.capturedAt, timeZone: input.timeZone, locale: input.locale };
  const body = messagesBody(buildPrompt(state.task, content, ctx), SCHEMAS[state.task], model, MAX_OUTPUT_TOKENS[state.task], false);
  const p: Planned = { body, task: state.task, role: state.role, mode: "batch", worst: state.worstMicroUsd, trimmed: state.trimmed };
  // The reply is restored with the map of what was sent; a further request (`content`) is made from today's text.
  run.pii = sent;
  if (state.task === "understand") {
    // The switch was turned off while the batch ran: what was read is recorded as spent, and a person decides.
    if (!deps.understand) { record(run, p, result, result.ok ? "ok" : "failed"); return { kind: "done", result: done(run, "review", "unknown_domain") }; }
    // What the night's answer may name is what may be named now: a list locked since, or an agreement withdrawn, is out.
    const now = state.menu ? await deps.understand.menu?.() ?? null : null;
    const read = await interpretGeneral(run, deps.understand, state.menu ? { ...p, menu: state.menu } : p, result, now?.ids ?? null);
    return "status" in read ? { kind: "done", result: read } : generalNext(run, deps.understand, { ...read, nothing: state.general?.nothing ?? null }, content);
  }
  const attempt = interpret(run, state.task, p, result);
  run.pii = now;
  if (state.general && deps.understand) return generalAfterReader(run, deps.understand, settle(run, attempt), state.general, content);
  if (attempt.kind === "routed") {
    // A shopping list or an invoice, named in one pass: the next batch request reads it with its own prompt.
    if (hasExtractor(run, attempt.domain)) return batchStep(run, attempt.domain, content, state.role, model, state.previous && { kind: "reply", ...state.previous });
    if (!state.previous) return { kind: "done", result: done(run, "review", "no_extractor") };
  }
  const best = state.previous ? better({ kind: "reply", ...state.previous }, attempt) : attempt;
  if (state.role === "extract" && run.models.escalate && unsure(attempt)) return batchStep(run, state.task, content, "escalate", run.models.escalate, attempt);
  return { kind: "done", result: settle(run, best) };
}

// ---------------------------------------------------------------- the general reading (V2 UNI; ARCHITECTURE.md A12)

/** The most model calls one capture gets on this path, however many models are configured. */
const GENERAL_CALLS = 2;
const NOTHING_YET: GeneralSoFar = { u: null, read: false, nothing: null };

/** The reading to use without a call: the one in hand, else the one stored for this content. */
const inHand = async (g: GeneralReading, soFar: GeneralSoFar | null): Promise<Read | null> => soFar?.u ? { u: soFar.u, read: soFar.read } : await g.stored();

/** `result` with what the capture is. A reading that recognised something is a task even when no reader found a draft in it;
 *  one reused, or one that recognised nothing, isn't. */
const described = (result: RouteResult, { u, read }: Read): RouteResult =>
  ({ ...result, understanding: u, charge: result.charge || (result.status === "review" && !result.sensitive && read && u.subjects.length > 0) });

/** Where the capture goes first: held, to the reader that rules already chose, or to the general reading. */
function generalStart(run: Run, g: GeneralReading): { result: RouteResult } | { reader: ExtractDomain | null; content: PromptContent } {
  run.sensitive = sensitiveGate(run.source.text, run.pii.text);
  if (run.sensitive) return { result: done(run, "review", "sensitive") };
  const content = extractionContent(run), cls = classifyByRules(run.input, run.source, run.sensitive);
  if (cls) { run.domain = cls.domain; run.bookingKind = cls.bookingKind; run.sensitive = cls.sensitive; }
  if (run.sensitive) return { result: done(run, "review", "sensitive") };
  if (!content) return { result: done(run, "review", cls?.domain === "link" ? "no_extractor" : "unreadable") };
  return { content, reader: cls && cls.domain !== "unknown" && !g.forItem && hasExtractor(run, cls.domain) ? cls.domain : null };
}

/** The reader `u` names, if this capture may have one. When it names none but the capture prints the reference of a booking
 *  saved before, it is the booking reader's: a change to a booking often says nothing else that reads like one. */
async function readerOf(run: Run, g: GeneralReading, u: Understanding): Promise<ExtractDomain | null> {
  if (g.forItem) return null;
  if (u.helper) return hasExtractor(run, u.helper) ? u.helper : null;
  const numbers = g.booked && hasExtractor(run, "booking") ? [...toldReference(u), ...printedNumbers(u)] : [];
  return numbers.length && await g.booked!(numbers) ? "booking" : null;
}

/** The general reading's request, with the person's lists when there are any and they fit whole; without them otherwise: the
 *  capture's own text is never cut to make room for a menu. A capture about an item that exists needs no list. */
async function planGeneral(run: Run, g: GeneralReading, mode: CallMode, content: PromptContent): Promise<Planned | null> {
  const menu = g.forItem ? null : await g.menu?.() ?? null;
  const p = menu && await plan(run, "understand", "extract", run.models.extract, mode, content, menu);
  return p || plan(run, "understand", "extract", run.models.extract, mode, content);
}

/** Reads the general reply as untrusted data, and keeps the answer; or the result that ends the run. `may`: the lists it may name,
 *  those of its menu unless some have gone since; null when none may be named any more. */
async function interpretGeneral(run: Run, g: GeneralReading, p: Planned, r: ModelResult, may: readonly string[] | null = p.menu ?? null): Promise<Read | RouteResult> {
  if (!r.ok) { record(run, p, r, "failed"); return done(run, "failed", "model_error", { failure: r }); }
  const reply = r.reply;
  if (reply.stopReason === "refusal") { record(run, p, r, "refused"); return done(run, "review", "model_refused"); }
  // One that ran out of room keeps the subjects it had finished.
  const cut = reply.stopReason === "max_tokens", text = cut && reply.text !== null ? finishedSubjects(reply.text) : reply.text;
  const parsed = !reply.toolUse && text !== null && (cut || reply.stopReason === "end_turn") ? parseReply("understand", text, p.menu ? MENU_SCHEMA : undefined) : null;
  record(run, p, r, cut ? "truncated" : parsed?.ok ? "ok" : "invalid");
  if (!parsed?.ok) return done(run, "review", "validation_failed");
  if (p.trimmed || cut) run.flags.add("truncated");
  const { sensitive, understanding } = readUnderstanding(parsed.raw, {
    haystack: run.source.hasText ? run.source.evidence : null, text: run.source.text, locale: run.input.locale, map: run.pii.map, knownNames: run.input.knownNames, url: run.input.url, capturedAt: run.input.capturedAt,
    ...(p.menu && may ? { menu: p.menu.map((l) => may.includes(l) ? l : null) } : {}),
  });
  if (sensitive) { run.sensitive = sensitive; return done(run, "review", "sensitive"); }
  if (cut) understanding.more = true;
  const change = toldOf(parsed.raw, run.source.hasText ? run.source.evidence : null, run.pii.map), u: Understanding = change ? Object.assign(understanding, { change }) : understanding;
  await g.save(u, p.menu !== undefined);
  return { u, read: true };
}

/** `nothing`: why the reader before it found nothing, kept before the call so that a retry of the call is only that. */
async function readGeneral(run: Run, g: GeneralReading, content: PromptContent, nothing: RouteReason | null): Promise<Read | RouteResult> {
  const held = await inHand(g, g.before);
  if (held) return held;
  const p = await planGeneral(run, g, "standard", content);
  if (!p) return done(run, "review", "over_ceiling");
  if (nothing && !g.before?.nothing) await g.keep({ ...NOTHING_YET, nothing });
  return interpretGeneral(run, g, p, await run.deps.client.send(p.body));
}

/** The operator paused this reader (the worker's DomainPaused). */
const paused = (e: unknown): boolean => (e as { name?: unknown } | null)?.name === "DomainPaused";

/** The instant lane's general path. */
async function generalImport(run: Run, g: GeneralReading): Promise<RouteResult> {
  const start = generalStart(run, g);
  if ("result" in start) return start.result;
  const { content } = start;
  // What a reader that found nothing leaves: its reason, and the money for one more call.
  let nothing: RouteResult | null = g.before?.nothing ? done(run, "review", g.before.nothing) : null;
  // Calls whose answers an earlier attempt left count too.
  let earlier = nothing ? 1 : 0;
  const reader = async (domain: ExtractDomain): Promise<RouteResult> => {
    run.domain = domain;
    const first = await attemptExtraction(run, domain, content, "extract", run.models.extract);
    if (first === null) return done(run, "review", "over_ceiling");
    return settle(run, earlier + run.calls.length < GENERAL_CALLS ? await checked(run, domain, content, first) : first);
  };
  if (start.reader && !nothing) {
    nothing = await reader(start.reader);
    if (nothing.status === "failed" || nothing.sensitive || run.calls.length >= GENERAL_CALLS) return nothing;
    if (nothing.status === "extracted") return alsoDescribed(run, g, content, nothing);
  }
  let read: Read | RouteResult;
  const made = run.calls.length;
  try { read = await readGeneral(run, g, content, nothing?.reason ?? null); } catch (e) { if (!nothing || !heldBack(e)) throw e; return again(run, nothing); }
  if ("status" in read) return nothing && read.status === "review" && !read.sensitive ? again(run, nothing) : read;
  if (nothing) return described(again(run, nothing), read);
  if (read.read && run.calls.length === made) earlier++;
  const domain = await readerOf(run, g, read.u);
  if (!domain) { run.domain = "unknown"; run.bookingKind = null; return described(done(run, "review", "unknown_domain"), read); }
  try { return described(await reader(domain), read); } catch (e) {
    // No money for the reader, or it is paused: the description stands.
    if (!heldBack(e) && !paused(e)) throw e;
    return described(done(run, "review", "over_ceiling"), read);
  }
}

/** The draft of a reader that rules chose, with what the capture is: a reader fills in its own form, which has no place for what
 *  sort of thing it is or for its other details. The draft stands by itself when the reading can't be made or gives nothing. */
async function alsoDescribed(run: Run, g: GeneralReading, content: PromptContent, drafted: RouteResult): Promise<RouteResult> {
  let read: Read | RouteResult;
  // One that recognised nothing isn't kept: the app would say so beside a draft that says what it is.
  const told: GeneralReading = { ...g, save: async (u, menu) => { if (u.subjects.length) await g.save(u, menu); } };
  try { read = await readGeneral(run, told, content, null); } catch (e) { if (!heldBack(e) && !paused(e)) throw e; return again(run, drafted); }
  if ("status" in read) return read.sensitive ? read : again(run, drafted);
  return read.u.subjects.length ? described(again(run, drafted), read) : again(run, drafted);
}

/** A link, with what its page is about: the rules have only a title and an address, and one shop's links are for many lists. One
 *  small call, on either lane, that counts as no task. The link is filed the same without it. */
async function describedLink(run: Run, link: RouteResult): Promise<RouteResult> {
  const g = run.deps.understand, text = g && !g.forItem && link.domain === "link" && !link.sensitive ? pageLines(run.input) : null;
  const page = text === null ? null : open({ ...run.input, title: null, text }, run.deps, run.lane);
  if (!g || !page || !("source" in page)) return link;
  const content = sensitiveGate(page.source.text, page.pii.text) ? null : extractionContent(page);
  if (!content) return link;
  try {
    const read = await alsoDescribed(page, g, content, link);
    return read.sensitive ? again(page, link) : read;
  } catch (e) {
    // No agreement: the whole capture is held for that later on, as it always was.
    if ((e as { name?: unknown } | null)?.name !== "ConsentHeld") throw e;
    return link;
  }
}

/** `result` again, with every call made since. */
const again = (run: Run, result: RouteResult): RouteResult => ({ ...result, calls: run.calls, costMicroUsd: run.calls.reduce((s, c) => s + c.costMicroUsd, 0) });

/** The overnight lane's general path: the same steps, each call a batch request of its own. */
async function generalOvernight(run: Run, g: GeneralReading): Promise<OvernightStep> {
  const start = generalStart(run, g);
  if ("result" in start) return { kind: "done", result: start.result };
  const nothing = g.before?.nothing ?? null;
  if (start.reader && !nothing) return generalBatch(run, g, start.reader, start.content, NOTHING_YET, null);
  const held = await inHand(g, g.before);
  return held ? generalNext(run, g, { ...held, nothing }, start.content)
    : generalBatch(run, g, "understand", start.content, { ...NOTHING_YET, nothing }, nothing ? done(run, "review", nothing) : null);
}

/** One batch request on the general path. `otherwise`: what is known already, which stands when this request doesn't fit, can't
 *  be paid for, or asks a paused reader; null for the first one, which then waits or goes to review like any other. */
async function generalBatch(run: Run, g: GeneralReading, task: ExtractDomain | "understand", content: PromptContent, general: GeneralSoFar, otherwise: RouteResult | null): Promise<OvernightStep> {
  if (task !== "understand") run.domain = task;
  let p: Planned | null;
  try { p = task === "understand" ? await planGeneral(run, g, "batch", content) : await plan(run, task, "extract", run.models.extract, "batch", content); } catch (e) { if (!otherwise || (!heldBack(e) && !paused(e))) throw e; p = null; }
  if (!p) return { kind: "done", result: otherwise ?? done(run, "review", "over_ceiling") };
  const step = batchOf(run, p, task, "extract", null);
  return step.kind === "batch" ? { ...step, state: { ...step.state, general }, ...(otherwise ? { otherwise } : {}) } : step;
}

/** After the general reading: the reader it names, unless one has run, else what it says. */
async function generalNext(run: Run, g: GeneralReading, { nothing, ...read }: Read & { nothing: RouteReason | null }, content: PromptContent): Promise<OvernightStep> {
  const domain = nothing ? null : await readerOf(run, g, read.u);
  if (domain) { run.domain = domain; return generalBatch(run, g, domain, content, { ...read, nothing: null }, described(done(run, "review", "over_ceiling"), read)); }
  if (!nothing) { run.domain = "unknown"; run.bookingKind = null; }
  return { kind: "done", result: described(done(run, "review", nothing ?? "unknown_domain"), read) };
}

/** After a reader: its draft, or the general reading when there has been none. */
async function generalAfterReader(run: Run, g: GeneralReading, result: RouteResult, soFar: GeneralSoFar, content: PromptContent): Promise<OvernightStep> {
  if (result.status === "failed" || result.sensitive) return { kind: "done", result };
  const held = await inHand(g, soFar);
  if (held) return { kind: "done", result: described(result, held) };
  return result.status === "extracted" ? { kind: "done", result } : generalBatch(run, g, "understand", content, { ...NOTHING_YET, nothing: result.reason }, result);
}

// ---------------------------------------------------------------- change notices (S2-03)

export type ChangeRouteReason =
  | "extracted" | "no_change" | "sensitive" | "unreadable" | "over_ceiling" | "model_refused" | "model_error" | "invalid_config"
  | "validation_failed";

/** What `routeChange` read. `change` holds the validated notice (draft null: no notice the evidence supports). */
export type ChangeRoute = {
  /** read: a validated notice to reconcile; review: nothing to act on, a person decides; failed: try again later. */
  status: "read" | "review" | "failed";
  reason: ChangeRouteReason;
  change: Validated<ChangeDraft> | null;
  model: string | null;
  flags: Flag[];
  calls: CallRecord[];
  costMicroUsd: number;
  /** A model reading that produced a notice is a task (D2), like an extraction. */
  charge: boolean;
  retryable: boolean;
  retryAfterS: number | null;
};

/**
 * Reads a change notice (an amendment, a cancellation or a refund) with the typed `change` schema, for reconcile.ts:
 * the worker calls it only when `reconcile` answers `next: "read_change"` (a cue and a matching reference were found,
 * but the rules couldn't read the notice). Text only, one standard call under the lane's ceiling, and one more by the
 * stronger model when that isn't sure enough; the reply is validated against the source like any draft (schemas.ts `validateChange`). A sensitive item is never sent.
 */
export async function routeChange(input: ExtractionInput, deps: RouterDeps, lane: Lane = "instant"): Promise<ChangeRoute> {
  const opened = open(input, deps, lane);
  const result = (run: Run | null, status: ChangeRoute["status"], reason: ChangeRouteReason, change: Validated<ChangeDraft> | null = null,
    model: string | null = null, failure?: ModelFailure): ChangeRoute => ({
    status, reason, change, model,
    flags: [...new Set([...(run?.flags ?? []), ...(change?.validation.flags ?? [])])],
    calls: run?.calls ?? [], costMicroUsd: (run?.calls ?? []).reduce((s, c) => s + c.costMicroUsd, 0),
    charge: status === "read", retryable: failure?.retryable ?? false, retryAfterS: failure?.retryAfterS ?? null,
  });
  if (!("source" in opened)) return result(null, "failed", "invalid_config");
  const run = opened;
  if (sensitiveGate(run.source.text, run.pii.text)) return result(run, "review", "sensitive");
  if (!run.source.hasText) return result(run, "review", "unreadable");
  type Read = { reason: "refused" } | { v: Validated<ChangeDraft>; model: string };
  const read = async (role: ModelRole, model: string): Promise<Read | ModelFailure | null> => {
    const p = await plan(run, "change", role, model, "standard", { kind: "text", text: run.pii.text });
    if (!p) return null;
    const r = await run.deps.client.send(p.body);
    if (!r.ok) { record(run, p, r, "failed"); return r; }
    if (r.reply.stopReason === "refusal") { record(run, p, r, "refused"); return { reason: "refused" }; }
    const ctx = validationContext(run, run.source.evidence);
    if (p.trimmed) ctx.flags.push("truncated");
    let v: Validated<ChangeDraft>;
    if (r.reply.toolUse) v = rejected(ctx, { code: "unexpected_field", path: "tool_use" });
    else if (r.reply.stopReason !== "end_turn") v = rejected(ctx, { code: "shape", path: "stop_reason" });
    else {
      const parsed = parseReply("change", r.reply.text);
      v = parsed.ok ? validateChange(restore(parsed.raw, run.pii.map), ctx) : rejected(ctx, parsed.issue);
    }
    record(run, p, r, v.validation.issues.length ? (r.reply.stopReason === "max_tokens" ? "truncated" : "invalid") : "ok");
    return { v, model: r.reply.model };
  };
  let best = await read("extract", run.models.extract);
  if (best === null) return result(run, "review", "over_ceiling");
  if ("ok" in best) return result(run, "failed", "model_error", null, null, best);
  if (run.models.escalate && ("reason" in best || changeDoubtsOf(best.v).length > 0)) {
    let second: Read | ModelFailure | null = null;
    try { second = await read("escalate", run.models.escalate); } catch (e) { if (!heldBack(e)) throw e; }
    if (second && "v" in second && ("reason" in best || changeDoubtsOf(second.v).length <= changeDoubtsOf(best.v).length)) best = second;
  }
  if ("reason" in best) return result(run, "review", "model_refused");
  const { v, model } = best;
  if (v.draft === null) return result(run, "review", v.validation.issues.length ? "validation_failed" : "no_change", v, model);
  return result(run, "read", "extracted", v, model);
}
