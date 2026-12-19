/** End-to-end encrypted push alert text (docs/gdpr/PUSH_E2E.md; GDPR findings 3P-04 to 3P-07).
 *
 *  A device registers a random 256-bit key with its push token (`clearlist_register_push_device(..., p_key)`). For a device
 *  with a key, every notifier seals what the person sees (title, body, thread and the routing ids) with AES-256-GCM, so
 *  Apple (APNs) and Google (FCM) carry only ciphertext and a generic "ClearList" / "New activity". The iPhone's
 *  Notification Service Extension and the Android app's FirebaseMessagingService open it and show today's text.
 *
 *  A device with no key (an older app) gets today's plaintext alert while `PUSH_LEGACY_PLAINTEXT` is not "off" (the
 *  transition); once it is off, such a device gets the generic text with today's routing ids. A failed key lookup never
 *  falls back to plaintext: every device of that send gets the generic text.
 *
 *  Category "live" (list-notify's kind "progress", docs/widgets/DESIGN.md §7.3) carries a shopping Live Activity's counts to an
 *  Android device: sealed for a device with a key, and nothing at all for one without (no plaintext, no generic alert).
 *
 *  Keys are held in memory for one send only and never logged, returned or put in an error message. */

import { FCM_CHANNEL, INBOX_FCM_CHANNEL } from "./fcm.ts";
import { graphemes } from "./notice-text.ts";

/** The envelope's version (`v`). A device shows the generic text for any version it doesn't know. */
export const E2E_VERSION = 1;
/** What Apple and Google see, and what a device shows when it can't open the envelope. */
export const GENERIC_ALERT: Readonly<{ title: string; body: string }> = Object.freeze({ title: "ClearList", body: "New activity" });
/** The plaintext is padded with spaces to a multiple of this, so its length says little about the text. */
export const PAD_BLOCK = 256;
/** The largest plaintext (after padding): its envelope stays well inside APNs' and FCM's 4096-byte payloads. */
export const MAX_PLAINTEXT_BYTES = 2048;
/** When an alert is over [MAX_PLAINTEXT_BYTES], its title is cut first to this many graphemes and this many bytes (as
 *  JSON), so the body keeps most of the room. */
export const TITLE_MAX_GRAPHEMES = 200;
export const TITLE_MAX_BYTES = 512;
/** How long APNs and FCM hold an undelivered alert (`apns-expiration`, FCM `ttl`): one day. */
export const PUSH_TTL_SECONDS = 24 * 60 * 60;

/** The clear category: which kind of message, and so which Android channel. Content-free. "live" is a shopping Live
 *  Activity's counts (docs/widgets/DESIGN.md §7.3): a device never shows a notification for it, and it is only ever sent
 *  sealed. */
export type PushCategory = "list" | "inbox" | "live";
/** The categories a person sees as an alert. */
export type AlertCategory = Exclude<PushCategory, "live">;
const CATEGORIES: readonly string[] = ["list", "inbox", "live"];

/** One alert as a person sees it and as the apps route it: the same for APNs and FCM, sealed or not. `AlertContent<"live">`
 *  (or `AlertContent<PushCategory>`) is a Live Activity's counts: title and body empty, the counts in `data`, sealed only. */
export interface AlertContent<C extends PushCategory = AlertCategory> {
  category: C;
  title: string;
  body: string;
  /** Today's APNs thread-id: the list's id, or "inbox". */
  thread: string;
  /** Today's routing keys, exactly as they ride in a plaintext alert (APNs custom keys, FCM `data`): `listID`,
   *  `billID`, `settlementID`; `inbox`, `importID`. */
  data: Record<string, string>;
  /** Today's APNs `aps.category`, when it has one ("inbox"). */
  apnsCategory?: string;
}

/** What a device opens: the sealed part of an [AlertContent]. */
export interface OpenedAlert {
  title: string;
  body: string;
  thread: string;
  data: Record<string, string>;
}

/** The envelope Apple and Google carry (APNs: the object under `e2e`; FCM: the `data` map, every value a string). */
export interface Envelope {
  v: number;
  /** The key's id: the first 4 bytes of SHA-256(key), lowercase hex. */
  kid: string;
  cat: PushCategory;
  /** A fresh random UUID per message; bound into the AAD with `v` and `cat`. */
  id: string;
  /** The 96-bit nonce, standard base64. */
  n: string;
  /** Ciphertext followed by the 128-bit tag, standard base64. */
  c: string;
}

/** The owner's switch for devices without a key (`PUSH_LEGACY_PLAINTEXT`). */
export interface PushPolicy {
  /** True (the default, the transition): such a device gets today's plaintext alert. False: the generic text. */
  legacyPlaintext: boolean;
}
export const DEFAULT_PUSH_POLICY: PushPolicy = Object.freeze({ legacyPlaintext: true });

