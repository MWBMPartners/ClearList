package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.WeatherAttribution
import com.mwbm.clearlist.core.model.WeatherDay
import com.mwbm.clearlist.core.model.WeatherForecast
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.network.WeatherReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `CacheEvictionTests` and `TravelCacheFileTests` (CacheEvictionTests.swift, batch B8): which files survive a pruning of
 * the link-preview and weather caches (unreadable first, then the oldest `fetchedAt`, ties by file name), their limits, that a write
 * leaves no temporary, and the travel times' file ([TravelCache]). The pruning is checked against a copy of the original rule
 * ([referencePrune], iOS `ReferencePrune`) on the same random write sequences as iOS's.
 *
 * Android's travel cache has no burst to flush: [TravelEtaStore] writes it ([TravelCache.save]) after each answer, so what iOS's
 * `TravelCache.flushAll()` puts on disk is what [TravelCache.save] writes here.
 */
class CacheEvictionPortTest {
    private val directories = mutableListOf<File>()

    private fun freshDirectory(name: String): File = Files.createTempDirectory(name).toFile().also { directories += it }

    @AfterTest
    fun removeDirectories() {
        directories.forEach { it.deleteRecursively() }
    }

    private fun jsonNames(directory: File): List<String> =
        directory
            .list()
            .orEmpty()
            .filter { it.endsWith(".json") }
            .sorted()

    private val t0 = Instant.ofEpochSecond(1_793_000_000)

    private fun previewEntry(
        n: Int,
        at: Int,
    ) = LinkPreviewCache.Entry.of("https://example.com/item/$n", t0.plusSeconds(at.toLong()), LinkPreview(title = "Item $n"))

    private val forecast =
        WeatherForecast(
            "Europe/Madrid",
            listOf(WeatherDay(date = "2026-11-07", condition = "Clear", highC = 20.0, lowC = 12.0, precipChance = 0, hours = true)),
            WeatherAttribution(
                "Apple Weather",
                "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png",
                "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png",
                "https://weatherkit.apple.com/legal-attribution.html",
            ),
            10_800,
        )

    private fun weatherEntry(
        n: Int,
        at: Int,
    ) = WeatherCache.Entry.of("k$n", t0.plusSeconds(at.toLong()), forecast)

    /** The original pruning, as iOS's `ReferencePrune` copies it: unreadable first, then the oldest stamp, ties by name. */
    private fun referencePrune(
        directory: File,
        limit: Int,
    ) {
        val files = directory.listFiles { file -> file.extension == "json" }.orEmpty()
        if (files.size <= limit) return
        val stamped =
            files.map { file ->
                val stamp =
                    runCatching {
                        (
                            Json
                                .parseToJsonElement(
                                    file.readText(),
                                ).jsonObject["fetchedAt"] as? JsonPrimitive
                        )?.takeUnless { it.isString }?.longOrNull
                    }.getOrNull()
                Triple(stamp ?: Long.MIN_VALUE, file.name, file)
            }
        stamped
            .sortedWith(compareBy<Triple<Long, String, File>> { it.first }.thenBy { it.second })
            .take(files.size - limit)
            .forEach { it.third.delete() }
    }

    /** iOS's `Rng`: a 64-bit linear congruential generator, read from its top bits. */
    private class Rng(
        private var state: ULong,
    ) {
        fun next(bound: Int): Int {
            state = state * 6364136223846793005UL + 1442695040888963407UL
            return ((state shr 33) % bound.toULong()).toInt()
        }
    }

    private sealed interface Step {
        data class Write(
            val n: Int,
            val at: Int,
        ) : Step

        data class PlantBroken(
            val n: Int,
        ) : Step

        data class Overwrite(
            val n: Int,
            val at: Int,
        ) : Step

        data class Delete(
            val n: Int,
        ) : Step
    }

    private fun steps(
        seed: ULong,
        count: Int,
    ): List<Step> {
        val rng = Rng(seed)
        return (0 until count).map {
            when (rng.next(10)) {
                0 -> Step.PlantBroken(rng.next(12))
                1 -> Step.Overwrite(rng.next(12), rng.next(8))
                2 -> Step.Delete(rng.next(12))
                // Few distinct stamps: plenty of ties.
                else -> Step.Write(rng.next(12), rng.next(8))
            }
        }
    }

    // Pinned order

