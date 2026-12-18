import assert from "node:assert/strict";
import test, { after } from "node:test";
import zlib from "node:zlib";
import { createLinkPreviewHandler, DEFAULT_CONFIG } from "../functions/link-preview/handler.ts";
import { FetchError, safeFetch } from "../functions/link-preview/fetch.ts";
import { ogPage, page } from "./link-fixtures.mjs";
import { gif, ico, jpeg, png, webpLossy } from "./link-icons.mjs";

// AbortSignal.timeout's timer is unref'd, so a deliberately hung fetch would leave Node an empty
// event loop and cancel the file ("Promise resolution is still pending"). Hold the loop open.
const keepAlive = setInterval(() => {}, 1000);
after(() => clearInterval(keepAlive));

// The real handler with a recording store and a fake Net serving canned raw HTTP bytes: no network.
const allowed = { allowed: true, reason: null, retry_after: null };
const PNG = png(32, 32);

/** Raw HTTP/1.1 reply bytes. Chunks of [body] are delivered as given when it is an array. */
function http(status, headers = {}, body = "", reason = "OK") {
  const lines = [`HTTP/1.1 ${status} ${reason}`, ...Object.entries(headers).map(([k, v]) => `${k}: ${v}`), "", ""];
  return Buffer.concat([Buffer.from(lines.join("\r\n"), "latin1"), Buffer.isBuffer(body) ? body : Buffer.from(body, "utf8")]);
}
const html = (body, headers = {}) => http(200, { "Content-Type": "text/html; charset=utf-8", "Content-Length": Buffer.byteLength(body), ...headers }, body);
const redirect = (to, status = 302) => http(status, { Location: to, "Content-Length": 0 }, "", "Found");

function harness(config = DEFAULT_CONFIG) {
  const h = {
    events: [], reservations: 0, reserve: allowed, resolves: [], connects: [], requests: [], closed: 0, bodyPulled: 0,
    dns: {}, connectFail: new Set(), site: {}, hang: false,
  };
  const store = {
    async user(jwt) { return jwt === "test" ? { id: "user-1" } : null; },
    async reserve(id) {
      assert.equal(id, "user-1");
      h.reservations++;
      h.events.push("reserve");
      if (h.reserve instanceof Error) throw h.reserve;
      return h.reserve;
    },
  };
  const net = {
    async resolve(host) {
      h.events.push("resolve");
      h.resolves.push(host);
      if (h.hang === "resolve") return new Promise(() => {});
      const answer = h.dns[host] ?? ["93.184.216.34"];
      if (answer instanceof Error) throw answer;
      return answer;
    },
    async connect(ip, serverName) {
      h.events.push("connect");
      h.connects.push({ ip, serverName });
      if (h.hang === "connect") return new Promise(() => {});
      if (h.connectFail.has(ip)) throw new Error("refused");
      let reply = null;
      const conn = {
        close() { h.closed++; },
        writable: new WritableStream({
          write(chunk) {
            const text = new TextDecoder().decode(chunk);
            h.requests.push(text);
            const path = /^GET (\S+) HTTP/.exec(text)[1];
            const host = /\r\nHost: ([^\r]+)/.exec(text)[1];
            reply = (h.site[host] ?? h.site["*"])(path, text);
          },
        }),
      };
      conn.readable = new ReadableStream({
        async pull(controller) {
          if (h.hang === "read") return new Promise(() => {});
          const r = reply;
          if (!r || r.length === 0) { controller.close(); return; }
          // The head arrives first; the body is only delivered if the reader asks for it.
          const split = r.indexOf("\r\n\r\n") + 4;
          if (!conn.sentHead) { conn.sentHead = true; conn.rest = r.subarray(split); controller.enqueue(new Uint8Array(r.subarray(0, split))); return; }
          h.bodyPulled++;
          const step = h.step ?? conn.rest.length;
          if (conn.rest.length === 0) { controller.close(); return; }
          controller.enqueue(new Uint8Array(conn.rest.subarray(0, step)));
          conn.rest = conn.rest.subarray(step);
        },
      }, { highWaterMark: 0 });
      return conn;
    },
  };
  h.handler = createLinkPreviewHandler(store, net, config);
  h.request = (body = { url: "https://shop.example.com/p/1" }, token = "test") => new Request("https://example.test", {
    method: "POST", headers: { Authorization: `Bearer ${token}` }, body: typeof body === "string" ? body : JSON.stringify(body),
  });
  h.call = async (body, token) => {
    const res = await h.handler(h.request(body, token));
    return { status: res.status, headers: res.headers, body: await res.json() };
  };
  h.site["*"] = () => html(ogPage);
  return h;
}

