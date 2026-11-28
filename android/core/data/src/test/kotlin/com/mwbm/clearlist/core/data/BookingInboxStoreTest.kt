package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BookingInbox
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The share target's hand-off to the import screen (M9b design §1.12, Android); ports of iOS ShareAndCycleTests' booking inbox cases. */
class BookingInboxStoreTest {
    private val directory: File = Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")
    private var now = Instant.parse("2026-11-13T10:00:00Z")
    private val store = BookingInboxStore(directory) { now }

    @Test
    fun `shared text is kept prepared and comes back oldest first for its account only`() {
        val a = assertNotNull(store.enqueue("Booking​ confirmation   for Hotel Arts\r\nCheck-in 2 June", null, null, "alice"))
        now = now.plusSeconds(5)
        val b = assertNotNull(store.enqueue("Second booking, long enough to read", null, null, "alice"))
        store.enqueue("Someone else's booking, long enough", null, null, "bob")
        assertEquals("Booking confirmation for Hotel Arts\nCheck-in 2 June", a.text)
        assertEquals(listOf(a.id, b.id), store.entries("alice").map { it.id })
        assertEquals(1, store.entries("bob").size)
        assertNull(store.entry(a.id, "bob"), "another account never sees it")
        assertEquals(a.text, store.entry(a.id, "alice")?.text)
    }

    @Test
    fun `acknowledging an entry removes it and its pdf`() {
        val pdf = "%PDF-1.4 x".toByteArray()
        val entry = assertNotNull(store.enqueue(null, pdf, "Ticket.pdf", "alice"))
        assertTrue(entry.hasPdf)
        assertContentEquals(pdf, store.pdf(entry))
        assertEquals("Ticket.pdf", store.entry(entry.id, "alice")?.pdfName)
        store.acknowledge(entry.id)
        assertNull(store.entry(entry.id, "alice"))
        assertEquals(emptyList(), directory.listFiles()?.toList().orEmpty())
        assertNull(store.pdf(entry))
    }

    @Test
    fun `a pdf over ten megabytes is refused and leaves nothing behind`() {
        assertFailsWith<BookingInboxStore.TooLarge> { store.enqueue(null, ByteArray(BookingInbox.MAX_PDF_BYTES + 1), "Big.pdf", "alice") }
        assertTrue(store.entries("alice").isEmpty())
        assertNotNull(store.enqueue(null, ByteArray(BookingInbox.MAX_PDF_BYTES), "Edge.pdf", "alice"))
    }

    @Test
    fun `nothing to read is not kept, and a name can't carry a path`() {
        assertNull(store.enqueue("   \n ", null, null, "alice"))
        assertNull(store.enqueue(null, null, null, "alice"))
        val entry = assertNotNull(store.enqueue(null, byteArrayOf(1), "../../etc/passwd".repeat(30), "alice"))
        assertFalse(entry.pdfName.orEmpty().contains('/'))
        assertTrue(entry.pdfName.orEmpty().length <= BookingInbox.MAX_PDF_NAME_LENGTH)
    }

    @Test
    fun `an id outside the inbox is ignored`() {
        val secret = directory.parentFile.resolve("secret.json").apply { writeText("{}") }
        assertTrue(secret.exists())
        for (id in listOf("../secret", "..", "secret", "0123abcd-4567-89ab-cdef-0123456789AB", "")) {
            assertNull(store.entry(id, "alice"), id)
            store.acknowledge(id)
        }
        assertTrue(secret.exists())
    }

    @Test
    fun `entries older than seven days are swept`() {
        val old = assertNotNull(store.enqueue("An old booking, long enough to read", byteArrayOf(1), "Old.pdf", "alice"))
        now = now.plus(Duration.ofDays(8))
        val fresh = assertNotNull(store.enqueue("A fresh booking, long enough to read", null, null, "alice"))
        store.sweep()
        assertNull(store.entry(old.id, "alice"))
        assertFalse(File(directory, "${old.id}.pdf").exists())
        assertNotNull(store.entry(fresh.id, "alice"))
    }

    /**
     * Port of iOS `aSharedPdfSavedLongAgoSurvivesTheLaunchSweep` (M9b T8 finding 1), which was a bug on iOS: its copy kept the source file's
     * date and the sweep aged files by it, so a PDF saved a month before it was shared was gone on the next launch. Android ages an entry by
     * the `sharedAt` it recorded, and this pins that: the files' own dates say nothing.
     */
    @Test
    fun `the sweep ages an entry by when it was shared, not by its files' dates`() {
        val entry = assertNotNull(store.enqueue("A booking saved long ago, long enough to read", byteArrayOf(1), "Old.pdf", "alice"))
        val monthAgo = now.minus(Duration.ofDays(30)).toEpochMilli()
        for (file in directory.listFiles().orEmpty()) assertTrue(file.setLastModified(monthAgo))
        now = now.plus(Duration.ofDays(1))
        store.sweep()
        assertNotNull(store.entry(entry.id, "alice"), "shared a day ago: kept, whatever date its files carry")
        assertTrue(File(directory, "${entry.id}.pdf").exists())

        // And the other way round: files written just now, shared eight days ago, are swept.
        now = now.plus(Duration.ofDays(7))
        for (file in directory.listFiles().orEmpty()) assertTrue(file.setLastModified(now.toEpochMilli()))
        store.sweep()
        assertNull(store.entry(entry.id, "alice"), "shared eight days ago: swept")
        assertFalse(File(directory, "${entry.id}.pdf").exists())
    }
}
