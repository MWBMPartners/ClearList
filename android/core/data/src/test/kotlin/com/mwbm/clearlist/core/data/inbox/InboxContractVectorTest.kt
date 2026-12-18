package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.network.inbox.InboxEndpoint
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxFilePart
import com.mwbm.clearlist.core.network.inbox.InboxLimits
import com.mwbm.clearlist.core.network.inbox.InboxMultipart
import com.mwbm.clearlist.core.network.inbox.InboxOutboxError
import com.mwbm.clearlist.core.network.inbox.InboxOutboxException
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The shared contract vectors, `supabase/tests/inbox-contract-vectors.json`, read from the repository (never copied): the
 * envelope encoding, the multipart body, and how outbox items become requests (CONTRACT.md sections 2, 5 and 6). Ports of iOS
 * InboxContractVectorTests (ClearlistTests/InboxContractVectorTests.swift), under the same names.
 */
class InboxContractVectorTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun directory(): File = createTempDirectory("inbox-vectors").toFile().also { roots.add(it) }

    private fun box(): InboxOutbox = InboxOutbox(File(directory(), "outbox"))

    // MARK: Envelope encoding

    @Test
    fun `every valid vector envelope round trips unchanged`() {
        for ((name, raw) in validEnvelopes) {
            val envelope = InboxEnvelope.decode(raw.toString())
            assertEquals(raw, Json.parseToJsonElement(envelope.encoded().decodeToString()), "round trip: $name")
        }
    }

    @Test
    fun `encoding leaves out empty optional fields and uses the wire names`() {
        val item = InboxEnvelope.Item(itemId = "00000000-0000-4000-8000-000000000010", kind = "text", text = "Hello")
        val envelope =
            InboxEnvelope(
                captureId = "00000000-0000-4000-8000-000000000001",
                channel = "android_share",
                deviceId = "00000000-0000-4000-8000-000000000002",
                capturedAt = "2026-12-18T09:30:00Z",
                timeZone = "Europe/London",
                locale = "en_GB",
                items = listOf(item),
            )
        val json = Json.parseToJsonElement(envelope.encoded().decodeToString()).jsonObject
        assertEquals(setOf("v", "capture_id", "channel", "device_id", "captured_at", "time_zone", "locale", "items"), json.keys)
        assertEquals("1", json.getValue("v").jsonPrimitive.content)
        assertEquals(
            setOf("item_id", "kind", "text"),
            json
                .getValue("items")
                .jsonArray[0]
                .jsonObject.keys,
        )
        // v1 refuses an owner field anywhere; nothing here can carry one.
        assertFalse("owner" in envelope.encoded().decodeToString().lowercase())
    }

    @Test
    fun `timestamp and locale follow the contract`() {
        val stamp = InboxEnvelopeBuilder.timestamp(Instant.ofEpochSecond(1_766_050_200))
        assertTrue(stamp.endsWith("Z"))
        assertTrue(Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$").matches(stamp), stamp)
        // Fractional seconds never reach the wire.
        assertEquals(stamp, InboxEnvelopeBuilder.timestamp(Instant.ofEpochSecond(1_766_050_200, 987_000_000)))
        assertEquals("en_GB", InboxEnvelopeBuilder.localeTag(Locale.forLanguageTag("en-GB")))
        assertEquals("fr", InboxEnvelopeBuilder.localeTag(Locale.forLanguageTag("fr")))
        assertEquals("de_DE", InboxEnvelopeBuilder.localeTag(Locale.forLanguageTag("de-DE-u-ca-gregory")))
        // ART and older JDKs keep the former codes for these languages; the wire gets the current ones.
        assertEquals(
            "he_IL",
            InboxEnvelopeBuilder.localeTag(
                Locale
                    .Builder()
                    .setLanguage("iw")
                    .setRegion("IL")
                    .build(),
            ),
        )
        assertEquals("id", InboxEnvelopeBuilder.localeTag(Locale.Builder().setLanguage("in").build()))
        assertEquals("es", InboxEnvelopeBuilder.localeTag(Locale.forLanguageTag("es-419")))
        assertEquals("en", InboxEnvelopeBuilder.localeTag(Locale.ROOT))
    }

    @Test
    fun `mime normalization matches the vector for charset and case`() {
        assertEquals("application/pdf", InboxLimits.normalizeMime("Application/PDF"))
        assertEquals("text/plain", InboxLimits.normalizeMime("text/plain; charset=utf-8"))
        assertEquals(
            setOf("application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain"),
            InboxLimits.allowedMimes,
        )
        // The vector with "declared mime with charset" is valid once the parameter is ignored.
        val row = validEnvelopes.first { it.first == "declared mime with charset" }
        val item =
            row.second
                .getValue("items")
                .jsonArray[0]
                .jsonObject
        assertTrue(InboxLimits.normalizeMime(item.getValue("declared_mime").jsonPrimitive.content) in InboxLimits.allowedMimes)
    }

    // MARK: Multipart body

    @Test
    fun `multipart body holds the envelope first then each file in order`() {
        val directory = directory()
        for ((name, raw) in validEnvelopes) {
            val envelope = InboxEnvelope.decode(raw.toString())
            val files = ArrayList<InboxFilePart>()
            val contents = HashMap<String, ByteArray>()
            for (item in envelope.items.filter { it.kind == "file" }) {
                val part = assertNotNull(item.part)
                // Content bigger than one 64 KiB chunk, so chunk edges are crossed.
                val bytes = ByteArray(150_000) { ((it * 7 + files.size) % 251).toByte() }
                val file = File(directory, "${UUID.randomUUID()}.bin").also { it.writeBytes(bytes) }
                contents[part] = bytes
                files.add(InboxFilePart(part, file, item.name ?: "file", item.declaredMime.orEmpty()))
            }
            val boundary = InboxMultipart.newBoundary()
            val destination = File(directory, "${UUID.randomUUID()}.body")
            val length = InboxMultipart.writeBody(envelope.encoded(), files, boundary, destination)
            val body = destination.readBytes()
            assertEquals(body.size.toLong(), length, "length: $name")

            val parts = parseMultipart(body, boundary)
            assertEquals(1 + files.size, parts.size, "part count: $name")
            assertEquals("envelope", parts[0].name)
            assertEquals("application/json", parts[0].contentType)
            assertEquals(raw, Json.parseToJsonElement(parts[0].body.decodeToString()), "envelope part: $name")
            for ((index, file) in files.withIndex()) {
                val part = parts[index + 1]
                assertEquals(file.part, part.name)
                assertEquals(file.fileName, part.fileName)
                assertEquals(file.mimeType, part.contentType)
                assertContentEquals(contents[file.part], part.body, "file bytes: $name ${file.part}")
            }
            // The first line is the boundary and the header names the same one.
            assertTrue(body.decodeToString(0, "--$boundary\r\n".length) == "--$boundary\r\n")
            assertEquals("multipart/form-data; boundary=$boundary", InboxMultipart.contentType(boundary))
        }
    }

    @Test
    fun `unsafe file names cannot break out of the header`() {
        assertEquals("abX-Evil: 1.pdf", InboxMultipart.headerFileName("a\"b\r\nX-Evil: 1.pdf"))
        assertEquals("passwd", InboxMultipart.headerFileName("../../etc/passwd"))
        assertEquals("file", InboxMultipart.headerFileName(""))
        assertEquals(120, InboxMultipart.headerFileName("x".repeat(300)).length)
    }

    @Test
    fun `an oversize envelope is refused before anything is written`() {
        val destination = File(directory(), "big.body")
        val big = ByteArray(InboxLimits.MAX_ENVELOPE_BYTES + 1) { 0x61 }
        val failure = assertFailsWith<InboxOutboxException> { InboxMultipart.writeBody(big, emptyList(), "b", destination) }
        assertEquals(InboxOutboxError.TOO_LARGE, failure.error)
        assertFalse(destination.exists())
    }

    // MARK: Outbox items to requests

    @Test
    fun `requests keep the outbox ids so a retry replays the same items`() {
        val box = box()
        val capture = UUID.randomUUID()
        val text = box.enqueueText("Booking ref ABC123", "alice", capture)
        val link = box.enqueueUrl("https://example.com/recipe", "alice", capture, title = "Dal")
        val source = File(directory(), "src.pdf").also { it.writeText("%PDF-1.7 hello") }
        val file = box.enqueueFile(source, "Booking.pdf", "application/pdf", "alice", capture)
        val device = UUID.randomUUID()
        val pending = box.pendingUpload("alice")

        val first = InboxEnvelopeBuilder.plans(pending, box, device)
        val second = InboxEnvelopeBuilder.plans(pending, box, device)
        assertEquals(1, first.size)
        val plan = first.single()
        assertEquals(second.first().envelope.items, plan.envelope.items)
        assertEquals(capture.toString(), plan.envelope.captureId)
        assertEquals(device.toString(), plan.envelope.deviceId)
        assertEquals("android_share", plan.envelope.channel)
        assertEquals(1, plan.envelope.v)
        assertEquals(setOf(text.id, link.id, file.id), plan.itemIds.toSet())
        assertEquals(plan.itemIds.map { it.toString() }, plan.envelope.items.map { it.itemId })

        val kinds = plan.envelope.items.associateBy { it.itemId }
        val fileItem = assertNotNull(kinds[file.id.toString()])
        assertTrue(fileItem.kind == "file" && fileItem.part == "file-0" && fileItem.name == "Booking.pdf")
        assertTrue(fileItem.declaredMime == "application/pdf" && fileItem.byteSize == file.byteCount && fileItem.sha256 == file.sha256)
        assertEquals(listOf("file-0"), plan.files.map { it.part })
        val linkItem = assertNotNull(kinds[link.id.toString()])
        assertTrue(linkItem.kind == "url" && linkItem.url == "https://example.com/recipe" && linkItem.title == "Dal")
        val textItem = assertNotNull(kinds[text.id.toString()])
        assertTrue(textItem.kind == "text" && textItem.text == "Booking ref ABC123" && textItem.part == null)
        // Short text goes inline, never as a file part.
        assertEquals(1, plan.files.size)
    }

    @Test
    fun `long text travels as a plain text file part so the envelope stays small`() {
        val box = box()
        val long = "Gate B12, boarding 09:40. ".repeat(400)
        val item = box.enqueueText(long, "a", UUID.randomUUID())
        val plan = InboxEnvelopeBuilder.plans(listOf(item), box, UUID.randomUUID()).first()
        val sent = plan.envelope.items.first()
        assertTrue(sent.kind == "file" && sent.declaredMime == "text/plain" && sent.text == null && sent.part == "file-0")
        assertTrue(plan.envelope.encoded().size < InboxLimits.ENVELOPE_BUDGET_BYTES)
    }

    @Test
    fun `a capture of more than ten items splits into requests of at most ten`() {
        val box = box()
        val capture = UUID.randomUUID()
        val items = (0 until 23).map { box.enqueueText("note $it", "a", capture) }
        val plans = InboxEnvelopeBuilder.plans(items, box, UUID.randomUUID())
        assertEquals(23, plans.sumOf { it.itemIds.size })
        assertTrue(plans.all { it.itemIds.size <= InboxLimits.MAX_ITEMS })
        assertTrue(plans.all { it.envelope.captureId == capture.toString() })
        assertEquals(items.map { it.id }.toSet(), plans.flatMap { it.itemIds }.toSet())
    }

    @Test
    fun `requests stay under thirty million file bytes and two captures never share a request`() {
        val box = box()
        val source = File(directory(), "big.pdf").also { it.writeBytes(ByteArray(9_000_000) { 0x25 }) }
        val capture = UUID.randomUUID()
        val files = (0 until 4).map { box.enqueueFile(source, "a.pdf", "application/pdf", "a", capture) }
        val other = box.enqueueText("other", "a", UUID.randomUUID())
        val plans = InboxEnvelopeBuilder.plans(files + other, box, UUID.randomUUID())
        for (plan in plans) {
            assertTrue(plan.envelope.items.sumOf { it.byteSize ?: 0L } <= InboxLimits.MAX_REQUEST_FILE_BYTES)
            assertTrue(plan.envelope.items.size <= InboxLimits.MAX_ITEMS)
        }
        // 3 + 1 files of the first capture, then the other capture alone.
        assertEquals(3, plans.size)
    }

    @Test
    fun `an item the server could never take is rejected here and not sent`() {
        val box = box()
        val source = File(directory(), "anim.gif").also { it.writeText("GIF89a") }
        val gif = box.enqueueFile(source, "a.gif", "image/gif", "a", UUID.randomUUID())
        val plans = InboxEnvelopeBuilder.plans(listOf(gif), box, UUID.randomUUID())
        assertTrue(plans.flatMap { it.itemIds }.isEmpty())
        assertEquals(listOf("unsupported_type"), plans.flatMap { it.rejected }.map { it.code })
    }

    @Test
    fun `the endpoint matches the apps Supabase configuration`() {
        // The iOS endpoint, read from its source: the same function URL and the same public anon key.
        val swift = IosSources.swift("ServicesInboxUploader.swift")
        val url = Regex("URL\\(string: \"([^\"]+/inbox-ingest)\"\\)").find(swift)?.groupValues?.get(1)
        assertEquals(url, InboxEndpoint.PRODUCTION.url)
        assertTrue("\"${InboxEndpoint.PRODUCTION.anonKey}\"" in swift)
    }

    // MARK: Action payloads

    /**
     * S1-L6: the device's payload check gives the server's answer on every shared action vector (iOS
     * `everySharedActionVectorGetsTheServersAnswerFromTheSwiftValidator`).
     *
     * Not every kind is read yet: the three reconciling kinds and S2-09's three are A-05's. Their vectors are listed in
     * [expectedUnsupported] and must be REFUSED here as unsupported (never accepted, never passed off as matching the server);
     * once A-05 reads a kind, its entry goes and its vectors have to match like the rest.
     */
    @Test
    fun `every shared action vector gets the servers answer from the Kotlin validator`() {
        // TODO(A-05): drop each kind from here as it is ported (trip.update_plans, trip.cancel_plans, receipt.refund, expense.create,
        // bill.draft_split, list.add_items).
        val expectedUnsupported = InboxActionKind.unsupportedUntilA05
        val actions = vectors.getValue("actions").jsonObject
        var checked = 0
        var unsupported = 0
        for ((group, expectValid) in listOf("valid" to true, "invalid" to false)) {
            val rows = actions.getValue(group).jsonArray
            assertTrue(rows.isNotEmpty())
            for (row in rows) {
                val name =
                    row.jsonObject
                        .getValue("name")
                        .jsonPrimitive.content
                val kind =
                    row.jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content
                val error = InboxPayloads.validate(kind, row.jsonObject.getValue("payload"))
                if (kind in expectedUnsupported) {
                    assertTrue(
                        error?.unsupported == true,
                        "$group: $name must be refused as unsupported until A-05, was ${error?.reason ?: "accepted"}",
                    )
                    unsupported++
                } else {
                    assertEquals(expectValid, error == null, "$group: $name ${error?.reason ?: "accepted"}")
                    assertFalse(error?.unsupported == true, "$group: $name")
                    checked++
                }
            }
        }
        // Both halves are real: the five kinds this build applies are checked, and what waits for A-05 is counted, not skipped.
        assertTrue(checked >= 25, "checked $checked")
        assertTrue(unsupported >= 40, "unsupported $unsupported")
        val kindsSeen =
            actions.values
                .flatMap { it.jsonArray }
                .map {
                    it.jsonObject
                        .getValue("kind")
                        .jsonPrimitive.content
                }.toSet()
        assertTrue(expectedUnsupported.all { it in kindsSeen }, "every A-05 kind has a vector")
    }

    // MARK: The vectors file, and reading a multipart body back

    private class Part(
        val headers: String,
        val body: ByteArray,
    ) {
        val name: String? get() = value("name")
        val fileName: String? get() = value("filename")
        val contentType: String? get() =
            headers
                .split("\r\n")
                .firstOrNull { it.lowercase().startsWith("content-type:") }
                ?.substringAfter(':')
                ?.trim()

        private fun value(key: String): String? {
            val start = headers.indexOf("; $key=\"").takeIf { it >= 0 }?.plus(key.length + 4) ?: return null
            return headers.substring(start).substringBefore('"')
        }
    }

    private fun indexOf(
        data: ByteArray,
        pattern: ByteArray,
        from: Int,
    ): Int {
        outer@ for (start in from..data.size - pattern.size) {
            for (offset in pattern.indices) if (data[start + offset] != pattern[offset]) continue@outer
            return start
        }
        return -1
    }

    private fun parseMultipart(
        data: ByteArray,
        boundary: String,
    ): List<Part> {
        val delimiter = "--$boundary".encodeToByteArray()
        val starts = ArrayList<Int>()
        var cursor = 0
        while (true) {
            val found = indexOf(data, delimiter, cursor)
            if (found < 0) break
            starts.add(found)
            cursor = found + delimiter.size
        }
        assertTrue(starts.size >= 2)
        val parts = ArrayList<Part>()
        for (index in 0 until starts.size - 1) {
            // After a delimiter: CRLF, headers, a blank line, the body, then CRLF before the next delimiter.
            var chunk = data.copyOfRange(starts[index] + delimiter.size, starts[index + 1])
            assertEquals("\r\n", chunk.decodeToString(0, 2))
            chunk = chunk.copyOfRange(2, chunk.size)
            assertEquals("\r\n", chunk.decodeToString(chunk.size - 2, chunk.size))
            chunk = chunk.copyOfRange(0, chunk.size - 2)
            val split = indexOf(chunk, "\r\n\r\n".encodeToByteArray(), 0)
            assertTrue(split >= 0)
            parts.add(Part(chunk.decodeToString(0, split), chunk.copyOfRange(split + 4, chunk.size)))
        }
        // The closing delimiter ends in "--".
        assertEquals("--", data.decodeToString(starts.last() + delimiter.size, starts.last() + delimiter.size + 2))
        return parts
    }

    private val validEnvelopes: List<Pair<String, JsonObject>> by lazy {
        val rows =
            vectors
                .getValue("envelopes")
                .jsonObject
                .getValue("valid")
                .jsonArray
        rows.map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content to it.jsonObject.getValue("envelope").jsonObject
        }
    }

    private companion object {
        /** `supabase/tests/inbox-contract-vectors.json`, found above the test's folder like the iOS sources are. */
        val vectors: JsonObject by lazy {
            val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
            val file =
                generateSequence(start) { it.parentFile }
                    .map { File(it, "supabase/tests/inbox-contract-vectors.json") }
                    .firstOrNull { it.isFile }
                    ?: error("supabase/tests/inbox-contract-vectors.json not found above $start")
            val parsed: JsonElement = Json.parseToJsonElement(file.readText())
            check(parsed is JsonObject && parsed.getValue("envelopes") is JsonObject)
            check(parsed.getValue("envelopes").jsonObject.getValue("valid") is JsonArray)
            parsed
        }
    }
}
