// The Smart Inbox tests' world (20261218100000_inbox_core; docs/universal-inbox/PLAN.md §2 and §4), on
// trip-ai-fixture.mjs's people, trips and list, so server matching (shared trips a user can see) and the
// 9-caller matrices (ACTORS) work unchanged. Not a test file itself.
//
// inboxFixture() starts where the migration leaves a database: every flag off, nobody in beta, no settings
// row, no import, no key. world() then seeds one complete inbox each for Olive (owner), Xavi (other) and Pat
// (deleting: his account deletion has started) for the RLS and deletion matrices. The seed* helpers add one
// row at a time as the service role (the Edge functions) writes it, with defaults a test overrides.
//
// Later batches build on it: S1-02 (queue and ledger) uses enable(), consent(), seedImport() and the storage
// stand-in; S1-06 (device RPCs) uses seedImport(), seedExtraction(), seedAction() and the ACTORS matrix;
// S1-07 (ingest) uses register(), resolve(), storage and serviceClient(). queueFixture() (at the end) adds S1-02's
// queue, ledger, tiers and grants (20261218100100): envelopes, submit, claim, complete, fail, sweep, grants and calls.
import { createHash, randomUUID } from "node:crypto";
import { other, owner, pending, tripAiFixture } from "./trip-ai-fixture.mjs";

export * from "./trip-ai-fixture.mjs";
export const INBOX = "20261218100000";
export const BUCKET = "inbox-private";
/** The six types the bucket and inbox_attachments allow (CONTRACT §6). */
export const MIMES = ["application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain"];
/** The channels inbox_imports accepts in Part 1 ('email' is refused until Part 2). */
export const CHANNELS = ["ios_share", "ios_app", "ios_shortcut", "ios_safari", "android_share", "android_app", "test_synthetic"];
/** The per-user tables: a client may SELECT its own rows (capture keys without the hash) and write none. */
export const OWNER_TABLES = ["inbox_imports", "inbox_attachments", "inbox_extractions", "inbox_actions", "inbox_events",
  "inbox_settings", "inbox_capture_keys"];
/** The operator's tables: no client privilege at all. */
export const OPERATOR_TABLES = ["clearlist_inbox_flags", "clearlist_inbox_beta_users", "clearlist_inbox_ops"];
/** The queue's tables (20261218100100): no client privilege at all either; only the worker uses them. */
export const QUEUE_TABLES = ["inbox_jobs", "inbox_batches"];
export const INBOX_TABLES = [...OWNER_TABLES, ...OPERATOR_TABLES, ...QUEUE_TABLES];
/** What a client may read of inbox_capture_keys: every column but key_hash. */
export const KEY_COLUMNS = "id, owner_id, platform, device_id, label, created_at, expires_at, last_used_at, revoked_at";
/** The authenticated clients' RPCs (EXECUTE to authenticated only). */
export const CLIENT_RPCS = ["inbox_get_settings()", "inbox_set_settings(jsonb)", "inbox_grant_consent(integer)", "inbox_revoke_consent()",
  "inbox_register_capture_key(text,uuid,text)", "inbox_revoke_capture_key(uuid)"];
/** The queue's and the submit core's (20261218100100; EXECUTE to service_role only). */
export const QUEUE_RPCS = ["inbox_submit_core(uuid,text,jsonb,jsonb,uuid)", "inbox_claim_jobs(text,integer,integer)",
  "inbox_complete_job(uuid,uuid,text,boolean,text)", "inbox_fail_job(uuid,uuid,text,boolean,integer)",
  "inbox_defer_job(uuid,uuid,text,integer)", "inbox_sweep()"];
/** The service role's (EXECUTE to service_role only). */
export const SERVICE_RPCS = ["inbox_flag_on(text,uuid)", "inbox_consent_ok(uuid)", "inbox_record_event(uuid,uuid,text,text,jsonb)",
  "inbox_settings_json(uuid)", "inbox_resolve_capture_key(text)", ...QUEUE_RPCS];
/** The trigger functions that keep a row's owner and import (EXECUTE to nobody). */
export const TRIGGER_FUNCTIONS = ["inbox_keep_import()", "inbox_keep_owner()"];
// S1-06 (20261218100200_inbox_device_rpcs) adds these; they join the lists above, so the S1-01 catalog and
// boundary tests cover them too.
export const DEVICE_RPCS_VERSION = "20261218100200";
/** The device RPCs (EXECUTE to authenticated only). */
export const DEVICE_RPCS = ["inbox_state(text,integer)", "inbox_decide(uuid,text,jsonb,integer)", "inbox_claim_apply(uuid,uuid)",
  "inbox_ack_applied(uuid,uuid,jsonb)", "inbox_undo(uuid,integer)"];
/** Their service-only helpers. */
export const DEVICE_SERVICE_RPCS = ["inbox_payload_value_ok(text,jsonb,integer)", "inbox_action_payload_error(text,jsonb)",
  "inbox_import_json(uuid)", "inbox_action_json(uuid)", "inbox_unresolved(uuid)", "inbox_refresh_import(uuid)", "inbox_lock_action(uuid,uuid)"];
/** The trigger that checks an approved action's payload (EXECUTE to nobody). */
export const DEVICE_TRIGGER_FUNCTIONS = ["inbox_check_action_payload()"];
// S1-08 (20261218100300_inbox_worker) adds the worker's service-only RPCs; they join SERVICE_RPCS the same way.
export const WORKER_SERVICE_RPCS = ["inbox_worker_load(uuid,uuid)", "inbox_worker_write(uuid,uuid,jsonb,jsonb,text,uuid)",
  "inbox_worker_set_carry(uuid,uuid,jsonb)", "inbox_worker_batch_open(uuid[])", "inbox_worker_batch_mark(uuid,text,text)",
  "inbox_worker_batch_list(text)", "inbox_worker_batch_jobs(uuid)"];
CLIENT_RPCS.push(...DEVICE_RPCS);
SERVICE_RPCS.push(...DEVICE_SERVICE_RPCS, ...WORKER_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...DEVICE_TRIGGER_FUNCTIONS);
// S2-03 (20261218110100_inbox_reconcile) adds these; they join the lists above too, so the S1-01 catalog, write,
// boundary and deletion tests cover them. The reconciliation tables are service-only (like the queue's).
export const RECONCILE_VERSION = "20261218110100";
/** Entities, their version history and their keyed-hash references: RLS on, the restrictive policy, no client privilege. */
export const RECONCILE_TABLES = ["inbox_entities", "inbox_entity_versions", "inbox_entity_refs"];
/** The owner's history read (EXECUTE to authenticated only). */
export const RECONCILE_CLIENT_RPCS = ["inbox_entity_history(uuid)"];
/** What the worker calls (EXECUTE to service_role only). */
export const RECONCILE_SERVICE_RPCS = ["inbox_reconcile_lookup(uuid,uuid,jsonb)", "inbox_reconcile_record(uuid,uuid,jsonb)"];
INBOX_TABLES.push(...RECONCILE_TABLES);
CLIENT_RPCS.push(...RECONCILE_CLIENT_RPCS);
SERVICE_RPCS.push(...RECONCILE_SERVICE_RPCS);
// S2-09 (20261218110300_inbox_domains) adds the typed drafts' table, its SQL check and the worker's writer; they join
// the lists above too, so the S1-01 catalog, write, boundary and deletion tests cover them. The table is service-only.
export const DOMAINS_VERSION = "20261218110300";
/** Typed drafts held behind a domain flag (never applied): RLS on, the restrictive policy, no client privilege. */
export const DOMAINS_TABLES = ["inbox_typed_drafts"];
/** The typed-draft check and the worker's writer (EXECUTE to service_role only). */
export const DOMAINS_SERVICE_RPCS = ["inbox_typed_draft_error(text,jsonb)", "inbox_worker_write_drafts(uuid,uuid,jsonb)"];
INBOX_TABLES.push(...DOMAINS_TABLES);
SERVICE_RPCS.push(...DOMAINS_SERVICE_RPCS);
/** The import statuses the unresolved count includes (the rest it never counts). */
export const UNRESOLVED_STATUSES = ["needs_review", "failed", "quota_held", "consent_held"];
/** Every inbox_imports.status. */
export const IMPORT_STATUSES = ["received", "queued", "processing", "needs_review", "ready", "duplicate", "failed", "quota_held",
  "consent_held", "filed", "dismissed", "undone"];

