// The booking adapter: a flight, hotel, train or event becomes a `trip.add_plans` action (docs/universal-inbox/PLAN.md
// §7, §8; CONTRACT §8). Deterministic first: schema.org reservations in JSON-LD (FlightReservation, LodgingReservation,
// TrainReservation, EventReservation), schema.org Event pages (never a booking: flag `not_booked`, S2-10), calendar files
// (ICS, `_shared/ics.ts`, S2-10), and a single-leg text with a labelled booking reference and a labelled start date and
// no printed price. Anything else (a round trip, free text, a screenshot) is the model's, under the same validator. A
// printed UTC offset is kept (S2-10), so a flight that leaves Amsterdam at 10:50+01:00 is that instant whatever zone the
// capture was made in. Pure: no network, no model, no database, no logs.

import {
  type BookingDraft, type BookingItem, type BookingKind, type DomainAdapter, type ExtractionInput, type Flag,
  type ProposedAction,
} from "../adapter.ts";
import { looksLikeIcs, readIcs } from "../../ics.ts";
import { classifyByRules } from "../classify.ts";
import { clean, type Dict, isDict, jsonLdNodes, typesOf } from "./jsonld.ts";
import { prepareSource } from "../prompts.ts";
import type { PlanKind, TripPlanDraft } from "../contract.ts";

export { jsonLdNodes };
const text = (v: unknown, max = 300): string => {
  if (typeof v === "number" && Number.isFinite(v)) return String(v);
  return typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, max) : "";
};

const EMPTY = { date: "", time: "", quote: "", place: "", time_zone: "", offset: "" };
type RawEndpoint = typeof EMPTY;
type RawBooking = {
  kind: BookingKind; title: string; reference: string; number: string; start: RawEndpoint; end: RawEndpoint;
  price: { amount: number | null; currency: string; quote: string };
};

/** "2027-01-12T07:45:00+01:00" is a printed local date and time and its UTC offset; a bare date has no time; a time with no
 *  offset is floating (`offset` empty). The offset is written "+01:00" (`Z` is "+00:00"). */
function when(value: unknown): { date: string; time: string; offset: string; printed: string } | null {
  const s = text(value, 40);
  const m = /^(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?(Z|[+-]\d{2}:?\d{2})?)?$/.exec(s);
  if (!m) return null;
  const time = m[2] ?? "";
  const raw = m[3] ?? "";
  const offset = !time || !raw ? "" : raw === "Z" ? "+00:00" : raw.includes(":") ? raw : `${raw.slice(0, 3)}:${raw.slice(3)}`;
  return { date: m[1], time, offset, printed: [m[1], m[2], offset].filter(Boolean).join(" ") };
}

function placeOf(v: unknown): string {
  if (typeof v === "string") return text(v);
  if (Array.isArray(v)) return v.map(placeOf).find(Boolean) ?? "";
  if (!isDict(v) || typesOf(v).includes("VirtualLocation")) return "";
  const address = v.address;
  const addr = typeof address === "string" ? text(address)
    : isDict(address) ? [address.streetAddress, address.addressLocality, address.postalCode, address.addressCountry].map((x) => text(isDict(x) ? x.name : x, 100)).filter(Boolean).join(", ") : "";
  return text(v.name) || addr || text(v.iataCode, 3) || "";
}

