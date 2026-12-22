// Regression tests for the Smart Inbox slice security review (docs/universal-inbox/SECURITY_REVIEW_S1.md, batch S1-14):
//   S1-H1   reading a hostile web page's structured data is linear, and returns what the old regexes returned;
//   S1-M1   ingest keeps its own copy of the bytes it hashed, whatever size the body's chunks come in;
//   S1-L14  no Edge function's entry point reaches the trusted-service entry (submitTrusted), directly or not;
//   risk 1  every inbox function that takes an advisory lock or writes is VOLATILE (a fresh snapshot per statement);
//   risk 3  the SQL payload check never accepts what contract.ts refuses (thousands of mutated payloads).
// No network, no model, no secret.
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { readdir, readFile, stat } from "node:fs/promises";
import test from "node:test";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { FileVerifier } from "../functions/_shared/inbox/submit.ts";
import { extractJsonLdBlocks, extractStructured } from "../functions/_shared/safe-fetch/structured.ts";
import { decodeEntities } from "../functions/link-preview/parse.ts";
import { inboxDeviceFixture } from "./inbox-fixture.mjs";
import { envelope, fileOf, ingestFixture, multipartBody, owner } from "./inbox-ingest-harness.mjs";

const sha256 = bytes => createHash("sha256").update(bytes).digest("hex");

// ---------------------------------------------------------------- S1-H1: structured data from a hostile page

// The regexes structured.ts used before S1-14, kept here as the reference the linear scans must agree with.
const reference = (() => {
  const MAX_SCAN_CHARS = 1024 * 1024, MAX_JSON_LD_BLOCKS = 20, MAX_JSON_LD_CHARS = 256 * 1024, MAX_META_CHARS = 1000;
  const JSON_LD = /<script[^>]*type\s*=\s*["']application\/ld\+json["'][^>]*>([\s\S]*?)<\/script>/gi;
  const blocks = html => {
    const out = [];
    for (const m of html.slice(0, MAX_SCAN_CHARS).matchAll(JSON_LD)) {
      const text = m[1].trim();
      if (text && text.length <= MAX_JSON_LD_CHARS) out.push(text);
      if (out.length >= MAX_JSON_LD_BLOCKS) break;
    }
    return out;
  };
  const metaContent = (html, key) => {
    for (const m of html.matchAll(/<meta\b[^>]*>/gi)) {
      const tag = m[0];
      if (tag.length > 4096) continue;
      const name = /\b(?:property|name)\s*=\s*["']([^"']+)["']/i.exec(tag)?.[1]?.toLowerCase();
      if (name !== key) continue;
      const content = /\bcontent\s*=\s*"([^"]*)"|\bcontent\s*=\s*'([^']*)'/i.exec(tag);
      const value = decodeEntities(content?.[1] ?? content?.[2] ?? "").replace(/\s+/g, " ").trim();
      if (value) return value.slice(0, MAX_META_CHARS);
    }
    return null;
  };
  const structured = fullHtml => {
    const html = fullHtml.slice(0, MAX_SCAN_CHARS);
    const jsonLd = [];
    for (const block of blocks(html)) { try { jsonLd.push(JSON.parse(block)); } catch { /* skipped */ } }
    const meta = {};
    const title = metaContent(html, "og:title") ?? metaContent(html, "twitter:title")
      ?? (() => { const t = /<title[^>]*>([\s\S]{0,2000}?)<\/title>/i.exec(html)?.[1]; return t ? decodeEntities(t).replace(/\s+/g, " ").trim() || null : null; })();
    if (title) meta.title = title.slice(0, MAX_META_CHARS);
    const description = metaContent(html, "og:description") ?? metaContent(html, "description") ?? metaContent(html, "twitter:description");
    if (description) meta.description = description;
    const site = metaContent(html, "og:site_name");
    if (site) meta.site_name = site;
    return { jsonLd, meta };
  };
  return { blocks, structured };
})();

/** About [bytes] characters of [unit] repeated, inside a page's head. */
const page = (unit, bytes = 256 * 1024) => "<!doctype html><html><head>" + unit.repeat(Math.ceil(bytes / unit.length));

