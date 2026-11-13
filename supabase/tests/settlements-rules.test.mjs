import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, balancesFixture, editor, editor2, id, L, other, owner, payer, pE, pending, pEv, pG, pV, R, S1, S2, SB, stranger, T1, viewer, XB, XL }
  from "./balances-fixture.mjs";

// Settlements under 20261107170000 (design §3.2-§3.5): every cell of the
// settlement matrix, both sides agreeing (§3.5, the owner's rule of 13
// November), each test in a rolled-back transaction.

const f = await balancesFixture();
test.after(() => f.db.close());

let n = 1000;
/** Records a settlement as [uid] (550 GBP on the dinner list L unless [fields] say otherwise); the stored row. */
const settle = async (uid, fields) => (await f.insert(uid, "bill_settlements",
  { id: id(n++), list_id: L, amount_minor: 550, currency: "GBP", ...fields }))[0];
const between = f.refusal("23514", "A settlement is between two people on the list");
const hidden = f.refusal("42501", "Not a member of this list");
const rls = f.refusal("42501", /row-level security/);
const already = f.refusal("23505", "This payment was already recorded");
const waiting = f.refusal("23505", "This payment is waiting to be confirmed");
/** "Confirm it instead": the pending row's id in HINT (any id when [row] is undefined). */
const yours = row => e => e.code === "23505" && e.message === "This payment is waiting for you to confirm it"
  && (row === undefined ? /^[0-9a-f-]{36}$/.test(e.hint) : e.hint === row);
const confirm = async (uid, row) => (await f.as(uid, "SELECT clearlist_confirm_settlement($1) AS r", [row]))[0].r;
const decline = async (uid, row) => (await f.as(uid, "SELECT clearlist_decline_settlement($1) AS r", [row]))[0].r;
/** Tombstones [row] as [uid] (or brings it back, with at = "NULL"); the rows the UPDATE matched. */
const tomb = (uid, row, at = "now()") => f.as(uid, `UPDATE bill_settlements SET deleted_at=${at} WHERE id=$1 RETURNING id`, [row]);
const state = async row => (await f.admin(`SELECT status, confirmed_by, confirmed_at IS NOT NULL AS confirmed, deleted_at IS NOT NULL AS deleted,
  declined_at IS NOT NULL AS declined FROM bill_settlements WHERE id=$1`, [row]))[0];
/** Inserts [rows] as [uid] in one statement (one request, as the apps send a group); the stored rows. */
const together = (uid, rows, suffix = "") => {
  const full = rows.map(r => ({ id: id(n++), list_id: L, currency: "GBP", ...r }));
  const keys = [...new Set(full.flatMap(Object.keys))];
  const values = full.map((_, i) => `(${keys.map((_, j) => `$${i * keys.length + j + 1}`).join(",")})`).join(",");
  return f.as(uid, `INSERT INTO bill_settlements(${keys.join(",")}) VALUES ${values} ${suffix} RETURNING *`,
    full.flatMap(r => keys.map(k => r[k] ?? null)));
};
const PAID = { paid_minor: 2799, paid_currency: "GBP", fx_date: "2026-11-12" };

test("parties, the owner and a bill's managers record; strangers learn nothing", () => f.tx(async () => {
  // A party records their own payment, viewers included; the owner records between any two people on the list.
  assert.equal((await settle(viewer, { from_user_id: viewer, to_user_id: payer })).created_by, viewer);
  assert.equal((await settle(owner, { from_user_id: editor2, to_user_id: payer, amount_minor: 551 })).created_by, owner);
  assert.ok(await settle(owner, { from_guest: "Gus", to_user_id: editor2, amount_minor: 552 }));
  // A bill's manager (Eddie created bill B) records between others for that bill, guests included.
  assert.ok(await settle(editor, { from_user_id: viewer, to_user_id: payer, bill_id: B, amount_minor: 553 }));
  assert.ok(await settle(editor, { from_guest: "Gus", to_user_id: payer, bill_id: B, amount_minor: 554 }));
  // A member and a guest of one of the list's bills, when the member is the other party.
  assert.ok(await settle(viewer, { from_guest: "Gus", to_user_id: viewer, amount_minor: 555 }));
  assert.ok(await settle(viewer, { from_user_id: viewer, to_guest: "Gus", amount_minor: 556 }));
  // Not between two others: an editor or viewer without the bill, or naming a bill they don't manage.
  for (const uid of [editor, editor2, viewer]) {
    await assert.rejects(settle(uid, { from_user_id: owner, to_user_id: payer, amount_minor: 557 }), rls, uid);
    await assert.rejects(settle(uid, { from_guest: "Gus", to_user_id: payer, amount_minor: 558 }), rls, uid);
  }
  await assert.rejects(settle(editor2, { from_user_id: viewer, to_user_id: payer, bill_id: B, amount_minor: 559 }), rls);
  // Nobody invents a guest, the owner included.
  for (const uid of [owner, editor]) await assert.rejects(settle(uid, { from_guest: "Mallory", to_user_id: uid, amount_minor: 560 }), between, uid);
  // A trip's members record on its stops as on the root, with the role they hold there (Vera is a viewer of trip R).
  assert.ok(await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, currency: "EUR" }));
  assert.ok(await settle(viewer, { list_id: R, from_user_id: viewer, to_user_id: editor, currency: "EUR" }));
  await assert.rejects(settle(viewer, { list_id: S2, from_user_id: editor, to_user_id: owner, currency: "EUR" }), rls);
  // Everyone on the list reads every settlement of it; a trip's members read its stops'.
  for (const uid of [owner, editor, payer, editor2, viewer]) {
    assert.equal((await f.as(uid, "SELECT id FROM bill_settlements WHERE list_id=$1", [L])).length, 7, uid);
  }
  assert.equal((await f.as(editor, "SELECT id FROM bill_settlements WHERE list_id = ANY($1)", [[R, T1]])).length, 2);
  // Strangers, other owners and accounts being deleted read nothing, and are refused before anything is read:
  // the same 42501 whatever would have been refused next (an invented guest, someone off the list, a bill in
  // another currency, a duplicate), and for lists that don't exist.
  for (const uid of [stranger, other, pending]) {
    assert.deepEqual(await f.as(uid, "SELECT id FROM bill_settlements"), [], uid);
    for (const fields of [{ from_user_id: uid, to_user_id: payer }, { from_guest: "Mallory", to_user_id: payer },
      { from_user_id: viewer, to_user_id: stranger }, { from_user_id: viewer, to_user_id: payer, bill_id: B, currency: "EUR" },
      { from_user_id: viewer, to_user_id: payer }, { list_id: id(999), from_user_id: uid, to_guest: "Gus" }, { list_id: T1, from_user_id: uid, to_user_id: owner }]) {
      await assert.rejects(settle(uid, fields), hidden, `${uid} ${JSON.stringify(fields)}`);
    }
  }
  // Anon has no privilege on the table.
  await assert.rejects(f.as(null, "SELECT 1 FROM bill_settlements"), f.refusal("42501", /permission denied for table/));
  await assert.rejects(settle(null, { from_user_id: viewer, to_user_id: payer, amount_minor: 561 }), f.refusal("42501", /permission denied for table/));
}));

test("a bill's settlement is in the bill's currency and on its own list; a trip's settlement sits on the root", () => f.tx(async () => {
  // Bill B is in GBP: its settlement is too.
  await assert.rejects(settle(owner, { from_user_id: viewer, to_user_id: payer, bill_id: B, currency: "EUR" }),
    f.refusal("23514", "A bill is settled in its own currency"));
  assert.ok(await settle(owner, { from_user_id: viewer, to_user_id: payer, bill_id: B }));
  // On the bill's own list: not another list, not even the root of the bill's own trip (SB is on the sub-stop T1).
  await assert.rejects(settle(owner, { list_id: XL, from_user_id: owner, to_user_id: other, bill_id: B }), f.refusal("42501"));
  await assert.rejects(settle(owner, { list_id: R, from_user_id: viewer, to_user_id: owner, bill_id: SB, currency: "EUR" }), between);
  await assert.rejects(settle(owner, { list_id: L, from_user_id: viewer, to_user_id: owner, bill_id: SB, currency: "EUR" }), between);
  await assert.rejects(settle(owner, { from_user_id: viewer, to_user_id: payer, bill_id: id(999) }), f.refusal("23514"));
  // The stop's bill is settled on the stop.
  assert.equal((await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, bill_id: SB, currency: "EUR" })).bill_id, SB);
  // A settlement that names no bill nets in its own currency, wherever: the dinner list, or the trip's root.
  assert.equal((await settle(viewer, { from_user_id: viewer, to_user_id: payer, currency: "USD" })).currency, "USD");
  assert.equal((await settle(viewer, { list_id: R, from_user_id: viewer, to_user_id: owner, currency: "JPY" })).list_id, R);
}));

