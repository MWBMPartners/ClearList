// Whether a first reading is sure enough to stand on its own, or a stronger model should read the item too (the owner's
// decision, 22 December 2026: Haiku reads first, Sonnet when Haiku's result isn't sure enough). The answer comes from what
// the validators found, never from a confidence the model reports: that number isn't calibrated (BRIEF.md §4). A reading is
// doubted when a check failed, when a value it needs was claimed without the evidence for it, when such a value is missing,
// or when many lines had to be dropped. A photo has no text to check a quote against, so only its own consistency counts;
// a person always reviews those. Pure TypeScript: no network, no database, no logs.

import type {
  AbstainReason, BookingDraft, DomainDraft, InboxDomain, InvoiceDraft, LinkDraft, ReceiptDraft, RecipeDraft, ShoppingListDraft, Validated,
} from "./adapter.ts";
import type { ChangeDraft } from "./schemas.ts";

/** Why a reading is doubted: `failed:` a hard check, `unsupported:` a claimed value without evidence, `missing:` a value the
 *  item needs, `dropped:` too many lines. Paths and codes only, never a value from the item. */
export type Doubt = `${"failed" | "unsupported" | "missing" | "dropped"}:${string}`;

/** The values a wrong or missing reading of which would mislead, per domain. A time zone, a price or a reference that was
 *  dropped leaves a smaller draft, not a wrong one. */
const NEEDED: Readonly<Record<InboxDomain, RegExp>> = {
  booking: /^bookings(?:\[\d+\]\.(?:title|(?:start|end)(?:\.(?:date|time))?))?$/,
  receipt: /^(?:purchased_on|currency|total_minor|adjustments)$/,
  recipe: /^(?:title|servings)$/,
  link: /^(?:title|place(?:\.name)?)$/,
  shopping_list: /^title$/,
  invoice: /^(?:supplier|due_on|currency|total_minor|amount_due_minor|status)$/,
  unknown: /^$/,
};
/** Lists whose dropped lines are counted: one lost line in ten or more is a doubt. */
const LINES = /^(items|ingredients|steps)$/;

function missing(domain: InboxDomain, draft: DomainDraft): string[] {
  switch (domain) {
    case "booking": return (draft as BookingDraft).bookings.flatMap((b, i) => b.start?.date ? [] : [`bookings[${i}].start.date`]);
    case "receipt": { const d = draft as ReceiptDraft; return [...(d.total_minor === null ? ["total_minor"] : []), ...(d.items.length === 0 ? ["items"] : [])]; }
    case "recipe": return (draft as RecipeDraft).ingredients.length === 0 ? ["ingredients"] : [];
    case "link": { const d = draft as LinkDraft; return d.title === null && d.place === null ? ["title"] : []; }
    case "shopping_list": return (draft as ShoppingListDraft).items.length === 0 ? ["items"] : [];
    case "invoice": { const d = draft as InvoiceDraft; return d.total_minor === null && d.amount_due_minor === null ? ["total_minor"] : []; }
    default: return [];
  }
}

function lines(draft: DomainDraft, list: string): number {
  const v = (draft as unknown as Record<string, unknown>)[list];
  return Array.isArray(v) ? v.length : 0;
}

/** The doubts about an extraction, in a fixed order; empty when it can stand on its own. */
export function doubtsOf(domain: InboxDomain, v: Validated<DomainDraft>): Doubt[] {
  const out = new Set<Doubt>(v.validation.issues.map((i): Doubt => `failed:${i.code}`));
  if (v.draft === null) { out.add("missing:draft"); return [...out]; }
  const dropped = new Map<string, number>();
  for (const { path } of v.validation.abstained as { path: string; reason: AbstainReason }[]) {
    if (LINES.test(path)) dropped.set(path, (dropped.get(path) ?? 0) + 1);
    else if (NEEDED[domain].test(path)) out.add(`unsupported:${path}`);
  }
  for (const [list, n] of dropped) if (n * 10 >= n + lines(v.draft, list)) out.add(`dropped:${list}`);
  for (const path of missing(domain, v.draft)) out.add(`missing:${path}`);
  return [...out];
}

/** The doubts about a change notice. It is read only when the rules saw words of a change and a reference the person has,
 *  so "no change here" contradicts them and is worth a second look. */
export function changeDoubtsOf(v: Validated<ChangeDraft>): Doubt[] {
  const out = new Set<Doubt>(v.validation.issues.map((i): Doubt => `failed:${i.code}`));
  if (v.draft === null) out.add("missing:notice");
  for (const { path } of v.validation.abstained) if (/^(?:statement|cancellation|refund)(?:\.|$)/.test(path)) out.add(`unsupported:${path}`);
  return [...out];
}
