#!/usr/bin/env node
// How alike pictures are: within the main bank, and between it and a new seed's set.
//   node similarity.mjs                 within the main bank
//   node similarity.mjs <set directory> also that set against the main bank
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const load = (dir) => {
  const cases = readFileSync(join(dir, "truth.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l));
  const rows = new Map(JSON.parse(readFileSync(join(dir, "manifest.json"))).list.map((r) => [r.id, r]));
  return cases.map((c) => ({ ...c, row: rows.get(c.id) }));
};
const words = (t) => t.toLowerCase().normalize("NFKD").match(/[\p{L}\p{N}]+/gu) ?? [];
const shingles = (t) => { const w = words(t), out = new Set(); for (let i = 0; i + 2 < w.length; i++) out.add(w.slice(i, i + 3).join(" ")); return out; };
const jaccard = (a, b) => { if (!a.size || !b.size) return 0; let n = 0; for (const x of a) if (b.has(x)) n++; return n / (a.size + b.size - n); };
const bits = (a, b) => { let x = BigInt(`0x${a}`) ^ BigInt(`0x${b}`), n = 0; for (; x; x >>= 1n) n += Number(x & 1n); return n; };
const pct = (xs, p) => [...xs].sort((a, b) => a - b)[Math.min(xs.length - 1, Math.floor((p / 100) * xs.length))];
const share = (xs, f) => `${((100 * xs.filter(f).length) / xs.length).toFixed(1)}%`;

/** Pictures with words, without the deliberate repeats (the same screenshot twice). */
const wordy = (cases) => cases.filter((c) => c.input.text.length >= 40 && c.sequence?.relation !== "same");

function nearest(of, among, self) {
  const A = among.map((c) => [c, shingles(c.input.text)]);
  return of.map((c) => { const s = shingles(c.input.text); return Math.max(0, ...A.filter(([o]) => !self || (o.id !== c.id && o.group !== c.group)).map(([, t]) => jaccard(s, t))); });
}

const main = load(HERE);
const w = wordy(main), n = nearest(w, main, true);
console.log(`main bank, text (3-word shingles, nearest other picture outside its own story), ${w.length} pictures: median ${pct(n, 50).toFixed(3)}, 90th ${pct(n, 90).toFixed(3)}, 99th ${pct(n, 99).toFixed(3)}, max ${Math.max(...n).toFixed(3)}; above 0.5: ${share(n, (x) => x > 0.5)}`);
const hashes = main.filter((c) => c.sequence?.relation !== "same" && !c.labels.abstain);
const d = hashes.map((c) => Math.min(...hashes.filter((o) => o.group !== c.group).map((o) => bits(c.row.dhash, o.row.dhash))));
console.log(`main bank, look (64-bit difference hash, nearest other), ${hashes.length} pictures: median ${pct(d, 50)} bits, 10th ${pct(d, 10)}, 2 bits or fewer: ${share(d, (x) => x <= 2)}`);

if (process.argv[2]) {
  const other = load(process.argv[2]);
  const o = wordy(other), m = nearest(o, main, false);
  console.log(`new set against the main bank, ${o.length} pictures: text median ${pct(m, 50).toFixed(3)}, 90th ${pct(m, 90).toFixed(3)}, max ${Math.max(...m).toFixed(3)}; above 0.5: ${share(m, (x) => x > 0.5)}`);
  const lines = (cases) => new Set(cases.flatMap((c) => c.input.text.split("\n")).filter((l) => words(l).length >= 3));
  const before = lines(main), now = [...lines(other)];
  console.log(`lines of three words or more never seen in the main bank: ${share(now, (l) => !before.has(l))} of ${now.length}`);
  const names = (cases) => new Set(cases.flatMap((c) => c.expected.subjects.flatMap((s) => s.details.map((x) => x.any?.[0]).filter(Boolean))));
  const seen = names(main), fresh = [...names(other)];
  console.log(`required text details never required before: ${share(fresh, (x) => !seen.has(x))} of ${fresh.length}`);
  const layout = new Set(main.map((c) => `${c.labels.layout}/${c.labels.dark}/${c.labels.ops.join("+")}`));
  console.log(`layout, theme and spoiling combinations not in the main bank: ${share(other, (c) => !layout.has(`${c.labels.layout}/${c.labels.dark}/${c.labels.ops.join("+")}`))}`);
}
