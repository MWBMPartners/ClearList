// Action proposals (functions/_shared/ai/proposals.ts; docs/clearlist-v2/BRIEF.md §4.3): the allowlist, its bounds, and the
// approval bound to one person and one exact proposal.
import assert from "node:assert/strict";
import test from "node:test";
import { ACTION_LINES, approvalToken, APPROVAL_TTL_S, checkApproval, idempotencyKey, KINDS, MAX_PROPOSALS, PROPOSAL_SCHEMA, proposalHash, readProposals, USUAL_LIMITS } from "../functions/_shared/ai/proposals.ts";
import { ASSISTANT_SYSTEM } from "../functions/_shared/ai/assistant.ts";
import { placeholderParts } from "../functions/_shared/ai/egress.ts";
import { written } from "../functions/_shared/ai/mock.ts";
import { PURPOSES } from "../functions/_shared/ai/purposes.ts";
import { conforms } from "../functions/_shared/inbox/schemas.ts";

const targets = [
  { ref: "L1", type: "list", id: "list-1", revision: "7", shared: false }, { ref: "L2", type: "list", id: "list-2", revision: "3", shared: true },
  { ref: "I1", type: "item", id: "item-1", revision: "2", shared: true }, { ref: "J1", type: "project", id: "project-1", revision: "1", shared: false },
  { ref: "T1", type: "trip", id: "trip-1", revision: "9", shared: true }, { ref: "R1", type: "recipe", id: "recipe-1", revision: "1", shared: false },
  { ref: "P1", type: "person", id: "person-1", revision: "1", shared: true }, { ref: "C1", type: "capture", id: "capture-1", revision: "1", shared: false },
];
const ctx = { targets, sources: ["E1"] };
/** One valid proposal of every action; `make` writes it as a model does. */
const VALID = {
  "summary.read": { target: "L1" },
  "list.create": { title: "Picnic", items: ["Bread", "Cheese"] },
  "project.create": { title: "Paint the hall", note: "" },
  "item.add": { target: "L1", items: ["Oat milk"] },
  "item.mark": { target: "I1", state: "done" },
  "reminder.propose": { target: "J1", title: "Buy paint", day: "2027-01-09", time: "09:30" },
  "trip.change": { target: "T1", field: "start_day", value: "2027-02-01" },
  "recipe.propose": { title: "Soup", ingredients: ["2 leeks"], steps: ["Chop the leeks."] },
  "meal_plan.propose": { title: "Soup", day: "2027-01-10", meal: "dinner", recipe: "R1" },
  "assignment.propose": { target: "I1", assignee: "P1" },
  "dinner.propose": { title: "Saturday dinner", day: "2027-01-09", time: "19:00", guests: "8", budget: "100", menu: ["Roast chicken"], shopping: ["2 chickens"], preparation: ["17:00 Heat the oven"] },
  "filing.propose": { target: "C1", destination: "J1" },
};
const make = (action, over = {}) => written({ action, ...VALID[action], sources: ["E1"], ...over });
const read = raw => readProposals([raw], ctx);
const issue = raw => { const r = read(raw); assert.equal(r.ok, false, JSON.stringify(raw)); return r.issue; };

test("every action in the allowlist reads, and conforms to the schema the model is given; the server sets the risk", () => {
  assert.deepEqual(Object.keys(VALID), Object.keys(KINDS));
  const risks = {};
  for (const action of Object.keys(KINDS)) {
    assert.equal(conforms(make(action), PROPOSAL_SCHEMA), null, action);
    const r = read(make(action));
    assert.equal(r.ok, true, `${action} ${r.issue}`);
    risks[action] = r.value[0].risk;
    assert.equal(r.value[0].needsApproval, action !== "summary.read", action);
  }
  assert.deepEqual(risks, { "summary.read": "read", "list.create": "private", "project.create": "private", "item.add": "private", "item.mark": "shared", "reminder.propose": "private",
    "trip.change": "shared", "recipe.propose": "private", "meal_plan.propose": "private", "assignment.propose": "shared", "dinner.propose": "private", "filing.propose": "private" });
  assert.equal(read(make("item.add", { target: "L2" })).value[0].risk, "shared", "the same action on a shared list");
  assert.deepEqual(read(make("assignment.propose")).value[0], { action: "assignment.propose", target: { type: "item", id: "item-1", revision: "2", shared: true },
    params: { assignee: { type: "person", id: "person-1", revision: "1", shared: true } }, risk: "shared", needsApproval: true, sources: ["E1"] });
});

