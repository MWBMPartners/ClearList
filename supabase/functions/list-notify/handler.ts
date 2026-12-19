import { error, json, postHandler } from "../_shared/http.ts";
import { logCode } from "../_shared/log.ts";
import { authenticate, jwtUser, type ServiceClient } from "../_shared/auth.ts";
import {
  isDeadActivityToken, isDeadToken, liveActivityPayload, providerToken, sendLiveActivityPush, sendPush,
  type ApnsConfig, type ApnsEnvironment, type Device, type PushResult,
} from "./apns.ts";
import { cleanText, graphemes } from "../_shared/notice-text.ts";
import { moneyText } from "../_shared/money.ts";
import { fcmAccessToken, isDeadFcmToken, sendFcmMessage, type FcmConfig } from "./fcm.ts";
import { isObject } from "../_shared/json.ts";
import { type AlertContent, apnsPayloadFor, deliveryFor, fcmMessageFor, lookupKeys, parseKeys, type PushPolicy } from "../_shared/push-e2e.ts";

export type Kind = "collected" | "given" | "shopping" | "noted" | "bill" | "settlement" | "pending" | "reviewed" | "progress";
const KINDS: readonly string[] = ["collected", "given", "shopping", "noted", "bill", "settlement", "pending", "reviewed", "progress"];
/** The kinds clearlist_prepare_list_notification prepares (and may answer with in its "kind"). */
const LIST_KINDS: readonly string[] = ["collected", "given", "shopping", "noted", "pending", "reviewed"];

/** Kind "settlement" (clearlist_prepare_settlement_notification): which step of a payment, and its amount. */
export interface SettlementNotice {
  id: string;
  /** "pending": to the one who confirms it; "confirmed" / "declined": to the payer (a converted settle-up's recorder). */
  event: "pending" | "confirmed" | "declined";
  /** Minor units of [currency]: a converted settle-up's paid total, else the payment's rows added up. */
  amount_minor: number;
  currency: string;
  converted: boolean;
  /** "pending" only: who paid, when someone else recorded it ("Olive says Vera paid you"); null when the actor paid. */
  payer: string | null;
}
const EVENTS: readonly string[] = ["pending", "confirmed", "declined"];

/** Which push service reaches a device: APNs (iPhone) or FCM (Android). */
export type Platform = "apns" | "fcm";

export interface PushDevice extends Device {
  platform: Platform;
}

/** Either service may be unset; its devices are then skipped. */
export interface PushConfig {
  apns: ApnsConfig | null;
  fcm: FcmConfig | null;
  /** `PUSH_LEGACY_PLAINTEXT` (`_shared/push-e2e.ts`): whether a device without a key still gets today's plaintext
   *  alert. Left out: it does (the transition). */
  policy?: PushPolicy;
}

export interface Batch {
  count: number;
  /** Up to three item names, oldest first. */
  names: string[];
  all_done: boolean;
  /** "noted": the first note, trimmed. */
  note: string | null;
  /** "reviewed" (20261219100100): what the admin did with this person's pending ticks. */
  outcome?: "confirmed" | "rejected";
  devices: PushDevice[];
}

/** clearlist_prepare_list_notification result (see 20261018120000_shared_list_push). */
export type Prepared =
  | { status: "send"; actor: string; list: { name: string; emoji: string; type: string }; batches: Batch[];
      /** The kind the database prepared, when it says (20261219100100): an older app's "collected" on a list whose
       *  rules ask for approval comes back as "pending". */
      kind?: Kind;
      /** Kind "bill" only (clearlist_prepare_bill_notification). */
      bill?: { id: string; merchant: string | null; source: "scan" | "manual" };
      /** Kind "settlement" only. */
      settlement?: SettlementNotice }
  | { status: "nothing" }
  | { status: "forbidden" }
  | { status: "wait"; retry_after: number };

/** Kind "progress" (clearlist_prepare_live_update, 20261220100000): one registered Live Activity (iPhone) or ongoing
 *  shopping notice (Android) of another member, and the counts it shows. Never a name. */
export interface LiveTarget {
  platform: Platform;
  environment: ApnsEnvironment;
  /** APNs: the activity's own push token. FCM: null (the device is reached by its token). */
  token: string | null;
  /** The device's push token (FCM: where the sealed message goes). */
  device: string;
  /** FCM: the activity's lists the holder still reaches, for the app to pull. APNs: empty. */
  lists: string[];
  checked: number;
  total: number;
}