/** The flags the migration seeds, all 'off'. */
export const FLAGS = ["ingest", "ai", "auto_file", ...CHANNELS.map(c => `channel:${c}`),
  ...["booking", "receipt", "recipe", "link", "expense", "shopping_list", "places", "invoices", "budget"].map(d => `domain:${d}`)];

/** Lower-case hex SHA-256 of a string or bytes. */
export const sha256 = value => createHash("sha256").update(value).digest("hex");
/** An attachment's object name in inbox-private, as inbox_attachments.object_path computes it. */
export const objectPath = (ownerID, importID, attachmentID) => `${ownerID}/${importID}/${attachmentID}`;
/** A fresh capture-key secret (32 random bytes in hex, as inbox_register_capture_key makes them). */
export const newSecret = () => sha256(randomUUID());

const isJson = v => v !== null && typeof v === "object" && !(v instanceof Date) && !ArrayBuffer.isView(v);

/**
 * A supabase-js Storage stand-in over the fixture's storage.objects, enforcing what the platform does with
 * storage.buckets: an unknown bucket is 404, a body over file_size_limit 413, a type outside
 * allowed_mime_types 415, an existing name without upsert 409. Objects are written as the service role does
 * (no owner). Bytes are kept in [bytes] by "<bucket>/<name>"; every call is recorded in [calls].
 * createSignedUrl answers a fake URL that names its expiry; nothing is fetched. fail(op, times) makes the next
 * [times] calls of [op] ("upload", "exists", "remove", "createSignedUrl" or "download") answer a 503, as an outage would.
 */
export function storageClient(f) {
  const calls = [];
  const bytes = new Map();
  /** Each upload's options as storage-js would send them, by "<bucket>/<name>" (S1-15: the Cache-Control an original is stored with). */
  const uploadOptions = new Map();
  const outages = new Map();
  const failure = (status, message) => ({ data: null, error: Object.assign(new Error(message), { status, statusCode: String(status) }) });
  const outage = op => {
    const left = outages.get(op) ?? 0;
    if (left === 0) return null;
    outages.set(op, left - 1);
    return failure(503, "storage unavailable");
  };
  const bucketOf = async bucket => (await f.db.query("SELECT * FROM storage.buckets WHERE id = $1", [bucket])).rows[0];
  const exists = async (bucket, name) => (await f.db.query("SELECT 1 FROM storage.objects WHERE bucket_id = $1 AND name = $2", [bucket, name])).rows.length > 0;
  return {
    calls,
    bytes,
    uploadOptions,
    fail(op, times = 1) { outages.set(op, times); },
    from(bucket) {
      return {
        async upload(name, body, { contentType, upsert = false, cacheControl } = {}) {
          calls.push(["upload", bucket, name, contentType]);
          uploadOptions.set(`${bucket}/${name}`, { contentType, upsert, cacheControl });
          const down = outage("upload");
          if (down) return down;
          const b = await bucketOf(bucket);
          if (!b) return failure(404, "Bucket not found");
          const data = typeof body === "string" ? new TextEncoder().encode(body) : new Uint8Array(body);
          if (b.file_size_limit !== null && data.byteLength > Number(b.file_size_limit)) return failure(413, "The object exceeded the maximum allowed size");
          if (b.allowed_mime_types && !b.allowed_mime_types.includes(contentType)) return failure(415, `mime type ${contentType} is not supported`);
          if (await exists(bucket, name)) {
            if (!upsert) return failure(409, "The resource already exists");
          } else {
            await f.db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ($1, $2)", [bucket, name]);
          }
          bytes.set(`${bucket}/${name}`, data);
          return { data: { path: name }, error: null };
        },
        async remove(names) {
          calls.push(["remove", bucket, [...names]]);
          const down = outage("remove");
          if (down) return down;
          if (!await bucketOf(bucket)) return failure(404, "Bucket not found");
          const { rows } = await f.db.query("DELETE FROM storage.objects WHERE bucket_id = $1 AND name = ANY($2) RETURNING name", [bucket, names]);
          for (const r of rows) bytes.delete(`${bucket}/${r.name}`);
          return { data: rows, error: null };
        },
        async exists(name) {
          calls.push(["exists", bucket, name]);
          const down = outage("exists");
          if (down) return down;
          if (!await bucketOf(bucket)) return failure(404, "Bucket not found");
          // As storage-js answers for the live project: false comes with an error, whose status is 400 (a HEAD reply has no body).
          return await exists(bucket, name) ? { data: true, error: null } : { data: false, error: { name: "StorageUnknownError", message: "{}", status: 400 } };
        },
        async createSignedUrl(name, expiresIn) {
          calls.push(["createSignedUrl", bucket, name, expiresIn]);
          const down = outage("createSignedUrl");
          if (down) return down;
          if (!await bucketOf(bucket)) return failure(404, "Bucket not found");
          if (!await exists(bucket, name)) return failure(404, "Object not found");
          return { data: { signedUrl: `https://storage.test/object/sign/${bucket}/${name}?token=signed&expiresIn=${expiresIn}` }, error: null };
        },
        async download(name) {
          calls.push(["download", bucket, name]);
          const down = outage("download");
          if (down) return down;
          const data = bytes.get(`${bucket}/${name}`);
          return data ? { data: new Blob([data]), error: null } : failure(404, "Object not found");
        },
      };
    },
  };
}

/**
 * The fixture's database as an Edge function's supabase-js service client sees it: rpc calls public.<fn> as
 * the service role with named arguments typed as the function declares them, answering PostgREST's
 * {data, error: {code, message, details, hint}} (an array of rows for a set-returning function); storage is
 * [storage] (a storageClient). Every rpc is recorded in [calls].
 */
export function serviceClient(f, storage = storageClient(f)) {
  const calls = [];
  const shapes = new Map();
  const shapeOf = async fn => {
    if (!shapes.has(fn)) {
      const { rows } = await f.db.query(`SELECT p.proretset AS set, a.name, format_type(a.type, NULL) AS type
        FROM pg_proc p LEFT JOIN LATERAL unnest(p.proargnames[1:p.pronargs], p.proargtypes::oid[]) a(name, type) ON true
        WHERE p.pronamespace = 'public'::regnamespace AND p.proname = $1`, [fn]);
      shapes.set(fn, { set: rows[0]?.set ?? false, types: Object.fromEntries(rows.filter(r => r.name).map(r => [r.name, r.type])) });
    }
    return shapes.get(fn);
  };
  return {
    calls,
    storage,
    async rpc(fn, args = {}) {
      calls.push([fn, args]);
      const { set, types } = await shapeOf(fn);
      const names = Object.keys(args);
      const values = names.map(n => isJson(args[n]) && !types[n]?.endsWith("[]") ? JSON.stringify(args[n]) : args[n] ?? null);
      const call = `public.${fn}(${names.map((n, i) => `${n} => $${i + 1}::${types[n] ?? "text"}`).join(", ")})`;
      try {
        const rows = await f.service(set ? `SELECT * FROM ${call}` : `SELECT ${call} AS r`, values);
        return { data: set ? rows : rows[0].r, error: null };
      } catch (e) {
        return { data: null, error: { code: e.code, message: e.message, details: e.detail ?? null, hint: e.hint ?? null } };
      }
    },
  };
}

