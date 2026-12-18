/** The trip planner's Apple Maps calls (design §6, AI trips plan B5b): place searches near a stop and route matrices,
 *  on the `trip-ai` service's own budget (clearlist_reserve_apple_call: 60 calls a minute, 120 an hour and 240 a day
 *  per account, from the shared Maps budget), reserved before every call, so a generation never spends the account's
 *  own places and eta limits. A cache hit is no call and reserves nothing. Searches are cached for a day in the shared,
 *  user-free table under places' geocode prefix (an HMAC of the query, the language and the point searched near);
 *  routes only in this isolate's memory, as places' ETAs (coordinates never reach the table). Apple's 429 and a
 *  refused key pause every Maps caller through the breakers places uses, and a pause written by places stops these
 *  calls too.
 *
 *  A session is one generation's or one decision's allowance: at most [cap] calls, until its deadline. Nothing here
 *  throws for Apple trouble: once a session can't ask any more (its cap, the account's or the product's budget, a
 *  breaker, its deadline, no Maps secrets) it answers what it knows, and the caller treats the rest as unknown. Apple's
 *  data is plain data: it is cleaned, stored on drafts and never sent to the model. Never logs a query, a place, a
 *  coordinate or Apple's reply. */

import {
  AppleCache, AppleError, type AppleStore, type CacheKeyer, MemoryCache, pause, pausedFor, REFUSED_TTL, retryAfterSeconds, round,
} from "../_shared/apple.ts";
import { isObject } from "../_shared/json.ts";
import { MAPS_QUOTA_KEY, MAPS_REFUSED_KEY, type MapsConfig, mapsJson, toEta, toPlace } from "../places/maps.ts";
import { APPLE_CALL_TIMEOUT_MS, APPLE_PARALLEL, SEARCH_LANG, SEARCH_RESULTS } from "./limits.ts";
import { plain } from "./sanitize.ts";
import { type LatLng, type RouteTable, routeKey } from "./schedule.ts";
import type { DraftPlace, TravelMode } from "./types.ts";
import { zoneName } from "./validate.ts";

export interface AppleDeps {
  fetcher: typeof fetch;
  /** The Maps secrets; null when they aren't all set (then nothing is asked). */
  config: MapsConfig | null;
  /** The `trip-ai` reservations and the shared cache table. */
  store: AppleStore;
  cacheKey: CacheKeyer;
  now: () => number;
}

/** A route to ask for. */
export interface LegAsk {
  mode: TravelMode;
  from: LatLng;
  to: LatLng;
}

/** Why a session stopped asking Apple. */
export type StopReason = "cap" | "budget" | "quota" | "refused" | "deadline" | "unconfigured";

/** The search's key prefix (places' geocode: the same value shape, `{results: [toPlace…]}`; the parts differ, so the
 *  keys never meet) and its life; routes' memory-only prefix and life. */
const SEARCH_PREFIX = "places:v1:geo:";
const SEARCH_TTL = 86_400;
const ROUTE_PREFIX = "trip-ai:v1:eta:";
const ROUTE_TTL = 600;
/** Apple takes at most this many destinations in one ETA request. */
export const DESTINATIONS_PER_CALL = 10;
/** routes() looks at no more than this many legs per destination its session could ever pay for (one per mode). */
const LEGS_PER_DESTINATION = 3;
const TRANSPORT_TYPE: Record<TravelMode, string> = { walk: "Walking", drive: "Automobile", transit: "Transit" };
const MAPS_ID = /^[!-~]{1,200}$/;

const coord = (p: LatLng, places: number) => `${round(p.lat, places)},${round(p.lng, places)}`;

/** The places Apple found, from a search's reply or the cache (re-checked either way: the table is shared), as draft
 *  places: names and addresses cleaned to plain text, a time zone only when it is a real name, an Apple id only when
 *  it is one. Null when the value isn't a search's. */
export function foundPlaces(value: unknown): DraftPlace[] | null {
  if (!isObject(value) || !Array.isArray(value.results)) return null;
  const out: DraftPlace[] = [];
  for (const r of value.results.slice(0, SEARCH_RESULTS)) {
    if (!isObject(r)) continue;
    const name = plain(r.name, 200);
    const { lat, lng } = r;
    if (!name || typeof lat !== "number" || typeof lng !== "number" || !Number.isFinite(lat) || !Number.isFinite(lng)
      || Math.abs(lat) > 90 || Math.abs(lng) > 180) continue;
    out.push({ name, address: plain(r.address, 500), lat, lng, tz: zoneName(r.tz) ? r.tz : null,
      mapsId: typeof r.mapsID === "string" && MAPS_ID.test(r.mapsID) ? r.mapsID : null });
  }
  return out;
}

/** A child signal of [parent] that also aborts after [ms]; done() clears the timer and the listener. */
function linked(parent: AbortSignal, ms: number): { signal: AbortSignal; done(): void } {
  const controller = new AbortController();
  const onAbort = () => controller.abort(parent.reason);
  const timer = setTimeout(() => controller.abort(new DOMException("Apple took too long", "TimeoutError")), ms);
  if (parent.aborted) controller.abort(parent.reason); else parent.addEventListener("abort", onAbort, { once: true });
  return { signal: controller.signal, done: () => { clearTimeout(timer); parent.removeEventListener("abort", onAbort); } };
}

