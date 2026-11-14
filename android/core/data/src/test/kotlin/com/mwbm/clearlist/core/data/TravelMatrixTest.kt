package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.DayOptimise
import com.mwbm.clearlist.core.featureslogic.MatrixPlan
import com.mwbm.clearlist.core.featureslogic.OptimisePair
import com.mwbm.clearlist.core.featureslogic.OptimisePlan
import com.mwbm.clearlist.core.featureslogic.TravelBudget
import com.mwbm.clearlist.core.featureslogic.TravelEstimate
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.EtaOutcome
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.PlacesEta
import com.mwbm.clearlist.core.network.PlacesReply
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `TravelMatrixTests` and `DayOptimiseEditsTests` (ClearlistTests/TravelMatrixTests.swift, same names; design M9a section 5.3):
 * the matrix of a day through the M6 cache, `TravelEtaStore.fetchMatrix` and the straight-line estimates, over a fake clock and a fake `places`
 * client that never leaves this machine; the quota's maths and exhaustion; the budget; 429, 503 and 422; the deadline; signed out; the reply
 * decode; and Apply and Undo, including the refusal when the day changed.
 */
class TravelMatrixTest {
    /** The clock only sleeps and calls move: one reading for the monotonic clock, one for wall time. */
    private class Clock {
        var ms = 0L
        var wall: Instant = Instant.ofEpochSecond(START)

        fun advance(millis: Long) {
            ms += millis
            wall = wall.plusMillis(millis)
        }
    }

    /** Answers from a script, else every destination 600 s; each answer takes [callMs]; keeps the bodies. */
    private class FakePlaces(
        private val clock: Clock,
        private val callMs: Long = 0,
    ) {
        val script = ArrayDeque<() -> HttpResponse>()
        val bodies = mutableListOf<JsonObject>()
        var onCall: () -> Unit = {}

        fun answer(body: JsonObject): HttpResponse {
            bodies += body
            onCall()
            clock.advance(callMs)
            script.removeFirstOrNull()?.let { return it() }
            val count = body.getValue("to").jsonArray.size
            return ok((0 until count).joinToString(",") { """{"seconds":600,"meters":800}""" })
        }
    }

    private class Rig(
        scope: TestScope,
        callMs: Long = 0,
        perHour: Int = TravelQuota.PER_HOUR,
        budget: TravelBudget = TravelBudget(),
        var signedIn: Boolean = true,
        val directory: File? = null,
        val gate: ServiceGate? = null,
    ) {
        val clock = Clock()
        val places = FakePlaces(clock, callMs)
        val cache = TravelCache(null)
        val quota = TravelQuota(directory, perHour = perHour)
        val store =
            TravelEtaStore(
                scope = scope.backgroundScope,
                fetch = { places.answer(it) },
                isSignedIn = { signedIn },
                gate = gate ?: ServiceGate(InMemoryPreferenceStore(), "gate") { clock.wall },
                cache = cache,
                quota = quota,
                clock = { clock.wall },
                monotonicMs = { clock.ms },
                sleep = { clock.advance(it) },
                io = Dispatchers.Unconfined,
                budget = budget,
            )
        val wall: Long get() = clock.wall.epochSecond

        suspend fun run(plans: List<OptimisePlan>): MatrixRun = TravelMatrix.run(plans, ZoneOffset.UTC, store)

        /** The answer a gap row would have cached for [from] to [to]. */
        fun cached(
            from: OptimisePlan,
            to: OptimisePlan,
            seconds: Long?,
        ) = cache.put(request(from, to).key, seconds, null, wall)
    }

    // The quota's file as the app keeps it: the calls recorded so far.
    private fun recorded(directory: File): List<Long> =
        Json
            .parseToJsonElement(File(directory, TravelQuota.FILE_NAME).readText())
            .jsonObject
            .getValue("sent")
            .jsonArray
            .map { it.jsonPrimitive.content.toLong() }

    // The matrix

    @Test
    fun cachedPairsAreNotFetched() =
        runTest {
            val rig = Rig(this)
            val plans = movable(3)
            val matrix = HashMap<OptimisePair, Long>()
            // Every pair is in the M6 cache, as a gap row would have left it.
            for ((index, pair) in DayOptimise.neededPairs(plans).withIndex()) {
                val seconds = 100L + index * 10
                rig.cached(plans.first { it.id == pair.from }, plans.first { it.id == pair.to }, seconds)
                matrix[pair] = seconds
            }
            val run = rig.run(plans)
            assertTrue(rig.places.bodies.isEmpty() && run.calls == 0, "Nothing is missing, so nothing is asked")
            assertTrue(!run.usesEstimates && !run.allEstimated)
            assertEquals(DayOptimise.solve(plans, matrix), run.result, "The cached times are what is solved")
        }

