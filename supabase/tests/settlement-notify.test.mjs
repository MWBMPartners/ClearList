import assert from "node:assert/strict";
import test from "node:test";
import { billFixture, editor, editor2, id, L, other, owner, payer, pending, R, S1, stranger, T1, viewer, XL } from "./bills-fixture.mjs";

// clearlist_prepare_settlement_notification (20261107170000, design §3.5),
// which list-notify's kind "settlement" calls as the service role
// (settlement-notify-handler.test.mjs covers the handler): once for each step
// of a payment, from its recorder (pending) or the one who answered it
// (confirmed, declined), to the other side, while they're on the list,
// active and not muting it, at most one alert of each kind a minute from one
// person to another.

const token = c => c.repeat(64);
const DEVICES = { [owner]: "a", [editor]: "b", [payer]: "c", [editor2]: "d", [viewer]: "e", [pending]: "f", [stranger]: "1", [other]: "2" };
const PAID = { paid_minor: 2799, paid_currency: "GBP", fx_date: "2026-11-12" };

async function fixture() {
  const f = await billFixture();
  for (const [uid, c] of Object.entries(DEVICES)) {
    // Pat's account is mid-deletion, so her device is one she registered before.
    if (uid === pending) await f.db.query("INSERT INTO clearlist_push_devices(token,user_id,environment,platform) VALUES ($1,$2,'production','apns')", [token(c), uid]);
    else await f.as(uid, "SELECT clearlist_register_push_device($1,'production')", [token(c)]);
  }
  let n = 700;
  /** Records a settlement as [uid] (550 GBP on the dinner list unless [fields] say otherwise); the stored row. */
  const settle = async (uid, fields) => {
    const row = { id: id(n++), list_id: L, amount_minor: 550, currency: "GBP", ...fields };
    const keys = Object.keys(row);
    return (await f.as(uid, `INSERT INTO bill_settlements(${keys}) VALUES (${keys.map((_, i) => `$${i + 1}`)}) RETURNING *`, keys.map(k => row[k])))[0];
  };
  /** Records [rows] as [uid] in one statement (a group, as the apps send it); the stored rows. */
  const together = (uid, rows) => {
    const full = rows.map(r => ({ id: id(n++), list_id: L, currency: "GBP", ...r }));
    const keys = [...new Set(full.flatMap(Object.keys))];
    const values = full.map((_, i) => `(${keys.map((_, j) => `$${i * keys.length + j + 1}`)})`).join(",");
    return f.as(uid, `INSERT INTO bill_settlements(${keys}) VALUES ${values} RETURNING *`, full.flatMap(r => keys.map(k => r[k] ?? null)));
  };
  const confirm = async (uid, row) => (await f.as(uid, "SELECT clearlist_confirm_settlement($1) AS r", [row]))[0].r;
  const decline = async (uid, row) => (await f.as(uid, "SELECT clearlist_decline_settlement($1) AS r", [row]))[0].r;
  const prepare = async (list, row, actor) => (await f.service("SELECT clearlist_prepare_settlement_notification($1,$2,$3) AS r", [list, row, actor]))[0].r;
  const tokens = result => result.batches.flatMap(b => b.devices.map(d => d.token)).sort();
  const marks = row => f.row("bill_settlements", row, "notified_at IS NOT NULL AS asked, answer_notified_at IS NOT NULL AS answered");
  /** A minute passes for the throttle. */
  const later = () => f.db.exec(`UPDATE bill_settlements SET notified_at = notified_at - interval '2 minutes',
    answer_notified_at = answer_notified_at - interval '2 minutes'`);
  return { ...f, settle, together, confirm, decline, prepare, tokens, marks, later };
}

