/** The inbox-ingest handler (docs/universal-inbox/CONTRACT.md §2 to §7): authenticate with a user JWT or a capture key,
 *  stream the multipart body with byte caps, validate and sniff, hand the capture to inbox_submit_core, store the
 *  originals, and answer the contract's body or its error body. SDK-free: index.ts passes the service client, the
 *  storage adapter and the kick, so tests run it on PGlite with every network call forbidden.
 *  Logs one line per request with a status, a code and counts. Never text, file names, URLs, headers or ids. */

import { jwtUser, type ServiceClient } from "../_shared/auth.ts";
import { json, preflight } from "../_shared/http.ts";
import {
  checkRequestSize, INBOX_LIMITS, type InboxEnvelope, type InboxFileItem, parseEnvelopeJson, validateEnvelope,
} from "../_shared/inbox/contract.ts";
import type { InboxStorage } from "../_shared/inbox/storage.ts";
import {
  FileVerifier, InboxAbort, type PreparedFile, refusal, type SubmitFailure, submitCapture,
} from "../_shared/inbox/submit.ts";
import { MultipartError, multipartBoundary, type PartInfo, type PartSink, readMultipart } from "./multipart.ts";

export interface IngestDeps {
  client: ServiceClient;
  storage: InboxStorage;
  /** The S1-08 instant-worker hook (_shared/inbox/kick.ts). */
  kick: () => Promise<void>;
  /** EdgeRuntime.waitUntil in production. */
  background: (start: () => Promise<void>) => void;
}

/** Framing around the file bytes the 30 MB limit doesn't count: the envelope part and the multipart boundaries. */
export const FRAMING_BYTES = INBOX_LIMITS.maxEnvelopeBytes + 16 * 1024;
const MAX_CAPTURE_HEADER = 200;

function respond(failure: SubmitFailure): Response {
  const res = json(failure.body, failure.status);
  if (failure.retryAfter !== undefined && (failure.status === 429 || failure.status === 503)) res.headers.set("Retry-After", String(failure.retryAfter));
  return res;
}

const log = (status: number, fields: Record<string, string | number | boolean> = {}) =>
  console.log(JSON.stringify({ fn: "inbox-ingest", status, ...fields }));

interface Caller { owner: string; captureKey: string | null }

/** The credential's owner, or the refusal. The owner never comes from the body. A capture key wins over
 *  Authorization, because the extension sends the public apikey as a bearer token as well. */
async function authenticate(req: Request, client: ServiceClient): Promise<Caller | SubmitFailure> {
  const capture = req.headers.get("X-ClearList-Capture");
  if (capture !== null) {
    const token = capture.trim();
    if (token.length === 0 || token.length > MAX_CAPTURE_HEADER) return refusal("unauthenticated", "The capture key is not valid.");
    const { data, error } = await client.rpc("inbox_resolve_capture_key", { p_token: token });
    if (error) return refusal("unavailable");
    const row = (Array.isArray(data) ? data[0] : null) as { owner_id?: string; key_id?: string } | null;
    if (!row?.owner_id || !row.key_id) return refusal("unauthenticated", "The capture key is not valid.");
    return { owner: row.owner_id, captureKey: row.key_id };
  }
  const header = req.headers.get("Authorization");
  if (!header?.startsWith("Bearer ")) return refusal("unauthenticated", "Missing credentials.");
  const user = await jwtUser(client, header.slice(7));
  if (!user) return refusal("unauthenticated", "The session is not valid.");
  return { owner: user.id, captureKey: null };
}

