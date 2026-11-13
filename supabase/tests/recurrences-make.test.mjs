import assert from "node:assert/strict";
import test from "node:test";
import { balancesFixture, editor, editor2, id, L, other, owner, payer, pending, R, S1, stranger, T1, UNIT, viewer } from "./balances-fixture.mjs";

// clearlist_add_recurring_bill (20261107170000, design §3.2, §7): the server
// makes each of a template's bills once, when an owner's or editor's app
// asks, under the template's row lock. Each test is a rolled-back transaction.

const f = await balancesFixture();
test.after(() => f.db.close());

let n = 3000;
const third = UNIT / 3;
/** A template on L as [uid] (Olive by default): rent, monthly from today, paid by Olive, shared by Olive, Eddie and the guest Gus. */
const create = async (fields = {}, uid = owner) => (await f.insert(uid, "bill_recurrences", {
  id: id(n++), list_id: L, name: "Rent", currency: "GBP", amount_minor: 120000, repeats: "monthly", anchor_date: await f.day(0), payer_user_id: owner,
  shares: [{ user_id: owner, weight: 1, parts: third }, { user_id: editor, weight: 1, parts: third }, { name: " Gus ", weight: 1, parts: third }], ...fields,
}))[0];
const ask = async (uid, recurrence, index = 0) => (await f.as(uid, "SELECT clearlist_add_recurring_bill($1, $2) AS r", [recurrence, index]))[0].r;
const billsOf = async recurrence => (await f.admin("SELECT id FROM bills WHERE recurrence_id=$1 ORDER BY recurrence_index", [recurrence])).map(r => r.id);
const nextOf = async recurrence => (await f.admin("SELECT next_index, next_due::text AS next_due, last_bill_id FROM bill_recurrences WHERE id=$1", [recurrence]))[0];

test("a due template makes one closed bill with its line, people, claims and payer", () => f.tx(async () => {
  const t = await create();
  const reply = await ask(editor, t.id);
  const nextDue = (await f.admin("SELECT (((now() AT TIME ZONE 'UTC')::date) + interval '1 month')::date::text AS d"))[0].d;
  assert.deepEqual(Object.keys(reply).sort(), ["bill_id", "next_due", "next_index", "status"]);
  assert.deepEqual([reply.status, reply.next_index, reply.next_due], ["created", 1, nextDue]);
  const bill = reply.bill_id;
  // The bill: the template's, closed, made by the caller (its creator and the one who closed it), not announced.
  assert.deepEqual(await f.admin(`SELECT list_id, source, mode, currency, merchant, bill_date::text, status, created_by, closed_by, closed_at IS NOT NULL AS closed,
      recurrence_id, recurrence_index, notified_at, service_minor, tip_minor, tax_minor, discount_minor, receipt_total_minor, deleted_at, last_modified_by
    FROM bills WHERE id=$1`, [bill]), [{ list_id: L, source: "recurring", mode: "one_paid", currency: "GBP", merchant: "Rent", bill_date: await f.day(0),
    status: "closed", created_by: editor, closed_by: editor, closed: true, recurrence_id: t.id, recurrence_index: 0, notified_at: null, service_minor: 0,
    tip_minor: 0, tax_minor: 0, discount_minor: 0, receipt_total_minor: null, deleted_at: null, last_modified_by: editor }]);
  // One line: the template's name and amount.
  const lines = await f.admin("SELECT id, list_id, name, quantity, unit_price_minor, total_minor, position, deleted_at FROM bill_lines WHERE bill_id=$1", [bill]);
  assert.equal(lines.length, 1);
  assert.deepEqual({ ...lines[0], id: undefined }, { id: undefined, list_id: L, name: "Rent", quantity: 1, unit_price_minor: null, total_minor: 120000, position: 0, deleted_at: null });
  // A place for each share, in order: members named from their profiles, the guest as normalised.
  const people = await f.admin("SELECT id, user_id, kind, name, position, list_id FROM bill_participants WHERE bill_id=$1 ORDER BY position", [bill]);
  assert.deepEqual(people.map(p => [p.user_id, p.kind, p.name, p.position, p.list_id]),
    [[owner, "member", "Olive", 0, L], [editor, "member", "Eddie", 1, L], [null, "guest", "Gus", 2, L]]);
  // Each share's parts, claimed on the line: the whole unit, so nothing is unclaimed.
  assert.deepEqual(await f.admin("SELECT participant_id, parts, bill_id, list_id FROM bill_claims WHERE line_id=$1 ORDER BY parts, participant_id", [lines[0].id]),
    people.map(p => ({ participant_id: p.id, parts: third, bill_id: bill, list_id: L })).sort((a, b) => a.participant_id.localeCompare(b.participant_id)));
  // Olive's place pays.
  assert.deepEqual(await f.admin("SELECT payer_participant_id FROM bills WHERE id=$1", [bill]), [{ payer_participant_id: people[0].id }]);
  // The template moves on.
  assert.deepEqual(await nextOf(t.id), { next_index: 1, next_due: nextDue, last_bill_id: bill });
  // Every member reads it, as any bill.
  assert.deepEqual(await f.as(viewer, "SELECT id FROM bills WHERE recurrence_id=$1", [t.id]), [{ id: bill }]);
}));

