import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, BC, billFixture, editor, editor2, id, L, l2, lC, lX, other, owner, pasta, payer, pE, pEC, peroni, pEv, pG, pO, pP, pPC,
  pV, pVC, pX, stranger, U, viewer, XB, XL } from "./bills-fixture.mjs";

// Shared-list bills (20261107160000): what the triggers keep true whoever
// writes — claims within each line's quantity, closed bills frozen,
// server-owned columns, the payer, settlements and the bounds.

const CLAIMED = "Someone already claimed the rest of this line";
const tooMuch = f => f.refusal("23514", CLAIMED);

test("a line can't be over-claimed, and its quantity can't drop below its claims", async () => {
  const f = await billFixture();
  try {
    // Peroni: 3 units. Eddie, Vera and Paula each take one: exactly full is fine.
    await f.claim(editor, peroni, pE, U);
    await f.claim(viewer, peroni, pV, U);
    await f.claim(payer, peroni, pP, U);
    // Not one part more, for anyone, by anyone, on insert or by raising an existing claim.
    await assert.rejects(f.claim(owner, peroni, pG, 1), tooMuch(f));
    await assert.rejects(f.claim(owner, peroni, pO, 1), tooMuch(f));
    await assert.rejects(f.claim(viewer, peroni, pV, U + 1), tooMuch(f));
    await assert.rejects(f.as(viewer, "UPDATE bill_claims SET parts=parts+1 WHERE line_id=$1 AND participant_id=$2", [peroni, pV]), tooMuch(f));
    assert.deepEqual(await f.claims(peroni), { [pE]: U, [pV]: U, [pP]: U });
    // Shares are exact parts: Vera gives back half a unit, Olive and Gus take a quarter each.
    await f.claim(viewer, peroni, pV, U / 2);
    await f.claim(owner, peroni, pG, U / 4);
    await f.claim(owner, peroni, pO, U / 4);
    await assert.rejects(f.claim(owner, peroni, pO, U / 4 + 1), tooMuch(f));
    // An unclaim is parts 0 and always passes; the freed parts can be taken.
    await f.claim(payer, peroni, pP, 0);
    await f.claim(editor2, peroni, pEv, U);
    assert.deepEqual(await f.claims(peroni), { [pO]: U / 4, [pE]: U, [pP]: 0, [pEv]: U, [pV]: U / 2, [pG]: U / 4 });
    // The quantity can't drop below what's claimed (3 units), and can once it isn't.
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET quantity=2 WHERE id=$1", [peroni]),
      f.refusal("23514", "More of this line is claimed than its quantity"));
    await f.claim(editor2, peroni, pEv, 0);
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET quantity=2 WHERE id=$1 RETURNING quantity", [peroni]), [{ quantity: 2 }]);
    await assert.rejects(f.claim(editor2, peroni, pEv, 1), tooMuch(f));
    // A place that's removed stops counting: its units are free for others (the maths ignores it too).
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pG]);
    await f.claim(editor2, peroni, pEv, U / 4);
    // Removed places and removed lines take no new claims; a removed line's claims can still be dropped.
    await assert.rejects(f.claim(owner, pasta, pG, 1), f.refusal("42501"));
    await f.claim(owner, pasta, pO, U);
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [pasta]);
    await assert.rejects(f.claim(editor, pasta, pE, 1), f.refusal("23514", "The line was removed"));
    await f.claim(owner, pasta, pO, 0);
    // A claim pairs a line and a place of the same bill.
    await assert.rejects(f.claim(owner, l2, pO, 1), f.refusal("23514", "The claim is for another bill"));
    await assert.rejects(f.claim(other, lX, pO, 1), f.refusal("23514", "The claim is for another bill"));
    await assert.rejects(f.claim(other, lX, id(999), 1), f.refusal("23514", "The claim is for another bill"));
    // The largest claim fits an integer: 999 units.
    await f.as(editor, "UPDATE bill_lines SET quantity=999 WHERE id=$1", [l2]);
    await f.db.query("INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(600), B2, editor]);
    await f.claim(editor, l2, id(600), 999 * U);
    assert.equal(await f.parts(l2, id(600)), 719999280);
    await assert.rejects(f.claim(editor, l2, id(600), 999 * U + 1), f.refusal("23514"));
    await assert.rejects(f.claim(editor, l2, id(600), -1), f.refusal("23514"));
  } finally { await f.db.close(); }
});

test("two people taking the last Peroni: the line lock queues them and the second is refused", async () => {
  const f = await billFixture();
  try {
    await f.claim(editor, peroni, pE, 2 * U);
    // PGlite runs one connection, so the two requests can't truly overlap here
    // (ROLLOUT.md smoke check runs them on two real connections). What's shown:
    // whichever reaches the line second is refused, whoever it is ...
    await f.claim(viewer, peroni, pV, U);
    await assert.rejects(f.claim(payer, peroni, pP, U), tooMuch(f));
    // ... the check sees rows written earlier in the same statement (a manager claiming for two at once) ...
    await f.claim(viewer, peroni, pV, 0);
    await assert.rejects(f.as(owner, `INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ($1,$2,$4),($1,$3,$4)
      ON CONFLICT (line_id,participant_id) DO UPDATE SET parts=EXCLUDED.parts`, [peroni, pV, pP, U]), tooMuch(f));
    assert.deepEqual(await f.claims(peroni), { [pE]: 2 * U, [pV]: 0 });
    // ... and the guard locks the line row (FOR UPDATE, the lock a concurrent line edit or claim waits on)
    // before it adds up the other claims, so a second claimer reads the first one's committed claim.
    const body = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_claims_guard()'::regprocedure")).rows[0].prosrc;
    const lock = body.search(/FROM public\.bill_lines l WHERE l\.id = NEW\.line_id FOR UPDATE;/);
    assert.ok(lock > 0 && lock < body.indexOf("sum(c.parts)"), body);
    // Line edits lock their bill (NO KEY UPDATE: line edits and closes queue, but the foreign-key checks of new
    // places, claims and settlements, KEY SHARE, don't wait), and a returning place locks its lines.
    const lines = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_lines_guard()'::regprocedure")).rows[0].prosrc;
    assert.match(lines, /FROM public\.bills b WHERE b\.id = NEW\.bill_id FOR NO KEY UPDATE;/);
    assert.doesNotMatch(lines, /FOR UPDATE/);
    const people = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_participants_guard()'::regprocedure")).rows[0].prosrc;
    assert.match(people, /ORDER BY c\.line_id FOR UPDATE OF l/);
    assert.doesNotMatch(people, /FROM public\.bills b WHERE[^;]*FOR (UPDATE|SHARE|NO KEY UPDATE)/);
    // Each statement is its own snapshot inside the volatile guard (plpgsql default), so the sum runs after the lock.
    assert.equal((await f.db.query("SELECT provolatile FROM pg_proc WHERE oid = 'public.bill_claims_guard()'::regprocedure")).rows[0].provolatile, "v");
  } finally { await f.db.close(); }
});