/** One reservation's lines of printed evidence, and the raw booking they support. */
function fromReservation(node: Dict): { raw: RawBooking; lines: string[] } | null {
  const type = typesOf(node).find((t) => /^(Flight|Lodging|Train|Event)Reservation$/.test(t));
  if (!type) return null;
  const kind: BookingKind = type.startsWith("Flight") ? "flight" : type.startsWith("Lodging") ? "hotel" : type.startsWith("Train") ? "train" : "event";
  const subject = isDict(node.reservationFor) ? node.reservationFor : {};
  const lines: string[] = [];
  const reference = text(node.reservationNumber, 40);
  if (reference) lines.push(`Booking reference: ${reference}`);

  let title = "", number = "";
  let start = { ...EMPTY }, end = { ...EMPTY };
  const endpoint = (label: string, at: unknown, place: string): RawEndpoint => {
    const w = when(at);
    const e = { ...EMPTY };
    if (w) { e.date = w.date; e.time = w.time; e.quote = w.printed; e.offset = w.offset; }
    if (place) e.place = place;
    if (w || place) lines.push(`${label}: ${[w?.printed, place].filter(Boolean).join(" ")}`);
    return e;
  };
  if (kind === "flight") {
    const airline = isDict(subject.airline) ? subject.airline : {};
    const code = text(airline.iataCode, 3), n = text(subject.flightNumber, 8);
    number = n && code && !n.toUpperCase().startsWith(code.toUpperCase()) ? `${code} ${n}` : n;
    title = [text(airline.name, 60), number].filter(Boolean).join(" ");
    if (title) lines.push(`Flight: ${title}`);
    start = endpoint("Departure", subject.departureTime, placeOf(subject.departureAirport));
    end = endpoint("Arrival", subject.arrivalTime, placeOf(subject.arrivalAirport));
  } else if (kind === "train") {
    const from = placeOf(subject.departureStation), to = placeOf(subject.arrivalStation);
    number = text(subject.trainNumber, 12);
    title = from && to ? `${from} to ${to}` : number;
    if (title) lines.push(`Train: ${title}`);
    start = endpoint("Departure", subject.departureTime, from);
    end = endpoint("Arrival", subject.arrivalTime, to);
  } else if (kind === "hotel") {
    title = text(subject.name, 200);
    if (title) lines.push(`Hotel: ${title}`);
    start = endpoint("Check-in", node.checkinTime ?? node.checkinDate, placeOf({ address: subject.address }));
    end = endpoint("Check-out", node.checkoutTime ?? node.checkoutDate, "");
  } else {
    title = text(subject.name, 200);
    if (title) lines.push(`Event: ${title}`);
    start = endpoint("Starts", subject.startDate, placeOf(subject.location));
    end = endpoint("Ends", subject.endDate, "");
  }

  const price = { amount: null as number | null, currency: "", quote: "" };
  const total = node.totalPrice ?? (isDict(node.priceSpecification) ? node.priceSpecification.price : undefined) ?? node.price;
  const currency = text(node.priceCurrency ?? (isDict(node.priceSpecification) ? node.priceSpecification.priceCurrency : ""), 3).toUpperCase();
  const amount = typeof total === "number" ? total : typeof total === "string" && /^\d+(?:\.\d{1,4})?$/.test(total.trim()) ? Number(total.trim()) : null;
  if (amount !== null && /^[A-Z]{3}$/.test(currency)) {
    price.amount = amount; price.currency = currency; price.quote = `${currency} ${text(total, 20)}`;
    lines.push(`Total: ${price.quote}`);
  }
  if (!reference && !number && !(title && start.date)) return null;
  return { raw: { kind, title, reference, number, start, end, price }, lines };
}

// ---------------------------------------------------------------- schema.org events and calendar files (S2-10)

/** `Event` and its subtypes (PARSERS §2.3). An `EventReservation` is a booking, read above. */
const EVENT_TYPES: ReadonlySet<string> = new Set([
  "Event", "MusicEvent", "TheaterEvent", "SportsEvent", "Festival", "ComedyEvent", "ExhibitionEvent", "ScreeningEvent", "FoodEvent",
  "BusinessEvent", "SocialEvent", "ChildrensEvent", "DanceEvent", "LiteraryEvent", "EducationEvent",
]);

/** One event page's listing as a raw booking: `kind: "event"` with no reference, a day's `endDate` inclusive (unlike ICS),
 *  and no offers (a listing isn't a purchase). A cancelled or postponed event makes no plan. A time with no offset is
 *  floating: it is read in the capture's zone and flagged `zone_assumed` by the caller. */