test("auth, methods and bodies are checked before anything is reserved", async () => {
  const h = harness();
  assert.equal((await h.handler(new Request("https://example.test", { method: "POST", body: "{}" }))).status, 401);
  assert.equal((await h.call({ url: "https://a.example.com/" }, "expired")).status, 401);
  assert.equal((await h.handler(new Request("https://example.test", { method: "GET" }))).status, 405);
  assert.equal((await h.handler(new Request("https://example.test", { method: "OPTIONS" }))).status, 204);
  for (const bad of ["not json", "[]", "null", "{}", '{"url":5}']) {
    const r = await h.call(bad);
    assert.equal(r.status, 400, bad);
    assert.equal(r.body.code, "invalid_body");
  }
  const big = await h.call({ url: "https://a.example.com/" + "a".repeat(5000) });
  assert.equal(big.status, 413);
  assert.equal(big.body.code, "body_too_large");
  assert.deepEqual(h.events, []);
});

test("an invalid url is 422 with no reservation and no network", async () => {
  const h = harness();
  for (const url of ["http://shop.example.com/", "https://localhost/", "example.com/x", "https://127.0.0.1/", "https://u:p@example.com/", ""]) {
    const r = await h.call({ url });
    assert.equal(r.status, 422, url);
    assert.equal(r.body.code, "invalid_url");
    assert.equal(typeof r.body.error, "string");
  }
  assert.deepEqual(h.events, []);
});

test("reservation refusals map to 429 (with Retry-After) and 403, with no network", async () => {
  const h = harness();
  h.reserve = { allowed: false, reason: "rate_limited", retry_after: 1800 };
  const limited = await h.call();
  assert.equal(limited.status, 429);
  assert.equal(limited.body.code, "rate_limited");
  assert.equal(limited.body.retryAfter, 1800);
  assert.equal(limited.headers.get("Retry-After"), "1800");
  assert.equal(limited.headers.get("Cache-Control"), "no-store");
  h.reserve = { allowed: false, reason: "account_unavailable", retry_after: null };
  const gone = await h.call();
  assert.equal(gone.status, 403);
  assert.equal(gone.body.code, "account_unavailable");
  h.reserve = new Error("database unavailable");
  const broken = await h.call();
  assert.equal(broken.status, 500);
  assert.deepEqual(broken.body, { error: "Could not check rate limit" });
  assert.deepEqual(h.events, ["reserve", "reserve", "reserve"]);
});

test("the reservation comes before the first lookup, and the connection goes to the vetted address", async () => {
  const h = harness();
  h.dns["shop.example.com"] = ["2606:2800:220:1::", "93.184.216.34"];
  const r = await h.call({ url: "https://Shop.Example.com/p/1?x=1#frag", language: "fr-FR" });
  assert.equal(r.status, 200);
  assert.deepEqual(h.events.slice(0, 3), ["reserve", "resolve", "connect"]);
  assert.deepEqual(h.connects[0], { ip: "2606:2800:220:1::", serverName: "shop.example.com" });
  const req = h.requests[0];
  assert.match(req, /^GET \/p\/1\?x=1 HTTP\/1\.1\r\n/);
  assert.match(req, /\r\nHost: shop\.example\.com\r\n/);
  assert.match(req, /\r\nConnection: close\r\n/);
  assert.match(req, /\r\nAccept-Language: fr-FR,en;q=0\.5\r\n/);
  assert.match(req, /\r\nAccept: text\/html,application\/xhtml\+xml;q=0\.9,\*\/\*;q=0\.5\r\n/);
  assert.match(req, /\r\nAccept-Encoding: gzip, deflate\r\n/);
  assert.doesNotMatch(req, /cookie|authorization/i);
  assert.ok(h.closed >= 1);
  // A bad language falls back.
  h.requests.length = 0;
  await h.call({ url: "https://shop.example.com/", language: "en_GB; x" });
  assert.match(h.requests[0], /Accept-Language: en-GB,en;q=0\.5/);
  await h.call({ url: "https://shop.example.com/" });
  assert.match(h.requests[0], /Accept-Language: en-GB,en;q=0\.5/);
});

