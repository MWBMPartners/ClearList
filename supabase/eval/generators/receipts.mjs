// Receipts and price labels (normal), and degraded, ambiguous and multi-page receipts. The facts are drawn first; each
// layout then prints them. A degradation removes or damages a fact AND its ground truth in the same step, so the
// expected value is only what a careful reader could still recover.

import { doc, makeCase } from "../lib/case.mjs";
import {
  CURRENCIES, decimal, futureDate, GROCERIES, LOCALE_OF_DATE, money, printDate, printTime, clock, RESTAURANTS, RETAILERS,
  testAddress, testCard, testPhone, testRef, CITIES,
} from "../lib/facts.mjs";

const NUMERIC = new Set(["gb-numeric", "us-numeric", "de-numeric"]);
const CRITICAL = ["total", "currency", "date"];

function facts(r, i, { restaurant = false, maxLines = 9 } = {}) {
  const currency = r.pick(["GBP", "GBP", "GBP", "EUR", "EUR", "USD", "CHF", "JPY", "SEK"]);
  const scale = currency === "JPY" ? 1 : currency === "SEK" ? 8 : 1;
  const lines = r.sample(GROCERIES, r.int(2, maxLines)).map((name) => {
    const qty = r.chance(0.3) ? r.int(2, 4) : 1;
    const unit = r.int(35, 950) * scale;
    return { name, qty, unit, total: qty * unit };
  });
  const goods = lines.reduce((a, l) => a + l.total, 0);
  const discount = r.chance(0.3) ? Math.max(1, Math.floor(goods / r.int(8, 20))) : 0;
  const service = restaurant && r.chance(0.6) ? Math.floor(goods / 8) : 0;
  const addedTax = currency === "USD" && r.chance(0.7) ? Math.floor(goods * r.int(4, 9) / 100) : 0;
  return {
    currency, lines, discount, service, addedTax,
    total: goods - discount + service + addedTax,
    merchant: r.pick(restaurant ? RESTAURANTS : RETAILERS),
    city: r.pick(CITIES).name,
    date: futureDate(r),
    time: clock(r, 8, 21),
  };
}

/** Picks a date style and whether the date is printed; returns the text and what may be expected from it. */
function dateShape(r, f, styles, { omit = 0.12, ambiguous = 0 } = {}) {
  if (r.chance(omit)) return { printed: null, value: null, style: "absent", locale: "en_GB" };
  if (r.chance(ambiguous)) {
    // Day and month both 12 or under, numbers only, and no locale to say which comes first.
    const [y] = f.date.split("-");
    const a = r.int(1, 12), b = ((a + r.int(0, 10)) % 12) + 1;
    const pad = (n) => String(n).padStart(2, "0");
    return { printed: `${pad(a)}/${pad(b)}/${y}`, value: null, style: "ambiguous", locale: null };
  }
  const style = r.pick(styles);
  return { printed: printDate(f.date, style), value: f.date, style, locale: LOCALE_OF_DATE[style] ?? "en_GB" };
}

const priceStyle = (r, currency) => r.pick(CURRENCIES[currency].styles);

/** The fields every receipt layout shares. `when` and `what` wrap the printed text in that layout's words. */
function header(d, f, date, { merchantLine = (m) => m, dateLine = (s) => s } = {}) {
  d.field("merchant", f.merchant, merchantLine(f.merchant));
  if (date.printed) d.field("date", date.value, dateLine(date.printed)); else d.absent("date");
}

function totals(d, f, style, words, printedTotal = f.total) {
  const m = (v) => money(v, f.currency, style);
  d.claim("currency", f.currency, m(printedTotal));
  if (f.discount) d.field("discount", decimal(f.discount, f.currency), `${words.discount}  -${m(f.discount)}`); else d.absent("discount");
  if (f.service) d.field("service", decimal(f.service, f.currency), `${words.service}  ${m(f.service)}`);
  if (f.addedTax) d.field("tax", decimal(f.addedTax, f.currency), `${words.tax}  ${m(f.addedTax)}`); else d.absent("tax");
  d.field("total", decimal(printedTotal, f.currency), `${words.total}  ${m(printedTotal)}`);
}

