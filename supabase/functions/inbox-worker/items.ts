/** The general reading in the worker (V2 UNI; docs/clearlist-v2/ARCHITECTURE.md A12, android/docs/API_CONTRACT.md §19): when it
 *  is on, what it needs from the database, and the proposals it leads to: an `item.save` for each thing recognised, or an
 *  `item.set_details` for a capture that was started from an item. The same for every kind of thing. Nothing here logs. */

import { menuOf } from "../_shared/ai/choice.ts";
import { MENU_KEY } from "../_shared/ai/menu.ts";
import { POLICY_VERSION } from "../_shared/ai/purposes.ts";
import { suggestedItems } from "../_shared/inbox/adapters/recipe.ts";
import type { InboxActionPayload } from "../_shared/inbox/contract.ts";
import { validateActionPayload } from "../_shared/inbox/contract.ts";
import { detailParts, type ItemFacts } from "../_shared/inbox/facts.ts";
import { fold, mayBeCodes, tokensOf, unsayable, withRead } from "../_shared/inbox/codes.ts";
import { happened, toldReference, toldWeakly } from "../_shared/inbox/happened.ts";
import { matchRecord } from "../_shared/inbox/match.ts";
import { UNDERSTAND_PROMPT_VERSION } from "../_shared/inbox/prompts.ts";
import { bookedBefore, daysOf, normalizeReference } from "../_shared/inbox/reconcile.ts";
import type { GeneralReading, GeneralSoFar, OvernightState, RouteResult } from "../_shared/inbox/router.ts";
import { UNDERSTAND_SCHEMA_VERSION } from "../_shared/inbox/schemas.ts";
import { savedBefore, type SavedBefore } from "../_shared/inbox/same.ts";
import { savedSubject, storedUnderstanding, type Understanding } from "../_shared/inbox/understand.ts";
import { type ActionRow, type Carry, type ExtractionRow, type Job, type Kept, type Loaded, type OriginItem, StoreError, type WorkerStore } from "./store.ts";
import { isObject } from "../_shared/json.ts";
import { wordsOf as words } from "../_shared/inbox/names.ts";

/** What stands for "the same reading": a stored answer is used again only when all four are the same (and the person and the
 *  content, which the database checks). */
export type UnderstandKey = { model: string; prompt: string; schema: string; policy: string };

/** `saved`: what the person's other captures were saved as, for a capture that wasn't started from an item. `codes`, `words`: what the page prints (codes.ts). */
export type General = { reading: GeneralReading; key: UnderstandKey; item: OriginItem | null; saved: SavedBefore[]; codes: ReturnType<typeof tokensOf>; words: string[]; page: ReadonlySet<string> };

/** Whether this person's captures get the general reading: its own flag, and the one for choosing where an item goes. */
export const generalOn = (l: Pick<Loaded, "flags">): boolean => l.flags.universal === true && l.flags.destinations === true;

/** What a job's paid calls have settled, from what it carries: to leave on it when it goes back in the queue. Null when nothing. */
export function keptOf(carry: Carry | Kept | null): Kept | null {
  const s = carry && ("general" in carry ? carry.general : (carry.state as OvernightState | null)?.general);
  return s && (s.u || s.nothing) ? { v: 1, general: { ...s, u: storedUnderstanding(s.u) } } : null;
}

/** The general reading for one job, or null when it is off (then nothing here is asked of the database). `knownNames`: as the
 *  detector reads them; one in a list's name is never sent. */
