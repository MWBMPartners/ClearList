// Smart Inbox device RPCs (20261218100200_inbox_device_rpcs; docs/universal-inbox/PLAN.md §1, §6 and §7, batch S1-06):
// the state poll and its unresolved count, decisions with optimistic versions, the one-device apply lease, the
// idempotent acknowledgement, the recorded undo, and the SQL twin of contract.ts validateActionPayload. The callers are
// trip-ai-fixture.mjs's 9 ACTORS; Olive (owner) and Xavi (other) have inboxes, and Pat's (deleting) account deletion
// has started.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";
import { ACTORS, DEVICE_RPCS, DEVICE_SERVICE_RPCS, DEVICE_TRIGGER_FUNCTIONS, IMPORT_STATUSES, inboxDeviceFixture, other, owner, pending,
  stranger, UNRESOLVED_STATUSES } from "./inbox-fixture.mjs";

const vectors = JSON.parse(await readFile(new URL("./inbox-contract-vectors.json", import.meta.url), "utf8"));
const itemActions = JSON.parse(await readFile(new URL("./inbox-item-action-vectors.json", import.meta.url), "utf8"));

async function withFixture(fn) {
  const f = await inboxDeviceFixture();
  try { await fn(f); } finally { await f.db.close(); }
}

const U = n => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
/** Two of Olive's devices. */
const A = randomUUID(), B = randomUUID();
/** Asserts [r] is a refusal with SQLSTATE [code] and HINT [hint]; its DETAIL, parsed when it is JSON. */
const refused = (r, code, hint, label) => {
  assert.equal(r.ok, false, `${label ?? ""} should be refused (${hint}), got ${JSON.stringify(r.data)?.slice(0, 200)}`);
  assert.deepEqual([r.code, r.hint], [code, hint], `${label ?? ""}: ${r.message}`);
  try { return JSON.parse(r.detail); } catch { return r.detail; }
};
/** Asserts [r] succeeded; its data. */
const ok = (r, label) => {
  assert.equal(r.ok, true, `${label ?? ""}: ${r.message} ${r.hint} ${r.detail ?? ""}`);
  return r.data;
};
const stale = (r, label) => refused(r, "P0001", "stale_version", label);
const notFound = (r, label) => refused(r, "P0002", "not_found", label);
const invalidRequest = (r, label) => refused(r, "22023", "invalid_request", label);
const invalidState = (r, label) => refused(r, "P0001", "invalid_state", label);
/** The action's state, version and lease as stored. */
const lease = async (f, id) => {
  const a = await f.actionRow(id);
  return { state: a.state, version: a.version, claim_device: a.claim_device };
};

// ── The payload check ─────────────────────────────────────────────────────────────────────────────────────────

const plan = (over = {}) => ({ kind: "flight", title: "LHR to FCO", ...over });
const trip = (plans, over = {}) => ({ new_ids: { plans: plans.map((_, i) => U(100 + i)) }, plans, ...over });
const receipt = (over = {}) => ({ new_ids: { receipt: U(1), items: [U(2)] }, merchant: "Tesco", purchased_on: "2026-12-17", currency: "GBP",
  total_minor: 1234, items: [{ name: "Milk", total_minor: 1234 }], ...over });
const line = (over = {}) => receipt({ items: [{ name: "Milk", total_minor: 1234, ...over }] });
const recipe = (over = {}) => ({ new_ids: { recipe: U(1) }, title: "Ragu", ingredients: ["Beef"], steps: ["Cook"], ...over });
const link = (over = {}) => ({ new_ids: { item: U(1) }, url: "https://example.test/", ...over });
/** A payload as raw JSON text with [field]'s value written as [raw], so numbers keep the digits JavaScript would round. */
const rawWith = (payload, field, raw) => JSON.stringify(payload).replace(`"${field}":"@"`, `"${field}":${raw}`);
const nest = (depth, leaf) => { let v = leaf; for (let i = 0; i < depth; i++) v = { a: v }; return v; };
const emoji = n => "🛫".repeat(n);

