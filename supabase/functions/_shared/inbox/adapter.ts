// The DomainAdapter interface and the types the extraction stage shares (docs/universal-inbox/PLAN.md §7). S1-09
// implements one adapter per slice domain in `adapters/{booking,receipt,recipe,link}.ts`; the router (router.ts) calls
// them before any model. Pure TypeScript: no network, no database, no logs.

import type {
  BillDraftSplitPayload, ExpenseCreatePayload, InboxActionKind, InboxEnvelope, InboxItem, InboxMime, ListAddItemsPayload,
  ListAddLinkPayload, PlaceCategory, ReceiptCreatePayload, RecipeCreatePayload, TripAddPlansPayload, TypedDraft, TypedDraftKind,
} from "./contract.ts";
import { ALLOWED_MIMES, normalizeMime } from "./contract.ts";

/** The slice domains. A booking is a flight, hotel, train or event. "link" covers a link or a place. */
export const SLICE_DOMAINS = ["booking", "receipt", "recipe", "link"] as const;
export type SliceDomain = (typeof SLICE_DOMAINS)[number];
/**
 * The remaining domains with a schema of their own (S2-09). The others fold into the slice domains: a restaurant receipt
 * is a receipt (`kind: "restaurant"`), a restaurant or an attraction is a link (`kind: "place"`), and events and trains
 * are bookings. The router extracts one of these only when its adapter is registered (S2-10); until then it goes to
 * review as `no_extractor`, uncharged.
 */
export const MORE_DOMAINS = ["shopping_list", "invoice"] as const;
export type MoreDomain = (typeof MORE_DOMAINS)[number];
/** Every domain a draft can be read for. */
export const EXTRACT_DOMAINS = [...SLICE_DOMAINS, ...MORE_DOMAINS] as const;
export type ExtractDomain = (typeof EXTRACT_DOMAINS)[number];
export type InboxDomain = ExtractDomain | "unknown";
export const BOOKING_KINDS = ["flight", "hotel", "train", "event"] as const;
export type BookingKind = (typeof BOOKING_KINDS)[number];
/** PLAN §8: these always go to review, and no model reads them after the classifier. */
export const SENSITIVE_CLASSES = ["health", "identity", "bank", "legal"] as const;
export type SensitiveClass = (typeof SENSITIVE_CLASSES)[number];

/** Structured data read without a model: JSON-LD blocks and page metadata from the safe fetcher (S1-09), ICS (S2-10). */
export type StructuredData = { jsonLd?: unknown[]; meta?: Record<string, string>; ics?: string };

/**
 * One import item, as the extraction stage sees it. It holds only this item: never the user's other imports, trips,
 * receipts or history (ACCEPTANCE §3.30).
 */
export type ExtractionInput = {
  kind: "text" | "url" | "file";
  /** A text item's body, a file's sidecar (PDF text or OCR; pages split by form feeds), or a fetched page's text. */
  text: string | null;
  url: string | null;
  title: string | null;
  /** A file item. `base64` is set only when the bytes may go to the model (no sidecar text). */
  file: { mime: InboxMime; pages: number | null; base64: string | null } | null;
  capturedAt: string;
  timeZone: string;
  locale: string;
  structured: StructuredData | null;
  /** Names (or e-mail addresses) known to belong to people here, so the placeholders catch them however they are printed
   *  (G-D1, `_shared/pii`): the worker sets the owner's display name and e-mail and the display names of the people who
   *  share a list or trip with the owner (`inbox_worker_load` known_names, 20261218160000; at most 20). Only the detector
   *  reads them (router.ts `open`, `placeholdered`): never sent, logged, stored or carried. */
  knownNames?: readonly string[];
};

/** The extraction input for one envelope item. `file` is the stored file's base64, passed only when it has no sidecar. */
export function inputFromItem(envelope: InboxEnvelope, item: InboxItem, extra: { fileBase64?: string; pageText?: string; structured?: StructuredData } = {}): ExtractionInput {
  const base = {
    capturedAt: envelope.captured_at, timeZone: envelope.time_zone, locale: envelope.locale,
    structured: extra.structured ?? null, title: envelope.source?.title ?? null,
  };
  if (item.kind === "text") return { ...base, kind: "text", text: item.text, url: envelope.source?.url ?? null, file: null };
  if (item.kind === "url") return { ...base, kind: "url", text: extra.pageText ?? null, url: item.url, title: item.title ?? base.title, file: null };
  const mime = normalizeMime(item.declared_mime);
  // A plain-text file is its own text (the sniffer has already checked it is UTF-8); any other file needs a sidecar.
  const sidecar = item.text && item.text.trim() ? item.text : mime === "text/plain" && extra.fileBase64 ? utf8(extra.fileBase64) : null;
  return {
    ...base, kind: "file", text: sidecar, url: envelope.source?.url ?? null,
    file: {
      mime: ((ALLOWED_MIMES as readonly string[]).includes(mime) ? mime : "text/plain") as InboxMime,
      pages: item.pages ?? null, base64: sidecar ? null : extra.fileBase64 ?? null,
    },
  };
}

