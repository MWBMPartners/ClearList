// inbox-ingest and the trusted entry (batch S1-07; docs/universal-inbox/CONTRACT.md §2 to §9, PLAN.md §0 decisions 2, 3, 6
// and 11, §4): the real handler, the real submit core on PGlite and the Storage stand-in, with no network.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { INBOX_ERROR_CODES, INBOX_ERROR_STATUS, INBOX_LIMITS } from "../functions/_shared/inbox/contract.ts";
import { readMultipart, multipartBoundary } from "../functions/inbox-ingest/multipart.ts";
import { submitTrusted } from "../functions/_shared/inbox/trusted.ts";
import { BUCKET, envelope, fileItem, fileOf, ingestFixture, multipartBody, other, owner, PDF, PNG, sha256, textItem, urlItem } from "./inbox-ingest-harness.mjs";

async function withWorld(fn, options) {
  const f = await ingestFixture(options);
  try { await fn(f); } finally { await f.db.close(); }
}
const isError = (r, code) => {
  assert.equal(r.res.status, INBOX_ERROR_STATUS[code], `${code}: ${r.text}`);
  assert.deepEqual(Object.keys(r.json).sort(), ["error", "message", "retryable"]);
  assert.equal(r.json.error, code);
  assert.equal(typeof r.json.message, "string");
  assert.equal(typeof r.json.retryable, "boolean");
  assert.equal(r.res.headers.get("Cache-Control"), "no-store");
};
const footprint = async f => ({ imports: await f.count("inbox_imports"), attachments: await f.count("inbox_attachments"),
  tasks: await f.count("clearlist_ai_tasks"), jobs: await f.count("inbox_jobs"), objects: await f.count("storage.objects") });

// ---------------------------------------------------------------- the happy path and idempotency

test("a JWT user's capture of a text, a URL and a PDF answers 202 with the CONTRACT §7 body, stores the original with its content type and kicks once", () => withWorld(async f => {
  const pdf = PDF();
  const env = envelope([textItem("Dinner at 8"), urlItem("https://example.test/menu"), fileOf(pdf)]);
  const r = await f.post(owner, env, { "file-0": pdf });
  assert.equal(r.res.status, 202, r.text);
  assert.deepEqual(Object.keys(r.json).sort(), ["capture_id", "imports", "v"]);
  assert.equal(r.json.v, 1);
  assert.equal(r.json.capture_id, env.capture_id);
  assert.deepEqual(r.json.imports.map(i => i.item_id), env.items.map(i => i.item_id));
  assert.ok(r.json.imports.every(i => i.status === "queued" && /^[0-9a-f-]{36}$/.test(i.import_id)));

  // The rows belong to the JWT's user, and the original is at its object path with the sniffed type.
  const rows = await f.service("SELECT id, owner_id, kind FROM inbox_imports ORDER BY created_at");
  assert.deepEqual(rows.map(x => x.owner_id), [owner, owner, owner]);
  const [att] = await f.service("SELECT * FROM inbox_attachments");
  assert.equal(att.object_path, `${owner}/${r.json.imports[2].import_id}/${att.id}`);
  assert.deepEqual(f.client.storage.calls.filter(c => c[0] === "upload"), [["upload", BUCKET, att.object_path, "application/pdf"]]);
  assert.deepEqual(Buffer.from(f.client.storage.bytes.get(`${BUCKET}/${att.object_path}`)), pdf);
  assert.equal(att.sha256, sha256(pdf));
  assert.equal(f.kicks.count, 1);
  // Three imports, three jobs, one request; no task yet: the worker reserves one only for an item that needs the model (S1-15).
  assert.equal(await f.count("clearlist_ai_tasks"), 0);
  assert.equal(await f.count("inbox_jobs"), 3);
}));

test("a capture key authenticates with the apikey bearer alongside it, and the owner is the key's", () => withWorld(async f => {
  const key = await f.keyFor(owner);
  const env = envelope([textItem("From the extension")], { channel: "ios_safari" });
  const r = await f.post({ key: key.token }, env);
  assert.equal(r.res.status, 202, r.text);
  const [row] = await f.service("SELECT owner_id, capture_key_id, channel FROM inbox_imports");
  assert.deepEqual(row, { owner_id: owner, capture_key_id: key.id, channel: "ios_safari" });
  // Another user's JWT in Authorization doesn't matter once a capture key is presented, and vice versa.
  const r2 = await f.post({ headers: { "X-ClearList-Capture": key.token, Authorization: `Bearer jwt-${other}` } }, envelope([textItem("Second")]));
  assert.equal(r2.res.status, 202);
  assert.equal((await f.service("SELECT DISTINCT owner_id FROM inbox_imports")).length, 1);
}));

