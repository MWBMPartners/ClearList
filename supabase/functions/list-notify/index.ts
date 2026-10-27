/**
 * list-notify — Supabase Edge Function
 * ====================================
 * Push notifications for shared lists, batched by the acting device:
 *   "Mum gave you Hoover, Bins and Dishes"
 *   "James collected 5 items: Cake, Crisps, Dip and 2 more"
 *   "James collected Lemonade. Everything's done 🎉"
 *   "James is at the shop. Add anything you need now."
 *   "James on Cake: “the gluten-free one”"
 * The database decides what happened and who hears it, at most once a minute
 * per person, list and kind (see 20261018120000_shared_list_push). Handler:
 * ./handler.ts, Apple: ./apns.ts, Android: ./fcm.ts.
 *
 * REQUEST  (POST /functions/v1/list-notify)
 *   Authorization: Bearer <supabase_jwt>
 *   { "listId": "<uuid>", "kind": "collected" }
 *   { "listId": "<uuid>", "kind": "shopping" }
 *   { "listId": "<uuid>", "kind": "given" | "noted", "itemIds": ["<uuid>", …] }
 *
 * RESPONSES
 *   200 { "sent": <alerts delivered> }   (0 when there was nothing new)
 *   400 invalid body · 401 JWT · 403 not an owner/editor of the list
 *   429 { "retryAfter": <seconds> }      (a batch went out too recently)
 *   503 { "code": "push_unconfigured" }   (neither APNS_* nor FCM_* secrets set)
 *
 * SECRETS (iPhone): APNS_TEAM_ID, APNS_KEY_ID, APNS_PRIVATE_KEY (.p8 contents),
 * APNS_BUNDLE_ID (com.mwbm.Clearlist).
 * SECRETS (Android): FCM_PROJECT_ID, FCM_CLIENT_EMAIL, FCM_PRIVATE_KEY (from
 * the Firebase service-account JSON: project_id, client_email, private_key).
 * A service without its secrets is skipped; its devices get nothing.
 */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { createNotifyHandler, supabaseNotifyStore } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const client = createClient(env("SUPABASE_URL"), env("SUPABASE_SERVICE_ROLE_KEY"), {
  auth: { persistSession: false, autoRefreshToken: false },
});
const apns = { teamID: env("APNS_TEAM_ID"), keyID: env("APNS_KEY_ID"), privateKey: env("APNS_PRIVATE_KEY"),
               bundleID: env("APNS_BUNDLE_ID") };
const fcm = { projectID: env("FCM_PROJECT_ID"), clientEmail: env("FCM_CLIENT_EMAIL"), privateKey: env("FCM_PRIVATE_KEY") };
const configured = <T extends object>(config: T) => Object.values(config).every(Boolean) ? config : null;

Deno.serve(createNotifyHandler(supabaseNotifyStore({
  getUser: jwt => client.auth.getUser(jwt),
  rpc: (fn, args) => client.rpc(fn, args),
}), { apns: configured(apns), fcm: configured(fcm) }));
