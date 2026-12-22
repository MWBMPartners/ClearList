// A made-up ClearList, whole: every migration in an embedded Postgres, the real ingest, inbox and worker code, and originals
// kept in a local folder. It is what the server (server.mjs) shows the simulator and what the runner (run.mjs) drives.
// Nothing here can reach the live project: the only way out is the model function it is given (ways.mjs).

import { createHash, randomUUID } from "node:crypto";
import { mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { createInboxApiHandler } from "../../functions/inbox-api/handler.ts";
import { createIngestHandler } from "../../functions/inbox-ingest/handler.ts";
import { runInstant } from "../../functions/inbox-worker/pipeline.ts";
import { WorkerStore } from "../../functions/inbox-worker/store.ts";
import { createModelClient } from "../../functions/_shared/inbox/model.ts";
import { configureRefKey } from "../../functions/_shared/inbox/reconcile.ts";
import { supabaseInboxStorage } from "../../functions/_shared/inbox/storage.ts";
import { diskDb } from "../../tests/schema-fixture.mjs";
import { asRole, catalog, errorResponse, rest, serviceRpc } from "./rest.mjs";

/** At most this many imports are read at once, and so at most this many model calls. */
export const AT_ONCE = 4;
const PREFIX = "live-test.";
/** The made-up session of a made-up person. The app is given the id only. */
export const tokenOf = (id) => `${PREFIX}${id}`;

/** An id that is the same on every run, from any words. */
export function idOf(...words) {
  const h = createHash("sha256").update(words.join("\u0000")).digest("hex");
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-4${h.slice(13, 16)}-8${h.slice(17, 20)}-${h.slice(20, 32)}`;
}

/** What the apps call for lists, groups, projects, trips, settings and the inbox. Everything else answers as a server that
 *  doesn't have it, which both apps already handle. */
const TABLES = new Set(["clearlist_profiles", "grocery_lists", "list_items", "list_shares", "share_invites", "list_activity", "list_rsvps", "plan_votes"]);
const FUNCTIONS = /^(?:inbox_[a-z0-9_]+|clearlist_(?:group|project)_[a-z_]+|clearlist_(?:list_members|set_member_role|remove_member|leave_list|transfer_ownership|set_list_rules|review_ticks|item_history|restore_items|empty_item_history|notification_prefs|set_notification_prefs|set_list_muted|set_rsvp|set_plan_vote|create_join_code|redeem_join_code|backup_prune|scan_balance|linked_recipes|payment_links|account_active)|accept_invite|preview_invite|set_display_name)$/;
const ALLOWED = { tables: (t) => TABLES.has(t), functions: (f) => FUNCTIONS.test(f) };

/** The switches of this world. `lanes:task` stays off, or a receipt could wait for the overnight batch: every call here is
 *  a standard one. `pause:*` and the notifications stay off too. */
const FLAG_ON = (key) => ["ingest", "ai", "destinations", "universal"].includes(key) || /^(?:channel|domain):/.test(key);

// ---------------------------------------------------------------- originals

/** The slice of supabase-js Storage the inbox uses, over a folder. The bucket's own limits apply. */
function folderStorage(db, dir, base) {
  const tokens = new Map();
  const failure = (status, message) => ({ data: null, error: Object.assign(new Error(message), { status, statusCode: String(status) }) });
  const at = (bucket, name) => join(dir, createHash("sha256").update(`${bucket}/${name}`).digest("hex"));
  const stored = async (bucket, name) => (await db.query("SELECT 1 FROM storage.objects WHERE bucket_id = $1 AND name = $2", [bucket, name])).rows.length > 0;
  return {
    /** What a signed address points at, or null when it is unknown or too old. */
    signed(token, now) { const t = tokens.get(token); return t && t.until > now ? t : null; },
    read: (bucket, name) => readFile(at(bucket, name)),
    from: (bucket) => ({
      async upload(name, body, { contentType, upsert = false } = {}) {
        const b = (await db.query("SELECT * FROM storage.buckets WHERE id = $1", [bucket])).rows[0];
        if (!b) return failure(404, "Bucket not found");
        const data = new Uint8Array(body);
        if (b.file_size_limit !== null && data.byteLength > Number(b.file_size_limit)) return failure(413, "The object exceeded the maximum allowed size");
        if (b.allowed_mime_types && !b.allowed_mime_types.includes(contentType)) return failure(415, "mime type is not supported");
        const there = await stored(bucket, name);
        if (there && !upsert) return failure(409, "The resource already exists");
        await writeFile(at(bucket, name), data);
        if (!there) await db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ($1, $2)", [bucket, name]);
        return { data: { path: name }, error: null };
      },
      async exists(name) { return { data: await stored(bucket, name), error: null }; },
      async download(name) { return await stored(bucket, name) ? { data: new Blob([await readFile(at(bucket, name))]), error: null } : failure(404, "Object not found"); },
      async remove(names) {
        const { rows } = await db.query("DELETE FROM storage.objects WHERE bucket_id = $1 AND name = ANY($2) RETURNING name", [bucket, names]);
        for (const r of rows) await rm(at(bucket, r.name), { force: true });
        return { data: rows, error: null };
      },
      async createSignedUrl(name, expiresIn) {
        if (!await stored(bucket, name)) return failure(404, "Object not found");
        const token = randomUUID();
        tokens.set(token, { bucket, name, until: Date.now() + expiresIn * 1000 });
        return { data: { signedUrl: `${base()}/storage/v1/object/sign/${encodeURIComponent(name)}?token=${token}` }, error: null };
      },
    }),
  };
}

// ---------------------------------------------------------------- made-up people

const LAYOUTS = { list: null, group: "group", project: "project", trip: "itinerary" };

/** Checks an accounts file (README.md) and gives every person and list its fixed id. */
export function readAccounts(file) {
  if (file?.v !== 1 || !Array.isArray(file.people) || !file.people.length) throw new Error("an accounts file is { v: 1, people: [...] }");
  const people = new Map();
  for (const p of file.people) {
    if (!/^[\w-]{1,40}$/.test(p.key ?? "") || people.has(p.key)) throw new Error(`a person needs a key of their own: ${p.key}`);
    if (p.email !== undefined && !/@(?:[\w-]+\.)*example(?:\.\w+)?$/.test(p.email)) throw new Error(`${p.key}: only example addresses, never a real one`);
    const lists = new Map();
    for (const l of p.lists ?? []) {
      if (!l.key || lists.has(l.key) || !l.name || !Object.hasOwn(LAYOUTS, l.kind ?? "list")) throw new Error(`${p.key}: a list needs a key of its own, a name and a known kind (${l.key})`);
      lists.set(l.key, idOf("list", p.key, l.key));
    }
    people.set(p.key, { locale: "en_GB", timeZone: "Europe/London", ...p, id: idOf("person", p.key), listIds: lists });
  }
  for (const p of people.values()) for (const l of p.lists ?? []) {
    if (l.in !== undefined && !p.listIds.has(l.in)) throw new Error(`${p.key}: ${l.key} is in an unknown list ${l.in}`);
    if (l.by !== undefined && (!people.has(l.by) || l.by === p.key || l.in !== undefined || (p.lists ?? []).some((x) => x.in === l.key))) throw new Error(`${p.key}: ${l.key} belongs to somebody else, so it needs their key and can't be in, or hold, another list`);
    for (const s of l.shared ?? []) if (!people.has(s.with)) throw new Error(`${p.key}: ${l.key} is shared with an unknown person ${s.with}`);
  }
  return people;
}

