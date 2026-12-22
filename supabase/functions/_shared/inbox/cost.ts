// Smart Inbox cost guard (docs/universal-inbox/PLAN.md §5). The one table of model ids and prices is MODEL_CATALOG
// below: no other file names a model or a price. The per-task ceiling comes from the plan tier (`task_ceiling_pence`)
// and the operator's `usd_per_gbp` rate (D4), both read from config by the caller. Pure TypeScript: no network, no
// database, no logs. Money is integer nano-USD per token (USD per MTok × 1000), so every sum is exact.

/** Where the prices come from, and when they were read. S2-15 confirms them on the live pricing page. */
export const PRICE_SOURCE =
  "claude-api skill, 'Current Models' table (cached 2026-12-10); Message Batches bill 50% of every token " +
  "(shared/cost-optimization.md §2.5); Sonnet 5.6's server-side fallback re-runs a refusal on Claude Sonnet 5.5 or Claude Sonnet 5, " +
  "which cost the same (shared/model-migration.md, Migrating to Claude Sonnet 5.6)";
export const PRICE_READ_ON = "2026-12-22";

export type CallMode = "standard" | "batch";
export type Lane = "instant" | "overnight";
type Rates = { input: number; output: number };

export type ModelEntry = {
  id: string;
  /** Capability order. Escalation must go to a higher rank. */
  rank: number;
  /** Whether an operator may give it a role. Sonnet 5 is listed only to price a fallback attempt; Sonnet 5.5 stays selectable
   *  because the live ops row names it until 20261229100000 is applied, and to go back to. */
  selectable: boolean;
  /** Nano-USD per token. */
  standard: Rates;
  batch: Rates;
  /** A higher price for the whole request when its input is over `above` tokens. */
  longContext: { above: number; standard: Rates; batch: Rates } | null;
  /** The model `fallbacks: "default"` re-runs a refusal on (priced from this table); null when the model has none. */
  serverFallback: string | null;
};

const SONNET_5_6 = "claude-sonnet-5-6";
const SONNET_5_5 = "claude-sonnet-5-5";
const SONNET_5 = "claude-sonnet-5";
const HAIKU_5_5 = "claude-haiku-5-5";

export const MODEL_CATALOG: Readonly<Record<string, ModelEntry>> = {
  // $2 / $10 per MTok; batch $1 / $5. Cache reads $0.10 (not used by the inbox).
  [SONNET_5_6]: { id: SONNET_5_6, rank: 3, selectable: true, standard: { input: 2000, output: 10000 }, batch: { input: 1000, output: 5000 }, longContext: null, serverFallback: SONNET_5_5 },
  // $2 / $10 per MTok; batch $1 / $5.
  [SONNET_5_5]: { id: SONNET_5_5, rank: 2, selectable: true, standard: { input: 2000, output: 10000 }, batch: { input: 1000, output: 5000 }, longContext: null, serverFallback: SONNET_5 },
  // $2 / $10 per MTok; batch $1 / $5.
  [SONNET_5]: { id: SONNET_5, rank: 2, selectable: false, standard: { input: 2000, output: 10000 }, batch: { input: 1000, output: 5000 }, longContext: null, serverFallback: null },
  // $0.10 / $0.50 per MTok up to 100K input tokens, $0.50 / $2.50 above; batch half. No server-side fallback.
  [HAIKU_5_5]: {
    id: HAIKU_5_5, rank: 1, selectable: true, standard: { input: 100, output: 500 }, batch: { input: 50, output: 250 },
    longContext: { above: 100_000, standard: { input: 500, output: 2500 }, batch: { input: 250, output: 1250 } }, serverFallback: null,
  },
};

/** The models an operator may choose, and the cheapest of them (V2's bounded, high-volume purposes: `_shared/ai/purposes.ts`). */
export const SELECTABLE_MODELS: readonly string[] = Object.values(MODEL_CATALOG).filter((m) => m.selectable).map((m) => m.id);
/** The newest Haiku and the newest Sonnet. Everything that calls a model names one of these two, so a new version is one edit
 *  here, with its price, and tests/ai-models.test.mjs fails if another file names a model of its own. */
