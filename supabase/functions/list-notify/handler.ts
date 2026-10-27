import { json, preflight } from "../_shared/http.ts";
import { isDeadToken, providerToken, sendPush, type ApnsConfig, type ApnsEnvironment, type Device, type PushResult } from "./apns.ts";
import { fcmAccessToken, isDeadFcmToken, sendFcm, type FcmConfig } from "./fcm.ts";

export type Kind = "collected" | "given" | "shopping" | "noted";
const KINDS: readonly string[] = ["collected", "given", "shopping", "noted"];

/** Which push service reaches a device: APNs (iPhone) or FCM (Android). */
export type Platform = "apns" | "fcm";

export interface PushDevice extends Device {
  platform: Platform;
}

/** Either service may be unset; its devices are then skipped. */
export interface PushConfig {
  apns: ApnsConfig | null;
  fcm: FcmConfig | null;
}

export interface Batch {
  count: number;
  /** Up to three item names, oldest first. */
  names: string[];
  all_done: boolean;
  /** "noted": the first note, trimmed. */
  note: string | null;
  devices: PushDevice[];
}

/** clearlist_prepare_list_notification result (see 20261018120000_shared_list_push). */
export type Prepared =
  | { status: "send"; actor: string; list: { name: string; emoji: string; type: string }; batches: Batch[] }
  | { status: "nothing" }
  | { status: "forbidden" }
  | { status: "wait"; retry_after: number };

// Structural dependency boundary, as in parse-receipt: tests run the real
// handler without remote SDK imports; index.ts supplies the client.
export interface NotifyStore {
  user(jwt: string): Promise<{ id: string } | null>;
  prepare(listID: string, actorID: string, kind: Kind, itemIDs: string[]): Promise<Prepared>;
  forget(tokens: string[]): Promise<void>;
}

export interface ServiceClient {
  getUser(jwt: string): Promise<{ data: { user: { id: string } | null }; error: unknown }>;
  rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }>;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const TOKENS: Record<Platform, RegExp> = { apns: /^[0-9a-f]{64,200}$/, fcm: /^[A-Za-z0-9_:-]{32,1024}$/ };

function prepared(value: unknown): Prepared {
  const p = (value !== null && typeof value === "object" ? value : {}) as Record<string, unknown>;
  if (p.status === "nothing") return { status: "nothing" };
  if (p.status === "forbidden") return { status: "forbidden" };
  if (p.status === "wait" && typeof p.retry_after === "number") return { status: "wait", retry_after: p.retry_after };
  const list = p.list as Record<string, unknown> | undefined;
  if (p.status !== "send" || typeof p.actor !== "string" || !list || typeof list.name !== "string"
      || !Array.isArray(p.batches)) {
    throw new Error("Invalid notification batch");
  }
  const batches = p.batches.map(raw => {
    const b = raw as Record<string, unknown>;
    if (typeof b.count !== "number" || !Array.isArray(b.names) || !Array.isArray(b.devices)) {
      throw new Error("Invalid notification batch");
    }
    return {
      count: b.count,
      names: b.names.filter((n): n is string => typeof n === "string"),
      all_done: b.all_done === true,
      note: typeof b.note === "string" && b.note.trim() ? b.note.trim() : null,
      devices: b.devices.flatMap((raw): PushDevice[] => {
        const d = raw as Record<string, unknown>;
        const environment = d.environment === "production" || d.environment === "sandbox" ? d.environment as ApnsEnvironment : null;
        // Rows from before 20261027120000 carry no platform: they are iPhones.
        const platform = d.platform === "fcm" ? "fcm" : d.platform === undefined || d.platform === "apns" ? "apns" : null;
        return typeof d.token === "string" && environment && platform && TOKENS[platform].test(d.token)
          ? [{ token: d.token, environment, platform }] : [];
      }),
    };
  });
  return {
    status: "send", actor: p.actor, batches,
    list: { name: list.name, emoji: typeof list.emoji === "string" ? list.emoji : "", type: typeof list.type === "string" ? list.type : "" },
  };
}

export function supabaseNotifyStore(client: ServiceClient): NotifyStore {
  return {
    async user(jwt) {
      const { data, error } = await client.getUser(jwt);
      return error || !data?.user ? null : { id: data.user.id };
    },
    async prepare(listID, actorID, kind, itemIDs) {
      const { data, error } = await client.rpc("clearlist_prepare_list_notification",
        { p_list: listID, p_actor: actorID, p_kind: kind, p_items: itemIDs });
      if (error) throw new Error("Notification batch failed");
      return prepared(data);
    },
    async forget(tokens) {
      const { error } = await client.rpc("clearlist_forget_push_devices", { p_tokens: tokens });
      if (error) throw new Error("Could not forget push devices");
    },
  };
}

// ── Wording ─────────────────────────────────────────────────────────────────

/** "Cake", "Cake and Crisps", "Cake, Crisps and Dip", "5 items: Cake, Crisps, Dip and 2 more". */
export function itemPhrase(count: number, names: string[]): string {
  const shown = names.slice(0, 3);
  if (count > shown.length || shown.length === 0) {
    const more = count - shown.length;
    return shown.length === 0 ? `${count} item${count === 1 ? "" : "s"}`
      : `${count} items: ${shown.join(", ")} and ${more} more`;
  }
  return shown.length === 1 ? shown[0] : `${shown.slice(0, -1).join(", ")} and ${shown[shown.length - 1]}`;
}

