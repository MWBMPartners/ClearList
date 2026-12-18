// Smart Inbox proactive checks (S2-05; docs/universal-inbox/BRIEF.md section 4 "Proactive assistant", CONTRACT.md
// section 18). Pure and deterministic: the same input gives the same findings, with no clock, no network, no model
// call and no randomness. `ios/Clearlist/UtilitiesInboxChecks.swift` is the Swift twin, and both run the shared
// vectors in `supabase/tests/proactive-check-vectors.json` (identical copy: `ios/ClearlistTests/ProactiveCheckVectors.json`).
//
// The checks, each with the thresholds it uses (the constants below):
// - overlap: two timed plans (not stays) on a trip overlap by 15 minutes or more.
// - arrival_gap: a flight or train lands at 22:00 or later on the day a stay begins; or a night of the trip has no
//   stay although the trip has stays (an overnight journey covers its night).
// - missing_segment: a flight with no way back (the last flight or train is 2 or more days before the trip ends, and the
//   trip starts within 120 days); or a stay in a city that no flight or train goes to.
// - duplicate_receipt: the same shop, day, currency and total (3.00 or more) on receipts from the last 45 days.
// - receipt_total: a receipt whose items, subtotal, tax and total don't agree (more than 2%, at least 0.50).
// - recipe_suggestion: a recipe saved in the last 7 days with ingredients to buy. It says which ingredients look to
//   be on a shopping list. It never says anything about what a person has at home: a list proves nothing.
//
// What they never do: past trips are skipped, a finding is a suggestion (no booking, payment, message or invitation),
// and a message is plain sentence-case English (docs/HOUSE_STYLE.md). A finding is urgent when what it is about is
// today, tomorrow or the day after; every other finding is for the digest.
//
// Where it runs: on the device against personal data (iOS, after applies and on foreground), and on the server only
// over the owner's own imports and shared trips: `proactiveForOwner` is what the notifier (S2-13) calls.
//
// Times are timestamps with an offset ("2026-03-14T22:15:00+01:00"). The wall clock printed in the string is the local
// time, and no time-zone database is used, so the Swift and TypeScript sides cannot drift.

export const CHECK_NAMES = ["overlap", "arrival_gap", "missing_segment", "duplicate_receipt", "receipt_total", "recipe_suggestion"] as const;
export type CheckName = (typeof CHECK_NAMES)[number];
export type Severity = "urgent" | "digest";
export type PlanKind = "flight" | "hotel" | "train" | "event" | "other";

export const CHECK_LIMITS = {
  overlapMinutes: 15,
  lateArrivalMinuteOfDay: 22 * 60,
  urgentDays: 2,
  missingReturnHorizonDays: 120,
  missingReturnGapDays: 2,
  receiptWindowDays: 45,
  duplicateMinMinor: 300,
  totalToleranceFloorMinor: 50,
  recipeWindowDays: 7,
  recipeMinIngredients: 3,
  titleChars: 40,
  /** S2-18 (P1-M1): the nights check walks a trip night by night only when it spans at most this many days. A longer one
   *  has a mistyped or far-off date, not a missing hotel, and a plan dated 9999 made the walk take minutes. */
  nightsSpanDays: 366,
} as const;

export type CheckPlan = {
  id: string; kind?: string; title: string;
  starts_at?: string; ends_at?: string; start_date?: string; end_date?: string; place?: string;
};
export type CheckTrip = { id: string; title: string; start_date?: string; end_date?: string; plans: CheckPlan[] };
export type CheckReceipt = {
  id: string; merchant: string; date: string; currency: string; total_minor: number;
  subtotal_minor?: number; tax_minor?: number; extra_minor?: number; items?: { total_minor: number }[];
};
export type CheckRecipe = { id: string; title: string; ingredients: string[]; added_on?: string };
export type CheckListItem = { name: string; list_id?: string; list_name?: string; collected?: boolean };
export type CheckInput = {
  today: string;
  trips?: CheckTrip[]; receipts?: CheckReceipt[]; recipes?: CheckRecipe[]; list_items?: CheckListItem[];
};
export type FindingLink = { kind: "trip" | "receipt" | "recipe"; id: string };
export type Finding = { id: string; check: CheckName; severity: Severity; message: string; link: FindingLink; refs: string[] };

