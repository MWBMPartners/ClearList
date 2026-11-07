import assert from "node:assert/strict";
import test from "node:test";
import { alice, bob, carol, id, list, pending, sharedList } from "./scan-fixture.mjs";

// Links on items (20261107120000) against the recovered live schema and every
// pending migration: link-preview's per-account rate limit, and the
// list_items.link column's CHECK and access. PGlite runs one connection, so
// "simultaneous" calls below are queued: they prove the persisted per-user
// semantics, not real multi-connection lock timing, which needs staging.

const dave = id(5);   // on nobody's list
const kettle = id(21);

async function fixture() {
  const f = await sharedList();
  await f.db.exec(`INSERT INTO auth.users(id,email) VALUES ('${dave}','dave@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) VALUES ('${dave}','Dave','dave@example.test');`);
  const reserve = uid => f.call("clearlist_reserve_link_preview", { p_user: uid });
  /** Earlier previews: [n] link-preview rows [ago] (an interval) before now. */
  const seed = (uid, n, ago, endpoint = "link-preview") => f.db.query(`INSERT INTO clearlist_api_usage(user_id,endpoint,success,called_at)
    SELECT $1,$2,true,now() - $3::interval FROM generate_series(1,$4)`, [uid, endpoint, ago, n]);
  const usage = async uid => (await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage WHERE user_id=$1 AND endpoint='link-preview'", [uid])).rows[0].n;
  return { ...f, reserve, seed, usage };
}

const allowed = { allowed: true, reason: null, retry_after: null };
/** A refusal whose retry_after is [seconds] less the few the test itself took. */
function rateLimited(reply, seconds, message) {
  assert.equal(reply.allowed, false, message);
  assert.equal(reply.reason, "rate_limited", message);
  assert.ok(reply.retry_after <= seconds && reply.retry_after > seconds - 30, `${message}: retry_after ${reply.retry_after}, expected about ${seconds}`);
}

test("60 previews per hour, then rate_limited until the oldest is an hour old", async () => {
  const f = await fixture();
  try {
    for (let i = 1; i <= 60; i++) assert.deepEqual(await f.reserve(alice), allowed, `preview ${i}`);
    rateLimited(await f.reserve(alice), 3600, "the 61st");
    // A refusal fetches nothing, so it isn't counted.
    assert.equal(await f.usage(alice), 60);
    // The same 60 made 30 minutes ago: the window frees in about 1800 s.
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '30 minutes' WHERE user_id=$1", [alice]);
    rateLimited(await f.reserve(alice), 1800, "30 minutes later");
    await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '61 minutes' WHERE user_id=$1", [alice]);
    assert.deepEqual(await f.reserve(alice), allowed);
  } finally { await f.db.close(); }
});

test("300 previews per 24 hours, and when both windows are full the later one decides", async () => {
  const f = await fixture();
  try {
    // 299 earlier today, none this hour: the 300th is allowed, the 301st waits
    // until the oldest is 24 hours old (22 hours from now).
    await f.seed(alice, 299, "2 hours");
    assert.deepEqual(await f.reserve(alice), allowed);
    rateLimited(await f.reserve(alice), 22 * 3600, "the 301st");
    assert.equal(await f.usage(alice), 300);
    // Older than 24 hours no longer counts.
    await f.seed(bob, 1000, "25 hours");
    assert.deepEqual(await f.reserve(bob), allowed);
    // Both full: 60 this hour and 300 today. The day frees first (in 5
    // minutes), the hour in 50, so the answer is 50 minutes; and the reverse.
    await f.seed(carol, 240, "23 hours 55 minutes");
    await f.seed(carol, 60, "10 minutes");
    rateLimited(await f.reserve(carol), 3000, "hour later than day");
    await f.seed(dave, 240, "23 hours");
    await f.seed(dave, 60, "55 minutes");
    rateLimited(await f.reserve(dave), 3600, "day later than hour");
  } finally { await f.db.close(); }
});

test("limits are per account; scans and previews are counted apart", async () => {
  const f = await fixture();
  try {
    await f.seed(alice, 60, "1 minute");
    rateLimited(await f.reserve(alice), 3540, "alice");
    assert.deepEqual(await f.reserve(bob), allowed);
    // Receipt scans in clearlist_api_usage don't use up previews...
    await f.seed(bob, 100, "1 minute", "parse-receipt");
    assert.deepEqual(await f.reserve(bob), allowed);
    // ...and previews don't use up the AI-scan allowance.
    const before = await f.balance(alice);
    assert.equal(before.freeScansRemaining, 4);
    for (let i = 0; i < 5; i++) await f.reserve(carol);
    assert.deepEqual(await f.balance(alice), before);
    assert.deepEqual(await f.balance(carol), before);
    assert.equal((await f.call("clearlist_reserve_receipt_scan", { p_user: alice })).allowed, true);
  } finally { await f.db.close(); }
});

// Smoke test only: PGlite serialises connections, so this passes even without the advisory lock. Whether the lock
// stops two real connections is checked by hand on staging (BACKEND_REVIEW.md, 7 November: item links).
test("queued simultaneous requests still stop at the hourly limit (smoke; not a lock test)", async () => {
  const f = await fixture();
  try {
    await f.seed(alice, 58, "1 minute");
    const replies = await Promise.all([f.reserve(alice), f.reserve(alice), f.reserve(alice), f.reserve(alice)]);
    assert.equal(replies.filter(r => r.allowed).length, 2);
    assert.deepEqual(replies.filter(r => !r.allowed).map(r => r.reason), ["rate_limited", "rate_limited"]);
    assert.equal(await f.usage(alice), 60);
  } finally { await f.db.close(); }
});

test("accounts being deleted, deleted or unknown get account_unavailable and nothing is recorded", async () => {
  const f = await fixture();
  try {
    const unavailable = { allowed: false, reason: "account_unavailable", retry_after: null };
    assert.deepEqual(await f.reserve(pending), unavailable);
    assert.deepEqual(await f.reserve(id(99)), unavailable);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [dave]);
    assert.deepEqual(await f.reserve(dave), unavailable);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_api_usage")).rows[0].n, 0);
    await assert.rejects(f.call("clearlist_reserve_link_preview", { p_user: null }), /Invalid link preview reservation/);
  } finally { await f.db.close(); }
});

