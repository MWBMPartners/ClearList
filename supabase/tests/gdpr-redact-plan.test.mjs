// GDPR sweep, findings DEV-01 and AI-10 (docs/gdpr/IMAGE_REDACTION.md): on-device redaction of receipt and booking
// photos, server side. parse-receipt `mode: "redact-plan"` turns the device's OCR lines into the runs to paint over and
// the placeholder to draw in each; a redacted scan sends the painted photo, the same OCR text and the plan's digest, and
// the server restores the labels the model copies. Every value here is invented and belongs to no persona of the egress
// corpus. The shared vectors (redact-plan-vectors.json) are the clients' fixtures: REDACT_VECTORS_WRITE=1 rewrites them.
import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import test from "node:test";
import { PlanLimiter, redactionDigest, redactPlan, RENDER } from "../functions/parse-receipt/redact-plan.ts";
import { placeholders, tokenise } from "../functions/_shared/pii/tokenise.ts";
import { claudeMessage, receiptHarness } from "./receipt-harness.mjs";
import { fakeJpeg, imageOf, paint, pixelsOf, redactedScan } from "./gdpr/redact-device.mjs";

const VECTORS = new URL("./redact-plan-vectors.json", import.meta.url);

/** Each case: its OCR lines and what the device must paint, as [line, the characters covered, label, draw]. */
const CASES = [
  {
    name: "receipt-loyalty", note: "A till receipt: the loyalty holder, the loyalty number and the cashier go; store, date, items, total and the printed card mask stay.",
    lines: ["TESCO EXTRA", "13/12/2026 14:32", "Semi Skimmed Milk 2L        1.65", "TOTAL                      14.82", "VISA ************6156   AUTH 004512",
      "Clubcard: Lena Voss", "Clubcard no 6340 1234 5678 9012", "You were served by Joanna", "Thank you for shopping with us"],
    want: [[5, "Lena Voss", "⟦NAME_1⟧", "label"], [6, "6340 1234 5678 9012", "⟦REF_1⟧", "label"], [7, "Joanna", "⟦NAME_2⟧", "label"]],
  },
  {
    name: "card-beside-total", note: "A card number on the same line as a total (two columns joined): only the card's digits are painted, with its mask; the totals stay.",
    lines: ["TOTAL 14.82  VISA 4111 1111 1111 1111", "Card 5555 5555 5555 4444   Total £23.40"],
    want: [[0, "4111 1111 1111 1111", "•••• 1111", "label"], [1, "5555 5555 5555 4444", "•••• 4444", "label"]],
  },
  {
    name: "card-across-lines", note: "A value split by a line break is one run per line: the first carries the label, the rest are filled.",
    lines: ["Card no 4111 1111", "1111 1111  EXP 09/28", "TOTAL 9.99"],
    want: [[0, "4111 1111", "•••• 1111", "label"], [1, "1111 1111", "•••• 1111", "fill"]],
  },
  {
    name: "label-above-value", note: "OCR puts a label and the value printed under it on separate lines; the plan reads them together.",
    lines: ["ELECTRONIC TICKET", "BOOKING REF", "K8DPQ2", "PASSENGER", "VOSS/LENA MS", "BA0117  LHR T5 to JFK T7", "Tue 12 Jan 2027  Depart 08:25"],
    want: [[2, "K8DPQ2", "⟦REF_1⟧", "label"], [4, "VOSS/LENA MS", "⟦NAME_1⟧", "label"]],
  },
  {
    name: "booking-guest", note: "A hotel confirmation: the reference (restored after the scan), the guest's name, e-mail, phone, home address and an access need go; the hotel, its street and phone, and the dates stay.",
    lines: ["Booking reference: K8DPQ2", "Hôtel Lutetia, 45 Boulevard Raspail, 75006 Paris", "Hotel tel: +33 1 49 54 46 00", "Check-in: Friday 12 February 2027 from 15:00",
      "Name: Lena Voss", "E-mail: lena.voss@example.org", "Mobile: +44 7700 900123", "Home address: 14 Elm Grove, Flat 2, Leeds LS6 2AB",
      "Special requests: gluten-free breakfast, wheelchair access"],
    want: [[0, "K8DPQ2", "⟦REF_1⟧", "label"], [4, "Lena Voss", "⟦NAME_1⟧", "label"], [5, "lena.voss@example.org", "⟦EMAIL_1⟧", "label"],
      [6, "+44 7700 900123", "⟦PHONE_1⟧", "label"], [7, "14 Elm Grove, Flat 2", "⟦ADDRESS_1⟧", "label"], [7, "LS6 2AB", "⟦POSTCODE_1⟧", "label"],
      [8, "wheelchair access", "⟦HEALTH_1⟧", "label"]],
  },
  {
    name: "utf16", note: "Ranges are UTF-16 units: the receipt emoji before the name counts two.",
    lines: ["🧾 Gast: Jörg Bäumer", "Tel +49 30 1234567 🙂", "E-Mail j.b@example.de"],
    want: [[0, "Jörg Bäumer", "⟦NAME_1⟧", "label"], [1, "+49 30 1234567", "⟦PHONE_1⟧", "label"], [2, "j.b@example.de", "⟦EMAIL_1⟧", "label"]],
  },
  {
    name: "trimmed-edges", note: "Empty and blank edges: the scan trims its ocrText, and the plan's ranges still index the lines as sent.",
    lines: ["", "   Guest: Lena Voss  ", "Ref: K8DPQ2", ""],
    want: [[1, "Lena Voss", "⟦NAME_1⟧", "label"], [2, "K8DPQ2", "⟦REF_1⟧", "label"]],
  },
  {
    name: "repeated-value", note: "The same value twice has the same label, drawn in both places.",
    lines: ["Name: Lena Voss", "Card for Lena Voss", "Total 12.00"],
    want: [[0, "Lena Voss", "⟦NAME_1⟧", "label"], [1, "Lena Voss", "⟦NAME_1⟧", "label"]],
  },
  {
    name: "nothing-personal", note: "Nothing to paint: the photo goes as it is, with its digest.",
    lines: ["TESCO", "Milk 1.65", "TOTAL 1.65"], want: [],
  },
  {
    name: "bill-health", note: "A restaurant bill: the server's name and an allergy go; the restaurant, lines and total stay.",
    lines: ["The Salt Cellar", "Table 12   Covers 4", "Server: Joanna", "Note: nut allergy - please no nuts", "Sea Bass                   21.00", "TOTAL                      81.00"],
    want: [[2, "Joanna", "⟦NAME_1⟧", "label"], [3, "nut allergy", "⟦HEALTH_1⟧", "label"]],
  },
  {
    name: "phone-under-label", note: "A phone printed under its label goes; the reception's own phone stays.",
    lines: ["Mobile:", "+44 7700 900123", "Reception: +44 20 7946 0999"],
    want: [[1, "+44 7700 900123", "⟦PHONE_1⟧", "label"]],
  },
];

