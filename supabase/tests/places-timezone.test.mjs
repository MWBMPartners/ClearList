import assert from "node:assert/strict";
import { createHmac, hkdfSync } from "node:crypto";
import test from "node:test";
import { addDays, isDate, isTimeZone, localDate, startOfLocalDay, timeZoneAt } from "../functions/_shared/timezone.ts";
import { CACHE_KEY_INFO, cacheKeyer, MemoryCache, round } from "../functions/_shared/apple.ts";

test("time zones come from coordinates", () => {
  assert.equal(timeZoneAt(51.5074, -0.1278), "Europe/London");
  assert.equal(timeZoneAt(41.4036, 2.1744), "Europe/Madrid");
  assert.equal(timeZoneAt(40.7128, -74.006), "America/New_York");
  assert.equal(timeZoneAt(-33.8688, 151.2093), "Australia/Sydney");
  assert.equal(timeZoneAt(21.3069, -157.8583), "Pacific/Honolulu");
  // Design said (0, -150), but the lookup maps that ocean point to Pacific/Kiritimati; (-40, -150) is open ocean.
  assert.equal(timeZoneAt(-40, -150), "Etc/GMT+10");
  // Out-of-range input never throws: the longitude estimate answers.
  assert.match(timeZoneAt(95, 0), /^Etc\/GMT/);
});

test("isTimeZone accepts and refuses per the place_tz rule", () => {
  for (const ok of ["Europe/London", "UTC", "America/Argentina/Buenos_Aires", "Etc/GMT+10", "America/Port-au-Prince"]) {
    assert.equal(isTimeZone(ok), true, ok);
  }
  for (const bad of ["", "Europe/London/X/Y", "../etc/passwd", "1Europe", "Europe/Nowhere", "Europe London", "x".repeat(65), 7, null, undefined]) {
    assert.equal(isTimeZone(bad), false, String(bad));
  }
});

test("local midnights across DST", () => {
  assert.equal(startOfLocalDay("2026-03-29", "Europe/London").toISOString(), "2026-03-29T00:00:00.000Z");
  assert.equal(startOfLocalDay("2026-03-30", "Europe/London").toISOString(), "2026-03-29T23:00:00.000Z");
  assert.equal(startOfLocalDay("2026-10-25", "Europe/London").toISOString(), "2026-10-24T23:00:00.000Z");
  assert.equal(startOfLocalDay("2026-10-26", "Europe/London").toISOString(), "2026-10-26T00:00:00.000Z");
  assert.equal(startOfLocalDay("2026-11-20", "Europe/Madrid").toISOString(), "2026-11-19T23:00:00.000Z");
  assert.equal(startOfLocalDay("2026-11-20", "Asia/Tokyo").toISOString(), "2026-11-19T15:00:00.000Z");
  assert.equal(startOfLocalDay("2026-11-20", "Pacific/Honolulu").toISOString(), "2026-11-20T10:00:00.000Z");
});

test("local dates and day arithmetic", () => {
  assert.equal(localDate(Date.UTC(2026, 10, 7, 23, 30), "Europe/London"), "2026-11-07");
  assert.equal(localDate(Date.UTC(2026, 10, 7, 23, 30), "Asia/Tokyo"), "2026-11-08");
  assert.equal(localDate(new Date("2026-11-07T00:30:00Z"), "America/New_York"), "2026-11-06");
  assert.equal(addDays("2026-02-28", 1), "2026-03-01");
  assert.equal(addDays("2028-02-28", 1), "2028-02-29");
  assert.equal(addDays("2026-01-01", -1), "2025-12-31");
  assert.equal(isDate("2026-02-30"), false);
  assert.equal(isDate("2026-2-3"), false);
  assert.equal(isDate("2026-02-28"), true);
});

test("shared helpers: rounding, HMAC cache keys and the L1 cache", async () => {
  assert.equal(round(51.50735095, 6), 51.507351);
  assert.equal(round(-0.12775829, 6), -0.127758);
  assert.equal(Object.is(round(-0.0000004, 6), 0), true);
  assert.equal(round(89.99999995, 6), 90);
  assert.equal(round(2.5, 0), 3);
  assert.equal(round(-2.5, 0), -3);
  assert.equal(round(41.394, 2), 41.39);

  // Cache keys: HMAC-SHA-256 of the parts' JSON, with CACHE_KEY_SECRET or a key derived from the service-role key.
  const cacheKey = cacheKeyer("secret-1", "service-role");
  const a = await cacheKey("places:v1:ac:", ["en-GB", "sagrada", null]);
  assert.match(a, /^places:v1:ac:[0-9a-f]{64}$/);
  assert.equal(a, await cacheKey("places:v1:ac:", ["en-GB", "sagrada", null]));
  assert.notEqual(a, await cacheKey("places:v1:ac:", ["en-GB", "sagrada", [1, 2]]));
  const hmac = createHmac("sha256", "secret-1").update(JSON.stringify(["en-GB", "sagrada", null])).digest("hex");
  assert.equal(a, `places:v1:ac:${hmac}`, "the secret, when set, is the HMAC key itself");
  assert.notEqual(a, await cacheKeyer("secret-2", "service-role")("places:v1:ac:", ["en-GB", "sagrada", null]));
  // Without a secret: HKDF-SHA-256 of the service-role key (empty salt, fixed info), 32 bytes, as the HMAC key.
  const derivedKey = Buffer.from(hkdfSync("sha256", "service-role", Buffer.alloc(0), CACHE_KEY_INFO, 32));
  const derived = createHmac("sha256", derivedKey).update(JSON.stringify(["en-GB", "sagrada", null])).digest("hex");
  assert.equal(await cacheKeyer("", "service-role")("places:v1:ac:", ["en-GB", "sagrada", null]), `places:v1:ac:${derived}`);
  assert.equal(CACHE_KEY_INFO, "clearlist apple cache keys v1");
  await assert.rejects(cacheKeyer("", "")("places:v1:ac:", []), /No cache key secret/);

  const c = new MemoryCache(3);
  c.set("a", 1, 10, 0); c.set("b", 2, 10, 0); c.set("c", null, 10, 0); c.set("d", 4, 10, 0);
  assert.equal(c.get("a", 1), undefined, "the oldest is evicted");
  assert.equal(c.get("c", 1), null, "a stored null is a hit");
  assert.equal(c.get("d", 9_999), 4);
  assert.equal(c.get("d", 10_000), undefined, "expired");
});
