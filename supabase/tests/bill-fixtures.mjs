// What Claude returns (structured output) for real-looking bills. Not a test file itself.

const message = (bill, overrides = {}) => ({
  id: "msg_bill", type: "message", role: "assistant", model: "claude-sonnet-5-5", stop_reason: "end_turn",
  content: [{ type: "thinking", thinking: "", signature: "sig" }, { type: "text", text: typeof bill === "string" ? bill : JSON.stringify(bill) }],
  usage: { input_tokens: 1500, output_tokens: 400 }, ...overrides,
});
export const billReply = message;

const base = { merchant: null, date: null, currency: null, lines: [], subtotal: null, serviceCharge: null, tip: null,
  tax: null, taxIncluded: false, discount: null, total: null };
export const bill = (fields = {}) => ({ ...base, ...fields });
export const line = (name, totalPrice, quantity = 1, unitPrice = null) => ({ name, quantity, unitPrice, totalPrice });

/** UK restaurant: 12.5% service, VAT already in the prices. */
export const dishoom = bill({
  merchant: "Dishoom Covent Garden", date: "2026-11-07", currency: "GBP",
  lines: [line("Peroni", 16.5, 3, 5.5), line("House Black Dal", 8.9), line("Chicken Ruby", 13.5), line("Pau Bhaji", 7.2),
    line("Okra Fries", 5.9), line("Masala Chai", 4.5, 2)],
  subtotal: 56, serviceCharge: 7, tax: 9.33, taxIncluded: true, total: 63,
});
/** Japanese receipt: no minor unit, 10% tax included. */
export const ramen = bill({
  merchant: "一蘭 新宿中央東口店", date: "2026-10-30", currency: "JPY",
  lines: [line("ラーメン", 2400, 2, 1200), line("餃子", 480), line("生ビール", 1800, 3, 600)],
  subtotal: 4680, tax: 425, taxIncluded: true, total: 4680,
});
/** A promotion under a line (printed negative) and a whole-bill discount. */
export const discounted = bill({
  merchant: "The Anchor", date: "2026-11-01", currency: "GBP",
  lines: [line("Fish and Chips", 14.5, 1), line("Pint of Lager", 5.6, 2, 2.8), line("Happy hour", -2), line("Sticky Toffee Pudding", 6.5)],
  discount: 5, subtotal: 24.6, total: 19.6,
});
/** A handwritten tip on a US check, sales tax on top. */
export const tipped = bill({
  merchant: "Joe's Diner", date: "2026-09-12", currency: "USD",
  lines: [line("Cheeseburger", 12.99), line("Milkshake", 6.5), line("Fries", 4.25)],
  subtotal: 23.74, tax: 1.95, taxIncluded: false, tip: 5, total: 25.69,
});
/** The printed total isn't the sum of the lines (a smudged line, a missing one). */
export const mismatched = bill({
  merchant: "Trattoria Rossi", currency: "EUR",
  lines: [line("Margherita", 9.5), line("Diavola", 11), line("Tiramisu", 6.5)],
  subtotal: 40, total: 44,
});
