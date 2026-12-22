package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * DEV-12: Android inbox files carry the device's own text, as iOS's do. Ports of iOS InboxOCRTests (ClearlistTests/
 * InboxOCRTests.swift) and the sidecar's bounds (UtilitiesInboxMultipart.swift `InboxTextSidecar`), with the envelope run through
 * the shared contract's limits (CONTRACT.md section 2: `text` at most 50,000 characters, 40,000 encoded bytes here).
 */
class InboxSidecarTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun box(): InboxOutbox = InboxOutbox(File(createTempDirectory("inbox-sidecar").toFile().also { roots.add(it) }, "outbox"))

    private val pdf = "%PDF-1.4 fake".toByteArray()

    private fun reader(
        text: String?,
        pages: Int? = null,
    ) = InboxSidecarReader { _, _, _ -> InboxSidecar(text, pages) }

    private fun envelopeItem(
        box: InboxOutbox,
        item: InboxOutboxItem,
    ): InboxEnvelope.Item =
        InboxEnvelopeBuilder
            .plans(listOf(item), box, UUID.randomUUID())
            .first()
            .envelope.items
            .single()

    @Test
    fun `sidecar is bounded to the contract limits`() {
        val long = "Total 12.50 EUR for the order\n".repeat(5_000)
        val cut = assertNotNull(InboxTextSidecar.bounded(long))
        assertTrue(cut.codePointCount(0, cut.length) <= InboxTextSidecar.MAX_CHARACTERS)
        assertTrue(InboxTextSidecar.fits(cut))
        assertTrue(InboxTextSidecar.encodedBytes(cut) <= InboxTextSidecar.MAX_ENCODED_BYTES)
        // Multi-byte text is cut by encoded size too.
        val wide = assertNotNull(InboxTextSidecar.bounded("合計金額 ".repeat(20_000)))
        assertTrue(InboxTextSidecar.fits(wide))
        assertTrue(wide.toByteArray().size <= InboxTextSidecar.MAX_ENCODED_BYTES)
        // Blank and noise give nothing.
        assertNull(InboxTextSidecar.bounded("  \n\n  "))
        assertNull(InboxTextSidecar.bounded("- . ,"))
        // Blank-line runs collapse.
        assertEquals("Alpha beta gamma\n\nDelta epsilon", InboxTextSidecar.bounded("Alpha beta gamma\n\n\n\n\nDelta epsilon"))
    }

    @Test
    fun `the encoded size counts the JSON string as iOS writes it`() {
        assertEquals(2, InboxTextSidecar.encodedBytes(""))
        assertEquals(7, InboxTextSidecar.encodedBytes("hello"))
        // Quote, backslash, slash, tab and line feed are two bytes each; a control character is six.
        assertEquals(2 + 2 * 5, InboxTextSidecar.encodedBytes("\"\\/\t\n"))
        assertEquals(2 + 6, InboxTextSidecar.encodedBytes("\u0001"))
        // Two, three and four UTF-8 bytes.
        assertEquals(2 + 2 + 3 + 4, InboxTextSidecar.encodedBytes("é合😀"))
        // Slashes make a text bigger than its length, so the cut is on the encoded size.
        val slashes = "a/b ".repeat(30_000)
        val cut = assertNotNull(InboxTextSidecar.bounded(slashes))
        assertTrue(InboxTextSidecar.encodedBytes(cut) <= InboxTextSidecar.MAX_ENCODED_BYTES)
        assertTrue(cut.length < InboxTextSidecar.MAX_CHARACTERS)
    }

    @Test
    fun `a text just over the encoded limit does not fit, one under does`() {
        val under = "x".repeat(InboxTextSidecar.MAX_ENCODED_BYTES - 2)
        assertTrue(InboxTextSidecar.fits(under))
        assertFalse(InboxTextSidecar.fits(under + "y"))
        assertFalse(InboxTextSidecar.fits("x".repeat(InboxTextSidecar.MAX_CHARACTERS + 1)))
    }

    @Test
    fun `enqueue stores the sidecar and the envelope carries it`() {
        val box = box()
        val item =
            box.enqueueFile(
                ByteArrayInputStream(pdf),
                "Booking.pdf",
                "application/pdf",
                "alice",
                UUID.randomUUID(),
                channel = InboxEnvelope.CHANNEL_SHARE,
                sidecar = reader("Hotel Alba ABC123XYZ", 3),
            )
        assertEquals(3, item.pages)
        assertEquals("Hotel Alba ABC123XYZ", box.sidecarText(item))
        val sent = envelopeItem(box, item)
        assertEquals("Hotel Alba ABC123XYZ", sent.text)
        assertEquals(3, sent.pages)
        // The wire names are the contract's.
        val wire =
            Json
                .parseToJsonElement(
                    InboxEnvelope(
                        captureId = item.captureId.toString(),
                        channel = "android_share",
                        deviceId = UUID.randomUUID().toString(),
                        capturedAt = "2026-12-18T09:30:00Z",
                        timeZone = "Europe/London",
                        locale = "en_GB",
                        items = listOf(sent),
                    ).encoded().decodeToString(),
                ).jsonObject
        val wireItem =
            wire
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
        assertEquals("Hotel Alba ABC123XYZ", wireItem.getValue("text").jsonPrimitive.content)
        assertEquals(
            3,
            wireItem
                .getValue("pages")
                .jsonPrimitive.content
                .toInt(),
        )
        // Removing the item removes its sidecar.
        assertTrue(box.remove(item.id, "alice"))
        assertNull(box.sidecarText(item))
        // Without a sidecar the item has no text.
        val plain = box.enqueueFile(ByteArrayInputStream(pdf), "b.pdf", "application/pdf", "alice", UUID.randomUUID())
        assertNull(envelopeItem(box, plain).text)
        assertNull(envelopeItem(box, plain).pages)
    }

    @Test
    fun `a sidecar over the limit is left off the envelope and the file still goes`() {
        val box = box()
        val big = "x".repeat(InboxTextSidecar.MAX_ENCODED_BYTES)
        val item =
            box.enqueueFile(
                ByteArrayInputStream(pdf),
                "a.pdf",
                "application/pdf",
                "alice",
                UUID.randomUUID(),
                sidecar = reader(big, 2),
            )
        val sent = envelopeItem(box, item)
        assertNull(sent.text)
        assertEquals(2, sent.pages)
        assertEquals("file", sent.kind)
        assertEquals(item.sha256, sent.sha256)
    }

    @Test
    fun `the whole envelope with the largest sidecar stays within the contract's envelope budget`() {
        val box = box()
        val text = assertNotNull(InboxTextSidecar.bounded("Total 12.50 EUR for the order /\n".repeat(5_000)))
        val item =
            box.enqueueFile(
                ByteArrayInputStream(pdf),
                "a.pdf",
                "application/pdf",
                "alice",
                UUID.randomUUID(),
                sidecar = reader(text, 100_000),
            )
        val plan = InboxEnvelopeBuilder.plans(listOf(item), box, UUID.randomUUID()).first()
        assertEquals(
            text,
            plan.envelope.items
                .single()
                .text,
        )
        assertTrue(plan.envelope.encoded().size <= InboxLimits.ENVELOPE_BUDGET_BYTES)
        assertTrue(text.codePointCount(0, text.length) <= 50_000)
    }

    @Test
    fun `a reader that fails or finds nothing leaves the file going without a sidecar`() {
        val box = box()
        val failing = InboxSidecarReader { _, _, _ -> error("ocr broke") }
        val item = box.enqueueFile(ByteArrayInputStream(pdf), "a.pdf", "application/pdf", "alice", UUID.randomUUID(), sidecar = failing)
        assertNull(box.sidecarText(item))
        assertNull(envelopeItem(box, item).text)
        val none =
            box.enqueueFile(
                ByteArrayInputStream(pdf),
                "b.pdf",
                "application/pdf",
                "alice",
                UUID.randomUUID(),
                sidecar = reader(null),
            )
        assertNull(box.sidecarText(none))
    }

    @Test
    fun `non image or PDF has no sidecar`() {
        val box = box()
        var asked = false
        val spy =
            InboxSidecarReader { _, _, _ ->
                asked = true
                InboxSidecar("never used")
            }
        val note =
            box.enqueueFile(
                ByteArrayInputStream("hello there".toByteArray()),
                "n.txt",
                "text/plain",
                "alice",
                UUID.randomUUID(),
                sidecar = spy,
            )
        assertFalse(asked)
        assertNull(box.sidecarText(note))
        assertNull(envelopeItem(box, note).text)
    }

    @Test
    fun `the text is read from the stored file after its metadata is stripped`() {
        val box = box()
        // A JPEG shell with a comment segment carrying a canary: the strip removes it before anything reads the file.
        val jpeg =
            byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
                byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 15) + "CanaryComment".toByteArray() +
                byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        var seen: ByteArray? = null
        val spy =
            InboxSidecarReader { file, _, _ ->
                seen = file.readBytes()
                InboxSidecar("Receipt Tesco 12.50")
            }
        val item = box.enqueueFile(ByteArrayInputStream(jpeg), "r.jpg", "image/jpeg", "alice", UUID.randomUUID(), sidecar = spy)
        val read = assertNotNull(seen)
        val stored = checkNotNull(box.payloadFile(item)).readBytes()
        assertEquals(stored.toList(), read.toList(), "the OCR reads exactly the bytes the server will hold")
        assertEquals("Receipt Tesco 12.50", box.sidecarText(item))
    }

    @Test
    fun `a capture hands each file's reader what is left of its time`() =
        runBlocking {
            val box = box()
            val budgets = ArrayList<Long>()
            val spy =
                InboxSidecarReader { _, _, millis ->
                    budgets += millis
                    InboxSidecar("Hotel Alba ABC123XYZ", 1)
                }
            val capture = InboxShareCapture(box, "alice", sidecars = spy)
            val report = capture.capture(listOf(InboxShareInput.Stream("a.pdf", "application/pdf") { ByteArrayInputStream(pdf) }))
            assertEquals(1, report.savedCount)
            val item = assertNotNull(box.item(report.saved.single(), "alice"))
            assertEquals("Hotel Alba ABC123XYZ", box.sidecarText(item))
            assertEquals(1, budgets.size)
            // Under the provider timeout (15 s) less a margin, never over the read's own 20 s.
            assertTrue(
                budgets.single() in 1_000..(InboxShareCapture.PROVIDER_TIMEOUT - 2.seconds).inWholeMilliseconds,
                "${budgets.single()}",
            )
        }

    @Test
    fun `a PDF and a photo from the share path both reach the envelope with the device's text (DV-03)`() =
        runBlocking {
            val box = box()
            val spy =
                InboxSidecarReader { _, mime, _ ->
                    InboxSidecar(
                        if (mime ==
                            "application/pdf"
                        ) {
                            "Hotel Alba ABC123XYZ"
                        } else {
                            "Receipt Tesco 12.50"
                        },
                        2,
                    )
                }
            val capture = InboxShareCapture(box, "alice", sidecars = spy)
            val report =
                capture.capture(
                    listOf(
                        InboxShareInput.Stream("a.pdf", "application/pdf") { ByteArrayInputStream(pdf) },
                        InboxShareInput.Stream(
                            "b.png",
                            "image/png",
                        ) { ByteArrayInputStream(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0)) },
                    ),
                )
            assertEquals(2, report.savedCount)
            val texts = report.saved.map { envelopeItem(box, assertNotNull(box.item(it, "alice"))).text }
            assertEquals(listOf("Hotel Alba ABC123XYZ", "Receipt Tesco 12.50"), texts)
        }

    @Test
    fun `a capture asks for V1's text unless it is told to read in blocks`() =
        runBlocking {
            val reader =
                object : InboxSidecarReader {
                    override fun read(
                        file: File,
                        mime: String,
                        timeoutMillis: Long,
                    ) = InboxSidecar("the text as V1 sends it")

                    override fun readBlocks(
                        file: File,
                        mime: String,
                        timeoutMillis: Long,
                    ) = InboxSidecar("the text\n\nin blocks")
                }

            suspend fun sent(blocks: Boolean?): String? {
                val box = box()
                val capture =
                    if (blocks == null) {
                        InboxShareCapture(box, "alice", sidecars = reader)
                    } else {
                        InboxShareCapture(box, "alice", sidecars = reader, readBlocks = blocks)
                    }
                val report = capture.capture(listOf(InboxShareInput.Stream("a.pdf", "application/pdf") { ByteArrayInputStream(pdf) }))
                return envelopeItem(box, assertNotNull(box.item(report.saved.single(), "alice"))).text
            }
            assertEquals("the text as V1 sends it", sent(null))
            assertEquals("the text as V1 sends it", sent(false))
            assertEquals("the text\n\nin blocks", sent(true))
            // A reader with no blocks of its own gives its text.
            assertEquals("plain", InboxSidecarReader { _, _, _ -> InboxSidecar("plain") }.readBlocks(File("a.png"), "image/png", 1).text)
        }

    @Test
    fun `with too little time left a capture saves the file and reads no text`() =
        runBlocking {
            val box = box()
            var asked = false
            val spy =
                InboxSidecarReader { _, _, _ ->
                    asked = true
                    InboxSidecar("x")
                }
            val capture = InboxShareCapture(box, "alice", providerTimeout = 2.seconds, sidecars = spy)
            val report = capture.capture(listOf(InboxShareInput.Stream("a.pdf", "application/pdf") { ByteArrayInputStream(pdf) }))
            assertEquals(1, report.savedCount)
            assertFalse(asked)
        }

    @Test
    fun `a scanned PDF is read only to its first five pages`() {
        val read = ArrayList<Int>()
        val text =
            InboxTextSidecar.fromPages(pageCount = 12, maxPages = InboxTextSidecar.MAX_SCANNED_PDF_PAGES) { page ->
                read += page
                "Page ${page + 1} total 42.50 EUR"
            }
        assertEquals(listOf(0, 1, 2, 3, 4), read)
        assertEquals(
            "Page 1 total 42.50 EUR\nPage 2 total 42.50 EUR\nPage 3 total 42.50 EUR\nPage 4 total 42.50 EUR\nPage 5 total 42.50 EUR",
            text,
        )
    }

    @Test
    fun `reading pages stops when the text is full or the read is cancelled`() {
        val read = ArrayList<Int>()
        val full =
            InboxTextSidecar.fromPages(pageCount = 5, maxPages = 5) { page ->
                read += page
                "word ".repeat(InboxTextSidecar.MAX_CHARACTERS)
            }
        assertEquals(listOf(0), read)
        assertTrue(InboxTextSidecar.fits(assertNotNull(full)))
        var stop = false
        val cancelled =
            InboxTextSidecar.fromPages(pageCount = 5, maxPages = 5, shouldStop = { stop }) { page ->
                if (page == 1) stop = true
                "Page $page has some words"
            }
        assertNull(cancelled)
        // A blank page is skipped, not fatal.
        assertEquals("Second page total 42.50", InboxTextSidecar.fromPages(2, 5) { if (it == 0) null else "Second page total 42.50" })
    }
}