test("a guest party must be on a bill of the list or the trip; names match after NFC and case", () => f.tx(async () => {
  // Gus is a guest on bill B (list L). Any spelling of him that matches after trimming, NFC and case passes, and is stored trimmed.
  for (const [name, amount] of [["Gus", 600], [" gus ", 601], ["GUS", 602]]) {
    assert.equal((await settle(owner, { from_guest: name, to_user_id: owner, amount_minor: amount })).from_guest, name.trim(), name);
  }
  // A guest whose name is written with a combining accent on one side and precomposed on the other is one guest.
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,$3)", [id(900), B2, "Émile"]);
  assert.ok(await settle(owner, { from_guest: "Émile", to_user_id: owner, amount_minor: 603 }));
  assert.ok(await settle(owner, { from_user_id: owner, to_guest: "éMILE", amount_minor: 604 }));
  // Two spellings of one guest are one party, not two.
  await assert.rejects(settle(owner, { from_guest: "Gus", to_guest: "gus" }), between);
  await assert.rejects(settle(owner, { from_guest: "Émile", to_guest: "émile" }), between);
  // Nobody can be invented: a name on no bill, a guest of another tree's bill, a guest whose place was removed or
  // whose bill was deleted.
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Hana')", [id(901), XB]);
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Ines')", [id(902), B2]);
  await f.admin("UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [id(902)]);
  await f.admin("INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(903), L]);
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Juno')", [id(904), id(903)]);
  await f.admin("UPDATE bills SET deleted_at=now() WHERE id=$1", [id(903)]);
  for (const name of ["Mallory", "Hana", "Ines", "Juno", "Gus Jr"]) {
    await assert.rejects(settle(owner, { from_guest: name, to_user_id: owner, amount_minor: 605 }), between, name);
    await assert.rejects(settle(owner, { from_user_id: owner, to_guest: name, amount_minor: 606 }), between, name);
  }
  // The service role can't invent one either.
  await assert.rejects(settle("service", { from_guest: "Mallory", to_user_id: owner, amount_minor: 607 }), between);
  // In a trip, a guest on any bill of the tree: Gina, on the sub-stop's bill, can settle on the root or another stop.
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Gina')", [id(905), SB]);
  for (const [i, list] of [R, S2, T1].entries()) {
    assert.ok(await settle(owner, { list_id: list, from_guest: "gina", to_user_id: owner, currency: "EUR", amount_minor: 610 + i }), list);
  }
  // …but not on a list outside the trip.
  await assert.rejects(settle(owner, { from_guest: "Gina", to_user_id: owner, amount_minor: 611 }), between);
}));

test("someone who left can still be settled with while they hold a place on one of its bills", () => f.tx(async () => {
  // Evan leaves the dinner list. He still holds his place on bill B, so the people still on it can settle with him.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
  assert.equal((await settle(owner, { from_user_id: editor2, to_user_id: owner })).from_user_id, editor2);
  assert.ok(await settle(viewer, { from_user_id: viewer, to_user_id: editor2, amount_minor: 551 }));
  // He can't record, read or undo anything there himself.
  await assert.rejects(settle(editor2, { from_user_id: editor2, to_user_id: owner, amount_minor: 552 }), hidden);
  assert.deepEqual(await f.as(editor2, "SELECT id FROM bill_settlements WHERE list_id=$1", [L]), []);
  // Once his place is removed, or its bill deleted, he can't be named.
  await f.admin("UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pEv]);
  await assert.rejects(settle(owner, { from_user_id: editor2, to_user_id: owner, amount_minor: 553 }), between);
  // (Restored with the triggers off: the place guard wouldn't let someone off the list back on the bill.)
  await f.raw("UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pEv]);
  assert.ok(await settle(owner, { from_user_id: editor2, to_user_id: owner, amount_minor: 554 }));
  await f.admin("UPDATE bills SET deleted_at=now() WHERE id=$1", [B]);
  await assert.rejects(settle(owner, { from_user_id: editor2, to_user_id: owner, amount_minor: 555 }), between);
  // Nobody else off the list can be named: Sam was never on it, and Xavi's place is on a bill of another list.
  for (const uid of [stranger, other]) {
    await assert.rejects(settle(owner, { from_user_id: uid, to_user_id: owner, amount_minor: 556 }), between, uid);
    await assert.rejects(settle(owner, { from_user_id: owner, to_user_id: uid, amount_minor: 557 }), between, uid);
  }
  // In a trip: someone who left the trip, with a place on a stop's bill, can be settled with on the root.
  await f.admin("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(910), SB, editor]);
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
  assert.ok(await settle(owner, { list_id: R, from_user_id: editor, to_user_id: owner, currency: "EUR" }));
  assert.ok(await settle(owner, { list_id: S1, from_user_id: owner, to_user_id: editor, currency: "EUR" }));
  // Paula left trip R too, but holds no place on any of its bills.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, payer]);
  await assert.rejects(settle(owner, { list_id: R, from_user_id: payer, to_user_id: owner, currency: "EUR" }), between);
}));

test("who confirms it: a payer's record waits for a recipient who can confirm it; the recipient's own, or one to someone without an account here, counts at once", () => f.tx(async () => {
  const status = row => [row.status, row.confirmed_by, row.confirmed_at !== null];
  // Vera says she paid Paula: it waits for Paula. Paula says Vera paid her: it counts at once, confirmed by her.
  assert.deepEqual(status(await settle(viewer, { from_user_id: viewer, to_user_id: payer })), ["pending", null, false]);
  assert.deepEqual(status(await settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })), ["confirmed", payer, true]);
  // The owner, or a bill's manager, between two members: it waits for the recipient. A guest's payment to a member too.
  assert.deepEqual(status(await settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })), ["pending", null, false]);
  assert.deepEqual(status(await settle(editor, { from_user_id: viewer, to_user_id: payer, bill_id: B, amount_minor: 553 })), ["pending", null, false]);
  assert.deepEqual(status(await settle(owner, { from_guest: "Gus", to_user_id: payer, amount_minor: 554 })), ["pending", null, false]);
  // A recipient without an account can't confirm: a guest. The recorder stands in for them.
  assert.deepEqual(status(await settle(viewer, { from_user_id: viewer, to_guest: "Gus", amount_minor: 555 })), ["confirmed", viewer, true]);
  assert.deepEqual(status(await settle(owner, { from_user_id: payer, to_guest: "Gus", amount_minor: 556 })), ["confirmed", owner, true]);
  assert.deepEqual(status(await settle(viewer, { from_guest: "Gus", to_user_id: viewer, amount_minor: 557 })), ["confirmed", viewer, true]);
  // Nor can an account being deleted (Pat).
  assert.deepEqual(status(await settle(owner, { from_user_id: owner, to_user_id: pending, amount_minor: 559 })), ["confirmed", owner, true]);
  // Someone who left the list but holds a place on one of its bills (Evan, on bill B) can: that place is what lets him be
  // paid, so it waits for him (the conductor's decision of 13 November), whoever records it (his payer, or the owner).
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
  assert.deepEqual(status(await settle(viewer, { from_user_id: viewer, to_user_id: editor2, amount_minor: 558 })), ["pending", null, false]);
  assert.deepEqual(status(await settle(owner, { from_user_id: owner, to_user_id: editor2, amount_minor: 566 })), ["pending", null, false]);
  assert.deepEqual(status(await settle(owner, { from_user_id: viewer, to_user_id: editor2, amount_minor: 567 })), ["pending", null, false]);
  // On a trip's stop the recipient is on the trip (its root): it waits.
  assert.deepEqual(status(await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, currency: "EUR" })), ["pending", null, false]);
  // The status columns are the server's: whatever is sent is replaced, either way.
  const forged = { status: "confirmed", confirmed_at: "2026-11-01T00:00:00Z", confirmed_by: payer, declined_at: "2026-11-01T00:00:00Z",
    notified_at: "2026-11-01T00:00:00Z", answer_notified_at: "2026-11-01T00:00:00Z" };
  const sent = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 560, ...forged });
  assert.deepEqual([...status(sent), sent.declined_at, sent.notified_at, sent.answer_notified_at], ["pending", null, false, null, null, null]);
  const own = await settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 561, ...forged, status: "pending", confirmed_by: viewer });
  assert.deepEqual([...status(own), own.declined_at, own.notified_at, own.answer_notified_at], ["confirmed", payer, true, null, null, null]);
  // A group is decided as one payment. Chunks, as their rows would be one by one: Vera's or the owner's wait for Paula, Paula's count.
  const chunks = (uid, group, amount) => together(uid, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(group) },
    { from_user_id: viewer, to_user_id: payer, amount_minor: amount, group_id: id(group) }]);
  assert.deepEqual((await chunks(viewer, 940, 1)).map(r => r.status), ["pending", "pending"]);
  assert.deepEqual((await chunks(owner, 941, 2).catch(e => e)).message, "This payment is waiting to be confirmed");
  assert.deepEqual((await together(owner, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 999999999, group_id: id(941) },
    { from_user_id: viewer, to_user_id: payer, amount_minor: 2, group_id: id(941) }])).map(r => r.status), ["pending", "pending"]);
  assert.deepEqual((await together(payer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 999999998, group_id: id(942) },
    { from_user_id: viewer, to_user_id: payer, amount_minor: 3, group_id: id(942) }])).map(r => [r.status, r.confirmed_by]), [["confirmed", payer], ["confirmed", payer]]);
  // A converted settle-up nets debts both ways at one phone's rates (the server can't tell which way the money went): it
  // waits for the other person whoever recorded it, and counts at once only when they have no account.
  const both = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2340, group_id: id(943), ...PAID },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 500, currency: "USD", group_id: id(943), ...PAID }]);
  assert.deepEqual(both.map(r => r.status), ["pending", "pending"]);
  const hers = await together(payer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2341, group_id: id(944), ...PAID },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 1000, currency: "EUR", group_id: id(944), ...PAID }]);
  assert.deepEqual(hers.map(r => r.status), ["pending", "pending"]);
  const guest = await together(viewer, [{ from_user_id: viewer, to_guest: "Gus", amount_minor: 2342, group_id: id(945), ...PAID },
    { from_guest: "Gus", to_user_id: viewer, amount_minor: 1001, currency: "EUR", group_id: id(945), ...PAID }]);
  assert.deepEqual(guest.map(r => [r.status, r.confirmed_by]), [["confirmed", viewer], ["confirmed", viewer]]);
  // The service role records what it says (a confirmed one is stamped), within the shape; a row from before
  // 20261107170000 (no status sent, the triggers off here) reads as confirmed.
  assert.deepEqual(status(await settle("service", { from_user_id: viewer, to_user_id: payer, amount_minor: 562, status: "pending" })), ["pending", null, false]);
  assert.deepEqual(status(await settle("service", { from_user_id: viewer, to_user_id: payer, amount_minor: 563 })), ["confirmed", null, true]);
  await assert.rejects(settle("service", { from_user_id: viewer, to_user_id: payer, amount_minor: 564, status: "pending", confirmed_by: owner }),
    f.refusal("23514", /bill_settlements_status_shape/));
  await assert.rejects(settle("service", { from_user_id: viewer, to_user_id: payer, amount_minor: 564, declined_at: "2026-11-01T00:00:00Z" }),
    f.refusal("23514", /bill_settlements_status_shape/));
  await assert.rejects(settle("service", { from_user_id: viewer, to_user_id: payer, amount_minor: 564, status: "done" }),
    f.refusal("23514", /bill_settlements_status_values/));
  await f.raw("INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,565,'GBP')", [id(946), L, viewer, payer]);
  assert.deepEqual(await state(id(946)), { status: "confirmed", confirmed_by: null, confirmed: false, deleted: false, declined: false });
}));