test("asking again for the same index answers exists with that bill; a later index is stale", () => f.tx(async () => {
  // Weekly from three weeks ago: four bills are due (three weeks ago, two, one, today).
  const t = await create({ repeats: "weekly", anchor_date: await f.day(-21) });
  const made = [];
  for (let i = 0; i < 4; i++) {
    const reply = await ask(i % 2 ? owner : editor, t.id, i);
    assert.deepEqual([reply.status, reply.next_index, reply.next_due], ["created", i + 1, await f.day(-21 + 7 * (i + 1))], String(i));
    made.push(reply.bill_id);
  }
  assert.deepEqual(await billsOf(t.id), made);
  assert.deepEqual((await f.admin("SELECT bill_date::text AS d FROM bills WHERE recurrence_id=$1 ORDER BY recurrence_index", [t.id])).map(r => r.d),
    [await f.day(-21), await f.day(-14), await f.day(-7), await f.day(0)]);
  // A second phone asking for one already made (from either owner or editor): exists, with that bill, and nothing new.
  for (const [uid, i] of [[editor2, 0], [owner, 3], [payer, 2]]) {
    assert.deepEqual(await ask(uid, t.id, i), { status: "exists", bill_id: made[i], next_index: 4, next_due: await f.day(7) }, `${uid} ${i}`);
  }
  // A phone ahead of the server: stale. The next one isn't due yet (a week away).
  assert.deepEqual(await ask(editor, t.id, 5), { status: "stale", next_index: 4, next_due: await f.day(7) });
  assert.deepEqual(await ask(editor, t.id, 4), { status: "not_due", next_index: 4, next_due: await f.day(7) });
  assert.deepEqual(await billsOf(t.id), made);
  // A bill later deleted still counts as made.
  await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [made[0]]);
  assert.equal((await ask(editor, t.id, 0)).status, "exists");
  assert.deepEqual(await nextOf(t.id), { next_index: 4, next_due: await f.day(7), last_bill_id: made[3] });
}));

test("not due until the day before its date in UTC", () => f.tx(async () => {
  // No time zone is more than a day ahead of UTC (+14), so a phone's today is at most UTC's tomorrow.
  const later = await create({ anchor_date: await f.day(2) });
  assert.deepEqual(await ask(editor, later.id), { status: "not_due", next_index: 0, next_due: await f.day(2) });
  const tomorrow = await create({ anchor_date: await f.day(1) });
  assert.equal((await ask(editor, tomorrow.id)).status, "created");
  assert.deepEqual(await f.admin("SELECT bill_date::text AS d FROM bills WHERE recurrence_id=$1", [tomorrow.id]), [{ d: await f.day(1) }]);
  assert.deepEqual(await billsOf(later.id), []);
}));