const ITEM_COLUMNS = ["notes", "link", "due_at", "start_at", "end_at", "day_date", "place_name", "place_lat", "place_lng", "booking_ref", "cost_minor", "currency", "category", "is_checked", "facts"];

/** Makes the people and their lists the way the app would: every row is written by its owner, under row-level security. */
async function seed(db, cat, people) {
  const post = async (uid, path, body) => {
    const r = await rest(db, cat, { role: "authenticated", uid }, new Request(`http://bench/rest/v1/${path}`, { method: "POST", headers: { Prefer: "return=minimal" }, body: JSON.stringify(body) }), ALLOWED);
    if (!r.ok) throw new Error(`the made-up account was refused at ${path}: ${(await r.json()).message}`);
  };
  for (const p of people.values()) {
    await db.query("INSERT INTO auth.users(id, email) VALUES ($1, $2)", [p.id, p.email ?? `${p.key.toLowerCase()}@example.test`]);
    await db.query("INSERT INTO public.clearlist_profiles(id, display_name, currency) VALUES ($1, $2, $3) ON CONFLICT (id) DO UPDATE SET display_name = EXCLUDED.display_name, currency = EXCLUDED.currency",
      [p.id, p.name ?? p.key, p.currency ?? "GBP"]);
  }
  for (const p of people.values()) {
    // A list inside another comes after it.
    const lists = [...(p.lists ?? [])].sort((a, b) => Number(a.in !== undefined) - Number(b.in !== undefined));
    for (const l of lists) {
      const kind = l.kind ?? "list", holder = l.in === undefined ? null : p.lists.find((x) => x.key === l.in);
      const id = p.listIds.get(l.key), stop = holder?.kind === "trip";
      // Somebody else's list that this person was let into: its owner makes it.
      const owner = l.by === undefined ? p : people.get(l.by), others = l.by === undefined ? l.shared ?? [] : [{ with: p.key, role: l.role }, ...l.shared ?? []];
      await post(owner.id, "grocery_lists", {
        id, user_id: owner.id, name: l.name, emoji: l.emoji ?? "📝", list_type: l.type ?? "general", is_archived: l.archived === true,
        layout: stop ? "itinerary" : LAYOUTS[kind], ...(stop ? { parent_list_id: p.listIds.get(l.in) } : {}),
        ...(kind === "project" ? { project_type: l.projectType ?? "general" } : {}), ...(l.purpose ? { purpose: l.purpose } : {}),
        ...(l.starts ? { event_at: l.starts, event_end_at: l.ends ?? null } : {}),
      });
      // A stop's members are its trip's.
      if (!stop) {
        await post(owner.id, "list_shares", { list_id: id, user_id: owner.id, role: "owner", display_name: owner.name ?? owner.key });
        for (const s of others) {
          if (s.with === owner.key) continue;
          const other = people.get(s.with);
          await db.query("INSERT INTO public.list_shares(list_id, user_id, role, display_name) VALUES ($1, $2, $3, $4)", [id, other.id, s.role ?? "editor", other.name ?? other.key]);
        }
      }
      if (holder?.kind === "group") await post(p.id, "rpc/clearlist_group_add_list", { p_group: p.listIds.get(l.in), p_list: id });
      const rows = (l.items ?? []).map((item, i) => {
        const x = typeof item === "string" ? { name: item } : item;
        return { id: idOf("item", p.key, l.key, x.key ?? String(i)), list_id: id, user_id: owner.id, name: x.name, sort_order: i,
          ...Object.fromEntries(ITEM_COLUMNS.filter((c) => x[c] !== undefined).map((c) => [c, x[c]])) };
      });
      for (const row of rows) await post(owner.id, "list_items", row);
    }
  }
}

