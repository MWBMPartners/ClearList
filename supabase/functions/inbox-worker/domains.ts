/** The remaining domains' calls in the worker (S2-10), kept apart from pipeline.ts so that file's own changes stay small:
 *  the actions a draft proposes (a restaurant bill proposes two), the ids the server gives the second and later ones, and the
 *  typed drafts written under the job's lease with `inbox_worker_write_drafts` (CONTRACT §17.3). Nothing here logs. */

import type { AdapterRegistry, DomainDraft, ExtractDomain, ExtractionInput, ProposedAction, TypedDraftProposal } from "../_shared/inbox/adapter.ts";
import { proposeAllFor, typedDraftsFor } from "../_shared/inbox/adapters/index.ts";
import { allocateIds } from "../_shared/inbox/policy.ts";
import type { ActionRow, Job, Loaded, WorkerStore } from "./store.ts";

/** Whether the registry has an adapter for `domain` (the router reads a domain only then). */
export const hasAdapter = (adapters: AdapterRegistry, domain: string): domain is ExtractDomain => Object.hasOwn(adapters, domain) && adapters[domain as ExtractDomain] !== undefined;

/** Every action the adapter proposes for the draft, in ordinal order; a throwing adapter proposes nothing. */
export function proposeActions(adapters: AdapterRegistry, domain: ExtractDomain, draft: DomainDraft, input: ExtractionInput): ProposedAction[] {
  try { return proposeAllFor(domain, draft, input, adapters); } catch { return []; }
}

/** The typed drafts of a validated draft, in the order `decide` lists them (at most 5, the writer's limit). */
export function typedProposals(adapters: AdapterRegistry, domain: string, draft: DomainDraft | null, input: ExtractionInput): TypedDraftProposal[] {
  if (!draft || !hasAdapter(adapters, domain)) return [];
  try { return typedDraftsFor(domain, draft, input, adapters).slice(0, 5); } catch { return []; }
}

const isObject = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === "object" && !Array.isArray(v);

/** The ids an earlier write of this job gave an action of `kind`, in the order `allocateIds` draws them, so a rerun keeps them. */
function earlierIdsOf(l: Loaded, kind: string): string[] {
  const prior = l.actions.find((a) => a.kind === kind);
  const ids = isObject(prior?.payload) && isObject(prior.payload.new_ids) ? prior.payload.new_ids : null;
  if (!ids) return [];
  const out: string[] = [];
  for (const key of ["bill", "line", "lines", "items"]) {
    const v = ids[key];
    if (typeof v === "string") out.push(v); else if (Array.isArray(v)) out.push(...v.filter((x): x is string => typeof x === "string"));
  }
  return out;
}

/** The server's ids for the actions after the first, sharing the first's `new_ids.bill` (`shared`). `ok` is false when any
 *  payload fails the contract: the import then goes to review with the first action alone, as a single invalid payload does. */
export function allocateSiblings(
  siblings: ProposedAction[], loaded: Loaded, newUuid: () => string, shared: { bill?: string },
): { actions: { kind: ProposedAction["kind"]; payload: unknown }[]; ok: boolean } {
  const actions: { kind: ProposedAction["kind"]; payload: unknown }[] = [];
  for (const s of siblings) {
    const queue = earlierIdsOf(loaded, s.kind);
    const made = allocateIds(s, () => queue.shift() ?? newUuid(), null, shared);
    if (!made.ok) return { actions: [], ok: false };
    actions.push(made.value);
  }
  return { actions, ok: true };
}

/** The rows of the actions after the first: alternatives of the first, so always `review`, `proposed`, with the same match note. */
export const siblingRows = (first: ActionRow, siblings: { kind: string; payload: unknown }[]): ActionRow[] =>
  siblings.map((s, i) => ({ ordinal: i + 1, kind: s.kind, payload: s.payload, match: first.match, question: null, policy: "review", state: "proposed" }));

/**
 * Stores the typed drafts the policy listed, behind their flags, never applied (`inbox_worker_write_drafts`), after
 * `store.write`. `version` is what `write` answered: with no extraction there is nothing to attach them to. An empty list is
 * still sent from the second version on, so an earlier version's held drafts become superseded. Slots follow `decide`'s order.
 */
export async function writeTypedDrafts(store: WorkerStore, job: Pick<Job, "job_id" | "lease_token">, drafts: TypedDraftProposal[], version: number | null): Promise<number> {
  if (version === null || (drafts.length === 0 && version <= 1)) return 0;
  await store.writeDrafts(job, drafts.map((d, ordinal) => ({ ordinal, kind: d.kind, draft: d.draft })));
  return drafts.length;
}
