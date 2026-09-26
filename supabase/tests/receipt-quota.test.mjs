import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

const { PGlite } = await import(process.env.PGLITE_MODULE ?? "@electric-sql/pglite");
const schema = await readFile(new URL("../migrations/001_clearlist_schema.sql", import.meta.url), "utf8");
const patch = await readFile(new URL("../migrations/20260926081816_bound_receipt_scan_attempts.sql", import.meta.url), "utf8");
const user = "00000000-0000-4000-8000-000000000001";
const other = "00000000-0000-4000-8000-000000000002";

test("atomic quota bounds failed and pending attempts without taking successful-scan credit for failures", async () => {
  const db = new PGlite();
  try {
    await db.exec(`CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role;
      CREATE SCHEMA auth; CREATE TABLE auth.users (id uuid PRIMARY KEY);
      INSERT INTO auth.users VALUES ('${user}'), ('${other}');`);
    await db.exec(schema.match(/CREATE TABLE clearlist_api_usage \([\s\S]*?\n\);/)[0]);
    await db.exec(patch);
    const reserve = async (uid = user, limit = 30) => (await db.query("SELECT reserve_receipt_scan_attempt($1::uuid, $2::integer) AS quota", [uid, limit])).rows[0].quota;
    for (let i = 0; i < 60; i++) {
      const q = await reserve();
      assert.equal(q.allowed, true);
      assert.equal(q.used, 1);
      await db.query("UPDATE clearlist_api_usage SET success = false WHERE id = $1", [q.reservation_id]);
    }
    assert.deepEqual(await reserve(), { allowed: false, used: 0, reason: "attempts" });
    assert.equal((await reserve(other)).allowed, true);
    await db.exec("UPDATE clearlist_api_usage SET called_at = now() - interval '25 hours'");
    assert.equal((await reserve()).allowed, true);
    await db.exec("DELETE FROM clearlist_api_usage");
    // PENDING reservations consume slots until completion, so concurrent paid
    // requests cannot all pass a count-then-write check. PGlite serializes these
    // queries; true multi-connection advisory-lock contention needs staging.
    for (let i = 0; i < 30; i++) assert.equal((await reserve()).allowed, true);
    assert.deepEqual(await reserve(), { allowed: false, used: 30, reason: "scans" });
    for (const [uid, limit] of [[null, 30], [user, null], [user, 0], [user, 31]]) {
      await assert.rejects(reserve(uid, limit));
    }
    for (const role of ["anon", "authenticated", "service_role"]) {
      const permission = (await db.query("SELECT has_function_privilege($1, 'public.reserve_receipt_scan_attempt(uuid,integer)', 'EXECUTE') AS allowed", [role])).rows[0].allowed;
      assert.equal(permission, role === "service_role");
    }
  } finally { await db.close(); }
});