/** The inbox world above, on every pending migration not in [skip]. */
export async function inboxFixture({ skip = [] } = {}) {
  const f = await tripAiFixture({ skip });

  /** Inserts [row] into [table] as the service role; the stored row. */
  const insert = async (table, row) => {
    const cols = Object.keys(row);
    const values = Object.values(row).map(v => isJson(v) ? JSON.stringify(v) : v);
    const sql = `INSERT INTO public.${table}(${cols.join(",")}) VALUES (${cols.map((_, i) => `$${i + 1}`).join(",")}) RETURNING *`;
    return (await f.service(sql, values))[0];
  };
  /** An import of [ownerID] (a text item on ios_share, status received, unless [row] says otherwise). */
  const seedImport = (ownerID, row = {}) => {
    const text = row.text_body === undefined && (row.kind ?? "text") === "text" ? "Table for two at 8" : row.text_body;
    return insert("inbox_imports", { owner_id: ownerID, capture_id: randomUUID(), item_id: randomUUID(), channel: "ios_share", kind: "text",
      content_hash: sha256(text ?? row.url ?? randomUUID()), ...(text === undefined ? {} : { text_body: text }), ...row });
  };
  /**
   * A PDF attachment of import [imp] (a row with id and owner_id), and its object in inbox-private (owner-less,
   * as the service role writes it) unless [object] is false.
   */
  const seedAttachment = async (imp, row = {}, { object = true } = {}) => {
    const a = await insert("inbox_attachments", { import_id: imp.id, owner_id: imp.owner_id, sniffed_mime: "application/pdf",
      declared_mime: "application/pdf", byte_size: 182311, sha256: sha256(randomUUID()), page_count: 3, ...row });
    if (object) await f.db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ($1, $2)", [BUCKET, a.object_path]);
    return a;
  };
  /** Extraction [version] 1 of import [imp]: deterministic, a link draft, unless [row] says otherwise. */
  const seedExtraction = (imp, row = {}) => insert("inbox_extractions", { import_id: imp.id, owner_id: imp.owner_id, version: 1, kind: "det",
    schema_version: "link-v1", domain: "link", draft: { title: "Da Enzo" }, ...row });
  /** A proposed review action of import [imp] from its extraction 1: list.add_link, unless [row] says otherwise. */
  const seedAction = (imp, row = {}) => insert("inbox_actions", { import_id: imp.id, owner_id: imp.owner_id, extraction_version: 1,
    kind: "list.add_link", payload: { new_ids: { item: randomUUID() }, url: "https://example.test/" }, ...row });
  /** An audit event of [ownerID] (account-level unless [row] names an import_id). */
  const seedEvent = (ownerID, row = {}) => insert("inbox_events", { owner_id: ownerID, actor: "system", event: "import.received", ...row });
  /** [ownerID]'s settings row (the defaults, unless [row] says otherwise). */
  const seedSettings = (ownerID, row = {}) => insert("inbox_settings", { owner_id: ownerID, ...row });
  /**
   * A capture key of [ownerID], stored as the RPC stores it, without the RPC's checks (for accounts it would
   * refuse); the row with its [secret] and [token] added.
   */
  const seedKey = async (ownerID, { secret = newSecret(), ...row } = {}) => {
    const k = await insert("inbox_capture_keys", { owner_id: ownerID, key_hash: sha256(secret), platform: "ios", device_id: randomUUID(), ...row });
    return { ...k, secret, token: `${k.id}.${secret}` };
  };

  /**
   * One complete inbox each for Olive (owner), Xavi (other) and Pat (deleting): a file import with its
   * attachment and object, its extraction and action, an import event, settings, a live capture key, and a
   * plain text import. By role: {imports, attachments, extractions, actions, events, settings, keys, objects}.
   */
  const world = async () => {
    const seeded = {};
    for (const [role, uid] of [["owner", owner], ["other", other], ["deleting", pending]]) {
      const file = await seedImport(uid, { kind: "file", channel: "ios_share", content_hash: sha256(`${role}-pdf`), source: { name: "Booking.pdf" } });
      const text = await seedImport(uid, { channel: "android_share", text_body: `${role}: dinner at 8` });
      const attachment = await seedAttachment(file);
      const extraction = await seedExtraction(file, { kind: "model", model: "claude-sonnet-5-5", prompt_version: "booking-1",
        schema_version: "booking-v1", domain: "booking", draft: { reference: "ABC123" }, tokens_in: 1200, tokens_out: 300, cost_micro_usd: 5400 });
      const action = await seedAction(file, { kind: "trip.add_plans", payload: { new_ids: { plans: [randomUUID()] }, plans: [{ kind: "flight", title: "LHR to FCO" }] } });
      const event = await seedEvent(uid, { import_id: file.id });
      const settings = await seedSettings(uid, { smart_filing: true });
      const key = await seedKey(uid, { label: `${role} phone` });
      seeded[role] = { uid, imports: [file.id, text.id], attachments: [attachment.id], extractions: [extraction.id], actions: [action.id],
        events: [event.id], settings: [uid], keys: [key.id], key, objects: [attachment.object_path] };
    }
    return seeded;
  };

  /** Sets flag [key] to [state] ('off', 'beta' or 'on'), creating it if needed. */
  const setFlag = (key, state) => f.service(`INSERT INTO clearlist_inbox_flags(key, state) VALUES ($1, $2)
    ON CONFLICT (key) DO UPDATE SET state = EXCLUDED.state`, [key, state]);
  /** Turns every flag in [keys] on. */
  const enable = async (...keys) => { for (const key of keys) await setFlag(key, "on"); };
  /** Adds [uids] to the inbox beta. */
  const addBeta = async (...uids) => { for (const uid of uids) await f.service("INSERT INTO clearlist_inbox_beta_users(user_id) VALUES ($1) ON CONFLICT DO NOTHING", [uid]); };
  /** Changes the ops row: [columns] as {column: value}. */
  const setOps = async columns => {
    const cols = Object.keys(columns);
    await f.service(`UPDATE clearlist_inbox_ops SET ${cols.map((c, i) => `${c} = $${i + 1}`).join(", ")} WHERE id`, Object.values(columns));
  };
  /** The ops row. */
  const ops = async () => (await f.db.query("SELECT * FROM clearlist_inbox_ops")).rows[0];

  /** [uid] registers a capture key ({ok, data: {key_id, secret, token, expires_at}} or the refusal). */
  const register = (uid, { platform = "ios", device = randomUUID(), label = null } = {}) =>
    f.call(uid, "inbox_register_capture_key", { p_platform: platform, p_device_id: device, p_label: label });
  /** [uid] revokes capture key [key] ({ok, data} or the refusal). */
  const revoke = (uid, key) => f.call(uid, "inbox_revoke_capture_key", { p_key: key });
  /** What the ingest function learns from header value [token]: the owner row, or undefined. */
  const resolve = async token => (await f.service("SELECT * FROM public.inbox_resolve_capture_key($1)", [token]))[0];
  /** [uid]'s settings as the app reads them ({ok, data} or the refusal). */
  const settings = uid => f.call(uid, "inbox_get_settings");
  /** [uid] changes settings [changes] ({ok, data} or the refusal). */
  const setSettings = (uid, changes) => f.call(uid, "inbox_set_settings", { p_settings: JSON.stringify(changes) });
  /** [uid] consents under policy [version] (default: the current one). */
  const consent = async (uid, version) => f.call(uid, "inbox_grant_consent", { p_version: version ?? (await ops()).consent_policy_version });

  /** How many rows [uid] has in each inbox table, plus their inbox-private objects, as {table: n}. */
  const rowsOf = async uid => {
    const counts = {};
    for (const table of OWNER_TABLES) counts[table] = (await f.db.query(`SELECT count(*)::int AS n FROM public.${table} WHERE owner_id = $1`, [uid])).rows[0].n;
    counts.clearlist_inbox_beta_users = (await f.db.query("SELECT count(*)::int AS n FROM clearlist_inbox_beta_users WHERE user_id = $1", [uid])).rows[0].n;
    counts.objects = (await f.db.query("SELECT count(*)::int AS n FROM storage.objects WHERE bucket_id = $1 AND starts_with(name, $2)", [BUCKET, `${uid}/`])).rows[0].n;
    return counts;
  };

  return { ...f, insert, seedImport, seedAttachment, seedExtraction, seedAction, seedEvent, seedSettings, seedKey, world,
    setFlag, enable, addBeta, setOps, ops, register, revoke, resolve, settings, setSettings, consent, rowsOf };
}

