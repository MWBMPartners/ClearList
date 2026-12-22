// The projects world (20261223100000_projects; docs/clearlist-v2/ARCHITECTURE.md A5), on the groups world
// (groups-fixture.mjs). Not a test file itself.
//
// Olive owns two projects: J ("Dinner"), in the group G, so Gail (group admin) and Gene edit it, Gwen and Bea view it and
// Leo and Lena, who are on list A alone, are not on it; and K ("Move house"), outside any group, shared with Gene
// (editor) and Leo (viewer). Recipes: Olive's private "Pie" (RO), her public "Soup" (RP) and Gail's private "Stew" (RG).
import { GE, G, GA, groupsFixture, id, LE, O } from "./groups-fixture.mjs";

export * from "./groups-fixture.mjs";
export const PROJECTS = "20261223100000";
export const J = id(501), K = id(502), RO = id(511), RP = id(512), RG = id(513), t1 = id(521), t2 = id(522);
export const READ_ONLY = "You can only view this list";
export const CANT_LINK = "You can't link that";

/** The world above; with [skip] naming PROJECTS, the same rows on the schema before it. */
export async function projectsFixture({ skip = [] } = {}) {
  const f = await groupsFixture({ skip });
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,emoji,layout,group_id) VALUES ('${J}','${O}','Dinner','🍽️','project','${G}');
    INSERT INTO grocery_lists(id,user_id,name,emoji,layout) VALUES ('${K}','${O}','Move house','📦','project');
    INSERT INTO list_shares(list_id,user_id,role,display_name,joined_at) VALUES
      ('${K}','${O}','owner','Olive','2026-01-01T00:00:00Z'),('${K}','${GE}','editor','Gene','2026-01-02T00:00:00Z'),
      ('${K}','${LE}','viewer','Leo','2026-01-03T00:00:00Z');
    INSERT INTO list_items(id,list_id,user_id,name,added_by) VALUES ('${t1}','${J}','${O}','Book a table','Olive'),('${t2}','${K}','${GE}','Hire a van','Gene');
    INSERT INTO recipes(id,author_id,title,emoji,is_public) VALUES
      ('${RO}','${O}','Pie','🥧',false),('${RP}','${O}','Soup','🍲',true),('${RG}','${GA}','Stew','🥘',false);`);
  const links = (uid, project) => f.call(uid, "clearlist_project_links", { p_project: project });
  /** Links [target] ({list} or {recipe}) to [project] as [uid]. */
  const link = (uid, project, role, { list = null, recipe = null }) =>
    f.call(uid, "clearlist_project_add_link", { p_project: project, p_role: role, p_list: list, p_recipe: recipe });
  const unlink = (uid, project, linkID) => f.call(uid, "clearlist_project_remove_link", { p_project: project, p_link: linkID });
  /** The stored links of [project] (superuser), oldest first. */
  const stored = async project => (await f.db.query("SELECT * FROM project_links WHERE project_id=$1 ORDER BY created_at, id", [project])).rows;
  return { ...f, links, link, unlink, stored };
}
