// GDPR sweep S-01 (docs/gdpr/BASELINE_DB.md DB-07): the account-wide export, clearlist_account_export
// (20261218150200_gdpr_account_export; android/docs/API_CONTRACT.md "Account export").
//
// Completeness for the seeded leaver is measured table by table in gdpr-erasure.test.mjs (EXPORT_KNOWN). Here:
// - only the caller's own data: Kai's export holds nothing of Ava's own, and Ava's holds no other person's e-mail or phone;
// - no secrets: no token, token hash, keyed hash, capture-key hash or push key, under any name;
// - paging: any page size gives the same rows, in order, once each; bad cursors and limits are refused;
// - who may call it: a signed-in, active account only (not anon, not the service role, not an account being deleted).
import assert from "node:assert/strict";
import test from "node:test";
import { AVA, KAI, seed, sha, world } from "./gdpr/db-world.mjs";
import { findLeaks } from "./gdpr/scan.mjs";
import { PERSONAS } from "./gdpr/personas.mjs";

const compact = s => s.replace(/-/g, "");

/** Every page of [uid]'s export at [limit] rows a page: {pages, rows: {section: [row]}, account}. */
async function exportAll(w, uid, limit = 500) {
  const pages = [];
  let cursor = null;
  for (let i = 0; i < 500; i++) {
    const r = await w.call(uid, "clearlist_account_export", { p_cursor: cursor, p_limit: limit });
    assert.equal(r.ok, true, r.message);
    pages.push(r.data);
    assert.equal(Object.values(r.data.sections).reduce((n, s) => n + s.length, 0) <= limit, true, "a page holds at most p_limit rows");
    if (!r.data.more) break;
    cursor = r.data.cursor;
  }
  const rows = {};
  for (const p of pages) for (const [k, v] of Object.entries(p.sections)) (rows[k] ??= []).push(...v);
  return { pages, rows, account: pages[0].account };
}

async function seeded() {
  const w = await world();
  const ids = await seed(w);
  return { w, ids };
}

test("the account export holds the caller's own data and points at the inbox export", async () => {
  const { w, ids } = await seeded();
  try {
    const { account, rows, pages } = await exportAll(w, AVA.userId);
    assert.equal(pages.length, 1);
    assert.equal(pages[0].user_id, AVA.userId);
    assert.deepEqual([account.profile.id, account.profile.display_name, account.auth.email], [AVA.userId, AVA.displayName, AVA.canaries[1].value]);
    assert.deepEqual(account.push_devices.map(d => d.platform), ["apns"]);
    // Her Live Activity (20261220100000), without its device or activity token.
    assert.deepEqual(account.live_activities.map(a => [a.kind, a.list_ids, Object.keys(a).sort().join()]),
      [["shopping", [ids.shared], "created_at,expires_at,id,kind,list_ids,user_id"]]);
    assert.deepEqual(account.inbox, { rpc: "inbox_export", api: { function: "inbox-api", op: "export" }, imports: 4 });
    // Her lists, her trip and its stop; her memberships with the list's name; her items, Kai's two she last changed and his plan assigned to her.
    assert.deepEqual(rows.lists.map(l => l.id).sort(), [ids.trip, ids.stop, ids.mine].sort());
    assert.deepEqual(rows.memberships.map(m => m.list_name).sort(), ["Flat shop", `${AVA.displayName}'s list`, `Move to 14 Quillfeather Lane`].sort());
    // Jam (she removed it) and Tea (her pending tick) are hers through 20261219100100's removed_by and tick_pending_by.
    assert.deepEqual(rows.items.filter(i => i.user_id === KAI.userId).map(i => i.name).sort(), ["Bread", "Eggs", "Jam", `Lunch with ${AVA.displayName}`, "Tea"]);
    assert.equal(rows.items.filter(i => i.user_id === AVA.userId).length, 3);
    // The links she made on Kai's project (20261223100000), with their targets.
    assert.deepEqual(rows.project_links.map(l => [l.project_id, l.target_list_id]).sort(), [[ids.shared, ids.mine], [ids.shared, ids.trip]].sort());
    // The feed rows she wrote, and those about her on a list she is on.
    assert.deepEqual(rows.activity.map(a => a.action).sort(), ["added", "admin_added", "assigned"]);
    for (const s of ["bills", "bill_lines", "bill_participants", "bill_claims", "settlements", "recurring_bills", "recipes", "recipe_ingredients",
      "trip_ai_runs", "trip_ai_suggestions", "trip_ai_votes", "trip_ai_consents", "api_usage", "ai_tasks", "ai_spend", "ai_consents", "plan_votes", "rsvps", "invites", "trip_admins"]) {
      assert.equal((rows[s] ?? []).length > 0, true, s);
    }
    // Nothing anyone else wrote that names no part of hers: Kai's own vote, his API usage, his recipe import of her recipe.
    assert.deepEqual(rows.plan_votes.map(v => v.user_id), [AVA.userId]);
    assert.deepEqual(rows.api_usage.map(u => u.user_id), [AVA.userId]);
    assert.equal(rows.recipe_imports, undefined);
  } finally { await w.db.close(); }
});

