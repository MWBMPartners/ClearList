import { authenticate } from "../_shared/auth.ts";
import { fail, json, postHandler, readObject, requestLanguage } from "../_shared/http.ts";
import {
  AppleCache, AppleError, type AppleStore, cacheKeyer, type CacheKeyer, invalid, pause, pausedFor, REFUSED_TTL, reserveCall,
  retryAfterSeconds, round, unavailable,
} from "../_shared/apple.ts";
import {
  MAPS_HOST, MAPS_QUOTA_KEY as QUOTA_KEY, MAPS_REFUSED_KEY as REFUSED_KEY, type MapsConfig, mapsJson, toEta, toPlace, toSuggestion,
} from "./maps.ts";

/** `cacheKey` keys the shared cache; index.ts passes one keyed with the deployment's secret. This default has none,
 *  so it fails every request that reaches the cache (500) rather than key it guessably. */
export const DEFAULT_PLACES_OPTIONS: { deadlineMs: number; now: () => number; cacheKey: CacheKeyer } = {
  deadlineMs: 8000, now: () => Date.now(), cacheKey: cacheKeyer("", ""),
};
export type PlacesOptions = typeof DEFAULT_PLACES_OPTIONS;

const DAY = 86400;
const MODES: Record<string, string> = { walk: "Walking", drive: "Automobile", transit: "Transit" };
const TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;

const busy = (retryAfter: number) => unavailable("maps_unavailable", "Place search is busy. Try again later.", retryAfter);
const unconfigured = (retryAfter: number) => unavailable("maps_unconfigured", "Place search isn't available yet.", retryAfter);

type Coordinate = { lat: number; lng: number };

function coordinate(value: unknown): Coordinate | null {
  if (value === null || typeof value !== "object" || Array.isArray(value)) return null;
  const { lat, lng } = value as Record<string, unknown>;
  if (typeof lat !== "number" || typeof lng !== "number" || !Number.isFinite(lat) || !Number.isFinite(lng)) return null;
  return lat >= -90 && lat <= 90 && lng >= -180 && lng <= 180 ? { lat, lng } : null;
}

/** Trimmed, whitespace runs folded to one space, 2-100 scalars; null otherwise. */
function query(value: unknown): string | null {
  if (typeof value !== "string") return null;
  const q = value.trim().replace(/\s+/g, " ");
  const length = Array.from(q).length;
  return length >= 2 && length <= 100 ? q : null;
}

/** A completion URL Apple gave us, as a /v1/search path and query with our language: nothing else may carry our token. */
function completionPath(value: unknown, lang: string): string | null {
  if (typeof value !== "string" || value.length > 2000 || value.includes("#")) return null;
  let url: URL;
  try {
    url = new URL(value, MAPS_HOST);
  } catch {
    return null;
  }
  if (url.origin !== MAPS_HOST || url.pathname !== "/v1/search" || url.username || url.password) return null;
  url.searchParams.set("lang", lang);
  url.searchParams.delete("enablePagination");
  url.searchParams.delete("pageToken");
  return `/v1/search?${url.searchParams.toString()}`;
}

interface Plan {
  service: "places" | "eta";
  /** The cache key's prefix and parts (keyed by the handler). */
  prefix: string;
  parts: unknown[];
  /** True for eta: its from/to coordinates and hour never reach the shared table, only this isolate's memory. */
  memoryOnly: boolean;
  /** The Apple path and query. */
  path: string;
  map(body: unknown): unknown;
}

const coord6 = (c: Coordinate) => `${round(c.lat, 6)},${round(c.lng, 6)}`;
/** ETA origin and destinations go to Apple at 4 places (about 11 m), as trip-ai does (GDPR 3P-03). */
const coord4 = (c: Coordinate) => `${round(c.lat, 4)},${round(c.lng, 4)}`;

