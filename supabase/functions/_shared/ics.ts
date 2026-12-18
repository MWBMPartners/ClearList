// The ICS (RFC 5545) reader for the Smart Inbox (docs/universal-inbox/PARSERS.md §1, S2-10): a calendar file's VEVENTs as
// raw booking drafts of `kind: "event"`, in the shape the booking schema returns, and the evidence text they rest on, so
// the one validator (schemas.ts) checks them as it checks a model's reply and `proposeBookings` makes the
// `trip.add_plans` action. Pure and bounded: no network, no model, no database, no clock (the capture's instant and zone
// come in), no logs; the same input always gives the same output. Personal data is never read: attendees, organizers,
// contacts, attachments, descriptions, links and `X-` properties are skipped before they reach a draft or the evidence.
//
// Every loop below is bounded by LIMITS. Recurrence is never expanded: the first occurrence is the plan and the import is
// flagged `recurrence_ignored`. A time with no resolvable zone is read in the capture's zone and flagged `zone_assumed`.

import { decodeEntities } from "../link-preview/parse.ts";
import { cleanText } from "./notice-text.ts";
import { ianaZone } from "./inbox/schemas.ts";

/** `durationDays` (S2-18, P1-L9): a `DURATION` longer than this is read as no end. A huge one threw a `RangeError` (an
 *  invalid date), which sent the calendar to the model at the sharer's cost. */
export const ICS_LIMITS = { chars: 100_000, lines: 5_000, value: 1_000, events: 50, plans: 20, title: 200, place: 300, durationDays: 366 } as const;

export type IcsFlag = "zone_assumed" | "recurrence_ignored" | "truncated";
type RawEndpoint = { date: string; time: string; quote: string; place: string; time_zone: string; offset: string };
export type IcsBooking = {
  kind: "event"; title: string; reference: ""; number: ""; start: RawEndpoint; end: RawEndpoint;
  price: { amount: null; currency: ""; quote: "" };
};
export type IcsRead =
  /** `uids`: the UID of each returned event that has one, at most 50, each at most 255 characters: the keys a later
   *  cancellation or update of the same calendar entry is matched by (CONTRACT §15; hashed, never stored raw). */
  | { kind: "events"; bookings: IcsBooking[]; evidence: string; flags: IcsFlag[]; uids: string[] }
  /** A cancellation notice (`METHOD:CANCEL`, or every event `STATUS:CANCELLED`), for reconciliation (CONTRACT §15): no
   *  plan. `uid_present`: an event names its UID. `uids`: the UIDs it names (at most 50, each at most 255 characters). */
  | { kind: "notice"; notice: { kind: "cancellation"; uid_present: boolean; uids: string[] } };

// ---------------------------------------------------------------- detection and lexing

const stripBom = (text: string) => (text.charCodeAt(0) === 0xfeff ? text.slice(1) : text);

/** Whether `text` is a calendar: its first non-blank line is `BEGIN:VCALENDAR` (any case) and it holds `END:VCALENDAR`. */
export function looksLikeIcs(text: string | null | undefined): text is string {
  if (typeof text !== "string" || text.length < 30) return false;
  const body = stripBom(text);
  const first = /^\s*([^\r\n]*)/.exec(body)?.[1] ?? "";
  return first.trim().toUpperCase() === "BEGIN:VCALENDAR" && /^END:VCALENDAR\s*$/im.test(body);
}

type Line = { name: string; params: Record<string, string>; value: string };

/** `name *(";" param "=" value) ":" value`; a parameter value may be quoted and then may hold `;`, `:` and `,`. */
function parseLine(line: string): Line | null {
  let quoted = false, colon = -1;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (ch === '"') quoted = !quoted;
    else if (ch === ":" && !quoted) { colon = i; break; }
  }
  if (colon < 1) return null;
  const head = line.slice(0, colon);
  const parts: string[] = [];
  let cur = "";
  quoted = false;
  for (const ch of head) {
    if (ch === '"') quoted = !quoted;
    if (ch === ";" && !quoted) { parts.push(cur); cur = ""; } else cur += ch;
  }
  parts.push(cur);
  const name = parts[0].trim().toUpperCase();
  if (!/^[A-Z0-9-]+$/.test(name)) return null;
  const params: Record<string, string> = {};
  for (const p of parts.slice(1)) {
    const eq = p.indexOf("=");
    if (eq < 1) continue;
    params[p.slice(0, eq).trim().toUpperCase()] = p.slice(eq + 1).trim().replace(/^"(.*)"$/s, "$1");
  }
  return { name, params, value: line.slice(colon + 1).slice(0, ICS_LIMITS.value) };
}

