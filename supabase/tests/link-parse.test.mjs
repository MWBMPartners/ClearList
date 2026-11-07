import assert from "node:assert/strict";
import test from "node:test";
import { minorUnits, parsePreview } from "../functions/link-preview/parse.ts";
import { ld, ogPage, page, productLd, URL_ } from "./link-fixtures.mjs";

const meta = (key, content, attr = "property") => `<meta ${attr}="${key}" content="${content}">`;

test("og over twitter over JSON-LD over <title>", () => {
  const full = (omit = []) => page([
    ["og:title", meta("og:title", "OG")], ["twitter:title", meta("twitter:title", "TW", "name")],
    ["ld", ld({ "@type": "Product", name: "LD" })], ["title", "<title>TT</title>"],
  ].filter(([k]) => !omit.includes(k)).map(([, v]) => v).join(""));
  assert.equal(parsePreview(full(), URL_).title, "OG");
  assert.equal(parsePreview(full(["og:title"]), URL_).title, "TW");
  assert.equal(parsePreview(full(["og:title", "twitter:title"]), URL_).title, "LD");
  assert.equal(parsePreview(full(["og:title", "twitter:title", "ld"]), URL_).title, "TT");
  assert.equal(parsePreview(page(meta("og:title", "  "), "") , URL_).title, undefined);
});

test("image precedence and relative resolution; only https images", () => {
  const p = parsePreview(page(meta("og:image", "http://cdn.example.com/x.jpg") + meta("twitter:image", "/t.jpg", "name")), URL_);
  assert.equal(p.imageURL, "https://shop.example.com/t.jpg");
  assert.equal(parsePreview(page(meta("og:image", "http://cdn.example.com/x.jpg")), URL_).imageURL, undefined);
  assert.equal(parsePreview(ogPage, URL_).imageURL, "https://shop.example.com/img/pan.jpg");
  const order = parsePreview(page(meta("og:image", "//cdn.example.com/plain.jpg") + meta("og:image:secure_url", "https://cdn.example.com/secure.jpg")), URL_);
  assert.equal(order.imageURL, "https://cdn.example.com/secure.jpg");
  // JSON-LD image forms
  assert.equal(parsePreview(page(ld(productLd)), URL_).imageURL, "https://cdn.example.com/a.jpg");
  assert.equal(parsePreview(page(ld({ "@type": "Product", name: "n", image: { "@type": "ImageObject", url: "https://i.example.com/o.png" } })), URL_).imageURL,
    "https://i.example.com/o.png");
  assert.equal(parsePreview(page(ld({ "@type": "Product", name: "n", image: { contentUrl: "/c.png" } })), URL_).imageURL, "https://shop.example.com/c.png");
});

test("JSON-LD: @graph, mainEntity, arrays, @type forms, comment and CDATA wrappers", () => {
  const graph = parsePreview(page(ld({ "@graph": [{ "@type": "WebSite", name: "Site" }, { "@type": ["Thing", "Product"], name: "Graph item",
    offers: { "@type": "Offer", price: 5, priceCurrency: "EUR" } }] })), URL_);
  assert.equal(graph.title, "Graph item");
  assert.deepEqual(graph.price, { amountMinor: 500, currency: "EUR" });
  const main = parsePreview(page(ld({ "@type": "WebPage", mainEntity: [{ "@type": "http://schema.org/Product", name: "Main" }] })), URL_);
  assert.equal(main.title, "Main");
  const top = parsePreview(page(ld([{ "@type": "BreadcrumbList" }, { "@type": "schema:Product", name: "From array" }])), URL_);
  assert.equal(top.title, "From array");
  const wrapped = parsePreview(`<html><head></head><body><script type="Application/LD+JSON"><!--\n{"@type":"Product","name":"Wrapped"}\n--></script>
    <script type="application/ld+json"><![CDATA[{"@type":"Product","name":"Second"}]]></script></body></html>`, URL_);
  assert.equal(wrapped.title, "Wrapped");
});

