// The part of PostgREST the apps use, over PGlite: one transaction per request, run as the caller's own role, so row-level
// security, grants, triggers and refusals are the real ones. Anything the apps don't send is refused, never guessed.

const ident = (name) => `"${name.replaceAll('"', '""')}"`;
const json = (status, body, headers = {}) => new Response(body === null ? null : typeof body === "string" ? body : JSON.stringify(body),
  { status, headers: { ...(body === null ? {} : { "Content-Type": "application/json" }), ...headers } });

/** A refusal in PostgREST's own shape. */
export class RestError extends Error {
  constructor(status, code, message, details = null, hint = null) { super(message); Object.assign(this, { status, code, details, hint }); }
}
const bad = (message) => new RestError(400, "PGRST100", message);

/** The HTTP status PostgREST gives a SQLSTATE. */
export function statusOf(code, anon) {
  if (code === "42501") return anon ? 401 : 403;
  if (code === "23503" || code === "23505") return 409;
  if (code === "42P01" || code === "42883") return 404;
  if (/^28/.test(code)) return 403;
  if (/^(08|53|57)/.test(code)) return 503;
  if (/^(22|23|42|P0|21)/.test(code)) return 400;
  return 500;
}

export const errorResponse = (e, anon) => e instanceof RestError
  ? json(e.status, { code: e.code, message: e.message, details: e.details, hint: e.hint })
  : typeof e?.code === "string" && /^[0-9A-Z]{5}$/.test(e.code)
    ? json(statusOf(e.code, anon), { code: e.code, message: e.message, details: e.detail ?? null, hint: e.hint ?? null })
    : json(500, { code: "XX000", message: "Internal error", details: null, hint: null });

/** Runs `fn(tx)` in one transaction as `who` ({ role, uid }), which sees exactly what PostgREST's request would. */
export const asRole = (db, who, fn) => db.transaction(async (tx) => {
  await tx.query("SELECT set_config('request.jwt.claim.sub', $1, true), set_config('request.jwt.claim.role', $2, true), set_config('TimeZone', 'UTC', true)", [who.uid ?? "", who.role]);
  await tx.exec(`SET LOCAL ROLE ${{ anon: "anon", authenticated: "authenticated", service_role: "service_role" }[who.role]}`);
  return await fn(tx);
});

/** Splits at commas outside brackets and quotes. */
function split(text) {
  const out = [];
  let depth = 0, quoted = false, from = 0;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted) { if (c === "\\") i++; else if (c === '"') quoted = false; }
    else if (c === '"') quoted = true;
    else if (c === "(") depth++;
    else if (c === ")") depth--;
    else if (c === "," && depth === 0) { out.push(text.slice(from, i)); from = i + 1; }
  }
  out.push(text.slice(from));
  return out;
}
const unquote = (v) => /^".*"$/s.test(v) ? v.slice(1, -1).replace(/\\(.)/gs, "$1") : v;

const COMPARE = { eq: "=", neq: "<>", gt: ">", gte: ">=", lt: "<", lte: "<=" };

/** What a table's rows and a function's arguments look like, read once each. */
export function catalog(db) {
  const tables = new Map(), functions = new Map();
  const keep = async (map, name, sql) => { if (!map.has(name)) map.set(name, (await db.query(sql, [name])).rows); return map.get(name); };
  return {
    columns: async (table) => new Map((await keep(tables, table, `SELECT a.attname AS name, format_type(a.atttypid, a.atttypmod) AS type, COALESCE(i.indisprimary, false) AS pk
      FROM pg_attribute a LEFT JOIN pg_index i ON i.indrelid = a.attrelid AND i.indisprimary AND a.attnum = ANY (i.indkey)
      WHERE a.attrelid = to_regclass('public.' || quote_ident($1)) AND a.attnum > 0 AND NOT a.attisdropped ORDER BY a.attnum`)).map((c) => [c.name, c])),
    overloads: (fn) => keep(functions, fn, `SELECT p.proretset AS "set", p.prorettype = 'void'::regtype AS void, p.pronargs - p.pronargdefaults AS required,
        COALESCE((SELECT json_agg(json_build_object('name', p.proargnames[k], 'type', format_type(p.proargtypes[k - 1], NULL)) ORDER BY k) FROM generate_series(1, p.pronargs) k), '[]') AS args
      FROM pg_proc p WHERE p.pronamespace = 'public'::regnamespace AND p.proname = $1`),
  };
}

