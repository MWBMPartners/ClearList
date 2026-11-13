import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, balancesFixture, editor, editor2, id, L, other, owner, payer, pE, pending, pEv, pG, pV, R, S1, S2, SB, stranger, T1, viewer, XB, XL }
  from "./balances-fixture.mjs";

// Settlements under 20261107170000 (design §3.2-§3.4): every cell of the
// settlement matrix, each test in a rolled-back transaction.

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

test("only the recorder, the recipient or the owner undoes or restores a settlement; the payer can't erase another's record", () => f.tx(async () => {
  const undo = (uid, row, at = "now()") => f.as(uid, `UPDATE bill_settlements SET deleted_at=${at} WHERE id=$1 RETURNING id`, [row]);
  // Olive (the owner) records that Vera paid Paula; Eddie (Bill B's manager) records that Vera paid Paula for B;
  // Vera records that she paid Paula; Olive records that Paula paid the guest Gus.
  const byOwner = (await settle(owner, { from_user_id: viewer, to_user_id: payer })).id;
  const byManager = (await settle(editor, { from_user_id: viewer, to_user_id: payer, bill_id: B, amount_minor: 551 })).id;
  const byPayer = (await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 552 })).id;
  const toGuest = (await settle(owner, { from_user_id: payer, to_guest: "Gus", amount_minor: 553 })).id;
  // Vera, the payer they name, can't erase the others' records of her payment; she can undo her own.
  for (const row of [byOwner, byManager]) assert.deepEqual(await undo(viewer, row), [], row);
  assert.deepEqual(await undo(viewer, byPayer), [{ id: byPayer }]);
  assert.deepEqual(await undo(viewer, byPayer, "NULL"), [{ id: byPayer }]);
  // Paula, the recipient, may dispute any of them ("I never got it"), and restore it.
  for (const row of [byOwner, byManager, byPayer]) {
    assert.deepEqual(await undo(payer, row), [{ id: row }], row);
    assert.deepEqual(await undo(payer, row, "NULL"), [{ id: row }], row);
  }
  // The recorder (Eddie, an editor) undoes his own; the owner undoes any.
  assert.deepEqual(await undo(editor, byManager), [{ id: byManager }]);
  for (const row of [byOwner, byManager, byPayer, toGuest]) assert.deepEqual(await undo(owner, row), [{ id: row }], row);
  // A guest recipient has no account: only the recorder or the owner. The payer Paula can't.
  assert.deepEqual(await undo(payer, toGuest, "NULL"), []);
  // Nobody else: another editor, someone off the list, an account being deleted.
  for (const uid of [editor2, stranger, other, pending]) {
    for (const row of [byOwner, byPayer, toGuest]) assert.deepEqual(await undo(uid, row, "NULL"), [], `${uid} ${row}`);
  }
  // A recipient who left the list can't either.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  assert.deepEqual(await undo(payer, byOwner, "NULL"), []);
  // Each undo or restore kept the record as it was made.
  assert.deepEqual(await f.admin("SELECT from_user_id, to_user_id, amount_minor, created_by, deleted_at IS NOT NULL AS deleted FROM bill_settlements WHERE id=$1", [byOwner]),
    [{ from_user_id: viewer, to_user_id: payer, amount_minor: 550, created_by: owner, deleted: true }]);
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
  const row = await settle(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 557, group_id: group, paid_minor: 2799, paid_currency: "GBP", fx_date: "2026-11-12" });
  const columns = "list_id, bill_id, from_user_id, from_guest, to_user_id, to_guest, amount_minor, currency, settled_at, created_by, created_at, group_id, paid_minor, paid_currency, fx_date::text";
  const before = await f.admin(`SELECT ${columns} FROM bill_settlements WHERE id=$1`, [row.id]);
  assert.deepEqual(await f.as(viewer, `UPDATE bill_settlements SET list_id=$2, bill_id=$3, from_user_id=$4, from_guest=NULL, to_user_id=NULL, to_guest='Gus',
      amount_minor=1, currency='EUR', settled_at='2020-01-01T00:00:00Z', created_by=$4, created_at='2020-01-01T00:00:00Z', group_id=$5,
      paid_minor=1, paid_currency='EUR', fx_date='2020-01-02', deleted_at=now() WHERE id=$1 RETURNING deleted_at IS NOT NULL AS deleted`,
  [row.id, XL, B, owner, id(951)]), [{ deleted: true }]);
  assert.deepEqual(await f.admin(`SELECT ${columns} FROM bill_settlements WHERE id=$1`, [row.id]), before);
  // The owner's writes are pinned the same way.
  assert.deepEqual(await f.as(owner, "UPDATE bill_settlements SET settled_at=NULL, amount_minor=2, deleted_at=NULL WHERE id=$1 RETURNING amount_minor, settled_at IS NOT NULL AS settled",
    [row.id]), [{ amount_minor: 557, settled: true }]);
}));