/** [name, kind, payload (an object, or raw JSON text)] on which SQL and TypeScript must give the same answer. */
const AGREE = [
  // trip.add_plans: a time or a day for each end, never both (CONTRACT §8's date-only plans).
  ["date-only plan", "trip.add_plans", trip([plan({ start_date: "2027-03-01", end_date: "2027-03-03" })])],
  ["date start, timed end", "trip.add_plans", trip([plan({ start_date: "2027-03-01", ends_at: "2027-03-01T18:00:00+01:00" })])],
  ["timed start, date end", "trip.add_plans", trip([plan({ starts_at: "2027-03-01T08:00:00Z", end_date: "2027-03-02" })])],
  ["timed plan", "trip.add_plans", trip([plan({ starts_at: "2027-03-01T08:00:00Z", ends_at: "2027-03-01T10:00:00.250-05:30" })])],
  ["time and date for the start", "trip.add_plans", trip([plan({ starts_at: "2027-03-01T08:00:00Z", start_date: "2027-03-01" })])],
  ["time and date for the end", "trip.add_plans", trip([plan({ ends_at: "2027-03-01T08:00:00Z", end_date: "2027-03-01" })])],
  ["null start_date", "trip.add_plans", trip([plan({ start_date: null })])],
  ["null starts_at", "trip.add_plans", trip([plan({ starts_at: null })])],
  ["29 February in a common year", "trip.add_plans", trip([plan({ start_date: "2027-02-29" })])],
  ["29 February in a leap year", "trip.add_plans", trip([plan({ end_date: "2028-02-29" })])],
  ["29 February of year 0", "trip.add_plans", trip([plan({ start_date: "0000-02-29" })])],
  ["31 April", "trip.add_plans", trip([plan({ start_date: "2027-04-31" })])],
  ["unpadded date", "trip.add_plans", trip([plan({ end_date: "2027-3-01" })])],
  ["numeric date", "trip.add_plans", trip([plan({ end_date: 20270301 })])],
  ["date with a time", "trip.add_plans", trip([plan({ start_date: "2027-03-01T00:00:00Z" })])],
  ["30 February as a timestamp (Date.parse rolls it over)", "trip.add_plans", trip([plan({ starts_at: "2027-02-30T10:00:00Z" })])],
  ["24:00", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T24:00:00Z" })])],
  ["24:00:00.001", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T24:00:00.001Z" })])],
  ["24:01", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T24:01:00Z" })])],
  ["second 60", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T23:59:60Z" })])],
  ["offset +23:59", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T10:00:00+23:59" })])],
  ["offset +24:00", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T10:00:00+24:00" })])],
  ["month 13", "trip.add_plans", trip([plan({ ends_at: "2027-13-01T10:00:00Z" })])],
  ["no zone", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T10:00:00" })])],
  ["lower-case t and z", "trip.add_plans", trip([plan({ starts_at: "2027-01-01t10:00:00z" })])],
  ["four fraction digits", "trip.add_plans", trip([plan({ starts_at: "2027-01-01T10:00:00.1234Z" })])],
  ["a new trip with dates", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] },
    new_trip: { title: "Rome", destination: "Rome", start_date: "2027-03-01", end_date: "2027-03-07" } })],
  ["a new trip with a bad date", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] }, new_trip: { title: "Rome", end_date: "2027-03-32" } })],
  ["a null new trip", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] }, new_trip: null })],
  ["a new trip without its id", "trip.add_plans", trip([plan()], { new_trip: { title: "Rome" } })],
  ["a trip id without a new trip", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] } })],
  ["a new trip with an extra field", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] }, new_trip: { title: "Rome", notes: "x" } })],
  ["a new trip with a null destination", "trip.add_plans", trip([plan()], { new_ids: { trip: U(9), plans: [U(100)] }, new_trip: { title: "Rome", destination: null } })],
  ["a bad trip id", "trip.add_plans", trip([plan()], { new_ids: { trip: "trip-1", plans: [U(100)] }, new_trip: { title: "Rome" } })],
  ["a plan with an extra field", "trip.add_plans", trip([plan({ notes: "aisle seat" })])],
  ["no plans", "trip.add_plans", trip([])],
  ["21 plans", "trip.add_plans", trip(Array.from({ length: 21 }, () => plan()))],
  ["20 plans", "trip.add_plans", trip(Array.from({ length: 20 }, () => plan()))],
  ["plans not a list", "trip.add_plans", { new_ids: { plans: [U(1)] }, plans: plan() }],
  ["plan ids that differ only in case", "trip.add_plans", { new_ids: { plans: [U(1), U(1).toUpperCase()] }, plans: [plan(), plan()] }],
  ["one plan id short", "trip.add_plans", { new_ids: { plans: [U(1)] }, plans: [plan(), plan()] }],
  ["an upper-case plan id", "trip.add_plans", { new_ids: { plans: [randomUUID().toUpperCase()] }, plans: [plan()] }],
  ["a plan that is a string", "trip.add_plans", { new_ids: { plans: [U(1)] }, plans: ["flight"] }],
  ["a cruise", "trip.add_plans", trip([plan({ kind: "cruise" })])],
  ["200 emoji in a title", "trip.add_plans", trip([plan({ title: emoji(200) })])],
  ["201 emoji in a title", "trip.add_plans", trip([plan({ title: emoji(201) })])],
  ["an empty title", "trip.add_plans", trip([plan({ title: "" })])],
  ["a 300-character place", "trip.add_plans", trip([plan({ place: "p".repeat(300) })])],
  ["a 301-character place", "trip.add_plans", trip([plan({ place: "p".repeat(301) })])],
  ["a 101-character reference", "trip.add_plans", trip([plan({ reference: "r".repeat(101) })])],
  ["an unknown new_ids key", "trip.add_plans", trip([plan()], { new_ids: { plans: [U(100)], receipt: U(2) } })],
  // Owners, at any depth up to 8, and any spelling.
  ["an owner in a plan", "trip.add_plans", trip([plan({ ownerId: U(5) })])],
  ["User-ID deep in an extra field", "list.add_link", link({ extra: nest(3, { "User-ID": 1 }) })],
  ["an owner at depth 8", "list.add_link", link({ extra: nest(7, { uid: 1 }) })],
  ["an owner at depth 9 (past the walk; the extra field still fails)", "list.add_link", link({ extra: nest(8, { uid: 1 }) })],
  ["a tenant inside an array", "list.add_link", link({ extra: [[{ TENANT_ID: 1 }]] })],
  ["an owner among new_ids", "list.add_link", link({ new_ids: { item: U(1), user: U(2) } })],
  // receipt.create
  ["a receipt", "receipt.create", receipt()],
  ["a receipt with no lines", "receipt.create", receipt({ new_ids: { receipt: U(1), items: [] }, items: [] })],
  ["a quantity of 2.5", "receipt.create", line({ quantity: 2.5 })],
  ["a quantity of 0", "receipt.create", line({ quantity: 0 })],
  ["a negative quantity", "receipt.create", line({ quantity: -1 })],
  ["a quantity as text", "receipt.create", line({ quantity: "2" })],
  ["a null quantity", "receipt.create", line({ quantity: null })],
  ["a quantity that rounds to 0", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "1e-400")],
  ["a quantity that overflows", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "1e309")],
  ["a quantity of 1e308", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "1e308")],
  ["the smallest subnormal quantity", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "5e-324")],
  ["the largest safe total", "receipt.create", receipt({ total_minor: 9007199254740991 })],
  ["a total past the safe range", "receipt.create", rawWith(receipt({ total_minor: "@" }), "total_minor", "9007199254740992")],
  ["a total written 1e2", "receipt.create", rawWith(receipt({ total_minor: "@" }), "total_minor", "1e2")],
  ["a total written 1.0", "receipt.create", rawWith(receipt({ total_minor: "@" }), "total_minor", "1.0")],
  ["a negative total", "receipt.create", receipt({ total_minor: -1 })],
  ["a fractional total", "receipt.create", receipt({ total_minor: 1.5 })],
  ["a total as text", "receipt.create", receipt({ total_minor: "1234" })],
  ["a fractional line total", "receipt.create", line({ total_minor: 0.5 })],
  ["currency gbp", "receipt.create", receipt({ currency: "gbp" })],
  ["currency GB", "receipt.create", receipt({ currency: "GB" })],
  ["purchased 29 February 2026", "receipt.create", receipt({ purchased_on: "2026-02-29" })],
  ["a 201-character merchant", "receipt.create", receipt({ merchant: "m".repeat(201) })],
  ["a 300-character line", "receipt.create", line({ name: "n".repeat(300) })],
  ["a 301-character line", "receipt.create", line({ name: "n".repeat(301) })],
  ["a line with an extra field", "receipt.create", line({ sku: "1" })],
  ["line ids short", "receipt.create", receipt({ new_ids: { receipt: U(1), items: [] } })],
  ["a bad receipt id", "receipt.create", receipt({ new_ids: { receipt: "r1", items: [U(2)] } })],
  ["201 lines", "receipt.create", receipt({ new_ids: { receipt: U(1), items: Array.from({ length: 201 }, (_, i) => U(200 + i)) },
    items: Array.from({ length: 201 }, () => ({ name: "x", total_minor: 1 })) })],
  // S2-10 (S1-L4): the receipt quantity bound. The subnormal case moved here from SQL_STRICTER: both sides now refuse it.
  ["a quantity that JavaScript rounds up to the smallest subnormal", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "3e-324")],
  ["a quantity of 999", "receipt.create", line({ quantity: 999 })],
  ["a quantity of 1000", "receipt.create", line({ quantity: 1000 })],
  ["a quantity of 1.5", "receipt.create", line({ quantity: 1.5 })],
  // recipe.create
  ["a recipe", "recipe.create", recipe({ source_url: "https://example.test/ragu", servings: 4, suggested_items: [{ name: "Beef", status: "not_on_list" }] })],
  ["servings 0", "recipe.create", recipe({ servings: 0 })],
  ["servings 1001", "recipe.create", recipe({ servings: 1001 })],
  ["servings 2.5", "recipe.create", recipe({ servings: 2.5 })],
  ["servings as text", "recipe.create", recipe({ servings: "4" })],
  ["servings written 4.0", "recipe.create", rawWith(recipe({ servings: "@" }), "servings", "4.0")],
  ["no ingredients", "recipe.create", { new_ids: { recipe: U(1) }, title: "Ragu", steps: [] }],
  ["steps as text", "recipe.create", recipe({ steps: "Cook" })],
  ["an empty ingredient", "recipe.create", recipe({ ingredients: [""] })],
  ["201 steps", "recipe.create", recipe({ steps: Array.from({ length: 201 }, () => "Stir") })],
  ["a 2001-character step", "recipe.create", recipe({ steps: ["s".repeat(2001)] })],
  ["a pantry suggestion", "recipe.create", recipe({ suggested_items: [{ name: "Salt", status: "in_pantry" }] })],
  ["a suggestion with an extra field", "recipe.create", recipe({ suggested_items: [{ name: "Salt", status: "on_list", qty: 1 }] })],
  ["a file source", "recipe.create", recipe({ source_url: "file:///etc/passwd" })],
  ["no recipe id", "recipe.create", recipe({ new_ids: {} })],
  // list.add_link
  ["a link", "list.add_link", link({ title: "t".repeat(500), list_hint: "h".repeat(200) })],
  ["a 501-character title", "list.add_link", link({ title: "t".repeat(501) })],
  ["a 201-character hint", "list.add_link", link({ list_hint: "h".repeat(201) })],
  ["a null title", "list.add_link", link({ title: null })],
  ["no new_ids", "list.add_link", { url: "https://example.test/" }],
  ["new_ids a list", "list.add_link", { new_ids: [U(1)], url: "https://example.test/" }],
  ["a payload that is a list", "list.add_link", [link()]],
  ["an unknown kind", "trip.delete", link()],
  ["a later kind not in Actions v1", "expense.create", link()],
  ...[
    "https://example.test/a?b=1#c", "HTTP://Example.Test:8080/x", "https://example.test:65535/", "https://example.test:65536/", "https://host:/",
    "https://1.2.3.4/", "https://256.1.1.1/", "https://a.09/", "https://a.0x/", "https://a.0x1g/", "https://host.123/", "https://a..b/", "https://xn--a/",
    "ftp://example.test/", "https://", "javascript:alert(1)", "https://exa mple.test/", "https://example.test/%zz", "https://example.test/é",
    `https://example.test/${"a".repeat(2027)}`, `https://example.test/${"a".repeat(2028)}`,
  ].map(url => [`url ${url.slice(0, 40)}`, "list.add_link", link({ url })]),
];