export const SMALL_MODEL = HAIKU_5_5;
export const STRONG_MODEL = SONNET_5_6;
/** What reads an answer again when Haiku's isn't sure enough (confidence.ts, ai/gateway.ts): STRONG_MODEL, or null for no
 *  second reading. Null for now, so Haiku does everything while it is tested (the owner, 22 December 2026). To turn it on
 *  without a deploy: the inbox's ops row (`model_escalate`); the assistant's secret ASSISTANT_SECOND_READING. */
export const SECOND_MODEL: string | null = null;

/** The roles a model plays, and the default: Haiku classifies and extracts. `escalate` reads the item again when the result
 *  isn't sure enough. The ops row can name others. */
export type ModelRole = "classify" | "extract" | "escalate";
export type InboxModelConfig = { classify: string; extract: string; escalate: string | null };
export const DEFAULT_MODEL_CONFIG: Readonly<InboxModelConfig> = { classify: SMALL_MODEL, extract: SMALL_MODEL, escalate: SECOND_MODEL };

/** A role's model from the ops row, checked against the catalog. Unknown ids are refused: no price, no call (§4.28). */
export function modelConfigFrom(value: unknown): { ok: true; value: InboxModelConfig } | { ok: false; reason: string } {
  if (value === undefined || value === null) return { ok: true, value: { ...DEFAULT_MODEL_CONFIG } };
  if (typeof value !== "object" || Array.isArray(value)) return { ok: false, reason: "model config must be an object" };
  const v = value as Record<string, unknown>;
  for (const key of Object.keys(v)) if (!["classify", "extract", "escalate"].includes(key)) return { ok: false, reason: `unknown model role ${key}` };
  const pick = (key: "classify" | "extract") => v[key] === undefined ? DEFAULT_MODEL_CONFIG[key] : v[key];
  const classify = pick("classify"), extract = pick("extract");
  const escalate = v.escalate === undefined ? DEFAULT_MODEL_CONFIG.escalate : v.escalate;
  for (const id of [classify, extract]) if (!selectable(id)) return { ok: false, reason: "a role names a model that is not in the catalog" };
  if (escalate !== null) {
    if (!selectable(escalate)) return { ok: false, reason: "escalate names a model that is not in the catalog" };
    if (MODEL_CATALOG[escalate as string].rank <= MODEL_CATALOG[extract as string].rank) return { ok: false, reason: "escalate must be stronger than extract" };
  }
  return { ok: true, value: { classify: classify as string, extract: extract as string, escalate: escalate as string | null } };
}

const selectable = (id: unknown): id is string => typeof id === "string" && Object.hasOwn(MODEL_CATALOG, id) && MODEL_CATALOG[id].selectable;

// ---------------------------------------------------------------- ceilings

/** PLAN §2 seeds: 2.5p per task at standard rates for Free and Pro; the overnight lane, all batched, allows half. */
export const DEFAULT_TASK_CEILING_PENCE = 2.5;
export type CostPolicy = { taskCeilingPence: number; usdPerGbp: number };

/** The lane's ceiling in micro-USD, or null when the policy is not usable (the caller then makes no call). */
export function laneCeilingMicroUsd(policy: CostPolicy, lane: Lane): number | null {
  const { taskCeilingPence: p, usdPerGbp: r } = policy ?? {} as CostPolicy;
  if (typeof p !== "number" || !Number.isFinite(p) || p <= 0 || p > 100) return null;
  if (typeof r !== "number" || !Number.isFinite(r) || r < 0.5 || r > 3) return null;
  // pence → pounds (÷100) → dollars (×r) → micro-dollars (×10⁶).
  const instant = Math.floor(p * r * 10_000);
  return lane === "instant" ? instant : Math.floor(instant / 2);
}