export async function generalFor(job: Job, loaded: Loaded, store: WorkerStore, knownNames: readonly string[] = [], text: string | null = null): Promise<General | null> {
  if (!generalOn(loaded)) return null;
  const plainKey: UnderstandKey = { model: loaded.ops.model_extract, prompt: UNDERSTAND_PROMPT_VERSION, schema: UNDERSTAND_SCHEMA_VERSION, policy: POLICY_VERSION };
  const keyOf = (menu: boolean): UnderstandKey => menu ? { ...plainKey, prompt: `${plainKey.prompt}-${MENU_KEY}`, schema: `${plainKey.schema}-${MENU_KEY}` } : plainKey;
  const found = await store.originItem(job);
  // An item the person can't change, or with details from a newer version, gets no proposal: the capture is saved as its own.
  const item = found && (found.state === "unknown" || (found.state === "ok" && (found.facts === null || found.facts.v === 1))) ? found : null;
  let stored: ReturnType<GeneralReading["stored"]> | undefined;
  // A13. The lists only help to choose, so the reading is made without them when they can't be asked for.
  const lists = async () => await store.listMenu(job).catch((e) => { if (e instanceof StoreError && e.stale) throw e; return null; });
  const menu = loaded.flags.lists_menu === true && item === null ? async () => { const l = await lists(); return l && menuOf(l, knownNames); } : null;
  /** The stored answer for the reading that would be made now. Failing that, this capture's own of the other sort: it is paid for. */
  const find = async () => {
    const read = async (withMenu: boolean) => {
      const r = await store.understood(job, keyOf(withMenu)), u = storedUnderstanding(r?.understanding);
      return u && { u, read: r!.own };
    };
    if (!menu) return read(false);
    const now = await menu() !== null, first = await read(now), other = first ? null : await read(!now);
    return first ?? (other?.read ? other : null);
  };
  // A database without the function yet (20270106100000) only means nothing is joined: the capture is saved as its own.
  // Any other failure is the job's, like every other read.
  const saved = item ? [] : await store.saved(job).then((rows) => Array.isArray(rows) ? rows : [],
    (e) => { if (e instanceof StoreError && (e.code === "PGRST202" || e.code === "42883")) return []; throw e; });
  const general: General = {
    key: plainKey, item, saved, codes: tokensOf(saved.length ? text : null), words: saved.length ? unsayable(text, mayBeCodes(text)) : [], page: new Set(saved.length ? words(text) : []),
    reading: {
      before: keptOf(loaded.job.carry)?.general ?? null,
      // On `loaded` too: finishing the job clears it.
      keep: async (general: GeneralSoFar) => { await store.setCarry(job, loaded.job.carry = { v: 1, general }); },
      stored: () => stored ??= find(),
      save: async (u, withMenu) => {
        await store.understand(job, general.key = keyOf(withMenu), u);
        stored = Promise.resolve({ u, read: true });
      },
      ...(menu ? { menu } : {}),
      forItem: item !== null,
      // Not known when it can't be asked: the description stands, as it would without this.
      booked: (references) => bookedBefore(job.owner_id, references, (refs) => store.reconcileLookup(job.owner_id, job.import_id, refs)).catch((e) => {
        if (e instanceof StoreError && e.stale) throw e;
        return false;
      }),
    },
  };
  return general;
}

/** The most proposals one capture may carry (inbox_actions.ordinal is 0 to 19). */
const MAX_ROWS = 20;
const NOTE = { ...matchRecord({ outcome: "none", matches: [], excluded: [], conflicts: [] }), field_flags: [], show_both: true, possible_amendment: false, review_only_fields: [], suggestion_only: false };

/** Whether a proposal can carry `held` as what a part replaces. On a shared item anybody who can edit it may have written it. */
const usable = (item: string) => (part: string, held: { id: string }) =>
  validateActionPayload("item.set_details", { new_ids: {}, target: { item, checked: true }, parts: [{ part, new: { id: held.id }, old: held }] }).ok;

/** What the general reading calls a recipe, when no reader made one of it: kept with the person's recipes all the same, never on a
 *  list they have to pick. Its ingredients and the longer texts it was described with; the rest is for the person to add. */
function recipeOf(u: Understanding | null, g: General, loaded: Loaded, reasons: string[], newUuid: () => string): ActionRow | null {
  const [subject, more] = u?.subjects ?? [], url = loaded.import.url;
  if (g.item || u?.helper !== "recipe" || more || !subject?.title) return null;
  const texts = (subject.facts.fields ?? []).flatMap((f) => f.kind === "text" ? [f] : []);
  const listed = (label: string) => /ingr[eé]d|zutat/iu.test(label);
  const ingredients = texts.filter((f) => listed(f.label)).flatMap((f) => f.text.split(/[\n;•]|,\s+/u)).map((line) => line.trim()).filter(Boolean);
  const steps = texts.filter((f) => !listed(f.label) && f.text.length > 60).map((f) => f.text), suggested = suggestedItems(ingredients);
  const prior = loaded.actions.find((a) => a.ordinal === 0 && a.kind === "recipe.create")?.payload.new_ids;
  const valid = validateActionPayload("recipe.create", {
    new_ids: { recipe: isObject(prior) && typeof prior.recipe === "string" ? prior.recipe : newUuid() }, title: subject.title,
    ...(url ? { source_url: url } : {}), ingredients, steps, ...(suggested.length ? { suggested_items: suggested } : {}),
  });
  return valid.ok ? { ordinal: 0, kind: "recipe.create", payload: valid.value as InboxActionPayload, match: { ...NOTE, policy_reasons: reasons }, question: null, policy: "review", state: "proposed" } : null;
}

/** The proposals for what was understood, or for a capture nobody could name (`u` null, or no subjects): always for review. A
 *  rerun gives the same ids. Empty when a payload doesn't pass the contract. */