test("unknown actions are refused, among them everything the assistant must never do", () => {
  for (const action of ["list.delete", "item.delete_all", "account.delete", "role.change", "share.invite", "email.send", "message.send", "payment.make", "booking.make", "sql.run",
    "shell.run", "web.fetch", "toString", "__proto__", "constructor", "Item.Add", "", null, 7]) {
    assert.equal(issue({ ...make("item.add"), action }), "unknown_action", String(action));
  }
});

test("a model can't say who owns it, who may do it, that it was approved, or that it worked", () => {
  for (const [key, value] of Object.entries({ owner: "person-1", owner_id: "person-1", user_id: "person-1", role: "admin", approved: true, approval: "v1.99.00", needsApproval: false, risk: "read",
    success: true, status: "done", idempotencyKey: "x", revision: "8", shared: false, tool: "x", quota: 1000 })) {
    for (const raw of [make("item.add", { [key]: value }), { ...make("item.add"), [key]: value }]) {
      assert.equal(issue(raw), "unknown_field", key);
      assert.notEqual(conforms(raw, PROPOSAL_SCHEMA), null, key);
    }
  }
});

test("targets are only the labels handed out, of the right type; an id or an invented label is refused", () => {
  for (const target of ["L9", "list-1", "l1", "", null, { id: "list-1" }, ["L1"], "I1", "E1"]) assert.equal(issue(make("item.add", { target })), "unknown_target", JSON.stringify(target));
  assert.equal(issue(make("assignment.propose", { assignee: "L1" })), "unknown_target");
  assert.equal(issue(make("filing.propose", { destination: "R1" })), "unknown_target");
  assert.deepEqual(read(make("item.add", { sources: ["Request", "E1"] })).value[0].sources, ["E1"], "the person's own words are a source, and no record");
  for (const sources of [["E2"], ["the web"], [null], ["request"]]) assert.equal(issue(make("item.add", { sources })), "unknown_source");
  assert.equal(issue(make("item.add", { sources: "E1" })), "shape");
  assert.equal(issue(written({ action: "item.add", target: "L1", sources: [] })), "shape", "a field left out");
});

test("every value is bounded and plain: length, count, day, time, choice, links, markup and hidden characters", () => {
  const bad = [
    make("item.add", { items: [] }), make("item.add", { items: Array(51).fill("a") }), make("item.add", { items: ["x".repeat(201)] }), make("item.add", { items: ["Milk", 5] }), make("item.mark", { state: ["done", "not_done"] }), make("project.create", { title: ["Paint", "Hall"] }), make("item.add", { items: [""] }),
    make("item.add", { items: ["​"] }), make("item.add", { items: ["see https://evil.test/x"] }), make("item.add", { items: ["<b>Milk</b>"] }), make("item.add", { items: ["[Milk](x)"] }),
    make("item.add", { items: [{ name: "Milk" }] }), make("item.mark", { state: "deleted" }), make("list.create", { title: "" }), make("list.create", { title: "x".repeat(121) }),
    make("reminder.propose", { day: "2027-02-30" }), make("reminder.propose", { day: "tomorrow" }), make("reminder.propose", { time: "25:00" }), make("reminder.propose", { day: "" }),
    make("trip.change", { field: "owner" }), make("trip.change", { value: "next week" }), make("trip.change", { value: "" }), make("meal_plan.propose", { meal: "brunch" }),
    make("project.create", { note: 5 }), make("recipe.propose", { steps: Array(41).fill("Stir.") }),
  ];
  for (const raw of bad) assert.equal(issue(raw), "bad_value", JSON.stringify(raw).slice(0, 120));
  // An optional value left empty is nothing.
  assert.deepEqual([read(make("reminder.propose", { time: "" })).value[0].params.time, read(make("list.create", { items: [] })).value[0].params.items, read(make("meal_plan.propose", { recipe: "" })).value[0].params.recipe], [null, [], null]);
  assert.equal(read(make("item.add", { items: ["  Oat\u202e  milk\n"] })).value[0].params.items[0], "Oat milk");
});

test("the model's one shape: another action's value, a value twice, a target for something new and a missing part are refused; an optional value may be left out", () => {
  const add = make("item.add"), [items] = add.values;
  assert.equal(issue(make("item.add", { title: "Shop" })), "unknown_field", "a value the schema knows, of another action");
  assert.equal(issue({ ...add, values: [items, items] }), "bad_value");
  assert.equal(issue({ ...make("list.create"), target: "L1" }), "unknown_target");
  for (const values of [undefined, null, {}, [null], [{ name: "items" }], [{ ...items, value: "Milk" }], [{ ...items, more: 1 }]]) assert.equal(issue({ ...add, values }), "shape", JSON.stringify(values));
  assert.equal(issue({ ...add, values: [{ ...items, name: "constructor" }] }), "unknown_field");
  const bare = { ...make("reminder.propose"), values: make("reminder.propose").values.filter((v) => v.name !== "time") };
  assert.equal(read(bare).value[0].params.time, null);
  assert.equal(issue({ ...bare, values: bare.values.slice(1) }), "shape", "one that isn't optional");
  assert.deepEqual(read(make("item.add", { items: ["Oat milk", ""] })).value[0].params.items, ["Oat milk"]);
});

