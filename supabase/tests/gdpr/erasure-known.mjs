// What survives each erasure operation of Ava's data, classified, for supabase/tests/gdpr-erasure.test.mjs (facts: docs/gdpr/BASELINE_DB.md).
//
// A key is "schema.table.column#origin": the column, and who wrote the row that still holds a canary of Ava's or her ids:
//   #kai   a row Kai typed (it quotes Ava), so it is his;
//   #live  an import still in review, which retention does not touch by design;
//   #ava   anything else.
// Each entry is ["a" | "b", why]:
//   a  legitimately kept: the stayer's own text, shared content that now belongs to the stayer, or kept by design;
//   b  residue: Ava's name, e-mail or ids copied somewhere and left behind, orphan rows, usage or audit rows, tokens.
// A survivor that is not listed fails the test, and so does a listed one that has gone: remove it. Fixing a "b" is meant to empty this file.
//
// "salted" in a reason: the column is not written by a hand-made seed row; gdpr/db-world.mjs salt() filled it, because the schema allows
// free text there. Whether the apps or Edge functions ever write personal data there is for the SQL fix to decide; the survivor is the upper bound.

const KAI_OWN = "Typed by Kai, who stays: his own text, which quotes Ava. Erasing Ava does not edit what Kai wrote.";
const SHARED = "Ava's own text in a list, trip or bill that Kai now owns. The handover (clearlist_handover_shared_items) keeps shared content whole; no per-person scrub exists. Owner decision (DB-02).";
const SALTED_SHARED = "Salted. Free text Ava could type into a shared item or list; kept with it by the handover (DB-02).";
const IN_REVIEW = "An import still in review keeps its text and original until it ends (PRIVACY_REVIEW section 2): by design.";
const DERIVED = "Derived data kept after the body purge: owner decision P1-M3 (OWNER_CHECKLIST E2). The retention pass blanks only text_body, url and the source name, title and links.";
/** Kept after the body purge because a feature still reads it (20261218150100_gdpr_inbox_minimise keeps only that): the citation is the reader. */
const READ_LATER = "Minimised at the body purge (clearlist_inbox_minimise) to what a later feature reads; what is left is read by";
const OWN_CLOCK = "Learned rules and their evidence have their own 180-day clock and the owner can reset them (CONTRACT section 14), not retention_days.";

const a = why => ["a", why], b = why => ["b", why];

const accountKai = {
  "public.bill_lines.name#kai": a(KAI_OWN), "public.bill_participants.name#kai": a(KAI_OWN + " (a guest line named after Ava)"),
  "public.bill_settlements.from_guest#kai": a(KAI_OWN), "public.inbox_extractions.draft#kai": a(KAI_OWN + " (Kai's own inbox)"),
  "public.inbox_imports.text_body#kai": a(KAI_OWN + " (Kai's own inbox)"), "public.list_activity.item_name#kai": a(KAI_OWN),
  "public.list_items.name#kai": a(KAI_OWN), "public.list_items.notes#kai": a(KAI_OWN),
};
const accountShared = Object.fromEntries([
  "public.bill_lines.name#ava", "public.bill_participants.name#ava", "public.bill_recurrences.name#ava", "public.bill_recurrences.payer_guest#ava",
  "public.bill_settlements.to_guest#ava", "public.bills.merchant#ava", "public.grocery_lists.event_place#ava", "public.grocery_lists.name#ava",
  "public.grocery_lists.place_address#ava", "public.grocery_lists.place_name#ava", "public.grocery_lists.stay_draft#ava", "public.grocery_lists.store_name#ava", "public.list_items.booking_ref#ava",
  "public.list_items.facts#ava", "public.list_items.link#ava", "public.list_items.name#ava", "public.list_items.notes#ava", "public.list_items.place_address#ava", "public.list_items.place_name#ava",
  "public.trip_ai_suggestions.name#ava", "public.trip_ai_suggestions.place_address#ava", "public.trip_ai_suggestions.place_name#ava", "public.trip_ai_suggestions.reason#ava",
].map(k => [k, a(SHARED)]));
const accountSalted = Object.fromEntries([
  "public.grocery_lists.accent_color_hex#ava", "public.grocery_lists.archive_reason#ava", "public.grocery_lists.cloudkit_record_id#ava", "public.grocery_lists.emoji#ava",
  "public.grocery_lists.list_type#ava", "public.grocery_lists.purpose#ava", "public.list_items.category#ava", "public.list_items.cloudkit_record_id#ava", "public.list_items.emoji#ava",
  "public.list_items.recipe_source#ava", "public.list_items.source#ava", "public.list_items.unit#ava",
].map(k => [k, a(SALTED_SHARED)]));

