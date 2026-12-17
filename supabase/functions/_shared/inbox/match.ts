// Server-side matching for the Smart Inbox (docs/universal-inbox/PLAN.md §0 decision 5, §7, §8; ACCEPTANCE §3.27-3.28).
// The server matches only what it can see: the user's other imports and the shared trips the user can access (the caller
// loads them and passes them in). Personal targets (which personal trip, which list) are resolved on the device, so
// nothing here reads personal history. Evidence ranks, strongest first: exact ids (a booking reference, a canonical
// URL), then dates plus place, then merchant plus total plus date. The model's own confidence never enters: facts come
// from the validated draft, a field without verified evidence is demoted, and a conflict abstains. The reasons are
// stored (`matchRecord`) without the values they matched on. Pure: no network, no database, no logs.

import type { BookingKind, DomainDraft, EvidenceMap, SliceDomain } from "./adapter.ts";
import { norm } from "./prompts.ts";

/** What can be compared, taken from a validated draft or from a visible trip's plans. */
export type Facts = {
  domain: SliceDomain;
  /** Booking references and order numbers, upper-case alphanumerics only. */
  references: string[];
  /** True when every reference rests on verified evidence (a printed quote found in the source). */
  referencesVerified: boolean;
  /** Flight and train numbers, upper-case alphanumerics only. */
  numbers: string[];
  kinds: BookingKind[];
  /** The span of dates, YYYY-MM-DD. */
  start: string | null;
  end: string | null;
  /** Place words, lower-case, at least four letters, without generic words. */
  places: string[];
  merchant: string | null;
  currency: string | null;
  totalMinor: number | null;
  purchasedOn: string | null;
  /** A canonical URL (link and recipe). */
  url: string | null;
};

export type Candidate = {
  ref: { kind: "import" | "shared_trip"; id: string };
  label?: string;
  facts: Facts;
  /** The trip id the candidate import's own action creates (`new_ids.trip`): a related booking reuses it. */
  tripId?: string | null;
};

export type Signal = "reference" | "unverified_reference" | "number" | "dates" | "place" | "merchant" | "total" | "currency" | "purchase_date" | "url";
export type Reason = { signal: Signal; weight: number };
export type ConflictCode = "date_mismatch" | "kind_mismatch" | "currency_mismatch" | "different_reference";
export type Tier = "exact" | "corroborated" | "weak";
export type Scored = { ref: Candidate["ref"]; label?: string; tripId: string | null; score: number; tier: Tier; reasons: Reason[]; conflicts: ConflictCode[] };

export type MatchOutcome = "none" | "one" | "several" | "abstain";
export type MatchResult = {
  outcome: MatchOutcome;
  /** The candidates that count (tier exact or corroborated), best first; the match when outcome is `one` or `abstain`. */
  matches: Scored[];
  /** Candidates that scored but were ruled out, and why (kept so a reviewer sees both). */
  excluded: Scored[];
  conflicts: ConflictCode[];
};

/** Weights. Exact ids outrank everything that is not an id: no sum of the others reaches a reference. */
export const WEIGHTS = {
  reference: 100, url: 100, unverified_reference: 30, number: 30, dates: 20, place: 20, merchant: 20, total: 20, purchase_date: 20, currency: 5,
} as const;
/** A close second is not a winner: candidates within this many points of the best are "several". */
const MARGIN = 20;

// ---------------------------------------------------------------- facts

const GENERIC = new Set(["airport", "terminal", "hotel", "street", "road", "station", "international", "north", "south", "east", "west", "central", "grand", "resort", "centre", "center", "avenue", "city", "railway", "train", "flight", "with", "and", "the", "from"]);
const idOf = (s: string) => s.toUpperCase().replace(/[^A-Z0-9]/g, "");

export function placeWords(...places: (string | null | undefined)[]): string[] {
  const words = new Set<string>();
  for (const p of places) for (const w of norm(p ?? "").split(/[^\p{L}]+/u)) if (w.length >= 4 && !GENERIC.has(w)) words.add(w);
  return [...words];
}

const merchantKey = (m: string | null) => { const k = norm(m ?? "").replace(/[^\p{L}\p{N}]+/gu, ""); return k || null; };

/** A URL reduced to host and path: no scheme, "www.", query, fragment or trailing slash, so one page is one URL. */
export function canonicalUrl(raw: string | null | undefined): string | null {
  if (!raw) return null;
  try {
    const u = new URL(raw);
    if (u.protocol !== "http:" && u.protocol !== "https:") return null;
    return `${u.hostname.toLowerCase().replace(/^www\./, "")}${u.pathname.replace(/\/+$/, "")}`;
  } catch { return null; }
}

const empty = (domain: SliceDomain): Facts => ({
  domain, references: [], referencesVerified: true, numbers: [], kinds: [], start: null, end: null, places: [], merchant: null,
  currency: null, totalMinor: null, purchasedOn: null, url: null,
});

