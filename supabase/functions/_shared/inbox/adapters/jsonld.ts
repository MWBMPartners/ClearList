// Shared readers for schema.org JSON-LD (docs/universal-inbox/PARSERS.md §2.1, S2-10): the flattened nodes of a page's
// blocks, type matching, text, numbers, money, days and addresses, as every adapter that reads markup needs them. Pure: no
// network, no model, no logs. A value the page prints in a shape these don't read is left out; nothing is guessed. Personal
// fields (telephone, email, customer, payment details and the like) are never read by any caller: they are not looked up.

import { decodeEntities } from "../../../link-preview/parse.ts";
import { cleanText } from "../../notice-text.ts";

export type Dict = Record<string, unknown>;
export const isDict = (v: unknown): v is Dict => v !== null && typeof v === "object" && !Array.isArray(v);

/** The last segment of each `@type` after `/` or `#` (`http://schema.org/Restaurant` is `Restaurant`); an array matches on any. */
export const typesOf = (node: Dict): string[] => [node["@type"]].flat().filter((t): t is string => typeof t === "string").map((t) => t.replace(/^.*[/#]/, ""));

/** Every object in the JSON-LD blocks, flattened through arrays and `@graph` (at most `limit` nodes, depth 4). `@id`
 *  references are never followed. */
export function jsonLdNodes(blocks: unknown[] | undefined, limit = 200): Dict[] {
  const out: Dict[] = [];
  const walk = (v: unknown, depth: number) => {
    if (out.length >= limit || depth > 4) return;
    if (Array.isArray(v)) { for (const x of v) walk(x, depth + 1); return; }
    if (!isDict(v)) return;
    out.push(v);
    walk(v["@graph"], depth + 1);
  };
  for (const b of blocks ?? []) walk(b, 0);
  return out;
}

/**
 * Every `<…>` tag replaced by a space, exactly as `s.replace(/<[^>]*>/g, " ")` did, in linear time (S2-18, P1-H2: that
 * regex rescanned to the end of the value from every unclosed `<`, so a page's JSON-LD value of 256 KiB of `<` took a
 * minute). A `<` with no `>` after it ends the scan and stays, as it did.
 */
export function stripTags(s: string): string {
  if (!s.includes("<")) return s;
  let out = "", from = 0;
  for (;;) {
    const lt = s.indexOf("<", from);
    if (lt < 0) break;
    const gt = s.indexOf(">", lt + 1);
    if (gt < 0) break;
    out += s.slice(from, lt) + " ";
    from = gt + 1;
  }
  return out + s.slice(from);
}

/** A printed text: tags removed, entities decoded, control, hidden and bidi characters removed, whitespace collapsed, cut. */
export function clean(v: unknown, max = 300): string {
  if (typeof v === "number" && Number.isFinite(v)) return String(v);
  return typeof v === "string" ? cleanText(decodeEntities(stripTags(v))).slice(0, max).trim() : "";
}

/** A number as printed: a JSON number, or a string of digits with at most four decimals ("89.40"); else null. */
export function numberText(v: unknown): string | null {
  if (typeof v === "number") return Number.isFinite(v) && v >= 0 && !String(v).includes("e") ? String(v) : null;
  return typeof v === "string" && /^\d+(?:\.\d{1,4})?$/.test(v.trim()) ? v.trim() : null;
}

/** An amount and its currency, from a `MonetaryAmount` (`value`, `currency`) or a `PriceSpecification` (`price`,
 *  `priceCurrency`). The currency is three letters, upper-cased; the validator checks it is a real one and evidenced. */
export function moneyOf(v: unknown): { amount: string; currency: string } | null {
  if (!isDict(v)) return null;
  const amount = numberText(v.value ?? v.price);
  const currency = clean(v.currency ?? v.priceCurrency, 3).toUpperCase();
  return amount !== null && /^[A-Z]{3}$/.test(currency) ? { amount, currency } : null;
}

/** A day, from `YYYY-MM-DD` or the date of a date-time. */
export function dayOf(v: unknown): string | null {
  const m = typeof v === "string" ? /^(\d{4}-\d{2}-\d{2})(?:$|[T ])/.exec(v.trim()) : null;
  return m ? m[1] : null;
}

/** A `PostalAddress` as "street, postcode" parts, or a plain string. */
export function addressOf(v: unknown): { address: string; city: string; country: string } {
  if (typeof v === "string") return { address: clean(v, 500), city: "", country: "" };
  if (!isDict(v)) return { address: "", city: "", country: "" };
  return {
    address: [v.streetAddress, v.postalCode].map((x) => clean(x, 100)).filter(Boolean).join(", "),
    city: clean(v.addressLocality, 100),
    country: clean(typeof v.addressCountry === "string" ? v.addressCountry : isDict(v.addressCountry) ? v.addressCountry.name : "", 100),
  };
}

/** The name of an organisation-like value: an object's `name`; never a plain string (it can't be told from a person). */
export const nameOf = (v: unknown, max = 200): string => (isDict(v) ? clean(v.name, max) : "");

/** The first node whose types include one of `names`. */
export const firstOfType = (nodes: Dict[], names: ReadonlySet<string>): Dict | undefined => nodes.find((n) => typesOf(n).some((t) => names.has(t)));