test("paused, deleted, viewers and strangers make nothing", () => f.tx(async () => {
  const t = await create();
  // Viewers, strangers, other owners and a template that doesn't exist: the same forbidden.
  for (const [uid, recurrence] of [[viewer, t.id], [stranger, t.id], [other, t.id], [owner, id(3999)], [stranger, id(3999)]]) {
    assert.deepEqual(await ask(uid, recurrence), { status: "forbidden" }, `${uid} ${recurrence}`);
  }
  // An account being deleted, a missing argument, anon: refused outright.
  for (const [uid, recurrence, index] of [[pending, t.id, 0], [owner, null, 0], [owner, t.id, null]]) {
    await assert.rejects(ask(uid, recurrence, index), f.refusal("42501", "Not allowed"), `${uid} ${recurrence} ${index}`);
  }
  await assert.rejects(ask(null, t.id), f.refusal("42501", /permission denied for function/));
  // Paused, then deleted: nothing, by anyone.
  await f.as(owner, "UPDATE bill_recurrences SET paused=true WHERE id=$1", [t.id]);
  assert.deepEqual(await ask(editor, t.id), { status: "paused", next_index: 0, next_due: await f.day(0) });
  await f.as(owner, "UPDATE bill_recurrences SET deleted_at=now() WHERE id=$1", [t.id]);
  assert.deepEqual(await ask(editor, t.id), { status: "gone" });
  // On a deleted list, or for someone who has left it: forbidden.
  const u = await create();
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
  assert.deepEqual(await ask(editor2, u.id), { status: "forbidden" });
  await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [L]);
  assert.deepEqual(await ask(owner, u.id), { status: "forbidden" });
  assert.deepEqual(await f.admin("SELECT count(*)::int AS n FROM bills WHERE recurrence_id IS NOT NULL"), [{ n: 0 }]);
}));

test("members who left are skipped and the payer outside the shares gets a place", () => f.tx(async () => {
  // Paid by Paula, who isn't in the shares; shared by Olive and Evan. Then Evan leaves the list.
  const t = await create({ payer_user_id: payer, shares: [{ user_id: owner, weight: 1, parts: UNIT / 2 }, { user_id: editor2, weight: 1, parts: UNIT / 2 }] });
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
  const bill = (await ask(editor, t.id)).bill_id;
  const people = await f.admin("SELECT id, user_id, position FROM bill_participants WHERE bill_id=$1 ORDER BY position", [bill]);
  assert.deepEqual(people.map(p => [p.user_id, p.position]), [[owner, 0], [payer, 1]]);
  assert.deepEqual(await f.admin("SELECT participant_id, parts FROM bill_claims WHERE bill_id=$1", [bill]), [{ participant_id: people[0].id, parts: UNIT / 2 }]);
  assert.deepEqual(await f.admin("SELECT payer_participant_id FROM bills WHERE id=$1", [bill]), [{ payer_participant_id: people[1].id }]);
  // A payer who left: no payer (the bill is listed under "no payer"), and no place for them.
  const u = await create({ payer_user_id: payer });
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, payer]);
  const unpaid = (await ask(editor, u.id)).bill_id;
  assert.deepEqual(await f.admin("SELECT payer_participant_id FROM bills WHERE id=$1", [unpaid]), [{ payer_participant_id: null }]);
  assert.deepEqual((await f.admin("SELECT user_id, name FROM bill_participants WHERE bill_id=$1 ORDER BY position", [unpaid])).map(p => p.name), ["Olive", "Eddie", "Gus"]);
  // A guest payer: the share of that name (any spelling) pays; or a place of their own when they aren't in the shares.
  const byGus = await create({ payer_user_id: null, payer_guest: "GUS" });
  const gusBill = (await ask(editor, byGus.id)).bill_id;
  assert.deepEqual(await f.admin(`SELECT p.name, p.position FROM bills b JOIN bill_participants p ON p.id = b.payer_participant_id WHERE b.id=$1`, [gusBill]),
    [{ name: "Gus", position: 2 }]);
  const byHana = await create({ payer_user_id: null, payer_guest: "Hana" });
  const hanaBill = (await ask(editor, byHana.id)).bill_id;
  assert.deepEqual((await f.admin("SELECT name, position FROM bill_participants WHERE bill_id=$1 ORDER BY position", [hanaBill])).map(p => [p.name, p.position]),
    [["Olive", 0], ["Eddie", 1], ["Gus", 2], ["Hana", 3]]);
  assert.deepEqual(await f.admin(`SELECT p.name FROM bills b JOIN bill_participants p ON p.id = b.payer_participant_id WHERE b.id=$1`, [hanaBill]), [{ name: "Hana" }]);
}));

