import assert from "node:assert/strict";
import test from "node:test";
import { balancesFixture, editor, editor2, id, L, other, owner, payer, pending, R, S1, stranger, T1, viewer, XL, XR } from "./balances-fixture.mjs";

// Payment handles (20261107170000, design §2.11, §5): three columns on
// clearlist_profiles, written by their owner's own-row PATCH, read by
// co-members only through clearlist_payment_links. Each test is a
// rolled-back transaction.

const f = await balancesFixture();
test.after(() => f.db.close());

const patch = (uid, target, set, params = []) => f.as(uid, `UPDATE clearlist_profiles SET ${set} WHERE id=$1 RETURNING pay_monzo, pay_paypal, pay_revolut`, [target, ...params]);
const links = async (uid, list) => (await f.as(uid, "SELECT clearlist_payment_links($1) AS r", [list]))[0].r;
const hidden = f.refusal("42501", "Not a member of this list");
const handles = { pay_monzo: "sam-smith", pay_paypal: "johnsmith", pay_revolut: "sam123" };
const setAll = async (uid, values = handles) => {
  for (const [column, value] of Object.entries(values)) await patch(uid, uid, `${column}=$2`, [value]);
};

test("users set and clear their own handles; the formats are checked", () => f.tx(async () => {
  // The design's normalise vectors that produce a handle, and each provider's limits.
  const valid = {
    pay_monzo: ["sam", "samsmith", "sam-smith", "ab", "a-b", "0-9", `a${"b".repeat(38)}c`],
    pay_paypal: ["johnsmith", "a", "9", "a".repeat(20)],
    pay_revolut: ["sam123", "abc", "a".repeat(32)],
  };
  // What normalising refuses ("sam smith", "s", "-sam", "john_smith", 21 characters, "sa", "sám"), and other shapes:
  // uppercase, a trailing hyphen, too long, dots and slashes, empty.
  const invalid = {
    pay_monzo: ["sam smith", "s", "-sam", "sam-", "Sam", "a".repeat(41), "sam.smith", "sam/10", "sam_smith", "", " sam", "sam\n", "sám"],
    pay_paypal: ["john_smith", "abcdefghijklmnopqrstu", "john-smith", "John", "", "john smith", "jöhn"],
    pay_revolut: ["sa", "sám", "a".repeat(33), "sam-123", "Sam123", "", "@sam123"],
  };
  for (const [column, values] of Object.entries(valid)) {
    for (const value of values) {
      assert.deepEqual((await patch(viewer, viewer, `${column}=$2`, [value]))[0][column], value, `${column} ${value}`);
    }
  }
  for (const [column, values] of Object.entries(invalid)) {
    for (const value of values) {
      await assert.rejects(patch(viewer, viewer, `${column}=$2`, [value]), f.refusal("23514", new RegExp(`clearlist_profiles_${column}_format`)), `${column} ${JSON.stringify(value)}`);
    }
  }
  // One provider per PATCH; clearing is an explicit null.
  await setAll(viewer);
  assert.deepEqual(await f.as(viewer, "SELECT pay_monzo, pay_paypal, pay_revolut FROM clearlist_profiles WHERE id=$1", [viewer]),
    [{ pay_monzo: "sam-smith", pay_paypal: "johnsmith", pay_revolut: "sam123" }]);
  assert.deepEqual(await patch(viewer, viewer, "pay_paypal=NULL"), [{ pay_monzo: "sam-smith", pay_paypal: null, pay_revolut: "sam123" }]);
  // The CHECKs hold whoever writes: the service role too.
  await assert.rejects(f.service("UPDATE clearlist_profiles SET pay_monzo='Bad Name' WHERE id=$1", [viewer]), f.refusal("23514"));
  // An account being deleted can't change its handles (the restrictive policy).
  assert.deepEqual(await patch(pending, pending, "pay_monzo='pat'"), []);
}));

test("nobody can set another user's handles", () => f.tx(async () => {
  await setAll(viewer);
  // A co-member, the list's owner, a stranger: the own-row policy matches nothing.
  for (const uid of [owner, editor, stranger]) {
    assert.deepEqual(await patch(uid, viewer, "pay_monzo='mallory', pay_paypal='mallory', pay_revolut='mallory'"), [], uid);
    assert.equal((await f.exec(uid, "UPDATE clearlist_profiles SET pay_monzo='mallory' WHERE id <> $1", [uid])).affectedRows, 0, uid);
  }
  // Anon reaches no row.
  assert.equal((await f.exec(null, "UPDATE clearlist_profiles SET pay_monzo='mallory'")).affectedRows, 0);
  // Nor can a profile be inserted for someone else.
  await assert.rejects(f.as(stranger, "INSERT INTO clearlist_profiles(id, pay_monzo) VALUES ($1, 'mallory')", [id(4000)]), f.refusal("42501"));
  assert.deepEqual(await f.admin("SELECT pay_monzo, pay_paypal, pay_revolut FROM clearlist_profiles WHERE id=$1", [viewer]),
    [{ pay_monzo: "sam-smith", pay_paypal: "johnsmith", pay_revolut: "sam123" }]);
}));

