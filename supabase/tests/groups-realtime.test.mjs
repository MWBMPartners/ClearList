import assert from "node:assert/strict";
import test from "node:test";
import { A, B, B2, G, GA, GE, GV, groupsFixture, id, LE, O, Q, X } from "./groups-fixture.mjs";

// The group's channel hears every move (docs/groups/DESIGN.md §5.2, §5.23; 20261219100000_list_groups,
// grocery_lists_group_touch). A list that joins or leaves a group touches the group's row in the same transaction,
// so realtime:coop:<G> carries an UPDATE of G to everyone on G, including the members who reach the list only
// through G and so can't hear the list's own row once it has left.
//
// PGlite has no logical decoding, so a test trigger records each grocery_lists row change as the publication carries
// it: the published columns of the new row, and for the old row only the replica identity (the key: the table keeps
// the default). `heard` then serves the group channel's two grocery_lists bindings (id=eq.G, group_id=eq.G) as
// Supabase Realtime does: a filter is matched on the new row (on the old one for a DELETE), and each subscriber gets
// the change only if it may read the row now (a DELETE has no row left to check).

/** Installs the publication and the recorder on [f]; returns mark() and heard(uid, group, mark). */
async function realtime(f) {
  await f.db.exec(`
    -- As production has it (20260611111837_cooperative_lists_hardening.sql:437-451): no column list.
    CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares;
    CREATE SCHEMA wal;
    CREATE TABLE wal.changes(seq bigserial PRIMARY KEY, tx bigint NOT NULL, op text NOT NULL, rec jsonb, old jsonb);
    CREATE FUNCTION wal.record() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
    BEGIN
      INSERT INTO wal.changes(tx, op, rec, old) VALUES (txid_current(), TG_OP,
        CASE WHEN TG_OP <> 'DELETE' THEN to_jsonb(NEW) END, CASE WHEN TG_OP <> 'INSERT' THEN to_jsonb(OLD) END);
      RETURN NULL;
    END $$;
    CREATE TRIGGER zz_wal AFTER INSERT OR UPDATE OR DELETE ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION wal.record();`);
  const columns = (await f.db.query("SELECT attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' AND tablename='grocery_lists'")).rows[0].attnames;
  const identity = (await f.db.query("SELECT relreplident FROM pg_class WHERE oid = 'public.grocery_lists'::regclass")).rows[0].relreplident;
  const published = row => row && Object.fromEntries(columns.filter(c => c in row).map(c => [c, row[c]]));
  const identityOf = row => row && (identity === "f" ? published(row) : { id: row.id });
  /** Every grocery_lists change after [since], as the publication carries it. */
  const changes = async since => (await f.db.query("SELECT seq, tx, op, rec, old FROM wal.changes WHERE seq > $1 ORDER BY seq", [since])).rows
    .map(c => ({ op: c.op, tx: Number(c.tx), record: published(c.rec) ?? {}, old: identityOf(c.old) ?? {} }))
    .map(c => ({ ...c, id: c.record.id ?? c.old.id }));
  const mark = async () => (await f.db.query("SELECT COALESCE(max(seq), 0)::int AS s FROM wal.changes")).rows[0].s;
  const reads = async (uid, list) => (await f.attempt(uid, "SELECT 1 FROM grocery_lists WHERE id=$1", [list])).rows.length === 1;
  /** The changes after [since] that [uid]'s channel realtime:coop:<group> receives (its grocery_lists bindings). */
  const heard = async (uid, group, since) => {
    const out = [];
    for (const c of await changes(since)) {
      const filtered = c.op === "DELETE" ? c.old : c.record;
      if (filtered.id !== group && filtered.group_id !== group) continue;
      if (c.op !== "DELETE" && !(await reads(uid, c.record.id))) continue;
      out.push(c);
    }
    return out;
  };
  return { columns, identity, changes, mark, heard, reads };
}

const ids = events => events.map(e => `${e.op} ${e.id}`).sort();
const touches = async (rt, since, group = G) => (await rt.changes(since)).filter(c => c.id === group);