test("only service_role reserves; clients can't spend, reset or read another account's previews; no URL is stored", async () => {
  const f = await fixture();
  try {
    await f.reserve(alice);
    await f.reserve(bob);
    for (const [uid, role] of [[null, "anon"], [alice, "authenticated"]]) {
      await f.asUser(uid, role);
      for (const target of [alice, bob]) {
        await assert.rejects(f.db.query("SELECT clearlist_reserve_link_preview($1)", [target]), /permission denied/, `${role} for ${target}`);
      }
    }
    await f.admin();
    const may = async role => (await f.db.query("SELECT has_function_privilege($1, 'public.clearlist_reserve_link_preview(uuid)', 'EXECUTE') AS ok", [role])).rows[0].ok;
    assert.deepEqual([await may("anon"), await may("authenticated"), await may("service_role")], [false, false, true]);
    const fn = (await f.db.query(`SELECT p.prosecdef, p.proconfig, pg_get_function_identity_arguments(p.oid) AS args,
        EXISTS (SELECT 1 FROM aclexplode(p.proacl) a WHERE a.grantee = 0) AS public_execute
      FROM pg_proc p WHERE p.oid = 'public.clearlist_reserve_link_preview(uuid)'::regprocedure`)).rows[0];
    assert.deepEqual(fn, { prosecdef: true, proconfig: ['search_path=""'], args: "p_user uuid", public_execute: false });

    // The usage table stays service-written: a signed-in client can't add rows
    // (for itself or to use up someone else's previews), age or delete its own.
    await f.asUser(alice);
    for (const target of [alice, bob]) {
      await assert.rejects(f.db.query("INSERT INTO clearlist_api_usage(user_id,endpoint,success) VALUES($1,'link-preview',true)", [target]), /row-level security/);
    }
    assert.equal((await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '2 days' WHERE endpoint='link-preview' RETURNING id")).rows.length, 0);
    assert.equal((await f.db.query("DELETE FROM clearlist_api_usage WHERE endpoint='link-preview' RETURNING id")).rows.length, 0);
    // It reads its own rows only.
    assert.deepEqual((await f.db.query("SELECT user_id FROM clearlist_api_usage")).rows, [{ user_id: alice }]);
    await f.admin();
    assert.equal(await f.usage(alice), 1);
    assert.equal(await f.usage(bob), 1);

    // A reservation records who and when, nothing about the page.
    const rows = (await f.db.query("SELECT endpoint, success, model, input_tokens, output_tokens, latency_ms, error_code, row_to_json(a)::text AS whole FROM clearlist_api_usage a")).rows;
    for (const { whole, ...row } of rows) {
      assert.deepEqual(row, { endpoint: "link-preview", success: true, model: null, input_tokens: null, output_tokens: null, latency_ms: null, error_code: null });
      assert.doesNotMatch(whole, /https?:|example/);
    }
  } finally { await f.db.close(); }
});

// ── list_items.link ─────────────────────────────────────────────────────────

/** The shared rules' set S (design §2), as listed there. */
const setS = [[0x09, 0x0d], [0x20], [0x85], [0xa0], [0x1680], [0x2000, 0x200a], [0x2028], [0x2029], [0x202f], [0x205f], [0x3000],
  [0x01, 0x1f], [0x7f, 0x9f], // C0 (U+0000 can't be stored in text at all) and C1
  [0x200b], [0x200c], [0x200d], [0x2060], [0xfeff]]
  .flatMap(([from, to = from]) => Array.from({ length: to - from + 1 }, (_, i) => from + i));
const hex = cp => `U+${cp.toString(16).toUpperCase().padStart(4, "0")}`;

test("list_items.link: an https link of up to 2048 characters with nothing from set S or a backslash", async () => {
  const f = await fixture();
  const set = link => f.db.query("UPDATE list_items SET link=$1 WHERE id=$2 RETURNING link", [link, kettle]);
  const refused = (link, why) => assert.rejects(set(link), /list_items_link_check/, why);
  try {
    // An older app's insert has no link.
    await f.db.query("INSERT INTO list_items(id,list_id,user_id,name) VALUES($1,$2,$3,'Plates')", [id(25), list, alice]);
    assert.equal((await f.db.query("SELECT link FROM list_items WHERE id=$1", [id(25)])).rows[0].link, null);

    const fits = "https://example.com/" + "é".repeat(2048 - 20); // 2048 characters, more bytes
    assert.equal([...fits].length, 2048);
    for (const link of ["https://www.johnlewis.com/le-creuset/p123", "https://example.com/Path?q=1#frag", "https://example.com/café",
      "https://xn--bcher-kva.de/", "https://example.com/" + "a".repeat(2028), fits, null]) {
      assert.deepEqual((await set(link)).rows, [{ link }], String(link).slice(0, 40));
    }
    await refused(fits + "é", "2049 characters");
    await refused("https://example.com/" + "a".repeat(2029), "2049 ASCII characters");
    for (const link of ["http://example.com/", "HTTPS://example.com/", "ftp://example.com/", "javascript:alert(1)", "example.com/item", "", "https:/example.com"]) {
      await refused(link, link);
    }
    await refused("https://example.com\\@evil.com/", "backslash");
    for (const cp of setS) await refused(`https://example.com/a${String.fromCodePoint(cp)}b`, hex(cp));
    await refused(" https://example.com/", "leading space");
    await refused("https://example.com/\n", "trailing newline");
    // Characters outside S pass, as the apps keep them (format characters such
    // as U+00AD and U+200E, S's neighbours, an emoji).
    for (const cp of [0x21, 0x7e, 0xa1, 0xad, 0x1681, 0x1fff, 0x200e, 0x2027, 0x202a, 0x2030, 0x205e, 0x2061, 0x3001, 0xfefe, 0x1f600]) {
      const link = `https://example.com/a${String.fromCodePoint(cp)}b`;
      assert.deepEqual((await set(link)).rows, [{ link }], hex(cp));
    }
  } finally { await f.db.close(); }
});

test("list_items.link: owners and editors set and clear it; viewers, strangers and accounts being deleted can't", async () => {
  const f = await fixture();
  const link = "https://www.example.com/kettle";
  const row = async () => (await f.db.query("SELECT link, version, last_modified_by FROM list_items WHERE id=$1", [kettle])).rows[0];
  try {
    const before = await row();
    assert.deepEqual(await f.as(bob, "UPDATE list_items SET link=$1 WHERE id=$2 RETURNING link", [link, kettle]), [{ link }]);
    const after = await row();
    assert.deepEqual([after.version, after.last_modified_by], [before.version + 1, bob]);
    await f.as(alice, "INSERT INTO list_items(id,list_id,user_id,name,link) VALUES($1,$2,$3,'Tent',$4)", [id(26), list, alice, "https://example.com/tent"]);
    // Every member reads it, viewers included.
    assert.deepEqual(await f.as(carol, "SELECT link FROM list_items WHERE id=ANY($1) ORDER BY name", [[kettle, id(26)]]),
      [{ link }, { link: "https://example.com/tent" }]);
    for (const uid of [carol, dave, pending]) {
      assert.deepEqual(await f.as(uid, "UPDATE list_items SET link='https://evil.example/' WHERE id=$1 RETURNING id", [kettle]), [], uid);
      await assert.rejects(f.as(uid, "INSERT INTO list_items(list_id,user_id,name,link) VALUES($1,$2,'Spam','https://evil.example/')", [list, uid]), uid);
    }
    assert.deepEqual(await f.as(dave, "SELECT link FROM list_items"), []);
    assert.equal((await row()).link, link);
    // Clearing sends an explicit null.
    assert.deepEqual(await f.as(alice, "UPDATE list_items SET link=NULL WHERE id=$1 RETURNING link", [kettle]), [{ link: null }]);
  } finally { await f.db.close(); }
});
