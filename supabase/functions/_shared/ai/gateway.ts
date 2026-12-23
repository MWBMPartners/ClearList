// The AI gateway (docs/clearlist-v2/ARCHITECTURE.md A7): the one way a V2 feature asks a model anything. In order: read the
// request strictly, find its purpose in the allowlist, look its records up on the server, placeholder every personal value,
// price the worst case, check the request may leave, reserve the unit, then for each call hold its worst case, send it and
// record its cost. The reply is untrusted: it is parsed against the schema, its quotes must be in the content it names, and
// its proposals must pass proposals.ts. Only then are the placeholders put back and the unit settled.
//
// It never logs content, never acts, and never throws for a refusal: it answers with a code. A unit is answered at most once:
// a repeat of a finished or running one calls nothing. No answer is stored, so a lost reply is asked again as a new command.

import { callCostMicroUsd, worstCaseMicroUsd } from "../inbox/cost.ts";
import { norm } from "../inbox/prompts.ts";
import { conforms } from "../inbox/schemas.ts";
import { modelJson } from "../json.ts";
import { cleanText } from "../notice-text.ts";
import { type PiiMap, restore } from "../pii/tokenise.ts";
import { plain, unsafe } from "../../trip-ai/sanitize.ts";
import { ASSISTANT_SCHEMA, ASSISTANT_SYSTEM, assistantInstruction, type ResultKind } from "./assistant.ts";
import { type ContextItem, type IntelligenceResult, readRequest, SCHEMA_VERSION, type Scope, type SourcedField } from "./contract.ts";
import { placeholderParts } from "./egress.ts";
import { type CallUsage, type Ledger, PROVIDER_STOP } from "./ledger.ts";
import { readProposals, REQUEST_LABEL } from "./proposals.ts";
import { accountFault, type ModelCall, type ModelFailure, type ModelResult, type ProviderAdapter, type ProviderName } from "./provider.ts";
import { type ContentClass, POLICY_VERSION, type Purpose, purposeOf, type PurposePolicy } from "./purposes.ts";

export type GatewayError =
  | "invalid_request" | "unknown_purpose" | "not_found" | "too_large" | "egress_refused" | "provider_not_implemented"
  /** Refused by the ledger: switched off, no consent, a limit, or too many at once. */
  | "disabled" | "consent_required" | "limit_reached" | "busy" | "rate_limited" | "paused"
  /** This command is already running, or was already answered. */
  | "in_progress" | "already_answered"
  | "unavailable" | "timeout" | "model_refused" | "invalid_output";
export type GatewayOutcome = { ok: true; result: IntelligenceResult } | { ok: false; error: GatewayError; retryAfterS: number | null };

export type GatewayDeps = {
  ledger: Ledger;
  providers: Readonly<Partial<Record<ProviderName, ProviderAdapter>>>;
  /** The server's own lookup of the records a request names, for this person: each as it stands now (its revision and
   *  whether it is shared), or null when one can't be seen. A record that lives only on the device comes back as sent. */
  lookUp(scope: Scope, context: readonly ContextItem[]): Promise<ContextItem[] | null>;
  now(): number;
  sleep?(ms: number): Promise<void>;
  /** The model that answers again when the first isn't sure enough, instead of the purpose's own: null for none. */
  second?: string | null;
  /** Codes, counts and times only. */
  log?(line: Record<string, string | number | boolean>): void;
};

const no = (error: GatewayError, retryAfterS: number | null = null): GatewayOutcome => ({ ok: false, error, retryAfterS });

// ---------------------------------------------------------------- the ledger's answers

const REFUSALS: Readonly<Record<string, GatewayError>> = {
  purpose_disabled: "disabled", consent_required: "consent_required", quota_exhausted: "limit_reached", spend_cap: "limit_reached",
  task_ceiling: "limit_reached", call_limit: "limit_reached", feature_daily_cap: "paused", feature_monthly_cap: "paused", global_daily_cap: "paused", global_monthly_cap: "paused", breaker_open: "paused",
  busy: "busy", rate_limited: "rate_limited", task_not_reserved: "in_progress",
};
export const refusedBy = (reason: string | null): GatewayError => REFUSALS[reason ?? ""] ?? "unavailable";

