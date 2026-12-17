// The Smart Inbox model client (docs/universal-inbox/PLAN.md §0 decision 10, §3, §5). Raw HTTP in parse-receipt's
// shape (SDK-free, so node --test imports it): `fallbacks: "default"` on standard calls when the cost guard can price
// the second attempt, adaptive thinking at `effort: "low"`, a json_schema output format, and never tools, tool_choice,
// thinking or sampling fields. Three modes share one request builder and one reply reader:
//   - simulated (the default): a stand-in answers every call; by default with an empty, abstaining reply;
//   - recorded: replies captured earlier, keyed by the request's hash; a request with no recording fails;
//   - live: the Anthropic API through an injected fetch, only when the caller asks for it with a key (B4).
// Standard calls go to /v1/messages; the overnight lane uses Message Batches (results keyed by custom_id, never by
// position; `fallbacks` is not sent there). count_tokens is the pre-check. Nothing here logs, retries or decides:
// the router and the worker do. Model ids and prices come from cost.ts, never from here.

import { ANTHROPIC_URL, COUNT_TOKENS_URL, FALLBACK_BETA, readReply } from "../../parse-receipt/anthropic.ts";
import { isObject } from "../json.ts";
import { SLICE_DOMAINS } from "./adapter.ts";
import { type CallMode, estimateInputTokens, type EstimateHint, MODEL_CATALOG, type Usage } from "./cost.ts";

export const BATCHES_URL = "https://api.anthropic.com/v1/messages/batches";
export const ANTHROPIC_VERSION = "2023-06-01";
/** PLAN §3: the model call's timeout inside the worker's 110 s claim window. */
export const MODEL_TIMEOUT_MS = 60_000;
const COUNT_TIMEOUT_MS = 5_000;
const BATCH_TIMEOUT_MS = 30_000;
const MAX_ENVELOPE_CHARS = 1_000_000;
const MAX_BATCH_RESULTS_CHARS = 64_000_000;
const CUSTOM_ID = /^[a-zA-Z0-9_-]{1,64}$/;

export type ModelMode = "simulated" | "recorded" | "live";
/** The mode named by config; anything but an exact "live" or "recorded" is simulated. */
export const modelModeFrom = (value: unknown): ModelMode => value === "live" || value === "recorded" ? value : "simulated";

export type MessagesBody = {
  model: string;
  max_tokens: number;
  output_config: { effort: "low"; format: { type: "json_schema"; schema: unknown } };
  system: string;
  messages: { role: "user"; content: unknown[] }[];
  fallbacks?: "default";
};

/** The Messages body: the fixed system prompt, the one user turn, the schema. `fallback` adds the server-side
 *  refusal fallback, which only models with one accept (cost.ts `serverFallback`). */
export function messagesBody(prompt: { system: string; messages: { role: "user"; content: unknown[] }[] }, schema: unknown, model: string, maxTokens: number, fallback: boolean): MessagesBody {
  const withFallback = fallback && Object.hasOwn(MODEL_CATALOG, model) && MODEL_CATALOG[model].serverFallback !== null;
  return {
    model, max_tokens: maxTokens,
    ...(withFallback ? { fallbacks: "default" as const } : {}),
    output_config: { effort: "low", format: { type: "json_schema", schema } },
    system: prompt.system, messages: prompt.messages,
  };
}

/** A batch request's params: the same body without `fallbacks`, which Message Batches refuse. */
export function batchParams(body: MessagesBody): Omit<MessagesBody, "fallbacks"> {
  const { fallbacks: _, ...params } = body;
  return params;
}

// ---------------------------------------------------------------- replies and failures

