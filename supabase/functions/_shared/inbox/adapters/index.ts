// The slice adapters, in the order the router tries them (router.ts reads `Object.values`): structured bookings and
// recipes first, then the generic link. S1-08 passes `SLICE_ADAPTERS` to `routeImport` as `deps.adapters`.

import type { AdapterRegistry, DomainDraft, ExtractionInput, ProposedAction, SliceDomain } from "../adapter.ts";
import { bookingAdapter } from "./booking.ts";
import { receiptAdapter } from "./receipt.ts";
import { recipeAdapter } from "./recipe.ts";
import { linkAdapter } from "./link.ts";

export { bookingAdapter, proposeBookings } from "./booking.ts";
export { BUDGET_FLAG, type BudgetExpenseDraft, budgetDraft, proposeReceipt, receiptAdapter } from "./receipt.ts";
export { recipeAdapter, suggestedItems } from "./recipe.ts";
export { linkAdapter, placeDraft, PLACES_FLAG, type PlaceSaveDraft, proposeBareLink, proposeLink } from "./link.ts";

export const SLICE_ADAPTERS: AdapterRegistry = {
  booking: bookingAdapter, receipt: receiptAdapter, recipe: recipeAdapter, link: linkAdapter,
};

/** The action a validated draft of `domain` proposes (null: nothing, so the import goes to review). */
export function proposeFor(domain: SliceDomain, draft: DomainDraft, input: ExtractionInput): ProposedAction | null {
  const adapter = SLICE_ADAPTERS[domain] as { propose(d: DomainDraft, i: ExtractionInput): ProposedAction | null } | undefined;
  return adapter ? adapter.propose(draft, input) : null;
}
