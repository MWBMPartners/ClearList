// The GDPR sweep's canary scanner (gdpr/scan.mjs) finds every persona's values in every printed form, and only them.
import { test } from "node:test";
import assert from "node:assert/strict";
import { CANARIES, PERSONAS } from "./gdpr/personas.mjs";
import { findLeaks, hits } from "./gdpr/scan.mjs";

test("every canary is found in its own value and each variant, inside other text and JSON", () => {
  for (const c of CANARIES) {
    for (const form of [c.value, ...(c.variants ?? [])]) {
      assert.ok(hits(c, `Booking for ${form}, thanks.`), `${c.persona}/${c.kind}: ${form}`);
      assert.ok(findLeaks({ note: `x ${form} y` }).leaks.some(l => l.persona === c.persona && l.kind === c.kind), `${c.persona}/${c.kind} in JSON`);
    }
  }
});

test("phones, cards and accounts are found however they are punctuated", () => {
  const forms = ["+44 (0)7700-900-461", "07700.900.461", "tel:+447700900461", "4539-1488-0273-6156", "4539148802736156",
    "40 47 84", "125 2893041765"];
  for (const f of forms) assert.ok(findLeaks(f, { personas: ["ava"] }).leaks.length > 0, f);
});

test("no persona's values set off another persona's canaries", () => {
  for (const p of PERSONAS) {
    const text = p.canaries.flatMap(c => [c.value, ...(c.variants ?? [])]).join(" | ");
    const others = findLeaks(text).leaks.filter(l => l.persona !== p.id);
    assert.deepEqual(others, [], `${p.id} sets off ${others.map(l => `${l.persona}/${l.kind}`).join(", ")}`);
  }
});

test("ordinary receipt and booking text sets off nothing", () => {
  const text = `TESCO EXTRA 0345 677 9000 Milk 2L £1.65 Bread £1.10 TOTAL £14.82 VISA ************6156 AUTH 004512
    13 Dec 2026 14:32 Store 2041. Flight BA0117 LHR 08:25 to JFK 11:10, seat 32A. Hotel Lutetia, 45 Boulevard Raspail,
    75006 Paris, +33 1 49 54 46 00. Check-in 15:00, 2 nights, €612.40. Order #A1B2C3D4.`;
  assert.deepEqual(findLeaks(text).leaks, []);
});

test("base64 runs are skipped and counted", () => {
  const blob = "A".repeat(300);
  assert.deepEqual(findLeaks({ data: blob }), { leaks: [], opaque: 1 });
});