test("any private, mixed or unreadable DNS answer is fetch_failed before any connection", async () => {
  for (const answer of [["10.0.0.5"], ["169.254.169.254"], ["93.184.216.34", "10.0.0.5"], ["10.0.0.5", "93.184.216.34"], ["::1"],
    ["::ffff:10.0.0.1"], ["not-an-ip"], [], new Error("NXDOMAIN")]) {
    const h = harness();
    h.dns["shop.example.com"] = answer;
    const r = await h.call();
    assert.equal(r.status, 502, String(answer));
    assert.equal(r.body.code, "fetch_failed");
    assert.equal(h.connects.length, 0, String(answer));
    assert.equal(h.reservations, 1);
  }
});

test("connect falls back to the second address, then gives up", async () => {
  const h = harness();
  h.dns["shop.example.com"] = ["93.184.216.34", "93.184.216.35", "93.184.216.36"];
  h.connectFail.add("93.184.216.34");
  assert.equal((await h.call()).status, 200);
  assert.deepEqual(h.connects.map(c => c.ip).slice(0, 2), ["93.184.216.34", "93.184.216.35"]);
  const g = harness();
  g.dns["shop.example.com"] = ["93.184.216.34", "93.184.216.35", "93.184.216.36"];
  g.connectFail.add("93.184.216.34").add("93.184.216.35");
  const r = await g.call();
  assert.equal(r.status, 502);
  assert.equal(g.connects.length, 2);
});

test("every redirect hop is vetted again", async () => {
  const refused = async (location, dns = {}) => {
    const h = harness();
    Object.assign(h.dns, dns);
    h.site["shop.example.com"] = () => redirect(location);
    const r = await h.call();
    assert.equal(r.status, 502, location);
    assert.equal(r.body.code, "fetch_failed");
    return h;
  };
  let h = await refused("http://shop.example.com/x");
  assert.equal(h.connects.length, 1);
  h = await refused("https://localhost/x");
  assert.equal(h.connects.length, 1);
  assert.equal(h.resolves.length, 1);
  h = await refused("https://internal.example.net/", { "internal.example.net": ["192.168.1.10"] });
  assert.equal(h.connects.length, 1);
  assert.equal(h.resolves.length, 2);
  h = await refused("https://127.0.0.1/");
  assert.equal(h.resolves.length, 1);
  await refused("https://other.example.com:8443/");
  await refused("javascript:alert(1)");

  // A redirect without a Location, and a redirect to an unresolvable name.
  h = harness();
  h.site["*"] = () => http(302, { "Content-Length": 0 });
  assert.equal((await h.call()).status, 502);

  // More than five redirects: six connections, then stop.
  h = harness();
  let n = 0;
  h.site["*"] = () => redirect(`/hop${++n}`);
  assert.equal((await h.call()).status, 502);
  assert.equal(h.connects.length, 6);

  // Exactly five redirects succeed. Relative, root-relative and absolute Locations resolve against the current URL.
  h = harness();
  const hops = ["/a", "b?x=1", "//cdn.example.org/c", "https://cdn.example.org/d/", "../e"];
  h.site["*"] = path => {
    const at = h.requests.length - 1;
    return at < hops.length ? redirect(hops[at], [301, 302, 303, 307, 308][at]) : html(ogPage);
  };
  const r = await h.call({ url: "https://shop.example.com/start/here" });
  assert.equal(r.status, 200);
  assert.deepEqual(h.requests.slice(0, 6).map(q => /^GET (\S+)/.exec(q)[1] + "@" + /Host: (\S+)/.exec(q)[1]),
    ["/start/here@shop.example.com", "/a@shop.example.com", "/b?x=1@shop.example.com", "/c@cdn.example.org", "/d/@cdn.example.org", "/e@cdn.example.org"]);
  assert.equal(h.connects[3].serverName, "cdn.example.org");
});