test("JSON-LD offers: array, AggregateOffer.lowPrice, priceSpecification, top-level Offer", () => {
  const price = offers => parsePreview(page(ld({ "@type": "Product", name: "n", offers })), URL_).price;
  assert.deepEqual(price([{ "@type": "Offer" }, { "@type": "Offer", price: "10.50", priceCurrency: "GBP" }, { price: "99", priceCurrency: "GBP" }]),
    { amountMinor: 1050, currency: "GBP" });
  assert.deepEqual(price({ "@type": "AggregateOffer", lowPrice: "7.25", highPrice: "30", priceCurrency: "USD" }), { amountMinor: 725, currency: "USD" });
  assert.deepEqual(price({ "@type": "AggregateOffer", price: "8", priceCurrency: "USD" }), { amountMinor: 800, currency: "USD" });
  assert.deepEqual(price({ "@type": "Offer", priceSpecification: { "@type": "PriceSpecification", price: 1500, priceCurrency: "JPY" } }),
    { amountMinor: 1500, currency: "JPY" });
  assert.deepEqual(price({ "@type": "Offer", priceCurrency: "EUR", priceSpecification: [{ price: "1.299,00" }] }), { amountMinor: 129900, currency: "EUR" });
  const topLevel = parsePreview(page(ld({ "@type": "Offer", price: "3.00", priceCurrency: "GBP" })), URL_);
  assert.deepEqual(topLevel.price, { amountMinor: 300, currency: "GBP" });
  // Product offers win over a top-level Offer and over og price tags.
  const both = parsePreview(page(ld([{ "@type": "Offer", price: "1", priceCurrency: "GBP" }, productLd]) + meta("og:price:amount", "2") + meta("og:price:currency", "GBP")), URL_);
  assert.deepEqual(both.price, { amountMinor: 1999, currency: "USD" });
});

test("og, product and microdata price tags", () => {
  assert.deepEqual(parsePreview(ogPage, URL_).price, { amountMinor: 23900, currency: "GBP" });
  assert.deepEqual(parsePreview(page(meta("product:price:amount", "4.5") + meta("product:price:currency", "EUR")), URL_).price,
    { amountMinor: 450, currency: "EUR" });
  assert.deepEqual(parsePreview(page(meta("price", "12.99", "itemprop") + meta("priceCurrency", "GBP", "itemprop")), URL_).price,
    { amountMinor: 1299, currency: "GBP" });
  // og wins over product:, product: over microdata.
  const ordered = parsePreview(page(meta("product:price:amount", "1") + meta("product:price:currency", "GBP") +
    meta("og:price:amount", "2") + meta("og:price:currency", "GBP")), URL_);
  assert.equal(ordered.price.amountMinor, 200);
});

test("entities are decoded and whitespace collapsed", () => {
  const p = parsePreview(ogPage, URL_);
  assert.equal(p.title, "Le Creuset \"Signature\" Casserole – 24cm £A");
  const t = parsePreview(page("<title>\n  Tea &amp; Coffee&nbsp;Set &unknown; &#x1F600; &#0; &#xD800;\n </title>"), URL_);
  assert.equal(t.title, "Tea & Coffee Set &unknown; \u{1F600} &#0; &#xD800;");
  assert.equal(parsePreview(page(`<meta property='og:title' content=Unquoted&amp;Value>`), URL_).title, "Unquoted&Value");
});

test("the site-name suffix is stripped, and long titles are cut at a grapheme", () => {
  const strip = (title, site) => parsePreview(page(meta("og:title", title) + meta("og:site_name", site)), URL_).title;
  for (const sep of [" | ", " - ", " – ", " — ", " · ", " :: "]) assert.equal(strip(`Great Pan${sep}ACME`, "acme"), "Great Pan");
  assert.equal(strip("ACME", "ACME"), "ACME");
  assert.equal(strip("Pan from ACME", "ACME"), "Pan from ACME");
  const family = "\u{1F468}‍\u{1F469}‍\u{1F467}";
  const long = parsePreview(page(meta("og:title", "a".repeat(199) + family)), URL_).title;
  assert.equal(long, "a".repeat(199));
  assert.equal(Array.from(parsePreview(page(meta("og:title", "b".repeat(300))), URL_).title).length, 200);
});

