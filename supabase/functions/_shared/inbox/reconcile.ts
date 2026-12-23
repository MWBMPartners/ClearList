// Reconciliation of amendments, cancellations and refunds (docs/universal-inbox/BRIEF.md §4 "Reconciliation", PLAN.md
// §8, CONTRACT.md §8 and §15; batch S2-03). For one import it decides whether it is new, a repeat of something the
// person already has (a duplicate), an update of it, a cancellation, a refund, or uncertain. The key is an exact,
// printed reference (a booking reference, an order number); the provider, a flight or train number, the place and the
// day corroborate it; the model's own confidence never enters. A conflict abstains.
//
// The worker calls `reconcile(input, deps)` twice (S1-08 wires it; see CONTRACT §15):
//   1. before any paid step (no `route`): on the item's text only, by rules. A repeat delivery (the same text again) is
//      caught here, and so is a cancellation or a refund of something known that the rules can read: no model call and
//      no charge. Otherwise `next` says to extract (`routeImport`), or to read the notice (`routeChange`).
//   2. after the paid step (`route` or `change` set): on the validated draft, to tell an update from a new booking and
//      from a repeat.
// The server never writes personal data (PLAN §0 decision 4): it proposes trip.update_plans, trip.cancel_plans or
// receipt.refund, naming the records by the server ids the original action's apply used, each change guarded by the
// value it expects. A cancellation or a refund always goes to review. Raw references are only hashed (`keyedHash`).
// Pure apart from `deps`: no network, no database, no logs.

import type { BookingDraft, DeterministicResult, ExtractionInput, ProposedAction, ReceiptDraft, Validated } from "./adapter.ts";
import {
  type FieldChange, type InboxActionPayload, type PlanField, type ReceiptCreatePayload, type ReceiptRefundPayload, type TripAddPlansPayload,
  type TripCancelPlansPayload, type TripPlanDraft, type TripUpdatePlansPayload, validateActionPayload,
} from "./contract.ts";
import { placeWords } from "./match.ts";
import { BOOKING_REF_LABELS } from "../pii/lexicon.ts";
import { localDay, norm, prepareSource, suspectLine, unwrappedLines } from "./prompts.ts";
import type { RouteResult } from "./router.ts";
import { type ChangeDraft, changeCues, type ChangeKind, dateInQuote, noticeLines, validateChange, type ValidationContext } from "./schemas.ts";
import { looksLikeIcs, readIcs } from "../ics.ts";
import { happened, saysSo, toldReference, toldWeakly } from "./happened.ts";
import { fold, mayBeCodes, mostOf, strengthOf, tokensOf, unsayable, wholeOf, withRead } from "./codes.ts";
import { nameOf, namesIn, printedDays, SENDER } from "./names.ts";
import { dayIn } from "./printed.ts";
import { printedNumbers } from "./same.ts";
import { proposeBookings } from "./adapters/booking.ts";
import { proposeReceipt } from "./adapters/receipt.ts";

export const RECONCILE_VERSION = 1;

// ---------------------------------------------------------------- references, as keyed hashes

export type EntityKind = "booking" | "receipt";
/** ref: a booking reference or an order number; content: a delivery's normalised text (a repeat is caught before any
 *  paid step); receipt: a receipt's merchant, day, currency and total (corroboration only, never an exact id). */
export type RefKind = "ref" | "content" | "receipt";
export type RefKey = { kind: RefKind; hash: string };

// v2 (SECURITY_REVIEW_P1.md P1-L14): an HMAC under the server secret INBOX_REF_KEY. v1 was a plain SHA-256, so a short
// booking reference could be recovered from a database copy and the owner id; v1 never reached production data.
const HASH_LABEL = "clearlist-inbox-ref-v2";
/** The shortest INBOX_REF_KEY accepted (a 32-byte key written as hex is 64 characters). */
export const MIN_REF_KEY_LENGTH = 32;
let refKey: Promise<CryptoKey> | null = null;

/** Loads INBOX_REF_KEY, the server secret every reference hash is keyed with. inbox-worker calls it once per isolate,
 *  before serving; without it [keyedHash] refuses, so nothing is ever hashed without the key. */
export function configureRefKey(secret: string): void {
  if (secret.length < MIN_REF_KEY_LENGTH) throw new Error(`INBOX_REF_KEY must be at least ${MIN_REF_KEY_LENGTH} characters`);
  refKey = crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
}

/** HMAC-SHA256 (hex) under INBOX_REF_KEY of the owner, the kind and the value: the same reference of two owners hashes
 *  apart, no raw reference is stored by reconciliation, and without the key a hash says nothing about its reference. */
