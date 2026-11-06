/** The service-role Supabase client, for the functions' index.ts entry points only (handlers stay SDK-free). */

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.117.2";
import type { ServiceClient } from "./auth.ts";

export const serviceClient = createClient(Deno.env.get("SUPABASE_URL") ?? "", Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "", {
  auth: { persistSession: false, autoRefreshToken: false },
});

export const serviceAdapter: ServiceClient = {
  getUser: jwt => serviceClient.auth.getUser(jwt),
  rpc: (fn, args) => serviceClient.rpc(fn, args),
};
