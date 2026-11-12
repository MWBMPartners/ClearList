import assert from "node:assert/strict";
import test from "node:test";
import { BillParseError, parseBillJson } from "../functions/parse-receipt/bill-validation.ts";
import { BILL_SCHEMA } from "../functions/parse-receipt/bill.ts";
import { bill, dishoom, discounted, line, mismatched, ramen, tipped } from "./bill-fixtures.mjs";

// §3.4 of docs/plans/designs/M7-bills.md: Claude's JSON to integer minor units.

const parse = (fields, hint) => parseBillJson(JSON.stringify(bill(fields)), hint);
const one = (price, currency = "GBP", extra = {}) => parse({ currency, lines: [line("Item", price)], ...extra });
const code = fn => { try { fn(); } catch (e) { return e instanceof BillParseError ? e.code : `other:${e.message}`; } return null; };

test("a UK restaurant bill with a service charge and VAT included", () => {
  assert.deepEqual(parseBillJson(JSON.stringify(dishoom)), {
    merchant: "Dishoom Covent Garden", date: "2026-11-07", currency: "GBP", currencyFromReceipt: true,
    lines: [
      { name: "Peroni", quantity: 3, unitPriceMinor: 550, totalMinor: 1650 },
      { name: "House Black Dal", quantity: 1, unitPriceMinor: 890, totalMinor: 890 },
      { name: "Chicken Ruby", quantity: 1, unitPriceMinor: 1350, totalMinor: 1350 },
      { name: "Pau Bhaji", quantity: 1, unitPriceMinor: 720, totalMinor: 720 },
      { name: "Okra Fries", quantity: 1, unitPriceMinor: 590, totalMinor: 590 },
      { name: "Masala Chai", quantity: 2, unitPriceMinor: 225, totalMinor: 450 },
    ],
    subtotalMinor: 5600, serviceMinor: 700, tipMinor: null, taxMinor: null, taxIncludedMinor: 933, discountMinor: null, totalMinor: 6300,
  });
});

test("a JPY receipt has no minor unit", () => {
  const r = parseBillJson(JSON.stringify(ramen));
  assert.deepEqual([r.currency, r.merchant], ["JPY", "一蘭 新宿中央東口店"]);
  assert.deepEqual(r.lines.map(l => [l.quantity, l.unitPriceMinor, l.totalMinor]), [[2, 1200, 2400], [1, 480, 480], [3, 600, 1800]]);
  assert.deepEqual([r.subtotalMinor, r.taxMinor, r.taxIncludedMinor, r.totalMinor], [4680, null, 425, 4680]);
});

test("a discount under a line and one on the whole bill both land in discountMinor", () => {
  const r = parseBillJson(JSON.stringify(discounted));
  assert.deepEqual(r.lines.map(l => l.name), ["Fish and Chips", "Pint of Lager", "Sticky Toffee Pudding"]);
  assert.equal(r.discountMinor, 700);   // 2.00 (negative line) + 5.00
  assert.equal(r.totalMinor, 1960);
});

test("a tip line and tax on top", () => {
  const r = parseBillJson(JSON.stringify(tipped));
  assert.deepEqual([r.currency, r.tipMinor, r.taxMinor, r.taxIncludedMinor, r.serviceMinor], ["USD", 500, 195, null, null]);
});

test("a total that doesn't match the lines is passed through, not corrected", () => {
  const r = parseBillJson(JSON.stringify(mismatched));
  assert.equal(r.lines.reduce((s, l) => s + l.totalMinor, 0), 2700);
  assert.deepEqual([r.subtotalMinor, r.totalMinor], [4000, 4400]);
});

test("§3.4 parse vectors", () => {
  assert.equal(one(16.5).lines[0].totalMinor, 1650);
  assert.equal(one(1500, "JPY").lines[0].totalMinor, 1500);
  assert.equal(one(12.3456, "KWD").lines[0].totalMinor, 12346);
  assert.equal(one(0.125).lines[0].totalMinor, 13);   // half up
  assert.deepEqual([parse({ lines: [line("A", 1)] }, "EUR").currency, parse({ lines: [line("A", 1)] }, "EUR").currencyFromReceipt], ["EUR", false]);
  assert.deepEqual([one(1, "XXX").currency, one(1, "XXX").currencyFromReceipt], ["GBP", false]);
  const promo = parse({ currency: "GBP", lines: [line("Peroni", 5.5), line("Peroni promo", -2)] });
  assert.deepEqual([promo.lines.length, promo.discountMinor], [1, 200]);
  const q = n => parse({ lines: [{ name: "A", quantity: n, unitPrice: null, totalPrice: 3 }] }).lines[0].quantity;
  assert.deepEqual([q(0), q(2.5), q(5000), q(-3), q(7)], [1, 1, 999, 1, 7]);
  const included = parse({ tax: 16.4, taxIncluded: true, lines: [line("A", 1)] });
  assert.deepEqual([included.taxMinor, included.taxIncludedMinor], [null, 1640]);
  assert.equal(parse({ date: "2026-02-30", lines: [line("A", 1)] }).date, null);
  assert.equal(parse({ date: "2026-02-28", lines: [line("A", 1)] }).date, "2026-02-28");
  assert.equal(parse({ lines: [line("é".repeat(250), 1)] }).lines[0].name.length, 200);
  assert.equal(code(() => parse({ lines: [line("", 3), line("   ", 4)] })), "NO_LINES");
  assert.equal(code(() => one(20_000_000)), "TOO_LARGE");
});

