// Smart Inbox ingestion contract, version 1 (docs/universal-inbox/CONTRACT.md).
// Pure TypeScript with no Deno or Node APIs, so node --test, Deno and the
// Edge functions share it. Nothing here touches the network, the database or
// a model. The owner of an import never comes from the envelope.

import type { DetailPart, FactsSource, ItemFacts } from "./facts.ts";

export const INBOX_CONTRACT_VERSION = 1;

export const INBOX_LIMITS = {
  maxItems: 10,
  maxEnvelopeBytes: 64 * 1024,
  maxFileBytes: 10_000_000,
  maxRequestBytes: 30_000_000,
  maxTextChars: 100_000,
  maxUrlChars: 2048,
  maxSidecarChars: 50_000,
  maxProcessedPdfPages: 10,
  maxNameChars: 255,
  maxTitleChars: 500,
  maxSourceBytes: 4096,
  perAccountItemsPerHour: 60,
  perAccountItemsPerDay: 300,
  perAccountFailedAiTasksPerDay: 20,
} as const;

export const INBOX_ERROR_CODES = [
  "invalid_envelope", "unsupported_version", "unauthenticated", "channel_disabled", "not_enabled",
  "idempotency_conflict", "too_large", "unsupported_type", "rate_limited", "unavailable",
] as const;
export type InboxErrorCode = (typeof INBOX_ERROR_CODES)[number];

export const INBOX_ERROR_STATUS: Record<InboxErrorCode, number> = {
  invalid_envelope: 400, unsupported_version: 400, unauthenticated: 401, channel_disabled: 403,
  not_enabled: 403, idempotency_conflict: 409, too_large: 413, unsupported_type: 415,
  rate_limited: 429, unavailable: 503,
};
const RETRYABLE: ReadonlySet<InboxErrorCode> = new Set(["unauthenticated", "channel_disabled", "not_enabled", "rate_limited", "unavailable"]);

export type InboxErrorBody = { error: InboxErrorCode; message: string; retryable: boolean };
export type InboxFailure = { ok: false; status: number; body: InboxErrorBody };
export type InboxResult<T> = { ok: true; value: T } | InboxFailure;

export function inboxFailure(error: InboxErrorCode, message: string): InboxFailure {
  return { ok: false, status: INBOX_ERROR_STATUS[error], body: { error, message, retryable: RETRYABLE.has(error) } };
}

// Channels. Public channels may arrive on the HTTP route. Trusted channels
// are accepted only from server code (submitTrusted), never from a client.
export const PUBLIC_CHANNELS = ["ios_share", "ios_app", "ios_shortcut", "ios_safari", "android_share", "android_app"] as const;
export const TRUSTED_ONLY_CHANNELS = ["test_synthetic", "email"] as const;
export type PublicChannel = (typeof PUBLIC_CHANNELS)[number];
export type TrustedOnlyChannel = (typeof TRUSTED_ONLY_CHANNELS)[number];
export type InboxChannel = PublicChannel | TrustedOnlyChannel;
export type InboxRoute = "public" | "trusted";

export const ALLOWED_MIMES = ["application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain"] as const;
export type InboxMime = (typeof ALLOWED_MIMES)[number];

export type InboxSource = { title?: string; url?: string };
export type InboxFileItem = {
  item_id: string; kind: "file"; part: string; name: string; declared_mime: string;
  byte_size: number; sha256: string; pages?: number; text?: string;
};
export type InboxUrlItem = { item_id: string; kind: "url"; url: string; title?: string };
export type InboxTextItem = { item_id: string; kind: "text"; text: string };
export type InboxItem = InboxFileItem | InboxUrlItem | InboxTextItem;
/** The list or item a capture was started from, as the device says it: evidence for a suggestion, never access. */
export const ORIGIN_KINDS = ["list", "group", "project", "trip", "item"] as const;
export type InboxOrigin = { kind: (typeof ORIGIN_KINDS)[number]; id: string };
export type InboxEnvelope = {
  v: 1; capture_id: string; channel: InboxChannel; device_id: string; captured_at: string;
  time_zone: string; locale: string; source?: InboxSource; origin?: InboxOrigin; items: InboxItem[];
};

// ---------------------------------------------------------------- helpers

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SHA256 = /^[0-9a-f]{64}$/;
const TIMESTAMP = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?(Z|[+-]\d{2}:\d{2})$/;
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const PART = /^file-(0|[1-9]\d?)$/;
const LOCALE = /^[A-Za-z]{2,3}([_-][A-Za-z0-9]{2,8}){0,3}$/;
// Names a client must never use to say whose data this is. Compared with
// case, "_" and "-" removed, at every depth.
const OWNER_KEYS = new Set(["owner", "ownerid", "ownerref", "userid", "user", "uid", "accountid", "account", "createdby", "sub", "tenant", "tenantid"]);

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const chars = (s: string) => { let n = 0; for (const _ of s) n++; return n; };
const utf8Length = (s: string) => new TextEncoder().encode(s).length;
const bad = (message: string) => inboxFailure("invalid_envelope", message);

function findOwnerField(value: unknown, depth = 0): string | null {
  if (depth > 8) return null;
  if (Array.isArray(value)) {
    for (const v of value) { const hit = findOwnerField(v, depth + 1); if (hit) return hit; }
    return null;
  }
  if (!isObject(value)) return null;
  for (const [k, v] of Object.entries(value)) {
    if (OWNER_KEYS.has(k.toLowerCase().replace(/[_-]/g, ""))) return k;
    const hit = findOwnerField(v, depth + 1);
    if (hit) return hit;
  }
  return null;
}

function unknownKey(obj: Record<string, unknown>, allowed: readonly string[]): string | null {
  for (const k of Object.keys(obj)) if (!allowed.includes(k)) return k;
  return null;
}

function validTimeZone(tz: string): boolean {
  if (tz.length === 0 || tz.length > 64) return false;
  try { new Intl.DateTimeFormat("en-GB", { timeZone: tz }); return true; } catch { return false; }
}

