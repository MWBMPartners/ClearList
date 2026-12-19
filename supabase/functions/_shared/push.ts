/** Apple Push Notification service: token-based auth (ES256), alert sends and Live Activity updates. */

import { signES256, tokenCache } from "./jwt.ts";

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

const tokens = tokenCache();

/** The provider token, reused for 50 minutes: Apple accepts one for an hour
 *  and refuses providers that mint them too often. */
export const providerToken = (config: ApnsConfig, now = Math.floor(Date.now() / 1000)): Promise<string> =>
  tokens.token(`${config.teamID}:${config.keyID}`, now,
    () => signES256({ alg: "ES256", kid: config.keyID }, { iss: config.teamID, iat: now }, config.privateKey));

/** Tests only: forget the cached provider token. */
export const resetProviderToken = tokens.reset;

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

// ── Live Activities (docs/widgets/DESIGN.md §7.2) ─────────────────────────────

/** A shopping Live Activity's content state as a remote update carries it: counts only. The system decodes an update
 *  itself (no extension runs), so it can't be sealed, and nothing else ever goes in it: no name, no id, no alert. */
export interface LiveActivityCounts {
  checkedCount: number;
  totalItems: number;
}

/** How long APNs holds an undelivered update (`apns-expiration`): 15 minutes; a later tick supersedes it anyway. */
export const LIVE_ACTIVITY_EXPIRY_SECONDS = 15 * 60;
/** When the activity shows itself as out of date without a newer update (`stale-date`): 4 hours. */
export const LIVE_ACTIVITY_STALE_SECONDS = 4 * 60 * 60;

/** The whole body of a Live Activity update: `{"aps":{"timestamp","event":"update","content-state","stale-date"}}`. */
export function liveActivityPayload(counts: LiveActivityCounts, now = Math.floor(Date.now() / 1000)): Record<string, unknown> {
  return {
    aps: {
      timestamp: now,
      event: "update",
      "content-state": { checkedCount: counts.checkedCount, totalItems: counts.totalItems },
      "stale-date": now + LIVE_ACTIVITY_STALE_SECONDS,
    },
  };
}

/** One update to one Live Activity, by the activity's own push token (push-type `liveactivity`, topic
 *  `<bundle>.push-type.liveactivity`). [priority] 10 goes through at once within Apple's budget; 5 is the ordinary
 *  tick. Never throws: a failure is a status (0 for no answer). */
export async function sendLiveActivityPush(fetcher: typeof fetch, config: ApnsConfig, jwt: string, token: string,
  environment: ApnsEnvironment, payload: unknown, priority: 5 | 10, now = Math.floor(Date.now() / 1000)): Promise<PushResult> {
  try {
    const res = await fetcher(`${APNS_HOSTS[environment]}/3/device/${token}`, {
      method: "POST",
      headers: {
        "authorization": `bearer ${jwt}`,
        "apns-topic": `${config.bundleID}.push-type.liveactivity`,
        "apns-push-type": "liveactivity",
        "apns-priority": String(priority),
        "apns-expiration": String(now + LIVE_ACTIVITY_EXPIRY_SECONDS),
        "content-type": "application/json",
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(10_000),
    });
    if (res.ok) {
      await res.body?.cancel();
      return { token, status: res.status };
    }
    const reason = await res.json().then(body => typeof body?.reason === "string" ? body.reason : undefined, () => undefined);
    return { token, status: res.status, reason };
  } catch {
    return { token, status: 0, reason: "NETWORK" };
  }
}

/** Apple says this activity token will never work again: the activity ended or was dismissed, or the app was removed. */
export function isDeadActivityToken(result: PushResult): boolean {
  return result.status === 410
    || (result.status === 400 && (result.reason === "BadDeviceToken" || result.reason === "ExpiredToken"));
}
