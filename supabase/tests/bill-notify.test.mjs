import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, billFixture, editor, editor2, id, L, l2, other, owner, payer, pending, R, S1, SB, stranger, T1, viewer, XL } from "./bills-fixture.mjs";

// clearlist_prepare_bill_notification (20261107160000), which list-notify's
// kind "bill" calls as the service role (bill-notify-handler.test.mjs covers
// the handler): once per bill, from its creator, to the bill's other member
// participants who are still on the list, active and not muting it, at most
// one bill a minute per person and list.

const token = c => c.repeat(64);
const DEVICES = { [owner]: "a", [editor]: "b", [payer]: "c", [editor2]: "d", [viewer]: "e", [pending]: "f", [stranger]: "1", [other]: "2" };

async function fixture() {
  const f = await billFixture();
  for (const [uid, c] of Object.entries(DEVICES)) {
    // Pat's account is mid-deletion, so her device is one she registered before.
    if (uid === pending) await f.db.query("INSERT INTO clearlist_push_devices(token,user_id,environment,platform) VALUES ($1,$2,'production','apns')", [token(c), uid]);
    else await f.as(uid, "SELECT clearlist_register_push_device($1,'production')", [token(c)]);
  }
  const prepare = async (list, bill, actor) => (await f.service("SELECT clearlist_prepare_bill_notification($1,$2,$3) AS r", [list, bill, actor]))[0].r;
  const tokens = result => result.batches.flatMap(b => b.devices.map(d => d.token)).sort();
  const notified = async bill => (await f.row("bills", bill, "notified_at")).notified_at !== null;
  /** A minute passes for the throttle. */
  const later = () => f.db.exec("UPDATE clearlist_list_notifications SET sent_at = sent_at - interval '2 minutes'");
  /** Eddie's new open bill id(n) on [list] with one line, id(n + 1), and [people] on it, id(n + 2)... */
  const bill = async (n, list, people) => {
    await f.as(editor, "INSERT INTO bills(id,list_id,currency,source) VALUES ($1,$2,'GBP','manual')", [id(n), list]);
    await f.as(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'Tea',300)", [id(n + 1), id(n)]);
    for (const [i, uid] of people.entries()) {
      await f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(n + 2 + i), id(n), uid]);
    }
    return id(n);
  };
  return { ...f, prepare, tokens, notified, later, bill };
}

test("a bill is announced once, by its creator, to its other member participants", async () => {
  const f = await fixture();
  try {
    // Only the creator may announce it, on its own list, while active and on the list.
    for (const actor of [owner, payer, editor2, viewer, stranger, other, pending]) assert.deepEqual(await f.prepare(L, B, actor), { status: "forbidden" }, actor);
    for (const [list, bill] of [[XL, B], [L, id(999)], [T1, B]]) assert.deepEqual(await f.prepare(list, bill, editor), { status: "forbidden" }, `${list} ${bill}`);
    assert.equal(await f.notified(B), false);

    const sent = await f.prepare(L, B, editor);
    assert.deepEqual({ ...sent, batches: undefined }, {
      status: "send", actor: "Eddie", list: { name: "Dinner club", emoji: "🍝", type: "general" },
      bill: { id: B, merchant: "Dishoom", source: "scan" }, batches: undefined,
    });
    // One batch, shaped as list-notify reads every kind's.
    assert.deepEqual(sent.batches.map(b => ({ ...b, devices: b.devices.length })), [{ count: 1, names: [], all_done: false, note: null, devices: 4 }]);
    // Olive, Paula, Evan and Vera; not Eddie himself, Pat (mid-deletion), Gus (a guest), or anyone off the bill.
    assert.deepEqual(f.tokens(sent), [token("a"), token("c"), token("d"), token("e")].sort());
    assert.deepEqual(sent.batches[0].devices.find(d => d.token === token("a")), { token: token("a"), environment: "production", platform: "apns" });
    // Once per bill: marked, and never again, even after the throttle.
    assert.equal(await f.notified(B), true);
    assert.deepEqual(await f.prepare(L, B, editor), { status: "nothing" });
    await f.later();
    assert.deepEqual(await f.prepare(L, B, editor), { status: "nothing" });

    // A creator who left the list, a deleted bill and a deleted list are forbidden.
    await f.bill(800, L, [viewer]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor]);
    assert.deepEqual(await f.prepare(L, id(800), editor), { status: "forbidden" });
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'editor')", [L, editor]);
    await f.db.query("UPDATE bills SET deleted_at=now() WHERE id=$1", [id(800)]);
    assert.deepEqual(await f.prepare(L, id(800), editor), { status: "forbidden" });
    await f.db.query("UPDATE bills SET deleted_at=NULL WHERE id=$1", [id(800)]);
    await f.db.query("UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [L]);
    assert.deepEqual(await f.prepare(L, id(800), editor), { status: "forbidden" });
    assert.equal(await f.notified(id(800)), false);
    // Missing arguments are refused outright.
    for (const args of [[null, B, editor], [L, null, editor], [L, B, null]]) {
      await assert.rejects(f.prepare(...args), f.refusal("22023", "Invalid bill notification"), JSON.stringify(args));
    }
  } finally { await f.db.close(); }
});

