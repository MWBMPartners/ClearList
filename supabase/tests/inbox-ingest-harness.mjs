// The Smart Inbox ingest test harness (batch S1-07): the real inbox-ingest and inbox-api handlers, the real storage
// adapter and the real submit core, over the queue fixture's PGlite database and its Storage stand-in, with
// console output recorded and no network. Not a test file itself.
import { createHash, randomUUID } from "node:crypto";
import { createInboxApiHandler } from "../functions/inbox-api/handler.ts";
import { createIngestHandler } from "../functions/inbox-ingest/handler.ts";
import { supabaseInboxStorage } from "../functions/_shared/inbox/storage.ts";
import { BUCKET, envelope, fileItem, owner, other, queueFixture, sha256, textItem, urlItem } from "./inbox-fixture.mjs";

export { BUCKET, envelope, fileItem, other, owner, sha256, textItem, urlItem };

export const PDF = (tag = randomUUID()) => Buffer.from(`%PDF-1.7\n% ${tag}\n1 0 obj << /Type /Catalog >> endobj\n%%EOF\n`);
export const PNG = (tag = randomUUID()) => Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from(tag)]);
export const jwtOf = uid => `jwt-${uid}`;

/** A file item for [bytes] (a Buffer) with a real hash and size. */
export const fileOf = (bytes, row = {}) => ({ item_id: randomUUID(), kind: "file", name: "Booking.pdf", declared_mime: "application/pdf",
  byte_size: bytes.byteLength, sha256: createHash("sha256").update(bytes).digest("hex"), ...row });

/** A multipart/form-data body: the envelope (a JSON string or object) then [files] ({part: Buffer}) in order. */
export function multipartBody({ env, files = {}, boundary = `----clearlist${randomUUID()}`, envelopePart = true, extraParts = [] }) {
  const out = [];
  const part = (name, bytes, { filename, type } = {}) => out.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${name}"${filename ? `; filename="${filename}"` : ""}\r\n${type ? `Content-Type: ${type}\r\n` : ""}\r\n`), bytes, Buffer.from("\r\n"));
  if (envelopePart) part("envelope", Buffer.from(typeof env === "string" ? env : JSON.stringify(env)), { type: "application/json" });
  for (const [name, bytes] of Object.entries(files)) part(name, bytes, { filename: "blob", type: "application/octet-stream" });
  for (const [name, bytes] of extraParts) part(name, bytes);
  out.push(Buffer.from(`--${boundary}--\r\n`));
  return { boundary, body: Buffer.concat(out), contentType: `multipart/form-data; boundary=${boundary}` };
}

/**
 * The ingest world: queue fixture open for submissions, handlers wired to it. [call] posts a capture as [as]
 * (a user id for a JWT, or {key} for a capture-key token) and answers {res, json}. Console output of every call is
 * in [logs]; kicks the handler scheduled are counted in [kicks].
 */
export async function ingestFixture({ open = true } = {}) {
  const f = await queueFixture();
  if (open) await f.open();
  const logs = [];
  const patch = name => { const orig = console[name]; console[name] = (...a) => { logs.push(a.map(x => typeof x === "string" ? x : JSON.stringify(x)).join(" ")); }; return () => { console[name] = orig; }; };
  const kicks = { count: 0 };
  const pending = [];
  // The Edge function's ServiceClient: Auth maps jwtOf(uid) to that user while their Auth row exists.
  const rpcFaults = new Map();
  const client = {
    calls: f.client.calls,
    async getUser(jwt) {
      const uid = /^jwt-([0-9a-f-]{36})$/.exec(jwt)?.[1];
      const found = uid && (await f.db.query("SELECT 1 FROM auth.users WHERE id = $1", [uid])).rows.length;
      return found ? { data: { user: { id: uid } }, error: null } : { data: { user: null }, error: { message: "invalid JWT" } };
    },
    async rpc(fn, args) {
      const fault = rpcFaults.get(fn);
      if (fault) return { data: null, error: fault };
      return f.client.rpc(fn, args);
    },
  };
  const storage = supabaseInboxStorage(f.client.storage);
  const deps = {
    client, storage,
    kick: async () => { kicks.count++; },
    background: start => { pending.push(start()); },
    now: () => Date.now(),
  };
  const ingest = createIngestHandler(deps);
  const api = createInboxApiHandler(deps);

  const run = async handler => {
    const restore = ["log", "error", "warn", "info"].map(patch);
    try { return await handler(); } finally { restore.forEach(r => r()); await Promise.all(pending.splice(0)); }
  };
  const authHeaders = as => as === undefined || as === null ? {} : typeof as === "string" ? { Authorization: `Bearer ${jwtOf(as)}` }
    : as.key ? { "X-ClearList-Capture": as.key, Authorization: "Bearer public-anon-key", apikey: "public-anon-key" } : as.headers;

  /** Posts [env] with [files] as [as]; {res, json}. Options: [raw] replaces the body, [headers] adds headers. */
  const post = async (as, env, files = {}, { raw, headers = {}, ...body } = {}) => {
    const m = raw ?? multipartBody({ env, files, ...body });
    const req = new Request("https://project.supabase.co/functions/v1/inbox-ingest", { method: "POST",
      headers: { "Content-Type": m.contentType, ...authHeaders(as), ...headers }, body: m.body, duplex: "half" });
    const res = await run(() => ingest(req));
    const text = await res.text();
    let parsed = null;
    try { parsed = JSON.parse(text); } catch { /* not JSON */ }
    return { res, json: parsed, text };
  };
  /** Calls inbox-api as [as] with JSON [body]; {res, json}. */
  const apiCall = async (as, body, { headers = {}, method = "POST" } = {}) => {
    const req = new Request("https://project.supabase.co/functions/v1/inbox-api", { method,
      headers: { "Content-Type": "application/json", ...authHeaders(as), ...headers }, ...(method === "POST" ? { body: typeof body === "string" ? body : JSON.stringify(body) } : {}) });
    const res = await run(() => api(req));
    const text = await res.text();
    let parsed = null;
    try { parsed = JSON.parse(text); } catch { /* not JSON */ }
    return { res, json: parsed, text };
  };
  /** A capture key for [uid]: {id, token, secret}. */
  const keyFor = async (uid, row = {}) => f.seedKey(uid, row);
  const count = async (table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
  const uploads = () => f.client.storage.calls.filter(c => c[0] === "upload");
  return { ...f, logs, kicks, post, apiCall, keyFor, count, uploads, deps, ingest, api, run, rpcFaults, storageApi: f.client.storage };
}