/** Hostile shapes: each made every match attempt of the old regexes scan to the end of the text. */
const HOSTILE = {
  "<meta with no closing >": page("<meta"),
  "upper-case <META with no closing >": page("<META "),
  "<script with no closing >": page("<script"),
  "JSON-LD scripts that never close": page('<script type="application/ld+json">{"a":1}', 512 * 1024),
  "<title with no closing >": page("<title"),
  "titles whose </title> is too far away": page("<title>" + "x".repeat(2100)) + "</title>",
};

for (const [name, html] of Object.entries(HOSTILE)) {
  test(`S1-H1: a page of ${name} (256 to 512 KiB) is read in linear time`, () => {
    const started = performance.now();
    extractStructured(html);
    extractJsonLdBlocks(html);
    const ms = performance.now() - started;
    // The linear scans take a few milliseconds; the old regexes took 3 to 160 seconds on these pages.
    assert.ok(ms < 1000, `${name}: ${ms.toFixed(0)} ms`);
  });
}

test("S1-H1: a whole 1 MiB page of every hostile shape at once is still read in well under a second", () => {
  const html = Object.values(HOSTILE).map(h => h.slice(0, 170 * 1024)).join("");
  const started = performance.now();
  extractStructured(html);
  assert.ok(performance.now() - started < 1000);
});

test("S1-H1: the linear scans return exactly what the old regexes returned, on real-looking and random pages", () => {
  const pages = [
    `<html><head><script type="application/ld+json">{"@type":"Recipe"}</script>
     <SCRIPT TYPE='application/ld+json' data-x="1">  [1,2]  </SCRIPT><script type="text/javascript">var a=1</script>
     <script type="application/ld+json">{ not json</script></head></html>`,
    `<title> A &amp; B </title><meta property="og:description" content="Nice &quot;one&quot;">`,
    `<meta name="og:title" content="First"><meta property="og:title" content="Second"><metadata name="description" content="no">`,
    `<meta-x name="description" content='dash counts as a word break'><meta/name="og:site_name"/content="S">`,
    `<title>` + "y".repeat(2500) + `<title>near</title>`,
    `<script type="application/ld+json" <script>{"nested":true}</script>`,
    `<script>no type</script><script type="application/ld+json">{"after":1}</script><script type="application/ld+json">open`,
    `<TITLE>Upper</TITLE><META NAME="DESCRIPTION" CONTENT="Shout">`,
    `<title>` + "z".repeat(2000) + `</title>`, `<title>` + "z".repeat(2001) + `</title>`,
    `<meta name="description" content="` + "w".repeat(5000) + `">`,
    `ſcript K İ <scrİpt type="application/ld+json">{"x":1}</script>`,
    "",
  ];
  const fragments = ["<script", "<SCRIPT", "</script>", "</SCRIPT >", " type=\"application/ld+json\"", " TYPE = 'application/LD+JSON'", ">", "<",
    "<meta", "<META", "<metadata", "<meta-x", " property=\"og:title\"", " name='description'", " content=\"Hi &amp; there\"", " content='x'",
    "<title", "<TITLE>", "</title>", "</TITLE>", "{\"@type\":\"Recipe\"}", "[1,2]", " ", "\n", "x".repeat(700), "a", "\"", "'",
    " name=\"og:site_name\" content=\"S\"", "ſ", "K", "İ"];
  let seed = 20261217;
  const next = n => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed % n; };
  for (let k = 0; k < 4000; k++) {
    let html = "";
    for (let j = 0, len = 1 + next(40); j < len; j++) html += fragments[next(fragments.length)];
    pages.push(html);
  }
  for (const html of pages) {
    assert.deepEqual(extractJsonLdBlocks(html), reference.blocks(html), html.slice(0, 300));
    assert.deepEqual(extractStructured(html), reference.structured(html), html.slice(0, 300));
  }
});

// ---------------------------------------------------------------- S1-M1: ingest memory

