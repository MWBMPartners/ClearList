// Anthropic Messages replies for the parse-receipt tests. Not a test file itself.
import { claudeMessage } from "./receipt-harness.mjs";

/** A receipt that passes parse-receipt's validation. */
export const goodReceipt = { storeName: "Shop", date: "2026-10-16", paymentMethod: null, subtotal: null, tax: null, total: 1.75,
  items: [{ name: "Milk", normalizedName: "milk", quantity: 1, unitPrice: 1.75, totalPrice: 1.75, confidence: 0.99 }] };
export const receiptText = JSON.stringify(goodReceipt);

/** A finished structured-output reply carrying [goodReceipt]; [overrides] replace its top-level fields. */
export const reply = (overrides = {}) => claudeMessage(receiptText, overrides);
