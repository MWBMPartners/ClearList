// Recovered live schema + every pending migration (as full-schema.test.mjs
// builds it), with three accounts and a service-role RPC client shaped like
// the supabase-js calls the Edge functions make. Not a test file itself.
import { readdir, readFile } from "node:fs/promises";
import { PGlite } from "@electric-sql/pglite";
import { pgcrypto } from "@electric-sql/pglite/contrib/pgcrypto";
import { pg_trgm } from "@electric-sql/pglite/contrib/pg_trgm";

const snapshot = await readFile(new URL("../bootstrap/public-schema.sql", import.meta.url), "utf8");
const applied = new Set(JSON.parse(await readFile(new URL("../bootstrap/migration-history.json", import.meta.url), "utf8")).map(row => row.version));
const patches = await Promise.all((await readdir(new URL("../migrations/", import.meta.url)))
  .filter(name => name.endsWith(".sql") && !applied.has(name.split("_")[0])).sort()
  .map(name => readFile(new URL(`../migrations/${name}`, import.meta.url), "utf8")));

const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
export const alice = id(1), bob = id(2), pending = id(3);
// Bearer token -> account, for the stubbed Auth getUser.
export const tokens = { "alice-session": alice, "bob-session": bob, "pending-session": pending };

export async function billingFixture() {
  const db = new PGlite({ extensions: { pgcrypto, pg_trgm } });
  await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS;
    CREATE SCHEMA auth; CREATE SCHEMA storage; CREATE SCHEMA extensions;
    CREATE EXTENSION pgcrypto WITH SCHEMA extensions; CREATE EXTENSION pg_trgm WITH SCHEMA extensions;
    GRANT USAGE ON SCHEMA extensions TO anon, authenticated, service_role;
    CREATE TABLE auth.users(id uuid PRIMARY KEY, email text);
    CREATE TABLE auth.sessions(id uuid PRIMARY KEY, user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE);
    CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;
    CREATE FUNCTION auth.role() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.role', true), '') $$;
    GRANT USAGE ON SCHEMA auth TO anon, authenticated, service_role;
    CREATE TABLE storage.objects(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), bucket_id text NOT NULL, name text NOT NULL, owner uuid, owner_id text);
    ALTER TABLE storage.objects ENABLE ROW LEVEL SECURITY;`);
  await db.exec(snapshot);
  await db.exec("SET search_path = public, extensions; SET row_security = on;");
  for (const sql of patches) await db.exec(sql);
  await db.exec(`INSERT INTO auth.users(id,email) VALUES ('${alice}','alice@example.test'),('${bob}','bob@example.test'),('${pending}','pending@example.test');
    INSERT INTO clearlist_profiles(id,display_name,email) SELECT id,'Test person',email FROM auth.users;
    INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ('${"d".repeat(64)}','${pending}','apple_revoked');`);

  const as = async (uid, role) => {
    await db.exec("RESET ROLE");
    await db.query("SELECT set_config('request.jwt.claim.sub', $1, false), set_config('request.jwt.claim.role', $2, false)", [uid ?? "", role ?? ""]);
    if (role) await db.exec(`SET ROLE ${role}`);
  };
  const asUser = (uid, role = "authenticated") => as(uid, role);
  const admin = () => as(null, null);

  /** supabase-js `rpc` semantics: named arguments, { data, error }. */
  const rpc = async (fn, args = {}) => {
    await as(null, "service_role");
    const keys = Object.keys(args);
    try {
      const { rows } = await db.query(`SELECT public.${fn}(${keys.map((k, i) => `${k} => $${i + 1}`).join(", ")}) AS r`, keys.map(k => args[k]));
      return { data: rows[0].r, error: null };
    } catch (error) {
      return { data: null, error };
    } finally {
      await admin();
    }
  };
  const client = {
    async getUser(jwt) {
      const uid = tokens[jwt];
      return uid ? { data: { user: { id: uid } }, error: null } : { data: { user: null }, error: { status: 401 } };
    },
    rpc,
  };
  const call = async (fn, args) => {
    const { data, error } = await rpc(fn, args);
    if (error) throw error;
    return data;
  };
  const balance = async uid => {
    await asUser(uid);
    try { return (await db.query("SELECT clearlist_scan_balance() AS b")).rows[0].b; } finally { await admin(); }
  };
  const credits = async uid => (await db.query("SELECT balance FROM clearlist_scan_credits WHERE user_id=$1", [uid])).rows[0]?.balance ?? 0;
  /** Successful (or PENDING) usage rows, as earlier scans leave them. */
  const seedScans = (uid, n, { source = "free", at = "now()", success = true, code = null } = {}) =>
    db.query(`INSERT INTO clearlist_api_usage(user_id,endpoint,success,error_code,scan_source,called_at)
      SELECT $1,'parse-receipt',$2,$3,$4,${at} FROM generate_series(1,$5)`, [uid, success, code, source, n]);
  return { db, asUser, admin, rpc, client, call, balance, credits, seedScans };
}

/** First instant of the next UTC calendar month, as the contract formats it. */
export function nextMonthUTC(now = new Date()) {
  return new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + 1, 1)).toISOString().replace(".000Z", "Z");
}
