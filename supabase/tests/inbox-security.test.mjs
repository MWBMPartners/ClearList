// Regression tests for the Smart Inbox slice security review (docs/universal-inbox/SECURITY_REVIEW_S1.md, batch S1-14):
//   S1-H1   reading a hostile web page's structured data is linear, and returns what the old regexes returned;
// No network, no model, no secret.
import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import test from "node:test";
import { extractJsonLdBlocks, extractStructured } from "../functions/_shared/safe-fetch/structured.ts";
import { decodeEntities } from "../functions/link-preview/parse.ts";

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
