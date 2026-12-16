// The trip-ai test harness: the real handler and store over the AI trip fixture's PGlite database, as the Edge
// function runs them, with every network call forbidden and console output recorded. Not a test file itself.
import { createTripAIHandler } from "../functions/trip-ai/handler.ts";
import { ideasOnlyPlanner } from "../functions/trip-ai/generate.ts";
import { supabaseTripAIStore } from "../functions/trip-ai/store.ts";
import { tripAiFixture } from "./trip-ai-fixture.mjs";

/** The bearer token the fake Auth maps to [uid]. */
export const jwtOf = uid => `jwt-${uid}`;

/**
 * The fixture's database as the Edge function's ServiceClient sees it through supabase-js and PostgREST: getUser maps
 * jwtOf(uid) to that user while their Auth row exists; rpc calls public.<fn> as the service role with named arguments
 * typed as the function declares them (JSON for json/jsonb, a Postgres array for arrays), and answers PostgREST's
 * {data, error: {code, message, details, hint}}. Records every call in [calls].
 */
export function pgServiceClient(f) {
  const calls = [];
  const types = new Map();
  const argTypes = async fn => {
    if (!types.has(fn)) {
      const { rows } = await f.db.query(`SELECT a.name, format_type(a.type, NULL) AS type
        FROM pg_proc p CROSS JOIN LATERAL unnest(p.proargnames, p.proargtypes::oid[]) a(name, type)
        WHERE p.pronamespace = 'public'::regnamespace AND p.proname = $1`, [fn]);
      types.set(fn, Object.fromEntries(rows.map(r => [r.name, r.type])));
    }
    return types.get(fn);
  };
  return {
    calls,
    async getUser(jwt) {
      calls.push(["getUser"]);
      const uid = /^jwt-([0-9a-f-]{36})$/.exec(jwt)?.[1];
      const found = uid && (await f.db.query("SELECT 1 FROM auth.users WHERE id = $1", [uid])).rows.length;
      return found ? { data: { user: { id: uid } }, error: null } : { data: { user: null }, error: { message: "invalid JWT" } };
    },
    async rpc(fn, args) {
      calls.push(["rpc", fn]);
      const t = await argTypes(fn);
      const names = Object.keys(args);
      const values = names.map(n => {
        const v = args[n];
        if (v === null || v === undefined) return null;
        if (t[n] === "jsonb" || t[n] === "json") return JSON.stringify(v);
        if (t[n]?.endsWith("[]")) return `{${v.join(",")}}`;
        return v;
      });
      const sql = `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}::${t[n] ?? "text"}`).join(", ")}) AS r`;
      try {
        return { data: (await f.service(sql, values))[0].r, error: null };
      } catch (e) {
        return { data: null, error: { code: e.code, message: e.message, details: e.detail ?? null, hint: e.hint ?? null } };
      }
    },
  };
}

/** Records console output while [fn] runs; the lines, each argument stringified. */
export async function consoleOf(fn) {
  const lines = [];
  const saved = {};
  for (const level of ["log", "info", "warn", "error", "debug", "trace"]) {
    saved[level] = console[level];
    console[level] = (...args) => lines.push(args.map(a => a instanceof Error ? `${a.name}: ${a.message}\n${a.stack}` : typeof a === "string" ? a : JSON.stringify(a)).join(" "));
  }
  try { await fn(); } finally { Object.assign(console, saved); }
  return lines;
}

/** A model stage that proposes one candidate per scope stop (or [make]'s), recording its inputs. */
export function fakeGenerator(make = null) {
  const g = { inputs: [], before: null };
  g.candidates = async (input, signal) => {
    g.inputs.push(input);
    if (g.before) await g.before(input, signal);
    const candidates = make ? make(input) : input.scope.listIds.map((listId, i) => ({ listId, name: `Idea ${i + 1}`, query: `idea ${i + 1}`,
      category: "culture", durationMinutes: 90, reason: "Close to your stop" }));
    return { candidates, usage: { model: "claude-sonnet-5-5", inputTokens: 1000, outputTokens: 200, latencyMs: 1234 } };
  };
  return g;
}

/**
 * The handler under test on the AI trip fixture with generation switched on. Options: configured (the secrets),
 * generator (the model stage; null as in production until B4), planner. h.send(uid, body) posts as [uid] (null: no
 * Authorization); background generations wait until h.settle() runs them; h.skew moves the handler's clock.
 */
export async function edgeFixture({ configured = true, generator = fakeGenerator(), planner = ideasOnlyPlanner, flag = "on" } = {}) {
  const f = await tripAiFixture();
  await f.db.query("UPDATE clearlist_trip_ai_settings SET generation = $1", [flag]);
  const client = pgServiceClient(f);
  const store = supabaseTripAIStore(client);
  const tasks = [];
  const h = { ...f, client, store, tasks, skew: 0, generator };
  const forbidden = () => { throw new Error("trip-ai made a network call"); };
  h.handler = createTripAIHandler(store, configured ? { anthropicKey: "test-only", maps: { teamID: "T", keyID: "K", privateKey: "P" } }
    : { anthropicKey: "", maps: null }, {
    fetcher: forbidden, now: () => Date.now() + h.skew, background: start => { tasks.push(start); },
    apple: { user: forbidden, reserve: forbidden, cacheGet: forbidden, cachePut: forbidden }, cacheKey: forbidden,
    generator, planner,
  });
  h.request = (uid, body, { method = "POST", auth } = {}) => new Request("https://edge.test/functions/v1/trip-ai", {
    method, headers: auth !== undefined ? (auth === null ? {} : { Authorization: auth }) : uid ? { Authorization: `Bearer ${jwtOf(uid)}` } : {},
    ...(method === "GET" ? {} : { body: typeof body === "string" ? body : JSON.stringify(body) }),
  });
  /** Posts [body] as [uid]: {status, body, headers}. */
  h.send = async (uid, body, opts) => {
    const realFetch = globalThis.fetch;
    globalThis.fetch = forbidden;
    try {
      const res = await h.handler(h.request(uid, body, opts));
      const text = await res.text();
      return { status: res.status, body: text ? JSON.parse(text) : null, headers: res.headers };
    } finally { globalThis.fetch = realFetch; }
  };
  /** Runs the generations the handler started, one after another (PGlite is one connection). */
  h.settle = async () => { while (tasks.length) await tasks.shift()(); };
  return h;
}
