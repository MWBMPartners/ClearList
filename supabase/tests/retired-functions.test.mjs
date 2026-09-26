import assert from "node:assert/strict";
import test from "node:test";
import { readFile } from "node:fs/promises";
import { stripTypeScriptTypes } from "node:module";
import vm from "node:vm";

for (const name of ["parse-natural-language", "collab-notify"]) {
  test(`${name} actual entrypoint rejects all requests without external work`, async () => {
    const source = await readFile(new URL(`../functions/${name}/index.ts`, import.meta.url), "utf8");
    let handler;
    const forbidden = () => { throw new Error("Retired function attempted external work"); };
    vm.runInNewContext(stripTypeScriptTypes(source), {
      Response, Request, fetch: forbidden,
      Deno: { serve: value => { handler = value; }, env: { get: forbidden } },
    });
    assert.equal(typeof handler, "function");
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
