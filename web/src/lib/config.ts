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

/** Where supabase-js keeps a browser session (its default key for this project URL). */
export const sessionStorageKey = `sb-${new URL(supabaseUrl).hostname.split(".")[0]}-auth-token`;

export const appStoreUrl = releaseURL(import.meta.env.VITE_RELEASE_URL);

/** Numeric App Store id. Leave this empty until the app is listed. Do not use a placeholder. */
export const APP_STORE_ID = "";

/** Badge link for APP_STORE_ID. Null when the id is empty or not a real App Store id, so no badge is shown. */
export function appStoreBadgeUrl(id: string = APP_STORE_ID): string | null {
  if (!id) return null;
  try { return releaseURL(`https://apps.apple.com/app/id${id}`); }
  catch { return null; }
}

export const supportEmail = "feedback@clearlist.app";

/**
 * The developer named on the privacy and account-deletion pages. Google Play
 * wants it to match the developer name on the Play listing, and Apple the
 * seller on the App Store: change it here if the account names differ.
 */
export const developerName = "MWBM Partners Ltd";

/**
 * The app's name as the React pages show it, and as it is listed on Google Play
 * and the App Store. The standalone pages (`public/*.html`) and `index.html`'s
 * title and meta tags spell it out too: change those with it.
 */
export const appName = "ClearList";