test("S1-M1: FileVerifier keeps its own copy of the bytes it hashed, fed one byte at a time from a buffer that is then reused", () => {
  const bytes = Buffer.from("Booking reference QX7RTZ, a plain text file of several dozen bytes.\n");
  const item = { item_id: randomUUID(), kind: "file", part: "file-0", name: "a.txt", declared_mime: "text/plain", byte_size: bytes.length,
    sha256: sha256(bytes) };
  // The reader's array: each chunk is a one-byte view into it, and it is overwritten once the chunks are written.
  const parent = new Uint8Array(64 * 1024);
  parent.set(bytes, 1000);
  const verifier = new FileVerifier(item);
  for (let i = 0; i < bytes.length; i++) verifier.write(parent.subarray(1000 + i, 1001 + i));
  parent.fill(0x41);
  const prepared = verifier.finish();
  assert.equal(prepared.sha256, item.sha256);
  assert.equal(prepared.sniffed_mime, "text/plain");
  const kept = prepared.take();
  assert.equal(kept.byteLength, bytes.length);
  assert.equal(kept.buffer.byteLength <= 64 * 1024, true, "the copy is no bigger than the first buffer");
  assert.deepEqual(Buffer.from(kept), bytes, "what is stored is what was hashed");
  assert.throws(() => prepared.take(), /already taken/);
});

test("S1-M1: FileVerifier still refuses a part over its declared size, and sniffs once 8 KiB are in, whatever the chunking", () => {
  const big = Buffer.concat([Buffer.from("%PDF-1.7\n"), Buffer.alloc(20000, 0x20)]);
  const item = { item_id: randomUUID(), kind: "file", part: "file-0", name: "a.pdf", declared_mime: "application/pdf", byte_size: big.length,
    sha256: sha256(big) };
  const v = new FileVerifier(item);
  for (let at = 0; at < big.length; at += 7) v.write(big.subarray(at, Math.min(at + 7, big.length)));
  assert.deepEqual(Buffer.from(v.finish().take()), big);
  const over = new FileVerifier({ ...item, byte_size: 10 });
  assert.throws(() => over.write(big.subarray(0, 11)), e => e.failure?.body?.error === "too_large");
  const spoof = new FileVerifier({ ...item, declared_mime: "image/png" });
  assert.throws(() => spoof.write(big.subarray(0, 9000)), e => e.failure?.body?.error === "unsupported_type");
});

test("S1-M1: a capture whose body arrives one byte at a time is received, and the stored original is the one sent", async () => {
  const f = await ingestFixture();
  try {
    const bytes = Buffer.concat([Buffer.from("%PDF-1.7\n% one byte at a time\n"), Buffer.alloc(3000, 0x2e), Buffer.from("\n%%EOF\n")]);
    const item = fileOf(bytes);
    const env = envelope([item]);
    const m = multipartBody({ env, files: { "file-0": bytes } });
    let at = 0;
    const body = new ReadableStream({ pull(controller) {
      if (at >= m.body.length) { controller.close(); return; }
      controller.enqueue(new Uint8Array(m.body.subarray(at, at + 1)));
      at += 1;
    } });
    const r = await f.post(owner, env, {}, { raw: { body, contentType: m.contentType } });
    assert.equal(r.res.status, 202, r.text);
    const [attachment] = (await f.db.query("SELECT object_path, sha256 FROM inbox_attachments")).rows;
    assert.equal(attachment.sha256, sha256(bytes));
    assert.deepEqual(Buffer.from(await f.deps.storage.download(attachment.object_path)), bytes);
  } finally { await f.db.close(); }
});

// ---------------------------------------------------------------- S1-L14: no route to the trusted entry

const FUNCTIONS = new URL("../functions/", import.meta.url);

/** Every local module [entry] imports, transitively (static, dynamic and re-exports; type-only imports too). */
async function importGraph(entry) {
  const seen = new Set();
  const stack = [entry];
  while (stack.length > 0) {
    const url = stack.pop();
    if (seen.has(url.href)) continue;
    seen.add(url.href);
    const source = (await readFile(url, "utf8")).replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
    for (const m of source.matchAll(/\bfrom\s*["']([^"']+)["']|\bimport\s*\(\s*["']([^"']+)["']\s*\)|\bimport\s+["']([^"']+)["']/g)) {
      const spec = m[1] ?? m[2] ?? m[3];
      if (spec.startsWith(".")) stack.push(new URL(spec, url));
    }
  }
  return seen;
}

