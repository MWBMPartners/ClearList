// Placeholders for personal values (decision G-D1; docs/gdpr/PII_LAYER.md). Before a model call, `tokenise` replaces
// each value `detect` finds with a typed placeholder (⟦NAME_1⟧, ⟦REF_2⟧); the provider never sees the value. After
// the call, `restore` puts the originals back into the reply, so the person still gets them. A card number is masked
// for good ("•••• 1234"), and a secret (a password, a PIN, an entry code) is a placeholder that is never restored: no
// reply needs one. The map lives in memory for one request: it can't be logged, serialised or stored.
// Pure TypeScript: no network, no logs.

import { detect, IBAN_LENGTHS, type PiiContext, type PiiKind, type Span } from "./detect.ts";

export type { PiiContext, PiiKind, Span };

/** The placeholder label of each kind. */
export const LABELS: Readonly<Record<Exclude<PiiKind, "card">, string>> = {
  email: "EMAIL", phone: "PHONE", iban: "IBAN", bank: "BANK", id: "ID", dob: "DOB", ip: "IP", plate: "PLATE", ref: "REF",
  name: "NAME", address: "ADDRESS", postcode: "POSTCODE", query: "QUERY", health: "HEALTH", number: "NUM", secret: "SECRET",
};

/** A placeholder, as tokenise writes it and restore reads it (spaces inside tolerated, as a model may add them). */
export const PLACEHOLDER = /⟦\s{0,2}([A-Z]{2,10})_(\d{1,4})\s{0,2}⟧/g;

const REDACTED = "[pii map: not printable]";