const INBOX_KAI = { "public.inbox_extractions.draft#kai": a(KAI_OWN + " (Kai's own inbox)") };
const RULES = Object.fromEntries(["inbox_rule_evidence", "inbox_rules"].flatMap(t => ["fields", "label", "value_key"].map(c => [`public.${t}.${c}#ava`, a(OWN_CLOCK + " The label and key are a merchant or host.")])));
const MENU = Object.fromEntries(["name", "words"].map(c => [`public.clearlist_ai_list_menu.${c}#ava`, a("Her own lists' names, not a capture's content: the menu has its own clock (90 days after "
  + "it was last sent) and goes with the agreement and with Delete Smart Inbox Data (20270108100000).")]));
const DERIVED_ROWS = {
  "public.inbox_actions.payload#ava": a(`${READ_LATER} undo. The action is applied, and undo has no time limit: both apps parse the whole payload with strict parsers `
    + "that require its free text (iOS ServicesInboxApplier.swift:1212-1297, Android InboxApplier.kt:1389-1529), and the filed import's card shows it. "
    + "A superseded action, or a dismissed one on an import the apps hide, keeps new_ids only. A second clock for applied payloads is an owner decision (P1-M3)."),
  "public.inbox_entity_versions.snapshot#ava": a(`${READ_LATER} reconciliation: a later amendment, cancellation or refund is checked against the latest `
    + "version's legs (plan, kind, number, title, times, place), provider, price and receipt totals (reconcile.ts:103-119, :479-560, :703-752). Only those keys are kept; "
    + "the leg's place is her address here (a taxi from home)."),
  "public.inbox_extractions.draft#ava": a(`${READ_LATER} matching: a later import is matched against an earlier one's booking kind, title, reference, number and `
    + "start and end date and place, or a receipt's merchant, date, currency and total (inbox_worker_load related[], match.ts factsOf :96-122). Everything else goes."),
};
const COMMON_INBOX_KEPT = {
  "public.clearlist_plan_grants.granted_by#ava": a("The operator's grant record (entitlement), not inbox content; neither delete-my-data nor retention touches plan grants. Salted: granted_by is an operator label."),
  "public.inbox_capture_keys.label#ava": a("Capture keys are account configuration that delete-my-data keeps by design (inbox_delete_my_data header); the label is typed by the owner. The key can be revoked in the app."),
};
const LIVE = {
  "public.inbox_attachments.sidecar_text#live": a(IN_REVIEW), "public.inbox_imports.source#live": a(IN_REVIEW), "public.inbox_imports.text_body#live": a(IN_REVIEW),
};

export const KNOWN = {
  account: {
    ...accountKai, ...accountShared, ...accountSalted,
    // added_by, checked_by, crossed_out_by, target_name and both last_modified_by are cleared by clearlist_handover_shared_items, and every object under
    // her prefix is listed by clearlist_deletion_storage (20261218150000_gdpr_account_erasure: DB-01, DB-03, DB-04).
    "public.list_activity.item_emoji#ava": a("Salted only. The feed rows Kai's actions wrote about her (assigned, admin_added) are Kai's: item_emoji is the emoji of Kai's item, "
      + "sent by his device (logActivity, ServicesSupabaseManager.swift:1566). Their target_name, which named her, is cleared (DB-01); the salt's canary in the emoji is an upper bound."),
    "public.list_items.meal#ava": a("Salted. A planned meal is one of the shared plan's items (20261226100000): the apps write a day, a slot, servings and a link's id."),
    "public.list_items.meal_shopping#ava": a("Salted. What a meal plan put on a shared list's item: a name, an amount and a link's id; kept with the item by the handover (DB-02)."),
    "public.cooking_events.step#ava": a("Salted. A step's id in the plan of a session Kai started; her tap stays, unsigned (20261226110000), until the session is purged a day after its end."),
    "public.clearlist_apple_cache.value#ava": b("Accepted (DB-08). Shared Apple Maps cache (24 h, keyed by an HMAC of the request with the functions' secret, no user link): an answer "
      + "for her address stays until it expires. SQL can't compute the key, and linking rows to users would add personal data and a cross-user link. Seeded as an upper bound."),
  },
  delete_my_data: { ...INBOX_KAI, ...COMMON_INBOX_KEPT, "public.inbox_imports.text_body#kai": a(KAI_OWN + " (Kai's own inbox)") },
  // Gone since 20261218150100 (DB-05, DB-06): evidence (verified flags only), validation, question, match (codes), applied_ids (ids and fingerprints),
  // typed drafts, the job's carry, and event details (a trigger keeps ids, codes and counts on every write).
  retention_0: {
    ...INBOX_KAI, ...COMMON_INBOX_KEPT, ...LIVE, ...RULES, ...MENU, ...DERIVED_ROWS,
    "public.inbox_imports.text_body#kai": a("Kai's own import: his retention_days is the default 30, so one hour on, it has not ended its clock."),
  },
  // With 30 days at +31, Kai's own import has ended its clock too: his draft is minimised as hers is (a link's draft keeps nothing).
  retention_30: { ...COMMON_INBOX_KEPT, ...LIVE, ...RULES, ...MENU, ...DERIVED_ROWS },
};