/** Opens the inbox to the made-up people, with the live limits lifted here and nowhere else. */
async function open(db, call, people) {
  for (const { key } of (await db.query("SELECT key FROM public.clearlist_inbox_flags")).rows) {
    await db.query("UPDATE public.clearlist_inbox_flags SET state = $2 WHERE key = $1", [key, FLAG_ON(key) ? "on" : "off"]);
  }
  await db.exec(`UPDATE public.clearlist_inbox_ops SET global_daily_cap_pence = 100000, global_monthly_cap_pence = 100000, items_per_hour = 100000, items_per_day = 100000, failed_tasks_per_day = 100000 WHERE id;
    UPDATE public.clearlist_inbox_guards SET instant_gap_ms = 0, kick_interval_s = 0, key_daily_tasks = 10000 WHERE id;
    UPDATE public.clearlist_plan_tiers SET monthly_tasks = 10000, instant_tasks = 10000, overnight_tasks = 10000, monthly_spend_cap_pence = 25000 WHERE tier = 'pro';`);
  const { consent_policy_version: version } = (await db.query("SELECT consent_policy_version FROM public.clearlist_inbox_ops")).rows[0];
  for (const p of people.values()) {
    await db.query("INSERT INTO public.clearlist_plan_grants(user_id, tier, reason, granted_by) VALUES ($1, 'pro', 'tester', 'live bench')", [p.id]);
    await call(p.id, "inbox_set_settings", { p_settings: { smart_filing: true, auto_file: false, default_lane: "instant", ...p.settings } });
    await call(p.id, "inbox_grant_consent", { p_version: version });
  }
}

