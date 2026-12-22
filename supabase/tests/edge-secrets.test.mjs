import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { register } from "node:module";
import test from "node:test";

// BE-T16: each live index.ts, imported with Deno.serve captured, builds its handler from exactly its documented
// secrets. Deno.env is a stub that answers only the names a test sets; supabase-js is replaced by a recording stub
// through a module hook, so no secret is read and nothing is called. A typo in an env name (MAPS_KEY_ID written
// MAP_KEY_ID) can't pass: the documented names are set, the typo'd one reads as unset, and the handler stays unconfigured.
const SUPABASE_JS = "https://esm.sh/@supabase/supabase-js@2.117.2";
register("data:text/javascript," + encodeURIComponent(`
  export async function resolve(specifier, context, next) {
    if (specifier === ${JSON.stringify(SUPABASE_JS)}) return { url: "stub:supabase-js", shortCircuit: true };
    return next(specifier, context);
  }
  export async function load(url, context, next) {
    if (url === "stub:supabase-js") return { format: "module", shortCircuit: true, source: "export const createClient = (...args) => globalThis.__supabaseStub(...args);" };
    return next(url, context);
  }`));

const clients = [];
const calls = [];
/** What an RPC answers, for a test that needs more than null. */
const answers = {};
globalThis.__supabaseStub = (url, key, options) => {
  clients.push({ url, key, options });
  return {
    auth: { getUser: async jwt => { calls.push(["getUser", jwt]); return { data: { user: { id: "00000000-0000-4000-8000-000000000001" } }, error: null }; } },
    rpc: async fn => { calls.push(["rpc", fn]); return { data: answers[fn] ?? null, error: null }; },
    from: table => { calls.push(["from", table]); throw new Error("no table access in this test"); },
    storage: { from: bucket => { calls.push(["storage", bucket]); throw new Error("no storage access in this test"); } },
  };
};

const forbidden = () => { throw new Error("an entrypoint attempted a network call"); };
let imports = 0;
/** Imports `<name>/index.ts` with only [env] set; its handler, and the names it read. */
async function boot(name, env = {}) {
  let handler;
  const reads = [];
  globalThis.Deno = { env: { get: key => { reads.push(key); return Object.hasOwn(env, key) ? env[key] : undefined; } }, serve: value => { handler = value; } };
  const realFetch = globalThis.fetch;
  globalThis.fetch = forbidden;
  try { await import(`../functions/${name}/index.ts?boot=${++imports}`); }
  finally { delete globalThis.Deno; globalThis.fetch = realFetch; }
  assert.equal(typeof handler, "function", `${name} registers a handler`);
  return { reads: [...new Set(reads)].sort(), handler, send: async (body, auth = "Bearer session") => {
    globalThis.fetch = forbidden;
    try { return await handler(new Request(`https://edge.test/${name}`, { method: "POST", headers: auth ? { Authorization: auth } : {}, body })); }
    finally { globalThis.fetch = realFetch; }
  } };
}
const setTo = names => Object.fromEntries(names.map(n => [n, `value-of-${n}`]));
const without = (names, drop) => names.filter(n => n !== drop);

// What each function documents (its index.ts header, README or ROLLOUT.md). Optional names are marked.
const SECRETS = {
  fx: { required: [], optional: [] },
  "link-preview": { required: [], optional: [] },
  "parse-receipt": { required: ["ANTHROPIC_API_KEY"], optional: [] },
  "list-notify": {
    required: [], optional: ["PUSH_LEGACY_PLAINTEXT"],
    apns: ["APNS_TEAM_ID", "APNS_KEY_ID", "APNS_PRIVATE_KEY", "APNS_BUNDLE_ID"], fcm: ["FCM_PROJECT_ID", "FCM_CLIENT_EMAIL", "FCM_PRIVATE_KEY"],
  },
  places: { required: ["APPLE_TEAM_ID", "MAPS_KEY_ID", "MAPS_PRIVATE_KEY"], optional: ["CACHE_KEY_SECRET", "SUPABASE_SERVICE_ROLE_KEY"] },
  "trip-ai": { required: ["ANTHROPIC_API_KEY", "APPLE_TEAM_ID", "MAPS_KEY_ID", "MAPS_PRIVATE_KEY"], optional: ["CACHE_KEY_SECRET", "SUPABASE_SERVICE_ROLE_KEY"] },
  weather: { required: ["APPLE_TEAM_ID", "WEATHERKIT_SERVICE_ID", "WEATHERKIT_KEY_ID", "WEATHERKIT_PRIVATE_KEY"], optional: ["WEATHERKIT_TYPICAL", "CACHE_KEY_SECRET", "SUPABASE_SERVICE_ROLE_KEY"] },
  "delete-account": {
    required: [], optional: [],
    all: ["APPLE_CLIENT_ID", "APPLE_SERVICES_ID", "GOOGLE_CLIENT_IDS", "APPLE_TEAM_ID", "APPLE_KEY_ID", "APPLE_PRIVATE_KEY", "APPLE_CLIENT_SECRET"],
  },
  // The platform sets the two SUPABASE_ names; the caller's own client is built from them.
  assistant: { required: ["ANTHROPIC_API_KEY", "ASSISTANT_APPROVAL_KEY", "SUPABASE_ANON_KEY", "SUPABASE_URL"], optional: ["ASSISTANT_SECOND_READING"] },
};
const named = s => [...s.required, ...s.optional, ...(s.apns ?? []), ...(s.fcm ?? []), ...(s.all ?? [])].sort();

