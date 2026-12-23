// The database half of the GDPR sweep (docs/gdpr/BASELINE_DB.md): a fake leaver (ava) and a fake person who stays
// (kai) on the full migrated schema, with the leaver's canaries written into every table that holds user data, and a
// scanner that finds what survives an erasure operation. Not a test file itself.
//
// Seeding has two layers, so no table or column is missed:
// 1. seed() writes each domain by hand (profile, lists and trip, bills, inbox, usage, storage), with realistic rows
//    and canaries of every kind, as the apps and Edge functions write them.
// 2. salt() then enumerates information_schema.columns. Every text-like or JSON column that no hand-written row
//    filled is written, for the leaver's rows, with a canary. A column the database refuses (a CHECK that allows
//    codes only, a trigger that rewrites it) is recorded with the reason: that is a fact about the column, not a gap.
// coverage() lists what is still empty, so a new table or column fails the test until it is seeded or explained.
import { createHash, randomUUID } from "node:crypto";
import { supabaseDeletionStore } from "../../functions/delete-account/handler.ts";
import { baseDb, id } from "../schema-fixture.mjs";
import { serviceClient, storageClient } from "../inbox-fixture.mjs";
import { tripAiFixture } from "../trip-ai-fixture.mjs";
import { persona } from "./personas.mjs";
import { findLeaks } from "./scan.mjs";

export const AVA = persona("ava");
export const KAI = persona("kai");
const cv = kind => AVA.canaries.find(c => c.kind === kind).value;
export const sha = s => createHash("sha256").update(s).digest("hex");
/** Ava's user id in the compact form some tokens carry. */
const compact = s => s.replace(/-/g, "");
/** Text that marks a row as someone else's or as not yet ended, so a survivor is classified by who wrote it. */
export const MARK_KAI = "kai typed:", MARK_LIVE = "still in review:";
const GEO = { place_lat: 51.5392, place_lng: -0.1426 };

/** Every schema the sweep reads. auth and storage are the platform stand-ins of schema-fixture.mjs. */
export const SCHEMAS = ["public", "auth", "storage"];
const TEXTLIKE = new Set(["text", "character varying", "character", "json", "jsonb", "ARRAY", "USER-DEFINED", "name"]);

/** A fresh database holding only Ava and Kai (the fixture people are deleted). */
export async function world() {
  const f = await tripAiFixture();
  await f.db.exec("DELETE FROM auth.users; DELETE FROM clearlist_account_deletions;");
  const storage = storageClient(f);
  const skipped = [];
  const client = serviceClient(f, storage);
  const q = (sql, params = []) => f.db.query(sql, params);
  /** Inserts [row] into [table] as the superuser (triggers run, RLS does not); the stored row. */
  const put = async (table, row) => {
    const cols = Object.keys(row);
    const json = v => v !== null && typeof v === "object" && !(v instanceof Date) && (!Array.isArray(v) || (v.length > 0 && typeof v[0] === "object"));
    const vals = cols.map(c => json(row[c]) ? JSON.stringify(row[c]) : row[c]);
    const sql = `INSERT INTO ${table}(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")}) RETURNING *`;
    return (await q(sql, vals)).rows[0];
  };
  return { ...f, storage, client, q, put, skipped };
}

// ── The hand-written seed ───────────────────────────────────────────────────────────────────────────────────────────

/**
 * Seeds Ava (leaves) and Kai (stays). They share: trip T (Ava owns it, Kai edits), list G (Kai owns it, Ava edits),
 * bills with splits and settlements on both, an AI trip session, and each has a full inbox. Returns the ids the
 * operations need.
 */