// ------------------------------------------------------------------------------------------------ dates and times

const DAY_RE = /^(\d{4})-(\d{2})-(\d{2})$/;
const STAMP_RE = /^(\d{4}-\d{2}-\d{2})T(\d{2}):(\d{2})(?::\d{2})?(?:\.\d+)?(Z|[+-]\d{2}:?\d{2})$/;
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** Days since 1970-01-01 for a valid "YYYY-MM-DD", else null. */
export function dayNumber(day: string | undefined | null): number | null {
  const m = typeof day === "string" ? DAY_RE.exec(day) : null;
  if (!m) return null;
  const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
  if (mo < 1 || mo > 12 || d < 1 || d > 31) return null;
  const yy = mo <= 2 ? y - 1 : y;
  const era = Math.floor(yy / 400);
  const yoe = yy - era * 400;
  const doy = Math.floor((153 * (mo + (mo > 2 ? -3 : 9)) + 2) / 5) + d - 1;
  const doe = yoe * 365 + Math.floor(yoe / 4) - Math.floor(yoe / 100) + doy;
  return era * 146097 + doe - 719468;
}

function civilFromDay(n: number): { month: number; day: number } {
  const z = n + 719468;
  const era = Math.floor(z / 146097);
  const doe = z - era * 146097;
  const yoe = Math.floor((doe - Math.floor(doe / 1460) + Math.floor(doe / 36524) - Math.floor(doe / 146096)) / 365);
  const doy = doe - (365 * yoe + Math.floor(yoe / 4) - Math.floor(yoe / 100));
  const mp = Math.floor((5 * doy + 2) / 153);
  return { day: doy - Math.floor((153 * mp + 2) / 5) + 1, month: mp < 10 ? mp + 3 : mp - 9 };
}

/** "14 Mar". */
export function dayLabel(n: number): string {
  const c = civilFromDay(n);
  return `${c.day} ${MONTHS[c.month - 1]}`;
}

export type Stamp = { day: number; minuteOfDay: number; instant: number };

/** A timestamp with an offset, read as its own wall clock; `instant` is minutes since the epoch. */
export function parseStamp(text: string | undefined | null): Stamp | null {
  const m = typeof text === "string" ? STAMP_RE.exec(text) : null;
  if (!m) return null;
  const day = dayNumber(m[1]);
  const hour = Number(m[2]), minute = Number(m[3]);
  if (day === null || hour > 23 || minute > 59) return null;
  let offset = 0;
  const z = m[4]!;
  if (z !== "Z") {
    const digits = z.replace(":", "");
    const sign = digits[0] === "-" ? -1 : 1;
    offset = sign * (Number(digits.slice(1, 3)) * 60 + Number(digits.slice(3, 5)));
  }
  const minuteOfDay = hour * 60 + minute;
  return { day, minuteOfDay, instant: day * 1440 + minuteOfDay - offset };
}

/** "22:15" from minutes of the day. */
export function clockLabel(minuteOfDay: number): string {
  const h = Math.floor(minuteOfDay / 60), m = minuteOfDay % 60;
  return `${String(h).padStart(2, "0")}:${String(m).padStart(2, "0")}`;
}

// ------------------------------------------------------------------------------------------------------- words

/** "5 minutes", "1 hour 30 minutes". */
export function durationLabel(minutes: number): string {
  const plural = (n: number, w: string) => `${n} ${w}${n === 1 ? "" : "s"}`;
  if (minutes < 60) return plural(minutes, "minute");
  const h = Math.floor(minutes / 60), r = minutes % 60;
  return r === 0 ? plural(h, "hour") : `${plural(h, "hour")} ${plural(r, "minute")}`;
}

/** A name cut to 40 characters (by Unicode scalars) with "…". */
export function shortTitle(text: string): string {
  const clean = text.replace(/\s+/g, " ").trim();
  const scalars = Array.from(clean);
  return scalars.length <= CHECK_LIMITS.titleChars ? clean : scalars.slice(0, CHECK_LIMITS.titleChars - 1).join("").trimEnd() + "…";
}

const ZERO_DIGIT = new Set(["JPY", "KRW", "VND", "CLP", "ISK", "UGX"]);
const SYMBOLS: Record<string, string> = { GBP: "£", USD: "$", EUR: "€" };