/** `PUSH_LEGACY_PLAINTEXT`: "off" (any case) switches plaintext off for devices without a key; anything else, or unset, keeps it. */
export function pushPolicy(value: string | undefined): PushPolicy {
  return { legacyPlaintext: (value ?? "").trim().toLowerCase() !== "off" };
}

/** How one device is sent to. */
export type Delivery =
  | { mode: "sealed"; key: Uint8Array<ArrayBuffer> }
  | { mode: "legacy" }
  | { mode: "generic" };

// ── Encoding ────────────────────────────────────────────────────────────────────────────────────────────────────────

const encoder = new TextEncoder();
const STANDARD_BASE64 = /^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/;
/** A 32-byte key in canonical standard base64: 43 characters, the last carrying no stray bits, and one "=". */
const KEY_BASE64 = /^[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=$/;

/** Standard base64 (RFC 4648 section 4) with padding. */
export function toBase64(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s);
}

/** Standard base64 with padding, or null. */
export function fromBase64(text: string): Uint8Array<ArrayBuffer> | null {
  if (typeof text !== "string" || !STANDARD_BASE64.test(text)) return null;
  try {
    const s = atob(text);
    const out = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
    return out;
  } catch {
    return null;
  }
}

/** A device key as the database hands it over (standard base64 of 32 bytes, not all zero), or null. */
export function decodeDeviceKey(text: unknown): Uint8Array<ArrayBuffer> | null {
  if (typeof text !== "string" || !KEY_BASE64.test(text)) return null;
  const key = fromBase64(text);
  return key && key.length === 32 && key.some(b => b !== 0) ? key : null;
}

/** The key's id: the first 4 bytes of SHA-256(key), as 8 lowercase hex digits. */
export async function keyID(key: Uint8Array): Promise<string> {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new Uint8Array(key)));
  return Array.from(digest.slice(0, 4), b => b.toString(16).padStart(2, "0")).join("");
}

/** The additional authenticated data: `clearlist-push:<v>:<cat>:<id>`, UTF-8. */
export function aadText(category: string, id: string, version: number = E2E_VERSION): string {
  return `clearlist-push:${version}:${category}:${id}`;
}

// ── The plaintext ───────────────────────────────────────────────────────────────────────────────────────────────────

/** Lone UTF-16 surrogates become U+FFFD, so the plaintext is valid UTF-8 a device's JSON parser accepts. */
const wellFormed = (text: string) => text.replace(/\p{Cs}/gu, "\uFFFD");
const sealedJSON = (o: OpenedAlert) => JSON.stringify({ title: o.title, body: o.body, thread: o.thread, data: o.data });
const byteLength = (text: string) => encoder.encode(text).length;

/** The first [n] graphemes of [text] (an ellipsis in the last place when cut); "" for 0. */
function cut(text: string, n: number): string {
  const parts = graphemes(text);
  if (parts.length <= n) return text;
  return n <= 0 ? "" : `${parts.slice(0, n - 1).join("").trimEnd()}\u2026`;
}

/** The largest n in [0, max] with fits(n), fits being monotone; 0 when none. */
function largest(max: number, fits: (n: number) => boolean): number {
  let lo = 0, hi = max;
  while (lo < hi) {
    const mid = Math.ceil((lo + hi) / 2);
    if (fits(mid)) lo = mid; else hi = mid - 1;
  }
  return lo;
}

/** The alert to seal, cut to [MAX_PLAINTEXT_BYTES] once padded: the title to [TITLE_MAX_GRAPHEMES] and [TITLE_MAX_BYTES]
 *  first, then the body, then (never in practice) the title again, each by graphemes with an ellipsis. Most alerts are far
 *  below the limit and come back unchanged; so is an empty title (a "live" message has one). */
export function fitAlert(content: AlertContent<PushCategory>): OpenedAlert {
  const thread = wellFormed(content.thread);
  const data = Object.fromEntries(Object.entries(content.data).map(([k, v]) => [wellFormed(k), wellFormed(v)]));
  const fits = (title: string, body: string) => padded(byteLength(sealedJSON({ title, body, thread, data }))) <= MAX_PLAINTEXT_BYTES;
  let title = wellFormed(content.title), body = wellFormed(content.body);
  if (fits(title, body)) return { title, body, thread, data };
  title = cut(title, TITLE_MAX_GRAPHEMES);
  const t = title;
  title = cut(t, largest(graphemes(t).length, n => byteLength(JSON.stringify(cut(t, n))) <= TITLE_MAX_BYTES));
  const b = largest(graphemes(body).length, n => fits(title, cut(body, n)));
  body = cut(body, b);
  if (!fits(title, body)) title = cut(title, largest(graphemes(title).length, n => fits(cut(title, n), body)));
  // Only routing data that can't fit is left (never, for ids): the generic text with it.
  return fits(title, body) ? { title, body, thread, data } : { ...GENERIC_ALERT, thread, data: {} };
}

