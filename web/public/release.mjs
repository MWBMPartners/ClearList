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

export function inviteToken(value) {
  return typeof value === "string" && /^[A-Za-z0-9_-]{1,200}$/.test(value) ? value : null;
}

export function invitationLink(value) {
  const token = inviteToken(value);
  return token ? `clearlist://joinList?token=${encodeURIComponent(token)}` : null;
}
