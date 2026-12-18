// GDPR sweep S-01 (docs/gdpr/AUDIT_CLIENT.md DEV-05): deleting a personal list or item reaches the server's backup copy through
// clearlist_backup_prune (20261218150300_gdpr_personal_backup_prune; android/docs/API_CONTRACT.md "Personal backup prune").
//
// It deletes only from lists the caller owns whose tree nobody else shares (no membership row on the root at all), so a stale
// device can never prune a shared list, a stop of a shared trip, or someone else's list; those ids come back in `skipped`.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { AVA, KAI, seed, sha, world } from "./gdpr/db-world.mjs";

const prune = (w, uid, lists = [], forget = []) => w.call(uid, "clearlist_backup_prune", { p_lists: JSON.stringify(lists), p_forget: forget });
const count = async (w, sql, p = []) => (await w.q(sql, p)).rows[0].n;

async function seeded() {
  const w = await world();
  const ids = await seed(w);
  // A personal list of Ava's as the backup leaves it (no membership row: the seed's own list has her owner row, as a list being
  // shared does), with three items, one already a tombstone; and a personal trip with a stop.
  const item = async (list, extra = {}) => (await w.put("list_items", { list_id: list, user_id: AVA.userId, name: `Item ${randomUUID().slice(0, 4)}`, ...extra })).id;
  ids.plist = (await w.put("grocery_lists", { user_id: AVA.userId, name: "Groceries", list_type: "grocery" })).id;
  ids.keep = await item(ids.plist);
  ids.gone = await item(ids.plist);
  ids.tomb = await item(ids.plist, { deleted_at: new Date().toISOString() });
  ids.ptrip = (await w.put("grocery_lists", { user_id: AVA.userId, name: "Lisbon", layout: "itinerary" })).id;
  ids.pstop = (await w.put("grocery_lists", { user_id: AVA.userId, name: "Day 1", layout: "itinerary", parent_list_id: ids.ptrip, sort_order_in_parent: 0 })).id;
  ids.pplan = await item(ids.pstop, { name: "Tram 28" });
  return { w, ids };
}

test("prune: a personal list keeps exactly the items the device holds; live rows and tombstones it doesn't hold are deleted", async () => {
  const { w, ids } = await seeded();
  try {
    const r = await prune(w, AVA.userId, [{ list_id: ids.plist, item_ids: [ids.keep] }, { list_id: ids.pstop, item_ids: [ids.pplan] }]);
    assert.equal(r.ok, true, r.message);
    assert.deepEqual(r.data, { items_deleted: 2, lists_deleted: 0, skipped: [] });
    assert.deepEqual((await w.q("SELECT id FROM list_items WHERE list_id = $1", [ids.plist])).rows.map(x => x.id), [ids.keep]);
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM list_items WHERE list_id = $1", [ids.pstop]), 1);
    // Again: nothing left to do. An empty set clears the list's items.
    assert.deepEqual((await prune(w, AVA.userId, [{ list_id: ids.plist, item_ids: [ids.keep] }])).data, { items_deleted: 0, lists_deleted: 0, skipped: [] });
    assert.deepEqual((await prune(w, AVA.userId, [{ list_id: ids.plist, item_ids: [] }])).data, { items_deleted: 1, lists_deleted: 0, skipped: [] });
  } finally { await w.db.close(); }
});

test("forget: a personal list (or a stop of a personal trip) the device deleted goes, with its items", async () => {
  const { w, ids } = await seeded();
  try {
    assert.deepEqual((await prune(w, AVA.userId, [], [ids.pstop])).data, { items_deleted: 0, lists_deleted: 1, skipped: [] });
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM list_items WHERE list_id = $1", [ids.pstop]), 0);
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM grocery_lists WHERE id = $1", [ids.ptrip]), 1, "the trip stays");
    assert.deepEqual((await prune(w, AVA.userId, [], [ids.plist, ids.ptrip])).data, { items_deleted: 0, lists_deleted: 2, skipped: [] });
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM grocery_lists WHERE id = ANY($1)", [[ids.plist, ids.ptrip, ids.pstop]]), 0);
    // An id already gone is skipped, never an error.
    assert.deepEqual((await prune(w, AVA.userId, [], [ids.plist])).data, { items_deleted: 0, lists_deleted: 0, skipped: [ids.plist] });
  } finally { await w.db.close(); }
});