test("a pending payment is announced once, by its recorder, to the one who confirms it", async () => {
  const f = await fixture();
  try {
    const first = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
    // Only its recorder announces it, with its own list, while active and on the list; Paula, who confirms it, has nothing
    // to announce yet; anyone else, another list, or an id that isn't there is forbidden.
    assert.deepEqual(await f.prepare(L, first, payer), { status: "nothing" });
    for (const actor of [owner, editor, editor2, stranger, other, pending]) assert.deepEqual(await f.prepare(L, first, actor), { status: "forbidden" }, actor);
    for (const [list, row] of [[XL, first], [T1, first], [L, id(999)]]) assert.deepEqual(await f.prepare(list, row, viewer), { status: "forbidden" }, `${list} ${row}`);
    assert.deepEqual(await f.marks(first), { asked: false, answered: false });

    const sent = await f.prepare(L, first, viewer);
    assert.deepEqual({ ...sent, batches: undefined }, {
      status: "send", actor: "Vera", list: { name: "Dinner club", emoji: "🍝", type: "general" },
      settlement: { id: first, event: "pending", amount_minor: 550, currency: "GBP", converted: false, payer: null }, batches: undefined,
    });
    // One batch, shaped as list-notify reads every kind's, to Paula's device only.
    assert.deepEqual(sent.batches.map(b => ({ ...b, devices: b.devices.length })), [{ count: 1, names: [], all_done: false, note: null, devices: 1 }]);
    assert.deepEqual(sent.batches[0].devices, [{ token: token("c"), environment: "production", platform: "apns" }]);
    // Once: marked, and never again, even after the throttle.
    assert.deepEqual(await f.marks(first), { asked: true, answered: false });
    assert.deepEqual(await f.prepare(L, first, viewer), { status: "nothing" });
    await f.later();
    assert.deepEqual(await f.prepare(L, first, viewer), { status: "nothing" });

    // Someone else's record names who paid: "Olive says Vera paid you", "Olive says Gus paid you".
    const olive = (await f.settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })).id;
    assert.deepEqual((await f.prepare(L, olive, owner)).settlement, { id: olive, event: "pending", amount_minor: 551, currency: "GBP", converted: false, payer: "Vera" });
    await f.later();
    const gus = (await f.settle(owner, { from_guest: "Gus", to_user_id: payer, amount_minor: 552 })).id;
    assert.equal((await f.prepare(L, gus, owner)).settlement.payer, "Gus");
    // A record that counted at once, or one cancelled before it was announced, has nothing to announce.
    const own = (await f.settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 553 })).id;
    assert.deepEqual(await f.prepare(L, own, payer), { status: "nothing" });
    assert.deepEqual(await f.prepare(L, own, viewer), { status: "forbidden" });
    const cancelled = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 554 })).id;
    await f.as(viewer, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1", [cancelled]);
    await f.later();
    assert.deepEqual(await f.prepare(L, cancelled, viewer), { status: "nothing" });
    assert.deepEqual(await f.marks(cancelled), { asked: false, answered: false });
    // Missing arguments are refused outright.
    for (const args of [[null, first, viewer], [L, null, viewer], [L, first, null]]) {
      await assert.rejects(f.prepare(...args), f.refusal("22023", "Invalid settlement notification"), JSON.stringify(args));
    }
  } finally { await f.db.close(); }
});

test("the answer is announced once, by whoever answered it, to the payer (a converted settle-up's to its recorder)", async () => {
  const f = await fixture();
  try {
    const first = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
    await f.prepare(L, first, viewer);
    // Paula confirms it and announces that, to Vera. Vera has nothing to announce now; nobody else may.
    await f.confirm(payer, first);
    assert.deepEqual(await f.prepare(L, first, viewer), { status: "nothing" });
    for (const actor of [owner, editor, stranger]) assert.deepEqual(await f.prepare(L, first, actor), { status: "forbidden" }, actor);
    const yes = await f.prepare(L, first, payer);
    assert.deepEqual([yes.actor, yes.settlement, f.tokens(yes)],
      ["Paula", { id: first, event: "confirmed", amount_minor: 550, currency: "GBP", converted: false, payer: null }, [token("e")]]);
    assert.deepEqual(await f.marks(first), { asked: true, answered: true });
    assert.deepEqual(await f.prepare(L, first, payer), { status: "nothing" });
    // Declined ("Paula hasn't received your £5.51 yet"), once.
    const second = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })).id;
    await f.decline(payer, second);
    await f.later();
    const no = await f.prepare(L, second, payer);
    assert.deepEqual([no.settlement.event, no.settlement.amount_minor, f.tokens(no)], ["declined", 551, [token("e")]]);
    assert.deepEqual(await f.prepare(L, second, payer), { status: "nothing" });
    // The owner's record of Vera's payment: Paula's answer goes to Vera, who paid, not to the owner.
    const olive = (await f.settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
    await f.confirm(payer, olive);
    await f.later();
    assert.deepEqual(f.tokens(await f.prepare(L, olive, payer)), [token("e")]);
    // A guest paid: nobody to tell, and nothing is marked.
    const gus = (await f.settle(owner, { from_guest: "Gus", to_user_id: payer, amount_minor: 553 })).id;
    await f.confirm(payer, gus);
    await f.later();
    assert.deepEqual(await f.prepare(L, gus, payer), { status: "nothing" });
    assert.deepEqual(await f.marks(gus), { asked: false, answered: false });
    // Paula's converted settle-up: she asks Vera, with what was paid; every row of it is marked, so its other row's id is
    // nothing; Vera confirms it and tells Paula, who recorded it.
    const hers = await f.together(payer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2340, group_id: id(950), ...PAID },
      { from_user_id: payer, to_user_id: viewer, amount_minor: 1000, currency: "EUR", group_id: id(950), ...PAID }]);
    const asked = await f.prepare(L, hers[1].id, payer);
    assert.deepEqual([asked.settlement, f.tokens(asked)],
      [{ id: hers[1].id, event: "pending", amount_minor: 2799, currency: "GBP", converted: true, payer: null }, [token("e")]]);
    assert.deepEqual(await f.prepare(L, hers[0].id, payer), { status: "nothing" });
    await f.confirm(viewer, hers[0].id);
    const told = await f.prepare(L, hers[0].id, viewer);
    assert.deepEqual([told.settlement.event, told.settlement.converted, told.settlement.amount_minor, f.tokens(told)], ["confirmed", true, 2799, [token("c")]]);
    // Chunks: the payment's rows added up.
    const chunks = await f.together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(951) },
      { from_user_id: viewer, to_user_id: payer, amount_minor: 7, group_id: id(951) }]);
    await f.later();
    assert.equal((await f.prepare(L, chunks[0].id, viewer)).settlement.amount_minor, 1000000007);
  } finally { await f.db.close(); }
});

