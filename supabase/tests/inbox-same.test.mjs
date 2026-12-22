// A capture about something saved before (same.ts, 20270106100000_inbox_worker_saved; android/docs/API_CONTRACT.md §19.4):
// the rule by itself, then the real worker with a mock model. Every capture here is made up for this file; none is taken
// from the measured pictures.
import "./inbox-test-ref-key.mjs";
import assert from "node:assert/strict";
import test from "node:test";
import { DESTINATIONS_FLAG, UNIVERSAL_FLAG } from "./inbox-fixture.mjs";
import { rpc } from "./inbox-v1-wire.mjs";
import { other, owner, workerFixture } from "./inbox-worker-harness.mjs";
import { cannedMessage, emptyReply } from "../functions/_shared/inbox/model.ts";
import { savedBefore } from "../functions/_shared/inbox/same.ts";
import { SCHEMAS } from "../functions/_shared/inbox/schemas.ts";

// ---------------------------------------------------------------- the rule

const text = (label, value) => ({ id: "f", label, kind: "text", text: value, basis: "printed" });
const on = (start, role = "starts") => ({ id: "d", role, start, exact: start.length > 10 ? "minute" : "day", basis: "printed" });
const at = (name) => ({ id: "p", role: "event", name, basis: "printed" });
const facts = (more = {}) => ({ v: 1, ...more });
let n = 0;
const saved = (title, f = {}, state = "applied") => ({ import: `import-${++n}`, state, item: `item-${n}`, title, facts: facts(f) });
const fits = (title, f, ...earlier) => savedBefore(title, facts(f), earlier).map((x) => [earlier.find((e) => e.item === x.item).title, x.by]);

test("the same reference is the same thing, whatever each is called and whenever it is", () => {
  const order = saved("Allotment shed delivery", { type: "delivery note", fields: [text("Order", "GH-48213")], dates: [on("2027-06-03", "delivery")] });
  assert.deepEqual(fits("Your delivery has a new day", { type: "message", fields: [text("Ref", "GH-48213")], dates: [on("2027-06-10", "delivery")] }, order), [["Allotment shed delivery", "reference"]]);
  // In the name, in lower case, with a slash for the hyphen.
  assert.deepEqual(fits("Order gh/48213 is delayed", {}, order), [["Allotment shed delivery", "reference"]]);
  // A long number nobody labelled counts too; a short one, a year, a day or a time never does.
  const ticket = saved("Choir trip coach", { fields: [{ id: "f", label: "Ticket", kind: "number", number: "90417765", basis: "printed" }] });
  assert.deepEqual(fits("Coach leaves earlier", { fields: [text("Ticket no.", "90417765")] }, ticket), [["Choir trip coach", "reference"]]);
  for (const weak of ["A12", "2027", "12/06/2027", "2027-06-12", "18:30", "Row 4 Seat 12"]) {
    assert.deepEqual(fits("Coach leaves earlier", { fields: [text("Detail", weak)] }, saved("Choir trip coach", { fields: [text("Detail", weak)] })), [], weak);
  }
});

test("the same name needs something more in common, and a name that only shares words is another thing", () => {
  const fair = saved("Midsummer Plant Fair", { type: "plant fair", dates: [on("2027-06-19")] });
  assert.deepEqual(fits("Midsummer Plant Fair", { type: "fair", dates: [on("2027-06-26")] }, fair), [["Midsummer Plant Fair", "name"]]);
  assert.deepEqual(fits("plant fair, MIDSUMMER", { type: "fair" }, fair), [["Midsummer Plant Fair", "name"]], "any order, any case");
  assert.deepEqual(fits("Midsummer Plant Fair", { type: "poster" }, fair), [], "nothing more in common");
  assert.deepEqual(fits("Midsummer Plant Fair", { type: "poster", dates: [on("2027-06-19T10:00")] }, fair), [["Midsummer Plant Fair", "name"]], "the same day");
  assert.deepEqual(fits("Midsummer Plant Fair", { type: "poster", fields: [text("Run by", "Dell Road Growers")] }, saved("Midsummer Plant Fair", { fields: [text("Organiser", "Dell Road Growers")] })), [["Midsummer Plant Fair", "name"]], "the same organiser");
  for (const near of ["Midsummer Fair", "Midsummer Plant Fair Volunteers", "Autumn Plant Fair", ""]) assert.deepEqual(fits(near, { type: "plant fair", dates: [on("2027-06-19")] }, fair), [], near);
  assert.deepEqual(savedBefore(null, facts({ type: "plant fair" }), [fair]), []);
});

