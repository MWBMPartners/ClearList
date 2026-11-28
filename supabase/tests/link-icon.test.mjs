import assert from "node:assert/strict";
import test from "node:test";
import { iconFits, iconSize, MAX_ICON_SIDE } from "../functions/link-preview/icon.ts";
import { gif, ico, jpeg, png, webpExtended, webpLossless, webpLossy } from "./link-icons.mjs";

// The favicon's dimensions come from its header; over 256 either way, or an unreadable header, is dropped.

test("PNG IHDR", () => {
  assert.deepEqual(iconSize(png(32, 16), "image/png"), { width: 32, height: 16 });
  assert.ok(iconFits(png(256, 256), "image/png"));
  assert.ok(!iconFits(png(257, 16), "image/png"));
  assert.ok(!iconFits(png(16, 257), "image/png"));
  assert.ok(!iconFits(png(30000, 30000), "image/png"));
  assert.ok(!iconFits(png(0, 16), "image/png"));
  // No IHDR where it must be, or cut short.
  assert.ok(!iconFits(Buffer.concat([png(16, 16).subarray(0, 8), Buffer.alloc(40, 7)]), "image/png"));
  assert.ok(!iconFits(png(16, 16).subarray(0, 20), "image/png"));
});

test("GIF logical screen", () => {
  assert.deepEqual(iconSize(gif(48, 32), "image/gif"), { width: 48, height: 32 });
  assert.ok(iconFits(gif(256, 1), "image/gif"));
  assert.ok(!iconFits(gif(300, 16), "image/gif"));
  assert.ok(!iconFits(gif(16, 65535), "image/gif"));
  assert.ok(!iconFits(Buffer.from("GIF89a..."), "image/gif"));
});

test("JPEG start-of-frame scan (baseline and progressive)", () => {
  for (const sof of [0xc0, 0xc2]) {
    assert.deepEqual(iconSize(jpeg(64, 32, sof), "image/jpeg"), { width: 64, height: 32 });
    assert.ok(iconFits(jpeg(256, 256, sof), "image/jpeg"));
    assert.ok(!iconFits(jpeg(4000, 16, sof), "image/jpeg"));
    assert.ok(!iconFits(jpeg(16, 4000, sof), "image/jpeg"));
  }
  // No frame header before the scan or the end: unreadable.
  assert.ok(!iconFits(Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0, 6, 1, 2, 3, 4, 0xff, 0xda, 0, 2]), "image/jpeg"));
  assert.ok(!iconFits(Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0]), "image/jpeg"));
  assert.ok(!iconFits(jpeg(16, 16).subarray(0, 14), "image/jpeg"));
});

test("WebP VP8, VP8L and VP8X", () => {
  assert.deepEqual(iconSize(webpLossy(40, 20), "image/webp"), { width: 40, height: 20 });
  assert.deepEqual(iconSize(webpLossless(40, 20), "image/webp"), { width: 40, height: 20 });
  assert.deepEqual(iconSize(webpExtended(40, 20), "image/webp"), { width: 40, height: 20 });
  for (const make of [webpLossy, webpLossless, webpExtended]) {
    assert.ok(iconFits(make(256, 256), "image/webp"));
    assert.ok(!iconFits(make(257, 16), "image/webp"));
    assert.ok(!iconFits(make(16, 5000), "image/webp"));
  }
  // The old fixture: a RIFF/WEBP with a chunk tag and nothing else is unreadable.
  assert.ok(!iconFits(Buffer.from("RIFF\x10\x00\x00\x00WEBPVP8 ", "latin1"), "image/webp"));
});

test("ICO uses the largest directory entry", () => {
  assert.deepEqual(iconSize(ico([[16, 16], [32, 32], [48, 48]]), "image/x-icon"), { width: 48, height: 48 });
  assert.ok(iconFits(ico([[16, 16], [256, 256]]), "image/x-icon")); // 0 means 256
  assert.equal(MAX_ICON_SIDE, 256);
  assert.ok(!iconFits(ico([]), "image/x-icon"));
  // A directory cut short of its entries.
  assert.ok(!iconFits(ico([[16, 16], [16, 16]]).subarray(0, 20), "image/x-icon"));
  // A small entry holding a huge PNG is held to the PNG's header.
  assert.ok(iconFits(ico([[16, 16]], png(16, 16)), "image/x-icon"));
  assert.ok(!iconFits(ico([[16, 16]], png(20000, 20000)), "image/x-icon"));
});

test("an unknown type has no size", () => {
  assert.equal(iconSize(png(16, 16), "image/svg+xml"), null);
  assert.ok(!iconFits(png(16, 16), "text/plain"));
});
