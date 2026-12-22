// The hard spending stop. Every call that can cost money holds its most expensive outcome in one file first, and is refused
// if that would pass the limit, counting every earlier run. The file is outside the repository, so a new checkout or
// another worktree shares it. A call whose real cost is never learned (a timeout, a crash) stays counted at its maximum.

import { randomUUID } from "node:crypto";
import { closeSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, rmdirSync, statSync, writeSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

/** £2.00 at the ledger's own rate, 1.25 dollars to the pound (cost.ts, clearlist_inbox_ops.usd_per_gbp). */
export const LIMIT_PENCE = 200;
export const USD_PER_GBP = 1.25;
export const LIMIT_MICRO_USD = LIMIT_PENCE * USD_PER_GBP * 10_000;
export const HOME = join(homedir(), ".clearlist-live-test");
export const SPEND_FILE = join(HOME, "spend.json");
const REPO = resolve(dirname(fileURLToPath(import.meta.url)), "../../..");
const whole = (n) => Number.isSafeInteger(n) && n >= 0;

export function spendingStop({ file = SPEND_FILE, limitMicroUsd = LIMIT_MICRO_USD } = {}) {
  if (resolve(file).startsWith(`${REPO}/`)) throw new Error("the spending file must be outside the repository");
  if (!whole(limitMicroUsd) || limitMicroUsd > LIMIT_MICRO_USD) throw new Error("the limit can only be lowered");
  mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
  const lock = `${file}.lock`;
  // A folder is made by one process or by none. A lock older than a minute was left by a process that died.
  function locked(fn) {
    for (let i = 0; ; i++) {
      try { mkdirSync(lock); break; } catch (e) {
        if (e.code !== "EEXIST" || i > 2_000) throw new Error("the spending file is locked");
        try { if (Date.now() - statSync(lock).mtimeMs > 60_000) rmdirSync(lock); } catch { /* another process removed it */ }
        Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 5);
      }
    }
    try { return fn(); } finally { rmdirSync(lock); }
  }
  function read() {
    let text;
    try { text = readFileSync(file, "utf8"); } catch (e) { if (e.code === "ENOENT") return { v: 1, spentMicroUsd: 0, calls: 0, held: {} }; throw e; }
    // A file that can't be read is never taken for an empty one.
    let s = null;
    try { s = JSON.parse(text); } catch { /* below */ }
    if (s?.v !== 1 || !whole(s.spentMicroUsd) || !whole(s.calls) || typeof s.held !== "object" || !Object.values(s.held ?? 0).every(whole)) throw new Error("the spending file can't be read: check it by hand");
    return s;
  }
  function write(s) {
    const next = `${file}.${process.pid}.next`, fd = openSync(next, "w", 0o600);
    try { writeSync(fd, JSON.stringify(s)); fsyncSync(fd); } finally { closeSync(fd); }
    renameSync(next, file);
  }
  const total = (s) => s.spentMicroUsd + Object.values(s.held).reduce((a, b) => a + b, 0);
  return {
    file, limitMicroUsd,
    /** Holds `microUsd`; { id, number }, or null when it would pass the limit. The number counts the calls of every run: no two are the same. */
    hold: (microUsd) => locked(() => {
      if (!whole(microUsd) || microUsd < 1) throw new Error("a hold needs a whole amount");
      const s = read();
      if (total(s) + microUsd > limitMicroUsd) return null;
      const id = randomUUID();
      s.held[id] = microUsd;
      s.calls++;
      write(s);
      return { id, number: s.calls };
    }),
    /** The hold ended at `microUsd` (what it really cost). Without a call to this it stays at its maximum. */
    settle: ({ id }, microUsd) => locked(() => {
      const s = read();
      if (!Object.hasOwn(s.held, id) || !whole(microUsd)) throw new Error("no such hold");
      delete s.held[id];
      s.spentMicroUsd += microUsd;
      write(s);
    }),
    /** { spentMicroUsd, heldMicroUsd, calls }. */
    state: () => locked(() => { const s = read(); return { spentMicroUsd: s.spentMicroUsd, heldMicroUsd: total(s) - s.spentMicroUsd, calls: s.calls }; }),
  };
}

export const pounds = (microUsd) => `£${(microUsd / USD_PER_GBP / 1_000_000).toFixed(4)}`;
