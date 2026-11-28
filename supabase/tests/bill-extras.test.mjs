import assert from "node:assert/strict";
import test from "node:test";
import { B, BC, billFixture, BILLS, editor, editor2, id, L, lC, other, owner, pasta, payer, pE, pEC, pending, peroni, pEv, pG, pO, pP,
  pPat, pV, pVC, stranger, T1, U, viewer, XL } from "./bills-fixture.mjs";
import { baseDb, patch, pendingPatches, sqlForPglite } from "./schema-fixture.mjs";

// Bill extras (20261107200000, holiday plan M9.9 and M9.10; design
// docs/plans/designs/M9d-grocery-splits-optout-price.md §1.6, §2.2, §4.1, §5.1):
// bills.receipt_id (a grocery split's receipt, one live bill per receipt and
// list, fixed after insert) and bill_claims.had_none ("I didn't have any": a
// claim row with no parts; people mark themselves, managers mark guests and
// former members, a claim always wins).

const BILL_EXTRAS = "20261107200000";
const from = version => pendingPatches.filter(p => p.version >= version).map(p => p.version);
// Fran, an editor of the dinner list whose account was deleted: her place on B is a former member's.
const fran = id(9), pF = id(59);
const r1 = id(700), r2 = id(701), r9 = id(709);

/** The mark op (design §2.4): the pair's claim upsert with had_none, parts 0. */
const MARK = `INSERT INTO bill_claims(line_id,participant_id,parts,had_none) VALUES ($1,$2,0,$3)
  ON CONFLICT (line_id,participant_id) DO UPDATE SET line_id=EXCLUDED.line_id, participant_id=EXCLUDED.participant_id, parts=EXCLUDED.parts, had_none=EXCLUDED.had_none
  RETURNING parts, had_none`;
/** A grocery split's insert, as PostgREST runs resolution=ignore-duplicates: ON CONFLICT on the primary key. */
const SPLIT = `INSERT INTO bills(id,list_id,source,mode,currency,receipt_id) VALUES ($1,$2,'scan','one_paid','GBP',$3)
  ON CONFLICT (id) DO NOTHING RETURNING id`;