    @Test
    fun linkPreviewsDropUnreadableFilesFirstThenTheOldest() {
        val directory = freshDirectory("evict-link")
        val cache = LinkPreviewCache(directory)
        for (n in 0 until 3) cache.write(previewEntry(n, 10 + n), limit = 10)
        File(directory, "zzz-broken.json").writeText("not json")
        File(directory, "aaa-nostamp.json").writeText("""{"v":1}""")
        File(directory, "note.txt").writeText("x")
        // Over by one: only an unreadable file goes (the one that sorts first by name).
        cache.prune(limit = 4)
        assertFalse("aaa-nostamp.json" in jsonNames(directory))
        assertTrue("zzz-broken.json" in jsonNames(directory))
        assertTrue((0 until 3).all { cache.read("https://example.com/item/$it") != null })
        // Down to two: the other unreadable file, then the oldest preview.
        cache.prune(limit = 2)
        assertNull(cache.read("https://example.com/item/0"))
        assertNotNull(cache.read("https://example.com/item/1"))
        assertNotNull(cache.read("https://example.com/item/2"))
        assertEquals(2, jsonNames(directory).size)
        // Non-JSON files are never counted or removed.
        assertTrue(File(directory, "note.txt").exists())
        assertEquals(300, LinkPreviewCache.MAX_ENTRIES)
    }

    @Test
    fun equalTimestampsGoByFileName() {
        val directory = freshDirectory("evict-tie")
        val cache = LinkPreviewCache(directory)
        for (n in 0 until 6) cache.write(previewEntry(n, 50), limit = 100)
        val before = jsonNames(directory)
        cache.prune(limit = 4)
        assertEquals(before.drop(2), jsonNames(directory))
    }

    @Test
    fun weatherDropsUnreadableFilesFirstThenTheOldestAndKeepsMarks() {
        val directory = freshDirectory("evict-weather")
        val cache = WeatherCache(directory)
        for (n in 0 until 3) cache.write(weatherEntry(n, 100 - n * 10), limit = 10)
        File(directory, "aaa.json").writeText("garbage")
        File(directory, "mark-abc.png").writeText("png")
        cache.prune(limit = 3)
        assertFalse("aaa.json" in jsonNames(directory))
        assertTrue((0 until 3).all { cache.read("k$it") != null })
        cache.prune(limit = 1)
        // k0 is the newest (fetched at 100), k2 the oldest (80).
        assertNotNull(cache.read("k0"))
        assertTrue(cache.read("k1") == null && cache.read("k2") == null)
        assertTrue(File(directory, "mark-abc.png").exists())
        assertEquals(100, WeatherCache.MAX_ENTRIES)
    }

    // Old pruning against new, on the same inputs

    @Test
    fun linkPreviewSurvivorsMatchTheOriginalForAnySequence() {
        for (seed in 1UL..12UL) {
            val live = freshDirectory("diff-live")
            val reference = freshDirectory("diff-ref")
            val cache = LinkPreviewCache(live)
            val referenceCache = LinkPreviewCache(reference)
            val limit = 2 + (seed % 4UL).toInt()
            for (step in steps(seed, 120)) {
                when (step) {
                    is Step.Write -> {
                        val entry = previewEntry(step.n, step.at)
                        cache.write(entry, limit)
                        referenceCache.file(entry.link).writeText(Json.encodeToString(LinkPreviewCache.Entry.serializer(), entry))
                        referencePrune(reference, limit)
                    }
                    is Step.PlantBroken -> for (dir in listOf(live, reference)) File(dir, "broken${step.n}.json").writeText("{")
                    // Behind the cache's back, as a test or another process might: another stamp.
                    is Step.Overwrite -> {
                        val entry = previewEntry(step.n, step.at)
                        for (file in listOf(cache.file(entry.link), referenceCache.file(entry.link)).filter { it.exists() }) {
                            file.writeText(Json.encodeToString(LinkPreviewCache.Entry.serializer(), entry))
                        }
                    }
                    is Step.Delete -> {
                        val link = previewEntry(step.n, 0).link
                        cache.file(link).delete()
                        referenceCache.file(link).delete()
                    }
                }
                assertEquals(jsonNames(reference), jsonNames(live), "seed $seed, $step")
            }
        }
    }

