import { releaseURL } from "../../public/release.mjs";
/**
 * Public ClearList client config.
 *
 * The URL and anon key match the iOS app (`SupabaseManager.Config`). The anon
 * key is a public client credential — Row Level Security decides what a
 * signed-in user can read or write. Never put the service-role key here.
 *
 * Override with VITE_SUPABASE_URL / VITE_SUPABASE_ANON_KEY when rotating keys.
 */

export const supabaseUrl =
  import.meta.env.VITE_SUPABASE_URL ?? "https://awflqeelefizohkgcopn.supabase.co";

export const supabaseAnonKey =
  import.meta.env.VITE_SUPABASE_ANON_KEY ??
  "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M"; // gitleaks:allow -- public Supabase anon key; RLS controls access

/** Canonical site. Universal Links are registered for this host. */
export const publicOrigin = import.meta.env.VITE_PUBLIC_ORIGIN ?? "https://clearl1st.mwbm.io";

export const appStoreUrl = releaseURL(import.meta.env.VITE_RELEASE_URL);

export const supportEmail = "feedback@clearlist.app";
