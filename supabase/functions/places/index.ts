/**
 * places — Supabase Edge Function
 * ================================
 * Place search for the Android app (the iPhone uses MapKit on the device): autocomplete, geocode and travel
 * ETAs, answered from the Apple Maps Server API. Every validated request is rate limited per account, in Apple
 * calls with a cache hit counting one (clearlist_reserve_apple_call: places 30 a minute / 240 an hour / 1000 a day,
 * eta 20 / 120 / 600), and Apple calls also spend a global Maps budget of 20,000 a UTC day (80% of Apple's
 * quota). Autocomplete and geocode answers are cached 24 h in a shared, user-free table (clearlist_apple_cache_*),
 * keyed by an HMAC of the request; eta answers stay in the isolate's memory only. Cache hits are served while
 * Apple is paused (its 429: 60-900 s, else 120 s; a refused key: 10 min). Never logs a query, coordinate or token.
 * Handler: ./handler.ts. Apple auth (ES256 auth JWT exchanged for a cached access token) and mappers: ./maps.ts.
 *
 * Secrets: APPLE_TEAM_ID, MAPS_KEY_ID, MAPS_PRIVATE_KEY (the .p8 PEM). Until all are set every request answers
 * 503 maps_unconfigured without reading the body. CACHE_KEY_SECRET is optional: the cache keys' HMAC secret,
 * otherwise derived from SUPABASE_SERVICE_ROLE_KEY (HKDF-SHA-256); changing it only empties the cache.
 *
 * REQUEST  (POST /functions/v1/places, body at most 4096 bytes, `lang` optional on every op)
 *   Authorization: Bearer <supabase_jwt>
 *   { "op": "autocomplete", "q": "sagrada fam", "near": { "lat": 41.4, "lng": 2.17 }, "lang": "en-GB" }
 *   { "op": "geocode", "q": "BCN Airport, Terminal 1" }   or   { "op": "geocode", "completion": "/v1/search?…" }
 *   { "op": "eta", "from": { "lat", "lng" }, "to": [ { "lat", "lng" } ], "mode": "walk" | "drive" | "transit",
 *     "departAt": "2026-11-21T09:30:00Z" }
 *
 * RESPONSE 200
 *   autocomplete { "results": [ { "title", "subtitle"?, "completion", "place"?: { "name", "address"?, "lat", "lng", "tz" } } ] }
 *   geocode      { "results": [ { "name", "address"?, "lat", "lng", "mapsID"?, "tz" } ] }
 *   eta          { "etas": [ { "seconds", "meters" } | null ] }
 *
 * ERRORS  { error, code } (401 is { error } only; 429 and 503 add retryAfter and a Retry-After header)
 *   400/413 invalid_body / body_too_large    422 invalid_request (no rate-limit cost)
 *   403 account_unavailable                  429 rate_limited
 *   503 maps_unconfigured (also a refused key) / maps_unavailable (Apple's quota, or the global budget)
 *   502 upstream_failed                      504 timeout
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { cacheKeyer, configured, supabaseAppleStore } from "../_shared/apple.ts";
import { createPlacesHandler, DEFAULT_PLACES_OPTIONS } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";

Deno.serve(createPlacesHandler(
  supabaseAppleStore(serviceAdapter),
  fetch,
  configured({ teamID: env("APPLE_TEAM_ID"), keyID: env("MAPS_KEY_ID"), privateKey: env("MAPS_PRIVATE_KEY") }),
  { ...DEFAULT_PLACES_OPTIONS, cacheKey: cacheKeyer(env("CACHE_KEY_SECRET"), env("SUPABASE_SERVICE_ROLE_KEY")) },
));
