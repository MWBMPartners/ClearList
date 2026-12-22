/** The reserved-scan flow shared by the grocery, bill and booking modes (docs/plans/designs/M7-bills.md 3.4, M9b 1.7): the reservation, finish and refund structure, parameterised by the mode's request, parser and messages. */
import type { ReceiptStore, ScanQuota } from "./handler.ts";
import { ANTHROPIC_URL, MODEL, readReply, type ProviderReply } from "./anthropic.ts";
import { error as jsonError, json } from "../_shared/http.ts";
import { accountRefused } from "../_shared/ai/account.ts";
import { type PiiContext, PiiMap, restoreJson, tokenise } from "../_shared/pii/tokenise.ts";

export const UNEXPECTED_FORMAT = "Receipt parsing returned an unexpected format. Please try a clearer photo.";

export interface ModeMessages {
  network: string;
  unavailable: string;
  /** An unreadable envelope, unparseable output or an unexpected stop reason. */
  format: string;
  refusal: string;
  maxTokens: string;
}

export interface ModeSpec<B> {
  /** Names the mode in the log line when an outcome can't be recorded. */
  name: string;
  request(body: B, apiKey: string): RequestInit;
  /** The reply's validated payload; throws when the output is unusable. */
  parse(text: string, body: B): unknown;
  /** The reply's key for the payload. */
  replyKey: "receipt" | "bill" | "booking";
  /** Fields written right after the payload, before the allowance (grocery's older-build counters). */
  extra?(q: ScanQuota): Record<string, unknown>;
  messages: ModeMessages;
  /** A parse error the mode treats as a 422 rather than a bad reply: [status, message, errorCode]. */
  parseErrors(error: unknown): [number, string, string] | null;
  /** Runs after the reservation and before the real call; a result refuses the scan (and refunds) as [status, message, errorCode]. It never throws. */
  preflight?(body: B, apiKey: string, fetcher: typeof fetch): Promise<[number, string, string] | null>;
  /** True: a timeout while reading the reply body is a 504 NETWORK like one on the call (grocery and bill keep the 502). */
  readTimeoutIsNetwork?: boolean;
  /** Whether a shared `text` is a sensitive document (health, identity, bank, legal), read from the original and from
   *  its placeholdered form: it is then placeholdered in strict mode (G-D1, R-03; docs/gdpr/PII_LAYER.md). */
  sensitive?(original: string, placeholdered: string): boolean;
}

/** The body as the provider gets it (G-D1): its text (`ocrText`, `text`) with every personal value a placeholder, and
 *  the map to restore them. Images and PDFs stay as they are (the device redacts those). A shared `text` that
 *  [sensitive] calls a sensitive document is placeholdered in strict mode (`strict` is then true): every name-like run
 *  and every number but dates, times, prices, flight and train numbers and a venue's room or gate. A redacted photo's
 *  `ocrText` is never strict: its labels must be the ones the device drew from the plan. */
export function placeholderBody<B>(body: B, ctx: PiiContext = {}, sensitive?: (original: string, placeholdered: string) => boolean):
  { body: B; map: PiiMap; strict: boolean } {
  const fields = body as Record<string, unknown>;
  for (const key of ["ocrText", "text"]) {
    if (typeof fields[key] === "string" && fields[key] !== "") {
      const original = fields[key] as string;
      let t = tokenise(original, ctx);
      const strict = key === "text" && sensitive !== undefined && sensitive(original, t.text);
      if (strict) t = tokenise(original, { ...ctx, strict: true });
      return { body: { ...fields, [key]: t.text } as B, map: t.map, strict };
    }
  }
  return { body, map: new PiiMap(), strict: false };
}

/** Calls Claude for a reserved scan. Every path out records the outcome, and every failure gives the reserved scan back.
 *  The provider sees the body's text with placeholders; the reply is restored before it is parsed, so the device gets
 *  the values and every validator sees what it would have seen. [pii] names the caller (G-D1). */
export async function scanWithMode<B>(store: ReceiptStore, userID: string, q: ScanQuota, body: B, apiKey: string,
  fetcher: typeof fetch, spec: ModeSpec<B>, pii: PiiContext = {}): Promise<Response> {
  const reservation = q.reservation_id!;
  const started = Date.now();
  let finished = false;
  const finish = async (success: boolean, errorCode: string | null, reply?: ProviderReply) => {
    finished = true;
    try {
      await store.finish(reservation, userID, {
        success, errorCode, model: reply?.model ?? MODEL, inputTokens: reply?.inputTokens ?? 0,
        outputTokens: reply?.outputTokens ?? 0, latencyMs: Date.now() - started,
      });
    } catch {
      // Non-fatal. An unrecorded reservation is released after 15 minutes.
      console.error(`Failed to record ${spec.name} scan outcome`);
    }
  };
  const fail = async (status: number, message: string, errorCode: string, reply?: ProviderReply) => {
    await finish(false, errorCode, reply);
    return jsonError(status, message);
  };
  const m = spec.messages;
  // The map lives in this call only: never logged, stored or sent.
  const sent = placeholderBody(body, pii, spec.sensitive);

  try {
    const refused = await spec.preflight?.(sent.body, apiKey, fetcher);
    if (refused) return await fail(refused[0], refused[1], refused[2]);
    let res: Response;
    try {
      res = await fetcher(ANTHROPIC_URL, spec.request(sent.body, apiKey));
    } catch {
      console.error("Anthropic request failed");
      return await fail(504, m.network, "NETWORK");
    }
    if (!res.ok) {
      // Do not log provider bodies; they can contain receipt or booking content.
      console.error(`Anthropic API error ${res.status}`);
      // The answer is the same; when it is the account the provider refuses, the operator is told as well.
      // (Read from a copy: the reply itself is closed unread, as before.)
      if (await accountRefused(typeof res.clone === "function" ? res.clone() : res)) await store.accountRefused?.();
      await res.body?.cancel();
      return await fail(502, m.unavailable, `HTTP_${res.status}`);
    }

    let reply: ProviderReply;
    try {
      reply = readReply(await res.json());
    } catch (error) {
      const name = (error as { name?: unknown } | null)?.name;
      if (spec.readTimeoutIsNetwork && (name === "TimeoutError" || name === "AbortError")) {
        console.error("Anthropic reply timed out");
        return await fail(504, m.network, "NETWORK");
      }
      return await fail(502, m.format, "JSON_PARSE_ERROR");
    }
    if (reply.stopReason === "refusal") return await fail(422, m.refusal, "REFUSAL", reply);
    if (reply.stopReason === "max_tokens") return await fail(502, m.maxTokens, "MAX_TOKENS", reply);
    if (reply.stopReason !== "end_turn" && reply.stopReason !== "stop_sequence") {
      return await fail(502, m.format, "UNEXPECTED_STOP", reply);
    }
    let payload: unknown;
    try {
      payload = spec.parse(restoreJson(reply.text, sent.map) as string, body);
    } catch (error) {
      const known = spec.parseErrors(error);
      if (known) return await fail(known[0], known[1], known[2], reply);
      console.error(`${spec.name.charAt(0).toUpperCase()}${spec.name.slice(1)} provider returned an invalid response`);
      return await fail(502, m.format, "JSON_PARSE_ERROR", reply);
    }

    await finish(true, null, reply);
    return json({
      [spec.replyKey]: payload,
      ...spec.extra?.(q),
      freeScansRemaining: q.free_remaining,
      freeScansPerMonth: q.free_per_month,
      resetsAt: q.resets_at,
    });
  } finally {
    if (!finished) await finish(false, "INTERNAL");
  }
}