export async function seed(w, { retentionDays = 30, endedImports = true } = {}) {
  const { put, q } = w;
  const a = AVA.userId, k = KAI.userId;
  const ids = { a, k, trip: id(500), stop: id(501), shared: id(502), mine: id(503), bill: id(520), bill2: id(521) };
  const name = AVA.displayName, email = cv("email");

  await q("INSERT INTO auth.users(id,email) VALUES ($1,$2),($3,$4)", [a, email, k, KAI.canaries.find(c => c.kind === "email").value]);
  await q("INSERT INTO auth.sessions(id,user_id) VALUES ($1,$2),($3,$4)", [id(900), a, id(901), k]);
  await put("clearlist_profiles", { id: a, display_name: name, email, avatar_url: `https://img.example.test/${compact(a)}.jpg`, locale: "en-GB",
    pay_monzo: "avaokonkwohale", pay_paypal: "avaokonkwohale", pay_revolut: "avaokonkwohale" });
  await put("clearlist_profiles", { id: k, display_name: KAI.displayName, email: KAI.canaries.find(c => c.kind === "email").value, pay_monzo: "kaij" });
  await put("clearlist_notification_prefs", { user_id: a });
  await put("clearlist_notification_prefs", { user_id: k });
  await put("clearlist_push_devices", { token: compact(AVA.deviceId).repeat(2), user_id: a, environment: "production", platform: "apns" });
  await put("clearlist_push_devices", { token: compact(KAI.deviceId).repeat(2), user_id: k, environment: "production", platform: "apns" });
  // Ava's sealed-push key (20261218140000): it must go with her device row.
  await q("INSERT INTO clearlist_push_device_keys(token, key) VALUES ($1, decode(repeat('07', 32), 'hex'))", [compact(AVA.deviceId).repeat(2)]);
  // Ava's shopping Live Activity on her phone (20261220100000), its APNs activity token carrying her user id: it must go
  // with her device row and her account. The list ids have no foreign key; the shared list is created below.
  await put("clearlist_live_activities", { user_id: a, device_token: compact(AVA.deviceId).repeat(2), activity_token: compact(a).repeat(2), kind: "shopping",
    list_ids: [ids.shared], expires_at: new Date(Date.now() + 36e5).toISOString() });
  await put("clearlist_api_usage", { user_id: a, endpoint: "parse-receipt", model: "claude-sonnet-5-5", input_tokens: 900, output_tokens: 120, latency_ms: 800,
    success: false, error_code: `bad_ocr ${email}` });
  await put("clearlist_api_usage", { user_id: k, endpoint: "parse-receipt", model: "claude-sonnet-5-5", input_tokens: 10, output_tokens: 10, latency_ms: 90, success: true });
  await put("clearlist_plan_grants", { user_id: a, tier: "pro", reason: "tester", granted_by: `operator for ${name}` });
  await put("clearlist_inbox_beta_users", { user_id: a });
  await put("clearlist_inbox_beta_users", { user_id: k });
  await put("clearlist_trip_ai_beta_users", { user_id: a });

  // Trip T: Ava owns it, Kai edits. A stop with plans by both, votes, an RSVP, activity, an invite.
  await put("grocery_lists", { id: ids.trip, user_id: a, name: `Move to ${cv("address")}`, emoji: "🧳", layout: "itinerary", event_at: "2027-03-01T08:00:00Z",
    event_end_at: "2027-03-07T18:00:00Z", event_place: cv("address"), store_name: name, place_name: cv("address"), place_address: `${cv("address")}, ${cv("postcode")}`, ...GEO,
    cloudkit_record_id: `ck-${randomUUID()}`, last_modified_by: a });
  await put("grocery_lists", { id: ids.stop, user_id: a, name: "Day one", layout: "itinerary", parent_list_id: ids.trip, sort_order_in_parent: 0, is_archived: true,
    archive_reason: "In a trip", place_name: cv("address"), place_address: cv("address"), ...GEO, last_modified_by: a });
  await q("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner',$3),($1,$4,'editor',$5)", [ids.trip, a, name, k, KAI.displayName]);
  const planA = (await put("list_items", { list_id: ids.stop, user_id: a, name: `Passport ${cv("passport")} for ${name}`, notes: `${cv("special")}; card ${cv("card")}`,
    link: `https://example.test/booking?ref=${cv("booking_ref")}&email=${email}`, place_name: cv("address"), place_address: cv("address"), ...GEO, booking_ref: cv("booking_ref"),
    added_by: name, checked_by: name, last_modified_by: a })).id;
  const planK = (await put("list_items", { list_id: ids.stop, user_id: k, name: `Lunch with ${name}`, notes: `kai typed: ${name} on ${cv("phone")}`,
    added_by: KAI.displayName, assignee_id: a, assignee_name: name, last_modified_by: k })).id;
  await put("plan_votes", { item_id: planK, list_id: ids.stop, user_id: a, voted: true });
  await put("plan_votes", { item_id: planA, list_id: ids.stop, user_id: k, voted: true });
  await q("INSERT INTO list_rsvps(list_id,user_id,status) VALUES ($1,$2,'going'),($1,$3,'going')", [ids.trip, a, k]);
  await put("list_activity", { list_id: ids.trip, user_id: a, user_name: name, action: "added", item_name: `Passport ${cv("passport")}` });
  await put("list_activity", { list_id: ids.trip, user_id: k, user_name: KAI.displayName, action: "added", item_name: `kai typed: gift for ${name}` });
  // The feed rows Kai's actions wrote about Ava: the triggers copy her display name into target_name.
  await put("list_activity", { list_id: ids.trip, user_id: k, user_name: KAI.displayName, action: "assigned", item_name: "Lunch", target_name: name });
  await put("list_activity", { list_id: ids.trip, user_id: k, user_name: KAI.displayName, action: "admin_added", target_name: name });
  const avaInvite = await put("share_invites", { list_id: ids.trip, invited_by: a, token_hash: sha("ava-invite"), role: "editor", expires_at: new Date(Date.now() + 864e5).toISOString() });
  // Join codes (20261220100100): a code Ava made for her invite (its hash only), and her own redemption attempts.
  await q("INSERT INTO clearlist_join_codes(code_hash, invite_id, created_by, expires_at) VALUES (digest('AVAJ0INC0D', 'sha256'), $1, $2, now() + interval '10 minutes')",
    [avaInvite.id, a]);
  await q("INSERT INTO clearlist_join_code_attempts(user_id) VALUES ($1), ($1)", [a]);
  await put("clearlist_list_notifications", { list_id: ids.trip, actor_id: a, kind: "given" }).catch(e => w.skipped.push(e.message));
  await put("trip_admins", { trip_id: ids.trip, user_id: k, granted_by: a });

  // List G: Kai owns it, Ava edits and has typed on it.
  await put("grocery_lists", { id: ids.shared, user_id: k, name: "Flat shop", list_type: "general", last_modified_by: k,
    layout: "project", project_type: "general", project_budget_minor: 20000, project_budget_currency: "GBP" }); // a project (20261223100000)
  await q("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner',$3),($1,$4,'editor',$5)", [ids.shared, k, KAI.displayName, a, name]);
  await put("list_items", { list_id: ids.shared, user_id: a, name: `Milk for ${name}, ${cv("address")}`, notes: cv("special"),
    facts: { v: 1, summary: `For ${name}`, fields: [{ id: "f1", label: "Deliver to", kind: "text", text: cv("address"), basis: "you" }] }, added_by: name, last_modified_by: a });
  await put("list_items", { list_id: ids.shared, user_id: k, name: `kai typed: cake for ${name}`, added_by: KAI.displayName, last_modified_by: k });
  // Kai's items that Ava ticked and crossed out last: checked_by and crossed_out_by carry her name with no id beside it.
  // Since 20261219100100 the server also keeps who ticked by id (checked_by_id).
  const bread = (await put("list_items", { list_id: ids.shared, user_id: k, name: "Bread", added_by: KAI.displayName, is_checked: true, checked_at: new Date().toISOString(),
    checked_by: name, checked_by_id: a, last_modified_by: a })).id;
  await put("list_items", { list_id: ids.shared, user_id: k, name: "Eggs", added_by: KAI.displayName, crossed_out_at: new Date().toISOString(), crossed_out_by: name,
    last_modified_by: a });
  // List Rules (20261219100100): Kai's items Ava removed and has a pending tick on, and Kai's review of her tick (P6).
  await put("list_items", { list_id: ids.shared, user_id: k, name: "Jam", added_by: KAI.displayName, deleted_at: new Date().toISOString(),
    removed_at: new Date().toISOString(), removed_by: a, removed_kind: "removed", last_modified_by: k });
  await put("list_items", { list_id: ids.shared, user_id: k, name: "Tea", added_by: KAI.displayName, tick_pending_by: a, tick_pending_at: new Date().toISOString(),
    tick_pending_name: name, last_modified_by: k });
  await put("clearlist_tick_reviews", { list_id: ids.shared, item_id: bread, ticker_id: a, reviewer_id: k, outcome: "confirmed" });
  await put("share_invites", { list_id: ids.shared, invited_by: k, token_hash: sha("kai-invite"), role: "editor", used_by: a, used_at: new Date().toISOString(), expires_at: new Date(Date.now() + 864e5).toISOString() })
    .catch(e => w.skipped.push(e.message));
  // Ava's own list, shared with nobody.
  await put("grocery_lists", { id: ids.mine, user_id: a, name: `${name}'s list`, list_type: "general", last_modified_by: a });
  // Links Ava made from Kai's project (20261223100000): to her own list, which goes with her, and to the trip, which stays.
  await put("project_links", { project_id: ids.shared, target_list_id: ids.mine, role: "shopping", created_by: a });
  await put("project_links", { project_id: ids.shared, target_list_id: ids.trip, role: "itinerary", created_by: a });
  await q("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'owner',$3)", [ids.mine, a, name]);
  // What the trip hub stores (20261228100000): on the shared trip, which stays, and on a plan there.
  await q("UPDATE grocery_lists SET travellers = 2, stay_draft = $2 WHERE id = $1", [ids.trip, JSON.stringify({ v: 1, bases: [{ name: `Near ${cv("address")}` }] })]);
  await q("UPDATE list_items SET cancel_by = '2027-05-01 18:00 Europe/Rome' WHERE id = $1", [planA]);
  await put("list_items", { list_id: ids.mine, user_id: a, name: cv("loyalty"), notes: cv("dob"), last_modified_by: a });

  // Recipes: Ava authors a public recipe, Kai imports it into G.
  const recipe = await put("recipes", { author_id: a, title: `${name}'s curry`, description: `by ${email}`, source_url: `https://example.test/r?u=${email}`, is_public: true,
    share_code: "AVACURRY1", tags: [name] });
  await put("recipe_ingredients", { recipe_id: recipe.id, name: `ghee from ${name}`, normalized_name: "ghee", quantity: 1, sort_order: 0 });
  await put("recipe_imports", { recipe_id: recipe.id, user_id: k, list_id: ids.shared });
  // Its structured document (20261226100000), and cooking on Kai's project (20261226110000): a session she started, live, and one of
  // Kai's, over, in which she cooked. Hers goes with her account; his stays, with her place and her tap unsigned.
  await put("recipe_documents", { recipe_id: recipe.id, document: JSON.stringify({ dietary: [{ from: "person", text: `${name} is coeliac` }], title: `${name}'s curry`, version: 1 }) });
  const until = new Date(Date.now() + 864e5).toISOString();
  const hers = await put("cooking_sessions", { project_id: ids.shared, started_by: a, plan: JSON.stringify({ dishes: [{ title: `${name}'s curry` }] }), expires_at: until });
  const his = await put("cooking_sessions", { project_id: ids.shared, started_by: k, plan: "{}", expires_at: until, ended_at: new Date().toISOString() });
  for (const session of [hers, his]) {
    await put("cooking_cooks", { session_id: session.id, position: 0, user_id: a });
    await put("cooking_events", { session_id: session.id, seq: 1, id: id(session === hers ? 530 : 531), kind: "started", step: "a/chop", at: 1797900000, by_user: a });
  }

  // Bills on G: a scanned bill Ava paid, split with Kai and a guest; a bill Kai made with Ava as a guest line by name.
  await put("bills", { id: ids.bill, list_id: ids.shared, created_by: a, source: "scan", currency: "GBP", merchant: `Dishoom ${cv("booking_ref")}`, last_modified_by: a });
  const pAva = await put("bill_participants", { id: randomUUID(), bill_id: ids.bill, user_id: a, name: name, position: 0, last_modified_by: a });
  const pKai = await put("bill_participants", { id: randomUUID(), bill_id: ids.bill, user_id: k, position: 1, last_modified_by: k });
  const pGuest = await put("bill_participants", { id: randomUUID(), bill_id: ids.bill, name: `kai typed: ${name}`, position: 2, last_modified_by: k });
  await put("bill_participants", { id: randomUUID(), bill_id: ids.bill, name: `${name} (mum)`, position: 3, last_modified_by: a });
  const l1 = await put("bill_lines", { id: randomUUID(), bill_id: ids.bill, name: `Wine for ${name} ${cv("card")}`, quantity: 1, total_minor: 2400, position: 0, last_modified_by: a });
  const l2 = await put("bill_lines", { id: randomUUID(), bill_id: ids.bill, name: `kai typed: ${name}'s starter`, quantity: 1, total_minor: 600, position: 1, last_modified_by: k });
  for (const [l, p] of [[l1, pAva], [l1, pKai], [l2, pAva], [l2, pKai], [l2, pGuest]]) await put("bill_claims", { line_id: l.id, participant_id: p.id, parts: 1, last_modified_by: p === pAva ? a : k });
  await q("UPDATE bills SET payer_participant_id = $2 WHERE id = $1", [ids.bill, pAva.id]);
  await put("bill_settlements", { id: randomUUID(), list_id: ids.shared, bill_id: ids.bill, from_user_id: k, to_user_id: a, amount_minor: 1500, currency: "GBP", created_by: k, status: "confirmed",
    confirmed_by: a, confirmed_at: new Date().toISOString(), last_modified_by: a });
  await put("bill_settlements", { id: randomUUID(), list_id: ids.shared, bill_id: ids.bill, from_user_id: a, to_user_id: k, amount_minor: 300, currency: "GBP", created_by: a, last_modified_by: a });
  await put("bill_settlements", { id: randomUUID(), list_id: ids.shared, from_guest: `kai typed: ${name}`, to_user_id: k, amount_minor: 100, currency: "GBP", created_by: k, last_modified_by: k })
    .catch(e => w.skipped.push(e.message));
  await put("bill_recurrences", { id: randomUUID(), list_id: ids.shared, created_by: a, name: "Cleaner", currency: "GBP", amount_minor: 4000, repeats: "monthly", anchor_date: "2027-01-01",
    payer_guest: `${cv("name").split(" ")[1]} family`, shares: [{ user_id: k, weight: 1, parts: 720720 }], last_modified_by: a });
  await put("bill_settlements", { id: randomUUID(), list_id: ids.shared, bill_id: ids.bill, from_user_id: k, to_guest: `${name} (mum)`, amount_minor: 200, currency: "GBP", created_by: a, last_modified_by: a });
  await put("bill_recurrences", { id: randomUUID(), list_id: ids.shared, created_by: a, name: `Rent ${name}`, currency: "GBP", amount_minor: 90000, repeats: "monthly",
    anchor_date: "2027-01-01", payer_user_id: a, shares: [{ user_id: a, weight: 1, parts: 360360 }, { user_id: k, weight: 1, parts: 360360 }], last_modified_by: a });

  // Trip AI: a shared session of Ava's on T, with suggestions and Kai's vote.
  await put("trip_ai_consents", { trip_id: ids.trip, user_id: a, mode: "shared", policy_version: 1 });
  await put("clearlist_ai_consents", { user_id: a, feature: "assistant", version: 1 });
  await put("clearlist_ai_list_locks", { user_id: a, list_id: ids.shared, state: "open" });
  await put("clearlist_ai_list_menu", { user_id: a, list_id: ids.shared, position: 1, name: `For ${name}`, kind: "gift", words: [name], shared: true, sensitive: false });
  const run = await put("trip_ai_runs", { trip_id: ids.trip, user_id: a, mode: "shared", consent: "once", policy_version: 1, status: "ready",
    consent_expires_at: new Date(Date.now() + 3e5).toISOString(), scope: { note: `${name} at ${cv("address")}` }, preferences: { diet: cv("special") },
    snapshot_hash: sha("snap") }).catch(e => w.skipped.push(e.message));
  const sug = await put("trip_ai_suggestions", { trip_id: ids.trip, run_id: run?.id ?? null, mode: "shared", list_id: ids.stop,
    name: `Dinner near ${cv("address")}`, reason: `for ${name}`, category: "food", zone: "Europe/Rome", travel_mode: "walk", transport: "walk",
    place_name: cv("address"), place_address: cv("address"), ...GEO, decided_by: a }).catch(e => w.skipped.push(e.message));
  if (sug) {
    await put("trip_ai_votes", { suggestion_id: sug.id, user_id: k, revision: 1, value: "yes" }).catch(e => w.skipped.push(e.message));
    await put("trip_ai_votes", { suggestion_id: sug.id, user_id: a, revision: 1, value: "no" }).catch(e => w.skipped.push(e.message));
  }
  await put("trip_ai_suggestions", { trip_id: ids.trip, mode: "local", owner_user_id: a, list_id: ids.stop, name: `Private idea for ${name}`, reason: cv("special"), category: "food",
    zone: "Europe/Rome", travel_mode: "walk", transport: "walk" }).catch(e => w.skipped.push(e.message));

  // Platform: storage objects, one of each kind.
  await q("INSERT INTO storage.buckets(id,name,public) VALUES ('receipts','receipts',false),('avatars','avatars',true) ON CONFLICT DO NOTHING");
  await q("INSERT INTO storage.objects(bucket_id,name,owner,owner_id) VALUES ('receipts',$1,$2,$3),('avatars',$4,NULL,NULL),('avatars',$5,$2,$3),('receipts',$6,NULL,NULL)",
    [`${a}/scan-1.jpg`, a, a, `${a}/avatar.jpg`, `me-${compact(a)}.jpg`, `${a}/scan-9.jpg`]);
  await q("INSERT INTO storage.objects(bucket_id,name,owner,owner_id) VALUES ('receipts',$1,$2::uuid,$2::text)", [`${k}/kai-scan.jpg`, k]).catch(e => w.skipped.push(e.message));
  await q("INSERT INTO clearlist_apple_cache(key,value,expires_at) VALUES ($1,$2,$3)",
    [`geocode:v1:${sha("hmac")}`, JSON.stringify({ results: [{ name: cv("address"), postcode: cv("postcode") }] }), new Date(Date.now() + 864e5).toISOString()]);

  await seedInbox(w, ids, { retentionDays, endedImports });
  return ids;
}

