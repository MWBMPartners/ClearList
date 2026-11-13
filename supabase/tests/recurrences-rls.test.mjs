import assert from "node:assert/strict";
import test from "node:test";
import { B, balancesFixture, editor, editor2, id, L, other, owner, payer, pending, R, S1, S2, stranger, T1, UNIT, viewer, XL, XS } from "./balances-fixture.mjs";

// Recurring templates (bill_recurrences, 20261107170000, design §3.2, §3.4, §7):
// who reads and changes them, what the guard normalises and refuses, and
// which columns are the server's. Each test is a rolled-back transaction.

const f = await balancesFixture();
test.after(() => f.db.close());

let n = 2000;
const third = UNIT / 3;
/** A monthly rent template on the dinner list L, paid by Olive, shared by Olive, Eddie and the guest Gus. */
const template = async fields => ({ id: id(n++), list_id: L, name: "Rent", currency: "GBP", amount_minor: 120000, repeats: "monthly",
  anchor_date: await f.day(30), payer_user_id: owner,
  shares: [{ user_id: owner, weight: 1, parts: third }, { user_id: editor, weight: 1, parts: third }, { name: "Gus", weight: 1, parts: third }], ...fields });
const create = async (uid, fields) => (await f.insert(uid, "bill_recurrences", await template(fields)))[0];
const refused = message => f.refusal("23514", message);
const ask = async (uid, recurrence, index = 0) => (await f.as(uid, "SELECT clearlist_add_recurring_bill($1, $2) AS r", [recurrence, index]))[0].r;

