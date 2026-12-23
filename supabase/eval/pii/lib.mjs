// What the PII probes share: their flags, the detector under test and the seeded choices their made-up values come from.
import { pathToFileURL } from "node:url";
import { resolve } from "node:path";

export const arg = (name, or) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? or : process.argv[i + 1]; };
const here = new URL("../../functions/_shared/pii/detect.ts", import.meta.url);
export const { detect } = await import(arg("detector", null) ? pathToFileURL(resolve(arg("detector"))).href : here.href);

export function seeded(seed) {
  let state = seed >>> 0;
  const random = () => { state = (state + 0x6d2b79f5) >>> 0; let t = state; t = Math.imul(t ^ (t >>> 15), t | 1); t ^= t + Math.imul(t ^ (t >>> 7), t | 61); return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  const int = (a, b) => a + Math.floor(random() * (b - a + 1));
  const pick = (list) => list[int(0, list.length - 1)];
  const from = (set, n) => Array.from({ length: n }, () => pick([...set])).join("");
  return { int, pick, from };
}