const quiet = async fn => {
  const saved = { error: console.error, warn: console.warn, log: console.log, info: console.info, debug: console.debug };
  const lines = [];
  console.error = console.warn = console.log = console.info = console.debug = (...args) => { lines.push(args.join(" ")); };
  try { return { value: await fn(), logged: lines }; } finally { Object.assign(console, saved); }
};
const planOf = async (h, lines, token = "test") => h.handler(h.request({ mode: "redact-plan", version: 1, lines }, token));

// ---------------------------------------------------------------- the plan

test("each case: the runs cover exactly the personal characters, with tokenise's labels, in line order", async () => {
  for (const c of CASES) {
    const plan = await redactPlan(c.lines);
    assert.deepEqual(plan.spans.map(s => [s.line, c.lines[s.line].slice(s.start, s.end), s.label, s.draw]), c.want, c.name);
    for (const s of plan.spans) {
      assert.ok(s.start < s.end && !/^\s|\s$/u.test(c.lines[s.line].slice(s.start, s.end)), `${c.name}: a run is never empty or edged with blanks`);
      assert.ok(Object.keys(s).every(k => ["line", "start", "end", "kind", "label", "draw"].includes(k)), `${c.name}: no value is sent back`);
    }
    // The labels drawn are the placeholders the scan's OCR text gets, in the same order.
    const text = placeholders(c.lines.join("\n").trim()).spans.map(s => s.label);
    assert.deepEqual(plan.spans.filter(s => s.draw === "label").map(s => s.label), text, `${c.name}: tokenise's numbering`);
  }
});

