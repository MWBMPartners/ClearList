// What a person's own lists are for (docs/clearlist-v2/ARCHITECTURE.md A12, "Reading the lists themselves"; API_CONTRACT
// §17.9). A few lists at a time, each its name, its kind and up to 12 of its item names, go to the model once; it answers with a
// few general words for each, the same shape as a reading's `belongs`, and nothing else. A list with sensitive content is left
// out before anything is reserved or sent. One call, never tried again: the person's phone asks another day. The names are not
// logged and not stored; the ledger keeps counts and costs. Never throws for a refusal: it answers with a code.

import { worstCaseMicroUsd } from "../inbox/cost.ts";
import { scanSensitive, sensitiveGate } from "../inbox/classify.ts";
import { norm } from "../inbox/prompts.ts";
import { conforms } from "../inbox/schemas.ts";
import { modelJson } from "../json.ts";
import { cleanText } from "../notice-text.ts";
import { plain, unsafe } from "../../trip-ai/sanitize.ts";
import { LISTS_SCHEMA, LISTS_SYSTEM, listsInstruction } from "./about.ts";
import { LIST_KINDS } from "./menu.ts";
import { addressesReader, MENU_LIMITS } from "./choice.ts";
import { placeholderParts } from "./egress.ts";
import { costOf, type GatewayDeps, type GatewayError, refusedBy } from "./gateway.ts";
import { PROVIDER_STOP } from "./ledger.ts";
import { listMatter } from "./sensitive.ts";
import { only } from "./proposals.ts";
import { accountFault, type ModelCall } from "./provider.ts";
import { PURPOSES } from "./purposes.ts";

export const LIST_LIMITS = { lists: 10, items: 12, name: 120, words: 6, word: 40, reply: 8_000 } as const;
export { LIST_KINDS };
export type ListToRead = { name: string; kind: string; items: readonly string[] };
export type ListsOutcome = { ok: true; words: string[][] } | { ok: false; error: GatewayError; retryAfterS: number | null };

const line = (text: string): string | null => plain(text, LIST_LIMITS.name);
/** A list as the model reads it, before placeholders: null when its name says nothing. */
function written(list: ListToRead): string | null {
  const name = line(list.name);
  if (name === null) return null;
  const kind = (LIST_KINDS as readonly string[]).includes(list.kind) ? list.kind : "general";
  return [`(${kind}) ${name}`, ...list.items.slice(0, LIST_LIMITS.items).map(line).filter((l) => l !== null).map((l) => `- ${l}`)].join("\n");
}

/** Whether `list` may be read at all: false when its words, as written or with personal values hidden, are of a health,
 *  identity, bank or legal matter (the inbox's own check), or its name says it is one. */
export function mayRead(list: ListToRead, knownNames: readonly string[] = []): boolean {
  const text = [list.name, ...list.items].join("\n");
  return !listMatter(list.name, [], knownNames) && scanSensitive(text) === null && sensitiveGate(text, placeholderParts([text], { knownNames }).texts[0]) === null;
}