/** "£1,234.50", "CHF 12.00", "¥500" style: a symbol for GBP, USD and EUR, else the code and a space. */
export function moneyLabel(minor: number, currency: string): string {
  const digits = ZERO_DIGIT.has(currency) ? 0 : 2;
  const negative = minor < 0;
  const abs = Math.abs(minor);
  const scale = digits === 0 ? 1 : 100;
  const whole = Math.floor(abs / scale);
  const grouped = String(whole).replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  const fraction = digits === 0 ? "" : "." + String(abs % scale).padStart(2, "0");
  const prefix = SYMBOLS[currency] ?? `${currency} `;
  return `${negative ? "-" : ""}${prefix}${grouped}${fraction}`;
}

const HOTEL_WORDS = new Set(["hotel", "hostel", "airbnb", "resort", "lodge", "motel", "stay", "accommodation", "apartment"]);
const FLIGHT_WORDS = new Set(["flight", "flights", "fly", "airline", "plane"]);
const TRAIN_WORDS = new Set(["train", "rail", "eurostar", "tgv", "amtrak"]);

function words(text: string): string[] {
  return text.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 0);
}

/** The plan's kind: the one it carries, else read from its title (no kind is stored on a device plan). */
export function planKind(plan: { kind?: string; title: string }): PlanKind {
  const k = plan.kind;
  if (k === "flight" || k === "hotel" || k === "train" || k === "event" || k === "other") return k;
  const w = words(plan.title);
  if (w.some((x) => HOTEL_WORDS.has(x))) return "hotel";
  if (w.some((x) => FLIGHT_WORDS.has(x))) return "flight";
  if (w.some((x) => TRAIN_WORDS.has(x))) return "train";
  return "other";
}

/** A shop name reduced to its letters and digits, lower case ("Tesco Express!" and "tesco  express" agree). */
export function merchantKey(name: string): string {
  return Array.from(name.toLowerCase()).filter((c) => /[\p{L}\p{N}]/u.test(c)).join("");
}

/** The place's last comma-separated part, lower case: "Hotel Lumiere, Lisbon" gives "lisbon". Null for blank. */
export function cityKey(place: string | undefined): string | null {
  if (!place) return null;
  const parts = place.split(",").map((p) => p.trim().toLowerCase()).filter((p) => p.length > 0);
  return parts.length === 0 ? null : parts[parts.length - 1]!;
}

const sameCity = (a: string, b: string) => a === b || a.includes(b) || b.includes(a);

// ------------------------------------------------------------------------------------------------ trip shapes

type Resolved = {
  plan: CheckPlan; kind: PlanKind; id: string;
  start: Stamp | null; end: Stamp | null; startDay: number | null; endDay: number | null;
};

function resolve(plan: CheckPlan): Resolved {
  const start = parseStamp(plan.starts_at);
  let end = parseStamp(plan.ends_at);
  if (start && end && end.instant <= start.instant) end = null;
  const startDay = start?.day ?? dayNumber(plan.start_date);
  const endDay = end?.day ?? dayNumber(plan.end_date) ?? startDay;
  return { plan, kind: planKind(plan), id: plan.id, start, end, startDay, endDay };
}

type TripView = { trip: CheckTrip; plans: Resolved[]; first: number; last: number };

/** The trip with its plans in time order, or null when it has no days or is already over. */
function view(trip: CheckTrip, today: number): TripView | null {
  const plans = trip.plans.map(resolve).sort((a, b) => {
    const ai = a.start?.instant ?? (a.startDay ?? 0) * 1440, bi = b.start?.instant ?? (b.startDay ?? 0) * 1440;
    return ai !== bi ? ai - bi : a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
  });
  const days = plans.flatMap((p) => [p.startDay, p.endDay]).filter((d): d is number => d !== null);
  const tripStart = dayNumber(trip.start_date), tripEnd = dayNumber(trip.end_date);
  const first = tripStart ?? (days.length ? Math.min(...days) : null);
  const last = tripEnd ?? (days.length ? Math.max(...days) : null);
  if (first === null || last === null || last < today) return null;
  return { trip, plans, first, last };
}

const isSoon = (day: number, today: number) => day - today >= 0 && day - today <= CHECK_LIMITS.urgentDays;
const severityFor = (day: number | null, today: number): Severity => (day !== null && isSoon(day, today) ? "urgent" : "digest");
const link = (kind: FindingLink["kind"], id: string): FindingLink => ({ kind, id });

