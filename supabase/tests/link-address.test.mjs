import assert from "node:assert/strict";
import test from "node:test";
import { displayHost, isPublicAddress, normalizeLink, parseIP } from "../functions/link-preview/address.ts";

const same = "=";
const table = [
  ["https://www.johnlewis.com/le-creuset/p123", false, same],
  ["  https://Example.COM/Path?q=1#frag \n", false, "https://example.com/Path?q=1#frag"],
  ["HTTPS://example.com", false, "https://example.com/"],
  ["https://example.com:443/a", false, "https://example.com/a"],
  ["https://example.com.:443", false, "https://example.com/"],
  ["https://example.com?x=1", false, "https://example.com/?x=1"],
  ["https://example.com/café", false, same],
  ["https://xn--bcher-kva.de/", false, same],
  ["https://shop.example.co.uk/", false, same],
  ["example.com/item", true, "https://example.com/item"],
  ["example.com/item", false, null],
  ["www.example.com", false, null],
  ["http://example.com/", true, null],
  ["ftp://example.com", true, null],
  ["javascript:alert(1)", true, null],
  ["localhost:3000", true, null],
  ["https://example.com:8443/", false, null],
  ["https://user:pw@example.com/", false, null],
  ["https://localhost/", false, null],
  ["https://printer.local/", false, null],
  ["https://db.internal/", false, null],
  ["https://1.0.0.127.in-addr.arpa/", false, null],
  ["https://127.0.0.1/", false, null],
  ["https://2130706433/", false, null],
  ["https://0x7f.1/", false, null],
  ["https://[::1]/", false, null],
  ["https://exa mple.com/", false, null],
  ["https://example.com/a b", false, null],
  ["https://example.com/​x", false, null],
  ["https://bücher.de/", false, null],
  ["https://a_b.example.com/", false, null],
  ["https://-bad-.com/", false, null],
  ["https://example/", false, null],
  ["https://example.com\\@evil.com/", false, null],
  ["https:/example.com", false, null],
  ["https://", false, null],
  // IPv4 spelled with a hex or numeric last label (browsers read these as IP addresses). Same vectors on iOS and Android.
  ["https://127.0.0.0x1/", false, null],
  ["https://1.0x7f/", false, null],
  ["https://127.0.0.0X1/", false, null],
  ["https://1.0x/", false, null],
  ["https://example.0xAbC/", false, null],
  ["https://foo.0x1/", false, null],
  ["https://10.0.0.1./", false, null],
  ["https://example.123/", false, null],
  ["https://example.0xg/", false, same],
  ["https://example.0x1.com/", false, same],
  // U+212A KELVIN SIGN would lowercase to "k": the ASCII check comes first.
  ["https://\u212Aettle.example.com/", false, null],
  ["https://Kettle.example.com/", false, "https://kettle.example.com/"],
  // A lone surrogate anywhere is refused (Android refuses it too).
  ["https://example.com/a\ud800b", false, null],
  ["https://example.com/a\udc00", false, null],
  ["https://example.com/\ud83d\ude00", false, same],
];

test("link rules match the shared table", () => {
  for (const [input, schemeless, expected] of table) {
    assert.equal(normalizeLink(input, schemeless), expected === same ? input : expected, JSON.stringify(input));
  }
  const prefix = "https://example.com/";
  const at2048 = prefix + "a".repeat(2048 - prefix.length);
  assert.equal(normalizeLink(at2048, false), at2048);
  assert.equal(normalizeLink(at2048 + "a", false), null);
  // Scalars, not UTF-16 units: an astral character counts once.
  const astral = prefix + "😀".repeat(2048 - prefix.length);
  assert.equal(normalizeLink(astral, false), astral);
  assert.equal(normalizeLink(astral + "😀", false), null);
  // 2048 code points with 3 emoji in the path is accepted, 2049 refused.
  const mixed = prefix + "😀😀😀" + "a".repeat(2048 - prefix.length - 3);
  assert.equal(Array.from(mixed).length, 2048);
  assert.equal(normalizeLink(mixed, false), mixed);
  assert.equal(normalizeLink(mixed + "a", false), null);
  // Trimming covers the whole of set S.
  assert.equal(normalizeLink(" 　https://example.com/​﻿\u0085", false), "https://example.com/");
  assert.equal(normalizeLink("https://example.com/\u0000x", false), null);
  assert.equal(normalizeLink("https://example.com/\u007fx", false), null);
});

test("displayHost drops www only when a dot remains", () => {
  assert.equal(displayHost("https://www.johnlewis.com/x"), "johnlewis.com");
  assert.equal(displayHost("https://www.com/"), "www.com");
  assert.equal(displayHost("https://m.example.com/"), "m.example.com");
});

const bytes = text => parseIP(text);

test("public addresses: every refused range, mapped and NAT64 forms", () => {
  const refused = ["169.254.169.254", "100.100.100.200", "0.0.0.0", "255.255.255.255", "::", "::1", "::ffff:10.0.0.1",
    "::ffff:7f00:1", "64:ff9b::7f00:1", "2002:7f00:1::", "fe80::1", "fd00:ec2::254", "2001:db8::1",
    "10.1.2.3", "127.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1", "192.0.0.1", "192.0.2.1", "198.18.0.1",
    "198.19.255.255", "198.51.100.7", "203.0.113.9", "224.0.0.1", "240.0.0.1", "100.64.0.1", "100.127.255.255",
    "2001::1", "2001:1::1", "3fff::1", "3fff:fff::1", "::10.0.0.1", "::ffff:169.254.169.254", "fe80::1%eth0", "2002:a00:1::", "64:ff9b::a00:1"];
  for (const a of refused) assert.equal(isPublicAddress(parseIP(a)), false, a);
  for (const a of ["93.184.216.34", "8.8.8.8", "172.32.0.1", "100.63.255.255", "192.0.1.1", "2606:2800:220:1::", "2001:4860:4860::8888",
    "::ffff:93.184.216.34", "64:ff9b::5db8:d822", "2002:5db8:d822::", "2001:200::1"]) {
    assert.equal(isPublicAddress(parseIP(a)), true, a);
  }
});

test("addresses that cannot be read are refused", () => {
  for (const a of ["", "example.com", "1.2.3", "1.2.3.4.5", "256.1.1.1", "01.2.3.4", "1.2.3.-4", "::1::2", "1:2:3:4:5:6:7:8:9", "12345::",
    "::ffff:1.2.3", "gggg::1", "127.1", "0x7f.0.0.1", "2130706433"]) {
    assert.equal(bytes(a), null, a);
    assert.equal(isPublicAddress(null), false);
  }
  assert.equal(isPublicAddress(new Uint8Array(5)), false);
  assert.equal(isPublicAddress(new Uint8Array(0)), false);
  assert.deepEqual([...parseIP("1.2.3.4")], [1, 2, 3, 4]);
  assert.equal(parseIP("::1").length, 16);
});
