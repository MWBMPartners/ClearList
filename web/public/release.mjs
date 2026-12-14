/** The only permitted off-site installation destinations. No redirect URLs. */
export function releaseURL(value, required = false) {
  if (!value) {
    if (required) throw new Error("VITE_RELEASE_URL is required for a live deployment.");
    return null;
  }
  let url;
  try { url = new URL(value); } catch { throw new Error("Invalid VITE_RELEASE_URL."); }
  const safe = url.protocol === "https:" && !url.username && !url.password && !url.port && !url.search && !url.hash && (
    (url.hostname === "apps.apple.com" && /^\/(?:[a-z]{2}\/)?app\/(?:[^/]+\/)?id[1-9]\d+\/?$/.test(url.pathname)) ||
    (url.hostname === "testflight.apple.com" && /^\/join\/[A-Za-z0-9]{8}$/.test(url.pathname))
  );
  if (!safe) throw new Error("VITE_RELEASE_URL must be a real HTTPS App Store or TestFlight invitation URL.");
  return url.href;
}

/** The Android app's package name (its Play listing and App Links). */
export const ANDROID_PACKAGE = "com.mwbm.clearlist";

/** The Google Play listing, and nothing else: https://play.google.com/store/apps/details?id=<package>. */
export function androidReleaseURL(value) {
  if (!value) return null;
  let url;
  try { url = new URL(value); } catch { throw new Error("Invalid VITE_ANDROID_RELEASE_URL."); }
  const safe = url.protocol === "https:" && !url.username && !url.password && !url.port && !url.hash &&
    url.hostname === "play.google.com" && url.pathname === "/store/apps/details" &&
    [...url.searchParams.keys()].join() === "id" && url.searchParams.get("id") === ANDROID_PACKAGE;
  if (!safe) throw new Error("VITE_ANDROID_RELEASE_URL must be ClearList's Google Play listing URL.");
  return url.href;
}

/** Digital Asset Links (/.well-known/assetlinks.json) letting the Android app
 *  open /join and /get links, from its signing certificates' SHA-256
 *  fingerprints ("AA:BB:…", comma-separated). Null when none are configured. */
export function assetLinks(fingerprints) {
  const list = (fingerprints ?? "").split(",").map(f => f.trim().toUpperCase()).filter(Boolean);
  if (!list.length) return null;
  if (!list.every(f => /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/.test(f))) {
    throw new Error("ANDROID_CERT_SHA256 must be SHA-256 certificate fingerprints (AA:BB:…, comma-separated).");
  }
  return [{ relation: ["delegate_permission/common.handle_all_urls"],
            target: { namespace: "android_app", package_name: ANDROID_PACKAGE, sha256_cert_fingerprints: list } }];
}

export function inviteToken(value) {
  // `$` matches before a trailing newline, so the match has to cover the whole string.
  if (typeof value !== "string" || /[\r\n]/.test(value)) return null;
  return /^[A-Za-z0-9_-]{1,200}$/.test(value) ? value : null;
}

export function invitationLink(value) {
  const token = inviteToken(value);
  return token ? `clearlist://joinList?token=${encodeURIComponent(token)}` : null;
}
