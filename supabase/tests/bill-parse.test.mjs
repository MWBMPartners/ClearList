import assert from "node:assert/strict";
import test from "node:test";
import { readFileSync } from "node:fs";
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

test("too many lines: 300 left after promotions and nameless lines are fine, 301 are too large to split", () => {
  const many = n => Array.from({ length: n }, (_, i) => line(`Item ${i}`, 1));
  assert.equal(parse({ lines: many(300) }).lines.length, 300);
  assert.equal(code(() => parse({ lines: many(301) })), "TOO_LARGE");
  // Counted once promotions (into the discount) and nameless lines are dropped: what the bill would hold.
  const promos = Array.from({ length: 11 }, () => line("promo", -0.1));
  const r = parse({ lines: [...many(300), ...promos, line("", 1), line(" \u200B ", 2)] });
  assert.deepEqual([r.lines.length, r.discountMinor], [300, 110]);
});

test("what the reply holds fits the bill tables: text in 200 code points, dates from 1970", () => {
  // bills_merchant_length counts code points: 200 graphemes of a letter and 30 combining marks would be 6,200.
  const heavy = "a" + "\u0301".repeat(30);
  const m = parse({ merchant: heavy.repeat(200), lines: [line("A", 1)] }).merchant;
  assert.equal(m, heavy.repeat(6));   // 186 code points, cut at a grapheme boundary
  assert.equal(parse({ merchant: "e\u0301".repeat(150), lines: [line("A", 1)] }).merchant, "e\u0301".repeat(100));
  assert.equal(parse({ merchant: "\u00E9".repeat(250), lines: [line("A", 1)] }).merchant, "\u00E9".repeat(200));
  // A first grapheme longer than 200 code points leaves no merchant; a cut ending in a space is trimmed.
  assert.equal(parse({ merchant: "a" + "\u0301".repeat(250), lines: [line("A", 1)] }).merchant, null);
  assert.equal(parse({ merchant: "m".repeat(199) + " Grill", lines: [line("m".repeat(199) + " b", 1)] }).merchant, "m".repeat(199));
  assert.equal(parse({ lines: [line("m".repeat(199) + " b", 1)] }).lines[0].name, "m".repeat(199));
  // bills_bill_date_range is 1970-01-01…9999-12-31.
  for (const date of ["1900-01-01", "0001-01-01", "1969-12-31", "0000-01-01"]) assert.equal(parse({ date, lines: [line("A", 1)] }).date, null, date);
  for (const date of ["1970-01-01", "2026-11-07", "9999-12-31"]) assert.equal(parse({ date, lines: [line("A", 1)] }).date, date, date);
});

test("included VAT is information only: it doesn't count toward the cap, and past the cap it's dropped", () => {
  // 9,000,000.00 of lines with 1,500,000.00 VAT inside them: 900,000,000 minor units in all.
  const r = parse({ lines: [line("Banquet", 9_000_000)], tax: 1_500_000, taxIncluded: true });
  assert.deepEqual([r.lines[0].totalMinor, r.taxMinor, r.taxIncludedMinor], [900_000_000, null, 150_000_000]);
  // Tax on top is part of the bill, so it still counts.
  assert.equal(code(() => parse({ lines: [line("Banquet", 9_000_000)], tax: 1_500_000, taxIncluded: false })), "TOO_LARGE");
  assert.equal(parse({ lines: [line("A", 1)], tax: 20_000_000, taxIncluded: true }).taxIncludedMinor, null);
  assert.equal(code(() => parse({ lines: [line("A", 1)], tax: 20_000_000, taxIncluded: false })), "TOO_LARGE");
});

