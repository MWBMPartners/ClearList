import assert from "node:assert/strict";
import test from "node:test";
import { allowedQuota, receiptHarness } from "./receipt-harness.mjs";
import { billReply, dishoom, bill, line } from "./bill-fixtures.mjs";
import { message, entries, entry, flight, emailText } from "./booking-fixtures.mjs";

// What every scanning mode does the same way (the shared mode pipeline): a denial before the reservation, and a refund
// on every failure. Each mode brings its request, a good reply and its failure cases.
const text = obj => ({ content: [{ type: "text", text: typeof obj === "string" ? obj : JSON.stringify(obj) }], stop_reason: "end_turn" });
const crash = () => ({ ok: false, status: 500, body: { cancel: async () => { throw new Error("stream broke"); } } });
const unreadable = "Couldn't read the booking's details. Please try again.";

const modes = {
  bill: {
    request: { mode: "bill", ocrText: "Beer 4.50" },
    quota: { resets_at: "2026-11-01T00:00:00Z" },
    good: () => Response.json(billReply(dishoom)),
    // [errorCode, status, message (null: not checked), provider]
    failures: [
      ["NETWORK", 504, null, () => { throw new Error("mock timeout"); }],
      ["HTTP_529", 502, null, () => new Response("overloaded", { status: 529 })],
      ["JSON_PARSE_ERROR", 502, null, () => Response.json({ stop_reason: "end_turn", content: {} })],
      ["JSON_PARSE_ERROR", 502, null, () => Response.json(text("not json at all"))],
      // More than 300 lines left after cleaning: the bill couldn't hold them (bill_lines_guard), said as such.
      ["TOO_LARGE", 422, "This bill is too large to split.", () => Response.json(text(bill({ lines: Array.from({ length: 301 }, () => line("A", 1)) })))],
      ["REFUSAL", 422, "Couldn't read this bill.", () => Response.json({ stop_reason: "refusal", content: [] })],
      ["MAX_TOKENS", 502, "This bill is too long to read in one scan.", () => Response.json({ stop_reason: "max_tokens", content: [{ type: "text", text: "{" }] })],
      ["UNEXPECTED_STOP", 502, null, () => Response.json({ stop_reason: "pause_turn", content: [{ type: "text", text: "{}" }] })],
      ["NO_LINES", 422, "Couldn't find any items on this bill.", () => Response.json(text(bill({ lines: [line("", 3)] })))],
      ["NO_LINES", 422, "Couldn't find any items on this bill.", () => Response.json(text(bill()))],
      ["TOO_LARGE", 422, "This bill is too large to split.", () => Response.json(text(bill({ lines: [line("Yacht", 20_000_000)] })))],
      ["INTERNAL", 500, null, crash],
    ],
  },
  booking: {
    request: { mode: "booking", today: "2026-11-12", text: emailText },
    quota: { free_remaining: 2, used: 2, resets_at: "2026-12-01T00:00:00Z" },
    good: () => Response.json(message(entries([flight]))),
    failures: [
      ["NETWORK", 504, "Reading the booking timed out. Please try again.", () => { throw new Error("mock timeout"); }],
      ["HTTP_529", 502, "Booking reading is temporarily unavailable.", () => new Response("overloaded", { status: 529 })],
      ["HTTP_400", 502, "Booking reading is temporarily unavailable.", () => new Response("bad request", { status: 400 })],
      ["JSON_PARSE_ERROR", 502, unreadable, () => Response.json({ stop_reason: "end_turn", content: {} })],
      ["JSON_PARSE_ERROR", 502, unreadable, () => Response.json(text("not json at all"))],
      ["JSON_PARSE_ERROR", 502, unreadable, () => Response.json(text({ entries: "x" }))],
      ["JSON_PARSE_ERROR", 502, unreadable, () => Response.json(text({ entries: ["x"] }))],
      ["REFUSAL", 422, "Couldn't read this booking.", () => Response.json({ stop_reason: "refusal", content: [] })],
      ["MAX_TOKENS", 502, "This booking is too long to read in one scan.", () => Response.json({ stop_reason: "max_tokens", content: [{ type: "text", text: "{" }] })],
      ["UNEXPECTED_STOP", 502, unreadable, () => Response.json({ stop_reason: "pause_turn", content: [{ type: "text", text: "{}" }] })],
      ["NO_BOOKINGS", 422, "Couldn't find a booking in this.", () => Response.json(text({ entries: [] }))],
      ["NO_BOOKINGS", 422, "Couldn't find a booking in this.", () => Response.json(text(entries([entry()])))],
      ["INTERNAL", 500, "Internal server error", crash],
    ],
  },
};

for (const [mode, { request, quota, good, failures }] of Object.entries(modes)) {
  test(`${mode} mode: the denials before reservation are the grocery ones`, async t => {
    const h = receiptHarness({ quota: allowedQuota(quota) });
    const denied = { ...allowedQuota(quota), allowed: false, reservation_id: null };
    await t.test("scan_limit is a 402 with the allowance", async () => {
      h.quota = { ...denied, reason: "scan_limit", free_remaining: 0, used: 4 };
      const res = await h.handler(h.request(request));
      assert.equal(res.status, 402);
      assert.deepEqual(await res.json(), { error: "You've used your 4 free AI scans this month.", code: "scan_limit",
        freeScansRemaining: 0, freeScansPerMonth: 4, resetsAt: quota.resets_at });
    });
    await t.test("attempts is a 429", async () => {
      h.quota = { ...denied, reason: "attempts" };
      assert.equal((await h.handler(h.request(request))).status, 429);
    });
    await t.test("account_unavailable is a 403", async () => {
      h.quota = { ...denied, reason: "account_unavailable" };
      assert.equal((await h.handler(h.request(request))).status, 403);
    });
    await t.test("no token is a 401", async () => {
      assert.equal((await h.handler(new Request("https://example.test", { method: "POST", body: "{}" }))).status, 401);
    });
    assert.deepEqual([h.requests.length, h.outcomes.length], [0, 0]);
  });

  test(`${mode} mode: every failure gives the scan back`, async t => {
    const h = receiptHarness({ quota: allowedQuota(quota) });
    for (const [index, [errorCode, status, error, provider]] of failures.entries()) {
      await t.test(`${index + 1}: ${errorCode} (${status})`, async () => {
        h.provider = provider;
        const before = h.reservations;
        const res = await h.handler(h.request(request));
        assert.equal(res.status, status, errorCode);
        if (error) assert.deepEqual(await res.json(), { error }, errorCode);
        assert.equal(h.reservations, before + 1, errorCode);
        const outcome = h.outcomes.at(-1);
        assert.deepEqual([outcome.success, outcome.errorCode], [false, errorCode]);
      });
    }
    // Exactly one outcome per reservation, all failures.
    assert.equal(h.outcomes.length, h.reservations);
    assert.equal(h.outcomes.every(o => o.success === false), true);
    h.provider = good;
    assert.equal((await h.handler(h.request(request))).status, 200);
  });
}
