import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { catalog, DESTINATIONS_FLAG, envelope, inboxDeviceFixture, queueFixture, sha256, textItem, tripAiFixture, UNIVERSAL_FLAG,
  UNIVERSAL_INTERNAL, UNIVERSAL_SERVICE_RPCS, UNIVERSAL_TABLES, UNIVERSAL_TRIGGER_FUNCTIONS, UNIVERSAL_VERSION, editor, L, other, owner, stranger,
  viewer } from "./inbox-fixture.mjs";
import { patch } from "./schema-fixture.mjs";
import { validateActionPayload } from "../functions/_shared/inbox/contract.ts";

// Details on any item, the private reading, item.save and item.set_details (20270101100000_universal_items;
// docs/clearlist-v2/ARCHITECTURE.md A12, android/docs/API_CONTRACT.md §19): the SQL half.

const withDb = async (make, fn) => { const f = await make(); try { await fn(f); } finally { await f.db.close(); } };
const FACTS = { v: 1, type: "ceramic tile sample", fields: [{ id: "f1", label: "Size", kind: "text", text: "20 × 20 cm", basis: "printed", said: "20 × 20 cm" }] };
const save = (over = {}) => ({ new_ids: { item: randomUUID() }, title: "Tile", facts: { ...FACTS, source: { import: randomUUID(), subject: 0 } }, ...over });
const KEEP = { calendar: false, kind: "keep", id: null };

test("the migration adds what it says, changes no grant, and what it adds is closed to the apps", async () => {
  const before = await tripAiFixture({ skip: [UNIVERSAL_VERSION] }), after = await tripAiFixture();
  try {
    const [b, a] = [await catalog(before.db), await catalog(after.db)];
    const widened = ["inbox_actions_kind_values", "inbox_actions_review_only", "inbox_destinations_kind_values", "inbox_destinations_target"];
    assert.deepEqual([...b].filter((k) => !a.has(k)).map((k) => k.split(":")[2]).sort(), widened);
    assert.doesNotMatch(patch(UNIVERSAL_VERSION), /CREATE EXTENSION|\bTRUNCATE\b|DROP (?!CONSTRAINT)/i);
    const can = async (fn) => (await after.db.query(`SELECT ARRAY[has_function_privilege('anon', $1, 'EXECUTE'), has_function_privilege('authenticated', $1, 'EXECUTE'),
      has_function_privilege('service_role', $1, 'EXECUTE')] AS r, (SELECT proconfig FROM pg_proc WHERE oid = $1::regprocedure) AS config`, [`public.${fn}`])).rows[0];
    for (const [fns, r] of [[UNIVERSAL_SERVICE_RPCS, [false, false, true]], [[...UNIVERSAL_INTERNAL, ...UNIVERSAL_TRIGGER_FUNCTIONS], [false, false, false]]]) {
      for (const fn of fns) assert.deepEqual(await can(fn), { r, config: ['search_path=""'] }, fn);
    }
    for (const table of UNIVERSAL_TABLES) for (const role of ["anon", "authenticated"]) {
      assert.equal((await after.db.query("SELECT has_table_privilege($1, $2, 'SELECT, INSERT, UPDATE, DELETE') AS r", [role, table])).rows[0].r, false);
    }
    assert.deepEqual((await after.db.query("SELECT state FROM clearlist_inbox_flags WHERE key = $1", [UNIVERSAL_FLAG])).rows, [{ state: "off" }]);
  } finally { await before.db.close(); await after.db.close(); }
});

