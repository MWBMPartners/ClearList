// Smart Inbox core (20261218100000_inbox_core): what an account deletion does to the inbox
// (docs/universal-inbox/PLAN.md §2 "Account deletion", AUDIT.md §6). delete-account lists the account's Storage
// objects with clearlist_deletion_storage and removes them through the Storage API, then deletes the Auth user,
// whose foreign keys cascade. Here the real store runs on the fixture's database and Storage stand-in.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { supabaseDeletionStore } from "../functions/delete-account/handler.ts";
import { BUCKET, inboxFixture, INBOX_TABLES, objectPath, OPERATOR_TABLES, other, owner, OWNER_TABLES, pending, serviceClient,
  storageClient } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await inboxFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const startDeletion = (f, uid) => f.db.query("INSERT INTO clearlist_account_deletions(request_hash, user_id, phase) VALUES ($1, $2, 'apple_revoked')",
  [randomUUID().replace(/-/g, "").padEnd(64, "0"), uid]);
const listing = async (f, uid) => (await f.service("SELECT bucket_id, name FROM clearlist_deletion_storage($1)", [uid]))
  .map(r => `${r.bucket_id}/${r.name}`).sort();
const none = { inbox_imports: 0, inbox_attachments: 0, inbox_extractions: 0, inbox_actions: 0, inbox_events: 0, inbox_settings: 0,
  inbox_capture_keys: 0, clearlist_inbox_beta_users: 0, objects: 0 };

test("every per-user inbox table cascades from auth.users, and only inbox tables reference an inbox row", () => withFixture(async ({ db }) => {
  const { rows } = await db.query(`SELECT c.conrelid::regclass::text AS tbl, a.attname AS col, c.confdeltype AS action
    FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
    WHERE c.contype = 'f' AND c.confrelid = 'auth.users'::regclass AND c.conrelid::regclass::text = ANY($1)`, [INBOX_TABLES]);
  const byTable = (a, b) => a.tbl < b.tbl ? -1 : a.tbl > b.tbl ? 1 : 0;
  assert.deepEqual(rows.sort(byTable), [
    ...OWNER_TABLES.map(tbl => ({ tbl, col: "owner_id", action: "c" })),
    { tbl: "clearlist_inbox_beta_users", col: "user_id", action: "c" },
  ].sort(byTable));
  // The flags and the ops row belong to nobody.
  for (const table of OPERATOR_TABLES.filter(t => t !== "clearlist_inbox_beta_users")) assert.equal(rows.some(r => r.tbl === table), false, table);
  // Nothing outside the inbox points into it, so nothing outside can keep an inbox row alive or lose one by cascade.
  const into = (await db.query(`SELECT DISTINCT conrelid::regclass::text AS tbl FROM pg_constraint
    WHERE contype = 'f' AND confrelid::regclass::text = ANY($1) ORDER BY 1`, [INBOX_TABLES])).rows.map(r => r.tbl);
  assert.deepEqual(into.filter(t => !INBOX_TABLES.includes(t)), []);
}));

test("a deletion lists the account's inbox-private prefix, owner-less objects included, and nobody else's", () => withFixture(async f => {
  const w = await f.world();
  // Look-alikes that aren't under Pat's prefix, and an object of his in another bucket the listing already took.
  const another = objectPath(other, pending, randomUUID());
  await f.db.query(`INSERT INTO storage.objects(bucket_id, name, owner_id) VALUES ($1, $2, NULL), ($1, $3, NULL), ($1, $4, NULL),
    ('receipts', 'pat.jpg', $5)`, [BUCKET, another, `x${pending}/a/b`, `${pending}`, pending]);
  // Pat's deletion has started (trips-fixture.mjs): his two kinds of object, nothing else.
  assert.deepEqual(await listing(f, pending), [...w.deleting.objects.map(o => `${BUCKET}/${o}`), "receipts/pat.jpg"].sort());
  // Olive's hasn't: nothing is listed until it does.
  assert.deepEqual(await listing(f, owner), []);
  await startDeletion(f, owner);
  assert.deepEqual(await listing(f, owner), w.owner.objects.map(o => `${BUCKET}/${o}`));
  // Only the service role may list.
  for (const uid of [owner, pending, null]) await assert.rejects(f.as(uid, "SELECT * FROM clearlist_deletion_storage($1)", [owner]), e => e.code === "42501");
  // Batches stay at 500, inbox objects included.
  for (let i = 0; i < 501; i++) await f.db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ($1, $2)", [BUCKET, objectPath(owner, randomUUID(), randomUUID())]);
  assert.equal((await listing(f, owner)).length, 500);
}));

