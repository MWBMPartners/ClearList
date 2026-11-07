/**
 * Favicon dimensions from the header alone, so a small file can't decode to tens of megabytes on a client (a 32 KiB
 * PNG can declare 30000 x 30000). Pure; reads only the bytes it is given, never past their end.
 */

/** The largest favicon side the apps are sent. */
export const MAX_ICON_SIDE = 256;

export interface IconSize { width: number; height: number }

const u16be = (b: Uint8Array, i: number) => (b[i] << 8) | b[i + 1];
const u16le = (b: Uint8Array, i: number) => b[i] | (b[i + 1] << 8);
const u24le = (b: Uint8Array, i: number) => b[i] | (b[i + 1] << 8) | (b[i + 2] << 16);
const u32le = (b: Uint8Array, i: number) => (b[i] | (b[i + 1] << 8) | (b[i + 2] << 16) | (b[i + 3] << 24)) >>> 0;
const tag = (b: Uint8Array, i: number, s: string) => [...s].every((c, j) => b[i + j] === c.charCodeAt(0));

function png(b: Uint8Array): IconSize | null {
  if (b.length < 24 || !tag(b, 12, "IHDR")) return null;
  const width = (u16be(b, 16) * 65536 + u16be(b, 18)), height = (u16be(b, 20) * 65536 + u16be(b, 22));
  return { width, height };
}

function gif(b: Uint8Array): IconSize | null {
  return b.length < 10 ? null : { width: u16le(b, 6), height: u16le(b, 8) };
}

/** Walks the marker segments to the first start-of-frame (any SOFn: baseline, progressive, lossless, arithmetic). */
function jpeg(b: Uint8Array): IconSize | null {
  let i = 2;
  while (i + 4 <= b.length) {
    if (b[i] !== 0xff) return null;
    while (b[i + 1] === 0xff && i + 2 < b.length) i++; // fill bytes
    const marker = b[i + 1];
    if (marker === 0xd8 || marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) { i += 2; continue; } // no length
    if (marker === 0xd9 || marker === 0xda) return null; // end of image / scan before any frame header
    const length = u16be(b, i + 2);
    if (length < 2) return null;
    const sof = marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc;
    if (sof) {
      if (i + 9 > b.length) return null;
      return { width: u16be(b, i + 7), height: u16be(b, i + 5) };
    }
    i += 2 + length;
  }
  return null;
}

function webp(b: Uint8Array): IconSize | null {
  if (b.length < 25) return null;
  if (tag(b, 12, "VP8 ")) {
    if (b.length < 30) return null;
    if (b[23] !== 0x9d || b[24] !== 0x01 || b[25] !== 0x2a) return null;
    return { width: u16le(b, 26) & 0x3fff, height: u16le(b, 28) & 0x3fff };
  }
  if (tag(b, 12, "VP8L")) {
    if (b[20] !== 0x2f) return null;
    const bits = u32le(b, 21);
    return { width: (bits & 0x3fff) + 1, height: ((bits >>> 14) & 0x3fff) + 1 };
  }
  if (tag(b, 12, "VP8X")) return b.length < 30 ? null : { width: u24le(b, 24) + 1, height: u24le(b, 27) + 1 };
  return null;
}

/** The largest directory entry; an entry holding a PNG is held to that PNG's own header too. */
function ico(b: Uint8Array): IconSize | null {
  const count = b.length >= 6 ? u16le(b, 4) : 0;
  if (count < 1 || 6 + count * 16 > b.length) return null;
  let width = 0, height = 0;
  for (let n = 0; n < count; n++) {
    const e = 6 + n * 16;
    let w = b[e] || 256, h = b[e + 1] || 256;
    const size = u32le(b, e + 8), offset = u32le(b, e + 12);
    if (offset + 8 <= b.length && size >= 8 && b[offset] === 0x89 && b[offset + 1] === 0x50) {
      const inner = png(b.subarray(offset, Math.min(b.length, offset + size)));
      if (!inner) return null;
      w = Math.max(w, inner.width); h = Math.max(h, inner.height);
    }
    width = Math.max(width, w); height = Math.max(height, h);
  }
  return { width, height };
}

/** The image's declared size, or null when its header can't be read. */
export function iconSize(bytes: Uint8Array, mimeType: string): IconSize | null {
  switch (mimeType) {
    case "image/png": return png(bytes);
    case "image/gif": return gif(bytes);
    case "image/jpeg": return jpeg(bytes);
    case "image/webp": return webp(bytes);
    case "image/x-icon": return ico(bytes);
    default: return null;
  }
}

/** True when the header is readable and neither side is 0 or over [MAX_ICON_SIDE]. */
export function iconFits(bytes: Uint8Array, mimeType: string): boolean {
  const size = iconSize(bytes, mimeType);
  return size !== null && size.width >= 1 && size.height >= 1 && size.width <= MAX_ICON_SIDE && size.height <= MAX_ICON_SIDE;
}
