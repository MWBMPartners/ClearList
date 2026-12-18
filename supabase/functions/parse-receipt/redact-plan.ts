/** parse-receipt `mode: "redact-plan"` (docs/gdpr/IMAGE_REDACTION.md): which characters of a photo's OCR lines a device
 *  paints over before the photo is sent, and the placeholder to draw in each box. The spans are the placeholder layer's
 *  (`_shared/pii`, decision G-D1), numbered as the later scan numbers the same text, so a label drawn on the photo is the
 *  placeholder the scan's map restores. No model call, no reservation; nothing is logged or stored. */
import { type PiiContext, type PiiKind, placeholders } from "../_shared/pii/tokenise.ts";
import { REDACTION_VERSION } from "./validation.ts";

/** One run of characters to paint over, on one line: UTF-16 units of `lines[line]`, as Swift's NSRange and Kotlin's
 *  String indices count them. `label` is the placeholder (or a card's mask). A value that crosses a line break is one
 *  run per line: the first is drawn with its label, the rest are filled. */
export type PlanSpan = { line: number; start: number; end: number; kind: PiiKind; label: string; draw: "label" | "fill" };
export interface Plan { version: typeof REDACTION_VERSION; spans: PlanSpan[]; digest: string }

/** How a device draws a version 1 plan, the same on both platforms (docs/gdpr/IMAGE_REDACTION.md, "Drawing"). The
 *  server draws nothing; this is the protocol's one copy, written into the shared test vectors too. */
export const RENDER = {
  version: REDACTION_VERSION,
  /** The opaque fill over each run's box, and the label's colour. */
  fill: "#000000",
  ink: "#FFFFFF",
  /** The box grows by this share of its height on every side, at least `minPaddingPx`, clipped to the photo. */
  padding: 0.15,
  minPaddingPx: 2,
  /** The label: the system's monospaced bold font, one line, centred, along the text's direction. Its size (in photo
   *  pixels) is `labelHeight` times the padded box's height, smaller if it must fit the box's width less `labelInset`
   *  of it on each side; below `minLabelPx` the run is filled with no label. */
  font: "monospace-bold",
  labelHeight: 0.6,
  labelInset: 0.04,
  minLabelPx: 9,
} as const;

const BLANK = /\s/u;

/** A digest of the placeholdered text (no personal value is in it): what the scan checks before it trusts the labels on
 *  the photo. 128 bits of SHA-256, hex. */
async function digestOf(placeholdered: string): Promise<string> {
  const bytes = new TextEncoder().encode(`clearlist-redact-v${REDACTION_VERSION}\n${placeholdered}`);
  const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  return [...hash.slice(0, 16)].map(b => b.toString(16).padStart(2, "0")).join("");
}

/** The digest the scan of [ocrText] (as validated: trimmed) expects; [ctx] names the caller as the plan did. */
export async function redactionDigest(ocrText: string, ctx: PiiContext = {}): Promise<string> {
  return await digestOf(placeholders(ocrText, ctx).text);
}

/** The plan for [lines] (in reading order). The text is the lines joined by line feeds and trimmed, exactly the
 *  `ocrText` the scan validates, so detection sees neighbouring lines and the numbering matches the scan's. */
export async function redactPlan(lines: readonly string[], ctx: PiiContext = {}): Promise<Plan> {
  const joined = lines.join("\n");
  const lead = joined.length - joined.trimStart().length;
  const placed = placeholders(joined.trim(), ctx);
  const starts: number[] = [];
  let at = 0;
  for (const line of lines) { starts.push(at); at += line.length + 1; }
  const lineOf = (i: number) => {
    let lo = 0, hi = starts.length - 1;
    while (lo < hi) { const mid = (lo + hi + 1) >> 1; if (starts[mid] <= i) lo = mid; else hi = mid - 1; }
    return lo;
  };
  const spans: PlanSpan[] = [];
  for (const s of placed.spans) {
    const from = s.start + lead, to = s.end + lead;
    let first = true;
    for (let n = lineOf(from); n < lines.length && starts[n] < to; n++) {
      const line = lines[n];
      let start = Math.max(from, starts[n]) - starts[n];
      let end = Math.min(to, starts[n] + line.length) - starts[n];
      while (start < end && BLANK.test(line[start])) start++;
      while (end > start && BLANK.test(line[end - 1])) end--;
      if (end <= start) continue;
      spans.push({ line: n, start, end, kind: s.kind, label: s.label, draw: first ? "label" : "fill" });
      first = false;
    }
  }
  return { version: REDACTION_VERSION, spans, digest: await digestOf(placed.text) };
}

/** A soft abuse limit on plans: [limit] per account in any [windowMs], counted in this isolate's memory only (an
 *  account id and times, for one window; never stored or logged). Isolates are many and short-lived, so it stops a
 *  runaway loop, not a determined caller; a plan is a bounded computation with no model call either way. */
export class PlanLimiter {
  #hits = new Map<string, number[]>();
  readonly limit: number;
  readonly windowMs: number;
  readonly clock: () => number;
  readonly maxAccounts: number;
  constructor(limit = 30, windowMs = 60_000, clock: () => number = Date.now, maxAccounts = 10_000) {
    this.limit = limit;
    this.windowMs = windowMs;
    this.clock = clock;
    this.maxAccounts = maxAccounts;
  }

  /** Null when [account] may plan now (and counts it); else the whole seconds until it may. */
  take(account: string): number | null {
    const now = this.clock();
    const recent = (this.#hits.get(account) ?? []).filter(t => now - t < this.windowMs);
    this.#hits.delete(account);
    if (recent.length >= this.limit) {
      this.#hits.set(account, recent);
      return Math.max(1, Math.ceil((recent[0] + this.windowMs - now) / 1000));
    }
    recent.push(now);
    this.#hits.set(account, recent);
    // The least recently seen account goes first when the map is full.
    if (this.#hits.size > this.maxAccounts) this.#hits.delete(this.#hits.keys().next().value!);
    return null;
  }

  get size(): number { return this.#hits.size; }
}
