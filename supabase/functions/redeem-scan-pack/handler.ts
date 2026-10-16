import { lookupTransaction, storeConfigured, StoreError, type AppStoreConfig } from "./appstore.ts";
import { json, preflight } from "../_shared/http.ts";

/** clearlist_grant_scan_credits result (see 20261016120000_receipt_scan_billing). */
export type GrantResult =
  | { ok: true; credits_added: number; balance: number; already_redeemed: boolean }
  | { ok: false; error: "unknown_product" | "other_account" | "account_unavailable" };

// Structural dependency boundary: the production handler and store adapter
// run in tests without remote SDK imports. index.ts supplies the real client.
export interface RedeemStore {
  user(jwt: string): Promise<{ id: string } | null>;
  grant(userID: string, transactionID: string, productID: string, environment: "Production" | "Sandbox"): Promise<GrantResult>;
}

export interface ServiceClient {
  getUser(jwt: string): Promise<{ data: { user: { id: string } | null }; error: unknown }>;
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

const count = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0;

export function supabaseRedeemStore(client: ServiceClient): RedeemStore {
  return {
    async user(jwt) {
      const { data, error } = await client.getUser(jwt);
      return error || !data?.user ? null : { id: data.user.id };
    },
    async grant(userID, transactionID, productID, environment) {
      const { data, error } = await client.rpc("clearlist_grant_scan_credits", {
        p_user: userID, p_transaction_id: transactionID, p_product_id: productID, p_environment: environment,
      });
      if (error) throw new Error("Scan credit grant failed");
      const r = (data !== null && typeof data === "object" ? data : {}) as Record<string, unknown>;
      if (r.ok === true && count(r.credits_added) && count(r.balance) && typeof r.already_redeemed === "boolean") {
        return { ok: true, credits_added: r.credits_added, balance: r.balance, already_redeemed: r.already_redeemed };
      }
      if (r.ok === false && (r.error === "unknown_product" || r.error === "other_account" || r.error === "account_unavailable")) {
        return { ok: false, error: r.error };
      }
      throw new Error("Invalid scan credit grant result");
    },
  };
}

function failure(status: number, code: string, message: string): Response {
  return json({ error: message, code }, status);
}

const WRONG_PURCHASE = "This purchase isn't a ClearList scan pack.";
const OTHER_ACCOUNT = "This purchase belongs to a different ClearList account.";

async function transactionID(req: Request): Promise<string | null> {
  const reader = req.body?.getReader();
  if (!reader) return null;
  let text = "";
  let size = 0;
  const decoder = new TextDecoder();
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      size += chunk.value.byteLength;
      if (size > 4_096) { await reader.cancel(); return null; }
      text += decoder.decode(chunk.value, { stream: true });
    }
    text += decoder.decode();
    const value = JSON.parse(text);
    if (value === null || typeof value !== "object" || Array.isArray(value)) return null;
    // StoreKit transaction ids are unsigned 64-bit integers, sent as strings.
    return typeof value.transactionId === "string" && /^[0-9]{1,32}$/.test(value.transactionId) ? value.transactionId : null;
  } catch {
    return null;
  } finally {
    reader.releaseLock();
  }
}

/**
 * POST { transactionId } with the user's JWT. Verifies the StoreKit
 * transaction with the App Store Server API, then grants its product's
 * credits once. Idempotent: a repeat returns 200 with alreadyRedeemed.
 * The app finishes the StoreKit transaction only on 200 (or a terminal
 * 404/409/410); 502/503 mean "keep it and retry later".
 */
export function createRedeemHandler(store: RedeemStore, config: AppStoreConfig, fetcher: typeof fetch = fetch) {
  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    try {
      const jwt = req.headers.get("Authorization")?.match(/^Bearer (\S+)$/)?.[1];
      if (!jwt || jwt.length > 16_384) return json({ error: "Sign in to redeem scan packs." }, 401);
      const user = await store.user(jwt);
      if (!user) return json({ error: "Sign in to redeem scan packs." }, 401);

      const id = await transactionID(req);
      if (!id) return failure(400, "invalid_request", "Expected { \"transactionId\": \"<StoreKit transaction id>\" }.");
      if (!storeConfigured(config)) {
        return failure(503, "store_unconfigured", "Purchases can't be verified right now. Please try again later.");
      }

      const info = await lookupTransaction(id, config, fetcher);
      if (info.transactionId !== id) {
        console.error("App Store Server API returned a different transaction");
        return failure(502, "store_unavailable", "The App Store couldn't be reached. Please try again.");
      }
      if (info.bundleId !== config.bundleID) return failure(409, "wrong_bundle", WRONG_PURCHASE);
      // appAccountToken is set by the app to the Supabase user id at purchase.
      if (typeof info.appAccountToken !== "string" || info.appAccountToken.toLowerCase() !== user.id.toLowerCase()) {
        return failure(409, "other_account", OTHER_ACCOUNT);
      }
      if (info.type !== "Consumable" || typeof info.productId !== "string") return failure(409, "wrong_product", WRONG_PURCHASE);
      if (info.revocationDate !== undefined && info.revocationDate !== null) {
        return failure(410, "revoked", "This purchase was refunded or revoked.");
      }
      if (info.environment !== "Production" && info.environment !== "Sandbox") return failure(409, "wrong_environment", WRONG_PURCHASE);

      const granted = await store.grant(user.id, id, info.productId, info.environment);
      if (!granted.ok) {
        if (granted.error === "account_unavailable") return json({ error: "Account unavailable" }, 403);
        if (granted.error === "other_account") return failure(409, "other_account", OTHER_ACCOUNT);
        return failure(409, "wrong_product", WRONG_PURCHASE);
      }
      return json({ creditsAdded: granted.credits_added, scanCredits: granted.balance, alreadyRedeemed: granted.already_redeemed });
    } catch (error) {
      if (error instanceof StoreError) return failure(error.status, error.code, error.message);
      // Never log tokens, keys or Apple payloads.
      console.error("Scan pack redemption failed");
      return json({ error: "Your purchase couldn't be added yet. It will be retried automatically." }, 500);
    }
  };
}