test("co-members read handles through the RPC only", () => f.tx(async () => {
  // Vera (viewer), Eddie (editor) and Olive (owner) set handles; Xavi too, on his own lists only. Paula sets none.
  await setAll(viewer);
  await patch(editor, editor, "pay_monzo='eddie'");
  await patch(owner, owner, "pay_revolut='olive'");
  await patch(other, other, "pay_paypal='xavi'");
  const dinner = [
    { user_id: owner, monzo: null, paypal: null, revolut: "olive" },
    { user_id: editor, monzo: "eddie", paypal: null, revolut: null },
    { user_id: viewer, monzo: "sam-smith", paypal: "johnsmith", revolut: "sam123" },
  ];
  // Everyone on the dinner list (any role) gets the members who set one, ordered by id; nobody else's.
  for (const uid of [owner, editor, payer, editor2, viewer]) assert.deepEqual(await links(uid, L), dinner, uid);
  // A trip: the root's owner and members, asked by the root, a stop or a sub-stop.
  for (const list of [R, S1, T1]) assert.deepEqual(await links(viewer, list), dinner, list);
  // The owner without a membership row of her own is still the list's owner.
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, owner]);
  assert.deepEqual(await links(editor, L), dinner);
  // Xavi's own lists return only him.
  for (const list of [XL, XR]) assert.deepEqual(await links(other, list), [{ user_id: other, monzo: null, paypal: "xavi", revolut: null }], list);
  // Through REST, profiles stay owner-only: nobody reads another's row, handles or not.
  for (const uid of [owner, editor, viewer, other]) {
    assert.deepEqual((await f.as(uid, "SELECT id, pay_monzo, pay_paypal, pay_revolut FROM clearlist_profiles")).map(r => r.id), [uid], uid);
    assert.deepEqual(await f.as(uid, "SELECT pay_monzo FROM clearlist_profiles WHERE id=$1", [viewer]), uid === viewer ? [{ pay_monzo: "sam-smith" }] : [], uid);
  }
  // Cleared handles drop someone from the answer.
  for (const column of ["pay_monzo", "pay_paypal", "pay_revolut"]) await patch(viewer, viewer, `${column}=NULL`);
  assert.deepEqual(await links(owner, L), dinner.filter(r => r.user_id !== viewer));
}));

test("strangers, missing lists, left members and anon are refused alike", () => f.tx(async () => {
  await setAll(viewer);
  // Sam is on nothing; Xavi isn't on Olive's lists; ids that aren't lists: the same 42501 and message.
  for (const [uid, list] of [[stranger, L], [stranger, R], [other, L], [other, T1], [owner, id(4999)], [stranger, id(4999)], [owner, null], [owner, XL]]) {
    await assert.rejects(links(uid, list), hidden, `${uid} ${list}`);
  }
  // Evan leaves the dinner list: he can't ask any more, and he's no longer returned to the others.
  await patch(editor2, editor2, "pay_monzo='evan'");
  assert.ok((await links(owner, L)).some(r => r.user_id === editor2));
  await f.admin("DELETE FROM list_shares WHERE list_id=$1 AND user_id=$2", [L, editor2]);
  await assert.rejects(links(editor2, L), hidden);
  assert.equal((await links(owner, L)).some(r => r.user_id === editor2), false);
  // A deleted list answers no one, its owner included.
  await f.as(owner, "UPDATE grocery_lists SET deleted_at=now() WHERE id=$1", [L]);
  await assert.rejects(links(owner, L), hidden);
  // Anon can't call it at all.
  await assert.rejects(links(null, R), f.refusal("42501", /permission denied for function/));
}));

test("pending deletions are neither returned nor served", () => f.tx(async () => {
  // Pat (editor of the dinner list and the trip) set a handle before asking to delete her account.
  await f.admin("UPDATE clearlist_profiles SET pay_monzo='pat' WHERE id=$1", [pending]);
  await setAll(viewer);
  for (const list of [L, R]) assert.equal((await links(owner, list)).some(r => r.user_id === pending), false, list);
  assert.deepEqual((await links(owner, L)).map(r => r.user_id), [viewer]);
  // She can't ask.
  for (const list of [L, R]) await assert.rejects(links(pending, list), hidden, list);
  // Once the deletion is cancelled (the ledger row gone), she's back.
  await f.admin("DELETE FROM clearlist_account_deletions WHERE user_id=$1", [pending]);
  assert.deepEqual((await links(owner, L)).map(r => r.user_id).sort(), [viewer, pending].sort());
}));

test("account deletion clears the handles and the profile goes with the Auth delete", () => f.tx(async () => {
  await f.admin("UPDATE clearlist_profiles SET pay_monzo='pat', pay_paypal='pat', pay_revolut='pat' WHERE id=$1", [pending]);
  // delete-account's release step (service role, pending deletion only) clears them; a retry is harmless.
  await assert.rejects(f.service("SELECT clearlist_release_bills($1)", [viewer]), f.refusal("42501", "No authorized pending deletion"));
  await f.service("SELECT clearlist_release_bills($1)", [pending]);
  assert.deepEqual(await f.admin("SELECT pay_monzo, pay_paypal, pay_revolut FROM clearlist_profiles WHERE id=$1", [pending]),
    [{ pay_monzo: null, pay_paypal: null, pay_revolut: null }]);
  await f.service("SELECT clearlist_release_bills($1)", [pending]);
  // The Auth delete takes the profile row, handles and all.
  await setAll(viewer);
  await f.admin("DELETE FROM auth.users WHERE id=$1", [viewer]);
  assert.deepEqual(await f.admin("SELECT id FROM clearlist_profiles WHERE id=$1", [viewer]), []);
  assert.deepEqual(await links(owner, L), []);
}));
