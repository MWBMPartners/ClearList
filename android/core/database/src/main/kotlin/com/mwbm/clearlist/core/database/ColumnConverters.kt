package com.mwbm.clearlist.core.database

import androidx.room3.ColumnTypeConverter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.format.SignStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.UUID

/**
 * How the columns Room can't store natively are written. Ids are TEXT in
 * lowercase (Kotlin's `UUID.toString()`), as IOS_FEATURE_INVENTORY §4 asks.
 * Money and other doubles need no converter: SQLite REAL is the same 64-bit
 * IEEE double, so every value comes back bit for bit.
 */
internal object ColumnConverters {
    @ColumnTypeConverter
    fun uuidToText(uuid: UUID): String = uuid.toString()

    @ColumnTypeConverter
    fun textToUuid(text: String): UUID = UUID.fromString(text)

    @ColumnTypeConverter
    fun instantToText(instant: Instant): String = StoredInstant.format(instant)

    @ColumnTypeConverter
    fun textToInstant(text: String): Instant = StoredInstant.parse(text)

    /** iOS `[String]` properties (aisle sequences), as a JSON array. */
    @ColumnTypeConverter
    fun stringsToText(values: List<String>): String = JsonArray(values.map(::JsonPrimitive)).toString()

    @ColumnTypeConverter
    fun textToStrings(text: String): List<String> = Json.parseToJsonElement(text).jsonArray.map { it.jsonPrimitive.content }
}

/**
 * Instants as fixed-width UTC text with all nine fraction digits
 * (`2026-10-28T09:15:00.123456000Z`): exact to the nanosecond, so a server's
 * microsecond timestamps and the JVM clock both survive, and for years
 * 0000–9999 (everything [com.mwbm.clearlist.core.common.ServerBounds] lets in)
 * text order is time order, so `ORDER BY` and range queries work on the column.
 */
internal object StoredInstant {
    private val formatter: DateTimeFormatter =
        DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4, 10, SignStyle.EXCEEDS_PAD)
            .appendPattern("-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 9, 9, true)
            .appendLiteral('Z')
            .toFormatter(Locale.ROOT)
            .withChronology(IsoChronology.INSTANCE)
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC)

    fun format(instant: Instant): String = formatter.format(instant)

    fun parse(text: String): Instant = formatter.parse(text, Instant::from)
}
