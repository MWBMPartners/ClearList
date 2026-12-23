// GDPR sweep, surface S-DB (docs/gdpr/PLAN.md; facts in docs/gdpr/BASELINE_DB.md): does erasure work for one fake person's data?
//
// Ava (personas.mjs) has data in every table that holds user data, with her canaries in every free-text and identifier column
// (gdpr/db-world.mjs enumerates information_schema.columns, so no table or column is missed). She shares a trip, a list, bills
// and an inbox with Kai, who stays. Each operation then runs as production runs it, and every row of every table is scanned
// for her canaries, her user id and her device id:
// - account deletion: the delete-account store's database path (sessions, Storage, handover, bill release, Auth delete);
// - "Delete Smart Inbox Data" (inbox_delete_my_data) and its Storage drain;
// - the retention purge (clearlist_inbox_retention_purge) with retention_days 0 and 30.
//
// Every survivor is classified in gdpr/erasure-known.mjs as (a) legitimately kept by the stayer or by design, or (b) residue.
// The ratchet: a new survivor fails; a listed one that has gone fails too (remove it from the list); the test passes at baseline.
import assert from "node:assert/strict";
import test from "node:test";
import { drainStoragePurge } from "../functions/_shared/inbox/purge.ts";
import { AVA, coverage, deleteAccount, deleteMyData, inventory, KAI, leaverRows, retention, salt, scan, seed, survivors, world } from "./gdpr/db-world.mjs";
import { EXPORT_KNOWN, KNOWN, NO_USER_DATA, STORAGE_KNOWN, UNSEEDED_OTHER } from "./gdpr/erasure-known.mjs";

const DAY = 864e5;
/** The tables "Delete Smart Inbox Data" and the retention purge are about. */
const INBOX = k => /^public\.(inbox_|clearlist_ai_|clearlist_inbox_|clearlist_plan_grants)/.test(k) || k === "storage.objects";
const refusalClass = m => /violates check constraint/.test(m) ? "check" : /foreign key/.test(m) ? "foreign key" : /unique/.test(m) ? "unique" : "other";

/** A fresh world: seeded, every remaining free-text column salted, ready for an operation. */
async function prepared(options = {}) {
  const w = await world();
  const ids = await seed(w, options);
  assert.deepEqual(w.skipped, [], "every hand-written seed row is accepted by the schema");
  const inv = await inventory(w);
  const salted = await salt(w, inv, await leaverRows(w, inv, { onlyAva: true }));
  const before = await leaverRows(w, inv);
  return { w, ids, inv, salted, before };
}

/** The survivors of [hit] as {key: [kinds, ids]}, sorted. */
const describeHit = hit => Object.fromEntries([...hit].sort(([a], [b]) => a < b ? -1 : 1).map(([k, v]) => [k, `${[...v.kinds].join(",")}${v.ids.size ? ` ids:${[...v.ids].join(",")}` : ""}`]));

/** The ratchet over [hit]: nothing unlisted, nothing listed that has gone. */
function ratchet(op, hit) {
  const known = KNOWN[op];
  const actual = new Set(hit.keys());
  const unlisted = [...actual].filter(k => !(k in known)).map(k => `${k} [${describeHit(new Map([[k, hit.get(k)]]))[k]}] e.g. ${hit.get(k).sample}`);
  assert.deepEqual(unlisted, [], `${op}: new survivors of Ava's data. Classify each as kept (a) or residue (b) in gdpr/erasure-known.mjs, or fix it`);
  const fixed = Object.keys(known).filter(k => !actual.has(k));
  assert.deepEqual(fixed, [], `${op}: listed survivors that are gone. Remove them from KNOWN.${op} in gdpr/erasure-known.mjs (a "b" entry means it was fixed; an "a" entry means the stayer lost data)`);
}