test("a display-only amount past the cap is dropped, not fatal: unit prices, the subtotal, the printed total", () => {
  const r = parse({ lines: [line("Peroni", 5.5, 1, 20_000_000), line("Pasta", 12, 2, 1e21)], subtotal: 20_000_000, total: 1e21 });
  // The unit price falls back to total / quantity, as when none is printed.
  assert.deepEqual(r.lines.map(l => [l.totalMinor, l.unitPriceMinor]), [[550, 550], [1200, 600]]);
  assert.deepEqual([r.subtotalMinor, r.totalMinor], [null, null]);
  // What the maths uses still refuses the scan: a line, the service charge, a tip, a discount.
  assert.equal(code(() => one(20_000_000)), "TOO_LARGE");
  for (const key of ["serviceCharge", "tip", "discount"]) {
    assert.equal(code(() => parse({ [key]: 20_000_000, lines: [line("A", 1)] })), "TOO_LARGE", key);
  }
});

test("unpaired surrogates never reach the reply (Swift's JSONDecoder refuses them); pairs are kept", () => {
  const raw = JSON.stringify(bill({ merchant: "Dish\udfffoom \u{1F355}", lines: [line("Pero\ud800ni", 5.5), line("\ud83c", 1)] }));
  assert.match(raw, /\\udfff/);
  const r = parseBillJson(raw);
  assert.deepEqual([r.merchant, r.lines.map(l => l.name)], ["Dishoom \u{1F355}", ["Peroni"]]);
  assert.ok(r.merchant.isWellFormed() && r.lines.every(l => l.name.isWellFormed()));
  assert.doesNotMatch(JSON.stringify(r), /\\ud[89a-f]/i);
});

test("names keep ZWJ and ZWNJ inside words and emoji, and lose every invisible character", () => {
  const persian = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645";   // ZWNJ between the two parts
  const devanagari = "\u0915\u094D\u200D\u0937";                        // ZWJ after the virama
  const family = "\u{1F468}\u200D\u{1F469}\u200D\u{1F467}";
  const r = parse({ merchant: `${family} Family`, lines: [line(persian, 1), line(devanagari, 1)] });
  assert.deepEqual([r.merchant, ...r.lines.map(l => l.name)], [`${family} Family`, persian, devanagari]);
  // A joiner at either end, beside a space or alone joins nothing, and goes.
  assert.equal(parse({ lines: [line("\u200DPeroni\u200C \u200Dlager\u200D", 1)] }).lines[0].name, "Peroni lager");
  assert.equal(code(() => parse({ lines: [line("\u200D", 1), line("\u200C \u200D", 1)] })), "NO_LINES");
  // The soft hyphen, the Mongolian vowel separator, the invisible operators, tag characters, the interlinear
  // annotation characters, the Hangul fillers and the deprecated format controls, beside the controls, bidi
  // and zero-width characters already removed.
  const hidden = "\u00AD\u180E\u2061\u2062\u2063\u2064\u{E0041}\u{E0001}\u{E007F}\uFFF9\uFFFA\uFFFB\u3164\u115F\u1160\uFFA0\u206A\u206F" +
    "\u0000\u001F\u007F\u009F\u061C\u200B\u200E\u200F\u202A\u202E\u2060\u2066\u2069\uFEFF";
  for (const ch of hidden) assert.equal(parse({ merchant: `Dish${ch}oom`, lines: [line("A", 1)] }).merchant, "Dishoom", ch.codePointAt(0).toString(16));
  // An emoji tag sequence (the flag of England) is kept whole; a stray tag isn't.
  const england = "\u{1F3F4}\u{E0067}\u{E0062}\u{E0065}\u{E006E}\u{E0067}\u{E007F}";
  assert.equal(parse({ merchant: `The ${england} Arms`, lines: [line("A", 1)] }).merchant, `The ${england} Arms`);
  assert.equal(parse({ merchant: "The \u{1F3F4}\u{E0067}Arms", lines: [line("A", 1)] }).merchant, "The \u{1F3F4}Arms");
  // The cleaner's source writes every one of them as an escape.
  const source = readFileSync(new URL("../functions/_shared/notice-text.ts", import.meta.url), "utf8");
  assert.match(source, /^[\x00-\x7F]*$/);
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