test("a replay answers 200 with the same ids and statuses, and a replay with different content is 409", () => withWorld(async f => {
  const pdf = PDF();
  const env = envelope([textItem("Same"), fileOf(pdf)]);
  const first = await f.post(owner, env, { "file-0": pdf });
  assert.equal(first.res.status, 202);
  const before = await footprint(f);
  const uploadsBefore = f.uploads().length;
  const again = await f.post(owner, env, { "file-0": pdf });
  assert.equal(again.res.status, 200, again.text);
  assert.deepEqual(again.json, first.json);
  // Nothing new in the database, no new object, no second charge.
  assert.deepEqual(await footprint(f), before);
  assert.equal(f.uploads().length, uploadsBefore);
  // Different bytes under the same ids.
  const changed = PDF("different");
  const clash = await f.post(owner, { ...env, items: [env.items[0], fileOf(changed, { item_id: env.items[1].item_id, part: "file-0" })] }, { "file-0": changed });
  isError(clash, "idempotency_conflict");
  const clashText = await f.post(owner, { ...env, items: [textItem("Other text", env.items[0].item_id), env.items[1]] }, { "file-0": pdf });
  isError(clashText, "idempotency_conflict");
  assert.deepEqual(await footprint(f), before);
}));

test("a replay uploads only the originals not already stored (a half-stored capture is completed by its retry)", () => withWorld(async f => {
  const [a, b] = [PDF("a"), PDF("b")];
  const env = envelope([fileOf(a), fileOf(b)]);
  // The first upload of the request fails: Storage is briefly down.
  f.client.storage.fail("upload", 1);
  const down = await f.post(owner, env, { "file-0": a, "file-1": b });
  isError(down, "unavailable");
  assert.equal(down.json.retryable, true);
  assert.ok(Number(down.res.headers.get("Retry-After")) >= 1);
  assert.equal(f.kicks.count, 0, "no kick while an original is missing");
  assert.equal(await f.count("storage.objects"), 1, "the second original was stored");
  const [first] = await f.service("SELECT a.object_path FROM inbox_attachments a JOIN inbox_imports i ON i.id = a.import_id WHERE i.item_id = $1", [env.items[0].item_id]);
  assert.equal(await f.count("storage.objects", "name = $1", [first.object_path]), 0);
  assert.equal(await f.count("clearlist_ai_tasks"), 0, "nothing reserved at the submit (S1-15)");

  // The retry is a replay (200): it uploads the missing original only.
  f.client.storage.calls.length = 0;
  const retry = await f.post(owner, env, { "file-0": a, "file-1": b });
  assert.equal(retry.res.status, 200, retry.text);
  assert.deepEqual(f.uploads().map(c => c[2]), [first.object_path]);
  assert.equal(await f.count("storage.objects"), 2);
  assert.deepEqual(Buffer.from(f.client.storage.bytes.get(`${BUCKET}/${first.object_path}`)), a);
  assert.equal(await f.count("clearlist_ai_tasks"), 0, "still none: a replay reserves nothing");
  assert.equal(await f.count("inbox_jobs"), 2);
  assert.equal(f.kicks.count, 1, "kicked once the retry completed");
  // A third try finds everything stored and uploads nothing.
  f.client.storage.calls.length = 0;
  assert.equal((await f.post(owner, env, { "file-0": a, "file-1": b })).res.status, 200);
  assert.deepEqual(f.uploads(), []);
}));

test("a storage outage after the submit leaves queued imports, an upload_failed event and an unchanged ledger on retry", () => withWorld(async f => {
  const pdf = PDF();
  const env = envelope([fileOf(pdf)]);
  f.client.storage.fail("exists", 1);
  const down = await f.post(owner, env, { "file-0": pdf });
  isError(down, "unavailable");
  const [imp] = await f.service("SELECT id, status FROM inbox_imports");
  assert.equal(imp.status, "queued");
  // No task yet (S1-15): the worker reserves one before its first model request.
  assert.equal((await f.tasks(owner)).length, 0);
  assert.deepEqual((await f.service("SELECT event, detail FROM inbox_events WHERE import_id = $1 AND event = 'import.upload_failed'", [imp.id])), [{ event: "import.upload_failed", detail: {} }]);
  // The job is claimable: the worker or sweep can recover it without the client.
  const claimed = await f.claim();
  assert.equal(claimed.length, 1);
  await f.reserveJob(claimed[0]);
  assert.deepEqual((await f.tasks(owner)).map(t => t.state), ["reserved"]);
  // The client's retry still completes it, on the same single task.
  const retry = await f.post(owner, env, { "file-0": pdf });
  assert.equal(retry.res.status, 200);
  assert.equal((await f.tasks(owner)).length, 1);
  assert.equal(await f.count("storage.objects"), 1);
}));

// ---------------------------------------------------------------- authentication

