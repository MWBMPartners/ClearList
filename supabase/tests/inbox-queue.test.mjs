// Smart Inbox queue and submit core (20261218100100_inbox_queue_ledger; docs/universal-inbox/PLAN.md §0 decisions 1-3,
// §1 and §3, CONTRACT.md §7 and §9; batch S1-02): the catalog, inbox_submit_core (idempotency, dedupe, reservation and
// enqueue in one transaction), claims under a fencing token, backoff, dead letters, the sweep and the cron schedules.
// PGlite has one connection, so "concurrent" claims are interleaved by hand (PLAN.md §3) and SKIP LOCKED is checked in
// the claim's definition.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { baseDb, patch } from "./schema-fixture.mjs";
import { ACTORS, AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, BREAKER_PROBE_VERSION, PAUSED_REASON_VERSION, attachmentsOf, catalog, DESTINATIONS_VERSION, DISMISS_REVIEW_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION, envelope, fileItem, LEDGER_CLIENT_RPCS, S1_FIXES_VERSION, LOOSE_ENDS_VERSION, LEDGER_INTERNAL, LEDGER_RPCS, LEDGER_TABLES, objectPath, other, SMART_LANES_VERSION,
  owner, pending, QUEUE_LEDGER, WORKER_RPCS_VERSION, QUEUE_RPCS, QUEUE_TABLES, queueFixture, sha256, textItem, tripAiFixture, urlItem } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await queueFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const count = async (f, table, where = "true", params = []) => (await f.db.query(`SELECT count(*)::int AS n FROM ${table} WHERE ${where}`, params)).rows[0].n;
/** Seconds from now until job [id] may run again. */
const waitOf = async (f, id) => (await f.db.query("SELECT extract(epoch FROM run_after - now())::float AS s FROM inbox_jobs WHERE id = $1", [id])).rows[0].s;
/** Row counts of everything a submission may write. */
const footprint = async f => ({ imports: await count(f, "inbox_imports"), attachments: await count(f, "inbox_attachments"),
  tasks: await count(f, "clearlist_ai_tasks"), jobs: await count(f, "inbox_jobs"), events: await count(f, "inbox_events") });
const refused = (r, code, hint) => r.ok === false && r.code === code && r.hint === hint;

test("catalog: RLS, exactly the policies and grants of the six new tables; every new function pinned, with exact EXECUTE, and every body compiles", () => withFixture(async ({ db }) => {
  const tables = [...QUEUE_TABLES, ...LEDGER_TABLES];
  const rls = (await db.query("SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relname = ANY($1) AND relrowsecurity ORDER BY 1",
    [tables])).rows.map(r => r.relname);
  assert.deepEqual(rls, [...tables].sort());
  const policies = (await db.query(`SELECT tablename || ': ' || policyname || ' ' || permissive || ' ' || roles::text || ' ' || cmd AS p, qual
    FROM pg_policies WHERE schemaname = 'public' AND tablename = ANY($1) ORDER BY 1`, [tables])).rows;
  assert.deepEqual(policies.map(p => p.p), [
    ...tables.map(t => `${t}: clearlist: active account RESTRICTIVE {authenticated} ALL`),
    "clearlist_ai_tasks: clearlist_ai_tasks: owner read PERMISSIVE {authenticated} SELECT",
    "clearlist_plan_grants: clearlist_plan_grants: owner read PERMISSIVE {authenticated} SELECT",
    "clearlist_plan_tiers: clearlist_plan_tiers: read PERMISSIVE {authenticated} SELECT",
  ].sort());
  for (const p of policies.filter(p => p.p.includes("owner read"))) assert.equal(p.qual, "(user_id = ( SELECT auth.uid() AS uid))", p.p);

  // anon nothing; authenticated SELECT on the tiers, grants and tasks only; the service role DML everywhere.
  const readable = ["clearlist_plan_tiers", "clearlist_plan_grants", "clearlist_ai_tasks"];
  for (const table of tables) {
    for (const priv of ["SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER"]) {
      const has = async role => (await db.query("SELECT has_table_privilege($1, $2, $3) AS ok", [role, `public.${table}`, priv])).rows[0].ok;
      assert.equal(await has("anon"), false, `anon ${priv} ${table}`);
      assert.equal(await has("authenticated"), readable.includes(table) && priv === "SELECT", `authenticated ${priv} ${table}`);
      assert.equal(await has("service_role"), ["SELECT", "INSERT", "UPDATE", "DELETE"].includes(priv), `service_role ${priv} ${table}`);
    }
  }
  assert.equal((await db.query("SELECT has_sequence_privilege('authenticated', 'public.clearlist_ai_spend_id_seq', 'USAGE') AS ok")).rows[0].ok, false);

  // Every function the file adds: the RPCs are SECURITY DEFINER and callable by exactly one role; the internal helpers
  // by nobody; all have an empty search_path, and every body compiles (the bootstrap snapshot turns that check off).
  const fns = [...QUEUE_RPCS, ...LEDGER_RPCS, ...LEDGER_CLIENT_RPCS, ...LEDGER_INTERNAL];
  const rows = (await db.query(`SELECT p.oid::regprocedure::text AS fn, p.prosecdef, p.proconfig, l.lanname, p.oid
    FROM pg_proc p JOIN pg_language l ON l.oid = p.prolang
    WHERE p.pronamespace = 'public'::regnamespace AND p.oid::regprocedure::text = ANY($1)`, [fns])).rows;
  assert.deepEqual(rows.map(r => r.fn).sort(), [...fns].sort());
  await db.exec("SET check_function_bodies = on");
  const execute = async (role, fn) => (await db.query("SELECT has_function_privilege($1, $2, 'EXECUTE') AS ok", [role, `public.${fn}`])).rows[0].ok;
  for (const r of rows) {
    assert.deepEqual(r.proconfig, ['search_path=""'], r.fn);
    const service = [...QUEUE_RPCS, ...LEDGER_RPCS].includes(r.fn), client = LEDGER_CLIENT_RPCS.includes(r.fn);
    if (service || client) assert.equal(r.prosecdef, true, r.fn);
    assert.deepEqual([await execute("anon", r.fn), await execute("authenticated", r.fn), await execute("service_role", r.fn)], [false, client, service], r.fn);
    await db.query(`SELECT ${r.lanname === "plpgsql" ? "plpgsql_validator" : "fmgr_sql_validator"}($1)`, [r.oid]);
  }
}));

