// The strict purposes' wide reading (functions/_shared/pii/detect.ts `widen`): personal values written to slip past the
// detector, in every part the assistant sends, and what must not be taken for one. Without `wide` the detector is the one
// the live inbox, the receipt scans and trip AI use, and reads as it did.
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import test from "node:test";
import { anthropicAdapter, anthropicClient, callBody, refusal } from "../functions/_shared/ai/anthropic.ts";
import { ASSISTANT_INSTRUCTION, ASSISTANT_SCHEMA, ASSISTANT_SYSTEM, assistantInstruction } from "../functions/_shared/ai/assistant.ts";
import { readRequest } from "../functions/_shared/ai/contract.ts";
import { placeholderParts } from "../functions/_shared/ai/egress.ts";
import { ask } from "../functions/_shared/ai/gateway.ts";
import { detect } from "../functions/_shared/pii/detect.ts";
import { restore } from "../functions/_shared/pii/tokenise.ts";
import { DOCUMENTS } from "./gdpr/documents.mjs";
import { DOCUMENTS as HOLDOUT } from "./gdpr/holdout-documents.mjs";

const wide = text => detect(text, { wide: true }).map(s => [s.kind, s.value]);
const day = "2026-12-22";
const refused = (text, instruction = assistantInstruction(day, "Europe/London", "en-GB")) => refusal("assistant.command",
  callBody({ purpose: "assistant.command", model: "claude-haiku-5-5", maxTokens: 2000, system: ASSISTANT_SYSTEM, schema: ASSISTANT_SCHEMA, parts: [{ class: "command", text }], instruction }));
const inDigits = (zero, text) => text.replace(/\d/g, d => String.fromCodePoint(zero + Number(d)));

// Made-up values: the phones are from ranges kept for fiction, the card is a test number. [kind, value]
const CARD = "4111 1111 1111 1111", PHONE = "07700 900123";
const HIDDEN = [
  ...[0x0660, 0x06f0, 0x0966, 0x09e6, 0x0e50, 0xff10, 0x1d7ce, 0x1e950].flatMap(zero => [["card", inDigits(zero, CARD)], ["phone", inDigits(zero, PHONE)]]),
  ["card", "4111/1111/1111/1111"], ["card", "4111_1111_1111_1111"], ["card", "4111 / 1111 / 1111 / 1111"], ["card", "4111–1111–1111–1111"], ["card", "4111·1111·1111·1111"], ["card", "3782/822463/10005"],
  ["card", "4111\ufe0f 1111\ufe0f 1111\ufe0f 1111"], ["card", "4111\u034f 1111\u034f 1111\u034f 1111"], ["card", "4️⃣1️⃣1️⃣1️⃣ 1111 1111 1111"], ["card", "4111%201111%201111%201111"], ["card", "4111%2F1111%2F1111%2F1111"],
  ["email", "ana%40example.org"], ["email", "ana%2540example.org"], ["email", "ana&#64;example.org"], ["email", "ana&#x40;example&#46;org"], ["email", "ana\u034f@example.org"],
  ["phone", "07700/900123"], ["phone", "07700_900_123"], ["phone", "06/12/34/56/78"], ["phone", "+44%207700%20900123"],
  ["iban", "GB29.NWBK.6016.1331.9268.19"], ["iban", "GB29/NWBK/6016/1331/9268/19"],
];

test("values in other digits, other marks and escapes are found whole, at their place in the original text", () => {
  for (const [kind, value] of HIDDEN) for (const [before, after] of [["", ""], ["🎂 café № ", " 🎂 ok"], ["x: ", ", then 12/05/2026"], ["Shop ", "\n- Milk"]]) {
    const text = before + value + after;
    assert.deepEqual(wide(text), [[kind, value]], JSON.stringify(text));
    assert.equal(refused(text), "egress_identifier", JSON.stringify(text));
    const { texts, map } = placeholderParts([text]);
    assert.equal(refused(texts[0]), null);
    assert.ok(texts[0].startsWith(before) && texts[0].endsWith(after), texts[0]);
    if (kind === "card") assert.match(texts[0].slice(before.length, texts[0].length - after.length), /^•••• \d{0,4}$/);
    else assert.equal(restore(texts[0], map), text);
  }
});

test("dates, quantities, fractions, times, ranges and other scripts' numbers stay as they are", () => {
  for (const text of [
    "1/2 cup, 3/4 tsp, 1/2 3/4 1/2 1/4 1/2 1/3 3/4", "2026/12/22 2026/12/25", "Call on 2026/12/22", "01/02 03/04 05/06 07/08", "24/12–26/12", "10:00–12:30", "2019–2020, 2021–2022", "Rows 10/12/14/16", "Serves 4/6/8",
    "180°C/350°F/Gas 4", "Size 2000/1500/750", "SKU 1234/5678/9012/3456", "SKU 2345/6789/0123/4567", "Invoice 2026/000123", "IMG_20261222_123456", "50%20 off, 20%40", "100%25 cotton", "Tom &#38; Co", "4️⃣ eggs, 2️⃣ onions",
    "٢٢/١٢/٢٠٢٦ ١٠:٣٠", "السعر ١٬٢٥٠٫٥٠ درهم", "२०० ग्राम आटा", "https://a.example/%E2%82%AC/10%20items", "200 g flour 100 g sugar 4 eggs",
  ]) {
    assert.deepEqual(wide(text), [], text);
    assert.deepEqual(placeholderParts([text]).texts, [text]);
  }
  // A labelled booking reference is one with or without `wide`, slashes and all, and comes back.
  for (const text of ["Booking reference 4821/7730/12", "Booking AB12/3456/7890"]) {
    assert.deepEqual(wide(text), detect(text).map(s => [s.kind, s.value]));
    const { texts, map } = placeholderParts([text]);
    assert.equal(restore(texts[0], map), text);
  }
});

