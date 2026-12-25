import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import test from "node:test";
import {
  A, CANT_OPEN, COOKING, D, G, GA, GE, GV, id, INVALID, J, K, LE, MEALS, mealsFixture, NOT_ON_LIST, O, Q, recipeDoc, refused, RG, RO, RP, X,
} from "./meals-fixture.mjs";
import { baseDb, patch, sqlForPglite } from "./schema-fixture.mjs";

// Structured recipes, sharing one on a project, and meals on items (20261226100000_recipes_and_meals;
// docs/clearlist-v2/ARCHITECTURE.md A6; android/docs/API_CONTRACT.md §16).

const PIE = recipeDoc("Pie");
const MEAL = link => JSON.stringify({ date: "2026-12-26", link, servings: 6, slot: "dinner" });

test("saving: the author's own, with a revision; a retry is one save, a stale device is told, a deleted one can be put back", async () => {
  const f = await mealsFixture();
  try {
    const recipe = id(601);
    assert.deepEqual((await f.save(O, recipe, PIE)).data, { recipeId: recipe, status: "saved", revision: 1 });
    // The reply was lost and the phone sends it again, still thinking it has never been saved.
    assert.deepEqual((await f.save(O, recipe, PIE)).data, { recipeId: recipe, status: "saved", revision: 1 });
    const second = recipeDoc("Leek pie");
    assert.deepEqual((await f.save(O, recipe, second, 1)).data, { recipeId: recipe, status: "saved", revision: 2 });
    // Another device, still on revision 1.
    assert.deepEqual((await f.save(O, recipe, recipeDoc("Old"), 1)).data, { recipeId: recipe, status: "conflict", revision: 2 });
    const mine = (await f.read(O, recipe)).data;
    assert.deepEqual(mine, { recipeId: recipe, revision: 2, mine: true, document: second, dietaryWithheld: false });
    assert.deepEqual(await f.row("recipes", recipe, "title, is_public, author_id"), { title: "Leek pie", is_public: false, author_id: O });
    // Deleted by its author over REST (the existing policy): the document goes with it.
    assert.equal((await f.attempt(O, "DELETE FROM recipes WHERE id=$1 RETURNING id", [recipe])).rows.length, 1);
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM recipe_documents")).rows[0].n, 0);
    assert.deepEqual((await f.save(O, recipe, PIE, 2)).data, { recipeId: recipe, status: "conflict", revision: 0 });
    assert.equal((await f.save(O, recipe, PIE)).data.revision, 1);
    // A recipe row from before documents: its author can add one; it reads as revision 0 until then.
    assert.deepEqual((await f.read(O, RO)).data, { recipeId: RO, revision: 0, mine: true, document: null, dietaryWithheld: false });
    assert.equal((await f.save(O, RO, PIE)).data.revision, 1);
  } finally { await f.db.close(); }
});

test("an id another account takes between the check and the write is refused, and nothing is stored", async () => {
  const f = await mealsFixture();
  try {
    // The usage row is written between the two: another account's recipe appears there.
    await f.db.exec(`CREATE FUNCTION public.test_other_first() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
        INSERT INTO public.recipes(id, author_id, title) VALUES ('${id(602)}', '${X}', 'Theirs'); RETURN NEW; END $$;
      CREATE TRIGGER test_other_first AFTER INSERT ON public.clearlist_api_usage FOR EACH ROW EXECUTE FUNCTION public.test_other_first();`);
    refused(assert, await f.save(O, id(602), PIE), "42501", CANT_OPEN, "target_unavailable");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM recipe_documents")).rows[0].n, 0);
  } finally { await f.db.close(); }
});

