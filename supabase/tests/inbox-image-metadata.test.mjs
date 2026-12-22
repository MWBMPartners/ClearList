import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import test from "node:test";
import { crc32 } from "node:zlib";
import { blankImageMetadata } from "../functions/_shared/inbox/image-metadata.ts";
import { envelope, fileOf, ingestFixture, owner } from "./inbox-ingest-harness.mjs";
import { workerFixture } from "./inbox-worker-harness.mjs";

// Where a photo was taken never reaches the model or the stored original, whatever sent it (image-metadata.ts). Every picture here
// is built by the test: made-up places, and picture data that is only a marker to find again.

const u16 = (n, le) => { const b = Buffer.alloc(2); le ? b.writeUInt16LE(n) : b.writeUInt16BE(n); return b; };
const u32 = (n, le) => { const b = Buffer.alloc(4); le ? b.writeUInt32LE(n) : b.writeUInt32BE(n); return b; };
const cat = (...parts) => Buffer.concat(parts.map((p) => typeof p === "string" ? Buffer.from(p, "latin1") : p));
const SECRET = "SOMEWHERE"; // In every value that must go.
const PICTURE = cat("PICTURE-DATA", Buffer.from([0xff, 0, 1, 2, 0xff, 0xd3]), "MORE-PICTURE");

/** Exif with a maker, an orientation, a GPS directory and a thumbnail of its own. */
function tiff(le, orientation = 6) {
  const entry = (tag, type, n, value) => cat(u16(tag, le), u16(type, le), u32(n, le), value), at = (n) => u32(n, le);
  const words = `${SECRET}\0`, gpsAt = 8 + 2 + 36 + 4, ifd1 = gpsAt + 2 + 24 + 4, data = ifd1 + 2 + 24 + 4;
  return cat(le ? "II" : "MM", u16(42, le), at(8),
    u16(3, le), entry(0x010f, 2, words.length, at(data)), entry(0x0112, 3, 1, cat(u16(orientation, le), u16(0, le))), entry(0x8825, 4, 1, at(gpsAt)), at(ifd1),
    u16(2, le), entry(1, 2, 2, "N\0\0\0"), entry(28, 2, words.length, at(data + 10)), at(0),
    u16(2, le), entry(0x0201, 4, 1, at(data + 20)), entry(0x0202, 4, 1, at(words.length)), at(0),
    words, words, words);
}
/** The orientation a TIFF still gives, 0 for none; it must have no other entry. */
function orientationOf(b) {
  const le = b.toString("latin1", 0, 2) === "II", r16 = (i) => le ? b.readUInt16LE(i) : b.readUInt16BE(i), dir = le ? b.readUInt32LE(4) : b.readUInt32BE(4);
  const n = r16(dir);
  assert.ok(n <= 1, `${n} entries`);
  return n && r16(dir + 2) === 0x0112 ? r16(dir + 10) : 0;
}
const XMP = `<?xpacket begin="" id="x"?><x:xmpmeta xmlns:x="adobe:ns:meta/"><exif:GPSLatitude>${SECRET}</exif:GPSLatitude></x:xmpmeta><?xpacket end="w"?>`;
const segment = (marker, ...body) => { const b = cat(...body); return cat(Buffer.from([0xff, marker]), u16(b.length + 2), b); };
const SOI = Buffer.from([0xff, 0xd8]), EOI = Buffer.from([0xff, 0xd9]);
const ICC = cat("ICC_PROFILE\0", Buffer.from([1, 1]), "PROFILE-DATA");
const jpegOf = (le = true) => cat(SOI, segment(0xe0, "JFIF\0", Buffer.alloc(9)), segment(0xe1, "Exif\0\0", tiff(le)), segment(0xe1, "http://ns.adobe.com/xap/1.0/\0", XMP),
  segment(0xe2, ICC), segment(0xe2, "MPF\0", SECRET), segment(0xed, "Photoshop 3.0\0", SECRET), segment(0xee, "Adobe", Buffer.alloc(7)), segment(0xfe, SECRET),
  segment(0xc0, "FRAME"), segment(0xda, "SCAN"), PICTURE, segment(0xc4, "TABLE"), segment(0xda, "SCAN"), PICTURE, EOI,
  SOI, segment(0xe1, "Exif\0\0", tiff(le)), PICTURE, EOI, `ftypmp42 ©xyz ${SECRET}`);
