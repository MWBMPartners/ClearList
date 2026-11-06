// Anthropic Messages replies for the parse-receipt tests. Not a test file itself.

/** A receipt that passes parse-receipt's validation. */
export const goodReceipt = { storeName: "Shop", date: "2026-10-16", paymentMethod: null, subtotal: null, tax: null, total: 1.75,
  items: [{ name: "Milk", normalizedName: "milk", quantity: 1, unitPrice: 1.75, totalPrice: 1.75, confidence: 0.99 }] };
export const receiptText = JSON.stringify(goodReceipt);

/** A finished structured-output reply carrying [goodReceipt]; [overrides] replace its top-level fields. */
export const reply = (overrides = {}) => ({
  id: "msg_test", type: "message", role: "assistant", model: "claude-sonnet-5-5", stop_reason: "end_turn",
  content: [{ type: "thinking", thinking: "", signature: "sig" }, { type: "text", text: receiptText }],
  usage: { input_tokens: 1200, output_tokens: 300 }, ...overrides,
});
