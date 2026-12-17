// The shopping-list adapter: a list of things to buy becomes a `list.add_items` action (docs/universal-inbox/PLAN.md §7,
// §8; CONTRACT §17). Deterministic first (PARSERS §0, S2-10): a note whose first line is a shopping heading ("Shopping",
// "Grocery list", "To buy") followed by short item lines needs no model. The server can't see the user's lists, so the
// action names no list: the person picks one in review, and the device skips any item already on it. Anything that looks
// like prose, a price or a link is the model's. Pure: no network, no model, no logs.

import type { DomainAdapter, ExtractionInput, ProposedAction, ShoppingListDraft } from "../adapter.ts";
import { clean } from "./jsonld.ts";

const HEADING = /^(?:(?:my|the|weekly|weekend|quick|big)\s+)?(?:shopping|groceries|grocery|to[- ]?buy|supermarket|things to buy)(?:\s+(?:list|run|trip))?$/i;
const BULLET = /^(?:(?:[-*•·▪‣◦–—]|\[[ xX]?\])\s*|\d{1,2}[.)]\s+)/u;
const UNITS = "kg|g|l|ml|lb|lbs|oz|pack|packs|tin|tins|bottle|bottles|bag|bags|box|boxes|dozen|loaf|loaves|can|cans|jar|jars";
const MAX_ITEMS = 100, MAX_LINE = 60, MAX_WORDS = 6, MAX_TEXT = 4000;

type RawItem = { name: string; quantity: number | null; unit: string; quote: string };

/** One item line: its name and, when it prints them, a leading or trailing quantity and a unit ("2 x eggs", "500g flour",
 *  "milk x2", "2 eggs"). The quote is the whole line. */
function itemOf(line: string): RawItem | null {
  const num = (s: string) => Number(s.replace(",", "."));
  let m: RegExpExecArray | null;
  if ((m = /^(\d+(?:[.,]\d+)?)\s*[x×]\s+(.+)$/iu.exec(line))) return { name: m[2].trim(), quantity: num(m[1]), unit: "", quote: line };
  if ((m = /^(.+?)\s+[x×]\s*(\d{1,3})$/iu.exec(line))) return { name: m[1].trim(), quantity: num(m[2]), unit: "", quote: line };
  if ((m = new RegExp(`^(\\d+(?:[.,]\\d+)?)\\s*(${UNITS})\\b\\.?\\s+(?:of\\s+)?(.+)$`, "iu").exec(line))) return { name: m[3].trim(), quantity: num(m[1]), unit: m[2], quote: line };
  if ((m = /^(\d{1,3})\s+(\p{L}.*)$/u.exec(line))) return { name: m[2].trim(), quantity: num(m[1]), unit: "", quote: line };
  return { name: line, quantity: null, unit: "", quote: line };
}

function fromText(input: ExtractionInput): { raw: unknown; evidence: string } | null {
  const body = input.text;
  if (input.kind === "url" || !body || body.length > MAX_TEXT) return null;
  const lines = body.split(/\r\n|\r|\n/u).map((l) => l.trim()).filter(Boolean);
  if (lines.length < 3 || lines.length - 1 > MAX_ITEMS) return null;
  const heading = lines[0].replace(/\s*:\s*$/, "");
  if (!HEADING.test(heading)) return null;
  const items: RawItem[] = [];
  for (const raw of lines.slice(1)) {
    const line = raw.replace(BULLET, "").trim();
    // Prose, a price, a link, an address or a long line is not a list item: the model reads the note instead.
    if (!line || line.length > MAX_LINE || line.split(/\s+/).length > MAX_WORDS) return null;
    if (/[£€$¥₹]|https?:\/\/|www\.|@|\d[.,]\d{2}\b|[.!?]$/u.test(line)) return null;
    const item = itemOf(line);
    if (!item || !item.name || clean(item.name, 200) !== item.name) return null;
    items.push(item);
  }
  return { raw: { title: clean(heading, 200), items }, evidence: body };
}

export function proposeShopping(draft: ShoppingListDraft, _input?: ExtractionInput): ProposedAction | null {
  const items = draft.items.slice(0, 100).map((i) => {
    const out: { name: string; quantity?: number; unit?: string } = { name: i.name.slice(0, 200) };
    if (i.quantity !== null) out.quantity = i.quantity;
    if (i.unit) out.unit = i.unit.slice(0, 20);
    return out;
  });
  if (items.length === 0) return null;
  const payload: Extract<ProposedAction, { kind: "list.add_items" }>["payload"] = { items };
  if (draft.title) payload.list_hint = draft.title.slice(0, 200);
  return { kind: "list.add_items", payload, newIds: { items: items.length } };
}

export const shoppingListAdapter: DomainAdapter<"shopping_list"> = {
  domain: "shopping_list",
  actionKind: "list.add_items",
  deterministic: fromText,
  propose: proposeShopping,
};