function validCalendarDay(s: string): boolean {
  if (!DAY.test(s)) return false;
  const d = new Date(`${s}T00:00:00Z`);
  return !Number.isNaN(d.getTime()) && d.toISOString().startsWith(s);
}

export function normalizeMime(mime: string): string {
  return mime.split(";")[0].trim().toLowerCase();
}

function validUrl(s: string): boolean {
  if (s.length === 0 || chars(s) > INBOX_LIMITS.maxUrlChars) return false;
  try {
    const u = new URL(s);
    return (u.protocol === "https:" || u.protocol === "http:") && u.hostname.length > 0;
  } catch { return false; }
}

// ---------------------------------------------------------------- envelope

/** Parse the multipart `envelope` part: at most 64 KiB, a JSON object. */
export function parseEnvelopeJson(text: string): InboxResult<unknown> {
  if (utf8Length(text) > INBOX_LIMITS.maxEnvelopeBytes) return inboxFailure("too_large", "The envelope is over 64 KiB.");
  let parsed: unknown;
  try { parsed = JSON.parse(text); } catch { return bad("The envelope is not valid JSON."); }
  if (!isObject(parsed)) return bad("The envelope must be a JSON object.");
  return { ok: true, value: parsed };
}

/** Whether a request body of this size may be read at all. */
export function checkRequestSize(contentLength: number): InboxResult<true> {
  if (!Number.isFinite(contentLength) || contentLength < 0) return bad("The request size is not valid.");
  if (contentLength > INBOX_LIMITS.maxRequestBytes) return inboxFailure("too_large", "The request is over 30 MB.");
  return { ok: true, value: true };
}

/**
 * Validate an envelope. `route` is "public" for the HTTP function and
 * "trusted" for server code such as a future email adapter. Returns the
 * envelope typed, or the exact HTTP status and body to answer with.
 */
export function validateEnvelope(raw: unknown, route: InboxRoute = "public"): InboxResult<InboxEnvelope> {
  if (!isObject(raw)) return bad("The envelope must be a JSON object.");
  const owner = findOwnerField(raw);
  if (owner) return bad(`The envelope must not name an owner (${owner}); the owner comes from the credential.`);

  if (raw.v !== INBOX_CONTRACT_VERSION) {
    if (typeof raw.v === "number" && Number.isInteger(raw.v)) return inboxFailure("unsupported_version", `Contract version ${raw.v} is not supported.`);
    return bad("v must be the integer 1.");
  }
  const extra = unknownKey(raw, ["v", "capture_id", "channel", "device_id", "captured_at", "time_zone", "locale", "source", "origin", "items"]);
  if (extra) return bad(`Unknown envelope field: ${extra}.`);

  if (typeof raw.capture_id !== "string" || !UUID.test(raw.capture_id)) return bad("capture_id must be a UUID.");
  if (typeof raw.device_id !== "string" || !UUID.test(raw.device_id)) return bad("device_id must be a UUID.");

  const channel = raw.channel;
  const isPublic = typeof channel === "string" && (PUBLIC_CHANNELS as readonly string[]).includes(channel);
  const isTrustedOnly = typeof channel === "string" && (TRUSTED_ONLY_CHANNELS as readonly string[]).includes(channel);
  if (!isPublic && !isTrustedOnly) return bad("channel is not a known channel.");
  if (isTrustedOnly && route === "public") return inboxFailure("channel_disabled", "This channel is not available on the public route.");

  if (typeof raw.captured_at !== "string" || !TIMESTAMP.test(raw.captured_at) || Number.isNaN(Date.parse(raw.captured_at))) return bad("captured_at must be an ISO 8601 timestamp with a zone.");
  if (typeof raw.time_zone !== "string" || !validTimeZone(raw.time_zone)) return bad("time_zone must be an IANA time zone.");
  if (typeof raw.locale !== "string" || raw.locale.length > 35 || !LOCALE.test(raw.locale)) return bad("locale must be a language tag such as en_GB.");

  if (raw.source !== undefined) {
    if (!isObject(raw.source)) return bad("source must be an object.");
    const bs = unknownKey(raw.source, ["title", "url"]);
    if (bs) return bad(`Unknown source field: ${bs}.`);
    if (raw.source.title !== undefined && (typeof raw.source.title !== "string" || chars(raw.source.title) > INBOX_LIMITS.maxTitleChars)) return bad("source.title is not valid.");
    if (raw.source.url !== undefined && (typeof raw.source.url !== "string" || !validUrl(raw.source.url))) return bad("source.url must be an http or https URL of at most 2048 characters.");
    if (utf8Length(JSON.stringify(raw.source)) > INBOX_LIMITS.maxSourceBytes) return inboxFailure("too_large", "source is over 4 KiB.");
  }

  if (raw.origin !== undefined) {
    const o = raw.origin;
    if (!isObject(o) || unknownKey(o, ["kind", "id"]) || !(ORIGIN_KINDS as readonly unknown[]).includes(o.kind) || typeof o.id !== "string" || !UUID.test(o.id)) return bad("origin must be {kind, id}.");
  }

  if (!Array.isArray(raw.items) || raw.items.length === 0) return bad("items must be a non-empty array.");
  if (raw.items.length > INBOX_LIMITS.maxItems) return inboxFailure("too_large", "A capture carries at most 10 items.");

  const ids = new Set<string>();
  const parts = new Set<string>();
  let totalBytes = 0;
  for (const item of raw.items) {
    if (!isObject(item)) return bad("Each item must be an object.");
    if (typeof item.item_id !== "string" || !UUID.test(item.item_id)) return bad("item_id must be a UUID.");
    const id = item.item_id.toLowerCase();
    if (ids.has(id)) return bad("item_id must be unique within a capture.");
    ids.add(id);

    if (item.kind === "text") {
      const k = unknownKey(item, ["item_id", "kind", "text"]);
      if (k) return bad(`Unknown item field: ${k}.`);
      if (typeof item.text !== "string" || item.text.trim().length === 0) return bad("A text item needs non-empty text.");
      if (chars(item.text) > INBOX_LIMITS.maxTextChars) return inboxFailure("too_large", "Text is over 100,000 characters.");
    } else if (item.kind === "url") {
      const k = unknownKey(item, ["item_id", "kind", "url", "title"]);
      if (k) return bad(`Unknown item field: ${k}.`);
      if (typeof item.url !== "string" || !validUrl(item.url)) return bad("A url item needs an http or https URL of at most 2048 characters.");
      if (item.title !== undefined && (typeof item.title !== "string" || chars(item.title) > INBOX_LIMITS.maxTitleChars)) return bad("title is not valid.");
    } else if (item.kind === "file") {
      const k = unknownKey(item, ["item_id", "kind", "part", "name", "declared_mime", "byte_size", "sha256", "pages", "text"]);
      if (k) return bad(`Unknown item field: ${k}.`);
      if (typeof item.part !== "string" || !PART.test(item.part)) return bad("part must be file-<n>.");
      if (parts.has(item.part)) return bad("part must be unique within a capture.");
      parts.add(item.part);
      if (typeof item.name !== "string" || item.name.length === 0 || chars(item.name) > INBOX_LIMITS.maxNameChars) return bad("name is not valid.");
      if (typeof item.declared_mime !== "string") return bad("declared_mime must be a string.");
      if (!(ALLOWED_MIMES as readonly string[]).includes(normalizeMime(item.declared_mime))) return inboxFailure("unsupported_type", "This file type is not supported.");
      if (typeof item.byte_size !== "number" || !Number.isInteger(item.byte_size) || item.byte_size < 1) return bad("byte_size must be a positive integer.");
      if (item.byte_size > INBOX_LIMITS.maxFileBytes) return inboxFailure("too_large", "A file is over 10 MB.");
      totalBytes += item.byte_size;
      if (typeof item.sha256 !== "string" || !SHA256.test(item.sha256)) return bad("sha256 must be 64 lowercase hex characters.");
      if (item.pages !== undefined && (typeof item.pages !== "number" || !Number.isInteger(item.pages) || item.pages < 1 || item.pages > 100_000)) return bad("pages must be a positive integer.");
      if (item.text !== undefined) {
        if (typeof item.text !== "string") return bad("text must be a string.");
        if (chars(item.text) > INBOX_LIMITS.maxSidecarChars) return inboxFailure("too_large", "Sidecar text is over 50,000 characters.");
      }
    } else {
      return bad("kind must be file, url or text.");
    }
  }
  if (totalBytes > INBOX_LIMITS.maxRequestBytes) return inboxFailure("too_large", "The files total over 30 MB.");
  return { ok: true, value: raw as unknown as InboxEnvelope };
}

