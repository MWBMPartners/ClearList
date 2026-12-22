// Seeded randomness and small helpers. Every choice about an image comes from its id and SEED, so it can be remade.
import { createHash } from "node:crypto";
import { homedir } from "node:os";
import { join } from "node:path";

export const SEED = "clearlist-images-1";
export const OUT = process.env.CLEARLIST_IMAGES ?? join(homedir(), "ExternalDev/ClearList-builds/v2/uni-images");

export function rng(key) {
  let a = createHash("sha256").update(`${SEED}/${key}`).digest().readUInt32LE(0);
  const next = () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
  next.int = (lo, hi) => lo + Math.floor(next() * (hi - lo + 1));
  next.float = (lo, hi) => lo + next() * (hi - lo);
  next.pick = (xs) => xs[Math.floor(next() * xs.length)];
  next.chance = (p) => next() < p;
  next.shuffle = (xs) => { const o = [...xs]; for (let i = o.length - 1; i > 0; i--) { const j = Math.floor(next() * (i + 1)); [o[i], o[j]] = [o[j], o[i]]; } return o; };
  next.some = (xs, n) => next.shuffle(xs).slice(0, n);
  return next;
}
export const sha256 = (b) => createHash("sha256").update(b).digest("hex");
