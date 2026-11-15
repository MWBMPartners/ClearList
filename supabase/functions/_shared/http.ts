/** Response helpers shared by the ClearList Edge functions. */

import { isObject } from "./json.ts";

// Bearer-token APIs (no cookies), so a wildcard origin exposes nothing extra.
export const corsHeaders: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

/** JSON response. Never cached: bodies are per-user or per-request. */
export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...corsHeaders },
  });
}

/** `{ error }` JSON with [status]. */
export function error(status: number, message: string): Response {
  return json({ error: message }, status);
}

export function preflight(): Response {
  return new Response(null, { status: 204, headers: corsHeaders });
}

/** A POST-only endpoint: answers CORS preflights, refuses other methods, and turns anything [handle] throws into a 500. */
export function postHandler(handle: (req: Request) => Promise<Response>): (req: Request) => Promise<Response> {
  return async req => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return error(405, "Method not allowed");
    try {
      return await handle(req);
    } catch (err) {
      console.error("Unhandled error:", err instanceof Error ? err.name : "unknown");
      return error(500, "Internal server error");
    }
  };
}

/** Why [readJson] refused a body: missing, unparseable, or over its limit. */
export class BodyError extends Error {
  tooLarge: boolean;
  constructor(tooLarge: boolean) { super(tooLarge ? "Request body too large" : "Invalid JSON body"); this.tooLarge = tooLarge; }
}

/** The request's JSON body, read as a stream so a missing or false Content-Length can't get past [maxBytes].
 *  Read errors other than [BodyError] propagate. */
export async function readJson(req: Request, maxBytes: number): Promise<unknown> {
  if (!req.body) throw new BodyError(false);
  const reader = req.body.getReader();
  const decoder = new TextDecoder();
  let bytes = 0;
  let text = "";
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      bytes += chunk.value.byteLength;
      if (bytes > maxBytes) {
        await reader.cancel();
        throw new BodyError(true);
      }
      text += decoder.decode(chunk.value, { stream: true });
    }
    text += decoder.decode();
  } finally { reader.releaseLock(); }
  try { return JSON.parse(text); }
  catch { throw new BodyError(false); }
}

/** `{ error, code, ...extra }` JSON with [status]. */
export const fail = (status: number, code: string, message: string, extra: Record<string, unknown> = {}) =>
  json({ error: message, code, ...extra }, status);

/** The JSON object body, or the 400/413 to answer with. [unreadable] is the 400 for a read that fails for any reason
 *  but [BodyError]; [notObject] is the 400 for a body that isn't an object. */
export async function readObject(req: Request, maxBytes: number, unreadable = "Could not read request",
  notObject = "Expected a JSON object"): Promise<Record<string, unknown> | Response> {
  let body: unknown;
  try {
    body = await readJson(req, maxBytes);
  } catch (e) {
    if (e instanceof BodyError) return e.tooLarge ? fail(413, "body_too_large", e.message) : fail(400, "invalid_body", e.message);
    return fail(400, "invalid_body", unreadable);
  }
  if (body === null || typeof body !== "object" || Array.isArray(body)) return fail(400, "invalid_body", notObject);
  return body as Record<string, unknown>;
}

export const LANGUAGE = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$/;
export const DEFAULT_LANGUAGE = "en-GB";

export const requestLanguage = (value: unknown): string =>
  typeof value === "string" && LANGUAGE.test(value) ? value : DEFAULT_LANGUAGE;

/** A reservation RPC's reply. budget_exhausted is the global daily budget of the product (every account): only the
 *  Apple reservation can say it. */
export interface Reservation {
  allowed: boolean;
  reason: "rate_limited" | "account_unavailable" | "budget_exhausted" | null;
  retry_after: number | null;
}

/** A reservation RPC's reply, validated; anything else throws. [budget] is whether budget_exhausted is a reason. */
export function reservation(value: unknown, budget = true): Reservation {
  const q: Record<string, unknown> = isObject(value) ? value : {};
  if (q.allowed === true) return { allowed: true, reason: null, retry_after: null };
  const reason = q.reason === "rate_limited" || q.reason === "account_unavailable" || (budget && q.reason === "budget_exhausted")
    ? q.reason : null;
  if (q.allowed !== false || !reason) throw new Error("Invalid reservation");
  const retry = typeof q.retry_after === "number" && Number.isSafeInteger(q.retry_after) && q.retry_after > 0 ? q.retry_after : null;
  if (reason !== "account_unavailable" && retry === null) throw new Error("Invalid reservation");
  return { allowed: false, reason, retry_after: retry };
}

/** The 403 or 429 for a refused [q] (not budget_exhausted); [tooMany] is the 429's text. */
export function refusal(q: Reservation, tooMany: string): Response {
  if (q.reason === "account_unavailable") return fail(403, "account_unavailable", "Account unavailable");
  const res = fail(429, "rate_limited", tooMany, { retryAfter: q.retry_after });
  if (q.retry_after !== null) res.headers.set("Retry-After", String(q.retry_after));
  return res;
}

/** Handler for a retired endpoint: never reads credentials or the body and never calls out. */
export function retired(message: string): (req: Request) => Response {
  return () => json({ error: message }, 410);
}
