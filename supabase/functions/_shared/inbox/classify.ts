// The Smart Inbox classifier: which slice domain an item belongs to, and whether it is sensitive
// (docs/universal-inbox/PLAN.md §7 "Unknown or sensitive", §8; ACCEPTANCE §3.38). Rules run first and locally on the
// whole text; the model is asked only when they can't decide, and then sees a minimal excerpt (prompts.ts
// `minimalText`). A sensitive item (health, identity, bank, legal) always goes to review and no model reads it after
// the classifier; unknown content goes to review. Lines that read as injected instructions never steer the domain
// rules, but the sensitive scan reads everything, so no text can talk its way out of it. Pure TypeScript: no logs.

import {
  BOOKING_KINDS, type BookingKind, EXTRACT_DOMAINS, type ExtractionInput, type InboxDomain, SENSITIVE_CLASSES, type SensitiveClass,
} from "./adapter.ts";
import { norm, type PreparedSource, suspectLine } from "./prompts.ts";
import { parseReply } from "./schemas.ts";

export type Classification = {
  domain: InboxDomain;
  bookingKind: BookingKind | null;
  sensitive: SensitiveClass | null;
  by: "rules" | "model";
  /** What decided it: matched rule words, or the model's quote (checked against its excerpt). */
  evidence: string[];
};

// ---------------------------------------------------------------- sensitive classes

type Rule = { re: RegExp; weight: number };
// Strong patterns (2) are identifiers or document titles; weak ones (1) need company. A class needs a score of 2.
const SENSITIVE_RULES: Record<SensitiveClass, Rule[]> = {
  health: [
    { re: /\bnhs (?:number|no\.?)\b/u, weight: 2 }, { re: /\b(?:medical|health) records?\b/u, weight: 2 },
    { re: /\b(?:diagnos(?:is|ed)|prescription|prescribed|test results?|blood tests?|discharge summary)\b/u, weight: 2 },
    { re: /\b(?:patient|clinic|consultant|dosage|medication|symptoms|gp surgery|hospital number)\b/u, weight: 1 },
    // G-D1: an Article 9 placeholder (an allergy, a medication) still counts as a weak sign of a health document.
    { re: /⟦health_\d{1,4}⟧/u, weight: 1 },
  ],
  identity: [
    { re: /(?:^|\s)p<[a-z]{3}[a-z<]{5,}/u, weight: 2 }, // a passport's machine-readable zone
    { re: /\bpassport (?:number|no\.?)\s*:?\s*(?=[a-z]*\d)[a-z0-9]{6,9}\b/u, weight: 2 },
    { re: /\b(?:national insurance number|social security number|driving licen[cs]e number|tax (?:reference|identification) number|biometric residence)\b/u, weight: 2 },
    { re: /\b[a-ceghj-pr-tw-z]{2} ?\d{2} ?\d{2} ?\d{2} ?[a-d]\b/u, weight: 1 }, // a UK National Insurance number's shape
    { re: /\b(?:date of birth|place of birth|nationality)\b/u, weight: 1 },
  ],
  bank: [
    { re: /\b(?:bank statement|statement period|opening balance|closing balance)\b/u, weight: 2 },
    { re: /\b(?:iban|bic|swift)\s*:?\s*[a-z]{2}\d{2}[a-z0-9 ]{10,30}/u, weight: 2 },
    { re: /\bsort code\s*:?\s*\d{2}(?: ?- ?\d{2}){2}\b/u, weight: 2 },
    { re: /\b(?:account number|overdraft|direct debits?|standing orders?)\b/u, weight: 1 },
  ],
  legal: [
    { re: /\b(?:without prejudice|power of attorney|county court|high court|claim form|witness statement|statutory declaration)\b/u, weight: 2 },
    { re: /\b(?:claimant|defendant|solicitors?|tribunal|summons|case number|hereby|tenancy agreement)\b/u, weight: 1 },
  ],
};

