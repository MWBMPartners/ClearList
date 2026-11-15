package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.LinkPreview
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A failed temp-file-and-rename write keeps each caller's own outcome: the caches and the bills' files keep what they had and
 * say nothing, a link preview skips its prune, and the booking inbox throws and leaves nothing behind. Pins the one shared
 * atomic write (the caches, the inbox and the bills' files all write through it).
 */
class AtomicWriteOutcomesTest {
    private fun folder(): File = Files.createTempDirectory("atomic-write").toFile()

    /** A file path that can't be renamed over: a folder with something in it. */
    private fun blocked(target: File): File {
        target.mkdirs()
        File(target, "keep").writeText("x")
        return target
    }

    /** Runs [block] with [directory] unwritable, so no file can be made or renamed in it. */
    private fun <T> readOnly(
        directory: File,
        block: () -> T,
    ): T {
        assertTrue(directory.setWritable(false))
        try {
            return block()
        } finally {
            directory.setWritable(true)
        }
    }

    @Test
    fun `a failed rename keeps the old file for caches and throws for the inbox`() {
        // The bills' (and votes', and rates') file: the failure is swallowed.
        val billsDirectory = folder()
        val billsFile = blocked(File(billsDirectory, "bills.json"))
        writeAtomically(billsFile, "new")
        assertTrue(billsFile.isDirectory)
        assertEquals(setOf("bills.json"), billsDirectory.list().orEmpty().toSet(), "no temporary file is left")
        val keptBills = File(billsDirectory, "kept.json").apply { writeText("old") }
        readOnly(billsDirectory) { writeAtomically(keptBills, "new") }
        assertEquals("old", keptBills.readText())

        // The travel answers: a cache, the failure is swallowed.
        val travelDirectory = folder()
        val travelBlocked = blocked(File(travelDirectory, TravelCache.FILE_NAME))
        TravelCache(travelDirectory).apply { put("a", 60, 100, 1_000) }.save()
        assertTrue(travelBlocked.isDirectory)
        assertEquals(listOf("keep"), travelBlocked.list().orEmpty().toList())
        val keptTravelDirectory = folder()
        val keptTravel = TravelCache(keptTravelDirectory).apply { put("a", 60, 100, 1_000) }
        keptTravel.save()
        val before = File(keptTravelDirectory, TravelCache.FILE_NAME).readText()
        keptTravel.put("b", 90, 200, 1_001)
        readOnly(keptTravelDirectory) { keptTravel.save() }
        assertEquals(before, File(keptTravelDirectory, TravelCache.FILE_NAME).readText())

        // The weather marks: a cache, the failure is swallowed and the old mark stays.
        val weatherDirectory = folder()
        val weather = WeatherCache(weatherDirectory)
        val oldMark = byteArrayOf(1, 2, 3)
        weather.writeMark(oldMark, "https://example.com/mark.png")
        readOnly(weatherDirectory) { weather.writeMark(byteArrayOf(9, 9), "https://example.com/mark.png") }
        assertContentEquals(oldMark, weather.markFile("https://example.com/mark.png").readBytes())
        val blockedMark = blocked(weather.markFile("https://example.com/other.png"))
        weather.writeMark(byteArrayOf(9), "https://example.com/other.png")
        assertTrue(blockedMark.isDirectory)

        // The link previews: a failed write skips its prune, so the other entries all stay.
        val previewDirectory = folder()
        val previews = LinkPreviewCache(previewDirectory)
        val preview = LinkPreview("Kettle", null, null)
        previews.write(LinkPreviewCache.Entry.of("https://a.example/", Instant.ofEpochSecond(1_000), preview))
        previews.write(LinkPreviewCache.Entry.of("https://b.example/", Instant.ofEpochSecond(2_000), preview))
        blocked(previews.file("https://c.example/"))
        previews.write(LinkPreviewCache.Entry.of("https://c.example/", Instant.ofEpochSecond(3_000), preview), limit = 1)
        assertNotNull(previews.read("https://a.example/"))
        assertNotNull(previews.read("https://b.example/"))

        // The booking inbox: the failure throws, and nothing is left behind.
        val inboxDirectory = File(folder(), "inbox")
        val inbox = BookingInboxStore(inboxDirectory)
        inbox.enqueue("Hotel Arts booking, long enough to read", null, null, "alice")
        val files = inboxDirectory.list().orEmpty().toSet()
        readOnly(inboxDirectory) {
            assertFailsWith<IOException> { inbox.enqueue("Another booking, long enough to read", byteArrayOf(1), "a.pdf", "alice") }
        }
        assertEquals(files, inboxDirectory.list().orEmpty().toSet())
        assertEquals(1, inbox.entries("alice").size)
    }
}
