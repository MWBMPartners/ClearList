import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { editor, id, other, owner, p1, p2, pending, PLANS, pR, pT, px, R, S1, S2, stranger, T1, TREE, tripFixture, viewer, XR, XS } from "./trips-fixture.mjs";

// Ideas board voting (20261107190000, docs/plans/designs/M9c-votes-web-trip.md
// §A2-A3, tests §A8.1). Olive owns trip R (stops S1, S2, sub-stop T1) shared
// with Eddie (editor), Vera (viewer) and Pat (editor, account being deleted);
// Xavi owns XR/XS; Sam is on nothing. L is Olive's plain shared list.

const L = id(50), iL = id(51);
const NOT_MEMBER = "Not a member of this list";

async function voteFixture() {
  const f = await tripFixture();
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name) VALUES ('${L}','${owner}','Groceries');
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${L}','${owner}','owner','Olive'),
      ('${L}','${editor}','editor','Eddie'),('${L}','${viewer}','viewer','Vera');
    INSERT INTO list_items(id,list_id,user_id,name) VALUES ('${iL}','${L}','${owner}','Milk');`);
  /** clearlist_set_plan_vote as [uid] (null: anon); the stored row it returns. */
  const vote = async (uid, list, item, voted) => (await f.as(uid, "SELECT clearlist_set_plan_vote($1,$2,$3) AS r", [list, item, voted]))[0].r;
  /** Every stored vote, as "<item>|<user>|<voted>", sorted. */
  const stored = async (where = "true", params = []) =>
    (await f.db.query(`SELECT item_id || '|' || user_id || '|' || voted AS k FROM plan_votes WHERE ${where} ORDER BY 1`, params)).rows.map(r => r.k);
  /** The votes [uid] can read, as "<item>|<user>", sorted. */
  const readable = async uid => (await f.as(uid, "SELECT item_id || '|' || user_id AS k FROM plan_votes ORDER BY 1")).map(r => r.k);
  return { ...f, vote, stored, readable };
}
const k = (item, user, voted) => voted === undefined ? `${item}|${user}` : `${item}|${user}|${voted}`;

test("members of the trip vote on its plans, viewers included", async () => {
  const f = await voteFixture();
  try {
    for (const uid of [owner, editor, viewer]) {
      for (const [list, item] of [[R, pR], [S1, p1], [T1, pT]]) {
        const row = await f.vote(uid, list, item, true);
        assert.deepEqual(Object.keys(row).sort(), ["id", "item_id", "list_id", "updated_at", "user_id", "voted"]);
        assert.deepEqual({ item: row.item_id, list: row.list_id, user: row.user_id, voted: row.voted }, { item, list, user: uid, voted: true }, `${uid} ${item}`);
        assert.match(row.id, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
        assert.ok(!Number.isNaN(Date.parse(row.updated_at)), row.updated_at);
        // The reply is the stored row.
        assert.deepEqual((await f.row("plan_votes", row.id, "item_id, list_id, user_id, voted")), { item_id: item, list_id: list, user_id: uid, voted: true });
      }
    }
    assert.equal((await f.stored()).length, 9);
  } finally { await f.db.close(); }
});

test("one vote per member per plan, and taking it back updates the same row", async () => {
  const f = await voteFixture();
  try {
    const first = await f.vote(editor, S1, p1, true);
    const again = await f.vote(editor, S1, p1, true);
    assert.equal(again.id, first.id);
    assert.deepEqual(await f.stored(), [k(p1, editor, true)]);
    const back = await f.vote(editor, S1, p1, false);
    assert.deepEqual([back.id, back.voted], [first.id, false]);
    assert.deepEqual(await f.stored(), [k(p1, editor, false)]);
    const redo = await f.vote(editor, S1, p1, true);
    assert.deepEqual([redo.id, redo.voted], [first.id, true]);
    // Counts per plan: two on p1 (Eddie, Vera), one on pT (Olive), none counted for Eddie's taken-back pT vote.
    await f.vote(viewer, S1, p1, true);
    await f.vote(owner, T1, pT, true);
    await f.vote(editor, T1, pT, true);
    await f.vote(editor, T1, pT, false);
    const counts = (await f.db.query("SELECT item_id, count(*) FILTER (WHERE voted)::int AS n, count(*)::int AS rows FROM plan_votes GROUP BY item_id ORDER BY item_id")).rows;
    assert.deepEqual(counts, [{ item_id: p1, n: 2, rows: 2 }, { item_id: pT, n: 1, rows: 2 }]);
  } finally { await f.db.close(); }
});

test("stamps follow the row lock", async () => {
  const f = await voteFixture();
  try {
    // One transaction: now() would stamp both writes the same.
    await f.asUser(editor);
    await f.db.exec("BEGIN");
    const a = (await f.db.query("SELECT clearlist_set_plan_vote($1,$2,true) AS r", [S1, p1])).rows[0].r;
    await f.db.query("SELECT pg_sleep(0.002)");
    const b = (await f.db.query("SELECT clearlist_set_plan_vote($1,$2,false) AS r", [S1, p1])).rows[0].r;
    await f.db.exec("COMMIT");
    await f.admin();
    assert.equal(a.id, b.id);
    assert.ok(Date.parse(b.updated_at) > Date.parse(a.updated_at), `${a.updated_at} then ${b.updated_at}`);
    const body = (await f.db.query("SELECT pg_get_functiondef('public.clearlist_set_plan_vote(uuid,uuid,boolean)'::regprocedure) AS d")).rows[0].d;
    assert.match(body, /clock_timestamp\(\)/);
    assert.doesNotMatch(body, /\bnow\(\)/);
  } finally { await f.db.close(); }
});

test("a non-member is refused before the plan is read", async () => {
  const f = await voteFixture();
  try {
    const refused = f.refusal("42501", NOT_MEMBER);
    // Sam: a real plan, a plan that doesn't exist, a list that doesn't exist: one answer.
    for (const [list, item] of [[S1, p1], [S1, randomUUID()], [randomUUID(), p1]]) {
      for (const voted of [true, false]) await assert.rejects(f.vote(stranger, list, item, voted), refused, `${list} ${item} ${voted}`);
    }
    // Another trip's owner on R's plans, and a null list.
    for (const [list, item] of [[R, pR], [S1, p1], [T1, pT], [null, p1]]) await assert.rejects(f.vote(other, list, item, true), refused, `${list}`);
    // Anon has no EXECUTE.
    await assert.rejects(f.vote(null, S1, p1, true), f.refusal("42501", /permission denied for function clearlist_set_plan_vote/));
    assert.deepEqual(await f.stored(), []);
  } finally { await f.db.close(); }
});

test("a member's plan must be on the list they name", async () => {
  const f = await voteFixture();
  try {
    const missing = f.refusal("P0002", "No such plan on this list");
    for (const item of [pT, randomUUID()]) {
      for (const voted of [true, false]) await assert.rejects(f.vote(editor, S1, item, voted), missing, `${item} ${voted}`);
    }
    // A plan of another trip, named with a list of this one.
    await assert.rejects(f.vote(editor, R, px, true), missing);
    // Missing arguments.
    for (const [item, voted] of [[null, true], [p1, null]]) await assert.rejects(f.vote(editor, S1, item, voted), f.refusal("22023", "Invalid vote"));
    assert.deepEqual(await f.stored(), []);
  } finally { await f.db.close(); }
});

test("votes are for live plans of trips; taking one back always works", async () => {
  const f = await voteFixture();
  try {
    // A plain shared list's item: no vote, but an un-vote lands.
    await assert.rejects(f.vote(editor, L, iL, true), f.refusal("23514", "Votes are for trips"));
    assert.equal((await f.vote(editor, L, iL, false)).voted, false);
    // A tombstoned plan: the same.
    await f.as(owner, "UPDATE list_items SET deleted_at=now() WHERE id=$1", [p2]);
    await assert.rejects(f.vote(editor, S2, p2, true), f.refusal("23514", "The plan was deleted"));
    assert.equal((await f.vote(editor, S2, p2, false)).voted, false);
    assert.equal((await f.vote(viewer, S2, p2, false)).voted, false);
    // A deleted stop's plans: nobody is a member of a deleted list any more.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S1]);
    for (const uid of [owner, editor, viewer]) {
      for (const [list, item] of [[S1, p1], [T1, pT]]) {
        for (const voted of [true, false]) await assert.rejects(f.vote(uid, list, item, voted), f.refusal("42501", NOT_MEMBER), `${uid} ${item} ${voted}`);
      }
    }
    // The trip itself deleted: its own plans too.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    await assert.rejects(f.vote(owner, R, pR, true), f.refusal("42501", NOT_MEMBER));
    assert.deepEqual(await f.stored(), [k(iL, editor, false), k(p2, editor, false), k(p2, viewer, false)].sort());
  } finally { await f.db.close(); }
});

test("members read every vote in the tree and nothing outside it", async () => {
  const f = await voteFixture();
  try {
    await f.vote(owner, R, pR, true);
    await f.vote(editor, S1, p1, true);
    await f.vote(viewer, T1, pT, false);
    await f.vote(editor, S2, p2, true);
    await f.vote(other, XS, px, true);
    const tree = [k(pR, owner), k(p1, editor), k(pT, viewer), k(p2, editor)].sort();
    for (const uid of [owner, editor, viewer]) assert.deepEqual(await f.readable(uid), tree, uid);
    // Sam sees nothing; Xavi only his own trip's vote, which Olive's members never see.
    assert.deepEqual(await f.readable(stranger), []);
    assert.deepEqual(await f.readable(other), [k(px, other)]);
    // Anon has no SELECT.
    await assert.rejects(f.as(null, "SELECT 1 FROM plan_votes"), f.refusal("42501", /permission denied for table plan_votes/));
    // A deleted stop's votes go dark for everyone (the stop and its sub-stop); a deleted trip's, all of them.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [S1]);
    for (const uid of [owner, editor, viewer]) assert.deepEqual(await f.readable(uid), [k(pR, owner), k(p2, editor)].sort(), uid);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    for (const uid of [owner, editor, viewer]) assert.deepEqual(await f.readable(uid), [], uid);
    // They're kept, hidden: the server deletes votes only in the clean-ups.
    assert.equal((await f.stored()).length, 5);
  } finally { await f.db.close(); }
});

test("nobody writes the table directly", async () => {
  const f = await voteFixture();
  try {
    const row = await f.vote(editor, S1, p1, true);
    const denied = f.refusal("42501", /permission denied for table plan_votes/);
    for (const uid of [owner, editor, viewer]) {
      await assert.rejects(f.as(uid, "INSERT INTO plan_votes(item_id,list_id,user_id,voted) VALUES ($1,$2,$3,true)", [pR, R, uid]), denied, uid);
      await assert.rejects(f.as(uid, "UPDATE plan_votes SET voted=false WHERE id=$1", [row.id]), denied, uid);
      await assert.rejects(f.as(uid, "DELETE FROM plan_votes WHERE id=$1", [row.id]), denied, uid);
    }
    for (const sql of ["INSERT INTO plan_votes(item_id,list_id,user_id,voted) VALUES ($1,$2,$3,true)", "DELETE FROM plan_votes WHERE item_id=$1 AND list_id=$2 AND user_id=$3"]) {
      await assert.rejects(f.as(null, sql, [pR, R, owner]), denied);
    }
    assert.deepEqual(await f.stored(), [k(p1, editor, true)]);
    // The RPC has no parameter naming the voter.
    assert.equal((await f.db.query("SELECT pg_get_function_arguments('public.clearlist_set_plan_vote(uuid,uuid,boolean)'::regprocedure) AS a")).rows[0].a,
      "p_list uuid, p_item uuid, p_voted boolean");
  } finally { await f.db.close(); }
});

test("leaving or being removed from the trip takes your votes in every stop; Stop Sharing takes everyone's", async () => {
  const f = await voteFixture();
  try {
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Eddie')", [XR, editor]);
    for (const [list, item] of [[R, pR], [S1, p1], [T1, pT], [XS, px]]) await f.vote(editor, list, item, true);
    await f.vote(viewer, S1, p1, true);
    await f.vote(viewer, T1, pT, false);
    await f.vote(owner, R, pR, true);
    await f.vote(editor, L, iL, false);
    // Olive removes Eddie from the trip (as herself: she has no DELETE grant on plan_votes).
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING 1", [R, editor])).length, 1);
    assert.deepEqual(await f.stored(), [k(px, editor, true), k(p1, viewer, true), k(pT, viewer, false), k(pR, owner, true), k(iL, editor, false)].sort());
    // Leaving, by the member's own DELETE.
    assert.equal((await f.as(viewer, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING 1", [R, viewer])).length, 1);
    assert.deepEqual(await f.stored(), [k(px, editor, true), k(pR, owner, true), k(iL, editor, false)].sort());
    // Stop Sharing deletes every membership, the owner's included: no vote is left in the tree.
    await f.vote(owner, S2, p2, true);
    assert.equal((await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1 RETURNING 1", [R])).length, 2);
    assert.deepEqual(await f.stored("list_id = ANY($1)", [TREE]), []);
    // Another trip's and another list's votes stay.
    assert.deepEqual(await f.stored(), [k(px, editor, true), k(iL, editor, false)].sort());
  } finally { await f.db.close(); }
});

test("a list that leaves its trip drops its votes", async () => {
  const f = await voteFixture();
  try {
    await f.vote(editor, S1, p1, true);
    await f.vote(viewer, T1, pT, true);
    await f.vote(owner, T1, pT, false);
    // A move within the trip keeps them.
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1 WHERE id=$2", [S2, T1]);
    assert.equal((await f.stored("list_id=$1", [T1])).length, 2);
    // A member's attempt to move it out keeps the shape (M5's guard), and the votes.
    await f.as(editor, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [T1]);
    assert.equal((await f.row("grocery_lists", T1, "root_list_id")).root_list_id, R);
    assert.equal((await f.stored("list_id=$1", [T1])).length, 2);
    // The owner moves it to the top level, sending parent_list_id alone (the guard clears root_list_id).
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=NULL WHERE id=$1", [T1]);
    assert.equal((await f.row("grocery_lists", T1, "root_list_id")).root_list_id, null);
    assert.deepEqual(await f.stored(), [k(p1, editor, true)]);
    // Re-sending the same parent drops nothing.
    await f.as(owner, "UPDATE grocery_lists SET parent_list_id=$1, sort_order_in_parent=0 WHERE id=$2", [R, S1]);
    assert.deepEqual(await f.stored(), [k(p1, editor, true)]);
  } finally { await f.db.close(); }
});

test("deleting a plan or a list for good deletes its votes", async () => {
  const f = await voteFixture();
  try {
    for (const [list, item] of [[R, pR], [S1, p1], [T1, pT], [S2, p2]]) await f.vote(editor, list, item, true);
    await f.vote(viewer, S1, p1, true);
    await f.vote(other, XS, px, true);
    // A plan deleted for good. Since 20261219100100 (D26) no member hard-deletes an item of a shared list (an editor's
    // DELETE reaches no row); the service role still can.
    assert.equal((await f.as(editor, "DELETE FROM list_items WHERE id=$1 RETURNING 1", [p1])).length, 0);
    assert.equal((await f.service("DELETE FROM list_items WHERE id=$1 RETURNING 1", [p1])).length, 1);
    assert.deepEqual(await f.stored("item_id=$1", [p1]), []);
    // The trip deleted for good by its owner: everything in the tree goes, by cascade.
    assert.equal((await f.as(owner, "DELETE FROM grocery_lists WHERE id=$1 RETURNING 1", [R])).length, 1);
    assert.deepEqual(await f.stored("item_id = ANY($1) OR list_id = ANY($2)", [PLANS, TREE]), []);
    assert.deepEqual(await f.stored(), [k(px, other, true)]);
  } finally { await f.db.close(); }
});

test("deleting an account deletes its votes and nobody else's", async () => {
  const f = await voteFixture();
  try {
    await f.vote(editor, S1, p1, true);
    await f.vote(editor, T1, pT, false);
    await f.vote(viewer, S1, p1, true);
    await f.vote(owner, R, pR, true);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [editor]);
    assert.deepEqual(await f.stored(), [k(p1, viewer, true), k(pR, owner, true)].sort());
  } finally { await f.db.close(); }
});

test("pending accounts can't vote or read votes", async () => {
  const f = await voteFixture();
  try {
    await f.vote(editor, S1, p1, true);
    await f.vote(owner, R, pR, true);
    // Pat is an editor of R whose account is being deleted.
    for (const [list, item] of [[R, pR], [S1, p1]]) {
      for (const voted of [true, false]) await assert.rejects(f.vote(pending, list, item, voted), f.refusal("42501", NOT_MEMBER));
    }
    assert.deepEqual(await f.readable(pending), []);
    assert.equal((await f.stored()).length, 2);
  } finally { await f.db.close(); }
});

test("the availability probe is a primary-key lookup", async () => {
  const f = await voteFixture();
  try {
    await f.db.exec(`INSERT INTO list_items(id,list_id,user_id,name) SELECT gen_random_uuid(), '${S1}', '${owner}', 'Idea ' || n FROM generate_series(1, 2000) n;
      INSERT INTO plan_votes(item_id,list_id,user_id,voted) SELECT id, list_id, '${editor}', true FROM list_items WHERE list_id = '${S1}';
      ANALYZE plan_votes;`);
    // GET /rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000 (design §A4.1).
    const probe = "SELECT id FROM plan_votes WHERE id = '00000000-0000-0000-0000-000000000000'";
    for (const uid of [editor, stranger]) {
      assert.deepEqual(await f.as(uid, probe), [], uid);
      const plan = (await f.as(uid, `EXPLAIN ${probe}`)).map(r => r["QUERY PLAN"]).join("\n");
      assert.match(plan, /Index (Only )?Scan using plan_votes_pkey on plan_votes/, plan);
      assert.doesNotMatch(plan, /Seq Scan/, plan);
    }
  } finally { await f.db.close(); }
});
