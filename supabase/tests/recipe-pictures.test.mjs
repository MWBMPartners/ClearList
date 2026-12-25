// A recipe copied from the pictures a person took of it (`recipe_status`, `recipe_consent` and `recipe` of the `assistant` Edge
// function; API_CONTRACT §21), end to end in PGlite: the real handler, egress check, ledger, consent and reading of the reply.
// Only the provider is made up, and it can reach no network, so nothing here costs anything. No picture of a real card is used.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test, { after, before, beforeEach } from "node:test";
import { anthropicAdapter } from "../functions/_shared/ai/anthropic.ts";
import { cannedMessage, mockClient } from "../functions/_shared/ai/mock.ts";
import { RECIPE_ASK, RECIPE_PICTURES, RECIPE_SYSTEM } from "../functions/_shared/ai/recipe-pages.ts";
import { readPictures, readRecipe } from "../functions/_shared/ai/recipes.ts";
import { createAssistantHandler, MAX_BODY_BYTES } from "../functions/assistant/handler.ts";
import { GE, groupsFixture, NAMES, O, X } from "./groups-fixture.mjs";
import { captureConsole } from "./gdpr/capture.mjs";

let f;
const LIMITS = { monthly_tasks: 30, task_ceiling_pence: 1, monthly_spend_cap_pence: 30, daily_cap_pence: 1000, max_concurrent: 1, tasks_per_minute: 5, calls_per_task: 1 };
const limits = row => f.service(`UPDATE clearlist_ai_feature_limits SET ${Object.keys(row).map((k, i) => `${k} = $${i + 1}`).join(", ")} WHERE feature = 'recipes'`, Object.values(row));
const flag = state => f.service("SELECT inbox_set_flag('purpose:recipes', $1, 'test')", [state]);
const tasks = async () => (await f.db.query("SELECT user_id, feature, state, release_reason, cost_micro_usd::int AS cost FROM clearlist_ai_tasks ORDER BY reserved_at")).rows;

before(async () => { f = await groupsFixture(); });
after(() => f.db.close());
beforeEach(async () => {
  await f.db.exec("DELETE FROM clearlist_ai_spend; DELETE FROM clearlist_ai_tasks; DELETE FROM clearlist_ai_consents");
  await limits({ ...LIMITS, consent_version: 1 });
  await f.service("UPDATE clearlist_inbox_ops SET global_daily_cap_pence = 1000, global_monthly_cap_pence = 1000, breaker_open = false WHERE id");
  await flag("on");
  await f.service("SELECT clearlist_ai_set_consent($1, 'recipes', 1)", [O]);
});

const PAGE = `/9j/${"A".repeat(400)}`, SECOND = `/9j/${"B".repeat(400)}`;
const PIE = {
  title: "Leek and potato pie", title_printed: true, servings: 2, prep_minutes: 15, cook_minutes: 40,
  ingredients: ["2 leeks, sliced", "400 g potatoes", "1 tbsp olive oil"], steps: ["Get started. Heat the oven to 200°C.", "Fry the leeks for 8 minutes."], unclear: false,
};
function world(answer = PIE, over = {}) {
  const w = { sent: [] };
  const simulator = async body => {
    w.sent.push(body);
    const said = typeof answer === "function" ? answer(body) : answer;
    return "status" in said || "timeout" in said || "message" in said ? said : cannedMessage(body, said);
  };
  const handler = createAssistantHandler({
    client: {
      getUser: async jwt => Object.hasOwn(NAMES, jwt) ? { data: { user: { id: jwt, email: "o@example.test", user_metadata: {} } }, error: null } : { data: { user: null }, error: new Error("no") },
      rpc: async (fn, args) => {
        const names = Object.keys(args);
        await f.asUser(null, "service_role");
        try { return { data: (await f.db.query(`SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`, Object.values(args))).rows[0].r, error: null }; }
        catch (e) { return { data: null, error: { code: e.code, message: e.message, hint: e.hint ?? null } }; } finally { await f.admin(); }
      },
    },
    person: () => ({ rpc: () => assert.fail("a recipe's pictures touch none of the person's records") }),
    providers: { anthropic: anthropicAdapter(purposeOf => mockClient({ simulator }, purposeOf)) }, approvalKey: "", now: () => 1_800_000_000_000, ...over,
  });
  w.post = async (uid, body) => {
    let res;
    w.logs = (await captureConsole(async () => {
      res = await handler(new Request("https://edge.test/assistant", { method: "POST", headers: uid === null ? {} : { Authorization: `Bearer ${uid}` }, body: JSON.stringify(body) }));
    })).lines;
    return [res.status, await res.json()];
  };
  w.read = (uid = O, pictures = [PAGE], over = {}) => w.post(uid, { op: "recipe", unit: randomUUID(), pictures, ...over });
  return w;
}
const refusal = ([status, body]) => [status, body.code];

