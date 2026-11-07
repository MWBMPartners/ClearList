/** What the places and weather functions share: the rate-limit and cache store, an L1 cache, keys and replies.
 *  No SDK imports (index.ts adapts the client), so tests load it. */

import { BodyError, error as jsonError, json, readJson } from "./http.ts";
import { jwtUser, type ServiceClient } from "./auth.ts";

export type AppleService = "places" | "eta" | "weather";

/** clearlist_reserve_apple_call result (see 20261107140000_list_places_and_weather). */
export interface Reservation {
  allowed: boolean;
  reason: "rate_limited" | "account_unavailable" | null;
  retry_after: number | null;
}

export interface CacheEntry {
  key: string;
  /** null is a negative entry: Apple has nothing for this key. */
  value: unknown;
  /** Seconds. */
  ttl: number;
}

export interface AppleStore {
  user(jwt: string): Promise<{ id: string } | null>;
  reserve(userID: string, service: AppleService): Promise<Reservation>;
  /** The unexpired entries among [keys]; a key with a negative entry maps to null. */
  cacheGet(keys: string[]): Promise<Record<string, unknown>>;
  cachePut(entries: CacheEntry[]): Promise<void>;
}

/** A copy of link-preview's parser (that file stays as it is). */
export function reservation(value: unknown): Reservation {
  const q = (value !== null && typeof value === "object" ? value : {}) as Record<string, unknown>;
  if (q.allowed === true) return { allowed: true, reason: null, retry_after: null };
  const reason = q.reason === "rate_limited" || q.reason === "account_unavailable" ? q.reason : null;
  if (q.allowed !== false || !reason) throw new Error("Invalid Apple service reservation");
  const retry = typeof q.retry_after === "number" && Number.isSafeInteger(q.retry_after) && q.retry_after > 0 ? q.retry_after : null;
  if (reason === "rate_limited" && retry === null) throw new Error("Invalid Apple service reservation");
  return { allowed: false, reason, retry_after: retry };
}

export function supabaseAppleStore(client: ServiceClient): AppleStore {
  return {
    user: jwt => jwtUser(client, jwt),
    async reserve(userID, service) {
      const { data, error } = await client.rpc("clearlist_reserve_apple_call", { p_user: userID, p_service: service });
      if (error) throw new Error("Apple service reservation failed");
      return reservation(data);
    },
    async cacheGet(keys) {
      const { data, error } = await client.rpc("clearlist_apple_cache_get", { p_keys: keys });
      if (error) throw new Error("Apple cache read failed");
      return data !== null && typeof data === "object" && !Array.isArray(data) ? data as Record<string, unknown> : {};
    },
    async cachePut(entries) {
      const { error } = await client.rpc("clearlist_apple_cache_put", { p_entries: entries });
      if (error) throw new Error("Apple cache write failed");
    },
  };
}

/** A small per-isolate cache in front of the table: at most [max] entries, each with its own expiry, oldest evicted. */
export class MemoryCache {
  max: number;
  entries = new Map<string, { value: unknown; expires: number }>();
  constructor(max = 300) { this.max = max; }

  /** The value, or undefined when absent or expired. A stored null is returned as null. */
  get(key: string, now: number): unknown {
    const entry = this.entries.get(key);
    if (!entry) return undefined;
    if (entry.expires <= now) { this.entries.delete(key); return undefined; }
    return entry.value;
  }

  set(key: string, value: unknown, ttlSeconds: number, now: number): void {
    this.entries.delete(key);
    while (this.entries.size >= this.max) this.entries.delete(this.entries.keys().next().value as string);
    this.entries.set(key, { value, expires: now + ttlSeconds * 1000 });
  }
}

async function sha256hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, "0")).join("");
}

/** `prefix` + SHA-256 of the JSON of [parts]: free-text queries never appear in a key. */
export async function cacheKey(prefix: string, parts: unknown[]): Promise<string> {
  return prefix + await sha256hex(JSON.stringify(parts));
}

/** [v] to [places] decimals, half away from zero; -0 becomes 0. */
export function round(v: number, places: number): number {
  const f = 10 ** places;
  const r = Math.sign(v) * Math.floor(Math.abs(v) * f + 0.5) / f;
  return r === 0 ? 0 : r;
}

export const LANGUAGE = /^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$/;
export const DEFAULT_LANGUAGE = "en-GB";

export const requestLanguage = (value: unknown): string =>
  typeof value === "string" && LANGUAGE.test(value) ? value : DEFAULT_LANGUAGE;

export const fail = (status: number, code: string, message: string, extra: Record<string, unknown> = {}) =>
  json({ error: message, code, ...extra }, status);

/** [config] when every value is set, else null. */
export const configured = <T extends object>(config: T): T | null => Object.values(config).every(Boolean) ? config : null;

/** A 503 with `retryAfter` in the body and the header. */
export function unavailable(code: string, message: string, retryAfter: number): Response {
  const res = fail(503, code, message, { retryAfter });
  res.headers.set("Retry-After", String(retryAfter));
  return res;
}

export const invalid = (message = "That request isn't valid.") => fail(422, "invalid_request", message);

/** The JSON object body, or the 400/413 to answer with. */
export async function readObject(req: Request, maxBytes: number): Promise<Record<string, unknown> | Response> {
  let body: unknown;
  try {
    body = await readJson(req, maxBytes);
  } catch (e) {
    if (e instanceof BodyError) return e.tooLarge ? fail(413, "body_too_large", e.message) : fail(400, "invalid_body", e.message);
    return fail(400, "invalid_body", "Could not read request");
  }
  if (body === null || typeof body !== "object" || Array.isArray(body)) return fail(400, "invalid_body", "Expected a JSON object");
  return body as Record<string, unknown>;
}

/** Reserves one call; null when allowed, else the reply (403, 429, or 500 when the check itself fails). */
export async function reserveCall(store: AppleStore, userID: string, service: AppleService): Promise<Response | null> {
  let q: Reservation;
  try {
    q = await store.reserve(userID, service);
  } catch {
    console.error("Apple service reservation failed");
    return jsonError(500, "Could not check rate limit");
  }
  if (q.allowed) return null;
  if (q.reason === "account_unavailable") return fail(403, "account_unavailable", "Account unavailable");
  const res = fail(429, "rate_limited", "Too many requests. Please try again later.", { retryAfter: q.retry_after });
  if (q.retry_after !== null) res.headers.set("Retry-After", String(q.retry_after));
  return res;
}

/** Apple's Retry-After in seconds (a number, at most a day), else an hour. */
export function retryAfterSeconds(res: Response): number {
  const n = Number(res.headers.get("Retry-After"));
  return Number.isFinite(n) && n >= 1 ? Math.min(Math.ceil(n), 86400) : 3600;
}

/** The seconds left on a quota entry written as `{ until: epochMs }`. */
export function quotaRemaining(entry: unknown, now: number): number {
  const until = (entry as { until?: unknown } | null)?.until;
  return typeof until === "number" && Number.isFinite(until) ? Math.max(1, Math.ceil((until - now) / 1000)) : 3600;
}