/** Ava's inbox (and a small one for Kai): imports of every state, derived data, rules, entities, keys, usage and objects. */
async function seedInbox(w, ids, { retentionDays, endedImports }) {
  const { put, q, storage } = w;
  const a = AVA.userId, k = KAI.userId, name = AVA.displayName, email = cv("email");
  await put("inbox_settings", { owner_id: a, smart_filing: true, retention_days: retentionDays, consent_version: 1, consent_at: new Date().toISOString() });
  await put("inbox_settings", { owner_id: k, smart_filing: true });
  await put("inbox_notify_prefs", { owner_id: a, time_zone: AVA.timeZone });
  const key = await put("inbox_capture_keys", { owner_id: a, key_hash: sha("ava-key"), platform: "ios", device_id: AVA.deviceId, label: `${name}'s iPhone`.slice(0, 60) });
  const kaiKey = await put("inbox_capture_keys", { owner_id: k, key_hash: sha("kai-key"), platform: "ios", device_id: KAI.deviceId, label: "Kai phone" });
  const body = `Booking ${cv("booking_ref")} for ${name}. Contact ${email}, ${cv("phone")}. Card ${cv("card")}. ${cv("address")}, ${cv("postcode")}. ${cv("special")}.`;
  const end = endedImports ? { resolved_at: new Date().toISOString() } : {};
  const imp = (row, owner = a) => put("inbox_imports", { owner_id: owner, capture_id: randomUUID(), item_id: randomUUID(), channel: "ios_share", kind: "text", status: "filed",
    content_hash: sha(randomUUID()), device_id: owner === a ? AVA.deviceId : KAI.deviceId, capture_key_id: owner === a ? key.id : kaiKey.id, ...end, ...row });

  const text = await imp({ text_body: body, source: { name: `${name} confirmation`, title: `Trip for ${name}`, source_title: email, source_url: `https://example.test/?e=${email}`,
    time_zone: AVA.timeZone, locale: "en-GB" }, url: null });
  const link = await imp({ kind: "url", text_body: null, url: `https://example.test/ticket?pnr=${cv("booking_ref")}&email=${email}`, source: { name: name } });
  const file = await imp({ kind: "file", text_body: null, source: { name: `${name} boarding pass.pdf` } });
  const live = await imp({ status: "needs_review", resolved_at: null, text_body: `still in review: ${body}`, source: { name } });
  const att = await put("inbox_attachments", { import_id: file.id, owner_id: a, sniffed_mime: "application/pdf", declared_mime: "application/pdf", byte_size: 1000,
    sha256: sha("pdf"), sidecar_text: body });
  await q("INSERT INTO storage.objects(bucket_id,name,owner,owner_id) VALUES ('inbox-private',$1,NULL,NULL)", [att.object_path]);
  const att2 = await put("inbox_attachments", { import_id: live.id, owner_id: a, sniffed_mime: "image/jpeg", declared_mime: "image/jpeg", byte_size: 999, sha256: sha("jpg"), sidecar_text: `still in review: ${body}` });
  await q("INSERT INTO storage.objects(bucket_id,name,owner,owner_id) VALUES ('inbox-private',$1,NULL,NULL)", [att2.object_path]);
  // An object under her prefix that no attachment names, and another under Kai's.
  await q("INSERT INTO storage.objects(bucket_id,name,owner,owner_id) VALUES ('inbox-private',$1,NULL,NULL),('inbox-private',$2,NULL,NULL)",
    [`${a}/${randomUUID()}/${randomUUID()}`, `${k}/${randomUUID()}/${randomUUID()}`]);
  storage.bytes.set(`inbox-private/${att.object_path}`, new Uint8Array([1]));

  // The draft as the booking schema writes it (a taxi from her home: its start place is her address), plus flat keys no schema has, as
  // an upper bound on what a draft could hold.
  const leg = { kind: "taxi", title: "Taxi to the airport", reference: cv("booking_ref"), number: null,
    start: { date: "2027-03-01", time: "06:00", place: cv("address"), time_zone: AVA.timeZone }, end: { date: "2027-03-01", time: "07:00", place: "Heathrow T5", time_zone: AVA.timeZone },
    price: { amount_minor: 4500, currency: "GBP" } };
  const draft = { bookings: [leg], reference: cv("booking_ref"), passenger: name, email, phone: cv("phone"), card: cv("card"), address: cv("address"), merchant: "Dishoom", total_minor: 3000 };
  const ext = await put("inbox_extractions", { import_id: text.id, owner_id: a, version: 1, kind: "model", model: "claude-sonnet-5-5", prompt_version: "booking-1",
    schema_version: "booking-v1", domain: "booking", draft,
    evidence: { "bookings[0].reference": { quote: `Booking ${cv("booking_ref")} for ${name}`, verified: true }, "bookings[0].start.place": { quote: `Pick-up ${cv("address")}, ${email}`, verified: true } },
    validation: { checked: ["reference"], note: name }, tokens_in: 100, tokens_out: 50, cost_micro_usd: 900 });
  const plan = randomUUID();
  const act = await put("inbox_actions", { import_id: text.id, owner_id: a, extraction_version: 1, kind: "trip.add_plans", state: "applied", claim_device: AVA.deviceId,
    claim_until: new Date(Date.now() + 6e4).toISOString(), payload: { new_ids: { trip: randomUUID(), plans: [plan] }, new_trip: { title: `Trip for ${name}`, destination: cv("address") }, plans: [{ kind: "flight", title: `${name} ${cv("booking_ref")} ${cv("phone")}` }] },
    match: { trip: ids.trip, hint: cv("address") }, question: { ask: `Is this ${name}?` }, applied_ids: { [plan]: "sha256:0f3a9c" } });
  await put("inbox_typed_drafts", { import_id: text.id, owner_id: a, extraction_version: 1, ordinal: 0, kind: "place.save", flag: "domain:places", draft: { name: name, address: cv("address"), city: cv("postcode"), url: `https://example.test/?e=${email}` }, state: "held" }).catch(e => w.skipped.push(e.message));
  await put("inbox_jobs", { import_id: text.id, stage: "process", lane: "instant", state: "done", last_error: null, carry: { name, email } }).catch(e => w.skipped.push(e.message));
  await put("inbox_import_details", { import_id: text.id, owner_id: a, item_type: "travel", subtype: "other", cancel_by: "2027-02-27 Europe/London",
    reading: { facts: [{ plan, type: "other", title: `Taxi for ${name}`, reference: cv("booking_ref"), place: cv("address") }], shape: { input: { title: name }, result: { decision: "event" } } } });
  await put("inbox_origins", { import_id: text.id, owner_id: a, kind: "trip", target_id: ids.trip });
  await put("inbox_understandings", { import_id: text.id, owner_id: a, content_hash: sha("ava-understood"), model: "claude-haiku-5-5", prompt_version: "understand-prompt-v1",
    schema_version: "understand-schema-v1", policy_version: "ai-policy-v4", understanding: { helper: "booking", subjects: [{ title: `Taxi for ${name}`,
      facts: { v: 1, summary: `Pick-up ${cv("address")}`, fields: [{ id: "f1", label: "Reference", kind: "text", text: cv("booking_ref"), basis: "printed", said: `Booking ${cv("booking_ref")} for ${name}, ${email}` }] },
      missing: [], contradictions: [], actions: ["save"] }] } });
  await put("inbox_destinations", { action_id: act.id, import_id: text.id, owner_id: a, calendar: true, kind: "trip", target_id: ids.trip, checked: true, device: AVA.deviceId,
    calendar_outcome: "saved", calendar_at: new Date().toISOString() });
  await put("inbox_autonomy", { owner_id: a, item_type: "travel", level: "ask" });
  await put("inbox_learned_filing", { owner_id: a, enabled: false });
  const ent = await put("inbox_entities", { owner_id: a, kind: "booking", origin_import: text.id, origin_action: act.id });
  await put("inbox_entity_versions", { owner_id: a, entity_id: ent.id, import_id: text.id, extraction_version: 1, relation: "origin", version: 1, action_id: act.id,
    snapshot: { v: 1, kind: "booking", provider: ["Addison Lee"], price: null,
      legs: [{ plan, kind: "taxi", number: null, title: "Taxi to the airport", start_date: "2027-03-01", place: cv("address") }],
      reference: cv("booking_ref"), passenger: name, phone: cv("phone") }, changed: ["reference"], reasons: ["new"] });
  await put("inbox_entity_refs", { owner_id: a, entity_id: ent.id, ref_kind: "ref", ref_hash: sha(cv("booking_ref")), import_id: text.id });
  await put("inbox_events", { owner_id: a, import_id: text.id, actor: "user", event: "import.confirmed", detail: { by: name, email, phone: cv("phone") } });
  await put("inbox_events", { owner_id: a, actor: "system", event: "account.note", detail: { name, device: AVA.deviceId } });
  await put("inbox_rules", { owner_id: a, origin: "explicit", domain: "booking", signal: "merchant", value_key: "okonkwo-hale dental", label: `${name} Dental`, outcome: "file",
    fields: { list_hint: `${name}'s trips` }, counted_from: new Date().toISOString() });
  await put("inbox_rule_evidence", { owner_id: a, action_id: act.id, kind: "confirmed", domain: "booking", signal: "merchant", value_key: "okonkwo-hale dental", label: `${name} Dental`,
    outcome: "file", fields: { list_hint: name }, supports: true });
  await put("inbox_notifications", { owner_id: a, kind: "urgent", action_id: act.id, import_id: text.id, reason: "needs_review", items: 1 });
  const task = await put("clearlist_ai_tasks", { user_id: a, feature: "inbox", unit_ref: text.id, tier: "pro", lane: "instant", state: "settled", period_month: new Date().toISOString().slice(0, 8) + "01",
    ceiling_micro_usd: 5000, cost_micro_usd: 900, ended_at: new Date().toISOString() });
  await put("clearlist_ai_spend", { user_id: a, task_id: task.id, model: "claude-sonnet-5-5", mode: "standard", state: "done", max_cost_micro_usd: 5000, tokens_in: 100, tokens_out: 50,
    cost_micro_usd: 900, ended_at: new Date().toISOString() });
  await put("clearlist_inbox_ops_log", { actor: "operator", action: "flag.set", reason: "rollout", detail: { key: "ingest", from: "off", to: "beta" } });
  await put("inbox_storage_purge", { object_path: `${a}/${randomUUID()}/${randomUUID()}`, owner_id: a, reason: "retention" });

  // Kai's inbox: one import that quotes Ava (typed by Kai: his to keep) and his own file.
  const kt = await imp({ text_body: `kai typed: dinner with ${name} at 8`, source: { name: "Kai note" } }, k);
  await put("inbox_extractions", { import_id: kt.id, owner_id: k, version: 1, kind: "det", schema_version: "link-v1", domain: "link", draft: { note: `kai typed: ${name}` } });
  const kf = await imp({ kind: "file", text_body: null, source: { name: "Kai.pdf" } }, k);
  const katt = await put("inbox_attachments", { import_id: kf.id, owner_id: k, sniffed_mime: "application/pdf", declared_mime: "application/pdf", byte_size: 10, sha256: sha("kpdf"), sidecar_text: "kai file" });
  await q("INSERT INTO storage.objects(bucket_id,name) VALUES ('inbox-private',$1)", [katt.object_path]);
  ids.inbox = { text: text.id, link: link.id, file: file.id, live: live.id, att: att.id, att2: att2.id, kaiAtt: katt.id };
}

