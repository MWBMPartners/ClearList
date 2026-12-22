/** ai-test-relay's handler: forwards one Smart Inbox reading to Anthropic's Messages API with the project's key, for the test
 *  bench only (supabase/eval/live). It is temporary and is never deployed with the other functions; README.md says how it is
 *  deployed, checked and deleted, and what a leaked token could do.
 *
 *  Before anything is read: the token, compared in constant time. Then, in order, and any "no" is the same empty 404: the
 *  date, the size, a body in the inbox's exact shape, the one model, a system prompt and schema whose hashes were on the list
 *  when it was built, the output limit, the inbox's own egress check, a photo or text within the limits, and room in the
 *  counter for the most the call could cost. The counter is one locked row in a schema of its own (counter.sql), so many
 *  requests at once can't pass it. With no answer from the counter nothing is sent.
 *
 *  It logs nothing at all, reads no table and holds no service key. */

import { ANTHROPIC_VERSION, decodeBody, type MessagesBody, readEnvelope, refusal } from "../_shared/ai/anthropic.ts";
import type { OutgoingPart } from "../_shared/ai/egress.ts";
import { callCostMicroUsd, estimateInputTokens, SMALL_MODEL, worstCaseMicroUsd } from "../_shared/inbox/cost.ts";
import { inboxPurpose } from "../_shared/inbox/model.ts";
import { ANTHROPIC_URL } from "../parse-receipt/anthropic.ts";
import type { Allowed } from "./allowed.ts";

export const LIMITS = {
  /** 5 MB of picture in base64, and the prompt and schema around it. No prompt may answer in more than outputTokens, whatever
   *  the list says; the list holds each prompt's own, smaller limit. */
  bodyBytes: 7_200_000, imageChars: 7_000_000, textBytes: 60_000, replyChars: 200_000, outputTokens: 4_000, timeoutMs: 70_000, tokenChars: 43,
} as const;
const IMAGES: readonly string[] = ["image/jpeg", "image/png"];

export interface RelayDeps {
  /** AI_TEST_RELAY_TOKEN. Missing or short: the relay is off. */
  token: string;
  /** ANTHROPIC_API_KEY. */
  key: string;
  allowed: Allowed;
  /** Holds the most a call could cost; the hold's id, or null when there is no room. */
  take: (microUsd: number) => Promise<string | null>;
  settle: (hold: string, microUsd: number) => Promise<void>;
  fetch: typeof fetch;
  now: () => number;
}

const answer = (status: number, body: string, headers: Record<string, string> = {}) =>
  new Response(body, { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers } });
const no = () => answer(404, '{"error":"not_found"}');

const sha256 = async (s: string) => new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
export const hexHash = async (s: string): Promise<string> => Array.from(await sha256(s), (b) => b.toString(16).padStart(2, "0")).join("");

