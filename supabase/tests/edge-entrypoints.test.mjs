import assert from "node:assert/strict";
import test from "node:test";

// Imports each actual public entrypoint with Deno.serve captured and every
// credential/network access forbidden.
async function entrypoint(name) {
  let handler;
  const forbidden = () => { throw new Error(`${name} attempted external work`); };
  const originalFetch = globalThis.fetch;
  globalThis.Deno = { serve: value => { handler = value; }, env: { get: forbidden } };
  globalThis.fetch = forbidden;
  try { await import(`../functions/${name}/index.ts`); } finally { delete globalThis.Deno; globalThis.fetch = originalFetch; }
  assert.equal(typeof handler, "function");
  return async request => {
    globalThis.fetch = forbidden;
    try { return await handler(request); } finally { globalThis.fetch = originalFetch; }
  };
}

for (const name of ["parse-natural-language", "collab-notify"]) {
  test(`${name} actual entrypoint rejects all requests without external work`, async () => {
    const handler = await entrypoint(name);
    for (const method of ["POST", "GET", "OPTIONS", "DELETE"]) {
      for (const authorized of [false, true]) {
        const request = new Request(`https://example.test/${name}`, {
          method, headers: authorized ? { Authorization: "Bearer old-session" } : {},
          ...(method === "POST" ? { body: "invalid JSON" } : {}),
        });
        const result = await handler(request);
        assert.equal(result.status, 410);
        assert.equal(result.headers.get("Cache-Control"), "no-store");
        assert.match((await result.json()).error, /retired/);
        assert.equal(request.bodyUsed, false);
      }
    }
  });
}

test("legacy join links only redirect to the website invite page", async () => {
  const handler = await entrypoint("join");
  const location = async (query, method = "GET") => {
    const result = await handler(new Request(`https://example.supabase.co/functions/v1/join${query}`, { method }));
    assert.equal(result.status, 302);
    assert.equal(result.headers.get("Cache-Control"), "no-store");
    assert.equal(result.headers.get("Referrer-Policy"), "no-referrer");
    assert.equal(await result.text(), "");
    return result.headers.get("Location");
  };
  assert.equal(await location("?token=abc_DEF-123"), "https://clearl1st.mwbm.io/join?token=abc_DEF-123");
  assert.equal(await location("?token=%20abc123%20&format=json"), "https://clearl1st.mwbm.io/join?token=abc123");
  // Missing, malformed or oversized tokens land on the page's "incomplete" state.
  for (const query of ["", "?token=", "?token=a%20b", "?token=%3Cscript%3E", `?token=${"a".repeat(201)}`, "?token=x%26next%3Dhttps://evil.test"]) {
    assert.equal(await location(query), "https://clearl1st.mwbm.io/join", query);
  }
  assert.equal(await location("?token=abc", "HEAD"), "https://clearl1st.mwbm.io/join?token=abc");
});
