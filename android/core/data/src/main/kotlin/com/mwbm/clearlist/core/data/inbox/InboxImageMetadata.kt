package com.mwbm.clearlist.core.data.inbox

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Removes the hidden data from an image before it is queued for the Smart Inbox (iOS `InboxImageMetadata`,
 * ServicesInboxImageMetadata.swift; GDPR sweep DEV-03). A photo carries EXIF (where and when it was taken, the phone's make and
 * model, a serial number), XMP, IPTC, comments and maker notes, and often a thumbnail of itself. No inbox feature reads any of
 * it (dates come from what is printed in the image), so it never leaves the device.
 *
 * It works on the file's own segments, so the picture is never decoded or re-compressed: the pixels, the size and the colour
 * profile come out exactly as they went in, and it needs no Android classes (so it is the same on the JVM tests and on ART).
 * - JPEG: keeps the frame, tables, scan data, the JFIF header, an ICC colour profile and the Adobe colour marker; drops every
 *   other application segment, comments and anything after the end-of-image marker. A JPEG whose EXIF orientation is not
 *   "upright" keeps that one number in a tiny EXIF block, so it still opens the right way up (no place, time or device).
 * - PNG: keeps the image chunks, palette, transparency, gamma and colour chunks; drops text, EXIF and time chunks.
 * - HEIC/HEIF: the EXIF and XMP items (and their bytes) are blanked in place, so every offset stays valid; rotation is a
 *   separate property of the file and stays.
 * Bytes that don't parse as the type they claim come back unchanged: there is nothing a reader could use in them.
 */
public object InboxImageMetadata {
    /** The MIME types [strip] handles. */
    public val IMAGE_TYPES: Set<String> = setOf("image/jpeg", "image/png", "image/heic", "image/heif")

    /** [bytes] without their metadata, by what the bytes are (not by what the sender called them). */
    public fun strip(bytes: ByteArray): ByteArray =
        try {
            when {
                isJpeg(bytes) -> stripJpeg(bytes) ?: bytes
                isPng(bytes) -> stripPng(bytes) ?: bytes
                isHeif(bytes) -> stripHeif(bytes) ?: bytes
                else -> bytes
            }
        } catch (_: IndexOutOfBoundsException) {
            bytes
        } catch (_: IllegalArgumentException) {
            bytes
        }

    private fun isJpeg(b: ByteArray) = b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()

    private fun isPng(b: ByteArray) =
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()

    private fun isHeif(b: ByteArray) = b.size >= 12 && String(b, 4, 4, Charsets.ISO_8859_1) == "ftyp"