async function sameToken(a: string, b: string): Promise<boolean> {
  const [x, y] = await Promise.all([sha256(a), sha256(b)]);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

/** The body as text, or null once it is over the limit: nothing larger is ever held. */
async function read(req: Request): Promise<string | null> {
  if (!req.body || Number(req.headers.get("Content-Length") ?? 0) > LIMITS.bodyBytes) return null;
  const chunks: Uint8Array[] = [];
  let size = 0;
  for await (const chunk of req.body) {
    size += chunk.byteLength;
    if (size > LIMITS.bodyBytes) return null;
    chunks.push(chunk);
  }
  return await new Blob(chunks as BlobPart[]).text();
}

/** One picture or one text, within the limits. */
export const fits = (parts: readonly OutgoingPart[]): boolean => parts.length === 1 && parts.every((p) =>
  p.kind === "text" ? new TextEncoder().encode(p.data).length <= LIMITS.textBytes : p.kind === "image" && IMAGES.includes(p.media) && p.data.length <= LIMITS.imageChars);

/** The request as it will be sent, or null when any part of it isn't allowed. */
export async function permitted(text: string, allowed: Allowed): Promise<MessagesBody | null> {
  let body: MessagesBody;
  try { body = JSON.parse(text); } catch { return null; }
  const out = decodeBody(body);
  if (!out || out.model !== SMALL_MODEL || out.fallback) return null;
  const [system, schema] = await Promise.all([hexHash(out.system), hexHash(JSON.stringify(out.schema))]);
  const prompt = allowed.prompts.find((p) => p.system === system && p.schema === schema);
  if (!prompt || typeof out.maxTokens !== "number" || out.maxTokens > Math.min(prompt.maxTokens, LIMITS.outputTokens) || refusal(inboxPurpose(body), body) !== null) return null;
  return fits(out.parts) ? body : null;
}

export function createRelay(deps: RelayDeps): (req: Request) => Promise<Response> {
  return async (req) => {
    try {
      const on = deps.token.length >= LIMITS.tokenChars && deps.key.length > 0;
      const same = await sameToken(req.headers.get("x-relay-token") ?? "", deps.token);
      if (!on || !same || req.method !== "POST" || !(deps.now() < Date.parse(deps.allowed.until))) return no();
      const text = await read(req);
      const body = text === null ? null : await permitted(text, deps.allowed);
      if (!body) return no();
      // Twice the upper estimate is a token for every byte of text and 10,000 for a picture: more than either can be.
      const worst = worstCaseMicroUsd({ model: body.model, mode: "standard", inputTokens: 2 * estimateInputTokens(body, "upper"), maxTokens: body.max_tokens, fallback: false });
      const hold = worst === null ? null : await deps.take(worst);
      if (!hold) return no();
      const res = await deps.fetch(ANTHROPIC_URL, {
        method: "POST", redirect: "error", signal: AbortSignal.timeout(LIMITS.timeoutMs), body: JSON.stringify(body),
        headers: { "x-api-key": deps.key, "anthropic-version": ANTHROPIC_VERSION, "content-type": "application/json" },
      });
      if (!res.ok) {
        await res.body?.cancel();
        // Turned away unread: it cost nothing. After a server error the hold stays.
        if (res.status < 500 && res.status !== 408) await deps.settle(hold, 0);
        const after = res.headers.get("retry-after");
        return res.status === 429 ? answer(429, '{"error":"busy"}', after && /^\d{1,5}$/.test(after) ? { "Retry-After": after } : {}) : answer(res.status < 500 ? 400 : 502, '{"error":"unavailable"}');
      }
      const reply = await res.text(), envelope = readEnvelope(JSON.parse(reply), body.model);
      const cost = envelope.ok ? callCostMicroUsd(body.model, "standard", envelope.reply.usage) : null;
      if (cost) await deps.settle(hold, cost).catch(() => {});
      return cost && reply.length <= LIMITS.replyChars ? answer(200, reply) : answer(502, '{"error":"unavailable"}');
    } catch { return answer(502, '{"error":"unavailable"}'); }
  };
}

/** The counter's two functions, called with the public key and a secret only this function has (counter.sql). */
export function counter(config: { url: string; anonKey: string; secret: string; fetch: typeof fetch }): Pick<RelayDeps, "take" | "settle"> {
  const call = async (fn: "take" | "settle", args: Record<string, unknown>): Promise<unknown> => {
    const res = await config.fetch(`${config.url}/rest/v1/rpc/ai_test_relay_${fn}`, {
      method: "POST", redirect: "error", signal: AbortSignal.timeout(5_000), body: JSON.stringify({ p_secret: config.secret, ...args }),
      headers: { apikey: config.anonKey, Authorization: `Bearer ${config.anonKey}`, "content-type": "application/json" },
    });
    if (!res.ok) { await res.body?.cancel(); throw new Error("no counter"); }
    return fn === "take" ? await res.json() : void await res.body?.cancel();
  };
  return {
    take: async (microUsd) => { const id = await call("take", { p_micro_usd: microUsd }); return typeof id === "string" ? id : null; },
    settle: async (hold, microUsd) => { await call("settle", { p_hold: hold, p_micro_usd: microUsd }); },
  };
}