/** Facts from a validated draft. `evidence` is the extraction's evidence map: a reference whose quote isn't verified
 *  (an image, a PDF without text) is kept but demoted. `url` is the shared link. */
export function factsOf(domain: SliceDomain, draft: DomainDraft, evidence: EvidenceMap = {}, url: string | null = null): Facts {
  const f = empty(domain);
  f.url = canonicalUrl(url);
  if (domain === "booking" && "bookings" in draft) {
    const days: string[] = [];
    draft.bookings.forEach((b, i) => {
      if (b.reference) {
        f.references.push(idOf(b.reference));
        if (evidence[`bookings[${i}].reference`]?.verified !== true) f.referencesVerified = false;
      }
      if (b.number) f.numbers.push(idOf(b.number));
      f.kinds.push(b.kind);
      for (const d of [b.start?.date, b.end?.date]) if (d) days.push(d);
      f.places = [...new Set([...f.places, ...placeWords(b.start?.place, b.end?.place, b.title)])];
    });
    days.sort();
    f.start = days[0] ?? null;
    f.end = days[days.length - 1] ?? null;
    f.references = [...new Set(f.references.filter((r) => r.length >= 5))];
  } else if (domain === "receipt" && "merchant" in draft) {
    f.merchant = merchantKey(draft.merchant);
    f.currency = draft.currency;
    f.totalMinor = draft.total_minor;
    f.purchasedOn = draft.purchased_on;
  }
  return f;
}

/** Facts for a visible shared trip, from its plans. */
export function tripFacts(plans: { reference?: string | null; number?: string | null; kind?: BookingKind; start?: string | null; end?: string | null; place?: string | null; title?: string | null }[], destination?: string | null): Facts {
  const f = empty("booking");
  const days: string[] = [];
  for (const p of plans) {
    if (p.reference && idOf(p.reference).length >= 5) f.references.push(idOf(p.reference));
    if (p.number) f.numbers.push(idOf(p.number));
    if (p.kind) f.kinds.push(p.kind);
    for (const d of [p.start, p.end]) if (d) days.push(d.slice(0, 10));
    f.places = [...new Set([...f.places, ...placeWords(p.place, p.title)])];
  }
  f.places = [...new Set([...f.places, ...placeWords(destination)])];
  days.sort();
  f.start = days[0] ?? null;
  f.end = days[days.length - 1] ?? null;
  f.references = [...new Set(f.references)];
  return f;
}

// ---------------------------------------------------------------- scoring

const shares = <T>(a: T[], b: T[]) => a.some((x) => b.includes(x));
/** Days between two YYYY-MM-DD (b minus a). */
const gap = (a: string, b: string) => (Date.parse(`${b}T00:00:00Z`) - Date.parse(`${a}T00:00:00Z`)) / 86_400_000;

type Overlap = "overlap" | "disjoint" | "unknown";
function overlap(a: Facts, b: Facts): Overlap {
  if (!a.start || !b.start) return "unknown";
  const aEnd = a.end ?? a.start, bEnd = b.end ?? b.start;
  // Allow a day either side: a late arrival, a check-out the morning after.
  return gap(a.start, bEnd) >= -1 && gap(b.start, aEnd) >= -1 ? "overlap" : "disjoint";
}

function scoreOne(subject: Facts, c: Candidate): Scored {
  const cand = c.facts;
  const reasons: Reason[] = [];
  const conflicts: ConflictCode[] = [];
  const add = (signal: Signal, weight = WEIGHTS[signal as keyof typeof WEIGHTS]) => reasons.push({ signal, weight });
  let exact = false;

  if (subject.domain !== cand.domain) return { ref: c.ref, label: c.label, tripId: c.tripId ?? null, score: 0, tier: "weak", reasons, conflicts };

  if (subject.url && subject.url === cand.url) { add("url"); exact = true; }
  const sameRef = shares(subject.references, cand.references);
  if (sameRef) {
    if (subject.referencesVerified && cand.referencesVerified) { add("reference"); exact = true; } else add("unverified_reference");
  } else if (subject.references.length > 0 && cand.references.length > 0 && c.ref.kind === "import" && subject.kinds.join() === cand.kinds.join()) {
    conflicts.push("different_reference"); // the same kind of booking under another reference is another booking
  }
  if (shares(subject.numbers, cand.numbers)) add("number");
  const span = overlap(subject, cand);
  if (span === "overlap") add("dates");
  if (shares(subject.places, cand.places)) add("place");

  if (subject.domain === "receipt") {
    if (subject.merchant && subject.merchant === cand.merchant) add("merchant");
    if (subject.purchasedOn && subject.purchasedOn === cand.purchasedOn) add("purchase_date");
    if (subject.totalMinor !== null && subject.totalMinor === cand.totalMinor) add("total");
    if (subject.currency && subject.currency === cand.currency) add("currency");
    else if (subject.currency && cand.currency && subject.totalMinor === cand.totalMinor) conflicts.push("currency_mismatch");
  }

  // A conflict only counts against a candidate the evidence otherwise points to.
  if (sameRef && exact) {
    if (span === "disjoint") conflicts.push("date_mismatch");
    if (subject.kinds.length === 1 && cand.kinds.length === 1 && subject.kinds[0] !== cand.kinds[0]) conflicts.push("kind_mismatch");
  }

  const has = (s: Signal) => reasons.some((r) => r.signal === s);
  const score = reasons.reduce((n, r) => n + r.weight, 0);
  let tier: Tier = "weak";
  if (exact) tier = "exact";
  else if (subject.domain === "booking" && has("dates") && (has("place") || has("number"))) tier = "corroborated";
  else if (subject.domain === "receipt" && has("merchant") && has("purchase_date") && has("total")) tier = "corroborated";
  return { ref: c.ref, label: c.label, tripId: c.tripId ?? null, score, tier, reasons, conflicts: [...new Set(conflicts)] };
}

