/** ai-test-relay's handler: forwards one Smart Inbox reading, or one Ask question, to Anthropic's Messages API with the project's key, for the test
 *  bench only (supabase/eval/live). It is temporary and is never deployed with the other functions; README.md says how it is
 *  deployed, checked and deleted, and what a captured request could do.
 *
 *  Every request is signed on the bench's Mac over its exact bytes, a run, a call number and a time a few minutes ahead. The
 *  signature is checked before anything of the request is used: until then the relay has only read it, up to the size limit.
 *  Then, in order, and any "no" is the same plain 404 with no call made: the request's time, the build's end date, the call
 *  number, a body in the inbox's (or Ask's) exact shape, the one model, a system prompt and schema whose hashes were on the list
 *  when it was built, the output limit, that feature's own egress check, one photo or text within the limits (for Ask its own few
 *  texts), and a repeat this instance remembers. A build's list is the inbox's or Ask's, never both.
 *
 *  What is spent is the bench's to hold (eval/live/spend.mjs): it alone can sign. The relay logs nothing at all, reaches no
 *  database and reads no secret but the key it forwards. */

import { ANTHROPIC_VERSION, decodeBody, type MessagesBody, refusal } from "../_shared/ai/anthropic.ts";
import { ASSISTANT_SYSTEM } from "../_shared/ai/assistant.ts";
import type { Outgoing, OutgoingPart } from "../_shared/ai/egress.ts";
import { detect } from "../_shared/pii/detect.ts";
import { CONTENT } from "../_shared/ai/purposes.ts";
import { SMALL_MODEL } from "../_shared/inbox/cost.ts";
import { inboxPurpose } from "../_shared/inbox/model.ts";
import { SYSTEM_PROMPTS } from "../_shared/inbox/prompts.ts";
import { SCHEMAS } from "../_shared/inbox/schemas.ts";
import { ANTHROPIC_URL } from "../parse-receipt/anthropic.ts";
import type { Allowed } from "./allowed.ts";

export const LIMITS = {
  /** 5 MB of picture in base64, and the prompt and schema around it. No prompt may answer in more than outputTokens, whatever
   *  the list says; the list holds each prompt's own, smaller limit. The same goes for `calls`. */
  bodyBytes: 7_200_000, imageChars: 7_000_000, textBytes: 60_000, replyChars: 200_000, outputTokens: 4_000, calls: 3_000, timeoutMs: 70_000,
  /** The menu test's own document (eval/live/menu.mjs): at most 40 short lines. */
  menuChars: 8_000,
  /** How far ahead a request's time may be. */
  expiryS: 300,
} as const;
const IMAGES: readonly string[] = ["image/jpeg", "image/png"];

export interface RelayDeps {
  /** ANTHROPIC_API_KEY. */
  key: string;
  allowed: Allowed;
  fetch: typeof fetch;
  now: () => number;
}

const answer = (status: number, body: string, headers: Record<string, string> = {}) =>
  new Response(body, { status, headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers } });
const no = () => answer(404, '{"error":"not_found"}');

export const hexHash = async (s: string): Promise<string> =>
  Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s))), (b) => b.toString(16).padStart(2, "0")).join("");

/** `text`, unpadded base64url, as exactly `length` bytes, or null. */
function bytes(text: string, length: number): Uint8Array<ArrayBuffer> | null {
  if (!/^[\w-]+$/.test(text)) return null;
  try {
    const raw = Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), (c) => c.charCodeAt(0));
    return raw.length === length ? raw : null;
  } catch { return null; }
}