async function ingest(req: Request, deps: IngestDeps): Promise<Response> {
  if (req.method === "OPTIONS") return preflight();
  if (req.method !== "POST") {
    const res = json({ error: "invalid_envelope", message: "Use POST.", retryable: false }, 405);
    res.headers.set("Allow", "POST, OPTIONS");
    return res;
  }

  const caller = await authenticate(req, deps.client);
  if ("ok" in caller) { log(caller.status, { code: caller.body.error }); return respond(caller); }

  // Everything below happens before the body is read, or while it streams.
  const boundary = multipartBoundary(req.headers.get("Content-Type"));
  if (!boundary || !req.body) { const f = refusal("invalid_envelope", "Send multipart/form-data with an envelope part."); log(f.status, { code: f.body.error }); return respond(f); }
  const lengthHeader = req.headers.get("Content-Length");
  if (lengthHeader !== null) {
    const length = Number(lengthHeader);
    const size = checkRequestSize(Number.isFinite(length) ? Math.max(0, length - FRAMING_BYTES) : length);
    if (!size.ok) { log(size.status, { code: size.body.error }); return respond(size); }
  }

  const state: { envelope: InboxEnvelope | null } = { envelope: null };
  const fileItems = new Map<string, InboxFileItem>();
  const prepared: PreparedFile[] = [];
  const seen = new Set<string>();

  const envelopeSink = (): PartSink => {
    // Copied into one buffer, never kept as views into the reader's arrays (SECURITY_REVIEW_S1.md, S1-M1).
    let buffer: Uint8Array | null = null;
    let size = 0;
    return {
      write(chunk) {
        if (size + chunk.byteLength > INBOX_LIMITS.maxEnvelopeBytes) throw new InboxAbort(refusal("too_large", "The envelope is over 64 KiB."));
        buffer ??= new Uint8Array(INBOX_LIMITS.maxEnvelopeBytes);
        buffer.set(chunk, size);
        size += chunk.byteLength;
      },
      end() {
        const bytes = buffer === null ? new Uint8Array(0) : buffer.subarray(0, size);
        buffer = null;
        let text: string;
        try { text = new TextDecoder("utf-8", { fatal: true }).decode(bytes); }
        catch { throw new InboxAbort(refusal("invalid_envelope", "The envelope is not valid UTF-8.")); }
        const parsed = parseEnvelopeJson(text);
        if (!parsed.ok) throw new InboxAbort(parsed);
        const checked = validateEnvelope(parsed.value, "public");
        if (!checked.ok) throw new InboxAbort(checked);
        state.envelope = checked.value;
        for (const item of checked.value.items) if (item.kind === "file") fileItems.set(item.part, item);
      },
    };
  };

  const onPart = (info: PartInfo): PartSink => {
    if (info.name === "envelope") {
      if (seen.has("envelope")) throw new InboxAbort(refusal("invalid_envelope", "The envelope part appears twice."));
      seen.add("envelope");
      return envelopeSink();
    }
    if (!state.envelope) throw new InboxAbort(refusal("invalid_envelope", "The envelope part must come first."));
    const item = fileItems.get(info.name);
    if (!item) throw new InboxAbort(refusal("invalid_envelope", "A part matches no file item."));
    if (seen.has(info.name)) throw new InboxAbort(refusal("invalid_envelope", "A file part appears twice."));
    seen.add(info.name);
    const verifier = new FileVerifier(item);
    return { write: chunk => verifier.write(chunk), end: () => { prepared.push(verifier.finish()); } };
  };

  try {
    await readMultipart(req.body, boundary, onPart, { maxTotalBytes: INBOX_LIMITS.maxRequestBytes + FRAMING_BYTES });
  } catch (e) {
    const failure = e instanceof InboxAbort ? e.failure
      : e instanceof MultipartError ? (e.kind === "too_large" ? refusal("too_large", "The request is over 30 MB.") : refusal("invalid_envelope", "The multipart body is not valid."))
      : null;
    if (!failure) throw e;
    log(failure.status, { code: failure.body.error });
    return respond(failure);
  }
  if (!state.envelope || prepared.length !== fileItems.size) {
    const f = refusal("invalid_envelope", "The envelope or a file part is missing.");
    log(f.status, { code: f.body.error });
    return respond(f);
  }
  const env: InboxEnvelope = state.envelope;

  const outcome = await submitCapture(
    { client: deps.client, storage: deps.storage, kick: deps.kick, background: deps.background },
    { owner: caller.owner, channel: env.channel, envelope: env, files: prepared, captureKey: caller.captureKey },
  );
  if (!outcome.ok) { log(outcome.status, { code: outcome.body.error }); return respond(outcome); }
  log(outcome.status, { imports: outcome.body.imports.length, files: prepared.length, stored: outcome.stored, kicked: outcome.kicked });
  return json(outcome.body, outcome.status);
}

export function createIngestHandler(deps: IngestDeps): (req: Request) => Promise<Response> {
  return async req => {
    try {
      return await ingest(req, deps);
    } catch (err) {
      console.error("inbox-ingest unhandled", err instanceof Error ? err.name : "unknown");
      return respond(refusal("unavailable"));
    }
  };
}
