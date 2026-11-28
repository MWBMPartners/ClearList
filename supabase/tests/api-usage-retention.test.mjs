import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { baseDb, id, sqlForPglite } from "./schema-fixture.mjs";

const migrationUrl = new URL("../migrations/20261128180000_clearlist_api_usage_retention.sql", import.meta.url);
const sql = await readFile(migrationUrl, "utf8");

test("clearlist_api_usage rows older than 90 days are scheduled for deletion", async () => {
  assert.match(sql, /create extension if not exists pg_cron\s*;/i);
  assert.match(sql, /cleanup-api-usage/);
  assert.match(sql, /cleanup-cron-run-details/);
  assert.match(sql, /cron\.job_run_details/);
  assert.match(sql, /interval '90 days'/);

  const { db } = await baseDb();
  const jobs = async name => (await db.query(
    "SELECT jobid, schedule, command FROM cron.job WHERE jobname = $1 ORDER BY jobid", [name])).rows;
  const first = await jobs("cleanup-api-usage");
  assert.equal(first.length, 1);
  assert.equal(first[0].schedule, "0 3 * * *");
  assert.match(first[0].command, /DELETE FROM public\.clearlist_api_usage/);
  assert.match(first[0].command, /90 days/);
  const history = await jobs("cleanup-cron-run-details");
  assert.equal(history.length, 1);
  assert.match(history[0].command, /DELETE FROM cron\.job_run_details/);
  await db.query(`INSERT INTO cron.job_run_details (end_time) VALUES
    (now() - interval '8 days'), (now() - interval '1 day')`);
  await db.exec(history[0].command);
  assert.equal((await db.query("SELECT end_time FROM cron.job_run_details")).rows.length, 1);

  // The stand-in rejects a second schedule of the same name, so dropping the
  // unschedule step makes the re-apply below fail.
  await assert.rejects(
    db.query("SELECT cron.schedule('cleanup-api-usage', '0 3 * * *', 'SELECT 1')"),
    /already exists/);

  // Applying the migration again replaces that one job rather than adding another.
  await db.exec(sqlForPglite(sql));
  const second = await jobs("cleanup-api-usage");
  assert.equal(second.length, 1);
  assert.equal((await jobs("cleanup-cron-run-details")).length, 1);

  await db.query("INSERT INTO auth.users (id, email) VALUES ($1, 'usage@example.test')", [id(1)]);
  await db.query(`INSERT INTO public.clearlist_api_usage
      (user_id, endpoint, model, input_tokens, output_tokens, success, called_at)
    VALUES
      ($1, 'parse-receipt', 'claude-sonnet', 12, 3, true, now() - interval '91 days'),
      ($1, 'fx', NULL, NULL, NULL, true, now() - interval '1 day')`, [id(1)]);
  await db.exec(second[0].command);
  const left = (await db.query(
    "SELECT endpoint FROM public.clearlist_api_usage WHERE user_id = $1 ORDER BY endpoint", [id(1)])).rows;
  assert.deepEqual(left.map(row => row.endpoint), ["fx"]);
});
