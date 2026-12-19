import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import test from "node:test";
import { alice, bob, carol, id, list, pending, sharedList } from "./scan-fixture.mjs";

// Join codes for standalone watches (docs/widgets/DESIGN.md §7.6, P3-S3; 20261220100100_join_codes; API_CONTRACT §3.43,
// §3.44): the switch (off, and refusing everything while off), generation (alphabet, length, hash only), who may make a
// code, usable invites, expiry, single use, normalisation, the rate limit, the same membership result as accept_invite,
// the cascades and the privileges. The SQL directly, in PGlite.

const ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const INV = id(70), INV2 = id(71), INV3 = id(72);
const watch = id(80), watch2 = id(81), stranger = id(82);
const sha = s => createHash("sha256").update(s).digest();

async function world({ on = true } = {}) {
  const f = await sharedList();
  await f.db.query("INSERT INTO auth.users(id,email) VALUES ($1,'watch@example.test'),($2,'watch2@example.test'),($3,'stranger@example.test')", [watch, watch2, stranger]);
  await f.db.query("INSERT INTO clearlist_profiles(id,display_name,email) VALUES ($1,'Wren','watch@example.test'),($2,NULL,'watch2@example.test')", [watch, watch2]);
  // Alice's invites (as the app makes them: the token is hashed by the table's trigger).
  await f.as(alice, `INSERT INTO share_invites(id,list_id,invited_by,role,token) VALUES ($1,$4,$5,'editor','link-one'),($2,$4,$5,'viewer','link-two'),
    ($3,$4,$5,'editor','link-three')`, [INV, INV2, INV3, list, alice]);
  if (on) await f.db.query("UPDATE clearlist_watch_settings SET standalone = true");
  const create = (uid, invite = INV) => f.as(uid, "SELECT clearlist_create_join_code($1) AS r", [invite]).then(r => r[0].r);
  const redeem = (uid, code) => f.as(uid, "SELECT clearlist_redeem_join_code($1) AS r", [code]).then(r => r[0].r);
  const codes = async () => (await f.db.query("SELECT invite_id, created_by FROM clearlist_join_codes ORDER BY created_at, invite_id")).rows;
  /** An hour passes for the attempts. */
  const anHourLater = () => f.db.exec("UPDATE clearlist_join_code_attempts SET at = at - interval '61 minutes'");
  return { ...f, create, redeem, codes, anHourLater };
}

test("the switch: standalone watches are OFF by default, and while off neither RPC does anything", async () => {
  const f = await world({ on: false });
  try {
    assert.deepEqual((await f.db.query("SELECT id, standalone FROM clearlist_watch_settings")).rows, [{ id: true, standalone: false }]);
    assert.equal((await f.service("SELECT public.clearlist_watch_standalone() AS on"))[0].on, false);
    const off = f.refusal("0A000", "join_codes_off", "join_codes_off");
    await assert.rejects(f.create(alice), off);
    await assert.rejects(f.redeem(watch, "ABCDE-FGHJK"), off);
    await assert.rejects(f.redeem(watch, "not a code"), off, "refused before the code is even read");
    assert.deepEqual(await f.codes(), []);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_join_code_attempts")).rows[0].n, 0, "nothing is counted while off");
    // Only one row can exist; a missing row reads as off.
    await assert.rejects(f.db.query("INSERT INTO clearlist_watch_settings(id, standalone) VALUES (false, true)"), /clearlist_watch_settings_one_row/);
    await f.db.query("DELETE FROM clearlist_watch_settings");
    assert.equal((await f.service("SELECT public.clearlist_watch_standalone() AS on"))[0].on, false);
    // No client can read or flip it; the service role (the owner's SQL) can.
    for (const role of ["anon", "authenticated"]) {
      for (const p of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
        assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.clearlist_watch_settings', $2) AS ok", [role, p])).rows[0].ok, false, `${role} ${p}`);
      }
    }
    await assert.rejects(f.as(alice, "UPDATE clearlist_watch_settings SET standalone = true"), /permission denied/);
    await f.service("INSERT INTO clearlist_watch_settings(id, standalone) VALUES (true, true)");
    assert.match((await f.create(alice)).code, /^[0-9A-Z]{5}-[0-9A-Z]{5}$/);
  } finally { await f.db.close(); }
});