/** One generation's or decision's Apple allowance. */
export class AppleSession {
  /** Apple calls made (cache hits and the token exchange aren't). */
  calls = 0;
  /** Set once the session can't ask any more. */
  stopped: StopReason | null = null;
  private deps: AppleDeps;
  private cache: AppleCache;
  private actor: string;
  private cap: number;
  private link: { signal: AbortSignal; done(): void };
  private breakersRead = false;
  private paused = false;
  /** Routes asked of Apple in this session (answered or not), by routeKey: never asked twice. */
  private tried = new Set<string>();

  constructor(deps: AppleDeps, cache: AppleCache, actor: string, cap: number, signal: AbortSignal, ms: number) {
    this.deps = deps;
    this.cache = cache;
    this.actor = actor;
    this.cap = cap;
    this.link = linked(signal, ms);
  }

  /** Ends the session's timer. */
  close(): void {
    this.link.done();
  }

  /** Whether [leg] was asked of Apple in this session. */
  asked(leg: LegAsk): boolean {
    return this.tried.has(routeKey(leg.mode, leg.from, leg.to));
  }

  /** Reads the breakers once: a pause stops the session. */
  private breakers(found: Map<string, unknown>): void {
    this.breakersRead = true;
    const now = this.deps.now();
    if (pausedFor(found.get(MAPS_REFUSED_KEY), now) !== null) this.stopped ??= "refused";
    else if (pausedFor(found.get(MAPS_QUOTA_KEY), now) !== null) this.stopped ??= "quota";
  }

  /** How many of [n] calls may go now (0 once stopped): within the cap and the deadline, after the breakers, reserved
   *  in one go (a refusal, or a reservation that fails, stops the session). */
  private async allow(n: number): Promise<number> {
    if (this.stopped) return 0;
    if (!this.deps.config) { this.stopped = "unconfigured"; return 0; }
    if (this.link.signal.aborted) { this.stopped = "deadline"; return 0; }
    const k = Math.min(n, this.cap - this.calls);
    if (k <= 0) { this.stopped = "cap"; return 0; }
    if (!this.breakersRead) {
      this.breakers(await this.cache.get([MAPS_QUOTA_KEY, MAPS_REFUSED_KEY], this.deps.now()));
      if (this.stopped) return 0;
    }
    try {
      const q = await this.deps.store.reserve(this.actor, "trip-ai", k);
      if (!q.allowed) { this.stopped = "budget"; return 0; }
    } catch {
      console.error("Trip AI Apple reservation failed");
      this.stopped = "budget";
      return 0;
    }
    if (this.link.signal.aborted) { this.stopped = "deadline"; return 0; }
    return k;
  }

  /** One reserved Apple call: its JSON, or undefined when it failed (a 429 or a refused key also pauses every Maps
   *  caller and stops the session). */
  private async call(path: string): Promise<unknown> {
    this.calls++;
    const now = this.deps.now();
    const t = linked(this.link.signal, APPLE_CALL_TIMEOUT_MS);
    try {
      return await mapsJson(this.deps.fetcher, this.deps.config!, path, now, t.signal, retryAfterSeconds);
    } catch (e) {
      if (e instanceof AppleError && (e.kind === "refused" || e.kind === "quota")) {
        this.stopped = e.kind;
        if (!this.paused) {
          this.paused = true;
          await pause(this.cache, e.kind === "refused" ? MAPS_REFUSED_KEY : MAPS_QUOTA_KEY, e.kind === "refused" ? REFUSED_TTL : e.retryAfter, now);
        }
      } else if (this.link.signal.aborted) {
        this.stopped ??= "deadline";
      } else {
        console.error("Trip AI Apple call failed");
      }
      return undefined;
    } finally {
      t.done();
    }
  }

  /** Searches Apple for each of [asks] (null: nothing to search) near its point, in order: the places found (Apple's
   *  order, at most SEARCH_RESULTS), or null when it couldn't be asked. One cache read for every ask, then Apple for the
   *  misses, at most APPLE_PARALLEL at a time, and one cache write. */
  async search(asks: ({ query: string; near: LatLng } | null)[]): Promise<(DraftPlace[] | null)[]> {
    const now = this.deps.now();
    const keys = await Promise.all(asks.map(a => a ? this.deps.cacheKey(SEARCH_PREFIX,
      ["q", SEARCH_LANG, a.query.toLowerCase(), [round(a.near.lat, 2), round(a.near.lng, 2)]]) : null));
    const unique = [...new Set(keys.filter((k): k is string => k !== null))];
    const found = await this.cache.get([...unique, MAPS_QUOTA_KEY, MAPS_REFUSED_KEY], now);
    this.breakers(found);
    const byKey = new Map<string, DraftPlace[]>();
    for (const k of unique) {
      const places = foundPlaces(found.get(k));
      if (places) byKey.set(k, places);
    }
    const misses = unique.filter(k => !byKey.has(k));
    const puts: { key: string; value: unknown; ttl: number }[] = [];
    for (let i = 0; i < misses.length;) {
      const k = await this.allow(Math.min(APPLE_PARALLEL, misses.length - i));
      if (!k) break;
      const wave = misses.slice(i, i + k);
      i += k;
      await Promise.all(wave.map(async key => {
        const a = asks[keys.indexOf(key)]!;
        const params = new URLSearchParams({ q: a.query, searchLocation: coord(a.near, 2), lang: SEARCH_LANG });
        const reply = await this.call(`/v1/search?${params}`);
        if (reply === undefined) return;
        const results = isObject(reply) && Array.isArray(reply.results) ? reply.results : [];
        const value = { results: results.map(toPlace).filter(Boolean).slice(0, SEARCH_RESULTS) };
        byKey.set(key, foundPlaces(value) ?? []);
        puts.push({ key, value, ttl: SEARCH_TTL });
      }));
    }
    await this.cache.put(puts, now);
    return keys.map(k => k === null ? null : byKey.get(k) ?? null);
  }

