package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.PackingWeather
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.featureslogic.WeatherStripContent
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.model.WeatherHour
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.WeatherOutcome
import com.mwbm.clearlist.core.network.WeatherReply
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

private const val LIGHT_MARK = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png"
private const val DARK_MARK = "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png"
private const val LEGAL = "https://weatherkit.apple.com/legal-attribution.html"
private const val ATTRIBUTION_JSON =
    """"attribution":{"serviceName":"Apple Weather","logoLight":"$LIGHT_MARK","logoDark":"$DARK_MARK","legalURL":"$LEGAL"}"""
private val apple = WeatherAttribution("Apple Weather", LIGHT_MARK, DARK_MARK, LEGAL)
private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D)

/** 7 November 2026, 10:00 in London and 11:00 in Barcelona (WeatherTests.swift:30-33). */
private val start = Instant.parse("2026-11-07T10:00:00Z")
private val barcelona = WeatherRequest(41.4, 2.17, "Europe/Madrid", "2026-11-07", "2026-11-10")

private fun day(
    date: String,
    condition: String = "PartlyCloudy",
    high: Double = 18.4,
    low: Double = 11.0,
    rain: Int = 20,
) = """{"date":"$date","kind":"forecast","condition":"$condition","highC":$high,"lowC":$low,"precipChance":$rain}"""

private fun typical(
    date: String,
    condition: String = "Clear",
) = """{"date":"$date","kind":"typical","condition":"$condition","highC":16.0,"lowC":9.0,"precipChance":30,"samples":3}"""

private fun daysReply(
    days: List<String>,
    expiresIn: Int = 10_800,
) = """{"tz":"Europe/Madrid","days":[${days.joinToString(",")}],$ATTRIBUTION_JSON,"expiresIn":$expiresIn}"""

