/**
 * What kind of thing a captured booking is (V2 brief §2.8): the server's twin of the apps' BookingShape
 * (ios/Clearlist/UtilitiesBookingShape.swift, Android BookingShape.kt), with the same answers on
 * ios/ClearlistTests/BookingShapeVectors.json. Every answer is a suggestion; nothing is filed here. Pure: no network,
 * no clock. The input may be anything: a wrong-typed field is read as missing. The worker's answer is stored by details.ts;
 * the app runs its own again, with the trips only it knows.
 */

export type ShapeChoice = { kind: "joinTrip" | "newTrip" | "event"; tripId?: string };

export type ShapeCalendar = {
  title?: string;
  startDate: string;
  startTime?: string;
  startZone?: string;
  endDate?: string;
  endTime?: string;
  endZone?: string;
  place?: string;
  allDay: boolean;
  /** Whether an end was printed; nothing is filled in when it wasn't. */
  endKnown: boolean;
};

export type ShapeResult = {
  decision: "joinTrip" | "newTrip" | "event" | "ask";
  tripId?: string;
  reason: string;
  /** Ranked, best first; only for `ask`. */
  choices?: ShapeChoice[];
  calendar?: ShapeCalendar;
  /** What was wrong with the input and therefore left out. */
  problems: string[];
};

const MULTI_DAY_MINUTES = 720;
const MAX_SPAN_DAYS = 366;
const MAX_TITLE = 200;
const MAX_TRIP_CHOICES = 3;
const MAX_TRIPS = 500;

const TYPES = [
  "flight", "train", "coach", "ferry", "hotel", "carHire", "concert", "theatre", "sport", "cinema", "restaurant",
  "appointment", "delivery", "other",
];
const TRANSPORT = ["flight", "train", "coach", "ferry"];
const STAY = ["hotel", "carHire"];

type Item = {
  startDay: number;
  startMinute?: number;
  startZone?: string;
  endDay?: number;
  endMinute?: number;
  endZone?: string;
};

type Trip = { id: string; start: number; end: number; matches: boolean; hasPlaces: boolean };

export function classifyBooking(input: unknown): ShapeResult {
  const root = record(input);
  const type = TYPES.includes(root.type as string) ? root.type as string : "other";
  const transport = TRANSPORT.includes(type), stay = STAY.includes(type);
  const problems: string[] = [];
  const item = readItem(record(root.start), record(root.end), problems);
  const itemPlaces = placeWords([root.place, root.endPlace]);
  const trips = readTrips(root.trips, itemPlaces, problems);

  if (!item) {
    const rest = (transport || stay ? ["newTrip", "event"] : ["event", "newTrip"]) as ShapeChoice["kind"][];
    const choices = [...joins(trips.filter((t) => t.matches)), ...rest.map((kind) => ({ kind }))];
    return { decision: "ask", reason: "noDate", choices, problems };
  }
  const calendar = calendarEntry(root, item);
  const answer = (decision: ShapeResult["decision"], reason: string, tripId?: string): ShapeResult =>
    ({ decision, ...(tripId === undefined ? {} : { tripId }), reason, calendar, problems });
  const ask = (reason: string, choices: ShapeChoice[]): ShapeResult =>
    ({ decision: "ask", reason, choices, calendar, problems });

  const multiDay = isMultiDay(item, transport, stay);
  const fallback: ShapeChoice = { kind: multiDay || transport ? "newTrip" : "event" };
  const first = Math.min(item.startDay, item.endDay ?? item.startDay);
  const last = Math.max(item.startDay, item.endDay ?? item.startDay);
  // A delivery goes to an address, so it belongs to a trip only when the place says so.
  const possible = type === "delivery" ? trips.filter((t) => t.matches) : trips;

  let covering = possible.filter((t) => t.start <= first && t.end >= last);
  if (covering.some((t) => t.matches)) covering = covering.filter((t) => t.matches);
  if (covering.length > 1) return ask("severalTripsFit", [...joins(covering), fallback]);
  if (covering.length === 1) {
    const trip = covering[0];
    if (!trip.matches && trip.hasPlaces && itemPlaces.length > 0) {
      return ask("placeDiffers", [{ kind: "joinTrip", tripId: trip.id }, fallback]);
    }
    return answer("joinTrip", trip.matches ? "daysAndPlace" : "daysCover", trip.id);
  }

  // Partly inside a trip's days, or the day before or after a trip to the same place.
  const near = possible.filter((t) => {
    const overlaps = first <= t.end && last >= t.start;
    const adjacent = first === t.end + 1 || last === t.start - 1;
    return overlaps || (adjacent && t.matches);
  });
  if (near.length > 0) return ask("nearTrip", [...joins(near), fallback]);

  const tripOrEvent: ShapeChoice[] = [{ kind: "newTrip" }, { kind: "event" }];
  if (stay && item.endDay === undefined) return ask("noEndDate", tripOrEvent);
  if (transport) return ask("oneWayTravel", tripOrEvent);
  if (multiDay) return answer("newTrip", "multiDay");
  return answer("event", type === "delivery" ? "delivery" : "shortItem");
}

