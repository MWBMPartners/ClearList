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
// S1-07 (ingest) uses register(), resolve(), storage and serviceClient().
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
export const INBOX_TABLES = [...OWNER_TABLES, ...OPERATOR_TABLES];
/** What a client may read of inbox_capture_keys: every column but key_hash. */
export const KEY_COLUMNS = "id, owner_id, platform, device_id, label, created_at, expires_at, last_used_at, revoked_at";
/** The authenticated clients' RPCs (EXECUTE to authenticated only). */
export const CLIENT_RPCS = ["inbox_get_settings()", "inbox_set_settings(jsonb)", "inbox_grant_consent(integer)", "inbox_revoke_consent()",
  "inbox_register_capture_key(text,uuid,text)", "inbox_revoke_capture_key(uuid)"];
/** The service role's (EXECUTE to service_role only). */
export const SERVICE_RPCS = ["inbox_flag_on(text,uuid)", "inbox_consent_ok(uuid)", "inbox_record_event(uuid,uuid,text,text,jsonb)",
  "inbox_settings_json(uuid)", "inbox_resolve_capture_key(text)"];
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
CLIENT_RPCS.push(...DEVICE_RPCS);
SERVICE_RPCS.push(...DEVICE_SERVICE_RPCS);
TRIGGER_FUNCTIONS.push(...DEVICE_TRIGGER_FUNCTIONS);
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
 * [times] calls of [op] ("upload", "remove", "createSignedUrl" or "download") answer a 503, as an outage would.
 */
export function storageClient(f) {
  const calls = [];
  const bytes = new Map();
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
    fail(op, times = 1) { outages.set(op, times); },
    from(bucket) {
      return {
        async upload(name, body, { contentType, upsert = false } = {}) {
          calls.push(["upload", bucket, name, contentType]);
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
