// GDPR sweep G-D1 (docs/gdpr/PII_LAYER.md; docs/gdpr/REDTEAM_1.md, "a bare first name ... in a sentence"): the Smart Inbox
// worker's known names (20261218160000_inbox_known_names).
//
// - inbox_worker_load answers known_names: the owner's display name and e-mail, then the display names of the people who
//   share a live list or trip with the owner (most recently joined first), and nobody else; trimmed, distinct ignoring
//   case, at most 200 characters each and 20 in all. Service role only, like the rest of the load.
// - The worker hands them to the placeholder detector alone: a member's bare first name in a note never reaches the model
//   (instant or overnight), and no name the owner didn't type is stored, logged or carried anywhere.
// - They come from membership: once the member is removed, the same note goes out with the name as written.
// No network, no secrets, no real model: PGlite with the simulated model client of inbox-worker-harness.mjs.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { knownNamesOf, prepare } from "../functions/inbox-worker/pipeline.ts";
import { WorkerStore } from "../functions/inbox-worker/store.ts";
import { captured, other, owner, textOf, workerFixture } from "./inbox-worker-harness.mjs";
import { patch } from "./schema-fixture.mjs";
import { catalog, id, L, R, tripAiFixture, XR } from "./trip-ai-fixture.mjs";

const KNOWN_NAMES = "20261218160000";
const OWNER_EMAIL = `${owner}@example.test`;
// Invented people (none of them is a name the red-team corpus uses).
const ottilie = id(90), wenceslas = id(91), wilhelmina = id(92), cosima = id(93), leopold = id(94), saoirse = id(95);
const namesake = id(96), blank = id(97), standIn = id(98);
/** Olive's list that she deleted: its members share nothing live with her. */
const D = id(80);
const OTTILIE = "Ottilie Brennan-Shaw", WENCESLAS = "Wenceslas Ambrose-Quill";

/** A user with [name] on their profile (null: none) and an e-mail, as the fixture's people are made. */
async function person(f, uid, name, email = `${uid}@example.test`) {
  await f.db.query("INSERT INTO auth.users(id, email) VALUES ($1, $2)", [uid, email]);
  await f.db.query("INSERT INTO clearlist_profiles(id, display_name, email) VALUES ($1, $2, $3)", [uid, name, email]);
}
/** [uid] joins [list] as [display] (what list_shares shows the others) at [joined]. */
const share = (f, list, uid, display, joined = new Date().toISOString(), role = "editor") =>
  f.db.query("INSERT INTO list_shares(list_id, user_id, role, display_name, joined_at) VALUES ($1, $2, $3, $4, $5)", [list, uid, role, display, joined]);
/** Olive removes [uid] from [list], as the apps do. */
const removeMember = (f, list, uid) => f.as(owner, "DELETE FROM list_shares WHERE list_id = $1 AND user_id = $2", [list, uid]);

/** [uid] submits a note; the worker's load for its job, as the service role (the job stays leased). */
async function loadFor(w, uid, text = `A note ${randomUUID()}`) {
  const e = await w.submitText(uid, text);
  const job = (await w.claim("instant", 10)).find((j) => j.import_id === e.import_id);
  return { job, loaded: await w.must("inbox_worker_load", { p_job: job.job_id, p_token: job.lease_token }) };
}

/** A store that records what every load answered. */
function recordingStore(w) {
  const loads = [];
  const store = new WorkerStore({
    rpc: async (fn, args) => {
      const r = await w.client.rpc(fn, args);
      if (fn === "inbox_worker_load" && r.data) loads.push(r.data);
      return r;
    },
  });
  return { store, loads };
}

/** Every text a model request carries (the instant sends and the overnight batch requests). */
const requestText = (body) => body.messages.flatMap((m) => m.content).map((b) => b.text ?? b.source?.data ?? "").join("\n");
const sentText = (w) => [...w.model.sends, ...w.model.submits.flat().map((r) => r.body)].map(requestText).join("\n");

/** Every row of every inbox and AI-ledger table, as JSON text; an import's own text_body left out (the owner typed it). */
async function storedText(w) {
  const tables = (await w.db.query(`SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = 'public' AND c.relkind = 'r' AND (c.relname LIKE 'inbox\\_%' OR c.relname LIKE 'clearlist\\_inbox\\_%' OR c.relname LIKE 'clearlist\\_ai\\_%')
    ORDER BY 1`)).rows.map((r) => r.relname);
  assert.ok(tables.includes("inbox_imports") && tables.includes("inbox_events") && tables.includes("inbox_jobs"), tables.join(","));
  const out = [];
  for (const t of tables) {
    const rows = (await w.db.query(`SELECT (to_jsonb(t) - 'text_body')::text AS j FROM public.${t} t`)).rows;
    out.push(...rows.map((r) => `${t}: ${r.j}`));
  }
  return out.join("\n");
}

