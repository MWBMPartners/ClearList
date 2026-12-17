// Learned rules for the Smart Inbox (docs/universal-inbox/BRIEF.md §4 "Learning", PLAN.md §8, batch S2-01;
// ACCEPTANCE §4.11-§4.14). The engine the policy step (S2-02) calls, and the twin of the SQL in
// 20261218110000_inbox_rules.sql, which records the evidence, learns the rules and explains them with the same
// thresholds and the same words (supabase/tests/inbox-rules.test.mjs checks that they agree).
//
// - Evidence is only ever the user's own decision on one of their actions: confirming or correcting a proposal files
//   it, dismissing it dismisses it, undoing a filed one counts against. It supports a target only when the user
//   approved the values it is keyed by, or they are facts of a deterministic reading: an unconfirmed model inference
//   is never a preference. A dismissal of a model's reading and every undo only count against a rule.
// - A scope (a receipt's merchant, or the host of the item's URL) gets a learned rule after `suggestAt` consistent
//   choices in a row; it acts by itself only after `min_evidence` (by default `activateAt`) and only while automation
//   is on (the user's auto_file opt-in and the operator's flag). Otherwise it is only a suggestion.
// - Any choice against a rule pauses it (conflict). A learned rule re-learns from a new run of `suggestAt` consistent
//   choices; an explicit rule never changes by itself. Evidence counts for `windowDays`; a learned rule expires when
//   fewer than `suggestAt` supporting choices are left in that window, an explicit one `windowDays` after it was
//   stated or last chosen again. Resetting forgets a rule and its evidence.
// - Precedence: an active explicit rule, then an active (verified) learned rule, then the policy's own contextual
//   inference. Rules at one level that disagree abstain to review. Everything is per user: nothing is trained across
//   accounts, and nothing here reads another account's rows.
// Pure: no network, no database, no logs.

export const RULE_LIMITS = {
  /** Consistent choices in a row before a scope's rule is suggested (PLAN §8: at least 3). */
  suggestAt: 3,
  /** Supporting choices before a learned rule may act by itself (each rule's `min_evidence`; this is the default). */
  activateAt: 5,
  /** Evidence counts for this long; rules expire on it (see above). */
  windowDays: 180,
  /** Rules turned off, and explicit rules after they expire, are kept this long, then the sweep deletes them. */
  retainDays: 365,
} as const;

const DAY_MS = 86_400_000;
const WINDOW_MS = RULE_LIMITS.windowDays * DAY_MS;

export const RULE_DOMAINS = ["booking", "receipt", "recipe", "link"] as const;
export type RuleDomain = (typeof RULE_DOMAINS)[number];
/** What a rule matches on, most specific first. */
export const RULE_SIGNALS = ["merchant", "host"] as const;
export type RuleSignal = (typeof RULE_SIGNALS)[number];
export type RuleOutcome = "file" | "dismiss";
/** An undo is evidence too, but only ever against a rule. */
export type EvidenceOutcome = RuleOutcome | "undo";
/** The payload fields a filing decision teaches (a link's list); nothing else is learnable. */
export type RuleFields = { list_hint?: string };
export type RuleOrigin = "explicit" | "learned";
/** The user's decision an evidence row records (inbox_decide confirm, correct or dismiss; inbox_undo). */
export type EvidenceKind = "confirmed" | "corrected" | "dismissed" | "undone";
export type RuleState = "active" | "suggested" | "conflict" | "expired" | "disabled";

/** Fields a rule of each domain may set. */
export const LEARNABLE_FIELDS: Readonly<Record<RuleDomain, readonly (keyof RuleFields)[]>> = {
  booking: [], receipt: [], recipe: [], link: ["list_hint"],
};
const DOMAIN_OF_KIND: Readonly<Record<string, RuleDomain>> = {
  "trip.add_plans": "booking", "receipt.create": "receipt", "recipe.create": "recipe", "list.add_link": "link",
};