// ── Operations ──────────────────────────────────────────────────────────────────────────────────────────────────────

/** Account deletion as delete-account runs it, in its order, on the real store against the fixture (handler.ts createDeletionHandler). */
export async function deleteAccount(w, uid = AVA.userId) {
  const store = supabaseDeletionStore({
    rpc: (fn, args) => w.client.rpc(fn, args),
    from: table => ({
      upsert: async (row) => { await w.q("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,$3) ON CONFLICT DO NOTHING", [row.request_hash, row.user_id, row.phase]); return { error: null }; },
      update: row => ({ eq: async (_c, v) => { await w.q("UPDATE clearlist_account_deletions SET phase=$1, user_id=$2 WHERE request_hash=$3", [row.phase, row.user_id, v]); return { error: null }; } }),
    }),
    auth: {
      getUser: async () => ({ data: { user: { id: uid } }, error: null }),
      admin: { signOut: async () => ({ error: null }), deleteUser: async id2 => { await w.q("DELETE FROM auth.users WHERE id = $1", [id2]); return { error: null }; } },
    },
    storage: w.storage,
  });
  const proof = sha("proof");
  await store.remember(proof, uid);
  await store.signOut("jwt", uid);
  await store.removeStorage(uid);
  await store.handOverSharedItems(uid);
  await store.releaseBills(uid);
  await store.deleteUser(uid);
  await store.finish(proof);
}

