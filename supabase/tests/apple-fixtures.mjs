// Shared harness for the places and weather handler tests: a recording AppleStore, a P-256 test key, JWT
// verification, and request helpers. Nothing here reaches a network.
import assert from "node:assert/strict";
import { cacheKeyer } from "../functions/_shared/apple.ts";

export const allowed = { allowed: true, reason: null, retry_after: null };

/** A P-256 key pair: the private half as PKCS#8 PEM (what the secrets hold), the public half to verify with. */
export async function testKey() {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", pair.privateKey)).toString("base64");
  const pem = `-----BEGIN PRIVATE KEY-----\n${pkcs8.match(/.{1,64}/g).join("\n")}\n-----END PRIVATE KEY-----`;
  return { pem, publicKey: pair.publicKey };
}

/** Header, claims and signature check of a compact ES256 JWT. */
export async function verifyJwt(jwt, publicKey) {
  const [h, c, s] = jwt.split(".");
  const signature = Buffer.from(s, "base64url");
  assert.equal(signature.length, 64);
  const ok = await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, publicKey, signature, new TextEncoder().encode(`${h}.${c}`));
  assert.ok(ok, "signature verifies");
  return { header: JSON.parse(Buffer.from(h, "base64url")), claims: JSON.parse(Buffer.from(c, "base64url")) };
}

/** A recording store. `cache` is a Map of key -> value (null is a negative entry); puts are kept in `puts`.
 *  With `now` set (a clock in ms), it honours TTLs as the table does: a put's row expires `ttl` seconds after `now()`
 *  (without the table's 10-minute rounding) and a read reports the seconds left; without it, rows never expire and
 *  report a day left. `reserve` is a Reservation, an Error to throw, or a function (id, service, cost) -> either. */
export function makeStore() {
  const s = {
    reservations: [], reserve: allowed, cache: new Map(), expiry: new Map(), now: null, puts: [], gets: [],
    getThrows: false, putThrows: false,
    async user(jwt) { return jwt === "test" ? { id: "user-1" } : jwt === "other" ? { id: "user-2" } : null; },
    async reserve_(id, service, cost) {
      s.reservations.push({ id, service, cost });
      const q = typeof s.reserve === "function" ? s.reserve(id, service, cost) : s.reserve;
      if (q instanceof Error) throw q;
      return q;
    },
    async cacheGet(keys) {
      s.gets.push(keys);
      if (s.getThrows) throw s.getThrows instanceof Error ? s.getThrows : new Error("cache read failed");
      const out = {};
      for (const k of keys) {
        if (!s.cache.has(k)) continue;
        const expires = s.now ? s.expiry.get(k) : undefined;
        if (expires !== undefined && expires <= s.now()) continue;
        out[k] = { value: s.cache.get(k), ttl: expires === undefined ? 86400 : Math.ceil((expires - s.now()) / 1000) };
      }
      return out;
    },
    async cachePut(entries) {
      if (s.putThrows) throw s.putThrows instanceof Error ? s.putThrows : new Error("cache write failed");
      s.puts.push(...entries);
      for (const e of entries) {
        s.cache.set(e.key, e.value);
        if (s.now) s.expiry.set(e.key, s.now() + e.ttl * 1000);
      }
    },
  };
  s.reserve = allowed;
  const store = { user: s.user, reserve: s.reserve_, cacheGet: s.cacheGet, cachePut: s.cachePut };
  return { state: s, store };
}

/** The cache keyer the handler tests use, and the one a different deployment would use. */
export const TEST_SECRET = "test-cache-key-secret";
export const testKeys = cacheKeyer(TEST_SECRET, "");

export const post = (body, { jwt = "test", raw } = {}) => new Request("https://edge.test/fn", {
  method: "POST",
  headers: { "Content-Type": "application/json", ...(jwt ? { Authorization: `Bearer ${jwt}` } : {}) },
  body: raw ?? JSON.stringify(body),
});

export const reply = (status, body, headers = {}) =>
  new Response(typeof body === "string" ? body : JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });

/** A fetch that never answers until its signal aborts. */
export const hang = (_url, init) => new Promise((_, reject) => {
  init?.signal?.addEventListener("abort", () => reject(init.signal.reason));
});
