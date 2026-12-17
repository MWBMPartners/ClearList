// The link adapter: a shared link becomes a `list.add_link` action (docs/universal-inbox/PLAN.md §7, §8). A place
// (JSON-LD FoodEstablishment, TouristAttraction or LocalBusiness) is the same action plus a typed `place.save` draft
// behind flag `domain:places`, because no saved-places module exists (A§3). Deterministic first: the title and
// description from the safe fetcher's page metadata, no model. When the page can't be read, `proposeBareLink` keeps the
// URL alone: no paywall or login bypass, no guessed title (ACCEPTANCE §2.12). Pure: no network, no model, no logs.

import type { DomainAdapter, ExtractionInput, LinkDraft, ProposedAction } from "../adapter.ts";
import { jsonLdNodes } from "./booking.ts";

export const PLACES_FLAG = "domain:places";
export type PlaceSaveDraft = {
  kind: "place.save"; flag: typeof PLACES_FLAG; missingModule: "saved places";
  url: string | null; name: string; address: string | null; city: string | null; country: string | null;
};

const PLACE_TYPES = new Set(["FoodEstablishment", "Restaurant", "CafeOrCoffeeShop", "BarOrPub", "Bakery", "TouristAttraction", "LocalBusiness", "Place", "Museum", "LodgingBusiness"]);
const str = (v: unknown, max = 300): string => (typeof v === "string" ? v.replace(/\s+/g, " ").trim().slice(0, max) : "");
const dict = (v: unknown): Record<string, unknown> => (v !== null && typeof v === "object" && !Array.isArray(v) ? v as Record<string, unknown> : {});

function validHttp(url: string | null | undefined): url is string {
  if (!url) return false;
  try { return ["http:", "https:"].includes(new URL(url).protocol); } catch { return false; }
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
    const place = jsonLdNodes(input.structured?.jsonLd).find((n) => [n["@type"]].flat().some((t) => typeof t === "string" && PLACE_TYPES.has(t.replace(/^.*[/#]/, ""))) && str(n.name));
    const title = str(input.structured?.meta?.title, 500), description = str(input.structured?.meta?.description, 500);
    const lines: string[] = [];
    const blank = { name: "", address: "", city: "", country: "" };
    let kind: "link" | "place" = "link";
    let found = blank;
    if (place) {
      const a = dict(place.address);
      found = {
        name: str(place.name, 200), address: typeof place.address === "string" ? str(place.address, 500) : [a.streetAddress, a.postalCode].map((x) => str(x, 100)).filter(Boolean).join(", "),
        city: str(a.addressLocality, 100), country: str(typeof a.addressCountry === "string" ? a.addressCountry : dict(a.addressCountry).name, 100),
      };
      kind = "place";
      lines.push(`Place: ${found.name}`);
      for (const [label, v] of [["Address", found.address], ["City", found.city], ["Country", found.country]] as const) if (v) lines.push(`${label}: ${v}`);
    }
    if (title) lines.push(`Title: ${title}`);
    if (description) lines.push(`Description: ${description}`);
    if (!title && !place) return null;
    return { raw: { kind, title, description, place: found }, evidence: lines.join("\n") };
  },
  propose: proposeLink,
};