export async function keyedHash(owner: string, kind: RefKind, value: string): Promise<string> {
  if (!refKey) throw new Error("INBOX_REF_KEY is not configured: reference hashes are refused");
  const data = new TextEncoder().encode(`${HASH_LABEL}\u0000${owner.toLowerCase()}\u0000${kind}\u0000${value}`);
  const mac = new Uint8Array(await crypto.subtle.sign("HMAC", await refKey, data));
  return [...mac].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** A reference as it is keyed: upper-case letters and digits only ("wt-71204" and "WT 71204" are one reference). */
export const normalizeReference = (value: string): string => value.normalize("NFKC").toUpperCase().replace(/[^A-Z0-9]/g, "");
const MIN_REFERENCE = 5;

// "Booking reference: ZK4M9P", "Order ref: HLT-31877", "Confirmation number: 7740215", "Ticket no. WT-71204". The "#" owns
// the whitespace after it (S2-H1): "\s*#?\s*" split a long run of spaces every possible way.
const LABELLED_REF = /\b(?:booking|reservation|confirmation|ticket|pnr|order|receipt|transaction|invoice)(?:\s+(?:reference|ref\.?|number|no\.?|code|id))?\s*(?:[:#]|\bno\.)\s*(?:#\s*)?([A-Za-z0-9][A-Za-z0-9/-]{3,24})(?![A-Za-z0-9/-])/giu;
// "Refund for order RH-55120", "booking ZK4M9P has been changed": unlabelled, so a digit is required.
const NAMED_REF = /\b(?:[Oo]rder|[Bb]ooking|[Rr]eservation|[Tt]icket)\s+(?:no\.?\s*|number\s*|#\s*)?([A-Z0-9][A-Z0-9/-]{3,24})(?![A-Za-z0-9/-])/gu;
// The other ways a booking's own reference is printed: "Ref QV771803", "Your reference is QV-771803", "Booking ref QV 771803",
// "Buchungsnummer QV771803". The label says less than those above, so a digit is required; a number that is the person's and not a
// booking's ("Customer ref", "Membership reference"), or what a payment is to say, is left out.
const NOT_A_BOOKING = "customer|client|member|membership|loyalty|account|policy|payment|supplier|tax|employee|staff|patient|student|case|claim";
const OWN_REF = new RegExp(`(?<![\\p{L}\\p{N}])(?<!(?:${NOT_A_BOOKING})[ \\t]{1,3})(?:(?:(?:booking|reservation|confirmation|ticket|order)\\s{1,3})?(?:reference|ref\\.?)(?:\\s{1,3}(?:number|no\\.?|code))?`
  + `|(?:booking|reservation|confirmation|ticket|order)\\s{1,3}(?:number|code|no\\.?|id)|${BOOKING_REF_LABELS})`
  + `(?:\\s{0,3}[:：#=–-]{1,2}|\\s{1,3}(?:is|ist|es|est|è|é)(?![\\p{L}]))?\\s{0,3}(?<![\\p{L}\\p{N}])([A-Za-z]{2,3} \\d{4,10}|[A-Za-z0-9][A-Za-z0-9/-]{3,24})(?![\\p{L}\\p{N}/-])`, "giu");
/** A date is no reference, whatever is printed before it. */
const DATE_SHAPE = /^(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/](?:\d{4}|\d{2})|\d{1,2}[-/]\d{4}|\d{4}[-/]\d{1,2})$/;
// "Flight BB 108", "Train service 1A24": a leg's number, labelled.
const LEG_NUMBER = /\b(?:[Ff]light|[Tt]rain(?: service)?|[Ss]ervice)\s+([A-Z0-9]{2}\s?\d{1,4}[A-Z]?|\d[A-Z]\d{2})(?![A-Za-z0-9])/gu;

/** The lines references are read on: a label alone on its line goes with the value alone under it, and a value broken after
 *  its hyphen with its other half. */
function referenceLines(text: string | null): string[] {
  const lines = (text ?? "").split(/\r\n|\r|\n|\f/u).map((l) => l.trim()).filter((l) => !suspectLine(l));
  const out: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const next = lines[i + 1] ?? "";
    if (/[A-Z0-9][-/]$/.test(lines[i]) && /^[A-Z0-9]/.test(next)) { out.push(lines[i] + next); i++; }
    else if (/^[A-Z0-9][A-Z0-9/-]{4,24}$/.test(next) && /\p{L}/u.test(lines[i]) && lines[i].length <= 40 && !/\d/.test(lines[i])) out.push(`${lines[i]} ${next}`);
    else out.push(lines[i]);
  }
  // A label that wraps itself ("quote your booking" / "reference QV771803").
  return [...out, ...unwrappedLines(text).filter((l) => !out.includes(l) && !suspectLine(l))];
}

/** The references `text` prints after a label, as printed, at most 10: upper-case, at least 5 letters and digits, and a
 *  digit unless it is 6 or more letters (a PNR). Lines that read as instructions to a model are skipped. `named`: only
 *  what is labelled as a booking's or an order's in so many words. */
function scanReferences(text: string | null, named = false): string[] {
  const out: string[] = [], seen: string[] = [];
  const take = (raw: string, needDigit: boolean) => {
    if (!/^[A-Z0-9/-]+(?: \d+)?$/.test(raw) || DATE_SHAPE.test(raw)) return;
    const ref = normalizeReference(raw);
    const digit = /\d/.test(ref);
    if (ref.length < MIN_REFERENCE || (needDigit && !digit) || (!digit && ref.length < 6) || seen.includes(ref)) return;
    seen.push(ref);
    out.push(raw);
  };
  for (const line of named ? (text ?? "").split(/\r\n|\r|\n|\f/u).filter((l) => !suspectLine(l)) : referenceLines(text)) {
    for (const m of line.matchAll(LABELLED_REF)) take(m[1], false);
    for (const m of line.matchAll(NAMED_REF)) take(m[1], true);
    if (!named) for (const m of line.matchAll(OWN_REF)) take(m[1], true);
    if (out.length >= 10) break;
  }
  return out.slice(0, 10);
}

/** `scanReferences`, normalised (as they are keyed). */
export const printedReferences = (text: string | null): string[] => scanReferences(text).map(normalizeReference);

/** Whether `text` prints a flight or train number (normalised, "BB108"), allowing a space or "-" between its parts. */
function mentionsNumber(text: string, number: string): boolean {
  const parts = number.match(/[A-Z]+|\d+/g);
  if (!parts) return false;
  return new RegExp(`(?<![A-Za-z0-9])${parts.join("[\\s-]?")}(?![A-Za-z0-9])`, "iu").test(text);
}

/** The calendar an item carries, as the booking adapter reads it: the structured `ics`, else the text when it is one. */
const calendarOf = (input: ExtractionInput): string | null => input.structured?.ics ?? (looksLikeIcs(input.text) ? input.text : null);

/** The UIDs of the calendar `input` carries: events it would file, or a cancellation it names (none when it is no calendar). */
function icsUidsOf(input: ExtractionInput): string[] {
  const calendar = calendarOf(input);
  const read = calendar ? readIcs(calendar, { timeZone: input.timeZone }) : null;
  return read?.kind === "events" ? read.uids : read?.kind === "notice" ? read.notice.uids : [];
}

// ---------------------------------------------------------------- what the server knows (inbox_reconcile_lookup)

/** One booking leg as the entity knows it: the plan's server id (the origin action's `new_ids.plans[i]`) and the plan
 *  fields as last proposed. Never a raw reference. */
export type BookingLeg = {
  plan: string; kind: string; number: string | null; title: string;
  starts_at?: string; ends_at?: string; start_date?: string; end_date?: string; place?: string; cancelled?: true;
};
export type BookingSnapshot = {
  v: 1; kind: "booking"; provider: string[]; legs: BookingLeg[]; price: { amount_minor: number; currency: string } | null;
};
/** `total_minor` is the receipt's total as last proposed (net of the refunds recorded). */
export type ReceiptSnapshot = {
  v: 1; kind: "receipt"; receipt: string; merchant: string | null; purchased_on: string | null; currency: string | null;
  total_minor: number | null; refunded_minor: number;
};
export type Snapshot = BookingSnapshot | ReceiptSnapshot;

/** An entity as `inbox_reconcile_lookup` answers it. `version` and `snapshot` are as of before this import's own
 *  version (so a rerun decides the same); `linked` is this import's earlier link to it, if any. */
export type EntityView = {
  id: string; kind: EntityKind; state: "active" | "cancelled" | "refunded";
  version: number; latest_version: number;
  origin_import: string; origin_action: string | null; origin_state: string | null;
  /** The ids the origin action allocated (its `new_ids`): the only ones a reconciling action may name (P1-L1). Missing means unknown. */
  origin_ids?: { plans: string[]; receipt: string | null } | null;
  matches: { kind: RefKind; hash: string; import: string }[];
  snapshot: Snapshot | null;
  linked: { relation: string; version: number | null; action: string | null } | null;
};

// ---------------------------------------------------------------- the decision

export type ReconcileOutcome = "continue" | "new" | "duplicate" | "update" | "cancellation" | "refund" | "uncertain";
/** What the worker does next. extract: run the router (the paid step); read_change: run `routeChange` on the notice,
 *  then reconcile again with `change`; settle: nothing more to read, store the decision. */
export type ReconcileNext = "extract" | "read_change" | "settle";
export type ReconcileReason =
  | "content_repeat" | "same_facts" | "related" | "no_reference" | "no_entity" | "several_entities" | "reference_unverified"
  | "kind_conflict" | "provider_conflict" | "uncorroborated" | "legs_changed" | "date_moved" | "title_changed" | "origin_not_applied"
  | "origin_dismissed" | "no_target" | "already_cancelled" | "partial_cancellation" | "number_mismatch" | "date_mismatch"
  | "which_legs" | "currency_mismatch" | "over_refund" | "refund_unread" | "booking_refund" | "possible_duplicate"
  | "cancellation_unlinked" | "refund_unlinked" | "amendment_unlinked" | "mixed_notice" | "nothing_to_apply" | "review_only"
  | "entity_cancelled" | "not_reconcilable" | "facts_differ" | "unreadable_notice";

/** The automatic-filing gates the policy already enforces (policy.ts): all must hold before an update is auto-filed. */
export type ReconcileGates = { autoFile: boolean; autoFileFlag: boolean; thresholdMet: boolean };

export type ReconcileInput = {
  /** The import's owner (from the database, never the envelope): every hash is keyed by it. */
  owner: string;
  importId: string;
  /** The extraction version the worker stores (null before the paid step). */
  extractionVersion?: number | null;
  input: ExtractionInput;
  /** The router's result (stage 2). */
  route?: RouteResult | null;
  /** The adapter's proposal for the route's draft (adapters/index.ts `proposeFor`); computed when left out. */
  proposed?: ProposedAction | null;
  /** `routeChange`'s reading, when stage 1 answered `next: "read_change"`. */
  change?: Validated<ChangeDraft> | null;
  gates?: ReconcileGates;
  /** The general reading is on for this person: a notice about nothing known here is still read, for what it says and for the
   *  item it may be about (same.ts). */
  described?: boolean;
};

export type ReconcileDeps = {
  /** `inbox_reconcile_lookup(p_owner, p_import, p_refs)`: the owner's entities known by any of `refs`. */
  lookup(refs: RefKey[]): Promise<EntityView[]>;
  newUuid(): string;
};

export type ReconcileRelation = "origin" | "amends" | "cancels" | "refunds" | "duplicates" | "uncertain";
/** `inbox_reconcile_record`'s p_record. */
export type ReconcileRecord = {
  relation: ReconcileRelation;
  entity: string | null;
  entity_kind?: EntityKind;
  base_version?: number;
  state?: "active" | "cancelled";
  extraction_version: number | null;
  action: string | null;
  duplicate_of?: string;
  refs: RefKey[];
  snapshot: Snapshot | null;
  changed: string[];
  reasons: string[];
};

export type ReconcileActionKind = "trip.update_plans" | "trip.cancel_plans" | "receipt.refund";
type OriginFacts =
  | { kind: "booking"; numbers: (string | null)[]; provider: string[]; price: BookingSnapshot["price"] }
  | { kind: "receipt"; merchant: string | null; purchased_on: string | null; currency: string | null; total_minor: number | null };

export type ReconcileDecision = {
  v: 1;
  stage: "preflight" | "extracted";
  outcome: ReconcileOutcome;
  next: ReconcileNext;
  /** The entity it concerns (for new: none yet). */
  entity: { id: string; kind: EntityKind; version: number } | null;
  /** The action to store instead of the adapter's: always validated against CONTRACT §8. */
  action: { kind: ReconcileActionKind; payload: InboxActionPayload } | null;
  /** Store the adapter's own proposal (new, or uncertain with nothing better), under the normal policy for new and
   *  always in review for uncertain. */
  keepProposed: boolean;
  /** For `action`: auto only for a safe update with every gate open; a cancellation or a refund never. */
  policy: "review" | "auto";
  /** The import's status when reconciliation settles it (duplicate, needs_review, ready); null: the normal policy. */
  status: "duplicate" | "needs_review" | "ready" | null;
  /** false: never charge (a repeat, or settled without a model); null: charge as the router says (`route.charge`). */
  charge: false | null;
  uncertain: boolean;
  reasons: ReconcileReason[];
  changed: string[];
  /** The import this one repeats, when known (a repeat of the same text). */
  duplicateOf: string | null;
  /** Complete with `recordFor` once the action is stored, then pass to `inbox_reconcile_record`; null: record nothing. */
  record: ReconcileRecord | null;
  /** For `recordFor` (a new entity's facts until its action's ids exist). */
  origin: OriginFacts | null;
  /** For an origin record that the database refused because another capture took one of its keys since: its keys chosen again. */
  keep?: () => Promise<RefKey[]>;
};

const decision = (stage: ReconcileDecision["stage"], outcome: ReconcileOutcome, over: Partial<ReconcileDecision> = {}): ReconcileDecision => ({
  v: 1, stage, outcome, next: "settle", entity: null, action: null, keepProposed: false, policy: "review", status: null, charge: null,
  uncertain: outcome === "uncertain", reasons: [], changed: [], duplicateOf: null, record: null, origin: null, ...over,
});
const entityRef = (e: EntityView) => ({ id: e.id, kind: e.kind, version: e.version });
const uniq = <T>(xs: T[]) => [...new Set(xs)];

// ---------------------------------------------------------------- the device's guard rule (reference semantics)

type Value = string | number | null;
/** A record's fields as the device holds them, by contract field name (a plan: title, starts_at, ...; a receipt:
 *  total_minor). A missing field is unset (null). */
export type GuardedRecord = Record<string, Value | undefined>;
/** A plan's start (starts_at, start_date) and end (ends_at, end_date) each change together: both guards hold or
 *  neither field changes, so a plan never ends up with a time and a date for one end. */
const GROUPS: readonly (readonly string[])[] = [["starts_at", "start_date"], ["ends_at", "end_date"]];
const groupsOf = (changes: FieldChange<string, Value>[]) => {
  const out: FieldChange<string, Value>[][] = [];
  for (const g of GROUPS) { const part = changes.filter((c) => g.includes(c.field)); if (part.length) out.push(part); }
  for (const c of changes) if (!GROUPS.some((g) => g.includes(c.field))) out.push([c]);
  return out;
};
const current = (r: GuardedRecord, f: string): Value => r[f] ?? null;

/**
 * How a device applies a guarded change set (CONTRACT §8; S2-04 follows this rule): a change lands only where the
 * record still holds its `from`; where the record already holds `to` it is done (a replay changes nothing); anywhere
 * else the person has edited it since, so it is kept and reported, never overwritten. A start or end pair moves
 * together. Returns the new record and the fields applied, already done, and kept.
 */
export function applyGuarded(record: GuardedRecord, changes: FieldChange<string, Value>[]): { record: GuardedRecord; applied: string[]; already: string[]; kept: string[] } {
  const out = { ...record };
  const applied: string[] = [], already: string[] = [], kept: string[] = [];
  for (const group of groupsOf(changes)) {
    if (group.every((c) => current(record, c.field) === c.to)) { already.push(...group.map((c) => c.field)); continue; }
    if (!group.every((c) => current(record, c.field) === c.from || current(record, c.field) === c.to)) { kept.push(...group.map((c) => c.field)); continue; }
    for (const c of group) { if (c.to === null) delete out[c.field]; else out[c.field] = c.to; }
    applied.push(...group.map((c) => c.field));
  }
  return { record: out, applied, already, kept };
}

/**
 * How a device undoes a guarded change set (the compensation `inbox_undo` records): a field goes back to `from` only
 * while it still holds the `to` the change set; one edited since keeps the person's value ("You've changed this since;
 * it was kept"). A pair moves back together. Never touches a field the change set didn't name.
 */
export function compensateGuarded(record: GuardedRecord, changes: FieldChange<string, Value>[]): { record: GuardedRecord; restored: string[]; kept: string[] } {
  const out = { ...record };
  const restored: string[] = [], kept: string[] = [];
  for (const group of groupsOf(changes)) {
    if (!group.every((c) => current(record, c.field) === c.to)) { kept.push(...group.map((c) => c.field)); continue; }
    for (const c of group) { if (c.from === null) delete out[c.field]; else out[c.field] = c.from; }
    restored.push(...group.map((c) => c.field));
  }
  return { record: out, restored, kept };
}

// ---------------------------------------------------------------- reading a notice without a model

const MONEY = /(?:(£|€|\$|GBP|EUR|USD)\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:[.,]\d{1,2})?)|(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d+(?:[.,]\d{1,2})?)\s?(GBP|EUR|USD|£|€))(?![\d.,])/giu;
const SYMBOL: Record<string, string> = { "£": "GBP", "€": "EUR", GBP: "GBP", EUR: "EUR", USD: "USD" };
const REGION = (locale: string) => /^[A-Za-z]{2,3}[_-]([A-Za-z]{2})\b/.exec(locale)?.[1].toUpperCase() ?? null;

/** The one amount a refund line prints, as the change schema's raw refund; null when it prints none or several. */
function refundIn(line: string, locale: string): { amount: number; currency: string } | null {
  const found = [...line.matchAll(MONEY)];
  if (found.length !== 1) return null;
  const m = found[0];
  const unit = (m[1] ?? m[4]).toUpperCase();
  const currency = unit === "$" ? (REGION(locale) === "US" ? "USD" : null) : SYMBOL[unit] ?? null;
  const digits = (m[2] ?? m[3]).replace(/,(?=\d{3}\b)/g, "").replace(",", ".");
  const amount = Number(digits);
  return currency && Number.isFinite(amount) && amount > 0 ? { amount, currency } : null;
}

/**
 * Reads a cancellation or a refund notice by rules, in the change schema's raw shape, for the same validator as the
 * model's reading (schemas.ts `validateChange`). The statement is the first line with the strongest cue, the
 * references are the labelled ones, and a refund's amount is the one amount on a refund line. Null for anything else
 * (an amendment's new details always need the extraction).
 */