function scores(text: string): Record<SensitiveClass, number> | null {
  const t = norm(text);
  if (!t) return null;
  return Object.fromEntries(SENSITIVE_CLASSES.map((cls) => [cls, SENSITIVE_RULES[cls].reduce((s, r) => s + (r.re.test(t) ? r.weight : 0), 0)])) as Record<SensitiveClass, number>;
}

const best = (score: Partial<Record<SensitiveClass, number>>): SensitiveClass | null => {
  let out: SensitiveClass | null = null, top = 1;
  for (const cls of SENSITIVE_CLASSES) if ((score[cls] ?? 0) > top) { out = cls; top = score[cls]!; }
  return out;
};

/** The sensitive class the whole text shows, or null. Reads every line, suspect ones too. */
export function scanSensitive(text: string): SensitiveClass | null {
  const score = scores(text);
  return score ? best(score) : null;
}

/**
 * The sensitive gate once personal values are placeholders (G-D1, AI-07). Identity and legal describe what the document
 * is, so they are read from the original as before. Bank and health are read from what the model would see: a payee's
 * IBAN or sort code, now a placeholder, no longer makes an invoice a bank document, and one medication on a shopping
 * list, now ⟦HEALTH_1⟧, no longer makes it a health record. The words that make a document one (a statement's balances,
 * "NHS number", "diagnosis", "patient") are never placeholders, so a statement, a prescription receipt or a letter
 * from a clinic is still stopped; an Article 9 placeholder still counts as a weak health sign.
 */
export function sensitiveGate(original: string, placeheld: string): SensitiveClass | null {
  const before = scores(original);
  if (!before) return null;
  const after = scores(placeheld) ?? { health: 0, identity: 0, bank: 0, legal: 0 };
  return best({ identity: before.identity, legal: before.legal, bank: after.bank, health: after.health });
}

// ---------------------------------------------------------------- domains

const WORDS: Record<BookingKind | "receipt" | "recipe" | "invoice", RegExp[]> = {
  flight: [/\bflights?\b/, /\bboarding\b/, /\bdeparture\b/, /\barrival\b/, /\bgate\b/, /\bterminal\b/, /\bpnr\b/, /\bairlines?\b/, /\bbaggage\b/, /\be-?ticket\b/],
  hotel: [/\bhotel\b/, /\bcheck-?in\b/, /\bcheck-?out\b/, /\brooms?\b/, /\bnights?\b/, /\bguests?\b/, /\bstay\b/, /\breservation\b/],
  train: [/\btrains?\b/, /\bcoach\b/, /\bplatform\b/, /\brail(?:way|card)?\b/, /\bcarriage\b/, /\bstation\b/, /\bdeparts\b/],
  event: [/\btickets?\b/, /\bdoors open\b/, /\bvenue\b/, /\badmit\b/, /\bconcert\b/, /\bperformance\b/, /\bevent\b/, /\bshow\b/],
  receipt: [/\btotal\b/, /\bsubtotal\b/, /\bvat\b/, /\bchange due\b/, /\bcontactless\b/, /\breceipt\b/, /\bbalance due\b/, /\bcashier\b/, /\btill\b/, /\bcard payment\b/, /\bqty\b/],
  recipe: [/\bingredients\b/, /\bmethod\b/, /\bserves\b/, /\bpreheat\b/, /\btbsp\b/, /\btsp\b/, /\btablespoons?\b/, /\bteaspoons?\b/, /\bstir\b/, /\bwhisk\b/, /\brecipe\b/, /\boven\b/],
  // S2-09. Words a shop receipt doesn't print; shopping lists have no vocabulary of their own (their adapter splits lines).
  invoice: [/\binvoice\b/, /\bamount due\b/, /\bdue date\b/, /\bpayment terms\b/, /\bbill to\b/, /\bremittance\b/, /\boverdue\b/],
};

/** How the rules read the domain: decided when one domain has at least 3 distinct words and twice the runner-up.
 *  [gate] is the sensitive class the router's gate already settled (`sensitiveGate`); by default the scan runs here. */
