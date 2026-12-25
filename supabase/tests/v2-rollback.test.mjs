// Undoing the V2 migrations (supabase/ROLLOUT.md, "Undoing the V2 migrations"): the SQL blocks are read from that
// file and run as written.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION } from "./inbox-fixture.mjs";
import { A, a1, J, O, P, PROJECTS, projectsFixture, R } from "./projects-fixture.mjs";
import { patch, sqlForPglite } from "./schema-fixture.mjs";

const rollout = await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8");
const block = name => {
  const found = [...rollout.matchAll(/```sql\n([\s\S]*?)```/g)].map(m => m[1]).filter(sql => sql.startsWith(`-- ${name}\n`));
  assert.equal(found.length, 1, name);
  return found[0];
};
const TRIP_HUB = "20261228100000", MEASURES = "20261230100000";
// Recipes and meals, and cooking, need the projects file.
const MEALS = "20261226100000", COOKING = "20261226110000";
const COLUMNS = "('project_type','project_budget_minor','project_budget_currency')";
/** Every function with its text and grants, table, column, constraint, index, trigger and policy in public; [without] the columns an undo leaves. */
const shape = async (db, without = false) => (await db.query(`
  SELECT 'f' AS k, p.oid::regprocedure::text || ' ' || md5(pg_get_functiondef(p.oid)) || ' ' || COALESCE(p.proacl::text, '') AS v FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.prokind = 'f'
  UNION ALL SELECT 'c', c.table_name || '.' || c.column_name || ' ' || c.data_type || ' ' || c.is_nullable || ' ' || COALESCE(c.column_default, '') FROM information_schema.columns c WHERE c.table_schema = 'public' ${without ? `AND c.column_name NOT IN ${COLUMNS}` : ""}
  UNION ALL SELECT 'k', conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint WHERE connamespace = 'public'::regnamespace ${without ? "AND conname NOT LIKE 'grocery_lists_project_%'" : ""}
  UNION ALL SELECT 'i', indexdef FROM pg_indexes WHERE schemaname = 'public'
  UNION ALL SELECT 't', tgrelid::regclass || ' ' || tgname FROM pg_trigger WHERE NOT tgisinternal
  UNION ALL SELECT 'p', tablename || ' ' || policyname FROM pg_policies WHERE schemaname = 'public'
  UNION ALL SELECT 'g', key FROM clearlist_inbox_flags ORDER BY 1, 2`)).rows;
/** The sections the export's own text names (one with no rows isn't in a reply), and that it still runs. */
const named = async f => {
  const r = await f.call(O, "clearlist_account_export", { p_limit: 1000 });
  assert.ok(r.ok, r.message);
  const src = (await f.db.query("SELECT prosrc FROM pg_proc WHERE proname = 'clearlist_account_export'")).rows[0].prosrc;
  return ["ai_consents", "ai_spend", "project_links"].filter(x => src.includes(`['${x}'`));
};
const apply = (f, version) => f.db.exec(sqlForPglite(patch(version)));
const refuses = (f, name, message) => assert.rejects(f.db.exec(block(name)), message);

/** The world before both files, taken through steps 1 and 2. */
async function applied() {
  const f = await projectsFixture({ skip: [PROJECTS, AI_GATEWAY_VERSION, MEALS, COOKING, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION] });
  await f.db.exec("UPDATE grocery_lists SET layout = NULL WHERE layout = 'project'");
  const before = await shape(f.db);
  await f.db.exec(block("save: projects"));
  await apply(f, PROJECTS);
  const between = await shape(f.db);
  await f.db.exec(block("save: gateway"));
  await apply(f, AI_GATEWAY_VERSION);
  return { f, before, between, both: await shape(f.db) };
}