test("a place that comes back keeps only what nobody else claimed while it was away", async () => {
  const f = await billFixture();
  try {
    // Vera has 2 Peroni and the Pasta; she leaves the bill (any member may), and Eddie takes 2 Peroni meanwhile.
    await f.claim(viewer, peroni, pV, 2 * U);
    await f.claim(viewer, pasta, pV, U);
    await f.as(viewer, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pV]);
    await f.claim(editor, peroni, pE, 2 * U);
    // A removed line keeps its claims as they were.
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [pasta]);
    // She re-joins: she keeps the 1 Peroni still free, and the line adds up to 3 again.
    assert.deepEqual(await f.as(viewer, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1 RETURNING id", [pV]), [{ id: pV }]);
    assert.deepEqual(await f.claims(peroni), { [pE]: 2 * U, [pV]: U });
    assert.equal((await f.db.query("SELECT last_modified_by FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [peroni, pV])).rows[0].last_modified_by, viewer);
    assert.equal(await f.parts(pasta, pV), U);
    // A manager undoing a removal does the same; nothing is cut when nothing was taken.
    await f.as(owner, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pE]);
    const before = (await f.db.query("SELECT updated_at FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [peroni, pE])).rows[0].updated_at;
    await f.as(owner, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pE]);
    assert.deepEqual(await f.claims(peroni), { [pE]: 2 * U, [pV]: U });
    assert.deepEqual((await f.db.query("SELECT updated_at FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [peroni, pE])).rows[0].updated_at, before);
    // Restoring the line after Vera's cut keeps it within its quantity (the Pasta had no one else).
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1 RETURNING id", [pasta]), [{ id: pasta }]);
    // Removed lines are cut too: Gus takes the Pasta while Vera's removed, the line is removed, Vera returns. She
    // keeps none of it, and the line comes back with Gus's claim alone (the cut used to skip removed lines, so the
    // line couldn't be restored until someone unclaimed).
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pV]);
    await f.claim(owner, pasta, pG, U);
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [pasta]);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pV]);
    assert.deepEqual(await f.claims(pasta), { [pV]: 0, [pG]: U });
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1 RETURNING id", [pasta]), [{ id: pasta }]);
    // A line still can't come back over-claimed: its quantity cut while it was removed (3 Peroni claimed, now 2).
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [peroni]);
    await f.as(editor, "UPDATE bill_lines SET quantity=2 WHERE id=$1", [peroni]);
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [peroni]),
      f.refusal("23514", "More of this line is claimed than its quantity"));
    await f.as(editor, "UPDATE bill_lines SET quantity=3, deleted_at=NULL WHERE id=$1", [peroni]);
    // A member who has left the list can't come back to the bill.
    await f.as(viewer, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pV]);
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, viewer]);
    await assert.rejects(f.as(owner, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pV]),
      f.refusal("23514", "Only members of the list can be on its bills"));
  } finally { await f.db.close(); }
});

test("a returning place is cut on removed lines too, so the line can always come back within its quantity", async () => {
  const f = await billFixture();
  try {
    // Gus has the Pasta (1 unit). A manager removes him and Eddie takes the freed unit; the Pasta is removed, then Gus
    // is restored. He keeps none of it (Eddie's claim stays), and the Pasta comes back holding exactly one unit.
    await f.claim(owner, pasta, pG, U);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pG]);
    await f.claim(editor, pasta, pE, U);
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [pasta]);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pG]);
    assert.deepEqual(await f.claims(pasta), { [pE]: U, [pG]: 0 });
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1 RETURNING id", [pasta]), [{ id: pasta }]);
    const live = async line => Number((await f.db.query(`SELECT COALESCE(sum(c.parts), 0)::bigint AS s FROM bill_claims c
      JOIN bill_participants p ON p.id = c.participant_id AND p.deleted_at IS NULL WHERE c.line_id = $1`, [line])).rows[0].s);
    assert.equal(await live(pasta), U);
    // A removed line nobody else took keeps the place's claim whole.
    await f.claim(viewer, peroni, pV, 2 * U);
    await f.as(viewer, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pV]);
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [peroni]);
    await f.as(viewer, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pV]);
    assert.equal(await f.parts(peroni, pV), 2 * U);
    // The cut locks every line the place has claims on, removed or not (a restore racing the return waits on it).
    const people = (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.bill_participants_guard()'::regprocedure")).rows[0].prosrc;
    const loop = people.match(/FOR v_claim IN[\s\S]*?FOR UPDATE OF l/)[0];
    assert.match(loop, /JOIN public\.bill_lines l ON l\.id = c\.line_id\s/);
    assert.doesNotMatch(loop, /deleted_at/);
  } finally { await f.db.close(); }
});