test("401 unauthenticated: no credentials, a bad JWT, and capture keys that are garbage, wrong, expired or revoked", () => withWorld(async f => {
  const env = () => envelope([textItem("x")]);
  const good = await f.keyFor(owner);
  const revoked = await f.keyFor(owner, { revoked_at: new Date(Date.now() - 1000).toISOString() });
  const expired = await f.keyFor(owner, { expires_at: new Date(Date.now() - 1000).toISOString() });
  const wrongSecret = `${good.id}.${"0".repeat(64)}`;
  const cases = [
    ["no credential", null],
    ["a JWT of no user", { headers: { Authorization: `Bearer jwt-${randomUUID()}` } }],
    ["not a bearer", { headers: { Authorization: "Basic abc" } }],
    ["garbage key", { key: "nope" }],
    ["empty key", { key: " " }],
    ["a huge key", { key: "a".repeat(5000) }],
    ["wrong secret", { key: wrongSecret }],
    ["revoked key", { key: revoked.token }],
    ["expired key", { key: expired.token }],
    ["an unknown key id", { key: `${randomUUID()}.${"a".repeat(64)}` }],
  ];
  for (const [name, as] of cases) {
    const r = await f.post(as, env());
    assert.equal(r.res.status, 401, name);
    isError(r, "unauthenticated");
    assert.equal(r.json.retryable, true);
  }
  // A bad key is not rescued by a good JWT.
  const mixed = await f.post({ headers: { "X-ClearList-Capture": "nope", Authorization: `Bearer jwt-${owner}` } }, env());
  isError(mixed, "unauthenticated");
  assert.equal(await f.count("inbox_imports"), 0);
  // Nothing about the body was read before authentication.
  let pulled = 0;
  const body = new ReadableStream({ pull(c) { pulled++; c.enqueue(new Uint8Array(10)); } }, { highWaterMark: 0 });
  const r = await f.post(null, null, {}, { raw: { body, contentType: "multipart/form-data; boundary=x" } });
  isError(r, "unauthenticated");
  assert.equal(pulled, 0);
  // Revoking a key through the RPC stops it at once.
  const live = await f.register(owner);
  assert.equal((await f.post({ key: live.data.token }, env())).res.status, 202);
  await f.revoke(owner, live.data.key_id);
  isError(await f.post({ key: live.data.token }, env()), "unauthenticated");
}));

test("a JWT user can't submit as anyone else: an owner in the envelope, an item or the source is 400, and the rows are the caller's", () => withWorld(async f => {
  for (const field of ["owner_id", "ownerId", "user_id", "user", "uid", "account_id", "created_by", "sub", "tenant_id", "Owner-Id"]) {
    const env = envelope([textItem("x")]);
    const top = await f.post(owner, { ...env, [field]: other });
    isError(top, "invalid_envelope");
    const inItem = await f.post(owner, { ...env, items: [{ ...env.items[0], [field]: other }] });
    isError(inItem, "invalid_envelope");
    const inSource = await f.post(owner, { ...env, source: { title: "t", [field]: other } });
    isError(inSource, "invalid_envelope");
  }
  assert.equal(await f.count("inbox_imports"), 0);
  // Query strings and headers that name an owner are ignored: the rows are Olive's.
  const r = await f.post(owner, envelope([textItem("mine")]), {}, { headers: { "X-Owner-Id": other, "X-User-Id": other } });
  assert.equal(r.res.status, 202);
  assert.deepEqual((await f.service("SELECT DISTINCT owner_id FROM inbox_imports")).map(x => x.owner_id), [owner]);
  // Two users sending the same capture and item ids don't touch each other's rows (the key includes the owner).
  const shared = envelope([textItem("same ids")]);
  assert.equal((await f.post(owner, shared)).res.status, 202);
  assert.equal((await f.post(other, shared)).res.status, 202);
  assert.equal(await f.count("inbox_imports", "capture_id = $1", [shared.capture_id]), 2);
}));

// ---------------------------------------------------------------- every error code of CONTRACT §7