/** Tables that hold no personal text of anyone, so no canary can reach them: operator switches, counters, config and ledgers of hashes. */
export const NO_USER_DATA = [
  "public.clearlist_account_deletions", // request_hash is a SHA-256 of the proof; user_id is nulled when deletion finishes (the test checks)
  "public.clearlist_ai_feature_limits", // operator limits per AI feature (20261224100000)
  "public.clearlist_ai_measures", // days, codes, counts and times, no person (20261230100000)
  "public.clearlist_apple_budget", // calls per product per day
  "public.clearlist_inbox_flags", // operator switches
  "public.clearlist_watch_settings", // one row: the standalone-watch switch (20261220100100), off
  "public.clearlist_inbox_ops", // operator caps and model names
  "public.clearlist_inbox_ops_log", // operator log: every writer (clearlist_inbox_ops_note) records flag keys, counts and codes
  "public.clearlist_plan_tiers", // the plans
  "public.clearlist_trip_ai_settings", // one row of switches
  "public.inbox_batches", // provider batch ids and job ids
  "public.inbox_worker_passes", // worker leases
  "storage.buckets", // platform: bucket names and limits
];

/** Text-like columns that stay empty of canaries although a row of Ava's exists, and why (check-constrained ones need no entry). */
export const UNSEEDED_OTHER = {
  "public.bill_participants.kind": "member or guest: a trigger sets it from user_id; the salt's value is overwritten",
  "public.bill_recurrences.shares": "a JSON array of {user_id, weight, parts}: ids only, no text (the id scan finds it)",
  "public.clearlist_ai_consents.feature": "part of the primary key: a feature's name (20261224100000)",
  "public.clearlist_apple_cache.key": "primary key: an HMAC of the request, never text (functions/places keys it with CACHE_KEY_SECRET)",
  "public.clearlist_list_notifications.kind": "part of the primary key: a fixed code (given, collected, shopping, noted)",
  "public.clearlist_plan_grants.tier": "foreign key to clearlist_plan_tiers: a tier name",
  "public.clearlist_push_devices.token": "primary key: the device token; seeded with Ava's device id, so the id scan covers it",
  "public.clearlist_push_device_keys.token": "primary key and foreign key to the device token; seeded with Ava's device id, so the id scan covers it",
  "public.clearlist_live_activities.device_token": "foreign key to the device token (20261220100000); seeded with Ava's device id, so the id scan covers it",
  "public.inbox_actions.kind": "an action kind: a trigger checks the payload against it",
  "public.inbox_autonomy.item_type": "part of the primary key: one of nine fixed types (a CHECK)",
  "public.inbox_events.detail": "a trigger (inbox_events_clean_detail, 20261218150100) keeps only the writers' keys with ids, codes, counts and flags: the seed's and the salt's canaries are dropped on write (gdpr-inbox-minimise.test.mjs checks it)",
  "public.inbox_attachments.object_path": "generated from owner, import and attachment ids: it carries her user id (the id scan covers it)",
  "public.inbox_storage_purge.object_path": "primary key: a path that starts with the owner's id (a CHECK), covered by the id scan",
  "public.list_items.assignee_name": "a trigger keeps it with assignee_id; seeded by hand on Kai's item (assignee = Ava), where account deletion clears it",
  "public.share_invites.token": "legacy plaintext token: null since invites are hash-only (20260926090100)",
  "public.share_invites.token_hash": "SHA-256 of the invite secret: a hash, no text",
  "public.trip_ai_consents.mode": "part of the primary key: shared or local",
  "storage.objects.bucket_id": "platform column: a bucket id",
  "storage.objects.name": "platform column: seeded with her id in the path (inbox-private/<user>/..., receipts/<user>/...); the id scan covers it",
  "storage.objects.owner_id": "platform column: her user id as text (the id scan covers it)",
};