test("the same payment within five minutes is refused; after five minutes, deleted, or in one group it's accepted", () => f.tx(async () => {
  const first = await settle(viewer, { from_user_id: viewer, to_user_id: payer });
  // Paula marks the same debt paid from her phone: same people, currency and amount, whoever records it.
  await assert.rejects(settle(payer, { from_user_id: viewer, to_user_id: payer }), already);
  await assert.rejects(settle(owner, { from_user_id: viewer, to_user_id: payer, bill_id: B }), already);
  // Anything different is another payment: the amount, the currency, the direction, the people.
  assert.ok(await settle(payer, { from_user_id: viewer, to_user_id: payer, amount_minor: 551 }));
  assert.ok(await settle(payer, { from_user_id: viewer, to_user_id: payer, currency: "EUR" }));
  assert.ok(await settle(payer, { from_user_id: payer, to_user_id: viewer }));
  assert.ok(await settle(owner, { from_user_id: editor, to_user_id: payer }));
  assert.ok(await settle(owner, { from_guest: "Gus", to_user_id: payer }));
  // Guests are the same payer whatever the spelling.
  await assert.rejects(settle(owner, { from_guest: " gus ", to_user_id: payer }), already);
  // The tree is one place: the same payment on a trip's stop and on its root.
  assert.ok(await settle(viewer, { list_id: T1, from_user_id: viewer, to_user_id: owner, currency: "EUR" }));
  await assert.rejects(settle(owner, { list_id: R, from_user_id: viewer, to_user_id: owner, currency: "EUR" }), already);
  await assert.rejects(settle(viewer, { list_id: S1, from_user_id: viewer, to_user_id: owner, currency: "EUR" }), already);
  // Four minutes on, still refused; past five minutes, accepted. (created_at is kept by the guard for everyone, so the
  // row is aged with the triggers off.)
  const age = minutes => f.raw(`UPDATE bill_settlements SET created_at = now() - interval '${minutes} minutes' WHERE id=$1`, [first.id]);
  await age(4);
  await assert.rejects(settle(payer, { from_user_id: viewer, to_user_id: payer }), already);
  await age(6);
  const second = await settle(payer, { from_user_id: viewer, to_user_id: payer });
  assert.ok(second);
  // Deleted (undone) doesn't count either.
  await f.as(payer, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1", [second.id]);
  assert.ok(await settle(viewer, { from_user_id: viewer, to_user_id: payer }));
  // The rows of one group (a payment past 10^9 in chunks) are one payment; another group, or no group, is a duplicate.
  const chunk = { from_user_id: owner, to_user_id: editor, amount_minor: 1000000000, group_id: id(960) };
  assert.ok(await settle(owner, chunk));
  assert.ok(await settle(owner, chunk));
  await assert.rejects(settle(owner, { ...chunk, group_id: id(961) }), already);
  await assert.rejects(settle(owner, { ...chunk, group_id: null }), already);
  // The guard queues concurrent recorders on one advisory lock (per tree, people and currency) before it looks.
  const body = (await f.admin("SELECT pg_get_functiondef('public.bill_settlements_guard()'::regprocedure) AS d"))[0].d;
  const lock = body.indexOf("PERFORM pg_advisory_xact_lock(hashtextextended('settlement:' || v_root::text");
  const look = body.indexOf("IF EXISTS (SELECT 1 FROM public.bill_settlements s");
  assert.ok(lock > 0 && look > lock, "the lock comes before the check");
  assert.match(body.slice(look), /AND s\.id <> NEW\.id/);
  assert.match(body.slice(look), /AND s\.created_at > now\(\) - interval '5 minutes'/);
}));

test("a retried insert of the same id passes the duplicate check and is ignored", () => f.tx(async () => {
  const row = { id: id(970), list_id: L, from_user_id: viewer, to_user_id: payer, amount_minor: 550, currency: "GBP" };
  const ignore = "ON CONFLICT (id) DO NOTHING";
  assert.equal((await f.insert(viewer, "bill_settlements", row, ignore)).length, 1);
  // The lost reply's retry (Prefer: resolution=ignore-duplicates): no 23505, nothing written.
  assert.deepEqual(await f.insert(viewer, "bill_settlements", row, ignore), []);
  assert.deepEqual(await f.insert(payer, "bill_settlements", { ...row, amount_minor: 1 }, ignore), []);
  assert.deepEqual(await f.admin("SELECT amount_minor, created_by FROM bill_settlements WHERE id=$1", [id(970)]), [{ amount_minor: 550, created_by: viewer }]);
  // Another id for the same payment is the duplicate.
  await assert.rejects(f.insert(payer, "bill_settlements", { ...row, id: id(971) }, ignore), already);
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