test("saving someone else's, and what isn't a recipe document, is refused with nothing of the text in the message", async () => {
  const f = await mealsFixture();
  try {
    for (const uid of [GE, GA, X]) refused(assert, await f.save(uid, RO, PIE), "42501", CANT_OPEN, "target_unavailable");
    refused(assert, await f.save(D, id(602), PIE), "42501", "Account unavailable", "account_unavailable");
    refused(assert, await f.save(null, id(602), PIE), "42501", /permission denied for function/);
    const bad = ["", "secret", "[]", "{\"secret\":1", recipeDoc("secret", { version: 2 }), recipeDoc("secret", { version: "1" }), recipeDoc("   "), recipeDoc("s".repeat(301)),
      recipeDoc("secret", { ingredients: {} }), recipeDoc("secret", { steps: null }), recipeDoc("secret", { dietary: "nuts" }), recipeDoc("secret", { dietary: ["nuts"] }),
      // Nobody can say who wrote these, so they could never be left out.
      recipeDoc("secret", { dietary: [{ text: "nuts" }] }), recipeDoc("secret", { dietary: [{ text: "nuts", from: "doctor" }] }),
      recipeDoc("secret\u0000"), recipeDoc("secret", { note: "x".repeat(1000000) })];
    for (const text of bad) {
      const r = await f.save(O, id(602), text);
      refused(assert, r, "22023", INVALID, "invalid_request");
    }
    for (const args of [[null, PIE], [id(602), null], [id(602), PIE, null], [id(602), PIE, -1]]) refused(assert, await f.save(O, ...args), "22023", INVALID, "invalid_request");
    assert.equal((await f.db.query("SELECT count(*)::int AS n FROM recipe_documents")).rows[0].n, 0);
    // A field this version doesn't know is kept as written.
    const later = recipeDoc("Pie", { zest: { x: 1 } });
    await f.save(O, id(602), later);
    assert.equal((await f.read(O, id(602))).data.document, later);
  } finally { await f.db.close(); }
});

test("limits: 120 changes an hour, 500 recipes, 20 MB; a refused save stores nothing", async () => {
  const f = await mealsFixture();
  try {
    await f.tx(async () => {
      await f.db.query("INSERT INTO clearlist_api_usage(user_id,endpoint,success) SELECT $1,'recipe-save',true FROM generate_series(1,119)", [O]);
      assert.equal((await f.save(O, id(603), PIE)).data.status, "saved");
      refused(assert, await f.save(O, id(603), recipeDoc("Next"), 1), "42501", "rate_limited", "rate_limited");
      // A retry of what is stored isn't a change, and nobody else is held up.
      assert.equal((await f.save(O, id(603), PIE)).data.revision, 1);
      assert.equal((await f.save(GA, id(604), PIE)).data.status, "saved");
      await f.db.query("UPDATE clearlist_api_usage SET called_at = now() - interval '61 minutes'");
      assert.equal((await f.save(O, id(603), recipeDoc("Next"), 1)).data.revision, 2);
    });
    const fill = (n, size) => f.db.query(`WITH r AS (INSERT INTO recipes(author_id,title) SELECT $1,'R' FROM generate_series(1,$2) RETURNING id)
      INSERT INTO recipe_documents(recipe_id,document) SELECT id, repeat('x',$3) FROM r`, [O, n, size]);
    await f.tx(async () => {
      await fill(499, 2);
      assert.equal((await f.save(O, id(603), PIE)).data.status, "saved");
      refused(assert, await f.save(O, id(604), PIE), "23514", /^clearlist_recipe: /, "too_many");
      assert.equal((await f.save(O, id(603), recipeDoc("Still editable"), 1)).data.revision, 2);
    });
    await f.tx(async () => {
      await fill(20, 1000000);
      await fill(1, 971520 - 100);
      refused(assert, await f.save(O, id(603), PIE), "23514", /^clearlist_recipe: /, "too_many");
      assert.equal(await f.row("recipes", id(603)), undefined);
    });
  } finally { await f.db.close(); }
});