test("the steps as written: the gateway's undo gives back the schema before it, then the projects' does, and both apply again", async () => {
  const { f, before, between, both } = await applied();
  try {
    assert.deepEqual(await named(f), ["ai_consents", "ai_spend", "project_links"]);
    await assert.rejects(f.db.exec(block("save: projects")), /duplicate key/);
    await assert.rejects(f.db.exec(block("save: gateway")), /duplicate key/);
    await f.db.exec("INSERT INTO clearlist_inbox_flags(key, state) VALUES ('purpose:assistant', 'off')");

    await f.db.exec(block("undo: gateway"));
    assert.deepEqual(await shape(f.db), between);
    assert.deepEqual(await named(f), ["ai_spend", "project_links"]);
    await refuses(f, "undo: gateway", /No saved functions/);

    await f.db.exec(block("undo: projects"));
    assert.deepEqual(await shape(f.db, true), before);
    assert.deepEqual(await named(f), ["ai_spend"]);
    await refuses(f, "undo: projects", /No saved functions/);

    // Again, from the start.
    await f.db.exec(block("save: projects"));
    await apply(f, PROJECTS);
    await f.db.exec(block("save: gateway"));
    await apply(f, AI_GATEWAY_VERSION);
    assert.deepEqual(await shape(f.db), both);
    assert.deepEqual(await named(f), ["ai_consents", "ai_spend", "project_links"]);
  } finally { await f.db.close(); }
});

test("an undo out of order, or with something to lose, stops and changes nothing", async () => {
  const { f, both } = await applied();
  try {
    const same = async () => assert.deepEqual(await shape(f.db), both);
    await refuses(f, "undo: projects", /Undo the gateway ledger first/);
    await same();
    await f.db.exec(`INSERT INTO clearlist_ai_consents(user_id, feature, version) VALUES ('${O}', 'assistant', 1)`);
    await refuses(f, "undo: gateway", /The assistant has been used/);
    await same();
    await f.db.exec("DELETE FROM clearlist_ai_consents");
    await f.db.exec(block("undo: gateway"));
    await f.db.exec(`UPDATE grocery_lists SET layout = 'project' WHERE id = '${J}'`);
    assert.ok((await f.link(O, J, "other", { list: P })).ok);
    await refuses(f, "undo: projects", /Projects are in use/);
    assert.equal((await f.stored(J)).length, 1);
  } finally { await f.db.close(); }
});