test("the caller is authorised before the rows are locked: only the recorder's or the answerer's call locks them", async () => {
  const f = await fixture();
  try {
    const first = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
    const xmax = async row => (await f.db.query("SELECT xmax::text AS x FROM bill_settlements WHERE id=$1", [row])).rows[0].x;
    // One call in a transaction that's rolled back: its answer, and whether it locked the row (its xmax becomes this
    // transaction's id).
    const call = async (sql, uid, role, params) => {
      await f.db.exec("BEGIN");
      try {
        const before = await xmax(first);
        await f.asUser(uid, role);
        const r = (await f.db.query(sql, params)).rows[0].r;
        await f.admin();
        return { status: r.status, locked: (await xmax(first)) !== before };
      } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    };
    const announce = actor => call("SELECT clearlist_prepare_settlement_notification($1,$2,$3) AS r", null, "service_role", [L, first, actor]);
    // Anyone who calls list-notify can name any payment: none of them locks it.
    for (const actor of [stranger, other, owner, editor, pending]) assert.deepEqual(await announce(actor), { status: "forbidden", locked: false }, actor);
    assert.deepEqual(await announce(payer), { status: "nothing", locked: true });
    assert.deepEqual(await announce(viewer), { status: "send", locked: true });
    // Nor does anyone else's answer: only the one who confirms it locks it.
    for (const uid of [stranger, owner, viewer]) {
      assert.deepEqual(await call("SELECT clearlist_confirm_settlement($1) AS r", uid, "authenticated", [first]), { status: "forbidden", locked: false }, uid);
    }
    assert.deepEqual(await call("SELECT clearlist_confirm_settlement($1) AS r", payer, "authenticated", [first]), { status: "confirmed", locked: true });
    // Under the lock the row is read again: answered, cancelled or released while the call waited.
    const body = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.clearlist_prepare_settlement_notification(uuid,uuid,uuid)'::regprocedure")).rows[0].prosrc;
    assert.ok(body.indexOf("v_row.created_by IS DISTINCT FROM p_actor AND v_row.authority IS DISTINCT FROM p_actor") < body.indexOf("FOR UPDATE"), body);
    assert.match(body, /ORDER BY s\.id FOR UPDATE;\s+SELECT s\.list_id, s\.group_id, s\.status, s\.deleted_at/);
  } finally { await f.db.close(); }
});

