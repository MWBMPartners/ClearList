import { type Claims, DeletionError, decode, encode, encoder, PROVIDER_TIMEOUT_MS as APPLE_TIMEOUT_MS, sha256, verifyIdToken } from "./oidc.ts";

export { DeletionError, sha256 };

/** `clientID` is the iPhone app's bundle ID; `servicesID`, when set, the Apple
 *  Services ID that Android (and the web) sign in with. Either may be proven. */
export interface AppleConfig { clientID: string; servicesID?: string; teamID: string; keyID: string; privateKey: string; clientSecret?: string }

const APPLE = { provider: "Apple", keysURL: "https://appleid.apple.com/auth/keys", issuers: ["https://appleid.apple.com"] };

/** The Apple clients whose identity tokens prove this account. */
export function appleAudiences(config: AppleConfig): string[] {
  return [config.clientID, config.servicesID ?? ""].filter(Boolean);
}

export function verifyAppleToken(token: string, clientIDs: string | string[], nonce: string | null, fetcher = fetch): Promise<Claims> {
  return verifyIdToken(token, APPLE, typeof clientIDs === "string" ? [clientIDs] : clientIDs, nonce, fetcher);
}

async function clientSecret(config: AppleConfig, clientID: string): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  if (!config.privateKey && config.clientSecret) {
    // Trusted server configuration only. Apple verifies its signature during
    // exchange; reject wrong-client/expired secrets before consuming the code.
    const claims = JSON.parse(new TextDecoder().decode(decode(config.clientSecret.split(".")[1])));
    if (claims.sub !== clientID || claims.aud !== "https://appleid.apple.com" || !Number.isSafeInteger(claims.exp) || claims.exp <= now + 60) throw new Error();
    return config.clientSecret;
  }
  const header = encode(encoder.encode(JSON.stringify({ alg: "ES256", kid: config.keyID })));
  const payload = encode(encoder.encode(JSON.stringify({ iss: config.teamID, iat: now, exp: now + 300, aud: "https://appleid.apple.com", sub: clientID })));
  const pem = config.privateKey.replace(/\\n/g, "\n").replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const key = await crypto.subtle.importKey("pkcs8", Uint8Array.from(atob(pem), c => c.charCodeAt(0)), { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, encoder.encode(`${header}.${payload}`));
  return `${header}.${payload}.${encode(new Uint8Array(signature))}`;
}

/** Apple grants remain in memory only. A consumed code requires fresh reauth
 * if the process dies before successful revocation is durably recorded.
 * `clientID` is the Apple client the code was issued to (the proof's audience). */
export async function revokeAppleGrant(code: string, subject: string, config: AppleConfig, fetcher = fetch,
  clientID = config.clientID): Promise<void> {
  let secret: string;
  try { secret = await clientSecret(config, clientID); }
  catch { throw new DeletionError(500, "Account deletion is not configured. Please contact support.", true); }
  try {
    const common = { client_id: clientID, client_secret: secret };
    const exchange = await fetcher("https://appleid.apple.com/auth/token", {
      method: "POST", signal: AbortSignal.timeout(APPLE_TIMEOUT_MS),
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ ...common, grant_type: "authorization_code", code }),
    });
    if (!exchange.ok) throw new DeletionError(502, "Apple authorization could not be completed. Please authorize again.", true);
    const grant = await exchange.json();
    if (typeof grant.id_token !== "string" || typeof grant.refresh_token !== "string" || !grant.refresh_token) throw new Error();
    const claims = await verifyAppleToken(grant.id_token, clientID, null, fetcher);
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