// Reading

function record(value: unknown): Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : {};
}

/** "YYYY-MM-DD", a real date in 1900...2100, as days since 1970-01-01. */
function civilDay(text: unknown): number | undefined {
  if (typeof text !== "string") return undefined;
  const match = /^([0-9]{4})-([0-9]{2})-([0-9]{2})$/.exec(text);
  if (!match) return undefined;
  const [year, month, date] = [Number(match[1]), Number(match[2]), Number(match[3])];
  if (year < 1900 || year > 2100) return undefined;
  const at = new Date(Date.UTC(year, month - 1, date));
  return at.getUTCMonth() === month - 1 && at.getUTCDate() === date ? at.getTime() / 86_400_000 : undefined;
}

const dayText = (day: number) => new Date(day * 86_400_000).toISOString().slice(0, 10);

/** "HH:MM" from 00:00 to 23:59, as minutes after midnight. */
function clockMinutes(text: unknown): number | undefined {
  if (typeof text !== "string") return undefined;
  const match = /^([01][0-9]|2[0-3]):([0-5][0-9])$/.exec(text);
  return match ? Number(match[1]) * 60 + Number(match[2]) : undefined;
}

const clockText = (minute: number) =>
  `${String(Math.floor(minute / 60)).padStart(2, "0")}:${String(minute % 60).padStart(2, "0")}`;

const formatters = new Map<string, Intl.DateTimeFormat | null>();
function formatter(zone: string): Intl.DateTimeFormat | null {
  let found = formatters.get(zone);
  if (found === undefined) {
    try {
      found = new Intl.DateTimeFormat("en-US", {
        timeZone: zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit",
        hour: "2-digit", minute: "2-digit", second: "2-digit",
      });
    } catch {
      found = null;
    }
    formatters.set(zone, found);
  }
  return found;
}

/** An IANA name the runtime knows ("Area/Place", or "UTC"): no offsets or abbreviations. */
function isZone(text: string): boolean {
  if (text === "UTC") return true;
  if (text.length > 64 || !/^[A-Z][A-Za-z0-9_+-]*(\/[A-Z][A-Za-z0-9_+-]*)+$/.test(text)) return false;
  // Intl reads "Europe/LONDON" as London; the apps' zone databases don't, so neither does this.
  const found = formatter(text)?.resolvedOptions().timeZone;
  return found !== undefined && (found === text || found.toLowerCase() !== text.toLowerCase());
}

function offset(at: number, zone: string): number {
  const parts: Record<string, number> = {};
  for (const part of formatter(zone)!.formatToParts(new Date(at * 1000))) parts[part.type] = Number(part.value);
  return Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute, parts.second) / 1000 - at;
}

/** The instant of a local time (both in seconds): the earlier one when the clocks repeat it, and one hour later on the
 *  clock when they skip it. */
function instant(local: number, zone: string): number {
  const before = offset(local - 86_400, zone), after = offset(local + 86_400, zone);
  const valid = [local - before, local - after].filter((at) => offset(at, zone) === local - at);
  return valid.length > 0 ? Math.min(...valid) : local - before;
}