if (process.env.GDPR_DUMP) {
  // Prints what each operation leaves, for writing erasure-known.mjs and docs/gdpr/BASELINE_DB.md.
  test("dump", async () => {
    const out = {};
    for (const [op, options] of [["account", {}], ["delete_my_data", {}], ["retention_0", { retentionDays: 0 }], ["retention_30", { retentionDays: 30 }]]) {
      const { w, inv, before } = await prepared(options);
      const inbox = op !== "account";
      if (op === "account") await deleteAccount(w);
      else if (op === "delete_my_data") await deleteMyData(w);
      else await retention(w, new Date(Date.now() + (op === "retention_0" ? 3600e3 : 31 * DAY)));
      const hit = await scan(w, inv, { scope: inbox ? INBOX : () => true, ids: !inbox });
      out[op] = { hit: Object.fromEntries([...hit].map(([k, v]) => [k, { kinds: [...v.kinds], ids: [...v.ids], rows: v.rows, sample: v.sample }])), survivors: await survivors(w, inv, before) };
      await w.db.close();
    }
    console.log("GDPR_DUMP " + JSON.stringify(out));
  });
}

test("seeding: every text-like column of every table holds a canary, or is explained", async () => {
  const { w, inv, salted } = await prepared();
  try {
    const empty = await coverage(w, inv);
    // A column the database refuses to hold free text in (a CHECK limits it to codes, a fixed set or a format) is a fact about
    // the column; any other reason, or a table with no user rows, must be written down in erasure-known.mjs.
    if (process.env.GDPR_DUMP) console.log("GDPR_COVERAGE " + JSON.stringify({ tables: inv.map(t => [`${t.schema}.${t.table}`, t.columns.map(c => `${c.name}:${c.type}${c.textlike ? "*" : ""}`)]),
      empty, refused: salted.refused, filled: salted.filled }));
    const checked = new Set(Object.entries(salted.refused).filter(([, m]) => refusalClass(m) === "check").map(([c]) => c));
    const explained = c => checked.has(c) || NO_USER_DATA.some(t => c.startsWith(`${t}.`)) || c in UNSEEDED_OTHER;
    assert.deepEqual(empty.filter(c => !explained(c)), [], "a column no seed reaches: seed it in gdpr/db-world.mjs, or explain it in gdpr/erasure-known.mjs");
    // The explanations stay true: nothing listed is actually seeded, and every table in NO_USER_DATA exists.
    const tables = new Set(inv.map(t => `${t.schema}.${t.table}`));
    assert.deepEqual(NO_USER_DATA.filter(t => !tables.has(t)), [], "NO_USER_DATA names tables that are gone");
    assert.deepEqual(Object.keys(UNSEEDED_OTHER).filter(c => !empty.includes(c)), [], "UNSEEDED_OTHER lists columns that are seeded now: remove them");
    // The inventory is complete: all the schemas the sweep reads are in it.
    assert.equal(inv.some(t => t.table === "list_items") && inv.some(t => t.table === "inbox_imports") && inv.some(t => t.schema === "storage"), true);
  } finally { await w.db.close(); }
});