test("the template matrix: owners and editors create, managers change, members read, owners and editors ask for bills", () => f.tx(async () => {
  // Eddie's template, paid by Paula; and Olive's, paid by the viewer Vera. Neither is due for a month.
  const eddies = (await create(editor, { payer_user_id: payer, shares: [{ user_id: editor, weight: 1, parts: UNIT / 2 }, { user_id: payer, weight: 1, parts: UNIT / 2 }] })).id;
  const veras = (await create(owner, { payer_user_id: viewer, shares: [{ user_id: viewer, weight: 1, parts: UNIT }] })).id;
  // Each attempt rolled back, so every actor meets the same rows.
  const attempt = async (uid, sql, params, read) => {
    await f.db.exec("SAVEPOINT matrix");
    try { return read(await f.exec(uid, sql, params)); } catch (e) { return `error:${e.code}`; } finally { await f.db.exec("ROLLBACK TO SAVEPOINT matrix"); await f.admin(); }
  };
  const updated = r => (r.rows.length ? "ok" : "none");
  const fresh = await template({ id: id(2900) });
  const actions = {
    read: uid => attempt(uid, "SELECT id FROM bill_recurrences WHERE list_id=$1", [L], r => r.rows.length),
    create: uid => attempt(uid, `INSERT INTO bill_recurrences(id,list_id,name,currency,amount_minor,repeats,anchor_date,payer_user_id,shares)
      VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9)`, [fresh.id, L, "Rent", "GBP", 1, "monthly", fresh.anchor_date, owner, JSON.stringify(fresh.shares)], r => (r.affectedRows === 1 ? "ok" : "none")),
    "rename Eddie's": uid => attempt(uid, "UPDATE bill_recurrences SET name='Flat' WHERE id=$1 RETURNING id", [eddies], updated),
    "pause Eddie's": uid => attempt(uid, "UPDATE bill_recurrences SET paused=true WHERE id=$1 RETURNING id", [eddies], updated),
    "delete Eddie's": uid => attempt(uid, "UPDATE bill_recurrences SET deleted_at=now() WHERE id=$1 RETURNING id", [eddies], updated),
    "rename Vera's": uid => attempt(uid, "UPDATE bill_recurrences SET name='Flat' WHERE id=$1 RETURNING id", [veras], updated),
    "ask for Eddie's": uid => attempt(uid, "SELECT clearlist_add_recurring_bill($1, 0) AS r", [eddies], r => r.rows[0].r.status),
    "ask for a missing one": uid => attempt(uid, "SELECT clearlist_add_recurring_bill($1, 0) AS r", [id(2999)], r => r.rows[0].r.status),
  };
  const manager = { read: 2, create: "ok", "rename Eddie's": "ok", "pause Eddie's": "ok", "delete Eddie's": "ok", "rename Vera's": "none",
    "ask for Eddie's": "not_due", "ask for a missing one": "forbidden" };
  const outsider = { read: 0, create: "error:42501", "rename Eddie's": "none", "pause Eddie's": "none", "delete Eddie's": "none", "rename Vera's": "none",
    "ask for Eddie's": "forbidden", "ask for a missing one": "forbidden" };
  const matrix = {
    owner: [owner, { ...manager, "rename Vera's": "ok" }],
    "creator (editor)": [editor, manager],
    "paying member (editor)": [payer, manager],
    "other editor": [editor2, { ...manager, "rename Eddie's": "none", "pause Eddie's": "none", "delete Eddie's": "none" }],
    "viewer, paying member of Vera's": [viewer, { ...outsider, read: 2, "rename Vera's": "ok" }],
    stranger: [stranger, outsider],
    "other owner": [other, outsider],
    "account being deleted": [pending, { ...outsider, "ask for Eddie's": "error:42501", "ask for a missing one": "error:42501" }],
    anon: [null, Object.fromEntries(Object.keys(manager).map(a => [a, "error:42501"]))],
  };
  for (const [name, [uid, expected]] of Object.entries(matrix)) {
    const seen = {};
    for (const [action, run] of Object.entries(actions)) seen[action] = await run(uid);
    assert.deepEqual(seen, expected, name);
  }
  // A stranger's insert is refused before anything is read (the shares, the payer), as for a list that doesn't exist.
  for (const list of [L, id(2998)]) {
    await assert.rejects(f.insert(stranger, "bill_recurrences", await template({ list_id: list, shares: [{ user_id: stranger, weight: 1, parts: 1 }] })),
      f.refusal("42501", "Not a member of this list"), list);
  }
  // Only the caller's own answer: the helper takes no user.
  assert.deepEqual(await f.as(payer, "SELECT clearlist_manages_recurrence($1) AS a, clearlist_manages_recurrence($2) AS b, clearlist_manages_recurrence($3) AS c",
    [eddies, veras, id(2999)]), [{ a: true, b: false, c: false }]);
  // Someone who leaves stops managing; a deleted template has no managers (it can't come back).
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  assert.deepEqual(await f.as(payer, "UPDATE bill_recurrences SET name='Gone' WHERE id=$1 RETURNING id", [eddies]), []);
  // (The read policy alone would hide the row from her; the helper itself must say no too.)
  assert.deepEqual(await f.as(payer, "SELECT clearlist_manages_recurrence($1) AS a", [eddies]), [{ a: false }]);
  await f.as(editor, "UPDATE bill_recurrences SET deleted_at=now() WHERE id=$1", [eddies]);
  for (const uid of [owner, editor]) assert.deepEqual(await f.as(uid, "UPDATE bill_recurrences SET deleted_at=NULL WHERE id=$1 RETURNING id", [eddies]), [], uid);
}));