test("S1-L14: no Edge function's entry point reaches _shared/inbox/trusted.ts, directly or through another module", async () => {
  const trusted = new URL("_shared/inbox/trusted.ts", FUNCTIONS).href;
  const submit = new URL("_shared/inbox/submit.ts", FUNCTIONS).href;
  const entries = [];
  for (const dir of await readdir(FUNCTIONS)) {
    if (dir.startsWith("_")) continue;
    const index = new URL(`${dir}/index.ts`, FUNCTIONS);
    try { await stat(index); } catch { continue; }
    entries.push([dir, index]);
  }
  assert.ok(entries.some(([d]) => d === "inbox-worker") && entries.some(([d]) => d === "inbox-ingest") && entries.length >= 10, entries.map(([d]) => d).join());
  for (const [dir, index] of entries) {
    const graph = await importGraph(index);
    assert.ok(!graph.has(trusted), `${dir} reaches trusted.ts`);
    if (dir === "inbox-ingest") assert.ok(graph.has(submit), "the walk follows imports (ingest reaches submit.ts)");
  }
  // The walk would see it: trusted.ts itself reaches submit.ts.
  assert.ok((await importGraph(new URL(trusted))).has(submit));
});

// ---------------------------------------------------------------- risk 1: snapshots

test("risk 1: every inbox function that takes an advisory lock or writes is VOLATILE, so each statement after the lock sees the last holder's commit", async () => {
  const f = await inboxDeviceFixture();
  try {
    const rows = (await f.db.query(`SELECT p.oid::regprocedure::text AS fn, p.provolatile, p.prosrc FROM pg_proc p
      WHERE p.pronamespace = 'public'::regnamespace
        AND (p.proname LIKE 'inbox\\_%' OR p.proname LIKE 'clearlist\\_ai\\_%' OR p.proname LIKE 'clearlist\\_inbox\\_%' OR p.proname LIKE 'clearlist\\_plan\\_%')`)).rows;
    assert.ok(rows.length >= 40, `${rows.length} functions`);
    const writers = rows.filter(r => /pg_advisory_xact_lock|INSERT INTO|UPDATE public\.|DELETE FROM|PERFORM public\.(inbox_record_event|clearlist_ai_re)/.test(r.prosrc));
    assert.ok(writers.length >= 20, `${writers.length} writers`);
    for (const r of writers) assert.equal(r.provolatile, "v", r.fn);
  } finally { await f.db.close(); }
});

// ---------------------------------------------------------------- risk 3: the SQL twin is never looser than contract.ts