export type ModelReply = {
  text: string | null;
  stopReason: string | null;
  model: string;
  /** The usage of the attempt that answered. */
  usage: Usage;
  /** Every billed attempt (a server-side fallback can add one), for the spend ledger. */
  attempts: { model: string; usage: Usage }[];
  /** The reply tried a tool call. No tools are offered, so the router refuses such a reply. */
  toolUse: boolean;
};
export type ModelErrorCode = "rate_limited" | "unavailable" | "timeout" | "bad_request" | "unauthorized" | "no_recording" | "invalid_reply" | "expired" | "canceled";
export type ModelFailure = { ok: false; error: ModelErrorCode; retryable: boolean; retryAfterS: number | null };
export type ModelResult = { ok: true; reply: ModelReply } | ModelFailure;

const fail = (error: ModelErrorCode, retryable: boolean, retryAfterS: number | null = null): ModelFailure => ({ ok: false, error, retryable, retryAfterS });
const n = (v: unknown) => typeof v === "number" && Number.isSafeInteger(v) && v >= 0 && v <= 2_147_483_647 ? v : 0;
const usageOf = (u: Record<string, unknown>): Usage => ({
  inputTokens: n(u.input_tokens), outputTokens: n(u.output_tokens), cacheReadTokens: n(u.cache_read_input_tokens), cacheWriteTokens: n(u.cache_creation_input_tokens),
});
const modelId = (v: unknown, fallback: string) => typeof v === "string" && /^[\w.:@-]{1,100}$/.test(v) ? v : fallback;

/** Reads a Messages API envelope by block type (parse-receipt's `readReply` for the text and the stop reason). */
export function readEnvelope(message: unknown, requested: string): ModelResult {
  if (!isObject(message) || message.type !== "message") return fail("invalid_reply", false);
  const base = readReply(message);
  const model = modelId(message.model, requested);
  const usage = usageOf(isObject(message.usage) ? message.usage : {});
  const iterations = isObject(message.usage) && Array.isArray(message.usage.iterations) ? message.usage.iterations.filter(isObject) : [];
  const attempts = iterations.length
    ? iterations.map((it) => ({ model: modelId(it.model, model), usage: usageOf(it) }))
    : [{ model, usage }];
  const blocks = Array.isArray(message.content) ? message.content : [];
  const toolUse = base.stopReason === "tool_use" || blocks.some((b) => isObject(b) && typeof b.type === "string" && /tool_use|tool_result/.test(b.type));
  return { ok: true, reply: { text: base.text, stopReason: base.stopReason, model, usage, attempts, toolUse } };
}

/** A batch result's error names a bad request: `{type: "invalid_request"}` or the wrapped `{error: {type: "invalid_request_error"}}`. */
const invalidRequest = (e: unknown): boolean =>
  isObject(e) && ((typeof e.type === "string" && e.type.startsWith("invalid_request")) || (isObject(e.error) && typeof e.error.type === "string" && e.error.type.startsWith("invalid_request")));

function failureForStatus(status: number, retryAfter: string | null): ModelFailure {
  const after = retryAfter && /^\d{1,5}$/.test(retryAfter) ? Number(retryAfter) : null;
  if (status === 429) return fail("rate_limited", true, after);
  if (status === 408) return fail("timeout", true, after);
  if (status === 401 || status === 403) return fail("unauthorized", false);
  if (status >= 500) return fail("unavailable", true, after);
  return fail("bad_request", false);
}

// ---------------------------------------------------------------- recorded and simulated transports

/** What a recording or a simulator answers: a Messages envelope, an HTTP failure, a timeout, or (batches) an expiry. */
export type Canned = { message: unknown } | { status: number; retryAfterS?: number } | { timeout: true } | { expired: true };
export type Recordings = ReadonlyMap<string, Canned>;
export type Simulator = (body: MessagesBody, mode: CallMode) => Canned | Promise<Canned>;