test("a card beside a total: the total, the store and the date stay readable on the painted photo", async () => {
  const c = CASES.find(x => x.name === "card-beside-total");
  const painted = paint(c.lines, (await redactPlan(c.lines)).spans);
  assert.deepEqual(painted, ["TOTAL 14.82  VISA •••• 1111", "Card •••• 4444   Total £23.40"]);
  const r = CASES.find(x => x.name === "receipt-loyalty");
  const receipt = paint(r.lines, (await redactPlan(r.lines)).spans).join("\n");
  for (const keep of ["TESCO EXTRA", "13/12/2026", "Semi Skimmed Milk 2L", "1.65", "14.82", "************6156"]) assert.ok(receipt.includes(keep), keep);
  for (const gone of ["Lena Voss", "6340 1234 5678 9012", "Joanna"]) assert.ok(!receipt.includes(gone), gone);
});

test("deterministic: the same lines give the same plan and digest every time, and the scan expects that digest", async () => {
  for (const c of CASES) {
    const a = await redactPlan(c.lines), b = await redactPlan([...c.lines]);
    assert.deepEqual(a, b, c.name);
    assert.match(a.digest, /^[0-9a-f]{32}$/);
    assert.equal(await redactionDigest(c.lines.join("\n").trim()), a.digest, `${c.name}: the scan's digest`);
  }
  // Another line, another label or another place: another digest. Another value of the same kind in the same place
  // is the same placeholdered text (the digest holds no value), so it keeps the digest.
  const base = await redactPlan(["Name: Lena Voss", "Ref: K8DPQ2"]);
  assert.notEqual((await redactPlan(["Name: Lena Voss", "Ref: K8DPQ2", "Seat 32A"])).digest, base.digest);
  assert.notEqual((await redactPlan(["Ref: K8DPQ2", "Name: Lena Voss"])).digest, base.digest);
  assert.equal((await redactPlan(["Name: Ann Lee", "Ref: Q7RT55"])).digest, base.digest);
});

test("the caller's own names (from Auth) are found by the plan as by the scan, and change the digest", async () => {
  const lines = ["Paid by Lena Voss", "Total 12.00"];
  assert.deepEqual((await redactPlan(lines)).spans, []);
  const named = await redactPlan(lines, { knownNames: ["lena.voss@example.org", "Lena Voss"] });
  assert.deepEqual(named.spans.map(s => lines[s.line].slice(s.start, s.end)), ["Lena Voss"]);
  assert.equal(await redactionDigest(lines.join("\n"), { knownNames: ["Lena Voss"] }), named.digest);
  assert.notEqual(named.digest, (await redactPlan(lines)).digest);
});

test("a forged placeholder in the OCR text is neutralised in the plan as in the scan", async () => {
  const lines = ["Guest: Lena Voss", "Note ⟦REF_1⟧"];
  const plan = await redactPlan(lines);
  assert.deepEqual(plan.spans.map(s => s.label), ["⟦NAME_1⟧"]);
  assert.equal(tokenise(lines.join("\n")).text, "Guest: ⟦NAME_1⟧\nNote [REF_1]");
});

test("the shared vectors are the server's answers (REDACT_VECTORS_WRITE=1 rewrites redact-plan-vectors.json)", async () => {
  const vectors = [];
  for (const c of CASES) {
    const plan = await redactPlan(c.lines);
    vectors.push({ name: c.name, note: c.note, lines: c.lines, ocrText: c.lines.join("\n"), spans: plan.spans,
      covered: plan.spans.map(sp => c.lines[sp.line].slice(sp.start, sp.end)), digest: plan.digest });
  }
  const built = {
    about: "Image redaction test vectors (docs/gdpr/IMAGE_REDACTION.md). For each case: the OCR lines the device sends to " +
      "parse-receipt {mode: \"redact-plan\", version: 1, lines}, the spans and digest it gets back (no known names: the " +
      "account's own name and e-mail can add spans), and the ocrText the scan then sends. start and end are UTF-16 units " +
      "of lines[line]; covered[i] is the text spans[i] covers, for checking a client's slicing. Generated by " +
      "supabase/tests/gdpr-redact-plan.test.mjs; do not edit by hand.",
    version: 1,
    render: RENDER,
    vectors,
  };
  if (process.env.REDACT_VECTORS_WRITE) writeFileSync(VECTORS, JSON.stringify(built, null, 2) + "\n");
  assert.deepEqual(JSON.parse(readFileSync(VECTORS, "utf8")), built);
});