function utf8(base64: string): string | null {
  try {
    const text = new TextDecoder("utf-8", { fatal: true }).decode(Uint8Array.from(atob(base64), (ch) => ch.charCodeAt(0)));
    return text.trim() ? text : null;
  } catch { return null; }
}

// ---------------------------------------------------------------- validated drafts (schemas.ts builds them)

export type Endpoint = {
  date: string | null; time: string | null; place: string | null; time_zone: string | null;
  /** S2-10, present only when read: the UTC offset a printed time carries ("+01:00"), kept so the instant is exact. Only a
   *  deterministic parser sets it, and only when the offset is in its evidence; a model's reply can't. */
  utc_offset?: string;
};
export type Money = { amount_minor: number; currency: string };
export type BookingItem = {
  kind: BookingKind; title: string | null; reference: string | null; number: string | null;
  start: Endpoint | null; end: Endpoint | null; price: Money | null;
};
export type BookingDraft = { bookings: BookingItem[] };
/** A printed line that changes a receipt's total but isn't a purchase (S2-09). `tax_included` is only shown: it is already
 *  inside the prices. A discount is a positive amount taken off; only `rounding` may be negative. */
export const ADJUSTMENT_KINDS = ["service", "tip", "tax_added", "tax_included", "fee", "discount", "rounding"] as const;
export type AdjustmentKind = (typeof ADJUSTMENT_KINDS)[number];
export type Adjustment = { kind: AdjustmentKind; amount_minor: number };
export type ReceiptDraft = {
  merchant: string | null; purchased_on: string | null; currency: string | null; total_minor: number | null;
  savings_minor: number | null; items: { name: string; quantity: number | null; total_minor: number }[];
  /** S2-09, present only when read: a bill from a restaurant, café, bar, pub or takeaway, or a shop's receipt. An
   *  evidenced service charge or tip makes it a restaurant bill whatever the model said. */
  kind?: "shop" | "restaurant";
  /** S2-09, present only when one was read: the printed service, tip, tax, fee, discount and rounding lines. */
  adjustments?: Adjustment[];
};
export type RecipeDraft = { title: string | null; servings: number | null; ingredients: string[]; steps: string[] };
export type LinkDraft = {
  kind: "link" | "place"; url: string | null; title: string | null; description: string | null;
  /** `category` (S2-09) is present only when read: a label for the place, not a printed value. */
  place: { name: string; address: string | null; city: string | null; country: string | null; category?: PlaceCategory } | null;
};
/** A shopping list (S2-09): its printed heading and items, each once (the same name twice is kept once). */
export type ShoppingListDraft = { title: string | null; items: { name: string; quantity: number | null; unit: string | null }[] };
/** An invoice (S2-09). `status` is `paid` only when a printed line says so, `due` when an amount to pay or a due date is
 *  printed, else `unknown`. */
export type InvoiceDraft = {
  supplier: string | null; reference: string | null; issued_on: string | null; due_on: string | null; currency: string | null;
  total_minor: number | null; amount_due_minor: number | null; status: "due" | "paid" | "unknown";
};
export type DraftFor<K extends ExtractDomain> =
  K extends "booking" ? BookingDraft : K extends "receipt" ? ReceiptDraft : K extends "recipe" ? RecipeDraft : K extends "link" ? LinkDraft
    : K extends "shopping_list" ? ShoppingListDraft : InvoiceDraft;
export type DomainDraft = BookingDraft | ReceiptDraft | RecipeDraft | LinkDraft | ShoppingListDraft | InvoiceDraft;

/** The policy's domain for a draft (PLAN §8): a restaurant bill is the policy's `restaurant_split` (always reviewed); any
 *  other draft keeps its domain. The worker (S2-10) and the benchmark pass this to `decide`. */
export function policyDomainOf(domain: InboxDomain, draft: DomainDraft | null): InboxDomain | "restaurant_split" {
  return domain === "receipt" && (draft as ReceiptDraft | null)?.kind === "restaurant" ? "restaurant_split" : domain;
}

/** Why a field was dropped. A dropped field is never filled in: abstaining beats guessing. */
export type AbstainReason = "no_evidence" | "invalid" | "out_of_range" | "unsafe_text" | "inconsistent" | "low_evidence";
/** A hard check that failed. Any issue sends the draft to review and, when the policy allows, triggers escalation. */
export type IssueCode =
  | "shape" | "unexpected_field" | "too_many" | "totals_mismatch" | "end_before_start" | "no_draft";
