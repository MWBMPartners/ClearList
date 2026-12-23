// The deterministic stand-in for a provider: recorded or simulated replies in the Messages API's own envelope, so a test or
// a local run goes through the same request builder, egress check and reply reader as a live call. Nothing here can reach a
// network. The Smart Inbox's simulated and recorded modes are this client.

import { type CallMode, estimateInputTokens } from "../inbox/cost.ts";
import { isObject } from "../json.ts";
import { batchParams, CUSTOM_ID, failureForStatus, guarded, readProviderError, type MessagesBody, type ModelClient, type ModelMode, readEnvelope } from "./anthropic.ts";
import { fail, type ModelResult } from "./provider.ts";

/** What a recording or a simulator answers: a Messages envelope, an HTTP failure, a timeout, or (batches) an expiry. */
export type Canned = { message: unknown } | { status: number; retryAfterS?: number; error?: { type: string; message?: string } } | { timeout: true } | { expired: true };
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

/** A proposal as the model writes it (proposals.ts), from one object with the action's fields beside it: { action, target, items: […], sources }. */
export const written = ({ action, target = "", sources, ...fields }: Record<string, unknown>): Record<string, unknown> =>
  ({ action, target, values: Object.entries(fields).map(([name, value]) => ({ name, value: Array.isArray(value) ? value : [value] })), sources });

/** The default simulator: every call answers with the schema's empty reply, so every import abstains to review. */
export const abstainingSimulator: Simulator = (body) => cannedMessage(body, emptyReply(body.output_config.format.schema));

export type MockOptions =
  | { mode?: "simulated"; simulator?: Simulator; batchPollsUntilEnded?: number }
  | { mode: "recorded"; recordings: Recordings; batchPollsUntilEnded?: number };

/** The stand-in, behind the same egress check as the live client. */
export const mockClient = (options: MockOptions, purposeOf: (body: MessagesBody) => unknown): ModelClient => guarded(cannedClient(options), purposeOf);

function settle(canned: Canned, body: MessagesBody): ModelResult {
  if ("message" in canned) return readEnvelope(canned.message, body.model);
  if ("timeout" in canned) return fail("timeout", true);
  if ("expired" in canned) return fail("expired", true);
  const said = canned.error ? readProviderError(JSON.stringify({ type: "error", error: canned.error })) : null;
  return failureForStatus(canned.status, canned.retryAfterS === undefined ? null : String(canned.retryAfterS), said);
}

function cannedClient(options: MockOptions): ModelClient {
  const mode: ModelMode = options.mode === "recorded" ? "recorded" : "simulated";
  const answer = async (body: MessagesBody, callMode: CallMode): Promise<ModelResult> => {
    if (mode === "recorded") {
      const canned = (options.mode === "recorded" ? options.recordings : null)?.get(await requestKey(body));
      return canned ? settle(canned, body) : fail("no_recording", false);
    }
    return settle(await ((options.mode === "recorded" ? null : options.simulator) ?? abstainingSimulator)(body, callMode), body);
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