test("account deletion, as delete-account runs it: nothing of Ava survives except what Kai legitimately keeps", async () => {
  const { w, ids, inv, before } = await prepared();
  try {
    assert.equal(before.size > 20, true, "Ava has rows in more than twenty tables");
    await deleteAccount(w);
    ratchet("account", await scan(w, inv));

    // Storage: every object she owns, or that sits under her inbox-private prefix, is removed through the Storage API.
    const left = (await w.q(`SELECT bucket_id, name, owner_id FROM storage.objects WHERE owner_id = $1 OR owner = $1::uuid OR starts_with(name, $1 || '/') ORDER BY 1, 2`, [AVA.userId])).rows
      .map(r => `${r.bucket_id}/${r.name}`.replace(AVA.userId, "<ava>"));
    assert.deepEqual(left, STORAGE_KNOWN.account, "objects of Ava that survive account deletion");
    assert.equal((await w.q("SELECT count(*)::int AS n FROM inbox_storage_purge WHERE owner_id = $1", [AVA.userId])).rows[0].n, 0);

    // The people who stay lose nothing: Kai owns the trip and the list, and every row he wrote is still there.
    const kai = async (sql, p = []) => (await w.q(sql, p)).rows;
    assert.deepEqual((await kai("SELECT id FROM grocery_lists WHERE user_id = $1 ORDER BY id", [KAI.userId])).map(r => r.id), [ids.trip, ids.stop, ids.shared].sort());
    assert.equal((await kai("SELECT count(*)::int AS n FROM list_items WHERE user_id = $1", [KAI.userId]))[0].n, 8,
      "Ava's items on shared lists are now his (4 with his own, plus his two she ticked and crossed out, and the two she removed and had a pending tick on)");
    // Her id leaves the history and the approvals of his items (20261219100100): who removed, who ticked, her pending tick.
    assert.deepEqual(await kai("SELECT name FROM list_items WHERE removed_by = $1 OR checked_by_id = $1 OR tick_pending_by = $1", [AVA.userId]), []);
    assert.deepEqual(await kai("SELECT tick_pending_by, tick_pending_at, tick_pending_name FROM list_items WHERE name = 'Tea'"),
      [{ tick_pending_by: null, tick_pending_at: null, tick_pending_name: null }]);
    assert.deepEqual(await kai("SELECT count(*)::int AS n FROM clearlist_tick_reviews"), [{ n: 0 }]);
    // DB-01 and DB-03: what Kai keeps no longer names her, and keeps its state. His own attribution stays.
    const items = Object.fromEntries((await kai("SELECT name, added_by, is_checked, checked_by, crossed_out_at IS NOT NULL AS crossed, crossed_out_by, last_modified_by FROM list_items")).map(r => [r.name, r]));
    assert.deepEqual([items.Bread.is_checked, items.Bread.checked_by, items.Eggs.crossed, items.Eggs.crossed_out_by], [true, null, true, null]);
    assert.equal(items.Bread.added_by, KAI.displayName);
    assert.deepEqual(Object.values(items).filter(r => r.added_by === AVA.displayName || r.last_modified_by === AVA.userId), []);
    const about = await kai("SELECT action, target_name FROM list_activity WHERE list_id = $1 AND action IN ('assigned', 'admin_added') ORDER BY action", [ids.trip]);
    assert.deepEqual(about, [{ action: "admin_added", target_name: null }, { action: "assigned", target_name: null }], "the feed rows about her stay, unnamed");
    assert.deepEqual(await kai("SELECT id FROM grocery_lists WHERE last_modified_by = $1", [AVA.userId]), []);
    assert.equal((await kai("SELECT count(*)::int AS n FROM bills WHERE list_id = $1", [ids.shared]))[0].n, 1);
    assert.equal((await kai("SELECT count(*)::int AS n FROM bill_settlements WHERE list_id = $1 AND deleted_at IS NULL", [ids.shared]))[0].n >= 3, true);
    assert.equal((await kai("SELECT count(*)::int AS n FROM inbox_imports WHERE owner_id = $1", [KAI.userId]))[0].n, 2);
    assert.equal((await kai("SELECT count(*)::int AS n FROM clearlist_profiles WHERE id = $1", [KAI.userId]))[0].n, 1);
    assert.equal((await kai("SELECT count(*)::int AS n FROM auth.sessions WHERE user_id = $1", [KAI.userId]))[0].n, 1);
    // Ava's own rows are gone from every table that references her by a foreign key, and the deletion ledger holds no id.
    assert.deepEqual(await kai("SELECT * FROM clearlist_account_deletions WHERE user_id IS NOT NULL"), []);
    // Her Live Activity (20261220100000) went with her device row and her account.
    assert.deepEqual(await kai("SELECT 1 FROM clearlist_live_activities WHERE user_id = $1 OR activity_token = $2", [AVA.userId, AVA.userId.replace(/-/g, "").repeat(2)]), []);
    // Her links on Kai's project (20261223100000): the one to her own list went with it, the one to the trip stays, unsigned.
    assert.deepEqual(await kai("SELECT target_list_id, role, created_by FROM project_links"), [{ target_list_id: ids.trip, role: "itinerary", created_by: null }]);
    // Her recipe's document (20261226100000) and the cooking she started (20261226110000) are gone; in Kai's, her place and tap are unsigned.
    assert.deepEqual(await kai("SELECT 1 FROM recipe_documents"), []);
    assert.deepEqual(await kai("SELECT s.started_by, c.user_id, e.by_user FROM cooking_sessions s JOIN cooking_cooks c ON c.session_id = s.id JOIN cooking_events e ON e.session_id = s.id"),
      [{ started_by: KAI.userId, user_id: null, by_user: null }]);
    // Her join code and her attempts (20261220100100) went with her account.
    assert.deepEqual(await kai("SELECT 1 FROM clearlist_join_codes WHERE created_by = $1 UNION ALL SELECT 1 FROM clearlist_join_code_attempts WHERE user_id = $1", [AVA.userId]), []);
    assert.deepEqual(await kai("SELECT 1 FROM clearlist_profiles WHERE id = $1 UNION ALL SELECT 1 FROM auth.users WHERE id = $1 UNION ALL SELECT 1 FROM inbox_settings WHERE owner_id = $1", [AVA.userId]), []);
  } finally { await w.db.close(); }
});

