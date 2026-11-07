/**
 * The SSRF-safe page fetcher for link-preview: DNS answers are vetted before any connection, the connection goes to the
 * vetted address (TLS checked for the hostname), every redirect hop is vetted again, and the HTTP/1.1 reply is read by
 * hand so the byte caps hold on the decompressed stream. Pure over the [Net] boundary, so node tests load it.
 */

import { isPublicAddress, normalizeLink, parseIP } from "./address.ts";

export interface Conn { readable: ReadableStream<Uint8Array>; writable: WritableStream<Uint8Array>; close(): void }
export interface Net {
  /** Every A and AAAA answer as text; rejects on failure. */
  resolve(host: string): Promise<string[]>;
  /** TLS to ip:443, the certificate verified for serverName. */
  connect(ip: string, serverName: string): Promise<Conn>;
}

export type FetchErrorCode = "fetch_failed" | "timeout" | "too_large" | "not_html";

export class FetchError extends Error {
  code: FetchErrorCode;
  constructor(code: FetchErrorCode) {
    super(code);
    this.name = "FetchError";
    this.code = code;
  }
}

export interface FetchOptions {
  kind: "html" | "image";
  language: string;
  maxBytes: number;
  maxRedirects: number;
  signal: AbortSignal;
}
export interface FetchResult { finalURL: string; contentType: string | null; body: Uint8Array }

const MAX_HEAD_BYTES = 32 * 1024;
const MAX_HEADER_LINES = 100;
const USER_AGENT = "Mozilla/5.0 (compatible; ClearListLinkPreview/1.0)";
const ACCEPT = { html: "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5", image: "image/*" };
const REDIRECTS = new Set([301, 302, 303, 307, 308]);

const failed = () => new FetchError("fetch_failed");

/** Buffered reads over a connection's byte stream. */
class ByteReader {
  private reader: ReadableStreamDefaultReader<Uint8Array>;
  private guard: <T>(p: Promise<T>) => Promise<T>;
  buf = new Uint8Array(0);
  eof = false;
  constructor(stream: ReadableStream<Uint8Array>, guard: <T>(p: Promise<T>) => Promise<T>) {
    this.reader = stream.getReader();
    this.guard = guard;
  }
  /** Reads one more chunk into the buffer; false at EOF. */
  async fill(): Promise<boolean> {
    if (this.eof) return false;
    const { done, value } = await this.guard(this.reader.read());
    if (done) { this.eof = true; return false; }
    if (value && value.length > 0) {
      const next = new Uint8Array(this.buf.length + value.length);
      next.set(this.buf);
      next.set(value, this.buf.length);
      this.buf = next;
    }
    return true;
  }
  /** Up to [max] buffered bytes (reading if empty); null at EOF. */
  async take(max: number): Promise<Uint8Array | null> {
    while (this.buf.length === 0) if (!await this.fill()) return null;
    const n = Math.min(max, this.buf.length);
    const out = this.buf.subarray(0, n);
    this.buf = this.buf.subarray(n);
    return out;
  }
  /** Bytes up to and excluding [marker], consuming the marker; the limit bounds the search. */
  async until(marker: number[], limit: number): Promise<Uint8Array> {
    let from = 0;
    while (true) {
      const at = indexOf(this.buf, marker, from);
      if (at >= 0) {
        const out = this.buf.slice(0, at);
        this.buf = this.buf.subarray(at + marker.length);
        return out;
      }
      if (this.buf.length > limit) throw failed();
      from = Math.max(0, this.buf.length - marker.length + 1);
      if (!await this.fill()) throw failed();
    }
  }
  cancel() { this.reader.cancel().catch(() => {}); }
}

function indexOf(buf: Uint8Array, marker: number[], from: number): number {
  outer: for (let i = from; i + marker.length <= buf.length; i++) {
    for (let j = 0; j < marker.length; j++) if (buf[i + j] !== marker[j]) continue outer;
    return i;
  }
  return -1;
}

const CRLF = [13, 10];
const CRLFCRLF = [13, 10, 13, 10];
const ascii = new TextDecoder("latin1");

interface Head { status: number; headers: Map<string, string> }

