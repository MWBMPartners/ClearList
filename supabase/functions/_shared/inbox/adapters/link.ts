// The link adapter: a shared link becomes a `list.add_link` action (docs/universal-inbox/PLAN.md §7, §8). A place
// (JSON-LD FoodEstablishment, TouristAttraction or LocalBusiness) is the same action plus a typed `place.save` draft
// behind flag `domain:places`, because no saved-places module exists (A§3). Deterministic first: the title and
// description from the safe fetcher's page metadata, no model. When the page can't be read, the title the phone shared
// with the link stands, else `proposeBareLink` keeps the URL alone: no paywall or login bypass, no guessed title
// (ACCEPTANCE §2.12). `pageLines` is what the general reading is given of it. Pure: no network, no model, no logs.

import type { DomainAdapter, ExtractionInput, LinkDraft, ProposedAction, TypedDraftProposal } from "../adapter.ts";
import { PLACE_CATEGORIES, type PlaceCategory, type PlaceSaveTypedDraft, validateTypedDraft } from "../contract.ts";
import { addressOf, clean, isDict, jsonLdNodes, moneyOf, typesOf } from "./jsonld.ts";

export const PLACES_FLAG = "domain:places";
export type PlaceSaveDraft = {
  kind: "place.save"; flag: typeof PLACES_FLAG; missingModule: "saved places";
  url: string | null; name: string; address: string | null; city: string | null; country: string | null;
};

/**
 * schema.org types and the `category` each gives (PARSERS §2.2; S2-10). `rank` decides between nodes on one page: a
 * subtype beats its parent (a `Restaurant` over a `LocalBusiness`), then the first in document order.
 */
const SHOPS = [
  "Store", "BikeStore", "BookStore", "ClothingStore", "ComputerStore", "ConvenienceStore", "DepartmentStore", "ElectronicsStore",
  "Florist", "FurnitureStore", "GardenStore", "GroceryStore", "HardwareStore", "HobbyShop", "HomeGoodsStore", "JewelryStore",
  "LiquorStore", "MensClothingStore", "MobilePhoneStore", "MovieRentalStore", "MusicStore", "OfficeEquipmentStore", "OutletStore",
  "PawnShop", "PetStore", "ShoeStore", "SportingGoodsStore", "TireShop", "ToyStore", "WholesaleStore",
];
const CATEGORY_TYPES: Readonly<Record<string, { category: PlaceCategory; rank: number }>> = Object.fromEntries([
  ...["Restaurant", "FastFoodRestaurant", "Winery"].map((t) => [t, { category: "restaurant", rank: 3 }]),
  ["FoodEstablishment", { category: "restaurant", rank: 2 }],
  ...["CafeOrCoffeeShop", "IceCreamShop"].map((t) => [t, { category: "cafe", rank: 3 }]),
  ...["BarOrPub", "Brewery", "Distillery", "NightClub"].map((t) => [t, { category: "bar", rank: 3 }]),
  ["Bakery", { category: "bakery", rank: 3 }],
  ...["TouristAttraction", "LandmarksOrHistoricalBuildings", "AmusementPark", "Zoo", "Aquarium"].map((t) => [t, { category: "attraction", rank: 3 }]),
  ...["Museum", "ArtGallery"].map((t) => [t, { category: "museum", rank: 3 }]),
  ["Park", { category: "park", rank: 3 }],
  ...SHOPS.map((t) => [t, { category: "shop", rank: t === "Store" ? 2 : 3 }]),
  ...["PerformingArtsTheater", "MovieTheater", "MusicVenue", "EventVenue", "StadiumOrArena"].map((t) => [t, { category: "venue", rank: 3 }]),
  ...["LocalBusiness", "LodgingBusiness", "Place"].map((t) => [t, { category: "other", rank: 1 }]),
]);
const str = (v: unknown, max = 300): string => clean(v, max);

/** The node that makes the page's one place, and its category: the most specific matching type (then document order), and
 *  a name (no name, no place). */
function placeNode(input: ExtractionInput): { node: Record<string, unknown>; category: PlaceCategory } | null {
  let best: { node: Record<string, unknown>; category: PlaceCategory; rank: number } | null = null;
  for (const node of jsonLdNodes(input.structured?.jsonLd)) {
    if (!str(node.name)) continue;
    for (const t of typesOf(node)) {
      const hit = Object.hasOwn(CATEGORY_TYPES, t) ? CATEGORY_TYPES[t] : undefined;
      if (hit && (best === null || hit.rank > best.rank)) best = { node, ...hit };
    }
  }
  return best;
}

function validHttp(url: string | null | undefined): url is string {
  if (!url) return false;
  try { return ["http:", "https:"].includes(new URL(url).protocol); } catch { return false; }
}

/** The page's own title, else the one the phone sent with the link (many shops turn a server away), unless that is an address or
 *  there is text to read instead. */