test("monthly dates clamp to the month's end from the anchor", () => f.tx(async () => {
  // Appendix A "recurrence.dates", through the server's function.
  const dates = [["2026-01-31", "monthly", 0, "2026-01-31"], ["2026-01-31", "monthly", 1, "2026-02-28"], ["2026-01-31", "monthly", 2, "2026-03-31"],
    ["2026-01-31", "monthly", 3, "2026-04-30"], ["2026-01-31", "monthly", 12, "2027-01-31"], ["2026-01-31", "monthly", 13, "2027-02-28"],
    ["2028-01-31", "monthly", 1, "2028-02-29"], ["2026-08-30", "monthly", 6, "2027-02-28"], ["2027-02-28", "monthly", 1, "2027-03-28"],
    ["2026-11-02", "weekly", 3, "2026-11-23"], ["2026-12-28", "biweekly", 1, "2027-01-11"]];
  for (const [anchor, repeats, index, date] of dates) {
    assert.deepEqual(await f.service("SELECT clearlist_recurrence_date($1, $2, $3)::text AS d", [anchor, repeats, index]), [{ d: date }], `${anchor} ${repeats} ${index}`);
  }
  // A template's next date is the same function of its anchor and index.
  const t = await create({ anchor_date: await f.day(-40) });
  await f.raw("UPDATE bill_recurrences SET anchor_date='2026-01-31', next_index=12 WHERE id=$1", [t.id]);
  await f.as(owner, "UPDATE bill_recurrences SET name='Flat' WHERE id=$1", [t.id]);
  assert.equal((await nextOf(t.id)).next_due, "2027-01-31");
  await f.raw("UPDATE bill_recurrences SET next_index=13 WHERE id=$1", [t.id]);
  await f.as(owner, "UPDATE bill_recurrences SET name='Flat 2' WHERE id=$1", [t.id]);
  assert.equal((await nextOf(t.id)).next_due, "2027-02-28");
  // Internal: only definer code (and the service role) calls it.
  for (const uid of [owner, null]) {
    await assert.rejects(f.as(uid, "SELECT clearlist_recurrence_date('2026-01-31', 'monthly', 1)"), f.refusal("42501", /permission denied for function/), String(uid));
  }
}));

