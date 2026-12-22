// The one ingest pipeline every channel shares (docs/universal-inbox/CONTRACT.md §7 and §9): verify each file's
// bytes, hand the capture to inbox_submit_core, store each original it lists, and report the success body or the
// exact refusal. The HTTP route (inbox-ingest) and server code (submitTrusted) both end here, so a second channel
// cannot behave differently from the first. Nothing here logs, and nothing it returns carries user content.
//
// Storage failure after the submit. inbox_submit_core has already committed the imports, their attachment rows,
// the task reservation and the jobs. If an original then can't be stored, the answer is 503 `unavailable`
// (retryable, Retry-After) and no kick is sent. The state is recoverable and costs nothing twice:
//   - The client retries with the same ids (the contract tells it to). That is a replay: no new rows, no second
//     reservation, no second charge. The core lists the attachment again, and this module uploads only the
//     objects not already stored (exists first, then upload that treats "already there" as stored).
//   - If the client never retries, the queued job still runs. The worker (S1-08) must treat a missing object as
//     "not ready": inbox_defer_job with a short delay, not a failed attempt. A file with sidecar text can finish
//     without it. When the job finally dead-letters, or the sweep releases a reservation older than 30 minutes,
//     the task is released and nothing is charged.
// A failed upload also records an `import.upload_failed` event (ids only) so an operator can see it.

import { logCode } from "../log.ts";
import { createHash } from "node:crypto";
import type { ServiceClient } from "../auth.ts";
import {
  checkFileBytes, INBOX_ERROR_CODES, type InboxEnvelope, type InboxErrorCode, type InboxFailure, type InboxFileItem, inboxFailure,
} from "./contract.ts";
import { blankImageMetadata } from "./image-metadata.ts";
import type { InboxStorage } from "./storage.ts";

/** A refusal with the wire status and body, optionally with the seconds for Retry-After. */
export type SubmitFailure = InboxFailure & { retryAfter?: number };

/** Thrown from a streaming sink or verifier to stop the request with [failure]. */
export class InboxAbort extends Error {
  failure: SubmitFailure;
  constructor(failure: SubmitFailure) { super(failure.body.error); this.name = "InboxAbort"; this.failure = failure; }
}

export const DEFAULT_RETRY_SECONDS = { unavailable: 30, rate_limited: 60 } as const;

const MESSAGES: Record<InboxErrorCode, string> = {
  invalid_envelope: "The capture is not valid.",
  unsupported_version: "This contract version is not supported.",
  unauthenticated: "Sign in again.",
  channel_disabled: "This channel is not enabled.",
  not_enabled: "Smart Inbox is not enabled.",
  idempotency_conflict: "This item was already received with other content.",
  too_large: "The capture is over a limit.",
  unsupported_type: "This file type is not supported.",
  rate_limited: "Too many items. Try again later.",
  unavailable: "The service is unavailable. Try again later.",
};

/** A refusal for [code] with retry seconds where the contract has a Retry-After (429 and 503). */
export function refusal(code: InboxErrorCode, message = MESSAGES[code], retryAfter?: number): SubmitFailure {
  const failure: SubmitFailure = inboxFailure(code, message);
  if (code === "rate_limited") failure.retryAfter = retryAfter ?? DEFAULT_RETRY_SECONDS.rate_limited;
  if (code === "unavailable") failure.retryAfter = retryAfter ?? DEFAULT_RETRY_SECONDS.unavailable;
  return failure;
}

/** The contract's refusal for an RPC error: the HINT is the code; anything else is `unavailable`. A string the database
 *  can't hold (22P05: U+0000 in jsonb) is the request's fault, never a retry (SECURITY_REVIEW_S1.md S1-L13). */
export function rpcRefusal(error: unknown): SubmitFailure {
  const e = (error ?? {}) as { hint?: unknown; details?: unknown; code?: unknown };
  if (e.code === "22P05") return refusal("invalid_envelope", "A string holds a character the server can't store.");
  const code = (INBOX_ERROR_CODES as readonly string[]).includes(e.hint as string) ? e.hint as InboxErrorCode : "unavailable";
  let retry: number | undefined;
  if (code === "rate_limited" && typeof e.details === "string") {
    try {
      const n = Number((JSON.parse(e.details) as { retry_after?: unknown }).retry_after);
      if (Number.isFinite(n) && n >= 1) retry = Math.ceil(n);
    } catch { /* the default stands */ }
  }
  return refusal(code, undefined, retry);
}

// ---------------------------------------------------------------- files

