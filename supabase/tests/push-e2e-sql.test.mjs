// End-to-end push keys in the database (20261218140000_push_e2e_keys; docs/gdpr/PUSH_E2E.md): the register call with a
// key, the service-only key table, rotation, every way a key is deleted, that nothing but two functions can reach it, and
// the two notifiers' real stores reading it. Against the recovered live schema and every pending migration (PGlite).
import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import test from "node:test";
import { alice, bob, carol, fcmToken, id, list, pending, sharedList, token } from "./scan-fixture.mjs";
import { createNotifyHandler, supabaseNotifyStore } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { supabaseNotifyStore as inboxNotifyStore } from "../functions/inbox-worker/notify.ts";
import { openAlert } from "../functions/_shared/push-e2e.ts";
import { pushKeys } from "./notify-fixtures.mjs";
import { baseDb, patch } from "./schema-fixture.mjs";

const VERSION = "20261218140000";
const newKey = () => randomBytes(32).toString("base64");
const bytes = b64 => new Uint8Array(Buffer.from(b64, "base64"));

/** The shared list, with registration in all three shapes: the iPhone's two arguments, Android's three, and with a key. */
async function world() {
  const f = await sharedList();
  const registerKeyed = (uid, t, key, platform = "apns", env = "production") =>
    f.as(uid, "SELECT clearlist_register_push_device(p_token => $1, p_environment => $2, p_platform => $3, p_key => $4)", [t, env, platform, key]);
  /** Without a platform, as the iPhone app will call it: { p_token, p_environment, p_key }. */
  const registerKeyedIphone = (uid, t, key) =>
    f.as(uid, "SELECT clearlist_register_push_device(p_token => $1, p_environment => 'production', p_key => $2)", [t, key]);
  /** The stored keys, read as the table's owner (tests only; no client or service role can). */
  const stored = async () => (await f.db.query("SELECT token, encode(key, 'base64') AS key, created_at FROM clearlist_push_device_keys ORDER BY token")).rows;
  return { ...f, registerKeyed, registerKeyedIphone, stored };
}

test("the migration only adds: a new table, the register call's defaulted p_key and the service-role lookup", async () => {
  const sql = patch(VERSION);
  assert.doesNotMatch(sql, /\bDROP\s+(TABLE|COLUMN|VIEW|POLICY|TRIGGER)\b/i);
  assert.deepEqual([...sql.matchAll(/\bDROP\s+FUNCTION\s+([^;]+);/gi)].map(m => m[1].trim()), ["public.clearlist_register_push_device(text, text, text)"]);
  const before = await baseDb({ skip: [VERSION] });
  const after = await baseDb();
  try {
    const fns = async db => (await db.query(`SELECT p.oid::regprocedure::text AS fn FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
      AND p.proname IN ('clearlist_register_push_device', 'clearlist_push_keys_for') ORDER BY 1`)).rows.map(r => r.fn);
    assert.deepEqual(await fns(before.db), ["clearlist_register_push_device(text,text,text)"]);
    assert.deepEqual(await fns(after.db), ["clearlist_push_keys_for(text[])", "clearlist_register_push_device(text,text,text,text)"]);
    // Every definer has an empty search path.
    const defs = (await after.db.query(`SELECT p.proname, p.prosecdef, p.proconfig FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
      AND p.proname IN ('clearlist_register_push_device', 'clearlist_push_keys_for') ORDER BY 1`)).rows;
    for (const d of defs) assert.deepEqual([d.prosecdef, d.proconfig], [true, ['search_path=""']], d.proname);
  } finally { await before.db.close(); await after.db.close(); }
});