test("resuming skips the dates that passed", () => f.tx(async () => {
  // Weekly from 23 days ago, paused before it made anything; resumed today, the next is the first date not yet passed.
  const t = await create({ repeats: "weekly", anchor_date: await f.day(-23) });
  await f.as(owner, "UPDATE bill_recurrences SET paused=true WHERE id=$1", [t.id]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1 RETURNING next_index, next_due::text AS d", [t.id]), [{ next_index: 4, d: await f.day(5) }]);
  assert.deepEqual(await ask(editor, t.id, 0), { status: "exists", bill_id: null, next_index: 4, next_due: await f.day(5) });
  assert.equal((await ask(editor, t.id, 4)).status, "not_due");
  // Today's date isn't skipped: resumed on the day, it's due.
  const u = await create({ repeats: "weekly", anchor_date: await f.day(-14) });
  await f.as(owner, "UPDATE bill_recurrences SET paused=true WHERE id=$1", [u.id]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1 RETURNING next_index", [u.id]), [{ next_index: 2 }]);
  assert.equal((await ask(editor, u.id, 2)).status, "created");
  // A pause and resume that skips nothing leaves the count alone; so does an edit while it's paused.
  await f.as(owner, "UPDATE bill_recurrences SET paused=true, name='Flat' WHERE id=$1", [u.id]);
  assert.deepEqual(await f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1 RETURNING next_index, next_due::text AS d", [u.id]), [{ next_index: 3, d: await f.day(7) }]);
}));

test("the unique index refuses a second bill for an occurrence", () => f.tx(async () => {
  const t = await create();
  // The service role (only it can write the recurrence columns directly) makes occurrence 0 by hand.
  await f.service("INSERT INTO bills(id,list_id,currency,source,recurrence_id,recurrence_index) VALUES ($1,$2,'GBP','recurring',$3,0)", [id(3900), L, t.id]);
  await assert.rejects(f.service("INSERT INTO bills(id,list_id,currency,recurrence_id,recurrence_index) VALUES ($1,$2,'GBP',$3,0)", [id(3901), L, t.id]),
    f.refusal("23505", /bills_recurrence_occurrence/));
  // The RPC then can't make it again: the whole call fails, the template is unchanged.
  await assert.rejects(ask(editor, t.id), f.refusal("23505", /bills_recurrence_occurrence/));
  assert.deepEqual(await nextOf(t.id), { next_index: 0, next_due: await f.day(0), last_bill_id: null });
  assert.deepEqual(await billsOf(t.id), [id(3900)]);
  // Other templates' occurrences, and bills of no template, are independent.
  const u = await create();
  assert.equal((await ask(editor, u.id)).status, "created");
  for (const i of [3902, 3903]) await f.service("INSERT INTO bills(id,list_id,currency) VALUES ($1,$2,'GBP')", [id(i), L]);
}));

test("the RPC authorises, then locks the template FOR UPDATE before it reads next_index", () => f.tx(async () => {
  const body = (await f.admin("SELECT pg_get_functiondef('public.clearlist_add_recurring_bill(uuid,integer)'::regprocedure) AS d"))[0].d;
  const forbidden = body.indexOf("RETURN json_build_object('status', 'forbidden')");
  const lock = body.indexOf("FROM public.bill_recurrences r WHERE r.id = p_recurrence FOR UPDATE;");
  const read = body.indexOf("v_rec.next_index");
  const mark = body.indexOf("PERFORM set_config('clearlist.recurrence', p_recurrence::text, true);");
  const insert = body.indexOf("INSERT INTO public.bills");
  const advance = body.indexOf("UPDATE public.bill_recurrences SET next_index = next_index + 1, last_bill_id = v_bill WHERE id = p_recurrence;");
  assert.ok(forbidden > 0 && lock > forbidden && read > lock, "authorise, lock, then read");
  assert.ok(mark > read && insert > mark && advance > insert, "mark, make, advance");
  assert.match(body, /SECURITY DEFINER/);
  assert.match(body, /SET search_path TO ''/);
  // The bill is closed in the same call, and the marker cleared.
  assert.ok(body.indexOf("UPDATE public.bills SET status = 'closed' WHERE id = v_bill;") > insert);
  assert.ok(body.indexOf("PERFORM set_config('clearlist.recurrence', '', true);") > advance);
}));

test("a list back from the bin makes at most its latest due bill and the three before it; a pause, or nobody asking, as before (review N4)", () => f.tx(async () => {
  /** Asks for the next index until the reply isn't created; the bills' dates, in order. */
  const drain = async t => {
    const made = [];
    for (;;) {
      const r = await ask(editor, t, (await nextOf(t)).next_index);
      if (r.status !== "created") return made;
      made.push((await f.admin("SELECT bill_date::text AS d FROM bills WHERE id=$1", [r.bill_id]))[0].d);
    }
  };
  /** [days] pass for template [t] (its anchor and next date moved back with the triggers off, as in probe R2). */
  const age = (t, days) => f.raw("UPDATE bill_recurrences SET anchor_date = anchor_date - $2::int, next_due = next_due - $2::int WHERE id=$1", [t, days]);
  const made = async (fields, days) => {
    const t = (await create({ anchor_date: await f.day(0), ...fields })).id;
    assert.equal((await drain(t)).length, 1);
    await age(t, days);
    return t;
  };
  // Nobody asked for twenty weeks while the list was live: all twenty are made (§7: the apps take twelve a pull).
  const absent = await made({ repeats: "weekly" }, 140);
  assert.equal((await drain(absent)).length, 20);
  // Twenty weeks in the bin (probe R2b: twenty bills); two weeks; five months of a monthly one; one paused all along; and a
  // weekly template on a stop of Olive's trip, whose trip goes in the bin.
  const binned = await made({ repeats: "weekly" }, 140);
  const short = await made({ repeats: "weekly" }, 14);
  const monthly = await made({ repeats: "monthly" }, 200);
  const paused = await made({ repeats: "weekly" }, 140);
  await f.as(owner, "UPDATE bill_recurrences SET paused=true WHERE id=$1", [paused]);
  const stop = await made({ list_id: S1, repeats: "weekly", shares: [{ user_id: owner, weight: 1, parts: UNIT }] }, 140);
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = ANY($1)", [[L, R]]);
  assert.deepEqual(await ask(editor, binned, 1), { status: "forbidden" });
  // The owner brings them back (the trip's stops went with it, and come back after it).
  for (const list of [L, R, S1]) assert.deepEqual(await f.as(owner, "UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1 RETURNING id", [list]), [{ id: list }]);
  const days = async (...offsets) => Promise.all(offsets.map(o => f.day(o)));
  // The latest due date and the three before it; the older ones are skipped (asking for one answers exists, no bill).
  assert.deepEqual(await drain(binned), await days(-21, -14, -7, 0));
  assert.deepEqual(await ask(editor, binned, 5), { status: "exists", bill_id: null, next_index: 21, next_due: await f.day(7) });
  assert.deepEqual(await drain(stop), await days(-21, -14, -7, 0));
  // Within the cap nothing is skipped.
  assert.deepEqual(await drain(short), await days(-7, 0));
  // Monthly: the last four months' dates (anchor 200 days ago: months 3 to 6).
  const anchor = (await f.admin("SELECT anchor_date FROM bill_recurrences WHERE id=$1", [monthly]))[0].anchor_date;
  const month = async k => (await f.admin("SELECT clearlist_recurrence_date($1, 'monthly', $2)::text AS d", [anchor, k]))[0].d;
  assert.deepEqual(await drain(monthly), [await month(3), await month(4), await month(5), await month(6)]);
  // Paused, it was left alone: its resume skips the dates that passed, as before.
  assert.equal((await nextOf(paused)).next_index, 1);
  await f.as(owner, "UPDATE bill_recurrences SET paused=false WHERE id=$1", [paused]);
  assert.deepEqual(await drain(paused), await days(0));
  // Deleting and restoring again (nothing missed) changes nothing.
  const before = await nextOf(binned);
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id=$1", [L]);
  await f.as(owner, "UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [L]);
  assert.deepEqual(await nextOf(binned), before);
}));

test("a stop back before its trip: the trip's return still caps the stop's templates, and a stop's return its sub-stop's (review N4)", () => f.tx(async () => {
  const drained = async t => {
    let made = 0;
    while ((await ask(editor, t, (await nextOf(t)).next_index)).status === "created") made++;
    return made;
  };
  const age = (t, days) => f.raw("UPDATE bill_recurrences SET anchor_date = anchor_date - $2::int, next_due = next_due - $2::int WHERE id=$1", [t, days]);
  const restore = list => f.as(owner, "UPDATE grocery_lists SET deleted_at = NULL WHERE id=$1", [list]);
  const weekly = async list => {
    const t = (await create({ list_id: list, repeats: "weekly", anchor_date: await f.day(0), shares: [{ user_id: owner, weight: 1, parts: UNIT }] })).id;
    assert.equal(await drained(t), 1);
    return t;
  };
  const [stop, sub] = [await weekly(S1), await weekly(T1)];
  // The trip goes (its stops with it); the stops come back first; twenty weeks pass; then the trip.
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [R]);
  for (const list of [S1, T1]) await restore(list);
  for (const t of [stop, sub]) await age(t, 140);
  await restore(R);
  assert.deepEqual([await drained(stop), await drained(sub)], [4, 4]);
  // The stop goes (its sub-stop with it); the sub-stop comes back first; twenty weeks; then the stop.
  await f.admin("UPDATE grocery_lists SET deleted_at = now() WHERE id = $1", [S1]);
  await restore(T1);
  await age(sub, 140);
  await restore(S1);
  assert.equal(await drained(sub), 4);
}));