// ---------------------------------------------------------------------------------------------------- overlap

function overlapFinding(v: TripView, today: number): Finding | null {
  const timed = v.plans.filter((p) => p.kind !== "hotel" && p.start && p.end);
  let best: { a: Resolved; b: Resolved; minutes: number } | null = null;
  let count = 0;
  let earliest: number | null = null;
  const refs = new Set<string>();
  for (let i = 0; i < timed.length; i++) {
    for (let j = i + 1; j < timed.length; j++) {
      const a = timed[i]!, b = timed[j]!;
      const minutes = Math.min(a.end!.instant, b.end!.instant) - Math.max(a.start!.instant, b.start!.instant);
      if (minutes < CHECK_LIMITS.overlapMinutes) continue;
      count++;
      refs.add(a.id); refs.add(b.id);
      const day = Math.max(a.start!.day, b.start!.day);
      if (earliest === null || day < earliest) earliest = day;
      if (best === null || minutes > best.minutes) best = { a, b, minutes };
    }
  }
  if (!best) return null;
  const title = shortTitle(v.trip.title);
  const pair = `${shortTitle(best.a.plan.title)} and ${shortTitle(best.b.plan.title)}`;
  const message = count === 1
    ? `${pair} overlap by ${durationLabel(best.minutes)} on ${title}. Check the times.`
    : `${count} pairs of plans overlap on ${title}. The biggest clash is ${pair}, by ${durationLabel(best.minutes)}. Check the times.`;
  const ids = [...refs].sort();
  return { id: `overlap:${v.trip.id}`, check: "overlap", severity: severityFor(earliest, today), message, link: link("trip", v.trip.id), refs: [v.trip.id, ...ids] };
}

// ------------------------------------------------------------------------------------------------- arrival gap

function gapFinding(v: TripView, today: number): Finding | null {
  const parts: string[] = [];
  const refs = new Set<string>();
  let soonest: number | null = null;
  const note = (day: number) => { if (soonest === null || day < soonest) soonest = day; };
  const stays = v.plans.filter((p) => p.kind === "hotel");

  // A late arrival on the day a stay begins.
  for (const arrival of v.plans) {
    if ((arrival.kind !== "flight" && arrival.kind !== "train") || !arrival.end) continue;
    if (arrival.end.minuteOfDay < CHECK_LIMITS.lateArrivalMinuteOfDay) continue;
    const stay = stays.find((s) => s.startDay === arrival.end!.day);
    if (!stay) continue;
    parts.push(`${shortTitle(arrival.plan.title)} gets in at ${clockLabel(arrival.end.minuteOfDay)}, late for check-in at ${shortTitle(stay.plan.title)}. Ask the stay if you can check in late.`);
    refs.add(arrival.id); refs.add(stay.id); note(arrival.end.day);
    break;
  }

  // A night with no stay, when every stay has known days.
  const known = stays.length > 0 && stays.every((s) => s.startDay !== null && s.endDay !== null && s.endDay > s.startDay!);
  if (known && v.last - v.first <= CHECK_LIMITS.nightsSpanDays) {
    const nights: number[] = [];
    for (let d = v.first; d < v.last; d++) {
      const covered = stays.some((s) => s.startDay! <= d && d < s.endDay!);
      const travelling = v.plans.some((p) => (p.kind === "flight" || p.kind === "train") && p.start && p.end && p.start.day <= d && p.end.day > d);
      if (!covered && !travelling) nights.push(d);
    }
    if (nights.length > 0) {
      // The first run of consecutive nights: `nights` is ascending, so walk it (a search per night was quadratic).
      const runStart = nights[0]!;
      let k = 0;
      while (k + 1 < nights.length && nights[k + 1] === nights[k] + 1) k++;
      const runEnd = nights[k]!;
      const where = runStart === runEnd ? `the night of ${dayLabel(runStart)}` : `the nights of ${dayLabel(runStart)} to ${dayLabel(runEnd)}`;
      const more = nights.length - (runEnd - runStart + 1);
      const tail = more > 0 ? `, and ${more} more night${more === 1 ? "" : "s"}` : "";
      parts.push(`${shortTitle(v.trip.title)} has no stay for ${where}${tail}. Add one if you need it.`);
      refs.add(v.trip.id); note(runStart);
    }
  }
  if (parts.length === 0) return null;
  return { id: `arrival_gap:${v.trip.id}`, check: "arrival_gap", severity: severityFor(soonest, today), message: parts.join(" "), link: link("trip", v.trip.id), refs: [v.trip.id, ...[...refs].filter((r) => r !== v.trip.id).sort()] };
}