test("no client can call a queue or ledger service function, nor write a queue or ledger row", () => withFixture(async f => {
  const callOf = fn => {
    const [, name, args] = /^(\w+)\((.*)\)$/.exec(fn);
    return `SELECT * FROM public.${name}(${args ? args.split(",").map(t => `NULL::${t}`).join(", ") : ""})`;
  };
  for (const [name, uid] of ACTORS) {
    for (const fn of [...LEDGER_RPCS, ...LEDGER_INTERNAL]) await assert.rejects(f.as(uid, callOf(fn)), e => e.code === "42501", `${name} ${fn}`);
    for (const table of [...QUEUE_TABLES, ...LEDGER_TABLES]) {
      await assert.rejects(f.as(uid, `INSERT INTO public.${table} DEFAULT VALUES`), e => e.code === "42501", `${name} insert ${table}`);
      await assert.rejects(f.as(uid, `DELETE FROM public.${table}`), e => e.code === "42501", `${name} delete ${table}`);
    }
  }
  // Not even through a grant the user writes for themselves.
  await assert.rejects(f.as(owner, "INSERT INTO clearlist_plan_grants(user_id, tier, reason, granted_by) VALUES ($1, 'pro', 'tester', 'me')", [owner]),
    e => e.code === "42501");
}));

