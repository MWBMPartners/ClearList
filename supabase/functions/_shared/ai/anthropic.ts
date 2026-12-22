// The Anthropic adapter: the Messages API's wire format, its live transport, and the egress check in front of it
// (docs/clearlist-v2/ARCHITECTURE.md A7; docs/universal-inbox/PLAN.md §0 decision 10, §3, §5). Raw HTTP in parse-receipt's
// shape (SDK-free, so node --test imports it): `fallbacks: "default"` on standard calls when the cost guard can price
// the second attempt, adaptive thinking at `effort: "low"`, a json_schema output format, and never tools, tool_choice,
// thinking or sampling fields. Standard calls go to /v1/messages; the overnight lane uses Message Batches (results keyed
// by custom_id, never by position; `fallbacks` is not sent there). count_tokens is the pre-check. Nothing here logs,
// retries or decides. Model ids and prices come from inbox/cost.ts, never from here.
//
// `guarded` is the one way out: every request it passes on, a retry and each request of a batch included, is decoded from
// the body about to be sent and checked against its purpose (egress.ts). Nothing outside this folder builds a client
// without it (supabase/tests/ai-egress.test.mjs).

import { ANTHROPIC_URL, COUNT_TOKENS_URL, FALLBACK_BETA, readReply } from "../../parse-receipt/anthropic.ts";
import { type CallMode, estimateInputTokens, type EstimateHint, MODEL_CATALOG, type Usage } from "../inbox/cost.ts";
import { isObject } from "../json.ts";
import { checkEgress, type EgressReason, type Outgoing, type OutgoingPart } from "./egress.ts";
import { fail, type ModelCall, type ModelFailure, type ModelResult, type ProviderAdapter } from "./provider.ts";
import { CONTENT, type Purpose } from "./purposes.ts";

export const BATCHES_URL = "https://api.anthropic.com/v1/messages/batches";
export const ANTHROPIC_VERSION = "2023-06-01";
/** PLAN §3: the model call's timeout inside the worker's 110 s claim window. */
export const MODEL_TIMEOUT_MS = 60_000;
const COUNT_TIMEOUT_MS = 5_000;
const BATCH_TIMEOUT_MS = 30_000;
const MAX_ENVELOPE_CHARS = 1_000_000;
const MAX_BATCH_RESULTS_CHARS = 64_000_000;
export const CUSTOM_ID = /^[a-zA-Z0-9_-]{1,64}$/;

export type ModelMode = "simulated" | "recorded" | "live";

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

/** What an error reply says of itself: the provider's own `error.type`, and whether its sentence is about the account's
 *  money. Only these two leave the body, which can echo the request and is never logged or kept. */
export type ProviderError = { type: string | null; billing: boolean };

export function readProviderError(text: string): ProviderError {
  let body: unknown = null;
  try { body = JSON.parse(text); } catch { /* not JSON: nothing to go on */ }
  const error = isObject(body) && isObject(body.error) ? body.error : null;
  const type = error && typeof error.type === "string" && /^[a-z_]{1,60}$/.test(error.type) ? error.type : null;
  const message = error && typeof error.message === "string" ? error.message.slice(0, 500) : "";
  return { type, billing: /\b(credit|billing|balance|payment|quota)\b/i.test(message) };
}

/** The failure a refused request is. The account's own faults are told from a bad request by the status and the provider's
 *  error type first (401, 402, 403; authentication, permission, billing). An exhausted balance arrives as a plain 400
 *  `invalid_request_error`, the same as a malformed request, so there, and only there, the sentence decides. */
export function failureForStatus(status: number, retryAfter: string | null, error: ProviderError | null = null): ModelFailure {
  const after = retryAfter && /^\d{1,5}$/.test(retryAfter) ? Number(retryAfter) : null;
  const type = error?.type ?? null;
  if (status === 429) return fail("rate_limited", true, after);
  if (status === 408) return fail("timeout", true, after);
  if (status === 401 || status === 403) return fail("unauthorized", false);
  if (type === "authentication_error" || type === "permission_error") return fail("unauthorized", false);
  if (status === 402 || type === "billing_error") return fail("account", false);
  if (status >= 500) return fail("unavailable", true, after);
  if (status === 400 && (type === null || type === "invalid_request_error") && error?.billing === true) return fail("account", false);
  return fail("bad_request", false);
}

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
  send(body: MessagesBody, timeoutMs?: number): Promise<ModelResult>;
  submitBatch(requests: { customId: string; body: MessagesBody }[]): Promise<{ ok: true; batchId: string } | ModelFailure>;
  pollBatch(batchId: string): Promise<BatchPoll>;
}

// ---------------------------------------------------------------- the egress check on a wire body

const only = (v: Record<string, unknown>, keys: readonly string[]) => Object.keys(v).every((k) => keys.includes(k));

function decodePart(block: unknown): OutgoingPart | null {
  if (!isObject(block) || !isObject(block.source) || !only(block.source, ["type", "media_type", "data"])) return null;
  const { type, media_type: media, data } = block.source;
  if (typeof media !== "string" || typeof data !== "string") return null;
  if (block.type === "image") return only(block, ["type", "source"]) && type === "base64" ? { kind: "image", media, data, title: null, context: null } : null;
  if (block.type !== "document" || !only(block, ["type", "source", "title", "context"]) || typeof block.title !== "string" || typeof block.context !== "string") return null;
  const kind = type === "text" ? "text" : type === "base64" ? "file" : null;
  return kind && { kind, media, data, title: block.title, context: block.context };
}

