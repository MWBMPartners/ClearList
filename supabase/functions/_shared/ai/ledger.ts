// The gateway's side of the spend ledger (migrations 20261218100100 and 20261224100000): reserve a unit of work, hold each
// call's worst case before it is sent, record what it cost, then settle or release the unit. The database decides, under
// its own locks; this only calls it. The RPCs are the ones the inbox's worker uses, and only the service role may call them.

import { callCostMicroUsd, type CallMode, type Usage } from "../inbox/cost.ts";

export type Reservation = {
  reserved: boolean;
  /** The unit already had a task: it is running, or it was answered. Nothing may call a model for it again. */
  existing: boolean;
  task_id: string | null;
  state?: "reserved" | "settled";
  reason: string | null;
  retry_after_s?: number | null;
};
export type Begun = { allowed: boolean; spend_id: number | null; reason: string | null };
export type CallUsage = { tokensIn: number; tokensOut: number; cacheRead: number; cacheWrite: number };
export const ZERO: CallUsage = { tokensIn: 0, tokensOut: 0, cacheRead: 0, cacheWrite: 0 };

/** What a reply's attempts used and cost together. The cost is null when any attempt ran on a model with no price. */
export function sumAttempts(attempts: readonly { model: string; usage: Usage }[], mode: CallMode): { usage: CallUsage; cost: number | null } {
  const usage = { ...ZERO };
  let cost: number | null = 0;
  for (const a of attempts) {
    usage.tokensIn += a.usage.inputTokens; usage.tokensOut += a.usage.outputTokens;
    usage.cacheRead += a.usage.cacheReadTokens ?? 0; usage.cacheWrite += a.usage.cacheWriteTokens ?? 0;
    const c = callCostMicroUsd(a.model, mode, a.usage);
    cost = cost === null || c === null ? null : cost + c;
  }
  return { usage, cost };
}

/** One line of the operator's figures (20261230100000_ai_measures): codes, counts and a time, never a person or content. */
export type Measure = {
  purpose: string; model: string; event: "request" | "edited" | "approved" | "undone";
  /** For a request only: how it ended, how long it took, whether a second model was asked and how many proposals it made. */
  outcome?: string; ms?: number; second?: boolean; proposals?: number;
};

export interface Ledger {
  reserve(userId: string, feature: string, unit: string): Promise<Reservation>;
  begin(task: string, model: string, maxCostMicroUsd: number): Promise<Begun>;
  /** `cost` null keeps the maximum: what the call cost isn't known. */
  end(spend: number, usage: CallUsage, cost: number | null): Promise<unknown>;
  settle(task: string): Promise<unknown>;
  release(task: string, reason: string): Promise<unknown>;
  measure(m: Measure): Promise<unknown>;
  /** Stops every AI call, here and in the inbox, until an operator starts them again (the breaker): the provider turned the
   *  account away, so each further call would only fail. The operator's monitor shows it with `reason`. */
  stop?(reason: string): Promise<unknown>;
}

/** Who the operator's log says stopped the calls, and why. */
export const PROVIDER_STOP = { actor: "ai-gateway", reason: "provider_account" } as const;

/** The ledger over the service-role client's `rpc`, which resolves to the function's result or throws. */
export function ledgerOver(rpc: (fn: string, args: Record<string, unknown>) => Promise<unknown>): Ledger {
  return {
    reserve: (userId, feature, unit) => rpc("clearlist_ai_reserve", { p_user: userId, p_feature: feature, p_unit_ref: unit, p_lane: "instant" }) as Promise<Reservation>,
    begin: (task, model, max) => rpc("clearlist_ai_call_begin", { p_task: task, p_model: model, p_mode: "standard", p_max_cost_micro_usd: max }) as Promise<Begun>,
    end: (spend, u, cost) => rpc("clearlist_ai_call_end", {
      p_spend: spend, p_tokens_in: u.tokensIn, p_tokens_out: u.tokensOut, p_cache_read_tokens: u.cacheRead, p_cache_write_tokens: u.cacheWrite, p_cost_micro_usd: cost,
    }),
    settle: (task) => rpc("clearlist_ai_settle", { p_task: task }),
    release: (task, reason) => rpc("clearlist_ai_release", { p_task: task, p_reason: reason }),
    measure: (m) => rpc("clearlist_ai_measure", {
      p_purpose: m.purpose, p_model: m.model, p_event: m.event, p_outcome: m.outcome ?? null,
      p_ms: m.ms === undefined ? null : Math.round(m.ms), p_second: m.second ?? false, p_proposals: m.proposals ?? 0,
    }),
    stop: (reason) => rpc("inbox_set_breaker", { p_open: true, p_actor: PROVIDER_STOP.actor, p_reason: reason }),
  };
}