export function readChange(input: ExtractionInput): DeterministicResult | null {
  const text = input.text;
  if (!text || text.length > 20_000) return null;
  const cues = changeCues(text);
  const kind: ChangeKind | undefined = cues.includes("cancellation") ? "cancellation" : cues.includes("refund") ? "refund" : undefined;
  if (!kind) return null;
  const lines = noticeLines(text);
  const cueLine = (k: ChangeKind) => lines.find((l) => l.length <= 300 && CUE_TEST[k](l));
  const statement = cueLine(kind);
  const references = scanReferences(text);
  if (!statement || references.length === 0) return null;
  // The legs a cancellation names: labelled numbers on its cancellation lines.
  const numbers = kind === "cancellation"
    ? uniq(lines.filter((l) => l.length <= 300 && CUE_TEST.cancellation(l)).flatMap((l) => [...l.matchAll(LEG_NUMBER)].map((m) => m[1]))).slice(0, 20) : [];
  let refund = { amount: null as number | null, currency: "", quote: "", date: { value: "", quote: "" } };
  const refundLines = lines.filter((l) => l.length <= 300 && CUE_TEST.refund(l));
  // A line and the sentence it is part of are one: the sentence counts only when no line has the amount by itself.
  const readable = refundLines.map((l) => ({ l, r: refundIn(l, input.locale) })).filter((x) => x.r !== null);
  const amounts = readable.filter((x) => !readable.some((y) => y !== x && x.l.includes(y.l)));
  if (amounts.length === 1) refund = { amount: amounts[0].r!.amount, currency: amounts[0].r!.currency, quote: amounts[0].l, date: { value: "", quote: "" } };
  else if (kind === "refund") return null; // a refund whose amount the rules can't read is the model's (or a person's)
  return {
    raw: { kind, references, statement, cancellation: { scope: "unknown", numbers }, refund },
    evidence: text,
  };
}
const CUE_TEST: Record<ChangeKind, (line: string) => boolean> = {
  cancellation: (l) => changeCues(l).includes("cancellation"),
  refund: (l) => changeCues(l).includes("refund"),
  amendment: (l) => changeCues(l).includes("amendment"),
};

/** The validation context for a notice read from `input`'s own text. */
function noticeContext(input: ExtractionInput): ValidationContext {
  const source = prepareSource({ ...input, title: null, url: null, file: null, kind: "text" });
  return { haystack: source.evidence, locale: input.locale, capturedDay: localDay(input.capturedAt, input.timeZone), url: null, flags: [] };
}

// ---------------------------------------------------------------- the entry point

/**
 * Reconciles one import. Before the paid step (no `route`, no `change`) it reads only the item's text, by rules; after
 * it, the validated draft. See the file header and CONTRACT §15 for where the worker calls it.
 */
export async function reconcile(input: ReconcileInput, deps: ReconcileDeps): Promise<ReconcileDecision> {
  if (input.change) return afterChange(input, deps, input.change);
  if (input.route) return afterExtraction(input, deps, input.route);
  return preflight(input, deps);
}

type Keys = { keys: RefKey[]; content: string | null; refs: Map<string, string> };

/** The hashes to look up: the text's content, and each reference (hash → normalised reference). */
async function keysFor(owner: string, text: string | null, references: string[]): Promise<Keys> {
  const keys: RefKey[] = [];
  const content = text && text.trim() ? await keyedHash(owner, "content", norm(text)) : null;
  if (content) keys.push({ kind: "content", hash: content });
  const refs = new Map<string, string>();
  for (const r of uniq(references.map(normalizeReference)).filter((r) => r.length >= MIN_REFERENCE).slice(0, 20)) {
    const hash = await keyedHash(owner, "ref", r);
    refs.set(hash, r);
    keys.push({ kind: "ref", hash });
  }
  return { keys, content, refs };
}

/** How many bookings may share a code or a name: each keeps it under a key of its own, since the database gives a key to one only. */
const SHARED = 3;
const nth = (what: string, n: number) => n === 1 ? what : what.replace(":", `#${n}:`);
/** Every key `of` (what is keyed, and what it stands for) may be kept under. */
async function sharedKeysFor(owner: string, of: (readonly [string, string])[]): Promise<Map<string, string>> {
  return new Map(await Promise.all(of.flatMap(([what, is]) => Array.from({ length: SHARED }, async (_, i) => [await keyedHash(owner, "ref", nth(what, i + 1)), is] as const))));
}
/** The most keys one lookup may ask for (`inbox_reconcile_lookup`). */
const LOOKUP = 50;
async function lookAll(deps: ReconcileDeps, keys: RefKey[]): Promise<EntityView[]> {
  const found = new Map<string, EntityView>();
  for (let i = 0; i < keys.length; i += LOOKUP) for (const e of await deps.lookup(keys.slice(i, i + LOOKUP))) {
    const had = found.get(e.id);
    found.set(e.id, had ? { ...had, matches: [...had.matches, ...e.matches] } : e);
  }
  return [...found.values()];
}
const uniqKeys = (keys: RefKey[]): RefKey[] => [...new Map(keys.map((x) => [`${x.kind}:${x.hash}`, x])).values()];
const refKeys = (hashes: Iterable<string>): RefKey[] => [...hashes].map((hash) => ({ kind: "ref", hash }));
/** For each of `wanted`, its first key that nothing of theirs has: the database takes no new thing under a key in use. */
async function freeKeysFor(owner: string, deps: ReconcileDeps, wanted: string[]): Promise<RefKey[]> {
  const each = await Promise.all(wanted.map((what) => Promise.all(Array.from({ length: SHARED }, (_, i) => keyedHash(owner, "ref", nth(what, i + 1))))));
  if (each.length === 0) return [];
  const taken = new Set((await lookAll(deps, refKeys(each.flat()))).flatMap((e) => e.matches.map((m) => m.hash)));
  return refKeys(each.flatMap((keys) => keys.find((h) => !taken.has(h)) ?? []));
}

const byRef = (found: EntityView[]) => found.filter((e) => e.matches.some((m) => m.kind === "ref"));
/** The person dismissed or undid what the entity's first import proposed (or a rerun replaced it). */
/** Whether plan [id] is one the entity's origin action allocated. Unknown (an older lookup) is no. */
const ownsPlan = (e: EntityView, id: string) => !!e.origin_ids && Array.isArray(e.origin_ids.plans) && e.origin_ids.plans.some((p) => String(p).toLowerCase() === id.toLowerCase());
const ownsReceipt = (e: EntityView, id: string) => typeof e.origin_ids?.receipt === "string" && e.origin_ids.receipt.toLowerCase() === id.toLowerCase();
const originGone = (e: EntityView) => !!e.origin_state && ["dismissed", "undone", "superseded"].includes(e.origin_state);
/** Whether one of `references` is a booking's this person has from an earlier capture, unless they turned that one down. */
export async function bookedBefore(owner: string, references: string[], lookup: ReconcileDeps["lookup"]): Promise<boolean> {
  const { keys } = await keysFor(owner, null, references);
  return keys.length > 0 && byRef(await lookup(keys)).some((e) => e.kind === "booking" && !originGone(e));
}
/** The same text again. A repeat of an import whose proposal the person dismissed is shown again instead (`dismissed`),
 *  still without a second charge. */
const repeatOf = (found: EntityView[]) => {
  for (const e of found) {
    const m = e.matches.find((x) => x.kind === "content");
    if (m) return { e, import: m.import, dismissed: originGone(e) && m.import === e.origin_import };
  }
  return null;
};

function duplicate(stage: ReconcileDecision["stage"], input: ReconcileInput, e: EntityView, reason: ReconcileReason, keys: RefKey[], of: string | null): ReconcileDecision {
  return decision(stage, "duplicate", {
    entity: entityRef(e), status: "duplicate", charge: false, reasons: [reason], duplicateOf: of,
    record: { relation: "duplicates", entity: e.id, extraction_version: input.extractionVersion ?? null, action: null, refs: keys, snapshot: null,
      changed: [], reasons: [reason], ...(of ? { duplicate_of: of } : {}) },
  });
}

/** An uncertain link to one entity, for the review to show (no version). */
const uncertainLink = (input: ReconcileInput, e: EntityView, keys: RefKey[], reasons: ReconcileReason[]): ReconcileRecord => ({
  relation: "uncertain", entity: e.id, extraction_version: input.extractionVersion ?? null, action: null, refs: keys, snapshot: null,
  changed: [], reasons,
});

async function preflight(input: ReconcileInput, deps: ReconcileDeps): Promise<ReconcileDecision> {
  const text = input.input.text;
  const extract = (reasons: ReconcileReason[] = [], e: EntityView | null = null) =>
    decision("preflight", "continue", { next: "extract", reasons, entity: e ? entityRef(e) : null });
  if (!text || !text.trim()) return extract();
  const cues = changeCues(text);
  // A calendar that only cancels (METHOD:CANCEL, or every event STATUS:CANCELLED) names its events by UID: they are the
  // references, beside any printed one. The rules read it; no model is called.
  const calendar = calendarOf(input.input);
  const notice = calendar ? readIcs(calendar, { timeZone: input.input.timeZone }) : null;
  const cancelsCalendar = notice?.kind === "notice";
  const k = await keysFor(input.owner, text, [...(cancelsCalendar ? notice.notice.uids : []), ...printedReferences(text)]);
  const found = await deps.lookup(k.keys);
  const repeat = repeatOf(found);
  if (repeat?.dismissed) return extract(["origin_dismissed"], repeat.e);
  if (repeat) return duplicate("preflight", input, repeat.e, "content_repeat", k.keys, repeat.import);
  const known = byRef(found);
  if (cancelsCalendar) {
    // Which events of a known booking it cancels isn't recorded, so a booking of several is the person's to say
    // (`which_legs`); one event is cancelled whole. Always review, never auto: changeDecision's rule for any cancellation.
    const change: ChangeDraft = { kind: "cancellation", references: notice.notice.uids, statement: "Calendar event cancelled",
      cancellation: { scope: "part", numbers: [] }, refund: null };
    return changeDecision("preflight", input, deps, change, found, k);
  }
  if (cues.includes("cancellation") || cues.includes("refund")) {
    const det = readChange(input.input);
    const read = det ? validateChange(det.raw, noticeContext(input.input)) : null;
    // Money back for a booking: whether it is off as well is for the general reading to say.
    if (read?.draft?.kind === "refund" && input.described && known.length === 1 && known[0].kind === "booking") return extract(["related"], known[0]);
    // Known by a looser label and by nobody: the item is read like any other, and flagged after it.
    if (read?.draft && known.length === 0 && (input.described || scanReferences(text, true).length === 0)) return extract(["no_entity"]);
    if (read?.draft) return changeDecision("preflight", input, deps, read.draft, found, k);
    // The rules saw a cue but couldn't read the notice: a model reading is worth it only for something known.
    if (known.length === 1) return decision("preflight", "continue", { next: "read_change", entity: entityRef(known[0]), reasons: ["related"] });
    if (known.length > 1) return decision("preflight", "uncertain", { status: "needs_review", charge: false, reasons: ["several_entities"] });
    return extract(["no_entity"]);
  }
  // An amendment, the same booking in other words, or something new: the details need the extraction.
  return known.length > 0 ? extract(["related"], known.length === 1 ? known[0] : null) : extract();
}

async function afterChange(input: ReconcileInput, deps: ReconcileDeps, change: Validated<ChangeDraft>): Promise<ReconcileDecision> {
  const draft = change.draft;
  if (!draft || draft.kind === "amendment") {
    // No notice the evidence supports, or an amendment (whose new details need the extraction).
    return draft ? decision("extracted", "continue", { next: "extract", reasons: ["related"] })
      : decision("extracted", "uncertain", { status: "needs_review", reasons: ["unreadable_notice"] });
  }
  const k = await keysFor(input.owner, input.input.text, [...draft.references, ...printedReferences(input.input.text)]);
  return changeDecision("extracted", input, deps, draft, await deps.lookup(k.keys), k);
}

// ---------------------------------------------------------------- cancellations and refunds

