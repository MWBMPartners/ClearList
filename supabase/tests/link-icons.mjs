// Tiny crafted image headers for the favicon size check: just enough bytes for each format's dimensions.
const u16be = n => [(n >> 8) & 255, n & 255];
const u16le = n => [n & 255, (n >> 8) & 255];
const u32be = n => [(n >>> 24) & 255, (n >> 16) & 255, (n >> 8) & 255, n & 255];
const u32le = n => [n & 255, (n >> 8) & 255, (n >> 16) & 255, (n >>> 24) & 255];

export const png = (w, h) => Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, ...u32be(13), ...Buffer.from("IHDR"), ...u32be(w), ...u32be(h), 8, 6, 0, 0, 0, ...Buffer.alloc(8)]);
export const gif = (w, h) => Buffer.from([...Buffer.from("GIF89a"), ...u16le(w), ...u16le(h), 0, 0, 0]);
/** SOI, an APP0 segment, then a start-of-frame of the given marker (0xC0 baseline, 0xC2 progressive). */
export const jpeg = (w, h, sof = 0xc0) => Buffer.from([0xff, 0xd8, 0xff, 0xe0, ...u16be(6), 1, 2, 3, 4, 0xff, sof, ...u16be(11), 8, ...u16be(h), ...u16be(w), 3, 0, 0, 0]);
export const webpLossy = (w, h) => Buffer.from([...Buffer.from("RIFF"), 40, 0, 0, 0, ...Buffer.from("WEBPVP8 "), 20, 0, 0, 0, 0, 0, 0, 0x9d, 0x01, 0x2a, ...u16le(w), ...u16le(h), 0, 0]);
export const webpLossless = (w, h) => Buffer.from([...Buffer.from("RIFF"), 40, 0, 0, 0, ...Buffer.from("WEBPVP8L"), 20, 0, 0, 0, 0x2f, ...u32le((w - 1) | ((h - 1) << 14)), 0, 0, 0, 0]);
export const webpExtended = (w, h) => Buffer.from([...Buffer.from("RIFF"), 40, 0, 0, 0, ...Buffer.from("WEBPVP8X"), 10, 0, 0, 0, 0, 0, 0, 0, ...u32le(w - 1).slice(0, 3), ...u32le(h - 1).slice(0, 3)]);
/** An ICO whose directory lists [sizes] ([w, h] pairs; 256 is written as 0). Entries carry no image data unless [data] is given. */
export const ico = (sizes, data = null) => {
  const head = [0, 0, 1, 0, ...u16le(sizes.length)];
  const entries = sizes.flatMap(([w, h], i) => [w === 256 ? 0 : w, h === 256 ? 0 : h, 0, 0, 1, 0, 32, 0, ...u32le(data ? data.length : 0), ...u32le(data ? 6 + sizes.length * 16 : 0)]);
  return Buffer.concat([Buffer.from([...head, ...entries]), data ?? Buffer.alloc(0)]);
};
