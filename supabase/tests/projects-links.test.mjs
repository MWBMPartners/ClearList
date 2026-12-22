import assert from "node:assert/strict";
import test from "node:test";
import {
  A, B, B2, BILL, CANT_LINK, D, G, GA, GE, GV, id, INVALID, J, K, LE, LV, M, NOT_ON_LIST, O, P, projectsFixture, Q, R, READ_ONLY,
  refused, RG, RO, RP, S, X,
} from "./projects-fixture.mjs";

// Links of a project (20261223100000_projects; docs/clearlist-v2/ARCHITECTURE.md A5; android/docs/API_CONTRACT.md §14):
// who may make, read and remove one, what a reader without the target learns, and what happens when the target or the
// person's access goes away.

/** What a reader who can't open the target gets: that a link exists, and as what. Nothing else. */
const hidden = (linkID, role) => ({ id: linkID, role, state: "private", kind: null, targetId: null, name: null, emoji: null, archived: null });

test("who may link, read and unlink: owner, admin and editor write; a viewer reads; an outsider, a removed member, a leaving account and anon get nothing", async () => {
  const f = await projectsFixture();
  try {
    for (const [project, writers, viewers, outsiders] of [[J, [O, GA, GE], [GV, B2], [LE, LV, X]], [K, [O, GE], [LE], [GA, GV, X]]]) {
      for (const uid of writers) {
        await f.tx(async () => {
          const added = await f.link(uid, project, "shopping", { list: uid === GA ? A : P });
          assert.equal(added.ok, true, JSON.stringify(added));
          assert.equal(added.data.added, true);
          assert.deepEqual((await f.stored(project)).map(l => [l.id, l.role, l.created_by]), [[added.data.linkId, "shopping", uid]]);
          assert.equal((await f.links(uid, project)).data.canEdit, true);
          assert.deepEqual((await f.unlink(uid, project, added.data.linkId)).data, { projectId: project, linkId: added.data.linkId, removed: true });
          assert.deepEqual(await f.stored(project), []);
        });
      }
      const linkID = (await f.link(O, project, "shopping", { list: A })).data.linkId;
      for (const uid of viewers) {
        const read = await f.links(uid, project);
        assert.deepEqual([read.data.projectId, read.data.canEdit, read.data.links.length], [project, false, 1]);
        refused(assert, await f.link(uid, project, "menu", { list: A }), "42501", READ_ONLY, "read_only");
        refused(assert, await f.unlink(uid, project, linkID), "42501", READ_ONLY, "read_only");
      }
      for (const uid of outsiders) {
        for (const r of [await f.links(uid, project), await f.link(uid, project, "menu", { list: A }), await f.unlink(uid, project, linkID)]) {
          refused(assert, r, "42501", NOT_ON_LIST, "forbidden");
        }
      }
      // An account being deleted, although Dora is an editor of the group.
      for (const r of [await f.links(D, project), await f.link(D, project, "menu", { list: A }), await f.unlink(D, project, linkID)]) {
        refused(assert, r, "42501", NOT_ON_LIST, "account_unavailable");
      }
      for (const r of [await f.links(null, project), await f.link(null, project, "menu", { list: A }), await f.unlink(null, project, linkID)]) {
        refused(assert, r, "42501", /permission denied for function/);
      }
      assert.deepEqual((await f.stored(project)).map(l => l.id), [linkID]);
    }
  } finally { await f.db.close(); }
});

