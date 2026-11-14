import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, BC, billFixture, editor, editor2, id, L, lC, lS, lX, lXS, other, owner, pasta, payer, pE, pending, peroni, pEv, pG, pO, pP,
  pPat, pSO, pV, pX, pXS, R, S1, SB, stranger, T1, U, viewer, XB, XL, XSB } from "./bills-fixture.mjs";

// Shared-list bills (20261107160000): who reaches what (design §1.4). Every
// check goes through clearlist_bill_list_role, which reads M5's
// clearlist_list_role, so a stop's bills follow the trip's root.

const TABLES = ["bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"];
// Claims have no id column: they're keyed (line, participant).
const key = table => table === "bill_claims" ? "line_id || ':' || participant_id" : "id";
const ACTORS = [["owner", owner], ["creator", editor], ["payer", payer], ["editor", editor2], ["viewer", viewer],
  ["stranger", stranger], ["other owner", other], ["pending", pending], ["anon", null]];
const PLACE = { [owner]: pO, [editor]: pE, [payer]: pP, [editor2]: pEv, [viewer]: pV, [pending]: pPat };

/** Seeds one claim and one settlement on L, and Xavi's claim on his own bill and a settlement with its guest. */
async function seeded() {
  const f = await billFixture();
  // A settlement's guest must be on a bill of the list since 20261107170000, so Xavi's bill gets one.
  await f.db.exec(`INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ('${peroni}','${pV}',${U}),('${lX}','${pX}',${U}),
      ('${lS}','${pSO}',${U}),('${lXS}','${pXS}',${U});
    INSERT INTO bill_participants(id,bill_id,name) VALUES ('${id(102)}','${XB}','Someone');
    INSERT INTO bill_settlements(id,list_id,bill_id,from_user_id,to_user_id,to_guest,amount_minor,currency) VALUES
      ('${id(100)}','${L}','${B}','${viewer}','${payer}',NULL,550,'GBP'),('${id(101)}','${XL}',NULL,'${other}',NULL,'Someone',1,'EUR');`);
  return f;
}
const rows = async (f, uid, table, where = "true", params = []) =>
  (await f.as(uid, `SELECT ${key(table)} AS id FROM ${table} WHERE ${where}`, params)).map(r => r.id).sort();

test("members read every bill row of their list; strangers, other owners, accounts being deleted and anon read nothing", async () => {
  const f = await seeded();
  try {
    const onL = { bills: [B, B2, BC], bill_lines: [peroni, pasta, id(92), lC], bill_participants: [pO, pE, pP, pEv, pV, pPat, pG, id(94), id(95), id(96)],
      bill_claims: [`${peroni}:${pV}`], bill_settlements: [id(100)] };
    for (const uid of [owner, editor, payer, editor2, viewer]) {
      for (const table of TABLES) assert.deepEqual(await rows(f, uid, table, "list_id=$1", [L]), [...onL[table]].sort(), `${uid} ${table}`);
    }
    // Xavi reads only his own list's rows; Sam and Pat (mid-deletion) nothing at all on L.
    for (const uid of [stranger, other, pending]) {
      for (const table of TABLES) assert.deepEqual(await rows(f, uid, table, "list_id=$1", [L]), [], `${uid} ${table}`);
    }
    assert.deepEqual(await rows(f, other, "bills"), [XB, XSB].sort());
    assert.deepEqual(await rows(f, other, "bill_claims"), [`${lX}:${pX}`, `${lXS}:${pXS}`].sort());
    for (const table of TABLES) assert.deepEqual(await rows(f, stranger, table), [], table);
    for (const table of TABLES) assert.deepEqual(await rows(f, pending, table), [], table);
    // Anon has no privilege on the tables at all.
    for (const table of TABLES) await assert.rejects(f.as(null, `SELECT 1 FROM ${table}`), f.refusal("42501", /permission denied for table/), table);
  } finally { await f.db.close(); }
});