/**
 * The weather store's gates, backoffs and caches, and Apple's mark (holiday plan M4,
 * docs/plans/designs/M4-places-weather.md §4.3 and Addendum 3): ports of iOS `WeatherTests`
 * (ClearlistTests/WeatherTests.swift:321-678), on virtual time. The weather function is a stub; the cache is a
 * temporary folder.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WeatherStoreTest {
    /** The weather function, stubbed: replies in order (the last repeats), or a thrown error (WeatherTests.swift:55-74). */
    private class Stub {
        var now: Instant = start
        var replies: MutableList<Pair<Int, String>> = mutableListOf(200 to daysReply(listOf(day("2026-11-07"))))
        val bodies = mutableListOf<JsonObject>()
        var offline = false
        var delay = kotlin.time.Duration.ZERO
        val calls: Int get() = bodies.size
        val prefs = InMemoryPreferenceStore()
        var markData: ByteArray? = png
        val markUrls = mutableListOf<String>()

        fun store(
            scope: TestScope,
            signedIn: Boolean = true,
            directory: File? = null,
        ): WeatherStore =
            WeatherStore(
                scope = scope.backgroundScope,
                fetch = { body ->
                    bodies += body
                    if (delay > kotlin.time.Duration.ZERO) delay(delay)
                    if (offline) throw IOException("The Internet connection appears to be offline.")
                    val reply = if (replies.size > 1) replies.removeAt(0) else replies[0]
                    HttpResponse(reply.first, reply.second)
                },
                isSignedIn = { signedIn },
                gate = ServiceGate(prefs, WeatherStore.GATE_KEY) { now },
                cache = directory?.let(::WeatherCache),
                markFetch = { url ->
                    markUrls += url
                    markData
                },
                clock = { now },
                language = { "en-GB" },
                io = UnconfinedTestDispatcher(scope.testScheduler),
            )

        fun advance(seconds: Long) {
            now = now.plusSeconds(seconds)
        }
    }

    private val directories = mutableListOf<File>()

    private fun temporaryDirectory(): File = Files.createTempDirectory("weather-tests").toFile().also { directories += it }

    @AfterTest
    fun cleanUp() {
        directories.forEach { it.deleteRecursively() }
    }

    /** Port of iOS `WeatherTests.unconfiguredWeatherIsHiddenAndNotAskedAgainUntilRetryAfter` (WeatherTests.swift:323-344). */
    @Test
    fun `unconfigured weather is hidden and not asked again until retry after`() =
        runTest {
            val stub = Stub()
            stub.replies =
                mutableListOf(503 to """{"error":"Weather isn't available yet.","code":"weather_unconfigured","retryAfter":21600}""")
            val store = stub.store(this)
            assertTrue(store.isAvailable)
            store.load(barcelona)
            assertEquals(1, stub.calls)
            assertEquals(start.epochSecond + 21_600.0, stub.prefs.getString(WeatherStore.GATE_KEY)?.toDouble())
            assertFalse(store.isAvailable)
            store.load(barcelona)
            store.load(WeatherRequest(51.51, -0.13, null, "2026-11-08", "2026-11-08"))
            assertNull(store.hours(barcelona, "2026-11-07"))
            assertEquals(1, stub.calls)
            assertNull(WeatherStripContent.days(store.forecast(barcelona), hasMark = true, today = "2026-11-07"))
            // A new store on the same device keeps the gate.
            assertFalse(stub.store(this).isAvailable)
            stub.advance(21_601)
            assertTrue(store.isAvailable)
            store.load(barcelona)
            assertEquals(2, stub.calls)
        }

    /** Port of iOS `WeatherTests.aShortUnavailableHidesTheStripOnlyForItsRetryAfter` (WeatherTests.swift:346-358). */
    @Test
    fun `a short unavailable hides the strip only for its retry after`() =
        runTest {
            val stub = Stub()
            stub.replies =
                mutableListOf(503 to """{"code":"weather_unavailable","retryAfter":120}""", 200 to daysReply(listOf(day("2026-11-07"))))
            val store = stub.store(this)
            store.load(barcelona)
            stub.advance(119)
            store.load(barcelona)
            assertEquals(1, stub.calls)
            stub.advance(2)
            store.load(barcelona)
            assertEquals(2, stub.calls)
            assertEquals(1, store.forecast(barcelona)?.days?.size)
        }

    /** Port of iOS `WeatherTests.rateLimitAndFailuresBackOff` (WeatherTests.swift:360-396). */
    @Test
    fun `rate limit and failures back off`() =
        runTest {
            val stub = Stub()
            stub.replies =
                mutableListOf(
                    429 to """{"code":"rate_limited","retryAfter":600}""",
                    500 to """{"code":"upstream_failed"}""",
                    200 to daysReply(listOf(day("2026-11-07"))),
                )
            val store = stub.store(this)
            val london = WeatherRequest(51.51, -0.13, "Europe/London", "2026-11-07", "2026-11-07")
            store.load(barcelona)
            assertEquals(1, stub.calls)
            // The account's limit holds every request.
            store.load(london)
            stub.advance(599)
            store.load(barcelona)
            assertEquals(1, stub.calls)
            assertTrue(store.isAvailable) // a rate limit isn't the gate
            stub.advance(2)
            store.load(barcelona) // 500: this request backs off 5 minutes
            assertEquals(2, stub.calls)
            store.load(barcelona)
            assertEquals(2, stub.calls)
            store.load(london) // another request isn't held by it
            assertEquals(3, stub.calls)
            stub.advance(301)
            store.load(barcelona)
            assertEquals(4, stub.calls)
            assertNotNull(store.forecast(barcelona))

            // Offline: 5 minutes too.
            stub.offline = true
            val tokyo = WeatherRequest(35.68, 139.65, "Asia/Tokyo", "2026-11-08", "2026-11-08")
            store.load(tokyo)
            store.load(tokyo)
            assertEquals(5, stub.calls)
            stub.offline = false
            stub.advance(301)
            store.load(tokyo)
            assertEquals(6, stub.calls)
        }

    /** Port of iOS `WeatherTests.signedOutDevicesNeverAskForWeather` (WeatherTests.swift:398-412). */
    @Test
    fun `signed-out devices never ask for weather`() =
        runTest {
            val stub = Stub()
            val directory = temporaryDirectory()
            // A forecast cached while signed in…
            stub.store(this, directory = directory).load(barcelona)
            assertEquals(1, stub.calls)
            // …isn't read, shown or refreshed signed out.
            val store = stub.store(this, signedIn = false, directory = directory)
            store.load(barcelona)
            assertNull(store.hours(barcelona, "2026-11-07"))
            assertNull(store.forecast(barcelona))
            assertEquals(1, stub.calls)
        }

    /** Port of iOS `WeatherTests.concurrentLoadsFetchOnce` (WeatherTests.swift:414-425). */
    @Test
    fun `concurrent loads fetch once`() =
        runTest {
            val stub = Stub()
            stub.delay = 50.milliseconds
            val store = stub.store(this)
            List(3) { async { store.load(barcelona) } }.awaitAll()
            assertEquals(1, stub.calls)
            assertEquals(listOf("2026-11-07"), store.forecast(barcelona)?.days?.map { it.date })
            assertEquals(JsonPrimitive("2026-11-07"), stub.bodies.first()["from"])
        }

    /** Port of iOS `WeatherTests.forecastsAreFreshForTheirExpiryAndShownForTwoDays` (WeatherTests.swift:427-453). */
    @Test
    fun `forecasts are fresh for their expiry and shown for two days`() =
        runTest {
            val stub = Stub()
            stub.replies =
                mutableListOf(200 to daysReply(listOf(day("2026-11-07"), day("2026-11-08"), day("2026-11-10")), expiresIn = 3600))
            val store = stub.store(this)
            assertNull(store.forecast(barcelona))
            store.load(barcelona)
            assertEquals(1, stub.calls)
            stub.advance(3599)
            store.load(barcelona)
            assertEquals(1, stub.calls)
            stub.advance(1)
            store.load(barcelona) // stale: asked again
            assertEquals(2, stub.calls)
            val fetched = stub.now

            // Offline from here: the last forecast keeps showing for 48 hours, without past days.
            stub.offline = true
            stub.advance(14 * 3600) // 8 November, 02:00 in Barcelona
            store.load(barcelona)
            assertEquals(3, stub.calls)
            assertEquals(listOf("2026-11-08", "2026-11-10"), store.forecast(barcelona)?.days?.map { it.date })
            assertEquals("2026-11-08", store.today(barcelona))
            stub.now = fetched.plusSeconds(48 * 3600 - 1)
            assertNotNull(store.forecast(barcelona))
            stub.now = fetched.plusSeconds(48 * 3600)
            assertNull(store.forecast(barcelona))
        }

    /** Port of iOS `WeatherTests.diskCacheRoundTripsAndPrunes` (WeatherTests.swift:455-500); pins the file names' SHA-256. */
    @Test
    fun `disk cache round trips and prunes`() =
        runTest {
            val directory = temporaryDirectory()
            val cache = WeatherCache(directory)
            val forecast =
                WeatherForecast(
                    "Europe/Madrid",
                    listOf(
                        WeatherDay(date = "2026-11-07", condition = "Clear", highC = 20.0, lowC = 12.0, precipChance = 0, hours = true),
                        WeatherDay(
                            date = "2026-12-02",
                            isTypical = true,
                            condition = "Rain",
                            highC = 14.0,
                            lowC = 7.0,
                            precipChance = 67,
                            samples = 3,
                        ),
                    ),
                    apple,
                    10_800,
                )
            val entry = WeatherCache.Entry.of(barcelona.cacheKey, start.plusMillis(600), forecast)
            cache.write(entry)
            assertEquals(entry, cache.read(barcelona.cacheKey))
            assertNull(cache.read("another key"))
            assertEquals(start, entry.fetchedInstant)

            // The file is the reply's JSON (iOS writes the same).
            val file = SyncJson.parseToJsonElement(cache.file(barcelona.cacheKey).readText()).jsonObject
            assertEquals(1, file["v"]?.jsonPrimitive?.content?.toInt())
            assertEquals(barcelona.cacheKey, file["key"]?.jsonPrimitive?.content)
            val days = file["forecast"]!!.jsonObject["days"]!!.jsonArray
            assertEquals(listOf("forecast", "typical"), days.map { it.jsonObject["kind"]?.jsonPrimitive?.content })
            assertEquals(WeatherCache.hash(barcelona.cacheKey) + ".json", cache.file(barcelona.cacheKey).name)
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", WeatherCache.hash("abc"))

            // A store reads the file before asking: a fresh one needs no call.
            val stub = Stub()
            stub.now = start.plusSeconds(60)
            val store = stub.store(this, directory = directory)
            store.load(barcelona)
            assertEquals(0, stub.calls)
            assertEquals(2, store.forecast(barcelona)?.days?.size)

            // A file whose attribution isn't Apple's is refused.
            cache.write(
                entry.copy(
                    key = "tampered",
                    forecast = forecast.copy(attribution = apple.copy(logoLight = "https://evil.test/assets/branding/x.png")),
                ),
            )
            assertNull(cache.read("tampered"))

            // At most `limit` entries, the oldest pruned first; marks aren't counted.
            cache.writeMark(png, LIGHT_MARK)
            for (n in 0 until 5) cache.write(WeatherCache.Entry.of("k$n", start.plusSeconds(n * 60L), forecast), limit = 3)
            assertEquals(listOf(2, 3, 4), (0 until 5).filter { cache.read("k$it") != null })
            assertContentEquals(png, cache.readMark(LIGHT_MARK)?.first)
        }

    /** Port of iOS `WeatherTests.hoursAreAskedForOneDayAndKeptForThreeHours` (WeatherTests.swift:502-530). */
    @Test
    fun `hours are asked for one day and kept for three hours`() =
        runTest {
            val hours =
                """{"tz":"Europe/Madrid","date":"2026-11-08","hours":[""" +
                    """{"time":"2026-11-08T08:00:00Z","condition":"Rain","tempC":12.3,"precipChance":60,"night":false},""" +
                    """{"time":"later","condition":"Rain","tempC":12.3,"precipChance":60,"night":false},""" +
                    """{"time":"2026-11-08T09:00:00Z","condition":"Rain","tempC":212,"precipChance":60,"night":false},""" +
                    """{"time":"2026-11-08T05:00:00Z","condition":"Clear","tempC":9,"precipChance":0,"night":true}],$ATTRIBUTION_JSON}"""
            val reply = assertIs<WeatherOutcome.Hours>(WeatherReply.hours(200, hours))
            assertEquals(
                listOf(
                    WeatherHour(Instant.parse("2026-11-08T05:00:00Z"), "Clear", 9.0, 0, true),
                    WeatherHour(Instant.parse("2026-11-08T08:00:00Z"), "Rain", 12.3, 60, false),
                ),
                reply.hours,
            )
            assertEquals(apple, reply.attribution)

            val stub = Stub()
            stub.replies = mutableListOf(200 to hours)
            val store = stub.store(this)
            assertEquals(2, store.hours(barcelona, "2026-11-08")?.size)
            assertEquals(JsonPrimitive("hours"), stub.bodies.first()["op"])
            assertEquals(JsonPrimitive("2026-11-08"), stub.bodies.first()["date"])
            assertEquals(JsonPrimitive("Europe/Madrid"), stub.bodies.first()["tz"])
            stub.advance(3 * 3600 - 1)
            assertEquals(2, store.hours(barcelona, "2026-11-08")?.size)
            assertEquals(1, stub.calls)
            stub.advance(1)
            store.hours(barcelona, "2026-11-08")
            assertEquals(2, stub.calls)
        }

    /** Port of iOS `WeatherTests.marksLoadOnlyFromApplesBrandingPath` (WeatherTests.swift:544-601), the store's half. */
    @Test
    fun `marks load only from Apple's branding path`() =
        runTest {
            val directory = temporaryDirectory()
            val stub = Stub()
            val store = stub.store(this, directory = directory)
            // Never a request for a URL outside the path.
            val forged =
                WeatherAttribution(
                    "Apple Weather",
                    "https://evil.test/assets/branding/x.png",
                    "https://weatherkit.apple.com/assets/branding/../x.png",
                    LEGAL,
                )
            store.loadMark(forged, dark = false)
            store.loadMark(forged, dark = true)
            assertTrue(stub.markUrls.isEmpty())
            assertNull(store.mark(forged, dark = false))
            // One request for each mark, kept in memory and on disk.
            store.loadMark(apple, dark = false)
            store.loadMark(apple, dark = false)
            assertEquals(listOf(LIGHT_MARK), stub.markUrls)
            assertContentEquals(png, store.mark(apple, dark = false))
            assertNull(store.mark(apple, dark = true))
            assertContentEquals(png, WeatherCache(directory).readMark(LIGHT_MARK)?.first)
            // Refreshed after 30 days; the stored one shows meanwhile.
            stub.now = stub.now.plus(Duration.ofDays(30))
            store.loadMark(apple, dark = false)
            assertEquals(2, stub.markUrls.size)
            // Something that isn't a PNG is never kept.
            stub.markData = "<svg/>".toByteArray()
            store.loadMark(apple, dark = true)
            assertNull(store.mark(apple, dark = true))
            store.loadMark(apple, dark = true)
            assertEquals(3, stub.markUrls.size) // and backs off
            assertNull(WeatherCache(directory).readMark(DARK_MARK))
        }

    /** Port of iOS `WeatherTests.aPackingListsChipsFollowItsPlacesForecast` (WeatherTests.swift:661-678). */
    @Test
    fun `a packing list's chips follow its place's forecast`() =
        runTest {
            var list =
                ClearList(name = "Barcelona", listType = ListType.PACKING).copy(
                    eventDate = Instant.parse("2026-11-20T09:00:00Z"),
                    place = Place(name = "Barcelona", latitude = 41.3874, longitude = 2.1686, timeZoneId = "Europe/Madrid"),
                    eventPlace = "Barcelona",
                )
            val request = assertNotNull(WeatherRequest.forList(list, start))
            val stub = Stub()
            stub.replies = mutableListOf(200 to daysReply(listOf(day("2026-11-20", high = 31.0, rain = 60))))
            val store = stub.store(this)

            // What the list screen passes as the chips' override: the forecast the store already has (it never loads).
            fun suggestions(list: ClearList) =
                WeatherRequest.forList(list, start)?.let { PackingWeather.suggestions(list.listType, store.forecast(it)?.days) }

            assertNull(suggestions(list)) // nothing loaded: nothing changes
            store.load(request)
            val override = assertNotNull(suggestions(list))
            val tropicalAndWet =
                listOf(WeatherDay(date = "2026-11-20", condition = "PartlyCloudy", highC = 31.0, lowC = 11.0, precipChance = 60))
            assertEquals(PackingWeather.suggestions(ListType.PACKING, tropicalAndWet), override)
            assertEquals("Sunscreen", override.first().name)
            assertEquals(PackingWeather.RAIN_ITEMS, override.takeLast(2).map { it.name })
            assertNull(suggestions(list.copy(listType = ListType.GROCERY)))
            list = list.copy(eventPlace = "Barcelona, Spain") // an older build's edit: no place, no weather
            assertNull(suggestions(list))
        }

    // Offline: retention and "Updated" (M9b §3.5)

    /** Forecast days on the 7th and 9th, typical days on the 20th and 25th, fetched at [start] (7 November 10:00 UTC). */
    private fun mixedReply() = daysReply(listOf(day("2026-11-07"), day("2026-11-09"), typical("2026-11-20"), typical("2026-11-25")))

    private fun WeatherStore.dates() = forecast(barcelona)?.days?.map { it.date }

    /** Port of iOS `WeatherTests.typicalDaysShowForThirtyDays` (WeatherTests.swift, M9b T7a). */
    @Test
    fun `typical days show for thirty days`() =
        runTest {
            val stub = Stub()
            stub.replies = mutableListOf(200 to mixedReply())
            val store = stub.store(this)
            store.load(barcelona)
            stub.offline = true
            assertEquals(listOf("2026-11-07", "2026-11-09", "2026-11-20", "2026-11-25"), store.dates())
            // Three days on: the forecast days are over 48 hours old, the typical ones stay.
            stub.now = start.plusSeconds(3 * 86_400)
            store.load(barcelona)
            assertEquals(listOf("2026-11-20", "2026-11-25"), store.dates())
            assertTrue(store.forecast(barcelona)!!.days.all { it.isTypical })
            // 29 days 23 hours on: inside the 30 days, but every typical day is a past date by then.
            stub.now = start.plusSeconds(30 * 86_400 - 3600)
            assertNull(store.forecast(barcelona), "typical days before today are dropped, and none are left")
            // A day's typical value is shown until its date passes.
            stub.now = start.plusSeconds(10 * 86_400)
            assertEquals(listOf("2026-11-20", "2026-11-25"), store.dates())
            stub.now = start.plusSeconds(15 * 86_400)
            assertEquals(listOf("2026-11-25"), store.dates(), "the 20th is behind")

            // Thirty days after the fetch nothing shows, whatever dates are left.
            val long = Stub()
            long.replies = mutableListOf(200 to daysReply(listOf(typical("2026-12-20"))))
            val longStore = long.store(this)
            longStore.load(barcelona)
            long.now = start.plusSeconds(30 * 86_400 - 1)
            assertEquals(listOf("2026-12-20"), longStore.dates())
            long.now = start.plusSeconds(30 * 86_400)
            assertNull(longStore.forecast(barcelona))
        }

    /** Port of iOS `WeatherTests.forecastDaysHideAfter48Hours`. */
    @Test
    fun `forecast days hide after 48 hours`() =
        runTest {
            val stub = Stub()
            stub.replies = mutableListOf(200 to mixedReply())
            val store = stub.store(this)
            store.load(barcelona)
            stub.offline = true
            stub.now = start.plusSeconds(48 * 3600 - 1)
            assertEquals(
                listOf("2026-11-09"),
                store
                    .forecast(barcelona)
                    ?.days
                    ?.filter { !it.isTypical }
                    ?.map { it.date },
                "kept until 48 hours",
            )
            stub.now = start.plusSeconds(48 * 3600)
            assertEquals(listOf("2026-11-20", "2026-11-25"), store.dates())

            // A reply with no typical days has nothing left at 48 hours.
            val plain = Stub()
            plain.replies = mutableListOf(200 to daysReply(listOf(day("2026-11-09"), day("2026-11-10"))))
            val plainStore = plain.store(this)
            plainStore.load(barcelona)
            plain.now = start.plusSeconds(48 * 3600)
            assertNull(plainStore.forecast(barcelona))
        }

    /** Port of iOS `WeatherTests.staleWeatherIsKeptWhenAFetchFailsOffline`, including a relaunch from the cache folder. */
    @Test
    fun `stale weather is kept when a fetch fails offline`() =
        runTest {
            val stub = Stub()
            stub.replies = mutableListOf(200 to mixedReply())
            val store = stub.store(this)
            store.load(barcelona)
            val fetched = stub.now
            stub.offline = true
            stub.advance(30 * 3600) // a day and a half on, long past its 3 hours
            store.load(barcelona)
            assertEquals(2, stub.calls, "it asked, and the failure kept the last good reply")
            assertEquals(listOf("2026-11-09", "2026-11-20", "2026-11-25"), store.dates())
            assertEquals(fetched, store.updatedAt(barcelona))

            // A new store on the same cache directory (a relaunch offline) shows it too.
            val directory = temporaryDirectory()
            val online = Stub()
            online.replies = mutableListOf(200 to mixedReply())
            online.store(this, directory = directory).load(barcelona)
            val offline = Stub()
            offline.replies = mutableListOf(200 to mixedReply())
            offline.offline = true
            offline.now = start.plusSeconds(30 * 3600)
            val reader = offline.store(this, directory = directory)
            reader.load(barcelona)
            assertEquals(listOf("2026-11-09", "2026-11-20", "2026-11-25"), reader.dates())
            assertEquals(start, reader.updatedAt(barcelona))
        }

    /** Port of iOS `WeatherTests.updatedAtOnlyWhenStale`. */
    @Test
    fun `updated at is given only when stale`() =
        runTest {
            val stub = Stub()
            stub.replies = mutableListOf(200 to mixedReply())
            val store = stub.store(this)
            assertNull(store.updatedAt(barcelona), "nothing loaded")
            store.load(barcelona)
            assertNull(store.updatedAt(barcelona), "fresh")
            stub.advance(10_799)
            assertNull(store.updatedAt(barcelona), "still fresh")
            stub.advance(1)
            assertEquals(start, store.updatedAt(barcelona), "past its expiry: when it was fetched")
            // Online again: the refresh replaces the reply and the label goes.
            store.load(barcelona)
            assertEquals(2, stub.calls)
            assertNull(store.updatedAt(barcelona))
            assertNotNull(store.forecast(barcelona))
            // Not shown (30 days on): no label either.
            stub.offline = true
            stub.advance(31 * 86_400)
            assertTrue(store.forecast(barcelona) == null && store.updatedAt(barcelona) == null)
            // Signed out: nothing.
            assertNull(Stub().store(this, signedIn = false).updatedAt(barcelona))
        }
}