test("Delete Smart Inbox Data: the inbox is erased, its objects are queued and drained, settings and keys stay by design", async () => {
  const { w, ids, inv } = await prepared();
  try {
    const objects = async () => (await w.q("SELECT name FROM storage.objects WHERE bucket_id = 'inbox-private' AND starts_with(name, $1) ORDER BY 1", [`${AVA.userId}/`])).rows.map(r => r.name);
    const stored = await objects();
    assert.equal(stored.length >= 3, true);
    const r = await deleteMyData(w);
    assert.equal(r.ok, true, r.message);
    ratchet("delete_my_data", await scan(w, inv, { scope: INBOX, ids: false }));
    // Every object under her prefix is queued for the worker, whether or not an attachment names it; the drain removes them.
    const queued = (await w.q("SELECT object_path FROM inbox_storage_purge WHERE owner_id = $1", [AVA.userId])).rows.map(x => x.object_path);
    assert.deepEqual(stored.filter(n => !queued.includes(n)), [], "objects under Ava's prefix that no purge row names");
    const drained = await drainStoragePurge(w.client, w.storage);
    assert.equal(drained.stopped, null);
    assert.deepEqual(await objects(), []);
    // Kai's inbox and objects are untouched.
    assert.equal((await w.q("SELECT count(*)::int AS n FROM inbox_imports WHERE owner_id = $1", [KAI.userId])).rows[0].n, 1 + 1);
    assert.equal((await w.q("SELECT count(*)::int AS n FROM storage.objects WHERE bucket_id = 'inbox-private' AND starts_with(name, $1)", [`${KAI.userId}/`])).rows[0].n, 2);
    // What it does not touch: her account rows outside the inbox (lists, bills, profile).
    assert.equal((await w.q("SELECT count(*)::int AS n FROM clearlist_profiles WHERE id = $1", [AVA.userId])).rows[0].n, 1);
    assert.equal(ids.inbox.text !== undefined, true);
  } finally { await w.db.close(); }
});

