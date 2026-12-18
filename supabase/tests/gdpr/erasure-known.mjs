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
  "public.grocery_lists.place_address#ava", "public.grocery_lists.place_name#ava", "public.grocery_lists.store_name#ava", "public.list_items.booking_ref#ava",
  "public.list_items.link#ava", "public.list_items.name#ava", "public.list_items.notes#ava", "public.list_items.place_address#ava", "public.list_items.place_name#ava",
  "public.trip_ai_suggestions.name#ava", "public.trip_ai_suggestions.place_address#ava", "public.trip_ai_suggestions.place_name#ava", "public.trip_ai_suggestions.reason#ava",
].map(k => [k, a(SHARED)]));
const accountSalted = Object.fromEntries([
  "public.grocery_lists.accent_color_hex#ava", "public.grocery_lists.archive_reason#ava", "public.grocery_lists.cloudkit_record_id#ava", "public.grocery_lists.emoji#ava",
  "public.grocery_lists.list_type#ava", "public.list_items.category#ava", "public.list_items.cloudkit_record_id#ava", "public.list_items.emoji#ava",
  "public.list_items.recipe_source#ava", "public.list_items.source#ava", "public.list_items.unit#ava",
].map(k => [k, a(SALTED_SHARED)]));

const INBOX_KAI = { "public.inbox_extractions.draft#kai": a(KAI_OWN + " (Kai's own inbox)") };
const RULES = Object.fromEntries(["inbox_rule_evidence", "inbox_rules"].flatMap(t => ["fields", "label", "value_key"].map(c => [`public.${t}.${c}#ava`, a(OWN_CLOCK + " The label and key are a merchant or host.")])));
const DERIVED_ROWS = {
  "public.inbox_actions.applied_ids#ava": b(DERIVED + " Salted."),
  "public.inbox_actions.match#ava": b(DERIVED + " (a trip's name or place the action matched)"),
  "public.inbox_actions.payload#ava": b(DERIVED + " (a plan's title, a link, a receipt's lines)"),
  "public.inbox_actions.question#ava": b(DERIVED + " (the question put to the owner)"),
  "public.inbox_entity_versions.snapshot#ava": b(DERIVED + " (entity snapshots; reconciliation reads them months on)"),
  "public.inbox_events.detail#ava": b("Events live 365 days (CONTRACT 16.4 step 4), not retention_days. Production writers record ids, codes and counts only (CONTRACT 13), so this is an upper bound."),
  "public.inbox_extractions.draft#ava": b(DERIVED + " (every field of the booking or receipt: name, e-mail, phone, address, card, reference)"),
  "public.inbox_extractions.evidence#ava": b(DERIVED + " (a verbatim quote of each field's printed line). The review recommends blanking it at the body step."),
  "public.inbox_extractions.validation#ava": b(DERIVED + " Salted-style note field; nothing reads it after the import ends."),
  "public.inbox_typed_drafts.draft#ava": b(DERIVED + " (typed drafts: place, budget, reminder)"),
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
    "public.list_items.added_by#ava": b("The author's display name, copied onto every item by the list_items_added_by trigger and never cleared. The handover keeps the item, so the name stays on Kai's list."),
    "public.list_items.checked_by#ava": b("The name of whoever ticked the item, a text copy of the display name; not cleared when the account goes."),
    "public.list_activity.target_name#ava": b("The shared feed row Kai's action wrote about her (\"Kai assigned Lunch to Ava\", \"made Ava an admin\"): her display name copied into target_name (list_activity_admin_actions and the assignee trigger). Her own rows go by cascade; rows about her stay."),
    "public.list_activity.item_emoji#ava": b("Salted, on the same feed rows as target_name: free text the feed can hold about her."),
    "public.list_items.last_modified_by#ava": b("Ava's user id on items now owned by Kai: last_modified_by has no foreign key and clearlist_release_bills clears it only on the bill tables."),
    "public.grocery_lists.last_modified_by#ava": b("Ava's user id on lists now owned by Kai: no foreign key, never cleared (the bill tables are, by clearlist_release_bills)."),
    "public.clearlist_apple_cache.value#ava": b("Shared Apple Maps cache (24 h, keyed by an HMAC of the request, no user link): an answer for her address stays until it expires. Unlinkable by design; seeded as an upper bound."),
    "storage.objects.name#ava": b("Objects with no owner outside inbox-private (a service-role upload under her prefix) are not found by clearlist_deletion_storage, which lists by owner, owner_id or the inbox-private prefix only."),
  },
  delete_my_data: { ...INBOX_KAI, ...COMMON_INBOX_KEPT, "public.inbox_imports.text_body#kai": a(KAI_OWN + " (Kai's own inbox)") },
  retention_0: {
    ...INBOX_KAI, ...COMMON_INBOX_KEPT, ...LIVE, ...RULES, ...DERIVED_ROWS,
    "public.inbox_imports.text_body#kai": a("Kai's own import: his retention_days is the default 30, so one hour on, it has not ended its clock."),
    "public.inbox_jobs.carry#ava": b("A finished job keeps its carried state 30 days (CONTRACT 16.4 step 4) however short retention_days is; with retention_days 0 it outlives the body by a month. Seeded as an upper bound: carry holds overnight-lane state."),
  },
  retention_30: { ...INBOX_KAI, ...COMMON_INBOX_KEPT, ...LIVE, ...RULES, ...DERIVED_ROWS },
};