test("a private recipe on a shared plan: linking shares nothing; its author shares it, without their own notes, and can take it back", async () => {
  const f = await mealsFixture();
  try {
    await f.save(O, RO, PIE);
    const link = (await f.link(O, J, "menu", { recipe: RO })).data.linkId;
    const stateFor = async uid => (await f.links(uid, J)).data.links[0].state;
    const closed = async uid => {
      refused(assert, await f.read(uid, RO), "42501", CANT_OPEN, "target_unavailable");
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM recipes WHERE id=$1", [RO])).rows, []);
    };
    for (const uid of [GA, GE, GV]) {
      await closed(uid);
      assert.equal(await stateFor(uid), "private");
      const reply = await f.recipes(uid, J);
      assert.deepEqual(reply.data, { projectId: J, recipes: [] });
      assert.equal(JSON.stringify([reply, await f.links(uid, J)]).includes(RO), false);
      // Not theirs to share, whatever they may do on the project.
      refused(assert, await f.share(uid, J, link, "recipe"), "42501", "You can't share that recipe here", "forbidden");
    }
    const row = share => ({ linkId: link, recipeId: RO, name: "Pie", revision: 1, mine: true, share });
    assert.deepEqual((await f.recipes(O, J)).data.recipes, [row("none")]);

    assert.deepEqual((await f.share(O, J, link, "recipe")).data, { projectId: J, linkId: link, share: "recipe" });
    assert.deepEqual((await f.recipes(O, J)).data.recipes, [row("recipe")]);
    for (const uid of [GA, GE, GV]) {
      assert.equal(await stateFor(uid), "open");
      assert.deepEqual((await f.recipes(uid, J)).data.recipes, [{ ...row(null), mine: false }]);
      const got = (await f.read(uid, RO)).data;
      assert.deepEqual([got.mine, got.revision, got.dietaryWithheld], [false, 1, true]);
      assert.equal(got.document.includes("coeliac"), false);
      const doc = JSON.parse(got.document);
      assert.deepEqual(doc, { ...JSON.parse(PIE), dietary: [{ from: "source", text: "Contains gluten" }] });
      // Still not public, not in the table they can query, and not theirs to pass on.
      assert.deepEqual((await f.attempt(uid, "SELECT id FROM recipes WHERE id=$1", [RO])).rows, []);
      if (uid !== GV) refused(assert, await f.link(uid, J, "other", { recipe: RO }), "42501", undefined, "target_unavailable");
    }
    // Leo and Lena are on list A of the group, not on the project; Xena on nothing.
    for (const uid of [LE, X]) { await closed(uid); refused(assert, await f.recipes(uid, J), "42501", NOT_ON_LIST, "forbidden"); }

    // The author decides to share their own notes too: the document is the bytes they wrote.
    await f.share(O, J, link, "with_dietary");
    assert.deepEqual((await f.read(GV, RO)).data, { recipeId: RO, revision: 1, mine: false, document: PIE, dietaryWithheld: false });
    await f.share(O, J, link, "none");
    for (const uid of [GA, GE, GV]) { await closed(uid); assert.equal(await stateFor(uid), "private"); }
    for (const args of [[J, link, "public"], [J, link, null], [null, link, "recipe"], [J, null, "recipe"]]) refused(assert, await f.share(O, ...args), "22023", INVALID, "invalid_request");
    for (const args of [[K, link, "recipe"], [J, id(999), "recipe"]]) refused(assert, await f.share(O, ...args), "42501", undefined, "forbidden");
  } finally { await f.db.close(); }
});

test("the share stands only while the link, the project and both people's places on it do", async () => {
  const f = await mealsFixture();
  try {
    // Gail's stew on Olive's project, linked twice.
    await f.save(GA, RG, recipeDoc("Stew"));
    const link = (await f.link(GA, J, "menu", { recipe: RG })).data.linkId, other = (await f.link(GA, J, "preparation", { recipe: RG })).data.linkId;
    await f.share(GA, J, link, "recipe");
    const opens = async uid => (await f.read(uid, RG)).ok;
    assert.equal(await opens(GE), true);
    await f.tx(async () => { // the reader is removed
      await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GE]);
      assert.deepEqual([await opens(GE), await opens(GV)], [false, true]);
    });
    await f.tx(async () => { // the author is removed, and can still take it back
      await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GA]);
      assert.deepEqual([await opens(GE), await opens(O), await opens(GA)], [false, false, true]);
      refused(assert, await f.share(GA, J, link, "recipe"), "42501", undefined, "forbidden");
      assert.equal((await f.share(GA, J, link, "none")).ok, true);
      assert.deepEqual((await f.stored(J)).map(l => l.recipe_share), [null, null]);
    });
    await f.tx(async () => { // the project is deleted, then put back
      await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [J]);
      assert.equal(await opens(GE), false);
      await f.db.query("UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [J]);
      assert.equal(await opens(GE), true);
    });
    await f.tx(async () => { // the project's owner unlinks it: both links, then none
      await f.unlink(O, J, link);
      assert.equal(await opens(GE), true);
      await f.unlink(O, J, other);
      assert.equal(await opens(GE), false);
      // Linked again, it is private again.
      await f.link(GA, J, "menu", { recipe: RG });
      assert.equal(await opens(GE), false);
    });
    await f.tx(async () => { // the project changes hands: the share is Gail's, and stays
      assert.equal((await f.call(O, "clearlist_transfer_ownership", { p_list: G, p_new_owner: GE })).ok, true);
      assert.deepEqual([await opens(GE), await opens(O), await opens(GV)], [true, true, true]);
    });
    await f.tx(async () => { // soft-deleted by its author
      await f.db.query("UPDATE recipes SET deleted_at = now() WHERE id=$1", [RG]);
      assert.deepEqual([await opens(GE), await opens(GA)], [false, false]);
      assert.deepEqual((await f.recipes(GE, J)).data.recipes, []);
    });
  } finally { await f.db.close(); }
});

