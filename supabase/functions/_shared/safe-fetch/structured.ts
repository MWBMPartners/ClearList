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
/** The same pattern the iOS RecipeImportService uses to find JSON-LD scripts. */
const JSON_LD = /<script[^>]*type\s*=\s*["']application\/ld\+json["'][^>]*>([\s\S]*?)<\/script>/gi;

/** The trimmed text of every JSON-LD script on the page (at most 20, each at most 256 KiB), as iOS extracts them. */
export function extractJsonLdBlocks(html: string): string[] {
  const out: string[] = [];
  for (const m of html.slice(0, MAX_SCAN_CHARS).matchAll(JSON_LD)) {
    const text = m[1].trim();
    if (text && text.length <= MAX_JSON_LD_CHARS) out.push(text);
    if (out.length >= MAX_JSON_LD_BLOCKS) break;
  }
  return out;
}

function metaContent(html: string, key: string): string | null {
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
}

/** JSON-LD (parsed; blocks that aren't JSON are skipped) and the page's title and description. */
export function extractStructured(fullHtml: string): StructuredData {
  const html = fullHtml.slice(0, MAX_SCAN_CHARS);
  const jsonLd: unknown[] = [];
  for (const block of extractJsonLdBlocks(html)) {
    try { jsonLd.push(JSON.parse(block)); } catch { /* not JSON: skipped */ }
  }
  const meta: Record<string, string> = {};
  const title = metaContent(html, "og:title") ?? metaContent(html, "twitter:title")
    ?? (() => { const t = /<title[^>]*>([\s\S]{0,2000}?)<\/title>/i.exec(html)?.[1]; return t ? decodeEntities(t).replace(/\s+/g, " ").trim() || null : null; })();
  if (title) meta.title = title.slice(0, MAX_META_CHARS);
  const description = metaContent(html, "og:description") ?? metaContent(html, "description") ?? metaContent(html, "twitter:description");
  if (description) meta.description = description;
  const site = metaContent(html, "og:site_name");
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