test("400 invalid_envelope and unsupported_version", () => withWorld(async f => {
  const ok = () => envelope([textItem("x")]);
  isError(await f.post(owner, { ...ok(), v: 2 }), "unsupported_version");
  isError(await f.post(owner, { ...ok(), v: "1" }), "invalid_envelope");
  isError(await f.post(owner, { ...ok(), extra: 1 }), "invalid_envelope");
  isError(await f.post(owner, { ...ok(), channel: "carrier_pigeon" }), "invalid_envelope");
  isError(await f.post(owner, { ...ok(), items: [] }), "invalid_envelope");
  isError(await f.post(owner, "{not json"), "invalid_envelope");
  isError(await f.post(owner, "[1,2]"), "invalid_envelope");
  isError(await f.post(owner, { ...ok(), items: [{ item_id: randomUUID(), kind: "url", url: "ftp://x.test/" }] }), "invalid_envelope");
  // Multipart faults: no envelope part, the envelope second, a stray part, a duplicate envelope, a file part nobody declared.
  const pdf = PDF();
  const withFile = envelope([fileOf(pdf)]);
  isError(await f.post(owner, null, { "file-0": pdf }, { envelopePart: false }), "invalid_envelope");
  isError(await f.post(owner, withFile, {}), "invalid_envelope"); // the declared file never arrives
  isError(await f.post(owner, withFile, { "file-0": pdf }, { extraParts: [["file-5", pdf]] }), "invalid_envelope");
  isError(await f.post(owner, withFile, { "file-0": pdf }, { extraParts: [["envelope", Buffer.from(JSON.stringify(withFile))]] }), "invalid_envelope");
  const m = multipartBody({ env: withFile, files: { "file-0": pdf } });
  const reordered = Buffer.concat([m.body.subarray(m.body.indexOf("--" + m.boundary, 10))]);
  isError(await f.post(owner, null, {}, { raw: { body: reordered, contentType: m.contentType } }), "invalid_envelope");
  // Bytes that disagree with the envelope's size or hash.
  const wrongSize = await f.post(owner, envelope([fileOf(pdf, { byte_size: pdf.byteLength + 5 })]), { "file-0": pdf });
  isError(wrongSize, "invalid_envelope");
  const wrongHash = await f.post(owner, envelope([fileOf(pdf, { sha256: "0".repeat(64) })]), { "file-0": pdf });
  isError(wrongHash, "invalid_envelope");
  // Not multipart at all, a truncated body, and a missing body.
  isError(await f.post(owner, null, {}, { raw: { body: Buffer.from("{}"), contentType: "application/json" } }), "invalid_envelope");
  isError(await f.post(owner, null, {}, { raw: { body: m.body.subarray(0, m.body.length - 40), contentType: m.contentType } }), "invalid_envelope");
  assert.equal(await f.count("inbox_imports"), 0);
  assert.equal(await f.count("storage.objects"), 0);
}));

test("403 channel_disabled: a trusted-only channel on the public route (before any database call) and a channel switched off; 403 not_enabled when ingest is off", () => withWorld(async f => {
  for (const channel of ["email", "test_synthetic"]) {
    f.client.calls.length = 0;
    const r = await f.post(owner, envelope([textItem("x")], { channel }));
    isError(r, "channel_disabled");
    assert.equal(r.json.retryable, true);
    assert.ok(!f.client.calls.some(c => c[0] === "inbox_submit_core"), "refused before the core");
  }
  await f.setFlag("channel:ios_share", "off");
  isError(await f.post(owner, envelope([textItem("x")])), "channel_disabled");
  await f.setFlag("channel:ios_share", "on");
  await f.setFlag("ingest", "off");
  const off = await f.post(owner, envelope([textItem("x")]));
  isError(off, "not_enabled");
  assert.equal(off.json.retryable, true);
  assert.equal(await f.count("inbox_imports"), 0);
}));

test("413 too_large: the content length, the envelope part, a part over its declared size, the item count, the text and the sidecar", () => withWorld(async f => {
  // A request over 30 MB is refused on Content-Length, before a byte of the body is read.
  let pulled = 0;
  const body = new ReadableStream({ pull(c) { pulled++; c.enqueue(new Uint8Array(1024)); } }, { highWaterMark: 0 });
  const big = await f.post(owner, null, {}, { raw: { body, contentType: "multipart/form-data; boundary=x" }, headers: { "Content-Length": String(INBOX_LIMITS.maxRequestBytes + 1_000_000) } });
  isError(big, "too_large");
  assert.equal(pulled, 0);
  // An envelope part over 64 KiB.
  const fat = JSON.stringify({ ...envelope([textItem("x")]), source: { title: "t".repeat(INBOX_LIMITS.maxEnvelopeBytes) } });
  isError(await f.post(owner, fat), "too_large");
  // Item count, text and sidecar limits come from the contract validator.
  isError(await f.post(owner, envelope(Array.from({ length: 11 }, (_, i) => textItem(`item ${i}`)))), "too_large");
  isError(await f.post(owner, envelope([textItem("x".repeat(INBOX_LIMITS.maxTextChars + 1))])), "too_large");
  const pdf = PDF();
  isError(await f.post(owner, envelope([fileOf(pdf, { text: "t".repeat(INBOX_LIMITS.maxSidecarChars + 1) })]), { "file-0": pdf }), "too_large");
  isError(await f.post(owner, envelope([fileOf(pdf, { byte_size: INBOX_LIMITS.maxFileBytes + 1 })]), { "file-0": pdf }), "too_large");
  assert.equal(await f.count("inbox_imports"), 0);
}));

