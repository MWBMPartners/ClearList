export class DeletionError extends Error {
  status: number;
  retryWithFreshAppleAuthorization: boolean;
  constructor(status: number, message: string, fresh = false) { super(message); this.status = status; this.retryWithFreshAppleAuthorization = fresh; }
}

export interface AppleConfig { clientID: string; teamID: string; keyID: string; privateKey: string; clientSecret?: string }
type Claims = { sub: string; nonce?: string; iss: string; aud: string; exp: number; iat: number };
type AppleKey = JsonWebKey & { kid?: string };
const encoder = new TextEncoder();
// Three sequential Apple calls at most (keys are cached), keeping the worst
// case far below the app's 60 s deletion request timeout.
const APPLE_TIMEOUT_MS = 8_000;

function decode(value: string): Uint8Array<ArrayBuffer> {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new DeletionError(401, "Invalid Apple identity token", true);
  return Uint8Array.from(atob(value.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(value.length / 4) * 4, "=")), c => c.charCodeAt(0));
}
function encode(value: Uint8Array): string {
  return btoa(String.fromCharCode(...value)).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
export async function sha256(value: string): Promise<string> {
  return Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", encoder.encode(value))), b => b.toString(16).padStart(2, "0")).join("");
}

// Apple's signing keys, memoized per isolate and per transport (tests inject
// their own fetcher). Honors Cache-Control max-age (default 1 h, cap 1 day);
// an unknown kid triggers at most one refetch a minute for key rotation.
const appleKeyCache = new WeakMap<typeof fetch, { keys: AppleKey[]; fetchedAt: number; expiresAt: number }>();
async function appleKeys(kid: string, fetcher: typeof fetch): Promise<AppleKey[]> {
  const now = Date.now();
  const cached = appleKeyCache.get(fetcher);
  if (cached && now < cached.expiresAt && (cached.keys.some(key => key.kid === kid) || now - cached.fetchedAt < 60_000)) return cached.keys;
  const response = await fetcher("https://appleid.apple.com/auth/keys", { signal: AbortSignal.timeout(APPLE_TIMEOUT_MS) });
  if (!response.ok) throw new DeletionError(502, "Apple verification is unavailable. Please try again.");
  const keys = (await response.json()).keys;
  if (!Array.isArray(keys)) throw new Error();
  const maxAge = /(?:^|,)\s*max-age=(\d+)/i.exec(response.headers.get("cache-control") ?? "")?.[1];
  appleKeyCache.set(fetcher, { keys, fetchedAt: now, expiresAt: now + Math.min(maxAge === undefined ? 3_600 : Number(maxAge), 86_400) * 1000 });
  return keys;
}

export async function verifyAppleToken(token: string, clientID: string, nonce: string | null, fetcher = fetch): Promise<Claims> {
  try {
    const parts = token.split(".");
    if (parts.length !== 3 || token.length > 16_384) throw new Error();
    const header = JSON.parse(new TextDecoder().decode(decode(parts[0])));
    const claims = JSON.parse(new TextDecoder().decode(decode(parts[1])));
    if (header.alg !== "RS256" || typeof header.kid !== "string") throw new Error();
    const jwk = (await appleKeys(header.kid, fetcher)).find(key => key.kid === header.kid && key.kty === "RSA" && key.alg === "RS256");
    if (!jwk) throw new Error();
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    if (!await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, decode(parts[2]), encoder.encode(`${parts[0]}.${parts[1]}`))) throw new Error();
    const now = Math.floor(Date.now() / 1000);
    if (claims.iss !== "https://appleid.apple.com" || claims.aud !== clientID || typeof claims.sub !== "string" || !claims.sub ||
      !Number.isSafeInteger(claims.exp) || claims.exp <= now || !Number.isSafeInteger(claims.iat) || claims.iat > now + 60 || claims.iat < now - 600) throw new Error();
    if (nonce !== null && claims.nonce !== await sha256(nonce)) throw new Error();
    return claims;
  } catch (error) {
    if (error instanceof DeletionError) throw error;
    throw new DeletionError(401, "Apple verification expired or failed. Please authorize again.", true);
  }
}

async function clientSecret(config: AppleConfig): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  if (!config.privateKey && config.clientSecret) {
    // Trusted server configuration only. Apple verifies its signature during
    // exchange; reject wrong-client/expired secrets before consuming the code.
    const claims = JSON.parse(new TextDecoder().decode(decode(config.clientSecret.split(".")[1])));
    if (claims.sub !== config.clientID || claims.aud !== "https://appleid.apple.com" || !Number.isSafeInteger(claims.exp) || claims.exp <= now + 60) throw new Error();
    return config.clientSecret;
  }
  const header = encode(encoder.encode(JSON.stringify({ alg: "ES256", kid: config.keyID })));
  const payload = encode(encoder.encode(JSON.stringify({ iss: config.teamID, iat: now, exp: now + 300, aud: "https://appleid.apple.com", sub: config.clientID })));
  const pem = config.privateKey.replace(/\\n/g, "\n").replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const key = await crypto.subtle.importKey("pkcs8", Uint8Array.from(atob(pem), c => c.charCodeAt(0)), { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, encoder.encode(`${header}.${payload}`));
  return `${header}.${payload}.${encode(new Uint8Array(signature))}`;
}

/** Apple grants remain in memory only. A consumed code requires fresh reauth
 * if the process dies before successful revocation is durably recorded. */
export async function revokeAppleGrant(code: string, subject: string, config: AppleConfig, fetcher = fetch): Promise<void> {
  let secret: string;
  try { secret = await clientSecret(config); }
  catch { throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true); }
  try {
    const common = { client_id: config.clientID, client_secret: secret };
    const exchange = await fetcher("https://appleid.apple.com/auth/token", {
      method: "POST", signal: AbortSignal.timeout(APPLE_TIMEOUT_MS),
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ ...common, grant_type: "authorization_code", code }),
    });
    if (!exchange.ok) throw new DeletionError(502, "Apple authorization could not be completed. Please authorize again.", true);
    const grant = await exchange.json();
    if (typeof grant.id_token !== "string" || typeof grant.refresh_token !== "string" || !grant.refresh_token) throw new Error();
    const claims = await verifyAppleToken(grant.id_token, config.clientID, null, fetcher);
    if (claims.sub !== subject) throw new DeletionError(409, "Use the Apple account linked to this ClearList account.", true);
    const revoke = await fetcher("https://appleid.apple.com/auth/revoke", {
      method: "POST", signal: AbortSignal.timeout(APPLE_TIMEOUT_MS),
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ ...common, token: grant.refresh_token, token_type_hint: "refresh_token" }),
    });
    if (!revoke.ok) throw new Error();
    await revoke.body?.cancel();
  } catch (error) {
    if (error instanceof DeletionError) throw error;
    throw new DeletionError(502, "Apple access could not be revoked. Please authorize again to retry.", true);
  }
}