test("shares are normalised and must add up to one unit", () => f.tx(async () => {
  // Trimmed guest names, lowercase ids, weights and parts as numbers, nothing else kept; the name trimmed too.
  const row = await create(owner, { name: "  Rent  ", payer_user_id: null, payer_guest: " Gus ",
    shares: [{ user_id: owner.toUpperCase(), weight: "2", parts: 2 * third, note: "x" }, { name: " Gus ", weight: 1, parts: third, user: owner }] });
  assert.deepEqual([row.name, row.payer_guest, row.shares], ["Rent", "Gus",
    [{ user_id: owner, weight: 2, parts: 2 * third }, { name: "Gus", weight: 1, parts: third }]]);
  const insert = shares => create(owner, { shares });
  const ok = (who, parts = UNIT) => [{ ...who, weight: 1, parts }];
  // The parts are the whole bill, exactly.
  for (const shares of [[{ user_id: owner, weight: 1, parts: UNIT - 1 }], [{ user_id: owner, weight: 1, parts: 0 }, { name: "Gus", weight: 1, parts: 0 }],
    [{ user_id: owner, weight: 1, parts: UNIT / 2 }, { user_id: editor, weight: 1, parts: UNIT / 2 + 1 }]]) {
    await assert.rejects(insert(shares), refused("The shares must add up to the whole bill"), JSON.stringify(shares));
  }
  // People: members of the list, each once; guests, each once whatever the spelling.
  for (const shares of [ok({ user_id: stranger }), ok({ user_id: other }), [...ok({ user_id: owner }, third), ...ok({ user_id: owner }, 2 * third)],
    [...ok({ user_id: owner }, third), ...ok({ user_id: owner.toUpperCase() }, 2 * third)]]) {
    await assert.rejects(insert(shares), refused("Only members of the list can share it"), JSON.stringify(shares));
  }
  for (const shares of [[...ok({ name: "Gus" }, third), ...ok({ name: " gus " }, 2 * third)], [...ok({ name: "Émile" }, third), ...ok({ name: "ÉMILE" }, 2 * third)],
    ok({ name: "   " }), ok({ name: "" }), ok({ name: "g".repeat(61) })]) {
    await assert.rejects(insert(shares), refused("Each guest needs a different name"), JSON.stringify(shares));
  }
  assert.ok(await insert(ok({ name: "g".repeat(60) })));
  // 1 to 50 shares.
  const guests = count => Array.from({ length: count }, (_, i) => ({ name: `Guest ${i}`, weight: 1, parts: Math.floor(UNIT / count) + (i < UNIT % count ? 1 : 0) }));
  for (const shares of [[], guests(51), {}, 5, '"x"', null]) {
    await assert.rejects(insert(shares), refused("Choose who shares it"), JSON.stringify(shares)?.slice(0, 40));
  }
  assert.ok(await create(owner, { payer_user_id: null, payer_guest: "Guest 0", shares: guests(50) }));
  // A bill holds at most 50 people: 50 shares and a payer outside them is one too many.
  await assert.rejects(create(owner, { shares: guests(50) }), refused("The bill has too many people"));
  await assert.rejects(create(owner, { payer_user_id: null, payer_guest: "Hana", shares: guests(50) }), refused("The bill has too many people"));
  assert.ok(await create(owner, { shares: guests(49) }));
  // Junk shapes, each refused, not read as NULL.
  for (const share of [5, "x", [1], null, { weight: 1, parts: UNIT }, { user_id: owner, name: "Gus", weight: 1, parts: UNIT },
    { user_id: owner, parts: UNIT }, { user_id: owner, weight: null, parts: UNIT }, { user_id: owner, weight: 0, parts: UNIT }, { user_id: owner, weight: 1001, parts: UNIT },
    { user_id: owner, weight: 1.5, parts: UNIT }, { user_id: owner, weight: -1, parts: UNIT }, { user_id: owner, weight: "1e2", parts: UNIT },
    { user_id: owner, weight: 1 }, { user_id: owner, weight: 1, parts: null }, { user_id: owner, weight: 1, parts: -1 }, { user_id: owner, weight: 1, parts: "abc" },
    { user_id: owner, weight: 1, parts: UNIT + 1 }, { user_id: owner, weight: 1, parts: 0.5 }, { user_id: "nope", weight: 1, parts: UNIT },
    { user_id: "", weight: 1, parts: UNIT }, { user_id: 5, weight: 1, parts: UNIT }, { user_id: null, weight: 1, parts: UNIT }]) {
    await assert.rejects(insert([share]), refused("The shares aren't valid"), JSON.stringify(share));
  }
  for (const weight of [1, 1000]) assert.ok(await insert([{ user_id: owner, weight, parts: UNIT }]), String(weight));
  // Edits are checked the same way, when the shares change; unchanged shares aren't checked again, so a template whose
  // member left the list can still be renamed, paused or given a new payer.
  const t = await create(owner, {});
  await assert.rejects(f.as(owner, "UPDATE bill_recurrences SET shares=$2 WHERE id=$1", [t.id, JSON.stringify(ok({ user_id: stranger }))]), refused("Only members of the list can share it"));
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET name='Flat', paused=true, payer_user_id=$2 WHERE id=$1 RETURNING name", [t.id, viewer]), [{ name: "Flat" }]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1 RETURNING paused", [t.id]), [{ paused: false }]);
  // A full row sending the same shares back passes; changing them (even their order) checks them again.
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET shares=$2, name='Flat 2' WHERE id=$1 RETURNING name", [t.id, JSON.stringify(t.shares)]), [{ name: "Flat 2" }]);
  await assert.rejects(f.as(owner, "UPDATE bill_recurrences SET shares=$2 WHERE id=$1", [t.id, JSON.stringify([...t.shares].reverse())]),
    refused("Only members of the list can share it"));
}));