test("near misses stay apart: the same name somewhere else, the same organiser's other event, another reference", () => {
  const hall = saved("Beginners' Pottery", { type: "pottery class", places: [at("Tannery Yard Studio")], fields: [text("Run by", "Kiln & Co")] });
  assert.deepEqual(fits("Beginners' Pottery", { type: "pottery class", places: [at("Harbour Arts Centre")], fields: [text("Run by", "Kiln & Co")] }, hall), [], "another place");
  assert.deepEqual(fits("Beginners' Pottery", { type: "pottery class", places: [at("Tannery Yard")] }, hall), [["Beginners' Pottery", "name"]], "the same place, said shorter");
  assert.deepEqual(fits("Glazing Evening", { type: "pottery class", places: [at("Tannery Yard Studio")], fields: [text("Run by", "Kiln & Co")] }, hall), [], "the organiser's other event");
  const booked = saved("Canal boat day", { type: "boat hire", fields: [text("Booking", "CB-77120")] });
  assert.deepEqual(fits("Canal boat day", { type: "boat hire", fields: [text("Booking", "CB-88431")] }, booked), [], "the same name under another reference");
  // The same reference somewhere else is still two things: where it is outranks what it is numbered.
  assert.deepEqual(fits("Canal boat day", { fields: [text("Booking", "CB-77120")], places: [at("Lower Lock")] }, saved("Canal boat day", { fields: [text("Booking", "CB-77120")], places: [at("Stone Wharf")] })), []);
});

test("several that fit are all offered, a numbered one before any by name, three at most and each item once", () => {
  const a = saved("Lido season pass", { type: "pass" }), b = saved("Lido season pass", { type: "swim pass" });
  assert.deepEqual(fits("Lido season pass", { type: "pass" }, a, b), [["Lido season pass", "name"], ["Lido season pass", "name"]]);
  const numbered = saved("Pass 2027", { fields: [text("No.", "LP-200431")] });
  assert.deepEqual(fits("Lido season pass", { type: "pass", fields: [text("Pass", "LP-200431")] }, a, numbered), [["Pass 2027", "reference"]]);
  const many = [1, 2, 3, 4].map(() => saved("Lido season pass", { type: "pass" }));
  assert.equal(savedBefore("Lido season pass", facts({ type: "pass" }), many).length, 3);
  assert.equal(savedBefore("Lido season pass", facts({ type: "pass" }), [a, { ...a, import: "again" }]).length, 1);
});

// ---------------------------------------------------------------- the worker

const subject = (more = {}) => ({ title: "", type: "", look: "other", concepts: [], summary: "", fields: [], dates: [], places: [], links: [], missing: [], contradictions: [], actions: ["save"], ...more });
const field = (label, value, said = value) => ({ label, kind: "text", value, unit: "", per: "", basis: "printed", said });
const date = (start, said) => ({ role: "starts", start, end: "", zone: "", repeats: "", basis: "printed", said });
const place = (name) => ({ role: "event", name, address: "", basis: "printed", said: name });

/** The worker with the general reading on. [answer]: the text of a capture -> the subjects the model gives for it. */
async function withWorld(answer, fn) {
  const w = await workerFixture({ simulator: (body) => {
    const task = Object.keys(SCHEMAS).find((t) => SCHEMAS[t] === body.output_config.format.schema);
    if (task !== "understand") return cannedMessage(body, emptyReply(SCHEMAS[task]));
    const sent = JSON.stringify(body.messages), key = Object.keys(answer).find((k) => sent.includes(k.split("\n")[0]));
    return cannedMessage(body, { sensitive: "none", helper: "none", subjects: key ? answer[key] : [] });
  } });
  try {
    await w.enable(DESTINATIONS_FLAG);
    await w.enable(UNIVERSAL_FLAG);
    const capture = async (text, uid = owner) => { const e = await w.submitText(uid, text); await w.run(); return w.actions(e.import_id); };
    await fn({ w, capture });
  } finally { await w.db.close(); }
}
const kinds = (rows) => rows.map((a) => [a.ordinal, a.kind, a.policy, a.state]);

const FAIR = "MIDSUMMER PLANT FAIR\nSaturday 19 June 2027\nDell Road allotments";
const MOVED = "Midsummer Plant Fair: because of the roadworks it is now on 26 June 2027\nDell Road allotments";
const fair = (day, said) => [subject({ title: "Midsummer Plant Fair", type: "plant fair", look: "event", dates: [date(day, said)], places: [place("Dell Road allotments")] })];

