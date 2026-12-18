package com.mwbm.clearlist.core.data.inbox

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** DEV-03: an image comes out of the Smart Inbox's outbox without its location, device and time, and with the same pixels. */
class InboxImageMetadataTest {
    private fun picture(
        width: Int = 40,
        height: Int = 30,
        format: String,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until width) for (y in 0 until height) image.setRGB(x, y, (x * 6) shl 16 or (y * 8) shl 8 or 0x40)
        return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
    }

    /** A big-endian TIFF block with a make, an orientation and a GPS IFD. */
    private fun tiff(orientation: Int): ByteArray {
        val b = ByteBuffer.allocate(96)
        b.put("MM".toByteArray()).putShort(0x2A).putInt(8)
        b.putShort(3)
        b
            .putShort(0x010F)
            .putShort(2)
            .putInt(12)
            .putInt(50)
        b
            .putShort(0x0112)
            .putShort(3)
            .putInt(1)
            .putShort(orientation.toShort())
            .putShort(0)
        b
            .putShort(0x8825.toShort())
            .putShort(4)
            .putInt(1)
            .putInt(64)
        b.putInt(0)
        b.position(50)
        b.put("CanaryPhone\u0000".toByteArray())
        b.position(64)
        b
            .putShort(1)
            .putShort(1)
            .putShort(2)
            .putInt(2)
            .put("N".toByteArray())
            .put(0)
            .put(0)
            .put(0)
        b.putInt(0)
        return b.array().copyOf(b.position())
    }

    private fun segment(
        marker: Int,
        payload: ByteArray,
    ): ByteArray =
        byteArrayOf(0xFF.toByte(), marker.toByte()) + ByteBuffer.allocate(2).putShort((payload.size + 2).toShort()).array() + payload

    /** [jpeg] with GPS-carrying EXIF, XMP, IPTC and a comment after the SOI, and a trailer after the end marker. */
    private fun withMetadata(
        jpeg: ByteArray,
        orientation: Int = 1,
    ): ByteArray {
        val extra =
            segment(0xE1, "Exif\u0000\u0000".toByteArray() + tiff(orientation)) +
                segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta>CanaryXmp</x:xmpmeta>".toByteArray()) +
                segment(0xED, "Photoshop 3.0\u0000CanaryIptc".toByteArray()) +
                segment(0xFE, "CanaryComment".toByteArray())
        return jpeg.copyOfRange(0, 2) + extra + jpeg.copyOfRange(2, jpeg.size) + "CanaryTrailer".toByteArray()
    }

    private fun size(bytes: ByteArray): Pair<Int, Int> = ImageIO.read(ByteArrayInputStream(bytes)).let { it.width to it.height }

    private fun pixels(bytes: ByteArray): List<Int> =
        ImageIO.read(ByteArrayInputStream(bytes)).let { i ->
            (0 until i.height).flatMap { y -> (0 until i.width).map { x -> i.getRGB(x, y) } }
        }

    private fun has(
        bytes: ByteArray,
        text: String,
    ) = String(bytes, Charsets.ISO_8859_1).contains(text)

    @Test
    fun aJPEGWithGPSComesOutWithoutIt() {
        val plain = picture(format = "jpg")
        val tagged = withMetadata(plain)
        assertTrue(has(tagged, "CanaryPhone") && has(tagged, "CanaryXmp") && has(tagged, "CanaryIptc"))
        val out = InboxImageMetadata.strip(tagged)
        for (canary in listOf("CanaryPhone", "CanaryXmp", "CanaryIptc", "CanaryComment", "CanaryTrailer", "Exif", "xap")) {
            assertFalse(has(out, canary), canary)
        }
        assertEquals(40 to 30, size(out))
        assertEquals(size(tagged), size(out))
        assertContentEquals(pixels(plain), pixels(out))
        assertTrue(out.size < tagged.size)
    }

    @Test
    fun aRotatedJPEGKeepsItsPixelsAndOrientation() {
        val out = InboxImageMetadata.strip(withMetadata(picture(format = "jpg"), orientation = 6))
        assertFalse(has(out, "CanaryPhone"))
        // SOI, then one 34-byte EXIF block that holds the orientation and nothing else.
        assertEquals(0xE1, out[3].toInt() and 0xFF)
        assertEquals(0x22, out[5].toInt())
        assertEquals(6, out[2 + 2 + 2 + 6 + 8 + 2 + 8 + 1].toInt())
        assertEquals(40 to 30, size(out))
    }

    @Test
    fun `an upright jpeg gets no exif block at all`() {
        val out = InboxImageMetadata.strip(withMetadata(picture(format = "jpg"), orientation = 1))
        assertFalse(has(out, "Exif"))
    }

    @Test
    fun `a jpeg without metadata is the same bytes`() {
        val plain = picture(format = "jpg")
        assertContentEquals(plain, InboxImageMetadata.strip(plain))
    }

    private fun chunk(
        type: String,
        data: ByteArray,
    ): ByteArray {
        val crc =
            CRC32()
                .also {
                    it.update(type.toByteArray())
                    it.update(data)
                }.value
        return ByteBuffer
            .allocate(12 + data.size)
            .putInt(data.size)
            .put(type.toByteArray())
            .put(data)
            .putInt(crc.toInt())
            .array()
    }

    @Test
    fun aPNGWithMetadataComesOutWithoutIt() {
        val plain = picture(format = "png")
        // Insert after IHDR (8 byte signature + 25 byte chunk).
        val extra =
            chunk("tEXt", "Comment\u0000CanaryText".toByteArray()) +
                chunk("eXIf", "MM\u0000*CanaryExif".toByteArray()) +
                chunk("tIME", ByteArray(7)) +
                chunk("iTXt", "XML:com.adobe.xmp\u0000CanaryXmp".toByteArray())
        val tagged = plain.copyOfRange(0, 33) + extra + plain.copyOfRange(33, plain.size)
        val out = InboxImageMetadata.strip(tagged)
        for (canary in listOf(
            "CanaryText",
            "CanaryExif",
            "CanaryXmp",
            "tEXt",
            "eXIf",
            "tIME",
            "iTXt",
        )) {
            assertFalse(has(out, canary), canary)
        }
        assertEquals(40 to 30, size(out))
        assertContentEquals(pixels(plain), pixels(out))
    }

    private fun box(
        type: String,
        payload: ByteArray,
    ): ByteArray =
        ByteBuffer
            .allocate(8 + payload.size)
            .putInt(8 + payload.size)
            .put(type.toByteArray())
            .put(payload)
            .array()

    @Test
    fun aHEICWithGPSComesOutWithoutIt() {
        val image = ByteArray(64) { (it + 1).toByte() }
        val exif = "\u0000\u0000\u0000\u0006Exif\u0000\u0000MM\u0000*CanaryHeicGps".toByteArray(Charsets.ISO_8859_1)
        val xmp = "<x:xmpmeta>CanaryHeicXmp</x:xmpmeta>".toByteArray()
        val ftyp = box("ftyp", "heic".toByteArray() + ByteArray(4) + "mif1".toByteArray())
        val infe = { id: Int, type: String, extra: ByteArray ->
            box(
                "infe",
                byteArrayOf(2, 0, 0, 0, 0, id.toByte(), 0, 0) + type.toByteArray() + byteArrayOf(0) + extra,
            )
        }
        val iinf =
            box(
                "iinf",
                byteArrayOf(0, 0, 0, 0, 0, 3) +
                    infe(1, "hvc1", ByteArray(0)) + infe(2, "Exif", ByteArray(0)) +
                    infe(3, "mime", "application/rdf+xml\u0000".toByteArray()),
            )

        // iloc v0, offset size 4, length size 4, base 0: three items, one extent each. The offsets are filled in below.
        fun iloc(offsets: IntArray): ByteArray {
            val b = ByteBuffer.allocate(4 + 2 + 2 + 3 * (2 + 2 + 2 + 4 + 4))
            b
                .putInt(0)
                .put(0x44.toByte())
                .put(0)
                .putShort(3)
            val lengths = intArrayOf(image.size, exif.size, xmp.size)
            for (i in 0..2) {
                b
                    .putShort((i + 1).toShort())
                    .putShort(0)
                    .putShort(1)
                    .putInt(offsets[i])
                    .putInt(lengths[i])
            }
            return box("iloc", b.array())
        }
        val metaSize = 8 + 4 + iinf.size + iloc(IntArray(3)).size
        val start = ftyp.size + metaSize + 8
        val offsets = intArrayOf(start, start + image.size, start + image.size + exif.size)
        val meta = box("meta", byteArrayOf(0, 0, 0, 0) + iinf + iloc(offsets))
        val file = ftyp + meta + box("mdat", image + exif + xmp)
        assertEquals(start, ftyp.size + meta.size + 8)

        val out = InboxImageMetadata.strip(file)
        assertEquals(file.size, out.size)
        for (canary in listOf("CanaryHeicGps", "CanaryHeicXmp", "Exif")) assertFalse(has(out, canary), canary)
        assertContentEquals(image, out.copyOfRange(start, start + image.size))
        assertNotEquals(file.toList(), out.toList())
    }

    @Test
    fun bytesThatAreNotAReadableImageAreStoredAsTheyCame() {
        val pngStub = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        assertContentEquals(pngStub, InboxImageMetadata.strip(pngStub))
        val gif = "GIF89a".toByteArray()
        assertContentEquals(gif, InboxImageMetadata.strip(gif))
        val pdf = "%PDF-1.7 body".toByteArray()
        assertContentEquals(pdf, InboxImageMetadata.strip(pdf))
    }

    @Test
    fun `the outbox stores the stripped file and carries its size and hash`() {
        val dir = createTempDirectory("inbox-exif").toFile()
        try {
            val box = InboxOutbox(dir)
            val tagged = withMetadata(picture(format = "jpg"), orientation = 1)
            val item = box.enqueueFile(ByteArrayInputStream(tagged), "IMG_1.jpg", "image/jpeg", "alice", UUID.randomUUID())
            val stored = checkNotNull(box.payloadFile(item)).readBytes()
            assertFalse(has(stored, "CanaryPhone"))
            assertEquals(stored.size.toLong(), item.byteCount)
            assertTrue(tagged.size > stored.size)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(stored).joinToString("") { "%02x".format(it) }, item.sha256)
            assertEquals(item.sha256, box.items("alice").single().sha256)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aPDFAndTextAreStoredByteForByte() {
        val dir = createTempDirectory("inbox-pdf").toFile()
        try {
            val box = InboxOutbox(dir)
            val pdf = "%PDF-1.7 Exif GPS".toByteArray()
            val doc = box.enqueueFile(ByteArrayInputStream(pdf), "a.pdf", "application/pdf", "alice", UUID.randomUUID())
            assertContentEquals(pdf, checkNotNull(box.payloadFile(doc)).readBytes())
            val text = "Exif GPS CanaryPhone".toByteArray()
            val note = box.enqueueFile(ByteArrayInputStream(text), "a.txt", "text/plain", "alice", UUID.randomUUID())
            assertContentEquals(text, checkNotNull(box.payloadFile(note)).readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
