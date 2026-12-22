// The open-ended bank (UNI-09). Cases are written by hand in development/ and holdout/; holdout.lock.json pins the
// held-out ones with the same rule as the main bank: changing one without a new OPEN_VERSION fails the tests.

import { readdirSync, readFileSync } from "node:fs";
import { hashCases, lockProblem } from "../bank.mjs";
import { canonical, sha256 } from "../lib/util.mjs";

export const OPEN_VERSION = "1.0.0";
export const SPLITS = ["development", "holdout"];

async function split(name) {
  const dir = new URL(`./${name}/`, import.meta.url);
  const cases = [];
  for (const file of readdirSync(dir).filter((f) => f.endsWith(".mjs") && f !== "accounts.mjs").sort()) {
    cases.push(...(await import(new URL(file, dir))).default.map((c) => ({ ...c, split: name })));
  }
  return { cases, accounts: (await import(new URL("accounts.mjs", dir))).default };
}

/** Every case of the chosen splits, each with the account it names filled in. */
export async function load(splits = SPLITS) {
  const out = [];
  for (const name of splits) {
    const { cases, accounts } = await split(name);
    for (const c of cases) {
      const account = c.input.account === null ? null : accounts.find((a) => a.id === c.input.account);
      if (account === undefined) throw new Error(`${c.id}: unknown account`);
      out.push({ ...c, input: { ...c.input, account } });
    }
  }
  return out;
}

export function info(cases) {
  const holdout = cases.filter((c) => c.split === "holdout");
  return { version: OPEN_VERSION, cases: cases.length, datasetHash: hashCases(cases), holdoutCases: holdout.length, holdoutHash: sha256(canonical(hashCases(holdout))) };
}

export const readLock = () => JSON.parse(readFileSync(new URL("./holdout.lock.json", import.meta.url), "utf8"));
export { lockProblem };
