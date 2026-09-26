import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

const source = await readFile(new URL("./cloudflare-worker.js", import.meta.url), "utf8");
const { default: worker } = await import(`data:text/javascript;base64,${Buffer.from(source).toString("base64")}`);

test("rotating device identifiers cannot reach the paid provider", async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = () => { throw new Error("Retired proxy must not make outbound requests"); };
  try {
    const env = new Proxy({}, { get() { throw new Error("Retired proxy must not read secrets or KV"); } });
    const responses = await Promise.all(Array.from({ length: 40 }, (_, i) => worker.fetch(
      new Request("https://example.test/scan-receipt", {
        method: "POST",
        body: JSON.stringify({ imageBase64: "aGVsbG8=", deviceToken: `attacker-${i}` }),
      }), env,
    )));
    for (const response of responses) {
      assert.equal(response.status, 410);
      assert.match((await response.json()).error, /Sign in/);
      assert.equal(response.headers.get("Cache-Control"), "no-store");
    }
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test("malformed bodies and bearer tokens cannot reactivate the retired route", async () => {
  const response = await worker.fetch(new Request("https://example.test/scan-receipt", {
    method: "POST", body: "{", headers: { Authorization: "Bearer untrusted" },
  }));
  assert.equal(response.status, 410);
});

test("preflight works and unrelated methods/paths remain unavailable", async () => {
  assert.equal((await worker.fetch(new Request("https://example.test/scan-receipt", { method: "OPTIONS" }))).status, 204);
  assert.equal((await worker.fetch(new Request("https://example.test/scan-receipt"))).status, 404);
  assert.equal((await worker.fetch(new Request("https://example.test/other", { method: "POST" }))).status, 404);
});