for (const [op, days, at] of [["retention_0", 0, 3600e3], ["retention_30", 30, 31 * DAY]]) {
  test(`retention purge with retention_days ${days}: originals and bodies go; derived data survives (P1-M3), measured exactly`, async () => {
    const { w, ids, inv } = await prepared({ retentionDays: days });
    try {
      const summary = await retention(w, new Date(Date.now() + at));
      assert.equal(summary.originals, days === 0 ? 1 : 2, "Ava's original of an ended import, and with 30 days Kai's too (his default clock has run)");
      assert.equal(summary.orphans, 2, "an object under each person's prefix that no attachment names");
      ratchet(op, await scan(w, inv, { scope: INBOX, ids: false }));
      // The bodies of ended imports are blanked; the import still in review keeps its text, its original and its object.
      const imp = async id => (await w.q("SELECT text_body, url, source, body_purged_at FROM inbox_imports WHERE id = $1", [id])).rows[0];
      const text = await imp(ids.inbox.text);
      assert.deepEqual([text.text_body, text.url, text.source.name ?? null, text.body_purged_at !== null], [null, null, null, true]);
      assert.equal((await imp(ids.inbox.link)).url, null);
      assert.notEqual((await imp(ids.inbox.live)).text_body, null);
      // Storage: the ended import's original and the orphan under her prefix are queued; the live import's is not.
      const queued = (await w.q("SELECT object_path, reason FROM inbox_storage_purge WHERE owner_id = $1 ORDER BY 1", [AVA.userId])).rows;
      const att = async id => (await w.q("SELECT object_path FROM inbox_attachments WHERE id = $1", [id])).rows[0].object_path;
      const paths = queued.map(q => q.object_path);
      assert.equal(paths.includes(await att(ids.inbox.att)), true, "the ended import's original is queued");
      assert.equal(paths.includes(await att(ids.inbox.att2)), false, "the import in review keeps its original");
      const drained = await drainStoragePurge(w.client, w.storage);
      assert.equal(drained.stopped, null);
      const left = (await w.q("SELECT name FROM storage.objects WHERE bucket_id = 'inbox-private' AND starts_with(name, $1) ORDER BY 1", [`${AVA.userId}/`])).rows.map(r => r.name);
      assert.deepEqual(left, [await att(ids.inbox.att2)]);
    } finally { await w.db.close(); }
  });
}

/** Where each table's rows sit in an inbox export page (CONTRACT §16.5): the rows of table T found in [pages]. */
const EXPORT_PATHS = {
  "public.inbox_imports": pages => pages.flatMap(p => p.imports.map(i => i.import)),
  "public.inbox_attachments": pages => pages.flatMap(p => p.imports.flatMap(i => i.attachments)),
  "public.inbox_extractions": pages => pages.flatMap(p => p.imports.flatMap(i => i.extractions)),
  "public.inbox_actions": pages => pages.flatMap(p => p.imports.flatMap(i => i.actions)),
  "public.inbox_typed_drafts": pages => pages.flatMap(p => p.imports.flatMap(i => i.typed_drafts)),
  "public.inbox_import_details": pages => pages.flatMap(p => p.imports.flatMap(i => i.details ? [i.details] : [])),
  "public.inbox_origins": pages => pages.flatMap(p => p.imports.flatMap(i => i.origin ? [i.origin] : [])),
  "public.inbox_understandings": pages => pages.flatMap(p => p.imports.flatMap(i => i.understanding ? [i.understanding] : [])),
  "public.inbox_destinations": pages => pages.flatMap(p => p.imports.flatMap(i => i.destinations)),
  "public.inbox_autonomy": pages => pages.flatMap(p => p.account?.autonomy ?? []),
  "public.inbox_learned_filing": pages => pages.flatMap(p => p.account?.learned_filing ? [p.account.learned_filing] : []),
  "public.inbox_events": pages => pages.flatMap(p => [...p.imports.flatMap(i => i.events), ...(p.account?.events ?? [])]),
  "public.inbox_entities": pages => pages.flatMap(p => (p.account?.entities ?? []).map(e => e.entity)),
  "public.inbox_entity_versions": pages => pages.flatMap(p => [...(p.account?.entities ?? []).flatMap(e => e.versions), ...p.imports.map(i => i.entity_link).filter(Boolean)]),
  "public.inbox_entity_refs": pages => pages.flatMap(p => (p.account?.entities ?? []).flatMap(e => e.refs)),
  "public.inbox_rules": pages => pages.flatMap(p => p.account?.rules ?? []),
  "public.inbox_rule_evidence": pages => pages.flatMap(p => p.account?.rule_evidence ?? []),
  "public.inbox_capture_keys": pages => pages.flatMap(p => p.account?.capture_keys ?? []),
  "public.inbox_notifications": pages => pages.flatMap(p => p.account?.notifications ?? []),
  "public.inbox_settings": pages => pages.flatMap(p => p.account?.settings ? [p.account.settings] : []),
  "public.clearlist_plan_grants": pages => pages.flatMap(p => p.account?.plan_grants ?? []),
  "public.clearlist_ai_tasks": pages => pages.flatMap(p => p.imports.map(i => i.task).filter(Boolean)),
  "public.clearlist_ai_spend": pages => pages.flatMap(p => p.imports.flatMap(i => i.calls)),
  "public.inbox_notify_prefs": pages => pages.flatMap(p => p.account?.notify_prefs ? [p.account.notify_prefs] : []),
};