// ---------------------------------------------------------------- sniffer

const startsWith = (b: Uint8Array, sig: readonly number[], at = 0) => b.length >= at + sig.length && sig.every((x, i) => b[at + i] === x);
const ascii = (b: Uint8Array, at: number, n: number) => b.length >= at + n ? String.fromCharCode(...b.subarray(at, at + n)) : "";
const HEIC_BRANDS = ["heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs"];
const HEIF_BRANDS = ["mif1", "msf1"];

/**
 * Identify a file from its leading bytes (pass at least the first 8 KiB).
 * Returns null when the bytes match no supported type. Text is plain only
 * when the sample is valid UTF-8 with no NUL or other control characters.
 */
export function sniffMime(head: Uint8Array): InboxMime | null {
  if (head.length === 0) return null;
  if (ascii(head, 0, 5) === "%PDF-") return "application/pdf";
  if (startsWith(head, [0xff, 0xd8, 0xff])) return "image/jpeg";
  if (startsWith(head, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])) return "image/png";
  if (ascii(head, 4, 4) === "ftyp") {
    const brand = ascii(head, 8, 4);
    if (HEIC_BRANDS.includes(brand)) return "image/heic";
    if (HEIF_BRANDS.includes(brand)) return "image/heif";
    return null;
  }
  return looksLikeText(head.subarray(0, 8192)) ? "text/plain" : null;
}

function looksLikeText(sample: Uint8Array): boolean {
  for (const byte of sample) {
    if (byte < 0x20 && byte !== 0x09 && byte !== 0x0a && byte !== 0x0d && byte !== 0x0c) return false;
    if (byte === 0x7f) return false;
  }
  try { new TextDecoder("utf-8", { fatal: true }).decode(sample, { stream: true }); return true; } catch { return false; }
}

const familyOf = (mime: string): string => {
  const m = normalizeMime(mime);
  return m === "image/heic" || m === "image/heif" ? "heif" : m;
};

/** The declared type must be supported and in the same family as the bytes. */
export function checkFileBytes(declaredMime: string, head: Uint8Array): InboxResult<InboxMime> {
  const declared = normalizeMime(declaredMime);
  if (!(ALLOWED_MIMES as readonly string[]).includes(declared)) return inboxFailure("unsupported_type", "This file type is not supported.");
  const sniffed = sniffMime(head);
  if (!sniffed || familyOf(sniffed) !== familyOf(declared)) return inboxFailure("unsupported_type", "The file does not match its declared type.");
  return { ok: true, value: sniffed };
}

// ---------------------------------------------------------------- Actions v1

export const ACTION_KINDS = [
  "trip.add_plans", "receipt.create", "recipe.create", "list.add_link", "trip.update_plans", "trip.cancel_plans", "receipt.refund",
  "expense.create", "bill.draft_split", "list.add_items", "item.save", "item.set_details",
] as const;
export type InboxActionKind = (typeof ACTION_KINDS)[number];
/** Reconciliation (S2-03): kinds that change records an earlier action created, named by that action's server ids. */
export const RECONCILE_ACTION_KINDS = ["trip.update_plans", "trip.cancel_plans", "receipt.refund"] as const;
/** Kinds the worker never writes as auto: a cancellation, a refund, an expense, a draft split, or anything the general
 *  reading proposes always waits for the person (a CHECK on inbox_actions refuses policy auto for them; S2-03, S2-09, V2). */
