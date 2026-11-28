import assert from "node:assert/strict";
import test from "node:test";
import { sampleDates, typicalDay, windows } from "../functions/weather/typical.ts";

test("sample dates are the same day in earlier years, past only, since August 2021", () => {
  assert.deepEqual(sampleDates("2026-12-02", "2026-11-07"), ["2025-12-02", "2024-12-02", "2023-12-02"]);
  // A target 14 months out: dates still to come are skipped, so the three most recent past years are used.
  assert.deepEqual(sampleDates("2028-01-10", "2026-11-07"), ["2026-01-10", "2025-01-10", "2024-01-10"]);
  assert.deepEqual(sampleDates("2027-12-25", "2026-11-07"), ["2025-12-25", "2024-12-25", "2023-12-25"]);
  assert.deepEqual(sampleDates("2027-06-01", "2026-11-07"), ["2026-06-01", "2025-06-01", "2024-06-01"]);
  // History starts on 1 August 2021: the earliest usable year depends on the date.
  assert.deepEqual(sampleDates("2024-09-01", "2026-11-07"), ["2023-09-01", "2022-09-01", "2021-09-01"]);
  assert.deepEqual(sampleDates("2022-07-31", "2026-11-07"), []);
  assert.deepEqual(sampleDates("2023-08-01", "2026-11-07"), ["2022-08-01", "2021-08-01"]);
  // 29 February becomes 28 February in a common year.
  assert.deepEqual(sampleDates("2028-02-29", "2026-11-07"), ["2026-02-28", "2025-02-28", "2024-02-29"]);
  assert.deepEqual(sampleDates("2029-03-01", "2026-11-07"), ["2026-03-01", "2025-03-01", "2024-03-01"]);
});

test("windows cut unique sample dates into runs of at most 10 consecutive days", () => {
  assert.deepEqual(windows([]), []);
  assert.deepEqual(windows(["2025-12-03", "2025-12-01", "2025-12-02", "2025-12-02"]), [{ first: "2025-12-01", last: "2025-12-03" }]);
  assert.deepEqual(windows(["2025-12-01", "2025-12-03"]), [{ first: "2025-12-01", last: "2025-12-01" }, { first: "2025-12-03", last: "2025-12-03" }]);
  const twelve = Array.from({ length: 12 }, (_, i) => `2025-12-${String(i + 1).padStart(2, "0")}`);
  assert.deepEqual(windows(twelve), [{ first: "2025-12-01", last: "2025-12-10" }, { first: "2025-12-11", last: "2025-12-12" }]);
  // A run crossing a month end stays one run.
  assert.deepEqual(windows(["2025-11-30", "2025-12-01"]), [{ first: "2025-11-30", last: "2025-12-01" }]);
});

test("typical days average the samples and need at least two", () => {
  const s = (date, hi, lo, mm, condition) => ({ date, hi, lo, mm, condition });
  assert.equal(typicalDay([]), null);
  assert.equal(typicalDay([s("2025-12-02", 10, 5, 0, "Clear")]), null);
  assert.deepEqual(
    typicalDay([s("2025-12-02", 15.0, 8.0, 0.0, "Clear"), s("2024-12-02", 16.0, 9.0, 2.5, "Rain"), s("2023-12-02", 16.7, 7.4, 0.99, "Rain")]),
    { condition: "Rain", highC: 15.9, lowC: 8.1, precipChance: 33, samples: 3 },
  );
  // The 1 mm threshold is inclusive; shares are 0, 33, 67 or 100 with three samples.
  assert.equal(typicalDay([s("2025-01-01", 1, 0, 1.0, "Rain"), s("2024-01-01", 1, 0, 1.0, "Rain"), s("2023-01-01", 1, 0, 0, "Clear")]).precipChance, 67);
  assert.equal(typicalDay([s("2025-01-01", 1, 0, 1, "Rain"), s("2024-01-01", 1, 0, 3, "Rain")]).precipChance, 100);
  assert.equal(typicalDay([s("2025-01-01", 1, 0, 0, "Clear"), s("2024-01-01", 1, 0, 0, "Clear")]).precipChance, 0);
  // A tie goes to the latest sample's condition, whatever the input order.
  const tie = [s("2023-12-02", 1, 0, 0, "Cloudy"), s("2025-12-02", 1, 0, 0, "Clear"), s("2024-12-02", 1, 0, 0, "Rain")];
  assert.equal(typicalDay(tie).condition, "Clear");
  assert.equal(typicalDay([s("2024-12-02", 1, 0, 0, "Rain"), s("2025-12-02", 1, 0, 0, "Clear")]).condition, "Clear");
});
