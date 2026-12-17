package com.mwbm.clearlist.core.data.inbox

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The share target's capture (iOS `InboxShareCapture`, ServicesInboxShareCapture.swift): every attachment of a share goes to the
 * outbox, files by streaming, with the same limits and outcomes. Text, links, screenshots and PDFs against a real outbox on disk.
 */
class InboxShareCaptureTest {
    private val roots = ArrayList<File>()
    private val scope = "alice"

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun outbox() = InboxOutbox(createTempDirectory("inbox-share").toFile().also { roots.add(it) })

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
    private val pdf = "%PDF-1.7 body".encodeToByteArray()

    private fun file(
        bytes: ByteArray,
        mime: String?,
        name: String? = "Screenshot_1",
    ) = InboxShareInput.Stream(name, mime) { ByteArrayInputStream(bytes) }

    @Test
    fun `a screenshot is streamed into the outbox as a png file`() =
        runBlocking {
            val box = outbox()
            val report = InboxShareCapture(box, scope).capture(listOf(file(png, "image/png")))
            assertEquals(1, report.savedCount)
            assertTrue(!report.hasProblems)
            val item = assertNotNull(box.item(report.saved.single(), scope))
            assertEquals(InboxOutboxItem.Kind.FILE, item.kind)
            assertEquals("image/png", item.mimeType)
            assertEquals("Screenshot_1.png", item.fileName)
            assertEquals("android_share", item.channel)
            assertEquals(png.size.toLong(), item.byteCount)
        }

    @Test
    fun `one share makes one capture of every item`() =
        runBlocking {
            val box = outbox()
            val report =
                InboxShareCapture(box, scope).capture(
                    listOf(
                        file(png, "image/png"),
                        file(pdf, "application/pdf", "Booking.pdf"),
                        InboxShareInput.Text("Hotel Lisbon, 1 March", "Booking"),
                    ),
                )
            assertEquals(3, report.savedCount)
            val items = report.saved.map { assertNotNull(box.item(it, scope)) }
            assertEquals(1, items.map { it.captureId }.toSet().size)
            assertEquals(listOf(InboxOutboxItem.Kind.FILE, InboxOutboxItem.Kind.FILE, InboxOutboxItem.Kind.TEXT), items.map { it.kind })
            assertEquals("Booking", items.last().title)
        }

    @Test
    fun `text that is just a web link is a link item and a repeat is saved once`() =
        runBlocking {
            val box = outbox()
            val report =
                InboxShareCapture(box, scope).capture(
                    listOf(
                        InboxShareInput.Text("  https://example.com/a \n"),
                        InboxShareInput.Text("https://example.com/a"),
                        InboxShareInput.Text("not a link https://example.com"),
                    ),
                )
            assertEquals(2, report.savedCount)
            val first = assertNotNull(box.item(report.saved[0], scope))
            assertEquals(InboxOutboxItem.Kind.URL, first.kind)
            assertEquals("https://example.com/a", first.url)
            assertEquals(InboxOutboxItem.Kind.TEXT, assertNotNull(box.item(report.saved[1], scope)).kind)
        }

    @Test
    fun `blank text and types the inbox does not take are counted not saved`() =
        runBlocking {
            val box = outbox()
            val report =
                InboxShareCapture(box, scope).capture(
                    listOf(InboxShareInput.Text("   "), file(byteArrayOf(1, 2, 3), "image/gif"), file(byteArrayOf(1, 2, 3), "video/mp4")),
                )
            assertEquals(0, report.savedCount)
            assertEquals(3, report.unsupported)
            assertTrue(report.hasProblems)
            assertTrue(box.items(scope).isEmpty())
        }

    @Test
    fun `a file over the limit is too large and leaves nothing behind`() =
        runBlocking {
            val box = outbox()
            val big =
                InboxShareInput.Stream("big.pdf", "application/pdf") {
                    object : InputStream() {
                        private var left = InboxOutbox.MAX_FILE_BYTES + 5

                        override fun read(): Int = if (left-- > 0) 7 else -1

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int {
                            if (left <= 0) return -1
                            val n = minOf(len.toLong(), left).toInt()
                            b.fill(7, off, off + n)
                            left -= n
                            return n
                        }
                    }
                }
            val report = InboxShareCapture(box, scope).capture(listOf(big))
            assertEquals(1, report.tooLarge)
            assertEquals(0, report.savedCount)
            assertTrue(box.items(scope).isEmpty())
            assertEquals(0, File(box.directory, "files").listFiles()?.size ?: 0)
        }

    @Test
    fun `a sender that gives no usable type is read by its first bytes`() =
        runBlocking {
            val box = outbox()
            val report =
                InboxShareCapture(box, scope).capture(
                    listOf(file(png, null, "shot"), file(pdf, "application/octet-stream", null), file(byteArrayOf(1, 2, 3, 4), "image/*")),
                )
            assertEquals(2, report.savedCount)
            assertEquals(1, report.unsupported)
            val items = report.saved.map { assertNotNull(box.item(it, scope)) }
            assertEquals(listOf("image/png", "application/pdf"), items.map { it.mimeType })
            assertEquals(listOf("shot.png", "shared.pdf"), items.map { it.fileName })
        }

    @Test
    fun `a text file is copied as a text file`() =
        runBlocking {
            val box = outbox()
            val report = InboxShareCapture(box, scope).capture(listOf(file("a note".encodeToByteArray(), "text/plain", "note.txt")))
            assertEquals("text/plain", assertNotNull(box.item(report.saved.single(), scope)).mimeType)
        }

    @Test
    fun `a stream that cannot be opened is failed and the rest are still saved`() =
        runBlocking {
            val box = outbox()
            val report =
                InboxShareCapture(box, scope).capture(
                    listOf(
                        InboxShareInput.Stream("a.png", "image/png") {
                            null
                        },
                        InboxShareInput.Stream("b.png", "image/png") { throw SecurityException("revoked") },
                        file(png, "image/png"),
                    ),
                )
            assertEquals(2, report.failed)
            assertEquals(1, report.savedCount)
        }

    @Test
    fun `at most ten items are saved and the rest are skipped`() =
        runBlocking {
            val box = outbox()
            val report = InboxShareCapture(box, scope).capture((1..13).map { InboxShareInput.Text("note $it") })
            assertEquals(10, report.savedCount)
            assertEquals(3, report.skipped)
        }

    @Test
    fun `a stream that never answers is skipped when its time is up`() =
        runBlocking {
            val box = outbox()
            val hang =
                InboxShareInput.Stream("h.png", "image/png") {
                    Thread.sleep(30_000)
                    null
                }
            val report =
                InboxShareCapture(
                    box,
                    scope,
                    providerTimeout = 100.milliseconds,
                ).capture(listOf(hang, InboxShareInput.Text("after")))
            assertEquals(1, report.skipped)
            assertEquals(1, report.savedCount)
        }

    @Test
    fun `text is cut at the contract's character limit`() =
        runBlocking {
            val box = outbox()
            val report = InboxShareCapture(box, scope).capture(listOf(InboxShareInput.Text("é".repeat(100_050))))
            val item = assertNotNull(box.item(report.saved.single(), scope))
            assertEquals(200_000L, item.byteCount)
            assertNotNull(UUID.fromString(item.id.toString()))
        }
}