export const REVIEW_ONLY_ACTION_KINDS = ["trip.cancel_plans", "receipt.refund", "expense.create", "bill.draft_split", "item.save", "item.set_details"] as const;
/** V2: one thing of any kind to keep, and details for an item that exists. Only `inbox_state_v2` lists them. */
export const ITEM_ACTION_KINDS = ["item.save", "item.set_details"] as const;
/** The remaining domains' kinds (S2-09): a personal expense and a draft split (the bills module), and shopping-list
 *  items. An `expense.create` and a `bill.draft_split` of one import are two ways to record one payment, so they carry
 *  the same `new_ids.bill` and only one of them can ever be applied (CONTRACT §8). */
export const DOMAIN_ACTION_KINDS = ["expense.create", "bill.draft_split", "list.add_items"] as const;
/** An expense's amount, a bill line and each bill extra: at most this many minor units (the bills module's bound, as
 *  parse-receipt's bill mode). */
export const MAX_BILL_MINOR = 1_000_000_000;
/** The plan fields an amendment may change. */
export const PLAN_FIELDS = ["title", "starts_at", "ends_at", "start_date", "end_date", "place"] as const;
export type PlanField = (typeof PLAN_FIELDS)[number];

export type PlanKind = "flight" | "hotel" | "train" | "event" | "other";
export type TripPlanDraft = {
  kind: PlanKind; title: string; starts_at?: string; ends_at?: string; start_date?: string; end_date?: string; place?: string; reference?: string;
};
export type TripAddPlansPayload = {
  new_ids: { trip?: string; plans: string[] };
  new_trip?: { title: string; destination?: string; start_date?: string; end_date?: string };
  plans: TripPlanDraft[];
};
export type ReceiptCreatePayload = {
  new_ids: { receipt: string; items: string[] };
  merchant: string; purchased_on: string; currency: string; total_minor: number;
  items: { name: string; quantity?: number; total_minor: number }[];
};
export type RecipeCreatePayload = {
  new_ids: { recipe: string };
  title: string; source_url?: string; servings?: number; ingredients: string[]; steps: string[];
  suggested_items?: { name: string; status: "on_list" | "not_on_list" }[];
};
export type ListAddLinkPayload = {
  new_ids: { item: string };
  url: string; title?: string; list_hint?: string;
};
/** A field-level guard: the device sets `field` to `to` only while the record still holds `from` (null: unset). */
export type FieldChange<F extends string, V> = { field: F; from: V | null; to: V | null };
/** An amendment of plans an earlier `trip.add_plans` created. Nothing is created, so `new_ids` is empty. */
export type TripUpdatePlansPayload = {
  new_ids: Record<string, never>;
  /** The action whose apply created the plans. */
  target: { action: string };
  /** `id` is the plan's id: the target action's `new_ids.plans[i]`. */
  plans: { id: string; changes: FieldChange<PlanField, string>[] }[];
};
/** A cancellation of plans an earlier `trip.add_plans` created: the device marks them cancelled, never deletes them. */
export type TripCancelPlansPayload = {
  new_ids: Record<string, never>;
  target: { action: string };
  plans: { id: string; title?: string }[];
  /** A refund the notice states, shown with the cancellation. */
  refund?: { amount_minor: number; currency: string };
};
/** A refund of a receipt an earlier `receipt.create` created: one refund line, and the guarded new total. */
export type ReceiptRefundPayload = {
  new_ids: { line: string };
  target: { action: string; receipt: string };
  currency: string; amount_minor: number; refunded_on?: string;
  changes?: FieldChange<"total_minor", number>[];
};
/** A personal expense (S2-09): a closed bill with one line and only "You", as the app's Add Expense makes one. From a
 *  restaurant receipt or a paid invoice. Always reviewed. */
export type ExpenseCreatePayload = {
  /** `bill` is the same UUID as a `bill.draft_split` of the same import's: the two are alternatives. */
  new_ids: { bill: string; line: string };
  title: string; spent_on: string; currency: string; amount_minor: number;
};
/** A draft split of a restaurant bill (S2-09): an open personal bill the person shares out, as Receipts ▸ Split a Bill
 *  makes one from a scan. Always reviewed. */
export type BillDraftSplitPayload = {
  new_ids: { bill: string; lines: string[] };
  merchant: string; billed_on?: string; currency: string;
  lines: { name: string; quantity?: number; total_minor: number }[];
  /** Printed extras (a service charge, a tip, tax added on top, a discount on the whole bill) and the printed total. Tax
   *  already inside the prices is not carried. */
  service_minor?: number; tip_minor?: number; tax_minor?: number; discount_minor?: number; total_minor?: number;
};
/** Shopping-list items (S2-09) for a list the person picks; the device skips any already on that list. Reviewed. */
export type ListAddItemsPayload = {
  new_ids: { items: string[] };
  items: { name: string; quantity?: number; unit?: string }[];
  list_hint?: string;
};
/** One thing of any kind (V2; android/docs/API_CONTRACT.md §19.5): no `title` when nobody could name it. */
export type ItemSavePayload = { new_ids: { item: string }; title?: string; note?: string; facts: ItemFacts & { source?: FactsSource } };
/** Details for the item a capture was started from (§19.6). `old` is what a part would replace: null for nothing, absent
 *  when the server can't see the item (`checked` false). */
export type ItemSetDetailsPayload = { new_ids: Record<string, never>; target: { item: string; checked: boolean }; parts: DetailPart[] };
export type InboxActionPayload =
  | TripAddPlansPayload | ReceiptCreatePayload | RecipeCreatePayload | ListAddLinkPayload
  | TripUpdatePlansPayload | TripCancelPlansPayload | ReceiptRefundPayload
  | ExpenseCreatePayload | BillDraftSplitPayload | ListAddItemsPayload | ItemSavePayload | ItemSetDetailsPayload;

