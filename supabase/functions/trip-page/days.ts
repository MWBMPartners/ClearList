/** Pure zones and days for the trip page (M4's EventRange.days and M5 §5's zone rule). */

// The format M5 constrains `place_tz` to (20261107150000_trips.sql:67-69), plus the 64-character bound.
const ZONE_FORMAT = /^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+){0,2}$/;
const TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;
export const MAX_DAYS = 92;

const formatters = new Map<string, Intl.DateTimeFormat | null>();

function formatter(zone: string): Intl.DateTimeFormat | null {
  const cached = formatters.get(zone);
  if (cached !== undefined) return cached;
  let made: Intl.DateTimeFormat | null = null;
  if (zone.length <= 64 && ZONE_FORMAT.test(zone)) {
    try {
      made = new Intl.DateTimeFormat("en-US", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit" });
    } catch {
      made = null;
    }
  }
  formatters.set(zone, made);
  return made;
}

/** Whether [zone] is a zone name the page may use. */
export function validZone(zone: unknown): zone is string {
  return typeof zone === "string" && formatter(zone) !== null;
}

/** [value] as a UTC instant, or null when it isn't a whole-second `Z` timestamp. */
export function instant(value: unknown): Date | null {
  if (typeof value !== "string" || !TIMESTAMP.test(value)) return null;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : date;
}

const UTC_FORMATTER = new Intl.DateTimeFormat("en-US", { timeZone: "UTC", year: "numeric", month: "2-digit", day: "2-digit" });

/** `YYYY-MM-DD` of [at] on the calendar of [zone] (UTC when null). Built from the formatter's parts, never a locale string. */
export function localDate(at: Date, zone: string | null): string {
  const parts = (zone === null ? UTC_FORMATTER : formatter(zone) ?? UTC_FORMATTER).formatToParts(at);
  const part = (type: string) => parts.find(p => p.type === type)?.value ?? "";
  return `${part("year").padStart(4, "0")}-${part("month")}-${part("day")}`;
}

/** Every local date from [start] to [end ?? start], inclusive, at most [limit]; none without a valid start. */
export function nodeDays(start: unknown, end: unknown, zone: string | null, limit: number = MAX_DAYS): string[] {
  const from = instant(start);
  if (from === null) return [];
  const first = localDate(from, zone);
  const last = localDate(instant(end) ?? from, zone);
  const days = [first];
  let cursor = Date.UTC(Number(first.slice(0, 4)), Number(first.slice(5, 7)) - 1, Number(first.slice(8, 10)));
  while (days.length < limit) {
    cursor += 86_400_000;
    const next = new Date(cursor).toISOString().slice(0, 10);
    if (next > last) break;
    days.push(next);
  }
  return days;
}