test("the key table: RLS on, no privilege for anon, authenticated or the service role; the lookup is the service role's alone", async () => {
  const f = await world();
  try {
    await f.registerKeyed(bob, token("b"), newKey());
    assert.equal((await f.db.query("SELECT relrowsecurity AS on FROM pg_class WHERE oid = 'public.clearlist_push_device_keys'::regclass")).rows[0].on, true);
    assert.deepEqual((await f.db.query("SELECT count(*)::int AS n FROM pg_policies WHERE tablename = 'clearlist_push_device_keys'")).rows[0].n, 0);
    for (const role of ["anon", "authenticated", "service_role"]) {
      for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"]) {
        assert.equal((await f.db.query("SELECT has_table_privilege($1, 'public.clearlist_push_device_keys', $2) AS ok", [role, priv])).rows[0].ok, false, `${role} ${priv}`);
      }
      for (const column of ["token", "key", "created_at"]) {
        assert.equal((await f.db.query("SELECT has_column_privilege($1, 'public.clearlist_push_device_keys', $2, 'SELECT') AS ok", [role, column])).rows[0].ok, false, `${role} ${column}`);
      }
    }
    // As each role, as PostgREST would run it: refused outright, not filtered to nothing.
    for (const [who, run] of [["bob", sql => f.as(bob, sql)], ["anon", sql => f.as(null, sql)], ["service", sql => f.service(sql)]]) {
      await assert.rejects(run("SELECT * FROM clearlist_push_device_keys"), /permission denied/, who);
      await assert.rejects(run("SELECT key FROM clearlist_push_device_keys WHERE token = 'x'"), /permission denied/, who);
      await assert.rejects(run(`INSERT INTO clearlist_push_device_keys(token, key) VALUES ('${token("b")}', '\\x00')`), /permission denied/, who);
      await assert.rejects(run("UPDATE clearlist_push_device_keys SET key = key"), /permission denied/, who);
      await assert.rejects(run("DELETE FROM clearlist_push_device_keys"), /permission denied/, who);
    }
    const may = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, fn])).rows[0].ok;
    for (const [fn, allowed] of [
      ["public.clearlist_push_keys_for(text[])", ["service_role"]],
      ["public.clearlist_register_push_device(text,text,text,text)", ["authenticated"]],
    ]) for (const role of ["anon", "authenticated", "service_role"]) assert.equal(await may(role, fn), allowed.includes(role), `${role} ${fn}`);
    await assert.rejects(f.as(bob, "SELECT clearlist_push_keys_for($1)", [[token("b")]]), /permission denied/);
    await assert.rejects(f.as(null, "SELECT clearlist_push_keys_for($1)", [[token("b")]]), /permission denied/);
    // The register call answers nothing: a client never reads a key back, not even its own.
    assert.deepEqual(await f.as(bob, "SELECT clearlist_register_push_device(p_token => $1, p_environment => 'production', p_key => $2) AS r", [token("b"), newKey()]), [{ r: "" }]);
  } finally { await f.db.close(); }
});

test("registering: the two- and three-argument calls still work; a key is stored, kept on a resend, replaced on rotation, removed by a keyless call", async () => {
  const f = await world();
  try {
    // Today's calls, unchanged: no key.
    await f.register(alice, token("a"));
    await f.register(carol, fcmToken("c"), "production", "fcm");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 2);
    assert.deepEqual(await f.stored(), []);
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [token("a"), fcmToken("c")] }), []);

    // The iPhone with a key (no platform: APNs), its token in capitals as Apple's hex may come.
    const k1 = newKey();
    await f.registerKeyedIphone(bob, token("b").toUpperCase(), k1);
    assert.deepEqual((await f.stored()).map(r => [r.token, r.key]), [[token("b"), k1]]);
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [token("b"), token("a"), "nope"] }), [{ token: token("b"), key: k1 }]);
    // A launch re-sends the same key: nothing changes, its created_at stays.
    await f.db.query("UPDATE clearlist_push_device_keys SET created_at = created_at - interval '3 days'");
    const before = (await f.stored())[0].created_at;
    await f.registerKeyedIphone(bob, token("b"), k1);
    assert.deepEqual((await f.stored())[0].created_at, before);
    // Rotation: the new key replaces it.
    const k2 = newKey();
    await f.registerKeyedIphone(bob, token("b"), k2);
    assert.deepEqual((await f.stored()).map(r => r.key), [k2]);
    assert.ok((await f.stored())[0].created_at > before);
    // Android with a key: case kept.
    const k3 = newKey();
    await f.registerKeyed(carol, fcmToken("c"), k3, "fcm");
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [fcmToken("c"), fcmToken("c").toLowerCase()] }), [{ token: fcmToken("c"), key: k3 }]);
    // An older app on that phone registers without a key: the key goes, so nothing is sealed to a key it lacks.
    await f.register(carol, fcmToken("c"), "production", "fcm");
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [fcmToken("c")] }), []);
    // The phone signs into another account with a new key: the device moves, the key is the new one.
    const k4 = newKey();
    await f.registerKeyedIphone(alice, token("b"), k4);
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_push_devices WHERE token = $1", [token("b")])).rows, [{ user_id: alice }]);
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [token("b")] }), [{ token: token("b"), key: k4 }]);
    // The lookup is defensive about its input.
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: null }), []);
    assert.deepEqual(await f.call("clearlist_push_keys_for", { p_tokens: [] }), []);
  } finally { await f.db.close(); }
});