test("only the one who confirms it answers, for the whole payment at once; a second answer says what happened", () => f.tx(async () => {
  const first = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  // Nobody else may: not Vera who recorded it, the owner, another member, someone off the list, or for an id that isn't
  // there (the same answer). An account being deleted, a null id or the service role is refused outright; anon has no EXECUTE.
  for (const uid of [viewer, owner, editor, editor2, stranger, other]) {
    for (const answer of [confirm, decline]) assert.deepEqual(await answer(uid, first), { status: "forbidden" }, uid);
  }
  for (const answer of [confirm, decline]) assert.deepEqual(await answer(payer, id(999)), { status: "forbidden" });
  for (const [uid, row] of [[pending, first], [payer, null], ["service", first]]) {
    await assert.rejects(confirm(uid, row), f.refusal("42501", "Not allowed"), String(uid));
    await assert.rejects(decline(uid, row), f.refusal("42501", "Not allowed"), String(uid));
  }
  for (const answer of [confirm, decline]) await assert.rejects(answer(null, first), f.refusal("42501", /permission denied for function/));
  await assert.rejects(f.as(payer, "SELECT clearlist_answer_settlement($1, true)", [first]), f.refusal("42501", /permission denied for function/));
  assert.equal((await state(first)).status, "pending");
  // Paula confirms: it counts from now, confirmed by her; the reply carries the stored row.
  const yes = await confirm(payer, first);
  assert.deepEqual([yes.status, yes.rows.map(r => [r.id, r.status, r.confirmed_by, r.deleted_at, r.declined_at])],
    ["confirmed", [[first, "confirmed", payer, null, null]]]);
  assert.deepEqual(await state(first), { status: "confirmed", confirmed_by: payer, confirmed: true, deleted: false, declined: false });
  // Again (a lost reply, or her other phone): already; declining now is too late.
  assert.deepEqual((await confirm(payer, first)).status, "already");
  assert.deepEqual((await decline(payer, first)).status, "confirmed");
  assert.equal((await state(first)).status, "confirmed");
  // "I haven't received it": tombstoned and marked declined at the same moment, still pending; final.
  const second = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })).id;
  const no = await decline(payer, second);
  assert.deepEqual([no.status, no.rows[0].status, no.rows[0].deleted_at !== null, no.rows[0].declined_at === no.rows[0].deleted_at],
    ["declined", "pending", true, true]);
  assert.equal((await decline(payer, second)).status, "already");
  assert.equal((await confirm(payer, second)).status, "gone");
  // Cancelled by Vera first: gone either way, and left as she left it.
  const third = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
  await tomb(viewer, third);
  for (const answer of [confirm, decline]) assert.equal((await answer(payer, third)).status, "gone");
  assert.deepEqual(await state(third), { status: "pending", confirmed_by: null, confirmed: false, deleted: true, declined: false });
  // The owner's record between two members, and a guest's payment to Paula: Paula answers them, not Vera or the owner.
  const owners = (await settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 553 })).id;
  const gus = (await settle(owner, { from_guest: "Gus", to_user_id: payer, amount_minor: 553 })).id;
  for (const uid of [viewer, owner]) assert.deepEqual(await confirm(uid, owners), { status: "forbidden" }, uid);
  assert.equal((await confirm(payer, owners)).status, "confirmed");
  assert.equal((await decline(payer, gus)).status, "declined");
  // A group answers as one: any row's id confirms or declines every row, at once, with one stamp. Paula answers Vera's
  // converted settle-up whichever way its rows go; Vera, who recorded it, can't.
  const group = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2340, group_id: id(950), ...PAID },
    { from_user_id: viewer, to_user_id: payer, amount_minor: 1000, currency: "EUR", group_id: id(950), ...PAID },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 500, currency: "USD", group_id: id(950), ...PAID }]);
  assert.deepEqual(await confirm(viewer, group[2].id), { status: "forbidden" });
  const all = await confirm(payer, group[2].id);
  assert.deepEqual([all.status, all.rows.map(r => r.status), new Set(all.rows.map(r => r.confirmed_at)).size, all.rows.map(r => r.id)],
    ["confirmed", ["confirmed", "confirmed", "confirmed"], 1, group.map(r => r.id).sort()]);
  const chunks = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(951) },
    { from_user_id: viewer, to_user_id: payer, amount_minor: 7, group_id: id(951) }]);
  const down = await decline(payer, chunks[1].id);
  assert.deepEqual([down.status, down.rows.map(r => r.declined_at !== null && r.deleted_at !== null)], ["declined", [true, true]]);
  // Paula's converted settle-up: Vera answers it.
  const hers = await together(payer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2341, group_id: id(952), ...PAID },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 1001, currency: "EUR", group_id: id(952), ...PAID }]);
  assert.deepEqual(await confirm(payer, hers[0].id), { status: "forbidden" });
  assert.deepEqual((await confirm(viewer, hers[0].id)).rows.map(r => r.confirmed_by), [viewer, viewer]);
  // A recipient who has left still answers while she holds a place on one of the tree's bills (Paula, on bills B and BC):
  // her place is the authority (the conductor's decision of 13 November). Once her places are gone she can't; the
  // recorder can still cancel it.
  const left = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 554 })).id;
  const later = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 555 })).id;
  const placeless = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 556 })).id;
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  assert.deepEqual((await confirm(payer, left)).rows.map(r => [r.status, r.confirmed_by]), [["confirmed", payer]]);
  assert.equal((await decline(payer, later)).status, "declined");
  await f.raw("UPDATE bill_participants SET deleted_at=now() WHERE user_id=$1", [payer]);
  for (const answer of [confirm, decline]) assert.deepEqual(await answer(payer, placeless), { status: "forbidden" });
  assert.deepEqual(await tomb(viewer, placeless), [{ id: placeless }]);
}));

test("cancel, undo and restore: the recorder cancels a pending payment; the recipient or whoever confirmed it undoes and restores a confirmed one, the owner only undoes it; a declined one stays declined", () => f.tx(async () => {
  // Vera says she paid Paula; Olive (the owner) says Vera paid Paula.
  const vera = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  const olive = (await settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 })).id;
  // A pending one: only its recorder cancels it and brings it back. Not the recipient (she declines instead), the payer
  // named by someone else's record, the owner, or anyone else.
  for (const uid of [payer, owner, editor, editor2, stranger, other, pending]) assert.deepEqual(await tomb(uid, vera), [], uid);
  for (const uid of [viewer, payer, editor, editor2, stranger, other, pending]) assert.deepEqual(await tomb(uid, olive), [], uid);
  assert.deepEqual(await tomb(viewer, vera), [{ id: vera }]);
  assert.deepEqual(await tomb(viewer, vera, "NULL"), [{ id: vera }]);
  assert.deepEqual(await tomb(owner, olive), [{ id: olive }]);
  assert.deepEqual(await tomb(owner, olive, "NULL"), [{ id: olive }]);
  // Confirmed by Paula, it's hers: Vera can't erase it any more; Paula undoes and restores it. The owner undoes it but
  // never brings back one she didn't confirm (the conductor's decision of 13 November); Paula can.
  await confirm(payer, vera);
  for (const uid of [viewer, editor, editor2, stranger, other, pending]) assert.deepEqual(await tomb(uid, vera), [], uid);
  assert.deepEqual(await tomb(payer, vera), [{ id: vera }]);
  assert.deepEqual(await tomb(payer, vera, "NULL"), [{ id: vera }]);
  assert.deepEqual(await tomb(owner, vera), [{ id: vera }]);
  assert.deepEqual(await tomb(owner, vera, "NULL"), []);
  assert.deepEqual(await tomb(owner, vera, "now()"), []);
  assert.deepEqual(await tomb(payer, vera, "NULL"), [{ id: vera }]);
  // Paula's own record of Vera's payment: Paula undoes and restores it; the owner only undoes it; not Vera.
  const paulas = (await settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
  assert.deepEqual(await tomb(viewer, paulas), []);
  assert.deepEqual(await tomb(payer, paulas), [{ id: paulas }]);
  assert.deepEqual(await tomb(owner, paulas, "NULL"), []);
  assert.deepEqual(await tomb(payer, paulas, "NULL"), [{ id: paulas }]);
  assert.deepEqual(await tomb(owner, paulas), [{ id: paulas }]);
  // A payment to a guest counted at once: its recorder stood in for the guest, so she may undo it, as may the owner; the
  // payer named by someone else's record can't.
  const toGus = (await settle(viewer, { from_user_id: viewer, to_guest: "Gus", amount_minor: 553 })).id;
  const forGus = (await settle(owner, { from_user_id: payer, to_guest: "Gus", amount_minor: 554 })).id;
  assert.deepEqual(await tomb(viewer, toGus), [{ id: toGus }]);
  assert.deepEqual(await tomb(viewer, toGus, "NULL"), [{ id: toGus }]);
  assert.deepEqual(await tomb(payer, forGus), []);
  assert.deepEqual(await tomb(owner, forGus), [{ id: forGus }]);
  // A declined one: nobody brings it back or touches it, the owner included.
  const declined = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 555 })).id;
  await decline(payer, declined);
  for (const uid of [viewer, payer, owner]) assert.deepEqual(await tomb(uid, declined, "NULL"), [], uid);
  // An end user's write never changes the status columns, even where they may tombstone the row.
  const pinned = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 556 })).id;
  assert.deepEqual(await f.as(viewer, `UPDATE bill_settlements SET status='confirmed', confirmed_at=now(), confirmed_by=$2, declined_at=now(),
      notified_at=now(), answer_notified_at=now() WHERE id=$1 RETURNING status, confirmed_by, declined_at, notified_at, answer_notified_at`, [pinned, viewer]),
  [{ status: "pending", confirmed_by: null, declined_at: null, notified_at: null, answer_notified_at: null }]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_settlements SET status='pending', confirmed_by=$2, confirmed_at=NULL WHERE id=$1 RETURNING status, confirmed_by, confirmed_at IS NOT NULL AS stamped",
    [vera, owner]), [{ status: "confirmed", confirmed_by: payer, stamped: true }]);
  // The answer RPC's marker counts only for the payment it names (an SQL session can set it; PostgREST can't).
  await f.as(viewer, "SELECT set_config('clearlist.settlement', $1, true)", [id(999)]);
  assert.deepEqual(await f.as(viewer, "UPDATE bill_settlements SET status='confirmed', confirmed_by=$2 WHERE id=$1 RETURNING status, confirmed_by", [pinned, viewer]),
    [{ status: "pending", confirmed_by: null }]);
  await f.admin("SELECT set_config('clearlist.settlement', '', true)");
  // Leaving the list ends it: Paula, gone, can't undo what she confirmed.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  assert.deepEqual(await tomb(payer, vera), []);
}));