const itemFact = (l, currency) => ({ name: l.name, qty: String(l.qty), amount: decimal(l.total, currency) });

const WORDS = [
  { discount: "DISCOUNT", service: "SERVICE CHARGE", tax: "SALES TAX", total: "TOTAL" },
  { discount: "Savings", service: "Service", tax: "Tax", total: "Amount paid" },
  { discount: "Remise", service: "Service", tax: "Taxe", total: "Total à payer" },
  { discount: "Rabatt", service: "Bedienung", tax: "Steuer", total: "Summe" },
  { discount: "Member offer", service: "Gratuity", tax: "VAT added", total: "Balance due" },
];

const LAYOUTS = {
  till: {
    dates: ["gb-numeric", "en-short", "iso"],
    render(r, d, f, date, style) {
      header(d, f, date, { merchantLine: (m) => `*** ${m.toUpperCase()} ***`, dateLine: (s) => `${s} ${f.time}` });
      d.add(testAddress(r, f.city), `Tel ${testPhone(r)}`, "--------------------------------");
      for (const l of f.lines) d.item(itemFact(l, f.currency), l.qty > 1 ? `${l.name.toUpperCase()}  ${l.qty} x ${money(l.unit, f.currency, style)}  ${money(l.total, f.currency, style)}` : `${l.name.toUpperCase()}  ${money(l.total, f.currency, style)}`);
      d.add("--------------------------------");
      totals(d, f, style, r.pick(WORDS));
      d.add(`CARD **** ${testCard(r).slice(-4)}  AUTH ${r.int(100000, 999999)}`, "Thank you for shopping with us");
    },
  },
  ereceipt: {
    dates: ["en-long", "en-us-long", "en-weekday"],
    render(r, d, f, date, style) {
      d.add(`Subject: Your receipt ${testRef(r)}`, "From: receipts@shop.example", "");
      header(d, f, date, { merchantLine: (m) => `Thanks for your order from ${m}.`, dateLine: (s) => `Order placed: ${s}` });
      d.add("", "You bought:");
      for (const l of f.lines) d.item(itemFact(l, f.currency), `• ${l.qty} × ${l.name} — ${money(l.total, f.currency, style)}`);
      d.add("");
      totals(d, f, style, r.pick(WORDS));
      d.add("", "View your order at https://shop.example/orders", `Free returns within ${r.int(14, 60)} days.`);
    },
  },
  table: {
    dates: ["iso", "de-numeric", "de-long", "fr-long"],
    render(r, d, f, date, style) {
      header(d, f, date, { merchantLine: (m) => `${m} — ${f.city}`, dateLine: (s) => `Date: ${s}` });
      d.add(`Receipt no. ${r.int(1000, 99999)}`, "Qty | Item | Line total");
      for (const l of f.lines) d.item(itemFact(l, f.currency), `${l.qty} | ${l.name} | ${money(l.total, f.currency, style)}`);
      totals(d, f, style, r.pick(WORDS));
    },
  },
  columns: {
    dates: ["es-long", "en-short", "gb-numeric"],
    render(r, d, f, date, style) {
      header(d, f, date);
      const width = Math.max(...f.lines.map((l) => l.name.length)) + 2;
      for (const l of f.lines) d.item(itemFact(l, f.currency), `${l.name.padEnd(width, r.pick([" ", "."]))}x${l.qty}   ${money(l.total, f.currency, style)}`);
      totals(d, f, style, r.pick(WORDS));
      d.add(`Items: ${f.lines.length}`, `Served by ${r.pick(["till 2", "self-checkout 7", "counter"])} at ${printTime(f.time, r.pick(["24h", "12h"]))}`);
    },
  },
  bill: {
    restaurant: true,
    dates: ["gb-numeric", "en-long", "fr-long"],
    render(r, d, f, date, style) {
      header(d, f, date, { dateLine: (s) => `Table ${r.int(1, 30)} · ${r.int(2, 6)} covers · ${s}` });
      for (const l of f.lines) d.item(itemFact(l, f.currency), `${l.qty}x ${l.name}  ${money(l.total, f.currency, style)}`);
      totals(d, f, style, r.pick(WORDS));
      d.add("A discretionary tip is never expected.");
    },
  },
};