test("a list taken out of a group reaches the members who had it only through the group, as the group's row (§3.37)", async () => {
  const f = await groupsFixture();
  try {
    const rt = await realtime(f);
    // What the publication sends of grocery_lists: every column, and the key alone as the old row.
    for (const column of ["id", "group_id", "layout", "updated_at", "last_modified_by", "deleted_at"]) assert.ok(rt.columns.includes(column), column);
    assert.equal(rt.identity, "d");
    const before = await f.row("grocery_lists", G);
    const since = await rt.mark();
    // Gail, a delegated admin of the group, takes B (Chores) out.
    assert.deepEqual((await f.call(GA, "clearlist_group_remove_list", { p_list: B })).data, { groupId: G, listId: B, ownerId: O, moved: true });

    // Gene, Gwen and Bea are on G and have no membership of B: they hear G's row, stamped by Gail (not their own echo).
    for (const uid of [GE, GV, B2]) {
      const got = await rt.heard(uid, G, since);
      assert.deepEqual(ids(got), [`UPDATE ${G}`], uid);
      assert.equal(got[0].record.last_modified_by, GA, uid);
      assert.equal(await rt.reads(uid, B), false, uid);
    }
    // B's own row went out too, but it matches neither binding: its group_id is null now and its old row is the key alone.
    const own = (await rt.changes(since)).filter(c => c.id === B);
    assert.deepEqual(own.map(c => [c.op, c.record.group_id, c.old]), [["UPDATE", null, { id: B }]]);
    // One touch, in the move's own transaction, so a group pull run on the event sees the move.
    const touch = await touches(rt, since);
    assert.equal(touch.length, 1);
    assert.equal(touch[0].tx, own[0].tx);
    // To an older app on G (a plain list to it), the row was saved with nothing visible changed.
    const after = await f.row("grocery_lists", G);
    assert.deepEqual(Object.keys(after).filter(k => JSON.stringify(after[k]) !== JSON.stringify(before[k])).sort(), ["last_modified_by", "updated_at"]);
    assert.ok(after.updated_at > before.updated_at);
    // Leo is on A alone and Xena on nothing: G's channel sends them nothing.
    for (const uid of [LE, X]) assert.deepEqual(await rt.heard(uid, G, since), [], uid);
  } finally { await f.db.close(); }
});

test("every path that changes a group's lists touches the group once; a soft delete or an archive arrives as the list's row", async () => {
  const f = await groupsFixture();
  try {
    const rt = await realtime(f);
    const step = async (label, run, expected, stampedBy) => {
      const since = await rt.mark();
      const r = await run();
      assert.notEqual(r.ok, false, `${label}: ${JSON.stringify(r)}`);
      const got = await rt.heard(GE, G, since);
      assert.deepEqual(ids(got), expected.sort(), label);
      const touch = await touches(rt, since);
      assert.equal(touch.length, expected.includes(`UPDATE ${G}`) ? 1 : 0, label);
      if (touch.length) assert.equal(touch[0].record.last_modified_by, stampedBy, label);
      return got;
    };
    // §3.36: Q joins. Its own row arrives through group_id=eq.G as well.
    await step("add", () => f.call(O, "clearlist_group_add_list", { p_group: G, p_list: Q }), [`UPDATE ${Q}`, `UPDATE ${G}`], O);
    // The owner's direct write (D15) takes it out again.
    await step("direct out", () => f.attempt(O, "UPDATE grocery_lists SET group_id = NULL WHERE id=$1", [Q]), [`UPDATE ${G}`], O);
    // A list created in the group, then hard-deleted by its owner (a DELETE carries only the key: no binding matches it).
    const N = id(270);
    await step("insert", () => f.attempt(O, "INSERT INTO grocery_lists(id,user_id,name,group_id) VALUES ($1,$2,'Garden',$3)", [N, O, G]),
      [`INSERT ${N}`, `UPDATE ${G}`], O);
    await step("hard delete", () => f.attempt(O, "DELETE FROM grocery_lists WHERE id=$1", [N]), [`UPDATE ${G}`], O);
    // A handover that takes a grouped list out on its own (account deletion, D12) runs with no user: the stamp is null,
    // so no member's app drops the event as its own echo.
    await f.db.query("UPDATE grocery_lists SET last_modified_by = $2 WHERE id=$1", [G, GE]);
    await step("handover", () => f.service("SELECT public.clearlist_hand_over($1, $2, false)", [B, GA]), [`UPDATE ${G}`], null);
    assert.deepEqual(await f.row("grocery_lists", B, "user_id, group_id"), { user_id: GA, group_id: null });

    // Writes that leave group_id as it was touch nothing: the backup's unchanged full row, and a member's write that
    // the guard keeps in the group. Their rows still arrive through group_id=eq.G.
    await step("unchanged", () => f.attempt(O, "UPDATE grocery_lists SET group_id = $2, name = name WHERE id=$1", [A, G]), [`UPDATE ${A}`]);
    await step("kept", () => f.attempt(GE, "UPDATE grocery_lists SET group_id = NULL, name = 'Shopping' WHERE id=$1", [A]), [`UPDATE ${A}`]);
    // Archiving and deleting a grouped list keep its group_id (D16, D17): its own row is the event.
    const archived = await step("archive", () => f.attempt(O, "UPDATE grocery_lists SET is_archived = true WHERE id=$1", [A]), [`UPDATE ${A}`]);
    assert.equal(archived[0].record.is_archived, true);
    const deleted = await step("soft delete", () => f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [A]), [`UPDATE ${A}`]);
    assert.notEqual(deleted[0].record.deleted_at, null);
    assert.equal(deleted[0].record.group_id, G);
  } finally { await f.db.close(); }
});