test("server-owned columns can't be forged", () => f.tx(async () => {
  // A template's creator, counters, next date and latest bill are the server's, at insert and after.
  const anchor = await f.day(30);
  const forged = { anchor_date: anchor, created_by: owner, next_index: 7, next_due: "2030-01-01", last_bill_id: B, created_at: "2020-01-01T00:00:00Z" };
  const t = await create(editor, forged);
  const columns = "created_by, next_index, next_due::text, last_bill_id, created_at > now() - interval '1 minute' AS fresh, last_modified_by";
  const stored = async () => (await f.admin(`SELECT ${columns} FROM bill_recurrences WHERE id=$1`, [t.id]))[0];
  assert.deepEqual(await stored(), { created_by: editor, next_index: 0, next_due: anchor, last_bill_id: null, fresh: true, last_modified_by: editor });
  assert.deepEqual(await f.as(owner, `UPDATE bill_recurrences SET id=$2, list_id=$3, created_by=$4, next_index=3, next_due='2030-01-01', last_bill_id=$5,
    created_at='2020-01-01T00:00:00Z' WHERE id=$1 RETURNING id`, [t.id, id(2950), XL, owner, B]), [{ id: t.id }]);
  assert.deepEqual(await stored(), { created_by: editor, next_index: 0, next_due: anchor, last_bill_id: null, fresh: true, last_modified_by: owner });
  assert.deepEqual(await f.admin("SELECT list_id FROM bill_recurrences WHERE id=$1", [t.id]), [{ list_id: L }]);
  // Moving the anchor moves the next date with it, at the same index.
  const later = await f.day(40);
  await f.as(owner, "UPDATE bill_recurrences SET anchor_date=$2 WHERE id=$1", [t.id, later]);
  assert.equal((await stored()).next_due, later);
  // A client's bill can't claim to be a template's: source 'recurring' becomes 'manual', the recurrence columns are dropped.
  const bill = (await f.insert(editor, "bills", { id: id(2960), list_id: L, currency: "GBP", source: "recurring", recurrence_id: t.id, recurrence_index: 0 }))[0];
  assert.deepEqual([bill.source, bill.recurrence_id, bill.recurrence_index], ["manual", null, null]);
  for (const source of ["expense", "scan", "manual"]) {
    assert.equal((await f.insert(editor, "bills", { id: id(2961 + ["expense", "scan", "manual"].indexOf(source)), list_id: L, currency: "GBP", source }))[0].source, source);
  }
  await assert.rejects(f.insert(editor, "bills", { id: id(2965), list_id: L, currency: "GBP", source: "receipt" }), f.refusal("23514", /bills_source_check/));
  // …nor become one later.
  assert.deepEqual(await f.as(editor, "UPDATE bills SET source='recurring', recurrence_id=$2, recurrence_index=0 WHERE id=$1 RETURNING source, recurrence_id, recurrence_index",
    [id(2960), t.id]), [{ source: "manual", recurrence_id: null, recurrence_index: null }]);
  // A template's bill stays one: its source and recurrence are kept, whatever its managers send (it's closed: reopen first).
  await f.raw("UPDATE bill_recurrences SET anchor_date=(now() AT TIME ZONE 'UTC')::date, next_due=(now() AT TIME ZONE 'UTC')::date WHERE id=$1", [t.id]);
  const made = await ask(editor, t.id);
  assert.equal(made.status, "created");
  assert.deepEqual(await f.as(editor, "UPDATE bills SET status='open', source='manual', recurrence_id=NULL, recurrence_index=5 WHERE id=$1 RETURNING source, recurrence_id, recurrence_index, status",
    [made.bill_id]), [{ source: "recurring", recurrence_id: t.id, recurrence_index: 0, status: "open" }]);
  assert.deepEqual(await f.as(editor, "UPDATE bills SET source='expense' WHERE id=$1 RETURNING source", [made.bill_id]), [{ source: "recurring" }]);
  // Its template's counters, set by the server, can't be wound back by a manager either.
  await f.as(owner, "UPDATE bill_recurrences SET next_index=0, last_bill_id=NULL WHERE id=$1", [t.id]);
  assert.deepEqual(await f.admin("SELECT next_index, last_bill_id FROM bill_recurrences WHERE id=$1", [t.id]), [{ next_index: 1, last_bill_id: made.bill_id }]);
  // The marker that lets the RPC write them is the transaction's own and the RPC clears it.
  assert.equal((await f.admin("SELECT current_setting('clearlist.recurrence', true) AS v"))[0].v, "");
}));