/** Tables that hold no personal text of anyone, so no canary can reach them: operator switches, counters, config and ledgers of hashes. */
export const NO_USER_DATA = [
  "public.clearlist_account_deletions", // request_hash is a SHA-256 of the proof; user_id is nulled when deletion finishes (the test checks)
  "public.clearlist_apple_budget", // calls per product per day
  "public.clearlist_inbox_flags", // operator switches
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
  "public.clearlist_apple_cache.key": "primary key: an HMAC of the request, never text (functions/places keys it with CACHE_KEY_SECRET)",
  "public.clearlist_list_notifications.kind": "part of the primary key: a fixed code (given, collected, shopping, noted)",
  "public.clearlist_plan_grants.tier": "foreign key to clearlist_plan_tiers: a tier name",
  "public.clearlist_push_devices.token": "primary key: the device token; seeded with Ava's device id, so the id scan covers it",
  "public.clearlist_push_device_keys.token": "primary key and foreign key to the device token; seeded with Ava's device id, so the id scan covers it",
  "public.inbox_actions.kind": "an action kind: a trigger checks the payload against it",
  "public.inbox_attachments.object_path": "generated from owner, import and attachment ids: it carries her user id (the id scan covers it)",
  "public.inbox_storage_purge.object_path": "primary key: a path that starts with the owner's id (a CHECK), covered by the id scan",
  "public.list_items.assignee_name": "a trigger keeps it with assignee_id; seeded by hand on Kai's item (assignee = Ava), where account deletion clears it",
  "public.list_items.crossed_out_by": "a trigger (list_items_cross_out) stamps it from the caller; a salted value is overwritten",
  "public.share_invites.token": "legacy plaintext token: null since invites are hash-only (20260926090100)",
  "public.share_invites.token_hash": "SHA-256 of the invite secret: a hash, no text",
  "public.trip_ai_consents.mode": "part of the primary key: shared or local",
  "storage.objects.bucket_id": "platform column: a bucket id",
  "storage.objects.name": "platform column: seeded with her id in the path (inbox-private/<user>/..., receipts/<user>/...); the id scan covers it",
  "storage.objects.owner_id": "platform column: her user id as text (the id scan covers it)",
};

/** Objects of Ava's that survive account deletion, as "<bucket>/<name>" with her id as <ava>. */
export const STORAGE_KNOWN = {
  account: ["avatars/<ava>/avatar.jpg", "receipts/<ava>/scan-9.jpg"],
};

/**
 * Export coverage per table of Ava's data, measured against the inbox export (clearlist_inbox_export, CONTRACT 16.5): yes; no (no path exports it);
 * partial with what is missing. Every table outside the inbox is "no": the server has no account-wide export.
 */
export const EXPORT_KNOWN = {
  "public.bill_claims": "no",
  "public.bill_lines": "no",
  "public.bill_participants": "no",
  "public.bill_recurrences": "no",
  "public.bill_settlements": "no",
  "public.bills": "no",
  "public.clearlist_ai_spend": "partial:1/1 rows, not exported: id,task_id,user_id,max_cost_micro_usd",
  "public.clearlist_ai_tasks": "yes",
  "public.clearlist_api_usage": "no",
  "public.clearlist_apple_cache": "no",
  "public.clearlist_inbox_beta_users": "no",
  "public.clearlist_list_notifications": "no",
  "public.clearlist_notification_prefs": "no",
  "public.clearlist_plan_grants": "yes",
  "public.clearlist_profiles": "no",
  "public.clearlist_push_devices": "no",
  "public.clearlist_push_device_keys": "no",
  "public.clearlist_trip_ai_beta_users": "no",
  "public.grocery_lists": "no",
  "public.inbox_actions": "yes",
  "public.inbox_attachments": "yes",
  "public.inbox_capture_keys": "yes",
  "public.inbox_entities": "yes",
  "public.inbox_entity_refs": "partial:1/1 rows, not exported: id,ref_hash,entity_id",
  "public.inbox_entity_versions": "yes",
  "public.inbox_events": "yes",
  "public.inbox_extractions": "yes",
  "public.inbox_imports": "yes",
  "public.inbox_jobs": "no",
  "public.inbox_notifications": "yes",
  "public.inbox_notify_prefs": "partial:1/1 rows, not exported: created_at,updated_at",
  "public.inbox_rule_evidence": "yes",
  "public.inbox_rules": "yes",
  "public.inbox_settings": "yes",
  "public.inbox_storage_purge": "no",
  "public.inbox_typed_drafts": "yes",
  "public.list_activity": "no",
  "public.list_items": "no",
  "public.list_rsvps": "no",
  "public.list_shares": "no",
  "public.plan_votes": "no",
  "public.recipe_ingredients": "no",
  "public.recipes": "no",
  "public.share_invites": "no",
  "public.trip_admins": "no",
  "public.trip_ai_consents": "no",
  "public.trip_ai_runs": "no",
  "public.trip_ai_suggestions": "no",
  "public.trip_ai_votes": "no",
  "storage.objects": "no",
};
