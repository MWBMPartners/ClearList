// Writes ios/ClearlistTests/AisleLearningScenarios.json: made-up shops walked over many trips, for the aisle-order learning
// tests on both phones (iOS AisleLearningTests.swift, Android AisleLearningTest.kt), which drive each app's own aisle memory
// and its storage from it.   node supabase/eval/learning/aisles.mjs [--check]
//
// Seeded, so the file is the same every time. The `tuning` shop may be looked at while the rules are worked on; the floors
// are measured on the `assert` shops only. A trip visits some of the shop's aisles in the shop's order, and now and then the
// person doubles back (two neighbouring aisles swapped), as people do.
import { readFileSync, writeFileSync } from "node:fs";
import { fileURLToPath } from "node:url";

const OUT = fileURLToPath(new URL("../../../ios/ClearlistTests/AisleLearningScenarios.json", import.meta.url));
const AISLES = ["produce", "meatSeafood", "dairy", "bakery", "cannedPantry", "frozen", "beverages", "snacks", "spicesCondiments", "household", "cleaning", "healthPharmacy"];
const CHECKPOINTS = [0, 2, 3, 5, 10, 20, 30];
// Least share of aisle pairs in the shop's true order, by trips made, over the `assert` shops; and from when lists may sort by it.
const FLOORS = { agreement: { 3: 60, 5: 70, 10: 85, 20: 90, 30: 90 }, confidentFrom: 5 };

function rng(seed) {
  let h = 2166136261;
  for (const ch of seed) { h ^= ch.codePointAt(0); h = Math.imul(h, 16777619); }
  let a = h >>> 0;
  return () => { a = (a + 0x6D2B79F5) >>> 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
}
const shuffled = (r, all) => { const pool = [...all], out = []; while (pool.length) out.push(pool.splice(Math.floor(r() * pool.length), 1)[0]); return out; };

/** One trip through `route`: between four and eight of its aisles in its order, one neighbouring pair swapped a quarter of the time. */
function trip(r, route) {
  const count = 4 + Math.floor(r() * 5), chosen = new Set(shuffled(r, route).slice(0, count));
  const walk = route.filter((a) => chosen.has(a));
  if (r() < 0.25) { const i = Math.floor(r() * (walk.length - 1)); [walk[i], walk[i + 1]] = [walk[i + 1], walk[i]]; }
  return walk;
}
function shop(key, set, name) {
  const r = rng(`shop/${key}`), route = shuffled(r, AISLES).slice(0, 10);
  return { key, set, name, route, trips: Array.from({ length: 30 }, () => trip(r, route)) };
}
const SHOPS = [shop("t-corner", "tuning", "Corner Co-op"), shop("a-market", "assert", "Hadley Market"), shop("a-hall", "assert", "Food Hall"), shop("a-depot", "assert", "The Depot")];

const walk = (store, aisles) => ({ op: "trip", store, aisles });
const times = (n, step) => Array.from({ length: n }, () => step);
const A = ["bakery", "produce", "dairy", "frozen", "household"], B = [...A].reverse();
const CASES = [
  { name: "nothing is learned from two trips, and the third makes a route",
    steps: [...times(2, walk("Mill Stores", A)), { op: "expect", store: "Mill Stores", learned: false }, walk("Mill Stores", A),
      { op: "expect", store: "Mill Stores", route: A, atLeast: 100, confident: true, trips: 3 }] },
  { name: "one trip walked backwards doesn't turn a route round",
    steps: [...times(6, walk("Mill Stores", A)), walk("Mill Stores", B), { op: "expect", store: "Mill Stores", route: A, atLeast: 100, confident: true }] },
  { name: "a shop that was rearranged is followed once the old trips have aged out",
    steps: [...times(20, walk("Mill Stores", A)), ...times(6, walk("Mill Stores", B)), { op: "expect", store: "Mill Stores", route: A, atLeast: 100 },
      ...times(14, walk("Mill Stores", B)), { op: "expect", store: "Mill Stores", route: B, atLeast: 100, confident: true, trips: 20 }] },
  { name: "half and half is not a route to sort by",
    steps: [...times(3, walk("Mill Stores", A)), ...times(3, walk("Mill Stores", B)), { op: "expect", store: "Mill Stores", confident: false }] },
  { name: "two shops walked opposite ways are told apart, however the name is typed",
    steps: [...times(4, walk("Mill Stores", A)), ...times(4, walk("Quay Foods", B)), walk("  mill stores ", A),
      { op: "expect", store: "MILL STORES", route: A, atLeast: 100, trips: 5 }, { op: "expect", store: "Quay Foods", route: B, atLeast: 100, trips: 4 }] },
  { name: "forgetting a shop forgets its trips too, and leaves the other shop alone",
    steps: [...times(5, walk("Mill Stores", A)), ...times(5, walk("Quay Foods", B)), { op: "forget", store: "Mill Stores" }, { op: "expect", store: "Mill Stores", learned: false },
      ...times(2, walk("Mill Stores", B)), { op: "expect", store: "Mill Stores", learned: false }, walk("Mill Stores", B),
      { op: "expect", store: "Mill Stores", route: B, atLeast: 100, trips: 3 }, { op: "expect", store: "Quay Foods", route: B, atLeast: 100, trips: 5 }] },
  { name: "a trip of one aisle, or to no shop, teaches nothing",
    steps: [...times(5, walk("Mill Stores", ["bakery"])), ...times(5, walk("", A)), ...times(4, walk("Mill Stores", ["bakery", "bakery", "bakery"])),
      { op: "expect", store: "Mill Stores", confident: false }, { op: "expect", store: "", learned: false }] },
];

const text = `${JSON.stringify({ v: 1, note: "Made by supabase/eval/learning/aisles.mjs. Don't edit by hand.", checkpoints: CHECKPOINTS, floors: FLOORS, shops: SHOPS, cases: CASES })}\n`;
if (process.argv.includes("--check")) {
  if (readFileSync(OUT, "utf8") !== text) { console.error(`${OUT} is stale: run node supabase/eval/learning/aisles.mjs`); process.exit(1); }
} else { writeFileSync(OUT, text); console.log(`${OUT}: ${SHOPS.length} shops, ${CASES.length} cases`); }