test("after it's recorded only deleted_at changes; settled_at is stamped when missing or far ahead", () => f.tx(async () => {
  const fresh = "abs(extract(epoch FROM settled_at - now())) < 1";
  // Missing, or more than a day ahead (infinity included), is now; within a day ahead, or in the past, is kept.
  const missing = await settle(viewer, { from_user_id: viewer, to_user_id: payer });
  const ahead = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551, settled_at: "2999-01-01T00:00:00Z" });
  const forever = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552, settled_at: "infinity" });
  const earlier = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 554, settled_at: "2026-11-01T20:00:00Z" });
  for (const row of [missing, ahead, forever]) {
    assert.deepEqual(await f.admin(`SELECT ${fresh} AS now FROM bill_settlements WHERE id=$1`, [row.id]), [{ now: true }], row.id);
  }
  const later = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 555, settled_at: new Date(Date.now() + 12 * 3600e3).toISOString() });
  assert.deepEqual(await f.admin(`SELECT ${fresh} AS now, settled_at > now() AS ahead FROM bill_settlements WHERE id=$1`, [later.id]), [{ now: false, ahead: true }]);
  assert.deepEqual(await f.admin("SELECT settled_at = '2026-11-01T20:00:00Z' AS kept FROM bill_settlements WHERE id=$1", [earlier.id]), [{ kept: true }]);
  await assert.rejects(settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 556, settled_at: "-infinity" }), f.refusal("23514"));
  // A converted row, recorded by Vera; then she sends every column. Only deleted_at changes (and the stamps).
  const group = id(950);
  const row = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 557, group_id: group, ...PAID });
  const columns = "list_id, bill_id, from_user_id, from_guest, to_user_id, to_guest, amount_minor, currency, settled_at, created_by, created_at, group_id, paid_minor, paid_currency, fx_date::text, status, confirmed_at, confirmed_by, declined_at, notified_at, answer_notified_at";
  const before = await f.admin(`SELECT ${columns} FROM bill_settlements WHERE id=$1`, [row.id]);
  assert.deepEqual(await f.as(viewer, `UPDATE bill_settlements SET list_id=$2, bill_id=$3, from_user_id=$4, from_guest=NULL, to_user_id=NULL, to_guest='Gus',
      amount_minor=1, currency='EUR', settled_at='2020-01-01T00:00:00Z', created_by=$4, created_at='2020-01-01T00:00:00Z', group_id=$5,
      paid_minor=1, paid_currency='EUR', fx_date='2020-01-02', status='confirmed', confirmed_at=now(), confirmed_by=$4, declined_at=now(),
      notified_at=now(), answer_notified_at=now(), deleted_at=now() WHERE id=$1 RETURNING deleted_at IS NOT NULL AS deleted`,
  [row.id, XL, B, owner, id(951)]), [{ deleted: true }]);
  assert.deepEqual(await f.admin(`SELECT ${columns} FROM bill_settlements WHERE id=$1`, [row.id]), before);
  // Her restore, and the owner's write once Paula has confirmed it, are pinned the same way.
  assert.deepEqual(await f.as(viewer, "UPDATE bill_settlements SET amount_minor=2, deleted_at=NULL WHERE id=$1 RETURNING amount_minor", [row.id]), [{ amount_minor: 557 }]);
  await confirm(payer, row.id);
  assert.deepEqual(await f.as(owner, "UPDATE bill_settlements SET settled_at=NULL, amount_minor=2, deleted_at=NULL WHERE id=$1 RETURNING amount_minor, settled_at IS NOT NULL AS settled",
    [row.id]), [{ amount_minor: 557, settled: true }]);
}));

test("one live pending record of a payment: another is refused, and the one who confirms it is told to confirm it instead", () => f.tx(async () => {
  const first = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  // Vera again, or the owner for her: it's waiting. Paula recording it herself is told to confirm that one (its id in HINT).
  await assert.rejects(settle(viewer, { from_user_id: viewer, to_user_id: payer }), waiting);
  await assert.rejects(settle(owner, { from_user_id: viewer, to_user_id: payer, bill_id: B }), waiting);
  await assert.rejects(settle(payer, { from_user_id: viewer, to_user_id: payer }), yours(first));
  // However long it has waited.
  await f.raw("UPDATE bill_settlements SET created_at = now() - interval '30 days' WHERE id=$1", [first]);
  await assert.rejects(settle(viewer, { from_user_id: viewer, to_user_id: payer }), waiting);
  // Anything different is another payment: the amount, the currency, the direction, the people.
  assert.ok(await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 }));
  assert.ok(await settle(viewer, { from_user_id: viewer, to_user_id: payer, currency: "EUR" }));
  assert.ok(await settle(payer, { from_user_id: payer, to_user_id: viewer }));
  assert.ok(await settle(owner, { from_user_id: editor, to_user_id: payer }));
  // Guests are the same payer whatever the spelling.
  assert.ok(await settle(owner, { from_guest: "Gus", to_user_id: payer }));
  await assert.rejects(settle(owner, { from_guest: " gus ", to_user_id: payer }), waiting);
  await assert.rejects(settle(payer, { from_guest: "GUS", to_user_id: payer }), yours());
  // The tree is one place: on a stop, then on the root or another stop. Olive, its recipient, is told to confirm it.
  const stop = (await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, currency: "EUR" })).id;
  await assert.rejects(settle(owner, { list_id: R, from_user_id: viewer, to_user_id: owner, currency: "EUR" }), yours(stop));
  await assert.rejects(settle(viewer, { list_id: S1, from_user_id: viewer, to_user_id: owner, currency: "EUR" }), waiting);
  // Cancelled, it no longer waits, and a new record is taken; the cancelled one can't come back while that one waits.
  await tomb(viewer, first);
  const again = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  await assert.rejects(tomb(viewer, first, "NULL"), waiting);
  // Declined, the same.
  await decline(payer, again);
  const third = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  assert.equal((await state(third)).status, "pending");
  // Brought back once nothing else waits: it waits again.
  await tomb(viewer, third);
  assert.deepEqual(await tomb(viewer, first, "NULL"), [{ id: first }]);
  // The rows of one group (a payment past 10^9 in chunks) repeat an amount; another group, or no group, can't repeat a waiting row.
  const chunk = { from_user_id: owner, to_user_id: editor, amount_minor: 1000000000 };
  assert.equal((await together(owner, [{ ...chunk, group_id: id(960) }, { ...chunk, group_id: id(960) }])).length, 2);
  await assert.rejects(together(owner, [{ ...chunk, group_id: id(961) }]), waiting);
  await assert.rejects(settle(owner, chunk), waiting);
  await assert.rejects(settle(editor, chunk), yours());
  // A row of Vera's converted settle-up waits for Paula whichever way it goes: Vera recording "Paula paid me" that amount is
  // told it waits (it isn't hers to confirm); Paula recording one of its rows is told to confirm it.
  const converted = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 2340, group_id: id(962), ...PAID },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 500, currency: "USD", group_id: id(962), ...PAID }]);
  await assert.rejects(settle(viewer, { from_user_id: payer, to_user_id: viewer, amount_minor: 500, currency: "USD" }), waiting);
  await assert.rejects(settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 2340 }), yours(converted[0].id));
}));

test("the five-minute check is a backstop: a payment just recorded or confirmed isn't recorded again", () => f.tx(async () => {
  // Paula records that Vera paid her; then Paula again, Vera saying she sent it, or the owner: already recorded.
  const first = (await settle(payer, { from_user_id: viewer, to_user_id: payer })).id;
  for (const uid of [payer, viewer, owner]) await assert.rejects(settle(uid, { from_user_id: viewer, to_user_id: payer }), already, uid);
  // Four minutes on, still; past five, it's another payment.
  const age = minutes => f.raw(`UPDATE bill_settlements SET created_at = now() - interval '${minutes} minutes',
    confirmed_at = now() - interval '${minutes} minutes' WHERE id=$1`, [first]);
  await age(4);
  await assert.rejects(settle(payer, { from_user_id: viewer, to_user_id: payer }), already);
  await age(6);
  const later = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  assert.equal((await state(later)).status, "pending");
  // Confirming starts the five minutes: Vera's hour-old record, confirmed now, is the payment just recorded.
  await f.raw("UPDATE bill_settlements SET created_at = now() - interval '1 hour' WHERE id=$1", [later]);
  await confirm(payer, later);
  for (const uid of [payer, viewer]) await assert.rejects(settle(uid, { from_user_id: viewer, to_user_id: payer }), already, uid);
  // Undone doesn't count.
  await tomb(payer, later);
  assert.equal((await settle(payer, { from_user_id: viewer, to_user_id: payer })).status, "confirmed");
  // The rows of one group are one payment; another group or none is the same payment again.
  const chunk = { from_user_id: owner, to_user_id: editor, amount_minor: 1000000000 };
  assert.equal((await together(editor, [{ ...chunk, group_id: id(970) }, { ...chunk, group_id: id(970) }])).length, 2);
  await assert.rejects(together(editor, [{ ...chunk, group_id: id(971) }]), already);
  await assert.rejects(settle(owner, chunk), already);
  // Both checks run under one advisory lock per tree and pair of people (either direction), taken before either looks.
  const body = (await f.admin("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_settlements_guard()'::regprocedure"))[0].prosrc;
  const lock = body.indexOf("PERFORM pg_advisory_xact_lock(hashtextextended('settlement:' || v_root::text");
  const waits = body.indexOf("AND s.deleted_at IS NULL AND s.status = 'pending' AND s.id <> NEW.id");
  const recent = body.indexOf("AND s.deleted_at IS NULL AND s.status = 'confirmed' AND s.id <> NEW.id");
  assert.ok(lock > 0 && waits > lock && recent > lock, "the lock comes before both checks");
  assert.match(body.slice(lock, lock + 200), /least\(v_from, v_to\) \|\| ':' \|\| greatest\(v_from, v_to\), 0\)\);/);
  assert.match(body.slice(recent), /AND COALESCE\(s\.confirmed_at, s\.created_at\) > now\(\) - interval '5 minutes'\)/);
}));