function changeDecision(stage: ReconcileDecision["stage"], input: ReconcileInput, deps: ReconcileDeps, change: ChangeDraft,
  found: EntityView[], k: Keys): ReconcileDecision {
  const settleWith = (outcome: ReconcileOutcome, over: Partial<ReconcileDecision>) =>
    decision(stage, outcome, { status: "needs_review", charge: stage === "preflight" ? false : null, ...over });
  const repeat = repeatOf(found);
  if (repeat) return duplicate(stage, input, repeat.e, "content_repeat", k.keys, repeat.import);
  const known = byRef(found);
  if (known.length === 0) return settleWith("uncertain", { reasons: [change.kind === "cancellation" ? "cancellation_unlinked" : "refund_unlinked", "no_entity"] });
  if (known.length > 1) return settleWith("uncertain", { reasons: ["several_entities"] });
  const e = known[0];
  const text = input.input.text ?? "";
  if (originGone(e)) {
    return settleWith("uncertain", { entity: entityRef(e), reasons: ["origin_dismissed"], record: uncertainLink(input, e, k.keys, ["origin_dismissed"]) });
  }
  if (change.kind === "cancellation") {
    if (e.kind !== "booking" || e.snapshot?.kind !== "booking") {
      return settleWith("uncertain", { entity: entityRef(e), reasons: ["kind_conflict"], record: uncertainLink(input, e, k.keys, ["kind_conflict"]) });
    }
    return cancelBooking(stage, input, deps, change, e, e.snapshot, text, k, settleWith);
  }
  if (e.kind !== "receipt" || e.snapshot?.kind !== "receipt") {
    return settleWith("uncertain", { entity: entityRef(e), reasons: ["booking_refund"], record: uncertainLink(input, e, k.keys, ["booking_refund"]) });
  }
  return refundReceipt(stage, input, deps, change, e, e.snapshot, text, k, settleWith);
}

type Settle = (outcome: ReconcileOutcome, over: Partial<ReconcileDecision>) => ReconcileDecision;

function cancelBooking(stage: ReconcileDecision["stage"], input: ReconcileInput, _deps: ReconcileDeps, change: ChangeDraft, e: EntityView,
  snap: BookingSnapshot, text: string, k: Keys, settle: Settle): ReconcileDecision {
  const active = snap.legs.filter((l) => !l.cancelled);
  if (e.state === "cancelled" || active.length === 0) return duplicate(stage, input, e, "already_cancelled", k.keys, null);
  const reasons: ReconcileReason[] = [];
  const abstain = (...why: ReconcileReason[]) => settle("uncertain", { entity: entityRef(e), reasons: why, record: uncertainLink(input, e, k.keys, why) });
  if (!e.origin_action) return abstain("no_target");
  // Which legs: the numbers the notice names, else all of them.
  const named = uniq([...(change.cancellation?.numbers ?? []).map(normalizeReference),
    ...active.flatMap((l) => l.number && mentionsNumber(text, l.number) ? [l.number] : [])]);
  let legs = active;
  if (named.length > 0) {
    legs = active.filter((l) => l.number !== null && named.includes(l.number));
    if (legs.length === 0) return abstain("number_mismatch");
    if (legs.length < active.length) reasons.push("partial_cancellation");
  } else if (change.cancellation?.scope === "part" && active.length > 1) return abstain("which_legs");
  // P1-L1: a cancellation names only plans the origin action created, never ids a stored snapshot merely says it has.
  if (legs.some((l) => !ownsPlan(e, l.plan))) return abstain("no_target");
  // Corroboration: the provider, a leg's number or a leg's day is printed; a printed day that is none of the legs' is a
  // conflict worth flagging. Either way a cancellation goes to review.
  const lines = text.split(/\r\n|\r|\n|\f/u).filter((l) => !suspectLine(l));
  const words = new Set(placeWords(text));
  const days = uniq(active.flatMap((l) => [l.starts_at ?? l.start_date, l.ends_at ?? l.end_date]).filter((d): d is string => !!d).map((d) => d.slice(0, 10)));
  const datedLines = lines.filter((l) => DATE_LIKE.test(l));
  const dayPrinted = days.some((d) => lines.some((l) => dateInQuote(d, l, input.input.locale)));
  const corroborated = snap.provider.some((w) => words.has(w)) || named.length > 0 || dayPrinted;
  if (!corroborated) reasons.push("uncorroborated");
  if (datedLines.length > 0 && !dayPrinted) reasons.push("date_mismatch");
  if (e.origin_state !== "applied") reasons.push("origin_not_applied");
  const payload: TripCancelPlansPayload = {
    new_ids: {}, target: { action: e.origin_action },
    plans: legs.map((l) => ({ id: l.plan, title: l.title.slice(0, 200) })),
    ...(change.refund ? { refund: { amount_minor: change.refund.amount_minor, currency: change.refund.currency } } : {}),
  };
  const action = checked("trip.cancel_plans", payload);
  if (!action) return abstain("no_target");
  const ids = new Set(legs.map((l) => l.plan));
  const next: BookingSnapshot = { ...snap, legs: snap.legs.map((l) => ids.has(l.plan) ? { ...l, cancelled: true as const } : l) };
  const whole = next.legs.every((l) => l.cancelled);
  // Doubt (nothing corroborates it, or it prints another day) only links: the entity's version moves on evidence alone.
  const uncertain = reasons.includes("uncorroborated") || reasons.includes("date_mismatch");
  const why: ReconcileReason[] = [...reasons, "review_only"];
  return settle(uncertain ? "uncertain" : "cancellation", {
    entity: entityRef(e), action, uncertain, reasons: why, changed: ["cancelled"],
    record: uncertain ? uncertainLink(input, e, k.keys, why) : {
      relation: "cancels", entity: e.id, base_version: e.version, state: whole ? "cancelled" : "active",
      extraction_version: input.extractionVersion ?? null, action: null, refs: k.keys, snapshot: next, changed: ["cancelled"], reasons: why,
    },
  });
}
const DATE_LIKE = /(?<!\d)(?:\d{4}-\d{2}-\d{2}|\d{1,2}[./-]\d{1,2}[./-]\d{2,4}|\d{1,2}(?:st|nd|rd|th)?\s+[A-Za-z]{3,9}\.?,?\s+\d{4})(?!\d)/u;

function refundReceipt(_stage: ReconcileDecision["stage"], input: ReconcileInput, deps: ReconcileDeps, change: ChangeDraft, e: EntityView,
  snap: ReceiptSnapshot, text: string, k: Keys, settle: Settle): ReconcileDecision {
  const abstain = (...why: ReconcileReason[]) => settle("uncertain", { entity: entityRef(e), reasons: why, record: uncertainLink(input, e, k.keys, why) });
  if (!e.origin_action) return abstain("no_target");
  if (!ownsReceipt(e, snap.receipt)) return abstain("no_target");
  const refund = change.refund;
  if (!refund) return abstain("refund_unread");
  if (snap.currency && refund.currency !== snap.currency) return abstain("currency_mismatch");
  if (snap.total_minor !== null && refund.amount_minor > snap.total_minor) return abstain("over_refund");
  const reasons: ReconcileReason[] = [];
  const merchant = new Set(placeWords(snap.merchant));
  if (merchant.size > 0 && !placeWords(text).some((w) => merchant.has(w))) reasons.push("uncorroborated");
  if (e.origin_state !== "applied") reasons.push("origin_not_applied");
  const payload: ReceiptRefundPayload = {
    new_ids: { line: deps.newUuid() }, target: { action: e.origin_action, receipt: snap.receipt },
    currency: refund.currency, amount_minor: refund.amount_minor,
    ...(refund.refunded_on ? { refunded_on: refund.refunded_on } : {}),
    ...(snap.total_minor !== null ? { changes: [{ field: "total_minor" as const, from: snap.total_minor, to: snap.total_minor - refund.amount_minor }] } : {}),
  };
  const action = checked("receipt.refund", payload);
  if (!action) return abstain("no_target");
  const next: ReceiptSnapshot = {
    ...snap, total_minor: snap.total_minor === null ? null : snap.total_minor - refund.amount_minor, refunded_minor: snap.refunded_minor + refund.amount_minor,
  };
  const uncertain = reasons.includes("uncorroborated");
  const why: ReconcileReason[] = [...reasons, "review_only"];
  const changed = snap.total_minor === null ? [] : ["total_minor"];
  return settle(uncertain ? "uncertain" : "refund", {
    entity: entityRef(e), action, uncertain, reasons: why, changed,
    record: uncertain ? uncertainLink(input, e, k.keys, why) : {
      relation: "refunds", entity: e.id, base_version: e.version, extraction_version: input.extractionVersion ?? null, action: null,
      refs: k.keys, snapshot: next, changed, reasons: why,
    },
  });
}

/** A reconciling payload that passes CONTRACT §8, or null. */
function checked(kind: ReconcileActionKind, payload: InboxActionPayload): ReconcileDecision["action"] {
  const r = validateActionPayload(kind, payload);
  return r.ok ? { kind, payload: r.value } : null;
}

// ---------------------------------------------------------------- after the extraction

async function afterExtraction(input: ReconcileInput, deps: ReconcileDeps, route: RouteResult): Promise<ReconcileDecision> {
  const cues = changeCues(input.input.text);
  const draft = route.extraction?.draft ?? null;
  const cancelled = await cancelledAfter(input, deps, route);
  if (cancelled) return cancelled;
  if (route.status !== "extracted" || !draft) {
    // Nothing extracted. A notice the earlier stage couldn't link still goes to a person, flagged.
    if (cues.includes("cancellation")) return decision("extracted", "uncertain", { status: "needs_review", reasons: ["cancellation_unlinked"] });
    if (cues.includes("refund")) return decision("extracted", "uncertain", { status: "needs_review", reasons: ["refund_unlinked"] });
    return await describedAgain(input, deps, route, cues.includes("amendment") || happened(route.understanding).changed) ?? decision("extracted", "new", { reasons: ["not_reconcilable"] });
  }
  if (route.domain === "booking" && "bookings" in draft) return booking(input, deps, route, draft, cues);
  if (route.domain === "receipt" && "merchant" in draft) return receipt(input, deps, route, draft, cues);
  return decision("extracted", "new", { reasons: ["not_reconcilable"] });
}

const idKey = (s: string | null | undefined) => (s ? normalizeReference(s) : null);
const sameInstant = (a: string, b: string) => a === b || (Date.parse(a) === Date.parse(b) && !Number.isNaN(Date.parse(a)));
const day = (l: { starts_at?: string; start_date?: string }) => (l.starts_at ?? l.start_date ?? "").slice(0, 10) || null;

/** A booking leg's plan fields, as `trip.add_plans` carries them. */
function planFields(p: TripPlanDraft): Omit<BookingLeg, "plan" | "number"> {
  const leg: Omit<BookingLeg, "plan" | "number"> = { kind: p.kind, title: p.title };
  for (const f of ["starts_at", "ends_at", "start_date", "end_date", "place"] as const) if (p[f] !== undefined) leg[f] = p[f];
  return leg;
}

/** Pairs the draft's legs with the entity's live legs: by kind and number, then by kind in order where the counts of
 *  that kind agree. The rest stay unpaired. */
function pairLegs(old: BookingLeg[], next: { kind: string; number: string | null }[]): { pairs: [number, number][]; byNumber: number; newOnly: number[]; oldOnly: number[] } {
  const live = old.map((l, i) => ({ l, i })).filter((x) => !x.l.cancelled);
  const usedOld = new Set<number>(), usedNew = new Set<number>();
  const pairs: [number, number][] = [];
  next.forEach((n, j) => {
    if (!n.number) return;
    const hit = live.find((x) => !usedOld.has(x.i) && x.l.kind === n.kind && x.l.number === n.number);
    if (hit) { pairs.push([hit.i, j]); usedOld.add(hit.i); usedNew.add(j); }
  });
  const byNumber = pairs.length;
  for (const kind of uniq(next.map((n) => n.kind))) {
    const o = live.filter((x) => x.l.kind === kind && !usedOld.has(x.i));
    const n = next.map((x, j) => ({ x, j })).filter((y) => y.x.kind === kind && !usedNew.has(y.j));
    if (o.length === n.length) o.forEach((x, t) => { pairs.push([x.i, n[t].j]); usedOld.add(x.i); usedNew.add(n[t].j); });
  }
  return {
    pairs, byNumber, newOnly: next.map((_, j) => j).filter((j) => !usedNew.has(j)),
    oldOnly: live.filter((x) => !usedOld.has(x.i)).map((x) => x.i),
  };
}

/** The guarded changes that take a leg from what the entity knows to what the new draft prints. A field the draft
 *  doesn't print is never cleared (abstaining is not removing). */
