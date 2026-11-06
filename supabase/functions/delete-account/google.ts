/** Google identity tokens: an Android account's deletion proof. Google has no
 *  grant for this server to revoke (the Android app signs in with an ID token
 *  only), so a fresh verified token for the linked Google identity is enough. */

import { type Claims, verifyIdToken } from "./oidc.ts";

const GOOGLE = { provider: "Google", keysURL: "https://www.googleapis.com/oauth2/v3/certs",
                 issuers: ["https://accounts.google.com", "accounts.google.com"] };

/** `clientIDs`: the OAuth client IDs the app requests ID tokens for (the web
 *  client ID the Android app passes to Credential Manager). */
export function verifyGoogleToken(token: string, clientIDs: string[], nonce: string, fetcher = fetch): Promise<Claims> {
  return verifyIdToken(token, GOOGLE, clientIDs, nonce, fetcher);
}
