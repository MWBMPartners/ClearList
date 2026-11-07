/**
 * weather — Supabase Edge Function
 * =================================
 * Daily and hourly weather for a list's place and dates, from Apple WeatherKit (REST). Days within the 10-day
 * forecast are forecasts; later days are "typical": the average of the same dates in up to the 3 previous years
 * (WeatherKit history, once per 30 days per place; WEATHERKIT_TYPICAL=off switches it off). Coordinates are rounded
 * to 0.01 degrees before use. Every validated request is rate limited per account (clearlist_reserve_apple_call:
 * weather 120 an hour / 600 a day); forecasts are cached 3 h, typical days 30 days and Apple's attribution 7 days
 * in a shared, user-free table (clearlist_apple_cache_*).
 * Handler: ./handler.ts. WeatherKit token and calls: ./weatherkit.ts. Typical days: ./typical.ts.
 *
 * Secrets: APPLE_TEAM_ID, WEATHERKIT_SERVICE_ID, WEATHERKIT_KEY_ID, WEATHERKIT_PRIVATE_KEY (the .p8 PEM), and
 * optionally WEATHERKIT_TYPICAL ("off" disables typical days). Until the four are set every request answers
 * 503 weather_unconfigured without reading the body.
 *
 * REQUEST  (POST /functions/v1/weather, body at most 2048 bytes)
 *   Authorization: Bearer <supabase_jwt>
 *   { "op": "days", "lat": 41.39, "lng": 2.17, "from": "2026-11-20", "to": "2026-11-23", "tz": "Europe/Madrid", "lang": "en-GB" }
 *   { "op": "hours", "lat": 41.39, "lng": 2.17, "date": "2026-11-20", "tz"?: "…", "lang"?: "…" }   (op may be omitted for days)
 *
 * RESPONSE 200
 *   days  { "tz", "days": [ { "date", "kind": "forecast", "condition", "highC", "lowC", "precipChance", "hours" } |
 *           { "date", "kind": "typical", …, "samples" } ], "attribution": { serviceName, logoLight, logoDark, legalURL },
 *           "expiresIn" }
 *   hours { "tz", "date", "hours": [ { "time", "condition", "tempC", "precipChance", "night" } ], "attribution" }
 *
 * ERRORS  { error, code } (401 is { error } only; 429 and 503 add retryAfter and a Retry-After header)
 *   400/413 invalid_body / body_too_large    422 invalid_request / out_of_range (no rate-limit cost)
 *   403 account_unavailable                  429 rate_limited
 *   503 weather_unconfigured / weather_unavailable (Apple's quota)
 *   502 upstream_failed                      504 timeout
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { configured, supabaseAppleStore } from "../_shared/apple.ts";
import { createWeatherHandler, DEFAULT_WEATHER_OPTIONS } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";

Deno.serve(createWeatherHandler(
  supabaseAppleStore(serviceAdapter),
  fetch,
  configured({
    teamID: env("APPLE_TEAM_ID"), serviceID: env("WEATHERKIT_SERVICE_ID"),
    keyID: env("WEATHERKIT_KEY_ID"), privateKey: env("WEATHERKIT_PRIVATE_KEY"),
  }),
  { ...DEFAULT_WEATHER_OPTIONS, typical: env("WEATHERKIT_TYPICAL") !== "off" },
));
