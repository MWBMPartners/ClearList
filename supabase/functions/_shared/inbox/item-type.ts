// What type of thing an item is, in the words the apps group by (V2 brief §2.6, PLAN P4-4). The type is the apps'
// DestinationItemType; the subtype is shape.ts's type, or a finer word for the screen. It is read from what the pipeline
// already knows, in this order: the page's own markup, the provider's site, the draft that was extracted, then plain words.
// No model is asked for it. An item nothing settles is `notSure`, never a guess. Pure: no network, no clock, no logs.

import type { BookingDraft, BookingItem, BookingKind, DomainDraft, ExtractionInput, InboxDomain, LinkDraft, ReceiptDraft, SensitiveClass } from "./adapter.ts";
import { jsonLdNodes, isDict, typesOf } from "./adapters/jsonld.ts";
import { norm, suspectLine } from "./prompts.ts";
import type { KnownProvider } from "./providers.ts";

export type ItemType = "travel" | "event" | "appointment" | "shopping" | "receipt" | "recipe" | "link" | "document" | "notSure";
export type ItemSubtype =
  | "flight" | "train" | "coach" | "ferry" | "hotel" | "carHire" | "concert" | "theatre" | "sport" | "cinema" | "restaurant"
  | "appointment" | "delivery" | "other" | "invoice" | "place";
export type TypedItem = { type: ItemType; subtype: ItemSubtype | null };

const TRAVEL: readonly ItemSubtype[] = ["flight", "train", "coach", "ferry", "hotel", "carHire"];
const typeOf = (s: ItemSubtype): ItemType =>
  TRAVEL.includes(s) ? "travel" : s === "appointment" ? "appointment" : s === "delivery" ? "shopping" : "event";

/** schema.org types that say it outright, the reservation's or what it is for. */
const MARKUP: Record<string, ItemSubtype> = {
  FlightReservation: "flight", Flight: "flight", TrainReservation: "train", TrainTrip: "train", BusReservation: "coach", BusTrip: "coach",
  BoatReservation: "ferry", BoatTrip: "ferry", LodgingReservation: "hotel", RentalCarReservation: "carHire", MusicEvent: "concert",
  TheaterEvent: "theatre", ScreeningEvent: "cinema", SportsEvent: "sport", FoodEstablishmentReservation: "restaurant",
  ParcelDelivery: "delivery",
};

const WORDS: readonly [ItemSubtype, RegExp][] = [
  ["carHire", /\b(?:car hire|car rental|rental car|hire car)\b/],
  ["ferry", /\b(?:ferry|sailing)\b/],
  ["coach", /\b(?:coach (?:ticket|station|booking)|bus (?:ticket|station))\b/],
  ["restaurant", /\b(?:table for (?:\d|one|two|three|four|five|six|seven|eight)|table (?:booking|reservation))\b/],
  ["cinema", /\b(?:cinema|film screening)\b/],
  ["theatre", /\b(?:theatre|matinee|ballet|opera)\b/],
  ["sport", /\b(?:kick-?off|fixture|stadium)\b/],
  ["concert", /\b(?:concert|gig|live music)\b/],
  ["appointment", /\b(?:appointment|dentist|optician|hairdresser|barber|mot test|vet(?:s|'s)?)\b/],
  ["delivery", /\b(?:out for delivery|your (?:parcel|delivery)|tracking number|delivery slot)\b/],
];
const DOCUMENT = /\b(?:policy (?:number|schedule|document)|certificate|warranty|terms and conditions|council tax|agreement)\b/;

/** What a draft's kind may be refined to. The reader knows four kinds, so a hire car reads as a hotel and a coach as a train;
 *  a flight is a flight whatever else the page or the provider sells. */
const MAY_BE: Record<BookingKind, readonly ItemSubtype[]> = {
  flight: ["flight"], train: ["train", "coach", "ferry"], hotel: ["hotel", "carHire"],
  event: ["concert", "theatre", "sport", "cinema", "restaurant", "appointment", "coach", "ferry", "carHire", "delivery"],
};
const KIND_IS: Record<BookingKind, ItemSubtype> = { flight: "flight", train: "train", hotel: "hotel", event: "other" };

/** The text the words are read from: normalised, without lines that read as instructions to a model. */
const plainText = (input: ExtractionInput): string =>
  norm([input.title ?? "", ...(input.text ?? "").slice(0, 40_000).split("\n").filter((l) => !suspectLine(l))].join("\n"));

const byWords = (text: string): ItemSubtype[] => WORDS.filter(([, re]) => re.test(text)).map(([s]) => s);

function byMarkup(input: ExtractionInput): ItemSubtype[] {
  return jsonLdNodes(input.structured?.jsonLd)
    .flatMap((n) => [...typesOf(n), ...(isDict(n.reservationFor) ? typesOf(n.reservationFor) : [])])
    .flatMap((t) => Object.hasOwn(MARKUP, t) ? [MARKUP[t]] : []);
}

/** One booking's subtype: the first of the page's markup, the provider and the words that its kind allows. */
export function bookingSubtype(item: Pick<BookingItem, "kind" | "title">, input: ExtractionInput, provider: KnownProvider | null): ItemSubtype {
  const allowed = MAY_BE[item.kind];
  const signals = [...byMarkup(input), ...(provider ? [provider.subtype] : []), ...byWords(norm(item.title ?? "")), ...byWords(plainText(input))];
  return signals.find((s) => allowed.includes(s)) ?? KIND_IS[item.kind];
}

/** The item's type, from the domain the router settled on and its draft. */
export function itemTypeOf(
  input: ExtractionInput, route: { domain: InboxDomain | string; draft: DomainDraft | null; sensitive: SensitiveClass | null }, provider: KnownProvider | null,
): TypedItem {
  // A sensitive item is filed as the document it is, and nothing more is said about it.
  if (route.sensitive) return { type: "document", subtype: null };
  switch (route.domain) {
    case "booking": {
      const items = (route.draft as BookingDraft | null)?.bookings ?? [];
      const subtypes = items.map((b) => bookingSubtype(b, input, provider));
      const subtype = subtypes.find((s) => TRAVEL.includes(s)) ?? subtypes[0];
      if (subtype) return { type: typeOf(subtype), subtype };
      break;
    }
    case "receipt": return { type: "receipt", subtype: (route.draft as ReceiptDraft | null)?.kind === "restaurant" ? "restaurant" : null };
    case "invoice": return { type: "receipt", subtype: "invoice" };
    case "recipe": return { type: "recipe", subtype: null };
    case "shopping_list": return { type: "shopping", subtype: null };
    case "link": return { type: "link", subtype: (route.draft as LinkDraft | null)?.kind === "place" ? "place" : null };
  }
  const guess = byMarkup(input)[0] ?? provider?.subtype ?? byWords(plainText(input))[0];
  if (guess) return { type: typeOf(guess), subtype: guess };
  return { type: DOCUMENT.test(plainText(input)) ? "document" : "notSure", subtype: null };
}

/** The domain to read an item with when its words name none (classify.ts `ruleGuess`): a known provider's site or an
 *  appointment is a booking, so the reader is asked once, for a booking, instead of first being asked what it is. */
export function domainHint(input: ExtractionInput, provider: KnownProvider | null): "booking" | null {
  const subtype = provider?.subtype ?? byWords(plainText(input)).find((s) => s === "appointment" || s === "restaurant");
  return subtype && subtype !== "delivery" ? "booking" : null;
}
