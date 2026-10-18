import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, id, list, sharedList } from "./scan-fixture.mjs";

// Collaboration extras (20261019120000) against the recovered live schema and
// every pending migration: due dates and event details sync as columns, and
// "who's coming".

const dave = id(5);   // on nobody's list

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');`);
  return f;
}

test("due dates and event details are ordinary synced columns, within bounds", async () => {
  const f = await fixture();
  try {
    await f.as(bob, "UPDATE list_items SET due_at='2026-10-25T18:00:00Z' WHERE id=$1", [id(21)]);
    await f.as(bob, "UPDATE grocery_lists SET event_at='2026-10-25T19:00:00Z', event_place='12 High St' WHERE id=$1", [list]);
    const row = (await f.db.query("SELECT due_at FROM list_items WHERE id=$1", [id(21)])).rows[0];
    assert.equal(row.due_at.toISOString(), "2026-10-25T18:00:00.000Z");
    const event = (await f.db.query("SELECT event_at, event_place FROM grocery_lists WHERE id=$1", [list])).rows[0];
    assert.deepEqual([event.event_at.toISOString(), event.event_place], ["2026-10-25T19:00:00.000Z", "12 High St"]);
    await assert.rejects(f.as(bob, "UPDATE grocery_lists SET event_place=$1 WHERE id=$2", ["p".repeat(201), list]),
      /grocery_lists_event_place_length/);
    // Viewers still can't edit.
    assert.deepEqual(await f.as(carol, "UPDATE grocery_lists SET event_place='x' WHERE id=$1 RETURNING id", [list]), []);
  } finally { await f.db.close(); }
});

test("who's coming: each member sets their own reply; members read them; others can't", async () => {
  const f = await fixture();
  try {
    const reply = (uid, status) => f.as(uid, "SELECT clearlist_set_rsvp($1, $2)", [list, status]);
    await reply(bob, "going");
    await reply(carol, "maybe");      // viewers reply too
    await reply(alice, "not_going");
    await reply(bob, "maybe");
    const replies = async uid => (await f.as(uid, "SELECT user_id, status FROM list_rsvps ORDER BY status, user_id")).map(r => [r.user_id, r.status]);
    assert.deepEqual(await replies(alice), [[bob, "maybe"], [carol, "maybe"], [alice, "not_going"]].sort((a, b) => (a[1] + a[0]).localeCompare(b[1] + b[0])));
    assert.deepEqual(await replies(dave), []);
    await reply(carol, null);
    assert.equal((await replies(bob)).length, 2);
    await assert.rejects(reply(dave, "going"), /Not a member/);
    await assert.rejects(reply(bob, "yes please"), /Invalid reply/);
    await f.asUser(bob);
    await assert.rejects(f.db.query("INSERT INTO list_rsvps(list_id,user_id,status) VALUES($1,$2,'going')", [list, bob]), /permission denied/);
    await f.admin();
    // Leaving takes the reply with it.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, bob]);
    assert.deepEqual(await replies(alice), [[alice, "not_going"]]);
  } finally { await f.db.close(); }
});