const str = (v: unknown, max: number, min = 1): v is string => typeof v === "string" && chars(v) >= min && chars(v) <= max;
/** A place that says where a photo was taken: it stays on the device. */
const taken = (v: unknown) => isObject(v) && v.role === "taken";
const TAKEN = "Where a photo was taken stays on the device.";
export const MAX_DETAIL_PARTS = 45;
const optStr = (v: unknown, max: number) => v === undefined || str(v, max);
const isUuid = (v: unknown): v is string => typeof v === "string" && UUID.test(v);
const uuidList = (v: unknown, max: number): v is string[] => Array.isArray(v) && v.length <= max && v.every(isUuid) && new Set(v.map((x) => (x as string).toLowerCase())).size === v.length;
const optTimestamp = (v: unknown) => v === undefined || (typeof v === "string" && TIMESTAMP.test(v) && !Number.isNaN(Date.parse(v)));
const minor = (v: unknown): v is number => typeof v === "number" && Number.isSafeInteger(v) && v >= 0;
const positiveMinor = (v: unknown): v is number => minor(v) && v >= 1;
const currencyCode = (v: unknown) => typeof v === "string" && /^[A-Z]{3}$/.test(v);
const billMinor = (v: unknown): v is number => minor(v) && v <= MAX_BILL_MINOR;
const optDay = (v: unknown) => v === undefined || (typeof v === "string" && validCalendarDay(v));
/** `target` holds exactly `keys`, each a UUID (the server ids of the action being reconciled). */
const targetOf = (v: unknown, keys: readonly string[]) => isObject(v) && !unknownKey(v, keys) && keys.every((k) => isUuid(v[k]));

const PLAN_KINDS = ["flight", "hotel", "train", "event", "other"];
/** The extras a draft split may carry, in minor units (S2-09). */
const BILL_EXTRAS = ["service_minor", "tip_minor", "tax_minor", "discount_minor", "total_minor"] as const;

/** A plan field's value in a change: null (unset), or what `trip.add_plans` accepts for that field. */
function planValue(field: string, v: unknown): boolean {
  if (v === null) return true;
  if (field === "title") return str(v, 200);
  if (field === "place") return str(v, 300);
  if (field === "start_date" || field === "end_date") return typeof v === "string" && validCalendarDay(v);
  return typeof v === "string" && TIMESTAMP.test(v) && !Number.isNaN(Date.parse(v));
}

/** The plans of a reconciling payload: 1 to 20, each an object of `keys` with a distinct UUID `id`; the message for
 *  the first that isn't, or null. */
function reconciledPlans(plans: unknown, keys: readonly string[], shape: string): string | null {
  if (!Array.isArray(plans) || plans.length < 1 || plans.length > 20) return "plans must hold 1 to 20 plans.";
  const seen = new Set<string>();
  for (const p of plans) {
    if (!isObject(p) || unknownKey(p, keys) || !isUuid(p.id)) return `A plan must be ${shape} with a UUID id.`;
    if (seen.has(p.id.toLowerCase())) return "Each plan appears once.";
    seen.add(p.id.toLowerCase());
  }
  return null;
}

/**
 * Validate an action payload against its v1 schema. The server calls this
 * before storing an action, and the device before applying one. Every id the
 * device will create must be listed in `new_ids`, allocated by the server.
 */
