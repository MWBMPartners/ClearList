// Smart Inbox core (20261218100000_inbox_core): the private bucket inbox-private, its restrictive policy, the
// attachment rows that point into it, and the Storage stand-in later batches upload through
// (docs/universal-inbox/PLAN.md §4, batch S1-01).
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { ACTORS, BUCKET, inboxFixture, MIMES, objectPath, other, owner, storageClient } from "./inbox-fixture.mjs";

async function withFixture(fn) {
  const f = await inboxFixture();
  try { await fn(f); } finally { await f.db.close(); }
}
const names = rows => rows.map(r => r.name).sort();

test("inbox-private is the one bucket the migrations make: private, at most 10,000,000 bytes, the six contract types", () => withFixture(async f => {
  assert.deepEqual((await f.db.query("SELECT id, name, public, file_size_limit::int AS limit, allowed_mime_types FROM storage.buckets")).rows,
    [{ id: BUCKET, name: BUCKET, public: false, limit: 10000000, allowed_mime_types: MIMES }]);
  // The policy that keeps clients out, whatever else storage.objects allows.
  assert.deepEqual((await f.db.query(`SELECT permissive, roles::text AS roles, cmd, qual, with_check FROM pg_policies
    WHERE schemaname = 'storage' AND tablename = 'objects' AND policyname = 'inbox-private: no client access'`)).rows,
    [{ permissive: "RESTRICTIVE", roles: "{anon,authenticated}", cmd: "ALL", qual: "(bucket_id <> 'inbox-private'::text)",
      with_check: "(bucket_id <> 'inbox-private'::text)" }]);
  // With the platform's grants, clients still read no bucket: RLS is on and nothing admits them.
  await f.db.exec("GRANT USAGE ON SCHEMA storage TO anon, authenticated; GRANT SELECT ON storage.buckets TO anon, authenticated;");
  for (const [name, uid] of ACTORS) assert.deepEqual(await f.as(uid, "SELECT id FROM storage.buckets"), [], name);
}));

test("no client reaches an inbox-private object, their own included, even with the platform's grants and an owner policy; other buckets keep theirs", () => withFixture(async f => {
  const w = await f.world();
  // As on the platform: clients hold every privilege on storage.objects and policies decide. Add the broadest
  // owner policy a later bucket might bring, and a public read, to prove they can't open inbox-private.
  await f.db.exec(`GRANT USAGE ON SCHEMA storage TO anon, authenticated, service_role;
    GRANT SELECT, INSERT, UPDATE, DELETE ON storage.objects TO anon, authenticated, service_role;
    CREATE POLICY "test owner all" ON storage.objects FOR ALL TO authenticated USING (owner_id = auth.uid()::text) WITH CHECK (owner_id = auth.uid()::text);
    CREATE POLICY "test public read" ON storage.objects FOR SELECT TO anon USING (true);`);
  // Olive's original is stamped with her id (the worst case: written with her JWT), next to a receipt photo of hers.
  const mine = objectPath(owner, randomUUID(), randomUUID());
  await f.db.query("INSERT INTO storage.objects(bucket_id, name, owner_id) VALUES ($1, $2, $3), ('receipts', 'olive.jpg', $3)", [BUCKET, mine, owner]);

  assert.deepEqual(names(await f.as(owner, "SELECT name FROM storage.objects")), ["olive.jpg"]);
  assert.deepEqual(names(await f.as(null, "SELECT name FROM storage.objects")), ["olive.jpg"]);
  for (const [name, uid] of ACTORS) {
    assert.deepEqual(await f.as(uid, "SELECT name FROM storage.objects WHERE bucket_id = $1", [BUCKET]), [], name);
    assert.deepEqual(await f.as(uid, "UPDATE storage.objects SET name = name || '.x' WHERE bucket_id = $1 RETURNING name", [BUCKET]), [], name);
    assert.deepEqual(await f.as(uid, "DELETE FROM storage.objects WHERE bucket_id = $1 RETURNING name", [BUCKET]), [], name);
    // Nor write one, under their own prefix and stamped as theirs.
    const path = objectPath(uid ?? randomUUID(), randomUUID(), randomUUID());
    await assert.rejects(f.as(uid, "INSERT INTO storage.objects(bucket_id, name, owner_id) VALUES ($1, $2, auth.uid()::text)", [BUCKET, path]),
      e => e.code === "42501" && /row-level security/.test(e.message), name);
  }
  // Nor move an object of another bucket into it.
  await assert.rejects(f.as(owner, "UPDATE storage.objects SET bucket_id = $1 WHERE name = 'olive.jpg'", [BUCKET]), e => e.code === "42501");
  // The policy is scoped to the bucket: Olive still writes and removes her own receipt photos.
  await f.as(owner, "INSERT INTO storage.objects(bucket_id, name, owner_id) VALUES ('receipts', 'olive-2.jpg', auth.uid()::text)");
  assert.deepEqual(names(await f.as(owner, "DELETE FROM storage.objects WHERE name = 'olive-2.jpg' RETURNING name")), ["olive-2.jpg"]);
  // Every inbox object is still there, and the service role (the Edge functions) sees them all.
  assert.deepEqual(names(await f.service("SELECT name FROM storage.objects WHERE bucket_id = $1", [BUCKET])),
    [mine, ...w.owner.objects, ...w.other.objects, ...w.deleting.objects].sort());
}));