const vectors = JSON.parse(await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"));
const itemActions = JSON.parse(await readFile(new URL("./inbox-item-action-vectors.json", import.meta.url), "utf8"));

/** Values that sit on, or just past, an edge of some rule. */
const ODD = [
  "", " ", "a", "a".repeat(100), "a".repeat(101), "a".repeat(200), "a".repeat(201), "a".repeat(300), "a".repeat(301), "a".repeat(500),
  "a".repeat(501), "a".repeat(2000), "a".repeat(2001), "😀".repeat(200), "😀".repeat(201), "é".repeat(150),
  0, -0, 1, -1, 1.5, 1000, 1001, 2 ** 53 - 1, 2 ** 53, 1e308, 0.1, true, false, null, [], {}, ["x"], { a: 1 },
  "2027-01-12", "2027-02-29", "2028-02-29", "1900-02-29", "2000-02-29", "0000-02-29", "2027-13-01", "2027-00-10", "2027-1-1", " 2027-01-12",
  "2027-01-12T07:45:00Z", "2027-01-12T07:45:00+01:00", "2027-01-12T24:00:00Z", "2027-01-12T24:00:01Z", "2027-01-12T23:59:60Z",
  "2027-02-31T10:00:00Z", "2027-01-12T07:45:00.1234Z", "2027-01-12T07:45:00+24:00", "2027-01-12 07:45:00Z", "+002027-01-12T07:45:00Z",
  "https://example.test/a?b=1#c", "http://example.test", "HTTPS://EXAMPLE.TEST/", "https://user:pw@example.test", "https://[::1]/",
  "https://例え.jp/", "https://xn--r8jz45g.jp/", "https://1.2.3.4/", "https://1.2.3.4.5/", "https://0x7f.0.0.1/", "https://a b/",
  "https://example.test/a b", "javascript:alert(1)", "data:text/html,x", "file:///etc/passwd", "https:example.test", "https://example.test:65536/",
  "GBP", "gbp", "GBPX", "G8P", "€€€",
  "00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-00000000000A", "00000000-0000-4000-8000-0000000000", "not-a-uuid",
  "flight", "hotel", "train", "event", "other", "bus", "on_list", "not_on_list", "in_pantry",
];
const OWNERISH = ["owner", "Owner_Id", "user-id", "UID", "sub", "tenantId", "created_by", "account", "ownerRef"];

function mutate(value, next) {
  const clone = structuredClone(value);
  // Every container in the payload, with a path to it.
  const spots = [];
  const walk = (v, depth) => {
    if (v !== null && typeof v === "object") {
      spots.push(v);
      if (depth < 6) for (const k of Object.keys(v)) walk(v[k], depth + 1);
    }
  };
  walk(clone, 0);
  for (let n = 0, times = 1 + next(2); n < times; n++) {
    const spot = spots[next(spots.length)];
    const keys = Object.keys(spot);
    const op = next(10);
    if (Array.isArray(spot)) {
      if (op < 4 && keys.length > 0) spot[next(keys.length)] = ODD[next(ODD.length)];
      else if (op < 6 && keys.length > 0) spot.push(structuredClone(spot[next(keys.length)]));
      else if (op < 8 && keys.length > 0) spot.splice(next(keys.length), 1);
      else spot.push(ODD[next(ODD.length)]);
    } else {
      if (op < 5 && keys.length > 0) spot[keys[next(keys.length)]] = ODD[next(ODD.length)];
      else if (op < 7 && keys.length > 0) delete spot[keys[next(keys.length)]];
      else if (op < 8) spot[OWNERISH[next(OWNERISH.length)]] = ODD[next(ODD.length)];
      else if (op < 9) spot[["extra", "notes", "kind", "title", "place", "reference", "quantity", "servings", "source_url", "list_hint"][next(10)]] = ODD[next(ODD.length)];
      else if (keys.length > 0) { const k = keys[next(keys.length)]; spot[k] = structuredClone(spot[keys[next(keys.length)]]); }
    }
  }
  return clone;
}

test("risk 3: across thousands of mutated payloads, whatever the SQL check accepts, contract.ts accepts too", async () => {
  const f = await inboxDeviceFixture();
  try {
    let seed = 1218;
    const next = n => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed % n; };
    const seeds = [...vectors.actions.valid, ...itemActions.valid];
    let sqlAccepted = 0, tsAccepted = 0, checked = 0;
    for (let k = 0; k < 4000; k++) {
      const v = seeds[next(seeds.length)];
      const payload = mutate(v.payload, next);
      const ts = validateActionPayload(v.kind, structuredClone(payload));
      const sql = await f.payloadError(v.kind, payload);
      checked++;
      if (ts.ok) tsAccepted++;
      if (sql === null) {
        sqlAccepted++;
        assert.equal(ts.ok, true, `SQL accepts what contract.ts refuses (${ts.ok ? "" : ts.body.message}): ${v.kind} ${JSON.stringify(payload).slice(0, 600)}`);
      }
    }
    // Not vacuous: both answers are common.
    assert.ok(sqlAccepted >= 200 && checked - tsAccepted >= 500, `${checked} checked, ${sqlAccepted} accepted by SQL, ${tsAccepted} by contract.ts`);
  } finally { await f.db.close(); }
});
