// The "existing lists" world of trips-rls.test.mjs (20261107150000): lists as they exist before any app makes a
// tree or a group, and everything each actor can read, update, delete and insert through the real policies.
// groups-rls.test.mjs re-runs it for 20261219100000 and 20261219100100. Not a test file itself.
import { editor, id, other, owner, pending, stranger, tripFixture, viewer } from "./trips-fixture.mjs";

// Lists as they exist before any app makes a tree: shared with editors and
// viewers, personal, another owner's shared with Olive as a viewer, a list
// with only its owner's row left, a deleted shared list, a viewer's own list,
// and a list where a member was promoted to the 'owner' role.
export const L = n => id(100 + n), I = n => id(200 + n), A = n => id(300 + n);
export const LISTS = [1, 2, 3, 4, 5, 6, 7].map(L);
export const ACTORS = [["owner", owner], ["editor", editor], ["viewer", viewer], ["stranger", stranger], ["other", other], ["pending", pending],
  ["anon", null, "anon"], ["service", null, "service_role"]];

export async function existingLists({ skip = [] } = {}) {
  const f = await tripFixture({ skip, trip: false });   // no tree yet: only existing-style lists
  await f.db.exec(`INSERT INTO grocery_lists(id,user_id,name,deleted_at) VALUES
      ('${L(1)}','${owner}','Shared',NULL),('${L(2)}','${owner}','Personal',NULL),('${L(3)}','${other}','Xavi''s',NULL),
      ('${L(4)}','${owner}','Owner row only',NULL),('${L(5)}','${owner}','Deleted','2026-11-01T00:00:00Z'),
      ('${L(6)}','${viewer}','Vera''s',NULL),('${L(7)}','${editor}','Two owners',NULL);
    INSERT INTO list_shares(list_id,user_id,role) VALUES
      ('${L(1)}','${owner}','owner'),('${L(1)}','${editor}','editor'),('${L(1)}','${viewer}','viewer'),('${L(1)}','${pending}','editor'),
      ('${L(3)}','${other}','owner'),('${L(3)}','${owner}','viewer'),('${L(3)}','${editor}','editor'),
      ('${L(4)}','${owner}','owner'),('${L(5)}','${owner}','owner'),('${L(5)}','${editor}','editor'),
      ('${L(7)}','${editor}','owner'),('${L(7)}','${other}','owner'),('${L(7)}','${viewer}','viewer');
    INSERT INTO list_items(id,list_id,user_id,name,assignee_id,deleted_at) VALUES
      ('${I(11)}','${L(1)}','${owner}','Milk',NULL,NULL),('${I(12)}','${L(1)}','${editor}','Eggs','${viewer}',NULL),
      ('${I(13)}','${L(1)}','${editor}','Gone',NULL,now()),('${I(21)}','${L(2)}','${owner}','Mine',NULL,NULL),
      ('${I(31)}','${L(3)}','${other}','Tapas',NULL,NULL),('${I(32)}','${L(3)}','${editor}','Wine',NULL,NULL),
      ('${I(41)}','${L(4)}','${owner}','Alone',NULL,NULL),('${I(51)}','${L(5)}','${editor}','Old',NULL,NULL),
      ('${I(61)}','${L(6)}','${viewer}','Vera''s',NULL,NULL),('${I(71)}','${L(7)}','${other}','Co-owned',NULL,NULL);
    INSERT INTO list_activity(id,list_id,user_id,user_name,action,item_name) VALUES
      ('${A(1)}','${L(1)}','${editor}','Eddie','added','Eggs'),('${A(3)}','${L(3)}','${owner}','Olive','checked','Tapas'),
      ('${A(5)}','${L(5)}','${editor}','Eddie','added','Old'),('${A(7)}','${L(7)}','${viewer}','Vera','joined',NULL);
    INSERT INTO share_invites(list_id,invited_by,role,token) VALUES ('${L(1)}','${owner}','editor','existing-link'),('${L(7)}','${editor}','viewer','co-owned-link');
    INSERT INTO list_rsvps(list_id,user_id,status) VALUES ('${L(1)}','${viewer}','going'),('${L(3)}','${owner}','maybe');`);
  return f;
}

/** Everything each actor can read, update, delete and insert, through the real policies. */
export async function observe(f) {
  // Rolled back, so each runs against the same rows. Inserts answer "ok"; reads, updates and deletes their ids.
  const attempt = async (sql, params = []) => {
    await f.db.exec("BEGIN");
    try {
      const { rows } = await f.db.query(sql, params);
      return sql.startsWith("INSERT") ? "ok" : rows.map(r => r.id).sort();
    } catch (e) { return `error:${e.code}`; } finally { await f.db.exec("ROLLBACK"); }
  };
  const seen = {};
  for (const [name, uid, role = "authenticated"] of ACTORS) {
    await f.asUser(uid, role);
    const as = seen[name] = {};
    for (const table of ["grocery_lists", "list_items", "list_activity"]) as[`select ${table}`] = await attempt(`SELECT id FROM ${table}`);
    // Natural keys where the primary key is a random default.
    as["select list_shares"] = await attempt("SELECT list_id || ':' || user_id || ':' || role AS id FROM list_shares");
    as["select share_invites"] = await attempt("SELECT list_id || ':' || invited_by || ':' || role AS id FROM share_invites");
    as["select list_rsvps"] = await attempt("SELECT list_id || ':' || user_id AS id FROM list_rsvps");
    as["update grocery_lists"] = await attempt("UPDATE grocery_lists SET name=name, emoji=emoji RETURNING id");
    as["update list_items"] = await attempt("UPDATE list_items SET name=name, is_checked=is_checked RETURNING id");
    as["update list_activity"] = await attempt("UPDATE list_activity SET item_name=item_name RETURNING id");
    for (const table of ["grocery_lists", "list_items", "list_activity"]) as[`delete ${table}`] = await attempt(`DELETE FROM ${table} RETURNING id`);
    for (const list of LISTS) {
      for (const author of [uid ?? owner, uid === owner ? editor : owner]) {
        as[`insert list_items ${list} by ${author}`] = await attempt("INSERT INTO list_items(list_id,user_id,name) VALUES($1,$2,'New')", [list, author]);
        as[`insert list_activity ${list} by ${author}`] = await attempt("INSERT INTO list_activity(list_id,user_id,user_name,action) VALUES($1,$2,'x','added')", [list, author]);
      }
    }
    await f.admin();
  }
  return seen;
}