/** A general word for what a list is for: plain letters, no link, markup, placeholder or number. */
const plainWord = (word: string): boolean => Array.from(word).length <= LIST_LIMITS.word && /^\p{L}[\p{L}\p{M}\s'’&/-]*$/u.test(word) && !unsafe(word);

const UUID = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
/** What a phone asks to have on the menu (API_CONTRACT §20.4), cleaned, with this server's own check of a sensitive matter; null
 *  when any of it isn't as the contract says. A word that isn't a plain one is left out. An empty `name` names no list: it says nothing, or it
 *  speaks to the reader (`addressesReader`), and the database leaves it off the menu as `empty`. */
export type MenuEntry = { id: string; name: string; kind: string; words: string[]; shared: boolean; sensitive: boolean };
export function readMenu(v: unknown): MenuEntry[] | null {
  if (!Array.isArray(v) || v.length > MENU_LIMITS.lists) return null;
  const out = v.map((l): MenuEntry | null => {
    if (!only(l, ["id", "name", "kind", "words", "shared"]) || typeof l.id !== "string" || !UUID.test(l.id) || typeof l.name !== "string" || l.name.length > LIST_LIMITS.name) return null;
    if (typeof l.shared !== "boolean" || !(LIST_KINDS as readonly unknown[]).includes(l.kind) || !Array.isArray(l.words) || l.words.length > MENU_LIMITS.words) return null;
    if (!l.words.every((w) => typeof w === "string" && w.length > 0 && Array.from(w).length <= MENU_LIMITS.word)) return null;
    const words = l.words as string[];
    // The check reads the name and the words together, as they were sent, before anything is left out of it.
    return { id: l.id.toLowerCase(), name: addressesReader(l.name, words) ? "" : line(l.name) ?? "", kind: l.kind as string, words: [...new Set(words.map(cleanText).filter(plainWord))], shared: l.shared, sensitive: listMatter(l.name, words) };
  });
  return out.includes(null) || new Set(out.map((l) => l!.id)).size !== out.length ? null : out as MenuEntry[];
}

/** The model's words for each of `count` lists, in order, or null when the reply can't be trusted. A word that isn't plain
 *  (a link, markup, a placeholder, a number) is dropped; a list the reply leaves out has none. */
export function readWords(raw: string | null, count: number): string[][] | null {
  let parsed: unknown;
  try { parsed = modelJson(raw, LIST_LIMITS.reply, "reply"); } catch { return null; }
  if (conforms(parsed, LISTS_SCHEMA) !== null) return null;
  const out: (string[] | null)[] = Array.from({ length: count }, () => null);
  for (const { ref, belongs } of (parsed as { lists: { ref: string; belongs: string[] }[] }).lists) {
    const at = /^L[1-9]\d?$/.test(ref) ? Number(ref.slice(1)) - 1 : -1;
    if (at < 0 || at >= count || out[at] !== null) return null;
    const words: string[] = [];
    for (const word of belongs.map(cleanText)) {
      if (!plainWord(word)) continue;
      if (words.length < LIST_LIMITS.words && !words.some((w) => norm(w) === norm(word))) words.push(word);
    }
    out[at] = words;
  }
  return out.map((w) => w ?? []);
}

/** What `lists` are for, as `unit` of `userId`: at most one call, and one unit of the ledger. The caller has checked each
 *  list is the person's to send and `mayRead`. */
export async function aboutLists(lists: readonly ListToRead[], unit: string, locale: string, scope: { userId: string; knownNames: readonly string[] },
  deps: Pick<GatewayDeps, "ledger" | "providers" | "now" | "log">): Promise<ListsOutcome> {
  const started = deps.now(), purpose = "lists.about", policy = PURPOSES[purpose];
  let calls = 0;
  const done = (o: ListsOutcome): ListsOutcome => {
    try { deps.log?.({ event: "ai_request", purpose, outcome: o.ok ? "words" : o.error, lists: lists.length, calls, ms: Math.max(0, deps.now() - started) }); } catch { /* a logger never fails a request */ }
    return o;
  };
  const no = (error: GatewayError, retryAfterS: number | null = null) => done({ ok: false, error, retryAfterS });
  const provider = deps.providers[policy.provider];
  if (!provider) return no("provider_not_implemented");
  const texts = lists.map(written);
  if (lists.length === 0 || lists.length > LIST_LIMITS.lists || texts.includes(null)) return no("invalid_request");
  const sent = placeholderParts(texts as string[], { knownNames: scope.knownNames }).texts;
  const call: ModelCall = {
    purpose, model: policy.models[0], maxTokens: policy.maxOutputTokens, system: LISTS_SYSTEM, schema: LISTS_SCHEMA,
    parts: [{ class: "own_lists", text: sent.map((t, i) => `L${i + 1} ${t}`).join("\n\n") }], instruction: listsInstruction(locale),
  };
  const refused = provider.refusal(call);
  if (refused) return no(refused === "egress_size" ? "too_large" : "egress_refused");
  const inputTokens = provider.maxInputTokens(call);
  const worst = inputTokens === null ? null : worstCaseMicroUsd({ model: call.model, mode: "standard", inputTokens, maxTokens: call.maxTokens, fallback: false });
  if (worst === null) return no("provider_not_implemented");

  let task: string | null = null;
  const release = async (reason: string, o: ListsOutcome) => { await deps.ledger.release(task!, reason).catch(() => undefined); return o; };
  try {
    const r = await deps.ledger.reserve(scope.userId, policy.feature, unit);
    if (!r.reserved || r.task_id === null) return no(refusedBy(r.reason), r.retry_after_s ?? null);
    if (r.existing) return no(r.state === "settled" ? "already_answered" : "in_progress");
    task = r.task_id;
    const begun = await deps.ledger.begin(task, call.model, worst);
    if (!begun.allowed || begun.spend_id === null) return release("not_allowed", no(refusedBy(begun.reason)));
    calls++;
    const reply = await provider.send(call, policy.calls.timeoutMs);
    const { usage, cost } = costOf(reply);
    // If the cost can't be written, the maximum stays held.
    await deps.ledger.end(begun.spend_id, usage, cost).catch(() => undefined);
    if (!reply.ok) {
      if (accountFault(reply.error)) await deps.ledger.stop?.(PROVIDER_STOP.reason).catch(() => undefined);
      return release("call_failed", reply.error === "timeout" ? no("timeout") : no("unavailable", reply.retryAfterS));
    }
    if (reply.reply.stopReason === "refusal") return release("model_refused", no("model_refused"));
    const words = reply.reply.stopReason === "end_turn" && !reply.reply.toolUse ? readWords(reply.reply.text, lists.length) : null;
    if (!words) return release("invalid_output", no("invalid_output"));
    await deps.ledger.settle(task).catch(() => undefined);
    return done({ ok: true, words });
  } catch {
    const o = no("unavailable");
    return task === null ? o : release("ledger_failed", o);
  }
}
