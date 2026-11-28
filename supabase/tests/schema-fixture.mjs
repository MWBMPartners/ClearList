// The recovered live schema plus the pending migrations in an embedded
// PGlite, as every SQL test builds it. Not a test file itself.
import { readdir, readFile } from "node:fs/promises";
import { PGlite } from "@electric-sql/pglite";
import { pgcrypto } from "@electric-sql/pglite/contrib/pgcrypto";
import { pg_trgm } from "@electric-sql/pglite/contrib/pg_trgm";

const snapshot = await readFile(new URL("../bootstrap/public-schema.sql", import.meta.url), "utf8");
// Pending patches = every migration absent from the recovered live history,
// in version order (the same selection bootstrap.py applies).
const applied = new Set(JSON.parse(await readFile(new URL("../bootstrap/migration-history.json", import.meta.url), "utf8")).map(row => row.version));
export const pendingPatches = await Promise.all((await readdir(new URL("../migrations/", import.meta.url)))
  .filter(name => name.endsWith(".sql") && !applied.has(name.split("_")[0])).sort()
  .map(async name => ({ name: name.replace(/\.sql$/, ""), version: name.split("_")[0], sql: await readFile(new URL(`../migrations/${name}`, import.meta.url), "utf8") })));
export const patch = version => pendingPatches.find(p => p.version === version).sql;

export const id = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

const extensions = { pgcrypto, pg_trgm };

// PGlite has no pg_cron binary. The committed migration still runs
// `create extension if not exists pg_cron` on real Postgres (that statement
// creates the cron schema). Tests swap only that statement for a stand-in so
// the rest of the migration, including the idempotent schedule, still applies.
const PGLITE_CRON = `
CREATE SCHEMA IF NOT EXISTS cron;
CREATE TABLE IF NOT EXISTS cron.job (
  jobid bigint PRIMARY KEY,
  jobname text UNIQUE NOT NULL,
  schedule text NOT NULL,
  command text NOT NULL
);
CREATE OR REPLACE FUNCTION cron.unschedule(jobid bigint) RETURNS boolean
LANGUAGE plpgsql AS $unschedule$
DECLARE removed int;
BEGIN
  DELETE FROM cron.job AS j WHERE j.jobid = unschedule.jobid;
  GET DIAGNOSTICS removed = ROW_COUNT;
  RETURN removed > 0;
END
$unschedule$;
CREATE OR REPLACE FUNCTION cron.schedule(job_name text, p_schedule text, p_command text) RETURNS bigint
LANGUAGE plpgsql AS $schedule$
DECLARE new_id bigint;
BEGIN
  SELECT j.jobid INTO new_id FROM cron.job AS j WHERE j.jobname = job_name;
  IF new_id IS NULL THEN
    SELECT coalesce(max(j.jobid), 0) + 1 INTO new_id FROM cron.job AS j;
    INSERT INTO cron.job (jobid, jobname, schedule, command) VALUES (new_id, job_name, p_schedule, p_command);
  ELSE
    UPDATE cron.job AS j SET schedule = p_schedule, command = p_command WHERE j.jobid = new_id;
  END IF;
  RETURN new_id;
END
$schedule$;
`;
export const sqlForPglite = sql => sql.replace(/create extension if not exists pg_cron\s*;/i, PGLITE_CRON);

/** Builds the database from nothing: platform stand-ins, the snapshot, then every pending patch not in [skip]. */
export async function buildDb({ skip = [] } = {}) {
  const db = new PGlite({ extensions });
  // Platform auth/storage stand-ins only. All public application DDL, policies,
  // grants, views, triggers and functions below are the unmodified live dump.
  await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role BYPASSRLS;
    CREATE SCHEMA auth; CREATE SCHEMA storage; CREATE SCHEMA extensions;
    CREATE EXTENSION pgcrypto WITH SCHEMA extensions; CREATE EXTENSION pg_trgm WITH SCHEMA extensions;
    GRANT USAGE ON SCHEMA extensions TO anon, authenticated, service_role;
    CREATE TABLE auth.users(id uuid PRIMARY KEY, email text);
    CREATE TABLE auth.sessions(id uuid PRIMARY KEY, user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE);
    CREATE TABLE auth.refresh_tokens(id int PRIMARY KEY, session_id uuid REFERENCES auth.sessions(id) ON DELETE CASCADE);
    CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;
    CREATE FUNCTION auth.role() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('request.jwt.claim.role', true), '') $$;
    GRANT USAGE ON SCHEMA auth TO anon, authenticated, service_role;
    CREATE TABLE storage.objects(id uuid PRIMARY KEY DEFAULT gen_random_uuid(), bucket_id text NOT NULL, name text NOT NULL, owner uuid, owner_id text);
    ALTER TABLE storage.objects ENABLE ROW LEVEL SECURITY;
    GRANT SELECT ON storage.objects TO authenticated;
    CREATE POLICY "test storage own" ON storage.objects FOR SELECT TO authenticated USING(owner_id = auth.uid()::text);
  `);
  await db.exec(snapshot);
  await db.exec(SESSION);
  for (const { version, sql } of pendingPatches) if (!skip.includes(version)) await db.exec(sqlForPglite(sql));
  return db;
}

// Session settings are not part of a dumped data directory, so every database sets them.
const SESSION = "SET search_path = public, extensions; SET row_security = on;";
// One migrated database per [skip] set, built and dumped once per test file; each baseDb is a clone of it.
const dumps = new Map();
const dumpOf = skip => {
  const key = pendingPatches.filter(p => !skip.includes(p.version)).map(p => p.version).join();
  if (!dumps.has(key)) dumps.set(key, buildDb({ skip }).then(async db => { const dump = await db.dumpDataDir("none"); await db.close(); return dump; }));
  return dumps.get(key);
};

/** A fresh database (a clone of the migrated one): platform stand-ins, the snapshot, then every pending patch not in [skip]. */
export async function baseDb({ skip = [] } = {}) {
  const db = new PGlite({ loadDataDir: await dumpOf(skip), extensions });
  await db.exec(SESSION);

  /** Acts as [uid] (null: no user) in [role], as PostgREST sets a request's JWT claims. */
  const asUser = async (uid, role = "authenticated") => {
    await db.exec("RESET ROLE");
    await db.query("SELECT set_config('request.jwt.claim.sub', $1, false), set_config('request.jwt.claim.role', $2, false)", [uid ?? "", role]);
    await db.exec(`SET ROLE ${role}`);
  };
  /** Back to the superuser, with no JWT claims. */
  const admin = async () => {
    await db.exec("RESET ROLE");
    await db.exec("SELECT set_config('request.jwt.claim.sub', '', false), set_config('request.jwt.claim.role', '', false)");
  };
  /** As [uid] (null: anon), as PostgREST runs a request; the rows. */
  const as = async (uid, sql, params = []) => {
    await asUser(uid, uid === null ? "anon" : "authenticated");
    try { return (await db.query(sql, params)).rows; } finally { await admin(); }
  };
  /** As the service role (the Edge functions); the rows. */
  const service = async (sql, params = []) => {
    await asUser(null, "service_role");
    try { return (await db.query(sql, params)).rows; } finally { await admin(); }
  };
  /** A SQLSTATE, message and hint matcher for assert.rejects. */
  const refusal = (code, message, hint) => e => e.code === code && (message === undefined || (message instanceof RegExp ? message.test(e.message) : e.message === message))
    && (hint === undefined || e.hint === hint);
  return { db, asUser, admin, as, service, refusal };
}
