// Structured data from a fetched web page for the Smart Inbox (docs/universal-inbox/PLAN.md §7): JSON-LD blocks and the
// page's title and description, read without a model. The fetch is the shared SSRF-safe fetcher (./fetch.ts) and plain:
// no cookies, no login, no paywall workaround. When the page can't be read the caller keeps the URL (ACCEPTANCE §2.12).
// Pure over the [Net] boundary; no logs.

import type { StructuredData } from "../inbox/adapter.ts";
import { decodeEntities } from "../../link-preview/parse.ts";
import { type FetchOptions, type Net, safeFetch } from "./fetch.ts";

/** Only this much of the decoded page is scanned. */
const MAX_SCAN_CHARS = 1024 * 1024;
const MAX_JSON_LD_BLOCKS = 20;
const MAX_JSON_LD_CHARS = 256 * 1024;
const MAX_META_CHARS = 1000;
const MAX_META_TAG_CHARS = 4096;
const MAX_TITLE_CHARS = 2000;

// Every scan below is linear in the page (docs/universal-inbox/SECURITY_REVIEW_S1.md, S1-H1). The page is hostile input,
// and a backtracking regex over all of it (`<meta\b[^>]*>` on "<meta<meta<meta…" with no ">") costs the square of its
// size: seconds of blocked CPU per 100 KiB, which stalls the worker pass and every other user's job claimed with it. So
// tags are found with indexOf, a tag that never closes ends the scan, and the only regexes left run on one tag at a time.
// Each scan returns exactly what the regex it replaces returned (supabase/tests/inbox-security.test.mjs compares them):
//   JSON-LD  /<script[^>]*type\s*=\s*["']application\/ld\+json["'][^>]*>([\s\S]*?)<\/script>/gi  (the iOS pattern)
//   meta     /<meta\b[^>]*>/gi
//   title    /<title[^>]*>([\s\S]{0,2000}?)<\/title>/i

/** Lower-cases ASCII letters only, so every index into the result is an index into the input (`toLowerCase` can change a
 *  string's length) and the folding is the one a non-Unicode /i regex applies to these ASCII patterns. */
const asciiLower = (s: string) => s.replace(/[A-Z]+/g, (m) => m.toLowerCase());
const JSON_LD_TYPE = /type\s*=\s*["']application\/ld\+json["']/i;
const isWordChar = (c: number) => (c >= 48 && c <= 57) || (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || c === 95;

type Page = { text: string; lower: string };
const pageOf = (html: string): Page => { const text = html.slice(0, MAX_SCAN_CHARS); return { text, lower: asciiLower(text) }; };

function jsonLdBlocks(page: Page): string[] {
  const { text, lower } = page;
  const out: string[] = [];
  let i = 0;
  while ((i = lower.indexOf("<script", i)) >= 0) {
    // The tag runs to the first ">". With none, no later "<script" can close either.
    const gt = lower.indexOf(">", i + 7);
    if (gt < 0) break;
    // Not JSON-LD: nor is any "<script" inside this same tag (its text is part of this one's), so the whole tag is skipped.
    if (!JSON_LD_TYPE.test(text.slice(i + 7, gt))) { i = gt + 1; continue; }
    // No closing tag: none follows any later "<script" either.
    const close = lower.indexOf("</script>", gt + 1);
    if (close < 0) break;
    const body = text.slice(gt + 1, close).trim();
    if (body && body.length <= MAX_JSON_LD_CHARS) out.push(body);
    if (out.length >= MAX_JSON_LD_BLOCKS) break;
    i = close + 9;
  }
  return out;
}

/** The trimmed text of every JSON-LD script on the page (at most 20, each at most 256 KiB), as iOS extracts them. */
export function extractJsonLdBlocks(html: string): string[] {
  return jsonLdBlocks(pageOf(html));
}

/** Every `<meta …>` tag, in order: "<meta" not followed by a word character, up to the first ">". */
function metaTags(page: Page): string[] {
  const { text, lower } = page;
  const out: string[] = [];
  let i = 0;
  while ((i = lower.indexOf("<meta", i)) >= 0) {
    if (isWordChar(lower.charCodeAt(i + 5))) { i += 1; continue; }
    const gt = lower.indexOf(">", i + 5);
    if (gt < 0) break;
    out.push(text.slice(i, gt + 1));
    i = gt + 1;
  }
  return out;
}

function metaContent(tags: readonly string[], key: string): string | null {
  for (const tag of tags) {
    if (tag.length > MAX_META_TAG_CHARS) continue;
    const name = /\b(?:property|name)\s*=\s*["']([^"']+)["']/i.exec(tag)?.[1]?.toLowerCase();
    if (name !== key) continue;
    const content = /\bcontent\s*=\s*"([^"]*)"|\bcontent\s*=\s*'([^']*)'/i.exec(tag);
    const value = decodeEntities(content?.[1] ?? content?.[2] ?? "").replace(/\s+/g, " ").trim();
    if (value) return value.slice(0, MAX_META_CHARS);
  }
  return null;
}