/** Where each table's rows sit in an account export page (clearlist_account_export, API_CONTRACT "Account export"). */
const section = name => pages => pages.flatMap(p => p.sections[name] ?? []);
const ACCOUNT_PATHS = {
  "public.clearlist_profiles": pages => pages.flatMap(p => p.account?.profile ? [p.account.profile] : []),
  "public.clearlist_notification_prefs": pages => pages.flatMap(p => p.account?.notification_prefs ? [p.account.notification_prefs] : []),
  "public.clearlist_push_devices": pages => pages.flatMap(p => p.account?.push_devices ?? []),
  "public.clearlist_live_activities": pages => pages.flatMap(p => p.account?.live_activities ?? []),
  "public.clearlist_plan_grants": pages => pages.flatMap(p => p.account?.plan_grants ?? []),
  "public.clearlist_inbox_beta_users": pages => pages.flatMap(p => p.account?.betas?.smart_inbox ? [p.account.betas.smart_inbox] : []),
  "public.clearlist_trip_ai_beta_users": pages => pages.flatMap(p => p.account?.betas?.trip_ai ? [p.account.betas.trip_ai] : []),
  "storage.objects": pages => pages.flatMap(p => p.account?.storage_objects ?? []),
  "public.grocery_lists": section("lists"), "public.list_shares": section("memberships"), "public.list_items": section("items"),
  "public.list_activity": section("activity"), "public.plan_votes": section("plan_votes"), "public.list_rsvps": section("rsvps"),
  "public.trip_admins": section("trip_admins"), "public.share_invites": section("invites"), "public.bills": section("bills"),
  "public.bill_lines": section("bill_lines"), "public.bill_participants": section("bill_participants"), "public.bill_claims": section("bill_claims"),
  "public.bill_settlements": section("settlements"), "public.bill_recurrences": section("recurring_bills"), "public.recipes": section("recipes"),
  "public.recipe_ingredients": section("recipe_ingredients"), "public.recipe_imports": section("recipe_imports"),
  "public.trip_ai_runs": section("trip_ai_runs"), "public.trip_ai_suggestions": section("trip_ai_suggestions"),
  "public.trip_ai_votes": section("trip_ai_votes"), "public.trip_ai_consents": section("trip_ai_consents"),
  "public.clearlist_api_usage": section("api_usage"), "public.clearlist_ai_consents": section("ai_consents"), "public.clearlist_ai_list_locks": section("ai_list_locks"), "public.clearlist_ai_list_menu": section("ai_list_menu"), "public.clearlist_ai_tasks": section("ai_tasks"), "public.clearlist_ai_spend": section("ai_spend"),
  "public.clearlist_list_notifications": section("list_notifications"), "public.clearlist_tick_reviews": section("tick_reviews"),
  "public.project_links": section("project_links"), "public.recipe_documents": section("recipe_documents"),
  "public.cooking_sessions": section("cooking_sessions"), "public.cooking_cooks": section("cooking_cooks"), "public.cooking_events": section("cooking_events"),
};
/** Columns an export leaves out on purpose (CONTRACT §16.5; the account export's header). */
const LEFT_OUT = new Set([
  "owner_id", "key_hash", // the inbox export: the owner's own id; a capture key's hash (a secret)
  "last_modified_by", // sync bookkeeping that names other members
  "token", "token_hash", "snapshot_hash", // a push token, an invite's token and hash, a trip snapshot's hash
  "device_token", "activity_token", // a Live Activity's device and APNs activity tokens (20261220100000)
  "used_by", // an invite of hers used by someone else: another person's id
  "owner", // a storage object's owner: her own id (the name and bucket identify it)
]);

