// What a reading keeps when its own proposal can't be made: a link read from a picture has a title but no address, a
// receipt a total but no shop. The apps can only dismiss an action, so an import that was read (and paid for) but
// proposes nothing leaves the person nothing to accept or to clear. The values that were read become `list.add_items`
// lines instead: every released app shows them, asks which list they go on, and can dismiss them. Only validated values
// are used and none is made up; the policy never files them by itself. Pure: no network, no model, no logs.

import { moneyText } from "../../money.ts";
import type { BookingDraft, DomainDraft, ExtractDomain, InvoiceDraft, LinkDraft, ProposedAction, ReceiptDraft, RecipeDraft, Validation } from "../adapter.ts";

/** `list.add_items`' own limits (contract.ts). */
const MAX_NAME = 200, MAX_ITEMS = 100;

const cut = (text: string) => [...text.trim()].slice(0, MAX_NAME).join("").trim();

/** "Name, £23.40", or the name alone when there is no amount or no room for it. */
function withAmount(name: string, minor: number | null, currency: string | null): string {
  if (minor === null || !currency) return name;
  const line = `${name}, ${moneyText(minor, currency)}`;
  return [...line].length <= MAX_NAME ? line : name;
}

function linesOf(domain: ExtractDomain, draft: DomainDraft, validation: Validation): (string | null)[] {
  switch (domain) {
    case "link": { const d = draft as LinkDraft; return [d.title ?? d.place?.name ?? null]; }
    case "receipt": {
      const d = draft as ReceiptDraft;
      // A total the lines contradict failed its check, so it is left out.
      const total = validation.checks.totals === "mismatch" ? null : d.total_minor;
      if (d.merchant) return [withAmount(d.merchant, total, d.currency)];
      return total !== null && d.currency ? [withAmount("Receipt", total, d.currency)] : d.items.map((i) => i.name);
    }
    case "invoice": { const d = draft as InvoiceDraft; return d.supplier ? [withAmount(d.supplier, d.amount_due_minor || d.total_minor, d.currency)] : []; }
    case "recipe": return [(draft as RecipeDraft).title];
    case "booking": return (draft as BookingDraft).bookings.map((b) => b.title);
    // A shopping list's own proposal is these lines already.
    case "shopping_list": return [];
  }
}

/** The lines a validated draft of `domain` leaves to put on a list, or null when it holds nothing a person would know it by. */
export function proposeKeptLines(domain: ExtractDomain, draft: DomainDraft, validation: Validation): ProposedAction | null {
  const names = linesOf(domain, draft, validation).map((name) => cut(name ?? "")).filter(Boolean);
  const items = [...new Set(names)].slice(0, MAX_ITEMS).map((name) => ({ name }));
  return items.length > 0 ? { kind: "list.add_items", payload: { items }, newIds: { items: items.length } } : null;
}