/** Calls public.`fn` as `who` with named arguments; { text } (JSON) or { void: true }. */
export async function callFunction(db, cat, who, fn, args) {
  const given = Object.keys(args);
  const shape = (await cat.overloads(fn)).find((s) => given.every((g) => s.args.some((a) => a.name === g)) && s.args.slice(0, s.required).every((a) => given.includes(a.name)));
  if (!shape) throw new RestError(404, "PGRST202", `Could not find the function public.${fn} in the schema cache`);
  const used = shape.args.filter((a) => given.includes(a.name));
  const from = used.length ? `FROM json_to_record($1::json) AS a(${used.map((a) => `${ident(a.name)} ${a.type}`).join(", ")})` : "";
  const call = `public.${ident(fn)}(${used.map((a) => `${ident(a.name)} => a.${ident(a.name)}`).join(", ")})`;
  const params = used.length ? [JSON.stringify(args)] : [];
  if (shape.void) { await asRole(db, who, (tx) => tx.query(`SELECT ${call} ${from}`, params)); return { void: true }; }
  const sql = shape.set ? `SELECT COALESCE(json_agg(r), '[]')::text AS r FROM ${from ? `${from.slice(5)}, LATERAL ` : ""}${call} AS r` : `SELECT to_json(${call})::text AS r ${from}`;
  return { text: (await asRole(db, who, (tx) => tx.query(sql, params))).rows[0].r ?? "null" };
}

/** A client as the Edge functions' `serviceAdapter`: rpc as the service role, never throwing a database refusal. */
export function serviceRpc(db, cat) {
  return async (fn, args = {}) => {
    try {
      const r = await callFunction(db, cat, { role: "service_role" }, fn, args);
      return { data: r.void ? null : JSON.parse(r.text), error: null };
    } catch (e) {
      if (e instanceof RestError || typeof e?.code === "string") return { data: null, error: { code: e.code, message: e.message, details: e.detail ?? e.details ?? null, hint: e.hint ?? null } };
      throw e;
    }
  };
}

/** A query string as SQL: the filters, order, limit and columns the apps write. */
function plan(params, columns) {
  const values = [];
  const column = (name) => {
    const c = columns.get(name);
    if (!c) throw new RestError(400, "42703", `column ${name} does not exist`);
    return c;
  };
  const term = (name, rest) => {
    const c = column(name), col = ident(name);
    if (rest.startsWith("not.")) return `NOT (${term(name, rest.slice(4))})`;
    const dot = rest.indexOf("."), op = rest.slice(0, dot), value = rest.slice(dot + 1);
    if (op === "is") {
      if (!["null", "true", "false"].includes(value)) throw bad("unreadable filter");
      return `${col} IS ${value.toUpperCase()}`;
    }
    if (op === "in") {
      if (!/^\(.*\)$/s.test(value)) throw bad("unreadable filter");
      const list = value === "()" ? [] : split(value.slice(1, -1)).map(unquote);
      return list.length ? `${col} IN (${list.map((v) => `$${values.push(v)}::text::${c.type}`).join(", ")})` : "false";
    }
    if (!Object.hasOwn(COMPARE, op)) throw bad("a filter the bench doesn't know");
    return `${col} ${COMPARE[op]} $${values.push(unquote(value))}::text::${c.type}`;
  };
  const group = (text, join) => {
    if (!/^\(.*\)$/s.test(text)) throw bad("unreadable filter");
    return `(${split(text.slice(1, -1)).map((part) => {
      const nested = /^(and|or)(\(.*\))$/s.exec(part);
      if (nested) return group(nested[2], nested[1]);
      const dot = part.indexOf(".");
      return term(part.slice(0, dot), part.slice(dot + 1));
    }).join(` ${join.toUpperCase()} `)})`;
  };
  const out = { where: [], order: "", limit: "", select: "*", values, conflict: null };
  for (const [key, value] of params) {
    if (key === "select") {
      if (value !== "*") out.select = value.split(",").map((n) => ident(column(n.trim()).name)).join(", ");
    } else if (key === "order") {
      out.order = ` ORDER BY ${value.split(",").map((o) => {
        const [name, ...how] = o.split(".");
        if (how.some((h) => !["asc", "desc", "nullsfirst", "nullslast"].includes(h))) throw bad("unreadable order");
        return `${ident(column(name).name)}${how.includes("desc") ? " DESC" : ""}${how.includes("nullsfirst") ? " NULLS FIRST" : how.includes("nullslast") ? " NULLS LAST" : ""}`;
      }).join(", ")}`;
    } else if (key === "limit" || key === "offset") {
      if (!/^\d{1,6}$/.test(value)) throw bad("unreadable limit");
      out.limit += ` ${key.toUpperCase()} ${value}`;
    } else if (key === "on_conflict") out.conflict = value.split(",").map((n) => ident(column(n.trim()).name));
    else if (key === "or" || key === "and") out.where.push(group(value, key));
    else out.where.push(term(key, value));
  }
  out.filter = () => out.where.length ? ` WHERE ${out.where.join(" AND ")}` : "";
  return out;
}

