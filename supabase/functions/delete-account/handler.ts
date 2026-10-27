import { appleAudiences, DeletionError, revokeAppleGrant, sha256, verifyAppleToken, type AppleConfig } from "./apple.ts";
import { verifyGoogleToken } from "./google.ts";
import { json, preflight } from "../_shared/http.ts";

/** Apple's settings, plus the Google client IDs Android signs in with (empty:
 *  Google-only accounts can't be deleted here yet). */
export interface DeletionConfig extends AppleConfig {
  googleClientIDs?: string[];
}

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

/** Apple (the iPhone app's request; no `provider`): a fresh authorization code
 *  to revoke and its identity token. Google (Android): `provider: "google"`, a
 *  fresh identity token. `authorizationCode` is "" for Google. */
interface Proof { provider: "apple" | "google"; authorizationCode: string; identityToken: string; nonce: string }
const reauthorize = (provider: string) => provider === "google"
  ? "Sign in with Google again to delete your account." : "Authorize with Apple again to delete your account.";
async function body(req: Request): Promise<Proof> {
  const reader = req.body?.getReader();
  if (!reader) throw new DeletionError(409, reauthorize("apple"), true);
  let provider = "apple";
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
    if (value.provider === "google") provider = "google";
    else if (value.provider !== undefined && value.provider !== "apple") throw new Error();
    for (const name of provider === "google" ? ["identityToken", "nonce"] : ["authorizationCode", "identityToken", "nonce"]) {
      if (typeof value[name] !== "string" || !value[name] || value[name].length > 16_384) throw new Error();
    }
    if (value.nonce.length < 16 || value.nonce.length > 256) throw new Error();
    return { provider: provider as Proof["provider"], authorizationCode: provider === "google" ? "" : value.authorizationCode,
             identityToken: value.identityToken, nonce: value.nonce };
  } catch { throw new DeletionError(409, reauthorize(provider), true); }
  finally { reader.releaseLock(); }
}

export function createDeletionHandler(store: DeletionStore, config: DeletionConfig, fetcher = fetch) {
  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    const jwt = req.headers.get("authorization")?.match(/^Bearer (\S+)$/)?.[1];
    if (!jwt || jwt.length > 16_384) return json({ error: "Sign in to delete your account." }, 401);
    try {
      const proof = await body(req);
      // The digest binds retries to every original credential. No user ID is
      // accepted from the caller; the first request is authorized with getUser.
      // Apple's tuple is unchanged so iPhone retries from before Google existed still match.
      const digest = await sha256(JSON.stringify(proof.provider === "google"
        ? [jwt, "google", proof.identityToken, proof.nonce]
        : [jwt, proof.authorizationCode, proof.identityToken, proof.nonce]));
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
        if (proof.provider === "google") {
          if (!config.googleClientIDs?.length) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
          const identity = await verifyGoogleToken(proof.identityToken, config.googleClientIDs, proof.nonce, fetcher);
          if (!user.identities?.some(item => item.provider === "google" && item.identity_data?.sub === identity.sub)) {
            throw new DeletionError(409, "Use the Google account linked to this ClearList account.", true);
          }
        } else {
          if (!config.clientID || (!config.clientSecret && (!config.teamID || !config.keyID || !config.privateKey))) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
          const identity = await verifyAppleToken(proof.identityToken, appleAudiences(config), proof.nonce, fetcher);
          if (!user.identities?.some(item => item.provider === "apple" && item.identity_data?.sub === identity.sub)) {
            throw new DeletionError(409, "Use the Apple account linked to this ClearList account.", true);
          }
          // Revoked with the Apple client the proof came from: the iPhone app or Android's Services ID.
          await revokeAppleGrant(proof.authorizationCode, identity.sub, config, fetcher, identity.aud);
        }
        // Store only after the proof (and any Apple revocation) succeeds. A
        // failure removes no local/app/cloud data and needs fresh proof on retry.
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