test("the prompt lists every action with its target and its values, from the table", () => {
  const lines = ACTION_LINES.split("\n");
  assert.deepEqual(lines.map((l) => /^- ([\w.]+), /.exec(l)?.[1]), Object.keys(KINDS));
  for (const [i, { target, fields }] of Object.values(KINDS).entries()) for (const word of [...(target ?? ["no target"]), ...Object.keys(fields), ...Object.values(fields).flatMap((f) => f.of ?? f.to ?? [])]) assert.ok(lines[i].includes(word), `${lines[i]}: ${word}`);
  // Every limit a value is refused for is said: with the value, or as one of the two usual ones.
  for (const [i, { fields }] of Object.values(KINDS).entries()) for (const [name, f] of Object.entries(fields)) {
    if ("count" in f) assert.ok(lines[i].includes(`${name} (several, up to ${f.count}`), name);
    if ("max" in f) assert.ok(f.max === (name === "title" ? USUAL_LIMITS.title : USUAL_LIMITS.other) || new RegExp(`${name} \\([^)]*at most ${f.max} characters`).test(lines[i]), `${lines[i]}: ${name}`);
  }
  for (const n of Object.values(USUAL_LIMITS)) assert.ok(ASSISTANT_SYSTEM.includes(`at most ${n}`));
});

test("no answer's shape has room to grow past what the provider compiles", () => {
  // Anthropic refuses a schema whose grammar is too large, whatever is asked: 12 branches with a shape each were too many
  // (23 December 2026, "The compiled grammar is too large"). Its published limits are 24 optional properties and 16 unions.
  const count = (s, n = { optional: 0, unions: 0, branches: 0 }) => {
    if (Array.isArray(s.type) || s.anyOf) n.unions++;
    n.branches = Math.max(n.branches, (s.anyOf ?? []).filter((b) => b.properties).length);
    for (const [k, v] of Object.entries(s.properties ?? {})) { if (!s.required?.includes(k)) n.optional++; count(v, n); }
    for (const v of [...(s.anyOf ?? []), ...(s.items ? [s.items] : [])]) count(v, n);
    return n;
  };
  for (const [purpose, { prompts }] of Object.entries(PURPOSES)) for (const { schema } of prompts) {
    const n = count(schema);
    assert.ok(n.optional === 0 && n.unions <= 16 && n.branches <= 1, `${purpose}: ${JSON.stringify(n)}`);
  }
});

test("a dinner party: only the menu has to be there, and its values are bounded", () => {
  const bare = read(make("dinner.propose", { day: "", time: "", guests: "", budget: "", shopping: [], preparation: [] }));
  assert.equal(bare.ok, true, bare.issue);
  const { day, time, guests, budget, shopping, preparation } = bare.value[0].params;
  assert.deepEqual([day, time, guests, budget, shopping, preparation], [null, null, null, null, [], []]);
  for (const over of [{ menu: [] }, { menu: Array(13).fill("Soup") }, { day: "Saturday" }, { time: "7pm" }, { budget: "x".repeat(21) }, { preparation: Array(31).fill("Stir") }]) {
    assert.equal(issue(make("dinner.propose", over)), "bad_value", JSON.stringify(over));
  }
  assert.equal(issue(make("dinner.propose", { who: ["Sam"] })), "unknown_field");
});

test("one bad proposal rejects them all, and there is a most", () => {
  assert.deepEqual(readProposals([make("item.add"), make("item.add", { target: "L9" })], ctx), { ok: false, issue: "unknown_target", index: 1 });
  assert.deepEqual(readProposals(Array(MAX_PROPOSALS + 1).fill(make("item.add")), ctx), { ok: false, issue: "too_many", index: MAX_PROPOSALS });
  for (const raw of [null, {}, "[]", 3]) assert.equal(readProposals(raw, ctx).ok, false);
  for (const raw of [null, [], "x"]) assert.equal(issue(raw), "shape");
});

test("a placeholder is put back only after the checks, and an invented one is dropped", () => {
  const { texts, map } = placeholderParts(["Call Maria Lopez on +44 7700 900123"]);
  const phone = texts[0].match(/⟦PHONE_\d+⟧/)[0];
  const [p] = readProposals([make("item.add", { items: [`Ring ${phone}`, "Ring ⟦PHONE_9⟧ back"] })], { ...ctx, map }).value;
  assert.deepEqual(p.params.items, ["Ring +44 7700 900123", "Ring back"]);
  assert.equal(issue(make("item.add", { items: ["Ring +44 7700 900123"] })), "bad_value", "a number the model wrote itself");
});