const ZERO: CallUsage = { tokensIn: 0, tokensOut: 0, cacheRead: 0, cacheWrite: 0 };
/** Failures that say the provider did no work. After any other (a timeout, a lost connection, an unreadable reply) it may
 *  still bill, so the call's maximum stays held. */
const UNBILLED: ReadonlySet<ModelFailure["error"]> = new Set(["rate_limited", "bad_request", "unauthorized", "account", "no_recording", "egress_refused", "provider_not_implemented"]);

export function costOf(r: ModelResult): { usage: CallUsage; cost: number | null } {
  if (!r.ok) return { usage: ZERO, cost: UNBILLED.has(r.error) ? 0 : null };
  const usage = { ...ZERO };
  let cost: number | null = 0;
  for (const a of r.reply.attempts) {
    usage.tokensIn += a.usage.inputTokens; usage.tokensOut += a.usage.outputTokens;
    usage.cacheRead += a.usage.cacheReadTokens ?? 0; usage.cacheWrite += a.usage.cacheWriteTokens ?? 0;
    const c = callCostMicroUsd(a.model, "standard", a.usage);
    cost = cost === null || c === null ? null : cost + c;
  }
  // A reply that reports no usage isn't free: its cost is unknown.
  return { usage, cost: usage.tokensIn + usage.tokensOut === 0 ? null : cost };
}

// ---------------------------------------------------------------- the request

type Labelled = { ref: string; text: string };

/** Whether the content is over what its purpose may send, as written or once compatibility characters are written out (one
 *  can become eighteen). It is asked before any of the text is worked on, so an oversized request costs next to nothing:
 *  the plain length first, and only what passes is normalised. The egress check still holds the exact text to the limits. */
export function oversized(r: { command: string; context: readonly Pick<ContextItem, "title" | "lines">[]; evidence: readonly { text: string }[] }, policy: PurposePolicy): boolean {
  const classes: [ContentClass, string[]][] = [["command", [r.command]], ["app_context", r.context.flatMap((c) => [c.title, ...c.lines])], ["evidence", r.evidence.map((e) => e.text)]];
  const over = (length: (text: string) => number) => classes.some(([name, texts]) => texts.reduce((sum, text) => sum + length(text), 0) > (policy.content[name]?.chars ?? 0));
  return over((text) => text.length) || over((text) => text.normalize("NFKC").length);
}

/** What the model reads, placeholdered, and the map that restores its reply. */
export type Sent = { command: string; records: Labelled[]; documents: Labelled[]; map: PiiMap };

/** A line cleaned as the inbox cleans a document's: hidden, control and direction characters removed. Null when blank. */
const cleanLine = (line: string) => plain(line, Math.max(1, line.length));
const cleanLines = (text: string) => text.split(/\r\n|\r|\n|\f/u).map(cleanLine).filter((l) => l !== null).join("\n");

function seal(command: string, context: readonly ContextItem[], evidence: readonly Labelled[], knownNames?: readonly string[]): Sent {
  // Each line of a record is cleaned as a document's and marked, so a line another member wrote can't pass for the start of
  // a record.
  const record = (c: ContextItem) => [cleanLine(c.title) ?? "", ...c.lines.map(cleanLine).filter((l) => l !== null).map((l) => `- ${l}`)].join("\n");
  const { texts, map } = placeholderParts([cleanLines(command), ...context.map(record), ...evidence.map((e) => cleanLines(e.text))], { knownNames });
  return {
    command: texts[0], map,
    records: context.map((c, i) => ({ ref: c.ref, text: `${c.ref} (${c.shared ? "shared " : ""}${c.type}): ${texts[1 + i]}` })),
    documents: evidence.map((e, i) => ({ ref: e.ref, text: texts[1 + context.length + i] })),
  };
}

