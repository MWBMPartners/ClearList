// The storage half of inbox retention (docs/universal-inbox/CONTRACT.md §16, batch S2-12). The database can't remove an
// object's bytes, so the hourly retention pass (inbox_retention_purge) marks a past-retention original deleted at once
// and queues its object in inbox_storage_purge; orphans (objects no live attachment names) are queued too. This drains
// that queue through the Storage API: claim a batch (inbox_purge_claim), remove the objects, report them done
// (inbox_purge_done). Removing an object that is already gone is not an error, and a claim nobody reports done is
// claimed again after 10 minutes, so a crash or a Storage outage at any step only delays a removal.
//
// Nothing runs it yet: the inbox-worker wires it in as a pass of its own (S1-15), kicked like the other modes. SDK-free
// like the handlers; it logs nothing (the caller logs the counts, never a path).

import { INBOX_BUCKET } from "./storage.ts";

/** The one service-role call it needs (ServiceClient's rpc). */
export interface PurgeRpc {
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

/** The slice of supabase-js's `client.storage.from(bucket)` it uses. */
export interface RemoveApi {
  from(bucket: string): { remove(paths: string[]): PromiseLike<{ data: unknown; error: unknown }> };
}

export type PurgeResult = {
  /** Objects removed and reported done. */
  removed: number;
  /** Batches claimed. */
  batches: number;
  /** Why it stopped early: the claim or the report failed ("database"), or Storage refused the removal ("storage"). */
  stopped: "database" | "storage" | null;
};

/** A batch's size: inbox_purge_claim takes 1 to 1,000. */
export const PURGE_BATCH = 100;

/**
 * Drains the purge queue: at most [maxBatches] batches of [batch] objects. Stops at the first failure, leaving the
 * batch claimed (it is taken again after 10 minutes).
 */
export async function drainStoragePurge(client: PurgeRpc, storage: RemoveApi,
  { batch = PURGE_BATCH, maxBatches = 10, bucket = INBOX_BUCKET }: { batch?: number; maxBatches?: number; bucket?: string } = {}):
  Promise<PurgeResult> {
  const out: PurgeResult = { removed: 0, batches: 0, stopped: null };
  while (out.batches < maxBatches) {
    const claimed = await client.rpc("inbox_purge_claim", { p_limit: batch });
    if (claimed.error || !Array.isArray(claimed.data)) return { ...out, stopped: "database" };
    const paths = (claimed.data as { object_path?: unknown }[]).map((r) => r.object_path).filter((p): p is string => typeof p === "string");
    if (paths.length === 0) return out;
    out.batches += 1;
    const removed = await storage.from(bucket).remove(paths);
    if (removed.error) return { ...out, stopped: "storage" };
    const done = await client.rpc("inbox_purge_done", { p_paths: paths });
    if (done.error) return { ...out, stopped: "database" };
    out.removed += typeof done.data === "number" ? done.data : 0;
    if (paths.length < batch) return out;
  }
  return out;
}