/** Validates a request body into the call to make, or the 422 to answer with. */
function plan(body: Record<string, unknown>, now: number): Plan | Response {
  const lang = requestLanguage(body.lang);
  switch (body.op) {
    case "autocomplete": {
      const q = query(body.q);
      if (!q) return invalid();
      let near: Coordinate | null = null;
      if (body.near !== undefined && body.near !== null) {
        near = coordinate(body.near);
        if (!near) return invalid();
      }
      const near1 = near ? { lat: round(near.lat, 1), lng: round(near.lng, 1) } : null;
      const params = new URLSearchParams({ q, lang, resultTypeFilter: "address,poi,physicalFeature" });
      if (near1) params.set("searchLocation", `${near1.lat},${near1.lng}`);
      return {
        service: "places", path: `/v1/searchAutocomplete?${params}`, memoryOnly: false,
        prefix: "places:v1:ac:", parts: [lang, q.toLowerCase(), near1 ? [near1.lat, near1.lng] : null],
        map: apple => {
          const results = isObjectWith(apple, "results") ? apple.results : [];
          return { results: results.map(toSuggestion).filter(Boolean).slice(0, 8) };
        },
      };
    }
    case "geocode": {
      const hasQ = body.q !== undefined, hasCompletion = body.completion !== undefined;
      if (hasQ === hasCompletion) return invalid();
      let path: string | null;
      let parts: unknown[];
      if (hasQ) {
        const q = query(body.q);
        if (!q) return invalid();
        path = `/v1/search?${new URLSearchParams({ q, lang })}`;
        parts = ["q", lang, q.toLowerCase()];
      } else {
        path = completionPath(body.completion, lang);
        // The path we would call (our language in it, paging removed): two completions that differ only in what we
        // strip share an answer. "q" and "c" keep a text that looks like a path from sharing a completion's key.
        parts = ["c", path];
      }
      if (!path) return invalid();
      return {
        service: "places", path, memoryOnly: false, prefix: "places:v1:geo:", parts,
        map: apple => {
          const results = isObjectWith(apple, "results") ? apple.results : [];
          return { results: results.map(toPlace).filter(Boolean).slice(0, 5) };
        },
      };
    }
    case "eta": {
      const from = coordinate(body.from);
      const to = Array.isArray(body.to) && body.to.length >= 1 && body.to.length <= 10 ? body.to.map(coordinate) : null;
      if (!from || !to || to.some(t => t === null)) return invalid();
      const destinations = to as Coordinate[];
      const transport = typeof body.mode === "string" && Object.hasOwn(MODES, body.mode) ? MODES[body.mode] : null;
      if (!transport) return invalid();
      let depart: string | null = null;
      let hour = Math.floor(now / 3_600_000);
      if (body.departAt !== undefined && body.departAt !== null) {
        const at = typeof body.departAt === "string" && TIMESTAMP.test(body.departAt) ? Date.parse(body.departAt) : NaN;
        if (!Number.isFinite(at) || new Date(at).toISOString().slice(0, 19) + "Z" !== body.departAt) return invalid();
        if (at < now - DAY * 1000 || at > now + 366 * DAY * 1000) return invalid();
        depart = body.departAt;
        hour = Math.floor(at / 3_600_000);
      }
      const params = new URLSearchParams({
        origin: coord4(from), destinations: destinations.map(coord4).join("|"), transportType: transport,
      });
      if (depart) params.set("departureDate", depart);
      return {
        service: "eta", path: `/v1/etas?${params}`, memoryOnly: true,
        prefix: "places:v1:eta:", parts: [body.mode, coord4(from), destinations.map(coord4), hour],
        map: apple => ({ etas: toEta(apple, destinations) }),
      };
    }
    default:
      return invalid();
  }
}

function isObjectWith(value: unknown, key: string): value is Record<string, unknown> & { results: unknown[] } {
  return value !== null && typeof value === "object" && Array.isArray((value as Record<string, unknown>)[key]);
}

export function createPlacesHandler(store: AppleStore, fetcher: typeof fetch, config: MapsConfig | null,
  options: Partial<PlacesOptions> = DEFAULT_PLACES_OPTIONS) {
  const { deadlineMs, now: clock, cacheKey } = { ...DEFAULT_PLACES_OPTIONS, ...options };
  const cache = new AppleCache(store, "Places");
  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // Without Apple's secrets nothing is read, reserved or fetched.
    if (config === null) return unconfigured(21600);

    // Validate before anything else: a bad request costs nothing and touches no network.
    const body = await readObject(req, 4096);
    if (body instanceof Response) return body;
    const now = clock();
    const call = plan(body, now);
    if (call instanceof Response) return call;

    // The cache first, served even while Apple is paused; a hit costs the account one request and Apple nothing.
    const key = await cacheKey(call.prefix, call.parts);
    let hit = cache.peek(key, now);
    let found = new Map<string, unknown>();
    if (hit === undefined || hit === null) {
      found = await cache.get(call.memoryOnly ? [QUOTA_KEY, REFUSED_KEY] : [key, QUOTA_KEY, REFUSED_KEY], now);
      hit = found.get(key);
    }
    if (hit !== undefined && hit !== null) {
      const limited = await reserveCall(store, user.id, call.service, 0, busy);
      return limited ?? json(hit);
    }

    // A miss while Apple is paused answers at once, uncharged.
    const refused = pausedFor(found.get(REFUSED_KEY), now);
    if (refused !== null) return unconfigured(refused);
    const quota = pausedFor(found.get(QUOTA_KEY), now);
    if (quota !== null) return busy(quota);

    const limited = await reserveCall(store, user.id, call.service, 1, busy);
    if (limited) return limited;

    const signal = AbortSignal.timeout(deadlineMs);
    let reply: unknown;
    try {
      reply = call.map(await mapsJson(fetcher, config, call.path, now, signal, retryAfterSeconds));
    } catch (error) {
      if (error instanceof AppleError) {
        if (error.kind === "refused") {
          await pause(cache, REFUSED_KEY, REFUSED_TTL, now);
          return unconfigured(REFUSED_TTL);
        }
        if (error.kind === "quota") {
          await pause(cache, QUOTA_KEY, error.retryAfter, now);
          return busy(error.retryAfter);
        }
        console.error("Places upstream failed");
        return fail(502, "upstream_failed", "Place search failed.");
      }
      if (signal.aborted) return fail(504, "timeout", "Place search took too long.");
      console.error("Places upstream failed");
      return fail(502, "upstream_failed", "Place search failed.");
    }

    await cache.put([{ key, value: reply, ttl: DAY }], now, call.memoryOnly);
    return json(reply);
  });
}
