/**
 * trip-page — the anonymous, read-only trip page behind https://clearl1st.mwbm.io/trip#<token>.
 * ============================================================================================
 * The website posts the link's token (from the URL fragment, which browsers never send). The function hashes it
 * (SHA-256 hex) and asks one service-role RPC, clearlist_trip_page, for the trip. verify_jwt is off: the token is
 * the capability and no JWT is read. Never logs the token, its hash, the Origin or an IP; no IP is processed.
 * Kill switch: the secret TRIP_PAGES must be "on" (read per request); otherwise every request answers 404.
 *
 * REQUEST   POST /functions/v1/trip-page, application/json, body at most 512 bytes: {"token":"<43 base64url chars>"}
 * RESPONSE  200 {"v":1,"nodes":[{"depth":1..3,"name","emoji"|null,"place"|null,"tz"|null,"days":["YYYY-MM-DD"],
 *               "plans":[{"day","start"|null,"end"|null,"minutes"|null,"name","place"|null}]}],"truncated":bool}
 *           404 {"code":"not_found"} for every refusal (switch off, bad body or token, unknown/expired/revoked link)
 *           429 {"code":"busy","retryAfter":n} + Retry-After (600 views per link per hour)
 *           503 {"code":"unavailable"} + Retry-After: 30 (a server fault)    405 {"code":"method"}
 * Every reply: Cache-Control: no-store, nosniff, no-referrer, noindex, Vary: Origin. CORS only for TRIP_PAGE_ORIGINS
 * (comma separated, default https://clearl1st.mwbm.io); OPTIONS answers 204.
 */

import { serviceClient } from "../_shared/supabase.ts";
import { createTripPageHandler } from "./handler.ts";

Deno.serve(createTripPageHandler(
  {
    page: async hash => {
      const { data, error } = await serviceClient.rpc("clearlist_trip_page", { p_token_hash: hash });
      if (error) throw new Error("rpc");
      return data;
    },
  },
  {
    enabled: () => Deno.env.get("TRIP_PAGES") === "on",
    origins: () => (Deno.env.get("TRIP_PAGE_ORIGINS") ?? "https://clearl1st.mwbm.io").split(",").map(s => s.trim()).filter(Boolean),
  },
));
