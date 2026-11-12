import { authenticate } from "../_shared/auth.ts";
import { error as jsonError, json, postHandler } from "../_shared/http.ts";
import {
  AppleCache, type AppleStore, BREAKER_MAX, BREAKER_MIN, fail, pause, pausedFor, readObject, type Reservation,
  reservation, unavailable,
} from "../_shared/apple.ts";
import { fetchLatest, FxError, type Latest } from "./frankfurter.ts";

/** The user-free shared cache rows and the per-account limit RPC (clearlist_reserve_fx_call). */
export interface FxStore extends Pick<AppleStore, "user" | "cacheGet" | "cachePut"> {
  reserve(userID: string): Promise<Reservation>;
}

export const DEFAULT_FX_OPTIONS: { upstreamTimeoutMs: number; now: () => number } = {
  upstreamTimeoutMs: 5000, now: () => Date.now(),
};
export type FxOptions = typeof DEFAULT_FX_OPTIONS;

const LATEST_KEY = "fx:v1:latest";
const PAUSE_KEY = "fx:v1:pause";
/** The table's longest ttl: the last rates outlive an outage by up to this. */
const RETAIN = 30 * 86400;
const FAILURE_PAUSE = 900;
const SLOT_OFFSET = 16 * 3600;
const DAY = 86400;

/** Refresh slots start at 16:00 UTC, an hour or two after the ECB publishes. */
export const slot = (ms: number) => Math.floor((Math.floor(ms / 1000) - SLOT_OFFSET) / DAY);
const slotEnd = (ms: number) => (slot(ms) + 1) * DAY + SLOT_OFFSET;
const isoSecond = (ms: number) => new Date(ms).toISOString().slice(0, 19) + "Z";
const clamp = (v: number, lo: number, hi: number) => Math.min(Math.max(v, lo), hi);

interface Stored extends Latest { fetchedAt: number }

/** A cached value of the right shape, within the 30-day retention (the row may outlive it by minutes). */
function stored(v: unknown, now: number): Stored | null {
  if (v === null || typeof v !== "object") return null;
  const s = v as Record<string, unknown>;
  if (typeof s.date !== "string" || typeof s.fetchedAt !== "number" || !Number.isFinite(s.fetchedAt)) return null;
  if (s.rates === null || typeof s.rates !== "object" || Array.isArray(s.rates)) return null;
  if (now - s.fetchedAt >= RETAIN * 1000) return null;
  return s as unknown as Stored;
}

const down = (retryAfter: number) => unavailable("fx_unavailable", "Exchange rates aren't available right now.", retryAfter);

export function createFxHandler(store: FxStore, fetcher: typeof fetch, options: Partial<FxOptions> = DEFAULT_FX_OPTIONS) {
  const { upstreamTimeoutMs, now: clock } = { ...DEFAULT_FX_OPTIONS, ...options };
  const cache = new AppleCache(store, "FX");

  const rates = (s: Stored, staleFor: number | null, now: number) => json({
    source: "ECB", base: "EUR", date: s.date, rates: s.rates, fetchedAt: isoSecond(s.fetchedAt), stale: staleFor !== null,
    expiresIn: staleFor !== null ? clamp(staleFor, BREAKER_MIN, BREAKER_MAX) : clamp(slotEnd(now) - Math.floor(now / 1000), 300, DAY),
  });

  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    const body = await readObject(req, 256);
    if (body instanceof Response) return body;
    const now = clock();

    let q: Reservation;
    try {
      q = reservation(await store.reserve(user.id));
    } catch {
      console.error("FX reservation failed");
      return jsonError(500, "Could not check rate limit");
    }
    if (!q.allowed) {
      if (q.reason === "account_unavailable") return fail(403, "account_unavailable", "Account unavailable");
      const res = fail(429, "rate_limited", "Too many requests. Please try again later.", { retryAfter: q.retry_after });
      if (q.retry_after !== null) res.headers.set("Retry-After", String(q.retry_after));
      return res;
    }

    const got = await cache.get([LATEST_KEY, PAUSE_KEY], now);
    const latest = stored(got.get(LATEST_KEY), now);
    if (latest && slot(latest.fetchedAt) === slot(now)) return rates(latest, null, now);

    /** The last rates marked stale, or 503 when there are none. */
    const staleOr503 = (seconds: number) => latest ? rates(latest, seconds, now) : down(seconds);

    const paused = pausedFor(got.get(PAUSE_KEY), now);
    if (paused !== null) return staleOr503(paused);

    try {
      const fresh = await fetchLatest(fetcher, now, AbortSignal.timeout(upstreamTimeoutMs));
      const value: Stored = { ...fresh, fetchedAt: now };
      await cache.put([{ key: LATEST_KEY, value, ttl: RETAIN }], now);
      return rates(value, null, now);
    } catch (e) {
      const seconds = e instanceof FxError && e.kind === "quota" && e.retryAfter !== null
        ? clamp(Math.ceil(e.retryAfter), BREAKER_MIN, BREAKER_MAX) : FAILURE_PAUSE;
      await pause(cache, PAUSE_KEY, seconds, now);
      return staleOr503(seconds);
    }
  });
}
