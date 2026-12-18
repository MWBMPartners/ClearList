/** The inbox-api handler (docs/universal-inbox/CONTRACT.md §12 and §16): small user-only operations next to inbox-ingest.
 *    {"op":"original","import_id"}  a signed URL for the retained original of one of the caller's imports
 *    {"op":"kick"}                  a manual kick of the instant worker
 *    {"op":"export","cursor","limit"} one page of the caller's inbox data (inbox_export_for), each retained original
 *                                   with a signed URL (UK GDPR access; S2-12)
 *  A user JWT only: a capture key can submit and nothing else. SDK-free like the other handlers.
 *  Logs a status and a code. Never a URL, an id or a header. */

import { jwtUser, type ServiceClient } from "../_shared/auth.ts";
import { BodyError, json, preflight, readJson } from "../_shared/http.ts";
import { inboxFailure, type InboxErrorCode } from "../_shared/inbox/contract.ts";
import { type InboxStorage, SIGNED_URL_SECONDS, StorageUnavailable } from "../_shared/inbox/storage.ts";
import { refusal, type SubmitFailure } from "../_shared/inbox/submit.ts";

export interface InboxApiDeps {
  client: ServiceClient;
  storage: InboxStorage;
  kick: () => Promise<void>;
  background: (start: () => Promise<void>) => void;
  now: () => number;
}

export const MAX_BODY_BYTES = 1024;
/** A user may kick the worker once in this many milliseconds: the default of clearlist_inbox_guards.kick_interval_s, which
 *  the database applies (inbox_kick_allowed), whichever isolate answers (SECURITY_REVIEW_S1.md S1-L2). */
export const KICK_INTERVAL_MS = 10_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** How long an export's links to originals live: long enough to download a page's originals into the export file. */
export const EXPORT_URL_SECONDS = 600;
/** Imports an export page holds by default, and at most (inbox_export_for takes 1 to 100). */
export const EXPORT_PAGE = 25;
export const EXPORT_PAGE_MAX = 100;
const EXPORT_CURSOR = /^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{6}Z\|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
type ExportOriginal = { import_id?: unknown; attachment_id?: unknown; mime?: unknown; byte_size?: unknown; page_count?: unknown };

function respond(f: SubmitFailure): Response {
  const res = json(f.body, f.status);
  if (f.retryAfter !== undefined && (f.status === 429 || f.status === 503)) res.headers.set("Retry-After", String(f.retryAfter));
  return res;
}
const notFound = (): SubmitFailure => ({ ok: false, status: 404, body: { error: "not_found" as InboxErrorCode, message: "There is no such original.", retryable: false } });
const log = (status: number, code?: string) => console.log(JSON.stringify({ fn: "inbox-api", status, ...(code ? { code } : {}) }));