/**
 * The inbox world above plus the device RPCs' helpers (S1-06, 20261218100200_inbox_device_rpcs): a finished
 * import to decide on, and each RPC called as a user, answering {ok, data} or the refusal {ok: false, code,
 * message, hint, detail}.
 */
export async function inboxDeviceFixture({ skip = [] } = {}) {
  const f = await inboxFixture({ skip });

  /**
   * Calls public.[fn] as [uid] (null: anon) with named arguments, as PostgREST does: {ok: true, data} or
   * {ok: false, code, message, hint, detail} (f.call's answer plus the DETAIL some refusals carry as JSON).
   */
  const call = async (uid, fn, args = {}) => {
    const names = Object.keys(args);
    const sql = `SELECT public.${fn}(${names.map((n, i) => `${n} => $${i + 1}`).join(", ")}) AS r`;
    try {
      return { ok: true, data: (await f.as(uid, sql, Object.values(args)))[0].r };
    } catch (e) {
      return { ok: false, code: e.code, message: e.message, hint: e.hint ?? null, detail: e.detail ?? null };
    }
  };
  /**
   * An import the worker has finished with: its extraction 1 and one action (a proposed list.add_link, unless
   * [action] says otherwise), the import needs_review while the action is proposed and ready once it is approved,
   * unless [imp] says otherwise. {imp, action}, as stored.
   */
  const seedProposal = async (ownerID, { imp: impOver = {}, action: actionOver = {} } = {}) => {
    const imp = await f.seedImport(ownerID, { status: (actionOver.state ?? "proposed") === "proposed" ? "needs_review" : "ready", ...impOver });
    await f.seedExtraction(imp);
    return { imp, action: await f.seedAction(imp, actionOver) };
  };
  /** [uid]'s inbox_state from cursor [since] (null: the beginning), [limit] rows at most ({ok, data} or the refusal). */
  const inboxState = (uid, since = null, limit) => call(uid, "inbox_state", { p_since: since, ...(limit === undefined ? {} : { p_limit: limit }) });
  /** [uid] decides [decision] on [action] read at [version], with [payload] for a correction ({ok, data} or the refusal). */
  const decide = (uid, action, decision, version, payload) => call(uid, "inbox_decide", { p_action: action, p_decision: decision,
    p_version: version, ...(payload === undefined ? {} : { p_payload: payload === null ? null : JSON.stringify(payload) }) });
  /** [uid]'s device [device] claims [action] ({ok, data} or the refusal). */
  const claim = (uid, action, device) => call(uid, "inbox_claim_apply", { p_action: action, p_device: device });
  /** [uid]'s device [device] acknowledges [action], with [applied] ({id: fingerprint}) if given ({ok, data} or the refusal). */
  const ack = (uid, action, device, applied) => call(uid, "inbox_ack_applied", { p_action: action, p_device: device,
    ...(applied === undefined ? {} : { p_applied: applied === null ? null : JSON.stringify(applied) }) });
  /** [uid] undoes [action] read at [version] ({ok, data} or the refusal). */
  const undo = (uid, action, version) => call(uid, "inbox_undo", { p_action: action, p_version: version });
  /** Why inbox_action_payload_error refuses [payload] (an object, or raw JSON text) for [kind], or null. */
  const payloadError = (kind, payload) => f.serviceCall("inbox_action_payload_error", { p_kind: kind,
    p_payload: typeof payload === "string" ? payload : JSON.stringify(payload) });
  /** Action [id] as stored. */
  const actionRow = async id => (await f.db.query("SELECT * FROM inbox_actions WHERE id = $1", [id])).rows[0];
  /** Import [id] as stored. */
  const importRow = async id => (await f.db.query("SELECT * FROM inbox_imports WHERE id = $1", [id])).rows[0];
  /** The events about action [id], oldest first, as "<actor> <event>". */
  const actionEvents = async id => (await f.db.query("SELECT actor || ' ' || event AS e FROM inbox_events WHERE detail->>'action_id' = $1 ORDER BY id",
    [id])).rows.map(r => r.e);

  return { ...f, call, seedProposal, inboxState, decide, claim, ack, undo, payloadError, actionRow, importRow, actionEvents };
}

// ── S1-02: the queue, the ledger, tiers and grants (20261218100100) ─────────────────────────────────────────────

export const QUEUE_LEDGER = "20261218100100";
/** S1-08 (20261218100300_inbox_worker) adds the worker's RPCs on top of the queue, so a database without the queue has none of it. */
export const WORKER_RPCS_VERSION = "20261218100300";
/** The ledger's tables: tiers (clients read), grants and tasks (owners read their own), spend (nobody). */
export const LEDGER_TABLES = ["clearlist_plan_tiers", "clearlist_plan_grants", "clearlist_ai_tasks", "clearlist_ai_spend"];
/** The ledger's service RPCs (EXECUTE to service_role only). */
export const LEDGER_RPCS = ["clearlist_plan_tier(uuid)", "clearlist_ai_reserve(uuid,text,text,text)", "clearlist_ai_settle(uuid)",
  "clearlist_ai_release(uuid,text)", "clearlist_ai_call_begin(uuid,text,text,bigint)",
  "clearlist_ai_call_end(bigint,integer,integer,integer,integer,bigint)"];
/** The signed-in client's (EXECUTE to authenticated only). */
export const LEDGER_CLIENT_RPCS = ["clearlist_ai_balance()"];
/** Internal helpers: EXECUTE to nobody (the definers above and pg_cron call them as the owner). */
export const LEDGER_INTERNAL = ["clearlist_ai_pence_micro_usd(numeric)", "clearlist_ai_spent_since(timestamp with time zone)",
  "clearlist_inbox_backoff(integer)", "clearlist_ai_usage(uuid)", "clearlist_inbox_leased(uuid,uuid)", "clearlist_inbox_bury(uuid,text)",
  "clearlist_inbox_resume_holds(uuid)", "clearlist_inbox_kick(text)", "clearlist_inbox_schedule()"];
/** Micro-USD in a penny at the ops row's default rate (1.25 USD to the pound). */
export const PENNY = 12500;

/** A text item of an envelope. */
export const textItem = (text, item_id = randomUUID()) => ({ item_id, kind: "text", text });
/** A url item of an envelope. */
export const urlItem = (url, item_id = randomUUID()) => ({ item_id, kind: "url", url });
/** A file item of an envelope whose bytes are [bytes] (a string): a PDF unless [row] says otherwise. */
export const fileItem = (bytes = randomUUID(), row = {}) => ({ item_id: randomUUID(), kind: "file", name: "Booking.pdf",
  declared_mime: "application/pdf", byte_size: Buffer.byteLength(bytes), sha256: sha256(bytes), ...row });
/** A v1 envelope (CONTRACT §2) of [items] on ios_share; file items get parts file-0, file-1... unless they name one. */
export const envelope = (items, row = {}) => {
  let n = 0;
  return { v: 1, capture_id: randomUUID(), channel: "ios_share", device_id: randomUUID(), captured_at: "2026-12-18T09:30:00Z",
    time_zone: "Europe/London", locale: "en_GB", ...row,
    items: items.map(it => it.kind === "file" && it.part === undefined ? { ...it, part: `file-${n++}` } : it) };
};
/** What ingest learned from each file item's bytes, as inbox_submit_core takes it: the declared type, size and hash. */
export const attachmentsOf = env => env.items.filter(it => it.kind === "file")
  .map(it => ({ item_id: it.item_id, sniffed_mime: it.declared_mime.split(";")[0].trim().toLowerCase(), byte_size: it.byte_size, sha256: it.sha256 }));