test("a malformed key refuses the whole call, and the error never carries the key", async () => {
  const f = await world();
  try {
    const good = newKey();
    const last43 = good.slice(0, 42) + "B="; // 43rd character with stray bits: not canonical
    for (const bad of [
      good.replace("=", ""), `${good}=`, good.slice(1), randomBytes(31).toString("base64"), randomBytes(33).toString("base64"),
      Buffer.alloc(32).toString("base64"), last43, good.replace(/[+/]/g, "-").replace(/^./, "-"), ` ${good}`, `${good}\n`,
      randomBytes(32).toString("hex"), randomBytes(32).toString("base64url"), "", "x".repeat(10000),
    ]) {
      const err = await f.registerKeyedIphone(bob, token("b"), bad).then(() => null, e => e);
      assert.ok(err, `accepted ${JSON.stringify(bad).slice(0, 50)}`);
      assert.equal(err.code, "22023");
      assert.equal(err.message, "Invalid push key");
      for (const field of ["message", "detail", "hint", "where"]) {
        if (bad.length >= 8) assert.ok(!String(err[field] ?? "").includes(bad.trim()), `${field} echoes the key`);
      }
    }
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices")).rows[0].n, 0, "nothing registered");
    assert.deepEqual(await f.stored(), []);
    // The device's own checks still come first, and an inactive account can't store a key.
    await assert.rejects(f.registerKeyedIphone(bob, "xyz", good), /Invalid push device/);
    await assert.rejects(f.registerKeyedIphone(pending, token("d"), good), /Account unavailable/);
    await assert.rejects(f.as(null, "SELECT clearlist_register_push_device(p_token => $1, p_environment => 'production', p_key => $2)", [token("e"), good]), /permission denied/);
    assert.deepEqual(await f.stored(), []);
  } finally { await f.db.close(); }
});

test("a key goes with its device: unregister (sign-out), a dead token, the 20-device cap and account deletion", async () => {
  const f = await world();
  try {
    const keyed = async (uid, t, platform = "apns") => f.registerKeyed(uid, t, newKey(), platform);
    // Sign-out: unregister. Only the owner's own call removes it.
    await keyed(bob, token("b"));
    await f.as(alice, "SELECT clearlist_unregister_push_device($1)", [token("b")]);
    assert.equal((await f.stored()).length, 1);
    await f.as(bob, "SELECT clearlist_unregister_push_device($1)", [token("b").toUpperCase()]);
    assert.deepEqual(await f.stored(), []);
    // A dead token APNs or FCM reported (list-notify and the inbox notifier forget it).
    await keyed(carol, fcmToken("c"), "fcm");
    await f.call("clearlist_forget_push_devices", { p_tokens: [fcmToken("c")] });
    assert.deepEqual(await f.stored(), []);
    // The service role deleting device rows directly (an operator's clean-up) takes the keys too, though it can't touch them.
    await keyed(carol, fcmToken("c"), "fcm");
    await f.service("DELETE FROM clearlist_push_devices WHERE user_id = $1", [carol]);
    assert.deepEqual(await f.stored(), []);
    // The 20-device cap: the least recently seen devices go, keys and all.
    for (let i = 0; i < 22; i++) await keyed(bob, i.toString(16).padStart(64, "0"));
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices WHERE user_id = $1", [bob])).rows[0].n, 20);
    assert.equal((await f.stored()).length, 20);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_device_keys k LEFT JOIN clearlist_push_devices d USING (token) WHERE d.token IS NULL")).rows[0].n, 0);
    // Account deletion (delete-account removes the auth user): devices and keys go with it; others' stay.
    await keyed(alice, token("a"));
    await f.db.query("DELETE FROM auth.users WHERE id = $1", [bob]);
    assert.deepEqual((await f.stored()).map(r => r.token), [token("a")]);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_push_devices WHERE user_id = $1", [bob])).rows[0].n, 0);
    // No key without its device: the foreign key refuses an orphan.
    await assert.rejects(f.db.query("INSERT INTO clearlist_push_device_keys(token, key) VALUES ($1, $2)", [token("f"), randomBytes(32)]), /foreign key/);
    await assert.rejects(f.db.query("INSERT INTO clearlist_push_device_keys(token, key) VALUES ($1, $2)", [token("a"), randomBytes(16)]), /check constraint|duplicate key/);
  } finally { await f.db.close(); }
});