test("non-destructive: the file only adds (every existing object, definition, policy and grant is unchanged)", async () => {
  const before = await tripAiFixture({ skip: [QUEUE_LEDGER, WORKER_RPCS_VERSION, AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, BREAKER_PROBE_VERSION, PAUSED_REASON_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  const after = await tripAiFixture({ skip: [AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, BREAKER_PROBE_VERSION, PAUSED_REASON_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION] });
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    assert.deepEqual([...b].filter(k => !a.has(k)), []);
    // It replaces, drops and truncates nothing, and creates no extension (pg_cron and pg_net are only used where present).
    assert.doesNotMatch(patch(QUEUE_LEDGER), /CREATE EXTENSION|\bDROP\b|CREATE OR REPLACE|\bTRUNCATE\b/i);
  } finally { await before.db.close(); await after.db.close(); }
});

test("submit: one transaction queues each item with one job and no task yet, in envelope order, and answers CONTRACT §7's body", () => withFixture(async f => {
  await f.open();
  const file = fileItem("%PDF-1.7 booking");
  const env = envelope([textItem("Dinner at Da Enzo, 8pm"), urlItem("https://example.test/recipe"), file], { source: { title: "Mail", url: "https://mail.test/" } });
  const r = await f.submit(owner, env);
  assert.equal(r.ok, true, r.message);
  const { data } = r;
  assert.deepEqual(Object.keys(data).sort(), ["capture_id", "imports", "kick", "replay", "uploads", "v"]);
  assert.equal(data.v, 1);
  assert.equal(data.capture_id, env.capture_id);
  assert.equal(data.replay, false);
  assert.equal(data.kick, true);
  assert.deepEqual(data.imports.map(i => [Object.keys(i).sort(), i.item_id, i.status]),
    env.items.map(it => [["import_id", "item_id", "status"], it.item_id, "queued"]));

  const imports = await Promise.all(data.imports.map(i => f.importRow(i.import_id)));
  assert.deepEqual(imports.map(i => [i.owner_id, i.capture_id, i.kind, i.lane, i.status, i.content_hash]), [
    [owner, env.capture_id, "text", "instant", "queued", sha256("Dinner at Da Enzo, 8pm")],
    [owner, env.capture_id, "url", "instant", "queued", sha256("https://example.test/recipe")],
    [owner, env.capture_id, "file", "instant", "queued", sha256("%PDF-1.7 booking")],
  ]);
  assert.deepEqual(imports[0].source, { time_zone: "Europe/London", locale: "en_GB", source_title: "Mail", source_url: "https://mail.test/" });
  assert.deepEqual(imports[2].source.name, "Booking.pdf");
  // The file's attachment, and where ingest stores its original next.
  const [att] = (await f.db.query("SELECT * FROM inbox_attachments WHERE import_id = $1", [imports[2].id])).rows;
  assert.deepEqual([att.sniffed_mime, att.declared_mime, att.byte_size, att.sha256, att.sidecar_text], ["application/pdf", "application/pdf", 16, sha256("%PDF-1.7 booking"), null]);
  // kick: storing this original lets an instant-lane import run (S1-15).
  assert.deepEqual(data.uploads, [{ item_id: file.item_id, import_id: imports[2].id, attachment_id: att.id, object_path: objectPath(owner, imports[2].id, att.id),
    kick: true }]);

  // One pending job per import and no task yet: the worker reserves one (unit_ref = the import's id) only when the item
  // needs the model (S1-15's lazy reservation).
  assert.deepEqual(await f.tasks(owner), []);
  for (const i of imports) {
    const jobs = await f.jobsOf(i.id);
    assert.deepEqual(jobs.map(j => [j.state, j.lane, j.attempts, j.max_attempts, j.task_id]), [["pending", "instant", 0, 5, null]]);
  }
  assert.deepEqual((await f.db.query("SELECT event, detail->>'lane' AS lane FROM inbox_events WHERE owner_id = $1 ORDER BY id", [owner])).rows,
    imports.map(() => ({ event: "import.queued", lane: "instant" })));
  // Nothing in an event names the content.
  assert.equal(await count(f, "inbox_events", "detail::text ~ 'Enzo|example|Booking'"), 0);
  // The worker takes a capture's items in envelope order.
  const claimed = await f.claim("instant", 5);
  assert.deepEqual(claimed.map(j => j.import_id), data.imports.map(i => i.import_id));
  // Reserved just before a model call: one task per import, in the job's lane, on the job.
  for (const job of claimed) assert.equal((await f.reserveJob(job)).reserved, true);
  const tasks = await f.tasks(owner);
  assert.deepEqual(tasks.map(t => [t.unit_ref, t.feature, t.state, t.lane, t.tier]).sort(),
    imports.map(i => [i.id, "inbox", "reserved", "instant", "free"]).sort());
  for (const i of imports) assert.equal((await f.jobsOf(i.id))[0].task_id, tasks.find(t => t.unit_ref === i.id).id);
}));

test("replay: the same ids and content again write nothing and charge nothing (200, same imports); other content is refused whole", () => withFixture(async f => {
  await f.open();
  const file = fileItem("%PDF-1.7 hotel");
  const env = envelope([textItem("Hotel Roma, 3 nights"), file]);
  const first = (await f.submit(owner, env)).data;
  const before = await footprint(f);
  const again = await f.submit(owner, env);
  assert.equal(again.ok, true, again.message);
  assert.equal(again.data.replay, true);
  assert.deepEqual(again.data.imports, first.imports);
  // The original is listed again, so a retry after a failed upload stores it at the same path.
  assert.deepEqual(again.data.uploads, first.uploads);
  assert.deepEqual(await footprint(f), before);

  // A replay answers with the import's current status, and works even once the inbox is switched off.
  const [job] = await f.claim("instant", 1);
  assert.equal((await f.complete(job.job_id, job.lease_token, "ready")).ok, true);
  await f.setFlag("ingest", "off");
  const late = await f.submit(owner, env);
  assert.equal(late.ok, true, late.message);
  assert.deepEqual(late.data.imports.map(i => i.status).sort(), ["queued", "ready"]);
  // A replay never asks for a kick (S1-L2): only storing a missing original of an instant-lane import does, as uploads says.
  assert.equal(late.data.kick, false);
  assert.deepEqual(late.data.uploads.map(u => u.kick), [true]);
  await f.setFlag("ingest", "on");

  // Some items new, some replayed: 202, the replays unchanged, the new ones queued.
  const extra = textItem("Taxi at 7");
  const mixed = await f.submit(owner, { ...env, items: [...env.items, extra] });
  assert.equal(mixed.data.replay, false);
  assert.deepEqual(mixed.data.imports.slice(0, 2), late.data.imports);
  assert.equal(mixed.data.imports[2].item_id, extra.item_id);

  // Different content under an item id already received: 409, and nothing of the request is written.
  const snapshot = await footprint(f);
  const conflict = await f.submit(owner, { ...env, items: [textItem("Hotel Roma, 4 nights", env.items[0].item_id), textItem("New note")] });
  assert.equal(refused(conflict, "P0001", "idempotency_conflict"), true);
  const fileConflict = await f.submit(owner, { ...env, items: [{ ...file, sha256: sha256("other bytes") }] });
  assert.equal(refused(fileConflict, "P0001", "idempotency_conflict"), true);
  assert.deepEqual(await footprint(f), snapshot);
  // The key is (owner, capture, item): another account may use the same ids.
  assert.equal((await f.submit(other, env)).data.replay, false);
}));

test("dedupe: content the account already has is a duplicate before any reservation: no task, job or stored copy, even with no tasks left", () => withFixture(async f => {
  await f.open();
  const pdf = fileItem("%PDF-1.7 ticket");
  const first = (await f.submit(owner, [textItem("Booking ref ABC123"), pdf])).data.imports;
  const tasksBefore = await count(f, "clearlist_ai_tasks");
  const r = (await f.submit(owner, [textItem("Booking ref ABC123"), fileItem("%PDF-1.7 ticket"), urlItem("https://example.test/a")])).data;
  assert.deepEqual(r.imports.map(i => i.status), ["duplicate", "duplicate", "queued"]);
  const dups = await Promise.all(r.imports.slice(0, 2).map(i => f.importRow(i.import_id)));
  assert.deepEqual(dups.map(d => d.duplicate_of), first.map(i => i.import_id));
  for (const d of dups) {
    assert.equal(await count(f, "clearlist_ai_tasks", "unit_ref = $1", [d.id]), 0);
    assert.equal(await count(f, "inbox_jobs", "import_id = $1", [d.id]), 0);
    assert.equal(await count(f, "inbox_attachments", "import_id = $1", [d.id]), 0);
  }
  assert.deepEqual(r.uploads, []);
  // No task at submit, for the new item either: the worker reserves one only when an item needs the model (S1-15).
  assert.equal(await count(f, "clearlist_ai_tasks"), tasksBefore);
  assert.equal(await count(f, "inbox_events", "event = 'import.duplicate'"), 2);

  // Within one capture; and with Free's 4 tasks used up a duplicate is still a duplicate, not held.
  const twins = (await f.submit(owner, [textItem("Twin"), textItem("Twin")])).data.imports;
  assert.deepEqual(twins.map(i => i.status), ["queued", "duplicate"]);
  assert.equal((await f.claimReserved("instant", 10)).length, 4, "Free's 4 tasks, reserved as the worker would");
  assert.equal((await f.submit(owner, [textItem("Booking ref ABC123")])).data.imports[0].status, "duplicate");
  // A new item is queued all the same; it is held only once the worker needs a task for it and none is left.
  const brandNew = (await f.submit(owner, [textItem("Brand new")])).data.imports[0];
  assert.equal(brandNew.status, "queued");
  const [late] = await f.claim();
  assert.deepEqual([(await f.reserveJob(late)).reason, (await f.importRow(brandNew.import_id)).status], ["quota_exhausted", "quota_held"]);

  // Another account's copy isn't this account's; a failed original no longer dedupes.
  assert.equal((await f.submit(other, [textItem("Booking ref ABC123")])).data.imports[0].status, "queued");
  await f.db.query("UPDATE inbox_imports SET status = 'failed' WHERE id = $1", [twins[0].import_id]);
  const retry = (await f.submit(owner, [textItem("Twin")])).data.imports[0];
  assert.notEqual(retry.status, "duplicate");
}));

test("submit refusals: switches, envelope, sizes, types and the account each answer the contract's code and write nothing", () => withFixture(async f => {
  const ok = envelope([textItem("A note")]);
  const before = await footprint(f);
  // Everything starts off.
  assert.equal(refused(await f.submit(owner, ok), "42501", "not_enabled"), true);
  await f.enable("ingest");
  assert.equal(refused(await f.submit(owner, ok), "42501", "channel_disabled"), true);
  await f.open();
  await f.setFlag("channel:android_share", "off");
  assert.equal(refused(await f.submit(owner, envelope([textItem("x")], { channel: "android_share" })), "42501", "channel_disabled"), true);
  assert.equal(refused(await f.submit(owner, envelope([textItem("x")], { channel: "email" })), "42501", "channel_disabled"), true);
  // The beta admits listed accounts only.
  await f.setFlag("ingest", "beta");
  assert.equal(refused(await f.submit(owner, ok), "42501", "not_enabled"), true);
  await f.addBeta(owner);
  const bad = [
    ["invalid_envelope", { ...ok, channel: "ios_app" }, { channel: "ios_share" }],
    ["invalid_envelope", { ...ok, owner_id: owner }],
    ["invalid_envelope", { ...ok, lane: "instant" }],
    ["invalid_envelope", { ...ok, source: { title: "x", user_id: owner } }],
    ["invalid_envelope", { ...ok, items: [{ ...textItem("x"), owner: owner }] }],
    ["invalid_envelope", { ...ok, items: [{ ...urlItem("https://a.test/"), status: "ready" }] }],
    ["invalid_envelope", { ...ok, v: "1" }],
    ["unsupported_version", { ...ok, v: 2 }],
    ["invalid_envelope", { ...ok, capture_id: undefined }],
    ["invalid_envelope", { ...ok, capture_id: "not-a-uuid" }],
    ["invalid_envelope", { ...ok, items: [] }],
    ["invalid_envelope", { ...ok, items: [{ kind: "text", text: "no id" }] }],
    ["invalid_envelope", { ...ok, items: [textItem("one", ok.items[0].item_id), textItem("two", ok.items[0].item_id)] }],
    ["invalid_envelope", { ...ok, items: [textItem("   ")] }],
    ["invalid_envelope", { ...ok, items: [urlItem("ftp://a.test/")] }],
    ["invalid_envelope", { ...ok, items: [{ item_id: randomUUID(), kind: "note", text: "x" }] }],
    ["too_large", { ...ok, items: Array.from({ length: 11 }, (_, i) => textItem(`n${i}`)) }],
    ["too_large", { ...ok, items: [textItem("x".repeat(100001))] }],
    ["too_large", { ...ok, source: { title: "t".repeat(4100) } }],
  ];
  for (const [hint, env, opts = {}] of bad) {
    const r = await f.submit(owner, JSON.parse(JSON.stringify(env)), opts);
    assert.equal(refused(r, "22023", hint), true, `${hint}: ${JSON.stringify(env).slice(0, 120)} -> ${r.hint}`);
  }
  // Files: what ingest learned from the bytes must be there and agree with the declared type.
  const pdf = fileItem("%PDF-1.7 x");
  const env = envelope([pdf]);
  const [att] = attachmentsOf(env);
  for (const [code, hint, attachments] of [
    ["22023", "invalid_envelope", []],
    ["22023", "invalid_envelope", [att, { ...att, item_id: randomUUID() }]],
    ["22023", "invalid_envelope", [{ ...att, sha256: "ABC" }]],
    ["22023", "unsupported_type", [{ ...att, sniffed_mime: "image/png" }]],
    ["22023", "unsupported_type", [{ ...att, sniffed_mime: "application/zip" }]],
    ["22023", "too_large", [{ ...att, byte_size: 10000001 }]],
  ]) assert.equal(refused(await f.submit(owner, env, { attachments }), code, hint), true, `${hint} ${JSON.stringify(attachments)}`);
  assert.equal(refused(await f.submit(owner, envelope([{ ...pdf, declared_mime: "application/zip" }]), { attachments: [att] }), "22023", "unsupported_type"), true);
  assert.equal(refused(await f.submit(owner, envelope([{ ...pdf, text: "y".repeat(50001) }])), "22023", "too_large"), true);
  // An account whose deletion has started is refused like a bad credential.
  await f.addBeta(pending);
  assert.equal(refused(await f.submit(pending, envelope([textItem("x")])), "42501", "unauthenticated"), true);
  assert.deepEqual(await footprint(f), before);

  // HEIC and HEIF are one family; a parameter on the declared type is ignored; an empty sidecar is none; pages
  // past what an attachment records are kept at 10,000.
  const heic = fileItem("ftypheic", { declared_mime: "image/HEIC; q=1", name: "IMG.heic", pages: 20000, text: "" });
  const r = await f.submit(owner, envelope([heic]), { attachments: [{ item_id: heic.item_id, sniffed_mime: "image/heif", byte_size: heic.byte_size, sha256: heic.sha256 }] });
  assert.equal(r.ok, true, r.message);
  assert.deepEqual((await f.db.query("SELECT declared_mime, sniffed_mime, page_count, sidecar_text FROM inbox_attachments")).rows,
    [{ declared_mime: "image/heic", sniffed_mime: "image/heif", page_count: 10000, sidecar_text: null }]);
}));

test("rate limits: past the hour's and the day's items the account gets rate_limited with retry_after; replays still answer", () => withFixture(async f => {
  await f.open();
  await f.setOps({ items_per_hour: 3, items_per_day: 5 });
  const env = envelope([textItem("one"), textItem("two")]);
  assert.equal((await f.submit(owner, env)).ok, true);
  const over = await f.submit(owner, [textItem("three"), textItem("four")]);
  assert.equal(refused(over, "P0001", "rate_limited"), true);
  const { retry_after } = JSON.parse(over.detail);
  assert.ok(retry_after > 3500 && retry_after <= 3600, String(retry_after));
  assert.equal((await f.submit(owner, env)).data.replay, true);
  assert.equal((await f.submit(owner, [textItem("three")])).ok, true);
  // An hour later the day still counts.
  await f.db.query("UPDATE inbox_imports SET created_at = created_at - interval '2 hours'");
  assert.equal((await f.submit(owner, [textItem("four"), textItem("five")])).ok, true);
  const day = await f.submit(owner, [textItem("six")]);
  assert.equal(refused(day, "P0001", "rate_limited"), true);
  assert.ok(JSON.parse(day.detail).retry_after > 3600 * 21, day.detail);
  // Other accounts aren't affected.
  assert.equal((await f.submit(other, [textItem("six")])).ok, true);
}));

test("claim: of two concurrent claims of one job exactly one wins; jobs are leased once, oldest first, per lane and only when due", () => withFixture(async f => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Concert on Friday")])).data.imports;
  const [a, b] = await Promise.all([f.claim("instant", 5), f.claim("instant", 5)]);
  assert.equal(a.length + b.length, 1);
  const won = [...a, ...b][0];
  const [job] = await f.jobsOf(imp.import_id);
  assert.deepEqual([won.job_id, won.import_id, won.owner_id, won.lane, won.stage, won.attempts], [job.id, imp.import_id, owner, "instant", "process", 1]);
  assert.deepEqual([job.state, job.lease_token, job.attempts], ["leased", won.lease_token, 1]);
  assert.equal((await f.importRow(imp.import_id)).status, "processing");
  assert.deepEqual(await f.claim(), []);

  // Many jobs, two claimers: disjoint sets that cover every job, oldest first.
  const many = [];
  for (const text of ["a", "b", "c"]) many.push((await f.submit(other, [textItem(text)])).data.imports[0].import_id);
  const [x, y] = await Promise.all([f.claim("instant", 2), f.claim("instant", 2)]);
  assert.deepEqual([...x, ...y].map(r => r.import_id).sort(), [...many].sort());
  assert.deepEqual(x.length ? x.map(r => r.import_id) : [], many.slice(0, x.length));
  assert.equal(new Set([...x, ...y].map(r => r.lease_token)).size, 3);

  // Lanes are separate; a job not yet due waits; a deleting account's job is left alone.
  await f.setSettings(owner, { default_lane: "overnight" });
  const [night] = (await f.submit(owner, [textItem("Overnight please")])).data.imports;
  assert.deepEqual(await f.claim("instant"), []);
  const [nightJob] = await f.jobsOf(night.import_id);
  await f.db.query("UPDATE inbox_jobs SET run_after = now() + interval '1 hour' WHERE id = $1", [nightJob.id]);
  assert.deepEqual(await f.claim("overnight"), []);
  await f.due(nightJob.id);
  assert.deepEqual((await f.claim("overnight", 1, 93600)).map(r => r.import_id), [night.import_id]);
  const pat = await f.seedImport(pending, { status: "queued" });
  await f.db.query("INSERT INTO inbox_jobs(import_id, lane) VALUES ($1, 'instant')", [pat.id]);
  assert.deepEqual(await f.claim(), []);

  // The claim skips rows another claim holds, and refuses nonsense.
  const def = (await f.db.query("SELECT pg_get_functiondef('public.inbox_claim_jobs(text,integer,integer)'::regprocedure) AS d")).rows[0].d;
  assert.match(def, /FOR UPDATE OF j SKIP LOCKED/);
  for (const args of [["daytime", 5, 180], ["instant", 0, 180], ["instant", 101, 180], ["instant", 5, 5], ["instant", 5, 172801]]) {
    const r = await f.svc("inbox_claim_jobs", { p_lane: args[0], p_limit: args[1], p_lease_s: args[2] });
    assert.equal(refused(r, "22023", "invalid_request"), true, JSON.stringify(args));
  }
}));

test("fencing: once a lease is reclaimed the old token can't complete, fail or defer the job; the new holder can, once", () => withFixture(async f => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Flight BA123")])).data.imports;
  const [first] = await f.claim();
  await f.expire(first.job_id);
  assert.deepEqual(await f.sweep(), { requeued: 1, dead: 0, released: 0, expired: 0, resumed: 0 });
  const [job] = await f.jobsOf(imp.import_id);
  assert.deepEqual([job.state, job.lease_token, job.last_error], ["pending", null, "lease_expired"]);
  assert.equal((await f.importRow(imp.import_id)).status, "queued");
  const [second] = await f.claim();
  assert.equal(second.attempts, 2);
  assert.notEqual(second.lease_token, first.lease_token);
  // The holder reserves the job's task before a model call, as the worker does (S1-15); the old token can't.
  assert.equal(refused(await f.svc("inbox_reserve_for_job", { p_job: first.job_id, p_token: first.lease_token }), "P0001", "stale_lease"), true);
  await f.reserveJob(second);

  for (const r of [await f.complete(first.job_id, first.lease_token, "ready"), await f.fail(first.job_id, first.lease_token),
    await f.defer(first.job_id, first.lease_token), await f.complete(first.job_id, randomUUID(), "ready")]) {
    assert.equal(refused(r, "P0001", "stale_lease"), true, JSON.stringify(r));
  }
  const [still] = await f.jobsOf(imp.import_id);
  assert.deepEqual([still.state, still.lease_token], ["leased", second.lease_token]);
  const done = await f.complete(second.job_id, second.lease_token, "needs_review");
  assert.deepEqual(done.data, { job_id: second.job_id, import_id: imp.import_id, status: "needs_review", task_state: "released" });
  assert.equal(refused(await f.complete(second.job_id, second.lease_token, "ready"), "P0001", "stale_lease"), true);
  assert.equal((await f.importRow(imp.import_id)).status, "needs_review");

  // A lease that ran out but that nobody reclaimed is still its holder's.
  const [late] = (await f.submit(owner, [textItem("Late but fine")])).data.imports;
  const [held] = await f.claim();
  await f.expire(held.job_id);
  assert.equal((await f.complete(held.job_id, held.lease_token, "ready")).ok, true);
  assert.equal((await f.importRow(late.import_id)).status, "ready");
}));

