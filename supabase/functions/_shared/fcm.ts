/** Firebase Cloud Messaging (HTTP v1) for the Android app (shared by list-notify and the Smart Inbox notifier): a service-account
 *  OAuth token (RS256 JWT exchanged at Google) and one alert per device. */

import { signRS256 } from "./jwt.ts";
import type { PushResult } from "./push.ts";
import type { FcmMessage } from "./push-e2e.ts";

export interface FcmConfig {
  /** The Firebase project ID (service account JSON "project_id"). */
  projectID: string;
  /** Service account JSON "client_email". */
  clientEmail: string;
  /** Service account JSON "private_key" (PKCS#8 PEM), real or literal "\n" line breaks. */
  privateKey: string;
}

/** The Android app creates this notification channel (`android/PLAN.md`, M9). */
export const FCM_CHANNEL = "shared_lists";
/** The Smart Inbox digest and urgent alerts use this channel (Android A-05 routes on it). */
export const INBOX_FCM_CHANNEL = "smart_inbox";

const TOKEN_URL = "https://oauth2.googleapis.com/token";
const SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

let cached: { key: string; expiresAt: number; token: string } | null = null;

/** A Google OAuth access token for FCM, reused until five minutes before it
 *  expires (Google issues them for an hour). */
export async function fcmAccessToken(config: FcmConfig, fetcher: typeof fetch,
  now = Math.floor(Date.now() / 1000)): Promise<string> {
  const key = `${config.projectID}:${config.clientEmail}`;
  if (cached && cached.key === key && now < cached.expiresAt - 5 * 60) return cached.token;
  const assertion = await signRS256({ alg: "RS256", typ: "JWT" },
    { iss: config.clientEmail, scope: SCOPE, aud: TOKEN_URL, iat: now, exp: now + 3600 }, config.privateKey);
  const res = await fetcher(TOKEN_URL, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }).toString(),
    signal: AbortSignal.timeout(10_000),
  });
  const body = await res.json().catch(() => null);
  if (!res.ok || typeof body?.access_token !== "string") throw new Error(`FCM token ${res.status}`);
  const lifetime = typeof body.expires_in === "number" ? body.expires_in : 3600;
  cached = { key, expiresAt: now + lifetime, token: body.access_token };
  return body.access_token;
}

/** Tests only: forget the cached access token. */
export function resetFcmAccessToken(): void {
  cached = null;
}

/** One alert to one Android device: today's notification message (title, body, `data`, [channel]). Never throws. */
export function sendFcm(fetcher: typeof fetch, config: FcmConfig, accessToken: string, token: string,
  alert: { title: string; body: string }, listID: string,
  data: Record<string, string> = { listID }, channel: string = FCM_CHANNEL): Promise<PushResult> {
  return sendFcmMessage(fetcher, config, accessToken, token, {
    notification: alert,
    data,
    android: { priority: "HIGH", ttl: "86400s", notification: { channel_id: channel, sound: "default" } },
  });
}

/** One message to one Android device, as built by `_shared/push-e2e.ts` (a notification message, or a sealed data-only
 *  one). Never throws: a failure is a status (0 for no answer). */
export async function sendFcmMessage(fetcher: typeof fetch, config: FcmConfig, accessToken: string, token: string,
  message: FcmMessage): Promise<PushResult> {
  try {
    const res = await fetcher(`https://fcm.googleapis.com/v1/projects/${config.projectID}/messages:send`, {
      method: "POST",
      headers: { "authorization": `Bearer ${accessToken}`, "content-type": "application/json" },
      body: JSON.stringify({ message: { token, ...message } }),
      signal: AbortSignal.timeout(10_000),
    });
    if (res.ok) {
      await res.body?.cancel();
      return { token, status: res.status };
    }
    const reason = await res.json().then(body => {
      const details = Array.isArray(body?.error?.details) ? body.error.details : [];
      const code = details.map((d: Record<string, unknown>) => d?.errorCode).find((c: unknown) => typeof c === "string");
      return typeof code === "string" ? code : typeof body?.error?.status === "string" ? body.error.status : undefined;
    }, () => undefined);
    return { token, status: res.status, reason };
  } catch {
    return { token, status: 0, reason: "NETWORK" };
  }
}

/** Google says this registration token will never work again (the app was
 *  uninstalled or its data cleared; the device registers a new one on launch). */
export function isDeadFcmToken(result: PushResult): boolean {
  return result.status === 404 || result.reason === "UNREGISTERED";
}