test("a row other people can hold is refused where a photo was taken, its source, or a shape that isn't details", () => withDb(tripAiFixture, async (f) => {
  const id = randomUUID();
  const put = (facts, uid = editor) => f.as(uid, "UPDATE list_items SET facts = $1 WHERE id = $2 RETURNING facts", [facts === null ? null : JSON.stringify(facts), id]);
  await f.as(owner, "INSERT INTO list_items(id, list_id, user_id, name, added_by) VALUES ($1, $2, $3, 'Tile', 'Olive')", [id, L, owner]);
  assert.deepEqual((await put(FACTS))[0].facts, FACTS);
  // A later version, and keys this server doesn't know, are stored as they are.
  const later = { v: 2, shape: { anything: [1] } };
  assert.deepEqual((await put(later))[0].facts, later);
  for (const bad of [[], "x", 3, {}, { v: "1" }, { v: 0 }, { v: null }, { ...FACTS, source: { import: randomUUID() } }, { ...FACTS, source: null },
    { v: 1, places: [{ id: "p1", role: "event" }, { id: "p2", role: "taken", lat: 51.5, lon: -0.1 }] }, { v: 1, places: { role: "taken" } },
    { v: 1, summary: "x".repeat(16_400) }]) {
    await assert.rejects(put(bad), (e) => e.code === "23514", JSON.stringify(bad).slice(0, 80));
  }
  assert.deepEqual(await put(FACTS, viewer), []);
  // A released app's write (it doesn't know the column) keeps them.
  await f.as(editor, "UPDATE list_items SET name = 'Green tile' WHERE id = $1", [id]);
  assert.deepEqual((await f.db.query("SELECT name, facts FROM list_items WHERE id = $1", [id])).rows[0], { name: "Green tile", facts: later });
  assert.equal((await put(null))[0].facts, null);

  const purpose = (text) => f.as(owner, "UPDATE grocery_lists SET purpose = $1 WHERE id = $2 RETURNING purpose", [text, L]);
  assert.equal((await purpose("é".repeat(280)))[0].purpose.length, 280);
  for (const bad of ["", "é".repeat(281)]) await assert.rejects(purpose(bad), (e) => e.code === "23514");
  // The 30-day scrub of a removed item takes its details.
  await put(FACTS);
  await f.db.query("UPDATE list_items SET deleted_at = now(), removed_at = now() WHERE id = $1", [id]);
  await f.db.query("SELECT clearlist_scrub_items(ARRAY[$1]::uuid[])", [id]);
  assert.equal((await f.db.query("SELECT facts FROM list_items WHERE id = $1", [id])).rows[0].facts, null);
}));

test("item.save and item.set_details: one answer from the SQL and the TypeScript check, and neither can ever be automatic", () => withDb(inboxDeviceFixture, async (f) => {
  const item = randomUUID(), target = { item, checked: true };
  const field = (over = {}) => ({ id: "f1", label: "Size", kind: "text", text: "Small", basis: "printed", said: "Small", ...over });
  const set = (parts, over = {}) => ({ new_ids: {}, target, parts, ...over });
  const cases = [
    ["item.save", save()], ["item.save", { new_ids: { item }, facts: { v: 1 } }], ["item.save", save({ note: "A note" })],
    ["item.save", save({ list: item })], ["item.save", save({ new_ids: {} })], ["item.save", save({ new_ids: { item, trip: item } })], ["item.save", save({ title: "" })],
    ["item.save", save({ title: "x".repeat(201) })], ["item.save", save({ note: "x".repeat(2001) })], ["item.save", save({ facts: null })], ["item.save", save({ facts: { v: 0 } })],
    ["item.save", save({ facts: [] })], ["item.save", save({ facts: { v: 1, owner: "me" } })], ["item.save", save({ facts: { v: 1, summary: "x".repeat(21_000) } })],
    ["item.save", save({ facts: { v: 1, places: [{ id: "p1", role: "taken" }] } })],
    ["item.set_details", set([])], ["item.set_details", set([{ part: "fields", new: field() }])], ["item.set_details", set([{ part: "fields", new: field(), old: field({ basis: "you" }) }])],
    ["item.set_details", set([{ part: "summary", new: "One line", old: null }, { part: "type", new: "tile", old: "sample" }, { part: "concepts", new: ["a"], old: [] }])],
    ["item.set_details", set([], { new_ids: { item } })], ["item.set_details", set([], { user: item })], ["item.set_details", set([], { target: { item } })],
    ["item.set_details", set([], { target: { item: "x", checked: true } })], ["item.set_details", set([], { target: { ...target, list: item } })], ["item.set_details", set({})],
    ["item.set_details", set([{ part: "fields", new: field(), old: field({ id: "f2" }) }])], ["item.set_details", set([{ part: "fields", new: "x" }])],
    ["item.set_details", set([{ part: "fields", new: field() }, { part: "fields", new: field() }])], ["item.set_details", set([{ part: "status", new: "done" }])],
    ["item.set_details", set([{ part: "summary", new: 3 }])], ["item.set_details", set([{ part: "summary", new: "x", old: 3 }])], ["item.set_details", set([{ part: "concepts", new: "x" }])],
    ["item.set_details", set([{ new: "x" }])], ["item.set_details", set(["x"])], ["item.set_details", set([{ part: "summary", new: "x", id: "1" }])],
    ["item.set_details", set([{ part: "places", new: { id: "p1", role: "taken" } }])], ["item.set_details", set(Array.from({ length: 46 }, (_, i) => ({ part: "fields", new: field({ id: `f${i}` }) })))],
  ];
  for (const [kind, payload] of cases) {
    const ts = validateActionPayload(kind, payload);
    assert.equal(await f.payloadError(kind, payload), ts.ok ? null : ts.body.message, `${kind} ${JSON.stringify(payload).slice(0, 160)}`);
  }
  assert.equal(cases.filter(([k, p]) => validateActionPayload(k, p).ok).length, 7);
  const { imp } = await f.seedProposal(owner);
  for (const [kind, payload] of [["item.save", save()], ["item.set_details", set([])]]) {
    await assert.rejects(f.seedAction(imp, { ordinal: 1, kind, payload, policy: "auto" }), (e) => e.code === "23514");
  }
}));