export const deleteMyData = w => w.call(AVA.userId, "inbox_delete_my_data");
export const retention = async (w, at) => (await w.q("SELECT public.clearlist_inbox_retention_purge($1::timestamptz) AS r", [at.toISOString()])).rows[0].r;

// ── Inventory and scanning ──────────────────────────────────────────────────────────────────────────────────────────

/** Every base table of [SCHEMAS] with its columns and primary key: [{schema, table, columns: [{name, type}], pk}]. */
export async function inventory(w) {
  const cols = (await w.q(`SELECT c.table_schema s, c.table_name t, c.column_name n, c.data_type ty, c.udt_name u
    FROM information_schema.columns c JOIN information_schema.tables tb ON tb.table_schema = c.table_schema AND tb.table_name = c.table_name AND tb.table_type = 'BASE TABLE'
    WHERE c.table_schema = ANY($1) ORDER BY 1, 2, c.ordinal_position`, [SCHEMAS])).rows;
  const pks = (await w.q(`SELECT n.nspname s, c.relname t, array_agg(a.attname ORDER BY a.attnum) cols FROM pg_index i JOIN pg_class c ON c.oid = i.indrelid
    JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = ANY(i.indkey) WHERE i.indisprimary AND n.nspname = ANY($1) GROUP BY 1, 2`, [SCHEMAS])).rows;
  const out = new Map();
  for (const c of cols) {
    const key = `${c.s}.${c.t}`;
    if (!out.has(key)) out.set(key, { schema: c.s, table: c.t, columns: [], pk: pks.find(p => p.s === c.s && p.t === c.t)?.cols ?? [] });
    out.get(key).columns.push({ name: c.n, type: c.ty === "ARRAY" ? `${c.u}` : c.ty,
      textlike: c.ty === "ARRAY" ? ["_text", "_varchar"].includes(c.u) : TEXTLIKE.has(c.ty) });
  }
  return [...out.values()];
}