test("an oversize part is 413 without being read fully; so is one past the total, and a spoofed type is 415 after its first 8 KiB", () => withWorld(async f => {
  const enc = new TextEncoder();
  const stream = (head, { chunk = 64 * 1024, chunks = 200, onPull }) => {
    let i = -1;
    return new ReadableStream({ pull(c) { i++; onPull?.(i); if (i === 0) c.enqueue(head); else if (i <= chunks) c.enqueue(new Uint8Array(chunk).fill(0x61)); else c.close(); } }, { highWaterMark: 0 });
  };
  const frame = (env, mime = "application/pdf") => {
    const boundary = "b" + randomUUID();
    const first = Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="envelope"\r\n\r\n${JSON.stringify(env)}\r\n--${boundary}\r\nContent-Disposition: form-data; name="file-0"; filename="x"\r\nContent-Type: ${mime}\r\n\r\n%PDF-1.7\n`);
    return { boundary, first, contentType: `multipart/form-data; boundary=${boundary}` };
  };
  // Declared 100 bytes, 12.8 MB on offer: refused after the first chunk past 100 bytes.
  const env = envelope([{ ...fileItem("x"), byte_size: 100, sha256: sha256("x") }]);
  let m = frame(env);
  let pulls = 0;
  let r = await f.post(owner, null, {}, { raw: { body: stream(m.first, { onPull: i => { pulls = i; } }), contentType: m.contentType } });
  isError(r, "too_large");
  assert.ok(pulls <= 2, `read ${pulls} chunks of 200`);
  assert.equal(await f.count("inbox_imports"), 0);

  // Declared 10 MB (the limit) but streaming forever: the total cap stops it.
  const bigEnv = envelope([{ ...fileItem("x"), byte_size: INBOX_LIMITS.maxFileBytes, sha256: sha256("x") }]);
  m = frame(bigEnv);
  pulls = 0;
  r = await f.post(owner, null, {}, { raw: { body: stream(m.first, { chunk: 1024 * 1024, chunks: 1000, onPull: i => { pulls = i; } }), contentType: m.contentType } });
  isError(r, "too_large");
  assert.ok(pulls <= 12, `read ${pulls} MB`);

  // A PNG sent as a PDF: 415 once 8 KiB are in, not after the whole body.
  const png = Buffer.concat([PNG(), Buffer.alloc(9000, 1)]);
  const spoof = envelope([{ ...fileOf(png), byte_size: 5_000_000, sha256: sha256("x") }]);
  const sm = frame(spoof);
  const head = Buffer.concat([sm.first.subarray(0, sm.first.length - "%PDF-1.7\n".length), PNG()]);
  pulls = 0;
  r = await f.post(owner, null, {}, { raw: { body: stream(head, { chunk: 64 * 1024, chunks: 70, onPull: i => { pulls = i; } }), contentType: sm.contentType } });
  isError(r, "unsupported_type");
  assert.ok(pulls <= 2, `read ${pulls} chunks`);
  assert.ok(enc.encode("x"));
}));

test("415 unsupported_type: a spoofed MIME type, an unsupported declared type, text with control bytes and a type in the wrong family", () => withWorld(async f => {
  const pdf = PDF();
  const png = PNG();
  const post = (bytes, declared, row = {}) => f.post(owner, envelope([fileOf(bytes, { declared_mime: declared, ...row })]), { "file-0": bytes });
  isError(await post(png, "application/pdf"), "unsupported_type");            // a PNG that says it's a PDF
  isError(await post(pdf, "image/png"), "unsupported_type");                  // a PDF that says it's a PNG
  isError(await post(pdf, "image/jpeg"), "unsupported_type");
  isError(await post(Buffer.from("MZ\u0000\u0000exe"), "text/plain"), "unsupported_type"); // control bytes are not text
  isError(await post(Buffer.from([0xff, 0xfe, 0x00, 0x01]), "application/pdf"), "unsupported_type");
  isError(await post(pdf, "image/gif"), "unsupported_type");                  // not on the list at all
  isError(await post(pdf, "application/zip"), "unsupported_type");
  isError(await post(Buffer.from("%PDF-1.7 hello"), "text/plain"), "unsupported_type");
  assert.equal(await f.count("inbox_imports"), 0);
  assert.equal(await f.count("storage.objects"), 0);
  // The declared parameters and case are ignored; HEIC and HEIF are one family; plain text passes.
  assert.equal((await post(pdf, "Application/PDF; charset=binary")).res.status, 202);
  const heic = Buffer.concat([Buffer.from([0, 0, 0, 24]), Buffer.from("ftypheic"), Buffer.alloc(16)]);
  assert.equal((await post(heic, "image/heif")).res.status, 202);
  assert.equal((await post(Buffer.from("just some text\n"), "text/plain")).res.status, 202);
  const stored = await f.service("SELECT sniffed_mime FROM inbox_attachments ORDER BY sniffed_mime");
  assert.deepEqual(stored.map(r => r.sniffed_mime), ["application/pdf", "image/heic", "text/plain"]);
  assert.deepEqual(f.uploads().map(c => c[3]).sort(), ["application/pdf", "image/heic", "text/plain"]);
}));

test("429 rate_limited carries Retry-After, and 503 unavailable carries Retry-After when the database or Storage fails", () => withWorld(async f => {
  await f.setOps({ items_per_hour: 2 });
  assert.equal((await f.post(owner, envelope([textItem("a"), textItem("b")]))).res.status, 202);
  const r = await f.post(owner, envelope([textItem("c")]));
  isError(r, "rate_limited");
  assert.equal(r.json.retryable, true);
  const wait = Number(r.res.headers.get("Retry-After"));
  assert.ok(wait >= 1 && wait <= 3600, `Retry-After ${wait}`);
  assert.equal(await f.count("inbox_imports"), 2);

  await f.setOps({ items_per_hour: 60 });
  f.rpcFaults.set("inbox_submit_core", { code: "XX000", message: "connection terminated", hint: null, details: null });
  const down = await f.post(owner, envelope([textItem("d")]));
  isError(down, "unavailable");
  assert.ok(Number(down.res.headers.get("Retry-After")) >= 1);
  f.rpcFaults.set("inbox_submit_core", { code: "XX000", message: "x", hint: "not_a_code", details: null });
  isError(await f.post(owner, envelope([textItem("d")])), "unavailable");
  f.rpcFaults.delete("inbox_submit_core");
  // The key lookup failing is also 503, never a false 401.
  f.rpcFaults.set("inbox_resolve_capture_key", { code: "XX000", message: "x", hint: null, details: null });
  isError(await f.post({ key: `${randomUUID()}.${"a".repeat(64)}` }, envelope([textItem("e")])), "unavailable");
}));

test("every code in CONTRACT §7 is reachable and has a status and retryable flag; other methods are refused; OPTIONS answers CORS", () => withWorld(async f => {
  assert.deepEqual([...INBOX_ERROR_CODES].sort(), ["channel_disabled", "idempotency_conflict", "invalid_envelope", "not_enabled", "rate_limited", "too_large", "unauthenticated", "unavailable", "unsupported_type", "unsupported_version"]);
  const get = await f.ingest(new Request("https://x.test/inbox-ingest", { method: "GET", headers: { Authorization: `Bearer jwt-${owner}` } }));
  assert.equal(get.status, 405);
  const options = await f.ingest(new Request("https://x.test/inbox-ingest", { method: "OPTIONS" }));
  assert.equal(options.status, 204);
  assert.match(options.headers.get("Access-Control-Allow-Headers"), /authorization/i);
}));

// ---------------------------------------------------------------- logs

test("nothing a request carried is logged: no text, name, URL, source, key, id or object path, on success or failure", () => withWorld(async f => {
  const marker = `zq${randomUUID().replaceAll("-", "")}`;
  const pdf = PDF(marker);
  const key = await f.keyFor(owner);
  const env = envelope([textItem(`secret text ${marker}`), urlItem(`https://example.test/${marker}/path?q=${marker}`),
    fileOf(pdf, { name: `${marker}-booking.pdf`, text: `sidecar ${marker}` })], { source: { title: `title ${marker}`, url: `https://source.test/${marker}` } });
  assert.equal((await f.post({ key: key.token }, env, { "file-0": pdf })).res.status, 202);
  assert.equal((await f.post({ key: key.token }, env, { "file-0": pdf })).res.status, 200); // a replay
  isError(await f.post(owner, { ...env, owner_id: other }, { "file-0": pdf }), "invalid_envelope");
  isError(await f.post(owner, { ...env, items: [{ ...env.items[0], text: `x ${marker}` }, env.items[1], env.items[2]] }, { "file-0": PNG(marker) }), "unsupported_type");
  f.client.storage.fail("upload", 5);
  const unstored = PDF(`${marker} unstored`);
  isError(await f.post(owner, envelope([fileOf(unstored, { name: marker })]), { "file-0": unstored }), "unavailable");
  f.rpcFaults.set("inbox_submit_core", { code: "XX000", message: `broke on ${marker}`, hint: null, details: marker });
  isError(await f.post(owner, envelope([textItem(marker)])), "unavailable");
  const ids = [key.token, key.secret, env.capture_id, ...env.items.map(i => i.item_id), ...(await f.service("SELECT i.id, a.object_path FROM inbox_imports i LEFT JOIN inbox_attachments a ON a.import_id = i.id")).flatMap(r => [r.id, r.object_path]).filter(Boolean)];
  const all = f.logs.join("\n");
  assert.ok(f.logs.length > 0, "requests log a line each");
  assert.ok(!all.includes(marker), "no user content");
  for (const secret of [...ids, owner, other, `jwt-${owner}`]) assert.ok(!all.includes(secret), `no identifier ${secret.slice(0, 8)}`);
  assert.ok(!/https?:\/\//.test(all), "no URL");
  for (const line of f.logs.filter(l => l.startsWith("{"))) assert.equal(JSON.parse(line).fn, "inbox-ingest");
}));