    @Test
    fun weatherSurvivorsMatchTheOriginalForAnySequence() {
        for (seed in 21UL..30UL) {
            val live = freshDirectory("diff-wlive")
            val reference = freshDirectory("diff-wref")
            val cache = WeatherCache(live)
            val referenceCache = WeatherCache(reference)
            val limit = 2 + (seed % 4UL).toInt()

            /** The entry as the cache writes it (iOS `JSONEncoder().encode(entry)`), written straight to [file]: no pruning. */
            fun writeRaw(
                entry: WeatherCache.Entry,
                file: File,
            ) {
                val json =
                    buildJsonObject {
                        put("v", WeatherCache.VERSION)
                        put("key", entry.key)
                        put("fetchedAt", entry.fetchedAt)
                        put("forecast", WeatherReply.json(entry.forecast))
                    }
                file.writeText(json.toString())
            }
            for (step in steps(seed, 100)) {
                when (step) {
                    is Step.Write -> {
                        val entry = weatherEntry(step.n, step.at)
                        cache.write(entry, limit)
                        writeRaw(entry, referenceCache.file(entry.key))
                        referencePrune(reference, limit)
                    }
                    is Step.PlantBroken -> for (dir in listOf(live, reference)) File(dir, "broken${step.n}.json").writeText("{")
                    is Step.Overwrite -> {
                        val entry = weatherEntry(step.n, step.at)
                        for (file in listOf(
                            cache.file(entry.key),
                            referenceCache.file(entry.key),
                        ).filter { it.exists() }) {
                            writeRaw(entry, file)
                        }
                    }
                    is Step.Delete -> {
                        cache.file("k${step.n}").delete()
                        referenceCache.file("k${step.n}").delete()
                    }
                }
                assertEquals(jsonNames(reference), jsonNames(live), "seed $seed, $step")
            }
        }
    }

    // Write options

    @Test
    fun writtenFilesAreAtomicAndLeaveNoTemporaries() {
        val directory = freshDirectory("evict-atomic")
        LinkPreviewCache(directory).write(previewEntry(1, 5))
        WeatherCache(directory).write(weatherEntry(1, 5))
        assertEquals(
            2,
            directory.list().orEmpty().size,
            directory
                .list()
                .orEmpty()
                .toList()
                .toString(),
        )
    }

    // The travel cache file

    private val now = 1_800_000_000L

    private fun onDisk(directory: File): Map<String, TravelCache.Entry> =
        (Json.parseToJsonElement(File(directory, TravelCache.FILE_NAME).readText()) as JsonObject).mapValues { (_, value) ->
            val row = value.jsonObject
            TravelCache.Entry(
                (row["seconds"] as? JsonPrimitive)?.longOrNull,
                (row["meters"] as? JsonPrimitive)?.longOrNull,
                (row["storedAt"] as JsonPrimitive).longOrNull!!,
            )
        }

    @Test
    fun theFileAfterABurstHoldsEveryAnswerPrunedLikeBefore() {
        val directory = freshDirectory("travel-file")
        val cache = TravelCache(directory)
        var expected = mutableMapOf<String, TravelCache.Entry>()
        for (n in 0 until 40) {
            val seconds = if (n % 7 == 0) null else 300L + n
            val meters = if (n % 7 == 0 || n % 3 == 0) null else 1_000L + n
            cache.put("key$n", seconds, meters, now + n)
            expected["key$n"] = TravelCache.Entry(seconds, meters, now + n)
        }
        // An answer older than a week at the moment of a later put is dropped, and the file follows.
        val late = now + TravelCache.KEEP_SECONDS + 20
        cache.put("late", 9, null, late)
        expected = expected.filterValues { late - it.storedAt < TravelCache.KEEP_SECONDS }.toMutableMap()
        expected["late"] = TravelCache.Entry(9, null, late)
        cache.save()
        assertEquals(expected, onDisk(directory))
        assertTrue(expected.size in 2 until 41, "some were dropped, some kept")
    }

    @Test
    fun atMostFiveHundredAnswersAreKeptTheNewestOnes() {
        val directory = freshDirectory("travel-file")
        val cache = TravelCache(directory)
        for (n in 0 until TravelCache.MAX_ENTRIES + 20) cache.put("k$n", n.toLong(), null, now + n)
        cache.save()
        val stored = onDisk(directory)
        assertEquals(TravelCache.MAX_ENTRIES, stored.size)
        assertTrue(stored["k19"] == null && stored["k20"] != null && stored["k519"] != null)
    }

    @Test
    fun aRelaunchAfterBackgroundingSeesEveryAnswer() {
        val directory = freshDirectory("travel-file")
        val cache = TravelCache(directory)
        for (n in 0 until 25) cache.put("k$n", 60L * n, 10L * n, now + n)
        cache.put("none", null, null, now + 30)
        cache.save()
        val relaunched = TravelCache(directory)
        for (n in 0 until 25) assertEquals(TravelCache.Entry(60L * n, 10L * n, now + n), relaunched.entry("k$n"))
        assertEquals(TravelCache.Entry(null, null, now + 30), relaunched.entry("none"))
    }

    @Test
    fun removeAllWipesTheFileAndNothingComesBack() {
        val directory = freshDirectory("travel-file")
        val cache = TravelCache(directory)
        cache.put("a", 5, null, now)
        cache.save()
        cache.put("b", 6, null, now + 1)
        cache.clear()
        assertFalse(File(directory, TravelCache.FILE_NAME).exists())
        assertNull(cache.entry("a"))
        assertNull(TravelCache(directory).entry("a"))
        assertNull(TravelCache(directory).entry("b"))
    }
}