test("delete-account removes the inbox originals through Storage, then the Auth delete takes every inbox row; nobody else loses anything", () => withFixture(async f => {
  const w = await f.world();
  // More of Olive's inbox: a key she registered, consent, a beta place, a second original, a duplicate of her file import.
  await f.addBeta(owner, other);
  const key = (await f.register(owner)).data;
  await f.consent(owner);
  const second = await f.seedAttachment({ id: w.owner.imports[0], owner_id: owner });
  await f.seedImport(owner, { kind: "file", status: "duplicate", duplicate_of: w.owner.imports[0], content_hash: "a".repeat(64) });
  const before = await f.rowsOf(owner);
  assert.deepEqual(before, { inbox_imports: 3, inbox_attachments: 2, inbox_extractions: 1, inbox_actions: 1, inbox_events: 3, inbox_settings: 1,
    inbox_capture_keys: 2, clearlist_inbox_beta_users: 1, objects: 2 });
  const othersBefore = { other: await f.rowsOf(other), deleting: await f.rowsOf(pending) };
  const storage = storageClient(f);

  // Her deletion starts: from then on her keys resolve to nobody and she can read or change nothing.
  await startDeletion(f, owner);
  assert.equal(await f.resolve(key.token), undefined);
  assert.equal(await f.resolve(w.owner.key.token), undefined);
  assert.deepEqual(await f.as(owner, "SELECT id FROM inbox_imports"), []);
  assert.equal((await f.settings(owner)).ok, false);

  // The handler's storage step, as deployed: list, remove per bucket, until the listing is empty.
  await supabaseDeletionStore(serviceClient(f, storage)).removeStorage(owner);
  assert.deepEqual(storage.calls, [["remove", BUCKET, [...w.owner.objects, second.object_path].sort()]]);
  assert.deepEqual(await f.rowsOf(owner), { ...before, objects: 0 });

  // The Auth delete: every inbox row of hers goes by cascade.
  await f.db.query("DELETE FROM auth.users WHERE id = $1", [owner]);
  assert.deepEqual(await f.rowsOf(owner), none);
  for (const table of OWNER_TABLES) {
    assert.equal((await f.db.query(`SELECT count(*)::int AS n FROM public.${table} WHERE owner_id = $1`, [owner])).rows[0].n, 0, table);
  }
  // Xavi and Pat keep everything (Pat's own deletion is still pending), and the operator tables are untouched.
  assert.deepEqual({ other: await f.rowsOf(other), deleting: await f.rowsOf(pending) }, othersBefore);
  assert.equal((await f.resolve(w.other.key.token)).owner_id, other);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_inbox_ops")).rows[0].n, 1);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM clearlist_inbox_flags")).rows[0].n > 0, true);
}));

test("a storage failure stops the deletion before the Auth delete, and the retry finishes it", () => withFixture(async f => {
  const w = await f.world();
  const storage = storageClient(f);
  const client = serviceClient(f, storage);
  storage.fail("remove");
  await assert.rejects(supabaseDeletionStore(client).removeStorage(pending), e => e.status === 503);
  assert.equal((await f.rowsOf(pending)).objects, 1);
  // delete-account answers 500 here and never reaches the Auth delete, so every row is still there for the retry.
  assert.equal((await f.rowsOf(pending)).inbox_imports, 2);
  await supabaseDeletionStore(client).removeStorage(pending);
  assert.equal((await f.rowsOf(pending)).objects, 0);
  assert.deepEqual(client.calls.map(c => c[0]), ["clearlist_deletion_storage", "clearlist_deletion_storage", "clearlist_deletion_storage"]);
  assert.deepEqual(storage.calls, [["remove", BUCKET, w.deleting.objects], ["remove", BUCKET, w.deleting.objects]]);
  assert.equal((await f.rowsOf(owner)).objects, w.owner.objects.length);
}));