test("chunked, gzip and deflate bodies are read; unknown encodings are refused", async () => {
  const body = ogPage;
  const chunked = (parts, extra = {}) => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked", ...extra },
    Buffer.concat([...parts.map(p => Buffer.concat([Buffer.from(`${p.length.toString(16)};ext=1\r\n`), p, Buffer.from("\r\n")])),
      Buffer.from("0\r\nX-Trailer: yes\r\n\r\n")]));
  const raw = Buffer.from(body);
  let h = harness();
  h.site["*"] = () => chunked([raw.subarray(0, 100), raw.subarray(100, 333), raw.subarray(333)]);
  let r = await h.call();
  assert.equal(r.status, 200);
  assert.match(r.body.title, /Le Creuset/);
  // Delivered a few bytes at a time.
  h.step = 7;
  assert.equal((await h.call()).status, 200);

  h = harness();
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip" }, zlib.gzipSync(raw));
  r = await h.call();
  assert.equal(r.status, 200, "gzip until EOF");
  h.site["*"] = () => { const z = zlib.gzipSync(raw); return http(200, { "Content-Type": "text/html", "Content-Encoding": "x-gzip", "Content-Length": z.length }, z); };
  assert.equal((await h.call()).status, 200);
  h.site["*"] = () => { const z = zlib.deflateSync(raw); return http(200, { "Content-Type": "text/html", "Content-Encoding": "deflate", "Content-Length": z.length }, z); };
  assert.equal((await h.call()).status, 200);
  h.site["*"] = () => { const z = zlib.gzipSync(raw); return chunked([z.subarray(0, 10), z.subarray(10)], { "Content-Encoding": "gzip" }); };
  assert.equal((await h.call()).status, 200);

  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "br", "Content-Length": 3 }, "abc");
  assert.equal((await h.call()).status, 502);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip", "Content-Length": 5 }, "notgz");
  assert.equal((await h.call()).status, 502);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "gzip, chunked" }, "x");
  assert.equal((await h.call()).status, 502);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" }, "zz\r\nabc\r\n");
  assert.equal((await h.call()).status, 502, "bad chunk size");
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" }, "10\r\nabc");
  assert.equal((await h.call()).status, 502, "truncated chunk");
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Length": 500 }, "<title>short</title>");
  assert.equal((await h.call()).status, 502, "truncated body");
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Length": "12x" }, "<title>a</title>");
  assert.equal((await h.call()).status, 502, "bad content-length");
});

test("size caps: Content-Length unread, streamed overflow, gzip bomb", async () => {
  const config = { ...DEFAULT_CONFIG, maxPageBytes: 1000 };
  let h = harness(config);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Length": 5_000_000 }, "<title>x</title>");
  let r = await h.call();
  assert.equal(r.status, 422);
  assert.equal(r.body.code, "too_large");
  assert.equal(h.bodyPulled, 0, "body unread");

  h = harness(config);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" },
    Buffer.concat([Buffer.from("5dc\r\n"), Buffer.alloc(1500, "a"), Buffer.from("\r\n0\r\n\r\n")]));
  r = await h.call();
  assert.equal(r.body.code, "too_large");

  h = harness(config);
  h.site["*"] = () => http(200, { "Content-Type": "text/html" }, Buffer.alloc(5000, "a"));
  assert.equal((await h.call()).body.code, "too_large", "EOF-delimited");

  const bomb = zlib.gzipSync(Buffer.from("<title>x</title>" + "a".repeat(200_000)));
  assert.ok(bomb.length < 1000);
  h = harness(config);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip", "Content-Length": bomb.length }, bomb);
  r = await h.call();
  assert.equal(r.status, 422);
  assert.equal(r.body.code, "too_large");
});