test("deleting a group: its own row is the one event; the lists it lets go touch nothing more (D17)", async () => {
  const f = await groupsFixture();
  try {
    const rt = await realtime(f);
    const since = await rt.mark();
    assert.equal((await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1 RETURNING id", [G])).rows.length, 1);
    assert.deepEqual(ids(await rt.heard(GE, G, since)), [`UPDATE ${G}`]);
    assert.equal((await touches(rt, since)).length, 1);
    // A and B left the group in the same transaction; neither row matches G's bindings now.
    assert.deepEqual(ids(await rt.changes(since)), [`UPDATE ${A}`, `UPDATE ${B}`, `UPDATE ${G}`].sort());
    assert.deepEqual(await f.row("grocery_lists", A, "group_id"), { group_id: null });
  } finally { await f.db.close(); }
});

test("no loop, no second write, and the group locked as the touch locks it", async () => {
  const f = await groupsFixture();
  try {
    const rt = await realtime(f);
    // The backup's batch (§8): two new lists of a group in one upsert. Each touches the group once; the touches
    // change no column a trigger here watches, so nothing else is written.
    const [L1, L2] = [id(271), id(272)];
    const since = await rt.mark();
    const batch = await f.attempt(O, `INSERT INTO grocery_lists(id,user_id,name,group_id) VALUES ($1,$3,'One',$4),($2,$3,'Two',$4)
      ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, group_id = EXCLUDED.group_id`, [L1, L2, O, G]);
    assert.equal(batch.ok, true, JSON.stringify(batch));
    const all = await rt.changes(since);
    assert.deepEqual(ids(all), [`INSERT ${L1}`, `INSERT ${L2}`, `UPDATE ${G}`, `UPDATE ${G}`].sort());
    assert.equal(new Set(all.map(c => c.tx)).size, 1);
    // Sent again unchanged: no move, no touch.
    const again = await rt.mark();
    assert.equal((await f.attempt(O, `INSERT INTO grocery_lists(id,user_id,name,group_id) VALUES ($1,$3,'One',$4),($2,$3,'Two',$4)
      ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, group_id = EXCLUDED.group_id`, [L1, L2, O, G])).ok, true);
    assert.deepEqual(ids(await rt.changes(again)), [`UPDATE ${L1}`, `UPDATE ${L2}`]);
    // The guard takes the group row in the touch's own lock mode, so two moves into one group queue at the guard
    // (and count each other) instead of both holding a share lock and deadlocking at their touches.
    const guard = (await f.db.query("SELECT prosrc FROM pg_proc WHERE proname = 'grocery_lists_group_guard'")).rows[0].prosrc;
    assert.match(guard, /WHERE g\.id = NEW\.group_id FOR NO KEY UPDATE;/);
    assert.doesNotMatch(guard, /FOR SHARE/);
    // Three row triggers, one per way a list joins or leaves: an UPDATE that changes group_id, an INSERT and a DELETE.
    const triggers = (await f.db.query(`SELECT tgname, pg_get_triggerdef(t.oid) AS def FROM pg_trigger t
      WHERE tgrelid = 'public.grocery_lists'::regclass AND tgname LIKE 'grocery_lists_group_touch%' ORDER BY tgname`)).rows;
    assert.deepEqual(triggers.map(t => t.tgname), ["grocery_lists_group_touch", "grocery_lists_group_touch_delete", "grocery_lists_group_touch_insert"]);
    assert.match(triggers[0].def, /AFTER UPDATE ON (public\.)?grocery_lists FOR EACH ROW WHEN \(\(new\.group_id IS DISTINCT FROM old\.group_id\)\)/);
    assert.match(triggers[1].def, /AFTER DELETE ON (public\.)?grocery_lists FOR EACH ROW WHEN \(\(old\.group_id IS NOT NULL\)\)/);
    assert.match(triggers[2].def, /AFTER INSERT ON (public\.)?grocery_lists FOR EACH ROW WHEN \(\(new\.group_id IS NOT NULL\)\)/);
  } finally { await f.db.close(); }
});