/** What the bytes of one file item turned out to be, verified; the bytes are released by take(). */
export interface PreparedFile {
  item_id: string;
  part: string;
  sniffed_mime: string;
  byte_size: number;
  sha256: string;
  take(): Uint8Array;
}

const SNIFF_BYTES = 8192;

/** The first buffer a file's bytes are copied into; it then doubles, never past the declared size. */
const FIRST_BUFFER_BYTES = 64 * 1024;

/**
 * Checks one file's bytes as they stream in, against its envelope item: never more than the declared size (a part
 * over it is 413 at once, the rest unread), the leading bytes against the declared type (415 as soon as 8 KiB
 * are in), then the exact size and SHA-256 at the end. The server's own hash is what the core stores.
 *
 * Every chunk is copied into one buffer of at most the declared size (docs/universal-inbox/SECURITY_REVIEW_S1.md,
 * S1-M1). Keeping the chunks themselves would keep the arrays they are views into alive: a body sent one byte at a time
 * cost about 500 bytes of memory per file byte. And the bytes kept are the bytes hashed, even if the caller reuses its
 * buffer afterwards.
 */
export class FileVerifier {
  readonly item: InboxFileItem;
  private bytes = new Uint8Array(0);
  private size = 0;
  private sniffed: string | null = null;
  private hash = createHash("sha256");
  constructor(item: InboxFileItem) { this.item = item; }

  write(chunk: Uint8Array): void {
    const end = this.size + chunk.byteLength;
    if (end > this.item.byte_size) throw new InboxAbort(refusal("too_large", "A file is larger than its declared size."));
    this.hash.update(chunk);
    if (end > this.bytes.byteLength) {
      const grown = new Uint8Array(Math.min(this.item.byte_size, Math.max(end, this.bytes.byteLength * 2, FIRST_BUFFER_BYTES)));
      grown.set(this.bytes.subarray(0, this.size));
      this.bytes = grown;
    }
    this.bytes.set(chunk, this.size);
    this.size = end;
    if (this.sniffed === null && this.size >= SNIFF_BYTES) this.sniff();
  }

  private sniff(): void {
    const r = checkFileBytes(this.item.declared_mime, this.bytes.subarray(0, Math.min(this.size, SNIFF_BYTES)));
    if (!r.ok) throw new InboxAbort(r);
    this.sniffed = r.value;
  }

  finish(): PreparedFile {
    if (this.sniffed === null) this.sniff();
    if (this.size !== this.item.byte_size) throw new InboxAbort(refusal("invalid_envelope", "A file's size does not match byte_size."));
    const sha256 = this.hash.digest("hex");
    if (sha256 !== this.item.sha256) throw new InboxAbort(refusal("invalid_envelope", "A file's SHA-256 does not match sha256."));
    let bytes: Uint8Array | null = this.bytes.subarray(0, this.size);
    this.bytes = new Uint8Array(0);
    // After the checks: `sha256` is of the file as it was sent, so sending it again is still the same capture.
    blankImageMetadata(bytes, this.sniffed as string);
    return {
      item_id: this.item.item_id, part: this.item.part, sniffed_mime: this.sniffed as string, byte_size: this.size, sha256,
      take() {
        if (bytes === null) throw new Error("File bytes already taken");
        const out = bytes;
        bytes = null;
        return out;
      },
    };
  }
}

/** Verifies whole in-memory [bytes] for [item] (the trusted entry, where a caller already holds the file). */
export function prepareBytes(item: InboxFileItem, bytes: Uint8Array): PreparedFile {
  const v = new FileVerifier(item);
  v.write(bytes);
  return v.finish();
}

// ---------------------------------------------------------------- submit

export interface SubmitDeps {
  client: Pick<ServiceClient, "rpc">;
  storage: InboxStorage;
  /** The S1-08 instant-worker hook; nothing is kicked without it. */
  kick?: () => Promise<void>;
  /** Runs the kick after the response (EdgeRuntime.waitUntil). Without it the kick is started and not awaited. */
  background?: (start: () => Promise<void>) => void;
}

export interface SubmitSuccess {
  ok: true;
  /** 200 for a replay, else 202 (CONTRACT §7). */
  status: 200 | 202;
  body: { v: 1; capture_id: string; imports: { item_id: string; import_id: string; status: string }[] };
  kicked: boolean;
  stored: number;
  alreadyStored: number;
}
export type SubmitOutcome = SubmitSuccess | SubmitFailure;

