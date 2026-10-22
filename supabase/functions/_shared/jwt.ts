/** Reading Supabase access tokens. Never a substitute for verifying them. */

export interface TokenClaims {
  sub?: string;
  role?: string;
  /** Only in tokens Supabase's OAuth 2.1 server issued to a connected app. */
  client_id?: string;
  session_id?: string;
  exp?: number;
}

/** The token's claims, or null when it isn't a well-formed JWT. Unverified:
 *  use only after Supabase Auth has accepted the token. */
export function tokenClaims(jwt: string): TokenClaims | null {
  const part = jwt.split(".")[1];
  if (!part) return null;
  try {
    const base64 = part.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(part.length / 4) * 4, "=");
    const bytes = Uint8Array.from(atob(base64), c => c.charCodeAt(0));
    const claims = JSON.parse(new TextDecoder().decode(bytes));   // UTF-8 (names in metadata)
    return claims && typeof claims === "object" && !Array.isArray(claims) ? claims as TokenClaims : null;
  } catch {
    return null;
  }
}

/** A token a person granted to their own AI app (Settings → Connected AI
 *  apps). Those reach Clearlist only through the mcp function. */
export function isAgentToken(jwt: string): boolean {
  const client = tokenClaims(jwt)?.client_id;
  return typeof client === "string" && client.length > 0;
}
