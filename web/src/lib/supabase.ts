import { createClient } from "@supabase/supabase-js";
import { sessionStorageKey, supabaseAnonKey, supabaseUrl } from "./config";

// Loaded on demand only, to sign out a legacy browser session.
export const supabase = createClient(supabaseUrl, supabaseAnonKey, {
  auth: {
    storageKey: sessionStorageKey,
    persistSession: true,
    autoRefreshToken: false,
    detectSessionInUrl: false,
    flowType: "pkce",
  },
});