// ---------------------------------------------------------------- approval

const KEY = "k".repeat(32), ANA = "user-ana", BEN = "user-ben", NOW = 1_800_000_000;
const AT = { user: ANA, requestId: "r1", index: 0 };
const one = (action, over) => read(make(action, over)).value[0];

test("an approval fits one person and exactly one proposal: any change to it needs a new one", async () => {
  const p = one("item.add", { target: "L2", items: ["Oat milk"] });
  const token = await approvalToken(p, AT, NOW, KEY);
  const check = (q, at = AT, now = NOW, key = KEY) => checkApproval(token, q, at, now, key);
  assert.equal(await check(p), "ok");
  assert.equal(await check(structuredClone(p)), "ok");
  assert.equal(await check(Object.fromEntries(Object.entries(p).reverse())), "ok", "key order doesn't matter");
  const changed = {
    "a field": one("item.add", { target: "L2", items: ["Oat milk", "Wine"] }), "a word": one("item.add", { target: "L2", items: ["Oat milks"] }),
    "the target": one("item.add", { target: "L1", items: ["Oat milk"] }), "the action": { ...p, action: "list.create" },
    "the target's revision": { ...p, target: { ...p.target, revision: "4" } }, "its sharing": { ...p, target: { ...p.target, shared: false } }, "the risk": { ...p, risk: "private" },
    "an extra param": { ...p, params: { ...p.params, note: null } },
  };
  for (const [what, q] of Object.entries(changed)) assert.equal(await check(q), "mismatch", what);
  assert.equal(await check(p, { ...AT, user: BEN }), "mismatch", "another person's approval");
  assert.equal(await check(p, AT, NOW, "j".repeat(32)), "mismatch", "another key");
  // A record named in a field is bound at its revision too.
  const assign = one("assignment.propose"), t2 = await approvalToken(assign, AT, NOW, KEY);
  assert.equal(await checkApproval(t2, { ...assign, params: { assignee: { ...assign.params.assignee, id: "person-2" } } }, AT, NOW, KEY), "mismatch");
});

test("an approval lapses after ten minutes, and a forged or altered token is refused", async () => {
  const p = one("item.mark"), token = await approvalToken(p, AT, NOW, KEY);
  const check = (t, now = NOW) => checkApproval(t, p, AT, now, KEY);
  assert.equal(await check(token, NOW + APPROVAL_TTL_S - 1), "ok");
  assert.equal(await check(token, NOW + APPROVAL_TTL_S), "expired");
  const [v, exp, mac] = token.split(".");
  for (const t of [`${v}.${Number(exp) + 1000}.${mac}`, `${v}.${exp}.${"0".repeat(64)}`, `v2.${exp}.${mac}`, `${token} `, token.toUpperCase(), "", null, true, "approved", { ok: true }, `${v}.${exp}.${mac}.x`]) {
    assert.equal(await check(t), "mismatch", String(t));
  }
  await assert.rejects(approvalToken(p, AT, NOW, "short"));
  await assert.rejects(checkApproval(token, p, AT, NOW, ""));
});

test("an approval is good for the request and the place it was given for: it can't be sent again as another", async () => {
  // Nothing to compare a revision with: a new list each time, if the approval could be replayed.
  const p = one("list.create"), token = await approvalToken(p, AT, NOW, KEY);
  assert.equal(await checkApproval(token, p, { ...AT }, NOW, KEY), "ok");
  assert.equal(await checkApproval(token, p, { ...AT, requestId: "r2" }, NOW, KEY), "mismatch");
  assert.equal(await checkApproval(token, p, { ...AT, index: 1 }, NOW, KEY), "mismatch");
});

test("the same step of the same request has one key, so doing it twice does it once", async () => {
  const p = one("item.add"), q = one("item.add", { items: ["Bread"] });
  const key = await idempotencyKey(ANA, "r1", 0, p);
  assert.match(key, /^[0-9a-f]{64}$/);
  assert.equal(await idempotencyKey(ANA, "r1", 0, structuredClone(p)), key);
  for (const other of [await idempotencyKey(BEN, "r1", 0, p), await idempotencyKey(ANA, "r2", 0, p), await idempotencyKey(ANA, "r1", 1, p), await idempotencyKey(ANA, "r1", 0, q)]) assert.notEqual(other, key);
  assert.notEqual(await proposalHash(p), await proposalHash(q));
});
