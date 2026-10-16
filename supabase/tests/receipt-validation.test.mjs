import assert from "node:assert/strict";
import test from "node:test";
import { MAX_BODY_BYTES, readRequestBody, validateRequestBody, parseReceiptJson } from "../functions/parse-receipt/validation.ts";

const receipt = () => ({ storeName: "Shop", date: "2024-02-29", items: [
  { name: "Milk", quantity: 2, totalPrice: 3.5, confidence: 0.98 },
  { name: "Refund", quantity: 1, totalPrice: -1.25 },
] });

test("normalizes valid receipts with decimal prices, refunds and conservative missing confidence", () => {
  const parsed = parseReceiptJson("```json\n" + JSON.stringify(receipt()) + "\n```");
  assert.equal(parsed.total, 2.25);
  assert.equal(parsed.items[0].unitPrice, 1.75);
  assert.equal(parsed.items[1].totalPrice, -1.25);
  assert.equal(parsed.items[1].confidence, 0.5);
  assert.equal(parsed.items[0].normalizedName, "milk");
  assert.equal(parsed.tax, null);
});

test("a blank generic name falls back to the printed name instead of failing the scan", () => {
  const value = receipt();
  value.items[0] = { ...value.items[0], name: "Tesco Perfectly Ripe Mango", normalizedName: "  " };
  const parsed = parseReceiptJson(JSON.stringify(value));
  assert.equal(parsed.items[0].normalizedName, "tesco perfectly ripe mango");
});

test("rejects malformed provider shapes and invalid numbers before the Swift Int decoder", () => {
  for (const value of [null, [], {}, { items: {} }, { items: [] }, { items: [null] }]) {
    assert.throws(() => parseReceiptJson(JSON.stringify(value)));
  }
  for (const change of [
    { quantity: 1.5 }, { quantity: 0 }, { quantity: -1 }, { quantity: 10_001 }, { quantity: "2" },
    { totalPrice: "3.50" }, { totalPrice: null }, { totalPrice: 1e100 },
    { confidence: 1.1 }, { confidence: -1 }, { confidence: "0.9" },
    { name: "" }, { name: "a".repeat(501) }, { normalizedName: {} },
  ]) {
    const value = receipt();
    Object.assign(value.items[0], change);
    assert.throws(() => parseReceiptJson(JSON.stringify(value)), JSON.stringify(change));
  }
  assert.throws(() => parseReceiptJson('{"items":[{"name":"Milk","totalPrice":1e400}]}'));
  for (const change of [{ total: "4" }, { tax: {} }, { date: "2025-02-29" }, { date: "tomorrow" }, { items: Array(301).fill(receipt().items[0]) }]) {
    assert.throws(() => parseReceiptJson(JSON.stringify({ ...receipt(), ...change })));
  }
});

test("validates JSON shape, optional types, JPEG encoding and OCR length before quota", () => {
  for (const body of [null, [], "text", {}, { ocrText: 9 }, { ocrText: "   " },
    { imageBase64: "not-image", ocrText: "valid text" }, { imageBase64: "/9j/!@==" },
    { imageBase64: "/9j/AA" }, { imageBase64: "/9j/AA==", ocrText: {} },
  ]) assert.throws(() => validateRequestBody(body));
  assert.deepEqual(validateRequestBody({ ocrText: " Milk 1.75 " }), { imageBase64: undefined, ocrText: "Milk 1.75" });
  assert.equal(validateRequestBody({ imageBase64: "/9j/AA==" }).imageBase64, "/9j/AA==");
  assert.throws(() => validateRequestBody({ ocrText: "x".repeat(20_001) }), error => error.status === 413);
  assert.throws(() => validateRequestBody({ imageBase64: "x".repeat(6_900_001) }), error => error.status === 413);
});

test("bounds actual streamed bytes even with a missing or lying Content-Length", async () => {
  for (const headers of [{}, { "content-length": "1" }]) {
    let cancelled = false;
    const stream = new ReadableStream({
      start(controller) { controller.enqueue(new Uint8Array(MAX_BODY_BYTES + 1)); },
      cancel() { cancelled = true; },
    });
    const req = new Request("https://example.test", { method: "POST", body: stream, duplex: "half", headers });
    await assert.rejects(readRequestBody(req), error => error.status === 413);
    assert.equal(cancelled, true);
  }
  const req = (body) => new Request("https://example.test", { method: "POST", body });
  assert.equal((await readRequestBody(req('{"ocrText":"Milk"}'))).ocrText, "Milk");
  await assert.rejects(readRequestBody(req("null")), error => error.status === 400);
  await assert.rejects(readRequestBody(req("{")), error => error.status === 400);
});