function diffLeg(old: BookingLeg, next: TripPlanDraft, printedTitle: string | null): { changes: FieldChange<PlanField, string>[]; dateMoved: boolean; titleChanged: boolean } {
  const changes: FieldChange<PlanField, string>[] = [];
  const push = (field: PlanField, from: string | null, to: string | null) => { if (from !== to) changes.push({ field, from, to }); };
  let dateMoved = false;
  for (const [at, dd] of [["starts_at", "start_date"], ["ends_at", "end_date"]] as const) {
    const oldAt = old[at] ?? null, oldDay = old[dd] ?? null, newAt = next[at] ?? null, newDay = next[dd] ?? null;
    const before = (oldAt ?? oldDay)?.slice(0, 10) ?? null;
    if (newAt) {
      if (!(oldAt && sameInstant(oldAt, newAt))) push(at, oldAt, newAt);
      if (oldDay) push(dd, oldDay, null);
      if (before && before !== newAt.slice(0, 10)) dateMoved = true;
    } else if (newDay) {
      if (oldAt) {
        if (oldAt.slice(0, 10) !== newDay) { push(at, oldAt, null); push(dd, null, newDay); dateMoved = true; }
      } else if (oldDay !== newDay) { push(dd, oldDay, newDay); if (oldDay) dateMoved = true; }
    }
  }
  if (next.place && norm(next.place) !== norm(old.place ?? "")) push("place", old.place ?? null, next.place);
  let titleChanged = false;
  if (printedTitle && norm(next.title) !== norm(old.title)) { push("title", old.title, next.title); titleChanged = true; }
  return { changes, dateMoved, titleChanged };
}

function applyToLeg(leg: BookingLeg, changes: FieldChange<PlanField, string>[]): BookingLeg {
  const out: BookingLeg = { ...leg };
  for (const c of changes) {
    if (c.field === "title") { if (c.to !== null) out.title = c.to; continue; }
    if (c.to === null) delete out[c.field]; else out[c.field] = c.to;
  }
  return out;
}

const gatesOpen = (g: ReconcileGates | undefined) => !!g && g.autoFile && g.autoFileFlag && g.thresholdMet;

type Start = { date: string; time: string | null };
/** The first `monthDay` ("04-02") on or after the day `input` was captured; null for one the year doesn't have. */
function comingDay(monthDay: string, input: ExtractionInput): string | null {
  const today = localDay(input.capturedAt, input.timeZone);
  if (!today) return null;
  const coming = `${Number(today.slice(0, 4)) + (monthDay < today.slice(5) ? 1 : 0)}-${monthDay}`, at = new Date(`${coming}T00:00:00Z`);
  return !Number.isNaN(at.getTime()) && at.toISOString().startsWith(coming) ? coming : null;
}

/** Whether `date`, or for a day that was given the coming year the same day a year before, is the capture's own or one of the 31 before. */
function justGone(date: string, input: Pick<ExtractionInput, "capturedAt" | "timeZone">): boolean {
  const today = localDay(input.capturedAt, input.timeZone), days = (d: string) => (Date.parse(`${today}T00:00:00Z`) - Date.parse(`${d}T00:00:00Z`)) / 86_400_000;
  return !!today && [date, `${Number(date.slice(0, 4)) - 1}${date.slice(4)}`].some((d) => days(d) >= 0 && days(d) <= 31);
}

/**
 * The one start the general reading found printed, as a booking reader would have given it; null when it found none or
 * several. A notice often prints the start `leg` had as well as the new one, so that one is left out when there is another.
 * A day printed with no year is the leg's own, or else the next one: a booking is moved to a day still to come. A day in the month
 * before the capture, with no time where the leg has one, is the day the message was sent, when the capture prints most of the leg's name
 * (`page`: its words) or another name its booking has (`named`): with a name of its own it is as well the day of another thing.
 */
function printedStart(route: RouteResult, input: ExtractionInput, leg: BookingLeg, page: ReadonlySet<string>, named = false): Start | null {
  const had = leg.starts_at ?? leg.start_date ?? "", starts: Start[] = [], dates = (route.understanding?.subjects ?? []).flatMap((s) => s.facts.dates ?? []);
  // Of a notice that says something was changed, a day still to come that the reading couldn't place ("the van comes on …") is the new one.
  const placed = dates.some((d) => d.role === "starts") || !happened(route.understanding).changed;
  for (const d of dates) {
    if (placed ? d.role !== "starts" : (d.role !== "unknown" && d.role !== "delivery") || (!d.start.startsWith("--") && d.start.slice(0, 10) <= input.capturedAt.slice(0, 10))) continue;
    if (d.basis !== "printed" || d.ask || d.or) return null;
    const m = /^(\d{4}-\d{2}-\d{2})(?:T(\d{2}:\d{2}))?$/.exec(d.start), bare = /^--(\d{2}-\d{2})$/.exec(d.start);
    const date = m ? m[1] : bare ? had.slice(5, 10) === bare[1] ? had.slice(0, 10) : comingDay(bare[1], input) : null;
    if (!date) return null;
    const time = (m ? m[2] : d.time) ?? null;
    if (!time && leg.starts_at && date !== had.slice(0, 10) && justGone(date, input) && (named || mostOf(wordsOf(leg.title), page))) continue;
    if (!starts.some((s) => s.date === date && s.time === time)) starts.push({ date, time });
  }
  const moved = starts.length > 1 ? starts.filter((s) => !startsAt(leg, s, input)) : starts;
  return moved.length === 1 ? moved[0] : null;
}

/** `leg`'s plan as any booking's is made, with another start: its time zone is settled the same way. */
function planAt(leg: BookingLeg, start: Start, input: ExtractionInput): TripPlanDraft | undefined {
  const made = proposeBookings({ bookings: [{ kind: leg.kind as BookingDraft["bookings"][number]["kind"], title: leg.title, reference: null, number: null,
    start: { date: start.date, time: start.time, place: null, time_zone: null }, end: null, price: null }] }, input);
  return made?.kind === "trip.add_plans" ? made.payload.plans[0] : undefined;
}
/** Whether `leg` starts then: the same minute where both have a time, else the same day. */
function startsAt(leg: BookingLeg, start: Start, input: ExtractionInput): boolean {
  const plan = planAt(leg, start, input);
  return !!plan && sameStart(leg, plan);
}
/** `plan` with the end that goes with its new start: the one printed, or none when the booking's own would come before it. */
function withEnd(plan: TripPlanDraft, leg: BookingLeg, route: RouteResult): TripPlanDraft {
  const had = leg.ends_at ?? leg.end_date, day = (plan.starts_at ?? plan.start_date ?? "").slice(0, 10);
  if (!had || plan.ends_at || plan.end_date || !(had.slice(0, 10) < day || (leg.ends_at && plan.starts_at && Date.parse(leg.ends_at) <= Date.parse(plan.starts_at)))) return plan;
  const drafts = route.extraction?.draft && "bookings" in route.extraction.draft ? route.extraction.draft.bookings : [];
  const ends = uniq([...(route.understanding?.subjects ?? []).flatMap((s) => s.facts.dates ?? []).flatMap((d) => d.role === "ends" && d.basis === "printed" && !d.ask && !d.or && /^\d{4}/.test(d.start) ? [d.start.slice(0, 10)] : []), ...drafts.flatMap((b) => b.end?.date ?? [])]);
  return ends.length === 1 && ends[0] >= day ? { ...plan, end_date: ends[0] } : plan;
}
const sameStart = (a: { starts_at?: string; start_date?: string }, b: { starts_at?: string; start_date?: string }): boolean =>
  a.starts_at && b.starts_at ? sameInstant(a.starts_at, b.starts_at) : day(a) !== null && day(a) === day(b);

const wordsOf = (s: string | null | undefined): string[] => norm(s ?? "").split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1);
/** The words the capture holds: its text's, and what the general reading wrote down of a picture. */
const pageOf = (input: ReconcileInput, route: RouteResult): Set<string> => new Set([input.input.text, ...(route.understanding?.subjects ?? []).flatMap((s) =>
  [s.title, ...(s.facts.fields ?? []).map((f) => "text" in f ? f.text : null), ...(s.facts.places ?? []).map((p) => p.name)])].flatMap(wordsOf));
/** Whether the page prints every word of `name`. What a reading calls a thing is one line of its page; another reading may take
 *  another line, but the page still prints the first. A page about another thing doesn't. */
function prints(page: Set<string>, name: string | null | undefined): boolean {
  const words = wordsOf(name);
  return words.length > 0 && words.every((w) => page.has(w));
}

const NOT_A_BOOKING_LABEL = new RegExp(`(?<!\\p{L})(?:${NOT_A_BOOKING}|kunden?|mitglied|cliente|soci[oa]|sóci[oa]|membre|klant|lid|medlem|klient|müşteri|üye|phone|tel)`, "iu");
/** The numbers the general reading wrote down, whatever the page calls them, but for those it says are the person's own. */
const describedNumbers = (route: RouteResult): string[] => printedNumbers({ subjects: (route.understanding?.subjects ?? []).map((s) =>
  ({ title: s.title, facts: { ...s.facts, fields: s.facts.fields?.filter((f) => !NOT_A_BOOKING_LABEL.test(f.label)) } })) });
/** The references a capture is known by: the ones with a label, `drafted`, and the one the general reading says it goes by. Never a
 *  number that the page says is the person's own. */
function referencesOf(input: ReconcileInput, route: RouteResult, drafted: string[]): string[] {
  const { own } = withRead(tokensOf(input.input.text), route.understanding);
  return uniq([...drafted, ...printedReferences(input.input.text), ...toldReference(route.understanding)]).filter((r) => !own.includes(fold(r)));
}

/** Which bookings a capture is about. `sure`: by a reference and nothing weaker. `named`: those that the capture calls what their own
 *  first capture did. `agreed`: those that it has something more than a code in common with. `same`: the one it says over again, with the same code, name and start. */
type About = { k: Keys; found: EntityView[]; sure: boolean; several: boolean; named: Set<string>; agreed: Set<string>; same: EntityView | null };

/**
 * The bookings this capture is about. A labelled reference in common says it, or the one the general reading says it goes by; so does a
 * number the reading wrote down, for a capture that says something was changed or cancelled, or that prints the booking's name or place.
 * Anything weaker is for a capture that says something was changed or cancelled, and is told by holding the two pages together:
 * - they print the same distinctive run (codes.ts `tokensOf`), whatever either calls it, and agree in one thing more: the name, the
 *   start, the day the booking had, or what kind of thing it is;
 * - or they agree in the name and in the day it had, no other booking does, and this page prints no code but the booking's own: a
 *   voucher, a price, a phone number and the person's own number are none.
 * Never one that goes by another code: something this capture is known by, and the booking's page didn't print. Nor one that had
 * another day, unless the code in common is what this capture is known by.
 * A code that several bookings print (a venue's, a voucher) says which of them only with the name, the day or the start.
 */