// ----------------------------------------------------------------------------------------- missing segments

function missingFinding(v: TripView, today: number): Finding | null {
  const parts: string[] = [];
  const refs = new Set<string>();
  let soonest: number | null = null;
  const travel = v.plans.filter((p) => p.kind === "flight" || p.kind === "train");
  const flights = travel.filter((p) => p.kind === "flight");
  const stays = v.plans.filter((p) => p.kind === "hotel");

  if (flights.length > 0 && v.first - today <= CHECK_LIMITS.missingReturnHorizonDays) {
    const lastTravel = Math.max(...travel.map((p) => p.endDay ?? p.startDay ?? v.first));
    const stayEnds = stays.map((s) => s.endDay).filter((d): d is number => d !== null);
    const tripEnd = Math.max(v.last, ...stayEnds);
    if (tripEnd - lastTravel >= CHECK_LIMITS.missingReturnGapDays) {
      const lastFlight = flights.reduce((a, b) => ((b.endDay ?? 0) >= (a.endDay ?? 0) ? b : a));
      parts.push(`There's no flight or train home after ${shortTitle(lastFlight.plan.title)}. The trip runs to ${dayLabel(tripEnd)}. Add it if you've booked it.`);
      refs.add(lastFlight.id); refs.add(v.trip.id);
      soonest = lastTravel;
    }
  }

  // A stay in a city nothing goes to. Needs every flight and train to name a place, and the stay a city.
  const cities = travel.map((p) => cityKey(p.plan.place));
  if (travel.length > 0 && cities.every((c) => c !== null)) {
    for (const stay of stays) {
      const place = stay.plan.place ?? "";
      const city = place.includes(",") ? cityKey(place) : null;
      if (city === null) continue;
      if (cities.some((c) => sameCity(c!, city))) continue;
      const label = place.split(",").map((s) => s.trim()).filter((s) => s.length > 0).pop()!;
      parts.push(`${shortTitle(stay.plan.title)} is in ${shortTitle(label)}, but no flight or train goes there. Add it if you've booked it.`);
      refs.add(stay.id); refs.add(v.trip.id);
      const day = stay.startDay;
      if (day !== null && (soonest === null || day < soonest)) soonest = day;
      break;
    }
  }
  if (parts.length === 0) return null;
  return { id: `missing_segment:${v.trip.id}`, check: "missing_segment", severity: severityFor(soonest, today), message: parts.join(" "), link: link("trip", v.trip.id), refs: [v.trip.id, ...[...refs].filter((r) => r !== v.trip.id).sort()] };
}

// -------------------------------------------------------------------------------------------------- receipts

function recent(receipts: CheckReceipt[], today: number): { r: CheckReceipt; day: number }[] {
  const out: { r: CheckReceipt; day: number }[] = [];
  for (const r of receipts) {
    const day = dayNumber(r.date);
    if (day === null || day > today || today - day > CHECK_LIMITS.receiptWindowDays) continue;
    out.push({ r, day });
  }
  return out;
}

function duplicateFindings(receipts: CheckReceipt[], today: number): Finding[] {
  const groups = new Map<string, { r: CheckReceipt; day: number }[]>();
  for (const e of recent(receipts, today)) {
    const key = merchantKey(e.r.merchant);
    if (key === "" || !Number.isInteger(e.r.total_minor) || e.r.total_minor < CHECK_LIMITS.duplicateMinMinor) continue;
    const k = `${key}|${e.r.date}|${e.r.currency}|${e.r.total_minor}`;
    groups.set(k, [...(groups.get(k) ?? []), e]);
  }
  const out: Finding[] = [];
  for (const entries of groups.values()) {
    if (entries.length < 2) continue;
    const ids = entries.map((e) => e.r.id).sort();
    const first = entries.slice().sort((a, b) => (a.r.id < b.r.id ? -1 : 1))[0]!;
    const message = `${shortTitle(first.r.merchant)} on ${dayLabel(first.day)} looks recorded ${entries.length === 2 ? "twice" : `${entries.length} times`} for ${moneyLabel(first.r.total_minor, first.r.currency)}. Delete the extra if it's a repeat.`;
    out.push({ id: `duplicate_receipt:${ids.join("+")}`, check: "duplicate_receipt", severity: "digest", message, link: link("receipt", ids[0]!), refs: ids });
  }
  return out;
}