test("backoff: a failed attempt waits min(30 s x 2^attempts, 1 h) plus at most 10% jitter, or longer when the provider says so", () => withFixture(async f => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Museum tickets")])).data.imports;
  const expected = [60, 120, 240];
  for (const [i, base] of expected.entries()) {
    const [job] = await f.claim();
    assert.equal(job.attempts, i + 1);
    const r = await f.fail(job.job_id, job.lease_token, "provider_5xx");
    assert.deepEqual([r.data.state, r.data.attempts], ["pending", i + 1]);
    const wait = await waitOf(f, job.job_id);
    assert.ok(wait > base - 2 && wait <= base * 1.1 + 1, `attempt ${i + 1}: ${wait}`);
    assert.equal((await f.importRow(imp.import_id)).status, "queued");
    assert.deepEqual(await f.claim(), [], "not before its time");
    await f.due(job.job_id);
  }
  // Retry-After wins when it is longer (at most a day).
  const [job] = await f.claim();
  await f.fail(job.job_id, job.lease_token, "provider_429", true, 5000);
  const wait = await waitOf(f, job.job_id);
  assert.ok(wait > 4990 && wait <= 5001, String(wait));
  // The wait never passes an hour (plus jitter).
  for (const n of [7, 8, 12, 50]) {
    const s = (await f.db.query("SELECT extract(epoch FROM public.clearlist_inbox_backoff($1))::float AS s", [n])).rows[0].s;
    assert.ok(s >= 3600 && s <= 3960, `${n}: ${s}`);
  }
  assert.deepEqual((await f.db.query("SELECT event, detail->>'error' AS error FROM inbox_events WHERE import_id = $1 AND event = 'job.retry' ORDER BY id",
    [imp.import_id])).rows.map(r => r.error), ["provider_5xx", "provider_5xx", "provider_5xx", "provider_429"]);
}));

