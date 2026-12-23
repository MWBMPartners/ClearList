// What the server can say about an item beyond the action it proposes (V2 PLAN P4-1, P4-4, P4-5): its type, who it is from,
// each booking as the source printed it, what shape.ts suggests doing with it, and the dates a source states about itself.
// Everything here is a suggestion or a quotation. The worker stores it beside the action (`inbox_worker_details`) and only
// newer apps read it (`inbox_state_v2`); it changes no action, policy or status.
//
// `shape` and `facts` use the apps' own field names (BookingShape, BookingFacts), because the app runs both engines again:
// shape with the trips only it knows, and BookingChange against the plan it holds. Pure: no network, no clock, no logs.

import type { BookingDraft, BookingItem, DomainDraft, Endpoint, ExtractionInput, SensitiveClass } from "./adapter.ts";
import { looksLikeIcs } from "../ics.ts";
import { printedDate } from "./adapters/booking.ts";
import { isDict, jsonLdNodes } from "./adapters/jsonld.ts";
import { bookingSubtype, type ItemSubtype, itemTypeOf } from "./item-type.ts";
import { suspectLine, unwrappedLines } from "./prompts.ts";
import { type KnownProvider, knownProvider } from "./providers.ts";
import { classifyBooking, type ShapeResult } from "./shape.ts";

/** A trip the server can see (`inbox_worker_trips`): always a shared one. */
export type VisibleTrip = { id: string; start: string; end: string; places: string[] };

/** One booking as the source printed it, in BookingFacts' field names; `plan` is the id its plan would be filed under. */
export type BookingFacts = {
  plan?: string; type: ItemSubtype; provider?: string; reference?: string; number?: string; title?: string;
  startDate?: string; startTime?: string; startZone?: string; endDate?: string; endTime?: string; endZone?: string;
  place?: string; costMinor?: number; currency?: string; cancelBy?: string;
};

export type ItemDetails = {
  type: string; subtype: string | null; provider: string | null; provider_claimed: boolean; cancels: boolean;
  cancel_by: string | null; cancel_by_zone_assumed: boolean; sent_at: string | null;
  reading: { shape?: { input: Record<string, unknown>; result: ShapeResult }; facts?: BookingFacts[] };
};

// ---------------------------------------------------------------- dates a source states

const lines = (text: string | null) => (text ?? "").slice(0, 40_000).split(/\r\n|\r|\n|\f/u).filter((l) => l.length <= 400 && !suspectLine(l));
/** The same, with a sentence that runs over several lines in one. */
const sentences = (text: string | null) => unwrappedLines((text ?? "").slice(0, 40_000)).filter((l) => l.length <= 400);

