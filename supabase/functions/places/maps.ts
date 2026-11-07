/** Apple Maps Server API: access tokens, calls, and the mappers from Apple's replies to ours. */

import { signES256 } from "../_shared/jwt.ts";
import { BREAKER_DEFAULT, round } from "../_shared/apple.ts";
import { timeZoneAt } from "../_shared/timezone.ts";

export interface MapsConfig {
  teamID: string;
  keyID: string;
  /** The .p8 key's PEM, with real or literal "\n" line breaks. */
  privateKey: string;
}

export const MAPS_HOST = "https://maps-api.apple.com";

/** Why a Maps call failed: the key was refused, Apple's quota is spent, or anything else. */
export class MapsError extends Error {
  kind: "refused" | "quota" | "failed";
  retryAfter: number;
  constructor(kind: "refused" | "quota" | "failed", retryAfter = BREAKER_DEFAULT) {
    super(`Apple Maps ${kind}`);
    this.kind = kind;
    this.retryAfter = retryAfter;
  }
}

let cached: { key: string; accessToken: string; expiresAt: number } | null = null;
let inflight: { key: string; promise: Promise<string> } | null = null;

/** The token exchange's own deadline: it is shared, so no one caller's deadline may cut it short. */
const EXCHANGE_TIMEOUT_MS = 8000;

/** Tests only: forget the cached access token. */
export function resetMapsToken(): void {
  cached = null;
  inflight = null;
}

async function exchange(fetcher: typeof fetch, config: MapsConfig, now: number, retryAfter: (res: Response) => number): Promise<string> {
  const seconds = Math.floor(now / 1000);
  const jwt = await signES256(
    { alg: "ES256", kid: config.keyID, typ: "JWT" },
    { iss: config.teamID, iat: seconds, exp: seconds + 300, scope: "server_api" },
    config.privateKey,
  );
  const res = await fetcher(`${MAPS_HOST}/v1/token`, {
    headers: { Authorization: `Bearer ${jwt}` }, signal: AbortSignal.timeout(EXCHANGE_TIMEOUT_MS),
  });
  if (res.status === 401 || res.status === 403) {
    await res.body?.cancel();
    console.error("Apple Maps refused the key");
    throw new MapsError("refused");
  }
  if (res.status === 429) {
    const seconds = retryAfter(res);
    await res.body?.cancel();
    throw new MapsError("quota", seconds);
  }
  if (!res.ok) {
    await res.body?.cancel();
    throw new MapsError("failed");
  }
  const body = await res.json().catch(() => null) as { accessToken?: unknown; expiresInSeconds?: unknown } | null;
  if (typeof body?.accessToken !== "string" || !body.accessToken) throw new MapsError("failed");
  const lifetime = typeof body.expiresInSeconds === "number" && body.expiresInSeconds > 0 ? body.expiresInSeconds : 1800;
  cached = { key: `${config.teamID}:${config.keyID}`, accessToken: body.accessToken, expiresAt: now + lifetime * 1000 };
  return body.accessToken;
}

/** [promise], or [signal]'s reason as soon as it aborts: each caller of a shared exchange keeps its own deadline. */
function within<T>(promise: Promise<T>, signal: AbortSignal): Promise<T> {
  if (signal.aborted) return Promise.reject(signal.reason);
  return new Promise<T>((resolve, reject) => {
    const abort = () => reject(signal.reason);
    signal.addEventListener("abort", abort, { once: true });
    promise.then(
      value => { signal.removeEventListener("abort", abort); resolve(value); },
      error => { signal.removeEventListener("abort", abort); reject(error); },
    );
  });
}

/** The Maps access token: cached until two minutes before Apple's expiry; concurrent callers share one exchange,
 *  each within its own [signal]. */
