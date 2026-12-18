import assert from "node:assert/strict";
import test from "node:test";
import { readFile, readdir } from "node:fs/promises";

// Imports each actual public entrypoint with Deno.serve captured and every
// credential/network access forbidden.
// A module imports once, so the captured handler is kept for later tests.
const handlers = new Map();
async function entrypoint(name) {
  let handler = handlers.get(name);
  const forbidden = () => { throw new Error(`${name} attempted external work`); };
  const originalFetch = globalThis.fetch;
  globalThis.Deno = { serve: value => { handler = value; }, env: { get: forbidden } };
  globalThis.fetch = forbidden;
  try { if (!handler) await import(`../functions/${name}/index.ts`); } finally { delete globalThis.Deno; globalThis.fetch = originalFetch; }
  assert.equal(typeof handler, "function");
  handlers.set(name, handler);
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

// The website's invite page enforces the same rule (web/src/lib/public-pages.test.ts
// runs these same vectors through it). A repeated token parameter uses the first.
test("legacy join links accept and refuse the invite-token vectors shared with the website", async () => {
  const { accepted, refused } = JSON.parse(await readFile(new URL("./invite-token-vectors.json", import.meta.url), "utf8"));
  const handler = await entrypoint("join");
  const location = async query => (await handler(new Request(`https://example.supabase.co/functions/v1/join${query}`))).headers.get("Location");
  for (const token of accepted) assert.equal(await location(`?token=${encodeURIComponent(token)}`), `https://clearl1st.mwbm.io/join?token=${encodeURIComponent(token)}`, token);
  for (const token of refused) assert.equal(await location(`?token=${encodeURIComponent(token)}`), "https://clearl1st.mwbm.io/join", token);
  assert.equal(await location("?token=first&token=second"), "https://clearl1st.mwbm.io/join?token=first");
  assert.equal(await location("?token=%3Cx%3E&token=second"), "https://clearl1st.mwbm.io/join");
});

// Every function folder is deployed with a config.toml block, so a new function
// can't ship on the defaults, and only the functions that must be public skip the JWT check.
test("config.toml has a [functions.<name>] block for every function, and only join, delete-account, inbox-ingest (capture-key auth in code) and inbox-worker (shared-secret auth in code) skip verify_jwt", async () => {
  const config = await readFile(new URL("../config.toml", import.meta.url), "utf8");
  const blocks = new Map([...config.matchAll(/^\[functions\.([\w-]+)\]\s*\n((?:(?!\[).*\n?)*)/gm)].map(m => [m[1], m[2]]));
  const folders = (await readdir(new URL("../functions/", import.meta.url), { withFileTypes: true }))
    .filter(entry => entry.isDirectory() && !entry.name.startsWith("_")).map(entry => entry.name);
  assert.deepEqual([...blocks.keys()].sort(), folders.sort());
  const jwtOff = [];
  for (const [name, body] of blocks) {
    const setting = body.match(/^verify_jwt\s*=\s*(true|false)\b/m)?.[1];
    assert.ok(setting, `${name} sets verify_jwt explicitly`);
    if (setting === "false") jwtOff.push(name);
  }
  assert.deepEqual(jwtOff.sort(), ["delete-account", "inbox-ingest", "inbox-worker", "join"]);
});
