// The receipt adapter: a shop receipt becomes a `receipt.create` action, a restaurant bill becomes an `expense.create`
// and a `bill.draft_split` (docs/universal-inbox/PLAN.md §7, §8; CONTRACT §8 and §17). Printed text is the model's, under
// the receipt schema and the validator that checks every amount, the currency, the date and that the lines add up
// (service, tip, tax added and discount lines included). The one deterministic read is a schema.org `Order` in a page's
// JSON-LD (PARSERS §2.5, S2-10), which needs no model. There is no personal budget module (A§3), so a shop receipt also
// yields a typed `budget.expense` draft behind flag `domain:budget`, and the dependency is reported (PROGRESS "Domain
// dependencies"). A restaurant bill never does: its expense is an action. Pure: no network, no model, no logs.

import type { DomainAdapter, ExtractionInput, ProposedAction, ReceiptDraft, TypedDraftProposal } from "../adapter.ts";
import { MAX_BILL_MINOR, validateTypedDraft } from "../contract.ts";
import { clean, type Dict, dayOf, isDict, jsonLdNodes, moneyOf, nameOf, numberText, typesOf } from "./jsonld.ts";

export const BUDGET_FLAG = "domain:budget";
export type BudgetExpenseDraft = {
  kind: "budget.expense"; flag: typeof BUDGET_FLAG; missingModule: "personal budget";
  merchant: string; purchased_on: string; currency: string; total_minor: number;
};

export function proposeReceipt(draft: ReceiptDraft): ProposedAction | null {
  // Every header field is required by the action; a receipt missing one goes to review as a draft, never filled in.
  if (!draft.merchant || !draft.purchased_on || !draft.currency || draft.total_minor === null) return null;
  const items = draft.items.slice(0, 200).map((i) => (i.quantity !== null ? { name: i.name, quantity: i.quantity, total_minor: i.total_minor } : { name: i.name, total_minor: i.total_minor }));
  return {
    kind: "receipt.create",
    payload: { merchant: draft.merchant, purchased_on: draft.purchased_on, currency: draft.currency, total_minor: draft.total_minor, items },
    newIds: { items: items.length },
  };
}

/** What a restaurant bill proposes (S2-10): a personal expense for the whole bill (ordinal 0) and a draft split with its
 *  lines and the printed extras (ordinal 1). They are alternatives: the worker gives both one `new_ids.bill`, so only one
 *  can ever be applied. Either is left out when the bill lacks what it needs; nothing is filled in. Always reviewed. */
export function proposeRestaurant(draft: ReceiptDraft): ProposedAction[] {
  if (!draft.merchant || !draft.currency) return [];
  const out: ProposedAction[] = [];
  const merchant = draft.merchant.slice(0, 200);
  if (draft.purchased_on && draft.total_minor !== null && draft.total_minor >= 1 && draft.total_minor <= MAX_BILL_MINOR) {
    out.push({ kind: "expense.create", payload: { title: merchant, spent_on: draft.purchased_on, currency: draft.currency, amount_minor: draft.total_minor }, newIds: {} });
  }
  const lines = draft.items.filter((i) => i.total_minor <= MAX_BILL_MINOR).slice(0, 200)
    .map((i) => (i.quantity !== null ? { name: i.name.slice(0, 200), quantity: i.quantity, total_minor: i.total_minor } : { name: i.name.slice(0, 200), total_minor: i.total_minor }));
  if (lines.length > 0) {
    const sum = (kind: string) => (draft.adjustments ?? []).filter((a) => a.kind === kind).reduce((n, a) => n + a.amount_minor, 0);
    const payload: Extract<ProposedAction, { kind: "bill.draft_split" }>["payload"] = { merchant, currency: draft.currency, lines };
    if (draft.purchased_on) payload.billed_on = draft.purchased_on;
    // A discount given both as savings and as a discount line counts once (CONTRACT §17.2).
    const extras = { service_minor: sum("service"), tip_minor: sum("tip"), tax_minor: sum("tax_added"), discount_minor: sum("discount") || draft.savings_minor || 0 };
    for (const [k, v] of Object.entries(extras)) if (v > 0 && v <= MAX_BILL_MINOR) (payload as unknown as Record<string, number>)[k] = v;
    if (draft.total_minor !== null && draft.total_minor <= MAX_BILL_MINOR) payload.total_minor = draft.total_minor;
    out.push({ kind: "bill.draft_split", payload, newIds: { lines: lines.length } });
  }
  return out;
}

/** The budget entry this receipt would make, held as a typed draft until a budget module exists. */
export function budgetDraft(draft: ReceiptDraft): BudgetExpenseDraft | null {
  if (!draft.merchant || !draft.purchased_on || !draft.currency || draft.total_minor === null) return null;
  return {
    kind: "budget.expense", flag: BUDGET_FLAG, missingModule: "personal budget",
    merchant: draft.merchant, purchased_on: draft.purchased_on, currency: draft.currency, total_minor: draft.total_minor,
  };
}