test("the drawing rules are version 1's: black fill, white monospaced label, padding and sizes", () => {
  assert.deepEqual(RENDER, { version: 1, fill: "#000000", ink: "#FFFFFF", padding: 0.15, minPaddingPx: 2, font: "monospace-bold",
    labelHeight: 0.6, labelInset: 0.04, minLabelPx: 9 });
});

// ---------------------------------------------------------------- the plan call

test("the plan call: authenticated as a scan, no scan used, no model call, nothing logged, no value echoed", async () => {
  const h = receiptHarness();
  const c = CASES.find(x => x.name === "booking-guest");
  const { value: res, logged } = await quiet(() => planOf(h, c.lines));
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("cache-control"), "no-store");
  const text = await res.text();
  assert.deepEqual(JSON.parse(text), await redactPlan(c.lines));
  for (const value of ["Lena Voss", "lena.voss@example.org", "7700 900123", "14 Elm Grove", "K8DPQ2", "wheelchair"]) assert.ok(!text.includes(value), value);
  assert.equal(h.reservations, 0, "no scan is reserved");
  assert.deepEqual(h.outcomes, []);
  assert.equal(h.requests.length + h.counts.length, 0, "no model call");
  assert.deepEqual(logged, []);
  // Without a server key the plan still works: it needs no model.
  const keyless = receiptHarness({ config: { anthropicKey: "" } });
  assert.equal((await planOf(keyless, c.lines)).status, 200);
});

test("the plan call refuses a missing or bad token before reading anything", async () => {
  const h = receiptHarness();
  const { value, logged } = await quiet(async () => [
    await planOf(h, ["Guest: Lena Voss"], "expired"),
    await h.handler(new Request("https://example.test", { method: "POST", body: JSON.stringify({ mode: "redact-plan", version: 1, lines: ["x"] }) })),
  ]);
  assert.deepEqual(value.map(r => r.status), [401, 401]);
  assert.equal(h.reservations, 0);
  assert.deepEqual(logged, []);
});

test("the plan call's validation: version, lines, line breaks, size; nothing logged", async () => {
  const h = receiptHarness();
  const send = body => h.handler(h.request({ mode: "redact-plan", ...body }));
  const cases = [
    [{ version: 1, lines: ["Guest: Lena Voss"] }, 200, null],
    [{ lines: ["Guest: Lena Voss"] }, 422, "Unsupported redaction version"],
    [{ version: 2, lines: ["Guest: Lena Voss"] }, 422, "Unsupported redaction version"],
    [{ version: "1", lines: ["Guest: Lena Voss"] }, 422, "Unsupported redaction version"],
    [{ version: 1 }, 422, "lines must be a non-empty array of strings"],
    [{ version: 1, lines: [] }, 422, "lines must be a non-empty array of strings"],
    [{ version: 1, lines: "Guest: Lena Voss" }, 422, "lines must be a non-empty array of strings"],
    [{ version: 1, lines: ["ok", 5] }, 422, "lines must be a non-empty array of strings"],
    [{ version: 1, lines: ["", "  "] }, 422, "lines must be a non-empty array of strings"],
    [{ version: 1, lines: ["Guest:\nLena Voss"] }, 422, "A line can't hold a line break."],
    [{ version: 1, lines: ["Guest:\rLena Voss"] }, 422, "A line can't hold a line break."],
    [{ version: 1, lines: Array(1001).fill("x") }, 413, "Too many lines."],
    [{ version: 1, lines: ["x".repeat(20_001)] }, 413, "Receipt text is too long."],
    [{ version: 1, lines: ["x".repeat(10_000), "y".repeat(9_999)] }, 200, null],
    [{ version: 1, lines: ["x".repeat(10_000), "y".repeat(10_000)] }, 413, "Receipt text is too long."],
  ];
  const { value, logged } = await quiet(async () => { const out = []; for (const [body] of cases) out.push(await send(body)); return out; });
  for (const [i, [, status, message]] of cases.entries()) {
    assert.equal(value[i].status, status, JSON.stringify(cases[i][0]).slice(0, 80));
    if (message) assert.deepEqual(await value[i].json(), { error: message });
  }
  assert.equal(h.reservations, 0);
  assert.deepEqual(logged, []);
  assert.deepEqual(await (await h.handler(h.request({ mode: "Redact-plan", version: 1, lines: ["x"] }))).json(), { error: "Unsupported mode" });
});

