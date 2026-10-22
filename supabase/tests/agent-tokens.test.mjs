import assert from "node:assert/strict";
import test from "node:test";
import { isAgentToken, tokenClaims } from "../functions/_shared/jwt.ts";
import { supabaseReceiptStore } from "../functions/parse-receipt/handler.ts";
import { supabaseNotifyStore } from "../functions/list-notify/handler.ts";

// Tokens Supabase's OAuth server issues to a person's own AI app (client_id
// claim) reach Clearlist only through the mcp function: the app-only
// functions treat them as signed out without asking Auth.
const jwt = claims => ["header", Buffer.from(JSON.stringify(claims)).toString("base64url"), "signature"].join(".");
const agent = jwt({ sub: "user-1", role: "authenticated", client_id: "claude", session_id: "s" });
const app = jwt({ sub: "user-1", role: "authenticated", session_id: "s" });

test("agent tokens are recognised by their client_id claim", () => {
  assert.equal(isAgentToken(agent), true);
  assert.equal(isAgentToken(app), false);
  assert.equal(isAgentToken("not-a-jwt"), false);
  assert.equal(isAgentToken(jwt({ client_id: "" })), false);
  assert.deepEqual(tokenClaims(jwt({ sub: "ü-ñ", exp: 1 })), { sub: "ü-ñ", exp: 1 });
  assert.equal(tokenClaims("a.%%%.c"), null);
  assert.equal(tokenClaims(`a.${Buffer.from("[1]").toString("base64url")}.c`), null);
});

test("receipt scanning and shared-list alerts refuse agent tokens before asking Auth", async () => {
  for (const store of [supabaseReceiptStore, supabaseNotifyStore]) {
    let asked = 0;
    const client = { getUser: async () => { asked++; return { data: { user: { id: "user-1" } }, error: null }; }, rpc: async () => ({}) };
    assert.equal(await store(client).user(agent), null);
    assert.equal(asked, 0);
    assert.deepEqual(await store(client).user(app), { id: "user-1" });
  }
});