test("the migration leaves the switch off: the row is inserted only when missing, and re-running keeps the owner's choice", async () => {
  const f = await world({ on: false });
  try {
    const { patch } = await import("./schema-fixture.mjs");
    await f.db.exec(patch("20261220100100"));
    assert.deepEqual((await f.db.query("SELECT standalone FROM clearlist_watch_settings")).rows, [{ standalone: false }]);
    await f.db.query("UPDATE clearlist_watch_settings SET standalone = true");
    await f.db.exec(patch("20261220100100"));
    assert.deepEqual((await f.db.query("SELECT standalone FROM clearlist_watch_settings")).rows, [{ standalone: true }]);
  } finally { await f.db.close(); }
});

test("generation: ten symbols of Crockford's alphabet, 15 minutes at most, and only the code's SHA-256 is stored", async () => {
  const f = await world();
  try {
    const seen = new Set();
    for (let i = 0; i < 40; i++) {
      const r = await f.create(alice, [INV, INV2, INV3][i % 3]);
      assert.deepEqual(Object.keys(r).sort(), ["code", "expiresAt"]);
      assert.match(r.code, /^[0-9A-Z]{5}-[0-9A-Z]{5}$/);
      for (const c of r.code.replace("-", "")) { assert.ok(ALPHABET.includes(c), c); seen.add(c); }
      assert.match(r.expiresAt, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/);
      const left = (Date.parse(r.expiresAt) - Date.now()) / 60000;
      assert.ok(left > 14 && left <= 15, String(left));
    }
    assert.ok(seen.size > 20, `the whole alphabet is used (${seen.size})`);
    for (const c of "ILOU") assert.equal(seen.has(c), false, c);
    // One live code per creator and invite: the last of each.
    assert.equal((await f.codes()).length, 3);
    const r = await f.create(alice, INV);
    const stored = (await f.db.query("SELECT code_hash, expires_at - created_at <= interval '15 minutes' AS short FROM clearlist_join_codes WHERE invite_id=$1", [INV])).rows;
    assert.deepEqual(stored.map(s => [Buffer.from(s.code_hash).equals(sha(r.code.replace("-", ""))), s.short]), [[true, true]]);
    // Nowhere is the code itself kept: the table has no text column, and no column of any row holds it.
    const columns = (await f.db.query("SELECT column_name, data_type FROM information_schema.columns WHERE table_name = 'clearlist_join_codes' ORDER BY ordinal_position")).rows;
    assert.deepEqual(columns.map(c => `${c.column_name}:${c.data_type}`),
      ["code_hash:bytea", "invite_id:uuid", "created_by:uuid", "created_at:timestamp with time zone", "expires_at:timestamp with time zone"]);
    const dump = JSON.stringify((await f.db.query("SELECT to_jsonb(c) AS r FROM clearlist_join_codes c")).rows);
    assert.equal(dump.includes(r.code.replace("-", "")), false);
    // At most 15 minutes, whatever writes it, and never past the invite's own expiry.
    await assert.rejects(f.db.query("UPDATE clearlist_join_codes SET expires_at = created_at + interval '16 minutes'"), /clearlist_join_codes_expiry_check/);
    await f.db.query("UPDATE share_invites SET expires_at = now() + interval '5 minutes' WHERE id=$1", [INV2]);
    const soon = await f.create(alice, INV2);
    assert.ok((Date.parse(soon.expiresAt) - Date.now()) / 60000 <= 5);
  } finally { await f.db.close(); }
});

test("who may make a code: the invite's creator or an admin of its root; a usable invite only", async () => {
  const f = await world();
  try {
    const forbidden = f.refusal("42501", "forbidden");
    // An editor, a viewer, a stranger, someone mid-deletion and an unknown invite.
    for (const uid of [bob, carol, stranger]) await assert.rejects(f.create(uid), forbidden, uid);
    await assert.rejects(f.create(alice, id(99)), forbidden);
    await assert.rejects(f.create(alice, null), forbidden);
    await assert.rejects(f.create(pending), f.refusal("42501", "NOT_AUTHENTICATED"));
    await assert.rejects(f.as(null, "SELECT clearlist_create_join_code($1)", [INV]), f.refusal("42501"));
    // A delegated admin of the list (D9) may.
    await f.db.query("INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES ($1,$2,$3)", [list, bob, alice]);
    assert.match((await f.create(bob)).code, /-/);
    // Codes of different creators for one invite live side by side.
    await f.create(alice);
    assert.deepEqual((await f.codes()).map(c => c.created_by).sort(), [alice, bob].sort());
    // Usable: not revoked, not expired, not used up, its list not deleted.
    const unusable = f.refusal("23514", "invite_unusable");
    await f.db.query("UPDATE share_invites SET revoked_at = now() WHERE id=$1", [INV]);
    await assert.rejects(f.create(alice, INV), unusable);
    await f.db.query("UPDATE share_invites SET expires_at = now() - interval '1 second' WHERE id=$1", [INV2]);
    await assert.rejects(f.create(alice, INV2), unusable);
    await f.db.query("UPDATE share_invites SET use_count = max_uses WHERE id=$1", [INV3]);
    await assert.rejects(f.create(alice, INV3), unusable);
    await f.db.query("UPDATE share_invites SET use_count = 0 WHERE id=$1", [INV3]);
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [list]);
    await assert.rejects(f.create(alice, INV3), unusable);
  } finally { await f.db.close(); }
});