// ---------------------------------------------------------------- prices

function rates(entry: ModelEntry, mode: CallMode, inputTokens: number): Rates {
  const long = entry.longContext && inputTokens > entry.longContext.above ? entry.longContext : null;
  return long ? long[mode] : entry[mode];
}

const tokens = (n: unknown) => typeof n === "number" && Number.isSafeInteger(n) && n >= 0 ? n : 0;

export type Usage = { inputTokens: number; outputTokens: number; cacheReadTokens?: number; cacheWriteTokens?: number };

/** What a finished call cost, in micro-USD (rounded up), or null for a model the catalog doesn't price. Cache reads
 *  bill 0.1× input and 5-minute cache writes 1.25× (PLAN §5); the inbox sets no cache breakpoint today. */
export function callCostMicroUsd(model: string, mode: CallMode, usage: Usage): number | null {
  if (!Object.hasOwn(MODEL_CATALOG, model)) return null;
  const read = tokens(usage.cacheReadTokens), write = tokens(usage.cacheWriteTokens), input = tokens(usage.inputTokens);
  const r = rates(MODEL_CATALOG[model], mode, input + read + write);
  const nano = input * r.input + tokens(usage.outputTokens) * r.output + Math.ceil(read * r.input / 10) + Math.ceil(write * r.input * 5 / 4);
  return Math.ceil(nano / 1000);
}

export type CallShape = { model: string; mode: CallMode; inputTokens: number; maxTokens: number; fallback: boolean };

/** The most a call can cost: every input token plus `max_tokens` of output (thinking is billed as output and counts
 *  toward `max_tokens`). With a server-side fallback, a refusal can bill a second full attempt on the fallback model. */
export function worstCaseMicroUsd(call: CallShape): number | null {
  const entry = Object.hasOwn(MODEL_CATALOG, call.model) ? MODEL_CATALOG[call.model] : null;
  if (!entry || !(call.inputTokens >= 0) || !(call.maxTokens > 0)) return null;
  const attempt = (e: ModelEntry) => { const r = rates(e, call.mode, call.inputTokens); return call.inputTokens * r.input + call.maxTokens * r.output; };
  let nano = attempt(entry);
  if (call.fallback) {
    if (!entry.serverFallback || !Object.hasOwn(MODEL_CATALOG, entry.serverFallback)) return null;
    nano += attempt(MODEL_CATALOG[entry.serverFallback]);
  }
  return Math.ceil(nano / 1000);
}

export type GuardResult =
  | { ok: true; worstCaseMicroUsd: number; remainingMicroUsd: number }
  | { ok: false; reason: "over_ceiling" | "unknown_model" | "invalid_policy" };

/** Whether one more call fits under the lane's ceiling, given what this task has already spent (its earlier calls,
 *  retries and escalations, summed). Called before every call, never after. */
export function guardCall(policy: CostPolicy, lane: Lane, spentMicroUsd: number, call: CallShape): GuardResult {
  const ceiling = laneCeilingMicroUsd(policy, lane);
  if (ceiling === null) return { ok: false, reason: "invalid_policy" };
  const worst = worstCaseMicroUsd(call);
  if (worst === null) return { ok: false, reason: "unknown_model" };
  const spent = Math.max(0, Math.ceil(Number.isFinite(spentMicroUsd) ? spentMicroUsd : Infinity));
  if (!Number.isFinite(spent) || spent + worst > ceiling) return { ok: false, reason: "over_ceiling" };
  return { ok: true, worstCaseMicroUsd: worst, remainingMicroUsd: ceiling - spent - worst };
}

/** The most output (in tokens) a call without a fallback can ask for and still fit, or 0 when nothing fits. */
export function maxOutputTokens(policy: CostPolicy, lane: Lane, spentMicroUsd: number, call: Omit<CallShape, "maxTokens" | "fallback">): number {
  const one = guardCall(policy, lane, spentMicroUsd, { ...call, maxTokens: 1, fallback: false });
  if (!one.ok) return 0;
  return 1 + Math.floor(one.remainingMicroUsd * 1000 / rates(MODEL_CATALOG[call.model], call.mode, call.inputTokens).output);
}

