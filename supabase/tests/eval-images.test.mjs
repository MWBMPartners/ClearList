// The picture bank (supabase/eval/images) is consistent: manifest, truth and accounts. The pictures themselves are
// not in the repository; their hashes are checked only where they have been made.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { ACCOUNTS, evalAccount, MAIN } from "../eval/images/accounts.mjs";
import { loadCases, loadTruth } from "../eval/images/cases.mjs";
import { compose } from "../eval/images/compose.mjs";
import { OUT } from "../eval/images/lib.mjs";
import { splitHash } from "../eval/images/truth.mjs";
import { oracle } from "../eval/open/mocks.mjs";
import { runBank } from "../eval/open/run.mjs";
import { score } from "../eval/open/score.mjs";

const HERE = fileURLToPath(new URL("../eval/images/", import.meta.url));
const manifest = JSON.parse(readFileSync(join(HERE, "manifest.json")));
const truth = loadTruth();
const sha = (x) => createHash("sha256").update(x).digest("hex");

test("the manifest pins the truth, the pictures and the split", () => {
  assert.equal(manifest.hashes.truth, sha(truth.map((c) => JSON.stringify(c)).join("\n")));
  assert.equal(manifest.hashes.split, splitHash(manifest.list));
  for (const half of ["tuning", "final"]) assert.equal(manifest.hashes[half], splitHash(manifest.list.filter((r) => r.split === half)));
  assert.equal(manifest.list.length, truth.length);
  assert.equal(new Set(truth.map((c) => c.id)).size, truth.length);
  for (const [i, c] of truth.entries()) assert.deepEqual([manifest.list[i].id, manifest.list[i].split, manifest.list[i].file], [c.id, c.split, c.image]);
});

test("the two halves are about equal, a story is never divided, and most written pictures are final", () => {
  const final = truth.filter((c) => c.split === "final");
  assert.ok(Math.abs(final.length / truth.length - 0.5) < 0.02, `${final.length} of ${truth.length}`);
  for (const [group, members] of Map.groupBy(truth, (c) => c.group)) assert.equal(new Set(members.map((c) => c.split)).size, 1, group);
  const written = truth.filter((c) => c.labels.origin === "written");
  assert.ok(written.filter((c) => c.split === "final").length / written.length > 0.7);
});

test("the bank is as large and as varied as it says", () => {
  const count = (f) => truth.filter(f).length;
  assert.ok(truth.length >= 600);
  assert.ok(count((c) => c.labels.origin === "written") >= 200);
  assert.ok(count((c) => c.labels.grade === "unreadable") >= 60);
  assert.ok(count((c) => c.labels.form === "drawing") >= 60);
  assert.ok(count((c) => c.hide.length) >= 80);
  assert.ok(count((c) => c.labels.injection) >= 45);
  assert.ok(new Set(truth.filter((c) => c.sequence).map((c) => c.sequence.id)).size >= 40);
});

test("every truth holds together", () => {
  const lists = Object.fromEntries(ACCOUNTS.map((a) => [a.id, new Map(a.lists.map((l) => [l.id, l]))]));
  const ids = new Set(truth.map((c) => c.id));
  for (const c of truth) {
    const text = c.input.text;
    for (const s of c.expected.subjects) {
      assert.ok(s.about.length, `${c.id} has no wording`);
      for (const d of s.details) assert.ok(d.money || d.any.some((a) => text.includes(a)) || text.includes(d.said), `${c.id}: ${JSON.stringify(d)} isn't in the text`);
      for (const d of s.dates) assert.ok(d.said.split("\n").every((part) => text.includes(part)), `${c.id}: the date "${d.said}" isn't in the text`);
    }
    if (c.expected.abstain) assert.deepEqual(c.expected.subjects, [], c.id);
    for (const [account, want] of Object.entries(c.expected.lists ?? {})) {
      for (const id of want.ids) {
        const list = lists[account].get(id);
        assert.ok(list, `${c.id}: ${account} has no list ${id}`);
        assert.ok(!list.archived && list.access !== "view", `${c.id}: ${id} can't be filed into`);
      }
      // Two places it could go means asking; a picture nobody can be sure of may offer just one.
      if (want.ids.length > 1) assert.ok(want.ask, c.id);
      if (want.ask) assert.ok(want.ids.length, c.id);
    }
    for (const x of c.input.existing) assert.ok(ids.has(x.id), c.id);
    if (c.expected.match && !["new", "ask"].includes(c.expected.match)) assert.ok(c.input.existing.some((x) => x.id === c.expected.match), c.id);
    for (const key of ["origin", "channel", "layout", "grade", "language", "topic", "dateKinds", "subjects", "listAnswer"]) assert.ok(c.labels[key] !== undefined, `${c.id}: no ${key} label`);
  }
});

test("personal details come only from ranges nobody owns", () => {
  const cards = new Set(["4111 1111 1111 1111", "4242 4242 4242 4242", "5555 5555 5555 4444"]);
  for (const c of truth) for (const h of c.hide) {
    if (h.kind === "email") assert.match(h.value, /@[\w.-]*example(\.(com|org|net))?$/, c.id);
    if (h.kind === "phone") assert.match(h.value, /^(07700 900|01632 960|01 99 00|\(312\) 555-01)/, c.id);
    if (h.kind === "card") assert.ok(cards.has(h.value), c.id);
  }
});

test("the accounts load, with unique ids and the main one full", () => {
  for (const a of ACCOUNTS) {
    const file = JSON.parse(readFileSync(join(HERE, "accounts", `${a.id}.json`)));
    assert.deepEqual(file.lists, a.lists);
    assert.deepEqual(file.eval, evalAccount(a));
    assert.equal(new Set(a.lists.map((l) => l.id)).size, a.lists.length);
    for (const topic of Object.values(a.home)) for (const id of topic.replace(/^\?/, "").split(",")) if (id !== "-") assert.ok(a.lists.some((l) => l.id === id), `${a.id}: ${id}`);
  }
  assert.ok(MAIN.lists.length >= 30);
  assert.ok(MAIN.lists.reduce((n, l) => n + l.items.length, 0) >= 350);
});

test("the open bank's scorer takes these cases for every account", async () => {
  for (const a of ACCOUNTS) {
    const cases = loadCases({ account: a.id }).map((c) => ({ ...c, split: "development" }));
    const { overall, scores } = score(cases, await runBank(cases, oracle()));
    assert.equal(overall.success, 1, `${a.id}: ${scores.filter((s) => !s.success).slice(0, 5).map((s) => s.caseId)}`);
  }
});

test("a picture's content is the same from the same seed and different from another", () => {
  assert.deepEqual(compose("a/c1", "c1"), compose("a/c1", "c1"));
  const text = (seed) => new Set(Array.from({ length: 200 }, (_, i) => compose(`${seed}/c${i}`, "x").lines.join("\n")));
  const one = text("a"), two = text("b");
  assert.ok(one.size > 195);
  assert.ok([...two].filter((t) => one.has(t)).length < 5);
});

test("the pictures on this machine are the ones pinned", { skip: !existsSync(join(OUT, "images")) && "not made here" }, () => {
  const different = manifest.list.filter((r) => !existsSync(join(OUT, "images", r.file)) || sha(readFileSync(join(OUT, "images", r.file))) !== r.sha256);
  assert.deepEqual(different.map((r) => r.id), []);
});
