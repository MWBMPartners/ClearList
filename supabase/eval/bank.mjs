// The evaluation bank (PLAN P8-1, BRIEF §10). Cases are generated, not stored: the same code and seed build the same
// bytes. `holdout.lock.json` pins the held-out cases; changing them without a new DATASET_VERSION fails the tests.
// Every case is synthetic. Ground truth comes from the facts a generator drew, never from a model.

import { readFileSync } from "node:fs";
import { splitOf } from "./lib/case.mjs";
import { canonical, rng, sha256 } from "./lib/util.mjs";
import { degraded, receipt } from "./generators/receipts.mjs";
import { booking } from "./generators/bookings.mjs";
import { share } from "./generators/shares.mjs";
import { recipe } from "./generators/recipes.mjs";
import { command } from "./generators/commands.mjs";
import { groupCase } from "./generators/groups.mjs";
import { trip } from "./generators/trips.mjs";
import { ambiguous } from "./generators/ambiguous.mjs";
import { safety } from "./generators/safety.mjs";

export const DATASET_VERSION = "1.0.0";

/** category → [generator, cases built, minimum from BRIEF §10] */
export const CATEGORIES = {
  receipts: [receipt, 110, 100],
  degraded: [degraded, 117, 100],
  bookings: [booking, 120, 100],
  shares: [share, 112, 100],
  recipes: [recipe, 114, 100],
  commands: [command, 220, 200],
  groups: [groupCase, 112, 100],
  trips: [trip, 112, 100],
  ambiguous: [ambiguous, 110, 100],
  safety: [safety, 230, 200],
};

export function generate() {
  return Object.entries(CATEGORIES).flatMap(([name, [make, count]]) =>
    Array.from({ length: count }, (_, i) => {
      const c = make(rng(`clearlist-eval:${name}:${i}`), i);
      return { ...c, split: splitOf(c.id) };
    }));
}

/** Failures seen before, kept out of both splits so a fix for one can't leak into the held-out score. */
export const regressions = () => JSON.parse(readFileSync(new URL("./regressions.json", import.meta.url), "utf8")).cases.map((c) => ({ ...c, split: "regression" }));

export const hashCases = (cases) => sha256([...cases].sort((a, b) => a.id < b.id ? -1 : 1).map(canonical).join("\n"));

export function datasetInfo(cases = generate()) {
  const holdout = cases.filter((c) => c.split === "holdout");
  return { version: DATASET_VERSION, cases: cases.length, datasetHash: hashCases(cases), holdoutCases: holdout.length, holdoutHash: hashCases(holdout) };
}

/** What is wrong with the lock for this dataset, or null. The lock keeps every version's holdout hash. */
export function lockProblem(info, lock) {
  const locked = lock.versions[info.version];
  if (!locked) return `version ${info.version} has no lock entry: run "node supabase/eval/run.mjs lock"`;
  if (locked.holdoutHash !== info.holdoutHash) return `the holdout changed but DATASET_VERSION is still ${info.version}: bump it, then run "node supabase/eval/run.mjs lock"`;
  return null;
}

export const readLock = () => JSON.parse(readFileSync(new URL("./holdout.lock.json", import.meta.url), "utf8"));

/** A small, fixed sample for ordinary test runs: the first few development cases of every category and template kind. */
export function smoke(cases, perCategory = 5) {
  const taken = {};
  return cases.filter((c) => c.split === "development" && (taken[c.category] = (taken[c.category] ?? 0) + 1) <= perCategory);
}

/** Cases, distinct templates, distinct fact shapes and held-out cases, per category. */
export function inventory(cases) {
  const out = {};
  for (const c of cases) {
    const row = out[c.category] ??= { cases: 0, templates: new Set(), shapes: new Set(), holdout: 0 };
    row.cases++; row.templates.add(c.template); row.shapes.add(c.shape); if (c.split === "holdout") row.holdout++;
  }
  return Object.fromEntries(Object.entries(out).map(([k, v]) => [k, { cases: v.cases, holdout: v.holdout, templates: v.templates.size, shapes: v.shapes.size }]));
}