test("a close or delete that lands while a write waits stops it: lines, claims and places read the bill again", async () => {
  const f = await billFixture();
  try {
    // PGlite has one connection, so a data-modifying CTE stands in for the second session: its close is invisible
    // to the write's RLS check, which judges "open" on the statement's snapshot, exactly as a close that commits
    // while the write waits for its lock is. The guards (volatile) read the bill afresh, as after that lock.
    const closed = f.refusal("42501", "Reopen the bill to change it");
    const race = (bill, sql, params, change = "status='closed'") =>
      f.as(editor, `WITH closing AS (UPDATE bills SET ${change} WHERE id=$1 RETURNING id) ${sql}`, [bill, ...params]);
    // Lines: an insert and an edit (bill_lines_guard reads the status under its bill lock).
    await assert.rejects(race(B, "INSERT INTO bill_lines(id,bill_id,name,total_minor) SELECT $2,$1,'Late dessert',700 FROM closing", [id(800)]), closed);
    await assert.rejects(race(B, "UPDATE bill_lines SET total_minor=1 FROM closing WHERE bill_lines.id=$2", [pasta]), closed);
    // Claims, as the apps upsert them, for oneself or a guest; an unclaim too (bill_claims_guard's FOR SHARE).
    await f.claim(editor, peroni, pE, U);
    for (const [line, place, parts] of [[pasta, pE, U], [pasta, pG, U], [peroni, pE, 0]]) {
      await assert.rejects(race(B, `INSERT INTO bill_claims(line_id,participant_id,parts) SELECT $2,$3,$4 FROM closing
        ON CONFLICT (line_id,participant_id) DO UPDATE SET parts=EXCLUDED.parts`, [line, place, parts]), closed, `${line} ${place} ${parts}`);
    }
    await assert.rejects(race(B, "UPDATE bill_claims SET parts=0 FROM closing WHERE line_id=$2 AND participant_id=$3", [peroni, pE]), closed);
    // Places: joining, a manager adding a guest, removing someone (bill_participants_guard reads the status).
    await assert.rejects(race(B2, "INSERT INTO bill_participants(id,bill_id,user_id) SELECT $2,$1,$3 FROM closing", [id(801), editor]), closed);
    await assert.rejects(race(B, "INSERT INTO bill_participants(id,bill_id,name) SELECT $2,$1,'Hana' FROM closing", [id(802)]), closed);
    await assert.rejects(race(B, "UPDATE bill_participants SET deleted_at=now() FROM closing WHERE bill_participants.id=$2", [pG]), closed);
    // A delete stops them the same way.
    await assert.rejects(race(B, "UPDATE bill_lines SET total_minor=1 FROM closing WHERE bill_lines.id=$2", [pasta], "deleted_at=now()"),
      f.refusal("42501", "The bill was deleted"));
    await assert.rejects(race(B, `INSERT INTO bill_claims(line_id,participant_id,parts) SELECT $2,$3,$4 FROM closing
      ON CONFLICT (line_id,participant_id) DO UPDATE SET parts=EXCLUDED.parts`, [pasta, pE, U], "deleted_at=now()"), f.refusal("42501", "The bill was deleted"));
    await assert.rejects(race(B, "INSERT INTO bill_participants(id,bill_id,name) SELECT $2,$1,'Hana' FROM closing", [id(803)], "deleted_at=now()"),
      f.refusal("42501", "The bill was deleted"));
    // Each refusal undid its statement: the bill is open and live, and nothing was written.
    assert.deepEqual(await f.row("bills", B, "status, deleted_at"), { status: "open", deleted_at: null });
    assert.equal(await f.parts(pasta, pE), undefined);
    assert.equal(await f.parts(peroni, pE), U);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM bill_lines WHERE id=$1", [id(800)])).rows[0].n, 0);
    assert.equal((await f.row("bill_participants", pG, "deleted_at")).deleted_at, null);
    // A write that isn't racing anything still passes, and the service role (account deletion) isn't held to it.
    await f.claim(editor, pasta, pE, U);
    await f.as(editor, "UPDATE bills SET status='closed' WHERE id=$1", [B]);
    await f.service("UPDATE bill_claims SET last_modified_by=NULL WHERE line_id=$1", [pasta]);
    await f.service("UPDATE bill_lines SET last_modified_by=NULL WHERE id=$1", [pasta]);
    await f.service("UPDATE bill_participants SET last_modified_by=NULL WHERE id=$1", [pE]);
    // The re-reads: the line guard's under its bill lock; the claim guard's FOR SHARE (it conflicts with a close's
    // row lock, so a claim and a close queue) after the line lock and before the sum; the place guard's without a
    // lock (bills_guard locks the bill, then the payer's place).
    const source = async fn => (await f.db.query("SELECT prosrc FROM pg_proc WHERE oid = $1::regprocedure", [`public.${fn}`])).rows[0].prosrc;
    assert.match(await source("bill_lines_guard()"), /SELECT b\.list_id, b\.status, b\.deleted_at INTO v_bill FROM public\.bills b WHERE b\.id = NEW\.bill_id FOR NO KEY UPDATE;\s+IF auth\.uid\(\) IS NOT NULL AND \(v_bill\.status IS DISTINCT FROM 'open' OR v_bill\.deleted_at IS NOT NULL\) THEN/);
    const claims = await source("bill_claims_guard()");
    const lineLock = claims.search(/FROM public\.bill_lines l WHERE l\.id = NEW\.line_id FOR UPDATE;/);
    const billLock = claims.search(/SELECT b\.status, b\.deleted_at INTO v_bill FROM public\.bills b WHERE b\.id = v_line\.bill_id FOR SHARE;\s+IF v_bill\.status IS DISTINCT FROM 'open' OR v_bill\.deleted_at IS NOT NULL THEN/);
    assert.ok(lineLock > 0 && billLock > lineLock && billLock < claims.indexOf("sum(c.parts)"), claims);
    const people = await source("bill_participants_guard()");
    assert.equal(people.match(/SELECT (b\.list_id, )?b\.status, b\.deleted_at INTO v_bill FROM public\.bills b WHERE b\.id = NEW\.bill_id;/g)?.length, 2, people);
    assert.equal(people.match(/v_bill\.status IS DISTINCT FROM 'open' OR v_bill\.deleted_at IS NOT NULL\) THEN|v_bill\.status IS DISTINCT FROM 'open' OR v_bill\.deleted_at IS NOT NULL THEN/g)?.length, 2, people);
    assert.doesNotMatch(people, /FROM public\.bills b[^;]*FOR (UPDATE|SHARE|NO KEY UPDATE|KEY SHARE)/);
  } finally { await f.db.close(); }
});