/** The text of the first `<title …>` whose `</title>` follows within 2,000 characters. The first ">" and the first
 *  "</title>" are cached, because each "<title" tried starts after the one before. */
function titleText(page: Page): string | null {
  const { text, lower } = page;
  let gt = -2;
  let close = -2;
  let i = 0;
  while ((i = lower.indexOf("<title", i)) >= 0) {
    if (gt === -2 || (gt >= 0 && gt < i + 6)) gt = lower.indexOf(">", i + 6);
    if (gt < 0) return null;
    if (close === -2 || (close >= 0 && close < gt + 1)) close = lower.indexOf("</title>", gt + 1);
    if (close < 0) return null;
    if (close - (gt + 1) <= MAX_TITLE_CHARS) return text.slice(gt + 1, close);
    i += 1;
  }
  return null;
}

/** JSON-LD (parsed; blocks that aren't JSON are skipped) and the page's title and description. */
export function extractStructured(fullHtml: string): StructuredData {
  const page = pageOf(fullHtml);
  const jsonLd: unknown[] = [];
  for (const block of jsonLdBlocks(page)) {
    try { jsonLd.push(JSON.parse(block)); } catch { /* not JSON: skipped */ }
  }
  const tags = metaTags(page);
  const meta: Record<string, string> = {};
  const title = metaContent(tags, "og:title") ?? metaContent(tags, "twitter:title")
    ?? (() => { const t = titleText(page); return t ? decodeEntities(t).replace(/\s+/g, " ").trim() || null : null; })();
  if (title) meta.title = title.slice(0, MAX_META_CHARS);
  const description = metaContent(tags, "og:description") ?? metaContent(tags, "description") ?? metaContent(tags, "twitter:description");
  if (description) meta.description = description;
  const site = metaContent(tags, "og:site_name");
  if (site) meta.site_name = site;
  return { jsonLd, meta };
}

export type PageResult = { ok: true; finalUrl: string; structured: StructuredData } | { ok: false; reason: "unavailable" };

/**
 * Fetches a shared link through the SSRF-safe fetcher and reads its structured data. Any failure (blocked address,
 * timeout, not HTML, too large, an error status such as a login or paywall wall) is "unavailable": the import keeps
 * the URL and nothing is guessed. It never sends credentials and never follows a paywall or login.
 */
export async function fetchStructuredPage(net: Net, url: string, options: Partial<FetchOptions> = {}): Promise<PageResult> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 8000);
  try {
    const result = await safeFetch(net, url, {
      kind: "html", language: "en", maxBytes: 5 * 1024 * 1024, maxRedirects: 3, signal: controller.signal, ...options,
    });
    const html = new TextDecoder("utf-8").decode(result.body);
    return { ok: true, finalUrl: result.finalURL, structured: extractStructured(html) };
  } catch {
    return { ok: false, reason: "unavailable" };
  } finally {
    clearTimeout(timer);
  }
}
