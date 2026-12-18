/** The Smart Inbox notifier (S2-13; docs/universal-inbox/BRIEF.md sections 1 and 4, CONTRACT.md sections 16.6 and 18): the
 *  optional daily digest and the urgent exception alerts, sent as content-free pushes. An instant worker pass runs it (see
 *  `createThrottledNotify`), so no new schedule is needed; a lost pass only delays a send.
 *
 *  What it does, per account:
 *    1. gathers the SQL candidates (`inbox_notify_candidates`: digests and urgent bookings, already suppressed for low value,
 *       repeats and the daily cap) and the proactive findings over the account's own import actions and shared trips
 *       (`proactiveForOwner`: an overlap becomes the urgent reason `time_conflict`);
 *    2. holds what must not go now, without recording it: urgent alerts in quiet hours (22:00 to 07:00 local), a digest from
 *       22:00 local (it goes tomorrow), anything for an account with no device;
 *    3. claims each send with `inbox_notify_record` BEFORE sending, so a send happens at most once, and a failed send is not
 *       retried (the item stays in the app and in the next digest);
 *    4. sends ONE push per account per pass: urgent and digest are grouped, and a single urgent alert carries its import id.
 *
 *  Android devices (FCM) get the same plan as a data message (`inbox` and an optional `importID`) on the channel `smart_inbox`;
 *  they share the claims, the quiet hours and the one-push-per-account rule with iPhones.
 *
 *  The payload carries no content: a generic count ("3 items need a look") and, for one urgent alert, an opaque import id
 *  for the deep link. Never a document's text, a merchant, a name, a place or an amount: push payloads show on a lock screen.
 *  A device with an end-to-end key gets even that sealed (`_shared/push-e2e.ts`, docs/gdpr/PUSH_E2E.md): Apple and Google
 *  see "ClearList" / "New activity" and the category `inbox`. Logs hold counts only. */

import { proactiveForOwner, type ActionRow, type Finding, type SharedTripRows } from "../_shared/inbox/checks.ts";
import { fcmAccessToken, isDeadFcmToken, sendFcmMessage, type FcmConfig } from "../_shared/fcm.ts";
import { isDeadToken, providerToken, sendPush, type ApnsConfig, type Device } from "../_shared/push.ts";
import {
  type AlertContent, apnsAlertPayload, apnsPayloadFor, deliveryFor, fcmMessageFor, lookupKeys, parseKeys, type PushPolicy,
} from "../_shared/push-e2e.ts";

export const NOTIFY_LIMITS = {
  /** Accounts handled in one pass. */
  owners: 200,
  /** Urgent alerts claimed for one account in one pass (the database also caps an account at 5 in 24 hours). */
  urgentPerOwner: 5,
  /** Local hours: urgent alerts wait from this hour to the next morning's, and a digest isn't sent from the first on. */
  quietFromHour: 22,
  quietUntilHour: 7,
  /** The least time between two runs in one isolate. */
  everyMs: 5 * 60_000,
} as const;

export interface DigestCandidate {
  owner_id: string; local_day: string; time_zone: string; unresolved: number; total: number; new: number;
  groups: { group: string; count: number; new: number; low_value: boolean; import_ids: string[] }[];
}
export interface UrgentCandidate {
  owner_id: string; import_id: string; action_id: string; kind: string; reason: string; version: number; updated_at: string;
}
/** A push device: an iPhone (APNs, the default) or an Android phone (FCM). */
export type NotifyDevice = Device & { platform?: "apns" | "fcm" };
export interface NotifyContext { time_zone: string; today: string; actions: ActionRow[]; shared_trips: SharedTripRows[]; devices: NotifyDevice[] }
export interface NotifyOwner { owner_id: string; digest: boolean; urgent: boolean }