const padded = (length: number) => Math.max(PAD_BLOCK, Math.ceil(length / PAD_BLOCK) * PAD_BLOCK);

/** The bytes sealed: the alert's JSON, UTF-8, followed by spaces (0x20) up to a multiple of [PAD_BLOCK]. */
export function plaintextBytes(alert: OpenedAlert): Uint8Array<ArrayBuffer> {
  const raw = encoder.encode(sealedJSON(alert));
  const out = new Uint8Array(padded(raw.length)).fill(0x20);
  out.set(raw);
  return out;
}

// ── Sealing and opening ─────────────────────────────────────────────────────────────────────────────────────────────

/** Seals [content] for the device holding [key]. [id] and [nonce] are for the test vectors only: a send draws fresh ones. */
export async function sealAlert(key: Uint8Array, content: AlertContent<PushCategory>,
  fixed: { id?: string; nonce?: Uint8Array } = {}): Promise<Envelope> {
  const id = fixed.id ?? crypto.randomUUID();
  const nonce = new Uint8Array(fixed.nonce ?? crypto.getRandomValues(new Uint8Array(12)));
  if (nonce.length !== 12 || key.length !== 32) throw new Error("Invalid push sealing input");
  const aesKey = await crypto.subtle.importKey("raw", new Uint8Array(key), { name: "AES-GCM" }, false, ["encrypt"]);
  const sealed = await crypto.subtle.encrypt(
    { name: "AES-GCM", iv: nonce, additionalData: encoder.encode(aadText(content.category, id)), tagLength: 128 },
    aesKey, plaintextBytes(fitAlert(content)));
  return { v: E2E_VERSION, kid: await keyID(key), cat: content.category, id, n: toBase64(nonce), c: toBase64(new Uint8Array(sealed)) };
}

const isStringMap = (v: unknown): v is Record<string, string> =>
  typeof v === "object" && v !== null && !Array.isArray(v) && Object.values(v).every(x => typeof x === "string");

/** The reference opener: exactly what a device does (docs/gdpr/PUSH_E2E.md section 5). [envelope] is the APNs `e2e`
 *  object or the FCM `data` map (where `v` is the string "1"); [keys] are the device's current and recent keys. Null means
 *  "show the generic text": an unknown version or category, no key with that id, a failed tag, or a plaintext that isn't
 *  the alert's JSON. */
export async function openAlert(keys: Uint8Array[], envelope: Record<string, unknown>): Promise<OpenedAlert | null> {
  try {
    const v = typeof envelope.v === "string" ? Number(envelope.v) : envelope.v;
    const { kid, cat, id, n, c } = envelope;
    if (v !== E2E_VERSION || typeof kid !== "string" || typeof cat !== "string" || !CATEGORIES.includes(cat)
        || typeof id !== "string" || typeof n !== "string" || typeof c !== "string") return null;
    const nonce = fromBase64(n), sealed = fromBase64(c);
    if (!nonce || nonce.length !== 12 || !sealed || sealed.length < 16) return null;
    for (const key of keys) {
      if (key.length !== 32 || await keyID(key) !== kid) continue;
      const aesKey = await crypto.subtle.importKey("raw", new Uint8Array(key), { name: "AES-GCM" }, false, ["decrypt"]);
      let plain: Uint8Array;
      try {
        plain = new Uint8Array(await crypto.subtle.decrypt(
          { name: "AES-GCM", iv: nonce, additionalData: encoder.encode(aadText(cat, id)), tagLength: 128 }, aesKey, sealed));
      } catch {
        continue; // another key with the same id (never in practice): try it
      }
      let end = plain.length;
      while (end > 0 && plain[end - 1] === 0x20) end--;
      const parsed = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(plain.subarray(0, end)));
      if (typeof parsed?.title !== "string" || typeof parsed?.body !== "string") return null;
      return { title: parsed.title, body: parsed.body, thread: typeof parsed.thread === "string" ? parsed.thread : "",
        data: isStringMap(parsed.data) ? parsed.data : {} };
    }
    return null;
  } catch {
    return null;
  }
}

// ── Which delivery, per device ──────────────────────────────────────────────────────────────────────────────────────

/** The database's answer (`clearlist_push_keys_for`): token to base64 key. Anything malformed is left out. */
export function parseKeys(data: unknown): Map<string, string> {
  const out = new Map<string, string>();
  if (!Array.isArray(data)) return out;
  for (const row of data) {
    if (row && typeof row === "object" && typeof row.token === "string" && typeof row.key === "string") out.set(row.token, row.key);
  }
  return out;
}