test("dead letters: the last attempt, a non-retryable failure or an expired last lease kill the job, fail the import and release its task", () => withFixture(async f => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Train to Florence")])).data.imports;
  for (let attempt = 1; attempt <= 5; attempt++) {
    // Each attempt reserved its task (the same one) before the model call that failed.
    const [job] = await f.claimReserved();
    const r = await f.fail(job.job_id, job.lease_token, "provider_5xx");
    assert.equal(r.data.state, attempt < 5 ? "pending" : "dead", `attempt ${attempt}`);
    await f.due(job.job_id);
  }
  const [job] = await f.jobsOf(imp.import_id);
  assert.deepEqual([job.state, job.attempts, job.lease_token, job.last_error], ["dead", 5, null, "provider_5xx"]);
  const row = await f.importRow(imp.import_id);
  assert.deepEqual([row.status, row.last_error], ["failed", "provider_5xx"]);
  const [task] = await f.tasks(owner);
  assert.deepEqual([task.state, task.release_reason], ["released", "dead"]);
  assert.equal(await count(f, "inbox_events", "import_id = $1 AND event = 'job.dead'", [imp.import_id]), 1);
  assert.deepEqual(await f.claim(), []);
  // The released task gives the month its task back.
  assert.equal((await f.balance(owner)).data.inbox.tasksUsed, 0);

  // Not retryable: dead at once.
  const [now] = (await f.submit(owner, [textItem("Unreadable scan")])).data.imports;
  const [c] = await f.claim();
  assert.equal((await f.fail(c.job_id, c.lease_token, "unreadable", false)).data.state, "dead");
  assert.equal((await f.importRow(now.import_id)).status, "failed");

  // A worker that went quiet on its last attempt: the sweep buries the job.
  const [quiet] = (await f.submit(owner, [textItem("Quiet worker")])).data.imports;
  await f.db.query("UPDATE inbox_jobs SET max_attempts = 1 WHERE import_id = $1", [quiet.import_id]);
  const [q] = await f.claim();
  await f.expire(q.job_id);
  assert.deepEqual(await f.sweep(), { requeued: 0, dead: 1, released: 0, expired: 0, resumed: 0 });
  assert.deepEqual([(await f.jobsOf(quiet.import_id))[0].state, (await f.importRow(quiet.import_id)).last_error], ["dead", "lease_expired"]);
  assert.equal((await f.tasks(owner)).every(t => t.state === "released"), true);
}));