const titleOf = (input: ExtractionInput): string =>
  str(input.structured?.meta?.title, 500) || (input.text ? "" : [str(input.title, 500)].filter((t) => !/^\S*:\/\/\S*$/u.test(t)).join(""));

/**
 * What a link's page says of itself, a line each, for the general reading: its title, site and description, and of what it
 * sells the name, who makes it, its sort, whom it is for and the price. Null when it says nothing but an address.
 */
export function pageLines(input: ExtractionInput): string | null {
  const nodes = jsonLdNodes(input.structured?.jsonLd);
  const product = nodes.find((n) => typesOf(n).some((t) => t === "Product" || t === "ProductGroup") && str(n.name));
  const named = (v: unknown) => str(isDict(v) ? v.name : [v].flat()[0], 200);
  const audience = isDict(product?.audience) ? product.audience : {}, offer = [product?.offers].flat().find(isDict);
  const price = offer ? moneyOf(offer) ?? moneyOf({ price: offer.lowPrice, priceCurrency: offer.priceCurrency }) : null;
  const lines = ([
    ["Title", titleOf(input)], ["Site", str(input.structured?.meta?.site_name, 200)], ["Description", str(input.structured?.meta?.description, 1000)],
    ["Product", str(product?.name)], ["Brand", named(product?.brand)], ["Category", named(product?.category)],
    ["For", str(audience.audienceType ?? audience.suggestedGender ?? audience.name, 100).replace(/^.*[/#]/u, "")],
    ["Price", price ? `${price.amount} ${price.currency}` : ""],
  ] as const).flatMap(([label, value]) => value ? [`${label}: ${value}`] : []);
  return lines.length ? lines.join("\n") : null;
}

export function proposeLink(draft: LinkDraft, _input?: ExtractionInput): ProposedAction | null {
  if (!validHttp(draft.url)) return null;
  const title = (draft.title ?? draft.place?.name ?? "").slice(0, 500);
  return { kind: "list.add_link", payload: title ? { url: draft.url, title } : { url: draft.url }, newIds: {} };
}

/** A link with nothing readable: the URL alone, for review ("which list?"). Null when it isn't an http(s) URL. */
export function proposeBareLink(input: ExtractionInput): ProposedAction | null {
  return validHttp(input.url) ? { kind: "list.add_link", payload: { url: input.url }, newIds: {} } : null;
}

export function placeDraft(draft: LinkDraft): PlaceSaveDraft | null {
  if (draft.kind !== "place" || !draft.place) return null;
  return {
    kind: "place.save", flag: PLACES_FLAG, missingModule: "saved places", url: draft.url,
    name: draft.place.name, address: draft.place.address, city: draft.place.city, country: draft.place.country,
  };
}

export const linkAdapter: DomainAdapter<"link"> = {
  domain: "link",
  actionKind: "list.add_link",
  deterministic(input) {
    if (input.kind !== "url" || !validHttp(input.url)) return null;
    const place = placeNode(input);
    const title = titleOf(input), description = str(input.structured?.meta?.description, 500);
    const lines: string[] = [];
    const blank = { name: "", address: "", city: "", country: "" };
    let kind: "link" | "place" = "link";
    let found = blank;
    let category: PlaceCategory | undefined;
    if (place) {
      found = { name: str(place.node.name, 200), ...addressOf(place.node.address) };
      kind = "place";
      category = place.category;
      lines.push(`Place: ${found.name}`);
      for (const [label, v] of [["Address", found.address], ["City", found.city], ["Country", found.country]] as const) if (v) lines.push(`${label}: ${v}`);
    }
    if (title) lines.push(`Title: ${title}`);
    if (description) lines.push(`Description: ${description}`);
    if (!title && !place) return null;
    return { raw: { kind, title, description, place: category ? { ...found, category } : found }, evidence: lines.join("\n") };
  },
  propose: proposeLink,
  typedDrafts: (draft, input) => placeTypedDrafts(draft, input),
};

/**
 * The `place.save` typed draft of a validated place (S2-10): its name, the page's link (the node's own `url` when it is an
 * http or https one), the address parts and the category, behind `domain:places`. Absent rather than null.
 */
export function placeTypedDrafts(draft: LinkDraft, input: ExtractionInput): TypedDraftProposal[] {
  if (draft.kind !== "place" || !draft.place) return [];
  const own = placeNode(input)?.node.url;
  const url = typeof own === "string" && validHttp(own.trim()) ? own.trim() : draft.url;
  const out: PlaceSaveTypedDraft = { name: draft.place.name };
  if (validHttp(url) && url.length <= 2048) out.url = url;
  if (draft.place.address) out.address = draft.place.address;
  if (draft.place.city) out.city = draft.place.city;
  if (draft.place.country) out.country = draft.place.country;
  if (draft.place.category && (PLACE_CATEGORIES as readonly string[]).includes(draft.place.category)) out.category = draft.place.category;
  const checked = validateTypedDraft("place.save", out);
  return checked.ok ? [{ kind: "place.save", flag: PLACES_FLAG, draft: checked.value }] : [];
}