/** What is wrong with a receipt's sums, as a sentence without its shop name, or null when they agree. */
function totalProblem(r: CheckReceipt): string | null {
  const total = r.total_minor;
  if (!Number.isInteger(total) || total <= 0) return null;
  const tolerance = Math.max(CHECK_LIMITS.totalToleranceFloorMinor, Math.floor(total / 50));
  const money = (n: number) => moneyLabel(n, r.currency);
  const lines = r.items ?? [];
  const sum = lines.reduce((s, l) => s + l.total_minor, 0);
  const hasSubtotal = Number.isInteger(r.subtotal_minor);
  if (lines.length > 0 && hasSubtotal && Math.abs(sum - r.subtotal_minor!) > tolerance) {
    return `the items add up to ${money(sum)}, but the subtotal says ${money(r.subtotal_minor!)}.`;
  }
  if (hasSubtotal && Number.isInteger(r.tax_minor)) {
    const parts = r.subtotal_minor! + r.tax_minor! + (r.extra_minor ?? 0);
    if (Math.abs(parts - total) > tolerance) return `the subtotal and tax come to ${money(parts)}, but the total says ${money(total)}.`;
  }
  if (lines.length > 0 && !hasSubtotal) {
    if (sum > total + tolerance) return `the items add up to ${money(sum)}, more than the total of ${money(total)}. A discount would explain it.`;
    if (Math.floor((sum * 3) / 2) + tolerance < total) return `the items add up to ${money(sum)}, well under the total of ${money(total)}. An item may be missing.`;
  }
  return null;
}

function totalFindings(receipts: CheckReceipt[], today: number): Finding[] {
  const bad = recent(receipts, today)
    .map((e) => ({ e, problem: totalProblem(e.r) }))
    .filter((x): x is { e: { r: CheckReceipt; day: number }; problem: string } => x.problem !== null)
    .sort((a, b) => (a.e.r.id < b.e.r.id ? -1 : a.e.r.id > b.e.r.id ? 1 : 0));
  if (bad.length === 0) return [];
  const ids = bad.map((x) => x.e.r.id);
  const first = bad[0]!;
  const message = bad.length === 1
    ? `${shortTitle(first.e.r.merchant)} on ${dayLabel(first.e.day)}: ${first.problem} Check the receipt.`
    : `${bad.length} receipts have totals that don't add up. The first is ${shortTitle(first.e.r.merchant)} on ${dayLabel(first.e.day)}: ${first.problem} Check them.`;
  return [{ id: `receipt_total:${ids.join("+")}`, check: "receipt_total", severity: "digest", message, link: link("receipt", ids[0]!), refs: ids }];
}

// --------------------------------------------------------------------------------------------------- recipes

const UNIT_WORDS = new Set(["g", "kg", "mg", "ml", "l", "cl", "dl", "tsp", "tbsp", "cup", "cups", "oz", "lb", "lbs", "pinch", "dash", "clove", "cloves", "can", "cans", "tin", "tins", "tbs", "teaspoon", "teaspoons", "tablespoon", "tablespoons", "gram", "grams", "litre", "litres", "slice", "slices", "bunch", "handful", "pack", "packet"]);
const FILLER_WORDS = new Set(["a", "an", "of", "the", "and", "or", "to", "for", "fresh", "chopped", "sliced", "diced", "large", "small", "medium", "ripe", "finely", "optional", "extra", "some", "about", "plus", "more"]);

/** The words that name an ingredient or an item: no numbers, units or filler, and a trailing "s" removed. */
export function foodWords(text: string): string[] {
  const out: string[] = [];
  for (const w of words(text.replace(/\([^)]*\)/g, " "))) {
    if (/^\p{N}+$/u.test(w) || /^\p{N}/u.test(w) || UNIT_WORDS.has(w) || FILLER_WORDS.has(w)) continue;
    out.push(Array.from(w).length > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.slice(0, -1) : w);
  }
  return out;
}