/** The time from start to end: between instants when both ends name a zone, else on the printed clock. */
function minutesBetween(item: Item, start: number, endDay: number, end: number): number {
  const from = item.startDay * 1440 + start, to = endDay * 1440 + end;
  if (item.startZone === undefined || item.endZone === undefined) return to - from;
  // Whole minutes toward zero, as the apps' integers divide (old zones have offsets with seconds).
  return Math.trunc((instant(to * 60, item.endZone) - instant(from * 60, item.startZone)) / 60);
}

/** The dates and times that can be believed; nothing with no usable start date. */
function readItem(start: Record<string, unknown>, end: Record<string, unknown>, problems: string[]): Item | undefined {
  const present = (value: unknown) => value !== undefined && value !== null;
  const part = (value: unknown, problem: string, parse: (v: unknown) => number | undefined) => {
    const parsed = parse(value);
    if (present(value) && parsed === undefined) problems.push(problem);
    return parsed;
  };
  const zone = (value: unknown, problem: string) => {
    if (typeof value === "string" && isZone(value)) return value;
    if (present(value)) problems.push(problem);
    return undefined;
  };
  const startDay = part(start.date, "badStartDate", civilDay);
  const startMinute = part(start.time, "badStartTime", clockMinutes);
  const startZone = zone(start.zone, "badStartZone");
  let endDay = part(end.date, "badEndDate", civilDay);
  let endMinute = part(end.time, "badEndTime", clockMinutes);
  const endZone = zone(end.zone, "badEndZone");
  if (startDay === undefined) return undefined;
  // A printed end time with no end date is that day, or the next morning when it is earlier than the start.
  if (!present(end.date) && endMinute !== undefined) {
    if (startMinute !== undefined) endDay = endMinute < startMinute ? startDay + 1 : startDay;
    else endMinute = undefined;
  }
  if (endDay === undefined) endMinute = undefined;
  const item: Item = { startDay, startMinute, startZone, endDay, endMinute, endZone };
  if (endDay !== undefined) {
    // With both zones the instants decide (a flight across the date line lands on an earlier date).
    const backwards = startMinute !== undefined && endMinute !== undefined
      ? minutesBetween(item, startMinute, endDay, endMinute) < 0
      : endDay < startDay;
    const tooLong = Math.abs(endDay - startDay) > MAX_SPAN_DAYS;
    if (tooLong || backwards) {
      problems.push(tooLong ? "spanTooLong" : "endBeforeStart");
      item.endDay = undefined;
      item.endMinute = undefined;
    }
  }
  return item;
}

function isMultiDay(item: Item, transport: boolean, stay: boolean): boolean {
  const { startDay, startMinute, endDay, endMinute } = item;
  if (endDay === undefined || endDay === startDay) return false;
  if (startMinute !== undefined && endMinute !== undefined) {
    return minutesBetween(item, startMinute, endDay, endMinute) > MULTI_DAY_MINUTES;
  }
  // Without both times the length isn't known. Two midnights apart is surely long enough; one is for a hotel or a hire
  // car, and for whole days that aren't travel (an overnight journey alone is not a trip).
  if (Math.abs(endDay - startDay) > 1 || stay) return true;
  return startMinute === undefined && endMinute === undefined && !transport;
}

// Trips and places

/** The usable trips, best first: the right place, then the shortest, the earliest, the id. */
function readTrips(value: unknown, itemPlaces: string[], problems: string[]): Trip[] {
  const read: Trip[] = [];
  const seen = new Set<string>();
  let bad = false;
  for (const raw of Array.isArray(value) ? value.slice(0, MAX_TRIPS) : []) {
    const trip = record(raw);
    const start = civilDay(trip.start), end = civilDay(trip.end);
    if (start === undefined || end === undefined || end < start || typeof trip.id !== "string" || trip.id === "") {
      bad = true;
      continue;
    }
    // Each trip once, the first as given.
    if (seen.has(trip.id)) continue;
    seen.add(trip.id);
    const places = (Array.isArray(trip.places) ? trip.places : []).map(words).filter((p) => p !== "");
    const matches = places.some((place) => itemPlaces.some((item) => samePlace(item, place)));
    read.push({ id: trip.id, start, end, matches, hasPlaces: places.length > 0 });
  }
  if (bad) problems.push("badTrip");
  return read.sort((a, b) =>
    Number(b.matches) - Number(a.matches) || (a.end - a.start) - (b.end - b.start) || a.start - b.start ||
    byCodePoint(a.id, b.id)
  );
}