// ---------------------------------------------------------------- the reply

const LIMITS = { reply: 32_000, text: 1_500, fields: 30, name: 80, value: 300, quote: 300, notes: 10, note: 200 } as const;
type Reply = { kind: ResultKind; text: string; fields: SourcedField[]; proposals: unknown[]; missing: string[]; contradictions: string[] };

/** A usable reply, and how many of its facts were left out for quoting words that aren't there. */
type Answer = { result: IntelligenceResult; unsupported: number };

/** Whether another model should answer too: the first one abstained, or claimed facts its sources don't hold. */
const unsure = (a: Answer) => a.result.kind === "abstain" || a.unsupported > 0;

/** The better of two answers: a usable one, then one that doesn't abstain, then fewer false quotes, then the second. */
function better(first: Answer | null, second: Answer | null): Answer | null {
  if (!first || !second) return second ?? first;
  if ((first.result.kind === "abstain") !== (second.result.kind === "abstain")) return first.result.kind === "abstain" ? second : first;
  return second.unsupported <= first.unsupported ? second : first;
}

/** Whether `text` says `value` as words of its own: not as part of a longer word or number ("6" isn't in "16"). */
function states(text: string, value: string): boolean {
  const t = norm(text), v = norm(value);
  if (v === "") return false;
  for (let at = t.indexOf(v); at >= 0; at = t.indexOf(v, at + 1)) {
    const before = t[at - 1] ?? " ", after = t[at + v.length] ?? " ";
    if (!/[\p{L}\p{N}]/u.test(before) && !/[\p{L}\p{N}]/u.test(after)) return true;
  }
  return false;
}
/** `text` as a person may read it, who never saw the labels: one in brackets after a name goes, and one that stands for a record is
 *  its name, or goes where the name is there already. A label that is a word of the request's or its content's own ("Terminal T1") stays. */
export function unlabelled(text: string, records: readonly { ref: string; title: string }[], documents: readonly string[], content: string): string {
  const own = (ref: string) => new RegExp(`(?<![\\p{L}\\p{N}])${ref}(?![\\p{L}\\p{N}])`, "u").test(content);
  const titles = new Map(records.filter((r) => !own(r.ref)).map((r) => [r.ref, cleanText(r.title)])), refs = [...titles.keys(), ...documents.filter((d) => !own(d))];
  if (refs.length === 0) return text;
  const label = `(?:${refs.join("|")})(?![\\p{L}\\p{N}])`;
  return text.replace(new RegExp(`\\s*[(\\[]${label}(?:\\s*[,;&/]\\s*${label})*[)\\]]`, "gu"), "")
    .replace(new RegExp(`(\\s*)(?<![\\p{L}\\p{N}])(${label})`, "gu"), (all, space: string, ref: string) => {
      const title = titles.get(ref);
      return title === undefined ? all : text.toLowerCase().includes(title.toLowerCase()) ? "" : `${space}${title}`;
    }).trim();
}

/** `text` without the sentences that state one of `values`, line by line; null when none is left. */
function without(text: string, values: string[]): string | null {
  const lines = text.split("\n").map((line) => line.split(/(?<=[.!?…。！？])\s+/u).filter((s) => !values.some((v) => states(s, v))).join(" ")).filter((l) => l.trim() !== "");
  return lines.length ? lines.join("\n") : null;
}

/** The model's JSON as a result, or null when any of it can't be trusted. A fact whose quote isn't in the text it names is
 *  left out and listed as missing, and so is every sentence of the answer that states it, unless the text it names does
 *  hold that value; an answer with no sentence left is no answer. What rests on the person's own words, or on the day the model
 *  was told, isn't a fact from their data: it is neither shown nor doubted. Anything else out of place rejects the whole reply. */