test("defer: a job put back for a pause outside it (the breaker, a cap, an outage) keeps its task and uses no attempt", () => withFixture(async f => {
  await f.open();
  const [imp] = (await f.submit(owner, [textItem("Paused")])).data.imports;
  const [job] = await f.claimReserved();
  const r = await f.defer(job.job_id, job.lease_token, "breaker_open", 600);
  assert.deepEqual([r.data.state, r.data.attempts], ["pending", 0]);
  const wait = await waitOf(f, job.job_id);
  assert.ok(wait > 598 && wait <= 600, String(wait));
  assert.equal((await f.importRow(imp.import_id)).status, "queued");
  assert.deepEqual((await f.tasks(owner)).map(t => t.state), ["reserved"]);
  for (const delay of [0, 86401]) assert.equal(refused(await f.defer(job.job_id, job.lease_token, "x", delay), "22023", "invalid_request"), true);
}));

test("sweep: reservations orphaned for 30 minutes are released; holds past their retention end as failed", () => withFixture(async f => {
  await f.open();
  // A reservation whose import went away (its job with it), and one whose job still waits.
  const [gone, kept] = (await f.submit(owner, [textItem("gone"), textItem("kept")])).data.imports;
  assert.equal((await f.claimReserved("instant", 2)).length, 2);
  await f.db.query("DELETE FROM inbox_imports WHERE id = $1", [gone.import_id]);
  await f.db.query("UPDATE clearlist_ai_tasks SET reserved_at = now() - interval '31 minutes'");
  assert.deepEqual(await f.sweep(), { requeued: 0, dead: 0, released: 1, expired: 0, resumed: 0 });
  const states = Object.fromEntries((await f.tasks(owner)).map(t => [t.unit_ref, [t.state, t.release_reason]]));
  assert.deepEqual(states, { [gone.import_id]: ["released", "orphaned"], [kept.import_id]: ["reserved", null] });

  // Free's fifth task is held for quota_hold_days (45), then fails. (It is held when the worker reserves, S1-15.)
  await f.submitTexts(owner, 3, "fill");
  assert.equal((await f.claimReserved("instant", 3)).length, 3);
  const [held] = (await f.submit(owner, [textItem("one too many")])).data.imports;
  const [heldJob] = await f.claim();
  assert.equal((await f.reserveJob(heldJob)).reserved, false);
  const row = await f.importRow(held.import_id);
  assert.deepEqual([row.status, row.last_error], ["quota_held", "quota_exhausted"]);
  const days = (await f.db.query("SELECT extract(epoch FROM retain_until - now()) / 86400 AS d FROM inbox_imports WHERE id = $1", [held.import_id])).rows[0].d;
  assert.ok(days > 44.99 && days <= 45, String(days));
  await f.db.query("UPDATE inbox_imports SET retain_until = now() - interval '1 second' WHERE id = $1", [held.import_id]);
  assert.equal((await f.sweep()).expired, 1);
  const ended = await f.importRow(held.import_id);
  assert.deepEqual([ended.status, ended.last_error], ["failed", "hold_expired"]);
  assert.equal(await count(f, "inbox_events", "import_id = $1 AND event = 'import.hold_expired'", [held.import_id]), 1);
}));