async function readHead(r: ByteReader): Promise<Head> {
  while (true) {
    const raw = ascii.decode(await r.until(CRLFCRLF, MAX_HEAD_BYTES));
    const lines = raw.split("\r\n");
    const m = /^HTTP\/1\.[01] (\d{3})/.exec(lines[0]);
    if (!m || lines.length - 1 > MAX_HEADER_LINES) throw failed();
    const headers = new Map<string, string>();
    for (const line of lines.slice(1)) {
      if (line.startsWith(" ") || line.startsWith("\t")) throw failed();
      const colon = line.indexOf(":");
      if (colon <= 0) throw failed();
      const name = line.slice(0, colon).trim().toLowerCase();
      const value = line.slice(colon + 1).trim();
      const prior = headers.get(name);
      headers.set(name, prior === undefined ? value : `${prior}, ${value}`);
    }
    const status = Number(m[1]);
    if (status >= 100 && status < 200 && status !== 101) continue;
    return { status, headers };
  }
}

/** The body's bytes with framing removed (raw, before content decoding), capped at [maxBytes]. */
function bodyStream(r: ByteReader, headers: Map<string, string>, maxBytes: number): ReadableStream<Uint8Array> {
  const te = headers.get("transfer-encoding");
  const cl = headers.get("content-length");
  let remaining = -1; // -1: until EOF
  let chunked = false;
  if (te !== undefined) {
    if (te.toLowerCase() !== "chunked") throw failed();
    chunked = true;
  } else if (cl !== undefined) {
    if (!/^\d+$/.test(cl)) throw failed();
    remaining = Number(cl);
  }
  let raw = 0;
  let chunkLeft = 0;
  let finished = false;
  const count = (n: number) => { raw += n; if (raw > maxBytes) throw new FetchError("too_large"); };
  return new ReadableStream<Uint8Array>({
    async pull(controller) {
      if (finished) { controller.close(); return; }
      if (chunked) {
        if (chunkLeft === 0) {
          const line = ascii.decode(await r.until(CRLF, 1024));
          const size = line.split(";")[0].trim();
          if (!/^[0-9a-fA-F]{1,16}$/.test(size)) throw failed();
          chunkLeft = Number.parseInt(size, 16);
          if (chunkLeft === 0) {
            // Trailers are dropped: read to the blank line.
            for (let i = 0; i < MAX_HEADER_LINES; i++) {
              const t = await r.until(CRLF, 8192);
              if (t.length === 0) break;
            }
            finished = true;
            controller.close();
            return;
          }
          if (chunkLeft > maxBytes) throw new FetchError("too_large");
        }
        const piece = await r.take(chunkLeft);
        if (!piece) throw failed();
        chunkLeft -= piece.length;
        count(piece.length);
        controller.enqueue(piece.slice());
        if (chunkLeft === 0) {
          const end = await r.until(CRLF, 8);
          if (end.length !== 0) throw failed();
        }
        return;
      }
      if (remaining === 0) { finished = true; controller.close(); return; }
      const piece = await r.take(remaining < 0 ? 65536 : Math.min(65536, remaining));
      if (!piece) {
        if (remaining > 0) throw failed();
        finished = true;
        controller.close();
        return;
      }
      if (remaining > 0) remaining -= piece.length;
      count(piece.length);
      controller.enqueue(piece.slice());
    },
    cancel() { r.cancel(); },
  });
}

/** Reads [stream] to the end, failing with too_large past [maxBytes]. */
async function collect(stream: ReadableStream<Uint8Array>, maxBytes: number, guard: <T>(p: Promise<T>) => Promise<T>): Promise<Uint8Array> {
  const reader = stream.getReader();
  const parts: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      let step: ReadableStreamReadResult<Uint8Array>;
      try {
        step = await guard(reader.read());
      } catch (error) {
        if (error instanceof FetchError) throw error;
        throw failed(); // corrupt compressed data and the like
      }
      if (step.done) break;
      total += step.value.length;
      if (total > maxBytes) throw new FetchError("too_large");
      parts.push(step.value);
    }
  } finally {
    reader.cancel().catch(() => {});
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const p of parts) { out.set(p, at); at += p.length; }
  return out;
}

const HTML_START = /^\s*<(!doctype html|html|head|meta|title)/i;