test("a retried insert of the same id passes the duplicate checks and is ignored", () => f.tx(async () => {
  const row = { id: id(970), list_id: L, from_user_id: viewer, to_user_id: payer, amount_minor: 550, currency: "GBP" };
  const ignore = "ON CONFLICT (id) DO NOTHING";
  assert.equal((await f.insert(viewer, "bill_settlements", row, ignore)).length, 1);
  // The lost reply's retry (Prefer: resolution=ignore-duplicates): no 23505, nothing written.
  assert.deepEqual(await f.insert(viewer, "bill_settlements", row, ignore), []);
  assert.deepEqual(await f.insert(payer, "bill_settlements", { ...row, amount_minor: 1 }, ignore), []);
  assert.deepEqual(await f.admin("SELECT amount_minor, created_by, status FROM bill_settlements WHERE id=$1", [id(970)]),
    [{ amount_minor: 550, created_by: viewer, status: "pending" }]);
  // Another id for the same payment is the duplicate: Vera's waits, and Paula is told to confirm it.
  await assert.rejects(f.insert(viewer, "bill_settlements", { ...row, id: id(971) }, ignore), waiting);
  await assert.rejects(f.insert(payer, "bill_settlements", { ...row, id: id(971) }, ignore), yours(id(970)));
}));

test("a group is one payment between two people, recorded at once by one of them", () => f.tx(async () => {
  const group = f.refusal("23514", "A group is one payment between two people, recorded at once");
  const row = fields => ({ from_user_id: viewer, to_user_id: payer, amount_minor: 2340, group_id: id(980), ...PAID, ...fields });
  // In one request: both directions and currencies of a converted settle-up, by one of its two people.
  assert.equal((await together(viewer, [row({}), row({ from_user_id: payer, to_user_id: viewer, amount_minor: 500, currency: "USD" })])).length, 2);
  // Not by the owner between two others (it would net their debts at her phone's rates).
  await assert.rejects(together(owner, [row({ group_id: id(981) })]), group);
  // A row that doesn't belong: another recorder, another pair of people, other paid fields.
  await assert.rejects(settle(payer, row({ amount_minor: 1 })), group);
  await assert.rejects(settle(viewer, row({ to_user_id: editor, amount_minor: 2 })), group);
  await assert.rejects(settle(viewer, row({ from_user_id: null, from_guest: "Gus", to_user_id: viewer, amount_minor: 3 })), group);
  await assert.rejects(settle(viewer, row({ paid_minor: 2800, amount_minor: 4 })), group);
  await assert.rejects(settle(viewer, row({ fx_date: "2026-11-11", amount_minor: 5 })), group);
  // Chunks: one direction and one currency, in one tree.
  const chunk = { from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(982) };
  assert.ok(await settle(viewer, chunk));
  await assert.rejects(settle(viewer, { ...chunk, amount_minor: 6, currency: "EUR" }), group);
  await assert.rejects(settle(viewer, { ...chunk, from_user_id: payer, to_user_id: viewer, amount_minor: 7 }), group);
  await assert.rejects(settle(viewer, { ...chunk, list_id: R, amount_minor: 8 }), group);
  // …and between the same two people: the same payer paying someone else is another payment.
  await assert.rejects(settle(viewer, { ...chunk, to_user_id: editor, amount_minor: 12 }), group);
  await assert.rejects(settle(viewer, { ...chunk, to_user_id: null, to_guest: "Gus", amount_minor: 13 }), group);
  assert.ok(await settle(viewer, { ...chunk, amount_minor: 9 }));
  // Written by an earlier request, the group is closed, even to its recorder; a retry of the same ids (a lost reply) passes
  // and is ignored.
  await f.raw("UPDATE bill_settlements SET created_at = now() - interval '1 second' WHERE group_id=$1", [id(980)]);
  await assert.rejects(settle(viewer, row({ amount_minor: 10, currency: "EUR" })), group);
  const stored = await f.admin("SELECT id, amount_minor, currency, from_user_id, to_user_id FROM bill_settlements WHERE group_id=$1 ORDER BY id", [id(980)]);
  assert.deepEqual(await together(viewer, stored.map(r => row({ ...r })), "ON CONFLICT (id) DO NOTHING"), []);
  // The service role is held to it too.
  await assert.rejects(settle("service", row({ amount_minor: 11, currency: "JPY" })), group);
}));

test("two phones at once: the guard takes the pair's lock before it looks, the answer locks the payment's rows before it reads them, and either order ends with one record", () => f.tx(async () => {
  // The answer: authorised, then the rows locked in id order, then read again, then written under its marker, which it clears.
  const answer = (await f.admin("SELECT prosrc FROM pg_proc WHERE oid = 'public.clearlist_answer_settlement(uuid,boolean)'::regprocedure"))[0].prosrc;
  const at = text => answer.indexOf(text);
  const steps = ["v_row.authority IS DISTINCT FROM v_uid", "ORDER BY s.id FOR UPDATE", "count(*) FILTER (WHERE s.deleted_at IS NULL AND s.status = 'pending')",
    "PERFORM set_config('clearlist.settlement', COALESCE(v_row.group_id, p_settlement)::text, true)",
    "UPDATE public.bill_settlements s SET status = 'confirmed'", "PERFORM set_config('clearlist.settlement', '', true)"];
  steps.forEach((step, i) => assert.ok(at(step) > (i ? at(steps[i - 1]) : 0), step));
  // The guard: a cancelled pending payment coming back reaches the same lock (the UPDATE path returns before it only for
  // a write that brings nothing back, or a confirmed one coming back).
  const guard = (await f.admin("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_settlements_guard()'::regprocedure"))[0].prosrc;
  const lockAt = guard.indexOf("PERFORM pg_advisory_xact_lock(hashtextextended('settlement:'");
  const returns = [...guard.matchAll(/RETURN NEW;/g)].map(m => m.index).filter(i => i < lockAt);
  assert.match(guard, /IF NOT v_user OR OLD\.deleted_at IS NULL OR NEW\.deleted_at IS NOT NULL THEN\s+RETURN NEW;\s+END IF;/);
  assert.match(guard, /IF TG_OP = 'UPDATE' THEN\s+-- A confirmed one comes back unchecked for doubles \(its Undo\)\.\s+IF NEW\.status <> 'pending' THEN\s+RETURN NEW;/);
  // …and the insert path's retried id: three returns before the lock, no more.
  assert.equal(returns.length, 3);
  // Vera's phone says she sent it first: Paula's record is refused with the pending one's id, and she confirms that one.
  const sent = (await settle(viewer, { from_user_id: viewer, to_user_id: payer })).id;
  const told = await settle(payer, { from_user_id: viewer, to_user_id: payer }).catch(e => e);
  assert.deepEqual([told.code, told.hint], ["23505", sent]);
  assert.equal((await confirm(payer, told.hint)).status, "confirmed");
  // Paula's phone first: Vera's is the same payment just recorded.
  await settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 });
  await assert.rejects(settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 }), already);
  // Either way, one live confirmed record of each payment.
  assert.deepEqual(await f.admin("SELECT amount_minor, status, count(*)::int AS n FROM bill_settlements WHERE list_id=$1 AND deleted_at IS NULL GROUP BY 1, 2 ORDER BY 1", [L]),
    [{ amount_minor: 550, status: "confirmed", n: 1 }, { amount_minor: 551, status: "confirmed", n: 1 }]);
  // Paula's two phones answering at once: the second sees the first's answer.
  const twice = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
  assert.equal((await confirm(payer, twice)).status, "confirmed");
  assert.equal((await decline(payer, twice)).status, "confirmed");
  // Vera cancelling as Paula confirms: whichever goes second finds it confirmed (Vera's PATCH then matches nothing) or gone.
  assert.deepEqual(await tomb(viewer, twice), []);
  const raced = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 553 })).id;
  await tomb(viewer, raced);
  assert.equal((await confirm(payer, raced)).status, "gone");
}));