test("a public recipe's structured document leaves out its author's own notes for everyone, and the table is closed", async () => {
  const f = await mealsFixture();
  try {
    await f.save(O, RP, recipeDoc("Soup"));
    const got = (await f.read(X, RP)).data;
    assert.deepEqual([got.dietaryWithheld, got.document.includes("coeliac")], [true, false]);
    for (const uid of [O, X, null]) {
      for (const sql of ["SELECT document FROM recipe_documents", "SELECT count(*) FROM recipe_documents", "DELETE FROM recipe_documents",
        `INSERT INTO recipe_documents(recipe_id,document) VALUES ('${RO}','{}')`, "UPDATE recipe_documents SET revision = 9"]) {
        refused(assert, await f.attempt(uid, sql), "42501", /permission denied for table recipe_documents/);
      }
    }
    const fns = (await f.db.query(`SELECT p.proname AS n, p.prosecdef AS d, p.proconfig[1] AS c, has_function_privilege('anon', p.oid, 'EXECUTE') AS anon,
      has_function_privilege('authenticated', p.oid, 'EXECUTE') AS auth FROM pg_proc p WHERE p.proname IN
      ('clearlist_save_recipe','clearlist_read_recipe','clearlist_share_recipe','clearlist_linked_recipes','clearlist_recipe_access') ORDER BY 1`)).rows;
    assert.deepEqual(fns.map(x => [x.n, x.d, x.c, x.anon, x.auth]), [["clearlist_linked_recipes", true, 'search_path=""', false, true],
      ["clearlist_read_recipe", true, 'search_path=""', false, true], ["clearlist_recipe_access", true, 'search_path=""', false, false],
      ["clearlist_save_recipe", true, 'search_path=""', false, true], ["clearlist_share_recipe", true, 'search_path=""', false, true]]);
  } finally { await f.db.close(); }
});

test("a link's share touches the project's row and nothing else is published", async () => {
  const f = await mealsFixture();
  try {
    await f.save(O, RO, PIE);
    const link = (await f.link(O, J, "menu", { recipe: RO })).data.linkId;
    const stamp = async () => (await f.row("grocery_lists", J, "updated_at::text AS u, last_modified_by AS by"));
    const tick = () => new Promise(done => setTimeout(done, 2)); // the test database's clock counts whole milliseconds
    const touched = async run => { await f.db.query("UPDATE grocery_lists SET last_modified_by = NULL WHERE id=$1", [J]); const a = await stamp(); await tick(); await run(); const b = await stamp(); return a.u !== b.u && b.by === O; };
    assert.equal(await touched(() => f.share(O, J, link, "recipe")), true);
    assert.equal(await touched(() => f.share(O, J, link, "recipe")), false); // nothing changed
    assert.equal(await touched(() => f.share(O, J, link, "none")), true);
    assert.deepEqual((await f.db.query("SELECT tablename FROM pg_publication_tables WHERE tablename ~ '^(recipe_documents|project_links|cooking_)'")).rows, []);
  } finally { await f.db.close(); }
});