// ---------------------------------------------------------------- the trusted entry and the channel contract

test("test_synthetic and email are refused publicly and accepted through submitTrusted; a second adapter reaches the same pipeline", () => withWorld(async f => {
  // The public route refuses both (see also the 403 test); the same envelopes pass the trusted entry's validation.
  const synthetic = () => envelope([textItem("synthetic hello")], { channel: "test_synthetic" });
  isError(await f.post(owner, synthetic()), "channel_disabled");
  const deps = { client: f.deps.client, storage: f.deps.storage, kick: f.deps.kick, background: f.deps.background };

  // A synthetic adapter: authenticates its own source, resolves the owner itself and builds the envelope.
  const adapter = { channel: "test_synthetic", resolveOwner: () => owner,
    build: (text, pdf) => envelope([textItem(text), ...(pdf ? [fileOf(pdf)] : [])], { channel: "test_synthetic" }) };
  const pdf = PDF();
  const env = adapter.build("from a second adapter", pdf);
  const out = await f.run(() => submitTrusted(adapter.channel, adapter.resolveOwner(), env, { "file-0": pdf }, deps));
  assert.equal(out.ok, true, JSON.stringify(out));
  assert.equal(out.status, 202);
  assert.deepEqual(Object.keys(out.body).sort(), ["capture_id", "imports", "v"]);
  assert.equal(f.kicks.count, 1);
  // The same tables, queue and ledger as an app channel's capture.
  const [synth] = await f.service("SELECT * FROM inbox_imports WHERE channel = 'test_synthetic' AND kind = 'text'");
  const app = await f.post(owner, envelope([textItem("from an app")]));
  const [real] = await f.service("SELECT * FROM inbox_imports WHERE id = $1", [app.json.imports[0].import_id]);
  for (const col of ["status", "lane", "kind", "contract_version", "owner_id"]) assert.equal(synth[col], real[col], col);
  assert.equal(await f.count("inbox_jobs", "import_id = $1", [synth.id]), 1);
  // One ledger, and neither channel reserves a task at submit (S1-15).
  assert.equal(await f.count("clearlist_ai_tasks"), 0);
  assert.equal(await f.count("storage.objects"), 1);
  // A replay through the trusted entry is a 200 with no new upload.
  const uploadsBefore = f.uploads().length;
  const again = await submitTrusted(adapter.channel, owner, env, { "file-0": pdf }, deps);
  assert.equal(again.status, 200);
  assert.deepEqual(again.body, out.body);
  assert.equal(f.uploads().length, uploadsBefore);

  // email: valid for the trusted route, and Part 1's database still refuses it with channel_disabled.
  f.client.calls.length = 0;
  const email = await submitTrusted("email", owner, envelope([textItem("mail")], { channel: "email" }), {}, deps);
  assert.equal(email.ok, false);
  assert.equal(email.body.error, "channel_disabled");
  assert.ok(f.client.calls.some(c => c[0] === "inbox_submit_core"), "it got as far as the core");
  assert.equal(await f.count("inbox_imports", "channel = 'email'"), 0);
}));