test("redeeming: joins as accept_invite does, once; the code is spent whatever the outcome", async () => {
  const f = await world();
  try {
    const { code } = await f.create(alice);
    const joined = await f.redeem(watch, code);
    assert.deepEqual(joined, { success: true, already_member: false, role: "editor", list_id: list, list_name: "Party", list_emoji: "🎉",
      list_type: "grocery", accent_color_hex: joined.accent_color_hex, budget: null, owner_id: alice, layout: null });
    assert.deepEqual((await f.db.query("SELECT role, display_name FROM list_shares WHERE list_id=$1 AND user_id=$2", [list, watch])).rows, [{ role: "editor", display_name: "Wren" }]);
    assert.deepEqual((await f.db.query("SELECT user_name, action FROM list_activity WHERE user_id=$1", [watch])).rows, [{ user_name: "Wren", action: "joined" }]);
    assert.deepEqual((await f.db.query("SELECT use_count, used_by FROM share_invites WHERE id=$1", [INV])).rows, [{ use_count: 1, used_by: watch }]);
    // Single use: the code is gone; a second try, by anyone, is invalid.
    assert.deepEqual(await f.codes(), []);
    for (const uid of [watch, watch2]) assert.deepEqual(await f.redeem(uid, code), { error: "This code is not valid", code: "invalid_code" });
    // A member's code answers already_member (and is spent).
    const two = await f.create(alice, INV2);
    assert.equal((await f.redeem(bob, two.code)).already_member, true);
    assert.deepEqual(await f.codes(), []);
    // The invite's own refusals come back as accept_invite's replies: a revoked invite, after the code was made.
    const three = await f.create(alice, INV3);
    await f.db.query("UPDATE share_invites SET revoked_at = now() WHERE id=$1", [INV3]);
    assert.deepEqual(await f.redeem(watch2, three.code), { error: "This invite has been revoked" });
    assert.deepEqual(await f.codes(), [], "spent all the same");
  } finally { await f.db.close(); }
});

test("the same membership result as accept_invite, reply for reply", async () => {
  // Two identical worlds: one joins by the link, the other by a code for the same invite.
  const byLink = await world(), byCode = await world();
  try {
    const viaLink = async (uid, token) => (await byLink.as(uid, "SELECT accept_invite($1) AS r", [token]))[0].r;
    const viaCode = async (uid, invite) => byCode.redeem(uid, (await byCode.create(alice, invite)).code);
    // A new member, the owner and two members already on the list (already_member), and a new viewer.
    for (const [uid, token, invite] of [[watch, "link-one", INV], [alice, "link-two", INV2], [bob, "link-two", INV2], [watch2, "link-two", INV2], [carol, "link-three", INV3]]) {
      assert.deepEqual(await viaCode(uid, invite), await viaLink(uid, token), `${uid} ${token}`);
    }
    const state = async w => ({
      shares: (await w.db.query("SELECT list_id, user_id, role, display_name FROM list_shares ORDER BY list_id, user_id")).rows,
      feed: (await w.db.query("SELECT list_id, user_id, user_name, action FROM list_activity ORDER BY user_id, action")).rows,
      invites: (await w.db.query("SELECT id, use_count, used_by FROM share_invites ORDER BY id")).rows,
    });
    assert.deepEqual(await state(byCode), await state(byLink));
    // The 50-membership cap answers the same way.
    for (const w of [byLink, byCode]) {
      await w.db.query(`INSERT INTO auth.users(id,email) SELECT ('00000000-0000-4000-9000-' || lpad(g::text, 12, '0'))::uuid, g || '@x.test' FROM generate_series(1, 50) g`);
      await w.db.query(`INSERT INTO list_shares(list_id,user_id,role) SELECT $1, ('00000000-0000-4000-9000-' || lpad(g::text, 12, '0'))::uuid, 'viewer' FROM generate_series(1, 50) g`, [list]);
      await w.as(alice, "INSERT INTO share_invites(id,list_id,invited_by,role,token) VALUES ($1,$2,$3,'editor','cap-link')", [id(73), list, alice]);
    }
    const capped = await viaCode(stranger, id(73));
    assert.deepEqual(capped, { error: "This list already has 50 members" });
    assert.deepEqual(capped, await viaLink(stranger, "cap-link"));
    assert.deepEqual(await state(byCode), await state(byLink));
  } finally { await byLink.db.close(); await byCode.db.close(); }
});