test("minor units: exponents, formats, and refused values", () => {
  const m = (v, c) => minorUnits(v, c);
  assert.deepEqual(m("£12.99", "GBP"), { amountMinor: 1299, currency: "GBP" });
  assert.deepEqual(m("1.299,00", "EUR"), { amountMinor: 129900, currency: "EUR" });
  assert.deepEqual(m(1500, "JPY"), { amountMinor: 1500, currency: "JPY" });
  assert.deepEqual(m("1,500", "JPY"), { amountMinor: 1500, currency: "JPY" });
  assert.deepEqual(m("12.3456", "KWD"), { amountMinor: 12346, currency: "KWD" });
  assert.deepEqual(m("1.500", "BHD"), { amountMinor: 1500, currency: "BHD" });
  assert.deepEqual(m(2.5, "bhd"), { amountMinor: 2500, currency: "BHD" });
  assert.deepEqual(m("12,5", "EUR"), { amountMinor: 1250, currency: "EUR" });
  assert.deepEqual(m("1,234.56", "USD"), { amountMinor: 123456, currency: "USD" });
  assert.deepEqual(m("1.234.567", "EUR"), { amountMinor: 123456700, currency: "EUR" });
  assert.deepEqual(m("1 299,50 ", "EUR"), { amountMinor: 129950, currency: "EUR" });
  assert.deepEqual(m("0.995", "GBP"), { amountMinor: 100, currency: "GBP" });
  assert.deepEqual(m("10.4", "JPY"), { amountMinor: 10, currency: "JPY" });
  assert.deepEqual(m("10.5", "JPY"), { amountMinor: 11, currency: "JPY" });
  assert.equal(m("1", "CLF"), null); // not in Intl.supportedValuesOf("currency")
  assert.deepEqual(m("99999999.99", "GBP"), { amountMinor: 9999999999, currency: "GBP" });
  // Refused
  assert.equal(m("0", "GBP"), null);
  assert.equal(m(0, "GBP"), null);
  assert.equal(m("0.004", "GBP"), null);
  assert.equal(m("From £10 to £20", "GBP"), null);
  assert.equal(m("100000000.00", "GBP"), null);
  assert.equal(m(1e21, "GBP"), null);
  assert.equal(m(1e-7, "GBP"), null);
  assert.equal(m(-3, "GBP"), null);
  assert.equal(m(NaN, "GBP"), null);
  assert.equal(m("12.99", "ZZZ"), null);
  assert.equal(m("12.99", "XXX"), null);
  assert.equal(m("12.99", "XAU"), null);
  assert.equal(m("12.99", "pounds"), null);
  assert.equal(m("12.99", undefined), null);
  assert.equal(m("1,2,3", "GBP"), null);
  assert.equal(m(null, "GBP"), null);
  assert.equal(m({}, "GBP"), null);
});

test("icon candidates: order, sizes, SVG skipped, apple-touch, favicon.ico", () => {
  const icons = html => parsePreview(page(html), URL_).iconCandidates;
  assert.deepEqual(icons(""), ["https://shop.example.com/favicon.ico"]);
  assert.deepEqual(icons(`<link rel="shortcut icon" href="/a.ico"><link rel="apple-touch-icon" href="/touch.png">`),
    ["https://shop.example.com/a.ico", "https://shop.example.com/touch.png", "https://shop.example.com/favicon.ico"]);
  assert.deepEqual(icons(`<link rel="icon" href="/16.png" sizes="16x16"><link rel="icon" href="/64.png" sizes="64x64"><link rel="icon" href="/256.png" sizes="256x256">`)[0],
    "https://shop.example.com/64.png");
  assert.equal(icons(`<link rel="icon" href="/first.png"><link rel="icon" href="/second.png" sizes="any">`)[0], "https://shop.example.com/first.png");
  assert.deepEqual(icons(`<link rel="icon" type="image/svg+xml" href="/i.svg"><link rel="icon" href="/x.svg?v=2"><link rel="icon" href="/ok.png">`)[0],
    "https://shop.example.com/ok.png");
  assert.deepEqual(icons(`<link rel="icon" type="image/svg+xml" href="/i.svg">`), ["https://shop.example.com/favicon.ico"]);
  assert.deepEqual(icons(`<link rel="apple-touch-icon-precomposed" href="/p.png"><link rel="icon" href="http://insecure.example/i.png">`),
    ["https://shop.example.com/p.png", "https://shop.example.com/favicon.ico"]);
  assert.deepEqual(icons(`<link rel="icon" href="/favicon.ico">`), ["https://shop.example.com/favicon.ico"]);
});

