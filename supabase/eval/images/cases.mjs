// Loads a set's truth as open-bank cases for one account, ready for ../open/score.mjs.
//   const cases = loadCases({ account: "i-main", split: "tuning" });
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { ACCOUNTS, evalAccount } from "./accounts.mjs";

const HERE = dirname(fileURLToPath(import.meta.url));

export const loadTruth = (dir = HERE) => readFileSync(join(dir, "truth.jsonl"), "utf8").trim().split("\n").map((l) => JSON.parse(l));

export function loadCases({ dir = HERE, account = "i-main", split } = {}) {
  const held = evalAccount(ACCOUNTS.find((a) => a.id === account));
  return loadTruth(dir).filter((c) => !split || c.split === split).map((c) => ({
    ...c, input: { ...c.input, account: held }, expected: { ...c.expected, list: c.expected.lists?.[account] ?? null },
  }));
}