test("submitTrusted keeps the pipeline's checks: owner fields, mismatched files, spoofed bytes, a non-UUID owner and a wrong channel", () => withWorld(async f => {
  const deps = { client: f.deps.client, storage: f.deps.storage };
  const pdf = PDF();
  const base = () => envelope([fileOf(pdf)], { channel: "test_synthetic" });
  const code = r => r.ok ? "ok" : r.body.error;
  assert.equal(code(await submitTrusted("test_synthetic", owner, { ...base(), owner_id: other }, { "file-0": pdf }, deps)), "invalid_envelope");
  assert.equal(code(await submitTrusted("test_synthetic", "not-a-uuid", base(), { "file-0": pdf }, deps)), "invalid_envelope");
  assert.equal(code(await submitTrusted("ios_share", owner, base(), { "file-0": pdf }, deps)), "invalid_envelope");
  assert.equal(code(await submitTrusted("test_synthetic", owner, base(), {}, deps)), "invalid_envelope");
  assert.equal(code(await submitTrusted("test_synthetic", owner, base(), { "file-0": pdf, "file-1": pdf }, deps)), "invalid_envelope");
  assert.equal(code(await submitTrusted("test_synthetic", owner, base(), { "file-0": PDF("other bytes") }, deps)), "invalid_envelope");
  const spoof = envelope([fileOf(PNG(), { declared_mime: "application/pdf" })], { channel: "test_synthetic" });
  assert.equal(code(await submitTrusted("test_synthetic", owner, spoof, { "file-0": PNG() }, deps)), "unsupported_type");
  assert.equal(code(await submitTrusted("test_synthetic", owner, { ...base(), v: 3 }, { "file-0": pdf }, deps)), "unsupported_version");
  assert.equal(await f.count("inbox_imports"), 0);
  // No route is bound to it: the handlers never name it, and the HTTP source doesn't import it.
}));

