// The field-guard rule the devices follow (CONTRACT section 8): `applyGuarded` and `compensateGuarded` in
// _shared/inbox/reconcile.ts against the shared cases the iOS tests (InboxReconcileApplyTests) and, later, Android
// run on their own guard. The two copies of the file must stay identical.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import { applyGuarded, compensateGuarded } from "../functions/_shared/inbox/reconcile.ts";

const mine = await readFile(new URL("./inbox-reconcile-guard-cases.json", import.meta.url), "utf8");
const iosCopy = await readFile(new URL("../../ios/ClearlistTests/InboxReconcileGuardCases.json", import.meta.url), "utf8");
const cases = JSON.parse(mine);
const strip = (r) => Object.fromEntries(Object.entries(r).filter(([, v]) => v !== null && v !== undefined));

test("the iOS copy of the guard cases is identical", () => {
  assert.equal(iosCopy, mine);
});

for (const c of cases.apply) {
  test(`applyGuarded: ${c.name}`, () => {
    const out = applyGuarded(c.record, c.changes);
    assert.deepEqual({ record: strip(out.record), applied: out.applied, already: out.already, kept: out.kept }, c.expect);
  });
}

for (const c of cases.compensate) {
  test(`compensateGuarded: ${c.name}`, () => {
    const out = compensateGuarded(c.record, c.changes);
    assert.deepEqual({ record: strip(out.record), restored: out.restored, kept: out.kept }, c.expect);
  });
}
