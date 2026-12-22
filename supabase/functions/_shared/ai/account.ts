// The provider turned the ACCOUNT away (its key, its credit): how that is told from a request's own fault, and how the
// operator is told. Small and free of the inbox's code, so the functions that call the provider themselves (receipts, trip
// plans) can use it as the gateway and the worker do.
import { isObject } from "../json.ts";
import { accountFault, fail, type ModelFailure } from "./provider.ts";

/** What an error reply says of itself: the provider's own `error.type`, and whether its sentence is about the account's
 *  money. Only these two leave the body, which can echo the request and is never logged or kept. */
export type ProviderError = { type: string | null; billing: boolean };

export function readProviderError(text: string): ProviderError {
  let body: unknown = null;
  try { body = JSON.parse(text); } catch { /* not JSON: nothing to go on */ }
  const error = isObject(body) && isObject(body.error) ? body.error : null;
  const type = error && typeof error.type === "string" && /^[a-z_]{1,60}$/.test(error.type) ? error.type : null;
  const message = error && typeof error.message === "string" ? error.message.slice(0, 500) : "";
  return { type, billing: /\b(credit|billing|balance|payment|quota)\b/i.test(message) };
}

/** Whether a refused HTTP reply says the provider turned the ACCOUNT away (its key, its credit), for the functions that
 *  call the provider themselves (receipts, trip plans). Reads the body once; nothing of it is kept or logged. */
export async function accountRefused(res: Response): Promise<boolean> {
  let said: ProviderError | null = null;
  try { const text = await res.text(); said = text.length <= 10_000 ? readProviderError(text) : null; } catch { /* the status alone */ }
  return accountFault(failureForStatus(res.status, null, said).error);
}

/** Tells the operator: the shared breaker opens with the reason the inbox and Ask use, which raises the monitor's
 *  `breaker_open` alert and pauses those two; the worker's probe closes it once the provider answers again. What the
 *  calling function answers is its own and unchanged. Never throws. */
export async function reportAccountRefused(rpc: (fn: string, args: Record<string, unknown>) => PromiseLike<{ error: unknown }>, actor: string): Promise<void> {
  try {
    const { error } = await rpc("inbox_set_breaker", { p_open: true, p_actor: actor, p_reason: PROVIDER_ACCOUNT });
    if (error) console.error("The provider's account stop was not recorded");
  } catch { console.error("The provider's account stop was not recorded"); }
}
export const PROVIDER_ACCOUNT = "provider_account";

/** The failure a refused request is. The account's own faults are told from a bad request by the status and the provider's
 *  error type first (401, 402, 403; authentication, permission, billing). An exhausted balance arrives as a plain 400
 *  `invalid_request_error`, the same as a malformed request, so there, and only there, the sentence decides. */
export function failureForStatus(status: number, retryAfter: string | null, error: ProviderError | null = null): ModelFailure {
  const after = retryAfter && /^\d{1,5}$/.test(retryAfter) ? Number(retryAfter) : null;
  const type = error?.type ?? null;
  if (status === 429) return fail("rate_limited", true, after);
  if (status === 408) return fail("timeout", true, after);
  if (status === 401 || status === 403) return fail("unauthorized", false);
  if (type === "authentication_error" || type === "permission_error") return fail("unauthorized", false);
  if (status === 402 || type === "billing_error") return fail("account", false);
  if (status >= 500) return fail("unavailable", true, after);
  if (status === 400 && (type === null || type === "invalid_request_error") && error?.billing === true) return fail("account", false);
  return fail("bad_request", false);
}