test("the table is closed: no client reads or writes a row, and the RPCs are for signed-in people only", async () => {
  const f = await projectsFixture();
  try {
    await f.link(O, J, "shopping", { list: Q });
    for (const uid of [O, GE, null]) {
      for (const sql of ["SELECT target_list_id FROM project_links", "SELECT count(*) FROM project_links", "DELETE FROM project_links",
        "UPDATE project_links SET role = 'menu'", `INSERT INTO project_links(project_id,role,target_list_id) VALUES ('${J}','menu','${Q}')`]) {
        refused(assert, await f.attempt(uid, sql), "42501", /permission denied for table project_links/);
      }
    }
    const meta = (await f.db.query(`SELECT relrowsecurity AS rls,
      (SELECT array_agg(polname || ':' || polpermissive ORDER BY polname) FROM pg_policy WHERE polrelid = c.oid) AS policies,
      ARRAY(SELECT r FROM unnest(ARRAY['anon','authenticated','service_role']) r WHERE has_table_privilege(r, c.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE')) AS grants
      FROM pg_class c WHERE oid = 'public.project_links'::regclass`)).rows[0];
    assert.deepEqual(meta, { rls: true, policies: ["clearlist: active account:false"], grants: ["service_role"] });
    const fns = (await f.db.query(`SELECT p.proname, p.prosecdef, p.proconfig, has_function_privilege('anon', p.oid, 'EXECUTE') AS anon,
      has_function_privilege('authenticated', p.oid, 'EXECUTE') AS auth, has_function_privilege('service_role', p.oid, 'EXECUTE') AS service
      FROM pg_proc p WHERE p.proname LIKE 'clearlist_project%' OR p.proname = 'project_links_touch' ORDER BY 1`)).rows;
    assert.deepEqual(fns.map(x => [x.proname, x.prosecdef, x.proconfig.join(), x.anon, x.auth]), [
      ["clearlist_project_add_link", true, 'search_path=""', false, true], ["clearlist_project_links", true, 'search_path=""', false, true],
      ["clearlist_project_remove_link", true, 'search_path=""', false, true], ["project_links_touch", true, 'search_path=""', false, false]]);
    assert.equal(fns.filter(x => x.proname.startsWith("clearlist_")).every(x => !x.service), true);
  } finally { await f.db.close(); }
});

