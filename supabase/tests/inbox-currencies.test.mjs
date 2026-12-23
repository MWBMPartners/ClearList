import assert from "node:assert/strict";
import test from "node:test";
import { NEWER, SHORT_FORMS, USED_IN, USUAL } from "../functions/_shared/inbox/currencies.ts";
import { amountsIn, amountAt, currencyIn, isoCurrency, plainDigits, signIn } from "../functions/_shared/inbox/printed.ts";

// Every short form of a currency, beside a number, before it and after it. A form is read as its currency when it has one; one
// that several share needs the country, a code or a name, and is left open without any.

const ISO = `AED AFN ALL AMD AOA ARS AUD AWG AZN BAM BBD BDT BHD BIF BMD BND BOB BRL BSD BTN BWP BYN BZD CAD CDF CHF CLP CNY COP CRC CUP CVE CZK DJF DKK DOP DZD EGP ERN ETB EUR
  FJD FKP GBP GEL GHS GIP GMD GNF GTQ GYD HKD HNL HTG HUF IDR ILS INR IQD IRR ISK JMD JOD JPY KES KGS KHR KMF KPW KRW KWD KYD KZT LAK LBP LKR LRD LSL LYD MAD MDL MGA MKD MMK MNT MOP MRU MUR MVR MWK MXN
  MYR MZN NAD NGN NIO NOK NPR NZD OMR PAB PEN PGK PHP PKR PLN PYG QAR RON RSD RUB RWF SAR SBD SCR SDG SEK SGD SHP SLE SOS SRD SSP STN SYP SZL THB TJS TMT TND TOP TRY TTD TWD TZS UAH UGX USD UYU UZS VED
  VES VND VUV WST XAF XCD XCG XOF XPF YER ZAR ZMW ZWG`.split(/\s+/);

/** The currency of 45.50 as `quote` prints it; `unit` is what the reply calls it. */
const read = (quote, { unit = "", country = null, locale = "en", more = "" } = {}) => {
  const setting = { text: plainDigits(`${quote}\n${more}`), country, locale }, code = isoCurrency(unit), [at] = amountsIn("45.50", quote);
  assert.ok(at, quote);
  return currencyIn(code, amountAt(at, quote, code).sign ?? (code ? null : signIn(unit, setting)), setting);
};
const sharers = (form) => Object.keys(SHORT_FORMS).filter((c) => SHORT_FORMS[c].some((f) => plainDigits(f).replace(/\.$/, "") === plainDigits(form).replace(/\.$/, "")));
const home = (code) => USED_IN[code]?.[0] ?? code.slice(0, 2);

test("every ISO 4217 code printed beside an amount is its currency", () => {
  for (const code of ISO) for (const quote of [`${code} 45.50`, `45.50 ${code}`]) assert.equal(read(quote, { unit: code }), code, quote);
  for (const code of NEWER) assert.ok(ISO.includes(code), code);
  for (const code of Object.keys(SHORT_FORMS)) assert.ok(ISO.includes(code) || code === "BGN", code);
  for (const no of ["", "XXX", "XAU", "ZZZ", "Rs", null]) assert.equal(isoCurrency(no), null);
});

for (const [code, forms] of Object.entries(SHORT_FORMS)) {
  test(`${code}: ${forms.join("  ")}`, () => {
    for (const form of forms) {
      for (const quote of [`${form} 45.50`, `Total ${form}45.50`, `45.50 ${form}`, `45,50${form} in all`]) {
        assert.equal(read(quote, { country: code === "EUR" ? null : home(code) }), code, quote);
        assert.equal(read(quote, { unit: code, more: `(${code})` }), code, quote);
      }
    }
  });
}

test("a form that several currencies share is left open until something settles it", () => {
  const open = ["Rs", "kr", "Sh", "Dh", "F CFA", "FCFA", "Br", "¥", "$", "元", "﷼", "ريال", "Bs", "B$"];
  for (const form of open) assert.equal(read(`${form} 45.50`), null, form);
  for (const form of open.slice(0, 7)) assert.ok(sharers(form).length > 1, form);
  // By the country the content shows, by a code in it, by its name when the reply says which, and by the phone's region.
  assert.deepEqual([read("Rs 45.50", { country: "LK" }), read("Rs. 45.50", { more: "Prices in INR" }), read("Rs 45.50", { unit: "PKR", more: "All fares in Pakistani rupees" }), read("Rs 45.50", { locale: "en-IN" })],
    ["LKR", "INR", "PKR", "INR"]);
  assert.deepEqual([read("45.50 Sh", { country: "KE" }), read("45.50 F CFA", { country: "SN" }), read("45.50 FCFA", { country: "CM" }), read("45.50 dh", { country: "MA" })], ["KES", "XOF", "XAF", "MAD"]);
  // The phone's region never speaks against the country the content shows.
  assert.equal(read("Rs 45.50", { unit: "INR", country: "NP", locale: "en-IN" }), null);
});

test("one the world reads one way is that, unless the content is from the other's country", () => {
  for (const [form, code] of Object.entries(USUAL)) assert.equal(read(`45.50 ${form}`), code);
  assert.deepEqual([read("45.50 lei", { country: "MD" }), read("45.50 руб", { country: "BY" }), read("£45.50"), read("£45.50", { country: "GI" }), read("£45.50", { unit: "GBP", country: "GI" })], ["MDL", "BYN", "GBP", "GIP", "GBP"]);
});

test("a lone letter settles nothing by itself, and a word or a unit is no currency", () => {
  for (const form of ["R", "P", "K", "Q", "L", "E", "T", "D"]) for (const quote of [`${form} 45.50`, `45.50 ${form}`]) assert.equal(read(quote), null, quote);
  assert.equal(read("R 45.50", { country: "ZA" }), "ZAR");
  for (const quote of ["45.50 km", "45.50 da", "45.50 ld", "45.50 ks", "din 45.50", "Le 45.50", "nu 45.50", "45.50 mt", "45.50 kd", "45.50 personnes", "Chairs 45.50", "45.50 shelves"]) assert.equal(read(quote), null, quote);
});

test("of a word and a sign either side, the one the reply's currency is written with counts", () => {
  assert.equal(read("Fr 45.50 €", { unit: "EUR" }), "EUR");
  assert.equal(read("Rs 45.50 £", { unit: "GBP" }), "GBP");
});

test("the head of a column says it for a number that stands alone", () => {
  assert.equal(read("Varnish 45.50", { unit: "Kč", more: "Cena v Kč" }), "CZK");
  assert.equal(read("Varnish 45.50", { unit: "Kč" }), null);
  assert.equal(read("Varnish 45.50", { unit: "Rs", more: "Price (Rs)" }), null);
});