function readAnswer(raw: string | null, requestId: string, sent: Sent, instruction: string, context: readonly ContextItem[]): Answer | null {
  let parsed: unknown;
  try { parsed = modelJson(raw, LIMITS.reply, "reply"); } catch { return null; }
  if (conforms(parsed, ASSISTANT_SCHEMA) !== null) return null;
  const r = parsed as Reply;
  const content = [sent.command, ...context.flatMap((c) => [c.title, ...c.lines]), ...sent.documents.map((d) => d.text)].join("\n");
  const shown = (written: string, max: number, min = 1): string | null => {
    const text = cleanText(written);
    if (Array.from(text).length > max || Array.from(text).length < min || unsafe(text)) return null;
    return unlabelled(cleanText(restore(text, sent.map)), context, sent.documents.map((d) => d.ref), content);
  };
  if (r.fields.length > LIMITS.fields || r.missing.length > LIMITS.notes || r.contradictions.length > LIMITS.notes) return null;
  if ((r.kind === "action_proposals") !== (r.proposals.length > 0)) return null;
  // The answer keeps its line breaks.
  const lines = r.text.split("\n").filter((l) => cleanText(l) !== "").map((l) => shown(l, LIMITS.text));
  const text = lines.length === 0 || lines.includes(null) || Array.from(r.text).length > LIMITS.text ? null : lines.join("\n");
  const missing = r.missing.map((m) => shown(m, LIMITS.note)), contradictions = r.contradictions.map((c) => shown(c, LIMITS.note));
  if (text === null || missing.includes(null) || contradictions.includes(null)) return null;

  const said = new Map([...sent.records, ...sent.documents].map((s) => [s.ref, norm(s.text)])), own = `${norm(sent.command)}\n${norm(instruction)}`;
  const fields: SourcedField[] = [], unfounded: string[] = [];
  let unsupported = 0;
  for (const f of r.fields) {
    const name = shown(f.name, LIMITS.name), quote = norm(f.quote);
    if (name === null) return null;
    // Their words, and the value too, unless it is part of a proposal, which they check ("12 January" is a day of a year there).
    if (!said.has(f.source) && quote !== "" && own.includes(quote) && (r.kind === "action_proposals" || states(own, f.value))) continue;
    const source = said.get(f.source) ?? (f.source === REQUEST_LABEL ? "" : undefined);
    if (source === undefined) return null;
    const value = shown(f.value, LIMITS.value);
    if (value === null || quote === "" || f.quote.length > LIMITS.quote || !source.includes(quote)) {
      missing.push(name); unsupported++;
      // The value as the model wrote it, against the text as it was sent: both still carry the placeholders.
      if (!states(source, f.value)) unfounded.push(...[f.value, value ?? ""].filter((v) => cleanText(v) !== ""));
      continue;
    }
    fields.push({ name, value, source: f.source, quote: cleanText(restore(f.quote, sent.map)) });
  }
  const proposals = readProposals(r.proposals, { targets: context, sources: sent.documents.map((d) => d.ref), map: sent.map });
  if (!proposals.ok) return null;
  // The answer may not go on saying what its own fact was dropped for.
  const sound = unfounded.length ? without(text, unfounded) : text;
  if (sound === null) return null;
  const result: IntelligenceResult = {
    schemaVersion: SCHEMA_VERSION, requestId, kind: r.kind, text: sound, fields, proposals: proposals.value,
    missing: missing as string[], contradictions: contradictions as string[],
    sources: [...new Set([...fields.map((f) => f.source), ...proposals.value.flatMap((p) => p.sources)])],
  };
  return { result, unsupported };
}

// ---------------------------------------------------------------- the gateway

