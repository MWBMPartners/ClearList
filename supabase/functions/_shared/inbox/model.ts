// The Smart Inbox's model client (docs/universal-inbox/PLAN.md §0 decision 10, §3, §5). The wire format, the live
// transport, the stand-in and the egress check are the AI boundary's (`_shared/ai`, docs/clearlist-v2/ARCHITECTURE.md A7);
// this file names the inbox's two purposes and keeps the names the inbox imports. Three modes share one request builder,
// one check and one reply reader:
//   - simulated (the default): a stand-in answers every call; by default with an empty, abstaining reply;
//   - recorded: replies captured earlier, keyed by the request's hash; a request with no recording fails;
//   - live: the Anthropic API through an injected fetch, only when the caller asks for it with a key (B4).
// Nothing here logs, retries or decides: the router and the worker do.

import { anthropicClient, type LiveOptions, type MessagesBody, type ModelClient, type ModelMode, refusal } from "../ai/anthropic.ts";
import type { EgressReason } from "../ai/egress.ts";
import { mockClient, type MockOptions } from "../ai/mock.ts";
import { MENU_SYSTEM } from "../ai/menu.ts";
import type { Purpose } from "../ai/purposes.ts";
import { isObject } from "../json.ts";
import { SLICE_DOMAINS } from "./adapter.ts";
import { SYSTEM_PROMPTS } from "./prompts.ts";

export { ANTHROPIC_VERSION, batchParams, BATCHES_URL, type BatchPoll, type MessagesBody, messagesBody, MODEL_TIMEOUT_MS, type ModelClient, type ModelMode, readEnvelope } from "../ai/anthropic.ts";
export { abstainingSimulator, type Canned, cannedMessage, emptyReply, type Recordings, requestKey, type Simulator } from "../ai/mock.ts";
export type { ModelErrorCode, ModelFailure, ModelReply, ModelResult } from "../ai/provider.ts";

/** The mode named by config; anything but an exact "live" or "recorded" is simulated. */
export const modelModeFrom = (value: unknown): ModelMode => value === "live" || value === "recorded" ? value : "simulated";

/** The purpose an inbox request is sent for: sorting an item, describing it, or reading it. */
export const inboxPurpose = (body: MessagesBody): Purpose =>
  body.system === SYSTEM_PROMPTS.classify ? "inbox.classify" : body.system === SYSTEM_PROMPTS.understand ? "inbox.understand"
    : body.system === MENU_SYSTEM ? "inbox.understand_menu" : "inbox.extract";

/** Why the boundary would refuse an inbox request, or null: the overnight lane asks before it holds money for one, so
 *  one refused request never costs the others their batch. */
export const inboxRefusal = (body: MessagesBody): EgressReason | null => refusal(inboxPurpose(body), body);

export type ModelClientOptions = MockOptions | ({ mode: "live" } & LiveOptions);

export function createModelClient(options: ModelClientOptions = {}): ModelClient {
  return options.mode === "live" ? anthropicClient(options, inboxPurpose) : mockClient(options, inboxPurpose);
}

/** The one-pass reply a model gives for what a classification reply and an extraction reply say separately (S2-09):
 *  simulated and recorded modes answer a one-pass read from the same hand-written replies. `task` is `combined` (a
 *  file's one pass: the four slice domains' objects) or `combined_<domain>` (a guided pass: that domain's object). The
 *  draft travels only in the object the classification names; any other domain is read by a second call. */
export function combinedReply(classification: unknown, draft: unknown, task = "combined"): Record<string, unknown> {
  const c = isObject(classification) ? classification : {};
  const domain = typeof c.domain === "string" ? c.domain : "unknown";
  const out: Record<string, unknown> = {
    domain, booking_kind: typeof c.booking_kind === "string" ? c.booking_kind : "none", sensitive: typeof c.sensitive === "string" ? c.sensitive : "none",
  };
  const objects = task.startsWith("combined_") ? [task.slice("combined_".length)] : [...SLICE_DOMAINS];
  for (const d of objects) out[d] = d === domain && isObject(draft) ? draft : null;
  return out;
}