test("schedules: the sweep runs from pg_cron every minute; the worker kicks are scheduled only with pg_net and post only with the Vault secrets and a job waiting", () => withFixture(async f => {
  const jobs = async () => (await f.db.query("SELECT jobname, schedule, command FROM cron.job WHERE jobname LIKE 'inbox-%' ORDER BY jobname")).rows;
  // PGlite has the cron stand-in (schema-fixture.mjs) and no pg_net: the sweep alone.
  assert.deepEqual(await jobs(), [{ jobname: "inbox-sweep", schedule: "* * * * *", command: "SELECT public.inbox_sweep()" }]);
  assert.deepEqual((await f.db.query("SELECT public.clearlist_inbox_schedule() AS r")).rows[0].r, ["inbox-sweep"]);
  assert.equal((await jobs()).length, 1, "idempotent");
  assert.equal((await f.db.query("SELECT public.clearlist_inbox_kick('instant') AS r")).rows[0].r, null);

  // With pg_net (a stand-in that records each request): every job, still once each.
  await f.db.exec(`CREATE SCHEMA net;
    CREATE TABLE net.calls (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, url text, body jsonb, params jsonb, headers jsonb, timeout_milliseconds integer);
    CREATE FUNCTION net.http_post(url text, body jsonb DEFAULT '{}', params jsonb DEFAULT '{}', headers jsonb DEFAULT '{}', timeout_milliseconds integer DEFAULT 5000)
    RETURNS bigint LANGUAGE sql AS $$ INSERT INTO net.calls(url, body, params, headers, timeout_milliseconds) VALUES (url, body, params, headers, timeout_milliseconds) RETURNING id $$;`);
  for (let i = 0; i < 2; i++) await f.db.query("SELECT public.clearlist_inbox_schedule()");
  assert.deepEqual(await jobs(), [
    { jobname: "inbox-sweep", schedule: "* * * * *", command: "SELECT public.inbox_sweep()" },
    { jobname: "inbox-worker-batch-poll", schedule: "*/15 * * * *", command: "SELECT public.clearlist_inbox_kick('batch-poll')" },
    { jobname: "inbox-worker-batch-submit", schedule: "0 1 * * *", command: "SELECT public.clearlist_inbox_kick('batch-submit')" },
    { jobname: "inbox-worker-instant", schedule: "* * * * *", command: "SELECT public.clearlist_inbox_kick('instant')" },
  ]);
  const kick = async mode => (await f.db.query("SELECT public.clearlist_inbox_kick($1) AS r", [mode])).rows[0].r;
  // No Vault, then no secrets, then nothing waiting: no request.
  assert.equal(await kick("instant"), null);
  await f.db.exec("CREATE SCHEMA vault; CREATE TABLE vault.decrypted_secrets (name text, decrypted_secret text)");
  assert.equal(await kick("instant"), null);
  await f.db.query("INSERT INTO vault.decrypted_secrets VALUES ('inbox_worker_url', 'https://project.test/functions/v1/inbox-worker'), ('inbox_worker_secret', 's3cret')");
  assert.equal(await kick("instant"), null);
  await f.open();
  await f.submit(owner, [textItem("Kick me")]);
  assert.equal(await kick("batch-submit"), null);
  assert.equal(await kick("batch-poll"), null);
  assert.notEqual(await kick("instant"), null);
  const [call] = (await f.db.query("SELECT url, body, headers, timeout_milliseconds FROM net.calls")).rows;
  assert.deepEqual(call, { url: "https://project.test/functions/v1/inbox-worker", body: { mode: "instant" },
    headers: { "Content-Type": "application/json", Authorization: "Bearer s3cret" }, timeout_milliseconds: 5000 });
  await assert.rejects(f.db.query("SELECT public.clearlist_inbox_kick('everything')"), e => e.hint === "invalid_request");
}));