test("owner only: another account's export holds none of her own data, and hers holds no other person's e-mail or phone", async () => {
  const { w, ids } = await seeded();
  try {
    const kai = await exportAll(w, KAI.userId);
    const text = JSON.stringify(kai);
    for (const v of [ids.mine, AVA.canaries[1].value, "avaokonkwohale", sha("ava-invite")]) assert.equal(text.includes(v), false, v);
    assert.equal(kai.account.profile.id, KAI.userId);
    assert.equal((kai.rows.lists ?? []).some(l => l.user_id !== KAI.userId), false);
    assert.equal((kai.rows.items ?? []).some(i => i.list_id === ids.mine), false, "never her private list's items");
    // Her links on his project: that they exist, not what they point to or that she made them.
    assert.deepEqual(kai.rows.project_links.map(l => Object.keys(l).sort().join()), Array(2).fill("created_at,id,project_id,role"));
    const ava = JSON.stringify(await exportAll(w, AVA.userId));
    const others = PERSONAS.map(p => p.id).filter(id => id !== "ava");
    assert.deepEqual(findLeaks(ava, { personas: others, kinds: ["email", "phone"] }).leaks, []);
    assert.equal(ava.includes(KAI.canaries.find(c => c.kind === "email").value), false);
    assert.equal(ava.includes("kaij"), false, "Kai's payment handle");
  } finally { await w.db.close(); }
});

test("no secrets: no token, token hash, keyed hash, capture-key hash or push key, under any name", async () => {
  const { w } = await seeded();
  try {
    const all = await exportAll(w, AVA.userId);
    const text = JSON.stringify(all);
    const secrets = [compact(AVA.deviceId).repeat(2), compact(AVA.userId).repeat(2), sha("ava-invite"), sha("kai-invite"), sha("ava-key"), sha("snap"), sha("X7K9QZ"), "07".repeat(32),
      Buffer.from("07".repeat(32), "hex").toString("base64")];
    for (const s of secrets) assert.equal(text.toLowerCase().includes(s.toLowerCase()), false, `secret ${s.slice(0, 12)}…`);
    const keys = new Set();
    const walk = v => { if (Array.isArray(v)) v.forEach(walk); else if (v && typeof v === "object") for (const [k, x] of Object.entries(v)) { keys.add(k); walk(x); } };
    walk(all.pages);
    assert.deepEqual(["token", "token_hash", "key_hash", "ref_hash", "snapshot_hash", "key", "last_modified_by", "device_token", "activity_token"].filter(k => keys.has(k)), []);
  } finally { await w.db.close(); }
});

test("paging: any page size gives the same rows once each, in order; bad cursors and limits are refused", async () => {
  const { w } = await seeded();
  try {
    const whole = await exportAll(w, AVA.userId, 1000);
    const total = Object.values(whole.rows).reduce((n, s) => n + s.length, 0);
    assert.equal(total > 40, true, `${total} rows`);
    for (const limit of [1, 2, 7, total - 1, total]) {
      const paged = await exportAll(w, AVA.userId, limit);
      assert.deepEqual(paged.rows, whole.rows, `limit ${limit}`);
      assert.deepEqual(paged.account, whole.account);
      assert.equal(paged.pages.slice(1).every(p => p.account === null), true, "the account block comes on the first page only");
      assert.equal(paged.pages.length >= Math.ceil(total / limit), true);
    }
    for (const [cursor, limit] of [["x", 10], ["0:", 10], ["99:", 10], ["1:'; DROP TABLE x; --", 10], ["1:" + "a".repeat(301), 10], [null, 0], [null, 1001], [null, null]]) {
      const r = await w.call(AVA.userId, "clearlist_account_export", { p_cursor: cursor, p_limit: limit });
      assert.deepEqual([r.ok, r.code, r.hint], [false, "22023", "invalid_request"], `${cursor} ${limit}`);
    }
  } finally { await w.db.close(); }
});

test("who may call it: a signed-in, active account only", async () => {
  const { w } = await seeded();
  try {
    const anon = await w.call(null, "clearlist_account_export", {});
    assert.deepEqual([anon.ok, anon.code], [false, "42501"]);
    await assert.rejects(w.service("SELECT public.clearlist_account_export() AS r"), e => e.code === "42501");
    const grants = (await w.q(`SELECT has_function_privilege('anon', 'public.clearlist_account_export(text,integer)', 'EXECUTE') AS anon,
      has_function_privilege('authenticated', 'public.clearlist_account_export(text,integer)', 'EXECUTE') AS auth,
      has_function_privilege('service_role', 'public.clearlist_account_export(text,integer)', 'EXECUTE') AS service,
      (SELECT prosecdef FROM pg_proc WHERE oid = 'public.clearlist_account_export(text,integer)'::regprocedure) AS definer,
      (SELECT proconfig FROM pg_proc WHERE oid = 'public.clearlist_account_export(text,integer)'::regprocedure) AS config`)).rows[0];
    assert.deepEqual(grants, { anon: false, auth: true, service: false, definer: true, config: ['search_path=""'] });
    // Once deletion has started, the account reads nothing.
    await w.q("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')", [sha("export-proof"), AVA.userId]);
    const gone = await w.call(AVA.userId, "clearlist_account_export", {});
    assert.deepEqual([gone.ok, gone.code, gone.hint], [false, "42501", "account_unavailable"]);
    // A stranger with no data gets an empty export of their own.
    await w.q("INSERT INTO auth.users(id, email) VALUES ('00000000-0000-4000-8000-000000000999', 'nobody@example.test')");
    const none = await w.call("00000000-0000-4000-8000-000000000999", "clearlist_account_export", {});
    assert.equal(none.ok, true, none.message);
    assert.deepEqual([none.data.sections, none.data.more, none.data.account.profile], [{}, false, null]);
  } finally { await w.db.close(); }
});
