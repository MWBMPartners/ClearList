/** App Store Server API: look up one transaction (WebCrypto only, no SDK). */

export interface AppStoreConfig { issuerID: string; keyID: string; privateKey: string; bundleID: string }

export const APPSTORE_PRODUCTION = "https://api.storekit.itunes.apple.com";
export const APPSTORE_SANDBOX = "https://api.storekit-sandbox.itunes.apple.com";
// Two sequential calls at most (production, then sandbox on 404).
const APPSTORE_TIMEOUT_MS = 8_000;

/** Decoded JWSTransactionDecodedPayload fields this function relies on. */
export interface TransactionInfo {
  transactionId?: unknown;
  bundleId?: unknown;
  productId?: unknown;
  type?: unknown;
  appAccountToken?: unknown;
  revocationDate?: unknown;
  environment?: unknown;
}

export class StoreError extends Error {
  status: number;
  code: string;
  constructor(status: number, code: string, message: string) { super(message); this.status = status; this.code = code; }
}

const unconfigured = () => new StoreError(503, "store_unconfigured", "Purchases can't be verified right now. Please try again later.");
const unavailable = () => new StoreError(502, "store_unavailable", "The App Store couldn't be reached. Please try again.");

export function storeConfigured(config: AppStoreConfig): boolean {
  return Boolean(config.issuerID && config.keyID && config.privateKey && config.bundleID);
}

const encoder = new TextEncoder();
function base64url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=+$/, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function fromBase64url(value: string): Uint8Array {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new Error("Invalid base64url");
  return Uint8Array.from(atob(value.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(value.length / 4) * 4, "=")), c => c.charCodeAt(0));
}

/** ES256 bearer token for the App Store Server API, signed with the In-App
 *  Purchase key (.p8, PKCS#8 PEM; literal "\n" escapes are accepted). */
export async function appStoreToken(config: AppStoreConfig, nowMs = Date.now()): Promise<string> {
  let key: CryptoKey;
  try {
    const pem = config.privateKey.replace(/\\n/g, "\n").replace(/-----(BEGIN|END) PRIVATE KEY-----|\s/g, "");
    key = await crypto.subtle.importKey("pkcs8", Uint8Array.from(atob(pem), c => c.charCodeAt(0)),
      { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  } catch {
    throw unconfigured();
  }
  const iat = Math.floor(nowMs / 1000);
  const header = base64url(encoder.encode(JSON.stringify({ alg: "ES256", kid: config.keyID, typ: "JWT" })));
  const payload = base64url(encoder.encode(JSON.stringify({
    iss: config.issuerID, iat, exp: iat + 300, aud: "appstoreconnect-v1", bid: config.bundleID,
  })));
  // WebCrypto returns the raw r||s signature JWS expects.
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, encoder.encode(`${header}.${payload}`));
  return `${header}.${payload}.${base64url(new Uint8Array(signature))}`;
}

/** Payload of a JWS received from Apple over TLS (its signature is Apple's;
 *  the trust anchor here is the authenticated HTTPS response). */
function decodePayload(jws: unknown): TransactionInfo {
  if (typeof jws !== "string" || jws.length > 65_536) throw new Error("Invalid signed transaction");
  const parts = jws.split(".");
  if (parts.length !== 3) throw new Error("Invalid signed transaction");
  const value = JSON.parse(new TextDecoder().decode(fromBase64url(parts[1])));
  if (value === null || typeof value !== "object" || Array.isArray(value)) throw new Error("Invalid signed transaction");
  return value as TransactionInfo;
}

/** GET /inApps/v1/transactions/{id}: production first, sandbox on 404 (App
 *  Review and TestFlight purchases are sandbox transactions). */
export async function lookupTransaction(transactionID: string, config: AppStoreConfig, fetcher: typeof fetch = fetch): Promise<TransactionInfo> {
  const token = await appStoreToken(config);
  for (const base of [APPSTORE_PRODUCTION, APPSTORE_SANDBOX]) {
    let res: Response;
    try {
      res = await fetcher(`${base}/inApps/v1/transactions/${transactionID}`, {
        headers: { Authorization: `Bearer ${token}` },
        signal: AbortSignal.timeout(APPSTORE_TIMEOUT_MS),
      });
    } catch {
      throw unavailable();
    }
    if (res.status === 404) { await res.body?.cancel(); continue; }
    if (!res.ok) {
      await res.body?.cancel();
      // 401: the key, issuer or bundle id is wrong; the app retries later.
      if (res.status === 401) { console.error("App Store Server API rejected the configured key"); throw unconfigured(); }
      // 400 InvalidTransactionIdError: not a transaction Apple knows.
      if (res.status === 400) break;
      console.error(`App Store Server API error ${res.status}`);
      throw unavailable();
    }
    try {
      return decodePayload((await res.json())?.signedTransactionInfo);
    } catch {
      console.error("App Store Server API returned an unexpected body");
      throw unavailable();
    }
  }
  throw new StoreError(404, "unknown_transaction", "This purchase couldn't be found.");
}
