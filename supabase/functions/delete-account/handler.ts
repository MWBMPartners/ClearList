import { DeletionError, revokeAppleGrant, sha256, verifyAppleToken, type AppleConfig } from "./apple.ts";
import { json, postHandler, readJson } from "../_shared/http.ts";

type DeletionUser = { id: string; identities?: { provider: string; identity_data?: { sub?: string } }[] };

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
    async deleteUser(userID) {
      const { error } = await client.auth.admin.deleteUser(userID, false);
      if (error && error.status !== 404) throw error;
    },
  };
}

interface Proof { authorizationCode: string; identityToken: string; nonce: string }
async function body(req: Request): Promise<Proof> {
  try {
    const value = await readJson(req, 32_768) as Record<string, string> | null;
    if (!value || Array.isArray(value) || typeof value !== "object") throw new Error();
    for (const name of ["authorizationCode", "identityToken", "nonce"]) {
      if (typeof value[name] !== "string" || !value[name] || value[name].length > 16_384) throw new Error();
    }
    if (value.nonce.length < 16 || value.nonce.length > 256) throw new Error();
    return { authorizationCode: value.authorizationCode, identityToken: value.identityToken, nonce: value.nonce };
  } catch { throw new DeletionError(409, "Authorize with Apple again to delete your account.", true); }
}

export function createDeletionHandler(store: DeletionStore, config: AppleConfig, fetcher = fetch) {
  const configured = !!config.clientID && (!!config.clientSecret || (!!config.teamID && !!config.keyID && !!config.privateKey));
  return postHandler(async req => {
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
        if (!configured) throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true);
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
  });
}