/** A text value (`SUMMARY`, `LOCATION`): `\\`, `\;`, `\,` and `\n` unescaped (a break becomes a space), tags removed, entities
 *  decoded, control, hidden and bidi characters removed, whitespace collapsed, cut at `max`. */
function textValue(raw: string, max: number): string {
  const unescaped = raw.replace(/\\([\\;,nN])/g, (_, c: string) => (c === "n" || c === "N" ? " " : c));
  return cleanText(decodeEntities(unescaped.replace(/<[^>]*>/g, " "))).slice(0, max).trim();
}

// ---------------------------------------------------------------- dates, times and zones

const DAY_MS = 86_400_000;
const pad = (n: number, w = 2) => String(n).padStart(w, "0");
const isoDay = (ms: number) => new Date(ms).toISOString().slice(0, 10);

const formatters = new Map<string, Intl.DateTimeFormat>();
function wallIn(ms: number, zone: string): { date: string; time: string; epochSeconds: number } {
  let f = formatters.get(zone);
  if (!f) {
    f = new Intl.DateTimeFormat("en-GB", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit" });
    formatters.set(zone, f);
  }
  const parts = f.formatToParts(new Date(ms));
  const g = (t: string) => Number(parts.find((p) => p.type === t)?.value ?? 0);
  const shown = Date.UTC(g("year"), g("month") - 1, g("day"), g("hour"), g("minute"), g("second"));
  return { date: `${pad(g("year"), 4)}-${pad(g("month"))}-${pad(g("day"))}`, time: `${pad(g("hour"))}:${pad(g("minute"))}`, epochSeconds: shown / 1000 };
}
/** `zone`'s offset from UTC at the instant `ms`, in ms. */
const offsetMs = (ms: number, zone: string) => wallIn(ms, zone).epochSeconds * 1000 - Math.floor(ms / 1000) * 1000;

/** The instant of a local wall time in `zone`. A time that doesn't exist (a spring-forward gap) moves forward by the length
 *  of the gap; an ambiguous one (a fall-back hour) is its first occurrence (RFC 5545 §3.3.5). */
export function localToInstant(localMs: number, zone: string): number {
  const before = offsetMs(localMs - DAY_MS, zone), after = offsetMs(localMs + DAY_MS, zone);
  const valid: number[] = [];
  for (const off of new Set([before, after])) {
    const candidate = localMs - off;
    if (offsetMs(candidate, zone) === off) valid.push(candidate);
  }
  return valid.length > 0 ? Math.min(...valid) : localMs - before;
}

/** "+01:00" for `zone` at the instant `ms`. */
function offsetText(ms: number, zone: string): string {
  const minutes = Math.round(offsetMs(ms, zone) / 60_000);
  const abs = Math.abs(minutes);
  return `${minutes < 0 ? "-" : "+"}${pad(Math.floor(abs / 60))}:${pad(abs % 60)}`;
}

/** A zone name as the validator reads one, else its last `Area/City` part (`/mozilla.org/20050126_1/Europe/Paris`), else null. */
export function resolveZone(tzid: string | undefined): string | null {
  if (!tzid) return null;
  const direct = ianaZone(tzid);
  if (direct) return direct;
  const segments = tzid.split("/").filter(Boolean);
  for (const n of [3, 2]) {
    if (segments.length < n) continue;
    const zone = ianaZone(segments.slice(-n).join("/"));
    if (zone) return zone;
  }
  return null;
}

type Moment =
  | { allDay: true; day: string; ms: number }
  | { allDay: false; ms: number; zone: string | null; assumed: boolean };

function dayMs(y: number, m: number, d: number): number | null {
  const ms = Date.UTC(y, m - 1, d);
  const back = new Date(ms);
  return back.getUTCFullYear() === y && back.getUTCMonth() === m - 1 && back.getUTCDate() === d ? ms : null;
}

/** One `DTSTART` or `DTEND`: a day, or an instant (UTC; or local in its `TZID`; or floating, read in the capture's zone). */
function momentOf(line: Line, captureZone: string, defaultZone: string | null = null): Moment | null {
  const v = line.value.trim();
  const date = /^(\d{4})(\d{2})(\d{2})$/.exec(v);
  if (date && (line.params.VALUE === undefined || line.params.VALUE.toUpperCase() === "DATE")) {
    const ms = dayMs(Number(date[1]), Number(date[2]), Number(date[3]));
    return ms === null ? null : { allDay: true, day: isoDay(ms), ms };
  }
  const dt = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(Z?)$/.exec(v);
  if (!dt || (line.params.VALUE !== undefined && line.params.VALUE.toUpperCase() !== "DATE-TIME")) return null;
  const [y, mo, d, h, mi, s] = dt.slice(1, 7).map(Number);
  if (dayMs(y, mo, d) === null || h > 23 || mi > 59 || s > 60) return null;
  const local = Date.UTC(y, mo - 1, d, h, mi, Math.min(s, 59));
  if (dt[7] === "Z") return { allDay: false, ms: local, zone: null, assumed: false };
  const zone = resolveZone(line.params.TZID);
  if (zone) return { allDay: false, ms: localToInstant(local, zone), zone, assumed: false };
  // A floating time, or a TZID nobody can resolve: the local time in the zone the end shares with the start, else the capture's.
  const use = line.params.TZID === undefined ? defaultZone ?? captureZone : captureZone;
  return { allDay: false, ms: localToInstant(local, use), zone: null, assumed: true };
}

/** An RFC 5545 `DURATION` in ms (`P1W`, `P2D`, `PT1H30M`, ...); null when it isn't one or is negative or zero. */
function durationMs(value: string): number | null {
  const m = /^([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$/.exec(value.trim().toUpperCase());
  if (!m || m[1] === "-" || m.slice(2).every((x) => x === undefined)) return null;
  const n = (i: number) => Number(m[i] ?? 0);
  const total = ((n(2) * 7 + n(3)) * 24 * 3600 + n(4) * 3600 + n(5) * 60 + n(6)) * 1000;
  return total > 0 && total <= ICS_LIMITS.durationDays * DAY_MS ? total : null;
}

// ---------------------------------------------------------------- events

type Props = Map<string, Line[]>;
type Parsed = { props: Props };

/** The endpoint of an instant, written in `zone`: the event's own zone when it is known and the event prints a place (so the
 *  validator keeps `time_zone`, which must rest on a place), else the capture's. The offset is written, so the plan keeps
 *  the exact instant. Both ends of one event use one zone. */
function endpointOf(ms: number, zone: string, place: string, named: boolean): RawEndpoint {
  const wall = wallIn(ms, zone);
  const offset = offsetText(ms, zone);
  return { date: wall.date, time: wall.time, quote: `${wall.date} ${wall.time} ${offset}`, place, time_zone: named && place !== "" ? zone : "", offset };
}
const dayEndpoint = (day: string, place: string): RawEndpoint => ({ date: day, time: "", quote: day, place, time_zone: "", offset: "" });
const NONE: RawEndpoint = { date: "", time: "", quote: "", place: "", time_zone: "", offset: "" };

type Event = { sort: number; booking: IcsBooking; lines: string[]; assumed: boolean; recurring: boolean; uid: string };

/** The event's UID, trimmed (empty when it has none or it is longer than 255 characters). */
const uidOf = (p: Parsed): string => { const u = p.props.get("UID")?.[0]?.value.trim() ?? ""; return u.length <= 255 ? u : ""; };
const uniqueUids = (uids: string[]) => [...new Set(uids.filter((u) => u !== ""))].slice(0, 50);

function eventOf(p: Parsed, captureZone: string): Event | null {
  const first = (name: string) => p.props.get(name)?.[0];
  const startLine = first("DTSTART");
  if (!startLine) return null;
  const start = momentOf(startLine, captureZone);
  if (!start) return null;
  const title = textValue(first("SUMMARY")?.value ?? "", ICS_LIMITS.title);
  const place = textValue(first("LOCATION")?.value ?? "", ICS_LIMITS.place);
  const recurring = ["RRULE", "RDATE", "EXDATE"].some((n) => p.props.has(n));

  let assumed = !start.allDay && start.assumed;
  let from: RawEndpoint, to: RawEndpoint = NONE;
  const endLine = first("DTEND"), durLine = first("DURATION");
  if (start.allDay) {
    from = dayEndpoint(start.day, place);
    // A day's DTEND is exclusive: the plan ends the day before. A day with no end is one day.
    const end = endLine ? momentOf(endLine, captureZone) : null;
    if (end?.allDay) {
      const last = isoDay(end.ms - DAY_MS);
      if (last !== start.day) to = dayEndpoint(last, "");
    } else if (!endLine && durLine) {
      const days = /^\+?P(?:(\d+)W)?(?:(\d+)D)?$/.exec(durLine.value.trim().toUpperCase());
      const n = days ? Number(days[1] ?? 0) * 7 + Number(days[2] ?? 0) : 0;
      if (n > 1 && n <= ICS_LIMITS.durationDays) to = dayEndpoint(isoDay(start.ms + (n - 1) * DAY_MS), "");
    }
  } else {
    const named = start.zone !== null && place !== "";
    const zone = named ? start.zone! : captureZone;
    from = endpointOf(start.ms, zone, place, named);
    let endMs: number | null = null;
    if (endLine) {
      const end = momentOf(endLine, captureZone, start.zone);
      if (end && !end.allDay) { endMs = end.ms; assumed ||= end.assumed; }
    } else if (durLine) {
      const d = durationMs(durLine.value);
      if (d !== null) endMs = start.ms + d;
    }
    // An end before the start is kept: the validator drops it and records `end_before_start`.
    if (endMs !== null && endMs !== start.ms) to = endpointOf(endMs, zone, "", false);
  }

  const lines = [`Event: ${title || "Event"}`];
  lines.push(`Starts: ${[from.quote, place].filter(Boolean).join(" ")}`);
  if (to.quote) lines.push(`Ends: ${to.quote}`);
  return {
    sort: start.ms, assumed, recurring, lines, uid: uidOf(p),
    booking: { kind: "event", title: title || "Event", reference: "", number: "", start: from, end: to, price: { amount: null, currency: "", quote: "" } },
  };
}

/**
 * Reads a calendar text. `captureZone` is the capture's IANA zone (an unknown one is read as UTC). Null when `text` isn't
 * a calendar or holds no `VEVENT` with a readable start.
 */
export function readIcs(text: string | null | undefined, ctx: { timeZone: string }): IcsRead | null {
  if (!looksLikeIcs(text)) return null;
  const captureZone = ianaZone(ctx.timeZone) ?? "UTC";
  const flags = new Set<IcsFlag>();
  let body = stripBom(text);
  if (body.length > ICS_LIMITS.chars) { body = body.slice(0, ICS_LIMITS.chars); flags.add("truncated"); }

  // Unfold (a line that starts with a space or a tab continues the one before it), then read the content lines.
  const unfolded: string[] = [];
  for (const raw of body.split(/\r\n|\n|\r/)) {
    if ((raw.startsWith(" ") || raw.startsWith("\t")) && unfolded.length > 0) unfolded[unfolded.length - 1] += raw.slice(1);
    else unfolded.push(raw);
  }
  if (unfolded.length > ICS_LIMITS.lines) { unfolded.length = ICS_LIMITS.lines; flags.add("truncated"); }

  const stack: string[] = [];
  let method = "";
  let current: Parsed | null = null;
  let seen = 0, cancelled = false, anyUid = false;
  const noticeUids: string[] = [];
  const events: Event[] = [];
  for (const raw of unfolded) {
    if (raw.trim() === "") continue;
    const line = parseLine(raw);
    if (!line) continue;
    if (line.name === "BEGIN") {
      const name = line.value.trim().toUpperCase();
      stack.push(name);
      if (name === "VEVENT" && stack.length === 2 && stack[0] === "VCALENDAR") current = { props: new Map() };
      continue;
    }
    if (line.name === "END") {
      const name = line.value.trim().toUpperCase();
      if (name === "VEVENT" && current && stack[stack.length - 1] === "VEVENT") {
        const p = current;
        current = null;
        seen++;
        anyUid ||= (p.props.get("UID")?.[0]?.value.trim() ?? "") !== "";
        if (seen <= ICS_LIMITS.events) noticeUids.push(uidOf(p));
        if (seen > ICS_LIMITS.events) flags.add("truncated");
        else if (!p.props.has("RECURRENCE-ID")) {
          const status = p.props.get("STATUS")?.[0]?.value.trim().toUpperCase();
          if (status === "CANCELLED") cancelled = true;
          else { const e = eventOf(p, captureZone); if (e) events.push(e); }
        }
      }
      if (stack.length > 0) stack.pop();
      continue;
    }
    const top = stack[stack.length - 1];
    if (top === "VCALENDAR" && line.name === "METHOD") method = line.value.trim().toUpperCase();
    else if (top === "VEVENT" && current) {
      if (!["DTSTART", "DTEND", "DURATION", "SUMMARY", "LOCATION", "STATUS", "UID", "RRULE", "RDATE", "EXDATE", "RECURRENCE-ID"].includes(line.name)) continue;
      const list = current.props.get(line.name) ?? [];
      list.push(line);
      current.props.set(line.name, list);
    }
  }

  if (method === "CANCEL" || (cancelled && events.length === 0)) {
    return { kind: "notice", notice: { kind: "cancellation", uid_present: anyUid, uids: uniqueUids(noticeUids) } };
  }
  if (events.length === 0) return null;
  events.sort((a, b) => a.sort - b.sort);
  if (events.length > ICS_LIMITS.plans) flags.add("truncated");
  const kept = events.slice(0, ICS_LIMITS.plans);
  if (kept.some((e) => e.assumed)) flags.add("zone_assumed");
  if (kept.some((e) => e.recurring)) flags.add("recurrence_ignored");
  return { kind: "events", bookings: kept.map((e) => e.booking), evidence: kept.flatMap((e) => e.lines).join("\n"), flags: [...flags], uids: uniqueUids(kept.map((e) => e.uid)) };
}