/** Ava's identifiers, in every form a column might hold them. */
const ID_FORMS = [AVA.userId, compact(AVA.userId), AVA.deviceId, compact(AVA.deviceId)];
const idKind = s => { const t = s.toLowerCase(); return [[AVA.userId, "user_id"], [compact(AVA.userId), "user_id"], [AVA.deviceId, "device_id"], [compact(AVA.deviceId), "device_id"]].filter(([f]) => t.includes(f)).map(([, n]) => n); };
const asText = v => typeof v === "string" ? v : JSON.stringify(v) ?? "";

/** Who a row belongs to for classification: "kai" (typed by the stayer), "live" (an import still in review) or "ava". */
const originOf = row => {
  const t = JSON.stringify(row);
  return t.includes(MARK_KAI) ? "kai" : t.includes(MARK_LIVE) ? "live" : "ava";
};

/**
 * Scans every cell of every table for Ava's canaries (text-like and JSON columns) and, with [ids], her ids (any column).
 * [scope] limits the tables ("schema.table" -> boolean). Returns Map "schema.table.column#origin" -> {kinds, ids, rows, sample}.
 */
export async function scan(w, inv, { personas = ["ava"], scope = () => true, ids = true } = {}) {
  const found = new Map();
  for (const t of inv) {
    if (!scope(`${t.schema}.${t.table}`)) continue;
    const rows = (await w.q(`SELECT to_jsonb(x) AS r FROM ${t.schema}.${t.table} x`)).rows;
    for (const { r } of rows) {
      const origin = originOf(r);
      for (const col of t.columns) {
        const v = r[col.name];
        if (v === null || v === undefined) continue;
        const text = asText(v);
        const kinds = col.textlike ? findLeaks(text, { personas }).leaks.map(l => l.kind) : [];
        const idk = ids ? idKind(text) : [];
        if (!kinds.length && !idk.length) continue;
        const key = `${t.schema}.${t.table}.${col.name}#${origin}`;
        const e = found.get(key) ?? { kinds: new Set(), ids: new Set(), rows: 0, sample: text.slice(0, 90) };
        kinds.forEach(x => e.kinds.add(x)); idk.forEach(x => e.ids.add(x)); e.rows += 1;
        found.set(key, e);
      }
    }
  }
  return found;
}