/** Answers `raw` for `scope`. Never throws. */
export async function ask(raw: unknown, scope: Scope, deps: GatewayDeps): Promise<GatewayOutcome> {
  const started = deps.now();
  let calls = 0;
  const done = (outcome: GatewayOutcome, purpose = "unknown"): GatewayOutcome => {
    try {
      deps.log?.({ event: "ai_request", purpose, policy: POLICY_VERSION, outcome: outcome.ok ? outcome.result.kind : outcome.error, calls, ms: Math.max(0, deps.now() - started) });
    } catch { /* a logger never fails a request */ }
    return outcome;
  };

  const request = readRequest(raw);
  if (!request) return done(no("invalid_request"));
  const policy: PurposePolicy | null = purposeOf(request.purpose);
  // The inbox's purposes belong to its own worker and the lists' to lists.ts: they are never asked for through here.
  if (!policy || policy.feature !== "assistant") return done(no("unknown_purpose"));
  const purpose = request.purpose as Purpose;
  const provider = deps.providers[policy.provider];
  if (!provider) return done(no("provider_not_implemented"), purpose);

  try {
    const context = request.context.length === 0 ? [] : await deps.lookUp(scope, request.context);
    if (!context || context.length !== request.context.length || context.some((c, i) => c.ref !== request.context[i].ref || c.id !== request.context[i].id || c.type !== request.context[i].type)) return done(no("not_found"), purpose);
    if (oversized({ ...request, context }, policy)) return done(no("too_large"), purpose);

    const sent = seal(request.command, context, request.evidence, scope.knownNames);
    const call: ModelCall = {
      purpose, model: policy.models[0], maxTokens: policy.maxOutputTokens, system: ASSISTANT_SYSTEM, schema: ASSISTANT_SCHEMA,
      parts: [
        { class: "command", text: sent.command },
        ...(sent.records.length > 0 ? [{ class: "app_context" as const, text: sent.records.map((r) => r.text).join("\n\n") }] : []),
        ...sent.documents.map((d) => ({ class: "evidence" as const, text: `${d.ref}\n${d.text}` })),
      ],
      instruction: assistantInstruction(request.day, request.timeZone, request.locale),
    };
    /** The most `c` can cost, or null when it can't be priced. */
    const worstOf = (c: ModelCall): number | null => {
      const inputTokens = provider.maxInputTokens(c);
      return inputTokens === null ? null : worstCaseMicroUsd({ model: c.model, mode: "standard", inputTokens, maxTokens: c.maxTokens, fallback: false });
    };
    const refused = provider.refusal(call);
    if (refused) return done(no(refused === "egress_size" ? "too_large" : "egress_refused"), purpose);
    const worst = worstOf(call);
    if (worst === null) return done(no("provider_not_implemented"), purpose);

    const reservation = await deps.ledger.reserve(scope.userId, policy.feature, request.commandId);
    if (!reservation.reserved || reservation.task_id === null) return done(no(refusedBy(reservation.reason), reservation.retry_after_s ?? null), purpose);
    if (reservation.existing) return done(no(reservation.state === "settled" ? "already_answered" : "in_progress"), purpose);
    /** For the operator's figures: why it failed, more closely than the answer says, and whether a second model was asked. */
    let why: string | null = null, asked = false;
    const outcome = await run(reservation.task_id, call, worst);
    try {
      await deps.ledger.measure({
        purpose, model: call.model, event: "request", outcome: outcome.ok ? outcome.result.kind : why ?? outcome.error,
        ms: Math.max(0, deps.now() - started), second: asked, proposals: outcome.ok ? outcome.result.proposals.filter((p) => p.needsApproval).length : 0,
      });
    } catch { /* the figures never fail a request, or change what was charged */ }
    return done(outcome, purpose);

    async function run(task: string, call: ModelCall, worst: number): Promise<GatewayOutcome> {
      // Whatever happens, the unit ends. If that write fails, it lapses in the database and its money stays held.
      const release = async (reason: string, outcome: GatewayOutcome) => {
        if (reason === "ledger_failed") why = reason;
        await deps.ledger.release(task, reason).catch(() => undefined);
        return outcome;
      };
      const left = () => policy!.calls.deadlineMs - (deps.now() - started);
      /** One call, its cost recorded; or why it wasn't made. */
      const send = async (c: ModelCall, most: number): Promise<{ r: ModelResult } | { blocked: "ledger" | string | null }> => {
        let begun;
        try { begun = await deps.ledger.begin(task, c.model, most); }
        catch { return { blocked: "ledger" }; }
        if (!begun.allowed || begun.spend_id === null) return { blocked: begun.reason };
        calls++;
        let r: ModelResult;
        try { r = await provider!.send(c, Math.min(policy!.calls.timeoutMs, Math.max(1, left()))); }
        catch { r = { ok: false, error: "unavailable", retryable: false, retryAfterS: null }; }
        const { usage, cost } = costOf(r);
        // If the cost can't be written, the maximum stays held: the money is over-counted, never under-counted.
        await deps.ledger.end(begun.spend_id, usage, cost).catch(() => undefined);
        return { r };
      };
      const read = (r: ModelResult & { ok: true }): Answer | null =>
        r.reply.stopReason === "end_turn" && !r.reply.toolUse ? readAnswer(r.reply.text, request!.requestId, sent, call.instruction, context!) : null;

      let failure: ModelFailure | null = null;
      const own = policy!.calls.max;
      while (calls < own) {
        if (left() < policy!.calls.timeoutMs && calls > 0) break;
        const got = await send(call, worst);
        if ("blocked" in got) {
          if (got.blocked === "ledger") return release("ledger_failed", no("unavailable"));
          // A second call that no longer fits: the first one's failure is the answer.
          why = failure?.error ?? null;
          return failure ? release("call_failed", failed(failure)) : release("not_allowed", no(refusedBy(got.blocked)));
        }
        const { r } = got;
        if (r.ok) {
          const first = r.reply.stopReason === "refusal" ? null : read(r);
          const best = first && !unsure(first) ? first : better(first, await second());
          if (best) {
            await deps.ledger.settle(task).catch(() => undefined);
            return { ok: true, result: best.result };
          }
          return r.reply.stopReason === "refusal" ? release("model_refused", no("model_refused")) : release("invalid_output", no("invalid_output"));
        }
        failure = r;
        // The account was turned away: an outage for everyone. No further call is made until an operator has looked.
        if (accountFault(r.error)) await deps.ledger.stop?.(PROVIDER_STOP.reason).catch(() => undefined);
        if (!r.retryable || r.error === "timeout") break;
        const wait = (r.retryAfterS ?? 1) * 1000;
        if (calls >= own || left() - wait < policy!.calls.timeoutMs) break;
        await (deps.sleep ?? ((ms: number) => new Promise<void>((done) => setTimeout(done, ms))))(wait);
      }
      why = failure?.error ?? null;
      return release("call_failed", failed(failure));

      /** The stronger model's answer to the same request, once, when the first wasn't sure enough: null when the purpose has
       *  no second model, or time or money doesn't allow it, and the first answer then stands. */
      async function second(): Promise<Answer | null> {
        const model = deps.second === undefined ? policy!.second : deps.second;
        if (model === null || left() < policy!.calls.timeoutMs) return null;
        const again: ModelCall = { ...call, model };
        const most = provider!.refusal(again) ? null : worstOf(again);
        if (most === null) return null;
        const got = await send(again, most);
        asked = "r" in got;
        return "r" in got && got.r.ok && got.r.reply.stopReason !== "refusal" ? read(got.r) : null;
      }
    }
  } catch {
    // The lookup or the reservation failed, before anything was sent.
    return done(no("unavailable"), purpose);
  }
}

function failed(f: ModelFailure | null): GatewayOutcome {
  if (f?.error === "timeout") return no("timeout");
  if (f?.error === "egress_refused") return no("egress_refused");
  if (f?.error === "provider_not_implemented") return no("provider_not_implemented");
  return no("unavailable", f?.retryAfterS ?? null);
}