async function handle(req: Request, deps: InboxApiDeps): Promise<SubmitFailure | Response> {
  const header = req.headers.get("Authorization");
  if (!header?.startsWith("Bearer ")) return refusal("unauthenticated", "Missing credentials.");
  const user = await jwtUser(deps.client, header.slice(7));
  if (!user) return refusal("unauthenticated", "The session is not valid.");

  let body: unknown;
  try { body = await readJson(req, MAX_BODY_BYTES); }
  catch (e) {
    if (e instanceof BodyError) return e.tooLarge ? inboxFailure("too_large", "The request is too large.") : refusal("invalid_envelope", "The body is not valid JSON.");
    throw e;
  }
  if (body === null || typeof body !== "object" || Array.isArray(body)) return refusal("invalid_envelope", "The body must be a JSON object.");
  const request = body as Record<string, unknown>;

  if (request.op === "kick") {
    if (Object.keys(request).length !== 1) return refusal("invalid_envelope", "Unknown field.");
    // The throttle is the database's, per user, so another isolate (or a thousand other users) can't reset it.
    const { data, error } = await deps.client.rpc("inbox_kick_allowed", { p_owner: user.id });
    if (error) return refusal("unavailable");
    const throttle = data as { allowed?: unknown; retry_after?: unknown } | null;
    if (throttle?.allowed !== true) {
      const wait = Number(throttle?.retry_after);
      return refusal("rate_limited", "Kicked a moment ago.", Number.isFinite(wait) && wait >= 1 ? Math.ceil(wait) : Math.ceil(KICK_INTERVAL_MS / 1000));
    }
    deps.background(async () => { try { await deps.kick(); } catch { console.error("inbox kick failed"); } });
    return json({ v: 1, kicked: true }, 202);
  }

  if (request.op === "original") {
    if (Object.keys(request).some(k => k !== "op" && k !== "import_id")) return refusal("invalid_envelope", "Unknown field.");
    const id = request.import_id;
    if (typeof id !== "string" || !UUID.test(id)) return refusal("invalid_envelope", "import_id must be a UUID.");
    // Scoped to the caller in the database (S1-L12): another account's import is no import, refused before Storage is asked.
    const { data, error } = await deps.client.rpc("inbox_import_original", { p_owner: user.id, p_import: id.toLowerCase() });
    if (error) return refusal("unavailable");
    const original = data as { attachment_id?: string; mime?: string; byte_size?: number } | null;
    if (!original?.attachment_id || !UUID.test(original.attachment_id)) return notFound();
    // The object's name starts with its owner's id (PLAN §4: <owner>/<import>/<attachment>), so the caller's own
    // id in front means an object of another account can't be named, whatever import_id says.
    const path = `${user.id}/${id.toLowerCase()}/${original.attachment_id}`;
    let url: string | null;
    try { url = await deps.storage.signedUrl(path, SIGNED_URL_SECONDS); }
    catch (e) { if (e instanceof StorageUnavailable) return refusal("unavailable"); throw e; }
    if (!url) return notFound();
    return json({ v: 1, url, expires_in: SIGNED_URL_SECONDS, mime: original.mime ?? null, byte_size: original.byte_size ?? null });
  }
  if (request.op === "export") {
    if (Object.keys(request).some(k => k !== "op" && k !== "cursor" && k !== "limit")) return refusal("invalid_envelope", "Unknown field.");
    const cursor = request.cursor ?? null;
    const limit = request.limit ?? EXPORT_PAGE;
    if (cursor !== null && (typeof cursor !== "string" || !EXPORT_CURSOR.test(cursor))) return refusal("invalid_envelope", "cursor is not valid.");
    if (typeof limit !== "number" || !Number.isInteger(limit) || limit < 1 || limit > EXPORT_PAGE_MAX) {
      return refusal("invalid_envelope", `limit must be 1 to ${EXPORT_PAGE_MAX}.`);
    }
    const { data, error } = await deps.client.rpc("inbox_export_for", { p_owner: user.id, p_cursor: cursor, p_limit: limit });
    if (error) {
      const hint = (error as { hint?: unknown }).hint;
      if (hint === "account_unavailable") return refusal("unauthenticated", "The account is not available.");
      if (hint === "invalid_request") return refusal("invalid_envelope", "cursor or limit is not valid.");
      return refusal("unavailable");
    }
    const page = data as { originals?: ExportOriginal[] } & Record<string, unknown>;
    const originals = [];
    for (const o of Array.isArray(page?.originals) ? page.originals : []) {
      if (typeof o.import_id !== "string" || !UUID.test(o.import_id) || typeof o.attachment_id !== "string" || !UUID.test(o.attachment_id)) continue;
      // As for "original": the object's name is built from the caller's own id, never from what the page says.
      const path = `${user.id}/${o.import_id.toLowerCase()}/${o.attachment_id.toLowerCase()}`;
      let url: string | null;
      try { url = await deps.storage.signedUrl(path, EXPORT_URL_SECONDS); }
      catch (e) { if (e instanceof StorageUnavailable) return refusal("unavailable"); throw e; }
      originals.push({ ...o, url, expires_in: url ? EXPORT_URL_SECONDS : null });
    }
    return json({ ...page, originals });
  }
  return refusal("invalid_envelope", "op must be original, kick or export.");
}

export function createInboxApiHandler(deps: InboxApiDeps): (req: Request) => Promise<Response> {
  return async req => {
    if (req.method === "OPTIONS") return preflight();
    if (req.method !== "POST") {
      const res = json({ error: "invalid_envelope", message: "Use POST.", retryable: false }, 405);
      res.headers.set("Allow", "POST, OPTIONS");
      return res;
    }
    try {
      const out = await handle(req, deps);
      if (out instanceof Response) { log(out.status); return out; }
      log(out.status, out.body.error);
      return respond(out);
    } catch (err) {
      console.error("inbox-api unhandled", err instanceof Error ? err.name : "unknown");
      return respond(refusal("unavailable"));
    }
  };
}