/** Whether [hit] (a scan) holds a canary in column [col] ("schema.table.column") on a row the leaver wrote. */
export const holds = (hit, col) => (hit.get(`${col}#ava`)?.kinds.size ?? 0) > 0;

/** The primary keys of every row that holds a canary or id of Ava, per table: Map "schema.table" -> Set of key strings. */
export async function leaverRows(w, inv, { onlyAva = false } = {}) {
  const out = new Map();
  for (const t of inv) {
    if (!t.pk.length) continue;
    const set = new Set();
    for (const { r } of (await w.q(`SELECT to_jsonb(x) AS r FROM ${t.schema}.${t.table} x`)).rows) {
      const hit = t.columns.some(c => r[c.name] != null && ((c.textlike && findLeaks(asText(r[c.name]), { personas: ["ava"] }).leaks.length) || idKind(asText(r[c.name])).length));
      if (hit && (!onlyAva || originOf(r) === "ava")) set.add(t.pk.map(p => r[p]).join("|"));
    }
    if (set.size) out.set(`${t.schema}.${t.table}`, set);
  }
  return out;
}

/** Rows of Ava's that still exist (by primary key) and whether each still holds a canary or id: {table: {before, after, withData}}. */
export async function survivors(w, inv, before) {
  const out = {};
  for (const t of inv) {
    const was = before.get(`${t.schema}.${t.table}`);
    if (!was) continue;
    const rows = (await w.q(`SELECT to_jsonb(x) AS r FROM ${t.schema}.${t.table} x`)).rows;
    let after = 0, withData = 0;
    for (const { r } of rows) {
      const key = t.pk.map(p => r[p]).join("|");
      if (!was.has(key)) continue;
      after += 1;
      if (t.columns.some(c => r[c.name] != null && ((c.textlike && findLeaks(asText(r[c.name]), { personas: ["ava"] }).leaks.length) || idKind(asText(r[c.name])).length))) withData += 1;
    }
    if (after) out[`${t.schema}.${t.table}`] = { before: was.size, after, withData };
  }
  return out;
}

