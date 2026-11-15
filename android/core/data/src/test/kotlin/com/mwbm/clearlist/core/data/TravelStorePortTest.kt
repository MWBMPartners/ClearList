package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TravelBudget
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import com.mwbm.clearlist.core.featureslogic.TravelRequest
import com.mwbm.clearlist.core.featureslogic.TravelRequests
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Three more of iOS `TravelStoreTests` (ClearlistTests/TravelTests.swift), under iOS's names, over [TravelStoreTest]'s fake clock and fake
 * `places` client: a request taken back before its dwell is never fetched; a server's back-off overrides the doubling, and an hour earlier
 * stands in greyed; the cache file can be wiped. (The `eta` call is the server's `places` function, whose 429 `retryAfter` is 60 s or more,
 * API_CONTRACT §3.15: iOS's 7-second MapKit back-off is a 90-second one here; iOS's file protection class has no Android counterpart.)
 */
class TravelStorePortTest {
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
    fun aRequestTakenBackBeforeItsDwellIsNeverFetched() =
        runTest {
            val f = Fixture(this)
            val a = request(1, TravelMode.WALK, null)
            val b = request(2, TravelMode.WALK, null)
            f.store.want("s", a)
            f.store.want("t", b)
            f.store.unwant("s", a) // its row scrolled off
            f.store.unwant("t", request(3, TravelMode.WALK, null)) // some other request: slot t keeps b
            f.store.settle()
            val first =
                f.places.bodies
                    .single()
                    .getValue("to")
                    .jsonArray
            assertEquals(1, first.size, "Only b is fetched")
            assertEquals(
                51.52,
                first
                    .single()
                    .jsonObject
                    .getValue("lat")
                    .jsonPrimitive.content
                    .toDouble(),
                1e-9,
            )
            // A slot that has since asked for something else is not emptied by the old row's goodbye.
            f.store.want("u", a)
            f.store.want("u", request(4, TravelMode.DRIVE))
            f.store.unwant("u", a)
            f.store.settle()
            assertEquals(listOf("walk", "drive"), f.places.bodies.map { it.getValue("mode").jsonPrimitive.content })
        }

    @Test
    fun aServerBackoffOverridesTheDoublingAndEarlierHoursAreShownGreyed() =
        runTest {
            val f = Fixture(this)
            f.places.script += { HttpResponse(429, """{"error":"x","code":"rate_limited","retryAfter":90}""") }
            val r = request(0, TravelMode.DRIVE)
            val started = f.clock.ms
            f.store.want("s", r)
            f.store.settle()
            val waited = f.clock.ms - started
            assertTrue(waited >= 91_000 && waited < 150_000, "1 s debounce plus the 90 s the service asked for, not the 30 s doubling")
            // The same trip an hour later has no entry of its own yet: the old answer shows, greyed.
            val later = request(0, TravelMode.DRIVE, departure + 3_600)
            assertTrue(later.key != r.key)
            assertEquals(TravelValue(840, true), f.store.value(later))
            assertNull(f.store.value(request(5, TravelMode.DRIVE, departure + 7_200)), "Other places have nothing to fall back on")
        }

    @Test
    fun theCacheFileIsProtectedAndCanBeWiped() =
        runTest {
            val directory = Files.createTempDirectory("travel").toFile()
            try {
                val f = Fixture(this, directory = directory)
                val r = request()
                f.store.want("s", r)
                f.store.settle()
                val file = File(directory, TravelCache.FILE_NAME)
                assertTrue(file.isFile)
                f.store.clear()
                assertFalse(file.exists())
                assertNull(f.store.value(r))
            } finally {
                directory.deleteRecursively()
            }
        }
}