test("a released app never sees either kind; a newer one does, with the import's origin and reading", () => withDb(inboxDeviceFixture, async (f) => {
  await f.enable(DESTINATIONS_FLAG);
  const origin = { kind: "item", id: randomUUID() }, reading = { helper: null, subjects: [{ title: "Tile", facts: FACTS, missing: [], contradictions: [], actions: ["save"] }] };
  const { imp, action } = await f.seedProposal(owner, { imp: { domain: "unknown", last_error: "unknown_domain" }, action: { kind: "item.save", payload: save() } });
  await f.insert("inbox_origins", { import_id: imp.id, owner_id: owner, kind: origin.kind, target_id: origin.id });
  const twin = await f.seedProposal(owner, { imp: { domain: "unknown", last_error: "unknown_domain" } });
  await f.insert("inbox_understandings", { import_id: imp.id, owner_id: owner, content_hash: imp.content_hash, model: "m", prompt_version: "p", schema_version: "s", policy_version: "y", understanding: reading });
  const details = await f.seedAction(twin.imp, { ordinal: 1, kind: "item.set_details", payload: { new_ids: {}, target: { item: origin.id, checked: false }, parts: [] } });

  const v1 = (await f.inboxState(owner)).data;
  assert.deepEqual(v1.actions.map((a) => a.id), [twin.action.id]);
  assert.doesNotMatch(JSON.stringify(v1), /item\.save|item\.set_details|understanding|"origin"|ceramic/);
  assert.deepEqual(Object.keys(v1.imports[0]).sort(), Object.keys(v1.imports[1]).sort());
  // Page by page too: the hidden rows neither appear nor end the paging early.
  const seen = [];
  for (let since = null, more = true; more;) { const p = (await f.inboxState(owner, since, 1)).data; seen.push(...p.imports, ...p.actions); more = p.more; since = p.cursor; }
  assert.deepEqual(seen.map((x) => x.id).sort(), [imp.id, twin.imp.id, twin.action.id].sort());

  const v2 = async (uid) => (await f.call(uid, "inbox_state_v2", {})).data;
  const page = await v2(owner);
  assert.deepEqual([page.v, page.destinations, page.universal], [2, true, false]);
  assert.deepEqual(new Set(page.actions.map((a) => a.id)), new Set([action.id, twin.action.id, details.id]));
  const mine = page.imports.find((i) => i.id === imp.id);
  assert.deepEqual([mine.origin, mine.understanding], [origin, reading]);
  assert.deepEqual(page.imports.find((i) => i.id === twin.imp.id).understanding, null);
  assert.deepEqual(page.actions.find((a) => a.id === action.id).apply.kind, "item.save");
  await f.enable(UNIVERSAL_FLAG);
  assert.equal((await v2(owner)).universal, true);
  await f.setFlag(DESTINATIONS_FLAG, "off");
  assert.equal((await v2(owner)).universal, false);
  const theirs = await v2(other);
  assert.deepEqual([theirs.imports, theirs.actions], [[], []]);
  // Nobody reads the table, or the page under its other name.
  await assert.rejects(f.as(owner, "SELECT * FROM inbox_understandings"), /permission denied/);
  assert.equal((await f.call(owner, "clearlist_inbox_state_all", { p_since: null, p_limit: 10 })).code, "42501");
}));