test("the plan call's abuse limit: 30 a minute per account, then 429 with Retry-After; never the scan allowance", async () => {
  let now = 1_000_000;
  const limiter = new PlanLimiter(30, 60_000, () => now);
  const h = receiptHarness({ config: { planLimiter: limiter } });
  for (let i = 0; i < 30; i++) { assert.equal((await planOf(h, ["TOTAL 1.65"])).status, 200); now += 1000; }
  const { value: refused, logged } = await quiet(() => planOf(h, ["TOTAL 1.65"]));
  assert.equal(refused.status, 429);
  assert.equal(refused.headers.get("retry-after"), "30");
  assert.deepEqual(await refused.json(), { error: "Too many redaction requests. Please try again shortly.", code: "rate_limited", retryAfter: 30 });
  assert.deepEqual(logged, []);
  // A scan is not a plan: it still goes through.
  h.providerBody = claudeMessage({ storeName: "TESCO", date: null, paymentMethod: null, subtotal: null, tax: null, total: 1.65,
    items: [{ name: "Milk", normalizedName: "milk", quantity: 1, unitPrice: 1.65, totalPrice: 1.65, confidence: 1 }] });
  assert.equal((await h.handler(h.request({ ocrText: "Milk 1.65" }))).status, 200);
  now += 30_000;
  assert.equal((await planOf(h, ["TOTAL 1.65"])).status, 200, "the window moves on");
  assert.equal(h.reservations, 1, "only the scan reserved");
});

test("the limiter keeps at most its cap of accounts, in memory only, oldest first out", () => {
  let now = 0;
  const limiter = new PlanLimiter(1, 60_000, () => now, 3);
  for (const a of ["a", "b", "c", "d"]) assert.equal(limiter.take(a), null);
  assert.equal(limiter.size, 3);
  assert.equal(limiter.take("a"), null, "a was dropped, so it starts again");
  assert.equal(limiter.take("d"), 60);
  now = 60_000;
  assert.equal(limiter.take("d"), null);
});

// ---------------------------------------------------------------- the redacted scan

const RECEIPT = { storeName: "TESCO EXTRA", date: "2026-12-13", paymentMethod: "VISA •••• 1111", subtotal: null, tax: null, total: 14.82,
  items: [{ name: "Semi Skimmed Milk 2L", normalizedName: "semi skimmed milk", quantity: 1, unitPrice: 1.65, totalPrice: 1.65, confidence: 1 }] };
const PLACEHOLDER = /⟦[A-Z]{2,10}_\d{1,4}⟧/g;

