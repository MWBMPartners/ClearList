import { DeletionError, revokeAppleGrant, sha256, verifyAppleToken, type AppleConfig } from "./apple.ts";
import { json, preflight } from "../_shared/http.ts";

// Structural dependency boundary keeps the production handler testable without
// importing remote SDKs. The entry point supplies the real Supabase client.
export interface DeletionStore {
  find(proof: string): Promise<{ user_id: string | null; phase: string } | null>;
  remember(proof: string, userID: string): Promise<void>;
  finish(proof: string): Promise<void>;
  user(jwt: string): Promise<{ id: string; identities?: { provider: string; identity_data?: { sub?: string } }[] } | null>;
  signOut(jwt: string, userID: string): Promise<void>;
  removeStorage(userID: string): Promise<void>;
  /** Hands items the user added to other owners' shared lists to those owners. */
  handOverSharedItems(userID: string): Promise<void>;
  deleteUser(userID: string): Promise<void>;
}

interface Proof { authorizationCode: string; identityToken: string; nonce: string }
async function body(req: Request): Promise<Proof> {
  const reader = req.body?.getReader();
  if (!reader) throw new DeletionError(409, "Authorize with Apple again to delete your account.", true);
  let text = "";
  let size = 0;
  const decoder = new TextDecoder();
  try {
    while (true) {
      const chunk = await reader.read();
      if (chunk.done) break;
      size += chunk.value.byteLength;
      if (size > 32_768) { await reader.cancel(); throw new Error(); }
      text += decoder.decode(chunk.value, { stream: true });
    }
    text += decoder.decode();
    const value = JSON.parse(text);
    if (!value || Array.isArray(value) || typeof value !== "object") throw new Error();
    for (const name of ["authorizationCode", "identityToken", "nonce"]) {
      if (typeof value[name] !== "string" || !value[name] || value[name].length > 16_384) throw new Error();
    }
    if (value.nonce.length < 16 || value.nonce.length > 256) throw new Error();
    return { authorizationCode: value.authorizationCode, identityToken: value.identityToken, nonce: value.nonce };
  } catch { throw new DeletionError(409, "Authorize with Apple again to delete your account.", true); }
  finally { reader.releaseLock(); }
}

export function createDeletionHandler(store: DeletionStore, config: AppleConfig, fetcher = fetch) {
  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    const jwt = req.headers.get("authorization")?.match(/^Bearer (\S+)$/)?.[1];
    if (!jwt || jwt.length > 16_384) return json({ error: "Sign in to delete your account." }, 401);
    try {
      const proof = await body(req);
      // The digest binds retries to every original credential. No user ID is
      // accepted from the caller; the first request is authorized with getUser.
      const digest = await sha256(JSON.stringify([jwt, proof.authorizationCode, proof.identityToken, proof.nonce]));
      const existing = await store.find(digest);
      if (existing && (existing.phase === "complete" || existing.user_id === null)) {
        return json({ deleted: true }, 200);
      }
      let userID: string;
      if (existing) {
        userID = existing.user_id!;
      } else {
        const user = await store.user(jwt);
        if (!user) return json({ error: "Sign in to delete your account.", retryWithFreshAppleAuthorization: true }, 401);
        if (!config.clientID || (!config.clientSecret && (!config.teamID || !config.keyID || !config.privateKey))) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
        const identity = await verifyAppleToken(proof.identityToken, config.clientID, proof.nonce, fetcher);
        if (!user.identities?.some(item => item.provider === "apple" && item.identity_data?.sub === identity.sub)) {
          throw new DeletionError(409, "Use the Apple account linked to this ClearList account.", true);
        }
        await revokeAppleGrant(proof.authorizationCode, identity.sub, config, fetcher);
        // Store only after revocation succeeds. Failed revocation removes no
        // local/app/cloud data and requires a fresh Apple code on retry.
        await store.remember(digest, user.id);
        userID = user.id;
      }
      // Restrictive RLS denies this user's data access once the saved phase is
      // present. Session revocation and storage cleanup can safely be retried.
      await store.signOut(jwt, userID);
      await store.removeStorage(userID);
      // Before the Auth delete: list_items.user_id cascades from auth.users.
      await store.handOverSharedItems(userID);
      await store.deleteUser(userID);
      await store.finish(digest);
      return json({ deleted: true }, 200);
    } catch (error) {
      if (error instanceof DeletionError) return json({ error: error.message, retryWithFreshAppleAuthorization: error.retryWithFreshAppleAuthorization }, error.status);
      // Never log provider responses, credentials, nonces, or identity data.
      console.error("Account deletion phase failed; retry with the same proof or reauthorize.");
      return json({ error: "Account deletion could not finish. Keep this screen open and try again." }, 500);
    }
  };
}
