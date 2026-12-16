/** What the places and weather functions share: the rate-limit and cache store, a two-level cache, keyed hashes,
 *  the breakers and replies. No SDK imports (index.ts adapts the client), so tests load it. */

import { error as jsonError, fail, json, refusal, type Reservation, reservation } from "./http.ts";
import { jwtUser, type ServiceClient } from "./auth.ts";

/** clearlist_reserve_apple_call's services. weather-history is typical days' history windows, with their own small
 *  per-account limit (20261107140100_apple_call_budget); trip-ai is the AI trip planner's place searches and route
 *  matrices (20261216150000_trip_ai), kept apart from the account's own places and eta limits. */
export type AppleService = "places" | "eta" | "weather" | "weather-history" | "trip-ai";

/** The most Apple calls one reservation may cover (the RPC refuses more). */
export const MAX_COST = 12;

export interface CacheEntry {
  key: string;
  /** null is a negative entry: Apple has nothing for this key. */
  value: unknown;
  /** Seconds. */
  ttl: number;
}

/** A table hit: the value (null for a negative entry) and the seconds left on its row. */
export interface CacheHit {
  value: unknown;
  ttl: number;
}

export interface AppleStore {
  user(jwt: string): Promise<{ id: string } | null>;
  /** Reserves [cost] Apple calls: 0 for a request the cache answers, which still counts once against the account. */
  reserve(userID: string, service: AppleService, cost: number): Promise<Reservation>;
  /** The unexpired entries among [keys]. */
  cacheGet(keys: string[]): Promise<Record<string, CacheHit>>;
  cachePut(entries: CacheEntry[]): Promise<void>;
}

/** clearlist_apple_cache_get's reply: `{ key: { value, ttl } }`; anything malformed is a miss. */
export function cacheHits(data: unknown): Record<string, CacheHit> {
  const out: Record<string, CacheHit> = {};
  if (data === null || typeof data !== "object" || Array.isArray(data)) return out;
  for (const [key, hit] of Object.entries(data as Record<string, unknown>)) {
    if (hit === null || typeof hit !== "object" || Array.isArray(hit)) continue;
    const { value, ttl } = hit as Record<string, unknown>;
    if (typeof ttl === "number" && Number.isFinite(ttl) && ttl > 0) out[key] = { value: value ?? null, ttl };
  }
  return out;
}