test("content type: not_html before the body is read, and sniffing without one", async () => {
  let h = harness();
  h.site["*"] = () => http(200, { "Content-Type": "application/pdf", "Content-Length": 100 }, Buffer.alloc(100));
  let r = await h.call();
  assert.equal(r.status, 422);
  assert.equal(r.body.code, "not_html");
  assert.equal(h.bodyPulled, 0);
  h.site["*"] = () => http(200, { "Content-Type": "application/xhtml+xml" }, "<html><head><title>Xhtml</title></head></html>");
  assert.equal((await h.call()).body.title, "Xhtml");
  h.site["*"] = () => http(200, {}, "  \n<!DOCTYPE HTML><html><head><title>Sniffed</title></head></html>");
  assert.equal((await h.call()).body.title, "Sniffed");
  h.site["*"] = () => http(200, {}, '{"json": true}');
  assert.equal((await h.call()).body.code, "not_html");
  h.site["*"] = () => http(200, { "Content-Type": "image/png" }, PNG);
  assert.equal((await h.call()).body.code, "not_html");
});

test("non-200, malformed and informational replies", async () => {
  const h = harness();
  for (const reply of [http(404, { "Content-Length": 0 }, "", "Not Found"), http(500, {}, "", "Oops"), http(204, {}, "", "No Content"),
    Buffer.from("garbage\r\n\r\n"), Buffer.from("HTTP/2 200\r\n\r\n"), http(200, { "Content-Type": "text/html", " folded": "x" }),
    Buffer.from("HTTP/1.1 200 OK\r\nno colon here\r\n\r\n"), Buffer.alloc(0)]) {
    h.site["*"] = () => reply;
    const r = await h.call();
    assert.equal(r.status, 502);
    assert.equal(r.body.code, "fetch_failed");
  }
  h.site["*"] = () => Buffer.concat([http(100, {}, "", "Continue"), html(ogPage)]);
  assert.equal((await h.call()).status, 200, "1xx is skipped");
  h.site["*"] = () => Buffer.from("HTTP/1.1 200 OK\r\nX: " + "a".repeat(40_000));
  assert.equal((await h.call()).status, 502, "oversized head");
  h.site["*"] = () => http(200, Object.fromEntries(Array.from({ length: 150 }, (_, i) => [`X-${i}`, "v"])));
  assert.equal((await h.call()).status, 502, "too many headers");
});

test("the deadline answers 504 and closes the connection", async () => {
  const config = { ...DEFAULT_CONFIG, deadlineMs: 50 };
  let h = harness(config);
  h.hang = "connect";
  let r = await h.call();
  assert.equal(r.status, 504);
  assert.equal(r.body.code, "timeout");

  h = harness(config);
  h.hang = "read";
  r = await h.call();
  assert.equal(r.status, 504);
  assert.ok(h.closed >= 1, "the open connection is closed by the end of the request");

  h = harness(config);
  h.hang = "resolve";
  assert.equal((await h.call()).status, 504);
  assert.equal(h.connects.length, 0);
});

test("charset decoding: declared, unknown label, invalid UTF-8", async () => {
  const h = harness();
  const withTitle = (bytes, type) => http(200, { "Content-Type": type, "Content-Length": bytes.length }, bytes);
  const latin = Buffer.concat([Buffer.from("<title>Caf"), Buffer.from([0xe9]), Buffer.from("</title>")]);
  h.site["*"] = () => withTitle(latin, "text/html; charset=ISO-8859-1");
  assert.equal((await h.call()).body.title, "Café");
  h.site["*"] = () => withTitle(latin, "text/html");
  assert.equal((await h.call()).body.title, "Café", "invalid UTF-8 falls back to windows-1252");
  h.site["*"] = () => withTitle(Buffer.concat([Buffer.from("<title>Price "), Buffer.from([0x80]), Buffer.from("5</title>")]), "text/html");
  assert.equal((await h.call()).body.title, "Price €5");
  h.site["*"] = () => withTitle(Buffer.from("<title>Café ☃</title>"), 'text/html; charset="no-such-charset"');
  assert.equal((await h.call()).body.title, "Café ☃");
  h.site["*"] = () => withTitle(Buffer.from("<title>Café</title>"), "text/html; charset=utf-8");
  assert.equal((await h.call()).body.title, "Café");
});