test("tags are scanned in <head> only, JSON-LD anywhere", () => {
  const html = `<html><head><title>Head</title></head><body><meta property="og:title" content="Body"><title>Body title</title>${ld({ "@type": "Product", name: "LD" })}</body></html>`;
  assert.equal(parsePreview(html, URL_).title, "LD");
  const noHead = `<html><title>Only title</title>`;
  assert.equal(parsePreview(noHead, URL_).title, "Only title");
});

test("a page with nothing on it", () => {
  assert.deepEqual(parsePreview(page(""), URL_), { iconCandidates: ["https://shop.example.com/favicon.ico"] });
  assert.deepEqual(parsePreview("", URL_).title, undefined);
  assert.equal(parsePreview(page('<script type="application/ld+json">{not json</script>'), URL_).title, undefined);
});

// Hostile pages: every case must finish fast (the 8 s deadline can't interrupt synchronous parsing).
test("pathological pages parse in linear time", () => {
  const big = n => "x".repeat(n);
  const cases = {
    "unclosed <script x640K": "<html><head></head>" + "<script".repeat(91_000),
    "unclosed <meta x640K": "<html><head>" + "<meta".repeat(131_000),
    "unclosed <title> x640K": "<html><head>" + "<title>".repeat(91_000),
    "unclosed <link x640K": "<html><head>" + "<link".repeat(131_000),
    "one 640K attribute name": "<html><head><meta " + "a".repeat(640_000) + ">",
    "many open quotes, late </head>": "<html><head>" + '<meta a="'.repeat(70_000) + "</head>",
    "closed-less metas with one far >": "<html><head>" + "<meta a=1 ".repeat(60_000) + ">",
    "script openers, one far close": "<html><head></head>" + "<script type=x>".repeat(40_000) + "</script>",
    "300K JSON-LD script": '<html><head></head><script type="application/ld+json">' + big(300_000) + "</script>",
    "nested arrays": "<html><head></head>" + `<script type="application/ld+json">${"[".repeat(200_000)}</script>`,
    "entities": "<html><head><title>" + "&a".repeat(100_000) + "</title>",
    "title with a late close": "<html><head><title>" + big(600_000) + "</title></head>",
  };
  for (const [name, html] of Object.entries(cases)) {
    const t = performance.now();
    parsePreview(html, URL_);
    const ms = performance.now() - t;
    assert.ok(ms < 1000, `${name}: ${ms.toFixed(0)} ms`);
  }
  const t = performance.now();
  assert.equal(minorUnits("1" + "a".repeat(80_000) + "1", "USD"), null);
  assert.ok(performance.now() - t < 1000, "price string");
  assert.equal(minorUnits("1".repeat(65), "USD"), null, "price strings over 64 characters are not prices");
  assert.deepEqual(minorUnits("  19.99  ", "USD"), { amountMinor: 1999, currency: "USD" });
});

test("scan bounds: nothing past 512 KiB is read; a JSON-LD script over 256 KiB is skipped", () => {
  const product = { "@type": "Product", name: "Late", offers: { price: "5.00", priceCurrency: "USD" } };
  const late = "<html><head></head>" + "<p>".repeat(200_000) + ld(product);
  assert.equal(parsePreview(late, URL_).title, undefined);
  const early = "<html><head></head>" + ld(product) + "<p>".repeat(200_000);
  assert.equal(parsePreview(early, URL_).title, "Late");
  const huge = ld({ "@type": "Product", name: "Huge", pad: "x".repeat(300_000), offers: { price: "5.00", priceCurrency: "USD" } });
  assert.equal(parsePreview("<html><head></head>" + huge, URL_).title, undefined);
  // A tag over 8 KiB is skipped, later ones still read.
  const longTag = '<meta property="og:title" content="' + "a".repeat(9000) + '">';
  assert.equal(parsePreview(page(longTag + meta("og:title", "Short")), URL_).title, "Short");
  // An unclosed script ends the scan but earlier results stand.
  assert.equal(parsePreview("<html><head></head>" + ld(product) + "<script>never closed", URL_).title, "Late");
});