// One attempt per action, each rolled back so every actor meets the same rows.
// "ok": the insert passed or the update matched its row; "none": RLS hid the
// row from the update; "error:<SQLSTATE>": refused.
const ACTIONS = {
  "create bill": () => ["INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP') ON CONFLICT (id) DO NOTHING", [id(500), L]],
  "edit bill": () => ["UPDATE bills SET merchant='Edited' WHERE id=$1 RETURNING id", [B]],
  "add line": () => ["INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'Naan',300) ON CONFLICT (id) DO NOTHING", [id(501), B]],
  "edit line": () => ["UPDATE bill_lines SET name='Penne' WHERE id=$1 RETURNING id", [pasta]],
  "add guest": () => ["INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Hana') ON CONFLICT (id) DO NOTHING", [id(502), B]],
  "remove person": () => ["UPDATE bill_participants SET deleted_at=now() WHERE id=$1 RETURNING id", [pG]],
  "own claim": uid => PLACE[uid] && [CLAIM, [peroni, PLACE[uid], U]],
  "claim for a guest": () => [CLAIM, [pasta, pG, U]],
  "claim for a member": uid => [CLAIM, [pasta, uid === editor2 ? pV : pEv, U / 2]],
  "join": uid => ["INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3) ON CONFLICT (id) DO NOTHING", [id(503), B2, uid ?? owner]],
  "close": () => ["UPDATE bills SET status='closed' WHERE id=$1 RETURNING id", [B]],
  "reopen": () => ["UPDATE bills SET status='open' WHERE id=$1 RETURNING id", [BC]],
  "delete": () => ["UPDATE bills SET deleted_at=now() WHERE id=$1 RETURNING id", [B]],
};
const CLAIM = `INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$3)
  ON CONFLICT (line_id,participant_id) DO UPDATE SET line_id=EXCLUDED.line_id, participant_id=EXCLUDED.participant_id, parts=EXCLUDED.parts`;
const ok = "ok", none = "none", refused = "error:42501";
const manager = Object.fromEntries(Object.keys(ACTIONS).map(a => [a, ok]));
const member = { ...Object.fromEntries(Object.keys(ACTIONS).map(a => [a, a.startsWith("add") || a.startsWith("claim") ? refused : none])),
  "create bill": ok, "own claim": ok, "join": ok };
const outsider = { ...Object.fromEntries(Object.keys(ACTIONS).map(a => [a, a === "create bill" || a.startsWith("add") || a.includes("claim") || a === "join" ? refused : none])) };
// Design §1.4, row by row.
const MATRIX = {
  owner: manager, creator: manager, payer: manager,
  editor: member,
  viewer: { ...member, "create bill": refused },
  stranger: { ...outsider, "own claim": "–" }, "other owner": { ...outsider, "own claim": "–" }, pending: outsider,
  anon: { ...Object.fromEntries(Object.keys(ACTIONS).map(a => [a, refused])), "own claim": "–" },
};

test("the access matrix: managers run a bill, members join and claim for themselves, owners and editors create", async () => {
  const f = await billFixture();
  try {
    const seen = {};
    for (const [name, uid] of ACTORS) {
      await f.asUser(uid, uid === null ? "anon" : "authenticated");
      seen[name] = {};
      for (const [action, make] of Object.entries(ACTIONS)) {
        const attempt = make(uid);
        if (!attempt) { seen[name][action] = "–"; continue; }
        await f.db.exec("BEGIN");
        try {
          const { rows, affectedRows } = await f.db.query(...attempt);
          seen[name][action] = attempt[0].startsWith("UPDATE") ? (rows.length === 1 ? ok : none) : (affectedRows === 1 ? ok : `inserted ${affectedRows}`);
        } catch (e) { seen[name][action] = `error:${e.code}`; } finally { await f.db.exec("ROLLBACK"); }
      }
      await f.admin();
    }
    for (const [name] of ACTORS) assert.deepEqual(seen[name], MATRIX[name], name);
  } finally { await f.db.close(); }
});