test("nothing else can reach a key: only the register call and the notifiers' lookup name the table; no view, trigger, publication or export does", async () => {
  const f = await world();
  try {
    const readers = (await f.db.query(`SELECT p.oid::regprocedure::text AS fn FROM pg_proc p
      WHERE p.pronamespace = 'public'::regnamespace AND p.prosrc ILIKE '%clearlist_push_device_keys%' ORDER BY 1`)).rows.map(r => r.fn);
    assert.deepEqual(readers, ["clearlist_push_keys_for(text[])", "clearlist_register_push_device(text,text,text,text)"]);
    assert.deepEqual((await f.db.query("SELECT viewname FROM pg_views WHERE definition ILIKE '%clearlist_push_device_keys%'")).rows, []);
    assert.deepEqual((await f.db.query("SELECT tgname FROM pg_trigger WHERE tgrelid = 'public.clearlist_push_device_keys'::regclass AND NOT tgisinternal")).rows, []);
    assert.deepEqual((await f.db.query("SELECT pubname FROM pg_publication_tables WHERE tablename = 'clearlist_push_device_keys'")).rows, [], "never sent over realtime");
    // The key is the only binary column a client can't see, and no client-callable function returns bytea or the table's rows.
    const clientFns = (await f.db.query(`SELECT p.oid::regprocedure::text AS fn FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace
      AND has_function_privilege('authenticated', p.oid, 'EXECUTE') AND p.prosrc ILIKE '%push_device_keys%'`)).rows.map(r => r.fn);
    assert.deepEqual(clientFns, ["clearlist_register_push_device(text,text,text,text)"]);
  } finally { await f.db.close(); }
});

test("the real stores: list-notify and the inbox notifier read keys through clearlist_push_keys_for, and an alert is sealed end to end", async () => {
  const f = await world();
  try {
    const iphoneKey = newKey(), androidKey = newKey();
    await f.registerKeyedIphone(alice, token("a"), iphoneKey);
    await f.registerKeyed(carol, fcmToken("c"), androidKey, "fcm");
    await f.register(carol, token("c")); // Carol's older iPhone: no key
    const store = supabaseNotifyStore(f.client);
    assert.deepEqual(await store.keys([token("a"), fcmToken("c"), token("c")]), new Map([[token("a"), iphoneKey], [fcmToken("c"), androidKey]]));
    assert.deepEqual(await inboxNotifyStore(f.client).keys([token("a"), token("c")]), new Map([[token("a"), iphoneKey]]));
    const broken = supabaseNotifyStore({ getUser: async () => ({ data: { user: null }, error: null }), rpc: async () => ({ data: null, error: { message: iphoneKey } }) });
    const err = await broken.keys([token("a")]).then(() => null, e => e);
    assert.equal(err.message, "Push keys lookup failed", "a store error never carries the database's text");

    // Bob ticks Cake; the real handler over the real store sends to Alice's and Carol's devices.
    resetProviderToken(); resetFcmAccessToken();
    await f.tick(bob, id(21));
    const out = [];
    const handler = createNotifyHandler(store, await pushKeys(), async (url, init) => {
      if (String(url).includes("oauth2")) return Response.json({ access_token: "fcm-access", expires_in: 3600 });
      out.push({ url: String(url), json: JSON.parse(init.body) });
      return new Response(null, { status: 200 });
    });
    const res = await handler(new Request("https://x.test", { method: "POST", headers: { Authorization: "Bearer bob-session" },
      body: JSON.stringify({ listId: list, kind: "collected" }) }));
    assert.deepEqual(await res.json(), { sent: 3 });
    const expected = { title: "🎉 Party", body: "Bob collected Cake", thread: list, data: { listID: list } };
    const toAlice = out.find(o => o.url.endsWith(token("a"))).json;
    assert.deepEqual(Object.keys(toAlice), ["aps", "e2e"]);
    assert.deepEqual(await openAlert([bytes(iphoneKey)], toAlice.e2e), expected);
    const toCarolAndroid = out.find(o => o.json.message?.token === fcmToken("c")).json.message;
    assert.equal(toCarolAndroid.notification, undefined);
    assert.deepEqual(await openAlert([bytes(androidKey)], toCarolAndroid.data), expected);
    const toCarolIphone = out.find(o => o.url.endsWith(token("c"))).json;
    assert.deepEqual(toCarolIphone, { aps: { alert: { title: "🎉 Party", body: "Bob collected Cake" }, sound: "default", "thread-id": list }, listID: list });
  } finally { await f.db.close(); }
});
