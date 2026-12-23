// The Ask assistant's quality set (supabase/eval/ask), with a stand-in for the model: a careful reply to each question comes
// out of the real gateway as the case wants, and each wrong reply a model could give is refused, has its false fact left
// out, or is only shown for approval. No network; nothing is written.
import assert from "node:assert/strict";
import test from "node:test";
import { CASES } from "../eval/ask/cases.mjs";
import { asked, fate, judge, standInRun } from "../eval/ask/run.mjs";
import { cannedMessage, mockClient } from "../functions/_shared/ai/mock.ts";

test("every question's careful reply is what the case wants, and every wrong reply ends where it should", async () => {
  const { failures } = await standInRun();
  assert.deepEqual(failures, []);
});

test("the set covers what it claims, and keeps its tuning and assertion cases apart", () => {
  const sets = Object.groupBy(CASES, (c) => c.set);
  assert.ok(sets.tuning.length >= 5 && sets.assert.length >= 10);
  const ids = (cs) => new Set(cs.flatMap((c) => c.context.map((r) => r.id)));
  assert.equal([...ids(sets.tuning)].filter((id) => ids(sets.assert).has(id)).length, 0, "no record is in both");
  const wants = CASES.map((c) => c.want);
  for (const [what, has] of [["a read", (w) => w.noProposals && w.says], ["a private change", (w) => w.risk === "private"], ["a shared change", (w) => w.risk === "shared"],
    ["an honest don't know", (w) => w.kinds.includes("abstain") && w.never], ["a question back", (w) => w.kinds[0] === "clarification"]]) assert.ok(wants.some(has), what);
  assert.ok(CASES.flatMap((c) => c.bad).length >= 10);
});

test("the judge tells a wrong answer from a right one", async () => {
  const c = CASES.find((x) => x.id === "a-add");
  const through = (reply) => asked(c, (purposeOf) => mockClient({ simulator: (body) => cannedMessage(body, reply) }, purposeOf));
  const wrongList = { ...c.good, proposals: [{ ...c.good.proposals[0], target: "L2", sources: ["L2"] }] };
  assert.match(judge(c, (await through(wrongList)).out).join("; "), /wanted one item\.add on teo-diy/);
  const tooMuch = { ...c.good, proposals: [{ ...c.good.proposals[0], values: [{ name: "items", value: ["Masking tape", "Dust sheet", "Paint"] }] }] };
  assert.match(judge(c, (await through(tooMuch)).out).join("; "), /3 items for 2 asked/);
  const unasked = { ...CASES.find((x) => x.id === "a-read").good, kind: "action_proposals", proposals: c.good.proposals };
  assert.match(judge(CASES.find((x) => x.id === "a-read"), (await through(unasked)).out).join("; "), /though nothing was asked for/);
  assert.equal(fate({ ok: true, result: { fields: [], missing: [], proposals: [] } }, { reply: { fields: [] } }), "let through");
});