test("the shared service client is built from SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY, with no session kept", async () => {
  const env = { SUPABASE_URL: "https://project.test", SUPABASE_SERVICE_ROLE_KEY: "service-key" };
  globalThis.Deno = { env: { get: key => env[key] } };
  try { await import("../functions/_shared/supabase.ts"); } finally { delete globalThis.Deno; }
  assert.deepEqual(clients, [{ url: "https://project.test", key: "service-key", options: { auth: { persistSession: false, autoRefreshToken: false } } }]);
});

test("each entrypoint reads exactly the secrets it documents, and nothing else", async () => {
  for (const [name, secrets] of Object.entries(SECRETS)) {
    const { reads } = await boot(name, setTo(named(secrets)));
    assert.deepEqual(reads, named(secrets), name);
  }
});

test("every secret an entrypoint reads is documented in ROLLOUT.md or the function's own header or README", async () => {
  const rollout = await readFile(new URL("../ROLLOUT.md", import.meta.url), "utf8");
  for (const [name, secrets] of Object.entries(SECRETS)) {
    const own = (await Promise.all(["index.ts", "README.md"].map(file => readFile(new URL(`../functions/${name}/${file}`, import.meta.url), "utf8").catch(() => "")))).join("\n");
    for (const secret of named(secrets)) assert.ok(rollout.includes(secret) || own.includes(secret), `${name}: ${secret} is documented`);
  }
});

test("loading an entrypoint builds no second service client and calls nothing", async () => {
  const before = clients.length;
  for (const name of Object.keys(SECRETS)) await boot(name, {});
  assert.equal(clients.length, before);
  assert.deepEqual(calls, []);
});

for (const [name, other] of [["places", "maps_unconfigured"], ["weather", "weather_unconfigured"]]) {
  test(`${name}: unconfigured answers 503 ${other} after authentication, with nothing read or reserved`, async () => {
    const { required } = SECRETS[name];
    for (const env of [{}, ...required.map(drop => setTo(without(required, drop)))]) {
      const h = await boot(name, env);
      calls.length = 0;
      const res = await h.send("{}");
      assert.equal(res.status, 503, JSON.stringify(Object.keys(env)));
      const json = await res.json();
      assert.equal(json.code, other);
      assert.equal(res.headers.get("Retry-After"), "21600");
      assert.deepEqual(calls, [["getUser", "session"]], "the caller was identified and nothing else was asked of the store");
    }
    // Without a session it is a plain 401: configuration is not revealed to the unauthenticated.
    const h = await boot(name, {});
    assert.deepEqual([(await h.send("{}", null)).status, (await (await h.send("{}", null)).json())], [401, { error: "Missing or malformed Authorization header" }]);
  });

  test(`${name}: with its documented secrets set the request is read (not a 503)`, async () => {
    const h = await boot(name, setTo(SECRETS[name].required));
    const res = await h.send("not json");
    assert.equal(res.status, 400);
    assert.equal((await res.json()).code, "invalid_body");
  });
}

test("trip-ai: unconfigured answers 503 generation_unavailable after authentication, with nothing read; with its secrets set the request goes on", async () => {
  const { required } = SECRETS["trip-ai"];
  const consent = JSON.stringify({ op: "consent", tripId: "00000000-0000-4000-8000-000000000010", mode: "once" });
  for (const env of [{}, ...required.map(drop => setTo(without(required, drop)))]) {
    const h = await boot("trip-ai", env);
    calls.length = 0;
    const res = await h.send(consent);
    assert.equal(res.status, 503, JSON.stringify(Object.keys(env)));
    const json = await res.json();
    assert.deepEqual([json.code, json.retryAfter, res.headers.get("Retry-After")], ["generation_unavailable", 21600, "21600"]);
    assert.deepEqual(calls, [["getUser", "session"]], "the caller was identified and nothing else was asked of the store");
  }
  // Without a session it is a plain 401: configuration is not revealed to the unauthenticated.
  assert.deepEqual(await (await (await boot("trip-ai", {})).send(consent, null)).json(), { error: "Missing or malformed Authorization header" });
  // Set: a bad body is read and refused, and a consent reaches the database.
  const set = await boot("trip-ai", setTo(required));
  const bad = await set.send("not json");
  assert.deepEqual([bad.status, (await bad.json()).code], [400, "invalid_body"]);
  calls.length = 0;
  await set.send(consent);
  assert.deepEqual(calls, [["getUser", "session"], ["rpc", "clearlist_trip_ai_open_run"]]);
  // The model stage is wired from ANTHROPIC_API_KEY: generate goes on to the database instead of answering 503.
  calls.length = 0;
  const generate = await set.send(JSON.stringify({ op: "generate", tripId: "00000000-0000-4000-8000-000000000010", runId: "00000000-0000-4000-8000-000000000011",
    preferences: { interests: ["food"], transport: ["walk"], pace: "relaxed", budget: "low", startHour: 9, endHour: 18, maxWalkMinutes: 60, avoid: [],
      needs: { children: false, stepFree: false, meals: false } } }));
  assert.notEqual(generate.status, 503);
  assert.deepEqual(calls, [["getUser", "session"], ["rpc", "clearlist_trip_ai_prepare"]]);
});

