import assert from "node:assert/strict";
import test from "node:test";
import { captured, confirmAndApply, deviceOf, envelope, fileOf, flightLd, gateFixture, handlerFor, other, owner, PDF, pageWith, syntheticAdapter, textItem, textOf, urlItem } from "./inbox-gate-harness.mjs";

// The channel contract (S1-13; ACCEPTANCE §3.6, §3.8, §4.21): the same flow through the HTTP inbox-ingest handler (multipart, capture
// key) and through a synthetic second adapter that uses the trusted entry. Both end in the same tables, queue, worker, policy and
// ledger, so Part 2's email adapter can plug in through the same contract with no email dependency. No network.

/** The comparable shape of an import's outcome: nothing that is an id, a time or another user's. */
async function outcome(w, e) {
  const imp = await w.importRow(e.import_id);
  const [x] = await w.extractions(e.import_id);
  // A reconciling action (CONTRACT §15) names the records an earlier action made: their ids are each user's own too.
  const ids = (p) => ({ ...p, new_ids: Object.keys(p.new_ids ?? {}), ...(p.target ? { target: Object.keys(p.target) } : {}),
    ...(p.target && Array.isArray(p.plans) ? { plans: p.plans.map(({ id, ...rest }) => rest) } : {}) });
  const actions = (await w.actions(e.import_id)).map((a) => ({ kind: a.kind, state: a.state, policy: a.policy, reasons: a.match?.policy_reasons,
    payload: ids(a.payload) }));
  const task = await w.taskOf(e.import_id);
  return { status: imp.status, domain: imp.domain, lane: imp.lane, kind: imp.kind, extraction: x && { kind: x.kind, domain: x.domain, draft: x.draft, model: x.model, cost: Number(x.cost_micro_usd) },
    actions, task: task ? [task.state, task.release_reason] : null };
}

test("the same documents through inbox-ingest (capture key) and a synthetic adapter reach the same outcome, ledger and device state", async () => {
  const w = await gateFixture();
  try {
    const key = await w.keyFor(owner);
    const synthetic = syntheticAdapter(w, () => other);
    w.pages.set("https://airline.example/trip/1", pageWith([flightLd]));
    const docs = [
      { name: "booking text", item: () => textItem(textOf("flight")) },
      { name: "receipt", item: () => textItem(textOf("receipt")) },
      { name: "recipe", item: () => textItem(textOf("recipe")) },
      { name: "booking page (JSON-LD)", item: () => urlItem("https://airline.example/trip/1") },
      { name: "plain link", item: () => urlItem("https://blog.example/unreachable-page") },
    ];
    const http = [], second = [];
    for (const d of docs) {
      const r = await w.post({ key: key.token }, envelope([d.item()]));
      assert.equal(r.res.status, 202, `${d.name}: ${r.text}`);
      http.push(r.json.imports[0]);
      const s = await synthetic.submit([d.item()]);
      assert.equal(s.status, 202, `${d.name}: ${JSON.stringify(s)}`);
      assert.deepEqual(Object.keys(s.body).sort(), Object.keys(r.json).sort(), "the same success body");
      second.push(s.body.imports[0]);
    }
    assert.deepEqual(http.map((i) => i.status), second.map((i) => i.status), "the same statuses at capture");
    assert.equal(w.kicks.count, 10, "both channels kick the same worker");
    // One worker handler pass organises both channels' captures.
    const h = handlerFor(w);
    await captured(async () => { assert.equal((await h.call({ mode: "instant" })).status, 202); await h.settled(); });
    for (let i = 0; i < docs.length; i++) {
      const [a, b] = [await outcome(w, http[i]), await outcome(w, second[i])];
      assert.deepEqual(b, a, docs[i].name);
      assert.ok(["needs_review"].includes(a.status), `${docs[i].name}: ${a.status}`);
    }
    assert.equal((await w.importRow(http[0].import_id)).channel, "ios_share");
    assert.equal((await w.importRow(second[0].import_id)).channel, "test_synthetic");
    // The same ledger rows per user: 3 model tasks each; the 2 deterministic ones never reserved a task (S1-15).
    const [mine, theirs] = [await w.balance(owner), await w.balance(other)];
    assert.deepEqual(theirs.data.inbox, mine.data.inbox);
    assert.equal(mine.data.inbox.tasksUsed, 3);
    // In any order: one pass runs both users' jobs side by side.
    const rows = async (uid) => (await w.spends(uid)).map((r) => [r.state, r.mode, Number(r.cost_micro_usd)]).sort((a, b) => a[2] - b[2]);
    assert.deepEqual(await rows(owner), await rows(other));
    // Each user's device sees only their own work, in the same shape, and applies it the same way.
    for (const [uid, entries] of [[owner, http], [other, second]]) {
      const device = deviceOf(w, uid);
      const state = await device.state();
      assert.equal(state.unresolved, docs.length);
      assert.deepEqual(state.imports.map((i) => i.id).sort(), entries.map((e) => e.import_id).sort(), "nothing of the other channel's user");
      const act = await device.actionOf(entries[1].import_id);
      assert.equal((await confirmAndApply(device, act)).import.status, "filed");
    }
  } finally { await w.db.close(); }
});

