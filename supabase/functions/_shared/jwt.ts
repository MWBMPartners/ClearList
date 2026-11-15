/** JWT signing shared by APNs provider tokens and Sign in with Apple client secrets (ES256), and FCM's
 *  service-account assertion (RS256). */

export const encoder = new TextEncoder();

export function base64url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** PKCS#8 bytes of a PEM private key, with real or literal "\n" line breaks. */
export function pemBytes(pem: string): Uint8Array<ArrayBuffer> {
  const body = pem.replace(/\\n/g, "\n").replace(/-----(BEGIN|END) PRIVATE KEY-----/g, "").replace(/\s+/g, "");
  return Uint8Array.from(atob(body), c => c.charCodeAt(0));
}

/** "header.claims" of a JWS, ready to sign. */
export function signingInput(header: object, claims: object): string {
  return `${base64url(encoder.encode(JSON.stringify(header)))}.${base64url(encoder.encode(JSON.stringify(claims)))}`;
}

/** A compact JWS signed with the P-256 key in [pem]. */
export async function signES256(header: object, claims: object, pem: string): Promise<string> {
  const input = signingInput(header, claims);
  const key = await crypto.subtle.importKey("pkcs8", pemBytes(pem), { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
  // WebCrypto signs ECDSA as raw r||s, the encoding JWS ES256 uses.
  const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, encoder.encode(input));
  return `${input}.${base64url(new Uint8Array(signature))}`;
}

/** A compact JWS signed with the RSA key in [pem]. */
export async function signRS256(header: object, claims: object, pem: string): Promise<string> {
  const input = signingInput(header, claims);
  const key = await crypto.subtle.importKey("pkcs8", pemBytes(pem), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, encoder.encode(input));
  return `${input}.${base64url(new Uint8Array(signature))}`;
}

/** A signed token reused for 50 minutes of the hour Apple accepts it: Apple refuses providers that mint them too often.
 *  [token] is cached per [key] (a change of key or secret re-signs); [drop] forgets one Apple refused unless another
 *  call has already replaced it. */
export function tokenCache() {
  let cached: { key: string; issuedAt: number; jwt: string } | null = null;
  return {
    async token(key: string, now: number, mint: () => Promise<string>): Promise<string> {
      if (cached && cached.key === key && now - cached.issuedAt < 50 * 60) return cached.jwt;
      const jwt = await mint();
      cached = { key, issuedAt: now, jwt };
      return jwt;
    },
    drop(jwt: string): void { if (cached?.jwt === jwt) cached = null; },
    reset(): void { cached = null; },
  };
}
