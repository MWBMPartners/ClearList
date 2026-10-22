/** notify-slack handler: shared-secret check, batch from the database, one Slack post. */
import { json } from "../_shared/http.ts";

export interface SlackBatch {
  webhook_url: string;
  list_name: string;
  mention: string | null;
  items: string[];
  total: number;
}

export interface SlackDeps {
  /** NOTIFY_SLACK_SECRET; the same value as Vault's notify_slack_secret. */
  secret: string;
  /** ai_slack_take_batch: the waiting batch, or null / { wait_seconds } when there's nothing to post yet. */
  takeBatch(listID: string): Promise<SlackBatch | { wait_seconds: number } | null>;
  /** POSTs JSON to the Slack webhook. */
  post(url: string, body: unknown): Promise<{ ok: boolean; status: number }>;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const SLACK_HOOK = /^https:\/\/hooks\.slack\.com\/services\/[A-Za-z0-9_/-]{10,200}$/;

/** Compares secrets in time that doesn't depend on where they differ. */
export function sameSecret(given: string, expected: string): boolean {
  const a = new TextEncoder().encode(given);
  const b = new TextEncoder().encode(expected);
  let difference = a.length ^ b.length;
  for (let i = 0; i < Math.max(a.length, b.length); i++) difference |= (a[i] ?? 0) ^ (b[i] ?? 0);
  return expected.length > 0 && difference === 0;
}

/** Slack treats & < > as markup (links, @channel); a person's text must show as typed. */
export function slackText(text: string): string {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

/** "@your-agent", or a real Slack mention (<@U123…>) left intact so it pings. */
function mention(value: string | null): string {
  const text = value?.trim() ?? "";
  if (/^<(@[UW][A-Z0-9]+|!subteam\^[A-Z0-9]+)>$/.test(text)) return text;
  return text ? slackText(text) : "@your-agent";
}

/** The post: one task, or a batch of up to 10 names and a count of the rest. */
export function slackMessage(batch: SlackBatch): string {
  const list = slackText(batch.list_name);
  const who = mention(batch.mention);
  const names = batch.items.map(item => slackText(item.slice(0, 200)));
  if (batch.total <= 1) return `New Clearlist task on *${list}*: ${names[0] ?? "a new item"} — ${who} please pick this up.`;
  const more = batch.total - names.length;
  return `New Clearlist tasks on *${list}*:\n${names.map(n => `• ${n}`).join("\n")}` +
    (more > 0 ? `\n…and ${more} more` : "") + `\n${who} please pick these up.`;
}

export function createSlackHandler(deps: SlackDeps): (req: Request) => Promise<Response> {
  return async req => {
    if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
    if (!sameSecret(req.headers.get("x-webhook-secret") ?? "", deps.secret)) return json({ error: "Unauthorized" }, 401);
    let listID: unknown;
    try {
      listID = (await req.json())?.list_id;
    } catch {
      return json({ error: "Invalid body" }, 400);
    }
    if (typeof listID !== "string" || !UUID.test(listID)) return json({ error: "Invalid body" }, 400);

    const batch = await deps.takeBatch(listID);
    if (!batch || "wait_seconds" in batch) return json({ posted: false, waitSeconds: batch?.wait_seconds ?? null });
    if (!SLACK_HOOK.test(batch.webhook_url)) return json({ posted: false, error: "Not a Slack webhook" }, 422);
    const result = await deps.post(batch.webhook_url, { text: slackMessage(batch) });
    return result.ok ? json({ posted: true, items: batch.total }) : json({ posted: false, status: result.status }, 502);
  };
}