async function bookingsOf(input: ReconcileInput, deps: ReconcileDeps, route: RouteResult): Promise<About> {
  const u = route.understanding, text = input.input.text, drafts = route.extraction?.draft && "bookings" in route.extraction.draft ? route.extraction.draft.bookings : [];
  const drafted = drafts.flatMap((b) => b.reference ?? []), page = pageOf(input, route), says = happened(u), told = says.changed || says.cancelled;
  const { tokens, own, whole } = withRead(tokensOf(text), u), words = mayBeCodes(text);
  const k = await keysFor(input.owner, text, referencesOf(input, route, drafted.filter((r) => strengthOf(r) === "strong"))), labelled = k.refs.size > 0;
  const short = uniq([...toldWeakly(u), ...drafted.filter((r) => strengthOf(r) === "weak")].map(normalizeReference)), written = labelled ? [...k.refs.values()] : describedNumbers(route);
  const by = labelled ? k : await keysFor(input.owner, text, written), wrote = new Set(written), known = new Set([...k.refs.values(), ...short].map(fold).filter((c) => !own.includes(c)).flatMap((c) => wholeOf(c, tokens)));
  // What the page prints, held against all that an earlier page printed; a short code or a word in capitals, against what was called its code.
  const runs = uniq([...known, ...written.map(fold), ...tokens, ...words.map(fold)]).slice(0, 30);
  const loose = new Map([...await sharedKeysFor(input.owner, runs.map((c) => [`shape:${c}`, c])), ...await sharedKeysFor(input.owner, short.map((c) => [`detail:${fold(c)}`, fold(c)])),
    ...[...(await keysFor(input.owner, null, uniq([...tokens, ...words]))).refs].map(([h, c]) => [h, fold(c)] as const)]);
  // What this capture calls the thing; what kind of thing it is counts only beside a code.
  const one = u?.subjects.length === 1 ? u.subjects[0] : null, kind = one?.facts.type ?? null;
  const calls = uniq([...(u?.subjects ?? []).map((x) => x.title), ...(drafts.length === 1 ? [drafts[0].title] : []), ...(one?.facts.fields ?? []).flatMap((f) => f.kind === "text" && !SENDER.test(f.label.trim()) && !/\d{3}/.test(f.text) && f.text.length <= 80 ? [f.text] : [])].flatMap((t) => nameOf(t) ?? [])).slice(0, 8);
  // Whether a name says more than its kind was settled when it was kept.
  const names = await sharedKeysFor(input.owner, calls.map((n) => [`name:${n}`, n]));
  const kinds = await sharedKeysFor(input.owner, uniq([...calls, ...(nameOf(kind) ? [nameOf(kind)!] : [])]).flatMap((n) => [[`kind:${n}`, n], [`name:${n}`, n]] as const));
  const printedOn = daysOf(u, input.input, says.changed), onlyDay = drafts.length === 1 ? drafts[0].start?.date?.slice(5, 10) : null;
  // The general reading may leave out the day that the booking reader found: of one that is off, it is the day it had.
  const days = printedOn.all.length === 0 && onlyDay ? { all: [onlyDay], had: says.cancelled ? [onlyDay] : [] } : printedOn;
  const dayKeys = await sharedKeysFor(input.owner, days.all.slice(0, 6).map((d) => [`day:${d}`, d])), startKeys = await sharedKeysFor(input.owner, printedDays(u, true).slice(0, 3).map((d) => [`start:${d}`, d]));
  const views = byRef(await lookAll(deps, uniqKeys([...by.keys, ...refKeys([...loose.keys(), ...kinds.keys(), ...dayKeys.keys(), ...startKeys.keys()])])));
  const hits = (e: EntityView, of: Map<string, string>) => e.matches.flatMap((m) => m.kind === "ref" ? of.get(m.hash) ?? [] : []);
  const legsOf = (e: EntityView) => e.snapshot?.kind === "booking" ? e.snapshot.legs.filter((l) => !l.cancelled) : [];
  const named = (e: EntityView) => hits(e, names).length > 0 || legsOf(e).some((l) => mostOf(wordsOf(l.title), page));
  const on = (e: EntityView, some: string[]) => legsOf(e).some((l) => some.includes((day(l) ?? "").slice(5)) && !otherYear(u, day(l)!))
    || (hits(e, dayKeys).some((d) => some.includes(d)) && !legsOf(e).some((l) => (day(l) ?? "").slice(5) && some.includes(day(l)!.slice(5))));
  // The reading left out the day it was: whether the page prints the booking's.
  const itsDay = (d: string) => days.had.length === 0 && printsDay(text, d, input.input);
  const dated = (e: EntityView) => on(e, days.all) || (told && legsOf(e).some((l) => !!day(l) && itsDay(day(l)!)));
  const started = (e: EntityView) => hits(e, startKeys).length > 0 || legsOf(e).some((l) => !!l.starts_at && printedStarts(route, l).some((d) => !!d.time && startsAt(l, d, input.input)));
  const all: Keys = { ...by, refs: new Map([...by.refs, ...loose]) };
  const coded = views.filter((e) => hits(e, all.refs).length > 0), several = coded.length > 1;
  const about = (found: EntityView[], over: Partial<About> = {}): About => ({ k: all, found, sure: false, several, named: new Set(views.filter(named).map((e) => e.id)), agreed: new Set(views.filter(alike).map((e) => e.id)), same: null, ...over });

  const strong = (e: EntityView) => hits(e, by.refs).some((r) => labelled || wrote.has(r));
  const its = (e: EntityView) => hits(e, all.refs).some((r) => known.has(fold(r))), another = (e: EntityView) => known.size > 0 && !its(e);
  const agrees = (e: EntityView) => +named(e) + +(dated(e) || started(e)), alike = (e: EntityView) => agrees(e) > 0 || hits(e, kinds).length > 0;
  // Called something else and of another day: another booking, whatever code the two print. A sender's own name is on everything they send.
  const titled = told && drafts.length === 1 ? nameOf(drafts[0].title) : null;
  const elsewhere = (e: EntityView) => titled !== null && !hits(e, names).includes(titled) && !legsOf(e).some((l) => mostOf(wordsOf(l.title), new Set(wordsOf(drafts[0].title)))) && days.had.length > 0 && legsOf(e).length > 0 && legsOf(e).every((l) => !!day(l)) && !on(e, days.had);
  const fits = (e: EntityView) => {
    if (elsewhere(e)) return false;
    if (agrees(e) === 0 && (several || (told && days.had.length > 0 && (hits(e, kinds).length === 0 || legsOf(e).some((l) => day(l)))))) return false;
    if (strong(e)) return labelled || (e.snapshot?.kind === "booking" && (told || legsOf(e).some((l) => prints(page, l.title) || prints(page, l.place))));
    if (!told || e.snapshot?.kind !== "booking" || another(e)) return false;
    // Kept without a day, and called the same: nothing says that it had another.
    return alike(e) && (its(e) || days.had.length === 0 || on(e, days.had) || (named(e) && legsOf(e).every((l) => !day(l))));
  };
  const most = (some: EntityView[]) => { const best = Math.max(...some.map(agrees)); return some.filter((e) => agrees(e) === best); };
  // One code on several: the one that agrees in most.
  const ours = most(coded.filter(fits));
  const again = told || printedDays(u, true).length > 1 ? [] : coded.filter((e) => e.state === "active" && !originGone(e) && legsOf(e).length === 1 && !another(e) && (named(e) || hits(e, kinds).length > 0) && started(e));
  if (ours.length > 0 || !told) return about(ours, { sure: ours.length > 0 && ours.every(strong) && !several, same: again.length === 1 ? again[0] : null });
  // By name and day alone: a name that says more than what kind of thing it is, on a page that prints no code its booking's didn't.
  const others = uniq([...whole, ...unsayable(text, words).map(fold)]), byTitle = (e: EntityView) => hits(e, names).length === 0;
  const both = views.filter((e) => legsOf(e).length === 1 && !another(e) && named(e) && others.every((c) => hits(e, all.refs).includes(c)) && (days.had.length ? on(e, days.had) : dated(e)));
  // A booking kept under nothing but what kind of thing it is has no name to tell it by.
  const plain = both.length === 1 && byTitle(both[0]) ? await sharedKeysFor(input.owner, legsOf(both[0]).flatMap((l) => nameOf(l.title) ?? []).map((n) => [`kind:${n}`, n])) : null;
  return about(both.length === 1 && !(plain && (await lookAll(deps, refKeys(plain.keys()))).some((e) => e.id === both[0].id && hits(e, plain).length > 0)) ? both : []);
}
/** The days a capture prints, without the year. `had`: those a booking it says something of may have had, not the one it moves to: the ones
 *  the reading says are past; else all of them, when it is off or prints more than one. A day in the month before the capture is when the
 *  message was sent. */
export function daysOf(u: RouteResult["understanding"], input: Pick<ExtractionInput, "capturedAt" | "timeZone">, changed: boolean): { all: string[]; had: string[] } {
  const dates = (u?.subjects ?? []).flatMap((s) => s.facts.dates ?? []).filter((d) => (d.basis === "printed" || !!d.said) && !d.ask && !d.or && (d.start.startsWith("--") || (d.start.length >= 10 && !(d.start.slice(0, 10) <= input.capturedAt.slice(0, 10) && justGone(d.start.slice(0, 10), input)))));
  const of = (some: typeof dates) => uniq(some.map((d) => d.start.startsWith("--") ? d.start.slice(2, 7) : d.start.slice(5, 10))), all = of(dates), gone = of(dates.filter((d) => d.role === "past"));
  return { all, had: gone.length ? gone : changed && all.length < 2 ? [] : all };
}
/** Whether `text` prints `day` on one line, or on two where the line's end parts it. */
function printsDay(text: string | null, day: string, { locale }: ExtractionInput): boolean {
  const lines = (text ?? "").split(/\r\n|\r|\n|\f/u).filter((l) => l.length <= 200);
  return lines.some((l, i) => [l, `${l} ${lines[i + 1] ?? ""}`].some((q) => { const p = dayIn(day, q, { text: text ?? "", country: null, locale }); return p !== null && !p.other; }));
}
/** Whether every day the reading found with a year, on `date`'s day of the year, is in another year. */
function otherYear(u: RouteResult["understanding"], date: string): boolean {
  const same = (u?.subjects ?? []).flatMap((s) => s.facts.dates ?? []).map((d) => d.start.slice(0, 10)).filter((d) => d.slice(-5) === date.slice(5));
  return same.length > 0 && same.every((d) => !d.startsWith("--") && d !== date);
}
/** The starts the reading found printed, as `leg`'s own when they have no year. */
const printedStarts = (route: RouteResult, leg: BookingLeg): Start[] => (route.understanding?.subjects ?? []).flatMap((s) => s.facts.dates ?? []).filter((d) => d.basis === "printed" && (d.role === "starts" || d.role === "past")).flatMap((d) => {
  const had = (leg.starts_at ?? leg.start_date ?? "").slice(0, 10), date = d.start.startsWith("--") ? had : d.start.slice(0, 10);
  return had && date.endsWith(d.start.replace(/^-/, "").slice(0, 10)) ? [{ date, time: d.time ?? (d.start.length > 10 ? d.start.slice(11, 16) : null) }] : [];
});

/** A capture that the general reading says is about something cancelled, when it is a booking known by its reference and no other
 *  start is given for it: read like any cancellation, and always for review. Null for anything else. */
async function cancelledAfter(input: ReconcileInput, deps: ReconcileDeps, route: RouteResult): Promise<ReconcileDecision | null> {
  if (!happened(route.understanding).cancelled) return null;
  const { k, found, named } = await bookingsOf(input, deps, route), [e] = found;
  if (found.length !== 1 || e.snapshot?.kind !== "booking") return null;
  const [leg] = e.snapshot.legs, start = printedStart(route, input.input, leg, pageOf(input, route), named.has(e.id));
  // A booking kept without its day (the page printed no year) has no start for this one to be another than.
  if (start && e.snapshot.legs.some((l) => day(l)) && !e.snapshot.legs.some((l) => startsAt(l, start, input.input))) return null;
  return changeDecision("extracted", input, deps, { kind: "cancellation", references: [], statement: "", cancellation: { scope: "part", numbers: [] }, refund: null }, found, k);
}

/**
 * A capture with a saved booking's reference, in which the booking reader found no booking: a notice that says what changed
 * (`changes`) and leaves out what the booking is, or the same booking once more. The reference says which one. A change's new
 * start is suggested when one is printed and the booking has one leg; otherwise the notice is only shown with the booking it is
 * about. Without a word of a change, it is the same booking once more when it prints its whole name and its start, or its place and
 * its start to the minute; and with another start, which is then suggested, only when that name is what the capture itself is called. Null when it
 * is neither.
 */