test("item.save is filed only where the person chose: a list, or 'keep', which has no id and is for nothing else", () => withDb(inboxDeviceFixture, async (f) => {
  await f.enable(DESTINATIONS_FLAG);
  const device = randomUUID();
  const choose = (a, d, payload, uid = owner) => f.call(uid, "inbox_choose", { p_action: a.id, p_version: a.version, p_device: device, p_destination: JSON.stringify(d),
    ...(payload ? { p_payload: JSON.stringify(payload) } : {}) });
  const { action } = await f.seedProposal(owner, { action: { kind: "item.save", payload: save({ title: undefined }) } });
  const link = (await f.seedProposal(owner)).action;
  for (const [a, d] of [[action, { calendar: true, kind: null, id: null }], [action, { calendar: true, kind: "keep", id: null }], [action, { calendar: false, kind: "newTrip", id: null }],
    [action, { calendar: false, kind: "keep", id: L }], [action, { calendar: false, kind: "item", id: L }], [link, KEEP]]) {
    assert.equal((await choose(a, d)).hint, "invalid_request", JSON.stringify(d));
  }
  assert.equal((await choose(action, KEEP, undefined, other)).ok, false);
  // The person names what nobody could, keeps it, and another device can't file it another way.
  const named = { ...action.payload, title: "Grandad's compass" };
  const kept = (await choose(action, KEEP, named)).data.action;
  assert.deepEqual([kept.state, kept.apply.payload.title, kept.destination.kind, kept.destination.id], ["applying", "Grandad's compass", "keep", null]);
  assert.equal((await f.claim(owner, action.id, randomUUID())).hint, "claimed");
  assert.equal((await f.call(owner, "inbox_resume", { p_action: action.id, p_device: device })).data.action.state, "applying");
  const done = (await f.call(owner, "inbox_ack_choice", { p_action: action.id, p_device: device, p_applied: JSON.stringify({ [named.new_ids.item]: "print" }) })).data.action;
  assert.deepEqual([done.state, done.undo], ["applied", { records: true, calendar_stays: false }]);
  assert.equal((await f.undo(owner, action.id, done.version)).data.action.state, "undone");
  // Confirmed the older way, it still isn't filed without a choice.
  const second = (await f.seedProposal(owner, { action: { kind: "item.save", payload: save() } })).action;
  assert.equal((await f.decide(owner, second.id, "confirm", second.version)).ok, true);
  assert.equal((await f.claim(owner, second.id, device)).hint, "not_chosen");
}));

