// Shared by the delete-account tests: the test identity-provider key (RSA, published as `jwk`), the Apple
// client-secret key (P-256, its PEM on one line as the secret holds it), and a signer for identity tokens.
import { ecKey, rsaKey } from "./test-keys.mjs";

export const rsa = await rsaKey();
export const jwk = { ...await crypto.subtle.exportKey("jwk", rsa.publicKey), kid: "test-key", alg: "RS256" };
export const ec = await ecKey({ wrap: false });

export const encode = value => Buffer.from(JSON.stringify(value)).toString("base64url");

/** A compact RS256 JWT over `claims`, signed with the test key (kid "test-key"). */
export async function signToken(claims) {
  const input = `${encode({ alg: "RS256", kid: "test-key" })}.${encode(claims)}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", rsa.privateKey, new TextEncoder().encode(input));
  return `${input}.${Buffer.from(sig).toString("base64url")}`;
}