test("a bill's creator is the caller, whatever is sent, and the insert policy sees the stamped value; retries change nothing", async () => {
  const f = await billFixture();
  try {
    // Sent without created_by (as the apps do), and with someone else's.
    await f.as(editor2, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP') ON CONFLICT (id) DO NOTHING", [id(510), L]);
    await f.as(editor2, "INSERT INTO bills(id,list_id,currency,created_by) VALUES ($1,$2,'GBP',$3) ON CONFLICT (id) DO NOTHING", [id(511), L, owner]);
    for (const bill of [id(510), id(511)]) assert.equal((await f.row("bills", bill, "created_by")).created_by, editor2, bill);
    // Evan now manages his bills (creator) but not Eddie's.
    assert.deepEqual(await f.as(editor2, "UPDATE bills SET merchant='Mine' WHERE id=$1 RETURNING id", [id(511)]), [{ id: id(511) }]);
    // A retried insert after a lost reply does nothing, and never overwrites.
    await f.as(editor2, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,'EUR','Retry') ON CONFLICT (id) DO NOTHING", [id(511), L]);
    assert.deepEqual(await f.row("bills", id(511), "currency, merchant"), { currency: "GBP", merchant: "Mine" });
    // Another person's id isn't taken over either.
    await f.as(editor2, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,'GBP','Hijack') ON CONFLICT (id) DO NOTHING", [B, L]);
    assert.deepEqual(await f.row("bills", B, "created_by, merchant"), { created_by: editor, merchant: "Dishoom" });
    // A bill on another list is refused, as is one on a list that doesn't exist.
    for (const list of [XL, id(999)]) {
      await assert.rejects(f.as(editor2, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(512), list]), f.refusal("42501"), list);
    }
  } finally { await f.db.close(); }
});

test("bills on a trip's stop are reached with the role on the trip's root", async () => {
  const f = await billFixture();
  try {
    await f.db.query("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(520), SB, viewer]);
    // Every member of the root reads the sub-stop's bill; nobody else does.
    for (const uid of [owner, editor, payer, viewer]) {
      assert.deepEqual(await rows(f, uid, "bills", "list_id=$1", [T1]), [SB], uid);
      assert.deepEqual(await rows(f, uid, "bill_lines", "list_id=$1", [T1]), [lS], uid);
    }
    for (const uid of [stranger, other, pending]) assert.deepEqual(await rows(f, uid, "bills", "list_id=$1", [T1]), [], uid);
    // Editors of the root create bills on stops; viewers don't.
    await f.as(editor, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'EUR')", [id(521), S1]);
    await assert.rejects(f.as(viewer, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'EUR')", [id(522), S1]), f.refusal("42501"));
    // A viewer of the root joins and claims for herself; only Olive (owner of the tree, creator) claims for others.
    await f.as(viewer, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(523), id(521), viewer]);
    await f.claim(viewer, lS, id(520), U);
    assert.equal(await f.parts(lS, id(520)), U);
    await assert.rejects(f.claim(editor, lS, id(520), 2 * U), f.refusal("42501"));
    await f.claim(owner, lS, id(520), 2 * U);
    assert.equal(await f.parts(lS, id(520)), 2 * U);
    // Members of Olive's trip are nothing on Xavi's stop, and the other way round.
    assert.deepEqual(await rows(f, editor, "bills", "id=$1", [XSB]), []);
    assert.deepEqual(await rows(f, other, "bills", "list_id = ANY($1)", [[R, S1, T1]]), []);
    await assert.rejects(f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(524), XSB, editor]), f.refusal("42501"));
    // Stop Sharing the root cuts every stop's bills off in one statement.
    await f.as(owner, "DELETE FROM list_shares WHERE list_id=$1", [R]);
    for (const uid of [editor, viewer]) {
      for (const table of ["bills", "bill_lines", "bill_participants", "bill_claims"]) {
        assert.deepEqual(await rows(f, uid, table, "list_id = ANY($1)", [[S1, T1]]), [], `${uid} ${table}`);
      }
      await assert.rejects(f.claim(uid, lS, id(520), U), f.refusal("42501"), uid);
    }
    assert.deepEqual(await rows(f, owner, "bills", "list_id = ANY($1)", [[S1, T1]]), [id(521), SB].sort());
  } finally { await f.db.close(); }
});

