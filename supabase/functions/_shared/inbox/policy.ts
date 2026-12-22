// The Smart Inbox policy: PLAN §8's matrix as one pure function (ACCEPTANCE §1.14, §1.34, §3.28, §4.1-§4.4). The
// default is review. An action is filed without a person only when ALL hold: the user opted in (`auto_file`), the
// `auto_file` flag is on, the domain's threshold is met (D6), the target is private, the action is low-risk and
// reversible (a booking, a grocery receipt or a JSON-LD recipe), and the evidence is high (every printed field verified,
// nothing flagged, nothing dropped). Sensitive content, low evidence, conflicts, sharing, payments, invoices, splits,
// links and external actions always go to review. The model's own confidence is never an input. Personal targets are
// resolved on the device; the server only reports what it can see (match.ts). Pure: no network, no database, no logs.

import type { Flag, InboxDomain, ProposedAction, SensitiveClass, Validation } from "./adapter.ts";
import { type InboxActionPayload, type InboxResult, validateActionPayload } from "./contract.ts";
import { type MatchResult, type Question, questionFor } from "./match.ts";
import type { RouteResult } from "./router.ts";
import { type RuleDecision, withRuleFields } from "./rules.ts";

/** Domains the matrix names beyond the four slice domains. */
export type PolicyDomain = InboxDomain | "invoice" | "restaurant_split" | "payment" | "shopping_list" | "place";

export type ReviewReason =
  | "duplicate" | "consent_missing" | "quota_held" | "sensitive" | "external_action" | "ambiguous_target" | "shared_target"
  | "conflict" | "user_edited" | "validation_failed" | "low_evidence" | "no_action" | "extraction_failed" | "payment"
  | "invoice" | "split" | "link_needs_list" | "possible_duplicate" | "recipe_not_structured" | "totals_unchecked"
  | "not_opted_in" | "auto_file_off" | "threshold_not_met" | "unanchored" | "rule_conflict" | "rule_dismiss" | "rule_not_automated"
  | "domain_paused"
  /** S2-10: a shopping list names no list (the person picks one); a page that lists an event proves no booking. */
  | "list_needs_target" | "not_booked"
  /** S2-20: the adapter's flags copied as reasons, so the device says why the item waits (CONTRACT §17). */
  | "zone_assumed" | "recurrence_ignored" | "truncated";

export type PolicyInput = {
  domain: PolicyDomain;
  /** The router's status for the item (router.ts). */
  status: "extracted" | "review" | "failed";
  sensitive: SensitiveClass | null;
  flags: Flag[];
  /** The extraction's validation, or null when there is no draft. */
  validation: Validation | null;
  extractionKind: "det" | "model" | null;
  /** The router's `mustReview`: true unless the draft is fully evidenced with no flag. */
  mustReview: boolean;
  action: ProposedAction | null;
  /** An exact duplicate (same hash, or same reference and content). */
  duplicate: boolean;
  consent: boolean;
  quota: "ok" | "held";
  /** The user's `inbox_settings.auto_file` opt-in. */
  autoFile: boolean;
  /** Flag keys that are on: "auto_file", "domain:budget", "domain:places", "pause:<domain>" (the operator paused that
   *  domain: review only, CONTRACT §16.1), ... */
  flagsOn: readonly string[];
  /** D6: the domain's benchmark threshold is met (S2-15's report approved). Off until then. */
  thresholdMet: boolean;
  /** The server's match among the user's imports and visible shared trips (match.ts); null when not run. */
  match: MatchResult | null;
  /** Typed drafts that wait on a missing module, from the adapter (`budgetDraft`, `placeDraft`). */
  typedDrafts?: { kind: string; flag: string }[];
  /** A re-extraction over a user-edited action: the previous payload and the dotted paths the user changed. */
  edit?: { previous: Record<string, unknown>; edited: string[] };
  /** The item asks for an external action (book, pay, message, invite). Never done: a text suggestion only. */
  external?: boolean;
  /** The learned-rules decision for this action (S2-02; rules.ts `decideRules`). A rule only ever adds to the policy: it
   *  sets the fields it owns and may hold an item back, but it never lifts a hard gate. Null when rules weren't read. */
  rule?: RuleDecision | null;
  /** Read for nothing. The model's self-reported confidence never decides (PLAN §8). */
  modelConfidence?: number;
};