/** The largest input (in tokens) a call can send and still fit, or 0 when nothing fits. */
export function maxInputTokens(policy: CostPolicy, lane: Lane, spentMicroUsd: number, call: Omit<CallShape, "inputTokens">): number {
  let lo = 0, hi = 2_000_000;
  if (!guardCall(policy, lane, spentMicroUsd, { ...call, inputTokens: 0 }).ok) return 0;
  while (lo < hi) {
    const mid = Math.ceil((lo + hi) / 2);
    if (guardCall(policy, lane, spentMicroUsd, { ...call, inputTokens: mid }).ok) lo = mid; else hi = mid - 1;
  }
  return lo;
}

// ---------------------------------------------------------------- token estimates

/** Local token estimates, used only where no count is available: the lower bound refuses an oversize task before any
 *  call (even the free count); the typical figure stands in for `count_tokens` in recorded and simulated modes; the
 *  upper bound replaces a live count that failed. They are estimates, not prices; S2-15 measures the real figures.
 *  An image's dimensions aren't known here, so every image is priced at the high-resolution cap (about 4,784 tokens
 *  at 2576 px on the long edge, per the claude-api skill's vision notes). */
export const TOKEN_ESTIMATE = {
  /** Text: at most one token per 2 UTF-8 bytes (CJK runs about 1.5 tokens a character), about one per 4 bytes of
   *  English, at least one per 8 characters. */
  bytesPerToken: { typical: 4, upper: 2 },
  charsPerTokenLower: 8,
  image: { lower: 0, typical: 5_000, upper: 5_000 },
  pdfPage: { lower: 500, typical: 3_000, upper: 5_000 },
  /** Per request: the message framing. */
  overhead: { lower: 10, typical: 50, upper: 100 },
} as const;
export type EstimateBound = "lower" | "typical" | "upper";

export type EstimateHint = { pdfPages?: number | null };

/** A bound on a Messages body's input tokens, from its system prompt, its content blocks and its output schema. */
export function estimateInputTokens(body: unknown, bound: EstimateBound, hint: EstimateHint = {}): number {
  const b = (body ?? {}) as Record<string, unknown>;
  let bytes = 0, chars = 0, total = TOKEN_ESTIMATE.overhead[bound];
  const text = (s: unknown) => { if (typeof s === "string") { bytes += new TextEncoder().encode(s).length; for (const _ of s) chars++; } };
  text(b.system);
  const format = (b.output_config as Record<string, unknown> | undefined)?.format;
  if (format) text(JSON.stringify(format));
  for (const m of Array.isArray(b.messages) ? b.messages : []) {
    const content = (m as Record<string, unknown>)?.content;
    for (const block of typeof content === "string" ? [{ type: "text", text: content }] : Array.isArray(content) ? content : []) {
      const blk = block as Record<string, unknown>;
      const source = blk.source as Record<string, unknown> | undefined;
      if (blk.type === "text") text(blk.text);
      else if (blk.type === "image") total += TOKEN_ESTIMATE.image[bound];
      else if (blk.type === "document" && source?.type === "text") { text(source.data); text(blk.title); text(blk.context); }
      else if (blk.type === "document") {
        const pages = typeof hint.pdfPages === "number" && hint.pdfPages > 0 ? Math.min(hint.pdfPages, 10_000) : bound === "lower" ? 1 : 100;
        total += pages * TOKEN_ESTIMATE.pdfPage[bound];
        text(blk.title); text(blk.context);
      }
    }
  }
  return total + (bound === "lower" ? Math.floor(chars / TOKEN_ESTIMATE.charsPerTokenLower) : Math.ceil(bytes / TOKEN_ESTIMATE.bytesPerToken[bound]));
}
