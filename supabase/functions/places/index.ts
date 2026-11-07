/**
 * places — Supabase Edge Function
 * ================================
 * Place search for the Android app (the iPhone uses MapKit on the device): autocomplete, geocode and travel
 * ETAs, answered from the Apple Maps Server API. Every validated request is rate limited per account
 * (clearlist_reserve_apple_call: places 240 an hour / 1000 a day, eta 120 / 600) and answers are cached 24 h in
 * a shared, user-free table (clearlist_apple_cache_*), keyed by a SHA-256 of the request. Never logs a query,
 * coordinate or token.
 * Handler: ./handler.ts. Apple auth (ES256 auth JWT exchanged for a cached access token) and mappers: ./maps.ts.
 *
 * Secrets: APPLE_TEAM_ID, MAPS_KEY_ID, MAPS_PRIVATE_KEY (the .p8 PEM). Until all are set every request answers
 * 503 maps_unconfigured without reading the body.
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
 *   503 maps_unconfigured / maps_unavailable (Apple's quota)
 *   502 upstream_failed                      504 timeout
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { configured, supabaseAppleStore } from "../_shared/apple.ts";
import { createPlacesHandler } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";

Deno.serve(createPlacesHandler(
  supabaseAppleStore(serviceAdapter),
  fetch,
  configured({ teamID: env("APPLE_TEAM_ID"), keyID: env("MAPS_KEY_ID"), privateKey: env("MAPS_PRIVATE_KEY") }),
));