/** The inbox world plus S1-02's helpers, on every pending migration not in [skip]. */
export async function queueFixture({ skip = [] } = {}) {
  const f = await inboxFixture({ skip });
  const client = serviceClient(f);
  /** public.[fn] as the service role: {ok: true, data} or {ok: false, code, message, hint, detail}. */
  const svc = async (fn, args = {}) => {
    const { data, error } = await client.rpc(fn, args);
    return error ? { ok: false, code: error.code, message: error.message, hint: error.hint, detail: error.details } : { ok: true, data };
  };
  /** The same, throwing a refusal; the data. */
  const must = async (fn, args = {}) => {
    const r = await svc(fn, args);
    if (!r.ok) throw Object.assign(new Error(`${fn}: ${r.message}`), r);
    return r.data;
  };
  /** The inbox open for submissions: ingest, every channel and 'ai' on; global caps [cap] pence a day and a month. */
  const open = async ({ cap = 100000 } = {}) => {
    await f.enable("ingest", "ai", ...CHANNELS.map(c => `channel:${c}`));
    await f.setOps({ global_daily_cap_pence: cap, global_monthly_cap_pence: cap });
  };
  /** [uid] submits [env] (an envelope, or items to wrap in one) through the submit core ({ok, data} or the refusal). */
  const submit = (uid, env, { attachments, channel, key = null } = {}) => {
    const e = Array.isArray(env) ? envelope(env, channel ? { channel } : {}) : env;
    return svc("inbox_submit_core", { p_owner: uid, p_channel: channel ?? e.channel, p_envelope: e, p_attachments: attachments ?? attachmentsOf(e),
      p_capture_key: key });
  };
  /** [uid] submits [n] text items, at most 10 a capture; every import's entry, in order. */
  const submitTexts = async (uid, n, prefix = "item") => {
    const out = [];
    for (let i = 0; i < n; i += 10) {
      const items = Array.from({ length: Math.min(10, n - i) }, (_, k) => textItem(`${prefix} ${i + k} ${randomUUID()}`));
      const r = await submit(uid, items);
      if (!r.ok) throw Object.assign(new Error(r.message), r);
      out.push(...r.data.imports);
    }
    return out;
  };
  /** A plan grant of [uid] (Pro for a tester, live from now, unless [row] says otherwise). */
  const grant = (uid, row = {}) => f.insert("clearlist_plan_grants", { user_id: uid, tier: "pro", reason: "tester", granted_by: "owner", ...row });
  /** [uid]'s tasks, oldest first. */
  const tasks = async uid => (await f.db.query("SELECT * FROM clearlist_ai_tasks WHERE user_id = $1 ORDER BY reserved_at, id", [uid])).rows;
  /** Import [id]'s row. */
  const importRow = async id => (await f.db.query("SELECT * FROM inbox_imports WHERE id = $1", [id])).rows[0];
  /** Import [id]'s jobs, oldest first. */
  const jobsOf = async id => (await f.db.query("SELECT * FROM inbox_jobs WHERE import_id = $1 ORDER BY created_at, id", [id])).rows;
  /** Leases up to [limit] ready jobs of [lane] for [lease] seconds; the claimed rows. */
  const claim = (lane = "instant", limit = 5, lease = 180) => must("inbox_claim_jobs", { p_lane: lane, p_limit: limit, p_lease_s: lease });
  const complete = (job, token, status, charge = false, error = null) =>
    svc("inbox_complete_job", { p_job: job, p_token: token, p_status: status, p_charge: charge, p_error: error });
  const fail = (job, token, error = "provider_5xx", retryable = true, retryAfter = null) =>
    svc("inbox_fail_job", { p_job: job, p_token: token, p_error: error, p_retryable: retryable, p_retry_after_s: retryAfter });
  const defer = (job, token, reason = "breaker_open", delay = 300) =>
    svc("inbox_defer_job", { p_job: job, p_token: token, p_reason: reason, p_delay_s: delay });
  const sweep = () => must("inbox_sweep");
  /** Before a model call of task [task] costing at most [max] micro-USD. */
  const begin = (task, max, { model = "claude-sonnet-5-5", mode = "standard" } = {}) =>
    svc("clearlist_ai_call_begin", { p_task: task, p_model: model, p_mode: mode, p_max_cost_micro_usd: max });
  /** After call [spend]: what it cost (null: unknown, the maximum stays). */
  const end = (spend, cost = null, { tokensIn = 1000, tokensOut = 200 } = {}) =>
    svc("clearlist_ai_call_end", { p_spend: spend, p_tokens_in: tokensIn, p_tokens_out: tokensOut, p_cost_micro_usd: cost });
  /**
   * Reserves claimed job [job]'s task as the worker does just before its first model request (inbox_reserve_for_job,
   * S1-15's lazy reservation): sets job.task_id when a task is reserved, and answers the reservation.
   */
  const reserveJob = async job => {
    const r = await must("inbox_reserve_for_job", { p_job: job.job_id, p_token: job.lease_token });
    if (r.reserved && !r.moved) job.task_id = r.task_id;
    return r;
  };
  /** Claims as [claim] does, then reserves each job's task in claim order (the jobs as the worker holds them once a model
   *  call is due); a job whose reservation is refused, or moves it to the other lane, is left out. */
  const claimReserved = async (lane = "instant", limit = 5, lease = 180) => {
    const out = [];
    for (const job of await claim(lane, limit, lease)) {
      const r = await reserveJob(job);
      if (r.reserved && !r.moved) out.push(job);
    }
    return out;
  };
  /**
   * Works claimed job [job] as the worker would: each of [calls] ({max, cost, mode}: cost null is a timeout) through
   * begin and end, stopping at the first refusal, then complete with [status] and [charge]. A job with no task yet has one
   * reserved before its first call, as the worker's Meter does. {begins, done}.
   */
  const work = async (job, { calls = [], status = "ready", charge = true, error = null } = {}) => {
    if (calls.length > 0 && !job.task_id) await reserveJob(job);
    const begins = [];
    for (const { max, cost = max, mode = job.lane === "overnight" ? "batch" : "standard" } of calls) {
      const b = await begin(job.task_id, max, { mode });
      begins.push(b.data ?? b);
      if (!b.ok || !b.data.allowed) break;
      await end(b.data.spend_id, cost);
    }
    return { begins, done: await complete(job.job_id, job.lease_token, status, charge, error) };
  };
  /** What [uid]'s model calls cost, in micro-USD (every call; a running one at its maximum). */
  const spent = async uid => Number((await f.db.query(`SELECT COALESCE(sum(CASE WHEN state = 'pending' THEN max_cost_micro_usd ELSE cost_micro_usd END), 0) AS n
    FROM clearlist_ai_spend WHERE user_id = $1`, [uid])).rows[0].n);
  /** [uid]'s meters (clearlist_ai_balance: {ok, data} or the refusal). */
  const balance = uid => f.call(uid, "clearlist_ai_balance");
  /** Makes job [id] ready now, or its lease run out. */
  const due = id => f.db.query("UPDATE inbox_jobs SET run_after = now() - interval '1 second' WHERE id = $1", [id]);
  const expire = id => f.db.query("UPDATE inbox_jobs SET leased_until = now() - interval '1 second' WHERE id = $1", [id]);
  return { ...f, client, svc, must, open, submit, submitTexts, grant, tasks, importRow, jobsOf, claim, complete, fail, defer, sweep, begin, end,
    work, spent, balance, due, expire, reserveJob, claimReserved };
}

// ── S2-01: learned rules (20261218110000) ────────────────────────────────────────────────────────────────────

export const RULES_VERSION = "20261218110000";
/** The rule tables: the owner reads their own rows, writes none (every write is an RPC or the service role). */
export const RULE_TABLES = ["inbox_rule_evidence", "inbox_rules"];
/** The Learned Rules screen's RPCs (EXECUTE to authenticated only). */
export const RULE_RPCS = ["inbox_rules()", "inbox_rule_edit(uuid,integer,jsonb)", "inbox_rule_disable(uuid,integer,boolean)",
  "inbox_rule_reset(uuid,integer)", "inbox_rules_reset()", "inbox_rule_from_action(uuid,text,jsonb)"];
/** The service role's (EXECUTE to service_role only). */
export const RULE_SERVICE_RPCS = ["inbox_record_rule_evidence(uuid,text)", "inbox_rules_for(uuid)", "inbox_rule_used(uuid,uuid)",
  "inbox_rules_sweep()"];
