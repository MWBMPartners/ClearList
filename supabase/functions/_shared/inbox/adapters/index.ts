// The domain adapters, in the order the router tries them (router.ts reads `Object.values`): structured bookings and
// recipes first, then the generic link, then the remaining domains (S2-10). S1-08 passes `ALL_ADAPTERS` to `routeImport` as
// `deps.adapters`. `SLICE_ADAPTERS` is the four slice domains alone, as S1-09 registered them.

import type { AdapterRegistry, DomainDraft, ExtractionInput, ExtractDomain, ProposedAction, TypedDraftProposal } from "../adapter.ts";
import { bookingAdapter } from "./booking.ts";
import { receiptAdapter } from "./receipt.ts";
import { recipeAdapter } from "./recipe.ts";
import { linkAdapter } from "./link.ts";
import { shoppingListAdapter } from "./shopping.ts";
import { invoiceAdapter } from "./invoice.ts";

export { bookingAdapter, proposeBookings } from "./booking.ts";
export { BUDGET_FLAG, type BudgetExpenseDraft, budgetDraft, proposeReceipt, proposeRestaurant, receiptAdapter, receiptTypedDrafts } from "./receipt.ts";
export { recipeAdapter, suggestedItems } from "./recipe.ts";
export { linkAdapter, placeDraft, PLACES_FLAG, type PlaceSaveDraft, placeTypedDrafts, proposeBareLink, proposeLink } from "./link.ts";
export { proposeShopping, shoppingListAdapter } from "./shopping.ts";
export { proposeKeptLines } from "./kept-lines.ts";
export { invoiceAdapter, invoiceTypedDrafts, proposeInvoice } from "./invoice.ts";

export const SLICE_ADAPTERS: AdapterRegistry = {
  booking: bookingAdapter, receipt: receiptAdapter, recipe: recipeAdapter, link: linkAdapter,
};
/** Every domain with an adapter, in the order the router tries them: a page's invoice is read before the generic link that
 *  would otherwise claim it for its title, and the link adapter stays last (S2-10). */
export const ALL_ADAPTERS: AdapterRegistry = {
  booking: bookingAdapter, receipt: receiptAdapter, recipe: recipeAdapter, invoice: invoiceAdapter, shopping_list: shoppingListAdapter,
  link: linkAdapter,
};

type Loose = {
  propose(d: DomainDraft, i: ExtractionInput): ProposedAction | null;
  proposeAll?(d: DomainDraft, i: ExtractionInput): ProposedAction[];
  typedDrafts?(d: DomainDraft, i: ExtractionInput): TypedDraftProposal[];
};
const adapterOf = (registry: AdapterRegistry, domain: ExtractDomain) => registry[domain] as unknown as Loose | undefined;

/** The action a validated draft of `domain` proposes (null: nothing, so the import goes to review). */
export function proposeFor(domain: ExtractDomain, draft: DomainDraft, input: ExtractionInput, registry: AdapterRegistry = ALL_ADAPTERS): ProposedAction | null {
  return adapterOf(registry, domain)?.propose(draft, input) ?? null;
}

/** Every action it proposes, in ordinal order (a restaurant bill: an expense and a draft split). */
export function proposeAllFor(domain: ExtractDomain, draft: DomainDraft, input: ExtractionInput, registry: AdapterRegistry = ALL_ADAPTERS): ProposedAction[] {
  const a = adapterOf(registry, domain);
  if (!a) return [];
  if (a.proposeAll) return a.proposeAll(draft, input);
  const one = a.propose(draft, input);
  return one ? [one] : [];
}

/** The typed drafts of a validated draft, in the order the policy lists them, each checked by `validateTypedDraft`. */
export function typedDraftsFor(domain: ExtractDomain, draft: DomainDraft, input: ExtractionInput, registry: AdapterRegistry = ALL_ADAPTERS): TypedDraftProposal[] {
  return adapterOf(registry, domain)?.typedDrafts?.(draft, input) ?? [];
}