export function message(kind: Kind, send: Extract<Prepared, { status: "send" }>, batch: Batch): { title: string; body: string } {
  const title = `${send.list.emoji} ${send.list.name}`.trim();
  const items = itemPhrase(batch.count, batch.names);
  if (kind === "shopping") return { title, body: `${send.actor} is at the shop. Add anything you need now.` };
  if (kind === "given") return { title, body: `${send.actor} gave you ${items}` };
  if (kind === "noted") {
    return { title, body: batch.count === 1 && batch.note && batch.names[0]
      ? `${send.actor} on ${batch.names[0]}: \u201C${batch.note}\u201D`
      : `${send.actor} left notes on ${items}` };
  }
  const verb = send.list.type === "todo" ? "ticked off" : "collected";
  return { title, body: batch.all_done ? `${send.actor} ${verb} ${items}. Everything's done 🎉` : `${send.actor} ${verb} ${items}` };
}

// ── Handler ─────────────────────────────────────────────────────────────────

function readBody(raw: unknown): { listID: string; kind: Kind; itemIDs: string[] } | null {
  const b = (raw !== null && typeof raw === "object" ? raw : {}) as Record<string, unknown>;
  if (typeof b.listId !== "string" || !UUID.test(b.listId) || typeof b.kind !== "string" || !KINDS.includes(b.kind)) return null;
  const kind = b.kind as Kind;
  const itemIDs = b.itemIds ?? [];
  if (!Array.isArray(itemIDs) || itemIDs.length > 500 || !itemIDs.every(id => typeof id === "string" && UUID.test(id))) return null;
  if ((kind === "given" || kind === "noted") && itemIDs.length === 0) return null;
  return { listID: b.listId.toLowerCase(), kind, itemIDs: itemIDs.map(id => (id as string).toLowerCase()) };
}

/** POST { listId, kind: "collected" | "shopping" | "given" | "noted", itemIds? } as the acting member. */
export function createNotifyHandler(store: NotifyStore, config: PushConfig, fetcher: typeof fetch = fetch) {
  return async (req: Request): Promise<Response> => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    try {
      const auth = req.headers.get("Authorization");
      if (!auth?.startsWith("Bearer ")) return json({ error: "Missing or malformed Authorization header" }, 401);
      const user = await store.user(auth.slice(7));
      if (!user) return json({ error: "Invalid or expired JWT" }, 401);
      // Unconfigured: refuse before recording a batch nobody would receive.
      if (!config.apns && !config.fcm) return json({ error: "Push notifications aren't set up yet", code: "push_unconfigured" }, 503);

      const body = readBody(await req.json().catch(() => null));
      if (!body) return json({ error: "Invalid notification request" }, 400);

      let batch: Prepared;
      try {
        batch = await store.prepare(body.listID, user.id, body.kind, body.itemIDs);
      } catch {
        console.error("Notification batch failed");
        return json({ error: "Could not prepare notifications" }, 500);
      }
      if (batch.status === "forbidden") return json({ error: "Not a member who can edit this list" }, 403);
      if (batch.status === "wait") return json({ error: "Too soon", retryAfter: batch.retry_after }, 429);
      if (batch.status === "nothing") return json({ sent: 0 });

      const sends = batch.batches.flatMap(b => b.devices.map(device => ({ device, alert: message(body.kind, batch, b) })));
      const apnsConfig = config.apns, fcmConfig = config.fcm;
      const apns = apnsConfig && sends.some(s => s.device.platform === "apns")
        ? { config: apnsConfig, jwt: await providerToken(apnsConfig) } : null;
      // Google unreachable: Android alerts fail this round, iPhone ones still go.
      const fcm = fcmConfig && sends.some(s => s.device.platform === "fcm")
        ? await fcmAccessToken(fcmConfig, fetcher).then(token => ({ config: fcmConfig, token }),
            () => { console.error("FCM access token failed"); return null; })
        : null;
      const results = await Promise.all(sends.flatMap(({ device, alert }): Promise<[Platform, PushResult]>[] => {
        if (device.platform === "apns") {
          const payload = { aps: { alert, sound: "default", "thread-id": body.listID }, listID: body.listID };
          return apns ? [sendPush(fetcher, apns.config, apns.jwt, device, payload).then(r => ["apns", r])] : [];
        }
        return fcm ? [sendFcm(fetcher, fcm.config, fcm.token, device.token, alert, body.listID).then(r => ["fcm", r])] : [];
      }));
      const dead = ([platform, r]: [Platform, PushResult]) => platform === "apns" ? isDeadToken(r) : isDeadFcmToken(r);
      const forgotten = results.filter(dead).map(([, r]) => r.token);
      if (forgotten.length) await store.forget(forgotten).catch(() => console.error("Could not forget push devices"));
      for (const result of results) {
        const [platform, r] = result;
        if (r.status !== 200 && !dead(result)) console.error(`${platform === "apns" ? "APNs" : "FCM"} ${r.status} ${r.reason ?? ""}`);
      }
      return json({ sent: results.filter(([, r]) => r.status === 200).length });
    } catch (err) {
      console.error("Unhandled error:", err instanceof Error ? err.name : "unknown");
      return json({ error: "Internal server error" }, 500);
    }
  };
}
