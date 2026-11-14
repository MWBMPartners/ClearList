// M8 (20261107170000_balances) on the bills fixture: one database per test
// file, each test in a transaction that is rolled back, and every statement
// in a savepoint, so a refused one leaves the transaction usable and the next
// test meets the fixture as it was built. Not a test file itself.
import { billFixture } from "./bills-fixture.mjs";

export * from "./bills-fixture.mjs";
export { S2, XR, XS } from "./trips-fixture.mjs";
export const BALANCES = "20261107170000";
/** A zero-sum, one-unit share list. */
export const UNIT = 720720;

/** The bills fixture plus transaction-safe helpers (see above). */
export async function balancesFixture() {
  const f = await billFixture();
  /** Runs [sql] as [uid] ("service" for the service role, null for anon) in a savepoint; the full result. */
  const exec = async (uid, sql, params = []) => {
    await f.db.exec("SAVEPOINT m8_attempt");
    try {
      if (uid === "service") await f.asUser(null, "service_role");
      else if (uid !== "admin") await f.asUser(uid, uid === null ? "anon" : "authenticated");
      const result = await f.db.query(sql, params);
      await f.admin();
      await f.db.exec("RELEASE SAVEPOINT m8_attempt");
      return result;
    } catch (e) {
      await f.db.exec("ROLLBACK TO SAVEPOINT m8_attempt");
      await f.admin();
      throw e;
    }
  };
  /** As [uid], the rows. */
  const as = async (uid, sql, params = []) => (await exec(uid, sql, params)).rows;
  /** As the service role, the rows. */
  const service = (sql, params = []) => as("service", sql, params);
  /** As the superuser (the fixture's own writes), the rows. */
  const admin = (sql, params = []) => as("admin", sql, params);
  /** Runs [fn] in a transaction that is always rolled back. */
  const tx = async fn => {
    await f.db.exec("BEGIN");
    try { return await fn(); } finally { await f.db.exec("ROLLBACK"); await f.admin(); }
  };
  /** The UTC date [days] from the transaction's now(), as yyyy-MM-dd. */
  const day = async (days = 0) => (await admin("SELECT ((now() AT TIME ZONE 'UTC')::date + $1::int)::text AS d", [days]))[0].d;
  /** Writes a row as the superuser with every trigger off (to age a stamp the guards keep). */
  const raw = async (sql, params = []) => {
    await admin("SET LOCAL session_replication_role = replica");
    try { return await admin(sql, params); } finally { await admin("SET LOCAL session_replication_role = DEFAULT"); }
  };
  /** Inserts a row into [table] from [row] as [uid]; the inserted row (RETURNING *), or [] when ignored. */
  const insert = (uid, table, row, suffix = "") => {
    const keys = Object.keys(row);
    return as(uid, `INSERT INTO ${table}(${keys.join(",")}) VALUES (${keys.map((_, i) => `$${i + 1}`).join(",")}) ${suffix} RETURNING *`,
      keys.map(k => row[k] !== null && typeof row[k] === "object" ? JSON.stringify(row[k]) : row[k]));
  };
  return { ...f, exec, as, service, admin, tx, day, raw, insert };
}