/** [name, kind, payload]: TypeScript accepts these and SQL refuses them, deliberately (the SQL rules are strict subsets). */
const SQL_STRICTER = [
  ...["https://user:pw@example.test/", "https://[::1]/", "https://例え.jp/", "https://example.test/a b", "https://example.test\\path", "https://1.2.3/",
    "https:example.test", "https:///example.test", "https://1.2.3.4./", "https://ex%41mple.test/", "https://example.test/a\tb"].map(url => [`url ${url}`, "list.add_link", link({ url })]),
  // S2-10: a receipt quantity is now a whole number from 1 to 999, so what JavaScript rounds to one is the stricter case.
  ["a quantity JavaScript rounds to a whole number", "receipt.create", rawWith(line({ quantity: "@" }), "quantity", "2.0000000000000001")],
  ["a total JavaScript rounds to an integer", "receipt.create", rawWith(receipt({ total_minor: "@" }), "total_minor", "1.0000000000000001")],
  ["servings JavaScript rounds to an integer", "recipe.create", rawWith(recipe({ servings: "@" }), "servings", "4.0000000000000001")],
];

const tsAnswer = (kind, payload) => {
  const r = validateActionPayload(kind, typeof payload === "string" ? JSON.parse(payload) : structuredClone(payload));
  return r.ok ? null : r.body.message;
};

test("payload check: the SQL twin gives contract.ts's answer, word for word, on every shared vector and every edge case", () => withFixture(async f => {
  for (const v of [...vectors.actions.valid, ...vectors.actions.invalid, ...itemActions.valid, ...itemActions.invalid]) {
    const ts = tsAnswer(v.kind, v.payload);
    assert.equal(await f.payloadError(v.kind, v.payload), ts, `vector ${v.name}`);
  }
  assert.ok(vectors.actions.valid.some(v => v.payload.plans?.some(p => p.start_date)), "the vectors hold a date-only plan");
  let accepted = 0, refusedCount = 0;
  for (const [name, kind, payload] of AGREE) {
    const ts = tsAnswer(kind, payload);
    assert.equal(await f.payloadError(kind, payload), ts, name);
    if (ts === null) accepted++; else refusedCount++;
  }
  // Both answers are well represented, so agreement isn't trivially "refuse everything".
  assert.ok(accepted >= 25 && refusedCount >= 60, `${accepted} accepted, ${refusedCount} refused`);
  for (const [name, kind, payload] of SQL_STRICTER) {
    assert.equal(tsAnswer(kind, payload), null, `TypeScript accepts ${name}`);
    assert.notEqual(await f.payloadError(kind, payload), null, `SQL refuses ${name}`);
  }
}));

test("payload check: a URL the SQL rule accepts always passes contract.ts (a sweep of schemes, hosts, ports and paths)", () => withFixture(async f => {
  const schemes = ["http://", "https://", "HTTPS://", "https:", "https:/", "ftp://", "https:\\\\"];
  const hosts = ["example.test", "EXAMPLE.test.", "a..b", "-", "_", ".", "..", "1.2.3.4", "1.2.3.4.", "1.2.3", "01.2.3.4", "256.1.1.1", "255.255.255.255",
    "0x7f.0.0.1", "a.0x", "a.0x1g", "a.09", "a.1e", "host.123", "xn--a", "xn--nxasmq6b.com", "exa_mple.test", "ex%41mple.test", "[::1]", "例え.jp",
    "user@host", "user:pw@host", "host name", ""];
  const ports = ["", ":", ":0", ":80", ":00080", ":65535", ":65536", ":99999", ":123456", ":0x1"];
  const paths = ["", "/", "/a/b?c=d#e", "?q", "#f", "/a b", "/%zz", "/\\", "\\x", "/é", "/\u0007", "/\u0085"];
  const urls = [];
  for (const s of schemes) for (const h of hosts) for (const p of ports) for (const t of paths) urls.push(s + h + p + t);
  const rows = await f.service("SELECT u, public.inbox_payload_value_ok('url', to_jsonb(u)) AS ok FROM jsonb_array_elements_text($1::jsonb) u",
    [JSON.stringify(urls)]);
  assert.equal(rows.length, urls.length);
  let sqlAccepted = 0;
  for (const { u, ok: sqlOk } of rows) {
    if (!sqlOk) continue;
    sqlAccepted++;
    assert.equal(tsAnswer("list.add_link", link({ url: u })), null, `SQL accepts ${JSON.stringify(u)}, so contract.ts must`);
  }
  assert.ok(sqlAccepted > 500, `${sqlAccepted} of ${urls.length} accepted`);
}));