/** A Messages body as the egress check reads it, or null when it holds anything this adapter doesn't write (a tool, a URL
 *  source, a second turn, any other field). */
export function decodeBody(body: unknown): Outgoing | null {
  if (!isObject(body) || !only(body, ["model", "max_tokens", "fallbacks", "output_config", "system", "messages"])) return null;
  const { output_config: config, messages } = body;
  if (!isObject(config) || !only(config, ["effort", "format"]) || !isObject(config.format) || !only(config.format, ["type", "schema"]) || config.format.type !== "json_schema") return null;
  if (!Array.isArray(messages) || messages.length !== 1 || !isObject(messages[0]) || !only(messages[0], ["role", "content"]) || messages[0].role !== "user") return null;
  const content = messages[0].content;
  if (!Array.isArray(content) || content.length === 0) return null;
  const last = content[content.length - 1];
  if (!isObject(last) || !only(last, ["type", "text"]) || last.type !== "text" || typeof last.text !== "string") return null;
  const parts = content.slice(0, -1).map(decodePart);
  if (parts.some((p) => p === null) || typeof body.model !== "string" || typeof body.system !== "string") return null;
  if (body.fallbacks !== undefined && body.fallbacks !== "default") return null;
  return {
    model: body.model, effort: config.effort, maxTokens: body.max_tokens, fallback: body.fallbacks !== undefined,
    system: body.system, schema: config.format.schema, parts: parts as OutgoingPart[], instruction: last.text,
  };
}

/** Why `body` may not be sent for `purpose`, or null when it may. */
export const refusal = (purpose: unknown, body: unknown): EgressReason | null => checkEgress(purpose, decodeBody(body));

/** `inner`, sending only what passes the check for the purpose `purposeOf` names. A refused count sends nothing and
 *  answers with the local upper estimate; a refused call or batch sends nothing and isn't retried. */
export function guarded(inner: ModelClient, purposeOf: (body: MessagesBody) => unknown): ModelClient {
  const refused = (body: MessagesBody): ModelFailure | null => {
    const detail = refusal(purposeOf(body), body);
    return detail && { ...fail("egress_refused", false), detail };
  };
  return {
    mode: inner.mode,
    countTokens: (body, hint) => refused(body) ? Promise.resolve(estimateInputTokens(body, "upper", hint)) : inner.countTokens(body, hint),
    send: (body, timeoutMs) => { const no = refused(body); return no ? Promise.resolve(no) : inner.send(body, timeoutMs); },
    submitBatch(requests) {
      for (const r of requests) { const no = refused(r.body); if (no) return Promise.resolve(no); }
      return inner.submitBatch(requests);
    },
    pollBatch: (batchId) => inner.pollBatch(batchId),
  };
}

// ---------------------------------------------------------------- the live client and the gateway's adapter

export type LiveOptions = { apiKey: string; fetch: typeof fetch };

/** The live client, behind the egress check. */
export const anthropicClient = (options: LiveOptions, purposeOf: (body: MessagesBody) => unknown): ModelClient => guarded(liveClient(options), purposeOf);

/** The Messages body of a gateway call: each part a labelled document, then the fixed instruction. */
export function callBody(call: ModelCall): MessagesBody {
  const documents = call.parts.map((p) => ({
    type: "document", source: { type: "text", media_type: "text/plain", data: p.text }, title: CONTENT[p.class].title, context: CONTENT[p.class].context,
  }));
  return messagesBody({ system: call.system, messages: [{ role: "user", content: [...documents, { type: "text", text: call.instruction }] }] }, call.schema, call.model, call.maxTokens, false);
}

/** The gateway's adapter over a client factory (`anthropicClient`, or mock.ts's stand-in), which puts the check on. */
export function anthropicAdapter(clientFor: (purposeOf: () => Purpose) => ModelClient): ProviderAdapter {
  return {
    name: "anthropic",
    maxInputTokens: (call) => estimateInputTokens(callBody(call), "upper"),
    refusal: (call) => refusal(call.purpose, callBody(call)),
    send: (call, timeoutMs) => clientFor(() => call.purpose).send(callBody(call), timeoutMs),
  };
}

/** The live transport, with no check of its own: only `anthropicClient` below may use it. */
function liveClient(options: LiveOptions): ModelClient {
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
    if (!res.ok) {
      let said: ProviderError | null = null;
      try { const text = await res.text(); said = text.length <= 10_000 ? readProviderError(text) : null; } catch { /* the status alone */ }
      return failureForStatus(res.status, res.headers.get("retry-after"), said);
    }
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
    async send(body, timeoutMs = MODEL_TIMEOUT_MS) {
      const r = await call(ANTHROPIC_URL, { method: "POST", headers: headers(body.fallbacks !== undefined), body: JSON.stringify(body) }, timeoutMs, MAX_ENVELOPE_CHARS);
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

/** The adapter over the live API, behind the egress check. */
export const liveAdapter = (options: LiveOptions): ProviderAdapter => anthropicAdapter((purposeOf) => anthropicClient(options, purposeOf));
