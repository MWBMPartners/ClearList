/**
 * The connected-AI consent page's rules (see pages/ConsentPage.tsx).
 *
 * Supabase's OAuth server doesn't issue custom scopes yet, so the permissions
 * the person ticks here are saved with ai_set_client_permissions before the
 * request is approved. The database then allows an app only what both these
 * permissions and each list's own AI setting allow.
 */

export type Permission = "lists:read" | "items:complete" | "items:note";

export const PERMISSIONS: { id: Permission; title: string; detail: string; required?: boolean }[] = [
  { id: "lists:read", required: true, title: "See your AI-enabled lists",
    detail: "Their names, items, notes and the brief you wrote for each." },
  { id: "items:complete", title: "Tick off items and save results",
    detail: "On lists you've set to \"Can tick off\". It can also ask you questions and hand items back." },
  { id: "items:note", title: "Add notes to items",
    detail: "On lists you've set to \"Can tick off & add notes\". Notes are only ever added, never changed." },
];

/** What to save: always reading, plus what was ticked, in a stable order.
 *  With `writes` false (an unrecognised app not yet confirmed), reading only. */
export function grantedPermissions(ticked: Iterable<Permission>, writes = true): Permission[] {
  const chosen = new Set<Permission>(writes ? ticked : []);
  chosen.add("lists:read");
  return PERMISSIONS.map(p => p.id).filter(id => chosen.has(id));
}

/**
 * Who is asking, as far as ClearList can tell. Any website can register an
 * app with Supabase Auth and call it "Claude", so the app's own name is only
 * ever shown as its claim. The database (ai_consent_details) decides from
 * Supabase Auth's records:
 *   - verified: every place the app can send you back to belongs to a known
 *     AI app (or the app was registered by ClearList itself);
 *   - local: it only ever sends you back to this computer;
 *   - unknown: anything else, or when that check couldn't run.
 */
export type AppIdentity =
  | { kind: "verified"; name: string; host: string | null }
  | { kind: "local"; claimedName: string; host: string | null }
  | { kind: "unknown"; claimedName: string; host: string | null };

/** What Supabase Auth's getAuthorizationDetails said (the app's own claims). */
export type AuthorizationRequest = { clientID: string; name: unknown; redirectURI: unknown };

const hostname = (host: string) => host.toLowerCase().replace(/:\d*$/, "");
const text = (value: unknown) => (typeof value === "string" && value.trim() ? value : null);

/** Combines the request with the database's check (`server`: ai_consent_details,
 *  or null when it failed or doesn't exist yet, which means "unknown"). */
export function appIdentity(server: unknown, request: AuthorizationRequest): AppIdentity {
  const checked = server && typeof server === "object" ? server as Record<string, unknown> : {};
  // Where the browser will really go after Allow.
  const browserHost = redirectHost(request.redirectURI);
  const serverHost = text(checked.redirect_host);
  const host = browserHost ?? serverHost;
  const claimedName = appName(text(checked.claimed_name) ?? request.name);
  const sameRequest = text(checked.client_id) === null || checked.client_id === request.clientID;
  const sameHost = !browserHost || !serverHost || hostname(browserHost) === hostname(serverHost);
  const verifiedName = text(checked.verified_name);
  if (checked.verified === true && verifiedName && sameRequest && sameHost) {
    return { kind: "verified", name: appName(verifiedName), host };
  }
  const local = !!browserHost && ["localhost", "127.0.0.1"].includes(hostname(browserHost));
  if (checked.local === true && local && sameRequest) return { kind: "local", claimedName, host };
  return { kind: "unknown", claimedName, host };
}

/** The page's heading: only a verified name is ever shown as the app's. */
export function consentHeading(identity: AppIdentity): string {
  switch (identity.kind) {
    case "verified": return `${identity.name} wants to connect to your ClearList`;
    case "local": return "An app on this computer wants to connect";
    case "unknown": return "An app ClearList doesn't recognise wants to connect";
  }
}

/** An unrecognised app needs "I started connecting from … myself" ticked
 *  before Allow, and before it may tick off items or add notes. */
export function needsConfirmation(identity: AppIdentity): boolean {
  return identity.kind === "unknown";
}

export function canAllow(identity: AppIdentity, confirmed: boolean): boolean {
  return !needsConfirmation(identity) || confirmed;
}

/** The ai_set_client_permissions arguments for Allow. `legacy`: the database
 *  predates ai_consent_details (no p_confirm_unverified either). The database
 *  works out the app's name itself; p_client_name only matters on a database
 *  that can't read Supabase Auth's records. */
export function permissionsRequest(request: AuthorizationRequest, identity: AppIdentity, ticked: Iterable<Permission>,
  confirmed: boolean, legacy = false) {
  const writes = canAllow(identity, confirmed);
  return {
    p_client_id: request.clientID,
    p_client_name: identity.kind === "verified" ? identity.name : identity.claimedName,
    p_scopes: grantedPermissions(ticked, writes),
    ...(legacy ? {} : { p_confirm_unverified: needsConfirmation(identity) && confirmed }),
  };
}

/** A failed call because the function doesn't exist (yet) on this database. */
export function isMissingFunction(error: unknown, status?: number): boolean {
  return status === 404 || (!!error && typeof error === "object" && (error as { code?: unknown }).code === "PGRST202");
}

/** The authorization request id Supabase Auth put in the URL, if it looks like one. */
export function authorizationID(search: string): string | null {
  const value = new URLSearchParams(search).get("authorization_id")?.trim() ?? "";
  return /^[A-Za-z0-9_-]{8,200}$/.test(value) ? value : null;
}

/** Only ever leave this page for an http(s) URL Supabase Auth handed back. */
export function safeRedirect(url: unknown): string | null {
  if (typeof url !== "string") return null;
  try {
    const parsed = new URL(url);
    return parsed.protocol === "https:" || (parsed.protocol === "http:" && ["localhost", "127.0.0.1"].includes(parsed.hostname))
      ? parsed.toString() : null;
  } catch {
    return null;
  }
}

/** Where the app sends the person after Allow: the only part of the request
 *  Supabase checks against what the app registered. */
export function redirectHost(uri: unknown): string | null {
  if (typeof uri !== "string") return null;
  try {
    const { host, protocol } = new URL(uri);
    return protocol === "https:" || protocol === "http:" ? host : null;
  } catch {
    return null;
  }
}

/** A short, safe name for the requesting app. */
export function appName(name: unknown): string {
  const text = typeof name === "string" ? name.replace(/\s+/g, " ").trim() : "";
  return text ? text.slice(0, 80) : "An AI app";
}
