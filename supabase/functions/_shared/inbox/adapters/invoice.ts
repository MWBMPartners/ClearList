// The invoice adapter (docs/universal-inbox/PLAN.md §7, §8; CONTRACT §17; PARSERS §2.4, S2-10). An invoice is always
// reviewed. A PAID invoice with a printed issue date is a personal expense (`expense.create`, the bills module's Add
// Expense); a due or unknown one is the typed draft `reminder.suggest` behind `domain:invoices`, because no module holds a
// bill to pay or its due date, and recurring bills belong to shared lists only (a shared target and a collaborative
// change). Deterministic first: schema.org `Invoice` in a page's JSON-LD. Pure: no network, no model, no logs.

import type { DomainAdapter, InvoiceDraft, ProposedAction, TypedDraftProposal } from "../adapter.ts";
import { MAX_BILL_MINOR, TYPED_DRAFT_FLAGS, validateTypedDraft } from "../contract.ts";
import { clean, dayOf, isDict, jsonLdNodes, moneyOf, typesOf } from "./jsonld.ts";

/** An organisation-like provider's name; a `Person` (or an untyped value) is never read. */
function supplierOf(v: unknown): string {
  if (!isDict(v)) return "";
  const types = typesOf(v);
  return types.length > 0 && !types.includes("Person") ? clean(v.name, 200) : "";
}

function fromInvoice(input: { structured: { jsonLd?: unknown[] } | null }): { raw: unknown; evidence: string } | null {
  const node = jsonLdNodes(input.structured?.jsonLd).find((n) => typesOf(n).includes("Invoice"));
  if (!node) return null;
  const supplier = supplierOf(node.provider);
  if (!supplier) return null;
  const lines = [`Supplier: ${supplier}`];
  const reference = clean(node.confirmationNumber ?? node.identifier, 40);
  if (reference) lines.push(`Invoice number: ${reference}`);
  const dueDay = dayOf(typeof node.paymentDueDate === "string" ? node.paymentDueDate : typeof node.paymentDue === "string" ? node.paymentDue : null);
  const due = dueDay ? { value: dueDay, quote: `Due: ${dueDay}` } : { value: "", quote: "" };
  if (dueDay) lines.push(due.quote);

  const status = clean(node.paymentStatus, 80).replace(/^.*[/#]/, "");
  const paid = status === "PaymentComplete";
  const money = moneyOf(node.totalPaymentDue);
  // A paid invoice's amount is what it totalled; any other is what is still to pay (the validator refuses a paid status
  // beside an amount due).
  const amount = money ? { amount: Number(money.amount), quote: `${paid ? "Total" : "Amount due"}: ${money.currency} ${money.amount}` } : { amount: null, quote: "" };
  if (money) lines.push(amount.quote);
  const statusQuote = paid ? "Status: paid in full" : "";
  if (statusQuote) lines.push(statusQuote);

  return {
    raw: {
      supplier, reference, issued: { value: "", quote: "" }, due, currency: money?.currency ?? "",
      total: paid ? amount : { amount: null, quote: "" }, amount_due: paid ? { amount: null, quote: "" } : amount,
      status: paid ? "paid" : ["PaymentDue", "PaymentPastDue", "PaymentDeclined"].includes(status) ? "due" : "unknown", status_quote: statusQuote,
    },
    evidence: lines.join("\n"),
  };
}

/** A paid invoice with its issue date, total and currency: a personal expense. Anything else proposes no action. */
export function proposeInvoice(draft: InvoiceDraft): ProposedAction | null {
  if (draft.status !== "paid" || !draft.supplier || !draft.issued_on || !draft.currency || draft.total_minor === null) return null;
  if (draft.total_minor < 1 || draft.total_minor > MAX_BILL_MINOR) return null;
  const title = [draft.supplier, draft.reference].filter(Boolean).join(" ").slice(0, 200);
  return { kind: "expense.create", payload: { title, spent_on: draft.issued_on, currency: draft.currency, amount_minor: draft.total_minor }, newIds: {} };
}

/** The reminder a due or unknown invoice suggests: supplier, reference, dates and the amount still due, else the total. A
 *  paid invoice suggests none. Currency and amount go together. */
export function invoiceTypedDrafts(draft: InvoiceDraft): TypedDraftProposal[] {
  if (draft.status === "paid" || !draft.supplier) return [];
  const amount = draft.amount_due_minor ?? draft.total_minor;
  const out: Record<string, unknown> = { supplier: draft.supplier };
  if (draft.reference) out.reference = draft.reference;
  if (draft.issued_on) out.issued_on = draft.issued_on;
  if (draft.due_on) out.due_on = draft.due_on;
  if (draft.currency && amount !== null && amount >= 1 && amount <= MAX_BILL_MINOR) { out.currency = draft.currency; out.amount_minor = amount; }
  const checked = validateTypedDraft("reminder.suggest", out);
  return checked.ok ? [{ kind: "reminder.suggest", flag: TYPED_DRAFT_FLAGS["reminder.suggest"], draft: checked.value }] : [];
}

export const invoiceAdapter: DomainAdapter<"invoice"> = {
  domain: "invoice",
  actionKind: "expense.create",
  deterministic: fromInvoice,
  propose: proposeInvoice,
  typedDrafts: invoiceTypedDrafts,
};