test("a redacted grocery scan: the painted photo as sent, the OCR text placeholdered, and the redaction heading", async () => {
  const h = receiptHarness();
  const lines = ["TESCO EXTRA", "13/12/2026 14:32", "Semi Skimmed Milk 2L   1.65", "TOTAL 14.82  VISA 4111 1111 1111 1111", "Clubcard: Lena Voss"];
  const { body, painted } = await redactedScan(h, lines);
  h.providerBody = claudeMessage(RECEIPT);
  const { value: res, logged } = await quiet(() => h.handler(h.request(body)));
  assert.equal(res.status, 200);
  assert.deepEqual((await res.json()).receipt, RECEIPT);
  const sent = h.requests[0].body.messages[0].content;
  assert.equal(imageOf(h.requests[0].body), body.imageBase64, "the device's painted photo goes as it is");
  assert.equal(pixelsOf(imageOf(h.requests[0].body)), painted.join("\n"));
  assert.match(sent[1].text, /^Black boxes in the photo hide personal details\./);
  assert.ok(sent[1].text.endsWith("TESCO EXTRA\n13/12/2026 14:32\nSemi Skimmed Milk 2L   1.65\nTOTAL 14.82  VISA •••• 1111\nClubcard: ⟦NAME_1⟧"));
  const all = JSON.stringify(h.requests[0].body);
  for (const value of ["Lena Voss", "4111 1111 1111 1111"]) assert.ok(!all.includes(value), value);
  assert.equal(h.reservations, 1);
  assert.deepEqual(logged, []);
});

test("a redacted booking photo: the model copies the reference drawn on the photo, and the person gets it back", async () => {
  const h = receiptHarness();
  const c = CASES.find(x => x.name === "label-above-value");
  const { body } = await redactedScan(h, c.lines, { mode: "booking", today: "2026-12-18", locale: "en-GB" });
  // The stubbed model reads only the photo: the labels it can see there.
  h.provider = () => {
    const req = h.requests.at(-1).body;
    const seen = pixelsOf(imageOf(req)).match(PLACEHOLDER) ?? [];
    const place = { name: "London Heathrow", address: "", city: "London", country: "United Kingdom", code: "LHR", timeZone: "Europe/London" };
    return Response.json(claudeMessage({ entries: [{ kind: "flight", title: "British Airways", number: "BA0117", reference: seen.find(p => p.startsWith("⟦REF")),
      startDate: "2027-01-12", startTime: "08:25", startPlace: place, endDate: "", endTime: "", endPlace: { ...place, name: "", city: "", country: "", code: "", timeZone: "" },
      priceAmount: null, priceCurrency: "", details: seen.find(p => p.startsWith("⟦NAME")) ?? "" }] }));
  };
  const res = await h.handler(h.request(body));
  assert.equal(res.status, 200);
  const entry = (await res.json()).booking.entries[0];
  assert.equal(entry.reference, "K8DPQ2", "restored from the scan's own OCR text");
  const content = h.requests[0].body.messages[0].content;
  assert.deepEqual(content.map(b => b.type), ["image", "document", "text"]);
  assert.equal(content[1].title, "Text of the photo");
  assert.equal(content[1].source.data, "ELECTRONIC TICKET\nBOOKING REF\n⟦REF_1⟧\nPASSENGER\n⟦NAME_1⟧\nBA0117  LHR T5 to JFK T7\nTue 12 Jan 2027  Depart 08:25");
  assert.match(content[2].text, /shared photo above/);
  for (const value of ["K8DPQ2", "VOSS/LENA"]) assert.ok(!JSON.stringify(h.requests[0].body).includes(value), value);
});

test("a redacted bill: the same flow, with the bill prompt", async () => {
  const h = receiptHarness();
  const c = CASES.find(x => x.name === "bill-health");
  const { body } = await redactedScan(h, c.lines, { mode: "bill", currencyHint: "GBP" });
  h.providerBody = claudeMessage({ merchant: "The Salt Cellar", date: null, currency: "GBP", lines: [{ name: "Sea Bass", quantity: 1, unitPrice: 21, totalPrice: 21 }],
    subtotal: null, serviceCharge: null, tip: null, tax: null, taxIncluded: true, discount: null, total: 81 });
  const res = await h.handler(h.request(body));
  assert.equal(res.status, 200);
  assert.equal((await res.json()).bill.merchant, "The Salt Cellar");
  const sent = JSON.stringify(h.requests[0].body);
  for (const value of ["Joanna", "nut allergy"]) assert.ok(!sent.includes(value), value);
  assert.ok(sent.includes("⟦HEALTH_1⟧") && sent.includes("Black boxes in the photo"));
});