test("deleted lists hide their bills; leaving a list ends access but keeps the place", async () => {
  const f = await billFixture();
  try {
    await f.claim(editor2, peroni, pEv, U);
    // Olive deletes the dinner list: nobody reads or writes its bills, Olive included, until it's back.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [L]);
    for (const uid of [owner, editor, viewer]) {
      for (const table of TABLES) assert.deepEqual(await rows(f, uid, table, "list_id=$1", [L]), [], `${uid} ${table}`);
      assert.deepEqual(await f.as(uid, "UPDATE bills SET merchant='x' WHERE id=$1 RETURNING id", [B]), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(530), L]), f.refusal("42501"), uid);
      await assert.rejects(f.claim(uid, pasta, PLACE[uid], U), f.refusal("42501"), uid);
    }
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [L]);
    assert.deepEqual(await rows(f, viewer, "bills", "list_id=$1", [L]), [B, B2, BC].sort());
    // Deleting the trip deletes its stops: their bills are hidden too, and stay hidden under a deleted trip.
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [R]);
    assert.deepEqual(await rows(f, editor, "bills", "id=$1", [SB]), []);
    await f.as(owner, "UPDATE grocery_lists SET deleted_at=NULL WHERE id=$1", [T1]);
    assert.equal((await f.row("grocery_lists", T1, "deleted_at")).deleted_at, null);
    assert.deepEqual(await rows(f, owner, "bills", "id=$1", [SB]), []);
    assert.deepEqual(await rows(f, editor, "bills", "id=$1", [SB]), []);

    // Evan leaves the dinner list: he reads and writes nothing, his place and claim stay and still count.
    await f.as(editor2, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
    for (const table of TABLES) assert.deepEqual(await rows(f, editor2, table), [], table);
    await assert.rejects(f.claim(editor2, peroni, pEv, 2 * U), f.refusal("42501"));
    assert.deepEqual(await f.row("bill_participants", pEv, "user_id, kind, name, deleted_at"), { user_id: editor2, kind: "member", name: "Evan", deleted_at: null });
    await f.claim(editor, peroni, pE, 2 * U);
    await assert.rejects(f.claim(viewer, peroni, pV, 1), f.refusal("23514", "Someone already claimed the rest of this line"));
    // A manager can still claim for his place; he can't be added again while he's off the list.
    await f.claim(owner, peroni, pEv, 0);
    await assert.rejects(f.as(owner, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(531), B2, editor2]),
      f.refusal("23514", "Only members of the list can be on its bills"));
    // A creator manages while he's on the list, in any role, and not once he's off it.
    await f.as(editor, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor]);
    await f.db.query("INSERT INTO list_shares(list_id,user_id,role) VALUES ($1,$2,'viewer')", [L, editor]);
    assert.deepEqual(await f.as(editor, "UPDATE bills SET merchant='Back' WHERE id=$1 RETURNING id", [B]), [{ id: B }]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor]);
    assert.deepEqual(await f.as(editor, "UPDATE bills SET merchant='Gone' WHERE id=$1 RETURNING id", [B]), []);
    // Off the list he manages nothing, whoever asks (the policies and the guards need the role too).
    assert.deepEqual(await f.as(editor, "SELECT clearlist_manages_bill($1) AS m, clearlist_edits_bill($1) AS e", [B]), [{ m: false, e: false }]);
    assert.deepEqual(await f.service("SELECT clearlist_bill_manager($1,$2) AS m", [B, editor]), [{ m: false }]);
    await assert.rejects(f.as(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',1)", [id(532), B]), f.refusal("42501"));
    assert.equal((await f.row("bills", B, "merchant")).merchant, "Back");
  } finally { await f.db.close(); }
});

