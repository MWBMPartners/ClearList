// One call for one unit of the ledger, for a purpose that asks a model once and is never tried again (lists.ts, recipes.ts):
// price the worst case, check the request may leave, reserve the unit, hold the call's worst case, send it, record its cost,
// read the reply, then settle or release the unit. The gateway (gateway.ts) does the same for Ask, with a second model and
// proposals. What was sent is not logged and not stored. Never throws for a refusal: it answers with a code.

import { worstCaseMicroUsd } from "../inbox/cost.ts";
import { costOf, type GatewayDeps, type GatewayError, refusedBy } from "./gateway.ts";
import { PROVIDER_STOP } from "./ledger.ts";
import { accountFault, type ModelCall } from "./provider.ts";
import { PURPOSES } from "./purposes.ts";

export type Once<T> = { ok: true; value: T } | { ok: false; error: GatewayError; retryAfterS: number | null };
export type OnceDeps = Pick<GatewayDeps, "ledger" | "providers" | "now" | "log">;

/** `call`, as `unit` of `userId`. `read` gives the reply's value, or null when it can't be used. `said`: how a good answer is
 *  logged, and what is counted. */
export async function once<T>(call: ModelCall, unit: string, userId: string, read: (text: string | null) => T | null, deps: OnceDeps,
  said: { outcome: string; count: Record<string, number> }): Promise<Once<T>> {
  const started = deps.now(), policy = PURPOSES[call.purpose];
  let calls = 0;
  const done = (o: Once<T>): Once<T> => {
    try { deps.log?.({ event: "ai_request", purpose: call.purpose, outcome: o.ok ? said.outcome : o.error, ...said.count, calls, ms: Math.max(0, deps.now() - started) }); } catch { /* a logger never fails a request */ }
    return o;
  };
  const no = (error: GatewayError, retryAfterS: number | null = null) => done({ ok: false, error, retryAfterS });
  const provider = deps.providers[policy.provider];
  if (!provider) return no("provider_not_implemented");
  const refused = provider.refusal(call);
  if (refused) return no(refused === "egress_size" ? "too_large" : "egress_refused");
  const inputTokens = provider.maxInputTokens(call);
  const worst = inputTokens === null ? null : worstCaseMicroUsd({ model: call.model, mode: "standard", inputTokens, maxTokens: call.maxTokens, fallback: false });
  if (worst === null) return no("provider_not_implemented");

  let task: string | null = null;
  const release = async (reason: string, o: Once<T>) => { await deps.ledger.release(task!, reason).catch(() => undefined); return o; };
  try {
    const r = await deps.ledger.reserve(userId, policy.feature, unit);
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
    const value = reply.reply.stopReason === "end_turn" && !reply.reply.toolUse ? read(reply.reply.text) : null;
    if (value === null) return release("invalid_output", no("invalid_output"));
    await deps.ledger.settle(task).catch(() => undefined);
    return done({ ok: true, value });
  } catch {
    const o = no("unavailable");
    return task === null ? o : release("ledger_failed", o);
  }
}