/** Objects of Ava's that survive account deletion, as "<bucket>/<name>" with her id as <ava>. */
export const STORAGE_KNOWN = {
  // Owner-less objects under her prefix in other buckets are listed too since 20261218150000 (DB-04).
  account: [],
};

/**
 * Export coverage per table of Ava's data, measured against the inbox export (clearlist_inbox_export, CONTRACT 16.5) and the account export
 * (clearlist_account_export, 20261218150200, API_CONTRACT "Account export"): yes; no (no path exports it); partial with what is missing.
 * Columns an export leaves out on purpose (LEFT_OUT in gdpr-erasure.test.mjs: hashes, tokens, last_modified_by) don't count as missing.
 */
export const EXPORT_KNOWN = {
  "public.bill_claims": "yes",
  "public.bill_lines": "yes",
  "public.bill_participants": "yes",
  "public.bill_recurrences": "yes",
  "public.bill_settlements": "yes",
  "public.bills": "yes",
  "public.clearlist_ai_consents": "yes",
  "public.clearlist_ai_list_locks": "yes",
  "public.clearlist_ai_list_menu": "yes",
  "public.clearlist_ai_spend": "yes",
  "public.clearlist_ai_tasks": "yes",
  "public.clearlist_api_usage": "yes",
  "public.clearlist_apple_cache": "no", // not linked to her (DB-08): nothing can find her rows
  "public.clearlist_inbox_beta_users": "yes",
  "public.clearlist_join_code_attempts": "no", // a redemption's time, kept an hour for the rate limit (20261220100100): not exported
  "public.clearlist_join_codes": "no", // a code's hash, invite and times, at most 15 minutes: a secret's hash, not exported
  "public.clearlist_list_notifications": "yes",
  "public.clearlist_live_activities": "yes", // without either token (LEFT_OUT)
  "public.clearlist_notification_prefs": "yes",
  "public.clearlist_plan_grants": "yes",
  "public.clearlist_profiles": "yes",
  "public.clearlist_push_device_keys": "no", // a device's sealed-push key: a secret, never exported
  "public.clearlist_push_devices": "yes",
  "public.clearlist_tick_reviews": "yes",
  "public.clearlist_trip_ai_beta_users": "yes",
  "public.cooking_cooks": "yes",
  "public.cooking_events": "yes",
  "public.cooking_sessions": "yes",
  "public.grocery_lists": "yes",
  "public.inbox_actions": "yes",
  "public.inbox_attachments": "yes",
  "public.inbox_autonomy": "yes",
  "public.inbox_capture_keys": "yes",
  "public.inbox_destinations": "yes",
  "public.inbox_entities": "yes",
  "public.inbox_entity_refs": "partial:1/1 rows, not exported: id,ref_hash,entity_id",
  "public.inbox_entity_versions": "yes",
  "public.inbox_events": "yes",
  "public.inbox_extractions": "yes",
  "public.inbox_import_details": "yes",
  "public.inbox_imports": "yes",
  "public.inbox_jobs": "no",
  "public.inbox_learned_filing": "yes",
  "public.inbox_notifications": "yes",
  "public.inbox_notify_prefs": "partial:1/1 rows, not exported: created_at,updated_at",
  "public.inbox_origins": "yes",
  "public.inbox_rule_evidence": "yes",
  "public.inbox_rules": "yes",
  "public.inbox_settings": "yes",
  "public.inbox_storage_purge": "no",
  "public.inbox_typed_drafts": "yes",
  "public.inbox_understandings": "yes",
  "public.list_activity": "yes",
  "public.list_items": "yes",
  "public.list_rsvps": "yes",
  "public.list_shares": "yes",
  "public.plan_votes": "yes",
  "public.project_links": "yes",
  "public.recipe_documents": "yes",
  "public.recipe_ingredients": "yes",
  "public.recipes": "yes",
  "public.share_invites": "yes",
  "public.trip_admins": "yes",
  "public.trip_ai_consents": "yes",
  "public.trip_ai_runs": "yes",
  "public.trip_ai_suggestions": "yes",
  "public.trip_ai_votes": "yes",
  // The account export lists her objects outside inbox-private; the inbox originals come as signed links from inbox-api's export
  // (an original per attachment, not a storage row), and an orphan under her inbox prefix is in neither.
  "storage.objects": "partial:4/7 rows",
};
