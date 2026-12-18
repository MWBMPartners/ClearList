package com.mwbm.clearlist.core.data.inbox

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The in-app capture (iOS `InboxAppCapture`, ported from InboxOCRTests): the Files, Photos and camera entry saves with the
 * `android_app` channel and the text the device read, and saves nothing for a guest or with smart filing off.
 */
class InboxAppCaptureTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun directory(name: String) = createTempDirectory(name).toFile().also { roots.add(it) }

    private fun outbox() = InboxOutbox(directory("inbox-app"))

    private fun png(
        directory: File,
        name: String,
        vararg tail: Int,
    ) = File(directory, name).also { file ->
        file.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, *tail.map { it.toByte() }.toByteArray()))
    }

    /** The files a reader was asked about, by their bytes (the reader sees the outbox's own copy). */
    private class ReadLog(
        private val answer: (ByteArray) -> InboxSidecar = { InboxSidecar() },
    ) : InboxSidecarReader {
        val reads = ArrayList<ByteArray>()

        override fun read(
            file: File,
            mime: String,
            timeoutMillis: Long,
        ): InboxSidecar {
            val bytes = file.readBytes()
            reads += bytes
            return answer(bytes)
        }
    }

    @Test
    fun `app capture enqueues with the readers text and falls back without it`() =
        runBlocking {
            val box = outbox()
            val picks = directory("picks")
            val one = png(picks, "a.png", 1, 2, 3)
            val two = png(picks, "b.png", 4, 5, 6)
            val note = File(picks, "c.txt").also { it.writeText("ignored") }
            val reader = ReadLog { bytes -> if (bytes.last() == 3.toByte()) InboxSidecar("Receipt Tesco 12.50") else InboxSidecar() }
            val capture = InboxAppCapture(box, { "alice" }, { true }, reader)
            val result =
                capture.save(
                    listOf(
                        InboxAppFile(one, "a.png", "image/png"),
                        InboxAppFile(two, "b.png", "image/png"),
                        InboxAppFile(note, "c.txt", "text/plain"),
                    ),
                )
            assertEquals(2, result.savedCount)
            assertEquals(1, result.report.unsupported)
            assertTrue(result.message.startsWith("Saved 2 items on device."), result.message)
            val items = box.pendingUpload("alice")
            assertTrue(items.all { it.channel == "android_app" })
            assertEquals(1, items.map { it.captureId }.toSet().size)
            val texts = items.map { box.sidecarText(it) }
            assertTrue("Receipt Tesco 12.50" in texts && null in texts, texts.toString())
        }

    @Test
    fun `a file over the limit is turned away before it is read`() =
        runBlocking {
            val box = outbox()
            val picks = directory("picks")
            val big =
                File(picks, "big.pdf").also {
                    java.io.RandomAccessFile(it, "rw").use { f ->
                        f.setLength(InboxOutbox.MAX_FILE_BYTES + 1)
                    }
                }
            val small = png(picks, "small.png", 1)
            val reader = ReadLog()
            val result =
                InboxAppCapture(box, { "alice" }, { true }, reader).save(
                    listOf(InboxAppFile(big, "big.pdf", "application/pdf"), InboxAppFile(small, "small.png", "image/png")),
                )
            assertEquals(1, result.report.tooLarge)
            assertEquals(1, result.savedCount)
            assertEquals(1, reader.reads.size, "the oversized file was never read")
        }

    @Test
    fun `the launch sweep removes leftover captures and only those`() {
        val directory = directory("inbox-sweep")
        for (name in listOf(
            "inbox-photo-1.jpg",
            "inbox-scan-2.jpg",
            "inbox-file-3.pdf",
            "other.txt",
        )) {
            File(directory, name).writeBytes(byteArrayOf(1))
        }
        InboxCaptureTemp.sweep(directory)
        assertEquals(listOf("other.txt"), directory.list()!!.toList())
    }

    @Test
    fun `guest mode saves nothing from the in app capture`() =
        runBlocking {
            val box = outbox()
            val file = png(directory("picks"), "a.png", 1)
            val reader = ReadLog()
            val result = InboxAppCapture(box, { "guest" }, { true }, reader).save(listOf(InboxAppFile(file, "a.png", "image/png")))
            assertTrue(result.signInRequired && result.savedCount == 0 && reader.reads.isEmpty())
            assertEquals("Sign in to ClearList to use Smart Inbox. Nothing was saved.", result.message)
            assertTrue(box.items("guest").isEmpty())
        }

    @Test
    fun `smart filing off saves nothing`() =
        runBlocking {
            val box = outbox()
            val result =
                InboxAppCapture(
                    box,
                    { "alice" },
                    { false },
                ).save(listOf(InboxAppFile(File("/nonexistent.png"), null, "image/png")))
            assertTrue(result.smartFilingOff && result.savedCount == 0)
            assertTrue(box.pendingUpload("alice").isEmpty())
        }

    @Test
    fun `no account saves nothing and a second signed in message says why`() =
        runBlocking {
            val result = InboxAppCapture(outbox(), { null }, { true }).save(emptyList())
            assertTrue(result.unavailable)
            assertNull(result.report.saved.firstOrNull())
        }
}
