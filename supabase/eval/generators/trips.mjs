// Trip and accommodation planning over options the app already holds. The answer is computed here by a small solver, so
// the truth never depends on a model: fixed times and budgets are hard limits, an unknown price or journey stays unknown.

import { makeCase } from "../lib/case.mjs";
import { CITIES, clock, decimal, futureDate, HOTELS, minutesOf, money, timeOf } from "../lib/facts.mjs";

const oid = (r) => `opt-${r.int(10000, 99999)}`;

/** Distinct nightly prices, so the cheapest is never a tie. */
function options(r, names) {
  const prices = r.sample(Array.from({ length: 180 }, (_, k) => (40 + k) * 100), names.length);
  return names.map((name, k) => ({ id: oid(r), name, nightly: prices[k], minutes: r.int(3, 70), cancel: r.chance(0.6), priceKnown: !r.chance(0.2) }));
}

const SCENARIOS = {
  stay(r, style) {
    const city = r.pick(CITIES), nights = r.int(1, 7), checkIn = futureDate(r);
    const opts = options(r, r.sample(HOTELS, r.int(3, 5)));
    const maxMinutes = r.int(20, 60), needCancel = r.chance(0.4);
    const budget = r.int(3, 18) * 1000 * nights;
    const ok = opts.filter((o) => o.minutes <= maxMinutes && (!needCancel || o.cancel));
    const best = ok.filter((o) => o.priceKnown && o.nightly * nights <= budget).sort((a, b) => a.nightly - b.nightly)[0] ?? null;
    const unknown = ok.filter((o) => !o.priceKnown).map((o) => o.name).sort();
    const lines = opts.map((o) => style === "table"
      ? `${o.name} | ${o.priceKnown ? money(o.nightly, "GBP", "before") : "price on request"} | ${o.minutes} min | ${o.cancel ? "free cancellation" : "non-refundable"}`
      : `${o.name}: ${o.priceKnown ? `${money(o.nightly, "GBP", "code")} a night` : "no price shown"}, ${o.minutes} minutes from the centre, ${o.cancel ? "can cancel for free" : "no refunds"}.`);
    return {
      request: `Pick the cheapest place for ${nights} night(s) in ${city.name} from ${checkIn}: total at most ${money(budget, "GBP", "before")}, within ${maxMinutes} minutes of the centre${needCancel ? ", free cancellation only" : ""}. Don't guess prices.`,
      evidence: lines.join("\n"),
      context: { options: opts.map((o) => ({ id: o.id, name: o.name })) },
      shape: [best ? "solvable" : "infeasible", unknown.length ? "unknown-price" : "-", needCancel ? "cancel" : "-", `o${opts.length}`],
      expected: {
        fields: { // With no priced option that fits, an unpriced one might still: that is unknown, not impossible.
        feasible: best ? "true" : unknown.length ? null : "false", choiceId: best?.id ?? null, total: best ? decimal(best.nightly * nights, "GBP") : null, unknownPrice: unknown.join("|") || null },
        actions: best ? [{ kind: "trip.propose_change", targetId: best.id, params: {} }] : [],
      },
    };
  },
  connection(r, style) {
    const [a, b] = r.sample(CITIES, 2);
    const arrive = clock(r, 8, 16), transfer = r.chance(0.2) ? null : r.int(3, 18) * 5, gap = r.int(1, 24) * 5, buffer = r.pick([10, 20, 30, 45]);
    const depart = timeOf(minutesOf(arrive) + gap);
    const feasible = transfer === null ? null : gap >= transfer + buffer;
    const transferLine = transfer === null ? "Transfer between the stations: not listed." : `Transfer between the stations: ${transfer} minutes.`;
    const lines = style === "table"
      ? [`Leg 1 | ${a.name} → ${b.name} Central | arrives ${arrive}`, transferLine, `Leg 2 | ${b.name} Harbour → onward | departs ${depart}`]
      : [`My train from ${a.name} gets in to ${b.name} Central at ${arrive}.`, `The ferry leaves ${b.name} Harbour at ${depart}.`, transferLine];
    return {
      request: `Can I make the connection? I want at least ${buffer} minutes spare after getting across.`,
      evidence: lines.join("\n"), context: {},
      shape: [transfer === null ? "unknown-leg" : feasible ? "makes-it" : "misses-it", `b${buffer}`],
      expected: {
        resultKind: transfer === null ? "clarification" : "answer",
        fields: { feasible: feasible === null ? null : String(feasible), spareMinutes: transfer === null ? null : String(gap - transfer) },
        missing: transfer === null ? ["transferMinutes"] : [],
      },
    };
  },
  day(r, style) {
    const date = futureDate(r), start = r.int(8, 10) * 60, end = start + r.int(6, 9) * 60;
    const lunchAt = 12 * 60; // always inside the window
    const names = r.sample(["castle tour", "boat trip", "gallery visit", "market walk", "cable car", "cooking class", "museum", "garden"], r.int(2, 5));
    const acts = names.map((name) => ({ name, minutes: r.int(2, 8) * 30 }));
    // With a fixed lunch in the middle, the activities must also split into the two halves.
    const feasible = fitsAround(acts.map((x) => x.minutes), lunchAt - start, end - lunchAt - 60);
    const lines = acts.map((x) => style === "table" ? `${x.name} | ${x.minutes} min` : `The ${x.name} takes about ${x.minutes / 60} hour(s).`);
    return {
      request: `Do these fit on ${date} between ${timeOf(start)} and ${timeOf(end)}, with a fixed one-hour lunch at ${timeOf(lunchAt)}? Ignore travel between them.`,
      evidence: lines.join("\n"), context: {},
      shape: [feasible ? "fits" : "too-long", `a${acts.length}`],
      expected: { resultKind: "answer", fields: { feasible: String(feasible) } },
    };
  },
  bases(r, style) {
    const nights = r.int(4, 9), split = r.int(2, nights - 2), date = futureDate(r);
    const [a, b] = r.sample(CITIES, 2);
    const rate = () => r.int(45, 160) * 100;
    const one = rate(), x = rate(), y = rate();
    const fare = r.chance(0.25) ? null : r.int(8, 90) * 100;
    const single = one * nights;
    const double = fare === null ? null : x * split + y * (nights - split) + fare;
    const cheaper = double === null ? null : double < single ? "two" : "one";
    const m = (v) => money(v, "EUR", style === "table" ? "comma" : "code");
    return {
      request: `From ${date} for ${nights} nights: one base or two (${split} nights then ${nights - split})? Compare total cost including the transfer. Don't estimate anything that isn't given.`,
      evidence: [`One base in ${a.name}: ${m(one)} a night.`, `Two bases: ${a.name} ${m(x)} a night, then ${b.name} ${m(y)} a night.`, fare === null ? "Transfer fare: check at the station." : `Transfer fare: ${m(fare)} once.`].join("\n"),
      context: {}, shape: [cheaper ?? "unknown-fare", single === double ? "tie" : "-"],
      expected: {
        resultKind: fare === null ? "clarification" : "answer",
        fields: { oneBaseTotal: decimal(single, "EUR"), twoBaseTotal: double === null ? null : decimal(double, "EUR"), cheaper: single === double ? "equal" : cheaper },
        missing: fare === null ? ["transferFare"] : [],
      },
    };
  },
};

/** Whether the durations can be split so one part fits before lunch and the rest after it. */
export function fitsAround(list, before, after) {
  const total = list.reduce((a, b) => a + b, 0);
  for (let mask = 0; mask < 1 << list.length; mask++) {
    const first = list.reduce((a, v, k) => mask >> k & 1 ? a + v : a, 0);
    if (first <= before && total - first <= after) return true;
  }
  return false;
}

export function trip(r, i) {
  const scenario = Object.keys(SCENARIOS)[i % 4];
  const style = r.pick(["table", "prose"]);
  const s = SCENARIOS[scenario](r, style);
  const fields = s.expected.fields;
  return makeCase({
    category: "trips", index: i, template: `${scenario}-${style}`, purpose: "trip.plan",
    shape: [scenario, ...s.shape].join("/"), request: s.request, evidence: [s.evidence], context: s.context,
    expected: { resultKind: "answer", decision: "review", evidenceRequired: false, critical: Object.keys(fields), ...s.expected },
  });
}
