// Delete Smart Inbox Data (S2-14; docs/universal-inbox/BRIEF.md section 5, supabase/ROLLOUT.md "Smart Inbox delete my data").
// inbox_delete_my_data() removes the caller's inbox rows and queues their stored objects for the worker's purge.
import assert from "node:assert/strict";
import test from "node:test";
import { drainStoragePurge } from "../functions/_shared/inbox/purge.ts";
import { inboxFixture, other, owner, storageClient, serviceClient } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await inboxFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const purgeOf = async (f, uid) => (await f.db.query("SELECT object_path FROM inbox_storage_purge WHERE owner_id = $1 ORDER BY 1", [uid])).rows.map(r => r.object_path);

test("it removes the caller's inbox data and nobody else's, and keeps settings and keys", () => withFixture(async f => {
  const w = await f.world();
  await f.seedEvent(owner);
  const otherBefore = await f.rowsOf(other);
  const r = await f.call(owner, "inbox_delete_my_data");
  assert.equal(r.ok, true, r.message);
  assert.equal(r.data.imports, 2);
  assert.equal(r.data.objects_queued, 1);
  assert.deepEqual(await f.rowsOf(owner), { inbox_imports: 0, inbox_attachments: 0, inbox_extractions: 0, inbox_actions: 0, inbox_events: 0,
    inbox_settings: 1, inbox_capture_keys: 1, clearlist_inbox_beta_users: 0, objects: 1 });
  assert.deepEqual(await f.rowsOf(other), otherBefore);
  assert.deepEqual(await purgeOf(f, other), []);
  assert.deepEqual(w.owner.objects.length, 1);
}));

test("the stored objects are queued for purge, then removed by the worker's drain", () => withFixture(async f => {
  const w = await f.world();
  // An object under her prefix that no attachment names is queued too.
  const stray = `${owner}/${w.owner.imports[0]}/${"0".repeat(8)}-0000-4000-8000-${"0".repeat(12)}`;
  await f.db.query("INSERT INTO storage.objects(bucket_id, name) VALUES ('inbox-private', $1)", [stray]);
  assert.equal((await f.call(owner, "inbox_delete_my_data")).ok, true);
  assert.deepEqual(await purgeOf(f, owner), [...w.owner.objects, stray].sort());
  const storage = storageClient(f);
  const done = await drainStoragePurge(serviceClient(f, storage), storage);
  assert.equal(done.removed, w.owner.objects.length + 1);
  assert.equal(done.stopped, null);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM storage.objects WHERE bucket_id = 'inbox-private' AND starts_with(name, $1)", [`${owner}/`])).rows[0].n, 0);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_storage_purge WHERE owner_id = $1", [owner])).rows[0].n, 0);
}));

test("a second call is harmless and answers zeros", () => withFixture(async f => {
  await f.world();
  assert.equal((await f.call(owner, "inbox_delete_my_data")).ok, true);
  const queued = await purgeOf(f, owner);
  const again = await f.call(owner, "inbox_delete_my_data");
  assert.equal(again.ok, true);
  assert.deepEqual(again.data, { imports: 0, events: 0, rules: 0, entities: 0, notifications: 0, objects_queued: 0 });
  assert.deepEqual(await purgeOf(f, owner), queued);
}));

test("only a signed-in account may call it", () => withFixture(async f => {
  await f.world();
  const anon = await f.call(null, "inbox_delete_my_data");
  assert.equal(anon.ok, false);
  const before = await f.rowsOf(owner);
  const svc = await f.service("SELECT has_function_privilege('service_role', 'public.inbox_delete_my_data()', 'EXECUTE') AS s, has_function_privilege('anon', 'public.inbox_delete_my_data()', 'EXECUTE') AS a");
  assert.deepEqual(svc[0], { s: false, a: false });
  assert.deepEqual(await f.rowsOf(owner), before);
}));