test("meals on items: editors write them, viewers read them, sizes are bounded; an older app's rows and edits keep them", async () => {
  const f = await mealsFixture();
  try {
    const link = (await f.link(O, J, "menu", { recipe: RO })).data.linkId, meal = id(611);
    const shopping = JSON.stringify({ amount: "400", key: "pasta|g", link: id(620), name: "Pasta", unit: "g" });
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(id,list_id,user_id,name,meal,meal_shopping) VALUES ($1,$2,$3,'Pie',$4,$5)", [meal, J, GE, MEAL(link), shopping])).ok, true);
    const stored = () => f.row("list_items", meal, "name, meal, meal_shopping");
    assert.deepEqual((await f.attempt(GV, "SELECT meal FROM list_items WHERE id=$1", [meal])).rows, [{ meal: MEAL(link) }]);
    assert.deepEqual((await f.attempt(GV, "UPDATE list_items SET meal = NULL WHERE id=$1 RETURNING id", [meal])).rows, []);
    assert.deepEqual((await f.attempt(X, "SELECT meal FROM list_items WHERE id=$1", [meal])).rows, []);
    for (const [column, limit] of [["meal", 1000], ["meal_shopping", 10000]]) {
      refused(assert, await f.attempt(GE, `UPDATE list_items SET ${column} = repeat('x', $2) WHERE id=$1`, [meal, limit + 1]), "23514");
      refused(assert, await f.attempt(GE, `UPDATE list_items SET ${column} = '' WHERE id=$1`, [meal]), "23514");
    }
    // A released app: its PATCH, its tick, and its full-row upsert (merge-duplicates) of the columns it knows.
    await f.attempt(GA, "UPDATE list_items SET name='Leek pie', is_checked=true, checked_by='Gail' WHERE id=$1", [meal]);
    const OLD = ["id", "list_id", "user_id", "name", "emoji", "quantity", "unit", "category", "is_checked", "sort_order", "notes", "price", "recipe_source",
      "checked_by", "checked_at", "source", "added_by"];
    const row = await f.row("list_items", meal, OLD.join(", "));
    row.user_id = GA;
    const up = await f.attempt(GA, `INSERT INTO list_items(${OLD.join(",")}) VALUES (${OLD.map((_, i) => `$${i + 1}`).join(",")})
      ON CONFLICT (id) DO UPDATE SET ${OLD.slice(3).map(c => `${c} = EXCLUDED.${c}`).join(", ")}`, Object.values(row));
    assert.equal(up.ok, true, up.message);
    assert.deepEqual(await stored(), { name: "Leek pie", meal: MEAL(link), meal_shopping: shopping });
    // Removed and restored from the history, it is the same meal; after 30 days the scrub empties it.
    await f.attempt(GE, "UPDATE list_items SET deleted_at = now() WHERE id=$1", [meal]);
    assert.equal((await f.call(GA, "clearlist_restore_items", { p_list: J, p_items: [meal] })).ok, true);
    assert.equal((await stored()).meal, MEAL(link));
    await f.db.query("UPDATE list_items SET deleted_at = now() - interval '31 days', removed_at = now() - interval '31 days' WHERE id=$1", [meal]);
    await f.service("SELECT public.clearlist_purge_item_history()");
    assert.deepEqual(await stored(), { name: "", meal: null, meal_shopping: null });
  } finally { await f.db.close(); }
});

test("a server without the migration: a released app's rows, and a row with no meal, are the same request as before", async () => {
  const f = await mealsFixture({ skip: [MEALS, COOKING] });
  try {
    assert.equal((await f.attempt(GE, "INSERT INTO list_items(id,list_id,user_id,name) VALUES ($1,$2,$3,'Pie')", [id(612), J, GE])).ok, true);
    // Only a row that names the column is refused: PostgREST answers PGRST204, Postgres 42703.
    refused(assert, await f.attempt(GE, "UPDATE list_items SET meal='x' WHERE id=$1", [id(612)]), "42703");
  } finally { await f.db.close(); }
});

test("account deletion and export: the recipes, documents and shares go with their author; the meals stay, by name", async () => {
  const f = await mealsFixture();
  try {
    await f.save(O, RO, PIE);
    await f.save(GA, RG, recipeDoc("Stew"));
    const link = (await f.link(O, J, "menu", { recipe: RO })).data.linkId, stew = (await f.link(GA, J, "menu", { recipe: RG })).data.linkId;
    await f.share(O, J, link, "with_dietary");
    await f.share(GA, J, stew, "recipe");
    await f.attempt(GE, "INSERT INTO list_items(id,list_id,user_id,name,meal) VALUES ($1,$2,$3,'Pie',$4)", [id(613), J, GE, MEAL(link)]);
    const exported = async uid => (await f.call(uid, "clearlist_account_export", {})).data.sections;
    const olive = await exported(O);
    assert.deepEqual(olive.recipe_documents.map(d => [d.recipe_id, d.document]), [[RO, PIE]]);
    assert.deepEqual(olive.project_links.map(l => [l.id, l.recipe_share]).sort(), [[link, "with_dietary"], [stew, undefined]].sort());
    assert.equal((await exported(GE)).recipe_documents, undefined);
    assert.equal((await exported(GE)).items.find(i => i.id === id(613)).meal, MEAL(link));
    await f.deleteAccount(O);
    assert.deepEqual((await f.db.query("SELECT recipe_id FROM recipe_documents")).rows, [{ recipe_id: RG }]);
    assert.deepEqual((await f.recipes(GE, J)).data.recipes.map(r => r.linkId), [stew]);
    assert.equal((await f.row("list_items", id(613), "name")).name, "Pie");
    refused(assert, await f.read(GE, RO), "42501", CANT_OPEN, "target_unavailable");
  } finally { await f.db.close(); }
});