test("the migration replaces only inbox_worker_load's body: same signature, definer, search_path and single grantee", async () => {
  const before = await tripAiFixture({ skip: [KNOWN_NAMES] });
  const after = await tripAiFixture();
  try {
    // Nothing else in the catalog moves: no table, column, policy, grant or function is added, dropped or changed.
    assert.deepEqual([...await catalog(after.db)].sort(), [...await catalog(before.db)].sort());
    const body = async (db) => (await db.query("SELECT prosrc FROM pg_proc WHERE oid = 'public.inbox_worker_load(uuid,uuid)'::regprocedure")).rows[0].prosrc;
    assert.doesNotMatch(await body(before.db), /known_names/);
    assert.match(await body(after.db), /'known_names', v_names/);
    const fn = (await after.db.query(`SELECT prosecdef, proconfig FROM pg_proc WHERE oid = 'public.inbox_worker_load(uuid,uuid)'::regprocedure`)).rows[0];
    assert.deepEqual([fn.prosecdef, fn.proconfig], [true, ['search_path=""']]);
    const execute = async (role) => (await after.db.query("SELECT has_function_privilege($1, 'public.inbox_worker_load(uuid,uuid)', 'EXECUTE') AS ok", [role])).rows[0].ok;
    assert.deepEqual([await execute("anon"), await execute("authenticated"), await execute("service_role")], [false, false, true]);
    assert.equal((await after.db.query("SELECT has_function_privilege('public', 'public.inbox_worker_load(uuid,uuid)', 'EXECUTE') AS ok")).rows[0].ok, false);
    const sql = patch(KNOWN_NAMES);
    assert.match(sql, /REVOKE ALL ON FUNCTION public\.inbox_worker_load\(uuid, uuid\) FROM PUBLIC, anon, authenticated;\nGRANT EXECUTE ON FUNCTION public\.inbox_worker_load\(uuid, uuid\) TO service_role;/);
    assert.doesNotMatch(sql.replace(/--.*$/gm, ""), /\b(DROP|ALTER|TRUNCATE|INSERT|UPDATE|DELETE)\b|CREATE (TABLE|INDEX|POLICY|TRIGGER|EXTENSION)/i);
  } finally { await before.db.close(); await after.db.close(); }
});