async function describedAgain(input: ReconcileInput, deps: ReconcileDeps, route: RouteResult, changes: boolean): Promise<ReconcileDecision | null> {
  const text = input.input.text ?? "";
  if (!changes && !route.understanding) return null;
  // One that is off isn't moved: `cancelledAfter` found that it is about another day.
  if (happened(route.understanding).cancelled) return null;
  const { k, found: known, named: called, same } = await bookingsOf(input, deps, route);
  if (same && !changes) return duplicate("extracted", input, same, "same_facts", k.keys, null);
  if (known.length === 0) return null;
  if (!changes) {
    const [e] = known, legs = known.length === 1 && e.state === "active" && !originGone(e) && e.snapshot?.kind === "booking" ? e.snapshot.legs.filter((l) => !l.cancelled) : [];
    if (legs.length !== 1) return null;
    const [l] = legs, page = pageOf(input, route), start = printedStart(route, input.input, l, page);
    const named = prints(page, l.title);
    if (!start || !(named || (l.starts_at && start.time && prints(page, l.place)))) return null;
    if (startsAt(l, start, input.input)) return duplicate("extracted", input, e, "same_facts", k.keys, null);
    if (!named) return null;
    // Another day under the firm's name is as well its other booking: the capture has to be about the thing itself.
    const title = route.understanding?.subjects[0]?.title;
    if (!prints(new Set(wordsOf(title)), l.title) && !prints(new Set(wordsOf(l.title)), title)) return null;
  }
  const review = (outcome: ReconcileOutcome, over: Partial<ReconcileDecision>) => decision("extracted", outcome, { status: "needs_review", ...over });
  if (known.length > 1) return review("uncertain", { reasons: ["several_entities"] });
  const e = known[0];
  const flag = (why: ReconcileReason[]) => review("uncertain", { entity: entityRef(e), reasons: why, record: uncertainLink(input, e, k.keys, why) });
  if (e.kind !== "booking" || e.snapshot?.kind !== "booking") return flag(["kind_conflict"]);
  if (e.state === "cancelled") return flag(["entity_cancelled"]);
  if (originGone(e)) return flag(["origin_dismissed"]);
  const snap = e.snapshot, live = snap.legs.filter((l) => !l.cancelled), [leg] = live;
  if (live.length !== 1) return flag(["which_legs"]);
  const start = printedStart(route, input.input, leg, pageOf(input, route), called.has(e.id));
  if (!start) return flag(["nothing_to_apply"]);
  if (!e.origin_action || !ownsPlan(e, leg.plan)) return flag(["no_target"]);
  const at = planAt(leg, start, input.input), plan = at && withEnd(at, leg, route);
  const d = plan && diffLeg(leg, plan, null);
  if (!d || d.changes.length === 0) return flag(["nothing_to_apply"]);
  // An end that would come before the new start was moved too: when the notice doesn't say where to, it is taken off.
  const end = leg.ends_at ?? leg.end_date;
  if (end && !plan.ends_at && !plan.end_date && (end.slice(0, 10) < start.date || (leg.ends_at && plan.starts_at && Date.parse(leg.ends_at) <= Date.parse(plan.starts_at)))) d.changes.push({ field: leg.ends_at ? "ends_at" : "end_date", from: end, to: null });
  const action = checked("trip.update_plans", { new_ids: {}, target: { action: e.origin_action }, plans: [{ id: leg.plan, changes: d.changes }] });
  if (!action) return flag(["no_target"]);
  const words = new Set(placeWords([...pageOf(input, route)].join(" ")));
  const reasons: ReconcileReason[] = [];
  if (![...snap.provider, ...placeWords(leg.title, leg.place)].some((w) => words.has(w)) && !called.has(e.id) && !(leg.number && mentionsNumber(text, leg.number))) reasons.push("uncorroborated");
  if (d.dateMoved) reasons.push("date_moved");
  if (e.origin_state !== "applied") reasons.push("origin_not_applied");
  const why: ReconcileReason[] = [...reasons, "review_only"], uncertain = reasons.includes("uncorroborated");
  const changed = uniq(d.changes.map((c) => c.field));
  return review(uncertain ? "uncertain" : "update", {
    entity: entityRef(e), action, uncertain, reasons: why, changed,
    record: uncertain ? uncertainLink(input, e, k.keys, why) : {
      relation: "amends", entity: e.id, base_version: e.version, extraction_version: input.extractionVersion ?? null, action: null, refs: k.keys,
      snapshot: { ...snap, legs: snap.legs.map((l) => l === leg ? applyToLeg(l, d.changes) : l) }, changed, reasons: why,
    },
  });
}

/** Whether a booking known by a place's name alone ("The Old Mill", at The Old Mill): its title doesn't say what it is, so another
 *  title is no other booking. */
const namedByPlace = (legs: BookingLeg[]) => legs.some((l) => {
  const title = placeWords(l.title), place = placeWords(l.place);
  return title.length > 0 && title.every((w) => place.includes(w));
});

const otherPrice = (a: BookingSnapshot["price"], b: BookingSnapshot["price"]): boolean => !!a && !!b && (a.amount_minor !== b.amount_minor || a.currency !== b.currency);

async function booking(input: ReconcileInput, deps: ReconcileDeps, route: RouteResult, draft: BookingDraft, cues: ChangeKind[], retried = false): Promise<ReconcileDecision> {
  const evidence = route.extraction?.evidence ?? {};
  const items = draft.bookings.slice(0, 20);
  const proposed = input.proposed?.kind === "trip.add_plans" ? input.proposed : proposeBookings(draft, input.input);
  let plans = proposed?.kind === "trip.add_plans" ? proposed.payload.plans : [];
  const numbers = items.map((b) => idKey(b.number));
  const verified = new Set<string>(), unverified = new Set<string>();
  items.forEach((b, i) => {
    const r = idKey(b.reference);
    if (!r || r.length < MIN_REFERENCE) return;
    (evidence[`bookings[${i}].reference`]?.verified === true ? verified : unverified).add(r);
  });
  // A calendar's UIDs are read by rules from the file, so they are verified references: a later cancellation (or the same
  // entry sent again) is matched by them.
  for (const uid of icsUidsOf(input.input).map(normalizeReference)) if (uid.length >= MIN_REFERENCE) verified.add(uid);
  let k = await keysFor(input.owner, input.input.text, referencesOf(input, route, [...verified, ...unverified]));
  let found = await deps.lookup(k.keys);
  const inUse = byRef(found).length > 0;
  const about = repeatOf(found) || (inUse && !route.understanding) ? null : await bookingsOf(input, deps, route);
  if (about?.same) return duplicate("extracted", input, about.same, "same_facts", k.keys, null);
  // Of several bookings with one code, only the one it names. When that can't be told, a person says which: it is neither tied to
  // the one that had the code first nor kept as a booking of its own under a code in use.
  const says = happened(route.understanding).changed;
  if (about?.several && says && inUse && about.found.length === 0) return decision("extracted", "uncertain", { status: "needs_review", keepProposed: true, reasons: ["several_entities"] });
  if (about && says && about.found.length > 0) found = [...found.filter((e) => !byRef([e]).length), ...about.found];
  if (about && says && about.found.length > 0) k = { ...about.k, refs: new Map([...about.k.refs, ...k.refs]) };
  const provider = uniq(items.flatMap((b) => placeWords(b.title)));
  const origin: OriginFacts = {
    kind: "booking", numbers, provider,
    price: items[0]?.price ? { amount_minor: items[0].price.amount_minor, currency: items[0].price.currency } : null,
  };
  // Kept with the booking, for a later message to be held against: what it goes by, every distinctive run its page prints, its names, and
  // its day and start. Never more than the database takes: 12 + 14 + 2 + 10 + 2.
  const keep = async (): Promise<RefKey[]> => {
    const { tokens, own } = withRead(tokensOf(input.input.text), route.understanding), numbers = describedNumbers(route), refs = [...k.refs.values()];
    const numbered = (await keysFor(input.owner, null, numbers.filter((c) => !refs.includes(c) && !own.includes(fold(c))))).keys;
    const taken = new Set(numbered.length ? (await lookAll(deps, numbered)).flatMap((e) => e.matches.map((m) => m.hash)) : []);
    const called = [...toldWeakly(route.understanding), ...items.flatMap((b) => b.reference && strengthOf(b.reference) ? [b.reference] : []), ...refs, ...numbers].map(fold).filter((c) => !own.includes(c));
    const runs = uniq([...called, ...tokens]).slice(0, 14);
    // Capitals alone in a detail are a code, or a word ("CONFIRMED"): kept for a notice that calls them its reference.
    const details = (route.understanding?.subjects.length === 1 ? route.understanding.subjects[0].facts.fields ?? [] : []).flatMap((f) => f.kind === "text" && !NOT_A_BOOKING_LABEL.test(f.label) && /^[A-Z]{5,12}$/.test(f.text.trim()) ? [fold(f.text)] : []).filter((c) => !runs.includes(c)).slice(0, 2);
    const names = namesIn(route.understanding, items.length === 1 ? [items[0].title] : [], input.input.text), first = plans.map(day).find(Boolean)?.slice(5);
    const starts = printedDays(route.understanding, true).slice(0, 1), days = [first ?? starts[0]?.slice(0, 5) ?? printedDays(route.understanding)[0]].filter(Boolean);
    return [...[...k.keys, ...numbered.filter((n) => !taken.has(n.hash))].slice(0, 12), ...await freeKeysFor(input.owner, deps, [...runs.map((c) => `shape:${c}`), ...uniq(details).map((c) => `detail:${c}`),
      ...names.map((n) => `${n.tells ? "name" : "kind"}:${n.name}`), ...days.map((d) => `day:${d}`), ...starts.map((d) => `start:${d}`)])];
  };
  const originRecord = (reasons: ReconcileReason[], refs: RefKey[]): ReconcileRecord => ({
    relation: "origin", entity: null, entity_kind: "booking", extraction_version: input.extractionVersion ?? null, action: null,
    refs, snapshot: null, changed: [], reasons,
  });
  const repeat = repeatOf(found);
  const review = (outcome: ReconcileOutcome, over: Partial<ReconcileDecision>) => decision("extracted", outcome, { status: "needs_review", ...over });
  if (repeat?.dismissed) {
    return review("uncertain", { entity: entityRef(repeat.e), keepProposed: true, charge: false, reasons: ["origin_dismissed"],
      record: uncertainLink(input, repeat.e, k.keys, ["origin_dismissed"]) });
  }
  if (repeat) return duplicate("extracted", input, repeat.e, "content_repeat", k.keys, repeat.import);
  const known = byRef(found);

  if (known.length === 0) {
    // Nothing known by these references: a new booking. A notice that says it changes or cancels one is flagged.
    if (plans.length === 0) return decision("extracted", "new", { reasons: ["not_reconcilable"] });
    const refs = await keep();
    // The same booking from another capture, read at the same moment, may have been kept meanwhile: read once more, never twice.
    if (!retried && !inUse && k.refs.size > 0 && byRef(await deps.lookup(k.keys)).length > 0) return booking(input, deps, route, draft, cues, true);
    if (cues.includes("cancellation")) return review("uncertain", { keepProposed: true, reasons: ["mixed_notice"], record: originRecord(["mixed_notice"], refs), origin, keep });
    if (cues.includes("amendment")) return review("uncertain", { keepProposed: true, reasons: ["amendment_unlinked"], record: originRecord(["amendment_unlinked"], refs), origin, keep });
    return decision("extracted", "new", { record: originRecord([], refs), origin, keep });
  }
  if (known.length > 1) return review("uncertain", { keepProposed: true, reasons: ["several_entities"] });
  const e = known[0];
  const called = about?.named.has(e.id) ?? false;
  /** Two readings that differ in what the booking is or is called: a notice that names it is read as a notice, for the day it gives. */
  const orNotice = async (why: ReconcileReason) => { const d = (called || (why === "kind_conflict" && about?.found.some((x) => x.id === e.id) && about.agreed.has(e.id))) && happened(route.understanding).changed ? await describedAgain(input, deps, route, true) : null; return d?.action ? d : flag([why]); };
  const flag = (why: ReconcileReason[]) => review("uncertain", { entity: entityRef(e), keepProposed: true, reasons: why, record: uncertainLink(input, e, k.keys, why) });
  if (e.kind !== "booking" || e.snapshot?.kind !== "booking") return flag(["kind_conflict"]);
  if (e.state === "cancelled") return flag(["entity_cancelled"]);
  if (originGone(e)) return flag(["origin_dismissed"]);
  if (cues.includes("cancellation")) return flag(["mixed_notice"]);
  const snap = e.snapshot;
  const matchedHashes = new Set(e.matches.filter((m) => m.kind === "ref").map((m) => m.hash));
  const matchedRefs = [...matchedHashes].map((h) => k.refs.get(h)).filter((r): r is string => !!r);
  const reasons: ReconcileReason[] = [];
  if (matchedRefs.length > 0 && !matchedRefs.some((r) => verified.has(r))) reasons.push("reference_unverified");
  else if (about && !about.sure && (says || about.several)) reasons.push("reference_unverified");

  // Corroboration and conflict.
  const kindsNew = new Set(items.map((b) => b.kind as string)), kindsOld = new Set(snap.legs.map((l) => l.kind));
  if (![...kindsNew].some((x) => kindsOld.has(x))) return orNotice("kind_conflict");
  const [leg, ...others] = snap.legs.filter((l) => !l.cancelled);
  const page = pageOf(input, route), changes = cues.includes("amendment") || happened(route.understanding).changed;
  if (leg && !others.length && plans.length === 1 && !day(plans[0]) && (changes || day(leg))) {
    // The booking reader leaves out a day printed with no year; the general reading has it. The same message again, about a booking
    // that was kept without its day for the same reason, changes nothing.
    const start = printedStart(route, input.input, leg, page), at = start && planAt(leg, start, input.input);
    if (at) plans = [{ ...plans[0], ...(at.starts_at ? { starts_at: at.starts_at } : { start_date: at.start_date }) }];
  }
  const { pairs, byNumber, newOnly, oldOnly } = pairLegs(snap.legs, items.map((b, i) => ({ kind: b.kind, number: numbers[i] })));
  const providerShared = provider.some((w) => snap.provider.includes(w));
  // A title is what a reading made of the page, not who the booking is with. Two titles under one reference may still be two things
  // booked together, so more has to agree. Of a notice that says it changes a booking: it names this one or prints its place, or this
  // one has only the name of its place. Of any other: the same start, with this one's whole name, or to the minute with its place or its
  // price, and nothing that says otherwise.
  const retitled = provider.length > 0 && snap.provider.length > 0 && !providerShared && byNumber === 0;
  const named = retitled && placeWords([...page].join(" ")).some((w) => snap.provider.includes(w));
  const again = () => pairs.length === items.length && !otherPrice(snap.price, origin.price) && pairs.every(([i, j]) => {
    const l = snap.legs[i], p = plans[j];
    if (!p || (l.place && p.place && !prints(page, l.place)) || (day(l) !== null && !sameStart(l, p))) return false;
    return prints(page, l.title) || (!!l.starts_at && !!p.starts_at && (prints(page, l.place) || (!!snap.price && !!origin.price)));
  });
  if (retitled && !(changes ? named || namedByPlace(snap.legs) || snap.legs.some((l) => !l.cancelled && prints(page, l.place)) : again())) return orNotice("provider_conflict");
  const placeShared = pairs.some(([i, j]) => placeWords(snap.legs[i].place, snap.legs[i].title).some((w) => placeWords(plans[j]?.place, plans[j]?.title).includes(w)));
  const dayShared = pairs.some(([i, j]) => plans[j] && day(snap.legs[i]) === day(plans[j]));
  if (retitled ? changes && !named : !(providerShared || byNumber > 0 || placeShared || dayShared)) reasons.push("uncorroborated");
  if (pairs.length === 0) return flag(uniq([...reasons, "legs_changed"]));
  if (newOnly.length > 0) reasons.push("legs_changed");

  // The changes, leg by leg.
  const updates: { id: string; changes: FieldChange<PlanField, string>[] }[] = [];
  const nextLegs = [...snap.legs];
  let dateMoved = false, titleChanged = false;
  for (const [i, j] of pairs) {
    if (!plans[j]) continue;
    // Another title isn't a better one: the booking keeps its own.
    const d = diffLeg(snap.legs[i], plans[j], retitled ? null : items[j].title);
    dateMoved ||= d.dateMoved;
    titleChanged ||= d.titleChanged;
    if (d.changes.length > 0) { updates.push({ id: snap.legs[i].plan, changes: d.changes }); nextLegs[i] = applyToLeg(snap.legs[i], d.changes); }
  }
  const price = origin.price;
  const priceChanged = otherPrice(snap.price, price);
  if (updates.length === 0 && newOnly.length === 0 && !priceChanged) {
    // It says something changed and the reading didn't get what: no repeat.
    if (changes && pairs.some(([, j]) => plans[j] && !day(plans[j]))) return flag(uniq([...reasons, "nothing_to_apply"]));
    // Every leg it prints is one the entity has, unchanged: a repeat. No new proposal, no charge.
    return reasons.includes("uncorroborated") || reasons.includes("reference_unverified") ? flag(reasons)
      : duplicate("extracted", input, e, "same_facts", k.keys, null);
  }
  if (updates.some((u) => !ownsPlan(e, u.id))) return flag(uniq([...reasons, "no_target"]));
  if (dateMoved) reasons.push("date_moved");
  if (titleChanged) reasons.push("title_changed");
  if (e.origin_state !== "applied") reasons.push("origin_not_applied");
  if (!e.origin_action) return flag(uniq([...reasons, "no_target"]));
  const changed = uniq(updates.flatMap((u) => u.changes.map((c) => c.field)));
  const nextSnap: BookingSnapshot = { ...snap, legs: nextLegs, price: price ?? snap.price, provider: uniq([...snap.provider, ...provider]) };
  const record = (why: ReconcileReason[]): ReconcileRecord => ({
    relation: "amends", entity: e.id, base_version: e.version, extraction_version: input.extractionVersion ?? null, action: null,
    refs: k.keys, snapshot: nextSnap, changed, reasons: why,
  });
  if (updates.length === 0) {
    // Only the price (which no plan carries) or legs it can't place changed: the history keeps it; nothing to apply.
    const why: ReconcileReason[] = uniq([...reasons, "nothing_to_apply"]);
    return newOnly.length > 0 ? review("uncertain", { entity: entityRef(e), keepProposed: true, reasons: why, record: record(why) })
      : decision("extracted", "duplicate", { entity: entityRef(e), status: "duplicate", charge: false, reasons: why, record: record(why) });
  }
  const update: TripUpdatePlansPayload = { new_ids: {}, target: { action: e.origin_action }, plans: updates };
  const action = checked("trip.update_plans", update);
  if (!action) return flag(uniq([...reasons, "no_target"]));
  const uncertain = reasons.some((r) => ["reference_unverified", "uncorroborated", "legs_changed"].includes(r));
  const safe = !uncertain && reasons.length === 0 && changed.every((f) => f === "starts_at" || f === "ends_at" || f === "place")
    && oldOnly.length === 0 && !route.mustReview && route.flags.length === 0 && gatesOpen(input.gates);
  return decision("extracted", uncertain ? "uncertain" : "update", {
    entity: entityRef(e), action, policy: safe ? "auto" : "review", status: safe ? "ready" : "needs_review", uncertain, reasons, changed,
    record: uncertain ? uncertainLink(input, e, k.keys, reasons) : record(reasons),
  });
}