test("the write that deletes a closed bill changes nothing else", async () => {
  const f = await billFixture();
  try {
    // BC is closed. A delete that also rewrites its amounts, its merchant or its payer is refused, for every manager.
    for (const set of ["tip_minor=999999", "merchant='Rewritten'", `payer_participant_id='${pEC}'`, "currency='EUR'"]) {
      for (const uid of [owner, editor, payer]) {
        await assert.rejects(f.as(uid, `UPDATE bills SET ${set}, deleted_at=now() WHERE id=$1`, [BC]), f.refusal("23514", "Reopen the bill to change it"), `${uid} ${set}`);
      }
    }
    assert.deepEqual(await f.row("bills", BC, "merchant, tip_minor, currency, payer_participant_id, deleted_at"),
      { merchant: "Closed one", tip_minor: 0, currency: "GBP", payer_participant_id: pPC, deleted_at: null });
    // The delete alone passes and keeps the bill as it was closed (members still read deleted rows).
    assert.deepEqual(await f.as(payer, "UPDATE bills SET merchant=merchant, deleted_at=now() WHERE id=$1 RETURNING merchant, tip_minor, status", [BC]),
      [{ merchant: "Closed one", tip_minor: 0, status: "closed" }]);
  } finally { await f.db.close(); }
});

test("a bill's hard delete unlinks its settlements, whoever's session runs it; clients can't unlink one", async () => {
  const f = await billFixture();
  try {
    await f.as(owner, "INSERT INTO bill_settlements(id,list_id,bill_id,from_user_id,to_user_id,amount_minor,currency) VALUES ($1,$2,$3,$4,$5,550,'GBP')",
      [id(810), L, B, viewer, owner]);
    // A client's UPDATE keeps the link (only settled_at and deleted_at change).
    await f.as(owner, "UPDATE bill_settlements SET bill_id=NULL WHERE id=$1", [id(810)]);
    assert.equal((await f.row("bill_settlements", id(810), "bill_id")).bill_id, B);
    // ON DELETE SET NULL runs as an UPDATE from a trigger. In a session carrying a user's JWT (an operator's SQL
    // session) the guard used to pin bill_id back, leaving it naming a bill that's gone.
    await f.db.query("SELECT set_config('request.jwt.claim.sub', $1, false)", [owner]);
    await f.db.query("DELETE FROM bills WHERE id=$1", [B]);
    await f.admin();
    assert.deepEqual(await f.row("bill_settlements", id(810), "bill_id, from_user_id, to_user_id, amount_minor, currency"),
      { bill_id: null, from_user_id: viewer, to_user_id: owner, amount_minor: 550, currency: "GBP" });
  } finally { await f.db.close(); }
});

test("closed bills refuse edits and claims until reopened; closing stamps who and when", async () => {
  const f = await billFixture();
  try {
    await f.claim(viewer, peroni, pV, U);
    // Paula (the payer) closes it; a sent closed_at / closed_by is ignored.
    await f.as(payer, "UPDATE bills SET status='closed', closed_at='2020-01-01T00:00:00Z', closed_by=$1 WHERE id=$2", [owner, B]);
    const closed = await f.row("bills", B, "status, closed_by, closed_at > now() - interval '1 minute' AS recent");
    assert.deepEqual(closed, { status: "closed", closed_by: payer, recent: true });
    // The bill's own fields, its lines, its people and every claim are frozen, for managers too.
    for (const uid of [owner, editor, payer]) {
      await assert.rejects(f.as(uid, "UPDATE bills SET merchant='Changed' WHERE id=$1", [B]), f.refusal("23514", "Reopen the bill to change it"), uid);
      await assert.rejects(f.as(uid, "UPDATE bills SET tip_minor=500 WHERE id=$1", [B]), f.refusal("23514", "Reopen the bill to change it"), uid);
      await assert.rejects(f.as(uid, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pO, B]), f.refusal("23514", "Reopen the bill to change it"), uid);
      assert.deepEqual(await f.as(uid, "UPDATE bill_lines SET total_minor=1 WHERE id=$1 RETURNING id", [peroni]), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',1)", [id(610), B]), f.refusal("42501"), uid);
      assert.deepEqual(await f.as(uid, "UPDATE bill_participants SET name='Gustav' WHERE id=$1 RETURNING id", [pG]), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'x')", [id(611), B]), f.refusal("42501"), uid);
      await assert.rejects(f.claim(uid, pasta, pG, U), f.refusal("42501"), uid);
    }
    for (const [uid, place] of [[viewer, pV], [editor, pE], [editor2, pEv]]) {
      await assert.rejects(f.claim(uid, peroni, place, 0), f.refusal("42501"), uid);
      assert.deepEqual(await f.as(uid, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1 RETURNING id", [place]), [], uid);
    }
    // Nobody joins a closed bill (Evan isn't on BC).
    await assert.rejects(f.as(editor2, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(612), BC, editor2]),
      f.refusal("42501"));
    assert.deepEqual(await f.claims(peroni), { [pV]: U });
    // A no-op write, or one that only bumps server fields, still passes.
    assert.deepEqual(await f.as(owner, "UPDATE bills SET merchant=merchant, status='closed' WHERE id=$1 RETURNING closed_by", [B]), [{ closed_by: payer }]);
    // Non-managers can't reopen it; Olive (the list's owner) does, and who and when are cleared.
    assert.deepEqual(await f.as(editor2, "UPDATE bills SET status='open' WHERE id=$1 RETURNING id", [B]), []);
    assert.deepEqual(await f.as(owner, "UPDATE bills SET status='open', closed_by=$1 WHERE id=$2 RETURNING closed_at, closed_by", [payer, B]),
      [{ closed_at: null, closed_by: null }]);
    await f.as(editor, "UPDATE bills SET merchant='Dishoom Covent Garden' WHERE id=$1", [B]);
    await f.claim(owner, pasta, pG, U);
    // Reopening and editing in one write is a reopen then an edit; closing does the reverse.
    await f.as(editor, "UPDATE bills SET status='closed', tip_minor=200 WHERE id=$1", [B]);
    assert.deepEqual(await f.row("bills", B, "status, tip_minor, closed_by"), { status: "closed", tip_minor: 200, closed_by: editor });
    // A closed bill can be deleted by its managers; then nobody manages it, so it can't be undeleted or changed.
    assert.deepEqual(await f.as(editor2, "UPDATE bills SET deleted_at=now() WHERE id=$1 RETURNING id", [BC]), []);
    assert.deepEqual(await f.as(payer, "UPDATE bills SET deleted_at=now() WHERE id=$1 RETURNING id", [BC]), [{ id: BC }]);
    for (const uid of [owner, editor, payer]) {
      assert.deepEqual(await f.as(uid, "UPDATE bills SET deleted_at=NULL, status='open' WHERE id=$1 RETURNING id", [BC]), [], uid);
    }
    for (const [uid, place] of [[viewer, pVC], [editor, pEC], [payer, pPC]]) await assert.rejects(f.claim(uid, lC, place, 1), f.refusal("42501"), uid);
    // A deleted open bill takes nothing either.
    await f.as(owner, "UPDATE bills SET status='open' WHERE id=$1", [B]);
    await f.as(owner, "UPDATE bills SET deleted_at=now() WHERE id=$1", [B]);
    await assert.rejects(f.claim(viewer, peroni, pV, 0), f.refusal("42501"));
    await assert.rejects(f.as(editor2, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(613), B, editor2]), f.refusal("42501"));
  } finally { await f.db.close(); }
});