interface CoreReply {
  v: 1; capture_id: string; imports: SubmitSuccess["body"]["imports"]; replay: boolean; kick: boolean;
  /** kick: storing this original lets an import waiting on the instant lane run (20261218120000). */
  uploads: { item_id: string; import_id: string; attachment_id: string; object_path: string; kick?: boolean }[];
}

/** Whether [value] holds U+0000 in any string, key or value, at any depth. Postgres can't store it in jsonb (22P05), so
 *  such a capture is refused as invalid (400), never retried as unavailable (SECURITY_REVIEW_S1.md S1-L13). */
export function holdsNul(value: unknown, depth = 0): boolean {
  if (typeof value === "string") return value.includes("\u0000");
  if (depth > 16 || value === null || typeof value !== "object") return false;
  if (Array.isArray(value)) return value.some((v) => holdsNul(v, depth + 1));
  return Object.entries(value as Record<string, unknown>).some(([k, v]) => k.includes("\u0000") || holdsNul(v, depth + 1));
}

function coreReply(data: unknown): CoreReply | null {
  const d = data as Partial<CoreReply> | null;
  if (!d || typeof d !== "object" || !Array.isArray(d.imports) || !Array.isArray(d.uploads) || typeof d.capture_id !== "string") return null;
  return d as CoreReply;
}

export interface SubmitArgs {
  owner: string;
  channel: string;
  envelope: InboxEnvelope;
  files: PreparedFile[];
  /** The capture key that authenticated the request, when one did. */
  captureKey?: string | null;
}

/** Hands a verified capture to inbox_submit_core and stores the originals it lists. */
export async function submitCapture(deps: SubmitDeps, args: SubmitArgs): Promise<SubmitOutcome> {
  if (holdsNul(args.envelope)) return refusal("invalid_envelope", "A string holds U+0000.");
  const attachments = args.files.map(f => ({ item_id: f.item_id, sniffed_mime: f.sniffed_mime, byte_size: f.byte_size, sha256: f.sha256 }));
  let reply: CoreReply | null;
  try {
    const { data, error } = await deps.client.rpc("inbox_submit_core", {
      p_owner: args.owner, p_channel: args.channel, p_envelope: args.envelope, p_attachments: attachments, p_capture_key: args.captureKey ?? null,
    });
    if (error) {
      const failure = rpcRefusal(error);
      // The SQLSTATE of an unexpected error is safe to log: it is a class code, never content.
      if (failure.body.error === "unavailable") console.error("inbox_submit_core failed", logCode((error as { code?: unknown }).code));
      return failure;
    }
    reply = coreReply(data);
  } catch { return refusal("unavailable"); }
  if (!reply) return refusal("unavailable");

  const byItem = new Map(args.files.map(f => [f.item_id.toLowerCase(), f]));
  let stored = 0;
  let alreadyStored = 0;
  let unblocked = false;
  const failedImports: string[] = [];
  for (const u of reply.uploads) {
    const file = byItem.get(String(u.item_id).toLowerCase());
    if (!file) continue;
    try {
      if (await deps.storage.exists(u.object_path)) { alreadyStored++; continue; }
      await deps.storage.upload(u.object_path, file.take(), file.sniffed_mime);
      stored++;
      if (u.kick === true) unblocked = true;
    } catch (e) {
      console.error("inbox original not stored", e instanceof Error ? e.name : "unknown");
      failedImports.push(u.import_id);
    }
  }
  if (failedImports.length > 0) {
    // Best effort and ids only. The retry (a replay) uploads what is missing.
    for (const id of failedImports) {
      try { await deps.client.rpc("inbox_record_event", { p_owner: args.owner, p_import: id, p_actor: "system", p_event: "import.upload_failed", p_detail: {} }); } catch { /* the retry still recovers */ }
    }
    return refusal("unavailable", "An original could not be stored. Retry with the same ids.");
  }

  // A pass is asked for only when this request queued a new instant-lane import, or stored an original an instant-lane
  // import was waiting for: never for a plain replay (SECURITY_REVIEW_S1.md S1-L2).
  const kicked = (reply.kick === true || unblocked) && !!deps.kick;
  if (kicked) {
    const run = async () => { try { await deps.kick!(); } catch { console.error("inbox kick failed"); } };
    if (deps.background) deps.background(run); else void run();
  }
  return {
    ok: true, status: reply.replay ? 200 : 202, body: { v: 1, capture_id: reply.capture_id, imports: reply.imports }, kicked, stored, alreadyStored,
  };
}