test("submitTrusted is not reachable over HTTP: the function sources never import it", async () => {
  const { readFile, readdir } = await import("node:fs/promises");
  for (const dir of ["inbox-ingest", "inbox-api"]) {
    for (const file of await readdir(new URL(`../functions/${dir}/`, import.meta.url))) {
      const source = await readFile(new URL(`../functions/${dir}/${file}`, import.meta.url), "utf8");
      assert.ok(!/submitTrusted|trusted\.ts/.test(source.replace(/\/\*[\s\S]*?\*\/|\/\/.*$/gm, "")), `${dir}/${file}`);
    }
  }
});

// ---------------------------------------------------------------- the streaming reader

const bytesOf = s => new TextEncoder().encode(s);
async function parse(body, boundary, size) {
  const stream = new ReadableStream({ start(c) { for (let i = 0; i < body.length; i += size) c.enqueue(body.slice(i, i + size)); c.close(); } });
  const parts = [];
  await readMultipart(stream, boundary, info => {
    const chunks = [];
    return { write: c => chunks.push(Buffer.from(c)), end: () => parts.push({ ...info, body: Buffer.concat(chunks) }) };
  }, { maxTotalBytes: 1 << 20 });
  return parts;
}

test("the multipart reader returns the same parts however the body is split, including a boundary-like string inside a file", async () => {
  const boundary = "XyZ-boundary";
  const tricky = Buffer.concat([Buffer.from("line\r\n--XyZ-boundar"), Buffer.from("\r\n--XyZ"), Buffer.alloc(300, 7), Buffer.from("\r\n")]);
  const m = multipartBody({ env: { hello: "wörld" }, files: { "file-0": tricky, "file-1": Buffer.alloc(0) }, boundary });
  const prefixed = Buffer.concat([Buffer.from("preamble text\r\n"), m.body, Buffer.from("epilogue")]);
  for (const body of [m.body, prefixed]) {
    for (const size of [1, 2, 3, 7, 16, 100, 100000]) {
      const parts = await parse(body, boundary, size);
      assert.deepEqual(parts.map(p => p.name), ["envelope", "file-0", "file-1"], `size ${size}`);
      assert.equal(JSON.parse(parts[0].body.toString()).hello, "wörld");
      assert.deepEqual(parts[1].body, tricky);
      assert.equal(parts[1].filename, "blob");
      assert.equal(parts[2].body.length, 0);
    }
  }
  assert.equal(multipartBoundary('multipart/form-data; boundary="a b"'), "a b");
  assert.equal(multipartBoundary("multipart/form-data; charset=x; boundary=abc"), "abc");
  assert.equal(multipartBoundary("multipart/mixed; boundary=abc"), null);
  assert.equal(multipartBoundary("multipart/form-data"), null);
});

test("the multipart reader refuses a body with no closing boundary, bad headers, a part without a name and too many parts", async () => {
  const boundary = "bb";
  const run = (text, size = 5) => parse(bytesOf(text), boundary, size);
  await assert.rejects(run("--bb\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\nbody"), e => e.kind === "malformed");
  await assert.rejects(run("--bb\r\nnonsense\r\n\r\nx\r\n--bb--"), e => e.kind === "malformed");
  await assert.rejects(run("--bb\r\nContent-Type: text/plain\r\n\r\nx\r\n--bb--"), e => e.kind === "malformed");
  await assert.rejects(run("--bb\r\nContent-Disposition: attachment; name=\"a\"\r\n\r\nx\r\n--bb--"), e => e.kind === "malformed");
  await assert.rejects(run(`--bb\r\nContent-Disposition: form-data; name="a"\r\n\r\nx\r\n--bbx`), e => e.kind === "malformed");
  const many = Array.from({ length: 14 }, (_, i) => `--bb\r\nContent-Disposition: form-data; name="p${i}"\r\n\r\nx\r\n`).join("") + "--bb--";
  await assert.rejects(run(many, 100), e => e.kind === "malformed");
  const ok = await run(`--bb\r\nContent-Disposition: form-data; name=x\r\n\r\nvalue\r\n--bb--\r\n`, 3);
  assert.equal(ok[0].name, "x");
  // A body over the total cap is too_large.
  const stream = new ReadableStream({ start(c) { c.enqueue(new Uint8Array(100)); c.enqueue(new Uint8Array(100)); c.close(); } });
  await assert.rejects(readMultipart(stream, "bb", () => ({ write() {}, end() {} }), { maxTotalBytes: 150 }), e => e.kind === "too_large");
});