test("the guards' refusals tell someone off the list nothing: totals, claims, people and memberships stay hidden", async () => {
  const f = await billFixture();
  try {
    await f.claim(owner, pasta, pG, U);
    const hidden = f.refusal("42501", "Not a member of this list");
    for (const uid of [stranger, other, pending]) {
      // Each would otherwise be refused for what it reveals ("too large", "too many", "already claimed", "is a member").
      await assert.rejects(f.as(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',1000000000)", [id(540), B]), hidden, uid);
      await assert.rejects(f.as(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',1)", [id(540), B]), hidden, uid);
      await assert.rejects(f.claim(uid, pasta, pV, 1), hidden, uid);
      await assert.rejects(f.claim(uid, pasta, pX, 1), hidden, uid);
      await assert.rejects(f.as(uid, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'x')", [id(541), B]), hidden, uid);
      await assert.rejects(f.as(uid, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(541), B, uid]), hidden, uid);
      for (const party of [editor, stranger]) {
        await assert.rejects(f.as(uid, "INSERT INTO bill_settlements(id,list_id,from_user_id,to_guest,amount_minor,currency) VALUES ($1,$2,$3,'x',1,'GBP')",
          [id(542), L, party]), hidden, `${uid} ${party}`);
      }
      // And ids that don't exist answer the same.
      await assert.rejects(f.as(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',1)", [id(540), id(999)]), hidden, uid);
      await assert.rejects(f.claim(uid, id(999), pV, 1), hidden, uid);
    }
  } finally { await f.db.close(); }
});

test("a viewer whose place pays the bill manages it, until the payer changes", async () => {
  const f = await billFixture();
  try {
    // Design §1.1 and §1.4: managers are the creator, the member who paid and the list's owner, the first two in
    // any role. Vera is a viewer; Eddie (the creator) makes her place the payer.
    await f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pV, B]);
    assert.deepEqual(await f.as(viewer, "SELECT clearlist_manages_bill($1) AS m, clearlist_edits_bill($1) AS e", [B]), [{ m: true, e: true }]);
    // She edits the bill and its lines and people, claims for a guest, closes and reopens it.
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET tip_minor=300 WHERE id=$1 RETURNING id", [B]), [{ id: B }]);
    await f.as(viewer, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'Naan',350)", [id(560), B]);
    await f.as(viewer, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Hana')", [id(561), B]);
    await f.claim(viewer, pasta, pG, U);
    assert.equal(await f.parts(pasta, pG), U);
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET status='closed' WHERE id=$1 RETURNING closed_by", [B]), [{ closed_by: viewer }]);
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET status='open' WHERE id=$1 RETURNING status", [B]), [{ status: "open" }]);
    // She still can't create a bill: that's owners and editors.
    await assert.rejects(f.as(viewer, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(562), L]), f.refusal("42501"));
    // Once someone else pays, she's a member like any other.
    await f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pE, B]);
    assert.deepEqual(await f.as(viewer, "SELECT clearlist_manages_bill($1) AS m", [B]), [{ m: false }]);
    await assert.rejects(f.claim(viewer, pasta, pG, 0), f.refusal("42501"));
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET tip_minor=0 WHERE id=$1 RETURNING id", [B]), []);
    // Paying again, she may delete it.
    await f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pV, B]);
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET deleted_at=now() WHERE id=$1 RETURNING id", [B]), [{ id: B }]);
  } finally { await f.db.close(); }
});

