package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.LinkPriceRules
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.LinkPreviewOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val KETTLE = "https://example.com/kettle"
private val kettlePreview =
    LinkPreview("Kettle 1.7L", "https://media.example.com/k.jpg", LinkPreview.Price(2499, "GBP"))

/**
 * Link previews in memory and in cache files, de-duplicated loads, backoffs and the add bar's bounded wait: ports of
 * iOS `LinkPreviewTests` (LinkPreviewTests.swift:109-302), on virtual time. The network is a stub; the cache is a
 * temporary folder.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkPreviewsTest {
    /** A controllable clock and a recording fetch (LinkPreviewTests.swift:21-49). */
    private class Stub {
        var now: Instant = Instant.ofEpochSecond(1_793_000_000)
        val outcomes = ArrayDeque<LinkPreviewOutcome>()
        var fallback: LinkPreviewOutcome = LinkPreviewOutcome.Preview(kettlePreview)
        var delay = kotlin.time.Duration.ZERO

        /** While set, every fetch waits for it: a page that never answers. */
        var hold: CompletableDeferred<Unit>? = null
        var throws = false
        val fetched = mutableListOf<String>()
        var signedIn = true

        fun previews(
            scope: TestScope,
            directory: File? = null,
        ): LinkPreviews =
            LinkPreviews(
                scope = scope.backgroundScope,
                isSignedIn = { signedIn },
                fetch = { link ->
                    fetched += link
                    val outcome = outcomes.removeFirstOrNull() ?: fallback
                    hold?.await()
                    if (delay > kotlin.time.Duration.ZERO) delay(delay)
                    if (throws) throw IOException("The Internet connection appears to be offline.")
                    outcome
                },
                cache = directory?.let(::LinkPreviewCache),
                clock = { now },
                io = UnconfinedTestDispatcher(scope.testScheduler),
            )

        fun advance(duration: Duration) {
            now = now.plus(duration)
        }
    }

    private val directories = mutableListOf<File>()

    private fun temporaryDirectory(): File = Files.createTempDirectory("link-previews-").toFile().also { directories += it }

    @AfterTest
    fun removeDirectories() {
        for (directory in directories) directory.deleteRecursively()
    }

    /** iOS `LinkPreviewTests.rateLimitAndFailuresBackOff`. */
    @Test
    fun `rate limit and failures back off`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            // Unavailable: an hour for that link.
            stub.outcomes += LinkPreviewOutcome.Unavailable
            assertNull(previews.load(KETTLE).await())
            assertNull(previews.load(KETTLE).await())
            stub.advance(Duration.ofMinutes(59))
            assertNull(previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE), stub.fetched)
            stub.advance(Duration.ofMinutes(2))
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE, KETTLE), stub.fetched)

            // Offline: five minutes.
            val toaster = "https://example.com/toaster"
            stub.outcomes += LinkPreviewOutcome.Offline
            assertNull(previews.load(toaster).await())
            stub.advance(Duration.ofMinutes(4))
            assertNull(previews.load(toaster).await())
            assertEquals(3, stub.fetched.size)
            stub.advance(Duration.ofMinutes(2))
            assertEquals(kettlePreview, previews.load(toaster).await())
            assertEquals(4, stub.fetched.size)

            // Rate limited: every link waits at least a minute (here the server's 10 s).
            val mug = "https://example.com/mug"
            val cup = "https://example.com/cup"
            stub.outcomes += LinkPreviewOutcome.RetryAfter(10.0)
            assertNull(previews.load(mug).await())
            stub.advance(Duration.ofSeconds(30))
            assertNull(previews.load(cup).await())
            assertNull(previews.load(mug).await())
            assertEquals(5, stub.fetched.size)
            stub.advance(Duration.ofSeconds(31))
            assertEquals(kettlePreview, previews.load(cup).await())
            assertEquals(6, stub.fetched.size)
            // A longer wait is kept as given.
            stub.outcomes += LinkPreviewOutcome.RetryAfter(600.0)
            assertNull(previews.load(mug).await())
            stub.advance(Duration.ofSeconds(599))
            assertNull(previews.load(mug).await())
            stub.advance(Duration.ofSeconds(2))
            assertEquals(kettlePreview, previews.load(mug).await())
            assertEquals(8, stub.fetched.size)
            // A stored preview is answered with no network.
            assertEquals(kettlePreview, previews.load(cup).await())
            assertEquals(8, stub.fetched.size)
            assertEquals(kettlePreview, previews.previews.value[cup])
        }

    /** Android's fetch can throw (iOS's `shared` catches every error as `.offline`): it backs off as offline. */
    @Test
    fun `a fetch that throws backs off as offline`() =
        runTest {
            val stub = Stub()
            stub.throws = true
            val previews = stub.previews(this)
            assertNull(previews.load(KETTLE).await())
            stub.throws = false
            stub.advance(Duration.ofMinutes(4))
            assertNull(previews.load(KETTLE).await())
            stub.advance(Duration.ofMinutes(2))
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE, KETTLE), stub.fetched)
        }

    /** iOS `LinkPreviewTests.signedOutDevicesNeverAskForPreviews`. */
    @Test
    fun `signed-out devices never ask for previews`() =
        runTest {
            val stub = Stub()
            stub.signedIn = false
            val directory = temporaryDirectory()
            val previews = stub.previews(this, directory)
            assertNull(previews.load(KETTLE).await())
            assertNull(previews.within(KETTLE, 3.seconds))
            // What this device already has still shows.
            val mug = "https://example.com/mug"
            LinkPreviewCache(directory).write(LinkPreviewCache.Entry.of(mug, stub.now, kettlePreview))
            assertEquals(kettlePreview, previews.load(mug).await())
            assertTrue(stub.fetched.isEmpty())
        }

    /** iOS `LinkPreviewTests.withinReturnsNilAtTheLimitAndTheLoadStillCompletes`. */
    @Test
    fun `within returns nil at the limit and the load still completes`() =
        runTest {
            val stub = Stub()
            // The page answers only once released, so the wait can only end at its limit.
            val hold = CompletableDeferred<Unit>()
            stub.hold = hold
            val previews = stub.previews(this)
            assertNull(previews.within(KETTLE, 50.milliseconds))
            assertEquals(50L, testScheduler.currentTime)
            assertNull(previews.previews.value[KETTLE])
            assertEquals(listOf(KETTLE), stub.fetched)
            // The load kept running: the same request answers, and it's stored.
            hold.complete(Unit)
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(kettlePreview, previews.previews.value[KETTLE])
            assertEquals(listOf(KETTLE), stub.fetched)
            // Once stored, the wait answers at once.
            assertEquals(kettlePreview, previews.within(KETTLE, 50.milliseconds))
            assertEquals(listOf(KETTLE), stub.fetched)
        }

    /** iOS `LinkPreviewTests.aQuickFailureEndsTheWaitAtOnce`. */
    @Test
    fun `a quick failure ends the wait at once`() =
        runTest {
            val stub = Stub()
            stub.outcomes += LinkPreviewOutcome.Unavailable
            val previews = stub.previews(this)
            // A minute's limit: no virtual time passing means the failure ended the wait.
            assertNull(previews.within(KETTLE, 60.seconds))
            assertEquals(0L, testScheduler.currentTime)
            assertEquals(listOf(KETTLE), stub.fetched)
            // A quick preview ends it at once too.
            assertEquals(kettlePreview, previews.within("https://example.com/mug", 60.seconds))
            assertEquals(0L, testScheduler.currentTime)
        }

    /** iOS `LinkPreviewTests.concurrentLoadsOfOneLinkFetchOnce`. */
    @Test
    fun `concurrent loads of one link fetch once`() =
        runTest {
            val stub = Stub()
            stub.delay = 50.milliseconds
            val previews = stub.previews(this)
            val first = previews.load(KETTLE)
            val second = previews.load(KETTLE)
            assertSame(first, second)
            val waited = async { previews.within(KETTLE, 60.seconds) }
            assertEquals(kettlePreview, first.await())
            assertEquals(kettlePreview, second.await())
            assertEquals(kettlePreview, waited.await())
            assertEquals(listOf(KETTLE), stub.fetched)
            // Another link is its own request.
            assertEquals(kettlePreview, previews.load("https://example.com/mug").await())
            assertEquals(listOf(KETTLE, "https://example.com/mug"), stub.fetched)
        }

    /** iOS `LinkPreviewTests.cacheRoundTripsAndPrunesTheOldest`. */
    @Test
    fun `cache round trips and prunes the oldest`() =
        runTest {
            val directory = temporaryDirectory()
            val cache = LinkPreviewCache(directory)
            // The file name is the link's SHA-256 in lowercase hex (the same on iOS).
            assertEquals("0f115db062b7c0dd030b16878c99dea5c354b49dc37b38eb8846179c7783e9d7", LinkPreviewCache.key("https://example.com/"))
            val fetched = Instant.ofEpochSecond(1_793_000_000)
            val entry = LinkPreviewCache.Entry.of(KETTLE, fetched.plusMillis(400), kettlePreview)
            assertEquals(1_793_000_000L, entry.fetchedAt)
            cache.write(entry)
            assertEquals(entry, cache.read(KETTLE))
            assertNull(cache.read("https://example.com/other"))
            // The format: {"v":1,"link","fetchedAt" (epoch s),"preview"}, absent fields left out.
            val file = File(directory, LinkPreviewCache.key(KETTLE) + ".json")
            val stored = Json.parseToJsonElement(file.readText()).jsonObject
            assertEquals(setOf("v", "link", "fetchedAt", "preview"), stored.keys)
            assertEquals(1, stored.getValue("v").jsonPrimitive.int)
            assertEquals(1_793_000_000L, stored.getValue("fetchedAt").jsonPrimitive.long)
            assertEquals(KETTLE, stored.getValue("link").jsonPrimitive.content)
            assertEquals(setOf("title", "imageURL", "price"), stored.getValue("preview").jsonObject.keys)
            // A file as iOS's JSONEncoder writes it (any key order) reads the same; another version, or link, doesn't.
            val toaster = "https://example.com/toaster"
            File(directory, LinkPreviewCache.key(toaster) + ".json").writeText(
                """{"preview":{"price":{"currency":"GBP","amountMinor":2499},"title":"Toaster"},"fetchedAt":1793000000,""" +
                    """"link":"$toaster","v":1}""",
            )
            assertEquals(LinkPreview("Toaster", price = LinkPreview.Price(2499, "GBP")), cache.read(toaster)?.preview)
            File(directory, LinkPreviewCache.key(toaster) + ".json").writeText(
                """{"v":2,"link":"$toaster","fetchedAt":1793000000,"preview":{"title":"Toaster"}}""",
            )
            assertNull(cache.read(toaster))
            File(directory, LinkPreviewCache.key(toaster) + ".json").delete()

            // Previews written by one run are read by the next, from the disk only.
            val stub = Stub()
            stub.now = fetched
            val mug = "https://example.com/mug"
            assertEquals(kettlePreview, stub.previews(this, directory).load(mug).await())
            stub.signedIn = false
            val next = stub.previews(this, directory)
            next.prime(setOf(KETTLE, mug, "https://example.com/none"))
            assertEquals(mapOf(KETTLE to kettlePreview, mug to kettlePreview), next.previews.value)
            assertEquals(listOf(mug), stub.fetched)

            // At most 300 files: the oldest by fetchedAt go first.
            for (index in 0 until 301) {
                val link = "https://example.com/item/$index"
                cache.write(LinkPreviewCache.Entry.of(link, fetched.plusSeconds(index + 1L), LinkPreview("Item $index")))
            }
            val files = directory.listFiles { file -> file.extension == "json" }.orEmpty()
            assertEquals(LinkPreviewCache.MAX_ENTRIES, files.size)
            assertNull(cache.read(KETTLE))
            assertNull(cache.read(mug))
            assertNull(cache.read("https://example.com/item/0"))
            assertEquals("Item 1", cache.read("https://example.com/item/1")?.preview?.title)
            assertEquals("Item 300", cache.read("https://example.com/item/300")?.preview?.title)
        }

    /** iOS `LinkPreviewTests.staleEntriesShowAndRefresh`. */
    @Test
    fun `stale entries show and refresh`() =
        runTest {
            val directory = temporaryDirectory()
            val cache = LinkPreviewCache(directory)
            val stub = Stub()
            val stale = LinkPreview("Kettle (old)")
            cache.write(LinkPreviewCache.Entry.of(KETTLE, stub.now.minus(Duration.ofDays(8)), stale))
            stub.delay = 20.milliseconds
            val previews = stub.previews(this, directory)
            previews.prime(setOf(KETTLE))
            assertEquals(stale, previews.previews.value[KETTLE])
            assertTrue(stub.fetched.isEmpty())
            // Shown at once, and refreshed in the background.
            assertEquals(stale, previews.load(KETTLE).await())
            // The refresh runs in the application's scope (here the background scope), past its 20 ms fetch.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(kettlePreview, previews.previews.value[KETTLE])
            assertEquals(listOf(KETTLE), stub.fetched)
            assertEquals(kettlePreview, cache.read(KETTLE)?.preview)
            // Fresh now: no more requests.
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE), stub.fetched)
            // Six days old is still fresh.
            val mug = "https://example.com/mug"
            cache.write(LinkPreviewCache.Entry.of(mug, stub.now.minus(Duration.ofDays(6)), stale))
            assertEquals(stale, previews.load(mug).await())
            assertEquals(listOf(KETTLE), stub.fetched)
        }

    // Check Price Now (M9e §4): ports of iOS `LinkPriceTests`' checks, on virtual time, with no network.

    private val cheaper = LinkPreview("Kettle 1.7L", price = LinkPreview.Price(1_999, "GBP"))

    /** iOS `LinkPriceTests.checkBypassesFreshnessButNotTheRateLimit` (§4.1, P4). */
    @Test
    fun `check bypasses freshness but not the rate limit`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            // A fresh preview: a load asks for nothing more, a check asks again.
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(kettlePreview, previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE), stub.fetched)
            stub.advance(Duration.ofMinutes(5))
            stub.outcomes += LinkPreviewOutcome.Preview(cheaper)
            assertEquals(LinkPriceFetch.Preview(cheaper, stub.now), previews.check(KETTLE))
            assertEquals(listOf(KETTLE, KETTLE), stub.fetched)
            // The link's own backoffs hold passive loads, not a check: an hour after an unavailable answer…
            val mug = "https://example.com/mug"
            stub.outcomes += LinkPreviewOutcome.Unavailable
            assertNull(previews.load(mug).await())
            assertNull(previews.load(mug).await())
            assertEquals(3, stub.fetched.size)
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(mug))
            assertEquals(4, stub.fetched.size)
            // …and five minutes after an offline one.
            val toaster = "https://example.com/toaster"
            stub.outcomes += LinkPreviewOutcome.Offline
            assertNull(previews.load(toaster).await())
            assertNull(previews.load(toaster).await())
            assertEquals(5, stub.fetched.size)
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(toaster))
            assertEquals(6, stub.fetched.size)

            // The account's 429 holds every link, checks included, with no request: at least a minute (here the server's 10 s).
            val cup = "https://example.com/cup"
            val plate = "https://example.com/plate"
            // A load of the plate is already waiting on its page when the 429 comes.
            val hold = CompletableDeferred<Unit>()
            stub.hold = hold
            val waiting = previews.load(plate)
            runCurrent()
            stub.hold = null
            assertEquals(7, stub.fetched.size)
            stub.outcomes += LinkPreviewOutcome.RetryAfter(10.0)
            val until = stub.now.plusSeconds(60)
            assertEquals(LinkPriceFetch.RateLimited(until), previews.check(cup))
            assertEquals(8, stub.fetched.size)
            stub.advance(Duration.ofSeconds(30))
            assertEquals(LinkPriceFetch.RateLimited(until), previews.check(cup))
            // Answered at once: no wait for the plate's load in flight.
            val during = async { previews.check(plate) }
            runCurrent()
            assertTrue(during.isCompleted)
            assertEquals(LinkPriceFetch.RateLimited(until), during.await())
            assertNull(previews.load("https://example.com/bowl").await())
            assertEquals(8, stub.fetched.size)
            hold.complete(Unit)
            assertEquals(kettlePreview, waiting.await())
            // It starts no cooldown: once it's over, the next tap asks.
            assertEquals(LinkPriceCheckRecord(stub.now, LinkPriceFetch.RateLimited(until), startsCooldown = false), previews.lastCheck(cup))
            stub.advance(Duration.ofSeconds(30))
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(cup))
            assertEquals(9, stub.fetched.size)
            // …or the server's longer wait, as given.
            val longer = stub.now
            stub.outcomes += LinkPreviewOutcome.RetryAfter(600.0)
            assertEquals(LinkPriceFetch.RateLimited(longer.plusSeconds(600)), previews.check(KETTLE))
            stub.advance(Duration.ofSeconds(599))
            assertEquals(LinkPriceFetch.RateLimited(longer.plusSeconds(600)), previews.check(KETTLE))
            assertEquals(10, stub.fetched.size)
            stub.advance(Duration.ofSeconds(1))
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(KETTLE))
            assertEquals(11, stub.fetched.size)
        }

    /** iOS `LinkPriceTests.checksCoolDownPerLinkAfterANetworkAnswer` (§4.1 step 3). */
    @Test
    fun `checks cool down per link after a network answer`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            val first = stub.now
            assertEquals(LinkPriceFetch.Preview(kettlePreview, first), previews.check(KETTLE))
            assertEquals(Duration.ofSeconds(60), LinkPriceCheckRecord.COOLDOWN)
            assertEquals(first.plusSeconds(60), previews.lastCheck(KETTLE)?.cooldownEnds)
            // 59 s later: no request, and the last result stands.
            stub.advance(Duration.ofSeconds(59))
            assertEquals(LinkPriceFetch.CoolingDown(first.plusSeconds(60)), previews.check(KETTLE))
            assertEquals(listOf(KETTLE), stub.fetched)
            assertEquals(LinkPriceFetch.Preview(kettlePreview, first), previews.lastCheck(KETTLE)?.fetch)
            assertTrue(previews.lastCheck(KETTLE)!!.isCoolingDown(stub.now))
            // Another link isn't held.
            val mug = "https://example.com/mug"
            stub.outcomes += LinkPreviewOutcome.Unavailable
            assertEquals(LinkPriceFetch.Unavailable, previews.check(mug))
            assertEquals(2, stub.fetched.size)
            // At 60 s the link can be checked again.
            stub.advance(Duration.ofSeconds(1))
            assertFalse(previews.lastCheck(KETTLE)!!.isCoolingDown(stub.now))
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(KETTLE))
            assertEquals(3, stub.fetched.size)
            // An unavailable answer is a page answer too: it cools down for its 60 s.
            assertEquals(LinkPriceFetch.CoolingDown(first.plusSeconds(119)), previews.check(mug))
            assertEquals(3, stub.fetched.size)
        }

    /** iOS `LinkPriceTests.anOfflineCheckCanBeRetriedAtOnce` (§5.4). */
    @Test
    fun `an offline check can be retried at once`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            stub.outcomes += LinkPreviewOutcome.Offline
            assertEquals(LinkPriceFetch.Offline, previews.check(KETTLE))
            assertEquals(LinkPriceCheckRecord(stub.now, LinkPriceFetch.Offline, startsCooldown = false), previews.lastCheck(KETTLE))
            assertNull(previews.lastCheck(KETTLE)?.cooldownEnds)
            // No answer reached the page: the next tap asks again at once, past the passive five-minute backoff it set.
            assertNull(previews.load(KETTLE).await())
            assertEquals(1, stub.fetched.size)
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(KETTLE))
            assertEquals(listOf(KETTLE, KETTLE), stub.fetched)
            // Passive loads still wait their five minutes after an offline check.
            val cup = "https://example.com/cup"
            stub.outcomes += LinkPreviewOutcome.Offline
            assertEquals(LinkPriceFetch.Offline, previews.check(cup))
            assertNull(previews.load(cup).await())
            assertEquals(3, stub.fetched.size)
            stub.advance(Duration.ofMinutes(5))
            assertEquals(kettlePreview, previews.load(cup).await())
            assertEquals(4, stub.fetched.size)
            // A fetch that throws is offline too.
            val mug = "https://example.com/mug"
            stub.throws = true
            assertEquals(LinkPriceFetch.Offline, previews.check(mug))
            stub.throws = false
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.check(mug))
            assertEquals(6, stub.fetched.size)
        }

    /** iOS `LinkPriceTests.aCheckJoinsALoadInFlight` (§4.1 step 4): one request in flight per link. */
    @Test
    fun `a check joins a load in flight`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            // Item Details' load is waiting on the page when the person taps.
            val hold = CompletableDeferred<Unit>()
            stub.hold = hold
            val load = previews.load(KETTLE)
            runCurrent()
            assertEquals(listOf(KETTLE), stub.fetched)
            val check = async { previews.check(KETTLE) }
            runCurrent()
            assertTrue(previews.isChecking(KETTLE))
            assertEquals(setOf(KETTLE), previews.checking.value)
            hold.complete(Unit)
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), check.await())
            assertEquals(kettlePreview, load.await())
            assertEquals(listOf(KETTLE), stub.fetched)
            assertFalse(previews.isChecking(KETTLE))
            assertEquals(true, previews.lastCheck(KETTLE)?.startsCooldown)
            // Loads join a check in flight.
            val mug = "https://example.com/mug"
            val mugHold = CompletableDeferred<Unit>()
            stub.hold = mugHold
            val checking = async { previews.check(mug) }
            runCurrent()
            assertEquals(2, stub.fetched.size)
            val joined = previews.load(mug)
            mugHold.complete(Unit)
            assertEquals(kettlePreview, joined.await())
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), checking.await())
            assertEquals(2, stub.fetched.size)
            assertTrue(previews.checking.value.isEmpty())
            // A load in flight that brings no preview: the check then asks for itself.
            val cup = "https://example.com/cup"
            val cupHold = CompletableDeferred<Unit>()
            stub.hold = cupHold
            stub.outcomes += LinkPreviewOutcome.Unavailable
            val passive = previews.load(cup)
            runCurrent()
            val checked = async { previews.check(cup) }
            runCurrent()
            cupHold.complete(Unit)
            assertNull(passive.await())
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), checked.await())
            assertEquals(4, stub.fetched.size)
        }

    /** iOS `LinkPriceTests.theLastCheckIsKeptForTheLink` (§4.2, P8): in memory, per link, past the sheet that asked. */
    @Test
    fun `the last check is kept for the link`() =
        runTest {
            val stub = Stub()
            val previews = stub.previews(this)
            assertNull(previews.lastCheck(KETTLE))
            assertTrue(previews.lastChecks.value.isEmpty())
            val checked = stub.now
            previews.check(KETTLE)
            val record = LinkPriceCheckRecord(checked, LinkPriceFetch.Preview(kettlePreview, checked), startsCooldown = true)
            // Observed per link: a reopened sheet reads the result and its cooldown.
            assertEquals(mapOf(KETTLE to record), previews.lastChecks.value)
            // A tap during the cooldown keeps it as it was; the next answer replaces it.
            stub.advance(Duration.ofSeconds(30))
            previews.check(KETTLE)
            assertEquals(record, previews.lastCheck(KETTLE))
            stub.advance(Duration.ofSeconds(30))
            stub.outcomes += LinkPreviewOutcome.Unavailable
            previews.check(KETTLE)
            assertEquals(LinkPriceCheckRecord(stub.now, LinkPriceFetch.Unavailable, startsCooldown = true), previews.lastCheck(KETTLE))
            // The sheet closing mid-check (its caller cancelled) loses nothing: the request finishes and is recorded.
            val mug = "https://example.com/mug"
            val hold = CompletableDeferred<Unit>()
            stub.hold = hold
            val sheet = launch { previews.check(mug) }
            runCurrent()
            sheet.cancel()
            runCurrent()
            assertTrue(previews.isChecking(mug))
            hold.complete(Unit)
            runCurrent()
            assertEquals(LinkPriceFetch.Preview(kettlePreview, stub.now), previews.lastCheck(mug)?.fetch)
            assertFalse(previews.isChecking(mug))
            assertEquals(3, stub.fetched.size)
            // Signed out: nothing asked, nothing recorded.
            stub.signedIn = false
            assertFalse(previews.canFetch)
            assertEquals(LinkPriceFetch.SignedOut, previews.check("https://example.com/cup"))
            assertNull(previews.lastCheck("https://example.com/cup"))
            assertEquals(3, stub.fetched.size)
            // Never on disk: the next process starts with none.
            assertTrue(
                stub
                    .previews(this, temporaryDirectory())
                    .lastChecks.value
                    .isEmpty(),
            )
        }

    /** iOS `LinkPriceTests.aCheckStoresThePreviewForTheCardAndRows` (§4.1 step 5). */
    @Test
    fun `a check stores the preview for the card and rows`() =
        runTest {
            val directory = temporaryDirectory()
            val cache = LinkPreviewCache(directory)
            val stub = Stub()
            val dayOld = stub.now.minus(Duration.ofDays(1))
            cache.write(LinkPreviewCache.Entry.of(KETTLE, dayOld, kettlePreview))
            val previews = stub.previews(this, directory)
            previews.prime(setOf(KETTLE))
            assertEquals(kettlePreview, previews.previews.value[KETTLE])
            assertEquals(dayOld, previews.fetchedAt(KETTLE))
            assertNull(previews.fetchedAt("https://example.com/none"))
            stub.advance(Duration.ofMillis(1_500))
            stub.outcomes += LinkPreviewOutcome.Preview(cheaper)
            assertEquals(LinkPriceFetch.Preview(cheaper, stub.now), previews.check(KETTLE))
            // The card and the rows read the new preview, the cache file has it, and it's fresh: a load asks for nothing.
            assertEquals(cheaper, previews.previews.value[KETTLE])
            assertEquals(stub.now, previews.fetchedAt(KETTLE))
            assertEquals(cheaper, cache.read(KETTLE)?.preview)
            assertEquals(ServerBounds.epochSeconds(stub.now), cache.read(KETTLE)?.fetchedAt)
            assertEquals(cheaper, previews.load(KETTLE).await())
            assertEquals(listOf(KETTLE), stub.fetched)
            // A page with no price now: stored too, so the card drops its price.
            stub.advance(Duration.ofSeconds(61))
            val noPrice = LinkPreview("Kettle 1.7L")
            stub.outcomes += LinkPreviewOutcome.Preview(noPrice)
            assertEquals(LinkPriceFetch.Preview(noPrice, stub.now), previews.check(KETTLE))
            assertEquals(noPrice, previews.previews.value[KETTLE])
            // A failed check leaves what's stored.
            stub.advance(Duration.ofSeconds(61))
            stub.outcomes += LinkPreviewOutcome.Unavailable
            assertEquals(LinkPriceFetch.Unavailable, previews.check(KETTLE))
            assertEquals(noPrice, previews.previews.value[KETTLE])
            assertEquals(noPrice, cache.read(KETTLE)?.preview)
        }

    /** The starting price's rules agree with the preview's bound, the cache's key and its freshness, which they can't see. */
    @Test
    fun `the link price agrees with the preview and the cache`() {
        assertEquals(LinkPreview.MAX_AMOUNT_MINOR, LinkPriceBaseline.MAX_AMOUNT_MINOR)
        assertEquals(LinkPreviewCache.FRESH_FOR, LinkPriceRules.FRESH_FOR)
        for (link in listOf(KETTLE, "https://example.com/", "https://www.johnlewis.com/le-creuset-casserole/p123")) {
            assertEquals(LinkPreviewCache.key(link).take(LinkPriceBaseline.KEY_LENGTH), LinkPriceBaseline.key(link))
        }
        // Any validated preview's price makes a baseline.
        val top = LinkPreview("Car", price = LinkPreview.Price(LinkPreview.MAX_AMOUNT_MINOR, "GBP")).validated()!!.price!!
        assertNotNull(LinkPriceBaseline.from(top.amountMinor, top.currency, KETTLE, Instant.ofEpochSecond(1_793_000_000)))
    }
}
