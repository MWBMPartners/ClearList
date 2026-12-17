// Smart Inbox proactive checks (S2-05; supabase/functions/_shared/inbox/checks.ts, docs/universal-inbox/CONTRACT.md
// section 18). The TypeScript side runs the shared vectors; the Swift twin runs the same file in
// ios/ClearlistTests/InboxChecksTests.swift. Nothing here touches a database or the network.
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";
import {
  CHECK_NAMES, cityKey, durationLabel, foodWords, inputFromActions, merchantKey, moneyLabel, planKind, proactiveForOwner,
  runProactiveChecks, tripFromSharedRows,
} from "../functions/_shared/inbox/checks.ts";

const vectors = JSON.parse(await readFile(new URL("proactive-check-vectors.json", import.meta.url), "utf8"));

test("the iOS copy of the vectors is identical", async () => {
  const copy = await readFile(new URL("../../ios/ClearlistTests/ProactiveCheckVectors.json", import.meta.url), "utf8");
  assert.equal(copy, await readFile(new URL("proactive-check-vectors.json", import.meta.url), "utf8"));
});

test("the vectors cover every check, both severities, and the quiet cases", () => {
  const seen = new Set(vectors.cases.flatMap((c) => c.expected.map((f) => f.check)));
  for (const name of CHECK_NAMES) assert.ok(seen.has(name), `a vector for ${name}`);
  const severities = new Set(vectors.cases.flatMap((c) => c.expected.map((f) => f.severity)));
  assert.deepEqual([...severities].sort(), ["digest", "urgent"]);
  assert.ok(vectors.cases.filter((c) => c.expected.length === 0).length >= 10, "quiet cases are pinned too");
});

for (const c of vectors.cases) {
  test(`vector: ${c.name}`, () => assert.deepEqual(runProactiveChecks(c.input), c.expected));
}

test("helper vectors", () => {
  for (const v of vectors.helpers.plan_kind) assert.equal(planKind({ title: v.title, kind: v.kind ?? undefined }), v.expected, v.title);
  for (const v of vectors.helpers.money) assert.equal(moneyLabel(v.minor, v.currency), v.expected);
  for (const v of vectors.helpers.merchant_key) assert.equal(merchantKey(v.name), v.expected);
  for (const v of vectors.helpers.food_words) assert.deepEqual(foodWords(v.text), v.expected, v.text);
  for (const v of vectors.helpers.duration) assert.equal(durationLabel(v.minutes), v.expected);
});

test("the same input always gives the same findings, whatever order it arrives in", () => {
  for (const c of vectors.cases) {
    const flipped = structuredClone(c.input);
    flipped.trips?.reverse(); flipped.receipts?.reverse(); flipped.recipes?.reverse();
    for (const t of flipped.trips ?? []) t.plans.reverse();
    assert.deepEqual(runProactiveChecks(flipped), c.expected, c.name);
  }
});