/** An insert or an upsert of one or many rows with the same keys. */
function insertion(table, columns, p, body, prefer) {
  const rows = Array.isArray(body) ? body : [body];
  if (!rows.length) return { rows: "[]" };
  const keys = Object.keys(rows[0]);
  if (rows.some((r) => Object.keys(r).length !== keys.length || keys.some((k) => !Object.hasOwn(r, k)))) throw new RestError(400, "PGRST102", "All object keys must match");
  for (const k of keys) if (!columns.has(k)) throw new RestError(400, "PGRST204", `Could not find the '${k}' column of '${table}' in the schema cache`);
  const cols = keys.map(ident).join(", ");
  const conflict = p.conflict ?? [...columns.values()].filter((c) => c.pk).map((c) => ident(c.name));
  const merge = prefer.includes("resolution=merge-duplicates") ? ` ON CONFLICT (${conflict.join(", ")}) DO UPDATE SET ${keys.map((k) => `${ident(k)} = EXCLUDED.${ident(k)}`).join(", ")}`
    : prefer.includes("resolution=ignore-duplicates") ? ` ON CONFLICT (${conflict.join(", ")}) DO NOTHING` : "";
  const sql = `INSERT INTO public.${ident(table)} (${cols}) SELECT ${cols} FROM json_populate_recordset(NULL::public.${ident(table)}, $1::json)${merge}`;
  return { sql, values: [JSON.stringify(rows)] };
}

/** One request to /rest/v1/<table> or /rest/v1/rpc/<fn>, as `who`. `allowed` is { tables, functions } of names. */
export async function rest(db, cat, who, request, allowed) {
  const url = new URL(request.url), anon = who.role === "anon";
  const name = decodeURIComponent(url.pathname.replace(/^\/rest\/v1\//, ""));
  const prefer = request.headers.get("Prefer") ?? "";
  try {
    const text = request.method === "GET" ? "" : await request.text();
    let body = null;
    try { body = text ? JSON.parse(text) : null; } catch { throw new RestError(400, "PGRST102", "Empty or invalid json"); }
    if (name.startsWith("rpc/")) {
      const fn = name.slice(4);
      if (request.method !== "POST") throw new RestError(405, "PGRST117", "Use POST");
      if (!allowed.functions(fn)) throw new RestError(404, "PGRST202", `Could not find the function public.${fn} in the schema cache`);
      const r = await callFunction(db, cat, who, fn, body ?? {});
      return r.void ? json(204, null) : json(200, r.text);
    }
    const columns = allowed.tables(name) ? await cat.columns(name) : new Map();
    if (!columns.size) throw new RestError(404, "PGRST205", `Could not find the table 'public.${name}' in the schema cache`);
    const p = plan(url.searchParams, columns), table = `public.${ident(name)}`, back = prefer.includes("return=representation");
    if (request.method === "GET") {
      const r = await asRole(db, who, (tx) => tx.query(`SELECT COALESCE(json_agg(r), '[]')::text AS r FROM (SELECT ${p.select} FROM ${table}${p.filter()}${p.order}${p.limit}) r`, p.values));
      return json(200, r.rows[0].r);
    }
    let sql, values;
    if (request.method === "POST") {
      const w = insertion(name, columns, p, body ?? {}, prefer);
      if (w.rows) return json(201, back ? w.rows : null);
      ({ sql, values } = w);
    } else if (request.method === "PATCH") {
      const keys = Object.keys(body ?? {});
      for (const k of keys) if (!columns.has(k)) throw new RestError(400, "PGRST204", `Could not find the '${k}' column of '${name}' in the schema cache`);
      if (!p.where.length || !keys.length) throw bad("a change needs a filter and a value");
      values = [...p.values, JSON.stringify(body)];
      sql = `UPDATE ${table} SET ${keys.map((k) => `${ident(k)} = (SELECT v.${ident(k)} FROM json_populate_record(NULL::${table}, $${values.length}::json) v)`).join(", ")}${p.filter()}`;
    } else if (request.method === "DELETE") {
      if (!p.where.length) throw bad("a removal needs a filter");
      values = p.values;
      sql = `DELETE FROM ${table}${p.filter()}`;
    } else throw new RestError(405, "PGRST117", "Unsupported method");
    const r = await asRole(db, who, (tx) => back ? tx.query(`WITH r AS (${sql} RETURNING ${p.select}) SELECT COALESCE(json_agg(r), '[]')::text AS r FROM r`, values) : tx.query(sql, values));
    const status = request.method === "POST" ? 201 : back ? 200 : 204;
    return json(status, back ? r.rows[0].r : null);
  } catch (e) { return errorResponse(e, anon); }
}