test("a stale plan is 409 REDACTION_STALE before any reservation: other text, other names, or a detector change", async () => {
  const h = receiptHarness();
  const lines = ["TESCO", "Clubcard: Lena Voss", "TOTAL 1.65"];
  const { body } = await redactedScan(h, lines);
  const stale = async b => {
    const { value, logged } = await quiet(() => h.handler(h.request(b)));
    assert.deepEqual(logged, []);
    return [value.status, await value.json()];
  };
  const want = [409, { error: "The photo's redaction is out of date. Please try again.", code: "REDACTION_STALE" }];
  assert.deepEqual(await stale({ ...body, ocrText: `${body.ocrText}\nGuest: Ann Lee` }), want);
  assert.deepEqual(await stale({ ...body, redaction: { version: 1, digest: "0".repeat(32) } }), want);
  // Planned for an account whose name the scan's account doesn't have (or Auth changed it in between).
  const named = receiptHarness({ knownNames: ["Ann Lee"] });
  const { body: other } = await redactedScan(named, ["TESCO", "Ann Lee", "TOTAL 1.65"]);
  assert.deepEqual(await stale({ ...other }), want);
  assert.equal(h.reservations, 0);
  assert.equal(h.requests.length, 0);
  // The same account, the same names: accepted.
  named.providerBody = claudeMessage(RECEIPT);
  assert.equal((await named.handler(named.request(other))).status, 200);
});

test("a redaction must be well formed and needs the photo and its OCR text; old requests are untouched", async () => {
  const h = receiptHarness();
  const image = fakeJpeg("TESCO");
  const good = { version: 1, digest: await redactionDigest("TESCO") };
  const cases = [
    [{ imageBase64: image, ocrText: "TESCO", redaction: null }, 422, "Invalid redaction"],
    [{ imageBase64: image, ocrText: "TESCO", redaction: "abc" }, 422, "Invalid redaction"],
    [{ imageBase64: image, ocrText: "TESCO", redaction: { version: 1, digest: "ABC" } }, 422, "Invalid redaction"],
    [{ imageBase64: image, ocrText: "TESCO", redaction: { version: 2, digest: good.digest } }, 422, "Unsupported redaction version"],
    [{ imageBase64: image, redaction: good }, 422, "A redaction needs imageBase64 and ocrText."],
    [{ ocrText: "TESCO", redaction: good }, 422, "A redaction needs imageBase64 and ocrText."],
    [{ mode: "bill", ocrText: "TESCO", redaction: good }, 422, "A redaction needs imageBase64 and ocrText."],
    [{ mode: "booking", today: "2026-12-18", text: "A booking text that is long enough", redaction: good }, 422, "A redaction needs imageBase64 and ocrText."],
    [{ mode: "booking", today: "2026-12-18", imageBase64: image, redaction: good }, 422, "A redaction needs imageBase64 and ocrText."],
    [{ mode: "booking", today: "2026-12-18", imageBase64: image, ocrText: 5, redaction: good }, 422, "ocrText must be a string"],
    [{ mode: "booking", today: "2026-12-18", imageBase64: image, ocrText: "x".repeat(20_001), redaction: good }, 413, "Booking text is too long."],
  ];
  for (const [body, status, message] of cases) {
    const res = await h.handler(h.request(body));
    assert.equal(res.status, status, JSON.stringify(body).slice(0, 100));
    assert.deepEqual(await res.json(), { error: message });
  }
  assert.equal(h.reservations, 0);
  // Without a redaction a booking photo's ocrText is still ignored, and a grocery photo's supplement keeps its old heading.
  h.providerBody = claudeMessage(RECEIPT);
  await h.handler(h.request({ imageBase64: image, ocrText: "Clubcard: Lena Voss" }));
  assert.match(h.requests.at(-1).body.messages[0].content[1].text, /^Supplementary Apple Vision OCR text/);
  h.providerBody = claudeMessage({ entries: [] });
  await h.handler(h.request({ mode: "booking", today: "2026-12-18", imageBase64: image, ocrText: "SECRET OCR" }));
  assert.deepEqual(h.requests.at(-1).body.messages[0].content.map(b => b.type), ["image", "text"]);
  assert.ok(!JSON.stringify(h.requests.at(-1).body).includes("SECRET OCR"));
});
