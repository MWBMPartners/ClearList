/**
 * fx — Supabase Edge Function
 * ===========================
 * The ECB's daily euro reference rates, from Frankfurter (https://api.frankfurter.dev/v1/latest, free, no key), for
 * converting bill amounts. Upstream is fetched at most once per daily slot (slots start at 16:00 UTC); the rates are
 * kept 30 days in the shared, user-free cache (clearlist_apple_cache_*, keys fx:v1:*) and served marked stale while
 * the upstream is down (failures pause fetching 15 minutes; its 429 pauses for its Retry-After, 60-900 s). On
 * weekends and holidays the ECB publishes nothing, so `date` stays the last working day. Every validated request
 * counts against a per-account limit (clearlist_reserve_fx_call: 10 a minute / 60 an hour / 300 a day), cache hits
 * included. No secrets. Handler: ./handler.ts. Upstream call and parser: ./frankfurter.ts.
 *
 * REQUEST  POST /functions/v1/fx   Authorization: Bearer <supabase_jwt>   body: {} (at most 256 bytes)
 * RESPONSE 200
 *   { "source": "ECB", "base": "EUR", "date": "2026-11-12", "rates": { "AUD": "1.6246", …, "EUR": "1", … },
 *     "fetchedAt": "2026-11-12T16:03:00Z", "stale": false, "expiresIn": 86123 }
 *   rates: decimal strings (at most six places) of units per 1 EUR. expiresIn: fresh, seconds to the next slot
 *   (300-86400); stale, seconds until fetching resumes (60-900).
 * ERRORS  { error, code } (401 is { error } only; 429 and 503 add retryAfter and a Retry-After header)
 *   400/413 invalid_body / body_too_large   403 account_unavailable   429 rate_limited
 *   503 fx_unavailable (no rates and the upstream is down)   500
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { jwtUser } from "../_shared/auth.ts";
import { reservation, supabaseAppleStore } from "../_shared/apple.ts";
import { createFxHandler, type FxStore } from "./handler.ts";

const cache = supabaseAppleStore(serviceAdapter);
const store: FxStore = {
  user: jwt => jwtUser(serviceAdapter, jwt),
  async reserve(userID) {
    const { data, error } = await serviceAdapter.rpc("clearlist_reserve_fx_call", { p_user: userID });
    if (error) throw new Error("FX reservation failed");
    return reservation(data);
  },
  cacheGet: keys => cache.cacheGet(keys),
  cachePut: entries => cache.cachePut(entries),
};

Deno.serve(createFxHandler(store, fetch));