async function fixture(options) {
  const f = await billFixture(options);
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${fran}','fran@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${fran}','Fran','fran@example.test');
    INSERT INTO list_shares(list_id,user_id,role,display_name) VALUES ('${L}','${fran}','editor','Fran');
    INSERT INTO bill_participants(id,bill_id,user_id,position) VALUES ('${pF}','${B}','${fran}',7);`);
  /** The mark op as [uid]: the rows returned. */
  const mark = (uid, line, place, on = true) => f.as(uid, MARK, [line, place, on]);
  /** The stored {parts, had_none} of one pair (undefined: no row). */
  const state = async (line, place) => (await f.db.query("SELECT parts, had_none FROM bill_claims WHERE line_id=$1 AND participant_id=$2",
    [line, place])).rows[0];
  const split = (uid, bill, list, receipt) => f.as(uid, SPLIT, [bill, list, receipt]);
  const receipt = async bill => (await f.row("bills", bill, "receipt_id")).receipt_id;
  return { ...f, mark, state, split, receipt };
}
/** Fran's account goes: her place becomes a former member's (the foreign key's SET NULL, as the Auth delete runs it). */
const release = f => f.db.query("UPDATE bill_participants SET user_id=NULL WHERE id=$1", [pF]);
const marked = { parts: 0, had_none: true }, unmarked = { parts: 0, had_none: false }, claimed = parts => ({ parts, had_none: false });

/** Columns (with nullability and default), constraints, indexes, functions (security, settings, ACL), triggers, policies,
 *  table grants and the publication's tables. */
async function catalog(db) {
  return new Set((await db.query(`
    SELECT 'col:' || table_name || ':' || column_name || ':' || data_type || ':' || is_nullable || ':' || COALESCE(column_default, '') AS k
      FROM information_schema.columns WHERE table_schema = 'public'
    UNION ALL SELECT 'con:' || conrelid::regclass::text || ':' || conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
      WHERE connamespace = 'public'::regnamespace AND conrelid <> 0
    UNION ALL SELECT 'idx:' || tablename || ':' || indexdef FROM pg_indexes WHERE schemaname = 'public'
    UNION ALL SELECT 'fn:' || p.oid::regprocedure::text || ':' || p.prosecdef || ':' || COALESCE(p.proconfig::text, '') || ':' || COALESCE(p.proacl::text, '')
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
    UNION ALL SELECT 'trg:' || tgrelid::regclass::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal
    UNION ALL SELECT 'pol:' || tablename || ':' || policyname || ':' || permissive || ':' || roles::text || ':' || cmd || ':'
      || COALESCE(qual, '') || ':' || COALESCE(with_check, '') FROM pg_policies WHERE schemaname = 'public'
    UNION ALL SELECT 'grant:' || table_name || ':' || grantee || ':' || privilege_type FROM information_schema.role_table_grants
      WHERE table_schema = 'public'
    UNION ALL SELECT 'pub:' || pubname || ':' || tablename FROM pg_publication_tables`)).rows.map(r => r.k));
}
const bodies = async db => Object.fromEntries((await db.query(
  "SELECT p.oid::regprocedure::text AS fn, md5(p.prosrc) AS h FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace")).rows.map(r => [r.fn, r.h]));

test("the file adds receipt_id with one live split per receipt and list, had_none with its check, and two triggers, and nothing else", async () => {
  // The schema just before this file, with bills and claims already in it (an unclaim included), then this file alone.
  const f = await billFixture({ skip: from(BILL_EXTRAS) });
  try {
    await f.db.exec(`INSERT INTO bill_claims(line_id,participant_id,parts) VALUES ('${peroni}','${pV}',${U}),('${pasta}','${pEv}',0);`);
    const rowsBefore = (await f.db.query("SELECT line_id, participant_id, parts, updated_at FROM bill_claims ORDER BY 1, 2")).rows;
    const billsBefore = (await f.db.query("SELECT id, updated_at FROM bills ORDER BY id")).rows;
    const before = await catalog(f.db), beforeBodies = await bodies(f.db);
    await f.db.exec(patch(BILL_EXTRAS));
    const after = await catalog(f.db), afterBodies = await bodies(f.db);
    assert.deepEqual([...before].filter(k => !after.has(k)), []);
    const added = [...after].filter(k => !before.has(k)).sort();
    assert.deepEqual(added.filter(k => !k.startsWith("fn:")), [
      "col:bill_claims:had_none:boolean:NO:false",
      "col:bills:receipt_id:uuid:YES:",
      "con:bill_claims:bill_claims_had_none_no_parts:CHECK (((NOT had_none) OR (parts = 0)))",
      "idx:bills:CREATE UNIQUE INDEX bills_one_per_receipt ON public.bills USING btree (list_id, receipt_id) WHERE ((receipt_id IS NOT NULL) AND (deleted_at IS NULL))",
      "trg:bill_claims:CREATE TRIGGER bill_claims_had_none BEFORE INSERT OR UPDATE ON public.bill_claims FOR EACH ROW EXECUTE FUNCTION bill_claims_had_none()",
      "trg:bills:CREATE TRIGGER bills_receipt_fixed BEFORE UPDATE OF receipt_id ON public.bills FOR EACH ROW EXECUTE FUNCTION bills_receipt_fixed()",
    ]);
    // Two trigger functions with an empty search_path: the mark check is SECURITY DEFINER (it reads the place), the pin isn't
    // (it reads no table). Neither is callable by clients; no existing function's body changed.
    const fns = added.filter(k => k.startsWith("fn:"));
    assert.deepEqual(fns.map(k => k.split(":").slice(0, 3).join(":")), ["fn:bill_claims_had_none():true", "fn:bills_receipt_fixed():false"]);
    for (const k of fns) assert.match(k, /:\{"search_path=\\"\\""\}:/, k);
    for (const fn of ["bill_claims_had_none()", "bills_receipt_fixed()"]) {
      const may = async role => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
      assert.deepEqual([await may("anon"), await may("authenticated"), await may("service_role")], [false, false, true], fn);
      assert.equal((await f.db.query("SELECT EXISTS (SELECT 1 FROM pg_proc p, aclexplode(p.proacl) a WHERE p.oid = $1::regprocedure AND a.grantee = 0) AS e",
        [`public.${fn}`])).rows[0].e, false, `${fn} PUBLIC`);
    }
    assert.deepEqual(Object.keys(afterBodies).filter(fn => beforeBodies[fn] !== undefined && beforeBodies[fn] !== afterBodies[fn]), []);
    // Table-wide grants reach the new columns (RLS and the triggers decide who may write).
    for (const [table, column] of [["bills", "receipt_id"], ["bill_claims", "had_none"]]) {
      for (const priv of ["SELECT", "INSERT", "UPDATE"]) {
        assert.equal((await f.db.query("SELECT has_column_privilege('authenticated', $1, $2, $3) AS ok", [`public.${table}`, column, priv])).rows[0].ok, true,
          `${priv} ${table}.${column}`);
      }
    }
    // The mark check fires after the claims guard (name order), and the pin after the bills guard.
    const order = async table => (await f.db.query("SELECT tgname FROM pg_trigger WHERE tgrelid = $1::regclass AND NOT tgisinternal ORDER BY tgname",
      [`public.${table}`])).rows.map(r => r.tgname);
    assert.deepEqual(await order("bill_claims"), ["bill_claims_guard", "bill_claims_had_none"]);
    assert.deepEqual(await order("bills"), ["bills_guard", "bills_limits", "bills_receipt_fixed"]);
    // Non-destructive: existing rows read had_none false and no receipt, and nothing was rewritten through the triggers.
    assert.deepEqual((await f.db.query("SELECT line_id, participant_id, parts, updated_at FROM bill_claims ORDER BY 1, 2")).rows, rowsBefore);
    assert.deepEqual((await f.db.query("SELECT DISTINCT had_none FROM bill_claims")).rows, [{ had_none: false }]);
    assert.deepEqual((await f.db.query("SELECT id, updated_at FROM bills ORDER BY id")).rows, billsBefore);
    assert.deepEqual((await f.db.query("SELECT count(*)::int AS n FROM bills WHERE receipt_id IS NOT NULL")).rows, [{ n: 0 }]);
    // The file leaves the publication alone (it has no column list, so the columns go out with the rows).
    assert.doesNotMatch(patch(BILL_EXTRAS), /PUBLICATION/i);
  } finally { await f.db.close(); }
});

test("realtime publishes receipt_id and had_none with no publication change", async () => {
  const { db } = await baseDb({ skip: from(BILLS) });
  try {
    // As production has it (20260611111837_cooperative_lists_hardening.sql:437-451), then bills and every later file.
    await db.exec("CREATE PUBLICATION supabase_realtime FOR TABLE public.list_items, public.grocery_lists, public.list_activity, public.list_shares");
    for (const p of pendingPatches.filter(p => p.version >= BILLS)) await db.exec(sqlForPglite(p.sql));
    const published = async table => [...(await db.query("SELECT attnames FROM pg_publication_tables WHERE pubname='supabase_realtime' AND tablename=$1",
      [table])).rows[0].attnames];
    assert.ok((await published("bills")).includes("receipt_id"));
    // The bindings filter claims on list_id; the apps read parts and had_none from each row.
    for (const column of ["list_id", "parts", "had_none", "last_modified_by"]) assert.ok((await published("bill_claims")).includes(column), column);
  } finally { await db.close(); }
});

test("receipt_id is kept from the insert; nobody changes it, the service role included", async () => {
  const f = await fixture();
  try {
    const X1 = id(710);
    assert.deepEqual(await f.split(editor, X1, L, r1), [{ id: X1 }]);
    assert.equal(await f.receipt(X1), r1);
    // Members read it (the "already split" check and Open Split, design §1.6.1).
    assert.deepEqual(await f.as(viewer, "SELECT receipt_id FROM bills WHERE id=$1", [X1]), [{ receipt_id: r1 }]);
    // A manager's PATCH to another receipt or to null changes nothing, and the PATCH still answers with the row.
    assert.deepEqual(await f.as(editor, "UPDATE bills SET receipt_id=$1 WHERE id=$2 RETURNING receipt_id", [r2, X1]), [{ receipt_id: r1 }]);
    assert.deepEqual(await f.as(owner, "UPDATE bills SET receipt_id=NULL, merchant='Tesco' WHERE id=$1 RETURNING receipt_id, merchant", [X1]),
      [{ receipt_id: r1, merchant: "Tesco" }]);
    // A full row that names it (merge-duplicates) keeps the insert's value; an older app's full row and PATCH never name it.
    await f.as(editor, `INSERT INTO bills(id,list_id,currency,merchant,receipt_id) VALUES ($1,$2,'GBP','Tesco Extra',$3)
      ON CONFLICT (id) DO UPDATE SET currency=EXCLUDED.currency, merchant=EXCLUDED.merchant, receipt_id=EXCLUDED.receipt_id`, [X1, L, r2]);
    await f.as(editor, `INSERT INTO bills(id,list_id,source,mode,currency,merchant,tip_minor) VALUES ($1,$2,'scan','one_paid','GBP','Tesco Metro',0)
      ON CONFLICT (id) DO UPDATE SET source=EXCLUDED.source, mode=EXCLUDED.mode, currency=EXCLUDED.currency, merchant=EXCLUDED.merchant, tip_minor=EXCLUDED.tip_minor`,
    [X1, L]);
    await f.as(editor, "UPDATE bills SET tax_minor=52 WHERE id=$1", [X1]);
    assert.deepEqual(await f.row("bills", X1, "receipt_id, merchant, tax_minor"), { receipt_id: r1, merchant: "Tesco Metro", tax_minor: 52 });
    // The service role and the database owner can't move it either.
    await f.service("UPDATE bills SET receipt_id=$1 WHERE id=$2", [r2, X1]);
    await f.db.query("UPDATE bills SET receipt_id=NULL WHERE id=$1", [X1]);
    assert.equal(await f.receipt(X1), r1);
    // A bill inserted without one never gains one (M7 bills, and bills from apps before this release).
    assert.deepEqual(await f.as(editor, "UPDATE bills SET receipt_id=$1 WHERE id=$2 RETURNING receipt_id", [r2, B]), [{ receipt_id: null }]);
    await f.service("UPDATE bills SET receipt_id=$1 WHERE id=$2", [r2, B]);
    assert.equal(await f.receipt(B), null);
    // Closed, a PATCH that names it changes nothing and isn't an edit ("Reopen the bill to change it" isn't raised).
    await f.as(editor, "UPDATE bills SET status='closed' WHERE id=$1", [X1]);
    assert.deepEqual(await f.as(editor, "UPDATE bills SET receipt_id=$1 WHERE id=$2 RETURNING receipt_id, status", [r2, X1]),
      [{ receipt_id: r1, status: "closed" }]);
    // Deleting the split keeps it on the tombstone.
    await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [X1]);
    assert.equal(await f.receipt(X1), r1);
  } finally { await f.db.close(); }
});

test("a second live bill for a receipt on the list is refused 23505, also as an ignore-duplicates insert with another id; the same id again is ignored; a deleted split frees the receipt; a closed one doesn't; another list may split it", async () => {
  const f = await fixture();
  try {
    const X1 = id(711), X2 = id(712), X3 = id(713), X4 = id(714), X5 = id(715);
    const taken = e => e.code === "23505" && e.constraint === "bills_one_per_receipt"
      && e.message === "duplicate key value violates unique constraint \"bills_one_per_receipt\"";
    assert.deepEqual(await f.split(editor, X1, L, r1), [{ id: X1 }]);
    // Another device splits the same receipt: refused as a plain insert and as PostgREST's ignore-duplicates
    // (ON CONFLICT (id) DO NOTHING: the conflict is on another index, so it isn't ignored).
    await assert.rejects(f.as(owner, "INSERT INTO bills(id,list_id,currency,receipt_id) VALUES ($1,$2,'GBP',$3)", [X2, L, r1]), taken);
    await assert.rejects(f.split(owner, X2, L, r1), taken);
    await assert.rejects(f.split(editor, X2, L, r1), taken, "the scanner's second device");
    // A retried insert of the split itself is ignored as today, whatever receipt it carries, and changes nothing.
    assert.deepEqual(await f.split(editor, X1, L, r1), []);
    assert.deepEqual(await f.split(editor, X1, L, r9), []);
    assert.equal(await f.receipt(X1), r1);
    // Someone who can't create bills on the list is refused by RLS first: they learn nothing about which receipts are split.
    for (const uid of [viewer, stranger, other, pending]) {
      await assert.rejects(f.split(uid, X2, L, r1), f.refusal("42501", /^new row violates row-level security policy (".+" )?for table "bills"$/), uid);
    }
    // Closed, it still counts.
    await f.as(editor, "UPDATE bills SET status='closed' WHERE id=$1", [X1]);
    await assert.rejects(f.split(owner, X2, L, r1), taken);
    // Deleted, it frees the receipt.
    await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [X1]);
    assert.deepEqual(await f.split(owner, X2, L, r1), [{ id: X2 }]);
    // Two live splits never exist, whoever writes: the service role bringing the old one back is refused too.
    await assert.rejects(f.service("UPDATE bills SET deleted_at=NULL WHERE id=$1", [X1]), taken);
    // Other lists may split the same receipt: Xavi's list, and a stop of Olive's trip (its own list).
    assert.deepEqual(await f.split(other, X3, XL, r1), [{ id: X3 }]);
    assert.deepEqual(await f.split(owner, X4, T1, r1), [{ id: X4 }]);
    // Bills without a receipt are never constrained.
    for (const bill of [X5, id(716)]) {
      assert.deepEqual(await f.as(editor, "INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP') ON CONFLICT (id) DO NOTHING RETURNING id", [bill, L]), [{ id: bill }]);
    }
    assert.deepEqual((await f.db.query("SELECT id FROM bills WHERE receipt_id=$1 AND deleted_at IS NULL ORDER BY id", [r1])).rows.map(r => r.id), [X2, X3, X4]);
  } finally { await f.db.close(); }
});

test("a member marks their own line and unmarks it; a claim clears the mark; parts and had_none never both hold", async () => {
  const f = await fixture();
  try {
    // Vera says she had none of the pasta: a claim row with no parts, stamped like any claim.
    assert.deepEqual(await f.mark(viewer, pasta, pV), [marked]);
    const row = (await f.db.query("SELECT bill_id, list_id, last_modified_by, updated_at FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [pasta, pV])).rows[0];
    assert.deepEqual([row.bill_id, row.list_id, row.last_modified_by], [B, L, viewer]);
    // She takes it back: the mark op with false; parts stay 0.
    assert.deepEqual(await f.mark(viewer, pasta, pV, false), [unmarked]);
    assert.ok((await f.db.query("SELECT updated_at FROM bill_claims WHERE line_id=$1 AND participant_id=$2", [pasta, pV])).rows[0].updated_at > row.updated_at);
    // Marked again, then a plain claim (the body without had_none): the claim wins and the mark goes.
    await f.mark(viewer, pasta, pV);
    await f.claim(viewer, pasta, pV, U);
    assert.deepEqual(await f.state(pasta, pV), claimed(U));
    // Marking a line she'd claimed is one write: no parts, marked.
    assert.deepEqual(await f.mark(viewer, pasta, pV), [marked]);
    // A body with both (no app sends it) is a claim: the mark is dropped, not refused, on insert and on update.
    assert.deepEqual(await f.as(viewer, "INSERT INTO bill_claims(line_id,participant_id,parts,had_none) VALUES ($1,$2,$3,true) RETURNING parts, had_none",
      [peroni, pV, U]), [claimed(U)]);
    assert.deepEqual(await f.as(viewer, "UPDATE bill_claims SET parts=$1, had_none=true WHERE line_id=$2 AND participant_id=$3 RETURNING parts, had_none",
      [2 * U, peroni, pV]), [claimed(2 * U)]);
    // had_none is never null: the mark op always sends a boolean.
    await assert.rejects(f.as(viewer, MARK, [pasta, pV, null]), f.refusal("23502"));
    // The service role is normalised the same way.
    await f.service("UPDATE bill_claims SET had_none=true WHERE line_id=$1 AND participant_id=$2", [peroni, pV]);
    assert.deepEqual(await f.state(peroni, pV), claimed(2 * U));
    // The CHECK holds for a writer that gets past the trigger.
    const both = e => e.code === "23514" && /bill_claims_had_none_no_parts/.test(e.message);
    await f.db.exec("ALTER TABLE bill_claims DISABLE TRIGGER bill_claims_had_none");
    try {
      await assert.rejects(f.db.query("UPDATE bill_claims SET had_none=true WHERE line_id=$1 AND participant_id=$2", [peroni, pV]), both);
      await assert.rejects(f.db.query("INSERT INTO bill_claims(line_id,participant_id,parts,had_none) VALUES ($1,$2,1,true)", [peroni, pG]), both);
    } finally { await f.db.exec("ALTER TABLE bill_claims ENABLE TRIGGER bill_claims_had_none"); }
    assert.deepEqual((await f.db.query("SELECT count(*)::int AS n FROM bill_claims WHERE had_none AND parts <> 0")).rows, [{ n: 0 }]);
  } finally { await f.db.close(); }
});

// One attempt per action, each rolled back so every actor meets the same rows. "ok": written, with the had_none sent;
// otherwise "<SQLSTATE> <message>". Peroni starts with every place marked (for the unmarks); pasta with none.
const PLACE = { [owner]: pO, [editor]: pE, [payer]: pP, [editor2]: pEv, [viewer]: pV, [pending]: pPat };
const someoneElse = uid => uid === editor2 ? pV : pEv;
const MARKS = {
  "mark own": uid => PLACE[uid] && [pasta, PLACE[uid], true],
  "mark guest": () => [pasta, pG, true],
  "mark former": () => [pasta, pF, true],
  "mark another member": uid => [pasta, someoneElse(uid), true],
  "unmark own": uid => PLACE[uid] && [peroni, PLACE[uid], false],
  "unmark guest": () => [peroni, pG, false],
  "unmark former": () => [peroni, pF, false],
  "unmark another member": uid => [peroni, someoneElse(uid), false],
};
const ok = "ok", onlyThey = "42501 Only they can say they had none", managersOnly = "42501 Only the bill's managers claim for someone else";
const notMember = "42501 Not a member of this list", rls = "42501 new row violates row-level security policy for table \"bills\"";
const each = (value, overrides = {}) => ({ ...Object.fromEntries([...Object.keys(MARKS), "split a receipt"].map(a => [a, value])), ...overrides });
const manager = each(ok, { "mark another member": onlyThey });
const member = each(managersOnly, { "mark own": ok, "unmark own": ok, "split a receipt": ok });
const outsider = each(notMember, { "mark own": "–", "unmark own": "–", "split a receipt": rls });
const EXPECTED = {
  owner: manager, creator: manager, payer: manager,
  editor: member, viewer: { ...member, "split a receipt": rls },
  stranger: outsider, "other owner": outsider,
  pending: { ...outsider, "mark own": notMember, "unmark own": notMember,
    "split a receipt": "42501 new row violates row-level security policy \"clearlist: active account\" for table \"bills\"" },
  anon: each("42501 permission denied for table bill_claims", { "mark own": "–", "unmark own": "–", "split a receipt": "42501 permission denied for table bills" }),
};
const ACTORS = [["owner", owner], ["creator", editor], ["payer", payer], ["editor", editor2], ["viewer", viewer],
  ["stranger", stranger], ["other owner", other], ["pending", pending], ["anon", null]];

test("managers mark guests and former places, never another member; members mark nobody else", async () => {
  const f = await fixture();
  try {
    await release(f);
    assert.deepEqual(await f.row("bill_participants", pF, "kind, user_id"), { kind: "former", user_id: null });
    await f.db.query(`INSERT INTO bill_claims(line_id,participant_id,parts,had_none) SELECT $1, p.id, 0, true FROM bill_participants p WHERE p.bill_id=$2`, [peroni, B]);
    const seen = {};
    for (const [name, uid] of ACTORS) {
      seen[name] = {};
      const attempts = [...Object.entries(MARKS).map(([action, make]) => [action, make(uid) && [MARK, make(uid)]]),
        ["split a receipt", [SPLIT, [id(720), L, r1]]]];
      for (const [action, attempt] of attempts) {
        if (!attempt) { seen[name][action] = "–"; continue; }
        await f.db.exec("BEGIN");
        try {
          await f.asUser(uid, uid === null ? "anon" : "authenticated");
          const { rows } = await f.db.query(...attempt);
          const sent = attempt[1][2];
          seen[name][action] = rows.length === 1 && (attempt[0] === SPLIT || rows[0].had_none === sent) ? ok : JSON.stringify(rows);
        } catch (e) { seen[name][action] = `${e.code} ${e.message}`; } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
      }
    }
    for (const [name] of ACTORS) assert.deepEqual(seen[name], EXPECTED[name], name);

    // For real: Olive marks Gus and Fran's former place; Eddie can't mark Vera, Vera marks herself.
    await f.mark(owner, pasta, pG);
    await f.mark(owner, pasta, pF);
    await assert.rejects(f.mark(editor, pasta, pV), f.refusal("42501", "Only they can say they had none"));
    assert.equal(await f.state(pasta, pV), undefined);
    await f.mark(viewer, pasta, pV);
    // A manager may take a member's mark back, and claim for them (a claim wins), as they may claim for anyone.
    assert.deepEqual(await f.mark(editor, pasta, pV, false), [unmarked]);
    await f.mark(viewer, pasta, pV);
    await f.claim(editor, pasta, pV, U / 2);
    assert.deepEqual([await f.state(pasta, pV), await f.state(pasta, pG), await f.state(pasta, pF)], [claimed(U / 2), marked, marked]);
    // A PATCH is judged as the upsert is: a manager can't turn a member's existing row into a mark either.
    await f.claim(editor2, pasta, pEv, U / 4);
    await assert.rejects(f.as(owner, "UPDATE bill_claims SET parts=0, had_none=true WHERE line_id=$1 AND participant_id=$2", [pasta, pEv]),
      f.refusal("42501", "Only they can say they had none"));
    await f.claim(owner, pasta, pEv, 0);
    await assert.rejects(f.as(editor, "UPDATE bill_claims SET had_none=true WHERE line_id=$1 AND participant_id=$2", [pasta, pEv]),
      f.refusal("42501", "Only they can say they had none"));
    assert.deepEqual(await f.state(pasta, pEv), unmarked);
    // The payer and the owner are refused for a member as the creator is; each manager marks their own place.
    for (const uid of [owner, payer]) await assert.rejects(f.mark(uid, pasta, pEv), f.refusal("42501", "Only they can say they had none"), uid);
    for (const uid of [owner, editor, payer]) assert.deepEqual(await f.mark(uid, pasta, PLACE[uid]), [marked], uid);
  } finally { await f.db.close(); }
});

test("mark refusals tell someone off the list nothing: the guard answers first, whatever the place", async () => {
  const f = await fixture();
  try {
    await release(f);
    // The mark check runs after the claims guard (a table's triggers fire in name order).
    assert.deepEqual((await f.db.query("SELECT tgname FROM pg_trigger WHERE tgrelid='public.bill_claims'::regclass AND NOT tgisinternal ORDER BY tgname")).rows
      .map(r => r.tgname), ["bill_claims_guard", "bill_claims_had_none"]);
    await f.mark(viewer, pasta, pV);
    const hidden = f.refusal("42501", "Not a member of this list");
    for (const uid of [stranger, other, pending]) {
      // A member's place (where the mark check would say "Only they can…"), a guest's, a former member's, ids that don't exist.
      for (const place of [pV, pEv, pG, pF, id(999)]) {
        for (const on of [true, false]) await assert.rejects(f.mark(uid, pasta, place, on), hidden, `${uid} ${place} ${on}`);
      }
      await assert.rejects(f.mark(uid, id(998), pV), hidden, uid);
      // A PATCH finds no row.
      assert.deepEqual(await f.as(uid, "UPDATE bill_claims SET had_none=false WHERE line_id=$1 AND participant_id=$2 RETURNING had_none", [pasta, pV]), [], uid);
    }
    await assert.rejects(f.mark(null, pasta, pV), f.refusal("42501", "permission denied for table bill_claims"));
    assert.deepEqual(await f.state(pasta, pV), marked);
    assert.deepEqual((await f.db.query("SELECT count(*)::int AS n FROM bill_claims")).rows, [{ n: 1 }]);
  } finally { await f.db.close(); }
});

test("a closed or deleted bill refuses marks until reopened", async () => {
  const f = await fixture();
  try {
    const closed = f.refusal("42501", "Reopen the bill to change it");
    // Bill BC is closed: Vera can't mark her place, Eddie (who runs it) can't mark his or take a mark back.
    await assert.rejects(f.mark(viewer, lC, pVC), closed);
    await assert.rejects(f.mark(editor, lC, pEC), closed);
    await assert.rejects(f.mark(editor, lC, pEC, false), closed);
    assert.equal(await f.state(lC, pVC), undefined);
    // Reopened, she can; closed again, the mark stays and can't be taken back.
    await f.as(editor, "UPDATE bills SET status='open' WHERE id=$1", [BC]);
    assert.deepEqual(await f.mark(viewer, lC, pVC), [marked]);
    await f.as(editor, "UPDATE bills SET status='closed' WHERE id=$1", [BC]);
    await assert.rejects(f.mark(viewer, lC, pVC, false), closed);
    assert.deepEqual(await f.as(viewer, "UPDATE bill_claims SET had_none=false WHERE line_id=$1 AND participant_id=$2 RETURNING had_none", [lC, pVC]), []);
    assert.deepEqual(await f.state(lC, pVC), marked);
    // A deleted bill takes none: from its members, or from its managers for a guest.
    await f.mark(viewer, pasta, pV);
    await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [B]);
    const deleted = f.refusal("42501", "The bill was deleted");
    await assert.rejects(f.mark(viewer, peroni, pV), deleted);
    await assert.rejects(f.mark(viewer, pasta, pV, false), deleted);
    // A deleted bill has no managers, so a mark for a guest is refused as anyone's would be.
    await assert.rejects(f.mark(owner, peroni, pG), f.refusal("42501", "Only the bill's managers claim for someone else"));
    await assert.rejects(f.mark(owner, peroni, pO), deleted);
    assert.deepEqual([await f.state(pasta, pV), await f.state(peroni, pV), await f.state(peroni, pG)], [marked, undefined, undefined]);
  } finally { await f.db.close(); }
});

test("an older app's claim on a marked line clears the mark; an older manager's unclaim of a member's marked row keeps it", async () => {
  const f = await fixture();
  try {
    // Vera marked the pasta on this build; her older iPad claims it with M7's body {line_id, participant_id, parts}.
    await f.mark(viewer, pasta, pV);
    await f.claim(viewer, pasta, pV, U);
    assert.deepEqual(await f.state(pasta, pV), claimed(U));
    // Evan marks the Peroni. Olive's older app unclaims his row (merge upsert with parts 0, then a PATCH): the mark stays.
    await f.mark(editor2, peroni, pEv);
    await f.claim(owner, peroni, pEv, 0);
    assert.deepEqual(await f.state(peroni, pEv), marked);
    assert.deepEqual(await f.as(owner, "UPDATE bill_claims SET parts=0 WHERE line_id=$1 AND participant_id=$2 RETURNING parts, had_none", [peroni, pEv]), [marked]);
    // Older apps pull claims with parts > 0 only, so they never see a mark; the unfiltered pull does.
    const pull = filter => f.as(owner, `SELECT participant_id, parts FROM bill_claims WHERE list_id=$1 ${filter} ORDER BY line_id, participant_id`, [L]);
    assert.deepEqual(await pull("AND parts > 0"), [{ participant_id: pV, parts: U }]);
    assert.deepEqual((await pull("")).map(r => r.participant_id).sort(), [pEv, pV].sort());
    // Olive's older Split the Rest Evenly gives Evan a share: a claim wins, and everyone on this build sees it.
    await f.claim(owner, peroni, pEv, U);
    assert.deepEqual(await f.state(peroni, pEv), claimed(U));
    // A guest's mark set by a manager on this build behaves the same under an older manager app.
    await f.mark(owner, pasta, pG);
    await f.claim(editor, pasta, pG, 0);
    assert.deepEqual(await f.state(pasta, pG), marked);
  } finally { await f.db.close(); }
});

test("marks don't count in capacity: line edits, over-claim checks and returning places sum parts only", async () => {
  const f = await fixture();
  try {
    // Pasta (one unit): Vera and Evan say they had none, and Olive gives Gus the whole line.
    await f.mark(viewer, pasta, pV);
    await f.mark(editor2, pasta, pEv);
    await f.claim(owner, pasta, pG, U);
    assert.deepEqual(await f.claims(pasta), { [pV]: 0, [pEv]: 0, [pG]: U });
    // A fully taken line still takes a mark, and the line can be edited down to its claims.
    assert.deepEqual(await f.mark(owner, pasta, pO), [marked]);
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET name='Penne', quantity=1 WHERE id=$1 RETURNING quantity", [pasta]), [{ quantity: 1 }]);
    // Peroni (three): Evan claims one and Vera marks it; Evan's place is removed, Gus takes all three meanwhile.
    await f.claim(editor2, peroni, pEv, U);
    await f.mark(viewer, peroni, pV);
    await f.as(editor, "UPDATE bill_participants SET deleted_at=now() WHERE id=$1", [pEv]);
    await f.claim(editor, peroni, pG, 3 * U);
    await assert.rejects(f.claim(viewer, peroni, pV, 1), f.refusal("23514", "Someone already claimed the rest of this line"));
    assert.deepEqual(await f.state(peroni, pV), marked, "a refused claim leaves the mark");
    // Evan comes back: his claim is cut to what's left (nothing), his pasta mark and Vera's Peroni mark stay.
    await f.as(editor, "UPDATE bill_participants SET deleted_at=NULL WHERE id=$1", [pEv]);
    assert.deepEqual(await f.claims(peroni), { [pEv]: 0, [pV]: 0, [pG]: 3 * U });
    assert.deepEqual([await f.state(peroni, pEv), await f.state(peroni, pV), await f.state(pasta, pEv)], [unmarked, marked, marked]);
    // The quantity still can't drop below the parts claimed, marks or not.
    await assert.rejects(f.as(editor, "UPDATE bill_lines SET quantity=2 WHERE id=$1", [peroni]),
      f.refusal("23514", "More of this line is claimed than its quantity"));
    await f.claim(editor, peroni, pG, 2 * U);
    assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET quantity=2 WHERE id=$1 RETURNING quantity", [peroni]), [{ quantity: 2 }]);
  } finally { await f.db.close(); }
});

test("the extras probe is one primary-key lookup that finds nothing; without the migration it's 42703", async () => {
  // GET /rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000 (design §1.6.3), as PostgREST
  // spells it (qualified names).
  const probe = `SELECT "public"."bills"."receipt_id" FROM "public"."bills" WHERE "public"."bills"."id" = '00000000-0000-0000-0000-000000000000'`;
  const f = await fixture();
  try {
    await f.db.exec(`INSERT INTO bills(id,list_id,currency) SELECT gen_random_uuid(), '${L}', 'GBP' FROM generate_series(1, 2000)`);
    await f.db.exec("ANALYZE bills");
    for (const uid of [viewer, stranger]) {
      assert.deepEqual(await f.as(uid, probe), [], uid);
      const plan = (await f.as(uid, `EXPLAIN ${probe}`)).map(r => r["QUERY PLAN"]).join("\n");
      assert.match(plan, /Index Scan using bills_pkey on bills/, plan);
      assert.doesNotMatch(plan, /Seq Scan/, plan);
    }
  } finally { await f.db.close(); }
  // A server with bills but not this file: 42703 (PostgREST: 400), so the apps hide the extras for the session.
  const old = await billFixture({ skip: [BILL_EXTRAS] });
  try {
    for (const uid of [viewer, stranger]) await assert.rejects(old.as(uid, probe), old.refusal("42703", "column bills.receipt_id does not exist"), uid);
    // The M7 probe still answers there.
    assert.deepEqual(await old.as(viewer, "SELECT id FROM bills WHERE id = '00000000-0000-0000-0000-000000000000'"), []);
  } finally { await old.db.close(); }
});

test("the unfiltered claims pull returns marks and unclaims to members only", async () => {
  const f = await fixture();
  try {
    await release(f);
    // A claim, an unclaim (parts 0, no mark), Evan's mark and the former place's mark (set by Olive).
    await f.claim(owner, peroni, pG, U);
    await f.claim(viewer, pasta, pV, U);
    await f.claim(viewer, pasta, pV, 0);
    await f.mark(editor2, peroni, pEv);
    await f.mark(owner, pasta, pF);
    // GET bill_claims?list_id=eq.<L>&order=line_id.asc,participant_id.asc&limit=500 (no parts filter, design §2.4, H4).
    const pull = uid => f.as(uid, `SELECT line_id, participant_id, parts, had_none FROM bill_claims WHERE list_id=$1
      ORDER BY line_id, participant_id LIMIT 500`, [L]);
    const expected = [[pasta, pV, 0, false], [pasta, pF, 0, true], [peroni, pEv, 0, true], [peroni, pG, U, false]]
      .map(([line_id, participant_id, parts, had_none]) => ({ line_id, participant_id, parts, had_none }))
      .sort((a, b) => (a.line_id + a.participant_id < b.line_id + b.participant_id ? -1 : 1));
    for (const uid of [owner, editor, payer, editor2, viewer]) assert.deepEqual(await pull(uid), expected, uid);
    // The keyset's next page (or=(line_id.gt.<l>,and(line_id.eq.<l>,participant_id.gt.<p>))) carries on after any row.
    const [first] = expected;
    assert.deepEqual(await f.as(viewer, `SELECT line_id, participant_id, parts, had_none FROM bill_claims WHERE list_id=$1
      AND (line_id > $2 OR (line_id = $2 AND participant_id > $3)) ORDER BY line_id, participant_id LIMIT 500`, [L, first.line_id, first.participant_id]),
    expected.slice(1));
    // had_none goes out as a JSON boolean on every row.
    assert.deepEqual((await f.as(viewer, "SELECT DISTINCT json_typeof(row_to_json(c)->'had_none') AS t FROM bill_claims c WHERE list_id=$1", [L])),
      [{ t: "boolean" }]);
    // Nobody off the list reads any of it; anon has no access at all.
    for (const uid of [stranger, other, pending]) assert.deepEqual(await pull(uid), [], uid);
    await assert.rejects(pull(null), f.refusal("42501", "permission denied for table bill_claims"));
  } finally { await f.db.close(); }
});