test("server-owned columns can't be forged: created_by, notified_at, list_id, kind, member names", async () => {
  const f = await billFixture();
  try {
    const nb = id(620), forgedTime = "2020-01-01T00:00:00Z";
    // Insert: who, when, announced, closed and the payer are the server's.
    await f.as(editor2, `INSERT INTO bills(id,list_id,currency,created_by,created_at,updated_at,notified_at,closed_at,closed_by,last_modified_by,payer_participant_id)
      VALUES ($1,$2,'GBP',$3,$4,$4,$4,$4,$3,$3,$5)`, [nb, L, owner, forgedTime, pO]);
    assert.deepEqual(await f.row("bills", nb, `created_by, last_modified_by, notified_at, closed_at, closed_by, payer_participant_id,
      created_at > now() - interval '1 minute' AS fresh, updated_at > now() - interval '1 minute' AS bumped`),
    { created_by: editor2, last_modified_by: editor2, notified_at: null, closed_at: null, closed_by: null, payer_participant_id: null, fresh: true, bumped: true });
    // Update: the id, list, creator, creation time and announcement stay; the editor is stamped.
    await f.db.query("UPDATE bills SET notified_at=now() WHERE id=$1", [B]);
    const before = await f.row("bills", B, "id, list_id, created_by, created_at, notified_at");
    await f.as(owner, "UPDATE bills SET list_id=$1, created_by=$2, created_at=$3, notified_at=NULL, last_modified_by=$2, closed_at=$3 WHERE id=$4",
      [XL, other, forgedTime, B]);
    assert.deepEqual(await f.row("bills", B, "id, list_id, created_by, created_at, notified_at"), before);
    assert.deepEqual(await f.row("bills", B, "last_modified_by, closed_at"), { last_modified_by: owner, closed_at: null });
    assert.deepEqual(await f.as(owner, "UPDATE bills SET id=$1 WHERE id=$2 RETURNING id", [id(621), B]), [{ id: B }]);
    // Lines: on their bill's list whatever is sent, and they stay on their bill.
    await f.as(editor, "INSERT INTO bill_lines(id,bill_id,list_id,name,total_minor,created_at,last_modified_by) VALUES ($1,$2,$3,'Naan',300,$4,$5)",
      [id(622), B, XL, forgedTime, owner]);
    assert.deepEqual(await f.row("bill_lines", id(622), "list_id, last_modified_by, created_at > now() - interval '1 minute' AS fresh"),
      { list_id: L, last_modified_by: editor, fresh: true });
    await f.as(editor, "UPDATE bill_lines SET bill_id=$1, list_id=$2 WHERE id=$3", [B2, XL, id(622)]);
    assert.deepEqual(await f.row("bill_lines", id(622), "bill_id, list_id"), { bill_id: B, list_id: L });
    // People: a member is named from their profile and is a member; a guest is a guest, whatever kind is sent.
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,list_id,user_id,name,kind) VALUES ($1,$2,$3,$4,'The Boss','guest')",
      [id(623), B2, XL, owner]);
    assert.deepEqual(await f.row("bill_participants", id(623), "list_id, user_id, kind, name"), { list_id: L, user_id: owner, kind: "member", name: "Olive" });
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,name,kind) VALUES ($1,$2,'  Hana  ','former')", [id(624), B2]);
    assert.deepEqual(await f.row("bill_participants", id(624), "user_id, kind, name"), { user_id: null, kind: "guest", name: "Hana" });
    await assert.rejects(f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'   ')", [id(625), B2]),
      f.refusal("23514", "A guest needs a name"));
    // No profile name: an unnamed member, never the sent label.
    await f.db.query("UPDATE clearlist_profiles SET display_name='  ' WHERE id=$1", [editor2]);
    await f.as(editor2, "INSERT INTO bill_participants(id,bill_id,user_id,name) VALUES ($1,$2,$3,'Olive')", [id(626), B2, editor2]);
    assert.deepEqual(await f.row("bill_participants", id(626), "kind, name"), { kind: "member", name: null });
    // Updates can't turn a member into someone else, a guest, a former member, or rename them; a guest's name is trimmed.
    await f.as(editor, "UPDATE bill_participants SET user_id=$1, kind='guest', name='Mallory', list_id=$2, bill_id=$3 WHERE id=$4",
      [viewer, XL, B, id(623)]);
    assert.deepEqual(await f.row("bill_participants", id(623), "bill_id, list_id, user_id, kind, name"), { bill_id: B2, list_id: L, user_id: owner, kind: "member", name: "Olive" });
    await f.as(editor, "UPDATE bill_participants SET user_id=$1, kind='member', name=' Hana B ' WHERE id=$2", [viewer, id(624)]);
    assert.deepEqual(await f.row("bill_participants", id(624), "user_id, kind, name"), { user_id: null, kind: "guest", name: "Hana B" });
    await f.as(editor, "UPDATE bill_participants SET user_id=NULL WHERE id=$1", [id(623)]);
    assert.deepEqual(await f.row("bill_participants", id(623), "user_id, kind"), { user_id: owner, kind: "member" });
    // Claims: bill and list come from the line, and a claim's key never moves.
    await f.as(editor, "INSERT INTO bill_claims(line_id,participant_id,bill_id,list_id,parts,last_modified_by) VALUES ($1,$2,$3,$4,$5,$6)",
      [peroni, pE, XB, XL, U, owner]);
    assert.deepEqual((await f.db.query("SELECT bill_id, list_id, last_modified_by FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [peroni, pE])).rows,
      [{ bill_id: B, list_id: L, last_modified_by: editor }]);
    await f.as(owner, "UPDATE bill_claims SET participant_id=$1, line_id=$2 WHERE line_id=$3 AND participant_id=$4", [pG, pasta, peroni, pE]);
    assert.deepEqual(await f.claims(peroni), { [pE]: U });
    assert.deepEqual(await f.claims(pasta), {});
    // Settlements: the recorder is the caller.
    await f.as(viewer, "INSERT INTO bill_settlements(id,list_id,from_user_id,to_user_id,amount_minor,currency,created_by,created_at) VALUES ($1,$2,$3,$4,100,'GBP',$5,$6)",
      [id(627), L, viewer, payer, owner, forgedTime]);
    assert.deepEqual(await f.row("bill_settlements", id(627), "created_by, created_at > now() - interval '1 minute' AS fresh"), { created_by: viewer, fresh: true });
    // The service role (list-notify, account deletion) writes the columns it owns.
    await f.service("UPDATE bills SET notified_at=$1, created_by=NULL WHERE id=$2", [forgedTime, nb]);
    assert.deepEqual(await f.row("bills", nb, "notified_at = $2::timestamptz AS announced, created_by".replace("$2", `'${forgedTime}'`)), { announced: true, created_by: null });
  } finally { await f.db.close(); }
});