test("normalisation: case, spaces and dashes don't matter; O reads as 0, I and L as 1; anything else is malformed", async () => {
  const f = await world();
  try {
    // A code is drawn until it holds a 0 and a 1, so the look-alikes are exercised.
    let code;
    for (let i = 0; i < 400 && !(code && /0/.test(code) && /1/.test(code)); i++) code = (await f.create(alice)).code;
    assert.ok(/0/.test(code) && /1/.test(code), code);
    const typed = ` ${code.toLowerCase().replace(/0/g, "o").replace("1", "I").replace(/1/g, "l").replace("-", " - ")} `;
    assert.equal((await f.redeem(watch, typed)).success, true, typed);
    const malformed = f.refusal("22023", "invalid_code", "invalid_code");
    for (const bad of ["", "   ", "ABCDE-FGHJ", "ABCDE-FGHJKM", "ABCDE-FGHJU", "ABCDE_FGHJK", "ÅBCDE-FGHJK", "ABCDE-FGHJK".repeat(4), null]) {
      await assert.rejects(f.redeem(watch2, bad), malformed, String(bad));
    }
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_join_code_attempts WHERE user_id=$1", [watch2])).rows[0].n, 0,
      "a malformed code isn't counted");
  } finally { await f.db.close(); }
});

test("expiry: a code past its 15 minutes is invalid, the same reply as an unknown one, and is swept", async () => {
  const f = await world();
  try {
    const { code } = await f.create(alice);
    const other = await f.create(alice, INV2);
    await f.db.query("UPDATE clearlist_join_codes SET created_at = created_at - interval '16 minutes', expires_at = expires_at - interval '16 minutes' WHERE invite_id=$1", [INV]);
    const unknown = await f.redeem(watch, "ZZZZZ-ZZZZZ");
    assert.deepEqual(await f.redeem(watch, code), unknown);
    assert.deepEqual(unknown, { error: "This code is not valid", code: "invalid_code" });
    assert.deepEqual((await f.codes()).map(c => c.invite_id), [INV2], "the expired code is gone");
    assert.equal((await f.redeem(watch, other.code)).success, true);
  } finally { await f.db.close(); }
});

test("rate limit: ten redemptions an hour per account; the eleventh is refused, even with the right code", async () => {
  const f = await world();
  try {
    for (let i = 0; i < 10; i++) assert.deepEqual(await f.redeem(watch, `ZZZZZ-ZZZ${i}Z`), { error: "This code is not valid", code: "invalid_code" });
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_join_code_attempts WHERE user_id=$1", [watch])).rows[0].n, 10,
      "every wrong guess is kept (a reply, not an exception, so nothing rolls back)");
    const { code } = await f.create(alice);
    const limited = f.refusal("42501", "rate_limited", "rate_limited");
    await assert.rejects(f.redeem(watch, code), limited);
    await assert.rejects(f.redeem(watch, "ZZZZZ-ZZZZZ"), limited);
    assert.equal((await f.codes()).length, 1, "a refused try spends no code");
    // Another account isn't held back by it.
    assert.deepEqual(await f.redeem(watch2, "ZZZZZ-ZZZZZ"), { error: "This code is not valid", code: "invalid_code" });
    // An hour on, the account may try again, and its old attempts (and everyone's) are swept.
    await f.anHourLater();
    assert.equal((await f.redeem(watch, code)).success, true);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_join_code_attempts")).rows, [{ user_id: watch }]);
  } finally { await f.db.close(); }
});