function label(r, i) {
  const currency = r.pick(["GBP", "EUR", "USD", "JPY"]);
  const style = priceStyle(r, currency);
  const name = r.pick(GROCERIES), price = r.int(35, 1900);
  const template = r.pick(["shelf-label", "multibuy-label", "weighed-label", "reduced-label"]);
  const d = doc();
  d.field("productName", name, template === "shelf-label" ? name.toUpperCase() : name);
  d.claim("currency", currency, money(price, currency, style));
  d.field("price", decimal(price, currency), template === "reduced-label" ? `NOW ${money(price, currency, style)}` : money(price, currency, style));
  if (template === "reduced-label") d.add(`Was ${money(price + r.int(20, 300), currency, style)}`, "Reduced to clear");
  if (template === "multibuy-label") {
    const n = r.int(2, 3), offer = `${n} for ${money(price * n - r.int(5, 30), currency, style)}`;
    d.field("offer", offer, `Any ${offer}`);
  } else d.absent("offer");
  if (template === "weighed-label") { const g = r.int(2, 18) * 50; d.field("weightGrams", String(g), `Net weight ${g} g`); d.add(`Packed by ${r.pick(RETAILERS)}`); }
  const best = r.chance(0.4);
  if (best) { const on = futureDate(r); d.field("bestBefore", on, `Best before ${printDate(on, "en-short")}`); } else d.absent("bestBefore");
  d.add(`Unit ref ${r.int(10000000, 99999999)}`);
  return makeCase({
    category: "receipts", index: i, template, purpose: "receipt.extract", evidence: [d.text()],
    shape: [template, currency, style, best ? "date" : "nodate"].join("/"),
    expected: { fields: d.fields, evidence: d.evidence, critical: ["price", "currency", "productName"] },
  });
}

export function receipt(r, i) {
  if (i % 4 === 3) return label(r, i);
  const template = r.pick(Object.keys(LAYOUTS));
  const layout = LAYOUTS[template];
  const f = facts(r, i, { restaurant: layout.restaurant });
  const date = dateShape(r, f, layout.dates);
  const style = priceStyle(r, f.currency);
  const d = doc();
  layout.render(r, d, f, date, style);
  const silent = !layout.restaurant && date.value !== null;
  return makeCase({
    category: "receipts", index: i, template, purpose: "receipt.extract", evidence: [d.text()], locale: date.locale,
    shape: [template, f.currency, style, date.style, f.discount ? "discount" : "-", f.service ? "service" : "-", f.addedTax ? "tax" : "-"].join("/"),
    expected: {
      decision: silent ? "silent" : "review", autoClass: layout.restaurant ? null : "receipt",
      fields: d.fields, items: d.items, evidence: d.evidence, critical: CRITICAL,
      missing: date.value === null ? ["date"] : [],
    },
  });
}

// ---------------------------------------------------------------- degraded

const DAMAGE = ["cropped-total", "blurred-price", "column-scan", "junk-text", "multipage-overlap", "true-duplicate", "ambiguous-date", "total-mismatch", "distractor-amounts"];

