/**
 * Link rules and the SSRF address guard for link-preview. Pure and string-based (no URL parsing in the decision),
 * so iOS `LinkURL`, Android `LinkUrl` and this file give one answer (docs/plans/designs/M1-links.md §2, §3.3).
 */

/** Set S: Unicode White_Space, C0/C1 controls and the zero-width characters. */
function inS(cp: number): boolean {
  return (cp >= 0x09 && cp <= 0x0d) || cp === 0x20 || cp === 0x85 || cp === 0xa0 || cp === 0x1680 ||
    (cp >= 0x2000 && cp <= 0x200a) || cp === 0x2028 || cp === 0x2029 || cp === 0x202f || cp === 0x205f || cp === 0x3000 ||
    cp <= 0x1f || (cp >= 0x7f && cp <= 0x9f) ||
    cp === 0x200b || cp === 0x200c || cp === 0x200d || cp === 0x2060 || cp === 0xfeff;
}

const MAX_LINK_SCALARS = 2048;
const BLOCKED_SUFFIXES = [".localhost", ".local", ".internal", ".arpa", ".invalid"];
const SCHEME_PREFIX = /^[A-Za-z][A-Za-z0-9+.-]*:/;
const URL_SHAPE = /^([A-Za-z][A-Za-z0-9+.-]*):\/\/([^/?#]*)([\s\S]*)$/;
const LABEL = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$/;

/** The canonical https link for [raw], or null when it breaks a rule. */
export function normalizeLink(raw: string, allowSchemeless: boolean): string | null {
  const cps = Array.from(raw, ch => ch.codePointAt(0)!);
  let start = 0;
  let end = cps.length;
  while (start < end && inS(cps[start])) start++;
  while (end > start && inS(cps[end - 1])) end--;
  const kept = cps.slice(start, end);
  if (kept.some(inS) || kept.includes(0x5c)) return null;
  if (kept.some(cp => cp >= 0xd800 && cp <= 0xdfff)) return null; // a lone surrogate (Android refuses it too)
  let text = String.fromCodePoint(...kept);
  if (!SCHEME_PREFIX.test(text)) {
    if (!allowSchemeless) return null;
    text = "https://" + text;
  }
  const m = URL_SHAPE.exec(text);
  if (!m || m[1].toLowerCase() !== "https") return null;
  const authority = m[2];
  if (authority.includes("@") || authority.startsWith("[")) return null;
  let host = authority;
  const colon = authority.lastIndexOf(":");
  if (colon >= 0) {
    const port = authority.slice(colon + 1);
    host = authority.slice(0, colon);
    if (port !== "" && (!/^[0-9]+$/.test(port) || Number(port) !== 443)) return null;
  }
  // ASCII first: lowercasing U+212A (Kelvin sign) would fold it to "k".
  for (let i = 0; i < host.length; i++) if (host.charCodeAt(i) > 127) return null;
  host = host.toLowerCase();
  if (host.endsWith(".")) host = host.slice(0, -1);
  if (host.length === 0 || host.length > 253) return null;
  const labels = host.split(".");
  if (labels.length < 2) return null;
  for (const label of labels) if (label.length < 1 || label.length > 63 || !LABEL.test(label)) return null;
  // WHATWG "ends in a number": an all-digit or 0x-hex last label is read as an IPv4 part by browsers.
  const last = labels[labels.length - 1];
  if (!/[a-z]/.test(last) || /^0x[0-9a-f]*$/.test(last)) return null;
  if (host === "localhost" || BLOCKED_SUFFIXES.some(s => host.endsWith(s))) return null;
  let rest = m[3];
  if (!rest.startsWith("/")) rest = "/" + rest;
  const result = "https://" + host + rest;
  return Array.from(result).length <= MAX_LINK_SCALARS ? result : null;
}

/** The link's host without a leading `www.` (kept when nothing with a dot would remain). */
export function displayHost(link: string): string | null {
  const m = /^https:\/\/([^/?#]*)/i.exec(link);
  if (!m) return null;
  let host = m[1].toLowerCase();
  const colon = host.lastIndexOf(":");
  if (colon >= 0) host = host.slice(0, colon);
  if (host.length === 0) return null;
  if (host.startsWith("www.") && host.slice(4).includes(".")) host = host.slice(4);
  return host;
}

function hexGroup(group: string): number | null {
  return /^[0-9a-fA-F]{1,4}$/.test(group) ? parseInt(group, 16) : null;
}

/** Strict dotted IPv4, or RFC 4291 IPv6 (an IPv4 tail allowed, a zone after "%" ignored). Null when unreadable. */
export function parseIP(text: string): Uint8Array | null {
  if (!text.includes(":")) return parseV4(text);
  let host = text.split("%")[0];
  const tail = host.slice(host.lastIndexOf(":") + 1);
  if (tail.includes(".")) {
    const v4 = parseV4(tail);
    if (!v4) return null;
    host = host.slice(0, host.length - tail.length) + ((v4[0] << 8) | v4[1]).toString(16) + ":" + ((v4[2] << 8) | v4[3]).toString(16);
  }
  const halves = host.split("::");
  if (halves.length > 2) return null;
  const groups = (half: string): number[] | null => {
    if (half === "") return [];
    const out: number[] = [];
    for (const g of half.split(":")) {
      const v = hexGroup(g);
      if (v === null) return null;
      out.push(v);
    }
    return out;
  };
  const head = groups(halves[0]);
  if (!head) return null;
  let all: number[];
  if (halves.length === 2) {
    const rest = groups(halves[1]);
    if (!rest || head.length + rest.length > 7) return null;
    all = [...head, ...new Array(8 - head.length - rest.length).fill(0), ...rest];
  } else {
    if (head.length !== 8) return null;
    all = head;
  }
  const bytes = new Uint8Array(16);
  all.forEach((g, i) => { bytes[2 * i] = g >> 8; bytes[2 * i + 1] = g & 0xff; });
  return bytes;
}

function parseV4(text: string): Uint8Array | null {
  const parts = text.split(".");
  if (parts.length !== 4) return null;
  const out = new Uint8Array(4);
  for (let i = 0; i < 4; i++) {
    const p = parts[i];
    if (!/^(0|[1-9][0-9]{0,2})$/.test(p)) return null;
    const v = Number(p);
    if (v > 255) return null;
    out[i] = v;
  }
  return out;
}

function publicV4(a: number, b: number, c: number): boolean {
  if (a === 0 || a === 10 || a === 127) return false;
  if (a === 100 && b >= 64 && b <= 127) return false;
  if (a === 169 && b === 254) return false;
  if (a === 172 && b >= 16 && b <= 31) return false;
  if (a === 192 && b === 0 && (c === 0 || c === 2)) return false;
  if (a === 192 && b === 168) return false;
  if (a === 198 && (b === 18 || b === 19)) return false;
  if (a === 198 && b === 51 && c === 100) return false;
  if (a === 203 && b === 0 && c === 113) return false;
  return a < 224;
}

/** Port of Android `PublicAddress.isPublic`: public unicast only. 4 or 16 bytes; null or anything else is refused. */
export function isPublicAddress(bytes: Uint8Array | null): boolean {
  if (!bytes) return false;
  if (bytes.length === 4) return publicV4(bytes[0], bytes[1], bytes[2]);
  if (bytes.length !== 16) return false;
  const v4At = (i: number) => publicV4(bytes[i], bytes[i + 1], bytes[i + 2]);
  const firstTenZero = bytes.subarray(0, 10).every(b => b === 0);
  if (firstTenZero && bytes[10] === 0 && bytes[11] === 0) return v4At(12);
  if (firstTenZero && bytes[10] === 0xff && bytes[11] === 0xff) return v4At(12);
  if (bytes[0] === 0x00 && bytes[1] === 0x64 && bytes[2] === 0xff && bytes[3] === 0x9b && bytes.subarray(4, 12).every(b => b === 0)) {
    return v4At(12);
  }
  if ((bytes[0] & 0xe0) !== 0x20) return false;
  if (bytes[0] === 0x20 && bytes[1] === 0x02) return v4At(2);
  if (bytes[0] === 0x20 && bytes[1] === 0x01 && (bytes[2] & 0xfe) === 0) return false;
  if (bytes[0] === 0x20 && bytes[1] === 0x01 && bytes[2] === 0x0d && bytes[3] === 0xb8) return false;
  if (bytes[0] === 0x3f && bytes[1] === 0xff && (bytes[2] & 0xf0) === 0) return false;
  return true;
}