export async function mapsAccessToken(fetcher: typeof fetch, config: MapsConfig, now: number, signal: AbortSignal,
  retryAfter: (res: Response) => number, fresh = false): Promise<string> {
  const key = `${config.teamID}:${config.keyID}`;
  if (!fresh && cached && cached.key === key && now < cached.expiresAt - 120_000) return cached.accessToken;
  if (!fresh && inflight && inflight.key === key) return within(inflight.promise, signal);
  const promise = exchange(fetcher, config, now, retryAfter).finally(() => {
    if (inflight?.promise === promise) inflight = null;
  });
  inflight = { key, promise };
  return within(promise, signal);
}

/** GET [pathAndQuery] on the Maps API. */
export function mapsGet(fetcher: typeof fetch, token: string, pathAndQuery: string, signal: AbortSignal): Promise<Response> {
  return fetcher(`${MAPS_HOST}${pathAndQuery}`, { headers: { Authorization: `Bearer ${token}` }, signal });
}

/** Forgets [token] unless another request has already replaced it. */
function drop(token: string): void {
  if (cached?.accessToken === token) cached = null;
}

/** A Maps call's JSON. A 401 with a cached token re-exchanges and retries once. Throws [MapsError]. */
export async function mapsJson(fetcher: typeof fetch, config: MapsConfig, pathAndQuery: string, now: number,
  signal: AbortSignal, retryAfter: (res: Response) => number): Promise<unknown> {
  const wasCached = cached !== null && cached.key === `${config.teamID}:${config.keyID}` && now < cached.expiresAt - 120_000;
  let token = await mapsAccessToken(fetcher, config, now, signal, retryAfter);
  let res = await mapsGet(fetcher, token, pathAndQuery, signal);
  if (res.status === 401) {
    await res.body?.cancel();
    drop(token);
    if (!wasCached) {
      console.error("Apple Maps refused the key");
      throw new MapsError("refused");
    }
    token = await mapsAccessToken(fetcher, config, now, signal, retryAfter, true);
    res = await mapsGet(fetcher, token, pathAndQuery, signal);
    if (res.status === 401) {
      await res.body?.cancel();
      drop(token);
      console.error("Apple Maps refused the key");
      throw new MapsError("refused");
    }
  }
  if (res.status === 429) {
    const seconds = retryAfter(res);
    await res.body?.cancel();
    throw new MapsError("quota", seconds);
  }
  if (res.status === 403) {
    await res.body?.cancel();
    console.error("Apple Maps refused the key");
    throw new MapsError("refused");
  }
  if (!res.ok) {
    await res.body?.cancel();
    throw new MapsError("failed");
  }
  try {
    return await res.json();
  } catch {
    throw new MapsError("failed");
  }
}

// ── Mappers ─────────────────────────────────────────────────────────────────

export interface MapsPlace {
  name: string;
  address?: string;
  lat: number;
  lng: number;
  tz: string;
}

const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);
const cut = (s: string, n: number) => Array.from(s).slice(0, n).join("");

function coordinate(lat: unknown, lng: unknown): { lat: number; lng: number } | null {
  if (typeof lat !== "number" || typeof lng !== "number" || !Number.isFinite(lat) || !Number.isFinite(lng)) return null;
  if (lat < -90 || lat > 90 || lng < -180 || lng > 180) return null;
  return { lat: round(lat, 6), lng: round(lng, 6) };
}

/** A name or address line, trimmed with its inner line breaks folded; "" when nothing is left. */
const line = (v: unknown) => typeof v === "string" ? v.trim() : "";

function name200(name: string): string | null {
  const trimmed = name.trim();
  return trimmed ? cut(trimmed, 200) : null;
}

function address500(parts: string[]): string | undefined {
  const lines = parts.flatMap(p => p.split(/[\r\n]+/)).map(p => p.trim()).filter(Boolean);
  const joined = cut(lines.join(", "), 500);
  return joined || undefined;
}

/** One autocomplete suggestion, or null when it has no usable completion. SMOKE TEST: the location keys
 *  (`location.latitude`/`longitude` vs `lat`/`lng`) are unconfirmed, so both are read. */