/** What the device shows as "Filed by your rule: ..." (stored in `inbox_actions.match.rule`). */
export type RuleNote = {
  source: RuleDecision["source"];
  /** The rule that decided, or the one that is only suggested or paused; null for a conflict. */
  rule_id: string | null;
  origin: "explicit" | "learned" | null;
  label: string | null;
  /** The rule's target decided this item (its fields are in the payload). */
  applied: boolean;
  /** The rule let the item be filed without review. */
  automated: boolean;
  explanation: string;
};

/** The one focused question for rules that disagree: which of them should decide. */
export type RuleQuestion = {
  kind: "which_rule"; prompt: string; options: { id: string; label: string; origin: "explicit" | "learned" }[]; allow_new: false;
};

export type Decision = {
  /** The import's next status: duplicate, consent_held, quota_held, needs_review (review) or ready (auto). */
  status: "duplicate" | "consent_held" | "quota_held" | "needs_review" | "ready";
  /** `inbox_actions.policy`. */
  policy: "auto" | "review";
  reasons: ReviewReason[];
  /** One focused question, when several trips match. */
  question: Question | RuleQuestion | null;
  /** The rule that decided, suggested or conflicted, for the explanation the device shows. */
  rule: RuleNote | null;
  /** Paths of fields to flag in review (a failed total, a currency or date). */
  fieldFlags: string[];
  /** Review shows the new values next to what exists (a conflict, or a user-edited field). */
  showBoth: boolean;
  /** The action carries nothing to apply, only a text suggestion (external actions). */
  suggestionOnly: boolean;
  /** Reuse this trip id (an earlier related import's `new_ids.trip`) instead of a fresh one. */
  reuseTripId: string | null;
  /** The action's fields that stay in review even when the rest is auto-filed. */
  reviewOnlyFields: string[];
  /** Typed drafts and whether their flag is on (they are stored either way). */
  typedDrafts: { kind: string; flag: string; enabled: boolean }[];
  /** The action to store, with user-edited fields kept (null when nothing is proposed). */
  action: ProposedAction | null;
};

const SLICE: PolicyDomain[] = ["booking", "receipt", "recipe", "link"];
/** Fields whose failure flags a field for the reviewer (PLAN §8 "Totals, currency or date fail validation"). */
const KEY_FIELD = /(?:^|\.)(?:total_minor|currency|price\.|purchased_on|date|start\.date|end\.date|time)\b|purchased_on|total/;

/** The policy input's fields that come from the router's result (the worker adds the rest). */
export function fromRoute(route: RouteResult): Pick<PolicyInput, "domain" | "status" | "sensitive" | "flags" | "validation" | "extractionKind" | "mustReview"> {
  return {
    domain: route.domain, status: route.status, sensitive: route.sensitive, flags: route.flags,
    validation: route.extraction?.validation ?? null, extractionKind: route.extraction?.kind ?? null, mustReview: route.mustReview,
  };
}

// ---------------------------------------------------------------- user edits

const get = (root: unknown, path: string): unknown => {
  let cur: unknown = root;
  for (const part of path.split(/[.[\]]+/).filter(Boolean)) {
    if (cur === null || typeof cur !== "object") return undefined;
    cur = (cur as Record<string, unknown>)[part];
  }
  return cur;
};
function set(root: Record<string, unknown>, path: string, value: unknown): void {
  const parts = path.split(/[.[\]]+/).filter(Boolean);
  let cur: Record<string, unknown> = root;
  for (let i = 0; i < parts.length - 1; i++) {
    const next = cur[parts[i]];
    if (next === null || typeof next !== "object") return;
    cur = next as Record<string, unknown>;
  }
  if (value === undefined) delete cur[parts[parts.length - 1]]; else cur[parts[parts.length - 1]] = value;
}
const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