const chunk = (type, ...body) => { const b = cat(type, ...body); return cat(u32(b.length - 4), b, u32(crc32(b))); };
const PNG_START = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
const pngOf = (le = true) => cat(PNG_START, chunk("IHDR", "HEADER"), chunk("iCCP", "PROFILE-DATA"), chunk("eXIf", tiff(le)), chunk("tEXt", `Location\0${SECRET}`), chunk("iTXt", `XML:com.adobe.xmp\0${XMP}`),
  chunk("caBX", SECRET), chunk("IDAT", PICTURE), chunk("tIME", SECRET), chunk("IEND"), SECRET);
const box = (type, ...body) => { const b = cat(...body); return cat(u32(b.length + 8), type, b); };
const full = (type, version, ...body) => box(type, Buffer.from([version, 0, 0, 0]), ...body);
/** A HEIC with a picture, its Exif, XMP inside `idat`, and boxes that say where. */
function heicOf(le = true, { iloc: broken } = {}) {
  const exif = cat(u32(6), "Exif\0\0", tiff(le)), infe = (id, type, ...more) => full("infe", 2, u16(id), u16(0), type, "\0", ...more);
  const ftyp = box("ftyp", "heic", u32(0), "mif1heic");
  const make = (at) => cat(ftyp, full("meta", 0, full("hdlr", 0, "pict"), full("iinf", 0, u16(3), infe(1, "hvc1"), infe(2, "Exif"), infe(3, "mime", "application/rdf+xml\0")),
    broken ?? full("iloc", 1, Buffer.from([0x44, 0]), u16(3), ...[[1, 0, at, PICTURE.length], [2, 0, at + PICTURE.length, exif.length], [3, 1, 0, XMP.length]]
      .map(([id, method, from, length]) => cat(u16(id), u16(method), u16(0), u16(1), u32(from), u32(length)))),
    box("iprp", box("ipco", box("irot", Buffer.from([1])))), box("idat", XMP), box("uuid", SECRET)));
  const start = make(0).length + 8;
  return cat(make(start), box("mdat", PICTURE, exif), box("moov", box("mvhd", "FILM"), box("trak", box("tkhd", "TRACK"), box("udta", SECRET)), box("udta", box("©xyz", SECRET))),
    box("uuid", SECRET), box("mpvd", SECRET), `SEFT${SECRET}`);
}
const KINDS = [["image/jpeg", jpegOf], ["image/png", pngOf], ["image/heic", heicOf]];
const count = (b, text) => b.toString("latin1").split(text).length - 1;
const blanked = (b, mime) => { const out = Uint8Array.from(b); blankImageMetadata(out, mime); return Buffer.from(out); };
const sameChunks = (b) => { for (let i = 8; i + 8 <= b.length;) { const to = i + 8 + b.readUInt32BE(i); assert.equal(b.readUInt32BE(to), crc32(b.subarray(i + 4, to))); if (count(b.subarray(i, i + 8), "IEND")) return; i = to + 4; } };

test("what a picture says beside the picture goes, in place; how to draw it stays", () => {
  for (const [mime, make] of KINDS) {
    for (const le of [true, false]) {
      const sent = make(le), out = blanked(sent, mime), name = `${mime} ${le}`;
      assert.ok(count(sent, SECRET) >= 5, name);
      assert.deepEqual([out.length, count(out, SECRET), count(out, "GPS"), count(out, "xpacket")], [sent.length, 0, 0, 0], name);
      // A second picture after the end of a JPEG goes with its own place.
      assert.equal(count(out, "PICTURE-DATA"), count(sent, "PICTURE-DATA") - (mime === "image/jpeg" ? 1 : 0), name);
      for (const kept of ["PROFILE-DATA", "FRAME", "TABLE", "HEADER", "irot", "FILM", "TRACK"]) assert.equal(count(out, kept), count(sent, kept), `${name} ${kept}`);
      if (mime !== "image/heic") {
        const at = mime === "image/jpeg" ? out.indexOf("Exif\0\0", 0, "latin1") + 6 : out.indexOf("eXIf") + 4;
        assert.equal(orientationOf(out.subarray(at)), 6, name);
      }
      if (mime === "image/png") sameChunks(out);
      assert.deepEqual(blanked(out, mime), out, "again changes nothing");
    }
  }
});