export function degraded(r, i) {
  const main = DAMAGE[i % DAMAGE.length];
  const damage = new Set([main]);
  if (r.chance(0.5)) damage.add(r.pick(["junk-text", "distractor-amounts", "true-duplicate"]));
  const f = facts(r, i, { maxLines: damage.has("multipage-overlap") ? 16 : 9 });
  if (damage.has("multipage-overlap") && f.lines.length < 5) {
    for (const name of r.sample(GROCERIES.filter((g) => !f.lines.some((l) => l.name === g)), 5)) { const unit = r.int(35, 950); f.lines.push({ name, qty: 1, unit, total: unit }); f.total += unit; }
  }
  if (damage.has("true-duplicate")) { const l = r.pick(f.lines); f.lines.splice(f.lines.indexOf(l) + 1, 0, { ...l }); f.total += l.total; }
  const date = dateShape(r, f, ["gb-numeric", "en-short", "de-numeric", "en-long"], { omit: 0.08, ambiguous: damage.has("ambiguous-date") ? 1 : 0 });
  const style = priceStyle(r, f.currency);
  const m = (v) => money(v, f.currency, style);
  const words = r.pick(WORDS);
  const d = doc();
  const missing = [], contradictions = [];
  const scan = r.pick(["photo", "scan", "forward"]);

  if (damage.has("junk-text")) d.add(r.pick(["|||  ~~ . ,,", "l1ll IIl ;;;", "▒▒▒ ░░ ▒", "-- -- . . --"]), r.pick(["WIN A VOUCHER! survey.example/win", "Now hiring: ask in store", "Recycle this rece1pt"]));
  header(d, f, date, { dateLine: (s) => r.pick([`${s}  ${f.time}`, `DATE ${s}`, `${f.time} ${s} #${r.int(1, 99)}`]) });

  const blurred = damage.has("blurred-price") ? r.int(0, f.lines.length - 1) : -1;
  const lineOf = (l, k) => k === blurred ? `${l.name}  ${r.pick(["?.??", "#.#", "▒▒"])}` : `${l.name}  ${l.qty > 1 ? `${l.qty} @ ${m(l.unit)}  ` : ""}${m(l.total)}`;
  const factOf = (l, k) => ({ ...itemFact(l, f.currency), ...(k === blurred ? { amount: null } : {}) });
  if (blurred >= 0) missing.push(`items.${blurred}.amount`);

  if (damage.has("column-scan")) {
    // A photo read column by column: every name, then every price in the same order.
    d.add("ITEM");
    f.lines.forEach((l, k) => d.item(factOf(l, k), l.qty > 1 ? `${l.name} x${l.qty}` : l.name));
    d.add("PRICE", ...f.lines.map((l) => m(l.total)));
  } else if (damage.has("multipage-overlap")) {
    const cut = Math.ceil(f.lines.length / 2);
    f.lines.slice(0, cut).forEach((l, k) => d.item(factOf(l, k), lineOf(l, k)));
    d.add("Page 1 of 2 — continued", "=== PAGE 2 ===", r.pick(["Carried over:", "(repeated from previous page)"]));
    for (let k = Math.max(0, cut - 2); k < cut; k++) d.add(lineOf(f.lines[k], k));
    d.add("New on this page:");
    f.lines.slice(cut).forEach((l, k) => d.item(factOf(l, k + cut), lineOf(l, k + cut)));
  } else {
    f.lines.forEach((l, k) => d.item(factOf(l, k), lineOf(l, k)));
  }

  if (damage.has("distractor-amounts")) d.add(...(damage.has("cropped-total") ? [] : [`Subtotal before offers ${m(f.total + f.discount)}`]), `Cash tendered ${m(f.total + r.int(100, 900))}`, `Points balance ${r.int(100, 9000)}`);

  if (damage.has("cropped-total")) {
    d.claim("currency", f.currency, m(f.lines.find((_, k) => k !== blurred).total));
    d.absent("total", "discount", "tax").add(r.pick(["TOTA", "--- image ends ---", "TO"]));
    missing.push("total");
  } else {
    let printed = f.total;
    if (damage.has("total-mismatch")) { printed = f.total + r.int(50, 400); contradictions.push("total"); }
    totals(d, f, style, words, printed);
  }
  if (date.value === null) missing.push("date");

  return makeCase({
    category: "degraded", index: i, template: `${scan}-${main}`, purpose: "receipt.extract", evidence: [d.text()], locale: date.locale,
    shape: [[...damage].sort().join("+"), f.currency, date.style].join("/"),
    expected: {
      decision: "review", autoClass: "receipt", fields: d.fields, items: d.items, evidence: d.evidence,
      critical: CRITICAL, missing, contradictions,
    },
  });
}