test("one ledger for every channel: Free's 4 tasks are shared by the HTTP route and the adapter, so the 5th capture is held whichever it uses", async () => {
  const w = await gateFixture({ pro: false });
  try {
    const key = await w.keyFor(owner);
    const synthetic = syntheticAdapter(w, () => owner);
    const viaHttp = (id) => w.post({ key: key.token }, envelope([textItem(textOf(id))])).then((r) => r.json.imports[0]);
    const viaAdapter = (id) => synthetic.submit([textItem(textOf(id))]).then((r) => r.body.imports[0]);
    const pass = async () => { const h = handlerFor(w); await captured(async () => { await h.call({ mode: "instant" }); await h.settled(); }); };
    const entries = [await viaHttp("flight"), await viaAdapter("hotel"), await viaHttp("receipt"), await viaAdapter("recipe")];
    assert.deepEqual(entries.map((e) => e.status), ["queued", "queued", "queued", "queued"]);
    await pass();
    assert.equal((await w.balance(owner)).data.inbox.tasksUsed, 4);
    // Past the month's 4, a capture that needs the model is held when the worker reaches it (S1-15), whichever channel
    // brought it: every capture is queued first.
    const [fifth, sixth] = [await viaAdapter("train"), await viaHttp("event")];
    assert.deepEqual([fifth.status, sixth.status], ["queued", "queued"]);
    await pass();
    assert.equal((await w.importRow(fifth.import_id)).status, "quota_held");
    assert.equal((await w.importRow(sixth.import_id)).status, "quota_held", "the HTTP route is held by the same meter");
    assert.equal(await w.count("clearlist_ai_tasks"), 4, "held captures reserve nothing");
    assert.equal(w.model.sends.length, 4);
    assert.equal((await w.spends(owner)).length, 4);
  } finally { await w.db.close(); }
});

test("a file capture lands the same way through both channels: private object under the owner prefix, attachment row, owner field refused", async () => {
  const w = await gateFixture();
  try {
    const key = await w.keyFor(owner);
    const synthetic = syntheticAdapter(w, () => other);
    const [pdfA, pdfB] = [PDF("channel a"), PDF("channel b")];
    const viaHttp = await w.post({ key: key.token }, envelope([fileOf(pdfA)]), { "file-0": pdfA });
    assert.equal(viaHttp.res.status, 202, viaHttp.text);
    const viaAdapter = await synthetic.submit([fileOf(pdfB)], { files: { "file-0": pdfB } });
    assert.equal(viaAdapter.status, 202);
    const rows = async (uid) => (await w.db.query(`SELECT a.sniffed_mime, a.object_path, i.kind, i.status, i.lane FROM inbox_attachments a
      JOIN inbox_imports i ON i.id = a.import_id WHERE a.owner_id = $1`, [uid])).rows;
    const [a, b] = [await rows(owner), await rows(other)];
    assert.equal(a.length, 1);
    assert.deepEqual(b.map(({ object_path, ...r }) => r), a.map(({ object_path, ...r }) => r));
    assert.ok(a[0].object_path.startsWith(`${owner}/`) && b[0].object_path.startsWith(`${other}/`), "each under its own owner's prefix");
    assert.equal((await w.db.query("SELECT count(*)::int AS n FROM storage.objects")).rows[0].n, 2);
    // Neither channel can name an owner: the field is refused on both.
    const bad = { ...envelope([textItem("hi")]), owner_id: other };
    assert.equal((await w.post({ key: key.token }, bad)).res.status, 400);
    assert.equal((await synthetic.submit([textItem("hi")], { row: { owner_id: owner } })).ok, false);
  } finally { await w.db.close(); }
});

test("the public route refuses the trusted channels, so Part 2's email can only arrive through the trusted entry", async () => {
  const w = await gateFixture();
  try {
    const key = await w.keyFor(owner);
    for (const channel of ["test_synthetic", "email"]) {
      const r = await w.post({ key: key.token }, envelope([textItem("hello")], { channel }));
      assert.equal(r.res.status, 403, channel);
      assert.equal(r.json.error, "channel_disabled");
    }
    assert.equal(await w.count("inbox_imports"), 0);
    const mail = await syntheticAdapter(w, () => owner).submit([textItem("mail")], { row: { channel: "email" } });
    assert.equal(mail.ok, false, "and Part 1's core still refuses email");
  } finally { await w.db.close(); }
});
