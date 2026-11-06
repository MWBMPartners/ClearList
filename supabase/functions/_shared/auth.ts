/** The caller's identity for the bearer-authenticated Edge functions. No remote imports, so tests load it. */

import { error } from "./http.ts";

/** The two service-role calls the stores need; index.ts adapts the real Supabase client to it. */
export interface ServiceClient {
  getUser(jwt: string): Promise<{ data: { user: { id: string } | null }; error: unknown }>;
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

/** The user a JWT belongs to, or null when Auth refuses it. */
export async function jwtUser(client: ServiceClient, jwt: string): Promise<{ id: string } | null> {
  const { data, error } = await client.getUser(jwt);
  return error || !data?.user ? null : { id: data.user.id };
}

/** The request's user, or the 401 to answer with. */
export async function authenticate(req: Request, user: (jwt: string) => Promise<{ id: string } | null>):
  Promise<{ id: string } | Response> {
  const header = req.headers.get("Authorization");
  if (!header?.startsWith("Bearer ")) return error(401, "Missing or malformed Authorization header");
  return await user(header.slice(7)) ?? error(401, "Invalid or expired JWT");
}
