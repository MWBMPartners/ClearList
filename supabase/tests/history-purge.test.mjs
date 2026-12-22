import assert from "node:assert/strict";
import test from "node:test";
import { A, B, GA, GE, groupsFixture, LE, O, refused } from "./groups-fixture.mjs";

// The 30-day history purge (docs/groups/DESIGN.md D24, §3.2 11, §6.6; 20261219100100_item_rules_history):
// clearlist_purge_item_history (service role, pg_cron hourly) scrubs tombstones removed more than 30 days ago. The
// tombstone stays, so a stale device's upsert can't bring the item back.

const DAY = 864e5;
const ago = days => new Date(Date.now() - days * DAY).toISOString();
// What a scrub keeps (and the triggers move), and the defaults of the NOT NULL columns it resets.
const KEPT = ["id", "list_id", "deleted_at", "created_at", "removed_at", "removed_kind", "sort_order", "version", "updated_at", "last_modified_at",
  "user_id", "name", "purged_at"];
const DEFAULTS = { quantity: "1.00", unit: "each", category: "other", is_checked: false, source: "manual" };
const purge = (f, limit = 5000) => f.service("SELECT public.clearlist_purge_item_history($1) AS n", [limit]).then(r => r[0].n);
/** A tombstone of [author] on [list] with every column it can hold filled. */
const full = (f, list, author, removedDaysAgo, extra = {}) => f.item(list, author, "Passport 123", {
  emoji: "🛂", quantity: 2, unit: "pack", category: "produce", is_checked: true, checked_at: ago(removedDaysAgo + 1), checked_by: "Gene",
  checked_by_id: GE, source: "recipe", recipe_source: "Cake", added_by: "Gene", estimated_price: 3, notes: "secret", price: 4, cloudkit_record_id: "ck",
  last_modified_by: GE, assignee_id: GE, assignee_name: "Gene", due_at: ago(1), link: "https://example.test/x", start_at: ago(2), duration_minutes: 60,
  day_date: "2026-12-01", place_name: "Home", place_address: "1 Road", place_lat: 51, place_lng: 0, place_maps_id: "m1", place_tz: "Europe/London",
  booking_ref: "ABC", cost_minor: 100, currency: "GBP", travel_mode_to_next: "walk", link_price_minor: 500, link_price_currency: "GBP",
  link_price_at: ago(1), link_price_key: "0123456789abcdef", meal: "{}", meal_shopping: "{}", cancel_by: "2026-11-20 18:00 Europe/London", deleted_at: ago(removedDaysAgo), removed_at: ago(removedDaysAgo), removed_by: GA,
  removed_kind: "cleared", ...extra,
});

test("a 31-day-old entry is scrubbed: every column but the tombstone's own emptied; a 29-day-old one isn't", async () => {
  const f = await groupsFixture();
  try {
    const old = await full(f, A, GE, 31);
    const recent = await full(f, A, GE, 29);
    const before = await f.row("list_items", old);
    assert.equal(await purge(f), 1);
    const after = await f.row("list_items", old);
    const columns = (await f.db.query("SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name='list_items'")).rows.map(r => r.column_name);
    for (const c of columns) {
      if (["id", "list_id", "deleted_at", "created_at", "removed_at", "removed_kind", "sort_order"].includes(c)) assert.deepEqual(after[c], before[c], c);
      else if (c === "user_id") assert.equal(after[c], O, "the list's owner");
      else if (c === "name") assert.equal(after[c], "");
      else if (c === "purged_at") assert.ok(after[c] instanceof Date);
      else if (c === "version") assert.equal(after[c], before[c] + 1);
      else if (["updated_at", "last_modified_at"].includes(c)) assert.ok(after[c] >= before[c], c);
      else if (c in DEFAULTS) assert.deepEqual(after[c], DEFAULTS[c], c);
      else assert.equal(after[c], null, `${c} is emptied`);
    }
    assert.ok(columns.length > KEPT.length + Object.keys(DEFAULTS).length);
    // The tombstone keeps its place; the recent entry is untouched and still in the history.
    assert.equal((await f.row("list_items", recent, "purged_at, name")).name, "Passport 123");
    assert.deepEqual((await f.call(GA, "clearlist_item_history", { p_list: A })).data.entries.map(e => e.id), [recent]);
    // Every NOT VALID CHECK of list_items holds for the scrubbed row.
    const checks = (await f.db.query("SELECT conname FROM pg_constraint WHERE conrelid='public.list_items'::regclass AND contype='c' AND NOT convalidated")).rows;
    assert.ok(checks.length >= 2);
    await f.tx(async () => { for (const { conname } of checks) await f.db.query(`ALTER TABLE public.list_items VALIDATE CONSTRAINT ${conname}`); });
  } finally { await f.db.close(); }
});