test("off as it comes: no flag, no limit, no key or no agreement, and nothing is reserved or sent", async () => {
  const w = world();
  assert.deepEqual(await w.post(O, { op: "recipe_status" }), [200, { v: 1, available: true, consent: true, consent_version: 1 }]);
  await flag("off");
  assert.equal((await w.post(O, { op: "recipe_status" }))[1].available, false);
  assert.deepEqual(refusal(await w.read()), [403, "ask_unavailable"]);
  assert.equal((await w.post(GE, { op: "recipe_consent", version: 1 }))[0], 403, "agreeing needs it to be there");
  await flag("on"); await limits({ monthly_tasks: 0 });
  assert.deepEqual(refusal(await w.read()), [403, "ask_unavailable"]);
  await limits(LIMITS);
  assert.deepEqual(refusal(await w.read(GE)), [403, "consent_required"]);
  assert.equal(refusal(await w.read(null))[0], 401);
  assert.equal((await world(PIE, { providers: null }).post(O, { op: "recipe_status" }))[1].available, false);
  assert.deepEqual([w.sent, await tasks()], [[], []]);
});

test("agreeing is on record for this alone, and taking it back stops it", async () => {
  const w = world();
  assert.equal((await w.post(X, { op: "recipe_consent", version: 2 }))[0], 422, "only the wording in force");
  assert.deepEqual(await w.post(X, { op: "recipe_consent", version: 1 }), [200, { v: 1, available: true, consent: true, consent_version: 1 }]);
  for (const op of ["status", "lists_status"]) assert.equal((await w.post(X, { op }))[1].consent, false, op);
  assert.equal((await w.read(X))[0], 200);
  assert.equal((await w.post(X, { op: "recipe_consent", version: null }))[1].consent, false);
  assert.deepEqual(refusal(await w.read(X)), [403, "consent_required"]);
});

test("every picture goes in one request to Haiku, in order, as pictures; the recipe comes back and one unit is counted", async () => {
  const w = world();
  assert.deepEqual(await w.read(O, [PAGE, SECOND]), [200, { v: 1, recipe: PIE }]);
  assert.equal(w.sent.length, 1);
  const [body] = w.sent, picture = data => ({ type: "image", source: { type: "base64", media_type: "image/jpeg", data } });
  assert.match(body.model, /haiku/);
  assert.equal(body.system, RECIPE_SYSTEM);
  assert.deepEqual(body.messages, [{ role: "user", content: [picture(PAGE), picture(SECOND), { type: "text", text: RECIPE_ASK }] }]);
  const [t] = await tasks();
  assert.deepEqual([t.user_id, t.feature, t.state], [O, "recipes", "settled"]);
  assert.ok(t.cost > 0);
  // Neither the pictures nor the recipe is kept or logged.
  const rows = JSON.stringify([(await f.db.query("SELECT * FROM clearlist_ai_tasks")).rows, (await f.db.query("SELECT * FROM clearlist_ai_spend")).rows], (_, v) => typeof v === "bigint" ? String(v) : v);
  for (const text of ["Leek", "potatoes", "AAAA"]) assert.equal((w.logs.join("\n") + rows).includes(text), false, text);
  assert.match(w.logs.join("\n"), /"purpose":"recipe\.read","outcome":"recipe","pictures":2/);
});