test("payload check: an approved action must pass §8 (a worker's auto-approved insert, a confirmation); a proposal is corrected instead", () => withFixture(async f => {
  const imp = await f.seedImport(owner, { status: "needs_review" });
  await f.seedExtraction(imp);
  const badPayload = { new_ids: { item: randomUUID() }, url: "javascript:alert(1)" };
  const invalidPayload = e => e.code === "22023" && e.hint === "invalid_payload" && e.detail === "url must be an http or https URL.";
  // The worker can't write an approved (auto) action that fails, nor move a proposal to approved.
  await assert.rejects(f.seedAction(imp, { payload: badPayload, state: "approved", policy: "auto" }), invalidPayload);
  const { id } = await f.seedAction(imp, { payload: badPayload });
  await assert.rejects(f.service("UPDATE inbox_actions SET state = 'approved' WHERE id = $1", [id]), invalidPayload);
  // Nor change an approved action's payload or kind into one that fails.
  const good = await f.seedAction(imp, { ordinal: 1, state: "approved" });
  await assert.rejects(f.service("UPDATE inbox_actions SET payload = $1 WHERE id = $2", [JSON.stringify(badPayload), good.id]), invalidPayload);
  await assert.rejects(f.service("UPDATE inbox_actions SET kind = 'receipt.create' WHERE id = $1", [good.id]), e => e.hint === "invalid_payload");
  // A later kind (no SQL schema yet) can be proposed but not approved.
  const later = await f.seedAction(imp, { ordinal: 2, kind: "expense.create" });
  refused(await f.decide(owner, later.id, "confirm", 1), "22023", "invalid_payload");
  // The user can't confirm the failing proposal; correcting it approves the corrected payload.
  const why = refused(await f.decide(owner, id, "confirm", 1), "22023", "invalid_payload");
  assert.equal(why, "url must be an http or https URL.");
  assert.deepEqual(await lease(f, id), { state: "proposed", version: 1, claim_device: null });
  const fixed = ok(await f.decide(owner, id, "correct", 1, { new_ids: badPayload.new_ids, url: "https://example.test/fixed" }));
  assert.deepEqual([fixed.action.state, fixed.action.version, fixed.action.payload.url], ["approved", 2, "https://example.test/fixed"]);
}));

// ── Catalog and boundaries ────────────────────────────────────────────────────────────────────────────────────

test("catalog: the device RPCs are authenticated-only pinned definers, their helpers service-only, the trigger nobody's", () => withFixture(async f => {
  const execute = async (role, fn) => (await f.db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
  for (const fn of [...DEVICE_RPCS, ...DEVICE_SERVICE_RPCS, ...DEVICE_TRIGGER_FUNCTIONS]) {
    const [r] = (await f.db.query("SELECT prosecdef, proconfig FROM pg_proc WHERE oid = $1::regprocedure", [`public.${fn}`])).rows;
    assert.deepEqual(r, { prosecdef: !DEVICE_TRIGGER_FUNCTIONS.includes(fn), proconfig: ['search_path=""'] }, fn);
    const expected = DEVICE_RPCS.includes(fn) ? [false, true, false] : DEVICE_SERVICE_RPCS.includes(fn) ? [false, false, true] : [false, false, false];
    assert.deepEqual([await execute("anon", fn), await execute("authenticated", fn), await execute("service_role", fn)], expected, fn);
  }
  // The undo columns: readable by the action's owner like the rest of the row, written by nobody but the RPCs.
  const { action } = await f.seedProposal(owner);
  assert.deepEqual(await f.as(owner, "SELECT undo_id, undone_at FROM inbox_actions WHERE id = $1", [action.id]), [{ undo_id: null, undone_at: null }]);
  await assert.rejects(f.as(owner, "UPDATE inbox_actions SET undo_id = $1 WHERE id = $2", [randomUUID(), action.id]), e => e.code === "42501");
  await assert.rejects(f.service("UPDATE inbox_actions SET undo_id = $1 WHERE id = $2", [randomUUID(), action.id]),
    e => e.code === "23514" && /inbox_actions_undo/.test(e.message));
}));

test("cross-tenant: of the 9 callers only Olive can read, decide, claim, acknowledge or undo her actions; the rest learn nothing", () => withFixture(async f => {
  const w = await f.world();
  // Olive's actions in each state a caller could try to move.
  const proposed = (await f.seedProposal(owner)).action;
  const approved = (await f.seedProposal(owner, { action: { state: "approved" } })).action;
  const applying = (await f.seedProposal(owner, { action: { state: "approved" } })).action;
  ok(await f.claim(owner, applying.id, A));
  const applied = (await f.seedProposal(owner, { action: { state: "approved" } })).action;
  ok(await f.claim(owner, applied.id, A));
  ok(await f.ack(owner, applied.id, A));
  const mine = [proposed, approved, applying, applied].map(a => a.id);
  const before = await Promise.all(mine.map(id => f.actionRow(id)));
  const events = async () => (await f.db.query("SELECT count(*)::int AS n FROM inbox_events")).rows[0].n;
  const eventsBefore = await events();
  const ghost = randomUUID();

  for (const [name, uid] of ACTORS) {
    if (name === "owner") continue;
    const expect = r => {
      if (uid === null) {
        refused(r, "42501", null, name);
        assert.match(r.message, /permission denied/);
      } else if (name === "deleting") {
        refused(r, "42501", "account_unavailable", name);
      } else {
        notFound(r, name);
      }
    };
    // The right version and Olive's own device id are no help.
    expect(await f.decide(uid, proposed.id, "confirm", 1));
    expect(await f.decide(uid, approved.id, "dismiss", 1));
    expect(await f.claim(uid, approved.id, A));
    expect(await f.claim(uid, applying.id, A));
    expect(await f.ack(uid, applying.id, A));
    expect(await f.ack(uid, applied.id, A));
    expect(await f.undo(uid, applied.id, 3));
    // Another account's action and no action at all are the same refusal.
    if (uid !== null && name !== "deleting") notFound(await f.decide(uid, ghost, "confirm", 1), `${name} ghost`);
    // The poll shows only the caller's own rows.
    const state = await f.inboxState(uid);
    if (uid === null) { refused(state, "42501", null, `${name} state`); continue; }
    if (name === "deleting") { refused(state, "42501", "account_unavailable", `${name} state`); continue; }
    const data = ok(state, name);
    const own = ["owner", "other"].includes(name) ? w[name] : { imports: [], actions: [] };
    assert.deepEqual(data.imports.map(i => i.id).sort(), [...own.imports].sort(), `${name} imports`);
    assert.deepEqual(data.actions.map(a => a.id).sort(), [...own.actions].sort(), `${name} actions`);
    assert.equal(data.unresolved, 0, name);
  }
  assert.deepEqual(await Promise.all(mine.map(id => f.actionRow(id))), before, "Olive's actions are untouched");
  assert.equal(await events(), eventsBefore, "no refused call left an event");

  // Xavi decides on his own action; Olive can't touch his either.
  const xavi = (await f.seedProposal(other)).action;
  notFound(await f.decide(owner, xavi.id, "dismiss", 1), "Olive on Xavi's action");
  assert.equal(ok(await f.decide(other, xavi.id, "dismiss", 1)).action.state, "dismissed");
  // Olive's own calls work, and her poll holds all of hers.
  assert.equal(ok(await f.decide(owner, proposed.id, "confirm", 1)).action.state, "approved");
  const hers = ok(await f.inboxState(owner));
  assert.deepEqual(hers.actions.map(a => a.id).sort(), [...w.owner.actions, ...mine].sort());
}));

test("refusals: no session, an account being deleted and malformed arguments are refused before anything is read", () => withFixture(async f => {
  const { action } = await f.seedProposal(owner);
  // Pat's account is being deleted: even his own action is out of reach.
  const pats = (await f.seedProposal(pending)).action;
  for (const r of [await f.decide(pending, pats.id, "confirm", 1), await f.claim(pending, pats.id, A), await f.ack(pending, pats.id, A),
    await f.undo(pending, pats.id, 1), await f.inboxState(pending)]) refused(r, "42501", "account_unavailable");
  // A deleted account's leftover JWT.
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [stranger]);
  refused(await f.inboxState(stranger), "42501", "account_unavailable");

  invalidRequest(await f.decide(owner, action.id, "approve", 1), "unknown decision");
  invalidRequest(await f.decide(owner, action.id, null, 1), "no decision");
  invalidRequest(await f.decide(owner, action.id, "confirm", null), "no version");
  invalidRequest(await f.decide(owner, action.id, "correct", 1), "a correction without a payload");
  invalidRequest(await f.decide(owner, action.id, "correct", 1, null), "a correction with a null payload");
  invalidRequest(await f.decide(owner, action.id, "confirm", 1, link()), "a confirmation with a payload");
  invalidRequest(await f.claim(owner, action.id, null), "a claim without a device");
  invalidRequest(await f.ack(owner, action.id, null), "an ack without a device");
  invalidRequest(await f.ack(owner, action.id, A, ["x"]), "applied ids as a list");
  invalidRequest(await f.undo(owner, action.id, null), "an undo without a version");
  for (const [since, limit] of [[null, 0], [null, 201], [null, null], ["garbage", 10], ["2026-12-17T10:00:00Z|00000000-0000-0000-0000-000000000000", 10],
    ["2026-13-40T10:00:00.000000Z|00000000-0000-0000-0000-000000000000", 10], ["2026-02-30T10:00:00.000000Z|00000000-0000-0000-0000-000000000000", 10],
    ["2026-12-17T10:00:00.000000Z|not-a-uuid", 10]]) {
    invalidRequest(await f.inboxState(owner, since, limit), `state ${since} ${limit}`);
  }
  assert.deepEqual(await lease(f, action.id), { state: "proposed", version: 1, claim_device: null });
  assert.deepEqual(await f.actionEvents(action.id), []);
}));