  /** Routes [legs] (most useful first), each once: Apple's ETA matrices, one origin and mode with up to ten
   *  destinations a call, in the order each call's first leg appears, at most APPLE_PARALLEL at a time. The table of
   *  the legs known: minutes (rounded up), or null where Apple has no route; a leg Apple wasn't asked or didn't answer
   *  is absent. Memory first; what Apple answers is remembered in memory only.
   *
   *  Linear and bounded (F1 review M2): legs are deduplicated with a set; only the calls the session can still make
   *  are planned, before any is made (a leg that would need one more is left out); and no more legs are looked at than
   *  three for each destination the session could ever pay for, so a long list costs no more work than its calls. */
  async routes(legs: LegAsk[]): Promise<RouteTable> {
    const table: RouteTable = {};
    const budget = this.stopped ? 0 : Math.max(0, this.cap - this.calls);
    const most = this.cap * DESTINATIONS_PER_CALL * LEGS_PER_DESTINATION;
    const seen = new Set<string>();
    // Calls: one per origin and mode, filled with that origin's later legs, in first-appearance order.
    const calls: { mode: TravelMode; from: LatLng; legs: (LegAsk & { key: string })[] }[] = [];
    const open = new Map<string, typeof calls[number]>();
    for (const l of legs.length > most ? legs.slice(0, most) : legs) {
      const key = routeKey(l.mode, l.from, l.to);
      if (seen.has(key)) continue;
      seen.add(key);
      const hit = this.cache.peek(ROUTE_PREFIX + key, this.deps.now());
      if (hit === null || (typeof hit === "number" && Number.isFinite(hit) && hit >= 0)) { table[key] = hit; continue; }
      if (this.tried.has(key)) continue;
      const group = `${l.mode}:${coord(l.from, 4)}`;
      let c = open.get(group);
      if (!c || c.legs.length >= DESTINATIONS_PER_CALL) {
        if (calls.length >= budget) continue;
        c = { mode: l.mode, from: l.from, legs: [] };
        calls.push(c);
        open.set(group, c);
      }
      c.legs.push({ ...l, key });
    }
    for (let i = 0; i < calls.length;) {
      const k = await this.allow(Math.min(APPLE_PARALLEL, calls.length - i));
      if (!k) break;
      const wave = calls.slice(i, i + k);
      i += k;
      const puts: { key: string; value: unknown; ttl: number }[] = [];
      await Promise.all(wave.map(async c => {
        for (const l of c.legs) this.tried.add(l.key);
        const to = c.legs.map(l => ({ lat: round(l.to.lat, 4), lng: round(l.to.lng, 4) }));
        const params = new URLSearchParams({ origin: coord(c.from, 4), destinations: to.map(p => `${p.lat},${p.lng}`).join("|"),
          transportType: TRANSPORT_TYPE[c.mode] });
        const reply = await this.call(`/v1/etas?${params}`);
        if (reply === undefined) return;
        toEta(reply, to).forEach((eta, j) => {
          const minutes = eta ? Math.ceil(eta.seconds / 60) : null;
          table[c.legs[j].key] = minutes;
          puts.push({ key: ROUTE_PREFIX + c.legs[j].key, value: minutes, ttl: ROUTE_TTL });
        });
      }));
      await this.cache.put(puts, this.deps.now(), true);
    }
    return table;
  }
}

/** The trip-ai function's Apple: one shared cache in front of the table (and the routes' memory) for every session
 *  of this isolate, generations and decisions alike. */
export interface TripAIMaps {
  now: () => number;
  /** A session for [actor]: at most [cap] calls, stopping when [signal] aborts or after [ms]. Close it when done. */
  session(actor: string, cap: number, signal: AbortSignal, ms: number): AppleSession;
}

export function tripAIMaps(deps: AppleDeps): TripAIMaps {
  const cache = new AppleCache(deps.store, "Trip AI places");
  // A run's searches and routes, and the decisions after it, fit in memory together.
  cache.l1 = new MemoryCache(2_000);
  return { now: deps.now, session: (actor, cap, signal, ms) => new AppleSession(deps, cache, actor, cap, signal, ms) };
}
