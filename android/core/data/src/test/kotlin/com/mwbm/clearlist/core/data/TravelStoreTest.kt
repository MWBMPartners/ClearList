package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TravelBudget
import com.mwbm.clearlist.core.featureslogic.TravelKey
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of iOS TravelStoreTests (ClearlistTests/TravelTests.swift, same names) over a fake clock and a fake `places` client, plus
 * what Android adds: one `eta` call per batch of up to 10 destinations, 429 `retryAfter`, the 503 gate and its two codes, 422,
 * the `departAt` rule, the client's hour and day counts, a row taking its request back, and the cache going with the account.
 */
class TravelStoreTest {
    /** The clock only the store's sleeps move: one reading for the monotonic clock, one for wall time. */
    private class Clock {
        var ms = 0L
        var wall: Instant = Instant.ofEpochSecond(1_800_000_000)

        fun advance(millis: Long) {
            ms += millis
            wall = wall.plusMillis(millis)
        }
    }

    /** Answers from a script, else every destination 840 s; keeps the bodies. */
    private class FakePlaces {
        val script = ArrayDeque<() -> HttpResponse>()
        val bodies = mutableListOf<JsonObject>()

        fun answer(body: JsonObject): HttpResponse {
            bodies += body
            script.removeFirstOrNull()?.let { return it() }
            val count = body.getValue("to").jsonArray.size
            return ok((0 until count).joinToString(",") { """{"seconds":840,"meters":1100}""" })
        }

        fun ok(etas: String) = HttpResponse(200, """{"etas":[$etas]}""")
    }

    private val departure = 1_800_003_600L

    private fun request(
        n: Int = 0,
        mode: TravelMode = TravelMode.DRIVE,
        at: Long? = departure,
    ): TravelRequest = TravelRequests.of(TravelPoint(51.5, -0.1), TravelPoint(51.5 + n / 100.0, -0.05), mode, at, ZoneOffset.UTC)

    private class Fixture(
        scope: TestScope,
        val clock: Clock = Clock(),
        val places: FakePlaces = FakePlaces(),
        directory: File? = null,
        budget: TravelBudget = TravelBudget(),
        signedIn: Boolean = true,
        val prefs: InMemoryPreferenceStore = InMemoryPreferenceStore(),
        quota: TravelQuota = TravelQuota(directory),
    ) {
        val cache = TravelCache(directory)
        val store =
            TravelEtaStore(
                scope = scope.backgroundScope,
                fetch = { places.answer(it) },
                isSignedIn = { signedIn },
                gate = ServiceGate(prefs, "gate") { clock.wall },
                cache = cache,
                quota = quota,
                clock = { clock.wall },
                monotonicMs = { clock.ms },
                sleep = { clock.advance(it) },
                io = Dispatchers.Unconfined,
                budget = budget,
            )
    }