test("an account deletion withdraws the pending payments that name them and forgets who confirmed", () => f.tx(async () => {
  // Evan is asked to confirm Vera's payment; he says he paid Paula; the owner says Evan paid Paula; he confirmed another of Vera's.
  const toEvan = (await settle(viewer, { from_user_id: viewer, to_user_id: editor2 })).id;
  const fromEvan = (await settle(editor2, { from_user_id: editor2, to_user_id: payer, amount_minor: 551 })).id;
  const forEvan = (await settle(owner, { from_user_id: editor2, to_user_id: payer, amount_minor: 552 })).id;
  const confirmed = (await settle(viewer, { from_user_id: viewer, to_user_id: editor2, amount_minor: 553 })).id;
  await confirm(editor2, confirmed);
  await f.admin("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["e".repeat(64), editor2]);
  await f.service("SELECT clearlist_release_bills($1)", [editor2]);
  // None of them can be answered for him or with him any more: withdrawn (they never counted; not declined).
  for (const row of [toEvan, fromEvan, forEvan]) {
    assert.deepEqual(await state(row), { status: "pending", confirmed_by: null, confirmed: false, deleted: true, declined: false }, row);
  }
  assert.equal((await confirm(payer, fromEvan)).status, "gone");
  // The confirmed one keeps counting, confirmed by no one now; the owner can still undo it.
  assert.deepEqual(await state(confirmed), { status: "confirmed", confirmed_by: null, confirmed: true, deleted: false, declined: false });
  assert.deepEqual(await f.admin("SELECT from_user_id, to_user_id FROM bill_settlements WHERE id=$1", [confirmed]), [{ from_user_id: viewer, to_user_id: null }]);
  assert.deepEqual(await tomb(owner, confirmed), [{ id: confirmed }]);
}));

test("converted fields come all together and only with a group", () => f.tx(async () => {
  const shape = f.refusal("23514", /bill_settlements_paid_shape/);
  const base = { from_user_id: viewer, to_user_id: payer };
  const paid = { paid_minor: 2799, paid_currency: "GBP", fx_date: "2026-11-12" };
  // Each field alone, two of three, and all three without a group.
  for (const [i, fields] of [{ paid_minor: 2799 }, { paid_currency: "GBP" }, { fx_date: "2026-11-12" }, { paid_minor: 2799, paid_currency: "GBP" },
    { paid_currency: "GBP", fx_date: "2026-11-12" }, { paid_minor: 2799, fx_date: "2026-11-12" }, paid].entries()) {
    await assert.rejects(settle(viewer, { ...base, amount_minor: 600 + i, ...fields }), shape, JSON.stringify(fields));
    await assert.rejects(settle(viewer, { ...base, amount_minor: 600 + i, group_id: id(980), ...fields, ...(i === 6 ? { fx_date: null } : {}) }), shape, `grouped ${i}`);
  }
  // All three with a group; 0 paid when the currencies cancel out; a group alone (chunks).
  assert.ok(await settle(viewer, { ...base, group_id: id(981), ...paid }));
  assert.ok(await settle(viewer, { ...base, amount_minor: 551, group_id: id(982), ...paid, paid_minor: 0 }));
  assert.ok(await settle(viewer, { ...base, amount_minor: 552, group_id: id(983) }));
  // Their bounds.
  for (const fields of [{ paid_minor: -1 }, { paid_minor: 1000000001 }, { paid_currency: "gbp" }, { paid_currency: "GBPX" }, { fx_date: "1999-01-03" }]) {
    await assert.rejects(settle(viewer, { ...base, amount_minor: 553, group_id: id(984), ...paid, ...fields }), f.refusal("23514"), JSON.stringify(fields));
  }
  assert.ok(await settle(viewer, { ...base, amount_minor: 554, group_id: id(985), ...paid, paid_minor: 1000000000, fx_date: "1999-01-04" }));
}));

test("a bill's hard delete and an account deletion still reach settlements", () => f.tx(async () => {
  const forBill = await settle(owner, { from_user_id: viewer, to_user_id: owner, bill_id: B });
  // Pat (account being deleted) is still on the list: someone else records her payment. delete-account's release
  // unnames her in every settlement, amounts kept (her place on bill B too).
  const pats = await settle(owner, { from_user_id: pending, to_user_id: owner, amount_minor: 551 });
  const toPat = await settle(owner, { from_user_id: owner, to_user_id: pending, amount_minor: 552 });
  assert.deepEqual(await f.service("SELECT clearlist_release_bills($1) AS n", [pending]), [{ n: 1 }]);
  assert.deepEqual(await f.admin("SELECT id, from_user_id, to_user_id, amount_minor FROM bill_settlements WHERE id = ANY($1) ORDER BY amount_minor", [[pats.id, toPat.id]]), [
    { id: pats.id, from_user_id: null, to_user_id: owner, amount_minor: 551 }, { id: toPat.id, from_user_id: owner, to_user_id: null, amount_minor: 552 }]);
  // A bill's hard delete in a session carrying a user's JWT: the referential SET NULL isn't pinned back.
  await f.admin("SELECT set_config('request.jwt.claim.sub', $1, true)", [owner]);
  await f.admin("DELETE FROM bills WHERE id=$1", [B]);
  await f.admin("SELECT set_config('request.jwt.claim.sub', '', true)");
  assert.deepEqual(await f.admin("SELECT bill_id, amount_minor, currency FROM bill_settlements WHERE id=$1", [forBill.id]),
    [{ bill_id: null, amount_minor: 550, currency: "GBP" }]);
  // And the Auth delete's own SET NULL (no release) reaches them, in a JWT session too.
  const evans = await settle(owner, { from_user_id: editor2, to_user_id: owner, amount_minor: 553 });
  await f.admin("SELECT set_config('request.jwt.claim.sub', $1, true)", [owner]);
  await f.admin("DELETE FROM auth.users WHERE id=$1", [editor2]);
  await f.admin("SELECT set_config('request.jwt.claim.sub', '', true)");
  assert.deepEqual(await f.admin("SELECT from_user_id, amount_minor FROM bill_settlements WHERE id=$1", [evans.id]), [{ from_user_id: null, amount_minor: 553 }]);
  // A former member (neither party set) can't be named by a new settlement.
  await assert.rejects(settle(owner, { to_user_id: owner, amount_minor: 554 }), between);
}));

// ── The M8 backend review's fixes (13 November) ────────────────────────────────
const group = f.refusal("23514", "A group is one payment between two people, recorded at once");
const PAID33 = { paid_minor: 3300, paid_currency: "GBP", fx_date: "2026-11-12" };
/** Vera's converted settle-up with Paula (probe A): Vera→Paula £50.00 and Paula→Vera €20.00 (plus [k] minor units, so
 *  each is another payment), paid £33.00; [gbp, eur] ids. */
const converted = async (g, k = 0) => {
  const rows = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 5000 + k, group_id: id(g), ...PAID33 },
    { from_user_id: payer, to_user_id: viewer, amount_minor: 2000 + k, currency: "EUR", group_id: id(g), ...PAID33 }]);
  return [rows.find(r => r.currency === "GBP").id, rows.find(r => r.currency === "EUR").id];
};
/** The [status, deleted, declined] of each row of a reply, by id. */
const shape = reply => reply.rows.map(r => [r.status, r.deleted_at !== null, r.declined_at !== null]);

test("a group is answered whole or not at all: with part of it cancelled, undone or declined, either answer is gone and changes nothing (review B1)", () => f.tx(async () => {
  // Vera cancels only the EUR row (PATCH ?id=eq.<row>: refused at commit, next test; inside this transaction it's there).
  // Paula's Confirm used to confirm the GBP row alone, clearing Vera's whole £50 for £33 paid (probe A1-A4).
  const [gbp, eur] = await converted(990);
  assert.deepEqual(await tomb(viewer, eur), [{ id: eur }]);
  for (const answer of [confirm, decline]) for (const row of [gbp, eur]) {
    const reply = await answer(payer, row);
    assert.deepEqual([reply.status, shape(reply)], ["gone", [["pending", false, false], ["pending", true, false]]], `${answer.name} ${row}`);
  }
  // Back whole, it's answered whole.
  assert.deepEqual(await tomb(viewer, eur, "NULL"), [{ id: eur }]);
  const yes = await confirm(payer, gbp);
  assert.deepEqual([yes.status, shape(yes)], ["confirmed", [["confirmed", false, false], ["confirmed", false, false]]]);
  // A confirmed group with one row undone: neither "already" nor "confirmed", but gone, and left as it is.
  assert.deepEqual(await tomb(payer, gbp), [{ id: gbp }]);
  assert.deepEqual([(await confirm(payer, eur)).status, (await decline(payer, eur)).status], ["gone", "gone"]);
  assert.deepEqual([await state(gbp), await state(eur)].map(s => [s.status, s.deleted]), [["confirmed", true], ["confirmed", false]]);
  // Chunks the same: one chunk cancelled, nothing is declined (probe A5).
  const chunks = await together(viewer, [{ from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(991) },
    { from_user_id: viewer, to_user_id: payer, amount_minor: 3, group_id: id(991) }]);
  await tomb(viewer, chunks[0].id);
  assert.deepEqual([(await decline(payer, chunks[1].id)).status, (await state(chunks[1].id)).declined], ["gone", false]);
  // A declined payment stays declined, all of it: no row of a group with a declined row comes back (probe A6-A7; the
  // half-declined group is written with the triggers off, as no answer can make one now).
  const [g2, e2] = await converted(992, 1);
  await f.raw("UPDATE bill_settlements SET deleted_at=now(), declined_at=now() WHERE id=$1", [e2]);
  await f.raw("UPDATE bill_settlements SET deleted_at=now() WHERE id=$1", [g2]);
  await assert.rejects(tomb(viewer, g2, "NULL"), group);
  assert.equal((await state(g2)).deleted, true);
  // Half declined, it isn't "already" declined either: gone.
  for (const answer of [confirm, decline]) assert.equal((await answer(payer, g2)).status, "gone", answer.name);
  // …nor of a group declined whole (the policy hides a declined row from everyone).
  const [g3, e3] = await converted(993, 2);
  assert.equal((await decline(payer, g3)).status, "declined");
  for (const row of [g3, e3]) assert.deepEqual(await tomb(viewer, row, "NULL"), []);
}));

