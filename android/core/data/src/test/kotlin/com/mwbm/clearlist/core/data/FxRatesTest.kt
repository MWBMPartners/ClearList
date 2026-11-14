package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.data.SharedBillsTest.BillDevice
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.obj
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The exchange rates' service (holiday plan M8, docs/plans/designs/M8-balances.md §4.4; API_CONTRACT §3.17): [FxRates] over the `fx`
 * function, scripted ([BillDevice]'s server answers `/functions/v1/fx` from `scripted`). Ports of iOS `FxTests`' service half
 * (ClearlistTests/FxTests.swift), under the same names as sentences; its maths half is `:core:features-logic`'s `FxTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FxRatesTest {
    private fun reply(
        date: String = "2026-11-12",
        stale: Boolean = false,
        expiresIn: Int = 3600,
    ): JsonObject =
        obj(
            "source" to "ECB",
            "base" to "EUR",
            "date" to date,
            "rates" to obj("GBP" to "0.83595", "USD" to "1.1", "JPY" to "177.13", "EUR" to "1"),
            "fetchedAt" to "2026-11-12T16:03:00Z",
            "stale" to stale,
            "expiresIn" to expiresIn,
        )

    private fun JsonObject.with(
        key: String,
        value: JsonElement?,
    ): JsonObject = JsonObject(if (value == null) this - key else this + (key to value))

    private fun script(
        device: BillDevice,
        vararg replies: Pair<Int, JsonElement>,
    ) {
        device.server.scripted["/functions/v1/fx"] = ArrayDeque(replies.toList())
    }

    private fun calls(device: BillDevice) = device.server.log.filter { it.path == "/functions/v1/fx" }

    private suspend fun TestScope.withDevice(block: suspend (BillDevice) -> Unit) {
        val device = BillDevice(this)
        try {
            block(device)
        } finally {
            device.remove()
        }
    }

    /** iOS FxTests.fxRepliesDecode. */
    @Test
    fun `fx replies decode`() {
        val now = Instant.ofEpochSecond(1_794_480_000)
        val seconds = now.epochSecond
        val fresh =
            (FxReplies.outcome(200, reply(expiresIn = 86_123).toString(), now) as? FxOutcome.Rates)?.entry ?: error("A 200 has rates")
        assertTrue(fresh.date == "2026-11-12" && fresh.rates["GBP"] == "0.83595" && !fresh.stale && fresh.expiresAt == seconds + 86_123)
        assertEquals(assertNotNull(SupabaseTimestamp.parse("2026-11-12T16:03:00Z")).epochSecond, fresh.fetchedAt)
        assertTrue(fresh.table?.micros?.get("GBP") == 835_950L && fresh.table?.micros?.get("EUR") == 1_000_000L)

        fun expiry(reply: JsonObject): Long? =
            (FxReplies.outcome(200, reply.toString(), now) as? FxOutcome.Rates)?.entry?.let {
                it.expiresAt -
                    seconds
            }
        // Fresh rates keep 300 s...1 day; stale ones (the upstream down: the last good rates, still dated) 60...900 s.
        assertTrue(expiry(reply(expiresIn = 10)) == 300L && expiry(reply(expiresIn = 1_000_000)) == 86_400L)
        assertTrue(expiry(reply(stale = true, expiresIn = 5_000)) == 900L && expiry(reply(stale = true, expiresIn = 10)) == 60L)
        assertTrue((FxReplies.outcome(200, reply(stale = true).toString(), now) as FxOutcome.Rates).entry.stale)

        // 429: its retryAfter, 60 s...1 day; 503: 60 s...6 h (6 h without one).
        fun gate(
            status: Int,
            retryAfter: Int?,
        ): FxOutcome {
            val body =
                obj(
                    "error" to "Too soon",
                    "code" to
                        if (status ==
                            429
                        ) {
                            "rate_limited"
                        } else {
                            "fx_unavailable"
                        },
                ).with("retryAfter", retryAfter?.let(::JsonPrimitive))
            return FxReplies.outcome(status, body.toString(), now)
        }
        assertTrue(
            gate(429, 120) == FxOutcome.RetryAfter(120) &&
                gate(429, 5) == FxOutcome.RetryAfter(60) &&
                gate(429, 10_000_000) == FxOutcome.RetryAfter(86_400),
        )
        assertEquals(FxOutcome.RetryAfter(60), gate(429, null))
        assertTrue(
            gate(503, 300) == FxOutcome.Unavailable(300) &&
                gate(503, 10) == FxOutcome.Unavailable(60) &&
                gate(503, null) == FxOutcome.Unavailable(21_600),
        )
        // Anything else is a failure (5 minutes): another status, no rates, a bad date, no usable rate.
        assertEquals(FxOutcome.Failed, FxReplies.outcome(500, obj("error" to "x").toString(), now))
        assertEquals(FxOutcome.Failed, FxReplies.outcome(401, obj("error" to "Unauthorized").toString(), now))
        assertEquals(FxOutcome.Failed, FxReplies.outcome(200, reply().with("rates", null).toString(), now))
        assertEquals(FxOutcome.Failed, FxReplies.outcome(200, reply(date = "2026-13-01").toString(), now))
        assertEquals(FxOutcome.Failed, FxReplies.outcome(200, reply().with("rates", obj("GBP" to "-1", "EUR" to "1")).toString(), now))
        assertEquals(FxOutcome.Failed, FxReplies.outcome(200, "not json", now))
        assertEquals(300L, FxReplies.FAILURE_BACKOFF)
    }

    /** iOS FxTests.ratesCacheRoundTripsAndExpires. */
    @Test
    fun `rates cache round trips and expires`() =
        runTest {
            withDevice { device ->
                val clock = device.clock
                val file = File(device.directory, "fx-rates.json")
                script(device, 200 to reply(expiresIn = 3600))
                val rates = FxRates(device.auth, device.rpc, file, backgroundScope) { clock.now }
                assertTrue(rates.table.value == null && rates.needsRefresh)
                rates.refreshIfNeeded()
                assertTrue(
                    rates.table.value
                        ?.micros
                        ?.get("GBP") == 835_950L &&
                        !rates.isStale.value &&
                        !rates.needsRefresh,
                )
                val call = calls(device).first()
                assertTrue(
                    calls(device).size == 1 && call.method == "POST" && call.body == JsonObject(emptyMap()) && call.timeout == 15.seconds,
                    "POST {}",
                )
                // On disk: {"v":1,"date","rates","fetchedAt","expiresAt","stale"}, the reply's own strings.
                val written =
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(file.readText()) as JsonObject
                assertEquals(setOf("v", "date", "rates", "fetchedAt", "expiresAt", "stale"), written.keys)
                assertEquals(JsonPrimitive(1), written["v"])
                assertEquals(JsonPrimitive("0.83595"), (written["rates"] as JsonObject)["GBP"])
                assertEquals(JsonPrimitive("2026-11-12"), written["date"])
                assertEquals(JsonPrimitive(clock.now.epochSecond + 3600), written["expiresAt"])
                assertEquals(JsonPrimitive(false), written["stale"])
                // A new launch reads it, and keeps it until it expires.
                val relaunched = FxRates(device.auth, device.rpc, file, backgroundScope) { clock.now }
                assertTrue(relaunched.table.value == rates.table.value && !relaunched.needsRefresh)
                relaunched.refreshIfNeeded()
                assertEquals(1, calls(device).size, "Not asked again before it expires")
                clock.now = clock.now.plusSeconds(3600)
                assertTrue(relaunched.needsRefresh)
                script(device, 200 to reply(date = "2026-11-11", stale = true, expiresIn = 600))
                relaunched.refreshIfNeeded()
                assertTrue(
                    calls(device).size == 2 && relaunched.isStale.value && relaunched.table.value?.date == "2026-11-11",
                    "Old rates keep their old date",
                )
                // An account switch keeps the public rates.
                relaunched.resetForAccountTransition()
                assertEquals("2026-11-11", relaunched.table.value?.date)
                // A file this build can't read is no cache.
                file.writeText("""{"v":2,"date":"2026-11-12","rates":{"GBP":"0.8"},"fetchedAt":1,"expiresAt":2}""")
                assertNull(FxRates(device.auth, device.rpc, file, backgroundScope) { clock.now }.table.value)
            }
        }

    /** iOS FxTests.refreshWaitsOutRetryAfter. */
    @Test
    fun `refresh waits out retry after`() =
        runTest {
            withDevice { device ->
                val clock = device.clock
                val file = File(device.directory, "fx-rates.json")
                val rates = FxRates(device.auth, device.rpc, file, backgroundScope) { clock.now }
                // 503 (no rates, upstream down): not again for its retryAfter.
                script(
                    device,
                    503 to obj("error" to "Rates aren't available", "code" to "fx_unavailable", "retryAfter" to 120),
                    429 to obj("error" to "Too soon", "code" to "rate_limited", "retryAfter" to 600),
                )
                rates.refreshIfNeeded()
                assertTrue(calls(device).size == 1 && rates.table.value == null && rates.notBefore == clock.now.plusSeconds(120))
                clock.now = clock.now.plusSeconds(119)
                rates.refreshIfNeeded()
                assertTrue(calls(device).size == 1 && !rates.needsRefresh)
                clock.now = clock.now.plusSeconds(1)
                rates.refreshIfNeeded()
                // 429 (the account's limit): its retryAfter.
                assertTrue(calls(device).size == 2 && rates.notBefore == clock.now.plusSeconds(600))
                clock.now = clock.now.plusSeconds(600)
                // Anything else: 5 minutes. The network too.
                device.server.offline = true
                rates.refreshIfNeeded()
                assertTrue(calls(device).size == 3 && rates.notBefore == clock.now.plusSeconds(300))
                device.server.offline = false
                clock.now = clock.now.plusSeconds(300)
                script(device, 500 to obj("error" to "Server error"))
                rates.refreshIfNeeded()
                assertTrue(calls(device).size == 4 && rates.notBefore == clock.now.plusSeconds(300))
                // An account switch: the back-off was that account's.
                rates.resetForAccountTransition()
                assertTrue(rates.notBefore == null && rates.needsRefresh)
                // One request at a time: callers share it.
                val server = device.server
                script(device, 200 to reply())
                server.intercept = { sent ->
                    if (sent.path == "/functions/v1/fx") {
                        delay(50)
                        server.respond(sent)
                    } else {
                        null
                    }
                }
                val both = listOf(async { rates.refreshIfNeeded() }, async { rates.refreshIfNeeded() })
                both.awaitAll()
                assertTrue(calls(device).size == 5 && rates.table.value != null && rates.notBefore == null)
                assertFalse(rates.needsRefresh)
            }
        }
}
