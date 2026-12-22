// The recipes, meals and cooking world (20261226100000_recipes_and_meals, 20261226110000_cooking_sessions;
// docs/clearlist-v2/ARCHITECTURE.md A6), on the projects world (projects-fixture.mjs). Not a test file itself.
import { readFile } from "node:fs/promises";
import { projectsFixture } from "./projects-fixture.mjs";

export * from "./projects-fixture.mjs";
export const MEALS = "20261226100000", COOKING = "20261226110000";
export const CANT_OPEN = "You can't open that recipe";

/** A RecipeDocument (version 1) as the apps write one: keys in order, one source note and one of the person's own. */
export const recipeDoc = (title, extra = {}) => JSON.stringify({
  dietary: [{ from: "source", text: "Contains gluten" }, { from: "person", text: "Ana is coeliac" }],
  ingredients: [{ amount: "200", id: "i1", name: "pasta", text: "200 g pasta", unit: "g" }], seq: 2, source: { kind: "typed" },
  steps: [{ handsOn: false, id: "s2", minutes: 10, text: "Boil the pasta" }], title, version: 1, ...extra,
});

/** A cooking plan: chop, then sauce; bake; plate when both are done. Served in two hours. */
export const cookPlan = (extra = {}) => JSON.stringify({
  version: 1, serveAt: Math.floor(Date.now() / 1000) + 7200, equipment: { oven: 1 },
  dishes: [{ key: "a", title: "Pie", servings: 4, ingredients: ["200 g flour"] }],
  steps: [
    { id: "a/chop", dish: "a", text: "Chop the leeks", minutes: 10, handsOn: true, after: [], equipment: [] },
    { id: "a/bake", dish: "a", text: "Bake", minutes: 40, handsOn: false, after: ["a/chop"], equipment: ["oven"] },
    { id: "a/plate", dish: "a", text: "Plate up", minutes: 5, handsOn: true, after: ["a/bake"], equipment: [] }],
  ...extra,
});

export async function mealsFixture({ skip = [] } = {}) {
  const f = await projectsFixture({ skip });
  const save = (uid, recipe, document, revision = 0) => f.call(uid, "clearlist_save_recipe", { p_recipe: recipe, p_document: document, p_revision: revision });
  const read = (uid, recipe) => f.call(uid, "clearlist_read_recipe", { p_recipe: recipe });
  const share = (uid, project, link, how) => f.call(uid, "clearlist_share_recipe", { p_project: project, p_link: link, p_share: how });
  const recipes = (uid, project) => f.call(uid, "clearlist_project_recipes", { p_project: project });
  const start = (uid, project, cooks, plan = cookPlan()) => f.call(uid, "clearlist_cook_start", { p_project: project, p_plan: plan, p_cooks: cooks });
  const sync = (uid, project, session, after = 0, events = []) =>
    f.call(uid, "clearlist_cook_sync", { p_project: project, p_session: session, p_after: after, p_events: JSON.stringify(events) });
  const end = (uid, project, session) => f.call(uid, "clearlist_cook_end", { p_project: project, p_session: session });
  /** Moves a session, and what was tapped in it, [seconds] into the past. */
  const age = async (session, seconds) => {
    await f.db.query(`UPDATE cooking_sessions SET created_at = created_at - make_interval(secs => $2), expires_at = expires_at - make_interval(secs => $2),
      ended_at = ended_at - make_interval(secs => $2) WHERE id = $1`, [session, seconds]);
    await f.db.query("UPDATE cooking_events SET at = at - $2, created_at = created_at - make_interval(secs => $2) WHERE session_id = $1", [session, seconds]);
  };
  const deleteAccount = async user => {
    await f.db.query("INSERT INTO clearlist_account_deletions(request_hash,user_id,phase) VALUES ($1,$2,'apple_revoked')", [user.replace(/-/g, "").padEnd(64, "a"), user]);
    await f.service("SELECT public.clearlist_handover_shared_items($1)", [user]);
    await f.db.query("DELETE FROM auth.users WHERE id=$1", [user]);
  };
  return { ...f, save, read, share, recipes, start, sync, end, age, deleteAccount };
}

/**
 * CookPlan.live's step states (ios/Clearlist/UtilitiesCookPlan.swift), enough of it to replay a server log here. Checked
 * against the shared vectors in cooking.test.mjs.
 */
export function replay(steps, events, now) {
  const RANK = ["started", "paused", "resumed", "finished", "reopened"];
  const order = [...events].sort((a, b) => a.at - b.at || RANK.indexOf(a.kind) - RANK.indexOf(b.kind) || (a.by < b.by ? -1 : a.by > b.by ? 1 : 0));
  const states = {}, before = {};
  for (const e of order) {
    const step = steps.find(s => s.id === e.step), s = states[e.step];
    if (!step) continue;
    if (e.kind === "started" && !s) states[e.step] = { status: "running", endsAt: e.at + step.minutes * 60, by: e.by };
    else if (e.kind === "paused" && s?.status === "running") states[e.step] = { status: "paused", remaining: Math.max(0, s.endsAt - e.at), by: s.by };
    else if (e.kind === "resumed" && s?.status === "paused") states[e.step] = { status: "running", endsAt: e.at + s.remaining, by: s.by };
    else if (e.kind === "finished" && s?.status !== "done") { before[e.step] = s; states[e.step] = { status: "done", by: e.by, doneAt: e.at }; }
    else if (e.kind === "reopened" && s?.status === "done") states[e.step] = before[e.step];
  }
  return Object.fromEntries(steps.map(step => {
    const s = states[step.id];
    if (!s) return [step.id, { status: step.after.every(a => states[a]?.status === "done") ? "ready" : "blocked" }];
    return [step.id, s.status === "running" ? { ...s, remaining: Math.max(0, s.endsAt - now), overdue: now >= s.endsAt } : s];
  }));
}
export const cookPlanVectors = JSON.parse(await readFile(new URL("../../ios/ClearlistTests/CookPlanVectors.json", import.meta.url), "utf8"));
