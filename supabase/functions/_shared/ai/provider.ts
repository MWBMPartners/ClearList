// The provider boundary's neutral half (docs/clearlist-v2/ARCHITECTURE.md A7): what a call is, what came back, and the
// interface every provider implements. No provider's wire format, model id or price is named here: Anthropic's is
// anthropic.ts, the stand-in is mock.ts, OpenAI is only a name that refuses (openai.ts). Pure TypeScript: no logs.

import type { Usage } from "../inbox/cost.ts";
import type { EgressReason } from "./egress.ts";
import type { ContentClass, Purpose } from "./purposes.ts";

export type ProviderName = "anthropic" | "openai";

/** One model call as the gateway plans it: declared content only, under a purpose the server allows. */
export type ModelCall = {
  purpose: Purpose;
  model: string;
  maxTokens: number;
  system: string;
  schema: unknown;
  /** In the order the model reads them; `text` is already placeholdered, or a picture's base64 JPEG. */
  parts: { class: ContentClass; text: string }[];
  /** The fixed text that follows the content. */
  instruction: string;
};

export type ModelReply = {
  text: string | null;
  stopReason: string | null;
  model: string;
  /** The usage of the attempt that answered. */
  usage: Usage;
  /** Every billed attempt (a server-side fallback can add one), for the spend ledger. */
  attempts: { model: string; usage: Usage }[];
  /** The reply tried a tool call. No tools are offered, so such a reply is refused. */
  toolUse: boolean;
};
export type ModelErrorCode = "rate_limited" | "unavailable" | "timeout" | "bad_request" | "unauthorized"
  /** The provider refuses the account, not this request: no credit left, billing stopped. `unauthorized` is its key. */
  | "account" | "no_recording" | "invalid_reply" | "expired" | "canceled"
  /** Refused before anything was sent: the egress check, or a provider that isn't implemented. */
  | "egress_refused" | "provider_not_implemented";
export type ModelFailure = {
  ok: false; error: ModelErrorCode; retryable: boolean; retryAfterS: number | null;
  /** Why the egress check refused. */
  detail?: EgressReason;
};
export type ModelResult = { ok: true; reply: ModelReply } | ModelFailure;

/** The provider turned the account away (its key, its permission, its credit). Nothing a capture, a question or a retry can
 *  change: it is an outage until an operator acts, and never a reason to give an item up. */
export const accountFault = (error: ModelErrorCode | string | null | undefined): boolean => error === "account" || error === "unauthorized";

export const fail = (error: ModelErrorCode, retryable: boolean, retryAfterS: number | null = null): ModelFailure => ({ ok: false, error, retryable, retryAfterS });

/** What a provider gives the gateway. Its `send` passes the egress check on the request it is about to send, every time. */
export interface ProviderAdapter {
  readonly name: ProviderName;
  /** The most input tokens `call` can be, estimated locally (nothing is sent); null when the provider can't take it. */
  maxInputTokens(call: ModelCall): number | null;
  /** Why the egress check refuses `call`, or null: asked before anything is reserved for it. */
  refusal(call: ModelCall): EgressReason | null;
  send(call: ModelCall, timeoutMs: number): Promise<ModelResult>;
}
