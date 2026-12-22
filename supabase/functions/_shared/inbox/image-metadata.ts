/** What a picture says beside the picture itself (where it was taken, by whom, on what), blanked before the file is stored, so
 *  neither the stored original nor anything made from it holds a location. The apps do the same before they send; a capture
 *  sent with a key goes through neither.
 *
 *  Nothing is encoded again and no byte moves: what goes is overwritten where it stands, and the file keeps its size. What a
 *  viewer needs to draw the picture stays, its orientation included. What isn't known to be needed goes. It never throws: a
 *  broken file has what can be found blanked, and stays as readable as it was. Pure, apart from [bytes]. */

import { Buffer } from "node:buffer";

type Range = [from: number, to: number];

export function blankImageMetadata(bytes: Uint8Array, mime: string): void {
  const b = Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const walk = mime === "image/jpeg" ? jpeg : mime === "image/png" ? png : mime === "image/heic" || mime === "image/heif" ? heif : null;
  if (!walk) return;
  // Each reader checks what it reads against the file; a miss there must cost a broken picture its metadata, not the capture.
  for (const step of [walk, sweep]) { try { step(b); } catch { /* what was found before it is gone */ } }
}

const blank = (b: Buffer, from: number, to = b.length) => { if (from < Math.min(to, b.length)) b.fill(0, from, Math.min(to, b.length)); };
const latin = (b: Buffer, at: number, length: number) => b.toString("latin1", at, Math.min(b.length, at + length));

// ---------------------------------------------------------------- TIFF, the form of Exif

const ORIENTATION = 0x0112;
/** Tags that point at another directory: Exif, GPS, interoperability, sub-images. */
const DIRECTORIES = new Set([0x8769, 0x8825, 0xa005, 0x014a]);
const TYPE_BYTES = [0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4];

/** Blanks the TIFF at [at], all but its orientation: all of it up to [end], or, where that isn't known, all its directories
 *  reach. False when it isn't one. */
function blankTiff(b: Buffer, at: number, end?: number): boolean {
  const last = end ?? b.length, order = latin(b, at, 2);
  if (at + 8 > last || (order !== "II" && order !== "MM")) return false;
  const little = order === "II";
  const u16 = (i: number) => i + 2 > last ? 0 : little ? b.readUInt16LE(i) : b.readUInt16BE(i);
  const u32 = (i: number) => i + 4 > last ? 0 : little ? b.readUInt32LE(i) : b.readUInt32BE(i);
  if (u16(at + 2) !== 42) return false;
  const found: Range[] = end === undefined ? [] : [[at + 8, end]];
  const first = at + u32(at + 4), seen = new Set<number>(), next = [first];
  let orientation = 0;
  for (let ifd = next.pop(); ifd !== undefined && seen.size < 64; ifd = next.pop()) {
    const count = u16(ifd), to = ifd + 2 + count * 12;
    if (seen.has(ifd) || ifd < at + 8 || count === 0 || to > last) continue;
    seen.add(ifd);
    found.push([ifd, Math.min(last, to + 4)]);
    if (u32(to)) next.push(at + u32(to));
    const thumbnail = { at: 0, length: 0 };
    for (let e = ifd + 2; e < to; e += 12) {
      const tag = u16(e), type = u16(e + 2), n = u32(e + 4), value = u32(e + 8), size = (TYPE_BYTES[type] ?? 0) * n;
      if (size > 4) found.push([at + value, at + value + size]);
      if (tag === 0x0201) thumbnail.at = value;
      if (tag === 0x0202) thumbnail.length = value;
      if (tag === ORIENTATION && ifd === first && type === 3 && n === 1) { const v = u16(e + 8); if (v >= 1 && v <= 8) orientation = v; }
      if (DIRECTORIES.has(tag)) for (let i = 0; i < Math.min(n, 16); i++) next.push(at + (size > 4 ? u32(at + value + i * 4) : value));
    }
    if (thumbnail.at) found.push([at + thumbnail.at, at + thumbnail.at + thumbnail.length]);
  }
  for (const [from, to] of found) blank(b, from, Math.min(to, last));
  // What is left: one directory, with the orientation or with nothing.
  const dir = end === undefined ? first : at + 8;
  if (seen.size === 0 || dir + 18 > last) return true;
  if (little) b.writeUInt32LE(dir - at, at + 4); else b.writeUInt32BE(dir - at, at + 4);
  if (orientation) [1, ORIENTATION, 3, 0, 1, orientation].forEach((v, i) => {
    const w = little && i === 3 ? 1 : little && i === 4 ? 0 : v; // The count is one 32-bit number.
    if (little) b.writeUInt16LE(w, dir + i * 2); else b.writeUInt16BE(w, dir + i * 2);
  });
  return true;
}