test("anchor dates beyond a year are refused", () => f.tx(async () => {
  const outOfRange = refused("Choose a first date within a year");
  for (const days of [-63, 367, 4000]) await assert.rejects(create(owner, { anchor_date: await f.day(days) }), outOfRange, String(days));
  for (const days of [-62, 0, 366]) assert.ok(await create(owner, { anchor_date: await f.day(days) }), String(days));
  const t = await create(owner, {});
  await assert.rejects(f.as(owner, "UPDATE bill_recurrences SET anchor_date=$2 WHERE id=$1", [t.id, await f.day(-100)]), outOfRange);
  // An anchor long past (a template made a year ago) doesn't stop other edits.
  await f.raw("UPDATE bill_recurrences SET anchor_date='2025-01-31' WHERE id=$1", [t.id]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET name='Old rent' WHERE id=$1 RETURNING name", [t.id]), [{ name: "Old rent" }]);
  // The table's own range holds for everyone.
  await assert.rejects(f.insert("service", "bill_recurrences", await template({ anchor_date: "1999-12-31" })), f.refusal("23514", /bill_recurrences_anchor_range/));
}));

test("20 templates per list", () => f.tx(async () => {
  for (let i = 0; i < 20; i++) await create(i % 2 ? editor : owner, {});
  const tooMany = refused("A list can have at most 20 recurring bills");
  await assert.rejects(create(owner, {}), tooMany);
  await assert.rejects(create(editor, {}), tooMany);
  // Another list's don't count; a deleted one frees its place.
  assert.ok(await create(other, { list_id: XL, payer_user_id: other, shares: [{ user_id: other, weight: 1, parts: UNIT }] }));
  const first = (await f.admin("SELECT id FROM bill_recurrences WHERE list_id=$1 ORDER BY id LIMIT 1", [L]))[0].id;
  await f.as(owner, "UPDATE bill_recurrences SET deleted_at=now() WHERE id=$1", [first]);
  assert.ok(await create(owner, {}));
  await assert.rejects(create(owner, {}), tooMany);
  // A deleted one never comes back (the update policy needs it live); an edit of a live one is never counted, and a
  // retried insert of the 20th (a lost reply) is ignored, not refused.
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET deleted_at=NULL WHERE id=$1 RETURNING id", [first]), []);
  assert.equal((await f.as(owner, "UPDATE bill_recurrences SET name='Rent 2' WHERE list_id=$1 AND deleted_at IS NULL RETURNING id", [L])).length, 20);
  const last = (await f.admin("SELECT * FROM bill_recurrences WHERE list_id=$1 AND deleted_at IS NULL ORDER BY id DESC LIMIT 1", [L]))[0];
  const retry = { id: last.id, list_id: L, name: "Rent", currency: "GBP", amount_minor: 120000, repeats: "monthly", anchor_date: last.anchor_date, payer_user_id: owner, shares: last.shares };
  assert.deepEqual(await f.insert(owner, "bill_recurrences", retry, "ON CONFLICT (id) DO NOTHING"), []);
}));

test("the 20 are counted per tree, a trip and its stops together, under one lock per tree (review N7)", () => f.tx(async () => {
  const mine = list => ({ list_id: list, payer_user_id: owner, shares: [{ user_id: owner, weight: 1, parts: UNIT }] });
  // A trip with 50 lists could hold 1,000: now its root and stops share 20.
  for (const list of [R, S1, S2, T1]) for (let k = 0; k < 5; k++) assert.ok(await create(owner, mine(list)), `${list} ${k}`);
  const tooMany = refused("A list can have at most 20 recurring bills");
  for (const list of [R, S1, S2, T1]) await assert.rejects(create(owner, mine(list)), tooMany, list);
  // Another tree's (Xavi's trip), and a deleted one in this tree, don't count.
  assert.ok(await create(other, { list_id: XS, payer_user_id: other, shares: [{ user_id: other, weight: 1, parts: UNIT }] }));
  await f.as(owner, "UPDATE bill_recurrences SET deleted_at=now() WHERE id = (SELECT id FROM bill_recurrences WHERE list_id=$1 ORDER BY id LIMIT 1)", [T1]);
  assert.ok(await create(owner, mine(S2)));
  // The guard takes the tree's lock before it counts (two at once can't make 21; PGlite has one connection, so the body is read).
  const body = (await f.admin("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_recurrences_guard()'::regprocedure"))[0].prosrc;
  const lock = body.indexOf("PERFORM pg_advisory_xact_lock(hashtextextended('bill_recurrences:' || v_root::text, 0));");
  const count = body.indexOf("RAISE EXCEPTION 'A list can have at most 20 recurring bills'");
  assert.ok(lock > 0 && count > lock, "the lock comes before the count");
  assert.match(body.slice(0, lock), /SELECT COALESCE\(l\.root_list_id, l\.id\) INTO v_root FROM public\.grocery_lists l WHERE l\.id = NEW\.list_id;\s*$/);
}));

test("a payer released by account deletion pauses the template", () => f.tx(async () => {
  // Pat (her account being deleted) pays one template, shares another, and made a third (written as the service role).
  const paidByPat = await create(owner, { payer_user_id: pending, shares: [{ user_id: owner, weight: 1, parts: UNIT }] });
  const sharedByPat = await create(owner, { shares: [{ user_id: pending, weight: 1, parts: UNIT / 2 }, { user_id: owner, weight: 1, parts: UNIT / 2 }] });
  const madeByPat = (await f.insert("service", "bill_recurrences", { ...await template({}), created_by: pending, last_modified_by: pending }))[0];
  assert.equal(madeByPat.created_by, pending);
  await f.service("SELECT clearlist_release_bills($1)", [pending]);
  const rows = Object.fromEntries((await f.admin("SELECT id, payer_user_id, paused, shares, created_by, last_modified_by FROM bill_recurrences")).map(r => [r.id, r]));
  assert.deepEqual([rows[paidByPat.id].payer_user_id, rows[paidByPat.id].paused], [null, true]);
  assert.deepEqual([rows[sharedByPat.id].shares, rows[sharedByPat.id].paused], [[{ user_id: owner, weight: 1, parts: UNIT / 2 }], true]);
  assert.deepEqual([rows[madeByPat.id].created_by, rows[madeByPat.id].last_modified_by, rows[madeByPat.id].paused], [null, null, false]);
  // Nothing names her any more. Retried, the release changes nothing.
  assert.deepEqual(await f.admin("SELECT count(*)::int AS n FROM bill_recurrences WHERE payer_user_id=$1 OR created_by=$1 OR last_modified_by=$1 OR shares::text LIKE '%' || $1 || '%'", [pending]), [{ n: 0 }]);
  await f.service("SELECT clearlist_release_bills($1)", [pending]);
  // A manager resumes them only with a payer, and with the parts adding up again.
  await assert.rejects(f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1", [paidByPat.id]), refused("Choose who pays it"));
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false, payer_user_id=$2 WHERE id=$1 RETURNING paused", [paidByPat.id, owner]), [{ paused: false }]);
  await assert.rejects(f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1", [sharedByPat.id]), refused("The shares must add up to the whole bill"));
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false, shares=$2 WHERE id=$1 RETURNING paused", [sharedByPat.id,
    JSON.stringify([{ user_id: owner, weight: 1, parts: UNIT }])]), [{ paused: false }]);
  // The Auth delete alone (an older delete-account) clears the payer through the foreign key, and that pauses it too.
  const paidByEvan = await create(owner, { payer_user_id: editor2 });
  await f.admin("DELETE FROM auth.users WHERE id=$1", [editor2]);
  assert.deepEqual(await f.admin("SELECT payer_user_id, paused FROM bill_recurrences WHERE id=$1", [paidByEvan.id]), [{ payer_user_id: null, paused: true }]);
}));
