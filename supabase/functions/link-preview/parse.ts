/** Reads a page's title, picture, price and icon candidates (docs/plans/designs/M1-links.md §3.4). Pure. */

import { normalizeLink } from "./address.ts";

export interface Price { amountMinor: number; currency: string }
export interface PagePreview { title?: string; imageURL?: string; price?: Price; iconCandidates: string[] }

/** Only this much of the decoded page is ever scanned (head and JSON-LD alike): hostile HTML can't cost more than this. */
const MAX_SCAN_CHARS = 512 * 1024;
const MAX_JSON_LD_BLOCKS = 20;
/** One JSON-LD script longer than this is skipped. */
const MAX_JSON_LD_BYTES = 256 * 1024;
/** A tag longer than this is skipped, not parsed. */
const MAX_TAG_CHARS = 8 * 1024;
const MAX_TITLE_SOURCE_CHARS = 16 * 1024;
/** A price string longer than this is not a price. */
const MAX_PRICE_CHARS = 64;
const MAX_NESTING = 8;
const MAX_TITLE_CODE_POINTS = 200;
const MAX_MINOR = 9_999_999_999n;

const NAMED: Record<string, string> = {
  amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ", ndash: "–", mdash: "—", hellip: "…",
  lsquo: "‘", rsquo: "’", ldquo: "“", rdquo: "”", pound: "£", euro: "€", copy: "©",
  reg: "®", trade: "™", middot: "·", times: "×",
};

export function decodeEntities(text: string): string {
  return text.replace(/&(#[xX][0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);/g, (whole, body: string) => {
    if (body[0] === "#") {
      const cp = body[1] === "x" || body[1] === "X" ? parseInt(body.slice(2), 16) : parseInt(body.slice(1), 10);
      if (!Number.isFinite(cp) || cp < 1 || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) return whole;
      return String.fromCodePoint(cp);
    }
    return Object.hasOwn(NAMED, body) ? NAMED[body] : whole;
  });
}

const clean = (text: string): string => decodeEntities(text).replace(/\s+/g, " ").trim();

// ── Money ────────────────────────────────────────────────────────────────
const NO_MINOR_UNIT = new Set("XAG XAU XBA XBB XBC XBD XDR XPD XPT XSU XTS XUA XXX".split(" "));
const EXPONENTS: Record<string, number> = {};
for (const c of "BIF CLP DJF GNF ISK JPY KMF KRW PYG RWF UGX UYI VND VUV XAF XOF XPF".split(" ")) EXPONENTS[c] = 0;
for (const c of "BHD IQD JOD KWD LYD OMR TND".split(" ")) EXPONENTS[c] = 3;
for (const c of "CLF UYW".split(" ")) EXPONENTS[c] = 4;

/** ISO 4217 minor-unit exponent (not CLDR's digits). */
export function exponent(currency: string): number {
  return Object.hasOwn(EXPONENTS, currency) ? EXPONENTS[currency] : 2;
}

let supported: Set<string> | null = null;
function knownCurrency(code: string): boolean {
  supported ??= new Set((Intl as unknown as { supportedValuesOf(key: string): string[] }).supportedValuesOf("currency"));
  return supported.has(code);
}

/** Decimal digits "int.frac" for a price string, or null. */
function decimalText(value: string): string | null {
  let s = value.replace(/\s+/g, "").replace(/^[^0-9]+/, "").replace(/[^0-9]+$/, "");
  if (!/^[0-9.,]+$/.test(s)) return null;
  if (/^[0-9]+$/.test(s) || /^[0-9]+\.[0-9]+$/.test(s)) return s;
  if (/^[0-9]{1,3}(,[0-9]{3})+(\.[0-9]+)?$/.test(s)) return s.replace(/,/g, "");
  if (/^[0-9]+,[0-9]{1,2}$/.test(s)) return s.replace(",", ".");
  if (/^[0-9]{1,3}(\.[0-9]{3})+,[0-9]{1,2}$/.test(s)) return s.replace(/\./g, "").replace(",", ".");
  if (/^[0-9]{1,3}(\.[0-9]{3}){2,}$/.test(s)) return s.replace(/\./g, "");
  return null;
}