test("upgrade: today's rows are untouched, a second run changes nothing, and the result is the schema built from nothing", async () => {
  // Later files are left out on both sides: they are applied after these two, never before.
  const LATER = ["20261228100000", "20270101100000"], f = await mealsFixture({ skip: [MEALS, COOKING, ...LATER] });
  try {
    await f.link(O, J, "menu", { recipe: RO });
    await f.link(GE, J, "shopping", { list: A });
    const TABLES = ["grocery_lists", "list_items", "list_shares", "recipes", "project_links", "bills", "trip_admins", "list_activity"];
    const all = async () => { const out = {}; for (const t of TABLES) out[t] = (await f.db.query(`SELECT to_jsonb(x) AS r FROM ${t} x ORDER BY to_jsonb(x)::text`)).rows.map(x => x.r); return out; };
    const plain = rows => Object.fromEntries(TABLES.map(t => [t, rows[t].map(({ meal, meal_shopping, recipe_share, ...r }) => JSON.stringify(r)).sort()]));
    const links = (await f.links(GE, J)).data, before = await all();
    const run = async () => { for (const v of [MEALS, COOKING]) await f.db.exec(sqlForPglite(patch(v))); };
    await run();
    const after = await all();
    assert.deepEqual(plain(after), plain(before));
    assert.equal(after.list_items.every(i => i.meal === null && i.meal_shopping === null) && after.project_links.every(l => l.recipe_share === null), true);
    assert.deepEqual((await f.links(GE, J)).data, links);
    await run();
    assert.deepEqual(await all(), after);
    const shape = async db => (await db.query(`SELECT 'c' AS k, table_name || '.' || column_name || ' ' || data_type || ' ' || is_nullable AS v FROM information_schema.columns
        WHERE table_schema='public' AND table_name IN ('list_items','project_links','recipe_documents','cooking_sessions','cooking_cooks','cooking_events')
      UNION ALL SELECT 'k', conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid::regclass::text ~ '^(list_items|project_links|recipe_documents|cooking_)'
      UNION ALL SELECT 'i', indexdef FROM pg_indexes WHERE tablename ~ '^(recipe_documents|cooking_|project_links)'
      UNION ALL SELECT 't', tgname || pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid = 'public.project_links'::regclass AND NOT tgisinternal
      UNION ALL SELECT 'j', jobname || schedule || command FROM cron.job
      UNION ALL SELECT 'f', proname || ' ' || md5(pg_get_functiondef(oid)) || ' ' || COALESCE(proacl::text,'') FROM pg_proc
        WHERE proname IN ('clearlist_account_export','clearlist_scrub_items','clearlist_project_links') OR proname ~ '(recipe|cook)' ORDER BY 1, 2`)).rows;
    const fresh = await baseDb({ skip: LATER });
    try { assert.deepEqual(await shape(f.db), await shape(fresh.db)); } finally { await fresh.db.close(); }
  } finally { await f.db.close(); }
});

test("no Edge function reads a recipe document, a cooking session or a meal: none can reach a log, an alert or a model", async () => {
  const root = new URL("../functions/", import.meta.url);
  const files = (await readdir(root, { recursive: true })).filter(n => /\.(ts|mjs|js)$/.test(n));
  assert.ok(files.length > 50);
  for (const name of files) {
    const text = await readFile(new URL(name, root), "utf8");
    assert.equal(/recipe_documents|clearlist_read_recipe|cooking_(sessions|events|cooks)|clearlist_cook_|meal_shopping/.test(text), false, name);
  }
});

test("a personal list's meal says nothing outside its owner", async () => {
  const f = await mealsFixture();
  try {
    await f.attempt(O, "INSERT INTO list_items(id,list_id,user_id,name,meal) VALUES ($1,$2,$3,'Pie','{}')", [id(614), Q, O]);
    for (const uid of [GA, GE, X]) assert.deepEqual((await f.attempt(uid, "SELECT meal FROM list_items WHERE id=$1", [id(614)])).rows, []);
  } finally { await f.db.close(); }
});