/** The hook on inbox_actions that records the owner's decisions (EXECUTE to nobody). */
export const RULE_TRIGGER_FUNCTIONS = ["inbox_rule_evidence_hook()"];
/** Internal helpers (EXECUTE to nobody; the definers above call them as the owner). */
export const RULE_INTERNAL = ["clearlist_inbox_rule_host(text)", "clearlist_inbox_rule_merchant(text)", "clearlist_inbox_rule_label(text)",
  "clearlist_inbox_rule_scopes(text,jsonb,text)", "clearlist_inbox_rule_fields(text,jsonb)", "clearlist_inbox_rule_automation(uuid)",
  "clearlist_inbox_rule_learn(uuid,text,text,text,timestamp with time zone)", "clearlist_inbox_rule_state(inbox_rules,boolean,timestamp with time zone)",
  "clearlist_inbox_rule_explain(inbox_rules,boolean,timestamp with time zone)", "clearlist_inbox_rule_view(inbox_rules,boolean,timestamp with time zone)",
  "clearlist_inbox_rule_lock(uuid,uuid)", "clearlist_inbox_rule_fields_ok(text,text,jsonb)"];
CLIENT_RPCS.push(...RULE_RPCS);
SERVICE_RPCS.push(...RULE_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...RULE_TRIGGER_FUNCTIONS);

/**
 * The device world (inboxDeviceFixture) plus learned rules: proposals of each kind to decide on, the Learned
 * Rules RPCs as a user, the service reads, automation on or off, and a clock that moves an account's rules
 * and evidence into the past (as time passing would).
 */
export async function rulesFixture({ skip = [] } = {}) {
  const f = await inboxDeviceFixture({ skip });
  /**
   * A proposal of [uid]: an import (its url, or the page it was shared from as source.source_url, the key inbox_submit_core stores), extraction 1
   * ('det' unless [extraction] says otherwise) and one action of [kind] with [payload] (new_ids added).
   */
  const propose = async (uid, { kind = "list.add_link", payload = {}, url = null, sourceUrl = null, extraction = "det", state = "proposed",
    policy = "review" } = {}) => {
    const imp = await f.seedImport(uid, { status: state === "proposed" ? "needs_review" : "ready",
      ...(url ? { kind: "url", url } : { kind: "file" }), ...(sourceUrl ? { source: { source_url: sourceUrl } } : {}) });
    await f.seedExtraction(imp, extraction === "model" ? { kind: "model", model: "claude-sonnet-5-5", domain: "receipt", schema_version: "receipt-v1" } : {});
    const newIds = kind === "trip.add_plans" ? { plans: (payload.plans ?? [{}]).map(() => randomUUID()) }
      : kind === "receipt.create" ? { receipt: randomUUID(), items: (payload.items ?? []).map(() => randomUUID()) }
      : kind === "recipe.create" ? { recipe: randomUUID() } : { item: randomUUID() };
    const action = await f.seedAction(imp, { kind, state, policy, payload: { new_ids: newIds, ...payload } });
    return { imp, action };
  };
  /** A list.add_link proposal of [uid] for [url], into [list] if given. */
  const link = (uid, url, list, over = {}) => propose(uid, { url, payload: { url, ...(list ? { list_hint: list } : {}) }, ...over });
  /** A receipt.create proposal of [uid] from [merchant], read by [extraction] ('model' unless given). */
  const receipt = (uid, merchant, { extraction = "model", sourceUrl = null } = {}) => propose(uid, { kind: "receipt.create", extraction, sourceUrl,
    payload: { merchant, purchased_on: "2026-12-17", currency: "GBP", total_minor: 1234, items: [{ name: "Milk", total_minor: 1234 }] } });
  /** [uid] makes decision [decision] on a fresh proposal ([make]: a function answering {action}); the decision's answer. */
  const choose = async (uid, make, decision = "confirm", payload) => {
    const { action } = await make();
    const r = await f.decide(uid, action.id, decision, action.version, payload);
    if (!r.ok) throw Object.assign(new Error(`decide: ${r.message}`), r);
    return { action: r.data.action, r };
  };
  /** [uid]'s rules screen ({ok, data} or the refusal). */
  const rules = uid => f.call(uid, "inbox_rules");
  /** [uid]'s rules, as the screen shows them (throws on a refusal). */
  const rulesOf = async uid => {
    const r = await rules(uid);
    if (!r.ok) throw Object.assign(new Error(`inbox_rules: ${r.message}`), r);
    return r.data.rules;
  };
  const edit = (uid, rule, version, changes) => f.call(uid, "inbox_rule_edit", { p_rule: rule, p_version: version,
    ...(changes === undefined ? {} : { p_changes: changes === null ? null : JSON.stringify(changes) }) });
  const disable = (uid, rule, version, disabled = true) => f.call(uid, "inbox_rule_disable", { p_rule: rule, p_version: version, p_disabled: disabled });
  const reset = (uid, rule, version) => f.call(uid, "inbox_rule_reset", { p_rule: rule, p_version: version });
  const resetAll = uid => f.call(uid, "inbox_rules_reset");
  const fromAction = (uid, action, outcome, fields) => f.call(uid, "inbox_rule_from_action", { p_action: action, p_outcome: outcome,
    ...(fields === undefined ? {} : { p_fields: fields === null ? null : JSON.stringify(fields) }) });
  /** The policy step's read of [uid]'s rules (the service role). */
  const rulesFor = uid => f.serviceCall("inbox_rules_for", { p_owner: uid });
  /** [uid]'s evidence, oldest first. */
  const evidenceOf = async uid => (await f.db.query("SELECT * FROM inbox_rule_evidence WHERE owner_id = $1 ORDER BY decided_at, id", [uid])).rows;
  /** Rule [id] as stored. */
  const ruleRow = async id => (await f.db.query("SELECT * FROM inbox_rules WHERE id = $1", [id])).rows[0];
  /** Turns [uid]'s automation (their auto_file setting, and the operator's flag) on or off. */
  const automation = async (uid, on, { flag = on } = {}) => {
    await f.setFlag("auto_file", flag ? "on" : "off");
    const r = await f.setSettings(uid, { auto_file: on });
    if (!r.ok) throw Object.assign(new Error(`settings: ${r.message}`), r);
  };
  /** Moves every timestamp of [uid]'s rules and evidence [days] into the past, as if that long had passed. */
  const travel = async (uid, days) => {
    const back = `interval '${days * 24} hours'`;
    await f.db.query(`UPDATE inbox_rule_evidence SET decided_at = decided_at - ${back} WHERE owner_id = $1`, [uid]);
    await f.db.query(`UPDATE inbox_rules SET counted_from = counted_from - ${back}, conflict_since = conflict_since - ${back},
      last_evidence_at = last_evidence_at - ${back}, expires_at = expires_at - ${back}, disabled_at = disabled_at - ${back},
      last_used_at = last_used_at - ${back}, created_at = created_at - ${back}, updated_at = updated_at - ${back} WHERE owner_id = $1`, [uid]);
  };
  return { ...f, propose, link, receipt, choose, rules, rulesOf, edit, disable, reset, resetAll, fromAction, rulesFor, evidenceOf, ruleRow,
    automation, travel };
}

// ── S2-12: operations, retention, export and notification preferences (20261218110200) ─────────────────────────

export const OPS_VERSION = "20261218110200";
/** The tables it adds: the operator's log and the purge queue (service only), notification preferences and send records
 *  (the owner reads their own). Not in INBOX_TABLES: their own tests (inbox-ops, inbox-retention) check them. */
export const OPS_TABLES = ["clearlist_inbox_ops_log", "inbox_notify_prefs", "inbox_notifications", "inbox_storage_purge"];
/** What the owner reads of them. */
export const OPS_OWNER_TABLES = ["inbox_notify_prefs", "inbox_notifications"];
/** The signed-in client's RPCs (EXECUTE to authenticated only). */
export const OPS_CLIENT_RPCS = ["inbox_export(text,integer)", "inbox_get_notify_prefs()", "inbox_set_notify_prefs(jsonb)"];
/** The service role's: the operator's switches, recall and requeue, the dashboard, retention, the purge queue, the export twin
 *  inbox-api calls, and the notification candidates and records (EXECUTE to service_role only). */