    @Test
    fun aRequestWaitsASecondThenFetchesOnceAndIsCached() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.want("s", r) // a redraw asks again: still one fetch
            assertNull(f.store.value(r))
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
            assertEquals(TravelValue(840, false), f.store.value(r))
            f.store.want("s", r)
            f.store.settle()
            assertEquals(1, f.places.bodies.size, "A fresh answer is not asked for again")
            assertTrue(f.clock.ms >= 1_000, "after its second of debounce")
        }

    @Test
    fun changingTheRequestInTheSlotReplacesIt() =
        runTest {
            val f = Fixture(this)
            f.store.want("s", request(1))
            f.store.want("s", request(2, TravelMode.TRANSIT))
            f.store.settle()
            assertEquals(listOf("transit"), f.places.bodies.map { it.getValue("mode").jsonPrimitive.content })
        }

    @Test
    fun aRowThatLeavesTheScreenTakesItsRequestBack() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.unwant("s", r)
            f.store.want("s", request(1))
            f.store.unwant("s", r) // the slot has moved on: the newer request stays
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
            assertEquals(
                1,
                f.places.bodies
                    .single()
                    .getValue("to")
                    .jsonArray.size,
            )
            assertNull(f.store.value(r))
        }

    @Test
    fun aNewerWantDuringAThrottledWaitIsNotReplacedByTheOlderRequest() =
        runTest {
            val f = Fixture(this)
            val old = request(1)
            val newer = request(2, TravelMode.TRANSIT)
            f.places.script += {
                // While the first call is in flight (and about to be throttled) the row asks for something newer.
                f.store.want("s", newer)
                HttpResponse(429, """{"retryAfter":60}""")
            }
            f.store.want("s", old)
            f.store.settle()
            assertEquals(listOf("drive", "transit"), f.places.bodies.map { it.getValue("mode").jsonPrimitive.content })
            assertEquals(840, f.store.value(newer)?.seconds)
            assertNull(f.store.value(old))
        }

    @Test
    fun theSameJourneyAtAnotherHourStandsInGreyed() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            val later = request(0, at = departure + 3_600)
            assertTrue(later.key != r.key)
            assertEquals(TravelValue(840, true), f.store.value(later))
            assertNull(f.store.value(request(5, at = departure + 7_200)), "Other places have nothing to fall back on")
        }

    @Test
    fun manyRequestsAreFetchedOnceEachInBatchOrder() =
        runTest {
            val f = Fixture(this)
            for (n in 0 until 12) f.store.want("s$n", request(n))
            f.store.settle()
            assertEquals(listOf(10, 2), f.places.bodies.map { it.getValue("to").jsonArray.size }, "one eta call per batch of at most 10")
            for (n in 0 until 12) assertEquals(840, f.store.value(request(n))?.seconds)
            assertEquals(2, f.store.calls)
        }

    @Test
    fun throttlingBacksOffThenRetries() =
        runTest {
            val f = Fixture(this)
            f.places.script += { HttpResponse(429, """{"error":"x","code":"rate_limited","retryAfter":75}""") }
            f.places.script += { HttpResponse(429, """{"error":"x","code":"rate_limited","retryAfter":75}""") }
            val r = request()
            val started = f.clock.ms
            f.store.want("s", r)
            f.store.settle()
            assertEquals(3, f.places.bodies.size, "Two throttled answers, then the real one")
            assertEquals(840, f.store.value(r)?.seconds)
            // 1 s debounce, then the 429's 75 s (over the 30 s back-off), then 75 s again (over the 60 s).
            assertTrue(f.clock.ms - started >= 1_000 + 75_000 + 75_000)
        }

    @Test
    fun aThrottledRefreshIsRetriedAfterThePauseNotMarkedFailed() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            f.clock.advance(25 * 3_600_000L)
            f.places.script += { HttpResponse(429, """{"retryAfter":300}""") }
            f.store.want("s", r)
            f.store.settle()
            // The first call, the throttled refresh, and its retry after the pause (the key wasn't marked failed).
            assertEquals(3, f.places.bodies.size)
            assertEquals(TravelValue(840, false), f.store.value(r))
        }

    @Test
    fun aFailureShowsNothingAndIsNotRetriedForAMinute() =
        runTest {
            val f = Fixture(this)
            f.places.script += { HttpResponse(502, """{"error":"x","code":"upstream_failed"}""") }
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            assertNull(f.store.value(r))
            f.store.want("s", r)
            f.store.settle()
            assertEquals(1, f.places.bodies.size, "Not again within a minute")
            f.clock.advance(61_000)
            f.store.want("s", r)
            f.store.settle()
            assertEquals(2, f.places.bodies.size)
            assertEquals(840, f.store.value(r)?.seconds)
        }

    @Test
    fun aLostConnectionIsAFailureToo() =
        runTest {
            val f = Fixture(this)
            f.places.script += { throw IOException("offline") }
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            assertNull(f.store.value(r))
            f.store.want("s", r)
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
        }

    @Test
    fun anInvalidRequestIsNotAskedAgainThisSession() =
        runTest {
            val f = Fixture(this)
            f.places.script += { HttpResponse(422, """{"error":"x","code":"invalid_request"}""") }
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            f.clock.advance(3_600_000)
            f.store.want("s", r)
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
        }

    @Test
    fun theBudgetSpreadsCallsOverMinutes() =
        runTest {
            val f = Fixture(this, budget = TravelBudget(2))
            val started = f.clock.ms
            // Five different origins: five batches.
            for (n in 0 until 5) {
                val r =
                    TravelRequests.of(
                        TravelPoint(51.5 + n, -0.1),
                        TravelPoint(52.0, -0.05),
                        TravelMode.DRIVE,
                        departure,
                        ZoneOffset.UTC,
                    )
                f.store.want("s$n", r)
            }
            f.store.settle()
            assertEquals(5, f.places.bodies.size)
            assertTrue(f.clock.ms - started >= 120_000, "Two a minute: the fifth waits for the third minute")
        }

    @Test
    fun aStaleAnswerIsGreyedAndRefreshed() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            f.clock.advance(25 * 3_600_000L)
            assertEquals(TravelValue(840, true), f.store.value(r), "Older than a day: shown greyed")
            f.places.script += { HttpResponse(502, "{}") }
            f.store.want("s", r)
            f.store.settle()
            assertEquals(TravelValue(840, true), f.store.value(r), "A failed refresh keeps the last value, greyed")
        }

    @Test
    fun noRouteIsRememberedForAnHour() =
        runTest {
            val f = Fixture(this)
            f.places.script += { f.places.ok("null") }
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            assertNull(f.store.value(r))
            f.store.want("s", r)
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
            f.clock.advance(3_601_000)
            f.store.want("s", r)
            f.store.settle()
            assertEquals(2, f.places.bodies.size)
        }

    @Test
    fun theCacheSurvivesOnDisk() =
        runTest {
            val directory = Files.createTempDirectory("travel").toFile()
            try {
                val clock = Clock()
                val first = Fixture(this, clock, directory = directory)
                val r = request()
                first.store.want("s", r)
                first.store.settle()
                assertTrue(File(directory, TravelCache.FILE_NAME).isFile)
                val second = Fixture(this, clock, directory = directory)
                assertEquals(840, second.store.value(r)?.seconds)
                second.store.want("s", r)
                second.store.settle()
                assertTrue(second.places.bodies.isEmpty(), "A relaunch uses the cache")
                // Deleting the account removes the files and the answers.
                second.store.clear()
                assertFalse(File(directory, TravelCache.FILE_NAME).exists())
                assertFalse(File(directory, TravelQuota.FILE_NAME).exists())
                assertNull(second.store.value(r))
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun aWalkHasNoDepartureAndTheKeyIgnoresTheHour() =
        runTest {
            val f = Fixture(this)
            val walk = request(mode = TravelMode.WALK, at = departure)
            assertNull(walk.departure)
            assertTrue(walk.key.endsWith("|hx"))
            f.store.want("s", walk)
            f.store.settle()
            assertFalse(
                f.places.bodies
                    .single()
                    .containsKey("departAt"),
            )
        }

    @Test
    fun departAtIsSentOnlyForAFutureDepartureWithinAYear() =
        runTest {
            val f = Fixture(this)
            val now = f.clock.wall.epochSecond
            val future = request(1, at = now + 3_600)
            val past = request(2, at = now - 3_600)
            val far = request(3, at = now + 366 * 86_400L)
            for ((i, r) in listOf(future, past, far).withIndex()) {
                f.store.want("s$i", r)
                f.store.settle()
            }
            val sent = f.places.bodies.map { it["departAt"]?.jsonPrimitive?.content }
            assertEquals(listOf(Instant.ofEpochSecond(now + 3_600).toString(), null, null), sent)
            assertEquals(
                "eta",
                f.places.bodies[0]
                    .getValue("op")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun aBatchSendsTheFirstRequestsDeparture() =
        runTest {
            val f = Fixture(this)
            val now = f.clock.wall.epochSecond
            val hour = (now / 3_600 + 2) * 3_600
            f.store.want("a", request(1, at = hour + 600))
            f.store.want("b", request(2, at = hour + 60))
            f.store.settle()
            assertEquals(1, f.places.bodies.size)
            assertEquals(
                Instant.ofEpochSecond(hour + 600).toString(),
                f.places.bodies
                    .single()
                    .getValue("departAt")
                    .jsonPrimitive.content,
            )
        }

    @Test
    fun theServiceGateStopsAskingAndUnconfiguredHidesTheTimes() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            f.clock.advance(25 * 3_600_000L)
            f.places.script += { HttpResponse(503, """{"error":"x","code":"maps_unconfigured","retryAfter":21600}""") }
            f.store.want("s", r)
            f.store.settle()
            assertNull(f.store.value(r), "Hidden while the service isn't set up")
            f.store.want("s", request(5))
            f.store.settle()
            assertEquals(2, f.places.bodies.size, "Nothing is asked while the gate is closed")
            f.clock.advance(21_601_000)
            assertEquals(840, f.store.value(r)?.seconds)
            f.store.want("s", request(5))
            f.store.settle()
            assertEquals(3, f.places.bodies.size)
        }

    @Test
    fun anUnavailableServicePausesButKeepsTheLastValuesGreyed() =
        runTest {
            val f = Fixture(this)
            val r = request()
            f.store.want("s", r)
            f.store.settle()
            f.places.script += { HttpResponse(503, """{"error":"x","code":"maps_unavailable","retryAfter":600}""") }
            f.store.want("s", request(7))
            f.store.settle()
            assertEquals(TravelValue(840, true), f.store.value(r))
            f.clock.advance(601_000)
            assertEquals(TravelValue(840, false), f.store.value(r))
        }

    @Test
    fun signedOutNothingIsAsked() =
        runTest {
            val f = Fixture(this, signedIn = false)
            f.store.want("s", request())
            f.store.settle()
            assertTrue(f.places.bodies.isEmpty())
        }

    @Test
    fun theHourAndDayCountsHoldAcrossARestart() =
        runTest {
            val directory = Files.createTempDirectory("travel").toFile()
            try {
                val clock = Clock()
                val quota = TravelQuota(directory, perHour = 2, perDay = 500)
                val first = Fixture(this, clock, directory = directory, quota = quota)
                for (n in 0 until 2) {
                    first.store.want(
                        "s$n",
                        TravelRequests.of(TravelPoint(40.0 + n, 1.0), TravelPoint(41.0, 1.0), TravelMode.DRIVE, departure, ZoneOffset.UTC),
                    )
                }
                first.store.settle()
                assertEquals(2, first.places.bodies.size)
                val restarted = Fixture(this, clock, directory = directory, quota = TravelQuota(directory, perHour = 2, perDay = 500))
                val started = clock.ms
                restarted.store.want("late", request(9))
                restarted.store.settle()
                assertEquals(1, restarted.places.bodies.size)
                assertTrue(clock.ms - started >= 3_000_000, "waited for an hour's count to free: ${clock.ms - started}")
            } finally {
                directory.deleteRecursively()
            }
        }

    @Test
    fun theRequestBodyIsTheEtaOp() =
        runTest {
            val f = Fixture(this)
            val r = request(1)
            f.store.want("s", r)
            f.store.settle()
            val body = f.places.bodies.single()
            assertEquals("drive", body.getValue("mode").jsonPrimitive.content)
            assertEquals(
                51.5,
                body
                    .getValue("from")
                    .jsonObject
                    .getValue("lat")
                    .jsonPrimitive.content
                    .toDouble(),
            )
            assertTrue(body.getValue("to") is JsonArray)
            assertEquals(TravelKey.key(r.from, r.to, r.mode, r.departure, ZoneOffset.UTC), r.key)
        }
}