/** Exif as a file holds it: with its own heading, or the TIFF alone. */
const blankExif = (b: Buffer, from: number, to: number) => {
  if (!blankTiff(b, latin(b, from, 6) === "Exif\0\0" ? from + 6 : from, to)) blank(b, from, to);
};

// ---------------------------------------------------------------- JPEG

/** Application segments that say how to draw the picture. */
const drawn = (marker: number, name: string) =>
  (marker === 0xe0 && name.startsWith("JFIF\0")) || (marker === 0xe2 && name === "ICC_PROFILE\0") || (marker === 0xee && name.startsWith("Adobe"));

function jpeg(b: Buffer): void {
  for (let i = 2; i < b.length;) {
    // As a decoder does: on to the next marker, past anything before it.
    let at = b.indexOf(0xff, i);
    while (at >= 0 && b[at + 1] === 0xff) at++;
    if (at < 0 || at + 1 >= b.length) return;
    const marker = b[at + 1];
    // A second picture, a clip or a maker's own data can follow the end.
    if (marker === 0xd9) { blank(b, at + 2); return; }
    // Inside the picture's own data, or a marker with nothing after it.
    if (marker <= 0x01 || (marker >= 0xd0 && marker <= 0xd8)) { i = at + 2; continue; }
    const from = at + 4, length = from <= b.length ? b.readUInt16BE(at + 2) : 0, to = Math.min(b.length, at + 2 + length);
    if (length < 2) { i = at + 2; continue; }
    if (marker === 0xe1 && latin(b, from, 6) === "Exif\0\0") blankExif(b, from, to);
    else if ((marker >= 0xe0 && marker <= 0xef && !drawn(marker, latin(b, from, 12))) || marker === 0xfe) blank(b, from, to);
    i = to;
  }
}

// ---------------------------------------------------------------- PNG