/** The edited paths where a new payload would change what the user set. */
export function overwrittenEdits(previous: Record<string, unknown>, next: Record<string, unknown>, edited: string[]): string[] {
  return edited.filter((p) => !same(get(previous, p), get(next, p)));
}

/** The new payload with every user-edited field put back: a re-extraction never overwrites an edit. */
export function preserveEdits<T extends Record<string, unknown>>(previous: Record<string, unknown>, next: T, edited: string[]): T {
  const out = structuredClone(next) as Record<string, unknown>;
  for (const path of edited) set(out, path, get(previous, path));
  return out as T;
}

// ---------------------------------------------------------------- allocation

/** The proposed action with the server's ids: a fresh UUID for every record the device will create (or `reuseTripId`
 *  for the trip, so a related booking joins the same private trip), checked against the v1 contract. */
export function allocateIds(
  action: ProposedAction, newUuid: () => string, reuseTripId: string | null = null, shared: { bill?: string } = {},
): InboxResult<{ kind: ProposedAction["kind"]; payload: InboxActionPayload }> {
  const ids = (n: number) => Array.from({ length: n }, () => newUuid());
  let payload: unknown;
  if (action.kind === "trip.add_plans") {
    const trip = action.newIds.trip && action.payload.new_trip ? (reuseTripId ?? newUuid()) : undefined;
    payload = { ...action.payload, new_ids: trip ? { trip, plans: ids(action.newIds.plans) } : { plans: ids(action.newIds.plans) } };
    if (!trip) delete (payload as Record<string, unknown>).new_trip;
  } else if (action.kind === "receipt.create") payload = { ...action.payload, new_ids: { receipt: newUuid(), items: ids(action.newIds.items) } };
  else if (action.kind === "recipe.create") payload = { ...action.payload, new_ids: { recipe: newUuid() } };
  else if (action.kind === "expense.create") payload = { ...action.payload, new_ids: { bill: (shared.bill ??= newUuid()), line: newUuid() } };
  else if (action.kind === "bill.draft_split") {
    // An `expense.create` and a `bill.draft_split` of one import are alternatives: they share one `new_ids.bill`. The id is
    // always drawn, so a rerun's queue of earlier ids stays in step.
    const bill = newUuid();
    shared.bill ??= bill;
    payload = { ...action.payload, new_ids: { bill: shared.bill, lines: ids(action.newIds.lines) } };
  } else if (action.kind === "list.add_items") payload = { ...action.payload, new_ids: { items: ids(action.newIds.items) } };
  else payload = { ...action.payload, new_ids: { item: newUuid() } };
  const checked = validateActionPayload(action.kind, payload);
  return checked.ok ? { ok: true, value: { kind: action.kind, payload: checked.value } } : checked;
}

// ---------------------------------------------------------------- the matrix

/** Paths to flag for the reviewer: every hard failure, and any dropped total, currency or date; empty when it is clean. */
function validationFlags(v: Validation | null): string[] {
  if (!v) return [];
  const failed = [...v.issues.map((i) => i.path ?? i.code), ...v.abstained.map((a) => a.path)];
  const keyed = failed.filter((p) => KEY_FIELD.test(p));
  const flagged = [...keyed, ...(v.checks.totals === "mismatch" ? ["total_minor"] : [])];
  return v.issues.length > 0 && flagged.length === 0 ? [...new Set(failed)] : [...new Set(flagged)];
}