test("cascades: codes go with their invite and their creator; attempts with their account", async () => {
  const f = await world();
  try {
    await f.db.query("INSERT INTO trip_admins(trip_id,user_id,granted_by) VALUES ($1,$2,$3)", [list, bob, alice]);
    await f.create(alice, INV);
    await f.create(alice, INV2);
    await f.create(bob, INV3);
    await f.redeem(watch, "ZZZZZ-ZZZZZ");
    await f.redeem(bob, "ZZZZZ-ZZZZZ");
    // Alice deletes an invite (Stop Sharing deletes them all).
    await f.as(alice, "DELETE FROM share_invites WHERE id=$1", [INV]);
    assert.deepEqual((await f.codes()).map(c => c.invite_id).sort(), [INV2, INV3].sort());
    // Bob's account goes: his code and his attempts with it.
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [bob]);
    assert.deepEqual((await f.codes()).map(c => c.invite_id), [INV2]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_join_code_attempts")).rows, [{ user_id: watch }]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [watch]);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_join_code_attempts")).rows, []);
    // The list goes: its invites, and their codes.
    await f.db.query("DELETE FROM grocery_lists WHERE id=$1", [list]);
    assert.deepEqual(await f.codes(), []);
  } finally { await f.db.close(); }
});

test("privileges: no client touches the tables; the RPCs are authenticated only; the invite helper is nobody's", async () => {
  const f = await world();
  try {
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed, config] of [
      ["public.clearlist_create_join_code(uuid)", ["authenticated"], ['search_path=""']],
      ["public.clearlist_redeem_join_code(text)", ["authenticated"], ['search_path=""']],
      ["public.clearlist_accept_invite_row(uuid,uuid)", [], ['search_path=""']],
      ["public.clearlist_sweep_join_codes()", [], ['search_path=""']],
      ["public.clearlist_watch_standalone()", ["service_role"], ['search_path=""']],
      // accept_invite keeps its grants and its search_path.
      ["public.accept_invite(text)", ["authenticated", "service_role"], ["search_path=public, pg_temp"]],
    ]) {
      for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
      const row = (await f.db.query("SELECT prosecdef, proconfig FROM pg_proc WHERE oid = $1::regprocedure", [fn])).rows[0];
      assert.deepEqual(row, { prosecdef: true, proconfig: config }, fn);
    }
    await assert.rejects(f.as(watch, "SELECT clearlist_accept_invite_row($1,$2)", [INV, watch]), /permission denied/);
    await assert.rejects(f.service("SELECT clearlist_accept_invite_row($1,$2)", [INV, watch]), /permission denied/);
    for (const table of ["clearlist_join_codes", "clearlist_join_code_attempts", "clearlist_watch_settings"]) {
      for (const role of ["anon", "authenticated"]) {
        for (const p of ["SELECT", "INSERT", "UPDATE", "DELETE"]) {
          assert.equal((await f.db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, p])).rows[0].ok, false, `${role} ${p} ${table}`);
        }
      }
      assert.equal((await f.db.query("SELECT relrowsecurity FROM pg_class WHERE oid = $1::regclass", [`public.${table}`])).rows[0].relrowsecurity, true, table);
      await f.asUser(alice);
      await assert.rejects(f.db.query(`SELECT * FROM ${table}`), /permission denied/, table);
      await f.admin();
    }
    // Neither the code nor its hash ever comes back to anyone but its creator, once.
    const { code } = await f.create(alice);
    assert.equal(JSON.stringify(await f.redeem(watch, code)).includes(code), false);
  } finally { await f.db.close(); }
});

test("accept_invite is unchanged for its callers: replies, refusals and the single use", async () => {
  const f = await world({ on: false });
  try {
    const accept = (uid, token) => f.as(uid, "SELECT accept_invite($1) AS r", [token]).then(r => r[0].r);
    assert.deepEqual(await accept(watch, ""), { error: "This invite link is not valid" });
    assert.deepEqual(await accept(watch, "no-such-link"), { error: "This invite link is not valid" });
    assert.deepEqual(await accept(pending, "link-one"), { error: "Account unavailable" });
    await f.asUser(null);
    assert.deepEqual((await f.db.query("SELECT accept_invite('link-one') AS r")).rows[0].r, { error: "Account unavailable" });
    await f.admin();
    const joined = await accept(watch, " link-one ");
    assert.deepEqual([joined.success, joined.already_member, joined.role, joined.layout], [true, false, "editor", null]);
    assert.deepEqual(await accept(watch2, "link-one"), { error: "This invite has already been used" });
    assert.equal((await accept(watch, "link-one")).error, "This invite has already been used");
    assert.deepEqual(await accept(alice, "link-two"), { ...await accept(alice, "link-two"), already_member: true, role: "owner" });
    await f.db.query("UPDATE share_invites SET expires_at = now() - interval '1 second' WHERE id=$1", [INV3]);
    assert.deepEqual(await accept(watch2, "link-three"), { error: "This invite has expired" });
    // Join codes are switched off here, and accept_invite doesn't care.
    assert.equal((await accept(watch2, "link-two")).success, true);
  } finally { await f.db.close(); }
});