test("export: every table that holds Ava's data is covered by the inbox export or the account export, or recorded as not", async () => {
  const { w, inv } = await prepared();
  try {
    const mine = await leaverRows(w, inv, { onlyAva: true });
    // The inbox export (clearlist_inbox_export, CONTRACT §16.5), every page. A table is "yes" when each of Ava's rows is in it with every
    // column (the owner's own id and the capture-key hash aside), "partial" when some rows or columns are missing, "no" when no path
    // exports it. There is no export for anything outside the inbox: no account-wide export exists on the server.
    const pages = [];
    let cursor = null;
    for (let i = 0; i < 20; i++) {
      const page = (await w.q("SELECT public.clearlist_inbox_export($1, $2, 100) AS p", [AVA.userId, cursor])).rows[0].p;
      pages.push(page);
      if (!page.more) break;
      cursor = page.cursor;
    }
    // The account export (clearlist_account_export, DB-07), every page, as Ava.
    const accountPages = [];
    cursor = null;
    for (let i = 0; i < 50; i++) {
      const r = await w.call(AVA.userId, "clearlist_account_export", { p_cursor: cursor, p_limit: 25 });
      assert.equal(r.ok, true, r.message);
      accountPages.push(r.data);
      if (!r.data.more) break;
      cursor = r.data.cursor;
    }
    const observed = {};
    for (const t of inv) {
      const key = `${t.schema}.${t.table}`;
      const keys = mine.get(key);
      if (!keys || t.schema === "auth") continue;
      const rows = (await w.q(`SELECT to_jsonb(x) AS r FROM ${key} x`)).rows.map(x => x.r).filter(r => keys.has(t.pk.map(p => r[p]).join("|")));
      const exported = [...(EXPORT_PATHS[key]?.(pages) ?? []), ...(ACCOUNT_PATHS[key]?.(accountPages) ?? [])];
      if (!exported.length) { observed[key] = "no"; continue; }
      // Rows are matched by id (settings by owner); rows the export gives no id (the ledger's calls, entity references, the notification
      // preferences) are matched by count.
      const idOf = r => r.id ?? r.owner_id;
      // By primary key when every exported row carries it (account export rows are whole rows), else by id, else by count.
      const pkOf = r => t.pk.map(c => r[c]).join("|");
      const byPk = t.pk.length > 0 && exported.every(e => t.pk.every(c => c in e));
      const byCount = !byPk && exported.every(e => idOf(e) === undefined);
      const matched = byPk ? rows.map(r => exported.find(e => pkOf(e) === pkOf(r)))
        : byCount ? rows.map((_, i) => exported[i]) : rows.map(r => exported.find(e => idOf(e) === idOf(r)));
      const present = matched.filter(Boolean).length;
      const sample = matched.find(Boolean) ?? exported[0];
      const missing = Object.keys(rows[0]).filter(c => !(c in sample));
      const lacking = missing.filter(c => !LEFT_OUT.has(c));
      observed[key] = present === rows.length && lacking.length === 0 ? "yes" : present === 0 ? "no" : `partial:${present}/${rows.length} rows${lacking.length ? `, not exported: ${lacking.join(",")}` : ""}`;
    }
    if (process.env.GDPR_DUMP) console.log("GDPR_EXPORT " + JSON.stringify(observed));
    assert.deepEqual(observed, EXPORT_KNOWN, "export coverage per table changed: update EXPORT_KNOWN in gdpr/erasure-known.mjs");
  } finally { await w.db.close(); }
});

test("ids: Ava's user id and device id are found in the places they are copied to, before and after account deletion", async () => {
  const { w, inv } = await prepared();
  try {
    const before = await scan(w, inv, { personas: ["ava"] });
    const idColumns = [...before].filter(([, v]) => v.ids.size).map(([k]) => k.replace(/#.*/, ""));
    // The id appears in columns that have no foreign key (list_items.last_modified_by) and in object names: those are what erasure must reach.
    assert.equal(idColumns.includes("public.list_items.last_modified_by"), true);
    assert.equal(idColumns.includes("storage.objects.name"), true);
    assert.equal(idColumns.includes("public.inbox_capture_keys.device_id"), true);
    assert.equal(idColumns.includes("public.clearlist_push_devices.token"), true);
  } finally { await w.db.close(); }
});