/** The chunks that aren't critical but change how the picture is drawn, animation included. */
const DRAWN = new Set(["tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "hIST", "pHYs", "sPLT", "cICP", "mDCV", "cLLI", "acTL", "fcTL", "fdAT"]);
/** A private chunk every reader passes over. */
const EMPTY_CHUNK = "voId";

const CRC = Uint32Array.from({ length: 256 }, (_, n) => { for (let k = 0; k < 8; k++) n = n & 1 ? 0xedb88320 ^ (n >>> 1) : n >>> 1; return n; });
function crc32(b: Buffer, from: number, to: number): number {
  let c = 0xffffffff;
  for (let i = from; i < to; i++) c = CRC[(c ^ b[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function png(b: Buffer): void {
  for (let i = 8; i + 8 <= b.length;) {
    const name = latin(b, i + 4, 4), from = i + 8, to = from + b.readUInt32BE(i);
    if (name === "IEND") { blank(b, to + 4); return; }
    if (!/^[A-Z]/.test(name) && !DRAWN.has(name)) {
      if (name === "eXIf") blankExif(b, from, Math.min(to, b.length));
      else { blank(b, from, to); b.write(EMPTY_CHUNK, i + 4, "latin1"); }
      if (to + 4 <= b.length) b.writeUInt32BE(crc32(b, i + 4, to), to);
    }
    i = to + 4;
  }
}

// ---------------------------------------------------------------- HEIC and HEIF

type Box = { type: string; at: number; from: number; to: number };
/** The boxes of a file whose place in it matters, or that hold the picture. Any other becomes free space. */
const FILE_BOXES = new Set(["ftyp", "styp", "meta", "mdat", "moov", "moof", "mfra", "sidx"]);
const SAID = new Set(["udta", "uuid", "free", "skip", "xml ", "bxml"]);

/** The boxes in [from, to), and where the last whole one ends. */
function boxes(b: Buffer, from: number, to: number): { list: Box[]; end: number } {
  const list: Box[] = [];
  let i = from;
  while (i + 8 <= to) {
    let size = b.readUInt32BE(i), head = 8;
    if (size === 1 && i + 16 <= to) { size = b.readUInt32BE(i + 8) * 2 ** 32 + b.readUInt32BE(i + 12); head = 16; }
    else if (size === 0) size = to - i;
    const type = latin(b, i + 4, 4);
    if (size < head || (i + size > to && type !== "mdat")) break;
    list.push({ type, at: i, from: i + head, to: Math.min(to, i + size) });
    i += size;
  }
  return { list, end: Math.min(i, to) };
}

const free = (b: Buffer, x: Box) => { b.write("free", x.at + 4, "latin1"); blank(b, x.from, x.to); };

function heif(b: Buffer): void {
  const { list, end } = boxes(b, 0, b.length);
  const kept: Range[] = [];
  for (const meta of list.filter((x) => x.type === "meta")) {
    const inside = boxes(b, meta.from + 4, meta.to).list, find = (type: string) => inside.find((x) => x.type === type);
    const iinf = find("iinf"), iloc = find("iloc"), idat = find("idat");
    const said = iinf ? describingItems(b, iinf) : new Set<number>();
    for (const [id, method, from, to] of iloc ? extents(b, iloc) : []) {
      const base = method === 0 ? 0 : method === 1 && idat ? idat.from : null;
      if (base === null) continue;
      if (said.has(id)) blank(b, base + from, base + to); else if (method === 0) kept.push([from, to]);
    }
    for (const x of inside) if (SAID.has(x.type)) free(b, x);
  }
  // Pictures in a sequence: what their film and its tracks say of themselves.
  const film = (x: Box) => { for (const y of boxes(b, x.from, x.to).list) { if (y.type === "trak") film(y); else if (y.type === "meta" || SAID.has(y.type)) free(b, y); } };
  const holdsPicture = (from: number, to: number) => kept.some(([f, t]) => f < to && t > from);
  for (const x of list) {
    if (x.type === "moov") film(x);
    else if (!FILE_BOXES.has(x.type) && !holdsPicture(x.at, x.to)) free(b, x);
  }
  // Whatever follows the last whole box becomes one free box.
  if (end + 8 <= b.length && !holdsPicture(end, b.length)) { b.writeUInt32BE(b.length - end, end); free(b, { type: "", at: end, from: end + 8, to: b.length }); }
}

/** The items that hold words about the picture (Exif, XMP and the like), by id. */
function describingItems(b: Buffer, iinf: Box): Set<number> {
  const ids = new Set<number>();
  for (const x of boxes(b, iinf.from + (b[iinf.from] === 0 ? 6 : 8), iinf.to).list) {
    const version = b[x.from], wide = version === 3 ? 4 : 2, id = x.from + 4 + wide <= x.to ? b.readUIntBE(x.from + 4, wide) : -1;
    if (version < 2 ? /xml|rdf|exif/i.test(latin(b, x.from + 8, x.to - x.from - 8)) : ["Exif", "mime", "uri "].includes(latin(b, x.from + 6 + wide, 4))) ids.add(id);
  }
  return ids;
}

/** Where each item's bytes are: its id, whether that is in the file (0) or in `idat` (1), from and to. */
function extents(b: Buffer, iloc: Box): [id: number, method: number, from: number, to: number][] {
  const out: [number, number, number, number][] = [];
  let i = iloc.from + 4;
  const next = (size: number) => {
    if (i + size > iloc.to) throw new RangeError("iloc");
    let v = 0;
    for (const stop = i + size; i < stop; i++) v = v * 256 + b[i];
    return v;
  };
  try {
    const version = b[iloc.from], sizes = next(2), size = (shift: number) => (sizes >> shift) & 15;
    for (let items = next(version < 2 ? 2 : 4); items > 0; items--) {
      const id = next(version < 2 ? 2 : 4), method = version > 0 ? next(2) & 15 : 0;
      next(2);
      const base = next(size(4));
      for (let n = next(2); n > 0; n--) {
        if (version > 0) next(size(0));
        const from = base + next(size(12)), length = next(size(8));
        if (length > 0) out.push([id, method, from, from + length]);
      }
    }
  } catch { /* cut short: what it said so far */ }
  return out;
}

// ---------------------------------------------------------------- whatever the format

/** Exif and XMP by their own headings, wherever a broken or unusual file holds them. Each heading is too long to turn up in a
 *  picture's data by chance. */
function sweep(b: Buffer): void {
  for (let i = b.indexOf("Exif\0\0", 0, "latin1"); i >= 0; i = b.indexOf("Exif\0\0", i + 6, "latin1")) blankTiff(b, i + 6);
  for (const heading of ["<?xpacket begin", "<x:xmpmeta", "<rdf:RDF"]) {
    for (let i = b.indexOf(heading, 0, "latin1"); i >= 0; i = b.indexOf(heading, i, "latin1")) {
      // To the end of the text.
      let to = i;
      while (to < b.length && b[to] >= 9) to++;
      blank(b, i, to);
    }
  }
}