test("a HEIC whose index can't be followed still loses its Exif and XMP, and a picture held in an unusual box stays", () => {
  for (const iloc of [Buffer.alloc(0), full("iloc", 1, Buffer.from([0x44, 0]), u16(900), "x"), full("iloc", 9, Buffer.alloc(40, 0xff))]) {
    const out = blanked(heicOf(true, { iloc }), "image/heic");
    assert.deepEqual([count(out, SECRET), count(out, "PICTURE-DATA")], [0, 1]);
  }
  const sent = heicOf(), moved = Buffer.from(sent);
  moved.write("odd!", moved.indexOf("mdat"), "latin1");
  const out = blanked(moved, "image/heic");
  assert.deepEqual([count(out, SECRET), count(out, "PICTURE-DATA")], [0, 1]);
});

test("a broken, cut or hostile file never stops a capture, changes size, or keeps a place it can be read from", () => {
  let seed = 7;
  const random = (n) => (seed = (seed * 1103515245 + 12345) & 0x7fffffff) % n;
  for (const [mime, make] of KINDS) {
    const whole = make();
    for (let cut = 0; cut <= whole.length; cut++) assert.equal(blanked(whole.subarray(0, cut), mime).length, cut);
    for (let n = 0; n < 4000; n++) {
      const b = Buffer.from(whole);
      for (let k = 1 + random(6); k > 0; k--) b[random(b.length)] = [0, 0xff, 0x80, random(256)][random(4)];
      assert.equal(blanked(b, mime).length, b.length);
    }
    // A picture cut off after its details, as a dropped upload would leave it.
    const cut = whole.subarray(0, whole.indexOf("PICTURE-DATA") + 6);
    if (mime !== "image/heic") assert.equal(count(blanked(cut, mime), SECRET), 0, mime);
  }
  // Directories that point at themselves or outside the file.
  for (const at of [8, 0, 26, 0xffffffff]) {
    const loop = tiff(true);
    loop.writeUInt32LE(at, 8 + 2 + 36);
    assert.equal(count(blanked(cat(SOI, segment(0xe1, "Exif\0\0", loop), EOI), "image/jpeg"), SECRET), 0);
  }
  // Not a picture: left alone.
  for (const mime of ["application/pdf", "text/plain"]) { const b = cat("%PDF-1.7 ", XMP); assert.deepEqual(blanked(b, mime), b); }
});

test("a photo sent with a capture key: its place is neither stored nor sent to the model, and sending it again is the same capture", async () => {
  const f = await ingestFixture();
  try {
    const key = { key: (await f.keyFor(owner)).token };
    const w = await workerFixture({ base: f });
    for (const [mime, make] of KINDS) {
      const bytes = make(), item = fileOf(bytes, { declared_mime: mime, name: "Photo" }), env = envelope([item], { channel: "ios_shortcut" });
      for (const status of [202, 200]) {
        const r = await f.post(key, env, { "file-0": bytes });
        assert.equal(r.res.status, status, r.text);
      }
      const { rows: [a] } = await f.db.query("SELECT object_path, sha256, byte_size FROM inbox_attachments ORDER BY created_at DESC LIMIT 1");
      assert.deepEqual([a.sha256, Number(a.byte_size)], [item.sha256, bytes.length]);
      const stored = Buffer.from(await w.storage.download(a.object_path));
      assert.deepEqual([stored.length, count(stored, SECRET), count(stored, "PICTURE-DATA")], [bytes.length, 0, 1 + (mime === "image/jpeg")], mime);
    }
    await w.run();
    const sent = w.model.sends.flatMap((b) => b.messages[0].content).filter((c) => c.source?.data).map((c) => Buffer.from(c.source.data, "base64"));
    assert.ok(sent.length >= 2, `${sent.length} pictures sent`);
    for (const b of sent) assert.deepEqual([count(b, SECRET), count(b, "PICTURE-DATA") > 0], [0, true]);
  } finally { await f.db.close(); }
});
