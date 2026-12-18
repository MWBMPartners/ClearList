import assert from "node:assert/strict";
import test from "node:test";
import { baseDb, id } from "./schema-fixture.mjs";

// BE-T09: the delta pull of API_CONTRACT §5.6, as PostgREST runs it for each role. Equal now() stamps (one statement
// updates every row) make the id tie-break of the keyset the only thing that keeps a page boundary from losing or
// repeating a row. Commit-order races need two connections, which PGlite does not have.
const [owner, editor, viewer, stranger] = [id(1), id(2), id(3), id(4)];
const [list, other] = [id(10), id(11)];
const ITEMS = 1200, PAGE = 500;

async function fixture() {
  const f = await baseDb();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${owner}','o@x.test'),('${editor}','e@x.test'),('${viewer}','v@x.test'),('${stranger}','s@x.test');
    INSERT INTO clearlist_profiles(id,display_name,email) SELECT id,'Person',email FROM auth.users;
    INSERT INTO grocery_lists(id,user_id,name) VALUES ('${list}','${owner}','Big list'),('${other}','${stranger}','Someone else''s');
    INSERT INTO list_shares(list_id,user_id,role) VALUES ('${list}','${owner}','owner'),('${list}','${editor}','editor'),('${list}','${viewer}','viewer'),('${other}','${stranger}','owner');
    INSERT INTO list_items(id,list_id,user_id,name) SELECT md5('item' || i)::uuid,'${list}','${owner}','Item ' || i FROM generate_series(1,${ITEMS}) i;
    INSERT INTO list_items(list_id,user_id,name) SELECT '${other}','${stranger}','Theirs ' || i FROM generate_series(1,5) i;`);
  // Tombstones for every sixth item, then one statement touching all of them: every row gets the same updated_at.
  await f.db.exec(`UPDATE list_items SET deleted_at = now() WHERE list_id='${list}' AND (substr(name,6)::int % 6) = 0`);
  await f.db.exec(`UPDATE list_items SET name = name || '!' WHERE list_id='${list}'`);
  return f;
}

/** The pull's pages as the apps request them: order updated_at.asc,id.asc, limit 500, then the or=(…) keyset. */
async function pull(as, uid, listId, since = null) {
  const rows = [];
  let last = null, pages = 0;
  while (pages++ < 20) {
    const page = await as(uid, `SELECT id, name, deleted_at, updated_at::text AS updated_at FROM list_items
      WHERE list_id = $1 AND ($2::timestamptz IS NULL OR updated_at > $2::timestamptz)
        AND ($3::timestamptz IS NULL OR updated_at > $3::timestamptz OR (updated_at = $3::timestamptz AND id > $4::uuid))
      ORDER BY updated_at ASC, id ASC LIMIT ${PAGE}`, [listId, since, last?.updated_at ?? null, last?.id ?? null]);
    rows.push(...page);
    assert.ok(page.length <= PAGE);
    if (page.length < PAGE) break;
    const next = page.at(-1);
    assert.ok(!last || next.updated_at > last.updated_at || next.id > last.id, "a page must advance the cursor");
    last = next;
  }
  return { rows, pages };
}

test("sync: 1,200 items updated in one statement come back exactly once over 500-row keyset pages, tombstones included, for owner, editor and viewer", async () => {
  const f = await fixture();
  try {
    const stamps = await f.service("SELECT count(DISTINCT updated_at)::int AS n, count(*) FILTER (WHERE deleted_at IS NOT NULL)::int AS tombstones FROM list_items WHERE list_id=$1", [list]);
    assert.equal(stamps[0].n, 1, "one statement stamps one updated_at, so the id tie-break decides every page");
    assert.equal(stamps[0].tombstones, ITEMS / 6);
    const expected = (await f.service("SELECT id FROM list_items WHERE list_id=$1 ORDER BY id", [list])).map(r => r.id);
    assert.equal(expected.length, ITEMS);
    for (const uid of [owner, editor, viewer]) {
      const { rows, pages } = await pull(f.as, uid, list);
      assert.equal(pages, 3, "500 + 500 + 200");
      assert.equal(rows.length, ITEMS);
      assert.equal(new Set(rows.map(r => r.id)).size, ITEMS, "no row twice");
      assert.deepEqual(rows.map(r => r.id), expected, "in id order within the one timestamp");
      assert.equal(rows.filter(r => r.deleted_at !== null).length, ITEMS / 6, "tombstones are pulled");
      assert.ok(rows.every(r => r.name.endsWith("!")));
    }
  } finally { await f.db.close(); }
});

test("sync: a pull is only that list's rows, and a stranger's pull is empty", async () => {
  const f = await fixture();
  try {
    assert.deepEqual((await pull(f.as, stranger, list)).rows, []);
    assert.deepEqual((await pull(f.as, owner, other)).rows, []);
    assert.deepEqual((await pull(f.as, null, list).catch(e => e.code)), "42501");
    const theirs = await pull(f.as, stranger, other);
    assert.equal(theirs.rows.length, 5);
    assert.equal(theirs.pages, 1);
  } finally { await f.db.close(); }
});

test("sync: with a cursor, only later changes come back, a tombstone among them, and a page of exactly 500 is followed by an empty one", async () => {
  const f = await fixture();
  try {
    const first = await pull(f.as, viewer, list);
    const cursor = first.rows.at(-1).updated_at; // the maximum updated_at received, verbatim
    assert.deepEqual((await pull(f.as, viewer, list, cursor)).rows, [], "nothing newer");
    const some = first.rows.slice(0, 3).map(r => r.id);
    await f.as(editor, "UPDATE list_items SET name = 'Edited' WHERE id = $1", [some[0]]);
    // The owner removes it: since 20261219100100 (D20) an editor removes an unticked item only if they added it.
    await f.as(owner, "UPDATE list_items SET deleted_at = now() WHERE id = $1", [some[1]]);
    await f.as(owner, "UPDATE list_items SET is_checked = true WHERE id = $1", [some[2]]);
    const delta = await pull(f.as, viewer, list, cursor);
    assert.deepEqual(delta.rows.map(r => r.id).sort(), [...some].sort());
    assert.equal(delta.rows.find(r => r.id === some[1]).deleted_at !== null, true);
    // Exactly one full page: the app asks for the next and gets nothing, so it stops.
    await f.service(`DELETE FROM list_items WHERE list_id=$1 AND id NOT IN (SELECT id FROM list_items WHERE list_id=$1 ORDER BY id LIMIT ${PAGE})`, [list]);
    const exact = await pull(f.as, viewer, list);
    assert.equal(exact.rows.length, PAGE);
    assert.equal(exact.pages, 2);
  } finally { await f.db.close(); }
});
