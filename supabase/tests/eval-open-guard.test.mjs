import assert from "node:assert/strict";
import { mkdtemp, mkdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { load, readLock, OPEN_VERSION } from "../eval/open/bank.mjs";
import { guardedFiles, leaks, subjectWords } from "../eval/open/guard.mjs";
import { sha256 } from "../eval/lib/util.mjs";

// No distinctive subject word of the open-ended holdout may appear in the server, the iPhone app or the Android app,
// where prompts and routing live. The rule for what counts is at the top of eval/open/guard.mjs. A failure names the
// file and the case, never the word: don't open the case to "fix" a prompt. Reword the code, or ask whoever runs the
// scoring to look.

const guard = readLock().versions[OPEN_VERSION].guard;

test("the guard covers a good share of the holdout and all three codebases", () => {
  assert.ok(Object.keys(guard).length >= 150);
  const files = guardedFiles();
  for (const part of ["supabase/functions/", "ios/Clearlist/", "/src/main/"]) assert.ok(files.some((f) => f.includes(part)), part);
});

test("no holdout subject word is in prompts or routing code", () => {
  const found = leaks(guardedFiles(), guard);
  assert.equal(found.length, 0, `holdout wording found (file: case):\n${found.join("\n")}`);
});

test("a planted word is found, without being named", async () => {
  const holdout = (await load(["holdout"])).map((c) => ({ ...c, split: "holdout" }));
  const [word, id] = [...subjectWords(holdout)].find(([w]) => guard[sha256(`open-guard:${w}`)] && /^[a-z]+$/.test(w));
  const root = await mkdtemp(join(tmpdir(), "open-guard-"));
  try {
    await mkdir(join(root, "supabase/functions"), { recursive: true });
    await writeFile(join(root, "supabase/functions/prompt.ts"), `const hint = "my${word[0].toUpperCase()}${word.slice(1)}";`);
    const found = leaks(guardedFiles(root), guard, root);
    assert.deepEqual(found, [`supabase/functions/prompt.ts: ${id}`]);
    assert.ok(!found.join().toLowerCase().includes(word));
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
