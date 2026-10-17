/** Apple Push Notification service: token-based auth (ES256) and alert sends. */

export interface ApnsConfig {
  teamID: string;
  keyID: string;
  /** The .p8 key's PEM, with real or literal "\n" line breaks. */
  privateKey: string;
  bundleID: string;
}

export type ApnsEnvironment = "production" | "sandbox";

export interface Device {
  token: string;
  environment: ApnsEnvironment;
}

export interface PushResult {
  token: string;
  status: number;
  reason?: string;
}

export const APNS_HOSTS: Record<ApnsEnvironment, string> = {
  production: "https://api.push.apple.com",
  sandbox: "https://api.sandbox.push.apple.com",
};

const encoder = new TextEncoder();

function base64url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** PKCS#8 bytes of a .p8 key. */
export function pemBytes(pem: string): Uint8Array<ArrayBuffer> {
  const body = pem.replace(/\\n/g, "\n").replace(/-----(BEGIN|END) PRIVATE KEY-----/g, "").replace(/\s+/g, "");
  return Uint8Array.from(atob(body), c => c.charCodeAt(0));
}

let cached: { key: string; issuedAt: number; jwt: string } | null = null;

/** The provider token, reused for 50 minutes: Apple accepts one for an hour
 *  and refuses providers that mint them too often. */
export async function providerToken(config: ApnsConfig, now = Math.floor(Date.now() / 1000)): Promise<string> {
  const key = `${config.teamID}:${config.keyID}`;
  if (cached && cached.key === key && now - cached.issuedAt < 50 * 60) return cached.jwt;
  const header = base64url(encoder.encode(JSON.stringify({ alg: "ES256", kid: config.keyID })));
  const claims = base64url(encoder.encode(JSON.stringify({ iss: config.teamID, iat: now })));
  const signingKey = await crypto.subtle.importKey(
    "pkcs8", pemBytes(config.privateKey), { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  // WebCrypto signs ECDSA as raw r||s, the encoding JWS ES256 uses.
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signingKey,
    encoder.encode(`${header}.${claims}`));
  const jwt = `${header}.${claims}.${base64url(new Uint8Array(signature))}`;
  cached = { key, issuedAt: now, jwt };
  return jwt;
}

/** Tests only: forget the cached provider token. */
export function resetProviderToken(): void {
  cached = null;
}

/** One alert to one device. Never throws: a failure is a status (0 for no answer). */
export async function sendPush(fetcher: typeof fetch, config: ApnsConfig, jwt: string, device: Device,
  payload: unknown, now = Math.floor(Date.now() / 1000)): Promise<PushResult> {
  try {
    const res = await fetcher(`${APNS_HOSTS[device.environment]}/3/device/${device.token}`, {
      method: "POST",
      headers: {
        "authorization": `bearer ${jwt}`,
        "apns-topic": config.bundleID,
        "apns-push-type": "alert",
        "apns-priority": "10",
        "apns-expiration": String(now + 24 * 60 * 60),
        "content-type": "application/json",
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(10_000),
    });
    if (res.ok) {
      await res.body?.cancel();
      return { token: device.token, status: res.status };
    }
    const reason = await res.json().then(body => typeof body?.reason === "string" ? body.reason : undefined, () => undefined);
    return { token: device.token, status: res.status, reason };
  } catch {
    return { token: device.token, status: 0, reason: "NETWORK" };
  }
}

/** Apple says this token will never work again (the app was removed, or the
 *  token belongs to the other environment; the device re-registers on launch). */
export function isDeadToken(result: PushResult): boolean {
  return result.status === 410 || (result.status === 400 && result.reason === "BadDeviceToken");
}
