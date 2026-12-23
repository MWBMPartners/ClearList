// Arm B of the menu test (MENU.md): where spelling finds no list, the ones whose words mean about the same, by Apple's word vectors on the
// device (Meaning.swift). It only fills an empty answer: it never chooses, never reorders and never adds to what today's rules offer.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { HOME } from "../live/spend.mjs";
import { openLists } from "./arms.mjs";
import { NOW } from "./forms.mjs";

/** How alike the least offered may be, and how near the second must come to the first to be offered beside it. */
export const FLOOR = 0.65, NEAR = 0.05;
const ITEMS = 12;

function program() {
  const file = fileURLToPath(new URL("Meaning.swift", import.meta.url)), dir = join(HOME, "rules"), out = join(dir, `meaning-${createHash("sha256").update(readFileSync(file)).digest("hex").slice(0, 16)}`);
  mkdirSync(dir, { recursive: true });
  if (!existsSync(out)) execFileSync("xcrun", ["swiftc", "-parse-as-library", "-O", "-module-cache-path", join(dir, "ModuleCache"), file, "-o", out], { stdio: ["ignore", "ignore", "inherit"] });
  return out;
}

const centre = (vectors) => {
  const sum = new Float32Array(vectors[0].length);
  for (const v of vectors) v.forEach((x, i) => { sum[i] += x; });
  const length = Math.hypot(...sum) || 1;
  return sum.map((x) => x / length);
};
const capture = (g) => [...(g.belongs ?? []), ...(g.type ? [g.type] : []), ...(g.concepts ?? []).slice(0, 8), ...(g.title ? [g.title] : [])];
const about = (l) => [l.name, l.purpose, ...l.items.slice(0, ITEMS).map((i) => i.name)].filter(Boolean);

/** For these rows: row id → every open list with how alike it is, best first. `kind`: w (words, English), s (sentences, English) or
 *  c (contextual, any Latin-script language). */
export function alike(rows, kind = "w") {
  const of = new Map(rows.map((x) => [x.s.id, { said: capture(JSON.parse(x.r.raw ?? "{}").subjects?.[0] ?? {}), lists: openLists(x.s, NOW.slice(0, 10)).map((l) => [l.key, about(l)]) }]));
  const texts = [...new Set([...of.values()].flatMap((o) => [...o.said, ...o.lists.flatMap(([, t]) => t)]))];
  const lines = execFileSync(program(), { input: texts.map((t) => JSON.stringify(t)).join("\n") + "\n", maxBuffer: 1 << 30 }).toString().trim().split("\n");
  const vectors = new Map(), sum = [];
  texts.forEach((t, i) => {
    const b = JSON.parse(lines[i])[kind];
    if (!b) return;
    const u = Buffer.from(b, "base64"), v = new Float32Array(u.buffer.slice(u.byteOffset, u.byteOffset + u.length));
    v.forEach((x, k) => { sum[k] = (sum[k] ?? 0) + x; });
    vectors.set(t, v);
  });
  // Sentence and contextual vectors all lean one way: that way is taken out.
  for (const [t, v] of vectors) { const own = kind === "w" ? v : v.map((x, k) => x - sum[k] / vectors.size), length = Math.hypot(...own) || 1; vectors.set(t, own.map((x) => x / length)); }
  return new Map([...of].map(([id, { said, lists }]) => {
    const known = (ts) => ts.map((t) => vectors.get(t)).filter(Boolean), mine = known(said), a = mine.length ? centre(mine) : null;
    return [id, lists.flatMap(([key, t]) => { const b = known(t); return a && b.length ? [[key, centre(b).reduce((s, x, i) => s + x * a[i], 0)]] : []; }).sort((x, y) => y[1] - x[1])];
  }));
}

/** `way`, with an empty answer filled from `scores`. */
export const filled = (way, scores, { floor = FLOOR, near = NEAR } = {}) => (row) => {
  const filing = way(row), ranked = scores.get(row.s.id) ?? [];
  if (filing.offered.length) return filing;
  return { chosen: null, offered: ranked.filter(([, v]) => v >= floor && ranked[0][1] - v <= near).slice(0, 2).map(([k]) => k) };
};
