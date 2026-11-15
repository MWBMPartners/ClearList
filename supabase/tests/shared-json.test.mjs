import assert from "node:assert/strict";
import test from "node:test";
import { base64Of, epochDay, modelJson } from "../functions/_shared/json.ts";

test("modelJson parses plain and fenced JSON, trimming around the fence", () => {
  assert.deepEqual(modelJson('{"a":1}', 100, "bad"), { a: 1 });
  assert.deepEqual(modelJson('  {"a":1}\n', 100, "bad"), { a: 1 });
  assert.deepEqual(modelJson('```json\n{"a":1}\n```', 100, "bad"), { a: 1 });
  assert.deepEqual(modelJson('```JSON {"a":1} ```', 100, "bad"), { a: 1 });
  assert.deepEqual(modelJson('```\n[1]\n```\n', 100, "bad"), [1]);
});

test("modelJson refuses a non-string or over-long reply with the caller's message, and bad JSON with a SyntaxError", () => {
  for (const raw of [undefined, null, 5, {}, []]) assert.throws(() => modelJson(raw, 100, "Invalid thing"), { message: "Invalid thing" });
  assert.deepEqual(modelJson('"' + "x".repeat(98) + '"', 100, "bad"), "x".repeat(98));   // exactly 100 characters
  assert.throws(() => modelJson('"' + "x".repeat(99) + '"', 100, "too long"), { message: "too long" });
  assert.throws(() => modelJson("", 100, "bad"), SyntaxError);
  assert.throws(() => modelJson("not json", 100, "bad"), SyntaxError);
  // The cap counts UTF-16 code units, as String.length does.
  assert.throws(() => modelJson('"' + "😀".repeat(50) + '"', 100, "units"), { message: "units" });
  assert.equal(modelJson('"héllo 🎉"', 100, "bad"), "héllo 🎉");
});

test("base64Of wants the magic prefix, a length multiple of 4 and up to two = at the end", () => {
  assert.equal(base64Of("/9j/AAAA", "/9j/"), true);
  assert.equal(base64Of("/9j/AAA=", "/9j/"), true);
  assert.equal(base64Of("/9j/AA==", "/9j/"), true);
  assert.equal(base64Of("/9j/AAA", "/9j/"), false);        // length 7
  assert.equal(base64Of("/9j/A===", "/9j/"), false);       // three =
  assert.equal(base64Of("/9j/A=AA", "/9j/"), false);       // = in the middle
  assert.equal(base64Of("AAAA/9j/", "/9j/"), false);       // wrong start
  assert.equal(base64Of("", "/9j/"), false);
  assert.equal(base64Of("/9j/AA\nA", "/9j/"), false);
  assert.equal(base64Of("/9j/é€AA", "/9j/"), false);       // unicode
  assert.equal(base64Of("JVBERi0xAA==", "JVBERi0"), true);
  assert.equal(base64Of("/9j/AAAA", "JVBERi0"), false);
});

test("epochDay is the day number of a real YYYY-MM-DD, else null; minYear rejects earlier years", () => {
  assert.equal(epochDay("1970-01-01"), 0);
  assert.equal(epochDay("1970-01-02"), 1);
  assert.equal(epochDay("2024-02-29"), 19782);
  for (const bad of ["2023-02-29", "2024-13-01", "2024-00-10", "2024-04-31", "2024-1-01", "2024-01-011", " 2024-01-01", "20240101", "٢٠٢٤-٠١-٠١", ""]) {
    assert.equal(epochDay(bad), null, bad);
  }
  for (const bad of [undefined, null, 20240101, {}, ["2024-01-01"]]) assert.equal(epochDay(bad), null);
  assert.equal(epochDay("1969-12-31", 1970), null);
  assert.equal(epochDay("1970-01-01", 1970), 0);
  assert.equal(epochDay("1999-12-31", 2000), null);
  assert.equal(epochDay("2100-12-31", 2000) !== null, true);
  assert.equal(epochDay("0001-01-01") !== null, true);
});