/** The headers of a signed request. `call` is `<run>.<number>.<unix seconds it ends at>`. */
export const HEADERS = { call: "x-relay-call", signature: "x-relay-signature" } as const;
const CALL = /^([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.([1-9]\d{0,5})\.(\d{10})$/;

/** What is signed: what this is for, the call, and the body's exact bytes. */
export function signedBytes(call: string, body: Uint8Array): Uint8Array<ArrayBuffer> {
  const head = new TextEncoder().encode(`clearlist-ai-test-relay\n${call}\n`), out = new Uint8Array(head.length + body.length);
  out.set(head);
  out.set(body, head.length);
  return out;
}

/** The body, or null once it is over the limit: nothing larger is ever held. */
async function read(req: Request): Promise<Uint8Array | null> {
  if (!req.body || Number(req.headers.get("Content-Length") ?? 0) > LIMITS.bodyBytes) return null;
  const chunks: Uint8Array[] = [];
  let size = 0;
  for await (const chunk of req.body) {
    size += chunk.byteLength;
    if (size > LIMITS.bodyBytes) return null;
    chunks.push(chunk);
  }
  const out = new Uint8Array(size);
  let at = 0;
  for (const c of chunks) { out.set(c, at); at += c.byteLength; }
  return out;
}

/** The call and the body of a request the bench signed, or null. */
async function signed(req: Request, publicKey: string): Promise<{ run: string; number: number; ends: number; body: string } | null> {
  const call = req.headers.get(HEADERS.call) ?? "", signature = bytes(req.headers.get(HEADERS.signature) ?? "", 64), raw = bytes(publicKey, 32), parts = CALL.exec(call);
  if (req.method !== "POST" || !signature || !raw || !parts) return null;
  const body = await read(req);
  if (!body) return null;
  const key = await crypto.subtle.importKey("raw", raw, { name: "Ed25519" }, false, ["verify"]);
  if (!await crypto.subtle.verify({ name: "Ed25519" }, key, signature, signedBytes(call, body))) return null;
  return { run: parts[1], number: Number(parts[2]), ends: Number(parts[3]) * 1000, body: new TextDecoder().decode(body) };
}

const textSize = (parts: readonly OutgoingPart[]): number => parts.reduce((n, p) => n + new TextEncoder().encode(p.data).length, 0);
/** One picture or one text, within the limits. An Ask question is its own few texts (purposes.ts says which), together within the limit of one. */
export const fits = ({ system, parts }: Pick<Outgoing, "system" | "parts">): boolean =>
  (system === ASSISTANT_SYSTEM ? parts.length > 0 : parts.length === 1) && (parts.every((p) => p.kind === "text")
    ? textSize(parts) <= LIMITS.textBytes : system !== ASSISTANT_SYSTEM && parts.every((p) => p.kind === "image" && IMAGES.includes(p.media) && p.data.length <= LIMITS.imageChars));

/** A request of the menu test as today's general reading would be, for the checks below: its last part, the person's made-up
 *  lists, is checked here, and its own prompt and schema only by their hashes. Null when that part isn't as it should be. */
function withoutMenu(body: MessagesBody, parts: readonly OutgoingPart[]): MessagesBody | null {
  const { title, context } = CONTENT.own_lists, [, menu] = parts;
  if (menu.kind !== "text" || menu.title !== title || menu.context !== context || menu.data.length > LIMITS.menuChars || detect(menu.data, { wide: true }).some((s) => MENU_REFUSES.has(s.kind))) return null;
  const [turn] = body.messages;
  return { ...body, system: SYSTEM_PROMPTS.understand, output_config: { ...body.output_config, format: { type: "json_schema", schema: SCHEMAS.understand } }, messages: [{ ...turn, content: turn.content.toSpliced(1, 1) }] };
}
const MENU_REFUSES: ReadonlySet<string> = new Set(["email", "phone", "card", "iban", "bank", "id", "dob", "ip"]);

/** The request as it will be sent, or null when any part of it isn't allowed. */
export async function permitted(text: string, allowed: Pick<Allowed, "prompts">): Promise<MessagesBody | null> {
  let body: MessagesBody;
  try { body = JSON.parse(text); } catch { return null; }
  const out = decodeBody(body);
  if (!out || out.model !== SMALL_MODEL || out.fallback) return null;
  const [system, schema] = await Promise.all([hexHash(out.system), hexHash(JSON.stringify(out.schema))]);
  const prompt = allowed.prompts.find((p) => p.system === system && p.schema === schema);
  const asking = out.system === ASSISTANT_SYSTEM;
  const own = !asking && out.parts.length === 2 && !Object.values(SYSTEM_PROMPTS).includes(out.system) ? withoutMenu(body, out.parts) : body;
  if (!prompt || !own || typeof out.maxTokens !== "number" || out.maxTokens > Math.min(prompt.maxTokens, LIMITS.outputTokens) || refusal(asking ? "assistant.command" : inboxPurpose(own), own) !== null) return null;
  return fits({ system: out.system, parts: own === body ? out.parts : out.parts.slice(0, 1) }) ? body : null;
}

export function createRelay(deps: RelayDeps): (req: Request) => Promise<Response> {
  const { allowed, now } = deps;
  /** The calls this instance has passed on, until their time is over. Another instance doesn't know them. */
  const passed = new Map<string, number>();
  return async (req) => {
    try {
      const call = await signed(req, allowed.key);
      if (!call || !deps.key) return no();
      const ahead = call.ends - now();
      if (!(ahead > 0 && ahead <= LIMITS.expiryS * 1000) || !(now() < Date.parse(allowed.until)) || call.number > Math.min(allowed.calls, LIMITS.calls)) return no();
      const body = await permitted(call.body, allowed);
      if (!body) return no();
      const id = `${call.run}.${call.number}`;
      for (const [k, ends] of passed) if (ends <= now()) passed.delete(k);
      if (passed.has(id)) return no();
      passed.set(id, call.ends);
      const res = await deps.fetch(ANTHROPIC_URL, {
        method: "POST", redirect: "error", signal: AbortSignal.timeout(LIMITS.timeoutMs), body: JSON.stringify(body),
        headers: { "x-api-key": deps.key, "anthropic-version": ANTHROPIC_VERSION, "content-type": "application/json" },
      });
      if (!res.ok) {
        await res.body?.cancel();
        const after = res.headers.get("retry-after");
        return res.status === 429 ? answer(429, '{"error":"busy"}', after && /^\d{1,5}$/.test(after) ? { "Retry-After": after } : {})
          // 400: turned away unread, so it cost nothing. 502: it may have cost something.
          : answer(res.status < 500 && res.status !== 408 ? 400 : 502, '{"error":"unavailable"}');
      }
      const reply = await res.text();
      return reply.length <= LIMITS.replyChars ? answer(200, reply) : answer(502, '{"error":"unavailable"}');
    } catch { return answer(502, '{"error":"unavailable"}'); }
  };
}