/** [keys] null means the lookup failed: nobody gets plaintext, everybody the generic text. A stored key that won't decode
 *  also gives the generic text (never plaintext: that device asked for sealed alerts). */
export function deliveryFor(token: string, keys: Map<string, string> | null, policy: PushPolicy = DEFAULT_PUSH_POLICY): Delivery {
  if (keys === null) return { mode: "generic" };
  if (keys.has(token)) {
    const key = decodeDeviceKey(keys.get(token));
    return key ? { mode: "sealed", key } : { mode: "generic" };
  }
  return policy.legacyPlaintext ? { mode: "legacy" } : { mode: "generic" };
}

/** Every device's key, or null when the lookup failed. A store without a key lookup has no keys. Never throws, never
 *  logs a key: [onFailure] gets no argument. */
export async function lookupKeys(lookup: ((tokens: string[]) => Promise<Map<string, string>>) | undefined, tokens: string[],
  onFailure: () => void = () => {}): Promise<Map<string, string> | null> {
  const unique = [...new Set(tokens)];
  if (!lookup || unique.length === 0) return new Map();
  try {
    return await lookup(unique);
  } catch {
    onFailure();
    return null;
  }
}

// ── Payloads ────────────────────────────────────────────────────────────────────────────────────────────────────────

/** Today's APNs payload, with [alert] as its text (the content's own for a legacy device, the generic text otherwise). */
export function apnsAlertPayload(content: AlertContent, alert: { title: string; body: string } = content): Record<string, unknown> {
  return {
    aps: {
      alert: { title: alert.title, body: alert.body }, sound: "default", "thread-id": content.thread,
      ...(content.apnsCategory ? { category: content.apnsCategory } : {}),
    },
    ...content.data,
  };
}

/** A sealed APNs payload: the generic alert, `mutable-content` so the Notification Service Extension runs, the category
 *  as the thread (the extension sets the real one), and the envelope. No id, name or text in clear. */
export function apnsSealedPayload(content: AlertContent, envelope: Envelope): Record<string, unknown> {
  return {
    aps: {
      alert: { ...GENERIC_ALERT }, sound: "default", "mutable-content": 1, "thread-id": content.category,
      ...(content.apnsCategory ? { category: content.apnsCategory } : {}),
    },
    e2e: envelope,
  };
}

/** An FCM v1 message without its token. */
export interface FcmMessage {
  notification?: { title: string; body: string };
  data: Record<string, string>;
  android: { priority: "HIGH"; ttl: string; notification?: { channel_id: string; sound: string } };
}

/** The Android channel a category's alerts use (the app creates both). */
export const channelFor = (category: PushCategory): string => category === "inbox" ? INBOX_FCM_CHANNEL : FCM_CHANNEL;

/** Today's FCM message, with [alert] as its text. */
export function fcmAlertMessage(content: AlertContent, alert: { title: string; body: string } = content): FcmMessage {
  return {
    notification: { title: alert.title, body: alert.body },
    data: content.data,
    android: { priority: "HIGH", ttl: `${PUSH_TTL_SECONDS}s`, notification: { channel_id: channelFor(content.category), sound: "default" } },
  };
}

/** A sealed FCM message: data only (so the app's FirebaseMessagingService always runs and posts the alert itself), the
 *  envelope's fields as strings. */
export function fcmSealedMessage(envelope: Envelope): FcmMessage {
  return {
    data: { v: String(envelope.v), kid: envelope.kid, cat: envelope.cat, id: envelope.id, n: envelope.n, c: envelope.c },
    android: { priority: "HIGH", ttl: `${PUSH_TTL_SECONDS}s` },
  };
}

/** The APNs payload for one device. */
export async function apnsPayloadFor(content: AlertContent, delivery: Delivery): Promise<Record<string, unknown>> {
  if (delivery.mode === "sealed") return apnsSealedPayload(content, await sealAlert(delivery.key, content));
  return apnsAlertPayload(content, delivery.mode === "legacy" ? content : GENERIC_ALERT);
}

/** The FCM message for one device. A "live" message goes sealed or not at all: null for a device without a usable key
 *  (no plaintext and no generic alert, so nothing is sent). */
export async function fcmMessageFor(content: AlertContent, delivery: Delivery): Promise<FcmMessage>;
export async function fcmMessageFor(content: AlertContent<PushCategory>, delivery: Delivery): Promise<FcmMessage | null>;
export async function fcmMessageFor(content: AlertContent<PushCategory>, delivery: Delivery): Promise<FcmMessage | null> {
  if (delivery.mode === "sealed") return fcmSealedMessage(await sealAlert(delivery.key, content));
  if (!isAlert(content)) return null;
  return fcmAlertMessage(content, delivery.mode === "legacy" ? content : GENERIC_ALERT);
}

const isAlert = (content: AlertContent<PushCategory>): content is AlertContent => content.category !== "live";
