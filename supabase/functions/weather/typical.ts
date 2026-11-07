/** Typical days: the average of the same calendar date over earlier years. Pure. */

import { round } from "../_shared/apple.ts";
import { addDays } from "../_shared/timezone.ts";

/** The first day WeatherKit has history for (the Swift docs date it from 1 August 2021). */
export const HISTORY_START = "2021-08-01";

export interface Sample {
  /** The sample's own date, "yyyy-MM-dd". */
  date: string;
  hi: number;
  lo: number;
  /** Precipitation amount in millimetres. */
  mm: number;
  condition: string;
}

const isLeap = (y: number) => (y % 4 === 0 && y % 100 !== 0) || y % 400 === 0;

/** Up to 3 dates: [target]'s month and day in each of the previous 10 years (29 February becomes 28 February in a
 *  common year), kept when strictly before [today] and on or after [HISTORY_START]. Nearest year first. */
export function sampleDates(target: string, today: string): string[] {
  const [y, m, d] = target.split("-").map(Number);
  const out: string[] = [];
  for (let k = 1; k <= 10 && out.length < 3; k++) {
    const year = y - k;
    const day = m === 2 && d === 29 && !isLeap(year) ? 28 : d;
    const date = `${String(year).padStart(4, "0")}-${String(m).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
    if (date < today && date >= HISTORY_START) out.push(date);
  }
  return out;
}

/** The unique [dates] sorted and cut into runs of at most 10 consecutive days. */
export function windows(dates: string[]): { first: string; last: string }[] {
  const sorted = [...new Set(dates)].sort();
  const runs: { first: string; last: string }[] = [];
  for (const date of sorted) {
    const run = runs[runs.length - 1];
    if (run && addDays(run.last, 1) === date && addDays(run.first, 9) >= date) run.last = date;
    else runs.push({ first: date, last: date });
  }
  return runs;
}

/** The typical day for [samples], or null with fewer than 2. Precipitation is the share of wet days (1 mm or more). */
export function typicalDay(samples: Sample[]): { condition: string; highC: number; lowC: number; precipChance: number; samples: number } | null {
  const n = samples.length;
  if (n < 2) return null;
  const ordered = [...samples].sort((a, b) => a.date < b.date ? -1 : 1);
  const mean = (pick: (s: Sample) => number) => round(ordered.reduce((sum, s) => sum + pick(s), 0) / n, 1);
  const counts = new Map<string, number>();
  for (const s of ordered) counts.set(s.condition, (counts.get(s.condition) ?? 0) + 1);
  const most = Math.max(...counts.values());
  // On a tie the latest sample's code wins.
  const condition = [...ordered].reverse().find(s => counts.get(s.condition) === most)!.condition;
  return {
    condition,
    highC: mean(s => s.hi),
    lowC: mean(s => s.lo),
    precipChance: Math.round(100 * ordered.filter(s => s.mm >= 1.0).length / n),
    samples: n,
  };
}
