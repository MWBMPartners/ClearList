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
 * per person, list and kind (see 20261018120000_shared_list_push), and every
 * 5 s for a Live Activity's counts (kind "progress", 20261220100000). Handler:
 * ./handler.ts, Apple: ./apns.ts, Android: ./fcm.ts.
 *
 * REQUEST  (POST /functions/v1/list-notify)
 *   Authorization: Bearer <supabase_jwt>
 *   { "listId": "<uuid>", "kind": "collected" }
 *   { "listId": "<uuid>", "kind": "shopping" }
 *   { "listId": "<uuid>", "kind": "given" | "noted", "itemIds": ["<uuid>", …] }
 *   { "listId": "<uuid>", "kind": "pending" }
 *       "Sam ticked Bins. Tap to approve." to the list's admins, for the caller's ticks waiting for approval
 *       (List Rules, 20261219100100); a "collected" from a non-admin on such a list is prepared as "pending"
 *   { "listId": "<uuid>", "kind": "reviewed" }
 *       "Olive approved Bins" / "Olive didn't approve Bins" to each person whose pending ticks the caller (an
 *       admin) confirmed or rejected since their last such batch
 *   { "listId": "<uuid>", "kind": "bill", "billId": "<uuid>" }
 *       "Sam scanned a receipt at Dishoom — pick what you had" / "Sam added a bill …"; once per bill,
 *       from its creator to the other member participants (clearlist_prepare_bill_notification)
 *   { "listId": "<uuid>", "kind": "settlement", "settlementId": "<uuid>" }
 *       "Alex says they paid you £23.40" (to the one who confirms it) / "Sam confirmed your £23.40" /
 *       "Sam hasn't received your £23.40 yet" (to the payer); once per step of a payment, from its recorder
 *       or the one who answered it (clearlist_prepare_settlement_notification, 20261107170000)
 *   { "listId": "<uuid>", "kind": "progress" }
 *       A shopping Live Activity's counts, not an alert: every other member who has a live activity on the list
 *       (clearlist_register_live_activity, 20261220100000) gets {checkedCount, totalItems} for its lists. iPhone:
 *       an APNs Live Activity update by the activity's token (push-type liveactivity, priority 10 when the list is
 *       done, else 5); Android: a sealed FCM data message, category "live", only to a device with a push key.
 *       No name or id in clear. At most once per 5 s per list and actor (clearlist_prepare_live_update).
 *
 * RESPONSES
 *   200 { "sent": <alerts delivered> }   (0 when there was nothing new)
 *   400 invalid body · 401 JWT · 403 not an owner/editor of the list (bill: not the bill's creator;
 *       settlement: not its recorder or the one who confirms it)
 *   429 { "retryAfter": <seconds> }      (a batch went out too recently)
 *   503 { "code": "push_unconfigured" }   (neither APNS_* nor FCM_* secrets set)
 *
 * SECRETS (iPhone): APNS_TEAM_ID, APNS_KEY_ID, APNS_PRIVATE_KEY (.p8 contents),
 * APNS_BUNDLE_ID (com.mwbm.Clearlist).
 * SECRETS (Android): FCM_PROJECT_ID, FCM_CLIENT_EMAIL, FCM_PRIVATE_KEY (from
 * the Firebase service-account JSON: project_id, client_email, private_key).
 * A service without its secrets is skipped; its devices get nothing.
 *
 * END-TO-END ALERTS (docs/gdpr/PUSH_E2E.md): a device that registered a key
 * gets its alert sealed (AES-256-GCM); Apple and Google see "ClearList" /
 * "New activity". PUSH_LEGACY_PLAINTEXT (optional): unset or anything but
 * "off" keeps today's plaintext alert for devices without a key (older apps,
 * the transition); "off" sends them the generic text instead.
 */

import { configured } from "../_shared/apple.ts";
import { serviceAdapter } from "../_shared/supabase.ts";
import { pushPolicy } from "../_shared/push-e2e.ts";
import { createNotifyHandler, supabaseNotifyStore } from "./handler.ts";

const env = (name: string) => Deno.env.get(name) ?? "";
const apns = { teamID: env("APNS_TEAM_ID"), keyID: env("APNS_KEY_ID"), privateKey: env("APNS_PRIVATE_KEY"),
               bundleID: env("APNS_BUNDLE_ID") };
const fcm = { projectID: env("FCM_PROJECT_ID"), clientEmail: env("FCM_CLIENT_EMAIL"), privateKey: env("FCM_PRIVATE_KEY") };

const policy = pushPolicy(Deno.env.get("PUSH_LEGACY_PLAINTEXT"));

Deno.serve(createNotifyHandler(supabaseNotifyStore(serviceAdapter), { apns: configured(apns), fcm: configured(fcm), policy }));