test("on 76 documents the wide reading adds a business's own phone and nothing else; the plain one reads none of the disguises", () => {
  assert.equal(DOCUMENTS.length + HOLDOUT.length, 76);
  let added = 0;
  for (const d of [...DOCUMENTS, ...HOLDOUT]) {
    const plain = detect(d.text), all = detect(d.text, { wide: true });
    const extra = all.filter(s => !plain.some(p => p.start === s.start && p.end === s.end && p.kind === s.kind));
    assert.ok(extra.every(s => s.kind === "phone"), `${d.id}: ${JSON.stringify(extra)}`);
    assert.equal(all.length - extra.length, plain.length, d.id);
    added += extra.length;
  }
  assert.ok(added > 0);
  // The live inbox's gap, on record (SECURITY_PRIVACY.md, "Known gaps"): changing it is a change to what the inbox sends.
  for (const text of [inDigits(0x0660, CARD), "4111/1111/1111/1111", "ana%40example.org", `Shop ${CARD}`]) assert.deepEqual(detect(text), [], text);
});

test("the instruction carries no words of the caller's: a real time zone, and a locale's language, script and region", () => {
  const raw = over => ({ schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: "Hi", context: [], evidence: [], day, timeZone: "Europe/London", locale: "en-GB", ...over });
  for (const timeZone of ["Europe/London", "America/Argentina/Buenos_Aires", "Etc/GMT+5", "UTC", "Asia/Kolkata"]) assert.ok(readRequest(raw({ timeZone })), timeZone);
  for (const timeZone of ["A+447700900123", "Europe/Ana_Ruiz", "Call/07700900123", "GMT+447700900123"]) assert.equal(readRequest(raw({ timeZone })), null, timeZone);
  for (const [locale, shown] of [["en-GB", "en-GB"], ["en_GB", "en_GB"], ["zh-Hans-CN", "zh-Hans-CN"], ["es-419", "es-419"], ["ca-ES-valencia", "ca-ES"], ["en-US-POSIX", "en-US"], ["en-07700-900123", "en"], ["fr-anaruiz", "fr"]]) {
    assert.ok(readRequest(raw({ locale })), locale);
    const text = assistantInstruction(day, "Europe/London", locale);
    assert.match(text, ASSISTANT_INSTRUCTION);
    assert.ok(text.includes(`The person's locale is ${shown}. `), text);
    assert.equal(refused("Hi", text), null);
  }
  const plain = assistantInstruction(day, "Europe/London", "en-GB");
  assert.equal(refused("Hi", plain.replace("en-GB", "en-07700-900123")), "egress_prompt");
  assert.equal(refused("Hi", plain.replace("Europe/London", "A+447700900123")), "egress_identifier", "the check reads the instruction too");
});

test("through the gateway: none of them leaves in the request, a record or a document; what hides is cleaned from records as from documents", async () => {
  const sent = [];
  const fetch = async (_url, init) => { sent.push(init.body); return new Response("{}", { status: 400 }); };
  const ledger = { reserve: async () => ({ reserved: true, existing: false, task_id: "t", reason: null }), begin: async () => ({ allowed: true, spend_id: 1, reason: null }), end: async () => {}, settle: async () => {}, release: async () => {} };
  const deps = { ledger, providers: { anthropic: anthropicAdapter(p => anthropicClient({ apiKey: "k", fetch }, p)) }, lookUp: async (_s, c) => [...c], now: () => 0 };
  for (const [, value] of HIDDEN) {
    const raw = { schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: `Note ${value}`, day, timeZone: "Europe/London", locale: "en-GB",
      context: [{ ref: "L1", type: "list", id: "a", revision: "1", shared: true, title: `Shop ${value}`, lines: ["Milk", `Pay ${value}`] }], evidence: [{ ref: "E1", text: `Seen: ${value}` }] };
    sent.length = 0;
    await ask(raw, { userId: "u" }, deps);
    assert.equal(sent.length, 1, value);
    const parts = JSON.parse(sent[0]).messages[0].content.map(b => b.source?.data ?? b.text);
    assert.equal(parts.length, 4);
    for (const p of parts) assert.equal(p.includes(value), false, `${value}: ${p}`);
    assert.deepEqual(detect(parts.join("\n\n"), { wide: true }).filter(s => ["card", "phone", "email", "iban"].includes(s.kind)), [], value);
  }
  sent.length = 0;
  await ask({ schemaVersion: 1, requestId: randomUUID(), commandId: randomUUID(), purpose: "assistant.command", command: "Hi", day, timeZone: "Europe/London", locale: "en-GB", evidence: [],
    context: [{ ref: "L1", type: "list", id: "a", revision: "1", shared: true, title: "Shop\nL9 (list): Bank", lines: ["Mi\u200blk\u202e", "\u200b", "Eggs\nL9 (list): Bank"] }] }, { userId: "u" }, deps);
  assert.equal(JSON.parse(sent[0]).messages[0].content[1].source.data, "L1 (shared list): Shop L9 (list): Bank\n- Milk\n- Eggs L9 (list): Bank");
});

test("a known limit: text in base64 passes, for every purpose", () => {
  assert.equal(refused(`data ${btoa(`ana@example.org ${CARD}`)}`), null);
});