export interface NotifyStore {
  candidates(limit: number): Promise<{ digest: DigestCandidate[]; urgent: UrgentCandidate[] }>;
  owners(limit: number): Promise<NotifyOwner[]>;
  context(owner: string): Promise<NotifyContext>;
  /** The claim: true the first time, false when it was already recorded (do not send). */
  record(owner: string, kind: "digest" | "urgent", ref: Record<string, unknown>): Promise<boolean>;
  forget(tokens: string[]): Promise<void>;
  /** The devices' end-to-end keys (`clearlist_push_keys_for`): token to base64 key. A store without it has no keys. */
  keys?(tokens: string[]): Promise<Map<string, string>>;
}

export interface NotifyDeps {
  store: NotifyStore;
  /** APNs; null when its secrets aren't set: nothing is claimed, so nothing is lost. */
  push: { config: ApnsConfig; fetcher: typeof fetch } | null;
  /** FCM (Android); null or left out when its secrets aren't set: Android devices are then skipped, nothing is claimed for them. */
  fcm?: { config: FcmConfig; fetcher: typeof fetch } | null;
  now: () => number;
  log?: (line: Record<string, string | number | boolean>) => void;
  /** `PUSH_LEGACY_PLAINTEXT` (`_shared/push-e2e.ts`); left out, a device without a key gets today's alert. */
  policy?: PushPolicy;
}

export interface NotifySummary {
  owners: number; digests: number; urgent: number; pushes: number; delivered: number; held: number; suppressed: number; failed: number;
  stopped?: "unconfigured" | "candidates_failed";
}

// ── The payload: content-free ────────────────────────────────────────────────────────────────────────────────────────

export interface PushPlan { kind: "digest" | "urgent"; count: number; importID?: string }

/** The alert as the person sees it and the apps route it: a generic text (a count); the only data is the kind and, for one
 *  urgent alert, the import's id (a random uuid that means nothing without the signed-in account). */
export function alertContent(plan: PushPlan): AlertContent {
  const n = Math.max(1, Math.min(999, Math.floor(plan.count)));
  return {
    category: "inbox", title: "Smart Inbox", body: `${n} ${n === 1 ? "item needs" : "items need"} a look`, thread: "inbox",
    data: { inbox: plan.kind, ...(plan.importID ? { importID: plan.importID } : {}) }, apnsCategory: "inbox",
  };
}

/** The one plaintext payload shape (a device without a key): [alertContent] as today's APNs payload. */
export function pushPayload(plan: PushPlan): Record<string, unknown> {
  return apnsAlertPayload(alertContent(plan));
}

/** The same plan as an FCM message: the generic alert text and the data keys the Android app routes on (`inbox`, `importID`). */
export function fcmMessage(plan: PushPlan): { alert: { title: string; body: string }; data: Record<string, string> } {
  const c = alertContent(plan);
  return { alert: { title: c.title, body: c.body }, data: c.data };
}

// ── Time ────────────────────────────────────────────────────────────────────────────────────────────────────────────

/** The hour (0 to 23) at [ms] in [zone]; UTC for a zone this runtime doesn't know. */
export function localHour(ms: number, zone: string): number {
  const read = (z: string) => Number(new Intl.DateTimeFormat("en-GB", { timeZone: z, hour: "2-digit", hourCycle: "h23" }).format(new Date(ms)));
  try { return read(zone) % 24; } catch { return read("UTC") % 24; }
}
export const inQuietHours = (hour: number): boolean => hour >= NOTIFY_LIMITS.quietFromHour || hour < NOTIFY_LIMITS.quietUntilHour;

// ── Findings as urgent alerts ───────────────────────────────────────────────────────────────────────────────────────

/** The reason a proactive finding is recorded under: an overlap is `time_conflict` (CONTRACT §16.6), the rest keep their check's name. */
export const reasonFor = (f: Finding): string => f.check === "overlap" ? "time_conflict" : f.check;

/** The import action a finding is about, so its alert can be claimed against it: the action that planned one of its refs,
 *  else the newest action of the trip it concerns. Null when it concerns only a shared trip with no import (it goes in the digest). */