// ── The state poll and the unresolved count ───────────────────────────────────────────────────────────────────

test("count: unresolved means needs review, failed or held; ready, filed and every other import are left out", () => withFixture(async f => {
  const byStatus = {};
  for (const status of IMPORT_STATUSES) byStatus[status] = await f.seedImport(owner, { status });
  for (const status of IMPORT_STATUSES) await f.seedImport(other, { status });
  const unresolved = async uid => ok(await f.inboxState(uid)).unresolved;
  const state = ok(await f.inboxState(owner));
  assert.equal(state.unresolved, UNRESOLVED_STATUSES.length);
  assert.deepEqual(state.counts, Object.fromEntries(IMPORT_STATUSES.map(s => [s, 1])));
  // Each status alone: only the unresolved ones count.
  for (const status of IMPORT_STATUSES) {
    await f.service("UPDATE inbox_imports SET status = 'filed' WHERE owner_id = $1", [owner]);
    await f.service("UPDATE inbox_imports SET status = $1 WHERE id = $2", [status, byStatus[status].id]);
    assert.equal(await unresolved(owner), UNRESOLVED_STATUSES.includes(status) ? 1 : 0, status);
  }
  assert.equal(UNRESOLVED_STATUSES.includes("ready") || UNRESOLVED_STATUSES.includes("filed"), false);

  // Through a whole life: needs review (1), confirmed to ready (0), filed (0), undone (0); a dismissal drops it too.
  await f.service("UPDATE inbox_imports SET status = 'filed' WHERE owner_id = $1", [owner]);
  const { action } = await f.seedProposal(owner);
  const dismissed = (await f.seedProposal(owner)).action;
  assert.equal(await unresolved(owner), 2);
  assert.equal(ok(await f.decide(owner, action.id, "confirm", 1)).unresolved, 1);
  assert.equal(ok(await f.decide(owner, dismissed.id, "dismiss", 1)).unresolved, 0);
  assert.equal(ok(await f.claim(owner, action.id, A)).unresolved, 0);
  const applied = ok(await f.ack(owner, action.id, A));
  assert.deepEqual([applied.import.status, applied.unresolved], ["filed", 0]);
  const undone = ok(await f.undo(owner, action.id, applied.action.version));
  assert.deepEqual([undone.import.status, undone.unresolved], ["undone", 0]);
  // Xavi's count is his own.
  assert.equal(await unresolved(other), UNRESOLVED_STATUSES.length);
}));

