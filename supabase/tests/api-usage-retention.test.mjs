import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { baseDb, id, sqlForPglite } from "./schema-fixture.mjs";

const migrationUrl = new URL("../migrations/20261128180000_clearlist_api_usage_retention.sql", import.meta.url);
const sql = await readFile(migrationUrl, "utf8");

test("clearlist_api_usage rows older than 90 days are scheduled for deletion", async () => {
  assert.match(sql, /create extension if not exists pg_cron\s*;/i);
  assert.match(sql, /cleanup-api-usage/);
  assert.match(sql, /interval '90 days'/);

  const { db } = await baseDb();
  const jobs = async () => (await db.query(
    "SELECT jobid, schedule, command FROM cron.job WHERE jobname = 'cleanup-api-usage' ORDER BY jobid")).rows;
  const first = await jobs();
  assert.equal(first.length, 1);
  assert.equal(first[0].schedule, "0 3 * * *");
  assert.match(first[0].command, /DELETE FROM public\.clearlist_api_usage/);
  assert.match(first[0].command, /90 days/);

  // Applying the migration again replaces that one job rather than adding another.
  await db.exec(sqlForPglite(sql));
  const second = await jobs();
  assert.equal(second.length, 1);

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