function onList(ingredient: string, listWords: string[][]): boolean {
  const ing = new Set(foodWords(ingredient));
  if (ing.size === 0) return false;
  return listWords.some((item) => item.length > 0 && (item.every((w) => ing.has(w)) || [...ing].every((w) => item.includes(w))));
}

function recipeFinding(recipes: CheckRecipe[], items: CheckListItem[], today: number): Finding | null {
  const listWords = items.filter((i) => i.collected !== true).map((i) => foodWords(i.name));
  const hits: { recipe: CheckRecipe; total: number; listed: number }[] = [];
  for (const recipe of recipes) {
    const added = dayNumber(recipe.added_on);
    if (added === null || added > today || today - added > CHECK_LIMITS.recipeWindowDays) continue;
    const total = recipe.ingredients.filter((i) => foodWords(i).length > 0).length;
    if (total < CHECK_LIMITS.recipeMinIngredients) continue;
    const listed = recipe.ingredients.filter((i) => foodWords(i).length > 0 && onList(i, listWords)).length;
    if (listed === total) continue;
    hits.push({ recipe, total, listed });
  }
  if (hits.length === 0) return null;
  hits.sort((a, b) => (a.recipe.id < b.recipe.id ? -1 : a.recipe.id > b.recipe.id ? 1 : 0));
  const first = hits[0]!;
  const pantry = "ClearList doesn't know what's in your cupboard, so check what you have first.";
  let message: string;
  if (hits.length > 1) {
    message = `${hits.length} recipes you saved lately have ingredients that aren't on a shopping list. ${pantry}`;
  } else if (first.listed === 0) {
    message = `${shortTitle(first.recipe.title)}: none of its ${first.total} ingredients are on a shopping list yet. ${pantry}`;
  } else {
    message = `${shortTitle(first.recipe.title)}: ${first.listed} of ${first.total} ingredients ${first.listed === 1 ? "seems" : "seem"} to be on a shopping list already. ${pantry}`;
  }
  const ids = hits.map((h) => h.recipe.id);
  return { id: `recipe_suggestion:${ids.join("+")}`, check: "recipe_suggestion", severity: "digest", message, link: link("recipe", ids[0]!), refs: ids };
}

// ------------------------------------------------------------------------------------------------------- run

const ORDER = new Map<CheckName, number>(CHECK_NAMES.map((n, i) => [n, i]));

/** Every finding for this input: urgent first, then by check, then by id. Empty when today isn't a valid day. */
export function runProactiveChecks(input: CheckInput): Finding[] {
  const today = dayNumber(input.today);
  if (today === null) return [];
  const out: Finding[] = [];
  for (const trip of input.trips ?? []) {
    const v = view(trip, today);
    if (!v) continue;
    for (const f of [overlapFinding(v, today), gapFinding(v, today), missingFinding(v, today)]) if (f) out.push(f);
  }
  out.push(...duplicateFindings(input.receipts ?? [], today));
  out.push(...totalFindings(input.receipts ?? [], today));
  const recipe = recipeFinding(input.recipes ?? [], input.list_items ?? [], today);
  if (recipe) out.push(recipe);
  return out.sort((a, b) => {
    if (a.severity !== b.severity) return a.severity === "urgent" ? -1 : 1;
    const ca = ORDER.get(a.check)!, cb = ORDER.get(b.check)!;
    if (ca !== cb) return ca - cb;
    return a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
  });
}

// ------------------------------------------------------------------------------------- server: imports and trips

export type ActionRow = { id: string; import_id?: string; kind: string; state: string; payload: Record<string, unknown>; match?: { reuse_trip_id?: string | null } | null; created_on?: string };
/** A shared trip as the server reads it: its list row and its plan rows (`grocery_lists`, `list_items`). */
export type SharedTripRows = {
  list: { id: string; name: string; event_date?: string | null; event_end_at?: string | null };
  plans: { id: string; name: string; start_at?: string | null; end_at?: string | null; day_date?: string | null; place_name?: string | null; deleted_at?: string | null }[];
};

const LIVE_STATES = new Set(["proposed", "approved", "applying", "applied"]);
const str = (v: unknown): string | undefined => (typeof v === "string" && v.length > 0 ? v : undefined);
const obj = (v: unknown): Record<string, unknown> => (v && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, unknown>) : {});