test("the caller is authorised before the bill is locked: only its creator's call locks the row", async () => {
  const f = await fixture();
  try {
    const xmax = async bill => (await f.db.query("SELECT xmax::text AS x FROM bills WHERE id=$1", [bill])).rows[0].x;
    // One call in a transaction that's rolled back: its answer, and whether it locked the bill (the row's xmax
    // becomes this transaction's id).
    const call = async (actor, bill) => {
      await f.db.exec("BEGIN");
      try {
        const before = await xmax(bill);
        await f.asUser(null, "service_role");
        const r = (await f.db.query("SELECT clearlist_prepare_bill_notification($1,$2,$3) AS r", [L, bill, actor])).rows[0].r;
        await f.admin();
        return { status: r.status, locked: (await xmax(bill)) !== before };
      } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    };
    // Anyone who calls list-notify can name any bill: none of them locks it.
    for (const actor of [stranger, other, viewer, owner, payer, pending]) assert.deepEqual(await call(actor, B), { status: "forbidden", locked: false }, actor);
    // Its creator's call does (B2 has nobody else on it, so nothing is sent or marked).
    assert.deepEqual(await call(editor, B2), { status: "nothing", locked: true });
    const body = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.clearlist_prepare_bill_notification(uuid,uuid,uuid)'::regprocedure")).rows[0].prosrc;
    assert.ok(body.indexOf("created_by IS DISTINCT FROM p_actor") < body.indexOf("FOR UPDATE"), body);
    // Under the lock it's read again: deleted, or its creator released, while the call waited.
    assert.match(body, /FOR UPDATE;\s+(--[^\n]*\n\s+)?IF NOT FOUND OR v_bill\.created_by IS DISTINCT FROM p_actor THEN\s+RETURN json_build_object\('status', 'forbidden'\);/);
  } finally { await f.db.close(); }
});