function stable(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(stable).join(",")}]`;
  if (isObject(v)) return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${stable(v[k])}`).join(",")}}`;
  return JSON.stringify(v) ?? "null";
}

/** A recording's key: the SHA-256 of the request, less `fallbacks` (a budget choice, not part of the question). */
export async function requestKey(body: MessagesBody): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(stable(batchParams(body))));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

/** The emptiest reply a schema allows: "" for text, null where null is allowed, [] for lists, "unknown"/"none" for
 *  an enum that has it. Every validator reads it as "nothing printed", so it always abstains. */
export function emptyReply(schema: unknown): unknown {
  if (!isObject(schema)) return null;
  if (Array.isArray(schema.anyOf)) return schema.anyOf.some((s) => isObject(s) && s.type === "null") ? null : emptyReply(schema.anyOf[0]);
  if (schema.type === "object" && isObject(schema.properties)) return Object.fromEntries(Object.entries(schema.properties).map(([k, s]) => [k, emptyReply(s)]));
  if (schema.type === "array") return [];
  if (schema.type === "string") return Array.isArray(schema.enum) ? (["unknown", "none"].find((v) => (schema.enum as unknown[]).includes(v)) ?? schema.enum[0]) : "";
  return null;
}

/** The one-pass reply a model gives for what a classification reply and an extraction reply say separately (S2-09):
 *  simulated and recorded modes answer a one-pass read from the same hand-written replies. `task` is `combined` (a
 *  file's one pass: the four slice domains' objects) or `combined_<domain>` (a guided pass: that domain's object). The
 *  draft travels only in the object the classification names; any other domain is read by a second call. */
export function combinedReply(classification: unknown, draft: unknown, task = "combined"): Record<string, unknown> {
  const c = isObject(classification) ? classification : {};
  const domain = typeof c.domain === "string" ? c.domain : "unknown";
  const out: Record<string, unknown> = {
    domain, booking_kind: typeof c.booking_kind === "string" ? c.booking_kind : "none", sensitive: typeof c.sensitive === "string" ? c.sensitive : "none",
  };
  const objects = task.startsWith("combined_") ? [task.slice("combined_".length)] : [...SLICE_DOMAINS];
  for (const d of objects) out[d] = d === domain && isObject(draft) ? draft : null;
  return out;
}

/** A Messages envelope answering `body` with `payload` (JSON), as a simulator or a recording would. */
export function cannedMessage(body: MessagesBody, payload: unknown, overrides: Record<string, unknown> = {}): { message: unknown } {
  const text = typeof payload === "string" ? payload : JSON.stringify(payload);
  return {
    message: {
      id: "msg_simulated", type: "message", role: "assistant", model: body.model, stop_reason: "end_turn", stop_sequence: null,
      content: [{ type: "thinking", thinking: "", signature: "simulated" }, { type: "text", text }],
      usage: { input_tokens: estimateInputTokens(body, "typical"), output_tokens: Math.min(body.max_tokens, Math.ceil(text.length / 3) + 20) },
      ...overrides,
    },
  };
}

/** The default simulator: every call answers with the schema's empty reply, so every import abstains to review. */
export const abstainingSimulator: Simulator = (body) => cannedMessage(body, emptyReply(body.output_config.format.schema));

// ---------------------------------------------------------------- the client

export type BatchPoll =
  | { ok: true; status: "in_progress" }
  | { ok: true; status: "ended"; results: Map<string, ModelResult> }
  | ModelFailure;

export interface ModelClient {
  readonly mode: ModelMode;
  /** Input tokens for `body`: count_tokens in live mode (plus the schema's upper estimate), or the local upper
   *  estimate when that count fails; the local typical estimate in recorded and simulated modes. */
  countTokens(body: MessagesBody, hint?: EstimateHint): Promise<number>;
  send(body: MessagesBody): Promise<ModelResult>;
  submitBatch(requests: { customId: string; body: MessagesBody }[]): Promise<{ ok: true; batchId: string } | ModelFailure>;
  pollBatch(batchId: string): Promise<BatchPoll>;
}

export type ModelClientOptions =
  | { mode?: "simulated"; simulator?: Simulator; batchPollsUntilEnded?: number }
  | { mode: "recorded"; recordings: Recordings; batchPollsUntilEnded?: number }
  | { mode: "live"; apiKey: string; fetch: typeof fetch };

export function createModelClient(options: ModelClientOptions = {}): ModelClient {
  return options.mode === "live" ? liveClient(options) : cannedClient(options);
}

function settle(canned: Canned, body: MessagesBody): ModelResult {
  if ("message" in canned) return readEnvelope(canned.message, body.model);
  if ("timeout" in canned) return fail("timeout", true);
  if ("expired" in canned) return fail("expired", true);
  return failureForStatus(canned.status, canned.retryAfterS === undefined ? null : String(canned.retryAfterS));
}

function cannedClient(options: { mode?: "simulated" | "recorded"; simulator?: Simulator; recordings?: Recordings; batchPollsUntilEnded?: number }): ModelClient {
  const mode: ModelMode = options.mode === "recorded" ? "recorded" : "simulated";
  const answer = async (body: MessagesBody, callMode: CallMode): Promise<ModelResult> => {
    if (mode === "recorded") {
      const canned = options.recordings?.get(await requestKey(body));
      return canned ? settle(canned, body) : fail("no_recording", false);
    }
    return settle(await (options.simulator ?? abstainingSimulator)(body, callMode), body);
  };
  const batches = new Map<string, { polls: number; requests: { customId: string; body: MessagesBody }[] }>();
  const pollsUntilEnded = Math.max(0, options.batchPollsUntilEnded ?? 1);
  return {
    mode,
    countTokens: (body, hint) => Promise.resolve(estimateInputTokens(body, "typical", hint)),
    send: (body) => answer(body, "standard"),
    submitBatch(requests) {
      if (requests.length === 0 || requests.some((r) => !CUSTOM_ID.test(r.customId)) || new Set(requests.map((r) => r.customId)).size !== requests.length) {
        return Promise.resolve(fail("bad_request", false));
      }
      const batchId = `msgbatch_${mode}_${batches.size + 1}`;
      batches.set(batchId, { polls: 0, requests: requests.map((r) => ({ customId: r.customId, body: { ...batchParams(r.body) } })) });
      return Promise.resolve({ ok: true, batchId });
    },
    async pollBatch(batchId) {
      const batch = batches.get(batchId);
      if (!batch) return fail("expired", true);
      if (batch.polls++ < pollsUntilEnded) return { ok: true, status: "in_progress" };
      // Answered in reverse order, as a real batch may: callers must key by custom_id.
      const results = new Map<string, ModelResult>();
      for (const r of [...batch.requests].reverse()) results.set(r.customId, await answer(r.body, "batch"));
      return { ok: true, status: "ended", results };
    },
  };
}

function liveClient(options: { apiKey: string; fetch: typeof fetch }): ModelClient {
  const headers = (beta: boolean): Record<string, string> => ({
    "x-api-key": options.apiKey, "anthropic-version": ANTHROPIC_VERSION, "content-type": "application/json",
    ...(beta ? { "anthropic-beta": FALLBACK_BETA } : {}),
  });
  const keyed = typeof options.apiKey === "string" && options.apiKey.length > 0 && typeof options.fetch === "function";
  async function call(url: string, init: RequestInit, timeoutMs: number, maxChars: number): Promise<{ ok: true; text: string } | ModelFailure> {
    if (!keyed) return fail("unauthorized", false);
    let res: Response;
    try { res = await options.fetch(url, { ...init, signal: AbortSignal.timeout(timeoutMs) }); }
    catch (e) { return (e as Error)?.name === "TimeoutError" ? fail("timeout", true) : fail("unavailable", true); }
    if (!res.ok) { await res.body?.cancel(); return failureForStatus(res.status, res.headers.get("retry-after")); }
    try {
      const text = await res.text();
      return text.length > maxChars ? fail("invalid_reply", false) : { ok: true, text };
    } catch { return fail("unavailable", true); }
  }
  const json = (text: string): unknown => { try { return JSON.parse(text); } catch { return null; } };

  return {
    mode: "live",
    async countTokens(body, hint) {
      const r = await call(COUNT_TOKENS_URL, { method: "POST", headers: headers(false), body: JSON.stringify({ model: body.model, system: body.system, messages: body.messages }) }, COUNT_TIMEOUT_MS, 10_000);
      const counted = r.ok ? (json(r.text) as Record<string, unknown> | null)?.input_tokens : null;
      if (typeof counted !== "number" || !Number.isSafeInteger(counted) || counted < 0) return estimateInputTokens(body, "upper", hint);
      // count_tokens is sent without the output format; its schema is added at the upper estimate.
      return counted + estimateInputTokens({ output_config: body.output_config }, "upper");
    },
    async send(body) {
      const r = await call(ANTHROPIC_URL, { method: "POST", headers: headers(body.fallbacks !== undefined), body: JSON.stringify(body) }, MODEL_TIMEOUT_MS, MAX_ENVELOPE_CHARS);
      return r.ok ? readEnvelope(json(r.text), body.model) : r;
    },
    async submitBatch(requests) {
      if (requests.length === 0 || requests.some((r) => !CUSTOM_ID.test(r.customId)) || new Set(requests.map((r) => r.customId)).size !== requests.length) return fail("bad_request", false);
      const payload = { requests: requests.map((r) => ({ custom_id: r.customId, params: batchParams(r.body) })) };
      const r = await call(BATCHES_URL, { method: "POST", headers: headers(false), body: JSON.stringify(payload) }, BATCH_TIMEOUT_MS, 100_000);
      if (!r.ok) return r;
      const id = (json(r.text) as Record<string, unknown> | null)?.id;
      return typeof id === "string" && /^[\w-]{1,200}$/.test(id) ? { ok: true, batchId: id } : fail("invalid_reply", false);
    },
    async pollBatch(batchId) {
      if (!/^[\w-]{1,200}$/.test(batchId)) return fail("bad_request", false);
      const r = await call(`${BATCHES_URL}/${batchId}`, { method: "GET", headers: headers(false) }, BATCH_TIMEOUT_MS, 100_000);
      if (!r.ok) return r;
      const batch = json(r.text) as Record<string, unknown> | null;
      if (!batch || batch.processing_status !== "ended") return batch && typeof batch.processing_status === "string" ? { ok: true, status: "in_progress" } : fail("invalid_reply", false);
      // The key goes only to Anthropic's own host.
      const url = typeof batch.results_url === "string" ? batch.results_url : "";
      let host = "";
      try { const u = new URL(url); host = u.protocol === "https:" && !u.username && !u.password ? u.host : ""; } catch { /* not a URL */ }
      if (host !== "api.anthropic.com") return fail("invalid_reply", false);
      const lines = await call(url, { method: "GET", headers: headers(false) }, BATCH_TIMEOUT_MS, MAX_BATCH_RESULTS_CHARS);
      if (!lines.ok) return lines;
      const results = new Map<string, ModelResult>();
      for (const line of lines.text.split("\n")) {
        const row = line.trim() ? json(line) : null;
        if (!isObject(row) || typeof row.custom_id !== "string" || !CUSTOM_ID.test(row.custom_id) || !isObject(row.result)) continue;
        const res = row.result;
        const requested = isObject(res.message) && typeof res.message.model === "string" ? res.message.model : "";
        results.set(row.custom_id,
          res.type === "succeeded" ? readEnvelope(res.message, requested)
          : res.type === "expired" ? fail("expired", true)
          : res.type === "canceled" ? fail("canceled", true)
          : invalidRequest(res.error) ? fail("bad_request", false)
          : fail("unavailable", true));
      }
      return { ok: true, status: "ended", results };
    },
  };
}
