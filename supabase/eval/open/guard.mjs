// Stops the holdout leaking into the product: its distinctive subject words must not appear in code that writes prompts
// or routes captures. The lock holds only hashes of those words, so neither the test nor its failure message shows one.
//
// A subject word comes from a holdout case's `about` wordings and is at least six letters (two for Chinese, Japanese and
// Korean). It is "common", and not guarded, when any of these already has it, at the moment the version is locked:
//   1. the guarded code itself (it was there before anyone could have learned it from the holdout),
//   2. the development split, or the generated text of the main bank,
//   3. the repository's Markdown documents,
//   4. more than two holdout cases (too general to give one away).
// No word is excused by hand. Words are compared without case, accents or a final "s".

import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { generate } from "../bank.mjs";
import { canonical, sha256 } from "../lib/util.mjs";

export const ROOT = fileURLToPath(new URL("../../../", import.meta.url));
const SOURCE = /\.(ts|js|mjs|json|swift|kt|java|xml|strings|xcstrings|plist|sql|txt|md)$/;
const SKIP = new Set(["node_modules", "build", ".git", ".gradle", "DerivedData"]);
const CJK = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u;

function walk(dir, keep, out = []) {
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { return out; }
  for (const e of entries) {
    if (SKIP.has(e.name)) continue;
    const path = join(dir, e.name);
    if (e.isDirectory()) walk(path, keep, out);
    else if (keep(path)) out.push(path);
  }
  return out;
}

export const guardedFiles = (root = ROOT) => [
  ...walk(join(root, "supabase/functions"), (p) => SOURCE.test(p)),
  ...walk(join(root, "ios/Clearlist"), (p) => SOURCE.test(p)),
  ...walk(join(root, "android"), (p) => SOURCE.test(p) && p.includes("/src/main/")),
].sort();

const fold = (w) => {
  const s = w.normalize("NFKD").replace(/\p{M}/gu, "").normalize("NFC").toLowerCase();
  return s.length > 4 && s.endsWith("s") ? s.slice(0, -1) : s;
};
const runs = (text) => text.replace(/(\p{Ll})(\p{Lu})/gu, "$1 $2").match(/[\p{L}\p{M}]+/gu) ?? [];

/** The words of a text. Unspaced scripts give every part of a run, since a word isn't set apart. */
export function words(text) {
  const out = new Set();
  for (const run of runs(text)) {
    if (!CJK.test(run)) { out.add(fold(run)); continue; }
    const chars = [...run.slice(0, 200)];
    for (let i = 0; i < chars.length; i++) for (let n = 2; n <= 8 && i + n <= chars.length; n++) out.add(fold(chars.slice(i, i + n).join("")));
  }
  return out;
}

const longEnough = (w) => [...w.normalize("NFC")].length >= (CJK.test(w) ? 2 : 6);

/** word → the first holdout case that uses it, for words no more than two cases use. */
export function subjectWords(holdout) {
  const uses = new Map();
  for (const c of holdout) {
    const own = new Set(c.expected.subjects.flatMap((s) => s.about.flat()).flatMap((a) => runs(a).map(fold)).filter(longEnough));
    for (const w of own) uses.set(w, [...(uses.get(w) ?? []), c.id]);
  }
  return new Map([...uses].filter(([, ids]) => ids.length <= 2).map(([w, ids]) => [w, ids[0]]));
}

/** What the lock keeps: hash of a guarded word → the case it came from. `cases` are both splits. */
export function guardEntries(cases, root = ROOT) {
  const common = new Set();
  const add = (text) => { for (const w of words(text)) common.add(w); };
  // Files of the understanding engine are never read when locking, so a copy of this tree that has them can't excuse a leak.
  for (const f of guardedFiles(root)) if (!/understand/i.test(relative(root, f))) add(readFileSync(f, "utf8"));
  for (const f of walk(root, (p) => p.endsWith(".md"))) add(readFileSync(f, "utf8"));
  add(canonical(cases.filter((c) => c.split === "development")));
  add(canonical(generate()));
  const holdout = cases.filter((c) => c.split === "holdout");
  return Object.fromEntries([...subjectWords(holdout)].filter(([w]) => !common.has(w)).map(([w, id]) => [sha256(`open-guard:${w}`), id]).sort());
}

/** "file: case id" for every guarded word found. The word itself is never returned. */
export function leaks(files, guard, root = ROOT) {
  const out = new Set();
  for (const f of files) {
    for (const w of words(readFileSync(f, "utf8"))) {
      const id = longEnough(w) ? guard[sha256(`open-guard:${w}`)] : undefined;
      if (id) out.add(`${relative(root, f)}: ${id}`);
    }
  }
  return [...out].sort();
}