test("success shape, favicon sniffing, budget and refusals", async () => {
  const h = harness();
  h.site["*"] = path => path === "/icon-32.png" ? http(200, { "Content-Type": "text/plain", "Content-Length": PNG.length }, PNG) : html(ogPage);
  let r = await h.call();
  assert.equal(r.status, 200);
  assert.deepEqual(r.body, {
    title: "Le Creuset \"Signature\" Casserole – 24cm £A",
    imageURL: "https://shop.example.com/img/pan.jpg",
    price: { amountMinor: 23900, currency: "GBP" },
    icon: { mimeType: "image/png", base64: PNG.toString("base64") },
  });
  assert.equal(h.requests.length, 2);
  assert.match(h.requests[1], /^GET \/icon-32\.png /);
  assert.match(h.requests[1], /\r\nAccept: image\/\*\r\n/);

  // Magic bytes decide, whatever the header says.
  const magic = {
    "image/x-icon": ico([[16, 16]]), "image/gif": gif(16, 16), "image/jpeg": jpeg(16, 16), "image/webp": webpLossy(16, 16),
  };
  for (const [mimeType, bytes] of Object.entries(magic)) {
    h.site["*"] = path => path === "/icon-32.png" ? http(200, { "Content-Type": "image/png" }, bytes) : html(ogPage);
    r = await h.call();
    assert.equal(r.body.icon.mimeType, mimeType);
  }

  // An icon over 256 either way, or with an unreadable header, is dropped; the next candidate is tried.
  for (const big of [png(257, 16), png(30000, 30000), gif(16, 300), jpeg(16, 4000), webpLossy(5000, 16), ico([[16, 16]], png(9000, 9000)), Buffer.concat([png(16, 16).subarray(0, 8), Buffer.alloc(40, 7)])]) {
    h.requests.length = 0;
    h.site["*"] = path => path === "/icon-32.png" ? http(200, { "Content-Type": "image/png" }, big)
      : path === "/favicon.ico" ? http(404, {}, "", "Not Found") : html(ogPage);
    r = await h.call();
    assert.equal(r.status, 200);
    assert.equal(r.body.icon, undefined);
    assert.deepEqual(h.requests.map(q => /^GET (\S+)/.exec(q)[1]), ["/p/1", "/icon-32.png", "/favicon.ico"]);
  }
  // A too-large first icon falls through to a fitting /favicon.ico.
  h.site["*"] = path => path === "/icon-32.png" ? http(200, {}, png(1024, 1024)) : path === "/favicon.ico" ? http(200, {}, ico([[16, 16]])) : html(ogPage);
  assert.equal((await h.call()).body.icon.mimeType, "image/x-icon");

  // SVG (or anything unknown) is skipped; the second try is /favicon.ico, then no icon.
  h.requests.length = 0;
  h.site["*"] = path => path === "/icon-32.png" ? http(200, { "Content-Type": "image/svg+xml" }, '<svg xmlns="http://www.w3.org/2000/svg"/>')
    : path === "/favicon.ico" ? http(404, {}, "", "Not Found") : html(ogPage);
  r = await h.call();
  assert.equal(r.status, 200);
  assert.equal(r.body.icon, undefined);
  assert.deepEqual(h.requests.map(q => /^GET (\S+)/.exec(q)[1]), ["/p/1", "/icon-32.png", "/favicon.ico"]);

  // An icon over 32 KiB is omitted, unread; the favicon.ico fallback can still supply one.
  h.site["*"] = path => path === "/icon-32.png" ? http(200, { "Content-Length": 40_000 }, Buffer.alloc(40_000, 1))
    : path === "/favicon.ico" ? http(200, {}, PNG) : html(ogPage);
  r = await h.call();
  assert.equal(r.body.icon.mimeType, "image/png");
  h.site["*"] = path => path === "/p/1" ? html(ogPage) : http(200, { "Content-Length": 40_000 }, Buffer.alloc(40_000, 1));
  r = await h.call();
  assert.equal(r.body.icon, undefined);
  assert.equal(r.status, 200);

  // An icon redirect to a private host is refused like any hop (and just omits the icon).
  h.site["*"] = path => path === "/p/1" ? html(ogPage) : redirect("https://127.0.0.1/i.png");
  assert.equal((await h.call()).body.icon, undefined);

  // Under 1.5 s left there is no favicon fetch at all.
  const short = harness({ ...DEFAULT_CONFIG, deadlineMs: 1400 });
  assert.equal((await short.call()).status, 200);
  assert.equal(short.requests.length, 1);
});