// "Free cancellation until 18:00 on 5 March 2027", "Cancel for free by 5 March 2027, 6pm". "Before 5 March" is left out: it
// doesn't say whether the 4th or midnight is meant.
const CANCEL_BY = /\b(?:free cancellation|cancel(?:lation)?(?: this booking| your booking)?(?: for free| free of charge| without charge)?)\b[^.]{0,40}?\b(?:until|by|up to)\b(.{6,80})/i;
/** "No free cancellation until…", "a £50 cancellation fee applies until…": a date, but not the last day to cancel for free. */
const NOT_FREE = /\b(?:no|non|not|cannot|can't|never)\b[^.]{0,20}\bcancel|\b(?:fees?|penalty|charged)\b/i;
const CLOCK = /(?<![\d:.])(?:([01]?\d|2[0-3]):([0-5]\d)(?![\d:])\s*([ap]m)?|(1[0-2]|[1-9])\s*([ap]m))\b/i;

function clockIn(text: string): string | null {
  const m = CLOCK.exec(text);
  if (!m) return null;
  const half = (m[3] ?? m[5])?.toLowerCase();
  let hour = Number(m[1] ?? m[4]);
  if (half && (hour < 1 || hour > 12)) return null;
  if (half) hour = hour % 12 + (half === "pm" ? 12 : 0);
  return `${String(hour).padStart(2, "0")}:${m[2] ?? "00"}`;
}

/** The last moment to cancel, as BookingChange's CancelBy reads it, only when the source states one day. No zone is ever
 *  printed next to it in practice, so it is the booking's own, else the capture's, which `assumed` says. */
export function statedCancelBy(input: Pick<ExtractionInput, "text" | "timeZone">, zone: string | null): { text: string; assumed: boolean } | null {
  const said = new Set(sentences(input.text).flatMap((l) => {
    const rest = NOT_FREE.test(l) ? null : CANCEL_BY.exec(l)?.[1];
    const day = rest && printedDate(rest);
    return day ? [[day, clockIn(rest)].filter(Boolean).join(" ")] : [];
  }));
  if (said.size !== 1) return null;
  return { text: `${[...said][0]} ${zone ?? input.timeZone}`, assumed: zone === null };
}

/** When the source says it was sent: a calendar's DTSTAMP, a reservation's modifiedTime, or a pasted message's own Date
 *  header, each only with a UTC offset. Never later than the capture. Null when it doesn't say. */
export function statedSentAt(input: Pick<ExtractionInput, "text" | "structured" | "capturedAt">): string | null {
  const calendar = input.structured?.ics ?? (looksLikeIcs(input.text) ? input.text : null);
  const stamps = [
    ...[...(calendar ?? "").slice(0, 100_000).matchAll(/^DTSTAMP:(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z\s*$/gm)]
      .map(([, y, mo, d, h, mi, s]) => `${y}-${mo}-${d}T${h}:${mi}:${s}Z`),
    ...jsonLdNodes(input.structured?.jsonLd).flatMap((n) => typeof n.modifiedTime === "string" && isDict(n.reservationFor) ? [n.modifiedTime] : [])
      .filter((t) => /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:\d{2})$/.test(t)),
    ...(calendar ? [] : lines(input.text).slice(0, 60).flatMap((l) =>
      /^[\s>*]*Date\s*:\s*((?:[A-Za-z]{3}, )?\d{1,2} [A-Za-z]{3} \d{4} \d{2}:\d{2}(?::\d{2})? (?:[+-]\d{4}|GMT))\s*$/.exec(l)?.[1] ?? [])),
  ];
  const captured = Date.parse(input.capturedAt);
  const times = stamps.map((s) => Date.parse(s)).filter((t) => t >= Date.UTC(2000, 0, 1) && t <= captured);
  return times.length > 0 ? new Date(Math.max(...times)).toISOString() : null;
}

// ---------------------------------------------------------------- bookings

const some = <T extends Record<string, unknown>>(o: T): T => Object.fromEntries(Object.entries(o).filter(([, v]) => v !== null && v !== undefined && v !== "")) as T;
const point = (e: Endpoint | null) => some({ date: e?.date, time: e?.time, zone: e?.date && e.time ? e.time_zone : null });

/** All of an item's bookings as the one thing they are for: out on the first, back on the last. Two journeys on different
 *  days say how long the person is away, so together they are a span of days and not one-way travel (shape.ts asks about that). */
function shapeInput(items: BookingItem[], subtype: ItemSubtype): Record<string, unknown> {
  const byDay = items.filter((b) => b.start?.date).sort((a, b) => a.start!.date! < b.start!.date! ? -1 : a.start!.date! > b.start!.date! ? 1 : 0);
  const first = byDay[0] ?? items[0], last = byDay.at(-1) ?? first;
  const travels = first.kind === "flight" || first.kind === "train";
  const away = travels && last.start?.date !== first.start?.date;
  return some({
    type: away ? "other" : subtype, title: first.title, place: travels ? null : first.start?.place && { name: first.start.place },
    endPlace: travels && first.end?.place ? { name: first.end.place } : null,
    start: point(first.start), end: point(last.end?.date ? last.end : last === first ? null : last.start),
  });
}

/** Everything `inbox_worker_details` stores for one item. `planIds`: the ids its action's plans were given, in the draft's
 *  order, when it proposes some. `trips`: the shared trips the server can see. */
export function detailsOf(
  input: ExtractionInput,
  route: { domain: string; draft: DomainDraft | null; sensitive: SensitiveClass | null },
  extra: { planIds?: readonly string[]; trips?: readonly VisibleTrip[]; cancels?: boolean } = {},
): ItemDetails {
  const provider: KnownProvider | null = route.sensitive ? null : knownProvider(input);
  const { type, subtype } = itemTypeOf(input, route, provider);
  const out: ItemDetails = {
    type, subtype, provider: provider?.id ?? null, provider_claimed: provider?.claimed ?? false, cancels: extra.cancels ?? false,
    cancel_by: null, cancel_by_zone_assumed: false, sent_at: route.sensitive ? null : statedSentAt(input), reading: {},
  };
  const items = route.domain === "booking" && !route.sensitive ? ((route.draft as BookingDraft | null)?.bookings ?? []).slice(0, 20) : [];
  if (items.length === 0) return out;

  const cancelBy = statedCancelBy(input, items.map((b) => b.start?.time_zone).find((z): z is string => !!z) ?? null);
  if (cancelBy) { out.cancel_by = cancelBy.text; out.cancel_by_zone_assumed = cancelBy.assumed; }
  out.reading.facts = items.map((b, i): BookingFacts => some({
    plan: extra.planIds?.[i], type: bookingSubtype(b, input, provider), provider: provider?.id, reference: b.reference, number: b.number, title: b.title,
    startDate: b.start?.date, startTime: b.start?.time, startZone: b.start?.time ? b.start.time_zone : null,
    endDate: b.end?.date, endTime: b.end?.time, endZone: b.end?.time ? b.end.time_zone : null,
    place: b.start?.place, costMinor: b.price?.amount_minor, currency: b.price?.currency, cancelBy: cancelBy?.text,
  }) as BookingFacts);
  const shape = shapeInput(items, subtype ?? "other");
  out.reading.shape = { input: shape, result: classifyBooking({ ...shape, trips: extra.trips ?? [] }) };
  return out;
}