test("a group is cancelled, undone and restored whole: at commit, a write leaving part of a group deleted is refused and nothing of it is kept (review B1)", async () => {
  // Real commits (the check is deferred to the end of the transaction, as PostgREST commits each request); the rows are
  // removed afterwards.
  const G = id(9900);
  const reset = async () => {
    await f.db.exec("RESET ROLE");
    await f.db.exec("SELECT set_config('request.jwt.claim.sub', '', false), set_config('request.jwt.claim.role', '', false)");
  };
  const run = async (uid, sql, params = []) => {
    if (uid === "service") await f.asUser(null, "service_role");
    else await f.asUser(uid, "authenticated");
    const rows = (await f.db.query(sql, params)).rows;
    await reset();
    return rows;
  };
  const inTx = async (fn) => {
    await f.db.exec("BEGIN");
    try { await fn(); } catch (e) { await f.db.exec("ROLLBACK"); await reset(); throw e; }
    return f.db.exec("COMMIT");
  };
  const live = async () => (await f.db.query("SELECT id, deleted_at IS NULL AS live FROM bill_settlements WHERE group_id=$1 ORDER BY id", [G])).rows.map(r => r.live);
  const insert = (rows) => run(viewer, `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,group_id,paid_minor,paid_currency,fx_date,deleted_at)
    VALUES ${rows.map((_, i) => `($${i * 6 + 1},$${i * 6 + 2},$${i * 6 + 3},$${i * 6 + 4},$${i * 6 + 5},$${i * 6 + 6},'${G}',3300,'GBP','2026-11-12',${rows[i][6] ?? "NULL"})`).join(",")}`,
  rows.flatMap(r => r.slice(0, 6)));
  const [gbp, eur] = [id(9901), id(9902)];
  try {
    await inTx(() => insert([[gbp, L, viewer, payer, 7001, "GBP"], [eur, L, payer, viewer, 7002, "EUR"]]));
    const cancel = (uid, row, at = "now()") => run(uid, `UPDATE bill_settlements SET deleted_at=${at} WHERE id=$1 RETURNING id`, [row]);
    const whole = (uid, at = "now()") => run(uid, `UPDATE bill_settlements SET deleted_at=${at} WHERE group_id=$1 RETURNING id`, [G]);
    // One row of it (PATCH ?id=eq.<row>): the statement passes, the commit is refused, and both rows stay live.
    await assert.rejects(inTx(async () => assert.deepEqual(await cancel(viewer, eur), [{ id: eur }])), group);
    assert.deepEqual(await live(), [true, true]);
    // The whole group in one PATCH (?group_id=eq.<G>), or row by row in one transaction: committed.
    await inTx(async () => assert.equal((await whole(viewer)).length, 2));
    assert.deepEqual(await live(), [false, false]);
    // Restoring one row of it: refused; the whole group: back.
    await assert.rejects(inTx(() => cancel(viewer, gbp, "NULL")), group);
    assert.deepEqual(await live(), [false, false]);
    await inTx(async () => { await cancel(viewer, gbp, "NULL"); await cancel(viewer, eur, "NULL"); });
    assert.deepEqual(await live(), [true, true]);
    // Confirmed by Paula: Vera, who received the EUR row, may take back only that row, so her group PATCH is refused;
    // Paula, who confirmed all of it, undoes it whole.
    await inTx(() => run(payer, "SELECT clearlist_confirm_settlement($1)", [gbp]));
    await assert.rejects(inTx(async () => assert.deepEqual(await whole(viewer), [{ id: eur }])), group);
    assert.deepEqual(await live(), [true, true]);
    await inTx(async () => assert.equal((await whole(payer)).length, 2));
    assert.deepEqual(await live(), [false, false]);
    // A group sent with one row already deleted is refused at commit too, and the service role is held to it.
    await f.db.query("DELETE FROM bill_settlements WHERE group_id=$1", [G]);
    await assert.rejects(inTx(() => insert([[gbp, L, viewer, payer, 7001, "GBP"], [eur, L, payer, viewer, 7002, "EUR", "now()"]])), group);
    assert.deepEqual(await live(), []);
    await inTx(() => insert([[gbp, L, viewer, payer, 7001, "GBP"], [eur, L, payer, viewer, 7002, "EUR"]]));
    await assert.rejects(inTx(() => run("service", "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1", [gbp])), group);
    assert.deepEqual(await live(), [true, true]);
    // A row without a group is its own payment: cancelled alone.
    const single = id(9903);
    await inTx(() => run(viewer, "INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,7003,'GBP')", [single, L, viewer, payer]));
    await inTx(() => cancel(viewer, single));
  } finally {
    await reset();
    await f.db.query("DELETE FROM bill_settlements WHERE group_id=$1 OR id=$2", [G, id(9903)]);
  }
});

test("a retried id is stamped before its shortcut: a row raced away by another commit is stored as the guard decides, never as sent (review S1)", () => f.tx(async () => {
  // A row with id X exists. A test-only BEFORE INSERT trigger that fires after the guard (its name sorts later) removes it,
  // standing in for another transaction's hard delete committing between the guard's look and the primary key's.
  const X = id(4100), Y = id(4101);
  for (const [i, row] of [X, Y].entries()) {
    await f.admin("INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,created_by) VALUES ($1,$2,$3,$4,$5,'GBP',$3)", [row, L, owner, editor, i + 1]);
  }
  await f.admin(`CREATE FUNCTION public.zz_stand_in() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
    BEGIN DELETE FROM public.bill_settlements WHERE id = NEW.id; RETURN NEW; END $$`);
  await f.admin("CREATE TRIGGER zz_stand_in BEFORE INSERT ON public.bill_settlements FOR EACH ROW EXECUTE FUNCTION public.zz_stand_in()");
  const forged = "status, confirmed_at, confirmed_by, declined_at, notified_at, answer_notified_at";
  const columns = "status, confirmed_by, confirmed_at IS NOT NULL AS confirmed, declined_at, notified_at, answer_notified_at, created_by";
  // Vera's own payment to Paula, sent as confirmed by Paula with every mark set: stored pending, unmarked (probe B1).
  assert.deepEqual(await f.as(viewer, `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,${forged})
      VALUES ($1,$2,$3,$4,550,'GBP','confirmed',now(),$4,now(),now(),now()) RETURNING ${columns}`, [X, L, viewer, payer]),
  [{ status: "pending", confirmed_by: null, confirmed: false, declined_at: null, notified_at: null, answer_notified_at: null, created_by: viewer }]);
  // Paula's own record of it, sent as pending and confirmed by Vera: stored confirmed by Paula.
  assert.deepEqual(await f.as(payer, `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,status,confirmed_by)
      VALUES ($1,$2,$3,$4,551,'GBP','pending',$3) RETURNING ${columns}`, [Y, L, viewer, payer]),
  [{ status: "confirmed", confirmed_by: payer, confirmed: true, declined_at: null, notified_at: null, answer_notified_at: null, created_by: payer }]);
}));

test("the list's owner who owes money can't make their own payment count without its recipient (review S2, probe C1-C5)", () => f.tx(async () => {
  // C1-C4: Paula records "Olive paid me £70" (it counts at once) and takes it back. Olive, the owner and the payer, can't
  // bring it back, however she asks; Paula can.
  const row = (await settle(payer, { from_user_id: owner, to_user_id: payer, amount_minor: 7000 })).id;
  assert.deepEqual(await state(row), { status: "confirmed", confirmed_by: payer, confirmed: true, deleted: false, declined: false });
  assert.deepEqual(await tomb(payer, row), [{ id: row }]);
  assert.deepEqual(await tomb(owner, row, "NULL"), []);
  assert.deepEqual(await f.as(owner, "UPDATE bill_settlements SET deleted_at=NULL WHERE list_id=$1 AND deleted_at IS NOT NULL RETURNING id", [L]), []);
  assert.equal((await state(row)).deleted, true);
  // The owner still undoes a live confirmed one, and restores one she confirmed herself (a payment to a guest).
  const toGus = (await settle(owner, { from_user_id: owner, to_guest: "Gus", amount_minor: 7001 })).id;
  assert.deepEqual(await tomb(owner, toGus), [{ id: toGus }]);
  assert.deepEqual(await tomb(owner, toGus, "NULL"), [{ id: toGus }]);
  // C5: Olive takes Paula off the list (Paula keeps her place on bill B) and records her own payment to Paula: it waits,
  // and only Paula, back on the list or not, makes it count.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  const mine = (await settle(owner, { from_user_id: owner, to_user_id: payer, amount_minor: 8000 })).id;
  // A manager standing in for her (Olive recording "Vera paid Paula") waits for her too.
  const vera = (await settle(owner, { from_user_id: viewer, to_user_id: payer, amount_minor: 8001 })).id;
  for (const r of [mine, vera]) assert.deepEqual(await state(r), { status: "pending", confirmed_by: null, confirmed: false, deleted: false, declined: false }, r);
  await f.admin("INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ($1,$2,'editor','Paula')", [L, payer]);
  assert.deepEqual(await confirm(owner, mine), { status: "forbidden" });
  assert.equal((await confirm(payer, mine)).status, "confirmed");
  assert.equal((await decline(payer, vera)).status, "declined");
  // Guests still count at once (nobody can answer for them).
  assert.equal((await settle(owner, { from_user_id: owner, to_guest: "Gus", amount_minor: 8002 })).status, "confirmed");
}));

test("a payment brought back is checked as a new one: both its people must still be parties (review N1, probe D)", () => f.tx(async () => {
  // Vera's payment to Evan, cancelled; Evan's account is deleted (the release nulls him). Her Undo can't bring back a live
  // payment to nobody.
  const toEvan = (await settle(viewer, { from_user_id: viewer, to_user_id: editor2, amount_minor: 900 })).id;
  assert.deepEqual(await tomb(viewer, toEvan), [{ id: toEvan }]);
  await f.admin("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", ["e".repeat(64), editor2]);
  await f.service("SELECT clearlist_release_bills($1)", [editor2]);
  await assert.rejects(tomb(viewer, toEvan, "NULL"), between);
  assert.deepEqual(await f.admin("SELECT status, deleted_at IS NOT NULL AS deleted, to_user_id, to_guest FROM bill_settlements WHERE id=$1", [toEvan]),
    [{ status: "pending", deleted: true, to_user_id: null, to_guest: null }]);
  // A recipient who left with no place left on the tree's bills, and a guest whose place was removed (a confirmed payment
  // too): the same.
  const toEddie = (await settle(viewer, { from_user_id: viewer, to_user_id: editor, amount_minor: 901 })).id;
  const toGus = (await settle(viewer, { from_user_id: viewer, to_guest: "Gus", amount_minor: 902 })).id;
  for (const r of [toEddie, toGus]) await tomb(viewer, r);
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor]);
  await f.raw("UPDATE bill_participants SET deleted_at=now() WHERE user_id=$1 OR id=$2", [editor, pG]);
  for (const r of [toEddie, toGus]) await assert.rejects(tomb(viewer, r, "NULL"), between, r);
  // Still parties, it comes back.
  await f.raw("UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pG]);
  assert.deepEqual(await tomb(viewer, toGus, "NULL"), [{ id: toGus }]);
}));

