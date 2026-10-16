/**
 * parse-receipt — Supabase Edge Function
 * =======================================
 * Accepts a receipt image (base64) + a Supabase user JWT, validates the user,
 * reserves one AI scan (30 free per calendar month, UTC; then one purchased
 * scan credit), then calls Claude Vision directly (image-based, not OCR text).
 * Falls back to OCR text if imageBase64 is not provided (backwards compat).
 * Every failure gives back what was reserved. Handler: ./handler.ts.
 *
 * The Anthropic API key is a server secret (`supabase secrets set
 * ANTHROPIC_API_KEY=...`). It NEVER touches the client app binary.
 *
 * REQUEST  (POST /functions/v1/parse-receipt)
 *   Authorization: Bearer <supabase_jwt>
 *   { "imageBase64": "<base64 JPEG>", "ocrText": "optional OCR text" }
 *   or { "ocrText": "TESCO\n26/03/2026\nGreek Yogurt 500g  £1.50\n..." }
 *
 * RESPONSE 200
 *   { "receipt": { ... },
 *     "scansUsedToday": <AI scans this month>, "scansRemaining": <free + credits>,
 *     "freeScansRemaining": 29, "freeScansPerMonth": 30, "scanCredits": 0,
 *     "resetsAt": "2026-11-01T00:00:00Z" }
 *
 * ERRORS
 *   401 missing or invalid JWT
 *   402 no free scans or credits left: { error, code: "scan_limit",
 *       freeScansRemaining: 0, scanCredits: 0, freeScansPerMonth: 30, resetsAt }
 *   403 account unavailable (deletion pending or deleted)
 *   413/422 invalid request (before any reservation)
 *   422 Claude declined to read the receipt (refunded)
 *   429 20 failed attempts in a rolling 24 h
 *   502/504 Anthropic error or unusable reply (refunded)
 *   500 unexpected internal error
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { createReceiptHandler, supabaseReceiptStore } from "./handler.ts";

const client = createClient(Deno.env.get("SUPABASE_URL") ?? "", Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "", {
  auth: { persistSession: false, autoRefreshToken: false },
});

Deno.serve(createReceiptHandler(supabaseReceiptStore({
  getUser: jwt => client.auth.getUser(jwt),
  rpc: (fn, args) => client.rpc(fn, args),
}), { anthropicKey: Deno.env.get("ANTHROPIC_API_KEY") ?? "" }));
