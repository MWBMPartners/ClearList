/** Time zone helpers for the places and weather functions. Pure: no network, no SDK. */

import tzlookup from "./tz-lookup.js";

const ZONE_PATTERN = /^[A-Za-z][A-Za-z0-9_+-]*(\/[A-Za-z0-9_+-]+){0,2}$/;

/** True for an IANA zone the runtime knows and the database CHECK (place_tz) accepts. */
export function isTimeZone(id: unknown): id is string {
  if (typeof id !== "string" || id.length > 64 || !ZONE_PATTERN.test(id)) return false;
  try {
    new Intl.DateTimeFormat("en", { timeZone: id });
    return true;
  } catch {
    return false;
  }
}

/** The zone at a coordinate (the vendored lookup: CC0 code, ODbL boundary data, see README.md); `Etc/GMT±n` from the
 *  longitude if the lookup fails. */
export function timeZoneAt(lat: number, lng: number): string {
  try {
    const zone = tzlookup(lat, lng);
    if (isTimeZone(zone)) return zone;
  } catch { /* fall through to the longitude estimate */ }
  const hours = Math.max(-12, Math.min(14, Math.round(-lng / 15) || 0));
  return hours === 0 ? "Etc/GMT" : hours > 0 ? `Etc/GMT+${hours}` : `Etc/GMT-${-hours}`;
}

const formatters = new Map<string, Intl.DateTimeFormat>();
function formatter(timeZone: string): Intl.DateTimeFormat {
  let f = formatters.get(timeZone);
  if (!f) {
    f = new Intl.DateTimeFormat("en-US", {
      timeZone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit",
      hour: "2-digit", minute: "2-digit", second: "2-digit",
    });
    formatters.set(timeZone, f);
  }
  return f;
}

/** The wall-clock fields of an instant in a zone, as the UTC milliseconds of the same fields. */
function wallClock(ms: number, timeZone: string): number {
  const p: Record<string, number> = {};
  for (const part of formatter(timeZone).formatToParts(new Date(ms))) {
    if (part.type !== "literal") p[part.type] = Number(part.value);
  }
  return Date.UTC(p.year, p.month - 1, p.day, p.hour % 24, p.minute, p.second);
}

const pad = (n: number, width = 2) => String(n).padStart(width, "0");

/** "yyyy-MM-dd" of an instant in a zone. */
export function localDate(instant: Date | number, timeZone: string): string {
  const d = new Date(wallClock(typeof instant === "number" ? instant : instant.getTime(), timeZone));
  return `${pad(d.getUTCFullYear(), 4)}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}`;
}

/** The UTC instant of local midnight on [date] ("yyyy-MM-dd") in [timeZone]. The offset is corrected twice, so
 *  days around a DST change come out right. */
export function startOfLocalDay(date: string, timeZone: string): Date {
  const [y, m, d] = date.split("-").map(Number);
  const wall = Date.UTC(y, m - 1, d);
  const offsetAt = (ms: number) => wallClock(ms, timeZone) - Math.floor(ms / 1000) * 1000;
  const first = wall - offsetAt(wall);
  return new Date(wall - offsetAt(first));
}

/** [date] ("yyyy-MM-dd") moved by [n] calendar days. */
export function addDays(date: string, n: number): string {
  const [y, m, d] = date.split("-").map(Number);
  const moved = new Date(Date.UTC(y, m - 1, d + n));
  return `${pad(moved.getUTCFullYear(), 4)}-${pad(moved.getUTCMonth() + 1)}-${pad(moved.getUTCDate())}`;
}

/** True for a real calendar date written "yyyy-MM-dd". */
export function isDate(value: unknown): value is string {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  return addDays(value, 0) === value;
}
