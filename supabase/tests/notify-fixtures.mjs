// Shared by the bill and settlement list-notify handler tests: the push provider config, two devices, and a
// handler over a stubbed store with stubbed APNs/FCM (nothing reaches a network).
import { bob, fcmToken, token } from "./scan-fixture.mjs";
import { createNotifyHandler } from "../functions/list-notify/handler.ts";
import { resetProviderToken } from "../functions/list-notify/apns.ts";
import { resetFcmAccessToken } from "../functions/list-notify/fcm.ts";
import { ecKey, rsaKey } from "./test-keys.mjs";

export async function pushKeys() {
  return {
    apns: { teamID: "TEAM123456", keyID: "KEY1234567", bundleID: "com.mwbm.Clearlist", privateKey: (await ecKey({ trailing: true })).pem },
    fcm: { projectID: "clearlist-test", clientEmail: "push@clearlist-test.iam.gserviceaccount.com", privateKey: (await rsaKey({ trailing: true })).pem },
  };
}

export const iphone = { token: token("a"), environment: "production", platform: "apns" };
export const android = { token: fcmToken("b"), environment: "production", platform: "fcm" };

/** `storeMethods` are the store methods the test under hand supplies (prepareBill or prepareSettlement); `h.calls`
 *  collects their arguments. Every other store method is an item-batch or bill call the test must not make. */
export async function notifyHarness(result, storeMethods) {
  resetProviderToken(); resetFcmAccessToken();
  const h = { calls: [], pushes: [], result };
  const store = {
    async user(jwt) { return jwt === "bob-session" ? { id: bob } : null; },
    async forget() {},
    ...storeMethods(h),
  };
  h.handler = createNotifyHandler(store, await pushKeys(), async (url, init) => {
    const body = init.body.startsWith("{") ? JSON.parse(init.body) : init.body;
    h.pushes.push({ url, init, body });
    return url.includes("oauth2") ? Response.json({ access_token: "fcm-token", expires_in: 3600 }) : new Response(null, { status: 200 });
  });
  h.post = body => h.handler(new Request("https://example.test/list-notify", {
    method: "POST", headers: { Authorization: "Bearer bob-session" }, body: JSON.stringify(body) }));
  return h;
}