/** The typed drafts of a validated receipt: the budget entry of a shop receipt (a restaurant bill's expense is an action). */
export function receiptTypedDrafts(draft: ReceiptDraft): TypedDraftProposal[] {
  if (draft.kind === "restaurant") return [];
  const b = budgetDraft(draft);
  if (!b) return [];
  const checked = validateTypedDraft("budget.expense", { merchant: b.merchant, purchased_on: b.purchased_on, currency: b.currency, total_minor: b.total_minor });
  return checked.ok ? [{ kind: "budget.expense", flag: BUDGET_FLAG, draft: checked.value }] : [];
}

// ---------------------------------------------------------------- a schema.org Order (PARSERS §2.5)

/** `unit` times `n`, as a decimal string with at least two decimals ("9.00" x 2 is "18.00"); exact, no float. */
function timesPrice(unit: string, n: number): string {
  const [whole, frac = ""] = unit.split(".");
  const total = (BigInt(whole) * 10_000n + BigInt(frac.padEnd(4, "0"))) * BigInt(n);
  const decimals = (total % 10_000n).toString().padStart(4, "0").replace(/0+$/, "").padEnd(2, "0");
  return `${total / 10_000n}.${decimals}`;
}

function quantityOf(v: unknown): number {
  const raw = isDict(v) ? v.value : v;
  const n = typeof raw === "number" ? raw : typeof raw === "string" && /^\d{1,3}$/.test(raw.trim()) ? Number(raw.trim()) : 1;
  return Number.isInteger(n) && n >= 2 && n <= 999 ? n : 1;
}

/** An `Order` of the page as a raw receipt and the values it rests on. A cancelled or returned order makes no receipt. */
function fromOrder(input: ExtractionInput): { raw: unknown; evidence: string } | null {
  const order = jsonLdNodes(input.structured?.jsonLd).find((n) => typesOf(n).includes("Order"));
  if (!order) return null;
  const status = clean(order.orderStatus, 80).replace(/^.*[/#]/, "");
  if (status === "OrderCancelled" || status === "OrderReturned") return null;
  const merchant = nameOf(order.seller) || nameOf(order.merchant);
  if (!merchant) return null;
  const lines = [`Merchant: ${merchant}`];

  const day = dayOf(typeof order.orderDate === "string" ? order.orderDate : null);
  const date = day ? { value: day, quote: `Order date: ${day}` } : { value: "", quote: "" };
  if (day) lines.push(date.quote);
  const number = clean(order.orderNumber, 40);
  if (number) lines.push(`Order number: ${number}`);

  const priceCurrency = clean(order.priceCurrency, 3).toUpperCase();
  const invoiceTotal = isDict(order.partOfInvoice) ? moneyOf(order.partOfInvoice.totalPaymentDue) : null;
  const orderPrice = numberText(order.price);
  const total = orderPrice !== null && /^[A-Z]{3}$/.test(priceCurrency) ? { amount: orderPrice, currency: priceCurrency } : invoiceTotal;

  const offers = [order.acceptedOffer].flat().filter(isDict);
  const entries: { name: string; quantity: number | null; amount: number; quote: string; currency: string }[] = [];
  for (const offer of offers.slice(0, 200)) {
    const item: Dict = isDict(offer.itemOffered) ? offer.itemOffered : {};
    const name = clean(item.name ?? offer.name, 200);
    const unit = numberText(offer.price), currency = clean(offer.priceCurrency, 3).toUpperCase();
    if (!name || unit === null || !/^[A-Z]{3}$/.test(currency)) continue;
    const n = quantityOf(offer.eligibleQuantity);
    const line = timesPrice(unit, n);
    const quote = n > 1 ? `${n} x ${name} @ ${currency} ${unit} = ${currency} ${line}` : `${name} ${currency} ${unit}`;
    entries.push({ name, quantity: n > 1 ? n : null, amount: Number(line), quote, currency });
  }
  const currency = total?.currency ?? entries[0]?.currency ?? "";
  const items = entries.filter((e) => e.currency === currency);
  for (const e of items) lines.push(e.quote);
  const totalQuote = total ? `Total: ${total.currency} ${total.amount}` : "";
  if (totalQuote) lines.push(totalQuote);
  const discount = numberText(order.discount);
  const savings = discount !== null && currency ? { amount: Number(discount), quote: `Discount: ${currency} ${discount}` } : { amount: null, quote: "" };
  if (savings.quote) lines.push(savings.quote);
  if (items.length === 0 && !total) return null;

  return {
    raw: {
      merchant, date, currency, total: { amount: total ? Number(total.amount) : null, quote: totalQuote }, savings,
      items: items.map((e) => ({ name: e.name, quantity: e.quantity, amount: e.amount, quote: e.quote })), kind: "shop", adjustments: [],
    },
    evidence: lines.join("\n"),
  };
}

export const receiptAdapter: DomainAdapter<"receipt"> = {
  domain: "receipt",
  actionKind: "receipt.create",
  deterministic: fromOrder,
  propose: (draft) => (draft.kind === "restaurant" ? proposeRestaurant(draft)[0] ?? null : proposeReceipt(draft)),
  proposeAll: (draft) => (draft.kind === "restaurant" ? proposeRestaurant(draft) : [proposeReceipt(draft)].filter((a): a is ProposedAction => a !== null)),
  typedDrafts: receiptTypedDrafts,
};
