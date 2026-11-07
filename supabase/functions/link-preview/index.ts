/**
 * link-preview — Supabase Edge Function
 * ======================================
 * Fetches a web page for a link on an item and returns its title, picture, price and favicon, so the apps can show
 * a preview card. The server fetches it (the page may be slow, huge or hostile), so every request is rate limited
 * per account (60 an hour, 300 a day: clearlist_reserve_link_preview) and the fetch is SSRF-guarded: https only,
 * port 443, DNS answers vetted before connecting (any private address refuses the name), the connection made to the
 * vetted address, every redirect vetted again, 8 s deadline, 5 MiB cap on the decompressed page.
 * Handler: ./handler.ts. Fetcher and HTTP reader: ./fetch.ts. Only ./deno-net.ts touches Deno's network APIs.
 *
 * REQUEST  (POST /functions/v1/link-preview)
 *   Authorization: Bearer <supabase_jwt>
 *   { "url": "https://www.example.com/p/123", "language": "en-GB" }   (language optional)
 *
 * RESPONSE 200
 *   { "title": "…", "imageURL"?: "https://…", "price"?: { "amountMinor": 23900, "currency": "GBP" },
 *     "icon"?: { "mimeType": "image/png", "base64": "…" } }
 *
 * ERRORS  { error, code } (401 is { error } only; 429 adds retryAfter and a Retry-After header)
 *   400/413 invalid_body / body_too_large    422 invalid_url (no rate-limit cost)
 *   403 account_unavailable                  429 rate_limited
 *   502 fetch_failed (also any blocked address, so names can't be probed)
 *   504 timeout                              422 not_html / too_large / no_preview
 *   500 unexpected internal error
 */

import { serviceAdapter } from "../_shared/supabase.ts";
import { createLinkPreviewHandler, supabaseLinkPreviewStore } from "./handler.ts";
import { denoNet } from "./deno-net.ts";

Deno.serve(createLinkPreviewHandler(supabaseLinkPreviewStore(serviceAdapter), denoNet));
