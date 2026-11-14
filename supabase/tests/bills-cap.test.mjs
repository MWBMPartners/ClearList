import assert from "node:assert/strict";
import test from "node:test";
import { B, B2, BC, balancesFixture, editor, id, L, l2, other, owner, payer, pasta, pending, peroni, stranger, viewer } from "./balances-fixture.mjs";

// One bound for every amount (20261107170000, design §2.9): a bill's gross
// total, its live lines plus service, tip and tax, is at most 10^9 minor
// units. bills_limits and bill_lines_limits add it after M7's guards.

const f = await balancesFixture();
test.after(() => f.db.close());

const CAP = 1000000000;
const tooLarge = f.refusal("23514", "The bill is too large to split");
const line = (uid, lineID, bill, total) => f.as(uid, "INSERT INTO bill_lines(id,bill_id,name,total_minor) VALUES ($1,$2,'x',$3) RETURNING id", [lineID, bill, total]);
const extras = (uid, bill, set) => f.as(uid, `UPDATE bills SET ${set} WHERE id=$1 RETURNING id`, [bill]);

test("lines plus service, tip and tax can't pass 1,000,000,000", () => f.tx(async () => {
  // B2 has one live line, Chips (4.00). Each extra, alone, may take it to exactly the cap, and not a unit past it.
  for (const column of ["service_minor", "tip_minor", "tax_minor"]) {
    assert.deepEqual(await extras(editor, B2, `${column}=${CAP - 400}`), [{ id: B2 }], column);
    await assert.rejects(extras(editor, B2, `${column}=${CAP - 399}`), tooLarge, column);
    assert.deepEqual(await extras(editor, B2, `${column}=0`), [{ id: B2 }], column);
  }
  // Together: each is counted.
  assert.deepEqual(await extras(editor, B2, `service_minor=${CAP / 2}, tip_minor=${CAP / 4}, tax_minor=${CAP / 4 - 400}`), [{ id: B2 }]);
  for (const column of ["service_minor", "tip_minor", "tax_minor"]) {
    await assert.rejects(extras(editor, B2, `${column}=${column}+1`), tooLarge, column);
  }
  // At the cap: no line can be added, raised or restored.
  await assert.rejects(line(editor, id(800), B2, 1), tooLarge);
  await assert.rejects(f.as(editor, "UPDATE bill_lines SET total_minor=total_minor+1 WHERE id=$1", [l2]), tooLarge);
  assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET total_minor=0 WHERE id=$1 RETURNING id", [l2]), [{ id: l2 }]);
  assert.deepEqual(await line(editor, id(801), B2, 400), [{ id: id(801) }]);
  await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [id(801)]);
  assert.deepEqual(await f.as(editor, "UPDATE bill_lines SET total_minor=400 WHERE id=$1 RETURNING id", [l2]), [{ id: l2 }]);
  await assert.rejects(f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [id(801)]), tooLarge);
  // Discounts and the printed total aren't added: they can't raise anyone's share.
  assert.deepEqual(await extras(editor, B2, `discount_minor=${CAP}, receipt_total_minor=${CAP}`), [{ id: B2 }]);
  // A new bill with extras past it, whoever inserts it (the service role too).
  for (const uid of [editor, "service"]) {
    await assert.rejects(f.as(uid, "INSERT INTO bills(id,list_id,currency,service_minor,tip_minor) VALUES ($1,$2,'GBP',$3,$4)", [id(802), L, CAP / 2, CAP / 2 + 1]), tooLarge, uid);
    assert.equal((await f.as(uid, "INSERT INTO bills(id,list_id,currency,service_minor,tip_minor,tax_minor) VALUES ($1,$2,'GBP',$3,$4,0) RETURNING id",
      [id(803), L, CAP / 2, CAP / 2]))[0].id, id(803), uid);
    // Its first line can't then be more than nothing.
    await assert.rejects(line(uid, id(804), id(803), 1), tooLarge, uid);
    await f.admin("DELETE FROM bills WHERE id=$1", [id(803)]);
  }
  // The service role is held to it too, line by line.
  await assert.rejects(f.service("UPDATE bills SET tip_minor=$2 WHERE id=$1", [B, CAP]), tooLarge);
  // A deleted bill isn't checked until it's restored (only the service role restores one).
  await f.as(editor, "UPDATE bills SET deleted_at=now() WHERE id=$1", [B2]);
  await f.raw("UPDATE bills SET tip_minor=$2 WHERE id=$1", [B2, CAP]);
  await assert.rejects(f.service("UPDATE bills SET deleted_at=NULL WHERE id=$1", [B2]), tooLarge);
}));

test("deleted lines don't count", () => f.tx(async () => {
  // B: Peroni 16.50 + Pasta 12.00. Remove the Peroni: its 16.50 is free for a tip.
  await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [peroni]);
  assert.deepEqual(await extras(editor, B, `tip_minor=${CAP - 1200}`), [{ id: B }]);
  await assert.rejects(extras(editor, B, `tax_minor=1`), tooLarge);
  // Back on the bill, it would pass the cap: refused.
  await assert.rejects(f.as(editor, "UPDATE bill_lines SET deleted_at=NULL WHERE id=$1", [peroni]), tooLarge);
  // A deleted line's own total doesn't count against a new one either.
  await f.as(editor, "UPDATE bills SET tip_minor=0 WHERE id=$1", [B]);
  await f.as(editor, "UPDATE bill_lines SET deleted_at=now() WHERE id=$1", [pasta]);
  assert.deepEqual(await line(editor, id(810), B, CAP), [{ id: id(810) }]);
  await assert.rejects(extras(editor, B, "service_minor=1"), tooLarge);
}));

test("the cap runs after the guards: a stranger still gets 42501", () => f.tx(async () => {
  // Trigger order (BEFORE triggers fire by name): the M7 guard, then the cap.
  assert.deepEqual((await f.admin(`SELECT tgrelid::regclass::text AS t, array_agg(tgname::text ORDER BY tgname) AS names FROM pg_trigger
    WHERE tgrelid IN ('public.bills'::regclass, 'public.bill_lines'::regclass) AND NOT tgisinternal GROUP BY tgrelid ORDER BY 1`))
    .map(r => [r.t, r.names.slice(0, 2)]), [["bill_lines", ["bill_lines_guard", "bill_lines_limits"]], ["bills", ["bills_guard", "bills_limits"]]]);
  // Someone off the list learns nothing about a bill's total: "Not a member of this list", whatever the amount.
  for (const uid of [stranger, other, pending]) {
    for (const total of [1, CAP]) {
      await assert.rejects(line(uid, id(820), B, total), f.refusal("42501", "Not a member of this list"), `${uid} ${total}`);
    }
    assert.deepEqual(await extras(uid, B, `tip_minor=${CAP}`), [], uid);
  }
  // A member who doesn't manage the bill is refused as before, not told it's too large.
  for (const uid of [viewer]) {
    await assert.rejects(line(uid, id(821), B, CAP), f.refusal("42501", "Only the bill's managers change its lines"), uid);
    assert.deepEqual(await extras(uid, B, `tip_minor=${CAP}`), [], uid);
  }
  // A closed bill is frozen first: "Reopen the bill to change it", not "too large".
  await assert.rejects(extras(payer, BC, `tip_minor=${CAP}`), f.refusal("23514", "Reopen the bill to change it"));
  await assert.rejects(line(payer, id(822), BC, CAP), f.refusal("42501", "Reopen the bill to change it"));
  // A manager within the cap is unaffected.
  assert.deepEqual(await extras(owner, B, "tip_minor=300, service_minor=206, tax_minor=50"), [{ id: B }]);
}));