test("every message is plain, short and house style: no pantry claim, no external commitment, no stray punctuation", () => {
  for (const f of vectors.cases.flatMap((c) => c.expected)) {
    assert.ok(f.message.length <= 420, `short: ${f.message}`);
    assert.ok(!/pantry|in stock|you have at home|we('ve| have) (booked|sent|paid)/i.test(f.message), f.message);
    assert.ok(!/cannot|could not|\.\.\.| {2}/.test(f.message), f.message);
    assert.ok(/[.!?]$/.test(f.message), f.message);
    assert.ok(!/\bClearlist\b/.test(f.message), "brand is ClearList");
    assert.ok(f.link.id.length > 0 && f.refs.includes(f.link.id), "a deep link target that is also a reference");
  }
});

test("a recipe finding never says a list proves possession", () => {
  const recipe = vectors.cases.filter((c) => c.name.startsWith("recipe:")).flatMap((c) => c.expected);
  assert.ok(recipe.length >= 3);
  for (const f of recipe) assert.match(f.message, /doesn't know what's in your cupboard/);
});

test("a hostile title or merchant can't break out of its sentence or grow the message", () => {
  const long = "x".repeat(500);
  const out = runProactiveChecks({
    today: "2026-03-10",
    trips: [{ id: "t", title: long, plans: [
      { id: "a", title: long, starts_at: "2026-03-11T10:00:00Z", ends_at: "2026-03-11T12:00:00Z" },
      { id: "b", title: "b", starts_at: "2026-03-11T11:00:00Z", ends_at: "2026-03-11T13:00:00Z" }] }],
  });
  assert.equal(out.length, 1);
  assert.ok(out[0].message.length < 200);
});

test("cityKey and malformed input", () => {
  assert.equal(cityKey("Hotel Lumiere, Lisbon"), "lisbon");
  assert.equal(cityKey(" , "), null);
  assert.equal(cityKey(undefined), null);
  const out = runProactiveChecks({ today: "2026-03-10", trips: [{ id: "t", title: "T", plans: [
    { id: "a", title: "A", starts_at: "garbage", ends_at: "2026-03-11T12:00:00Z" },
    { id: "b", title: "B", starts_at: "2026-03-11T25:00:00Z", ends_at: "2026-03-11T13:00:00Z" },
    { id: "c", title: "C", start_date: "2026-13-40" }] }],
  receipts: [{ id: "r", merchant: "X", date: "nope", currency: "GBP", total_minor: 1000 }] });
  assert.deepEqual(out, []);
});

// ------------------------------------------------------------------------------------------------ the server

const UUID = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;
const action = (id, kind, payload, extra = {}) => ({ id: UUID(id), import_id: UUID(id + 100), kind, state: "proposed", payload, ...extra });

test("the server builds its input from the owner's own import actions", () => {
  const rows = [
    action(1, "trip.add_plans", {
      new_ids: { trip: UUID(50), plans: [UUID(51), UUID(52)] }, new_trip: { title: "Lisbon", start_date: "2026-03-11", end_date: "2026-03-14" },
      plans: [{ kind: "event", title: "Tour", starts_at: "2026-03-11T10:00:00Z", ends_at: "2026-03-11T12:00:00Z" },
        { kind: "event", title: "Lunch", starts_at: "2026-03-11T11:00:00Z", ends_at: "2026-03-11T13:00:00Z" }],
    }),
    action(2, "receipt.create", { new_ids: { receipt: UUID(60), items: [] }, merchant: "Pret", purchased_on: "2026-03-09", currency: "GBP", total_minor: 845, items: [] }),
    action(3, "receipt.create", { new_ids: { receipt: UUID(61), items: [] }, merchant: "Pret", purchased_on: "2026-03-09", currency: "GBP", total_minor: 845, items: [] }),
    action(4, "receipt.create", { new_ids: { receipt: UUID(62), items: [] }, merchant: "Pret", purchased_on: "2026-03-09", currency: "GBP", total_minor: 845, items: [] }, { state: "dismissed" }),
    action(5, "list.add_link", { new_ids: { item: UUID(63) }, url: "https://example.com" }),
  ];
  const input = inputFromActions(rows, "2026-03-10");
  assert.equal(input.trips.length, 1);
  assert.equal(input.trips[0].id, UUID(50));
  assert.equal(input.trips[0].plans[1].id, UUID(52));
  assert.equal(input.receipts.length, 2, "a dismissed action is not read");
});

test("a later import into the same trip joins its plans, so an overlap across two imports is found", () => {
  const trip = UUID(50);
  const rows = [
    action(1, "trip.add_plans", { new_ids: { trip, plans: [UUID(51)] }, new_trip: { title: "Lisbon" }, plans: [{ kind: "event", title: "Tour", starts_at: "2026-03-11T10:00:00Z", ends_at: "2026-03-11T12:00:00Z" }] }),
    action(2, "trip.add_plans", { new_ids: { plans: [UUID(52)] }, plans: [{ kind: "event", title: "Lunch", starts_at: "2026-03-11T11:00:00Z", ends_at: "2026-03-11T13:00:00Z" }] }, { match: { reuse_trip_id: trip } }),
  ];
  const result = proactiveForOwner({ owner_id: UUID(9), today: "2026-03-10", actions: rows });
  assert.equal(result.owner_id, UUID(9));
  assert.equal(result.urgent.length, 1);
  assert.equal(result.urgent[0].check, "overlap");
  assert.deepEqual(result.digest, []);
});

test("shared trips are read from their rows, and a deleted plan is ignored", () => {
  const shared = {
    list: { id: UUID(70), name: "Family week" },
    plans: [
      { id: UUID(71), name: "Flight to Faro", start_at: "2026-03-11T09:00:00+00:00", end_at: "2026-03-11T12:00:00+00:00" },
      { id: UUID(72), name: "Hotel Algarve", day_date: "2026-03-11" },
      { id: UUID(73), name: "Gone", start_at: "2026-03-11T10:00:00+00:00", end_at: "2026-03-11T12:00:00+00:00", deleted_at: "2026-03-01T00:00:00Z" },
      { id: UUID(74), name: "Taxi", start_at: "2026-03-11T10:00:00+00:00", end_at: "2026-03-11T10:20:00+00:00" },
    ],
  };
  const trip = tripFromSharedRows(shared);
  assert.equal(trip.plans.length, 3);
  const result = proactiveForOwner({ owner_id: UUID(9), today: "2026-03-10", actions: [], shared_trips: [shared] });
  assert.equal(result.urgent.length, 1);
  assert.equal(result.urgent[0].link.id, UUID(70));
});

test("a trip the owner's imports and the shared rows both name is read once", () => {
  const trip = UUID(70);
  const rows = [action(1, "trip.add_plans", { new_ids: { trip, plans: [UUID(71)] }, new_trip: { title: "Shared" }, plans: [{ kind: "event", title: "Tour", starts_at: "2026-03-11T10:00:00Z", ends_at: "2026-03-11T12:00:00Z" }] })];
  const shared = { list: { id: trip, name: "Shared" }, plans: [{ id: UUID(72), name: "Lunch", start_at: "2026-03-11T11:00:00Z", end_at: "2026-03-11T13:00:00Z" }] };
  const result = proactiveForOwner({ owner_id: UUID(9), today: "2026-03-10", actions: rows, shared_trips: [shared] });
  assert.equal(result.urgent.length + result.digest.length, 0, "the import's trip wins; no second trip is invented");
});

test("the checks make no external commitment: findings are data only", () => {
  const out = runProactiveChecks(vectors.cases[0].input);
  for (const f of out) assert.deepEqual(Object.keys(f).sort(), ["check", "id", "link", "message", "refs", "severity"]);
});