test("item.set_details: the parts accepted, each against what the item holds now, and only on an item the person can change", () => withDb(inboxDeviceFixture, async (f) => {
  await f.enable(DESTINATIONS_FLAG);
  const id = randomUUID(), device = randomUUID();
  const price = { id: "f2", label: "Price", kind: "money", minor: 2450, currency: "GBP", basis: "you" };
  await f.as(owner, "INSERT INTO list_items(id, list_id, user_id, name, added_by, facts) VALUES ($1, $2, $3, 'Tile', 'Olive', $4)", [id, L, owner, JSON.stringify({ v: 1, fields: [price] })]);
  const size = { part: "fields", new: FACTS.fields[0], old: null }, dearer = { part: "fields", new: { ...price, minor: 2650, basis: "printed", said: "£26.50" }, old: price };
  const propose = async (uid, item, parts, checked = true) => (await f.seedProposal(uid, { action: { kind: "item.set_details", payload: { new_ids: {}, target: { item, checked }, parts } } })).action;
  const choose = (uid, a, item, parts, over = {}) => f.call(uid, "inbox_choose", { p_action: a.id, p_version: a.version, p_device: device,
    p_destination: JSON.stringify({ calendar: false, kind: "item", id: item }), ...(parts ? { p_payload: JSON.stringify({ ...a.payload, parts, ...over }) } : {}) });
  const stale = (r) => [r.hint, r.detail && JSON.parse(r.detail).parts];

  const a = await propose(owner, id, [size, dearer]);
  assert.equal((await choose(owner, a, id)).hint, "invalid_payload");
  assert.equal((await choose(owner, a, id, [])).hint, "invalid_payload");
  assert.equal((await choose(owner, a, id, [{ part: "fields", new: size.new }])).hint, "invalid_payload");
  assert.equal((await choose(owner, a, id, [size], { target: { item: randomUUID(), checked: true } })).hint, "invalid_payload");
  assert.equal((await choose(owner, a, randomUUID(), [size])).hint, "invalid_payload");
  assert.equal((await f.call(owner, "inbox_choose", { p_action: a.id, p_version: a.version, p_device: device, p_destination: JSON.stringify(KEEP) })).hint, "invalid_request");
  // What the person wrote isn't replaced without being shown, nor is what somebody changed meanwhile.
  assert.deepEqual(stale(await choose(owner, a, id, [size, { ...dearer, old: null }])), ["stale_details", [1]]);
  await f.as(editor, "UPDATE list_items SET facts = $1 WHERE id = $2", [JSON.stringify({ v: 1, fields: [{ ...price, minor: 1 }] }), id]);
  assert.deepEqual(stale(await choose(owner, a, id, [dearer, size])), ["stale_details", [0]]);
  assert.equal((await f.actionRow(a.id)).state, "proposed");
  await f.as(editor, "UPDATE list_items SET facts = $1 WHERE id = $2", [JSON.stringify({ fields: [price], v: 1 }), id]);
  // Accepted in part: the payload keeps the old and the new, for the device and for an Undo on any other.
  const taken = (await choose(owner, a, id, [dearer])).data.action;
  assert.deepEqual([taken.state, taken.apply, taken.destination.shared, taken.destination.checked],
    ["applying", { kind: "item.set_details", payload: { new_ids: {}, target: { item: id, checked: true }, parts: [dearer] } }, true, true]);
  const filed = (await f.call(owner, "inbox_ack_choice", { p_action: a.id, p_device: device })).data.action;
  assert.deepEqual([filed.state, filed.undo.records], ["applied", true]);
  const undone = (await f.undo(owner, a.id, filed.version)).data.action;
  assert.deepEqual([undone.state, undone.payload.parts[0].old], ["undone", price]);

  // The proposal's word isn't access: a viewer, and someone who isn't on the list, are refused.
  for (const [uid, why] of [[viewer, "view_only"], [stranger, "gone"]]) {
    const r = await choose(uid, await propose(uid, id, [size]), id, [size]);
    assert.deepEqual([r.hint, JSON.parse(r.detail).reason], ["destination_unavailable", why]);
  }
  // Details a newer app wrote are never written over.
  await f.as(owner, "UPDATE list_items SET facts = '{\"v\": 2}' WHERE id = $1", [id]);
  assert.deepEqual(stale(await choose(owner, await propose(owner, id, [size]), id, [size])), ["stale_details", [0]]);
  await f.as(owner, "UPDATE list_items SET facts = NULL WHERE id = $1", [id]);
  assert.equal((await choose(owner, await propose(owner, id, [size]), id, [size])).ok, true);
  // An item only the person's devices have: taken as they say it, and marked as unchecked.
  const personal = randomUUID();
  const mine = (await choose(owner, await propose(owner, personal, [{ part: "fields", new: size.new }], false), personal, [dearer])).data.action;
  assert.deepEqual([mine.state, mine.destination.checked, mine.destination.shared], ["applying", false, false]);
}));

test("a correction changes the parts of a details proposal, never the item it is for (API_CONTRACT §19.6)", () => withDb(inboxDeviceFixture, async (f) => {
  const item = randomUUID(), parts = [{ part: "fields", new: FACTS.fields[0], old: null }];
  const { action } = await f.seedProposal(owner, { action: { kind: "item.set_details", payload: { new_ids: {}, target: { item, checked: true }, parts } } });
  for (const target of [{ item: randomUUID(), checked: true }, { item: action.id, checked: false }]) {
    const r = await f.decide(owner, action.id, "correct", action.version, { ...action.payload, target });
    assert.deepEqual([r.ok, r.hint, r.detail], [false, "invalid_payload", "target.item is not the item this was proposed for."]);
  }
  const row = await f.actionRow(action.id);
  assert.deepEqual([row.state, row.version, row.payload.target.item], ["proposed", action.version, item]);
  // The parts are the person's to change, and an id is an id in either case.
  const less = { ...action.payload, target: { item: item.toUpperCase(), checked: true }, parts: [] };
  const r = await f.decide(owner, action.id, "correct", action.version, less);
  assert.deepEqual([r.data.action.state, r.data.action.payload.parts], ["approved", []]);
}));

