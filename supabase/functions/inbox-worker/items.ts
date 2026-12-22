/** The general reading in the worker (V2 UNI; docs/clearlist-v2/ARCHITECTURE.md A12, android/docs/API_CONTRACT.md §19): when it
 *  is on, what it needs from the database, and the proposals it leads to: an `item.save` for each thing recognised, or an
 *  `item.set_details` for a capture that was started from an item. The same for every kind of thing. Nothing here logs. */

import { POLICY_VERSION } from "../_shared/ai/purposes.ts";
import type { InboxActionPayload } from "../_shared/inbox/contract.ts";
import { validateActionPayload } from "../_shared/inbox/contract.ts";
import { detailParts, type ItemFacts } from "../_shared/inbox/facts.ts";
import { matchRecord } from "../_shared/inbox/match.ts";
import { UNDERSTAND_PROMPT_VERSION } from "../_shared/inbox/prompts.ts";
import type { GeneralReading, GeneralSoFar, OvernightState, RouteResult } from "../_shared/inbox/router.ts";
import { UNDERSTAND_SCHEMA_VERSION } from "../_shared/inbox/schemas.ts";
import { savedSubject, storedUnderstanding, type Understanding } from "../_shared/inbox/understand.ts";
import type { ActionRow, Carry, ExtractionRow, Job, Kept, Loaded, OriginItem, WorkerStore } from "./store.ts";

/** What stands for "the same reading": a stored answer is used again only when all four are the same (and the person and the
 *  content, which the database checks). */
export type UnderstandKey = { model: string; prompt: string; schema: string; policy: string };

export type General = { reading: GeneralReading; key: UnderstandKey; item: OriginItem | null };

/** Whether this person's captures get the general reading: its own flag, and the one for choosing where an item goes. */
export const generalOn = (l: Pick<Loaded, "flags">): boolean => l.flags.universal === true && l.flags.destinations === true;

/** What a job's paid calls have settled, from what it carries: to leave on it when it goes back in the queue. Null when nothing. */
export function keptOf(carry: Carry | Kept | null): Kept | null {
  const s = carry && ("general" in carry ? carry.general : (carry.state as OvernightState | null)?.general);
  return s && (s.u || s.nothing) ? { v: 1, general: { ...s, u: storedUnderstanding(s.u) } } : null;
}

/** The general reading for one job, or null when it is off (then nothing here is asked of the database). */
export async function generalFor(job: Job, loaded: Loaded, store: WorkerStore): Promise<General | null> {
  if (!generalOn(loaded)) return null;
  const key = { model: loaded.ops.model_extract, prompt: UNDERSTAND_PROMPT_VERSION, schema: UNDERSTAND_SCHEMA_VERSION, policy: POLICY_VERSION };
  const found = await store.originItem(job);
  // An item the person can't change, or with details from a newer version, gets no proposal: the capture is saved as its own.
  const item = found && (found.state === "unknown" || (found.state === "ok" && (found.facts === null || found.facts.v === 1))) ? found : null;
  let stored: ReturnType<GeneralReading["stored"]> | undefined;
  return {
    key, item,
    reading: {
      before: keptOf(loaded.job.carry)?.general ?? null,
      // On `loaded` too: finishing the job clears it.
      keep: async (general: GeneralSoFar) => { await store.setCarry(job, loaded.job.carry = { v: 1, general }); },
      stored: () => stored ??= store.understood(job, key).then((r) => {
        const u = storedUnderstanding(r?.understanding);
        return u && { u, read: r!.own };
      }),
      save: async (u) => { await store.understand(job, key, u); stored = Promise.resolve({ u, read: true }); },
      forItem: item !== null,
    },
  };
}

const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);
const NOTE = { ...matchRecord({ outcome: "none", matches: [], excluded: [], conflicts: [] }), field_flags: [], show_both: true, possible_amendment: false, review_only_fields: [], suggestion_only: false };

/** Whether a proposal can carry `held` as what a part replaces. On a shared item anybody who can edit it may have written it. */
const usable = (item: string) => (part: string, held: { id: string }) =>
  validateActionPayload("item.set_details", { new_ids: {}, target: { item, checked: true }, parts: [{ part, new: { id: held.id }, old: held }] }).ok;

/** The proposals for what was understood, or for a capture nobody could name (`u` null, or no subjects): always for review. A
 *  rerun gives the same ids. Empty when a payload doesn't pass the contract. */
export function itemActions(u: Understanding | null, g: General, loaded: Loaded, reasons: string[], newUuid: () => string): ActionRow[] {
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