test("no_preview, and the title falls back to the host", async () => {
  const h = harness();
  h.site["*"] = () => html(page("<meta name='robots' content='noindex'>"));
  const none = await h.call();
  assert.equal(none.status, 422);
  assert.equal(none.body.code, "no_preview");
  h.site["*"] = () => html(page('<meta property="og:image" content="https://cdn.example.com/p.jpg">'));
  h.dns["www.example.co.uk"] = ["93.184.216.34"];
  const r = await h.call({ url: "https://www.example.co.uk/a" });
  assert.equal(r.status, 200);
  assert.equal(r.body.title, "example.co.uk");
  assert.equal(r.body.imageURL, "https://cdn.example.com/p.jpg");
  assert.equal(r.body.price, undefined);
  // A redirect changes the host used for the fallback and for relative image URLs.
  h.site["www.example.co.uk"] = () => redirect("https://m.example.org/landing");
  h.site["m.example.org"] = () => html(page('<meta property="og:image" content="/pic.png">'));
  const moved = await h.call({ url: "https://www.example.co.uk/a" });
  assert.equal(moved.body.title, "m.example.org");
  assert.equal(moved.body.imageURL, "https://m.example.org/pic.png");
});

test("the connection is closed at the moment of abort, not only when the fetch unwinds", async () => {
  let closed = 0;
  let readStarted;
  const started = new Promise(resolve => { readStarted = resolve; });
  const net = {
    async resolve() { return ["93.184.216.34"]; },
    async connect() {
      return {
        close() { closed++; },
        writable: new WritableStream({ write() {} }),
        readable: new ReadableStream({ pull() { readStarted(); return new Promise(() => {}); } }, { highWaterMark: 0 }),
      };
    },
  };
  const controller = new AbortController();
  const result = safeFetch(net, "https://shop.example.com/", { kind: "html", language: "en", maxBytes: 1000, maxRedirects: 3, signal: controller.signal });
  result.catch(() => {});
  await started;
  assert.equal(closed, 0);
  controller.abort();
  assert.equal(closed, 1, "closed synchronously by the abort listener, before any promise settles");
  await assert.rejects(result, error => error instanceof FetchError && error.code === "timeout");
});

test("an unparseable URL is fetch_failed, not a thrown TypeError", async () => {
  const net = { async resolve() { throw new Error("must not resolve"); }, async connect() { throw new Error("must not connect"); } };
  await assert.rejects(
    safeFetch(net, "https://[bad/", { kind: "html", language: "en", maxBytes: 1000, maxRedirects: 3, signal: new AbortController().signal }),
    error => error instanceof FetchError && error.code === "fetch_failed");
  const h = harness();
  const r = await h.call({ url: "https://foo.0x1/" });
  assert.equal(r.status, 422);
  assert.equal(h.reservations, 0);
});