test("guests, former members, muted lists and inactive accounts hear nothing; one bill a minute per person and list", async () => {
  const f = await fixture();
  try {
    // Vera mutes the list, Evan leaves it (his place stays), Paula's account is deleted (her place becomes a former member's).
    await f.as(viewer, "SELECT clearlist_set_list_muted($1, true)", [L]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [payer]);
    assert.deepEqual(await f.row("bill_participants", id(63), "kind, user_id"), { kind: "former", user_id: null });
    const sent = await f.prepare(L, B, editor);
    assert.equal(sent.status, "send");
    assert.deepEqual(f.tokens(sent), [token("a")]);

    // Eddie's next bill on the same list within a minute waits, and isn't marked.
    await f.bill(810, L, [owner, viewer]);
    const wait = await f.prepare(L, id(810), editor);
    assert.equal(wait.status, "wait");
    assert.ok(wait.retry_after >= 1 && wait.retry_after <= 60, String(wait.retry_after));
    assert.equal(await f.notified(id(810)), false);
    // The throttle is per person and list: Eddie's bill on the trip's stop goes, and so would Olive's on this list.
    await f.bill(820, S1, [owner, viewer]);
    assert.deepEqual(f.tokens(await f.prepare(S1, id(820), editor)), [token("a"), token("e")].sort());
    // A minute later the waiting bill goes; Vera stays muted on this list.
    await f.later();
    assert.deepEqual(f.tokens(await f.prepare(L, id(810), editor)), [token("a")]);
    // Unmuted, she hears the next one; nobody without a device is listed.
    await f.as(viewer, "SELECT clearlist_set_list_muted($1, false)", [L]);
    await f.bill(830, L, [viewer, owner]);
    await f.later();
    assert.deepEqual(f.tokens(await f.prepare(L, id(830), editor)), [token("a"), token("e")].sort());
    await f.db.query("DELETE FROM clearlist_push_devices WHERE user_id = ANY($1)", [[owner, viewer]]);
    await f.bill(840, L, [owner, viewer]);
    await f.later();
    const silent = await f.prepare(L, id(840), editor);
    assert.deepEqual([silent.status, f.tokens(silent)], ["send", []]);
    assert.equal(await f.notified(id(840)), true);
  } finally { await f.db.close(); }
});

test("nothing is marked while nobody else is on the bill", async () => {
  const f = await fixture();
  try {
    // B2: Eddie's bill with a line and nobody on it.
    assert.deepEqual(await f.prepare(L, B2, editor), { status: "nothing" });
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(850), B2, editor]);
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Gus')", [id(851), B2]);
    assert.deepEqual(await f.prepare(L, B2, editor), { status: "nothing" });
    // Nor without a live line, nor once it's closed; and a removed member doesn't count.
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(852), B2, viewer]);
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [l2]);
    assert.deepEqual(await f.prepare(L, B2, editor), { status: "nothing" });
    await f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [l2]);
    await f.as(editor, "UPDATE bills SET status='closed' WHERE id=$1", [B2]);
    assert.deepEqual(await f.prepare(L, B2, editor), { status: "nothing" });
    await f.as(editor, "UPDATE bills SET status='open' WHERE id=$1", [B2]);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [id(852)]);
    assert.deepEqual(await f.prepare(L, B2, editor), { status: "nothing" });
    assert.equal(await f.notified(B2), false);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_list_notifications WHERE kind='bill'")).rows[0].n, 0);
    // Vera comes back: now it goes, to her, with no merchant (list-notify words it "added a bill").
    await f.as(editor, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [id(852)]);
    const sent = await f.prepare(L, B2, editor);
    assert.deepEqual([sent.status, sent.bill, f.tokens(sent)], ["send", { id: B2, merchant: null, source: "manual" }, [token("e")]]);
    assert.equal(await f.notified(B2), true);
  } finally { await f.db.close(); }
});

test("a stop's bill: who may announce it, who hears and mutes are the trip's", async () => {
  const f = await fixture();
  try {
    // Olive's bill SB on the sub-stop T1; Eddie and Vera (members of the trip R) join it.
    for (const [n, uid] of [[0, editor], [1, viewer]]) await f.as(uid, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(860 + n), SB, uid]);
    // Vera mutes the trip (her membership is on the root): she doesn't hear the stop's bill.
    await f.as(viewer, "SELECT clearlist_set_list_muted($1, true)", [R]);
    assert.deepEqual(await f.prepare(T1, SB, editor), { status: "forbidden" });
    const sent = await f.prepare(T1, SB, owner);
    assert.deepEqual([sent.status, sent.actor, sent.list.name, f.tokens(sent)], ["send", "Olive", "Trastevere", [token("b")]]);
    // The rate-limit row is the stop's own.
    assert.deepEqual((await f.db.query("SELECT list_id FROM clearlist_list_notifications WHERE kind='bill'")).rows, [{ list_id: T1 }]);
  } finally { await f.db.close(); }
});