export function toSuggestion(result: unknown): Record<string, unknown> | null {
  if (!isObject(result)) return null;
  const lines = Array.isArray(result.displayLines) ? result.displayLines.map(line).filter(Boolean) : [];
  const completion = result.completionUrl;
  if (!lines.length || typeof completion !== "string" || completion.length > 2000) return null;
  let url: URL;
  try {
    url = new URL(completion, MAPS_HOST);
  } catch {
    return null;
  }
  if (url.origin !== MAPS_HOST || url.pathname !== "/v1/search" || completion.includes("#")) return null;
  const title = name200(lines[0]);
  if (!title) return null;
  const subtitle = address500(lines.slice(1));
  const out: Record<string, unknown> = { title };
  if (subtitle) out.subtitle = subtitle;
  out.completion = completion;
  const loc = isObject(result.location) ? result.location : null;
  const at = loc ? coordinate(loc.lat ?? loc.latitude, loc.lng ?? loc.lon ?? loc.longitude) : null;
  if (at) {
    const place: Record<string, unknown> = { name: title };
    if (subtitle) place.address = subtitle;
    out.place = { ...place, lat: at.lat, lng: at.lng, tz: timeZoneAt(at.lat, at.lng) };
  }
  return out;
}

/** One geocoded place from Apple's /v1/search, or null when it lacks a name or a valid coordinate. */
export function toPlace(result: unknown): Record<string, unknown> | null {
  if (!isObject(result)) return null;
  const coord = isObject(result.coordinate) ? result.coordinate : null;
  const at = coord ? coordinate(coord.latitude, coord.longitude) : null;
  if (!at) return null;
  const addressLines = Array.isArray(result.formattedAddressLines) ? result.formattedAddressLines.map(line).filter(Boolean) : [];
  const name = name200(line(result.name) || addressLines[0] || "");
  if (!name) return null;
  const rest = addressLines[0] === name || addressLines[0] === line(result.name) ? addressLines.slice(1) : addressLines;
  const out: Record<string, unknown> = { name };
  const address = address500(rest);
  if (address) out.address = address;
  out.lat = at.lat;
  out.lng = at.lng;
  const id = result.id;
  if (typeof id === "string" && /^[!-~]{1,200}$/.test(id)) out.mapsID = id;
  out.tz = timeZoneAt(at.lat, at.lng);
  return out;
}

/** The ETAs in the order of [to]. Apple's entries are matched to destinations by their echoed coordinate (6 dp);
 *  if none matches and the counts are equal, by index. SMOKE TEST: the coordinate echo and transit ETAs. */
export function toEta(body: unknown, to: { lat: number; lng: number }[]): ({ seconds: number; meters: number } | null)[] {
  const entries = isObject(body) && Array.isArray(body.etas) ? body.etas : [];
  const eta = (e: unknown) => {
    if (!isObject(e)) return null;
    const seconds = [e.expectedTravelTimeSeconds, e.staticTravelTimeSeconds].find(v => typeof v === "number" && Number.isFinite(v) && v >= 0);
    const meters = e.distanceMeters;
    if (typeof seconds !== "number" || typeof meters !== "number" || !Number.isFinite(meters) || meters < 0) return null;
    return { seconds: Math.round(seconds), meters: Math.round(meters) };
  };
  const echoed = entries.map(e => {
    const d = isObject(e) && isObject(e.destination) ? e.destination : null;
    return d ? coordinate(d.latitude, d.longitude) : null;
  });
  const used = new Set<number>();
  const matched = to.map(t => {
    const at = echoed.findIndex((c, i) => !used.has(i) && c !== null && c.lat === round(t.lat, 6) && c.lng === round(t.lng, 6));
    if (at >= 0) used.add(at);
    return at;
  });
  if (matched.every(i => i < 0) && entries.length === to.length) return entries.map(eta);
  return matched.map(i => i < 0 ? null : eta(entries[i]));
}