test("a link gives no access and says nothing about a target the reader can't open", async () => {
  const f = await projectsFixture();
  try {
    // From the group's project to lists outside it: Olive's personal list, her shared one, her trip and stop, and her recipes.
    const ids = {};
    for (const [key, role, target] of [["q", "other", { list: Q }], ["p", "shopping", { list: P }], ["r", "itinerary", { list: R }], ["s", "itinerary", { list: S }],
      ["ro", "menu", { recipe: RO }], ["rp", "menu", { recipe: RP }]]) ids[key] = (await f.link(O, J, role, target)).data.linkId;
    const open = (linkID, role, kind, targetId, name, emoji, archived = false) => ({ id: linkID, role, state: "open", kind, targetId, name, emoji, archived });
    const all = {
      q: open(ids.q, "other", "list", Q, "Mine", "📝"), p: open(ids.p, "shopping", "list", P, "Party", "🎉"), r: open(ids.r, "itinerary", "trip", R, "Italy", "🧳"),
      s: open(ids.s, "itinerary", "trip", S, "Rome", (await f.row("grocery_lists", S)).emoji), ro: open(ids.ro, "menu", "recipe", RO, "Pie", "🥧"), rp: open(ids.rp, "menu", "recipe", RP, "Soup", "🍲"),
    };
    const roleOf = { q: "other", p: "shopping", r: "itinerary", s: "itinerary", ro: "menu", rp: "menu" };
    for (const [uid, sees] of [[O, ["q", "p", "r", "s", "ro", "rp"]], [GE, ["p", "r", "s", "rp"]], [GA, ["r", "s", "rp"]], [GV, ["rp"]]]) {
      const reply = (await f.links(uid, J)).data;
      const byID = Object.fromEntries(reply.links.map(l => [l.id, l]));
      for (const key of Object.keys(ids)) assert.deepEqual(byID[ids[key]], sees.includes(key) ? all[key] : hidden(ids[key], roleOf[key]), `${uid} ${key}`);
      // Nothing of a hidden target anywhere in the reply, and no new access.
      for (const [key, list] of [["q", Q], ["p", P], ["r", R]]) {
        if (sees.includes(key)) continue;
        const text = JSON.stringify(reply);
        assert.equal(text.includes(list) || text.includes(all[key].name), false, `${uid} ${key}`);
        assert.deepEqual((await f.attempt(uid, "SELECT id FROM grocery_lists WHERE id=$1", [list])).rows, []);
        assert.deepEqual((await f.attempt(uid, "SELECT id FROM list_items WHERE list_id=$1", [list])).rows, []);
      }
    }
    assert.deepEqual((await f.attempt(GE, "SELECT id FROM recipes WHERE id=$1", [RO])).rows, []);
    // The other way round: reading the target says nothing of the project. Leo is on P, not on J.
    refused(assert, await f.links(LE, J), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("linking needs the target open to the caller: unreadable, deleted and invented ids get one answer; groups and projects aren't linkable", async () => {
  const f = await projectsFixture();
  try {
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [B]);
    await f.db.exec(`INSERT INTO recipes(id,author_id,title,is_public,deleted_at) VALUES ('${id(519)}','${O}','Gone',true,now())`);
    for (const target of [{ list: Q }, { list: M }, { list: B }, { list: id(999) }, { recipe: RO }, { recipe: RG }, { recipe: id(519) }, { recipe: id(999) }]) {
      refused(assert, await f.link(GE, J, "other", target), "42501", CANT_LINK, "target_unavailable");
    }
    // Owning the project is no way to a member's list either.
    refused(assert, await f.link(O, J, "other", { list: M }), "42501", CANT_LINK, "target_unavailable");
    refused(assert, await f.link(O, J, "other", { recipe: RG }), "42501", CANT_LINK, "target_unavailable");
    // A viewer of the target may link it: they can open it. Leo views P.
    await f.tx(async () => {
      await f.db.query("UPDATE list_shares SET role='editor' WHERE list_id=$1 AND user_id=$2", [K, LE]);
      assert.equal((await f.link(LE, K, "other", { list: P })).data.added, true);
    });
    for (const list of [G, K, J]) refused(assert, await f.link(O, J, "other", { list }), "23514", /^clearlist_project: /, "not_linkable");
    refused(assert, await f.link(O, P, "other", { list: A }), "23514", /^clearlist_project: /, "not_a_project");
    refused(assert, await f.link(O, R, "other", { list: A }), "23514", /^clearlist_project: /, "not_a_project");
    for (const [project, role, target] of [[J, "chores", { list: A }], [J, null, { list: A }], [J, "menu", {}], [J, "menu", { list: A, recipe: RP }], [null, "menu", { list: A }]]) {
      refused(assert, await f.link(O, project, role, target), "22023", INVALID, "invalid_request");
    }
    refused(assert, await f.links(O, null), "22023", INVALID, "invalid_request");
    refused(assert, await f.unlink(O, J, null), "22023", INVALID, "invalid_request");
    assert.deepEqual(await f.stored(J), []);
  } finally { await f.db.close(); }
});

test("a target that is unshared, archived, deleted, restored, moved or gone for good", async () => {
  const f = await projectsFixture();
  try {
    const linkID = (await f.link(GE, J, "shopping", { list: P })).data.linkId;
    const seen = async uid => { const l = (await f.links(uid, J)).data.links.find(x => x.id === linkID); return l && [l.state, l.kind, l.targetId, l.name, l.archived]; };
    assert.deepEqual(await seen(GE), ["open", "list", P, "Party", false]);
    // Gene is taken off P: the link stays for Olive and tells Gene, who made it, no more than anyone else.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [P, GE]);
    assert.deepEqual(await seen(GE), ["private", null, null, null, null]);
    assert.deepEqual(await seen(O), ["open", "list", P, "Party", false]);
    // It is current, not a copy: a rename and an archive show.
    await f.attempt(O, "UPDATE grocery_lists SET name='Birthday', is_archived=true WHERE id=$1", [P]);
    assert.deepEqual(await seen(O), ["open", "list", P, "Birthday", true]);
    // In the bin: whoever could open it learns it's gone, without its name; nobody else learns even that.
    await f.attempt(O, "UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [P]);
    assert.deepEqual(await seen(O), ["gone", "list", P, null, null]);
    assert.deepEqual(await seen(GE), ["private", null, null, null, null]);
    await f.db.query("UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [P]);
    assert.deepEqual(await seen(O), ["open", "list", P, "Birthday", true]);
    // Moved into the group: everyone on the project can open it now, through the group.
    assert.equal((await f.call(O, "clearlist_group_add_list", { p_group: G, p_list: P })).ok, true);
    for (const uid of [GE, GV]) assert.deepEqual(await seen(uid), ["open", "list", P, "Birthday", true]);
    // And out again.
    assert.equal((await f.call(O, "clearlist_group_remove_list", { p_list: P })).ok, true);
    assert.deepEqual(await seen(GV), ["private", null, null, null, null]);
    // Removed for good: the link goes with it. The same for a recipe.
    const recipe = (await f.link(O, J, "menu", { recipe: RO })).data.linkId;
    await f.db.query("DELETE FROM grocery_lists WHERE id=$1", [P]);
    assert.deepEqual((await f.stored(J)).map(l => l.id), [recipe]);
    await f.attempt(O, "UPDATE recipes SET deleted_at = now() WHERE id=$1", [RO]);
    assert.deepEqual((await f.links(O, J)).data.links.map(l => [l.state, l.kind, l.name]), [["gone", "recipe", null]]);
    assert.deepEqual((await f.links(GE, J)).data.links, [hidden(recipe, "menu")]);
    await f.db.query("DELETE FROM recipes WHERE id=$1", [RO]);
    assert.deepEqual(await f.stored(J), []);
  } finally { await f.db.close(); }
});

test("a public recipe made private closes to everyone but its author", async () => {
  const f = await projectsFixture();
  try {
    const linkID = (await f.link(GE, J, "menu", { recipe: RP })).data.linkId;
    await f.attempt(O, "UPDATE recipes SET is_public = false WHERE id=$1", [RP]);
    assert.deepEqual((await f.links(GE, J)).data.links, [hidden(linkID, "menu")]);
    assert.equal((await f.links(O, J)).data.links[0].name, "Soup");
  } finally { await f.db.close(); }
});

test("writes queued before a removal, a demotion or a deletion are refused when they arrive", async () => {
  const f = await projectsFixture();
  try {
    const mine = (await f.link(GE, K, "shopping", { list: P })).data.linkId;
    const queued = async (code, message, hint) => {
      for (const r of [await f.link(GE, K, "menu", { list: P }), await f.unlink(GE, K, mine)]) refused(assert, r, code, message, hint);
      assert.deepEqual((await f.stored(K)).map(l => l.id), [mine]);
    };
    await f.tx(async () => {
      await f.db.query("UPDATE list_shares SET role='viewer' WHERE list_id=$1 AND user_id=$2", [K, GE]);
      await queued("42501", READ_ONLY, "read_only");
    });
    await f.tx(async () => {
      assert.equal((await f.attempt(O, "DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2 RETURNING 1", [K, GE])).rows.length, 1);
      await queued("42501", NOT_ON_LIST, "forbidden");
      refused(assert, await f.links(GE, K), "42501", NOT_ON_LIST, "forbidden");
      // The queue's list writes meet the ordinary rules: no row, no error, nothing written.
      assert.deepEqual(await f.attempt(GE, "UPDATE grocery_lists SET project_type='trip', project_budget_minor=1, project_budget_currency='EUR' WHERE id=$1 RETURNING id", [K]), { ok: true, rows: [] });
      assert.equal((await f.row("grocery_lists", K)).project_type, null);
    });
    await f.tx(async () => {
      await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [K]);
      await queued("42501", NOT_ON_LIST, "forbidden");
      refused(assert, await f.links(O, K), "42501", NOT_ON_LIST, "forbidden");
    });
    // Off the group: the project in it is closed too, without a row of its own to remove.
    await f.db.query("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [G, GE]);
    refused(assert, await f.link(GE, J, "menu", { list: P }), "42501", NOT_ON_LIST, "forbidden");
  } finally { await f.db.close(); }
});

test("two people at once: the same link is one row, another role is another row, a second removal is a no-op", async () => {
  const f = await projectsFixture();
  try {
    // PGlite has one connection, so the calls run one after the other: this proves the stored outcome, not the lock's timing.
    const [one, two] = [await f.link(GE, J, "shopping", { list: A }), await f.link(GA, J, "shopping", { list: A })];
    assert.deepEqual([one.data.added, two.data.added, two.data.linkId === one.data.linkId], [true, false, true]);
    assert.deepEqual((await f.stored(J)).map(l => l.created_by), [GE]);
    const expenses = await f.link(GA, J, "expenses", { list: A });
    assert.equal(expenses.data.added, true);
    assert.equal((await f.link(GE, J, "menu", { recipe: RP })).data.added, true);
    assert.equal((await f.link(GA, J, "menu", { recipe: RP })).data.added, false);
    // One removes while the other adds a different one: both hold.
    assert.equal((await f.unlink(GA, J, one.data.linkId)).data.removed, true);
    assert.equal((await f.unlink(GE, J, one.data.linkId)).data.removed, false);
    assert.equal((await f.stored(J)).length, 2);
    // A link of another project is not this one's to remove.
    const other = (await f.link(O, K, "shopping", { list: A })).data.linkId;
    assert.equal((await f.unlink(GA, J, other)).data.removed, false);
    assert.equal((await f.stored(K)).length, 1);
    // The unique indexes back the check (two inserts that raced past it).
    await assert.rejects(f.db.query("INSERT INTO project_links(project_id,role,target_list_id) VALUES ($1,'expenses',$2)", [J, A]), { code: "23505" });
    await assert.rejects(f.db.query("INSERT INTO project_links(project_id,role,target_recipe_id) VALUES ($1,'menu',$2)", [J, RP]), { code: "23505" });
  } finally { await f.db.close(); }
});

test("an editor may remove a link whose target is private to someone else; the target is untouched", async () => {
  const f = await projectsFixture();
  try {
    const linkID = (await f.link(O, J, "other", { list: Q })).data.linkId;
    const before = await f.row("grocery_lists", Q);
    assert.equal((await f.unlink(GE, J, linkID)).data.removed, true);
    assert.deepEqual(await f.row("grocery_lists", Q), before);
    // But not put it back.
    refused(assert, await f.link(GE, J, "other", { list: Q }), "42501", CANT_LINK, "target_unavailable");
  } finally { await f.db.close(); }
});

test("a project holds 50 links; an existing one still answers", async () => {
  const f = await projectsFixture();
  try {
    await f.db.query(`WITH l AS (INSERT INTO grocery_lists(user_id,name) SELECT $1,'L' || n FROM generate_series(1,49) n RETURNING id)
      INSERT INTO project_links(project_id,role,target_list_id) SELECT $2,'other',id FROM l`, [O, J]);
    assert.equal((await f.link(O, J, "shopping", { list: A })).data.added, true);
    refused(assert, await f.link(O, J, "menu", { list: A }), "23514", /^clearlist_project: .*50/, "too_many");
    assert.equal((await f.link(O, J, "shopping", { list: A })).data.added, false);
    assert.equal((await f.links(O, J)).data.links.length, 50);
  } finally { await f.db.close(); }
});

test("a link made or removed touches the project's row once, stamped with who did it, and never the target's", async () => {
  const f = await projectsFixture();
  try {
    // As the publication carries it: every column of the new row (groups-realtime.test.mjs has the channel's side).
    await f.db.exec(`CREATE TABLE heard(seq bigserial, list uuid, by_user uuid, at timestamptz);
      CREATE FUNCTION hear() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS $$ BEGIN
        INSERT INTO public.heard(list, by_user, at) VALUES (NEW.id, NEW.last_modified_by, NEW.updated_at); RETURN NULL; END $$;
      CREATE TRIGGER zz_hear AFTER UPDATE ON grocery_lists FOR EACH ROW EXECUTE FUNCTION hear();`);
    const heard = async () => { const r = (await f.db.query("SELECT list, by_user FROM heard ORDER BY seq")).rows; await f.db.exec("TRUNCATE heard"); return r.map(x => [x.list, x.by_user]); };
    const linkID = (await f.link(GE, J, "shopping", { list: P })).data.linkId;
    assert.deepEqual(await heard(), [[J, GE]]);
    await f.link(GA, J, "expenses", { list: A });
    await heard();
    await f.link(GE, J, "shopping", { list: P });
    assert.deepEqual(await heard(), [], "nothing changed, nothing sent");
    await f.unlink(GA, J, linkID);
    assert.deepEqual(await heard(), [[J, GA]]);
    // A target removed for good (the backup prune, an account's end): the project hears that its link went.
    await f.db.query("DELETE FROM bills WHERE id=$1", [BILL]);
    await heard();
    await f.db.query("DELETE FROM grocery_lists WHERE id=$1", [A]);
    assert.deepEqual((await heard()).filter(([list]) => list === J), [[J, null]]);
    // A project removed for good takes its links with it, and a deleted one isn't touched.
    await f.link(O, K, "other", { list: Q });
    await f.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [K]);
    await heard();
    await f.db.query("DELETE FROM project_links WHERE project_id=$1", [K]);
    assert.deepEqual(await heard(), []);
    // project_links itself is in no publication: its rows would carry private targets' ids.
    assert.doesNotMatch((await import("node:fs")).readFileSync(new URL("../migrations/20261223100000_projects.sql", import.meta.url), "utf8"), /ADD TABLE/i);
  } finally { await f.db.close(); }
});

test("someone outside the project who deletes their own linked recipe leaves no trace of who they are on it", async () => {
  const f = await projectsFixture();
  try {
    const stamp = async () => (await f.row("grocery_lists", J, "last_modified_by")).last_modified_by;
    const [theirs, gails] = [id(601), id(602)];
    await f.db.exec(`INSERT INTO recipes(id,author_id,title,is_public) VALUES ('${theirs}','${X}','Stranger soup',true),('${gails}','${GA}','Gail pie',true)`);
    await f.link(O, J, "menu", { recipe: theirs });
    await f.link(O, J, "menu", { recipe: gails });
    assert.equal(await stamp(), O);
    assert.equal((await f.attempt(X, `DELETE FROM recipes WHERE id='${theirs}' RETURNING id`)).rows.length, 1);
    assert.equal((await f.stored(J)).length, 1, "the link went with the recipe");
    assert.equal(await stamp(), null);
    // A member of the project who does the same is named, as for any change of theirs.
    assert.equal((await f.attempt(GA, `DELETE FROM recipes WHERE id='${gails}' RETURNING id`)).rows.length, 1);
    assert.equal(await stamp(), GA);
  } finally { await f.db.close(); }
});

test("a new link locks its target before the project, the order deleting the target takes them in, so neither waits for the other", async () => {
  const f = await projectsFixture();
  try {
    // PGlite has one connection, so the order is read from the function; the race itself was run on a real server (SECURITY_PRIVACY.md).
    const src = (await f.db.query("SELECT prosrc FROM pg_proc WHERE proname = 'clearlist_project_add_link'")).rows[0].prosrc;
    const at = ["l.id = p_list FOR KEY SHARE", "r.id = p_recipe FOR KEY SHARE", "FOR NO KEY UPDATE"].map(x => src.indexOf(x));
    assert.ok(at[0] > 0 && at[0] < at[1] && at[1] < at[2], String(at));
    assert.ok(src.indexOf("HINT = 'forbidden'") < at[0], "someone who isn't on the project locks nothing");
  } finally { await f.db.close(); }
});