export const OPS_SERVICE_RPCS = ["inbox_set_flag(text,text,text,text)", "inbox_set_breaker(boolean,text,text)",
  "inbox_recall_auto_approved(text,text,text)", "inbox_queue_health()", "inbox_cost_daily(integer)", "inbox_cost_summary(integer)",
  "inbox_ops_alerts()", "inbox_requeue_dead(uuid[],text,text)", "inbox_retention_purge()", "inbox_purge_claim(integer)",
  "inbox_purge_done(text[])", "inbox_export_for(uuid,text,integer)", "inbox_notify_candidates(integer)", "inbox_notify_record(uuid,text,jsonb)"];
/** The auto-filing backstop on inbox_actions (EXECUTE to nobody). */
export const OPS_TRIGGER_FUNCTIONS = ["inbox_hold_auto_file()"];
/** Internal helpers (EXECUTE to nobody; the definers above and pg_cron call them as the owner). */
export const OPS_INTERNAL = ["clearlist_inbox_zone_ok(text)", "clearlist_inbox_notify_zone(uuid)", "clearlist_inbox_notify_json(uuid,timestamp with time zone)",
  "clearlist_inbox_day_of(jsonb)", "clearlist_inbox_action_days(inbox_actions)", "clearlist_inbox_urgent_reason(inbox_actions)",
  "clearlist_inbox_ops_note(text,text,text,jsonb)", "clearlist_inbox_operator_ok(text,text)", "clearlist_inbox_ops_alerts(timestamp with time zone)",
  "clearlist_inbox_retention_purge(timestamp with time zone)", "clearlist_inbox_export(uuid,text,integer)",
  "clearlist_inbox_notify_candidates(timestamp with time zone,integer)"];
/** The flags it seeds, all 'off': per-domain pauses and the two notification switches. */
export const OPS_FLAGS = ["pause:booking", "pause:receipt", "pause:recipe", "pause:link", "notify:digest", "notify:urgent"];
CLIENT_RPCS.push(...OPS_CLIENT_RPCS);
SERVICE_RPCS.push(...OPS_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...OPS_TRIGGER_FUNCTIONS);
FLAGS.push(...OPS_FLAGS);

// ── S1-15: the slice review's follow-ups (20261218120000_inbox_s1_fixes) ───────────────────────────────────────────

export const S1_FIXES_VERSION = "20261218120000";
/** S2-20: replaces three earlier functions in place and the kick (so a test of an earlier file alone skips it too). */
export const LOOSE_ENDS_VERSION = "20261218120200";
/** The guards' limits and the worker's pass leases: service-only, RLS on, the restrictive policy. */
export const S1_FIX_TABLES = ["clearlist_inbox_guards", "inbox_worker_passes"];
/** The client RPCs it adds (EXECUTE to authenticated only). */
export const S1_FIX_CLIENT_RPCS = ["inbox_dismiss_import(uuid)", "inbox_resume_consent_held()"];
/** The service role's (EXECUTE to service_role only). */
export const S1_FIX_SERVICE_RPCS = ["inbox_worker_pass_begin(text)", "inbox_worker_pass_end(text,uuid)", "inbox_reserve_for_job(uuid,uuid)",
  "inbox_import_original(uuid,uuid)", "inbox_kick_allowed(uuid)"];
/** The retention trigger on inbox_imports (EXECUTE to nobody). */
export const S1_FIX_TRIGGER_FUNCTIONS = ["inbox_import_retention()"];
/** Internal helpers (EXECUTE to nobody). */
export const S1_FIX_INTERNAL = ["clearlist_inbox_key_capped(uuid)"];
CLIENT_RPCS.push(...S1_FIX_CLIENT_RPCS);
SERVICE_RPCS.push(...S1_FIX_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...S1_FIX_TRIGGER_FUNCTIONS);

// ── S2-13: what the notifier reads (20261218120100_inbox_notify) ────────────────────────────────────────────────────

export const NOTIFY_VERSION = "20261218120100";
/** Service-only: EXECUTE to service_role alone. */
export const NOTIFY_SERVICE_RPCS = ["inbox_notify_context(uuid)", "inbox_notify_owners(integer)"];
SERVICE_RPCS.push(...NOTIFY_SERVICE_RPCS);

// ── S2-14: Delete Smart Inbox Data (20261218120300_inbox_delete_my_data) ────────────────────────────────────────────

export const DELETE_MY_DATA_VERSION = "20261218120300";
/** The signed-in client's (EXECUTE to authenticated only). */
export const DELETE_MY_DATA_CLIENT_RPCS = ["inbox_delete_my_data()"];
CLIENT_RPCS.push(...DELETE_MY_DATA_CLIENT_RPCS);

// ── S2-22: the final review's SQL lows (20261218130100_inbox_p1_lows) ───────────────────────────────────────────────

export const P1_LOWS_VERSION = "20261218130100";
/** Service-only: EXECUTE to service_role alone. */
export const P1_LOWS_SERVICE_RPCS = ["inbox_action_target_error(uuid,text,jsonb)"];
SERVICE_RPCS.push(...P1_LOWS_SERVICE_RPCS);

// ── GDPR S-01: derived data at the body purge, content-free events (20261218150100_gdpr_inbox_minimise) ────────────

export const GDPR_MINIMISE_VERSION = "20261218150100";
/** The event-detail cleaner on inbox_events and the minimisation on inbox_imports.body_purged_at (EXECUTE to nobody). */
export const GDPR_TRIGGER_FUNCTIONS = ["inbox_events_clean_detail()", "inbox_imports_minimise()"];
TRIGGER_FUNCTIONS.push(...GDPR_TRIGGER_FUNCTIONS);

// ── SL-1: task-based lanes (20261221100000_inbox_smart_lanes) ──────────────────────────────────────────────────────

export const SMART_LANES_VERSION = "20261221100000";
/** ClearList V2's ledger for features beside the inbox: it replaces three ledger functions, so a database without the ledger has none of it. */
export const AI_GATEWAY_VERSION = "20261224100000";
/** The reservation under its new signature: a third, defaulted argument (p_prefer). It replaces S1-15's two-argument one
 *  (S1_FIX_SERVICE_RPCS), so the full surface lists only this one. Service-only, as before. */
export const SMART_LANES_SERVICE_RPCS = ["inbox_reserve_for_job(uuid,uuid,text)"];
SERVICE_RPCS.splice(SERVICE_RPCS.indexOf("inbox_reserve_for_job(uuid,uuid)"), 1, ...SMART_LANES_SERVICE_RPCS);
/** Its switch, seeded 'off' like every inbox flag: lanes by task while on, the job's lane (as before) while off. */
export const SMART_LANES_FLAG = "lanes:task";
FLAGS.push(SMART_LANES_FLAG);

// ── V2 P4: choosing a destination (20261225100000_inbox_destinations) ──────────────────────────────────────────────

export const DESTINATIONS_VERSION = "20261225100000";
/** Service-only, RLS on, the restrictive policy: the owner reads them through inbox_state_v2 and inbox_autonomy. */
export const DESTINATIONS_TABLES = ["inbox_import_details", "inbox_destinations", "inbox_autonomy"];
/** What the newer apps call (EXECUTE to authenticated only). */
export const DESTINATIONS_CLIENT_RPCS = ["inbox_state_v2(text,integer,integer)", "inbox_choose(uuid,integer,uuid,jsonb,jsonb)",
  "inbox_resume(uuid,uuid)", "inbox_release(uuid,uuid,text)", "inbox_ack_choice(uuid,uuid,jsonb,text)", "inbox_autonomy()",
  "inbox_set_autonomy(text,text)"];
