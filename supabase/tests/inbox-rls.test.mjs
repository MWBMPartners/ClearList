// Smart Inbox core (20261218100000_inbox_core): row-level security, grants, capture keys, settings, consent and
// flags (docs/universal-inbox/PLAN.md §2, batch S1-01). The 9 callers are trip-ai-fixture.mjs's ACTORS; Olive,
// Xavi and Pat each have a complete inbox (inbox-fixture.mjs world()), and Pat's account deletion has started.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { ACTORS, CLIENT_RPCS, editor, FLAGS, inboxFixture, INBOX_TABLES, KEY_COLUMNS, OPERATOR_TABLES, other, owner, OWNER_TABLES,
  pending, SERVICE_RPCS, sha256, stranger, TRIGGER_FUNCTIONS } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await inboxFixture();
  try { await fn(f); } finally { await f.db.close(); }
}

/** Which world() list holds a table's ids, and the column that is its id. */
const SEEDED = { inbox_imports: ["imports", "id"], inbox_attachments: ["attachments", "id"], inbox_extractions: ["extractions", "id"],
  inbox_actions: ["actions", "id"], inbox_events: ["events", "id"], inbox_settings: ["settings", "owner_id"], inbox_capture_keys: ["keys", "id"] };
/** A column each table has, for a no-op UPDATE. */
const SOME_COLUMN = { inbox_imports: "status", inbox_attachments: "byte_size", inbox_extractions: "version", inbox_actions: "state",
  inbox_events: "event", inbox_settings: "digest", inbox_capture_keys: "label", clearlist_inbox_flags: "state",
  clearlist_inbox_beta_users: "added_at", clearlist_inbox_ops: "breaker_open", inbox_jobs: "state", inbox_batches: "state",
  inbox_entities: "state", inbox_entity_versions: "relation", inbox_entity_refs: "ref_kind", inbox_typed_drafts: "state",
  inbox_import_details: "cancels", inbox_destinations: "calendar",
  inbox_understandings: "model", inbox_origins: "kind" };
const denied = e => e.code === "42501";
const unavailable = e => e.code === "42501" && e.hint === "account_unavailable";
const invalid = e => e.code === "22023" && e.hint === "invalid_request";
/** A call of [fn] (regprocedure text) with a typed null for each argument. */
const callOf = fn => {
  const [, name, args] = /^(\w+)\((.*)\)$/.exec(fn);
  return `SELECT * FROM public.${name}(${args ? args.split(",").map(t => `NULL::${t}`).join(", ") : ""})`;
};
const failedWith = (r, check) => r.ok === false && check(r);
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;