/**
 * Match a draft's facts against the candidates the server can see. An exact id beats any amount of date and place
 * evidence; a candidate under a different reference is another booking and is excluded; one match that conflicts is an
 * abstention; two or more that can't be told apart are a question.
 */
export function matchFacts(subject: Facts, candidates: Candidate[]): MatchResult {
  const scored = candidates.map((c) => scoreOne(subject, c)).sort((a, b) => b.score - a.score);
  const excluded: Scored[] = scored.filter((s) => s.tier === "weak" || (s.tier !== "exact" && s.conflicts.includes("different_reference")));
  let pool = scored.filter((s) => !excluded.includes(s));
  const exact = pool.filter((s) => s.tier === "exact");
  if (exact.length > 0) { excluded.push(...pool.filter((s) => s.tier !== "exact")); pool = exact; }
  if (pool.length === 0) return { outcome: "none", matches: [], excluded, conflicts: [] };
  const best = pool[0];
  // Two candidates under the same exact id can't be told apart by what else they share: ask.
  const close = best.tier === "exact" ? pool : pool.filter((s) => best.score - s.score < MARGIN);
  if (close.length > 1) return { outcome: "several", matches: pool, excluded, conflicts: [...new Set(pool.flatMap((s) => s.conflicts))] };
  const conflicts = best.conflicts.filter((c) => c !== "different_reference");
  for (const rest of pool.slice(1)) excluded.push(rest);
  return { outcome: conflicts.length > 0 ? "abstain" : "one", matches: [best], excluded, conflicts };
}

/** `matchFacts` for a draft. */
export function matchDraft(domain: SliceDomain, draft: DomainDraft, evidence: EvidenceMap, url: string | null, candidates: Candidate[]): MatchResult {
  return matchFacts(factsOf(domain, draft, evidence, url), candidates);
}

// ---------------------------------------------------------------- stored form and the question

export type MatchRecord = {
  v: 1; outcome: MatchOutcome; conflicts: ConflictCode[];
  candidates: { kind: "import" | "shared_trip"; id: string; score: number; tier: Tier; reasons: Reason[]; conflicts: ConflictCode[]; matched: boolean }[];
  /** The trip id an earlier related import's action creates, when the one match is an import that has one. */
  reuse_trip_id: string | null;
};

/** What `inbox_actions.match` stores: each candidate's score and the reasons by signal and weight, never the values. */
export function matchRecord(result: MatchResult): MatchRecord {
  const row = (s: Scored, matched: boolean) => ({ kind: s.ref.kind, id: s.ref.id, score: s.score, tier: s.tier, reasons: s.reasons, conflicts: s.conflicts, matched });
  const best = result.outcome === "one" ? result.matches[0] : null;
  return {
    v: 1, outcome: result.outcome, conflicts: result.conflicts,
    candidates: [...result.matches.map((s) => row(s, true)), ...result.excluded.map((s) => row(s, false))].slice(0, 20),
    reuse_trip_id: best?.ref.kind === "import" ? best.tripId : null,
  };
}

export type Question = {
  kind: "which_trip"; prompt: string; options: { kind: "import" | "shared_trip"; id: string; label: string | null }[]; allow_new: boolean;
};
const MAX_OPTIONS = 5;

/** The one focused question for several matches, or null for any other outcome. */
export function questionFor(result: MatchResult): Question | null {
  if (result.outcome !== "several") return null;
  return {
    kind: "which_trip", prompt: "Which trip does this belong to?", allow_new: true,
    options: result.matches.slice(0, MAX_OPTIONS).map((s) => ({ kind: s.ref.kind, id: s.ref.id, label: s.label ?? null })),
  };
}