test("a capture about something saved before offers its details for that item as well as saving it, and decides nothing", () => withWorld(
  { [FAIR]: fair("2027-06-19", "19 June 2027"), [MOVED]: fair("2027-06-26", "26 June 2027") }, async ({ w, capture }) => {
    const [first] = await capture(FAIR);
    assert.deepEqual(kinds([first]), [[0, "item.save", "review", "proposed"]]);
    const rows = await capture(MOVED);
    assert.deepEqual(kinds(rows), [[0, "item.save", "review", "proposed"], [1, "item.set_details", "review", "proposed"]]);
    const [own, change] = rows;
    assert.notEqual(own.payload.new_ids.item, first.payload.new_ids.item, "it can still be saved as its own item");
    // For the earlier item, which the server can't see: nothing says what a part replaces, so the device shows that.
    assert.deepEqual(change.payload.target, { item: first.payload.new_ids.item, checked: false });
    assert.ok(change.payload.parts.length > 0 && change.payload.parts.every((p) => !("old" in p)));
    assert.deepEqual(change.payload.parts.filter((p) => p.part === "dates").map((p) => p.new.start), ["2027-06-26"]);
    assert.equal(change.match.possible_amendment, true);
    assert.ok(change.match.policy_reasons.includes("same_name"));
    // The earlier proposal is as it was: nothing was changed, accepted or dismissed for the person.
    assert.deepEqual((await w.db.query("SELECT state, version FROM inbox_actions WHERE id = $1", [first.id])).rows, [{ state: "proposed", version: first.version }]);
    // A rerun gives the same proposals.
    const again = await w.db.query("SELECT count(*)::int AS n FROM inbox_actions WHERE kind = 'item.set_details'");
    assert.equal(again.rows[0].n, 1);
  }));

test("what the person turned down, another person's, and a thing somewhere else are never offered", () => withWorld(
  { [FAIR]: fair("2027-06-19", "19 June 2027"), [MOVED]: fair("2027-06-26", "26 June 2027"),
    "Midsummer Plant Fair at Quarry Bank": [subject({ title: "Midsummer Plant Fair", type: "plant fair", dates: [date("2027-06-19", "19 June 2027")], places: [place("Quarry Bank")] })] }, async ({ w, capture }) => {
    // Another person's capture of the same poster.
    await capture(FAIR, other);
    const [mine] = await capture(MOVED);
    assert.deepEqual(kinds([mine]), [[0, "item.save", "review", "proposed"]]);
    const [first, toMine] = await capture(FAIR);
    assert.equal(toMine.payload.target.item, mine.payload.new_ids.item, "the person's own earlier capture of it");
    assert.deepEqual(kinds(await capture("Midsummer Plant Fair at Quarry Bank\n19 June 2027")), [[0, "item.save", "review", "proposed"]], "the same name and day, somewhere else");
    const dismissed = await rpc(w, owner)("inbox_decide", { p_action: first.id, p_decision: "dismiss", p_version: first.version });
    assert.ok(dismissed.ok, dismissed.message);
    const later = await capture(`${MOVED}\nGates 10 am`);
    assert.deepEqual(later.filter((a) => a.kind === "item.set_details").map((a) => a.payload.target.item), [mine.payload.new_ids.item], "not the one that was turned down");
  }));

test("a database without the function yet saves the capture as its own item, as before", () => withWorld(
  { [FAIR]: fair("2027-06-19", "19 June 2027"), [MOVED]: fair("2027-06-26", "26 June 2027") }, async ({ w, capture }) => {
    await capture(FAIR);
    await w.db.exec("DROP FUNCTION public.inbox_worker_saved(uuid, uuid)");
    assert.deepEqual(kinds(await capture(MOVED)), [[0, "item.save", "review", "proposed"]]);
  }));

test("the function is the worker's alone and tells of nobody else's captures", () => withWorld({ [FAIR]: fair("2027-06-19", "19 June 2027") }, async ({ w, capture }) => {
  await capture(FAIR);
  for (const role of ["anon", "authenticated"]) {
    assert.equal((await w.db.query("SELECT has_function_privilege($1, 'public.inbox_worker_saved(uuid, uuid)', 'EXECUTE') AS ok", [role])).rows[0].ok, false, role);
  }
  await assert.rejects(w.db.query("SELECT public.inbox_worker_saved(gen_random_uuid(), gen_random_uuid())"), "a job that isn't leased");
}));