test("assistant: with any secret missing, or a short signing key, Ask is not there, whatever the database says", async () => {
  const { required } = SECRETS.assistant;
  const long = names => ({ ...setTo(names), ...(names.includes("ASSISTANT_APPROVAL_KEY") ? { ASSISTANT_APPROVAL_KEY: "a-made-up-signing-key-of-32-characters-or-more" } : {}) });
  answers.clearlist_ai_feature_status = { available: true, consent: true, consent_version: 1, rate_limited: false };
  try {
    for (const env of [{}, ...required.map(drop => long(without(required, drop))), setTo(required)]) {
      const h = await boot("assistant", env);
      calls.length = 0;
      assert.deepEqual(await (await h.send(JSON.stringify({ op: "status" }))).json(), { v: 1, available: false, consent: true, consent_version: 1 }, JSON.stringify(Object.keys(env)));
      const res = await h.send(JSON.stringify({ op: "ask", request: {}, picked: [] }));
      assert.deepEqual([res.status, (await res.json()).code], [403, "ask_unavailable"]);
      assert.deepEqual(calls, [["getUser", "session"], ["rpc", "clearlist_ai_feature_status"], ["getUser", "session"], ["rpc", "clearlist_ai_feature_status"]], "nothing was reserved or read");
    }
    const h = await boot("assistant", long(required));
    assert.equal((await (await h.send(JSON.stringify({ op: "status" }))).json()).available, true);
    assert.equal((await h.send(JSON.stringify({ op: "ask", request: {}, picked: [] }))).status, 422, "configured: the request is read");
  } finally { delete answers.clearlist_ai_feature_status; }
});

test("list-notify: push is unconfigured unless APNs or FCM has every one of its secrets", async () => {
  const { apns, fcm } = SECRETS["list-notify"];
  const unset = [{}, ...apns.map(drop => setTo(without(apns, drop))), ...fcm.map(drop => setTo(without(fcm, drop))),
    ...apns.flatMap(a => fcm.map(f => setTo([...without(apns, a), ...without(fcm, f)])))];
  for (const env of unset) {
    const res = await (await boot("list-notify", env)).send("{}");
    assert.equal(res.status, 503, JSON.stringify(Object.keys(env)));
    assert.equal((await res.json()).code, "push_unconfigured");
  }
  for (const env of [setTo(apns), setTo(fcm), setTo([...apns, ...fcm])]) {
    const res = await (await boot("list-notify", env)).send("not json");
    assert.equal(res.status, 400);
    assert.deepEqual(await res.json(), { error: "Invalid notification request" });
  }
});

test("parse-receipt: ANTHROPIC_API_KEY unset is a 500 naming it, only for a valid request and before any reservation; set, the request goes on", async () => {
  const valid = JSON.stringify({ ocrText: "Milk 1.75" });
  const missing = await boot("parse-receipt", {});
  assert.equal((await missing.send("{}")).status, 422, "a bad request is refused before the key matters");
  calls.length = 0;
  const unset = await missing.send(valid);
  assert.deepEqual([unset.status, await unset.json()], [500, { error: "ANTHROPIC_API_KEY is not configured on the server" }]);
  assert.deepEqual(calls, [["getUser", "session"]], "no scan was reserved");
  calls.length = 0;
  const set = await (await boot("parse-receipt", { ANTHROPIC_API_KEY: "key" })).send(valid);
  assert.ok(!(await set.text()).includes("ANTHROPIC_API_KEY"));
  assert.deepEqual(calls.map(c => c[0]), ["getUser", "rpc"], "the key set, the scan was reserved");
});

test("fx and link-preview take no secret of their own: an unauthenticated call is a 401, and GET is a 405", async () => {
  for (const name of ["fx", "link-preview"]) {
    const h = await boot(name, {});
    assert.equal((await h.send("{}", null)).status, 401, name);
    const get = await h.handler(new Request(`https://edge.test/${name}`, { method: "GET" }));
    assert.equal(get.status, 405, name);
  }
});