export function minorUnits(value: unknown, currency: unknown): Price | null {
  if (typeof currency !== "string") return null;
  const code = currency.trim().toUpperCase();
  if (!/^[A-Z]{3}$/.test(code) || NO_MINOR_UNIT.has(code) || !knownCurrency(code)) return null;
  let text: string | null;
  if (typeof value === "number") {
    if (!Number.isFinite(value) || value < 0) return null;
    const s = String(value);
    if (s.includes("e")) return null;
    text = s;
  } else if (typeof value === "string") {
    const trimmed = value.trim();
    if (trimmed.length > MAX_PRICE_CHARS) return null;
    text = decimalText(trimmed);
  } else {
    return null;
  }
  if (text === null) return null;
  const [whole, fraction = ""] = text.split(".");
  const e = exponent(code);
  let amount = BigInt(whole + fraction.slice(0, e).padEnd(e, "0"));
  if (fraction.length > e && fraction[e] >= "5") amount += 1n;
  if (amount < 1n || amount > MAX_MINOR) return null;
  return { amountMinor: Number(amount), currency: code };
}

// ── Tags ─────────────────────────────────────────────────────────────────
// Everything here is linear in the text: tags are found with indexOf (never a backtracking regex over the page), the
// next ">" and quote positions are cached because queries only move forward, and a tag that doesn't close ends the scan.
const WS = /\s/;
const isNameStart = (c: number) => (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || c === 95 || c === 58;
const isNameChar = (c: number) => isNameStart(c) || (c >= 48 && c <= 57) || c === 45 || c === 46;
/** After "<meta": a letter, digit, "-", "_" or ":" means a longer name such as <metadata>. */
const continuesTagName = (c: number) => !Number.isNaN(c) && isNameChar(c) && c !== 46;

const asciiLower = (s: string) => s.replace(/[A-Z]+/g, m => m.toLowerCase());

class Scan {
  readonly text: string;
  readonly lower: string;
  private gtAt = -2;
  private gtFrom = 0;
  constructor(text: string) { this.text = text; this.lower = asciiLower(text); }
  /** The first ">" at or after [from] (-1 when none). Cached, so a pass over the text is linear; a query before the last one restarts. */
  gt(from: number): number {
    if (from < this.gtFrom) this.gtAt = -2;
    this.gtFrom = from;
    if (this.gtAt === -2 || (this.gtAt >= 0 && this.gtAt < from)) this.gtAt = this.lower.indexOf(">", from);
    return this.gtAt;
  }
  /** The end (exclusive) of a `</name ws* >` at or after [from], with its start; null when there is none. */
  close(name: string, from: number): { start: number; end: number } | null {
    const needle = "</" + name;
    let j = from;
    while ((j = this.lower.indexOf(needle, j)) >= 0) {
      const gt = this.gt(j);
      if (gt < 0) return null;
      if (gt - j <= 64 && /^\s*$/.test(this.lower.slice(j + needle.length, gt))) return { start: j, end: gt + 1 };
      j += needle.length;
    }
    return null;
  }
}

/** Open tags `<name ...>` of at most MAX_TAG_CHARS; stops at the first one that never closes. */
function* openTags(scan: Scan, name: string): Generator<{ start: number; end: number }> {
  const needle = "<" + name;
  let i = 0;
  while ((i = scan.lower.indexOf(needle, i)) >= 0) {
    if (continuesTagName(scan.lower.charCodeAt(i + needle.length))) { i += needle.length; continue; }
    const gt = scan.gt(i);
    if (gt < 0) return;
    if (gt - i >= MAX_TAG_CHARS) { i += needle.length; continue; }
    yield { start: i, end: gt + 1 };
    i = gt + 1;
  }
}

function attributes(tag: string): Map<string, string> {
  const out = new Map<string, string>();
  const n = tag.length;
  let dqAt = -2;
  let sqAt = -2;
  const nextQuote = (q: string, from: number): number => {
    if (q === '"') {
      if (dqAt === -2 || (dqAt >= 0 && dqAt < from)) dqAt = tag.indexOf('"', from);
      return dqAt;
    }
    if (sqAt === -2 || (sqAt >= 0 && sqAt < from)) sqAt = tag.indexOf("'", from);
    return sqAt;
  };
  let i = 0;
  while (i < n) {
    if (!isNameStart(tag.charCodeAt(i))) { i++; continue; }
    let j = i + 1;
    while (j < n && isNameChar(tag.charCodeAt(j))) j++;
    const name = tag.slice(i, j).toLowerCase();
    let k = j;
    while (k < n && WS.test(tag[k])) k++;
    if (tag[k] !== "=") { i = j; continue; }
    k++;
    while (k < n && WS.test(tag[k])) k++;
    const q = tag[k];
    let value: string;
    if (q === '"' || q === "'") {
      const close = nextQuote(q, k + 1);
      if (close < 0) { i = k + 1; continue; }
      value = tag.slice(k + 1, close);
      i = close + 1;
    } else {
      let e = k;
      while (e < n && !/[\s"'=<>`]/.test(tag[e])) e++;
      if (e === k) { i = k + 1; continue; }
      value = tag.slice(k, e);
      i = e;
    }
    if (!out.has(name)) out.set(name, decodeEntities(value));
  }
  return out;
}

function resolveURL(value: unknown, base: string): string | null {
  if (typeof value !== "string" || value.trim() === "") return null;
  try { return normalizeLink(new URL(value.trim(), base).href, false); } catch { return null; }
}

function cutTitle(text: string): string {
  const cps = Array.from(text);
  if (cps.length <= MAX_TITLE_CODE_POINTS) return text;
  let out = "";
  let count = 0;
  for (const { segment } of new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(text)) {
    const n = Array.from(segment).length;
    if (count + n > MAX_TITLE_CODE_POINTS) break;
    out += segment;
    count += n;
  }
  return out;
}

function stripSiteName(title: string, site: string | undefined): string {
  if (!site) return title;
  const lower = title.toLowerCase();
  const s = site.toLowerCase();
  for (const sep of [" | ", " - ", " – ", " — ", " · ", " :: "]) {
    if (lower.endsWith(sep + s) && title.length > sep.length + site.length) {
      const stripped = title.slice(0, title.length - sep.length - site.length).trim();
      if (stripped) return stripped;
    }
  }
  return title;
}

// ── JSON-LD ──────────────────────────────────────────────────────────────
type Json = Record<string, unknown>;
const isObject = (v: unknown): v is Json => v !== null && typeof v === "object" && !Array.isArray(v);

function typeNames(node: Json): string[] {
  const raw = node["@type"];
  const list = Array.isArray(raw) ? raw : [raw];
  return list.filter((t): t is string => typeof t === "string").map(t => t.slice(Math.max(t.lastIndexOf("/"), t.lastIndexOf(":")) + 1));
}

function jsonLdNodes(scan: Scan): Json[] {
  const nodes: Json[] = [];
  const add = (value: unknown, depth: number, nesting: number) => {
    if (nesting > MAX_NESTING) return;
    if (Array.isArray(value)) { for (const v of value) add(v, depth, nesting + 1); return; }
    if (!isObject(value)) return;
    nodes.push(value);
    if (depth >= 3) return;
    add(value["@graph"], depth + 1, nesting + 1);
    add(value["mainEntity"], depth + 1, nesting + 1);
  };
  const { lower, text } = scan;
  const needle = "<script";
  let blocks = 0;
  let i = 0;
  while ((i = lower.indexOf(needle, i)) >= 0) {
    if (continuesTagName(lower.charCodeAt(i + needle.length))) { i += needle.length; continue; }
    const gt = scan.gt(i);
    if (gt < 0) break;
    if (gt - i >= MAX_TAG_CHARS) { i += needle.length; continue; }
    const closing = scan.close("script", gt + 1);
    if (!closing) break; // an unclosed script ends the scan
    const type = attributes(text.slice(i, gt + 1)).get("type")?.trim().toLowerCase() ?? "";
    const bodyStart = gt + 1;
    i = closing.end;
    if (!type.startsWith("application/ld+json")) continue;
    if (++blocks > MAX_JSON_LD_BLOCKS) break;
    if (closing.start - bodyStart > MAX_JSON_LD_BYTES) continue;
    const body = text.slice(bodyStart, closing.start).replace(/<!--|-->/g, "").replace(/<!\[CDATA\[|\]\]>/g, "");
    try { add(JSON.parse(body), 0, 0); } catch { /* not JSON */ }
  }
  return nodes;
}

function asString(v: unknown): string | undefined {
  return typeof v === "string" ? v : undefined;
}

function ldImages(value: unknown, nesting = 0): string[] {
  if (nesting > MAX_NESTING) return [];
  if (typeof value === "string") return [value];
  if (Array.isArray(value)) return value.flatMap(v => ldImages(v, nesting + 1));
  if (isObject(value)) return [value.url, value.contentUrl].filter((u): u is string => typeof u === "string");
  return [];
}

function offerPrice(offer: unknown, depth = 0): Price | null {
  if (depth > 3 + MAX_NESTING) return null;
  if (Array.isArray(offer)) {
    for (const o of offer) { const p = offerPrice(o, depth + 1); if (p) return p; }
    return null;
  }
  if (!isObject(offer) || depth > 3) return null;
  const direct = minorUnits(offer.lowPrice ?? offer.price, offer.priceCurrency);
  if (direct) return direct;
  if (offer.lowPrice !== undefined) {
    const viaPrice = minorUnits(offer.price, offer.priceCurrency);
    if (viaPrice) return viaPrice;
  }
  const specs = Array.isArray(offer.priceSpecification) ? offer.priceSpecification : [offer.priceSpecification];
  for (const spec of specs) {
    if (isObject(spec)) {
      const p = minorUnits(spec.price, spec.priceCurrency ?? offer.priceCurrency);
      if (p) return p;
    }
  }
  return offerPrice(offer.offers, depth + 1);
}

// ── Page ─────────────────────────────────────────────────────────────────
export function parsePreview(fullHtml: string, pageURL: string): PagePreview {
  const html = fullHtml.length > MAX_SCAN_CHARS ? fullHtml.slice(0, MAX_SCAN_CHARS) : fullHtml;
  const headEnd = html.search(/<\/head\s*>/i);
  const headScan = new Scan(headEnd >= 0 ? html.slice(0, headEnd) : html);
  const head = headScan.text;

  const meta = new Map<string, string>();
  for (const tag of openTags(headScan, "meta")) {
    const attrs = attributes(head.slice(tag.start, tag.end));
    const key = (attrs.get("property") ?? attrs.get("name") ?? attrs.get("itemprop"))?.trim().toLowerCase();
    const content = clean(attrs.get("content") ?? "");
    if (key && content && !meta.has(key)) meta.set(key, content);
  }

  const nodes = jsonLdNodes(headEnd >= 0 ? new Scan(html) : headScan);
  const product = nodes.find(n => typeNames(n).includes("Product"));

  // Title
  let titleText: string | undefined;
  for (const tag of openTags(headScan, "title")) {
    const closing = headScan.close("title", tag.end);
    if (closing) titleText = clean(head.slice(tag.end, Math.min(closing.start, tag.end + MAX_TITLE_SOURCE_CHARS)));
    break;
  }
  const titles = [meta.get("og:title"), meta.get("twitter:title"), asString(product?.name) && clean(product!.name as string),
    titleText];
  let title: string | undefined;
  for (const t of titles) {
    if (!t) continue;
    const cut = cutTitle(stripSiteName(t, meta.get("og:site_name")));
    if (cut) { title = cut; break; }
  }

  // Image
  const images: unknown[] = [meta.get("og:image:secure_url"), meta.get("og:image"), meta.get("og:image:url"),
    meta.get("twitter:image"), meta.get("twitter:image:src"), ...ldImages(product?.image)];
  let imageURL: string | undefined;
  for (const candidate of images) {
    const resolved = resolveURL(candidate, pageURL);
    if (resolved) { imageURL = resolved; break; }
  }

  // Price
  let price: Price | null = product ? offerPrice(product.offers) : null;
  if (!price) {
    for (const n of nodes) {
      const names = typeNames(n);
      if (names.includes("Offer") || names.includes("AggregateOffer")) {
        price = offerPrice(n);
        if (price) break;
      }
    }
  }
  price ??= minorUnits(meta.get("og:price:amount"), meta.get("og:price:currency"));
  price ??= minorUnits(meta.get("product:price:amount"), meta.get("product:price:currency"));
  price ??= minorUnits(meta.get("price"), meta.get("pricecurrency"));

  // Icons
  const iconLinks: { href: string; size: number }[] = [];
  const touch: string[] = [];
  for (const tag of openTags(headScan, "link")) {
    const attrs = attributes(head.slice(tag.start, tag.end));
    const href = attrs.get("href");
    if (!href) continue;
    const rel = (attrs.get("rel") ?? "").toLowerCase().split(/\s+/);
    const svg = (attrs.get("type") ?? "").toLowerCase().includes("svg") || /\.svg$/i.test(href.split(/[?#]/)[0]);
    if (svg) continue;
    if (rel.includes("icon")) {
      const sizes = (attrs.get("sizes") ?? "").toLowerCase().split(/\s+/).map(s => /^(\d+)x(\d+)$/.exec(s))
        .filter((s): s is RegExpExecArray => s !== null).map(s => Math.max(Number(s[1]), Number(s[2])));
      iconLinks.push({ href, size: Math.max(0, ...sizes.filter(s => s <= 96)) });
    } else if (rel.includes("apple-touch-icon") || rel.includes("apple-touch-icon-precomposed")) {
      touch.push(href);
    }
  }
  const best = iconLinks.reduce<{ href: string; size: number } | undefined>(
    (acc, l) => (l.size > 0 && (!acc || l.size > acc.size) ? l : acc), undefined) ?? iconLinks[0];
  const iconCandidates: string[] = [];
  for (const raw of [best?.href, touch[0], "/favicon.ico"]) {
    const resolved = resolveURL(raw, pageURL);
    if (resolved && !iconCandidates.includes(resolved)) iconCandidates.push(resolved);
  }

  const out: PagePreview = { iconCandidates };
  if (title) out.title = title;
  if (imageURL) out.imageURL = imageURL;
  if (price) out.price = price;
  return out;
}
