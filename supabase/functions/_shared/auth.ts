/** The caller's identity for the bearer-authenticated Edge functions. No remote imports, so tests load it. */

import { error } from "./http.ts";

/** The two service-role calls the stores need; index.ts adapts the real Supabase client to it. */
export interface ServiceClient {
  getUser(jwt: string): Promise<{ data: { user: { id: string; email?: string | null; user_metadata?: Record<string, unknown> | null } | null }; error: unknown }>;
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

/** The user a JWT belongs to, or null when Auth refuses it. */
export async function jwtUser(client: ServiceClient, jwt: string): Promise<{ id: string } | null> {
  const { data, error } = await client.getUser(jwt);
  return error || !data?.user ? null : { id: data.user.id };
}

/** The user a JWT belongs to, with the names Auth already returned for them (their e-mail and any display name in
 *  their metadata): no extra call. Only for finding the caller in text that goes to a model (G-D1, `_shared/pii`). */
export async function jwtUserWithNames(client: ServiceClient, jwt: string): Promise<{ id: string; knownNames: string[] } | null> {
  const { data, error } = await client.getUser(jwt);
  if (error || !data?.user) return null;
  const meta = data.user.user_metadata ?? {};
  const names = [data.user.email, meta.full_name, meta.name, meta.display_name,
    [meta.given_name, meta.family_name].filter((v) => typeof v === "string").join(" ")]
    .filter((v): v is string => typeof v === "string" && v.trim().length > 1 && v.length <= 200);
  return { id: data.user.id, knownNames: [...new Set(names)].slice(0, 5) };
}

/** The request's user, or the 401 to answer with. */
export async function authenticate<U extends { id: string }>(req: Request, user: (jwt: string) => Promise<U | null>):
  Promise<U | Response> {
  const header = req.headers.get("Authorization");
  if (!header?.startsWith("Bearer ")) return error(401, "Missing or malformed Authorization header");
  return await user(header.slice(7)) ?? error(401, "Invalid or expired JWT");
}