    @Test
    fun onlyTheMissingPairsAreAsked() =
        runTest {
            val rig = Rig(this)
            val plans = movable(3)
            for (pair in DayOptimise.neededPairs(plans).filter { it.from == "p00" }) {
                rig.cached(plans[0], plans.first { it.id == pair.to }, 90)
            }
            val run = rig.run(plans)
            assertEquals(2, run.calls)
            assertEquals(
                listOf(point(1), point(2)),
                rig.places.bodies.map { fromOf(it) },
                "Nothing is asked from the origin that was cached",
            )
        }

    @Test
    fun aBatchIsOneCallOfUpToTenDestinations() =
        runTest {
            val rig = Rig(this)
            // 12 plans: each origin has 11 destinations, so a first chunk of 10 and a second of 1.
            rig.run(movable(12))
            assertEquals(12, rig.places.bodies.size, "Chunk-major: every origin's first chunk is sent before any second one")
            assertTrue(rig.places.bodies.all { it.getValue("to").jsonArray.size == 10 })
            assertEquals(
                12,
                rig.places.bodies
                    .map { fromOf(it) }
                    .toSet()
                    .size,
                "One call per origin",
            )
            // Each origin's destinations go nearest first.
            for (body in rig.places.bodies) {
                val from = fromOf(body)
                val meters = body.getValue("to").jsonArray.map { to -> TravelEstimate.meters(from, toPoint(to.jsonObject)) }
                assertEquals(meters.sorted(), meters, "Nearest first")
            }
        }

    @Test
    fun atMostTwelveCallsARun() =
        runTest {
            val directory = tempDirectory()
            val rig = Rig(this, directory = directory)
            val run = rig.run(movable(15)) // 15 origins x 2 chunks = 30 chunks
            assertEquals(MatrixPlan.MAX_CALLS, rig.places.bodies.size)
            assertEquals(12, run.calls)
            assertEquals(
                12,
                rig.places.bodies
                    .map { fromOf(it) }
                    .toSet()
                    .size,
                "Chunk-major: 12 origins' first chunks, not 6 origins' two",
            )
            assertEquals(12, recorded(directory).size, "Each call counts against the quota")
        }

    @Test
    fun fetchedTimesAreUsedAndTheRestIsEstimated() =
        runTest {
            val rig = Rig(this)
            val plans = movable(15)
            val run = rig.run(plans)
            assertTrue(run.usesEstimates, "The 18 chunks past the cap are estimates")
            assertFalse(run.allEstimated)
            assertEquals(plans.map { it.id }.toSet(), run.result.order.toSet())
            assertEquals(15, run.result.order.size)
        }

    @Test
    fun quotaRunningOutMidMatrixEstimatesTheRest() =
        runTest {
            val rig = Rig(this, perHour = 2)
            val plans = movable(4) // four chunks
            val run = rig.run(plans)
            assertEquals(2, rig.places.bodies.size, "Two calls fit the hour; the quota's wait is far past the deadline")
            assertEquals(2, run.calls)
            assertTrue(run.usesEstimates && !run.allEstimated)
            val again = rig.run(plans)
            assertEquals(0, again.calls, "The next run starts with the hour still full")
            assertEquals(2, rig.places.bodies.size)
        }

    @Test
    fun theQuotaAllowsAHundredAnHourAndFiveHundredADay() {
        val now = START
        val quota = TravelQuota(null)
        for (index in 0 until 99) quota.record(now - 3_000 + index)
        assertEquals(0, quota.waitMs(now), "99 in the hour: one more is allowed")
        quota.record(now - 2_000)
        assertEquals((now - 3_000 + 3_600 - now) * 1_000, quota.waitMs(now), "The 100th makes the oldest's hour the wait: 600 s")
        // The day: 500 spread over the last day, none in the last hour.
        val day = TravelQuota(null)
        for (index in 0 until 499) day.record(now - 80_000 + index * 10)
        assertEquals(0, day.waitMs(now), "499 in the day: one more is allowed")
        day.record(now - 7_200)
        assertEquals((now - 80_000 + 86_400 - now) * 1_000, day.waitMs(now), "500 in the day: wait until the oldest is a day old")
        assertEquals(0, day.waitMs(now + 86_400), "A day later every call has aged out")
    }

    @Test
    fun theQuotaIsKeptAcrossLaunches() {
        val directory = tempDirectory()
        val first = TravelQuota(directory, perHour = 2)
        first.record(START - 10)
        first.record(START - 5)
        first.save()
        assertTrue(File(directory, "travel-eta-quota-v1.json").isFile, "Kept in the cache folder as iOS keeps it")
        assertEquals(listOf(START - 10, START - 5), recorded(directory))
        val second = TravelQuota(directory, perHour = 2)
        assertEquals((START - 10 + 3_600 - START) * 1_000, second.waitMs(START))
        second.clear()
        assertEquals(0, TravelQuota(directory, perHour = 2).waitMs(START))
    }