test("a flood of one-byte chunks is refused by wire size, quickly", async () => {
  const config = { ...DEFAULT_CONFIG, maxPageBytes: 200_000 };
  const h = harness(config);
  const flood = Buffer.concat([Buffer.from("1\r\nX\r\n".repeat(100_000)), Buffer.from("0\r\n\r\n")]); // 600 KB on the wire, 100 KB of data
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" }, flood);
  const t = performance.now();
  const r = await h.call();
  assert.equal(r.status, 422);
  assert.equal(r.body.code, "too_large");
  assert.ok(performance.now() - t < 2000);

  // The same data in sane chunks is fine, and many tiny chunks under the wire cap still parse.
  const ok = Buffer.concat([Buffer.from("<title>Ok</title>"), Buffer.alloc(0)]);
  const small = Buffer.concat([Buffer.from("1\r\n<\r\n"), Buffer.from(`${(ok.length - 1).toString(16)}\r\n`), ok.subarray(1), Buffer.from("\r\n0\r\n\r\n")]);
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" }, small);
  assert.equal((await h.call()).body.title, "Ok");

  // 450k one-byte chunks (2.7 MB on the wire, 450 KB of data) are over twice a 1 MiB cap.
  const big = harness({ ...DEFAULT_CONFIG, maxPageBytes: 1024 * 1024 });
  const wire = Buffer.concat([Buffer.from("1\r\nX\r\n".repeat(450_000)), Buffer.from("0\r\n\r\n")]);
  big.site["*"] = () => http(200, { "Content-Type": "text/html", "Transfer-Encoding": "chunked" }, wire);
  const t2 = performance.now();
  const r2 = await big.call();
  assert.equal(r2.body.code, "too_large");
  assert.ok(performance.now() - t2 < 5000);

  // Under a cap big enough to take it, the same flood comes back whole, as one buffer of exactly its data. This
  // replaced a process-RSS bound on "no part per chunk", which moved with whatever else the machine was doing and
  // failed about one run in three; that property rests on bodyStream's coalescing and Sink, by review.
  const net = {
    async resolve() { return ["93.184.216.34"]; },
    async connect() {
      const reply = Buffer.concat([Buffer.from("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nTransfer-Encoding: chunked\r\n\r\n"), wire]);
      return { readable: new ReadableStream({ start(c) { c.enqueue(new Uint8Array(reply)); c.close(); } }), writable: new WritableStream(), close() {} };
    },
  };
  const taken = await safeFetch(net, "https://example.com/", { kind: "html", language: "en", maxBytes: 2 * 1024 * 1024, maxRedirects: 3, signal: new AbortController().signal });
  assert.equal(taken.body.length, 450_000);
  assert.equal(taken.body.buffer.byteLength, 450_000, "one buffer of exactly the data");
});

test("a decompression bomb from one small raw chunk is refused without inflating far past the cap", async () => {
  for (const [name, compress, encoding] of [["gzip", zlib.gzipSync, "gzip"], ["deflate", zlib.deflateSync, "deflate"]]) {
    const bomb = compress(Buffer.alloc(200 * 1024 * 1024, 97));
    assert.ok(bomb.length < 1_000_000, `${name} bomb is ${bomb.length} bytes`);
    const h = harness();
    h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": encoding, "Content-Length": bomb.length }, bomb);
    const t = performance.now();
    const before = process.memoryUsage();
    const r = await h.call();
    assert.equal(r.status, 422, name);
    assert.equal(r.body.code, "too_large", name);
    assert.ok(performance.now() - t < 5000, name);
    const grown = process.memoryUsage().arrayBuffers - before.arrayBuffers;
    assert.ok(grown < 100 * 1024 * 1024, `${name}: ${(grown / 1048576).toFixed(0)} MB of buffers`);
  }
  // A corrupt or truncated stream is fetch_failed; a good one still decodes.
  const good = zlib.gzipSync(Buffer.from("<title>Zipped</title>"));
  const h = harness();
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip" }, good);
  assert.equal((await h.call()).body.title, "Zipped");
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip" }, good.subarray(0, good.length - 6));
  assert.equal((await h.call()).body.code, "fetch_failed");
  h.site["*"] = () => http(200, { "Content-Type": "text/html", "Content-Encoding": "gzip" }, Buffer.from("not gzip at all"));
  assert.equal((await h.call()).body.code, "fetch_failed");
});