/** The page or image at [link], following up to maxRedirects vetted redirects. Throws [FetchError]. */
export async function safeFetch(net: Net, link: string, options: FetchOptions): Promise<FetchResult> {
  const { signal } = options;
  const aborted = new Promise<never>((_, reject) => {
    if (signal.aborted) reject(new FetchError("timeout"));
    else signal.addEventListener("abort", () => reject(new FetchError("timeout")), { once: true });
  });
  aborted.catch(() => {});
  const guard = <T>(p: Promise<T>): Promise<T> => Promise.race([p, aborted]);

  let current = link;
  for (let hop = 0; hop <= options.maxRedirects; hop++) {
    if (signal.aborted) throw new FetchError("timeout");
    const url = new URL(current);
    const host = url.hostname;
    let addresses: string[];
    try {
      addresses = await guard(net.resolve(host));
    } catch (error) {
      if (error instanceof FetchError) throw error;
      throw failed();
    }
    if (!Array.isArray(addresses) || addresses.length === 0) throw failed();
    // Any non-public answer refuses the host: no connection is made.
    if (addresses.some(a => !isPublicAddress(parseIP(a)))) throw failed();

    let conn: Conn | null = null;
    for (const ip of addresses.slice(0, 2)) {
      const attempt = net.connect(ip, host);
      attempt.then(c => { if (signal.aborted) c.close(); }, () => {});
      try {
        conn = await guard(attempt);
        break;
      } catch (error) {
        if (error instanceof FetchError) throw error;
      }
    }
    if (!conn) throw failed();

    const open = conn;
    const onAbort = () => { try { open.close(); } catch { /* already closed */ } };
    signal.addEventListener("abort", onAbort, { once: true });
    try {
      const writer = open.writable.getWriter();
      const request = `GET ${url.pathname}${url.search} HTTP/1.1\r\nHost: ${host}\r\nUser-Agent: ${USER_AGENT}\r\n` +
        `Accept: ${ACCEPT[options.kind]}\r\nAccept-Language: ${options.language},en;q=0.5\r\n` +
        `Accept-Encoding: gzip, deflate\r\nConnection: close\r\n\r\n`;
      try {
        await guard(writer.write(new TextEncoder().encode(request)));
      } catch (error) {
        if (error instanceof FetchError) throw error;
        throw failed();
      } finally {
        try { writer.releaseLock(); } catch { /* pending write */ }
      }

      const reader = new ByteReader(open.readable, guard);
      let head: Head;
      try {
        head = await readHead(reader);
      } catch (error) {
        if (error instanceof FetchError) throw error;
        throw failed();
      }

      if (REDIRECTS.has(head.status)) {
        const location = head.headers.get("location");
        if (!location) throw failed();
        reader.cancel();
        let next: string | null = null;
        try { next = normalizeLink(new URL(location, current).href, false); } catch { /* invalid */ }
        if (!next) throw failed();
        current = next;
        continue; // finally closes this connection
      }
      if (head.status !== 200) throw failed();

      const contentType = head.headers.get("content-type") ?? null;
      if (options.kind === "html" && contentType !== null) {
        const media = contentType.split(";")[0].trim().toLowerCase();
        if (media !== "text/html" && media !== "application/xhtml+xml") throw new FetchError("not_html");
      }
      const length = head.headers.get("content-length");
      if (length !== undefined && head.headers.get("transfer-encoding") === undefined && /^\d+$/.test(length) &&
        Number(length) > options.maxBytes) {
        throw new FetchError("too_large");
      }

      const encoding = (head.headers.get("content-encoding") ?? "identity").trim().toLowerCase();
      let stream = bodyStream(reader, head.headers, options.maxBytes);
      if (encoding === "gzip" || encoding === "x-gzip") stream = stream.pipeThrough(new DecompressionStream("gzip") as unknown as ReadableWritablePair<Uint8Array, Uint8Array>);
      else if (encoding === "deflate") stream = stream.pipeThrough(new DecompressionStream("deflate") as unknown as ReadableWritablePair<Uint8Array, Uint8Array>);
      else if (encoding !== "identity" && encoding !== "") throw failed();
      const body = await collect(stream, options.maxBytes, guard);

      if (options.kind === "html" && contentType === null && !HTML_START.test(ascii.decode(body.subarray(0, 1024)))) {
        throw new FetchError("not_html");
      }
      return { finalURL: current, contentType, body };
    } finally {
      signal.removeEventListener("abort", onAbort);
      try { open.close(); } catch { /* already closed */ }
    }
  }
  throw failed(); // more than maxRedirects redirects
}