test("a member who may not make a change is refused before any row lock is taken", async () => {
  const f = await billFixture();
  try {
    const xmax = async (table, rowId) => (await f.db.query(`SELECT xmax::text AS x FROM ${table} WHERE id=$1`, [rowId])).rows[0].x;
    // Runs one write as [uid] in a savepoint and says how it was refused and whether it locked [table]'s row
    // [rowId]: a lock the refused statement took stays visible as the row's xmax (the aborted savepoint's id).
    const attempt = async (uid, sql, params, table, rowId) => {
      await f.db.exec("BEGIN");
      try {
        const before = await xmax(table, rowId);
        await f.db.exec("SAVEPOINT attempt");
        await f.asUser(uid, "authenticated");
        let error = "none";
        try { await f.db.query(sql, params); } catch (e) { error = `${e.code} ${e.message}`; }
        await f.db.exec("ROLLBACK TO SAVEPOINT attempt");
        await f.admin();
        return { error, locked: (await xmax(table, rowId)) !== before };
      } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
    };
    const line = (uid, total = 1) => attempt(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',$3)", [id(550), B, total], "bills", B);
    const claim = (uid, place, parts = 1) => attempt(uid, CLAIM, [pasta, place, parts], "bill_lines", pasta);
    // A viewer or an editor who doesn't manage the bill: a line, or a claim for a guest or another member.
    for (const uid of [viewer, editor2]) {
      assert.deepEqual(await line(uid), { error: "42501 Only the bill's managers change its lines", locked: false }, uid);
      for (const place of [pG, pE]) {
        assert.deepEqual(await claim(uid, place), { error: "42501 Only the bill's managers claim for someone else", locked: false }, `${uid} ${place}`);
      }
    }
    // Someone off the list is still refused first, before anything is read or locked.
    assert.deepEqual(await line(stranger), { error: "42501 Not a member of this list", locked: false });
    assert.deepEqual(await claim(stranger, pG), { error: "42501 Not a member of this list", locked: false });
    // The control: a manager's write refused after its checks did lock the bill, or the line.
    assert.deepEqual(await line(editor, 1000000000), { error: "23514 The bill is too large to split", locked: true });
    assert.deepEqual(await claim(owner, pG, 2 * U), { error: "23514 Someone already claimed the rest of this line", locked: true });
    // And a member's own claim goes ahead (it locks the line, then the bill FOR SHARE).
    assert.deepEqual(await claim(viewer, pV), { error: "none", locked: true });
  } finally { await f.db.close(); }
});

test("the apps' availability probe is one primary-key lookup that finds nothing, for anyone", async () => {
  const f = await billFixture();
  try {
    await f.db.exec(`INSERT INTO bills(id,list_id,currency) SELECT gen_random_uuid(), '${L}', 'GBP' FROM generate_series(1, 2000)`);
    await f.db.exec("ANALYZE bills");
    // GET /rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000 (API_CONTRACT §4.2): [] whether the
    // caller sees bills or none, and the member-read policy is judged only on the row the index finds (none).
    const probe = "SELECT id FROM bills WHERE id = '00000000-0000-0000-0000-000000000000'";
    for (const uid of [viewer, stranger]) {
      assert.deepEqual(await f.as(uid, probe), [], uid);
      const plan = (await f.as(uid, `EXPLAIN ${probe}`)).map(r => r["QUERY PLAN"]).join("\n");
      assert.match(plan, /Index (Only )?Scan using bills_pkey on bills/, plan);
      assert.doesNotMatch(plan, /Seq Scan/, plan);
    }
    // The old probe (select=id&limit=1) walked the table, calling the policy's helpers on every row, for someone who sees none.
    assert.match((await f.as(stranger, "EXPLAIN SELECT id FROM bills LIMIT 1")).map(r => r["QUERY PLAN"]).join("\n"), /Seq Scan on bills/);
  } finally { await f.db.close(); }
});

test("bill helpers answer only for the caller; the internal ones and the RPCs are refused to clients", async () => {
  const f = await seeded();
  try {
    const ask = async (uid, sql, params) => (await f.as(uid, sql, params))[0].r;
    const roles = { [owner]: "owner", [editor]: "editor", [payer]: "editor", [editor2]: "editor", [viewer]: "viewer",
      [stranger]: null, [other]: null, [pending]: "editor" };
    for (const [uid, role] of Object.entries(roles)) {
      assert.equal(await ask(uid, "SELECT clearlist_bill_role($1) AS r", [L]), role, uid);
      assert.equal(await ask(uid, "SELECT clearlist_manages_bill($1) AS r", [B]), [owner, editor, payer].includes(uid), uid);
      assert.equal(await ask(uid, "SELECT clearlist_edits_bill($1) AS r", [B]), [owner, editor, payer].includes(uid), uid);
      assert.equal(await ask(uid, "SELECT clearlist_edits_bill($1) AS r", [BC]), false, uid);
      assert.equal(await ask(uid, "SELECT clearlist_can_join_bill($1) AS r", [B2]), role !== null, uid);
      assert.equal(await ask(uid, "SELECT clearlist_can_claim($1) AS r", [pG]), [owner, editor, payer].includes(uid), uid);
    }
    assert.equal(await ask(viewer, "SELECT clearlist_can_claim($1) AS r", [pV]), true);
    assert.equal(await ask(viewer, "SELECT clearlist_can_claim($1) AS r", [pE]), false);
    // The trip's stop answers with the root role.
    assert.equal(await ask(viewer, "SELECT clearlist_bill_role($1) AS r", [T1]), "viewer");
    assert.equal(await ask(owner, "SELECT clearlist_manages_bill($1) AS r", [SB]), true);
    // No existence oracle: ids that don't exist answer like ones the caller isn't on.
    for (const uid of [owner, stranger]) {
      assert.equal(await ask(uid, "SELECT clearlist_bill_role($1) AS r", [id(999)]), null);
      for (const fn of ["clearlist_manages_bill", "clearlist_edits_bill", "clearlist_can_join_bill", "clearlist_can_claim"]) {
        assert.equal(await ask(uid, `SELECT ${fn}($1) AS r`, [id(999)]), false, fn);
      }
    }
    assert.equal(await ask(stranger, "SELECT clearlist_bill_role($1) AS r", [L]), null);
    // Nobody can ask about someone else.
    for (const uid of [owner, stranger]) {
      await assert.rejects(f.as(uid, "SELECT clearlist_bill_list_role($1,$2)", [L, editor]), f.refusal("42501", /permission denied for function/));
      await assert.rejects(f.as(uid, "SELECT clearlist_bill_manager($1,$2)", [B, editor]), f.refusal("42501", /permission denied for function/));
      await assert.rejects(f.as(uid, "SELECT clearlist_release_bills($1)", [uid]), f.refusal("42501", /permission denied for function/));
      await assert.rejects(f.as(uid, "SELECT clearlist_prepare_bill_notification($1,$2,$3)", [L, B, editor]), f.refusal("42501", /permission denied for function/));
    }
    await assert.rejects(f.as(null, "SELECT clearlist_bill_role($1)", [L]), f.refusal("42501", /permission denied for function/));
    // The service role (definer code's callers) reads anyone's.
    assert.deepEqual(await f.service("SELECT clearlist_bill_list_role($1,$2) AS e, clearlist_bill_list_role($3,$4) AS v, clearlist_bill_manager($5,$6) AS m, clearlist_bill_manager($5,$4) AS n",
      [L, editor, T1, viewer, B, payer]), [{ e: "editor", v: "viewer", m: true, n: false }]);
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    const caller = ["authenticated", "service_role"], service = ["service_role"];
    for (const [fn, allowed] of [
      ["clearlist_bill_role(uuid)", caller], ["clearlist_manages_bill(uuid)", caller], ["clearlist_edits_bill(uuid)", caller],
      ["clearlist_can_join_bill(uuid)", caller], ["clearlist_can_claim(uuid)", caller],
      ["clearlist_bill_list_role(uuid,uuid)", service], ["clearlist_bill_manager(uuid,uuid)", service],
      ["clearlist_prepare_bill_notification(uuid,uuid,uuid)", service], ["clearlist_release_bills(uuid)", service],
      ...TABLES.map(t => [`${t}_guard()`, service]),
    ]) {
      for (const r of ["anon", "authenticated", "service_role"]) assert.equal(await may(r, `public.${fn}`), allowed.includes(r), `${r} ${fn}`);
    }
  } finally { await f.db.close(); }
});

test("every bill policy goes through clearlist_bill_list_role, and clients can't probe it", async () => {
  const f = await billFixture();
  try {
    const policies = (await f.db.query(`SELECT tablename, policyname, permissive, roles::text[] AS roles, cmd, qual, with_check FROM pg_policies
      WHERE schemaname='public' AND tablename = ANY($1) ORDER BY tablename, policyname`, [TABLES])).rows;
    assert.deepEqual(policies.map(p => `${p.tablename}: ${p.policyname} (${p.cmd})`), [
      "bill_claims: bill_claims: claimer or manager insert (INSERT)", "bill_claims: bill_claims: claimer or manager update (UPDATE)",
      "bill_claims: bill_claims: member read (SELECT)", "bill_claims: clearlist: active account (ALL)",
      "bill_lines: bill_lines: manager insert (INSERT)", "bill_lines: bill_lines: manager update (UPDATE)",
      "bill_lines: bill_lines: member read (SELECT)", "bill_lines: clearlist: active account (ALL)",
      "bill_participants: bill_participants: manager adds, members join (INSERT)", "bill_participants: bill_participants: manager or self update (UPDATE)",
      "bill_participants: bill_participants: member read (SELECT)", "bill_participants: clearlist: active account (ALL)",
      // Replaced by 20261107170000 (a pending one's recorder cancels it; a confirmed one's recipient, confirmer or the owner undoes it).
      "bill_settlements: bill_settlements: cancel, undo or restore (UPDATE)",
      "bill_settlements: bill_settlements: member read (SELECT)", "bill_settlements: bill_settlements: party or owner record (INSERT)",
      "bill_settlements: clearlist: active account (ALL)",
      "bills: bills: manager update (UPDATE)", "bills: bills: member read (SELECT)", "bills: bills: owner or editor create (INSERT)",
      "bills: clearlist: active account (ALL)",
    ]);
    const helper = /(public\.)?(clearlist_bill_role|clearlist_manages_bill|clearlist_edits_bill|clearlist_can_join_bill|clearlist_can_claim)\(/;
    for (const p of policies) {
      assert.deepEqual(p.roles, ["authenticated"], p.policyname);
      const text = `${p.qual ?? ""} ${p.with_check ?? ""}`;
      if (p.policyname === "clearlist: active account") {
        assert.equal(p.permissive, "RESTRICTIVE");
        assert.match(text, /clearlist_account_active\(\)/);
        continue;
      }
      assert.equal(p.permissive, "PERMISSIVE", p.policyname);
      // Each expression asks a bill helper, and never a membership table or the list helpers directly.
      for (const expr of [p.qual, p.with_check].filter(Boolean)) assert.match(expr, helper, `${p.policyname}: ${expr}`);
      assert.doesNotMatch(text, /list_shares|grocery_lists|is_list_member|is_list_owner|has_list_role|clearlist_tree_role|clearlist_list_role/, p.policyname);
    }
    // Every helper reaches a role only through clearlist_bill_list_role, which delegates to M5's helper.
    const source = async fn => (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = $1::regprocedure", [`public.${fn}`])).rows[0].prosrc;
    assert.match(await source("clearlist_bill_list_role(uuid,uuid)"), /public\.clearlist_list_role\(p_list, p_user\)/);
    assert.doesNotMatch(await source("clearlist_bill_list_role(uuid,uuid)"), /list_shares/);
    for (const fn of ["clearlist_bill_role(uuid)", "clearlist_bill_manager(uuid,uuid)", "clearlist_can_join_bill(uuid)", "clearlist_can_claim(uuid)",
      "clearlist_prepare_bill_notification(uuid,uuid,uuid)", "bill_participants_guard()", "bill_settlements_guard()"]) {
      const body = await source(fn);
      assert.match(body, /public\.clearlist_bill_list_role\(/, fn);
      assert.doesNotMatch(body, /FROM public\.list_shares s\s+WHERE s\.list_id = (p_list|v_list|NEW\.list_id) AND s\.user_id = p_/, fn);
    }
    for (const fn of ["clearlist_manages_bill(uuid)", "clearlist_edits_bill(uuid)"]) assert.match(await source(fn), /public\.clearlist_bill_manager\(/, fn);
    // Clients write through INSERT and UPDATE only: no DELETE, TRUNCATE, TRIGGER or REFERENCES, and anon nothing.
    const privileges = (await f.db.query(`SELECT t.t AS tbl, r.role, p.priv FROM unnest($1::text[]) t(t)
      CROSS JOIN (VALUES ('anon'), ('authenticated'), ('service_role')) r(role)
      CROSS JOIN (VALUES ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE'), ('REFERENCES'), ('TRIGGER')) p(priv)
      WHERE has_table_privilege(r.role, 'public.' || t.t, p.priv) ORDER BY 1, 2, 3`, [TABLES])).rows;
    // (The service role keeps the platform's default table privileges, as on every server table.)
    for (const table of TABLES) {
      assert.deepEqual(privileges.filter(p => p.tbl === table && p.role !== "service_role").map(p => `${p.role}:${p.priv}`),
        ["authenticated:INSERT", "authenticated:SELECT", "authenticated:UPDATE"], table);
      for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
        assert.ok(privileges.some(p => p.tbl === table && p.role === "service_role" && p.priv === priv), `${table} ${priv}`);
      }
    }
    // Row security is on for every table.
    assert.deepEqual((await f.db.query("SELECT relname FROM pg_class WHERE relname = ANY($1) AND relrowsecurity ORDER BY relname", [TABLES])).rows.map(r => r.relname),
      [...TABLES].sort());
  } finally { await f.db.close(); }
});
