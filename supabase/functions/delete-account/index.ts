import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import { createDeletionHandler, type DeletionStore } from "./handler.ts";
import { DeletionError } from "./oidc.ts";

const client = createClient(Deno.env.get("SUPABASE_URL") ?? "", Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "", {
  auth: { persistSession: false, autoRefreshToken: false },
});

const store: DeletionStore = {
  async find(proof) {
    const { data, error } = await client.rpc("clearlist_find_deletion_request", { p_hash: proof });
    if (error) throw error;
    return data[0] ?? null;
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
      for (const object of objects) groups.set(object.bucket_id, [...(groups.get(object.bucket_id) ?? []), object.name]);
      for (const [bucket, names] of groups) {
        const { error: storageError } = await client.storage.from(bucket).remove(names);
        if (storageError) throw storageError;
      }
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

Deno.serve(createDeletionHandler(store, {
  clientID: Deno.env.get("APPLE_CLIENT_ID") ?? "",
  servicesID: Deno.env.get("APPLE_SERVICES_ID") ?? "",
  googleClientIDs: (Deno.env.get("GOOGLE_CLIENT_IDS") ?? "").split(",").map(id => id.trim()).filter(Boolean),
  teamID: Deno.env.get("APPLE_TEAM_ID") ?? "",
  keyID: Deno.env.get("APPLE_KEY_ID") ?? "",
  privateKey: Deno.env.get("APPLE_PRIVATE_KEY") ?? "",
  clientSecret: Deno.env.get("APPLE_CLIENT_SECRET") ?? "",
}));
