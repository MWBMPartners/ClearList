import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { PGlite } from "@electric-sql/pglite";

// 20261022120200_apple_only_account_changes against a stand-in for Supabase
// Auth's users table (the columns its account endpoints write). A connected AI
// app's token reaches PUT /auth/v1/user, so these refusals are what stop an app
// adding a password, or moving the account to its own email, and signing in.

const migration = await readFile(new URL("../migrations/20261022120200_apple_only_account_changes.sql", import.meta.url), "utf8");
const person = "00000000-0000-4000-8000-000000000001";

async function authUsers({ columns = true } = {}) {
  const db = new PGlite();
  await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE SCHEMA auth;
    CREATE TABLE auth.users(id uuid PRIMARY KEY, email text, last_sign_in_at timestamptz
      ${columns ? ", encrypted_password text, email_change text DEFAULT '', phone_change text DEFAULT ''" : ""});`);
  await db.exec(migration);
  return db;
}

test("Apple sign-ups and sign-ins still work: no password, no pending change", async () => {
  const db = await authUsers();
  try {
    await db.query("INSERT INTO auth.users(id,email,encrypted_password) VALUES($1,'x@privaterelay.appleid.com','')", [person]);
    await db.query("UPDATE auth.users SET last_sign_in_at=now(), encrypted_password='', email_change='' WHERE id=$1", [person]);
    // Supabase itself (service role, dashboard) can still change the address directly.
    await db.query("UPDATE auth.users SET email='new@privaterelay.appleid.com' WHERE id=$1", [person]);
    assert.equal((await db.query("SELECT count(*)::int AS n FROM auth.users")).rows[0].n, 1);
  } finally { await db.close(); }
});

test("no account can gain a password, or start an email or phone change", async () => {
  const db = await authUsers();
  try {
    await db.query("INSERT INTO auth.users(id,email) VALUES($1,'x@privaterelay.appleid.com')", [person]);
    await assert.rejects(db.query("UPDATE auth.users SET encrypted_password='$2a$10$abc' WHERE id=$1", [person]), /can't have a password/);
    await assert.rejects(db.query("UPDATE auth.users SET email_change='attacker@evil.test' WHERE id=$1", [person]), /can't be changed/);
    await assert.rejects(db.query("UPDATE auth.users SET phone_change='+447700900000' WHERE id=$1", [person]), /phone number/);
    await assert.rejects(db.query("INSERT INTO auth.users(id,email,encrypted_password) VALUES(gen_random_uuid(),'p@example.test','$2a$10$abc')"),
      /can't have a password/);
    const row = (await db.query("SELECT encrypted_password, email_change, phone_change FROM auth.users WHERE id=$1", [person])).rows[0];
    assert.deepEqual(row, { encrypted_password: null, email_change: "", phone_change: "" });
  } finally { await db.close(); }
});

test("the guard can't be called by clients, and test databases without those columns skip it", async () => {
  const db = await authUsers({ columns: false });
  try {
    const triggers = (await db.query("SELECT count(*)::int AS n FROM pg_trigger WHERE tgrelid = 'auth.users'::regclass AND NOT tgisinternal")).rows[0].n;
    assert.equal(triggers, 0);
    const grants = (await db.query(`SELECT has_function_privilege('anon', 'public.clearlist_apple_only_account_changes()', 'EXECUTE') AS anon,
      has_function_privilege('authenticated', 'public.clearlist_apple_only_account_changes()', 'EXECUTE') AS authenticated`)).rows[0];
    assert.deepEqual(grants, { anon: false, authenticated: false });
  } finally { await db.close(); }
});
