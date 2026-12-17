// A streaming multipart/form-data reader (RFC 7578) for inbox-ingest. `Request.formData()` buffers the whole body,
// so this reads the stream a chunk at a time and hands each part's bytes to a sink as they arrive. A sink can stop
// the request by throwing (an oversize part, a spoofed type), and the rest of the body is then never read.
// The reader itself holds only a few boundary-lengths of bytes. It is pure: no Deno or Node API, so node --test
// and the Edge runtime share it.

export type MultipartErrorKind = "malformed" | "too_large";

export class MultipartError extends Error {
  kind: MultipartErrorKind;
  constructor(kind: MultipartErrorKind, message: string) { super(message); this.name = "MultipartError"; this.kind = kind; }
}

export interface PartInfo { name: string; filename: string | null; contentType: string | null }
export interface PartSink {
  write(chunk: Uint8Array): void;
  /** Called once the part's closing delimiter has been read. */
  end(): void;
}

export interface MultipartOptions {
  /** Stop with `too_large` once this many body bytes have been read. */
  maxTotalBytes: number;
  /** A part's header block may not exceed this. */
  maxHeaderBytes?: number;
  /** A body with more parts than this is malformed. */
  maxParts?: number;
}

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: false });
const CRLF = encoder.encode("\r\n");
const HEADER_END = encoder.encode("\r\n\r\n");

function indexOfBytes(hay: Uint8Array, needle: Uint8Array, from = 0): number {
  const first = needle[0];
  let i = hay.indexOf(first, from);
  while (i !== -1 && i + needle.length <= hay.length) {
    let k = 1;
    while (k < needle.length && hay[i + k] === needle[k]) k++;
    if (k === needle.length) return i;
    i = hay.indexOf(first, i + 1);
  }
  return -1;
}

function concat(a: Uint8Array, b: Uint8Array): Uint8Array {
  if (a.byteLength === 0) return b;
  const out = new Uint8Array(a.byteLength + b.byteLength);
  out.set(a);
  out.set(b, a.byteLength);
  return out;
}

/** The boundary of a `multipart/form-data` Content-Type, or null when it is not one or has none. */
export function multipartBoundary(contentType: string | null): string | null {
  if (!contentType) return null;
  const m = /^\s*multipart\/form-data\s*;(?:.*;)?\s*boundary=(?:"([^"]{1,70})"|([^\s;"]{1,70}))\s*(?:;.*)?$/i.exec(contentType);
  return m ? (m[1] ?? m[2]) : null;
}

function parseHeaders(block: Uint8Array): PartInfo {
  const text = decoder.decode(block);
  let disposition: string | null = null;
  let contentType: string | null = null;
  for (const line of text.split("\r\n")) {
    const colon = line.indexOf(":");
    if (colon < 1) throw new MultipartError("malformed", "A part header is not valid.");
    const key = line.slice(0, colon).trim().toLowerCase();
    const value = line.slice(colon + 1).trim();
    if (key === "content-disposition") disposition = value;
    else if (key === "content-type") contentType = value;
  }
  if (!disposition || !/^form-data\s*(;|$)/i.test(disposition)) throw new MultipartError("malformed", "A part has no form-data disposition.");
  const name = /(?:^|;)\s*name=(?:"([^"]*)"|([^;\s]+))/i.exec(disposition);
  if (!name) throw new MultipartError("malformed", "A part has no name.");
  const file = /(?:^|;)\s*filename=(?:"([^"]*)"|([^;\s]+))/i.exec(disposition);
  return { name: name[1] ?? name[2], filename: file ? (file[1] ?? file[2]) : null, contentType };
}

/**
 * Reads [body] as multipart with [boundary]. For each part, [onPart] returns the sink that receives its bytes;
 * it (or a sink) may throw to stop, and then the stream is cancelled and the error propagates. Resolves after
 * the closing delimiter; a body that ends first, or is malformed, throws a MultipartError.
 */
export async function readMultipart(
  body: ReadableStream<Uint8Array>, boundary: string, onPart: (info: PartInfo) => PartSink, options: MultipartOptions,
): Promise<void> {
  const maxHeader = options.maxHeaderBytes ?? 8192;
  const maxParts = options.maxParts ?? 12;
  const delimiter = encoder.encode(`\r\n--${boundary}`);
  const keep = delimiter.byteLength - 1;
  // A virtual CRLF in front lets the first delimiter, which has none before it, match like the others.
  let buf: Uint8Array = CRLF;
  let state: "preamble" | "afterDelimiter" | "headers" | "body" | "done" = "preamble";
  let sink: PartSink | null = null;
  let parts = 0;
  let total = 0;
  const reader = body.getReader();
  try {
    while (state !== "done") {
      const { done, value } = await reader.read();
      if (done) throw new MultipartError("malformed", "The body ended before the closing boundary.");
      total += value.byteLength;
      if (total > options.maxTotalBytes) throw new MultipartError("too_large", "The request is over its size limit.");
      buf = concat(buf, value);
      for (;;) {
        if (state === "preamble") {
          const at = indexOfBytes(buf, delimiter);
          if (at < 0) { buf = buf.subarray(Math.max(0, buf.byteLength - keep)); break; }
          buf = buf.subarray(at + delimiter.byteLength);
          state = "afterDelimiter";
        } else if (state === "afterDelimiter") {
          if (buf.byteLength < 2) break;
          if (buf[0] === 0x2d && buf[1] === 0x2d) { state = "done"; break; }
          const at = indexOfBytes(buf, CRLF);
          if (at < 0) {
            if (buf.byteLength > 80) throw new MultipartError("malformed", "A boundary line is not valid.");
            break;
          }
          for (let i = 0; i < at; i++) if (buf[i] !== 0x20 && buf[i] !== 0x09) throw new MultipartError("malformed", "A boundary line is not valid.");
          buf = buf.subarray(at + 2);
          state = "headers";
        } else if (state === "headers") {
          const at = indexOfBytes(buf, HEADER_END);
          if (at < 0) {
            if (buf.byteLength > maxHeader) throw new MultipartError("malformed", "A part's headers are too large.");
            break;
          }
          if (at > maxHeader) throw new MultipartError("malformed", "A part's headers are too large.");
          if (++parts > maxParts) throw new MultipartError("malformed", "The body has too many parts.");
          const info = parseHeaders(buf.subarray(0, at));
          buf = buf.subarray(at + HEADER_END.byteLength);
          sink = onPart(info);
          state = "body";
        } else {
          const at = indexOfBytes(buf, delimiter);
          if (at >= 0) {
            if (at > 0) sink!.write(buf.subarray(0, at));
            const finished = sink!;
            sink = null;
            finished.end();
            buf = buf.subarray(at + delimiter.byteLength);
            state = "afterDelimiter";
          } else {
            if (buf.byteLength > keep) {
              sink!.write(buf.subarray(0, buf.byteLength - keep));
              buf = buf.subarray(buf.byteLength - keep);
            }
            break;
          }
        }
      }
    }
  } catch (e) {
    try { await reader.cancel(); } catch { /* already closed */ }
    throw e;
  } finally {
    try { reader.releaseLock(); } catch { /* cancelled */ }
  }
}
