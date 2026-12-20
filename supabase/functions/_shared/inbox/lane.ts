// The lane an import's AI task prefers (docs/universal-inbox/CONTRACT.md §13 "Lanes by task", PLAN.md §5). A Pro month is
// 10 instant tasks (read within a minute or so, standard prices) and 30 overnight ones (the 01:00 UTC Message Batches run,
// half price). Which one an import uses depends on what it is, not on whether it came first that month: what a person
// wants now (a change to a booking, a booking, a quick note or list) prefers instant; what keeps until the morning (a
// receipt, a recipe, an invoice, a page or a scan the rules can't place) prefers overnight.
//
// Only free signals, the ones the rules read before any model request: the change cues (schemas.ts `changeCues`, the
// cues reconcile.ts reads notices by), the rules' domain guess (classify.ts `ruleGuess`) and the item's kind. The worker
// asks only when an import needs the model (the reservation is lazy), and only on the instant lane; the database
// reserves in this lane when it has room, falls back to the other one when it hasn't, and puts the person's own choice
// first (`inbox_settings.default_lane = 'overnight'` always prefers overnight; 20261221100000_inbox_smart_lanes).
// Pure: no network, no database, no logs.

import type { ExtractionInput } from "./adapter.ts";
import { ruleGuess } from "./classify.ts";
import type { Lane } from "./cost.ts";
import { prepareSource } from "./prompts.ts";
import { changeCues } from "./schemas.ts";

/**
 * The lane [input] prefers, first rule that applies:
 *   1. a cancellation or an amendment notice (a time, a date, a schedule or a booking changed): instant;
 *   2. the rules guess a booking: instant;
 *   3. the rules guess a receipt, a recipe or an invoice: overnight;
 *   4. a text item with no guess (a quick note, a shopping list): instant;
 *   5. anything else with no guess (a link the model must read, a file or a scan): overnight.
 * A refund alone is no reason to hurry: it falls through to the guess. Lines that read as instructions to a model are
 * ignored by both readers, so an injected line can't pick the lane.
 */
export function preferredLane(input: ExtractionInput): Lane {
  const source = prepareSource(input);
  const cues = changeCues(source.text);
  if (cues.includes("cancellation") || cues.includes("amendment")) return "instant";
  const guess = ruleGuess(source);
  if (guess === "booking") return "instant";
  if (guess !== null) return "overnight";
  return input.kind === "text" ? "instant" : "overnight";
}