export type LivePrepared =
  | { status: "send"; targets: LiveTarget[] }
  | { status: "nothing" }
  | { status: "forbidden" }
  | { status: "wait"; retry_after: number };

// Structural dependency boundary, as in parse-receipt: tests run the real
// handler without remote SDK imports; index.ts supplies the client.
export interface NotifyStore {
  user(jwt: string): Promise<{ id: string } | null>;
  prepare(listID: string, actorID: string, kind: Kind, itemIDs: string[]): Promise<Prepared>;
  /** Kind "bill": once per bill, from its creator to the other member participants. */
  prepareBill(listID: string, billID: string, actorID: string): Promise<Prepared>;
  /** Kind "settlement": once per step of a payment, from its recorder or the one who answers it, to the other side. */
  prepareSettlement(listID: string, settlementID: string, actorID: string): Promise<Prepared>;
  forget(tokens: string[]): Promise<void>;
  /** Kind "progress": the other members' Live Activities on the list and their counts, at most every 5 s per actor. */
  prepareLive(listID: string, actorID: string): Promise<LivePrepared>;
  /** APNs said these Live Activity tokens are gone. */
  forgetLive(tokens: string[]): Promise<void>;
  /** The devices' end-to-end keys (`clearlist_push_keys_for`): token to base64 key, for the tokens that have one. A store
   *  without it has no keys, so every device gets today's alert (or the generic text once plaintext is off). */
  keys?(tokens: string[]): Promise<Map<string, string>>;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const TOKENS: Record<Platform, RegExp> = { apns: /^[0-9a-f]{64,200}$/, fcm: /^[A-Za-z0-9_:-]{32,1024}$/ };

function prepared(value: unknown): Prepared {
  const p: Record<string, unknown> = isObject(value) ? value : {};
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
      ...(b.outcome === "confirmed" || b.outcome === "rejected" ? { outcome: b.outcome as "confirmed" | "rejected" } : {}),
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
  const rawBill = p.bill as Record<string, unknown> | null | undefined;
  const bill = rawBill && typeof rawBill.id === "string" && (rawBill.source === "scan" || rawBill.source === "manual")
    ? { id: rawBill.id.toLowerCase(), merchant: typeof rawBill.merchant === "string" ? rawBill.merchant : null, source: rawBill.source as "scan" | "manual" }
    : undefined;
  const rawSettlement = p.settlement as Record<string, unknown> | null | undefined;
  const settlement: SettlementNotice | undefined = rawSettlement && typeof rawSettlement.id === "string"
      && typeof rawSettlement.event === "string" && EVENTS.includes(rawSettlement.event)
      && typeof rawSettlement.amount_minor === "number" && Number.isSafeInteger(rawSettlement.amount_minor) && rawSettlement.amount_minor >= 0
      && typeof rawSettlement.currency === "string" && /^[A-Z]{3}$/.test(rawSettlement.currency)
    ? { id: rawSettlement.id.toLowerCase(), event: rawSettlement.event as SettlementNotice["event"], amount_minor: rawSettlement.amount_minor,
        currency: rawSettlement.currency, converted: rawSettlement.converted === true,
        payer: typeof rawSettlement.payer === "string" ? rawSettlement.payer : null }
    : undefined;
  const kind = typeof p.kind === "string" && LIST_KINDS.includes(p.kind) ? p.kind as Kind : undefined;
  return {
    status: "send", actor: p.actor, batches, ...(kind ? { kind } : {}), ...(bill ? { bill } : {}), ...(settlement ? { settlement } : {}),
    list: { name: list.name, emoji: typeof list.emoji === "string" ? list.emoji : "", type: typeof list.type === "string" ? list.type : "" },
  };
}

const COUNT = (n: unknown): n is number => typeof n === "number" && Number.isSafeInteger(n) && n >= 0;

/** clearlist_prepare_live_update's answer. A target that isn't well formed is left out (as a malformed device is). */
export function livePrepared(value: unknown): LivePrepared {
  const p: Record<string, unknown> = isObject(value) ? value : {};
  if (p.status === "nothing") return { status: "nothing" };
  if (p.status === "forbidden") return { status: "forbidden" };
  if (p.status === "wait" && typeof p.retry_after === "number") return { status: "wait", retry_after: p.retry_after };
  if (p.status !== "send" || !Array.isArray(p.targets)) throw new Error("Invalid live update");
  const targets = p.targets.flatMap((raw): LiveTarget[] => {
    const t: Record<string, unknown> = isObject(raw) ? raw : {};
    const environment = t.environment === "production" || t.environment === "sandbox" ? t.environment as ApnsEnvironment : null;
    if (!environment || typeof t.device !== "string" || !COUNT(t.checked) || !COUNT(t.total) || t.checked > t.total) return [];
    if (t.platform === "apns") {
      return typeof t.token === "string" && TOKENS.apns.test(t.token) && TOKENS.apns.test(t.device)
        ? [{ platform: "apns", environment, token: t.token, device: t.device, lists: [], checked: t.checked, total: t.total }] : [];
    }
    if (t.platform === "fcm" && TOKENS.fcm.test(t.device) && Array.isArray(t.lists) && t.lists.length > 0 && t.lists.length <= 20
        && t.lists.every(id => typeof id === "string" && UUID.test(id))) {
      return [{ platform: "fcm", environment, token: null, device: t.device, lists: (t.lists as string[]).map(id => id.toLowerCase()),
        checked: t.checked, total: t.total }];
    }
    return [];
  });
  return { status: "send", targets };
}

/** A once-per-record preparation (a bill or a payment): the database must answer for the record that was asked about. */
function prepareOne(client: ServiceClient, rpc: string, idArg: string, answeredID: (sent: Extract<Prepared, { status: "send" }>) => string | undefined) {
  return async (listID: string, id: string, actorID: string): Promise<Prepared> => {
    const { data, error } = await client.rpc(rpc, { p_list: listID, [idArg]: id, p_actor: actorID });
    if (error) throw new Error("Notification batch failed");
    const result = prepared(data);
    if (result.status === "send" && answeredID(result) !== id) throw new Error("Invalid notification batch");
    return result;
  };
}

export function supabaseNotifyStore(client: ServiceClient): NotifyStore {
  return {
    user: jwt => jwtUser(client, jwt),
    async prepare(listID, actorID, kind, itemIDs) {
      const { data, error } = await client.rpc("clearlist_prepare_list_notification",
        { p_list: listID, p_actor: actorID, p_kind: kind, p_items: itemIDs });
      if (error) throw new Error("Notification batch failed");
      return prepared(data);
    },
    prepareBill: prepareOne(client, "clearlist_prepare_bill_notification", "p_bill", r => r.bill?.id),
    prepareSettlement: prepareOne(client, "clearlist_prepare_settlement_notification", "p_settlement", r => r.settlement?.id),
    async forget(tokens) {
      const { error } = await client.rpc("clearlist_forget_push_devices", { p_tokens: tokens });
      if (error) throw new Error("Could not forget push devices");
    },
    async prepareLive(listID, actorID) {
      const { data, error } = await client.rpc("clearlist_prepare_live_update", { p_list: listID, p_actor: actorID });
      if (error) throw new Error("Live update failed");
      return livePrepared(data);
    },
    async forgetLive(tokens) {
      const { error } = await client.rpc("clearlist_forget_live_activities", { p_tokens: tokens });
      if (error) throw new Error("Could not forget live activities");
    },
    async keys(tokens) {
      const { data, error } = await client.rpc("clearlist_push_keys_for", { p_tokens: tokens });
      if (error) throw new Error("Push keys lookup failed");
      return parseKeys(data);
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

/** A merchant as it appears in an alert: controls and bidi/zero-width marks removed, whitespace collapsed, at most 40 graphemes. */
export function noticeMerchant(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const text = cleanText(raw);
  if (!text) return null;
  const parts = graphemes(text);
  return parts.length > 40 ? `${parts.slice(0, 39).join("").trim()}\u2026` : text;
}

/** A payment's step, to the other side: "Alex says they paid you £23.40", "Sam confirmed your £23.40", "Sam hasn't
 *  received your £23.40 yet". A converted settle-up nets debts both ways, so its words don't say who paid. The payer
 *  named by someone else's record is cleaned as an actor is. */
export function settlementBody(actor: string, s: SettlementNotice): string {
  const amount = moneyText(s.amount_minor, s.currency);
  if (s.event === "pending") {
    if (s.converted) return `${actor} says you're settled up: ${amount} in total`;
    return s.payer === null ? `${actor} says they paid you ${amount}` : `${actor} says ${cleanText(s.payer) || "Someone"} paid you ${amount}`;
  }
  if (s.event === "confirmed") return s.converted ? `${actor} confirmed your settle-up of ${amount}` : `${actor} confirmed your ${amount}`;
  return s.converted ? `${actor} hasn't agreed to your settle-up of ${amount} yet` : `${actor} hasn't received your ${amount} yet`;
}

/** Every kind's alert. The actor's display name and the list's name and emoji are people's own text: they're
 *  cleaned as a merchant is (no controls, bidi or invisible marks, no line breaks), and an actor with nothing
 *  left is "Someone". */
export function message(kind: Kind, send: Extract<Prepared, { status: "send" }>, batch: Batch): { title: string; body: string } {
  const title = `${cleanText(send.list.emoji)} ${cleanText(send.list.name)}`.trim();
  const actor = cleanText(send.actor) || "Someone";
  if (kind === "bill") {
    const merchant = noticeMerchant(send.bill?.merchant);
    const what = send.bill?.source === "manual" ? "added a bill" : "scanned a receipt";
    return { title, body: `${actor} ${what}${merchant ? ` at ${merchant}` : ""} \u2014 pick what you had` };
  }
  if (kind === "settlement" && send.settlement) {
    return { title, body: settlementBody(actor, send.settlement) };
  }
  const items = itemPhrase(batch.count, batch.names);
  // OWNER REVIEW: the approval wording (docs/groups/DESIGN.md §3.3, lead decision P6).
  if (kind === "pending") return { title, body: `${actor} ticked ${items}. Tap to approve.` };
  if (kind === "reviewed") {
    return { title, body: batch.outcome === "rejected" ? `${actor} didn't approve ${items}` : `${actor} approved ${items}` };
  }
  if (kind === "shopping") return { title, body: `${actor} is at the shop. Add anything you need now.` };
  if (kind === "given") return { title, body: `${actor} gave you ${items}` };
  if (kind === "noted") {
    return { title, body: batch.count === 1 && batch.note && batch.names[0]
      ? `${actor} on ${batch.names[0]}: \u201C${batch.note}\u201D`
      : `${actor} left notes on ${items}` };
  }
  const verb = send.list.type === "todo" ? "ticked off" : "collected";
  return { title, body: batch.all_done ? `${actor} ${verb} ${items}. Everything's done 🎉` : `${actor} ${verb} ${items}` };
}

// ── Handler ─────────────────────────────────────────────────────────────────

function readBody(raw: unknown): { listID: string; kind: Kind; itemIDs: string[]; billID?: string; settlementID?: string } | null {
  const b: Record<string, unknown> = isObject(raw) ? raw : {};
  if (typeof b.listId !== "string" || !UUID.test(b.listId) || typeof b.kind !== "string" || !KINDS.includes(b.kind)) return null;
  const kind = b.kind as Kind;
  const itemIDs = b.itemIds ?? [];
  const idField = kind === "bill" ? "billId" : kind === "settlement" ? "settlementId" : null;
  if (idField) {
    const id = b[idField];
    if (typeof id !== "string" || !UUID.test(id) || !Array.isArray(itemIDs) || itemIDs.length > 0) return null;
    return { listID: b.listId.toLowerCase(), kind, itemIDs: [], [kind === "bill" ? "billID" : "settlementID"]: id.toLowerCase() };
  }
  // A progress report names no item: the database counts.
  if (kind === "progress") return Array.isArray(itemIDs) && itemIDs.length === 0 ? { listID: b.listId.toLowerCase(), kind, itemIDs: [] } : null;
  if (!Array.isArray(itemIDs) || itemIDs.length > 500 || !itemIDs.every(id => typeof id === "string" && UUID.test(id))) return null;
  if ((kind === "given" || kind === "noted") && itemIDs.length === 0) return null;
  return { listID: b.listId.toLowerCase(), kind, itemIDs: itemIDs.map(id => (id as string).toLowerCase()) };
}

// ── Kind "progress": Live Activity counts (docs/widgets/DESIGN.md §7.2) ──────────────────────────────────────────

/** The sealed FCM content of a target's counts: never shown as a notification; every value a string. */
export function liveContent(target: LiveTarget): AlertContent<"live"> {
  return { category: "live", title: "", body: "", thread: "live",
    data: { live: "shopping", listIDs: target.lists.join(","), checked: String(target.checked), total: String(target.total) } };
}

/** Sends every target its counts. APNs: a Live Activity update by the activity's token (push-type liveactivity),
 *  priority 10 when the list is done, else 5. FCM: a sealed "live" message to a device with a key; a device without
 *  one, or every device after a failed key lookup, gets nothing. Dead activity tokens and dead FCM devices are
 *  forgotten. Logs status codes only. */
async function sendProgress(store: NotifyStore, config: PushConfig, fetcher: typeof fetch, targets: LiveTarget[]): Promise<number> {
  const now = Math.floor(Date.now() / 1000);
  const apnsConfig = config.apns, fcmConfig = config.fcm;
  const iphones = targets.filter((t): t is LiveTarget & { token: string } => t.platform === "apns" && t.token !== null);
  const apns = apnsConfig && iphones.length ? { config: apnsConfig, jwt: await providerToken(apnsConfig) } : null;
  const androids = fcmConfig ? targets.filter(t => t.platform === "fcm") : [];
  const keys = await lookupKeys(store.keys?.bind(store), androids.map(t => t.device), () => console.error("Push keys lookup failed"));
  const sealed = (await Promise.all(androids.map(async t =>
    ({ device: t.device, message: await fcmMessageFor(liveContent(t), deliveryFor(t.device, keys, config.policy)) }))))
    .flatMap(({ device, message }) => message ? [{ device, message }] : []);
  // Google unreachable: Android updates fail this round, iPhone ones still go.
  const fcm = fcmConfig && sealed.length
    ? await fcmAccessToken(fcmConfig, fetcher).then(token => ({ config: fcmConfig, token }),
        () => { console.error("FCM access token failed"); return null; })
    : null;

  const sends: Promise<[Platform, PushResult]>[] = [];
  if (apns) {
    for (const t of iphones) {
      const payload = liveActivityPayload({ checkedCount: t.checked, totalItems: t.total }, now);
      sends.push(sendLiveActivityPush(fetcher, apns.config, apns.jwt, t.token, t.environment, payload, t.checked === t.total ? 10 : 5, now)
        .then((r): [Platform, PushResult] => ["apns", r]));
    }
  }
  if (fcm) {
    for (const s of sealed) {
      sends.push(sendFcmMessage(fetcher, fcm.config, fcm.token, s.device, s.message).then((r): [Platform, PushResult] => ["fcm", r]));
    }
  }
  const results = await Promise.all(sends);
  const dead = ([platform, r]: [Platform, PushResult]) => platform === "apns" ? isDeadActivityToken(r) : isDeadFcmToken(r);
  const deadActivities = results.filter(r => r[0] === "apns" && dead(r)).map(([, r]) => r.token);
  const deadDevices = results.filter(r => r[0] === "fcm" && dead(r)).map(([, r]) => r.token);
  if (deadActivities.length) await store.forgetLive(deadActivities).catch(() => console.error("Could not forget live activities"));
  if (deadDevices.length) await store.forget(deadDevices).catch(() => console.error("Could not forget push devices"));
  for (const result of results) {
    const [platform, r] = result;
    if (r.status !== 200 && !dead(result)) console.error(`${platform === "apns" ? "APNs" : "FCM"} ${r.status} ${logCode(r.reason)}`);
  }
  return results.filter(([, r]) => r.status === 200).length;
}

/** POST { listId, kind: "collected" | "shopping" | "pending" | "reviewed" | "given" | "noted", itemIds? }, { listId, kind: "bill", billId },
 *  { listId, kind: "settlement", settlementId } or { listId, kind: "progress" } as the acting member. */
export function createNotifyHandler(store: NotifyStore, config: PushConfig, fetcher: typeof fetch = fetch) {
  return postHandler(async req => {
    const user = await authenticate(req, jwt => store.user(jwt));
    if (user instanceof Response) return user;
    // Unconfigured: refuse before recording a batch nobody would receive.
    if (!config.apns && !config.fcm) return json({ error: "Push notifications aren't set up yet", code: "push_unconfigured" }, 503);

    const body = readBody(await req.json().catch(() => null));
    if (!body) return error(400, "Invalid notification request");

    if (body.kind === "progress") {
      let live: LivePrepared;
      try {
        live = await store.prepareLive(body.listID, user.id);
      } catch {
        console.error("Live update failed");
        return error(500, "Could not prepare notifications");
      }
      if (live.status === "forbidden") return error(403, "Not a member who can edit this list");
      if (live.status === "wait") return json({ error: "Too soon", retryAfter: live.retry_after }, 429);
      if (live.status === "nothing") return json({ sent: 0 });
      return json({ sent: await sendProgress(store, config, fetcher, live.targets) });
    }

    let batch: Prepared;
    try {
      batch = body.billID
        ? await store.prepareBill(body.listID, body.billID, user.id)
        : body.settlementID
          ? await store.prepareSettlement(body.listID, body.settlementID, user.id)
          : await store.prepare(body.listID, user.id, body.kind, body.itemIDs);
      // A payment's alert needs its step and amount: a send without them is the database's mistake.
      if (body.settlementID && batch.status === "send" && !batch.settlement) throw new Error("Invalid notification batch");
    } catch {
      console.error("Notification batch failed");
      return error(500, "Could not prepare notifications");
    }
    if (batch.status === "forbidden") {
      return error(403, body.billID ? "Not allowed to announce this bill"
        : body.settlementID ? "Not allowed to announce this payment" : "Not a member who can edit this list");
    }
    if (batch.status === "wait") return json({ error: "Too soon", retryAfter: batch.retry_after }, 429);
    if (batch.status === "nothing") return json({ sent: 0 });

    // A bill's or a payment's id rides along, so a tap opens it.
    const opens: Record<string, string> | null = body.billID ? { billID: body.billID }
      : body.settlementID ? { settlementID: body.settlementID } : null;
    // One alert per batch, sent to each of its devices: sealed for a device with a key (docs/gdpr/PUSH_E2E.md).
    // The database may prepare another kind than was asked for ("collected" under approval is "pending").
    const kind = batch.kind ?? body.kind;
    const sends = batch.batches.flatMap(b => {
      const alert = message(kind, batch, b);
      const content: AlertContent = { category: "list", ...alert, thread: body.listID, data: { listID: body.listID, ...(opens ?? {}) } };
      return b.devices.map(device => ({ device, content }));
    });
    const apnsConfig = config.apns, fcmConfig = config.fcm;
    const apns = apnsConfig && sends.some(s => s.device.platform === "apns")
      ? { config: apnsConfig, jwt: await providerToken(apnsConfig) } : null;
    // Google unreachable: Android alerts fail this round, iPhone ones still go.
    const fcm = fcmConfig && sends.some(s => s.device.platform === "fcm")
      ? await fcmAccessToken(fcmConfig, fetcher).then(token => ({ config: fcmConfig, token }),
          () => { console.error("FCM access token failed"); return null; })
      : null;
    // The keys of the devices a configured service reaches. A failed lookup sends everyone the generic text, never plaintext.
    const reachable = sends.filter(s => s.device.platform === "apns" ? apns : fcm);
    const keys = await lookupKeys(store.keys?.bind(store), reachable.map(s => s.device.token),
      () => console.error("Push keys lookup failed"));
    const results = await Promise.all(reachable.map(async ({ device, content }): Promise<[Platform, PushResult]> => {
      const delivery = deliveryFor(device.token, keys, config.policy);
      if (device.platform === "apns" && apns) {
        return ["apns", await sendPush(fetcher, apns.config, apns.jwt, device, await apnsPayloadFor(content, delivery))];
      }
      return ["fcm", await sendFcmMessage(fetcher, fcm!.config, fcm!.token, device.token, await fcmMessageFor(content, delivery))];
    }));
    const dead = ([platform, r]: [Platform, PushResult]) => platform === "apns" ? isDeadToken(r) : isDeadFcmToken(r);
    const forgotten = results.filter(dead).map(([, r]) => r.token);
    if (forgotten.length) await store.forget(forgotten).catch(() => console.error("Could not forget push devices"));
    for (const result of results) {
      const [platform, r] = result;
      if (r.status !== 200 && !dead(result)) console.error(`${platform === "apns" ? "APNs" : "FCM"} ${r.status} ${logCode(r.reason)}`);
    }
    return json({ sent: results.filter(([, r]) => r.status === 200).length });
  });
}
