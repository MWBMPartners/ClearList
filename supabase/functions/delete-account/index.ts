import { serviceClient } from "../_shared/supabase.ts";
import { createDeletionHandler, supabaseDeletionStore } from "./handler.ts";

Deno.serve(createDeletionHandler(supabaseDeletionStore(serviceClient), {
  clientID: Deno.env.get("APPLE_CLIENT_ID") ?? "",
  teamID: Deno.env.get("APPLE_TEAM_ID") ?? "",
  keyID: Deno.env.get("APPLE_KEY_ID") ?? "",
  privateKey: Deno.env.get("APPLE_PRIVATE_KEY") ?? "",
  clientSecret: Deno.env.get("APPLE_CLIENT_SECRET") ?? "",
}));