test("the load answers the owner's name and e-mail, then each co-member's display name, and nobody else's", async () => {
  const w = await workerFixture();
  try {
    // A fixed clock for the fixture's memberships, so "most recently joined first" is deterministic.
    await w.db.query("UPDATE list_shares SET joined_at = '2026-01-01T00:00:00Z'");
    await person(w, ottilie, OTTILIE);
    await share(w, R, ottilie, OTTILIE, "2026-12-10T00:00:00Z");
    // Whitespace runs in a stored name become one space.
    await person(w, saoirse, "Saoirse Quennell");
    await share(w, L, saoirse, "  Saoirse \n\t Quennell  ", "2026-12-09T00:00:00Z");
    // The apps' stand-in name on the list: the person's profile name is used instead.
    await person(w, leopold, "Leopold Marchbanks");
    await share(w, L, leopold, "Collaborator", "2026-12-08T00:00:00Z");
    // A namesake of the owner (ignoring case) is the owner's name once; a blank name and stand-ins alone add nothing.
    await person(w, namesake, "OLIVE");
    await share(w, R, namesake, "OLIVE", "2026-12-07T00:00:00Z");
    await person(w, blank, null);
    await share(w, L, blank, "   ", "2026-12-06T00:00:00Z");
    await person(w, standIn, "Someone");
    await share(w, L, standIn, "Owner", "2026-12-05T00:00:00Z");
    // Nobody who shares no live list with Olive: a member of Xavi's trip only, a member of a list Olive deleted.
    await person(w, wilhelmina, "Wilhelmina Thorncastle");
    await share(w, XR, wilhelmina, "Wilhelmina Thorncastle", "2026-12-11T00:00:00Z");
    await person(w, cosima, "Cosima Fairweather");
    await w.db.query("INSERT INTO grocery_lists(id, user_id, name) VALUES ($1, $2, 'Old plans')", [D, owner]);
    await share(w, D, owner, "Olive", "2026-12-12T00:00:00Z", "owner");
    await share(w, D, cosima, "Cosima Fairweather", "2026-12-12T00:00:00Z");
    await w.db.query("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [D]);

    const { job, loaded } = await loadFor(w, owner);
    // Owner first; then the co-members on trip R and list L, newest membership first, then by name. Pat's account
    // deletion has started, but he is still a member: his name is still one to hide. Remy (removed from R), Sam (on
    // nothing), Xavi, Wilhelmina (Xavi's trip only) and Cosima (a deleted list only) are not here.
    assert.deepEqual(loaded.known_names, ["Olive", OWNER_EMAIL, OTTILIE, "Saoirse Quennell", "Leopold Marchbanks", "Ada", "Eddie", "Pat", "Vera"]);
    // Every other key of the load is unchanged.
    assert.deepEqual(Object.keys(loaded).sort(), ["actions", "attachment", "ceiling_pence", "consent", "extraction", "flags", "import", "job",
      "known_names", "ops", "related", "settings", "shared_trips", "task"]);

    // The worker's input carries exactly those names, for the detector.
    const p = await prepare(job, w.deps());
    assert.equal(p.ok, true);
    assert.deepEqual(p.ctx.input.knownNames, loaded.known_names);

    // Xavi's load: his own name and e-mail, and the one person who shares his trip.
    const xavi = await loadFor(w, other);
    assert.deepEqual(xavi.loaded.known_names, ["Xavi", `${other}@example.test`, "Wilhelmina Thorncastle"]);

    // A member Olive removes is gone from her next load.
    await removeMember(w, R, ottilie);
    assert.equal((await loadFor(w, owner)).loaded.known_names.includes(OTTILIE), false);
  } finally { await w.db.close(); }
});

test("the load is bounded: at most 20 names, each at most 200 characters, owner first", async () => {
  const w = await workerFixture();
  try {
    // A list Olive shares with 30 more people, and one legacy name longer than the 20260927100200 bound (a row from
    // before it: the constraint is NOT VALID, so such a row can exist).
    const big = id(81);
    await w.db.query("UPDATE list_shares SET joined_at = '2026-01-01T00:00:00Z'");
    await w.db.query("INSERT INTO grocery_lists(id, user_id, name) VALUES ($1, $2, 'Street party')", [big, owner]);
    await share(w, big, owner, "Olive", "2026-12-01T00:00:00Z", "owner");
    for (let i = 0; i < 30; i++) {
      const uid = id(200 + i);
      await person(w, uid, `Neighbour Number${String(i).padStart(2, "0")}`);
      await share(w, big, uid, `Neighbour Number${String(i).padStart(2, "0")}`, new Date(Date.UTC(2026, 11, 1, 0, i)).toISOString());
    }
    await w.db.query("ALTER TABLE list_shares DROP CONSTRAINT list_shares_display_name_length");
    const long = `Bartholomew ${"Quillfeather".repeat(30)}`;
    await person(w, id(250), "Bartholomew");
    await share(w, big, id(250), long, "2026-12-31T00:00:00Z");

    const { loaded } = await loadFor(w, owner);
    const names = loaded.known_names;
    assert.equal(names.length, 20);
    assert.deepEqual(names.slice(0, 3), ["Olive", OWNER_EMAIL, long.slice(0, 200)], "owner first, then the newest member, cut to 200 characters");
    assert.ok(names.every((n) => typeof n === "string" && n.length > 0 && n.length <= 200 && n === n.trim()));
    assert.equal(new Set(names.map((n) => n.toLowerCase())).size, 20, "distinct");
    // The newest 17 of the 30 come next, newest first.
    assert.deepEqual(names.slice(3), Array.from({ length: 17 }, (_, k) => `Neighbour Number${String(29 - k).padStart(2, "0")}`));
  } finally { await w.db.close(); }
});

test("the worker keeps only string names, trimmed, distinct, at most 20 of at most 200 characters (knownNamesOf)", () => {
  assert.deepEqual(knownNamesOf({}), []);
  assert.deepEqual(knownNamesOf({ known_names: null }), []);
  assert.deepEqual(knownNamesOf({ known_names: "Ottilie" }), []);
  assert.deepEqual(knownNamesOf({ known_names: [" Ottilie ", "Ottilie", "", "   ", 7, null, { n: "x" }, "x".repeat(201), "y".repeat(200)] }),
    ["Ottilie", "y".repeat(200)]);
  const many = Array.from({ length: 40 }, (_, i) => `Person ${i}`);
  assert.deepEqual(knownNamesOf({ known_names: many }), many.slice(0, 20));
});

test("a member's bare first name in a note reaches the model only as a placeholder, and no name is stored, logged or carried", async () => {
  const w = await workerFixture();
  try {
    await person(w, ottilie, OTTILIE, "ottilie.brennanshaw@example.test");
    await share(w, R, ottilie, OTTILIE);
    await person(w, wenceslas, WENCESLAS);
    await share(w, L, wenceslas, WENCESLAS);
    const { store, loads } = recordingStore(w);

    const note = "Remind Ottilie to bring the tent";
    const e = await w.submitText(owner, note);
    const { lines } = await captured(() => w.run({ store }));
    assert.equal((await w.job(e.import_id)).state, "done");
    assert.ok(loads[0].known_names.includes(OTTILIE) && loads[0].known_names.includes(WENCESLAS), "the worker read the members' names");

    // The model saw the note with the name as a placeholder, and no other form of any known name.
    assert.ok(w.model.sends.length >= 1, "the note went to the model");
    const sent = sentText(w);
    assert.match(sent, /Remind ⟦NAME_1⟧ to bring the tent/);
    assert.doesNotMatch(sent, /ottilie|brennan|shaw|wenceslas|ambrose|quill|olive|example\.test|known_names/i);

    // Nothing the worker stored, logged or printed holds a name the owner didn't type (or the one they did, outside
    // their own text_body), nor the key itself.
    const stored = await storedText(w);
    assert.match(stored, new RegExp(e.import_id), "the scan read the import's rows");
    assert.doesNotMatch(stored, /ottilie|brennan|wenceslas|ambrose|olive|example\.test|known_names/i);
    const logged = JSON.stringify(w.logs) + lines.join("\n");
    assert.doesNotMatch(logged, /ottilie|brennan|wenceslas|ambrose|olive|example\.test|known_names|NAME_1/i);
    assert.equal((await w.importRow(e.import_id)).text_body, note, "the owner's own text is kept as they typed it");

    // The names come from membership: once Olive removes Ottilie, the same note goes out as written.
    await removeMember(w, R, ottilie);
    const before = w.model.sends.length;
    const again = await w.submitText(owner, `${note}, please`);
    await w.run({ store });
    assert.equal((await w.job(again.import_id)).state, "done");
    assert.equal(loads.at(-1).known_names.includes(OTTILIE), false);
    assert.ok(w.model.sends.length > before);
    const later = w.model.sends.slice(before).map(requestText).join("\n");
    assert.match(later, /Remind Ottilie to bring the tent, please/);
    assert.doesNotMatch(later, /⟦NAME_/);
  } finally { await w.db.close(); }
});

test("overnight: the batch request and the carry hold no name; a membership change before the result sends the import to review, uncharged", async () => {
  const w = await workerFixture();
  try {
    await person(w, ottilie, OTTILIE);
    await share(w, R, ottilie, OTTILIE);
    const night = { lane: "overnight" };
    const note = "Remind Ottilie to bring the passports.";

    // Unchanged membership: the result is read with the same placeholders, extracted and charged as usual.
    const a = await w.submitText(owner, `${textOf("flight")}\n${note}`, night);
    assert.equal((await w.submitNight()).batched, 1);
    const sent = sentText(w);
    assert.match(sent, /Remind ⟦NAME_1⟧ to bring the passports\./);
    assert.doesNotMatch(sent, /ottilie|brennan|olive|example\.test|known_names/i);
    const carry = JSON.stringify((await w.job(a.import_id)).carry);
    assert.match(carry, /"pii":"[0-9a-f]+"/, "the carry keeps only a digest of the placeholdered text");
    assert.doesNotMatch(carry, /ottilie|brennan|olive|example\.test|known_names|NAME_/i);
    assert.equal((await w.poll()).completed, 1);
    assert.deepEqual([(await w.importRow(a.import_id)).status, (await w.taskOf(a.import_id)).state], ["needs_review", "settled"]);
    assert.equal((await w.extractions(a.import_id))[0].domain, "booking");

    // Ottilie leaves between the batch submit and its result: the rebuilt placeholders differ from those sent, so nothing
    // is restored with them; the import goes to a person and its task is released (router.ts resumeOvernight).
    const b = await w.submitText(owner, `${textOf("hotel")}\n${note}`, night);
    assert.equal((await w.submitNight()).batched, 1);
    await removeMember(w, R, ottilie);
    assert.equal((await w.poll()).completed, 1);
    assert.deepEqual([(await w.importRow(b.import_id)).status, (await w.taskOf(b.import_id)).state], ["needs_review", "released"]);
    assert.deepEqual(await w.extractions(b.import_id), []);
    const processed = (await w.events(b.import_id)).find((x) => x.event === "worker.processed");
    assert.deepEqual([processed.detail.route, processed.detail.charged], ["validation_failed", false]);

    assert.doesNotMatch(await storedText(w), /ottilie|brennan|olive|example\.test|known_names/i);
  } finally { await w.db.close(); }
});