test("state: a delta of the caller's imports and actions in pages, each row once per pass, with a cursor that catches late commits", () => withFixture(async f => {
  const file = await f.seedImport(owner, { kind: "file", content_hash: "a".repeat(64), status: "needs_review", source: { title: "Booking" } });
  await f.seedAttachment(file);
  await f.seedExtraction(file);
  const fileAction = await f.seedAction(file, { kind: "trip.add_plans", payload: trip([plan({ start_date: "2027-03-01" })]) });
  const long = await f.seedImport(owner, { text_body: "x".repeat(300), status: "queued" });
  const rest = [];
  for (const status of ["failed", "ready", "filed"]) rest.push(await f.seedImport(owner, { status }));
  const { imp, action } = await f.seedProposal(owner);
  await f.seedProposal(other);
  const allImports = [file.id, long.id, ...rest.map(r => r.id), imp.id].sort();
  const allActions = [fileAction.id, action.id].sort();

  // From the beginning, two rows a page: every row exactly once, in (updated_at, id) order, then caught up.
  const pages = [];
  let cursor = null;
  for (;;) {
    const page = ok(await f.inboxState(owner, cursor, 2));
    pages.push(page);
    if (!page.more) break;
    assert.equal(page.imports.length + page.actions.length, 2);
    cursor = page.cursor;
  }
  const rows = pages.flatMap(p => [...p.imports.map(i => ["import", i]), ...p.actions.map(a => ["action", a])]);
  assert.equal(pages.length, 4);
  assert.deepEqual(rows.filter(([k]) => k === "import").map(([, r]) => r.id).sort(), allImports);
  assert.deepEqual(rows.filter(([k]) => k === "action").map(([, r]) => r.id).sort(), allActions);
  // Page k holds rows 2k-1 and 2k of the caller's changes in (updated_at, id) order, each kind in that order.
  const order = (await f.db.query(`SELECT id::text FROM (SELECT id, updated_at FROM inbox_imports WHERE owner_id = $1
    UNION ALL SELECT id, updated_at FROM inbox_actions WHERE owner_id = $1) u ORDER BY updated_at, id`, [owner])).rows.map(r => r.id);
  pages.forEach((page, k) => {
    const chunk = order.slice(2 * k, 2 * k + 2);
    assert.deepEqual(page.imports.map(i => i.id), chunk.filter(id => allImports.includes(id)), `page ${k} imports`);
    assert.deepEqual(page.actions.map(a => a.id), chunk.filter(id => allActions.includes(id)), `page ${k} actions`);
  });
  // Each page reports the caller's whole count and statuses.
  for (const page of pages) {
    assert.equal(page.unresolved, 3);
    assert.deepEqual(page.counts, { needs_review: 2, queued: 1, failed: 1, ready: 1, filed: 1 });
  }

  // What a row shows: no owner, text body, hash or capture key; a text preview; the retained original.
  const shown = Object.fromEntries(rows.map(([, r]) => [r.id, r]));
  assert.deepEqual(Object.keys(shown[file.id]).sort(), ["captured_at", "capture_id", "channel", "created_at", "device_id", "domain", "duplicate_of", "id",
    "item_id", "kind", "lane", "last_error", "original", "resolved_at", "retain_until", "source", "status", "text_preview", "updated_at", "url"].sort());
  assert.deepEqual(shown[file.id].original, { attachment_id: shown[file.id].original.attachment_id, mime: "application/pdf", byte_size: 182311, page_count: 3 });
  assert.equal(shown[long.id].text_preview, "x".repeat(200));
  assert.equal(shown[long.id].original, null);
  assert.deepEqual(Object.keys(shown[action.id]).sort(), ["applied_ids", "claim_device", "claim_until", "created_at", "extraction_version", "id",
    "import_id", "kind", "match", "ordinal", "payload", "policy", "question", "state", "undo_id", "undone_at", "updated_at", "version"].sort());
  assert.deepEqual(shown[fileAction.id].payload, fileAction.payload);

  // Caught up, the cursor steps back two minutes, so a poll from it sees the last two minutes again (the device
  // upserts by id) and a row whose transaction committed late is not lost.
  const last = pages.at(-1);
  assert.equal(Date.parse(last.server_time) - Date.parse(last.cursor.split("|")[0]), 120000);
  const again = ok(await f.inboxState(owner, last.cursor));
  assert.deepEqual(again.imports.map(i => i.id).sort(), allImports);

  // Rows older than the window aren't sent again; a change after the poll is.
  await f.db.exec("SET session_replication_role = replica");
  await f.db.query("UPDATE inbox_imports SET updated_at = updated_at - interval '10 minutes' WHERE owner_id = $1", [owner]);
  await f.db.query("UPDATE inbox_actions SET updated_at = updated_at - interval '10 minutes' WHERE owner_id = $1", [owner]);
  await f.db.exec("SET session_replication_role = DEFAULT");
  const caughtUp = ok(await f.inboxState(owner, last.cursor));
  assert.deepEqual([caughtUp.imports.length, caughtUp.actions.length, caughtUp.more], [0, 0, false]);
  ok(await f.decide(owner, action.id, "confirm", 1));
  const delta = ok(await f.inboxState(owner, caughtUp.cursor));
  assert.deepEqual(delta.imports.map(i => [i.id, i.status]), [[imp.id, "ready"]]);
  assert.deepEqual(delta.actions.map(a => [a.id, a.state, a.version]), [[action.id, "approved", 2]]);
  assert.equal(delta.unresolved, 2);
  // A cursor from the future is harmless: nothing, then a fresh cursor.
  const future = ok(await f.inboxState(owner, "2099-01-01T00:00:00.000000Z|00000000-0000-0000-0000-000000000000"));
  assert.deepEqual([future.imports.length, future.actions.length], [0, 0]);
  assert.ok(future.cursor < "2099");
}));

// ── Decisions ─────────────────────────────────────────────────────────────────────────────────────────────────