/** One thing an item can be matched by. `key` is normalised; `label` is how the app names it. */
export type Scope = { domain: RuleDomain; signal: RuleSignal; key: string; label: string };

/** One evidence row (inbox_rule_evidence). */
export type Evidence = {
  id: number;
  kind: EvidenceKind;
  domain: RuleDomain;
  signal: RuleSignal;
  value_key: string;
  label: string;
  outcome: EvidenceOutcome;
  fields: RuleFields;
  supports: boolean;
  decided_at: string;
};

/** A rule as inbox_rules_for / inbox_rules return it (inbox_rules plus the read-time state and explanation). */
export type Rule = {
  id: string;
  origin: RuleOrigin;
  domain: RuleDomain;
  signal: RuleSignal;
  value_key: string;
  label: string;
  outcome: RuleOutcome;
  fields: RuleFields;
  min_evidence: number;
  /** Supporting choices counted (in the window, since the rule counts from). */
  support: number;
  /** Counted choices with another target: any pauses the rule. */
  against: number;
  conflict_since: string | null;
  last_evidence_at: string | null;
  expires_at: string | null;
  disabled_at: string | null;
  last_used_at?: string | null;
  created_at?: string;
  updated_at?: string;
  version?: number;
  /** As the server computed them at read time; the engine recomputes both. */
  state?: RuleState;
  explanation?: string;
};

/** What learning reads of a rule besides its target: where it counts from, and whether the user owns it. */
export type LearningRule = Pick<Rule, "origin" | "outcome" | "fields" | "disabled_at"> & { counted_from: string };

export type RuleContext = {
  /** The user's auto_file opt-in AND the operator's auto_file flag (PLAN §8). */
  automation: boolean;
  now: Date | string | number;
};

// ---------------------------------------------------------------- keys and scopes

const CONTROLS = /[\u0001-\u001f\u007f-\u009f]/g;
const HAS_CONTROL = /[\u0001-\u001f\u007f-\u009f]/;
const HOST_NAME = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$/;
const chars = (s: string) => [...s];
const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);
const str = (v: unknown): string | null => typeof v === "string" ? v : null;

/** The host a rule keys an http(s) URL by: ASCII letters lower-cased, no trailing dot, no leading "www."; null
 *  unless it is a plain ASCII host name. The same regular expressions as `clearlist_inbox_rule_host`. */