test("never shared, never someone else's: a shared trip, its stop, a list being shared and another person's list are skipped untouched", async () => {
  const { w, ids } = await seeded();
  try {
    // A list Ava has just started sharing: only her own membership row so far.
    const sharing = (await w.put("grocery_lists", { user_id: AVA.userId, name: "Party" })).id;
    await w.q("INSERT INTO list_shares(list_id, user_id, role, display_name) VALUES ($1, $2, 'owner', $3)", [sharing, AVA.userId, AVA.displayName]);
    const kept = await w.put("list_items", { list_id: sharing, user_id: AVA.userId, name: "Balloons" });
    const before = await count(w, "SELECT count(*)::int AS n FROM list_items");
    // ids.mine is the seed's own list with only her owner row: as a list being shared, it is left alone too.
    const lists = [ids.trip, ids.stop, ids.shared, sharing, ids.mine].map(list_id => ({ list_id, item_ids: [] }));
    const r = await prune(w, AVA.userId, lists, [ids.trip, ids.stop, ids.shared, sharing, ids.mine]);
    assert.equal(r.ok, true, r.message);
    assert.deepEqual([r.data.items_deleted, r.data.lists_deleted, [...r.data.skipped].sort()], [0, 0, [ids.trip, ids.stop, ids.shared, sharing, ids.mine].sort()]);
    // Kai owns the shared list and still can't prune it: it is shared.
    const k = await prune(w, KAI.userId, [{ list_id: ids.shared, item_ids: [] }], [ids.shared]);
    assert.deepEqual(k.data, { items_deleted: 0, lists_deleted: 0, skipped: [ids.shared] });
    // Kai can't touch Ava's private list either.
    assert.deepEqual((await prune(w, KAI.userId, [{ list_id: ids.plist, item_ids: [] }], [ids.plist])).data, { items_deleted: 0, lists_deleted: 0, skipped: [ids.plist] });
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM list_items"), before);
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM list_items WHERE id = $1", [kept.id]), 1);
  } finally { await w.db.close(); }
});

test("bad requests are refused whole; only a signed-in, active account may call it", async () => {
  const { w, ids } = await seeded();
  try {
    const uuid = randomUUID();
    const bad = [
      [{ not: "an array" }, []], [Array.from({ length: 201 }, () => ({ list_id: uuid, item_ids: [] })), []],
      [[{ list_id: uuid, item_ids: [], extra: 1 }], []], [[{ list_id: "nope", item_ids: [] }], []], [[{ list_id: uuid, item_ids: "x" }], []],
      [[{ list_id: uuid, item_ids: ["nope"] }], []], [[{ list_id: uuid, item_ids: Array.from({ length: 10001 }, () => uuid) }], []], [["x"], []],
      [[], Array.from({ length: 501 }, () => uuid)],
    ];
    for (const [lists, forget] of bad) {
      const r = await w.call(AVA.userId, "clearlist_backup_prune", { p_lists: JSON.stringify(lists), p_forget: forget });
      assert.deepEqual([r.ok, r.code, r.hint], [false, "22023", "invalid_request"], JSON.stringify(lists).slice(0, 80));
    }
    const nulls = await w.call(AVA.userId, "clearlist_backup_prune", { p_lists: "[]", p_forget: [null] });
    assert.deepEqual([nulls.ok, nulls.code], [false, "22023"]);
    assert.equal(await count(w, "SELECT count(*)::int AS n FROM list_items WHERE list_id = $1", [ids.plist]), 3, "nothing was deleted");

    assert.deepEqual([(await prune(w, null)).ok, (await prune(w, null)).code], [false, "42501"]);
    await assert.rejects(w.service("SELECT public.clearlist_backup_prune('[]'::jsonb, '{}'::uuid[]) AS r"), e => e.code === "42501");
    const grants = (await w.q(`SELECT has_function_privilege('anon', 'public.clearlist_backup_prune(jsonb,uuid[])', 'EXECUTE') AS anon,
      has_function_privilege('authenticated', 'public.clearlist_backup_prune(jsonb,uuid[])', 'EXECUTE') AS auth,
      has_function_privilege('service_role', 'public.clearlist_backup_prune(jsonb,uuid[])', 'EXECUTE') AS service,
      has_function_privilege('authenticated', 'public.clearlist_backup_personal(uuid,uuid)', 'EXECUTE') AS helper`)).rows[0];
    assert.deepEqual(grants, { anon: false, auth: true, service: false, helper: false });
    await w.q("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')", [sha("prune-proof"), AVA.userId]);
    const gone = await prune(w, AVA.userId, [{ list_id: ids.plist, item_ids: [] }]);
    assert.deepEqual([gone.ok, gone.code, gone.hint], [false, "42501", "account_unavailable"]);
  } finally { await w.db.close(); }
});