function fromEvent(node: Dict): { raw: RawBooking; lines: string[]; floating: boolean } | null {
  if (!typesOf(node).some((t) => EVENT_TYPES.has(t))) return null;
  const status = text(node.eventStatus, 80).replace(/^.*[/#]/, "");
  if (status === "EventCancelled" || status === "EventPostponed") return null;
  const title = clean(node.name, 200);
  const from = when(node.startDate);
  if (!title || !from) return null;
  const lines = [`Event: ${title}`];
  const place = placeOf(node.location);
  const endpoint = (label: string, w: NonNullable<ReturnType<typeof when>>, where: string): RawEndpoint => {
    const e = { ...EMPTY, date: w.date, time: w.time, quote: w.printed, offset: w.offset, place: where };
    lines.push(`${label}: ${[w.printed, where].filter(Boolean).join(" ")}`);
    return e;
  };
  const start = endpoint("Starts", from, place);
  const to = when(node.endDate);
  const end = to ? endpoint("Ends", to, "") : { ...EMPTY };
  const floating = [from, to].some((w) => w !== null && w.time !== "" && w.offset === "");
  return { raw: { kind: "event", title, reference: "", number: "", start, end, price: { amount: null, currency: "", quote: "" } }, lines, floating };
}

// ---------------------------------------------------------------- a single-leg text

const MONTHS: Record<string, number> = {
  jan: 1, feb: 2, mar: 3, apr: 4, may: 5, jun: 6, jul: 7, aug: 8, sep: 9, sept: 9, oct: 10, nov: 11, dec: 12,
  january: 1, february: 2, march: 3, april: 4, june: 6, july: 7, august: 8, september: 9, october: 10, november: 11, december: 12,
};
const REFERENCE = /\b(?:booking|reservation|confirmation|ticket|pnr)(?:\s+(?:reference|ref\.?|number|no\.?|code|id))?\s*[:#]\s*([A-Z0-9][A-Z0-9-]{4,19})(?![A-Za-z0-9-])/i;
const START_LABEL = /^\s*(?:depart(?:s|ure)?|check-?\s?in|travel date|outbound|event date)\b[^:\n]{0,24}:\s*(\S.*)$/i;
const END_LABEL = /^\s*check-?\s?out\b[^:\n]{0,24}:\s*(\S.*)$/i;

/** The one calendar day a text prints ("2027-03-05", "5 March 2027"), or null. */
export function printedDate(value: string): string | null {
  const iso = /(?<!\d)(\d{4})-(\d{2})-(\d{2})(?!\d)/.exec(value);
  const named = /(?<!\d)(\d{1,2})(?:st|nd|rd|th)?\s+([A-Za-z]{3,9})\.?,?\s+(\d{4})(?!\d)/.exec(value);
  let y: number, m: number, d: number;
  if (iso) [y, m, d] = [Number(iso[1]), Number(iso[2]), Number(iso[3])];
  else if (named && MONTHS[named[2].toLowerCase()]) [y, m, d] = [Number(named[3]), MONTHS[named[2].toLowerCase()], Number(named[1])];
  else return null;
  const out = `${String(y).padStart(4, "0")}-${String(m).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
  const back = new Date(`${out}T00:00:00Z`);
  return Number.isFinite(back.getTime()) && back.toISOString().slice(0, 10) === out ? out : null;
}

function fromText(input: ExtractionInput): { raw: RawBooking; evidence: string } | null {
  const body = input.text;
  if (!body || body.length > 20_000) return null;
  // A printed price is the model's to read with the rest: a partial parse here would drop it.
  if (/[£€$¥₹]\s?\d|\d\s?[£€$¥₹]|\b(?:total|price|fare|amount|paid)\b/i.test(body)) return null;
  const source = prepareSource({ ...input, title: null, url: null });
  const cls = classifyByRules(input, source);
  if (!cls || cls.domain !== "booking" || cls.bookingKind === null || cls.sensitive) return null;
  const lines = body.split(/\r\n|\r|\n/u);
  const refs = new Set(lines.flatMap((l) => { const m = REFERENCE.exec(l); return m && /^[A-Z0-9-]+$/.test(m[1]) ? [m[1]] : []; }));
  const starts = lines.flatMap((l) => { const m = START_LABEL.exec(l); return m ? [m[1].trim()] : []; });
  const ends = lines.flatMap((l) => { const m = END_LABEL.exec(l); return m ? [m[1].trim()] : []; });
  // Exactly one reference and one start: a round trip or a multi-leg itinerary is the model's.
  if (refs.size !== 1 || starts.length !== 1 || ends.length > 1) return null;
  const date = printedDate(starts[0]);
  if (!date || starts[0].length > 300) return null;
  const clock = /(?<![\d:])([01]?\d|2[0-3]):([0-5]\d)(?![\d:])(?!\s*[ap]\.?m)/i.exec(starts[0]);
  const start = { ...EMPTY, date, quote: starts[0], time: clock ? `${clock[1].padStart(2, "0")}:${clock[2]}` : "" };
  const endDate = ends[0] ? printedDate(ends[0]) : null;
  const end = endDate ? { ...EMPTY, date: endDate, quote: ends[0] } : { ...EMPTY };
  return {
    raw: { kind: cls.bookingKind, title: "", reference: [...refs][0], number: "", start, end, price: { amount: null, currency: "", quote: "" } },
    evidence: body,
  };
}

// ---------------------------------------------------------------- the adapter

const KIND_LABEL: Record<BookingKind, string> = { flight: "Flight", hotel: "Hotel", train: "Train", event: "Event" };

/** The UTC offset of `zone` at a local date and time, as "+01:00". */
function offsetAt(date: string, time: string, zone: string): string {
  const local = Date.parse(`${date}T${time}:00Z`);
  try {
    const parts = new Intl.DateTimeFormat("en-GB", { timeZone: zone, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit" })
      .formatToParts(new Date(local));
    const g = (t: string) => parts.find((p) => p.type === t)?.value ?? "00";
    const shown = Date.parse(`${g("year")}-${g("month")}-${g("day")}T${g("hour")}:${g("minute")}:00Z`);
    const total = Math.round((shown - local) / 60_000);
    const sign = total < 0 ? "-" : "+", abs = Math.abs(total);
    return `${sign}${String(Math.floor(abs / 60)).padStart(2, "0")}:${String(abs % 60).padStart(2, "0")}`;
  } catch { return "Z"; }
}

/** A printed endpoint as a plan's time or day: a timestamp (its own zone, else the capture's) only when a time is
 *  printed; a date alone stays a date, never an invented midnight. */
function when_(e: { date: string | null; time: string | null; time_zone: string | null; utc_offset?: string } | null, fallbackZone: string): { at?: string; day?: string } {
  if (!e?.date) return {};
  if (!e.time) return { day: e.date };
  // A printed offset is the instant itself (S2-10); else the endpoint's zone, else the capture's.
  return { at: `${e.date}T${e.time}:00${e.utc_offset ?? offsetAt(e.date, e.time, e.time_zone ?? fallbackZone)}` };
}

function planOf(item: BookingItem, zone: string): TripPlanDraft {
  const kind: PlanKind = item.kind;
  const title = item.title ?? ([KIND_LABEL[item.kind], item.number ?? item.reference].filter(Boolean).join(" ") || KIND_LABEL[item.kind]);
  const plan: TripPlanDraft = { kind, title: title.slice(0, 200) };
  const starts = when_(item.start, zone), ends = when_(item.end, zone);
  if (starts.at) plan.starts_at = starts.at; else if (starts.day) plan.start_date = starts.day;
  if (ends.at) plan.ends_at = ends.at; else if (ends.day) plan.end_date = ends.day;
  const legs = item.kind === "flight" || item.kind === "train" ? [item.start?.place, item.end?.place] : [item.start?.place];
  const place = legs.filter((p): p is string => !!p).join(" to ").slice(0, 300);
  if (place) plan.place = place;
  if (item.reference) plan.reference = item.reference.slice(0, 100);
  return plan;
}

export function proposeBookings(draft: BookingDraft, input: ExtractionInput): ProposedAction | null {
  const plans = draft.bookings.slice(0, 20).map((b) => planOf(b, input.timeZone));
  if (plans.length === 0) return null;
  const days = draft.bookings.flatMap((b) => [b.start?.date, b.end?.date]).filter((d): d is string => !!d).sort();
  const first = draft.bookings.find((b) => b.kind === "flight" || b.kind === "train");
  const destination = first?.end?.place ?? undefined;
  const newTrip: { title: string; destination?: string; start_date?: string; end_date?: string } = {
    title: (destination ? `Trip to ${destination}` : plans[0].title).slice(0, 200),
  };
  if (destination) newTrip.destination = destination.slice(0, 200);
  if (days.length) { newTrip.start_date = days[0]; newTrip.end_date = days[days.length - 1]; }
  return { kind: "trip.add_plans", payload: { new_trip: newTrip, plans }, newIds: { trip: true, plans: plans.length } };
}

export const bookingAdapter: DomainAdapter<"booking"> = {
  domain: "booking",
  actionKind: "trip.add_plans",
  deterministic(input) {
    const nodes = jsonLdNodes(input.structured?.jsonLd);
    const found = nodes.flatMap((n) => { const r = fromReservation(n); return r ? [r] : []; }).slice(0, 20);
    if (found.length > 0) return { raw: { bookings: found.map((f) => f.raw) }, evidence: found.map((f) => f.lines.join("\n")).join("\n") };
    const listed = nodes.flatMap((n) => { const r = fromEvent(n); return r ? [r] : []; }).slice(0, 20);
    if (listed.length > 0) {
      // A page that lists an event proves no booking: it never auto-files.
      const flags: Flag[] = listed.some((l) => l.floating) ? ["not_booked", "zone_assumed"] : ["not_booked"];
      return { raw: { bookings: listed.map((l) => l.raw) }, evidence: listed.map((l) => l.lines.join("\n")).join("\n"), flags };
    }
    const calendar = input.structured?.ics ?? (looksLikeIcs(input.text) ? input.text : null);
    const ics = readIcs(calendar, { timeZone: input.timeZone });
    if (ics?.kind === "events") return { raw: { bookings: ics.bookings }, evidence: ics.evidence, flags: ics.flags };
    // A calendar that only cancels is a notice for reconciliation, not a plan: it is nobody's to propose here.
    if (calendar !== null) return null;
    const single = fromText(input);
    return single ? { raw: { bookings: [single.raw] }, evidence: single.evidence } : null;
  },
  propose: proposeBookings,
};