/** Placeholder to original value, for one request. Printing, inspecting or serialising it gives nothing away. */
export class PiiMap {
  #entries = new Map<string, string>();
  /** The original behind [placeholder] (as written, "⟦NAME_1⟧"), or undefined. */
  get(placeholder: string): string | undefined { return this.#entries.get(placeholder); }
  has(placeholder: string): boolean { return this.#entries.has(placeholder); }
  get size(): number { return this.#entries.size; }
  /** @internal tokenise and `_shared/ai` only. */
  set(placeholder: string, value: string): void { this.#entries.set(placeholder, value); }
  /** Whether `is` says yes to a label and the value it hides ("NAME", "Ana"). Only the yes or no comes out. */
  some(is: (label: string, value: string) => boolean): boolean { return [...this.#entries].some(([p, value]) => is(/[A-Z]+/.exec(p)?.[0] ?? "", value)); }
  toJSON(): string { return REDACTED; }
  toString(): string { return REDACTED; }
  [Symbol.for("nodejs.util.inspect.custom")](): string { return REDACTED; }
  [Symbol.for("Deno.customInspect")](): string { return REDACTED; }
}

export type Tokenised = { text: string; map: PiiMap };

/** A brace already in the input can't forge a placeholder: ⟦ and ⟧ become [ and ]. */
export const neutralise = (text: string) => text.replace(/⟦/g, "[").replace(/⟧/g, "]");

/** A card number's mask: its last four digits at most. */
export function maskCard(value: string): string {
  const digits = value.replace(/\D/g, "");
  return `•••• ${digits.slice(-4)}`;
}

/** The same value (case and spacing aside) gets the same placeholder within a request. */
export const keyOf = (kind: PiiKind, value: string) => `${kind}\u0000${value.normalize("NFKC").toLowerCase().replace(/\s+/gu, " ").trim()}`;

/** A span with what stands for it in the text sent: its placeholder ("⟦REF_1⟧"), or a card's mask ("•••• 1234"). */
export type Placed = Span & { label: string };

/** [text] with every personal value replaced by a placeholder, the map to restore them, and the spans with their
 *  labels (indices in UTF-16 units of [text]). Deterministic: the same text and context give the same result. The
 *  numbering is tokenise's, so an image redaction plan built from it (parse-receipt `redact-plan`) draws the very
 *  placeholders the same text gets on the later scan. */
export function placeholders(text: string, ctx: PiiContext = {}): Tokenised & { spans: Placed[] } {
  const map = new PiiMap();
  if (typeof text !== "string" || text === "") return { text: typeof text === "string" ? text : "", map, spans: [] };
  const safe = neutralise(text);
  const spans = detect(safe, ctx);
  const seen = new Map<string, string>();
  const counts = new Map<string, number>();
  const placed: Placed[] = [];
  let out = "", at = 0;
  for (const s of spans) {
    out += safe.slice(at, s.start);
    at = s.end;
    if (s.kind === "card") {
      const mask = maskCard(s.value);
      out += mask;
      placed.push({ ...s, label: mask });
      continue;
    }
    const key = keyOf(s.kind, s.value);
    let placeholder = seen.get(key);
    if (!placeholder) {
      const label = LABELS[s.kind];
      const n = (counts.get(label) ?? 0) + 1;
      counts.set(label, n);
      placeholder = `⟦${label}_${n}⟧`;
      seen.set(key, placeholder);
      // A secret is never put back: its placeholder has no entry, so a reply that copies it loses it.
      if (s.kind !== "secret") map.set(placeholder, s.value);
    }
    out += placeholder;
    placed.push({ ...s, label: placeholder });
  }
  return { text: out + safe.slice(at), map, spans: placed };
}

/** [text] with every personal value replaced by a placeholder, and the map to restore them. Deterministic: the same
 *  text and context give the same text and map (the overnight lane rebuilds the map from the stored item). */
export function tokenise(text: string, ctx: PiiContext = {}): Tokenised {
  const { text: out, map } = placeholders(text, ctx);
  return { text: out, map };
}

/** A span that can't be a false reading: the detector checked a card's or an IBAN's digits (and the country is one it
 *  knows), and an e-mail address has its "@". The inbox's egress check refuses these (`_shared/ai/egress.ts`). */
export const certain = (s: Span): boolean =>
  s.kind === "card" || (s.kind === "email" && s.value.includes("@")) || (s.kind === "iban" && Object.hasOwn(IBAN_LENGTHS, s.value.slice(0, 2).toUpperCase()));

const swap = (text: string, spans: readonly Span[], by: (s: Span) => string): string => {
  let out = "", at = 0;
  for (const s of spans) { out += text.slice(at, s.start) + by(s); at = s.end; }
  return out + text.slice(at);
};
const PASSES = 4;

/** [texts] with every personal value a placeholder, numbered across all of them, and the one map that restores a reply.
 *  Taking a value out can leave the text beside it reading as another ("a@b.org4111 1111 1111 1111"), so each text is
 *  read again, as the egress check will read it, until it holds nothing [again] picks. What a few passes can't clear is
 *  an ellipsis, for good. The first pass is `tokenise`: a text it leaves clean is the very text `tokenise` gives. */
export function placeholderAll(texts: readonly string[], ctx: PiiContext, again: (s: Span) => boolean): { texts: string[]; map: PiiMap } {
  const map = new PiiMap(), seen = new Map<string, string>(), counts = new Map<string, number>();
  const place = (s: Span): string => {
    if (s.kind === "card") return maskCard(s.value);
    const key = keyOf(s.kind, s.value);
    let placeholder = seen.get(key);
    if (!placeholder) {
      const label = LABELS[s.kind], n = (counts.get(label) ?? 0) + 1;
      counts.set(label, n);
      placeholder = `⟦${label}_${n}⟧`;
      seen.set(key, placeholder);
      // A later pass can take in an earlier placeholder: its own value is put back first. A secret is never restored.
      if (s.kind !== "secret") map.set(placeholder, restore(s.value, map));
    }
    return placeholder;
  };
  return {
    texts: texts.map((raw) => {
      const safe = neutralise(raw);
      let text = swap(safe, detect(safe, ctx), place);
      for (let i = 1; i < PASSES; i++) {
        const left = detect(text, { wide: ctx.wide }).filter(again);
        if (left.length === 0) return text;
        text = swap(text, left, place);
      }
      return blankLeft(text, ctx, again);
    }),
    map,
  };
}

/** [text] with whatever [again] still picks as an ellipsis: for a text cut out of a placeholdered one, where a cut can
 *  make a value of what wasn't. Unchanged when there is nothing. */
export function blankLeft(text: string, ctx: PiiContext, again: (s: Span) => boolean): string {
  for (let i = 0; i < PASSES; i++) {
    const left = detect(text, { wide: ctx.wide }).filter(again);
    if (left.length === 0) break;
    text = swap(text, left, () => "…");
  }
  return text;
}

/** [text] with every personal value replaced by [mark] ("…"): for text no reply needs to restore (trip-ai). */
export function blank(text: string, ctx: PiiContext = {}, mark = "…"): string {
  if (typeof text !== "string" || text === "") return typeof text === "string" ? text : "";
  const safe = neutralise(text);
  let out = "", at = 0;
  for (const s of detect(safe, ctx)) { out += safe.slice(at, s.start) + mark; at = s.end; }
  return out + safe.slice(at);
}

/** One string restored: known placeholders back to their originals, unknown ones (a model's invention) and stray
 *  braces removed. */
function restoreString(s: string, map: PiiMap): string {
  if (!s.includes("⟦") && !s.includes("⟧")) return s;
  let dropped = false;
  const out = s.replace(PLACEHOLDER, (_whole, label: string, n: string) => {
    const value = map.get(`⟦${label}_${Number(n)}⟧`);
    if (value === undefined) { dropped = true; return ""; }
    return value;
  }).replace(/[⟦⟧]/g, () => { dropped = true; return ""; });
  return dropped ? out.replace(/[ \t]{2,}/g, " ").replace(/\s+([,.;:!?)])/g, "$1").trim() : out;
}

/** [value] (a reply: strings, arrays, objects) with every string restored; keys and non-strings unchanged. A new
 *  value: [value] is not modified. */
export function restore<T>(value: T, map: PiiMap): T {
  const walk = (v: unknown, depth: number): unknown => {
    if (typeof v === "string") return restoreString(v, map);
    if (depth > 64 || v === null || typeof v !== "object") return v;
    if (Array.isArray(v)) return v.map((x) => walk(x, depth + 1));
    const out: Record<string, unknown> = {};
    for (const [k, x] of Object.entries(v as Record<string, unknown>)) out[k] = walk(x, depth + 1);
    return out;
  };
  return walk(value, 0) as T;
}

/** A model's JSON reply text, restored: parsed and walked when it is JSON; otherwise each placeholder is replaced by
 *  its original escaped for a JSON string (a placeholder only ever stands inside one), so a fenced reply still parses
 *  as it would have. Null stays null. */
export function restoreJson(text: string | null, map: PiiMap): string | null {
  if (text === null || map.size === 0 && !/[⟦⟧]/.test(text)) return text;
  try {
    return JSON.stringify(restore(JSON.parse(text), map));
  } catch {
    return text.replace(PLACEHOLDER, (_, label: string, n: string) => {
      const value = map.get(`⟦${label}_${Number(n)}⟧`);
      return value === undefined ? "" : JSON.stringify(value).slice(1, -1);
    }).replace(/[⟦⟧]/g, "");
  }
}