export function hostKey(url: unknown): string | null {
  if (typeof url !== "string") return null;
  const m = /^[hH][tT][tT][pP][sS]?:\/\/(?:[^/?#@]*@)?([^/?#:]*)/.exec(url);
  if (!m) return null;
  const host = m[1].replace(/[A-Z]/g, (c) => c.toLowerCase()).replace(/\.$/, "").replace(/^www\./, "");
  return host.length <= 253 && HOST_NAME.test(host) ? host : null;
}

/** A merchant's key: NFKC, lower case, letters and digits only, at most 100 characters; null under 2. */
export function merchantKey(name: unknown): string | null {
  if (typeof name !== "string") return null;
  const key = chars(name.normalize("NFKC").toLowerCase().replace(/[^\p{L}\p{N}]+/gu, "")).slice(0, 100).join("");
  return chars(key).length >= 2 ? key : null;
}

/** How the app names a scope: control characters removed, spaces trimmed, at most 100 characters; null if empty. */
export function ruleLabel(text: unknown): string | null {
  if (typeof text !== "string") return null;
  const label = chars(text.replace(CONTROLS, "").replace(/^ +| +$/g, "")).slice(0, 100).join("").replace(/ +$/, "");
  return label || null;
}

/** The rule domain of an Actions v1 kind, or null for a kind rules don't cover. */
export function domainOfKind(kind: string): RuleDomain | null {
  return Object.hasOwn(DOMAIN_OF_KIND, kind) ? DOMAIN_OF_KIND[kind] : null;
}

/**
 * The scopes an action can be matched by, most specific first: a receipt's merchant, then the host of the item's URL
 * (a link's `url`; a recipe's `source_url`, else the import's URL; otherwise the import's URL, which is its own URL
 * or the page it was shared from). `clearlist_inbox_rule_scopes` in SQL.
 */
export function scopesOf(kind: string, payload: unknown, importUrl: string | null = null): Scope[] {
  const domain = domainOfKind(kind);
  if (!domain) return [];
  const p = isObject(payload) ? payload : {};
  const out: Scope[] = [];
  if (kind === "receipt.create") {
    const key = merchantKey(p.merchant), label = ruleLabel(p.merchant);
    if (key && label) out.push({ domain, signal: "merchant", key, label });
  }
  const url = kind === "list.add_link" ? str(p.url) : kind === "recipe.create" ? (str(p.source_url) ?? importUrl) : importUrl;
  const host = hostKey(url);
  if (host) out.push({ domain, signal: "host", key: host, label: host });
  return out;
}

/** The learnable fields a filing decision on [payload] sets: a link's list_hint (1 to 200 characters, no control
 *  character), else nothing. `clearlist_inbox_rule_fields` in SQL. */
export function fieldsOf(kind: string, payload: unknown): RuleFields {
  if (kind !== "list.add_link" || !isObject(payload)) return {};
  const hint = payload.list_hint;
  return typeof hint === "string" && chars(hint).length >= 1 && chars(hint).length <= 200 && !HAS_CONTROL.test(hint) ? { list_hint: hint } : {};
}

/** Whether [fields] is a valid target for a rule of [domain] with [outcome] (`clearlist_inbox_rule_fields_ok`). */
export function fieldsAllowed(domain: RuleDomain, outcome: RuleOutcome, fields: unknown): fields is RuleFields {
  if (!isObject(fields)) return false;
  const keys = Object.keys(fields);
  if (keys.length === 0) return true;
  if (outcome !== "file" || !keys.every((k) => (LEARNABLE_FIELDS[domain] as readonly string[]).includes(k))) return false;
  return fieldsOf("list.add_link", fields).list_hint === fields.list_hint;
}

/**
 * What one decision records, per scope (inbox_record_rule_evidence): its outcome, the fields it teaches and whether
 * it may support a target. A confirmation or correction supports (the user approved the values). A dismissal supports
 * only when the item was read deterministically, never when its values are a model's unconfirmed reading. An undo never
 * supports. An action that was never decided by its owner (proposed, or filed by the policy) records nothing at all.
 */
export function evidenceFor(
  kind: EvidenceKind,
  action: { kind: string; payload: unknown },
  item: { importUrl?: string | null; extraction: "det" | "model" | null },
): Pick<Evidence, "kind" | "domain" | "signal" | "value_key" | "label" | "outcome" | "fields" | "supports">[] {
  const outcome: EvidenceOutcome = kind === "dismissed" ? "dismiss" : kind === "undone" ? "undo" : "file";
  const supports = kind === "dismissed" ? item.extraction === "det" : kind !== "undone";
  const fields = outcome === "file" ? fieldsOf(action.kind, action.payload) : {};
  return scopesOf(action.kind, action.payload, item.importUrl ?? null)
    .map((s) => ({ kind, domain: s.domain, signal: s.signal, value_key: s.key, label: s.label, outcome, fields, supports }));
}

// ---------------------------------------------------------------- learning

const ms = (t: Date | string | number) => t instanceof Date ? t.getTime() : typeof t === "number" ? t : Date.parse(t);
const iso = (t: number) => new Date(t).toISOString();
const fieldsKey = (f: RuleFields) => JSON.stringify(Object.keys(f).sort().map((k) => [k, f[k as keyof RuleFields]]));
/** Whether two targets (outcome and fields) are the same. */
export const sameTarget = (a: { outcome: EvidenceOutcome; fields: RuleFields }, b: { outcome: EvidenceOutcome; fields: RuleFields }) =>
  a.outcome === b.outcome && fieldsKey(a.fields) === fieldsKey(b.fields);

/** The evidence a rule counts at [now], newest first: in the window, not after now, not before [countedFrom]. */
function counted(evidence: readonly Evidence[], countedFrom: string | null, now: number): Evidence[] {
  const since = now - WINDOW_MS, from = countedFrom === null ? -Infinity : ms(countedFrom);
  return evidence.filter((e) => { const d = ms(e.decided_at); return d > since && d <= now && d >= from; })
    .sort((a, b) => ms(b.decided_at) - ms(a.decided_at) || b.id - a.id);
}

export type Learned =
  | { change: "none" }
  | { change: "create" | "relearn"; outcome: RuleOutcome; fields: RuleFields; label: string; counted_from: string };

/**
 * What one scope's evidence teaches at [now] (`clearlist_inbox_rule_learn` step 1). The latest run is the newest
 * counted evidence back to the newest one that doesn't support the same target. With no rule, a run of `suggestAt`
 * creates a learned one. A learned rule the user hasn't turned off re-learns from such a run when the run's target
 * differs or something counted before the run went against it. Explicit and turned-off rules never change here.
 */
export function learn(evidence: readonly Evidence[], rule: LearningRule | null, now: Date | string | number): Learned {
  if (rule && (rule.origin === "explicit" || rule.disabled_at !== null)) return { change: "none" };
  const ev = counted(evidence, rule?.counted_from ?? null, ms(now));
  const head = ev[0];
  if (!head || !head.supports || head.outcome === "undo") return { change: "none" };
  let n = 0;
  while (n < ev.length && ev[n].supports && sameTarget(ev[n], head)) n++;
  if (n < RULE_LIMITS.suggestAt) return { change: "none" };
  const start = ev[n - 1].decided_at;
  const run = { outcome: head.outcome, fields: head.fields, label: head.label, counted_from: start };
  if (!rule) return { change: "create", ...run };
  const before = ev.slice(n).filter((e) => ms(e.decided_at) < ms(start));
  return !sameTarget(rule, head) || before.some((e) => !sameTarget(e, rule)) ? { change: "relearn", ...run } : { change: "none" };
}

export type Summary = Pick<Rule, "support" | "against" | "conflict_since" | "last_evidence_at" | "expires_at">;

/**
 * A rule's counts, conflict and expiry from its scope's evidence at [now] (`clearlist_inbox_rule_learn` step 2).
 * Supporting: counted, supports, same target. Against: counted, another target (undos included). A learned rule
 * expires `windowDays` after its `suggestAt`-th most recent supporting choice (none: not before); an explicit one
 * `windowDays` after it was stated or last chosen again.
 */
export function summarise(rule: LearningRule, evidence: readonly Evidence[], now: Date | string | number): Summary {
  const ev = counted(evidence, rule.counted_from, ms(now));
  const support = ev.filter((e) => e.supports && sameTarget(e, rule));
  const against = ev.filter((e) => !sameTarget(e, rule));
  const expires = rule.origin === "explicit"
    ? Math.max(ms(rule.counted_from), support.length ? ms(support[0].decided_at) : -Infinity) + WINDOW_MS
    : support.length >= RULE_LIMITS.suggestAt ? ms(support[RULE_LIMITS.suggestAt - 1].decided_at) + WINDOW_MS : null;
  return {
    support: support.length,
    against: against.length,
    conflict_since: against.length ? iso(Math.min(...against.map((e) => ms(e.decided_at)))) : null,
    last_evidence_at: ev.length ? iso(ms(ev[0].decided_at)) : null,
    expires_at: expires === null ? null : iso(expires),
  };
}

// ---------------------------------------------------------------- state and explanation

/**
 * A rule's state at [ctx.now] (`clearlist_inbox_rule_state`): disabled; expired (no expiry yet, or past it);
 * conflict (any counted choice against it); active (an explicit rule, or a learned one with `min_evidence`
 * supporting choices while automation is on); otherwise suggested. A learned rule never acts without automation.
 */
export function ruleState(rule: Pick<Rule, "origin" | "support" | "against" | "min_evidence" | "expires_at" | "disabled_at">, ctx: RuleContext): RuleState {
  if (rule.disabled_at) return "disabled";
  if (!rule.expires_at || ms(ctx.now) >= ms(rule.expires_at)) return "expired";
  if (rule.against > 0) return "conflict";
  if (rule.origin === "explicit") return "active";
  return rule.support >= rule.min_evidence && ctx.automation ? "active" : "suggested";
}

const MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
/** "18 June 2027", in UTC. */
const day = (t: string) => { const d = new Date(ms(t)); return `${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`; };
const NOUN: Readonly<Record<RuleDomain, string>> = { booking: "bookings", receipt: "receipts", recipe: "recipes", link: "links" };
const subjectOf = (r: Pick<Rule, "domain" | "label">) => `${NOUN[r.domain]} from ${r.label}`;
const actionOf = (r: Pick<Rule, "outcome" | "fields">) =>
  r.outcome === "dismiss" ? "dismiss them" : r.fields.list_hint !== undefined ? `file them in “${r.fields.list_hint}”` : "file them";
const choices = (n: number) => `${n} matching choice${n === 1 ? "" : "s"}`;
const times = (n: number) => n === 1 ? "once" : n === 2 ? "twice" : `${n} times`;
const headOf = (r: Rule) => r.origin === "explicit"
  ? `Your rule for ${subjectOf(r)}: ${actionOf(r)}.`
  : `Learned from ${choices(r.support)} for ${subjectOf(r)}: ${actionOf(r)}.`;

/** A rule's explanation in the app's words (`clearlist_inbox_rule_explain`, word for word): what it does, why, and
 *  until when. Sentence case, British English, curly quotes (docs/HOUSE_STYLE.md). */
export function explainRule(rule: Rule, ctx: RuleContext): string {
  const state = ruleState(rule, ctx);
  let tail: string;
  switch (state) {
    case "disabled": tail = "Turned off: it isn't used or suggested."; break;
    case "expired":
      tail = rule.origin === "learned" ? `Expired: fewer than ${RULE_LIMITS.suggestAt} matching choices in the last ${RULE_LIMITS.windowDays} days.`
        : rule.expires_at ? `Expired on ${day(rule.expires_at)}: confirm it to use it again.` : "Expired: confirm it to use it again.";
      break;
    case "conflict": tail = `Paused: ${rule.against} choice${rule.against === 1 ? "" : "s"} went against it. Edit or reset it to use it again.`; break;
    case "active":
      tail = rule.outcome === "dismiss" ? "Shown as a suggestion: nothing is dismissed for you."
        : ctx.automation ? "Filed without asking while automatic filing is on." : "You still confirm each one while automatic filing is off.";
      break;
    default:
      tail = rule.support < rule.min_evidence
        ? `Only a suggestion until you make this choice ${times(rule.min_evidence - rule.support)} more${ctx.automation ? "" : " and turn on automatic filing"}.`
        : "Only a suggestion while automatic filing is off.";
  }
  const expiry = state === "active" || state === "suggested" ? ` It expires on ${day(rule.expires_at!)} unless you make this choice again.` : "";
  return `${headOf(rule)} ${tail}${expiry}`;
}

// ---------------------------------------------------------------- precedence

export type RuleRef = { id: string; origin: RuleOrigin; signal: RuleSignal; label: string };

export type RuleDecision = {
  /** Who decides the target: an explicit rule, a verified learned rule, or the policy's own contextual inference. */
  source: "explicit" | "learned" | "inference";
  /** The rule applied (null when the inference decides). */
  rule: RuleRef | null;
  /** The applied rule's target; null and {} when the inference decides. */
  outcome: RuleOutcome | null;
  fields: RuleFields;
  /** The rule lets the item be filed without review (policy.ts's own gates still apply). Only a filing rule, and only
   *  while automation is on: a dismissal is never done for the user. */
  automate: boolean;
  /** A matching rule that is not applied (a learned one that is only a suggestion, or a paused one), to show. */
  suggestion: { rule: RuleRef; state: RuleState; outcome: RuleOutcome; fields: RuleFields; explanation: string } | null;
  /** Rules at the deciding level that disagree with each other: none of them is applied. */
  conflict: RuleRef[];
  /** Why the item is handled this way, for the review sheet. */
  explanation: string;
};

const refOf = (r: Rule): RuleRef => ({ id: r.id, origin: r.origin, signal: r.signal, label: r.label });
const AUTO_NOTE = " Filed without asking while automatic filing is on.";

/**
 * Which rule, if any, decides an item with [scopes] (`scopesOf` of the action the policy is about to propose), from
 * the owner's [rules] (`inbox_rules_for`). Precedence: an active explicit rule, then an active learned rule (which
 * needs automation on), then the policy's own contextual inference. Within a level the most specific signal comes
 * first; if two rules there disagree, none is applied (abstain to review, PLAN §8). A matching rule that isn't active
 * is offered as a suggestion only, never applied. Rules of another scope are ignored, so a rule can only ever
 * affect the items of the account whose rows were passed in.
 */
export function decideRules(scopes: readonly Scope[], rules: readonly Rule[], ctx: RuleContext): RuleDecision {
  const specificity = (r: Rule) => RULE_SIGNALS.indexOf(r.signal);
  const matching = rules
    .filter((r) => scopes.some((s) => s.domain === r.domain && s.signal === r.signal && s.key === r.value_key))
    .map((rule) => ({ rule, state: ruleState(rule, ctx) }))
    .sort((a, b) => specificity(a.rule) - specificity(b.rule) || (a.rule.origin === b.rule.origin ? 0 : a.rule.origin === "explicit" ? -1 : 1)
      || (a.rule.id < b.rule.id ? -1 : a.rule.id > b.rule.id ? 1 : 0));
  const none = { rule: null, outcome: null, fields: {}, automate: false, suggestion: null, conflict: [] as RuleRef[] };

  for (const origin of ["explicit", "learned"] as const) {
    const usable = matching.filter((m) => m.rule.origin === origin && m.state === "active").map((m) => m.rule);
    if (usable.length === 0) continue;
    const first = usable[0];
    if (usable.some((r) => !sameTarget(r, first))) {
      const who = origin === "explicit" ? "Your rules" : "Learned rules";
      return { ...none, source: "inference", conflict: usable.map(refOf),
        explanation: `${who} for ${usable.map(subjectOf).join(" and ")} disagree, so this needs you.` };
    }
    const automate = ctx.automation && first.outcome === "file";
    return { ...none, source: origin, rule: refOf(first), outcome: first.outcome, fields: { ...first.fields }, automate,
      explanation: headOf(first) + (automate ? AUTO_NOTE : first.outcome === "dismiss" ? " Nothing is dismissed for you." : " You confirm it.") };
  }

  const shown = matching.find((m) => m.state === "suggested") ?? matching.find((m) => m.state === "conflict") ?? null;
  const base = "No rule applies, so this was proposed from the item itself.";
  if (!shown) return { ...none, source: "inference", explanation: base };
  const explanation = explainRule(shown.rule, ctx);
  return { ...none, source: "inference", explanation: `${base} ${explanation}`,
    suggestion: { rule: refOf(shown.rule), state: shown.state, outcome: shown.rule.outcome, fields: { ...shown.rule.fields }, explanation } };
}

/**
 * The payload the policy proposes once the decision is taken: the applied rule's fields win over what the inference
 * put there (explicit > learned > inference); a suggestion or a conflict changes nothing. Ids and every other field
 * are left as they are.
 */
export function withRuleFields<P extends Record<string, unknown>>(kind: string, payload: P, decision: RuleDecision): P {
  const domain = domainOfKind(kind);
  if (!domain || decision.source === "inference" || decision.outcome !== "file") return payload;
  const out: Record<string, unknown> = { ...payload };
  for (const field of LEARNABLE_FIELDS[domain]) if (decision.fields[field] !== undefined) out[field] = decision.fields[field];
  return out as P;
}