test("the payer must be on the bill and can't be removed while paying; the payer manages the bill", async () => {
  const f = await billFixture();
  try {
    // At insert the payer is always unset (people come after the bill).
    await f.as(editor, "INSERT INTO bills(id,list_id,currency,payer_participant_id) VALUES ($1,$2,'GBP',$3)", [id(630), L, pE]);
    assert.equal((await f.row("bills", id(630), "payer_participant_id")).payer_participant_id, null);
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,user_id) VALUES ($1,$2,$3)", [id(631), id(630), editor]);
    // Only a live place on this bill can pay.
    for (const place of [pE /* on bill B */, id(999)]) {
      await assert.rejects(f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [place, id(630)]), f.refusal("23514", "The payer must be on the bill"), place);
    }
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [id(631)]);
    await assert.rejects(f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [id(631), id(630)]), f.refusal("23514", "The payer must be on the bill"));
    // Paula pays bill B: she manages it although she didn't create it, and can't be removed, even by herself.
    assert.deepEqual(await f.as(payer, "UPDATE bills SET tip_minor=300 WHERE id=$1 RETURNING id", [B]), [{ id: B }]);
    assert.deepEqual(await f.as(payer, "UPDATE bill_lines SET name='Peroni 330ml' WHERE id=$1 RETURNING id", [peroni]), [{ id: peroni }]);
    await f.claim(payer, pasta, pG, U);
    for (const uid of [payer, owner]) {
      await assert.rejects(f.as(uid, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pP]), f.refusal("23514", "Choose another payer first"), uid);
    }
    // A guest can pay. Then Paula can go, and no longer manages the bill.
    await f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pG, B]);
    assert.deepEqual(await f.as(payer, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1 RETURNING id", [pP]), [{ id: pP }]);
    assert.deepEqual(await f.as(payer, "UPDATE bills SET tip_minor=0 WHERE id=$1 RETURNING id", [B]), []);
    // Clearing the payer is allowed (pay at the table); a non-manager can't set one.
    assert.deepEqual(await f.as(editor, "UPDATE bills SET payer_participant_id=NULL, mode='pay_at_table' WHERE id=$1 RETURNING payer_participant_id", [B]),
      [{ payer_participant_id: null }]);
    assert.deepEqual(await f.as(viewer, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2 RETURNING id", [pV, B]), []);
    // A deleted bill's payer may leave.
    await f.as(editor, "UPDATE bills SET payer_participant_id=$1 WHERE id=$2", [pV, B]);
    await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [B]);
    await f.service("UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pV]);
  } finally { await f.db.close(); }
});

test("settlements: parties or the owner record them; parties must be on the list; only settled_at and deleted_at change", async () => {
  const f = await billFixture();
  try {
    let n = 640;
    // Each its own amount: 20261107170000 refuses the same payment (people, currency, amount) twice within five minutes.
    const record = (uid, fields) => {
      const row = { id: id(n), list_id: L, amount_minor: 550 + n++ - 640, currency: "GBP", ...fields };
      const keys = Object.keys(row);
      return f.as(uid, `INSERT INTO bill_settlements(${keys.join(",")}) VALUES (${keys.map((_, i) => `$${i + 1}`).join(",")})`, keys.map(k => row[k]))
        .then(() => row.id);
    };
    const between = f.refusal("23514", "A settlement is between two people on the list");
    // A party records it (viewers included), or the list's owner, or a manager of the bill it's for.
    const veraPays = await record(viewer, { from_user_id: viewer, to_user_id: payer });
    await record(payer, { from_user_id: viewer, to_user_id: payer, bill_id: B });
    await record(owner, { from_user_id: editor2, to_guest: "Gus" });
    await record(editor, { from_user_id: viewer, to_user_id: payer, bill_id: B });
    await record(viewer, { from_guest: "Gus", to_user_id: viewer });
    // Not someone else's payment without one of those.
    await assert.rejects(record(editor2, { from_user_id: viewer, to_user_id: payer }), f.refusal("42501"));
    await assert.rejects(record(editor2, { from_user_id: viewer, to_user_id: payer, bill_id: B }), f.refusal("42501"));
    await assert.rejects(record(viewer, { from_guest: "Gus", to_user_id: payer }), f.refusal("42501"));
    // Two parties, different, each on the list (or a guest name), and the bill on the same list.
    await assert.rejects(record(viewer, { from_user_id: viewer }), between);
    await assert.rejects(record(viewer, { to_user_id: viewer }), between);
    await assert.rejects(record(viewer, { from_user_id: viewer, to_user_id: viewer }), between);
    await assert.rejects(record(owner, { from_guest: "Gus", to_guest: " gus " }), between);
    await assert.rejects(record(owner, { from_guest: "  ", to_user_id: viewer }), between);
    await assert.rejects(record(viewer, { from_user_id: viewer, to_user_id: stranger }), between);
    await assert.rejects(record(viewer, { from_user_id: other, to_user_id: viewer }), between);
    await assert.rejects(record(owner, { from_user_id: viewer, to_user_id: payer, bill_id: XB }), between);
    await assert.rejects(record(viewer, { from_user_id: viewer, to_user_id: payer, from_guest: "Vera" }), f.refusal("23514"));
    // Amounts are 1..10^9 minor units of an ISO code; settled_at is a real instant. ('infinity', more than a day ahead,
    // is stamped now since 20261107170000: settlements-rules.test.mjs.)
    for (const fields of [{ amount_minor: 0 }, { amount_minor: 1000000001 }, { currency: "gbp" }, { settled_at: "-infinity" }, { from_guest: "g".repeat(61), from_user_id: null }]) {
      await assert.rejects(record(owner, { from_user_id: viewer, to_user_id: payer, ...fields }), f.refusal("23514"), JSON.stringify(fields));
    }
    await record(viewer, { from_user_id: viewer, to_user_id: payer, amount_minor: 1000000000, settled_at: "2026-11-07T20:00:00Z" });
    // After that, only when it was settled and whether it's deleted change, by a party, its recorder or the owner.
    await f.as(viewer, "UPDATE bill_settlements SET settled_at=now(), amount_minor=1, currency='EUR', from_user_id=$1, to_user_id=$2, list_id=$3, bill_id=$4, created_by=$2 WHERE id=$5",
      [editor, owner, XL, B, veraPays]);
    assert.deepEqual(await f.row("bill_settlements", veraPays, "list_id, bill_id, from_user_id, to_user_id, amount_minor, currency, created_by, settled_at IS NOT NULL AS settled"),
      { list_id: L, bill_id: null, from_user_id: viewer, to_user_id: payer, amount_minor: 550, currency: "GBP", created_by: viewer, settled: true });
    // Since 20261107170000 Vera's record waits for Paula to confirm it, and until then only Vera writes it (design §3.5).
    for (const uid of [payer, owner]) assert.deepEqual(await f.as(uid, "UPDATE bill_settlements SET settled_at=NULL WHERE id=$1 RETURNING id", [veraPays]), [], uid);
    assert.deepEqual(await f.as(viewer, "UPDATE bill_settlements SET settled_at=NULL WHERE id=$1 RETURNING id", [veraPays]), [{ id: veraPays }]);
    for (const uid of [editor, editor2, stranger, other]) {
      assert.deepEqual(await f.as(uid, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1 RETURNING id", [veraPays]), [], uid);
    }
    assert.deepEqual(await f.as(viewer, "UPDATE bill_settlements SET deleted_at=now() WHERE id=$1 RETURNING id", [veraPays]), [{ id: veraPays }]);
    // Leaving the list ends a party's access to it.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, viewer]);
    assert.deepEqual(await f.as(viewer, "UPDATE bill_settlements SET deleted_at=NULL WHERE id=$1 RETURNING id", [veraPays]), []);
  } finally { await f.db.close(); }
});

test("bills are too large past 1,000,000,000 or 300 lines or 50 people", async () => {
  const f = await billFixture();
  try {
    const big = (lineID, total, bill = B2) => f.as(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',$3)", [lineID, bill, total]);
    const tooLarge = f.refusal("23514", "The bill is too large to split");
    // B2 has Chips (4.00): its lines may add up to exactly 10^9.
    await big(id(700), 600000000);
    await big(id(701), 400000000 - 400);
    await assert.rejects(big(id(702), 1), tooLarge);
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET total_minor=total_minor+1 WHERE id=$1", [id(701)]), tooLarge);
    // A removed line doesn't count, until it comes back.
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [id(701)]);
    await big(id(704), 1000);
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [id(701)]), tooLarge);
    for (const total of [-1, 1000000001]) await assert.rejects(big(id(705), total, B), f.refusal("23514"), String(total));
    // Each amount alone may be 10^9. Since 20261107170000 the lines and the extras added on top count together
    // (bills-cap.test.mjs), so each is tried on a bill with no lines, and set back.
    await f.as(editor, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(729), L]);
    for (const column of ["service_minor", "tip_minor", "tax_minor", "discount_minor", "receipt_total_minor"]) {
      await assert.rejects(f.as(editor, `UPDATE bills SET ${column}=1000000001 WHERE id=$1`, [id(729)]), f.refusal("23514"), column);
      assert.deepEqual(await f.as(editor, `UPDATE bills SET ${column}=1000000000 WHERE id=$1 RETURNING id`, [id(729)]), [{ id: id(729) }], column);
      await f.as(editor, `UPDATE bills SET ${column}=${column === "receipt_total_minor" ? "NULL" : 0} WHERE id=$1`, [id(729)]);
    }
    // 300 lines: a bill with 299 takes one more, then no more, and a removed one can't come back.
    await f.db.query(`INSERT INTO bill_lines(id,bill_id,name,total_minor,position)
      SELECT ('00000000-0000-4000-8001-' || lpad(i::text, 12, '0'))::uuid, $1, 'Line ' || i, 1, i FROM generate_series(1, 297) i`, [B]);
    const lineCount = async () => (await f.db.query("SELECT count(*)::int AS n FROM bill_lines WHERE bill_id=$1 AND deleted_at IS NULL", [B])).rows[0].n;
    assert.equal(await lineCount(), 299);
    await big(id(706), 1, B);
    await assert.rejects(big(id(707), 1, B), f.refusal("23514", "The bill has too many lines"));
    await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [id(706)]);
    await big(id(707), 1, B);
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [id(706)]), f.refusal("23514", "The bill has too many lines"));
    assert.equal(await lineCount(), 300);
    // An edit of one of 300 lines is fine.
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET name='Last' WHERE id=$1 RETURNING id", [id(707)]), [{ id: id(707) }]);
    // 50 people: B has 7; 43 guests more fill it, the 51st is refused, a removed one can't come back.
    await f.db.query(`INSERT INTO bill_participants(id,bill_id,name,position)
      SELECT ('00000000-0000-4000-8002-' || lpad(i::text, 12, '0'))::uuid, $1, 'Guest ' || i, i FROM generate_series(1, 42) i`, [B]);
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Fiftieth')", [id(708), B]);
    const tooMany = f.refusal("23514", "The bill has too many people");
    await assert.rejects(f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'One more')", [id(709), B]), tooMany);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [id(708)]);
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,'Replacement')", [id(710), B]);
    await assert.rejects(f.as(editor, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [id(708)]), tooMany);
    // Text bounds, counted in characters, and the currency's format.
    await f.as(editor, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,'JPY',$3)", [id(730), L, "é".repeat(200)]);
    for (const [currency, merchant] of [["GBP", "é".repeat(201)], ["GBP", ""], ["gbp", null], ["GB", null], ["GBPX", null]]) {
      await assert.rejects(f.as(editor, "INSERT INTO bills(id,list_id,currency,merchant) VALUES ($1,$2,$3,$4)", [id(731), L, currency, merchant]), f.refusal("23514"), `${currency} ${merchant}`);
    }
    await f.as(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor,quantity) VALUES ($1,$2,$3,1,999)", [id(732), id(730), "n".repeat(200)]);
    for (const [name, quantity] of [["n".repeat(201), 1], ["", 1], ["x", 0], ["x", 1000]]) {
      await assert.rejects(f.as(editor, "INSERT INTO bill_lines(id,bill_id,name,total_minor,quantity) VALUES ($1,$2,$3,1,$4)", [id(733), id(730), name, quantity]),
        f.refusal("23514"), `${name.length} ${quantity}`);
    }
    await f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,$3)", [id(734), id(730), "g".repeat(60)]);
    await assert.rejects(f.as(editor, "INSERT INTO bill_participants(id,bill_id,name) VALUES ($1,$2,$3)", [id(735), id(730), "g".repeat(61)]), f.refusal("23514"));
    for (const date of ["1969-12-31", "infinity", "10000-01-01"]) {
      await assert.rejects(f.as(editor, "UPDATE bills SET bill_date=$1 WHERE id=$2", [date, id(730)]), e => ["23514", "22008"].includes(e.code), date);
    }
    assert.deepEqual(await f.as(editor, "UPDATE bills SET bill_date='2026-11-07' WHERE id=$1 RETURNING bill_date::text AS d", [id(730)]), [{ d: "2026-11-07" }]);
  } finally { await f.db.close(); }
});