async function receipt(input: ReconcileInput, deps: ReconcileDeps, _route: RouteResult, draft: ReceiptDraft, cues: ChangeKind[]): Promise<ReconcileDecision> {
  const merchant = draft.merchant ? norm(draft.merchant).replace(/[^\p{L}\p{N}]+/gu, "") || null : null;
  // A till prints a "Ref" of its own that can be the same on every receipt, so only an order's or a receipt's number counts.
  const k = await keysFor(input.owner, input.input.text, scanReferences(input.input.text, true));
  const factsKey = merchant && draft.purchased_on && draft.currency && draft.total_minor !== null
    ? await keyedHash(input.owner, "receipt", `${merchant}|${draft.purchased_on}|${draft.currency}|${draft.total_minor}`) : null;
  if (factsKey) k.keys.push({ kind: "receipt", hash: factsKey });
  const found = await deps.lookup(k.keys);
  const origin: OriginFacts = { kind: "receipt", merchant: draft.merchant, purchased_on: draft.purchased_on, currency: draft.currency, total_minor: draft.total_minor };
  const proposed = input.proposed?.kind === "receipt.create" ? input.proposed : proposeReceipt(draft);
  const originRecord = (reasons: ReconcileReason[]): ReconcileRecord | null => proposed ? {
    relation: "origin", entity: null, entity_kind: "receipt", extraction_version: input.extractionVersion ?? null, action: null,
    refs: k.keys, snapshot: null, changed: [], reasons,
  } : null;
  const repeat = repeatOf(found);
  const review = (outcome: ReconcileOutcome, over: Partial<ReconcileDecision>) => decision("extracted", outcome, { status: "needs_review", ...over });
  if (repeat?.dismissed) {
    return review("uncertain", { entity: entityRef(repeat.e), keepProposed: true, charge: false, reasons: ["origin_dismissed"],
      record: uncertainLink(input, repeat.e, k.keys, ["origin_dismissed"]) });
  }
  if (repeat) return duplicate("extracted", input, repeat.e, "content_repeat", k.keys, repeat.import);
  const known = byRef(found);
  if (known.length > 1) return review("uncertain", { keepProposed: true, reasons: ["several_entities"] });
  if (known.length === 1) {
    const e = known[0];
    const flag = (why: ReconcileReason[]) => review("uncertain", { entity: entityRef(e), keepProposed: true, reasons: why, record: uncertainLink(input, e, k.keys, why) });
    if (e.kind !== "receipt" || e.snapshot?.kind !== "receipt") return flag(["kind_conflict"]);
    const s = e.snapshot;
    const same = s.merchant !== null && norm(s.merchant).replace(/[^\p{L}\p{N}]+/gu, "") === merchant && s.purchased_on === draft.purchased_on
      && s.currency === draft.currency && s.total_minor !== null && s.total_minor + s.refunded_minor === draft.total_minor;
    return same ? duplicate("extracted", input, e, "same_facts", k.keys, null) : flag(["facts_differ"]);
  }
  const byFacts = found.filter((e) => e.matches.some((m) => m.kind === "receipt"));
  if (byFacts.length > 0) return review("uncertain", { keepProposed: true, reasons: ["possible_duplicate"], record: originRecord(["possible_duplicate"]), origin });
  if (cues.includes("refund")) return review("uncertain", { keepProposed: true, reasons: ["refund_unlinked"] });
  return decision("extracted", "new", { record: originRecord([]), origin });
}

// ---------------------------------------------------------------- recording

/**
 * The p_record for `inbox_reconcile_record`, once the worker has stored the decision's action (or the adapter's, for a
 * new entity): `action` is its id; `payload` is the stored payload, needed for a new entity (its plans' or receipt's
 * server ids become the entity's). Null when there is nothing to record, or a new entity's payload is missing.
 */
export function recordFor(d: ReconcileDecision, stored: { action?: string | null; payload?: InboxActionPayload | null } = {}): ReconcileRecord | null {
  if (!d.record) return null;
  const r: ReconcileRecord = { ...d.record, action: stored.action ?? null };
  if (r.relation !== "origin") return r;
  const o = d.origin, p = stored.payload;
  if (!o || !p) return null;
  if (o.kind === "booking") {
    const add = p as TripAddPlansPayload;
    if (!Array.isArray(add.plans) || !Array.isArray(add.new_ids?.plans) || add.plans.length !== add.new_ids.plans.length) return null;
    const legs = add.plans.map((plan, i): BookingLeg => ({ plan: add.new_ids.plans[i].toLowerCase(), number: o.numbers[i] ?? null, ...planFields(plan) }));
    return { ...r, snapshot: { v: 1, kind: "booking", provider: o.provider, legs, price: o.price } };
  }
  const rc = p as ReceiptCreatePayload;
  if (typeof rc.new_ids?.receipt !== "string") return null;
  return {
    ...r, snapshot: {
      v: 1, kind: "receipt", receipt: rc.new_ids.receipt.toLowerCase(), merchant: rc.merchant ?? o.merchant, purchased_on: rc.purchased_on ?? o.purchased_on,
      currency: rc.currency ?? o.currency, total_minor: rc.total_minor ?? o.total_minor, refunded_minor: 0,
    },
  };
}