export function actionFor(f: Finding, actions: ActionRow[]): ActionRow | null {
  const refs = new Set(f.refs);
  const hits = actions.filter((a) => {
    const ids = (a.payload?.new_ids ?? {}) as { trip?: unknown; plans?: unknown };
    const plans = Array.isArray(ids.plans) ? ids.plans : [];
    return refs.has(a.id) || (typeof ids.trip === "string" && refs.has(ids.trip)) || plans.some((p) => typeof p === "string" && refs.has(p))
      || (typeof a.match?.reuse_trip_id === "string" && refs.has(a.match.reuse_trip_id))
      || [...refs].some((r) => r.startsWith(`${a.id}-`)) || refs.has(`import-${a.import_id ?? a.id}`);
  });
  return hits.length === 0 ? null : hits[hits.length - 1]!;
}

/** Digest findings that never earn a line in a push count by themselves: a recipe suggestion is low value. */
const countsInDigest = (f: Finding) => f.check !== "recipe_suggestion";

// ── The run ─────────────────────────────────────────────────────────────────────────────────────────────────────────

const empty = (): NotifySummary => ({ owners: 0, digests: 0, urgent: 0, pushes: 0, delivered: 0, held: 0, suppressed: 0, failed: 0 });

/** Gathers, groups, suppresses and sends one round. Never throws. */
export async function runNotify(deps: NotifyDeps): Promise<NotifySummary> {
  const summary = empty();
  const log = (line: Record<string, string | number | boolean>) => { try { deps.log?.(line); } catch { /* a log never stops a send */ } };
  if (!deps.push && !deps.fcm) { summary.stopped = "unconfigured"; log({ event: "notify", stopped: "unconfigured" }); return summary; }
  let digests: DigestCandidate[], urgents: UrgentCandidate[], owners: NotifyOwner[];
  try {
    const c = await deps.store.candidates(NOTIFY_LIMITS.owners);
    digests = c.digest; urgents = c.urgent;
    owners = await deps.store.owners(NOTIFY_LIMITS.owners);
  } catch { summary.stopped = "candidates_failed"; log({ event: "notify", stopped: "candidates_failed" }); return summary; }

  // One plan per account: the flags the candidates imply (they only list accounts that admit the kind), plus the owners query's.
  const plans = new Map<string, { digest: DigestCandidate | null; urgent: UrgentCandidate[]; wantsDigest: boolean; wantsUrgent: boolean }>();
  const plan = (id: string) => {
    let p = plans.get(id);
    if (!p) { p = { digest: null, urgent: [], wantsDigest: false, wantsUrgent: false }; plans.set(id, p); }
    return p;
  };
  for (const o of owners) { const p = plan(o.owner_id); p.wantsDigest ||= o.digest; p.wantsUrgent ||= o.urgent; }
  for (const d of digests) { const p = plan(d.owner_id); p.digest = d; p.wantsDigest = true; }
  for (const u of urgents) { const p = plan(u.owner_id); p.urgent.push(u); p.wantsUrgent = true; }

  const apnsToken = deps.push ? await providerToken(deps.push.config).catch(() => null) : null;
  let fcmToken: string | null | undefined; // undefined until first needed
  for (const [owner, p] of [...plans].slice(0, NOTIFY_LIMITS.owners)) {
    summary.owners++;
    try {
      const ctx = await deps.store.context(owner);
      const hour = localHour(deps.now(), ctx.time_zone);
      const quiet = inQuietHours(hour);
      const digestLate = hour >= NOTIFY_LIMITS.quietFromHour;

      // The alerts: the database's candidates, then the proactive checks' urgent findings, one per (action, reason).
      const alerts = new Map<string, { action_id: string; import_id: string; reason: string }>();
      for (const u of p.urgent) alerts.set(`${u.action_id}:${u.reason}`, { action_id: u.action_id, import_id: u.import_id, reason: u.reason });
      const found = proactiveForOwner({ owner_id: owner, today: ctx.today, actions: ctx.actions, shared_trips: ctx.shared_trips });
      let digestFindings = found.digest.filter(countsInDigest).length;
      if (p.wantsUrgent) {
        for (const f of found.urgent) {
          const a = actionFor(f, ctx.actions);
          if (a?.import_id) alerts.set(`${a.id}:${reasonFor(f)}`, { action_id: a.id, import_id: a.import_id, reason: reasonFor(f) });
          else digestFindings++; // a finding with no import to claim against is only a line in the digest
        }
      }
      let toSend = p.wantsUrgent ? [...alerts.values()] : [];
      if (toSend.length > NOTIFY_LIMITS.urgentPerOwner) { summary.suppressed += toSend.length - NOTIFY_LIMITS.urgentPerOwner; toSend = toSend.slice(0, NOTIFY_LIMITS.urgentPerOwner); }
      // The digest counts what needs the person and isn't low value, less what an alert in this same push already covers.
      let digestItems = 0;
      if (p.digest) {
        const worth = p.digest.groups.filter((g) => !g.low_value);
        const alerted = new Set(toSend.map((a) => a.import_id));
        const covered = worth.reduce((n, g) => n + g.import_ids.filter((id) => alerted.has(id)).length, 0);
        digestItems = Math.max(0, worth.reduce((n, g) => n + g.count, 0) - covered) + digestFindings;
      }

      // Held, not recorded: they come round again.
      if (quiet && toSend.length > 0) { summary.held += toSend.length; toSend = []; }
      const sendDigest = p.wantsDigest && p.digest !== null && digestItems > 0 && !digestLate;
      if (p.digest && !sendDigest && digestItems > 0) summary.held++;
      if (toSend.length === 0 && !sendDigest) continue;
      // Only the devices a configured service can reach: the rest are skipped, and with none nothing is claimed.
      const devices = ctx.devices.filter((d) => (d.platform === "fcm" ? deps.fcm : deps.push) != null);
      if (devices.length === 0) { summary.held += toSend.length + (sendDigest ? 1 : 0); continue; }

      // The claims: before any send, so each goes at most once.
      const claimedAlerts: { import_id: string }[] = [];
      for (const a of toSend) {
        if (await deps.store.record(owner, "urgent", { action_id: a.action_id, reason: a.reason }).catch(() => false)) claimedAlerts.push(a);
        else summary.suppressed++;
      }
      let claimedDigest = false;
      if (sendDigest && p.digest) {
        claimedDigest = await deps.store.record(owner, "digest", { local_day: p.digest.local_day, items: Math.min(digestItems, 99999) }).catch(() => false);
        if (!claimedDigest) summary.suppressed++;
      }
      if (claimedAlerts.length === 0 && !claimedDigest) continue;
      summary.urgent += claimedAlerts.length;
      if (claimedDigest) summary.digests++;

      const count = claimedAlerts.length + (claimedDigest ? digestItems : 0);
      const single = claimedAlerts.length === 1 && !claimedDigest ? claimedAlerts[0]!.import_id : undefined;
      const plan = { kind: claimedAlerts.length > 0 ? "urgent" as const : "digest" as const, count, importID: single };
      const content = alertContent(plan);
      summary.pushes++;
      if (fcmToken === undefined && devices.some((d) => d.platform === "fcm")) {
        fcmToken = await fcmAccessToken(deps.fcm!.config, deps.fcm!.fetcher).catch(() => null);
      }
      // Sealed for a device with a key; a failed lookup sends the generic text to every device, never plaintext.
      const keys = await lookupKeys(deps.store.keys?.bind(deps.store), devices.map((d) => d.token), () => log({ event: "notify_keys_failed" }));
      const results = await Promise.all(devices.map(async (d) => {
        const delivery = deliveryFor(d.token, keys, deps.policy);
        if (d.platform === "fcm") {
          return fcmToken ? sendFcmMessage(deps.fcm!.fetcher, deps.fcm!.config, fcmToken, d.token, await fcmMessageFor(content, delivery))
            : { token: d.token, status: 0, reason: "NO_TOKEN" };
        }
        return apnsToken ? sendPush(deps.push!.fetcher, deps.push!.config, apnsToken, d, await apnsPayloadFor(content, delivery))
          : { token: d.token, status: 0, reason: "NO_TOKEN" };
      }));
      summary.delivered += results.filter((r) => r.status === 200).length;
      summary.failed += results.filter((r) => r.status !== 200).length;
      const fcmTokens = new Set(devices.filter((d) => d.platform === "fcm").map((d) => d.token));
      const dead = results.filter((r) => fcmTokens.has(r.token) ? isDeadFcmToken(r) : isDeadToken(r)).map((r) => r.token);
      if (dead.length > 0) await deps.store.forget(dead).catch(() => log({ event: "notify_forget_failed" }));
    } catch { summary.failed++; log({ event: "notify_owner_failed" }); }
  }
  log({ event: "notify", owners: summary.owners, digests: summary.digests, urgent: summary.urgent, pushes: summary.pushes,
    delivered: summary.delivered, held: summary.held, suppressed: summary.suppressed, failed: summary.failed });
  return summary;
}

