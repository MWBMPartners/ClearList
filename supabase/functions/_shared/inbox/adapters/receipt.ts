// The receipt adapter: a grocery receipt becomes a `receipt.create` action (docs/universal-inbox/PLAN.md §7, §8). No
// deterministic parse: receipts are printed text, so the model reads them under the grocery schema and the validator
// checks every amount, the currency, the date and that the lines add up. There is no personal budget module (A§3), so
// the same draft also yields a typed `budget.expense` draft behind flag `domain:budget`, and the dependency is reported
// (PROGRESS "Domain dependencies"). Pure: no network, no model, no logs.

import type { DomainAdapter, ProposedAction, ReceiptDraft } from "../adapter.ts";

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

/** The budget entry this receipt would make, held as a typed draft until a budget module exists. */
export function budgetDraft(draft: ReceiptDraft): BudgetExpenseDraft | null {
  if (!draft.merchant || !draft.purchased_on || !draft.currency || draft.total_minor === null) return null;
  return {
    kind: "budget.expense", flag: BUDGET_FLAG, missingModule: "personal budget",
    merchant: draft.merchant, purchased_on: draft.purchased_on, currency: draft.currency, total_minor: draft.total_minor,
  };
}

export const receiptAdapter: DomainAdapter<"receipt"> = {
  domain: "receipt",
  actionKind: "receipt.create",
  deterministic: () => null,
  propose: proposeReceipt,
};