test("attachments: the object path is always <owner>/<import>/<attachment>; declared and sniffed types agree; size and text are capped", () => withFixture(async f => {
  const imp = await f.seedImport(owner, { kind: "file" });
  const a = await f.seedAttachment(imp, {}, { object: false });
  assert.equal(a.object_path, objectPath(owner, imp.id, a.id));
  // Nobody chooses the path: not on insert, not later.
  await assert.rejects(f.seedAttachment(imp, { object_path: objectPath(owner, imp.id, randomUUID()) }, { object: false }), e => e.code === "428C9");
  await assert.rejects(f.service("UPDATE inbox_attachments SET object_path = 'elsewhere' WHERE id = $1", [a.id]), e => e.code === "428C9");
  // An attachment never moves to another import or owner, so its path can't come to name another owner's prefix:
  // not alone, not together with a consistent owner, not by moving its import.
  const theirs = await f.seedImport(other, { kind: "file" });
  const fixed = e => e.code === "23514" && e.hint === "owner_fixed";
  for (const [sql, params] of [["UPDATE inbox_attachments SET import_id = $1 WHERE id = $2", [theirs.id, a.id]],
    ["UPDATE inbox_attachments SET owner_id = $1, import_id = $2 WHERE id = $3", [other, theirs.id, a.id]],
    ["UPDATE inbox_attachments SET owner_id = $1 WHERE id = $2", [other, a.id]],
    ["UPDATE inbox_imports SET owner_id = $1 WHERE id = $2", [other, imp.id]]]) {
    await assert.rejects(f.service(sql, params), fixed, sql);
  }
  assert.equal((await f.db.query("SELECT object_path FROM inbox_attachments WHERE id = $1", [a.id])).rows[0].object_path, a.object_path);

  for (const mime of MIMES) assert.equal((await f.seedAttachment(imp, { sniffed_mime: mime, declared_mime: mime }, { object: false })).sniffed_mime, mime);
  // HEIC and HEIF are one family.
  assert.ok(await f.seedAttachment(imp, { sniffed_mime: "image/heif", declared_mime: "image/heic" }, { object: false }));
  const check = name => e => e.code === "23514" && e.message.includes(name);
  for (const [row, name] of [
    [{ sniffed_mime: "text/plain", declared_mime: "application/pdf" }, "inbox_attachments_mime_family"],
    [{ sniffed_mime: "image/png", declared_mime: "image/jpeg" }, "inbox_attachments_mime_family"],
    // Postgres checks constraints in name order, so an unlisted type on both sides is refused by the declared one first.
    [{ sniffed_mime: "image/gif", declared_mime: "image/gif" }, "inbox_attachments_declared_mime_values"],
    [{ sniffed_mime: "image/gif" }, "inbox_attachments_mime_family"],
    [{ declared_mime: "text/html" }, "inbox_attachments_declared_mime_values"],
    [{ byte_size: 0 }, "inbox_attachments_byte_size_range"], [{ byte_size: 10000001 }, "inbox_attachments_byte_size_range"],
    [{ sha256: "A".repeat(64) }, "inbox_attachments_sha256_format"], [{ page_count: 0 }, "inbox_attachments_page_count_range"],
    [{ sidecar_text: "x".repeat(50001) }, "inbox_attachments_sidecar_text_length"],
  ]) {
    await assert.rejects(f.seedAttachment(imp, row, { object: false }), check(name), name);
  }
  assert.equal((await f.seedAttachment(imp, { byte_size: 10000000, sidecar_text: "x".repeat(50000) }, { object: false })).byte_size, 10000000);
  // Both type columns allow exactly the contract's six.
  for (const column of ["sniffed_mime", "declared_mime"]) {
    const [{ def }] = (await f.db.query("SELECT pg_get_constraintdef(oid) AS def FROM pg_constraint WHERE conname = $1", [`inbox_attachments_${column}_values`])).rows;
    assert.deepEqual([...def.matchAll(/'([^']+)'/g)].map(m => m[1]), MIMES, column);
  }
  // Its rows go with the import.
  await f.service("DELETE FROM inbox_imports WHERE id = $1", [imp.id]);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM inbox_attachments WHERE import_id = $1", [imp.id])).rows[0].n, 0);
}));

test("the Storage stand-in refuses what the bucket refuses; an upload is owner-less, signed for the asked time, and removable", () => withFixture(async f => {
  const storage = storageClient(f);
  const bucket = storage.from(BUCKET);
  const path = objectPath(owner, randomUUID(), randomUUID());
  const pdf = new TextEncoder().encode("%PDF-1.7\n");
  assert.deepEqual(await bucket.upload(path, pdf, { contentType: "application/pdf" }), { data: { path }, error: null });
  assert.deepEqual((await f.db.query("SELECT bucket_id, owner, owner_id FROM storage.objects WHERE name = $1", [path])).rows,
    [{ bucket_id: BUCKET, owner: null, owner_id: null }]);

  const refused = async (promise, status) => { const { data, error } = await promise; assert.equal(data, null); assert.equal(error.status, status); };
  await refused(bucket.upload(objectPath(owner, randomUUID(), randomUUID()), new Uint8Array(10000001), { contentType: "application/pdf" }), 413);
  assert.equal((await bucket.upload(objectPath(owner, randomUUID(), randomUUID()), new Uint8Array(10000000), { contentType: "application/pdf" })).error, null);
  await refused(bucket.upload(objectPath(owner, randomUUID(), randomUUID()), "<html>", { contentType: "text/html" }), 415);
  await refused(bucket.upload(path, pdf, { contentType: "application/pdf" }), 409);
  assert.equal((await bucket.upload(path, pdf, { contentType: "application/pdf", upsert: true })).error, null);
  await refused(storage.from("inbox-public").upload(path, pdf, { contentType: "application/pdf" }), 404);

  const signed = await bucket.createSignedUrl(path, 60);
  assert.match(signed.data.signedUrl, /expiresIn=60$/);
  await refused(bucket.createSignedUrl(objectPath(owner, randomUUID(), randomUUID()), 60), 404);
  assert.deepEqual(new Uint8Array(await (await bucket.download(path)).data.arrayBuffer()), pdf);

  assert.deepEqual(names((await bucket.remove([path])).data), [path]);
  assert.equal((await f.db.query("SELECT count(*)::int AS n FROM storage.objects WHERE name = $1", [path])).rows[0].n, 0);
  await refused(bucket.download(path), 404);
  assert.deepEqual(storage.calls.map(c => c[0]), ["upload", "upload", "upload", "upload", "upload", "upload", "upload", "createSignedUrl", "createSignedUrl",
    "download", "remove", "download"]);
}));