test("where a capture was started is kept as it was said, and gives nothing", () => withDb(queueFixture, async (f) => {
  await f.open();
  const origin = { kind: "list", id: randomUUID() };
  const send = (row) => f.submit(owner, envelope([textItem(`A tile ${randomUUID()}`)], row));
  const { data } = await send({ origin });
  const kept = async (id) => (await f.db.query("SELECT kind, target_id AS id FROM inbox_origins WHERE import_id = $1 AND owner_id = $2", [id, owner])).rows;
  assert.deepEqual(await kept(data.imports[0].import_id), [origin]);
  assert.deepEqual(await kept((await send({})).data.imports[0].import_id), []);
  for (const bad of [null, "list", [], {}, { kind: "list" }, { kind: "keep", id: origin.id }, { kind: "list", id: "1" }, { ...origin, name: "Bathroom" }, { ...origin, lat: 51.5 }]) {
    assert.equal((await send({ origin: bad })).hint, "invalid_envelope", JSON.stringify(bad));
  }
  assert.equal((await send({ location: { lat: 51.5, lon: -0.1 } })).hint, "invalid_envelope");
}));

test("the reading: the job's own person, content and versions only; emptied with the text, exported, and gone with the import or account", () => withDb(queueFixture, async (f) => {
  await f.open();
  const key = { model: "m", prompt: "p1", schema: "s1", policy: "y1" }, reading = { helper: null, subjects: [] };
  const words = "The same words", hash = sha256(words);
  const lease = async (uid) => {
    const { data } = await f.submit(uid, [textItem(words)]);
    const job = (await f.claim()).find((j) => j.import_id === data.imports[0].import_id);
    return { id: data.imports[0].import_id, args: { p_job: job.job_id, p_token: job.lease_token }, job };
  };
  const first = await lease(owner);
  const read = async (job, over = {}) => (await f.must("inbox_worker_understood", { ...job.args, p_key: { ...key, ...over } })) ?? null;
  const kept = (own) => ({ understanding: reading, own });
  assert.equal(await read(first), null);
  await f.must("inbox_worker_understand", { ...first.args, p_key: key, p_understanding: reading });
  assert.deepEqual(await read(first), kept(true));
  assert.equal((await f.db.query("SELECT content_hash FROM inbox_understandings")).rows[0].content_hash, hash);
  for (const over of [{ model: "n" }, { prompt: "p2" }, { schema: "s2" }, { policy: "y2" }]) assert.equal(await read(first, over), null);
  await f.complete(first.job.job_id, first.job.lease_token, "needs_review");

  // Another person's same content is their own; the same person's again is reused; without the lease, nothing.
  assert.equal(await read(await lease(other)), null);
  await f.db.query("UPDATE inbox_imports SET status = 'dismissed' WHERE id = $1", [first.id]);
  const again = await lease(owner);
  assert.deepEqual(await read(again), kept(false));
  assert.equal((await f.svc("inbox_worker_understood", { ...again.args, p_token: randomUUID(), p_key: key })).ok, false);
  assert.equal((await f.svc("inbox_worker_understand", { ...first.args, p_key: key, p_understanding: reading })).ok, false);

  const page = (await f.db.query("SELECT clearlist_inbox_export($1, NULL, 100) AS r", [owner])).rows[0].r;
  assert.deepEqual(page.imports.find((i) => i.import.id === first.id).understanding.understanding, reading);
  await f.db.query("UPDATE inbox_imports SET body_purged_at = now() WHERE id = $1", [first.id]);
  assert.deepEqual((await f.db.query("SELECT understanding FROM inbox_understandings WHERE import_id = $1", [first.id])).rows, [{ understanding: {} }]);
  assert.equal(await read(again), null);
  await f.db.query("DELETE FROM inbox_imports WHERE id = $1", [first.id]);
  await f.must("inbox_worker_understand", { ...again.args, p_key: key, p_understanding: reading });
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_understandings")).rows[0].n, 0);
}));

