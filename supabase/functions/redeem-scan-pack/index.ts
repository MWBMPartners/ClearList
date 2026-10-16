/**
 * redeem-scan-pack — Supabase Edge Function
 * ==========================================
 * POST /functions/v1/redeem-scan-pack  (Authorization: Bearer <supabase_jwt>)
 *   { "transactionId": "<StoreKit transaction id as string>" }
 * 200 { creditsAdded, scanCredits, alreadyRedeemed }
 * 400 malformed · 401 not signed in · 403 account unavailable
 * 404 unknown transaction · 409 another account's purchase, wrong bundle or
 * product · 410 refunded/revoked · 502 App Store unreachable
 * 503 { code: "store_unconfigured" } until the App Store secrets are set.
 *
 * Secrets (server only): APPSTORE_ISSUER_ID, APPSTORE_KEY_ID,
 * APPSTORE_PRIVATE_KEY (In-App Purchase .p8), APPSTORE_BUNDLE_ID.
 * Handler: ./handler.ts. Credits per product: public.clearlist_scan_products.
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { createRedeemHandler, supabaseRedeemStore } from "./handler.ts";

const client = createClient(Deno.env.get("SUPABASE_URL") ?? "", Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "", {
  auth: { persistSession: false, autoRefreshToken: false },
});

Deno.serve(createRedeemHandler(supabaseRedeemStore({
  getUser: jwt => client.auth.getUser(jwt),
  rpc: (fn, args) => client.rpc(fn, args),
}), {
  issuerID: Deno.env.get("APPSTORE_ISSUER_ID") ?? "",
  keyID: Deno.env.get("APPSTORE_KEY_ID") ?? "",
  privateKey: Deno.env.get("APPSTORE_PRIVATE_KEY") ?? "",
  bundleID: Deno.env.get("APPSTORE_BUNDLE_ID") ?? "",
}));