test("muted lists are kept, people who left or whose accounts go hear nothing; one alert a minute from one person to another", async () => {
  const f = await fixture();
  try {
    // Paula mutes the list: it's still marked, with no device.
    await f.as(payer, "SELECT clearlist_set_list_muted($1, true)", [L]);
    const first = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
    const muted = await f.prepare(L, first, viewer);
    assert.deepEqual([muted.status, f.tokens(muted)], ["send", []]);
    assert.deepEqual(await f.marks(first), { asked: true, answered: false });
    await f.as(payer, "SELECT clearlist_set_list_muted($1, false)", [L]);
    // Vera's next payment to Paula within the minute waits, unmarked; her payment to Eddie goes at once, and so does the
    // owner's record to Paula: the minute is per pair of people.
    const second = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })).id;
    const wait = await f.prepare(L, second, viewer);
    assert.equal(wait.status, "wait");
    assert.ok(wait.retry_after >= 1 && wait.retry_after <= 60, String(wait.retry_after));
    assert.deepEqual(await f.marks(second), { asked: false, answered: false });
    const toEddie = (await f.settle(viewer, { from_user_id: viewer, to_user_id: editor, amount_minor: 552 })).id;
    assert.deepEqual(f.tokens(await f.prepare(L, toEddie, viewer)), [token("b")]);
    const olive = (await f.settle(owner, { from_user_id: editor, to_user_id: payer, amount_minor: 553 })).id;
    assert.deepEqual(f.tokens(await f.prepare(L, olive, owner)), [token("c")]);
    await f.later();
    assert.deepEqual(f.tokens(await f.prepare(L, second, viewer)), [token("c")]);
    // Answers have their own minute: Paula's second answer to Vera waits.
    await f.confirm(payer, first);
    await f.confirm(payer, second);
    assert.equal((await f.prepare(L, first, payer)).status, "send");
    assert.equal((await f.prepare(L, second, payer)).status, "wait");
    // Someone who has left hears nothing, and it stays unmarked until they're back.
    await f.later();
    const third = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 554 })).id;
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
    assert.deepEqual(await f.prepare(L, third, viewer), { status: "nothing" });
    assert.deepEqual(await f.marks(third), { asked: false, answered: false });
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'editor')", [L, payer]);
    assert.deepEqual(f.tokens(await f.prepare(L, third, viewer)), [token("c")]);
    // A payer who has left, or whose account is being deleted, doesn't hear the answer.
    await f.later();
    await f.confirm(payer, third);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, viewer]);
    assert.deepEqual(await f.prepare(L, third, payer), { status: "nothing" });
    const pats = (await f.settle(owner, { from_user_id: pending, to_user_id: payer, amount_minor: 555 })).id;
    await f.confirm(payer, pats);
    assert.deepEqual(await f.prepare(L, pats, payer), { status: "nothing" });
    // Without a device, it's still marked.
    await f.db.query("DELETE FROM clearlist_push_devices WHERE user_id=$1", [editor]);
    const silent = (await f.settle(owner, { from_user_id: owner, to_user_id: editor, amount_minor: 556 })).id;
    const quiet = await f.prepare(L, silent, owner);
    assert.deepEqual([quiet.status, f.tokens(quiet)], ["send", []]);
    assert.deepEqual(await f.marks(silent), { asked: true, answered: false });
  } finally { await f.db.close(); }
});

test("a stop's payment: who hears it and the mutes are the trip's, and the alert names the stop", async () => {
  const f = await fixture();
  try {
    // Vera says she paid Olive, on the sub-stop T1; Olive mutes the trip from one of its stops.
    const stop = (await f.settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, currency: "EUR" })).id;
    await f.as(owner, "SELECT clearlist_set_list_muted($1, true)", [S1]);
    assert.deepEqual(await f.prepare(R, stop, viewer), { status: "forbidden" });
    const sent = await f.prepare(T1, stop, viewer);
    assert.deepEqual([sent.status, sent.list.name, f.tokens(sent)], ["send", "Trastevere", []]);
    // A trip-level one sits on the root: Eddie hears it, titled with the trip.
    const root = (await f.settle(viewer, { list_id: R, from_user_id: viewer, to_user_id: editor, currency: "EUR", amount_minor: 551 })).id;
    const trip = await f.prepare(R, root, viewer);
    assert.deepEqual([trip.list.name, f.tokens(trip)], ["Italy", [token("b")]]);
  } finally { await f.db.close(); }
});

test("someone who left but holds a place answers, and the answer is announced to the payer; a recorder who left announces nothing (review S2)", async () => {
  const f = await fixture();
  try {
    // Vera pays Paula; Paula leaves the list (she keeps her places on bills B and BC) and confirms it from there.
    const row = (await f.settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
    await f.prepare(L, row, viewer);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
    assert.equal((await f.confirm(payer, row)).status, "confirmed");
    const sent = await f.prepare(L, row, payer);
    assert.deepEqual([sent.status, sent.settlement.event, f.tokens(sent)], ["send", "confirmed", [token("e")]]);
    assert.deepEqual(await f.prepare(L, row, payer), { status: "nothing" });
    // Her pending alerts wait until she's back (unchanged): the owner's record to her is pending and unannounced.
    const olive = (await f.settle(owner, { from_user_id: owner, to_user_id: payer, amount_minor: 551 })).id;
    assert.deepEqual(await f.prepare(L, olive, owner), { status: "nothing" });
    // Without her places she's no one here: forbidden, as anyone else off the list.
    await f.db.exec("SET session_replication_role = replica");
    await f.db.query("UPDATE bill_participants SET deleted_at=now() WHERE user_id=$1", [payer]);
    await f.db.exec("SET session_replication_role = DEFAULT");
    assert.deepEqual(await f.prepare(L, row, payer), { status: "forbidden" });
    // A recorder who left, though she holds places too (Vera, on B and BC), is forbidden: only the one who confirms it
    // answers from outside.
    const second = (await f.settle(viewer, { from_user_id: viewer, to_user_id: editor, amount_minor: 552 })).id;
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, viewer]);
    assert.deepEqual(await f.prepare(L, second, viewer), { status: "forbidden" });
    assert.deepEqual(await f.marks(second), { asked: false, answered: false });
  } finally { await f.db.close(); }
});