export function validateActionPayload(kind: string, payload: unknown): InboxResult<InboxActionPayload> {
  if (!(ACTION_KINDS as readonly string[]).includes(kind)) return bad(`Unknown action kind: ${kind}.`);
  if (!isObject(payload)) return bad("An action payload must be an object.");
  if (findOwnerField(payload)) return bad("An action payload must not name an owner.");
  const ids = payload.new_ids;
  if (!isObject(ids)) return bad("new_ids is required.");

  if (kind === "trip.add_plans") {
    if (unknownKey(payload, ["new_ids", "new_trip", "plans"]) || unknownKey(ids, ["trip", "plans"])) return bad("Unknown field in trip.add_plans.");
    if (!Array.isArray(payload.plans) || payload.plans.length < 1 || payload.plans.length > 20) return bad("plans must hold 1 to 20 plans.");
    if (!uuidList(ids.plans, 20) || ids.plans.length !== payload.plans.length) return bad("new_ids.plans must be one distinct UUID per plan.");
    if ((payload.new_trip === undefined) !== (ids.trip === undefined)) return bad("new_trip and new_ids.trip go together.");
    if (ids.trip !== undefined && !isUuid(ids.trip)) return bad("new_ids.trip must be a UUID.");
    if (payload.new_trip !== undefined) {
      const t = payload.new_trip;
      if (!isObject(t) || unknownKey(t, ["title", "destination", "start_date", "end_date"])) return bad("new_trip is not valid.");
      if (!str(t.title, 200) || !optStr(t.destination, 200)) return bad("new_trip is not valid.");
      for (const d of [t.start_date, t.end_date]) if (d !== undefined && (typeof d !== "string" || !validCalendarDay(d))) return bad("new_trip dates must be YYYY-MM-DD.");
    }
    for (const p of payload.plans) {
      if (!isObject(p) || unknownKey(p, ["kind", "title", "starts_at", "ends_at", "start_date", "end_date", "place", "reference"])) return bad("A plan is not valid.");
      if (typeof p.kind !== "string" || !PLAN_KINDS.includes(p.kind) || !str(p.title, 200)) return bad("A plan needs a kind and a title.");
      for (const d of [p.start_date, p.end_date]) if (d !== undefined && (typeof d !== "string" || !validCalendarDay(d))) return bad("A plan date must be YYYY-MM-DD.");
      if ((p.starts_at !== undefined && p.start_date !== undefined) || (p.ends_at !== undefined && p.end_date !== undefined)) return bad("A plan has a time or a date, not both.");
      if (!optTimestamp(p.starts_at) || !optTimestamp(p.ends_at) || !optStr(p.place, 300) || !optStr(p.reference, 100)) return bad("A plan is not valid.");
    }
  } else if (kind === "receipt.create") {
    if (unknownKey(payload, ["new_ids", "merchant", "purchased_on", "currency", "total_minor", "items"]) || unknownKey(ids, ["receipt", "items"])) return bad("Unknown field in receipt.create.");
    if (!isUuid(ids.receipt)) return bad("new_ids.receipt must be a UUID.");
    if (!Array.isArray(payload.items) || payload.items.length > 200) return bad("items must hold at most 200 lines.");
    if (!uuidList(ids.items, 200) || ids.items.length !== payload.items.length) return bad("new_ids.items must be one distinct UUID per line.");
    if (!str(payload.merchant, 200)) return bad("merchant is required.");
    if (typeof payload.purchased_on !== "string" || !validCalendarDay(payload.purchased_on)) return bad("purchased_on must be YYYY-MM-DD.");
    if (typeof payload.currency !== "string" || !/^[A-Z]{3}$/.test(payload.currency)) return bad("currency must be an ISO 4217 code.");
    if (!minor(payload.total_minor)) return bad("total_minor must be a non-negative integer of minor units.");
    for (const i of payload.items) {
      if (!isObject(i) || unknownKey(i, ["name", "quantity", "total_minor"]) || !str(i.name, 300) || !minor(i.total_minor)) return bad("A receipt line is not valid.");
      // S2-10 (S1-L4, server half): a whole number from 1 to 999, the bound the receipt schema and a draft split's lines keep.
      if (i.quantity !== undefined && (typeof i.quantity !== "number" || !Number.isInteger(i.quantity) || i.quantity < 1 || i.quantity > 999)) return bad("quantity must be a whole number from 1 to 999.");
    }
  } else if (kind === "recipe.create") {
    if (unknownKey(payload, ["new_ids", "title", "source_url", "servings", "ingredients", "steps", "suggested_items"]) || unknownKey(ids, ["recipe"])) return bad("Unknown field in recipe.create.");
    if (!isUuid(ids.recipe)) return bad("new_ids.recipe must be a UUID.");
    if (!str(payload.title, 300)) return bad("title is required.");
    if (payload.source_url !== undefined && (typeof payload.source_url !== "string" || !validUrl(payload.source_url))) return bad("source_url must be an http or https URL.");
    if (payload.servings !== undefined && (typeof payload.servings !== "number" || !Number.isInteger(payload.servings) || payload.servings < 1 || payload.servings > 1000)) return bad("servings is not valid.");
    for (const field of ["ingredients", "steps"] as const) {
      const list = payload[field];
      if (!Array.isArray(list) || list.length > 200 || !list.every((s) => str(s, 2000))) return bad(`${field} must be a list of text lines.`);
    }
    if (payload.suggested_items !== undefined) {
      const s = payload.suggested_items;
      if (!Array.isArray(s) || s.length > 200 || !s.every((x) => isObject(x) && !unknownKey(x, ["name", "status"]) && str(x.name, 200) && (x.status === "on_list" || x.status === "not_on_list"))) return bad("suggested_items is not valid.");
    }
  } else if (kind === "list.add_link") {
    if (unknownKey(payload, ["new_ids", "url", "title", "list_hint"]) || unknownKey(ids, ["item"])) return bad("Unknown field in list.add_link.");
    if (!isUuid(ids.item)) return bad("new_ids.item must be a UUID.");
    if (typeof payload.url !== "string" || !validUrl(payload.url)) return bad("url must be an http or https URL.");
    if (!optStr(payload.title, 500) || !optStr(payload.list_hint, 200)) return bad("title or list_hint is not valid.");
  } else if (kind === "trip.update_plans") {
    if (unknownKey(payload, ["new_ids", "target", "plans"]) || unknownKey(ids, [])) return bad("Unknown field in trip.update_plans.");
    if (!targetOf(payload.target, ["action"])) return bad("target.action must be a UUID.");
    const shape = reconciledPlans(payload.plans, ["id", "changes"], "{id, changes}");
    if (shape) return bad(shape);
    for (const p of payload.plans as Record<string, unknown>[]) {
      const changes = p.changes;
      if (!Array.isArray(changes) || changes.length < 1 || changes.length > 6) return bad("A plan holds 1 to 6 changes.");
      const fields = new Set<string>();
      for (const c of changes) {
        if (!isObject(c) || unknownKey(c, ["field", "from", "to"]) || !Object.hasOwn(c, "from") || !Object.hasOwn(c, "to")) return bad("A change is {field, from, to}.");
        if (typeof c.field !== "string" || !(PLAN_FIELDS as readonly string[]).includes(c.field)) return bad("A change names a plan field.");
        if (fields.has(c.field)) return bad("A field changes once per plan.");
        fields.add(c.field);
        if (!planValue(c.field, c.from) || !planValue(c.field, c.to)) return bad("A change value is not valid for its field.");
        if (c.field === "title" && c.to === null) return bad("A plan keeps its title.");
        if (c.from === c.to) return bad("A change must change the value.");
      }
      const to = (field: string) => (changes as Record<string, unknown>[]).find((c) => c.field === field)?.to ?? null;
      if ((to("starts_at") !== null && to("start_date") !== null) || (to("ends_at") !== null && to("end_date") !== null)) return bad("A plan has a time or a date, not both.");
    }
  } else if (kind === "trip.cancel_plans") {
    if (unknownKey(payload, ["new_ids", "target", "plans", "refund"]) || unknownKey(ids, [])) return bad("Unknown field in trip.cancel_plans.");
    if (!targetOf(payload.target, ["action"])) return bad("target.action must be a UUID.");
    const shape = reconciledPlans(payload.plans, ["id", "title"], "{id, title?}");
    if (shape) return bad(shape);
    if (!(payload.plans as Record<string, unknown>[]).every((p) => optStr(p.title, 200))) return bad("A plan title is not valid.");
    if (payload.refund !== undefined) {
      const r = payload.refund;
      if (!isObject(r) || unknownKey(r, ["amount_minor", "currency"]) || !positiveMinor(r.amount_minor) || !currencyCode(r.currency)) return bad("refund is not valid.");
    }
  } else if (kind === "receipt.refund") {
    if (unknownKey(payload, ["new_ids", "target", "currency", "amount_minor", "refunded_on", "changes"]) || unknownKey(ids, ["line"])) return bad("Unknown field in receipt.refund.");
    if (!isUuid(ids.line)) return bad("new_ids.line must be a UUID.");
    if (!targetOf(payload.target, ["action", "receipt"])) return bad("target.action and target.receipt must be UUIDs.");
    if (!currencyCode(payload.currency)) return bad("currency must be an ISO 4217 code.");
    if (!positiveMinor(payload.amount_minor)) return bad("amount_minor must be a positive integer of minor units.");
    if (payload.refunded_on !== undefined && (typeof payload.refunded_on !== "string" || !validCalendarDay(payload.refunded_on))) return bad("refunded_on must be YYYY-MM-DD.");
    if (payload.changes !== undefined) {
      const c = payload.changes;
      if (!Array.isArray(c) || c.length > 1 || !c.every((x) => isObject(x) && !unknownKey(x, ["field", "from", "to"]) && x.field === "total_minor" && minor(x.from) && minor(x.to) && x.from !== x.to)) return bad("changes is not valid.");
    }
  } else if (kind === "expense.create") {
    // S2-09: a personal expense, as the app's Add Expense saves one (one line, only "You").
    if (unknownKey(payload, ["new_ids", "title", "spent_on", "currency", "amount_minor"]) || unknownKey(ids, ["bill", "line"])) return bad("Unknown field in expense.create.");
    if (!isUuid(ids.bill) || !isUuid(ids.line) || String(ids.bill).toLowerCase() === String(ids.line).toLowerCase()) return bad("new_ids.bill and new_ids.line must be two different UUIDs.");
    if (!str(payload.title, 200)) return bad("title is required.");
    if (typeof payload.spent_on !== "string" || !validCalendarDay(payload.spent_on)) return bad("spent_on must be YYYY-MM-DD.");
    if (!currencyCode(payload.currency)) return bad("currency must be an ISO 4217 code.");
    if (!positiveMinor(payload.amount_minor) || payload.amount_minor > MAX_BILL_MINOR) return bad("amount_minor must be 1 to 1,000,000,000 minor units.");
  } else if (kind === "bill.draft_split") {
    // S2-09: a draft split of a restaurant bill, as a scanned bill (lines, printed extras and total).
    if (unknownKey(payload, ["new_ids", "merchant", "billed_on", "currency", "lines", ...BILL_EXTRAS]) || unknownKey(ids, ["bill", "lines"])) return bad("Unknown field in bill.draft_split.");
    if (!isUuid(ids.bill)) return bad("new_ids.bill must be a UUID.");
    if (!Array.isArray(payload.lines) || payload.lines.length < 1 || payload.lines.length > 200) return bad("lines must hold 1 to 200 lines.");
    if (!uuidList(ids.lines, 200) || ids.lines.length !== payload.lines.length || ids.lines.some((x) => x.toLowerCase() === String(ids.bill).toLowerCase())) return bad("new_ids.lines must be one distinct UUID per line.");
    if (!str(payload.merchant, 200)) return bad("merchant is required.");
    if (!optDay(payload.billed_on)) return bad("billed_on must be YYYY-MM-DD.");
    if (!currencyCode(payload.currency)) return bad("currency must be an ISO 4217 code.");
    for (const l of payload.lines) {
      if (!isObject(l) || unknownKey(l, ["name", "quantity", "total_minor"]) || !str(l.name, 200) || !billMinor(l.total_minor)) return bad("A bill line is not valid.");
      if (l.quantity !== undefined && (typeof l.quantity !== "number" || !Number.isInteger(l.quantity) || l.quantity < 1 || l.quantity > 999)) return bad("quantity must be a whole number from 1 to 999.");
    }
    for (const f of BILL_EXTRAS) if (payload[f] !== undefined && !billMinor(payload[f])) return bad(`${f} must be 0 to 1,000,000,000 minor units.`);
  } else if (kind === "item.save") {
    if (unknownKey(payload, ["new_ids", "title", "note", "facts"]) || unknownKey(ids, ["item"])) return bad("Unknown field in item.save.");
    if (!isUuid(ids.item)) return bad("new_ids.item must be a UUID.");
    if (!optStr(payload.title, 200) || !optStr(payload.note, 2000)) return bad("title or note is not valid.");
    const f = payload.facts;
    if (!isObject(f) || typeof f.v !== "number" || !Number.isInteger(f.v) || f.v < 1 || f.v > 1000 || utf8Length(JSON.stringify(f)) > 20_480) return bad("facts is not valid.");
    if ((Array.isArray(f.places) ? f.places : [f.places]).some(taken)) return bad(TAKEN);
  } else if (kind === "item.set_details") {
    if (unknownKey(payload, ["new_ids", "target", "parts"]) || Object.keys(ids).length) return bad("Unknown field in item.set_details.");
    const t = payload.target;
    if (!isObject(t) || unknownKey(t, ["item", "checked"]) || !isUuid(t.item) || typeof t.checked !== "boolean") return bad("target is {item, checked}.");
    if (!Array.isArray(payload.parts) || payload.parts.length > MAX_DETAIL_PARTS) return bad("parts must hold at most 45 parts.");
    const seen = new Set<string>();
    for (const p of payload.parts) {
      if (!isObject(p) || unknownKey(p, ["part", "new", "old"])) return bad("A part is {part, new, old}.");
      const { part, new: now, old = null } = p;
      let key = part;
      if (part === "fields" || part === "dates" || part === "places" || part === "links") {
        if (!isObject(now) || !str(now.id, 24) || (old !== null && !(isObject(old) && old.id === now.id))) return bad("A part keeps the id of the one it replaces.");
        key = `${part}:${now.id}`;
      } else if (part === "type" || part === "look" || part === "summary") {
        if (!str(now, 280) || (old !== null && typeof old !== "string")) return bad("A part is not valid.");
      } else if (part === "concepts") {
        if (!Array.isArray(now) || (old !== null && !Array.isArray(old))) return bad("A part is not valid.");
      } else return bad("A part names a part of the details.");
      if (seen.has(key as string)) return bad("A part comes once.");
      seen.add(key as string);
      if (taken(now) || taken(old)) return bad(TAKEN);
    }
  } else {
    // S2-09: shopping-list items for a list the person picks.
    if (unknownKey(payload, ["new_ids", "items", "list_hint"]) || unknownKey(ids, ["items"])) return bad("Unknown field in list.add_items.");
    if (!Array.isArray(payload.items) || payload.items.length < 1 || payload.items.length > 100) return bad("items must hold 1 to 100 items.");
    if (!uuidList(ids.items, 100) || ids.items.length !== payload.items.length) return bad("new_ids.items must be one distinct UUID per item.");
    for (const i of payload.items) {
      if (!isObject(i) || unknownKey(i, ["name", "quantity", "unit"]) || !str(i.name, 200) || !optStr(i.unit, 20)) return bad("An item is not valid.");
      if (i.quantity !== undefined && (typeof i.quantity !== "number" || !Number.isFinite(i.quantity) || !(i.quantity > 0) || i.quantity > 9999)) return bad("quantity must be more than 0 and at most 9999.");
    }
    if (!optStr(payload.list_hint, 200)) return bad("list_hint is not valid.");
  }
  return { ok: true, value: payload as unknown as InboxActionPayload };
}


