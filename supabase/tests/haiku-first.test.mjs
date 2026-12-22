// 20261229100000_haiku_first and its rollout steps (supabase/ROLLOUT.md, "Haiku"): the live inbox's row moves to Haiku alone,
// a row the owner has changed stays, and the written switch and rollback do what they say.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { after, test } from "node:test";
import { DEFAULT_MODEL_CONFIG, modelConfigFrom, SMALL_MODEL, STRONG_MODEL } from "../functions/_shared/inbox/cost.ts";
import { inboxFixture } from "./inbox-fixture.mjs";

const FILE = "20261229100000_haiku_first.sql", OLD = "claude-sonnet-5-5";
const sql = await readFile(new URL(`../migrations/${FILE}`, import.meta.url), "utf8");
const rollout = await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8");
const section = rollout.slice(rollout.indexOf("## Haiku (`20261229100000_haiku_first`)")).split("\n## ")[0] || "";
const [turnOn, rollback] = [...section.matchAll(/```sql\n([\s\S]*?)```/g)].map((m) => m[1]);

const { db } = await inboxFixture({ skip: ["20261229100000"] });
after(() => db.close());
const row = async () => {
  const [r] = (await db.query("SELECT model_classify AS classify, model_extract AS extract, model_escalate AS escalate FROM clearlist_inbox_ops")).rows;
  return r;
};
const set = (classify, extract, escalate) => db.query("UPDATE clearlist_inbox_ops SET model_classify = $1, model_extract = $2, model_escalate = $3", [classify, extract, escalate]);

test("the shipped row moves to Haiku alone; a row the owner set stays; running it again changes nothing", async () => {
  assert.deepEqual(await row(), { classify: OLD, extract: OLD, escalate: null });
  await db.exec(sql);
  assert.deepEqual(await row(), { ...DEFAULT_MODEL_CONFIG });
  await db.exec(sql);
  assert.deepEqual(await row(), { ...DEFAULT_MODEL_CONFIG });
  for (const own of [[OLD, OLD, STRONG_MODEL], [SMALL_MODEL, OLD, null], [STRONG_MODEL, STRONG_MODEL, null]]) {
    await set(...own);
    await db.exec(sql);
    assert.deepEqual(Object.values(await row()), own);
  }
});

test("the written switch turns Sonnet's check on, and the worker accepts it; the written rollback goes back", async () => {
  await set(SMALL_MODEL, SMALL_MODEL, null);
  await db.exec(turnOn);
  const on = await row();
  assert.deepEqual(on, { classify: SMALL_MODEL, extract: SMALL_MODEL, escalate: STRONG_MODEL });
  assert.deepEqual(modelConfigFrom(on), { ok: true, value: on });
  await db.exec(rollback);
  const back = await row();
  assert.deepEqual(back, { classify: OLD, extract: OLD, escalate: null });
  assert.equal(modelConfigFrom(back).ok, true);
  const defaults = (await db.query("SELECT column_default AS d FROM information_schema.columns WHERE table_name = 'clearlist_inbox_ops' AND column_name IN ('model_classify','model_extract')")).rows;
  assert.ok(defaults.length === 2 && defaults.every((x) => x.d.includes(OLD)));
});