export function itemActions(u: Understanding | null, g: General, loaded: Loaded, reasons: string[], newUuid: () => string): ActionRow[] {
  const recipe = recipeOf(u, g, loaded, reasons, newUuid);
  if (recipe) return [recipe];
  const subjects = Math.max(1, u?.subjects.length ?? 0), importId = loaded.import.id;
  const rows: ActionRow[] = [];
  for (let i = 0; i < subjects; i++) {
    let kind: "item.save" | "item.set_details", payload: unknown;
    if (g.item) {
      const facts: ItemFacts = u?.subjects[i]?.facts ?? { v: 1 }, checked = g.item.state === "ok";
      // Ids of new entries start with the capture's, so two captures for one item never give the same one.
      kind = "item.set_details";
      payload = { new_ids: {}, target: { item: g.item.id, checked }, parts: detailParts(facts, checked ? g.item.facts : undefined, `${importId.slice(0, 8)}-${i}`, usable(g.item.id)) };
    } else {
      const prior = loaded.actions.find((a) => a.ordinal === i && a.kind === "item.save")?.payload.new_ids;
      const id = isObject(prior) && typeof prior.item === "string" ? prior.item : newUuid();
      kind = "item.save";
      payload = { new_ids: { item: id }, ...savedSubject(u, i, { import: importId, captured: new Date(loaded.import.captured_at ?? loaded.import.created_at).toISOString() }) };
    }
    const valid = validateActionPayload(kind, payload);
    if (!valid.ok) return [];
    rows.push({ ordinal: i, kind, payload: valid.value as InboxActionPayload, match: { ...NOTE, policy_reasons: reasons }, question: null, policy: "review", state: "proposed" });
  }
  return u ? [...rows, ...detailsForSaved(u, g, loaded, reasons, rows.length)] : rows;
}

/**
 * About something saved before (same.ts): its details are offered for that item as well, after what the capture is saved as, so
 * the person chooses between the two and nothing is changed or lost by itself. Two that fit are both offered: theirs to say
 * which. The server can't see a personal item, so no part says what it replaces: the device shows that (`checked` false).
 * `from`: the first ordinal. `numbered`: only one that prints the same reference, or had the name and the day that a change or a cancellation gives, for a capture that a reader made something of.
 */
export function detailsForSaved(u: Understanding, g: General, loaded: Loaded, reasons: string[], from: number, numbered = false): ActionRow[] {
  const rows: ActionRow[] = [], taken = new Set<string>();
  if (g.item || !g.saved?.length) return rows;
  // Of several things, which one the page's number is for isn't said.
  const codes = withRead(g.codes, u), its = (r: string) => !codes.own.includes(fold(r)), says = happened(u), source = isObject(loaded.import.source) ? loaded.import.source : {}, sent = { capturedAt: new Date(loaded.import.captured_at ?? loaded.import.created_at).toISOString(), timeZone: typeof source.time_zone === "string" ? source.time_zone : "UTC" };
  const by = u.subjects.length === 1 ? { told: toldReference(u).filter(its), weak: toldWeakly(u).map(normalizeReference).filter(its), codes: codes.tokens, loose: codes.whole, words: g.words, page: g.page,
    ...(says.changed || says.cancelled ? { had: daysOf(u, sent, says.changed).had } : {}) } : {};
  u.subjects.forEach((subject, i) => {
    for (const fit of savedBefore(subject.title, subject.facts, g.saved, by)) {
      if (taken.has(fit.item) || from + rows.length >= MAX_ROWS || (numbered && fit.by !== "reference" && !fit.day)) continue;
      const parts = detailParts(subject.facts, undefined, `${loaded.import.id.slice(0, 8)}-${i}`);
      const valid = parts.length ? validateActionPayload("item.set_details", { new_ids: {}, target: { item: fit.item, checked: false }, parts }) : null;
      if (!valid?.ok) continue;
      taken.add(fit.item);
      rows.push({ ordinal: from + rows.length, kind: "item.set_details", payload: valid.value as InboxActionPayload,
        match: { ...NOTE, possible_amendment: true, policy_reasons: [...reasons, `same_${fit.by}`] }, question: null, policy: "review", state: "proposed" });
    }
  });
  return rows;
}

/** The extraction row those proposals hang on. It says why the route ended as it did and whether it was a task, so a rerun of
 *  the job ends the same way without reading anything again. */
export function describedRow(route: RouteResult, key: UnderstandKey): ExtractionRow {
  const e = route.extraction, asked = route.calls.length > 0;
  return {
    kind: asked ? "model" : "det", model: asked ? e?.model ?? key.model : null, prompt_version: asked ? key.prompt : null, schema_version: key.schema,
    domain: route.domain, draft: {}, evidence: {},
    validation: { ...(e?.validation ?? { level: "none", abstained: [], issues: [], checks: {}, flags: route.flags }), reading: "general", reason: route.reason, charged: route.charge },
    tokens_in: route.calls.reduce((n, c) => n + c.inputTokens, 0), tokens_out: route.calls.reduce((n, c) => n + c.outputTokens, 0), cost_micro_usd: asked ? route.costMicroUsd : 0,
  };
}

/** What `describedRow` stored, read back for a rerun; null when the row is another reading's. */
export function describedBefore(l: Loaded): Pick<RouteResult, "reason" | "charge"> | null {
  const v = l.extraction?.validation as { reading?: unknown; reason?: unknown; charged?: unknown } | undefined;
  return v?.reading === "general" ? { reason: v.reason as RouteResult["reason"], charge: v.charged === true } : null;
}