test("every guard stamps updated_at with clock_timestamp(), so a row's stamps follow commit order", async () => {
  const f = await billFixture();
  try {
    // now() is the transaction's start; a stamp taken under the row lock is later than it. The CTE sleeps 10 ms
    // before the row is written (PGlite's clock has millisecond steps), so with now() these would be equal.
    const later = "updated_at >= now() + interval '5 milliseconds' AS later";
    const nap = "EXISTS (SELECT 1 FROM nap)";
    assert.deepEqual(await f.as(owner, `WITH nap AS (SELECT pg_sleep(0.01)) UPDATE bills SET merchant='Dishoom Covent Garden'
      WHERE id=$1 AND ${nap} RETURNING ${later}`, [B]), [{ later: true }]);
    assert.deepEqual(await f.as(owner, `WITH nap AS (SELECT pg_sleep(0.01)) UPDATE bill_lines SET name='Peroni 330ml'
      WHERE id=$1 AND ${nap} RETURNING ${later}`, [peroni]), [{ later: true }]);
    assert.deepEqual(await f.as(editor, `WITH nap AS (SELECT pg_sleep(0.01)) INSERT INTO bill_claims(line_id,participant_id,parts)
      SELECT $1::uuid,$2::uuid,$3::int FROM nap ON CONFLICT (line_id,participant_id) DO UPDATE SET parts=EXCLUDED.parts RETURNING ${later}`,
      [peroni, pE, U]), [{ later: true }]);
    // All five guards, by their source (the settlements and places guards too).
    const guards = (await f.db.query(`SELECT proname, prosrc FROM pg_proc WHERE pronamespace='public'::regnamespace
      AND proname IN ('bills_guard','bill_lines_guard','bill_participants_guard','bill_claims_guard','bill_settlements_guard') ORDER BY proname`)).rows;
    assert.equal(guards.length, 5);
    for (const g of guards) {
      assert.match(g.prosrc, /NEW\.updated_at := clock_timestamp\(\);/, g.proname);
      assert.doesNotMatch(g.prosrc, /NEW\.updated_at := now\(\)/, g.proname);
    }
  } finally { await f.db.close(); }
});