    @Test
    fun theQuotaIsRecordedAndSavedBeforeEachSend() =
        runTest {
            val directory = tempDirectory()
            val rig = Rig(this, directory = directory)
            val seen = mutableListOf<Int>()
            rig.places.onCall = { seen += recorded(directory).size }
            rig.run(movable(3))
            assertEquals(listOf(1, 2, 3), seen, "The file already counts the call that is being sent")
        }

    @Test
    fun a429StopsAndEstimatesTheRest() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { ok("""{"seconds":300},{"seconds":300}""") }
            rig.places.script += { HttpResponse(429, """{"code":"rate_limited","retryAfter":120}""") }
            val plans = movable(3)
            val run = rig.run(plans)
            assertEquals(2, rig.places.bodies.size, "The 429 ended the run: the third chunk was never sent")
            assertTrue(run.usesEstimates)
            val paused = rig.run(plans)
            assertEquals(0, paused.calls, "Every eta call waits while the pause holds")
            rig.clock.advance(121_000)
            val after = rig.run(plans)
            assertTrue(after.calls > 0, "…and resumes when it ends")
        }

    @Test
    fun a422SkipsOnlyThatBatch() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { HttpResponse(422, """{"code":"invalid"}""") }
            val plans = movable(4)
            val run = rig.run(plans)
            assertEquals(4, rig.places.bodies.size, "The refused chunk is skipped and the other three are sent")
            assertTrue(run.usesEstimates && !run.allEstimated)
            assertEquals(600, rig.store.value(request(plans[1], plans[0]))?.seconds, "Later chunks were cached")
            assertNull(rig.store.value(request(plans[0], plans[1])), "The refused chunk was not")
        }

    @Test
    fun unconfiguredUsesEstimatesOnly() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { HttpResponse(503, """{"code":"maps_unconfigured","retryAfter":21600}""") }
            val plans = movable(4)
            val run = rig.run(plans)
            assertEquals(1, rig.places.bodies.size)
            assertTrue(run.allEstimated && run.usesEstimates)
            val again = rig.run(plans)
            assertTrue(again.calls == 0 && again.allEstimated, "The gate stays closed for what the server said")
            rig.clock.advance(21_601_000)
            assertTrue(rig.run(plans).calls > 0)
        }

    @Test
    fun anUnavailableServiceClosesTheGateButStillShowsWhatIsCached() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { HttpResponse(503, """{"code":"maps_unavailable","retryAfter":300}""") }
            val plans = movable(3)
            val cachedRequest = request(plans[2], plans[1])
            rig.cached(plans[2], plans[1], 77)
            val run = rig.run(plans)
            assertEquals(1, rig.places.bodies.size)
            assertTrue(run.usesEstimates && !run.allEstimated, "The cached pair is still a real time")
            assertEquals(0, rig.run(plans).calls)
            assertEquals(TravelValue(77, true), rig.store.value(cachedRequest), "Shown greyed while the service is paused")
        }

    @Test
    fun aClosedGateSendsNothingAndRecordsNothing() =
        runTest {
            val directory = tempDirectory()
            val clock = Clock()
            val gate = ServiceGate(InMemoryPreferenceStore(), "gate") { clock.wall }
            gate.close(600.0)
            val rig = Rig(this, directory = directory, gate = gate)
            val run = TravelMatrix.run(movable(4), ZoneOffset.UTC, rig.store)
            assertEquals(0, run.calls)
            assertTrue(rig.places.bodies.isEmpty() && run.allEstimated)
            assertFalse(File(directory, TravelQuota.FILE_NAME).exists(), "No call, no quota record")
        }

    @Test
    fun signedOutUsesEstimatesOnly() =
        runTest {
            val directory = tempDirectory()
            val rig = Rig(this, signedIn = false, directory = directory)
            val run = rig.run(movable(4))
            assertTrue(rig.places.bodies.isEmpty() && run.calls == 0)
            assertTrue(run.allEstimated && run.usesEstimates)
            assertFalse(File(directory, TravelQuota.FILE_NAME).exists(), "Nothing was spent")
        }

    @Test
    fun withoutAStoreTheRunIsEstimatesOnly() =
        runTest {
            val plans = movable(4)
            val run = TravelMatrix.run(plans, ZoneOffset.UTC, null)
            assertTrue(run.allEstimated && run.usesEstimates && run.calls == 0)
            assertEquals(DayOptimise.solve(plans, estimates(plans)), run.result)
        }

    @Test
    fun noRouteIsEstimated() =
        runTest {
            val rig = Rig(this)
            repeat(3) { rig.places.script += { ok("null,null") } }
            val plans = movable(3)
            val run = rig.run(plans)
            assertTrue(
                run.calls == 3 && run.allEstimated && run.usesEstimates,
                "Apple has no route, so every time is the straight-line one",
            )
            assertNull(rig.store.value(request(plans[0], plans[1])), "No route reads as nothing")
            val entry = rig.cache.entry(request(plans[0], plans[1]).key)
            assertTrue(entry != null && entry.seconds == null, "No route is cached as such")
            assertEquals(DayOptimise.solve(plans, estimates(plans)), run.result)
        }

    @Test
    fun aCachedNoRouteIsRefetched() =
        runTest {
            val rig = Rig(this)
            val plans = movable(3)
            for (pair in DayOptimise.neededPairs(plans)) {
                rig.cached(plans.first { it.id == pair.from }, plans.first { it.id == pair.to }, null)
            }
            val run = rig.run(plans)
            assertEquals(3, run.calls, "A cached no route is treated as missing")
            assertFalse(run.usesEstimates, "…and the refetched times are real")
        }

    @Test
    fun offlineStopsTheRun() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { throw IOException("offline") }
            val run = rig.run(movable(4))
            assertEquals(1, rig.places.bodies.size)
            assertTrue(run.allEstimated)
            assertTrue(rig.run(movable(4)).calls > 0, "Offline closes no gate: the next run tries again")
        }

    @Test
    fun aReplyOfTheWrongLengthIsAFailure() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { ok("""{"seconds":5}""") } // two were asked
            val run = rig.run(movable(3))
            assertEquals(1, rig.places.bodies.size)
            assertTrue(run.allEstimated)
        }

    @Test
    fun deadlineStopsFetching() =
        runTest {
            val rig = Rig(this, callMs = 6_000)
            val run = rig.run(movable(6)) // six chunks, each call takes 6 s
            assertEquals(3, rig.places.bodies.size, "Calls start at 0, 6 and 12 s; at 18 s the 15 s are gone")
            assertTrue(run.usesEstimates && !run.allEstimated)
        }

    @Test
    fun theBudgetStopsARunThatWouldWaitPastTheDeadline() =
        runTest {
            // 15 calls a minute: the 16th would wait about a minute, far past the 15 s deadline.
            val rig = Rig(this, budget = TravelBudget(limit = 1))
            val run = rig.run(movable(4))
            assertEquals(1, rig.places.bodies.size, "The second call would wait 60 s: estimated instead")
            assertTrue(run.usesEstimates)
            assertEquals(15, TravelBudget.DEFAULT_LIMIT)
        }

    @Test
    fun theBudgetIsWaitedForWhenTheDeadlineAllowsIt() =
        runTest {
            val rig = Rig(this, budget = TravelBudget(limit = 1))
            rig.run(movable(2))
            rig.clock.advance(50_000) // the minute's call is 10 s from free
            val before = rig.clock.ms
            val run = rig.run(movable(3))
            assertEquals(1, run.calls, "One call after waiting for the budget; the next would wait a minute")
            assertEquals(10_000, rig.clock.ms - before, "It slept the 10 s")
        }

    @Test
    fun aQuotaWaitInsideTheDeadlineIsWaitedForNotSkipped() =
        runTest {
            val directory = tempDirectory()
            val rig = Rig(this, perHour = 2, directory = directory)
            val now = rig.wall
            // The hour is full, and its two calls age out 3 s and 4 s from now: inside the 15 s the run has.
            rig.quota.record(now - 3_600 + 3)
            rig.quota.record(now - 3_600 + 4)
            val sentAt = mutableListOf<Long>()
            rig.places.onCall = { sentAt += rig.wall }
            val run = rig.run(movable(4))
            assertEquals(listOf(now + 3, now + 4), sentAt, "Each call waits until the hour has room; the third's wait is past the deadline")
            assertEquals(2, run.calls)
            assertTrue(run.usesEstimates)
            assertEquals(listOf(now + 3, now + 4), recorded(directory).takeLast(2), "Recorded at the moment each was sent")
        }

    @Test
    fun aRefusedQuotaSpendsNoBudget() =
        runTest {
            val budget = TravelBudget(limit = 1)
            val rig = Rig(this, perHour = 1, budget = budget)
            rig.quota.record(rig.wall - 10)
            val run = rig.run(movable(3))
            assertEquals(0, run.calls)
            assertEquals(0, budget.wait(rig.clock.ms), "The quota said no first, so the budget's call is still free")
        }

    @Test
    fun aRefusedQuotaDoesNotSleepForTheBudget() =
        runTest {
            val budget = TravelBudget(limit = 1)
            val rig = Rig(this, perHour = 1, budget = budget)
            budget.spend(rig.clock.ms)
            rig.clock.advance(50_000) // the budget is 10 s from free, which would fit the deadline
            rig.quota.record(rig.wall - 10) // but the quota is full for the hour
            val before = rig.clock.ms
            assertEquals(0, rig.run(movable(3)).calls)
            assertEquals(before, rig.clock.ms, "The quota said no before the budget was waited for")
        }

    @Test
    fun theElapsedDeadlineSpendsNothing() =
        runTest {
            val directory = tempDirectory()
            val budget = TravelBudget(limit = 1)
            val rig = Rig(this, budget = budget, directory = directory)
            val plans = movable(3)
            val batches = listOf(listOf(request(plans[0], plans[1])))
            assertEquals(emptyMap(), rig.store.fetchMatrix(batches, deadlineMs = rig.store.elapsedMs))
            assertEquals(0, rig.store.calls)
            assertEquals(0, budget.wait(rig.clock.ms))
            assertFalse(File(directory, TravelQuota.FILE_NAME).exists())
        }

    @Test
    fun aCancelledRunStopsAtTheNextChunk() =
        runTest {
            val rig = Rig(this)
            val job = arrayOfNulls<Job>(1)
            rig.places.onCall = { job[0]?.cancel() }
            job[0] = launch { rig.run(movable(4)) }
            job[0]?.join()
            assertEquals(1, rig.places.bodies.size)
        }

    @Test
    fun fetchMatrixReturnsWhatItFetchedByKey() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { ok("""{"seconds":421,"meters":500},null""") }
            val plans = movable(3)
            val a = request(plans[0], plans[1])
            val b = request(plans[0], plans[2])
            val fetched = rig.store.fetchMatrix(listOf(listOf(a, b)), rig.store.elapsedMs + 15_000)
            assertEquals(mapOf(a.key to 421L, b.key to null), fetched)
            assertEquals(1, rig.store.calls)
        }

    @Test
    fun fetchedTimesReachTheGapRows() =
        runTest {
            val rig = Rig(this)
            rig.places.script += { ok("""{"seconds":421,"meters":500},null""") }
            val plans = movable(3)
            val before = rig.store.revision.value
            rig.run(plans)
            assertEquals(TravelValue(421, false), rig.store.value(request(plans[0], plans[1])), "A gap row asks the same key")
            assertNull(rig.store.value(request(plans[0], plans[2])), "No route")
            assertTrue(rig.store.revision.value > before, "Views that read the store redraw")
        }

    @Test
    fun theRunnerSendsTheOriginsModeAndDeparture() =
        runTest {
            val rig = Rig(this)
            val plans = movable(2, TravelMode.DRIVE, START + 7_200)
            rig.run(plans)
            assertEquals(listOf("drive", "drive"), rig.places.bodies.map { it.getValue("mode").jsonPrimitive.content })
            assertEquals(
                listOf(Instant.ofEpochSecond(START + 7_200).toString()),
                rig.places.bodies
                    .map { it.getValue("departAt").jsonPrimitive.content }
                    .distinct(),
            )
        }

    @Test
    fun theMatrixIsSolvedFromWhatWasAnswered() =
        runTest {
            val rig = Rig(this)
            val plans = movable(3)
            val matrix = HashMap<OptimisePair, Long>()
            for (pair in DayOptimise.neededPairs(plans)) matrix[pair] = 600
            val run = rig.run(plans)
            assertEquals(DayOptimise.solve(plans, matrix), run.result)
            assertTrue(!run.usesEstimates && !run.allEstimated)
        }

    // Wire

    @Test
    fun etaRepliesParseLikeAndroid() {
        fun parse(
            status: Int,
            json: String,
            expected: Int = 2,
        ) = PlacesReply.etas(status, json, expected)
        assertEquals(
            EtaOutcome.Etas(listOf(PlacesEta(840, 1_100), null)),
            parse(200, """{"etas":[{"seconds":840,"meters":1100},null]}"""),
        )
        assertEquals(
            EtaOutcome.Etas(listOf(PlacesEta(60, null), PlacesEta(0, null))),
            parse(200, """{"etas":[{"seconds":60},{"seconds":0,"meters":-4}]}"""),
        )
        // Android reads an entry that is an object without a usable `seconds` as a bad reply (the whole reply fails); iOS's parser turns
        // that entry into "no route". The difference is pre-existing (PlacesReply.eta) and costs nothing: Apple's route gives null for no route.
        assertEquals(EtaOutcome.Failed, parse(200, """{"etas":[{"seconds":-1},{"seconds":1e9}]}"""), "Not a travel time")
        assertEquals(EtaOutcome.Failed, parse(200, """{"etas":[{"seconds":true},{"meters":5}]}"""))
        assertEquals(EtaOutcome.Failed, parse(200, """{"etas":[null]}"""), "One entry for two destinations")
        assertEquals(EtaOutcome.Failed, parse(200, """{"etas":[null,null,null]}"""))
        assertEquals(EtaOutcome.Failed, parse(200, """{"results":[]}"""))
        assertEquals(EtaOutcome.Failed, parse(200, "not json"))
        assertEquals(EtaOutcome.Failed, parse(500, """{"etas":[null,null]}"""))
        assertEquals(EtaOutcome.Failed, parse(404, ""))
        assertEquals(EtaOutcome.Invalid, parse(422, """{"code":"invalid"}"""))
        // 503: 60 s…6 h, 6 h when missing; `maps_unconfigured` is flagged.
        assertEquals(EtaOutcome.Unavailable(300.0, false), parse(503, """{"code":"maps_unavailable","retryAfter":300}"""))
        assertEquals(EtaOutcome.Unavailable(60.0, true), parse(503, """{"code":"maps_unconfigured","retryAfter":10}"""))
        assertEquals(EtaOutcome.Unavailable(21_600.0, false), parse(503, """{"retryAfter":99999}"""))
        assertEquals(EtaOutcome.Unavailable(21_600.0, false), parse(503, ""))
        // 429: 60 s…24 h, 60 s when missing.
        assertEquals(EtaOutcome.RetryAfter(120.0), parse(429, """{"code":"rate_limited","retryAfter":120}"""))
        assertEquals(EtaOutcome.RetryAfter(60.0), parse(429, """{"retryAfter":5}"""))
        assertEquals(EtaOutcome.RetryAfter(86_400.0), parse(429, """{"retryAfter":999999}"""))
        assertEquals(EtaOutcome.RetryAfter(60.0), parse(429, ""))
    }

    @Test
    fun theEtaBodyIsAndroidsEtaBody() {
        val body = PlacesReply.etaBody(51.5 to -0.1, listOf(51.6 to -0.2), "walk", null)
        assertEquals(setOf("op", "from", "to", "mode"), body.keys, "No departAt for a walk")
        assertEquals("eta", body.getValue("op").jsonPrimitive.content)
        assertEquals(coordinates(TravelPoint(51.5, -0.1)), body.getValue("from"))
        assertEquals(JsonArray(listOf(coordinates(TravelPoint(51.6, -0.2)))), body.getValue("to"))
    }

    @Test
    fun departAtIsSentOnlyForAFutureDriveOrTransit() =
        runTest {
            val day = 86_400L
            val rig = Rig(this)

            suspend fun departAt(
                mode: TravelMode,
                departure: Long?,
            ): String? {
                val from = TravelPoint(51.5, -0.1)
                val to = TravelPoint(51.6, -0.1)
                val request = TravelRequest("k${rig.places.bodies.size}", from, to, mode, departure)
                rig.store.fetchMatrix(listOf(listOf(request)), rig.store.elapsedMs + 15_000)
                return rig.places.bodies
                    .last()["departAt"]
                    ?.jsonPrimitive
                    ?.content
            }
            val now = START
            assertNull(departAt(TravelMode.WALK, now + 3_600), "A walk takes as long at any hour")
            assertNull(departAt(TravelMode.DRIVE, null))
            assertNull(departAt(TravelMode.DRIVE, now - 1), "In the past")
            assertNull(departAt(TravelMode.DRIVE, now), "Not after now")
            assertEquals("2027-01-15T08:00:01Z", departAt(TravelMode.TRANSIT, now + 1))
            assertEquals("2028-01-15T08:00:00Z", departAt(TravelMode.DRIVE, now + 365 * day), "365 days ahead still goes")
            assertNull(departAt(TravelMode.DRIVE, now + 365 * day + 1))
            assertEquals("2027-01-15T09:00:00Z", departAt(TravelMode.DRIVE, now + 3_600))
        }

    // Apply and Undo

    /** A London day as the seed has it: a timed hotel breakfast, then three untimed plans in a deliberately bad order. */
    private class Day {
        val zone: ZoneId = ZoneId.of("Europe/London")
        val stopId: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000a0")

        fun item(
            n: Int,
            name: String,
            minute: Int?,
            order: Int,
            lat: Double,
            lng: Double,
        ) = ListItem(
            id = UUID.fromString("00000000-0000-4000-8000-00000000000$n"),
            name = name,
            sortOrder = order,
            dayDate = DAY,
            startAt = minute?.let { TripTime.instant(DAY, it, zone) },
            durationMinutes = minute?.let { 60 },
            place = Place(name, "London", lat, lng, null, "Europe/London"),
        )

        val hotel = item(1, "Hotel breakfast", 480, 0, 51.5117, -0.124)
        val tate = item(2, "Tate Modern", null, 1, 51.5076, -0.0994)
        val museum = item(3, "Natural History Museum", null, 2, 51.4967, -0.1764)
        val paul = item(4, "St Paul's Cathedral", null, 3, 51.5138, -0.0984)
        val items = listOf(hotel, tate, museum, paul)

        fun plans(of: List<ListItem> = items) = OptimiseEdits.plans(of, DAY, TravelMode.WALK)

        fun names(of: List<ListItem>) = TripPlanEdits.plans(of, DAY).map { it.name }

        fun id(item: ListItem) = item.id.toString()

        /** The run the straight-line estimates give (what a signed-out person sees). */
        fun run(of: List<ListItem> = items): MatrixRun {
            val plans = plans(of)
            return MatrixRun(plans, DayOptimise.solve(plans, estimates(plans)), usesEstimates = true, allEstimated = true, calls = 0)
        }
    }

    @Test
    fun theSeededDayReadsAsOneFixedPlanAndThreeMovableOnes() {
        val day = Day()
        assertEquals(listOf("Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral"), day.names(day.items))
        assertTrue(DayOptimise.isEligible(day.plans()))
        assertEquals(listOf(false, true, true, true), day.plans().map(DayOptimise::isMovable))
        val run = day.run()
        assertTrue(DayOptimise.isWorthApplying(run.result), "Saves ${run.result.saved} s")
        assertEquals(day.id(day.hotel), run.result.order.first(), "The timed plan holds its place")
    }

    @Test
    fun applyWritesOnlyChangedSortOrders() {
        val day = Day()
        val run = day.run()
        val order = run.result.order
        val expected =
            order
                .withIndex()
                .filter { (index, id) ->
                    day.items.first { day.id(it) == id }.sortOrder != index
                }.map { it.value }
                .sorted()
        assertTrue(expected.isNotEmpty())
        val outcome = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(run, day.stopId, DAY, day.items, TravelMode.WALK))
        assertEquals(expected, outcome.written, "Only plans whose sort order changed are written")
        assertFalse(day.id(day.hotel) in outcome.written, "The fixed plan is never written")
        assertEquals(run.result.saved, outcome.undo.saved)
        assertEquals(DAY, outcome.undo.day)
        assertEquals(day.stopId, outcome.undo.stopId)
        assertEquals(order.toSet(), outcome.undo.sortOrders.keys, "Undo keeps the old sort order of every plan on the day")
        assertEquals(order, TripPlanEdits.plans(outcome.items, DAY).map { day.id(it) }, "The day reads in the new order")
        assertEquals(day.items.map { it.startAt }, outcome.items.map { it.startAt }, "Times are not touched")
    }

    @Test
    fun applyingTheOrderTheDayAlreadyHasWritesNothing() {
        val day = Day()
        val run = day.run().let { it.copy(result = it.result.copy(order = TripPlanEdits.plans(day.items, DAY).map(day::id))) }
        val outcome = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(run, day.stopId, DAY, day.items, TravelMode.WALK))
        assertTrue(outcome.written.isEmpty())
        assertEquals(day.items, outcome.items)
    }

    @Test
    fun undoRestoresTheOrder() {
        val day = Day()
        val before = day.names(day.items)
        val run = day.run()
        val applied = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(run, day.stopId, DAY, day.items, TravelMode.WALK))
        assertNotEquals(before, day.names(applied.items))
        val (restored, written) = OptimiseEdits.undo(applied.undo, applied.items)
        assertEquals(applied.written, written, "Undo writes back exactly what Apply wrote")
        assertEquals(before, day.names(restored))
        assertEquals(day.items.map { it.sortOrder }, restored.map { it.sortOrder })
    }

    @Test
    fun undoNormalisesTheDayAfterRestoring() {
        val day = Day()
        val applied = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(day.run(), day.stopId, DAY, day.items, TravelMode.WALK))
        // A plan was added meanwhile, at the end with a sort order far past the others.
        val added = day.item(5, "Borough Market", null, 99, 51.505, -0.091)
        val (restored, _) = OptimiseEdits.undo(applied.undo, applied.items + added)
        assertEquals(listOf(0, 1, 2, 3, 4), TripPlanEdits.plans(restored, DAY).map { it.sortOrder }, "Normalised: no gaps")
    }

    @Test
    fun undoLeavesAPlanThatLeftTheDay() {
        val day = Day()
        val applied = assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(day.run(), day.stopId, DAY, day.items, TravelMode.WALK))
        val moved = applied.items.first { it.id.toString() in applied.written }
        val away = applied.items.map { if (it.id == moved.id) it.copy(dayDate = "2026-06-03", sortOrder = 99) else it }
        val (restored, written) = OptimiseEdits.undo(applied.undo, away)
        assertFalse(moved.id.toString() in written, "A plan that is no longer on the day is not touched")
        assertEquals(99, restored.first { it.id == moved.id }.sortOrder)
        assertEquals("2026-06-03", restored.first { it.id == moved.id }.dayDate)
    }

    @Test
    fun applyRefusesWhenTheDayChanged() {
        val day = Day()

        // A plan arrived: the movable set differs.
        var run = day.run()
        val arrival = day.item(5, "Borough Market", null, 4, 51.505, -0.091)
        assertEquals(OptimiseEdits.Outcome.DayChanged, OptimiseEdits.apply(run, day.stopId, DAY, day.items + arrival, TravelMode.WALK))

        // A movable plan was done meanwhile: it is fixed now.
        val done = day.items.map { if (it.id == day.tate.id) it.copy(isChecked = true) else it }
        assertEquals(OptimiseEdits.Outcome.DayChanged, OptimiseEdits.apply(run, day.stopId, DAY, done, TravelMode.WALK))

        // Two timed plans swapped places: a fixed plan's index differs.
        val lunch = day.item(6, "Lunch", 720, 4, 51.51, -0.12)
        val withLunch = day.items + lunch
        run = day.run(withLunch)
        val earlier = withLunch.map { if (it.id == lunch.id) it.copy(startAt = TripTime.instant(DAY, 420, day.zone)) else it }
        assertEquals(OptimiseEdits.Outcome.DayChanged, OptimiseEdits.apply(run, day.stopId, DAY, earlier, TravelMode.WALK))

        // And the same day, unchanged, is applied.
        assertIs<OptimiseEdits.Outcome.Applied>(OptimiseEdits.apply(run, day.stopId, DAY, withLunch, TravelMode.WALK))
    }

    @Test
    fun theDayIsOnlyEligibleWithTwoToTwentyMovablePlans() {
        val day = Day()
        assertTrue(DayOptimise.isEligible(day.plans()))
        val fewer =
            day.items.map {
                when (it.id) {
                    day.tate.id -> it.copy(isChecked = true)
                    day.museum.id -> it.copy(crossedOutAt = Instant.ofEpochSecond(START))
                    else -> it
                }
            }
        assertFalse(DayOptimise.isEligible(day.plans(fewer)), "One movable plan left")
    }

    // Helpers

    private fun tempDirectory(): File = Files.createTempDirectory("eta-quota").toFile().also { it.deleteOnExit() }

    private fun toPoint(json: JsonObject) =
        TravelPoint(
            json
                .getValue("lat")
                .jsonPrimitive.content
                .toDouble(),
            json
                .getValue("lng")
                .jsonPrimitive.content
                .toDouble(),
        )

    private fun fromOf(body: JsonObject): TravelPoint =
        body.getValue("from").jsonObject.let {
            TravelPoint(
                it
                    .getValue("lat")
                    .jsonPrimitive.content
                    .toDouble(),
                it
                    .getValue("lng")
                    .jsonPrimitive.content
                    .toDouble(),
            )
        }

    private companion object {
        const val START = 1_800_000_000L // 2027-01-15T08:00:00Z
        const val DAY = "2026-06-02"

        fun point(n: Int) = TravelPoint(51.5 + n * 0.002, -0.1 + (n % 3) * 0.001)

        fun coordinates(point: TravelPoint): JsonObject =
            JsonObject(
                mapOf(
                    "lat" to JsonPrimitive(point.lat),
                    "lng" to JsonPrimitive(point.lng),
                ),
            )

        fun estimates(plans: List<OptimisePlan>): Map<OptimisePair, Long> =
            DayOptimise.neededPairs(plans).associateWith { pair ->
                val from = plans.first { it.id == pair.from }
                TravelEstimate.seconds(checkNotNull(from.point), checkNotNull(plans.first { it.id == pair.to }.point), from.mode)
            }

        fun ok(etas: String) = HttpResponse(200, """{"etas":[$etas]}""")

        /** k untimed plans with places, p00, p01, …: all movable. */
        fun movable(
            k: Int,
            mode: TravelMode = TravelMode.WALK,
            end: Long? = null,
        ): List<OptimisePlan> =
            (0 until k).map { OptimisePlan("p%02d".format(it), point(it), null, end, checked = false, crossedOut = false, mode = mode) }

        fun request(
            from: OptimisePlan,
            to: OptimisePlan,
        ): TravelRequest = TravelRequests.of(checkNotNull(from.point), checkNotNull(to.point), from.mode, from.end, ZoneOffset.UTC)
    }
}