/** `zone_assumed`, `recurrence_ignored` and `not_booked` (S2-10) are set by the deterministic parsers: a time with no zone
 *  was read in the capture's zone, a recurring event's later dates were not added, and a page that lists an event is not
 *  a booking. Each keeps the import in review. */
export type Flag = "injection_suspected" | "truncated" | "unverifiable_source" | "sensitive" | "zone_assumed" | "recurrence_ignored" | "not_booked";

/** Evidence for one kept field, by path ("bookings[0].start.date"): the printed text it rests on. `verified` is false
 *  only when the source has no text to check against (an image or a PDF without a sidecar). */
export type EvidenceMap = Record<string, { quote: string; verified: boolean }>;
export type Validation = {
  /** verified: every printed field has evidence and every check passed; partial: something was dropped or failed;
   *  unverifiable: no source text to check; none: nothing usable. */
  level: "verified" | "partial" | "unverifiable" | "none";
  abstained: { path: string; reason: AbstainReason }[];
  issues: { code: IssueCode; path?: string }[];
  checks: { totals?: "ok" | "mismatch" | "unchecked" };
  flags: Flag[];
};
export type Validated<D> = { draft: D | null; evidence: EvidenceMap; validation: Validation };

// ---------------------------------------------------------------- the adapter interface

/** What a deterministic parser read: a raw draft in the same shape the model's schema returns (schemas.ts), and the
 *  text it read it from (for JSON-LD, the values themselves), so the same validator checks both paths. */
export type DeterministicResult = { raw: unknown; evidence: string; /** Flags the parser itself sets (S2-10). */ flags?: Flag[] };

/** Actions v1 payloads before the server allocates `new_ids` (contract.ts). */
export type ProposedAction =
  | { kind: "trip.add_plans"; payload: Omit<TripAddPlansPayload, "new_ids">; newIds: { trip: boolean; plans: number } }
  | { kind: "receipt.create"; payload: Omit<ReceiptCreatePayload, "new_ids">; newIds: { items: number } }
  | { kind: "recipe.create"; payload: Omit<RecipeCreatePayload, "new_ids">; newIds: Record<string, never> }
  | { kind: "list.add_link"; payload: Omit<ListAddLinkPayload, "new_ids">; newIds: Record<string, never> }
  /** S2-10: a restaurant bill or a paid invoice as a personal expense. `newIds` is empty: the server allocates the bill
   *  and the line, and the bill is shared with a `bill.draft_split` of the same import. */
  | { kind: "expense.create"; payload: Omit<ExpenseCreatePayload, "new_ids">; newIds: Record<string, never> }
  | { kind: "bill.draft_split"; payload: Omit<BillDraftSplitPayload, "new_ids">; newIds: { lines: number } }
  | { kind: "list.add_items"; payload: Omit<ListAddItemsPayload, "new_ids">; newIds: { items: number } };

/** A typed draft a validated draft yields (S2-10), as `inbox_worker_write_drafts` takes it once the worker adds the slot:
 *  kind, the flag it waits behind, and the closed draft (`validateTypedDraft` has checked it). */
export type TypedDraftProposal = { kind: TypedDraftKind; flag: string; draft: TypedDraft };

/**
 * One slice domain's server-side handling. S1-09 implements it; S1-08 calls the router (router.ts), which calls
 * `deterministic` before any model and validates whatever it returns with the domain's validator (schemas.ts).
 */
export interface DomainAdapter<K extends ExtractDomain = SliceDomain> {
  readonly domain: K;
  readonly actionKind: InboxActionKind;
  /** A parse that needs no model: schema.org JSON-LD, ICS, a booking-reference pattern, link metadata. Pure: no
   *  network, no model, no database. Null when it can't read this input. */
  deterministic(input: ExtractionInput): DeterministicResult | null;
  /** The action a validated draft proposes, or null when it proposes nothing (the import then goes to review). */
  propose(draft: DraftFor<K>, input: ExtractionInput): ProposedAction | null;
  /** Every action the draft proposes, in ordinal order, when it proposes more than one (S2-10: a restaurant bill is an
   *  `expense.create` and a `bill.draft_split`, alternatives that share one bill id). Absent: `[propose()]`. */
  proposeAll?(draft: DraftFor<K>, input: ExtractionInput): ProposedAction[];
  /** The typed drafts it also yields, in the order the policy lists them (S2-10). Absent: none. */
  typedDrafts?(draft: DraftFor<K>, input: ExtractionInput): TypedDraftProposal[];
}

export type AdapterRegistry = { [K in ExtractDomain]?: DomainAdapter<K> };