export function classifyByRules(input: ExtractionInput, source: PreparedSource, gate?: SensitiveClass | null): Classification | null {
  const sensitive = gate === undefined ? scanSensitive(source.text) : gate;
  // A shared link with no page text is a link: PLAN §7 reads it without a model.
  if (input.kind === "url" && !source.hasText) return { domain: "link", bookingKind: null, sensitive, by: "rules", evidence: ["url"] };
  const text = norm(source.text.split("\n").filter((l) => !suspectLine(l)).join("\n"));
  if (!text) return null;
  const hits = (res: RegExp[]) => res.filter((re) => re.test(text)).map((re) => re.source);
  const kinds = BOOKING_KINDS.map((k) => ({ k, words: hits(WORDS[k]) })).sort((a, b) => b.words.length - a.words.length);
  const scores: { domain: InboxDomain; words: string[] }[] = [
    { domain: "booking" as const, words: [...new Set(kinds.flatMap((k) => k.words))] },
    { domain: "receipt" as const, words: hits(WORDS.receipt) },
    { domain: "recipe" as const, words: hits(WORDS.recipe) },
    { domain: "invoice" as const, words: hits(WORDS.invoice) },
  ].sort((a, b) => b.words.length - a.words.length);
  const [top, next] = scores;
  if (top.words.length < 3 || top.words.length < 2 * next.words.length) return null;
  const bookingKind = top.domain === "booking" && kinds[0].words.length > (kinds[1]?.words.length ?? 0) ? kinds[0].k : null;
  return { domain: top.domain, bookingKind, sensitive, by: "rules", evidence: top.words };
}

/**
 * The rules' best guess when they can't settle a domain (S2-09): the one domain with more of its words than any other, if
 * it has at least one. The router then classifies and extracts in one call, with that domain's prompt only, and the
 * model confirms the domain or names another. With no guess (no domain word, or a tie) the model first classifies a
 * minimal excerpt, so little is sent for what is most likely unknown.
 */
export function ruleGuess(source: PreparedSource): "booking" | "receipt" | "recipe" | "invoice" | null {
  const text = norm(source.text.split("\n").filter((l) => !suspectLine(l)).join("\n"));
  if (!text) return null;
  const hits = (res: RegExp[]) => res.filter((re) => re.test(text)).length;
  const scores = [
    { domain: "booking" as const, n: BOOKING_KINDS.reduce((n, k) => n + hits(WORDS[k]), 0) },
    { domain: "receipt" as const, n: hits(WORDS.receipt) }, { domain: "recipe" as const, n: hits(WORDS.recipe) },
    { domain: "invoice" as const, n: hits(WORDS.invoice) },
  ].sort((a, b) => b.n - a.n);
  return scores[0].n >= 1 && scores[0].n > scores[1].n ? scores[0].domain : null;
}

/**
 * The model's classification, validated. A reply that doesn't conform, or a domain whose quote isn't in the excerpt
 * the model saw, is unknown (review). Any sensitive class the model names is kept: it only ever sends an item to
 * review. `excerpt` is null when the model saw an image or a PDF instead of text.
 */
export function readClassification(text: unknown, excerpt: string | null): Classification {
  const unknown: Classification = { domain: "unknown", bookingKind: null, sensitive: null, by: "model", evidence: [] };
  const parsed = parseReply("classify", text);
  if (!parsed.ok) return unknown;
  const r = parsed.raw as { domain: string; booking_kind: string; sensitive: string; evidence: string };
  const sensitive = (SENSITIVE_CLASSES as readonly string[]).includes(r.sensitive) ? r.sensitive as SensitiveClass : null;
  const domain = (EXTRACT_DOMAINS as readonly string[]).includes(r.domain) ? r.domain as InboxDomain : "unknown";
  const quote = norm(r.evidence);
  const evidenced = excerpt === null || (quote.length >= 3 && quote.split(" ").length <= 12 && norm(excerpt).includes(quote));
  if (domain === "unknown" || !evidenced) return { ...unknown, sensitive };
  const bookingKind = domain === "booking" && (BOOKING_KINDS as readonly string[]).includes(r.booking_kind) ? r.booking_kind as BookingKind : null;
  return { domain, bookingKind, sensitive, by: "model", evidence: excerpt === null ? [] : [quote] };
}