// ---------------------------------------------------------------- the world

/**
 * Opens the world kept in `dir`, making it from `accounts` the first time.
 * modelFetch(ctx): the fetch the model client uses for one import, `ctx` being { importId, itemId } (ways.mjs).
 * log(line): counts and codes only.
 */
export async function openWorld({ dir, accounts, modelFetch, fetchPage = async () => null, log = () => {}, atOnce = AT_ONCE }) {
  const people = readAccounts(accounts);
  const digest = createHash("sha256").update(JSON.stringify(accounts)).digest("hex");
  await mkdir(join(dir, "originals"), { recursive: true });
  const made = await readFile(join(dir, "accounts.sha256"), "utf8").catch(() => null);
  if (made !== null && made !== digest) throw new Error("this folder was made from other accounts: use a new one");
  // Half made: start again.
  if (made === null) await rm(join(dir, "db"), { recursive: true, force: true });
  const db = await diskDb(join(dir, "db"));
  const cat = catalog(db), rpc = serviceRpc(db, cat);
  /** Calls a function as a person, as the app would; the answer, or it throws { code, hint }. */
  const call = async (uid, fn, args = {}) => {
    const r = await rest(db, cat, { role: "authenticated", uid }, new Request(`http://bench/rest/v1/rpc/${fn}`, { method: "POST", body: JSON.stringify(args) }), ALLOWED);
    const body = r.status === 204 ? null : await r.json();
    if (!r.ok) throw Object.assign(new Error(body.message), body);
    return body;
  };
  if (made === null) {
    await seed(db, cat, people);
    await open(db, call, people);
    await writeFile(join(dir, "accounts.sha256"), digest);
  }
  // A test-only key for the hashes of references: the live one is a secret of the live project.
  configureRefKey(`live-bench-${digest}`);

  let address = "http://127.0.0.1";
  const folder = folderStorage(db, join(dir, "originals"), () => address), storage = supabaseInboxStorage(folder);
  const service = new WorkerStore({ rpc });

  // The worker: one import a pass, so its model calls are known to be its own, and at most `atOnce` passes.
  const passes = new Set(), background = new Set();
  let closed = false, taking = 0;
  async function pass() {
    const ctx = {};
    const store = new Proxy(service, { get: (s, k) => k !== "claim" ? typeof s[k] === "function" ? s[k].bind(s) : s[k] : async (lane, _limit, lease) => {
      // The intake saves an import before its picture, and a pass that claims it in between puts it off for two minutes. That
      // can happen in the live service too, but here the cases crowd each other: a claim waits until nothing is half taken in.
      while (taking || background.size) await new Promise((ok) => setTimeout(ok, 5));
      const jobs = closed ? [] : await s.claim(lane, 1, lease);
      if (jobs[0]) {
        ctx.importId = jobs[0].import_id;
        ctx.itemId = (await db.query("SELECT item_id FROM public.inbox_imports WHERE id = $1", [ctx.importId])).rows[0]?.item_id ?? null;
      }
      return jobs;
    } });
    const client = createModelClient({ mode: "live", apiKey: "none", fetch: (url, init) => modelFetch(ctx, url, init) });
    await runInstant({ store, storage, client, fetchPage, now: () => Date.now(), newUuid: () => randomUUID(), log, trace: () => {} });
  }
  function work() {
    if (closed || passes.size >= atOnce) return;
    const p = pass().catch(() => log({ event: "pass_failed" })).finally(() => passes.delete(p));
    passes.add(p);
  }
  const waiting = async () => Number((await db.query("SELECT count(*) AS n FROM public.inbox_jobs WHERE state IN ('pending', 'leased') AND lane = 'instant'")).rows[0].n);

  const userOf = async (jwt) => {
    const id = jwt?.startsWith(PREFIX) ? jwt.slice(PREFIX.length) : "";
    return /^[0-9a-f-]{36}$/.test(id) && (await db.query("SELECT 1 FROM auth.users WHERE id = $1", [id])).rows.length ? id : null;
  };
  const deps = {
    client: { rpc, getUser: async (jwt) => { const id = await userOf(jwt); return id ? { data: { user: { id } }, error: null } : { data: { user: null }, error: { message: "invalid JWT" } }; } },
    storage, kick: async () => work(), now: () => Date.now(),
    background: (start) => { const t = Promise.resolve(start()).catch(() => {}).finally(() => background.delete(t)); background.add(t); },
  };
  const ingest = createIngestHandler(deps), api = createInboxApiHandler(deps);

  const reply = (status, body) => new Response(body === null ? null : JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
  /** One request from the app. */
  async function handle(request) {
    const url = new URL(request.url), path = url.pathname;
    try {
      if (path === "/functions/v1/inbox-ingest") {
        taking++;
        try { return await ingest(request); } finally { taking--; }
      }
      if (path === "/functions/v1/inbox-api") return await api(request);
      if (path.startsWith("/functions/v1/")) return reply(503, { error: "unavailable", message: "Not part of the bench." });
      if (path.startsWith("/storage/v1/object/sign/")) {
        const t = folder.signed(url.searchParams.get("token"), Date.now());
        return t ? new Response(await folder.read(t.bucket, t.name)) : reply(404, { message: "Object not found" });
      }
      const bearer = /^Bearer (.+)$/.exec(request.headers.get("Authorization") ?? "")?.[1] ?? null;
      if (path === "/auth/v1/token") {
        const { refresh_token: token } = await request.json().catch(() => ({}));
        const id = url.searchParams.get("grant_type") === "refresh_token" ? await userOf(token) : null;
        return id ? reply(200, { access_token: token, refresh_token: token, token_type: "bearer", expires_in: 86400 * 365, user: { id, email: null } }) : reply(400, { error: "invalid_grant" });
      }
      const uid = await userOf(bearer);
      if (path === "/auth/v1/user") return uid ? reply(200, { id: uid }) : reply(401, { message: "invalid JWT" });
      if (path === "/auth/v1/logout") return reply(204, null);
      if (!path.startsWith("/rest/v1/")) return reply(404, { message: "Not part of the bench." });
      // The anon key alone is nobody; any other bearer that isn't a made-up person's is refused, as an unsigned one is.
      if (bearer?.startsWith(PREFIX) && !uid) return reply(401, { code: "PGRST301", message: "JWT invalid", details: null, hint: null });
      return await rest(db, cat, uid ? { role: "authenticated", uid } : { role: "anon" }, request, ALLOWED);
    } catch (e) { return errorResponse(e, false); }
  }

  return {
    db, people, handle, call, work,
    set address(a) { address = a; }, get address() { return address; },
    /** As the operator: for the bench's own bookkeeping, never for what a person can see. */
    query: (sql, params) => db.query(sql, params).then((r) => r.rows),
    asPerson: (uid, sql, params) => asRole(db, { role: "authenticated", uid }, (tx) => tx.query(sql, params)).then((r) => r.rows),
    /** Runs passes until nothing is waiting. False when jobs are left (a retry that isn't due yet). */
    async settle() {
      for (;;) {
        await Promise.all(background);
        for (let i = passes.size; i < atOnce; i++) work();
        await Promise.all(passes);
        if (!background.size && !passes.size) return await waiting() === 0;
      }
    },
    async close() { closed = true; await Promise.all([...background, ...passes]); await db.close(); },
  };
}