export function supabaseAppleStore(client: ServiceClient): AppleStore {
  return {
    user: jwt => jwtUser(client, jwt),
    async reserve(userID, service, cost) {
      const { data, error } = await client.rpc("clearlist_reserve_apple_call", { p_user: userID, p_service: service, p_cost: cost });
      if (error) throw new Error("Apple service reservation failed");
      return reservation(data);
    },
    async cacheGet(keys) {
      const { data, error } = await client.rpc("clearlist_apple_cache_get", { p_keys: keys });
      if (error) throw new Error("Apple cache read failed");
      return cacheHits(data);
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

/** The longest an entry stays in an isolate's memory: a table hit for at most its row's remaining life, and never
 *  more than 10 minutes, so memory never outlives the table by much. */
export const L1_MAX_TTL = 600;
/** The most rows one request writes (one put): weather's forecast, attribution and 31 days in 3 years fit. */
export const MAX_PUTS = 100;

/** The shared table with an L1 in front. [label] names the function in its (value-free) logs. */
export class AppleCache {
  store: Pick<AppleStore, "cacheGet" | "cachePut">;
  label: string;
  l1 = new MemoryCache();
  constructor(store: Pick<AppleStore, "cacheGet" | "cachePut">, label: string) {
    this.store = store;
    this.label = label;
  }

  /** L1 only. */
  peek(key: string, now: number): unknown {
    return this.l1.get(key, now);
  }

  /** Cached values for [keys]: L1 first, then one table read for the rest (a failed read counts as a miss).
   *  A negative entry maps to null; a miss is absent. Table hits stay in L1 for min(their ttl, L1_MAX_TTL). */
  async get(keys: string[], now: number): Promise<Map<string, unknown>> {
    const found = new Map<string, unknown>();
    const missing: string[] = [];
    for (const key of keys) {
      const v = this.l1.get(key, now);
      if (v === undefined) missing.push(key); else found.set(key, v);
    }
    if (missing.length) {
      try {
        const stored = await this.store.cacheGet(missing);
        for (const key of missing) {
          if (!Object.hasOwn(stored, key)) continue;
          const { value, ttl } = stored[key];
          found.set(key, value);
          this.l1.set(key, value, Math.min(ttl, L1_MAX_TTL), now);
        }
      } catch {
        console.error(`${this.label} cache read failed`);
      }
    }
    return found;
  }

  /** Remembers [entries] in L1 and, unless [memoryOnly], in the table: one put of at most MAX_PUTS rows. */
  async put(entries: CacheEntry[], now: number, memoryOnly = false): Promise<void> {
    const kept = entries.slice(0, MAX_PUTS);
    if (!kept.length) return;
    for (const e of kept) this.l1.set(e.key, e.value, Math.min(e.ttl, L1_MAX_TTL), now);
    if (memoryOnly) return;
    await this.store.cachePut(kept).catch(() => console.error(`${this.label} cache write failed`));
  }
}

// ── Cache keys ──────────────────────────────────────────────────────────────

/** `prefix` + a keyed hash of the JSON of `parts`. */
export type CacheKeyer = (prefix: string, parts: unknown[]) => Promise<string>;

/** HKDF's fixed info string for the key derived from the service-role key. Changing it empties the cache. */
export const CACHE_KEY_INFO = "clearlist apple cache keys v1";

const encode = (text: string) => new TextEncoder().encode(text);
const hex = (bytes: ArrayBuffer) => Array.from(new Uint8Array(bytes), b => b.toString(16).padStart(2, "0")).join("");

async function hmacKey(secret: string, serviceRoleKey: string): Promise<CryptoKey> {
  const hmac = { name: "HMAC", hash: "SHA-256" };
  if (secret) return crypto.subtle.importKey("raw", encode(secret), hmac, false, ["sign"]);
  if (!serviceRoleKey) throw new Error("No cache key secret");
  const base = await crypto.subtle.importKey("raw", encode(serviceRoleKey), "HKDF", false, ["deriveKey"]);
  return crypto.subtle.deriveKey({ name: "HKDF", hash: "SHA-256", salt: new Uint8Array(0), info: encode(CACHE_KEY_INFO) },
    base, { ...hmac, length: 256 }, false, ["sign"]);
}

/** HMAC-SHA-256 cache keys, so neither a query nor a place can be recovered from a key, or guessed and checked,
 *  without the secret: [secret] (CACHE_KEY_SECRET) when set, else a key derived from [serviceRoleKey]
 *  (SUPABASE_SERVICE_ROLE_KEY) with HKDF-SHA-256 and CACHE_KEY_INFO. Rotating either only empties the cache.
 *  With neither, every key throws (the request answers 500). The key is imported on first use. */
export function cacheKeyer(secret: string, serviceRoleKey: string): CacheKeyer {
  let key: Promise<CryptoKey> | null = null;
  return async (prefix, parts) => {
    key ??= hmacKey(secret, serviceRoleKey);
    return prefix + hex(await crypto.subtle.sign("HMAC", await key, encode(JSON.stringify(parts))));
  };
}

// ── Breakers ────────────────────────────────────────────────────────────────

/** A breaker without Apple's Retry-After, and the range Apple's is clamped to (seconds). */
export const BREAKER_DEFAULT = 120;
export const BREAKER_MIN = 60;
export const BREAKER_MAX = 900;
/** How long a refused key stops every call (seconds). */
export const REFUSED_TTL = 600;

/** Apple's Retry-After (whole seconds) clamped to 60-900, else 120. */
export function retryAfterSeconds(res: Response): number {
  const n = Number(res.headers.get("Retry-After"));
  return Number.isFinite(n) && n >= 1 ? Math.min(Math.max(Math.ceil(n), BREAKER_MIN), BREAKER_MAX) : BREAKER_DEFAULT;
}

/** The seconds left on a pause entry written as `{ until: epochMs }`, or null once it has passed (the row itself
 *  may outlive it by up to 10 minutes) or when the entry is malformed. */
export function pausedFor(entry: unknown, now: number): number | null {
  const until = (entry as { until?: unknown } | null | undefined)?.until;
  if (typeof until !== "number" || !Number.isFinite(until) || until <= now) return null;
  return Math.ceil((until - now) / 1000);
}

/** Stores a pause of [seconds] under [key], in L1 and the table, for every isolate. */
export function pause(cache: AppleCache, key: string, seconds: number, now: number): Promise<void> {
  return cache.put([{ key, value: { until: now + seconds * 1000 }, ttl: seconds }], now);
}

// ── Requests and replies ────────────────────────────────────────────────────

/** [v] to [places] decimals, half away from zero; -0 becomes 0. */
export function round(v: number, places: number): number {
  const f = 10 ** places;
  const r = Math.sign(v) * Math.floor(Math.abs(v) * f + 0.5) / f;
  return r === 0 ? 0 : r;
}

/** Why a Maps or WeatherKit call failed: the key was refused, Apple's quota is spent, or anything else. */
export class AppleError extends Error {
  kind: "refused" | "quota" | "failed";
  retryAfter: number;
  constructor(kind: "refused" | "quota" | "failed", retryAfter = BREAKER_DEFAULT) {
    super(`Apple ${kind}`);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }
}

/** Drops [res]'s body, logs [log] if given, and throws [error]. */
export async function abandon(res: Response, error: AppleError, log?: string): Promise<never> {
  await res.body?.cancel();
  if (log) console.error(log);
  throw error;
}

/** [config] when every value is set, else null. */
export const configured = <T extends object>(config: T): T | null => Object.values(config).every(Boolean) ? config : null;

/** A 503 with `retryAfter` in the body and the header. */
export function unavailable(code: string, message: string, retryAfter: number): Response {
  const res = fail(503, code, message, { retryAfter });
  res.headers.set("Retry-After", String(retryAfter));
  return res;
}

export const invalid = (message = "That request isn't valid.") => fail(422, "invalid_request", message);

/** Reserves [cost] Apple calls; null when allowed, else the reply: 403, 429, [busy]'s 503 when the product's global
 *  budget is spent, or 500 when the check itself fails. */
export async function reserveCall(store: AppleStore, userID: string, service: AppleService, cost: number,
  busy: (retryAfter: number) => Response): Promise<Response | null> {
  let q: Reservation;
  try {
    q = await store.reserve(userID, service, cost);
  } catch {
    console.error("Apple service reservation failed");
    return jsonError(500, "Could not check rate limit");
  }
  if (q.allowed) return null;
  if (q.reason === "budget_exhausted") return busy(q.retry_after ?? 3600);
  return refusal(q, "Too many requests. Please try again later.");
}
