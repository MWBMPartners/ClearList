// The DomainAdapter interface and the types the extraction stage shares (docs/universal-inbox/PLAN.md §7). S1-09
// implements one adapter per slice domain in `adapters/{booking,receipt,recipe,link}.ts`; the router (router.ts) calls
// them before any model. Pure TypeScript: no network, no database, no logs.

import type {
  InboxActionKind, InboxEnvelope, InboxItem, InboxMime, ListAddLinkPayload, ReceiptCreatePayload, RecipeCreatePayload,
  TripAddPlansPayload,
} from "./contract.ts";
import { ALLOWED_MIMES, normalizeMime } from "./contract.ts";

/** The slice domains. A booking is a flight, hotel, train or event. "link" covers a link or a place. */
export const SLICE_DOMAINS = ["booking", "receipt", "recipe", "link"] as const;
export type SliceDomain = (typeof SLICE_DOMAINS)[number];
export type InboxDomain = SliceDomain | "unknown";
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

export type Endpoint = { date: string | null; time: string | null; place: string | null; time_zone: string | null };
export type Money = { amount_minor: number; currency: string };
export type BookingItem = {
  kind: BookingKind; title: string | null; reference: string | null; number: string | null;
  start: Endpoint | null; end: Endpoint | null; price: Money | null;
};
export type BookingDraft = { bookings: BookingItem[] };
export type ReceiptDraft = {
  merchant: string | null; purchased_on: string | null; currency: string | null; total_minor: number | null;
  savings_minor: number | null; items: { name: string; quantity: number | null; total_minor: number }[];
};
export type RecipeDraft = { title: string | null; servings: number | null; ingredients: string[]; steps: string[] };
export type LinkDraft = {
  kind: "link" | "place"; url: string | null; title: string | null; description: string | null;
  place: { name: string; address: string | null; city: string | null; country: string | null } | null;
};
export type DraftFor<K extends SliceDomain> =
  K extends "booking" ? BookingDraft : K extends "receipt" ? ReceiptDraft : K extends "recipe" ? RecipeDraft : LinkDraft;
export type DomainDraft = BookingDraft | ReceiptDraft | RecipeDraft | LinkDraft;

/** Why a field was dropped. A dropped field is never filled in: abstaining beats guessing. */
export type AbstainReason = "no_evidence" | "invalid" | "out_of_range" | "unsafe_text" | "inconsistent" | "low_evidence";
/** A hard check that failed. Any issue sends the draft to review and, when the policy allows, triggers escalation. */
export type IssueCode =
  | "shape" | "unexpected_field" | "too_many" | "totals_mismatch" | "end_before_start" | "no_draft";
export type Flag = "injection_suspected" | "truncated" | "unverifiable_source" | "sensitive";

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
export type DeterministicResult = { raw: unknown; evidence: string };

/** Actions v1 payloads before the server allocates `new_ids` (contract.ts). */
export type ProposedAction =
  | { kind: "trip.add_plans"; payload: Omit<TripAddPlansPayload, "new_ids">; newIds: { trip: boolean; plans: number } }
  | { kind: "receipt.create"; payload: Omit<ReceiptCreatePayload, "new_ids">; newIds: { items: number } }
  | { kind: "recipe.create"; payload: Omit<RecipeCreatePayload, "new_ids">; newIds: Record<string, never> }
  | { kind: "list.add_link"; payload: Omit<ListAddLinkPayload, "new_ids">; newIds: Record<string, never> };

/**
 * One slice domain's server-side handling. S1-09 implements it; S1-08 calls the router (router.ts), which calls
 * `deterministic` before any model and validates whatever it returns with the domain's validator (schemas.ts).
 */
export interface DomainAdapter<K extends SliceDomain = SliceDomain> {
  readonly domain: K;
  readonly actionKind: InboxActionKind;
  /** A parse that needs no model: schema.org JSON-LD, ICS, a booking-reference pattern, link metadata. Pure: no
   *  network, no model, no database. Null when it can't read this input. */
  deterministic(input: ExtractionInput): DeterministicResult | null;
  /** The action a validated draft proposes, or null when it proposes nothing (the import then goes to review). */
  propose(draft: DraftFor<K>, input: ExtractionInput): ProposedAction | null;
}

export type AdapterRegistry = { [K in SliceDomain]?: DomainAdapter<K> };