test("removed_at, the server's clock, decides: a backdated deleted_at doesn't purge early; legacy tombstones go by deleted_at", async () => {
  const f = await groupsFixture();
  try {
    // A client backdates its tombstone: removed_at is stamped now, so it stays in the history.
    const item = await f.item(A, GE, "Backdated");
    await f.attempt(GE, "UPDATE list_items SET deleted_at = '2020-01-01Z' WHERE id=$1", [item]);
    const legacyOld = await f.item(A, GE, "Legacy old", { deleted_at: ago(40) });
    const legacyNew = await f.item(A, GE, "Legacy new", { deleted_at: ago(5) });
    assert.equal(await purge(f), 1);
    assert.equal((await f.row("list_items", item, "purged_at")).purged_at, null);
    assert.ok((await f.row("list_items", legacyOld, "purged_at")).purged_at);
    assert.equal((await f.row("list_items", legacyNew, "purged_at")).purged_at, null);
    // Live items are never touched.
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM list_items WHERE deleted_at IS NULL AND purged_at IS NOT NULL")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("batches: oldest first, at most p_limit a run; only the service role runs it; the hourly job is scheduled", async () => {
  const f = await groupsFixture();
  try {
    const ids = [];
    for (let d = 31; d < 38; d++) ids.push(await f.item(B, GE, `Old ${d}`, { deleted_at: ago(d), removed_at: ago(d), removed_kind: "removed" }));
    assert.equal(await purge(f, 3), 3);
    const purged = async () => (await f.db.query("SELECT id FROM list_items WHERE purged_at IS NOT NULL ORDER BY id")).rows.map(r => r.id);
    assert.deepEqual(await purged(), f.sorted(ids.slice(4)));
    assert.equal(await purge(f, 3), 3);
    assert.equal(await purge(f, 3), 1);
    assert.equal(await purge(f, 3), 0);
    assert.deepEqual(await purged(), f.sorted(ids));
    for (const bad of [0, 100001, null]) await assert.rejects(f.service("SELECT public.clearlist_purge_item_history($1)", [bad]), /Invalid purge limit/);
    refused(assert, await f.attempt(O, "SELECT public.clearlist_purge_item_history(10)"), "42501");
    refused(assert, await f.attempt(O, "SELECT public.clearlist_scrub_items(ARRAY[$1::uuid])", [ids[0]]), "42501");
    assert.deepEqual((await f.db.query("SELECT schedule, command FROM cron.job WHERE jobname = 'purge-item-history'")).rows,
      [{ schedule: "17 * * * *", command: "SELECT public.clearlist_purge_item_history(5000)" }]);
  } finally { await f.db.close(); }
});

test("a purged row can't be restored or written back, and members' next pull carries the scrub once", async () => {
  const f = await groupsFixture();
  try {
    const item = await full(f, A, LE, 31);
    const since = (await f.db.query("SELECT max(updated_at) AS t FROM list_items WHERE list_id=$1", [A])).rows[0].t;
    await purge(f);
    assert.deepEqual((await f.call(GA, "clearlist_restore_items", { p_list: A, p_items: [item] })).data, { listId: A, restored: [], skipped: [item] });
    for (const uid of [O, LE]) {
      assert.deepEqual((await f.attempt(uid, "UPDATE list_items SET name='Passport 123', deleted_at=NULL, notes='again' WHERE id=$1 RETURNING id", [item])).rows, []);
    }
    assert.deepEqual(await f.row("list_items", item, "name, notes, deleted_at IS NOT NULL AS gone"), { name: "", notes: null, gone: true });
    // A member's delta pull receives the scrubbed tombstone (updated_at moved).
    assert.deepEqual((await f.attempt(LE, "SELECT id, name FROM list_items WHERE list_id=$1 AND updated_at > $2", [A, since])).rows, [{ id: item, name: "" }]);
    // An admin's "Empty history" doesn't count it again.
    assert.deepEqual((await f.call(GA, "clearlist_empty_item_history", { p_list: A })).data, { listId: A, purged: 0 });
  } finally { await f.db.close(); }
});

test("the purge also drops the review rows of the \"reviewed\" alert after a day", async () => {
  const f = await groupsFixture();
  try {
    const item = await f.item(A, GE, "Tea");
    await f.db.query(`INSERT INTO clearlist_tick_reviews(list_id,item_id,ticker_id,reviewer_id,outcome,reviewed_at) VALUES
      ($1,$2,$3,$4,'confirmed',now() - interval '25 hours'),($1,$2,$3,$4,'rejected',now() - interval '23 hours')`, [A, item, GE, GA]);
    await purge(f);
    assert.deepEqual((await f.db.query("SELECT outcome FROM clearlist_tick_reviews")).rows, [{ outcome: "rejected" }]);
  } finally { await f.db.close(); }
});
