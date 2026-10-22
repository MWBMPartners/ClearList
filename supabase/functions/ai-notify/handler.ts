/** ai-notify handler: shared-secret check, the list's waiting AI events, one push per owner device. */
import { json } from "../_shared/http.ts";
import { listIDFrom, sameSecret } from "../_shared/secret.ts";
import { type ApnsConfig, type Device, isDeadToken, providerToken, sendPush } from "../list-notify/apns.ts";

export type AIEventKind = "needs_input" | "done" | "failed";

export interface AIEvent {
  kind: AIEventKind;
  item: string;
  /** The question, or the first line of the result or explanation. */
  detail: string | null;
  /** The connected app's name, when known. */
  agent: string | null;
}

export interface AIBatch {
  list_id: string;
  list_name: string;
  events: AIEvent[];
  devices: Device[];
}

export interface AINotifyDeps {
  /** AI_WEBHOOK_SECRET; the same value as Vault's ai_webhook_secret. */
  secret: string;
  /** ai_notify_take_batch: what to send now, or null / { wait_seconds } when nothing is due. */
  takeBatch(listID: string): Promise<AIBatch | { wait_seconds: number } | null>;
  /** Drops device tokens Apple says will never work again. */
  forget(tokens: string[]): Promise<void>;
  apns: ApnsConfig | null;
  fetcher?: typeof fetch;
}

const quote = (item: string) => `‘${item}’`;

function names(items: string[]): string {
  const shown = items.slice(0, 2).map(quote);
  const more = items.length - shown.length;
  if (more > 0) return `${shown.join(", ")} and ${more} more`;
  return shown.length === 2 ? `${shown[0]} and ${shown[1]}` : shown[0] ?? "";
}

function cap(text: string, limit = 178): string {
  return text.length > limit ? `${text.slice(0, limit - 1).trimEnd()}…` : text;
}

/** The notification: the list's name, then what the agent needs or did.
 *  A question always leads, since the list's queue waits for the answer. */
export function aiMessage(batch: Pick<AIBatch, "list_name" | "events">): { title: string; body: string } {
  const { events } = batch;
  const agent = events.find(e => e.agent)?.agent ?? "Your AI";
  const question = events.find(e => e.kind === "needs_input");
  const done = events.filter(e => e.kind === "done");
  const failed = events.filter(e => e.kind === "failed");
  let body: string;
  if (question) {
    body = `${question.agent ?? agent} has a question about ${quote(question.item)}` + (question.detail ? `: ${question.detail}` : "");
    const others = events.length - 1;
    if (others > 0) body += ` (and ${others} more update${others === 1 ? "" : "s"})`;
  } else if (events.length === 1) {
    const [only] = events;
    body = `${agent} ${only.kind === "done" ? "finished" : "couldn't do"} ${quote(only.item)}` + (only.detail ? `: ${only.detail}` : "");
  } else {
    const parts: string[] = [];
    if (done.length) parts.push(`finished ${done.length === 1 ? quote(done[0].item) : `${done.length} items: ${names(done.map(e => e.item))}`}`);
    if (failed.length) parts.push(`couldn't do ${failed.length === 1 ? quote(failed[0].item) : `${failed.length}`}`);
    body = `${agent} ${parts.join(" and ")}`;
  }
  return { title: batch.list_name, body: cap(body) };
}

export function createAINotifyHandler(deps: AINotifyDeps): (req: Request) => Promise<Response> {
  const fetcher = deps.fetcher ?? fetch;
  return async req => {
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    if (!sameSecret(req.headers.get("x-webhook-secret") ?? "", deps.secret)) return json({ error: "Unauthorized" }, 401);
    const listID = await listIDFrom(req);
    if (!listID) return json({ error: "Invalid body" }, 400);
    // Unconfigured: leave the events waiting rather than drop them.
    if (!deps.apns) return json({ error: "Push notifications aren't set up yet", code: "push_unconfigured" }, 503);

    const batch = await deps.takeBatch(listID);
    if (!batch || "wait_seconds" in batch) return json({ sent: 0, waitSeconds: batch?.wait_seconds ?? null });
    const { title, body } = aiMessage(batch);
    const payload = { aps: { alert: { title, body }, sound: "default", "thread-id": batch.list_id }, listID: batch.list_id };
    const jwt = await providerToken(deps.apns);
    const results = await Promise.all(batch.devices.map(device => sendPush(fetcher, deps.apns!, jwt, device, payload)));
    const dead = results.filter(isDeadToken).map(r => r.token);
    if (dead.length) await deps.forget(dead).catch(() => console.error("Could not forget push devices"));
    for (const r of results) if (r.status !== 200 && !isDeadToken(r)) console.error(`APNs ${r.status} ${r.reason ?? ""}`);
    return json({ sent: results.filter(r => r.status === 200).length });
  };
}
