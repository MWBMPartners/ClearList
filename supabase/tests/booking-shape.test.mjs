import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import { classifyBooking } from "../functions/_shared/inbox/shape.ts";

const { cases } = JSON.parse(readFileSync(new URL("../../ios/ClearlistTests/BookingShapeVectors.json", import.meta.url)));

// An expected object lists only the keys it checks (null: the key is absent); an array gives every element in order.
function holds(expected, actual, path) {
  if (expected === null) return assert.equal(actual ?? null, null, path);
  if (Array.isArray(expected)) {
    assert.equal(actual?.length, expected.length, `${path}: ${JSON.stringify(actual)}`);
    expected.forEach((value, i) => holds(value, actual[i], `${path}[${i}]`));
  } else if (typeof expected === "object") {
    assert.ok(actual, path);
    for (const [key, value] of Object.entries(expected)) holds(value, actual[key], `${path}.${key}`);
  } else {
    assert.equal(actual, expected, path);
  }
}

test("booking shape: the shared vectors", () => {
  assert.ok(cases.length >= 70);
  for (const { name, input, expected } of cases) holds(expected, classifyBooking(input), name);
});

test("booking shape: input of the wrong type is read as missing", () => {
  for (const input of [undefined, null, 7, "concert", [], {}, { type: 4, start: "2027-05-12", trips: "none" }]) {
    assert.equal(classifyBooking(input).reason, "noDate");
  }
  const result = classifyBooking({
    type: "concert", title: { a: 1 }, start: { date: "2027-05-12", time: 1930, zone: 1 }, place: "Rome",
    trips: [null, 3, { id: 9, start: "2027-05-10", end: "2027-05-14" }],
  });
  assert.equal(result.decision, "event");
  assert.deepEqual(result.problems, ["badStartTime", "badStartZone", "badTrip"]);
  assert.equal(result.calendar.title, undefined);
});