test("clamping: units, discount, extras and odd currencies", () => {
  // The unit price is derived only when the total divides evenly.
  const l = parse({ lines: [{ name: "A", quantity: 3, unitPrice: null, totalPrice: 10 }, { name: "B", quantity: 2, unitPrice: null, totalPrice: 10 },
    { name: "C", quantity: 2, unitPrice: -1, totalPrice: 10 }] }).lines;
  assert.deepEqual(l.map(x => x.unitPriceMinor), [null, 500, 500]);
  // A discount can't exceed the lines.
  assert.equal(parse({ discount: 99, lines: [line("A", 10)] }).discountMinor, 1000);
  assert.equal(parse({ discount: -3, lines: [line("A", 10)] }).discountMinor, 300);
  assert.equal(parse({ lines: [line("A", 10)] }).discountMinor, null);
  // Negative extras are null.
  const extras = parse({ serviceCharge: -1, tip: -2, tax: -3, subtotal: -4, total: -5, lines: [line("A", 10)] });
  assert.deepEqual([extras.serviceMinor, extras.tipMinor, extras.taxMinor, extras.subtotalMinor, extras.totalMinor], [null, null, null, null, null]);
  // Currency is trimmed and upper-cased; non-ISO, unknown and precious-metal codes fall back.
  assert.equal(parse({ currency: " eur ", lines: [line("A", 1)] }).currency, "EUR");
  for (const bad of ["pounds", "£", "GB", "ZZZ", "XAU", "", null, 5]) {
    assert.deepEqual([parse({ currency: bad, lines: [line("A", 1)] }, "USD").currency, parse({ currency: bad, lines: [line("A", 1)] }).currencyFromReceipt], ["USD", false], String(bad));
  }
  assert.equal(parse({ currency: "??", lines: [line("A", 1)] }, "xx").currency, "GBP");
  // Names lose controls and bidi marks, and whitespace collapses.
  const n = parse({ lines: [line("  ‮Peroni\u0007\n\t lager​ ", 1)], merchant: "  Dishoom\n\tKing's Cross " });
  assert.deepEqual([n.lines[0].name, n.merchant], ["Peroni lager", "Dishoom King's Cross"]);
  assert.equal(parse({ merchant: "   ", lines: [line("A", 1)] }).merchant, null);
});

test("huge, non-finite and malformed values are refused", () => {
  assert.equal(code(() => one(1e21)), "TOO_LARGE");
  assert.equal(code(() => one(10_000_000.01)), "TOO_LARGE");
  assert.equal(code(() => parse({ tip: 1e9, lines: [line("A", 1)] })), "TOO_LARGE");
  assert.equal(code(() => parse({ lines: [line("A", 600_000_000), line("B", 600_000_000)] })), "TOO_LARGE");
  assert.equal(code(() => parse({ lines: [line("A", 999_000_000)], serviceCharge: 5_000_000 })), "TOO_LARGE");
  assert.equal(one(10_000_000).lines[0].totalMinor, 1_000_000_000);
  for (const raw of ["not json", "[]", "null", '{"lines":"x"}', '{"merchant":"x"}', JSON.stringify(bill({ lines: [{ name: "A", quantity: 1, unitPrice: null, totalPrice: "9" }] })),
    JSON.stringify(bill({ lines: [{ name: "A", quantity: 1, unitPrice: null, totalPrice: null }] })), JSON.stringify(bill({ lines: ["x"] }))]) {
    assert.match(code(() => parseBillJson(raw)), /^other:/, raw);
  }
  assert.match(code(() => parseBillJson("x".repeat(100_001))), /^other:/);
});

test("too many lines: 300 are fine, 301 are an error", () => {
  const many = n => Array.from({ length: n }, (_, i) => line(`Item ${i}`, 1));
  assert.equal(parse({ lines: many(300) }).lines.length, 300);
  assert.match(code(() => parse({ lines: many(301) })), /^other:/);
});

test("fenced JSON is accepted", () => {
  assert.equal(parseBillJson("```json\n" + JSON.stringify(dishoom) + "\n```").lines.length, 6);
});

test("the bill schema is closed and uses only supported keywords", () => {
  const walk = node => {
    if (!node || typeof node !== "object") return;
    if (node.type === "object") {
      assert.equal(node.additionalProperties, false);
      assert.deepEqual([...node.required].sort(), Object.keys(node.properties).sort());
    }
    for (const key of ["minimum", "maximum", "multipleOf", "minLength", "maxLength", "minItems", "maxItems"]) assert.equal(key in node, false, key);
    Object.values(node).forEach(walk);
  };
  walk(BILL_SCHEMA);
  assert.deepEqual(Object.keys(BILL_SCHEMA.properties), ["merchant", "date", "currency", "lines", "subtotal", "serviceCharge", "tip", "tax", "taxIncluded", "discount", "total"]);
});
