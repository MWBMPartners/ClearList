import { inviteToken } from "../../public/release.mjs";
import { publicOrigin, supabaseUrl } from "./config";

/** Share-the-app link. Opens ClearList, then the App Store if it is not installed. */
export function appShareURL(origin = publicOrigin): string {
  return new URL("/get", origin).toString();
}

/** Browser join URL. On clearl1st.mwbm.io this is also the Universal Link. */
export function webJoinURL(token: string, origin = publicOrigin): string {
  const url = new URL("/join", origin);
  url.searchParams.set("token", token);
  return url.toString();
}

/**
 * HTTPS invite that is tappable in iMessage / WhatsApp today.
 * Opens the `join` Edge Function, which launches the app (and, once deployed
 * with the Session 21 update, also links back to the website).
 */
export function appBounceJoinURL(token: string): string {
  const url = new URL("/functions/v1/join", supabaseUrl);
  url.searchParams.set("token", token);
  return url.toString();
}

export function appDeepLink(token: string): string {
  return `clearlist://joinList?token=${encodeURIComponent(token)}`;
}

/** Opens the app with no list attached. Used by the share-the-app page. */
export function appHomeLink(): string {
  return "clearlist://";
}

export function isAppleMobile(userAgent: string): boolean {
  return /iPhone|iPad|iPod/i.test(userAgent);
}

/** Pulls an invite token out of /join?token= or clearlist://joinList?token=. */
export function tokenFromLocation(href: string): string | null {
  let url: URL;
  try {
    url = new URL(href);
  } catch {
    return null;
  }
  const scheme = url.protocol.replace(":", "").toLowerCase();
  const host = url.hostname.toLowerCase();
  const isWebJoin =
    scheme === "https" && (host === "clearl1st.mwbm.io" || host === "www.clearl1st.mwbm.io") &&
    (url.pathname === "/join" || url.pathname === "/join/");
  const isAppJoin = scheme === "clearlist" && host === "joinlist";
  if (!isWebJoin && !isAppJoin) return null;
  const token = url.searchParams.get("token")?.trim() ?? "";
  return inviteToken(token);
}

export function randomToken(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

/** UTC timestamp without a '+' so it is safe inside a PostgREST query string. */
export function stamp(date = new Date()): string {
  return date.toISOString().replace(/\.\d{3}Z$/, "Z");
}
