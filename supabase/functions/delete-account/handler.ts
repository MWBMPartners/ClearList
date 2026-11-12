import { appleAudiences, DeletionError, revokeAppleGrant, sha256, verifyAppleToken, type AppleConfig } from "./apple.ts";
import { verifyGoogleToken } from "./google.ts";
import { json, postHandler, readJson } from "../_shared/http.ts";

type DeletionUser = { id: string; identities?: { provider: string; identity_data?: { sub?: string } }[] };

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
  user(jwt: string): Promise<DeletionUser | null>;
  signOut(jwt: string, userID: string): Promise<void>;
  removeStorage(userID: string): Promise<void>;
  /** Hands items the user added to other owners' shared lists to those owners. */
  handOverSharedItems(userID: string): Promise<void>;
  /** Leaves the user's places on other people's bills as unnamed former members (clearlist_release_bills). */
  releaseBills(userID: string): Promise<void>;
  deleteUser(userID: string): Promise<void>;
}

/** An Auth error: only its HTTP status is read. */
type AuthFailure = { status?: number } | null;

/** The supabase-js calls the store makes, so index.ts passes the service-role client as it is. */
export interface DeletionClient {
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
  from(table: string): {
    upsert(row: Record<string, unknown>, options: { onConflict: string; ignoreDuplicates: boolean }): PromiseLike<{ error: unknown }>;
    update(row: Record<string, unknown>): { eq(column: string, value: string): PromiseLike<{ error: unknown }> };
  };
  auth: {
    getUser(jwt: string): PromiseLike<{ data: { user: DeletionUser | null }; error: AuthFailure }>;
    admin: {
      signOut(jwt: string, scope: "global"): PromiseLike<{ error: AuthFailure }>;
      deleteUser(id: string, shouldSoftDelete: boolean): PromiseLike<{ error: AuthFailure }>;
    };
  };
  storage: { from(bucket: string): { remove(paths: string[]): PromiseLike<{ error: unknown }> } };
}

export function supabaseDeletionStore(client: DeletionClient): DeletionStore {
  return {
    async find(proof) {
      const { data, error } = await client.rpc("clearlist_find_deletion_request", { p_hash: proof });
      if (error) throw error;
      return (data as { user_id: string | null; phase: string }[])[0] ?? null;
    },
    async remember(proof, userID) {
      // "apple_revoked" predates Google proofs: it means the proof is verified (and
      // any Apple grant revoked) and cleanup is pending, for every provider.
      const { error } = await client.from("clearlist_account_deletions").upsert({ request_hash: proof, user_id: userID, phase: "apple_revoked" }, { onConflict: "request_hash", ignoreDuplicates: true });
      if (error) throw error;
    },
    async finish(proof) {
      const { error } = await client.from("clearlist_account_deletions").update({ phase: "complete", user_id: null }).eq("request_hash", proof);
      if (error) throw error;
    },
    async user(jwt) {
      const { data, error } = await client.auth.getUser(jwt);
      if (error) {
        if (error.status === 401 || error.status === 403 || error.status === 404) return null;
        throw error;
      }
      return data.user;
    },
    async signOut(jwt, userID) {
      const { error } = await client.auth.admin.signOut(jwt, "global");
      if (error && error.status !== 404 && error.status !== 401) throw error;
      // An expired original JWT cannot authorize Auth's sign-out endpoint. The
      // service-only fallback requires a durable, Apple-revoked deletion job.
      // Also closes sessions created concurrently with the first sign-out call.
      const result = await client.rpc("clearlist_revoke_deletion_sessions", { p_user: userID });
      if (result.error) throw result.error;
    },
    async removeStorage(userID) {
      // Enumerate only storage owned by this authenticated account. Delete via
      // Storage API, never SQL metadata deletion (which leaves orphaned blobs).
      for (let batch = 0; batch < 20; batch++) {
        const { data, error } = await client.rpc("clearlist_deletion_storage", { p_user: userID });
        if (error) throw error;
        const objects = data as { bucket_id: string; name: string }[];
        if (!objects.length) return;
        const groups = new Map<string, string[]>();
        for (const object of objects) {
          const names = groups.get(object.bucket_id);
          if (names) names.push(object.name); else groups.set(object.bucket_id, [object.name]);
        }
        // Buckets are independent: remove them together. Any failure fails the batch.
        await Promise.all([...groups].map(async ([bucket, names]) => {
          const { error: storageError } = await client.storage.from(bucket).remove(names);
          if (storageError) throw storageError;
        }));
      }
      throw new DeletionError(502, "Your photos are still being removed. Please try again to finish deletion.");
    },
    async handOverSharedItems(userID) {
      const { error } = await client.rpc("clearlist_handover_shared_items", { p_user: userID });
      if (error) throw error;
    },
    async releaseBills(userID) {
      const { error } = await client.rpc("clearlist_release_bills", { p_user: userID });
      if (error) throw error;
    },
    async deleteUser(userID) {
      const { error } = await client.auth.admin.deleteUser(userID, false);
      if (error && error.status !== 404) throw error;
    },
  };
}

/** Apple (the iPhone app's request; no `provider`): a fresh authorization code
 *  to revoke and its identity token. Google (Android): `provider: "google"`, a
 *  fresh identity token. `authorizationCode` is "" for Google. */
interface Proof { provider: "apple" | "google"; authorizationCode: string; identityToken: string; nonce: string }
const reauthorize = (provider: string) => provider === "google"
  ? "Sign in with Google again to delete your account." : "Authorize with Apple again to delete your account.";
async function body(req: Request): Promise<Proof> {
  let provider = "apple";
  try {
    const value = await readJson(req, 32_768) as Record<string, string> | null;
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
}

export function createDeletionHandler(store: DeletionStore, config: DeletionConfig, fetcher = fetch) {
  // Read once: the configuration can't change while the function runs.
  const appleConfigured = !!config.clientID && (!!config.clientSecret || (!!config.teamID && !!config.keyID && !!config.privateKey));
  const googleConfigured = !!config.googleClientIDs?.length;
  return postHandler(async req => {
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
          if (!googleConfigured) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
          const identity = await verifyGoogleToken(proof.identityToken, config.googleClientIDs!, proof.nonce, fetcher);
          if (!user.identities?.some(item => item.provider === "google" && item.identity_data?.sub === identity.sub)) {
            throw new DeletionError(409, "Use the Google account linked to this ClearList account.", true);
          }
        } else {
          if (!appleConfigured) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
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
      // Also before the Auth delete: others' bills keep the user's places,
      // unnamed, so their splits still add up (20261107160000_bills).
      await store.releaseBills(userID);
      await store.deleteUser(userID);
      await store.finish(digest);
      return json({ deleted: true }, 200);
    } catch (error) {
      if (error instanceof DeletionError) return json({ error: error.message, retryWithFreshAppleAuthorization: error.retryWithFreshAppleAuthorization }, error.status);
      // Never log provider responses, credentials, nonces, or identity data.
      console.error("Account deletion phase failed; retry with the same proof or reauthorize.");
      return json({ error: "Account deletion could not finish. Keep this screen open and try again." }, 500);
    }
  });
}