// ---------------------------------------------------------------- typed drafts (S2-09)

/**
 * Typed drafts: what an import would make in a module ClearList doesn't have yet (BRIEF §3 "Domain adapters"). The worker
 * stores them in `inbox_typed_drafts` (20261218110300_inbox_domains), behind the domain's flag, and nothing ever applies
 * them: they are not actions, so no device claims one, and the SQL payload check refuses any action of these kinds.
 * When the module exists, a later batch turns a held draft into an action of its own.
 */
export const TYPED_DRAFT_KINDS = ["budget.expense", "place.save", "reminder.suggest"] as const;
export type TypedDraftKind = (typeof TYPED_DRAFT_KINDS)[number];
/** The flag each kind waits behind, and the module it would need (reported in PROGRESS "Domain dependencies"). */
export const TYPED_DRAFT_FLAGS: Readonly<Record<TypedDraftKind, string>> = {
  "budget.expense": "domain:budget", "place.save": "domain:places", "reminder.suggest": "domain:invoices",
};
export const TYPED_DRAFT_MODULES: Readonly<Record<TypedDraftKind, string>> = {
  "budget.expense": "personal budget", "place.save": "saved places", "reminder.suggest": "bill reminders",
};
/** What kind of place a saved place is: from schema.org's type or the page, never guessed. */
export const PLACE_CATEGORIES = ["restaurant", "cafe", "bar", "bakery", "attraction", "museum", "park", "shop", "venue", "other"] as const;
export type PlaceCategory = (typeof PLACE_CATEGORIES)[number];
/** A grocery receipt's entry in a personal budget. */
export type BudgetExpenseTypedDraft = { merchant: string; purchased_on: string; currency: string; total_minor: number };
/** A restaurant or attraction to keep as a private saved place. */
export type PlaceSaveTypedDraft = { name: string; url?: string; address?: string; city?: string; country?: string; category?: PlaceCategory };
/** A reminder to pay an invoice that is still due. */
export type ReminderSuggestTypedDraft = {
  supplier: string; reference?: string; issued_on?: string; due_on?: string; currency?: string; amount_minor?: number;
};
export type TypedDraft = BudgetExpenseTypedDraft | PlaceSaveTypedDraft | ReminderSuggestTypedDraft;