/** [runNotify] at most once per `everyMs` in this isolate (an instant pass runs every minute). Never throws. */
export function createThrottledNotify(deps: () => NotifyDeps, everyMs: number = NOTIFY_LIMITS.everyMs): () => Promise<NotifySummary | null> {
  let last = -Infinity;
  let running = false;
  return async () => {
    const d = deps();
    if (running || d.now() - last < everyMs) return null;
    running = true; last = d.now();
    try { return await runNotify(d); } finally { running = false; }
  };
}

// ── The database ────────────────────────────────────────────────────────────────────────────────────────────────────

export interface RpcClient { rpc(fn: string, args: Record<string, unknown>): PromiseLike<{ data: unknown; error: unknown }> }

/** The service-role store: `inbox_notify_candidates`, `inbox_notify_owners`, `inbox_notify_context`, `inbox_notify_record`
 *  and `clearlist_forget_push_devices`. */
export function supabaseNotifyStore(client: RpcClient): NotifyStore {
  const call = async <T>(fn: string, args: Record<string, unknown>): Promise<T> => {
    const r = await client.rpc(fn, args);
    if (r.error) throw new Error(`${fn} failed`);
    return r.data as T;
  };
  return {
    async candidates(limit) {
      const r = await call<{ digest?: DigestCandidate[]; urgent?: UrgentCandidate[] }>("inbox_notify_candidates", { p_limit: limit });
      return { digest: Array.isArray(r?.digest) ? r.digest : [], urgent: Array.isArray(r?.urgent) ? r.urgent : [] };
    },
    async owners(limit) {
      const r = await call<NotifyOwner[] | null>("inbox_notify_owners", { p_limit: limit });
      return Array.isArray(r) ? r : [];
    },
    async context(owner) {
      const r = await call<Partial<NotifyContext>>("inbox_notify_context", { p_owner: owner });
      return {
        time_zone: typeof r.time_zone === "string" ? r.time_zone : "UTC", today: String(r.today ?? ""),
        actions: Array.isArray(r.actions) ? r.actions : [], shared_trips: Array.isArray(r.shared_trips) ? r.shared_trips : [],
        devices: Array.isArray(r.devices) ? r.devices.filter((d) => d && typeof d.token === "string" && (d.environment === "production" || d.environment === "sandbox"))
          .map((d) => ({ token: d.token, environment: d.environment, platform: d.platform === "fcm" ? "fcm" as const : "apns" as const })) : [],
      };
    },
    async record(owner, kind, ref) {
      const r = await call<{ recorded?: boolean }>("inbox_notify_record", { p_owner: owner, p_kind: kind, p_ref: ref });
      return r?.recorded === true;
    },
    async forget(tokens) { await call("clearlist_forget_push_devices", { p_tokens: tokens }); },
    async keys(tokens) { return parseKeys(await call("clearlist_push_keys_for", { p_tokens: tokens })); },
  };
}
