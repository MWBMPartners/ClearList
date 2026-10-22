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

/** What to save: always reading, plus what was ticked, in a stable order. */
export function grantedPermissions(ticked: Iterable<Permission>): Permission[] {
  const chosen = new Set<Permission>(ticked);
  chosen.add("lists:read");
  return PERMISSIONS.map(p => p.id).filter(id => chosen.has(id));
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