function base(input: PolicyInput): Decision {
  return {
    status: "needs_review", policy: "review", reasons: [], question: null, rule: null, fieldFlags: [], showBoth: false, suggestionOnly: false,
    reuseTripId: null, reviewOnlyFields: [],
    typedDrafts: (input.typedDrafts ?? []).map((t) => ({ ...t, enabled: input.flagsOn.includes(t.flag) })),
    action: input.action,
  };
}

/** The note and, for rules that disagree, the focused question; null note when no rule has anything to say. */
function ruleNote(r: RuleDecision | null | undefined): RuleNote | null {
  if (!r) return null;
  if (r.rule) return { source: r.source, rule_id: r.rule.id, origin: r.rule.origin, label: r.rule.label, applied: true, automated: r.automate, explanation: r.explanation };
  if (r.conflict.length > 0) return { source: "inference", rule_id: null, origin: r.conflict[0].origin, label: null, applied: false, automated: false, explanation: r.explanation };
  if (r.suggestion) return { source: "inference", rule_id: r.suggestion.rule.id, origin: r.suggestion.rule.origin, label: r.suggestion.rule.label, applied: false, automated: false, explanation: r.explanation };
  return null;
}
const review = (d: Decision, ...reasons: ReviewReason[]): Decision => ({ ...d, status: "needs_review", policy: "review", reasons: [...d.reasons, ...reasons] });
const held = (d: Decision, status: "duplicate" | "consent_held" | "quota_held", reason: ReviewReason): Decision =>
  ({ ...d, status, policy: "review", reasons: [reason], action: null, typedDrafts: [] });