/** Validate a typed draft as `inbox_typed_drafts.draft` stores it (SQL twin: `inbox_typed_draft_error`). Closed objects,
 *  no owner field, the same bounds as the actions they will become. */
export function validateTypedDraft(kind: string, draft: unknown): InboxResult<TypedDraft> {
  if (!(TYPED_DRAFT_KINDS as readonly string[]).includes(kind)) return bad(`Unknown typed draft kind: ${kind}.`);
  if (!isObject(draft)) return bad("A typed draft must be an object.");
  if (findOwnerField(draft)) return bad("A typed draft must not name an owner.");
  if (kind === "budget.expense") {
    if (unknownKey(draft, ["merchant", "purchased_on", "currency", "total_minor"])) return bad("Unknown field in budget.expense.");
    if (!str(draft.merchant, 200)) return bad("merchant is required.");
    if (typeof draft.purchased_on !== "string" || !validCalendarDay(draft.purchased_on)) return bad("purchased_on must be YYYY-MM-DD.");
    if (!currencyCode(draft.currency)) return bad("currency must be an ISO 4217 code.");
    if (!minor(draft.total_minor)) return bad("total_minor must be a non-negative integer of minor units.");
  } else if (kind === "place.save") {
    if (unknownKey(draft, ["name", "url", "address", "city", "country", "category"])) return bad("Unknown field in place.save.");
    if (!str(draft.name, 200)) return bad("name is required.");
    if (draft.url !== undefined && (typeof draft.url !== "string" || !validUrl(draft.url))) return bad("url must be an http or https URL.");
    if (!optStr(draft.address, 500) || !optStr(draft.city, 100) || !optStr(draft.country, 100)) return bad("address, city or country is not valid.");
    if (draft.category !== undefined && !(PLACE_CATEGORIES as readonly unknown[]).includes(draft.category)) return bad("category is not a place category.");
  } else {
    if (unknownKey(draft, ["supplier", "reference", "issued_on", "due_on", "currency", "amount_minor"])) return bad("Unknown field in reminder.suggest.");
    if (!str(draft.supplier, 200)) return bad("supplier is required.");
    if (!optStr(draft.reference, 40)) return bad("reference is not valid.");
    if (!optDay(draft.issued_on) || !optDay(draft.due_on)) return bad("issued_on and due_on must be YYYY-MM-DD.");
    if ((draft.currency === undefined) !== (draft.amount_minor === undefined)) return bad("currency and amount_minor go together.");
    if (draft.currency !== undefined && !currencyCode(draft.currency)) return bad("currency must be an ISO 4217 code.");
    if (draft.amount_minor !== undefined && (!positiveMinor(draft.amount_minor) || draft.amount_minor > MAX_BILL_MINOR)) return bad("amount_minor must be 1 to 1,000,000,000 minor units.");
    if (draft.due_on === undefined && draft.amount_minor === undefined) return bad("A reminder needs a due date or an amount.");
  }
  return { ok: true, value: draft as unknown as TypedDraft };
}