    private fun u16(
        b: ByteArray,
        at: Int,
    ) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)

    private fun u32(
        b: ByteArray,
        at: Int,
    ): Long = (u16(b, at).toLong() shl 16) or u16(b, at + 2).toLong()

    // MARK: JPEG

    private fun stripJpeg(b: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(b.size)
        val body = ByteArrayOutputStream(b.size)
        var orientation = 1
        var pos = 2
        while (pos + 1 < b.size) {
            if (b[pos] != 0xFF.toByte()) return null
            val marker = b[pos + 1].toInt() and 0xFF
            if (marker == 0xFF) {
                pos += 1
                continue
            }
            if (marker == 0xD9) {
                body.write(0xFF)
                body.write(0xD9)
                pos = b.size
                break
            }
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                body.write(b, pos, 2)
                pos += 2
                continue
            }
            if (pos + 4 > b.size) return null
            val length = u16(b, pos + 2)
            if (length < 2 || pos + 2 + length > b.size) return null
            val end = pos + 2 + length
            if (marker == 0xE1 && isExif(b, pos + 4, end)) orientation = maxOf(orientation, exifOrientation(b, pos + 10, end))
            val keep = keepsSegment(b, marker, pos + 4, end)
            if (keep) body.write(b, pos, end - pos)
            pos = end
            if (marker == 0xDA) {
                // Entropy-coded data up to the next real marker; the bytes are copied as they are.
                var scan = pos
                while (scan + 1 < b.size) {
                    if (b[scan] == 0xFF.toByte()) {
                        val next = b[scan + 1].toInt() and 0xFF
                        if (next != 0x00 && next !in 0xD0..0xD7 && next != 0xFF) break
                    }
                    scan += 1
                }
                if (scan + 1 >= b.size) {
                    // Cut off before the end marker: keep what is there.
                    body.write(b, pos, b.size - pos)
                    pos = b.size
                    break
                }
                body.write(b, pos, scan - pos)
                pos = scan
            }
        }
        out.write(0xFF)
        out.write(0xD8)
        if (orientation in 2..8) out.write(orientationOnlyExif(orientation))
        body.writeTo(out)
        return out.toByteArray()
    }

    private fun isExif(
        b: ByteArray,
        start: Int,
        end: Int,
    ) = end - start >= 6 && String(b, start, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000"

    /** What an APP segment is worth keeping: the JFIF header, an ICC profile and Adobe's colour marker. Everything else is metadata. */
    private fun keepsSegment(
        b: ByteArray,
        marker: Int,
        start: Int,
        end: Int,
    ): Boolean {
        fun starts(tag: String) = end - start >= tag.length && String(b, start, tag.length, Charsets.ISO_8859_1) == tag
        return when (marker) {
            0xE0 -> starts("JFIF\u0000")
            0xE2 -> starts("ICC_PROFILE\u0000")
            0xEE -> starts("Adobe")
            in 0xE1..0xEF, 0xFE -> false
            else -> true
        }
    }

    /** The EXIF orientation (1 to 8) from the TIFF block at [tiff], or 1. */
    private fun exifOrientation(
        b: ByteArray,
        tiff: Int,
        end: Int,
    ): Int {
        if (end - tiff < 8) return 1
        val little =
            when (String(b, tiff, 2, Charsets.ISO_8859_1)) {
                "II" -> true
                "MM" -> false
                else -> return 1
            }

        fun short(at: Int) = if (little) (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) else u16(b, at)

        fun long(at: Int): Long = if (little) short(at).toLong() or (short(at + 2).toLong() shl 16) else u32(b, at)
        val ifd = tiff + long(tiff + 4).toInt()
        if (ifd < tiff || ifd + 2 > end) return 1
        val count = short(ifd)
        for (i in 0 until count) {
            val entry = ifd + 2 + i * 12
            if (entry + 12 > end) return 1
            if (short(entry) == 0x0112 && short(entry + 2) == 3) return short(entry + 8).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }

    /** An EXIF block holding the orientation and nothing else (big-endian, one IFD entry). */
    private fun orientationOnlyExif(orientation: Int): ByteArray {
        val block = ByteBuffer.allocate(36)
        block.put(0xFF.toByte()).put(0xE1.toByte()).putShort(34)
        block.put("Exif".toByteArray(Charsets.ISO_8859_1)).putShort(0)
        block.put("MM".toByteArray(Charsets.ISO_8859_1)).putShort(0x2A).putInt(8)
        block
            .putShort(1)
            .putShort(0x0112)
            .putShort(3)
            .putInt(1)
            .putShort(orientation.toShort())
            .putShort(0)
        block.putInt(0)
        return block.array()
    }

    // MARK: PNG

    private val PNG_KEEP =
        setOf(
            "IHDR",
            "PLTE",
            "IDAT",
            "IEND",
            "tRNS",
            "gAMA",
            "cHRM",
            "sRGB",
            "iCCP",
            "sBIT",
            "bKGD",
            "hIST",
            "pHYs",
            "acTL",
            "fcTL",
            "fdAT",
            "cICP",
            "mDCV",
            "cLLI",
        )

    private fun stripPng(b: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream(b.size)
        out.write(b, 0, 8)
        var pos = 8
        while (pos < b.size) {
            if (pos + 12 > b.size) return null
            val length = u32(b, pos)
            if (length > b.size) return null
            val end = pos + 12 + length.toInt()
            if (end > b.size) return null
            val type = String(b, pos + 4, 4, Charsets.ISO_8859_1)
            // A critical chunk (upper-case first letter) is always kept; an ancillary one only when it is picture data.
            if (type in PNG_KEEP || type[0] in 'A'..'Z') out.write(b, pos, end - pos)
            pos = end
        }
        return out.toByteArray()
    }

    // MARK: HEIC / HEIF

    private class Box(
        val type: String,
        val start: Int,
        val body: Int,
        val end: Int,
    )

    private fun boxes(
        b: ByteArray,
        from: Int,
        to: Int,
    ): List<Box> {
        val found = ArrayList<Box>()
        var pos = from
        while (pos + 8 <= to) {
            var size = u32(b, pos)
            var header = 8
            if (size == 1L) {
                if (pos + 16 > to) break
                size = (u32(b, pos + 8) shl 32) or u32(b, pos + 12)
                header = 16
            } else if (size == 0L) {
                size = (to - pos).toLong()
            }
            if (size < header || pos + size > to) break
            found += Box(String(b, pos + 4, 4, Charsets.ISO_8859_1), pos, pos + header, (pos + size).toInt())
            pos += size.toInt()
        }
        return found
    }

    private fun stripHeif(source: ByteArray): ByteArray? {
        val b = source.copyOf()
        val top = boxes(b, 0, b.size)
        val meta = top.firstOrNull { it.type == "meta" } ?: return null
        val children = boxes(b, meta.body + 4, meta.end)
        // Items to blank: EXIF, and XMP (a `mime` item of type application/rdf+xml).
        val doomed = HashSet<Long>()
        val iinf = children.firstOrNull { it.type == "iinf" }
        if (iinf != null) {
            val version = b[iinf.body].toInt()
            val entries = boxes(b, iinf.body + 4 + if (version == 0) 2 else 4, iinf.end)
            for (infe in entries.filter { it.type == "infe" }) {
                val v = b[infe.body].toInt()
                if (v < 2) continue
                var at = infe.body + 4
                val id = if (v == 2) u16(b, at).toLong().also { at += 2 } else u32(b, at).also { at += 4 }
                at += 2
                val kind = String(b, at, 4, Charsets.ISO_8859_1)
                val isXmp = kind == "mime" && cString(b, cString(b, at + 4, infe.end).second, infe.end).first.contains("rdf+xml")
                if (kind == "Exif" || isXmp) {
                    doomed += id
                    // An unknown type, so no reader goes looking for the bytes that are about to be zero.
                    "free".forEachIndexed { i, c -> b[at + i] = c.code.toByte() }
                }
            }
        }
        val iloc = children.firstOrNull { it.type == "iloc" }
        if (iloc != null && doomed.isNotEmpty()) blankItems(b, iloc, doomed)
        // XMP stored as a top-level `uuid` box.
        for (box in top.filter { it.type == "uuid" && it.end - it.body >= 16 }) {
            if (isXmpUuid(b, box.body)) java.util.Arrays.fill(b, box.body + 16, box.end, 0)
        }
        return b
    }

    private fun cString(
        b: ByteArray,
        from: Int,
        end: Int,
    ): Pair<String, Int> {
        var i = from
        while (i < end && b[i] != 0.toByte()) i += 1
        return String(b, from, i - from, Charsets.ISO_8859_1) to minOf(i + 1, end)
    }

    private fun isXmpUuid(
        b: ByteArray,
        at: Int,
    ): Boolean {
        val xmp = intArrayOf(0xBE, 0x7A, 0xCF, 0xCB, 0x97, 0xA9, 0x42, 0xE8, 0x9C, 0x71, 0x99, 0x94, 0x91, 0xE3, 0xAF, 0xAC)
        return xmp.indices.all { (b[at + it].toInt() and 0xFF) == xmp[it] }
    }

    private fun blankItems(
        b: ByteArray,
        iloc: Box,
        doomed: Set<Long>,
    ) {
        var at = iloc.body
        val version = b[at].toInt()
        at += 4
        val offsetSize = (b[at].toInt() and 0xFF) shr 4
        val lengthSize = b[at].toInt() and 0x0F
        val baseSize = (b[at + 1].toInt() and 0xFF) shr 4
        val indexSize = if (version == 1 || version == 2) b[at + 1].toInt() and 0x0F else 0
        at += 2

        fun number(size: Int): Long {
            var value = 0L
            for (i in 0 until size) value = (value shl 8) or (b[at + i].toLong() and 0xFF)
            at += size
            return value
        }
        val count = if (version < 2) number(2) else number(4)
        for (i in 0 until count) {
            val id = if (version < 2) number(2) else number(4)
            val method = if (version == 1 || version == 2) number(2).toInt() and 0x0F else 0
            number(2)
            val base = number(baseSize)
            val extents = number(2)
            for (e in 0 until extents) {
                if (indexSize > 0) number(indexSize)
                val offset = number(offsetSize)
                val length = number(lengthSize)
                if (id in doomed && method == 0) {
                    val from = base + offset
                    val to = from + length
                    if (from >= 0 && to <= b.size) java.util.Arrays.fill(b, from.toInt(), to.toInt(), 0)
                }
            }
        }
    }
}