test("guards: the file applies cleanly where neither pg_cron nor pg_net exists, and schedules nothing there", async () => {
  const { db } = await baseDb({ skip: [QUEUE_LEDGER, WORKER_RPCS_VERSION, S1_FIXES_VERSION, LOOSE_ENDS_VERSION, SMART_LANES_VERSION, AI_GATEWAY_VERSION, LIST_ABOUT_VERSION, RECIPE_PICTURES_VERSION, AI_LISTS_VERSION, AI_LIST_RENAMED_VERSION, MONTH_CAP_VERSION, BREAKER_PROBE_VERSION, PAUSED_REASON_VERSION, DESTINATIONS_VERSION, REVIEWED_VERSION, UNIVERSAL_VERSION, DISMISS_REVIEW_VERSION] });
  try {
    await db.exec("DROP SCHEMA cron CASCADE");
    await db.exec(patch(QUEUE_LEDGER));
    assert.equal((await db.query("SELECT to_regclass('cron.job') AS r")).rows[0].r, null);
    assert.deepEqual((await db.query("SELECT public.clearlist_inbox_schedule() AS r")).rows[0].r, []);
    assert.equal((await db.query("SELECT public.clearlist_inbox_kick('instant') AS r")).rows[0].r, null);
  } finally { await db.close(); }
});