/** The worker's (EXECUTE to service_role only). */
export const DESTINATIONS_SERVICE_RPCS = ["inbox_worker_trips(uuid,uuid)", "inbox_worker_details(uuid,uuid,jsonb)"];
/** The helpers the auto-filing gate calls as whoever writes the action (EXECUTE to service_role only). */
export const DESTINATIONS_GATE = ["clearlist_inbox_target(uuid,text,uuid)", "clearlist_inbox_action_types(text,jsonb)"];
/** Empties what was read when an import's body goes (EXECUTE to nobody). */
export const DESTINATIONS_TRIGGER_FUNCTIONS = ["inbox_import_details_minimise()"];
/** Internal helpers (EXECUTE to nobody). */
export const DESTINATIONS_INTERNAL = ["clearlist_inbox_as_event(jsonb)", "clearlist_inbox_action_v2(uuid)", "clearlist_inbox_last_said(uuid,uuid)",
  "clearlist_inbox_import_v2(uuid)", "clearlist_inbox_answer_v2(uuid)", "clearlist_inbox_ask_again(uuid,text)"];
/** Its switch, seeded 'off'. */
export const DESTINATIONS_FLAG = "destinations";
// inbox_autonomy hangs off the account like inbox_notify_prefs, not off an import, so it isn't in INBOX_TABLES either.
INBOX_TABLES.push("inbox_import_details", "inbox_destinations");
CLIENT_RPCS.push(...DESTINATIONS_CLIENT_RPCS);
SERVICE_RPCS.push(...DESTINATIONS_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...DESTINATIONS_TRIGGER_FUNCTIONS);
FLAGS.push(DESTINATIONS_FLAG);

// ── V2 P4: closing a reviewed change, printed quotes, learned filing (20261231100000_inbox_reviewed) ──────────────────

/** Edits functions from the rules, destinations and AI measures files in place, so a world without one of those skips it too. */
export const REVIEWED_VERSION = "20261231100000";
/** Service-only like inbox_autonomy, and like it off the account, not an import, so it isn't in INBOX_TABLES. */
export const REVIEWED_TABLES = ["inbox_learned_filing"];
export const REVIEWED_CLIENT_RPCS = ["inbox_mark_reviewed(uuid,integer)", "inbox_learned_filing()", "inbox_set_learned_filing(boolean)"];
/** What the rules' evidence hook calls as whoever writes the action (EXECUTE to service_role only). */
export const REVIEWED_GATE = ["clearlist_inbox_was_reviewed(uuid)"];
/** Internal helpers (EXECUTE to nobody). */
export const REVIEWED_INTERNAL = ["clearlist_inbox_shown_rule(inbox_rules,boolean,timestamptz)", "clearlist_inbox_quote(text)",
  "clearlist_inbox_quotes(uuid)"];
CLIENT_RPCS.push(...REVIEWED_CLIENT_RPCS);

// ── V2 UNI: any kind of capture (20270101100000_universal_items) ───────────────────────────────────────────────────

export const UNIVERSAL_VERSION = "20270101100000";
/** Service-only, RLS on, the restrictive policy: the owner reads it through inbox_state_v2. */
export const UNIVERSAL_TABLES = ["inbox_understandings", "inbox_origins"];
/** The worker's (EXECUTE to service_role only). */
export const UNIVERSAL_SERVICE_RPCS = ["inbox_worker_understood(uuid,uuid,jsonb)", "inbox_worker_understand(uuid,uuid,jsonb,jsonb)",
  "inbox_worker_item(uuid,uuid)"];
/** Empties the reading when an import's body goes (EXECUTE to nobody). */
export const UNIVERSAL_TRIGGER_FUNCTIONS = ["inbox_understandings_minimise()"];
/** Internal helpers (EXECUTE to nobody): the whole page, an item as its owner may change it, and the check of accepted details. */
export const UNIVERSAL_INTERNAL = ["clearlist_inbox_state_all(text,integer)", "clearlist_inbox_item(uuid,uuid)",
  "clearlist_inbox_check_details(uuid,jsonb,uuid,jsonb)"];
/** Its switch, seeded 'off'. */
export const UNIVERSAL_FLAG = "universal";
INBOX_TABLES.push(...UNIVERSAL_TABLES);
SERVICE_RPCS.push(...UNIVERSAL_SERVICE_RPCS);

/** 20270104100000_inbox_breaker_probe: after the provider turned the account away, one capture at a time tries again.
 *  It edits clearlist_ai_call_begin, so a database without the gateway's ledger file leaves it out too. */
export const BREAKER_PROBE_VERSION = "20270104100000";
/** The worker's (EXECUTE to service_role only). */
export const BREAKER_PROBE_SERVICE_RPCS = ["inbox_breaker_probe_claim()", "inbox_breaker_probe_bind(uuid)", "inbox_breaker_probe_end(uuid,boolean)"];
SERVICE_RPCS.push(...BREAKER_PROBE_SERVICE_RPCS);
/** 20270106100000_inbox_worker_saved: what the person's other captures were saved as (EXECUTE to service_role only). */
export const SAVED_BEFORE_VERSION = "20270106100000";
export const SAVED_BEFORE_SERVICE_RPCS = ["inbox_worker_saved(uuid,uuid)"];
SERVICE_RPCS.push(...SAVED_BEFORE_SERVICE_RPCS);
/** 20270112100000_inbox_link_described: a task for the call a link can do without (EXECUTE to service_role only). */
export const LINK_DESCRIBED_VERSION = "20270112100000";
export const LINK_DESCRIBED_SERVICE_RPCS = ["inbox_reserve_if_free(uuid,uuid)"];
SERVICE_RPCS.push(...LINK_DESCRIBED_SERVICE_RPCS);
/** 20270107100000_list_about: a third feature on the ledger, 'lists' (docs/clearlist-v2/ARCHITECTURE.md A12). It widens the gateway
 *  file's checks and edits clearlist_ai_reserve, so a database without that file leaves it out too. */
export const LIST_ABOUT_VERSION = "20270107100000";
/** 20270111100000_recipe_pictures: a fourth feature, 'recipes'. It edits what the file above made, so a database without that
 *  leaves it out too. */
export const RECIPE_PICTURES_VERSION = "20270111100000";
/** 20270108100000_ai_lists: the lists the AI may see. It builds on the file above, so a database without that leaves it out too. */
export const AI_LISTS_VERSION = "20270108100000";
/** The worker's (EXECUTE to service_role only). */
export const AI_LISTS_SERVICE_RPCS = ["inbox_worker_list_menu(uuid,uuid)"];
/** Its switch, seeded 'off'. */
export const AI_LISTS_FLAG = "lists_menu";
SERVICE_RPCS.push(...AI_LISTS_SERVICE_RPCS);
FLAGS.push(AI_LISTS_FLAG);
/** 20270109100000_ai_feature_month_cap: a feature's own cap for the month. It edits the gateway file's function, so a database
 *  without that file leaves it out too. */
export const MONTH_CAP_VERSION = "20270109100000";
/** 20270110100000_ai_list_renamed: a shared list somebody else renames is locked again. It needs the lists' file, so a database
 *  without that leaves it out too. */
export const AI_LIST_RENAMED_VERSION = "20270110100000";
/** 20270105100000_inbox_paused_reason: edits inbox_defer_job, so a database without the queue's files leaves it out too. */
export const PAUSED_REASON_VERSION = "20270105100000";
TRIGGER_FUNCTIONS.push(...UNIVERSAL_TRIGGER_FUNCTIONS);
FLAGS.push(UNIVERSAL_FLAG);
/** The checks it replaces with wider ones: `gone(b, a)` of an older migration's "it only adds" test leaves these out. */
export const UNIVERSAL_WIDENED = /^con:inbox_(actions:inbox_actions_(kind_values|review_only)|destinations:inbox_destinations_(kind_values|target)):/;

// ── An import that proposes nothing can be dismissed (20270102100000_inbox_dismiss_needs_review) ────────────────────

/** Replaces S1-15's inbox_dismiss_import in place (so a test that applies 20261218120000 itself skips it too). */
export const DISMISS_REVIEW_VERSION = "20270102100000";