test("the worker's look at the item a capture was started from: the owner's access decides, never the origin", () => withDb(queueFixture, async (f) => {
  await f.open();
  const id = randomUUID();
  await f.as(owner, "INSERT INTO list_items(id, list_id, user_id, name, added_by, facts) VALUES ($1, $2, $3, 'Tile', 'Olive', $4)", [id, L, owner, JSON.stringify(FACTS)]);
  const look = async (uid, origin) => {
    const { data } = await f.submit(uid, envelope([textItem(randomUUID())], origin ? { origin } : {}));
    const job = (await f.claim("instant", 5)).find((j) => j.import_id === data.imports[0].import_id);
    return (await f.must("inbox_worker_item", { p_job: job.job_id, p_token: job.lease_token })) ?? null;
  };
  const item = { kind: "item", id: id.toUpperCase() };
  assert.deepEqual(await look(owner, item), { id, state: "ok", facts: FACTS });
  assert.deepEqual(await look(editor, item), { id, state: "ok", facts: FACTS });
  assert.deepEqual(await look(viewer, item), { id, state: "view_only", facts: null });
  assert.deepEqual(await look(other, item), { id, state: "gone", facts: null });
  const nowhere = randomUUID();
  assert.deepEqual(await look(owner, { kind: "item", id: nowhere }), { id: nowhere, state: "unknown", facts: null });
  assert.equal(await look(owner, { kind: "list", id: L }), null);
  assert.equal(await look(owner), null);
}));

test("details nobody's phone could read back are refused: nested past counting, or numbers past what an app can hold", () => withDb(tripAiFixture, async (f) => {
  const id = randomUUID();
  await f.as(owner, "INSERT INTO list_items(id, list_id, user_id, name, added_by) VALUES ($1, $2, $3, 'Tile', 'Olive')", [id, L, owner]);
  const put = (text) => f.as(editor, "UPDATE list_items SET facts = $1::jsonb WHERE id = $2 RETURNING facts", [text, id]);
  const nested = (n, open, close) => `{"v": 1, "x": ${open.repeat(n)}1${close.repeat(n)}}`;
  for (const [open, close] of [["[", "]"], ['{"a":', "}"]]) {
    assert.equal((await put(nested(12, open, close))).length, 1);
    for (const n of [20, 600]) await assert.rejects(put(nested(n, open, close)), (e) => e.code === "23514", `${n} ${open}`);
  }
  for (const number of ["1e400", "-1e400", "1e-400", `0.${"3".repeat(401)}`, "9".repeat(60)]) {
    for (const bad of [`{"v": 1, "x": ${number}}`, `{"v": 1, "places": [{"id": "p1", "role": "event", "lat": ${number}}]}`]) await assert.rejects(put(bad), (e) => e.code === "23514", number.slice(0, 20));
  }
  for (const v of ["1.5", "1e30", "-1", "1000"]) await assert.rejects(put(`{"v": ${v}}`), (e) => e.code === "23514", v);
  // Ordinary values, and long digits that are words, are kept.
  const fine = { v: 1, places: [{ id: "p1", role: "event", lat: 51.50072919999999, lon: -0.00000012345678901234567, accuracy: 4.5 }],
    fields: [{ id: "f1", label: 'A "quoted" \\ label', kind: "text", text: `${"7".repeat(400)} \\" ${"[".repeat(40)}`, basis: "printed" }, { id: "f2", label: "Price", kind: "money", minor: 1_000_000_000_000, currency: "JPY", basis: "you" }] };
  assert.deepEqual((await put(JSON.stringify(fine)))[0].facts, fine);
}));

