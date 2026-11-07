import { authenticate } from "../_shared/auth.ts";
import { json, postHandler } from "../_shared/http.ts";
import {
  type AppleStore, cacheKey, fail, invalid, MemoryCache, quotaRemaining, readObject, requestLanguage, reserveCall,
  retryAfterSeconds, round, unavailable,
} from "../_shared/apple.ts";
import { MAPS_HOST, MapsError, type MapsConfig, mapsJson, toEta, toPlace, toSuggestion } from "./maps.ts";

export const DEFAULT_PLACES_OPTIONS = { deadlineMs: 8000, now: () => Date.now() };
export type PlacesOptions = typeof DEFAULT_PLACES_OPTIONS;

const DAY = 86400;
const QUOTA_KEY = "places:v1:quota";
const MODES: Record<string, string> = { walk: "Walking", drive: "Automobile", transit: "Transit" };
const TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;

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
  key: Promise<string>;
  /** The Apple path and query. */
  path: string;
  map(body: unknown): unknown;
}

const coord6 = (c: Coordinate) => `${round(c.lat, 6)},${round(c.lng, 6)}`;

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
        service: "places", path: `/v1/searchAutocomplete?${params}`,
        key: cacheKey("places:v1:ac:", [lang, q.toLowerCase(), near1 ? [near1.lat, near1.lng] : null]),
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
      let identity: string;
      if (hasQ) {
        const q = query(body.q);
        if (!q) return invalid();
        path = `/v1/search?${new URLSearchParams({ q, lang })}`;
        identity = q.toLowerCase();
      } else {
        path = completionPath(body.completion, lang);
        identity = String(body.completion);
      }
      if (!path) return invalid();
      return {
        service: "places", path, key: cacheKey("places:v1:geo:", [lang, identity]),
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
        origin: coord6(from), destinations: destinations.map(coord6).join("|"), transportType: transport,
      });
      if (depart) params.set("departureDate", depart);
      return {
        service: "eta", path: `/v1/etas?${params}`,
        key: cacheKey("places:v1:eta:", [body.mode, coord6(from), destinations.map(coord6), hour]),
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
  options: PlacesOptions = DEFAULT_PLACES_OPTIONS) {
  const l1 = new MemoryCache();
  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;

    // Without Apple's secrets nothing is read, reserved or fetched.
    if (config === null) {
      return unavailable("maps_unconfigured", "Place search isn't available yet.", 21600);
    }

    // Validate before reserving: a bad request costs nothing and touches no network.
    const body = await readObject(req, 4096);
    if (body instanceof Response) return body;
    const now = options.now();
    const call = plan(body, now);
    if (call instanceof Response) return call;

    const limited = await reserveCall(store, user.id, call.service);
    if (limited) return limited;

    const key = await call.key;
    const quota = l1.get(QUOTA_KEY, now);
    if (quota !== undefined) return unavailable("maps_unavailable", "Place search is busy. Try again later.", quotaRemaining(quota, now));
    const local = l1.get(key, now);
    if (local !== undefined && local !== null) return json(local);
    try {
      const stored = await store.cacheGet([key, QUOTA_KEY]);
      if (Object.hasOwn(stored, QUOTA_KEY)) {
        return unavailable("maps_unavailable", "Place search is busy. Try again later.", quotaRemaining(stored[QUOTA_KEY], now));
      }
      const hit = stored[key];
      if (hit !== undefined && hit !== null) {
        l1.set(key, hit, DAY, now);
        return json(hit);
      }
    } catch {
      console.error("Places cache read failed");
    }

    const signal = AbortSignal.timeout(options.deadlineMs);
    let reply: unknown;
    try {
      reply = call.map(await mapsJson(fetcher, config, call.path, now, signal, retryAfterSeconds));
    } catch (error) {
      if (error instanceof MapsError) {
        if (error.kind === "refused") return unavailable("maps_unconfigured", "Place search isn't available yet.", 3600);
        if (error.kind === "quota") {
          l1.set(QUOTA_KEY, { until: now + error.retryAfter * 1000 }, error.retryAfter, now);
          await store.cachePut([{ key: QUOTA_KEY, value: { until: now + error.retryAfter * 1000 }, ttl: error.retryAfter }])
            .catch(() => console.error("Places cache write failed"));
          return unavailable("maps_unavailable", "Place search is busy. Try again later.", error.retryAfter);
        }
        console.error("Places upstream failed");
        return fail(502, "upstream_failed", "Place search failed.");
      }
      if (signal.aborted) return fail(504, "timeout", "Place search took too long.");
      console.error("Places upstream failed");
      return fail(502, "upstream_failed", "Place search failed.");
    }

    l1.set(key, reply, DAY, now);
    await store.cachePut([{ key, value: reply, ttl: DAY }]).catch(() => console.error("Places cache write failed"));
    return json(reply);
  });
}