test("catalog: RLS on every inbox table, exactly its policies and grants, and every inbox function a pinned definer with exact EXECUTE", () => withFixture(async f => {
  const { db } = f;
  const rls = (await db.query("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relname = ANY($1) AND relrowsecurity ORDER BY 1",
    [INBOX_TABLES])).rows.map(r => r.relname);
  assert.deepEqual(rls, [...INBOX_TABLES].sort());

  const policies = (await db.query(`SELECT tablename || ': ' || policyname || ' ' || permissive || ' ' || roles::text || ' ' || cmd AS p, qual, with_check
    FROM pg_policies WHERE schemaname = 'public' AND tablename = ANY($1) ORDER BY 1`, [INBOX_TABLES])).rows;
  assert.deepEqual(policies.map(p => p.p), [
    ...INBOX_TABLES.map(t => `${t}: clearlist: active account RESTRICTIVE {authenticated} ALL`),
    ...OWNER_TABLES.map(t => `${t}: ${t}: owner read PERMISSIVE {authenticated} SELECT`),
  ].sort());
  for (const p of policies.filter(p => p.p.includes("owner read"))) {
    assert.equal(p.qual, "(owner_id = ( SELECT auth.uid() AS uid))", p.p);
    assert.equal(p.with_check, null, p.p);
  }

  // Table privileges: anon nothing; authenticated SELECT on its own tables only; the service role DML.
  const privs = ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"];
  for (const table of INBOX_TABLES) {
    for (const priv of privs) {
      const has = async role => (await db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok;
      assert.equal(await has("anon"), false, `anon ${priv} ${table}`);
      const reads = OWNER_TABLES.includes(table) && table !== "inbox_capture_keys" && priv === "SELECT";
      assert.equal(await has("authenticated"), reads, `authenticated ${priv} ${table}`);
      assert.equal(await has("service_role"), ["SELECT", "INSERT", "UPDATE", "DELETE"].includes(priv), `service_role ${priv} ${table}`);
    }
  }
  // A capture key's owner may read every column but the hash, and write none.
  const columns = (await db.query("SELECT column_name FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'inbox_capture_keys' ORDER BY ordinal_position")).rows.map(r => r.column_name);
  for (const column of columns) {
    const has = async priv => (await db.query("SELECT has_column_privilege('authenticated', 'public.inbox_capture_keys', $1, $2) AS ok", [column, priv])).rows[0].ok;
    assert.equal(await has("SELECT"), column !== "key_hash", column);
    for (const priv of ["INSERT", "UPDATE", "REFERENCES"]) assert.equal(await has(priv), false, `${priv} ${column}`);
  }
  assert.deepEqual(KEY_COLUMNS.split(", ").sort(), columns.filter(c => c !== "key_hash").sort());

  // Every inbox function is listed and has an empty search_path; the RPCs are SECURITY DEFINER and callable by
  // exactly one role; the trigger functions run as the invoker and nobody may call them.
  const functions = (await db.query(`SELECT replace(p.oid::regprocedure::text, 'public.', '') AS fn, p.prosecdef, p.proconfig FROM pg_proc p
    WHERE p.pronamespace = 'public'::regnamespace AND p.proname LIKE 'inbox\\_%' ORDER BY 1`)).rows;
  assert.deepEqual(functions.map(r => r.fn.replace(/ /g, "")), [...CLIENT_RPCS, ...SERVICE_RPCS, ...TRIGGER_FUNCTIONS].sort());
  for (const r of functions) assert.deepEqual([r.prosecdef, r.proconfig], [!TRIGGER_FUNCTIONS.includes(r.fn), ['search_path=""']], r.fn);
  const execute = async (role, fn) => (await db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
  for (const fn of [...CLIENT_RPCS, ...SERVICE_RPCS, ...TRIGGER_FUNCTIONS, "clearlist_deletion_storage(uuid)"]) {
    const client = CLIENT_RPCS.includes(fn), service = !client && !TRIGGER_FUNCTIONS.includes(fn);
    assert.deepEqual([await execute("anon", fn), await execute("authenticated", fn), await execute("service_role", fn)], [false, client, service], fn);
  }
  // The deletion listing stays a pinned definer.
  assert.deepEqual((await db.query("SELECT prosecdef, proconfig FROM pg_proc WHERE oid = 'public.clearlist_deletion_storage(uuid)'::regprocedure")).rows,
    [{ prosecdef: true, proconfig: ['search_path=""'] }]);
}));

test("reads: each of the 9 callers sees only their own inbox rows, an account being deleted not even its own, and anon is refused", () => withFixture(async f => {
  const w = await f.world();
  // Pat (deleting) has a full inbox too, and still sees none of it.
  assert.equal(w.deleting.imports.length, 2);
  for (const [name, uid] of ACTORS) {
    for (const table of OWNER_TABLES) {
      const [list, column] = SEEDED[table];
      const sql = `SELECT ${column}::text AS id FROM public.${table}`;
      if (uid === null) {
        await assert.rejects(f.as(null, sql), denied, `anon ${table}`);
        continue;
      }
      const seen = (await f.as(uid, sql)).map(r => r.id).sort();
      const expected = (["owner", "other"].includes(name) ? w[name][list] : []).map(String).sort();
      assert.deepEqual(seen, expected, `${name} ${table}`);
    }
    for (const table of OPERATOR_TABLES) await assert.rejects(f.as(uid, `SELECT * FROM public.${table}`), denied, `${name} ${table}`);
  }
  // What Olive reads of her own inbox is whole: her extraction's model and cost, her action's payload.
  const [extraction] = await f.as(owner, "SELECT model, cost_micro_usd::int AS cost FROM inbox_extractions");
  assert.deepEqual(extraction, { model: "claude-sonnet-5-5", cost: 5400 });
  const [action] = await f.as(owner, "SELECT kind, payload->'plans'->0->>'title' AS title FROM inbox_actions");
  assert.deepEqual(action, { kind: "trip.add_plans", title: "LHR to FCO" });
}));

test("writes: no caller can insert, update or delete any inbox row directly, their own included", () => withFixture(async f => {
  await f.world();
  const before = {};
  for (const table of INBOX_TABLES) before[table] = (await f.db.query(`SELECT md5(string_agg(t::text, '|' ORDER BY t::text)) AS h FROM public.${table} t`)).rows[0].h;
  for (const [name, uid] of ACTORS) {
    for (const table of INBOX_TABLES) {
      const column = SOME_COLUMN[table];
      for (const sql of [`INSERT INTO public.${table} DEFAULT VALUES`, `UPDATE public.${table} SET ${column} = ${column}`, `DELETE FROM public.${table}`]) {
        await assert.rejects(f.as(uid, sql), denied, `${name}: ${sql}`);
      }
    }
    // Nor take over one of Olive's rows by naming her as the owner.
    await assert.rejects(f.as(uid, "INSERT INTO public.inbox_settings(owner_id, digest) VALUES ($1, true)", [owner]), denied, name);
  }
  for (const table of INBOX_TABLES) {
    assert.equal((await f.db.query(`SELECT md5(string_agg(t::text, '|' ORDER BY t::text)) AS h FROM public.${table} t`)).rows[0].h, before[table], table);
  }
}));

test("RPC boundaries: anon can call nothing, an account being deleted is refused by every client RPC, and no client can call a service function", () => withFixture(async f => {
  for (const [name, uid] of ACTORS) {
    for (const fn of SERVICE_RPCS) await assert.rejects(f.as(uid, callOf(fn)), denied, `${name} ${fn}`);
    await assert.rejects(f.as(uid, callOf("clearlist_deletion_storage(uuid)")), denied, name);
  }
  for (const fn of CLIENT_RPCS) {
    await assert.rejects(f.as(null, callOf(fn)), e => denied(e) && /permission denied/.test(e.message), `anon ${fn}`);
    await assert.rejects(f.as(pending, callOf(fn)), unavailable, `deleting ${fn}`);
    await assert.rejects(f.service(callOf(fn)), e => denied(e) && /permission denied/.test(e.message), `service ${fn}`);
  }
  // A deleted account (its JWT outliving it) is refused the same way.
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [stranger]);
  await assert.rejects(f.as(stranger, "SELECT public.inbox_get_settings()"), unavailable);
  assert.equal(failedWith(await f.register(stranger), unavailable), true);
}));

test("capture keys: the secret is returned once, only its SHA-256 is stored, and its owner can't read even the hash", () => withFixture(async f => {
  const device = randomUUID();
  const r = await f.register(owner, { device, label: "Olive's iPhone" });
  assert.equal(r.ok, true);
  const { key_id, secret, token, expires_at } = r.data;
  assert.deepEqual(Object.keys(r.data).sort(), ["expires_at", "key_id", "secret", "token"]);
  assert.match(secret, /^[0-9a-f]{64}$/);
  assert.equal(token, `${key_id}.${secret}`);
  const days = (new Date(expires_at) - Date.now()) / 86400000;
  assert.ok(days > 364 && days <= 365, String(days));

  const [row] = (await f.db.query("SELECT owner_id, key_hash, platform, device_id, label, revoked_at FROM inbox_capture_keys WHERE id = $1", [key_id])).rows;
  assert.deepEqual(row, { owner_id: owner, key_hash: sha256(secret), platform: "ios", device_id: device, label: "Olive's iPhone", revoked_at: null });
  // The secret is nowhere in the database, in any inbox table or event.
  for (const table of INBOX_TABLES) {
    const { rows } = await f.db.query(`SELECT count(*)::int AS n FROM public.${table} t WHERE strpos(t::text, $1) > 0`, [secret]);
    assert.equal(rows[0].n, 0, table);
  }
  assert.deepEqual((await f.db.query("SELECT actor, event, detail FROM inbox_events WHERE owner_id = $1", [owner])).rows,
    [{ actor: "user", event: "capture_key.registered", detail: { key_id, platform: "ios" } }]);

  // Olive reads her key's columns, not its hash ("select=*" names the hash, so it is refused too).
  assert.deepEqual((await f.as(owner, `SELECT ${KEY_COLUMNS} FROM inbox_capture_keys`)).map(k => [k.id, k.label]), [[key_id, "Olive's iPhone"]]);
  await assert.rejects(f.as(owner, "SELECT key_hash FROM inbox_capture_keys"), denied);
  await assert.rejects(f.as(owner, "SELECT * FROM inbox_capture_keys"), denied);
  // Nothing she can call returns the secret again.
  assert.equal(JSON.stringify(await f.settings(owner)).includes(secret), false);
  assert.equal(JSON.stringify(await f.revoke(owner, randomUUID())).includes(secret), false);

  // The ingest function resolves the token to Olive's key (an upper-case copy too); her user id is never in the token.
  const resolved = { owner_id: owner, key_id, platform: "ios", device_id: device };
  assert.deepEqual(await f.resolve(token), resolved);
  assert.deepEqual(await f.resolve(token.toUpperCase()), resolved);
  assert.equal(token.includes(owner), false);
}));

test("capture keys: a revoked, expired, wrong or malformed key, or one whose account is being deleted, resolves to nobody", () => withFixture(async f => {
  const w = await f.world();
  const k = (await f.register(owner)).data;
  assert.equal((await f.resolve(k.token)).owner_id, owner);
  for (const bad of [null, "", k.key_id, `${k.key_id}.`, `${k.key_id}.${"0".repeat(64)}`, `${k.key_id}.${k.secret}0`, `${k.key_id}.${k.secret.slice(1)}`,
    `${randomUUID()}.${k.secret}`, `${k.key_id} .${k.secret}`, `${k.secret}.${k.key_id}`, `Bearer ${k.token}`, ` ${k.token}`, `${k.token}\n`,
    // Xavi's id with Olive's secret, and the other way round.
    `${w.other.key.id}.${k.secret}`, `${k.key_id}.${w.other.key.secret}`,
    // The stored hash in place of the secret.
    `${k.key_id}.${sha256(k.secret)}`]) {
    assert.equal(await f.resolve(bad), undefined, JSON.stringify(bad));
  }
  // Xavi's world key works; Pat's doesn't, as his deletion has started.
  assert.equal((await f.resolve(w.other.key.token)).owner_id, other);
  assert.equal(await f.resolve(w.deleting.key.token), undefined);

  // Use is stamped, at most once a minute.
  const used = async () => (await f.db.query("SELECT last_used_at FROM inbox_capture_keys WHERE id = $1", [k.key_id])).rows[0].last_used_at;
  const first = await used();
  assert.ok(first);
  await f.resolve(k.token);
  assert.deepEqual(await used(), first);
  await f.db.query("UPDATE inbox_capture_keys SET last_used_at = now() - interval '2 minutes' WHERE id = $1", [k.key_id]);
  await f.resolve(k.token);
  assert.ok(await used() > first);

  // Expired.
  await f.db.query("UPDATE inbox_capture_keys SET expires_at = now() - interval '1 second' WHERE id = $1", [k.key_id]);
  assert.equal(await f.resolve(k.token), undefined);
  await f.db.query("UPDATE inbox_capture_keys SET expires_at = now() + interval '1 day' WHERE id = $1", [k.key_id]);
  assert.equal((await f.resolve(k.token)).owner_id, owner);

  // Revoked: refused at once; revoking again keeps the first time.
  const revoked = await f.revoke(owner, k.key_id);
  assert.equal(revoked.ok, true);
  assert.equal(revoked.data.key_id, k.key_id);
  assert.equal(await f.resolve(k.token), undefined);
  assert.deepEqual((await f.revoke(owner, k.key_id)).data, revoked.data);
  assert.equal(await count(f, "inbox_events", "owner_id = $1 AND event = 'capture_key.revoked'", [owner]), 1);

  // A live key stops working when its account's deletion starts.
  const live = (await f.register(owner)).data;
  assert.equal((await f.resolve(live.token)).owner_id, owner);
  await f.db.query("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')", ["e".repeat(64), owner]);
  assert.equal(await f.resolve(live.token), undefined);
}));

test("capture keys: every caller registers keys for themselves only, and only the owner can revoke one", () => withFixture(async f => {
  const k = (await f.register(owner)).data;
  for (const [name, uid] of ACTORS) {
    if (uid === owner) continue;
    const r = await f.revoke(uid, k.key_id);
    const expected = uid === null ? denied : uid === pending ? unavailable : e => e.code === "P0002" && e.hint === "not_found";
    assert.equal(failedWith(r, expected), true, `${name} ${JSON.stringify(r)}`);
    // Registering makes the caller's own key, never anyone else's.
    const mine = await f.register(uid);
    if (uid === null) assert.equal(failedWith(mine, denied), true, name);
    else if (uid === pending) assert.equal(failedWith(mine, unavailable), true, name);
    else assert.equal((await f.resolve(mine.data.token)).owner_id, uid, name);
  }
  assert.equal((await f.resolve(k.token)).owner_id, owner);
  assert.equal(await count(f, "inbox_capture_keys", "owner_id = $1", [owner]), 1);
  // A key that doesn't exist is refused the same way as another account's.
  assert.equal(failedWith(await f.revoke(owner, randomUUID()), e => e.code === "P0002" && e.hint === "not_found"), true);
  assert.equal(failedWith(await f.revoke(owner, null), e => e.code === "P0002"), true);
  assert.equal((await f.revoke(owner, k.key_id)).ok, true);
  assert.equal(await f.resolve(k.token), undefined);
}));

test("capture keys: a device's new key replaces its old one; at most 10 live keys and 20 new ones a day; bad requests are refused", () => withFixture(async f => {
  const device = randomUUID();
  const old = (await f.register(owner, { device, platform: "android" })).data;
  const phone = (await f.register(owner, { device, platform: "android" })).data;
  assert.equal(await f.resolve(old.token), undefined);
  assert.deepEqual(await f.resolve(phone.token), { owner_id: owner, key_id: phone.key_id, platform: "android", device_id: device });

  // Nine more devices make 10 live keys; the phone is then used, so the 11th key revokes the least recently used.
  const others = [];
  for (let i = 0; i < 9; i++) others.push((await f.register(owner)).data);
  const live = async () => (await f.db.query("SELECT id FROM inbox_capture_keys WHERE owner_id = $1 AND revoked_at IS NULL ORDER BY created_at", [owner])).rows.map(r => r.id);
  assert.equal((await live()).length, 10);
  // Its first use was stamped above, before the others were made; a use over a minute later stamps it again.
  await f.db.query("UPDATE inbox_capture_keys SET last_used_at = last_used_at - interval '2 minutes' WHERE id = $1", [phone.key_id]);
  await f.resolve(phone.token);
  const eleventh = (await f.register(owner)).data;
  assert.deepEqual((await live()).sort(), [phone.key_id, ...others.slice(1).map(k => k.key_id), eleventh.key_id].sort());
  assert.equal(await f.resolve(others[0].token), undefined);
  assert.equal((await f.resolve(phone.token)).owner_id, owner);

  // 12 made so far; 8 more reach 20 today, and the 21st is refused (another account is unaffected).
  for (let i = 0; i < 8; i++) assert.equal((await f.register(owner)).ok, true, String(i));
  const refused = await f.register(owner);
  assert.equal(failedWith(refused, e => e.code === "P0001" && e.hint === "rate_limited"), true, JSON.stringify(refused));
  assert.equal(await count(f, "inbox_capture_keys", "owner_id = $1", [owner]), 20);
  assert.equal((await f.register(editor)).ok, true);
  await f.db.query("UPDATE inbox_capture_keys SET created_at = created_at - interval '25 hours' WHERE owner_id = $1", [owner]);
  assert.equal((await f.register(owner)).ok, true);

  for (const request of [{ platform: "web" }, { platform: null }, { device: null }, { label: "" }, { label: "x".repeat(61) },
    { label: "Olive‮" }, { label: "Olive\nPhone" }, { label: "​Olive" }]) {
    assert.equal(failedWith(await f.register(editor, request), invalid), true, JSON.stringify(request));
  }
  assert.equal((await f.register(editor, { label: "x".repeat(60) })).ok, true);
  assert.equal((await f.register(editor, { label: "Olive’s iPhone 👩‍💻" })).ok, true);
}));

test("settings: the defaults without a row, partial changes, refused input changes nothing, and each caller changes only their own", () => withFixture(async f => {
  const defaults = { smart_filing: false, default_lane: "instant", auto_file: false, digest: false, urgent_alerts: true, retention_days: 30,
    consent: { given: false, version: null, at: null, revoked_at: null, current_version: 1 }, flags: { ingest: false, ai: false, auto_file: false } };
  assert.deepEqual((await f.settings(owner)).data, defaults);
  // Reading creates nothing; the defaults it answers are the table's.
  assert.equal(await count(f, "inbox_settings"), 0);
  await f.seedSettings(stranger);
  const [row] = (await f.db.query("SELECT smart_filing, default_lane, auto_file, digest, urgent_alerts, retention_days FROM inbox_settings WHERE owner_id = $1", [stranger])).rows;
  const { consent, flags, ...plain } = defaults;
  assert.deepEqual(row, plain);
  assert.deepEqual((await f.settings(stranger)).data, defaults);

  // An empty change is a read.
  assert.deepEqual((await f.setSettings(owner, {})).data, defaults);
  assert.equal(await count(f, "inbox_settings", "owner_id = $1", [owner]), 0);

  const changed = await f.setSettings(owner, { digest: true, default_lane: "overnight" });
  assert.deepEqual(changed.data, { ...defaults, digest: true, default_lane: "overnight" });
  const all = { smart_filing: true, auto_file: true, urgent_alerts: false, retention_days: 0 };
  assert.deepEqual((await f.setSettings(owner, all)).data, { ...defaults, digest: true, default_lane: "overnight", ...all });
  assert.equal((await f.setSettings(owner, { retention_days: 90 })).data.retention_days, 90);
  assert.deepEqual((await f.db.query("SELECT detail FROM inbox_events WHERE owner_id = $1 AND event = 'settings.updated' ORDER BY id", [owner])).rows.map(r => r.detail.keys),
    [["default_lane", "digest"], ["auto_file", "retention_days", "smart_filing", "urgent_alerts"], ["retention_days"]]);

  const saved = (await f.settings(owner)).data;
  for (const bad of [null, [], "digest", 1, { retention_days: 7 }, { retention_days: "30" }, { retention_days: 30.5 }, { retention_days: null },
    { default_lane: "later" }, { default_lane: 1 }, { digest: "yes" }, { digest: null }, { smart_filing: 1 }, { consent_version: 1 }, { consent_at: "2026-12-18T00:00:00Z" },
    { owner_id: other }, { smart_filing: false, flags: { ai: true } }, { "digest ": true }]) {
    assert.equal(failedWith(await f.call(owner, "inbox_set_settings", { p_settings: JSON.stringify(bad) }), invalid), true, JSON.stringify(bad));
  }
  assert.deepEqual((await f.settings(owner)).data, saved);
  assert.equal(failedWith(await f.call(owner, "inbox_set_settings", { p_settings: null }), invalid), true);

  // Every other caller's change lands on their own row, or is refused.
  for (const [name, uid] of ACTORS) {
    if (uid === owner) continue;
    const r = await f.setSettings(uid, { retention_days: 90, digest: false });
    if (uid === null) assert.equal(failedWith(r, denied), true, name);
    else if (uid === pending) assert.equal(failedWith(r, unavailable), true, name);
    else assert.equal(r.data.retention_days, 90, name);
  }
  assert.deepEqual((await f.settings(owner)).data, saved);
}));

test("consent: given only under the current policy, withdrawn, asked again after a policy change; the worker's check follows it", () => withFixture(async f => {
  const ok = uid => f.serviceCall("inbox_consent_ok", { p_user: uid });
  const events = async () => (await f.db.query("SELECT event, detail FROM inbox_events WHERE owner_id = $1 AND event LIKE 'consent.%' ORDER BY id", [owner])).rows;
  assert.equal(await ok(owner), false);
  for (const version of [0, 2, -1, null]) {
    const r = await f.call(owner, "inbox_grant_consent", { p_version: version });
    assert.equal(failedWith(r, e => e.code === "P0001" && e.hint === "consent_version"), true, String(version));
  }
  // The refusal names the current version, so the app can show that text.
  await assert.rejects(f.as(owner, "SELECT public.inbox_grant_consent(2)"),
    e => e.code === "P0001" && e.hint === "consent_version" && JSON.parse(e.detail).current_version === 1);
  assert.equal(await count(f, "inbox_settings"), 0);

  const given = (await f.consent(owner)).data.consent;
  assert.equal(given.given, true);
  assert.equal(given.version, 1);
  assert.equal(given.revoked_at, null);
  assert.equal(await ok(owner), true);
  // Giving it again while it holds changes nothing.
  assert.deepEqual((await f.consent(owner)).data.consent, given);
  assert.deepEqual(await events(), [{ event: "consent.granted", detail: { version: 1 } }]);

  const withdrawn = (await f.call(owner, "inbox_revoke_consent")).data.consent;
  assert.equal(withdrawn.given, false);
  assert.equal(withdrawn.at, given.at);
  assert.ok(withdrawn.revoked_at);
  assert.equal(await ok(owner), false);
  assert.deepEqual((await f.call(owner, "inbox_revoke_consent")).data.consent, withdrawn);
  assert.equal((await events()).length, 2);

  assert.equal((await f.consent(owner)).data.consent.given, true);
  assert.equal(await ok(owner), true);

  // A new policy version asks everyone again; the old version is refused, naming the current one.
  await f.setOps({ consent_policy_version: 2 });
  assert.equal(await ok(owner), false);
  const asked = (await f.settings(owner)).data.consent;
  assert.deepEqual([asked.given, asked.version, asked.current_version], [false, 1, 2]);
  const old = await f.call(owner, "inbox_grant_consent", { p_version: 1 });
  assert.equal(failedWith(old, e => e.code === "P0001" && e.hint === "consent_version"), true);
  assert.equal((await f.consent(owner, 2)).data.consent.given, true);
  assert.equal(await ok(owner), true);
  assert.deepEqual((await events()).map(e => e.event), ["consent.granted", "consent.revoked", "consent.granted", "consent.granted"]);

  // Others: Xavi's consent is his own; anon and Pat are refused; Pat's stored consent counts for nothing.
  assert.equal((await f.consent(other, 2)).ok, true);
  assert.equal(await ok(other), true);
  assert.equal(failedWith(await f.consent(null, 2), denied), true);
  assert.equal(failedWith(await f.consent(pending, 2), unavailable), true);
  await f.seedSettings(pending, { consent_version: 2, consent_at: new Date().toISOString() });
  assert.equal(await ok(pending), false);
  assert.equal(await ok(null), false);
}));

test("flags: all start off, beta admits only listed accounts, an unknown key is off; the ops row starts fail-closed", () => withFixture(async f => {
  assert.deepEqual((await f.db.query("SELECT key, state FROM clearlist_inbox_flags ORDER BY key")).rows, [...FLAGS].sort().map(key => ({ key, state: "off" })));
  const on = (key, uid) => f.serviceCall("inbox_flag_on", { p_key: key, p_user: uid });
  assert.equal(await on("ingest", owner), false);
  await f.setFlag("ingest", "beta");
  await f.addBeta(owner);
  assert.deepEqual([await on("ingest", owner), await on("ingest", editor), await on("ai", owner)], [true, false, false]);
  assert.deepEqual((await f.settings(owner)).data.flags, { ingest: true, ai: false, auto_file: false });
  assert.deepEqual((await f.settings(editor)).data.flags, { ingest: false, ai: false, auto_file: false });
  await f.setFlag("ingest", "on");
  assert.deepEqual([await on("ingest", editor), await on("ingest", null), await on("channel:email", owner), await on(null, owner)], [true, false, false, false]);
  await f.enable("ai", "auto_file", "channel:test_synthetic");
  assert.deepEqual((await f.settings(editor)).data.flags, { ingest: true, ai: true, auto_file: true });
  for (const [key, state] of [["Ingest", "on"], ["channel:", "on"], ["channel:ios share", "on"], ["x".repeat(65), "on"], ["ingest", "maybe"]]) {
    await assert.rejects(f.setFlag(key, state), e => e.code === "23514", key);
  }

  const ops = await f.ops();
  assert.deepEqual({ ...ops, updated_at: undefined }, { id: true, consent_policy_version: 1, usd_per_gbp: "1.2500", global_daily_cap_pence: 0,
    global_monthly_cap_pence: 0, breaker_open: false, breaker_reason: null, breaker_changed_at: null, breaker_probe_at: null, breaker_probe_task: null, model_classify: "claude-haiku-5-5",
    model_extract: "claude-haiku-5-5", model_escalate: null, items_per_hour: 60, items_per_day: 300, failed_tasks_per_day: 20, quota_hold_days: 45,
    updated_at: undefined });
  await assert.rejects(f.service("INSERT INTO clearlist_inbox_ops(id) VALUES (false)"), e => e.code === "23514");
  await assert.rejects(f.service("INSERT INTO clearlist_inbox_ops DEFAULT VALUES"), e => e.code === "23505");
  for (const [column, value] of [["usd_per_gbp", 0], ["global_daily_cap_pence", -1], ["model_extract", "Claude Sonnet"], ["breaker_reason", "Spend cap!"],
    ["quota_hold_days", 0]]) {
    await assert.rejects(f.setOps({ [column]: value }), e => e.code === "23514", column);
  }
}));

test("rows: a child row can't point at another owner's import; channels, statuses and sizes are closed ('email' is refused in Part 1)", () => withFixture(async f => {
  const mine = await f.seedImport(owner, { kind: "url", url: "https://example.test/booking" });
  const theirs = await f.seedImport(other);
  const fk = e => e.code === "23503";
  const check = name => e => e.code === "23514" && e.message.includes(name);
  // Olive's rows can't hang off Xavi's import, nor his off hers.
  await assert.rejects(f.seedAttachment({ id: theirs.id, owner_id: owner }, {}, { object: false }), fk);
  await assert.rejects(f.seedExtraction({ id: theirs.id, owner_id: owner }), fk);
  await assert.rejects(f.seedEvent(owner, { import_id: theirs.id }), fk);
  await assert.rejects(f.seedImport(owner, { duplicate_of: theirs.id }), fk);
  await f.seedExtraction(mine);
  await assert.rejects(f.seedAction({ id: mine.id, owner_id: other }), fk);
  // An action names an extraction its import has.
  await assert.rejects(f.seedAction(mine, { extraction_version: 2 }), fk);
  assert.equal((await f.seedAction(mine)).state, "proposed");

  // A duplicate of her own import is fine; the pointer clears when the original goes.
  const copy = await f.seedImport(owner, { kind: "url", url: "https://example.test/booking", status: "duplicate", duplicate_of: mine.id });
  await assert.rejects(f.service("UPDATE inbox_imports SET duplicate_of = id WHERE id = $1", [copy.id]), check("inbox_imports_not_own_duplicate"));
  await f.service("DELETE FROM inbox_imports WHERE id = $1", [mine.id]);
  assert.deepEqual((await f.db.query("SELECT duplicate_of, status FROM inbox_imports WHERE id = $1", [copy.id])).rows, [{ duplicate_of: null, status: "duplicate" }]);
  assert.equal(await count(f, "inbox_extractions", "import_id = $1", [mine.id]), 0);
  assert.equal(await count(f, "inbox_actions", "import_id = $1", [mine.id]), 0);

  // Idempotency key: one import per (owner, capture, item); another owner may reuse the ids.
  await assert.rejects(f.seedImport(other, { capture_id: theirs.capture_id, item_id: theirs.item_id }), e => e.code === "23505");
  assert.ok(await f.seedImport(owner, { capture_id: theirs.capture_id, item_id: theirs.item_id }));

  for (const channel of ["ios_share", "ios_app", "ios_shortcut", "ios_safari", "android_share", "android_app", "test_synthetic"]) {
    assert.equal((await f.seedImport(owner, { channel })).channel, channel);
  }
  for (const status of ["received", "queued", "processing", "needs_review", "ready", "duplicate", "failed", "quota_held", "consent_held", "filed", "dismissed", "undone"]) {
    assert.equal((await f.seedImport(owner, { status })).status, status);
  }
  const bad = [
    [{ channel: "email" }, "inbox_imports_channel_values"], [{ channel: "web" }, "inbox_imports_channel_values"],
    [{ status: "saved_on_device" }, "inbox_imports_status_values"], [{ status: "uploading" }, "inbox_imports_status_values"],
    [{ lane: "later" }, "inbox_imports_lane_values"], [{ kind: "image" }, "inbox_imports_kind_values"],
    [{ kind: "url", url: "ftp://example.test/" }, "inbox_imports_url_format"], [{ kind: "url", url: "https://example.test/a b" }, "inbox_imports_url_format"],
    [{ kind: "url", url: `https://example.test/${"a".repeat(2030)}` }, "inbox_imports_url_format"], [{ kind: "url", url: null }, "inbox_imports_url_kind"],
    [{ text_body: "x".repeat(100001) }, "inbox_imports_text_body_length"], [{ text_body: null }, "inbox_imports_text_kind"],
    [{ source: { title: "x".repeat(4100) } }, "inbox_imports_source_shape"], [{ source: ["a"] }, "inbox_imports_source_shape"],
    [{ content_hash: "ABC" }, "inbox_imports_content_hash_format"], [{ domain: "Booking" }, "inbox_imports_domain_format"],
    [{ last_error: "Model said: no" }, "inbox_imports_last_error_code"], [{ contract_version: 0 }, "inbox_imports_contract_version_range"],
  ];
  for (const [row, name] of bad) await assert.rejects(f.seedImport(owner, row), check(name), name);
  assert.equal((await f.seedImport(owner, { text_body: "x".repeat(100000) })).kind, "text");
  assert.equal((await f.seedImport(owner, { kind: "url", url: `HTTP://example.test/${"a".repeat(2028)}` })).url.length, 2048);

  // Extraction history: det is free and model-less; a model extraction names its model; one row per version.
  const imp = await f.seedImport(owner);
  for (const [row, name] of [[{ kind: "det", model: "claude-sonnet-5-5" }, "inbox_extractions_model_kind"],
    [{ kind: "model" }, "inbox_extractions_model_kind"], [{ tokens_in: 5 }, "inbox_extractions_det_free"],
    [{ draft: [] }, "inbox_extractions_draft_shape"], [{ draft: { text: "x".repeat(66000) } }, "inbox_extractions_draft_shape"]]) {
    await assert.rejects(f.seedExtraction(imp, row), check(name), name);
  }
  await f.seedExtraction(imp);
  await assert.rejects(f.seedExtraction(imp), e => e.code === "23505");
  assert.equal((await f.seedExtraction(imp, { version: 2, kind: "model", model: "claude-haiku-5-5", tokens_in: 10 })).version, 2);
  // Actions: the kinds are a closed list (CONTRACT §8 and PLAN.md §7), a claim names both device and expiry, one row per slot.
  for (const kind of ["trip.add_plans", "receipt.create", "recipe.create", "list.add_link", "expense.create", "bill.draft_split", "list.add_items",
    "place.save", "reminder.suggest"]) {
    assert.equal((await f.seedAction(imp, { kind, ordinal: (await count(f, "inbox_actions", "import_id = $1", [imp.id])) })).kind, kind);
  }
  for (const [row, name] of [[{ kind: "booking.pay", ordinal: 15 }, "inbox_actions_kind_values"], [{ policy: "silent", ordinal: 15 }, "inbox_actions_policy_values"],
    [{ state: "done", ordinal: 15 }, "inbox_actions_state_values"], [{ claim_device: randomUUID(), ordinal: 15 }, "inbox_actions_claim"],
    [{ ordinal: 20 }, "inbox_actions_ordinal_range"], [{ payload: ["x"], ordinal: 15 }, "inbox_actions_payload_shape"]]) {
    await assert.rejects(f.seedAction(imp, row), check(name), name);
  }
  await assert.rejects(f.seedAction(imp, { ordinal: 0 }), e => e.code === "23505");
  // Events: a dotted code and a small object, never free text.
  for (const [row, name] of [[{ event: "Import received" }, "inbox_events_event_format"], [{ actor: "model" }, "inbox_events_actor_values"],
    [{ detail: { text: "x".repeat(5000) } }, "inbox_events_detail_shape"]]) {
    await assert.rejects(f.seedEvent(owner, row), check(name), name);
  }
  assert.equal((await f.serviceCall("inbox_record_event", { p_owner: owner, p_import: imp.id, p_actor: "system", p_event: "import.queued" })) > 0, true);
}));

test("rows keep their owner and import: not even the service role can move one to another account", () => withFixture(async f => {
  const w = await f.world();
  const theirs = w.other.imports[1];
  const fixed = e => e.code === "23514" && e.hint === "owner_fixed";
  for (const table of OWNER_TABLES) {
    const [list, column] = SEEDED[table];
    const rowID = w.owner[list][0];
    await assert.rejects(f.service(`UPDATE public.${table} SET owner_id = $1 WHERE ${column} = $2`, [other, rowID]), fixed, table);
    if (["inbox_attachments", "inbox_extractions", "inbox_actions", "inbox_events"].includes(table)) {
      await assert.rejects(f.service(`UPDATE public.${table} SET import_id = $1 WHERE id = $2`, [w.owner.imports[1], rowID]), fixed, `${table} import`);
      await assert.rejects(f.service(`UPDATE public.${table} SET owner_id = $1, import_id = $2 WHERE id = $3`, [other, theirs, rowID]), fixed, `${table} both`);
    }
  }
  // Setting the same owner, or changing anything else, is fine.
  await f.service("UPDATE inbox_imports SET owner_id = owner_id, status = 'queued' WHERE id = $1", [w.owner.imports[0]]);
  await f.service("UPDATE inbox_actions SET state = 'approved', version = version + 1 WHERE id = $1", [w.owner.actions[0]]);
  assert.deepEqual(await f.rowsOf(owner), { inbox_imports: 2, inbox_attachments: 1, inbox_extractions: 1, inbox_actions: 1, inbox_events: 1,
    inbox_settings: 1, inbox_capture_keys: 1, clearlist_inbox_beta_users: 0, objects: 1 });
}));