/** Decides what happens to one extracted import: held, review (with a question, field flags or both sides), or auto. */
export function decide(input: PolicyInput): Decision {
  let d = base(input);

  // Holds first: they cost nothing and read nothing more.
  if (input.duplicate) return held(d, "duplicate", "duplicate");
  if (!input.consent) return held(d, "consent_held", "consent_missing");
  if (input.quota === "held") return held(d, "quota_held", "quota_held");

  // Never automatic, whatever the user opted into.
  if (input.sensitive) return review({ ...d, action: null }, "sensitive");
  // The operator paused the domain (S2-12's kill switch 'pause:<domain>'): whatever was read waits for a person.
  if (input.flagsOn.includes(`pause:${input.domain}`)) d = { ...d, reasons: [...d.reasons, "domain_paused"] };
  if (input.external) return review({ ...d, action: null, suggestionOnly: true }, "external_action");
  if (input.status === "failed") return review({ ...d, action: null }, "extraction_failed");
  if (input.domain === "payment") return review(d, "payment");
  if (input.domain === "invoice") return review(d, "invoice");
  if (input.domain === "restaurant_split") return review(d, "split");
  // Items for a list (a shopping list, or the lines kept from a reading whose own proposal couldn't be made): the server
  // can't see the user's lists, so the person picks one (S2-10).
  if (input.action?.kind === "list.add_items" && input.status === "extracted") {
    return review(input.domain === "shopping_list" ? d : { ...d, fieldFlags: validationFlags(input.validation) }, "list_needs_target");
  }
  if (!input.action || !SLICE.includes(input.domain) || input.status !== "extracted") {
    // Nothing to propose, but a failed total, currency or date is still shown to the person.
    const flagged = validationFlags(input.validation);
    return review({ ...d, action: null, fieldFlags: flagged }, ...(flagged.length ? ["validation_failed" as const] : []), "no_action");
  }

  // The target: the server sees only imports and shared trips.
  const m = input.match;
  if (m?.outcome === "several" && input.domain === "booking") return review({ ...d, question: questionFor(m) }, "ambiguous_target");
  const target = m && (m.outcome === "one" || m.outcome === "abstain") ? m.matches[0] : null;
  if (target?.ref.kind === "shared_trip") return review({ ...d, showBoth: m!.outcome === "abstain" }, "shared_target");
  if (m?.outcome === "abstain") d = { ...d, showBoth: true, reasons: [...d.reasons, "conflict"] };
  if (target?.ref.kind === "import" && target.tripId && input.domain === "booking") d = { ...d, reuseTripId: target.tripId };

  // Rules (S2-02): explicit, then learned, then this inference. They sit below every gate above: they set fields, hold an
  // item back or ask which rule wins, and never file anything the gates would not.
  const rule = input.rule ?? null;
  d = { ...d, rule: ruleNote(rule) };
  if (rule && rule.conflict.length > 0) {
    const options = rule.conflict.map((c) => ({ id: c.id, label: c.label, origin: c.origin }));
    return review({ ...d, question: { kind: "which_rule", prompt: "Two of your rules disagree about this. Which one should decide?", options, allow_new: false } }, "rule_conflict");
  }
  if (rule && rule.source !== "inference") {
    if (rule.outcome === "dismiss") d = { ...d, reasons: [...d.reasons, "rule_dismiss"] };
    else d = { ...d, action: { ...input.action, payload: withRuleFields(input.action.kind, input.action.payload as Record<string, unknown>, rule) } as ProposedAction };
  }

  // A re-extraction never overwrites what the user edited.
  if (input.edit && input.action) {
    const next = (d.action ?? input.action).payload as Record<string, unknown>;
    const hit = overwrittenEdits(input.edit.previous, next, input.edit.edited);
    if (input.edit.edited.length > 0) {
      d = { ...d, action: { ...(d.action ?? input.action), payload: preserveEdits(input.edit.previous, next, input.edit.edited) } as ProposedAction };
    }
    if (hit.length > 0) d = { ...d, showBoth: true, fieldFlags: [...d.fieldFlags, ...hit], reasons: [...d.reasons, "user_edited"] };
  }

  // Validation: a failed total, currency or date is flagged, and the item reviewed.
  const v = input.validation;
  const flagged = validationFlags(v);
  if (flagged.length > 0) d = { ...d, fieldFlags: [...new Set([...d.fieldFlags, ...flagged])], reasons: [...d.reasons, "validation_failed"] };
  // The adapter's own flags are shown as reasons (each also makes the item low_evidence below, so none is ever auto-filed).
  for (const flag of ["not_booked", "zone_assumed", "recurrence_ignored", "truncated"] as const) {
    if (input.flags.includes(flag)) d = { ...d, reasons: [...d.reasons, flag] };
  }
  if (!v || v.level !== "verified" || input.flags.length > 0 || input.mustReview) d = { ...d, reasons: [...d.reasons, "low_evidence"] };

  // A receipt that looks like one already filed is for a person to confirm.
  if (input.domain === "receipt" && m?.outcome !== undefined && m.outcome !== "none") d = { ...d, reasons: [...d.reasons, "possible_duplicate"] };
  if (d.reasons.length > 0) return review(d);

  // Auto-file gates (§8): every one must hold.
  if (rule && rule.source !== "inference" && !rule.automate) return review(d, "rule_not_automated");
  if (!input.autoFile) return review(d, "not_opted_in");
  if (!input.flagsOn.includes("auto_file")) return review(d, "auto_file_off");
  if (!input.thresholdMet) return review(d, "threshold_not_met");
  switch (input.domain) {
    case "link": return review(d, "link_needs_list");
    case "receipt":
      if (v?.checks.totals !== "ok") return review(d, "totals_unchecked");
      break;
    case "recipe":
      if (input.extractionKind !== "det") return review(d, "recipe_not_structured");
      d = { ...d, reviewOnlyFields: ["suggested_items"] };
      break;
    case "booking": {
      const plans = input.action.kind === "trip.add_plans" ? input.action.payload.plans : [];
      if (plans.length === 0 || !plans.every((p) => p.starts_at || p.start_date)) return review(d, "unanchored");
      break;
    }
    default: return review(d, "no_action");
  }
  return { ...d, status: "ready", policy: "auto" };
}