/** The input from the owner's own import actions: their trips, receipts and recipes, and nothing else. */
export function inputFromActions(rows: ActionRow[], today: string): CheckInput {
  const trips = new Map<string, CheckTrip>();
  const receipts: CheckReceipt[] = [];
  const recipes: CheckRecipe[] = [];
  for (const row of rows) {
    if (!LIVE_STATES.has(row.state)) continue;
    const p = row.payload, ids = obj(p.new_ids);
    if (row.kind === "trip.add_plans" && Array.isArray(p.plans)) {
      const key = str(row.match?.reuse_trip_id) ?? str(ids.trip) ?? `import-${row.import_id ?? row.id}`;
      const newTrip = obj(p.new_trip);
      const trip = trips.get(key) ?? { id: key, title: str(newTrip.title) ?? "your trip", plans: [] };
      trip.title = str(newTrip.title) ?? trip.title;
      trip.start_date = str(newTrip.start_date) ?? trip.start_date;
      trip.end_date = str(newTrip.end_date) ?? trip.end_date;
      const planIds = Array.isArray(ids.plans) ? ids.plans : [];
      p.plans.forEach((raw, i) => {
        const plan = obj(raw);
        const title = str(plan.title);
        if (!title) return;
        trip.plans.push({
          id: str(planIds[i]) ?? `${row.id}-${i}`, kind: str(plan.kind), title,
          starts_at: str(plan.starts_at), ends_at: str(plan.ends_at), start_date: str(plan.start_date), end_date: str(plan.end_date), place: str(plan.place),
        });
      });
      trips.set(key, trip);
    } else if (row.kind === "receipt.create") {
      const id = str(ids.receipt), merchant = str(p.merchant), date = str(p.purchased_on), currency = str(p.currency);
      if (!id || !merchant || !date || !currency || !Number.isInteger(p.total_minor)) continue;
      const items = Array.isArray(p.items) ? p.items.map((i) => ({ total_minor: Number(obj(i).total_minor) })).filter((i) => Number.isInteger(i.total_minor)) : [];
      receipts.push({ id, merchant, date, currency, total_minor: p.total_minor as number, items });
    } else if (row.kind === "recipe.create") {
      const id = str(ids.recipe), title = str(p.title);
      if (!id || !title) continue;
      recipes.push({ id, title, ingredients: Array.isArray(p.ingredients) ? p.ingredients.filter((i): i is string => typeof i === "string") : [], added_on: row.created_on });
    }
  }
  return { today, trips: [...trips.values()], receipts, recipes };
}

/** A shared trip's rows as a check trip. Plans carry no kind in the table, so it is read from the title. */
export function tripFromSharedRows(rows: SharedTripRows): CheckTrip {
  const plans: CheckPlan[] = [];
  for (const p of rows.plans) {
    if (p.deleted_at) continue;
    const startsAt = str(p.start_at), endsAt = str(p.end_at);
    plans.push({
      id: p.id, title: p.name, starts_at: startsAt, ends_at: endsAt,
      start_date: startsAt ? undefined : str(p.day_date), place: str(p.place_name),
    });
  }
  return { id: rows.list.id, title: rows.list.name, plans };
}

export type ProactiveResult = { owner_id: string; urgent: Finding[]; digest: Finding[] };

/**
 * What the notifier (S2-13) calls: one owner's findings over their own imports and the shared trips they can open,
 * split into the urgent candidates and the digest lines. Pure; the caller loads the rows, sends nothing from here,
 * and claims each send with `inbox_notify_record`. `today` is the owner's local day.
 */
export function proactiveForOwner(args: { owner_id: string; today: string; actions: ActionRow[]; shared_trips?: SharedTripRows[] }): ProactiveResult {
  const input = inputFromActions(args.actions, args.today);
  const shared = (args.shared_trips ?? []).map(tripFromSharedRows);
  const known = new Set((input.trips ?? []).map((t) => t.id));
  input.trips = [...(input.trips ?? []), ...shared.filter((t) => !known.has(t.id))];
  const findings = runProactiveChecks(input);
  return { owner_id: args.owner_id, urgent: findings.filter((f) => f.severity === "urgent"), digest: findings.filter((f) => f.severity === "digest") };
}