test("the trip hub's undo gives the scrub back, alone or with the others applied, and stops once a trip uses it", async () => {
  const f = await projectsFixture({ skip: [TRIP_HUB] });
  try {
    const scrub = async () => (await f.db.query("SELECT pg_get_functiondef(oid) AS d, proacl::text AS a FROM pg_proc WHERE proname='clearlist_scrub_items'")).rows;
    const before = await scrub(), others = await shape(f.db);
    await refuses(f, "undo: trip hub", /relation .* does not exist|No saved functions/);
    await f.db.exec(block("save: trip hub"));
    await apply(f, TRIP_HUB);
    await assert.rejects(f.db.exec(block("save: trip hub")), /duplicate key/);
    const applied = await shape(f.db);
    assert.match((await scrub())[0].d, /cancel_by = NULL/);
    for (const [use, clear] of [[`UPDATE list_items SET cancel_by='2027-05-01 UTC' WHERE id='${a1}'`, `UPDATE list_items SET cancel_by=NULL WHERE id='${a1}'`],
      [`UPDATE grocery_lists SET travellers=2 WHERE id='${R}'`, `UPDATE grocery_lists SET travellers=NULL WHERE id='${R}'`],
      [`UPDATE grocery_lists SET stay_draft='{}' WHERE id='${A}'`, `UPDATE grocery_lists SET stay_draft=NULL WHERE id='${A}'`]]) {
      await f.db.exec(use);
      await refuses(f, "undo: trip hub", /The trip hub is in use/);
      assert.deepEqual(await shape(f.db), applied);
      await f.db.exec(clear);
    }
    await f.db.exec(block("undo: trip hub"));
    assert.deepEqual(await scrub(), before);
    const left = new Set(others.map(x => x.k + x.v));
    assert.deepEqual((await shape(f.db)).map(x => x.k + x.v).filter(v => !left.has(v)).map(v => v.split(" ")[0]).sort(),
      ["cgrocery_lists.stay_draft", "cgrocery_lists.travellers", "clist_items.cancel_by", "kgrocery_lists", "kgrocery_lists", "klist_items"]);
    await refuses(f, "undo: trip hub", /No saved functions/);
    await f.db.exec(block("save: trip hub"));
    await apply(f, TRIP_HUB);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("neither undo runs while recipes or cooking are applied, so nobody's export loses them", async () => {
  for (const version of [MEALS, COOKING]) {
    const { f } = await applied();
    try {
      await apply(f, version);
      const after = await shape(f.db);
      for (const name of ["undo: gateway", "undo: projects"]) await refuses(f, name, /Undo recipes and cooking first/);
      assert.deepEqual(await shape(f.db), after);
    } finally { await f.db.close(); }
  }
});

test("the saved functions are closed to the apps", async () => {
  const { f } = await applied();
  try { for (const uid of [O, null]) assert.equal((await f.attempt(uid, "SELECT * FROM clearlist_rollout.saved")).code, "42501"); } finally { await f.db.close(); }
});

test("the AI measures come out again as written, leaving the schema as it was, and apply again", async () => {
  const f = await projectsFixture({ skip: [MEASURES, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, MEASURES);
    const applied = await shape(f.db);
    await f.db.exec(block("undo: ai measures"));
    assert.deepEqual(await shape(f.db), before);
    await apply(f, MEASURES);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("the inbox's reviewed changes, quotes and learned filing come out again as written, but not while somebody relies on the setting", async () => {
  const f = await projectsFixture({ skip: [REVIEWED_VERSION, UNIVERSAL_VERSION] });
  try {
    const before = await shape(f.db);
    await refuses(f, "undo: inbox reviewed", /relation .* does not exist|No saved functions/);
    await f.db.exec(block("save: inbox reviewed"));
    await apply(f, REVIEWED_VERSION);
    await assert.rejects(f.db.exec(block("save: inbox reviewed")), /duplicate key/);
    const applied = await shape(f.db);
    await f.db.exec(`INSERT INTO inbox_learned_filing(owner_id, enabled) VALUES ('${O}', false)`);
    await refuses(f, "undo: inbox reviewed", /Somebody has turned learned filing off/);
    assert.deepEqual(await shape(f.db), applied);
    await f.db.exec("UPDATE inbox_learned_filing SET enabled = true");
    await f.db.exec(block("undo: inbox reviewed"));
    assert.deepEqual(await shape(f.db), before);
    await refuses(f, "undo: inbox reviewed", /No saved functions/);
    await f.db.exec(block("save: inbox reviewed"));
    await apply(f, REVIEWED_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("reading the lists comes out again as written, needs no save, and not once anybody has agreed to it", async () => {
  const f = await projectsFixture({ skip: [LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, LIST_ABOUT_VERSION);
    const applied = await shape(f.db);
    await f.db.exec(`INSERT INTO clearlist_ai_consents(user_id, feature, version) VALUES ('${O}', 'lists', 1)`);
    await refuses(f, "undo: list about", /Somebody has used it/);
    assert.deepEqual(await shape(f.db), applied);
    await f.db.exec("DELETE FROM clearlist_ai_consents");
    await f.db.exec(block("undo: list about"));
    assert.deepEqual(await shape(f.db), before);
    await apply(f, LIST_ABOUT_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("the lists the AI may see come out again as written, before reading the lists does, and not once anybody has used it", async () => {
  const f = await projectsFixture({ skip: [AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, AI_LISTS_VERSION);
    const applied = await shape(f.db);
    await refuses(f, "undo: list about", /Undo the lists the AI may see first/);
    for (const [use, clear] of [[`INSERT INTO clearlist_ai_consents(user_id, feature, version) VALUES ('${O}', 'lists', 2)`, "DELETE FROM clearlist_ai_consents"],
      [`INSERT INTO clearlist_ai_list_locks(user_id, list_id, state) VALUES ('${O}', '${A}', 'private')`, "DELETE FROM clearlist_ai_list_locks"]]) {
      await f.db.exec(use);
      await refuses(f, "undo: ai lists", /Somebody has used it/);
      await f.db.exec(clear);
    }
    assert.deepEqual(await shape(f.db), applied);
    await f.db.exec(block("undo: ai lists"));
    assert.deepEqual(await shape(f.db), before);
    assert.equal((await f.db.query("SELECT consent_version AS v FROM clearlist_ai_feature_limits WHERE feature = 'lists'")).rows[0].v, 1);
    await apply(f, AI_LISTS_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("a recipe's pictures come out again as written, before reading the lists does, and not once anybody has agreed to it", async () => {
  const f = await projectsFixture({ skip: [RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, RECIPE_PICTURES_VERSION);
    const applied = await shape(f.db);
    await refuses(f, "undo: list about", /clearlist_ai_reserve has changed/);
    await f.db.exec(`INSERT INTO clearlist_ai_consents(user_id, feature, version) VALUES ('${O}', 'recipes', 1)`);
    await refuses(f, "undo: recipe pictures", /Somebody has used it/);
    await f.db.exec("DELETE FROM clearlist_ai_consents");
    await f.db.exec(block("undo: recipe pictures"));
    assert.deepEqual(await shape(f.db), before);
    await apply(f, RECIPE_PICTURES_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("locking a renamed list again comes out as written, before the lists the AI may see do, and needs no save", async () => {
  const f = await projectsFixture({ skip: [AI_LIST_RENAMED_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, AI_LIST_RENAMED_VERSION);
    const applied = await shape(f.db);
    await refuses(f, "undo: ai lists", /Undo the renamed lists first/);
    await f.db.exec(block("undo: ai list renamed"));
    assert.deepEqual(await shape(f.db), before);
    await apply(f, AI_LIST_RENAMED_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("a feature's cap for the month comes out again as written, needs no save, and not while one is set", async () => {
  const f = await projectsFixture({ skip: [MONTH_CAP_VERSION] });
  try {
    const before = await shape(f.db);
    await apply(f, MONTH_CAP_VERSION);
    const applied = await shape(f.db);
    await f.db.exec("UPDATE clearlist_ai_feature_limits SET monthly_total_cap_pence = 1000 WHERE feature = 'assistant'");
    await refuses(f, "undo: month cap", /A month's cap is set/);
    await f.db.exec("UPDATE clearlist_ai_feature_limits SET monthly_total_cap_pence = NULL");
    await f.db.exec(block("undo: month cap"));
    assert.deepEqual(await shape(f.db), before);
    await apply(f, MONTH_CAP_VERSION);
    assert.deepEqual(await shape(f.db), applied);
  } finally { await f.db.close(); }
});

test("universal items come out again as written, before the files they build on, but not once anybody relies on them", async () => {
  const f = await projectsFixture({ skip: [TRIP_HUB, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  const COLUMNS = ["clist_items.facts", "cgrocery_lists.purpose", "klist_items list_items_facts_shape", "kgrocery_lists grocery_lists_purpose_size"];
  const without = rows => rows.map(x => x.k + x.v).filter(v => !COLUMNS.some(c => v.startsWith(`${c} `)));
  try {
    await f.db.exec(block("save: trip hub"));
    await apply(f, TRIP_HUB);
    await f.db.exec(block("save: inbox reviewed"));
    await apply(f, REVIEWED_VERSION);
    const before = await shape(f.db);
    await refuses(f, "undo: universal items", /No saved functions/);
    await f.db.exec(block("save: universal items"));
    await apply(f, UNIVERSAL_VERSION);
    await assert.rejects(f.db.exec(block("save: universal items")), /duplicate key/);
    const applied = await shape(f.db);
    for (const name of ["undo: trip hub", "undo: inbox reviewed"]) await refuses(f, name, /Undo universal items first/);
    for (const [use, clear] of [[`UPDATE list_items SET facts='{"v":1}' WHERE id='${a1}'`, `UPDATE list_items SET facts=NULL WHERE id='${a1}'`],
      [`UPDATE grocery_lists SET purpose='For the flat' WHERE id='${A}'`, `UPDATE grocery_lists SET purpose=NULL WHERE id='${A}'`]]) {
      await f.db.exec(use);
      await refuses(f, "undo: universal items", /Universal items are in use/);
      await f.db.exec(clear);
    }
    assert.deepEqual(await shape(f.db), applied);
    await f.db.exec(block("undo: universal items"));
    assert.deepEqual(without(await shape(f.db)), without(before));
    assert.equal((await shape(f.db)).length, before.length + COLUMNS.length);
    await refuses(f, "undo: universal items", /No saved functions/);
    await f.db.exec(block("save: universal items"));
    await apply(f, UNIVERSAL_VERSION);
    assert.deepEqual(await shape(f.db), applied);
    // Then the two it blocked.
    await f.db.exec(block("undo: universal items"));
    await f.db.exec(block("undo: inbox reviewed"));
    await f.db.exec(block("undo: trip hub"));
  } finally { await f.db.close(); }
});