test("six full pictures fit under the owner's ceiling of 1p, and one more, or a larger one, is refused before anything is reserved", async () => {
  const w = world(), full = `/9j/${"A".repeat(1_083_328 - 4)}`;
  assert.equal((await w.read(O, Array(6).fill(full)))[0], 200);
  await f.db.exec("DELETE FROM clearlist_ai_spend; DELETE FROM clearlist_ai_tasks");
  assert.deepEqual(refusal(await w.read(O, Array(7).fill(PAGE))), [422, "invalid_request"]);
  assert.deepEqual(refusal(await w.read(O, [`/9j/${"A".repeat(RECIPE_PICTURES.each)}`])), [413, "too_large"]);
  assert.deepEqual(refusal(await w.read(O, Array(5).fill(`/9j/${"A".repeat(1_400_000 - 4)}`))), [413, "body_too_large"]);
  assert.equal(readPictures(Array(5).fill(`/9j/${"A".repeat(1_400_000 - 4)}`)), "too_large");
  // Anything else than a base64 JPEG, and anything else in the request.
  for (const pictures of [[], null, [""], ["iVBORw0KGgoA"], [`${PAGE}!`], ["https://example.test/a.jpg"], [{ data: PAGE }], PAGE]) assert.deepEqual(refusal(await w.read(O, pictures)), [422, "invalid_request"]);
  assert.deepEqual(refusal(await w.read(O, [PAGE], { unit: "1" })), [422, "invalid_request"]);
  assert.deepEqual(refusal(await w.read(O, [PAGE], { note: "x" })), [422, "invalid_request"]);
  assert.equal((await w.post(O, { op: "status", pad: "x".repeat(MAX_BODY_BYTES) }))[0], 413, "the other ops keep their own size");
  assert.equal(w.sent.length, 1);
  assert.deepEqual(await tasks(), []);
});

test("a limit, a pause and a failed provider each say so; nothing is tried again and a failure isn't counted", async () => {
  await limits({ monthly_tasks: 1 });
  const w = world();
  assert.equal((await w.read())[0], 200);
  assert.deepEqual(refusal(await w.read()), [429, "limit_reached"]);
  await limits(LIMITS);
  for (const [answer, status, code] of [[{ timeout: true }, 504, "try_again"], [{ status: 529 }, 503, "try_again"], [b => cannedMessage(b, "", { stop_reason: "refusal" }), 422, "no_answer"],
    [b => cannedMessage(b, JSON.stringify(PIE).slice(0, 60), { stop_reason: "max_tokens" }), 502, "no_answer"], [{ ...PIE, extra: 1 }, 502, "no_answer"], [{ ...PIE, ingredients: [], steps: [] }, 502, "no_answer"]]) {
    await f.db.exec("DELETE FROM clearlist_ai_spend; DELETE FROM clearlist_ai_tasks");
    const failing = world(answer);
    assert.deepEqual(refusal(await failing.read()), [status, code]);
    assert.deepEqual([failing.sent.length, (await tasks())[0].state], [1, "released"]);
  }
});

test("the same unit is answered once", async () => {
  const w = world(), unit = randomUUID();
  assert.equal((await w.read(O, [PAGE], { unit }))[0], 200);
  assert.deepEqual(refusal(await w.read(O, [PAGE], { unit })), [409, "already_answered"]);
  assert.equal(w.sent.length, 1);
});

test("a reply is cleaned and held to what a phone can keep", () => {
  const read = over => readRecipe(JSON.stringify({ ...PIE, ...over }));
  assert.deepEqual(read({}), PIE);
  const messy = read({ title: " Leek\u202E pie\n", ingredients: ["  2 leeks ", "", "\u200B"], steps: ["Fry.\nServe."], servings: 0, prep_minutes: -5, cook_minutes: 99_999 });
  assert.deepEqual([messy.title, messy.ingredients, messy.steps, messy.servings, messy.prep_minutes, messy.cook_minutes], ["Leek pie", ["2 leeks"], ["Fry. Serve."], null, null, null]);
  const long = read({ title: "t".repeat(900), ingredients: Array(400).fill("x".repeat(900)), steps: Array(400).fill("y".repeat(3_00)) });
  assert.deepEqual([long, readRecipe("x".repeat(70_000))].map(r => r && [r.title.length, r.ingredients.length, r.ingredients[0].length, r.steps.length]), [null, null], "a reply that long isn't read");
  const cut = read({ title: "t".repeat(900), ingredients: Array(60).fill("x".repeat(600)), steps: Array(110).fill("y") });
  assert.deepEqual([cut.title.length, cut.ingredients[0].length, cut.steps.length], [300, 500, 100]);
  assert.deepEqual(read({ ingredients: ["1 tsp Dr ⟦NAME_1⟧ baking powder", "⟦PHONE_1⟧"] }).ingredients, ["1 tsp Dr baking powder"], "the label of a painted-over detail");
  // A name nobody printed is a suggestion, and an empty one was never printed.
  assert.equal(read({ title: "Halloumi bowl", title_printed: false }).title_printed, false);
  assert.deepEqual([read({ title: "" }).title, read({ title: "" }).title_printed], ["", false]);
  for (const bad of [null, "", "no", "[]", "{}", JSON.stringify({ ...PIE, servings: "2" }), JSON.stringify({ ...PIE, unclear: "no" })]) assert.equal(readRecipe(bad), null);
});
