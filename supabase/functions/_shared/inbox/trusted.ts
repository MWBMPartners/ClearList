// The trusted-service entry (docs/universal-inbox/CONTRACT.md §9): how a server-side channel that is not an app
// (email in Part 2, a webhook, a scheduled import) puts a capture into the pipeline. It is NOT a route: nothing in
// inbox-ingest or inbox-api calls it, no function exports it over HTTP, and the caller must already have
// authenticated its own source and resolved the owner itself.
//
// It is the same pipeline as the public route (submit.ts), with two differences: the envelope is validated for the
// "trusted" route (so `email` and `test_synthetic` pass), and the files are whole byte arrays the caller already
// holds. The bytes are still sniffed and hashed, and the core still checks everything again (Part 1's database
// still refuses `email`: `channel_disabled` until Part 2 lifts the constraint).

import { INBOX_LIMITS, type InboxEnvelope, type InboxFileItem, inboxFailure, validateEnvelope } from "./contract.ts";
import { InboxAbort, type PreparedFile, prepareBytes, refusal, type SubmitDeps, type SubmitOutcome, submitCapture } from "./submit.ts";

export type { SubmitDeps, SubmitOutcome } from "./submit.ts";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Submits [envelope] for [owner] on [channel]. [files] maps each file item's `part` (file-0, file-1, ...) to its
 * bytes; every file item needs one and nothing else may be there. Resolves to the 200/202 body or the refusal.
 */
export async function submitTrusted(
  channel: string, owner: string, envelope: unknown, files: Record<string, Uint8Array>, deps: SubmitDeps,
): Promise<SubmitOutcome> {
  if (typeof owner !== "string" || !UUID.test(owner)) return refusal("invalid_envelope", "The owner must be a UUID.");
  const checked = validateEnvelope(envelope, "trusted");
  if (!checked.ok) return checked;
  const env: InboxEnvelope = checked.value;
  if (env.channel !== channel) return refusal("invalid_envelope", "The channel does not match the envelope.");

  const items = env.items.filter((i): i is InboxFileItem => i.kind === "file");
  const parts = new Set(items.map(i => i.part));
  if (Object.keys(files).some(p => !parts.has(p)) || items.some(i => !(files[i.part] instanceof Uint8Array))) {
    return refusal("invalid_envelope", "Every file item needs exactly one file.");
  }
  let total = 0;
  for (const i of items) total += files[i.part].byteLength;
  if (total > INBOX_LIMITS.maxRequestBytes) return inboxFailure("too_large", "The files total over 30 MB.");

  const prepared: PreparedFile[] = [];
  try {
    for (const item of items) prepared.push(prepareBytes(item, files[item.part]));
  } catch (e) {
    if (e instanceof InboxAbort) return e.failure;
    throw e;
  }
  return await submitCapture(deps, { owner, channel, envelope: env, files: prepared, captureKey: null });
}