// ── Filling every column ────────────────────────────────────────────────────────────────────────────────────────────

/** Columns the salt leaves alone: assignee_name follows assignee_id (a trigger derives it; the hand-written seed sets both); invite tokens are hashes. */
export const SALT_SKIP = new Set(["public.list_items.assignee_name", "public.share_invites.token_hash", "public.share_invites.token"]);
const ROTATION = ["name", "email", "phone", "address", "postcode", "passport", "card", "iban", "booking_ref", "ticket", "loyalty", "vehicle", "ip", "dob", "special"];

/**
 * The columns of [inv] that no row of Ava's holds a canary in, after seed(). For each, tries to write a canary into
 * Ava's rows; returns {filled: [...], refused: {col: reason}}. A refusal is the database saying the column cannot hold
 * free text (a code-only CHECK, a trigger), recorded as such.
 */
export async function salt(w, inv, before) {
  const hit = await scan(w, inv);
  const filled = [], refused = {};
  let n = 0;
  for (const t of inv) {
    const mine = before.get(`${t.schema}.${t.table}`);
    if (!mine || t.schema !== "public") continue;
    for (const col of t.columns) {
      if (!col.textlike || t.pk.includes(col.name) || SALT_SKIP.has(`${t.schema}.${t.table}.${col.name}`) || holds(hit, `${t.schema}.${t.table}.${col.name}`)) continue;
      const kind = ROTATION[n++ % ROTATION.length];
      const value = `${cv(kind)} ${AVA.displayName}`;
      const target = `${t.schema}.${t.table}`;
      const keyExpr = t.pk.map(p => `${p}::text`).join(" || '|' || ");
      const keys = [...mine];
      const uniq = "$2::text || ' ' || substr(md5(random()::text), 1, 6)";
      const setSql = col.type === "jsonb" ? `${col.name} = CASE WHEN jsonb_typeof(${col.name}) = 'object' THEN ${col.name} || jsonb_build_object('gdpr', $2::text)
          WHEN jsonb_typeof(${col.name}) = 'array' THEN ${col.name} ELSE to_jsonb($2::text) END`
        : col.type === "json" ? `${col.name} = to_json($2::text)`
        : col.type.startsWith("_") ? `${col.name} = ARRAY[$2::text]` : `${col.name} = ${uniq}`;
      try {
        await w.q("BEGIN");
        const r = await w.q(`UPDATE ${target} SET ${setSql} WHERE (${keyExpr}) = ANY($1::text[])`, [keys, value]);
        await w.q("COMMIT");
        if (r.affectedRows === 0) { refused[`${target}.${col.name}`] = "no row of the leaver's"; continue; }
        filled.push(`${target}.${col.name}`);
      } catch (e) {
        await w.q("ROLLBACK");
        refused[`${target}.${col.name}`] = String(e.message).replace(/\s+/g, " ").slice(0, 140);
      }
    }
  }
  return { filled, refused };
}

/** Text-like columns with no canary in any row, after seeding and salting: [{key, reason}]. */
export async function coverage(w, inv) {
  const hit = await scan(w, inv);
  return inv.filter(t => t.schema !== "auth" || t.table === "users")
    .flatMap(t => t.columns.filter(c => c.textlike && !holds(hit, `${t.schema}.${t.table}.${c.name}`)).map(c => `${t.schema}.${t.table}.${c.name}`));
}