test("decide: confirm, send back, correct and dismiss, each at the version read; a stale version is refused and changes nothing", () => withFixture(async f => {
  const { imp, action } = await f.seedProposal(owner);
  // Stale (an older or newer version than the one stored): refused, with where it stands.
  for (const v of [0, 2]) assert.deepEqual(stale(await f.decide(owner, action.id, "confirm", v)), { version: 1, state: "proposed" });
  assert.deepEqual(await lease(f, action.id), { state: "proposed", version: 1, claim_device: null });
  assert.deepEqual(await f.actionEvents(action.id), []);

  const confirmed = ok(await f.decide(owner, action.id, "confirm", 1));
  assert.deepEqual([confirmed.action.state, confirmed.action.version, confirmed.import.status, confirmed.import.id], ["approved", 2, "ready", imp.id]);
  assert.deepEqual(confirmed.action.payload, action.payload);
  // A retry of the same decision is stale: it already landed, and DETAIL says so.
  assert.deepEqual(stale(await f.decide(owner, action.id, "confirm", 1)), { version: 2, state: "approved" });
  invalidState(await f.decide(owner, action.id, "confirm", 2), "approved can't be confirmed again");

  const reopened = ok(await f.decide(owner, action.id, "needs_review", 2));
  assert.deepEqual([reopened.action.state, reopened.action.version, reopened.import.status], ["proposed", 3, "needs_review"]);
  invalidState(await f.decide(owner, action.id, "needs_review", 3), "a proposal is already in review");

  // A correction is validated whole, and changes nothing when it fails.
  const bad = refused(await f.decide(owner, action.id, "correct", 3, link({ new_ids: action.payload.new_ids, url: "ftp://example.test/" })), "22023", "invalid_payload");
  assert.equal(bad, "url must be an http or https URL.");
  refused(await f.decide(owner, action.id, "correct", 3, link({ new_ids: action.payload.new_ids, owner_id: owner })), "22023", "invalid_payload");
  refused(await f.decide(owner, action.id, "correct", 3, receipt()), "22023", "invalid_payload");
  refused(await f.decide(owner, action.id, "correct", 3, link({ new_ids: action.payload.new_ids, title: "t".repeat(70000) })), "22023", "invalid_payload");
  assert.deepEqual(await lease(f, action.id), { state: "proposed", version: 3, claim_device: null });

  // The server's id survives a correction (in any case); the user's edits are kept.
  const corrected = ok(await f.decide(owner, action.id, "correct", 3,
    link({ new_ids: { item: action.payload.new_ids.item.toUpperCase() }, url: "https://example.test/menu", title: "Da Enzo" })));
  assert.deepEqual([corrected.action.state, corrected.action.version], ["approved", 4]);
  assert.deepEqual(corrected.action.payload, { new_ids: action.payload.new_ids, url: "https://example.test/menu", title: "Da Enzo" });
  // A correction of an approved action, and an id the server never allocated: replaced by a fresh one.
  const foreign = randomUUID();
  const again = ok(await f.decide(owner, action.id, "correct", 4, link({ new_ids: { item: foreign } })));
  const fresh = again.action.payload.new_ids.item;
  assert.notEqual(fresh, foreign);
  assert.notEqual(fresh, action.payload.new_ids.item);
  assert.match(fresh, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
  assert.deepEqual((await f.actionRow(action.id)).payload, again.action.payload, "the answer is the payload as stored");

  const dismissed = ok(await f.decide(owner, action.id, "dismiss", 5));
  assert.deepEqual([dismissed.action.state, dismissed.action.version, dismissed.import.status], ["dismissed", 6, "dismissed"]);
  assert.ok(dismissed.import.resolved_at);
  for (const decision of ["confirm", "dismiss", "needs_review"]) invalidState(await f.decide(owner, action.id, decision, 6), `dismissed ${decision}`);
  invalidState(await f.decide(owner, action.id, "correct", 6, link()), "dismissed correct");
  assert.deepEqual(await f.actionEvents(action.id), ["user action.confirmed", "user action.reopened", "user action.corrected",
    "user action.corrected", "user action.dismissed"]);
  // The events carry ids and versions only, never payload content.
  const details = (await f.db.query("SELECT detail FROM inbox_events WHERE detail->>'action_id' = $1", [action.id])).rows.map(r => Object.keys(r.detail).sort());
  for (const keys of details) assert.deepEqual(keys, ["action_id", "version"]);
}));

test("decide: a corrected trip keeps the ids the server allocated for its plans, whatever their order, and gets fresh ones for new plans", () => withFixture(async f => {
  const original = trip([plan({ title: "Out" }), plan({ title: "Back", start_date: "2027-03-07" })], { new_ids: { trip: U(9), plans: [U(100), U(101)] },
    new_trip: { title: "Rome" } });
  const { action } = await f.seedProposal(owner, { action: { kind: "trip.add_plans", payload: original } });
  const extra = randomUUID();
  const corrected = ok(await f.decide(owner, action.id, "correct", 1, {
    new_ids: { trip: U(9), plans: [U(101), extra, U(100)] },
    new_trip: { title: "Rome and Florence", start_date: "2027-03-01", end_date: "2027-03-07" },
    plans: [plan({ title: "Back", start_date: "2027-03-07" }), plan({ kind: "train", title: "To Florence", start_date: "2027-03-04" }), plan({ title: "Out" })],
  })).action.payload;
  assert.equal(corrected.new_ids.trip, U(9));
  assert.deepEqual([corrected.new_ids.plans[0], corrected.new_ids.plans[2]], [U(101), U(100)]);
  assert.ok(![extra, U(100), U(101)].includes(corrected.new_ids.plans[1]));
  assert.equal(corrected.new_trip.title, "Rome and Florence");
  assert.equal(await f.payloadError("trip.add_plans", corrected), null);
  // Dropping the new trip drops its id; adding one back allocates a fresh id, not the client's.
  const noTrip = ok(await f.decide(owner, action.id, "correct", 2, { new_ids: { plans: [U(100)] }, plans: [plan()] })).action.payload;
  assert.deepEqual(noTrip.new_ids, { plans: [U(100)] });
  const clientTrip = randomUUID();
  const withTrip = ok(await f.decide(owner, action.id, "correct", 3, { new_ids: { trip: clientTrip, plans: [U(100)] }, new_trip: { title: "Rome" }, plans: [plan()] })).action.payload;
  assert.ok(![clientTrip, U(9)].includes(withTrip.new_ids.trip));
}));

test("decide: the import follows its live actions, and one still being processed is left to the worker", () => withFixture(async f => {
  const imp = await f.seedImport(owner, { status: "needs_review" });
  await f.seedExtraction(imp);
  const first = await f.seedAction(imp, { ordinal: 0 });
  const second = await f.seedAction(imp, { ordinal: 1 });
  const old = await f.seedAction(imp, { ordinal: 2, state: "superseded" });
  const status = async () => (await f.importRow(imp.id)).status;
  ok(await f.decide(owner, first.id, "confirm", 1));
  assert.equal(await status(), "needs_review", "one proposal is still open");
  ok(await f.decide(owner, second.id, "dismiss", 1));
  assert.equal(await status(), "ready");
  invalidState(await f.decide(owner, old.id, "confirm", 1), "a superseded action");
  ok(await f.claim(owner, first.id, A));
  const filed = ok(await f.ack(owner, first.id, A)).import;
  assert.deepEqual([filed.status, filed.resolved_at !== null], ["filed", true]);

  const busy = await f.seedImport(owner, { status: "processing" });
  await f.seedExtraction(busy);
  const early = await f.seedAction(busy);
  assert.equal(ok(await f.decide(owner, early.id, "confirm", 1)).import.status, "processing");
}));

// ── Exactly-once apply: the lease, the acknowledgement and the undo ──────────────────────────────────────────

test("claim: of two devices only one can claim; the holder renews; an expired lease can be reclaimed and the old holder's ack is refused", () => withFixture(async f => {
  const { imp, action } = await f.seedProposal(owner, { action: { state: "approved" } });
  invalidState(await f.ack(owner, action.id, A), "an ack before any claim");

  const claimed = ok(await f.claim(owner, action.id, A));
  assert.deepEqual([claimed.action.state, claimed.action.version, claimed.action.claim_device, claimed.import.status], ["applying", 2, A, "ready"]);
  const hours = async () => Number((await f.db.query("SELECT extract(epoch FROM claim_until - now()) / 3600 AS h FROM inbox_actions WHERE id = $1",
    [action.id])).rows[0].h);
  assert.ok(Math.abs(await hours() - 24) < 0.01, "a 24-hour lease");
  assert.deepEqual(claimed.action.payload, action.payload, "the claim answers the payload to apply");

  // Device B is refused while A's lease is live, whichever call it makes; nothing changes.
  const held = refused(await f.claim(owner, action.id, B), "P0001", "claimed");
  assert.equal(held.claim_device, A);
  refused(await f.ack(owner, action.id, B, {}), "P0001", "claimed");
  refused(await f.decide(owner, action.id, "dismiss", 2), "P0001", "claimed", "no decision while a device applies it");
  invalidState(await f.undo(owner, action.id, 2), "no undo before it is applied");
  // A claiming again renews its lease, with no new version.
  await f.db.query("UPDATE inbox_actions SET claim_until = now() + interval '1 hour' WHERE id = $1", [action.id]);
  const renewed = ok(await f.claim(owner, action.id, A));
  assert.deepEqual([renewed.action.version, renewed.action.claim_device], [2, A]);
  assert.ok(Math.abs(await hours() - 24) < 0.01, "renewed to 24 hours");

  // A's lease runs out (A went away): B reclaims it, under a new version, and must check A's marker first.
  await f.db.query("UPDATE inbox_actions SET claim_until = now() - interval '1 second' WHERE id = $1", [action.id]);
  const reclaimed = ok(await f.claim(owner, action.id, B));
  assert.deepEqual([reclaimed.action.state, reclaimed.action.version, reclaimed.action.claim_device], ["applying", 3, B]);
  // A comes back late: its ack and its claim are refused, so it can't overwrite B's apply.
  assert.equal(refused(await f.ack(owner, action.id, A, { [action.payload.new_ids.item]: "fp-a" }), "P0001", "claimed").claim_device, B);
  refused(await f.claim(owner, action.id, A), "P0001", "claimed");
  const applied = ok(await f.ack(owner, action.id, B, {}));
  assert.deepEqual([applied.action.state, applied.action.version, applied.action.claim_device, applied.action.claim_until, applied.import.status],
    ["applied", 4, null, null, "filed"]);
  assert.deepEqual(applied.action.applied_ids, {}, "B found A's marker and inserted nothing");
  refused(await f.claim(owner, action.id, A), "P0001", "already_applied");
  refused(await f.claim(owner, action.id, B), "P0001", "already_applied");
  assert.deepEqual(await f.actionEvents(action.id), ["device action.claimed", "device action.reclaimed", "device action.applied"]);
  assert.equal((await f.importRow(imp.id)).status, "filed");

  // Two devices racing for a fresh approval: exactly one wins.
  const race = (await f.seedProposal(owner, { action: { state: "approved" } })).action;
  const [first, second] = [await f.claim(owner, race.id, B), await f.claim(owner, race.id, A)];
  ok(first);
  refused(second, "P0001", "claimed");
  assert.deepEqual(await lease(f, race.id), { state: "applying", version: 2, claim_device: B });
  // Only an approved (or applying) action can be claimed.
  for (const state of ["proposed", "dismissed", "superseded"]) {
    const a = (await f.seedProposal(owner, { action: { state } })).action;
    assert.equal(invalidState(await f.claim(owner, a.id, A), state).state, state);
  }
}));

test("ack: applied once under the server's ids; a replayed ack, from any device, is harmless", () => withFixture(async f => {
  const payload = receipt({ new_ids: { receipt: U(1), items: [U(2), U(3)] }, items: [{ name: "Milk", total_minor: 100 }, { name: "Eggs", total_minor: 200 }] });
  const { imp, action } = await f.seedProposal(owner, { action: { kind: "receipt.create", payload, state: "approved", policy: "auto" } });
  ok(await f.claim(owner, action.id, A));
  // What the device inserted: ids from new_ids only, each with a fingerprint (or null).
  for (const [applied, label] of [[{ [randomUUID()]: "fp" }, "an id the server never allocated"], [{ [U(1)]: "has space" }, "a bad fingerprint"],
    [{ [U(1)]: "f".repeat(129) }, "a long fingerprint"], [{ [U(1)]: 7 }, "a number"], [{ [U(1)]: { a: 1 } }, "an object"], ["fp", "a string"]]) {
    invalidRequest(await f.ack(owner, action.id, A, applied), label);
  }
  assert.deepEqual(await lease(f, action.id), { state: "applying", version: 2, claim_device: A });

  const first = ok(await f.ack(owner, action.id, A, { [U(1)]: "sha256:AbC+/=_.-1", [U(2).toUpperCase()]: "fp:2", [U(3)]: null }));
  assert.deepEqual([first.action.state, first.action.version, first.import.status, first.unresolved], ["applied", 3, "filed", 0]);
  assert.deepEqual(first.action.applied_ids, { [U(1)]: "sha256:AbC+/=_.-1", [U(2)]: "fp:2", [U(3)]: null });
  const stored = await f.actionRow(action.id);
  const resolvedAt = (await f.importRow(imp.id)).resolved_at;
  assert.ok(resolvedAt);

  // Replays: the same device, another device, other applied ids, none at all. Nothing moves.
  for (const [device, applied] of [[A, { [U(1)]: "sha256:AbC+/=_.-1" }], [A, undefined], [B, {}], [B, { [U(1)]: "other" }], [randomUUID(), null]]) {
    const replay = ok(await f.ack(owner, action.id, device, applied));
    assert.deepEqual(replay, first);
  }
  assert.deepEqual(await f.actionRow(action.id), stored);
  assert.deepEqual((await f.importRow(imp.id)).resolved_at, resolvedAt);
  assert.deepEqual(await f.actionEvents(action.id), ["device action.claimed", "device action.applied"]);
  const [applied] = (await f.db.query("SELECT detail FROM inbox_events WHERE detail->>'action_id' = $1 AND event = 'action.applied'", [action.id])).rows;
  assert.deepEqual(applied.detail, { action_id: action.id, version: 3, device: A, records: 3 });
}));

test("undo after an ack: recorded as a compensation under a server-allocated id, idempotent, and only at the applied version", () => withFixture(async f => {
  const { imp, action } = await f.seedProposal(owner);
  invalidState(await f.undo(owner, action.id, 1), "a proposal can't be undone");
  ok(await f.decide(owner, action.id, "confirm", 1));
  invalidState(await f.undo(owner, action.id, 2), "nor an approval");
  ok(await f.claim(owner, action.id, A));
  const item = action.payload.new_ids.item;
  const applied = ok(await f.ack(owner, action.id, A, { [item]: "fp-at-insert" }));
  assert.equal(applied.action.version, 4);

  assert.deepEqual(stale(await f.undo(owner, action.id, 3)), { version: 4, state: "applied" });
  invalidRequest(await f.decide(owner, action.id, "dismiss", 4, link()), "a dismissal takes no payload");
  invalidState(await f.decide(owner, action.id, "dismiss", 4), "an applied action is undone, not dismissed");

  const undone = ok(await f.undo(owner, action.id, 4));
  assert.deepEqual([undone.action.state, undone.action.version, undone.import.status, undone.unresolved], ["undone", 5, "undone", 0]);
  assert.match(undone.action.undo_id, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  assert.ok(![action.id, item].includes(undone.action.undo_id));
  assert.ok(undone.action.undone_at);
  // The server touches no record: it keeps what the device inserted and its fingerprint, so each device removes only
  // what is unchanged since and keeps what the user edited.
  assert.deepEqual(undone.action.applied_ids, { [item]: "fp-at-insert" });
  assert.deepEqual(undone.action.payload, action.payload);
  assert.ok(undone.import.resolved_at);

  // A retry of the same undo answers the same, with the same undo id; nothing else can move it.
  const stored = await f.actionRow(action.id);
  assert.deepEqual(ok(await f.undo(owner, action.id, 4)), undone);
  assert.deepEqual(ok(await f.ack(owner, action.id, A, { [item]: "fp-at-insert" })), undone, "a late ack replay is harmless too");
  assert.deepEqual(stale(await f.undo(owner, action.id, 3)), { version: 5, state: "undone" });
  invalidState(await f.undo(owner, action.id, 5), "undone twice");
  invalidState(await f.claim(owner, action.id, B), "claim an undone action");
  invalidState(await f.decide(owner, action.id, "confirm", 5), "decide on an undone action");
  assert.deepEqual(await f.actionRow(action.id), stored);
  assert.deepEqual(await f.actionEvents(action.id), ["user action.confirmed", "device action.claimed", "device action.applied", "user action.undone"]);
  const [event] = (await f.db.query("SELECT detail FROM inbox_events WHERE detail->>'action_id' = $1 AND event = 'action.undone'", [action.id])).rows;
  assert.deepEqual(event.detail, { action_id: action.id, version: 5, undo_id: undone.action.undo_id });

  // An import with another applied action stays filed when one is undone.
  await f.seedExtraction(imp, { version: 2 });
  const second = await f.seedAction(imp, { extraction_version: 2, state: "approved" });
  ok(await f.claim(owner, second.id, A));
  assert.equal(ok(await f.ack(owner, second.id, A)).import.status, "filed");
  const both = await f.seedImport(owner, { status: "ready" });
  await f.seedExtraction(both);
  const [x, y] = [await f.seedAction(both, { state: "approved" }), await f.seedAction(both, { ordinal: 1, state: "approved" })];
  for (const a of [x, y]) { ok(await f.claim(owner, a.id, A)); ok(await f.ack(owner, a.id, A)); }
  assert.equal(ok(await f.undo(owner, x.id, 3)).import.status, "filed");
  assert.equal(ok(await f.undo(owner, y.id, 3)).import.status, "undone");
}));
