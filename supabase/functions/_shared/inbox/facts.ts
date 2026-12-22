// The details of an item of any kind (ClearList V2; docs/clearlist-v2/ARCHITECTURE.md A12, android/docs/API_CONTRACT.md
// §19.1), and what a new reading would add to an item that has some already (§19.6). Pure TypeScript.

import { norm } from "./prompts.ts";

export const LOOKS = ["place", "event", "product", "document", "plant", "vehicle", "home", "food", "media", "note", "other"] as const;
export const DATE_ROLES = ["starts", "ends", "bookBy", "cancelBy", "expires", "delivery", "renews", "serviceDue", "issued", "made", "past", "unknown"] as const;
export const EXACT = ["year", "month", "day", "minute", "dayNoYear"] as const;
export const REPEAT_UNITS = ["day", "week", "month", "year"] as const;

/** How a value is known. The server only ever says the first two or `guessed`; `checked` and `you` are the app's. */
export type Basis = "printed" | "seen" | "checked" | "guessed" | "you";
/** `time` and `endTime` ("HH:MM") are only for a date with no year, whose `start` has no room for them. */
export type When = {
  start: string; end?: string; exact: (typeof EXACT)[number]; time?: string; endTime?: string; zone?: string; repeats?: { every: number; unit: (typeof REPEAT_UNITS)[number] };
  /** What the same printed words can also mean ("03/04/2027"). There only on a guess, for the person to choose between the two. */
  or?: { start: string; end?: string };
};
/** `ask`: the reader says the item isn't clear enough to act on (a date that holds only if something else happens), and
 *  names nothing to be reminded of. The app offers no reminder for it until the person says the date is right. */
type Known = { id: string; basis: Basis; said?: string };
export type FactField = Known & { label: string } & (
  /** `amount`: the text is an amount as printed, and nothing says which country's money it is. */
  | { kind: "text"; text: string; amount?: string } | { kind: "choice" | "place"; text: string } | { kind: "number"; number: string; unit?: string }
  | { kind: "money"; minor: number; currency: string; per?: string } | { kind: "flag"; flag: boolean }
  | ({ kind: "date" } & When) | { kind: "link"; url: string });
export type FactDate = Known & { role: (typeof DATE_ROLES)[number]; ask?: true } & When;
export type FactPlace = Known & { role: "shows" | "event"; name?: string; address?: string };
export type FactLink = { id: string; url: string; from: "printed" | "code" | "shared" | "you" };
export type ItemFacts = {
  v: 1; type?: string; look?: (typeof LOOKS)[number]; concepts?: string[]; summary?: string;
  fields?: FactField[]; dates?: FactDate[]; places?: FactPlace[]; links?: FactLink[];
};
export type FactsSource = { import: string; subject: number; captured?: string };

/** One thing to add to an item, or to put in place of what it has. */
export type DetailPart =
  | { part: "type" | "look" | "summary"; new: string; old?: string | null }
  | { part: "concepts"; new: string[]; old?: string[] | null }
  | { part: "fields" | "dates" | "places" | "links"; new: { id: string }; old?: { id: string } | null };

type Entry = Record<string, unknown> & { id: string };
const isEntry = (v: unknown): v is Entry => typeof v === "object" && v !== null && typeof (v as Entry).id === "string";
const LISTS = ["fields", "dates", "places", "links"] as const;

/** What makes two entries the same detail: a field's label and kind, a date's or a place's role, a link's address. */
const detailKey = (part: (typeof LISTS)[number], e: Entry): string | null => {
  if (part === "fields") return `${norm(String(e.label ?? ""))}|${e.kind}`;
  if (part === "links") return String(e.url);
  return e.role === "unknown" ? null : String(e.role);
};
/** The value itself: neither how it is known, what else it could be nor how it was said, and whatever order its keys come in (the database keeps its own). */
const valueOf = ({ id: _id, basis: _basis, said: _said, from: _from, label: _label, or: _or, ask: _ask, ...value }: Entry) =>
  JSON.stringify(value, (_key, v) => typeof v === "string" ? norm(v)
    : v !== null && typeof v === "object" && !Array.isArray(v) ? Object.fromEntries(Object.entries(v).sort(([a], [b]) => a < b ? -1 : 1)) : v);

/**
 * What `found` would add to an item. `held`: the item's details as the server sees them (null for none), or undefined when
 * it can't see the item: every part is then offered with no `old`, and the device matches them. What the item already says
 * the same way is left out. `usable`: whether an entry it holds can be carried as an `old`; others are left alone, as is a
 * second one with the same id. An entry that replaces another keeps its id; a new one's id starts with `prefix`, so it can't
 * meet one the item has.
 */
export function detailParts(found: ItemFacts, held: Record<string, unknown> | null | undefined, prefix: string,
  usable: (part: (typeof LISTS)[number], held: { id: string }) => boolean = () => true): DetailPart[] {
  const parts: DetailPart[] = [];
  const seen = held !== undefined, has = held ?? {};
  for (const part of LISTS) {
    const theirs = Array.isArray(has[part]) ? (has[part] as unknown[]).filter(isEntry).filter((e, i, all) => all.findIndex((o) => o.id === e.id) === i && usable(part, e)) : [];
    const used = new Set<Entry>();
    for (const entry of found[part] ?? []) {
      const e = entry as unknown as Entry, key = detailKey(part, e);
      if (theirs.some((o) => detailKey(part, o) === key && valueOf(o) === valueOf(e))) continue;
      const old = key === null ? undefined : theirs.find((o) => !used.has(o) && detailKey(part, o) === key);
      if (old) used.add(old);
      parts.push({ part, new: { ...e, id: old?.id ?? `${prefix}${e.id}` }, ...(seen ? { old: old ?? null } : {}) });
    }
  }
  for (const part of ["type", "look", "summary", "concepts"] as const) {
    const now = found[part];
    if (now === undefined || has[part] !== undefined) continue;
    parts.push({ part, new: now, ...(seen ? { old: null } : {}) } as DetailPart);
  }
  return parts;
}
