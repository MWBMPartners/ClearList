package com.mwbm.clearlist.core.database

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.util.UUID

class ColumnConvertersTest {
    private val samples =
        listOf(
            Instant.EPOCH,
            Instant.parse("1969-12-31T23:59:59.999999999Z"),
            Instant.parse("2026-10-28T09:15:30Z"),
            Instant.parse("2026-10-28T09:15:30.000001Z"),
            Instant.parse("2026-10-28T09:15:30.1Z"),
            Instant.parse("2026-10-28T09:15:30.123456789Z"),
            Instant.parse("2026-10-28T09:15:31Z"),
            // ServerBounds' latest epoch second.
            Instant.ofEpochSecond(253_402_300_799L),
            Instant.parse("0001-01-01T00:00:00Z"),
        )

    @Test
    fun `instants come back exactly, to the nanosecond`() {
        samples.forEach { assertEquals(it, ColumnConverters.textToInstant(ColumnConverters.instantToText(it))) }
    }

    @Test
    fun `stored instants sort as text in time order`() {
        val texts = samples.map(ColumnConverters::instantToText)

        assertEquals(1, texts.map { it.length }.toSet().size)
        assertEquals(samples.sorted().map(ColumnConverters::instantToText), texts.sorted())
        assertEquals("2026-10-28T09:15:30.100000000Z", ColumnConverters.instantToText(Instant.parse("2026-10-28T09:15:30.1Z")))
    }

    @Test
    fun `instants beyond year 9999 still round-trip`() {
        val far = Instant.parse("+12026-01-01T00:00:00.5Z")

        assertEquals(far, ColumnConverters.textToInstant(ColumnConverters.instantToText(far)))
    }

    @Test
    fun `ids are written lowercase and read in any case`() {
        val id = UUID.fromString("ABCDEF01-2345-4678-9ABC-DEF012345678")

        assertEquals("abcdef01-2345-4678-9abc-def012345678", ColumnConverters.uuidToText(id))
        assertEquals(id, ColumnConverters.textToUuid("ABCDEF01-2345-4678-9ABC-DEF012345678"))
    }

    @Test
    fun `aisle sequences round-trip as JSON arrays`() {
        val sequences = listOf(emptyList(), listOf("produce"), listOf("meatSeafood", "dairy", "a \"quoted\" ✨ name"))

        sequences.forEach { assertEquals(it, ColumnConverters.textToStrings(ColumnConverters.stringsToText(it))) }
        assertEquals("""["produce","dairy"]""", ColumnConverters.stringsToText(listOf("produce", "dairy")))
    }
}