test("a deleted stop's settlements and places don't count: a payment waiting there no longer blocks the trip (review N2, probe E)", () => f.tx(async () => {
  // On the stop S2: Vera's payment to Eddie waits for him; Eddie's own record of another counts at once. A bill there has
  // the guest Stella and Paula, who then leaves the trip.
  const waits = (await settle(viewer, { list_id: S2, from_user_id: viewer, to_user_id: editor, amount_minor: 1200, currency: "EUR" })).id;
  assert.equal((await settle(editor, { list_id: S2, from_user_id: viewer, to_user_id: editor, amount_minor: 1300, currency: "EUR" })).status, "confirmed");
  await f.admin("INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'EUR')", [id(9910), S2]);
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Stella')", [id(9911), id(9910)]);
  await f.admin("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(9912), id(9910), payer]);
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, payer]);
  // While the stop is live they count, tree-wide: the same payments again on the root are refused; Stella and Paula can be settled with.
  const again = (amount, uid = viewer) => settle(uid, { list_id: R, from_user_id: viewer, to_user_id: editor, amount_minor: amount, currency: "EUR" });
  await assert.rejects(again(1200), waiting);
  await assert.rejects(again(1200, editor), yours(waits));
  await assert.rejects(again(1300), already);
  const stella = { list_id: R, from_guest: "Stella", to_user_id: owner, amount_minor: 1400, currency: "EUR" };
  const paula = { list_id: R, from_user_id: owner, to_user_id: payer, amount_minor: 1500, currency: "EUR" };
  for (const fields of [stella, paula]) assert.ok(await settle(owner, fields));
  await f.raw("UPDATE bill_settlements SET deleted_at=now() WHERE amount_minor IN (1400, 1500)");
  // The stop goes: nobody can answer or cancel the row waiting there (probe E3-E4)…
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [S2]);
  assert.deepEqual(await confirm(editor, waits), { status: "forbidden" });
  assert.deepEqual(await tomb(viewer, waits), []);
  // …so neither row blocks the payment any more, and the stop's bill no longer makes Stella or Paula parties.
  assert.equal((await again(1200)).status, "pending");
  assert.equal((await again(1300, editor)).status, "confirmed");
  for (const fields of [stella, paula]) await assert.rejects(settle(owner, { ...fields, amount_minor: fields.amount_minor + 1 }), between, JSON.stringify(fields));
  // A sub-stop under a deleted stop doesn't count either, even brought back alone: T1's bill SB under S1.
  await f.admin("INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Tess')", [id(9913), SB]);
  assert.ok(await settle(owner, { list_id: R, from_guest: "Tess", to_user_id: owner, amount_minor: 1600, currency: "EUR" }));
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [S1]);
  assert.deepEqual(await f.as(owner, "UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1 RETURNING id", [T1]), [{ id: T1 }]);
  await assert.rejects(settle(owner, { list_id: R, from_guest: "Tess", to_user_id: owner, amount_minor: 1601, currency: "EUR" }), between);
}));

test("someone who left answers from a place on a live list, for a payment on a live list: not a deleted stop's, nor a deleted trip's (review N2, S2)", () => f.tx(async () => {
  // Vera's payments to Eddie on the sub-stop T1 and the stop S2; Eddie then leaves the trip, keeping a place on T1's bill SB.
  const onT1 = (await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: editor, amount_minor: 1700, currency: "EUR" })).id;
  const later = (await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: editor, amount_minor: 1701, currency: "EUR" })).id;
  const onS2 = (await settle(viewer, { list_id: S2, from_user_id: viewer, to_user_id: editor, amount_minor: 1702, currency: "EUR" })).id;
  await f.admin("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(9920), SB, editor]);
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [R, editor]);
  assert.equal((await confirm(editor, onT1)).status, "confirmed");
  // S2 deleted: its payment isn't his to answer from T1's place.
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [S2]);
  assert.deepEqual(await confirm(editor, onS2), { status: "forbidden" });
  // The trip deleted, its stops brought back alone: T1 is still a deleted trip's, so neither counts.
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [R]);
  for (const list of [S1, T1]) await f.as(owner, "UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [list]);
  assert.deepEqual(await confirm(editor, later), { status: "forbidden" });
}));

test("a group holds at most 20 rows (review N5)", () => f.tx(async () => {
  const rows = (count, g) => Array.from({ length: count }, () => ({ from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, group_id: id(g) }));
  await assert.rejects(together(viewer, rows(21, 995)), group);
  assert.equal((await together(viewer, rows(20, 996))).length, 20);
}));

// ── The milestone review (T12, 13 November) ────────────────────────────────────

test("a viewer answers, undoes and restores what she received, cancels and restores what she recorded, and touches nothing else", () => f.tx(async () => {
  // Vera is a viewer of the dinner list. Paula says she paid Vera: it waits for Vera, who confirms it from a viewer's role.
  // Vera can't cancel Paula's record (she'd decline it instead), and nobody else may answer it.
  const toVera = (await settle(payer, { from_user_id: payer, to_user_id: viewer })).id;
  assert.equal((await state(toVera)).status, "pending");
  assert.deepEqual(await tomb(viewer, toVera), []);
  for (const uid of [payer, owner, editor, editor2]) assert.deepEqual(await confirm(uid, toVera), { status: "forbidden" }, uid);
  assert.equal((await confirm(viewer, toVera)).status, "confirmed");
  // Confirmed, it's hers: she undoes and restores it; Paula, who paid, can't.
  assert.deepEqual(await tomb(payer, toVera), []);
  assert.deepEqual(await tomb(viewer, toVera), [{ id: toVera }]);
  assert.deepEqual(await tomb(payer, toVera, "NULL"), []);
  assert.deepEqual(await tomb(viewer, toVera, "NULL"), [{ id: toVera }]);
  // Another of Paula's: Vera declines it, and then nobody brings it back.
  const declined = (await settle(payer, { from_user_id: payer, to_user_id: viewer, amount_minor: 551 })).id;
  assert.equal((await decline(viewer, declined)).status, "declined");
  for (const uid of [viewer, payer, owner]) assert.deepEqual(await tomb(uid, declined, "NULL"), [], uid);
  // Vera's own record of her payment to Paula: she can't confirm it; she cancels it and brings it back.
  const fromVera = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
  assert.deepEqual(await confirm(viewer, fromVera), { status: "forbidden" });
  assert.deepEqual(await tomb(viewer, fromVera), [{ id: fromVera }]);
  assert.deepEqual(await tomb(viewer, fromVera, "NULL"), [{ id: fromVera }]);
  // A payment between two others: Vera reads it, but neither answers, cancels, undoes nor restores it.
  const others = (await settle(owner, { from_user_id: editor, to_user_id: payer, amount_minor: 553 })).id;
  assert.equal((await f.as(viewer, "SELECT id FROM bill_settlements WHERE id=$1", [others])).length, 1);
  for (const answer of [confirm, decline]) assert.deepEqual(await answer(viewer, others), { status: "forbidden" });
  assert.deepEqual(await tomb(viewer, others), []);
  assert.equal((await confirm(payer, others)).status, "confirmed");
  assert.deepEqual(await tomb(viewer, others), []);
  assert.deepEqual(await tomb(payer, others), [{ id: others }]);
  assert.deepEqual(await tomb(viewer, others, "NULL"), []);
}));

test("the group check can't be dodged by a partial write: an upsert of one row, a write of other columns, or one statement taking back one row and not the other (real commits)", async () => {
  // As the review B1 test above: real commits, the rows removed afterwards.
  const G = id(9950);
  const [gbp, eur] = [id(9951), id(9952)];
  const reset = async () => {
    await f.db.exec("RESET ROLE");
    await f.db.exec("SELECT set_config('request.jwt.claim.sub', '', false), set_config('request.jwt.claim.role', '', false)");
  };
  const run = async (uid, sql, params = []) => {
    await f.asUser(uid, "authenticated");
    const rows = (await f.db.query(sql, params)).rows;
    await reset();
    return rows;
  };
  const inTx = async (fn) => {
    await f.db.exec("BEGIN");
    try { await fn(); } catch (e) { await f.db.exec("ROLLBACK"); await reset(); throw e; }
    return f.db.exec("COMMIT");
  };
  const live = async () => (await f.db.query("SELECT deleted_at IS NULL AS live FROM bill_settlements WHERE group_id=$1 ORDER BY id", [G])).rows.map(r => r.live);
  // PostgREST's Prefer: resolution=merge-duplicates: an INSERT … ON CONFLICT (id) DO UPDATE of the columns sent.
  const upsert = (row, from, to, amount, currency, deleted) => run(viewer,
    `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,group_id,paid_minor,paid_currency,fx_date,deleted_at)
     VALUES ($1,$2,$3,$4,$5,$6,$7,3300,'GBP','2026-11-12',${deleted ? "now()" : "NULL"})
     ON CONFLICT (id) DO UPDATE SET deleted_at = EXCLUDED.deleted_at RETURNING id`, [row, L, from, to, amount, currency, G]);
  try {
    await inTx(() => run(viewer, `INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,group_id,paid_minor,paid_currency,fx_date)
      VALUES ($1,$3,$4,$5,7101,'GBP',$6,3300,'GBP','2026-11-12'),($2,$3,$5,$4,7102,'EUR',$6,3300,'GBP','2026-11-12')`, [gbp, eur, L, viewer, payer, G]));
    assert.deepEqual(await live(), [true, true]);
    // One row upserted deleted: the statement passes, the commit is refused, and both rows stay live.
    await assert.rejects(inTx(async () => assert.deepEqual(await upsert(eur, payer, viewer, 7102, "EUR", true), [{ id: eur }])), group);
    assert.deepEqual(await live(), [true, true]);
    // A write of other columns of one row (its group, amount, date): they're pinned, so it commits and changes nothing.
    await inTx(() => run(viewer, "UPDATE bill_settlements SET group_id = NULL, amount_minor = 1, settled_at = now() - interval '3 days' WHERE id=$1", [eur]));
    assert.deepEqual((await f.db.query("SELECT amount_minor, group_id FROM bill_settlements WHERE group_id=$1 ORDER BY id", [G])).rows.map(r => r.amount_minor),
      [7101, 7102]);
    assert.deepEqual(await live(), [true, true]);
    // One statement that takes back one row and leaves the other (or brings it back): refused at commit.
    await assert.rejects(inTx(() => run(viewer, "UPDATE bill_settlements SET deleted_at = CASE WHEN id = $1 THEN now() ELSE NULL END WHERE group_id = $2", [eur, G])), group);
    assert.deepEqual(await live(), [true, true]);
    // Taken back whole, one row upserted back: refused too; brought back whole, it's back.
    await inTx(() => run(viewer, "UPDATE bill_settlements SET deleted_at = now() WHERE group_id = $1", [G]));
    await assert.rejects(inTx(() => upsert(gbp, viewer, payer, 7101, "GBP", false)), group);
    assert.deepEqual(await live(), [false, false]);
    await inTx(async () => { await upsert(gbp, viewer, payer, 7101, "GBP", false); await upsert(eur, payer, viewer, 7102, "EUR", false); });
    assert.deepEqual(await live(), [true, true]);
  } finally {
    await reset();
    await f.db.query("DELETE FROM bill_settlements WHERE group_id=$1", [G]);
  }
});