test("an item on the person's own list: the server's row is a backup, so the phone checks it, until the list is shared", () => withDb(inboxDeviceFixture, async (f) => {
  await f.enable(DESTINATIONS_FLAG);
  const list = randomUUID(), sub = randomUUID(), device = randomUUID(), stale = { ...FACTS.fields[0], text: "10 × 10 cm" };
  await f.as(owner, "INSERT INTO grocery_lists(id, user_id, name, layout) VALUES ($1, $2, 'Weekend', 'itinerary')", [list, owner]);
  await f.as(owner, "INSERT INTO grocery_lists(id, user_id, name, layout, parent_list_id, sort_order_in_parent) VALUES ($1, $2, 'Saturday', 'itinerary', $3, 0)", [sub, owner, list]);
  for (const on of [list, sub]) {
    const id = randomUUID();
    await f.as(owner, "INSERT INTO list_items(id, list_id, user_id, name, added_by, facts) VALUES ($1, $2, $3, 'Tile', 'Olive', $4)", [id, on, owner, JSON.stringify({ v: 1, fields: [stale] })]);
    const look = async (uid) => (await f.db.query("SELECT clearlist_inbox_item($1, $2) AS r", [uid, id])).rows[0].r;
    assert.deepEqual(await look(owner), { state: "unknown", shared: false, facts: null });
    assert.equal((await look(other)).state, "gone");
    // The phone holds something newer than the backup, and says what it replaces.
    const now = { ...stale, text: "15 × 15 cm", basis: "you" }, part = { part: "fields", new: FACTS.fields[0], old: now };
    const { action } = await f.seedProposal(owner, { action: { kind: "item.set_details", payload: { new_ids: {}, target: { item: id, checked: false }, parts: [{ part: "fields", new: FACTS.fields[0] }] } } });
    const r = await f.call(owner, "inbox_choose", { p_action: action.id, p_version: action.version, p_device: device,
      p_destination: JSON.stringify({ calendar: false, kind: "item", id }), p_payload: JSON.stringify({ ...action.payload, parts: [part] }) });
    assert.ok(r.ok, `${r.hint} ${r.detail}`);
    assert.deepEqual([r.data.action.destination.checked, r.data.action.destination.shared], [false, false]);
  }
  await f.db.query("INSERT INTO list_shares(list_id, user_id, role) VALUES ($1, $2, 'editor')", [list, editor]);
  const states = (await f.db.query("SELECT clearlist_inbox_item($1, id) AS r FROM list_items WHERE list_id = ANY ($2)", [owner, [list, sub]])).rows.map((x) => [x.r.state, x.r.shared, x.r.facts.fields]);
  assert.deepEqual(states, [["ok", true, [stale]], ["ok", true, [stale]]]);
}));

test("when a capture's text goes, so do the words of what the person turned down; what was saved keeps its Undo", () => withDb(inboxDeviceFixture, async (f) => {
  const { imp, action } = await f.seedProposal(owner, { action: { kind: "item.save", payload: save() } });
  const add = (ordinal, over) => f.seedAction(imp, { ordinal, kind: "item.save", payload: save({ title: "Turned down" }), ...over });
  const down = await add(1, {}), details = await add(2, { kind: "item.set_details", payload: { new_ids: {}, target: { item: randomUUID(), checked: true }, parts: [{ part: "fields", new: FACTS.fields[0], old: null }] } });
  await f.db.query("UPDATE inbox_actions SET state = 'dismissed' WHERE id = ANY ($1)", [[down.id, details.id]]);
  await f.db.query("UPDATE inbox_actions SET state = 'applied' WHERE id = $1", [action.id]);
  await f.db.query("UPDATE inbox_imports SET status = 'filed', body_purged_at = now() WHERE id = $1", [imp.id]);
  const left = async (a) => (await f.actionRow(a.id)).payload;
  assert.deepEqual([await left(down), await left(details)], [{ new_ids: down.payload.new_ids }, { new_ids: {} }]);
  assert.deepEqual(await left(action), action.payload);
}));

test("nothing is kept of a reading that ends after the capture's text has gone", () => withDb(queueFixture, async (f) => {
  await f.open();
  const { data } = await f.submit(owner, [textItem("Late words")]);
  const [job] = await f.claim();
  await f.db.query("UPDATE inbox_imports SET body_purged_at = now() WHERE id = $1", [data.imports[0].import_id]);
  await f.must("inbox_worker_understand", { p_job: job.job_id, p_token: job.lease_token, p_key: { model: "m", prompt: "p", schema: "s", policy: "y" }, p_understanding: { helper: null, subjects: [] } });
  assert.deepEqual((await f.db.query("SELECT * FROM inbox_understandings")).rows, []);
}));