/** The order the apps sort ids in; `<` compares UTF-16 units. */
function byCodePoint(a: string, b: string): number {
  const x = [...a], y = [...b];
  for (let i = 0; i < Math.min(x.length, y.length); i++) {
    if (x[i] !== y[i]) return x[i].codePointAt(0)! - y[i].codePointAt(0)!;
  }
  return x.length - y.length;
}

const joins = (trips: Trip[]): ShapeChoice[] =>
  trips.slice(0, MAX_TRIP_CHOICES).map((trip) => ({ kind: "joinTrip", tripId: trip.id }));

function placeWords(places: unknown[]): string[] {
  return places.flatMap((place) => [record(place).name, record(place).city]).map(words).filter((p) => p !== "");
}

/** Lower case with no accents, runs of anything but letters and digits as one space. */
function words(text: unknown): string {
  if (typeof text !== "string") return "";
  return [...text].slice(0, MAX_TITLE).join("").normalize("NFD").toLowerCase()
    // Only some languages' lower-casing writes a final sigma: one form, so the three agree.
    .replaceAll("ς", "σ")
    .replace(/\p{M}/gu, "")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();
}

/** The same words, or one name holding the other as whole words ("Paris" and "Paris Gare du Nord"). */
function samePlace(a: string, b: string): boolean {
  if (a === b) return true;
  const [short, long] = [...a].length <= [...b].length ? [a, b] : [b, a];
  return [...short].length >= 3 && ` ${long} `.includes(` ${short} `);
}

// Calendar entry

function calendarEntry(root: Record<string, unknown>, item: Item): ShapeCalendar {
  const place = record(root.place);
  const name = clean(place.name), city = clean(place.city);
  const where = name !== undefined && city !== undefined && !samePlace(words(name), words(city))
    ? `${name}, ${city}`
    : name ?? city;
  const allDay = item.startMinute === undefined;
  const entry: ShapeCalendar = {
    title: clean(root.title),
    startDate: dayText(item.startDay),
    startTime: item.startMinute === undefined ? undefined : clockText(item.startMinute),
    startZone: item.startZone,
    endDate: item.endDay === undefined ? undefined : dayText(item.endDay),
    endTime: allDay || item.endMinute === undefined ? undefined : clockText(item.endMinute),
    endZone: item.endZone,
    place: where,
    allDay,
    endKnown: item.endDay !== undefined && (allDay || item.endMinute !== undefined),
  };
  // Absent, not undefined, so the entry reads the same as the apps'.
  return Object.fromEntries(Object.entries(entry).filter(([, v]) => v !== undefined)) as ShapeCalendar;
}

/** Text for a calendar field: no control or direction-override characters, single spaces, at most `MAX_TITLE`. */
function clean(text: unknown): string | undefined {
  if (typeof text !== "string") return undefined;
  const out: string[] = [];
  let gap = false;
  for (const char of text) {
    const v = char.codePointAt(0)!;
    if (v <= 0x20 || (v >= 0x7f && v <= 0xa0) || (v >= 0x2028 && v <= 0x202e) || (v >= 0x2066 && v <= 0x2069)) {
      gap = true;
      continue;
    }
    if (gap && out.length > 0) {
      if (out.length + 1 >= MAX_TITLE) break;
      out.push(" ");
    }
    gap = false;
    out.push(char);
    if (out.length >= MAX_TITLE) break;
  }
  return out.length === 0 ? undefined : out.join("");
}
