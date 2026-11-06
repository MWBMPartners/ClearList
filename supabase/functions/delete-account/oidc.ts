/** OpenID identity tokens (Apple and Google): signing keys, signature and claims. */

export class DeletionError extends Error {
  status: number;
  retryWithFreshAppleAuthorization: boolean;
  constructor(status: number, message: string, fresh = false) { super(message); this.status = status; this.retryWithFreshAppleAuthorization = fresh; }
}

export type Claims = { sub: string; nonce?: string; iss: string; aud: string; exp: number; iat: number };
type SigningKey = JsonWebKey & { kid?: string };
export const encoder = new TextEncoder();
// Three sequential provider calls at most (keys are cached), keeping the worst
// case far below the app's 60 s deletion request timeout.
export const PROVIDER_TIMEOUT_MS = 8_000;

export function decode(value: string): Uint8Array<ArrayBuffer> {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new DeletionError(401, "Invalid identity token", true);
  return Uint8Array.from(atob(value.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(value.length / 4) * 4, "=")), c => c.charCodeAt(0));
}
export function encode(value: Uint8Array): string {
  return btoa(String.fromCharCode(...value)).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
export async function sha256(value: string): Promise<string> {
  return Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(value))), b => b.toString(16).padStart(2, "0")).join("");
}

// Each provider's signing keys, memoized per isolate and per transport (tests
// inject their own fetcher). Honors Cache-Control max-age (default 1 h, cap 1
// day); an unknown kid triggers at most one refetch a minute for key rotation.
type CachedKeys = { keys: SigningKey[]; fetchedAt: number; expiresAt: number };
const keyCache = new WeakMap<typeof fetch, Map<string, CachedKeys>>();
async function signingKeys(url: string, kid: string, provider: string, fetcher: typeof fetch): Promise<SigningKey[]> {
  const now = Date.now();
  const byURL = keyCache.get(fetcher) ?? new Map<string, CachedKeys>();
  keyCache.set(fetcher, byURL);
  const cached = byURL.get(url);
  if (cached && now < cached.expiresAt && (cached.keys.some(key => key.kid === kid) || now - cached.fetchedAt < 60_000)) return cached.keys;
  const response = await fetcher(url, { signal: AbortSignal.timeout(PROVIDER_TIMEOUT_MS) });
  if (!response.ok) throw new DeletionError(502, `${provider} verification is unavailable. Please try again.`);
  const keys = (await response.json()).keys;
  if (!Array.isArray(keys)) throw new Error();
  const maxAge = /(?:^|,)\s*max-age=(\d+)/i.exec(response.headers.get("cache-control") ?? "")?.[1];
  byURL.set(url, { keys, fetchedAt: now, expiresAt: now + Math.min(maxAge === undefined ? 3_600 : Number(maxAge), 86_400) * 1000 });
  return keys;
}

export interface Issuer {
  /** "Apple" or "Google", for messages. */
  provider: string;
  keysURL: string;
  issuers: string[];
}

/** A fresh identity token from `issuer` for one of `audiences`: RS256 signed by
 *  its published keys, unexpired, issued within ten minutes, carrying
 *  SHA-256(`nonce`) unless `nonce` is null. */
export async function verifyIdToken(token: string, issuer: Issuer, audiences: string[], nonce: string | null,
  fetcher: typeof fetch = fetch): Promise<Claims> {
  try {
    const parts = token.split(".");
    if (parts.length !== 3 || token.length > 16_384) throw new Error();
    const header = JSON.parse(new TextDecoder().decode(decode(parts[0])));
    const claims = JSON.parse(new TextDecoder().decode(decode(parts[1])));
    if (header.alg !== "RS256" || typeof header.kid !== "string") throw new Error();
    const jwk = (await signingKeys(issuer.keysURL, header.kid, issuer.provider, fetcher))
      .find(key => key.kid === header.kid && key.kty === "RSA" && key.alg === "RS256");
    if (!jwk) throw new Error();
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    if (!await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, decode(parts[2]), encoder.encode(`${parts[0]}.${parts[1]}`))) throw new Error();
    const now = Math.floor(Date.now() / 1000);
    if (!issuer.issuers.includes(claims.iss) || !audiences.includes(claims.aud) || typeof claims.sub !== "string" || !claims.sub ||
      !Number.isSafeInteger(claims.exp) || claims.exp <= now || !Number.isSafeInteger(claims.iat) || claims.iat > now + 60 || claims.iat < now - 600) throw new Error();
    if (nonce !== null && claims.nonce !== await sha256(nonce)) throw new Error();
    return claims;
  } catch (error) {
    if (error instanceof DeletionError) throw error;
    throw new DeletionError(401, `${issuer.provider} verification expired or failed. Please authorize again.`, true);
  }
}
